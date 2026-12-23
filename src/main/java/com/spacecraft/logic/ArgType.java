package com.spacecraft.logic;

/**
 * Type d'argument déclaré par une action (P9_DESIGN §4.3) : aucun, booléen, nombre borné {@code [min, max]} ou texte
 * d'au plus {@code max} points de code.
 */
public record ArgType(ActionArg.Kind kind, double min, double max) {
	public static final ArgType NONE = new ArgType(ActionArg.Kind.NONE, 0.0, 0.0);
	public static final ArgType BOOL = new ArgType(ActionArg.Kind.BOOL, 0.0, 1.0);
	public static final ArgType TEXT = new ArgType(ActionArg.Kind.TEXT, 0.0, ActionArg.MAX_TEXT);

	public ArgType {
		if (!(min <= max) || !Double.isFinite(min) || !Double.isFinite(max)) {
			throw new IllegalArgumentException("bornes d'argument invalides : [" + min + ", " + max + "]");
		}
	}

	public static ArgType number(double min, double max) {
		return new ArgType(ActionArg.Kind.NUMBER, min, max);
	}

	/** L'argument est-il du bon type et dans les bornes ? */
	public boolean accepts(ActionArg arg) {
		if (arg.kind() != kind) {
			return false;
		}
		return switch (arg) {
			case ActionArg.Num num -> num.value() >= min && num.value() <= max;
			case ActionArg.Text text -> text.value().codePointCount(0, text.value().length()) <= max;
			default -> true;
		};
	}
}
