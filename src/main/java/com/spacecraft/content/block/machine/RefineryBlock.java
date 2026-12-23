package com.spacecraft.content.block.machine;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.MachineKind;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;

/**
 * Raffinerie (fiche 02, refonte M7 de REFONTE_BLOCS_PLAN) : machine à empreinte de 2×4×2 ({@link MultiCellMachineBlock}, block entity
 * {@link MachineBlockEntity} sur la seule case principale) à <b>état visible</b> {@link #ACTIVE} (MULTICELL_DESIGN, décision 6) :
 * repos (faux) = bouche froide, bain figé, voyant vert éteint ; vrai = en marche (four en fusion, fentes de lueur du flanc est et voyant
 * vert du pupitre émissifs), seulement pendant le raffinage ({@link MachineBlockEntity#refiningActive}). L'état est recopié sur toutes
 * les cases par {@code VisualStateSync#writeCells}, seulement quand il change ; rendu par le modèle seulement (aucune lumière de bloc).
 */
public class RefineryBlock extends MultiCellMachineBlock {
	public static final BooleanProperty ACTIVE = BooleanProperty.create("active");

	private final MapCodec<RefineryBlock> codec;

	public RefineryBlock(Properties properties, MultiCellSpec spec) {
		super(properties, MachineKind.REFINERY, spec);
		this.codec = simpleCodec(props -> new RefineryBlock(props, spec));
		registerDefaultState(defaultBlockState().setValue(ACTIVE, false));
	}

	@Override
	protected MapCodec<RefineryBlock> codec() {
		return codec;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(ACTIVE);
	}
}
