package com.spacecraft.space.orbit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.earth.EarthFace;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.space.transit.TransitPlan;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Correspondances de passage (P6C_DESIGN §A à §C, étapes 5 et 6) sur une Terre de test (h = 16, k = 8, L = 256) : montée
 * au-dessus du point correspondant (dessus, face latérale, hors carte), rentrée au point d'entrée (pénétration, rotation),
 * déclencheur et approche de la Terre, passages de tranche, absence d'aller-retour.
 */
class OrbitMappingTest {
	private static final double EPS = 1.0e-9;
	/** Terre de test : centre (500, 160, 500), h = 16, k = 8, ancre (100, −50). */
	private static final EarthLayout LAYOUT = new EarthLayout(500.0, 160.0, 500.0, 16.0, 8.0, 100.0, -50.0);
	private static final SpaceSlices.Range RANGE = SpaceSlices.DEFAULT_RANGE;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static String key(TransitPlan plan) {
		assertNotNull(plan.message(), "message d'arrivée");
		return ((TranslatableContents) plan.message().getContents()).getKey();
	}

	private static void assertVec(Vec3 expected, Vec3 actual, String what) {
		assertTrue(expected.distanceTo(actual) < EPS, what + " : " + actual + " ≠ " + expected);
	}

	// --- Montée -----------------------------------------------------------------------------------------------------

	@Test
	void overworldApproachFollowsTheThreshold() {
		assertFalse(OrbitMapping.fromOverworld(new Vec3(0, 1199.99, 0), Vec3.ZERO).past());
		assertTrue(OrbitMapping.fromOverworld(new Vec3(0, 1200.0, 0), Vec3.ZERO).past());
		OrbitMapping.Approach climbing = OrbitMapping.fromOverworld(new Vec3(0, 1100.0, 0), new Vec3(0, 40.0, 0));
		assertEquals(TransitPlan.Kind.ORBIT_UP, climbing.kind());
		assertEquals(100.0, climbing.distance(), EPS);
		assertEquals(120.0, climbing.lead(), EPS, "anticipation : 3 s à 40 m/s");
		assertTrue(climbing.approaching());
		assertEquals(2.5, climbing.travelSeconds(), EPS);
		assertFalse(OrbitMapping.fromOverworld(new Vec3(0, 1100.0, 0), new Vec3(0, -40.0, 0)).approaching(), "s'éloigne du seuil");
		assertFalse(OrbitMapping.fromOverworld(new Vec3(0, 1000.0, 0), new Vec3(0, 40.0, 0)).approaching(), "trop loin");
	}

	@Test
	void ascentArrivesAboveTheTopFacePoint() {
		// a = 40, b = −24 : dessus, u = 5, v = −3 ; dépassement 10.
		Vec3 point = new Vec3(140.0, 1210.0, -74.0);
		TransitPlan plan = OrbitMapping.toSpace(LAYOUT, point, Level.END);
		assertEquals(TransitPlan.Kind.ORBIT_UP, plan.kind());
		assertEquals(EarthFace.TOP, plan.surface().face());
		assertVec(new Vec3(505.0, 176.0 + 48.0 + 10.0, 497.0), plan.arrival(), "arrivée du point de transit");
		assertTrue(plan.isIdentity(), "dessus : rotation identité");
		assertEquals("message.spacecraft.orbit.arrived_earth", key(plan));
		// Écart mesuré depuis la boîte : le bas de la boîte à 48 + dépassement de la face.
		TransitPlan cleared = plan.withClearance(new AABB(-2, -3, -2, 2, 3, 2));
		assertEquals(176.0 + 58.0, cleared.arrival().y - 3.0, EPS);
		assertTrue(plan.search().allows(new AABB(0, 200, 0, 1, 260, 1)));
		assertFalse(plan.search().allows(new AABB(0, 2000, 0, 1, 2017, 1)), "boîte bornée à ±2016");
	}

	@Test
	void ascentOvershootIsCapped() {
		TransitPlan plan = OrbitMapping.toSpace(LAYOUT, new Vec3(100.0, 1500.0, -50.0), Level.END);
		assertEquals(176.0 + 48.0 + 64.0, plan.arrival().y, EPS, "dépassement plafonné à 64");
		assertEquals(0.0, OrbitMapping.overshoot(1100.0), EPS);
	}

	@Test
	void ascentThroughTheEastFaceTurnsUpIntoTheNormal() {
		// a = 200 (> L/2 = 128), b = 0 : face est, u = (200 − 256)/8 = −7 → y = 160 + 7 = 167 (d = 9 : a = 128 + 8·9).
		TransitPlan plan = OrbitMapping.toSpace(LAYOUT, new Vec3(300.0, 1200.0, -50.0), Level.END);
		assertEquals(EarthFace.EAST, plan.surface().face());
		assertVec(new Vec3(516.0 + 48.0, 167.0, 500.0), plan.arrival(), "arrivée devant la face est");
		assertVec(new Vec3(1, 0, 0), plan.rotate(new Vec3(0, 1, 0)), "vers le haut → s'éloigne de la face (R_fᵀ·Y = n)");
		assertVec(new Vec3(1, 0, 0), plan.inward(), "recherche le long de la normale");
		Quaterniond expected = new Quaterniond(EarthFace.EAST.rotationToSpace());
		assertTrue(plan.rotate(new Quaterniond()).equals(expected, EPS), "orientation R_fᵀ·q");
		// Boîte tournée : un vaisseau haut de 6 (±3 en y) devient épais de 6 en x ; il recule de 3.
		AABB box = new AABB(299.0, 1197.0, -51.0, 301.0, 1203.0, -49.0);
		AABB relative = plan.rotatedRelative(box, new Vec3(300.0, 1200.0, -50.0));
		assertEquals(-3.0, relative.minX, EPS);
		assertEquals(564.0 + 3.0, plan.withClearance(relative).arrival().x, EPS);
	}

	@Test
	void outsideTheMapIsClampedToItsEdgeWithAMessage() {
		TransitPlan plan = OrbitMapping.toSpace(LAYOUT, new Vec3(100.0 + 10_000.0, 1220.0, -50.0), Level.END);
		assertTrue(plan.surface().outsideMap(), "drapeau hors carte");
		assertEquals("message.spacecraft.orbit.outside_map", key(plan));
		// a borné à 1,5L = 384 : face est, arête du bas (u = h).
		assertEquals(EarthFace.EAST, plan.surface().face());
		assertVec(new Vec3(516.0, 144.0, 500.0), plan.surface().position(), "point de bord");
	}

	// --- Rentrée ----------------------------------------------------------------------------------------------------

	@Test
	void reentryArrivesAtTheEntryPointMinusThePenetration() {
		EarthMapping.SurfacePoint entry = EarthMapping.entryPoint(LAYOUT, new Vec3(505.0, 180.0, 497.0));
		assertEquals(EarthFace.TOP, entry.face());
		TransitPlan plan = OrbitMapping.toOverworld(LAYOUT, entry, 5.0, Level.OVERWORLD);
		assertVec(new Vec3(140.0, 1168.0 - 5.0, -74.0), plan.arrival(), "dessus : x, z à l'échelle, y = 1168 − pénétration");
		assertTrue(plan.isIdentity());
		assertVec(new Vec3(0, -1, 0), plan.inward(), "recherche vers le bas");
		TranslatableContents message = (TranslatableContents) plan.message().getContents();
		assertEquals("message.spacecraft.orbit.arrived_overworld_at", message.getKey());
		assertEquals("140", message.getArgs()[0]);
		assertEquals("-74", message.getArgs()[1]);
		assertEquals(1168.0 - 24.0, OrbitMapping.toOverworld(LAYOUT, entry, 100.0, Level.OVERWORLD).arrival().y, EPS, "pénétration plafonnée");
		assertEquals(1168.0, OrbitMapping.toOverworld(LAYOUT, entry, -3.0, Level.OVERWORLD).arrival().y, EPS);
	}

	@Test
	void reentryThroughTheEastFaceTurnsTheInwardVelocityDown() {
		EarthMapping.SurfacePoint entry = EarthMapping.entryPoint(LAYOUT, new Vec3(530.0, 167.0, 500.0));
		assertEquals(EarthFace.EAST, entry.face());
		TransitPlan plan = OrbitMapping.toOverworld(LAYOUT, entry, 2.0, Level.OVERWORLD);
		assertVec(new Vec3(0, -7.5, 0), plan.rotate(new Vec3(-7.5, 0, 0)), "vers la face → descente, même norme");
		assertVec(new Vec3(300.0, 1166.0, -50.0), plan.arrival(), "point d'Overworld de la face est");
		// Aller-retour : la montée depuis ce point revient devant la même face, au même point de surface.
		TransitPlan back = OrbitMapping.toSpace(LAYOUT, new Vec3(plan.arrival().x, 1200.0, plan.arrival().z), Level.END);
		assertEquals(EarthFace.EAST, back.surface().face());
		assertVec(entry.position(), back.surface().position(), "même point de surface");
		Quaterniond roundTrip = new Quaterniond(back.rotation()).mul(plan.rotation());
		assertTrue(TransitPlan.isIdentity(roundTrip), "R_fᵀ·R_f = I");
	}

	@Test
	void earthTriggerNeedsTwoBlocksOfPenetration() {
		Vec3 velocity = new Vec3(0, -10, 0);
		// Boîte de 4 au-dessus du dessus (y = 176) : bas à 174,1 → pénétration 1,9.
		OrbitMapping.Approach shallow = OrbitMapping.earthApproach(LAYOUT, new Vec3(500, 176.1, 500), new AABB(498, 174.1, 498, 502, 178.1, 502),
			velocity, null);
		assertFalse(shallow.past());
		assertEquals(TransitPlan.Kind.ORBIT_DOWN, shallow.kind());
		OrbitMapping.Approach deep = OrbitMapping.earthApproach(LAYOUT, new Vec3(500, 176.0, 500), new AABB(498, 174.0, 498, 502, 178.0, 502),
			velocity, null);
		assertTrue(deep.past());
		OrbitMapping.Approach far = OrbitMapping.earthApproach(LAYOUT, new Vec3(500, 260, 500), new AABB(498, 258, 498, 502, 262, 502),
			velocity, null);
		assertFalse(far.past());
		assertEquals(82.0, far.distance(), EPS, "distance de la boîte à la Terre");
		assertEquals(10.0, far.closingSpeed(), EPS, "vitesse d'approche");
		assertFalse(far.approaching(), "82 > 64 à 10 m/s");
		assertTrue(OrbitMapping.earthApproach(LAYOUT, new Vec3(500, 230, 500), new AABB(498, 228, 498, 502, 232, 502), velocity, null).approaching());
	}

	@Test
	void frozenFaceKeepsTheShipInsideWhileItTouchesTheEarth() {
		Vec3 velocity = new Vec3(0, -10, 0);
		// Entrée par le dessus, puis le centre est passé sous le milieu : l'axe d'écart serait le dessous.
		AABB deep = new AABB(498, 140, 498, 502, 150, 502);
		assertTrue(OrbitMapping.earthApproach(LAYOUT, new Vec3(500, 145, 500), deep, velocity, EarthFace.TOP).past());
		AABB out = new AABB(498, 120, 498, 502, 130, 502);
		assertFalse(OrbitMapping.earthApproach(LAYOUT, new Vec3(500, 125, 500), out, velocity, EarthFace.TOP).past(), "ressorti par le dessous");
	}

	// --- Tranches ---------------------------------------------------------------------------------------------------

	@Test
	void sliceApproachAndPlanKeepTheGlobalY() {
		OrbitMapping.Approach up = OrbitMapping.fromSlice(1, RANGE, LAYOUT, new Vec3(10, 2049, 20), new AABB(9, 2048, 19, 11, 2050, 21),
			new Vec3(0, 30, 0), null);
		assertNotNull(up);
		assertEquals(TransitPlan.Kind.SLICE_UP, up.kind());
		assertTrue(up.past());
		TransitPlan plan = OrbitMapping.slice(OrbitMapping.direction(up.kind()), 1, new Vec3(10, 2049.25, 20), Level.NETHER);
		assertTrue(plan.isIdentity());
		assertEquals(SpaceSlices.toGlobalY(1, 2049.25), SpaceSlices.toGlobalY(2, plan.arrival().y), EPS, "Y global conservé");
		assertNull(plan.message());
		assertVec(new Vec3(0, 1, 0), plan.inward(), "recherche dans le sens du déplacement");

		OrbitMapping.Approach down = OrbitMapping.fromSlice(-3, RANGE, LAYOUT, new Vec3(0, -2100, 0), new AABB(-1, -2101, -1, 1, -2099, 1),
			new Vec3(0, -100, 0), null);
		assertEquals(TransitPlan.Kind.SLICE_DOWN, down.kind());
		assertTrue(down.past());
		OrbitMapping.Approach coming = OrbitMapping.fromSlice(-3, RANGE, LAYOUT, new Vec3(0, -1800, 0), new AABB(-1, -1801, -1, 1, -1799, 1),
			new Vec3(0, -100, 0), null);
		assertFalse(coming.past());
		assertEquals(248.0, coming.distance(), EPS);
		assertTrue(coming.approaching(), "préchargement à 3 s du seuil à 100 m/s");
	}

	/** Boucle verticale : les tranches extrêmes passent comme les autres (même plan, mêmes coordonnées locales). */
	@Test
	void extremeSlicesCrossThroughTheLoop() {
		OrbitMapping.Approach top = OrbitMapping.fromSlice(7, RANGE, LAYOUT, new Vec3(0, 3000, 0), new AABB(-1, 2999, -1, 1, 3001, 1),
			new Vec3(0, 50, 0), null);
		assertNotNull(top, "+7 : passage vers le haut (vers −7)");
		assertEquals(TransitPlan.Kind.SLICE_UP, top.kind());
		assertTrue(top.past());
		OrbitMapping.Approach bottom = OrbitMapping.fromSlice(-7, RANGE, LAYOUT, new Vec3(0, -2050, 0), new AABB(-1, -2051, -1, 1, -2049, 1),
			new Vec3(0, -50, 0), null);
		assertNotNull(bottom, "−7 : passage vers le bas (vers +7)");
		assertEquals(TransitPlan.Kind.SLICE_DOWN, bottom.kind());
		assertTrue(bottom.past());
		OrbitMapping.Approach coming = OrbitMapping.fromSlice(-7, RANGE, LAYOUT, new Vec3(0, -1900, 0), new AABB(-1, -1901, -1, 1, -1899, 1),
			new Vec3(0, -60, 0), null);
		assertNotNull(coming);
		assertTrue(coming.approaching() && !coming.past(), "préchargement de la boucle à l'approche, comme ailleurs");
		TransitPlan plan = OrbitMapping.slice(OrbitMapping.direction(bottom.kind()), -1, new Vec3(3, -2050, 4), Level.NETHER);
		assertTrue(plan.isIdentity());
		assertVec(new Vec3(3, 2014, 4), plan.arrival(), "arrivée en haut de +7 : même rebasage qu'un passage ordinaire");
		OrbitMapping.Approach alone = OrbitMapping.fromSlice(0, new SpaceSlices.Range(0, 0), LAYOUT, new Vec3(3000, 3000, 3000),
			new AABB(2999, 2999, 2999, 3001, 3001, 3001), new Vec3(0, 50, 0), null);
		assertTrue(alone != null && alone.kind() == TransitPlan.Kind.ORBIT_DOWN && !alone.approaching(),
			"une seule tranche : aucun passage de tranche (seule la Terre, loin) : " + alone);
		assertNull(OrbitMapping.fromSlice(2, null, LAYOUT, new Vec3(0, 3000, 0), new AABB(-1, 2999, -1, 1, 3001, 1), Vec3.ZERO, null),
			"sans tranches présentes");
	}

	@Test
	void sliceZeroPrefersTheEarthNearItAndTheBoundaryFarFromIt() {
		OrbitMapping.Approach earth = OrbitMapping.fromSlice(0, RANGE, LAYOUT, new Vec3(500, 200, 500), new AABB(498, 198, 498, 502, 202, 502),
			new Vec3(0, -20, 0), null);
		assertEquals(TransitPlan.Kind.ORBIT_DOWN, earth.kind());
		OrbitMapping.Approach boundary = OrbitMapping.fromSlice(0, RANGE, LAYOUT, new Vec3(500, 2000, 500), new AABB(498, 1998, 498, 502, 2002, 502),
			new Vec3(0, 20, 0), null);
		assertEquals(TransitPlan.Kind.SLICE_UP, boundary.kind());
		OrbitMapping.Approach other = OrbitMapping.fromSlice(1, RANGE, LAYOUT, new Vec3(500, 170, 500), new AABB(498, 168, 498, 502, 172, 502),
			new Vec3(0, -20, 0), null);
		assertEquals(TransitPlan.Kind.SLICE_UP, other.kind(), "pas de Terre hors de la tranche 0");
		assertFalse(other.past());
	}

	// --- Pas d'aller-retour -----------------------------------------------------------------------------------------

	@Test
	void arrivalsDoNotTriggerTheReverseTransit() {
		// Montée par le dessus, boîte de ±3 : arrivée à 48 + dépassement de la face, en s'éloignant.
		Vec3 start = new Vec3(140.0, 1260.0, -74.0);
		AABB box = new AABB(138, 1257, -76, 142, 1263, -72);
		TransitPlan up = OrbitMapping.toSpace(LAYOUT, start, Level.END);
		up = up.withClearance(up.rotatedRelative(box, start));
		Vec3 arrival = up.arrival();
		AABB arrived = box.move(arrival.subtract(start));
		Vec3 velocity = up.rotate(new Vec3(0, 20, 0));
		OrbitMapping.Approach after = OrbitMapping.earthApproach(LAYOUT, arrival, arrived, velocity, null);
		assertFalse(after.past());
		assertTrue(after.distance() >= 48.0 - EPS, "à au moins 48 blocs : " + after.distance());
		assertTrue(after.closingSpeed() < 0.0, "s'éloigne de la Terre");
		assertFalse(after.approaching());

		// Rentrée : arrivée sous le seuil de montée, même avec la pénétration maximale nulle.
		EarthMapping.SurfacePoint entry = EarthMapping.entryPoint(LAYOUT, new Vec3(505, 175, 497));
		for (double penetration = 0.0; penetration <= 30.0; penetration += 2.5) {
			Vec3 down = OrbitMapping.toOverworld(LAYOUT, entry, penetration, Level.OVERWORLD).arrival();
			assertFalse(OrbitMapping.fromOverworld(down, new Vec3(0, 0, 0)).past(), "pénétration " + penetration);
			assertTrue(OrbitSettings.toSpaceY() - down.y >= OrbitSettings.HYSTERESIS - EPS);
		}
	}
}
