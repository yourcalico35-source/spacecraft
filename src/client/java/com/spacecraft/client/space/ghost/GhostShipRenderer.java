package com.spacecraft.client.space.ghost;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.render.space.EarthOcclusion;
import com.spacecraft.client.render.ship.ShipMeshSubmitter;
import com.spacecraft.client.render.ship.ShipRenderState;
import com.spacecraft.client.render.ship.ShipSectionMesh;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.slice.SpaceSliceLevels;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;
import org.joml.Vector3dc;
import org.joml.Vector3f;

/**
 * Dessin des vaisseaux fantômes (P6c, étape 12), en deux temps comme une entité : à {@code END_EXTRACTION}, pose interpolée
 * convertie dans le repère de la tranche courante, maillage tenu à jour ({@code ShipMesh#update}, même budget d'image que les
 * vaisseaux réels, qui passent avant), élagage du vaisseau puis de ses sections par le frustum ; à {@code COLLECT_SUBMITS},
 * soumission par {@link ShipMeshSubmitter} (le code des vaisseaux réels). Lumière : celle du monde au centre du vaisseau (hors
 * hauteur de construction : celle du vide). Un fantôme caché par la Terre n'est pas dessiné ({@link EarthOcclusion}, étape 13).
 * Mesures : images, temps d'extraction et d'émission, quads (tests).
 */
final class GhostShipRenderer {
	/** Fantôme extrait pour cette image : pose et références vers des maillages immuables. */
	private record Extracted(UUID id, double x, double y, double z, Quaternionf rotation, Vector3f centerOfMass,
		List<ShipRenderState.VisibleSection> sections, float[] shades) {
	}

	private static List<Extracted> extracted = List.of();

	/** Mesures cumulées (tests) : images avec au moins un fantôme dessiné, temps d'extraction et d'émission (ns), quads émis. */
	static long frames;
	static long extractNanos;
	static long emitNanos;
	static long emittedQuads;
	static long meshNanos;

	private GhostShipRenderer() {
	}

	static void extract(LevelExtractionContext context) {
		long start = System.nanoTime();
		ClientLevel level = context.level();
		OptionalInt slice = level == null ? OptionalInt.empty() : SpaceSliceLevels.indexOf(level);
		if (slice.isEmpty() || ClientGhosts.ships().isEmpty()) {
			extracted = List.of();
			return;
		}
		int observerSlice = slice.getAsInt();
		Frustum frustum = context.camera().getCullFrustum();
		Vec3 camera = context.camera().position();
		float partialTicks = context.deltaTracker().getGameTimeDeltaPartialTick(level.tickRateManager().runsNormally());
		List<Extracted> frame = new ArrayList<>();
		for (GhostShip ghost : ClientGhosts.ships()) {
			BoundingBox bounds = ghost.storage.bounds();
			if (bounds == null || !ghost.timeline.ready()) {
				continue;
			}
			AABB box = ShipMeshSubmitter.renderBounds(ghost.previousPose(observerSlice), ghost.currentPose(observerSlice), bounds);
			if (!frustum.isVisible(box) || EarthOcclusion.hides(level, box, camera.x, camera.y, camera.z)) {
				continue;
			}
			ShipTransform pose = ghost.renderPose(partialTicks, observerSlice);
			meshNanos += ghost.mesh.update(ghost.storage, ghost.seedOrigin, pose, level);
			List<ShipRenderState.VisibleSection> visible = new ArrayList<>();
			for (ShipSectionMesh mesh : ghost.mesh.sections()) {
				if (frustum.isVisible(ShipMeshSubmitter.sectionBounds(pose, mesh.sectionKey(), bounds))) {
					visible.add(new ShipRenderState.VisibleSection(mesh, ghost.light));
				}
			}
			if (visible.isEmpty()) {
				continue;
			}
			Vector3dc position = pose.position();
			Quaterniondc rotation = pose.rotation();
			Vector3dc center = pose.centerOfMass();
			frame.add(new Extracted(ghost.id, position.x(), position.y(), position.z(),
				new Quaternionf((float) rotation.x(), (float) rotation.y(), (float) rotation.z(), (float) rotation.w()),
				new Vector3f((float) center.x(), (float) center.y(), (float) center.z()), List.copyOf(visible),
				ShipMeshSubmitter.directionalShades(level.cardinalLighting(), rotation)));
		}
		extracted = List.copyOf(frame);
		extractNanos += System.nanoTime() - start;
	}

	static void submit(LevelRenderContext context) {
		List<Extracted> current = extracted;
		if (current.isEmpty()) {
			return;
		}
		frames++;
		Vec3 camera = context.levelState().cameraRenderState.pos;
		PoseStack poseStack = context.poseStack();
		for (Extracted ghost : current) {
			poseStack.pushPose();
			poseStack.translate(ghost.x() - camera.x, ghost.y() - camera.y, ghost.z() - camera.z);
			ShipMeshSubmitter.pushLocalFrame(poseStack, ghost.rotation(), ghost.centerOfMass());
			ShipMeshSubmitter.submitSections(ghost.sections(), ghost.shades(), poseStack, context.submitNodeCollector(), GhostShipRenderer::emitted);
			poseStack.popPose();
			poseStack.popPose();
		}
	}

	/** Le fantôme de ce vaisseau a été extrait pour l'image courante, avec de la géométrie (tests). */
	static boolean drew(UUID id) {
		for (Extracted ghost : extracted) {
			if (ghost.id().equals(id)) {
				return true;
			}
		}
		return false;
	}

	private static void emitted(long nanos, int quads) {
		emitNanos += nanos;
		emittedQuads += quads;
	}
}
