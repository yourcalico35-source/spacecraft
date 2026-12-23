package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.spacecraft.space.AsteroidField;
import com.spacecraft.test.client.FrameProbe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Mesure des micro-saccades (P6C_DESIGN, « Micro-saccades (2026-10-17) ») : la moyenne du tirage de Poisson d'une cellule est
 * multipliée par {@link FrameProbe#densityFactor} (1 : densité du jeu ; 0 : aucun groupe ; 0,26 : l'ancienne densité moyenne),
 * pour les chunks générés ensuite. Rien ne change dans le mod lui-même.
 */
@Mixin(AsteroidField.class)
abstract class AsteroidDensityMixin {
	@ModifyReturnValue(method = "meanGroups", at = @At("RETURN"))
	private double spacecrafttest$density(double mean) {
		return mean * FrameProbe.densityFactor;
	}
}
