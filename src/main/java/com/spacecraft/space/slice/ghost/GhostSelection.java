package com.spacecraft.space.slice.ghost;

import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Sélection des fantômes de la tranche voisine (P6C_DESIGN §J), partie pure : Java seul, sans classe Minecraft (contrôlé par
 * {@code GhostSelectionTest}). Le service ({@link SliceGhostService}) en tire ses candidats et ses observateurs.
 *
 * <ul>
 *   <li><b>Observateur concerné</b> : joueur d'une tranche n à moins de R_g de sa frontière haute ({@code HALF_PITCH − y ≤ R_g})
 *       ou basse ({@code y + HALF_PITCH ≤ R_g}), en y local des pieds, si n a des voisines ({@link SpaceSlices.Range#neighbour} :
 *       avec la boucle verticale, la voisine du dessus de la plus haute est la plus basse, et inversement). Les deux à la fois
 *       ne se peut pas (R_g ≤ 512 ≪ 2 032) ; s'il le fallait, la plus proche l'emporte. <b>Borne de l'autre côté</b> : au plus
 *       {@code R_g + DEAD_BAND} au-delà de la frontière ({@link #BEYOND_MARGIN}) ; un joueur qui ne change pas de tranche
 *       (spectateur, passager d'un véhicule vanilla) et dérive à des kilomètres au-delà n'observe rien.</li>
 *   <li><b>Candidat</b> de la tranche voisine m, de son côté de la même frontière : le bas de sa boîte à moins de R_g au-dessus
 *       de sa frontière basse si m est au-dessus ({@code minY + HALF_PITCH ≤ R_g}), le haut à moins de R_g au-dessous de sa
 *       frontière haute si m est au-dessous. Une entité encore au-delà de sa frontière (bande morte de passage, entre 2 032 et
 *       2 048) l'est aussi : la distance est signée, bornée de la même façon (l'autre bout de la boîte au plus
 *       {@code R_g + DEAD_BAND} au-delà de la frontière : une entité qui dérive à des kilomètres n'est pas montrée).</li>
 *   <li><b>Portée de suivi vanilla</b> ({@code ChunkMap.TrackedEntity#updatePlayer}) : distance horizontale à la position de
 *       l'entité au plus {@code min(portée de suivi du type, distance de vue du joueur × 16)}. Un candidat masqué
 *       ({@code visible} faux : spectateur, invisible, refusé par {@code broadcastToPlayer}) est exclu.</li>
 *   <li><b>Plafond</b> : les plus proches d'abord (distance 3D de l'observateur à la colonne verticale du candidat, dans le
 *       repère de l'observateur), à égalité dans l'ordre des candidats.</li>
 * </ul>
 */
public final class GhostSelection {
	/**
	 * Marge au-delà de la frontière (en plus du rayon R_g) où un observateur, ou le bout d'un candidat, compte encore : la bande
	 * morte de passage ({@value SpaceSlices#DEAD_BAND} blocs), où les joueurs et vaisseaux attendent leur passage.
	 */
	public static final int BEYOND_MARGIN = SpaceSlices.DEAD_BAND;

	private GhostSelection() {
	}

	/**
	 * Candidat de la tranche voisine, dans son propre repère : position horizontale de l'entité (celle que vanilla compare
	 * pour le suivi), étendue verticale locale (boîte du vaisseau, pieds et tête du joueur), portée de suivi de son type
	 * (blocs, échelle du serveur appliquée) et visibilité pour cet observateur.
	 */
	public record Candidate<T>(T handle, double x, double z, double minY, double maxY, double trackingRange, boolean visible) {
	}

	/**
	 * Côté de la tranche voisine que voit un observateur au y local {@code y} de la tranche {@code slice} : +1 au-dessus, −1
	 * au-dessous, 0 aucune (loin des frontières, plus de {@code radius + BEYOND_MARGIN} au-delà, tranche absente ou sans
	 * voisine). Laquelle : {@code range.neighbour(slice, côté)}, boucle comprise.
	 */
	public static int neighbourSide(double y, int radius, SpaceSlices.Range range, int slice) {
		if (!range.hasNeighbours(slice)) {
			return 0;
		}
		double toTop = SpaceSlices.HALF_PITCH - y;
		double toBottom = y + SpaceSlices.HALF_PITCH;
		double beyond = -(radius + BEYOND_MARGIN);
		boolean above = toTop <= radius && toTop >= beyond;
		boolean below = toBottom <= radius && toBottom >= beyond;
		if (above && below) {
			return toTop <= toBottom ? 1 : -1;
		}
		return above ? 1 : below ? -1 : 0;
	}

	/**
	 * Le candidat d'étendue verticale locale {@code [minY ; maxY]} est dans la bande de la frontière qu'il partage avec
	 * l'observateur ({@code side} : côté de sa tranche vu par l'observateur, +1 si elle est au-dessus) : son bout proche à
	 * moins de {@code radius} de ce côté de la frontière, et son autre bout au plus {@code radius + BEYOND_MARGIN} au-delà (un
	 * grand vaisseau à cheval sur la frontière compte, une entité qui dérive loin au-delà non).
	 */
	public static boolean inBand(int side, double minY, double maxY, int radius) {
		double beyond = -(radius + BEYOND_MARGIN);
		if (side > 0) {
			return minY + SpaceSlices.HALF_PITCH <= radius && maxY + SpaceSlices.HALF_PITCH >= beyond;
		}
		return SpaceSlices.HALF_PITCH - maxY <= radius && SpaceSlices.HALF_PITCH - minY >= beyond;
	}

	/** Portée horizontale de suivi vanilla : {@code min(portée du type, distance de vue × 16)} (blocs). */
	public static double visibleRange(double trackingRange, int viewDistanceChunks) {
		return Math.min(trackingRange, viewDistanceChunks * 16.0);
	}

	/**
	 * Candidats à montrer à un observateur en {@code (x, y, z)} (repère de sa tranche) qui voit la tranche voisine du côté
	 * {@code side}, avec une distance de vue de {@code viewDistanceChunks} chunks : dans la bande, à portée, visibles, au plus
	 * {@code cap}, les plus proches d'abord. Un candidat est ramené dans le repère de l'observateur par {@code y + side·PITCH}
	 * (la voisine du côté {@code side}, à travers la boucle verticale comme ailleurs).
	 */
	public static <T> List<T> select(double x, double y, double z, int side, int viewDistanceChunks, int radius, int cap,
		List<Candidate<T>> candidates) {
		if (side == 0 || cap <= 0 || candidates.isEmpty()) {
			return List.of();
		}
		record Ranked<T>(T handle, double distanceSq, int order) {
		}
		List<Ranked<T>> kept = new ArrayList<>();
		for (int i = 0; i < candidates.size(); i++) {
			Candidate<T> candidate = candidates.get(i);
			if (!candidate.visible() || !inBand(side, candidate.minY(), candidate.maxY(), radius)) {
				continue;
			}
			double dx = candidate.x() - x;
			double dz = candidate.z() - z;
			double horizontalSq = dx * dx + dz * dz;
			double range = visibleRange(candidate.trackingRange(), viewDistanceChunks);
			if (horizontalSq > range * range) {
				continue;
			}
			double minY = candidate.minY() + side * (double) SpaceSlices.PITCH;
			double maxY = candidate.maxY() + side * (double) SpaceSlices.PITCH;
			double dy = y < minY ? minY - y : y > maxY ? y - maxY : 0.0;
			kept.add(new Ranked<>(candidate.handle(), horizontalSq + dy * dy, i));
		}
		kept.sort(Comparator.<Ranked<T>>comparingDouble(Ranked::distanceSq).thenComparingInt(Ranked::order));
		List<T> selected = new ArrayList<>(Math.min(cap, kept.size()));
		for (int i = 0; i < kept.size() && i < cap; i++) {
			selected.add(kept.get(i).handle());
		}
		return selected;
	}
}
