package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.survival.drift.DriftGuard;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Témoin honnête du contrôle de l'élan en apesanteur (P5_DESIGN §15, R2 ; {@link DriftGuard}) : à la fin d'un scénario joué par un vrai
 * client sur un vrai serveur dédié, aucun de ses déplacements n'a été refusé, ni même pris sur la réserve des causes inconnues.
 */
final class DriftWitness {
	private DriftWitness() {
	}

	/**
	 * Lance le joueur à {@code velocity} (blocs/tick), comme un recul ou un souffle : le serveur l'envoie. Une vitesse écrite chez le client
	 * seul serait, pour la garde, un élan sans cause.
	 */
	static void launch(ClientGameTestContext context, TestServerContext server, Vec3 velocity) {
		server.runOnServer(minecraftServer -> {
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), velocity));
		});
		context.waitFor(minecraft -> minecraft.player.getDeltaMovement().dot(velocity) >= 0.25 * velocity.lengthSqr(), 40);
	}

	static void assertHonest(TestServerContext server, String label) {
		String report = server.computeOnServer(minecraftServer -> {
			StringBuilder faults = new StringBuilder();
			for (ServerPlayer player : minecraftServer.getPlayerList().getPlayers()) {
				DriftGuard.Stats stats = DriftGuard.stats(player);
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Élan] %s, %s : %d déplacement(s) jugé(s), %d contact(s) cherché(s), %d sur la réserve, %d "
					+ "refusé(s), poussée observée %.1f", label, player.getScoreboardName(), stats.judged, stats.searched, stats.tolerated, stats.refused,
					stats.observedThrust));
				if (stats.refused > 0 || stats.tolerated > 0) {
					faults.append(String.format(Locale.ROOT, "%s : %d refusé(s), %d sur la réserve, dernier gain inexpliqué %.3f bloc/tick. ",
						player.getScoreboardName(), stats.refused, stats.tolerated, stats.lastUnexplained));
				}
			}
			return faults.toString();
		});
		if (!report.isEmpty()) {
			throw new AssertionError(label + ", élan d'un joueur honnête mis en cause : " + report);
		}
	}
}
