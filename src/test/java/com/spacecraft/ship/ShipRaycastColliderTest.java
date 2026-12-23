package com.spacecraft.ship;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Lancer local des projectiles vanilla ({@link ShipRaycast#clipLocalColliders}, docs/PROJECTILES_DESIGN.md) : formes de collision
 * et non de contour, formes vides traversées, départ intérieur ignoré ou compté.
 */
class ShipRaycastColliderTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void collisionShapeNotOutline() {
		// Sable des âmes : contour d'un cube plein, collision de 14/16 de haut. Un rayon à y = 0,95 touche le contour, passe au-dessus
		// de la collision.
		ShipBlockStorage soulSand = new ShipBlockStorage();
		soulSand.setBlockState(new BlockPos(0, 0, 0), Blocks.SOUL_SAND.defaultBlockState());
		assertNotNull(ShipRaycast.clipLocal(soulSand, new Vec3(-2.0, 0.95, 0.5), new Vec3(3.0, 0.95, 0.5)), "contour touché");
		assertNull(ShipRaycast.clipLocalColliders(soulSand, new Vec3(-2.0, 0.95, 0.5), new Vec3(3.0, 0.95, 0.5), false),
			"collision passée au-dessus");
		ShipRaycast.LocalHit low = ShipRaycast.clipLocalColliders(soulSand, new Vec3(-2.0, 0.5, 0.5), new Vec3(3.0, 0.5, 0.5), false);
		assertNotNull(low, "plus bas : collision touchée");
		assertEquals(Direction.WEST, low.face());
		assertEquals(0.0, low.location().x, 1.0e-9);
	}

	@Test
	void emptyCollisionShapesAreCrossed() {
		// Herbe haute : contour non vide, collision vide.
		ShipBlockStorage grass = new ShipBlockStorage();
		grass.setBlockState(new BlockPos(0, 0, 0), Blocks.SHORT_GRASS.defaultBlockState());
		grass.setBlockState(new BlockPos(3, 0, 0), Blocks.STONE.defaultBlockState());
		ShipRaycast.LocalHit hit = ShipRaycast.clipLocalColliders(grass, new Vec3(-2.0, 0.3, 0.5), new Vec3(6.0, 0.3, 0.5), false);
		assertNotNull(hit, "la pierre derrière l'herbe arrête le projectile");
		assertEquals(new BlockPos(3, 0, 0), hit.pos(), "l'herbe (collision vide) est traversée");
		assertEquals(Direction.WEST, hit.face());
		assertEquals(3.0, hit.location().x, 1.0e-9);
		assertFalse(hit.inside());
		assertEquals(new BlockPos(0, 0, 0), ShipRaycast.clipLocal(grass, new Vec3(-2.0, 0.3, 0.5), new Vec3(6.0, 0.3, 0.5)).pos(),
			"le contour, lui, arrête le rayon sur l'herbe");
	}

	@Test
	void startInsideSkippedOrCounted() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), Blocks.STONE.defaultBlockState());
		storage.setBlockState(new BlockPos(3, 0, 0), Blocks.STONE.defaultBlockState());
		Vec3 start = new Vec3(0.5, 0.5, 0.5);
		Vec3 end = new Vec3(5.0, 0.5, 0.5);
		ShipRaycast.LocalHit counted = ShipRaycast.clipLocalColliders(storage, start, end, false);
		assertNotNull(counted);
		assertTrue(counted.inside(), "départ dans la pierre : impact intérieur");
		assertEquals(0.0, counted.t());
		assertEquals(new BlockPos(0, 0, 0), counted.pos());
		ShipRaycast.LocalHit skipped = ShipRaycast.clipLocalColliders(storage, start, end, true);
		assertNotNull(skipped);
		assertFalse(skipped.inside());
		assertEquals(new BlockPos(3, 0, 0), skipped.pos(), "bloc de départ ignoré : le suivant arrête le projectile");
		assertEquals(Direction.WEST, skipped.face());
		assertEquals((3.0 - 0.5) / 4.5, skipped.t(), 1.0e-9);
	}

	@Test
	void outlinePathUnchanged() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(2, 0, 0), Blocks.STONE.defaultBlockState());
		ShipRaycast.LocalHit hit = ShipRaycast.clipLocal(storage, new Vec3(-1.0, 0.5, 0.5), new Vec3(5.0, 0.5, 0.5));
		assertNotNull(hit);
		assertFalse(hit.inside());
		assertEquals(0.5, hit.t(), 1.0e-9);
		assertEquals(Direction.WEST, hit.face());
	}
}
