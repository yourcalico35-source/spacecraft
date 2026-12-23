package com.spacecraft.client.projection;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.client.hud.ModHud;
import com.spacecraft.network.payload.BlueprintFolderPayload;
import com.spacecraft.registry.ModItems;
import com.spacecraft.registry.ModMenus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

/**
 * Client du projecteur de plans (P9, lot 5) : écran du projecteur, projections reçues, hologrammes, visée des cases projetées
 * (branchée dans {@code ConstructionClient}), HUD des projections (à gauche du réticule), touches des couches, infobulle de l'objet de plan et
 * ouverture du dossier des plans en solo ({@code /blueprint folder open}). Sur un serveur distant, bibliothèque des plans du PC
 * ({@link ClientBlueprintLibrary}, {@link ClientBlueprintCommands}, 2026-12-05).
 */
public final class ClientBlueprints {
	private ClientBlueprints() {
	}

	public static void initialize() {
		MenuScreens.register(ModMenus.PROJECTOR, ProjectorScreen::new);
		// Avant les projections : une couche changée est comparée et remaillée dans le même tick.
		ProjectionLayerKeys.initialize();
		ClientProjections.initialize();
		LevelRenderEvents.COLLECT_SUBMITS.register(HologramRenderer::collect);
		HudElementRegistry.attachElementAfter(VanillaHudElements.CROSSHAIR, SpaceCraft.id("projection"), ModHud.gated(new ProjectionHud()));
		ItemTooltipCallback.EVENT.register(ClientBlueprints::tooltip);
		ClientPlayNetworking.registerGlobalReceiver(BlueprintFolderPayload.TYPE, (payload, context) -> openFolder(context.client()));
		ClientBlueprintLibrary.initialize();
		ClientBlueprintCommands.initialize();
	}

	/**
	 * {@code /blueprint folder open} (bibliothèque globale) : ouvre le dossier des plans dans l'explorateur de fichiers, seulement
	 * si ce client héberge la partie (solo) ; le dossier est celui du serveur intégré, calculé ici, jamais reçu du réseau.
	 */
	private static void openFolder(Minecraft minecraft) {
		if (!minecraft.hasSingleplayerServer()) {
			return;
		}
		Path folder = BlueprintLibrary.root();
		try {
			Files.createDirectories(folder);
		} catch (IOException e) {
			SpaceCraft.LOGGER.warn("Plans : création du dossier {} impossible", folder, e);
			return;
		}
		Util.getPlatform().openPath(folder);
	}

	private static void tooltip(ItemStack stack, Item.TooltipContext context, TooltipFlag flag, List<Component> lines) {
		if (!stack.is(ModItems.BLUEPRINT)) {
			return;
		}
		BlueprintRef ref = BlueprintItem.ref(stack);
		int at = Math.min(1, lines.size());
		if (ref == null) {
			// Serveur distant : les plans sont sur le PC du joueur (capture envoyée sur son PC, écran « Bibliothèque » dans le vide).
			boolean remote = ClientBlueprintLibrary.isRemote(Minecraft.getInstance());
			lines.add(at, Component.translatable(remote ? "tooltip.spacecraft.blueprint.blank_remote" : "tooltip.spacecraft.blueprint.blank")
				.withStyle(ChatFormatting.GRAY));
			return;
		}
		lines.add(at, Component.translatable("tooltip.spacecraft.blueprint.load").withStyle(ChatFormatting.DARK_GRAY));
		lines.add(at, Component.translatable("tooltip.spacecraft.blueprint.written", ref.name(), ref.blocks()).withStyle(ChatFormatting.AQUA));
	}
}
