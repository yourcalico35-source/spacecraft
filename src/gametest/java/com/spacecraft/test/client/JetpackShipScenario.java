package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.client.suit.FlightMotion;
import com.spacecraft.client.suit.JetpackPose;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Jetpack près et à bord d'un vaisseau en vol (P5, étape 4), commun au solo et au serveur dédié : un hangar 9×6×9
 * ouvert au sud, assemblé, gravité des vaisseaux coupée. Le joueur, en jetpack devant l'ouverture, entre lentement et
 * s'attache par la zone ; le vaisseau part à 10 m/s en tournant à 0,3 rad/s ; le joueur reste en vol stationnaire au
 * milieu du hangar (position locale stable à ±0,05 sur 200 ticks, amortisseurs relatifs au vaisseau) ; puis il sort à
 * reculons par l'ouverture : détaché, ses amortisseurs suivent le vaisseau (écart local de moins d'un bloc en 100 ticks).
 */
final class JetpackShipScenario {
	/** Plancher du hangar, au-dessus du sol plat (y = −61) : le vaisseau vole sans toucher le terrain. */
	private static final int FLOOR_Y = -50;

	private JetpackShipScenario() {
	}

	static void run(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, String shotPrefix) {
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try {
			buildHangar(server);
			context.waitTicks(3);
			server.runCommand("spacecraft ship assemble 0 " + FLOOR_Y + " 0");
			context.waitTicks(5);
			// Devant l'ouverture, à mi-hauteur, regard vers le fond du hangar (nord).
			server.runCommand(String.format(Locale.ROOT, "tp @a 0.5 %d 6.0 180 10", FLOOR_Y + 3));
			context.waitTicks(10);
			waitForChunks.run();
			JetpackClientGameTest.toggleJetpack(context, server, true);
			context.waitTicks(20);
			enter(context);
			Shots.take(context, shotPrefix + "_10_hangar");
			hoverAboardMovingShip(context, server, shotPrefix);
			leave(context, shotPrefix);
			context.runOnClient(minecraft -> {
				ShipEntity ship = nearestShip(minecraft.player);
				if (ship != null) {
					SpaceCraft.LOGGER.info("[JetpackTest] vaisseau final en {}", ship.position());
				}
			});
			server.runCommand("spacecraft ship stop nearest");
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	/** Plancher 9×9, murs de 5 blocs au nord, à l'est et à l'ouest, plafond : ouvert au sud (z = 4). */
	private static void buildHangar(TestServerContext server) {
		int top = FLOOR_Y + 6;
		server.runCommand(String.format(Locale.ROOT, "fill -4 %d -4 4 %d 4 spacecraft:heavy_armor_block", FLOOR_Y, FLOOR_Y));
		server.runCommand(String.format(Locale.ROOT, "fill -4 %d -4 4 %d 4 spacecraft:light_armor_block", top, top));
		server.runCommand(String.format(Locale.ROOT, "fill -4 %d -4 4 %d -4 spacecraft:light_armor_block", FLOOR_Y + 1, top - 1));
		server.runCommand(String.format(Locale.ROOT, "fill -4 %d -4 -4 %d 4 spacecraft:light_armor_block", FLOOR_Y + 1, top - 1));
		server.runCommand(String.format(Locale.ROOT, "fill 4 %d -4 4 %d 4 spacecraft:light_armor_block", FLOOR_Y + 1, top - 1));
		server.runCommand(String.format(Locale.ROOT, "setblock 0 %d -4 spacecraft:window_block", FLOOR_Y + 3));
	}

	/** Entrée lente par l'ouverture (sous 0,5 bloc/tick relatif) : attache par la zone, sans appui. */
	private static void enter(ClientGameTestContext context) {
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(3);
		context.getInput().releaseKey(options -> options.keyUp);
		context.waitFor(minecraft -> ShipAttachable.isAttached(minecraft.player), 100);
		context.waitTicks(30);
		ShipAttachment attachment = context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player));
		SpaceCraft.LOGGER.info("[JetpackTest] attaché au hangar en jetpack, pieds locaux {}, au sol {}", attachment.feet, attachment.onGround);
		if (attachment.onGround) {
			throw new AssertionError("Le joueur devait s'attacher en vol (zone), pas au sol");
		}
	}

	/**
	 * Le vaisseau avance et tourne ; le joueur en vol stationnaire ne bouge pas dans le repère du hangar. Son corps reste droit : la pose de
	 * vol suit la vitesse par rapport au vaisseau (SUIT_LOOK_DESIGN §5).
	 */
	private static void hoverAboardMovingShip(ClientGameTestContext context, TestServerContext server, String shotPrefix) {
		server.runCommand("spacecraft ship velocity nearest 10 0 0");
		server.runCommand("spacecraft ship spin nearest 0 0.3 0");
		context.waitTicks(20);
		Vec3 start = localFeet(context);
		double drift = 0.0;
		double lean = 0.0;
		for (int tick = 0; tick < 200; tick++) {
			context.waitTick();
			if (!context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player))) {
				throw new AssertionError("Détaché pendant le vol stationnaire au tick " + tick);
			}
			drift = Math.max(drift, localFeet(context).distanceTo(start));
			FlightMotion.Pose pose = context.computeOnClient(minecraft -> LevelRenderStates.create(minecraft, minecraft.player, 1.0F).getData(JetpackPose.KEY));
			if (pose == null) {
				throw new AssertionError("Pas de pose de vol à bord au tick " + tick);
			}
			lean = Math.max(lean, Math.max(Math.abs(pose.lean()), Math.abs(pose.bank())));
			if (tick == 100) {
				Shots.take(context, shotPrefix + "_11_hangar_en_vol");
			}
		}
		double throttle = context.computeOnClient(minecraft -> (double) ClientSuit.throttle());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[JetpackTest] vol stationnaire à bord : dérive locale max %.4f, poussée %.3f, inclinaison max %.3f°", drift,
			throttle, lean));
		if (lean > 1.0) {
			throw new AssertionError(String.format(Locale.ROOT, "Le corps penche de %.2f° avec le vaisseau", lean));
		}
		if (drift > 0.05) {
			throw new AssertionError(String.format(Locale.ROOT, "Vol stationnaire à bord instable : dérive locale %.4f", drift));
		}
	}

	/** Sortie à reculons par l'ouverture : détachement, puis amortisseurs relatifs au vaisseau. */
	private static void leave(ClientGameTestContext context, String shotPrefix) {
		context.getInput().holdKey(options -> options.keyDown);
		context.waitFor(minecraft -> !ShipAttachable.isAttached(minecraft.player), 100);
		context.waitTicks(4);
		context.getInput().releaseKey(options -> options.keyDown);
		context.waitTicks(10);
		Shots.take(context, shotPrefix + "_12_sortie");
		boolean relative = context.computeOnClient(minecraft -> ClientSuit.relativeDampeners());
		Vec3 start = shipLocal(context);
		context.waitTicks(100);
		Vec3 end = shipLocal(context);
		double gap = end.distanceTo(start);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[JetpackTest] sorti du hangar : amortisseurs relatifs %s, écart local %.3f en 100 ticks",
			relative, gap));
		Shots.take(context, shotPrefix + "_13_sortie_relatifs");
		if (!relative || gap > 1.0) {
			throw new AssertionError(String.format(Locale.ROOT, "Sortie du vaisseau : amortisseurs relatifs %s, écart %.3f", relative, gap));
		}
	}

	private static Vec3 localFeet(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player).feet);
	}

	/** Position du joueur dans le repère du vaisseau le plus proche (pose client courante). */
	private static Vec3 shipLocal(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = nearestShip(minecraft.player);
			if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state)) {
				throw new AssertionError("Vaisseau introuvable côté client");
			}
			return state.currentTransform().toLocal(minecraft.player.position());
		});
	}

	private static ShipEntity nearestShip(LocalPlayer player) {
		ShipEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (ShipEntity ship : ShipManager.get(player.level()).ships()) {
			double distance = ship.position().distanceToSqr(player.position());
			if (distance < bestDistance) {
				best = ship;
				bestDistance = distance;
			}
		}
		return best;
	}
}
