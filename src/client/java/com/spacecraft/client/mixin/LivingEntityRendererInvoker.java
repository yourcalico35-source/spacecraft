package com.spacecraft.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accesseur (sans changement de comportement) : place un modèle exactement comme le jeu le dessine. Sert à relever la silhouette de ce qui
 * traverse un champ de force ({@code Silhouette}).
 */
@Mixin(LivingEntityRenderer.class)
public interface LivingEntityRendererInvoker {
	@Invoker("setupRotations")
	void spacecraft$setupRotations(LivingEntityRenderState state, PoseStack pose, float bodyRot, float scale);

	@Invoker("scale")
	void spacecraft$scale(LivingEntityRenderState state, PoseStack pose);
}
