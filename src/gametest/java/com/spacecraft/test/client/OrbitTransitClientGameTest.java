package com.spacecraft.test.client;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Transition orbitale en solo ({@link OrbitTransitScenario}, rôle pilote) : le joueur pilote le vaisseau de l'overworld
 * jusqu'à l'espace, avec un second joueur attaché à pied sur le pont, puis le fait redescendre au-dessus de son point de
 * départ. Captures : base au sol avec la balise GPS au HUD (devant), montée à y = 1150, arrivée dans l'espace (balise de
 * l'astéroïde en haut du HUD), rentrée dans l'overworld ; vues extérieures depuis le second joueur. Enfin, le joueur seul
 * fait l'aller-retour en vol créatif.
 */
public class OrbitTransitClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			OrbitTransitScenario scenario = new OrbitTransitScenario(context, server, OrbitTransitScenario.Role.PILOT, "orbit");
			scenario.setUp(() -> world.getConnection().waitForChunksRender());
			try {
				world.getConnection().waitForChunksRender();
				Shots.take(context, "orbit_00_base_gps");
				scenario.pregenerateSpace();
				scenario.placeSpaceBeacon();
				scenario.ascend();
				scenario.descend();
				scenario.soloFlightRoundTrip();
				scenario.releaseSpaceChunks();
			} finally {
				scenario.tearDown();
			}
		}
	}
}
