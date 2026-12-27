package com.spacecraft.client.forcefield;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.hud.ModHud;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientBlockEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;

/** Champs de force côté client : voiles suivis, passages et ondes. */
public final class ForceFieldClient {
	private ForceFieldClient() {
	}

	public static void initialize() {
		ForceFieldLight.init();
		ClientBlockEntityEvents.BLOCK_ENTITY_LOAD.register(ForceFieldPanels::load);
		ClientBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register(ForceFieldPanels::unload);
		ClientTickEvents.END_CLIENT_TICK.register(ForceFieldCrossings::tick);
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> ForceFieldPanels.follow(null));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> ForceFieldPanels.follow(level));
		LevelRenderEvents.END_EXTRACTION.register(context -> ForceFieldCrossings.partial = context.deltaTracker().getGameTimeDeltaPartialTick(true));
		LevelRenderEvents.COLLECT_SUBMITS.register(ForceFieldCrossings::collect);
		HudElementRegistry.addFirst(SpaceCraft.id("force_field_crossing"), ModHud.gated(VeilWaves::screen));
	}
}
