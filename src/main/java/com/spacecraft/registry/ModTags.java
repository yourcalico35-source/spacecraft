package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Tags d'objets et d'entités du mod (le tag de grille des blocs est dans {@code GridMembership}). */
public final class ModTags {
	/** Glace électrolysable (générateur O2/H2, kit de survie) : glace, glace compactée, glace bleue. */
	public static final TagKey<Item> ICE_SOURCES = TagKey.create(Registries.ITEM, SpaceCraft.id("ice_sources"));
	/**
	 * Entités jamais embarquées par un vaisseau (P8, lot D) : dragon, wither, shulker par défaut ; surchargeable par paquet
	 * de données.
	 */
	public static final TagKey<EntityType<?>> NOT_CARRIABLE = TagKey.create(Registries.ENTITY_TYPE, SpaceCraft.id("not_carriable"));
	/** Entités que les tourelles ne visent jamais (P9, lot 4) : supports d'armure et endermen par défaut ; surchargeable par paquet de données. */
	public static final TagKey<EntityType<?>> TURRET_IGNORES = TagKey.create(Registries.ENTITY_TYPE, SpaceCraft.id("turret_ignores"));

	private ModTags() {
	}

	/** Unités de glace d'un objet du tag : compression vanilla 9:1 (glace 1, compactée 9, bleue 81) ; 0 hors du tag. */
	public static int iceUnits(ItemStack stack) {
		if (stack.isEmpty() || !stack.is(ICE_SOURCES)) {
			return 0;
		}
		if (stack.is(Items.BLUE_ICE)) {
			return 81;
		}
		return stack.is(Items.PACKED_ICE) ? 9 : 1;
	}
}
