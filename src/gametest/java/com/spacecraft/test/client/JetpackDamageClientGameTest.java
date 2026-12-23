package com.spacecraft.test.client;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Dégâts reçus en jetpack en solo ({@link JetpackDamageScenario}) : en vol stationnaire, dans l'Overworld puis en apesanteur,
 * aucun dégât ne fait tomber le joueur ; en apesanteur, amortisseurs coupés, le recul le fait dériver. Capture
 * {@code jetpack_degats_01_apesanteur}.
 */
public class JetpackDamageClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			JetpackDamageScenario.run(context, server, () -> world.getConnection().waitForChunksRender());
		}
	}
}
