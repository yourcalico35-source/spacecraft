package com.spacecraft.space.solar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.ClassReferences;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.Set;
import java.util.SplittableRandom;
import net.minecraft.world.phys.Vec3;
import org.joml.Intersectiond;
import org.joml.Vector2d;
import org.junit.jupiter.api.Test;

/**
 * Ombre de la Terre sur les panneaux solaires (P6C_DESIGN §I, étape 10) : rayon vers le soleil contre le cube, en coordonnées
 * globales depuis toutes les tranches (décalage de {@value SpaceSlices#PITCH}·n), portée illimitée, cube fermé, cas
 * dégénérés, comparaison avec l'intersection rayon-boîte de JOML. Sans amorçage de Minecraft : le noyau est pur.
 */
class EarthShadowTest {
	/** Disposition du jeu (constantes D2). */
	private static final EarthLayout GAME = EarthLayout.DEFAULT;
	/** Terre réduite des GameTests (h = 16), ailleurs. */
	private static final EarthLayout SMALL = new EarthLayout(40.0, 100.0, -24.0, 16.0, 8.0, 0.0, 0.0);
	/**
	 * Soleil de l'espace : angle fixe de 320° (50° au-dessus de l'horizon est), même formule que {@code SunDirection#ofAngle}
	 * ({@code (−sin a, cos a, 0)}), en double.
	 */
	private static final Vec3 SPACE_SUN = new Vec3(-Math.sin(Math.toRadians(320.0)), Math.cos(Math.toRadians(320.0)), 0.0);
	private static final Vec3 UP = new Vec3(0.0, 1.0, 0.0);

	@Test
	void sunOverheadShadowsTheColumnBelowOnly() {
		EarthLayout layout = SMALL;
		double cx = layout.centerX();
		double cz = layout.centerZ();
		assertTrue(EarthShadow.isShadowed(layout, 0, new Vec3(cx, layout.minY() - 50, cz), UP), "sous la Terre");
		assertTrue(EarthShadow.isShadowed(layout, 0, new Vec3(cx + 15.9, layout.minY() - 1000, cz - 15.9), UP), "sous un coin, loin");
		assertFalse(EarthShadow.isShadowed(layout, 0, new Vec3(layout.maxX() + 0.5, layout.minY() - 50, cz), UP), "à côté de la colonne");
		assertFalse(EarthShadow.isShadowed(layout, 0, new Vec3(cx, layout.maxY() + 1, cz), UP), "au-dessus : la Terre est derrière");
		assertTrue(EarthShadow.isShadowed(layout, 0, new Vec3(layout.maxX(), layout.minY() - 50, cz), UP), "sous l'arête : cube fermé");
		assertFalse(EarthShadow.isShadowed(layout, 0, new Vec3(Math.nextUp(layout.maxX()), layout.minY() - 50, cz), UP), "juste après l'arête");
		assertTrue(EarthShadow.isShadowed(layout, 0, new Vec3(cx, layout.centerY(), cz), UP), "dans la Terre");
	}

	@Test
	void spaceSunFromTheSliceBelowUsesGlobalCoordinates() {
		EarthLayout layout = GAME;
		// Point de la tranche −1 dont le rayon vers le soleil passe par le centre de la Terre, 3 km plus loin.
		Vec3 centre = new Vec3(layout.centerX(), layout.centerY(), layout.centerZ());
		Vec3 global = centre.subtract(SPACE_SUN.scale(3000.0));
		int slice = SpaceSlices.ownerOf(global.y);
		assertEquals(-1, slice, "le point est dans la tranche −1");
		Vec3 local = new Vec3(global.x, SpaceSlices.toLocalY(slice, global.y), global.z);
		assertTrue(EarthShadow.isShadowed(layout, slice, local, SPACE_SUN), "à l'ombre depuis la tranche −1");
		assertFalse(EarthShadow.isShadowed(layout, 0, local, SPACE_SUN), "le même y lu dans le repère de la tranche 0 : au soleil");
		assertTrue(EarthShadow.isShadowed(layout, 0, global, SPACE_SUN), "même point exprimé dans la tranche 0");
		// Au bord de l'ombre : décalé d'un peu plus que la demi-arête perpendiculairement au soleil (axe z), au soleil.
		Vec3 beside = local.add(0.0, 0.0, layout.halfSize() + 1.0);
		assertFalse(EarthShadow.isShadowed(layout, slice, beside, SPACE_SUN), "à côté de l'ombre");
		assertTrue(EarthShadow.isShadowed(layout, slice, local.add(0.0, 0.0, layout.halfSize() - 1.0), SPACE_SUN), "au bord, dedans");
		// Le soleil de l'espace monte : rien au-dessus de la Terre n'est à son ombre (départ en (0, 1100, 0)).
		assertFalse(EarthShadow.isShadowed(layout, 0, new Vec3(0.5, 1101.0, 0.5), SPACE_SUN), "départ au soleil");
	}

	@Test
	void shadowReachesEverySliceOfThePileWithoutRangeLimit() {
		EarthLayout layout = GAME;
		for (int slice = -SpaceSlices.SLICES_PER_SIDE; slice <= SpaceSlices.SLICES_PER_SIDE; slice++) {
			double globalY = (double) SpaceSlices.PITCH * slice;
			if (globalY >= layout.minY()) {
				// Tranches 0 (au milieu de la Terre en y = 0 : dedans) et au-dessus : le soleil monte, la Terre est derrière.
				Vec3 above = new Vec3(layout.centerX(), 0.0, layout.centerZ() + (slice == 0 ? 3 * layout.halfSize() : 0.0));
				assertFalse(EarthShadow.isShadowed(layout, slice, above, SPACE_SUN), "tranche " + slice + " : au soleil");
				continue;
			}
			// Point à y local 0 dont le rayon vers le soleil vise le centre de la Terre (jusqu'à ≈ 37 km plus loin).
			double t = (layout.centerY() - globalY) / SPACE_SUN.y;
			Vec3 local = new Vec3(layout.centerX() - SPACE_SUN.x * t, 0.0, layout.centerZ());
			assertTrue(EarthShadow.isShadowed(layout, slice, local, SPACE_SUN), "tranche " + slice + " : à l'ombre (t = " + t + ")");
			assertFalse(EarthShadow.isShadowed(layout, slice, local.add(0.0, 0.0, layout.halfSize() + 0.5), SPACE_SUN),
				"tranche " + slice + " : à côté de l'ombre");
		}
	}

	@Test
	void degenerateDirections() {
		EarthLayout layout = SMALL;
		Vec3 inside = new Vec3(layout.centerX(), layout.centerY(), layout.centerZ());
		Vec3 below = new Vec3(layout.centerX(), layout.minY() - 10, layout.centerZ());
		Vec3 zero = Vec3.ZERO;
		assertFalse(EarthShadow.isShadowed(layout, 0, below, zero), "direction nulle dehors");
		assertTrue(EarthShadow.isShadowed(layout, 0, inside, zero), "direction nulle dedans");
		assertFalse(EarthShadow.isShadowed(layout, 0, below, new Vec3(0.0, Double.NaN, 0.0)), "NaN");
		assertFalse(EarthShadow.isShadowed(layout, 0, inside, new Vec3(Double.POSITIVE_INFINITY, 1.0, 0.0)), "infinie");
		assertTrue(EarthShadow.isShadowed(layout, 0, below, new Vec3(0.0, 1.0e-300, 0.0)), "très courte : seule la direction compte");
		assertTrue(EarthShadow.isShadowed(layout, 0, below, new Vec3(0.0, 1.0e300, 0.0)), "très longue");
	}

	@Test
	void agreesWithJomlOnRandomRaysAcrossSlices() {
		EarthLayout layout = GAME;
		SplittableRandom random = new SplittableRandom(10);
		Vector2d result = new Vector2d();
		int shadowed = 0;
		for (int i = 0; i < 20_000; i++) {
			int slice = random.nextInt(-SpaceSlices.SLICES_PER_SIDE, SpaceSlices.SLICES_PER_SIDE + 1);
			double x = layout.centerX() + random.nextDouble(-6000, 6000);
			double localY = random.nextDouble(-SpaceSlices.HALF_PITCH, SpaceSlices.HALF_PITCH);
			double z = layout.centerZ() + random.nextDouble(-6000, 6000);
			// Directions tirées vers la Terre une fois sur deux, pour avoir des deux cas.
			double globalY = SpaceSlices.toGlobalY(slice, localY);
			Vec3 direction = random.nextBoolean()
				? new Vec3(layout.centerX() - x + random.nextDouble(-1500, 1500), layout.centerY() - globalY + random.nextDouble(-1500, 1500),
					layout.centerZ() - z + random.nextDouble(-1500, 1500))
				: new Vec3(random.nextDouble(-1, 1), random.nextDouble(-1, 1), random.nextDouble(-1, 1));
			boolean expected = Intersectiond.intersectRayAab(x, globalY, z, direction.x, direction.y, direction.z, layout.minX(), layout.minY(),
				layout.minZ(), layout.maxX(), layout.maxY(), layout.maxZ(), result) && result.y >= 0.0;
			boolean actual = EarthShadow.isShadowed(layout, slice, new Vec3(x, localY, z), direction);
			assertEquals(expected, actual, "rayon " + i + " depuis la tranche " + slice + " : (" + x + ", " + localY + ", " + z + ") vers " + direction);
			shadowed += actual ? 1 : 0;
		}
		assertTrue(shadowed > 2_000 && shadowed < 18_000, "des deux cas : " + shadowed + " à l'ombre sur 20 000");
	}

	@Test
	void kernelIsPure() {
		Set<String> found = ClassReferences.minecraftClasses(EarthShadow.class);
		assertTrue(Set.of("net/minecraft/world/phys/Vec3").containsAll(found), "classes Minecraft citées : " + found);
	}
}
