package com.spacecraft.ship.attach;

import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Ce qui retient un joueur à bord d'un vaisseau (pur, docs/TRAVERSEE_DESIGN.md) : un bloc du vaisseau sous lui, sans bloc du monde entre
 * les deux, ou un intérieur du vaisseau autour de lui. Sans l'un ni l'autre, un joueur qui touche un bloc du monde appartient au monde,
 * même dans la boîte englobante du vaisseau : vue droite et collisions vanilla.
 */
public final class ShipHold {
	private static final Direction[] SIDES = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};

	private ShipHold() {
	}

	/**
	 * Un bloc du vaisseau porte-t-il un joueur de boîte {@code box} et de vitesse {@code velocity} (repère local) : à moins de
	 * {@link AttachSettings#detachSupportDistance} sous lui, plus ce dont il tombe dans le tick ? Un champ de gravité peut l'amener vite.
	 */
	public static boolean holds(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world, AABB box, Vec3 velocity) {
		double reach = AttachSettings.detachSupportDistance + Math.max(0.0, -velocity.y);
		return support(storage, world, box, reach) < reach;
	}

	/**
	 * Espace sous la boîte (repère local) jusqu'au bloc du vaisseau qui la porte, ou {@code max} s'il n'y en a pas à moins de {@code max}
	 * ou si un bloc du monde est plus haut que lui de plus de {@link AttachSettings#supportHidden}.
	 */
	public static double support(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world, AABB box, double max) {
		double support = ShipLocalCollider.supportDistance(storage, box, max);
		if (support >= max || support <= AttachSettings.supportHidden || world == null) {
			return support;
		}
		double ground = -world.around(box, box.expandTowards(0.0, -support, 0.0)).limit(box, Direction.Axis.Y, -support);
		return ground < support - AttachSettings.supportHidden ? max : support;
	}

	/**
	 * Le centre de la boîte est-il dans un intérieur du vaisseau : un bloc du vaisseau au-dessus et sur au moins trois des quatre côtés
	 * (une porte ou une rampe ouverte reste un intérieur), à moins de {@link AttachSettings#interiorReach} blocs ?
	 */
	public static boolean enclosed(ShipBlockStorage storage, AABB bounds, AABB box) {
		Vec3 center = box.getCenter();
		if (!bounds.contains(center) || !blocked(storage, bounds, center, Direction.UP)) {
			return false;
		}
		int walls = 0;
		for (Direction side : SIDES) {
			walls += blocked(storage, bounds, center, side) ? 1 : 0;
		}
		return walls >= 3;
	}

	/** Le vaisseau entoure-t-il {@code center} : un bloc à moins de {@link AttachSettings#interiorReach} dans au moins quatre directions sur six ? */
	public static boolean surrounds(ShipBlockStorage storage, AABB bounds, Vec3 center) {
		int walls = 0;
		for (Direction side : Direction.values()) {
			walls += blocked(storage, bounds, center, side) ? 1 : 0;
		}
		return walls >= 4;
	}

	private static boolean blocked(ShipBlockStorage storage, AABB bounds, Vec3 from, Direction direction) {
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(Mth.floor(from.x), Mth.floor(from.y), Mth.floor(from.z));
		for (int i = 0; i <= AttachSettings.interiorReach; i++) {
			if (pos.getX() < bounds.minX || pos.getX() >= bounds.maxX || pos.getY() < bounds.minY || pos.getY() >= bounds.maxY
				|| pos.getZ() < bounds.minZ || pos.getZ() >= bounds.maxZ) {
				return false;
			}
			BlockState state = storage.getBlockState(pos.getX(), pos.getY(), pos.getZ());
			if (!state.isAir()) {
				VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos);
				// Dans la case de départ (échelle, trappe ouverte, vitre), un bloc n'est un mur que de son côté.
				if (i == 0 ? shape.clip(from, from.relative(direction, 1.0), pos) != null : !shape.isEmpty()) {
					return true;
				}
			}
			pos.move(direction);
		}
		return false;
	}
}
