package com.spacecraft.space.orbit;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.SharedTickets;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * Ticket de préchargement de la destination d'une transition orbitale ({@code spacecraft:orbit_preload}, chargement seul,
 * sans simulation) : posé à l'approche du seuil, déplacé avec la destination prévue, renouvelé tant qu'il sert, rendu en
 * quittant l'approche ou quelques ticks après le passage. Il expire de lui-même ({@value #TIMEOUT_TICKS} ticks) si son
 * propriétaire disparaît sans le rendre. Partagé par {@link SharedTickets} (même ticket vanilla pour deux vaisseaux).
 */
public final class OrbitPreload {
	private static final long TIMEOUT_TICKS = 100L;
	private static final int REFRESH_INTERVAL = 20;

	public static final TicketType TICKET = Registry.register(BuiltInRegistries.TICKET_TYPE, SpaceCraft.id("orbit_preload"),
		new TicketType(TIMEOUT_TICKS, TicketType.FLAG_LOADING));

	private @Nullable ServerLevel level;
	private @Nullable ChunkPos chunk;
	private int radius;
	private long lastRefresh;

	/** Force l'enregistrement du type de ticket (initialisation du mod). */
	public static void initialize() {
	}

	/** Pose, déplace ou renouvelle le ticket : chunk {@code center} de {@code level}, rayon {@code radius} chunks. */
	public void update(ServerLevel level, ChunkPos center, int radius, long gameTime) {
		if (this.level != level || !center.equals(chunk) || radius != this.radius) {
			// Le nouveau d'abord : les chunks communs ne sont jamais libérés.
			SharedTickets.acquire(level, TICKET, center, radius);
			release();
			this.level = level;
			this.chunk = center;
			this.radius = radius;
			lastRefresh = gameTime;
		} else if (gameTime - lastRefresh >= REFRESH_INTERVAL) {
			SharedTickets.refresh(level, TICKET, center, radius);
			lastRefresh = gameTime;
		}
	}

	public void release() {
		if (level != null && chunk != null) {
			SharedTickets.release(level, TICKET, chunk, radius);
		}
		level = null;
		chunk = null;
		radius = 0;
	}

	public boolean isHeld() {
		return chunk != null;
	}

	/** Chunk et rayon retenus (tests, débogage). */
	public @Nullable ChunkPos chunk() {
		return chunk;
	}

	public int radius() {
		return radius;
	}
}
