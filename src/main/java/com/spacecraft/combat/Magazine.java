package com.spacecraft.combat;

import java.util.function.BooleanSupplier;

/**
 * Chargeur d'une arme (P9_DESIGN §8.2), pur : coups restants de l'objet de munition entamé. Un tir consomme un coup ; quand
 * la charge est vide, il entame l'objet suivant ({@code takeItem}, qui retire un objet de l'emplacement de l'arme) et le
 * convertit en {@code roundsPerItem} coups. Les coups entamés ne redeviennent jamais des objets : démonter l'arme rend ses
 * objets intacts, la charge entamée est perdue (aucune duplication possible).
 */
public final class Magazine {
	private final int roundsPerItem;
	private int rounds;

	public Magazine(int roundsPerItem) {
		if (roundsPerItem <= 0) {
			throw new IllegalArgumentException("coups par objet : " + roundsPerItem);
		}
		this.roundsPerItem = roundsPerItem;
	}

	public int roundsPerItem() {
		return roundsPerItem;
	}

	/** Coups restants de l'objet entamé (0 : aucun). */
	public int rounds() {
		return rounds;
	}

	/** Relecture (NBT) : bornée à [0, roundsPerItem]. */
	public void setRounds(int rounds) {
		this.rounds = Math.clamp(rounds, 0, roundsPerItem);
	}

	/**
	 * Un coup : entame un objet si la charge est vide ({@code takeItem} renvoie vrai s'il en a retiré un), puis consomme un
	 * coup. Faux sans munition (rien n'est modifié).
	 */
	public boolean fire(BooleanSupplier takeItem) {
		if (rounds == 0) {
			if (!takeItem.getAsBoolean()) {
				return false;
			}
			rounds = roundsPerItem;
		}
		rounds--;
		return true;
	}

	/** Coups disponibles : charge entamée plus {@code items} objets de l'emplacement. */
	public int available(int items) {
		return available(rounds, items, roundsPerItem);
	}

	public static int available(int rounds, int items, int roundsPerItem) {
		long total = (long) rounds + (long) Math.max(0, items) * roundsPerItem;
		return (int) Math.min(Integer.MAX_VALUE, total);
	}
}
