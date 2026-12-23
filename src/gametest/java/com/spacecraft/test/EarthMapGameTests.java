package com.spacecraft.test;

import com.spacecraft.network.payload.EarthMapPayload;
import com.spacecraft.space.earth.EarthBiomeCategory;
import com.spacecraft.space.earth.EarthFace;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapData;
import com.spacecraft.space.earth.EarthMapFormat;
import com.spacecraft.space.earth.EarthMapSampler;
import com.spacecraft.space.earth.EarthMapService;
import com.spacecraft.space.earth.EarthMapping;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.CheckerboardColumnBiomeSource;

/**
 * Carte des biomes de la Terre (P6C_DESIGN §G, étape 7) : calcul en arrière-plan sur l'Overworld du serveur de test (monde
 * plat : un seul biome), cache ({@code spacecraft:earth_map}) relu au « redémarrage », recalcul quand l'empreinte change ou
 * que le cache est illisible, taille et aller-retour du payload ; catégories des biomes vanilla par leurs tags ;
 * échantillonnage d'une source de biomes en damier (texel → quart de bloc, palette avec repli).
 */
public class EarthMapGameTests {
	/** Calcul, cache, empreinte, recalcul et payload : un seul test, l'état de la carte est celui du serveur entier. */
	@GameTest(maxTicks = 2400)
	public void mapIsComputedCachedAndRecomputed(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		EarthMapService.regenerate(server, false);
		helper.assertTrue(EarthMapService.status().computing(), "recalcul lancé");
		await(helper, () -> EarthMapService.status().ready(), 1200, "carte calculée", () -> {
			EarthMapService.Status computed = EarthMapService.status();
			helper.assertFalse(computed.fromCache(), "carte recalculée, pas lue du cache");
			EarthMapService.ReadyMap map = EarthMapService.map();
			helper.assertTrue(map != null, "carte prête");
			byte[] raw = EarthMapFormat.decompress(map.compressed(), EarthMapFormat.RAW_SIZE);
			EarthMapFormat.validate(map.palette(), raw);
			checkFlatWorldMap(helper, server, map.palette(), raw);
			String fingerprint = EarthMapService.fingerprint(server.overworld(), EarthMapService.layout());
			helper.assertTrue(map.fingerprint().equals(fingerprint), "empreinte de la carte : " + map.fingerprint());
			helper.assertTrue(EarthMapData.get(server).fingerprint().equals(fingerprint), "empreinte rangée dans le cache");
			checkPayload(helper, map);

			// Redémarrage : même empreinte, la carte est lue du cache sans calcul.
			EarthMapService.load(server);
			EarthMapService.Status reloaded = EarthMapService.status();
			helper.assertTrue(reloaded.ready() && reloaded.fromCache() && reloaded.computations() == 0 && !reloaded.computing(),
				"carte relue du cache : " + reloaded);

			// Empreinte périmée (graine, générateur… changés) : recalcul au redémarrage.
			EarthMapData.get(server).store("empreinte périmée", map.palette(), map.compressed());
			EarthMapService.load(server);
			helper.assertTrue(EarthMapService.status().computing() && !EarthMapService.status().ready(), "recalcul sur empreinte périmée");
			await(helper, () -> EarthMapService.status().ready(), 1200, "carte recalculée (empreinte)", () -> {
				helper.assertTrue(EarthMapService.status().computations() == 1 && !EarthMapService.status().fromCache(), "un recalcul");
				helper.assertTrue(EarthMapData.get(server).fingerprint().equals(fingerprint), "empreinte rétablie dans le cache");

				// Cache illisible avec la bonne empreinte : recalcul aussi.
				EarthMapData.get(server).store(fingerprint, map.palette(), new byte[] {1, 2, 3, 4});
				EarthMapService.load(server);
				helper.assertTrue(EarthMapService.status().computing(), "recalcul sur cache illisible");
				await(helper, () -> EarthMapService.status().ready(), 1200, "carte recalculée (cache illisible)", () -> {
					EarthMapService.ReadyMap again = EarthMapService.map();
					helper.assertTrue(again != null && Arrays.equals(again.palette(), map.palette())
						&& Arrays.equals(EarthMapFormat.decompress(again.compressed(), EarthMapFormat.RAW_SIZE), raw), "même carte après recalcul");
					helper.succeed();
				});
			});
		});
	}

	/** Monde plat : un seul biome partout, donc un seul indice de palette, celui de sa catégorie (ou de son repli). */
	private static void checkFlatWorldMap(GameTestHelper helper, MinecraftServer server, int[] palette, byte[] raw) {
		ServerLevel overworld = server.overworld();
		EarthMapSampler sampler = EarthMapSampler.of(overworld, EarthMapService.layout());
		Holder<Biome> biome = sampler.biomeAt(new EarthMapping.OverworldPoint(0.0, 0.0));
		EarthBiomeCategory category = EarthBiomeCategory.of(biome);
		int expected = category != null ? category.ordinal() : EarthBiomeCategory.values().length;
		for (int t = 0; t < raw.length; t++) {
			if ((raw[t] & 0xFF) != expected) {
				helper.fail("texel " + t + " : indice " + (raw[t] & 0xFF) + " au lieu de " + expected + " (" + biome.getRegisteredName() + ")");
			}
		}
		helper.assertTrue(palette.length >= EarthBiomeCategory.values().length, "palette commençant par les catégories");
	}

	/** Payload : sous la limite de 2 Mio, aller-retour exact ; un payload d'un autre format est refusé au décodage. */
	private static void checkPayload(GameTestHelper helper, EarthMapService.ReadyMap map) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
		EarthMapPayload.CODEC.encode(buf, map.payload());
		int size = buf.readableBytes();
		helper.assertTrue(size <= EarthMapPayload.MAX_SIZE, "payload de " + size + " octets");
		EarthMapPayload decoded = EarthMapPayload.CODEC.decode(buf);
		helper.assertTrue(Arrays.equals(decoded.palette(), map.palette()) && Arrays.equals(decoded.compressed(), map.compressed()),
			"aller-retour du payload");
		RegistryFriendlyByteBuf forged = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
		EarthMapPayload.CODEC.encode(forged, new EarthMapPayload(EarthMapFormat.VERSION, 4096, 256, map.palette(), map.compressed()));
		boolean refused = false;
		try {
			EarthMapPayload.CODEC.decode(forged);
		} catch (RuntimeException e) {
			refused = true;
		}
		helper.assertTrue(refused, "résolution inconnue refusée");
	}

	/** Catégories de biomes vanilla, par leurs tags vanilla puis conventionnels ; repli pour un biome sans tag. */
	@GameTest
	public void biomeCategoriesFollowTags(GameTestHelper helper) {
		Registry<Biome> biomes = helper.getLevel().registryAccess().lookupOrThrow(Registries.BIOME);
		Map<ResourceKey<Biome>, EarthBiomeCategory> expected = Map.ofEntries(
			Map.entry(Biomes.OCEAN, EarthBiomeCategory.OCEAN), Map.entry(Biomes.WARM_OCEAN, EarthBiomeCategory.OCEAN),
			Map.entry(Biomes.DEEP_OCEAN, EarthBiomeCategory.DEEP_OCEAN), Map.entry(Biomes.FROZEN_OCEAN, EarthBiomeCategory.FROZEN_OCEAN),
			Map.entry(Biomes.DEEP_FROZEN_OCEAN, EarthBiomeCategory.FROZEN_OCEAN), Map.entry(Biomes.FROZEN_RIVER, EarthBiomeCategory.FROZEN_OCEAN),
			Map.entry(Biomes.RIVER, EarthBiomeCategory.RIVER), Map.entry(Biomes.BEACH, EarthBiomeCategory.BEACH),
			Map.entry(Biomes.SNOWY_BEACH, EarthBiomeCategory.BEACH), Map.entry(Biomes.MUSHROOM_FIELDS, EarthBiomeCategory.MUSHROOM),
			Map.entry(Biomes.FROZEN_PEAKS, EarthBiomeCategory.ICE), Map.entry(Biomes.ICE_SPIKES, EarthBiomeCategory.ICE),
			Map.entry(Biomes.SNOWY_PLAINS, EarthBiomeCategory.SNOW), Map.entry(Biomes.SNOWY_TAIGA, EarthBiomeCategory.SNOW),
			Map.entry(Biomes.JAGGED_PEAKS, EarthBiomeCategory.SNOW), Map.entry(Biomes.STONY_PEAKS, EarthBiomeCategory.PEAK),
			Map.entry(Biomes.STONY_SHORE, EarthBiomeCategory.PEAK), Map.entry(Biomes.BADLANDS, EarthBiomeCategory.BADLANDS),
			Map.entry(Biomes.ERODED_BADLANDS, EarthBiomeCategory.BADLANDS), Map.entry(Biomes.DESERT, EarthBiomeCategory.DESERT),
			Map.entry(Biomes.JUNGLE, EarthBiomeCategory.JUNGLE), Map.entry(Biomes.BAMBOO_JUNGLE, EarthBiomeCategory.JUNGLE),
			Map.entry(Biomes.SAVANNA, EarthBiomeCategory.SAVANNA), Map.entry(Biomes.SWAMP, EarthBiomeCategory.SWAMP),
			Map.entry(Biomes.MANGROVE_SWAMP, EarthBiomeCategory.SWAMP), Map.entry(Biomes.DARK_FOREST, EarthBiomeCategory.DARK_FOREST),
			Map.entry(Biomes.TAIGA, EarthBiomeCategory.TAIGA), Map.entry(Biomes.OLD_GROWTH_PINE_TAIGA, EarthBiomeCategory.TAIGA),
			Map.entry(Biomes.FOREST, EarthBiomeCategory.FOREST), Map.entry(Biomes.BIRCH_FOREST, EarthBiomeCategory.FOREST),
			Map.entry(Biomes.MEADOW, EarthBiomeCategory.MOUNTAIN), Map.entry(Biomes.WINDSWEPT_HILLS, EarthBiomeCategory.MOUNTAIN),
			Map.entry(Biomes.PLAINS, EarthBiomeCategory.PLAINS), Map.entry(Biomes.SUNFLOWER_PLAINS, EarthBiomeCategory.PLAINS));
		for (Map.Entry<ResourceKey<Biome>, EarthBiomeCategory> entry : expected.entrySet()) {
			EarthBiomeCategory actual = EarthBiomeCategory.of(biomes.getOrThrow(entry.getKey()));
			helper.assertTrue(actual == entry.getValue(), entry.getKey().identifier() + " : " + actual + " au lieu de " + entry.getValue());
		}
		Holder<Biome> voidBiome = biomes.getOrThrow(Biomes.THE_VOID);
		helper.assertTrue(EarthBiomeCategory.of(voidBiome) == null, "le vide n'a pas de catégorie");
		int fallback = EarthBiomeCategory.fallbackColor(voidBiome.value());
		helper.assertTrue((fallback >>> 24) == 0xFF && fallback != EarthBiomeCategory.SNOW.color(), "repli du vide : couleur d'herbe opaque");
		helper.succeed();
	}

	/**
	 * Échantillonnage d'une source en damier (océan, désert, vide ; cases de 64 blocs) : chaque texel prend le biome du quart
	 * de bloc sous son centre, la palette commence par les catégories et ajoute le repli du vide.
	 */
	@GameTest(maxTicks = 200)
	public void samplerFollowsTheTexelCentres(GameTestHelper helper) {
		Registry<Biome> biomes = helper.getLevel().registryAccess().lookupOrThrow(Registries.BIOME);
		HolderSet<Biome> set = HolderSet.direct(biomes.getOrThrow(Biomes.OCEAN), biomes.getOrThrow(Biomes.DESERT), biomes.getOrThrow(Biomes.THE_VOID));
		CheckerboardColumnBiomeSource source = new CheckerboardColumnBiomeSource(set, 4);
		EarthLayout layout = EarthLayout.DEFAULT.withAnchor(-37.0, 1201.0);
		EarthMapSampler sampler = new EarthMapSampler(layout, source, helper.getLevel().getChunkSource().randomState().sampler(), 80);
		EarthMapSampler.Result result = sampler.computeNow();
		int categories = EarthBiomeCategory.values().length;
		helper.assertTrue(result.palette().length == categories + 1, "palette : catégories plus le repli du vide (" + result.palette().length + ")");
		helper.assertTrue(result.palette()[categories] == EarthBiomeCategory.fallbackColor(biomes.getOrThrow(Biomes.THE_VOID).value()),
			"couleur de repli du vide");
		EarthMapFormat.validate(result.palette(), result.raw());
		SplittableRandom random = new SplittableRandom(3);
		int[] seen = new int[categories + 1];
		for (EarthFace face : EarthFace.values()) {
			int n = EarthMapFormat.resolution(face);
			for (int k = 0; k < 500; k++) {
				int i = random.nextInt(n);
				int j = random.nextInt(n);
				Holder<Biome> biome = sampler.biomeAt(EarthMapFormat.texelToOverworld(layout, face, i, j));
				EarthBiomeCategory category = EarthBiomeCategory.of(biome);
				int index = category != null ? category.ordinal() : categories;
				int actual = result.raw()[EarthMapFormat.index(face, i, j)] & 0xFF;
				helper.assertTrue(actual == index, face + " (" + i + ", " + j + ") : " + actual + " au lieu de " + index);
				seen[index]++;
			}
		}
		helper.assertTrue(seen[EarthBiomeCategory.OCEAN.ordinal()] > 0 && seen[EarthBiomeCategory.DESERT.ordinal()] > 0 && seen[categories] > 0,
			"les trois biomes du damier apparaissent : " + Arrays.toString(seen));
		helper.succeed();
	}

	/**
	 * Commandes : {@code earth info} répond (1 si la carte est prête) ; {@code earth goto} est reconnue mais exige un joueur
	 * (la source du serveur n'en est pas un) ; le nœud {@code earth} est refusé sans le niveau d'opérateur.
	 */
	@GameTest(maxTicks = 1300)
	public void earthCommandsAnswer(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		await(helper, () -> EarthMapService.status().ready(), 1200, "carte prête", () -> {
			CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
			CommandSourceStack source = server.createCommandSourceStack().withSuppressedOutput();
			try {
				helper.assertTrue(dispatcher.execute("spacecraft earth info", source) == 1, "earth info : carte prête");
			} catch (CommandSyntaxException e) {
				helper.fail("earth info refusée : " + e.getMessage());
			}
			boolean needsPlayer = false;
			try {
				dispatcher.execute("spacecraft earth goto 100 -200", source);
			} catch (CommandSyntaxException e) {
				needsPlayer = true;
			}
			helper.assertTrue(needsPlayer, "earth goto sans joueur refusée");
			boolean denied = false;
			try {
				dispatcher.execute("spacecraft earth info", source.withPermission(PermissionSet.NO_PERMISSIONS));
			} catch (CommandSyntaxException e) {
				denied = true;
			}
			helper.assertTrue(denied, "earth info refusée sans permission");
			helper.succeed();
		});
	}

	/** Attend une condition (vérifiée à chaque tick, au plus {@code timeout} ticks), puis exécute la suite. */
	private static void await(GameTestHelper helper, BooleanSupplier condition, int timeout, String what, Runnable then) {
		if (condition.getAsBoolean()) {
			then.run();
			return;
		}
		if (timeout <= 0) {
			helper.fail("délai dépassé : " + what + " (" + EarthMapService.status() + ")");
			return;
		}
		helper.runAfterDelay(1, () -> await(helper, condition, timeout - 1, what, then));
	}
}
