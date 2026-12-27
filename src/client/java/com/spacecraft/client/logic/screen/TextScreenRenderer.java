package com.spacecraft.client.logic.screen;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.render.ship.ShipPartRenderers;
import com.spacecraft.client.render.ship.ShipRenderState;
import com.spacecraft.network.payload.ScreenPagesPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/**
 * Dessin des pages d'écran (SCREENS_DESIGN §4), sur le modèle des têtes de tourelle : dans le monde par
 * {@code LevelRenderEvents.COLLECT_SUBMITS}, à bord d'un vaisseau ou d'une sous-grille par {@link ShipPartRenderers}, dans le repère
 * local déjà poussé, donc avec la même pose que son maillage. Une géométrie par type de rendu et par grille : le jeu réunit celles du
 * même type en un seul appel de dessin, quel que soit le nombre d'écrans.
 */
final class TextScreenRenderer implements ShipPartRenderers.ShipPartRenderer<List<ClientScreens.Drawn>> {
	/** Écran d'une image et sa place vue de l'origine de la pile. */
	private record Placed(ScreenLayout layout, Matrix4f matrix) {
	}

	/** Temps passé à élaguer les écrans et à émettre leurs sommets, et images dessinées, depuis le démarrage (mesures). */
	private static long nanos;
	private static long frames;

	static long nanos() {
		return nanos;
	}

	static long frames() {
		return frames;
	}

	@Override
	public @Nullable List<ClientScreens.Drawn> extract(ShipEntity ship, ShipRenderState state, float partialTicks) {
		List<ClientScreens.Drawn> drawn = ClientScreens.drawn(ship.getId());
		if (drawn.isEmpty()) {
			return null;
		}
		long start = System.nanoTime();
		ShipTransform pose = state.renderPose;
		Frustum frustum = state.frustum;
		if (pose == null || frustum == null) {
			return drawn;
		}
		List<ClientScreens.Drawn> visible = new ArrayList<>(drawn.size());
		for (ClientScreens.Drawn screen : drawn) {
			double reach = screen.plane().reach();
			if (frustum.isVisible(AABB.ofSize(pose.toWorld(screen.plane().center()), reach, reach, reach))) {
				visible.add(screen);
			}
		}
		nanos += System.nanoTime() - start;
		return visible.isEmpty() ? null : visible;
	}

	@Override
	public void submit(List<ClientScreens.Drawn> screens, ShipRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
		submit(screens, Vec3.ZERO, poseStack, collector);
	}

	static void collectWorld(LevelRenderContext context) {
		frames++;
		List<ClientScreens.Drawn> drawn = ClientScreens.drawn(ScreenPagesPayload.WORLD);
		if (drawn.isEmpty()) {
			return;
		}
		long start = System.nanoTime();
		Frustum frustum = context.levelState().cameraRenderState.cullFrustum;
		List<ClientScreens.Drawn> visible = new ArrayList<>(drawn.size());
		for (ClientScreens.Drawn screen : drawn) {
			if (frustum.isVisible(screen.plane().bounds())) {
				visible.add(screen);
			}
		}
		nanos += System.nanoTime() - start;
		submit(visible, context.levelState().cameraRenderState.pos, context.poseStack(), context.submitNodeCollector());
	}

	/** Écrans d'une même grille ; {@code origin} : point de la grille à l'origine de la pile. */
	private static void submit(List<ClientScreens.Drawn> screens, Vec3 origin, PoseStack poseStack, SubmitNodeCollector collector) {
		long start = System.nanoTime();
		Set<RenderType> types = Collections.newSetFromMap(new IdentityHashMap<>());
		List<Placed> placed = new ArrayList<>(screens.size());
		for (ClientScreens.Drawn screen : screens) {
			screen.layout().addTypes(types);
			placed.add(new Placed(screen.layout(), screen.plane().matrix(origin)));
		}
		for (RenderType type : types) {
			collector.submitCustomGeometry(poseStack, type, (pose, buffer) -> {
				long from = System.nanoTime();
				Matrix4f page = new Matrix4f();
				for (Placed screen : placed) {
					pose.pose().mul(screen.matrix(), page);
					screen.layout().render(type, page, buffer);
				}
				nanos += System.nanoTime() - from;
			});
		}
		nanos += System.nanoTime() - start;
	}
}
