package com.spacecraft.content.blockentity.life;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.MedicalRoomMenu;
import com.spacecraft.content.menu.MenuValues;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.survival.SuitStation;
import com.spacecraft.survival.respawn.RespawnPoint;
import com.spacecraft.survival.respawn.RespawnService;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Salle médicale ({@link BlockDefinitions#MEDICAL_ROOM}) : station de soin ({@link SuitStation}) pour les joueurs qui ont
 * son menu ouvert à portée, consommateur prioritaire (survie) pendant un soin, et point de réapparition.
 */
public class MedicalRoomBlockEntity extends SEBlockEntity implements PowerConsumer, MenuProvider, RespawnPoint {
	private final SuitStation station = new SuitStation(BlockDefinitions.MEDICAL_ROOM);
	private final SuppliedPower supplied = new SuppliedPower();

	public MedicalRoomBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.MEDICAL_ROOM, pos, state);
	}

	/** Sous son seuil critique (P4), elle ne soigne ni ne recharge personne (et ne demande rien). */
	@Override
	public void serverTick(GridContext context) {
		if (isWorking()) {
			station.tick(context, this, supplied.get(context.level().getGameTime()));
		}
	}

	public boolean treating() {
		return level != null && station.treating(level.getGameTime());
	}

	// --- Énergie --------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.LIFE_SUPPORT;
	}

	@Override
	public double demand() {
		return level != null && isWorking() ? station.demand(level.getGameTime()) : 0.0;
	}

	@Override
	public double maxDemand() {
		return station.maxDemand();
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
		}
	}

	public double satisfaction() {
		return level != null ? supplied.get(level.getGameTime()) : 0.0;
	}

	// --- Réapparition ---------------------------------------------------------------------------------

	@Override
	public @Nullable BlockPos respawnCell(GridContext context) {
		return SuitStation.arrivalCell(context, gridPos(), getBlockState());
	}

	@Override
	public boolean respawnAvailable(GridContext context) {
		return SuitStation.respawnPowered(context, gridPos());
	}

	@Override
	public float respawnYaw() {
		return SuitStation.facingYaw(getBlockState());
	}

	// --- Menu -----------------------------------------------------------------------------------------

	@Override
	public Component getDisplayName() {
		return Component.translatable(getBlockState().getBlock().getDescriptionId());
	}

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new MedicalRoomMenu(containerId, inventory, new StationData(player), this);
	}

	/** Valeurs du menu, propres au joueur qui l'a ouvert (portée, lien de réapparition), voir {@link MedicalRoomMenu}. */
	private final class StationData implements ContainerData {
		private final Player player;

		StationData(Player player) {
			this.player = player;
		}

		@Override
		public int get(int index) {
			GridContext context = gridContext();
			return switch (index) {
				case MedicalRoomMenu.DATA_SATISFACTION -> (int) Math.round(satisfaction() * 1000.0);
				case MedicalRoomMenu.DATA_FLAGS -> context == null ? 0 : flags(context);
				case MedicalRoomMenu.DATA_GAS -> MenuValues.high(gas(context, GasType.OXYGEN));
				case MedicalRoomMenu.DATA_GAS + 1 -> MenuValues.low(gas(context, GasType.OXYGEN));
				case MedicalRoomMenu.DATA_GAS + 2 -> MenuValues.high(gas(context, GasType.HYDROGEN));
				case MedicalRoomMenu.DATA_GAS + 3 -> MenuValues.low(gas(context, GasType.HYDROGEN));
				default -> 0;
			};
		}

		private int flags(GridContext context) {
			int flags = 0;
			flags |= treating() && SuitStation.inRange(player, context, gridPos()) ? MedicalRoomMenu.FLAG_TREATING : 0;
			flags |= !SuitStation.inRange(player, context, gridPos()) ? MedicalRoomMenu.FLAG_TOO_FAR : 0;
			flags |= player instanceof ServerPlayer serverPlayer && RespawnService.isLinked(serverPlayer, MedicalRoomBlockEntity.this)
				? MedicalRoomMenu.FLAG_LINKED : 0;
			flags |= SuitStation.powered(context, gridPos()) ? MedicalRoomMenu.FLAG_POWERED : 0;
			flags |= respawnCell(context) == null ? MedicalRoomMenu.FLAG_NO_ROOM : 0;
			flags |= isWorking() ? MedicalRoomMenu.FLAG_WORKING : 0;
			return flags;
		}

		private int gas(@Nullable GridContext context, GasType type) {
			ConveyorNetwork network = context != null ? context.grid().conveyorNetwork(gridPos()) : null;
			return network != null ? MenuValues.clamp(network.gasFor(MedicalRoomBlockEntity.this).available(type)) : 0;
		}

		@Override
		public void set(int index, int value) {
		}

		@Override
		public int getCount() {
			return MedicalRoomMenu.DATA_COUNT;
		}
	}
}
