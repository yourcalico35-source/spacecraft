package com.spacecraft.ship.collision;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.jspecify.annotations.Nullable;

/**
 * {@link CollisionWorld} adossé à un {@link Level}, sans jamais charger de chunk : seuls les chunks déjà
 * complets ({@code getChunkNow}) sont lus. Les chunks trouvés sont mémorisés (petit cache à correspondance
 * directe) : une instance ne doit servir que pendant un tick, un chunk pouvant être déchargé entre deux ticks.
 *
 * <p>Corps simulés ({@link #forSimulation}) : un chunk dont les blocs sont lisibles mais dont les entités ne sont pas encore
 * chargées compte comme indisponible. Le chunk complet est promu côté entités un peu plus tard (tâche du fil serveur) ; un
 * vaisseau qui y entrerait entre-temps serait masqué par vanilla (plus suivi, introuvable par son UUID) et un groupe
 * amarré ou articulé perdrait ce membre. Le vaisseau gèle donc un tick ou deux au front de chargement, vitesse conservée.
 *
 * <p>Les formes à contexte dynamique (échafaudage, boîte de Shulker ouverte…) sont évaluées hors contexte
 * ({@code EmptyBlockGetter}) : jamais de lecture du monde par position depuis la physique.
 */
public final class LevelCollisionWorld implements CollisionWorld {
	private static final int CACHE_SIZE = 16;

	private final Level level;
	private final boolean requireEntities;
	private final int minY;
	private final int maxY;
	private final long[] cachedKeys = new long[CACHE_SIZE];
	private final @Nullable LevelChunk[] cachedChunks = new LevelChunk[CACHE_SIZE];
	private final boolean[] cachedValid = new boolean[CACHE_SIZE];
	private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

	public LevelCollisionWorld(Level level) {
		this(level, false);
	}

	private LevelCollisionWorld(Level level, boolean requireEntities) {
		this.level = level;
		this.requireEntities = requireEntities;
		this.minY = level.getMinY();
		this.maxY = level.getMaxY();
	}

	/**
	 * Chunk prêt pour un vaisseau simulé : complet (lecture non chargeante) et entités chargées. « Entités chargées » implique
	 * que la visibilité des entités a été posée (leur chargement est demandé à ce moment-là) : un vaisseau qui y entre reste
	 * suivi et trouvable par UUID.
	 */
	public static boolean simulationReady(ServerLevel level, int chunkX, int chunkZ) {
		return level.getChunkSource().getChunkNow(chunkX, chunkZ) != null && level.areEntitiesLoaded(ChunkPos.pack(chunkX, chunkZ));
	}

	/** Monde des corps simulés : exige aussi les entités du chunk chargées (voir la classe). */
	public static LevelCollisionWorld forSimulation(Level level) {
		return new LevelCollisionWorld(level, true);
	}

	@Override
	public Region scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		int lowY = Math.max(minY, this.minY);
		int highY = Math.min(maxY, this.maxY);
		boolean blocks = false;
		for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
			for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
				LevelChunk chunk = chunk(cx, cz);
				if (chunk == null) {
					return Region.UNAVAILABLE;
				}
				if (blocks || lowY > highY) {
					continue;
				}
				for (int index = chunk.getSectionIndex(lowY); index <= chunk.getSectionIndex(highY); index++) {
					if (!chunk.getSection(index).hasOnlyAir()) {
						blocks = true;
						break;
					}
				}
			}
		}
		return blocks ? Region.BLOCKS : Region.EMPTY;
	}

	@Override
	public @Nullable PalettedContainer<BlockState> statesAt(int x, int y, int z) {
		LevelChunk chunk = y < minY || y > maxY ? null : chunk(x >> 4, z >> 4);
		return chunk == null ? null : chunk.getSection(chunk.getSectionIndex(y)).getStates();
	}

	@Override
	public BlockBoxes boxesAt(int x, int y, int z) {
		if (y < minY || y > maxY) {
			return BlockBoxes.EMPTY;
		}
		LevelChunk chunk = chunk(x >> 4, z >> 4);
		if (chunk == null) {
			return BlockBoxes.UNKNOWN;
		}
		LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
		if (section.hasOnlyAir()) {
			return BlockBoxes.EMPTY;
		}
		BlockState state = section.getBlockState(x & 15, y & 15, z & 15);
		return state.isAir() ? BlockBoxes.EMPTY : BlockBoxes.of(state, cursor.set(x, y, z));
	}

	/** Bloc de la case, lu comme {@link #boxesAt} ; null hors du monde ou dans un chunk indisponible. */
	public @Nullable BlockState stateAt(int x, int y, int z) {
		LevelChunk chunk = y < minY || y > maxY ? null : chunk(x >> 4, z >> 4);
		return chunk == null ? null : chunk.getSection(chunk.getSectionIndex(y)).getBlockState(x & 15, y & 15, z & 15);
	}

	/** Surface pour les roues : lue comme {@link #boxesAt}, neutre hors du monde, dans un chunk indisponible ou dans l'air. */
	@Override
	public Surface surfaceAt(int x, int y, int z) {
		if (y < minY || y > maxY) {
			return Surface.NEUTRAL;
		}
		LevelChunk chunk = chunk(x >> 4, z >> 4);
		if (chunk == null) {
			return Surface.NEUTRAL;
		}
		LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
		if (section.hasOnlyAir()) {
			return Surface.NEUTRAL;
		}
		BlockState state = section.getBlockState(x & 15, y & 15, z & 15);
		return state.isAir() ? Surface.NEUTRAL : Surface.of(state);
	}

	/** Chunk complet déjà chargé, ou null ; jamais de chargement. */
	private @Nullable LevelChunk chunk(int cx, int cz) {
		long key = ChunkPos.pack(cx, cz);
		int slot = (int) ((key ^ (key >>> 29)) & (CACHE_SIZE - 1));
		if (cachedValid[slot] && cachedKeys[slot] == key) {
			return cachedChunks[slot];
		}
		LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
		if (chunk != null && requireEntities && level instanceof ServerLevel serverLevel && !serverLevel.areEntitiesLoaded(key)) {
			chunk = null;
		}
		cachedKeys[slot] = key;
		cachedChunks[slot] = chunk;
		cachedValid[slot] = true;
		return chunk;
	}
}
