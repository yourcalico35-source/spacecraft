package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.compat.ShaderPacks;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;

/**
 * Type de rendu des flammes additives (panaches des propulseurs, lueur des hélices de l'atmosphérique) : le
 * {@code RenderTypes#dragonRays()} de 26.1, recopié. Shader vanilla {@code core/rendertype_lightning} (couleur de sommet × brouillard),
 * mélange additif {@code LIGHTNING} ({@code SRC_ALPHA, ONE}), brouillard ({@code MATRICES_FOG_SNIPPET}), {@code POSITION_COLOR} en
 * {@code TRIANGLES}, faces arrière éliminées, test de profondeur <b>sans écriture</b> (≥ : profondeur inversée de 26.2).
 *
 * <p>Depuis 26.2, le {@code dragonRays} vanilla écrit la profondeur ({@code DepthStencilState.DEFAULT}, l'ancien
 * {@code dragonRaysDepth} disparu) : chaque triangle de flamme masquerait ceux dessinés après lui, les couches imbriquées et les panaches
 * superposés ne s'additionneraient plus (64 propulseurs côte à côte : flammes orangées découpées au lieu de la nappe blanche de 26.1), et
 * le voile ou les effets translucides dessinés ensuite seraient coupés derrière la flamme. Ce type garde le rendu de 26.1. Pipeline du
 * mod, compilé à la première utilisation, comme le masque de la Terre.
 *
 * <p>Iris ({@code 1.11.4+mc26.2}) ne connaît pas ce pipeline : à l'initialisation de la classe, avant tout dessin, on lui associe les
 * programmes du {@code DRAGON_RAYS} vanilla ({@code lightning}, et {@code shadow_lightning} en passe d'ombre, comme en 26.1 ;
 * {@link ShaderPacks#drawLikeDragonRays}). Sans pack de shaders, Iris ne remplace aucun shader : rendu vanilla dans les deux cas.
 */
public final class FlameRenderType {
	public static final RenderPipeline PIPELINE = RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
		.withLocation(SpaceCraft.id("pipeline/thruster_flame"))
		.withVertexShader("core/rendertype_lightning")
		.withFragmentShader("core/rendertype_lightning")
		.withColorTargetState(new ColorTargetState(BlendFunction.LIGHTNING))
		.withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR)
		.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
		.withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
		.build();

	static {
		ShaderPacks.drawLikeDragonRays(PIPELINE);
	}

	public static final RenderType TYPE = RenderType.create("spacecraft_thruster_flame", RenderSetup.builder(PIPELINE).createRenderSetup());

	private FlameRenderType() {
	}
}
