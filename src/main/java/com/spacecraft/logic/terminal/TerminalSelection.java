package com.spacecraft.logic.terminal;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * Blocs choisis dans la liste du terminal de grille (2026-12-21), par identifiant de bloc :
 * <ul>
 *   <li>clic simple : ce bloc seul, qui devient l'ancre ;</li>
 *   <li>Ctrl+clic : ajoute ou retire la ligne, qui devient l'ancre ;</li>
 *   <li>Maj+clic : plage de l'ancre à la ligne dans la liste affichée, bornes comprises ; elle remplace la sélection (Ctrl+Maj
 *       l'ajoute) et l'ancre ne bouge pas. Sans ancre affichée, la plage se réduit à la ligne, qui devient l'ancre : un clic
 *       simple (avec Ctrl : la ligne s'ajoute) ;</li>
 *   <li>groupe entier ({@link #select}) : ses lignes affichées remplacent la sélection, la première devient l'ancre.</li>
 * </ul>
 * La sélection reste un sous-ensemble de la liste affichée : {@link #retain} oublie, à chaque recalcul de la liste, les blocs
 * disparus ou filtrés, qui ne reviennent pas d'eux-mêmes. Au plus {@code max} blocs : au-delà, une plage s'arrête aux lignes
 * les plus proches de l'ancre et un ajout est ignoré. Logique pure, testée en JUnit ; tenue par l'écran, côté client.
 */
public final class TerminalSelection {
	/** Pas d'ancre (un identifiant de bloc n'est jamais nul). */
	private static final long NONE = 0L;

	private final int max;
	private LongOpenHashSet selected = new LongOpenHashSet();
	private long anchor = NONE;

	/** Sélection vide d'au plus {@code max} blocs (au moins un). */
	public TerminalSelection(int max) {
		this.max = Math.max(1, max);
	}

	/**
	 * Clic sur la ligne {@code index} de la liste affichée {@code shown} (identifiants des blocs, dans l'ordre affiché), avec
	 * Ctrl ou Maj tenus. Hors de la liste : rien.
	 */
	public void click(long[] shown, int index, boolean control, boolean shift) {
		if (index < 0 || index >= shown.length) {
			return;
		}
		long id = shown[index];
		int from = shift ? indexOf(shown, anchor) : -1;
		if (from >= 0) {
			if (!control) {
				selected.clear();
			}
			// De l'ancre vers la ligne : si la borne est atteinte, ce sont les lignes les plus proches de l'ancre qui restent.
			int step = index < from ? -1 : 1;
			for (int i = from; i != index + step; i += step) {
				add(shown[i]);
			}
			return;
		}
		if (!control) {
			selected.clear();
			selected.add(id);
		} else if (shift) {
			if (!add(id)) {
				return;
			}
		} else if (!selected.remove(id) && !add(id)) {
			// Sélection pleine : l'ajout est ignoré, l'ancre reste.
			return;
		}
		anchor = id;
	}

	/** Choisit les blocs {@code ids} et eux seuls (lignes affichées d'un groupe, dans l'ordre) ; le premier devient l'ancre. */
	public void select(long[] ids) {
		selected.clear();
		for (long id : ids) {
			add(id);
		}
		anchor = ids.length == 0 ? NONE : ids[0];
	}

	/**
	 * Ne garde que les blocs de la liste affichée {@code shown} ; l'ancre est oubliée si sa ligne n'y est plus. Vrai si la
	 * sélection a changé.
	 */
	public boolean retain(long[] shown) {
		if (selected.isEmpty() && anchor == NONE) {
			return false;
		}
		LongOpenHashSet kept = new LongOpenHashSet(selected.size());
		boolean anchorShown = false;
		for (long id : shown) {
			if (id == anchor) {
				anchorShown = true;
			}
			if (selected.contains(id)) {
				kept.add(id);
			}
		}
		if (!anchorShown) {
			anchor = NONE;
		}
		boolean changed = kept.size() != selected.size();
		selected = kept;
		return changed;
	}

	public boolean contains(long blockId) {
		return selected.contains(blockId);
	}

	public int size() {
		return selected.size();
	}

	public boolean isEmpty() {
		return selected.isEmpty();
	}

	/** Identifiant du bloc de l'ancre, ou 0 : aucune (tests). */
	public long anchor() {
		return anchor;
	}

	/** Ajoute le bloc s'il reste de la place ; vrai s'il est choisi à la sortie. */
	private boolean add(long id) {
		return selected.contains(id) || (selected.size() < max && selected.add(id));
	}

	/** Ligne du bloc {@code id} dans la liste affichée, ou −1 (pas d'ancre, ou ancre non affichée). */
	private static int indexOf(long[] shown, long id) {
		if (id == NONE) {
			return -1;
		}
		for (int i = 0; i < shown.length; i++) {
			if (shown[i] == id) {
				return i;
			}
		}
		return -1;
	}
}
