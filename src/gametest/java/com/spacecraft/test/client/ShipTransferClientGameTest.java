package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Transfert à pied d'un vaisseau à un autre : deux ponts accolés mais assemblés séparément (deux vaisseaux), gravité des
 * vaisseaux coupée. Le joueur marche du premier au second sans jamais être détaché ; à l'arrivée, il est attaché au
 * second côté client et côté serveur.
 */
public class ShipTransferClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -56;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			ShipSettings.gravityEnabled = false;
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamemode survival @a");
			// Vaisseau A (armure légère), assemblé seul ; puis vaisseau B (armure lourde) accolé à l'est.
			server.runCommand("fill -2 " + FLOOR_Y + " -2 2 " + FLOOR_Y + " 2 spacecraft:light_armor_block");
			context.waitTicks(2);
			server.runCommand("spacecraft ship assemble 0 " + FLOOR_Y + " 0");
			context.waitTicks(2);
			server.runCommand("fill 3 " + FLOOR_Y + " -2 7 " + FLOOR_Y + " 2 spacecraft:heavy_armor_block");
			context.waitTicks(2);
			server.runCommand("spacecraft ship assemble 5 " + FLOOR_Y + " 0");
			context.waitTicks(5);
			int ships = server.computeOnServer(s -> ShipManager.get(s.overworld()).size());
			if (ships != 2) {
				throw new AssertionError("Deux vaisseaux attendus, " + ships + " trouvés");
			}
			// Sur A, regard vers l'est (vers B).
			server.runCommand("tp @a 0.5 " + (FLOOR_Y + 1) + " 0.5 -90 35");
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();
			int shipA = attachedShip(context);
			if (shipA < 0) {
				throw new AssertionError("Joueur non attaché au vaisseau A");
			}
			Shots.take(context, "transfert_01_sur_A");
			context.getInput().holdKey(options -> options.keyUp);
			int lastShip = shipA;
			for (int tick = 0; tick < 20; tick++) {
				context.waitTick();
				int current = attachedShip(context);
				if (current < 0) {
					context.getInput().releaseKey(options -> options.keyUp);
					throw new AssertionError("Joueur détaché pendant le passage de A à B (tick " + tick + ")");
				}
				lastShip = current;
			}
			context.getInput().releaseKey(options -> options.keyUp);
			context.waitTicks(10);
			int finalShip = lastShip;
			int serverShip = server.computeOnServer(s -> {
				ShipAttachment attachment = ShipAttachable.of(s.getPlayerList().getPlayers().getFirst());
				return attachment == null ? -1 : attachment.shipId;
			});
			if (finalShip == shipA || serverShip != finalShip) {
				throw new AssertionError("Transfert vers B : client sur " + finalShip + " (A = " + shipA + "), serveur sur " + serverShip);
			}
			SpaceCraft.LOGGER.info("[ShipTransferTest] transféré du vaisseau {} au vaisseau {} sans détachement", shipA, finalShip);
			Shots.take(context, "transfert_02_sur_B");
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	/** Vaisseau porteur du joueur local (client), ou −1. */
	private static int attachedShip(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = ClientAttachment.shipOf(minecraft.player);
			return ship == null ? -1 : ship.getId();
		});
	}
}
