package com.spacecraft.content.block.door;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Formes de la porte de hangar (P7 étape 11) : la rotation des boîtes du modèle suit celle des états de bloc (même panneau
 * fermé que la porte coulissante, dont la forme est vérifiée par les captures), et le rideau remonte vers {@link HangarDoorBlock#rise}.
 * Les blocs du mod ne sont pas enregistrables en JUnit : on teste les fonctions statiques.
 */
class HangarDoorShapesTest {
	private static final double EPS = 1.0e-9;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static void assertSameBox(AABB expected, AABB actual, String what) {
		assertEquals(expected.minX, actual.minX, EPS, what + " minX");
		assertEquals(expected.minY, actual.minY, EPS, what + " minY");
		assertEquals(expected.minZ, actual.minZ, EPS, what + " minZ");
		assertEquals(expected.maxX, actual.maxX, EPS, what + " maxX");
		assertEquals(expected.maxY, actual.maxY, EPS, what + " maxY");
		assertEquals(expected.maxZ, actual.maxZ, EPS, what + " maxZ");
	}

	/** Rideau fermé = panneau fermé de la porte coulissante (4/16 d'épaisseur, centré), pour les six orientations. */
	@Test
	void closedCurtainMatchesTheSlidingDoorPanel() {
		for (Direction facing : Direction.values()) {
			AABB curtain = HangarDoorBlock.modelBox(facing, 0, 0, 6, 16, 16, 10).bounds();
			AABB sliding = SlidingDoorBlock.shape(facing.getAxis(), 0).bounds();
			assertSameBox(sliding, curtain, facing.getName());
		}
	}

	/** Le haut du modèle tourné (tranche y de 15 à 16) est collé à la face {@code rise(facing)}. */
	@Test
	void curtainRisesTowardRise() {
		for (Direction facing : Direction.values()) {
			AABB top = HangarDoorBlock.modelBox(facing, 0, 15, 0, 16, 16, 16).bounds();
			Vec3 offset = top.getCenter().subtract(0.5, 0.5, 0.5).normalize();
			Direction rise = HangarDoorBlock.rise(facing);
			assertEquals(1.0, offset.dot(Vec3.atLowerCornerOf(rise.getUnitVec3i())), 1.0e-6, facing + " → " + rise);
			assertTrue(rise.getAxis() != facing.getAxis(), "le rideau doit glisser dans le plan du panneau");
		}
	}

	/** Le caisson est du côté de la remontée, et le rideau à la phase 2 (6/16) est entièrement dans sa hauteur. */
	@Test
	void housingSitsOnTheRiseSide() {
		for (Direction facing : Direction.values()) {
			AABB housing = HangarDoorBlock.modelBox(facing, 0, HangarDoorBlock.HOUSING_BOTTOM, 4, 16, 16, 12).bounds();
			Vec3 unit = Vec3.atLowerCornerOf(HangarDoorBlock.rise(facing).getUnitVec3i());
			assertTrue(housing.getCenter().subtract(0.5, 0.5, 0.5).dot(unit) > 0.3, "caisson de " + facing);
			AABB phase2 = HangarDoorBlock.modelBox(facing, 0, 10, 6, 16, 16, 10).bounds();
			assertTrue(housing.contains(phase2.getCenter()), "rideau de la phase 2 hors du caisson pour " + facing);
		}
	}
}
