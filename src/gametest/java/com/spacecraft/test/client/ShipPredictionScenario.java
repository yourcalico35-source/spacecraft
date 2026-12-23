package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.network.ClientLatencySimulator;
import com.spacecraft.client.ship.ClientShipPrediction;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientShipTopology;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.registry.ModBlocks;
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
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Prédiction du vaisseau piloté de bout en bout (P8_DESIGN §15, E4), commun au test solo et au test sur serveur dédié : petit
 * vaisseau de pilotage (6 propulseurs, gyroscope, batterie), joueur assis aux commandes, latence simulée de
 * {@value #LATENCY} ticks dans chaque sens ({@link ClientLatencySimulator}).
 * <ol>
 *   <li>réponse à l'appui : avec prédiction, la pose de rendu change au tick suivant ; sans, après au moins 2N + 2 ticks ;</li>
 *   <li>vol libre : écart permanent prédiction/serveur (même entrée) sous 0,05 bloc ; corrections comptées par cause ; chaque
 *       roulis est suivi du roulis inverse, le vaisseau finit à plat ;</li>
 *   <li>atterrissage à plat, descente par impulsions de la touche C sous {@value #LANDING_SPEED} m/s : aucun saut visible de plus
 *       de 0,1 bloc (écart lissé consommé en un tick, ou recalage), aucun bloc abîmé ;</li>
 *   <li>décollage et vol sans latence simulée (rythme réel des fils ou du réseau local) : le vaisseau vole ; fréquence des
 *       corrections ;</li>
 *   <li>scission en vol prédit (P8 lot G, test croisé) : un appendice est ajouté au vaisseau en vol stationnaire à 18 blocs du
 *       sol (centre de masse déplacé), puis détaché en avançant ; la prédiction reste active, recentrée sans saut visible, et le
 *       morceau détaché part de la pose affichée du parent avant de rejoindre son interpolation (fondu), en tombant librement
 *       jusqu'à la fin du raccord.</li>
 * </ol>
 * Captures dans build/run/clientGameTest/screenshots ({@code pred_*}).
 */
final class ShipPredictionScenario {
	static final int LATENCY = 4;
	/**
	 * Vitesse de descente visée à l'atterrissage (m/s) : la touche C est relâchée au-delà (les amortisseurs freinent), ce qui
	 * garde le contact sous la vitesse sûre des chocs ({@code ConstructionSettings.impactSafeSpeed}, 5 m/s) même avec le tick de
	 * dépassement (environ 1,2 m/s de plus).
	 */
	static final double LANDING_SPEED = 2.5;
	/** Inclinaison au plus (degrés) d'un vaisseau « à plat ». */
	static final double LEVEL_TILT = 5.0;
	/**
	 * Montée avant la scission (ticks de touche espace) : une quinzaine de blocs, le vaisseau vole alors à 18 blocs du sol. Le
	 * morceau doit tomber librement pendant tout son raccord et les deux ticks jugés après (28 + 2 ticks ici, 1,5 s : 11 m de
	 * chute) ; posé plus tôt, le test échoue.
	 */
	static final int SPLIT_CLIMB_TICKS = 50;

	private ShipPredictionScenario() {
	}

	/** Vaisseau construit, assemblé, joueur assis aux commandes (vérifié côté client). */
	static void setUp(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamemode creative @a");
		server.runCommand("tp @a 0 -57 6 180 10");
		buildShip(server);
		context.waitTicks(5);
		server.runCommand("spacecraft ship assemble 0 -58 0");
		context.waitTicks(5);
		String seated = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ShipManager.get(minecraftServer.overworld()).ships().iterator().next();
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			InteractionResult result = ship.trySeat(player, ship.seats().firstCockpit());
			return result + " passager=" + (player.getVehicle() == ship);
		});
		SpaceCraft.LOGGER.info("[ShipPredictionTest] installation au poste : {}", seated);
		context.waitTicks(10);
		waitForChunks.run();
		boolean controlling = context.computeOnClient(minecraft -> PilotView.isControlling());
		if (!controlling) {
			throw new AssertionError("Le joueur devrait être aux commandes : " + seated);
		}
	}

	/** Même vaisseau que {@code ShipPilotClientGameTest} : plancher 3×5 en armure lourde, poste au nord, 6 propulseurs. */
	private static void buildShip(TestServerContext server) {
		server.runCommand("fill -1 -58 -2 1 -58 2 spacecraft:heavy_armor_block");
		server.runCommand("setblock 0 -57 -2 spacecraft:cockpit[orientation=north_up]");
		server.runCommand("setblock 0 -57 2 spacecraft:atmospheric_thruster[orientation=south_up]");
		server.runCommand("setblock -1 -57 -2 spacecraft:atmospheric_thruster[orientation=north_up]");
		// Propulseur du bas de 1×1×2 (fiche 07) : dos (case principale) au-dessus du plancher, ventilateur à la place du plancher
		// central, en 0 -58 0 (garde au sol d'un bloc de plus que l'ancien d'une case, en 0 -59 0).
		server.runCommand("setblock 0 -58 0 air");
		server.runCommand("setblock 0 -57 0 spacecraft:atmospheric_thruster[orientation=down_north]");
		server.runCommand("setblock 0 -56 0 spacecraft:atmospheric_thruster[orientation=up_north]");
		server.runCommand("setblock -2 -58 0 spacecraft:atmospheric_thruster[orientation=west_up]");
		server.runCommand("setblock 2 -58 0 spacecraft:atmospheric_thruster[orientation=east_up]");
		server.runCommand("setblock -1 -57 0 spacecraft:gyroscope");
		server.runCommand("setblock 1 -57 0 spacecraft:battery[orientation=south_up]");
		server.runOnServer(minecraftServer -> {
			TestBatteries.at(minecraftServer.overworld(), new BlockPos(1, -57, 0)).setStored(1.0);
		});
	}

	static void setLatency(ClientGameTestContext context, int ticks) {
		context.runOnClient(minecraft -> ClientLatencySimulator.setDelayTicks(ticks));
	}

	static void setPrediction(ClientGameTestContext context, boolean enabled) {
		context.runOnClient(minecraft -> ClientShipPrediction.setEnabled(enabled));
	}

	/** Remise en état du client (latence coupée, prédiction rétablie). */
	static void restore(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			ClientLatencySimulator.setDelayTicks(0);
			ClientShipPrediction.setEnabled(true);
		});
	}

	private static @Nullable ShipEntity clientShip(Minecraft minecraft) {
		return minecraft.level == null ? null : PilotView.pilotedShip();
	}

	/** Position courante (pose du tick, à la fin des images qui suivent) du vaisseau piloté, côté client. */
	private static Vector3d displayed(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = clientShip(minecraft);
			if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state)) {
				throw new AssertionError("vaisseau piloté introuvable côté client");
			}
			return new Vector3d(state.currentTransform().position());
		});
	}

	private static boolean predicting(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = clientShip(minecraft);
			return ship != null && ship.getClientExtension() instanceof ClientShipState state
				&& state.poseSource() == ClientShipState.OverrideSource.PREDICTION && ClientShipPrediction.isPredicting(ship.getId())
				&& ClientShipPrediction.stats().blend() >= 1.0;
		});
	}

	/** Attend que le vaisseau affiché soit immobile (moins de 5e-5 bloc par tick pendant 5 ticks). */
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
			throw new AssertionError("le vaisseau ne s'immobilise pas");
		}
	}

	/**
	 * Ticks client entre l'appui de la touche et le premier changement de la pose affichée (plus de 5e-3 bloc : un tick de
	 * poussée latérale déplace ce vaisseau d'environ 0,04 bloc, la dérive au repos est sous 5e-5 bloc par tick).
	 */
	static int responseTicks(ClientGameTestContext context, Function<Options, KeyMapping> key, int maxTicks) {
		Vector3d rest = displayed(context);
		context.getInput().holdKey(key);
		int ticks = -1;
		try {
			for (int tick = 1; tick <= maxTicks; tick++) {
				context.waitTick();
				if (displayed(context).distance(rest) > 5.0e-3) {
					ticks = tick;
					break;
				}
			}
		} finally {
			context.getInput().releaseKey(key);
		}
		return ticks;
	}

	/** 1. Réponse à l'appui avec et sans prédiction, latence de N ticks dans chaque sens. */
	static void response(ClientGameTestContext context, String prefix) {
		setLatency(context, LATENCY);
		context.waitTicks(40);
		if (!predicting(context)) {
			throw new AssertionError("prédiction inactive avec " + LATENCY + " ticks de latence : " + context.computeOnClient(m -> ClientShipPrediction.stats()));
		}
		waitForRest(context, 120);
		int predicted = responseTicks(context, options -> options.keyRight, 30);
		Shots.take(context, prefix + "02_reponse");
		context.waitTicks(10);
		waitForRest(context, 160);

		setPrediction(context, false);
		context.waitTicks(10);
		waitForRest(context, 160);
		int interpolated = responseTicks(context, options -> options.keyLeft, 40);
		context.waitTicks(10);
		setPrediction(context, true);
		context.waitTicks(20);
		waitForRest(context, 160);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPredictionTest] %s latence %d+%d ticks : la pose affichée change %d tick(s) après "
			+ "l'appui avec prédiction, %d sans (attendu ≥ %d)", prefix, LATENCY, LATENCY, predicted, interpolated, 2 * LATENCY + 2));
		if (predicted < 1 || predicted > 1) {
			throw new AssertionError("avec prédiction, la pose de rendu doit changer au tick suivant l'appui : " + predicted);
		}
		if (interpolated < 2 * LATENCY + 2) {
			throw new AssertionError("sans prédiction, la pose ne peut changer qu'après l'aller-retour : " + interpolated + " ticks");
		}
	}

	/** 2. Vol libre : avant et monter, puis roulis au clavier et roulis inverse (le vaisseau revient à plat), latence de N ticks. */
	static void freeFlight(ClientGameTestContext context, String prefix) {
		context.runOnClient(minecraft -> ClientShipPrediction.resetStats());
		context.getInput().holdKey(options -> options.keyUp);
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(30);
		context.getInput().releaseKey(options -> options.keyJump);
		context.getInput().holdKey(ModKeyMappings.ROLL_RIGHT);
		context.waitTicks(15);
		// Touche relâchée avant la capture, qui peut avancer de quelques ticks (maillages).
		context.getInput().releaseKey(ModKeyMappings.ROLL_RIGHT);
		Shots.take(context, prefix + "03_vol");
		context.getInput().releaseKey(options -> options.keyUp);
		// Roulis inverse de même durée, depuis l'arrêt : le vaisseau revient à plat (atterrissage ensuite).
		context.waitTicks(15);
		context.getInput().holdKey(ModKeyMappings.ROLL_LEFT);
		context.waitTicks(15);
		context.getInput().releaseKey(ModKeyMappings.ROLL_LEFT);
		context.waitTicks(40);
		ClientShipPrediction.Stats stats = context.computeOnClient(minecraft -> ClientShipPrediction.stats());
		log(prefix + "vol libre", stats);
		if (stats.comparisons() < 40) {
			throw new AssertionError("trop peu de poses comparées en vol : " + stats);
		}
		if (stats.maxConfirmationError() > 0.05) {
			throw new AssertionError("écart permanent prédiction/serveur en vol libre : " + stats.maxConfirmationError() + " bloc");
		}
		if (!predicting(context)) {
			throw new AssertionError("la prédiction doit rester active en vol libre : " + stats);
		}
	}

	/**
	 * 2 bis. Vol sans latence simulée : rythme réel des fils (solo) ou du réseau local (dédié), où la file du serveur peut
	 * s'affamer ou s'allonger ; mesure de la fréquence des corrections par cause. Écart permanent sous 0,05 bloc.
	 */
	static void realTimingFlight(ClientGameTestContext context, String prefix) {
		setLatency(context, 0);
		context.waitTicks(20);
		context.runOnClient(minecraft -> ClientShipPrediction.resetStats());
		// Décollage depuis le sol (après l'atterrissage), puis allers et retours avec un roulis au début de chaque trajet, depuis
		// l'arrêt : gauche puis droite, puis droite puis gauche (les propulseurs de l'aller et du retour n'agissent pas pareil sur
		// le roulis) ; le vaisseau revient à plat.
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(15);
		context.getInput().releaseKey(options -> options.keyJump);
		requireAirborne(context, "après le décollage");
		for (int round = 0; round < 4; round++) {
			leg(context, options -> options.keyUp, round % 2 == 0 ? ModKeyMappings.ROLL_LEFT : ModKeyMappings.ROLL_RIGHT);
			leg(context, options -> options.keyDown, round % 2 == 0 ? ModKeyMappings.ROLL_RIGHT : ModKeyMappings.ROLL_LEFT);
		}
		context.waitTicks(30);
		requireAirborne(context, "à la fin du vol sans latence simulée");
		ClientShipPrediction.Stats stats = context.computeOnClient(minecraft -> ClientShipPrediction.stats());
		log(prefix + "décollage et vol sans latence simulée (245 ticks)", stats);
		if (stats.maxConfirmationError() > 0.05) {
			throw new AssertionError("écart permanent prédiction/serveur sans latence simulée : " + stats.maxConfirmationError() + " bloc");
		}
	}

	/** Aller ou retour du vol sans latence : {@code move} pendant 25 ticks, {@code roll} pendant les 12 premiers. */
	private static void leg(ClientGameTestContext context, Function<Options, KeyMapping> move, KeyMapping roll) {
		context.getInput().holdKey(move);
		context.getInput().holdKey(roll);
		context.waitTicks(12);
		context.getInput().releaseKey(roll);
		context.waitTicks(13);
		context.getInput().releaseKey(move);
	}

	/**
	 * 3. Montée, puis descente jusqu'au sol et pose, vaisseau à plat : touche C par impulsions, comme un pilote (enfoncée tant
	 * que la descente prédite reste sous {@value #LANDING_SPEED} m/s), puis appui sur le sol. Aucun saut visible de plus de
	 * 0,1 bloc, aucun bloc abîmé (contact sous la vitesse sûre des chocs).
	 */
	static void landing(ClientGameTestContext context, TestServerContext server, String prefix) {
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(12);
		context.getInput().releaseKey(options -> options.keyJump);
		context.waitTicks(30);
		double tilt = context.computeOnClient(ShipPredictionScenario::tilt);
		if (tilt > LEVEL_TILT) {
			throw new AssertionError(String.format(Locale.ROOT, "le vaisseau devrait être à plat avant l'atterrissage : inclinaison %.1f°", tilt));
		}
		context.runOnClient(minecraft -> ClientShipPrediction.resetStats());
		int ticks = 0;
		boolean supported = false;
		boolean down = false;
		double maxDescent = 0.0;
		while (ticks < 240 && !supported) {
			double descent = context.computeOnClient(minecraft -> {
				ShipEntity ship = clientShip(minecraft);
				return ship == null ? 0.0 : -ship.getVelocity().y();
			});
			maxDescent = Math.max(maxDescent, descent);
			if (descent < LANDING_SPEED != down) {
				down = !down;
				if (down) {
					context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
				} else {
					context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
				}
			}
			context.waitTick();
			ticks++;
			supported = context.computeOnClient(ShipPredictionScenario::supported);
		}
		// Posé : propulseurs vers le bas contre le sol (un contact qui porte n'est pas un choc), puis relâché.
		context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
		context.waitTicks(10);
		context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
		context.waitTicks(30);
		Shots.take(context, prefix + "04_pose_au_sol");
		ClientShipPrediction.Stats stats = context.computeOnClient(minecraft -> ClientShipPrediction.stats());
		int[] damaged = {0};
		String serverState = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = pilotShip(minecraftServer);
			ship.getStorage().forEachConstructionState((pos, state) -> damaged[0]++);
			return String.format(Locale.ROOT, "y=%.3f v=%.3f appui=%s, %d bloc(s) abîmé(s)", ship.getY(), ship.getVelocity().length(),
				ship.isSupported(), damaged[0]);
		});
		log(String.format(Locale.ROOT, "%satterrissage (%d ticks de descente, %.2f m/s au plus, serveur %s)", prefix, ticks, maxDescent, serverState),
			stats);
		if (!supported) {
			throw new AssertionError("le vaisseau n'a pas touché le sol : " + serverState);
		}
		if (damaged[0] > 0) {
			throw new AssertionError(String.format(Locale.ROOT, "l'atterrissage a abîmé le vaisseau (descente à %.2f m/s au plus) : %s", maxDescent,
				serverState));
		}
		if (stats.maxVisibleCorrection() > 0.1) {
			throw new AssertionError("saut visible à l'atterrissage : " + stats.maxVisibleCorrection() + " bloc");
		}
	}

	/**
	 * 4. Scission en vol prédit (lot G) : latence de N ticks ; le vaisseau monte franchement puis reste en vol stationnaire, assez
	 * haut pour que le morceau, sans propulseur, tombe librement pendant tout son raccord. Un pont et un appendice de deux blocs
	 * d'armure légère sont ajoutés au coin arrière est côté serveur (le centre de masse recule : recentrage), puis, en avançant, le pont
	 * est retiré (scission). Le point suivi du parent (poste) et celui du morceau (appendice, sur le parent puis sur le morceau)
	 * ne font aucun saut d'un tick à l'autre au-delà de 0,1 bloc ; le morceau rejoint son interpolation, en retard sur la pose
	 * prédite de la latence et du délai d'interpolation, par le fondu de continuité (en S, durée adaptée à l'écart).
	 */
	static void splitInFlight(ClientGameTestContext context, TestServerContext server, String prefix) {
		setLatency(context, LATENCY);
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(SPLIT_CLIMB_TICKS);
		context.getInput().releaseKey(options -> options.keyJump);
		context.waitTicks(30);
		requireAirborne(context, "avant l'ajout de l'appendice");
		if (!predicting(context)) {
			throw new AssertionError("prédiction inactive avant la scission : " + context.computeOnClient(m -> ClientShipPrediction.stats()));
		}
		context.runOnClient(minecraft -> ClientShipPrediction.resetStats());
		BlockPos[] appendix = server.computeOnServer(ShipPredictionScenario::appendix);
		PoseTrack cockpitTrack = new PoseTrack();
		for (int tick = 0; tick < 20; tick++) {
			context.waitTick();
			sample(context, cockpitTrack, null, appendix[3]);
		}
		ClientShipPrediction.Stats added = context.computeOnClient(minecraft -> ClientShipPrediction.stats());
		log(prefix + "appendice ajouté en vol", added);
		double addJerk = cockpitTrack.maxJerk();

		context.runOnClient(minecraft -> ClientShipPrediction.resetStats());
		int fadesBefore = context.computeOnClient(minecraft -> ClientShipTopology.continuityFades);
		int adoptionsBefore = context.computeOnClient(minecraft -> ClientShipTopology.splitAdoptions);
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(15);
		Shots.take(context, prefix + "05_scission_avant");
		PoseTrack parentTrack = new PoseTrack();
		PieceWatch piece = new PieceWatch();
		for (int tick = 0; tick < 3; tick++) {
			context.waitTick();
			sample(context, parentTrack, null, appendix[3]);
			sample(context, piece.track, null, appendix[2]);
		}
		int pilotedId = context.computeOnClient(minecraft -> PilotView.pilotedShip().getId());
		long splitTick = parentTrack.lastTick();
		requireAirborne(context, "au moment de la scission");
		server.runOnServer(minecraftServer -> pilotShip(minecraftServer).setBlockState(appendix[0], Blocks.AIR.defaultBlockState()));
		for (int tick = 0; tick < 25; tick++) {
			context.waitTick();
			sample(context, parentTrack, null, appendix[3]);
			piece.follow(context, pilotedId, appendix[2]);
			if (tick == 2) {
				Shots.take(context, prefix + "06_scission_apres");
			}
		}
		context.getInput().releaseKey(options -> options.keyUp);
		// Morceau suivi jusqu'à deux ticks après la fin de son raccord (le parent, qui freine, n'est plus jugé).
		for (int tick = 0; tick < ClientShipTopology.MAX_FADE_TICKS && !piece.fadeJudged(); tick++) {
			context.waitTick();
			piece.follow(context, pilotedId, appendix[2]);
		}
		ClientShipPrediction.Stats split = context.computeOnClient(minecraft -> ClientShipPrediction.stats());
		log(prefix + "scission en vol", split);
		String topology = context.computeOnClient(minecraft -> String.format(Locale.ROOT, "%d reprise(s) du parent, %d fondu(s) de continuité "
			+ "(écart amorti %.3f bloc en %d ticks)", ClientShipTopology.splitAdoptions - adoptionsBefore,
			ClientShipTopology.continuityFades - fadesBefore, ClientShipTopology.lastFadeGap, ClientShipTopology.lastFadeTicks));
		double parentJerk = parentTrack.maxJerk();
		// Morceau : continuité jugée pendant le raccord et deux ticks après ; il doit alors être encore en l'air (sans propulseur,
		// il tombe, et son arrivée au sol est un vrai choc, pas un saut d'affichage).
		long judgedUntil = piece.fadeEnd == Long.MAX_VALUE ? Long.MAX_VALUE : piece.fadeEnd + 2;
		double pieceJerk = piece.track.until(judgedUntil).maxJerk();
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPredictionTest] %s scission en vol prédit : %s ; à-coup maximal du poste %.4f bloc à "
			+ "l'ajout de l'appendice, %.4f à la scission ; à-coup maximal de l'appendice %.4f bloc (raccord des ticks %s à %s, jugé jusqu'au "
			+ "tick %s, posé au sol au tick %s ; scission au tick %d)", prefix, topology, addJerk, parentJerk, pieceJerk, tickText(piece.fadeStart),
			tickText(piece.fadeEnd), tickText(judgedUntil), tickText(piece.landing), splitTick));
		SpaceCraft.LOGGER.info("[ShipPredictionTest] {} pas du poste par tick : {} ; de l'appendice : {}", prefix, parentTrack.steps(), piece.track.steps());
		if (added.recenters() < 1 || split.recenters() < 1) {
			throw new AssertionError("centre de masse déplacé sans recentrage de la prédiction : " + added.recenters() + " / " + split.recenters());
		}
		if (addJerk > 0.1 || parentJerk > 0.1 || added.maxVisibleCorrection() > 0.1 || split.maxVisibleCorrection() > 0.1) {
			throw new AssertionError(String.format(Locale.ROOT, "saut visible du vaisseau prédit : ajout %.4f, scission %.4f, corrections %.4f / %.4f",
				addJerk, parentJerk, added.maxVisibleCorrection(), split.maxVisibleCorrection()));
		}
		int adoptions = context.computeOnClient(minecraft -> ClientShipTopology.splitAdoptions - adoptionsBefore);
		if (adoptions != 1) {
			throw new AssertionError("le morceau n'a pas repris les maillages et les poses du parent : " + topology);
		}
		if (piece.fadeStart == Long.MAX_VALUE || piece.fadeEnd == Long.MAX_VALUE) {
			throw new AssertionError("le morceau n'a pas eu de fondu de continuité complet : " + topology);
		}
		if (piece.landing <= judgedUntil) {
			throw new AssertionError(String.format(Locale.ROOT, "morceau posé au sol au tick %d, avant la fin de son raccord (ticks %d à %d) : la "
				+ "scission doit avoir lieu plus haut", piece.landing, piece.fadeStart, piece.fadeEnd));
		}
		if (pieceJerk > 0.12) {
			throw new AssertionError(String.format(Locale.ROOT, "saut du morceau à la scission : %.4f bloc (%s)", pieceJerk, topology));
		}
		if (!predicting(context)) {
			throw new AssertionError("la prédiction doit rester active après la scission : " + split);
		}
		context.waitTicks(20);
	}

	/**
	 * Point suivi du morceau (appendice, sur le parent puis sur le morceau) et ticks client de son raccord (premier et dernier) et
	 * de sa première pose serveur en appui (posé au sol).
	 */
	private static final class PieceWatch {
		final PoseTrack track = new PoseTrack();
		long fadeStart = Long.MAX_VALUE;
		long fadeEnd = Long.MAX_VALUE;
		long landing = Long.MAX_VALUE;

		/** Échantillon du tick, sur le morceau dès qu'il est là (autre vaisseau que {@code parentId} qui porte {@code local}). */
		void follow(ClientGameTestContext context, int parentId, BlockPos local) {
			sample(context, track, parentId, local);
			boolean[] state = context.computeOnClient(minecraft -> pieceState(minecraft, parentId, local));
			long now = track.lastTick();
			if (state[0] && fadeStart == Long.MAX_VALUE) {
				fadeStart = now;
			} else if (!state[0] && fadeStart != Long.MAX_VALUE && fadeEnd == Long.MAX_VALUE) {
				fadeEnd = now;
			}
			if (state[1] && landing == Long.MAX_VALUE) {
				landing = now;
			}
		}

		/** Raccord terminé et suivi deux ticks au-delà. */
		boolean fadeJudged() {
			return fadeEnd != Long.MAX_VALUE && track.lastTick() >= fadeEnd + 2;
		}
	}

	/**
	 * Pont et appendice d'armure légère à l'arrière du vaisseau piloté (serveur) ; renvoie [pont, appendice 1, appendice 2, poste]
	 * en coordonnées locales.
	 */
	private static BlockPos[] appendix(MinecraftServer server) {
		ShipEntity ship = pilotShip(server);
		BlockPos cockpit = ship.seats().firstCockpit();
		// Pont et appendice au coin arrière est du plancher (et non plus derrière lui) : le propulseur arrière de 1×1×2 (fiche 07)
		// occupe (0, 0, 4) et (0, 0, 5) du poste ; derrière le plancher, l'appendice le toucherait par une face (rien ne serait scindé)
		// ou par une arête (contact au moment de la scission). Ici, comme avant, le morceau n'est relié au parent que par le pont et en
		// reste à un bloc partout ailleurs.
		BlockPos bridge = cockpit.offset(2, -1, 4);
		BlockPos first = cockpit.offset(3, -1, 4);
		BlockPos second = cockpit.offset(3, -1, 5);
		ship.setBlockState(bridge, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ship.setBlockState(first, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ship.setBlockState(second, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		return new BlockPos[] {bridge, first, second, cockpit};
	}

	private static ShipEntity pilotShip(MinecraftServer server) {
		ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
		if (!(player.getVehicle() instanceof ShipEntity ship)) {
			throw new AssertionError("le joueur n'est plus aux commandes côté serveur");
		}
		return ship;
	}

	/**
	 * Position monde affichée (pose du tick) du centre du bloc local {@code local}, sur le vaisseau qui le porte : le vaisseau
	 * piloté ({@code parentId} null), ou un autre vaisseau qui le porte s'il en existe un (le morceau, dès qu'il est là).
	 */
	private static Vector3d shownPoint(Minecraft minecraft, @Nullable Integer parentId, BlockPos local) {
		ShipEntity carrier = parentId == null ? clientShip(minecraft) : null;
		if (parentId != null) {
			for (ShipEntity ship : ShipManager.get(minecraft.level).ships()) {
				if (!ship.getStorage().getBlockState(local).isAir() && (carrier == null || ship.getId() != parentId)) {
					carrier = ship;
				}
			}
		}
		if (carrier == null || !(carrier.getClientExtension() instanceof ClientShipState state)) {
			throw new AssertionError("aucun vaisseau ne porte " + local + " côté client");
		}
		return state.currentTransform().localToWorld(local.getX() + 0.5, local.getY() + 0.5, local.getZ() + 0.5, new Vector3d());
	}

	/**
	 * Morceau qui porte {@code local} (autre vaisseau que {@code parentId}) : [fondu de continuité en cours, dernière pose serveur
	 * reçue en appui] ; faux tant qu'il n'est pas là.
	 */
	private static boolean[] pieceState(Minecraft minecraft, int parentId, BlockPos local) {
		for (ShipEntity ship : ShipManager.get(minecraft.level).ships()) {
			if (ship.getId() != parentId && !ship.getStorage().getBlockState(local).isAir()
				&& ship.getClientExtension() instanceof ClientShipState state) {
				ShipPosePayload pose = state.latestPose();
				return new boolean[] {ClientShipTopology.isFading(ship.getId()), pose != null && pose.hasFlag(ShipPosePayload.SUPPORTED)};
			}
		}
		return new boolean[2];
	}

	/** Dernière pose serveur reçue du vaisseau piloté en appui (posé ou poussé contre le sol). */
	private static boolean supported(Minecraft minecraft) {
		ShipEntity ship = clientShip(minecraft);
		ShipPosePayload pose = ship != null && ship.getClientExtension() instanceof ClientShipState state ? state.latestPose() : null;
		return pose != null && pose.hasFlag(ShipPosePayload.SUPPORTED);
	}

	/** Le vaisseau piloté vole : sa dernière pose serveur reçue n'est pas en appui. */
	private static void requireAirborne(ClientGameTestContext context, String moment) {
		if (context.computeOnClient(ShipPredictionScenario::supported)) {
			throw new AssertionError("le vaisseau devrait voler " + moment + " : sa dernière pose est en appui sur le sol");
		}
	}

	/** Inclinaison (degrés) de la pose affichée du vaisseau piloté : angle de son axe vertical avec la verticale. */
	private static double tilt(Minecraft minecraft) {
		ShipEntity ship = clientShip(minecraft);
		if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state)) {
			throw new AssertionError("vaisseau piloté introuvable côté client");
		}
		Vector3d up = state.currentTransform().rotation().transform(new Vector3d(0.0, 1.0, 0.0));
		return Math.toDegrees(Math.acos(Math.clamp(up.y, -1.0, 1.0)));
	}

	private static String tickText(long tick) {
		return tick == Long.MAX_VALUE ? "—" : Long.toString(tick);
	}

	/** Échantillon du point suivi, avec le tick du niveau client (deux ticks entre deux échantillons ne font pas un saut). */
	private static void sample(ClientGameTestContext context, PoseTrack track, @Nullable Integer parentId, BlockPos local) {
		Object[] sample = context.computeOnClient(minecraft -> new Object[] {minecraft.level.getGameTime(), shownPoint(minecraft, parentId, local)});
		track.add((Long) sample[0], (Vector3d) sample[1]);
	}

	static void log(String moment, ClientShipPrediction.Stats stats) {
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPredictionTest] %s : prédiction %s (fondu %.2f%s), %d poses comparées (écart "
				+ "maximal %.2e bloc, moyen %.2e), %d confirmées, %d rebasages dont %d corrections et %d recalages, %d poses à file vide "
				+ "(entrée reprise), %d à entrées jetées, écart de rebasage maximal %.3f bloc, pas visible maximal %.3f bloc, %d entrées "
				+ "non confirmées, %d coupure(s) et %d reprise(s), mise à jour %.3f ms en moyenne (%.3f ms au pire, dernier rejeu %d), "
				+ "%d recentrage(s)",
			moment, stats.predicting() ? "active" : "coupée", stats.blend(), stats.cutReason().isEmpty() ? "" : ", " + stats.cutReason(),
			stats.comparisons(), stats.maxConfirmationError(), stats.meanConfirmationError(), stats.confirmations(), stats.rebases(),
			stats.corrections(), stats.snaps(), stats.starvedReferences(), stats.skippedReferences(), stats.maxRebaseError(),
			stats.maxVisibleCorrection(), stats.unacknowledged(), stats.cuts(), stats.resumes(), stats.meanUpdateNanos() / 1.0e6,
			stats.maxUpdateNanos() / 1.0e6, stats.lastReplayed(), stats.recenters()));
	}
}
