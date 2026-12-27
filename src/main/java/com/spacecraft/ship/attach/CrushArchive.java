package com.spacecraft.ship.attach;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.function.ToIntFunction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Mémoires de l'écrasement des joueurs partis (dixième passage, B-1) : gardées par joueur et par vaisseau (UUID : l'identifiant
 * d'entité change au rechargement), {@link AttachSettings#hullCrushMemoryTicks} ticks serveur au plus, {@link #MAX_PLAYERS} joueurs au
 * plus (le plus ancien départ cède), et rendues à la vue du joueur revenu dans le même niveau ({@link HullGuard#view}). Une mémoire
 * perdue (expirée, table pleine, vaisseau jamais rechargé) laisse le joueur coincé : sans mémoire, un recouvrement est d'arrivée
 * inconnue ({@link HullPath.Crush#UNKNOWN}), jamais libre au travers des formes recoupées, hormis celles des cases changées avec
 * preuve (porte, trappe refermée, bloc posé : règle vanilla, onzième passage, B-10.1). Ses cases levées sont gardées avec elle.
 */
final class CrushArchive {
	/** Joueurs partis gardés au plus. */
	static final int MAX_PLAYERS = 1024;

	record Entry(UUID ship, boolean mount, HullPath.Crush memory) {
	}

	/** Départ gardé (identité : une entrée réécrite est une autre instance ; tests). */
	record Saved(ResourceKey<Level> level, long tick, List<Entry> entries) {
	}

	/** Ordre des départs : le plus ancien cède quand la table est pleine. */
	private static final Map<UUID, Saved> SAVED = new LinkedHashMap<>();

	private CrushArchive() {
	}

	/** Départ du joueur : les mémoires de sa vue {@code view} sont gardées (aucune : rien n'est gardé, une ancienne est oubliée). */
	static void save(ServerPlayer player, HullView view) {
		ServerLevel level = player.level();
		ShipManager ships = ShipManager.get(level);
		save(player.getUUID(), level.dimension(), level.getServer().getTickCount(), view.level == level, view, id -> {
			ShipEntity ship = ships.byId(id);
			return ship == null || ship.isRemoved() ? null : ship.getUUID();
		});
	}

	/**
	 * Comme {@link #save(ServerPlayer, HullView)}, pour le joueur {@code player} parti du niveau {@code level} au tick serveur
	 * {@code tick} ; {@code inLevel} : sa vue est de ce niveau ; {@code shipUuid} : UUID du vaisseau d'identifiant donné, null s'il
	 * n'est plus là (tests).
	 */
	static void save(UUID player, ResourceKey<Level> level, long tick, boolean inLevel, HullView view, IntFunction<@Nullable UUID> shipUuid) {
		prune(tick);
		SAVED.remove(player);
		if (view.crushSize == 0 || !inLevel) {
			return;
		}
		List<Entry> entries = new ArrayList<>(view.crushSize);
		for (int i = 0; i < view.crushSize; i++) {
			int key = view.crushKeys[i];
			UUID ship = shipUuid.apply(key >= 0 ? key : ~key);
			if (ship == null || view.crushes[i].kind() == HullPath.Crush.NONE) {
				continue;
			}
			HullPath.Crush copy = new HullPath.Crush();
			copy.set(view.crushes[i]);
			entries.add(new Entry(ship, key < 0, copy));
		}
		if (entries.isEmpty()) {
			return;
		}
		if (SAVED.size() >= MAX_PLAYERS) {
			Iterator<UUID> oldest = SAVED.keySet().iterator();
			oldest.next();
			oldest.remove();
		}
		SAVED.put(player, new Saved(level, tick, List.copyOf(entries)));
	}

	/** Le joueur parti était-il écrasé par un vaisseau arrivé sur lui, mémoire pas encore rendue ? */
	static boolean arrived(UUID player) {
		Saved saved = SAVED.get(player);
		return saved != null && saved.entries().stream().anyMatch(entry -> entry.memory().kind() == HullPath.Crush.ARRIVED);
	}

	/**
	 * Mémoires gardées pour ce joueur rendues à sa vue {@code view} (une mémoire déjà tenue pour le vaisseau l'emporte) ; vrai s'il en
	 * reste à rendre plus tard (vaisseau pas encore chargé). Expirées ou d'un autre niveau : oubliées. L'entrée n'est réécrite que si
	 * des mémoires ont été rendues (onzième passage, M-10.5 : rien n'est alloué quand aucun vaisseau n'est encore chargé).
	 */
	static boolean restore(ServerPlayer player, HullView view) {
		ServerLevel level = player.level();
		return restore(player.getUUID(), level.dimension(), level.getServer().getTickCount(), view, uuid -> {
			Entity entity = level.getEntity(uuid);
			return entity instanceof ShipEntity ship && !ship.isRemoved() ? ship.getId() : -1;
		});
	}

	/**
	 * Comme {@link #restore(ServerPlayer, HullView)}, pour le joueur {@code player} revenu dans le niveau {@code level} au tick serveur
	 * {@code tick} ; {@code shipIds} : identifiant du vaisseau d'UUID donné, −1 s'il n'est pas chargé (tests).
	 */
	static boolean restore(UUID player, ResourceKey<Level> level, long tick, HullView view, ToIntFunction<UUID> shipIds) {
		Saved saved = SAVED.get(player);
		if (saved == null) {
			return false;
		}
		if (tick - saved.tick() > AttachSettings.hullCrushMemoryTicks || saved.level() != level) {
			SAVED.remove(player);
			return false;
		}
		List<Entry> entries = saved.entries();
		List<Entry> left = null;
		for (int i = 0; i < entries.size(); i++) {
			Entry entry = entries.get(i);
			int id = shipIds.applyAsInt(entry.ship());
			if (id >= 0) {
				int key = entry.mount() ? ~id : id;
				if (!view.hasCrush(key)) {
					view.remember(key, entry.memory());
				}
				if (left == null) {
					left = new ArrayList<>(entries.subList(0, i));
				}
			} else if (left != null) {
				left.add(entry);
			}
		}
		if (left == null) {
			// Rien de rendu : l'entrée reste telle quelle.
			return true;
		}
		if (left.isEmpty()) {
			SAVED.remove(player);
			return false;
		}
		SAVED.put(player, new Saved(saved.level(), saved.tick(), List.copyOf(left)));
		return true;
	}

	/** Départ gardé pour le joueur {@code player}, null : aucun (tests : une entrée réécrite est une autre instance). */
	static @Nullable Saved saved(UUID player) {
		return SAVED.get(player);
	}

	/** Oublie les départs de plus de {@link AttachSettings#hullCrushMemoryTicks} ticks. */
	private static void prune(long tick) {
		SAVED.values().removeIf(saved -> tick - saved.tick() > AttachSettings.hullCrushMemoryTicks);
	}

	/** Joueurs partis dont des mémoires sont gardées (mesures, tests). */
	static int size() {
		return SAVED.size();
	}

	/** Arrêt du serveur : rien ne passe d'un monde à l'autre. */
	static void clear() {
		SAVED.clear();
	}
}
