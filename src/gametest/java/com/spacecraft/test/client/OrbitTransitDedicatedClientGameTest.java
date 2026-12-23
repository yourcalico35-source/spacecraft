package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.attach.ServerShipAttachments;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.minecraft.server.level.ServerPlayer;

/**
 * Transition orbitale sur un vrai serveur dédié ({@link OrbitTransitScenario}, rôle à pied) : le joueur réel est attaché
 * sur le pont pendant que le vaisseau (pilote fictif assis) passe dans l'espace puis revient. Critères : connexion
 * conservée (aucune expulsion), joueur ré-attaché des deux côtés, exactement une téléportation serveur par passage (celle
 * du changement de dimension) et aucune correction de pas.
 */
public class OrbitTransitDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				OrbitTransitScenario scenario = new OrbitTransitScenario(context, server, OrbitTransitScenario.Role.WALKER, "orbit_dedicated");
				scenario.setUp(() -> connection.waitForChunksRender());
				try {
					scenario.pregenerateSpace();
					int[] before = counters(server);
					scenario.ascend();
					scenario.descend();
					context.waitTicks(40);
					int[] after = counters(server);
					boolean connected = context.computeOnClient(minecraft -> minecraft.getConnection() != null && minecraft.player != null
						&& minecraft.level != null);
					if (!connected) {
						throw new AssertionError("Le client a été déconnecté du serveur dédié");
					}
					int teleports = after[0] - before[0];
					int corrections = after[1] - before[1];
					int forced = after[2] - before[2];
					SpaceCraft.LOGGER.info("[OrbitTransitTest] serveur dédié : {} téléportation(s), {} correction(s), {} détachement(s) imposé(s)", teleports,
						corrections, forced);
					if (teleports != 2 || corrections != 0 || forced != 2) {
						throw new AssertionError("Attendu 2 téléportations (une par passage), 0 correction, 2 détachements de transit : " + teleports
							+ ", " + corrections + ", " + forced);
					}
					scenario.releaseSpaceChunks();
				} finally {
					scenario.tearDown();
				}
			}
		}
	}

	/** Téléportations serveur, corrections et détachements imposés du joueur réel. */
	private static int[] counters(TestDedicatedServerContext server) {
		return server.computeOnServer(minecraftServer -> {
			ServerPlayer real = minecraftServer.getPlayerList().getPlayers().stream().filter(p -> !p.getScoreboardName().equals("Equipier"))
				.findFirst().orElseThrow();
			ServerShipAttachments.Session session = ServerShipAttachments.session(real);
			return new int[] {session.teleports, session.corrections, session.forcedDetaches};
		});
	}
}
