package com.spacecraft.client.datagen;

import com.spacecraft.core.OreType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.datagen.v1.FabricPackOutput;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricBlockLootSubProvider;
import net.minecraft.core.HolderLookup;

/**
 * Tables de butin : seulement les minerais et les blocs de minerai brut. Les blocs constructibles (armures, fenêtre,
 * machines, énergie, logistique, vaisseau) n'en ont <b>aucune</b> (P4, {@code noLootTable}) : seule la meuleuse les démonte,
 * en rendant leurs composants ; aucun chemin vanilla ne rend l'objet de bloc complet d'un squelette. Un nouveau bloc constructible ne doit
 * pas recevoir de {@code dropSelf} (le datagen refuserait une table pour un bloc sans table).
 */
public class ModBlockLootProvider extends FabricBlockLootSubProvider {
	public ModBlockLootProvider(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
		super(output, registries);
	}

	@Override
	public void generate() {
		// Modèle vanilla : toucher de soie → le bloc, sinon l'item brut (affecté par Fortune).
		for (OreType ore : OreType.values()) {
			add(ModBlocks.ore(ore), block -> createOreDrop(block, ModItems.raw(ore)));
			add(ModBlocks.deepslateOre(ore), block -> createOreDrop(block, ModItems.raw(ore)));
			// Bloc de minerai brut : lui-même, sans expérience (comme raw_iron_block).
			dropSelf(ModBlocks.rawBlock(ore));
		}
	}
}
