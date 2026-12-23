package com.spacecraft.projectile;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.world.phys.Vec3;

/**
 * Ancre persistante d'une flèche plantée dans un vaisseau (donnée attachée {@code spacecraft:ship_stuck}, sauvegardée avec
 * l'entité, non synchronisée) : vaisseau (UUID), point local de la flèche, direction locale de son vol et bloc local qui la
 * tient. Le bloc sert à suivre une scission ou une fusion ({@code ShipRegistry#resolve}) et à la relâcher quand il disparaît
 * ({@link StuckProjectiles}).
 */
public record StuckAnchor(UUID ship, Vec3 local, Vec3 localDirection, BlockPos block) {
	public static final Codec<StuckAnchor> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		UUIDUtil.CODEC.fieldOf("ship").forGetter(StuckAnchor::ship),
		Vec3.CODEC.fieldOf("local").forGetter(StuckAnchor::local),
		Vec3.CODEC.fieldOf("direction").forGetter(StuckAnchor::localDirection),
		BlockPos.CODEC.fieldOf("block").forGetter(StuckAnchor::block)
	).apply(instance, StuckAnchor::new));
}
