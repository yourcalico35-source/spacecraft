package com.spacecraft.ship;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/**
 * Tickets de chunks vanilla partagés entre plusieurs propriétaires (vaisseaux, préchargement orbital), thread serveur.
 *
 * <p>{@code TicketStorage} dédoublonne les tickets par (type, niveau de ticket, donc rayon) : deux propriétaires du même
 * ticket au même chunk partagent le même ticket vanilla, et le retrait par l'un le retirerait pour l'autre. Un compteur
 * de références par (niveau, type, chunk, rayon) ne le retire qu'au départ du dernier.
 */
public final class SharedTickets {
	/** Références par niveau : (type, chunk, rayon) → nombre de propriétaires. */
	private static final Map<ServerLevel, Object2IntOpenHashMap<Share>> SHARES = new IdentityHashMap<>();

	private record Share(TicketType type, long chunk, int radius) {
	}

	private SharedTickets() {
	}

	/**
	 * Oublie les références à l'arrêt du serveur et au déchargement d'un niveau (les tickets vanilla disparaissent avec
	 * eux) : un niveau déchargé n'est plus retenu par la table.
	 */
	public static void initialize() {
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> SHARES.clear());
		ServerLevelEvents.UNLOAD.register((server, level) -> SHARES.remove(level));
	}

	/** Nombre de niveaux suivis (tests, débogage). */
	public static int trackedLevels() {
		return SHARES.size();
	}

	/** Prend une référence et pose (ou renouvelle) le ticket vanilla. */
	public static void acquire(ServerLevel level, TicketType type, ChunkPos chunk, int radius) {
		SHARES.computeIfAbsent(level, key -> new Object2IntOpenHashMap<>()).addTo(new Share(type, chunk.pack(), radius), 1);
		// Ajout idempotent côté vanilla : un ticket identique existant voit seulement son minuteur remis à zéro.
		level.getChunkSource().addTicketWithRadius(type, chunk, radius);
	}

	/** Remet à zéro le minuteur du ticket (partagé ou non), ou le recrée s'il a expiré entre-temps. */
	public static void refresh(ServerLevel level, TicketType type, ChunkPos chunk, int radius) {
		level.getChunkSource().addTicketWithRadius(type, chunk, radius);
	}

	/** Rend une référence ; le ticket vanilla n'est retiré qu'au départ du dernier propriétaire. */
	public static void release(ServerLevel level, TicketType type, ChunkPos chunk, int radius) {
		Object2IntOpenHashMap<Share> shares = SHARES.get(level);
		Share share = new Share(type, chunk.pack(), radius);
		if (shares != null && shares.getInt(share) > 1) {
			shares.addTo(share, -1);
			return;
		}
		if (shares != null) {
			shares.removeInt(share);
			if (shares.isEmpty()) {
				SHARES.remove(level);
			}
		}
		level.getChunkSource().removeTicketWithRadius(type, chunk, radius);
	}

	/** Nombre de propriétaires de ce ticket (tests, débogage). */
	public static int holders(ServerLevel level, TicketType type, ChunkPos chunk, int radius) {
		Object2IntOpenHashMap<Share> shares = SHARES.get(level);
		return shares == null ? 0 : shares.getInt(new Share(type, chunk.pack(), radius));
	}
}
