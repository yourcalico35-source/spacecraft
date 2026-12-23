package com.spacecraft.logic.config;

import com.mojang.serialization.Codec;
import net.minecraft.util.StringRepresentable;

/**
 * Type d'un champ de configuration (P9_DESIGN §4.4) et sa valeur attendue : booléen ({@code Bool}), nombre borné
 * ({@code Num}), texte borné ({@code Text}), liste d'entiers bornés ({@code Ints}), ou choix parmi des options nommées
 * ({@code Num} entier, index de l'option ; ajouté au lot S pour l'écran générique).
 */
public enum ConfigType implements StringRepresentable {
	BOOL("bool", ConfigValue.Kind.BOOL),
	NUMBER("number", ConfigValue.Kind.NUMBER),
	TEXT("text", ConfigValue.Kind.TEXT),
	INTS("ints", ConfigValue.Kind.INTS),
	CHOICE("choice", ConfigValue.Kind.NUMBER);

	public static final Codec<ConfigType> CODEC = StringRepresentable.fromEnum(ConfigType::values);
	private final String name;
	private final ConfigValue.Kind valueKind;

	ConfigType(String name, ConfigValue.Kind valueKind) {
		this.name = name;
		this.valueKind = valueKind;
	}

	/** Type de valeur attendu. */
	public ConfigValue.Kind valueKind() {
		return valueKind;
	}

	@Override
	public String getSerializedName() {
		return name;
	}
}
