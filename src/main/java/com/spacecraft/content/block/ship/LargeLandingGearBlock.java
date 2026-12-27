package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Train d'atterrissage à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN) : bloc à empreinte sans block entity, comme
 * {@link LandingGearBlock}. Ses patins sont les cases de l'avant.
 */
public class LargeLandingGearBlock extends FootprintEntityBlock implements LandingPad {
	private final MapCodec<LargeLandingGearBlock> codec;

	public LargeLandingGearBlock(Properties properties, MultiCellSpec spec) {
		super(properties, spec);
		this.codec = simpleCodec(props -> new LargeLandingGearBlock(props, spec));
	}

	@Override
	protected MapCodec<LargeLandingGearBlock> codec() {
		return codec;
	}

	/** Les patins sont les cases de la tranche avant (z = 0 du modèle). */
	@Override
	public boolean isPad(BlockState state) {
		return spec().footprint().z(part(state)) == 0;
	}

	@Override
	public boolean isInteractive(BlockState state) {
		return false;
	}

	@Override
	protected boolean hasBlockEntity(BlockState state) {
		return false;
	}

	/** Aucune block entity, sur aucune case : le verrouillage est tenu par le vaisseau. */
	@Override
	protected @Nullable BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return null;
	}
}
