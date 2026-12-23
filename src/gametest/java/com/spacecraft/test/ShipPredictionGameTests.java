package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.ShipSync;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.control.FlightModel;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.PredictedFlight;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.physics.GravityField;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Prédiction du vaisseau piloté, côté serveur (P8_DESIGN §8.1 et §15, lot E) : file d'entrées numérotées consommée une par
 * tick avec l'accusé dans la pose (E1), parité du modèle de vol client avec la physique réelle d'un vaisseau (E2), interaction
 * du pilote annoncée au tick serveur courant pendant la prédiction (E5).
 */
public class ShipPredictionGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	private static ShipEntity spawn(GameTestHelper helper, ShipBlockStorage storage, BlockPos relativeOrigin) {
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(relativeOrigin));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	private static void cleanUp(GameTestHelper helper, ServerPlayer pilot, ShipEntity ship) {
		pilot.stopRiding();
		helper.getLevel().getServer().getPlayerList().remove(pilot);
		ship.discard();
	}

	/**
	 * E1 : trois entrées numérotées reçues d'un coup (la deuxième bascule les amortisseurs) sont appliquées une par tick ; la
	 * pose de chaque tick porte le numéro de l'entrée appliquée et l'état des amortisseurs de ce tick ; file vide : l'entrée
	 * précédente reste en vigueur, l'accusé ne bouge pas. Rien n'est appliqué à la réception : la première commande agit au tick qui la consomme.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void inputQueueOnePerTick(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		Cockpits.put(storage, BlockPos.ZERO, Direction.NORTH);
		// Derrière la masse arrière du poste de 6 cases.
		storage.setBlockState(new BlockPos(0, 0, 2), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity ship = spawn(helper, storage, new BlockPos(3, 3, 3));
		ServerPlayer pilot = helper.makeMockServerPlayerInLevel();
		helper.assertTrue(ship.trySeat(pilot, BlockPos.ZERO) == InteractionResult.SUCCESS, "le pilote doit s'asseoir");
		PilotInput roll = new PilotInput(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.5F);
		ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), roll, 0, 1));
		ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), roll, PilotInputPayload.FLAG_TOGGLE_DAMPENERS, 2));
		ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), roll, 0, 3));
		// Doublon et entrée déjà dépassée : ignorés.
		ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), roll, 0, 3));
		helper.assertValueEqual(ship.control().pendingInputs(), 3, "entrées en file");
		helper.assertTrue(ship.control().dampeners() && ship.control().inputAt(helper.getLevel().getGameTime()).isZero(),
			"rien n'est appliqué à la réception");
		List<long[]> seen = new ArrayList<>();
		helper.onEachTick(() -> {
			long now = ship.level().getGameTime();
			ShipPosePayload pose = ShipSync.posePayload(ship, now);
			if (pose.ackSeq() != ShipPosePayload.NO_ACK && seen.size() < 6) {
				seen.add(new long[] {now, pose.ackSeq(), pose.hasFlag(ShipPosePayload.DAMPENERS) ? 1 : 0, ship.control().pendingInputs()});
			}
		});
		helper.runAfterDelay(8, () -> {
			try {
				helper.assertTrue(seen.size() >= 4, "poses observées : " + seen.size());
				long[] expectedAcks = {1, 2, 3, 3};
				long[] expectedDampeners = {1, 0, 0, 0};
				long[] expectedPending = {2, 1, 0, 0};
				StringBuilder log = new StringBuilder();
				for (int i = 0; i < 4; i++) {
					long[] entry = seen.get(i);
					log.append(String.format(Locale.ROOT, " [tick +%d : accusé %d, amortisseurs %d, file %d]", entry[0] - seen.get(0)[0], entry[1],
						entry[2], entry[3]));
					helper.assertTrue(entry[0] == seen.get(0)[0] + i, "une pose par tick consécutif :" + log);
					helper.assertValueEqual(entry[1], expectedAcks[i], "accusé au tick " + i + " :" + log);
					helper.assertValueEqual(entry[2], expectedDampeners[i], "amortisseurs au tick " + i + " :" + log);
					helper.assertValueEqual(entry[3], expectedPending[i], "file au tick " + i + " :" + log);
				}
				// Sans gyroscope ni énergie, le roulis demandé ne fait rien, mais la commande non nulle tient le vaisseau éveillé.
				helper.assertTrue(!ship.isAsleep(), "la commande consommée doit réveiller le vaisseau");
				SpaceCraft.LOGGER.info("[ShipPrediction] file d'entrées :{}", log);
			} finally {
				cleanUp(helper, pilot, ship);
			}
			helper.succeed();
		});
	}

	/** Valeurs par tick relevées en fin de tick pour la parité du modèle de vol. */
	private static final class ParityProbe {
		RigidBodyState previous;
		boolean previousGears;
		RigidBodyState accumulated;
		final PredictedFlight oneStep = new PredictedFlight();
		final PredictedFlight chained = new PredictedFlight();
		CollisionBody oneStepBody;
		CollisionBody chainedBody;
		int compared;
		double worstOneStep;
		double worstChained;
		double worstVelocity;
		double maxSpeed;
		int withContacts;
		/** Ticks où le serveur a intégré la physique du vaisseau (durée du vol). */
		int withPhysics;
		/** Ticks où le serveur n'a pas intégré la physique (gelé, ou vaisseau pas tické) : état inchangé, vérifié. */
		int withoutPhysics;
	}

	/** Durée du vol de {@link #predictionMatchesServerFlight}, en ticks où le serveur a intégré la physique du vaisseau. */
	private static final int FLIGHT_TICKS = 80;

	private static RigidBodyState copy(ShipEntity ship) {
		RigidBodyState state = new RigidBodyState();
		state.position.set(ship.getTransform().position());
		state.rotation.set(ship.getTransform().rotation());
		state.velocity.set(ship.getVelocity());
		state.angularVelocity.set(ship.getAngularVelocity());
		return state;
	}

	private static RigidBodyState copy(RigidBodyState source) {
		RigidBodyState state = new RigidBodyState();
		state.position.set(source.position);
		state.rotation.set(source.rotation);
		state.velocity.set(source.velocity);
		state.angularVelocity.set(source.angularVelocity);
		return state;
	}

	/**
	 * E2 (parité de bout en bout) : vaisseau réel (poste, 6 propulseurs, gyroscope, batterie) piloté pendant 80 ticks de physique
	 * par des entrées numérotées aléatoires (bascules d'amortisseurs comprises), sous gravité. À chaque fin de tick, le modèle de vol
	 * commun ({@link PredictedFlight}), alimenté par le modèle que le serveur envoie au pilote ({@link ShipController#flightModel})
	 * et par l'entrée en vigueur, refait le tick depuis l'état du tick précédent : même état que le serveur à 1e-9 près (et
	 * 8 ulp des coordonnées : les tests tournent loin de l'origine) ; enchaîné depuis le premier tick, il ne dérive pas. Un tick
	 * sans physique côté serveur ({@link ShipEntity#wasSimulatedLastTick} faux : gelé, ou pas tické parce que le chunk où le
	 * vaisseau vient d'entrer n'est pas encore « entity ticking ») n'est pas comparé, mais l'état du vaisseau doit y être inchangé ;
	 * il ne compte pas dans les 80 ticks de vol (sinon le terrain neuf des GameTests réduirait d'autant les ticks comparés). Délai
	 * large : jusqu'à 99 ticks perdus sur un vol ont été mesurés, avec deux serveurs de test en même temps.
	 */
	@GameTest(skyAccess = true, maxTicks = 400)
	public void predictionMatchesServerFlight(GameTestHelper helper) {
		// Croix de 2 × longueur + 1 blocs (propulseurs atmosphériques à empreinte, fiche 07) : dans la zone, ses bras pourraient toucher
		// les murs de barrières (x, z = −1 et 8, jusqu'à y = 8). Centre à 10 de haut : bras latéraux au-dessus des murs, propulseur du
		// bas dans la zone, sans plafond (skyAccess).
		BlockPos center = new BlockPos(3, 10, 3);
		Cockpits.place(helper, center, Direction.NORTH);
		// Poste de 6 cases : les propulseurs avant, arrière et du haut se posent après son nez, sa masse arrière et sa verrière.
		for (Direction direction : Direction.values()) {
			helper.setBlock(Cockpits.outside(center, Direction.NORTH, direction), AtmoThrusters.state(direction));
		}
		helper.setBlock(center.above().west(), ModBlocks.GYROSCOPE);
		helper.setBlock(center.above().east(), ModBlocks.BATTERY);
		helper.getBlockEntity(center.above().east(), BatteryBlockEntity.class).setStored(1.0);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(center));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		ServerPlayer pilot = helper.makeMockServerPlayerInLevel();
		helper.assertTrue(ship.trySeat(pilot, ship.seats().firstCockpit()) == InteractionResult.SUCCESS, "le pilote doit s'asseoir");
		ServerLevel level = helper.getLevel();
		PredictedFlight.GravitySource gravity = (x, y, z, dest) -> ShipSettings.gravityEnabled ? GravityField.at(level, x, y, z, dest) : null;
		ShipPhysics.Settings settings = PredictedFlight.settings();
		Random random = new Random(2026);
		int[] seq = {0};
		ParityProbe probe = new ParityProbe();
		probe.oneStepBody = new CollisionBody();
		probe.chainedBody = new CollisionBody();
		helper.onEachTick(() -> {
			if (ship.isRemoved() || probe.withPhysics >= FLIGHT_TICKS) {
				return;
			}
			boolean simulated = ship.wasSimulatedLastTick();
			if (simulated) {
				probe.withPhysics++;
			}
			if (!simulated) {
				// Pas de physique à ce tick : gelé (zone balayée pas encore chargée) ou pas tické du tout (le serveur de GameTest a une
				// distance de simulation nulle : le chunk où le vaisseau vient d'entrer peut ne pas encore être « entity ticking »,
				// promotion ou lecture des entités en retard). Rien à comparer, mais rien ne doit avoir bougé (le vaisseau, toujours
				// commandé, ne s'endort pas).
				if (probe.previous != null) {
					RigidBodyState server = copy(ship);
					helper.assertTrue(server.position.equals(probe.previous.position) && server.rotation.equals(probe.previous.rotation)
						&& server.velocity.equals(probe.previous.velocity) && server.angularVelocity.equals(probe.previous.angularVelocity),
						"tick sans physique, mais l'état du vaisseau a changé (tick " + level.getGameTime() + ")");
					probe.withoutPhysics++;
				}
			} else if (ship.getCollisionBody().tickContactCount() > 0) {
				// Comparaison de la physique de ce tick (entrée consommée au pré-tick, modèle préparé pendant la physique), en vol libre :
				// au contact du monde, le démarrage à chaud des contacts n'a pas la même histoire (écart de l'ordre de 1e-5, JUnit). Contact
				// à n'importe quel sous-pas du tick : un vaisseau qui tourne vite peut effleurer un mur au milieu du tick seulement.
				probe.withContacts++;
				probe.accumulated = null;
			} else if (probe.previous != null && !ship.isAsleep()) {
				FlightModel model = ShipController.flightModel(ship);
				PilotInput input = ship.control().inputAt(ship.level().getGameTime());
				boolean dampeners = ship.control().dampeners();
				probe.oneStepBody.setStorage(ship.getStorage());
				probe.oneStep.setGearsTouching(probe.previousGears);
				// Le pas prédit part d'une copie : une assertion qui échoue laisse l'état du tick précédent intact (sinon le tick
				// suivant, exécuté avant la fin du test, repartirait de l'état déjà avancé et son message remplacerait le premier).
				RigidBodyState stepped = copy(probe.previous);
				helper.assertTrue(probe.oneStep.step(stepped, model, input, dampeners, ship.getCenterOfMass(), ship.getBoundingRadius(), gravity,
					new PredictedFlight.Contacts(probe.oneStepBody, () -> new LevelCollisionWorld(level)), settings, ShipPhysics.TICK_SECONDS),
					"pas gelé");
				if (probe.accumulated == null) {
					probe.accumulated = copy(ship);
				} else {
					probe.chainedBody.setStorage(ship.getStorage());
					probe.chained.setGearsTouching(probe.previousGears);
					probe.chained.step(probe.accumulated, model, input, dampeners, ship.getCenterOfMass(), ship.getBoundingRadius(), gravity,
						new PredictedFlight.Contacts(probe.chainedBody, () -> new LevelCollisionWorld(level)), settings, ShipPhysics.TICK_SECONDS);
				}
				RigidBodyState server = copy(ship);
				double scale = 8.0 * Math.ulp(Math.max(Math.abs(server.position.x), Math.max(Math.abs(server.position.y), Math.abs(server.position.z))));
				double oneStep = stepped.position.distance(server.position) + angle(stepped, server);
				double chained = probe.accumulated.position.distance(server.position) + angle(probe.accumulated, server);
				probe.worstOneStep = Math.max(probe.worstOneStep, oneStep);
				probe.worstChained = Math.max(probe.worstChained, chained);
				probe.worstVelocity = Math.max(probe.worstVelocity, stepped.velocity.distance(server.velocity)
					+ stepped.angularVelocity.distance(server.angularVelocity));
				probe.maxSpeed = Math.max(probe.maxSpeed, server.velocity.length());
				probe.compared++;
				helper.assertTrue(oneStep <= 1.0e-9 + scale, "écart d'un tick prédiction/serveur : " + oneStep + " (tick " + probe.compared + ")");
				// Effets de poussée (THRUSTER_EFFECTS_DESIGN, critère 4) : commande prédite = commande de la pose du serveur (quantifiée ;
				// l'écart de 1e-9 ne peut déplacer qu'un arrondi à la limite d'un pas).
				com.spacecraft.ship.control.ShipThrust thrust = ship.control().thrustAt(level.getGameTime());
				helper.assertTrue(thrust != null, "poussée absente de la pose d'un vaisseau piloté");
				double[] predictedThrottle = probe.oneStep.throttle(new double[6]);
				for (int d = 0; d < 6; d++) {
					int predicted = com.spacecraft.ship.control.ShipThrust.quantizeThrottle(predictedThrottle[d]);
					helper.assertTrue(Math.abs(predicted - thrust.throttle(d)) <= 1, "commande prédite " + predicted + " ≠ serveur " + thrust.throttle(d)
						+ " (direction " + d + ", tick " + probe.compared + ")");
				}
				helper.assertTrue(chained <= 1.0e-9 + scale, "dérive de la prédiction enchaînée : " + chained + " (tick " + probe.compared + ")");
			}
			probe.previous = copy(ship);
			probe.previousGears = ship.getCollisionBody().gearsTouching();
			if (probe.withPhysics >= FLIGHT_TICKS) {
				return;
			}
			// Entrée du tick suivant (reçue entre deux ticks, comme d'un client) : monter, tourner au hasard, bascules rares.
			seq[0]++;
			PilotInput input = new PilotInput(random.nextInt(3) - 1, 1.0F, random.nextInt(3) - 1, (float) random.nextGaussian() * 0.5F,
				(float) random.nextGaussian() * 0.5F, random.nextInt(3) - 1);
			int flags = random.nextInt(20) == 0 ? PilotInputPayload.FLAG_TOGGLE_DAMPENERS : 0;
			ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), input, flags, seq[0]));
		});
		boolean[] cleaned = {false};
		Runnable release = () -> {
			if (!cleaned[0]) {
				cleaned[0] = true;
				cleanUp(helper, pilot, ship);
			}
		};
		// Délai écoulé sans vol complet : ni pilote fictif ni vaisseau occupé ne restent dans le monde.
		helper.runBeforeTestEnd(release);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(probe.withPhysics >= FLIGHT_TICKS, "ticks de physique : " + probe.withPhysics + " sur "
				+ FLIGHT_TICKS + " (sans physique : " + probe.withoutPhysics + ", vaisseau retiré : " + ship.isRemoved() + ")"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(probe.compared >= 50, "ticks comparés : " + probe.compared + " (au contact : " + probe.withContacts
						+ ", sans physique : " + probe.withoutPhysics + ")");
					helper.assertTrue(probe.maxSpeed > 5.0, "le vaisseau doit avoir volé : " + probe.maxSpeed + " m/s");
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPrediction] parité du modèle de vol sur %d ticks (jusqu'à %.1f m/s ; %d "
						+ "tick(s) au contact écartés, %d sans physique) : écart d'un tick %.3e, enchaîné %.3e, vitesses %.3e", probe.compared,
						probe.maxSpeed, probe.withContacts, probe.withoutPhysics, probe.worstOneStep, probe.worstChained, probe.worstVelocity));
				} finally {
					release.run();
				}
			})
			.thenSucceed();
	}

	private static double angle(RigidBodyState a, RigidBodyState b) {
		Quaterniond delta = new Quaterniond(a.rotation).mul(new Quaterniond(b.rotation).conjugate());
		return 2.0 * Math.atan2(Math.sqrt(delta.x * delta.x + delta.y * delta.y + delta.z * delta.z), Math.abs(delta.w));
	}

	/**
	 * E5 : pilote à bord d'un vaisseau à 30 m/s. Une interaction annoncée au tick serveur courant estimé (ce qu'envoie un client
	 * qui prédit : la pose prédite est en avance sur les instantanés) est acceptée, le serveur bornant ce tick à « maintenant » :
	 * l'œil serveur du pilote et la pose courante concordent. Annoncée 6 ticks en arrière (tête de lecture d'une interpolation),
	 * la même interaction est refusée : à 30 m/s, la pose de ce tick-là place l'œil à 9 blocs.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 40)
	public void pilotInteractionAtSpeedAccepted(GameTestHelper helper) {
		for (int x = 1; x <= 6; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		// Poste de 6 cases tourné vers l'est, entier sur le pont (x 1 à 3) : en x = 0, sa masse arrière frotterait contre le mur de
		// barrières de la zone pendant la montée. La trappe garde ses 3 cases d'écart avec le siège.
		Cockpits.place(helper, new BlockPos(2, 2, 3), Direction.EAST);
		helper.setBlock(new BlockPos(5, 2, 3), Blocks.OAK_TRAPDOOR.defaultBlockState());
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos cockpit = ship.seats().firstCockpit();
		BlockPos trapdoor = cockpit.offset(3, 0, 0);
		helper.assertTrue(ship.getBlockState(trapdoor).getBlock() == Blocks.OAK_TRAPDOOR, "trappe à bord : " + ship.getBlockState(trapdoor));
		ServerPlayer pilot = ShipAttachGameTests.survivalPlayer(helper);
		helper.assertTrue(ship.trySeat(pilot, cockpit) == InteractionResult.SUCCESS, "le pilote doit s'asseoir");
		ship.setVelocity(new Vector3d(0.0, 30.0, 0.0));
		helper.runAfterDelay(10, () -> {
			try {
				long now = ship.level().getGameTime();
				Vec3 hit = Vec3.atCenterOf(trapdoor).add(0.0, 0.5, 0.0);
				// Client qui prédit : tick serveur estimé, en avance sur « maintenant » (borné par le serveur).
				ShipInteractionService.handle(pilot, new ShipInteractPayload(ship.getId(), now + 5.0, trapdoor, Direction.UP, hit,
					InteractionHand.MAIN_HAND, ShipInteractPayload.Action.USE));
				boolean openedNow = ship.getBlockState(trapdoor).getValue(TrapDoorBlock.OPEN);
				// Ancienne tête de lecture (interpolation, 6 ticks de retard) : refusée à 30 m/s.
				ShipInteractionService.handle(pilot, new ShipInteractPayload(ship.getId(), now - 6.0, trapdoor, Direction.UP, hit,
					InteractionHand.MAIN_HAND, ShipInteractPayload.Action.USE));
				boolean stillOpen = ship.getBlockState(trapdoor).getValue(TrapDoorBlock.OPEN);
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPrediction] interaction du pilote à %.0f m/s : tick estimé accepté = %s, "
					+ "tick d'interpolation (−6) refusé = %s", ship.getVelocity().length(), openedNow, stillOpen));
				helper.assertTrue(ship.getVelocity().length() > 29.0, "vaisseau à 30 m/s : " + ship.getVelocity());
				helper.assertTrue(openedNow, "interaction du pilote au tick estimé refusée");
				helper.assertTrue(stillOpen, "interaction annoncée 6 ticks en arrière acceptée à 30 m/s (portée non vérifiée ?)");
			} finally {
				cleanUp(helper, pilot, ship);
			}
			helper.succeed();
		});
	}
}
