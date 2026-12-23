package com.spacecraft.projectile;

import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Place d'arrivée d'une perle de l'Ender (docs/PROJECTILES_DESIGN.md §5), pure : les tests de place libre et de chemin sont
 * fournis par l'appelant ({@link Space}). Repère « cadre » : celui du vaisseau touché (repère local, rotation {@code rotation}
 * vers le monde), ou le monde (rotation identité, filet de sécurité d'un impact vanilla).
 *
 * <p>Candidats, dans l'ordre, chacun debout puis accroupi ; le premier libre est gardé :
 * <ol>
 *   <li>face {@link Direction#UP} du cadre (pont d'un vaisseau) : pieds sur la face, boîte alignée sur le cadre (le joueur y sera
 *       attaché) ;</li>
 *   <li>face touchée : boîte du monde centrée devant elle, à sa demi-épaisseur le long de la normale (plus 0,001) ;</li>
 *   <li>reculs de 0,25 en 0,25 le long du chemin relatif de la perle, jusqu'à {@value #MAX_BACK_OFF} blocs ;</li>
 *   <li>point de départ de la perle pendant le tick (le sens vanilla, pieds à {@code oldPosition}).</li>
 * </ol>
 * Sans face (perle arrêtée par une entité), seulement les deux derniers, depuis le départ. Une place n'est gardée que si elle est
 * libre ({@link Space#isFree}), reliée au point d'ancrage (devant la face, ou départ) par un passage où tient une boîte de joueur
 * réduite ({@link Space#clearPath} : pas un segment, qu'un interstice de barreaux ou une porte entrouverte laisserait passer), et
 * reliée à l'extérieur des vaisseaux ou à la place du lanceur à bord ({@link Space#isReachable}, revue C1). Null : aucune place,
 * pas de téléportation.
 */
public final class LandingFinder {
	/** Recul maximal le long du chemin de la perle (blocs). */
	public static final double MAX_BACK_OFF = 2.0;
	private static final double BACK_OFF_STEP = 0.25;
	private static final double CLEARANCE = 1.0e-3;

	private LandingFinder() {
	}

	/** Tests de place, fournis par l'appelant (monde, vaisseaux). */
	public interface Space {
		/**
		 * La boîte du lanceur aux pieds {@code feet} (cadre), de hauteur {@code height}, est-elle libre ? {@code frameAligned} : boîte
		 * alignée sur le cadre (pont), sinon boîte du monde (alignée sur ses axes) dont les pieds sont l'image de {@code feet}.
		 */
		boolean isFree(Vec3 feet, double height, boolean frameAligned);

		/**
		 * Une boîte de joueur réduite (côté de 0,6 au plus) va-t-elle de {@code from} à {@code to} (cadre) sans traverser de bloc de
		 * vaisseau, et le segment sans traverser de bloc du monde ?
		 */
		boolean clearPath(Vec3 from, Vec3 to);

		/**
		 * La place ({@link #isFree}, mêmes arguments) est-elle reliée, pour chaque vaisseau dont elle recoupe les bornes, à l'extérieur
		 * de ces bornes, ou, dans le vaisseau que le lanceur occupait au lancer, à sa place d'alors ? Une place dans une coque fermée
		 * ne l'est jamais.
		 */
		boolean isReachable(Vec3 feet, double height, boolean frameAligned);
	}

	/**
	 * Demande : impact {@code hit} sur la face {@code face} (null : pas de face), direction unitaire du chemin relatif de la perle
	 * {@code direction}, départ du tick {@code start}, rotation cadre → monde {@code rotation}, largeur et hauteurs (debout,
	 * accroupi) du lanceur.
	 */
	public record Request(Vec3 hit, @Nullable Direction face, Vec3 direction, Vec3 start, Quaterniondc rotation, double width, double height,
		double crouchHeight) {
	}

	/** Place trouvée : pieds (cadre), accroupi ou non, sur le pont (boîte alignée sur le cadre). */
	public record Landing(Vec3 feet, boolean crouching, boolean deck) {
	}

	public static @Nullable Landing find(Request request, Space space) {
		Vec3 up = frameUp(request.rotation());
		Direction face = request.face();
		Vec3 anchor = face == null ? request.start() : request.hit().add(face.getUnitVec3().scale(CLEARANCE));
		double[] heights = {request.height(), request.crouchHeight()};
		if (face == Direction.UP) {
			Vec3 feet = request.hit().add(0.0, CLEARANCE, 0.0);
			for (int i = 0; i < heights.length; i++) {
				Vec3 center = feet.add(0.0, heights[i] / 2.0, 0.0);
				if (space.isFree(feet, heights[i], true) && space.clearPath(anchor, center) && space.isReachable(feet, heights[i], true)) {
					return new Landing(feet, i == 1, true);
				}
			}
		}
		for (int i = 0; i < heights.length; i++) {
			double height = heights[i];
			Vec3 half = up.scale(height / 2.0);
			// Centre de base : devant la face (ou départ, sans face) ; puis reculs le long du chemin.
			Vec3 base = face == null ? request.start().add(half) : request.hit().add(face.getUnitVec3().scale(support(request, face, height) + CLEARANCE));
			for (double back = 0.0; back <= MAX_BACK_OFF + 1.0e-9; back += BACK_OFF_STEP) {
				Vec3 center = base.subtract(request.direction().scale(back));
				Vec3 feet = center.subtract(half);
				if (space.isFree(feet, height, false) && space.clearPath(anchor, center) && space.isReachable(feet, height, false)) {
					return new Landing(feet, i == 1, false);
				}
			}
			Vec3 feet = request.start();
			if (space.isFree(feet, height, false) && space.clearPath(anchor, feet.add(half)) && space.isReachable(feet, height, false)) {
				return new Landing(feet, i == 1, false);
			}
		}
		return null;
	}

	/** Haut du monde dans le cadre. */
	static Vec3 frameUp(Quaterniondc rotation) {
		Vector3d up = rotation.transformInverse(new Vector3d(0.0, 1.0, 0.0));
		return new Vec3(up.x, up.y, up.z);
	}

	/**
	 * Demi-épaisseur de la boîte du monde du lanceur le long de la normale de la face (cadre) : support de la boîte alignée sur les
	 * axes du monde dans la direction de la normale tournée.
	 */
	static double support(Request request, Direction face, double height) {
		Vector3d normal = request.rotation().transform(new Vector3d(face.getStepX(), face.getStepY(), face.getStepZ()));
		double halfWidth = request.width() / 2.0;
		return halfWidth * Math.abs(normal.x) + height / 2.0 * Math.abs(normal.y) + halfWidth * Math.abs(normal.z);
	}
}
