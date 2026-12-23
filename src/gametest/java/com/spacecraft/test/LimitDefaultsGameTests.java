package com.spacecraft.test;

import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.config.ServerConfigData;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.staticgrid.StaticGridBases;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.limit.BaseRegistry;
import com.spacecraft.ship.limit.ShipLimitCache;
import com.spacecraft.ship.limit.ShipLimitSettings;
import com.spacecraft.test.TestPlayers.Probe;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Limite par défaut (revue 3 de la limite, I-1) : réglage {@code ships.default_limit} à 0, aucune méta. Un joueur et un
 * opérateur (exempté, comme l'hôte d'un monde solo) se connectent, posent des blocs fonctionnels séparés (objet de bloc, outil de
 * construction) et consultent leur limite, puis le monde est sauvegardé : aucun contrôle « nouvelle base »
 * ({@link StaticGridManager#wouldStartNewGrid}), aucun suivi des bases, ni {@code ship_limits.dat} ni {@code ship_bases.dat}. Puis,
 * dans le lot à part, l'écriture d'une valeur en attente une fois le suivi démarré (revue 3, n3).
 *
 * <p>La preuve complète demande un monde où aucune limite n'a jamais été en usage : le lot à part {@code runGameTestLimitDefaults}
 * (Gradle, branché sur {@code check}) ne lance que ce test, sur un monde neuf, avec {@value #ISOLATED_PROPERTY}. Dans le lot
 * principal, d'autres tests ont démarré le suivi : seuls les contrôles propres aux joueurs de ce test y sont vérifiés (environnement
 * par défaut : aucun test de ce lot n'a de limite, aucun n'en fait donc de contrôle).
 */
public class LimitDefaultsGameTests {
	static final String ISOLATED_PROPERTY = "spacecraft.test.limitDefaults";
	private static final boolean ISOLATED = Boolean.getBoolean(ISOLATED_PROPERTY);

	@GameTest(maxTicks = 100)
	public void defaultsWriteNothing(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		StaticGridManager grids = StaticGridManager.get(helper.getLevel());
		int probesBefore = grids.placementProbes();
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(0, 1, 7), TestPlayers.validName("defaults"), false);
		Probe operator = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(0, 1, 7), TestPlayers.validName("defaultop"), true);
		helper.startSequence()
			.thenExecute(() -> {
				helper.assertValueEqual(ShipLimitSettings.DEFAULT_LIMIT.get(), 0, "réglage par défaut");
				BaseLimitGameTests.placedItem(helper, player, new BlockPos(1, 1, 1), "joueur, première base");
				BaseLimitGameTests.placedItem(helper, player, new BlockPos(3, 1, 1), "joueur, deuxième base");
				BaseLimitGameTests.placedItem(helper, operator, new BlockPos(5, 1, 1), "opérateur");
				placedWithTool(helper, player, new BlockPos(1, 1, 4));
				helper.assertValueEqual(ShipLimitGameTests.run(server, player.createCommandSourceStack(), "spacecraft ship limit"), 1,
					"commande du joueur");
				helper.assertValueEqual(ShipLimitGameTests.run(server, operator.createCommandSourceStack(), "spacecraft ship limit"), 1,
					"commande de l'opérateur");
			})
			// Le temps que les grilles des batteries se construisent (passage du gestionnaire, puis délai de reconstruction).
			.thenExecuteAfter(2 * StaticGridManager.REBUILD_COOLDOWN + 5, () -> {
				helper.assertValueEqual(grids.placementProbes() - probesBefore, 0, "aucun contrôle « nouvelle base »");
				ShipLimitCache cache = ShipLimitCache.existing(server);
				ShipLimitCache.Known known = cache == null ? null : cache.known(player.getUUID());
				helper.assertTrue(known == null || !known.informative(), "joueur sans méta ni exemption : rien à écrire (" + known + ")");
				if (ISOLATED) {
					helper.assertTrue(!BaseRegistry.get(server).active() && BaseRegistry.get(server).size() == 0, "aucun suivi des bases");
					helper.assertValueEqual(grids.placementProbes(), 0, "aucun contrôle « nouvelle base » depuis le démarrage");
					helper.assertTrue(cache == null || !cache.isDirty(), "table des limites connues à ne pas sauvegarder");
					server.saveEverything(true, true, true);
					Path data = server.getWorldPath(LevelResource.DATA).resolve("spacecraft");
					helper.assertFalse(Files.exists(data.resolve("ship_limits.dat")), "ship_limits.dat écrit par défaut");
					helper.assertFalse(Files.exists(data.resolve("ship_bases.dat")), "ship_bases.dat écrit par défaut");
					pendingEntryWrittenOnceALimitIsInUseAgain(helper, server, cache, operator, data);
				}
				TestPlayers.disconnect(helper, player);
				TestPlayers.disconnect(helper, operator);
			})
			.thenSucceed();
	}

	/**
	 * Revue 3, n3 : suivi des bases déjà démarré (comme relu d'un monde où une limite a été en usage), réglage revenu à 0 :
	 * l'exemption de l'opérateur, notée en attendant, ne s'écrit qu'une fois une limite de nouveau en usage, au contrôle suivant du
	 * suivi ({@link StaticGridBases#ensureActive}). Fin du lot à part : rien ne dépend plus ensuite d'un monde sans fichier.
	 */
	private static void pendingEntryWrittenOnceALimitIsInUseAgain(GameTestHelper helper, MinecraftServer server, ShipLimitCache cache,
		Probe operator, Path data) {
		ShipLimitCache.Known exempt = cache == null ? null : cache.known(operator.getUUID());
		helper.assertTrue(exempt != null && exempt.exempt(), "opérateur noté exempté : " + exempt);
		BaseRegistry.get(server).activate();
		helper.assertTrue(StaticGridBases.ensureActive(server), "suivi démarré");
		helper.assertFalse(cache.isDirty(), "aucune limite en usage : l'exemption attend");
		try {
			ShipLimitSettings.DEFAULT_LIMIT.set(1);
			helper.assertTrue(StaticGridBases.ensureActive(server), "suivi démarré");
			helper.assertTrue(cache.isDirty(), "limite de nouveau en usage : l'exemption notée en attendant s'écrit");
		} finally {
			ShipLimitSettings.DEFAULT_LIMIT.reset();
		}
		server.saveEverything(true, true, true);
		helper.assertTrue(Files.exists(data.resolve("ship_limits.dat")), "ship_limits.dat écrit");
	}

	/**
	 * Tailles réglables (2026-12-09) : sans réglage, les bornes d'avant (4 096 blocs par assemblage, 16 384 par vaisseau, 4 096
	 * blocs et 256 sections par plan) ; aucune n'est gardée avec le monde. Le fichier {@code server_config.dat} est écrit dès sa
	 * première lecture (comme pour les factions), donc seul son contenu est vérifié : vide sur le monde neuf du lot à part, sans
	 * taille dans le lot principal.
	 */
	@GameTest(maxTicks = 20)
	public void sizeDefaultsOnFreshWorld(GameTestHelper helper) {
		helper.assertValueEqual(ShipSettings.MAX_ASSEMBLY_BLOCKS.get(), 4_096, "blocs par assemblage");
		helper.assertValueEqual(ShipSettings.MAX_BLOCKS.get(), 16_384, "blocs par vaisseau");
		helper.assertValueEqual(BlueprintSettings.MAX_BLOCKS.get(), 4_096, "blocs par plan");
		helper.assertValueEqual(BlueprintSettings.MAX_SECTIONS.get(), 256, "sections par plan");
		helper.assertValueEqual(ShipSettings.assemblyLimit(), 4_096, "plafond d'un assemblage");
		Map<String, Integer> stored = helper.getLevel().getServer().getDataStorage().computeIfAbsent(ServerConfigData.TYPE).values();
		if (ISOLATED) {
			helper.assertTrue(stored.isEmpty(), "réglages gardés sur un monde neuf : " + stored);
		} else {
			helper.assertTrue(stored.keySet().stream().noneMatch(name -> name.startsWith("ships.max") || name.startsWith("blueprints.")),
				"taille gardée avec le monde : " + stored);
		}
		helper.succeed();
	}

	/** Batterie posée par l'outil de construction (squelette) : la pose passe par {@code ConstructionService#placeFrame}. */
	private static void placedWithTool(GameTestHelper helper, Probe player, BlockPos target) {
		BlockPos support = helper.absolutePos(target.below());
		helper.setBlock(target.below(), Blocks.STONE);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
		helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.BATTERY),
			ConstructionSelectPayload.AUTO), "sélection de l'outil");
		Item unit = ConstructionDefinitions.get(ModBlocks.BATTERY.defaultBlockState()).unit(0);
		player.getInventory().add(new ItemStack(unit, 3));
		player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
			new BlockHitResult(Vec3.atCenterOf(support).add(0.0, 0.5, 0.0), Direction.UP, support, false)));
		helper.assertBlockPresent(ModBlocks.BATTERY, target);
	}
}
