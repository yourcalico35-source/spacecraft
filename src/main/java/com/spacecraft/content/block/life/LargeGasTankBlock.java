package com.spacecraft.content.block.life;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.grid.gas.GasType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Réservoir de gaz à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN) : bloc à empreinte, relié aux convoyeurs par ses seuls ports. Même
 * block entity et même clic que {@link GasTankBlock}, l'ancien réservoir d'une case.
 */
public class LargeGasTankBlock extends FootprintEntityBlock implements ConveyorConnectable, GasTank {
	private final GasType gas;
	private final BlockDefinitions.GasTankDefinition definition;
	private final MapCodec<LargeGasTankBlock> codec;

	public LargeGasTankBlock(Properties properties, GasType gas, BlockDefinitions.GasTankDefinition definition, MultiCellSpec spec) {
		super(properties, spec);
		this.gas = gas;
		this.definition = definition;
		this.codec = simpleCodec(props -> new LargeGasTankBlock(props, gas, definition, spec));
	}

	@Override
	protected MapCodec<LargeGasTankBlock> codec() {
		return codec;
	}

	@Override
	public GasType gas() {
		return gas;
	}

	@Override
	public BlockDefinitions.GasTankDefinition definition() {
		return definition;
	}

	/** Stock passif, puisé et rempli par le réseau. */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new GasTankBlockEntity(pos, state);
	}

	@Override
	protected InteractionResult useMain(GridContext context, BlockState mainState, BlockPos mainPos, BlockPos clickedPos, Player player,
		BlockHitResult hitResult) {
		return GasTankBlock.useTank(context, mainState, mainPos, player);
	}
}
