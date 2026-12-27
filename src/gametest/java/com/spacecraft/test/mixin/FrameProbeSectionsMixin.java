package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.spacecraft.test.client.FrameProbe;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Sonde du rythme des images ({@link FrameProbe}) : recentrage des sections de rendu quand la caméra change de section (M25). C'est
 * aussi la preuve qu'un autre mod peut envelopper la même méthode que le raccourci du mod.
 */
@Mixin(RotatingSectionStorage.class)
abstract class FrameProbeSectionsMixin {
	@WrapMethod(method = "repositionCenter")
	private boolean spacecrafttest$reposition(SectionPos newCenterSectionPos, Operation<Boolean> original) {
		long start = System.nanoTime();
		boolean moved = original.call(newCenterSectionPos);
		if (moved) {
			FrameProbe.reposition(System.nanoTime() - start);
		}
		return moved;
	}
}
