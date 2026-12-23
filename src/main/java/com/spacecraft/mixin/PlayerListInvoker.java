package com.spacecraft.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accesseur (sans changement de comportement) : écriture des données d'un joueur, protégée chez vanilla, qui l'appelle à la
 * sauvegarde et au départ du joueur. Sert à {@code ShipSaves} : un vaisseau écrit tout de suite l'est avec l'inventaire de ceux qui
 * ont échangé des objets avec lui.
 */
@Mixin(PlayerList.class)
public interface PlayerListInvoker {
	@Invoker("save")
	void spacecraft$save(ServerPlayer player);
}
