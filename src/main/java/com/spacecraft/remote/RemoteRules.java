package com.spacecraft.remote;

import java.util.Locale;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Décisions pures de la commande à distance (REMOTE_CONTROL_DESIGN, lot 2, étape 4) : refus d'une prise en main, dans un ordre
 * fixe et chacun avec son message, et fins de session. Les faits sont relevés par {@link RemoteSessions} ; ces règles n'en lisent
 * aucun elles-mêmes (JUnit : {@code RemoteRulesTest}).
 */
public final class RemoteRules {
	/** Intervalle des contrôles coûteux d'une session : portée d'antenne, droits (ticks). */
	public static final int CHECK_INTERVAL_TICKS = 10;

	private RemoteRules() {
	}

	/**
	 * Refus d'une prise en main, dans l'ordre où ils sont examinés. Les droits passent avant tout état interne du drone (revue du
	 * lot 2, I-2, comme la sonde corrigée du terminal, audit 1.B2) : sans droit, un joueur n'apprend rien d'un drone d'autrui.
	 */
	public enum Refusal {
		/** {@code remote.enabled = 0} sur ce serveur. */
		DISABLED,
		/** Le joueur est mort. */
		DEAD,
		/** Le joueur est spectateur. */
		SPECTATOR,
		/** Le joueur marche à bord d'un vaisseau (attaché) : il faut être assis à un poste, ou à pied hors d'un vaisseau (Q4). */
		ATTACHED,
		/** Le drone n'est pas chargé dans le niveau du joueur, il est illisible ou en transit orbital. */
		DRONE_UNAVAILABLE,
		/** Le joueur n'est pas de l'équipage du drone (protection active), ni opérateur. */
		NO_RIGHTS,
		/** Protection active et drone sans propriétaire (Q3) : personne ne le pilote à distance. */
		OWNERLESS,
		/** Pas de commande à distance opérationnelle à cette position du drone. */
		NOT_A_REMOTE_CONTROL,
		/** La commande à distance est éteinte. */
		CONTROL_OFF,
		/** La commande à distance n'est pas alimentée. */
		CONTROL_UNPOWERED,
		/** Aucune antenne active de la construction du drone ne couvre le corps du joueur. */
		OUT_OF_RANGE,
		/** Vue déportée coupée ({@code remote.far_view = 0}) et drone hors de la distance de vue du corps (lot 3). */
		OUT_OF_VIEW,
		/** Le joueur est à bord du drone (assis à l'un de ses postes). */
		ABOARD,
		/** Quelqu'un est assis aux commandes du drone. */
		OCCUPIED,
		/** Un autre joueur commande déjà ce drone à distance. */
		ALREADY_CONTROLLED;

		/** Clé du refus générique d'avant les droits : drone introuvable, ou pas le droit de le commander (I-2). */
		public static final String UNAVAILABLE_KEY = "message.spacecraft.remote.refused.unavailable";

		/**
		 * Le refus vient-il après les droits établis (il peut alors nommer le drone et dire son état) ? Avant (drone introuvable,
		 * sans droit, sans propriétaire), un refus générique, sans nom : rien ne distingue un drone d'autrui d'une case vide.
		 */
		public boolean namesDrone() {
			return ordinal() > OWNERLESS.ordinal();
		}

		/** Clé du message de refus, envoyé au joueur ({@link #UNAVAILABLE_KEY} pour ceux d'avant les droits liés au drone). */
		public String messageKey() {
			if (this == DRONE_UNAVAILABLE || this == NO_RIGHTS || this == OWNERLESS) {
				return UNAVAILABLE_KEY;
			}
			return "message.spacecraft.remote.refused." + name().toLowerCase(Locale.ROOT);
		}

		/** Message de refus : nomme le drone {@code droneName} seulement une fois les droits établis ({@link #namesDrone}). */
		public Component message(Component droneName) {
			return namesDrone() ? Component.translatable(messageKey(), droneName) : Component.translatable(messageKey());
		}
	}

	/**
	 * Faits d'une demande de prise en main.
	 *
	 * @param enabled          {@code remote.enabled}
	 * @param alive            joueur vivant
	 * @param spectator        joueur spectateur
	 * @param attached         joueur attaché à un vaisseau (marche à bord)
	 * @param droneAvailable   drone chargé dans le niveau du joueur, lisible, pas retiré ni en transit
	 * @param operational      commande à distance opérationnelle à la position demandée
	 * @param controlOn        commande en marche
	 * @param controlPowered   commande alimentée
	 * @param inRange          une antenne active de la construction du drone couvre le corps
	 * @param viewReachable    le joueur peut voir le drone : vue déportée permise, ou drone dans la distance de vue du corps
	 * @param mayPilot         droit de piloter le drone ({@code ShipOwnership#mayPilot})
	 * @param protectionActive protection des vaisseaux active
	 * @param hasOwner         le drone a un propriétaire
	 * @param aboard           le joueur est assis à bord du drone
	 * @param seatedCommander  quelqu'un est assis aux commandes du drone
	 * @param otherSession     un autre joueur commande le drone à distance
	 */
	public record StartFacts(boolean enabled, boolean alive, boolean spectator, boolean attached, boolean droneAvailable, boolean operational,
		boolean controlOn, boolean controlPowered, boolean inRange, boolean viewReachable, boolean mayPilot, boolean protectionActive,
		boolean hasOwner, boolean aboard, boolean seatedCommander, boolean otherSession) {
	}

	/**
	 * Premier refus d'une prise en main, ou null si elle est permise. Ordre : réglage du serveur, état du joueur (vivant, pas
	 * spectateur, pas attaché), drone disponible, droits (équipage, puis Q3) avant tout état interne du drone (revue du lot 2,
	 * I-2), commande (opérationnelle, en marche, alimentée), portée d'antenne, vue (repli {@code remote.far_view = 0}, lot 3), puis
	 * place aux commandes (à bord du drone, quelqu'un aux commandes, autre session).
	 */
	public static @Nullable Refusal refuseStart(StartFacts facts) {
		if (!facts.enabled()) {
			return Refusal.DISABLED;
		}
		if (!facts.alive()) {
			return Refusal.DEAD;
		}
		if (facts.spectator()) {
			return Refusal.SPECTATOR;
		}
		if (facts.attached()) {
			return Refusal.ATTACHED;
		}
		if (!facts.droneAvailable()) {
			return Refusal.DRONE_UNAVAILABLE;
		}
		if (!facts.mayPilot()) {
			return Refusal.NO_RIGHTS;
		}
		if (facts.protectionActive() && !facts.hasOwner()) {
			return Refusal.OWNERLESS;
		}
		if (!facts.operational()) {
			return Refusal.NOT_A_REMOTE_CONTROL;
		}
		if (!facts.controlOn()) {
			return Refusal.CONTROL_OFF;
		}
		if (!facts.controlPowered()) {
			return Refusal.CONTROL_UNPOWERED;
		}
		if (!facts.inRange()) {
			return Refusal.OUT_OF_RANGE;
		}
		if (!facts.viewReachable()) {
			return Refusal.OUT_OF_VIEW;
		}
		if (facts.aboard()) {
			return Refusal.ABOARD;
		}
		if (facts.seatedCommander()) {
			return Refusal.OCCUPIED;
		}
		if (facts.otherSession()) {
			return Refusal.ALREADY_CONTROLLED;
		}
		return null;
	}

	/**
	 * Faits relus à chaque tick d'une session (lectures en O(1)).
	 *
	 * @param enabled          {@code remote.enabled}
	 * @param connected        le joueur de la session est encore connecté (même entité)
	 * @param alive            joueur vivant
	 * @param spectator        joueur spectateur
	 * @param sameLevel        le corps est dans le niveau du drone
	 * @param mountKept        le corps a encore la monture qu'il avait à la prise en main (aucune, ou la même)
	 * @param attached         le corps est attaché à la coque d'un vaisseau (debout à bord)
	 * @param droneValid       le drone n'est pas retiré et le tient encore pour son pilote distant, à cette commande
	 * @param viewReachable    le joueur voit encore le drone : vue déportée permise, ou commande dans la distance de vue du corps
	 * @param controlOn        commande opérationnelle (ni cassée ni en chantier), fonctionnelle et en marche
	 * @param unsimulatedTicks ticks d'affilée où l'énergie de la commande est inconnue ({@link #unsimulatedTicks(int, boolean)} : drone
	 *                         que vanilla ne tique plus) ; 0 : bilan de ce tick ou du précédent
	 * @param controlPowered   commande alimentée au dernier bilan (lu seulement si {@code unsimulatedTicks} vaut 0)
	 * @param bodyMoved        déplacement net soutenu du corps à pied, ou de sa monture si ce n'est pas un poste du mod
	 *                         ({@link #drifted}, revues du lot 3, M-f, et du lot 4, I-6)
	 */
	public record TickFacts(boolean enabled, boolean connected, boolean alive, boolean spectator, boolean sameLevel, boolean mountKept,
		boolean attached, boolean droneValid, boolean viewReachable, boolean controlOn, int unsimulatedTicks, boolean controlPowered,
		boolean bodyMoved) {
	}

	/**
	 * Ticks d'affilée sans bilan électrique de la commande (drone que vanilla ne tique plus : chunk pas encore simulé) au-delà desquels
	 * la session finit sur {@link RemoteEnd#OUT_OF_VIEW} (revue du build de la 0.3.0). Un drone rapide qui entre dans un chunk dont la
	 * promotion n'est pas faite perd quelques ticks : sa session tient. Sous le délai des tickets d'un vaisseau (60 ticks) : la session
	 * finit avant qu'un drone resté figé ne perde ses tickets.
	 */
	public static final int UNSIMULATED_TICKS = 40;

	/** Ticks d'affilée sans bilan après ce tick : un de plus si l'énergie de la commande est inconnue, sinon zéro (borné). */
	public static int unsimulatedTicks(int previous, boolean powerKnown) {
		return powerKnown ? 0 : Math.min(previous + 1, UNSIMULATED_TICKS + 1);
	}

	/**
	 * Écart horizontal (blocs) au-delà duquel le corps à pied (ou sa monture qui n'est pas un poste du mod) a quitté sa position de
	 * départ (revue du lot 3, M-f).
	 */
	public static final double BODY_DRIFT = 1.0;
	/**
	 * Ticks d'affilée au-delà de {@link #BODY_DRIFT} avant la fin de la session ({@link RemoteEnd#BODY_MOVED}, revue du lot 4, I-6) :
	 * seul un déplacement net soutenu compte (piston, choc d'un vaisseau, téléportation, bateau qui dérive), pas un écart passager. Ni
	 * ramené ni bloqué, le corps reste où il est.
	 */
	public static final int BODY_DRIFT_TICKS = 10;

	/** L'entité suivie est-elle à plus de {@value #BODY_DRIFT} bloc, à l'horizontale, de sa position de départ ? */
	public static boolean bodyMoved(double startX, double startZ, double x, double z) {
		double dx = x - startX;
		double dz = z - startZ;
		return dx * dx + dz * dz > BODY_DRIFT * BODY_DRIFT;
	}

	/** Ticks d'affilée hors de la position de départ après ce tick : un de plus si elle en est loin, sinon zéro. */
	public static int driftTicks(int previous, boolean moved) {
		return moved ? Math.min(previous + 1, BODY_DRIFT_TICKS) : 0;
	}

	/** Déplacement net soutenu : au moins {@value #BODY_DRIFT_TICKS} ticks d'affilée au-delà de {@value #BODY_DRIFT} bloc. */
	public static boolean drifted(int driftTicks) {
		return driftTicks >= BODY_DRIFT_TICKS;
	}

	/**
	 * Fin de session décidée au tick, ou null. Le corps ne bouge pas pendant la session (revue du lot 2, I-1, Q4) : monture quittée ou
	 * prise, puis attache à une coque, puis corps à pied déplacé (revue du lot 3, M-f), avant l'état du drone. Puis, pour le drone
	 * (revue du build de la 0.3.0) : drone perdu, drone sorti de la vue du corps (repli {@code remote.far_view = 0}, relevé à chaque
	 * tick : un drone rapide ne quitte plus la zone simulée entre deux contrôles), commande cassée ou éteinte, puis énergie. Une énergie
	 * inconnue (drone que vanilla ne tique plus) n'est pas une perte de contrôle : la session tient {@value #UNSIMULATED_TICKS} ticks,
	 * puis finit sur {@link RemoteEnd#OUT_OF_VIEW} ; seul un bilan connu sous le seuil finit sur {@link RemoteEnd#CONTROL_LOST}.
	 */
	public static @Nullable RemoteEnd endOnTick(TickFacts facts) {
		if (!facts.connected()) {
			return RemoteEnd.DISCONNECTED;
		}
		if (!facts.alive()) {
			return RemoteEnd.DEATH;
		}
		if (!facts.enabled()) {
			return RemoteEnd.DISABLED;
		}
		if (facts.spectator()) {
			return RemoteEnd.SPECTATOR;
		}
		if (!facts.sameLevel()) {
			return RemoteEnd.DIMENSION_CHANGED;
		}
		if (!facts.mountKept()) {
			return RemoteEnd.MOUNT_CHANGED;
		}
		if (facts.attached()) {
			return RemoteEnd.ATTACHED;
		}
		if (facts.bodyMoved()) {
			return RemoteEnd.BODY_MOVED;
		}
		if (!facts.droneValid()) {
			return RemoteEnd.DRONE_LOST;
		}
		if (!facts.viewReachable()) {
			return RemoteEnd.OUT_OF_VIEW;
		}
		if (!facts.controlOn()) {
			return RemoteEnd.CONTROL_LOST;
		}
		if (facts.unsimulatedTicks() > 0) {
			// Énergie inconnue (drone pas simulé) : ni alimentée ni perdue.
			return facts.unsimulatedTicks() > UNSIMULATED_TICKS ? RemoteEnd.OUT_OF_VIEW : null;
		}
		if (!facts.controlPowered()) {
			return RemoteEnd.CONTROL_LOST;
		}
		return null;
	}

	/**
	 * Faits relus tous les {@value #CHECK_INTERVAL_TICKS} ticks. La vue du corps est relue à chaque tick ({@link TickFacts}, revue du
	 * build de la 0.3.0).
	 *
	 * @param inRange          une antenne active de la construction du drone couvre le corps
	 * @param mayPilot         droit de piloter le drone
	 * @param protectionActive protection des vaisseaux active
	 * @param hasOwner         le drone a un propriétaire
	 */
	public record CheckFacts(boolean inRange, boolean mayPilot, boolean protectionActive, boolean hasOwner) {
	}

	/** Fin de session décidée au contrôle périodique, ou null. Les droits passent avant la portée. */
	public static @Nullable RemoteEnd endOnCheck(CheckFacts facts) {
		if (!facts.mayPilot() || facts.protectionActive() && !facts.hasOwner()) {
			return RemoteEnd.RIGHTS_LOST;
		}
		if (!facts.inRange()) {
			return RemoteEnd.SIGNAL_LOST;
		}
		return null;
	}

	/** Le contrôle périodique tombe-t-il à ce tick de la session (tick écoulé depuis son début) ? */
	public static boolean checkDue(long ticksSinceStart) {
		return ticksSinceStart > 0 && ticksSinceStart % CHECK_INTERVAL_TICKS == 0;
	}
}
