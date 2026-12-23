package com.spacecraft.test.client;

import com.spacecraft.client.suit.FreeOrientation;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Orientation libre en jetpack (P6, point 7) en solo ({@link FreeOrientationScenario}) : roulis A/E sans jeter ni ouvrir
 * l'inventaire, tête en bas, inventaire par I (poupée droite, I le ferme, sauf pendant la recherche du livre de recettes), souris (vraie souris) et poussée dans le repère
 * du corps, projection du HUD, poussée au contact d'une surface, visée et casse tête en bas, modèle incliné en troisième
 * personne, autre joueur incliné, {@code /tp} avec rotation, sorties (spectateur, vol créatif, eau), vie à bord
 * ({@link FreeOrientationShipScenario}), redressement en gravité (crochet de test, solo seulement), retour à l'overworld,
 * mort en vol libre. Captures {@code orientation_01} à {@code orientation_09}.
 */
public class FreeOrientationClientGameTest implements FabricClientGameTest {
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
			FreeOrientationScenario.setUp(context, server, waitForChunks);
			FreeOrientationScenario.rollKeys(context, server, "orientation");
			FreeOrientationScenario.inventoryKeyWhileTyping(context);
			FreeOrientationScenario.mouseUpsideDown(context);
			FreeOrientationScenario.thrustUpsideDown(context, server);
			FreeOrientationScenario.hudProjection(context);
			FreeOrientationScenario.contactWithJetpack(context, server);
			FreeOrientationScenario.aimUpsideDown(context, server, "orientation");
			FreeOrientationScenario.thirdPerson(context, "orientation");
			FreeOrientationScenario.remotePlayer(context, server, "orientation");
			FreeOrientationScenario.externalRotation(context, server);
			FreeOrientationScenario.exits(context, server);
			FreeOrientationShipScenario.run(context, server, "orientation", true);
			FreeOrientationScenario.righting(context, server, "orientation");
			context.waitFor(minecraft -> FreeOrientation.isFree(), 60);
			FreeOrientationScenario.spaceReturn(context, server, waitForChunks);
			FreeOrientationScenario.deathInFreeFlight(context, server);
		}
	}
}
