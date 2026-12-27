package com.spacecraft.logic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * État transitoire d'un poste de pilotage (P9_DESIGN §6.9), jamais sauvegardé, logique pure testée en JUnit :
 * <ul>
 *   <li>emplacement « équipé », barre et numéro en un seul nombre ({@code CockpitBlockEntity#slotId} ; −1 : aucun).
 *       Déclencher un emplacement {@code equip} l'équipe ; le redéclencher le range ; un autre emplacement {@code equip} le
 *       remplace ;</li>
 *   <li>cibles dont la gâchette est tenue ({@link Equippable#setTriggerHeld}) : {@link #apply} compare les cibles voulues à
 *       celles déjà tenues et ne prévient que celles qui changent (relâchées d'abord), par identité.</li>
 * </ul>
 *
 * @param <T> cible équipable
 */
public final class SeatControl<T> {
	public static final int NONE = -1;

	private int equipped = NONE;
	private final List<T> held = new ArrayList<>(2);

	/** Emplacement équipé, ou {@link #NONE}. */
	public int equipped() {
		return equipped;
	}

	/** Équipe l'emplacement, ou le range s'il l'était déjà ; renvoie l'emplacement équipé après coup. */
	public int toggle(int slot) {
		equipped = equipped == slot ? NONE : slot;
		return equipped;
	}

	/** Range l'équipement ; vrai s'il y en avait un. */
	public boolean unequip() {
		if (equipped == NONE) {
			return false;
		}
		equipped = NONE;
		return true;
	}

	/** Cibles dont la gâchette est tenue (vue non modifiable). */
	public List<T> held() {
		return Collections.unmodifiableList(held);
	}

	/**
	 * Gâchette tenue ({@code fire}) ou non sur les cibles {@code targets} : chaque cible qui n'est plus voulue est relâchée
	 * ({@code setHeld(cible, false)}), puis chaque nouvelle cible pressée ({@code setHeld(cible, true)}). Renvoie le nombre de
	 * changements.
	 */
	public int apply(boolean fire, List<? extends T> targets, BiConsumer<? super T, Boolean> setHeld) {
		Set<T> want = Collections.newSetFromMap(new IdentityHashMap<>());
		if (fire) {
			want.addAll(targets);
		}
		Set<T> had = Collections.newSetFromMap(new IdentityHashMap<>());
		had.addAll(held);
		int changes = 0;
		for (T target : held) {
			if (!want.contains(target)) {
				setHeld.accept(target, false);
				changes++;
			}
		}
		held.clear();
		if (fire) {
			Set<T> added = Collections.newSetFromMap(new IdentityHashMap<>());
			for (T target : targets) {
				if (!added.add(target)) {
					continue;
				}
				held.add(target);
				if (!had.contains(target)) {
					setHeld.accept(target, true);
					changes++;
				}
			}
		}
		return changes;
	}

	/** Relâche tout ; renvoie le nombre de cibles relâchées. */
	public int release(BiConsumer<? super T, Boolean> setHeld) {
		return apply(false, List.of(), setHeld);
	}
}
