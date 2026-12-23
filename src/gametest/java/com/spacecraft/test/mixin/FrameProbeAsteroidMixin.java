package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.spacecraft.space.AsteroidChunkGenerator;
import com.spacecraft.test.client.FrameProbe;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.RandomState;
import org.spongepowered.asm.mixin.Mixin;

/** Sonde du rythme des images ({@link FrameProbe}) : remplissage des chunks d'astéroïdes (fils de fond du serveur). */
@Mixin(AsteroidChunkGenerator.class)
abstract class FrameProbeAsteroidMixin {
	@WrapMethod(method = "fill")
	private ChunkAccess spacecrafttest$fill(RandomState randomState, ChunkAccess chunk, Operation<ChunkAccess> original) {
		long start = System.nanoTime();
		ChunkAccess result = original.call(randomState, chunk);
		FrameProbe.asteroidFill(System.nanoTime() - start, result);
		return result;
	}
}
