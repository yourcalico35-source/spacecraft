package com.spacecraft.test.client;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.blueprint.ProjectionLayersService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.projection.ClientProjections;
import com.spacecraft.client.projection.ProjectionTargeting;
import com.spacecraft.client.projection.ProjectorScreen;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.ProjectionLayersRequestPayload;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.AtmoThrusters;
import com.spacecraft.test.Cockpits;
import com.spacecraft.test.TestPlayers;
import com.spacecraft.test.mixin.HudOverlayAccessor;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.ToIntFunction;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

/**
 * Projecteur de plans (P9, lot 5 ; captures dans build/run/clientGameTest/screenshots), gravité des vaisseaux coupée :
 * <ul>
 *   <li>une navette (coque d'armure, poste, fenêtres, propulseurs, gyroscope, verre vanilla) projetée par un projecteur posé au
 *       sol : hologramme bleu aligné autour du projecteur, cases vanilla grises ({@code projector_01}) ;</li>
 *   <li>une partie construite (masquée dans l'hologramme), une armure lourde à la place d'une légère (rouge) et une armure en
 *       trop (arêtes orange) ; bilan du client vérifié ({@code projector_02}) ;</li>
 *   <li>un vaisseau qui projette son propre plan, quatre blocs retirés, lancé à 2 m/s : l'hologramme comble exactement les
 *       trous et suit le vaisseau en vol ({@code projector_03}) ;</li>
 *   <li>soudeuse à main en survie : la case projetée visée est entourée de blanc, HUD « Projection » à gauche du réticule
 *       ({@code projector_04}) ; clic droit tenu : squelette posé avec une plaque de l'inventaire puis soudé
 *       ({@code projector_05}) ;</li>
 *   <li>couches (P9_DESIGN §9.11), avant de souder : Page ↑ montre la couche 1 (case toujours visée), puis la 2 (case masquée, plus
 *       visée, {@code projector_09}), Début « jusqu'à » la 2 (de nouveau visée), puis tout ; après la soudure, vrai clic sur « + » dans
 *       l'écran du projecteur ({@code projector_10}) ;</li>
 *   <li>couches communes à tous : rafale d'appuis sans retour en arrière, puis une couche changée par un équipier (joueur fictif du
 *       serveur, {@code projector_11}), avec un mot seulement soudeuse en main ; demande refusée, retour aux couches du serveur ; demande
 *       remise à plus tard (débit épuisé), choix gardé et renvoyé sans message, abandonné si le débit ne revient jamais ; case
 *       masquée par une projection et montrée par une autre, visée par la seconde ;</li>
 *   <li>« imprimante » : quatre soudeuses du monde devant une projection de 16 armures, plaques par convoyeur depuis un cargo :
 *       construction progressive ({@code projector_06}), puis achevée, hologramme disparu ({@code projector_07}) ;</li>
 *   <li>budget (P9_DESIGN §19) : plan de 4 096 blocs en damier 3D (pire cas : aucune face cachée), sans projecteur au plan
 *       (ancre sous le milieu de la boîte) ; temps du maillage asynchrone et d'émission par image journalisés et bornés
 *       ({@code projector_08}).</li>
 * </ul>
 */
public class ProjectorClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final BlockPos WORLD_PROJECTOR = new BlockPos(0, GROUND, 8);
	private static final BlockPos SHIP = new BlockPos(24, GROUND + 6, 8);
	private static final BlockPos PRINTER = new BlockPos(0, GROUND, -14);
	private static final BlockPos PERF = new BlockPos(40, GROUND, -30);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			worldProjection(context, world, server);
			shipProjection(context, world, server);
			handWelder(context, world, server);
			printer(context, world, server);
			largeHologram(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	// --- Aides -------------------------------------------------------------------------------------------------

	private static BlockState facing(Block block, Direction direction) {
		return block.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	/** Place la caméra en {@code eye}, tournée vers {@code target}. */
	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}

	private static <T extends SEBlockEntity> T first(ShipEntity ship, Class<T> type) {
		for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
			if (type.isInstance(blockEntity)) {
				return type.cast(blockEntity);
			}
		}
		throw new AssertionError(type.getSimpleName() + " absent du vaisseau " + ship.getId());
	}

	private static BlueprintData save(MinecraftServer server, String name, ShipBlockStorage storage) {
		ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), name, player.getUUID(), player.getScoreboardName(), System.currentTimeMillis(),
			storage, state -> state.is(ModBlocks.PROJECTOR));
		if (!(BlueprintLibrary.get(server).save(plan) instanceof BlueprintLibrary.SaveResult.Saved)) {
			throw new AssertionError("Plan « " + name + " » non enregistré");
		}
		return plan;
	}

	private static void battery(ServerLevel level, BlockPos pos) {
		level.setBlock(pos, ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
		BatteryBlockEntity battery = TestBatteries.at(level, pos);
		battery.setStored(battery.capacity());
	}

	/** Projection du client pour ce projecteur (vaisseau ou monde), une fois son maillage installé. */
	private static ClientProjections.Projection awaitProjection(ClientGameTestContext context, int shipId, BlockPos projector) {
		context.waitFor(minecraft -> ClientProjections.current().stream().anyMatch(p -> p.key().shipId() == shipId
			&& p.key().projector().equals(projector) && p.mesh() != null), 200);
		return context.computeOnClient(minecraft -> ClientProjections.current().stream()
			.filter(p -> p.key().shipId() == shipId && p.key().projector().equals(projector)).findFirst().orElseThrow());
	}

	// --- Navette projetée dans le monde -------------------------------------------------------------------------

	/** Navette de 7 × 3 × 5 : plancher, parois, toit, poste et fenêtres à l'avant (nord), propulseurs à l'arrière, projecteur. */
	private static ShipBlockStorage shuttle() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState light = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		BlockState heavy = ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState();
		for (int x = 0; x <= 6; x++) {
			for (int z = 0; z <= 4; z++) {
				boolean corner = (x == 0 || x == 6) && (z == 0 || z == 4);
				storage.setBlockState(new BlockPos(x, 0, z), corner ? heavy : light);
				if (x == 0 || x == 6 || z == 0 || z == 4) {
					storage.setBlockState(new BlockPos(x, 1, z), corner ? heavy : light);
				}
				if (x >= 1 && x <= 5 && z >= 1 && z <= 3) {
					storage.setBlockState(new BlockPos(x, 2, z), light);
				}
			}
		}
		storage.setBlockState(new BlockPos(3, 0, 2), facing(ModBlocks.PROJECTOR, Direction.NORTH));
		// Poste de 6 cases encastré dans la paroi avant : nez dehors, masse arrière dans la salle, sous le toit.
		Cockpits.replace(storage, new BlockPos(3, 1, 0), Direction.NORTH);
		storage.setBlockState(new BlockPos(2, 1, 0), ModBlocks.WINDOW_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(4, 1, 0), ModBlocks.WINDOW_BLOCK.defaultBlockState());
		// Propulseurs atmosphériques de 1×1×2 (fiche 07) : dos (case principale) dans la paroi arrière, ventilateur saillant d'une case
		// vers le sud ; en x = 2 et 4 (et non plus 1 et 5) pour que le ventilateur projeté ne coupe pas la visée de la soudeuse à main
		// sur la case du plancher (5, 0, 4), prise depuis le sud.
		AtmoThrusters.put(storage, new BlockPos(2, 1, 4), Direction.SOUTH);
		AtmoThrusters.put(storage, new BlockPos(4, 1, 4), Direction.SOUTH);
		storage.setBlockState(new BlockPos(3, 1, 3), ModBlocks.GYROSCOPE.defaultBlockState());
		storage.setBlockState(new BlockPos(3, 2, 2), Blocks.GLASS.defaultBlockState());
		return storage;
	}

	private static void worldProjection(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			battery(level, WORLD_PROJECTOR.below());
			level.setBlock(WORLD_PROJECTOR, facing(ModBlocks.PROJECTOR, Direction.NORTH), Block.UPDATE_ALL);
			((ProjectorBlockEntity) level.getBlockEntity(WORLD_PROJECTOR)).setPlan(save(s, "Navette", shuttle()));
		});
		ClientProjections.Projection projection = awaitProjection(context, ProjectionPayload.WORLD, WORLD_PROJECTOR);
		look(server, Vec3.atCenterOf(WORLD_PROJECTOR).add(-6.5, 4.5, -7.0), Vec3.atCenterOf(WORLD_PROJECTOR).add(0.0, 0.5, 0.0));
		context.waitTicks(15);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "projector_01_monde");
		ProjectionCompare.Report report = context.computeOnClient(minecraft -> projection.report());
		SpaceCraft.LOGGER.info("[ProjectorTest] navette : {} quads, bilan {}", context.computeOnClient(minecraft -> projection.meshQuads()), report);
		if (report.indicative() != 1 || report.missing() < 20 || report.built() != 1) {
			throw new AssertionError("Bilan du client inattendu pour la navette : " + report);
		}

		// Partie construite (avant et flanc ouest du plancher), une armure lourde à la place d'une légère, une armure en trop.
		BlockPos origin = WORLD_PROJECTOR.offset(-3, 0, -2);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			for (int x = 0; x <= 6; x++) {
				BlockPos floor = origin.offset(x, 0, 0);
				level.setBlock(floor, (x == 0 || x == 6) ? ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState()
					: ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
			}
			for (int z = 1; z <= 3; z++) {
				level.setBlock(origin.offset(0, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
				level.setBlock(origin.offset(0, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
			}
			level.setBlock(origin.offset(6, 1, 2), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
			level.setBlock(origin.offset(2, 1, 2), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
		});
		context.waitFor(minecraft -> projection.report().conflicts() == 1 && projection.report().extras() == 1, 100);
		context.waitTicks(10);
		look(server, Vec3.atCenterOf(WORLD_PROJECTOR).add(7.0, 4.5, -6.0), Vec3.atCenterOf(WORLD_PROJECTOR).add(0.0, 0.5, 0.0));
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "projector_02_conflits");
		SpaceCraft.LOGGER.info("[ProjectorTest] navette partielle : {}", (Object) context.computeOnClient(minecraft -> projection.report()));
	}

	// --- Vaisseau qui projette son propre plan, en vol ---------------------------------------------------------

	private static void shipProjection(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		List<BlockPos> removed = List.of(new BlockPos(2, 0, 3), new BlockPos(4, 0, 3), new BlockPos(0, 1, 3), new BlockPos(2, 2, 1));
		int shipId = server.computeOnServer(s -> {
			ServerLevel level = s.overworld();
			for (int x = 0; x <= 4; x++) {
				for (int z = 0; z <= 3; z++) {
					level.setBlock(SHIP.offset(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
				}
			}
			for (int z = 0; z <= 3; z++) {
				level.setBlock(SHIP.offset(0, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
			}
			level.setBlock(SHIP.offset(1, 1, 1), ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
			level.setBlock(SHIP.offset(2, 1, 1), facing(ModBlocks.PROJECTOR, Direction.EAST), Block.UPDATE_ALL);
			level.setBlock(SHIP.offset(3, 1, 2), Cockpits.state(Direction.EAST), Block.UPDATE_ALL);
			level.setBlock(SHIP.offset(2, 2, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
			level.setBlock(SHIP.offset(4, 1, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
			ShipOperationResult result = ShipAssembler.assemble(level, SHIP);
			if (!result.success()) {
				throw new AssertionError("Assemblage refusé : " + result.message().getString());
			}
			ShipEntity ship = result.ship();
			BatteryBlockEntity battery = first(ship, BatteryBlockEntity.class);
			battery.setStored(battery.capacity());
			ProjectorBlockEntity projector = first(ship, ProjectorBlockEntity.class);
			BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Navette d'essai", null, "", 0L, ship.getStorage(),
				state -> state.is(ModBlocks.PROJECTOR));
			projector.setPlan(plan);
			BlockPos projectorLocal = projector.gridPos();
			for (BlockPos offset : removed) {
				BlockPos local = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(SHIP.offset(offset))));
				ship.setBlockState(local, Blocks.AIR.defaultBlockState());
			}
			SpaceCraft.LOGGER.info("[ProjectorTest] vaisseau {} : projecteur local {}", ship.getId(), projectorLocal);
			return ship.getId();
		});
		BlockPos projectorLocal = server.computeOnServer(s -> first(ShipManager.get(s.overworld()).byId(shipId), ProjectorBlockEntity.class).gridPos());
		ClientProjections.Projection projection = awaitProjection(context, shipId, projectorLocal);
		context.waitFor(minecraft -> projection.report().missing() == removed.size() && projection.report().conflicts() == 0, 100);
		server.runOnServer(s -> ShipManager.get(s.overworld()).byId(shipId).setVelocity(new Vector3d(2.0, 0.0, 0.0)));
		context.waitTicks(30);
		Vec3 center = server.computeOnServer(s -> ShipManager.get(s.overworld()).byId(shipId).getTransform().toWorld(new Vec3(2.5, 1.0, 2.0)));
		look(server, center.add(-4.5, 4.0, -5.0), center);
		context.waitTicks(6);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "projector_03_vaisseau_en_vol");
		double speed = server.computeOnServer(s -> ShipManager.get(s.overworld()).byId(shipId).getVelocity().length());
		SpaceCraft.LOGGER.info("[ProjectorTest] vaisseau en vol à {} m/s : {}", String.format(Locale.ROOT, "%.2f", speed),
			context.computeOnClient(minecraft -> projection.report()));
		if (speed < 1.5) {
			throw new AssertionError("Le vaisseau devrait voler : " + speed);
		}
		server.runOnServer(s -> ShipManager.get(s.overworld()).byId(shipId).setVelocity(new Vector3d()));
	}

	// --- Soudeuse à main --------------------------------------------------------------------------------------

	private static void handWelder(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		// Case du plancher de la navette au sud-est (appuyée sur le sol), visée depuis l'extérieur.
		BlockPos cell = WORLD_PROJECTOR.offset(2, 0, 2);
		server.runCommand("gamemode survival @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.getInventory().setItem(0, new ItemStack(ModItems.WELDER));
			player.getInventory().setItem(1, new ItemStack(ModItems.STEEL_PLATE, 8));
			player.getInventory().setSelectedSlot(0);
		});
		Vec3 feet = Vec3.atBottomCenterOf(cell).add(0.0, 0.0, 3.2);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 180 30", feet.x, feet.y, feet.z));
		context.waitTicks(5);
		context.getInput().lookAt(cell);
		context.waitFor(minecraft -> ProjectionTargeting.current() != null && ProjectionTargeting.current().cell().equals(cell), 100);
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
			minecraft.gui.hud.setOverlayMessage(Component.empty(), false);
		});
		context.waitTicks(5);
		Shots.take(context, "projector_04_visee_soudeuse");
		layerKeys(context, cell);
		awaitServerLayers(context, server, ProjectionLayers.Mode.ALL, 2);
		sharedLayers(context, server, cell);
		refusedLayers(context, server, feet, cell);
		postponedLayers(context, server);
		overlappingProjections(context, server, cell);
		context.getInput().holdKey(options -> options.keyUse);
		context.waitFor(minecraft -> minecraft.level.getBlockState(cell).is(ModBlocks.LIGHT_ARMOR_BLOCK), 60);
		context.waitTicks(20);
		Shots.take(context, "projector_05_soudure_main");
		context.waitFor(minecraft -> BuildStage.isComplete(minecraft.level.getBlockState(cell)), 200);
		context.getInput().releaseKey(options -> options.keyUse);
		int plates = server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getInventory().countItem(ModItems.STEEL_PLATE));
		if (plates != 6) {
			throw new AssertionError("Deux plaques auraient dû être prises à l'inventaire : " + plates);
		}
		layerScreen(context, server);
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
	}

	/** Touches des couches, soudeuse en main : la case (couche 1) n'est visée que si sa couche est montrée. */
	private static void layerKeys(ClientGameTestContext context, BlockPos cell) {
		ClientProjections.Projection projection = awaitProjection(context, ProjectionPayload.WORLD, WORLD_PROJECTOR);
		press(context, ModKeyMappings.PROJECTION_LAYER_UP, projection, ProjectionLayers.Mode.SINGLE, 1);
		awaitAim(context, cell, true);
		press(context, ModKeyMappings.PROJECTION_LAYER_UP, projection, ProjectionLayers.Mode.SINGLE, 2);
		awaitAim(context, cell, false);
		if (context.computeOnClient(minecraft -> projection.isBuildable(cell))) {
			throw new AssertionError("Case d'une couche masquée encore posable : " + cell);
		}
		context.waitTicks(5);
		Shots.take(context, "projector_09_couche");
		SpaceCraft.LOGGER.info("[ProjectorTest] couche 2 sur {} : {} restants, {} quads", context.computeOnClient(minecraft -> projection.layerCount()),
			context.computeOnClient(minecraft -> projection.layerRemaining()), context.computeOnClient(minecraft -> projection.meshQuads()));
		press(context, ModKeyMappings.PROJECTION_LAYER_MODE, projection, ProjectionLayers.Mode.UP_TO, 2);
		awaitAim(context, cell, true);
		press(context, ModKeyMappings.PROJECTION_LAYER_MODE, projection, ProjectionLayers.Mode.ALL, 2);
		awaitAim(context, cell, true);
	}

	/** Attend que le projecteur de la navette, côté serveur, ait ces couches. */
	private static void awaitServerLayers(ClientGameTestContext context, TestServerContext server, ProjectionLayers.Mode mode, int layer) {
		ProjectionLayers wanted = new ProjectionLayers(mode, layer);
		ProjectionLayers got = null;
		for (int tick = 0; tick < 60; tick++) {
			got = server.computeOnServer(s -> ((ProjectorBlockEntity) s.overworld().getBlockEntity(WORLD_PROJECTOR)).layers());
			if (wanted.equals(got)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("Couches du serveur attendues : " + wanted + ", obtenues : " + got);
	}

	/** Règle les couches comme le font les touches et l'écran ; elles doivent se montrer dans l'instant. */
	private static void choose(ClientGameTestContext context, ClientProjections.Projection projection, ProjectionLayers.Mode mode, int layer) {
		ProjectionLayers wanted = new ProjectionLayers(mode, layer);
		context.runOnClient(minecraft -> {
			ClientProjections.setLayers(projection, wanted);
			if (!projection.layers().equals(wanted)) {
				throw new AssertionError("Choix montré sans attendre : " + wanted + ", affiché : " + projection.layers());
			}
		});
	}

	private static void clearOverlay(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.gui.hud.setOverlayMessage(Component.empty(), false));
	}

	private static String overlayKey(Minecraft minecraft) {
		Component message = ((HudOverlayAccessor) minecraft.gui.hud).spacecrafttest$overlayMessage();
		return message != null && message.getContents() instanceof TranslatableContents contents ? contents.getKey() : "";
	}

	/**
	 * Rafale de ce joueur : l'affichage garde chaque choix, le serveur finit sur le dernier. Puis Alice, joueur fictif du serveur, change
	 * la couche : ce client la suit, la case masquée n'est plus visée, un mot le dit ; la projection du vaisseau ne bouge pas. Sans
	 * soudeuse en main, pas de mot.
	 */
	private static void sharedLayers(ClientGameTestContext context, TestServerContext server, BlockPos cell) {
		ClientProjections.Projection projection = awaitProjection(context, ProjectionPayload.WORLD, WORLD_PROJECTOR);
		for (int i = 0; i < 24; i++) {
			ProjectionLayers chosen = new ProjectionLayers(ProjectionLayers.Mode.SINGLE, 1 + i % 3);
			choose(context, projection, chosen.mode(), chosen.layer());
			context.waitTick();
			ProjectionLayers shown = context.computeOnClient(minecraft -> projection.layers());
			if (!shown.equals(chosen)) {
				throw new AssertionError("Rafale, choix " + i + " : " + chosen + " attendu, " + shown + " affiché");
			}
		}
		awaitServerLayers(context, server, ProjectionLayers.Mode.SINGLE, 3);
		choose(context, projection, ProjectionLayers.Mode.SINGLE, 1);
		awaitServerLayers(context, server, ProjectionLayers.Mode.SINGLE, 1);
		awaitAim(context, cell, true);
		context.waitTicks(10);

		ServerPlayer alice = server.computeOnServer(s -> TestPlayers.online(s, s.overworld(), Vec3.atBottomCenterOf(WORLD_PROJECTOR.offset(6, 0, 6)),
			new GameProfile(new UUID(0L, 9L), "Alice"), GameType.SURVIVAL));
		try {
			clearOverlay(context);
			crewChange(server, alice, new ProjectionLayers(ProjectionLayers.Mode.SINGLE, 2));
			context.waitFor(minecraft -> projection.layers().equals(new ProjectionLayers(ProjectionLayers.Mode.SINGLE, 2)), 20);
			awaitAim(context, cell, false);
			String key = context.computeOnClient(minecraft -> overlayKey(minecraft));
			if (!key.equals("message.spacecraft.projection.by_crew")) {
				throw new AssertionError("Changement de l'équipier non annoncé : « " + key + " »");
			}
			context.waitTicks(5);
			Shots.take(context, "projector_11_couche_equipier");
			if (context.computeOnClient(minecraft -> ClientProjections.current().stream()
				.anyMatch(p -> p != projection && !p.layers().equals(ProjectionLayers.ALL)))) {
				throw new AssertionError("Couches d'une autre projection changées");
			}

			context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(8));
			context.waitTicks(3);
			clearOverlay(context);
			crewChange(server, alice, new ProjectionLayers(ProjectionLayers.Mode.ALL, 2));
			context.waitFor(minecraft -> projection.layers().mode() == ProjectionLayers.Mode.ALL, 20);
			context.waitTicks(3);
			String silent = context.computeOnClient(minecraft -> overlayKey(minecraft));
			if (!silent.isEmpty()) {
				throw new AssertionError("Changement annoncé sans soudeuse en main : " + silent);
			}
		} finally {
			server.runOnServer(s -> s.getPlayerList().remove(alice));
		}
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(0));
		awaitAim(context, cell, true);
	}

	private static void crewChange(TestServerContext server, ServerPlayer player, ProjectionLayers layers) {
		ProjectionLayersService.Answer answer = server.computeOnServer(s -> ProjectionLayersService.request(player,
			new ProjectionLayersRequestPayload(ProjectionPayload.WORLD, WORLD_PROJECTOR,
				((ProjectorBlockEntity) s.overworld().getBlockEntity(WORLD_PROJECTOR)).plan().id(), layers, 1)));
		if (answer != ProjectionLayersService.Answer.ACCEPTED) {
			throw new AssertionError("Demande de l'équipier : " + answer);
		}
	}

	/** Spectateur : la couche choisie s'affiche, le serveur la refuse ; retour à celles du projecteur, avec un message. */
	private static void refusedLayers(ClientGameTestContext context, TestServerContext server, Vec3 feet, BlockPos cell) {
		ClientProjections.Projection projection = awaitProjection(context, ProjectionPayload.WORLD, WORLD_PROJECTOR);
		server.runCommand("gamemode spectator @a");
		context.waitFor(minecraft -> minecraft.player.isSpectator(), 40);
		clearOverlay(context);
		choose(context, projection, ProjectionLayers.Mode.SINGLE, 3);
		context.waitFor(minecraft -> projection.layers().equals(new ProjectionLayers(ProjectionLayers.Mode.ALL, 2)), 40);
		context.waitFor(minecraft -> overlayKey(minecraft).equals(ProjectionLayersService.REFUSED), 5);
		awaitServerLayers(context, server, ProjectionLayers.Mode.ALL, 2);
		server.runCommand("gamemode survival @a");
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 180 30", feet.x, feet.y, feet.z));
		context.waitTicks(5);
		context.getInput().lookAt(cell);
		awaitAim(context, cell, true);
	}

	/**
	 * Débit épuisé, comme sous un serveur ralenti : le choix reste affiché, sans message, et aboutit seul. Débit qui ne revient jamais :
	 * renvois bornés, puis retour aux couches du serveur avec un message, et plus aucune demande ensuite.
	 */
	private static void postponedLayers(ClientGameTestContext context, TestServerContext server) {
		ClientProjections.Projection projection = awaitProjection(context, ProjectionPayload.WORLD, WORLD_PROJECTOR);
		ProjectionLayers wanted = new ProjectionLayers(ProjectionLayers.Mode.SINGLE, 2);
		context.waitTicks(10);
		clearOverlay(context);
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			RateLimits.forget(player);
			for (int i = 0; i < LogicSettings.configPerSecond; i++) {
				RateLimits.tryConsume(player, RateLimits.Channel.PROJECTION_LAYERS, LogicSettings.configPerSecond);
			}
		});
		choose(context, projection, wanted.mode(), wanted.layer());
		int waited = settle(context, server, projection, wanted, 100);
		if (waited < 15 || !context.computeOnClient(minecraft -> overlayKey(minecraft)).isEmpty()) {
			throw new AssertionError("Choix remis à plus tard : abouti en " + waited + " ticks, message « "
				+ context.computeOnClient(minecraft -> overlayKey(minecraft)) + " »");
		}

		int perSecond = server.computeOnServer(s -> {
			int before = LogicSettings.configPerSecond;
			LogicSettings.configPerSecond = 0;
			return before;
		});
		int tried = 0;
		try {
			ProjectionLayers hopeless = new ProjectionLayers(ProjectionLayers.Mode.SINGLE, 3);
			choose(context, projection, hopeless.mode(), hopeless.layer());
			while (tried < 400 && context.computeOnClient(minecraft -> projection.layers().equals(hopeless))) {
				context.waitTick();
				tried++;
			}
		} finally {
			server.runOnServer(s -> LogicSettings.configPerSecond = perSecond);
		}
		String key = context.computeOnClient(minecraft -> overlayKey(minecraft));
		if (tried < 200 || tried >= 400 || !key.equals(ProjectionLayersService.REFUSED)) {
			throw new AssertionError("Renvois bornés : abandon après " + tried + " ticks, message « " + key + " »");
		}
		context.waitTicks(40);
		settle(context, server, projection, wanted, 1);
		SpaceCraft.LOGGER.info("[ProjectorTest] débit épuisé : choix abouti en {} ticks ; jamais rendu, abandonné en {} ticks", waited, tried);
		choose(context, projection, ProjectionLayers.Mode.ALL, 2);
		awaitServerLayers(context, server, ProjectionLayers.Mode.ALL, 2);
	}

	/** Ticks jusqu'à ce que le serveur ait {@code wanted}, que ce client doit montrer tout du long. */
	private static int settle(ClientGameTestContext context, TestServerContext server, ClientProjections.Projection projection,
		ProjectionLayers wanted, int limit) {
		for (int tick = 0; tick < limit; tick++) {
			ProjectionLayers displayed = context.computeOnClient(minecraft -> projection.layers());
			if (!displayed.equals(wanted)) {
				throw new AssertionError("Affichage attendu " + wanted + " au tick " + tick + ", obtenu " + displayed);
			}
			if (server.computeOnServer(s -> ((ProjectorBlockEntity) s.overworld().getBlockEntity(WORLD_PROJECTOR)).layers()).equals(wanted)) {
				return tick;
			}
			context.waitTick();
		}
		throw new AssertionError("Le serveur n'a jamais reçu " + wanted);
	}

	/** Second projecteur dont le plan couvre la même case : visée par la projection qui la montre, plus du tout si aucune ne la montre. */
	private static void overlappingProjections(ClientGameTestContext context, TestServerContext server, BlockPos cell) {
		BlockPos other = cell.east(3);
		BlockState ground = server.computeOnServer(s -> {
			ServerLevel level = s.overworld();
			BlockState below = level.getBlockState(other.below());
			ShipBlockStorage plan = new ShipBlockStorage();
			plan.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
			plan.setBlockState(new BlockPos(-3, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			plan.setBlockState(new BlockPos(-3, 1, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			battery(level, other.below());
			level.setBlock(other, facing(ModBlocks.PROJECTOR, Direction.NORTH), Block.UPDATE_ALL);
			((ProjectorBlockEntity) level.getBlockEntity(other)).setPlan(save(s, "Chevauchement", plan));
			return below;
		});
		ClientProjections.Projection first = awaitProjection(context, ProjectionPayload.WORLD, WORLD_PROJECTOR);
		ClientProjections.Projection second = awaitProjection(context, ProjectionPayload.WORLD, other);
		choose(context, first, ProjectionLayers.Mode.SINGLE, 2);
		context.waitFor(minecraft -> ProjectionTargeting.current() != null && ProjectionTargeting.current().cell().equals(cell)
			&& ProjectionTargeting.current().projection() == second, 40);
		choose(context, second, ProjectionLayers.Mode.SINGLE, 2);
		awaitAim(context, cell, false);
		choose(context, first, ProjectionLayers.Mode.ALL, 2);
		context.waitFor(minecraft -> ProjectionTargeting.current() != null && ProjectionTargeting.current().cell().equals(cell)
			&& ProjectionTargeting.current().projection() == first, 40);
		awaitServerLayers(context, server, ProjectionLayers.Mode.ALL, 2);
		server.runOnServer(s -> {
			s.overworld().setBlock(other, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			s.overworld().setBlock(other.below(), ground, Block.UPDATE_ALL);
		});
		context.waitFor(minecraft -> !ClientProjections.current().contains(second), 60);
		awaitAim(context, cell, true);
	}

	private static void press(ClientGameTestContext context, KeyMapping key, ClientProjections.Projection projection, ProjectionLayers.Mode mode,
		int layer) {
		context.getInput().pressKey(key);
		context.waitFor(minecraft -> projection.layers().equals(new ProjectionLayers(mode, layer)), 20);
	}

	private static void awaitAim(ClientGameTestContext context, BlockPos cell, boolean aimed) {
		context.waitFor(minecraft -> (ProjectionTargeting.current() != null && ProjectionTargeting.current().cell().equals(cell)) == aimed, 40);
	}

	/** Écran du projecteur, ouvert d'un clic droit à main vide : « + » montre la couche gardée (2) seule, « Tout » rend le reste. */
	private static void layerScreen(ClientGameTestContext context, TestServerContext server) {
		ClientProjections.Projection projection = awaitProjection(context, ProjectionPayload.WORLD, WORLD_PROJECTOR);
		Vec3 feet = Vec3.atBottomCenterOf(WORLD_PROJECTOR).add(0.0, 0.0, 2.5);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 180 30", feet.x, feet.y, feet.z));
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(8));
		context.waitTicks(5);
		context.getInput().lookAt(WORLD_PROJECTOR);
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof ProjectorScreen screen && screen.hasState(), 100);
		clickAt(context, ProjectorScreen::layerUpButtonX);
		context.waitFor(minecraft -> projection.layers().equals(new ProjectionLayers(ProjectionLayers.Mode.SINGLE, 2)), 20);
		context.waitTicks(5);
		Shots.take(context, "projector_10_ecran_couches");
		clickAt(context, screen -> screen.layerModeButtonX(ProjectionLayers.Mode.ALL));
		context.waitFor(minecraft -> projection.layers().equals(new ProjectionLayers(ProjectionLayers.Mode.ALL, 2)), 20);
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(2);
	}

	/** Clic gauche de la vraie souris sur la rangée des couches, à l'abscisse donnée (coordonnées de l'interface). */
	private static void clickAt(ClientGameTestContext context, ToIntFunction<ProjectorScreen> guiX) {
		double[] window = context.computeOnClient(minecraft -> {
			ProjectorScreen screen = (ProjectorScreen) minecraft.gui.screen();
			return new double[] {(double) guiX.applyAsInt(screen) * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
				(double) screen.layerButtonsY() * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()};
		});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTick();
	}

	// --- « Imprimante » : soudeuses du monde ----------------------------------------------------------------

	private static void printer(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos projectorPos = PRINTER.offset(5, 0, 1);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			ShipBlockStorage plan = new ShipBlockStorage();
			plan.setBlockState(projectorPos, facing(ModBlocks.PROJECTOR, Direction.NORTH));
			for (int x = 1; x <= 4; x++) {
				for (int y = 0; y <= 1; y++) {
					for (int z = 2; z <= 3; z++) {
						plan.setBlockState(PRINTER.offset(x, y, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
					}
				}
			}
			level.setBlock(PRINTER, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
			for (int x = 1; x <= 4; x++) {
				level.setBlock(PRINTER.offset(x, 0, 0), ModBlocks.CONVEYOR_TUBE.defaultBlockState(), Block.UPDATE_ALL);
				level.setBlock(PRINTER.offset(x, 0, 1), facing(ModBlocks.SHIP_WELDER, Direction.SOUTH), Block.UPDATE_ALL);
			}
			battery(level, PRINTER.offset(5, 0, 0));
			battery(level, PRINTER.offset(5, 1, 1));
			level.setBlock(projectorPos, facing(ModBlocks.PROJECTOR, Direction.NORTH), Block.UPDATE_ALL);
			((ProjectorBlockEntity) level.getBlockEntity(projectorPos)).setPlan(save(s, "Imprimante", plan));
			((CargoContainerBlockEntity) level.getBlockEntity(PRINTER)).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 64));
		});
		awaitProjection(context, ProjectionPayload.WORLD, projectorPos);
		look(server, Vec3.atCenterOf(PRINTER).add(8.5, 4.5, 7.5), Vec3.atCenterOf(PRINTER).add(2.5, 0.0, 2.0));
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		server.runOnServer(s -> {
			for (int x = 1; x <= 4; x++) {
				((ShipToolBlockEntity) s.overworld().getBlockEntity(PRINTER.offset(x, 0, 1))).setContinuous(true);
			}
		});
		context.waitFor(minecraft -> {
			int built = 0;
			for (int x = 1; x <= 4; x++) {
				for (int z = 2; z <= 3; z++) {
					built += minecraft.level.getBlockState(PRINTER.offset(x, 0, z)).is(ModBlocks.LIGHT_ARMOR_BLOCK) ? 1 : 0;
				}
			}
			return built >= 6;
		}, 200);
		Shots.take(context, "projector_06_impression");
		boolean complete = false;
		for (int tick = 0; tick < 600 && !complete; tick++) {
			context.waitTick();
			complete = server.computeOnServer(s -> ((ProjectorBlockEntity) s.overworld().getBlockEntity(projectorPos)).report().complete());
		}
		if (!complete) {
			throw new AssertionError("Impression inachevée : "
				+ server.computeOnServer(s -> ((ProjectorBlockEntity) s.overworld().getBlockEntity(projectorPos)).report()));
		}
		context.waitTicks(25);
		Shots.take(context, "projector_07_impression_achevee");
		int plates = server.computeOnServer(s -> {
			int count = ((CargoContainerBlockEntity) s.overworld().getBlockEntity(PRINTER)).getItem(0).getCount();
			for (int x = 1; x <= 4; x++) {
				count += ((ShipToolBlockEntity) s.overworld().getBlockEntity(PRINTER.offset(x, 0, 1))).getItem(0).getCount();
			}
			return count;
		});
		SpaceCraft.LOGGER.info("[ProjectorTest] imprimante achevée, {} plaques restantes", plates);
	}

	// --- Budget : hologramme de 4 096 blocs ------------------------------------------------------------------

	private static void largeHologram(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runOnServer(s -> {
			ShipBlockStorage plan = new ShipBlockStorage();
			for (int x = 0; x < 16; x++) {
				for (int y = 0; y < 32; y++) {
					for (int z = 0; z < 16; z++) {
						if (((x + y + z) & 1) == 0) {
							plan.setBlockState(new BlockPos(x, y, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
						}
					}
				}
			}
			ServerLevel level = s.overworld();
			battery(level, PERF.below());
			level.setBlock(PERF, facing(ModBlocks.PROJECTOR, Direction.NORTH), Block.UPDATE_ALL);
			((ProjectorBlockEntity) level.getBlockEntity(PERF)).setPlan(save(s, "Damier", plan));
		});
		look(server, Vec3.atCenterOf(PERF).add(-22.0, 18.0, -22.0), Vec3.atCenterOf(PERF).add(0.0, 16.0, 0.0));
		ClientProjections.Projection projection = awaitProjection(context, ProjectionPayload.WORLD, PERF);
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		long[] before = context.computeOnClient(minecraft -> com.spacecraft.client.projection.HologramRenderer.stats());
		context.waitTicks(40);
		long[] after = context.computeOnClient(minecraft -> com.spacecraft.client.projection.HologramRenderer.stats());
		Shots.take(context, "projector_08_damier_4096");
		long frames = Math.max(1, after[0] - before[0]);
		double emitMs = (after[1] - before[1]) / 1.0e6 / frames;
		double buildMs = context.computeOnClient(minecraft -> projection.lastBuildNanos()) / 1.0e6;
		int quads = context.computeOnClient(minecraft -> projection.meshQuads());
		SpaceCraft.LOGGER.info("[ProjectorTest] hologramme de 4 096 blocs : {} quads, maillage {} ms (cible 1 500), émission {} ms par image "
			+ "(cible 1 ; {} images)", quads, String.format(Locale.ROOT, "%.1f", buildMs), String.format(Locale.ROOT, "%.3f", emitMs), frames);
		if (quads < 4096 * 5 || buildMs > 4_500.0 || emitMs > 3.0) {
			throw new AssertionError("Budget de l'hologramme dépassé : " + quads + " quads, maillage " + buildMs + " ms, émission " + emitMs + " ms");
		}
		// Une couche du damier : 128 blocs sur 4 096, aucune face cachée. En créatif : le serveur refuse les couches d'un spectateur.
		server.runCommand("gamemode creative @a");
		context.waitFor(minecraft -> minecraft.player.isCreative(), 40);
		context.runOnClient(minecraft -> ClientProjections.setLayers(projection, new ProjectionLayers(ProjectionLayers.Mode.SINGLE, 16)));
		context.waitFor(minecraft -> projection.meshQuads() != quads, 100);
		int layerQuads = context.computeOnClient(minecraft -> projection.meshQuads());
		SpaceCraft.LOGGER.info("[ProjectorTest] couche 16 sur {} : {} quads, maillage {} ms", context.computeOnClient(minecraft -> projection.layerCount()),
			layerQuads, String.format(Locale.ROOT, "%.1f", context.computeOnClient(minecraft -> projection.lastBuildNanos()) / 1.0e6));
		if (layerQuads == 0 || layerQuads > 128 * 6) {
			throw new AssertionError("Une seule couche attendue dans l'hologramme : " + layerQuads + " quads");
		}
		// Près de l'hologramme mais à plus de 32 blocs de son projecteur, sans case visée : les touches règlent encore cette projection.
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getInventory().setItem(0, new ItemStack(ModItems.WELDER)));
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(0));
		look(server, Vec3.atCenterOf(PERF).add(-18.0, 30.0, -18.0), Vec3.atCenterOf(PERF).add(-60.0, 60.0, -60.0));
		context.waitTicks(10);
		press(context, ModKeyMappings.PROJECTION_LAYER_UP, projection, ProjectionLayers.Mode.SINGLE, 17);
		server.runOnServer(s -> ((ProjectorBlockEntity) s.overworld().getBlockEntity(PERF)).setPlan(null));
	}
}
