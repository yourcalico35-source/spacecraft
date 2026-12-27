package com.spacecraft.client.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Accesseur (sans changement de comportement) : pixels des textures de blocs, pour l'hologramme du générateur de bouclier ({@code ShipHologram}). */
@Mixin(SpriteContents.class)
public interface SpriteContentsAccessor {
	@Accessor("originalImage")
	NativeImage spacecraft$originalImage();
}
