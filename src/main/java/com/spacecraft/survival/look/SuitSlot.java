package com.spacecraft.survival.look;

import java.util.Locale;
import net.minecraft.network.chat.Component;

/**
 * Emplacements de la tenue et nombre de modèles de chacun. L'ordre des emplacements et celui des modèles sont ceux de la sauvegarde et
 * du réseau : ajouter à la fin, ne jamais réordonner.
 */
public enum SuitSlot {
	/** L'addon SpaceCraft Suit avait un quinzième casque (numéro 14), non repris : une tenue qui le portait retrouve le numéro 0. */
	HELMET(14, false),
	TORSO(12, false),
	RIGHT_ARM(12, false),
	LEFT_ARM(12, false),
	RIGHT_LEG(12, false),
	LEFT_LEG(12, false),
	RIGHT_BOOT(12, false),
	LEFT_BOOT(12, false),
	BACKPACK(12, true),
	/** Plusieurs à la fois : ils sont dans {@link SuitLook#accessories()}, cette pièce ne porte que leur peinture. */
	ACCESSORY(14, true);

	public static final SuitSlot[] ALL = values();

	private final int models;
	private final boolean optional;

	SuitSlot(int models, boolean optional) {
		this.models = models;
		this.optional = optional;
	}

	/** Nombre de choix ; pour une pièce facultative, le choix 0 est « aucun ». */
	public int choices() {
		return optional ? models + 1 : models;
	}

	public int models() {
		return models;
	}

	/** Indice du modèle 3D pour ce choix, ou -1 si rien n'est porté. */
	public int modelOf(int choice) {
		return optional ? choice - 1 : choice;
	}

	/** Les pièces gauche et droite partagent les mêmes modèles, en miroir. */
	private String family() {
		return switch (this) {
			case RIGHT_ARM, LEFT_ARM -> "arm";
			case RIGHT_LEG, LEFT_LEG -> "leg";
			case RIGHT_BOOT, LEFT_BOOT -> "boot";
			default -> name().toLowerCase(Locale.ROOT);
		};
	}

	public static Component accessoryTitle(int accessory) {
		return Component.translatable("gui.spacecraft.look.model.accessory." + accessory);
	}

	public Component choiceTitle(int choice) {
		int model = modelOf(choice);
		return Component.translatable(model < 0 ? "gui.spacecraft.look.none" : "gui.spacecraft.look.model." + family() + "." + model);
	}
}
