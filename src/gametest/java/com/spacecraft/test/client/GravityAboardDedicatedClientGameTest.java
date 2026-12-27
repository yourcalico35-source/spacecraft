package com.spacecraft.test.client;

import com.spacecraft.space.SpaceDimensions;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;

/**
 * Chute dans le champ de gravité d'un vaisseau sur un vrai serveur dédié : même scénario que le solo
 * ({@link GravityFieldFallScenario}), avec ce que le serveur ne juge pas chez le propriétaire d'une partie solo (anticheat vanilla,
 * chemin d'une revendication d'attache, balayage dans le monde), une longue dérive jugée par le contrôle de vol vanilla, et des chutes à
 * bord sous un générateur incliné, jugées par le contrôle des pas locaux.
 */
public class GravityAboardDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer();
			TestDedicatedServerConnection connection = server.connect()) {
			connection.waitForChunksRender();
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			server.runCommand("spacecraft space @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
			context.waitTicks(20);
			JetpackClientGameTest.toggleJetpack(context, server, false);
			GravityFieldFallScenario fall = new GravityFieldFallScenario(context, server, "gravite_dedie");
			fall.run();
			fall.longDriftIntoTheField();
			ZeroGravityDriftScenario.expect(ZeroGravityDriftScenario.connected(context), "le client a été déconnecté du serveur dédié");
			DriftWitness.assertHonest(server, "chute dans un champ de gravité");
			fall.fallsAboardUnderATiltedField();
			ZeroGravityDriftScenario.expect(ZeroGravityDriftScenario.connected(context), "le client a été déconnecté du serveur dédié, champ penché");
			fall.finish();
		}
	}
}
