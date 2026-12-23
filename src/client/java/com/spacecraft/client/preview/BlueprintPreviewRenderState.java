package com.spacecraft.client.preview;

import com.spacecraft.blueprint.preview.PreviewCamera;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.jspecify.annotations.Nullable;

/**
 * État d'une image de l'aperçu 3D (P9_DESIGN §9.9) pour {@link BlueprintPreviewPipRenderer} : maillage, vue rendue et rectangle de
 * la vue en pixels d'interface. Deux états de même maillage et de même vue donnent la même image : la texture est réutilisée.
 */
public record BlueprintPreviewRenderState(PreviewMesh mesh, PreviewCamera.View view, int x0, int y0, int x1, int y1, float scale,
	@Nullable ScreenRectangle scissorArea, @Nullable ScreenRectangle bounds) implements PictureInPictureRenderState {
	public BlueprintPreviewRenderState(PreviewMesh mesh, PreviewCamera.View view, int x0, int y0, int x1, int y1, @Nullable ScreenRectangle scissorArea) {
		this(mesh, view, x0, y0, x1, y1, 1.0F, scissorArea, PictureInPictureRenderState.getBounds(x0, y0, x1, y1, scissorArea));
	}
}
