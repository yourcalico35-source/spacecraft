package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;

/**
 * Dégâts reçus en jetpack sur un vrai serveur dédié (connexion réseau, anticheat vanilla complet) : même scénario que le solo
 * ({@link JetpackDamageScenario}), mêmes attentes ; le joueur reste connecté du début à la fin.
 */
public class JetpackDamageDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer();
			TestDedicatedServerConnection connection = server.connect()) {
			connection.waitForChunksRender();
			JetpackDamageScenario.run(context, server, () -> connection.waitForChunksRender());
			context.waitTicks(10);
			PlayerImpactScenario.expect(ZeroGravityDriftScenario.connected(context), "le client a été déconnecté du serveur dédié");
			DriftWitness.assertHonest(server, "jetpack endommagé");
			SpaceCraft.LOGGER.info("[JetpackDamageTest] serveur dédié : scénario complet, toujours connecté");
		}
	}
}
