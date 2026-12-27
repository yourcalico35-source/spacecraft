package com.spacecraft.content.block.logistics;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/** Conteneur cargo orientable, de 3 (petit) ou 6 (grand) rangées de 9 emplacements. */
public class CargoContainerBlock extends SEEntityBlock implements ConveyorConnectable, FacingRollBlock, CargoContainer {
	private final int rows;
	private final MapCodec<CargoContainerBlock> codec;

	public CargoContainerBlock(Properties properties, int rows) {
		super(properties);
		this.rows = rows;
		this.codec = simpleCodec(props -> new CargoContainerBlock(props, rows));
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
	}

	@Override
	public int rows() {
		return rows;
	}

	@Override
	protected MapCodec<CargoContainerBlock> codec() {
		return codec;
	}

	/** Le cargo n'a pas de logique par tick : il est piloté par le réseau de convoyeurs. */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new CargoContainerBlockEntity(pos, state);
	}
}
