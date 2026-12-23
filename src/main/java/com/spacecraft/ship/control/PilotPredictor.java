package com.spacecraft.ship.control;

import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.ship.physics.RigidBodyState;
import java.util.ArrayDeque;
import java.util.Iterator;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Prédiction du vaisseau piloté (P8_DESIGN §8.3, lot E), logique pure commune au client et aux tests : historique des entrées
 * numérotées envoyées, état prédit « maintenant » (après la dernière entrée), réconciliation avec les poses du serveur et
 * écart visuel lissé. Le pas du modèle est fourni par l'appelant ({@link Stepper}, un tick de {@link PredictedFlight}).
 *
 * <p>À chaque tick client : l'appelant note l'entrée du tick ({@link #record}), donne la dernière pose reçue ({@link #offer}),
 * puis {@link #update} :
 * <ol>
 *   <li>pose serveur nouvelle (tick T, accusé S) : si l'état prédit après l'entrée S la confirme (aux tolérances près : les
 *       poses arrivent en float), rien à faire ; sinon <b>rebasage</b> : état ← pose, rejeu des entrées S+1… déjà appliquées ;
 *       l'écart entre l'ancien état prédit et le nouveau s'ajoute à l'écart affiché, qui garde l'image continue ;</li>
 *   <li>les entrées nouvelles sont appliquées (une par tick client) ;</li>
 *   <li>l'écart affiché décroît en {@code exp(−dt/τ)} ; au-delà de {@link #SNAP_DISTANCE} ou {@link #SNAP_ANGLE}, recalage
 *       immédiat.</li>
 * </ol>
 * Au-delà de {@code maxReplay} entrées non confirmées, la prédiction n'est plus fiable ({@link Outcome#TOO_MANY_UNACKED}) :
 * l'appelant revient à l'interpolation, puis la reprend par un rebasage complet.
 *
 * <p>Sommeil : le serveur ne simule pas un vaisseau endormi tant qu'aucune commande ne le réveille (entrée non nulle ou bascule
 * des amortisseurs). Depuis une pose endormie, les entrées nulles ne font donc pas avancer le modèle.
 *
 * <p>Roues (WHEELS_DESIGN, lot R3) : le frein à main ({@code FLAG_TOGGLE_HANDBRAKE}, basculé à l'application de l'entrée comme les
 * amortisseurs, et réveil) et le braquage global {@code s} (avancé à chaque entrée, même endormi, par
 * {@link Stepper#advanceSteer}, comme {@code WheelService#advanceSteer} au pré-tick du serveur) sont prédits ; la pose v3 les porte
 * (départ exact du rejeu), la confirmation les compare ({@code s} à {@link #STEER_TOLERANCE} près).
 */
public final class PilotPredictor {
	/** Entrées gardées au plus (environ 3 s). */
	public static final int MAX_HISTORY = 64;
	/** Une pose confirme la prédiction sous ces écarts (position en blocs, rotation en rad, vitesses en m/s et rad/s). */
	public static final double POSITION_TOLERANCE = 1.0e-4;
	public static final double ROTATION_TOLERANCE = 1.0e-5;
	public static final double VELOCITY_TOLERANCE = 1.0e-3;
	public static final double ANGULAR_TOLERANCE = 1.0e-4;
	/** Braquage global des roues : écart toléré à la confirmation (le fil le quantifie au 1/32 767). */
	public static final double STEER_TOLERANCE = 1.0e-4;
	/** Écart de rebasage au-delà duquel on compte une correction visible (bloc, rad). */
	public static final double CORRECTION_DISTANCE = 1.0e-3;
	public static final double CORRECTION_ANGLE = 1.0e-4;
	/** Recalage immédiat au-delà de cet écart affiché (§8.3). */
	public static final double SNAP_DISTANCE = 2.0;
	public static final double SNAP_ANGLE = Math.toRadians(15.0);

	/**
	 * Pose reçue du serveur : tick serveur, accusé (entrée en vigueur à ce tick), drapeaux de pose et état (copié) ; centre de
	 * masse local auquel l'état est exprimé (null : inconnu, tests), voir {@link #recenter} ; frein à main et braquage global des
	 * roues à ce tick (pose v3, WHEELS_DESIGN lot R3).
	 */
	public record Reference(long tick, int ackSeq, int flags, RigidBodyState state, @Nullable Vector3dc centerOfMass, boolean handbrake,
			double steer) {
		public Reference(long tick, int ackSeq, int flags, RigidBodyState state) {
			this(tick, ackSeq, flags, state, null);
		}

		public Reference(long tick, int ackSeq, int flags, RigidBodyState state, @Nullable Vector3dc centerOfMass) {
			this(tick, ackSeq, flags, state, centerOfMass, false, 0.0);
		}

		/** Même pose avec l'état des roues (frein à main, braquage global). */
		public Reference withWheels(boolean handbrake, double steer) {
			return new Reference(tick, ackSeq, flags, state, centerOfMass, handbrake, steer);
		}

		public static Reference of(long tick, int ackSeq, int flags, Vector3dc position, Quaterniondc rotation, Vector3dc velocity,
				Vector3dc angularVelocity) {
			return of(tick, ackSeq, flags, position, rotation, velocity, angularVelocity, null);
		}

		public static Reference of(long tick, int ackSeq, int flags, Vector3dc position, Quaterniondc rotation, Vector3dc velocity,
				Vector3dc angularVelocity, @Nullable Vector3dc centerOfMass) {
			RigidBodyState state = new RigidBodyState();
			state.position.set(position);
			state.rotation.set(rotation).normalize();
			state.velocity.set(velocity);
			state.angularVelocity.set(angularVelocity);
			return new Reference(tick, ackSeq, flags, state, centerOfMass == null ? null : new Vector3d(centerOfMass));
		}

		boolean has(int flag) {
			return (flags & flag) != 0;
		}
	}

	/** Un tick du modèle de vol sur {@code state} (modifié en place) ; faux si le tick n'a pas pu être simulé (monde absent). */
	@FunctionalInterface
	public interface Stepper {
		boolean step(RigidBodyState state, PilotInput input, boolean dampeners);

		/**
		 * Un tick avec les commandes des roues en vigueur (frein à main, braquage global déjà avancé) ; par défaut sans roue,
		 * comme {@link #step(RigidBodyState, PilotInput, boolean)}.
		 */
		default boolean step(RigidBodyState state, PilotInput input, boolean dampeners, boolean handbrake, double steer) {
			return step(state, input, dampeners);
		}

		/**
		 * Braquage global des roues avancé d'un tick sous l'entrée {@code input} ({@code WheelDrive#steer}, comme le serveur au
		 * pré-tick, même endormi) ; par défaut inchangé (vaisseau sans roue).
		 */
		default double advanceSteer(double steer, PilotInput input) {
			return steer;
		}

		/**
		 * État propre au pas à garder avec l'entrée qui vient d'être prédite (démarrage à chaud des roues, lot R3), ou null : rien à
		 * garder (vaisseau sans roue, comportement d'avant).
		 */
		default @Nullable Object saveState() {
			return null;
		}

		/** Rebasage continu : l'état gardé avec l'entrée accusée ({@link #saveState}) est rétabli avant le rejeu des suivantes. */
		default void restoreState(Object state) {
		}

		/**
		 * Rebasage sur une pose serveur : l'état propre au pas (contact des patins, démarrage à chaud des roues du tick de la pose
		 * s'il a été reçu) repart de celui du serveur. Appelé après {@link #restoreState}.
		 */
		default void rebased(Reference reference) {
		}
	}

	/** Résultat de {@link #update}. */
	public enum Outcome {
		/** État prédit à jour : la pose affichée vient de la prédiction. */
		READY,
		/** Aucune pose serveur accusée encore : rien à prédire. */
		NO_REFERENCE,
		/** Trop d'entrées non confirmées (latence, serveur en retard) : repli sur l'interpolation. */
		TOO_MANY_UNACKED,
		/** Le modèle n'a pas pu avancer (monde indisponible) : repli sur l'interpolation. */
		STEP_FAILED
	}

	private static final class Entry {
		final int seq;
		final PilotInput input;
		final int flags;
		boolean applied;
		final RigidBodyState after = new RigidBodyState();
		boolean dampenersAfter;
		boolean asleepAfter;
		boolean handbrakeAfter;
		double steerAfter;
		/** État propre au pas après cette entrée ({@link Stepper#saveState}), ou null. */
		@Nullable Object stepState;

		Entry(int seq, PilotInput input, int flags) {
			this.seq = seq;
			this.input = input;
			this.flags = flags;
		}
	}

	private final ArrayDeque<Entry> history = new ArrayDeque<>();
	private final RigidBodyState predicted = new RigidBodyState();
	private boolean dampeners = true;
	private boolean asleep;
	/** Frein à main et braquage global des roues prédits (WHEELS_DESIGN, lot R3). */
	private boolean handbrake;
	private double steer;
	/** Un rebasage a eu lieu depuis la dernière suspension : l'état prédit est valable. */
	private boolean based;
	private @Nullable Reference pending;
	private long referenceTick = Long.MIN_VALUE;
	private int referenceAck = ShipControlState.NO_ACK;
	private final Vector3d offsetPosition = new Vector3d();
	private final Quaterniond offsetRotation = new Quaterniond();
	private final RigidBodyState scratch = new RigidBodyState();
	/** Centre de masse local auquel les états sont exprimés (celui de la dernière pose traitée), ou null (inconnu). */
	private @Nullable Vector3d center;

	// --- Mesures ------------------------------------------------------------------------------------
	private int rebases;
	private int corrections;
	private int snaps;
	private int confirmations;
	private int comparisons;
	private int starvedReferences;
	private int skippedReferences;
	private double lastConfirmationError;
	private double maxConfirmationError;
	private double sumConfirmationError;
	private double lastRebaseError;
	private double maxRebaseError;
	private int lastReplayed;
	/** Plus grand déplacement visible dû aux corrections en un tick (écart lissé consommé, ou recalage), en bloc. */
	private double maxVisibleCorrection;
	/** Changements de centre de masse absorbés ({@link #recenter}). */
	private int recenters;

	/** Entrée du tick client (numéro croissant), à appliquer au prochain {@link #update}. Un numéro qui n'avance pas est ignoré. */
	public void record(int seq, PilotInput input, int flags) {
		Entry newest = history.peekLast();
		if (newest != null && seq <= newest.seq) {
			return;
		}
		history.addLast(new Entry(seq, input.sanitized(), flags));
		while (history.size() > MAX_HISTORY) {
			history.removeFirst();
		}
	}

	/** Pose reçue du serveur (gardée si elle est plus récente que les précédentes), traitée au prochain {@link #update}. */
	public void offer(Reference reference) {
		long known = pending != null ? pending.tick() : referenceTick;
		if (reference.tick() > known) {
			pending = reference;
		}
	}

	/**
	 * Tick client : pose serveur reçue (confirmation ou rebasage), entrées nouvelles appliquées, écart affiché amorti sur
	 * {@code dt} secondes avec la constante {@code smoothingSeconds}.
	 */
	public Outcome update(Stepper stepper, int maxReplay, double dt, double smoothingSeconds) {
		Reference reference = pending;
		pending = null;
		if (reference != null && reference.ackSeq() >= 0) {
			Outcome outcome = accept(reference, stepper, maxReplay);
			if (outcome != Outcome.READY) {
				return outcome;
			}
		}
		if (!based) {
			return Outcome.NO_REFERENCE;
		}
		if (unacknowledged() > maxReplay) {
			suspend();
			return Outcome.TOO_MANY_UNACKED;
		}
		for (Entry entry : history) {
			if (entry.seq > referenceAck && !entry.applied && !apply(entry, stepper)) {
				suspend();
				return Outcome.STEP_FAILED;
			}
		}
		decay(dt, smoothingSeconds);
		return Outcome.READY;
	}

	/**
	 * Pose serveur nouvelle : confirmation de l'état prédit pour son accusé, sinon rebasage ; trop d'entrées à rejouer :
	 * suspension (aucun rebasage inutile).
	 */
	private Outcome accept(Reference reference, Stepper stepper, int maxReplay) {
		Vector3dc referenceCenter = reference.centerOfMass();
		if (referenceCenter != null) {
			if (center != null && based && center.distance(referenceCenter) > 1.0e-9) {
				recenter(center, referenceCenter);
			}
			center = new Vector3d(referenceCenter);
		}
		Entry newest = history.peekLast();
		referenceTick = reference.tick();
		if (newest == null || reference.ackSeq() > newest.seq) {
			// Rien d'envoyé encore, ou accusé d'une entrée inconnue de cette session : on attend la suivante.
			return based ? Outcome.READY : Outcome.NO_REFERENCE;
		}
		// Les entrées antérieures à l'accusé ne servent plus ; l'entrée accusée reste (le serveur peut la reprendre au tick suivant).
		while (!history.isEmpty() && history.peekFirst().seq < reference.ackSeq()) {
			history.removeFirst();
		}
		int pendingCount = 0;
		for (Entry entry : history) {
			if (entry.seq > reference.ackSeq()) {
				pendingCount++;
			}
		}
		if (pendingCount > maxReplay) {
			referenceAck = reference.ackSeq();
			suspend();
			return Outcome.TOO_MANY_UNACKED;
		}
		Entry acked = history.peekFirst() != null && history.peekFirst().seq == reference.ackSeq() ? history.peekFirst() : null;
		if (based && acked != null && acked.applied) {
			double error = acked.after.position.distance(reference.state().position);
			if (reference.ackSeq() == referenceAck) {
				// File du serveur vide à ce tick : il a repris l'entrée précédente (gigue), la pose est en avance d'un tick sur elle.
				starvedReferences++;
			} else if (reference.ackSeq() > referenceAck + 1) {
				// Entrées jetées par le rattrapage du serveur (client en avance).
				skippedReferences++;
			} else {
				// Écart de la prédiction pour une entrée appliquée une fois, comme prévu : l'écart « permanent » du modèle.
				comparisons++;
				lastConfirmationError = error;
				maxConfirmationError = Math.max(maxConfirmationError, error);
				sumConfirmationError += error;
			}
			if (confirms(acked, reference)) {
				confirmations++;
				referenceAck = reference.ackSeq();
				return Outcome.READY;
			}
		}
		return rebase(reference, acked, stepper);
	}

	private static boolean confirms(Entry entry, Reference reference) {
		RigidBodyState server = reference.state();
		return entry.after.position.distance(server.position) <= POSITION_TOLERANCE
			&& angle(entry.after.rotation, server.rotation) <= ROTATION_TOLERANCE
			&& entry.after.velocity.distance(server.velocity) <= VELOCITY_TOLERANCE
			&& entry.after.angularVelocity.distance(server.angularVelocity) <= ANGULAR_TOLERANCE
			&& entry.dampenersAfter == reference.has(ShipPosePayload.DAMPENERS)
			&& entry.asleepAfter == reference.has(ShipPosePayload.ASLEEP)
			&& entry.handbrakeAfter == reference.handbrake()
			&& Math.abs(entry.steerAfter - reference.steer()) <= STEER_TOLERANCE;
	}

	/**
	 * État ← pose serveur, puis rejeu des entrées postérieures à l'accusé déjà appliquées ; l'écart avec l'ancien état prédit
	 * passe dans l'écart affiché (image continue) si une prédiction était en cours.
	 */
	private Outcome rebase(Reference reference, @Nullable Entry acked, Stepper stepper) {
		boolean continuous = based;
		// État du pas gardé avec l'entrée accusée, prédite dans cette prédiction continue : le rejeu repart du démarrage à chaud de ce
		// moment-là et non de celui de la dernière entrée prédite (sinon chaque rejeu s'écarte un peu et en appelle un autre).
		Object accepted = continuous && acked != null && acked.applied ? acked.stepState : null;
		copy(predicted, scratch);
		predicted.position.set(reference.state().position);
		predicted.rotation.set(reference.state().rotation);
		predicted.velocity.set(reference.state().velocity);
		predicted.angularVelocity.set(reference.state().angularVelocity);
		dampeners = reference.has(ShipPosePayload.DAMPENERS);
		asleep = reference.has(ShipPosePayload.ASLEEP);
		handbrake = reference.handbrake();
		steer = reference.steer();
		referenceAck = reference.ackSeq();
		// État du pas gardé d'abord ; le pas peut ensuite le remplacer par celui du serveur pour ce tick s'il l'a (roues).
		if (accepted != null) {
			stepper.restoreState(accepted);
		}
		stepper.rebased(reference);
		if (acked != null) {
			acked.applied = true;
			copy(predicted, acked.after);
			acked.dampenersAfter = dampeners;
			acked.asleepAfter = asleep;
			acked.handbrakeAfter = handbrake;
			acked.steerAfter = steer;
		}
		based = true;
		rebases++;
		int replayed = 0;
		boolean replayedAll = true;
		for (Entry entry : history) {
			if (entry.seq <= referenceAck) {
				continue;
			}
			if (!continuous) {
				// Reprise : tout ce qui suit l'accusé est (re)joué.
				entry.applied = false;
			}
			if (!entry.applied) {
				replayedAll = false;
				continue;
			}
			if (!replayedAll) {
				// Une entrée appliquée après une non appliquée : impossible (appliquées dans l'ordre) ; par sûreté, tout rejouer.
				entry.applied = false;
				continue;
			}
			if (!apply(entry, stepper)) {
				suspend();
				return Outcome.STEP_FAILED;
			}
			replayed++;
		}
		lastReplayed = replayed;
		if (continuous) {
			// Écart = ancien prédit ⊖ nouveau prédit, au même numéro d'entrée.
			Vector3d deltaPosition = new Vector3d(scratch.position).sub(predicted.position);
			Quaterniond deltaRotation = new Quaterniond(scratch.rotation).mul(new Quaterniond(predicted.rotation).conjugate()).normalize();
			double distance = deltaPosition.length();
			double turn = angle(deltaRotation);
			lastRebaseError = distance;
			maxRebaseError = Math.max(maxRebaseError, distance);
			if (distance > CORRECTION_DISTANCE || turn > CORRECTION_ANGLE) {
				corrections++;
			}
			offsetPosition.add(deltaPosition);
			// Affiché = décalage ⊗ prédit : continuité si décalage' = décalage ⊗ (ancien ⊗ nouveau⁻¹), écrit dans le repère monde.
			Quaterniond rotated = new Quaterniond(offsetRotation).mul(deltaRotation).normalize();
			offsetRotation.set(rotated);
			if (offsetPosition.length() > SNAP_DISTANCE || angle(offsetRotation) > SNAP_ANGLE) {
				maxVisibleCorrection = Math.max(maxVisibleCorrection, offsetPosition.length());
				offsetPosition.zero();
				offsetRotation.identity();
				snaps++;
			}
		} else {
			offsetPosition.zero();
			offsetRotation.identity();
		}
		return Outcome.READY;
	}

	/**
	 * Applique une entrée à l'état prédit, dans l'ordre du pré-tick du serveur : bascules des amortisseurs et du frein à main,
	 * réveil, braquage global avancé (même endormi), puis un tick sauf sommeil.
	 */
	private boolean apply(Entry entry, Stepper stepper) {
		boolean toggle = (entry.flags & PilotInputPayload.FLAG_TOGGLE_DAMPENERS) != 0;
		if (toggle) {
			dampeners = !dampeners;
		}
		boolean toggleHandbrake = (entry.flags & PilotInputPayload.FLAG_TOGGLE_HANDBRAKE) != 0;
		if (toggleHandbrake) {
			handbrake = !handbrake;
		}
		if (toggle || toggleHandbrake || !entry.input.isZero()) {
			asleep = false;
		}
		steer = stepper.advanceSteer(steer, entry.input);
		if (!asleep && !stepper.step(predicted, entry.input, dampeners, handbrake, steer)) {
			return false;
		}
		entry.applied = true;
		copy(predicted, entry.after);
		entry.dampenersAfter = dampeners;
		entry.asleepAfter = asleep;
		entry.handbrakeAfter = handbrake;
		entry.steerAfter = steer;
		entry.stepState = stepper.saveState();
		return true;
	}

	private void decay(double dt, double smoothingSeconds) {
		if (offsetPosition.lengthSquared() == 0.0 && offsetRotation.w == 1.0) {
			return;
		}
		double keep = smoothingSeconds > 0.0 ? Math.exp(-dt / smoothingSeconds) : 0.0;
		maxVisibleCorrection = Math.max(maxVisibleCorrection, offsetPosition.length() * (1.0 - keep));
		offsetPosition.mul(keep);
		offsetRotation.set(new Quaterniond().slerp(offsetRotation, keep).normalize());
		if (offsetPosition.length() < 1.0e-9 && angle(offsetRotation) < 1.0e-9) {
			offsetPosition.zero();
			offsetRotation.identity();
		}
	}

	/**
	 * Le centre de masse local du vaisseau passe de {@code from} à {@code to} (blocs retirés par une scission, ajoutés par une
	 * fusion ou une construction ; P8 lot G) : le même corps rigide est décrit depuis son nouveau centre. Position de chaque
	 * état (prédit et après chaque entrée gardée) décalée de {@code R·(to − from)}, vitesse de ce point {@code v + ω×R·(to − from)},
	 * orientation et vitesse angulaire inchangées ; l'écart affiché est corrigé pour que la pose affichée ne bouge pas (son
	 * orientation peut différer de la prédite). Sans cela, la première pose du serveur après le changement (exprimée au nouveau
	 * centre) faisait glisser le vaisseau affiché de l'écart des deux centres, amorti en 0,1 s.
	 */
	public void recenter(Vector3dc from, Vector3dc to) {
		Vector3d shift = new Vector3d(to).sub(from);
		if (shift.lengthSquared() == 0.0) {
			return;
		}
		Quaterniond shown = displayRotation(new Quaterniond());
		Vector3d shownLever = shown.transform(new Vector3d(shift));
		Vector3d predictedLever = predicted.rotation.transform(new Vector3d(shift));
		offsetPosition.add(shownLever).sub(predictedLever);
		recenter(predicted, shift);
		for (Entry entry : history) {
			if (entry.applied) {
				recenter(entry.after, shift);
			}
		}
		Reference waiting = pending;
		recenters++;
		center = new Vector3d(to);
		if (waiting != null && waiting.centerOfMass() != null && waiting.centerOfMass().distance(from) < 1.0e-9) {
			// Pose reçue avant le changement, pas encore traitée : exprimée elle aussi au nouveau centre.
			RigidBodyState state = new RigidBodyState();
			copy(waiting.state(), state);
			recenter(state, shift);
			pending = new Reference(waiting.tick(), waiting.ackSeq(), waiting.flags(), state, new Vector3d(to), waiting.handbrake(),
				waiting.steer());
		}
	}

	private static void recenter(RigidBodyState state, Vector3dc localShift) {
		Vector3d lever = state.rotation.transform(new Vector3d(localShift));
		state.position.add(lever);
		state.velocity.add(new Vector3d(state.angularVelocity).cross(lever));
	}

	/** Oublie l'état prédit et l'écart affiché : la prochaine pose donnera un rebasage complet (reprise). */
	public void suspend() {
		based = false;
		offsetPosition.zero();
		offsetRotation.identity();
		for (Entry entry : history) {
			entry.applied = false;
		}
	}

	/** Nouvelle session (autre vaisseau, fin du pilotage) : tout est oublié, mesures comprises. */
	public void reset() {
		history.clear();
		pending = null;
		referenceTick = Long.MIN_VALUE;
		referenceAck = ShipControlState.NO_ACK;
		dampeners = true;
		asleep = false;
		handbrake = false;
		steer = 0.0;
		center = null;
		suspend();
		resetMeasures();
	}

	/** Remet les mesures à zéro, sans toucher à la prédiction. */
	public void resetMeasures() {
		rebases = 0;
		corrections = 0;
		snaps = 0;
		confirmations = 0;
		comparisons = 0;
		starvedReferences = 0;
		skippedReferences = 0;
		lastConfirmationError = 0.0;
		maxConfirmationError = 0.0;
		sumConfirmationError = 0.0;
		lastRebaseError = 0.0;
		maxRebaseError = 0.0;
		lastReplayed = 0;
		maxVisibleCorrection = 0.0;
		recenters = 0;
	}

	/** Changements de centre de masse absorbés depuis la remise à zéro des mesures. */
	public int recenters() {
		return recenters;
	}

	// --- Lecture ------------------------------------------------------------------------------------

	/** L'état prédit est valable (au moins un rebasage depuis la dernière suspension). */
	public boolean isBased() {
		return based;
	}

	/** État prédit après la dernière entrée appliquée (lecture seule). */
	public RigidBodyState predicted() {
		return predicted;
	}

	/** Centre de masse local auquel l'état prédit est exprimé (dernière pose traitée), ou null. */
	public @Nullable Vector3dc centerOfMass() {
		return center;
	}

	/** Amortisseurs prédits (bascules non confirmées comprises). */
	public boolean dampeners() {
		return dampeners;
	}

	/**
	 * Vaisseau prédit endormi après la dernière entrée appliquée : aucun pas n'a été fait pour elle (le dernier état du modèle de vol
	 * date d'avant ; ses commandes ne valent plus, effets de poussée).
	 */
	public boolean asleep() {
		return asleep;
	}

	/** Frein à main des roues prédit (bascules non confirmées comprises). */
	public boolean handbrake() {
		return handbrake;
	}

	/** Braquage global des roues prédit, après la dernière entrée appliquée. */
	public double steer() {
		return steer;
	}

	/** Position affichée du centre de masse : prédite + écart lissé. */
	public Vector3d displayPosition(Vector3d dest) {
		return dest.set(predicted.position).add(offsetPosition);
	}

	/** Orientation affichée : écart lissé ⊗ prédite. */
	public Quaterniond displayRotation(Quaterniond dest) {
		return dest.set(offsetRotation).mul(predicted.rotation).normalize();
	}

	/** Écart affiché courant (position, bloc). */
	public double offsetDistance() {
		return offsetPosition.length();
	}

	/** Écart affiché courant (rotation, rad). */
	public double offsetAngle() {
		return angle(offsetRotation);
	}

	/** Numéro de la dernière entrée notée, ou 0. */
	public int newestSeq() {
		Entry newest = history.peekLast();
		return newest == null ? 0 : newest.seq;
	}

	/** Entrées notées non encore confirmées par une pose. */
	public int unacknowledged() {
		int count = 0;
		Iterator<Entry> descending = history.descendingIterator();
		while (descending.hasNext() && descending.next().seq > referenceAck) {
			count++;
		}
		return count;
	}

	/** Tick serveur de la dernière pose traitée, ou {@link Long#MIN_VALUE}. */
	public long referenceTick() {
		return referenceTick;
	}

	/** Accusé de la dernière pose traitée. */
	public int referenceAck() {
		return referenceAck;
	}

	/**
	 * Tick serveur estimé de la pose prédite : celui de la dernière pose plus les entrées non confirmées (une consommée par
	 * tick) ; {@link Long#MIN_VALUE} sans pose.
	 */
	public long estimatedServerTick() {
		return referenceTick == Long.MIN_VALUE ? Long.MIN_VALUE : referenceTick + unacknowledged();
	}

	/** Position prédite après l'entrée {@code seq} encore gardée, ou null. */
	public @Nullable Vector3dc predictedPositionAt(int seq) {
		for (Entry entry : history) {
			if (entry.seq == seq && entry.applied) {
				return entry.after.position;
			}
		}
		return null;
	}

	public int rebases() {
		return rebases;
	}

	/** Rebasages qui ont déplacé la prédiction de plus de {@link #CORRECTION_DISTANCE} ou {@link #CORRECTION_ANGLE}. */
	public int corrections() {
		return corrections;
	}

	public int snaps() {
		return snaps;
	}

	/** Poses qui ont confirmé la prédiction sans rebasage. */
	public int confirmations() {
		return confirmations;
	}

	/** Poses dont l'accusé n'a pas avancé (file du serveur vide : entrée précédente reprise), hors des écarts mesurés. */
	public int starvedReferences() {
		return starvedReferences;
	}

	/** Poses dont l'accusé a sauté des entrées (rattrapage du serveur), hors des écarts mesurés. */
	public int skippedReferences() {
		return skippedReferences;
	}

	/** Poses comparées à la prédiction de leur accusé (confirmées ou non), accusé avancé d'une entrée. */
	public int comparisons() {
		return comparisons;
	}

	/** Écart de position entre la prédiction et le serveur pour une même entrée : dernier, maximal, moyen (bloc). */
	public double lastConfirmationError() {
		return lastConfirmationError;
	}

	public double maxConfirmationError() {
		return maxConfirmationError;
	}

	public double meanConfirmationError() {
		return comparisons == 0 ? 0.0 : sumConfirmationError / comparisons;
	}

	/** Écart de position d'un rebasage (ancien prédit − nouveau) : dernier, maximal (bloc). */
	public double lastRebaseError() {
		return lastRebaseError;
	}

	public double maxRebaseError() {
		return maxRebaseError;
	}

	/**
	 * Plus grand déplacement visible dû aux corrections d'un tick à l'autre (bloc) : part de l'écart lissé consommée en un
	 * tick, ou écart abandonné d'un coup par un recalage.
	 */
	public double maxVisibleCorrection() {
		return maxVisibleCorrection;
	}

	/** Entrées rejouées au dernier rebasage. */
	public int lastReplayed() {
		return lastReplayed;
	}

	// --- Outils -------------------------------------------------------------------------------------

	private static void copy(RigidBodyState from, RigidBodyState to) {
		to.position.set(from.position);
		to.rotation.set(from.rotation);
		to.velocity.set(from.velocity);
		to.angularVelocity.set(from.angularVelocity);
	}

	/** Angle (rad) de la rotation {@code a ⊗ b⁻¹}. */
	static double angle(Quaterniondc a, Quaterniondc b) {
		return angle(new Quaterniond(a).mul(new Quaterniond(b).conjugate()));
	}

	/** Angle (rad) d'une rotation unitaire, précis aux petits angles. */
	static double angle(Quaterniondc q) {
		double vector = Math.sqrt(q.x() * q.x() + q.y() * q.y() + q.z() * q.z());
		return 2.0 * Math.atan2(vector, Math.abs(q.w()));
	}
}
