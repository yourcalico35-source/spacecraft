package com.spacecraft.pressure;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.function.LongPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

/**
 * Solveur de pièces (P7_DESIGN §4.2), pur : parcours en largeur borné de l'air depuis une graine, à travers les faces non
 * étanches ({@link Airtightness#passageClosed}).
 *
 * <ul>
 *   <li><b>Fuite</b> : le parcours atteint une case exposée (ciel, vide, hors du vaisseau) ou dépasse le plafond de
 *       volume. Une fuite certaine l'emporte sur un parcours incomplet.</li>
 *   <li><b>Arrêt précoce</b> (D5) : après la fuite, on ne visite plus que les cases acceptées par {@code restrictAfterLeak}
 *       (les cases des pièces existantes) : le monde extérieur n'est jamais exploré au-delà de la fuite, et chaque ancienne
 *       case reliée est rattachée une seule fois, sans relancer de parcours.</li>
 *   <li><b>Incomplet</b> : une case dans un chunk inaccessible n'est jamais lue ; son chunk entre dans la frontière.</li>
 * </ul>
 * Une graine exposée donne aussitôt une pièce qui fuit (bouche à l'air libre : une seule lecture) ; sa brèche est
 * {@code (première case de pièce voisine, graine)}.
 */
public final class RoomSolver {
	private static final Direction[] DIRECTIONS = Direction.values();

	public enum Status {
		SEALED, LEAKING, INCOMPLETE
	}

	/**
	 * Résultat d'un parcours.
	 *
	 * @param cells    cases visitées (pièce étanche : toutes ses cases ; pièce qui fuit : celles visitées avant et après la fuite)
	 * @param reason   cause de la fuite, ou null
	 * @param breaches couples (case intérieure, case extérieure) de la brèche trouvée
	 * @param frontier chunks inaccessibles rencontrés ({@code ChunkPos#pack})
	 * @param probes   lectures de cases
	 */
	public record RoomScan(LongOpenHashSet cells, Status status, @Nullable LeakReason reason, LongArrayList breaches, LongOpenHashSet frontier,
		int probes) {
	}

	private RoomSolver() {
	}

	/**
	 * Parcours depuis {@code seed}. Null si la graine est une paroi (pas de pièce). Une graine dans un chunk inaccessible
	 * donne un parcours {@link Status#INCOMPLETE} sans case.
	 *
	 * @param cap               plafond de volume (cases)
	 * @param restrictAfterLeak cases encore visitables après une fuite
	 */
	public static @Nullable RoomScan scan(RoomSpace space, long seed, int cap, LongPredicate restrictAfterLeak) {
		LongOpenHashSet visited = new LongOpenHashSet();
		LongArrayList breaches = new LongArrayList(2);
		LongOpenHashSet frontier = new LongOpenHashSet();
		int probes = 1;
		if (space.probe(seed) == RoomSpace.UNKNOWN) {
			frontier.add(space.chunkOf(seed));
			return new RoomScan(visited, Status.INCOMPLETE, null, breaches, frontier, probes);
		}
		AirtightProfile seedProfile = space.profile();
		if (seedProfile.wall()) {
			return null;
		}
		boolean leaked = false;
		boolean incomplete = false;
		LeakReason reason = null;
		// Graine exposée (case d'un toit ou d'une paroi tout juste retirés, sortie de bouche à l'air libre) : la brèche est la
		// graine elle-même, vue depuis la première case de pièce qui la touche (direction du souffle).
		boolean seedExposed = space.exposed();
		if (seedExposed) {
			leaked = true;
			reason = space.exposedReason();
		}
		// File = cases visitées dans l'ordre de visite, avec leur profil (aucune relecture).
		LongArrayList order = new LongArrayList();
		ObjectArrayList<AirtightProfile> profiles = new ObjectArrayList<>();
		visited.add(seed);
		order.add(seed);
		profiles.add(seedProfile);
		for (int head = 0; head < order.size(); head++) {
			long cell = order.getLong(head);
			AirtightProfile profile = profiles.get(head);
			for (Direction direction : DIRECTIONS) {
				if (profile.sealed(direction)) {
					continue;
				}
				long next = BlockPos.offset(cell, direction);
				if (visited.contains(next) || leaked && !restrictAfterLeak.test(next)) {
					continue;
				}
				probes++;
				if (space.probe(next) == RoomSpace.UNKNOWN) {
					incomplete = true;
					frontier.add(space.chunkOf(next));
					continue;
				}
				AirtightProfile nextProfile = space.profile();
				if (Airtightness.passageClosed(profile, direction, nextProfile)) {
					continue;
				}
				if (!leaked) {
					if (space.exposed()) {
						leaked = true;
						reason = space.exposedReason();
						breaches.add(cell);
						breaches.add(next);
						continue;
					}
					if (visited.size() >= cap) {
						leaked = true;
						reason = LeakReason.TOO_LARGE;
						continue;
					}
				}
				visited.add(next);
				order.add(next);
				profiles.add(nextProfile);
				if (seedExposed && head == 0 && breaches.isEmpty()) {
					breaches.add(next);
					breaches.add(seed);
				}
			}
		}
		Status status = leaked ? Status.LEAKING : incomplete ? Status.INCOMPLETE : Status.SEALED;
		return new RoomScan(visited, status, reason, breaches, frontier, probes);
	}
}
