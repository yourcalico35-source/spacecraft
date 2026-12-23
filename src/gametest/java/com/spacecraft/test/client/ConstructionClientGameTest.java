package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.construction.ConstructionPaletteScreen;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Construction façon SE de bout en bout côté client, avec captures (build/run/clientGameTest/screenshots) :
 * <ol>
 *   <li>aperçu fantôme orienté (orientation imposée à l'est) de l'outil de construction ;</li>
 *   <li>squelette posé au clic droit (une plaque consommée) ;</li>
 *   <li>soudure en cours, HUD de construction (nom, intégrité, composants manquants en rouge) ;</li>
 *   <li>bloc complet ; bloc endommagé ; meulage en cours ;</li>
 *   <li>palette (touche G) ; galerie des quatre paliers ;</li>
 *   <li>construction à bord d'un vaisseau en vol : fantôme, squelette posé, soudure ;</li>
 *   <li>persistance : après fermeture et réouverture du monde, paliers et entrées identiques (monde et vaisseau).</li>
 * </ol>
 */
public class ConstructionClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Bloc posé dans le monde, devant le joueur. */
	private static final BlockPos FRAME = new BlockPos(0, FLOOR_Y, 2);
	/** Coin de la galerie des paliers. */
	private static final int GALLERY_X = 10;
	/** Centre du pont du vaisseau. */
	private static final BlockPos DECK = new BlockPos(30, FLOOR_Y, 30);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		TestWorldSave save;
		Map<BlockPos, ConstructionState> worldEntries;
		Map<BlockPos, ConstructionState> shipEntries;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			save = world.getWorldSave();
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			server.runCommand("tp @a 0.5 " + FLOOR_Y + " 5.5 180 30");
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();

			placeFrame(context, server);
			placeFacingFrame(context, server);
			weldWithHud(context, server);
			completeDamageAndGrind(context, server);
			palette(context, server);
			gallery(context, world, server);
			buildOnAFlyingShip(context, world, server);

			worldEntries = server.computeOnServer(ConstructionClientGameTest::worldEntries);
			shipEntries = server.computeOnServer(s -> ship(s).getStorage().constructionCount() == 0 ? Map.of() : shipTable(ship(s)));
			if (worldEntries.isEmpty() || shipEntries.isEmpty()) {
				throw new AssertionError("Rien à vérifier après rechargement : monde " + worldEntries + ", vaisseau " + shipEntries);
			}
		} catch (RuntimeException | AssertionError e) {
			ShipSettings.gravityEnabled = gravity;
			throw e;
		}

		// Gravité des vaisseaux toujours coupée : le vaisseau rechargé reste où il était (aucun choc à l'arrivée).
		try (TestSingleplayerContext world = save.open()) {
			world.getConnection().waitForChunksRender();
			context.waitTicks(20);
			TestServerContext server = world.getServer();
			Map<BlockPos, ConstructionState> reloadedWorld = server.computeOnServer(ConstructionClientGameTest::worldEntries);
			Map<BlockPos, ConstructionState> reloadedShip = server.computeOnServer(s -> shipTable(ship(s)));
			if (!reloadedWorld.equals(worldEntries) || !reloadedShip.equals(shipEntries)) {
				throw new AssertionError("Construction perdue au rechargement : monde " + worldEntries + " → " + reloadedWorld + ", vaisseau "
					+ shipEntries + " → " + reloadedShip);
			}
			Shots.take(context, "construction_14_apres_rechargement");
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	// --- Scènes ------------------------------------------------------------------------------------

	/**
	 * Outil de construction (petit réacteur, bloc à empreinte de 2×2×2 à 24 orientations, façade imposée à l'est : {@code EAST_UP}) :
	 * fantôme au sol, puis squelette posé au clic droit. Le chemin {@code FACING} de l'outil, au vrai clic, est la scène suivante
	 * ({@link #placeFacingFrame}).
	 */
	private static void placeFrame(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
		server.runCommand("give @a spacecraft:steel_plate 4");
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.SMALL_REACTOR),
			ConstructionSelectPayload.AUTO, (byte) ShapeOrientation.EAST_UP.ordinal()));
		context.waitTicks(3);
		lookAt(context, Vec3.atBottomCenterOf(FRAME));
		context.waitTicks(3);
		Shots.take(context, "construction_01_fantome_oriente");
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		BlockState placed = server.computeOnServer(s -> s.overworld().getBlockState(FRAME));
		int plates = server.computeOnServer(s -> player(s).getInventory().countItem(ModItems.STEEL_PLATE));
		if (!placed.is(ModBlocks.SMALL_REACTOR) || BuildStage.of(placed) != BuildStage.FRAME || FootprintBlock.orientation(placed)
			!= ShapeOrientation.EAST_UP || plates != 3) {
			throw new AssertionError("Squelette posé à l'outil : " + placed + ", plaques restantes " + plates);
		}
		// Main vide : sans l'outil, plus de fantôme devant le squelette.
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:air");
		lookAt(context, Vec3.atCenterOf(FRAME));
		context.waitTicks(3);
		Shots.take(context, "construction_02_squelette");
	}

	/**
	 * Pose au vrai clic d'un bloc à {@code FACING} (plaque magnétique, face imposée à l'est : déjà en relief et hors de la liste des
	 * refontes, elle restera à {@code FACING} ; les propulseurs sont devenus des blocs à empreinte, fiches 07 à 09), deux cases à
	 * l'est de la case principale du réacteur (sa boîte de 2×2×2 s'étend à l'ouest et masquerait une cible à l'ouest) : squelette
	 * orienté, une plaque prélevée. Le réacteur, à 24 orientations, ne parcourt plus ce chemin.
	 */
	private static void placeFacingFrame(ClientGameTestContext context, TestServerContext server) {
		BlockPos target = FRAME.east(2);
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
		server.runCommand("give @a spacecraft:steel_plate 1");
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.MAGNETIC_PLATE),
			(byte) Direction.EAST.ordinal()));
		context.waitTicks(3);
		lookAt(context, Vec3.atBottomCenterOf(target));
		context.waitTicks(3);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		BlockState placed = server.computeOnServer(s -> s.overworld().getBlockState(target));
		int plates = server.computeOnServer(s -> player(s).getInventory().countItem(ModItems.STEEL_PLATE));
		if (!placed.is(ModBlocks.MAGNETIC_PLATE) || BuildStage.of(placed) != BuildStage.FRAME || placed.getValue(SEBlock.FACING) != Direction.EAST
			|| plates != 3) {
			throw new AssertionError("Squelette à FACING posé au clic : " + placed + ", plaques restantes " + plates);
		}
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:air");
	}

	/** Soudeuse tenue sur le squelette avec une partie des composants : intégrité en hausse, HUD (manquants en rouge). */
	private static void weldWithHud(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:welder");
		server.runCommand("give @a spacecraft:construction_component 2");
		lookAt(context, Vec3.atCenterOf(FRAME).add(0.0, 0.0, 0.5));
		context.waitTicks(3);
		context.getInput().holdKey(options -> options.keyUse);
		context.waitTicks(80);
		Shots.take(context, "construction_03_soudure_hud");
		context.getInput().releaseKey(options -> options.keyUse);
		ConstructionState state = server.computeOnServer(s -> ChunkConstructionStore.get(s.overworld(), FRAME));
		if (state == null || state.integrity() <= 100.0F) {
			throw new AssertionError("La soudure n'a pas progressé : " + state);
		}
		log(server, "soudure partielle : " + state);
	}

	/** Composants complétés et presque fini : soudé jusqu'au bout ; endommagé par commande ; puis meulage en cours. */
	private static void completeDamageAndGrind(ClientGameTestContext context, TestServerContext server) {
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SMALL_REACTOR);
		server.runCommand("give @a spacecraft:large_steel_tube 2");
		server.runCommand("give @a spacecraft:metal_grid 1");
		server.runCommand("give @a spacecraft:computer 1");
		server.runCommand("give @a spacecraft:reactor_component 4");
		server.runCommand("give @a spacecraft:steel_plate 2");
		// Toutes les unités montées, presque fini (commande d'opérateur) : quelques ticks de soudure suffisent.
		server.runCommand("spacecraft construction set " + pos(FRAME) + " " + def.unitCount() + " " + (int) (def.maxIntegrity() - 1.0F));
		context.getInput().holdKey(options -> options.keyUse);
		context.waitTicks(20);
		context.getInput().releaseKey(options -> options.keyUse);
		BlockState complete = server.computeOnServer(s -> s.overworld().getBlockState(FRAME));
		if (!BuildStage.isComplete(complete)) {
			throw new AssertionError("Soudure non terminée : " + complete);
		}
		context.waitTicks(3);
		Shots.take(context, "construction_04_complet");

		server.runCommand("spacecraft construction damage " + pos(FRAME) + " 60");
		context.waitTicks(5);
		BlockState damaged = server.computeOnServer(s -> s.overworld().getBlockState(FRAME));
		if (BuildStage.of(damaged) != BuildStage.DAMAGED) {
			throw new AssertionError("Bloc non endommagé : " + damaged);
		}
		Shots.take(context, "construction_05_endommage");

		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:grinder");
		context.waitTicks(2);
		context.getInput().holdKey(options -> options.keyUse);
		context.waitTicks(60);
		Shots.take(context, "construction_06_meulage");
		context.getInput().releaseKey(options -> options.keyUse);
		ConstructionState ground = server.computeOnServer(s -> ChunkConstructionStore.get(s.overworld(), FRAME));
		if (ground == null || ground.integrity() >= def.maxIntegrity() - 60.0F) {
			throw new AssertionError("Le meulage n'a pas progressé : " + ground);
		}
		log(server, "meulage : " + ground);
	}

	/**
	 * Touches de rotation avec l'outil de construction (petit réacteur imposé au nord, {@code NORTH_UP}, regard vers le nord) : deux
	 * Page ↓ (lacet +) le tournent face au sud ({@code SOUTH_UP}) ; Retour arrière le rend automatique. Touche G : la palette s'ouvre ; Échap la ferme. Détail
	 * des six touches : {@code BuildRotationClientGameTest}. Survol du kit de survie (catégorie production, visible sans défilement) :
	 * infobulle avec sa description, phrase grise sous le nom (capture {@code construction_07b_palette_description}).
	 */
	private static void palette(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.SMALL_REACTOR),
			ConstructionSelectPayload.AUTO, (byte) ShapeOrientation.NORTH_UP.ordinal()));
		context.waitTicks(2);
		context.getInput().pressKey(ModKeyMappings.ROTATE_YAW_PLUS);
		context.waitTicks(3);
		context.getInput().pressKey(ModKeyMappings.ROTATE_YAW_PLUS);
		context.waitTicks(3);
		ShapeOrientation turned = server.computeOnServer(s -> ConstructionToolItem.selection(player(s).getMainHandItem()).orientation().orElse(null));
		if (turned != ShapeOrientation.SOUTH_UP) {
			throw new AssertionError("Orientation imposée après deux appuis sur Page ↓ depuis le nord : " + turned);
		}
		context.getInput().pressKey(ModKeyMappings.ROTATE_AUTO);
		context.waitTicks(3);
		if (server.computeOnServer(s -> ConstructionToolItem.selection(player(s).getMainHandItem()).orientation().isPresent())) {
			throw new AssertionError("Retour arrière : l'orientation devrait revenir en automatique");
		}
		context.getInput().pressKey(options -> ModKeyMappings.CONSTRUCTION_PALETTE);
		context.waitForScreen(ConstructionPaletteScreen.class);
		context.waitTicks(3);
		Shots.take(context, "construction_07_palette");
		double[] kit = context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof ConstructionPaletteScreen screen
			? screen.cellCenter(ModBlocks.SURVIVAL_KIT) : null);
		if (kit == null) {
			throw new AssertionError("Kit de survie absent de la palette");
		}
		ConstructionShortcutClientGameTest.moveTo(context, kit);
		context.waitTicks(2);
		Shots.take(context, "construction_07b_palette_description");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		context.waitTicks(3);
	}

	/** Les quatre paliers (complet, partiel, endommagé, squelette) de sept blocs, côte à côte. */
	private static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		String[] blocks = {"light_armor_block", "light_armor_slope[facing=south]", "window_block", "conveyor_tube", "battery[orientation=south_up,charge=3]",
			"small_reactor[orientation=south_up]", "atmospheric_thruster[orientation=south_up]"};
		String[] stages = {"complete", "partial", "damaged", "frame"};
		for (int column = 0; column < blocks.length; column++) {
			for (int row = 0; row < stages.length; row++) {
				String block = blocks[column];
				String stage = "build_stage=" + stages[row];
				String state = block.contains("[") ? block.replace("[", "[" + stage + ",") : block + "[" + stage + "]";
				server.runCommand("setblock " + (GALLERY_X + column * 2) + " " + (FLOOR_Y + row * 2) + " 0 spacecraft:" + state);
				if (block.startsWith("battery")) {
					// Énergie au niveau montré (charge 3) : sinon la block entity recopie le niveau réel, 0, dans l'état.
					TestBatteries.charge(server, new BlockPos(GALLERY_X + column * 2, FLOOR_Y + row * 2, 0), 3);
				}
			}
		}
		server.runCommand("tp @a " + (GALLERY_X + 6.5) + " " + FLOOR_Y + " 12.5 180 -12");
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:air");
		// Le temps que le message de barre d'action (sélection) s'efface.
		context.waitTicks(70);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "construction_08_galerie_paliers");
	}

	/**
	 * Pont assemblé en vaisseau, joueur posé dessus (attaché), vaisseau en vol (gravité des vaisseaux coupée) : fantôme
	 * sur le pont, squelette posé à bord au clic droit, soudure à bord.
	 */
	private static void buildOnAFlyingShip(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + (DECK.getX() - 3) + " " + FLOOR_Y + " " + (DECK.getZ() - 3) + " " + (DECK.getX() + 3) + " " + FLOOR_Y + " "
			+ (DECK.getZ() + 3) + " spacecraft:light_armor_block");
		server.runCommand("fill " + (DECK.getX() - 3) + " " + (FLOOR_Y + 1) + " " + (DECK.getZ() - 3) + " " + (DECK.getX() + 3) + " " + (FLOOR_Y + 1)
			+ " " + (DECK.getZ() - 3) + " spacecraft:heavy_armor_block");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble " + pos(DECK));
		context.waitTicks(5);
		server.runCommand("tp @a " + (DECK.getX() + 0.5) + " " + (FLOOR_Y + 1) + " " + (DECK.getZ() + 2.5) + " 180 25");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		ShipLifeScenario.assertAttached(context, server, true, "posé sur le pont");
		BlockPos deckLocal = context.computeOnClient(minecraft -> localOf(minecraft, Vec3.atCenterOf(DECK)));

		ShipSettings.gravityEnabled = false;
		server.runCommand("spacecraft ship velocity nearest 0 1.5 0");
		context.waitTicks(20);
		server.runCommand("spacecraft ship velocity nearest 2 0 0");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
		server.runCommand("give @a spacecraft:steel_plate 3");
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND,
			BuiltInRegistries.BLOCK.getKey(ModBlocks.LIGHT_ARMOR_BLOCK), (byte) -1));
		context.waitTicks(5);
		lookAtLocal(context, Vec3.atCenterOf(deckLocal).add(0.0, 0.5, 0.0));
		context.waitTicks(3);
		Shots.take(context, "construction_09_vaisseau_fantome");
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		BlockPos frameLocal = deckLocal.above();
		BlockState onBoard = server.computeOnServer(s -> ship(s).getBlockState(frameLocal));
		if (!onBoard.is(ModBlocks.LIGHT_ARMOR_BLOCK) || BuildStage.of(onBoard) != BuildStage.FRAME) {
			throw new AssertionError("Squelette à bord : " + onBoard + " en " + frameLocal);
		}
		Shots.take(context, "construction_10_vaisseau_squelette");

		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:welder");
		lookAtLocal(context, Vec3.atCenterOf(frameLocal).add(0.0, 0.0, 0.5));
		context.waitTicks(3);
		context.getInput().holdKey(options -> options.keyUse);
		context.waitTicks(12);
		Shots.take(context, "construction_11_vaisseau_soudure");
		context.getInput().releaseKey(options -> options.keyUse);
		ConstructionState welded = server.computeOnServer(s -> ship(s).getConstructionState(frameLocal));
		if (welded == null || welded.integrity() <= 1.0F) {
			throw new AssertionError("Soudure à bord sans effet : " + welded);
		}
		log(server, "soudure à bord : " + welded);
		server.runCommand("spacecraft ship stop nearest");
		context.waitTicks(10);
		Shots.take(context, "construction_12_vaisseau_arrete");
	}

	// --- Outils -------------------------------------------------------------------------------------

	private static Map<BlockPos, ConstructionState> worldEntries(MinecraftServer server) {
		ServerLevel level = server.overworld();
		Map<BlockPos, ConstructionState> entries = new HashMap<>();
		ConstructionState frame = ChunkConstructionStore.get(level, FRAME);
		if (frame != null) {
			entries.put(FRAME, frame);
		}
		return entries;
	}

	private static Map<BlockPos, ConstructionState> shipTable(ShipEntity ship) {
		Map<BlockPos, ConstructionState> entries = new HashMap<>();
		ship.getStorage().forEachConstructionState(entries::put);
		return entries;
	}

	private static ShipEntity ship(MinecraftServer server) {
		return ShipManager.get(server.overworld()).ships().iterator().next();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static BlockPos localOf(Minecraft minecraft, Vec3 world) {
		ShipEntity ship = ShipManager.get(minecraft.level).ships().iterator().next();
		return BlockPos.containing(((ClientShipState) ship.getClientExtension()).currentTransform().toLocal(world));
	}

	/** Regard vers un point monde ; attaché, c'est le regard local qui fait foi (comme {@code ShipInteractionClientGameTest}). */
	private static void lookAt(ClientGameTestContext context, Vec3 target) {
		context.runOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			Vec3 direction = target.subtract(player.getEyePosition());
			ShipAttachment attachment = ShipAttachable.of(player);
			ShipEntity ship = ClientAttachment.shipOf(player);
			if (attachment != null && ship != null) {
				ShipTransform pose = ((ClientShipState) ship.getClientExtension()).currentTransform();
				Vec3 local = pose.toLocalDir(direction);
				attachment.yaw = AttachFrames.yawOf(local);
				attachment.pitch = AttachFrames.pitchOf(local);
				ClientAttachment.applyWorldAngles(player, attachment, pose.rotation());
			} else {
				player.setYRot(AttachFrames.yawOf(direction));
				player.setXRot(AttachFrames.pitchOf(direction));
			}
		});
	}

	/** Regard vers un point local du vaisseau, placé avec sa pose courante (le vaisseau bouge). */
	private static void lookAtLocal(ClientGameTestContext context, Vec3 local) {
		Vec3 target = context.computeOnClient(minecraft -> {
			ShipEntity ship = ShipManager.get(minecraft.level).ships().iterator().next();
			return ((ClientShipState) ship.getClientExtension()).currentTransform().toWorld(local);
		});
		lookAt(context, target);
	}

	private static void log(TestServerContext server, String message) {
		server.runOnServer(s -> SpaceCraft.LOGGER.info("[ConstructionClientTest] {}", message));
	}

	private static String pos(BlockPos pos) {
		return String.format(Locale.ROOT, "%d %d %d", pos.getX(), pos.getY(), pos.getZ());
	}
}
