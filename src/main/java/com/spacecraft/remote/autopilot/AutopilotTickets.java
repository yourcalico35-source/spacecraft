package com.spacecraft.remote.autopilot;

import com.spacecraft.logic.GridAgent;
import com.spacecraft.remote.RemoteSettings;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.control.ShipControlState;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * Chunks d'un drone sous pilote automatique (REMOTE_CONTROL_DESIGN, lot 5, étape 8 ; décision Q1) : il les garde, comme un vaisseau
 * occupé, tant que son pilote automatique est engagé (pas amarré) et qu'un joueur de son équipage connecté, pas spectateur, est dans
 * son niveau à {@code remote.autopilot_keep_range} m au plus ({@link RemoteSettings#AUTOPILOT_KEEP_RANGE}). En multijoueur
 * ({@link GridAgent#ownerRequired}), un drone sans propriétaire ne les garde jamais ; en solo, le joueur suffit. Sinon le vaisseau
 * les rend après le délai d'un vaisseau inoccupé et se décharge, pilote automatique sauvegardé engagé : il repart à son retour.
 *
 * <p>Calculé toutes les {@value #INTERVAL_TICKS} ticks, valeur en cache dans l'état de pilotage du vaisseau.
 */
public final class AutopilotTickets {
	/** Intervalle de recalcul (ticks). */
	public static final int INTERVAL_TICKS = 20;

	private AutopilotTickets() {
	}

	/** Le vaisseau garde-t-il ses chunks pour son pilote automatique à ce tick ? */
	public static boolean retains(ShipEntity ship, long gameTime) {
		ShipControlState control = ship.control();
		if (!control.autopilotEngaged() || AutopilotController.docked(ship)) {
			return false;
		}
		long last = control.autopilotRetainsTick();
		if (last != Long.MIN_VALUE && gameTime >= last && gameTime - last < INTERVAL_TICKS) {
			return control.autopilotRetains();
		}
		long start = System.nanoTime();
		boolean retains = ship.level() instanceof ServerLevel level && crewNearby(level, ship);
		control.setAutopilotRetains(retains, gameTime);
		AutopilotController.addSpent(System.nanoTime() - start);
		return retains;
	}

	/** Un joueur de l'équipage du drone, connecté, dans son niveau et à portée ? */
	private static boolean crewNearby(ServerLevel level, ShipEntity ship) {
		boolean ownerless = ship.owner() == null;
		if (ownerless && GridAgent.ownerRequired(level.getServer())) {
			return false;
		}
		double range = RemoteSettings.AUTOPILOT_KEEP_RANGE.get();
		double rangeSqr = range * range;
		for (ServerPlayer player : level.players()) {
			// Un spectateur ne garde pas les chunks (revue du lot 5, M-6).
			if (player.hasDisconnected() || player.isSpectator() || player.distanceToSqr(ship.getX(), ship.getY(), ship.getZ()) > rangeSqr) {
				continue;
			}
			if (ownerless || ShipOwnership.isCrew(player, ship)) {
				return true;
			}
		}
		return false;
	}
}
