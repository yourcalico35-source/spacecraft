package com.spacecraft.test.client;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Prédiction d'un véhicule à roues en solo (WHEELS_DESIGN, lot R3, A12), latence simulée de 4 ticks dans chaque sens : réponse au
 * tick suivant l'appui, 300 ticks de conduite sans recalage, au plus 5 corrections, saut visible sous 0,05 bloc, frein à main par P
 * ({@link WheelPredictionScenario}).
 */
public class WheelPredictionClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			WheelPredictionScenario.setUp(context, world.getServer(), () -> world.getConnection().waitForChunksRender());
			WheelPredictionScenario.response(context, "wheels_pred_");
			WheelPredictionScenario.drive(context, world.getServer(), "wheels_pred_");
			WheelPredictionScenario.handbrake(context, "wheels_pred_");
		} finally {
			WheelPredictionScenario.restore(context);
		}
	}
}
