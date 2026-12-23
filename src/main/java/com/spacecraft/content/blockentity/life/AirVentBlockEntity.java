package com.spacecraft.content.blockentity.life;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.life.AirVentBlock;
import com.spacecraft.content.block.life.VentStatus;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.pressure.Airtightness;
import com.spacecraft.pressure.LeakReason;
import com.spacecraft.pressure.PressureHooks;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomManager;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModBlockEntities;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Bouche d'aération (P7_DESIGN §8.2). Chaque tick, sa sortie entretient la graine de la pièce
 * ({@code RoomManager#requestVent}) ; si la pièce est étanche, elle y pompe l'O2 de la réserve du réseau de convoyeurs
 * ({@link PressureHooks#oxygenSupply}, le {@code GasPool} de P5) ou l'y renvoie, au plus
 * {@link PressureSettings#ventFlowLitresPerTick} par tick, multiplié par la satisfaction électrique. En dépressurisation à
 * l'air libre respirable, elle aspire l'O2 de l'atmosphère (comme dans SE). Aucun stockage d'O2 dans la bouche.
 *
 * <p>Conservation : on extrait d'abord de la réserve, puis on ajoute à la pièce ce qu'elle accepte, et le reste retourne à la
 * réserve. Énergie : priorité {@link PowerPriority#LIFE_SUPPORT}, {@link PressureSettings#ventPowerMW} seulement pendant le
 * pompage (servie au tick suivant, comme toute demande). Rien n'est sauvegardé : le mode est dans l'état de bloc.
 */
public class AirVentBlockEntity extends SEBlockEntity implements PowerConsumer {
	private static final double EPSILON = 1.0E-6;

	private final SuppliedPower power = new SuppliedPower();
	private double demand;
	private VentStatus status = VentStatus.PENDING;

	public AirVentBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.AIR_VENT, pos, state);
	}

	public VentStatus status() {
		return status;
	}

	@Override
	public void serverTick(GridContext context) {
		if (!isFunctional()) {
			status = VentStatus.NOT_FUNCTIONAL;
			demand = 0.0;
			return;
		}
		if (!isEnabled()) {
			status = VentStatus.OFF;
			demand = 0.0;
			return;
		}
		BlockState state = getBlockState();
		Direction facing = SEBlock.facing(state);
		boolean depressurize = state.hasProperty(AirVentBlock.DEPRESSURIZE) && state.getValue(AirVentBlock.DEPRESSURIZE);
		long now = context.level().getGameTime();
		RoomManager rooms = context.rooms();
		Room room = rooms.requestVent(gridPos(), facing, now);
		PressureHooks.OxygenSupply supply = PressureHooks.oxygenSupply(context, gridPos());
		// La résolution du réseau a servi la demande du tick précédent : sans demande, rien n'a été accordé (le réseau
		// renvoie 1 pour une demande nulle, ce qui ferait pomper un tick gratuitement).
		double satisfaction = demand > EPSILON ? power.get(now) : 0.0;
		double want = 0.0;
		if (room == null) {
			status = outletBlocked(context, facing) ? VentStatus.BLOCKED : VentStatus.PENDING;
		} else if (room.status() == RoomStatus.PENDING) {
			status = VentStatus.PENDING;
		} else if (room.status() == RoomStatus.LEAKING) {
			double density = depressurize && supply != null ? breathableDensity(context, facing) : 0.0;
			if (density > 0.0) {
				want = PressureSettings.atmosphereIntakeLitresPerTick * density;
				supply.insert(want * satisfaction);
				status = VentStatus.INTAKE;
			} else {
				status = room.reason() == LeakReason.TOO_LARGE ? VentStatus.TOO_LARGE : VentStatus.NOT_AIRTIGHT;
			}
		} else if (!depressurize) {
			want = Math.min(PressureSettings.ventFlowLitresPerTick, Math.max(0.0, room.capacity() - room.oxygen()));
			double got = supply == null || want <= EPSILON ? 0.0 : supply.extract(want * satisfaction);
			double accepted = rooms.addOxygen(room, got);
			if (got > accepted) {
				supply.insert(got - accepted);
			}
			status = want <= EPSILON ? VentStatus.FULL : got > 0.0 ? VentStatus.PRESSURIZING : supply == null ? VentStatus.NO_NETWORK
				: supply.available() <= EPSILON ? VentStatus.NO_OXYGEN : VentStatus.UNPOWERED;
		} else {
			want = Math.min(PressureSettings.ventFlowLitresPerTick, Math.min(room.oxygen(), supply == null ? 0.0 : supply.free()));
			double inserted = supply == null || want <= EPSILON ? 0.0 : supply.insert(want * satisfaction);
			rooms.removeOxygen(room, inserted);
			status = room.oxygen() <= EPSILON ? VentStatus.EMPTY : inserted > 0.0 ? VentStatus.DEPRESSURIZING : supply == null ? VentStatus.NO_NETWORK
				: supply.free() <= EPSILON ? VentStatus.TANKS_FULL : VentStatus.UNPOWERED;
		}
		demand = want > EPSILON ? PressureSettings.ventPowerMW : 0.0;
	}

	/** La case de sortie est une paroi : aucune pièce possible devant la bouche. */
	private boolean outletBlocked(GridContext context, Direction facing) {
		return Airtightness.profile(context.getBlockState(gridPos().relative(facing))).wall();
	}

	/** Densité de l'atmosphère à la sortie si elle est respirable (admission en dépressurisation), sinon 0. */
	private double breathableDensity(GridContext context, Direction facing) {
		if (!(context.level() instanceof ServerLevel level)) {
			return 0.0;
		}
		Vec3 outlet = context.toWorld(Vec3.atCenterOf(gridPos().relative(facing)));
		PressureHooks.EnvironmentAir air = PressureHooks.environment();
		return air.breathable(level, outlet.x, outlet.y, outlet.z) ? Math.max(0.0, air.density(level, outlet.x, outlet.y, outlet.z)) : 0.0;
	}

	/** Message d'état (barre d'action) : mode, état, et la pièce devant la bouche. */
	public Component describe(GridContext context) {
		BlockState state = getBlockState();
		Component mode = AirVentBlock.modeName(state);
		Component statusText = Component.translatable(status.translationKey());
		Room room = context.rooms().roomAt(gridPos().relative(SEBlock.facing(state)));
		if (room == null || room.status() != RoomStatus.SEALED) {
			return Component.translatable("message.spacecraft.vent.info_short", mode, statusText);
		}
		return Component.translatable("message.spacecraft.vent.info", mode, statusText, PowerFormat.percent(room.level()), room.volume(),
			litres(room.oxygen()), litres(room.capacity()));
	}

	private static String litres(double value) {
		return String.format(Locale.ROOT, "%,.0f", value).replace(',', ' ');
	}

	@Override
	public PowerPriority priority() {
		return PowerPriority.LIFE_SUPPORT;
	}

	/** Puissance de pompage, nulle sous le seuil critique ou à l'arrêt. */
	@Override
	public double demand() {
		return isWorking() ? demand : 0.0;
	}

	@Override
	public double maxDemand() {
		return PressureSettings.ventPowerMW;
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			power.set(satisfaction, level.getGameTime());
		}
	}

	/** Demande en cours (MW), pour les tests et l'affichage. */
	public double currentDemand() {
		return demand();
	}
}
