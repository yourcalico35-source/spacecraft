package com.spacecraft.ship.dock;

import com.spacecraft.ship.dock.DockingService.LinkKey;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Relevé des liens d'une validation ({@link DockingService}) : quels liens comptent, et avec qui. Les groupes sont recomposés quand il
 * diffère du précédent, dans n'importe quel ordre : c'est ce qu'il dit qui est comparé, pas la suite des liens.
 *
 * <p>Fait à chaque tick pour tous les liens du niveau : les clés et les entrées du relevé précédent resservent tant que les liens se
 * suivent comme lui, et un tick où rien ne change n'alloue rien ni ne refait aucun ensemble.
 */
final class LinkSignature {
	/** Ce qu'un lien apporte à la composition des groupes. */
	enum State {
		/** Retenu : le partenaire, son chunk ou la block entity de sa base n'est pas là. */
		HELD,
		/** Actif avec un vaisseau. */
		SHIP,
		/** Actif avec un connecteur du monde. */
		WORLD,
		/** Actif avec une base d'articulation du monde. */
		WORLD_JOINT
	}

	private record Entry(LinkKey key, State state, @Nullable UUID partner) {
	}

	private List<Entry> last = new ArrayList<>();
	private List<Entry> current = new ArrayList<>();
	/** Le relevé en cours reprend, jusqu'ici, les entrées du précédent dans le même ordre. */
	private boolean same;
	/** Liens actifs (pas les retenus) au dernier relevé fini, moins ceux des vaisseaux oubliés depuis ({@link #forget}). */
	private final Set<LinkKey> active = new HashSet<>();
	private boolean forgotten;

	/** Début d'un relevé ; un relevé interrompu avant sa fin est oublié. */
	void begin() {
		current.clear();
		same = true;
	}

	/** Identité du lien examiné, avant {@link #add} s'il compte. */
	LinkKey key(UUID ship, DockLink.Kind kind, BlockPos selfPos) {
		Entry expected = expected();
		return expected != null && expected.key.kind() == kind && expected.key.ship().equals(ship) && expected.key.selfPos().equals(selfPos)
			? expected.key : new LinkKey(ship, kind, selfPos);
	}

	/** Le lien compte : retenu, ou actif avec {@code partner} (null : le monde). */
	void add(LinkKey key, State state, @Nullable UUID partner) {
		Entry expected = expected();
		if (expected != null && expected.state == state && expected.key.equals(key) && Objects.equals(expected.partner, partner)) {
			current.add(expected);
		} else {
			current.add(new Entry(key, state, partner));
			same = false;
		}
	}

	/** Entrée du relevé précédent au même rang, ou null. */
	private @Nullable Entry expected() {
		return current.size() < last.size() ? last.get(current.size()) : null;
	}

	/** Fin du relevé : vrai s'il ne dit pas la même chose que le précédent. */
	boolean end() {
		boolean identical = same && current.size() == last.size();
		boolean changed = !identical && !new HashSet<>(current).equals(new HashSet<>(last));
		if (!identical || forgotten) {
			forgotten = false;
			active.clear();
			for (Entry entry : current) {
				if (entry.state != State.HELD) {
					active.add(entry.key);
				}
			}
		}
		List<Entry> spare = last;
		last = current;
		current = spare;
		return changed;
	}

	/** Le lien était-il actif au dernier relevé fini ? Pendant un relevé, c'est donc le précédent qui répond. */
	boolean isActive(LinkKey key) {
		return active.contains(key);
	}

	/** Vaisseau déchargé : ses liens ne comptent plus comme actifs jusqu'au prochain relevé, sans que cela change le relevé. */
	void forget(UUID ship) {
		forgotten |= active.removeIf(key -> key.ship().equals(ship));
	}
}
