package com.spacecraft.mixin;

import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accesseur (sans changement de comportement) d'une flèche ou d'un trident :
 * <ul>
 *   <li>est-elle plantée dans un bloc ({@code AbstractArrow#isInGround}, protégée chez vanilla) ? Sert à ne compter que le vol
 *       libre des projectiles qui dérivent en apesanteur ({@code VoidDrift}) : plantée, vanilla la retire elle-même au bout de
 *       1 200 ticks ; et à ne pas laisser la poussée des coques déplacer une flèche en vol ({@code ShipProjectiles}) ;</li>
 *   <li>{@code startFalling} (privée) : une flèche plantée dans un vaisseau dont le bloc disparaît tombe comme vanilla quand son
 *       bloc du monde disparaît ({@code StuckProjectiles}).</li>
 * </ul>
 */
@Mixin(AbstractArrow.class)
public interface AbstractArrowAccessor {
	@Invoker("isInGround")
	boolean spacecraft$isInGround();

	@Invoker("startFalling")
	void spacecraft$startFalling();
}
