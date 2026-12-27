package com.spacecraft.content.blockentity.life;

import com.spacecraft.content.block.life.GasTank;
import com.spacecraft.content.block.life.GasTankBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.gas.GasNode;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Réservoir de gaz : stock (L) sauvegardé dans la block entity, puisé et rempli par la réserve de son réseau de
 * convoyeurs ({@code GasPool}). Le gaz et la capacité viennent du bloc ({@link GasTankBlock}).
 *
 * <p>Sous son seuil critique (P4), il reste un nœud du réseau mais n'échange rien : son stock est gardé (et compté
 * nulle part) jusqu'à ce qu'il soit ressoudé.
 */
public class GasTankBlockEntity extends SEBlockEntity implements GasNode {
	private static final String LITRES_KEY = "litres";

	private double litres;

	public GasTankBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.GAS_TANK, pos, state);
	}

	/** Gaz du réservoir (oxygène si l'état n'est pas un réservoir, par prudence). */
	public GasType gas() {
		return getBlockState().getBlock() instanceof GasTank tank ? tank.gas() : GasType.OXYGEN;
	}

	public double capacity() {
		return getBlockState().getBlock() instanceof GasTank tank ? tank.definition().capacityLitres() : 0.0;
	}

	public double litres() {
		return litres;
	}

	@Override
	public double gasAmount(GasType type) {
		return type == gas() ? litres : 0.0;
	}

	@Override
	public double gasCapacity(GasType type) {
		return type == gas() ? capacity() : 0.0;
	}

	@Override
	public boolean acceptsGas(GasType type) {
		return type == gas() && isWorking();
	}

	@Override
	public boolean providesGas(GasType type) {
		return type == gas() && isWorking();
	}

	@Override
	public void setGasAmount(GasType type, double amount) {
		if (type != gas()) {
			return;
		}
		double clamped = Mth.clamp(amount, 0.0, capacity());
		if (clamped != litres) {
			litres = clamped;
			setChanged();
		}
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		litres = Math.max(0.0, input.getDoubleOr(LITRES_KEY, 0.0));
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putDouble(LITRES_KEY, litres);
	}
}
