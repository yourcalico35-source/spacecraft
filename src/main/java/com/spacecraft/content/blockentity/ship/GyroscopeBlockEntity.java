package com.spacecraft.content.blockentity.ship;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Gyroscope : consommateur du réseau électrique (priorité {@link PowerPriority#THRUSTERS}) dont la demande suit la
 * sollicitation (couple demandé / couple maximal) fixée par le contrôleur du vaisseau. Rien n'est sauvegardé.
 */
public class GyroscopeBlockEntity extends SEBlockEntity implements PowerConsumer {
	private double usage;
	private long usageTick = Long.MIN_VALUE;
	/** Satisfaction reçue de la dernière résolution du réseau, horodatée : 0 si plus aucun réseau ne la résout. */
	private final SuppliedPower satisfaction = new SuppliedPower();

	public GyroscopeBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.GYROSCOPE, pos, state);
	}

	/** Sollicitation en vigueur, dans [0, 1] : valable le tick où elle a été fixée et le suivant. */
	public double usage() {
		return level != null && usageTick != Long.MIN_VALUE && level.getGameTime() - usageTick <= 1 ? usage : 0.0;
	}

	public void setUsage(double usage, long gameTime) {
		this.usage = Mth.clamp(usage, 0.0, 1.0);
		this.usageTick = gameTime;
	}

	/** Satisfaction reçue à la dernière résolution du réseau (valable ce tick et le suivant, sinon 0). */
	public double satisfaction() {
		return level != null ? satisfaction.get(level.getGameTime()) : 0.0;
	}

	@Override
	public PowerPriority priority() {
		return PowerPriority.THRUSTERS;
	}

	/** Nulle sous le seuil critique (P4) : le contrôleur ne compte pas ce gyroscope. */
	@Override
	public double demand() {
		return isWorking() ? BlockDefinitions.GYROSCOPE.maxPowerMW() * usage() : 0.0;
	}

	@Override
	public double maxDemand() {
		return BlockDefinitions.GYROSCOPE.maxPowerMW();
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			this.satisfaction.set(satisfaction, level.getGameTime());
		}
	}
}
