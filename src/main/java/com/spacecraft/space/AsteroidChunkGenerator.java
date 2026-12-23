package com.spacecraft.space;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.mixin.LevelChunkSectionAccessor;
import com.spacecraft.mixin.PalettedContainerAccessor;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * Générateur des tranches de l'espace ({@code spacecraft:space}, {@code space_up<n>}, {@code space_down<n>}) : rien que des
 * astéroïdes ({@link AsteroidField}) dans le vide. Pas de surface, de grottes, de structures ni de créatures d'origine.
 * <p>Codec : {@code biome_source} et {@code slice} (indice de la tranche, facultatif, 0 par défaut : les données écrites
 * avant les tranches restent lisibles). Chaque {@code LevelStem} produit par le datagen porte le sien.
 * <p>Champ de la tranche (P6C_DESIGN, « Répartition des astéroïdes v2 ») : graine du monde commune à toutes les tranches, indice de la tranche,
 * bornes D1b fixes ({@link SpaceSlices#BLOCK_MIN_Y} à {@link SpaceSlices#BLOCK_MAX_Y}, et non celles de l'accesseur passé :
 * les blocs ne dépendent pas de l'appelant) ; les remplissages sont bornés à la hauteur de l'accesseur. Plus de couche
 * orbitale : les chunks générés avant l'étape 3 gardent leurs blocs (réinitialisation de la tranche 0, P6C_DESIGN).
 * <p>Pur et sans état mutable : la graine du champ est dérivée à chaque appel du {@link RandomState} du niveau
 * (lui-même issu de la graine du monde). Toutes les méthodes peuvent donc être appelées en parallèle, ce que
 * font les threads de génération du serveur et ceux de Distant Horizons (qui utilise aussi
 * {@link #getBaseColumn} et {@link #getBaseHeight}).
 */
public final class AsteroidChunkGenerator extends ChunkGenerator {
	public static final MapCodec<AsteroidChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		BiomeSource.CODEC.fieldOf("biome_source").forGetter(generator -> generator.biomeSource),
		Codec.INT.optionalFieldOf("slice", 0).forGetter(AsteroidChunkGenerator::slice)
	).apply(instance, instance.stable(AsteroidChunkGenerator::new)));
	/** Bornes verticales du type de dimension partagé {@code spacecraft:space} (min_y, height), D1b. */
	public static final int MIN_Y = SpaceSlices.BLOCK_MIN_Y;
	public static final int HEIGHT = SpaceSlices.BLOCK_HEIGHT;
	public static final int MAX_Y = SpaceSlices.BLOCK_MAX_Y;
	/** Graine du champ d'astéroïdes : garde l'ancien espace de noms ({@code spaceeng}, avant le renommage en SpaceCraft) pour qu'une
	 * même graine de monde donne le même champ. Ne pas renommer. */
	private static final Identifier FIELD_RANDOM = Identifier.fromNamespaceAndPath("spaceeng", "asteroid_field");
	/** Portée (blocs) de la recherche du groupe le plus proche affiché par F3. */
	private static final int DEBUG_GROUP_RANGE = 3000;

	private final int slice;

	public AsteroidChunkGenerator(BiomeSource biomeSource) {
		this(biomeSource, 0);
	}

	public AsteroidChunkGenerator(BiomeSource biomeSource, int slice) {
		super(biomeSource);
		this.slice = slice;
	}

	/** Indice de la tranche générée (0 : {@code spacecraft:space}). */
	public int slice() {
		return slice;
	}

	@Override
	protected MapCodec<? extends ChunkGenerator> codec() {
		return CODEC;
	}

	/**
	 * Champ d'astéroïdes de la tranche : graine dérivée de celle du monde (la même dans toutes les tranches), indice de la
	 * tranche, bornes D1b. Objet léger, immuable.
	 */
	public AsteroidField field(RandomState randomState) {
		long seed = randomState.getOrCreateRandomFactory(FIELD_RANDOM).at(0, 0, 0).nextLong();
		return new AsteroidField(seed, slice, MIN_Y, MAX_Y);
	}

	/**
	 * Biomes d'un chunk en génération. Avec une source à biome unique (celle des tranches), chaque section reçoit directement un
	 * conteneur à valeur unique de ce biome. Vanilla ({@code LevelChunkSection#fillBiomesFromNoise}) repart d'un conteneur du
	 * biome par défaut (plaines) et y écrit 64 fois le biome de l'espace : la palette passe à deux valeurs sur 1 bit, gardée en
	 * mémoire par le serveur puis par le client (qui la reçoit telle quelle) pour les 248 sections de chaque colonne. Même contenu,
	 * ≈ 80 octets et 4 objets de moins par section, des objets que chaque collecte jeune de G1 recopie tant que le chunk est chargé
	 * (micro-saccades, P6C_DESIGN « Micro-saccades (2026-10-17) ») ; sauvegarde identique (vanilla réduit la palette à l'emballage).
	 * Autre source de biomes : chemin vanilla.
	 */
	@Override
	public CompletableFuture<ChunkAccess> createBiomes(RandomState randomState, Blender blender, StructureManager structureManager, ChunkAccess chunk) {
		if (!(biomeSource instanceof FixedBiomeSource fixed)) {
			return super.createBiomes(randomState, blender, structureManager, chunk);
		}
		Holder<Biome> biome = fixed.getNoiseBiome(0, 0, 0);
		return CompletableFuture.supplyAsync(() -> {
			fillSingleBiome(chunk, biome);
			return chunk;
		}, Util.backgroundExecutor().forName("init_biomes"));
	}

	/** Toutes les sections du chunk reçoivent un conteneur de biomes à valeur unique {@code biome} (même stratégie qu'avant). */
	@SuppressWarnings("unchecked")
	static void fillSingleBiome(ChunkAccess chunk, Holder<Biome> biome) {
		for (LevelChunkSection section : chunk.getSections()) {
			Strategy<Holder<Biome>> strategy = ((PalettedContainerAccessor<Holder<Biome>>) section.getBiomes()).spacecraft$strategy();
			((LevelChunkSectionAccessor) (Object) section).spacecraft$setBiomes(new PalettedContainer<>(biome, strategy));
		}
	}

	/**
	 * Aucune décoration : le biome de l'espace n'a ni feature ni structure (rien n'est jamais placé). Vanilla parcourait quand même,
	 * pour chaque chunk, les biomes des 248 sections de ses 9 voisins et la liste des structures à chaque étape (≈ 4 % des
	 * échantillons des fils de fond en vol, JFR) ; Distant Horizons l'appelle aussi (étape « features »).
	 */
	@Override
	public void applyBiomeDecoration(WorldGenLevel level, ChunkAccess chunk, StructureManager structureManager) {
	}

	/**
	 * Remplissage hors de la file de génération : en 26.1, les étapes de génération passent l'une après l'autre
	 * dans un exécuteur consécutif (« worldgen ») ; comme vanilla, on déporte le calcul sur l'exécuteur de fond
	 * pour que les chunks se remplissent en parallèle.
	 */
	@Override
	public CompletableFuture<ChunkAccess> fillFromNoise(Blender blender, RandomState randomState, StructureManager structureManager, ChunkAccess chunk) {
		return CompletableFuture.supplyAsync(() -> fill(randomState, chunk), Util.backgroundExecutor().forName("spacecraft_asteroids"));
	}

	private ChunkAccess fill(RandomState randomState, ChunkAccess chunk) {
		ChunkPos pos = chunk.getPos();
		int x0 = pos.getMinBlockX();
		int z0 = pos.getMinBlockZ();
		Heightmap oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
		Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
		// Écriture directe dans les sections sans détecteur de concurrence, comme NoiseBasedChunkGenerator :
		// le chunk en génération n'appartient qu'à cette tâche.
		field(randomState).fill(x0, z0, x0 + 15, z0 + 15, chunk.getMinY(), chunk.getMaxY(), (x, y, z, material) -> {
			BlockState state = AsteroidPalette.state(material);
			chunk.getSection(chunk.getSectionIndex(y)).setBlockState(x & 15, y & 15, z & 15, state, false);
			oceanFloor.update(x & 15, y, z & 15, state);
			worldSurface.update(x & 15, y, z & 15, state);
		});
		return chunk;
	}

	/** Tous les matériaux d'astéroïde sont pleins et opaques : la hauteur est la même pour tous les types. */
	@Override
	public int getBaseHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor heightAccessor, RandomState randomState) {
		int top = field(randomState).topSolidY(x, z, heightAccessor.getMinY(), heightAccessor.getMaxY());
		return top == Integer.MIN_VALUE ? heightAccessor.getMinY() : top + 1;
	}

	@Override
	public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor heightAccessor, RandomState randomState) {
		int minY = heightAccessor.getMinY();
		BlockState[] column = new BlockState[heightAccessor.getHeight()];
		Arrays.fill(column, Blocks.AIR.defaultBlockState());
		field(randomState).fill(x, z, x, z, minY, heightAccessor.getMaxY(),
			(bx, by, bz, material) -> column[by - minY] = AsteroidPalette.state(material));
		return new NoiseColumn(minY, column);
	}

	/**
	 * Débogage (F3) : cellule (x, Y global, z), tranche, Y global, facteur de densité local, et le groupe le plus proche à moins
	 * de {@value #DEBUG_GROUP_RANGE} blocs (type, centre, nombre d'astéroïdes, distance).
	 */
	@Override
	public void addDebugScreenInfo(List<String> result, RandomState randomState, BlockPos feetPos) {
		AsteroidField field = field(randomState);
		double globalY = SpaceSlices.toGlobalY(slice, feetPos.getY());
		List<AsteroidField.Group> near = field.groupsNear(feetPos.getX() + 0.5, feetPos.getY() + 0.5, feetPos.getZ() + 0.5, DEBUG_GROUP_RANGE);
		String content;
		if (near.isEmpty()) {
			content = "no group within " + DEBUG_GROUP_RANGE + " m";
		} else {
			AsteroidField.Group group = near.getFirst();
			content = String.format(Locale.ROOT, "nearest group %s at %.0f %.0f %.0f, %d asteroids, %.0f m away (%d within %d m)",
				group.kind().name().toLowerCase(Locale.ROOT), group.centerX(), group.centerY(), group.centerZ(), group.members().size(),
				group.distanceTo(feetPos.getX() + 0.5, feetPos.getY() + 0.5, feetPos.getZ() + 0.5), near.size(), DEBUG_GROUP_RANGE);
		}
		result.add(String.format(Locale.ROOT, "Asteroid field cell %d %d %d, slice %d, global Y %.0f, density x%.2f, %s",
			AsteroidField.cellOf(feetPos.getX()), AsteroidField.cellOf(globalY), AsteroidField.cellOf(feetPos.getZ()), slice, globalY,
			field.density(feetPos.getX(), globalY, feetPos.getZ()), content));
	}

	@Override
	public void applyCarvers(WorldGenRegion region, long seed, RandomState randomState, BiomeManager biomeManager,
		StructureManager structureManager, ChunkAccess chunk) {
	}

	@Override
	public void buildSurface(WorldGenRegion level, StructureManager structureManager, RandomState randomState, ChunkAccess protoChunk) {
	}

	@Override
	public void spawnOriginalMobs(WorldGenRegion worldGenRegion) {
	}

	@Override
	public int getGenDepth() {
		return HEIGHT;
	}

	/** Pas d'océan : niveau de la mer au fond du monde. */
	@Override
	public int getSeaLevel() {
		return MIN_Y;
	}

	@Override
	public int getMinY() {
		return MIN_Y;
	}
}
