package com.spacecraft.ship.thrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.block.ship.ThrusterVisual;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Index des propulseurs (THRUSTER_EFFECTS_DESIGN §5.4, étape 5) : la tenue incrémentale par le journal du stockage donne exactement
 * la reconstruction complète, sur un stockage modifié au hasard (ajouts, retraits, réorientations, blocs sans rapport) ; débordement du
 * journal et changement d'instance de stockage : reconstruction ; rien ne change sans modification. Blocs vanilla orientables comme
 * propulseurs d'essai d'une case (le registre des blocs du mod est figé hors du jeu) : observateur = ionique, distributeur =
 * hydrogène, bouche au centre de la face avant.
 */
class ThrusterIndexTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Bouche des propulseurs d'essai : au centre de la face avant de la case, rayon 5 px, au ras de la face. */
	private static final ThrusterVisual MOUTH = ThrusterVisual.nozzle(8.0F, 8.0F, 0.0F, 5.0F, ThrusterVisual.Shape.ROUND);
	private static final Footprint SINGLE = Footprint.of(1, 1, 1);

	/** Observateurs (ioniques) et distributeurs (hydrogène) : propulseurs d'une case orientée ; un distributeur déclenché est « partiel ». */
	static final ThrusterIndex.Classifier VANILLA = new ThrusterIndex.Classifier() {
		@Override
		public ThrusterIndex.@Nullable Entry classify(BlockPos pos, BlockState state) {
			ThrusterType type;
			if (state.is(Blocks.OBSERVER)) {
				type = ThrusterType.ION;
			} else if (state.is(Blocks.DISPENSER)) {
				type = ThrusterType.HYDROGEN;
			} else {
				return null;
			}
			Direction facing = state.getValue(BlockStateProperties.FACING);
			boolean operational = !state.is(Blocks.DISPENSER) || !state.getValue(BlockStateProperties.TRIGGERED);
			Direction up = facing.getAxis().isVertical() ? Direction.NORTH : Direction.UP;
			ThrusterAnchors.Resolved anchors = ThrusterAnchors.resolve(MOUTH, SINGLE, AutoOrientation.of(facing, up), pos);
			return new ThrusterIndex.Entry(pos.asLong(), type, facing.getOpposite().ordinal(), operational, anchors, ThrusterIndex.seed(pos));
		}

		@Override
		public boolean mayBeThruster(BlockState state) {
			return state.is(Blocks.OBSERVER) || state.is(Blocks.DISPENSER);
		}
	};

	private static BlockState randomState(Random random) {
		Direction facing = Direction.values()[random.nextInt(6)];
		return switch (random.nextInt(6)) {
			case 0 -> Blocks.AIR.defaultBlockState();
			case 1 -> Blocks.STONE.defaultBlockState();
			case 2, 3 -> Blocks.OBSERVER.defaultBlockState().setValue(BlockStateProperties.FACING, facing);
			case 4 -> Blocks.DISPENSER.defaultBlockState().setValue(BlockStateProperties.FACING, facing);
			default -> Blocks.DISPENSER.defaultBlockState().setValue(BlockStateProperties.FACING, facing).setValue(BlockStateProperties.TRIGGERED, true);
		};
	}

	@Test
	void incrementalEqualsFullRebuild() {
		Random random = new Random(42L);
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int i = 0; i < 400; i++) {
			storage.setBlockState(new BlockPos(random.nextInt(40) - 20, random.nextInt(40) - 5, random.nextInt(40) - 20), randomState(random));
		}
		ThrusterIndex incremental = new ThrusterIndex(VANILLA);
		incremental.update(storage);
		assertEquals(1, incremental.rebuilds());
		for (int round = 0; round < 60; round++) {
			int changes = 1 + random.nextInt(round % 10 == 0 ? 200 : 25);
			for (int i = 0; i < changes; i++) {
				storage.setBlockState(new BlockPos(random.nextInt(40) - 20, random.nextInt(40) - 5, random.nextInt(40) - 20), randomState(random));
			}
			incremental.update(storage);
			ThrusterIndex full = new ThrusterIndex(VANILLA);
			full.rebuild(storage);
			assertEquals(full.snapshot(), incremental.snapshot(), "tour " + round + " : incrémental ≠ reconstruction");
		}
		assertEquals(1, incremental.rebuilds(), "aucune reconstruction tant que le journal suffit");
		assertTrue(incremental.incrementalUpdates() >= 50);
		assertTrue(incremental.size() > 50, "des propulseurs indexés : " + incremental.size());
	}

	@Test
	void nothingChangesWithoutModifications() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos pos = new BlockPos(3, 4, 5);
		storage.setBlockState(pos, Blocks.OBSERVER.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.SOUTH));
		ThrusterIndex index = new ThrusterIndex(VANILLA);
		assertTrue(index.update(storage));
		int version = index.version();
		assertFalse(index.update(storage), "rien de modifié");
		assertEquals(version, index.version());
		storage.setBlockState(pos.above(), Blocks.STONE.defaultBlockState());
		assertFalse(index.update(storage), "un bloc sans rapport ne change pas l'index");
		assertEquals(version, index.version());
		ThrusterIndex.Entry entry = index.get(pos.asLong());
		assertNotNull(entry);
		assertEquals(Direction.NORTH.ordinal(), entry.push(), "tuyère au sud : pousse au nord");
		assertEquals(Direction.SOUTH, entry.anchors().mouths().getFirst().axis());
		storage.setBlockState(pos, Blocks.AIR.defaultBlockState());
		assertTrue(index.update(storage));
		assertNull(index.get(pos.asLong()), "propulseur retiré");
	}

	@Test
	void overflowAndNewStorageRebuild() {
		Random random = new Random(3L);
		ShipBlockStorage storage = new ShipBlockStorage();
		ThrusterIndex index = new ThrusterIndex(VANILLA);
		index.update(storage);
		// Plus de modifications que le journal n'en garde : reconstruction complète.
		for (int i = 0; i < 3000; i++) {
			storage.setBlockState(new BlockPos(random.nextInt(30), random.nextInt(30), random.nextInt(30)), randomState(random));
		}
		index.update(storage);
		assertEquals(2, index.rebuilds(), "journal débordé : reconstruction");
		ThrusterIndex full = new ThrusterIndex(VANILLA);
		full.rebuild(storage);
		assertEquals(full.snapshot(), index.snapshot());
		// Nouvelle instance (contenu complet, scission, fusion) : reconstruction.
		ShipBlockStorage other = new ShipBlockStorage();
		other.setBlockState(BlockPos.ZERO, Blocks.DISPENSER.defaultBlockState());
		assertTrue(index.update(other));
		assertEquals(3, index.rebuilds());
		assertEquals(1, index.size());
		assertEquals(ThrusterType.HYDROGEN, index.entries().iterator().next().type());
	}

	@Test
	void plumeBoundsCoverEveryMouthAtFullReach() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), Blocks.OBSERVER.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.WEST));
		storage.setBlockState(new BlockPos(5, 2, 0), Blocks.DISPENSER.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.UP));
		ThrusterIndex index = new ThrusterIndex(VANILLA);
		index.update(storage);
		double[] box = index.plumeBounds();
		assertNotNull(box);
		double ionReach = PlumeGeometry.reach(PlumeStyle.ION, 5.0 / 16.0);
		double hydrogenReach = PlumeGeometry.reach(PlumeStyle.HYDROGEN, 5.0 / 16.0);
		assertEquals(0.0 - ionReach - PlumeGeometry.HALO_RADIUS * 5.0 / 16.0, box[0], 1.0e-9, "ionique vers l'ouest");
		assertEquals(3.0 + hydrogenReach + PlumeGeometry.HALO_RADIUS * 5.0 / 16.0, box[4], 1.0e-9, "hydrogène vers le haut");
		assertNull(new ThrusterIndex(VANILLA).plumeBounds(), "sans bouche : rien");
	}
}
