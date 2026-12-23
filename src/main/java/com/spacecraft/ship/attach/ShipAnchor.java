package com.spacecraft.ship.attach;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.world.phys.Vec3;

/**
 * Ancre persistante d'un joueur attaché (donnée attachée au joueur, sauvegardée avec lui) : vaisseau (UUID), pieds et
 * regard locaux. À la reconnexion, le joueur est restauré à ce point du vaisseau, où qu'il soit allé entre-temps. Pas
 * de copie à la mort (une réapparition ne ramène pas à bord).
 *
 * <p>{@code waited} : ticks déjà attendus pour cette ancre lors de restaurations interrompues par une déconnexion (audit du
 * 2026-12-05, 1.H2, contre-revue du cinquième passage, M6) ; une reconnexion ne relance pas le délai de la restauration, qui
 * compte depuis la première attente.
 */
public record ShipAnchor(UUID shipUuid, Vec3 feet, float yaw, float pitch, int waited) {
	public static final Codec<ShipAnchor> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		UUIDUtil.CODEC.fieldOf("ship").forGetter(ShipAnchor::shipUuid),
		Vec3.CODEC.fieldOf("feet").forGetter(ShipAnchor::feet),
		Codec.FLOAT.fieldOf("yaw").forGetter(ShipAnchor::yaw),
		Codec.FLOAT.fieldOf("pitch").forGetter(ShipAnchor::pitch),
		Codec.INT.optionalFieldOf("waited", 0).forGetter(ShipAnchor::waited)
	).apply(instance, ShipAnchor::new));

	/** Ancre neuve : aucune attente encore. */
	public ShipAnchor(UUID shipUuid, Vec3 feet, float yaw, float pitch) {
		this(shipUuid, feet, yaw, pitch, 0);
	}

	/** Même ancre, {@code waited} ticks déjà attendus. */
	public ShipAnchor withWaited(int waited) {
		return new ShipAnchor(shipUuid, feet, yaw, pitch, waited);
	}
}
