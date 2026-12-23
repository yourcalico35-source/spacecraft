package com.spacecraft.ship.attach;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.world.phys.Vec3;

/**
 * Ancre persistante d'une entité embarquée (P8, lot D ; donnée attachée {@code spacecraft:ship_carried}, sauvegardée
 * avec l'entité) : vaisseau (UUID), pieds et lacet locaux. Au chargement, l'entité attend son vaisseau pour y être
 * rattachée aux mêmes pieds ({@link CarriedEntities}).
 */
public record CarriedAnchor(UUID ship, Vec3 feet, float yaw) {
	public static final Codec<CarriedAnchor> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		UUIDUtil.CODEC.fieldOf("ship").forGetter(CarriedAnchor::ship),
		Vec3.CODEC.fieldOf("feet").forGetter(CarriedAnchor::feet),
		Codec.FLOAT.fieldOf("yaw").forGetter(CarriedAnchor::yaw)
	).apply(instance, CarriedAnchor::new));
}
