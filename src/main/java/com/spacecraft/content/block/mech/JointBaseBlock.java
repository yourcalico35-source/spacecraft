package com.spacecraft.content.block.mech;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.ship.joint.JointKind;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/**
 * Base d'une articulation (P9_DESIGN §5.3) : rotor, charnière ou piston. Sa face avant ({@link #FACING}) porte la tête,
 * créée (payée) dans la case voisine ; la tête est un autre vaisseau, membre du même groupe rigide P8, relié par un lien
 * {@code JOINT} dont la valeur θ (angle ou extension) est dans la block entity ({@link JointBaseBlockEntity}).
 *
 * <p>Posée, sa face avant regarde à l'opposé de la face sur laquelle on la colle (la tête pousse vers l'extérieur).
 * Nœud du réseau de convoyeurs de sa grille par toutes ses faces sauf l'avant : la première unité de la tête est prélevée
 * sur ce réseau. Clic : écran de configuration (vitesse, cible, limites, verrou, tête).
 */
public class JointBaseBlock extends SEEntityBlock implements ConveyorConnectable, FacingRollBlock {
	private final JointKind kind;
	private final MapCodec<JointBaseBlock> codec;

	public JointBaseBlock(Properties properties, JointKind kind) {
		super(properties);
		this.kind = kind;
		this.codec = simpleCodec(props -> new JointBaseBlock(props, kind));
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.UP));
	}

	public JointKind kind() {
		return kind;
	}

	public BlockDefinitions.JointDefinition definition() {
		return BlockDefinitions.joint(kind);
	}

	@Override
	protected MapCodec<? extends JointBaseBlock> codec() {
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

	@Override
	public boolean connectsConveyor(BlockState state, Direction side) {
		return side != facing(state);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new JointBaseBlockEntity(pos, state);
	}
}
