package com.spacecraft.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleFunction;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Avancement d'une foreuse (P9_DESIGN §7.2), pur, sur le modèle de la foreuse à main ({@code HandDrill#tick}) : le budget
 * du tick (unités de dureté) est appliqué au bloc le plus proche, l'excédent passe au suivant ; le temps de forage est
 * donc déterministe ({@code Σ dureté / débit}). Le bloc entamé reste prioritaire tant qu'il est candidat (un vaisseau qui
 * avance ne perd pas le travail fait). Un bloc abattu mais qui ne peut pas être cassé ({@link Outcome#BLOCKED} : cargo
 * plein) reste entièrement foré : il est cassé sans nouveau budget dès que la place revient. Le nombre de blocs cassés par tick
 * est borné ({@link ShipToolSettings#drillMaxBreaksPerTick}, 2026-12-16).
 */
public final class DrillProgress {
	private static final double EPSILON = 1.0e-9;

	/** Résultat de la casse d'un bloc abattu. */
	public enum Outcome {
		/** Cassé, butin rangé. */
		BROKEN,
		/** Refusé (mod de protection) : l'appelant le mémorise, le budget dépensé est perdu. */
		REFUSED,
		/** Impossible pour l'instant (butin sans place) : le forage s'arrête, le bloc reste abattu. */
		BLOCKED
	}

	@FunctionalInterface
	public interface Breaker {
		Outcome tryBreak(BlockPos pos);
	}

	/**
	 * @param broken  blocs cassés ce tick
	 * @param blocked arrêt sur un bloc qui ne peut pas être cassé
	 * @param working dernier bloc travaillé (effets), ou null
	 */
	public record Step(int broken, boolean blocked, @Nullable BlockPos working) {
	}

	private @Nullable BlockPos current;
	private double done;

	/** Bloc entamé, ou null. */
	public @Nullable BlockPos current() {
		return current;
	}

	/** Dureté déjà abattue sur le bloc entamé. */
	public double done() {
		return done;
	}

	public void reset() {
		current = null;
		done = 0.0;
	}

	/** {@link #advance(List, ToDoubleFunction, double, int, Breaker)} sans borne du nombre de blocs cassés. */
	public Step advance(List<BlockPos> ordered, ToDoubleFunction<BlockPos> hardness, double budget, Breaker breaker) {
		return advance(ordered, hardness, budget, Integer.MAX_VALUE, breaker);
	}

	/**
	 * Un tick de forage : {@code budget} unités de dureté sur {@code ordered} (candidats déjà triés, le plus proche en
	 * premier), en commençant par le bloc entamé s'il y figure encore. Au plus {@code maxBreaks} blocs cassés : le tick s'arrête
	 * au dernier, le budget restant est perdu (blocs de dureté nulle, qui ne coûtent rien au débit, 2026-12-16).
	 */
	public Step advance(List<BlockPos> ordered, ToDoubleFunction<BlockPos> hardness, double budget, int maxBreaks, Breaker breaker) {
		List<BlockPos> order = ordered;
		if (current != null) {
			int index = ordered.indexOf(current);
			if (index < 0) {
				reset();
			} else if (index > 0) {
				order = new ArrayList<>(ordered);
				order.remove(index);
				order.addFirst(current);
			}
		}
		int broken = 0;
		BlockPos working = null;
		double left = budget;
		for (BlockPos pos : order) {
			if (!pos.equals(current)) {
				if (left <= 0.0) {
					break;
				}
				current = pos.immutable();
				done = 0.0;
			}
			working = current;
			double total = Math.max(0.0, hardness.applyAsDouble(pos));
			double need = total - done;
			if (left + EPSILON < need) {
				done += left;
				left = 0.0;
				break;
			}
			left = Math.max(0.0, left - Math.max(0.0, need));
			done = total;
			switch (breaker.tryBreak(pos)) {
				case BROKEN -> {
					broken++;
					reset();
					if (broken >= maxBreaks) {
						return new Step(broken, false, working);
					}
				}
				case REFUSED -> reset();
				case BLOCKED -> {
					return new Step(broken, true, working);
				}
			}
		}
		return new Step(broken, false, working);
	}
}
