package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Recouvrement de deux blocs de grilles différentes : profondeurs connues, tolérance de 0,1 bloc. */
class GridOverlapTest {
	/** Case de la cible, loin de l'origine comme dans une vraie partie. */
	private static final BlockPos CELL = new BlockPos(4_000_003, 70, -7_000_011);
	private static final Quaterniond STRAIGHT = new Quaterniond();

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Bloc {@code state} dont le centre est décalé de {@code (x, y, z)} depuis celui de {@code CELL} et tourné de {@code rotation} autour de lui. */
	private static boolean hits(BlockState state, double x, double y, double z, Quaterniond rotation, BlockState target) {
		Vector3d center = new Vector3d(0.5, 0.5, 0.5);
		ShipTransform pose = new ShipTransform(new Vector3d(CELL.getX() + 0.5 + x, CELL.getY() + 0.5 + y, CELL.getZ() + 0.5 + z), rotation, center);
		GridOverlap overlap = new GridOverlap(pose, ShipTransform.IDENTITY, (tx, ty, tz) -> CELL.equals(new BlockPos(tx, ty, tz)) ? target : null, null, 0.1);
		boolean found = overlap.hits(state, 0, 0, 0);
		if (found) {
			assertEquals(CELL, overlap.hit(), "case du bloc gênant");
		}
		// Dans l'autre sens, même réponse.
		ShipTransform cell = new ShipTransform(new Vector3d(CELL.getX() + 0.5, CELL.getY() + 0.5, CELL.getZ() + 0.5), STRAIGHT, center);
		GridOverlap reverse = new GridOverlap(cell, pose, (tx, ty, tz) -> tx == 0 && ty == 0 && tz == 0 ? state : null, null, 0.1);
		assertEquals(found, reverse.hits(target, 0, 0, 0), "dans l'autre sens");
		return found;
	}

	/** Grilles alignées : même case refusée, y compris pour une dalle, une vitre ou une porte ; faces qui se touchent permises. */
	@Test
	void alignedGrids() {
		BlockState stone = Blocks.STONE.defaultBlockState();
		BlockState bottom = Blocks.STONE_SLAB.defaultBlockState();
		BlockState top = bottom.setValue(SlabBlock.TYPE, SlabType.TOP);
		BlockState pane = Blocks.GLASS_PANE.defaultBlockState();
		BlockState door = Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, false);
		for (BlockState thin : new BlockState[] {stone, bottom, top, pane, door}) {
			assertEquals(true, hits(stone, 0.0, 0.0, 0.0, STRAIGHT, thin), "cube dans " + thin);
			assertEquals(true, hits(thin, 0.0, 0.0, 0.0, STRAIGHT, thin), "deux fois " + thin);
		}
		assertEquals(false, hits(bottom, 0.0, 0.0, 0.0, STRAIGHT, top), "deux moitiés de la même case");
		for (int side = 0; side < 6; side++) {
			double x = side == 0 ? 1.0 : side == 1 ? -1.0 : 0.0;
			double y = side == 2 ? 1.0 : side == 3 ? -1.0 : 0.0;
			double z = side == 4 ? 1.0 : side == 5 ? -1.0 : 0.0;
			assertEquals(false, hits(stone, x, y, z, STRAIGHT, stone), "face contre face, côté " + side);
			assertEquals(false, hits(stone, 0.92 * x, 0.92 * y, 0.92 * z, STRAIGHT, stone), "0,08 bloc, côté " + side);
			assertEquals(true, hits(stone, 0.88 * x, 0.88 * y, 0.88 * z, STRAIGHT, stone), "0,12 bloc, côté " + side);
		}
		// Un tapis a 1/16 de bloc, moins que la tolérance : permis au ras du sol de la case, pas au cœur d'un bloc.
		BlockState carpet = Blocks.CARPET.pick(DyeColor.WHITE).defaultBlockState();
		assertEquals(false, hits(stone, 0.0, 0.0, 0.0, STRAIGHT, carpet), "cube posé sur le sol, tapis compris");
		assertEquals(true, hits(stone, 0.0, -0.5, 0.0, STRAIGHT, carpet), "tapis au milieu du cube");
	}

	/** Grilles de travers : coin et arêtes croisées, à la profondeur exacte. */
	@Test
	void tiltedGrids() {
		BlockState stone = Blocks.STONE.defaultBlockState();
		Quaterniond eighth = new Quaterniond().rotateY(Math.PI / 4.0);
		double corner = 0.5 + Math.sqrt(0.5);
		assertEquals(false, hits(stone, corner, 0.0, 0.0, eighth, stone), "coin contre une face");
		assertEquals(false, hits(stone, corner - 0.09, 0.0, 0.0, eighth, stone), "coin enfoncé de 0,09");
		assertEquals(true, hits(stone, corner - 0.11, 0.0, 0.0, eighth, stone), "coin enfoncé de 0,11");

		// Une arête en haut, une arête en bas, à angle droit : aucun sommet de l'un n'est dans l'autre.
		Quaterniond along = new Quaterniond().rotateX(Math.PI / 4.0);
		Quaterniond across = new Quaterniond().rotateZ(Math.PI / 4.0);
		for (double depth : new double[] {-0.05, 0.09, 0.11, 0.3}) {
			ShipTransform lower = new ShipTransform(new Vector3d(100.0, 50.0, 100.0), along, new Vector3d(0.5, 0.5, 0.5));
			ShipTransform upper = new ShipTransform(new Vector3d(100.0, 50.0 + 2.0 * Math.sqrt(0.5) - depth, 100.0), across, new Vector3d(0.5, 0.5, 0.5));
			GridOverlap overlap = new GridOverlap(upper, lower, (x, y, z) -> x == 0 && y == 0 && z == 0 ? stone : null, null, 0.1);
			assertEquals(depth > 0.1, overlap.hits(stone, 0, 0, 0), "arêtes croisées, " + depth);
		}
	}
}
