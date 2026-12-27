package com.spacecraft.ship.attach;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Un joueur en vol devant l'ouverture d'un vaisseau penché (P3_DESIGN §21) : au monde, son corps est droit dans le monde ; à bord, droit dans
 * le vaisseau. Le premier ne passe pas une porte penchée, le second y passe. Il monte donc à bord dès que la coque arrête sa boîte droite là
 * où son corps, tourné, entrerait ({@link #opens}) ; en sortant, il y reste tant que sa boîte droite, redressée, toucherait la coque
 * ({@link #againstHull}). Contre une coque pleine, rien ne change.
 */
public final class FlightBoarding {
	/** Avance essayée : la distance du corps à la coque (1,5 bloc au plus, celle du coin le plus loin de la boîte droite), et sa hauteur. */
	private static final double AHEAD = 3.5;
	/**
	 * Une ouverture : son corps y passe tout entier la face qui arrête sa boîte droite, et la dépasse au moins d'autant. Au ras d'une paroi
	 * pleine il ne la dépasse pas ; dans un renfoncement (porte fermée, demi-bloc), d'un demi-bloc au plus ; entre deux tuyaux sous la coque,
	 * de moins que sa hauteur.
	 */
	private static final double DEEP = 0.75;
	/** En dessous (blocs par tick, ou part d'une touche), il ne va pas vers la coque. */
	private static final double HEADING = 1.0E-3;
	/**
	 * Écart au passage (blocs), de chaque côté, avec lequel il monte déjà à bord. Sa boîte droite, engagée dans le cadre, ne peut plus
	 * glisser jusqu'au milieu ; à bord, dehors encore, son corps le peut.
	 */
	private static final double[] ASIDE = {0.0, 0.125, -0.125, 0.25, -0.25};

	private FlightBoarding() {
	}

	/**
	 * La coque arrête-t-elle la boîte droite {@code upright} (monde) d'un joueur qui va vers une ouverture ? Oui si son corps {@code body}
	 * (repère local, même œil), libre, passe là où elle est arrêtée, tout droit ou écarté de {@link #ASIDE} : il passe la coque tout
	 * entier ({@link #DEEP}), jusque dans les limites {@code bounds} du vaisseau, et le vaisseau l'entoure ({@link ShipHold#surrounds}). Au ras d'une
	 * paroi pleine, ou le long du vaisseau, dessus ou dessous, il n'y a rien à franchir.
	 *
	 * <p>Il doit y aller de lui-même, par ses touches ou plus vite qu'elle ne vient à lui : un vaisseau qui avance sur un joueur immobile le
	 * pousse, porte ouverte ou non.
	 *
	 * @param velocity sa vitesse du tick, avant collisions (monde, blocs par tick)
	 * @param point    celle du vaisseau sous son œil
	 * @param keys     sens où le poussent ses touches (monde), sans amortisseurs ni gravité ; nul sans touche
	 */
	public static boolean opens(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world, AABB bounds, ShipTransform pose, AABB upright,
		AABB body, Vec3 velocity, Vec3 point, Vec3 keys) {
		AABB box = pose.toLocalAabb(upright);
		Vec3 wanted = pose.toLocalDir(velocity.subtract(point));
		Vec3 allowed = ShipLocalCollider.collide(storage, box, wanted, 0.0F, false).movement();
		Vec3 stopped = wanted.subtract(allowed);
		if (stopped.lengthSqr() < 1.0E-12 || !ShipLocalCollider.isFree(storage, world, body)) {
			return false;
		}
		Vec3 pushed = pose.toLocalDir(keys);
		// Selon un axe, il se rapproche plus vite que le vaisseau si la somme de leurs vitesses va vers la coque.
		Vec3 own = pose.toLocalDir(velocity.add(point));
		for (Direction.Axis axis : Direction.Axis.values()) {
			double inward = Math.signum(stopped.get(axis));
			if (Math.abs(stopped.get(axis)) <= 1.0E-6 || Math.max(inward * pushed.get(axis), inward * own.get(axis)) <= HEADING) {
				continue;
			}
			double hull = front(box, axis, inward) + allowed.get(axis);
			if (leadsIn(storage, world, bounds, body, axis, inward, hull)) {
				return true;
			}
		}
		return false;
	}

	/** Le corps {@code body} franchit-il la coque, de face en {@code hull}, en avançant dans le sens {@code inward} de {@code axis} ? */
	private static boolean leadsIn(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world, AABB bounds, AABB body,
		Direction.Axis axis, double inward, double hull) {
		Direction.Axis first = axis == Direction.Axis.X ? Direction.Axis.Y : Direction.Axis.X;
		Direction.Axis second = axis == Direction.Axis.Z ? Direction.Axis.Y : Direction.Axis.Z;
		Vec3 forward = Vec3.ZERO.with(axis, inward * AHEAD);
		// Avance qu'il lui faut, au moins.
		double deep = (hull - front(body, axis, inward)) * inward + Math.max(DEEP, body.max(axis) - body.min(axis));
		// Aminci d'abord : contre une coque pleine, une seule mesure suffit.
		Vec3 thin = Vec3.ZERO.with(first, -0.25).with(second, -0.25);
		if (moved(storage, world, body.inflate(thin.x, thin.y, thin.z), forward).get(axis) * inward < deep) {
			return false;
		}
		for (double a : ASIDE) {
			for (double b : ASIDE) {
				Vec3 aside = moved(storage, world, body, Vec3.ZERO.with(first, a).with(second, b));
				Vec3 way = aside.add(moved(storage, world, body.move(aside), forward));
				if (way.get(axis) * inward >= deep && within(bounds, body.move(way)) && ShipHold.surrounds(storage, bounds, body.getCenter().add(way))) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean within(AABB bounds, AABB body) {
		return bounds.contains(body.getMinPosition()) && bounds.contains(body.getMaxPosition());
	}

	private static double front(AABB box, Direction.Axis axis, double inward) {
		return inward > 0.0 ? box.max(axis) : box.min(axis);
	}

	private static Vec3 moved(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world, AABB body, Vec3 movement) {
		return ShipLocalCollider.collide(storage, world, body, movement, 0.0F, false).movement();
	}

	/** La boîte droite {@code upright} (monde) est-elle encore contre la coque, à {@link AttachSettings#uprightClearance} près ? */
	public static boolean againstHull(ShipBlockStorage storage, ShipTransform pose, AABB upright) {
		return !ShipLocalCollider.isFree(storage, pose.toLocalAabb(upright.inflate(AttachSettings.uprightClearance)));
	}
}
