package com.spacecraft.test.client;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Dérive en apesanteur sans jetpack, en solo ({@link ZeroGravityDriftScenario}) : immobile malgré les touches, vitesse
 * conservée puis arrêt contre un mur, vol rapide puis dérive, jetpack rallumé, à bord d'un vaisseau, marche en gravité.
 * Captures {@code derive_01} et {@code derive_02}.
 */
public class ZeroGravityDriftClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			Runnable waitForChunks = () -> world.getConnection().waitForChunksRender();
			ZeroGravityDriftScenario.setUp(context, server, waitForChunks);
			ZeroGravityDriftScenario.restIgnoresInputs(context, server);
			ZeroGravityDriftScenario.slowDriftStopsAgainstTheWall(context, server, "derive");
			ZeroGravityDriftScenario.fastDriftThenJetpackAgain(context, server);
			ZeroGravityDriftScenario.aboard(context, server, "derive");
			ZeroGravityDriftScenario.walkingInGravity(context, server, waitForChunks);
		}
	}
}
