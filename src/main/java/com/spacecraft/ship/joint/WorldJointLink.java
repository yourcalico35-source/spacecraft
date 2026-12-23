package com.spacecraft.ship.joint;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.LocalTransform;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;

/**
 * Lien d'une base d'articulation posée dans le monde (P9_DESIGN §5.3, §5.6), porté par sa block entity (clé NBT
 * {@code joint.link}) : vaisseau de la tête, bloc de tête (repère local de la tête), géométrie (coordonnées monde : une base
 * du monde ne bouge jamais) et transformation zéro tête → monde. Le lien réciproque est le {@code DockLink} {@code JOINT}
 * de la tête vers un {@code WorldEndpoint}.
 */
public record WorldJointLink(UUID ship, BlockPos head, JointAxis axis, LocalTransform zero) {
	public static final Codec<WorldJointLink> CODEC = RecordCodecBuilder.<WorldJointLink>create(instance -> instance.group(
		UUIDUtil.CODEC.fieldOf("ship").forGetter(WorldJointLink::ship),
		BlockPos.CODEC.fieldOf("head").forGetter(WorldJointLink::head),
		JointAxis.CODEC.fieldOf("axis").forGetter(WorldJointLink::axis),
		DockLink.QUATERNION_CODEC.fieldOf("zero_rotation").forGetter(link -> link.zero().rotation()),
		DockLink.VECTOR_CODEC.fieldOf("zero_translation").forGetter(link -> link.zero().translation())
	).apply(instance, (ship, head, axis, rotation, translation) -> new WorldJointLink(ship, head, axis, new LocalTransform(rotation, translation))))
		.validate(link -> link.axis().isValid() ? DataResult.success(link) : DataResult.error(() -> "lien d'articulation du monde invalide"));

	public WorldJointLink {
		head = head.immutable();
	}

	/** Le vaisseau de la tête a changé d'identité et son repère local passe par {@code mapping} (scission, fusion). */
	public WorldJointLink rekeyed(UUID to, BlockPos newHead, LocalTransform mapping) {
		return new WorldJointLink(to, newHead, axis, zero.compose(mapping.inverse()));
	}
}
