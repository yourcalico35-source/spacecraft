package com.spacecraft.mixin;

import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.properties.WoodType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur (sans changement de comportement) : essence d'un portillon (sons d'ouverture), privée chez vanilla. Sert à
 * ouvrir un portillon à bord d'un vaisseau ({@code ShipInteractionService}).
 */
@Mixin(FenceGateBlock.class)
public interface FenceGateBlockAccessor {
	@Accessor("type")
	WoodType spacecraft$type();
}
