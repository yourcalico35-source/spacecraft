package com.spacecraft.remote.camera;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.SharedTickets;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Ticket de chargement autour d'une caméra liée regardée (REMOTE_CONTROL_DESIGN, complément D13 §3), type {@code spacecraft:camera_view}
 * ({@link #TICKET}) : chargement seul, sans simulation (ni mobs, ni machines, ni vaisseaux inoccupés n'y tiquent : une caméra n'est
 * jamais un chargeur de chunks ni une ferme à distance), délai de {@value #TIMEOUT_TICKS} ticks, renouvelé par {@code CameraViews}
 * toutes les {@value #REFRESH_TICKS} ticks, déplacé si la caméra change de chunk (vaisseau en mouvement), rendu à la fin de la vue.
 * Rayon : {@link #radius} ({@code cameras.linked_view_radius} borné par la distance de vue du serveur). Partagé par
 * {@link SharedTickets} : deux joueurs qui regardent la même caméra tiennent le même ticket.
 *
 * @param level  niveau du ticket
 * @param chunk  chunk de l'œil de la caméra
 * @param radius rayon (chunks)
 */
public record CameraViewTicket(ServerLevel level, ChunkPos chunk, int radius) {
	/** Délai d'expiration du ticket sans renouvellement (ticks). */
	public static final long TIMEOUT_TICKS = 60L;
	/** Intervalle de renouvellement (ticks). */
	public static final int REFRESH_TICKS = 20;

	/** Chargement seul, sans simulation ni persistance. */
	public static final TicketType TICKET = Registry.register(BuiltInRegistries.TICKET_TYPE, SpaceCraft.id("camera_view"),
		new TicketType(TIMEOUT_TICKS, TicketType.FLAG_LOADING));

	/** Classe chargée au démarrage du mod (type de ticket enregistré avant le gel des registres). */
	public static void initialize() {
	}

	/** Rayon du ticket dans {@code level} : min(distance de vue du serveur, {@code cameras.linked_view_radius}). */
	public static int radius(ServerLevel level) {
		return CameraLinkRules.ticketRadius(level.getServer().getPlayerList().getViewDistance(), CameraSettings.linkedViewRadius());
	}

	/** Prend le ticket au chunk de l'œil {@code eye} (rayon {@link #radius}) ; null si les vues liées sont coupées (rayon 0). */
	public static @Nullable CameraViewTicket acquire(ServerLevel level, Vec3 eye) {
		int radius = radius(level);
		if (radius <= 0) {
			return null;
		}
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(eye));
		SharedTickets.acquire(level, TICKET, chunk, radius);
		return new CameraViewTicket(level, chunk, radius);
	}

	/** Renouvelle le ticket (minuteur remis à zéro). */
	public void refresh() {
		SharedTickets.refresh(level, TICKET, chunk, radius);
	}

	/** Rend le ticket. */
	public void release() {
		SharedTickets.release(level, TICKET, chunk, radius);
	}
}
