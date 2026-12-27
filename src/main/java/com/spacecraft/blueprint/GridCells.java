package com.spacecraft.blueprint;

import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Lecteurs de grille de la comparaison plan ↔ réalité ({@link ProjectionCompare.Reader}) et règles des deux sortes de
 * grilles, communs au serveur et au client (P9_DESIGN §9.4) :
 * <ul>
 *   <li>vaisseau : blocs du stockage ({@link ShipBlockStorage} du serveur, ou la copie du client) ; libre = air ; en trop =
 *       tout bloc ; recherche des blocs en trop par les sections du vaisseau ;</li>
 *   <li>monde : lecture <b>non chargeante</b> (règle R5 : chunk absent = case inconnue) ; libre = remplaçable (air, herbe
 *       haute, eau) ; en trop = nos blocs, sauf les blocs cachés (le terrain n'est jamais « en trop ») ; sections vides sautées.</li>
 * </ul>
 * Pas thread-safe (dernier chunk lu en cache) : un lecteur par comparaison.
 */
public final class GridCells {
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();

	private GridCells() {
	}

	/**
	 * Bloc du mod qui se construit : il a une liste de construction et n'est pas un bloc « caché » (têtes d'articulation du lot 1 :
	 * sans objet, créées et payées par leur base, jamais posées par une soudeuse ; une case de plan qui en porte est indicative).
	 */
	private static boolean built(BlockState state) {
		return ConstructionDefinitions.get(state) != null && !ConstructionDefinitions.isHidden(state.getBlock());
	}

	/**
	 * État constructible depuis une projection : bloc du mod qui se construit, ouvert aux joueurs
	 * ({@link ConstructionDefinitions#isAvailable(Block)} : un plan modifié à la main ne fait pas souder un bloc de test ; sa case
	 * reste indicative). Même règle au serveur et au client.
	 */
	public static boolean constructible(BlockState state) {
		return built(state) && ConstructionDefinitions.isAvailable(state.getBlock());
	}

	/** Comme {@link #constructible(BlockState)}, dans un environnement de développement ou de test ({@code testing}) ou en jeu. */
	public static boolean constructible(BlockState state, boolean testing) {
		return built(state) && ConstructionDefinitions.isAvailable(state.getBlock(), testing);
	}

	/**
	 * Règles d'une grille de vaisseau. Une case rattachée ({@link MultiCellBlock#isAttached} : rideau d'une porte de hangar fermée)
	 * n'est jamais « en trop » : les plans n'en ont pas (porte toujours planifiée ouverte).
	 */
	public static ProjectionCompare.Rules shipRules(Predicate<BlockState> constructible) {
		return new ProjectionCompare.Rules(BlockState::isAir, constructible, state -> !state.isAir() && !MultiCellBlock.isAttached(state),
			Long.MAX_VALUE);
	}

	/**
	 * Règles du monde ({@code maxScanVolume} : volume de boîte au-delà duquel les blocs en trop ne sont pas cherchés). Un bloc du mod posé
	 * là est « en trop » même s'il ne serait pas constructible par projection (bloc de test).
	 */
	public static ProjectionCompare.Rules worldRules(Predicate<BlockState> constructible, long maxScanVolume) {
		return new ProjectionCompare.Rules(GridCells::freeInWorld, constructible, GridCells::built, maxScanVolume);
	}

	/** Case libre du monde : remplaçable (air, plante, neige fine, liquide). */
	public static boolean freeInWorld(BlockState state) {
		return state.isAir() || state.canBeReplaced();
	}

	/** Lecteur des blocs d'un vaisseau. */
	public static ProjectionCompare.Reader ship(ShipBlockStorage storage) {
		return new ProjectionCompare.Reader() {
			@Override
			public BlockState get(BlockPos pos) {
				return storage.getBlockState(pos);
			}

			@Override
			public void scan(BoundingBox box, Predicate<BlockState> free, BiConsumer<BlockPos, BlockState> out) {
				for (long key : storage.sectionKeys()) {
					int ox = SectionPos.x(key) << 4;
					int oy = SectionPos.y(key) << 4;
					int oz = SectionPos.z(key) << 4;
					if (ox > box.maxX() || ox + 15 < box.minX() || oy > box.maxY() || oy + 15 < box.minY() || oz > box.maxZ() || oz + 15 < box.minZ()) {
						continue;
					}
					ShipSection section = storage.section(key);
					if (section == null || section.isEmpty()) {
						continue;
					}
					for (int y = Math.max(oy, box.minY()); y <= Math.min(oy + 15, box.maxY()); y++) {
						for (int z = Math.max(oz, box.minZ()); z <= Math.min(oz + 15, box.maxZ()); z++) {
							for (int x = Math.max(ox, box.minX()); x <= Math.min(ox + 15, box.maxX()); x++) {
								BlockState state = section.get(x & 15, y & 15, z & 15);
								if (!free.test(state)) {
									out.accept(new BlockPos(x, y, z), state);
								}
							}
						}
					}
				}
			}
		};
	}

	/** Lecteur non chargeant des blocs du monde (serveur : {@code getChunkNow} ; client : chunks reçus). */
	public static ProjectionCompare.Reader level(Level level) {
		return new LevelReader(level);
	}

	private static final class LevelReader implements ProjectionCompare.Reader {
		private final Level level;
		private long cachedKey = Long.MIN_VALUE;
		private @Nullable ChunkAccess cached;

		LevelReader(Level level) {
			this.level = level;
		}

		private @Nullable ChunkAccess chunk(int chunkX, int chunkZ) {
			long key = (long) chunkX << 32 | (chunkZ & 0xFFFFFFFFL);
			if (key != cachedKey) {
				cachedKey = key;
				cached = level instanceof ServerLevel server ? server.getChunkSource().getChunkNow(chunkX, chunkZ)
					: level.getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
			}
			return cached;
		}

		@Override
		public @Nullable BlockState get(BlockPos pos) {
			if (level.isOutsideBuildHeight(pos.getY())) {
				return AIR;
			}
			ChunkAccess chunk = chunk(pos.getX() >> 4, pos.getZ() >> 4);
			return chunk == null ? null : chunk.getBlockState(pos);
		}

		@Override
		public void scan(BoundingBox box, Predicate<BlockState> free, BiConsumer<BlockPos, BlockState> out) {
			BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
			int minY = Math.max(box.minY(), level.getMinY());
			int maxY = Math.min(box.maxY(), level.getMaxY());
			for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
				for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) {
					ChunkAccess chunk = chunk(cx, cz);
					if (chunk == null) {
						continue;
					}
					for (int sy = minY >> 4; sy <= maxY >> 4; sy++) {
						LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(sy));
						if (section.hasOnlyAir()) {
							continue;
						}
						for (int y = Math.max(minY, sy << 4); y <= Math.min(maxY, (sy << 4) + 15); y++) {
							for (int z = Math.max(box.minZ(), cz << 4); z <= Math.min(box.maxZ(), (cz << 4) + 15); z++) {
								for (int x = Math.max(box.minX(), cx << 4); x <= Math.min(box.maxX(), (cx << 4) + 15); x++) {
									BlockState state = section.getBlockState(x & 15, y & 15, z & 15);
									if (!free.test(state)) {
										out.accept(pos.set(x, y, z).immutable(), state);
									}
								}
							}
						}
					}
				}
			}
		}
	}
}
