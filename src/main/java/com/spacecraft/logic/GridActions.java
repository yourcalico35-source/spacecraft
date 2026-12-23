package com.spacecraft.logic;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;

/**
 * Actions de grille (cible {@link ActionTarget.GridRef}, P9_DESIGN §4.3, §6.1) : elles portent sur la grille de la
 * source, pas sur un bloc ({@link ActionCall#target()} null). Au lot S : {@code dampeners_toggle} et {@code lock_toggle}
 * (touche P de P8), seulement à bord d'un vaisseau.
 */
public final class GridActions {
	private static final List<ActionDef> ACTIONS = new CopyOnWriteArrayList<>();

	private GridActions() {
	}

	public static void register(ActionDef def) {
		ACTIONS.removeIf(existing -> existing.id().equals(def.id()));
		ACTIONS.add(def);
	}

	public static List<ActionDef> all() {
		return List.copyOf(ACTIONS);
	}

	public static @Nullable ActionDef find(String id) {
		for (ActionDef def : ACTIONS) {
			if (def.id().equals(id)) {
				return def;
			}
		}
		return null;
	}

	/** Oublie tout (tests JUnit). */
	static void clearForTests() {
		ACTIONS.clear();
	}
}
