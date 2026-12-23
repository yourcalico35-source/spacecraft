package com.spacecraft.client.datagen;

import com.spacecraft.client.render.connected.ConnectedModel;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.data.models.blockstates.BlockModelDefinitionGenerator;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelDispatcher;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;

/**
 * États d'un bloc à textures connectées (ARMOR_SHAPES_DESIGN, « Textures connectées ») : les entrées du générateur vanilla
 * {@code delegate}, chaque variante simple d'un modèle de {@code tiles} remplacée par une entrée {@code spacecraft:connected} (mêmes
 * {@code model}, {@code x}, {@code y}, {@code z}, plus le préfixe des tuiles). Échoue si les états ne sont pas des variantes simples, ou
 * si un modèle attendu n'apparaît pas.
 */
record ConnectedStatesGenerator(BlockModelDefinitionGenerator delegate, Map<Identifier, ConnectedStatesGenerator.Tiles> tiles) implements BlockModelDefinitionGenerator {
	/** Préfixe des tuiles d'un modèle, et celui de ses tuiles à teinter si elles diffèrent. */
	record Tiles(Material tiles, Optional<Material> painted) {
	}

	@Override
	public Block block() {
		return delegate.block();
	}

	@Override
	public BlockStateModelDispatcher create() {
		BlockStateModelDispatcher states = delegate.create();
		if (states.simpleModels().isEmpty() || states.multiPart().isPresent()) {
			throw new IllegalStateException("états de " + block() + " : variantes simples attendues, sans multipart");
		}
		Map<String, BlockStateModel.Unbaked> models = new LinkedHashMap<>();
		Set<Identifier> missing = new HashSet<>(tiles.keySet());
		for (Map.Entry<String, BlockStateModel.Unbaked> entry : states.simpleModels().get().models().entrySet()) {
			if (!(entry.getValue() instanceof SingleVariant.Unbaked single)) {
				throw new IllegalStateException("états de " + block() + ", « " + entry.getKey() + " » : variante simple attendue");
			}
			Identifier model = single.variant().modelLocation();
			Tiles prefix = tiles.get(model);
			models.put(entry.getKey(), prefix == null ? single : new ConnectedModel.Unbaked(single.variant(), prefix.tiles(), prefix.painted()));
			missing.remove(model);
		}
		if (!missing.isEmpty()) {
			throw new IllegalStateException("états de " + block() + " : aucune entrée pour " + missing);
		}
		return new BlockStateModelDispatcher(Optional.of(new BlockStateModelDispatcher.SimpleModelSelectors(models)), Optional.empty());
	}
}
