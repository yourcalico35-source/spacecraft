package com.spacecraft.space.slice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.core.TestHooks;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.SpaceRules;
import com.spacecraft.survival.Breathability;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Tranches à l'exécution (P6C_DESIGN §D.4, étape 2), hors serveur : indice déduit du nom de la clé (règle du client et des
 * tests unitaires), règles « comme l'espace » dans les 15 tranches (air irrespirable, vide, apesanteur), aucune plage
 * présente sans serveur, surcharge de test refusée hors de l'environnement de test. La correspondance de test elle-même
 * est vérifiée par GameTest ({@code SpaceGameTests}).
 */
class SpaceSliceLevelsTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void keysFollowTheNamingRule() {
		assertSame(SpaceDimensions.SPACE, SpaceSliceLevels.key(0), "tranche 0 = clé historique (internée)");
		assertEquals("spacecraft:space_up3", SpaceSliceLevels.key(3).identifier().toString());
		assertEquals("spacecraft:space_down7", SpaceSliceLevels.key(-7).identifier().toString());
		assertEquals("spacecraft:space_up1", SpaceSliceLevels.stemKey(1).identifier().toString());
		assertEquals(Registries.LEVEL_STEM.identifier(), SpaceSliceLevels.stemKey(1).registry());
	}

	@Test
	void everySliceIsSpaceLike() {
		for (int slice = SpaceSlices.DEFAULT_RANGE.lowest(); slice <= SpaceSlices.DEFAULT_RANGE.highest(); slice++) {
			ResourceKey<Level> key = SpaceSliceLevels.key(slice);
			assertEquals(OptionalInt.of(slice), SpaceSliceLevels.indexOf(key), "indice de " + key);
			assertEquals(OptionalInt.of(slice), SpaceSliceLevels.indexOf(key), "indice relu dans la table, " + key);
			assertTrue(SpaceRules.isSpaceLike(key), "comme l'espace : " + key);
			assertFalse(Breathability.isBreathable(key, 64), "air irrespirable : " + key);
			assertEquals(0.0, AtmosphereModel.density(key, 64), 0.0, "vide : " + key);
			assertEquals(0.0, EntityGravity.factor(key, 64), 0.0, "apesanteur : " + key);
		}
	}

	@Test
	void otherDimensionsAreNotSlices() {
		ResourceKey<Level> zeroUp = dimension("spacecraft", "space_up0");
		ResourceKey<Level> otherNamespace = dimension("othermod", "space_up1");
		for (ResourceKey<Level> key : List.of(Level.OVERWORLD, Level.NETHER, Level.END, zeroUp, otherNamespace)) {
			assertEquals(OptionalInt.empty(), SpaceSliceLevels.indexOf(key), "pas une tranche : " + key);
			assertFalse(SpaceRules.isSpaceLike(key), "pas comme l'espace : " + key);
		}
		assertTrue(Breathability.isBreathable(Level.NETHER, 64), "Nether inchangé");
		assertEquals(1.0, EntityGravity.factor(Level.END, 64), 0.0, "End inchangé");
	}

	@Test
	void nothingIsPresentWithoutServer() {
		assertNull(SpaceSliceLevels.range(), "plage inconnue hors serveur");
		assertNull(SpaceSliceLevels.dimension(0), "aucune tranche présente hors serveur");
	}

	/**
	 * Plage d'une liste de niveaux (celle que le client reçoit à la connexion), même règle que la découverte du serveur : plage
	 * contiguë autour de 0, tranche isolée ignorée, sans tranche 0 rien ; la boucle suit le nombre de tranches.
	 */
	@Test
	void rangeOfLevelKeysFollowsTheServerRule() {
		List<ResourceKey<Level>> all = new ArrayList<>(List.of(Level.OVERWORLD, Level.NETHER, Level.END));
		for (int slice = SpaceSlices.DEFAULT_RANGE.lowest(); slice <= SpaceSlices.DEFAULT_RANGE.highest(); slice++) {
			all.add(SpaceSliceLevels.key(slice));
		}
		assertEquals(SpaceSlices.DEFAULT_RANGE, SpaceSliceLevels.rangeOf(all), "15 tranches");
		assertEquals(7, SpaceSliceLevels.rangeOf(all).neighbour(-7, -1), "boucle : sous −7, +7");
		List<ResourceKey<Level>> holed = List.of(SpaceSliceLevels.key(0), SpaceSliceLevels.key(1), SpaceSliceLevels.key(-1), SpaceSliceLevels.key(3));
		assertEquals(new SpaceSlices.Range(-1, 1), SpaceSliceLevels.rangeOf(holed), "+3 au-delà d'un trou : hors de la pile");
		assertEquals(-1, SpaceSliceLevels.rangeOf(holed).neighbour(1, 1), "la boucle se referme sur la plage contiguë");
		assertNull(SpaceSliceLevels.rangeOf(List.of(Level.OVERWORLD, SpaceSliceLevels.key(1))), "sans tranche 0 : aucune pile");
		assertEquals(new SpaceSlices.Range(0, 0), SpaceSliceLevels.rangeOf(List.of(SpaceSliceLevels.key(0))), "une tranche, sans boucle");
	}

	@Test
	void testOverrideIsRefusedOutsideTheTestEnvironment() {
		assertThrows(IllegalStateException.class, () -> TestHooks.setSliceLevels(Map.of(Level.END, 0)));
		assertNull(TestHooks.sliceLevels());
	}

	private static ResourceKey<Level> dimension(String namespace, String path) {
		return ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath(namespace, path));
	}
}
