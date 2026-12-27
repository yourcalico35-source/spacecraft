package com.spacecraft.test.mixin;

import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Invocateur des tests (sans changement de comportement) : installe un jeu de recettes comme la fin d'un rechargement des datapacks, sans
 * relire les fichiers ; {@code SpaceCraftGameTests} remet l'ancien dans le même tick.
 */
@Mixin(RecipeManager.class)
public interface RecipeManagerInvoker {
	@Invoker("apply")
	void spacecrafttest$apply(RecipeMap recipes, ResourceManager manager, ProfilerFiller profiler);
}
