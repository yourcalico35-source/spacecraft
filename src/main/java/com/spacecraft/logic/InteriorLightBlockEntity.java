package com.spacecraft.logic;

import com.spacecraft.content.block.logic.InteriorLightBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Lampe intérieure (P9_DESIGN §6.6) : cible simple et visible pour la logique. Allumée ({@link InteriorLightBlock#LIT},
 * lumière 15) en marche, fonctionnelle et alimentée (0,5 kW) ; éteinte faute d'énergie ou à l'arrêt. La lumière interne des
 * vaisseaux (P8, F3) la prend en compte par {@code getLightEmission} de son état. Pas de réglage propre : écran générique.
 */
public class InteriorLightBlockEntity extends SEBlockEntity implements PowerConsumer {
	private final SuppliedPower supplied = new SuppliedPower();

	public InteriorLightBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.INTERIOR_LIGHT, pos, state);
	}

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	@Override
	public double demand() {
		return isWorking() ? BlockDefinitions.INTERIOR_LIGHT.powerMW() : 0.0;
	}

	@Override
	public double maxDemand() {
		return BlockDefinitions.INTERIOR_LIGHT.powerMW();
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
		}
	}

	/** Allumée : en marche, fonctionnelle et alimentée au dernier bilan. */
	public boolean lit() {
		return isWorking() && level != null && supplied.get(level.getGameTime()) >= 0.99;
	}

	@Override
	public void serverTick(GridContext context) {
		BlockState state = getBlockState();
		boolean lit = lit();
		if (state.hasProperty(InteriorLightBlock.LIT) && state.getValue(InteriorLightBlock.LIT) != lit) {
			context.setBlockState(gridPos(), state.setValue(InteriorLightBlock.LIT, lit), Block.UPDATE_ALL);
		}
	}
}
