package com.spacecraft.client.datagen;

import com.spacecraft.registry.ModTags;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.datagen.v1.FabricPackOutput;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.entity.EntityTypeIds;

/**
 * Tags des types d'entités du mod. {@code spacecraft:not_carriable} (P8, lot D) : entités jamais embarquées par un vaisseau
 * (boss, shulker qui se téléporte et s'accroche aux blocs du monde) ; un paquet de données peut le compléter.
 */
public class ModEntityTypeTagProvider extends FabricTagsProvider.EntityTypeTagsProvider {
	public ModEntityTypeTagProvider(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
		super(output, registries);
	}

	@Override
	protected void addTags(HolderLookup.Provider registries) {
		// 26.2 : les tags prennent les clés de registre (EntityTypeIds), plus les types eux-mêmes.
		builder(ModTags.NOT_CARRIABLE).add(EntityTypeIds.ENDER_DRAGON).add(EntityTypeIds.WITHER).add(EntityTypeIds.SHULKER);
		// Tourelles (P9, lot 4) : jamais visés, les supports d'armure et les endermen, qui se téléportent à chaque projectile et
		// vidaient les munitions pour rien (un paquet de données peut en ajouter).
		builder(ModTags.TURRET_IGNORES).add(EntityTypeIds.ARMOR_STAND).add(EntityTypeIds.ENDERMAN);
	}
}
