package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.jspecify.annotations.Nullable;

/**
 * Registre des propriétés de blocs (P9_DESIGN §4.3), sur le modèle de {@link BlockActions} : propriétés communes à tous
 * les types ({@code enabled}, {@code functional}, {@code working}, {@code integrity}) puis propres à un type (une propre
 * remplace une commune de même identifiant). Tout ce qui « lit » passe par ici (D7).
 */
public final class PropertyRegistry {
	private static final List<PropertyDef> COMMON = new CopyOnWriteArrayList<>();
	private static final Map<BlockEntityType<?>, List<PropertyDef>> SPECIFIC = new ConcurrentHashMap<>();

	private PropertyRegistry() {
	}

	public static void registerCommon(PropertyDef def) {
		COMMON.removeIf(existing -> existing.id().equals(def.id()));
		COMMON.add(def);
	}

	public static void register(BlockEntityType<?> type, List<PropertyDef> defs) {
		SPECIFIC.compute(type, (key, existing) -> {
			Map<String, PropertyDef> merged = new LinkedHashMap<>();
			if (existing != null) {
				existing.forEach(def -> merged.put(def.id(), def));
			}
			defs.forEach(def -> merged.put(def.id(), def));
			return List.copyOf(merged.values());
		});
	}

	/** Propriétés d'un type : communes puis propres, sans doublon. */
	public static List<PropertyDef> of(BlockEntityType<?> type) {
		Map<String, PropertyDef> merged = new LinkedHashMap<>();
		COMMON.forEach(def -> merged.put(def.id(), def));
		SPECIFIC.getOrDefault(type, List.of()).forEach(def -> merged.put(def.id(), def));
		return new ArrayList<>(merged.values());
	}

	public static @Nullable PropertyDef find(BlockEntityType<?> type, String id) {
		for (PropertyDef def : SPECIFIC.getOrDefault(type, List.of())) {
			if (def.id().equals(id)) {
				return def;
			}
		}
		for (PropertyDef def : COMMON) {
			if (def.id().equals(id)) {
				return def;
			}
		}
		return null;
	}

	/** Valeur de la propriété {@code id} du bloc, ou vide si son type ne la déclare pas (ou si elle n'est pas finie). */
	public static OptionalDouble read(SEBlockEntity blockEntity, String id) {
		PropertyDef def = find(blockEntity.getType(), id);
		if (def == null) {
			return OptionalDouble.empty();
		}
		double value = def.read().applyAsDouble(blockEntity);
		return Double.isFinite(value) ? OptionalDouble.of(value) : OptionalDouble.empty();
	}

	/** Oublie tout (tests JUnit). */
	static void clearForTests() {
		COMMON.clear();
		SPECIFIC.clear();
	}
}
