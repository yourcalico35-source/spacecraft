package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintPart;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.BlueprintTransform;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.blueprint.ProjectorIndex;
import com.spacecraft.blueprint.composition.BlueprintComposition;
import com.spacecraft.blueprint.preview.PreviewLayout;
import com.spacecraft.client.preview.BlueprintPreviewClient;
import com.spacecraft.client.preview.CompositionView;
import com.spacecraft.client.preview.PreviewMesh;
import com.spacecraft.client.preview.PreviewMeshes;
import com.spacecraft.client.preview.PreviewPanel;
import com.spacecraft.client.projection.ClientProjections;
import com.spacecraft.client.projection.ProjectionTargeting;
import com.spacecraft.client.projection.ProjectorScreen;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Grue projetée au sol (P9_DESIGN §9.12 ; captures dans build/run/clientGameTest/screenshots) : le socle et son rotor sont bâtis, la flèche
 * ne l'est pas.
 * <ul>
 *   <li>aperçu de l'hôtel des ventes : la flèche y est, à sa place, et sa composition la compte ({@code parts_05}, {@code parts_06}) ;</li>
 *   <li>rotor sans tête : l'écran du projecteur dit qu'une partie attend ({@code parts_01}), la flèche se montre en gris et ne se vise pas, sans
 *       être remaillée à chaque comparaison ({@code parts_07}) ;</li>
 *   <li>base qui a déjà une tête sans que la flèche y soit projetée (boucle d'articulations) : ni flèche grise, ni tête à viser ;</li>
 *   <li>vrai clic droit de la soudeuse à main sur la seule case de la tête : elle naît et se soude, et sa case cesse aussitôt d'être à souder
 *       ({@code parts_08}) ;</li>
 *   <li>tête là : l'hologramme de la flèche paraît dessus et tourne avec elle, sans être remaillé une seule fois ({@code parts_02}) ;</li>
 *   <li>vrai clic droit de la soudeuse à main sur l'hologramme tourné : la case se bâtit sur la tête ; puis la moitié de la flèche
 *       ({@code parts_03}) ;</li>
 *   <li>tête détachée : l'hologramme disparaît, la flèche attend de nouveau ;</li>
 *   <li>mesure : ce que coûte un bloc posé sur le socle quand une flèche grise de 4 000 blocs est remaillée avec lui.</li>
 * </ul>
 */
public class ProjectedPartsClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Coin du socle de 7 × 5, et ses blocs, dans la grille du plan. */
	private static final BlockPos CORNER = new BlockPos(0, GROUND, 6);
	private static final BlockPos PROJECTOR = new BlockPos(1, 1, 1);
	private static final BlockPos BATTERY = new BlockPos(1, 1, 3);
	private static final BlockPos ROTOR = new BlockPos(4, 1, 2);
	/** Dans la grille de la flèche. */
	private static final BlockPos HEAD = new BlockPos(1, 0, 0);
	private static final double TURN = 2.2;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		int interval = BlueprintSettings.syncIntervalTicks;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			preview(context, server);
			server.runOnServer(ProjectedPartsClientGameTest::build);
			waitingScreen(context, server);
			greyArm(context, world, server);
			headedBase(context, server);
			weldHead(context, server);
			turningHologram(context, world, server);
			weld(context, server);
			halfBuilt(context, world, server);
			detached(context, server);
			largeGreyArm(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			BlueprintSettings.syncIntervalTicks = interval;
		}
	}

	// --- Machine ----------------------------------------------------------------------------------------------------

	private static BlockState facing(Block block, Direction direction) {
		return block.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	private static BlueprintData capture(ShipBlockStorage storage) {
		return BlueprintData.capture(UUID.randomUUID(), "Grue", null, "", 0L, storage, state -> state.is(ModBlocks.PROJECTOR));
	}

	private static ShipBlockStorage deck() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x <= 6; x++) {
			for (int z = 0; z <= 4; z++) {
				boolean corner = (x == 0 || x == 6) && (z == 0 || z == 4);
				storage.setBlockState(new BlockPos(x, 0, z), (corner ? ModBlocks.HEAVY_ARMOR_BLOCK : ModBlocks.LIGHT_ARMOR_BLOCK).defaultBlockState());
			}
		}
		storage.setBlockState(PROJECTOR, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		storage.setBlockState(BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(ROTOR, facing(ModBlocks.ROTOR, Direction.UP));
		return storage;
	}

	/** Mât de trois blocs sur la tête, contrepoids d'un côté, flèche de quatre blocs de l'autre, un conteneur au bout. */
	private static ShipBlockStorage arm() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(HEAD, FacingRollBlock.withOrientation(ModBlocks.jointHead(JointKind.ROTOR).defaultBlockState(),
			FacingRollBlock.orientation(facing(ModBlocks.ROTOR, Direction.UP))));
		for (int y = 1; y <= 3; y++) {
			storage.setBlockState(HEAD.above(y), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		}
		storage.setBlockState(HEAD.above(3).west(), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		for (int x = 1; x <= 4; x++) {
			storage.setBlockState(HEAD.above(3).east(x), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			storage.setPaint(HEAD.above(3).east(x), Paint.of(0xD9480F, PaintFinish.STANDARD));
		}
		storage.setBlockState(HEAD.above(2).east(4), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		return storage;
	}

	private static BlueprintData plan() {
		return capture(deck()).withParts(List.of(new BlueprintPart(0, ROTOR, HEAD, 0.0, capture(arm()).grid(0))));
	}

	private static void build(MinecraftServer server) {
		ServerLevel level = server.overworld();
		deck().forEachBlock((x, y, z, state) -> level.setBlock(CORNER.offset(x, y, z), state, Block.UPDATE_ALL));
		BatteryBlockEntity battery = TestBatteries.at(level, CORNER.offset(BATTERY));
		battery.setStored(battery.capacity());
		rotor(server).setAutoHead(false);
		projector(server).setPlan(plan());
	}

	private static ProjectorBlockEntity projector(MinecraftServer server) {
		return (ProjectorBlockEntity) server.overworld().getBlockEntity(CORNER.offset(PROJECTOR));
	}

	private static JointBaseBlockEntity rotor(MinecraftServer server) {
		return (JointBaseBlockEntity) server.overworld().getBlockEntity(CORNER.offset(ROTOR));
	}

	/** Projection de la flèche côté serveur. */
	private static ProjectorIndex.Entry arm(MinecraftServer server) {
		return ProjectorIndex.entries(server.overworld()).stream().filter(entry -> entry.projection().index() == 1).findFirst().orElseThrow();
	}

	/** Projection de la grille {@code part} du plan chez le client, ou null. */
	private static ClientProjections.@Nullable Projection find(int part) {
		return ClientProjections.current().stream().filter(projection -> projection.key().part() == part).findFirst().orElse(null);
	}

	/** Maillage installé de cette grille : un autre objet après chaque remaillage. */
	private static @Nullable Object mesh(int part) {
		return find(part).mesh();
	}

	/** Place la caméra en {@code eye}, tournée vers {@code target}. */
	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}

	private static void watch(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode spectator @a");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		Vec3 center = Vec3.atCenterOf(CORNER.offset(ROTOR)).add(-0.5, 1.3, 0.0);
		// De côté par rapport à la flèche tournée.
		look(server, center.add(5.6, 2.6, -4.1), center);
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
	}

	// --- Étapes -----------------------------------------------------------------------------------------------------

	/** Panneau d'aperçu, comme à l'hôtel des ventes : maquette, composants à souder, puis grille des blocs. */
	private static void preview(ClientGameTestContext context, TestServerContext server) {
		BlueprintData crane = plan();
		context.getInput().resizeWindow(1920, 1080);
		scale(context, 3);
		server.runOnServer(s -> {
			if (!(BlueprintLibrary.get(s).save(crane) instanceof BlueprintLibrary.SaveResult.Saved)) {
				throw new AssertionError("Plan non enregistré");
			}
			ItemStack stack = new ItemStack(ModItems.BLUEPRINT);
			stack.set(ModDataComponents.BLUEPRINT, new BlueprintRef(crane.id(), crane.name(), crane.totalBlockCount()));
			s.getPlayerList().getPlayers().getFirst().setItemInHand(InteractionHand.MAIN_HAND, stack);
		});
		context.waitTicks(3);
		server.runCommand("execute as @p run spacecraft blueprint preview");
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof ContainerScreen && PreviewMeshes.ready(crane.id()) != null
			&& BlueprintPreviewClient.composition(BlueprintPreviewClient.plan(crane.id())) != null, 200);
		context.runOnClient(minecraft -> {
			BlueprintData received = BlueprintPreviewClient.plan(crane.id());
			BlueprintComposition composition = BlueprintPreviewClient.composition(received);
			if (composition.total() != crane.totalBlockCount() || composition.count(ModBlocks.jointHead(JointKind.ROTOR)) != 1
				|| composition.count(ModBlocks.SMALL_CARGO_CONTAINER) != 1) {
				throw new AssertionError("Composition : " + composition.total() + " blocs pour " + crane.totalBlockCount());
			}
			// Chaque grille ne lit que ses voisins : le tout a les quads de l'une et de l'autre, et le socle seul reste ce qu'il était.
			int whole = PreviewMeshes.ready(crane.id()).quadCount();
			int apart = quads(minecraft, capture(deck())) + quads(minecraft, capture(arm()));
			SpaceCraft.LOGGER.info("[ProjectedPartsTest] aperçu : {} quads, socle et flèche à part {}", whole, apart);
			if (whole != apart) {
				throw new AssertionError("Aperçu : " + whole + " quads, " + apart + " attendus");
			}
		});
		hover(context, layout -> new double[] {4.0, 4.0});
		Shots.takeFromFrame(context, "parts_05_apercu");
		hover(context, layout -> new double[] {layout.x() + 20.0, layout.y() + 17.0});
		Shots.takeFromFrame(context, "parts_05_apercu_composants");
		hover(context, layout -> new double[] {CompositionView.buttonX(layout) + CompositionView.BUTTON / 2.0,
			CompositionView.buttonY(layout) + CompositionView.BUTTON / 2.0});
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
		hover(context, layout -> new double[] {4.0, 4.0});
		Shots.takeFromFrame(context, "parts_06_composition");
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		server.runOnServer(s -> {
			BlueprintLibrary.get(s).delete(crane.id());
			s.getPlayerList().getPlayers().getFirst().getInventory().clearContent();
		});
		scale(context, 0);
		context.getInput().resizeWindow(854, 480);
	}

	private static int quads(Minecraft minecraft, BlueprintData plan) {
		return PreviewMesh.build(plan, minecraft.getModelManager().getBlockStateModelSet(), minecraft.getBlockColors(), Integer.MAX_VALUE).quadCount();
	}

	private static void scale(ClientGameTestContext context, int scale) {
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(scale);
			minecraft.resizeGui();
		});
		context.waitTicks(2);
	}

	/** Curseur en ce point du panneau (repère de l'écran), le temps d'une image. */
	private static void hover(ClientGameTestContext context, Function<PreviewLayout, double[]> at) {
		double[] cursor = context.computeOnClient(minecraft -> {
			double[] gui = at.apply(PreviewPanel.layout((ContainerScreen) minecraft.gui.screen()).orElseThrow());
			return new double[] {gui[0] * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
				gui[1] * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()};
		});
		context.getInput().setCursorPos(cursor[0], cursor[1]);
		context.runOnClient(minecraft -> minecraft.gui.toastManager().clear());
		context.waitTicks(3);
	}

	private static void waitingScreen(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("gamemode survival @a");
		BlockPos projector = CORNER.offset(PROJECTOR);
		Vec3 feet = Vec3.atBottomCenterOf(projector).add(0.0, 0.0, -2.2);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 0 30", feet.x, feet.y - 1.0, feet.z));
		context.waitFor(minecraft -> find(0) != null && find(0).report().waitingParts() == 1, 200);
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(8));
		context.waitTicks(5);
		context.getInput().lookAt(projector);
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof ProjectorScreen screen && screen.hasState(), 100);
		// Curseur hors de l'écran du projecteur : pas d'infobulle sur la capture.
		context.getInput().setCursorPos(4.0, 4.0);
		context.waitTicks(5);
		Shots.take(context, "parts_01_ecran_attente");
		ProjectionCompare.Report report = context.computeOnClient(minecraft -> find(0).report());
		int blocks = plan().parts().getFirst().grid().blockCount();
		if (report.waiting() != blocks || report.complete() || report.remaining() != blocks || context.computeOnClient(minecraft -> find(1) != null)) {
			throw new AssertionError("Flèche en attente de sa tête : " + report);
		}
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(2);
	}

	/** Flèche en gris au-dessus du rotor : seule la case de sa tête se vise, et rien n'est remaillé tant que rien ne change. */
	private static void greyArm(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		watch(context, world, server);
		context.waitFor(minecraft -> find(0).mesh() != null && find(0).isBuildable(CORNER.offset(ROTOR).above()), 60);
		context.waitTicks(5);
		Object mesh = context.computeOnClient(minecraft -> mesh(0));
		context.waitTicks(45);
		context.runOnClient(minecraft -> {
			if (mesh(0) != mesh) {
				throw new AssertionError("Hologramme remaillé alors que rien n'a changé");
			}
			if (!find(0).plannedAt(CORNER.offset(ROTOR).above()).is(ModBlocks.jointHead(JointKind.ROTOR))) {
				throw new AssertionError("Tête attendue au-dessus du rotor");
			}
			BlueprintData plan = find(0).plan();
			plan.grid(1).forEachBlock((x, y, z, state) -> {
				BlockPos cell = CORNER.offset(ROTOR).above().offset(new BlockPos(x, y, z).subtract(HEAD));
				if (find(0).isBuildable(cell) != new BlockPos(x, y, z).equals(HEAD)) {
					throw new AssertionError("Case grise visable, ou tête qui ne l'est pas : " + cell);
				}
			});
		});
		Shots.take(context, "parts_07_fleche_grise");
	}

	/** Le serveur dit que la base a déjà une tête : plus rien de gris ni de visable ; elle n'en a plus : tout revient. */
	private static void headedBase(ClientGameTestContext context, TestServerContext server) {
		BlockPos head = CORNER.offset(ROTOR).above();
		int quads = context.computeOnClient(minecraft -> find(0).meshQuads());
		for (int headed : new int[] {1, 0}) {
			server.runOnServer(s -> {
				ProjectorIndex.Entry entry = ProjectorIndex.entries(s.overworld()).stream().filter(e -> e.projection().index() == 0).findFirst().orElseThrow();
				BlueprintTransform transform = entry.projection().transform();
				ServerPlayNetworking.send(s.getPlayerList().getPlayers().getFirst(), new ProjectionPayload(ProjectionPayload.WORLD, CORNER.offset(PROJECTOR), 0,
					s.overworld().dimension().identifier(), false, entry.projection().plan().id(), ProjectionPayload.WORLD, transform.origin(),
					transform.rotation().index(), transform.anchor(), ProjectionLayers.ALL, headed, s.getTickCount()));
			});
			context.waitFor(minecraft -> find(0).meshQuads() == (headed == 1 ? 0 : quads), 60);
			context.runOnClient(minecraft -> {
				boolean aimed = find(0).isBuildable(head) || find(0).plannedAt(head) != null;
				if (quads == 0 || aimed != (headed == 0) || find(0).report().waitingParts() != 1) {
					throw new AssertionError("Base " + (headed == 1 ? "qui a déjà" : "sans") + " tête : visable " + aimed + ", " + find(0).report());
				}
			});
		}
	}

	/** Vrai clic droit tenu sur la case de la tête, avec ses composants exacts : elle naît, puis se soude jusqu'au bout. */
	private static void weldHead(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("gamemode survival @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.getInventory().setItem(0, new ItemStack(ModItems.WELDER));
			int slot = 1;
			for (ConstructionDefinition.ComponentGroup group : ConstructionDefinitions.get(ModBlocks.jointHead(JointKind.ROTOR)).groups()) {
				player.getInventory().setItem(slot++, new ItemStack(group.item(), group.count()));
			}
		});
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(0));
		BlockPos head = CORNER.offset(ROTOR).above();
		Vec3 feet = Vec3.atBottomCenterOf(head).add(0.0, -1.0, 1.95);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 180 0", feet.x, feet.y, feet.z));
		context.waitTicks(5);
		context.getInput().lookAt(head);
		context.waitFor(minecraft -> ProjectionTargeting.current() != null && ProjectionTargeting.current().cell().equals(head), 100);
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.waitTicks(5);
		Shots.take(context, "parts_08_tete_visee");
		// Synchronisation périodique écartée : la naissance de la tête doit partir toute seule.
		int interval = BlueprintSettings.syncIntervalTicks;
		BlueprintSettings.syncIntervalTicks = 100_000;
		context.getInput().holdKey(options -> options.keyUse);
		for (int tick = 0; !server.computeOnServer(s -> rotor(s).hasHead()); tick++) {
			if (tick > 100) {
				throw new AssertionError("Pas de tête : " + server.computeOnServer(s -> rotor(s).status()));
			}
			context.waitTick();
		}
		int late = 0;
		while (context.computeOnClient(minecraft -> find(1) == null || find(0).isBuildable(head))) {
			if (++late > 5) {
				throw new AssertionError("Tête née, sa case se vise encore après " + late + " ticks");
			}
			context.waitTick();
		}
		SpaceCraft.LOGGER.info("[ProjectedPartsTest] tête née : sa case cesse d'être visable en {} tick(s)", late);
		BlueprintSettings.syncIntervalTicks = interval;
		context.waitFor(minecraft -> find(1) != null && find(1).ship(minecraft.level) != null
			&& BuildStage.isComplete(find(1).ship(minecraft.level).getBlockState(find(1).transform().toGrid(HEAD))), 400);
		context.getInput().releaseKey(options -> options.keyUse);
		boolean exact = server.computeOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().removeItemNoUpdate(0);
			return rotor(s).hasHead() && player.getInventory().isEmpty();
		});
		if (!exact) {
			throw new AssertionError("Une tête, et plus aucun composant");
		}
	}

	private static double angle(Minecraft minecraft) {
		ShipEntity ship = find(1).ship(minecraft.level);
		Vec3 east = ship.getTransform().toWorldDir(find(1).transform().toGrid(Direction.EAST).getUnitVec3());
		return Math.atan2(-east.z, east.x);
	}

	private static void turningHologram(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		watch(context, world, server);
		context.waitFor(minecraft -> find(1) != null && find(1).mesh() != null && find(1).meshQuads() > 0 && find(1).ship(minecraft.level) != null, 200);
		context.waitTicks(5);
		Object mesh = context.computeOnClient(minecraft -> mesh(1));
		Object ground = context.computeOnClient(minecraft -> mesh(0));
		double start = context.computeOnClient(ProjectedPartsClientGameTest::angle);
		server.runOnServer(s -> {
			rotor(s).setVelocity(1.0);
			rotor(s).setTarget(TURN);
		});
		for (int tick = 0; tick < 80; tick++) {
			context.waitTick();
			context.runOnClient(minecraft -> {
				if (mesh(1) != mesh || mesh(0) != ground) {
					throw new AssertionError("Hologramme remaillé alors que seul le rotor a bougé");
				}
			});
		}
		double turned = context.computeOnClient(ProjectedPartsClientGameTest::angle) - start;
		SpaceCraft.LOGGER.info("[ProjectedPartsTest] flèche : {} quads, tournée de {}°, bilan {}", context.computeOnClient(minecraft -> find(1).meshQuads()),
			String.format(Locale.ROOT, "%.1f", Math.toDegrees(turned)), context.computeOnClient(minecraft -> find(1).report()));
		if (Math.abs(Math.abs(Mth.wrapDegrees(Math.toDegrees(turned))) - Math.toDegrees(TURN)) > 1.0) {
			throw new AssertionError("L'hologramme devrait avoir tourné avec le rotor : " + Math.toDegrees(turned));
		}
		Shots.take(context, "parts_02_hologramme_rotor_tourne");
	}

	/** Bas du mât, dans l'axe du rotor : vrai clic droit tenu, soudeuse en main, depuis le socle. */
	private static void weld(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("gamemode survival @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.getInventory().setItem(0, new ItemStack(ModItems.WELDER));
			player.getInventory().setItem(1, new ItemStack(ModItems.STEEL_PLATE, 6));
			player.getInventory().setItem(2, new ItemStack(ModItems.METAL_GRID, 2));
		});
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(0));
		BlockPos mast = CORNER.offset(ROTOR).above(2);
		Vec3 feet = Vec3.atBottomCenterOf(mast).add(0.0, -2.0, 1.95);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 180 0", feet.x, feet.y, feet.z));
		context.waitTicks(5);
		context.getInput().lookAt(mast);
		context.waitFor(minecraft -> ProjectionTargeting.current() != null && ProjectionTargeting.current().projection() == find(1), 100);
		BlockPos cell = context.computeOnClient(minecraft -> ProjectionTargeting.current().cell());
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.waitTicks(5);
		Shots.take(context, "parts_04_visee");
		context.getInput().holdKey(options -> options.keyUse);
		context.waitFor(minecraft -> {
			BlockState state = find(1).ship(minecraft.level).getBlockState(cell);
			return state.is(ModBlocks.HEAVY_ARMOR_BLOCK) && BuildStage.isComplete(state);
		}, 400);
		context.getInput().releaseKey(options -> options.keyUse);
		boolean onHead = server.computeOnServer(s -> arm(s).ship().getBlockState(cell).is(ModBlocks.HEAVY_ARMOR_BLOCK)
			&& cell.equals(arm(s).projection().transform().toGrid(HEAD.above())));
		if (!onHead) {
			throw new AssertionError("Bas du mât attendu sur la tête, en " + cell);
		}
		int left = server.computeOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			return player.getInventory().countItem(ModItems.STEEL_PLATE) + player.getInventory().countItem(ModItems.METAL_GRID);
		});
		if (left != 0) {
			throw new AssertionError("Six plaques et deux grilles attendues, il en reste " + left);
		}
	}

	private static void halfBuilt(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runOnServer(s -> {
			ProjectorIndex.Entry entry = arm(s);
			plan().grid(1).forEachBlock((x, y, z, state) -> {
				if (x <= HEAD.getX() + 2 && !new BlockPos(x, y, z).equals(HEAD)) {
					BlockPos cell = entry.projection().transform().toGrid(new BlockPos(x, y, z));
					entry.ship().setBlockState(cell, entry.projection().project(state));
					entry.ship().getStorage().setPaint(cell, entry.projection().paintAt(cell));
				}
			});
		});
		context.waitFor(minecraft -> find(0).report().remaining() == 3 && find(0).report().conflicts() == 0, 100);
		watch(context, world, server);
		Shots.take(context, "parts_03_moitie_soudee");
	}

	private static void detached(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(s -> JointHeads.detach(rotor(s), rotor(s).gridContext(), "test"));
		context.waitFor(minecraft -> find(1) == null && find(0) != null && find(0).report().waitingParts() == 1, 100);
	}

	// --- Mesure -----------------------------------------------------------------------------------------------------

	/** Temps d'un remaillage demandé : part du fil du client, et total jusqu'à la fin du fil de maillage (ms). */
	private record Remesh(double client, double total) {
	}

	/**
	 * Un bloc du socle retiré puis reposé, dix fois : l'hologramme du socle est refait, et la flèche grise avec lui, dans le même maillage. Une
	 * flèche pleine et une flèche en damier (aucune face cachée) de 4 000 blocs, à côté du socle seul (couches de la flèche masquées).
	 */
	private static void largeGreyArm(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		look(server, Vec3.atCenterOf(CORNER.offset(ROTOR)).add(-24.0, 14.0, -24.0), Vec3.atCenterOf(CORNER.offset(ROTOR)).add(0.0, 9.0, 0.0));
		context.waitFor(minecraft -> minecraft.player.isCreative(), 40);
		for (boolean solid : new boolean[] {true, false}) {
			ShipBlockStorage arm = new ShipBlockStorage();
			int blocks = 0;
			for (int y = 0; y < (solid ? 16 : 32); y++) {
				for (int x = 0; x < 16; x++) {
					for (int z = 0; z < 16; z++) {
						if (solid || (x + y + z & 1) == 0) {
							arm.setBlockState(new BlockPos(x, y + 1, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
							blocks++;
						}
					}
				}
			}
			BlockPos head = new BlockPos(8, 0, 8);
			arm.setBlockState(head, arm().getBlockState(HEAD));
			BlueprintData plan = capture(deck()).withParts(List.of(new BlueprintPart(0, ROTOR, head, 0.0, capture(arm).grid(0))));
			server.runOnServer(s -> projector(s).setPlan(plan));
			context.waitFor(minecraft -> find(0) != null && find(0).plan() != null && find(0).plan().id().equals(plan.id()) && find(0).mesh() != null
				&& find(0).meshQuads() > 1000, 200);
			// Le maillage du plan précédent reste affiché le temps de faire le suivant.
			context.waitTicks(40);
			int quads = context.computeOnClient(minecraft -> find(0).meshQuads());
			List<Remesh> grey = remesh(context, server);
			context.runOnClient(minecraft -> ClientProjections.setLayers(find(0), new ProjectionLayers(ProjectionLayers.Mode.UP_TO, 2)));
			context.waitFor(minecraft -> find(0).meshQuads() == 0, 100);
			List<Remesh> alone = remesh(context, server);
			context.runOnClient(minecraft -> ClientProjections.setLayers(find(0), ProjectionLayers.ALL));
			context.waitFor(minecraft -> find(0).meshQuads() == quads, 100);
			SpaceCraft.LOGGER.info("[ProjectedPartsTest] bloc posé sur le socle, flèche grise {} de {} blocs, {} quads : {} ; flèche masquée : {}",
				solid ? "pleine" : "en damier", blocks, quads, summary(grey), summary(alone));
			// Fil du client : une image à 60 par seconde dure 16,7 ms.
			double client = grey.stream().mapToDouble(Remesh::client).sorted().skip(grey.size() / 2).findFirst().orElseThrow();
			if (client > 10.0) {
				throw new AssertionError("Relevé de la flèche grise : " + client + " ms sur le fil du client");
			}
		}
	}

	private static List<Remesh> remesh(ClientGameTestContext context, TestServerContext server) {
		List<Remesh> times = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			boolean built = i % 2 == 1;
			Object before = context.computeOnClient(minecraft -> mesh(0));
			server.runOnServer(s -> s.overworld().setBlock(CORNER, built ? deck().getBlockState(BlockPos.ZERO)
				: Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL));
			context.waitFor(minecraft -> mesh(0) != before, 100);
			times.add(context.computeOnClient(minecraft -> new Remesh(find(0).lastCaptureNanos() / 1.0e6, find(0).lastBuildNanos() / 1.0e6)));
		}
		return times;
	}

	private static String summary(List<Remesh> times) {
		return String.format(Locale.ROOT, "fil du client %.2f ms (médiane ; %.2f au pire), jusqu'au maillage prêt %.1f ms (%.1f au pire)",
			times.stream().mapToDouble(Remesh::client).sorted().skip(times.size() / 2).findFirst().orElseThrow(),
			times.stream().mapToDouble(Remesh::client).max().orElseThrow(),
			times.stream().mapToDouble(Remesh::total).sorted().skip(times.size() / 2).findFirst().orElseThrow(),
			times.stream().mapToDouble(Remesh::total).max().orElseThrow());
	}
}
