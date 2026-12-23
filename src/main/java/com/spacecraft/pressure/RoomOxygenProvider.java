package com.spacecraft.pressure;

import net.minecraft.server.level.ServerPlayer;

/**
 * Point d'accroche de la respiration (P7_DESIGN §7.1) : implémenté par {@link PressureService}, consommé par
 * {@code survival/Breathability} de P5, qui combine sa réponse à l'environnement par {@link RoomAir#combine}.
 */
@FunctionalInterface
public interface RoomOxygenProvider {
	/** Air de la pièce où respire le joueur (thread serveur). */
	RoomAir airAt(ServerPlayer player);
}
