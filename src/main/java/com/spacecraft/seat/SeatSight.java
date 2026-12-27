package com.spacecraft.seat;

import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.math.ShipTransform;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jspecify.annotations.Nullable;

/**
 * Vue d'un siège, d'un poste ou d'une cabine par un joueur qui veut s'y asseoir de l'extérieur (serveur ; audit de la 0.3.0, fiche 11) :
 * s'asseoir le place à l'intérieur, la portée seule laisserait entrer à travers un mur. Rien ne doit se trouver entre son œil et le point
 * cliqué : ni bloc du monde, ni vaisseau. Mêmes formes que la visée du client (contour), et seulement les blocs qui ont une collision : un
 * siège vu par une porte ouverte, de biais ou au-dessus d'une dalle se clique, un siège derrière une paroi ou une vitre non.
 */
public final class SeatSight {
	/** Écart (blocs) au point cliqué à partir duquel ce qui est touché avant lui le cache. */
	private static final double TOLERANCE = 1.0e-3;
	/** Vitesse maximale d'un vaisseau (blocs/tick) : où chercher ceux que le client voyait encore ailleurs. */
	private static final double MAX_SHIP_SPEED = 5.0;
	/** Blocs qui cachent un siège : ceux qui ont une collision, et les sièges eux-mêmes. */
	public static final Predicate<BlockState> HIDES = block -> block.getBlock() instanceof ControlSeat
		|| !block.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();

	private SeatSight() {
	}

	/**
	 * Point cliqué ramené dans la case {@code cell} : vanilla admet qu'il en sorte d'un demi-bloc, de l'autre côté d'une paroi mince posée
	 * contre elle.
	 */
	public static Vec3 inside(Vec3 hit, BlockPos cell) {
		return new Vec3(Mth.clamp(hit.x, cell.getX(), cell.getX() + 1.0), Mth.clamp(hit.y, cell.getY(), cell.getY() + 1.0),
			Mth.clamp(hit.z, cell.getZ(), cell.getZ() + 1.0));
	}

	/**
	 * Le joueur voit-il le siège du monde de case principale {@code seat}, cliqué en {@code hit} dans sa case {@code clicked} ? L'œil du
	 * serveur est celui du dernier paquet, la visée du client date d'une image entre les deux derniers : l'un des deux suffit, avec les
	 * vaisseaux tels que le client les voyait ou tels qu'ils sont.
	 */
	public static boolean ofWorldSeat(ServerPlayer player, BlockPos seat, BlockPos clicked, Vec3 hit) {
		Vec3 aim = inside(hit, clicked);
		Vec3 eye = player.getEyePosition();
		Vec3 before = eye.subtract(player.getKnownMovement());
		long now = player.level().getGameTime();
		double seen = now - ServerShipAttachments.maxPoseLag(player);
		return clear(player, eye, aim, now, null, seat) || clear(player, before, aim, now, null, seat) || clear(player, eye, aim, seen, null, seat)
			|| clear(player, before, aim, seen, null, seat);
	}

	/**
	 * Rien entre les points {@code from} et {@code to} du monde : ni bloc (sauf ceux du siège du monde {@code seat}), ni vaisseau à sa pose
	 * du tick {@code tick} (sauf {@code except}, celui du siège, que l'appelant regarde dans son propre repère) ?
	 */
	public static boolean clear(ServerPlayer player, Vec3 from, Vec3 to, double tick, @Nullable ShipEntity except, @Nullable BlockPos seat) {
		ServerLevel level = player.level();
		return worldClear(level, player, from, to, seat) && shipsClear(level, from, to, tick, except);
	}

	private static boolean worldClear(ServerLevel level, ServerPlayer player, Vec3 from, Vec3 to, @Nullable BlockPos seat) {
		CollisionContext context = CollisionContext.of(player);
		return BlockGetter.traverseBlocks(from, to, level, (blocks, pos) -> {
			if (!blocks.isLoaded(pos)) {
				return null;
			}
			BlockState state = blocks.getBlockState(pos);
			if (state.isAir() || !(state.getBlock() instanceof ControlSeat) && state.getCollisionShape(blocks, pos, context).isEmpty()
				|| seat != null && MultiCellBlock.owner(pos, state, blocks::getBlockState).equals(seat)) {
				return null;
			}
			BlockHitResult hit = blocks.clipWithInteractionOverride(from, to, pos, state.getShape(blocks, pos, context), state);
			return hit == null || reached(hit.getLocation(), to) ? null : Boolean.FALSE;
		}, blocks -> Boolean.TRUE);
	}

	private static boolean shipsClear(ServerLevel level, Vec3 from, Vec3 to, double tick, @Nullable ShipEntity except) {
		ShipManager ships = ShipManager.get(level);
		if (ships.size() == 0) {
			return true;
		}
		double ago = Math.max(0.0, level.getGameTime() - tick);
		for (ShipEntity ship : ships.intersecting(new AABB(from, to).inflate(1.0 + MAX_SHIP_SPEED * ago))) {
			if (ship == except || ship.isRemoved() || ship.isUnreadable()) {
				continue;
			}
			ShipTransform pose = ago == 0.0 || ship.teleportedSince(tick) ? null : ship.poseHistory().at(tick);
			if (pose == null) {
				pose = ship.getTransform();
			}
			Vec3 aim = pose.toLocal(to);
			ShipRaycast.LocalHit hit = ShipRaycast.clipLocal(ship.getStorage(), pose.toLocal(from), aim, HIDES);
			if (hit != null && !reached(hit.location(), aim)) {
				return false;
			}
		}
		return true;
	}

	/** Le point touché {@code hit} est-il le point visé {@code aim} ? */
	public static boolean reached(Vec3 hit, Vec3 aim) {
		return hit.distanceToSqr(aim) <= TOLERANCE * TOLERANCE;
	}
}
