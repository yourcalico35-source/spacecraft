package com.spacecraft.client.render.ship;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;

/**
 * Maillages mis de côté par UUID de vaisseau (P6B_DESIGN §3.6, D6), thread de rendu. Au changement de dimension, le niveau
 * client est remplacé et l'entité du vaisseau recréée : sans ce cache, tout le maillage serait reconstruit sous budget,
 * d'où un clignotement. La nouvelle instance reprend les sections dont le contenu n'a pas changé ({@link ShipMesh#adopt}).
 *
 * <p>Bornes : {@value #MAX_ENTRIES} entrées (la plus ancienne sort), durée de vie {@value #LIFETIME_MILLIS} ms, vidé à la
 * déconnexion. La mise de côté est idempotente : elle est appelée par le retrait de l'entité et par {@code ENTITY_UNLOAD},
 * dont l'ordre n'est pas garanti.
 */
public final class ShipMeshCache {
	private static final int MAX_ENTRIES = 4;
	private static final long LIFETIME_MILLIS = 15_000L;

	private record Entry(ShipMesh mesh, ShipBlockStorage storage, BlockPos seedOrigin, long expiresAt) {
	}

	private static final Map<UUID, Entry> ENTRIES = new LinkedHashMap<>();
	/** Compteurs (tests) : maillages repris, sections réutilisées au dernier passage. */
	public static int hits;
	public static int lastReusedSections;
	public static int lastTotalSections;

	private ShipMeshCache() {
	}

	/** Met de côté le maillage d'un vaisseau qui disparaît du niveau client (sans effet s'il est vide). */
	public static void setAside(ShipEntity ship, ShipMesh mesh) {
		if (mesh.isEmpty()) {
			return;
		}
		purge();
		ENTRIES.remove(ship.getUUID());
		ENTRIES.put(ship.getUUID(), new Entry(mesh, ship.getStorage(), ship.getSeedOrigin(), System.currentTimeMillis() + LIFETIME_MILLIS));
		while (ENTRIES.size() > MAX_ENTRIES) {
			Iterator<UUID> oldest = ENTRIES.keySet().iterator();
			oldest.next();
			oldest.remove();
		}
	}

	/**
	 * Contenu complet reçu pour {@code ship} : si un maillage de la même instance logique (UUID, graine des modèles) a été
	 * mis de côté, {@code mesh} le reprend. Faux sinon (tout reconstruire).
	 */
	public static boolean adopt(ShipEntity ship, ShipMesh mesh) {
		purge();
		Entry entry = ENTRIES.remove(ship.getUUID());
		if (entry == null || !entry.seedOrigin.equals(ship.getSeedOrigin()) || entry.mesh == mesh) {
			return false;
		}
		lastReusedSections = mesh.adopt(entry.mesh, entry.storage, ship.getStorage());
		lastTotalSections = ship.getStorage().sectionKeys().size();
		hits++;
		return true;
	}

	public static void clear() {
		ENTRIES.clear();
	}

	public static int size() {
		return ENTRIES.size();
	}

	private static void purge() {
		long now = System.currentTimeMillis();
		ENTRIES.values().removeIf(entry -> entry.expiresAt < now);
	}
}
