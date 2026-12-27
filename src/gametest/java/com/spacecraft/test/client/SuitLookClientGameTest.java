package com.spacecraft.test.client;

import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.screen.MedicalRoomScreen;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.client.suit.FreeOrientation;
import com.spacecraft.client.suit.look.ClientSuitLooks;
import com.spacecraft.client.suit.look.SuitOutfits;
import com.spacecraft.client.suit.look.SuitRender;
import com.spacecraft.client.suit.look.gui.SuitLookScreen;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.MedicalRoomMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.look.Finish;
import com.spacecraft.survival.look.Marking;
import com.spacecraft.survival.look.PieceLook;
import com.spacecraft.survival.look.SuitLook;
import com.spacecraft.survival.look.SuitSlot;
import com.spacecraft.survival.look.VisorLook;
import com.spacecraft.test.mixin.ChatMessagesAccessor;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.Mth;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Tenue des joueurs en solo (docs/SUIT_LOOK_DESIGN.md), captures {@code tenue_NN_*} :
 * <ul>
 *   <li>station : le bouton « Personnaliser la tenue » de la salle médicale ouvre l'écran sans fermer le menu (le soin continue) ; un
 *       clic sur un modèle est appliqué par le serveur ; Échap revient à la salle, puis ferme le menu des deux côtés ; salle éteinte
 *       mais alimentée, les deux écrans le disent, une retouche est refusée et le client reprend la tenue en vigueur ; invisible, le
 *       joueur voit sa tenue dans l'aperçu et nulle part ailleurs ;</li>
 *   <li>tenues portées par des joueurs fictifs : de face, de dos, casque ouvert et fermé, accroupi, visières colorées, de loin
 *       (niveau de détail attendu à 10, 30 et 60 blocs), brillants (contour) ;</li>
 *   <li>assis au poste de pilotage : ni sac ni accessoire ; soi-même en première personne (manche), et en orientation libre au jetpack.</li>
 * </ul>
 */
public class SuitLookClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final BlockPos ROOM = new BlockPos(0, GROUND, 4);
	/** Rangée des joueurs fictifs, tournés vers le nord ; un mur uni derrière eux. */
	private static final Vec3 ROW = new Vec3(0.5, GROUND, 30.5);
	private static final BlockPos COCKPIT = new BlockPos(24, GROUND, 1);
	private static final String MATE = "tenue-";
	/** Le serveur répond comme la 0.3.0 au casque repliable. */
	private static volatile boolean olderServer;
	private static boolean hooked;

	private static final SuitLook PIONEER = SuitLook.DEFAULT.withEnabled(true);
	private static final SuitLook MINER = PIONEER
		.withPiece(SuitSlot.HELMET, new PieceLook(5, 0xE0A020, 0x202020, Finish.WORN))
		.withPiece(SuitSlot.TORSO, new PieceLook(5, 0xE0A020, 0x202020, Finish.WORN))
		.withPiece(SuitSlot.LEFT_ARM, new PieceLook(5, 0xE0A020, 0x202020, Finish.WORN))
		.withPiece(SuitSlot.RIGHT_ARM, new PieceLook(5, 0xE0A020, 0x202020, Finish.WORN))
		.withPiece(SuitSlot.LEFT_LEG, new PieceLook(5, 0xE0A020, 0x202020, Finish.WORN))
		.withPiece(SuitSlot.RIGHT_LEG, new PieceLook(5, 0xE0A020, 0x202020, Finish.WORN))
		.withPiece(SuitSlot.BACKPACK, new PieceLook(3, 0x303030, 0xE0A020, Finish.METAL))
		.withAccessories(0b10_0000_0001_0110)
		.withVisor(new VisorLook(VisorLook.Type.TINTED, 0xFF9020, 60))
		.withMarking(new Marking("MAXOU 07", true, true, 0x101010));

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			station(context, server, world);
			worn(context, server, world);
			seated(context, server, world);
			jetpack(context, server, world);
		} finally {
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
			});
		}
	}

	// --- Station médicale ------------------------------------------------------------------------------

	private static void station(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			for (int slot = 0; slot < SuitOutfits.SLOTS; slot++) {
				SuitOutfits.mine().remove(slot);
			}
		});
		server.runCommand("setblock 0 " + GROUND + " 4 spacecraft:medical_room[facing=north]");
		server.runCommand("setblock 1 " + GROUND + " 4 spacecraft:battery[orientation=north_up]");
		server.runCommand("tp @a 0.5 " + GROUND + " 2.5 0 25");
		context.waitTicks(20);
		server.runOnServer(s -> {
			ServerPlayer player = self(s);
			((BatteryBlockEntity) player.level().getBlockEntity(ROOM.east())).setStored(BlockDefinitions.BATTERY.capacityMWh());
			player.setHealth(4.0F);
			player.openMenu((MenuProvider) player.level().getBlockEntity(ROOM));
		});
		context.waitForScreen(MedicalRoomScreen.class);
		context.waitTicks(20);
		context.getInput().setCursorPos(0.0, 0.0);
		Shots.take(context, "tenue_01_station");

		// Bouton dessiné par l'écran de la salle, pas un widget : son milieu est 50 px sous le centre du panneau.
		clickAt(context, minecraft -> new double[] {minecraft.getWindow().getGuiScaledWidth() / 2.0, minecraft.getWindow().getGuiScaledHeight() / 2.0 + 50.0});
		context.waitForScreen(SuitLookScreen.class);
		context.waitTicks(10);
		Shots.take(context, "tenue_02_ecran_casque");
		// Quatrième casque : appliqué par le serveur, et la première retouche met la tenue.
		click(context, "model.helmet.3");
		context.waitTicks(15);
		SuitLook first = lookOnServer(server);
		expect(first != null && first.enabled() && first.piece(SuitSlot.HELMET).choice() == 3, "casque choisi non appliqué : " + first);
		Shots.take(context, "tenue_03_casque_choisi");
		click(context, "page.colors");
		context.waitTicks(15);
		Shots.take(context, "tenue_04_couleurs");
		for (String section : List.of("visor", "torso", "arms", "back", "accessories", "marking", "lights")) {
			if (section.equals("marking")) {
				context.runOnClient(minecraft -> ClientSuitLooks.edit(MINER));
			}
			click(context, "section." + section);
			context.waitTicks(10);
			Shots.take(context, "tenue_05_rubrique_" + section);
		}
		// Cinquième accessoire : la vignette est éteinte, un clic n'y change rien.
		click(context, "section.accessories");
		context.waitTicks(3);
		int worn = context.computeOnClient(minecraft -> ClientSuitLooks.own().accessories());
		click(context, "model.accessory.0");
		context.waitTicks(3);
		expect(context.computeOnClient(minecraft -> ClientSuitLooks.own().accessories()) == worn, "un cinquième accessoire a été mis");
		Shots.take(context, "tenue_06_quatre_accessoires");
		click(context, "section.outfits");
		context.waitTicks(5);
		click(context, "outfit.empty");
		context.waitTicks(10);
		Shots.take(context, "tenue_07_mes_tenues");
		expect(MINER.equals(lookOnServer(server)), "tenue composée non appliquée : " + lookOnServer(server));

		expect(server.computeOnServer(s -> self(s).getHealth()) > 8.0F, "le soin s'est arrêté pendant la personnalisation");
		invisible(context, server);
		olderServer(context, server, true);
		refusal(context, server);

		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitTicks(3);
		expect(context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof MedicalRoomScreen), "Échap ne revient pas à la salle médicale");
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(3);
		Shots.take(context, "tenue_08_station_a_l_arret");
		setRoom(context, server, true);
		olderServer(context, server, false);
		expect(server.computeOnServer(s -> self(s).containerMenu instanceof MedicalRoomMenu), "menu de la salle fermé côté serveur");
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitTicks(3);
		expect(context.computeOnClient(minecraft -> minecraft.gui.screen() == null), "la salle médicale ne se ferme pas");
		expect(server.computeOnServer(s -> self(s).containerMenu == self(s).inventoryMenu), "menu de la salle resté ouvert côté serveur");
		SpaceCraft.LOGGER.info("[SuitLookTest] station : écran, refus et retours vérifiés");
	}

	/** Invisible, le joueur se voit quand même dans l'aperçu ; dans le monde, sa tenue ne le trahit pas. */
	private static void invisible(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("effect give @a minecraft:invisibility infinite 0 true");
		context.waitFor(minecraft -> minecraft.player.isInvisible(), 40);
		context.waitTicks(3);
		Shots.take(context, "tenue_09_apercu_invisible");
		boolean[] shown = context.computeOnClient(minecraft -> {
			boolean[] suit = new boolean[2];
			ClientSuitLooks.preview(true, false, () -> suit[0] = minecraft.getEntityRenderDispatcher().getRenderer(minecraft.player)
				.createRenderState(minecraft.player, 1.0F).getData(SuitRender.KEY) != null);
			suit[1] = LevelRenderStates.create(minecraft, minecraft.player, 1.0F).getData(SuitRender.KEY) != null;
			return suit;
		});
		expect(shown[0], "aperçu sans tenue pour un joueur invisible");
		expect(!shown[1], "tenue dessinée dans le monde sur un joueur invisible");
		server.runCommand("effect clear @a minecraft:invisibility");
		context.waitFor(minecraft -> !minecraft.player.isInvisible(), 40);
	}

	private static void setRoom(ClientGameTestContext context, TestServerContext server, boolean enabled) {
		server.runOnServer(s -> ((SEBlockEntity) s.overworld().getBlockEntity(ROOM)).setEnabled(enabled));
		context.waitTicks(10);
		expect(context.computeOnClient(minecraft -> minecraft.player.containerMenu instanceof MedicalRoomMenu menu
			&& menu.has(MedicalRoomMenu.FLAG_POWERED) && menu.has(MedicalRoomMenu.FLAG_WORKING) == enabled), "état de la salle mal annoncé à l'écran");
	}

	/**
	 * Serveur en 0.3.0, qui ne connaît pas le casque repliable : il met le premier casque à la place, sans refuser. Le délai passé, le joueur
	 * lit que son choix n'est pas pris, dans l'écran de tenue ou, s'il est fermé, dans la discussion.
	 */
	private static void olderServer(ClientGameTestContext context, TestServerContext server, boolean inScreen) {
		SuitLook folding = MINER.withPiece(SuitSlot.HELMET, MINER.piece(SuitSlot.HELMET).withChoice(SuitSlot.HELMET.models() - 1));
		SuitLook older = MINER.withPiece(SuitSlot.HELMET, MINER.piece(SuitSlot.HELMET).withChoice(0));
		if (!hooked) {
			hooked = true;
			ServerTickEvents.END_SERVER_TICK.register(s -> {
				if (olderServer) {
					s.getPlayerList().getPlayers().stream().filter(player -> folding.equals(player.getAttached(ModAttachments.SUIT_LOOK)))
						.forEach(player -> player.setAttached(ModAttachments.SUIT_LOOK, older));
				}
			});
		}
		context.waitFor(minecraft -> !ClientSuitLooks.recentlyRefused(), 60);
		olderServer = true;
		context.runOnClient(minecraft -> {
			minecraft.gui.hud.getChat().clearMessages(false);
			ClientSuitLooks.edit(folding);
		});
		context.waitTicks(20);
		expect(older.equals(lookOnServer(server)), "ancien serveur mal imité : " + lookOnServer(server));
		expect(context.computeOnClient(minecraft -> ClientSuitLooks.own().equals(folding) && !ClientSuitLooks.recentlyRefused()), "retouche abandonnée trop tôt");
		context.waitFor(minecraft -> ClientSuitLooks.recentlyRefused(), 120);
		context.waitTick();
		expect(context.computeOnClient(minecraft -> ClientSuitLooks.own().equals(older)), "casque inconnu du serveur encore affiché");
		String refused = Component.translatable("gui.spacecraft.look.refused").getString();
		List<String> chat = context.computeOnClient(minecraft -> ((ChatMessagesAccessor) minecraft.gui.hud.getChat()).spacecrafttest$messages()
			.stream().map(message -> message.content().getString()).toList());
		expect(chat.stream().filter(refused::equals).count() == (inScreen ? 0 : 1), "avis dans la discussion : " + chat);
		Shots.take(context, inScreen ? "tenue_19_casque_inconnu_du_serveur" : "tenue_19_casque_inconnu_ecran_ferme");
		olderServer = false;
		server.runOnServer(s -> self(s).setAttached(ModAttachments.SUIT_LOOK, MINER));
		context.waitTicks(60);
	}

	/** Salle éteinte mais alimentée : l'écran le dit ; une retouche envoyée quand même est refusée et disparaît. */
	private static void refusal(ClientGameTestContext context, TestServerContext server) {
		setRoom(context, server, false);
		context.runOnClient(minecraft -> ClientSuitLooks.edit(PIONEER));
		expect(context.computeOnClient(minecraft -> ClientSuitLooks.own().equals(PIONEER)), "retouche non affichée en attendant la réponse");
		context.waitTicks(15);
		Shots.take(context, "tenue_08_salle_eteinte");
		expect(context.computeOnClient(minecraft -> ClientSuitLooks.own().equals(MINER)), "tenue refusée encore affichée");
		expect(MINER.equals(lookOnServer(server)), "tenue refusée appliquée");
	}

	/** Clic de souris au milieu du bouton ou de la vignette dont le texte est {@code gui.spacecraft.look.<key>}. */
	private static void click(ClientGameTestContext context, String key) {
		clickAt(context, minecraft -> {
			String title = Component.translatable("gui.spacecraft.look." + key).getString();
			AbstractWidget widget = find(minecraft.gui.screen(), title);
			if (widget == null) {
				throw new AssertionError("bouton « " + title + " » absent de " + minecraft.gui.screen());
			}
			return new double[] {widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0};
		});
	}

	/** Clic gauche à ce point de l'interface. */
	private static void clickAt(ClientGameTestContext context, Function<Minecraft, double[]> point) {
		double[] window = context.computeOnClient(minecraft -> {
			double[] gui = point.apply(minecraft);
			return new double[] {gui[0] * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
				gui[1] * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()};
		});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTick();
	}

	private static @Nullable AbstractWidget find(@Nullable ContainerEventHandler parent, String title) {
		if (parent == null) {
			return null;
		}
		for (GuiEventListener child : parent.children()) {
			if (child instanceof AbstractWidget widget && widget.getMessage().getString().equals(title)) {
				return widget;
			}
			AbstractWidget inside = child instanceof ContainerEventHandler nested ? find(nested, title) : null;
			if (inside != null) {
				return inside;
			}
		}
		return null;
	}

	// --- Tenues portées ----------------------------------------------------------------------------------

	/** Une tenue par série de pièces, toutes différentes. */
	private static SuitLook series(int series) {
		int[] main = {0xE8E8E8, 0x3B4A3A, 0xD8C8A0, 0x5A6270, 0x2A4C8C, 0xE0A020, 0xF0F0F0, 0xDADADA, 0xC85A28, 0x8C2030, 0x20242C, 0x6A5A48};
		int[] detail = {0x2A5CC8, 0x1A1A1A, 0x8C5A28, 0xD0A020, 0xE8E8E8, 0x202020, 0xC82828, 0x707880, 0x303030, 0xD0A020, 0x20D0E0, 0xB07030};
		Finish finish = Finish.ALL[series % Finish.ALL.length];
		SuitLook look = PIONEER.withEveryPiece(p -> new PieceLook(p.choice(), main[series], detail[series], finish));
		for (SuitSlot slot : SuitSlot.values()) {
			if (slot != SuitSlot.ACCESSORY) {
				look = look.withPiece(slot, look.piece(slot).withChoice(series));
			}
		}
		return look.withVisor(new VisorLook(VisorLook.Type.ALL[series % 3], main[(series + 4) % 12], 60)).withLights(detail[series]);
	}

	private static void worn(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
		for (int row = 0; row < 2; row++) {
			int start = row * 6;
			for (int i = 0; i < 6; i++) {
				mate(server, i, ROW.add(3.75 - i * 1.5, 0.0, 0.0), 180.0F, series(start + i), true);
			}
			look(server, ROW.add(0.0, 1.9, -7.0), ROW.add(0.0, 0.9, 0.0));
			zoomed(context, world, 42, "tenue_10_series_" + start + "_face");
			look(server, ROW.add(0.0, 1.9, 7.0), ROW.add(0.0, 0.9, 0.0));
			zoomed(context, world, 42, "tenue_10_series_" + start + "_dos");
			if (row == 1) {
				server.runOnServer(s -> mates(s).forEach(mate -> SuitService.runtime(mate).set(SuitState.HELMET_CLOSED, false)));
				look(server, ROW.add(0.0, 1.9, -7.0), ROW.add(0.0, 0.9, 0.0));
				zoomed(context, world, 42, "tenue_11_series_6_casque_ouvert");
			}
			server.runOnServer(SuitLookClientGameTest::removeMates);
			context.waitTicks(3);
		}

		// Les casques et le sac qui n'ont pas de série à eux.
		for (int i = 0; i < 2; i++) {
			SuitLook look = series(4 + i);
			look = look.withPiece(SuitSlot.HELMET, look.piece(SuitSlot.HELMET).withChoice(12 + i))
				.withPiece(SuitSlot.BACKPACK, look.piece(SuitSlot.BACKPACK).withChoice(SuitSlot.BACKPACK.models() - i));
			mate(server, i, ROW.add(0.8 - i * 1.6, 0.0, 0.0), 180.0F, look, true);
		}
		look(server, ROW.add(0.0, 1.9, -3.4), ROW.add(0.0, 1.1, 0.0));
		shot(context, world, "tenue_10_casques_12_13_face");
		look(server, ROW.add(0.0, 1.9, 3.4), ROW.add(0.0, 1.1, 0.0));
		shot(context, world, "tenue_10_casques_12_13_dos");
		server.runOnServer(SuitLookClientGameTest::removeMates);
		context.waitTicks(3);

		mate(server, 0, ROW.add(-0.8, 0.0, 0.0), 180.0F, MINER, true);
		mate(server, 1, ROW.add(0.8, 0.0, 0.0), 180.0F, PIONEER, true);
		look(server, ROW.add(0.0, 1.5, -2.9), ROW.add(0.0, 1.05, 0.0));
		shot(context, world, "tenue_12_face_ferme");
		look(server, ROW.add(0.0, 1.5, 2.9), ROW.add(0.0, 1.05, 0.0));
		shot(context, world, "tenue_13_dos");
		look(server, ROW.add(-3.2, 1.5, -1.2), ROW.add(-0.8, 1.05, 0.0));
		shot(context, world, "tenue_14_profil");
		server.runOnServer(s -> mates(s).forEach(mate -> SuitService.runtime(mate).set(SuitState.HELMET_CLOSED, false)));
		look(server, ROW.add(0.0, 1.5, -2.9), ROW.add(0.0, 1.05, 0.0));
		shot(context, world, "tenue_15_face_ouvert");
		server.runOnServer(s -> mates(s).forEach(mate -> mate.setPose(Pose.CROUCHING)));
		shot(context, world, "tenue_16_accroupi");
		server.runOnServer(s -> mates(s).forEach(mate -> mate.setPose(Pose.STANDING)));

		outline(context, server, world);
		detail(context, server, world, 10.0, SuitRender.Detail.FULL);
		detail(context, server, world, 30.0, SuitRender.Detail.PLAIN);
		detail(context, server, world, 60.0, SuitRender.Detail.FAR);
		spyglass(context, server, world);
		server.runOnServer(SuitLookClientGameTest::removeMates);
		context.waitTicks(3);
	}

	/** Joueur brillant : la tenue entière entre dans le contour, et ne coûte rien de plus à un joueur qui n'en a pas. */
	private static void outline(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		int[] plain = suitQuads(context);
		expect(plain[0] > 300 && plain[1] == 0, "faces d'une tenue sans contour : " + plain[0] + " et " + plain[1] + " de contour");
		server.runOnServer(s -> mates(s).forEach(mate -> mate.setGlowingTag(true)));
		shot(context, world, "tenue_18_contour");
		int[] glowing = suitQuads(context);
		expect(glowing[0] == plain[0] && glowing[1] == plain[0], "faces d'une tenue brillante : " + glowing[0] + " et " + glowing[1] + " de contour, au lieu de "
			+ plain[0]);
		server.runOnServer(s -> mates(s).forEach(mate -> mate.setGlowingTag(false)));
		context.waitTicks(3);
	}

	/** Faces soumises pour le premier joueur fictif : {ordinaires, de contour}, relevées par un collecteur qui ne dessine rien. */
	private static int[] suitQuads(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			Entity mate = minecraft.level.players().stream().filter(player -> player != minecraft.player).findFirst().orElseThrow();
			EntityRenderState state = LevelRenderStates.create(minecraft, mate, 1.0F);
			int[] vertices = new int[2];
			SubmitNodeCollector counter = (SubmitNodeCollector) Proxy.newProxyInstance(SubmitNodeCollector.class.getClassLoader(),
				new Class<?>[] {SubmitNodeCollector.class}, (proxy, method, args) -> {
					if (method.getName().equals("submitCustomGeometry")) {
						RenderType type = (RenderType) args[1];
						int kind = type.isOutline() ? 1 : 0;
						expect(kind == 0 || !type.pipeline().isCull(), "contour sans les faces vues de dos : trou à la place d'une visière relevée");
						((SubmitNodeCollector.CustomGeometryRenderer) args[2]).render(((PoseStack) args[0]).last(), counting(vertices, kind));
					}
					return method.getReturnType().isInstance(proxy) ? proxy : null;
				});
			minecraft.getEntityRenderDispatcher().submit(state, new CameraRenderState(), 0.0, 0.0, 0.0, new PoseStack(), counter);
			return new int[] {vertices[0] / 4, vertices[1] / 4};
		});
	}

	/** Compte les sommets écrits d'un bloc ({@code addVertex} à onze arguments), sans rien garder. */
	private static VertexConsumer counting(int[] vertices, int kind) {
		return (VertexConsumer) Proxy.newProxyInstance(VertexConsumer.class.getClassLoader(), new Class<?>[] {VertexConsumer.class},
			(proxy, method, args) -> {
				if (method.getName().equals("addVertex")) {
					vertices[kind]++;
				}
				return method.getReturnType().isInstance(proxy) ? proxy : null;
			});
	}

	/** Niveau de détail à cette distance, puis la capture au zoom. */
	private static void detail(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world, double distance,
			SuitRender.Detail expected) {
		look(server, ROW.add(distance, 1.5, -1.0), ROW.add(0.0, 1.0, 0.0));
		zoomed(context, world, 30, "tenue_17_distance_" + (int) distance);
		expectDetail(context, distance + " blocs", expected);
	}

	/** Dans une longue-vue, les mêmes joueurs à 60 blocs retrouvent tous leurs détails. */
	private static void spyglass(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("gamemode survival @a");
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:spyglass");
		look(server, ROW.add(60.0, 1.62, -1.0), ROW.add(0.0, 1.0, 0.0));
		context.waitTicks(10);
		context.getInput().holdKey(options -> options.keyUse);
		context.waitFor(minecraft -> minecraft.player.isScoping(), 40);
		shot(context, world, "tenue_17_distance_60_longue_vue");
		expectDetail(context, "60 blocs dans une longue-vue", SuitRender.Detail.FULL);
		context.getInput().releaseKey(options -> options.keyUse);
		server.runCommand("clear @a");
		server.runCommand("gamemode spectator @a");
		context.waitTicks(5);
	}

	private static void expectDetail(ClientGameTestContext context, String where, SuitRender.Detail expected) {
		SuitRender.Detail seen = context.computeOnClient(minecraft -> {
			for (Entity entity : minecraft.level.players()) {
				if (entity != minecraft.player) {
					EntityRenderState state = LevelRenderStates.create(minecraft, entity, 1.0F);
					SuitRender.State suit = state.getData(SuitRender.KEY);
					return suit == null ? null : suit.detail();
				}
			}
			return null;
		});
		expect(seen == expected, "détail à " + where + " : " + seen);
	}

	// --- Assis, première personne ------------------------------------------------------------------------

	private static void seated(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		look(server, Vec3.atCenterOf(COCKPIT).add(-6.0, 6.0, -6.0), Vec3.atCenterOf(COCKPIT));
		context.waitTicks(10);
		CockpitGalleryClientGameTest.place(server, COCKPIT, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE);
		mate(server, 0, new Vec3(COCKPIT.getX() - 1.5, GROUND, COCKPIT.getZ() + 0.5), -90.0F, MINER, true);
		server.runOnServer(s -> CockpitGalleryClientGameTest.sit(s.overworld(), mates(s).getFirst(), COCKPIT));
		context.waitTicks(10);
		Vec3 c = new Vec3(COCKPIT.getX() + 0.5, COCKPIT.getY() + 1.0, COCKPIT.getZ() + 0.5);
		cockpitViews(context, world, server, c, "mineur");
		// Le plus haut (antennes) avec les épaulières les plus larges : ce qui dépassait de la coque.
		SuitLook widest = series(9).withPiece(SuitSlot.HELMET, series(6).piece(SuitSlot.HELMET));
		server.runOnServer(s -> mates(s).forEach(mate -> mate.setAttached(ModAttachments.SUIT_LOOK, widest)));
		cockpitViews(context, world, server, c, "large");
		server.runOnServer(s -> mates(s).forEach(mate -> SuitService.runtime(mate).set(SuitState.HELMET_CLOSED, false)));
		cockpitViews(context, world, server, c, "large_ouvert");
		server.runOnServer(s -> {
			mates(s).forEach(Entity::stopRiding);
			removeMates(s);
		});

		// Soi-même : la manche, la tenue en troisième personne, et assis aux commandes.
		server.runCommand("gamemode survival @a");
		server.runCommand("clear @a");
		server.runCommand("tp @a 0.5 " + GROUND + " 12.5 0 10");
		// Interface masquée, Minecraft ne dessine pas la main.
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.waitTicks(20);
		shot(context, world, "tenue_23_premiere_personne_manche");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
		shot(context, world, "tenue_24_troisieme_personne");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
		server.runOnServer(s -> {
			ServerPlayer player = self(s);
			player.snapTo(COCKPIT.getX() - 1.5, COCKPIT.getY(), COCKPIT.getZ() + 0.5, -90.0F, 0.0F);
			CockpitGalleryClientGameTest.sit(s.overworld(), player, COCKPIT);
		});
		context.waitFor(minecraft -> ClientSeat.worldSeat() != null, 100);
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(180.0F);
			minecraft.player.setXRot(30.0F);
		});
		context.waitTicks(80);
		shot(context, world, "tenue_25_premiere_personne_cockpit");
		server.runOnServer(s -> self(s).stopRiding());
		context.waitFor(minecraft -> ClientSeat.worldSeat() == null, 40);
	}

	private static void cockpitViews(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Vec3 c, String name) {
		look(server, c.add(-1.5, 0.7, -2.2), c.add(0.0, 0.1, 0.0));
		shot(context, world, "tenue_20_cockpit_avant_" + name);
		look(server, c.add(-2.5, 0.4, 0.0), c.add(0.0, 0.2, 0.0));
		zoomed(context, world, 45, "tenue_21_cockpit_flanc_" + name);
		look(server, c.add(-1.6, 1.2, 2.6), c.add(0.0, 0.2, 0.0));
		shot(context, world, "tenue_22_cockpit_arriere_" + name);
	}

	// --- Jetpack en orientation libre --------------------------------------------------------------------

	private static void jetpack(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		FreeOrientationScenario.setUp(context, server, () -> world.getConnection().waitForChunksRender());
		server.runCommand("clear @a");
		context.getInput().holdKeyFor(ModKeyMappings.ROLL_LEFT, 12);
		context.waitTicks(3);
		expect(context.computeOnClient(minecraft -> FreeOrientation.isFree()), "vol libre perdu");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
		context.waitTicks(3);
		context.getInput().holdKey(minecraft -> minecraft.keyUp);
		context.waitTicks(6);
		Shots.take(context, "tenue_30_orientation_libre_dos");
		context.getInput().releaseKey(minecraft -> minecraft.keyUp);
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_FRONT));
		context.waitTicks(10);
		Shots.take(context, "tenue_31_orientation_libre_face");
	}

	// --- Aides --------------------------------------------------------------------------------------------

	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runOnServer(s -> self(s).teleport(new TeleportTransition(s.overworld(), eye.add(0.0, -1.62, 0.0), Vec3.ZERO, yaw, pitch,
			TeleportTransition.DO_NOTHING)));
	}

	/** Capture au zoom : champ de {@code degrees}, rendu ensuite. */
	private static void zoomed(ClientGameTestContext context, TestSingleplayerContext world, int degrees, String name) {
		int fov = context.computeOnClient(minecraft -> {
			int before = minecraft.options.fov().get();
			minecraft.options.fov().set(degrees);
			return before;
		});
		shot(context, world, name);
		context.runOnClient(minecraft -> minecraft.options.fov().set(fov));
		// Le champ de la caméra n'est recalculé qu'à l'image suivante : d'ici là, elle paraîtrait grossir.
		context.waitTicks(2);
	}

	private static void shot(ClientGameTestContext context, TestSingleplayerContext world, String name) {
		context.waitTicks(14);
		world.getConnection().waitForChunksRender();
		Shots.take(context, name);
	}

	/** Joueur fictif (côté serveur) portant cette tenue, dans le monde principal. */
	private static void mate(TestServerContext server, int index, Vec3 at, float yaw, SuitLook look, boolean helmetClosed) {
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(new UUID(7L, index), MATE + index), false);
			ServerPlayer mate = new ServerPlayer(s, level, cookie.gameProfile(), cookie.clientInformation());
			Connection connection = new Connection(PacketFlow.SERVERBOUND);
			new EmbeddedChannel(connection);
			s.getPlayerList().placeNewPlayer(connection, mate, cookie);
			mate.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
			mate.setGameMode(GameType.CREATIVE);
			mate.teleport(new TeleportTransition(level, at, Vec3.ZERO, yaw, 0.0F, TeleportTransition.DO_NOTHING));
			mate.setYHeadRot(yaw);
			mate.setYBodyRot(yaw);
			SuitRuntime suit = SuitService.runtime(mate);
			suit.set(SuitState.HELMET_CLOSED, helmetClosed);
			mate.setAttached(ModAttachments.SUIT_LOOK, look);
		});
	}

	private static List<ServerPlayer> mates(MinecraftServer server) {
		return server.getPlayerList().getPlayers().stream().filter(player -> player.getGameProfile().name().startsWith(MATE)).toList();
	}

	private static void removeMates(MinecraftServer server) {
		mates(server).forEach(server.getPlayerList()::remove);
	}

	private static ServerPlayer self(MinecraftServer server) {
		return server.getPlayerList().getPlayers().stream().filter(player -> !player.getGameProfile().name().startsWith(MATE)).findFirst().orElseThrow();
	}

	private static @Nullable SuitLook lookOnServer(TestServerContext server) {
		return server.computeOnServer(s -> self(s).getAttached(ModAttachments.SUIT_LOOK));
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
