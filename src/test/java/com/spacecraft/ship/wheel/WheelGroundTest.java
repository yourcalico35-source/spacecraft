package com.spacecraft.ship.wheel;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionWorld;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Même mesure pour les trois tailles de roue (revue des roues) : écart entre le cylindre de chaque roue et les blocs, au repos et en
 * roulant, à vide et à la charge nominale, sur sol plat, dalle, rampe de dalles et marche d'un bloc (2×2 et 3×3 ; hors de portée de la
 * 1×1). Négatif : la roue est dans le bloc. Compression relancée à la pose de fin de tick ({@link WheelCast#compressions}), celle où la
 * roue est dessinée : celle du solveur date du début du dernier sous-pas.
 */
class WheelGroundTest {
	private static final int FLOOR = 64;
	/** Écart toléré au repos, et en roulant sur sol plat (blocs). */
	private static final double FLAT_TOLERANCE = 0.02;
	/**
	 * Écart toléré (blocs) quand une roue franchit une arête, par taille : l'arête passe entre deux rayons du profil (limite connue du
	 * profil discret, proportionnelle au rayon ; mesuré 0,088 / 0,167 / 0,177).
	 */
	private static final double[] EDGE_TOLERANCE = {0.10, 0.18, 0.19};
	/** Écart toléré à l'arrêt après l'obstacle : une roue peut s'arrêter à cheval sur une arête (mesuré 0,054). */
	private static final double STOPPED_TOLERANCE = 0.07;
	/** Premier obstacle : blocs z &lt; OBSTACLE (l'avant du véhicule est vers −Z). */
	private static final int OBSTACLE = -4;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Terrain en travers de la marche : hauteur (demi-blocs) au-dessus du sol, par rangée z. */
	private enum Ground {
		FLAT("sol plat"), SLAB("dalle"), RAMP("rampe de dalles"), STEP("marche d'un bloc");

		final String label;

		Ground(String label) {
			this.label = label;
		}

		int halves(int z) {
			if (z >= OBSTACLE) {
				return 0;
			}
			return switch (this) {
				case FLAT -> 0;
				case SLAB -> 1;
				case RAMP -> Math.min(1 + (OBSTACLE - 1 - z), 4);
				case STEP -> 2;
			};
		}

		WheelTestWorld world() {
			return new WheelTestWorld((x, y, z) -> {
				int left = 2 * (FLOOR - y) + halves(z);
				return left >= 2 ? BlockBoxes.FULL : left == 1 ? BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, 0.5, 1.0) : BlockBoxes.EMPTY;
			});
		}

		double top(double z) {
			return FLOOR + halves((int) Math.floor(z)) / 2.0;
		}
	}

	private static WheelRig vehicle(WheelSize size, CollisionWorld world, boolean loaded) {
		List<Function<CollisionWorld, WheelRig>> vehicles = List.of(WheelGripTest::rover, WheelGripTest::truck, WheelGripTest::carrier);
		WheelRig rig = vehicles.get(size.ordinal()).apply(world);
		if (loaded) {
			double nominal = size.definition().nominalLoadKg() * rig.specs.size();
			int middleX = size.ordinal() + 1;
			int middleZ = new int[] {2, 4, 6}[size.ordinal()];
			rig.block(middleX, 2, middleZ, nominal - rig.mass()).build();
		}
		return rig;
	}

	/** Écart au terrain de la roue la plus basse (blocs) ; dans un bloc : −(distance à la face la plus proche, dessus ou devant). */
	private static double clearance(WheelRig rig, Ground ground) {
		double lowest = Double.POSITIVE_INFINITY;
		double[] center = new double[3];
		double[] compression = new double[rig.wheels.size()];
		WheelCast.compressions(rig.body, rig.world, compression, new boolean[compression.length]);
		for (int i = 0; i < rig.wheels.size(); i++) {
			WheelSet.Spec spec = rig.wheels.spec(i);
			double r = spec.size().definition().radius();
			WheelGeometry.center(spec, compression[i], center);
			for (int degrees = -90; degrees <= 90; degrees += 2) {
				double angle = Math.toRadians(degrees);
				Vector3d point = new Vector3d(center[0], center[1] - r * Math.cos(angle), center[2] + r * Math.sin(angle));
				rig.state.rotation.transform(point.sub(rig.centerOfMass)).add(rig.state.position);
				double gap = point.y - ground.top(point.z);
				if (gap < 0.0) {
					// Face avant du bloc : première rangée, vers l'arrière du véhicule, dont le dessus est sous le point.
					int z = (int) Math.floor(point.z);
					while (z < OBSTACLE && ground.top(z) > point.y) {
						z++;
					}
					if (ground.top(z) <= point.y) {
						gap = Math.max(gap, -(z - point.z));
					}
				}
				lowest = Math.min(lowest, gap);
			}
		}
		return lowest;
	}

	private static double tiltDegrees(WheelRig rig) {
		return Math.toDegrees(Math.acos(Math.min(1.0, rig.state.rotation.transform(new Vector3d(0.0, 1.0, 0.0)).y)));
	}

	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void wheelsStayOnTheirBlocks(WheelSize size) {
		for (boolean loaded : new boolean[] {false, true}) {
			for (Ground ground : Ground.values()) {
				if (ground == Ground.STEP && size == WheelSize.SMALL) {
					continue;
				}
				WheelRig rig = vehicle(size, ground.world(), loaded);
				rig.placeOnGround(0.0, FLOOR, 4.0).ticks(150);
				double rest = clearance(rig, ground);
				double tilt = tiltDegrees(rig);
				double compression = rig.wheels.compression(0);
				double startZ = rig.state.position.z;
				rig.state.velocity.set(0.0, 0.0, -4.0);
				rig.controls = WheelRig.controls(0.0, 0.0, -0.5, 0.0, false, true, false);
				double low = 0.0;
				for (int tick = 0; tick < 100; tick++) {
					rig.tick();
					low = Math.min(low, clearance(rig, ground));
				}
				double travelled = startZ - rig.state.position.z;
				rig.controls = WheelRig.controls(0.0, 0.0, 0.0, 0.0, true, true, false);
				rig.ticks(200);
				double end = clearance(rig, ground);
				System.out.printf(Locale.ROOT, "[roues, sol] %s | %.1f t | %s | repos %+.4f (compression %.3f, incliné %.2f°) | en roulant %+.4f au plus bas sur %.0f blocs | arrêt %+.4f, incliné %.2f°%n",
					size.suffix(), rig.mass() / 1000.0, ground.label, rest, compression, tilt, low, travelled, end, tiltDegrees(rig));
				String label = size.suffix() + (loaded ? " chargé, " : " à vide, ") + ground.label;
				assertTrue(Math.abs(rest) <= FLAT_TOLERANCE && tilt < 0.5, label + " : posé et d'aplomb au repos, écart " + rest + ", " + tilt + "°");
				assertTrue(travelled > 12.0, label + " : le véhicule passe, " + travelled + " blocs");
				assertTrue(low >= -(ground == Ground.FLAT ? FLAT_TOLERANCE : EDGE_TOLERANCE[size.ordinal()]), label + " : roue dans le bloc en roulant, " + low);
				assertTrue(end >= -STOPPED_TOLERANCE, label + " : roue dans le bloc à l'arrêt, " + end);
			}
		}
	}
}
