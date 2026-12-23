package com.spacecraft.space.gravity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Gravité artificielle (P6B_DESIGN §6) : boîte du champ, orientations, atténuation par la gravité naturelle, plafond à
 * 1 g, composante verticale dans le monde, composition vectorielle à bord, formule de puissance.
 */
class ArtificialGravityTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@AfterEach
	void restore() {
		ArtificialGravity.naturalAttenuation = true;
	}

	private static GravityFieldSpec field(Direction down, float strength) {
		return new GravityFieldSpec(new BlockPos(0, 0, 0), down, 2, 3, 4, strength, true);
	}

	/** Somme des champs d'une grille au point, comme premier terme. */
	private static Vector3d sum(List<GravityFieldSpec> specs, double x, double y, double z) {
		Vector3d out = new Vector3d();
		assertTrue(ArtificialGravity.addLocalSum(specs, x, y, z, out), "point dans un champ");
		return out;
	}

	private static void assertVector(double x, double y, double z, Vector3d actual, String label) {
		assertEquals(0.0, actual.distance(x, y, z), 1.0e-9, label + " : " + actual);
	}

	@Test
	void boxIsCenteredOnTheGenerator() {
		GravityFieldSpec spec = field(Direction.DOWN, 1.0F);
		assertTrue(spec.contains(0.5, 0.5, 0.5));
		assertTrue(spec.contains(-1.99, 3.49, 4.99), "bord intérieur");
		assertFalse(spec.contains(-2.01, 0.5, 0.5), "x hors de la boîte");
		assertFalse(spec.contains(0.5, 4.01, 0.5), "y hors de la boîte");
		assertFalse(spec.contains(0.5, 0.5, 5.01), "z hors de la boîte");
		assertEquals(5L * 7L * 9L, spec.volume());
	}

	@Test
	void onlyTheVerticalComponentActsInTheWorld() {
		assertEquals(1.0, ArtificialGravity.vertical(field(Direction.DOWN, 1.0F)), 0.0);
		assertEquals(-0.5, ArtificialGravity.vertical(field(Direction.UP, 0.5F)), 1.0e-9);
		for (Direction side : Direction.Plane.HORIZONTAL) {
			assertEquals(0.0, ArtificialGravity.vertical(field(side, 1.0F)), 0.0, "générateur couché : aucun effet (" + side + ")");
		}
		// Dans l'espace (naturel 0) : 1 g vers le bas ; retourné, la gravité diminue sans jamais s'inverser.
		assertEquals(1.0, ArtificialGravity.entityFactor(0.0, 1.0), 1.0e-12);
		assertEquals(0.0, ArtificialGravity.entityFactor(0.0, -1.0), 0.0, "total jamais négatif");
		// Sous 0,3 g naturel, le champ est atténué à 1 − 2 × 0,3 = 0,4 : total 0,7.
		assertEquals(0.7, ArtificialGravity.entityFactor(0.3, ArtificialGravity.verticalSum(List.of(field(Direction.DOWN, 1.0F)), 0.5, 0.5, 0.5)),
			1.0e-9, "atténué sous 0,3 g naturel");
	}

	@Test
	void naturalGravityAttenuatesTheField() {
		assertEquals(1.0, ArtificialGravity.attenuation(0.0), 0.0);
		assertEquals(0.5, ArtificialGravity.attenuation(0.25), 1.0e-12);
		assertEquals(0.0, ArtificialGravity.attenuation(0.5), 0.0, "nul à partir de 0,5 g");
		assertEquals(0.0, ArtificialGravity.attenuation(1.0), 0.0, "aucun effet au sol de l'overworld");
		assertEquals(1.0, ArtificialGravity.entityFactor(1.0, 1.0), 1.0e-12, "au sol : la gravité naturelle seule");
		ArtificialGravity.naturalAttenuation = false;
		assertEquals(1.0, ArtificialGravity.attenuation(1.0), 0.0, "atténuation désactivable");
	}

	@Test
	void fieldsAreSummedAndCappedAtOneG() {
		List<GravityFieldSpec> specs = List.of(field(Direction.DOWN, 1.0F), field(Direction.DOWN, 0.8F));
		assertEquals(1.0, ArtificialGravity.verticalSum(specs, 0.5, 0.5, 0.5), 0.0, "somme verticale bornée");
		Vector3d corner = sum(List.of(field(Direction.DOWN, 1.0F), field(Direction.NORTH, 1.0F)), 0.5, 0.5, 0.5);
		assertEquals(1.0, corner.length(), 1.0e-9, "somme vectorielle bornée à 1 g en norme");
		assertEquals(-Math.sqrt(0.5), corner.y, 1.0e-9);
		assertEquals(-Math.sqrt(0.5), corner.z, 1.0e-9, "nord = −Z");
		Vector3d outside = new Vector3d(1.0, 2.0, 3.0);
		assertFalse(ArtificialGravity.addLocalSum(specs, 50.0, 0.5, 0.5, outside), "hors des champs");
		assertEquals(new Vector3d(1.0, 2.0, 3.0), outside, "hors des champs : somme inchangée");
		GravityFieldSpec inactive = field(Direction.DOWN, 1.0F).withActive(false);
		assertEquals(0.0, ArtificialGravity.verticalSum(List.of(inactive), 0.5, 0.5, 0.5), 0.0, "champ inactif");
	}

	@Test
	void localVectorFollowsTheGeneratorOrientation() {
		for (Direction down : Direction.values()) {
			Vector3d g = sum(List.of(field(down, 0.5F)), 0.5, 0.5, 0.5);
			assertEquals(down.getStepX() * 0.5, g.x, 1.0e-9, down.toString());
			assertEquals(down.getStepY() * 0.5, g.y, 1.0e-9, down.toString());
			assertEquals(down.getStepZ() * 0.5, g.z, 1.0e-9, down.toString());
		}
	}

	/** Une grille s'ajoute aux précédentes, bornée à 1 g pour elle seule : le plafond commun est celui de {@code combine}. */
	@Test
	void eachGridAddsToTheSum() {
		Vector3d out = sum(List.of(field(Direction.DOWN, 1.0F)), 0.5, 0.5, 0.5);
		assertTrue(ArtificialGravity.addLocalSum(List.of(field(Direction.DOWN, 1.0F), field(Direction.DOWN, 1.0F)), 0.5, 0.5, 0.5, out));
		assertVector(0.0, -2.0, 0.0, out, "deux grilles de 1 g");
	}

	@Test
	void combinedFieldsAreCappedAttenuatedAndAddedToNaturalGravity() {
		Vector3d up = new Vector3d(0.0, 1.0, 0.0);
		assertVector(0.0, -1.0, 0.0, ArtificialGravity.combine(new Vector3d(0.0, -2.0, 0.0), up, 0.0, 0.0), "deux vaisseaux de même sens : 1 g");
		assertVector(0.0, -1.0, 0.0, ArtificialGravity.combine(new Vector3d(0.0, -1.0, 0.0), up, 0.0, 1.0), "vaisseau et station : 1 g");
		assertVector(0.0, 0.0, 0.0, ArtificialGravity.combine(new Vector3d(0.0, 1.0, 0.0), up, 0.0, 1.0), "vaisseau retourné dans une station : rien");
		double half = Math.sqrt(0.5);
		assertVector(half, -half, 0.0, ArtificialGravity.combine(new Vector3d(1.0, 0.0, 0.0), up, 0.0, 1.0), "champs perpendiculaires");
		// 0,25 g naturel : champ affaibli de moitié, plafond compris, et gravité naturelle hors plafond.
		assertVector(0.0, -0.75, 0.0, ArtificialGravity.combine(new Vector3d(0.0, -1.0, 0.0), up, 0.25, 0.0), "à plat sous 0,25 g");
		assertVector(0.5, -0.25, 0.0, ArtificialGravity.combine(new Vector3d(1.0, 0.0, 0.0), up, 0.25, 0.0), "sur le flanc sous 0,25 g");
		assertVector(0.0, -0.75, 0.0, ArtificialGravity.combine(new Vector3d(0.0, -1.0, 0.0), up, 0.25, 0.5), "vaisseau et station sous 0,25 g");
		assertVector(0.0, -0.5, 0.0, ArtificialGravity.combine(new Vector3d(1.0, 1.0, 1.0), up, 0.5, 0.0), "nul à partir de 0,5 g");
	}

	/** Le même calcul dans le repère d'un vaisseau et dans le monde : rien ne change à l'attache, quelle que soit l'inclinaison. */
	/** Le facteur rendu par {@code limit} est celui du champ de chaque vaisseau dans le total borné. */
	@Test
	void limitReturnsTheShareOfEachShipField() {
		Vector3d up = new Vector3d(0.0, 1.0, 0.0);
		assertEquals(1.0, ArtificialGravity.limit(new Vector3d(0.3, 0.0, 0.0), up, 0.0, 0.0), 1.0e-12, "sous le plafond");
		assertEquals(0.5, ArtificialGravity.limit(new Vector3d(0.0, -2.0, 0.0), up, 0.0, 0.0), 1.0e-12, "deux champs de 1 g : la moitié chacun");
		assertEquals(0.5, ArtificialGravity.limit(new Vector3d(0.0, -1.0, 0.0), up, 0.0, 1.0), 1.0e-12, "vaisseau et station : la moitié chacun");
		assertEquals(0.25, ArtificialGravity.limit(new Vector3d(0.0, -2.0, 0.0), up, 0.25, 0.0), 1.0e-12, "affaibli de moitié, puis borné");
		assertEquals(0.0, ArtificialGravity.limit(new Vector3d(0.0, -1.0, 0.0), up, 0.5, 0.0), 1.0e-12, "nul dès 0,5 g");
	}

	@Test
	void combinationIsTheSameInAnyFrame() {
		Quaterniond ship = new Quaterniond().rotationXYZ(0.7, -1.9, 2.4);
		Vector3d up = new Vector3d(0.0, 1.0, 0.0);
		Vector3d world = ArtificialGravity.combine(new Vector3d(0.6, -0.9, 0.3), up, 0.1, 0.4);
		Vector3d local = ArtificialGravity.combine(ship.transformInverse(new Vector3d(0.6, -0.9, 0.3)), ship.transformInverse(new Vector3d(up)), 0.1, 0.4);
		assertEquals(0.0, ship.transform(local).distance(world), 1.0e-12);
	}

	@Test
	void powerFollowsFieldSurfaceAndStrength() {
		assertEquals(0.019, ArtificialGravity.powerMW(10, 5, 10, 1.0), 0.0005, "champ par défaut 21 × 11 × 21 à 1 g : 19 kW");
		assertEquals(0.252, ArtificialGravity.powerMW(32, 32, 32, 1.0), 1.0e-9, "champ maximal : 252 kW");
		assertEquals(0.002, ArtificialGravity.powerMW(32, 32, 32, 0.0), 1.0e-12, "intensité nulle : consommation de repos");
		assertEquals(ArtificialGravity.powerMW(8, 8, 8, -0.5), ArtificialGravity.powerMW(8, 8, 8, 0.5), 1.0e-12, "même coût vers le haut");
	}
}
