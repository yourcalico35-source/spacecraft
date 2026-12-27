package com.spacecraft.test;

import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity.Status;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Piston à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN, lot 5), face à l'ancien : même course, même vitesse et même force, tick par
 * tick, dans les 24 orientations, au sol et à bord ; convoyeurs par le dos et la tête ; tête gardée par une scission, libérée quand sa case arrière casse. Le
 * passage base ↔ vaisseau et le rechargement sont dans {@link JointConversionGameTests}, l'impression d'un plan dans
 * {@link BlueprintPrintGameTests}, la limite de grilles dans {@link BaseLimitGameTests}.
 */
public class SizedPistonGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String TALL = "spacecraft-test:empty_48x24x8";
	/** Course réglée des essais (blocs). */
	private static final double REACH = 3.0;
	private static final double SAME = 1.0e-9;

	/** Un piston d'un essai : sa base, à bord de {@code ship} ou du monde (null), sa case avant dans sa grille et son orientation. */
	private record Lane(String label, JointBaseBlockEntity base, @Nullable ShipEntity ship, BlockPos front, ShapeOrientation orientation) {
	}

	private static BlockState state(Block block, ShapeOrientation orientation) {
		return block instanceof FootprintBlock ? Footprints.mainState(block, orientation, BuildStage.COMPLETE)
			: FacingRollBlock.withOrientation(block.defaultBlockState(), orientation);
	}

	/** Piston dont la case avant est en {@code front}, une armure (ancien) ou sa case arrière (nouveau) derrière elle, puis une batterie pleine. */
	private static Lane lane(GameTestHelper helper, Block block, BlockPos front, ShapeOrientation orientation, boolean aboard) {
		Direction back = orientation.north().getOpposite();
		String label = (block instanceof FootprintBlock ? "nouveau" : "ancien") + " " + orientation.getSerializedName() + (aboard ? " à bord" : " au sol");
		if (!aboard) {
			helper.setBlock(front.relative(back, 2), ModBlocks.BATTERY);
			helper.getBlockEntity(front.relative(back, 2), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
			if (block instanceof FootprintBlock) {
				Footprints.place(helper, block, front, orientation);
			} else {
				helper.setBlock(front.relative(back), ModBlocks.LIGHT_ARMOR_BLOCK);
				helper.setBlock(front, state(block, orientation));
			}
			JointBaseBlockEntity base = helper.getBlockEntity(front, JointBaseBlockEntity.class);
			base.setAutoHead(false);
			return new Lane(label, base, null, helper.absolutePos(front), orientation);
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO.relative(back, 2), ModBlocks.BATTERY.defaultBlockState());
		if (block instanceof FootprintBlock) {
			Footprints.put(storage, block, BlockPos.ZERO, orientation);
		} else {
			storage.setBlockState(BlockPos.ZERO.relative(back), TopologyTests.armor());
			storage.setBlockState(BlockPos.ZERO, state(block, orientation));
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, front);
		TopologyTests.hosted(helper, ship, BlockPos.ZERO.relative(back, 2), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		JointBaseBlockEntity base = TopologyTests.hosted(helper, ship, BlockPos.ZERO, JointBaseBlockEntity.class);
		base.setAutoHead(false);
		return new Lane(label, base, ship, BlockPos.ZERO, orientation);
	}

	/** Têtes et vaisseaux retirés à la fin, réussi ou non. */
	private static void cleanup(GameTestHelper helper, List<Lane> lanes) {
		TestCleanups.always(helper, () -> {
			for (Lane lane : lanes) {
				JointTests.discardHead(helper, lane.base());
				if (lane.ship() != null) {
					lane.ship().discard();
				}
			}
		});
	}

	/** Têtes offertes, complètes, à l'orientation de leur base. */
	private static void heads(GameTestHelper helper, List<Lane> lanes) {
		for (Lane lane : lanes) {
			helper.assertTrue(lane.base().gridContext() != null && lane.base().isFunctional() && lane.base().isPowered(), lane.label() + " : base prête");
		}
		for (Lane lane : lanes) {
			helper.assertValueEqual(JointHeads.spawnFree(lane.base(), lane.base().gridContext()), JointHeads.Result.SPAWNED, lane.label() + " : tête");
			BlockState head = JointTests.requireHead(helper, lane.base()).getBlockState(BlockPos.ZERO);
			helper.assertValueEqual(FacingRollBlock.orientation(head), lane.orientation(), lane.label() + " : orientation de la tête");
		}
	}

	private static void linked(GameTestHelper helper, List<Lane> lanes) {
		for (Lane lane : lanes) {
			helper.assertTrue(JointTests.clusterJoint(JointTests.requireHead(helper, lane.base())) != null, lane.label() + " : groupe formé");
		}
	}

	/** Même valeur et même état pour tous ; chaque tête exactement sur son axe, à {@code 1 + valeur} blocs de la case avant. */
	private static void assertSame(GameTestHelper helper, List<Lane> lanes, String when) {
		JointBaseBlockEntity first = lanes.getFirst().base();
		for (Lane lane : lanes) {
			String what = lane.label() + ", " + when;
			JointBaseBlockEntity base = lane.base();
			helper.assertTrue(Math.abs(base.value() - first.value()) < SAME && base.status() == first.status(), what + " : " + base.value() + " (" + base.status()
				+ "), l'ancien au sol " + first.value() + " (" + first.status() + ")");
			ShipEntity head = JointTests.requireHead(helper, base);
			LocalTransform toGrid = lane.ship() == null ? JointTests.worldOf(head) : JointTests.worldOf(lane.ship()).inverse().compose(JointTests.worldOf(head));
			Vector3d center = toGrid.apply(0.5, 0.5, 0.5, new Vector3d());
			Direction front = lane.orientation().north();
			double reach = 1.0 + base.value();
			Vector3d expected = new Vector3d(lane.front().getX() + 0.5 + front.getStepX() * reach, lane.front().getY() + 0.5 + front.getStepY() * reach,
				lane.front().getZ() + 0.5 + front.getStepZ() * reach);
			helper.assertTrue(center.distance(expected) < 1.0e-6, what + " : tête en " + center + ", attendue en " + expected);
			double deviation = lane.ship() == null ? JointTests.worldHeadDeviation(head, base) : JointTests.shipHeadDeviation(head, lane.ship(), base);
			helper.assertTrue(deviation < 1.0e-6, what + " : tête hors de son articulation, écart " + deviation);
		}
	}

	// --- Course ---------------------------------------------------------------------------------------------------

	/**
	 * Quatre roulis d'une même face, ancien et nouveau, au sol et à bord : seize pistons sortis de {@value #REACH} blocs à pleine vitesse puis
	 * rentrés. À chaque tick, même valeur, même état, et chaque tête à sa place devant la case avant.
	 */
	private static void strokes(GameTestHelper helper, Direction face) {
		List<Lane> lanes = new ArrayList<>();
		cleanup(helper, lanes);
		int index = 0;
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			if (orientation.north() != face) {
				continue;
			}
			for (boolean aboard : new boolean[] {false, true}) {
				for (Block block : List.of(ModBlocks.PISTON, ModBlocks.PISTON_1X1X2)) {
					lanes.add(lane(helper, block, front(face, index++), orientation, aboard));
				}
			}
		}
		helper.assertValueEqual(lanes.size(), 16, "pistons de l'essai");
		double[] seen = {0.0};
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> heads(helper, lanes))
			.thenWaitUntil(() -> linked(helper, lanes))
			.thenExecute(() -> {
				assertSame(helper, lanes, "rentré");
				for (Lane lane : lanes) {
					lane.base().setLimits(0.0, REACH);
					lane.base().setVelocity(BlockDefinitions.PISTON.maxRate());
				}
			})
			.thenExecuteFor(6, () -> {
				assertSame(helper, lanes, "en sortie");
				seen[0] = lanes.getFirst().base().value();
			})
			.thenExecute(() -> helper.assertTrue(seen[0] > 0.5 && seen[0] < REACH, "vu en mouvement : " + seen[0]))
			.thenWaitUntil(() -> helper.assertValueEqual(lanes.getFirst().base().status(), Status.AT_LIMIT, "sorti"))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(lanes.getFirst().base().value() - REACH) < SAME, "sorti de " + lanes.getFirst().base().value());
				assertSame(helper, lanes, "sorti");
				lanes.forEach(lane -> lane.base().setVelocity(-BlockDefinitions.PISTON.maxRate()));
			})
			.thenExecuteFor(6, () -> assertSame(helper, lanes, "en rentrée"))
			.thenWaitUntil(() -> helper.assertTrue(lanes.getFirst().base().value() == 0.0, "rentré : " + lanes.getFirst().base().value()))
			.thenExecute(() -> assertSame(helper, lanes, "rentré de nouveau"))
			.thenSucceed();
	}

	/** Case avant du piston numéro {@code index} (0 à 15), chacun sur son axe, à trois blocs des autres. */
	private static BlockPos front(Direction face, int index) {
		return switch (face) {
			case UP -> new BlockPos(1 + 3 * index, 4, 3);
			case DOWN -> new BlockPos(1 + 3 * index, 12, 3);
			case SOUTH -> new BlockPos(1 + 3 * index, 4, 2);
			case NORTH -> new BlockPos(1 + 3 * index, 4, 5);
			case EAST -> new BlockPos(10, 1 + 3 * (index % 7), 1 + 3 * (index / 7));
			case WEST -> new BlockPos(30, 1 + 3 * (index % 7), 1 + 3 * (index / 7));
		};
	}

	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void sizedPistonMovesLikeTheOldOneUpwards(GameTestHelper helper) {
		strokes(helper, Direction.UP);
	}

	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void sizedPistonMovesLikeTheOldOneDownwards(GameTestHelper helper) {
		strokes(helper, Direction.DOWN);
	}

	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void sizedPistonMovesLikeTheOldOneToTheNorth(GameTestHelper helper) {
		strokes(helper, Direction.NORTH);
	}

	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void sizedPistonMovesLikeTheOldOneToTheSouth(GameTestHelper helper) {
		strokes(helper, Direction.SOUTH);
	}

	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void sizedPistonMovesLikeTheOldOneToTheEast(GameTestHelper helper) {
		strokes(helper, Direction.EAST);
	}

	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void sizedPistonMovesLikeTheOldOneToTheWest(GameTestHelper helper) {
		strokes(helper, Direction.WEST);
	}

	// --- Force ----------------------------------------------------------------------------------------------------

	/**
	 * Même charge de 5 armures lourdes, gravité active : à 1 % de l'effort, ni l'ancien ni le nouveau ne la lève (« surchargée ») ; à plein
	 * effort, les deux montent du même pas, puis s'arrêtent à la même hauteur contre le même plafond (« bloquée »).
	 */
	@GameTest(structure = TALL, maxTicks = 200)
	public void sizedPistonLiftsTheSameLoad(GameTestHelper helper) {
		List<Lane> lanes = new ArrayList<>();
		cleanup(helper, lanes);
		for (Block block : List.of(ModBlocks.PISTON, ModBlocks.PISTON_1X1X2)) {
			BlockPos front = new BlockPos(5 + 8 * lanes.size(), 3, 3);
			lanes.add(lane(helper, block, front, JointTests.orientation(Direction.UP), false));
			helper.setBlock(front.above(5), Blocks.STONE);
		}
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> heads(helper, lanes))
			.thenWaitUntil(() -> linked(helper, lanes))
			.thenExecute(() -> {
				for (Lane lane : lanes) {
					ShipEntity head = JointTests.requireHead(helper, lane.base());
					for (BlockPos offset : List.of(BlockPos.ZERO.above(), BlockPos.ZERO.above().north(), BlockPos.ZERO.above().south(), BlockPos.ZERO.above().east(),
						BlockPos.ZERO.above().west())) {
						head.setBlockState(offset, ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
					}
					lane.base().setEffort(0.01);
					lane.base().setVelocity(1.0);
				}
			})
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(lanes.getFirst().base().status(), Status.OVERLOADED, "charge trop lourde à 1 % de l'effort");
				assertSame(helper, lanes, "surchargé");
				lanes.forEach(lane -> lane.base().setEffort(1.0));
			})
			.thenExecuteFor(8, () -> assertSame(helper, lanes, "en charge"))
			.thenWaitUntil(() -> helper.assertValueEqual(lanes.getFirst().base().status(), Status.BLOCKED, "contre le plafond"))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(lanes.getFirst().base().value() - 2.0) < 0.1, "arrêté au contact : " + lanes.getFirst().base().value());
				assertSame(helper, lanes, "bloqué");
			})
			.thenSucceed();
	}

	// --- Convoyeurs et casse ----------------------------------------------------------------------------------------

	/**
	 * Cargo au dos, un autre contre le flanc de chaque case, un dernier sur la tête : le réseau du piston réunit celui du dos et celui de la
	 * tête, dont les plaques reviennent au premier ; les flancs n'ont pas de port.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void sizedPistonCarriesItemsFromItsBackToItsHead(GameTestHelper helper) {
		BlockPos front = new BlockPos(5, 5, 3);
		JointBaseBlockEntity base = JointTests.worldBase(helper, front, ModBlocks.PISTON_1X1X2, Direction.UP, 0);
		base.setAutoHead(false);
		TestCleanups.always(helper, () -> JointTests.discardHead(helper, base));
		CargoContainerBlockEntity rear = helper.getBlockEntity(front.below(2), CargoContainerBlockEntity.class);
		List<CargoContainerBlockEntity> sides = new ArrayList<>();
		for (BlockPos side : List.of(front.west(), front.below().south())) {
			helper.setBlock(side, ModBlocks.SMALL_CARGO_CONTAINER);
			sides.add(helper.getBlockEntity(side, CargoContainerBlockEntity.class));
		}
		CargoContainerBlockEntity[] onHead = new CargoContainerBlockEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(base.gridContext() != null && base.isFunctional(), "base prête"))
			.thenExecute(() -> {
				helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SPAWNED, "tête");
				JointTests.requireHead(helper, base).setBlockState(BlockPos.ZERO.east(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
			})
			.thenExecuteAfter(2, () -> {
				onHead[0] = TopologyTests.hosted(helper, JointTests.requireHead(helper, base), BlockPos.ZERO.east(), CargoContainerBlockEntity.class);
				onHead[0].setItem(0, new ItemStack(ModItems.STEEL_PLATE, 5));
			})
			.thenWaitUntil(() -> {
				ConveyorNetwork network = base.gridContext().grid().conveyorNetwork(base.gridPos());
				helper.assertTrue(network != null && network.endpoints().contains(onHead[0]), "cargo de la tête dans le réseau du piston");
			})
			.thenExecute(() -> {
				ConveyorNetwork network = base.gridContext().grid().conveyorNetwork(base.gridPos());
				helper.assertTrue(network.endpoints().contains(rear), "cargo du dos dans le réseau");
				helper.assertTrue(sides.stream().noneMatch(network.endpoints()::contains), "pas de port sur les flancs");
				helper.assertValueEqual(network.pull(stack -> stack.is(ModItems.STEEL_PLATE), 64, rear, rear, 0, rear.getContainerSize()), 5, "plaques tirées de la tête");
				helper.assertValueEqual(TopologyTests.count(rear, ModItems.STEEL_PLATE), 5, "plaques au cargo du dos");
				helper.assertValueEqual(TopologyTests.count(onHead[0], ModItems.STEEL_PLATE), 0, "cargo de la tête vidé");
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau scindé, le piston sorti : le morceau détaché emporte les deux cases du piston, sa course et sa tête, qui ne bouge pas ; le
	 * piston rentre ensuite comme avant. L'autre morceau n'a plus de lien.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void splitTakesTheExtendedPistonAndItsHeadAway(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		// Plus gros que le piston et sa batterie : ce sont eux qui se détachent.
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 2, 2), TopologyTests.armor());
		BlockPos cut = new BlockPos(3, 0, 1);
		BlockPos front = new BlockPos(4, 2, 1);
		storage.setBlockState(cut, TopologyTests.armor());
		storage.setBlockState(front.below(2), ModBlocks.BATTERY.defaultBlockState());
		Footprints.put(storage, ModBlocks.PISTON_1X1X2, front, JointTests.orientation(Direction.UP));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(10, 4, 2));
		TopologyTests.hosted(helper, ship, front.below(2), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		JointBaseBlockEntity base = TopologyTests.hosted(helper, ship, front, JointBaseBlockEntity.class);
		base.setAutoHead(false);
		ShipEntity[] pieces = new ShipEntity[2];
		JointBaseBlockEntity[] moved = new JointBaseBlockEntity[1];
		TestCleanups.always(helper, () -> {
			ship.discard();
			for (ShipEntity piece : pieces) {
				if (piece != null) {
					piece.discard();
				}
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(base.gridContext() != null && base.isFunctional() && base.isPowered(), "base prête"))
			.thenExecute(() -> {
				helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SPAWNED, "tête");
				pieces[0] = JointTests.requireHead(helper, base);
			})
			.thenWaitUntil(() -> helper.assertTrue(JointTests.clusterJoint(pieces[0]) != null, "groupe formé"))
			.thenExecute(() -> {
				base.setLimits(0.0, REACH);
				base.setVelocity(BlockDefinitions.PISTON.maxRate());
			})
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), Status.AT_LIMIT, "sorti"))
			.thenExecute(() -> {
				Vector3d before = JointTests.worldOf(pieces[0]).apply(0.5, 0.5, 0.5, new Vector3d());
				TopologyTests.removeAndSplit(ship, cut);
				pieces[1] = TopologyTests.onlyChild(helper, ship);
				helper.assertValueEqual(pieces[1].getStorage().blockCount(), 3, "batterie et deux cases du piston");
				var box = pieces[1].getStorage().bounds();
				for (BlockPos pos : BlockPos.betweenClosed(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
					if (pieces[1].blockEntityHost().get(pos) instanceof JointBaseBlockEntity found) {
						helper.assertTrue(moved[0] == null, "piston en double");
						moved[0] = found;
					}
				}
				helper.assertTrue(moved[0] != null && Math.abs(moved[0].value() - REACH) < SAME, "course gardée : " + (moved[0] == null ? "sans piston" : moved[0].value()));
				Vector3d after = JointTests.worldOf(pieces[0]).apply(0.5, 0.5, 0.5, new Vector3d());
				helper.assertTrue(before.distance(after) < 1.0e-6, "tête déplacée par la scission : " + before + " → " + after);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(JointTests.requireHead(helper, moved[0]) == pieces[0] && !pieces[0].isRemoved(), "même tête");
				helper.assertTrue(JointTests.clusterJoint(pieces[0]) != null, "groupe reformé avec le morceau");
				helper.assertTrue(!ship.dock().hasLinks(), "l'autre morceau n'a plus de lien : " + ship.dock().links());
				double deviation = JointTests.shipHeadDeviation(pieces[0], pieces[1], moved[0]);
				helper.assertTrue(deviation < 1.0e-6, "tête hors de son articulation, écart " + deviation);
				TopologyTests.hosted(helper, pieces[1], moved[0].gridPos().below(2), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
				moved[0].setVelocity(-BlockDefinitions.PISTON.maxRate());
			})
			.thenWaitUntil(() -> helper.assertTrue(moved[0].value() == 0.0, "rentré : " + moved[0].value() + ", " + moved[0].status()))
			.thenExecute(() -> {
				double deviation = JointTests.shipHeadDeviation(pieces[0], pieces[1], moved[0]);
				helper.assertTrue(deviation < 1.0e-6, "tête rentrée hors de son articulation, écart " + deviation);
			})
			.thenSucceed();
	}

	/** Case arrière cassée, au sol puis à bord : le piston disparaît en entier et sa tête sortie, toujours là, est libre. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void breakingTheRearCellFreesTheHead(GameTestHelper helper) {
		List<Lane> lanes = new ArrayList<>();
		ShapeOrientation up = JointTests.orientation(Direction.UP);
		lanes.add(lane(helper, ModBlocks.PISTON_1X1X2, new BlockPos(5, 4, 3), up, false));
		lanes.add(lane(helper, ModBlocks.PISTON_1X1X2, new BlockPos(12, 4, 3), up, true));
		cleanup(helper, lanes);
		List<ShipEntity> heads = new ArrayList<>();
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		TestCleanups.always(helper, () -> {
			heads.forEach(ShipEntity::discard);
			ConstructionTests.remove(helper, player);
		});
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> heads(helper, lanes))
			.thenWaitUntil(() -> linked(helper, lanes))
			.thenExecute(() -> {
				for (Lane lane : lanes) {
					heads.add(JointTests.requireHead(helper, lane.base()));
					lane.base().setVelocity(2.0);
				}
			})
			.thenExecuteAfter(10, () -> {
				for (Lane lane : lanes) {
					helper.assertTrue(lane.base().value() > 0.5, lane.label() + " : sorti");
					BlockPos rear = lane.front().below();
					if (lane.ship() == null) {
						helper.getLevel().destroyBlock(rear, false);
						helper.assertTrue(helper.getLevel().getBlockState(lane.front()).isAir(), "case avant retirée");
					} else {
						ConstructionTests.grind(lane.ship().gridContext(), rear, new PlayerComponentSource(player), player, 5_000);
						helper.assertTrue(lane.ship().getBlockState(lane.front()).isAir(), "case avant retirée à bord");
					}
				}
			})
			.thenExecuteAfter(3, () -> {
				for (ShipEntity head : heads) {
					helper.assertTrue(!head.isRemoved() && head.dock().links().isEmpty() && head.dock().cluster() == null, "tête libre : " + head.dock().links());
				}
			})
			.thenSucceed();
	}
}
