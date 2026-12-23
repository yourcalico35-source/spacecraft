package com.spacecraft.ship.wheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.physics.RigidBodyState;
import java.util.Arrays;
import java.util.Locale;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Lot R0 (WHEELS_DESIGN A14) : coût serveur de huit roues 1×1 à trois sous-pas par tick, au repos sur le sol, au plus
 * 0,05 ms/tick ; même budget quand quatre d'entre elles longent un mur (rayons et contacts de mur). Mesuré comme l'écart entre le
 * même châssis avec et sans ses roues, à la même pose (début de tick avec la zone des roues, rayons, contraintes, commandes
 * {@link WheelDrive}, fin de tick). Robuste à la charge de la machine (d'autres sessions tournent) : lots alternés, minimum des
 * moyennes par lot de chaque variante, jusqu'à trois essais.
 */
class WheelCostTest {
	private static final int FLOOR = 64;
	private static final int SUBSTEPS = 3;
	private static final double BUDGET_MS = 0.05;
	private static final int BATCHES = 25;
	private static final int BATCH_TICKS = 200;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Châssis 3 × 1 × 7 de 24 t, huit roues 1×1 (z = 0, 2, 4, 6 des deux côtés), ou sans roue. */
	private static WheelRig truck(WheelTestWorld world, boolean withWheels) {
		WheelRig rig = new WheelRig(world);
		double wheelMass = WheelSize.SMALL.definition().massKg();
		double armorMass = (24_000.0 - 8 * wheelMass) / 13.0;
		for (int x = 0; x <= 2; x++) {
			for (int z = 0; z <= 6; z++) {
				boolean wheel = x != 1 && z % 2 == 0;
				rig.block(x, 0, z, wheel ? wheelMass : armorMass);
				if (wheel) {
					rig.wheel(x, 0, z, x == 0 ? -1.0 : 1.0, 0.0, 0.0, WheelSize.SMALL, b -> b);
				}
			}
		}
		rig.build();
		if (!withWheels) {
			rig.body.setWheels(null);
			rig.controls = null;
		}
		rig.forcedSubsteps = SUBSTEPS;
		return rig;
	}

	private static void copy(RigidBodyState from, RigidBodyState to) {
		to.position.set(from.position);
		to.rotation.set(from.rotation);
		to.velocity.set(from.velocity);
		to.angularVelocity.set(from.angularVelocity);
	}

	/** Moyenne (ms/tick) d'un lot de ticks, chacun repartant de la pose de repos. */
	private static double batch(WheelRig rig, RigidBodyState rest) {
		long total = 0;
		for (int tick = 0; tick < BATCH_TICKS; tick++) {
			copy(rest, rig.state);
			long start = System.nanoTime();
			rig.tick();
			total += System.nanoTime() - start;
		}
		return total / 1.0e6 / BATCH_TICKS;
	}

	@Test
	void eightWheelsAtThreeSubstepsFitTheBudget() {
		measure("à plat", WheelTestWorld.floor(FLOOR), 0.0, 0);
	}

	/**
	 * Mur à 5 mm du flanc des quatre roues droites : leurs rayons de mur partent à chaque sous-pas et donnent des contacts. À l'arrêt, et
	 * à 10 m/s, où les rayons portent plus loin (trajet du sous-pas).
	 */
	@ParameterizedTest
	@ValueSource(doubles = {0.0, 10.0})
	void eightWheelsAlongAWallFitTheBudget(double speed) {
		// Flanc extérieur des roues droites : 2,5 + déport de l'axe + demi-largeur.
		double flank = 10.0 + 2.5 + WheelLayout.axleOffset(WheelSize.SMALL) + WheelSize.SMALL.definition().width() / 2.0;
		int block = (int) Math.floor(flank + 0.005);
		BlockBoxes panel = BlockBoxes.ofBoxes(flank + 0.005 - block, 0.0, 0.0, 1.0, 1.0, 1.0);
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> y < FLOOR ? BlockBoxes.FULL : x == block && y < FLOOR + 3 ? panel : BlockBoxes.EMPTY);
		measure(String.format(Locale.ROOT, "le long d'un mur à %.0f m/s", speed), world, speed, 4);
	}

	/** Roues qui sentent un mur assez près pour en recevoir un contact, à la pose courante. */
	private static int wheelsAgainstAWall(WheelRig rig) {
		rig.body.refreshPose();
		WheelCast cast = rig.wheels.cast;
		int count = 0;
		for (int i = 0; i < rig.wheels.size(); i++) {
			cast.frame(rig.body, rig.wheels.states[i]);
			cast.profile(rig.world, rig.wheels.spec(i));
			boolean near = false;
			for (int ray : cast.wallRays) {
				near |= ray >= 0 && cast.wallGaps[ray] < WheelCast.RIM_MARGIN;
			}
			count += near ? 1 : 0;
		}
		return count;
	}

	private static void measure(String label, WheelTestWorld world, double speed, int againstWall) {
		WheelRig wheeled = truck(world, true).placeOnGround(10.0, FLOOR, 10.0);
		wheeled.ticks(100);
		assertTrue(wheeled.wheels.touchingCount() == 8 && wheeled.state.velocity.length() < 1.0e-3, "posé sur ses huit roues");
		assertEquals(againstWall, wheelsAgainstAWall(wheeled), "roues contre le mur au repos");
		RigidBodyState rest = new RigidBodyState();
		copy(wheeled.state, rest);
		rest.velocity.z = -speed;
		WheelRig bare = truck(world, false);
		copy(rest, bare.state);

		double cost = Double.POSITIVE_INFINITY;
		for (int attempt = 1; attempt <= 3 && cost > BUDGET_MS; attempt++) {
			for (int warm = 0; warm < 10; warm++) {
				batch(wheeled, rest);
				batch(bare, rest);
			}
			double[] withWheels = new double[BATCHES];
			double[] without = new double[BATCHES];
			for (int i = 0; i < BATCHES; i++) {
				withWheels[i] = batch(wheeled, rest);
				without[i] = batch(bare, rest);
			}
			Arrays.sort(withWheels);
			Arrays.sort(without);
			cost = withWheels[0] - without[0];
			System.out.println(String.format(Locale.ROOT, "[roues] coût de 8 roues %s à %d sous-pas (essai %d) : %.4f ms/tick (minimum des lots ; "
					+ "médianes %.4f avec, %.4f sans, écart %.4f ; budget %.2f)", label, SUBSTEPS, attempt, cost, withWheels[BATCHES / 2], without[BATCHES / 2],
				withWheels[BATCHES / 2] - without[BATCHES / 2], BUDGET_MS));
		}
		assertTrue(wheeled.wheels.touchingCount() == 8, "roues toujours au sol pendant la mesure");
		assertEquals(againstWall, wheelsAgainstAWall(wheeled), "roues toujours contre le mur pendant la mesure");
		assertTrue(cost <= BUDGET_MS, "8 roues " + label + ", 3 sous-pas : " + cost + " ms/tick");
	}
}
