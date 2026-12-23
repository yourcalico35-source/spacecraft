package com.spacecraft.combat;

import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;

/**
 * Balayage relatif d'un projectile contre un vaisseau (P9_DESIGN §8.3), pur : pendant un tick, le projectile va de
 * {@code from} à {@code to} (monde) pendant que le vaisseau passe de sa pose précédente à sa pose courante. Le début est ramené
 * dans le repère du vaisseau par la pose <b>précédente</b>, la fin par la pose <b>courante</b> : le segment local obtenu est
 * le mouvement du projectile vu du vaisseau (linéarisé sur le tick), parcouru voxel par voxel. Aucune traversée possible en
 * translation, quelles que soient les vitesses : une coque d'un bloc à 100 m/s contre une balle à 400 m/s (25 m par tick l'un
 * vers l'autre) est touchée. En rotation, la trajectoire relative est courbe : le tick est découpé en sous-pas de
 * {@value #MAX_STEP_DEGREES}° de rotation au plus (poses interpolées), assez pour qu'une coque qui tourne à la vitesse
 * maximale (π rad/s, 9° par tick) ne laisse pas passer une balle qui la vise.
 */
public final class RelativeSweep {
	/** Rotation au plus par sous-pas (degrés). */
	public static final double MAX_STEP_DEGREES = 2.0;
	private static final int MAX_STEPS = 16;

	private RelativeSweep() {
	}

	/** Segment local {@code [début, fin]} (un seul pas). */
	public static Vec3[] localSegment(ShipTransform previous, ShipTransform current, Vec3 from, Vec3 to) {
		return new Vec3[] {previous.toLocal(from), current.toLocal(to)};
	}

	/** Sous-pas nécessaires pour la rotation entre deux poses. */
	public static int steps(ShipTransform previous, ShipTransform current) {
		double dot = Math.abs(new Quaterniond(previous.rotation()).dot(current.rotation()));
		double angle = 2.0 * Math.acos(Math.min(1.0, dot));
		return Math.clamp((int) Math.ceil(Math.toDegrees(angle) / MAX_STEP_DEGREES), 1, MAX_STEPS);
	}

	/**
	 * Lancer local d'un sous-pas : premier bloc du stockage touché par le segment local {@code [start, end]}, ou null
	 * ({@link ShipRaycast#clipLocal(ShipBlockStorage, Vec3, Vec3)} pour les balles, formes de collision pour les projectiles vanilla).
	 */
	@FunctionalInterface
	public interface Clipper {
		ShipRaycast.@Nullable LocalHit clip(ShipBlockStorage storage, Vec3 start, Vec3 end);
	}

	/** Formes de contour (balles et missiles, P9). */
	private static final Clipper OUTLINE = ShipRaycast::clipLocal;

	/**
	 * Premier bloc touché pendant le tick, ou null. {@code t} de l'impact est la fraction du tick (et du segment monde
	 * {@code [from, to]}) : le point d'impact monde vaut {@code from + (to − from)·t}.
	 */
	public static ShipRaycast.@Nullable LocalHit sweep(ShipBlockStorage storage, ShipTransform previous, ShipTransform current, Vec3 from, Vec3 to) {
		return sweep(storage, previous, current, from, to, OUTLINE);
	}

	/**
	 * Comme {@link #sweep(ShipBlockStorage, ShipTransform, ShipTransform, Vec3, Vec3)}, chaque sous-pas lancé par {@code clipper}
	 * (projectiles vanilla : formes de collision, docs/PROJECTILES_DESIGN.md). Le drapeau {@link ShipRaycast.LocalHit#inside} du
	 * sous-pas est gardé.
	 */
	public static ShipRaycast.@Nullable LocalHit sweep(ShipBlockStorage storage, ShipTransform previous, ShipTransform current, Vec3 from, Vec3 to,
		Clipper clipper) {
		int steps = steps(previous, current);
		if (steps == 1) {
			Vec3[] local = localSegment(previous, current, from, to);
			return clipper.clip(storage, local[0], local[1]);
		}
		ShipTransform poseA = previous;
		Vec3 pointA = from;
		for (int k = 1; k <= steps; k++) {
			double f = (double) k / steps;
			ShipTransform poseB = k == steps ? current : previous.interpolate(current, f);
			Vec3 pointB = k == steps ? to : worldPoint(from, to, f);
			ShipRaycast.LocalHit hit = clipper.clip(storage, poseA.toLocal(pointA), poseB.toLocal(pointB));
			if (hit != null) {
				return new ShipRaycast.LocalHit(hit.pos(), hit.location(), hit.face(), (k - 1 + hit.t()) / steps, hit.inside());
			}
			poseA = poseB;
			pointA = pointB;
		}
		return null;
	}

	/** Point monde de l'impact de paramètre {@code t} le long du segment monde. */
	public static Vec3 worldPoint(Vec3 from, Vec3 to, double t) {
		return from.add(to.subtract(from).scale(t));
	}
}
