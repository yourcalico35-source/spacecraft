package com.spacecraft.grid.construction;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Lecture tolérante de l'état de construction d'un bloc (P4_DESIGN §3.5), à partir de son état de bloc et de l'entrée
 * stockée (chunk ou vaisseau) :
 * <ul>
 *   <li>état sans {@code build_stage} : pas de construction (bloc vanilla) ;</li>
 *   <li>{@code complete} : complet, quelle que soit l'entrée (une entrée périmée est remplacée à la prochaine écriture) ;</li>
 *   <li>autre palier sans entrée (seulement {@code /setblock}, {@code /clone} ou un bloc de structure) : une unité et son
 *       intégrité, soit au plus une unité « créée » (règle A12) ;</li>
 *   <li>entrée incohérente avec la liste : bornée par {@link ConstructionRules#sanitize} (avertissement une fois par bloc).</li>
 * </ul>
 */
public final class ConstructionAccess {
	private static final Set<Block> WARNED = ConcurrentHashMap.newKeySet();

	private ConstructionAccess() {
	}

	/** État de construction complet du bloc, ou null s'il n'est pas constructible. */
	public static @Nullable ConstructionState read(BlockState state, @Nullable ConstructionState entry) {
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		return def == null ? null : read(def, state, entry);
	}

	public static ConstructionState read(ConstructionDefinition def, BlockState state, @Nullable ConstructionState entry) {
		if (BuildStage.isComplete(state)) {
			return ConstructionRules.full(def);
		}
		if (entry == null) {
			return new ConstructionState(1, def.cumulative(1));
		}
		if (ConstructionRules.isValid(def, entry)) {
			return entry;
		}
		if (WARNED.add(state.getBlock())) {
			SpaceCraft.LOGGER.warn("Entrée de construction incohérente pour {} ({}) : bornée à la liste actuelle (signalé une fois par bloc)",
				BuiltInRegistries.BLOCK.getKey(state.getBlock()), entry);
		}
		return ConstructionRules.sanitize(def, entry);
	}

	/** Fonctionnel (invariant I3, {@link ConstructionRules#isFunctional}) ; vrai pour un bloc non constructible. */
	public static boolean isFunctional(BlockState state, @Nullable ConstructionState entry) {
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		if (def == null || BuildStage.isOperational(state)) {
			return true;
		}
		return ConstructionRules.isFunctional(def, read(def, state, entry), BuildStage.of(state));
	}
}
