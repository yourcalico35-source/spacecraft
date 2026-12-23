package com.spacecraft.client.paint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.content.item.PaintGunItem;
import com.spacecraft.network.payload.PaintGunSelectPayload;
import com.spacecraft.paint.PaintGunSettings;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.item.ItemTintSources;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;

/** Client du pistolet à peinture (docs/PAINT_DESIGN.md) : touche B, envoi du réglage, teinte de l'icône. */
public final class PaintGunClient {
	private PaintGunClient() {
	}

	public static void initialize() {
		registerTint();
		ClientTickEvents.END_CLIENT_TICK.register(PaintGunClient::tick);
	}

	/** Type de teinte d'objet {@code spacecraft:paint_gun} (client et datagen). */
	public static void registerTint() {
		ItemTintSources.ID_MAPPER.put(SpaceCraft.id("paint_gun"), PaintGunTint.MAP_CODEC);
	}

	private static void tick(Minecraft minecraft) {
		while (ModKeyMappings.PAINT_SETTINGS.consumeClick()) {
			LocalPlayer player = minecraft.player;
			if (player == null || minecraft.gui.screen() != null) {
				continue;
			}
			for (InteractionHand hand : InteractionHand.values()) {
				if (player.getItemInHand(hand).getItem() instanceof PaintGunItem) {
					minecraft.gui.setScreen(new PaintGunScreen(hand, PaintGunItem.settings(player.getItemInHand(hand))));
					break;
				}
			}
		}
	}

	/** Demande ce réglage pour le pistolet tenu dans {@code hand} ; le serveur le valide et renvoie l'objet. */
	public static void select(InteractionHand hand, PaintGunSettings settings) {
		if (ClientPlayNetworking.canSend(PaintGunSelectPayload.TYPE)) {
			ClientPlayNetworking.send(new PaintGunSelectPayload(hand, settings));
		}
	}
}
