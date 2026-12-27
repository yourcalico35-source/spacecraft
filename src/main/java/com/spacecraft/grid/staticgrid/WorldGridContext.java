package com.spacecraft.grid.staticgrid;

import com.spacecraft.content.blockentity.BulkDrops;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.paint.WorldPaintStore;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.ship.physics.GravityField;
import com.spacecraft.space.solar.SolarExposure;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Contexte d'une grille statique : adaptateur fin vers le {@link ServerLevel}, les positions de
 * grille étant les positions monde. C'est le seul endroit où le code des machines touche le monde.
 */
public final class WorldGridContext implements GridContext {
	/** Distance supplémentaire tolérée pour garder un menu ouvert, comme les conteneurs vanilla. */
	private static final double INTERACTION_BUFFER = 4.0;

	private final ServerLevel level;
	private final BlockGrid grid;

	public WorldGridContext(ServerLevel level, BlockGrid grid) {
		this.level = level;
		this.grid = grid;
	}

	@Override
	public ServerLevel level() {
		return level;
	}

	@Override
	public boolean isShip() {
		return false;
	}

	@Override
	public Optional<? extends Entity> ship() {
		return Optional.empty();
	}

	@Override
	public BlockGrid grid() {
		return grid;
	}

	@Override
	public BlockState getBlockState(BlockPos gridPos) {
		return level.getBlockState(gridPos);
	}

	@Override
	public boolean isLoaded(BlockPos gridPos) {
		return level.isLoaded(gridPos);
	}

	@Override
	public @Nullable BlockEntity getBlockEntity(BlockPos gridPos) {
		return level.getBlockEntity(gridPos);
	}

	@Override
	public void setBlockState(BlockPos gridPos, BlockState state, int flags) {
		level.setBlock(gridPos, state, flags);
	}

	@Override
	public void markDirty(BlockPos gridPos) {
		// Hors simulation, sans ticket (revue du lot 6B, BL-1) : blockEntityChanged relirait le chunk par getChunkAt.
		if (!SEBlockEntity.markUnsavedIfUnsimulated(level, gridPos)) {
			level.blockEntityChanged(gridPos);
		}
	}

	@Override
	public void syncBlockEntity(BlockPos gridPos) {
		BlockState state = level.getBlockState(gridPos);
		level.sendBlockUpdated(gridPos, state, state, Block.UPDATE_CLIENTS);
	}

	@Override
	public Vec3 toWorld(Vec3 gridPoint) {
		return gridPoint;
	}

	@Override
	public Vec3 toWorldDir(Vec3 gridDir) {
		return gridDir;
	}

	@Override
	public Vec3 gravityAt(BlockPos gridPos) {
		return new Vec3(0.0, -GravityField.magnitude(level, gridPos.getY() + 0.5), 0.0);
	}

	@Override
	public double atmosphereDensity(BlockPos gridPos) {
		return AtmosphereModel.density(level, gridPos.getY() + 0.5);
	}

	/**
	 * Éclairement d'une face ({@link SolarExposure}) : dans l'overworld, le calcul P1 (incidence, nulle sous l'horizon,
	 * exposition au ciel, météo) ; dans l'espace, un rayon vers le soleil fixe. Le bloc et sa face sont passés tels quels : la
	 * case lue pour le ciel est la voisine du bloc par cette face ({@link #skyAndWeather}). L'attribut d'environnement
	 * {@code visual/sun_angle} (26.1, piloté par l'horloge du monde) vaut 0° à midi, 90° au coucher : le soleil se lève à l'est
	 * (+X) et passe dans le plan est-ouest (une face nord ou sud ne le voit jamais).
	 */
	@Override
	public float sunExposure(BlockPos gridPos, Direction gridFace) {
		Vec3 normal = gridFace.getUnitVec3();
		return SolarExposure.exposure(level, Vec3.atCenterOf(gridPos).add(normal.scale(0.5)), normal, null, gridPos, gridFace);
	}

	/**
	 * Part du calcul P1 (lumière du ciel) hors incidence : exposition au ciel de la case juste devant la face, puis météo, pour
	 * toutes les faces. {@code pos} est cette case, lue telle quelle (règle P1) : dans le monde, la voisine du bloc par sa face ; à
	 * bord, la case du monde qui contient le centre de la case voisine locale ({@link SolarExposure#exposure}). Plein ciel (verre
	 * compris) : 1 ; un bloc opaque posé contre la face : 0 (lumière du ciel nulle dans sa case) ; à l'ombre d'un toit ou d'un feuillage,
	 * il reste un peu de diffus, {@code (lumière du ciel − 10) / 10}. Les blocs en relief du mod, où la lumière entre, couvrent la face
	 * par une autre règle ({@link SolarExposure#closesFace}).
	 */
	public static float skyAndWeather(ServerLevel level, BlockPos pos) {
		int skyLight = level.getBrightness(LightLayer.SKY, pos);
		float sky = skyLight >= 15 ? 1.0F : Math.max(0, skyLight - 10) / 10.0F;
		return sky * weather(level, pos);
	}

	/**
	 * Atténuation par les nuages : seulement là où le biome a des précipitations (pas de pluie au
	 * désert). On lit le biome plutôt que {@code isRainingAt}, qui renvoie faux sous un toit de
	 * verre alors que le ciel y est tout aussi couvert.
	 */
	private static float weather(ServerLevel level, BlockPos pos) {
		float rain = level.getRainLevel(1.0F);
		if (rain <= 0 || !level.getBiome(pos).value().hasPrecipitation()) {
			return 1.0F;
		}
		return 1.0F - 0.5F * rain - 0.25F * level.getThunderLevel(1.0F);
	}

	@Override
	public @Nullable ConstructionState constructionState(BlockPos gridPos) {
		return ChunkConstructionStore.get(level, gridPos);
	}

	@Override
	public void setConstructionState(BlockPos gridPos, @Nullable ConstructionState state) {
		ChunkConstructionStore.put(level, gridPos, state);
	}

	@Override
	public int paint(BlockPos gridPos) {
		return WorldPaintStore.get(level, gridPos);
	}

	@Override
	public boolean setPaint(BlockPos gridPos, int paint) {
		return WorldPaintStore.set(level, gridPos, paint);
	}

	@Override
	public void dropOrGive(BlockPos gridPos, ItemStack stack, @Nullable Player to) {
		dropOrGive(gridPos, stack, to, false);
	}

	@Override
	public void dropWholeOrGive(BlockPos gridPos, ItemStack stack, @Nullable Player to) {
		dropOrGive(gridPos, stack, to, true);
	}

	private void dropOrGive(BlockPos gridPos, ItemStack stack, @Nullable Player to, boolean whole) {
		if (stack.isEmpty()) {
			return;
		}
		ItemStack rest = stack.copy();
		if (to != null) {
			// Jamais Inventory#add directement : en créatif, il détruirait ce qui ne rentre pas.
			PlayerComponentSource.give(to, rest);
			if (rest.isEmpty()) {
				return;
			}
		}
		Vec3 center = Vec3.atCenterOf(gridPos);
		if (whole) {
			BulkDrops.drop(level, center, rest);
		} else {
			Containers.dropItemStack(level, center.x, center.y, center.z, rest);
		}
	}

	@Override
	public void playSound(BlockPos gridPos, SoundEvent sound, float volume, float pitch) {
		level.playSound(null, gridPos, sound, SoundSource.BLOCKS, volume, pitch);
	}

	@Override
	public boolean canInteract(Player player, BlockPos gridPos) {
		return player.level() == level && player.isWithinBlockInteractionRange(gridPos, INTERACTION_BUFFER);
	}

	@Override
	public WorldRoomManager rooms() {
		return PressureService.world(level);
	}

	@Override
	public boolean isObstructed(BlockPos gridPos, VoxelShape shape) {
		return !level.isUnobstructed(null, shape.move(gridPos));
	}
}
