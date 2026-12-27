package com.spacecraft.client.shield;

import com.spacecraft.registry.ModMenus;
import com.spacecraft.shield.ShieldPayloads;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.gui.screens.MenuScreens;

/** Générateur de bouclier côté client : rendu, paquets reçus et écran. */
public final class ShieldClient {
	private ShieldClient() {
	}

	public static void initialize() {
		ShipPose.init();
		ShieldMesh.init();
		LevelRenderEvents.COLLECT_SUBMITS.register(ShieldRenderer::collect);
		ClientTickEvents.END_LEVEL_TICK.register(ShieldHum::tick);
		ClientPlayNetworking.registerGlobalReceiver(ShieldPayloads.State.TYPE, (state, context) -> ShieldRenderer.receive(state));
		ClientPlayNetworking.registerGlobalReceiver(ShieldPayloads.Hit.TYPE, (hit, context) -> ShieldRenderer.receive(hit));
		MenuScreens.register(ModMenus.SHIELD_GENERATOR, ShieldScreen::new);
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> ShieldRenderer.follow(null));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> ShieldRenderer.follow(level));
	}
}
