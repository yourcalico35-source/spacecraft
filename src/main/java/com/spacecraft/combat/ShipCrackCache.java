package com.spacecraft.combat;

import com.spacecraft.network.payload.ShipBreakProgressPayload;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.minecraft.core.BlockPos;

/**
 * Fissures des blocs de vaisseau connues d'un client ({@link ShipBreakProgressPayload}), sans dépendance au client (tests JUnit). Deux
 * sortes, selon l'identifiant du casseur porté par le paquet (revue du chantier vanilla-armor, I1) :
 * <ul>
 *   <li><b>Usure</b> (identifiant négatif : {@link VanillaWear#crackId}, armes, flammes, chocs) : indexée par vaisseau puis par bloc
 *       local, que le paquet porte aussi ; deux identifiants qui se rencontrent ne mêlent donc jamais deux blocs. L'usure de bord ne se
 *       répare jamais et sa fissure ne s'efface qu'au remplacement du bloc : au plus {@code maxPerShip} fissures par vaisseau, les plus
 *       usées gardées (une nouvelle, plus usée que la moins usée gardée, prend sa place ; sinon elle est ignorée).</li>
 *   <li><b>Casse en cours d'un autre joueur</b> (identifiant ≥ 0 : son entité) : une par joueur, comme vanilla, hors plafond.</li>
 * </ul>
 * Pas thread-safe : thread du client.
 */
public final class ShipCrackCache {
	/** Fissures d'usure gardées au plus par vaisseau, celles qu'envoie le serveur au début du suivi ({@link WeaponSettings#maxCracksSentPerShip}). */
	public static final int DEFAULT_MAX_PER_SHIP = 256;

	@FunctionalInterface
	public interface Visitor {
		void accept(BlockPos local, int stage);
	}

	private record Breaking(int shipId, BlockPos local, int stage) {
	}

	private final int maxPerShip;
	/** Vaisseau → bloc local ({@link BlockPos#asLong}) → étape. */
	private final Int2ObjectMap<Long2IntOpenHashMap> wear = new Int2ObjectOpenHashMap<>();
	/** Joueur (identifiant d'entité) → sa casse en cours. */
	private final Int2ObjectMap<Breaking> breaking = new Int2ObjectOpenHashMap<>();

	public ShipCrackCache(int maxPerShip) {
		this.maxPerShip = Math.max(1, maxPerShip);
	}

	/** Paquet reçu : étape {@code stage} (−1 : effacée) du bloc {@code local} du vaisseau {@code shipId}, par {@code breakerId}. */
	public void accept(int shipId, int breakerId, BlockPos local, int stage) {
		if (breakerId >= 0) {
			if (stage < 0) {
				breaking.remove(breakerId);
			} else {
				breaking.put(breakerId, new Breaking(shipId, local.immutable(), stage));
			}
			return;
		}
		long key = local.asLong();
		Long2IntOpenHashMap cracks = wear.get(shipId);
		if (stage < 0) {
			if (cracks != null && cracks.containsKey(key)) {
				cracks.remove(key);
				if (cracks.isEmpty()) {
					wear.remove(shipId);
				}
			}
			return;
		}
		if (cracks == null) {
			cracks = new Long2IntOpenHashMap();
			wear.put(shipId, cracks);
		}
		if (!cracks.containsKey(key) && cracks.size() >= maxPerShip) {
			// Plein : la moins usée cède sa place à une plus usée (un parcours, seulement à ce moment-là).
			long weakest = 0L;
			int weakestStage = Integer.MAX_VALUE;
			for (ObjectIterator<Long2IntMap.Entry> it = cracks.long2IntEntrySet().fastIterator(); it.hasNext(); ) {
				Long2IntMap.Entry entry = it.next();
				if (entry.getIntValue() < weakestStage) {
					weakestStage = entry.getIntValue();
					weakest = entry.getLongKey();
				}
			}
			if (stage <= weakestStage) {
				return;
			}
			cracks.remove(weakest);
		}
		cracks.put(key, stage);
	}

	/** Vaisseau déchargé chez le client : toutes ses fissures oubliées (le serveur les renvoie au prochain suivi). */
	public void forgetShip(int shipId) {
		wear.remove(shipId);
		breaking.values().removeIf(crack -> crack.shipId() == shipId);
	}

	public void clear() {
		wear.clear();
		breaking.clear();
	}

	/** Vaisseaux qui ont au moins une fissure. */
	public IntSet ships() {
		IntSet ships = new IntOpenHashSet(wear.keySet());
		for (Breaking crack : breaking.values()) {
			ships.add(crack.shipId());
		}
		return ships;
	}

	/** Fissures du vaisseau {@code shipId} : usure puis casses des joueurs ({@code local} mutable, à copier pour le garder). */
	public void forEach(int shipId, Visitor visitor) {
		Long2IntOpenHashMap cracks = wear.get(shipId);
		if (cracks != null) {
			BlockPos.MutableBlockPos local = new BlockPos.MutableBlockPos();
			for (ObjectIterator<Long2IntMap.Entry> it = cracks.long2IntEntrySet().fastIterator(); it.hasNext(); ) {
				Long2IntMap.Entry entry = it.next();
				visitor.accept(local.set(entry.getLongKey()), entry.getIntValue());
			}
		}
		for (Breaking crack : breaking.values()) {
			if (crack.shipId() == shipId) {
				visitor.accept(crack.local(), crack.stage());
			}
		}
	}

	/** Fissures du vaisseau {@code shipId}. */
	public int count(int shipId) {
		Long2IntOpenHashMap cracks = wear.get(shipId);
		int count = cracks == null ? 0 : cracks.size();
		for (Breaking crack : breaking.values()) {
			count += crack.shipId() == shipId ? 1 : 0;
		}
		return count;
	}

	/** Toutes les fissures gardées. */
	public int size() {
		int size = breaking.size();
		for (Long2IntOpenHashMap cracks : wear.values()) {
			size += cracks.size();
		}
		return size;
	}
}
