package com.spacecraft.test.mixin;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur des tests (sans changement de comportement) : état du contrôle des véhicules vanilla, que le tick de la connexion pose
 * (les joueurs fictifs n'en ont pas) ; {@code HullGuardGameTests} envoie ainsi un paquet de véhicule comme un client.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public interface VehicleListenerAccessor {
	@Accessor("lastVehicle")
	void spacecrafttest$setLastVehicle(Entity vehicle);

	@Accessor("vehicleFirstGoodX")
	void spacecrafttest$setVehicleFirstGoodX(double x);

	@Accessor("vehicleFirstGoodY")
	void spacecrafttest$setVehicleFirstGoodY(double y);

	@Accessor("vehicleFirstGoodZ")
	void spacecrafttest$setVehicleFirstGoodZ(double z);

	@Accessor("vehicleLastGoodX")
	void spacecrafttest$setVehicleLastGoodX(double x);

	@Accessor("vehicleLastGoodY")
	void spacecrafttest$setVehicleLastGoodY(double y);

	@Accessor("vehicleLastGoodZ")
	void spacecrafttest$setVehicleLastGoodZ(double z);
}
