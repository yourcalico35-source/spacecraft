package com.spacecraft.ship.attach;

import com.spacecraft.ship.Occupancy;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * Vaisseaux qui portent au moins un joueur attaché, par niveau (audit de sécurité du 2026-12-05, 5.H1) :
 * {@link ServerShipAttachments#hasAttached} parcourait tous les joueurs du niveau pour chaque vaisseau, à chaque tick (N × P). Un
 * instantané (identifiants des vaisseaux des joueurs attachés du niveau) est refait au plus une fois par tick, et aussitôt que
 * l'occupation change ({@link Occupancy} : attache, détache, joueur qui arrive ou part) ou que le nombre de joueurs du niveau
 * change : la réponse est celle du parcours, à tout moment. Thread du serveur.
 */
public final class AttachedShips {
	/** Instantané d'un niveau. */
	private static final class Snapshot {
		final IntOpenHashSet ships = new IntOpenHashSet();
		long version = -1L;
		long gameTime = Long.MIN_VALUE;
		int players = -1;
	}

	/** Clés faibles : un niveau déchargé n'est pas retenu (identité, pas d'equals). */
	private static final Map<ServerLevel, Snapshot> SNAPSHOTS = new WeakHashMap<>();
	/** Instantanés refaits depuis le démarrage (tests). */
	private static long rebuilds;

	private AttachedShips() {
	}

	/** Un joueur du niveau est-il attaché au vaisseau d'identifiant {@code shipId} ? */
	public static boolean hasAttached(ServerLevel level, int shipId) {
		Snapshot snapshot = SNAPSHOTS.computeIfAbsent(level, key -> new Snapshot());
		long version = Occupancy.version();
		long gameTime = level.getGameTime();
		int players = level.players().size();
		if (snapshot.version != version || snapshot.gameTime != gameTime || snapshot.players != players) {
			snapshot.ships.clear();
			for (ServerPlayer player : level.players()) {
				ShipAttachment attachment = ShipAttachable.of(player);
				if (attachment != null) {
					snapshot.ships.add(attachment.shipId);
				}
			}
			snapshot.version = version;
			snapshot.gameTime = gameTime;
			snapshot.players = players;
			rebuilds++;
		}
		return snapshot.ships.contains(shipId);
	}

	/** Instantanés refaits depuis le démarrage (tests : au plus un par tick sans changement). */
	public static long rebuilds() {
		return rebuilds;
	}
}
