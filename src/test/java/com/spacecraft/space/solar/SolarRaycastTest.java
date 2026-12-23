package com.spacecraft.space.solar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Rayons solaires (P6B_DESIGN §4.1) sur des mondes synthétiques : occlusion, verre transparent, fin dégagée (chunk absent),
 * parcours sans trou, et ombre propre d'un vaisseau tourné de 90° autour de chaque axe.
 */
class SolarRaycastTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Monde de voxels pleins ; au-delà de {@code end} en y, le rayon s'arrête dégagé. */
	private record Voxels(Set<BlockPos> solid, int end) implements VoxelOccluder {
		@Override
		public int sample(int x, int y, int z) {
			if (y > end) {
				return END_CLEAR;
			}
			return solid.contains(new BlockPos(x, y, z)) ? BLOCKED : CLEAR;
		}
	}

	@Test
	void blockOnTheWayCastsAShadow() {
		Set<BlockPos> solid = new HashSet<>();
		solid.add(new BlockPos(10, 10, 0));
		Voxels world = new Voxels(solid, 300);
		// Soleil à 45° vers +X : depuis (0,5 ; 0,5), le rayon passe par (10,5 ; 10,5).
		assertFalse(SolarRaycast.isClear(world, 0.5, 0.5, 0.5, 1, 1, 0, 256), "bloc sur le trajet");
		assertTrue(SolarRaycast.isClear(world, 0.5, 0.5, 2.5, 1, 1, 0, 256), "trajet voisin dégagé");
		assertTrue(SolarRaycast.isClear(world, 0.5, 0.5, 0.5, 1, 1, 0, 9), "bloc au-delà de la portée");
	}

	@Test
	void endOfDataIsClear() {
		Set<BlockPos> solid = new HashSet<>();
		solid.add(new BlockPos(0, 50, 0));
		assertTrue(SolarRaycast.isClear(new Voxels(solid, 20), 0.5, 0.5, 0.5, 0, 1, 0, 256), "chunk absent : dégagé");
		assertFalse(SolarRaycast.isClear(new Voxels(solid, 100), 0.5, 0.5, 0.5, 0, 1, 0, 256));
	}

	/** Diagonale exacte : le parcours de voxels ne saute aucun bloc d'arête (un bloc touché en coin compte). */
	@Test
	void traversalDoesNotSkipVoxels() {
		for (int step = 1; step < 40; step++) {
			Set<BlockPos> solid = new HashSet<>();
			solid.add(new BlockPos(step, step, step));
			assertFalse(SolarRaycast.isClear(new Voxels(solid, 300), 0.5, 0.5, 0.5, 1, 1, 1, 256), "diagonale, bloc " + step);
		}
	}

	@Test
	void glassLetsTheSunThroughButStoneDoesNot() {
		assertFalse(SolarExposure.occludes(Blocks.AIR.defaultBlockState()));
		assertFalse(SolarExposure.occludes(Blocks.GLASS.defaultBlockState()), "verre transparent");
		assertFalse(SolarExposure.occludes(Blocks.GLASS_PANE.defaultBlockState()), "vitre transparente");
		assertTrue(SolarExposure.occludes(Blocks.STONE.defaultBlockState()));
		assertTrue(SolarExposure.occludes(Blocks.IRON_BLOCK.defaultBlockState()));
	}

	@Test
	void spaceSunDirectionMatchesTheDimension() {
		Vec3 sun = SunDirection.ofAngle(320.0F);
		assertEquals(0.643, sun.x, 0.001);
		assertEquals(0.766, sun.y, 0.001);
		assertEquals(0.0, sun.z, 1.0e-9);
	}

	/**
	 * Ombre propre : une dalle de pierre au-dessus d'un panneau, dans le repère local. Le vaisseau est tourné de 90° autour
	 * de chaque axe et le soleil (monde) choisi pour tomber, en local, juste au-dessus du panneau : ombre ; puis le soleil
	 * opposé : dégagé.
	 */
	@Test
	void selfShadowFollowsTheShipRotation() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos panel = new BlockPos(2, 0, 2);
		storage.setBlockState(panel, Blocks.DAYLIGHT_DETECTOR.defaultBlockState());
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 5; z++) {
				storage.setBlockState(new BlockPos(x, 3, z), Blocks.STONE.defaultBlockState());
			}
		}
		Vec3 origin = Vec3.atCenterOf(panel).add(0.0, 0.5 + 0.51, 0.0);
		for (Vector3d axis : new Vector3d[] {new Vector3d(1, 0, 0), new Vector3d(0, 1, 0), new Vector3d(0, 0, 1)}) {
			Quaterniond rotation = new Quaterniond().rotationAxis(Math.PI / 2, axis.x, axis.y, axis.z);
			// Soleil monde = R·(haut local) : en local il pointe vers le haut, à travers la dalle.
			Vector3d sunWorld = rotation.transform(new Vector3d(0.1, 1, 0.05).normalize(), new Vector3d());
			Vector3d sunLocal = rotation.transformInverse(sunWorld, new Vector3d());
			assertFalse(SolarExposure.localRayClear(storage, origin, new Vec3(sunLocal.x, sunLocal.y, sunLocal.z)), "dalle au-dessus, axe " + axis);
			assertTrue(SolarExposure.localRayClear(storage, origin, new Vec3(-sunLocal.x, -sunLocal.y, -sunLocal.z)), "soleil opposé, axe " + axis);
		}
		// Le panneau voit le ciel par le côté (+X) : rayon presque horizontal, sous la dalle.
		assertTrue(SolarExposure.localRayClear(storage, origin, new Vec3(1, 0.1, 0)), "par le côté, sous la dalle");
	}
}
