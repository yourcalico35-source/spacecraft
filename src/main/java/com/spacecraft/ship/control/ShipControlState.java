package com.spacecraft.ship.control;

import com.spacecraft.content.blockentity.ship.GyroscopeBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.network.payload.PilotInputPayload;
import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2ByteMaps;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * État de pilotage d'un vaisseau (serveur) : réglage des amortisseurs, frein à main et braquage global des roues
 * (sauvegardés), dernière entrée du pilote et valeurs préparées une fois par tick par {@link ShipController} (capacités des
 * groupes, consignes, inertie).
 *
 * <p>File d'entrées numérotées (P8_DESIGN §8.1, lot E) : un client qui prédit son vaisseau numérote ses entrées (une par tick
 * client) ; elles sont mises en file ({@link #offer}) et consommées une par tick au pré-tick du vaisseau ({@link #consume}),
 * ce qui absorbe la gigue du réseau. Le numéro de l'entrée en vigueur à un tick ({@link #ackAt}) revient au client dans la
 * pose de ce tick : c'est l'accusé à partir duquel il rejoue ses entrées non confirmées. Une entrée non numérotée
 * ({@link #setInput}) s'applique tout de suite, comme avant P8.
 */
public final class ShipControlState {
	/** Une entrée plus vieille que ce nombre de ticks est considérée comme nulle (pilote déconnecté, paquets perdus). */
	public static final int INPUT_TIMEOUT_TICKS = 10;
	/** Aucune entrée numérotée appliquée (pose sans accusé). */
	public static final int NO_ACK = -1;
	/** Entrées numérotées gardées en file au plus (§8.1). */
	public static final int MAX_QUEUED_INPUTS = 6;
	/** Au-delà de ce nombre d'entrées en attente, les plus anciennes sont jetées à la consommation (rattrapage). */
	public static final int CATCH_UP_QUEUE = 4;
	/** Entrées numérotées acceptées au plus par tick serveur (§10) ; les suivantes sont ignorées. */
	public static final int MAX_INPUTS_PER_TICK = 4;
	/** Sans entrée numérotée depuis ce nombre de ticks, le pilote n'est plus considéré comme prédictif (§8.1). */
	public static final int NUMBERED_PILOT_TIMEOUT_TICKS = 20;
	/** Le modèle de vol est renvoyé au pilote au moins à cet intervalle (ticks), et à chaque changement notable. */
	public static final int FLIGHT_MODEL_INTERVAL_TICKS = 10;

	/** Entrée numérotée en attente : numéro, entrée déjà bornée, drapeaux du paquet ({@code PilotInputPayload}). */
	public record QueuedInput(int seq, PilotInput input, int flags) {
	}

	/**
	 * Entrée consommée à un tick : l'entrée en vigueur, son numéro (l'accusé), et les drapeaux à appliquer : bascules cumulées
	 * en « ou exclusif » avec celles des entrées jetées par le rattrapage (deux appuis s'annulent), drapeaux tenus
	 * ({@code FLAG_FIRE}) de l'entrée en vigueur seule ({@link PilotInputPayload#carryFlags}).
	 */
	public record Consumed(PilotInput input, int seq, int flags, int dropped) {
	}

	private boolean dampeners = true;
	/**
	 * Frein à main des roues (WHEELS_DESIGN, « Commandes » : touche P, action de grille {@code handbrake_toggle}), sauvegardé : les
	 * roues qui l'autorisent freinent, aucune ne propulse ; au sol et quasi immobile, le vaisseau se gare.
	 */
	private boolean handbrake;
	/**
	 * Braquage global des roues {@code s ∈ [−1, 1]} (WHEELS_DESIGN §2), sauvegardé : avancé à chaque tick vers la consigne A/D
	 * ({@code WheelDrive#steer}), même endormi ou garé ; 0 pour un vaisseau sans roue.
	 */
	private double steer;
	private PilotInput input = PilotInput.ZERO;
	private long inputTick = Long.MIN_VALUE;
	/** Gâchette du pilote (P9, lot 2 : {@code PilotInputPayload#FLAG_FIRE}, tenue) et tick où elle a été lue. */
	private boolean fireHeld;
	private long fireTick = Long.MIN_VALUE;
	/** Croisière après une transition orbitale (P6b) : jusqu'à ce tick, tant qu'aucune entrée plus récente que le passage. */
	private long coastUntil = Long.MIN_VALUE;
	private long transitTick = Long.MIN_VALUE;
	/** Tick serveur du dernier front (bascule) d'une entrée non numérotée accepté ({@link #acceptUnnumberedEdges}). */
	private long unnumberedEdgeTick = Long.MIN_VALUE;
	/**
	 * Lutte du pilote privé de commandes (règle 2.C1) : son entrée brute, notée avant sa remise à zéro ({@link #noteStruggle}), lue
	 * par l'arrachement d'une saisie par patin ({@code GearBreakaway}, P8_DESIGN §5.6). Jamais appliquée au vol.
	 */
	private PilotInput struggle = PilotInput.ZERO;
	private long struggleTick = Long.MIN_VALUE;

	// --- Préparé par le contrôleur, une fois par tick (paquetage) -------------------------------------
	long preparedTick = Long.MIN_VALUE;
	boolean active;
	final double[] maxThrust = new double[6];
	final double[] throttle = new double[6];
	double maxTorque;
	double mass;
	final Matrix3d inertia = new Matrix3d();
	final Vector3d moveCommand = new Vector3d();
	final Vector3d targetOmega = new Vector3d();
	double powerFactor;
	/**
	 * Une roue du corps touchait le sol à la fin du tick précédent (WHEELS_DESIGN, « Commandes ») : les amortisseurs ne compensent plus
	 * la gravité et, sans commande de lacet, les gyroscopes laissent le lacet libre ({@link #freeYawAxis}).
	 */
	boolean wheelsTouching;
	/** Axe local (0, 1, 2) du lacet du poste laissé libre par les gyroscopes ce tick, ou −1. */
	int freeYawAxis = -1;
	/**
	 * Pilote automatique appliqué ce tick ({@link AutopilotFlight#apply}) : consigne de vitesse {@link #autopilotVelocity} (repère
	 * monde, m/s) que les amortisseurs, forcés, rejoignent ; rotation visée dans {@link #targetOmega}, aucune entrée de mouvement.
	 */
	boolean autopilotActive;
	final Vector3d autopilotVelocity = new Vector3d();
	/** Ticks d'affilée où la poussée vers le haut n'a pas porté le poids du vaisseau ({@link AutopilotFlight#apply}). */
	int autopilotStarved;

	// --- Pilote automatique (REMOTE_CONTROL_DESIGN, lot 5), transitoire --------------------------------
	/** Commande à distance (repère du vaisseau) dont le pilote automatique est engagé, ou null : un seul par vaisseau. */
	private @Nullable BlockPos autopilotPos;
	/** Tick de l'engagement : une entrée plus ancienne ne le coupe pas. */
	private long autopilotSince = Long.MIN_VALUE;
	/** Amortisseurs à l'engagement : les basculer coupe le pilote automatique. */
	private boolean autopilotDampeners;
	/** Clé du plafond par propriétaire : le propriétaire du vaisseau, sinon le joueur qui a engagé ; null : aucune. */
	private @Nullable UUID autopilotKey;
	/** But du tick (repère monde) et point de référence du vaisseau (centre de la commande, repère monde), posés au pré-tick. */
	private final Vector3d autopilotGoal = new Vector3d();
	private final Vector3d autopilotReference = new Vector3d();
	private double autopilotSpeed;
	private long autopilotGoalTick = Long.MIN_VALUE;
	/**
	 * Crochets des lots 7 et 8 (revue du lot 5, M-7), sans effet au lot 5 : éperon (vitesse maximale jusqu'au but, jamais coupé
	 * faute de poussée) et vol à plat en gravité, posés avec le but ({@link #setAutopilotFlight}) ; par défaut, ni éperon, vol à plat.
	 */
	private boolean autopilotRam;
	private boolean autopilotLevel = true;
	/**
	 * Vitesse de la cible poursuivie (mode cible, lot 7 ; repère monde, m/s), posée avec le but ({@link #setAutopilotTarget}) : en
	 * éperon, le vol vise le point d'interception ({@code AutopilotFlight}). Nulle pour un point fixe.
	 */
	private final Vector3d autopilotTargetVelocity = new Vector3d();
	/** Point d'interception visé au dernier vol du mode cible (monde ; tests de la revue du lot 7, I-e). */
	private final Vector3d autopilotAim = new Vector3d();
	private long autopilotAimTick = Long.MIN_VALUE;
	/** Chunks gardés pour l'équipage proche ({@code AutopilotTickets}) : valeur en cache et tick du dernier calcul. */
	private boolean autopilotRetains;
	private long autopilotRetainsTick = Long.MIN_VALUE;

	// --- File d'entrées numérotées (P8, lot E) --------------------------------------------------------
	private final ArrayList<QueuedInput> queue = new ArrayList<>(MAX_QUEUED_INPUTS + 1);
	/** Pilote dont viennent les entrées numérotées (identifiant d'entité) : un autre pilote repart de zéro. */
	private int queuePilotId = -1;
	private int lastConsumedSeq;
	private int ackSeq = NO_ACK;
	private int previousAckSeq = NO_ACK;
	private long ackTick = Long.MIN_VALUE;
	private long offerTick = Long.MIN_VALUE;
	private int offersThisTick;
	private long lastNumberedTick = Long.MIN_VALUE;
	private @Nullable FlightModel sentModel;
	private long sentModelTick = Long.MIN_VALUE;

	/** Propulseurs et gyroscopes, recalculés quand l'ensemble des block entities du vaisseau change. */
	final List<ThrusterBlockEntity> thrusters = new ArrayList<>();
	private final List<ThrusterBlockEntity> thrustersView = Collections.unmodifiableList(thrusters);
	final List<GyroscopeBlockEntity> gyroscopes = new ArrayList<>();
	int blockEntitiesVersion = -1;

	// --- Bilan du dernier sous-pas (HUD, sommeil) ------------------------------------------------------
	double lastThrottle;
	double lastGyroUsage;

	// --- Effets de poussée (THRUSTER_EFFECTS_DESIGN §3) ------------------------------------------------
	/**
	 * Tick de jeu où {@link #throttle} a été écrit par le contrôleur ({@code recordCommands}) : la commande n'est envoyée aux clients
	 * que pour ce tick ; sinon (vaisseau endormi, garé, gelé, ancré, en croisière) elle part nulle, jamais figée.
	 */
	long throttleTick = Long.MIN_VALUE;
	/** Facteurs par famille du tick préparé ({@code ShipController#prepare}) : atmosphérique, ionique, hydrogène. */
	double atmosphericFactor;
	double ionFactor;
	double hydrogenFactor;
	/** Dernière poussée diffusée dans une pose (diffusion forcée quand elle change, §3.3), ou null. */
	private @Nullable ShipThrust sentThrust;
	/** Tick de la dernière pose diffusée et nombre de poses diffusées (mesures des tests). */
	private long lastPoseTick = Long.MIN_VALUE;
	private int posesBroadcast;
	/** Propulseurs muets (cases principales, {@code BlockPos#asLong}, triées), tick et version des block entities du dernier calcul. */
	private long[] thrusterMutes = new long[0];
	/** Propulseurs bridés : limite de puissance (%, de 1 à 99) par case principale, au même calcul que les muets. Jamais modifiée. */
	private Long2ByteMap thrusterLimits = Long2ByteMaps.EMPTY_MAP;
	long mutesTick = Long.MIN_VALUE;
	int mutesVersion = -1;

	public boolean dampeners() {
		return dampeners;
	}

	public void setDampeners(boolean dampeners) {
		this.dampeners = dampeners;
	}

	/** Frein à main des roues serré. */
	public boolean handbrake() {
		return handbrake;
	}

	public void setHandbrake(boolean handbrake) {
		this.handbrake = handbrake;
	}

	/** Braquage global des roues, dans {@code [−1, 1]} (positif vers la droite du poste). */
	public double steer() {
		return steer;
	}

	/** Pose le braquage global (borné à {@code [−1, 1]} ; une valeur non finie le remet au centre). */
	public void setSteer(double steer) {
		this.steer = Double.isFinite(steer) ? Math.clamp(steer, -1.0, 1.0) : 0.0;
	}

	/**
	 * Enregistre une entrée déjà bornée ({@link PilotInput#sanitized()}, fait une seule fois par
	 * {@code ShipEntity#applyPilotInput}), datée du tick de jeu courant. Les entrées numérotées encore en file sont oubliées :
	 * une entrée imposée (pilote parti, mort ou changé de poste, transfert) ne doit pas être suivie des anciennes.
	 */
	public void setInput(PilotInput input, long gameTime) {
		this.input = input;
		this.inputTick = gameTime;
		this.fireHeld = false;
		queue.clear();
	}

	/**
	 * Gâchette du pilote lue au tick {@code gameTime} (P9, lot 2) : drapeau tenu {@code FLAG_FIRE} de l'entrée en vigueur
	 * (consommée, ou reçue sans numéro). Une entrée imposée ({@link #setInput}) la relâche.
	 */
	public void setFire(boolean held, long gameTime) {
		this.fireHeld = held;
		this.fireTick = gameTime;
	}

	/**
	 * Entrée non numérotée ({@code seq = 0}) portant des fronts (amortisseurs, verrouillage, frein à main), reçue au tick serveur
	 * {@code serverTick} : vrai pour la première du tick, faux ensuite (audit de sécurité du 2026-12-05, 1.B1). Les entrées
	 * numérotées sont déjà bornées ({@link #MAX_INPUTS_PER_TICK} par tick, une consommée par tick) ; sans cette borne, un flot
	 * d'entrées non numérotées remplirait sans fin la file des demandes d'amarrage.
	 */
	public boolean acceptUnnumberedEdges(long serverTick) {
		if (serverTick == unnumberedEdgeTick) {
			return false;
		}
		unnumberedEdgeTick = serverTick;
		return true;
	}

	/** Gâchette tenue à ce tick : relâchée si elle n'a pas été confirmée depuis {@link #INPUT_TIMEOUT_TICKS} ticks. */
	public boolean fireHeldAt(long gameTime) {
		return fireHeld && fireTick != Long.MIN_VALUE && gameTime - fireTick <= INPUT_TIMEOUT_TICKS;
	}

	// --- Entrées numérotées (P8, lot E) ----------------------------------------------------------------

	/**
	 * Met en file une entrée numérotée ({@code seq > 0}, déjà bornée) du pilote {@code pilotId}, reçue au tick {@code gameTime}.
	 * Refusée (faux) si son numéro est déjà consommé ou en file, ou au-delà de {@link #MAX_INPUTS_PER_TICK} entrées dans le
	 * tick. La file est triée par numéro ; au-delà de {@link #MAX_QUEUED_INPUTS}, la plus ancienne est jetée (ses drapeaux sont
	 * reportés sur la suivante). Les entrées d'un autre pilote (autre entité) repartent de zéro.
	 */
	public boolean offer(int pilotId, int seq, PilotInput input, int flags, long gameTime) {
		if (seq <= 0) {
			return false;
		}
		if (pilotId != queuePilotId) {
			queuePilotId = pilotId;
			queue.clear();
			lastConsumedSeq = 0;
			ackSeq = NO_ACK;
			previousAckSeq = NO_ACK;
			ackTick = Long.MIN_VALUE;
			sentModel = null;
		}
		if (seq <= lastConsumedSeq) {
			return false;
		}
		if (gameTime != offerTick) {
			offerTick = gameTime;
			offersThisTick = 0;
		}
		if (offersThisTick >= MAX_INPUTS_PER_TICK) {
			return false;
		}
		int index = queue.size();
		for (int i = 0; i < queue.size(); i++) {
			int queued = queue.get(i).seq();
			if (queued == seq) {
				return false;
			}
			if (queued > seq) {
				index = i;
				break;
			}
		}
		offersThisTick++;
		lastNumberedTick = gameTime;
		queue.add(index, new QueuedInput(seq, input, flags));
		if (queue.size() > MAX_QUEUED_INPUTS) {
			QueuedInput oldest = queue.removeFirst();
			QueuedInput next = queue.getFirst();
			queue.set(0, new QueuedInput(next.seq(), next.input(), PilotInputPayload.carryFlags(oldest.flags(), next.flags())));
		}
		return true;
	}

	/**
	 * Pré-tick du vaisseau ({@code gameTime}) : consomme une entrée de la file, qui devient l'entrée en vigueur de ce tick, et
	 * son numéro l'accusé ({@link #ackAt}). Au-delà de {@link #CATCH_UP_QUEUE} entrées en attente, les plus anciennes sont
	 * jetées d'abord (rattrapage d'un client en avance), leurs drapeaux cumulés. File vide : null, la dernière entrée reste en
	 * vigueur tant qu'elle a au plus {@link #INPUT_TIMEOUT_TICKS} ticks ({@link #inputAt}), l'accusé ne change pas.
	 */
	public @Nullable Consumed consume(long gameTime) {
		if (queue.isEmpty()) {
			return null;
		}
		int flags = 0;
		int dropped = 0;
		while (queue.size() > CATCH_UP_QUEUE) {
			flags = PilotInputPayload.carryFlags(flags, queue.removeFirst().flags());
			dropped++;
		}
		QueuedInput next = queue.removeFirst();
		flags = PilotInputPayload.carryFlags(flags, next.flags());
		input = next.input();
		inputTick = gameTime;
		lastConsumedSeq = next.seq();
		if (ackTick != gameTime) {
			previousAckSeq = ackSeq;
		}
		ackSeq = next.seq();
		ackTick = gameTime;
		return new Consumed(next.input(), next.seq(), flags, dropped);
	}

	/**
	 * Numéro de l'entrée numérotée en vigueur pendant la physique du tick {@code tick} (accusé de la pose de ce tick), ou
	 * {@link #NO_ACK}. Exact pour le tick courant et le précédent (pose d'un vaisseau qui se réveille, datée du tick d'avant).
	 */
	public int ackAt(long tick) {
		return tick >= ackTick ? ackSeq : previousAckSeq;
	}

	/** Entrées numérotées en attente. */
	public int pendingInputs() {
		return queue.size();
	}

	/** Numéro de la dernière entrée numérotée consommée (0 : aucune). */
	public int lastConsumedSeq() {
		return lastConsumedSeq;
	}

	/** Pilote (identifiant d'entité) qui a envoyé une entrée numérotée depuis au plus {@link #NUMBERED_PILOT_TIMEOUT_TICKS} ticks, ou -1. */
	public int numberedPilot(long gameTime) {
		return lastNumberedTick != Long.MIN_VALUE && gameTime - lastNumberedTick <= NUMBERED_PILOT_TIMEOUT_TICKS ? queuePilotId : -1;
	}

	/** Vrai si le modèle de vol doit être (r)envoyé au pilote : premier envoi, changement notable, ou intervalle écoulé. */
	public boolean shouldSendFlightModel(FlightModel model, long gameTime) {
		return sentModel == null || gameTime - sentModelTick >= FLIGHT_MODEL_INTERVAL_TICKS || gameTime < sentModelTick
			|| model.differsNotably(sentModel);
	}

	/** Note le modèle de vol envoyé au pilote. */
	public void flightModelSent(FlightModel model, long gameTime) {
		sentModel = model;
		sentModelTick = gameTime;
	}

	/** Entrée en vigueur à ce tick : nulle si elle est périmée. */
	public PilotInput inputAt(long gameTime) {
		return inputTick != Long.MIN_VALUE && gameTime - inputTick <= INPUT_TIMEOUT_TICKS ? input : PilotInput.ZERO;
	}

	/**
	 * Note l'entrée brute (déjà bornée, {@link PilotInput#sanitized()}) d'un pilote privé de commandes, avant qu'elle ne soit
	 * remise à zéro : ce qu'il commande à ses propulseurs pour s'arracher d'une saisie ({@link #struggleAt}).
	 */
	public void noteStruggle(PilotInput input, long gameTime) {
		this.struggle = input;
		this.struggleTick = gameTime;
	}

	/** Lutte en vigueur à ce tick ({@link #noteStruggle}) : nulle si elle a plus de {@link #INPUT_TIMEOUT_TICKS} ticks. */
	public PilotInput struggleAt(long gameTime) {
		return struggleTick != Long.MIN_VALUE && gameTime - struggleTick <= INPUT_TIMEOUT_TICKS ? struggle : PilotInput.ZERO;
	}

	/**
	 * Croisière après un passage orbital (P6B_DESIGN §3.5, D5) : jusqu'au tick {@code until}, tant que le pilote n'a pas
	 * renvoyé d'entrée plus récente que {@code transitTick}, le vaisseau vole comme sans poste de pilotage (ni poussée, ni
	 * couple, ni amortisseurs) : le trou d'entrée du changement de dimension (écran de chargement, appariement de l'entité)
	 * ne freine pas le vaisseau. La première entrée fraîche y met fin.
	 */
	public void coastUntil(long until, long transitTick) {
		this.coastUntil = until;
		this.transitTick = transitTick;
	}

	/** Vrai pendant la croisière d'après transition (voir {@link #coastUntil}). */
	public boolean isCoasting(long gameTime) {
		return gameTime < coastUntil && (inputTick == Long.MIN_VALUE || inputTick <= transitTick);
	}

	/**
	 * Une entrée de mouvement non nulle, encore en vigueur, est-elle arrivée après le tick {@code tick} ? Coupe le pilote automatique
	 * engagé à ce tick (REMOTE_CONTROL_DESIGN, lot 5) : une entrée plus ancienne, restée en vigueur, ne compte pas.
	 */
	public boolean freshInputSince(long tick, long gameTime) {
		return inputTick != Long.MIN_VALUE && inputTick > tick && !inputAt(gameTime).isZero();
	}

	// --- Pilote automatique (REMOTE_CONTROL_DESIGN, lot 5) ---------------------------------------------

	/**
	 * Engage le pilote automatique de la commande {@code pos} au tick {@code gameTime} (clé du plafond {@code key}) ; un autre
	 * engagé avant est remplacé (sa commande le verra et se coupera). Note l'état des amortisseurs.
	 */
	public void engageAutopilot(BlockPos pos, long gameTime, @Nullable UUID key) {
		autopilotPos = pos.immutable();
		autopilotSince = gameTime;
		autopilotDampeners = dampeners;
		autopilotKey = key;
		autopilotGoalTick = Long.MIN_VALUE;
		autopilotStarved = 0;
	}

	/** Coupe le pilote automatique du vaisseau (aucune commande engagée). */
	public void releaseAutopilot() {
		autopilotRam = false;
		autopilotLevel = true;
		autopilotTargetVelocity.zero();
		autopilotPos = null;
		autopilotSince = Long.MIN_VALUE;
		autopilotKey = null;
		autopilotGoalTick = Long.MIN_VALUE;
		autopilotStarved = 0;
		autopilotActive = false;
		autopilotRetains = false;
		autopilotRetainsTick = Long.MIN_VALUE;
	}

	/** Commande dont le pilote automatique est engagé, ou null. */
	public @Nullable BlockPos autopilotPos() {
		return autopilotPos;
	}

	/** Le pilote automatique est-il engagé (une commande l'a pris) ? */
	public boolean autopilotEngaged() {
		return autopilotPos != null;
	}

	/** Tick de l'engagement du pilote automatique ({@link Long#MIN_VALUE} : aucun). */
	public long autopilotSince() {
		return autopilotSince;
	}

	/** Amortisseurs notés à l'engagement. */
	public boolean autopilotDampeners() {
		return autopilotDampeners;
	}

	/** Clé du plafond par propriétaire du pilote automatique engagé, ou null. */
	public @Nullable UUID autopilotKey() {
		return autopilotKey;
	}

	/**
	 * But du pilote automatique pour le tick {@code gameTime} (pré-tick) : point visé et référence du vaisseau (repère monde),
	 * vitesse maximale (m/s). Sans but à ce tick, le pilote automatique ne commande rien.
	 */
	public void setAutopilotGoal(double goalX, double goalY, double goalZ, double referenceX, double referenceY, double referenceZ, double speed,
			long gameTime) {
		autopilotGoal.set(goalX, goalY, goalZ);
		autopilotReference.set(referenceX, referenceY, referenceZ);
		autopilotSpeed = speed;
		autopilotGoalTick = gameTime;
	}

	/**
	 * Manière de voler vers le but (crochets des lots 7 et 8, revue du lot 5, M-7) : {@code ram} vise le but à pleine vitesse sans
	 * freiner et ne coupe jamais faute de poussée ; {@code level} vole à plat en gravité (haut contre la gravité). Les parcours de
	 * points gardent ni éperon, vol à plat ; le mode cible (lot 7) vole en éperon, sans vol à plat.
	 */
	public void setAutopilotFlight(boolean ram, boolean level) {
		autopilotRam = ram;
		autopilotLevel = level;
	}

	/**
	 * Vitesse (repère monde, m/s) de la cible dont le but du tick est la position (mode cible, lot 7) : en éperon, le vol vise le
	 * point d'interception de cette cible. Zéro pour un point fixe, et hors du mode cible.
	 */
	public void setAutopilotTarget(double velocityX, double velocityY, double velocityZ) {
		autopilotTargetVelocity.set(velocityX, velocityY, velocityZ);
	}

	boolean autopilotRam() {
		return autopilotRam;
	}

	Vector3d autopilotTargetVelocity() {
		return autopilotTargetVelocity;
	}

	/** Note le point d'interception {@code aim} visé au tick {@code gameTime} (mode cible). */
	void noteAutopilotAim(Vector3dc aim, long gameTime) {
		autopilotAim.set(aim);
		autopilotAimTick = gameTime;
	}

	/** Point d'interception visé au dernier vol du mode cible (monde ; lecture seule, tests). */
	public Vector3dc autopilotAim() {
		return autopilotAim;
	}

	/** Tick de {@link #autopilotAim} ({@code Long.MIN_VALUE} : jamais visé). */
	public long autopilotAimTick() {
		return autopilotAimTick;
	}

	boolean autopilotLevel() {
		return autopilotLevel;
	}

	/** Un but a-t-il été posé pour ce tick ? */
	boolean hasAutopilotGoal(long gameTime) {
		return autopilotPos != null && autopilotGoalTick == gameTime;
	}

	Vector3d autopilotGoal() {
		return autopilotGoal;
	}

	Vector3d autopilotReference() {
		return autopilotReference;
	}

	double autopilotSpeed() {
		return autopilotSpeed;
	}

	/** Le pilote automatique a-t-il commandé le vol au dernier tick préparé ? */
	public boolean autopilotActive() {
		return autopilotActive;
	}

	/** Consigne de vitesse du pilote automatique au dernier tick préparé (repère monde, m/s ; lecture seule). */
	public Vector3dc autopilotVelocity() {
		return autopilotVelocity;
	}

	/** Ticks d'affilée sans assez de poussée vers le haut pour porter le vaisseau (pilote automatique en gravité). */
	public int autopilotStarvedTicks() {
		return autopilotStarved;
	}

	/** Chunks gardés pour l'équipage, en cache, calculés au tick {@code tick} ({@code AutopilotTickets}). */
	public boolean autopilotRetains() {
		return autopilotRetains;
	}

	public long autopilotRetainsTick() {
		return autopilotRetainsTick;
	}

	public void setAutopilotRetains(boolean retains, long tick) {
		autopilotRetains = retains;
		autopilotRetainsTick = tick;
	}

	/** Plus forte sollicitation d'un groupe de propulseurs au dernier sous-pas, dans [0, 1]. */
	public double lastThrottle() {
		return lastThrottle;
	}

	/** Sollicitation des gyroscopes au dernier sous-pas, dans [0, 1]. */
	public double lastGyroUsage() {
		return lastGyroUsage;
	}

	/**
	 * Les propulseurs ont-ils poussé au tick {@code gameTime} ou au précédent, quelle qu'en soit la cause (pilote, amortisseurs,
	 * programme, régulateur) ? Commande du contrôleur écrite ce tick-là ({@link #throttleTick}), sollicitation au-dessus de
	 * {@value #THRUSTING_THRESHOLD}. Lu par les suites d'un éperonnage ({@code GridDamage}, audit 4.H3).
	 */
	public boolean thrustingAt(long gameTime) {
		return throttleTick != Long.MIN_VALUE && gameTime - throttleTick <= 1 && lastThrottle > THRUSTING_THRESHOLD;
	}

	/** Sollicitation des propulseurs en deçà de laquelle ils ne poussent pas ({@link #thrustingAt}), comme le seuil de réveil. */
	private static final double THRUSTING_THRESHOLD = 1.0e-3;

	/** Facteur d'énergie appliqué à la poussée et au couple au dernier tick (satisfaction de la priorité propulsion). */
	public double powerFactor() {
		return powerFactor;
	}

	/** Vrai si le vaisseau a un poste de pilotage, donc des commandes (amortisseurs, gyroscopes). */
	public boolean isActive() {
		return active;
	}

	// --- Effets de poussée (THRUSTER_EFFECTS_DESIGN §3) ------------------------------------------------

	/**
	 * Propulseurs du vaisseau tels que le contrôleur les a relus au dernier tick préparé (lecture seule, vue vivante : dégâts des
	 * flammes, THRUSTER_DAMAGE_DESIGN §3.8).
	 */
	public List<ThrusterBlockEntity> thrusters() {
		return thrustersView;
	}

	/**
	 * Poussée de la pose du tick {@code gameTime} (§3.2) : null si le contrôleur n'a pas travaillé à ce tick (pas de poste, membre
	 * passif d'un groupe, vaisseau non simulé) ou si le vaisseau n'a aucun propulseur ; sinon les facteurs du tick et les commandes du
	 * contrôleur si elles datent de ce tick, nulles sinon (rien de figé).
	 */
	public @Nullable ShipThrust thrustAt(long gameTime) {
		if (preparedTick != gameTime || !active || thrusters.isEmpty()) {
			return null;
		}
		return ShipThrust.of(throttleTick == gameTime ? throttle : NO_THROTTLE, atmosphericFactor, ionFactor, hydrogenFactor);
	}

	private static final double[] NO_THROTTLE = new double[6];

	/** Note la poussée de la pose diffusée au tick {@code tick} (null : pose sans poussée). */
	public void poseBroadcast(@Nullable ShipThrust thrust, long tick) {
		sentThrust = thrust;
		lastPoseTick = tick;
		posesBroadcast++;
	}

	/** Dernière poussée diffusée dans une pose, ou null. */
	public @Nullable ShipThrust sentThrust() {
		return sentThrust;
	}

	/** Tick de la dernière pose diffusée aux joueurs qui suivent le vaisseau (mesure des tests). */
	public long lastPoseTick() {
		return lastPoseTick;
	}

	/** Poses diffusées depuis la création de l'état (mesure des tests). */
	public int posesBroadcast() {
		return posesBroadcast;
	}

	/** Propulseurs muets envoyés aux clients (cases principales, {@code BlockPos#asLong}, triées ; copie). */
	public long[] thrusterMutes() {
		return thrusterMutes.clone();
	}

	/** Propulseurs bridés envoyés aux clients : limite de puissance (%, de 1 à 99) par case principale (lecture seule). */
	public Long2ByteMap thrusterLimits() {
		return thrusterLimits;
	}

	/** Remplace l'ensemble des propulseurs muets et celui des bridés ; vrai si l'un des deux a changé. */
	boolean setThrusterMutes(long[] mutes, Long2ByteMap limits) {
		if (java.util.Arrays.equals(mutes, thrusterMutes) && limits.equals(thrusterLimits)) {
			return false;
		}
		thrusterMutes = mutes;
		thrusterLimits = Long2ByteMaps.unmodifiable(limits);
		return true;
	}
}
