package com.spacecraft.client.projection;

import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.content.item.WelderItem;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

/**
 * Touches des couches de projection (P9_DESIGN §9.11), soudeuse à main tenue : couche du dessus, couche du dessous, affichage
 * suivant (tout, une couche, jusqu'à). Elles règlent, pour tous, la projection que décrit le HUD ({@link ProjectionHud#focused}) ; un
 * équipier qui la change est annoncé de même à celui qui la regarde ({@link #changedByCrew}). La rotation
 * de l'outil de construction prend les mêmes touches par défaut : un seul des deux objets est en main.
 */
final class ProjectionLayerKeys {
	private ProjectionLayerKeys() {
	}

	static void initialize() {
		ClientTickEvents.END_CLIENT_TICK.register(ProjectionLayerKeys::tick);
	}

	private static void tick(Minecraft minecraft) {
		// Appuis toujours consommés : une touche frappée sans la soudeuse ne sert pas plus tard.
		int up = presses(ModKeyMappings.PROJECTION_LAYER_UP);
		int down = presses(ModKeyMappings.PROJECTION_LAYER_DOWN);
		int modes = presses(ModKeyMappings.PROJECTION_LAYER_MODE);
		LocalPlayer player = minecraft.player;
		if (up + down + modes == 0 || player == null || minecraft.level == null || minecraft.gui.screen() != null
			|| !(player.getMainHandItem().getItem() instanceof WelderItem) || ClientRemoteView.isViewing()) {
			return;
		}
		ClientProjections.Projection projection = ProjectionHud.focused(minecraft, player);
		if (projection == null || projection.layerCount() == 0) {
			return;
		}
		ProjectionLayers layers = projection.layers();
		for (int i = 0; i < modes; i++) {
			layers = layers.withMode(layers.mode().next());
		}
		for (int i = 0; i < up; i++) {
			layers = layers.moved(1, projection.layerCount());
		}
		for (int i = 0; i < down; i++) {
			layers = layers.moved(-1, projection.layerCount());
		}
		ClientProjections.setLayers(projection, layers);
		ProjectionHud.follow(projection);
		player.sendOverlayMessage(message(projection));
	}

	/** Couches changées par un autre joueur : un mot, seulement à qui tient la soudeuse devant cette projection, sans écran ouvert. */
	static void changedByCrew(ClientProjections.Projection projection) {
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer player = minecraft.player;
		if (player != null && minecraft.level != null && minecraft.gui.screen() == null && !ClientRemoteView.isViewing()
			&& player.getMainHandItem().getItem() instanceof WelderItem && ProjectionHud.focused(minecraft, player) == projection) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.projection.by_crew", message(projection)));
		}
	}

	private static int presses(KeyMapping key) {
		int count = 0;
		while (key.consumeClick()) {
			count++;
		}
		return count;
	}

	private static Component message(ClientProjections.Projection projection) {
		int layer = projection.layers().layer();
		return switch (projection.layers().mode()) {
			case ALL -> Component.translatable("message.spacecraft.projection.layers_all");
			case SINGLE -> Component.translatable("message.spacecraft.projection.layer_single", layer, projection.layerCount());
			case UP_TO -> Component.translatable("message.spacecraft.projection.layer_up_to", layer, projection.layerCount());
		};
	}
}
