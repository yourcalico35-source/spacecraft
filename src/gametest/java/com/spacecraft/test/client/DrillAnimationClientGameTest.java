package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * Animation de minage des foreuses (retour du joueur du 2026-10-28 : « les blocs cassés avec la foreuse n'ont pas l'animation
 * de minage » ; captures dans build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>foreuse à main, clic droit tenu sur un mur de pierre : la fissure du bloc entamé arrive au client (identifiant négatif
 *       des foreuses dans les fissures du rendu) et se voit ({@code foreuse_main_01_fissure}), puis les éclats de casse
 *       ({@code foreuse_main_02_eclats}) et le passage creusé ({@code foreuse_main_03_trou}) ; relâchée, aucune fissure ne
 *       reste ;</li>
 *   <li>foreuse à main, clic droit tenu sur un mur de minerai de redstone (retour du joueur du 2026-10-28 : « la redstone ne se
 *       mine pas avec la foreuse ») : le clic démarre la foreuse au client (le minerai ne garde pas le clic pour s'allumer) et
 *       le mur est foré ;</li>
 *   <li>foreuse de vaisseau du monde devant une dalle de blocs de fer brut (en l'air, vue de dessus ; texture claire où la fissure
 *       se lit bien) : fissures sur les faces visibles des blocs qu'elle entame ({@code foreuse_vaisseau_01_fissure}) ;
 *       arrêtée, aucune fissure ne reste.</li>
 * </ul>
 */
public class DrillAnimationClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Mur de pierre (x −3..3, y −60..−56, z 0..2) : face sud en z = 3. */
	private static final BlockPos WALL_MIN = new BlockPos(-3, FLOOR_Y, 0);
	private static final BlockPos WALL_MAX = new BlockPos(3, FLOOR_Y + 4, 2);
	/** Point visé sur la face sud du mur, à hauteur des yeux. */
	private static final Vec3 AIM = new Vec3(0.5, FLOOR_Y + 1.5, 3.0);
	/** Foreuse de vaisseau du monde, vers l'est, en l'air (sa zone de 3 × 3 ne touche pas le sol) ; cargo à l'ouest, batterie dessus. */
	private static final BlockPos DRILL = new BlockPos(12, FLOOR_Y + 3, 12);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			handDrill(context, world, server);
			handDrillRedstone(context, world, server);
			shipDrill(context, world, server);
		} finally {
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	/** Foreuse à main dans un mur de pierre : fissure, éclats de casse, passage creusé ; rien ne reste au relâchement. */
	private static void handDrill(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:stone", WALL_MIN.getX(), WALL_MIN.getY(), WALL_MIN.getZ(),
			WALL_MAX.getX(), WALL_MAX.getY(), WALL_MAX.getZ()));
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 5.5 180 0");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:hand_drill");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		lookAt(context, AIM);
		context.waitTicks(3);

		context.getInput().holdKey(options -> options.keyUse);
		awaitCrack(context, 1, 40);
		Shots.take(context, "foreuse_main_01_fissure");
		log(server, "fissures au client à la 1re capture : " + context.computeOnClient(m -> ClientCracks.describe(ClientCracks.negative(m))));
		context.waitTicks(3);
		Shots.take(context, "foreuse_main_02_eclats");
		context.waitTicks(40);
		context.getInput().releaseKey(options -> options.keyUse);
		context.waitTicks(6);
		List<BlockDestructionProgress> left = context.computeOnClient(ClientCracks::negative);
		if (!left.isEmpty()) {
			throw new AssertionError("Fissure restée après le relâchement : " + ClientCracks.describe(left));
		}
		int drilled = server.computeOnServer(s -> {
			ServerLevel level = s.overworld();
			int gone = 0;
			for (BlockPos pos : BlockPos.betweenClosed(WALL_MIN, WALL_MAX)) {
				if (!level.getBlockState(pos).is(Blocks.STONE)) {
					gone++;
				}
			}
			return gone;
		});
		log(server, "foreuse à main : " + drilled + " blocs forés");
		if (drilled < 4) {
			throw new AssertionError("La foreuse à main n'a presque rien foré : " + drilled + " blocs");
		}
		Shots.take(context, "foreuse_main_03_trou");
	}

	/**
	 * Foreuse à main dans un mur de minerai de redstone éteint, par le vrai clic droit tenu : le client utilise la foreuse (le
	 * minerai ne prend pas le clic pour s'allumer, {@code HandDrill#onUseBlock}) et le mur est foré.
	 */
	private static void handDrillRedstone(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:redstone_ore", WALL_MIN.getX(), WALL_MIN.getY(), WALL_MIN.getZ(),
			WALL_MAX.getX(), WALL_MAX.getY(), WALL_MAX.getZ()));
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 5.5 180 0");
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		lookAt(context, AIM);
		context.waitTicks(3);
		context.getInput().holdKey(options -> options.keyUse);
		context.waitTicks(5);
		boolean using = context.computeOnClient(minecraft -> minecraft.player.isUsingItem());
		context.waitTicks(30);
		context.getInput().releaseKey(options -> options.keyUse);
		context.waitTicks(4);
		BlockPos aimed = BlockPos.containing(AIM.add(0.0, 0.0, -0.5));
		boolean aimedGone = server.computeOnServer(s -> s.overworld().getBlockState(aimed).isAir());
		int drilled = server.computeOnServer(s -> {
			ServerLevel level = s.overworld();
			int gone = 0;
			for (BlockPos pos : BlockPos.betweenClosed(WALL_MIN, WALL_MAX)) {
				if (!level.getBlockState(pos).is(Blocks.REDSTONE_ORE)) {
					gone++;
				}
			}
			return gone;
		});
		log(server, "foreuse à main dans la redstone : foreuse utilisée au client " + using + ", bloc visé foré " + aimedGone + ", " + drilled
			+ " blocs forés");
		if (!using) {
			throw new AssertionError("Clic droit sur le minerai de redstone : la foreuse à main ne démarre pas au client");
		}
		// Trois blocs au moins (5 ticks chacun) : la foreuse perce le mur de 3 blocs d'épaisseur droit devant elle, puis ne vise plus rien.
		if (!aimedGone || drilled < 3) {
			throw new AssertionError("La foreuse à main n'a presque rien foré dans la redstone : " + drilled + " blocs, bloc visé foré " + aimedGone);
		}
	}

	/**
	 * Foreuse de vaisseau du monde devant une dalle de blocs de fer brut (3 × 2, une couche, dureté 5 : un peu plus de 4 ticks
	 * par bloc) : capture dès
	 * qu'une fissure d'étape 7 au moins est au client, vue de dessus ; puis arrêtée, plus de fissure.
	 */
	private static void shipDrill(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		// Spectateur : la caméra reste en l'air au-dessus de la dalle.
		server.runCommand("gamemode spectator @a");
		server.runCommand("setblock " + pos(DRILL.west()) + " spacecraft:small_cargo_container");
		server.runCommand("setblock " + pos(DRILL.west().above()) + " spacecraft:battery");
		server.runCommand("setblock " + pos(DRILL) + " spacecraft:ship_drill[facing=east]");
		server.runCommand("fill " + pos(DRILL.offset(1, 0, -1)) + " " + pos(DRILL.offset(2, 0, 1)) + " minecraft:raw_iron_block");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		Vec3 eye = Vec3.atCenterOf(DRILL).add(1.2, 2.2, -1.6);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z));
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		lookAt(context, Vec3.atCenterOf(DRILL).add(1.0, 0.5, 0.0));
		context.waitTicks(3);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			BatteryBlockEntity battery = TestBatteries.at(level, DRILL.west().above());
			battery.setStored(battery.capacity());
			if (level.getBlockEntity(DRILL) instanceof ShipToolBlockEntity drill) {
				drill.setContinuous(true);
			} else {
				throw new AssertionError("Foreuse de vaisseau absente en " + DRILL);
			}
		});
		try {
			awaitCrack(context, 7, 60);
		} catch (AssertionError e) {
			throw new AssertionError(e.getMessage() + " ; foreuse : " + server.computeOnServer(s -> {
				ServerLevel level = s.overworld();
				String state = level.getBlockEntity(DRILL) instanceof ShipToolBlockEntity drill ? drill.status() + ", fissure " + drill.drillCrack().pos()
					+ " étape " + drill.drillCrack().stage() : "absente";
				return state + ", devant : " + level.getBlockState(DRILL.east());
			}), e);
		}
		Shots.take(context, "foreuse_vaisseau_01_fissure");
		log(server, "foreuse de vaisseau : fissures au client à la capture : "
			+ context.computeOnClient(m -> ClientCracks.describe(ClientCracks.negative(m))) + ", état "
			+ server.computeOnServer(s -> s.overworld().getBlockEntity(DRILL) instanceof ShipToolBlockEntity drill ? drill.status().name() : "?"));
		server.runOnServer(s -> {
			if (s.overworld().getBlockEntity(DRILL) instanceof ShipToolBlockEntity drill) {
				drill.setContinuous(false);
			}
		});
		context.waitTicks(4);
		List<BlockDestructionProgress> left = context.computeOnClient(ClientCracks::negative);
		if (!left.isEmpty()) {
			throw new AssertionError("Fissure restée après l'arrêt de la foreuse de vaisseau : " + ClientCracks.describe(left));
		}
	}

	/** Attend qu'une fissure de foreuse (identifiant négatif) d'étape {@code minStage} au moins soit connue du rendu du client. */
	private static void awaitCrack(ClientGameTestContext context, int minStage, int maxTicks) {
		for (int tick = 0; tick < maxTicks; tick++) {
			if (context.computeOnClient(m -> ClientCracks.negative(m).stream().anyMatch(c -> c.getProgress() >= minStage))) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("Aucune fissure de foreuse (étape ≥ " + minStage + ") reçue par le client en " + maxTicks + " ticks");
	}

	private static void lookAt(ClientGameTestContext context, Vec3 target) {
		context.runOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			Vec3 direction = target.subtract(player.getEyePosition());
			player.setYRot(AttachFrames.yawOf(direction));
			player.setXRot(AttachFrames.pitchOf(direction));
		});
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static void log(TestServerContext server, String message) {
		server.runOnServer(s -> SpaceCraft.LOGGER.info("[DrillAnimationClientTest] {}", message));
	}
}
