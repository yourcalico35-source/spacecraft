package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Balayage relatif à lanceur choisi ({@link RelativeSweep.Clipper}, docs/PROJECTILES_DESIGN.md) : le chemin sans lanceur est
 * l'ancien (formes de contour, mêmes résultats) ; avec les formes de collision, un mur fin qui avance d'un bloc par tick vers une
 * flèche lente est touché ; le départ intérieur suit le lanceur.
 */
class RelativeSweepClipperTest {
	private static final double TICK = 0.05;
	private static final RelativeSweep.Clipper COLLIDERS = (storage, start, end) -> ShipRaycast.clipLocalColliders(storage, start, end, false);
	private static final RelativeSweep.Clipper COLLIDERS_SKIP = (storage, start, end) -> ShipRaycast.clipLocalColliders(storage, start, end, true);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Mur (x = 0) de 5 × 5 en y et z, un bloc de pierre d'épaisseur. */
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
	void defaultPathEqualsOutlineClipper() {
		ShipBlockStorage storage = wall();
		for (double yaw = 0.0; yaw < 1.0; yaw += 0.13) {
			ShipTransform previous = pose(new Vec3(10.0, 64.0, 0.0), yaw);
			ShipTransform current = pose(new Vec3(9.0, 64.0, 0.2), yaw + 0.15);
			Vec3 from = new Vec3(0.0, 64.3, 0.1);
			Vec3 to = new Vec3(20.0, 64.3, 0.1);
			ShipRaycast.LocalHit a = RelativeSweep.sweep(storage, previous, current, from, to);
			ShipRaycast.LocalHit b = RelativeSweep.sweep(storage, previous, current, from, to, ShipRaycast::clipLocal);
			assertNotNull(a);
			assertEquals(a, b, "ancien chemin = lanceur de contour (lacet " + yaw + ")");
		}
	}

	@Test
	void thinWallAdvancingOneBlockPerTickIsHit() {
		ShipBlockStorage storage = wall();
		// Mur à 20 m/s vers −X (1 bloc par tick), flèche lente à 0,4 bloc par tick vers +X : 1,4 bloc de rapprochement par tick, pour
		// tous les décalages de départ ; touchée sur la face ouest, au point de rencontre.
		for (double offset = 0.0; offset < 1.4; offset += 0.07) {
			Vec3 ship0 = new Vec3(6.0 + offset, 64.0, 0.0);
			Vec3 arrow0 = new Vec3(0.0, 64.2, 0.3);
			ShipRaycast.LocalHit hit = null;
			for (int tick = 0; tick < 10 && hit == null; tick++) {
				ShipTransform previous = pose(ship0.add(-tick, 0.0, 0.0), 0.0);
				ShipTransform current = pose(ship0.add(-(tick + 1), 0.0, 0.0), 0.0);
				Vec3 from = arrow0.add(0.4 * tick, 0.0, 0.0);
				Vec3 to = arrow0.add(0.4 * (tick + 1), 0.0, 0.0);
				hit = RelativeSweep.sweep(storage, previous, current, from, to, COLLIDERS);
				if (hit != null) {
					assertEquals(Direction.WEST, hit.face());
					assertFalse(hit.inside());
					Vec3 impact = RelativeSweep.worldPoint(from, to, hit.t());
					double face = previous.toWorld(new Vec3(0.0, 0.5, 0.5)).x - 1.0 * hit.t();
					assertEquals(face, impact.x, 1.0e-6, "au point de rencontre (décalage " + offset + ")");
				}
			}
			assertNotNull(hit, "touché (décalage " + offset + ")");
		}
	}

	@Test
	void startInsideFollowsClipperAcrossSubSteps() {
		ShipBlockStorage storage = wall();
		// Rotation de 9° (cinq sous-pas) : départ au cœur du mur, sortie vers +X.
		ShipTransform previous = pose(new Vec3(10.0, 64.0, 0.0), 0.0);
		ShipTransform current = pose(new Vec3(10.0, 64.0, 0.0), Math.toRadians(9.0));
		Vec3 from = previous.toWorld(new Vec3(0.5, 0.5, 0.5));
		Vec3 to = from.add(3.0, 0.0, 0.0);
		assertEquals(5, RelativeSweep.steps(previous, current));
		ShipRaycast.LocalHit counted = RelativeSweep.sweep(storage, previous, current, from, to, COLLIDERS);
		assertNotNull(counted);
		assertTrue(counted.inside(), "départ intérieur compté : drapeau gardé à travers les sous-pas");
		assertEquals(0.0, counted.t());
		assertNull(RelativeSweep.sweep(storage, previous, current, from, to, COLLIDERS_SKIP), "ignoré : la flèche sort du mur");
		ShipTransform still = pose(new Vec3(10.0, 64.0, 0.0), 0.0);
		assertNull(RelativeSweep.sweep(storage, still, still, from, to, COLLIDERS_SKIP), "un seul pas : de même");
	}
}
