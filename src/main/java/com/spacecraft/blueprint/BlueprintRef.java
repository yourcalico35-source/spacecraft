package com.spacecraft.blueprint;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * Composant {@code spacecraft:blueprint} d'un objet de plan écrit (P9_DESIGN §9.3) : une <b>référence</b> au plan de la
 * bibliothèque du serveur, son nom et son nombre de blocs (infobulle). Petit : jamais de blocs dans un objet (D12).
 */
public record BlueprintRef(UUID id, String name, int blocks) {
	public static final Codec<BlueprintRef> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		UUIDUtil.CODEC.fieldOf("id").forGetter(BlueprintRef::id),
		Codec.STRING.optionalFieldOf("name", "Plan").forGetter(BlueprintRef::name),
		Codec.INT.optionalFieldOf("blocks", 0).forGetter(BlueprintRef::blocks)
	).apply(instance, BlueprintRef::new));

	public static final StreamCodec<ByteBuf, BlueprintRef> STREAM_CODEC = StreamCodec.composite(
		UUIDUtil.STREAM_CODEC, BlueprintRef::id,
		ByteBufCodecs.stringUtf8(BlueprintData.NAME_MAX * 4), BlueprintRef::name,
		ByteBufCodecs.VAR_INT, BlueprintRef::blocks,
		BlueprintRef::new);

	public BlueprintRef {
		name = BlueprintData.sanitizeName(name);
		blocks = Math.max(0, blocks);
	}

	public static BlueprintRef of(BlueprintInfo info) {
		return new BlueprintRef(info.id(), info.name(), info.blocks());
	}
}
