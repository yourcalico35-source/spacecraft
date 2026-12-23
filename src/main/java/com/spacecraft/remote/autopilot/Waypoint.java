package com.spacecraft.remote.autopilot;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.gps.personal.GpsCoordinates;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Point du parcours du pilote automatique (REMOTE_CONTROL_DESIGN, lot 5) : nom (celui du point GPS personnel, vide pour des
 * coordonnées tapées), dimension et position dans cette dimension (y local d'une tranche de l'espace). Sauvegardé dans la commande
 * à distance ({@link AutopilotData}).
 */
public record Waypoint(String name, ResourceKey<Level> dimension, Vec3 position) {
	public static final Codec<Waypoint> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.STRING.optionalFieldOf("name", "").forGetter(Waypoint::name),
		Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(Waypoint::dimension),
		Vec3.CODEC.fieldOf("position").forGetter(Waypoint::position)
	).apply(instance, Waypoint::new));

	public Waypoint {
		name = GpsCoordinates.cleanName(name);
	}
}
