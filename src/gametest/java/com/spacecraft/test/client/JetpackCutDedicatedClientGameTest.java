package com.spacecraft.test.client;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;

/**
 * Jetpack coupé en l'air sur un vrai serveur dédié (anticheat vanilla complet, chute calculée d'après les paquets reçus) :
 * même scénario que le solo ({@link JetpackCutScenario}) ; le joueur reste connecté.
 */
public class JetpackCutDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer();
			TestDedicatedServerConnection connection = server.connect()) {
			connection.waitForChunksRender();
			JetpackCutScenario.run(context, server, () -> connection.waitForChunksRender());
			context.waitTicks(10);
			PlayerImpactScenario.expect(ZeroGravityDriftScenario.connected(context), "le client a été déconnecté du serveur dédié");
		}
	}
}
