package com.spacecraft.client.suit.look.gui;

import com.spacecraft.survival.look.SuitSlot;
import java.util.List;
import java.util.Locale;
import net.minecraft.network.chat.Component;

/** Rubriques de l'écran de tenue. Bras, jambes et bottes regroupent les deux côtés. */
enum Section {
	HELMET(SuitSlot.HELMET),
	VISOR,
	TORSO(SuitSlot.TORSO),
	ARMS(SuitSlot.LEFT_ARM, SuitSlot.RIGHT_ARM),
	LEGS(SuitSlot.LEFT_LEG, SuitSlot.RIGHT_LEG),
	BOOTS(SuitSlot.LEFT_BOOT, SuitSlot.RIGHT_BOOT),
	BACK(SuitSlot.BACKPACK),
	ACCESSORIES(SuitSlot.ACCESSORY),
	MARKING,
	LIGHTS,
	OUTFITS;

	static final Section[] ALL = values();

	enum Side {
		LEFT, BOTH, RIGHT;

		static final Side[] ALL = values();

		Component title() {
			return Component.translatable("gui.spacecraft.look.side." + name().toLowerCase(Locale.ROOT));
		}
	}

	private final List<SuitSlot> slots;

	Section(SuitSlot... slots) {
		this.slots = List.of(slots);
	}

	boolean sided() {
		return slots.size() == 2;
	}

	/** Les emplacements à modifier ; vide pour les rubriques qui ne sont pas des pièces. */
	List<SuitSlot> slots(Side side) {
		return !sided() || side == Side.BOTH ? slots : List.of(slots.get(side == Side.LEFT ? 0 : 1));
	}

	Component title() {
		return Component.translatable("gui.spacecraft.look.section." + name().toLowerCase(Locale.ROOT));
	}
}
