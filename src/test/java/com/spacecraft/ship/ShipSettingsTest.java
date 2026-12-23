package com.spacecraft.ship;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.config.ServerSettings;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Tailles réglables des vaisseaux : limite de taille (0 = pas de limite), plafond d'un assemblage, refus d'une construction. */
class ShipSettingsTest {
	@AfterEach
	void resetSettings() {
		ServerSettings.resetAll();
	}

	@Test
	void zeroMeansNoShipLimit() {
		assertTrue(ShipSettings.fitsShipLimit(Long.MAX_VALUE, 0), "0 : toujours");
		assertTrue(ShipSettings.fitsShipLimit(0, 0));
		assertTrue(ShipSettings.fitsShipLimit(100, 100), "à la limite");
		assertFalse(ShipSettings.fitsShipLimit(101, 100), "limite + 1");
		assertTrue(ShipSettings.fitsShipLimit(16_384), "défaut, à la limite");
		assertFalse(ShipSettings.fitsShipLimit(16_385), "défaut, limite + 1");
		ShipSettings.MAX_BLOCKS.set(0);
		assertTrue(ShipSettings.fitsShipLimit(1_000_000_000L), "réglage à 0");
	}

	@Test
	void assemblyIsBoundedByBothSettingsIgnoringZero() {
		assertEquals(4_096, ShipSettings.assemblyLimit(4_096, 16_384));
		assertEquals(1_000, ShipSettings.assemblyLimit(4_096, 1_000), "le plus petit des deux");
		assertEquals(4_096, ShipSettings.assemblyLimit(4_096, 0), "0 : ignoré");
		assertEquals(ShipSettings.ASSEMBLY_CEILING, ShipSettings.assemblyLimit(ShipSettings.ASSEMBLY_CEILING, 1_000_000));
		assertEquals(4_096, ShipSettings.assemblyLimit(), "défauts");
		ShipSettings.MAX_BLOCKS.set(10);
		assertEquals(10, ShipSettings.assemblyLimit(), "réglages du moment");
		ShipSettings.MAX_BLOCKS.set(0);
		ShipSettings.MAX_ASSEMBLY_BLOCKS.set(8);
		assertEquals(8, ShipSettings.assemblyLimit());
	}

	@Test
	void growthIsRefusedBeyondTheLimitOnly() {
		ShipSettings.MAX_BLOCKS.set(100);
		assertNull(ShipSettings.growthRefusal(99, 1), "jusqu'à la limite");
		TranslatableContents refusal = assertInstanceOfTranslatable(ShipSettings.growthRefusal(100, 1));
		assertEquals("message.spacecraft.ship.too_large_to_grow", refusal.getKey());
		assertEquals(100, refusal.getArgs()[0], "la limite dans le message");
		assertNotNull(ShipSettings.growthRefusal(99, 2), "bloc de deux cases à la limite - 1");
		assertNull(ShipSettings.growthRefusal(500, 0), "au-dessus de la limite, rien d'ajouté : jamais refusé");
		ShipSettings.MAX_BLOCKS.set(0);
		assertNull(ShipSettings.growthRefusal(1_000_000, 24), "0 : pas de limite");
	}

	private static TranslatableContents assertInstanceOfTranslatable(Component component) {
		assertNotNull(component, "refus attendu");
		assertTrue(component.getContents() instanceof TranslatableContents, "message traduit : " + component);
		return (TranslatableContents) component.getContents();
	}
}
