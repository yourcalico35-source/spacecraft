package com.spacecraft.logic.config;

import com.mojang.serialization.Codec;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Schéma de configuration propre à un type de bloc (P9_DESIGN §4.4) : ses champs, d'identifiants uniques à partir de
 * {@link #FIRST_BLOCK_FIELD} (les identifiants plus petits sont réservés aux champs communs, {@link CommonConfig}), au plus
 * {@value #MAX_FIELDS}. Immuable ; validation des valeurs reçues par {@link #validate}.
 */
public record ConfigSchema(List<ConfigField> fields) {
	public static final int FIRST_BLOCK_FIELD = 16;
	public static final int MAX_FIELDS = 32;
	public static final ConfigSchema EMPTY = new ConfigSchema(List.of());

	public ConfigSchema {
		fields = List.copyOf(fields);
		if (fields.size() > MAX_FIELDS) {
			throw new IllegalArgumentException("trop de champs de configuration : " + fields.size());
		}
		Set<Integer> ids = new HashSet<>();
		for (ConfigField field : fields) {
			if (field.id() < FIRST_BLOCK_FIELD) {
				throw new IllegalArgumentException("identifiant de champ réservé aux champs communs : " + field.id());
			}
			if (!ids.add(field.id())) {
				throw new IllegalArgumentException("identifiant de champ en double : " + field.id());
			}
		}
	}

	public static ConfigSchema of(ConfigField... fields) {
		return new ConfigSchema(List.of(fields));
	}

	public @Nullable ConfigField field(int id) {
		for (ConfigField field : fields) {
			if (field.id() == id) {
				return field;
			}
		}
		return null;
	}

	/** Valeur conforme au champ {@code id} (normalisée), ou vide si le champ est inconnu ou la valeur refusée. */
	public Optional<ConfigValue> validate(int id, ConfigValue value) {
		ConfigField field = field(id);
		return field == null ? Optional.empty() : field.normalize(value);
	}

	/** Codec tolérant (état d'écran) : un schéma invalide se relit vide. */
	public static final Codec<ConfigSchema> CODEC = ConfigField.CODEC.listOf().xmap(list -> {
		try {
			return new ConfigSchema(list);
		} catch (IllegalArgumentException e) {
			return EMPTY;
		}
	}, ConfigSchema::fields);
}
