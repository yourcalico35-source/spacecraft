package com.spacecraft.content.item;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import io.netty.buffer.ByteBuf;
import java.util.Optional;
import net.minecraft.core.Direction;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ByIdMap;

/**
 * Sélection d'un outil de construction (composant {@code spacecraft:construction_selection}) : bloc à poser, orientation
 * imposée ({@code empty} : automatique, comme un objet de bloc) et, pour une forme d'armure, orientation imposée parmi les 24
 * (ARMOR_SHAPES_DESIGN §5.5 ; {@code empty} : pose automatique). Chaque outil garde la sienne : plusieurs outils dans la barre
 * rapide font office de favoris. Les anciens objets, sans {@code orientation}, se lisent comme « auto ».
 */
public record ConstructionSelection(Identifier block, Optional<Direction> facing, Optional<ShapeOrientation> orientation) {
	public static final Codec<ConstructionSelection> CODEC = RecordCodecBuilder.create(i -> i.group(
		Identifier.CODEC.fieldOf("block").forGetter(ConstructionSelection::block),
		Direction.CODEC.optionalFieldOf("facing").forGetter(ConstructionSelection::facing),
		ShapeOrientation.CODEC.optionalFieldOf("orientation").forGetter(ConstructionSelection::orientation)
	).apply(i, ConstructionSelection::new));

	/** Orientation par son ordinal ; hors bornes (paquet malformé) : l'identité, sans exception. */
	private static final StreamCodec<ByteBuf, ShapeOrientation> ORIENTATION_STREAM_CODEC = ByteBufCodecs.idMapper(
		ByIdMap.continuous(ShapeOrientation::ordinal, ShapeOrientation.values(), ByIdMap.OutOfBoundsStrategy.ZERO), ShapeOrientation::ordinal);

	public static final StreamCodec<ByteBuf, ConstructionSelection> STREAM_CODEC = StreamCodec.composite(
		Identifier.STREAM_CODEC, ConstructionSelection::block,
		ByteBufCodecs.optional(Direction.STREAM_CODEC), ConstructionSelection::facing,
		ByteBufCodecs.optional(ORIENTATION_STREAM_CODEC), ConstructionSelection::orientation,
		ConstructionSelection::new);

	/** Sélection sans orientation de forme imposée. */
	public ConstructionSelection(Identifier block, Optional<Direction> facing) {
		this(block, facing, Optional.empty());
	}
}
