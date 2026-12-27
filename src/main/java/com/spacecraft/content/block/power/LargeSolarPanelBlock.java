package com.spacecraft.content.block.power;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.SolarPanelBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Panneau solaire à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN) : bloc à empreinte dont les cellules sont sur la face avant, même
 * puissance, même block entity et même clic que {@link SolarPanelBlock}. La puissance crête est celle du panneau entier : chacune des
 * cases de la face avant en apporte une part égale, selon le soleil qu'elle reçoit.
 */
public class LargeSolarPanelBlock extends FootprintEntityBlock implements SolarPanel {
	private final BlockDefinitions.PowerSourceDefinition definition;
	private final MapCodec<LargeSolarPanelBlock> codec;

	public LargeSolarPanelBlock(Properties properties, BlockDefinitions.PowerSourceDefinition definition, MultiCellSpec spec) {
		super(properties, spec);
		this.definition = definition;
		this.codec = simpleCodec(props -> new LargeSolarPanelBlock(props, definition, spec));
	}

	@Override
	protected MapCodec<LargeSolarPanelBlock> codec() {
		return codec;
	}

	@Override
	public BlockDefinitions.PowerSourceDefinition definition() {
		return definition;
	}

	@Override
	public Direction cellFace(BlockState state) {
		return FootprintBlock.front(state);
	}

	@Override
	public List<BlockPos> cellBlocks(BlockState state, BlockPos pos) {
		return FootprintBlock.faceCells(state, pos, Direction.NORTH);
	}

	/**
	 * Le panneau fait de l'ombre aux panneaux solaires qu'il cache ({@code SolarExposure#occludes}), comme l'ancien : sa dalle couvre toute sa
	 * face avant. Sans cela, sa collision amincie le ferait passer pour du verre. La lumière du ciel suit {@link #getLightDampening} : elle entre
	 * dans ses cases, mais un panneau collé dessous, au sol, reste couvert ({@code SolarExposure#closesFace}).
	 */
	@Override
	protected boolean propagatesSkylightDown(BlockState state) {
		return false;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new SolarPanelBlockEntity(pos, state);
	}

	@Override
	protected InteractionResult useMain(GridContext context, BlockState mainState, BlockPos mainPos, BlockPos clickedPos, Player player,
		BlockHitResult hitResult) {
		return SolarPanelBlock.usePanel(context, mainState, mainPos, player);
	}
}
