package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacecraft.remote.RemoteBodyGuard;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Le corps d'un pilote distant ne lâche rien (revue du lot 3, M-f ; revue des lots 4 et 5). Garde : aucune session sur le serveur
 * ({@link RemoteBodyGuard#frozen}).
 * <ul>
 *   <li>{@code handlePlayerAction}, actions {@code DROP_ITEM} et {@code DROP_ALL_ITEMS} (les deux appels de
 *       {@code ServerPlayer#drop(boolean)}) : refusé, l'inventaire est renvoyé au client, qui avait déjà retiré l'objet de sa main ;</li>
 *   <li>{@code handleContainerClick} : aucun clic n'est appliqué, dans quelque menu que ce soit, inventaire du joueur compris (revue
 *       du lot 5 : un objet pris ou posé dans la grille d'artisanat tomberait au sol à la fermeture, inventaire plein ; un jet
 *       {@link ContainerInput#THROW} ou hors de la fenêtre, {@link RemoteBodyGuard#dropsFromMenu}, le ferait tout de suite) ; la suite
 *       de la méthode note l'état que le client croit avoir et renvoie les écarts : tout lui revient ;</li>
 *   <li>{@code handleSetCreativeModeSlot} : l'objet que l'inventaire créatif lâche hors de la fenêtre (case négative) n'est pas
 *       créé.</li>
 * </ul>
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplRemoteMixin {
	@WrapOperation(method = "handlePlayerAction", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;drop(Z)V"))
	private void spacecraft$frozenBodyKeepsItems(ServerPlayer player, boolean all, Operation<Void> original) {
		if (RemoteBodyGuard.frozen(player)) {
			player.containerMenu.sendAllDataToRemote();
			return;
		}
		original.call(player, all);
	}

	@WrapOperation(method = "handleContainerClick", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;clicked(IILnet/minecraft/world/inventory/ContainerInput;Lnet/minecraft/world/entity/player/Player;)V"))
	private void spacecraft$frozenBodyThrowsNothing(AbstractContainerMenu menu, int slotIndex, int buttonNum, ContainerInput input, Player player,
			Operation<Void> original) {
		if (RemoteBodyGuard.frozen(player)) {
			return;
		}
		original.call(menu, slotIndex, buttonNum, input, player);
	}

	@WrapOperation(method = "handleSetCreativeModeSlot", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerPlayer;drop(Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/entity/item/ItemEntity;"))
	private @Nullable ItemEntity spacecraft$frozenBodyDropsNoCreativeItem(ServerPlayer player, ItemStack stack, boolean thrownFromHand,
			Operation<ItemEntity> original) {
		if (RemoteBodyGuard.frozen(player)) {
			return null;
		}
		return original.call(player, stack, thrownFromHand);
	}
}
