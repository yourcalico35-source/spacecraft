package com.spacecraft.ship.grid;

import com.spacecraft.content.blockentity.BulkDrops;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.interact.ShipOccupancy;
import com.spacecraft.ship.math.ShipTransform;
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
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Contexte de grille d'un vaisseau : les positions de grille sont les positions locales du vaisseau (règle R2). Les
 * lectures et écritures passent par le stockage du vaisseau, les conversions vers le monde par sa pose courante, et
 * les grandeurs physiques (gravité, atmosphère, soleil) sont évaluées à la position monde du bloc.
 */
public final class ShipGridContext implements GridContext {
	/** Distance supplémentaire tolérée pour garder un menu ouvert, comme pour les grilles statiques. */
	private static final double INTERACTION_BUFFER = 4.0;

	private final ShipEntity ship;
	private final ShipGrid grid;
	private final ShipBlockEntityHost host;

	ShipGridContext(ShipEntity ship, ShipGrid grid, ShipBlockEntityHost host) {
		this.ship = ship;
		this.grid = grid;
		this.host = host;
	}

	@Override
	public Level level() {
		return ship.level();
	}

	@Override
	public boolean isShip() {
		return true;
	}

	@Override
	public Optional<ShipEntity> ship() {
		return Optional.of(ship);
	}

	@Override
	public BlockGrid grid() {
		return grid;
	}

	@Override
	public BlockState getBlockState(BlockPos gridPos) {
		return ship.getBlockState(gridPos);
	}

	@Override
	public @Nullable BlockEntity getBlockEntity(BlockPos gridPos) {
		return host.get(gridPos);
	}

	/** Les drapeaux vanilla sont sans objet à bord : le changement est diffusé aux clients au tick suivant. */
	@Override
	public void setBlockState(BlockPos gridPos, BlockState state, int flags) {
		ship.setBlockState(gridPos, state);
	}

	/**
	 * Rien à marquer : l'état vivant des block entities à bord est relu à chaque sauvegarde du vaisseau
	 * ({@code ShipEntity#addAdditionalSaveData}), et vanilla sauvegarde les entités de tous les chunks chargés à chaque
	 * sauvegarde automatique, modifiées ou non ({@code PersistentEntitySectionManager#autoSave}).
	 */
	@Override
	public void markDirty(BlockPos gridPos) {
	}

	@Override
	public Vec3 toWorld(Vec3 gridPoint) {
		return ship.getTransform().toWorld(gridPoint);
	}

	@Override
	public Vec3 toWorldDir(Vec3 gridDir) {
		return ship.getTransform().toWorldDir(gridDir);
	}

	@Override
	public Vec3 gravityAt(BlockPos gridPos) {
		ShipTransform pose = ship.getTransform();
		Vector3d world = pose.localToWorld(gridPos.getX() + 0.5, gridPos.getY() + 0.5, gridPos.getZ() + 0.5, new Vector3d());
		Vector3d gravity = GravityField.at(ship.level(), world.x, world.y, world.z, new Vector3d());
		pose.worldDirToLocal(gravity, gravity);
		return new Vec3(gravity.x, gravity.y, gravity.z);
	}

	@Override
	public double atmosphereDensity(BlockPos gridPos) {
		return AtmosphereModel.density(ship.level(), worldCenter(gridPos).y);
	}

	/**
	 * Éclairement de la face tournée en monde ({@link SolarExposure}), ombre propre du vaisseau comprise (rayon local à
	 * travers ses blocs, dans toutes les dimensions).
	 */
	@Override
	public float sunExposure(BlockPos gridPos, Direction gridFace) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return 0.0F;
		}
		Vec3 normal = toWorldDir(gridFace.getUnitVec3());
		Vec3 faceCenter = toWorld(Vec3.atCenterOf(gridPos).add(gridFace.getUnitVec3().scale(0.5)));
		return SolarExposure.exposure(level, faceCenter, normal, ship, gridPos, gridFace);
	}

	@Override
	public @Nullable ConstructionState constructionState(BlockPos gridPos) {
		return ship.getConstructionState(gridPos);
	}

	@Override
	public void setConstructionState(BlockPos gridPos, @Nullable ConstructionState state) {
		ship.setConstructionState(gridPos, state);
	}

	@Override
	public int paint(BlockPos gridPos) {
		return ship.getPaint(gridPos);
	}

	@Override
	public boolean setPaint(BlockPos gridPos, int paint) {
		return ship.setPaint(gridPos, paint);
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
		Vec3 center = worldCenter(gridPos);
		if (whole) {
			BulkDrops.drop(ship.level(), center, rest);
		} else {
			Containers.dropItemStack(ship.level(), center.x, center.y, center.z, rest);
		}
	}

	@Override
	public void playSound(BlockPos gridPos, SoundEvent sound, float volume, float pitch) {
		Vec3 center = worldCenter(gridPos);
		ship.level().playSound(null, center.x, center.y, center.z, sound, SoundSource.BLOCKS, volume, pitch);
	}

	/** Portée mesurée jusqu'au bloc tel qu'il est placé dans le monde (pose courante du vaisseau). */
	@Override
	public boolean canInteract(Player player, BlockPos gridPos) {
		return player.level() == ship.level() && !ship.isRemoved() && ship.isWithinInteractionRange(player, gridPos, INTERACTION_BUFFER);
	}

	@Override
	public ShipRoomManager rooms() {
		return ship.rooms();
	}

	/** À bord : joueurs attachés à ce vaisseau et joueurs proches non attachés, boîtes ramenées au repère local ({@link ShipOccupancy}). */
	@Override
	public boolean isObstructed(BlockPos gridPos, VoxelShape shape) {
		return ShipOccupancy.blocksPlayer(ship, gridPos, shape);
	}

	private Vec3 worldCenter(BlockPos gridPos) {
		return ship.getTransform().toWorld(Vec3.atCenterOf(gridPos));
	}
}
