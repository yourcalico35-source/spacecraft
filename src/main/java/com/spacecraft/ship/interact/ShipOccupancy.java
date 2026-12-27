package com.spacecraft.ship.interact;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Occupation du repère local d'un vaisseau par les joueurs (serveur et client, mêmes boîtes) : un bloc posé, ou une porte qui se
 * referme, ne doit enfermer personne. Pendant à bord de {@code isUnobstructed} vanilla : joueurs attachés à ce vaisseau (pieds
 * locaux) et joueurs proches qui ne le sont pas (debout dans le monde, sur un autre vaisseau, assis : leur boîte monde ramenée au
 * repère local du vaisseau) ; les spectateurs ne gênent pas.
 */
public final class ShipOccupancy {
	private ShipOccupancy() {
	}

	/** Le bloc {@code state} posé en {@code local} chevaucherait-il un joueur (attaché à ce vaisseau ou proche) ? */
	public static boolean blocksPlayer(ShipEntity ship, BlockPos local, BlockState state) {
		return blocksPlayer(ship, local, state.getCollisionShape(EmptyBlockGetter.INSTANCE, local, CollisionContext.empty()));
	}

	/** La forme (relative au bloc local {@code local}) chevauche-t-elle un joueur du niveau du vaisseau ? */
	public static boolean blocksPlayer(ShipEntity ship, BlockPos local, VoxelShape shape) {
		return blocksPlayer(ship, local, shape, ship.level().players());
	}

	/** La forme (relative au bloc local {@code local}) chevauche-t-elle l'un des joueurs {@code players} (niveau client ou serveur) ? */
	public static boolean blocksPlayer(ShipEntity ship, BlockPos local, VoxelShape shape, Iterable<? extends Player> players) {
		if (shape.isEmpty()) {
			return false;
		}
		VoxelShape placed = shape.move(local);
		AABB bounds = placed.bounds();
		for (Player player : players) {
			if (player.isSpectator() || player.isRemoved()) {
				continue;
			}
			AABB box = localBox(ship, player).deflate(1.0E-7);
			if (!bounds.intersects(box)) {
				continue;
			}
			for (AABB part : placed.toAabbs()) {
				if (part.intersects(box)) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Boîte du joueur dans le repère local du vaisseau : attaché à ce vaisseau, autour de ses pieds locaux (exacte) ; sinon sa boîte
	 * monde ramenée au repère local (boîte englobante de ses huit coins : prudente sur un vaisseau tourné).
	 */
	public static AABB localBox(ShipEntity ship, Player player) {
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment != null && attachment.shipId == ship.getId()) {
			return AttachFrames.localBox(player, attachment.actualFeet());
		}
		AABB world = player.getBoundingBox();
		double minX = Double.POSITIVE_INFINITY;
		double minY = Double.POSITIVE_INFINITY;
		double minZ = Double.POSITIVE_INFINITY;
		double maxX = Double.NEGATIVE_INFINITY;
		double maxY = Double.NEGATIVE_INFINITY;
		double maxZ = Double.NEGATIVE_INFINITY;
		for (int corner = 0; corner < 8; corner++) {
			Vec3 local = ship.getTransform().toLocal(new Vec3((corner & 1) == 0 ? world.minX : world.maxX, (corner & 2) == 0 ? world.minY : world.maxY,
				(corner & 4) == 0 ? world.minZ : world.maxZ));
			minX = Math.min(minX, local.x);
			minY = Math.min(minY, local.y);
			minZ = Math.min(minZ, local.z);
			maxX = Math.max(maxX, local.x);
			maxY = Math.max(maxY, local.y);
			maxZ = Math.max(maxZ, local.z);
		}
		return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
	}
}
