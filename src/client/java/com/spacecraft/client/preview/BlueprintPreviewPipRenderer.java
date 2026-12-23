package com.spacecraft.client.preview;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.spacecraft.blueprint.preview.PreviewCamera;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Rendu de l'aperçu 3D d'un plan dans sa texture d'interface (« picture in picture », P9_DESIGN §9.9, S0 : aucun mixin),
 * enregistré dans {@code SpaceCraftClient} par {@code PictureInPictureRendererRegistry}. Fabric crée une instance par état de la
 * même image ; chaque instance garde le dernier état rendu et réutilise sa texture tant que maillage, vue et taille ne changent
 * pas (la caméra limite déjà la cadence, {@link PreviewCamera#view}).
 *
 * <p>Transformations, de l'interface vers le plan : origine au centre de la vue (vanilla), échelle en pixels par bloc
 * ({@link PreviewCamera#pixelsPerBlock}), {@code Rz(180°)} (l'axe Y de l'interface descend), {@code Rx(−tangage)},
 * {@code Ry(lacet)}, puis le centre de la boîte du plan à l'origine. La profondeur est tassée (matrice des positions seule, les
 * normales et donc la lumière sont intactes) quand le plan dépasserait la profondeur de ±1000 de la projection de vanilla.
 */
public final class BlueprintPreviewPipRenderer extends PictureInPictureRenderer<BlueprintPreviewRenderState> {
	/** Demi-profondeur utilisable, sous les 1000 de la projection orthographique de vanilla. */
	private static final float DEPTH_LIMIT = 900.0F;

	private static int renders;
	private static long renderNanos;
	private static long emittedQuads;
	/** Instances créées (fil du client), pour oublier leur dernier état à la déconnexion ({@link #forget}). */
	private static final Set<BlueprintPreviewPipRenderer> INSTANCES = Collections.newSetFromMap(new WeakHashMap<>());

	private @Nullable BlueprintPreviewRenderState last;

	public BlueprintPreviewPipRenderer() {
		INSTANCES.add(this);
	}

	/** Oublie le dernier état rendu de chaque instance : son maillage n'est plus retenu (connexion, déconnexion). */
	static void forget() {
		for (BlueprintPreviewPipRenderer renderer : INSTANCES) {
			renderer.last = null;
		}
	}

	@Override
	public Class<BlueprintPreviewRenderState> getRenderStateClass() {
		return BlueprintPreviewRenderState.class;
	}

	@Override
	protected boolean textureIsReadyToBlit(BlueprintPreviewRenderState state) {
		BlueprintPreviewRenderState previous = last;
		return previous != null && previous.mesh() == state.mesh() && previous.view().equals(state.view())
			&& previous.x1() - previous.x0() == state.x1() - state.x0() && previous.y1() - previous.y0() == state.y1() - state.y0();
	}

	@Override
	protected float getTranslateY(int height, int guiScale) {
		return height / 2.0F;
	}

	@Override
	protected void renderToTexture(BlueprintPreviewRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
		long start = System.nanoTime();
		last = state;
		Minecraft minecraft = Minecraft.getInstance();
		minecraft.gameRenderer.lighting().setupFor(Lighting.Entry.ITEMS_3D);
		PreviewMesh mesh = state.mesh();
		PreviewCamera.View view = state.view();
		float side = Math.min(state.x1() - state.x0(), state.y1() - state.y0());
		float perBlock = PreviewCamera.pixelsPerBlock(side, mesh.radius, view.zoom());
		float depth = mesh.radius * perBlock * minecraft.getWindow().getGuiScale() * state.scale();
		if (depth > DEPTH_LIMIT) {
			poseStack.last().pose().scaleLocal(1.0F, 1.0F, DEPTH_LIMIT / depth);
		}
		poseStack.scale(perBlock, perBlock, perBlock);
		poseStack.mulPose(Axis.ZP.rotationDegrees(180.0F));
		poseStack.mulPose(Axis.XP.rotationDegrees(-view.pitch()));
		poseStack.mulPose(Axis.YP.rotationDegrees(view.yaw()));
		poseStack.translate(-mesh.centerX, -mesh.centerY, -mesh.centerZ);
		// Direction vers l'observateur (+Z de l'espace de vue) ramenée dans le repère du plan : faces arrière omises.
		Vector3f toViewer = new Matrix4f(poseStack.last().pose()).invert().transformDirection(0.0F, 0.0F, 1.0F, new Vector3f());
		float vx = toViewer.x(), vy = toViewer.y(), vz = toViewer.z();
		collector.submitCustomGeometry(poseStack, RenderTypes.entityCutout(TextureAtlas.LOCATION_BLOCKS), (pose, buffer) -> {
			long emitStart = System.nanoTime();
			emittedQuads += mesh.emit(pose, buffer, false, vx, vy, vz);
			renderNanos += System.nanoTime() - emitStart;
		});
		if (mesh.translucentCount() > 0) {
			collector.submitCustomGeometry(poseStack, RenderTypes.entityTranslucent(TextureAtlas.LOCATION_BLOCKS), (pose, buffer) -> {
				long emitStart = System.nanoTime();
				emittedQuads += mesh.emit(pose, buffer, true, vx, vy, vz);
				renderNanos += System.nanoTime() - emitStart;
			});
		}
		renders++;
		renderNanos += System.nanoTime() - start;
	}

	@Override
	protected String getTextureLabel() {
		return "spacecraft blueprint preview";
	}

	/** Rendus de la vue depuis le démarrage du client (tests). */
	public static int renders() {
		return renders;
	}

	/** Temps de processeur des rendus (soumission et émission des quads), en nanosecondes (tests). */
	public static long renderNanos() {
		return renderNanos;
	}

	/** Quads émis depuis le démarrage du client (tests). */
	public static long emittedQuads() {
		return emittedQuads;
	}
}
