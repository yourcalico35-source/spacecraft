package com.spacecraft.logic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.jspecify.annotations.Nullable;

/**
 * Registre des actions de blocs (P9_DESIGN §4.3), par type de block entity :
 * <ul>
 *   <li>actions communes ({@link #registerCommon} : {@code onoff}, {@code on}, {@code off}), valables pour tout type
 *       qui n'en est pas exclu ({@link #excludeOnOff} : le cargo n'a pas de marche/arrêt) ;</li>
 *   <li>actions propres à un type ({@link #register}), qui remplacent une commune de même identifiant.</li>
 * </ul>
 * Une action peut être réservée aux joueurs ({@link #markPlayerOnly}) : déclarée comme les autres (terminal, barre d'outils,
 * panneau de boutons), mais refusée à un programme, par une erreur d'exécution.
 * Enregistrement à l'initialisation des mods (lots L1 à L6 : chacun ajoute ses types) ; lecture sur les fils du serveur
 * et du client (éditeur d'actions).
 */
public final class BlockActions {
	private static final List<ActionDef> COMMON = new CopyOnWriteArrayList<>();
	private static final Map<BlockEntityType<?>, List<ActionDef>> SPECIFIC = new ConcurrentHashMap<>();
	private static final Set<BlockEntityType<?>> NO_ON_OFF = ConcurrentHashMap.newKeySet();
	private static final Map<BlockEntityType<?>, Set<String>> PLAYER_ONLY = new ConcurrentHashMap<>();

	private BlockActions() {
	}

	/** Action commune à tous les types (sauf exclus) ; un identifiant déjà commun est remplacé. */
	public static void registerCommon(ActionDef def) {
		COMMON.removeIf(existing -> existing.id().equals(def.id()));
		COMMON.add(def);
	}

	/** Actions propres à un type, ajoutées à celles déjà enregistrées (un identifiant déjà présent est remplacé). */
	public static void register(BlockEntityType<?> type, List<ActionDef> defs) {
		SPECIFIC.compute(type, (key, existing) -> {
			Map<String, ActionDef> merged = new LinkedHashMap<>();
			if (existing != null) {
				existing.forEach(def -> merged.put(def.id(), def));
			}
			defs.forEach(def -> merged.put(def.id(), def));
			return List.copyOf(merged.values());
		});
	}

	/** Le type n'a pas de marche/arrêt : ni actions communes, ni réglage {@code enabled} (cargo). */
	public static void excludeOnOff(BlockEntityType<?> type) {
		NO_ON_OFF.add(type);
	}

	/** Le type a-t-il une marche/arrêt (et donc les actions communes) ? */
	public static boolean hasOnOff(BlockEntityType<?> type) {
		return !NO_ON_OFF.contains(type);
	}

	/** Actions déclarées par un type : communes (s'il en a), puis propres, sans doublon d'identifiant. */
	public static List<ActionDef> of(BlockEntityType<?> type) {
		List<ActionDef> specific = SPECIFIC.getOrDefault(type, List.of());
		if (!hasOnOff(type)) {
			return specific;
		}
		Map<String, ActionDef> merged = new LinkedHashMap<>();
		COMMON.forEach(def -> merged.put(def.id(), def));
		specific.forEach(def -> merged.put(def.id(), def));
		return new ArrayList<>(merged.values());
	}

	/** Action {@code id} déclarée par ce type, ou null. */
	public static @Nullable ActionDef find(BlockEntityType<?> type, String id) {
		for (ActionDef def : SPECIFIC.getOrDefault(type, List.of())) {
			if (def.id().equals(id)) {
				return def;
			}
		}
		if (hasOnOff(type)) {
			for (ActionDef def : COMMON) {
				if (def.id().equals(id)) {
					return def;
				}
			}
		}
		return null;
	}

	/** L'action {@code id} de ce type est réservée aux joueurs : un programme ne peut pas la lancer. */
	public static void markPlayerOnly(BlockEntityType<?> type, String id) {
		PLAYER_ONLY.computeIfAbsent(type, key -> ConcurrentHashMap.newKeySet()).add(id);
	}

	/** L'action {@code id} de ce type est-elle réservée aux joueurs (un programme ne peut pas la lancer) ? */
	public static boolean isPlayerOnly(BlockEntityType<?> type, String id) {
		Set<String> ids = PLAYER_ONLY.get(type);
		return ids != null && ids.contains(id);
	}

	/** Oublie tout (tests JUnit). */
	static void clearForTests() {
		COMMON.clear();
		SPECIFIC.clear();
		NO_ON_OFF.clear();
		PLAYER_ONLY.clear();
	}
}
