package com.spacecraft.test;

import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Sonde des barrières ({@link BarrierProbe#touchingBarrier}) : elle cherche dans la boîte de la coque entière, pas dans la boîte d'un
 * bloc de l'entité, et ne retient que les barrières qu'une case touche vraiment.
 */
public class BarrierProbeGameTests {
	/**
	 * Vaisseau en L de 7 cases (bras de 5 cases selon x, retour de 2 selon z) : une barrière dans sa boîte mais à un bloc de toute case
	 * n'est pas signalée ; une barrière contre la case du bout du bras, à 4 blocs de l'origine et hors de la boîte de l'entité
	 * (un bloc autour du centre de masse), l'est.
	 */
	@GameTest(maxTicks = 20, environment = "spacecraft-test:ship_gravity_off")
	public void farCellTouchingABarrierIsReported(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x <= 4; x++) {
			storage.setBlockState(new BlockPos(x, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		}
		storage.setBlockState(new BlockPos(0, 0, 1), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 0, 2), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		// Cases dans le monde : x de 1 à 6 (bras), z de 2 à 5 (retour), y de 2 à 3.
		ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(1, 2, 2));
		try {
			BlockPos inside = new BlockPos(4, 2, 4);
			helper.setBlock(inside, Blocks.BARRIER);
			helper.assertTrue(ship.getWorldBounds().contains(Vec3.atCenterOf(helper.absolutePos(inside))),
				"la barrière du creux est dans la boîte de la coque : " + ship.getWorldBounds());
			BlockPos none = BarrierProbe.touchingBarrier(helper.getLevel(), ship);
			helper.assertTrue(none == null, "barrière à un bloc de toute case signalée : " + none);
			BlockPos end = new BlockPos(6, 2, 2);
			helper.setBlock(end, Blocks.BARRIER);
			AABB entityBox = ship.getBoundingBox().inflate(0.05);
			helper.assertFalse(entityBox.intersects(new AABB(helper.absolutePos(end))),
				"la barrière du bout doit être hors de la boîte de l'entité : " + entityBox);
			BlockPos found = BarrierProbe.touchingBarrier(helper.getLevel(), ship);
			helper.assertTrue(helper.absolutePos(end).equals(found), "barrière contre la case du bout : " + found + " au lieu de "
				+ helper.absolutePos(end));
		} finally {
			ship.discard();
		}
		helper.succeed();
	}
}
