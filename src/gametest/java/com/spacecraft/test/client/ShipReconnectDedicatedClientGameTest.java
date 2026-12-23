package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Reconnexion à bord sur un serveur dédié : le joueur se déconnecte attaché au pont ; pendant son absence, le vaisseau
 * est déplacé et tourné d'un quart de tour par commande serveur ; à la reconnexion, il est restauré au même point local
 * (à 0,01 près), donc dans le vaisseau à sa nouvelle place, attaché côté client comme côté serveur.
 */
public class ShipReconnectDedicatedClientGameTest implements FabricClientGameTest {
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
				// Quelques pas pour quitter le centre exact du pont.
				context.getInput().holdKeyFor(options -> options.keyLeft, 8);
				context.waitTicks(10);
				feetBefore = context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player).feet);
				Shots.take(context, "reconnexion_01_avant");
				// Le vaisseau doit rester chargé sans joueur à proximité (sinon il part avec son chunk).
				server.runCommand("forceload add -16 -16 16 16");
			}
			// Hors ligne : le vaisseau est déplacé de quelques blocs et tourné d'un quart de tour.
			server.runOnServer(s -> {
				ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
				Vector3d position = new Vector3d(ship.getTransform().position()).add(6.0, 3.0, -4.0);
				ship.setPose(position, new Quaterniond().rotationY(Math.PI / 2.0));
				ship.stopMotion();
			});
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				context.waitFor(minecraft -> minecraft.player != null && ShipAttachable.isAttached(minecraft.player), 200);
				context.waitTicks(10);
				Vec3 clientFeet = context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player).feet);
				String serverState = server.computeOnServer(s -> {
					ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
					ShipAttachment attachment = ShipAttachable.of(player);
					if (attachment == null) {
						return "non attaché côté serveur";
					}
					ShipEntity ship = ShipManager.get(player.level()).byId(attachment.shipId);
					Vec3 expected = AttachFrames.worldPosition(ship.getTransform(), attachment.feet, player.getEyeHeight());
					double gap = player.position().distanceTo(expected);
					return gap > 1.0e-6 ? "position monde à " + gap + " de T(pieds)" : null;
				});
				if (serverState != null) {
					throw new AssertionError("Restauration : " + serverState);
				}
				if (clientFeet.distanceTo(feetBefore) > 0.01) {
					throw new AssertionError("Restauré en " + clientFeet + " au lieu de " + feetBefore + " (repère local)");
				}
				SpaceCraft.LOGGER.info("[ShipReconnectTest] restauré au point local {} (avant : {})", clientFeet, feetBefore);
				Shots.take(context, "reconnexion_02_apres");
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}
}
