package com.spacecraft.ship.assembly;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Recherche des paires de blocs de fusion ({@link MergePairs}, audit de sécurité de la 0.3.0) : exactement les paires de la recherche
 * exhaustive d'avant (réécrite ici telle qu'elle était), sur des dispositions tirées au hasard à graine fixe ; nombre de comparaisons
 * proportionnel au nombre de blocs.
 */
class MergePairsTest {
	private static final double DISTANCE = 0.35;
	private static final double ANGLE = Math.toRadians(5.0);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Vaisseaux et faces d'une disposition. */
	private static final class Scene {
		final List<MergePairs.Body> bodies = new ArrayList<>();
		final List<MergePairs.Face> faces = new ArrayList<>();
	}

	/** Règle d'avant l'élagage, écrite comme elle l'était dans {@code MergeService.tick}. */
	private static boolean pairs(Scene scene, MergePairs.Face a, MergePairs.Face b, double distance) {
		MergePairs.Body shipA = scene.bodies.get(a.body());
		MergePairs.Body shipB = scene.bodies.get(b.body());
		if (a.body() == b.body() || !shipA.bounds().inflate(1.0).intersects(shipB.bounds())
			|| new Vector3d(a.center()).distance(b.center()) > distance
			|| MergeService.alignment(shipA.rotation(), a.facing(), shipB.rotation(), b.facing(), ANGLE) == null) {
			return false;
		}
		Vector3d va = new Vector3d(shipA.angularVelocity()).cross(new Vector3d(a.center()).sub(shipA.position())).add(shipA.velocity());
		Vector3d vb = new Vector3d(shipB.angularVelocity()).cross(new Vector3d(a.center()).sub(shipB.position())).add(shipB.velocity());
		return va.distance(vb) <= MergeService.MAX_RELATIVE_SPEED
			&& new Vector3d(shipA.angularVelocity()).sub(shipB.angularVelocity()).length() <= MergeService.MAX_RELATIVE_ANGULAR;
	}

	private static int[] exhaustive(Scene scene, double distance, int[] ambiguous) {
		int[] partner = new int[scene.faces.size()];
		Arrays.fill(partner, -1);
		for (int i = 0; i < partner.length; i++) {
			if (partner[i] >= 0) {
				continue;
			}
			int candidates = 0;
			for (int j = i + 1; j < partner.length; j++) {
				if (partner[j] < 0 && pairs(scene, scene.faces.get(i), scene.faces.get(j), distance)) {
					candidates++;
					if (partner[i] < 0) {
						partner[i] = j;
					}
				}
			}
			if (partner[i] >= 0) {
				partner[partner[i]] = i;
			}
			if (candidates > 1) {
				ambiguous[0]++;
			}
		}
		return partner;
	}

	/**
	 * Vaisseaux posés sur la même grille à un décalage et une rotation près, tous deux autour des limites de capture ; vitesses autour des
	 * limites elles aussi ; blocs de fusion au hasard dans un cube de {@code size} cases.
	 */
	private static Scene randomScene(Random random, int ships, int size, double fill) {
		Scene scene = new Scene();
		Quaterniond base = new Quaterniond().rotateXYZ(random.nextDouble() * 6.0, random.nextDouble() * 6.0, random.nextDouble() * 6.0);
		Vector3d origin = new Vector3d(random.nextGaussian() * 1.0e5, random.nextGaussian() * 100.0, random.nextGaussian() * 1.0e5);
		for (int body = 0; body < ships; body++) {
			Vector3d axis = new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).normalize();
			Quaterniond rotation = new Quaterniond(base).mul(AxisRotation.ALL.get(random.nextInt(24)).toQuaternion())
				.mul(new Quaterniond().fromAxisAngleRad(axis, Math.toRadians(random.nextInt(4) == 0 ? random.nextDouble() * 9.0 : random.nextDouble())));
			Vector3d shift = new Vector3d(random.nextInt(3) - 1, random.nextInt(3) - 1, random.nextInt(3) - 1)
				.add(new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).mul(0.12));
			if (random.nextInt(6) == 0) {
				shift.add(random.nextInt(40) - 20.0, 0.0, 0.0);
			}
			Vector3d position = base.transform(shift, new Vector3d()).add(origin);
			ShipTransform pose = new ShipTransform(position, rotation, new Vector3d(size * 0.5));
			Vector3d velocity = new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).mul(random.nextInt(4) == 0 ? 0.4 : 0.02);
			Vector3d angular = new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).mul(random.nextInt(4) == 0 ? 0.03 : 0.002);
			scene.bodies.add(new MergePairs.Body(pose.toWorldAabb(0, 0, 0, size, size, size), position, rotation, velocity, angular));
			for (int x = 0; x < size; x++) {
				for (int y = 0; y < size; y++) {
					for (int z = 0; z < size; z++) {
						if (random.nextDouble() < fill) {
							Direction facing = Direction.values()[random.nextInt(6)];
							scene.faces.add(new MergePairs.Face(body, facing, pose.localToWorld(x + 0.5 + 0.5 * facing.getStepX(),
								y + 0.5 + 0.5 * facing.getStepY(), z + 0.5 + 0.5 * facing.getStepZ(), new Vector3d())));
						}
					}
				}
			}
		}
		return scene;
	}

	/**
	 * 600 dispositions de 2 à 6 vaisseaux enchevêtrés : mêmes partenaires que la recherche exhaustive, face par face, y compris quand une
	 * face en a plusieurs possibles (le premier de la liste), pour la distance du jeu, une distance plus grande qu'un bloc et zéro.
	 */
	@Test
	void sameResultAsTheExhaustiveSearch() {
		Random random = new Random(65);
		int paired = 0;
		int[] ambiguous = new int[1];
		for (int trial = 0; trial < 600; trial++) {
			Scene scene = randomScene(random, 2 + random.nextInt(5), 4, 0.4 + 0.6 * random.nextDouble());
			double distance = trial % 6 == 5 ? 0.0 : trial % 6 == 4 ? 1.7 : DISTANCE;
			int[] expected = exhaustive(scene, distance, ambiguous);
			MergePairs.Match match = MergePairs.match(scene.bodies, scene.faces, distance, ANGLE);
			assertArrayEquals(expected, match.partner(), "disposition " + trial);
			for (int partner : expected) {
				paired += partner >= 0 ? 1 : 0;
			}
		}
		assertTrue(paired > 5_000, "dispositions utiles : " + paired + " faces appariées");
		assertTrue(ambiguous[0] > 300, "faces à plusieurs partenaires possibles : " + ambiguous[0]);
	}

	/**
	 * Deux plaques de 64 × 32 blocs de fusion face à face (2 × 2 048), alignées puis hors de portée de capture : au plus quelques
	 * comparaisons par bloc. La recherche exhaustive en ferait plus de deux millions.
	 */
	@Test
	void comparisonsFollowTheNumberOfBlocks() {
		for (double gap : new double[] {0.05, 0.6}) {
			Scene scene = new Scene();
			Quaterniond tilt = new Quaterniond().rotateXYZ(0.3, 0.7, -0.2);
			for (int body = 0; body < 2; body++) {
				Vector3d position = tilt.transform(new Vector3d(body == 0 ? 0.0 : 1.0 + gap, 0.0, 0.0)).add(1000.0, 80.0, -500.0);
				ShipTransform pose = new ShipTransform(position, tilt, new Vector3d());
				scene.bodies.add(new MergePairs.Body(pose.toWorldAabb(0, 0, 0, 1, 64, 32), position, tilt, new Vector3d(), new Vector3d()));
				Direction facing = body == 0 ? Direction.EAST : Direction.WEST;
				for (int y = 0; y < 64; y++) {
					for (int z = 0; z < 32; z++) {
						scene.faces.add(new MergePairs.Face(body, facing, pose.localToWorld(0.5 + 0.5 * facing.getStepX(), y + 0.5, z + 0.5, new Vector3d())));
					}
				}
			}
			MergePairs.Match match = MergePairs.match(scene.bodies, scene.faces, DISTANCE, ANGLE);
			int paired = 0;
			for (int i = 0; i < 2048; i++) {
				if (match.partner()[i] >= 0) {
					assertEquals(i + 2048, match.partner()[i], "chaque bloc avec celui d'en face");
					paired++;
				}
			}
			assertEquals(gap < DISTANCE ? 2048 : 0, paired, "écart de " + gap);
			assertTrue(match.compared() <= 16 * scene.faces.size(), "comparaisons : " + match.compared() + " pour " + scene.faces.size() + " blocs");
		}
	}
}
