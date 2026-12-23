package com.spacecraft.mixin;

import net.minecraft.world.entity.projectile.Projectile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur (sans changement de comportement) : le projectile a-t-il déjà fait un tick ({@code Projectile#hasBeenShot}, privé chez
 * vanilla, posé par {@code Projectile#tick} après le lancer de rayon du premier tick) ? Règle du départ intérieur des projectiles
 * contre les coques ({@code ShipProjectiles}) et élan hérité des projectiles neufs ({@code ShipLaunch}).
 */
@Mixin(Projectile.class)
public interface ProjectileAccessor {
	@Accessor("hasBeenShot")
	boolean spacecraft$hasBeenShot();
}
