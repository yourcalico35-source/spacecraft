package com.spacecraft.mixin;

import com.spacecraft.access.ContainerOwnership;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Poseur d'un wagonnet-entonnoir (docs/OWNERSHIP.md) : {@code AbstractMinecart#createMinecart} (RETURN), seul point commun de
 * la pose par un joueur (objet de wagonnet) ; un distributeur passe un joueur nul (wagonnet public).
 */
@Mixin(AbstractMinecart.class)
abstract class AbstractMinecartMixin {
	@Inject(method = "createMinecart", at = @At("RETURN"))
	private static <T extends AbstractMinecart> void spacecraft$rememberPlacer(Level level, double x, double y, double z, EntityType<T> type,
		EntitySpawnReason reason, ItemStack itemStack, @Nullable Player player, CallbackInfoReturnable<T> cir) {
		ContainerOwnership.onMinecartCreated(cir.getReturnValue(), player);
	}
}
