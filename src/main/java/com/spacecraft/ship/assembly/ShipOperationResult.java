package com.spacecraft.ship.assembly;

import com.spacecraft.ship.ShipEntity;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/** Résultat d'un assemblage/désassemblage : succès ou refus, avec un message à afficher au joueur. */
public record ShipOperationResult(boolean success, Component message, @Nullable ShipEntity ship) {
	public static ShipOperationResult success(Component message, @Nullable ShipEntity ship) {
		return new ShipOperationResult(true, message, ship);
	}

	public static ShipOperationResult failure(Component message) {
		return new ShipOperationResult(false, message, null);
	}
}
