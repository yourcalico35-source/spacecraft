package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ServerShipAttachments;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;

/**
 * Vie à bord sur un vrai serveur dédié ({@code createServer().connect()} : connexion réseau, anticheat vanilla complet,
 * pas de « propriétaire solo ») : le même scénario que {@link ShipLifeClientGameTest}, avec 600 ticks de marche, sauts et
 * virages à bord d'un vaisseau qui avance à 10 m/s et tourne à 0,5 rad/s, la descente d'un poste (Maj) en virage à
 * 50 m/s, puis le saut hors du vaisseau.
 *
 * <p>Critères : le joueur reste connecté (ni « moved too quickly », ni « flying »), aucune téléportation serveur après
 * la mise en place hors de la mise en selle et de la descente en virage (« moved wrongly » renverrait le joueur en arrière
 * par une téléportation), aucune correction de pas, positions locales client et serveur identiques à l'arrêt.
 */
public class ShipLifeDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
			ShipSettings.gravityEnabled = false;
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				ShipLifeScenario.setUp(context, server, () -> connection.waitForChunksRender());
				int teleportsAfterSetUp = server.computeOnServer(s -> ServerShipAttachments.session(ShipLifeScenario.player(s)).teleports);
				Shots.take(context, "dedicated_01_pont");
				ShipLifeScenario.standStillWhileRotating(context, server, "dedicated");
				ShipLifeScenario.walkAndJump(context, server, "dedicated", 600);
				// Mise en selle et descente : l'étape exige exactement ces deux téléportations, retranchées du bilan.
				int seatExitTeleports = ShipLifeScenario.seatExitInFlight(context, server, "dedicated");
				assertConnected(context);
				ShipLifeScenario.jumpOffTheMovingShip(context, server, "dedicated");
				context.waitTicks(40);
				assertConnected(context);
				int teleports = server.computeOnServer(s -> ServerShipAttachments.session(ShipLifeScenario.player(s)).teleports) - teleportsAfterSetUp
					- seatExitTeleports;
				SpaceCraft.LOGGER.info("[ShipLifeTest] serveur dédié : {} téléportation(s) serveur après la mise en place", teleports);
				if (teleports != 0) {
					throw new AssertionError(teleports + " téléportation(s) serveur (anticheat « moved wrongly » ou correction) pendant le scénario");
				}
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	private static void assertConnected(ClientGameTestContext context) {
		boolean connected = context.computeOnClient(minecraft -> minecraft.getConnection() != null && minecraft.player != null
			&& minecraft.level != null);
		if (!connected) {
			throw new AssertionError("Le client a été déconnecté du serveur dédié");
		}
	}
}
