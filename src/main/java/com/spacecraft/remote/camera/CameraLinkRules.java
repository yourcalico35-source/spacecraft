package com.spacecraft.remote.camera;

import com.spacecraft.remote.camera.CameraViews.Refusal;
import org.jspecify.annotations.Nullable;

/**
 * Règle de liaison d'une caméra liée par antenne (REMOTE_CONTROL_DESIGN, complément D13 §1), logique pure : ordre des refus d'une vue
 * liée et fins au contrôle périodique, pause entre deux constructions et rayon du ticket de chargement.
 *
 * <p>Ordre des conditions : réglage du serveur ({@code cameras.linked_view_radius} &gt; 0), caméra trouvée dans le niveau du corps,
 * droits ({@code mayCommand} : équipage, protections du monde), propriétaire effectif quand la protection est active (Q3), liaison
 * (une antenne active de la construction de la caméra couvre le corps, sans relais), vue (repli {@code remote.far_view = 0} : caméra
 * dans la vue du corps), état de marche. Les droits passent avant tout état de la caméra ou de l'antenne : un joueur sans droit
 * n'apprend ni si la caméra a un propriétaire, ni si elle est reliée, ni si elle sert (pas de sonde).
 */
public final class CameraLinkRules {
	/** Pause entre deux passages d'une construction liée à une autre (ticks) : 1 s. */
	public static final int SWITCH_PAUSE_TICKS = 20;

	/**
	 * Faits d'une vue liée, dans l'ordre où ils sont examinés.
	 *
	 * @param enabled          vues liées permises par le serveur
	 * @param found            caméra trouvée dans le niveau du corps ; à l'ouverture, faux aussi pour une caméra hors de l'équipage que le
	 *                         joueur ne peut pas commander (revue du lot 6B, M-a : même refus, rien à sonder)
	 * @param rights           le joueur peut la commander ({@code TargetRights})
	 * @param protectionActive protection des biens active (multijoueur)
	 * @param owned            la caméra a un propriétaire effectif (vaisseau possédé, poseur connu)
	 * @param linked           une antenne active de sa construction couvre le corps
	 * @param reachable        vue lointaine permise, ou caméra dans la vue du corps
	 * @param working          caméra opérationnelle, allumée et alimentée
	 */
	public record Facts(boolean enabled, boolean found, boolean rights, boolean protectionActive, boolean owned, boolean linked,
		boolean reachable, boolean working) {
	}

	private CameraLinkRules() {
	}

	/** Refus d'ouvrir la vue liée (le premier manquant), ou null : permise. */
	public static @Nullable Refusal refuse(Facts facts) {
		if (!facts.enabled()) {
			return Refusal.LINK_DISABLED;
		}
		if (!facts.found()) {
			return Refusal.NOT_FOUND;
		}
		if (!facts.rights()) {
			return Refusal.NO_RIGHTS;
		}
		if (facts.protectionActive() && !facts.owned()) {
			return Refusal.OWNERLESS;
		}
		if (!facts.linked()) {
			return Refusal.NO_LINK;
		}
		if (!facts.reachable()) {
			return Refusal.OUT_OF_VIEW;
		}
		if (!facts.working()) {
			return Refusal.OFF;
		}
		return null;
	}

	/** Fin d'une vue liée ouverte au contrôle périodique (même ordre que {@link #refuse}), ou null : elle tient. */
	public static @Nullable CameraViewEnd endOnCheck(Facts facts) {
		Refusal refusal = refuse(facts);
		if (refusal == null) {
			return null;
		}
		return switch (refusal) {
			case LINK_DISABLED -> CameraViewEnd.LINKED_DISABLED;
			case NOT_FOUND -> CameraViewEnd.CAMERA_LOST;
			case NO_RIGHTS, OWNERLESS -> CameraViewEnd.RIGHTS_LOST;
			case NO_LINK -> CameraViewEnd.LINK_LOST;
			case OUT_OF_VIEW -> CameraViewEnd.OUT_OF_VIEW;
			default -> CameraViewEnd.CAMERA_OFF;
		};
	}

	/**
	 * Le corps à {@code distance} m d'une antenne de portée {@code range} m est-il relié ? Portée atteinte au mètre près ; −1 : aucune
	 * antenne de la construction ne le couvre. Aucun relais : la distance est toujours celle du corps.
	 */
	public static boolean linked(double distance, double range) {
		return range >= 0.0 && distance <= range;
	}

	/**
	 * Passage d'une construction liée à une autre permis au tick {@code now}, le précédent au tick {@code last}
	 * ({@link Long#MIN_VALUE} : aucun) ? Une seconde au moins entre les deux ; temps remis en arrière : permis.
	 */
	public static boolean switchAllowed(long last, long now) {
		return last == Long.MIN_VALUE || now < last || now - last >= SWITCH_PAUSE_TICKS;
	}

	/** Rayon (chunks) du ticket de chargement d'une vue liée : le plus petit de la distance de vue du serveur et du réglage, jamais négatif. */
	public static int ticketRadius(int viewDistance, int setting) {
		return Math.max(0, Math.min(viewDistance, setting));
	}
}
