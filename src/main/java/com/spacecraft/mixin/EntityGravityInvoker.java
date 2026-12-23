package com.spacecraft.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accesseur (sans changement de comportement) : gravité vanilla d'une entité avant tout facteur ({@code getDefaultGravity}, protégée,
 * propre à chaque classe : 0,08 pour un être vivant, 0,05 pour une flèche, 0,03 pour une orbe…). {@code getGravity} est déjà multipliée
 * par le facteur vertical (mixin M3), qui ne suffit pas pour un champ couché ou retourné ({@code EntityGravity}).
 */
@Mixin(Entity.class)
public interface EntityGravityInvoker {
	@Invoker("getDefaultGravity")
	double spacecraft$getDefaultGravity();
}
