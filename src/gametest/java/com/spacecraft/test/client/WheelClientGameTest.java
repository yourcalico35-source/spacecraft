package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.client.ship.ClientWheels;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.control.PilotInput;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import com.spacecraft.client.logic.BlockConfigScreen;
import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.ship.wheel.WheelParams;
import com.spacecraft.ship.wheel.WheelSize;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.lwjgl.glfw.GLFW;

/**
 * Roues, lot R1 (captures dans build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>{@code wheels_01_trois_tailles} : les suspensions 1×1, 2×2 et 3×3 posées dans le monde, vues de face (la roue vers la
 *       caméra), puis en trois quarts ({@code 01b}) et de profil ({@code 01c}) : carter, jambe télescopique, pneu, flanc, moyeu ;</li>
 *   <li>{@code wheels_05_ecran} : écran générique de configuration d'une roue (page des réglages de suspension), puis la page des
 *       vitesses et braquages ({@code 05b}) et celle de l'état en lecture seule ({@code 05c}).</li>
 * </ul>
 * Lot R3 (WHEELS_DESIGN, roues des vaisseaux et du monde vivantes) :
 * <ul>
 *   <li>{@code wheels_08_monde} : trois roues 2×2 du monde au-dessus d'un sol libre, d'une dalle et d'un bloc : compression par le
 *       terrain (rayons lancés à la pose du bloc) ;</li>
 *   <li>{@code wheels_02_braquage} : rover assemblé, arrêté, touche « droite » tenue : roues avant braquées à droite, arrière à gauche ;</li>
 *   <li>{@code wheels_03_rotation} et {@code 03b} : rover lancé vers le nord, vu de profil à deux instants (roulement), sens de rotation
 *       vérifié (le haut de la roue avance) ;</li>
 *   <li>{@code wheels_04_marche} : rover qui franchit une rangée de dalles depuis l'arrêt (roues avant comprimées) ;</li>
 *   <li>{@code wheels_06_terminal} : terminal de grille du rover (roues et leur état) ;</li>
 *   <li>{@code wheels_07_hud_frein} : joueur aux commandes, frein à main serré par P : HUD du pilote (frein à main, roues au sol,
 *       puissance) ;</li>
 *   <li>{@code wheels_09_hud_2_hors_service} et {@code _4_} : deux puis quatre roues abîmées par des chocs : ligne rouge du HUD, encore
 *       là quand il ne reste plus une roue physique.</li>
 * </ul>
 * Le rover est piloté côté serveur (entrées non numérotées, sans joueur assis) : son rendu est celui d'un vaisseau qui n'est pas prédit
 * (braquage lu dans les poses, compression par rayons sur le monde client).
 */
public class WheelClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Hauteurs des carters : les trois roues pendent à peu près à la même hauteur du sol (axe + rayon sous le centre du carter). */
	private static final BlockPos SMALL = new BlockPos(-5, FLOOR_Y + 1, 0);
	private static final BlockPos MEDIUM = new BlockPos(0, FLOOR_Y + 2, 0);
	private static final BlockPos LARGE = new BlockPos(5, FLOOR_Y + 3, 0);
	private static final BlockPos SCREEN_WHEEL = new BlockPos(14, FLOOR_Y + 2, 0);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			for (WheelSize size : WheelSize.values()) {
				BlockPos pos = carter(size);
				// Le carter est collé au flanc d'un bloc d'armure (au nord) : la face de montage regarde le sud, vers la caméra.
				server.runCommand("setblock " + pos(pos.north()) + " spacecraft:light_armor_block");
				server.runCommand("setblock " + pos(pos) + " spacecraft:wheel_suspension_" + size.suffix() + "[facing=south]");
			}
			server.runCommand("setblock " + pos(SCREEN_WHEEL.north()) + " spacecraft:light_armor_block");
			server.runCommand("setblock " + pos(SCREEN_WHEEL) + " spacecraft:wheel_suspension_2x2[facing=south]");
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();

			threeSizes(context, server);
			screens(context, server);
			worldWheels(context, server);
			int ship = rover(context, server);
			steering(context, server, ship);
			rolling(context, server, ship);
			step(context, server, ship);
			terminal(context, server, ship);
			handbrakeHud(context, server, ship);
		}
	}

	// --- Lot R3 --------------------------------------------------------------------------------------------------

	/** Roues du monde : 2×2 au-dessus du sol libre, d'une dalle (0,1 de compression) et d'un bloc (0,4). */
	private static void worldWheels(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		String[] grounds = {null, "minecraft:smooth_stone_slab", "minecraft:stone"};
		for (int k = 0; k < 3; k++) {
			int x = 20 + 4 * k;
			BlockPos carter = new BlockPos(x, FLOOR_Y + 2, 0);
			server.runCommand("setblock " + pos(carter.north()) + " spacecraft:light_armor_block");
			server.runCommand("setblock " + pos(carter) + " spacecraft:wheel_suspension_2x2[facing=south]");
			if (grounds[k] != null) {
				server.runCommand(String.format(Locale.ROOT, "fill %d %d 1 %d %d 2 %s", x - 1, FLOOR_Y, x + 1, FLOOR_Y, grounds[k]));
			}
		}
		server.runCommand("gamemode spectator @a");
		context.waitTicks(10);
		view(context, server, "tp @a 24.5 " + (FLOOR_Y + 1) + " 9.5 180 5", "wheels_08_monde");
		view(context, server, "tp @a 32.0 " + (FLOOR_Y + 1) + " 1.6 90 4", "wheels_08b_monde_profil");
	}

	/** Rover (WHEELS_DESIGN V1, réglages d'usine) construit en x 40..42, z 0..4, assemblé, posé ; identifiant du vaisseau. */
	private static int rover(ClientGameTestContext context, TestServerContext server) {
		WheelPredictionScenario.buildRover(server, 40, FLOOR_Y + 1, 0);
		context.waitTicks(5);
		server.runCommand("spacecraft ship assemble 41 " + (FLOOR_Y + 1) + " 2");
		context.waitTicks(40);
		int id = server.computeOnServer(minecraftServer -> {
			for (ShipEntity ship : ShipManager.get(minecraftServer.overworld()).ships()) {
				if (ship.getTransform().position().x() > 35.0) {
					return ship.getId();
				}
			}
			return -1;
		});
		if (id < 0) {
			throw new AssertionError("rover non assemblé");
		}
		context.waitFor(minecraft -> ClientWheels.hasWheels(id), 100);
		return id;
	}

	private static ShipEntity serverShip(MinecraftServer server, int id) {
		if (!(server.overworld().getEntity(id) instanceof ShipEntity ship)) {
			throw new AssertionError("rover introuvable côté serveur");
		}
		return ship;
	}

	/** Entrée tenue pendant {@code ticks} ticks (non numérotée, reposée à chaque tick comme les GameTests de roues). */
	private static void hold(ClientGameTestContext context, TestServerContext server, int id, PilotInput input, int ticks) {
		for (int tick = 0; tick < ticks; tick++) {
			server.runOnServer(minecraftServer -> serverShip(minecraftServer, id).applyPilotInput(input, false));
			context.waitTick();
		}
	}

	private static PilotInput input(float right, float up, float forward) {
		return new PilotInput(right, up, forward, 0.0F, 0.0F, 0.0F);
	}

	/** Braquage : rover arrêté, « droite » tenue ; roues avant à droite, arrière à gauche (côté client, angles du rendu). */
	private static void steering(ClientGameTestContext context, TestServerContext server, int id) {
		// Vue de dessus au repos (avant vers le haut de l'image) : chevrons des bandes de roulement orientés vers l'avant des deux côtés.
		Vector3d at = server.computeOnServer(minecraftServer -> new Vector3d(serverShip(minecraftServer, id).getTransform().position()));
		String above = String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 180 90", at.x, at.y + 5.5, at.z);
		server.runCommand(above);
		context.waitTicks(10);
		Shots.take(context, "wheels_02a_dessus_repos");
		// Essieu avant de près, vu de dessus : sens des chevrons des deux roues (avant vers le haut de l'image).
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 180 90", at.x, at.y + 1.6, at.z - 1.9));
		context.waitTicks(5);
		Shots.take(context, "wheels_02c_chevrons");
		server.runCommand(above);
		context.waitTicks(3);
		hold(context, server, id, input(1.0F, 0.0F, 0.0F), 20);
		Shots.take(context, "wheels_02_braquage");
		server.runCommand("tp @a 37.0 " + (FLOOR_Y + 2.6) + " -3.2 -48 24");
		hold(context, server, id, input(1.0F, 0.0F, 0.0F), 10);
		// Épure de braquage (WHEELS_DESIGN « Adhérence en virage ») : roues intérieures (à droite) à ±30°, extérieures moins braquées.
		double[] angles = context.computeOnClient(minecraft -> {
			ClientWheels.Wheels wheels = ClientWheels.of(id);
			double frontInner = Double.NEGATIVE_INFINITY;
			double frontOuter = Double.POSITIVE_INFINITY;
			double rearInner = Double.POSITIVE_INFINITY;
			double rearOuter = Double.NEGATIVE_INFINITY;
			for (int i = 0; i < wheels.specs.size(); i++) {
				double angle = wheels.steer(i, 1.0F);
				if (wheels.specs.get(i).z() < 2.0) {
					frontInner = Math.max(frontInner, angle);
					frontOuter = Math.min(frontOuter, angle);
				} else {
					rearInner = Math.min(rearInner, angle);
					rearOuter = Math.max(rearOuter, angle);
				}
			}
			return new double[] {Math.toDegrees(frontInner), Math.toDegrees(rearInner), Math.toDegrees(frontOuter), Math.toDegrees(rearOuter)};
		});
		// Touche relâchée côté serveur après la capture : Shots.take peut avancer de quelques ticks (l'entrée reste en vigueur 10 ticks).
		server.runOnServer(minecraftServer -> serverShip(minecraftServer, id).applyPilotInput(input(1.0F, 0.0F, 0.0F), false));
		Shots.take(context, "wheels_02b_braquage_avant");
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[WheelClientTest] braquage à l'arrêt : roues avant %.1f° (intérieure) et %.1f° (extérieure), "
			+ "arrière %.1f° et %.1f° (physique : positif vers la droite)", angles[0], angles[2], angles[1], angles[3]));
		if (angles[0] < 25.0 || angles[1] > -25.0 || angles[2] <= 0.0 || angles[2] >= angles[0] || angles[3] >= 0.0 || angles[3] <= angles[1]) {
			throw new AssertionError("braquage attendu : avant à droite (intérieure +30°, extérieure moins), arrière à gauche (−30°, extérieure moins) : "
				+ angles[0] + " / " + angles[2] + " ; " + angles[1] + " / " + angles[3]);
		}
		hold(context, server, id, PilotInput.ZERO, 20);
	}

	/** Roulement : rover lancé vers le nord, vu de profil ; le haut des roues avance (vérifié sur les angles du rendu). */
	private static void rolling(ClientGameTestContext context, TestServerContext server, int id) {
		hold(context, server, id, input(0.0F, 0.0F, 1.0F), 25);
		double[] before = rolls(context, id);
		hold(context, server, id, input(0.0F, 0.0F, 1.0F), 1);
		double[] after = rolls(context, id);
		Vector3d at = server.computeOnServer(minecraftServer -> new Vector3d(serverShip(minecraftServer, id).getTransform().position()));
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 90 10", at.x + 7.0, at.y + 0.8, at.z - 3.0));
		hold(context, server, id, input(0.0F, 0.0F, 1.0F), 3);
		Shots.take(context, "wheels_03_rotation");
		hold(context, server, id, input(0.0F, 0.0F, 1.0F), 2);
		Shots.take(context, "wheels_03b_rotation");
		// Sens : roue montée à l'est (axe du modèle vers l'est), marche vers le nord : rotation négative autour de son axe (le haut de la
		// roue part vers le nord) ; à l'ouest, positive. Le modèle d'une roue tourne autour de l'axe de montage, vers l'extérieur.
		double east = after[0] - before[0];
		double west = after[1] - before[1];
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[WheelClientTest] roulement vers le nord : roues est %.3f rad/tick, ouest %.3f rad/tick "
			+ "(attendu : est < 0, ouest > 0, |ω| = v/r)", east, west));
		if (!(east < -0.05 && west > 0.05)) {
			throw new AssertionError("sens de roulement inattendu : est " + east + ", ouest " + west);
		}
		hold(context, server, id, input(0.0F, 1.0F, 0.0F), 40);
		hold(context, server, id, PilotInput.ZERO, 20);
	}

	/** Somme des angles de roulement des roues montées à l'est puis à l'ouest (non bornés : recentrage à 2π écarté par la différence). */
	private static double[] rolls(ClientGameTestContext context, int id) {
		return context.computeOnClient(minecraft -> {
			ClientWheels.Wheels wheels = ClientWheels.of(id);
			double east = 0.0;
			double west = 0.0;
			for (int i = 0; i < wheels.specs.size(); i++) {
				double roll = wheels.roll(i, 1.0F);
				if (wheels.specs.get(i).axisX() > 0.0) {
					east += roll;
				} else {
					west += roll;
				}
			}
			return new double[] {east / 2.0, west / 2.0};
		});
	}

	/** Marche : rangée de dalles 4 blocs devant le rover arrêté, franchie depuis l'arrêt (roues avant comprimées sur la marche). */
	private static void step(ClientGameTestContext context, TestServerContext server, int id) {
		Vector3d at = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = serverShip(minecraftServer, id);
			Vector3d forward = ship.getTransform().rotation().transform(new Vector3d(0.0, 0.0, -1.0), new Vector3d());
			Vector3d center = new Vector3d(ship.getTransform().position());
			for (double d = 6.5; d <= 7.5; d += 0.25) {
				for (double k = -3.0; k <= 3.0; k += 0.25) {
					minecraftServer.overworld().setBlockAndUpdate(BlockPos.containing(center.x + forward.x * d - forward.z * k, FLOOR_Y,
						center.z + forward.z * d + forward.x * k), net.minecraft.world.level.block.Blocks.SMOOTH_STONE_SLAB.defaultBlockState());
				}
			}
			return center.add(forward.mul(7.0));
		});
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 112 14", at.x + 6.0, at.y + 1.4, at.z + 2.5));
		context.waitTicks(5);
		hold(context, server, id, input(0.0F, 0.0F, 1.0F), 32);
		server.runOnServer(minecraftServer -> serverShip(minecraftServer, id).applyPilotInput(input(0.0F, 1.0F, 0.0F), false));
		Shots.take(context, "wheels_04_marche");
		double compression = context.computeOnClient(minecraft -> {
			ClientWheels.Wheels wheels = ClientWheels.of(id);
			double max = 0.0;
			for (int i = 0; i < wheels.specs.size(); i++) {
				max = Math.max(max, wheels.compression(i, 1.0F));
			}
			return max;
		});
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[WheelClientTest] marche d'une dalle : compression maximale affichée %.3f bloc", compression));
		hold(context, server, id, input(0.0F, 0.0F, 1.0F), 20);
		hold(context, server, id, input(0.0F, 1.0F, 0.0F), 40);
		hold(context, server, id, PilotInput.ZERO, 10);
	}

	/** Terminal de grille du rover (même chemin que la touche K visant sa batterie) : roues listées avec leur état. */
	private static void terminal(ClientGameTestContext context, TestServerContext server, int id) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		server.runCommand("gamemode creative @a");
		Vector3d at = server.computeOnServer(minecraftServer -> new Vector3d(serverShip(minecraftServer, id).getTransform().position()));
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 180 30", at.x, at.y + 1.0, at.z + 4.5));
		context.waitTicks(5);
		boolean opened = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = serverShip(minecraftServer, id);
			ServerPlayer player = player(minecraftServer);
			RateLimits.forget(player);
			BlockPos battery = null;
			for (SEBlockEntity blockEntity : ship.blockEntityHost().blockEntities()) {
				if (blockEntity instanceof BatteryBlockEntity) {
					battery = blockEntity.gridPos();
				}
			}
			return battery != null && TerminalService.open(player, new ToolTarget.Ship(id, 0.0, battery, Direction.UP, new Vec3(0.5, 1.0, 0.5)));
		});
		if (!opened) {
			throw new AssertionError("terminal du rover non ouvert");
		}
		context.waitForScreen(TerminalScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).size() >= 6, 100);
		context.waitTicks(10);
		Shots.take(context, "wheels_06_terminal");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}

	/** Joueur aux commandes, roues avant puis arrière abîmées sous leur seuil : le HUD dit combien sont hors service. */
	private static void brokenWheelsHud(ClientGameTestContext context, TestServerContext server, int id) {
		for (int broken : new int[] {2, 4}) {
			server.runOnServer(minecraftServer -> {
				ShipEntity ship = serverShip(minecraftServer, id);
				List<BlockPos> wheels = new ArrayList<>();
				ship.getStorage().forEachBlock((x, y, z, state) -> {
					if (state.getBlock() instanceof WheelSuspensionBlock && BuildStage.isOperational(state)) {
						wheels.add(new BlockPos(x, y, z));
					}
				});
				// Les roues avant d'abord : celles qui prennent les marches.
				wheels.sort(Comparator.comparingInt(BlockPos::getZ));
				for (BlockPos wheel : wheels.subList(0, 2)) {
					ConstructionService.damage(ship.gridContext(), wheel, 120.0F, minecraftServer.overworld().getRandom());
				}
			});
			context.waitTicks(25);
			int shown = context.computeOnClient(minecraft -> ClientWheels.of(id) == null ? -1 : ClientWheels.of(id).outOfService);
			Shots.take(context, "wheels_09_hud_" + broken + "_hors_service");
			if (shown != broken) {
				throw new AssertionError("roues hors service au HUD : " + shown + " au lieu de " + broken);
			}
		}
	}

	/** Joueur aux commandes du rover, frein à main serré par P (touche dédiée non liée) : HUD du pilote. */
	private static void handbrakeHud(ClientGameTestContext context, TestServerContext server, int id) {
		String seated = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = serverShip(minecraftServer, id);
			ServerPlayer player = player(minecraftServer);
			return ship.trySeat(player, ship.seats().firstCockpit()) + " passager=" + (player.getVehicle() == ship);
		});
		context.waitTicks(20);
		if (!context.computeOnClient(minecraft -> PilotView.isControlling())) {
			throw new AssertionError("le joueur devrait être aux commandes du rover : " + seated);
		}
		context.getInput().pressKey(ModKeyMappings.SHIP_LOCK);
		context.waitTicks(25);
		boolean handbrake = server.computeOnServer(minecraftServer -> serverShip(minecraftServer, id).control().handbrake());
		// Messages de discussion des changements de mode de jeu effacés : HUD et barre d'action lisibles.
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		Shots.take(context, "wheels_07_hud_frein");
		SpaceCraft.LOGGER.info("[WheelClientTest] frein à main par P : serré côté serveur {}, garé {}", handbrake,
			server.computeOnServer(minecraftServer -> serverShip(minecraftServer, id).isParked()));
		if (!handbrake) {
			throw new AssertionError("P doit serrer le frein à main d'un vaisseau à roues");
		}
		context.getInput().pressKey(ModKeyMappings.SHIP_LOCK);
		context.waitTicks(5);
		brokenWheelsHud(context, server, id);
		server.runOnServer(minecraftServer -> player(minecraftServer).stopRiding());
		context.waitTicks(5);
	}

	private static BlockPos carter(WheelSize size) {
		return switch (size) {
			case SMALL -> SMALL;
			case MEDIUM -> MEDIUM;
			case LARGE -> LARGE;
		};
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Les trois tailles : de face, en trois quarts, de profil, puis le détail de la 2×2 (carter, jambe, pneu, moyeu). */
	private static void threeSizes(ClientGameTestContext context, TestServerContext server) {
		// Spectateur : la caméra reste où on la pose (vues en hauteur comprises).
		server.runCommand("gamemode spectator @a");
		view(context, server, "tp @a 0.5 " + (FLOOR_Y + 1) + " 11.5 180 0", "wheels_01_trois_tailles");
		view(context, server, "tp @a 9.5 " + (FLOOR_Y + 1) + " 8.5 145 3", "wheels_01b_trois_quarts");
		view(context, server, "tp @a 9.0 " + (FLOOR_Y + 1) + " 2.5 90 0", "wheels_01c_profil");
		view(context, server, "tp @a 2.6 " + (FLOOR_Y + 1) + " 4.6 153 6", "wheels_01d_detail_2x2");
		view(context, server, "tp @a -2.4 " + (FLOOR_Y + 1) + " 3.6 205 4", "wheels_01e_detail_arriere");
		// Jambe de suspension de la 2×2 vue d'en haut et de près : corps d'amortisseur entre le carter et le flanc, tige, moyeu.
		view(context, server, "tp @a 1.7 " + (FLOOR_Y + 3) + " 3.0 153 38", "wheels_01f_jambe");
	}

	private static void view(ClientGameTestContext context, TestServerContext server, String teleport, String shot) {
		server.runCommand(teleport);
		context.waitTicks(15);
		Shots.take(context, shot);
	}

	/** Écran générique d'une roue 2×2 : première page, page des vitesses et braquages, page de l'état en lecture seule. */
	private static void screens(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		server.runCommand("gamemode survival @a");
		server.runCommand("tp @a 14.5 " + (FLOOR_Y + 1) + " 6.5 180 0");
		context.waitTicks(5);
		boolean opened = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			if (!(level.getBlockEntity(SCREEN_WHEEL) instanceof WheelSuspensionBlockEntity wheel)) {
				return false;
			}
			wheel.setCustomName("Roue avant gauche");
			wheel.setParams(WheelParams.defaults(WheelSize.MEDIUM).withStrengthPct(65, WheelSize.MEDIUM).withMaxSpeed(22.0, WheelSize.MEDIUM));
			return BlockConfigService.open(player(minecraftServer), wheel.gridContext(), wheel.gridPos());
		});
		if (!opened) {
			throw new AssertionError("Écran de configuration de la roue non ouvert");
		}
		context.waitForScreen(BlockConfigScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> {
			CompoundTag state = ClientBlockScreens.state(containerId);
			return state != null && BlockConfigService.schema(state).fields().size() == 17;
		}, 100);
		context.waitTicks(3);
		Shots.take(context, "wheels_05_ecran");
		for (int page = 1; page < 3; page++) {
			nextPage(context);
		}
		Shots.take(context, "wheels_05b_ecran_page3");
		for (int page = 3; page < 6; page++) {
			nextPage(context);
		}
		Shots.take(context, "wheels_05c_ecran_etat");
		SpaceCraft.LOGGER.info("[WheelClientTest] écran de configuration d'une roue : 17 champs sur 6 pages");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}

	/** Clic sur le bouton « page suivante » de l'écran générique (13 × 11 px à droite de l'étiquette des réglages). */
	private static void nextPage(ClientGameTestContext context) {
		double[] window = context.computeOnClient(minecraft -> {
			double panelX = (minecraft.getWindow().getGuiScaledWidth() - 236) / 2.0;
			double panelY = (minecraft.getWindow().getGuiScaledHeight() - 232) / 2.0;
			return new double[] {(panelX + 221.0) * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
				(panelY + 160.0) * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()};
		});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
	}
}
