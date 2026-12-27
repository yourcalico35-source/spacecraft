package com.spacecraft.tools;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/**
 * Outil de vaisseau (P9_DESIGN §7, lot 3) : foreuse, soudeuse ou meuleuse. {@link #FACING} est la face de travail (tête de
 * forage, buses, disque) : la sphère de travail est devant elle. Posé, il regarde à l'opposé de la face cliquée, comme le
 * connecteur (on le pose sur l'avant d'une coque, tête vers l'extérieur). Toutes les autres faces sont des accès de
 * convoyeur : il prend ses composants et range son butin dans les cargos de sa grille. Sans menu propre : un clic à main
 * vide ouvre l'écran générique (marche/arrêt, marche continue, état).
 */
public class ShipToolBlock extends SEEntityBlock implements ConveyorConnectable, FacingRollBlock, ShipToolHolder {
	private final ShipToolKind kind;
	private final MapCodec<ShipToolBlock> codec;

	public ShipToolBlock(Properties properties, ShipToolKind kind) {
		super(properties);
		this.kind = kind;
		this.codec = simpleCodec(props -> new ShipToolBlock(props, kind));
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
	}

	@Override
	public ShipToolKind kind() {
		return kind;
	}

	@Override
	protected MapCodec<ShipToolBlock> codec() {
		return codec;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return FacingRollBlock.placed(defaultBlockState(), context.getClickedFace(), context);
	}

	/** La face de travail n'est pas un accès de convoyeur. */
	@Override
	public boolean connectsConveyor(BlockState state, Direction side) {
		return side != facing(state);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new ShipToolBlockEntity(pos, state);
	}
}
