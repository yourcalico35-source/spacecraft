package com.spacecraft.logic.terminal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Groupe proposé au terminal de grille pour les blocs choisis (2026-12-21) : son nom et le nombre de blocs choisis qui y sont
 * déjà ({@code members}). Un clic l'ajoute à tous les blocs choisis, ou l'en retire quand tous y sont. Logique pure, testée
 * en JUnit ; dessinée côté client.
 */
public record GroupChoice(String name, int members) {
	/**
	 * Groupes de la construction pour les blocs choisis. {@code table} : table des groupes de l'en-tête
	 * ({@link TerminalHeader#groups}, au plus {@value TerminalHeader#MAX_GROUPS} : un bit du masque chacun) ; {@code masks} :
	 * masque des groupes de chaque bloc choisi ({@link TerminalEntry#groups}), aucun bloc : liste vide ; {@code needle} : texte du
	 * champ de groupe, qui ne garde que les noms qui le contiennent (sans casse, espaces rognés ; vide : tous).
	 *
	 * <p>Ordre : alphabétique sans casse (deux noms égaux à la casse près : l'ordre naturel). Le nombre de blocs choisis d'un
	 * groupe n'y entre pas : une pastille ne change pas de place quand le serveur répond à un clic, et un second clic au même
	 * endroit touche le même groupe.
	 */
	public static List<GroupChoice> of(List<String> table, int[] masks, String needle) {
		if (masks.length == 0) {
			return List.of();
		}
		String wanted = needle.strip().toLowerCase(Locale.ROOT);
		List<GroupChoice> choices = new ArrayList<>();
		int groups = Math.min(table.size(), TerminalHeader.MAX_GROUPS);
		for (int i = 0; i < groups; i++) {
			String name = table.get(i);
			if (!wanted.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(wanted)) {
				continue;
			}
			int members = 0;
			for (int mask : masks) {
				// Décalage non signé : le bit 31 est le bit de signe du masque.
				members += mask >>> i & 1;
			}
			choices.add(new GroupChoice(name, members));
		}
		choices.sort(Comparator.<GroupChoice, String>comparing(choice -> choice.name().toLowerCase(Locale.ROOT)).thenComparing(GroupChoice::name));
		return List.copyOf(choices);
	}
}
