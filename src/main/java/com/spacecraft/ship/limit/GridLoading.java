package com.spacecraft.ship.limit;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.SharedTickets;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Chunks chargés le temps de retrouver une grille à supprimer ({@link GridDeletion}) : ticket {@code spacecraft:grid_deletion} de
 * chargement seul (ni simulation, ni persistance), rayon 0, {@value #MAX_CHUNKS} chunks au plus. Un chunk n'est demandé que s'il est
 * déjà écrit en entier sur le disque (son statut y est lu, hors du fil du serveur) : rien n'est généré pour une grille introuvable. Un
 * chunk que rien ne permet de lire (absent, abîmé, erreur du disque) n'est jamais tenu pour vide : {@link #unreadable}.
 * Tout est rendu par {@link #release} ; un ticket oublié expire de lui-même. Fil du serveur.
 */
final class GridLoading {
	/** Durée d'un ticket sans renouvellement (ticks). */
	static final int TICKET_TICKS = 100;
	/** Chunks tenus au plus par une demande. */
	static final int MAX_CHUNKS = 256;
	/** Attente entre deux lectures d'un chunk absent du disque : son écriture est peut-être en cours. */
	private static final int RETRY_TICKS = 20;
	private static final int REFRESH_INTERVAL = 20;

	static final TicketType TICKET = Registry.register(BuiltInRegistries.TICKET_TYPE, SpaceCraft.id("grid_deletion"),
		new TicketType(TICKET_TICKS, TicketType.FLAG_LOADING));

	/**
	 * Ce que le disque dit d'un chunk : entier ; jamais fini de générer (personne n'a pu y construire) ; ou rien de lisible, une lecture
	 * ratée ne se distinguant pas d'un chunk qui n'y est pas.
	 */
	private enum Found {
		FULL, UNFINISHED, NOTHING
	}

	/** Lecture d'un chunk ; {@code misses} : lectures précédentes sans chunk entier. */
	private record Probe(CompletableFuture<Found> found, long tick, int misses) {
	}

	private final MinecraftServer server;
	private final Set<DeletionGroup.Place> held = new LinkedHashSet<>();
	private final Map<DeletionGroup.Place, Probe> probes = new HashMap<>();
	private final Set<DeletionGroup.Place> absent = new HashSet<>();
	private boolean unreadable;
	private boolean full;
	private long refreshed;

	/** Enregistre le type de ticket, avant que les registres ne soient figés. */
	static void initialize() {
		// Chargement de la classe.
	}

	GridLoading(MinecraftServer server) {
		this.server = server;
		this.refreshed = server.getTickCount();
	}

	/** Chunks jamais finis de générer, où aucune base ne continue (deux lectures à {@value #RETRY_TICKS} ticks d'écart). */
	Set<DeletionGroup.Place> absent() {
		return absent;
	}

	/** Un des chunks demandés n'a pas pu être lu (deux lectures) : on ne sait pas ce qu'il contient, la grille est introuvable. */
	boolean unreadable() {
		return unreadable;
	}

	/** Il aurait fallu plus de {@value #MAX_CHUNKS} chunks. */
	boolean tooMany() {
		return full;
	}

	/** Demande ces chunks, à répéter à chaque tick : chacun est lu, puis chargé s'il existe. */
	void want(Collection<DeletionGroup.Place> places) {
		long now = server.getTickCount();
		for (DeletionGroup.Place place : places) {
			ServerLevel level = server.getLevel(place.dimension());
			if (level == null) {
				unreadable = true;
				continue;
			}
			if (held.contains(place) || absent.contains(place)) {
				continue;
			}
			Probe probe = probes.get(place);
			if (probe == null) {
				if (held.size() + probes.size() >= MAX_CHUNKS) {
					full = true;
					return;
				}
				probes.put(place, new Probe(find(level, place.chunk()), now, 0));
			} else if (probe.found().isDone()) {
				Found found = probe.found().join();
				if (found == Found.FULL) {
					probes.remove(place);
					held.add(place);
					SharedTickets.acquire(level, TICKET, ChunkPos.unpack(place.chunk()), 0);
				} else if (probe.misses() > 0) {
					probes.remove(place);
					if (found == Found.UNFINISHED) {
						absent.add(place);
					} else {
						unreadable = true;
					}
				} else if (now - probe.tick() >= RETRY_TICKS) {
					probes.put(place, new Probe(find(level, place.chunk()), now, probe.misses() + 1));
				}
			}
		}
		if (now - refreshed >= REFRESH_INTERVAL) {
			refreshed = now;
			for (DeletionGroup.Place place : held) {
				ServerLevel level = server.getLevel(place.dimension());
				if (level != null) {
					SharedTickets.refresh(level, TICKET, ChunkPos.unpack(place.chunk()), 0);
				}
			}
		}
	}

	/** Cherche un chunk : encore entier en mémoire, sinon d'après son statut sur le disque (lecture asynchrone, qui n'échoue jamais). */
	private static CompletableFuture<Found> find(ServerLevel level, long chunk) {
		if (level.getChunkSource().getChunkForLighting(ChunkPos.getX(chunk), ChunkPos.getZ(chunk)) instanceof ChunkAccess inMemory
			&& inMemory.getPersistedStatus() == ChunkStatus.FULL) {
			return CompletableFuture.completedFuture(Found.FULL);
		}
		CollectFields fields = new CollectFields(new FieldSelector(StringTag.TYPE, "Status"));
		return level.getChunkSource().chunkScanner().scanChunk(ChunkPos.unpack(chunk), fields).handle((nothing, error) -> {
			Optional<ChunkStatus> status = error == null && fields.getResult() instanceof CompoundTag tag ? tag.read("Status", ChunkStatus.CODEC)
				: Optional.empty();
			return status.map(read -> read == ChunkStatus.FULL ? Found.FULL : Found.UNFINISHED).orElse(Found.NOTHING);
		});
	}

	/** Rend tous les tickets. */
	void release() {
		for (DeletionGroup.Place place : held) {
			ServerLevel level = server.getLevel(place.dimension());
			if (level != null) {
				SharedTickets.release(level, TICKET, ChunkPos.unpack(place.chunk()), 0);
			}
		}
		held.clear();
		probes.clear();
	}
}
