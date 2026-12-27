package com.spacecraft.combat;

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
 * Arme fixe (P9_DESIGN §8.2, lot 4) : gatling ou lance-missiles. {@link #FACING} est la bouche : l'arme tire droit devant
 * elle. Posée, elle regarde à l'opposé de la face cliquée, comme les outils de vaisseau (on la pose sur l'avant d'une coque,
 * bouche vers l'extérieur). Toutes les autres faces sont des accès de convoyeur : ses munitions viennent des cargos de sa
 * grille. Sans menu propre : un clic à main vide ouvre l'écran générique (marche/arrêt, tir continu, état et munitions).
 */
public class WeaponBlock extends SEEntityBlock implements ConveyorConnectable, FacingRollBlock, WeaponHolder {
	private final WeaponKind kind;
	private final MapCodec<WeaponBlock> codec;

	public WeaponBlock(Properties properties, WeaponKind kind) {
		super(properties);
		this.kind = kind;
		this.codec = simpleCodec(props -> new WeaponBlock(props, kind));
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
	}

	@Override
	public WeaponKind kind() {
		return kind;
	}

	@Override
	protected MapCodec<WeaponBlock> codec() {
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

	/** La bouche n'est pas un accès de convoyeur. */
	@Override
	public boolean connectsConveyor(BlockState state, Direction side) {
		return side != facing(state);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new WeaponBlockEntity(pos, state);
	}
}
