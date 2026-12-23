package com.spacecraft.mixin;

import net.minecraft.world.level.block.state.BlockBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur (sans changement de comportement par lui-même) : résistance aux explosions d'un bloc, champ final chez vanilla.
 * Sert à {@code VanillaBlastResistance}, qui ramène quelques blocs vanilla à la résistance de la pierre de l'End.
 */
@Mixin(BlockBehaviour.class)
public interface BlockBehaviourAccessor {
	@Mutable
	@Accessor("explosionResistance")
	void spacecraft$setExplosionResistance(float resistance);
}
