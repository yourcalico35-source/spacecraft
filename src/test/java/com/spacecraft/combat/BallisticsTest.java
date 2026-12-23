package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Balistique (P9_DESIGN §8.3) : dispersion dans le cône et déterministe ; balayage relatif contre un vaisseau rapide
 * (« RelativeSweepTest » du §18) : une coque d'un bloc lancée à 100 m/s est toujours touchée par une balle à 400 m/s de face
 * (rapprochement de 25 m par tick, pour tous les décalages de départ), au point de rencontre exact ; par le travers, quand
 * le vaisseau passe devant la balle pendant le tick (le test naïf contre la seule pose de fin de tick la manque) ; et pendant
 * une rotation de 90° en un tick.
 */
class BallisticsTest {
	private static final double TICK = 0.05;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void spreadStaysInConeAndIsDeterministic() {
		Vec3 axis = new Vec3(0.3, -0.2, 1.0);
		double half = Math.toRadians(0.6);
		RandomSource a = RandomSource.create(7L);
		RandomSource b = RandomSource.create(7L);
		Vec3 sum = Vec3.ZERO;
		for (int i = 0; i < 5_000; i++) {
			Vec3 dir = Spread.disperse(axis, half, a);
			assertEquals(1.0, dir.length(), 1.0e-9);
			assertTrue(TurretAim.angleBetween(dir, axis) <= half + 1.0e-9, "dans le cône");
			assertEquals(dir, Spread.disperse(axis, half, b), "même graine, même tir");
			sum = sum.add(dir);
		}
		assertTrue(TurretAim.angleBetween(sum, axis) < Math.toRadians(0.02), "centré sur l'axe");
		assertEquals(axis.normalize(), Spread.disperse(axis, 0.0, a), "sans dispersion : l'axe");
	}

	/** Mur d'un bloc d'épaisseur (x = 0), 5 × 5 en y et z ; centre de masse au centre du bloc (0, 0, 0). */
	private static ShipBlockStorage wall() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int y = -2; y <= 2; y++) {
			for (int z = -2; z <= 2; z++) {
				storage.setBlockState(new BlockPos(0, y, z), Blocks.STONE.defaultBlockState());
			}
		}
		return storage;
	}

	private static ShipTransform pose(Vec3 position, double yawRad) {
		return new ShipTransform(new Vector3d(position.x, position.y, position.z), new Quaterniond().rotateY(yawRad), new Vector3d(0.5, 0.5, 0.5));
	}

	@Test
	void headOnHundredMetresPerSecondIsAlwaysHit() {
		ShipBlockStorage storage = wall();
		// Vaisseau à 100 m/s vers −X, balle à 400 m/s vers +X : 25 m de rapprochement par tick, mur d'un bloc.
		Vec3 shipVelocity = new Vec3(-100.0, 0.0, 0.0);
		Vec3 bulletVelocity = new Vec3(400.0, 0.0, 0.0);
		for (double offset = 0.0; offset < 25.0; offset += 0.37) {
			Vec3 ship0 = new Vec3(30.0 + offset, 64.0, 0.0);
			Vec3 bullet0 = new Vec3(0.0, 64.2, 0.3);
			ShipRaycast.LocalHit hit = null;
			for (int tick = 0; tick < 10 && hit == null; tick++) {
				ShipTransform previous = pose(ship0.add(shipVelocity.scale(tick * TICK)), 0.0);
				ShipTransform current = pose(ship0.add(shipVelocity.scale((tick + 1) * TICK)), 0.0);
				Vec3 from = bullet0.add(bulletVelocity.scale(tick * TICK));
				Vec3 to = bullet0.add(bulletVelocity.scale((tick + 1) * TICK));
				hit = RelativeSweep.sweep(storage, previous, current, from, to);
				if (hit != null) {
					assertEquals(new BlockPos(0, 0, 0), hit.pos(), "bloc du centre du mur");
					assertEquals(Direction.WEST, hit.face(), "face tournée vers la balle");
					// Point d'impact : là où la balle et la face avant du mur se rencontrent pendant le tick.
					Vec3 impact = RelativeSweep.worldPoint(from, to, hit.t());
					double face = previous.toWorld(new Vec3(0.0, 0.5, 0.5)).x + shipVelocity.x * TICK * hit.t();
					assertEquals(face, impact.x, 1.0e-6, "point d'impact au point de rencontre");
				}
			}
			assertNotNull(hit, "touché (décalage " + offset + ")");
		}
	}

	@Test
	void crossingShipIsHitWhereNaiveTestMisses() {
		ShipBlockStorage storage = wall();
		// Le vaisseau passe à 100 m/s en z devant une balle à 60 m/s en x : il couvre z = 0 au moment où la balle franchit son
		// épaisseur (t ∈ [1/6, 1/2] du tick), mais l'a dépassé en fin de tick.
		Vec3 shipVelocity = new Vec3(0.0, 0.0, 100.0);
		Vec3 ship0 = new Vec3(10.0, 64.0, -5.0 / 3.0);
		ShipTransform previous = pose(ship0, 0.0);
		ShipTransform current = pose(ship0.add(shipVelocity.scale(TICK)), 0.0);
		Vec3 from = new Vec3(9.0, 64.0, 0.0);
		Vec3 to = new Vec3(12.0, 64.0, 0.0);
		ShipRaycast.LocalHit hit = RelativeSweep.sweep(storage, previous, current, from, to);
		assertNotNull(hit, "touché par le travers");
		assertTrue(hit.t() > 1.0 / 6.0 - 1.0e-9 && hit.t() < 0.5, "pendant la traversée de l'épaisseur : " + hit.t());
		assertNull(ShipRaycast.clipLocal(storage, current.toLocal(from), current.toLocal(to)), "naïf (pose de fin de tick) : manqué");
	}

	@Test
	void rotatingShipIsHit() {
		ShipBlockStorage storage = wall();
		// Rotation maximale (π rad/s, 9° par tick) autour du centre du mur, dans toutes les orientations de départ, y compris de
		// profil : la balle qui passe par le centre le touche toujours (sous-pas de 2° au plus).
		double perTick = Math.toDegrees(Math.PI * TICK);
		assertEquals(5, RelativeSweep.steps(pose(Vec3.ZERO, 0.0), pose(Vec3.ZERO, Math.toRadians(perTick))), "9° : cinq sous-pas");
		for (double start = -180.0; start < 180.0; start += 7.5) {
			for (double sign : new double[] {-1.0, 1.0}) {
				ShipTransform previous = pose(new Vec3(10.0, 64.0, 0.0), Math.toRadians(start));
				ShipTransform current = pose(new Vec3(10.0, 64.0, 0.0), Math.toRadians(start + sign * perTick));
				assertNotNull(RelativeSweep.sweep(storage, previous, current, new Vec3(0.0, 64.3, 0.2), new Vec3(20.0, 64.3, 0.2)),
					"touché pendant une rotation rapide (départ " + start + "°, sens " + sign + ")");
			}
		}
		// Hors de sa trajectoire : jamais touché.
		ShipTransform still = pose(new Vec3(10.0, 64.0, 0.0), 0.0);
		assertNull(RelativeSweep.sweep(storage, still, still, new Vec3(0.0, 70.0, 0.0), new Vec3(20.0, 70.0, 0.0)), "au-dessus : manqué");
	}
}
