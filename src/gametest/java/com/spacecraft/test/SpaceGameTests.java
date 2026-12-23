package com.spacecraft.test;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.spacecraft.SpaceCraft;
import com.spacecraft.core.OreType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.ship.physics.GravityField;
import com.spacecraft.space.Asteroid;
import com.spacecraft.space.AsteroidChunkGenerator;
import com.spacecraft.space.AsteroidField;
import com.spacecraft.space.ChunkPacking;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.SpaceGravity;
import com.spacecraft.space.SpaceRules;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.survival.Breathability;
import com.spacecraft.survival.SuitSettings;
import java.io.IOException;
import java.io.Reader;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Données et générateur de l'espace côté serveur. Le serveur de GameTest ne charge pas les dimensions des
 * packs de données (il ne garde que celles du préréglage « plat ») : les dimensions elles-mêmes, leur chargement
 * et l'arrivée sont vérifiés par {@code SpaceClientGameTest} et {@code SpaceSliceClientGameTest}, sur un vrai monde solo.
 * Ici, on teste le type de dimension et le biome chargés depuis les données, les 15 dimensions (tranches) du pack décodées
 * comme le fait le serveur, puis le générateur sur un chunk en cours de génération ({@link ProtoChunk}), et enfin les
 * règles de l'espace sur la correspondance de tranches de test (End = tranche 0, Nether = tranche 1).
 *
 * <p>Bornes (P6c, D1b) : chunks de {@link SpaceSlices#BLOCK_MIN_Y} à {@link SpaceSlices#BLOCK_MAX_Y} ; champ par tranche
 * (P6C_DESIGN, « Répartition des astéroïdes v2 ») : astéroïde de départ en (0, {@value AsteroidField#START_CENTER_Y}, 0) en
 * tranche 0 seulement, groupes d'astéroïdes ailleurs, aucun bloc dans les bandes de frontière ({@value AsteroidField#SLICE_MARGIN}
 * blocs sous le plafond et au-dessus du fond de chaque tranche).
 */
public class SpaceGameTests {
	private static final long SEED = 20_261_002L;
	/** Lot isolé : End = tranche 0, Nether = tranche 1 ({@code SettingEnvironment}, réglage {@code space_slices}). */
	private static final String SPACE_SLICES = "spacecraft-test:space_slices";
	/** Portée (blocs) de la recherche du groupe d'astéroïdes le plus proche de l'origine d'une tranche. */
	private static final double NEAREST_GROUP_RANGE = 8_000;

	/** Type de dimension, biome et générateur enregistrés tels que prévus. */
	@GameTest
	public void spaceDataLoads(GameTestHelper helper) {
		var registries = helper.getLevel().registryAccess();
		DimensionType type = registries.lookupOrThrow(Registries.DIMENSION_TYPE).getValueOrThrow(SpaceDimensions.SPACE_TYPE);
		helper.assertValueEqual(type.minY(), SpaceSlices.BLOCK_MIN_Y, "min_y (D1b)");
		helper.assertValueEqual(type.height(), SpaceSlices.BLOCK_HEIGHT, "height (D1b)");
		helper.assertValueEqual(type.logicalHeight(), SpaceSlices.BLOCK_HEIGHT, "logical_height");
		helper.assertValueEqual(AsteroidChunkGenerator.MIN_Y, SpaceSlices.BLOCK_MIN_Y, "bornes du générateur");
		helper.assertTrue(type.hasFixedTime() && !type.hasSkyLight() && !type.hasCeiling(), "temps fixe, sans lumière du ciel ni plafond");
		helper.assertValueEqual(type.skybox(), DimensionType.Skybox.OVERWORLD, "skybox");

		Biome biome = registries.lookupOrThrow(Registries.BIOME).getValueOrThrow(SpaceDimensions.SPACE_BIOME);
		helper.assertFalse(biome.hasPrecipitation(), "pas de précipitations");
		for (MobCategory category : MobCategory.values()) {
			helper.assertTrue(biome.getMobSettings().getMobs(category).isEmpty(), "aucune créature " + category);
		}
		helper.assertTrue(biome.getGenerationSettings().features().stream().allMatch(step -> step.size() == 0), "aucune feature");
		helper.assertTrue(BuiltInRegistries.CHUNK_GENERATOR.containsKey(SpaceCraft.id("asteroids")), "générateur enregistré");
		helper.succeed();
	}

	/**
	 * Les 15 dimensions du pack de données ({@code data/spacecraft/dimension/space*.json}, produites par le datagen), décodées
	 * par {@link LevelStem#CODEC} avec les registres du serveur comme au chargement d'un monde : une par tranche de
	 * −{@value SpaceSlices#SLICES_PER_SIDE} à +{@value SpaceSlices#SLICES_PER_SIDE}, type partagé, générateur d'astéroïdes
	 * portant l'indice de la tranche (absent du fichier de la tranche 0 : valeur par défaut).
	 */
	@GameTest
	public void sliceDimensionsDecode(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, helper.getLevel().registryAccess());
		Map<Identifier, Resource> files = server.getResourceManager().listResources("dimension",
			id -> id.getNamespace().equals(SpaceCraft.MOD_ID) && id.getPath().endsWith(".json"));
		TreeMap<Integer, String> slices = new TreeMap<>();
		List<String> problems = new ArrayList<>();
		for (Map.Entry<Identifier, Resource> file : files.entrySet()) {
			String path = file.getKey().getPath();
			String name = path.substring("dimension/".length(), path.length() - ".json".length());
			OptionalInt expected = SpaceSlices.indexOfPath(name);
			JsonElement json;
			try (Reader reader = file.getValue().openAsReader()) {
				json = JsonParser.parseReader(reader);
			} catch (IOException e) {
				problems.add(name + " illisible : " + e);
				continue;
			}
			LevelStem stem = LevelStem.CODEC.parse(ops, json).resultOrPartial(error -> problems.add(name + " : " + error)).orElse(null);
			if (stem == null) {
				continue;
			}
			if (expected.isEmpty()) {
				problems.add("dimension inattendue " + name);
			} else if (!stem.type().is(SpaceDimensions.SPACE_TYPE)) {
				problems.add(name + " : type " + stem.type());
			} else if (!(stem.generator() instanceof AsteroidChunkGenerator generator) || generator.slice() != expected.getAsInt()) {
				problems.add(name + " : générateur " + stem.generator());
			} else {
				slices.put(expected.getAsInt(), name);
			}
		}
		helper.assertTrue(problems.isEmpty(), "dimensions incorrectes : " + problems);
		helper.assertValueEqual(slices.size(), SpaceSlices.DEFAULT_RANGE.count(), "nombre de tranches " + slices.values());
		helper.assertValueEqual(slices.firstKey(), SpaceSlices.DEFAULT_RANGE.lowest(), "tranche la plus basse");
		helper.assertValueEqual(slices.lastKey(), SpaceSlices.DEFAULT_RANGE.highest(), "tranche la plus haute");
		SpaceCraft.LOGGER.info("[SpaceTest] {} dimensions de tranche décodées : {}", slices.size(), slices.values());
		helper.succeed();
	}

	/**
	 * Le générateur remplit un chunk en génération (tranche 0, chunk de l'origine, bornes D1b) : sol sous l'arrivée, minerais
	 * du mod sur l'astéroïde de départ, cartes de hauteur, rien dans les bandes de frontière. Puis, comme Distant Horizons hors
	 * du thread serveur, colonnes de base et hauteurs demandées en parallèle sur 8 threads : identiques au chunk généré.
	 */
	@GameTest(maxTicks = 100)
	public void generatorFillsChunkAndAnswersConcurrently(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Holder<Biome> biome = level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(SpaceDimensions.SPACE_BIOME);
		AsteroidChunkGenerator generator = new AsteroidChunkGenerator(new FixedBiomeSource(biome));
		RandomState randomState = randomState(level);
		LevelHeightAccessor height = LevelHeightAccessor.create(AsteroidChunkGenerator.MIN_Y, AsteroidChunkGenerator.HEIGHT);

		ProtoChunk chunk = generate(level, generator, randomState, height, new ChunkPos(0, 0));
		int arrival = AsteroidField.ARRIVAL_SCAN_TOP;
		while (arrival > AsteroidField.START_CENTER_Y - 30 && chunk.getBlockState(new BlockPos(0, arrival, 0)).isAir()) {
			arrival--;
		}
		helper.assertTrue(arrival >= AsteroidField.START_CENTER_Y + 10 && arrival <= AsteroidField.START_CENTER_Y + 18,
			"sommet de l'astéroïde de départ : " + arrival);
		int modOres = 0;
		for (BlockPos pos : BlockPos.betweenClosed(0, AsteroidField.START_CENTER_Y - 18, 0, 15, AsteroidField.START_CENTER_Y + 22, 15)) {
			modOres += isModOre(chunk.getBlockState(pos).getBlock()) ? 1 : 0;
		}
		helper.assertTrue(modOres > 20, "minerais du mod dans le chunk d'arrivée : " + modOres);

		List<String> errors = compareConcurrently(helper, generator, randomState, height, chunk, 3);
		helper.assertTrue(errors.isEmpty(), "écarts entre générateur et chunk : " + errors.stream().limit(5).toList());
		helper.assertTrue(onlyAirInFrontierBands(chunk), "blocs dans les bandes de frontière");
		SpaceCraft.LOGGER.info("[SpaceTest] chunk d'arrivée : sommet y = {}, {} blocs de minerai du mod", arrival, modOres);
		helper.succeed();
	}

	/**
	 * Générateur de chaque tranche (codec : indice gardé à l'aller-retour, 0 par défaut), {@link ProtoChunk} aux bornes D1b
	 * dans les tranches 0, +3 et −7 : le chunk de l'origine n'a l'astéroïde de départ qu'en tranche 0 (zone vide ailleurs) ;
	 * le chunk au centre du plus gros astéroïde du groupe le plus proche de l'origine de chaque tranche est rempli exactement comme
	 * le champ de cette tranche (colonnes de base et hauteurs, en parallèle), sans bloc dans les bandes de frontière ; les groupes
	 * sont propres à chaque tranche.
	 */
	@GameTest(maxTicks = 200)
	public void generatorPerSlice(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Holder<Biome> biome = level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(SpaceDimensions.SPACE_BIOME);
		RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, level.registryAccess());
		AsteroidChunkGenerator upper = new AsteroidChunkGenerator(new FixedBiomeSource(biome), 3);
		JsonElement encoded = AsteroidChunkGenerator.CODEC.codec().encodeStart(ops, upper).getOrThrow();
		helper.assertValueEqual(encoded.getAsJsonObject().get("slice").getAsInt(), 3, "indice écrit");
		helper.assertValueEqual(AsteroidChunkGenerator.CODEC.codec().parse(ops, encoded).getOrThrow().slice(), 3, "indice relu");
		encoded.getAsJsonObject().remove("slice");
		helper.assertValueEqual(AsteroidChunkGenerator.CODEC.codec().parse(ops, encoded).getOrThrow().slice(), 0, "indice par défaut");

		RandomState randomState = randomState(level);
		LevelHeightAccessor height = LevelHeightAccessor.create(SpaceSlices.BLOCK_MIN_Y, SpaceSlices.BLOCK_HEIGHT);
		int[] slices = {0, 3, -7};
		List<String> report = new ArrayList<>();
		for (int slice : slices) {
			AsteroidChunkGenerator generator = new AsteroidChunkGenerator(new FixedBiomeSource(biome), slice);
			AsteroidField field = generator.field(randomState);
			helper.assertValueEqual(field.slice(), slice, "tranche du champ");

			ProtoChunk origin = generate(level, generator, randomState, height, new ChunkPos(0, 0));
			helper.assertValueEqual(origin.getMinY(), SpaceSlices.BLOCK_MIN_Y, "plus bas bloc du chunk");
			helper.assertValueEqual(origin.getMaxY(), SpaceSlices.BLOCK_MAX_Y, "plus haut bloc du chunk");
			helper.assertValueEqual(field.startAsteroids().size(), slice == 0 ? 2 : 0, "astéroïdes de départ en tranche " + slice);
			int startZone = 0;
			for (BlockPos pos : BlockPos.betweenClosed(0, AsteroidField.START_CENTER_Y - 30, 0, 15, AsteroidField.ARRIVAL_SCAN_TOP, 15)) {
				startZone += origin.getBlockState(pos).isAir() ? 0 : 1;
			}
			helper.assertTrue(slice == 0 ? startZone > 1000 : startZone == 0, "zone de départ en tranche " + slice + " : " + startZone + " blocs");
			helper.assertTrue(slice == 0 || sections(origin) == 0, "chunk de l'origine vide hors de la tranche 0");

			List<AsteroidField.Group> near = field.groupsNear(0.5, 0.5, 0.5, NEAREST_GROUP_RANGE);
			if (near.isEmpty()) {
				throw helper.assertionException("aucun groupe à moins de " + NEAREST_GROUP_RANGE + " blocs de l'origine en tranche " + slice);
			}
			AsteroidField.Group group = near.getFirst();
			Asteroid largest = group.largest();
			ChunkPos through = new ChunkPos(Math.floorDiv((int) Math.floor(largest.centerX()), 16), Math.floorDiv((int) Math.floor(largest.centerZ()), 16));
			ProtoChunk chunk = generate(level, generator, randomState, height, through);
			int sections = sections(chunk);
			helper.assertValueEqual(chunk.getMinY(), SpaceSlices.BLOCK_MIN_Y, "plus bas bloc du chunk du groupe");
			helper.assertTrue(sections > 0, "chunk du groupe vide en tranche " + slice);
			helper.assertTrue(onlyAirInFrontierBands(chunk), "blocs dans les bandes de frontière, tranche " + slice);
			BlockPos core = BlockPos.containing(largest.centerX(), largest.centerY(), largest.centerZ());
			helper.assertTrue(!chunk.getBlockState(core).isAir(), "cœur de l'astéroïde plein en tranche " + slice + " : " + core.toShortString());
			List<String> errors = compareConcurrently(helper, generator, randomState, height, chunk, 1);
			helper.assertTrue(errors.isEmpty(), "écarts entre générateur et chunk, tranche " + slice + " : " + errors.stream().limit(5).toList());
			for (int other : slices) {
				AsteroidField otherField = new AsteroidChunkGenerator(new FixedBiomeSource(biome), other).field(randomState);
				boolean same = otherField.groupsNear(group.centerX(), group.centerY(), group.centerZ(), 1.0).stream()
					.anyMatch(candidate -> candidate.centerX() == group.centerX() && candidate.centerZ() == group.centerZ());
				helper.assertTrue(other == slice || !same, "même groupe en tranches " + slice + " et " + other);
			}
			report.add(String.format(Locale.ROOT, "tranche %d : groupe %s de la cellule (%d, %d, %d) en %.0f %.0f %.0f (Y global %.0f), à %.0f blocs de"
					+ " l'origine, rayon %.0f, %d astéroïdes, %d sections non vides", slice, group.kind(), group.cellX(), group.cellY(), group.cellZ(),
				group.centerX(), group.centerY(), group.centerZ(), group.globalY(), group.distanceTo(0.5, 0.5, 0.5), group.radius(), group.members().size(),
				sections));
		}
		SpaceCraft.LOGGER.info("[SpaceTest] {}", report);
		helper.succeed();
	}

	private static RandomState randomState(ServerLevel level) {
		return RandomState.create(NoiseGeneratorSettings.dummy(), level.registryAccess().lookupOrThrow(Registries.NOISE), SEED);
	}

	private static ProtoChunk generate(ServerLevel level, AsteroidChunkGenerator generator, RandomState randomState, LevelHeightAccessor height,
		ChunkPos pos) {
		ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, level.palettedContainerFactory(), null);
		generator.fillFromNoise(null, randomState, null, chunk).join();
		return chunk;
	}

	private static int sections(ProtoChunk chunk) {
		int sections = 0;
		for (int index = 0; index < chunk.getSectionsCount(); index++) {
			sections += chunk.getSection(index).hasOnlyAir() ? 0 : 1;
		}
		return sections;
	}

	/** Colonnes de base et hauteurs des 256 colonnes du chunk, {@code rounds} fois, sur 8 threads : les écarts trouvés. */
	private static List<String> compareConcurrently(GameTestHelper helper, AsteroidChunkGenerator generator, RandomState randomState,
		LevelHeightAccessor height, ProtoChunk chunk, int rounds) {
		ExecutorService pool = Executors.newFixedThreadPool(8);
		List<String> errors = new ArrayList<>();
		try {
			List<Future<String>> results = new ArrayList<>();
			for (int round = 0; round < rounds; round++) {
				for (int x = 0; x < 16; x++) {
					for (int z = 0; z < 16; z++) {
						int columnX = chunk.getPos().getMinBlockX() + x;
						int columnZ = chunk.getPos().getMinBlockZ() + z;
						results.add(pool.submit(() -> compareColumn(generator, randomState, height, chunk, columnX, columnZ)));
					}
				}
			}
			for (Future<String> result : results) {
				String error = result.get();
				if (error != null) {
					errors.add(error);
				}
			}
		} catch (Exception e) {
			throw helper.assertionException("Appel concurrent du générateur en échec : " + e);
		} finally {
			pool.shutdownNow();
		}
		return errors;
	}

	/**
	 * Les bandes de frontière (les {@value AsteroidField#SLICE_MARGIN} blocs au-dessus du fond et sous le plafond : des
	 * sections entières avec les bornes D1b) ne contiennent que de l'air.
	 */
	private static boolean onlyAirInFrontierBands(ProtoChunk chunk) {
		int lowest = chunk.getMinY() + AsteroidField.SLICE_MARGIN;
		int highest = chunk.getMaxY() - AsteroidField.SLICE_MARGIN;
		for (int index = 0; index < chunk.getSectionsCount(); index++) {
			int bottom = chunk.getSectionYFromSectionIndex(index) * 16;
			if (bottom + 15 < lowest || bottom > highest) {
				if (!chunk.getSection(index).hasOnlyAir()) {
					return false;
				}
			} else if (bottom < lowest || bottom + 15 > highest) {
				for (BlockPos pos : BlockPos.betweenClosed(chunk.getPos().getMinBlockX(), bottom, chunk.getPos().getMinBlockZ(),
					chunk.getPos().getMaxBlockX(), bottom + 15, chunk.getPos().getMaxBlockZ())) {
					if ((pos.getY() < lowest || pos.getY() > highest) && !chunk.getBlockState(pos).isAir()) {
						return false;
					}
				}
			}
		}
		return true;
	}

	/**
	 * Correspondance de tranches de test (le serveur de GameTest n'a pas l'espace) : l'End est la tranche 0, le Nether la
	 * tranche 1 ; elle remplace la règle du nom (la vraie clé {@code spacecraft:space} n'est plus une tranche). Indices, plage,
	 * niveaux, voisinage en boucle verticale (deux tranches) ; puis les règles de l'espace dans ces deux dimensions, l'overworld intact : air irrespirable et vide, gravité
	 * naturelle nulle des entités (M3) et des vaisseaux, pas de pluie (M12).
	 */
	@GameTest(environment = SPACE_SLICES)
	public void sliceOverrideResolves(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		ServerLevel end = server.getLevel(Level.END);
		ServerLevel nether = server.getLevel(Level.NETHER);
		helper.assertTrue(end != null && nether != null, "End et Nether chargés");
		helper.assertValueEqual(SpaceSliceLevels.indexOf(end), OptionalInt.of(0), "End = tranche 0");
		helper.assertValueEqual(SpaceSliceLevels.indexOf(nether), OptionalInt.of(1), "Nether = tranche 1");
		helper.assertValueEqual(SpaceSliceLevels.indexOf(helper.getLevel()), OptionalInt.empty(), "overworld");
		helper.assertValueEqual(SpaceSliceLevels.indexOf(SpaceDimensions.SPACE), OptionalInt.empty(), "vraie clé remplacée");
		helper.assertTrue(new SpaceSlices.Range(0, 1).equals(SpaceSliceLevels.range()), "plage : " + SpaceSliceLevels.range());
		helper.assertTrue(SpaceSliceLevels.level(server, 0) == end && SpaceSliceLevels.level(server, 1) == nether, "niveaux des tranches");
		helper.assertTrue(SpaceSliceLevels.level(server, 2) == null && SpaceSliceLevels.level(server, -1) == null, "tranches absentes");
		// Boucle verticale avec le nombre de tranches de la correspondance (2) : l'autre tranche est au-dessus et au-dessous.
		SpaceSlices.Range range = SpaceSliceLevels.range();
		helper.assertTrue(range.neighbour(0, 1) == 1 && range.neighbour(0, -1) == 1 && range.neighbour(1, 1) == 0 && range.neighbour(1, -1) == 0,
			"voisinage bouclé de la correspondance de test");
		helper.assertTrue(range.crossesLoop(0, -1) && range.crossesLoop(1, 1) && !range.crossesLoop(0, 1), "passages par la boucle");
		helper.assertValueEqual(range.loopHeight(), 2.0 * SpaceSlices.PITCH, "hauteur de la boucle");
		helper.assertTrue(SpaceRules.isSpaceLike(end) && SpaceRules.isSpaceLike(nether), "comme l'espace");
		helper.assertFalse(SpaceRules.isSpaceLike(helper.getLevel()), "overworld intact");

		helper.assertFalse(Breathability.isBreathable(Level.NETHER, 64), "air du Nether irrespirable");
		helper.assertFalse(Breathability.isBreathable(Level.END, 64), "air de l'End irrespirable");
		helper.assertTrue(Breathability.isBreathable(Level.OVERWORLD, 64), "air de l'overworld");
		helper.assertValueEqual(AtmosphereModel.density(Level.NETHER, 64), 0.0, "vide (Nether)");
		helper.assertValueEqual(EntityGravity.factor(Level.END, 64), SuitSettings.spaceGravityFactor, "gravité naturelle (End)");
		helper.assertValueEqual(GravityField.magnitude(nether, 64), 0.0, "gravité des vaisseaux (Nether)");
		LivingEntity pig = EntityTypes.PIG.create(nether, EntitySpawnReason.COMMAND);
		helper.assertTrue(pig != null, "cochon créé");
		helper.assertValueEqual(pig.getGravity(), 0.0, "gravité effective d'une entité (M3)");

		float rain = end.getRainLevel(1.0F);
		end.setRainLevel(1.0F);
		try {
			helper.assertValueEqual(end.getRainLevel(1.0F), 0.0F, "pas de pluie (M12)");
		} finally {
			end.setRainLevel(rain);
		}
		helper.succeed();
	}

	private static String compareColumn(AsteroidChunkGenerator generator, RandomState randomState, LevelHeightAccessor height,
		ProtoChunk chunk, int x, int z) {
		NoiseColumn column = generator.getBaseColumn(x, z, height, randomState);
		for (int y = height.getMinY(); y <= height.getMaxY(); y++) {
			BlockState expected = chunk.getBlockState(new BlockPos(x, y, z));
			BlockState generated = column.getBlock(y);
			if (expected != generated) {
				return x + "," + y + "," + z + " : chunk " + expected + ", colonne " + generated;
			}
		}
		int base = generator.getBaseHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, height, randomState);
		int surface = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) + 1;
		return base == surface ? null : "hauteur " + x + "," + z + " : chunk " + surface + ", générateur " + base;
	}

	private static boolean isModOre(Block block) {
		for (OreType ore : OreType.values()) {
			if (block == ModBlocks.ore(ore) || block == ModBlocks.deepslateOre(ore)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Attributs de chute dans l'espace (P5 : la gravité elle-même passe par M3) : l'attribut {@code gravity} n'est plus
	 * touché ; en apesanteur (facteur 0, réglage par défaut) aucune chute ne blesse ; avec un facteur 1/6, chutes
	 * équivalentes en énergie. Posés dans l'espace, retirés ailleurs, sans laisser de trace.
	 */
	@GameTest
	public void spaceGravityModifiers(GameTestHelper helper) {
		LivingEntity pig = EntityTypes.PIG.create(helper.getLevel(), EntitySpawnReason.COMMAND);
		helper.assertTrue(pig != null, "cochon créé");
		helper.assertValueEqual(SuitSettings.spaceGravityFactor, 0.0, "apesanteur par défaut dans l'espace");
		SpaceGravity.update(pig, true);
		SpaceGravity.update(pig, true);
		helper.assertValueEqual(round(pig.getAttributeValue(Attributes.GRAVITY)), round(0.08), "attribut de gravité inchangé");
		helper.assertValueEqual(round(pig.getAttributeValue(Attributes.SAFE_FALL_DISTANCE)), round(3.0), "chute sans dégâts (facteur nul)");
		helper.assertValueEqual(round(pig.getAttributeValue(Attributes.FALL_DAMAGE_MULTIPLIER)), round(0.0), "aucun dégât de chute en apesanteur");
		double before = SuitSettings.spaceGravityFactor;
		SuitSettings.spaceGravityFactor = 1.0 / 6.0;
		try {
			SpaceGravity.update(pig, true);
			helper.assertValueEqual(round(pig.getAttributeValue(Attributes.SAFE_FALL_DISTANCE)), round(18.0), "chute sans dégâts (1/6 g)");
			helper.assertValueEqual(round(pig.getAttributeValue(Attributes.FALL_DAMAGE_MULTIPLIER)), round(1.0 / 6.0), "dégâts de chute (1/6 g)");
		} finally {
			SuitSettings.spaceGravityFactor = before;
		}
		SpaceGravity.update(pig, false);
		helper.assertValueEqual(round(pig.getAttributeValue(Attributes.GRAVITY)), round(0.08), "gravité rétablie");
		helper.assertValueEqual(round(pig.getAttributeValue(Attributes.SAFE_FALL_DISTANCE)), round(3.0), "chute rétablie");
		helper.assertValueEqual(round(pig.getAttributeValue(Attributes.FALL_DAMAGE_MULTIPLIER)), round(1.0), "dégâts rétablis");
		helper.succeed();
	}

	/**
	 * M15 (micro-saccades, P6C_DESIGN « Micro-saccades (2026-10-17) ») : un conteneur de section à valeur unique (section vide) est
	 * sauvegardé par le raccourci, à l'identique du chemin vanilla (même conteneur uniforme gardé sur 1 bit : NBT égal) et relu
	 * tel quel ; les 248 sections vides d'une colonne de tranche s'emballent sans le tableau de 16 Ko par section (vanilla :
	 * ≥ 4 Mo alloués, mesuré ici sur le fil du test).
	 */
	@GameTest
	public void emptySectionsPackWithoutReencoding(GameTestHelper helper) {
		PalettedContainerFactory factory = PalettedContainerFactory.create(helper.getLevel().registryAccess());
		BlockState air = Blocks.AIR.defaultBlockState();
		PalettedContainer<BlockState> single = factory.createForBlockStates();
		PalettedContainer<BlockState> uniform = factory.createForBlockStates();
		uniform.set(1, 2, 3, Blocks.STONE.defaultBlockState());
		uniform.set(1, 2, 3, air);
		Tag fast = factory.blockStatesContainerCodec().encodeStart(NbtOps.INSTANCE, single).getOrThrow();
		Tag vanilla = factory.blockStatesContainerCodec().encodeStart(NbtOps.INSTANCE, uniform).getOrThrow();
		helper.assertValueEqual(fast, vanilla, "NBT d'une section vide (raccourci et chemin vanilla)");
		PalettedContainer<BlockState> read = factory.blockStatesContainerCodec().parse(NbtOps.INSTANCE, fast).getOrThrow();
		helper.assertTrue(read.get(0, 0, 0) == air && read.get(15, 15, 15) == air, "section vide relue");

		PalettedContainer<Holder<Biome>> biomes = factory.createForBiomes();
		Tag biomeTag = factory.biomeContainerCodec().encodeStart(NbtOps.INSTANCE, biomes).getOrThrow();
		PalettedContainerRO<Holder<Biome>> biomesRead = factory.biomeContainerCodec().parse(NbtOps.INSTANCE, biomeTag).getOrThrow();
		helper.assertTrue(biomesRead.get(0, 0, 0).equals(factory.defaultBiome()) && biomesRead.get(3, 3, 3).equals(factory.defaultBiome()),
			"biomes à valeur unique relus");

		com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
		List<PalettedContainer<BlockState>> column = new ArrayList<>();
		for (int i = 0; i < SpaceSlices.BLOCK_HEIGHT / 16; i++) {
			column.add(factory.createForBlockStates());
		}
		long before = threads.getCurrentThreadAllocatedBytes();
		for (PalettedContainer<BlockState> section : column) {
			section.pack(factory.blockStatesStrategy());
		}
		long allocated = threads.getCurrentThreadAllocatedBytes() - before;
		SpaceCraft.LOGGER.info("[SpaceTest] emballage de {} sections vides : {} octets alloués", column.size(), allocated);
		helper.assertTrue(!ChunkPacking.ENABLED || allocated < 512 * 1024, "emballage des sections vides : " + allocated
			+ " octets alloués (vanilla : ≥ 4 Mo)");
		helper.succeed();
	}

	/**
	 * Biomes des chunks de l'espace (micro-saccades, P6C_DESIGN « Micro-saccades (2026-10-17) ») : {@code createBiomes} donne à
	 * chacune des 248 sections un conteneur à valeur unique du biome de l'espace (vanilla : palette « plaines, espace » sur 1 bit),
	 * envoyé au client sur 2 octets au plus par section.
	 */
	@GameTest
	public void spaceBiomesAreSingleValued(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Holder<Biome> biome = level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(SpaceDimensions.SPACE_BIOME);
		AsteroidChunkGenerator generator = new AsteroidChunkGenerator(new FixedBiomeSource(biome));
		LevelHeightAccessor height = LevelHeightAccessor.create(AsteroidChunkGenerator.MIN_Y, AsteroidChunkGenerator.HEIGHT);
		ProtoChunk chunk = new ProtoChunk(new ChunkPos(3, -7), UpgradeData.EMPTY, height, level.palettedContainerFactory(), null);
		generator.createBiomes(randomState(level), null, null, chunk).join();
		int wrong = 0;
		int largest = 0;
		for (int index = 0; index < chunk.getSectionsCount(); index++) {
			PalettedContainerRO<Holder<Biome>> biomes = chunk.getSection(index).getBiomes();
			largest = Math.max(largest, biomes.getSerializedSize());
			wrong += biomes.get(0, 0, 0).equals(biome) && biomes.get(3, 3, 3).equals(biome) ? 0 : 1;
		}
		helper.assertValueEqual(chunk.getSectionsCount(), SpaceSlices.BLOCK_HEIGHT / 16, "sections de la colonne");
		helper.assertValueEqual(wrong, 0, "sections sans le biome de l'espace");
		helper.assertTrue(largest <= 3, "conteneur de biomes à valeur unique (taille réseau " + largest + " octets)");
		helper.succeed();
	}

	private static String round(double value) {
		return String.format(Locale.ROOT, "%.5f", value);
	}
}
