package com.spacecraft.logic.config;

import java.util.List;
import java.util.stream.Stream;

/**
 * Champs du schéma d'un bloc que l'écran générique sait reporter sur d'autres blocs du même type (P9_DESIGN §4.4,
 * {@link SettingsCopyService}). Déclarés par le bloc lui-même ({@link Configurable#copyable}), jamais déduits du schéma : un
 * champ-commande (« Démarrer », tir continu, « Attaché ») serait sinon copié par oubli, et mettrait la machine en route.
 * <ul>
 *   <li>{@code shared} : réglages communs, reportés par « Appliquer à tous » et par « Coller » ;</li>
 *   <li>{@code own} : rôle propre à la place du bloc, reporté par « Coller » seulement (le joueur choisit alors le bloc visé).</li>
 * </ul>
 * L'ordre des listes est l'ordre d'application : un champ dont les bornes dépendent d'un autre vient après lui.
 *
 * @param extra     libellés (clés) des réglages hors du schéma, collés avec {@code own} ({@link Configurable#copyExtra}) : listes
 *                  d'actions, filtre… L'infobulle de « Coller » les nomme
 * @param pasteNote ce qu'un collage fait de plus, dit avant ({@code clé}, infobulle de « Coller ») et après (bandeau : {@code clé.done},
 *                  ou {@code clé.partial} si une partie n'a pas pu être collée) : articulation verrouillée, programme ou minuterie
 *                  arrêtés. Vide : rien
 */
public record CopyableSettings(List<Integer> shared, List<Integer> own, List<String> extra, String pasteNote) {
	/** Rien à reporter : l'écran ne montre aucun bouton de copie. */
	public static final CopyableSettings NONE = new CopyableSettings(List.of(), List.of());

	public CopyableSettings {
		shared = List.copyOf(shared);
		own = List.copyOf(own);
		extra = List.copyOf(extra);
	}

	/** Des champs du schéma seulement. */
	public CopyableSettings(List<Integer> shared, List<Integer> own) {
		this(shared, own, List.of(), "");
	}

	/** Réglages propres à la place du bloc, « Coller » seulement, avec d'autres hors du schéma. */
	public static CopyableSettings own(List<Integer> own, String... extra) {
		return new CopyableSettings(List.of(), own, List.of(extra), "");
	}

	public boolean isEmpty() {
		return shared.isEmpty() && own.isEmpty() && extra.isEmpty();
	}

	/** Tous les champs, dans l'ordre d'application : communs, puis propres. */
	public List<Integer> all() {
		return Stream.concat(shared.stream(), own.stream()).toList();
	}
}
