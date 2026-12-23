package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.orbit.OrbitRoute;
import com.spacecraft.space.orbit.ShipTransfer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

/**
 * Restauration d'une dimension à l'autre (P6B_DESIGN §3.9, étape 13), sur un vrai serveur dédié : le joueur se déconnecte
 * attaché au pont d'un vaisseau ; pendant son absence, le vaisseau passe dans l'espace ; à la reconnexion, le registre des
 * vaisseaux le dit dans l'espace : le joueur y est téléporté, puis restauré au même point local, attaché.
 */
public class OrbitReconnectDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
			ShipSettings.gravityEnabled = false;
			Vec3 feetBefore;
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				ShipLifeScenario.setUp(context, server, () -> connection.waitForChunksRender());
				feetBefore = context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player).feet);
				server.runCommand("forceload add -16 -16 16 16");
			}
			// Hors ligne : chunks de l'espace prêts sous la colonne du vaisseau, puis transfert (comme une montée pilotée par un autre).
			ChunkPos chunk = server.computeOnServer(s -> ChunkPos.containing(ShipManager.get(s.overworld()).ships().iterator().next().blockPosition()));
			server.runOnServer(s -> {
				ServerLevel space = s.getLevel(SpaceDimensions.SPACE);
				for (int dx = -1; dx <= 1; dx++) {
					for (int dz = -1; dz <= 1; dz++) {
						space.setChunkForced(chunk.x() + dx, chunk.z() + dz, true);
					}
				}
			});
			for (int tick = 0; tick < 2400; tick++) {
				boolean ready = server.computeOnServer(s -> {
					ServerLevel space = s.getLevel(SpaceDimensions.SPACE);
					return space.getChunkSource().getChunkNow(chunk.x(), chunk.z()) != null && space.areEntitiesLoaded(chunk.pack());
				});
				if (ready) {
					break;
				}
				context.waitTick();
			}
			boolean moved = server.computeOnServer(s -> {
				ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
				return ShipTransfer.transfer(ship, s.getLevel(SpaceDimensions.SPACE), new Vec3(ship.getX(), -150.0, ship.getZ()), OrbitRoute.TO_SPACE) != null;
			});
			if (!moved) {
				throw new AssertionError("Transfert hors ligne refusé");
			}
			try (TestDedicatedServerConnection connection = server.connect()) {
				context.waitFor(minecraft -> minecraft.player != null && minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE
					&& minecraft.gui.screen() == null && ShipAttachable.isAttached(minecraft.player), 600);
				context.waitTicks(20);
				Vec3 clientFeet = context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player).feet);
				boolean serverAttached = server.computeOnServer(s -> {
					var player = s.getPlayerList().getPlayers().getFirst();
					return player.level().dimension() == SpaceDimensions.SPACE && ShipAttachable.isAttached(player);
				});
				if (!serverAttached) {
					throw new AssertionError("Joueur non restauré dans l'espace côté serveur");
				}
				if (clientFeet.distanceTo(feetBefore) > 0.01) {
					throw new AssertionError("Restauré en " + clientFeet + " au lieu de " + feetBefore + " (repère local)");
				}
				SpaceCraft.LOGGER.info("[OrbitReconnectTest] restauré dans l'espace au point local {} (avant : {})", clientFeet, feetBefore);
				Shots.take(context, "orbit_reconnexion_espace");
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}
}
