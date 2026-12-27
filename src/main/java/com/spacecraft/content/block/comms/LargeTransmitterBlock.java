package com.spacecraft.content.block.comms;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.gps.TransmitterKind;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Émetteur GPS (balise ou antenne) à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN) : bloc à empreinte, mêmes portées et même block
 * entity que {@link TransmitterBlock}. Son point GPS est sa case principale, en bas.
 */
public class LargeTransmitterBlock extends FootprintEntityBlock implements Transmitter {
	private final TransmitterKind kind;
	private final MapCodec<LargeTransmitterBlock> codec;

	public LargeTransmitterBlock(Properties properties, TransmitterKind kind, MultiCellSpec spec) {
		super(properties, spec);
		this.kind = kind;
		this.codec = simpleCodec(props -> new LargeTransmitterBlock(props, kind, spec));
	}

	@Override
	protected MapCodec<LargeTransmitterBlock> codec() {
		return codec;
	}

	@Override
	public TransmitterKind kind() {
		return kind;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new TransmitterBlockEntity(pos, state);
	}
}
