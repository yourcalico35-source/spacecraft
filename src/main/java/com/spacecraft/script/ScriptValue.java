package com.spacecraft.script;

import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Valeur du langage GS : {@code nil}, booléen, nombre (double fini), chaîne (bornée), référence de bloc (identifiant
 * stable et libellé) ou liste (en lecture seule, produite par les fonctions intégrées seulement : {@code group},
 * {@code blocks}, {@code split}). Vérité à la Lua : seuls {@code nil} et {@code false} sont faux.
 */
public sealed interface ScriptValue permits ScriptValue.Nil, ScriptValue.Bool, ScriptValue.Num, ScriptValue.Str, ScriptValue.Ref,
		ScriptValue.ListValue {
	Nil NIL = new Nil();
	Bool TRUE = new Bool(true);
	Bool FALSE = new Bool(false);

	/** Nom du type ({@code typeof}, messages d'erreur). */
	String typeName();

	record Nil() implements ScriptValue {
		@Override
		public String typeName() {
			return "nil";
		}
	}

	record Bool(boolean value) implements ScriptValue {
		@Override
		public String typeName() {
			return "boolean";
		}
	}

	/** Nombre fini (l'interpréteur refuse tout résultat infini ou indéfini). */
	record Num(double value) implements ScriptValue {
		@Override
		public String typeName() {
			return "number";
		}
	}

	record Str(String value) implements ScriptValue {
		@Override
		public String typeName() {
			return "string";
		}
	}

	/** Bloc de la construction : identifiant stable ({@code block_id}) et libellé (nom donné, sinon type de bloc). */
	record Ref(long id, String label) implements ScriptValue {
		@Override
		public String typeName() {
			return "block";
		}
	}

	/**
	 * Liste immuable ; {@code group} : nom du groupe d'origine ({@code group(nom)}), qui permet à {@code act} de viser le
	 * groupe d'un seul appel.
	 */
	record ListValue(List<ScriptValue> items, @Nullable String group) implements ScriptValue {
		public ListValue {
			items = List.copyOf(items);
		}

		@Override
		public String typeName() {
			return "list";
		}
	}

	static Bool of(boolean value) {
		return value ? TRUE : FALSE;
	}

	/** Vérité : tout sauf {@code nil} et {@code false}. */
	static boolean truthy(ScriptValue value) {
		return !(value instanceof Nil) && !(value instanceof Bool bool && !bool.value());
	}

	/** Égalité du langage : même type et même valeur (références par identifiant, listes par identité). */
	static boolean equal(ScriptValue a, ScriptValue b) {
		return switch (a) {
			case Nil nil -> b instanceof Nil;
			case Bool x -> b instanceof Bool y && x.value() == y.value();
			case Num x -> b instanceof Num y && x.value() == y.value();
			case Str x -> b instanceof Str y && x.value().equals(y.value());
			case Ref x -> b instanceof Ref y && x.id() == y.id();
			case ListValue x -> a == b;
		};
	}

	/** Texte d'une valeur ({@code str}, {@code echo}, concaténation). */
	static String display(ScriptValue value) {
		return switch (value) {
			case Nil nil -> "nil";
			case Bool bool -> bool.value() ? "true" : "false";
			case Num num -> formatNumber(num.value());
			case Str str -> str.value();
			case Ref ref -> "[" + ref.label() + "]";
			case ListValue list -> "[list:" + list.items().size() + "]";
		};
	}

	/**
	 * Nombre écrit de façon déterministe : entier sans décimale, sinon au plus 10 chiffres significatifs sans zéros
	 * inutiles ({@code 0.1 + 0.2} donne {@code 0.3}), notation scientifique pour les très grands et très petits.
	 */
	static String formatNumber(double value) {
		if (value == Math.rint(value) && Math.abs(value) < 1.0e15) {
			return Long.toString((long) value);
		}
		double abs = Math.abs(value);
		if (abs >= 1.0e15 || abs < 1.0e-6) {
			String s = String.format(Locale.ROOT, "%.6e", value);
			int e = s.indexOf('e');
			String mantissa = stripZeros(s.substring(0, e));
			return mantissa + s.substring(e);
		}
		java.math.BigDecimal decimal = new java.math.BigDecimal(value).round(new java.math.MathContext(10));
		return stripZeros(decimal.toPlainString());
	}

	private static String stripZeros(String text) {
		if (text.indexOf('.') < 0) {
			return text;
		}
		int end = text.length();
		while (end > 0 && text.charAt(end - 1) == '0') {
			end--;
		}
		if (end > 0 && text.charAt(end - 1) == '.') {
			end--;
		}
		return text.substring(0, end);
	}
}
