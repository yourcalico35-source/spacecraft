package com.spacecraft.client.datagen;

import com.spacecraft.client.render.multicell.MultiCellPartModel;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.data.models.blockstates.BlockModelDefinitionGenerator;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelDispatcher;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.block.dispatch.WeightedVariants;
import net.minecraft.resources.Identifier;
import net.minecraft.util.random.Weighted;
import net.minecraft.world.level.block.Block;

/**
 * États d'un bloc à empreinte sous le levier L2 (docs/MULTICELL_L2_DESIGN.md §3.3) : les entrées du générateur vanilla
 * {@code delegate}, chaque variante simple d'un modèle de {@code lazyModels} remplacée par une entrée {@code spacecraft:multicell_part}
 * (mêmes {@code model}, {@code x}, {@code y}, {@code z}). La bascule se fait ici : {@code MultiVariant} ne peut porter qu'une variante
 * vanilla (H2). Échoue sur une liste pondérée qui contiendrait un modèle L2, sur des états {@code multipart} et si aucune entrée n'est
 * convertie.
 */
record MultiCellPartGenerator(BlockModelDefinitionGenerator delegate, Set<Identifier> lazyModels) implements BlockModelDefinitionGenerator {
	MultiCellPartGenerator {
		lazyModels = Set.copyOf(lazyModels);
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
		int converted = 0;
		for (Map.Entry<String, BlockStateModel.Unbaked> entry : states.simpleModels().get().models().entrySet()) {
			BlockStateModel.Unbaked model = entry.getValue();
			if (model instanceof SingleVariant.Unbaked single && lazyModels.contains(single.variant().modelLocation())) {
				model = new MultiCellPartModel.Unbaked(single.variant());
				converted++;
			} else if (model instanceof WeightedVariants.Unbaked weighted) {
				for (Weighted<BlockStateModel.Unbaked> choice : weighted.entries().unwrap()) {
					if (choice.value() instanceof SingleVariant.Unbaked single && lazyModels.contains(single.variant().modelLocation())) {
						throw new IllegalStateException("états de " + block() + ", « " + entry.getKey() + " » : modèle L2 " + single.variant().modelLocation()
							+ " dans une liste pondérée");
					}
				}
			}
			models.put(entry.getKey(), model);
		}
		if (converted == 0) {
			throw new IllegalStateException("états de " + block() + " : aucune entrée convertie au type " + MultiCellPartModel.Unbaked.ID);
		}
		return new BlockStateModelDispatcher(Optional.of(new BlockStateModelDispatcher.SimpleModelSelectors(models)), Optional.empty());
	}
}
