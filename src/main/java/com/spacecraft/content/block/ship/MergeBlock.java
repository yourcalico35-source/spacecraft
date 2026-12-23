package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.ship.MergeBlockEntity;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.EnumProperty;

/**
 * Bloc de fusion (P8_DESIGN §6.5, §12) : deux blocs de fusion de vaisseaux différents, face avant contre face avant,
 * alignés et quasi immobiles pendant quelques ticks, fusionnent définitivement les deux vaisseaux (lot C). Ce bloc (lot B1)
 * porte l'orientation et l'état visible {@link #MERGE} : {@code idle}, ou {@code aligning} pendant le décompte (face avant
 * allumée). La détection et la transaction de fusion appartiennent au lot C ({@code MergeService}).
 *
 * <p>Posé, sa face avant regarde à l'opposé de la face sur laquelle on le colle. Sans interaction au clic.
 */
public class MergeBlock extends SEEntityBlock implements FacingRollBlock {
	public static final MapCodec<MergeBlock> CODEC = simpleCodec(MergeBlock::new);
	public static final EnumProperty<MergeState> MERGE = EnumProperty.create("merge", MergeState.class);

	/** État visible de la face avant. */
	public enum MergeState implements StringRepresentable {
		IDLE, ALIGNING;

		@Override
		public String getSerializedName() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	public MergeBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH).setValue(MERGE, MergeState.IDLE));
	}

	@Override
	protected MapCodec<? extends MergeBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL, MERGE);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return FacingRollBlock.placed(defaultBlockState(), context.getClickedFace(), context);
	}

	/** Bloc passif : la détection des alignements est menée en fin de tick du niveau (lot C). */
	@Override
	protected boolean ticks() {
		return false;
	}

	/** Rien à utiliser : un clic droit avec un bloc en main pose ce bloc contre lui (à bord comme dans le monde). */
	@Override
	public boolean isInteractive(BlockState state) {
		return false;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new MergeBlockEntity(pos, state);
	}
}
