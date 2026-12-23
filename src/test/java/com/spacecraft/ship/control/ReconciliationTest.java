package com.spacecraft.ship.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import java.util.ArrayDeque;
import java.util.function.IntFunction;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * P8, lot E (critère E3) : prédicteur client ({@link PilotPredictor}) contre un serveur simulé (file d'entrées
 * {@link ShipControlState}, même modèle de vol), avec une latence artificielle dans chaque sens : convergence et aucune
 * correction en régime établi, écart lissé sous 0,01 bloc en 0,3 s après une perturbation, recalage au-delà de 2 blocs,
 * sommeil, gigue (file affamée), coupure au-delà de 12 entrées non confirmées.
 */
class ReconciliationTest {
	@org.junit.jupiter.api.BeforeAll
	static void bootstrap() {
		net.minecraft.SharedConstants.tryDetectVersion();
		net.minecraft.server.Bootstrap.bootStrap();
	}

	private static final double DT = ShipPhysics.TICK_SECONDS;
	private static final ShipPhysics.Settings SETTINGS = new ShipPhysics.Settings(100.0, Math.PI, 0.0, 0.0);
	private static final PredictedFlight.GravitySource GRAVITY = (x, y, z, dest) -> dest.set(0.0, -9.81, 0.0);
	private static final FlightModel MODEL = PredictedFlightParityTest.model(ShapeOrientation.NORTH_UP,
		FlightModel.ACTIVE | FlightModel.DAMPENERS);
	private static final int PILOT = 7;

	/** Un pas du modèle de vol (sans contact) : le même pour le client et le serveur simulé. */
	private static final class Flight implements PilotPredictor.Stepper {
		final PredictedFlight flight = new PredictedFlight();

		@Override
		public boolean step(RigidBodyState state, PilotInput input, boolean dampeners) {
			return flight.step(state, MODEL, input, dampeners, MODEL.centerOfMass(), 6.5, GRAVITY, null, SETTINGS, DT);
		}
	}

	private record InFlight<T>(long arrival, T value) {
	}

	/** Client et serveur en pas de temps communs, latences fixes (ticks) dans chaque sens, gigue facultative à l'aller. */
	private static final class Harness {
		final int up;
		final int down;
		final ShipControlState control = new ShipControlState();
		final RigidBodyState server = new RigidBodyState();
		final Flight serverFlight = new Flight();
		boolean serverAsleep;
		final PilotPredictor predictor = new PilotPredictor();
		final Flight clientFlight = new Flight();
		final ArrayDeque<InFlight<int[]>> toServer = new ArrayDeque<>();
		final ArrayDeque<InFlight<PilotPredictor.Reference>> toClient = new ArrayDeque<>();
		final ArrayDeque<PilotInput> inputs = new ArrayDeque<>();
		IntFunction<Integer> jitter = tick -> 0;
		/** Centre de masse local auquel le serveur exprime son état (déplacé par une scission ou une fusion, lot G). */
		final Vector3d serverCenter = new Vector3d(MODEL.centerOfMass());
		long tick;
		long lastArrival;
		int seq;
		int maxReplay = 12;
		PilotPredictor.Outcome lastOutcome;

		Harness(int up, int down) {
			this.up = up;
			this.down = down;
			server.position.set(100.0, 120.0, -50.0);
		}

		/** Un tick : le client note et envoie son entrée, le serveur consomme et répond, le client se met à jour. */
		void tick(PilotInput input, int flags) {
			tick++;
			seq++;
			predictor.record(seq, input, flags);
			inputs.addLast(input);
			// Ordre conservé (TCP) : un paquet retardé retient ceux qui le suivent.
			long arrival = Math.max(lastArrival, tick + up + jitter.apply((int) tick));
			lastArrival = arrival;
			toServer.addLast(new InFlight<>(arrival, new int[] {seq, flags, inputs.size() - 1}));
			serverTick();
			while (!toClient.isEmpty() && toClient.peekFirst().arrival() <= tick) {
				predictor.offer(toClient.removeFirst().value());
			}
			lastOutcome = predictor.update(clientFlight, maxReplay, DT, 0.1);
		}

		private void serverTick() {
			// Paquets arrivés (dans l'ordre d'arrivée, la gigue peut en regrouper).
			java.util.List<InFlight<int[]>> arrived = new java.util.ArrayList<>();
			toServer.removeIf(packet -> {
				if (packet.arrival() <= tick) {
					arrived.add(packet);
					return true;
				}
				return false;
			});
			for (InFlight<int[]> packet : arrived) {
				PilotInput input = inputs.stream().skip(packet.value()[2]).findFirst().orElseThrow();
				control.offer(PILOT, packet.value()[0], input, packet.value()[1], tick);
			}
			ShipControlState.Consumed consumed = control.consume(tick);
			if (consumed != null) {
				if ((consumed.flags() & PilotInputPayload.FLAG_TOGGLE_DAMPENERS) != 0) {
					control.setDampeners(!control.dampeners());
				}
				if ((consumed.flags() & PilotInputPayload.FLAG_TOGGLE_DAMPENERS) != 0 || !consumed.input().isZero()) {
					serverAsleep = false;
				}
			}
			if (!serverAsleep) {
				serverFlight.step(server, control.inputAt(tick), control.dampeners());
			}
			int flags = (control.dampeners() ? ShipPosePayload.DAMPENERS : 0) | (serverAsleep ? ShipPosePayload.ASLEEP : 0);
			toClient.addLast(new InFlight<>(tick + down, PilotPredictor.Reference.of(tick, control.ackAt(tick), flags, server.position,
				server.rotation, server.velocity, server.angularVelocity, new Vector3d(serverCenter))));
		}

		/** Le serveur redécrit son corps depuis un autre centre de masse local (blocs retirés ou ajoutés), sans le déplacer. */
		void shiftServerCenter(Vector3d localShift) {
			Vector3d lever = server.rotation.transform(new Vector3d(localShift));
			server.position.add(lever);
			server.velocity.add(new Vector3d(server.angularVelocity).cross(lever));
			serverCenter.add(localShift);
		}

		/** Position monde affichée du point local {@code local} (pose affichée du prédicteur). */
		Vector3d shownPoint(Vector3d local) {
			Vector3d center = new Vector3d(predictor.centerOfMass());
			Vector3d offset = new Vector3d(local).sub(center);
			predictor.displayRotation(new org.joml.Quaterniond()).transform(offset);
			return predictor.displayPosition(new Vector3d()).add(offset);
		}
	}

	@Test
	void centerOfMassShiftIsNeitherACorrectionNorAJump() {
		// P8, lot G : scission ou fusion du vaisseau piloté. Le serveur exprime son état au nouveau centre de masse ; sans
		// recentrage, le prédicteur prenait l'écart des deux centres pour une erreur (vaisseau affiché qui glisse, amorti en 0,1 s).
		// Deux parties identiques, l'une avec le changement de centre : la pose affichée d'un point du vaisseau doit être la même.
		Harness shifted = new Harness(3, 3);
		Harness reference = new Harness(3, 3);
		for (Harness harness : new Harness[] {shifted, reference}) {
			harness.server.rotation.rotationYXZ(0.7, 0.2, -0.3);
		}
		PilotInput thrust = new PilotInput(0.3F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);
		Vector3d local = new Vector3d(4.0, -2.0, 7.0);
		double worst = 0.0;
		for (int i = 0; i < 80; i++) {
			if (i == 45) {
				shifted.shiftServerCenter(new Vector3d(-1.25, 0.5, 2.0));
			}
			shifted.tick(thrust, 0);
			reference.tick(thrust, 0);
			if (i > 10) {
				worst = Math.max(worst, shifted.shownPoint(local).distance(reference.shownPoint(local)));
			}
		}
		PilotPredictor predictor = shifted.predictor;
		assertEquals(PilotPredictor.Outcome.READY, shifted.lastOutcome);
		assertEquals(1, predictor.recenters(), "un recentrage");
		assertEquals(reference.predictor.corrections(), predictor.corrections(), "aucune correction de plus");
		assertEquals(reference.predictor.rebases(), predictor.rebases(), "aucun rebasage de plus");
		assertTrue(new Vector3d(predictor.centerOfMass()).distance(shifted.serverCenter) < 1.0e-12);
		assertTrue(worst < 1.0e-9, "point affiché identique avec ou sans changement de centre : écart " + worst);
	}

	private static PilotInput forward() {
		return new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.4F, 0.0F);
	}

	@Test
	void convergesWithoutCorrectionsUnderLatency() {
		// Latence de 6 ticks (3 + 3, aller-retour de 300 ms) : la prédiction reproduit le serveur, aucune correction.
		Harness harness = new Harness(3, 3);
		for (int i = 0; i < 200; i++) {
			int flags = i == 60 || i == 61 || i == 130 ? PilotInputPayload.FLAG_TOGGLE_DAMPENERS : 0;
			harness.tick(i % 50 < 30 ? forward() : PilotInput.ZERO, flags);
		}
		PilotPredictor predictor = harness.predictor;
		assertEquals(PilotPredictor.Outcome.READY, harness.lastOutcome);
		assertEquals(1, predictor.rebases(), "un seul rebasage (le premier), puis des confirmations");
		assertEquals(0, predictor.corrections());
		assertTrue(predictor.confirmations() > 180, "confirmations : " + predictor.confirmations());
		assertTrue(predictor.maxConfirmationError() < 1.0e-12, "écart prédiction/serveur : " + predictor.maxConfirmationError());
		assertTrue(predictor.unacknowledged() >= 6 && predictor.unacknowledged() <= 8, "entrées non confirmées : " + predictor.unacknowledged());
		assertEquals(predictor.newestSeq() - predictor.unacknowledged(), predictor.referenceAck());
		System.out.printf("[Reconciliation] latence 3+3 : %d confirmations, écart maximal %.3e, %d entrées en vol%n",
			predictor.confirmations(), predictor.maxConfirmationError(), predictor.unacknowledged());
	}

	@Test
	void perturbationIsSmoothedWithinThreeTenthsOfASecond() {
		Harness harness = new Harness(3, 3);
		for (int i = 0; i < 60; i++) {
			harness.tick(forward(), 0);
		}
		// Choc côté serveur (impulsion latérale) : la prédiction l'apprend avec la pose, rebase et lisse l'écart.
		harness.server.velocity.add(0.6, 0.0, 0.0);
		int correctionsBefore = harness.predictor.corrections();
		double peak = 0.0;
		int peakTick = -1;
		int ticksToSettle = -1;
		for (int i = 0; i < 40; i++) {
			harness.tick(forward(), 0);
			double offset = harness.predictor.offsetDistance();
			if (offset > peak) {
				peak = offset;
				peakTick = i;
				ticksToSettle = -1;
			} else if (peak > 0.0 && offset < 0.01 && ticksToSettle < 0) {
				// Ticks depuis l'apparition de la correction (le premier tick compte : l'écart y est déjà amorti une fois).
				ticksToSettle = i - peakTick + 1;
			}
		}
		PilotPredictor predictor = harness.predictor;
		assertTrue(predictor.corrections() > correctionsBefore, "la perturbation doit donner une correction");
		double rebaseError = predictor.lastRebaseError();
		assertTrue(rebaseError > 0.05 && rebaseError < 0.2, "écart de correction : " + rebaseError);
		assertEquals(0, predictor.snaps());
		assertTrue(predictor.offsetDistance() < 1.0e-6, "écart résiduel : " + predictor.offsetDistance());
		// Une seule correction : les poses suivantes confirment de nouveau (pas de corrections en boucle).
		assertEquals(correctionsBefore + 1, predictor.corrections(), "corrections après la perturbation");
		System.out.printf("[Reconciliation] perturbation : écart %.3f bloc, lissé sous 0,01 en %d tick(s) ; pas visible maximal %.3f%n",
			rebaseError, ticksToSettle, predictor.maxVisibleCorrection());
		assertTrue(ticksToSettle >= 0 && ticksToSettle <= 6, "écart lissé sous 0,01 bloc en 0,3 s : " + ticksToSettle + " ticks");
	}

	@Test
	void largeErrorSnaps() {
		Harness harness = new Harness(2, 2);
		for (int i = 0; i < 30; i++) {
			harness.tick(forward(), 0);
		}
		// Téléportation de 3 blocs côté serveur : recalage immédiat, sans lissage.
		harness.server.position.add(3.0, 0.0, 0.0);
		for (int i = 0; i < 10; i++) {
			harness.tick(forward(), 0);
		}
		assertEquals(1, harness.predictor.snaps());
		assertTrue(harness.predictor.offsetDistance() < 1.0e-9, "aucun écart lissé après un recalage");
		Vector3d display = harness.predictor.displayPosition(new Vector3d());
		assertTrue(display.distance(harness.predictor.predicted().position) < 1.0e-9);
	}

	@Test
	void asleepShipDoesNotMoveUntilACommand() {
		Harness harness = new Harness(2, 2);
		harness.serverAsleep = true;
		harness.control.setDampeners(true);
		for (int i = 0; i < 20; i++) {
			harness.tick(PilotInput.ZERO, 0);
		}
		Vector3d rest = new Vector3d(harness.predictor.predicted().position);
		assertTrue(rest.distance(harness.server.position) < 1.0e-12, "endormi : la prédiction reste à la pose du serveur");
		harness.tick(forward(), 0);
		assertTrue(harness.predictor.predicted().position.distance(rest) > 1.0e-4, "la première commande réveille le vaisseau prédit");
		for (int i = 0; i < 20; i++) {
			harness.tick(forward(), 0);
		}
		assertEquals(0, harness.predictor.corrections(), "réveil prédit comme le serveur");
	}

	@Test
	void starvedQueueCorrectsOnceThenTheBufferAbsorbsTheJitter() {
		// Gigue (ordre conservé, comme TCP) : pendant 100 ticks, un paquet sur 25 arrive 2 ticks en retard et retient les suivants ;
		// la file du serveur se vide (l'entrée précédente est reprise), puis garde de l'avance : elle absorbe les retards suivants.
		Harness harness = new Harness(2, 2);
		harness.jitter = tick -> tick <= 100 && tick % 25 == 0 ? 2 : 0;
		for (int i = 0; i < 100; i++) {
			harness.tick(i % 40 < 25 ? forward() : PilotInput.ZERO, 0);
		}
		PilotPredictor predictor = harness.predictor;
		int correctionsDuringJitter = predictor.corrections();
		int queued = harness.control.pendingInputs();
		for (int i = 0; i < 100; i++) {
			harness.tick(i % 40 < 25 ? forward() : PilotInput.ZERO, 0);
		}
		System.out.printf("[Reconciliation] gigue : %d corrections pendant la gigue, %d après, %d recalage(s), écart de rebasage maximal "
			+ "%.3f bloc, file du serveur : %d entrée(s) d'avance, %d confirmations sur 200 ticks%n", correctionsDuringJitter,
			predictor.corrections() - correctionsDuringJitter, predictor.snaps(), predictor.maxRebaseError(), queued,
			predictor.confirmations());
		assertEquals(0, predictor.snaps());
		// La file affamée une fois, chaque tick repris est une correction ; la file garde ensuite assez d'avance pour ne plus s'affamer.
		assertTrue(correctionsDuringJitter >= 1 && correctionsDuringJitter <= 4, "corrections pendant la gigue : " + correctionsDuringJitter);
		assertTrue(queued >= 1, "la file du serveur garde de l'avance après la gigue : " + queued);
		assertEquals(correctionsDuringJitter, predictor.corrections(), "aucune correction sans gigue (pas de corrections en boucle)");
		assertTrue(predictor.confirmations() > 170, "confirmations : " + predictor.confirmations());
	}

	/**
	 * Véhicule à roues (WHEELS_DESIGN, lot R3) : serveur recopié ({@link WheeledFixture.ServerVehicle}, file d'entrées, bascules à la
	 * consommation, braquage avancé au pré-tick) et prédicteur client, latences fixes ; braquage de la pose quantifié comme sur le fil
	 * ({@code short}).
	 */
	private static final class WheeledHarness {
		final int up;
		final int down;
		final WheeledFixture fixture = new WheeledFixture();
		final FlightModel model = fixture.model(FlightModel.ACTIVE | FlightModel.DAMPENERS, 1.0);
		final WheeledFixture.ServerVehicle server = fixture.new ServerVehicle(model);
		final ShipControlState control = new ShipControlState();
		final PilotPredictor predictor = new PilotPredictor();
		final WheeledFixture.Predicted client = fixture.new Predicted(model);
		final ArrayDeque<InFlight<Object[]>> toServer = new ArrayDeque<>();
		final ArrayDeque<InFlight<Object[]>> toClient = new ArrayDeque<>();
		long tick;
		int seq;
		PilotPredictor.Outcome lastOutcome;
		boolean sendWarmStarts = true;

		WheeledHarness(int up, int down) {
			this.up = up;
			this.down = down;
			// Véhicule posé et reposé sur ses roues avant le début de la session (démarrage à chaud du serveur déjà établi).
			fixture.place(server.state, 0.0, 0.6, 0.0);
			for (int i = 0; i < 60; i++) {
				server.consume(PilotInput.ZERO, 0);
				server.simulate();
			}
		}

		void tick(PilotInput input, int flags) {
			tick++;
			seq++;
			predictor.record(seq, input, flags);
			toServer.addLast(new InFlight<>(tick + up, new Object[] {seq, input, flags}));
			while (!toServer.isEmpty() && toServer.peekFirst().arrival() <= tick) {
				Object[] packet = toServer.removeFirst().value();
				control.offer(PILOT, (Integer) packet[0], ((PilotInput) packet[1]).sanitized(), (Integer) packet[2], tick);
			}
			ShipControlState.Consumed consumed = control.consume(tick);
			server.consume(control.inputAt(tick), consumed == null ? 0 : consumed.flags());
			server.simulate();
			int poseFlags = server.dampeners ? ShipPosePayload.DAMPENERS : 0;
			double wireSteer = Math.round(server.steer * 32767.0) / 32767.0;
			PilotPredictor.Reference reference = PilotPredictor.Reference.of(tick, control.ackAt(tick), poseFlags, server.state.position,
				server.state.rotation, server.state.velocity, server.state.angularVelocity, fixture.centerOfMass).withWheels(server.handbrake,
				wireSteer);
			// Modèle de vol du même tick (roues au sol en fin de tick), arrivé avec la pose comme le renvoi sur changement de drapeau.
			FlightModel tickModel = fixture.model(FlightModel.ACTIVE | (server.dampeners ? FlightModel.DAMPENERS : 0)
				| (server.collision.wheelsTouching() ? FlightModel.WHEELS_TOUCHING : 0), 1.0);
			// Démarrage à chaud des roues de ce tick (ShipWheelWarmStartPayload), arrivé avec la pose ; facultatif (mesure du repli).
			double[][] warm = sendWarmStarts ? new double[][] {server.collision.wheels().warmStart(), {server.collision.previousStep()}} : null;
			toClient.addLast(new InFlight<>(tick + down, new Object[] {reference, tickModel, warm}));
			while (!toClient.isEmpty() && toClient.peekFirst().arrival() <= tick) {
				Object[] packet = toClient.removeFirst().value();
				predictor.offer((PilotPredictor.Reference) packet[0]);
				client.model = (FlightModel) packet[1];
				if (packet[2] != null) {
					client.serverWarmStarts.put(((PilotPredictor.Reference) packet[0]).tick(), (double[][]) packet[2]);
				}
			}
			lastOutcome = predictor.update(client, 12, DT, 0.1);
		}
	}

	/** Scénario de conduite du véhicule à roues ; renvoie le braquage global prédit maximal et si le frein à main a été prédit. */
	private static double[] drive(WheeledHarness harness) {
		double maxSteer = 0.0;
		boolean handbrakeSeen = false;
		for (int tick = 0; tick < 300; tick++) {
			harness.tick(PredictedFlightParityTest.drivingInput(tick), PredictedFlightParityTest.drivingFlags(tick));
			maxSteer = Math.max(maxSteer, Math.abs(harness.predictor.steer()));
			handbrakeSeen |= harness.predictor.handbrake();
		}
		return new double[] {maxSteer, handbrakeSeen ? 1.0 : 0.0};
	}

	@Test
	void wheeledVehicleConvergesWithoutCorrections() {
		// Latence 4 + 4 : ligne droite, virage (braquage global prédit), dalles, roue libre, freinage, frein à main, recul en braquant.
		// Avec le démarrage à chaud des roues du serveur (ShipWheelWarmStartPayload), le premier rebasage remet le jeu de roues prédit sur
		// celui du serveur : la prédiction le suit ensuite exactement, plus aucun rebasage.
		WheeledHarness harness = new WheeledHarness(4, 4);
		double[] seen = drive(harness);
		PilotPredictor predictor = harness.predictor;
		System.out.printf("[Reconciliation] véhicule à roues, latence 4+4 : %d confirmations, %d rebasage(s), %d correction(s), %d recalage(s), "
			+ "écart maximal %.3e, pas visible maximal %.3e bloc, |s| ≤ %.2f%n", predictor.confirmations(), predictor.rebases(),
			predictor.corrections(), predictor.snaps(), predictor.maxConfirmationError(), predictor.maxVisibleCorrection(), seen[0]);
		assertEquals(PilotPredictor.Outcome.READY, harness.lastOutcome);
		assertEquals(1, predictor.rebases(), "un seul rebasage (le premier), puis des confirmations");
		assertEquals(0, predictor.corrections());
		assertEquals(0, predictor.snaps(), "aucun recalage");
		assertTrue(predictor.maxConfirmationError() < 1.0e-9, "écart prédiction/serveur : " + predictor.maxConfirmationError());
		assertTrue(predictor.confirmations() > 280, "confirmations : " + predictor.confirmations());
		assertTrue(seen[0] > 0.9, "braquage prédit : " + seen[0]);
		assertTrue(seen[1] > 0.0, "frein à main prédit à l'appui");
		assertEquals(harness.server.handbrake, predictor.handbrake());
	}

	@Test
	void wheeledVehicleWithoutServerWarmStartStaysWithinA12() {
		// Repli (démarrage à chaud du serveur absent : paquet perdu) : le rejeu repart du démarrage à chaud gardé avec l'entrée accusée.
		// Le jeu prédit garde la mémoire de son départ à zéro (Gauss-Seidel à 8 itérations) : rebasages invisibles d'environ 1e-4 bloc,
		// une correction au départ, toujours dans le critère A12 (au plus 5 corrections, saut visible sous 0,05 bloc).
		WheeledHarness harness = new WheeledHarness(4, 4);
		harness.sendWarmStarts = false;
		drive(harness);
		PilotPredictor predictor = harness.predictor;
		System.out.printf("[Reconciliation] véhicule à roues sans démarrage à chaud du serveur : %d confirmations, %d rebasage(s), %d correction(s), "
			+ "écart maximal %.3e, pas visible maximal %.3e bloc%n", predictor.confirmations(), predictor.rebases(), predictor.corrections(),
			predictor.maxConfirmationError(), predictor.maxVisibleCorrection());
		assertEquals(0, predictor.snaps(), "aucun recalage");
		assertTrue(predictor.corrections() <= 5, "corrections : " + predictor.corrections());
		assertTrue(predictor.maxVisibleCorrection() <= 0.05, "saut visible : " + predictor.maxVisibleCorrection());
	}

	@Test
	void handbrakeAndSteerAreRebasedFromThePose() {
		// Le frein à main serré côté serveur sans entrée du pilote (action de grille) : la pose le porte, la prédiction rebase sur lui.
		WheeledHarness harness = new WheeledHarness(2, 2);
		for (int i = 0; i < 20; i++) {
			harness.tick(new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F), 0);
		}
		harness.server.handbrake = true;
		for (int i = 0; i < 20; i++) {
			harness.tick(new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F), 0);
		}
		assertTrue(harness.predictor.handbrake(), "frein à main repris de la pose");
		assertTrue(harness.server.state.velocity.length() < 2.0, "le véhicule freine : " + harness.server.state.velocity.length());
		assertTrue(harness.predictor.predicted().position.distance(harness.server.state.position) < 0.5);
	}

	@Test
	void tooManyUnacknowledgedInputsCutThePrediction() {
		Harness harness = new Harness(8, 8);
		for (int i = 0; i < 40; i++) {
			harness.tick(forward(), 0);
		}
		assertEquals(PilotPredictor.Outcome.TOO_MANY_UNACKED, harness.lastOutcome, "aller-retour de 16 ticks > 12");
		harness.maxReplay = 20;
		for (int i = 0; i < 5; i++) {
			harness.tick(forward(), 0);
		}
		assertEquals(PilotPredictor.Outcome.READY, harness.lastOutcome, "reprise par un rebasage complet");
	}
}
