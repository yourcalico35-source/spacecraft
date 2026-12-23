package com.spacecraft.test.client;

import com.spacecraft.ship.ShipSettings;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Amarrage de bout en bout en solo (P8_DESIGN §15, B8 ; captures {@code dock_*} dans build/run/clientGameTest/screenshots) :
 * scénario {@link ShipDockingScenario} (prêt, verrouillage par la touche P, vol en tandem rigide en rendu, prédiction coupée
 * amarrée puis reprise au déverrouillage).
 */
public class ShipDockingClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getServer().runOnServer(s -> ShipSettings.gravityEnabled = false);
			ShipDockingScenario.run(context, world.getServer(), () -> world.getConnection().waitForChunksRender(), "dock_");
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}
}
