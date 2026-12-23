package com.spacecraft.space;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Facteur de gravité des entités (mixin M3) : profil de l'overworld, apesanteur dans l'espace, 1 ailleurs. */
class EntityGravityTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void overworldProfile() {
		assertEquals(1.0, EntityGravity.factor(Level.OVERWORLD, 64), 1.0e-12);
		assertEquals(1.0, EntityGravity.factor(Level.OVERWORLD, 320), 1.0e-12);
		assertEquals(0.5, EntityGravity.factor(Level.OVERWORLD, 760), 1.0e-12);
		assertEquals(0.0, EntityGravity.factor(Level.OVERWORLD, 1200), 1.0e-12);
		assertEquals(0.0, EntityGravity.factor(Level.OVERWORLD, 5000), 1.0e-12);
	}

	@Test
	void spaceIsWeightless() {
		assertEquals(0.0, EntityGravity.factor(SpaceDimensions.SPACE, 64), 0.0);
	}

	@Test
	void otherDimensionsKeepVanillaGravity() {
		assertEquals(1.0, EntityGravity.factor(Level.NETHER, 2000), 0.0);
		assertEquals(1.0, EntityGravity.factor(Level.END, 64), 0.0);
		ResourceKey<Level> modded = ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("othermod", "realm"));
		assertEquals(1.0, EntityGravity.factor(modded, 900), 0.0, "dimension d'un autre mod : gravité vanilla");
	}
}
