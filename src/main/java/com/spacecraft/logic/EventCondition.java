package com.spacecraft.logic;

import com.mojang.serialization.Codec;
import java.util.Locale;
import net.minecraft.util.StringRepresentable;

/**
 * Condition d'un contrôleur d'événements (P9_DESIGN §6.4), logique pure testée en JUnit : valeurs d'une propriété lues sur
 * les cibles, comparées à un seuil ({@code ≥} ou {@code ≤} ; une propriété booléenne vaut 0 ou 1), combinées par « au moins
 * une » ou « toutes ». Aucune valeur lue (cibles absentes, propriété non déclarée) : condition fausse.
 */
public final class EventCondition {
	public enum Comparator implements StringRepresentable {
		AT_LEAST, AT_MOST;

		public static final Codec<Comparator> CODEC = StringRepresentable.fromEnum(Comparator::values);

		public boolean test(double value, double threshold) {
			return this == AT_LEAST ? value >= threshold : value <= threshold;
		}

		@Override
		public String getSerializedName() {
			return name().toLowerCase(Locale.ROOT);
		}

		public static Comparator byIndex(int index) {
			return index == 1 ? AT_MOST : AT_LEAST;
		}
	}

	public enum Combine implements StringRepresentable {
		ANY, ALL;

		public static final Codec<Combine> CODEC = StringRepresentable.fromEnum(Combine::values);

		@Override
		public String getSerializedName() {
			return name().toLowerCase(Locale.ROOT);
		}

		public static Combine byIndex(int index) {
			return index == 1 ? ALL : ANY;
		}
	}

	/** Front d'une condition entre deux évaluations. */
	public enum Edge {
		NONE, RISING, FALLING;

		public static Edge of(boolean before, boolean now) {
			return before == now ? NONE : now ? RISING : FALLING;
		}
	}

	private EventCondition() {
	}

	/** Condition sur les {@code count} premières valeurs de {@code values}. */
	public static boolean evaluate(double[] values, int count, Comparator comparator, double threshold, Combine combine) {
		if (count <= 0) {
			return false;
		}
		for (int i = 0; i < count; i++) {
			boolean met = comparator.test(values[i], threshold);
			if (combine == Combine.ANY && met) {
				return true;
			}
			if (combine == Combine.ALL && !met) {
				return false;
			}
		}
		return combine == Combine.ALL;
	}
}
