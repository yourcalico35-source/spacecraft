package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/** Aides communes des GameTests d'amarrage (P8, lot B). */
final class DockingTests {
	/** Connecteur de A (local) : A = armure (0,0,0) + connecteur face à l'est (1,0,0). */
	static final BlockPos CONNECTOR_A = new BlockPos(1, 0, 0);
	/** Connecteur de B (local) : B = connecteur face à l'ouest (0,0,0) + armure (1,0,0). */
	static final BlockPos CONNECTOR_B = new BlockPos(0, 0, 0);

	private DockingTests() {
	}

	static ShipEntity spawn(GameTestHelper helper, ShipBlockStorage storage, BlockPos relativeOrigin) {
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(relativeOrigin));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	/** Stockage d'après des paires (position locale, état). */
	static ShipBlockStorage blocks(Object... entries) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int i = 0; i < entries.length; i += 2) {
			storage.setBlockState((BlockPos) entries[i], (BlockState) entries[i + 1]);
		}
		return storage;
	}

	static BlockState connector(Direction facing) {
		return ModBlocks.CONNECTOR.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	static BlockState armor() {
		return ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
	}

	/** Paire face à face : A en {@code origin}, B juste en face (faces confondues), puis B décalé et tourné. */
	record Pair(ShipEntity a, ShipEntity b) {
	}

	static Pair facingPair(GameTestHelper helper, BlockPos origin, ShipBlockStorage storageA, ShipBlockStorage storageB, Vector3d offset,
			double yawDegrees) {
		ShipEntity a = spawn(helper, storageA, origin);
		ShipEntity b = spawn(helper, storageB, origin.offset(2, 0, 0));
		Vector3d position = new Vector3d(b.getTransform().position()).add(offset);
		b.setPose(position, new Quaterniond(b.getTransform().rotation()).rotateY(Math.toRadians(yawDegrees)));
		return new Pair(a, b);
	}

	static ShipBlockStorage simpleA() {
		return blocks(BlockPos.ZERO, armor(), CONNECTOR_A, connector(Direction.EAST));
	}

	static ShipBlockStorage simpleB() {
		return blocks(CONNECTOR_B, connector(Direction.WEST), new BlockPos(1, 0, 0), armor());
	}

	static DockingService docking(GameTestHelper helper) {
		return DockingService.get(helper.getLevel());
	}

	static @Nullable ConnectorBlockEntity connectorEntity(ShipEntity ship, BlockPos local) {
		var host = ship.blockEntityHost();
		return host != null && host.get(local) instanceof ConnectorBlockEntity connector ? connector : null;
	}

	/** Centre de la face avant d'un connecteur de vaisseau, repère monde. */
	static Vector3d faceCenter(ShipEntity ship, BlockPos local) {
		Direction facing = SEBlock.facing(ship.getBlockState(local));
		return ship.getTransform().localToWorld(local.getX() + 0.5 + 0.5 * facing.getStepX(), local.getY() + 0.5 + 0.5 * facing.getStepY(),
			local.getZ() + 0.5 + 0.5 * facing.getStepZ(), new Vector3d());
	}

	/** Transformation réelle du repère local de {@code a} vers celui de {@code b}, d'après leurs poses. */
	static LocalTransform relative(ShipEntity a, ShipEntity b) {
		ShipTransform pa = a.getTransform();
		ShipTransform pb = b.getTransform();
		return LocalTransform.between(pa.position(), pa.rotation(), pa.centerOfMass(), pb.position(), pb.rotation(), pb.centerOfMass());
	}

	static boolean linked(ShipEntity ship, BlockPos local, DockLink.Kind kind) {
		return ship.dock().linkAt(kind, local) != null;
	}

	static @Nullable ShipCluster cluster(ShipEntity ship) {
		return ship.dock().cluster();
	}

	/**
	 * Tolérance « 1e-9 » d'un critère de rigidité, portée à la précision des coordonnées monde : les GameTests tournent à
	 * des millions de blocs de l'origine, où l'écart entre deux doubles voisins dépasse déjà 1e-9 (la transformation
	 * relative est tirée de deux poses monde). {@code 1e-9 + 8 ulp(|x|)}.
	 */
	static double precision(ShipEntity ship) {
		Vector3d p = new Vector3d(ship.getTransform().position());
		double magnitude = Math.max(Math.abs(p.x), Math.max(Math.abs(p.y), Math.abs(p.z)));
		return 1.0e-9 + 8.0 * Math.ulp(magnitude);
	}

	/** Écart (blocs) entre deux transformations sur une boîte de ±4 blocs. */
	static double deviation(LocalTransform a, LocalTransform b) {
		return a.maxDeviation(b, new Vector3d(-4.0), new Vector3d(4.0));
	}
}
