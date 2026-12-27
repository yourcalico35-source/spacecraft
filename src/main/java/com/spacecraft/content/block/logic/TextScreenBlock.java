package com.spacecraft.content.block.logic;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.logic.screen.ScreenSize;
import com.spacecraft.logic.screen.TextScreenBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;

/**
 * Écran qui montre la page d'un bloc programmable (SCREENS_DESIGN) : panneau de 4 px contre la face visée, 24 orientations, donc au
 * mur, au sol, au plafond ou debout. {@link #LIT} : la dalle est allumée sur toutes ses cases, et le client y dessine la page. Le bloc
 * n'éclaire pas autour de lui. Clic à main vide : écran générique de configuration.
 */
public class TextScreenBlock extends FootprintEntityBlock {
	public static final BooleanProperty LIT = BooleanProperty.create("lit");

	private final ScreenSize size;
	private final MapCodec<TextScreenBlock> codec;

	public TextScreenBlock(Properties properties, ScreenSize size) {
		super(properties, size.spec());
		this.size = size;
		this.codec = simpleCodec(props -> new TextScreenBlock(props, size));
		registerDefaultState(defaultBlockState().setValue(LIT, false));
	}

	public ScreenSize size() {
		return size;
	}

	/** La dalle de cet état est-elle allumée ? */
	public static boolean isLit(BlockState state) {
		return state.hasProperty(LIT) && state.getValue(LIT);
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(LIT);
	}

	@Override
	protected MapCodec<TextScreenBlock> codec() {
		return codec;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new TextScreenBlockEntity(pos, state);
	}
}
