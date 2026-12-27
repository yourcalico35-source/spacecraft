package com.spacecraft.space.orbit;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * {@link OccupancyProbe} d'un niveau serveur, en lecture non chargeante ({@code getChunkNow}) : un chunk absent, ou complet mais
 * dont les entités ne sont pas encore lues (un vaisseau peut s'y trouver), répond {@link OccupancyProbe.Occupancy#NOT_READY}.
 * Les sections vides ({@code hasOnlyAir}) sont sautées d'un coup ; hors de la
 * hauteur du monde (ciel au-dessus de l'overworld), il n'y a aucun bloc. Les formes de collision sont lues sans contexte
 * (en cache par état), comme le reste du code des vaisseaux, pour ne jamais toucher un chunk voisin non vérifié ; un bloc
 * à forme dynamique (ou dont la forme lève une exception) occupe toute sa case.
 *
 * <p>Entités : un vaisseau n'apparaît pas sur une entité vivante, un objet au sol ou un véhicule (hors spectateurs et
 * autres vaisseaux, comptés à part) : il l'engloutirait dans ses blocs. Une sonde peut ignorer des entités
 * ({@link #LevelOccupancyProbe(ServerLevel, Predicate)}) : celles qui se déplacent avec l'objet placé dans le même niveau
 * (vaisseaux de son groupe, leurs passagers et leurs entités embarquées), qui ne seraient sinon que leur propre obstacle.
 */
public final class LevelOccupancyProbe implements OccupancyProbe {
	private final ServerLevel level;
	/** Entités (vaisseaux compris) ignorées, ou null : aucune. */
	private final @Nullable Predicate<Entity> ignored;

	public LevelOccupancyProbe(ServerLevel level) {
		this.level = level;
		this.ignored = null;
	}

	/** Sonde qui ignore les entités (vaisseaux compris) que {@code ignored} accepte. */
	public LevelOccupancyProbe(ServerLevel level, Predicate<Entity> ignored) {
		this.level = level;
		this.ignored = ignored;
	}

	@Override
	public Occupancy test(AABB box) {
		int minChunkX = Mth.floor(box.minX) >> 4;
		int maxChunkX = Mth.floor(box.maxX) >> 4;
		int minChunkZ = Mth.floor(box.minZ) >> 4;
		int maxChunkZ = Mth.floor(box.maxZ) >> 4;
		LevelChunk[] chunks = new LevelChunk[(maxChunkX - minChunkX + 1) * (maxChunkZ - minChunkZ + 1)];
		int index = 0;
		for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
			for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
				LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
				if (chunk == null || !level.areEntitiesLoaded(ChunkPos.pack(chunkX, chunkZ))) {
					return Occupancy.NOT_READY;
				}
				chunks[index++] = chunk;
			}
		}
		if (ignored == null ? ShipManager.get(level).anyIntersecting(box) : anyOtherShip(box, ignored)) {
			return Occupancy.BLOCKED;
		}
		Predicate<Entity> filter = ignored == null ? LevelOccupancyProbe::occupies : entity -> occupies(entity) && !ignored.test(entity);
		if (!level.getEntities((Entity) null, box, filter).isEmpty()) {
			return Occupancy.BLOCKED;
		}
		return firstOccupiedBlock(chunks, box) == null ? Occupancy.FREE : Occupancy.BLOCKED;
	}

	/**
	 * Premier bloc du niveau (ordre des chunks, puis Y, X, Z) dont la forme de collision recoupe la boîte (même règle que
	 * {@link #test}), ou null. Lecture non chargeante : un chunk absent est sauté. Sert à dire au joueur ce qui bloque
	 * (impression d'un plan, P9_DESIGN §9.10) après un {@link OccupancyProbe.Occupancy#BLOCKED}.
	 */
	public @Nullable BlockPos firstOccupiedBlock(AABB box) {
		List<LevelChunk> chunks = new ArrayList<>();
		for (int chunkX = Mth.floor(box.minX) >> 4; chunkX <= Mth.floor(box.maxX) >> 4; chunkX++) {
			for (int chunkZ = Mth.floor(box.minZ) >> 4; chunkZ <= Mth.floor(box.maxZ) >> 4; chunkZ++) {
				LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
				if (chunk != null) {
					chunks.add(chunk);
				}
			}
		}
		return firstOccupiedBlock(chunks.toArray(LevelChunk[]::new), box);
	}

	/**
	 * Entité qui empêche une arrivée (règle de {@link #test}) : vivante (non retirée), ni spectateur, ni vaisseau (compté à
	 * part).
	 */
	public static boolean blocksArrival(Entity entity) {
		return occupies(entity);
	}

	private @Nullable BlockPos firstOccupiedBlock(LevelChunk[] chunks, AABB box) {
		int minY = Math.max(Mth.floor(box.minY), level.getMinY());
		int maxY = Math.min(Mth.floor(box.maxY), level.getMaxY());
		if (minY > maxY) {
			return null;
		}
		int minX = Mth.floor(box.minX);
		int maxX = Mth.floor(box.maxX);
		int minZ = Mth.floor(box.minZ);
		int maxZ = Mth.floor(box.maxZ);
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (LevelChunk chunk : chunks) {
			int chunkMinX = chunk.getPos().getMinBlockX();
			int chunkMinZ = chunk.getPos().getMinBlockZ();
			int x0 = Math.max(minX, chunkMinX);
			int x1 = Math.min(maxX, chunkMinX + 15);
			int z0 = Math.max(minZ, chunkMinZ);
			int z1 = Math.min(maxZ, chunkMinZ + 15);
			for (int sectionY = minY >> 4; sectionY <= maxY >> 4; sectionY++) {
				LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(sectionY));
				if (section.hasOnlyAir()) {
					continue;
				}
				int y0 = Math.max(minY, sectionY << 4);
				int y1 = Math.min(maxY, (sectionY << 4) + 15);
				for (int y = y0; y <= y1; y++) {
					for (int x = x0; x <= x1; x++) {
						for (int z = z0; z <= z1; z++) {
							BlockState state = section.getBlockState(x & 15, y & 15, z & 15);
							if (state.isAir()) {
								continue;
							}
							if (occupies(state, pos.set(x, y, z), box)) {
								return pos.immutable();
							}
						}
					}
				}
			}
		}
		return null;
	}

	/** Le bloc occupe-t-il une partie de la boîte ? Forme dynamique ou illisible : toute sa case. */
	private static boolean occupies(BlockState state, BlockPos pos, AABB box) {
		VoxelShape shape;
		if (state.getBlock().hasDynamicShape()) {
			shape = Shapes.block();
		} else {
			try {
				shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos);
			} catch (RuntimeException e) {
				shape = Shapes.block();
			}
		}
		return !shape.isEmpty() && shape.bounds().move(pos.getX(), pos.getY(), pos.getZ()).intersects(box);
	}

	/** Un vaisseau non ignoré recoupe-t-il la boîte (AABB de ses blocs) ? */
	private boolean anyOtherShip(AABB box, Predicate<Entity> ignore) {
		for (ShipEntity ship : ShipManager.get(level).intersecting(box)) {
			if (!ignore.test(ship)) {
				return true;
			}
		}
		return false;
	}

	/** Entité qui empêche une arrivée : vivante (non retirée), ni spectateur, ni vaisseau (déjà compté). */
	private static boolean occupies(Entity entity) {
		return entity.isAlive() && !entity.isSpectator() && !(entity instanceof ShipEntity);
	}

	/**
	 * Vrai si tous les chunks qui recouvrent la boîte sont complets (lecture non chargeante) <em>et</em> ont leurs entités
	 * chargées. La visibilité des entités suit l'état complet d'un chunk avec un léger retard (tâche du thread principal) :
	 * un vaisseau arrivé dans ce créneau ne serait ni suivi par les clients ni trouvé par UUID ; « entités chargées »
	 * implique que la visibilité a déjà été posée (le chargement des entités est demandé à ce moment-là).
	 */
	public static boolean chunksReady(ServerLevel level, AABB box) {
		for (int chunkX = Mth.floor(box.minX) >> 4; chunkX <= Mth.floor(box.maxX) >> 4; chunkX++) {
			for (int chunkZ = Mth.floor(box.minZ) >> 4; chunkZ <= Mth.floor(box.maxZ) >> 4; chunkZ++) {
				if (!LevelCollisionWorld.simulationReady(level, chunkX, chunkZ)) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Vrai si aucun vaisseau connu ({@link ShipRegistry}) de ce carré de chunks n'attend encore le chargement du sien. Un vaisseau n'est
	 * trouvé que si le chunk de son centre est chargé : la coque d'un grand vaisseau peut recouvrir des chunks prêts
	 * ({@link #chunksReady}) sans que rien ne le montre. À n'appeler que pour un carré retenu par des tickets : l'attente finit toujours,
	 * même pour une entrée périmée du registre (son chunk chargé, elle ne compte plus).
	 */
	public static boolean shipsReady(ServerLevel level, ChunkPos center, int radius) {
		for (ShipRegistry.Entry entry : ShipRegistry.get(level.getServer()).entries().values()) {
			if (entry.dimension() != level.dimension()) {
				continue;
			}
			int chunkX = Mth.floor(entry.position().x) >> 4;
			int chunkZ = Mth.floor(entry.position().z) >> 4;
			if (Math.abs(chunkX - center.x()) <= radius && Math.abs(chunkZ - center.z()) <= radius
				&& !LevelCollisionWorld.simulationReady(level, chunkX, chunkZ)) {
				return false;
			}
		}
		return true;
	}
}
