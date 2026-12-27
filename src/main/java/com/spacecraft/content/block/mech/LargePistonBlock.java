package com.spacecraft.content.block.mech;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.ship.joint.JointKind;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Piston à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN) : bloc à empreinte, mêmes valeurs et même block entity que
 * {@link JointBaseBlock}. Sa case principale est celle de l'avant : la tige et la tête en sortent, comme de l'ancien.
 */
public class LargePistonBlock extends FootprintEntityBlock implements ConveyorConnectable, JointBase {
	private final MapCodec<LargePistonBlock> codec;

	public LargePistonBlock(Properties properties, MultiCellSpec spec) {
		super(properties, spec);
		this.codec = simpleCodec(props -> new LargePistonBlock(props, spec));
	}

	@Override
	protected MapCodec<LargePistonBlock> codec() {
		return codec;
	}

	@Override
	public JointKind kind() {
		return JointKind.PISTON;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new JointBaseBlockEntity(pos, state);
	}
}
