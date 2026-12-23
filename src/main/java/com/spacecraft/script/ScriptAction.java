package com.spacecraft.script;

/**
 * Action demandée par un programme ({@code act}, {@code gridact}) : cible, identifiant d'action et argument
 * ({@code nil}, booléen, nombre ou chaîne courte). Les actions d'un lancement sont mises de côté et exécutées par l'hôte à
 * la fin du lancement, s'il se termine sans erreur (tout ou rien).
 */
public record ScriptAction(Target target, String action, ScriptValue arg) {
	public sealed interface Target permits Block, Group, Grid {
	}

	/** Un bloc, par son identifiant stable. */
	public record Block(long id, String label) implements Target {
	}

	/** Les blocs d'un groupe (un seul appel, comme une liste d'actions). */
	public record Group(String name) implements Target {
	}

	/** La grille du programme (amortisseurs, verrouillage). */
	public record Grid() implements Target {
	}
}
