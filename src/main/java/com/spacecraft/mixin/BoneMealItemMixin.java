package com.spacecraft.mixin;

import com.spacecraft.space.SpaceGrowth;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BoneMealItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * C21 — poudre d'os dans l'espace ({@link SpaceGrowth}) :
 * <ul>
 *   <li><b>C21a {@code BoneMealItem#growCrop}</b> (statique, HEAD, annulable) : chemin commun du joueur, du distributeur et des
 *       villageois ; sans air, {@code false} avant toute consommation (la pile reste entière, le distributeur échoue).</li>
 *   <li><b>C21b {@code BoneMealItem#growWaterPlant}</b> (statique, HEAD, annulable) : toujours {@code false} dans l'espace
 *       côté serveur, l'eau est une paroi et n'est jamais dans une pièce.</li>
 *   <li><b>C21c {@code BoneMealItem#useOn}</b> (HEAD, sans annulation) : message dans la barre d'action du joueur quand la
 *       poudre d'os va être refusée faute d'air (décision D2). Un clic, un message.</li>
 * </ul>
 * Garde : niveau serveur, puis tranche de l'espace (une lecture de table). Hors de l'espace, vanilla inchangé ; côté client,
 * rien ne change (le serveur fait foi).
 */
@Mixin(BoneMealItem.class)
abstract class BoneMealItemMixin {
	@Inject(method = "growCrop", at = @At("HEAD"), cancellable = true)
	private static void spacecraft$noAirNoCrop(ItemStack itemStack, Level level, BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
		if (level instanceof ServerLevel serverLevel && SpaceGrowth.refusesBoneMeal(serverLevel, pos)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "growWaterPlant", at = @At("HEAD"), cancellable = true)
	private static void spacecraft$noWaterPlantInSpace(ItemStack itemStack, Level level, BlockPos pos, @Nullable Direction clickedFace,
		CallbackInfoReturnable<Boolean> cir) {
		if (SpaceGrowth.refusesWaterPlant(level)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "useOn", at = @At("HEAD"))
	private void spacecraft$explainRefusal(UseOnContext context, CallbackInfoReturnable<InteractionResult> cir) {
		if (context.getLevel() instanceof ServerLevel level && context.getPlayer() != null) {
			SpaceGrowth.explainRefusedBoneMeal(level, context.getPlayer(), context.getClickedPos(), context.getClickedFace());
		}
	}
}
