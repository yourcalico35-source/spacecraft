package com.spacecraft.seat;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.logic.EquipService;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.ship.control.ShipControlState;
import net.fabricmc.fabric.api.entity.FakePlayer;
import com.spacecraft.ship.control.SeatFrame;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Monture invisible d'un siège de commande posé sur une grille du monde (non assemblée) : le joueur assis en est l'unique
 * passager. Le système de passagers vanilla fait le reste : descente par Maj ({@code Player#wantsToStopRiding} ; refusée tant
 * qu'aucune place de sortie n'est libre, {@link SeatExits}), corps assis, position du passager tenue par la monture à chaque tick
 * des deux côtés ({@link #positionRider}), donc sans dérive ni interpolation ; aucun passager aux commandes : les touches de
 * mouvement ne font rien.
 *
 * <p>Posée au bas du bloc du siège, au centre ({@link #seatPos()} = sa case) ; immobile, sans physique ni gravité, jamais
 * sauvegardée ({@link #shouldBeSaved}) : un joueur qui se déconnecte est descendu avant sa sauvegarde, et une monture sans
 * passager se retire au tick suivant. Côté serveur, elle vérifie à chaque tick que son siège est toujours là et fonctionnel
 * ({@link WorldSeats#isSeatValid}) : sinon (siège cassé, meulé, grille assemblée en vaisseau) elle débarque son passager ; et que
 * son passager a toujours le droit d'occuper le poste ({@link SeatRights#dismountStranger}) : sinon il se lève, avec un message.
 *
 * <p>Regard : libre, comme un passager, mais la tête ne tourne pas au-delà de {@value #HEAD_LIMIT}° du cap du siège (comme
 * dans un bateau) et le corps reste dans l'axe du siège ; seulement pour un siège debout (haut du poste en haut), dont le cap est
 * son avant.
 *
 * <p>Gâchette (barre d'outils avec un équipement) : reçue par {@code SeatFirePayload}, tenue tant qu'elle est confirmée depuis
 * moins de {@value ShipControlState#INPUT_TIMEOUT_TICKS} ticks, appliquée aux blocs équipés par
 * {@link EquipService#tickWorldSeat} à chaque tick de la monture.
 */
public class WorldSeatEntity extends Entity {
	/** Rotation maximale de la tête par rapport au cap du siège (degrés), celle du bateau vanilla. */
	public static final float HEAD_LIMIT = 105.0F;

	/** Gâchette de l'occupant (serveur) et tick où elle a été reçue. */
	private boolean fireHeld;
	private long fireTick = Long.MIN_VALUE;

	public WorldSeatEntity(EntityType<? extends WorldSeatEntity> type, Level level) {
		super(type, level);
		noPhysics = true;
		setNoGravity(true);
	}

	/** Case du siège (la monture est posée au bas du bloc, au centre). */
	public BlockPos seatPos() {
		return BlockPos.containing(getX(), getY() + 1.0e-3, getZ());
	}

	/** Place la monture au bas du bloc {@code seat}, au centre. */
	void placeAt(BlockPos seat) {
		setPos(seat.getX() + 0.5, seat.getY(), seat.getZ() + 0.5);
	}

	/** Gâchette de l'occupant reçue au tick {@code gameTime} (serveur). */
	public void setFire(boolean held, long gameTime) {
		fireHeld = held;
		fireTick = gameTime;
	}

	/** Gâchette tenue à ce tick : relâchée si elle n'a pas été confirmée depuis {@link ShipControlState#INPUT_TIMEOUT_TICKS} ticks. */
	public boolean fireHeldAt(long gameTime) {
		return fireHeld && fireTick != Long.MIN_VALUE && gameTime - fireTick <= ShipControlState.INPUT_TIMEOUT_TICKS;
	}

	@Override
	protected void defineSynchedData(SynchedEntityData.Builder builder) {
	}

	@Override
	public void tick() {
		super.tick();
		setDeltaMovement(Vec3.ZERO);
		if (level() instanceof ServerLevel serverLevel) {
			if (getPassengers().isEmpty()) {
				// Passager descendu au tick précédent (sa position de sortie a été calculée avec la monture encore là).
				EquipService.release(this);
				discard();
			} else if (!WorldSeats.isSeatValid(serverLevel, seatPos())) {
				EquipService.release(this);
				ejectPassengers();
			} else if (SeatRights.dismountStranger(this, serverLevel)) {
				// Occupant qui n'a plus le droit d'occuper le poste (équipe quittée, poste d'autrui) : levé, plus aucune gâchette.
				EquipService.release(this);
			} else {
				EquipService.tickWorldSeat(this, serverLevel.getGameTime());
			}
		}
	}

	/** Retirée (passager parti, déchargement, arrêt du serveur) : plus aucune gâchette tenue par ce siège. */
	@Override
	public void onRemoval(RemovalReason reason) {
		super.onRemoval(reason);
		if (!level().isClientSide()) {
			EquipService.release(this);
		}
	}

	/**
	 * Un seul passager, un vrai joueur (jamais le faux joueur d'un bloc automatique), qui a le droit d'occuper le poste côté serveur
	 * ({@link SeatRights#mayOccupyWorld} : poste public, ou de son équipe).
	 */
	@Override
	protected boolean canAddPassenger(Entity passenger) {
		return passenger instanceof Player player && !(passenger instanceof FakePlayer) && getPassengers().isEmpty()
			&& (level().isClientSide() || SeatRights.mayOccupyWorld(player, level(), seatPos()));
	}

	/** Passager descendu : départ du délai de remontée (serveur) ; la monture se retire au tick suivant. */
	@Override
	protected void removePassenger(Entity passenger) {
		super.removePassenger(passenger);
		if (!level().isClientSide()) {
			WorldSeats.noteDismount(passenger);
			// Corps d'un pilote distant descendu de son siège : sa session prend fin (revue du lot 2, I-1).
			RemoteSessions.onDismount(passenger);
		}
	}

	/** Nouveau passager : regard aligné sur le cap du siège (les deux côtés : le client fait foi pour sa rotation). */
	@Override
	protected void addPassenger(Entity passenger) {
		super.addPassenger(passenger);
		Direction heading = heading();
		if (heading != null) {
			float yaw = heading.toYRot();
			passenger.setYRot(yaw);
			passenger.yRotO = yaw;
			passenger.setXRot(0.0F);
			passenger.xRotO = 0.0F;
			passenger.setYHeadRot(yaw);
			if (passenger instanceof LivingEntity living) {
				living.setYBodyRot(yaw);
				living.yBodyRotO = yaw;
			}
		}
	}

	/** Œil du passager à l'œil du siège ({@link SeatFrame#eyeLocal}, coordonnées du monde), corps dans l'axe du siège. */
	@Override
	protected void positionRider(Entity passenger, MoveFunction moveFunction) {
		BlockPos seat = seatPos();
		BlockState state = level().getBlockState(seat);
		if (ControlSeat.of(state) == null) {
			super.positionRider(passenger, moveFunction);
			return;
		}
		Vector3d eye = SeatFrame.eyeLocal(seat, state, new Vector3d());
		moveFunction.accept(passenger, eye.x, eye.y - passenger.getEyeHeight(), eye.z);
		clampRotation(passenger);
	}

	@Override
	public void onPassengerTurned(Entity passenger) {
		clampRotation(passenger);
	}

	/** Corps dans l'axe du siège, tête à au plus {@value #HEAD_LIMIT}° de ce cap (siège debout seulement : {@link #heading}). */
	private void clampRotation(Entity passenger) {
		Direction heading = heading();
		if (heading == null) {
			return;
		}
		float seatYaw = heading.toYRot();
		if (passenger instanceof LivingEntity living) {
			living.setYBodyRot(seatYaw);
		}
		float delta = Mth.wrapDegrees(passenger.getYRot() - seatYaw);
		float clamped = Mth.clamp(delta, -HEAD_LIMIT, HEAD_LIMIT);
		passenger.yRotO += clamped - delta;
		passenger.setYRot(passenger.getYRot() + clamped - delta);
		passenger.setYHeadRot(passenger.getYRot());
	}

	/**
	 * Cap du siège : son avant, s'il est debout (haut du poste en haut, {@link ShapeOrientation#up()}) ; null pour un siège couché
	 * ou si le bloc n'est plus un siège.
	 */
	private @Nullable Direction heading() {
		BlockState state = level().getBlockState(seatPos());
		ControlSeat seat = ControlSeat.of(state);
		if (seat == null) {
			return null;
		}
		ShapeOrientation orientation = seat.seatOrientation(state);
		return orientation.up() == Direction.UP ? orientation.north() : null;
	}

	/**
	 * Place de sortie autour du poste ({@link WorldSeats#dismountLocation}). Aucune : la touche Maj n'arrive pas jusqu'ici, le
	 * joueur reste assis ({@link SeatExits}) ; seule une descente forcée y arrive (siège cassé, grille assemblée, droits perdus),
	 * et garde le repli de vanilla, au-dessus de la monture.
	 */
	@Override
	public Vec3 getDismountLocationForPassenger(LivingEntity passenger) {
		Vec3 exit = WorldSeats.dismountLocation(this, passenger);
		return exit != null ? exit : super.getDismountLocationForPassenger(passenger);
	}

	/** Jamais sauvegardée : un siège du monde n'a de monture que tant qu'un joueur y est assis. */
	@Override
	public boolean shouldBeSaved() {
		return false;
	}

	/** Jamais emportée dans le fichier du joueur (comme un vaisseau) : il est descendu avant sa sauvegarde. */
	@Override
	public boolean hasExactlyOnePlayerPassenger() {
		return false;
	}

	@Override
	public boolean isPickable() {
		return false;
	}

	@Override
	public boolean canUsePortal(boolean ignorePassenger) {
		return false;
	}

	@Override
	public boolean hurtServer(ServerLevel level, DamageSource source, float damage) {
		return false;
	}

	@Override
	protected void readAdditionalSaveData(ValueInput input) {
	}

	@Override
	protected void addAdditionalSaveData(ValueOutput output) {
	}
}
