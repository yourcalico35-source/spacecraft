package com.spacecraft.grid.construction;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * Avancement d'un bloc incomplet ou endommagé (P4_DESIGN §2.2) : nombre d'unités montées (payées) et intégrité. Un bloc
 * complet et intact n'a pas d'entrée (stockage creux). Invariant tenu par {@link ConstructionRules} :
 * {@code 1 ≤ mounted ≤ N} et {@code c[mounted − 1] ≤ integrity ≤ c[mounted]}.
 */
public record ConstructionState(int mounted, float integrity) {
	/** NBT : {@code {m, i}}. */
	public static final Codec<ConstructionState> CODEC = RecordCodecBuilder.create(i -> i.group(
		Codec.INT.fieldOf("m").forGetter(ConstructionState::mounted),
		Codec.FLOAT.fieldOf("i").forGetter(ConstructionState::integrity)
	).apply(i, ConstructionState::new));

	public static final StreamCodec<ByteBuf, ConstructionState> STREAM_CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, ConstructionState::mounted,
		ByteBufCodecs.FLOAT, ConstructionState::integrity,
		ConstructionState::new);
}
