package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.hud.SuitHudElement;
import com.spacecraft.client.screen.GravityGeneratorScreen;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.menu.GravityGeneratorMenu;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.space.SpaceDimensions;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Générateur de gravité vu par le joueur, dans l'espace, jetpack éteint (captures dans build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>posé à la main au sol d'une station en regardant devant soi, il est face vers le haut et, alimenté, fait retomber le joueur
 *       ({@code gravite_01_pose}) ; retourné, son écran le dit et le texte tient dans le panneau ({@code gravite_05}) ;</li>
 *   <li>à bord d'un vaisseau à plat, puis sur le flanc et retourné : le joueur approché du pont s'y attache, tombe, marche et saute
 *       à ≈ 1,25 bloc ; la combinaison affiche la gravité ressentie, 1 g ({@code gravite_02} à {@code gravite_04}) ;</li>
 *   <li>hors du vaisseau mais dans son champ : {@link GravityFieldFallScenario} ({@code gravite_06} à {@code gravite_11}).</li>
 * </ul>
 */
public class GravityAboardClientGameTest implements FabricClientGameTest {
	/** Sol de la station : x de −4 à 4, z de −4 à 6, y = 70. Pont du vaisseau : x de 30 à 38, z de −4 à 4, même hauteur. */
	private static final int FLOOR_Y = 70;
	private static final int SHIP_X = 34;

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
			handPlacedInAStation(context, server);
			int shipId = buildShip(context, server);
			aboard(context, server, shipId, 0.0, "gravite_02_a_plat");
			aboard(context, server, shipId, 90.0, "gravite_03_sur_le_flanc");
			aboard(context, server, shipId, 180.0, "gravite_04_retourne");
			GravityFieldFallScenario fall = new GravityFieldFallScenario(context, server, "gravite");
			fall.run();
			fall.finish();
		}
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static ServerLevel space(MinecraftServer server) {
		return server.getLevel(SpaceDimensions.SPACE);
	}

	private static void fillBattery(ServerLevel level, BlockPos pos) {
		BatteryBlockEntity battery = TestBatteries.at(level, pos);
		battery.setStored(battery.capacity());
	}

	/** Générateur posé à la main à 3 blocs devant soi, regard peu plongeant ; une batterie contre lui : le joueur retombe. */
	private static void handPlacedInAStation(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("execute in spacecraft:space run fill -4 " + FLOOR_Y + " -4 4 " + FLOOR_Y + " 6 spacecraft:light_armor_block");
		server.runCommand("execute in spacecraft:space run tp @a 0.5 " + (FLOOR_Y + 1) + " 0.5 0 0");
		context.waitTicks(20);
		server.runOnServer(s -> player(s).getInventory().setSelectedItem(new ItemStack(ModBlocks.GRAVITY_GENERATOR)));
		context.waitTicks(3);
		BlockPos support = new BlockPos(0, FLOOR_Y, 3);
		// Regard vers le sud, 28° sous l'horizon : le dessus du bloc de sol à 3 blocs.
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(0.0F);
			minecraft.player.setXRot(28.0F);
		});
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		BlockState placed = server.computeOnServer(s -> space(s).getBlockState(support.above()));
		SpaceCraft.LOGGER.info("[GravityAboardTest] générateur posé à la main : {}", placed);
		expect(placed.is(ModBlocks.GRAVITY_GENERATOR), "générateur non posé : " + placed);
		expect(placed.getValue(SEBlock.FACING) == Direction.UP, "générateur posé couché : " + placed.getValue(SEBlock.FACING));
		// Batterie pleine contre lui ; le joueur flotte à 2 blocs du sol, puis retombe.
		server.runCommand("execute in spacecraft:space run tp @a 0.5 " + (FLOOR_Y + 3) + " 0.5 0 20");
		server.runOnServer(s -> {
			space(s).setBlockAndUpdate(support.above().east(), ModBlocks.ADVANCED_BATTERY.defaultBlockState());
			fillBattery(space(s), support.above().east());
			if (space(s).getBlockEntity(support.above()) instanceof GravityGeneratorBlockEntity generator) {
				generator.configure(6, 6, 6, 1.0F, true);
			}
		});
		context.waitFor(minecraft -> minecraft.player.onGround() && minecraft.player.getGravity() > 0.079, 100);
		context.waitTicks(10);
		Shots.take(context, "gravite_01_pose");
		statusFitsThePanel(context, server, support.above().west(3));
	}

	/**
	 * Écran d'un générateur retourné dans la station ({@code gravite_05_ecran_retourne}, en français) : il annonce qu'il est sans effet.
	 * Tous les textes d'état tiennent dans le panneau, en anglais et en français.
	 */
	private static void statusFitsThePanel(ClientGameTestContext context, TestServerContext server, BlockPos upturned) {
		statusWidths(context, "en_us");
		setLanguage(context, "fr_fr");
		try {
			statusWidths(context, "fr_fr");
			server.runOnServer(s -> {
				space(s).setBlockAndUpdate(upturned, ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
				space(s).setBlockAndUpdate(upturned.west(), ModBlocks.ADVANCED_BATTERY.defaultBlockState());
				fillBattery(space(s), upturned.west());
			});
			context.waitTicks(10);
			server.runOnServer(s -> player(s).openMenu((GravityGeneratorBlockEntity) space(s).getBlockEntity(upturned)));
			context.waitForScreen(GravityGeneratorScreen.class);
			context.waitTicks(5);
			GravityGeneratorBlockEntity.Status status = context.computeOnClient(minecraft ->
				((GravityGeneratorMenu) minecraft.player.containerMenu).status());
			expect(status == GravityGeneratorBlockEntity.Status.NO_EFFECT_OUTSIDE_SHIP, "état affiché d'un générateur retourné : " + status);
			Shots.take(context, "gravite_05_ecran_retourne");
			context.runOnClient(minecraft -> minecraft.player.closeContainer());
			context.waitTicks(3);
		} finally {
			setLanguage(context, "en_us");
			server.runOnServer(s -> {
				space(s).setBlockAndUpdate(upturned, Blocks.AIR.defaultBlockState());
				space(s).setBlockAndUpdate(upturned.west(), Blocks.AIR.defaultBlockState());
			});
		}
	}

	/** Largeur de chaque texte d'état : 168 pixels au plus à partir de x = 8, dans un panneau de 176. */
	private static void statusWidths(ClientGameTestContext context, String language) {
		String tooWide = context.computeOnClient(minecraft -> {
			StringBuilder report = new StringBuilder();
			for (GravityGeneratorBlockEntity.Status status : GravityGeneratorBlockEntity.Status.values()) {
				String text = I18n.get("gui.spacecraft.gravity.status." + status.name().toLowerCase(Locale.ROOT));
				int width = minecraft.font.width(text);
				if (width > 168 || text.startsWith("gui.")) {
					report.append(" « ").append(text).append(" » ").append(width);
				}
			}
			return report.toString();
		});
		expect(tooWide.isEmpty(), "textes d'état absents ou trop larges (" + language + ") :" + tooWide);
	}

	/** Change la langue du client et attend la fin du rechargement (comme {@code SettingsCopyClientGameTest}). */
	private static void setLanguage(ClientGameTestContext context, String code) {
		if (context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected().equals(code))) {
			return;
		}
		AtomicReference<CompletableFuture<Void>> reload = new AtomicReference<>();
		context.runOnClient(minecraft -> {
			minecraft.getLanguageManager().setSelected(code);
			minecraft.options.languageCode = code;
			reload.set(minecraft.reloadResourcePacks());
		});
		context.waitFor(minecraft -> reload.get().isDone() && minecraft.gui.overlay() == null, 1200);
		context.waitTicks(3);
	}

	/** Pont 9 × 9 avec un mur au sud, générateur face vers le haut et batterie pleine, assemblé et ancré. */
	private static int buildShip(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("execute in spacecraft:space run fill 30 " + FLOOR_Y + " -4 38 " + FLOOR_Y + " 4 spacecraft:light_armor_block");
		server.runCommand("execute in spacecraft:space run fill 30 " + (FLOOR_Y + 1) + " 4 38 " + (FLOOR_Y + 3) + " 4 spacecraft:heavy_armor_block");
		BlockPos generator = new BlockPos(32, FLOOR_Y + 1, 3);
		server.runCommand("execute in spacecraft:space run tp @a 26.5 " + (FLOOR_Y + 1) + " 0.5 -90 0");
		context.waitTicks(10);
		server.runOnServer(s -> {
			space(s).setBlockAndUpdate(generator, ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
			space(s).setBlockAndUpdate(generator.east(), ModBlocks.ADVANCED_BATTERY.defaultBlockState());
			fillBattery(space(s), generator.east());
		});
		context.waitTicks(3);
		server.runCommand("execute in spacecraft:space run spacecraft ship assemble " + SHIP_X + " " + FLOOR_Y + " 0");
		context.waitTicks(10);
		return server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(space(s)).nearest(new Vec3(SHIP_X, FLOOR_Y, 0.0), 32.0).orElseThrow();
			ship.setAnchored(true);
			return ship.getId();
		});
	}

	/**
	 * Vaisseau penché de {@code degrees} autour de Z, joueur placé pieds à 1 bloc au-dessus du pont, sans vitesse : il s'attache,
	 * tombe sur le pont, avance et saute comme en gravité vanilla.
	 */
	private static void aboard(ClientGameTestContext context, TestServerContext server, int shipId, double degrees, String shot) {
		String label = String.format(Locale.ROOT, "vaisseau penché de %.0f°", degrees);
		server.runCommand("execute in spacecraft:space run tp @a 26.5 " + (FLOOR_Y + 1) + " 0.5 -90 0");
		context.waitTicks(10);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(space(s)).byId(shipId);
			ship.setPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotationZ(Math.toRadians(degrees)));
		});
		context.waitTicks(20);
		double deckTop = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(space(s)).byId(shipId);
			expect(ship.gravityFields().activeCount() == 1, "champ de bord inactif, " + label);
			var bounds = ship.getStorage().bounds();
			Vec3 feet = new Vec3((bounds.minX() + bounds.maxX() + 1) / 2.0, bounds.minY() + 2.0, bounds.minZ() + 3.5);
			Vec3 at = AttachFrames.worldPosition(ship.getTransform(), feet, player(s).getEyeHeight());
			player(s).teleportTo(space(s), at.x, at.y, at.z, Set.of(), 0.0F, 0.0F, true);
			return bounds.minY() + 1.0;
		});
		int waited = 0;
		while (waited < 60 && !context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player)
			&& ShipAttachable.of(minecraft.player).onGround)) {
			context.waitTick();
			waited++;
		}
		context.waitTicks(10);
		Shots.take(context, shot);
		String state = context.computeOnClient(minecraft -> {
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			return attachment == null ? "non attaché, en " + minecraft.player.position() : "attaché, pieds " + attachment.feet + ", au sol " + attachment.onGround;
		});
		SpaceCraft.LOGGER.info("[GravityAboardTest] {} : {} après {} ticks", label, state, waited);
		expect(context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player)), label + " : le joueur flotte au-dessus du pont, " + state);
		double standing = localFeet(context).y;
		expect(Math.abs(standing - deckTop) < 1.0e-3, label + " : joueur pas posé sur le pont, " + state);
		double shown = context.computeOnClient(minecraft -> SuitHudElement.gravity(minecraft.player));
		expect(Math.abs(shown - 1.0) < 1.0e-3, label + " : gravité affichée par la combinaison " + shown + " g");
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(2);
		context.getInput().releaseKey(options -> options.keyJump);
		double apex = standing;
		for (int tick = 0; tick < 25; tick++) {
			apex = Math.max(apex, localFeet(context).y);
			context.waitTick();
		}
		SpaceCraft.LOGGER.info("[GravityAboardTest] {} : sommet du saut {}", label, String.format(Locale.ROOT, "%.3f", apex - standing));
		expect(apex - standing > 1.15 && apex - standing < 1.35, label + " : sommet du saut " + (apex - standing));
		Vec3 start = localFeet(context);
		context.getInput().holdKeyFor(options -> options.keyUp, 10);
		double walked = localFeet(context).subtract(start).horizontalDistance();
		expect(walked > 1.0, label + " : marche " + walked + " bloc(s) en 10 ticks");
	}

	private static Vec3 localFeet(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			return attachment == null ? new Vec3(Double.NaN, Double.NaN, Double.NaN) : attachment.feet;
		});
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
