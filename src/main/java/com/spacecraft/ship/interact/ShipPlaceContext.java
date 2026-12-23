package com.spacecraft.ship.interact;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import java.util.Arrays;
import java.util.Comparator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Contexte de pose d'un bloc à bord (sur le modèle de {@code DirectionalPlaceContext}) : position cliquée, face, point
 * d'impact et regard sont dans le repère local du vaisseau ; l'orientation du bloc posé ({@code getNearestLookingDirection},
 * {@code getHorizontalDirection}, {@code getRotation}) est donc relative au vaisseau, quelle que soit sa rotation.
 *
 * <p>Le résultat de lancer transmis au constructeur parent est celui du bloc <em>monde</em> correspondant (sa lecture
 * de bloc par le constructeur porte ainsi sur une zone chargée) ; toutes les méthodes lues par les états de pose sont
 * redéfinies en local (elles retombent sur le parent tant que les champs ne sont pas posés, pendant la construction du
 * parent qui les appelle déjà). Seuls les blocs dont l'état de pose ne lit pas le niveau sont posables à bord
 * ({@link ShipInteractionRules#isPlaceable}).
 */
public final class ShipPlaceContext extends BlockPlaceContext {
	private final ShipEntity ship;
	private final BlockPos clickedLocal;
	private final Direction face;
	private final Vec3 hitLocal;
	private final Vec3 localLook;
	private final boolean replaceClickedLocal;

	public ShipPlaceContext(ShipEntity ship, Player player, InteractionHand hand, ItemStack stack, BlockPos clickedLocal, Direction face, Vec3 hitLocal,
		Vec3 localLook) {
		super(ship.level(), player, hand, stack, worldHit(ship, clickedLocal, face, hitLocal));
		this.ship = ship;
		this.clickedLocal = clickedLocal.immutable();
		this.face = face;
		this.hitLocal = hitLocal;
		this.localLook = localLook.lengthSqr() < 1.0e-12 ? new Vec3(0.0, 0.0, 1.0) : localLook.normalize();
		this.replaceClickedLocal = ship.getBlockState(clickedLocal).canBeReplaced(this);
	}

	/** Vaisseau où le bloc est posé. */
	public ShipEntity ship() {
		return ship;
	}

	/** Blocs du vaisseau en positions locales (états de pose qui lisent leurs voisins : tube convoyeur). */
	public ShipBlockGetter blocks() {
		return new ShipBlockGetter(ship.getStorage());
	}

	private static BlockHitResult worldHit(ShipEntity ship, BlockPos local, Direction face, Vec3 hitLocal) {
		Vec3 world = ship.getTransform().toWorld(hitLocal);
		return new BlockHitResult(world, face, BlockPos.containing(ship.getTransform().toWorld(Vec3.atCenterOf(local))), false);
	}

	/** Position locale où le bloc sera posé : le bloc cliqué s'il est remplaçable, sinon son voisin par la face. */
	@Override
	public BlockPos getClickedPos() {
		if (clickedLocal == null) {
			return super.getClickedPos();
		}
		return replaceClickedLocal ? clickedLocal : clickedLocal.relative(face);
	}

	@Override
	public boolean canPlace() {
		if (ship == null) {
			return super.canPlace();
		}
		return replaceClickedLocal || ship.getBlockState(getClickedPos()).canBeReplaced(this);
	}

	@Override
	public boolean replacingClickedOnBlock() {
		return ship == null ? super.replacingClickedOnBlock() : replaceClickedLocal;
	}

	@Override
	public Direction getClickedFace() {
		return face == null ? super.getClickedFace() : face;
	}

	@Override
	public Vec3 getClickLocation() {
		return hitLocal == null ? super.getClickLocation() : hitLocal;
	}

	@Override
	public boolean isInside() {
		return false;
	}

	@Override
	public Direction getNearestLookingDirection() {
		return localLook == null ? super.getNearestLookingDirection() : orderedByNearest(localLook)[0];
	}

	@Override
	public Direction getNearestLookingVerticalDirection() {
		if (localLook == null) {
			return super.getNearestLookingVerticalDirection();
		}
		return localLook.y > 0.0 ? Direction.UP : Direction.DOWN;
	}

	@Override
	public Direction[] getNearestLookingDirections() {
		if (localLook == null) {
			return super.getNearestLookingDirections();
		}
		Direction[] directions = orderedByNearest(localLook);
		if (replaceClickedLocal) {
			return directions;
		}
		int index = 0;
		while (index < directions.length && directions[index] != face.getOpposite()) {
			index++;
		}
		if (index > 0) {
			System.arraycopy(directions, 0, directions, 1, index);
			directions[0] = face.getOpposite();
		}
		return directions;
	}

	@Override
	public Direction getHorizontalDirection() {
		return localLook == null ? super.getHorizontalDirection() : Direction.fromYRot(getRotation());
	}

	@Override
	public float getRotation() {
		if (localLook == null) {
			return super.getRotation();
		}
		return Mth.wrapDegrees(AttachFrames.yawOf(localLook));
	}

	/** Les six directions de la plus proche à la plus opposée du regard (équivalent de {@code Direction#orderedByNearest}). */
	static Direction[] orderedByNearest(Vec3 look) {
		Direction[] directions = Direction.values().clone();
		Arrays.sort(directions, Comparator.comparingDouble(direction -> -(direction.getStepX() * look.x + direction.getStepY() * look.y
			+ direction.getStepZ() * look.z)));
		return directions;
	}
}
