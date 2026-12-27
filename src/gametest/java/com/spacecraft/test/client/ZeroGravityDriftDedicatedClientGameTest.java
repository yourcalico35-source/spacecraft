package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;

/**
 * Dérive en apesanteur sans jetpack sur un vrai serveur dédié (anticheat vanilla complet) : même scénario que le solo
 * ({@link ZeroGravityDriftScenario}). Critères en plus : aucune téléportation serveur (« moved wrongly », « moved too
 * quickly ») pendant la dérive, y compris à 1 bloc/tick après un vol rapide au jetpack coupé, ni à bord ; le joueur reste
 * connecté (pas de renvoi pour vol prolongé : gravité nulle).
 */
public class ZeroGravityDriftDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer();
			TestDedicatedServerConnection connection = server.connect()) {
			connection.waitForChunksRender();
			Runnable waitForChunks = () -> connection.waitForChunksRender();
			ZeroGravityDriftScenario.setUp(context, server, waitForChunks);
			int teleports = FreeOrientationScenario.teleports(server);
			ZeroGravityDriftScenario.restIgnoresInputs(context, server);
			ZeroGravityDriftScenario.slowDriftStopsAgainstTheWall(context, server, "derive_dedie");
			ZeroGravityDriftScenario.fastDriftThenJetpackAgain(context, server);
			int inWorld = FreeOrientationScenario.teleports(server) - teleports;
			SpaceCraft.LOGGER.info("[DriftTest] serveur dédié : {} téléportation(s) serveur pendant la dérive", inWorld);
			ZeroGravityDriftScenario.expect(inWorld == 0, inWorld + " téléportation(s) serveur pendant la dérive (anticheat)");
			ZeroGravityDriftScenario.aboard(context, server, "derive_dedie");
			context.waitTicks(20);
			ZeroGravityDriftScenario.expect(ZeroGravityDriftScenario.connected(context), "le client a été déconnecté du serveur dédié");
			// À bord : seule la téléportation qui pose le joueur sur le pont (commande), pas de correction.
			int aboard = FreeOrientationScenario.teleports(server) - teleports;
			SpaceCraft.LOGGER.info("[DriftTest] serveur dédié : {} téléportation(s) serveur au total (dont 1 commandée vers le pont)", aboard);
			DriftWitness.assertHonest(server, "dérive");
			ZeroGravityDriftScenario.expect(aboard == 1, aboard + " téléportation(s) serveur au total, 1 attendue (commande)");
		}
	}
}
