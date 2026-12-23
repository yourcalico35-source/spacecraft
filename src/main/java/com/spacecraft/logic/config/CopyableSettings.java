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
 */
public record CopyableSettings(List<Integer> shared, List<Integer> own) {
	/** Rien à reporter : l'écran ne montre aucun bouton de copie. */
	public static final CopyableSettings NONE = new CopyableSettings(List.of(), List.of());

	public CopyableSettings {
		shared = List.copyOf(shared);
		own = List.copyOf(own);
	}

	public boolean isEmpty() {
		return shared.isEmpty() && own.isEmpty();
	}

	/** Tous les champs, dans l'ordre d'application : communs, puis propres. */
	public List<Integer> all() {
		return Stream.concat(shared.stream(), own.stream()).toList();
	}
}
