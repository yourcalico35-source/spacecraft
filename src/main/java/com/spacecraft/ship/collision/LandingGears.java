package com.spacecraft.ship.collision;

import net.minecraft.core.Direction;
import net.minecraft.util.Mth;

/**
 * Contact des trains d'atterrissage : le patin (face avant du bloc) touche un bloc du monde si l'un des points
 * sondés juste devant lui (centre et quatre points vers les bords) est dans une boîte de collision du monde. Les patins
 * de toutes les parties du corps comptent (groupe amarré, P8 lot A) ; tout bloc {@code LandingGearBlock} (train, plaque
 * magnétique du lot B) a son patin sur sa face avant.
 */
public final class LandingGears {
	/** Profondeur sondée devant le patin (blocs) : tolère l'écart laissé par la tolérance de pénétration. */
	static final double PROBE_DEPTH = 0.06;
	/** Décalage des quatre points latéraux depuis le centre du patin (blocs). */
	static final double PROBE_SPREAD = 0.3;

	/** Contact des patins avec le monde. */
	public enum GearContact {
		/** Au moins un patin touche un bloc du monde. */
		TOUCHING,
		/** Aucun patin ne touche, et tous les points sondés sont dans des chunks disponibles. */
		FREE,
		/** Aucun patin ne touche, mais un point sondé est dans un chunk indisponible (non chargé) : on ne sait pas. */
		UNKNOWN
	}

	private LandingGears() {
	}

	/** Vrai si le patin d'au moins un train du corps touche le monde, à la pose courante du corps. */
	public static boolean touching(CollisionBody body, ShapeSource world) {
		return contact(body, world) == GearContact.TOUCHING;
	}

	/**
	 * Contact des patins à la pose courante du corps, en distinguant « libre » de « inconnu » : un patin au-dessus d'un
	 * chunk pas encore chargé ne doit pas libérer un vaisseau garé (vérification au chargement du monde).
	 */
	public static GearContact contact(CollisionBody body, ShapeSource world) {
		boolean any = false;
		for (int partIndex = 0; partIndex < body.partCount(); partIndex++) {
			any |= body.part(partIndex).hull.samples().gearCount() > 0;
		}
		if (!any) {
			return GearContact.FREE;
		}
		boolean unknown = false;
		body.refreshPose();
		double[] local = new double[3];
		double[] bodyPoint = new double[3];
		double[] point = new double[3];
		double[] center = new double[3];
		for (int partIndex = 0; partIndex < body.partCount(); partIndex++) {
			CollisionBody.Part part = body.part(partIndex);
			HullSamples hull = part.hull.samples();
			for (int gear = 0; gear < hull.gearCount(); gear++) {
				Direction facing = hull.gearFacing(gear);
				int axis = facing.getAxis().ordinal();
				int u = (axis + 1) % 3;
				int v = (axis + 2) % 3;
				center[0] = hull.gearX(gear) + 0.5 + facing.getStepX() * (0.5 + PROBE_DEPTH);
				center[1] = hull.gearY(gear) + 0.5 + facing.getStepY() * (0.5 + PROBE_DEPTH);
				center[2] = hull.gearZ(gear) + 0.5 + facing.getStepZ() * (0.5 + PROBE_DEPTH);
				for (int probe = 0; probe < 5; probe++) {
					System.arraycopy(center, 0, local, 0, 3);
					if (probe > 0) {
						int tangent = probe <= 2 ? u : v;
						local[tangent] += (probe % 2 == 0 ? 1 : -1) * PROBE_SPREAD;
					}
					if (part.identity) {
						body.toWorld(local[0], local[1], local[2], point);
					} else {
						part.toBody(local[0], local[1], local[2], bodyPoint);
						body.toWorld(bodyPoint[0], bodyPoint[1], bodyPoint[2], point);
					}
					int x = Mth.floor(point[0]);
					int y = Mth.floor(point[1]);
					int z = Mth.floor(point[2]);
					BlockBoxes boxes = world.boxesAt(x, y, z);
					if (boxes == BlockBoxes.UNKNOWN) {
						unknown = true;
					} else if (boxes.boxContaining(point[0] - x, point[1] - y, point[2] - z) >= 0) {
						return GearContact.TOUCHING;
					}
				}
			}
		}
		return unknown ? GearContact.UNKNOWN : GearContact.FREE;
	}
}
