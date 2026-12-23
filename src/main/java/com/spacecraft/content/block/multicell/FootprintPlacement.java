package com.spacecraft.content.block.multicell;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * Solveur de pose d'un bloc de plusieurs cases (MULTICELL_DESIGN, décision 2), commun au client (aperçu) et au serveur, au monde et
 * aux vaisseaux : une seule implémentation, donc aucune divergence de parité.
 *
 * <p>Pour une orientation {@code O}, une case visée {@code T} (la case libre devant la face cliquée) et la normale {@code n} de la
 * face cliquée : décalages {@code W_i = O·(o_i − o_principale)}, profondeurs {@code d_i = W_i·n} ; les <b>cases de contact</b> sont
 * celles de profondeur minimale (la couche qui touche la face cliquée) ; parmi elles, la plus proche du centroïde du bloc projeté
 * sur le plan de la face, puis le plus petit indice. Cette case {@code k} va en {@code T}, la case principale en
 * {@code M = T − W_k} : toute l'empreinte est du côté extérieur de la face cliquée, {@code T} compris.
 */
public final class FootprintPlacement {
	private FootprintPlacement() {
	}

	/** Pose résolue : case principale et indice de la case posée sur la case visée. */
	public record Result(BlockPos main, int part) {
	}

	/**
	 * Pose de l'empreinte {@code footprint} dans l'orientation {@code orientation}, la case visée étant {@code target} et la face
	 * cliquée {@code face} (normale sortante du bloc support, vers {@code target}).
	 */
	public static Result solve(Footprint footprint, ShapeOrientation orientation, BlockPos target, Direction face) {
		int parts = footprint.parts();
		int nx = face.getStepX();
		int ny = face.getStepY();
		int nz = face.getStepZ();
		// Centroïde des décalages (en demi-cases entières pour comparer sans erreur d'arrondi : 2·parts·W − 2·Σ).
		long sumX = 0;
		long sumY = 0;
		long sumZ = 0;
		int minDepth = Integer.MAX_VALUE;
		for (int i = 0; i < parts; i++) {
			BlockPos w = footprint.offset(orientation, i);
			sumX += w.getX();
			sumY += w.getY();
			sumZ += w.getZ();
			minDepth = Math.min(minDepth, w.getX() * nx + w.getY() * ny + w.getZ() * nz);
		}
		int best = -1;
		long bestDistance = Long.MAX_VALUE;
		for (int i = 0; i < parts; i++) {
			BlockPos w = footprint.offset(orientation, i);
			if (w.getX() * nx + w.getY() * ny + w.getZ() * nz != minDepth) {
				continue;
			}
			// Écart au centroïde, multiplié par le nombre de cases (entier), composante normale retirée.
			long ex = (long) w.getX() * parts - sumX;
			long ey = (long) w.getY() * parts - sumY;
			long ez = (long) w.getZ() * parts - sumZ;
			long along = ex * nx + ey * ny + ez * nz;
			ex -= along * nx;
			ey -= along * ny;
			ez -= along * nz;
			long distance = ex * ex + ey * ey + ez * ez;
			if (distance < bestDistance) {
				bestDistance = distance;
				best = i;
			}
		}
		return new Result(target.subtract(footprint.offset(orientation, best)), best);
	}
}
