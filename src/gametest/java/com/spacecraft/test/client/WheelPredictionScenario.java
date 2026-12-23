package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.network.ClientLatencySimulator;
import com.spacecraft.client.ship.ClientShipPrediction;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientWheels;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.Locale;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Prédiction d'un véhicule à roues de bout en bout (WHEELS_DESIGN, lot R3, critère A12), commun au test solo et au test sur serveur
 * dédié : rover 3 × 5 à quatre roues 1×1 réglées par défaut (garde au sol 0,58 : le châssis passe une dalle), joueur assis aux commandes, latence
 * simulée de {@value #LATENCY} ticks dans chaque sens.
 * <ol>
 *   <li>réponse à l'appui : la pose affichée change au tick qui suit l'appui de W ;</li>
 *   <li>conduite de 300 ticks : ligne droite, virage, freinage (Espace), marche d'une dalle franchie, roue libre : aucun recalage, au
 *       plus 5 corrections, aucun saut visible de plus de 0,05 bloc ;</li>
 *   <li>frein à main (touche P, la touche dédiée n'étant pas liée) : prédit au tick de l'appui, le véhicule se gare puis repart.</li>
 * </ol>
 * Coût client des roues mesuré ({@code ClientWheels}, mise à jour de la prédiction). Captures {@code wheels_pred_*}.
 */
final class WheelPredictionScenario {
	static final int LATENCY = 4;
	/** Châssis : x 0..2, z 0..4, y −59 (le sol plat est sous y = −60) ; poste au nord. */
	private static final int CHASSIS_Y = -59;

	private WheelPredictionScenario() {
	}

	/** Rover construit, réglé, assemblé, joueur assis aux commandes (vérifié côté client), véhicule posé sur ses roues. */
	static void setUp(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamemode creative @a");
		server.runCommand("tp @a 1 -57 8 180 10");
		buildRover(server, 0, CHASSIS_Y, 0);
		context.waitTicks(5);
		server.runCommand("spacecraft ship assemble 1 " + CHASSIS_Y + " 2");
		context.waitTicks(5);
		String seated = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ShipManager.get(minecraftServer.overworld()).ships().iterator().next();
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			InteractionResult result = ship.trySeat(player, ship.seats().firstCockpit());
			return result + " passager=" + (player.getVehicle() == ship);
		});
		SpaceCraft.LOGGER.info("[WheelPredictionTest] installation au poste : {}", seated);
		context.waitTicks(20);
		waitForChunks.run();
		if (!context.computeOnClient(minecraft -> PilotView.isControlling())) {
			throw new AssertionError("Le joueur devrait être aux commandes : " + seated);
		}
		context.waitFor(minecraft -> PilotView.pilotedShip() != null && ClientWheels.hasWheels(PilotView.pilotedShip().getId()), 100);
	}

	/**
	 * Rover dans le monde, coin {@code (x, y, z)} : châssis 3 × 5 d'armure légère, roues 1×1 aux coins montées vers l'extérieur
	 * (réglages d'usine), poste au nord, batterie pleine, armures au-dessus des roues.
	 */
	static void buildRover(TestServerContext server, int x, int y, int z) {
		server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d spacecraft:light_armor_block", x, y, z, x + 2, y, z + 4));
		for (int dz : new int[] {0, 4}) {
			server.runCommand(String.format(Locale.ROOT, "setblock %d %d %d spacecraft:wheel_suspension_1x1[facing=west]", x, y, z + dz));
			server.runCommand(String.format(Locale.ROOT, "setblock %d %d %d spacecraft:wheel_suspension_1x1[facing=east]", x + 2, y, z + dz));
		}
		server.runCommand(String.format(Locale.ROOT, "setblock %d %d %d spacecraft:cockpit[orientation=north_up]", x + 1, y + 1, z + 1));
		server.runCommand(String.format(Locale.ROOT, "setblock %d %d %d spacecraft:battery", x + 1, y + 1, z + 3));
		for (int[] armor : new int[][] {{0, 1}, {2, 1}, {0, 3}, {2, 3}}) {
			server.runCommand(String.format(Locale.ROOT, "setblock %d %d %d spacecraft:light_armor_block", x + armor[0], y + 1, z + armor[1]));
		}
		server.runOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			BatteryBlockEntity battery = TestBatteries.at(level, new BlockPos(x + 1, y + 1, z + 3));
			battery.setStored(battery.capacity());
		});
	}

	static void setLatency(ClientGameTestContext context, int ticks) {
		context.runOnClient(minecraft -> ClientLatencySimulator.setDelayTicks(ticks));
	}

	static void restore(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			ClientLatencySimulator.setDelayTicks(0);
			ClientShipPrediction.setEnabled(true);
		});
	}

	private static @Nullable ShipEntity clientShip(Minecraft minecraft) {
		return minecraft.level == null ? null : PilotView.pilotedShip();
	}

	/** Position affichée (pose du tick) du véhicule piloté, côté client. */
	private static Vector3d displayed(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = clientShip(minecraft);
			if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state)) {
				throw new AssertionError("véhicule piloté introuvable côté client");
			}
			return new Vector3d(state.currentTransform().position());
		});
	}

	private static long clientTick(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> minecraft.level == null ? 0L : minecraft.level.getGameTime());
	}

	private static boolean predicting(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = clientShip(minecraft);
			return ship != null && ship.getClientExtension() instanceof ClientShipState state
				&& state.poseSource() == ClientShipState.OverrideSource.PREDICTION && ClientShipPrediction.isPredicting(ship.getId())
				&& ClientShipPrediction.stats().blend() >= 1.0;
		});
	}

	/** Attend que le véhicule affiché soit immobile (moins de 5e-5 bloc par tick pendant 5 ticks). */
	static void waitForRest(ClientGameTestContext context, int maxTicks) {
		Vector3d last = displayed(context);
		int still = 0;
		for (int tick = 0; tick < maxTicks && still < 5; tick++) {
			context.waitTick();
			Vector3d now = displayed(context);
			still = now.distance(last) < 5.0e-5 ? still + 1 : 0;
			last = now;
		}
		if (still < 5) {
			throw new AssertionError("le véhicule ne s'immobilise pas");
		}
	}

	/** 1. Ticks client entre l'appui de W et le premier changement de la pose affichée (plus de 5e-3 bloc), latence N + N. */
	static void response(ClientGameTestContext context, String prefix) {
		setLatency(context, LATENCY);
		context.waitTicks(40);
		waitForRest(context, 200);
		if (!predicting(context)) {
			throw new AssertionError("prédiction inactive sur le véhicule à roues : " + context.computeOnClient(m -> ClientShipPrediction.stats()));
		}
		Shots.take(context, prefix + "01_poste");
		Vector3d rest = displayed(context);
		context.getInput().holdKey(options -> options.keyUp);
		int ticks = -1;
		try {
			for (int tick = 1; tick <= 30; tick++) {
				context.waitTick();
				if (displayed(context).distance(rest) > 5.0e-3) {
					ticks = tick;
					break;
				}
			}
		} finally {
			context.getInput().releaseKey(options -> options.keyUp);
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[WheelPredictionTest] %s latence %d+%d ticks : la pose affichée change %d tick(s) après "
			+ "l'appui de W", prefix, LATENCY, LATENCY, ticks));
		if (ticks != 1) {
			throw new AssertionError("avec prédiction, la pose du véhicule doit changer au tick suivant l'appui : " + ticks);
		}
		context.waitTicks(10);
		waitForRest(context, 200);
	}

	/** Tient {@code keys} pendant {@code ticks} ticks en suivant la pose affichée. */
	@SafeVarargs
	private static void drive(ClientGameTestContext context, PoseTrack track, int ticks, Function<Options, KeyMapping>... keys) {
		for (Function<Options, KeyMapping> key : keys) {
			context.getInput().holdKey(key);
		}
		try {
			for (int tick = 0; tick < ticks; tick++) {
				context.waitTick();
				track.add(clientTick(context), displayed(context));
			}
		} finally {
			for (Function<Options, KeyMapping> key : keys) {
				context.getInput().releaseKey(key);
			}
		}
	}

	/**
	 * 2. Conduite de 300 ticks environ sous latence N + N : ligne droite (W), virage (W + D), freinage (Espace), puis marche d'une dalle
	 * posée en travers devant le véhicule arrêté, franchie depuis l'arrêt, et roue libre. Aucun recalage, au plus 5 corrections, aucun
	 * saut visible de plus de 0,05 bloc ; coût client mesuré.
	 */
	static void drive(ClientGameTestContext context, TestServerContext server, String prefix) {
		setLatency(context, LATENCY);
		context.runOnClient(minecraft -> {
			ClientShipPrediction.resetStats();
			ClientWheels.resetStats();
		});
		PoseTrack track = new PoseTrack();
		drive(context, track, 60, options -> options.keyUp);
		drive(context, track, 40, options -> options.keyUp, options -> options.keyRight);
		Shots.take(context, prefix + "02_virage");
		drive(context, track, 20, options -> options.keyUp);
		drive(context, track, 40, options -> options.keyJump);
		drive(context, track, 30);
		ClientShipPrediction.Stats driving = context.computeOnClient(minecraft -> ClientShipPrediction.stats());
		ShipPredictionScenario.log(prefix + "ligne droite, virage, freinage", driving);
		// Marche : une rangée de dalles en travers, 4 blocs devant le véhicule arrêté.
		server.runOnServer(WheelPredictionScenario::placeStep);
		context.waitTicks(5);
		drive(context, track, 45, options -> options.keyUp);
		Shots.take(context, prefix + "03_marche");
		drive(context, track, 25, options -> options.keyUp);
		drive(context, track, 40);
		ClientShipPrediction.Stats stats = context.computeOnClient(minecraft -> ClientShipPrediction.stats());
		double wheelsMs = context.computeOnClient(minecraft -> ClientWheels.meanTickNanos()) / 1.0e6;
		String serverState = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = pilotShip(minecraftServer);
			int[] damaged = {0};
			ship.getStorage().forEachConstructionState((pos, state) -> damaged[0]++);
			return String.format(Locale.ROOT, "y=%.3f v=%.2f, %d bloc(s) abîmé(s)", ship.getY(), ship.getVelocity().length(), damaged[0]);
		});
		ShipPredictionScenario.log(prefix + "conduite complète (300 ticks)", stats);
		int exact = context.computeOnClient(minecraft -> ClientShipPrediction.exactWarmStarts());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[WheelPredictionTest] %s conduite : %d ticks suivis, %d rebasage(s) dont %d avec le "
			+ "démarrage à chaud des roues du serveur, %d recalage(s), %d correction(s), pas visible maximal %.4f bloc, à-coup maximal de la pose "
			+ "affichée %.4f bloc/tick², mise à jour de la prédiction %.3f ms, roues du client %.4f ms par tick ; serveur %s", prefix, 300,
			stats.rebases(), exact, stats.snaps(), stats.corrections(), stats.maxVisibleCorrection(), track.maxJerk(), stats.meanUpdateNanos() / 1.0e6,
			wheelsMs, serverState));
		if (stats.snaps() > 0) {
			throw new AssertionError("recalage pendant la conduite : " + stats);
		}
		if (stats.corrections() > 5) {
			throw new AssertionError("plus de 5 corrections pendant la conduite : " + stats.corrections());
		}
		if (stats.maxVisibleCorrection() > 0.05) {
			throw new AssertionError("saut visible pendant la conduite : " + stats.maxVisibleCorrection() + " bloc");
		}
		if (!predicting(context)) {
			throw new AssertionError("la prédiction doit rester active pendant la conduite : " + stats);
		}
		if (wheelsMs > 0.1) {
			throw new AssertionError("coût des roues du client au-delà de 0,1 ms par tick : " + wheelsMs);
		}
	}

	/** Rangée de dalles en travers, 4 à 5 blocs devant l'avant du véhicule (sens de son poste), sur le sol plat. */
	private static void placeStep(MinecraftServer minecraftServer) {
		ShipEntity ship = pilotShip(minecraftServer);
		Vector3d forward = ship.getTransform().rotation().transform(new Vector3d(0.0, 0.0, -1.0), new Vector3d());
		forward.y = 0.0;
		forward.normalize();
		Vector3d right = new Vector3d(-forward.z, 0.0, forward.x);
		Vector3d center = new Vector3d(ship.getTransform().position());
		ServerLevel level = minecraftServer.overworld();
		for (double d = 6.5; d <= 7.5; d += 0.25) {
			for (double k = -4.0; k <= 4.0; k += 0.25) {
				BlockPos pos = BlockPos.containing(center.x + forward.x * d + right.x * k, -60.0, center.z + forward.z * d + right.z * k);
				level.setBlockAndUpdate(pos, Blocks.SMOOTH_STONE_SLAB.defaultBlockState());
			}
		}
	}

	/**
	 * 3. Frein à main par la touche P (touche dédiée non liée) : le frein à main prédit bascule au tick de l'appui ; le véhicule à
	 * l'arrêt se gare (prédiction coupée, garé) ; P de nouveau : il repart.
	 */
	static void handbrake(ClientGameTestContext context, String prefix) {
		waitForRest(context, 200);
		boolean dedicatedBound = context.computeOnClient(minecraft -> !ModKeyMappings.HANDBRAKE.isUnbound());
		if (dedicatedBound) {
			throw new AssertionError("la touche dédiée du frein à main doit être non assignée par défaut");
		}
		context.getInput().pressKey(ModKeyMappings.SHIP_LOCK);
		context.waitTick();
		boolean predicted = context.computeOnClient(minecraft -> PilotView.pilotedShip() != null
			&& ClientShipPrediction.predictedHandbrake(PilotView.pilotedShip().getId()));
		context.waitTicks(30);
		Shots.take(context, prefix + "04_frein_a_main");
		boolean serverHandbrake = context.computeOnClient(minecraft -> PilotView.pilotedShip() != null
			&& ClientWheels.handbrake(PilotView.pilotedShip().getId()));
		context.getInput().pressKey(ModKeyMappings.SHIP_LOCK);
		context.waitTicks(30);
		boolean released = !context.computeOnClient(minecraft -> PilotView.pilotedShip() != null
			&& ClientWheels.handbrake(PilotView.pilotedShip().getId()));
		SpaceCraft.LOGGER.info("[WheelPredictionTest] {} frein à main par P : prédit au tick de l'appui {}, serré côté serveur {}, desserré ensuite {}",
			prefix, predicted, serverHandbrake, released);
		if (!predicted || !serverHandbrake || !released) {
			throw new AssertionError("frein à main par P : prédit " + predicted + ", serveur " + serverHandbrake + ", desserré " + released);
		}
	}

	private static ShipEntity pilotShip(MinecraftServer server) {
		ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
		if (!(player.getVehicle() instanceof ShipEntity ship)) {
			throw new AssertionError("le joueur n'est plus aux commandes côté serveur");
		}
		return ship;
	}
}
