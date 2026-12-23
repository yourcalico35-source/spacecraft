package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.spacecraft.client.render.space.GalaxySky;
import com.spacecraft.test.client.FrameProbe;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Sonde du rythme des images ({@link FrameProbe}) : travail de la Voie lactée sur le thread de rendu ({@code GalaxySky#prepare} :
 * lancement de la génération, installation des étoiles, envoi du fond au GPU).
 */
@Mixin(GalaxySky.class)
abstract class FrameProbeGalaxyMixin {
	@WrapMethod(method = "prepare")
	private static void spacecrafttest$prepare(Operation<Void> original) {
		long start = System.nanoTime();
		try {
			original.call();
		} finally {
			FrameProbe.segment(FrameProbe.GALAXY_UPLOAD, System.nanoTime() - start);
		}
	}
}
