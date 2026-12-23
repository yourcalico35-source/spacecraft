package com.spacecraft.logic.config;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.List;
import java.util.Optional;

/**
 * Champ de configuration d'un bloc (P9_DESIGN §4.4) : identifiant dans le schéma, clé de libellé, type et bornes.
 * <ul>
 *   <li>{@code NUMBER} : valeur dans {@code [min, max]}, ramenée au pas {@code step} s'il est positif ; {@code buttonStep} :
 *       pas des boutons −/+ de l'écran générique s'il est positif (sinon {@code step}), pour un champ fin sur une grande
 *       étendue (portée de la tourelle : au mètre près au clavier, 10 m par clic) ;</li>
 *   <li>{@code TEXT} : au plus {@code max} points de code (après filtrage) ;</li>
 *   <li>{@code INTS} : chaque entier dans {@code [min, max]}, au plus {@link ConfigValue#MAX_INTS} ;</li>
 *   <li>{@code CHOICE} : index entier d'une des {@code options} (clés de libellé) ;</li>
 *   <li>{@code BOOL} : sans borne.</li>
 * </ul>
 * Le schéma part au client dans l'état de l'écran : l'écran générique de configuration dessine ses champs sans connaître
 * le bloc.
 */
public record ConfigField(int id, String key, ConfigType type, double min, double max, double step, List<String> options, double buttonStep) {
	public ConfigField {
		options = List.copyOf(options);
		if (!(min <= max) || !Double.isFinite(min) || !Double.isFinite(max) || !(step >= 0.0) || !(buttonStep >= 0.0)
			|| !Double.isFinite(step) || !Double.isFinite(buttonStep)) {
			throw new IllegalArgumentException("bornes invalides pour le champ " + key);
		}
		if (type == ConfigType.CHOICE && options.isEmpty()) {
			throw new IllegalArgumentException("choix sans option : " + key);
		}
	}

	/** Champ sans pas de boutons propre (celui de {@code step}). */
	public ConfigField(int id, String key, ConfigType type, double min, double max, double step, List<String> options) {
		this(id, key, type, min, max, step, options, 0.0);
	}

	public static ConfigField bool(int id, String key) {
		return new ConfigField(id, key, ConfigType.BOOL, 0.0, 1.0, 0.0, List.of());
	}

	public static ConfigField number(int id, String key, double min, double max, double step) {
		return new ConfigField(id, key, ConfigType.NUMBER, min, max, step, List.of());
	}

	/** Nombre au pas {@code step}, dont les boutons −/+ de l'écran avancent de {@code buttonStep} (Maj : dix fois plus). */
	public static ConfigField number(int id, String key, double min, double max, double step, double buttonStep) {
		return new ConfigField(id, key, ConfigType.NUMBER, min, max, step, List.of(), buttonStep);
	}

	public static ConfigField text(int id, String key, int maxLength) {
		return new ConfigField(id, key, ConfigType.TEXT, 0.0, Math.min(maxLength, ConfigValue.MAX_TEXT), 0.0, List.of());
	}

	public static ConfigField ints(int id, String key, int min, int max) {
		return new ConfigField(id, key, ConfigType.INTS, min, max, 1.0, List.of());
	}

	public static ConfigField choice(int id, String key, List<String> options) {
		return new ConfigField(id, key, ConfigType.CHOICE, 0.0, options.size() - 1, 1.0, options);
	}

	/**
	 * Valeur conforme au champ (type, bornes ; nombre ramené au pas, texte refiltré), ou vide si elle est refusée. Aucune
	 * valeur hors bornes n'est rabattue : elle est refusée.
	 */
	public Optional<ConfigValue> normalize(ConfigValue value) {
		if (value.kind() != type.valueKind()) {
			return Optional.empty();
		}
		return switch (value) {
			case ConfigValue.Bool bool -> Optional.of(bool);
			case ConfigValue.Num num -> {
				double v = num.value();
				if (v < min || v > max) {
					yield Optional.empty();
				}
				if (type == ConfigType.CHOICE) {
					yield v == Math.rint(v) ? Optional.of(num) : Optional.empty();
				}
				if (step > 0.0) {
					v = Math.min(max, Math.max(min, min + Math.rint((v - min) / step) * step));
				}
				yield Optional.of(new ConfigValue.Num(v));
			}
			case ConfigValue.Text text -> text.value().codePointCount(0, text.value().length()) <= max ? Optional.of(text) : Optional.empty();
			case ConfigValue.Ints ints -> {
				for (int v : ints.values()) {
					if (v < min || v > max) {
						yield Optional.empty();
					}
				}
				yield Optional.of(ints);
			}
		};
	}

	/**
	 * Valeur d'un nombre après un clic sur − ({@code direction} négatif) ou + de l'écran générique, dix fois plus loin si
	 * {@code coarse} (Maj) : pas des boutons ({@code buttonStep}, sinon {@code step}, sinon un vingtième de l'étendue), valeur
	 * posée sur le multiple suivant de ce pas (96 + 10 → 100, 96 − 10 → 90 ; 100 + 10 → 110), bornée à {@code [min, max]}.
	 * Pas encore normalisée : le serveur la ramène au pas {@code step}.
	 */
	public double nudge(double current, int direction, boolean coarse) {
		double base = buttonStep > 0.0 ? buttonStep : step > 0.0 ? step : (max - min) / 20.0;
		double click = base * (coarse ? 10.0 : 1.0);
		if (!(click > 0.0) || direction == 0) {
			return Math.clamp(current, min, max);
		}
		double units = current / click;
		double next = direction > 0 ? (Math.floor(units + 1.0e-6) + 1.0) * click : (Math.ceil(units - 1.0e-6) - 1.0) * click;
		return Math.clamp(next, min, max);
	}

	public static final Codec<ConfigField> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.INT.fieldOf("id").forGetter(ConfigField::id),
		Codec.STRING.fieldOf("key").forGetter(ConfigField::key),
		ConfigType.CODEC.fieldOf("type").forGetter(ConfigField::type),
		Codec.DOUBLE.optionalFieldOf("min", 0.0).forGetter(ConfigField::min),
		Codec.DOUBLE.optionalFieldOf("max", 0.0).forGetter(ConfigField::max),
		Codec.DOUBLE.optionalFieldOf("step", 0.0).forGetter(ConfigField::step),
		Codec.STRING.listOf().optionalFieldOf("options", List.of()).forGetter(ConfigField::options),
		Codec.DOUBLE.optionalFieldOf("button_step", 0.0).forGetter(ConfigField::buttonStep)
	).apply(instance, ConfigField::new));
}
