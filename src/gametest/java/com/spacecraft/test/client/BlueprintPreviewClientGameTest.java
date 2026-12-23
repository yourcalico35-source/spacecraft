package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.api.BlueprintMarketApi;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.composition.BlockRole;
import com.spacecraft.blueprint.composition.BlueprintComposition;
import com.spacecraft.blueprint.preview.CompositionGrid;
import com.spacecraft.blueprint.preview.PreviewCamera;
import com.spacecraft.blueprint.preview.PreviewLayout;
import com.spacecraft.client.preview.BlueprintPreviewClient;
import com.spacecraft.client.preview.BlueprintPreviewPipRenderer;
import com.spacecraft.client.preview.CompositionView;
import com.spacecraft.client.preview.PreviewMesh;
import com.spacecraft.client.preview.PreviewMeshes;
import com.spacecraft.client.mixin.AbstractContainerScreenAccessor;
import com.spacecraft.client.preview.PreviewPanel;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.FootprintThrusters;
import com.spacecraft.test.Footprints;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Util;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.glfw.GLFW;

/**
 * Aperçu 3D des plans dans un écran de conteneur (P9_DESIGN §9.9 ; captures {@code apercu_*} dans
 * build/run/clientGameTest/screenshots), en solo par la commande d'essai {@code /spacecraft blueprint preview}, fenêtre en
 * 1920 × 1080 :
 * <ul>
 *   <li>maquette texturée à droite du coffre double, à l'échelle 3 ({@code apercu_01}) ;</li>
 *   <li>écran recréé par le serveur avec le même numéro de conteneur (comme une page de l'hôtel des ventes) : panneau gardé
 *       ({@code apercu_02}) ;</li>
 *   <li>vrai glisser dans la vue : le lacet suit (0,8° par pixel d'interface), rotation automatique en pause ; molette : zoom
 *       ×1,1 ({@code apercu_03}) ;</li>
 *   <li>objet porté : un appui dans le panneau relâché hors de la fenêtre ne jette rien ; un appui sur une case relâché dans le
 *       panneau reste au jeu, qui pose l'objet, et le clic suivant marche ; plafond de quads du maillage ;</li>
 *   <li>échelles 2 et 4 ({@code apercu_04}, {@code apercu_05}) ; 1280 × 960 à l'échelle 4 : pas de place, pas de panneau
 *       ({@code apercu_06}) ;</li>
 *   <li>plan introuvable : message à la place de la maquette ({@code apercu_07}), ni bande ni bouton de composition ;</li>
 *   <li>composition : bande des rôles d'une frégate de démonstration sous la vue, infobulle « rôle : n blocs »
 *       ({@code apercu_09}) ; vrai clic sur le bouton bascule (appui et relâchement avalés) : grille des blocs, infobulle du bloc
 *       ({@code apercu_10}), appui dans la grille sans effet sur la vue ; calcul une fois par plan ; retour à la 3D par le bouton
 *       et quand un autre plan s'affiche ; plan de 100 blocs différents : molette pour défiler, bornée, sans zoom
 *       ({@code apercu_11}) ; échelle 4 : rôles en trop regroupés dans une case « +n » ({@code apercu_12}) ;</li>
 *   <li>plan de 4 096 blocs aux faces toutes visibles (24 576 quads) : maillage hors du fil de rendu, aucune image de plus de 50 ms
 *       à l'ouverture, coût moyen d'un rendu de la vue ≤ 4 ms, au plus 30 rendus par seconde en rotation automatique
 *       ({@code apercu_08}) ;</li>
 *   <li>{@code hidePreview} retire le panneau sans fermer la fenêtre, un nouvel aperçu le remet ; la fermeture le retire.</li>
 * </ul>
 */
public class BlueprintPreviewClientGameTest implements FabricClientGameTest {
	private static final String TAG = "[BlueprintPreviewTest]";
	private static final int SLOT_BIG = 12;
	private static final int SLOT_MISSING = 11;
	private static final int SLOT_FRIGATE = 14;
	private static final int SLOT_MUSEUM = 15;
	/** Blocs Minecraft différents du plan « musée » (plus que les 64 cases de la grille à l'échelle 3 : elle défile). */
	private static final int MUSEUM_BLOCKS = 100;

	/** Instants des images (fil du client), pendant la mesure de l'ouverture du gros plan. */
	private static final LongArrayList FRAMES = new LongArrayList();
	private static volatile boolean recording;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		List<UUID> plans = new ArrayList<>();
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("tp @a 0.5 -60 0.5 0 20");
			context.getInput().resizeWindow(1920, 1080);
			guiScale(context, 3);
			try {
				UUID corvette = server.computeOnServer(minecraftServer -> {
					UUID id = save(minecraftServer, "Corvette d'essai", BlueprintPreviewClientGameTest::corvette);
					player(minecraftServer).setItemInHand(InteractionHand.MAIN_HAND, written(id, "Corvette d'essai", 1));
					return id;
				});
				plans.add(corvette);
				UUID big = server.computeOnServer(minecraftServer -> save(minecraftServer, "Croiseur lourd en damier", BlueprintPreviewClientGameTest::lattice));
				plans.add(big);
				UUID frigate = server.computeOnServer(minecraftServer -> save(minecraftServer, "Frégate de démonstration", BlueprintPreviewClientGameTest::frigate));
				plans.add(frigate);
				UUID museum = server.computeOnServer(minecraftServer -> save(minecraftServer, "Musée des blocs", BlueprintPreviewClientGameTest::museum));
				plans.add(museum);
				context.waitTicks(5);

				int containerId = open(context, server, corvette);
				recreated(context, server, containerId);
				dragAndZoom(context);
				carriedItem(context, server);
				scales(context);
				missing(context, server);
				composition(context, server, frigate, museum);
				heavy(context, server, big);
				hideAndClose(context, server, containerId);
			} finally {
				server.runOnServer(minecraftServer -> {
					for (UUID id : plans) {
						BlueprintLibrary.get(minecraftServer).delete(id);
					}
				});
			}
		} finally {
			guiScale(context, 0);
			context.getInput().resizeWindow(854, 480);
		}
	}

	// --- Ouverture, écran recréé -----------------------------------------------------------------------------------------

	private static int open(ClientGameTestContext context, TestServerContext server, UUID id) {
		server.runCommand("execute as @p run spacecraft blueprint preview");
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof ContainerScreen && BlueprintPreviewClient.plan(id) != null
			&& PreviewMeshes.ready(id) != null, 100);
		context.waitTicks(5);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		expect(context.computeOnClient(BlueprintPreviewClientGameTest::describe), "conteneur " + containerId + ", OK, plan reçu, panneau 158",
			"ouverture");
		String mesh = context.computeOnClient(minecraft -> {
			PreviewMesh built = PreviewMeshes.ready(id);
			return built.quadCount() + " quads dont " + built.translucentCount() + " translucides, construit par « " + PreviewMeshes.lastBuildThread()
				+ " » en " + PreviewMeshes.lastBuildNanos() / 1_000 + " µs";
		});
		SpaceCraft.LOGGER.info("{} corvette : {}", TAG, mesh);
		// Plafond de quads : abaissé juste sous le maillage, « trop détaillé » ; égal, maillage entier.
		boolean[] budget = context.computeOnClient(minecraft -> {
			BlueprintData plan = BlueprintPreviewClient.plan(id);
			int quads = PreviewMeshes.ready(id).quadCount();
			var models = minecraft.getModelManager().getBlockStateModelSet();
			return new boolean[] {PreviewMesh.build(plan, models, minecraft.getBlockColors(), quads - 1).tooDetailed(),
				PreviewMesh.build(plan, models, minecraft.getBlockColors(), quads).tooDetailed()};
		});
		if (!budget[0] || budget[1]) {
			throw new AssertionError("Plafond de quads : sous le maillage " + budget[0] + ", égal " + budget[1]);
		}
		hoverOff(context);
		shot(context, "apercu_01_maquette_echelle3");
		return containerId;
	}

	/** Écran recréé par le serveur avec le même numéro de conteneur : le panneau reste. */
	private static void recreated(ClientGameTestContext context, TestServerContext server, int containerId) {
		Object before = context.computeOnClient(minecraft -> minecraft.gui.screen());
		server.runOnServer(minecraftServer -> player(minecraftServer).connection.send(
			new ClientboundOpenScreenPacket(containerId, MenuType.GENERIC_9x6, Component.literal("Page 2"))));
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof ContainerScreen && minecraft.gui.screen() != before, 40);
		context.waitTicks(3);
		expect(context.computeOnClient(BlueprintPreviewClientGameTest::describe), "conteneur " + containerId + ", OK, plan reçu, panneau 158",
			"écran recréé");
		shot(context, "apercu_02_ecran_recree");
	}

	// --- Gestes ------------------------------------------------------------------------------------------------------------

	/** Vrai glisser dans la vue (bouton tenu, curseur déplacé), puis un cran de molette. */
	private static void dragAndZoom(ClientGameTestContext context) {
		double[] center = context.computeOnClient(minecraft -> {
			PreviewLayout layout = layout(minecraft);
			return toWindow(minecraft, layout.viewX() + layout.viewSize() / 2.0, layout.viewY() + layout.viewSize() / 2.0);
		});
		int scale = context.computeOnClient(minecraft -> (int) minecraft.getWindow().getGuiScale());
		context.getInput().setCursorPos(center[0], center[1]);
		context.waitTicks(2);
		float yawBefore = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().yaw());
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		float yawPressed = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().yaw());
		context.getInput().moveCursor(30 * scale, 0);
		context.waitTicks(2);
		context.getInput().moveCursor(30 * scale, 0);
		context.waitTicks(2);
		float yawDragged = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().yaw());
		boolean paused = context.computeOnClient(minecraft -> !BlueprintPreviewClient.camera().autoRotating(Util.getMillis()));
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		boolean released = context.computeOnClient(minecraft -> !BlueprintPreviewClient.camera().dragging() && minecraft.gui.screen() instanceof ContainerScreen);
		float turned = wrapDelta(yawDragged - yawPressed);
		SpaceCraft.LOGGER.info("{} glisser de 60 px d'interface : lacet {} → {} → {} ({}°)", TAG, yawBefore, yawPressed, yawDragged, turned);
		if (Math.abs(turned - 60 * PreviewCamera.DRAG_DEGREES_PER_PIXEL) > 1.0F || !paused || !released) {
			throw new AssertionError("Glisser : lacet tourné de " + turned + "° (attendu 48°), pause " + paused + ", relâché " + released);
		}
		float zoomBefore = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().zoom());
		context.getInput().scroll(1);
		context.waitTicks(2);
		float zoomAfter = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().zoom());
		if (Math.abs(zoomAfter - zoomBefore * PreviewCamera.ZOOM_STEP) > 1.0e-3F) {
			throw new AssertionError("Molette : zoom " + zoomBefore + " → " + zoomAfter);
		}
		shot(context, "apercu_03_glisser_zoom");
		hoverOff(context);
	}

	/**
	 * Objet porté (revue critique de S4). Un appui avalé par le panneau (en-tête au bouton gauche, vue au bouton droit) puis relâché
	 * hors de la fenêtre : rien ne part au serveur, l'objet reste porté, rien n'est jeté. Un appui sur une case (glisser d'objets)
	 * relâché dans le panneau : le jeu finit son geste et pose l'objet dans la case ; le clic suivant le reprend (pas de glisser
	 * figé).
	 */
	private static void carriedItem(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(minecraftServer -> {
			ServerPlayer player = player(minecraftServer);
			player.containerMenu.setCarried(new ItemStack(Items.COBBLESTONE, 16));
			player.containerMenu.broadcastFullState();
		});
		context.waitFor(minecraft -> minecraft.player.containerMenu.getCarried().is(Items.COBBLESTONE), 40);
		double[][] points = context.computeOnClient(minecraft -> {
			PreviewLayout layout = layout(minecraft);
			AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) minecraft.gui.screen();
			AbstractContainerScreenAccessor window = (AbstractContainerScreenAccessor) screen;
			Slot slot = screen.getMenu().getSlot(0);
			return new double[][] {
				toWindow(minecraft, layout.x() + layout.width() / 2.0, layout.y() + 6.0),
				toWindow(minecraft, layout.viewX() + layout.viewSize() / 2.0, layout.viewY() + layout.viewSize() / 2.0),
				toWindow(minecraft, 4.0, screen.height / 2.0),
				toWindow(minecraft, window.spacecraft$leftPos() + slot.x + 8.0, window.spacecraft$topPos() + slot.y + 8.0)};
		});
		double[] header = points[0];
		double[] view = points[1];
		double[] outside = points[2];
		double[] slot = points[3];

		pressAndRelease(context, header, outside, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		expectCarried(context, server, 16, 0, "en-tête, relâché hors de la fenêtre");
		pressAndRelease(context, view, outside, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
		expectCarried(context, server, 16, 0, "vue au bouton droit, relâché hors de la fenêtre");

		context.getInput().setCursorPos(slot[0], slot[1]);
		context.waitTicks(2);
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		context.getInput().moveCursor(3.0, 3.0);
		context.waitTicks(2);
		context.getInput().setCursorPos(header[0], header[1]);
		context.waitTicks(2);
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
		expectCarried(context, server, 0, 16, "case, relâché dans le panneau");
		context.waitTicks(5);
		context.getInput().setCursorPos(slot[0], slot[1]);
		context.waitTicks(2);
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
		expectCarried(context, server, 16, 0, "clic suivant sur la case");

		server.runOnServer(minecraftServer -> {
			ServerPlayer player = player(minecraftServer);
			player.containerMenu.setCarried(ItemStack.EMPTY);
			player.containerMenu.getSlot(0).set(ItemStack.EMPTY);
			player.containerMenu.broadcastFullState();
		});
		context.waitFor(minecraft -> minecraft.player.containerMenu.getCarried().isEmpty(), 40);
		hoverOff(context);
	}

	/** Appui sur {@code from}, curseur porté sur {@code to} bouton tenu, relâchement. */
	private static void pressAndRelease(ClientGameTestContext context, double[] from, double[] to, int button) {
		context.getInput().setCursorPos(from[0], from[1]);
		context.waitTicks(2);
		context.getInput().holdMouse(button);
		context.waitTicks(2);
		context.getInput().setCursorPos(to[0], to[1]);
		context.waitTicks(2);
		context.getInput().releaseMouse(button);
		context.waitTicks(3);
	}

	/**
	 * Côté serveur : {@code carried} pierres portées, {@code inSlot} dans la case 0 du coffre, aucun objet jeté près du joueur ; côté
	 * client : aucun appui du panneau en attente.
	 */
	private static void expectCarried(ClientGameTestContext context, TestServerContext server, int carried, int inSlot, String step) {
		String state = server.computeOnServer(minecraftServer -> {
			ServerPlayer player = player(minecraftServer);
			ItemStack held = player.containerMenu.getCarried();
			ItemStack stored = player.containerMenu.getSlot(0).getItem();
			int thrown = player.level().getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(16.0)).size();
			return (held.is(Items.COBBLESTONE) ? held.getCount() : held.isEmpty() ? 0 : -1) + " portées, "
				+ (stored.is(Items.COBBLESTONE) ? stored.getCount() : stored.isEmpty() ? 0 : -1) + " dans la case, " + thrown + " jetées";
		});
		boolean holding = context.computeOnClient(minecraft -> PreviewPanel.holding());
		SpaceCraft.LOGGER.info("{} objet porté, {} : {}", TAG, step, state);
		expect(state + (holding ? ", appui en attente" : ""), carried + " portées, " + inSlot + " dans la case, 0 jetées", step);
	}

	/**
	 * Échelles 2 et 4 en 1920 × 1080 ; 1280 × 960 à l'échelle 4 (320 × 240 px d'interface) : pas de place, pas de panneau. En
	 * 1280 × 720, le jeu ramène une échelle 4 forcée à 3 (vue de 110 px).
	 */
	private static void scales(ClientGameTestContext context) {
		guiScale(context, 2);
		expectView(context, 158, "échelle 2");
		shot(context, "apercu_04_echelle2");
		guiScale(context, 4);
		expectView(context, 136, "échelle 4");
		shot(context, "apercu_05_echelle4");
		context.getInput().resizeWindow(1280, 720);
		expectView(context, 110, "1280 × 720, échelle 4 ramenée à 3");
		context.getInput().resizeWindow(1280, 960);
		context.waitTicks(3);
		String narrow = context.computeOnClient(BlueprintPreviewClientGameTest::describe);
		if (!narrow.endsWith("sans panneau")) {
			throw new AssertionError("1280 × 960, échelle 4 : " + narrow);
		}
		shot(context, "apercu_06_trop_etroit");
		context.getInput().resizeWindow(1920, 1080);
		guiScale(context, 3);
		expectView(context, 158, "retour à l'échelle 3");
	}

	private static void expectView(ClientGameTestContext context, int viewSize, String step) {
		context.waitTicks(3);
		String state = context.computeOnClient(BlueprintPreviewClientGameTest::describe);
		if (!state.endsWith("panneau " + viewSize)) {
			throw new AssertionError(step + " : « " + state + " », vue de " + viewSize + " px attendue");
		}
	}

	// --- Plan introuvable, gros plan -----------------------------------------------------------------------------------

	private static void missing(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(minecraftServer -> {
			ServerPlayer player = player(minecraftServer);
			player.containerMenu.getSlot(SLOT_MISSING).set(written(UUID.randomUUID(), "Plan disparu", 12));
			shown(BlueprintMarketApi.showPreview(player, SLOT_MISSING), "plan introuvable");
		});
		context.waitFor(minecraft -> BlueprintPreviewClient.current() != null
			&& BlueprintPreviewClient.current().status() == com.spacecraft.network.payload.BlueprintPreviewShowPayload.Status.NOT_FOUND, 40);
		context.waitTicks(2);
		boolean none = context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof AbstractContainerScreen<?> screen
			&& PreviewPanel.composition(screen) == null);
		if (!none) {
			throw new AssertionError("Plan introuvable : la composition s'affiche");
		}
		shot(context, "apercu_07_introuvable");
	}

	/** Plan de 4 096 blocs : maillage hors du fil de rendu, images à l'ouverture, coût et cadence des rendus. */
	private static void heavy(ClientGameTestContext context, TestServerContext server, UUID big) {
		context.runOnClient(minecraft -> {
			FRAMES.clear();
			ScreenEvents.afterExtract(minecraft.gui.screen()).register((screen, graphics, mouseX, mouseY, partialTick) -> {
				if (recording) {
					FRAMES.add(System.nanoTime());
				}
			});
			recording = true;
		});
		server.runOnServer(minecraftServer -> {
			ServerPlayer player = player(minecraftServer);
			player.containerMenu.getSlot(SLOT_BIG).set(written(big, "Croiseur lourd en damier", 4_096));
			shown(BlueprintMarketApi.showPreview(player, SLOT_BIG), "gros plan");
		});
		context.waitFor(minecraft -> PreviewMeshes.ready(big) != null, 200);
		context.waitTicks(20);
		context.runOnClient(minecraft -> recording = false);
		String opening = context.computeOnClient(minecraft -> {
			long worst = 0L;
			for (int i = 1; i < FRAMES.size(); i++) {
				worst = Math.max(worst, FRAMES.getLong(i) - FRAMES.getLong(i - 1));
			}
			PreviewMesh mesh = PreviewMeshes.ready(big);
			return FRAMES.size() + " images, la plus longue " + worst / 1_000 + " µs ; " + mesh.quadCount() + " quads (" + mesh.translucentCount()
				+ " translucides), construit par « " + PreviewMeshes.lastBuildThread() + " » en " + PreviewMeshes.lastBuildNanos() / 1_000 + " µs";
		});
		long worstMicros = context.computeOnClient(minecraft -> {
			long worst = 0L;
			for (int i = 1; i < FRAMES.size(); i++) {
				worst = Math.max(worst, FRAMES.getLong(i) - FRAMES.getLong(i - 1));
			}
			return worst / 1_000;
		});
		String thread = context.computeOnClient(minecraft -> PreviewMeshes.lastBuildThread());
		SpaceCraft.LOGGER.info("{} ouverture du gros plan : {}", TAG, opening);
		context.waitFor(minecraft -> BlueprintPreviewClient.composition(BlueprintPreviewClient.plan(big)) != null, 100);
		String composed = context.computeOnClient(minecraft -> {
			BlueprintComposition composition = BlueprintPreviewClient.composition(BlueprintPreviewClient.plan(big));
			return composition.total() + " blocs, " + composition.roles().size() + " rôles, calculée en " + BlueprintPreviewClient.lastCompositionNanos() / 1_000
				+ " µs sur « " + BlueprintPreviewClient.lastCompositionThread() + " »";
		});
		SpaceCraft.LOGGER.info("{} composition du gros plan : {}", TAG, composed);

		// Rotation automatique (aucun geste depuis plus de 3 s) : cadence et coût des rendus sur 3 s.
		context.waitFor(minecraft -> BlueprintPreviewClient.camera().autoRotating(Util.getMillis()), 200);
		long[] start = context.computeOnClient(minecraft -> new long[] {Util.getMillis(), BlueprintPreviewPipRenderer.renders(),
			BlueprintPreviewPipRenderer.renderNanos(), BlueprintPreviewPipRenderer.emittedQuads()});
		int ticks = 0;
		while (context.computeOnClient(minecraft -> Util.getMillis()) - start[0] < 3_000L) {
			context.waitTick();
			ticks++;
		}
		long[] end = context.computeOnClient(minecraft -> new long[] {Util.getMillis(), BlueprintPreviewPipRenderer.renders(),
			BlueprintPreviewPipRenderer.renderNanos(), BlueprintPreviewPipRenderer.emittedQuads()});
		long renders = end[1] - start[1];
		double seconds = (end[0] - start[0]) / 1000.0;
		double perSecond = renders / seconds;
		double averageMs = renders == 0 ? 0.0 : (end[2] - start[2]) / 1.0e6 / renders;
		long quadsPerRender = renders == 0 ? 0 : (end[3] - start[3]) / renders;
		SpaceCraft.LOGGER.info("{} rotation automatique du gros plan : {} ticks et {} rendus en {} s ({} rendus/s), {} ms par rendu, {} quads émis par rendu",
			TAG, ticks, renders, String.format("%.2f", seconds), String.format("%.1f", perSecond), String.format("%.3f", averageMs), quadsPerRender);
		hoverOff(context);
		shot(context, "apercu_08_gros_plan");
		if (thread.startsWith("Render thread") || !thread.startsWith("SpaceCraft ship mesher")) {
			throw new AssertionError("Gros plan maillé sur le fil « " + thread + " »");
		}
		if (worstMicros > 50_000L) {
			throw new AssertionError("Ouverture du gros plan : image de " + worstMicros / 1_000 + " ms (" + opening + ")");
		}
		if (renders == 0 || perSecond > PreviewCamera.FAST_HZ + 1.0 / seconds + 0.01 || averageMs > 4.0) {
			throw new AssertionError("Gros plan : " + renders + " rendus en " + seconds + " s, " + averageMs + " ms par rendu");
		}
	}

	// --- Composition -------------------------------------------------------------------------------------------------

	/**
	 * Composition (P9_DESIGN §9.9) : bande des rôles, bouton bascule (vrais clics), grille, calcul une fois par plan, retour à la
	 * 3D, défilement d'une grille de 100 blocs, case « +n » de la bande à l'échelle 4.
	 */
	private static void composition(ClientGameTestContext context, TestServerContext server, UUID frigate, UUID museum) {
		for (BlockRole role : BlockRole.values()) {
			if (!context.computeOnClient(minecraft -> Language.getInstance().has(role.translationKey()))) {
				throw new AssertionError("Texte manquant : " + role.translationKey());
			}
		}
		for (String key : List.of("composition", "composition_hint", "view_3d", "view_3d_hint", "hint_grid", "role_count", "role_count_one", "blocks_one")) {
			if (!context.computeOnClient(minecraft -> Language.getInstance().has("gui.spacecraft.blueprint_preview." + key))) {
				throw new AssertionError("Texte manquant : " + key);
			}
		}
		showFromSlot(context, server, SLOT_FRIGATE, frigate, "Frégate de démonstration");
		String counts = context.computeOnClient(minecraft -> {
			BlueprintComposition composition = BlueprintPreviewClient.composition(BlueprintPreviewClient.plan(frigate));
			return composition.count(ModBlocks.REFINERY) + " raffinerie, " + composition.count(ModBlocks.LARGE_HYDROGEN_THRUSTER) + " grand propulseur, "
				+ composition.count(ModBlocks.COCKPIT) + " cockpit, " + composition.roles().size() + " rôles, " + composition.total() + " blocs";
		});
		String timing = context.computeOnClient(minecraft -> BlueprintPreviewClient.lastCompositionNanos() / 1_000 + " µs, fil « "
			+ BlueprintPreviewClient.lastCompositionThread() + " »");
		SpaceCraft.LOGGER.info("{} composition de la frégate : {} ({})", TAG, counts, timing);
		if (timing.contains("Render thread")) {
			throw new AssertionError("Composition calculée sur le fil de rendu : " + timing);
		}
		expect(counts, "1 raffinerie, 1 grand propulseur, 1 cockpit, 10 rôles, " + FRIGATE_BLOCKS[0] + " blocs", "composition de la frégate");
		int computed = context.computeOnClient(minecraft -> BlueprintPreviewClient.compositions());
		context.waitTicks(20);
		int computedLater = context.computeOnClient(minecraft -> BlueprintPreviewClient.compositions());
		if (computedLater != computed) {
			throw new AssertionError("Composition recalculée : " + computed + " → " + computedLater + " en 20 ticks");
		}

		// Bande : survol de la case « Propulsion » (deuxième rôle).
		double[] propulsion = context.computeOnClient(minecraft -> {
			PreviewLayout layout = layout(minecraft);
			int cells = CompositionView.bandCells(layout, 10);
			return toWindow(minecraft, CompositionView.bandX(layout, cells) + CompositionGrid.SLOT + 9.0, CompositionView.bandY(layout) + 9.0);
		});
		context.getInput().setCursorPos(propulsion[0], propulsion[1]);
		context.waitTicks(3);
		frameShot(context, "apercu_09_composition_bande");

		// Bouton bascule : vrai clic ; appui et relâchement avalés, la vue ne bouge pas.
		double[] button = context.computeOnClient(minecraft -> {
			PreviewLayout layout = layout(minecraft);
			return toWindow(minecraft, CompositionView.buttonX(layout) + CompositionView.BUTTON / 2.0, CompositionView.buttonY(layout) + CompositionView.BUTTON / 2.0);
		});
		click(context, button);
		expectGrid(context, true, "clic sur le bouton");

		// Grille : survol du premier bloc (infobulle), appui et glisser dans la grille sans effet sur la vue, molette sans zoom.
		double[][] grid = context.computeOnClient(minecraft -> {
			CompositionGrid shown = CompositionGrid.in(layout(minecraft));
			return new double[][] {toWindow(minecraft, shown.slotX(0) + 9.0, shown.slotY(0) + 9.0),
				toWindow(minecraft, shown.slotX(10) + 9.0, shown.slotY(10) + 9.0)};
		});
		float yaw = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().yaw());
		float zoom = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().zoom());
		int scale = context.computeOnClient(minecraft -> (int) minecraft.getWindow().getGuiScale());
		context.getInput().setCursorPos(grid[1][0], grid[1][1]);
		context.waitTicks(2);
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		boolean dragging = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().dragging());
		context.getInput().moveCursor(20 * scale, 0);
		context.waitTicks(2);
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		context.getInput().scroll(1);
		context.waitTicks(2);
		String view = context.computeOnClient(minecraft -> "lacet " + BlueprintPreviewClient.camera().yaw() + ", zoom " + BlueprintPreviewClient.camera().zoom()
			+ (BlueprintPreviewClient.camera().dragging() ? ", glisser" : "") + (PreviewPanel.holding() ? ", appui en attente" : ""));
		if (dragging) {
			throw new AssertionError("Grille : l'appui a commencé un glisser de la vue");
		}
		expect(view, "lacet " + yaw + ", zoom " + zoom, "grille : appui, glisser et molette");
		context.getInput().setCursorPos(grid[0][0], grid[0][1]);
		context.waitTicks(3);
		frameShot(context, "apercu_10_composition_grille");

		click(context, button);
		expectGrid(context, false, "second clic sur le bouton");
		click(context, button);
		expectGrid(context, true, "troisième clic sur le bouton");

		// Un autre plan : retour à la 3D ; grille de 100 blocs qui défile.
		showFromSlot(context, server, SLOT_MUSEUM, museum, "Musée des blocs");
		expectGrid(context, false, "autre plan");
		click(context, button);
		expectGrid(context, true, "clic sur le bouton du musée");
		int[] bounds = context.computeOnClient(minecraft -> {
			BlueprintComposition composition = BlueprintPreviewClient.composition(BlueprintPreviewClient.plan(museum));
			CompositionGrid shown = CompositionGrid.in(layout(minecraft));
			return new int[] {composition.entries().size(), shown.maxScroll(composition.entries().size())};
		});
		SpaceCraft.LOGGER.info("{} musée : {} blocs différents, {} lignes à faire défiler, composition en {} µs", TAG, bounds[0], bounds[1],
			context.computeOnClient(minecraft -> BlueprintPreviewClient.lastCompositionNanos()) / 1_000);
		if (bounds[0] != MUSEUM_BLOCKS || bounds[1] < 2) {
			throw new AssertionError("Musée : " + bounds[0] + " blocs, défilement " + bounds[1]);
		}
		context.getInput().setCursorPos(grid[0][0], grid[0][1]);
		context.waitTicks(2);
		context.getInput().scroll(-1);
		context.waitTicks(2);
		context.getInput().scroll(-1);
		context.waitTicks(2);
		int scrolled = context.computeOnClient(minecraft -> BlueprintPreviewClient.compositionScroll());
		context.getInput().scroll(-20);
		context.waitTicks(2);
		for (int i = 0; i < 20; i++) {
			context.getInput().scroll(-1);
		}
		context.waitTicks(2);
		int bottom = context.computeOnClient(minecraft -> BlueprintPreviewClient.compositionScroll());
		float zoomAfter = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().zoom());
		expect("défilement " + scrolled + ", bas " + bottom + ", zoom " + zoomAfter, "défilement 2, bas " + bounds[1] + ", zoom " + zoom, "molette dans la grille");
		context.getInput().scroll(1);
		context.waitTicks(3);
		frameShot(context, "apercu_11_composition_defilement");
		for (int i = 0; i < 20; i++) {
			context.getInput().scroll(1);
		}
		context.waitTicks(2);
		expect("défilement " + context.computeOnClient(minecraft -> BlueprintPreviewClient.compositionScroll()), "défilement 0", "retour en haut de la grille");
		click(context, button);
		expectGrid(context, false, "retour à la 3D du musée");

		// Échelle 4 : 10 rôles pour 7 cases, la dernière dit « +4 ».
		showFromSlot(context, server, SLOT_FRIGATE, frigate, "Frégate de démonstration");
		guiScale(context, 4);
		int cells = context.computeOnClient(minecraft -> CompositionView.bandCells(layout(minecraft), 10));
		double[] more = context.computeOnClient(minecraft -> {
			PreviewLayout layout = layout(minecraft);
			return toWindow(minecraft, CompositionView.bandX(layout, cells) + (cells - 1) * CompositionGrid.SLOT + 9.0, CompositionView.bandY(layout) + 9.0);
		});
		context.getInput().setCursorPos(more[0], more[1]);
		context.waitTicks(3);
		frameShot(context, "apercu_12_composition_echelle4");
		guiScale(context, 3);
		if (cells != 7) {
			throw new AssertionError("Bande à l'échelle 4 : " + cells + " cases");
		}
		hoverOff(context);
	}

	/** Montre le plan {@code id} posé dans la case {@code slot} du coffre ; attend le plan et son maillage. */
	private static void showFromSlot(ClientGameTestContext context, TestServerContext server, int slot, UUID id, String name) {
		server.runOnServer(minecraftServer -> {
			ServerPlayer player = player(minecraftServer);
			player.containerMenu.getSlot(slot).set(written(id, name, 1));
			shown(BlueprintMarketApi.showPreview(player, slot), name);
		});
		context.waitFor(minecraft -> BlueprintPreviewClient.current() != null && id.equals(BlueprintPreviewClient.current().planId())
			&& BlueprintPreviewClient.plan(id) != null && PreviewMeshes.ready(id) != null
			&& BlueprintPreviewClient.composition(BlueprintPreviewClient.plan(id)) != null, 200);
		context.waitTicks(3);
	}

	/** Vrai clic gauche (appui, relâchement) en {@code at} : le panneau n'attend plus de relâchement. */
	private static void click(ClientGameTestContext context, double[] at) {
		context.getInput().setCursorPos(at[0], at[1]);
		context.waitTicks(2);
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
	}

	private static void expectGrid(ClientGameTestContext context, boolean shown, String step) {
		String state = context.computeOnClient(minecraft -> (BlueprintPreviewClient.compositionShown() ? "grille" : "vue 3D")
			+ (PreviewPanel.holding() ? ", appui en attente" : "") + (minecraft.gui.screen() instanceof ContainerScreen ? "" : ", fenêtre fermée"));
		expect(state, shown ? "grille" : "vue 3D", step);
	}

	// --- Retrait, fermeture --------------------------------------------------------------------------------------------

	private static void hideAndClose(ClientGameTestContext context, TestServerContext server, int containerId) {
		server.runOnServer(minecraftServer -> BlueprintMarketApi.hidePreview(player(minecraftServer)));
		context.waitFor(minecraft -> BlueprintPreviewClient.current() == null, 40);
		context.waitTicks(2);
		expect(context.computeOnClient(BlueprintPreviewClientGameTest::describe), "aucun aperçu", "retrait");
		if (!context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof ContainerScreen)) {
			throw new AssertionError("Retrait de l'aperçu : la fenêtre s'est fermée");
		}
		server.runOnServer(minecraftServer -> shown(BlueprintMarketApi.showPreview(player(minecraftServer), 13), "nouvel aperçu"));
		context.waitFor(minecraft -> BlueprintPreviewClient.current() != null, 40);
		context.waitTicks(2);
		expect(context.computeOnClient(BlueprintPreviewClientGameTest::describe), "conteneur " + containerId + ", OK, plan reçu, panneau 158",
			"nouvel aperçu");
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		context.waitTicks(3);
		expect(context.computeOnClient(BlueprintPreviewClientGameTest::describe), "aucun aperçu", "fermeture");
	}

	// --- Aides -----------------------------------------------------------------------------------------------------------

	/** État de l'aperçu vu du client : conteneur visé, statut, plan reçu, côté de la vue du panneau affiché par l'écran courant. */
	private static String describe(Minecraft minecraft) {
		BlueprintPreviewClient.Target target = BlueprintPreviewClient.current();
		if (target == null) {
			return "aucun aperçu";
		}
		PreviewLayout layout = layout(minecraft);
		return "conteneur " + target.containerId() + ", " + target.status() + (BlueprintPreviewClient.plan(target.planId()) != null ? ", plan reçu" : "")
			+ (layout != null ? ", panneau " + layout.viewSize() : ", sans panneau");
	}

	private static PreviewLayout layout(Minecraft minecraft) {
		return minecraft.gui.screen() instanceof AbstractContainerScreen<?> screen ? PreviewPanel.layout(screen).orElse(null) : null;
	}

	private static double[] toWindow(Minecraft minecraft, double guiX, double guiY) {
		return new double[] {guiX * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			guiY * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()};
	}

	/** Curseur hors du panneau et des cases (captures sans astuce ni surbrillance). */
	private static void hoverOff(ClientGameTestContext context) {
		context.getInput().setCursorPos(4.0, 4.0);
		context.waitTicks(2);
	}

	private static void guiScale(ClientGameTestContext context, int scale) {
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(scale);
			minecraft.resizeGui();
		});
		context.waitTicks(2);
	}

	/**
	 * Capture de la dernière image réelle (comme F2) : survol et infobulles y figurent, alors que {@link #shot} refait un rendu
	 * hors de la boucle d'images, sans eux.
	 */
	private static void frameShot(ClientGameTestContext context, String name) {
		context.runOnClient(minecraft -> minecraft.gui.toastManager().clear());
		context.waitTicks(2);
		Shots.takeFromFrame(context, name);
	}

	private static void shot(ClientGameTestContext context, String name) {
		context.runOnClient(minecraft -> minecraft.gui.toastManager().clear());
		context.waitTick();
		Shots.take(context, name);
	}

	private static float wrapDelta(float degrees) {
		float wrapped = ((degrees % 360.0F) + 540.0F) % 360.0F - 180.0F;
		return wrapped;
	}

	private static void expect(String actual, String expected, String step) {
		if (!actual.equals(expected)) {
			throw new AssertionError(step + " : « " + actual + " », attendu « " + expected + " »");
		}
	}

	private static void shown(BlueprintMarketApi.Preview answer, String step) {
		if (answer != BlueprintMarketApi.Preview.SHOWN) {
			throw new AssertionError(step + " : " + answer);
		}
	}

	// --- Plans ---------------------------------------------------------------------------------------------------------

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static ItemStack written(UUID id, String name, int blocks) {
		ItemStack stack = new ItemStack(ModItems.BLUEPRINT);
		stack.set(ModDataComponents.BLUEPRINT, new BlueprintRef(id, name, blocks));
		return stack;
	}

	/** Enregistre le plan dans la bibliothèque (supprimé en fin de test) ; renvoie son identifiant. */
	private static UUID save(MinecraftServer server, String name, Consumer<ShipBlockStorage> shape) {
		ShipBlockStorage storage = new ShipBlockStorage();
		shape.accept(storage);
		BlueprintData data = BlueprintData.capture(UUID.randomUUID(), name, null, "", System.currentTimeMillis(), storage, state -> false);
		if (!(BlueprintLibrary.get(server).save(data) instanceof BlueprintLibrary.SaveResult.Saved saved)) {
			throw new AssertionError("plan « " + name + " » non enregistré");
		}
		return data.id();
	}

	/** Petite corvette : coque d'armure légère 9 × 3 × 5, nez en pentes, verrière en verre, feuillage teinté, deux blocs de couleur. */
	private static void corvette(ShipBlockStorage storage) {
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		for (int x = 0; x < 9; x++) {
			for (int z = 0; z < 5; z++) {
				storage.setBlockState(new BlockPos(x, 0, z), armor);
				if (z == 0 || z == 4 || x == 0) {
					storage.setBlockState(new BlockPos(x, 1, z), armor);
				}
			}
		}
		BlockState slope = ModBlocks.LIGHT_ARMOR_SLOPE.defaultBlockState();
		if (slope.hasProperty(HorizontalDirectionalBlock.FACING)) {
			slope = slope.setValue(HorizontalDirectionalBlock.FACING, Direction.EAST);
		}
		for (int z = 1; z < 4; z++) {
			storage.setBlockState(new BlockPos(8, 1, z), slope);
			storage.setBlockState(new BlockPos(7, 2, z), Blocks.GLASS.defaultBlockState());
		}
		storage.setBlockState(new BlockPos(0, 2, 1), Blocks.REDSTONE_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 2, 3), Blocks.LAPIS_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(4, 1, 2), Blocks.OAK_LEAVES.defaultBlockState());
	}

	/**
	 * 4 096 blocs en damier dans une boîte de 32 × 16 × 16 (aucun voisin par une face : les 6 faces de chaque bloc restent),
	 * un bloc sur sept en verre.
	 */
	private static void lattice(ShipBlockStorage storage) {
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		BlockState glass = Blocks.GLASS.defaultBlockState();
		int placed = 0;
		for (int x = 0; x < 32; x++) {
			for (int y = 0; y < 16; y++) {
				for (int z = 0; z < 16; z++) {
					if ((x + y + z) % 2 == 0) {
						storage.setBlockState(new BlockPos(x, y, z), placed++ % 7 == 0 ? glass : armor);
					}
				}
			}
		}
		if (placed != 4_096) {
			throw new AssertionError("damier : " + placed + " blocs");
		}
	}

	/** Blocs de la frégate de démonstration (rempli par {@link #frigate}). */
	private static final int[] FRIGATE_BLOCKS = new int[1];

	/**
	 * Frégate de démonstration : coque d'armure légère, nez en pentes, armes, propulseurs (dont un grand à hydrogène de 48 cases),
	 * énergie, cockpit, foreuse, soute et convoyeurs, connecteur et trains d'atterrissage, raffinerie (16 cases), verre : 10 rôles.
	 */
	private static void frigate(ShipBlockStorage storage) {
		FRIGATE_BLOCKS[0] = 0;
		Block light = ModBlocks.LIGHT_ARMOR_BLOCK;
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 9; z++) {
				put(storage, light, x, 0, z, Direction.EAST);
			}
		}
		for (int z = 0; z < 9; z++) {
			if (z != 4) {
				put(storage, ModBlocks.LIGHT_ARMOR_SLOPE, 16, 0, z, Direction.EAST);
			}
		}
		put(storage, ModBlocks.SHIP_DRILL, 16, 0, 4, Direction.EAST);
		for (int x = 6; x < 9; x++) {
			put(storage, ModBlocks.HEAVY_ARMOR_BLOCK, x, 1, 0, Direction.EAST);
			put(storage, ModBlocks.HEAVY_ARMOR_BLOCK, x, 1, 8, Direction.EAST);
		}
		put(storage, ModBlocks.WINDOW_BLOCK, 12, 1, 4, Direction.EAST);
		// Propulsion, à l'arrière (tuyères vers l'ouest).
		put(storage, ModBlocks.LARGE_HYDROGEN_THRUSTER, -4, 0, 3, Direction.WEST);
		put(storage, ModBlocks.ATMOSPHERIC_THRUSTER, -2, 0, 0, Direction.WEST);
		put(storage, ModBlocks.ATMOSPHERIC_THRUSTER, -2, 0, 8, Direction.WEST);
		put(storage, ModBlocks.HYDROGEN_THRUSTER, -2, 0, 1, Direction.WEST);
		put(storage, ModBlocks.ION_THRUSTER, -2, 0, 7, Direction.WEST);
		// Pilotage, énergie, armes, soute, arrimage, industrie.
		put(storage, ModBlocks.COCKPIT, 13, 1, 3, Direction.EAST);
		put(storage, ModBlocks.GYROSCOPE, 11, 1, 4, Direction.EAST);
		put(storage, ModBlocks.BATTERY, 9, 1, 0, Direction.EAST);
		put(storage, ModBlocks.BATTERY, 10, 1, 0, Direction.EAST);
		put(storage, ModBlocks.SMALL_REACTOR, 8, 1, 6, Direction.EAST);
		put(storage, ModBlocks.SOLAR_PANEL, 0, 1, 0, Direction.UP);
		put(storage, ModBlocks.GATLING_TURRET, 11, 1, 1, Direction.UP);
		put(storage, ModBlocks.GATLING_TURRET, 11, 1, 7, Direction.UP);
		put(storage, ModBlocks.GATLING_GUN, 15, 1, 0, Direction.EAST);
		put(storage, ModBlocks.GATLING_GUN, 15, 1, 8, Direction.EAST);
		put(storage, ModBlocks.MISSILE_LAUNCHER, 14, 1, 0, Direction.EAST);
		for (int x = 1; x < 3; x++) {
			for (int z = 6; z < 8; z++) {
				put(storage, ModBlocks.SMALL_CARGO_CONTAINER, x, 1, z, Direction.EAST);
			}
		}
		for (int z = 2; z < 7; z++) {
			put(storage, ModBlocks.CONVEYOR_TUBE, 3, 1, z, Direction.EAST);
		}
		put(storage, ModBlocks.CONNECTOR, 0, 1, 4, Direction.WEST);
		for (int[] gear : new int[][] {{2, 1}, {2, 7}, {12, 1}, {12, 7}}) {
			put(storage, ModBlocks.LANDING_GEAR, gear[0], -1, gear[1], Direction.DOWN);
		}
		put(storage, ModBlocks.REFINERY, 4, 1, 0, Direction.EAST);
		for (int z = 3; z < 6; z++) {
			put(storage, Blocks.GLASS, 13, 3, z, Direction.EAST);
		}
	}

	/**
	 * Pose un bloc entier (toutes ses cases s'il en a plusieurs) dont la boîte commence en ({@code x}, {@code y}, {@code z}),
	 * l'avant vers {@code front} ; échoue si une case est déjà prise (la disposition se tromperait).
	 */
	private static void put(ShipBlockStorage storage, Block block, int x, int y, int z, Direction front) {
		BlockPos min = new BlockPos(x, y, z);
		if (block instanceof FootprintEntityBlock) {
			ShapeOrientation orientation = FootprintThrusters.orientation(front);
			BlockPos main = Footprints.mainAt(block, min, orientation);
			for (BlockPos cell : Footprints.cells(block, main, orientation)) {
				if (!storage.getBlockState(cell).isAir()) {
					throw new AssertionError(block + " en " + min.toShortString() + " : case " + cell.toShortString() + " déjà prise");
				}
			}
			Footprints.put(storage, block, main, orientation);
		} else {
			if (!storage.getBlockState(min).isAir()) {
				throw new AssertionError(block + " : case " + min.toShortString() + " déjà prise");
			}
			BlockState state = block.defaultBlockState();
			if (state.hasProperty(SEBlock.FACING)) {
				state = state.setValue(SEBlock.FACING, front);
			} else if (state.hasProperty(HorizontalDirectionalBlock.FACING) && front.getAxis().isHorizontal()) {
				state = state.setValue(HorizontalDirectionalBlock.FACING, front);
			}
			storage.setBlockState(min, state);
		}
		FRIGATE_BLOCKS[0]++;
	}

	/**
	 * Musée : {@value #MUSEUM_BLOCKS} blocs Minecraft différents (les premiers par identifiant qui ont un objet, un modèle, ni
	 * block entity ni seconde case), en carré de 10 × 10.
	 */
	private static void museum(ShipBlockStorage storage) {
		List<Block> blocks = BuiltInRegistries.BLOCK.stream()
			.filter(block -> BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals("minecraft") && block.asItem() != Items.AIR)
			.filter(block -> {
				BlockState state = block.defaultBlockState();
				return state.getRenderShape() == RenderShape.MODEL && !state.hasBlockEntity() && !state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
					&& !state.hasProperty(BlockStateProperties.BED_PART);
			})
			.sorted(java.util.Comparator.comparing(block -> BuiltInRegistries.BLOCK.getKey(block).toString()))
			.limit(MUSEUM_BLOCKS)
			.toList();
		for (int i = 0; i < blocks.size(); i++) {
			storage.setBlockState(new BlockPos(i % 10, 0, i / 10), blocks.get(i).defaultBlockState());
		}
	}
}
