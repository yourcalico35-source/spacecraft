package com.spacecraft.content.block.mech;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.ship.joint.JointKind;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/**
 * Tête d'une articulation (P9_DESIGN §5.3) : bloc sans block entity, <b>sans objet</b> et hors palette, créé en squelette par
 * sa base (première unité payée, D6) dans un nouveau vaisseau, puis soudé comme tout bloc ; on construit dessus. Sa face
 * avant ({@link #FACING}, même direction que la base à θ = 0) est celle où l'on construit ; sa face arrière touche la base.
 * Meulée, elle rend ses composants ; le lien se rompt quand elle disparaît.
 */
public class JointHeadBlock extends SEBlock implements ConveyorConnectable, FacingRollBlock {
	private final JointKind kind;
	private final MapCodec<JointHeadBlock> codec;

	public JointHeadBlock(Properties properties, JointKind kind) {
		super(properties);
		this.kind = kind;
		this.codec = simpleCodec(props -> new JointHeadBlock(props, kind));
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.UP));
	}

	public JointKind kind() {
		return kind;
	}

	@Override
	protected MapCodec<? extends JointHeadBlock> codec() {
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

	/**
	 * Nœud de convoyeur de sa grille par toutes ses faces sauf l'arrière (contre la base) : le passage vers le réseau de la base
	 * se fait par le lien d'articulation ({@code JointSettings#shareConveyors}), pas par contact.
	 */
	@Override
	public boolean connectsConveyor(BlockState state, Direction side) {
		return side != facing(state).getOpposite();
	}
}
