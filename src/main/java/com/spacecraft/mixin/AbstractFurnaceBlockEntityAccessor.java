package com.spacecraft.mixin;

import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur (sans changement de comportement) : cuissons dont le résultat n'a pas encore été pris, privées chez vanilla. Sert à
 * donner l'expérience d'un four de bord ({@code ShipFurnace}) sans la laisser en orbes derrière un vaisseau en vol.
 */
@Mixin(AbstractFurnaceBlockEntity.class)
public interface AbstractFurnaceBlockEntityAccessor {
	@Accessor("recipesUsed")
	Reference2IntOpenHashMap<ResourceKey<Recipe<?>>> spacecraft$recipesUsed();
}
