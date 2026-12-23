package com.spacecraft.space.orbit;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Pose d'arrivée d'un vaisseau (ou boîte d'un joueur) qui change de niveau (P6B_DESIGN §3.4, P6C_DESIGN §C) : la pose prévue
 * si elle est libre, sinon un décalage. Noyau pur : les blocs du vaisseau sont donnés comme boîtes locales, le monde par
 * un {@link OccupancyProbe}.
 *
 * <p>Une pose est libre si aucune boîte monde (tournée, élargie de {@value #CLEARANCE}) d'un bloc à forme de collision
 * ne recoupe un bloc du monde, un autre vaisseau ou une entité (joueur, créature, objet : {@link LevelOccupancyProbe}).
 * Chemin rapide : la boîte de tout le vaisseau d'abord (le cas courant : le vide au-dessus de la Terre, d'une frontière de
 * tranche ou de l'Overworld), bloc par bloc seulement si elle est occupée.
 *
 * <p>Candidats ({@link #candidates}), dans l'ordre : la pose prévue ; vers l'intérieur de la destination ({@link Search#inward})
 * par pas de {@value #STEP} blocs jusqu'à {@value #MAX_INWARD} (montée : le long de la normale de la face, en s'éloignant
 * de la Terre ; rentrée : vers le bas ; tranches : dans le sens du déplacement) ; puis des anneaux de rayon 16, 32 et 48
 * (8 directions) dans le plan des tangentes, à la distance prévue. Un candidat dont la boîte monde sort des bornes
 * verticales de la recherche est sauté (montée : la boîte reste dans [−2016 ; 2016], loin des seuils de tranche). Rotation
 * et vitesse sont celles de la pose prévue. Un chunk non prêt arrête la recherche (on attendra).
 */
public final class ArrivalFinder {
	/** Marge autour de chaque bloc (blocs). */
	public static final double CLEARANCE = 0.25;
	public static final int STEP = 8;
	public static final int MAX_INWARD = 128;
	/** Rayons des anneaux (blocs). */
	public static final int[] RINGS = {16, 32, 48};
	/** Plus grand décalage dans le plan des anneaux : marge du préchargement. */
	public static final int MAX_HORIZONTAL_OFFSET = 48;

	public enum Outcome {
		FOUND, OBSTRUCTED, NOT_READY
	}

	/** Résultat : la pose trouvée (si {@link Outcome#FOUND}). */
	public record Result(Outcome outcome, @Nullable ShipTransform pose) {
		static final Result OBSTRUCTED = new Result(Outcome.OBSTRUCTED, null);
		static final Result NOT_READY = new Result(Outcome.NOT_READY, null);
	}

	/** Résultat pour une boîte seule (joueur) : le décalage trouvé (si {@link Outcome#FOUND}). */
	public record BoxResult(Outcome outcome, @Nullable Vec3 offset) {
		static final BoxResult OBSTRUCTED = new BoxResult(Outcome.OBSTRUCTED, null);
		static final BoxResult NOT_READY = new BoxResult(Outcome.NOT_READY, null);
	}

	/**
	 * Paramètres d'une recherche ({@code TransitPlan#search}).
	 *
	 * @param inward   direction des premiers décalages (unitaire)
	 * @param tangentU première tangente du plan des anneaux (unitaire)
	 * @param tangentV seconde tangente du plan des anneaux (unitaire)
	 * @param minY     bas permis de la boîte monde ({@link Double#NEGATIVE_INFINITY} : aucune borne)
	 * @param maxY     haut permis de la boîte monde ({@link Double#POSITIVE_INFINITY} : aucune borne)
	 */
	public record Search(Vec3 inward, Vec3 tangentU, Vec3 tangentV, double minY, double maxY) {
		/** Vers le bas, anneaux horizontaux, sans borne (rentrée dans l'Overworld). */
		public static final Search DOWN = new Search(new Vec3(0.0, -1.0, 0.0), new Vec3(1.0, 0.0, 0.0), new Vec3(0.0, 0.0, 1.0),
			Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
		/** Vers le haut, anneaux horizontaux, sans borne. */
		public static final Search UP = new Search(new Vec3(0.0, 1.0, 0.0), new Vec3(1.0, 0.0, 0.0), new Vec3(0.0, 0.0, 1.0),
			Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);

		/** La boîte monde reste dans les bornes verticales. */
		public boolean allows(AABB box) {
			return box.minY >= minY && box.maxY <= maxY;
		}

		/** La direction vers l'intérieur est verticale (marge horizontale du préchargement : les anneaux seuls). */
		public boolean inwardIsVertical() {
			return Math.abs(inward.y) > 0.5;
		}
	}

	private ArrivalFinder() {
	}

	/**
	 * Boîtes locales des blocs à forme de collision du vaisseau (unité, coin minimal du bloc). Un bloc à forme dynamique
	 * (piston en mouvement, boîte de Shulker…), dont la forme sans contexte n'est pas sûre, compte comme plein, comme un
	 * bloc dont la forme lève une exception : la recherche reste prudente.
	 */
	public static List<AABB> solidBoxes(ShipBlockStorage storage) {
		List<AABB> boxes = new ArrayList<>();
		storage.forEachBlock((x, y, z, state) -> {
			if (isSolid(state)) {
				boxes.add(new AABB(x, y, z, x + 1, y + 1, z + 1));
			}
		});
		return boxes;
	}

	private static boolean isSolid(BlockState state) {
		if (state.getBlock().hasDynamicShape()) {
			return true;
		}
		try {
			return !state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
		} catch (RuntimeException e) {
			return true;
		}
	}

	/**
	 * Cherche une pose d'arrivée.
	 *
	 * @param boxes   boîtes locales des blocs solides ({@link #solidBoxes})
	 * @param bounds  boîte locale de tous les blocs (bornes réelles)
	 * @param planned pose prévue dans la destination
	 */
	public static Result find(OccupancyProbe probe, List<AABB> boxes, AABB bounds, ShipTransform planned, Search search) {
		for (Vector3d offset : candidates(search, planned.toWorldAabb(bounds))) {
			ShipTransform pose = offset.lengthSquared() == 0.0 ? planned
				: new ShipTransform(new Vector3d(planned.position()).add(offset), planned.rotation(), planned.centerOfMass());
			OccupancyProbe.Occupancy occupancy = test(probe, boxes, bounds, pose);
			if (occupancy == OccupancyProbe.Occupancy.FREE) {
				return new Result(Outcome.FOUND, pose);
			}
			if (occupancy == OccupancyProbe.Occupancy.NOT_READY) {
				return Result.NOT_READY;
			}
		}
		return Result.OBSTRUCTED;
	}

	/** Cherche une place pour une boîte monde seule (joueur), mêmes candidats : le décalage à lui appliquer. */
	public static BoxResult findBox(OccupancyProbe probe, AABB box, Search search) {
		for (Vector3d offset : candidates(search, box)) {
			OccupancyProbe.Occupancy occupancy = probe.test(box.move(offset.x, offset.y, offset.z));
			if (occupancy == OccupancyProbe.Occupancy.FREE) {
				return new BoxResult(Outcome.FOUND, new Vec3(offset.x, offset.y, offset.z));
			}
			if (occupancy == OccupancyProbe.Occupancy.NOT_READY) {
				return BoxResult.NOT_READY;
			}
		}
		return BoxResult.OBSTRUCTED;
	}

	/**
	 * Occupation d'une pose : la boîte entière d'abord, puis bloc par bloc. Publique pour les placements de plusieurs vaisseaux
	 * à la fois (sortie d'un groupe amarré de la Terre, {@code EarthClearance}).
	 */
	public static OccupancyProbe.Occupancy test(OccupancyProbe probe, List<AABB> boxes, AABB bounds, ShipTransform pose) {
		OccupancyProbe.Occupancy whole = probe.test(pose.toWorldAabb(bounds).inflate(CLEARANCE));
		if (whole != OccupancyProbe.Occupancy.BLOCKED) {
			return whole;
		}
		for (AABB box : boxes) {
			OccupancyProbe.Occupancy occupancy = probe.test(pose.toWorldAabb(box).inflate(CLEARANCE));
			if (occupancy != OccupancyProbe.Occupancy.FREE) {
				return occupancy;
			}
		}
		return OccupancyProbe.Occupancy.FREE;
	}

	/**
	 * Décalages candidats (monde), dans l'ordre d'essai, sans ceux qui sortiraient la boîte prévue {@code plannedWorld} des
	 * bornes verticales de la recherche. Publique comme {@link #test}.
	 */
	public static List<Vector3d> candidates(Search search, AABB plannedWorld) {
		List<Vector3d> offsets = new ArrayList<>();
		addIfAllowed(offsets, search, plannedWorld, 0.0, 0.0, 0.0);
		Vec3 in = search.inward();
		for (int d = STEP; d <= MAX_INWARD; d += STEP) {
			addIfAllowed(offsets, search, plannedWorld, in.x * d, in.y * d, in.z * d);
		}
		Vec3 u = search.tangentU();
		Vec3 v = search.tangentV();
		for (int radius : RINGS) {
			for (int k = 0; k < 8; k++) {
				double angle = k * Math.PI / 4.0;
				double a = Math.round(radius * Math.cos(angle));
				double b = Math.round(radius * Math.sin(angle));
				addIfAllowed(offsets, search, plannedWorld, a * u.x + b * v.x, a * u.y + b * v.y, a * u.z + b * v.z);
			}
		}
		return offsets;
	}

	private static void addIfAllowed(List<Vector3d> offsets, Search search, AABB plannedWorld, double x, double y, double z) {
		if (search.allows(plannedWorld.move(x, y, z))) {
			offsets.add(new Vector3d(x, y, z));
		}
	}
}
