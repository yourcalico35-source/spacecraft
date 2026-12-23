package com.spacecraft.ship.collision;

import com.spacecraft.ship.ShipEntity;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Choc d'un point de la coque contre le monde ou contre un autre vaisseau pendant un tick (COLLISION_DAMAGE.md §2.1) :
 * impulsion normale reçue par ce point, cumulée sur les sous-pas du tick (le total par obstacle est réparti entre les points au
 * prorata de leur vitesse d'approche, {@code CollisionBody#drainImpacts}), et plus grande vitesse d'approche du point, mesurée
 * au début du sous-pas (avant les forces et le démarrage à chaud). Seuls les vrais chocs sont rapportés : approche au-delà du
 * seuil ({@code ContactSolver#impactThreshold}), jamais un contact de repos ou un appui poussé (contact qui portait déjà), ni
 * un contact né en chevauchement (vaisseau créé, transféré ou déplacé dans son obstacle).
 *
 * @param localPoint     point du vaisseau touché, repère local de {@code owner} (le bloc touché est {@code floor} de ce
 *                       point, à la face près)
 * @param worldPoint     point de contact, repère monde
 * @param normal         normale de contact (poussée du vaisseau touché, de l'obstacle vers lui), repère monde
 * @param impulse        impulsion normale (N·s)
 * @param approachSpeed  vitesse d'approche du point avant le choc (m/s)
 * @param owner          vaisseau dont un bloc est touché (partie d'un groupe amarré, P8 lot A) ; null : le vaisseau qui
 *                       reçoit le choc
 * @param otherShip      UUID de l'autre vaisseau pour un choc entre vaisseaux (P8 lot A, §4.5) ; null : choc avec le monde
 */
public record ShipImpact(Vec3 localPoint, Vec3 worldPoint, Vec3 normal, double impulse, double approachSpeed,
		@Nullable ShipEntity owner, @Nullable UUID otherShip) {
	/** Choc avec le monde, point local au vaisseau qui le reçoit (signature d'avant P8). */
	public ShipImpact(Vec3 localPoint, Vec3 worldPoint, Vec3 normal, double impulse, double approachSpeed) {
		this(localPoint, worldPoint, normal, impulse, approachSpeed, null, null);
	}

	/** Vrai pour un choc entre deux vaisseaux. */
	public boolean betweenShips() {
		return otherShip != null;
	}
}
