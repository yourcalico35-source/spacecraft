package com.spacecraft.space.slice;

import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Passage entre tranches (fonctions pures, P6C_DESIGN §A et §C) : même x/z, y local rebasé d'un pas, simple changement de
 * repère (rotation identité, vitesse et orientation conservées). Comparaisons sur l'y local du centre de masse (vaisseau,
 * groupe amarré) ou des pieds (joueur seul).
 *
 * <table>
 *   <caption>Seuils</caption>
 *   <tr><th>Sens</th><th>Seuil (strict)</th><th>Arrivée</th></tr>
 *   <tr><td>{@link Direction#UP}</td><td>y &gt; {@value SpaceSlices#THRESHOLD}</td>
 *       <td>tranche du dessus à y − {@value SpaceSlices#PITCH} (≈ −{@value SpaceSlices#ARRIVAL_Y})</td></tr>
 *   <tr><td>{@link Direction#DOWN}</td><td>y &lt; −{@value SpaceSlices#THRESHOLD}</td>
 *       <td>tranche du dessous à y + {@value SpaceSlices#PITCH} (≈ +{@value SpaceSlices#ARRIVAL_Y})</td></tr>
 * </table>
 *
 * <p><b>Boucle verticale</b> ({@link SpaceSlices.Range}) : la tranche du dessus de la plus haute est la plus basse, celle du
 * dessous de la plus basse est la plus haute. En coordonnées locales, ce passage est identique aux autres ; le Y global, lui,
 * saute de {@link SpaceSlices.Range#loopHeight()} (il est conservé à tous les autres passages). Toute tranche d'une pile d'au
 * moins deux tranches a donc un passage à ses deux seuils ; une pile d'une seule tranche n'en a aucun.
 *
 * <p><b>Retour depuis l'ancien vide</b> ({@link #steps}) : une entité restée loin au-delà d'un seuil (mondes joués avant la
 * boucle, quand le vide des tranches extrêmes était infini) arriverait encore au-delà d'un seuil après un passage d'un pas,
 * et repasserait de tranche en tranche à chaque fin de délai. Au-delà de ±{@value #FAR_LIMIT} (l'arrivée d'un pas serait
 * encore hors de la plage de passage), le passage va donc d'un seul saut à la tranche qui possède son point
 * ({@link SpaceSlices#ownerOf}), ramenée dans la pile par la boucle ({@link SpaceSlices.Range#wrap}) : y local de cette
 * tranche, Y global gardé modulo la hauteur de la boucle. Mêmes chemins de code que les autres passages.
 *
 * <p>Invariant : depuis l'arrivée d'un passage d'un pas, il faut parcourir plus de {@value SpaceSlices#DEAD_BAND} blocs en
 * sens inverse (plus le dépassement du seuil) avant un passage de retour : {@code route(destination, mapY(d, y)) == null}
 * pour tout dépassement positif ; un saut direct arrive dans la tranche, à moins de {@value SpaceSlices#HALF_PITCH} blocs de
 * son milieu. Le délai {@code OrbitSettings#transitCooldownTicks} protège en plus.
 */
public final class SliceMapping {
	/**
	 * Distance (|y local|) au-delà de laquelle l'arrivée d'un passage d'un pas serait encore au-delà d'un seuil : saut direct
	 * vers la tranche qui possède le point ({@link #steps}). 2 048 + 4 064 = 6 112.
	 */
	public static final double FAR_LIMIT = SpaceSlices.THRESHOLD + SpaceSlices.PITCH;

	private SliceMapping() {
	}

	/** Sens d'un passage entre tranches. */
	public enum Direction {
		UP(1),
		DOWN(-1);

		private final int step;

		Direction(int step) {
			this.step = step;
		}

		/** Écart d'indice vers la tranche d'arrivée (±1), aussi signe de la vitesse verticale qui rapproche du seuil. */
		public int step() {
			return step;
		}

		/** Direction « vers l'intérieur » de la destination (sens du déplacement, unitaire) pour la recherche d'arrivée. */
		public Vec3 inward() {
			return new Vec3(0.0, step, 0.0);
		}
	}

	/** Passage prévu : sens, tranche d'arrivée et position d'arrivée (repère local de la tranche d'arrivée). */
	public record Crossing(Direction direction, int destination, Vec3 arrival) {
	}

	/**
	 * Passage à faire depuis la tranche {@code slice} à l'y local {@code localY}, ou null (seuil non dépassé, tranche absente
	 * ou sans voisine).
	 */
	public static @Nullable Direction route(int slice, double localY, SpaceSlices.Range range) {
		if (!range.hasNeighbours(slice)) {
			return null;
		}
		if (localY > SpaceSlices.THRESHOLD) {
			return Direction.UP;
		}
		if (localY < -SpaceSlices.THRESHOLD) {
			return Direction.DOWN;
		}
		return null;
	}

	/**
	 * Passage qui concerne une entité à cet y local, seuil dépassé ou non : celui du côté de l'y (le plus proche des deux
	 * seuils, y ≥ 0 : vers le haut), si la tranche a des voisines ; sinon null. Pour l'approche et le préchargement, avec
	 * {@link #distanceToThreshold} et {@link Direction#step()}.
	 */
	public static @Nullable Direction routeFrom(int slice, double localY, SpaceSlices.Range range) {
		if (!range.hasNeighbours(slice)) {
			return null;
		}
		return localY >= 0.0 ? Direction.UP : Direction.DOWN;
	}

	/**
	 * Nombre de pas (signé, en tranches) du passage depuis l'y local {@code localY} de la tranche {@code slice}, seuil dépassé
	 * dans le sens {@code direction} :
	 * <ul>
	 *   <li>±1 : passage ordinaire, vers la voisine ;</li>
	 *   <li>au-delà de ±{@value #FAR_LIMIT} (entité restée loin dans l'ancien vide infini des tranches extrêmes : l'arrivée d'un
	 *       pas serait encore au-delà d'un seuil, et elle repasserait à chaque fin de délai), le nombre de tranches jusqu'à
	 *       celle qui possède le point ({@link SpaceSlices#ownerOf}, calculé en y local) : un seul saut, Y global gardé modulo la
	 *       hauteur de la boucle ;</li>
	 *   <li>sauf si cette tranche est, par la boucle, la tranche de départ elle-même : un saut dans son propre niveau n'est pas
	 *       un passage (pas de changement de dimension, {@code ShipTransfer} le refuse). Le saut s'arrête alors une tranche avant,
	 *       dans la voisine, au même point global ; il y est encore au-delà de son seuil dans le même sens, et un passage
	 *       ordinaire le ramène dans la tranche qui possède le point : deux passages au plus.</li>
	 * </ul>
	 * La tranche doit avoir des voisines ({@link SpaceSlices.Range#hasNeighbours}).
	 */
	public static int steps(int slice, Direction direction, double localY, SpaceSlices.Range range) {
		int step = direction.step();
		if (!(Math.abs(localY) > FAR_LIMIT)) {
			return step;
		}
		int owner = SpaceSlices.ownerOf(localY);
		if (Integer.signum(owner) != step) {
			return step;
		}
		if (range.wrap((long) slice + owner) == slice) {
			owner -= step;
		}
		return owner;
	}

	/**
	 * Tranche d'arrivée du passage depuis l'y local {@code localY} de la tranche {@code slice} : la voisine (boucle comprise),
	 * ou, pour une entité restée loin dans l'ancien vide, celle de son saut direct ({@link #steps}), ramenée dans la pile par
	 * la boucle ({@link SpaceSlices.Range#wrap}).
	 *
	 * @throws IllegalArgumentException si la tranche n'a pas de voisine dans la plage
	 */
	public static int destination(int slice, Direction direction, double localY, SpaceSlices.Range range) {
		if (!range.hasNeighbours(slice)) {
			throw new IllegalArgumentException("Pas de passage depuis la tranche " + slice + " dans " + range);
		}
		return range.wrap((long) slice + steps(slice, direction, localY, range));
	}

	/**
	 * Le passage ordinaire de la tranche {@code slice} dans le sens {@code direction} traverse la boucle (le Y global saute de
	 * toute sa hauteur). Outil de test et de diagnostic : le jeu n'en a pas besoin (la boucle est dans
	 * {@link SpaceSlices.Range#neighbour} et {@link SpaceSlices.Range#wrap}).
	 */
	public static boolean throughLoop(int slice, Direction direction, SpaceSlices.Range range) {
		return range.crossesLoop(slice, direction.step());
	}

	/** Seuil de départ du passage (y local dans la tranche de départ). */
	public static double threshold(Direction direction) {
		return direction.step() * (double) SpaceSlices.THRESHOLD;
	}

	/**
	 * Y local d'arrivée d'un passage ordinaire, d'un pas : repère de la tranche voisine (même Y global, sauf par la boucle).
	 * Outil de test et d'énoncé de l'invariant ci-dessus : le jeu passe par {@link #steps} et {@link #shiftY}.
	 */
	public static double mapY(Direction direction, double localY) {
		return shiftY(direction.step(), localY);
	}

	/** Y local d'arrivée d'un passage de {@code steps} pas ({@link #steps}) : {@code y − steps·PITCH}. */
	public static double shiftY(int steps, double localY) {
		return localY - steps * (double) SpaceSlices.PITCH;
	}

	/** Point d'arrivée d'un passage de {@code steps} pas : même x/z, y décalé d'autant de pas. */
	public static Vec3 map(int steps, Vec3 point) {
		return new Vec3(point.x, shiftY(steps, point.y), point.z);
	}

	/**
	 * Distance (blocs, ≥ 0) qui reste avant le seuil en se déplaçant dans le sens du passage ; 0 si le seuil est atteint
	 * ou dépassé.
	 */
	public static double distanceToThreshold(Direction direction, double localY) {
		return Math.max(0.0, direction == Direction.UP ? SpaceSlices.THRESHOLD - localY : localY + SpaceSlices.THRESHOLD);
	}

	/** Passage à faire depuis ce point (centre de masse ou pieds), ou null : {@link #route}, {@link #steps} et {@link #map} réunis. */
	public static @Nullable Crossing crossing(int slice, Vec3 point, SpaceSlices.Range range) {
		Direction direction = route(slice, point.y, range);
		if (direction == null) {
			return null;
		}
		int steps = steps(slice, direction, point.y, range);
		return new Crossing(direction, range.wrap((long) slice + steps), map(steps, point));
	}
}
