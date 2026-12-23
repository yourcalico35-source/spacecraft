package com.spacecraft.survival;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.SpaceDimensions;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Respirabilité par dimension et altitude (P5_DESIGN §4.1). */
class BreathabilityTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void overworldIsBreathableUpTo600() {
		assertTrue(Breathability.isBreathable(Level.OVERWORLD, 64));
		assertTrue(Breathability.isBreathable(Level.OVERWORLD, 600));
		assertFalse(Breathability.isBreathable(Level.OVERWORLD, 601));
		assertFalse(Breathability.isBreathable(Level.OVERWORLD, 1500));
	}

	@Test
	void otherDimensions() {
		assertTrue(Breathability.isBreathable(Level.NETHER, 64));
		assertTrue(Breathability.isBreathable(Level.END, 64), "End respirable par défaut (combat du dragon vanilla)");
		assertFalse(Breathability.isBreathable(SpaceDimensions.SPACE, 64));
		ResourceKey<Level> modded = ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("othermod", "realm"));
		assertTrue(Breathability.isBreathable(modded, 64), "dimension d'un autre mod : respirable");
	}

	@Test
	void endCanBeMadeUnbreathable() {
		boolean before = SuitSettings.endBreathable;
		SuitSettings.endBreathable = false;
		try {
			assertFalse(Breathability.isBreathable(Level.END, 64), "End « air raréfié » sur réglage");
		} finally {
			SuitSettings.endBreathable = before;
		}
	}
}
