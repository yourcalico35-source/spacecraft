package com.spacecraft.script;

import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Fonctions intégrées du langage GS (liste fermée, P9_DESIGN §10.2) : nom, nombre d'arguments, coût en instructions.
 * Une fonction pure coûte {@value #CALL_COST} ; une fonction qui interroge le monde par {@link ScriptHost} coûte davantage
 * ({@value #HOST_COST} à {@value #COUNT_COST}, calibré sur son coût réel), plus un par élément de liste produit ou parcouru
 * et un par tranche de 32 caractères produits ; chaque action mise de côté coûte {@value #ACTION_COST} (vérification et
 * exécution), chaque bloc visé par une fonction d'écran {@value #SCREEN_COST}. La lecture d'un inventaire de plus de
 * {@value #SLOTS_PER_COST} emplacements se paie par tranche ({@link #extraSlotCost}). Aucune fonction n'accède au monde autrement que
 * par {@link ScriptHost}.
 */
public enum Builtin {
	// Blocs de la construction.
	BLOCK("block", 1, 1, Builtin.HOST_COST),
	GROUP("group", 1, 1, Builtin.HOST_COST),
	BLOCKS("blocks", 1, 1, Builtin.HOST_COST),
	ME("me", 0, 0),
	NAME("name", 1, 1, Builtin.HOST_COST),
	KIND("kind", 1, 1, Builtin.HOST_COST),
	EXISTS("exists", 1, 1, Builtin.HOST_COST),
	// Lecture et action.
	GET("get", 2, 2, Builtin.PROPERTY_COST),
	COUNT("count", 2, 2, Builtin.CALL_COST),
	ACT("act", 2, 3, Builtin.CALL_COST),
	GRID("grid", 1, 1, Builtin.PROPERTY_COST),
	GRIDACT("gridact", 1, 2, Builtin.CALL_COST),
	// Tri et fabrication (2026-12-23) : noms non réservés, un ancien programme peut les donner à ses variables.
	CRAFT("craft", 3, 3, Builtin.CALL_COST, false),
	QUEUED("queued", 2, 2, Builtin.CALL_COST, false),
	FILTERED("filtered", 2, 2, Builtin.HOST_COST, false),
	// Écrans (2026-12-24) : noms non réservés, pour la même raison.
	WRITE("write", 2, 9, Builtin.CALL_COST, false),
	BAR("bar", 2, 2, Builtin.CALL_COST, false),
	COLOR("color", 2, 2, Builtin.CALL_COST, false),
	SIZE("size", 2, 2, Builtin.CALL_COST, false),
	CLEAR("clear", 1, 1, Builtin.CALL_COST, false),
	// Exécution.
	ARG("arg", 0, 0),
	TICK("tick", 0, 0),
	ECHO("echo", 1, 8),
	// Mathématiques.
	ABS("abs", 1, 1),
	MIN("min", 1, 8),
	MAX("max", 1, 8),
	FLOOR("floor", 1, 1),
	CEIL("ceil", 1, 1),
	ROUND("round", 1, 2),
	SQRT("sqrt", 1, 1),
	POW("pow", 2, 2),
	SIN("sin", 1, 1),
	COS("cos", 1, 1),
	TAN("tan", 1, 1),
	ATAN2("atan2", 2, 2),
	PI("pi", 0, 0),
	CLAMP("clamp", 3, 3),
	// Chaînes, listes et types.
	LEN("len", 1, 1),
	STR("str", 1, 1),
	NUM("num", 1, 1),
	SUB("sub", 2, 3),
	FIND("find", 2, 2),
	SPLIT("split", 2, 2),
	TYPEOF("typeof", 1, 1);

	/** Coût d'un appel de fonction pure (instructions). */
	public static final int CALL_COST = 5;
	/** Coût d'une question simple à l'hôte (bloc, groupe, nom, type, existence). */
	public static final int HOST_COST = 10;
	/** Coût de la lecture d'une propriété (bloc ou grille). */
	public static final int PROPERTY_COST = 20;
	/** Coût de {@code count} et de {@code queued} par bloc compté (parcours d'un inventaire). */
	public static final int COUNT_COST = 30;
	/** Emplacements lus pour le prix d'une lecture : ceux d'un grand coffre. Un inventaire plus grand paie chaque tranche entamée. */
	public static final int SLOTS_PER_COST = 54;
	/** Coût de chaque action mise de côté par {@code act} / {@code gridact}. */
	public static final int ACTION_COST = 20;
	/** Coût, pour une fonction d'écran, de chaque bloc visé (écran ou non). */
	public static final int SCREEN_COST = 5;

	private static final Map<String, Builtin> BY_NAME = new HashMap<>();

	static {
		for (Builtin builtin : values()) {
			BY_NAME.put(builtin.id, builtin);
		}
	}

	private final String id;
	private final int minArgs;
	private final int maxArgs;
	private final int cost;
	private final boolean reserved;

	Builtin(String id, int minArgs, int maxArgs) {
		this(id, minArgs, maxArgs, CALL_COST);
	}

	Builtin(String id, int minArgs, int maxArgs, int cost) {
		this(id, minArgs, maxArgs, cost, true);
	}

	Builtin(String id, int minArgs, int maxArgs, int cost, boolean reserved) {
		this.id = id;
		this.minArgs = minArgs;
		this.maxArgs = maxArgs;
		this.cost = cost;
		this.reserved = reserved;
	}

	/**
	 * Surplus d'une lecture de coût {@code cost} qui parcourt un inventaire de {@code slots} emplacements : ce coût pour chaque tranche de
	 * {@value #SLOTS_PER_COST} entamée après la première ; nul jusqu'à {@value #SLOTS_PER_COST} emplacements.
	 */
	public static int extraSlotCost(int cost, int slots) {
		return cost * Math.max(0, Math.ceilDiv(slots, SLOTS_PER_COST) - 1);
	}

	/** Coût de base d'un appel (instructions). */
	public int cost() {
		return cost;
	}

	public String id() {
		return id;
	}

	public int minArgs() {
		return minArgs;
	}

	public int maxArgs() {
		return maxArgs;
	}

	/** Fonction de ce nom (exact, minuscules), ou null. */
	public static @Nullable Builtin byName(String name) {
		return BY_NAME.get(name);
	}

	/**
	 * Le nom est-il réservé (pas de variable de ce nom) ? Les fonctions ajoutées après la première version du langage ne le sont pas :
	 * un nom suivi d'une parenthèse est toujours un appel, et les programmes déjà écrits continuent de se compiler.
	 */
	public static boolean isReserved(String name) {
		Builtin builtin = BY_NAME.get(name);
		return builtin != null && builtin.reserved;
	}

	/** Noms de toutes les fonctions (coloration de l'éditeur, documentation). */
	public static java.util.Set<String> names() {
		return java.util.Collections.unmodifiableSet(BY_NAME.keySet());
	}
}
