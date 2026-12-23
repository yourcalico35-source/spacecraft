package com.spacecraft.logic.config;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.logic.CommonFields;
import java.util.List;
import java.util.Optional;

/**
 * Champs communs à tous les blocs fonctionnels, réglés par le même payload que les champs propres (P9_DESIGN §4.4) :
 * identifiants réservés sous {@link ConfigSchema#FIRST_BLOCK_FIELD}.
 * <ul>
 *   <li>{@link #ENABLED} : marche/arrêt (booléen ; refusé pour un bloc sans marche/arrêt) ;</li>
 *   <li>{@link #NAME} : nom affiché (texte ≤ {@value CommonFields#NAME_MAX}, vide : nom retiré) ;</li>
 *   <li>{@link #GROUP_ADD}, {@link #GROUP_REMOVE} : ajout ou retrait d'un groupe (texte ≤
 *       {@value CommonFields#GROUP_NAME_MAX}, non vide) ;</li>
 *   <li>{@link #OPEN_SCREEN} : ouvre l'écran propre du bloc ({@link Configurable#ownScreen}) depuis l'écran générique (valeur
 *       ignorée) ; hors de {@link #FIELDS}, traité par {@code BlockConfigService#apply}, qui a le joueur.</li>
 * </ul>
 */
public final class CommonConfig {
	public static final int ENABLED = 0;
	public static final int NAME = 1;
	public static final int GROUP_ADD = 2;
	public static final int GROUP_REMOVE = 3;
	/** Ouvre l'écran propre du bloc (revue du lot 5, M-5) : pas un réglage, hors de {@link #FIELDS}. */
	public static final int OPEN_SCREEN = 4;

	public static final List<ConfigField> FIELDS = List.of(
		new ConfigField(ENABLED, "gui.spacecraft.config.enabled", ConfigType.BOOL, 0.0, 1.0, 0.0, List.of()),
		new ConfigField(NAME, "gui.spacecraft.config.name", ConfigType.TEXT, 0.0, CommonFields.NAME_MAX, 0.0, List.of()),
		new ConfigField(GROUP_ADD, "gui.spacecraft.config.group_add", ConfigType.TEXT, 0.0, CommonFields.GROUP_NAME_MAX, 0.0, List.of()),
		new ConfigField(GROUP_REMOVE, "gui.spacecraft.config.group_remove", ConfigType.TEXT, 0.0, CommonFields.GROUP_NAME_MAX, 0.0, List.of()));

	/** Résultat d'un réglage commun. */
	public enum Outcome {
		/** Pas un champ commun : à passer au schéma du bloc. */
		NOT_COMMON,
		/** Valeur refusée (type, bornes, bloc sans marche/arrêt, liste de groupes pleine…). */
		REFUSED,
		/** Appliqué, sans changement. */
		UNCHANGED,
		CHANGED
	}

	private CommonConfig() {
	}

	public static boolean isCommon(int fieldId) {
		return fieldId >= 0 && fieldId < FIELDS.size();
	}

	/** Applique un réglage commun au bloc. */
	public static Outcome apply(SEBlockEntity blockEntity, int fieldId, ConfigValue raw) {
		if (!isCommon(fieldId)) {
			return Outcome.NOT_COMMON;
		}
		Optional<ConfigValue> normalized = FIELDS.get(fieldId).normalize(raw);
		if (normalized.isEmpty()) {
			return Outcome.REFUSED;
		}
		ConfigValue value = normalized.get();
		return switch (fieldId) {
			case ENABLED -> {
				if (!blockEntity.hasOnOff()) {
					yield Outcome.REFUSED;
				}
				yield blockEntity.setEnabled(((ConfigValue.Bool) value).value()) ? Outcome.CHANGED : Outcome.UNCHANGED;
			}
			case NAME -> blockEntity.setCustomName(((ConfigValue.Text) value).value()) ? Outcome.CHANGED : Outcome.UNCHANGED;
			case GROUP_ADD -> {
				String name = CommonFields.sanitizeGroup(((ConfigValue.Text) value).value());
				if (name.isEmpty()) {
					yield Outcome.REFUSED;
				}
				if (blockEntity.inGroup(name)) {
					yield Outcome.UNCHANGED;
				}
				yield blockEntity.addGroup(name) ? Outcome.CHANGED : Outcome.REFUSED;
			}
			case GROUP_REMOVE -> blockEntity.removeGroup(((ConfigValue.Text) value).value()) ? Outcome.CHANGED : Outcome.UNCHANGED;
			default -> Outcome.NOT_COMMON;
		};
	}
}
