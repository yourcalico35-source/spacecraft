package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.ClusterJoint;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.WorldJointLink;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/** Aides communes des GameTests d'articulations (P9, lot 1). */
final class JointTests {
	private JointTests() {
	}

	/** État de la base (case principale d'une base à sa vraie taille : la même orientation que celle d'une case, roulis nul). */
	static BlockState base(Block block, Direction facing) {
		return block instanceof FootprintBlock ? Footprints.mainState(block, orientation(facing), BuildStage.COMPLETE)
			: block.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	/** Orientation d'un ancien piston tourné vers {@code facing}, roulis nul. */
	static ShapeOrientation orientation(Direction facing) {
		return FacingRollBlock.orientation(ModBlocks.PISTON.defaultBlockState().setValue(SEBlock.FACING, facing));
	}

	/** Pose la base dans le monde, son avant en {@code pos} ; les autres cases d'une base à sa vraie taille remplacent ce qui s'y trouve. */
	static void placeBase(GameTestHelper helper, BlockPos pos, Block block, Direction facing) {
		if (block instanceof FootprintBlock) {
			for (BlockPos cell : Footprints.cells(block, pos, orientation(facing))) {
				helper.setBlock(cell, Blocks.AIR);
			}
			Footprints.place(helper, block, pos, orientation(facing));
		} else {
			helper.setBlock(pos, base(block, facing));
		}
	}

	/** Comme {@link #placeBase}, dans un stockage de vaisseau. */
	static void putBase(ShipBlockStorage storage, BlockPos pos, Block block, Direction facing) {
		if (block instanceof FootprintBlock) {
			Footprints.put(storage, block, pos, orientation(facing));
		} else {
			storage.setBlockState(pos, base(block, facing));
		}
	}

	/** Case du cargo de la base : {@code beside} contre une base d'une case ; derrière une base à sa vraie taille, dont le dos seul a un port. */
	private static BlockPos cargoOf(Block block, BlockPos pos, Direction facing, BlockPos beside) {
		return block instanceof FootprintBlock ? pos.relative(facing, -Footprints.footprint(block).parts()) : beside;
	}

	/**
	 * Base posée dans le monde en {@code pos} (relatif), batterie chargée à l'est, petit cargo à l'ouest portant
	 * {@code plates} plaques d'acier (réseau de convoyeurs de la base) ; base à sa vraie taille : cargo à son dos.
	 */
	static JointBaseBlockEntity worldBase(GameTestHelper helper, BlockPos pos, Block block, Direction facing, int plates) {
		placeBase(helper, pos, block, facing);
		BlockPos battery = sideAway(pos, facing, Direction.EAST);
		BlockPos cargo = cargoOf(block, pos, facing, sideAway(pos, facing, Direction.WEST));
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.getBlockEntity(battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(cargo, ModBlocks.SMALL_CARGO_CONTAINER);
		if (plates > 0) {
			helper.getBlockEntity(cargo, CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.STEEL_PLATE, plates));
		}
		return helper.getBlockEntity(pos, JointBaseBlockEntity.class);
	}

	/** Voisin latéral de la base (pas devant ni derrière elle) : {@code preferred}, ou sa rotation d'un quart de tour (axe Y). */
	private static BlockPos sideAway(BlockPos pos, Direction facing, Direction preferred) {
		Direction side = preferred.getAxis() == facing.getAxis() ? preferred.getClockWise() : preferred;
		return pos.relative(side);
	}

	/**
	 * Vaisseau : pont d'armure 3 × 1 × 3 (y = 0), base en (1, 1, 1), batterie chargée en (0, 1, 1), petit cargo en (2, 1, 1)
	 * avec {@code plates} plaques (réseau de convoyeurs de la base). La tête apparaît au premier tick de la base. Base à sa vraie
	 * taille (verticale seulement) : ses autres cases traversent le pont, le cargo est à son dos.
	 */
	static ShipEntity shipWithBase(GameTestHelper helper, BlockPos origin, Block block, Direction facing, int plates) {
		return shipWithBase(helper, origin, block, facing, plates, storage -> {
		});
	}

	/** Comme {@link #shipWithBase(GameTestHelper, BlockPos, Block, Direction, int)}, avec des blocs en plus posés par {@code extra}. */
	static ShipEntity shipWithBase(GameTestHelper helper, BlockPos origin, Block block, Direction facing, int plates,
			Consumer<ShipBlockStorage> extra) {
		return shipWithBase(helper, origin, block, facing, plates, extra, null);
	}

	/** Comme ci-dessus, avec l'identifiant {@code uuid} donné au vaisseau avant son ajout au niveau (null : tiré au hasard). */
	static ShipEntity shipWithBase(GameTestHelper helper, BlockPos origin, Block block, Direction facing, int plates,
			Consumer<ShipBlockStorage> extra, java.util.@Nullable UUID uuid) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		if (facing == Direction.DOWN) {
			// Tête sous la base : trou dans le pont à sa place.
			storage.setBlockState(new BlockPos(1, 0, 1), Blocks.AIR.defaultBlockState());
		}
		putBase(storage, SHIP_BASE, block, facing);
		BlockPos cargo = cargoOf(block, SHIP_BASE, facing, new BlockPos(2, 1, 1));
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(cargo, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		extra.accept(storage);
		ShipEntity ship;
		if (uuid == null) {
			ship = TopologyTests.spawn(helper, storage, origin);
		} else {
			ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(origin));
			ship.setUUID(uuid);
			helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		}
		TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		if (plates > 0) {
			TopologyTests.hosted(helper, ship, cargo, CargoContainerBlockEntity.class)
				.setItem(0, new ItemStack(ModItems.STEEL_PLATE, plates));
		}
		return ship;
	}

	/** Position locale de la base des vaisseaux de {@link #shipWithBase}. */
	static final BlockPos SHIP_BASE = new BlockPos(1, 1, 1);

	static JointBaseBlockEntity shipBase(GameTestHelper helper, ShipEntity ship) {
		return TopologyTests.hosted(helper, ship, SHIP_BASE, JointBaseBlockEntity.class);
	}

	/** Vaisseau de la tête liée à la base, ou null. */
	static @Nullable ShipEntity head(GameTestHelper helper, JointBaseBlockEntity base) {
		var uuid = JointHeads.headShip(base);
		Entity entity = uuid == null ? null : helper.getLevel().getEntity(uuid);
		return entity instanceof ShipEntity ship && !ship.isRemoved() ? ship : null;
	}

	/** Vaisseau de la tête (échec du test, et non exception, s'il n'y en a pas). */
	static ShipEntity requireHead(GameTestHelper helper, JointBaseBlockEntity base) {
		ShipEntity head = head(helper, base);
		helper.assertTrue(head != null, "tête liée à la base " + base.gridPos().toShortString());
		return head;
	}

	/**
	 * Tête soudée d'un coup (elle apparaît en squelette, payée) : palier complet, état de construction effacé. Sans cela, elle
	 * ne fait passer ni objets ni gaz.
	 */
	static void weldHead(ShipEntity head) {
		head.setBlockState(BlockPos.ZERO, head.getBlockState(BlockPos.ZERO).setValue(BuildStage.PROPERTY, BuildStage.COMPLETE));
		head.setConstructionState(BlockPos.ZERO, null);
	}

	/**
	 * Retire la tête liée s'il y en a une (fin de test), après avoir coupé la tête automatique : une base du monde reste en place
	 * après son test, alimentée, et en referait une avec les plaques de son cargo, que plus personne ne retirerait (vaisseau
	 * laissé dans le niveau, compté par les lots suivants : {@code projectiles_no_ships}).
	 */
	static void discardHead(GameTestHelper helper, JointBaseBlockEntity base) {
		base.setAutoHead(false);
		ShipEntity head = head(helper, base);
		if (head != null) {
			head.discard();
		}
	}

	/** Articulation du groupe de la tête (null si le groupe n'est pas formé). */
	static @Nullable ClusterJoint clusterJoint(ShipEntity head) {
		ShipCluster cluster = head.dock().cluster();
		if (cluster == null) {
			return null;
		}
		for (ClusterJoint joint : cluster.joints()) {
			if (joint.head() == head) {
				return joint;
			}
		}
		return null;
	}

	/** Repère local de blocs d'un vaisseau → monde, d'après sa pose. */
	static LocalTransform worldOf(ShipEntity ship) {
		ShipTransform pose = ship.getTransform();
		Vector3d translation = pose.rotation().transform(new Vector3d(pose.centerOfMass())).negate().add(pose.position());
		return new LocalTransform(pose.rotation(), translation);
	}

	/** Écart (blocs) entre la pose de la tête et celle que donne l'articulation (base du monde) à sa valeur courante. */
	static double worldHeadDeviation(ShipEntity head, JointBaseBlockEntity base) {
		WorldJointLink link = base.worldLink();
		LocalTransform expected = com.spacecraft.ship.joint.JointKinematics.headToBase(link.axis(), link.zero(), base.value());
		return expected.maxDeviation(worldOf(head), new Vector3d(-2.0), new Vector3d(3.0));
	}

	/** Écart (blocs) entre la transformation réelle tête → base (à bord) et celle de l'articulation à sa valeur courante. */
	static double shipHeadDeviation(ShipEntity head, ShipEntity baseShip, JointBaseBlockEntity base) {
		DockLink link = baseShip.dock().linkAt(DockLink.Kind.JOINT, base.gridPos());
		LocalTransform expected = link.liveTransform(base.value()).inverse();
		LocalTransform actual = worldOf(baseShip).inverse().compose(worldOf(head));
		return expected.maxDeviation(actual, new Vector3d(-2.0), new Vector3d(3.0));
	}

	/** Tolérance « 1e-9 » à la précision des coordonnées monde des GameTests (voir {@code DockingTests#precision}). */
	static double precision(ShipEntity ship) {
		return DockingTests.precision(ship);
	}
}
