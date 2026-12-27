package com.spacecraft.test.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.GravityFieldOutlineRenderer;
import com.spacecraft.client.screen.GravityGeneratorScreen;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.menu.GravityGeneratorMenu;
import com.spacecraft.core.TestHooks;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalGravity;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.gravity.GravityPull;
import com.spacecraft.space.gravity.GravityPullText;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Angle de la gravité (P6B_DESIGN §22) vu par le joueur, en français, dans l'espace, jetpack éteint (captures {@code angle_*} dans
 * build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>écran à bord, réglé à la souris (5°, 15° avec Maj, « Redresser »), et la flèche qui suit à côté du panneau ; la même à l'outil de
 *       construction ;</li>
 *   <li>écran d'un générateur de station : seule la part vers le bas agit ;</li>
 *   <li>tous les textes tiennent dans le panneau, en anglais et en français ;</li>
 *   <li>à 30° et à 45°, le joueur tient debout sans bouger, marche et saute ; à 60°, il glisse ; à 90°, il tombe contre le mur.</li>
 * </ul>
 */
public class GravityAngleClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = 70;
	private static final BlockPos GENERATOR = new BlockPos(34, FLOOR_Y + 1, 0);
	private static final BlockPos STATION = new BlockPos(0, FLOOR_Y + 1, 0);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			server.runCommand("spacecraft space @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
			context.waitTicks(20);
			JetpackClientGameTest.toggleJetpack(context, server, false);
			textsFit(context, "en_us");
			setLanguage(context, "fr_fr");
			try {
				textsFit(context, "fr_fr");
				int shipId = buildShip(context, server);
				screenAboard(context, server, shipId);
				arrowWithTheTool(context, server, shipId);
				onFoot(context, server, shipId);
				station(context, server);
			} finally {
				setLanguage(context, "en_us");
			}
		}
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static ServerLevel space(MinecraftServer server) {
		return server.getLevel(SpaceDimensions.SPACE);
	}

	private static ShipEntity ship(MinecraftServer server, int shipId) {
		return ShipManager.get(space(server)).byId(shipId);
	}

	/** Générateur du vaisseau (le seul à bord). */
	private static GravityGeneratorBlockEntity aboard(MinecraftServer server, int shipId) {
		return (GravityGeneratorBlockEntity) ship(server, shipId).blockEntityHost().get(ship(server, shipId).gravityFields().specs().getFirst().center());
	}

	/** Phrase de l'attraction dans toutes les poses et à tous les angles : deux lignes au plus ; états, libellés et boutons à leur place. */
	private static void textsFit(ClientGameTestContext context, String language) {
		String tooWide = context.computeOnClient(minecraft -> {
			StringBuilder report = new StringBuilder();
			int worst = 0;
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				for (int forward = -175; forward <= 180; forward += 5) {
					for (int side = -175; side <= 180; side += 5) {
						Component text = GravityPullText.of(GravityPull.of(orientation.north().getOpposite(), orientation.up(), forward, side), 1.0F);
						int lines = minecraft.font.split(text, GravityGeneratorScreen.WIDTH - 16).size();
						worst = Math.max(worst, minecraft.font.width(text));
						if (lines > 2 || text.getString().contains("gui.")) {
							report.append(" « ").append(text.getString()).append(" » ").append(lines).append(" lignes");
						}
					}
				}
			}
			SpaceCraft.LOGGER.info("[GravityAngleTest] {} : phrase la plus large, {} pixels", language, worst);
			check(minecraft.font.width(I18n.get("gui.spacecraft.gravity.status.partial_outside_ship") + " (99 %)"), 184, "état partiel", report);
			check(minecraft.font.width(I18n.get("gui.spacecraft.gravity.status.partial_attenuated") + " (99 %)"), 184, "état partiel et atténué", report);
			check(minecraft.font.width(I18n.get("gui.spacecraft.gravity.tilt_forward")), 104, "avant", report);
			check(minecraft.font.width(I18n.get("gui.spacecraft.gravity.tilt_side")), 104, "droite", report);
			check(minecraft.font.width(I18n.get("gui.spacecraft.gravity.straighten")), 70, "redresser", report);
			check(minecraft.font.width(I18n.get("gui.spacecraft.gravity.turn_on")), 100, "marche", report);
			return report.toString();
		});
		expect(tooWide.isEmpty(), "textes absents ou trop larges (" + language + ") :" + tooWide);
	}

	private static void check(int width, int max, String label, StringBuilder report) {
		if (width > max) {
			report.append(' ').append(label).append(' ').append(width).append(" > ").append(max);
		}
	}

	/** Change la langue du client et attend la fin du rechargement (comme {@code GravityAboardClientGameTest}). */
	private static void setLanguage(ClientGameTestContext context, String code) {
		AtomicReference<CompletableFuture<Void>> reload = new AtomicReference<>();
		context.runOnClient(minecraft -> {
			minecraft.getLanguageManager().setSelected(code);
			minecraft.options.languageCode = code;
			reload.set(minecraft.reloadResourcePacks());
		});
		context.waitFor(minecraft -> reload.get().isDone() && minecraft.gui.overlay() == null, 1200);
		context.waitTicks(3);
	}

	private static void fill(ServerLevel level, BlockPos battery) {
		level.setBlockAndUpdate(battery, ModBlocks.ADVANCED_BATTERY.defaultBlockState());
		BatteryBlockEntity entity = TestBatteries.at(level, battery);
		entity.setStored(entity.capacity());
	}

	/** Pont 9 × 9, mur de trois blocs au sud, générateur au milieu, l'avant vers le sud (roulis 0). */
	private static int buildShip(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("execute in spacecraft:space run fill 30 " + FLOOR_Y + " -4 38 " + FLOOR_Y + " 4 spacecraft:light_armor_block");
		server.runCommand("execute in spacecraft:space run fill 30 " + (FLOOR_Y + 1) + " 4 38 " + (FLOOR_Y + 3) + " 4 spacecraft:heavy_armor_block");
		server.runCommand("execute in spacecraft:space run tp @a 34.5 " + (FLOOR_Y + 2) + " -7.5 0 0");
		context.waitTicks(10);
		server.runOnServer(s -> {
			space(s).setBlockAndUpdate(GENERATOR, ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
			fill(space(s), GENERATOR.east());
		});
		context.waitTicks(3);
		server.runCommand("execute in spacecraft:space run spacecraft ship assemble 34 " + FLOOR_Y + " 0");
		context.waitTicks(10);
		return server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(space(s)).nearest(new Vec3(34.5, FLOOR_Y, 0.5), 32.0).orElseThrow();
			ship.setAnchored(true);
			return ship.getId();
		});
	}

	/** Règle l'angle à bord, pose le joueur {@code z} blocs plus loin que le générateur (axe +Z du pont) et attend qu'il soit posé. */
	private static void stand(ClientGameTestContext context, TestServerContext server, int shipId, int degrees, double x, double z) {
		server.runOnServer(s -> {
			GravityGeneratorBlockEntity generator = aboard(s, shipId);
			generator.configure(10, 10, 10, 1.0F, true);
			generator.configureTilt(0, 0);
		});
		context.waitTicks(3);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, shipId);
			Vec3 feet = Vec3.atBottomCenterOf(ship.gravityFields().specs().getFirst().center()).add(x, 0.3, z);
			Vec3 at = AttachFrames.worldPosition(ship.getTransform(), feet, player(s).getEyeHeight());
			player(s).teleportTo(space(s), at.x, at.y, at.z, Set.of(), 0.0F, 25.0F, true);
		});
		context.waitFor(minecraft -> ShipAttachable.isAttached(minecraft.player) && ShipAttachable.of(minecraft.player).onGround, 100);
		context.waitTicks(10);
		server.runOnServer(s -> aboard(s, shipId).configureTilt(degrees, 0));
		context.waitTicks(3);
	}

	private static void screenAboard(ClientGameTestContext context, TestServerContext server, int shipId) {
		openAboard(context, server, shipId);
		expectTilt(context, 0, 0, "à l'ouverture");
		expectArrowFollowsGravity(context, "0°");
		Shots.take(context, "angle_01_ecran_0");
		int forward = 105;
		int side = 119;
		click(context, 185, forward + 6, false);
		expectTilt(context, 5, 0, "un clic");
		click(context, 185, forward + 6, true);
		click(context, 185, forward + 6, true);
		click(context, 123, forward + 6, false);
		expectTilt(context, 30, 0, "deux clics avec Maj, puis un de moins");
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(3);
		expectArrowFollowsGravity(context, "30° vers l'avant");
		Shots.take(context, "angle_02_ecran_30_avant");
		click(context, 123, side + 6, true);
		click(context, 123, side + 6, false);
		expectTilt(context, 30, -20, "vers la gauche");
		context.waitTicks(10);
		expectArrowFollowsGravity(context, "deux angles");
		Shots.take(context, "angle_03_ecran_deux_angles");
		for (int degrees : new int[] {90, 180}) {
			// Replacé à chaque fois : à ces angles, le joueur tombe hors du cadre.
			context.runOnClient(minecraft -> minecraft.player.closeContainer());
			openAboard(context, server, shipId);
			server.runOnServer(s -> aboard(s, shipId).configureTilt(degrees, 0));
			context.waitTicks(3);
			expectArrowFollowsGravity(context, degrees + "°");
			Shots.take(context, "angle_04_ecran_" + degrees);
		}
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		openAboard(context, server, shipId);
		server.runOnServer(s -> {
			aboard(s, shipId).configure(10, 10, 10, -1.0F, true);
			aboard(s, shipId).configureTilt(30, -20);
		});
		context.waitTicks(3);
		expectArrowFollowsGravity(context, "intensité négative");
		click(context, 150, 167, false);
		expectTilt(context, 0, 0, "redressé");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(3);
	}

	/** À bord, une seule flèche, vive, et sa pointe est du côté où la gravité du client fait tomber le joueur. */
	private static void expectArrowFollowsGravity(ClientGameTestContext context, String label) {
		List<GravityFieldOutlineRenderer.Arrow> arrows = context.computeOnClient(minecraft -> GravityFieldOutlineRenderer.shownArrows());
		expect(arrows.size() == 1 && arrows.getFirst().acts(), label + " : flèches " + arrows);
		Vec3 gravity = context.computeOnClient(minecraft -> {
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			ShipEntity ship = ShipManager.get(minecraft.level).byId(attachment.shipId);
			return ShipLocalGravity.at(ship, ship.getTransform(), minecraft.player, attachment.feet);
		});
		expect(gravity.length() > 0.07, label + " : joueur hors du champ, " + gravity);
		expectPoints(arrows.getFirst(), gravity.normalize(), label);
	}

	/** Flèche dont la pointe est vers {@code way}, le bloc en son milieu. */
	private static void expectPoints(GravityFieldOutlineRenderer.Arrow arrow, Vec3 way, String label) {
		Vec3 shown = arrow.tip().subtract(arrow.tail());
		expect(shown.length() > 2.0 && shown.normalize().distanceTo(way) < 1.0e-6, label + " : flèche vers " + shown + ", attendu vers " + way);
		expect(arrow.tip().add(arrow.tail()).scale(0.5).distanceTo(new Vec3(0.5, 0.5, 0.5)) < 1.0e-9, label + " : flèche à côté du bloc, " + arrow);
	}

	/** Dans le monde : le réglage en gris, et la flèche vive droit vers le bas quand il en reste quelque chose. */
	private static void expectStationArrows(ClientGameTestContext context, Vec3 setting, boolean acts) {
		List<GravityFieldOutlineRenderer.Arrow> arrows = context.computeOnClient(minecraft -> GravityFieldOutlineRenderer.shownArrows());
		expect(arrows.size() == (acts ? 2 : 1) && !arrows.getFirst().acts(), "station : flèches " + arrows);
		expectPoints(arrows.getFirst(), setting, "station, réglage");
		if (acts) {
			expect(arrows.getLast().acts(), "station : flèche du bas éteinte");
			expectPoints(arrows.getLast(), new Vec3(0.0, -1.0, 0.0), "station, ce qui agit");
		}
	}

	/** Joueur debout de biais près du générateur sans inclinaison, son écran ouvert. */
	private static void openAboard(ClientGameTestContext context, TestServerContext server, int shipId) {
		stand(context, server, shipId, 0, -2.4, -1.9);
		look(context, -52.0F, 18.0F);
		server.runOnServer(s -> player(s).openMenu(aboard(s, shipId)));
		context.waitForScreen(GravityGeneratorScreen.class);
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(5);
	}

	/** Clic à la souris en un point du panneau. Avec Maj, l'événement est construit ici : le pilote de test clique sans modificateur. */
	private static void click(ClientGameTestContext context, int x, int y, boolean shift) {
		double[] window = context.computeOnClient(minecraft -> {
			int guiWidth = minecraft.getWindow().getGuiScaledWidth();
			int guiHeight = minecraft.getWindow().getGuiScaledHeight();
			// Place du panneau : à gauche du milieu de l'écran.
			int left = Math.max(4, guiWidth / 2 - 72 - GravityGeneratorScreen.WIDTH);
			int top = (guiHeight - GravityGeneratorScreen.HEIGHT) / 2;
			if (shift) {
				MouseButtonEvent event = new MouseButtonEvent(left + x, top + y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, InputConstants.MOD_SHIFT));
				minecraft.gui.screen().mouseClicked(event, false);
				minecraft.gui.screen().mouseReleased(event);
			}
			return new double[] {(left + x) * (double) minecraft.getWindow().getScreenWidth() / guiWidth,
				(top + y) * (double) minecraft.getWindow().getScreenHeight() / guiHeight};
		});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		if (!shift) {
			context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		}
		context.waitTicks(3);
	}

	private static void expectTilt(ClientGameTestContext context, int forward, int side, String label) {
		GravityPull pull = context.computeOnClient(minecraft -> ((GravityGeneratorMenu) minecraft.player.containerMenu).pull());
		expect(pull.forwardTilt() == forward && pull.sideTilt() == side, label + " : " + pull + ", attendu " + forward + "°, " + side + "°");
	}

	/** Générateur visé avec l'outil de construction : la boîte du champ et la flèche, sans écran. */
	private static void arrowWithTheTool(ClientGameTestContext context, TestServerContext server, int shipId) {
		stand(context, server, shipId, 30, -2.4, -1.9);
		server.runOnServer(s -> player(s).getInventory().setSelectedItem(new ItemStack(ModItems.CONSTRUCTION_TOOL)));
		look(context, -52.0F, 18.0F);
		context.waitTicks(10);
		expectArrowFollowsGravity(context, "à l'outil, 30°");
		Shots.take(context, "angle_05_fleche_outil");
		server.runOnServer(s -> player(s).getInventory().setSelectedItem(ItemStack.EMPTY));
		context.waitTicks(3);
	}

	/** Regard du joueur, dans le repère du pont. */
	private static void look(ClientGameTestContext context, float yaw, float pitch) {
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(yaw);
			minecraft.player.setXRot(pitch);
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			attachment.yaw = yaw;
			attachment.pitch = pitch;
		});
	}

	private static ShipAttachment attachment(ClientGameTestContext context) {
		ShipAttachment attachment = context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player));
		expect(attachment != null, "joueur détaché");
		return attachment;
	}

	private static Vec3 feet(ClientGameTestContext context) {
		ShipAttachment attachment = attachment(context);
		return context.computeOnClient(minecraft -> attachment.feet);
	}

	private static int corrections(TestServerContext server) {
		return server.computeOnServer(s -> ServerShipAttachments.session(player(s)).corrections);
	}

	private static void onFoot(ClientGameTestContext context, TestServerContext server, int shipId) {
		for (int degrees : new int[] {30, 45}) {
			stand(context, server, shipId, degrees, -2.0, -2.0);
			int corrections = corrections(server);
			Vec3 start = feet(context);
			context.waitTicks(40);
			Vec3 still = feet(context);
			expect(still.distanceTo(start) < 1.0e-6, degrees + "° : le joueur debout a glissé de " + still.distanceTo(start));
			context.getInput().holdKeyFor(options -> options.keyDown, 6);
			context.waitTicks(6);
			Vec3 walked = feet(context);
			expect(still.z - walked.z > 0.5 && attachment(context).onGround, degrees + "° : à reculons contre la pente, " + still + " → " + walked);
			context.getInput().holdKeyFor(options -> options.keyJump, 2);
			context.waitTicks(25);
			Vec3 landed = feet(context);
			SpaceCraft.LOGGER.info("[GravityAngleTest] {}° : debout {}, reculé {}, retombé d'un saut {}", degrees, still, walked, landed);
			expect(landed.z > walked.z + 0.5 && attachment(context).onGround, degrees + "° : le saut ne suit pas la gravité, " + walked + " → " + landed);
			expect(corrections(server) == corrections, degrees + "° : le serveur a corrigé le joueur");
		}
		stand(context, server, shipId, 60, -2.0, -3.0);
		int corrections = corrections(server);
		Vec3 start = feet(context);
		context.waitTicks(10);
		expect(feet(context).z > start.z + 0.3, "60° : le joueur ne glisse pas, " + start + " → " + feet(context));
		expect(corrections(server) == corrections, "60° : le serveur a corrigé le joueur");
		stand(context, server, shipId, 90, -2.0, -3.0);
		context.waitTicks(40);
		Vec3 against = feet(context);
		double wall = server.computeOnServer(s -> aboard(s, shipId).spec().center().getZ() + 4.0 - 0.3);
		SpaceCraft.LOGGER.info("[GravityAngleTest] 90° : {} (mur à {})", against, String.format(Locale.ROOT, "%.2f", wall));
		expect(Math.abs(against.z - wall) < 1.0e-3, "90° : le joueur n'est pas tombé contre le mur, " + against + ", mur à " + wall);
		Shots.take(context, "angle_06_contre_le_mur");
		server.runOnServer(s -> aboard(s, shipId).configureTilt(0, 0));
		context.waitTicks(10);
	}

	/** Générateur de station incliné de 30° puis de 90° : l'écran dit ce qui agit, la flèche vive reste droite vers le bas. */
	private static void station(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("execute in spacecraft:space run fill -4 " + FLOOR_Y + " -4 4 " + FLOOR_Y + " 4 spacecraft:light_armor_block");
		server.runCommand("execute in spacecraft:space run tp @a 0.5 " + (FLOOR_Y + 1) + " -2.5 0 25");
		context.waitTicks(10);
		server.runOnServer(s -> {
			space(s).setBlockAndUpdate(STATION, ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
			fill(space(s), STATION.east());
			GravityGeneratorBlockEntity generator = (GravityGeneratorBlockEntity) space(s).getBlockEntity(STATION);
			generator.configure(6, 6, 6, 1.0F, true);
			generator.configureTilt(30, 0);
		});
		context.waitTicks(20);
		double gravity = context.computeOnClient(minecraft -> minecraft.player.getGravity());
		expect(Math.abs(gravity - 0.08 * Math.cos(Math.toRadians(30.0))) < 1.0e-9, "gravité du joueur dans la station : " + gravity);
		server.runOnServer(s -> player(s).openMenu((GravityGeneratorBlockEntity) space(s).getBlockEntity(STATION)));
		context.waitForScreen(GravityGeneratorScreen.class);
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(5);
		expectStatus(context, GravityGeneratorBlockEntity.Status.PARTIAL_OUTSIDE_SHIP, 87);
		// Posé face vers le haut, sans roulis : son avant est au sud.
		expectStationArrows(context, new Vec3(0.0, -Math.cos(Math.toRadians(30.0)), 0.5), true);
		Shots.take(context, "angle_07_station_30");
		TestHooks.setNaturalGravity(0.25);
		try {
			context.waitTicks(5);
			expectStatus(context, GravityGeneratorBlockEntity.Status.PARTIAL_ATTENUATED, 43);
			Shots.take(context, "angle_09_station_30_attenuee");
		} finally {
			TestHooks.setNaturalGravity(Double.NaN);
		}
		server.runOnServer(s -> ((GravityGeneratorBlockEntity) space(s).getBlockEntity(STATION)).configureTilt(90, 0));
		context.waitTicks(5);
		expectStatus(context, GravityGeneratorBlockEntity.Status.NO_EFFECT_OUTSIDE_SHIP, 0);
		expectStationArrows(context, new Vec3(0.0, 0.0, 1.0), false);
		Shots.take(context, "angle_08_station_90");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(3);
	}

	private static void expectStatus(ClientGameTestContext context, GravityGeneratorBlockEntity.Status expected, int percent) {
		GravityGeneratorMenu menu = context.computeOnClient(minecraft -> (GravityGeneratorMenu) minecraft.player.containerMenu);
		expect(menu.status() == expected && menu.sharePercent() == percent, "état affiché : " + menu.status() + " (" + menu.sharePercent() + " %), attendu "
			+ expected + " (" + percent + " %)");
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
