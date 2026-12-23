package com.spacecraft.content.block.logic;

import com.mojang.serialization.MapCodec;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;

/**
 * Bloc programmable (P9_DESIGN §10, lot 6) : clic, l'éditeur de programme (réservé à qui peut configurer le bloc) ;
 * accroupi à main vide, l'écran générique. {@link #RUNNING} allume l'écran de la face avant quand le programme est prêt.
 */
public class ProgrammableBlock extends LogicBlock {
	public static final MapCodec<ProgrammableBlock> CODEC = simpleCodec(ProgrammableBlock::new);
	public static final BooleanProperty RUNNING = BooleanProperty.create("running");

	public ProgrammableBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected BooleanProperty indicator() {
		return RUNNING;
	}

	@Override
	protected MapCodec<ProgrammableBlock> codec() {
		return CODEC;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new ProgrammableBlockEntity(pos, state);
	}
}
