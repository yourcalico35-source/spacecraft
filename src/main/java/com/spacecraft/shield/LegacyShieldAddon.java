package com.spacecraft.shield;

import com.spacecraft.SpaceCraft;
import java.util.List;
import net.fabricmc.fabric.api.event.registry.FabricRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

/**
 * Mondes, vaisseaux et plans faits avec l'addon « Bouclier et champ de force » de Maxou, ou avec les addons dont il est sorti : leurs
 * blocs deviennent les nôtres par des alias de registre (docs/SHIELD_FIELD_DESIGN.md). Un addon encore installé garde ses propres
 * identifiants ; {@code shieldfield} et {@code spaceshield} ne se lancent pas avec SpaceCraft ({@code breaks} de {@code fabric.mod.json}).
 */
public final class LegacyShieldAddon {
	private static final List<String> SHIELD = List.of("shield_generator");
	private static final List<String> FIELD = List.of("force_field_frame", "force_field");

	private LegacyShieldAddon() {
	}

	/** Après l'enregistrement des blocs, des objets et des types d'entités de bloc. */
	public static void initialize() {
		adopt("shieldfield", SHIELD);
		adopt("shieldfield", FIELD);
		adopt("spaceshield", SHIELD);
		adopt("spacedeco", FIELD);
		adopt("spaceaddition", SHIELD);
		adopt("spaceaddition", FIELD);
	}

	private static void adopt(String namespace, List<String> names) {
		for (String name : names) {
			Identifier old = Identifier.fromNamespaceAndPath(namespace, name);
			Identifier current = SpaceCraft.id(name);
			for (Registry<?> registry : List.of(BuiltInRegistries.BLOCK, BuiltInRegistries.ITEM, BuiltInRegistries.BLOCK_ENTITY_TYPE)) {
				if (registry.containsKey(current) && !registry.containsKey(old)) {
					((FabricRegistry) registry).addAlias(old, current);
				}
			}
		}
	}
}
