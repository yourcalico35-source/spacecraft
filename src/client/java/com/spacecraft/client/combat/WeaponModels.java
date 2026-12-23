package com.spacecraft.client.combat;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;

/**
 * Modèles des blocs internes de rendu des armes (tête de tourelle, missile), dessinés comme un bloc ordinaire
 * ({@code submitBlockModel}, couche « cutout » de l'atlas des blocs : géométrie d'entité, compatible Sodium et Iris). Les
 * parties sont relues à chaque image (deux accès à des tables cuites, immuables) : un rechargement des ressources est suivi
 * sans rien invalider.
 */
final class WeaponModels {
	private static final int[] NO_TINT = new int[0];
	/** Couche « cutout » de l'atlas des blocs ({@code Sheets#cutoutBlockSheet} en 26.1, retiré en 26.2 : même type de rendu). */
	private static final RenderType CUTOUT_BLOCK_SHEET = RenderTypes.entityCutoutCull(TextureAtlas.LOCATION_BLOCKS);
	private static final RandomSource RANDOM = RandomSource.create(42L);

	private WeaponModels() {
	}

	/** Parties du modèle de l'état par défaut du bloc. */
	static List<BlockStateModelPart> parts(Block block) {
		BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(block.defaultBlockState());
		List<BlockStateModelPart> parts = new ArrayList<>();
		RANDOM.setSeed(42L);
		model.collectParts(RANDOM, parts);
		return parts;
	}

	/** Émet le modèle, coin du bloc à l'origine de la pile. */
	static void submit(PoseStack poseStack, SubmitNodeCollector collector, List<BlockStateModelPart> parts, int light) {
		if (!parts.isEmpty()) {
			collector.submitBlockModel(poseStack, CUTOUT_BLOCK_SHEET, parts, NO_TINT, light, OverlayTexture.NO_OVERLAY, 0);
		}
	}
}
