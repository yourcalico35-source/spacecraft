package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.spacecraft.test.client.RenderCostProbe;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;

/** Banc du poids des modèles ({@link RenderCostProbe}) : durée du maillage d'une section de chunk. */
@Mixin(SectionCompiler.class)
abstract class SectionCompilerProbeMixin {
	@WrapMethod(method = "compile")
	private SectionCompiler.Results spacecrafttest$compile(SectionPos sectionPos, RenderSectionRegion region, VertexSorting vertexSorting,
		SectionBufferBuilderPack builders, Operation<SectionCompiler.Results> original) {
		long start = System.nanoTime();
		SectionCompiler.Results results = original.call(sectionPos, region, vertexSorting, builders);
		RenderCostProbe.section(sectionPos.asLong(), System.nanoTime() - start);
		return results;
	}
}
