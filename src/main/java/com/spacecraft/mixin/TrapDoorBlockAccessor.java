package com.spacecraft.mixin;

import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur (sans changement de comportement) : type de bloc d'une trappe (ouverture à la main, sons), privé chez
 * vanilla. Sert à ouvrir une trappe à bord d'un vaisseau ({@code ShipInteractionService}).
 */
@Mixin(TrapDoorBlock.class)
public interface TrapDoorBlockAccessor {
	@Accessor("type")
	BlockSetType spacecraft$type();
}
