package com.spacecraft.content.block.power;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.WorldlyContainerHolder;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import org.jspecify.annotations.Nullable;

/**
 * Réacteur à uranium (P6B_DESIGN §5), petit (fiche 06, 2×2×2) ou grand (3×3×3), selon sa
 * {@link BlockDefinitions.ReactorDefinition} et son empreinte {@link MultiCellSpec} ({@code MultiCellSpecs#SMALL_REACTOR},
 * {@code MultiCellSpecs#LARGE_REACTOR}) : bloc à empreinte debout, 24 orientations, block entity {@link ReactorBlockEntity} sur la
 * seule case principale. Source d'énergie à carburant qui brûle des lingots d'uranium, tirés des convoyeurs par ses seuls ports
 * dessinés (deux faces adjacentes du bas, comme dans SE).
 *
 * <p>{@link #ACTIVE} est un <b>état visible</b> (MULTICELL_DESIGN, décision 6) : repos (faux) = cœur éteint, vrai = cœur allumé quand
 * le réacteur est en service et alimenté ({@link ReactorBlockEntity#ready}), recopié sur ses seules cases visuelles
 * ({@code VisualStateSync#writeCells}) ; rendu par le modèle seulement (aucune lumière de bloc).
 *
 * <p>Entonnoirs ({@link WorldlyContainerHolder}) : un entonnoir contre n'importe quelle case remplit le réacteur, comme contre le
 * bloc d'une case d'avant ; la case renvoie l'inventaire de sa case principale ({@link #getContainer}).
 */
public class ReactorBlock extends FootprintEntityBlock implements ConveyorConnectable, FuelReactorBlock, WorldlyContainerHolder {
	public static final BooleanProperty ACTIVE = BooleanProperty.create("active");

	private final BlockDefinitions.ReactorDefinition definition;
	private final MapCodec<ReactorBlock> codec;

	public ReactorBlock(Properties properties, BlockDefinitions.ReactorDefinition definition, MultiCellSpec spec) {
		super(properties, spec);
		this.definition = definition;
		this.codec = simpleCodec(props -> new ReactorBlock(props, definition, spec));
		registerDefaultState(defaultBlockState().setValue(ACTIVE, false));
	}

	/** Sortie maximale et nombre d'emplacements de ce réacteur. */
	@Override
	public BlockDefinitions.ReactorDefinition definition() {
		return definition;
	}

	@Override
	protected MapCodec<ReactorBlock> codec() {
		return codec;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(ACTIVE);
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new ReactorBlockEntity(pos, state);
	}

	/**
	 * Inventaire vu par un entonnoir contre la case {@code pos} : celui de la case principale rattachée (même règle que la
	 * construction, {@link MultiCellBlock#owner}), ou null (case orpheline, case principale dans un chunk non chargé). Le
	 * {@code @Nullable} est admis par l'appelant vanilla ({@code HopperBlockEntity#getBlockContainer} passe alors aux entités).
	 */
	@Override
	public @Nullable WorldlyContainer getContainer(BlockState state, LevelAccessor level, BlockPos pos) {
		if (!level.hasChunkAt(mainCell(state, pos))) {
			return null;
		}
		BlockPos main = MultiCellBlock.owner(pos, state, level::getBlockState);
		return level.getBlockEntity(main) instanceof ReactorBlockEntity reactor ? reactor : null;
	}
}
