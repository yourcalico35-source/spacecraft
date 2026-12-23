package com.spacecraft.grid.staticgrid;

import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * Parcours en largeur plafonné des blocs membres d'une grille, à partir d'une block entity. Le monde
 * n'est vu qu'à travers une {@link Probe} (logique testable sans niveau) :
 * <ul>
 *   <li>une position dans un chunk inaccessible n'est jamais lue : son chunk entre dans la
 *       « frontière » de la grille, qui sera refaite quand il redeviendra accessible ;</li>
 *   <li>une position déjà indexée par une autre grille arrête le parcours : deux grilles ne se
 *       chevauchent jamais, donc une block entity n'appartient qu'à un seul réseau ; la grille
 *       rencontrée est signalée ({@link Result#touched()}) pour que l'appelant décide d'une fusion.</li>
 * </ul>
 *
 * @param <G> type des grilles (le gestionnaire passe {@link StaticGrid}, les tests ce qu'ils veulent)
 */
final class GridScan<G> {
	/** Position dans un chunk non accessible (non chargé ou hors de portée). */
	static final int INACCESSIBLE = -1;
	/** Bloc non membre (ou hors des limites de hauteur). */
	static final int NOT_MEMBER = 0;
	static final int MEMBER = 1;

	private static final Direction[] DIRECTIONS = Direction.values();

	private GridScan() {
	}

	/** Lecture du monde pour le parcours. */
	interface Probe<G> {
		/** {@link #MEMBER}, {@link #NOT_MEMBER} ou {@link #INACCESSIBLE}. */
		int probe(long pos);

		/** Grille qui indexe déjà cette position, ou null. */
		@Nullable G owner(long pos);
	}

	/**
	 * Résultat d'un parcours.
	 *
	 * @param members   positions de la grille, dans l'ordre du parcours (la semence en premier)
	 * @param chunks    chunks ({@link ChunkPos#pack}) contenant des membres
	 * @param frontier  chunks inaccessibles bordant la grille
	 * @param truncated vrai si le plafond a coupé le parcours
	 * @param touched   grilles existantes contre lesquelles le parcours s'est arrêté
	 */
	record Result<G>(LongList members, LongSet chunks, LongSet frontier, boolean truncated, Set<G> touched) {
	}

	/**
	 * Parcourt la composante de {@code start}. Une semence qui n'est pas elle-même membre (tag retiré
	 * par un pack de données) forme une grille à elle seule.
	 *
	 * @param cap nombre maximal de positions
	 * @return null si {@code start} est dans un chunk inaccessible (aucune grille ne doit être créée)
	 */
	static <G> @Nullable Result<G> scan(long start, int cap, Probe<G> probe) {
		int startState = probe.probe(start);
		if (startState == INACCESSIBLE) {
			return null;
		}
		LongOpenHashSet visited = new LongOpenHashSet();
		LongArrayList members = new LongArrayList();
		LongOpenHashSet chunks = new LongOpenHashSet();
		LongOpenHashSet frontier = new LongOpenHashSet();
		Set<G> touched = new ReferenceLinkedOpenHashSet<>();
		LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
		boolean truncated = false;

		visited.add(start);
		members.add(start);
		chunks.add(chunkOf(start));
		if (startState == MEMBER) {
			queue.enqueue(start);
		}
		while (!queue.isEmpty()) {
			long key = queue.dequeueLong();
			for (Direction direction : DIRECTIONS) {
				long neighbour = BlockPos.offset(key, direction);
				if (visited.contains(neighbour)) {
					continue;
				}
				int state = probe.probe(neighbour);
				if (state == INACCESSIBLE) {
					frontier.add(chunkOf(neighbour));
					continue;
				}
				if (state != MEMBER) {
					continue;
				}
				G owner = probe.owner(neighbour);
				if (owner != null) {
					touched.add(owner);
					continue;
				}
				if (members.size() >= cap) {
					truncated = true;
					continue;
				}
				visited.add(neighbour);
				members.add(neighbour);
				chunks.add(chunkOf(neighbour));
				queue.enqueue(neighbour);
			}
		}
		return new Result<>(members, chunks, frontier, truncated, touched);
	}

	static long chunkOf(long pos) {
		return ChunkPos.pack(BlockPos.getX(pos) >> 4, BlockPos.getZ(pos) >> 4);
	}
}
