package com.spacecraft.ship.assembly;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

/**
 * Connexité des blocs d'un vaisseau après un retrait (P8_DESIGN §6.2, D9), logique pure (JUnit {@code ShipConnectivityTest}).
 * Deux blocs sont reliés s'ils partagent une face (6 voisins), quelle que soit leur forme.
 *
 * <p><b>Parcours entrelacés</b> ({@link #afterRemoval}) : un front par graine (voisin occupé d'une case retirée), une case
 * par front à tour de rôle, étiquettes réunies (union-find) quand deux fronts se touchent. On s'arrête dès qu'il ne reste
 * qu'une étiquette active : les fronts restants se sont tous rejoints (pas de scission), ou les autres étiquettes sont
 * épuisées — chacune est alors un <em>morceau complet</em>, fermé (aucun voisin occupé hors d'elle). La dernière étiquette
 * active est le « reste », de taille {@code totalBlocks − Σ morceaux} ; si un morceau est au moins aussi grand que lui, le
 * reste est énuméré à son tour (au plus la taille de ce morceau), pour que l'appelant choisisse ce qui part. Coût : de
 * l'ordre de deux fois le plus petit morceau (les fronts avancent au même pas), quelques dizaines de cases sans scission.
 *
 * <p><b>Étiquetage complet</b> ({@link #components}) : O(N), pour les retraits groupés (plus de
 * {@code splitSeedLimit} graines) ou après un dépassement de budget.
 *
 * <p>Positions : {@code BlockPos#asLong}.
 */
public final class ShipConnectivity {
	private static final Direction[] DIRECTIONS = Direction.values();

	private ShipConnectivity() {
	}

	/** Cases du vaisseau : vrai si un bloc non vide occupe la position. */
	@FunctionalInterface
	public interface Cells {
		boolean occupied(long pos);
	}

	/**
	 * Résultat d'une vérification.
	 *
	 * @param pieces   morceaux complets (composantes fermées), dans l'ordre de leur épuisement
	 * @param rest     le reste énuméré (quand un morceau est au moins aussi grand que lui, ou quand toutes les étiquettes
	 *                 se sont épuisées : vide), ou null s'il n'a pas été énuméré : il est alors strictement plus grand que
	 *                 chaque morceau et reste dans le vaisseau
	 * @param restSize taille du reste ({@code totalBlocks − Σ morceaux} s'il n'est pas énuméré)
	 * @param complete faux si le budget de cases a été dépassé (rien n'est décidé : étiquetage complet à faire)
	 * @param visited  cases visitées (graines comprises)
	 */
	public record Result(List<LongOpenHashSet> pieces, @Nullable LongOpenHashSet rest, int restSize, boolean complete, int visited) {
		/** Au moins deux composantes : il faut scinder. */
		public boolean splits() {
			return complete && (pieces.size() > 1 || !pieces.isEmpty() && (rest == null ? restSize > 0 : !rest.isEmpty()));
		}

		/** Toutes les composantes énumérées (morceaux, puis le reste s'il l'est et n'est pas vide). */
		public List<LongOpenHashSet> enumerated() {
			List<LongOpenHashSet> all = new ArrayList<>(pieces);
			if (rest != null && !rest.isEmpty()) {
				all.add(rest);
			}
			return all;
		}
	}

	private static final Result NO_SPLIT = new Result(List.of(), null, 0, true, 0);

	/**
	 * Graines d'une vérification : voisins occupés des cases retirées, plus une case retirée de nouveau occupée (remplacée dans
	 * le même tick). Sans doublon, dans l'ordre de découverte.
	 */
	public static LongArrayList seeds(Cells cells, LongCollection removed) {
		LongOpenHashSet seen = new LongOpenHashSet();
		LongArrayList seeds = new LongArrayList();
		for (LongIterator it = removed.iterator(); it.hasNext(); ) {
			long pos = it.nextLong();
			if (cells.occupied(pos)) {
				if (seen.add(pos)) {
					seeds.add(pos);
				}
				continue;
			}
			for (Direction direction : DIRECTIONS) {
				long neighbor = BlockPos.offset(pos, direction);
				if (cells.occupied(neighbor) && seen.add(neighbor)) {
					seeds.add(neighbor);
				}
			}
		}
		return seeds;
	}

	/**
	 * Parcours entrelacés depuis les voisins des cases {@code removed} (voir la classe). Au plus une graine : aucune scission,
	 * rien n'est visité. Au-delà de {@code budget} cases visitées : résultat incomplet.
	 *
	 * @param totalBlocks nombre de blocs du vaisseau après le retrait
	 */
	public static Result afterRemoval(Cells cells, LongCollection removed, int totalBlocks, int budget) {
		LongArrayList seeds = seeds(cells, removed);
		return fromSeeds(cells, seeds, totalBlocks, budget);
	}

	/** Comme {@link #afterRemoval}, depuis des graines déjà calculées ({@link #seeds}). */
	public static Result fromSeeds(Cells cells, LongArrayList seeds, int totalBlocks, int budget) {
		int n = seeds.size();
		if (n <= 1) {
			return NO_SPLIT;
		}
		Fronts fronts = new Fronts(cells, seeds);
		int active = n;
		List<LongOpenHashSet> pieces = new ArrayList<>();
		int piecesSize = 0;
		// Une case par front à tour de rôle, tant qu'il reste plus d'une étiquette active.
		while (active > 1) {
			boolean progressed = false;
			for (int i = 0; i < n && active > 1; i++) {
				if (fronts.queues[i].isEmpty()) {
					continue;
				}
				progressed = true;
				int merges = fronts.expand(i);
				active -= merges;
				if (fronts.visited > budget) {
					return new Result(List.of(), null, 0, false, fronts.visited);
				}
				int root = fronts.find(i);
				if (fronts.pending[root] == 0 && !fronts.exhausted[root]) {
					fronts.exhausted[root] = true;
					active--;
					LongOpenHashSet piece = new LongOpenHashSet(fronts.cells[root]);
					pieces.add(piece);
					piecesSize += piece.size();
				}
			}
			if (!progressed) {
				break;
			}
		}
		int restRoot = -1;
		for (int i = 0; i < n; i++) {
			int root = fronts.find(i);
			if (!fronts.exhausted[root]) {
				restRoot = root;
				break;
			}
		}
		if (restRoot < 0) {
			// Toutes les étiquettes se sont épuisées : chaque composante est énumérée, le reste est vide.
			return new Result(pieces, new LongOpenHashSet(), 0, true, fronts.visited);
		}
		int restSize = Math.max(0, totalBlocks - piecesSize);
		int largest = 0;
		for (LongOpenHashSet piece : pieces) {
			largest = Math.max(largest, piece.size());
		}
		if (pieces.isEmpty() || largest < restSize) {
			return new Result(pieces, null, restSize, true, fronts.visited);
		}
		// Un morceau au moins aussi grand que le reste : on énumère le reste (même budget).
		while (fronts.pending[restRoot] > 0) {
			for (int i = 0; i < n; i++) {
				if (fronts.find(i) == restRoot && !fronts.queues[i].isEmpty()) {
					fronts.expand(i);
					if (fronts.visited > budget) {
						return new Result(List.of(), null, 0, false, fronts.visited);
					}
				}
			}
		}
		LongOpenHashSet rest = new LongOpenHashSet(fronts.cells[restRoot]);
		return new Result(pieces, rest, rest.size(), true, fronts.visited);
	}

	/** Fronts entrelacés : files par graine, propriétaire de chaque case, union-find des étiquettes. */
	private static final class Fronts {
		final Cells occupied;
		final LongArrayFIFOQueue[] queues;
		final int[] parent;
		/** Cases en file, par racine. */
		final int[] pending;
		final boolean[] exhausted;
		/** Cases de chaque racine (fusionnées à l'union). */
		final LongArrayList[] cells;
		final Long2IntOpenHashMap owner = new Long2IntOpenHashMap();
		int visited;

		Fronts(Cells occupied, LongArrayList seeds) {
			this.occupied = occupied;
			int n = seeds.size();
			queues = new LongArrayFIFOQueue[n];
			parent = new int[n];
			pending = new int[n];
			exhausted = new boolean[n];
			cells = new LongArrayList[n];
			owner.defaultReturnValue(-1);
			for (int i = 0; i < n; i++) {
				long seed = seeds.getLong(i);
				queues[i] = new LongArrayFIFOQueue();
				queues[i].enqueue(seed);
				parent[i] = i;
				pending[i] = 1;
				cells[i] = new LongArrayList();
				cells[i].add(seed);
				owner.put(seed, i);
			}
			visited = n;
		}

		int find(int i) {
			int root = i;
			while (parent[root] != root) {
				root = parent[root];
			}
			while (parent[i] != root) {
				int next = parent[i];
				parent[i] = root;
				i = next;
			}
			return root;
		}

		/** Réunit deux étiquettes ; vrai si elles étaient distinctes (une étiquette active de moins). */
		boolean union(int a, int b) {
			int ra = find(a);
			int rb = find(b);
			if (ra == rb) {
				return false;
			}
			// La plus grande liste de cases absorbe l'autre.
			if (cells[ra].size() < cells[rb].size()) {
				int swap = ra;
				ra = rb;
				rb = swap;
			}
			parent[rb] = ra;
			pending[ra] += pending[rb];
			pending[rb] = 0;
			cells[ra].addAll(cells[rb]);
			cells[rb] = null;
			return true;
		}

		/** Une case du front {@code i} : ses voisins occupés sont pris ou réunis. Renvoie le nombre d'unions faites. */
		int expand(int i) {
			long pos = queues[i].dequeueLong();
			pending[find(i)]--;
			int merges = 0;
			for (Direction direction : DIRECTIONS) {
				long neighbor = BlockPos.offset(pos, direction);
				int other = owner.get(neighbor);
				if (other >= 0) {
					if (union(i, other)) {
						merges++;
					}
					continue;
				}
				if (!occupied.occupied(neighbor)) {
					continue;
				}
				owner.put(neighbor, i);
				queues[i].enqueue(neighbor);
				int root = find(i);
				pending[root]++;
				cells[root].add(neighbor);
				visited++;
			}
			return merges;
		}
	}

	/**
	 * Étiquetage complet : composantes connexes de toutes les positions occupées données (O(N)). Les positions non occupées
	 * sont ignorées. Composantes dans l'ordre de leur première position.
	 */
	public static List<LongOpenHashSet> components(Cells cells, LongIterator positions) {
		LongOpenHashSet seen = new LongOpenHashSet();
		List<LongOpenHashSet> result = new ArrayList<>();
		LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
		while (positions.hasNext()) {
			long start = positions.nextLong();
			if (seen.contains(start) || !cells.occupied(start)) {
				continue;
			}
			LongOpenHashSet component = new LongOpenHashSet();
			seen.add(start);
			component.add(start);
			queue.enqueue(start);
			while (!queue.isEmpty()) {
				long pos = queue.dequeueLong();
				for (Direction direction : DIRECTIONS) {
					long neighbor = BlockPos.offset(pos, direction);
					if (!seen.contains(neighbor) && cells.occupied(neighbor)) {
						seen.add(neighbor);
						component.add(neighbor);
						queue.enqueue(neighbor);
					}
				}
			}
			result.add(component);
		}
		return result;
	}

	/** Plus petite position ({@code asLong}) d'une composante (critère d'égalité stable). */
	public static long minKey(LongOpenHashSet component) {
		long min = Long.MAX_VALUE;
		for (LongIterator it = component.iterator(); it.hasNext(); ) {
			min = Math.min(min, it.nextLong());
		}
		return min;
	}
}
