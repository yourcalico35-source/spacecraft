package com.spacecraft.ship.dock;

import com.spacecraft.ship.math.BoxNeighbors;
import com.spacecraft.ship.math.PointGrid;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3dc;

/**
 * Connecteurs assez proches pour s'amarrer (logique pure, audit de sécurité de la 0.3.0) : partenaire de chacun, sans le comparer à tous
 * les autres. Le résultat est celui d'une comparaison de toutes les paires ({@code ConnectorPairsTest}) ; deux élagages :
 * <ol>
 *   <li>{@link #nearShips} écarte les vaisseaux sans voisin, vaisseau ou connecteur du monde ;</li>
 *   <li>{@link #match} ne compare que les faces voisines dans une grille du monde ({@link PointGrid}).</li>
 * </ol>
 */
final class ConnectorPairs {
	/** Rang de vaisseau d'un connecteur du monde. */
	static final int WORLD = -1;
	static final int NONE = -1;
	/** Marge entre la boîte d'un vaisseau et le centre d'un connecteur du monde voisin (blocs). */
	private static final double WORLD_MARGIN = 1.5;
	/** L'arrondi d'un écart égal à la marge n'écarte aucun vaisseau. */
	private static final double ROUNDING = 1.0e-6;

	/** Connecteur libre : rang de son vaisseau ({@link #WORLD} : monde), bloc (repère de sa grille), centre de la face avant (monde). */
	record Face(int ship, BlockPos pos, Vector3dc center) {
	}

	/** Reste de la condition « prêt », pour deux faces à portée de grilles voisines ({@code a < b}, rangs dans la liste). */
	@FunctionalInterface
	interface Rule {
		boolean ready(int a, int b);
	}

	private final List<AABB> ships;
	private final List<Face> faces;
	private final double maxDistance;
	private final Rule rule;
	private final double[] best;
	private final int[] partner;

	private ConnectorPairs(List<AABB> ships, List<Face> faces, double maxDistance, Rule rule) {
		this.ships = ships;
		this.faces = faces;
		this.maxDistance = maxDistance;
		this.rule = rule;
		best = new double[faces.size()];
		partner = new int[faces.size()];
		Arrays.fill(best, Double.MAX_VALUE);
		Arrays.fill(partner, NONE);
	}

	/**
	 * Vaisseaux (d'après leurs boîtes) qui peuvent avoir un partenaire : proches d'un autre, ou de la boîte qui entoure les connecteurs du
	 * monde {@code world}. Un vaisseau gardé à tort ne coûte que ses propres connecteurs.
	 */
	static boolean[] nearShips(List<AABB> ships, List<BlockPos> world) {
		boolean[] near = BoxNeighbors.anyClose(ships);
		if (world.isEmpty()) {
			return near;
		}
		int minX = Integer.MAX_VALUE;
		int minY = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxY = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (BlockPos pos : world) {
			minX = Math.min(minX, pos.getX());
			minY = Math.min(minY, pos.getY());
			minZ = Math.min(minZ, pos.getZ());
			maxX = Math.max(maxX, pos.getX());
			maxY = Math.max(maxY, pos.getY());
			maxZ = Math.max(maxZ, pos.getZ());
		}
		AABB around = new AABB(minX + 0.5, minY + 0.5, minZ + 0.5, maxX + 0.5, maxY + 0.5, maxZ + 0.5).inflate(WORLD_MARGIN + ROUNDING);
		for (int i = 0; i < near.length; i++) {
			near[i] |= around.intersects(ships.get(i));
		}
		return near;
	}

	/**
	 * Partenaire de chaque face (rang, ou {@link #NONE}) : parmi celles d'une autre grille, voisine, à {@code maxDistance} blocs au plus et
	 * que {@code rule} accepte, la plus proche ; à distance égale, la première de la liste. Deux faces ne font une paire que si chacune est
	 * le partenaire de l'autre.
	 */
	static int[] match(List<AABB> ships, List<Face> faces, double maxDistance, Rule rule) {
		ConnectorPairs pairs = new ConnectorPairs(ships, faces, maxDistance, rule);
		int count = faces.size();
		PointGrid grid = new PointGrid(count, i -> faces.get(i).center(), maxDistance);
		for (int i = 0; i < count; i++) {
			int face = i;
			// Un connecteur du monde n'a de partenaire que sur un vaisseau : la paire est comparée du côté du vaisseau, une seule fois.
			if (faces.get(i).ship() != WORLD) {
				grid.forNeighbors(faces.get(i).center(), other -> {
					if (other > face || faces.get(other).ship() == WORLD) {
						pairs.compare(Math.min(face, other), Math.max(face, other));
					}
				});
			}
		}
		return pairs.partner;
	}

	/** Compare deux faces, la première de la liste d'abord : l'ordre des appels ne change pas le résultat. */
	private void compare(int i, int j) {
		Face a = faces.get(i);
		Face b = faces.get(j);
		if (a.ship() == b.ship()) {
			return;
		}
		double distance = a.center().distance(b.center());
		if (distance <= maxDistance && near(a, b) && rule.ready(i, j)) {
			prefer(i, j, distance);
			prefer(j, i, distance);
		}
	}

	private void prefer(int face, int other, double distance) {
		if (distance < best[face] || distance == best[face] && other < partner[face]) {
			best[face] = distance;
			partner[face] = other;
		}
	}

	/** Grilles voisines : boîtes de deux vaisseaux, ou boîte d'un vaisseau et bloc du monde. */
	private boolean near(Face a, Face b) {
		if (a.ship() != WORLD && b.ship() != WORLD) {
			return BoxNeighbors.close(ships.get(a.ship()), ships.get(b.ship()));
		}
		return nearWorld(ships.get(a.ship() != WORLD ? a.ship() : b.ship()), a.ship() != WORLD ? b.pos() : a.pos());
	}

	/** Connecteur du monde assez proche de la boîte d'un vaisseau pour faire face à l'un de ses connecteurs. */
	static boolean nearWorld(AABB ship, BlockPos world) {
		return ship.inflate(WORLD_MARGIN).contains(world.getX() + 0.5, world.getY() + 0.5, world.getZ() + 0.5);
	}
}
