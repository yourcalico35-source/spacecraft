package com.spacecraft.script;

import java.util.ArrayList;
import java.util.List;

/**
 * Erreur d'un programme GS (P9_DESIGN §10.2) : analyse (compilation), exécution, quota dépassé, ou erreur interne (bogue de
 * l'interpréteur ou de l'hôte, jamais propagée au tick du serveur). Position 1-based dans la source (ligne, colonne ; 0 si
 * inconnue), clé de traduction {@code script.spacecraft.error.<key>} et arguments en texte brut (au plus {@value #MAX_ARGS},
 * {@value #MAX_ARG_LENGTH} caractères chacun).
 *
 * <p>Exception sans pile (aucun coût de capture) : un programme malveillant qui échoue à chaque tick ne coûte rien de plus.
 */
public final class ScriptError extends RuntimeException {
	public enum Kind {
		/** Erreur d'analyse : le programme ne s'exécute pas. */
		COMPILE,
		/** Erreur d'exécution (type, division par zéro, action inconnue…). */
		RUNTIME,
		/** Quota dépassé (instructions, actions, écrans, mémoire). */
		QUOTA,
		/** Erreur inattendue de l'interpréteur ou de l'hôte (journalisée par l'appelant). */
		INTERNAL
	}

	public static final int MAX_ARGS = 4;
	public static final int MAX_ARG_LENGTH = 64;
	public static final String PREFIX = "script.spacecraft.error.";

	// --- Analyse ---------------------------------------------------------------------------------------------------
	public static final String SOURCE_TOO_LONG = "source_too_long";
	public static final String TOO_MANY_LINES = "too_many_lines";
	public static final String UNEXPECTED_CHAR = "unexpected_char";
	public static final String UNTERMINATED_STRING = "unterminated_string";
	public static final String BAD_ESCAPE = "bad_escape";
	public static final String LITERAL_TOO_LONG = "literal_too_long";
	public static final String BAD_NUMBER = "bad_number";
	public static final String IDENTIFIER_TOO_LONG = "identifier_too_long";
	public static final String EXPECTED = "expected";
	public static final String UNEXPECTED_END = "unexpected_end";
	public static final String UNCLOSED = "unclosed";
	public static final String STATEMENT_EXPECTED = "statement_expected";
	public static final String NAME_EXPECTED = "name_expected";
	public static final String EXPRESSION_EXPECTED = "expression_expected";
	public static final String TOO_DEEP = "too_deep";
	public static final String TOO_COMPLEX = "too_complex";
	public static final String UNDECLARED = "undeclared";
	public static final String ALREADY_DECLARED = "already_declared";
	public static final String RESERVED_NAME = "reserved_name";
	public static final String UNKNOWN_FUNCTION = "unknown_function";
	public static final String ARITY = "arity";
	public static final String PERSIST_TOP_LEVEL = "persist_top_level";
	public static final String TOO_MANY_PERSIST = "too_many_persist";
	public static final String TOO_MANY_VARIABLES = "too_many_variables";
	public static final String OUTSIDE_LOOP = "outside_loop";
	public static final String CHAINED_COMPARISON = "chained_comparison";
	// --- Exécution -------------------------------------------------------------------------------------------------
	public static final String TYPE_MISMATCH = "type_mismatch";
	public static final String BAD_ARGUMENT = "bad_argument";
	public static final String DIVISION_BY_ZERO = "division_by_zero";
	public static final String NOT_FINITE = "not_finite";
	public static final String STRING_TOO_LONG = "string_too_long";
	public static final String BAD_STEP = "bad_step";
	public static final String NOT_INDEXABLE = "not_indexable";
	public static final String BAD_INDEX = "bad_index";
	public static final String NOT_ITERABLE = "not_iterable";
	public static final String UNKNOWN_ACTION = "unknown_action";
	public static final String BAD_ACTION_ARG = "bad_action_arg";
	/** Action déclarée mais réservée aux joueurs (terminal, barre d'outils, panneau de boutons) : {@code add_head}. */
	public static final String PLAYER_ONLY_ACTION = "player_only_action";
	public static final String PERSIST_TYPE = "persist_type";
	/** Écran {@code nil} : en général, le nom donné à {@code block} n'est celui d'aucun bloc. */
	public static final String SCREEN_MISSING = "screen_missing";
	public static final String NOT_A_SCREEN = "not_a_screen";
	public static final String UNKNOWN_COLOR = "unknown_color";
	// --- Quotas ----------------------------------------------------------------------------------------------------
	public static final String TOO_MANY_STEPS = "too_many_steps";
	public static final String TOO_MANY_ACTIONS = "too_many_actions";
	public static final String TOO_MANY_SCREENS = "too_many_screens";
	public static final String OUT_OF_MEMORY = "out_of_memory";
	// --- Interne ---------------------------------------------------------------------------------------------------
	public static final String INTERNAL_ERROR = "internal";

	/** Toutes les clés (traductions vérifiées par un test). */
	public static final List<String> ALL_KEYS = List.of(SOURCE_TOO_LONG, TOO_MANY_LINES, UNEXPECTED_CHAR, UNTERMINATED_STRING, BAD_ESCAPE,
		LITERAL_TOO_LONG, BAD_NUMBER, IDENTIFIER_TOO_LONG, EXPECTED, UNEXPECTED_END, UNCLOSED, STATEMENT_EXPECTED, NAME_EXPECTED, EXPRESSION_EXPECTED,
		TOO_DEEP, TOO_COMPLEX, UNDECLARED, ALREADY_DECLARED, RESERVED_NAME, UNKNOWN_FUNCTION, ARITY, PERSIST_TOP_LEVEL, TOO_MANY_PERSIST,
		TOO_MANY_VARIABLES, OUTSIDE_LOOP, CHAINED_COMPARISON, TYPE_MISMATCH, BAD_ARGUMENT, DIVISION_BY_ZERO, NOT_FINITE, STRING_TOO_LONG,
		BAD_STEP, NOT_INDEXABLE, BAD_INDEX, NOT_ITERABLE, UNKNOWN_ACTION, BAD_ACTION_ARG, PLAYER_ONLY_ACTION, PERSIST_TYPE, SCREEN_MISSING, NOT_A_SCREEN,
		UNKNOWN_COLOR, TOO_MANY_STEPS, TOO_MANY_ACTIONS, TOO_MANY_SCREENS, OUT_OF_MEMORY, INTERNAL_ERROR);

	private final Kind kind;
	private final int line;
	private final int column;
	private final String key;
	private final List<String> args;

	public ScriptError(Kind kind, int line, int column, String key, Object... args) {
		this(kind, line, column, key, toStrings(args));
	}

	public ScriptError(Kind kind, int line, int column, String key, List<String> args) {
		super(null, null, false, false);
		this.kind = kind;
		this.line = Math.max(0, line);
		this.column = Math.max(0, column);
		this.key = key;
		this.args = clip(args);
	}

	private static List<String> toStrings(Object[] args) {
		List<String> result = new ArrayList<>(args.length);
		for (Object arg : args) {
			result.add(String.valueOf(arg));
		}
		return result;
	}

	private static List<String> clip(List<String> args) {
		List<String> result = new ArrayList<>(Math.min(args.size(), MAX_ARGS));
		for (int i = 0; i < args.size() && i < MAX_ARGS; i++) {
			String arg = args.get(i) == null ? "" : args.get(i);
			result.add(arg.length() > MAX_ARG_LENGTH ? arg.substring(0, MAX_ARG_LENGTH - 1) + "…" : arg);
		}
		return List.copyOf(result);
	}

	public Kind kind() {
		return kind;
	}

	public int line() {
		return line;
	}

	public int column() {
		return column;
	}

	public String key() {
		return key;
	}

	public List<String> args() {
		return args;
	}

	/** Clé de traduction complète. */
	public String translationKey() {
		return PREFIX + key;
	}

	@Override
	public String getMessage() {
		return kind + " " + line + ":" + column + " " + key + (args.isEmpty() ? "" : " " + args);
	}
}
