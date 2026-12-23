package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Objet et quantité écrits dans l'argument d'une action ({@link ItemOrder}). */
class ItemOrderTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void readsItemAndCount() {
		assertEquals(new ItemOrder(Items.IRON_INGOT, 50), ItemOrder.parse("iron_ingot 50"));
		assertEquals(new ItemOrder(Items.IRON_INGOT, 1), ItemOrder.parse("  Minecraft:Iron_Ingot "));
		assertEquals(new ItemOrder(Items.IRON_INGOT, 7), ItemOrder.parse("iron_ingot    7"));
		assertEquals(new ItemOrder(Items.IRON_INGOT, ItemOrder.MAX_COUNT), ItemOrder.parse("iron_ingot 999999999"), "ramenée au plafond");
	}

	@Test
	void refusesWhatItCannotRead() {
		for (String text : new String[] {"", " ", "50", "iron_ingot 0", "iron_ingot -3", "iron_ingot 2.5", "iron_ingot 3 4", "iron_ingot 9999999999",
			"objet_inconnu", "autre:iron_ingot", "a:b:c", "air", "lingot é"}) {
			assertNull(ItemOrder.parse(text), () -> "« " + text + " »");
		}
		assertNull(ItemOrder.item("minecraft:air"));
		assertSame(Items.STONE, ItemOrder.item("STONE"));
	}
}
