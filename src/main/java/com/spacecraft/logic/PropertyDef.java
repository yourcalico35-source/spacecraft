package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/**
 * Propriété lisible d'un bloc (P9_DESIGN §4.3) : contrôleur d'événements, programme, HUD de la barre d'outils. La lecture
 * n'a aucun effet de bord ni accès au monde par position (champs en cache de la block entity) ; un booléen vaut 0 ou 1.
 */
public record PropertyDef(String id, String labelKey, Kind kind, ToDoubleFunction<SEBlockEntity> read) {
	public enum Kind {
		NUMBER,
		BOOL
	}

	public PropertyDef {
		if (!ActionSlot.isValidId(id)) {
			throw new IllegalArgumentException("identifiant de propriété invalide : " + id);
		}
	}

	/** Propriété numérique, libellé {@code property.spacecraft.<id>}. */
	public static PropertyDef number(String id, ToDoubleFunction<SEBlockEntity> read) {
		return new PropertyDef(id, "property.spacecraft." + id, Kind.NUMBER, read);
	}

	/** Propriété booléenne (0 ou 1), libellé {@code property.spacecraft.<id>}. */
	public static PropertyDef bool(String id, Predicate<SEBlockEntity> read) {
		return new PropertyDef(id, "property.spacecraft." + id, Kind.BOOL, be -> read.test(be) ? 1.0 : 0.0);
	}
}
