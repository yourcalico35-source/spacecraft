package com.spacecraft.test.client;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Chocs du personnage en solo ({@link PlayerImpactScenario}) : murs à 5, 15, 25 et 40 m/s, coques immobile et mobile en
 * dérive, piqué et descente du jetpack, et les faux positifs. Captures {@code choc_01_mur} et {@code choc_02_vol}.
 */
public class PlayerImpactClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			PlayerImpactScenario.run(context, server, () -> world.getConnection().waitForChunksRender(), "choc");
		}
	}
}
