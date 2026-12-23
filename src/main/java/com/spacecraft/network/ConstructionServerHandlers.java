package com.spacecraft.network;

import com.spacecraft.content.item.ConstructionShortcuts;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.HandDrill;
import com.spacecraft.content.item.PaintGunItem;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.PaintGunSelectPayload;
import com.spacecraft.network.payload.ToolTargetPayload;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

/**
 * Réception côté serveur des payloads de construction (thread serveur, comme {@code ShipServerHandlers}) : cible des outils
 * (bornée, une par tick, revalidée à chaque action par {@link ToolTargets}) et sélection de l'outil de construction
 * (validée par {@link ConstructionToolItem#select}) ; réglage du pistolet à peinture ({@link PaintGunItem#select}) ; raccourcis de la barre d'action ({@link ConstructionShortcuts}). Les
 * sessions sont oubliées à la déconnexion, à la réapparition et au changement de niveau ; un forage à la main arrêté est clos en
 * fin de tick du serveur ({@link HandDrill#endTick} : fissure effacée).
 */
public final class ConstructionServerHandlers {
	private ConstructionServerHandlers() {
	}

	public static void register() {
		ServerPlayNetworking.registerGlobalReceiver(ToolTargetPayload.TYPE, (payload, context) -> ToolTargets.accept(context.player(), payload.target()));
		ServerPlayNetworking.registerGlobalReceiver(ConstructionSelectPayload.TYPE, (payload, context) ->
			ConstructionToolItem.select(context.player(), payload.hand(), payload.block(), payload.facing(), payload.orientation()));
		ServerPlayNetworking.registerGlobalReceiver(PaintGunSelectPayload.TYPE, (payload, context) ->
			PaintGunItem.select(context.player(), payload.hand(), payload.settings()));
		// Raccourcis de la barre d'action : édition depuis la palette et règle « jamais un vrai objet » (balayage en début de tick).
		ConstructionShortcuts.register();

		ServerPlayerEvents.LEAVE.register(player -> forget(player.getUUID()));
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> forget(oldPlayer.getUUID()));
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> forget(player.getUUID()));
		ServerTickEvents.END_SERVER_TICK.register(server -> HandDrill.endTick());
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			ToolTargets.clear();
			HandDrill.clear();
		});
	}

	private static void forget(UUID player) {
		ToolTargets.forget(player);
		HandDrill.forget(player);
	}
}
