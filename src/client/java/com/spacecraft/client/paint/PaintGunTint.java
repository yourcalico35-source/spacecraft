package com.spacecraft.client.paint;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.item.PaintGunItem;
import com.spacecraft.paint.PaintGunSettings;
import net.minecraft.client.color.item.ItemTintSource;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/** Réservoir du pistolet à peinture : sa couleur choisie, gris pour la gomme. */
public record PaintGunTint() implements ItemTintSource {
	public static final MapCodec<PaintGunTint> MAP_CODEC = MapCodec.unit(new PaintGunTint());
	private static final int ERASER = 0xFFB0B0B0;

	@Override
	public int calculate(ItemStack stack, @Nullable ClientLevel level, @Nullable LivingEntity owner) {
		PaintGunSettings settings = PaintGunItem.settings(stack);
		return settings.eraser() ? ERASER : ARGB.opaque(settings.color());
	}

	@Override
	public MapCodec<PaintGunTint> type() {
		return MAP_CODEC;
	}
}
