package com.spacecraft.test.client;

import com.spacecraft.ship.ShipSettings;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Vie à bord en solo ({@link ShipLifeScenario}) : attache, immobilité sur un vaisseau qui avance et tourne, marche
 * contre les murs et sauts, descente d'un poste (Maj) en virage à 50 m/s, saut hors du vaisseau en mouvement avec
 * conservation de l'élan.
 */
public class ShipLifeClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			// Réglage global partagé par le client et le serveur intégré : le vaisseau vole en ligne droite.
			ShipSettings.gravityEnabled = false;
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			ShipLifeScenario.setUp(context, server, () -> world.getConnection().waitForChunksRender());
			Shots.take(context, "life_01_pont");
			ShipLifeScenario.standStillWhileRotating(context, server, "life");
			ShipLifeScenario.remotePlayerAndThirdPerson(context, server, "life");
			ShipLifeScenario.walkAndJump(context, server, "life", 110);
			ShipLifeScenario.seatExitInFlight(context, server, "life");
			ShipLifeScenario.jumpOffTheMovingShip(context, server, "life");
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}
}
