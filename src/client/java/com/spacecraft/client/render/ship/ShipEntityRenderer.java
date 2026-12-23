package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.camera.CameraHalo;
import com.spacecraft.client.compat.ShaderPacks;
import com.spacecraft.client.render.space.EarthOcclusion;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientThrust;
import com.spacecraft.client.ship.ClientWheels;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniondc;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Rendu d'un vaisseau : rejoue les maillages précalculés de ses sections via
 * {@code submitCustomGeometry}, avec les types de rendu « bloc en mouvement » (mêmes shaders que les blocs
 * qui tombent). Aucun patch du rendu des chunks : compatible Sodium/Iris (géométrie d'entité). Les maillages sont tenus à
 * jour par {@link ShipMesh#update} (asynchrone, P8 lot F1) ; les mesures par image vont à {@link ShipRenderStats}.
 *
 * <p>Le {@code PoseStack} reçu est déjà translaté à la position interpolée du centre de masse ; on applique
 * la rotation puis {@code −c} pour passer aux coordonnées locales des blocs.
 *
 * <p>Fusion (P8 lot G, C8) : les maillages hérités d'un vaisseau absorbé ({@link ShipMesh#inherited}) sont émis avec ceux du
 * survivant, dans son repère local par l'application de la fusion, tant que ses propres sections ne sont pas prêtes.
 *
 * <p>P6c (étape 12) : la soumission (repère local, couches, maillages hérités, ombrage, boîtes) est dans {@link ShipMeshSubmitter},
 * partagée avec les vaisseaux fantômes de la tranche voisine ; même suite d'appels qu'avant l'extraction. Étape 13 : dans l'espace,
 * un vaisseau caché par la Terre n'est pas dessiné ({@link EarthOcclusion}).
 *
 * <p>Caméra (lot 5) : vaisseau brillant (halo du vaisseau piloté caché, {@link CameraHalo}) → géométrie de contour en plus.
 */
public class ShipEntityRenderer extends EntityRenderer<ShipEntity, ShipRenderState> {
	private @Nullable Frustum lastFrustum;

	public ShipEntityRenderer(EntityRendererProvider.Context context) {
		super(context);
		this.shadowRadius = 0.0F;
	}

	@Override
	public ShipRenderState createRenderState() {
		return new ShipRenderState();
	}

	@Override
	public boolean shouldRender(ShipEntity ship, Frustum culler, double camX, double camY, double camZ) {
		// Mémorisé pour élaguer les sections dans extractRenderState, appelé juste après pour la même entité.
		lastFrustum = culler;
		// Dans l'espace, un vaisseau derrière la Terre (dessinée dans la passe du ciel, sous lui) n'est pas dessiné (P6c étape 13).
		return super.shouldRender(ship, culler, camX, camY, camZ)
			&& !EarthOcclusion.hides(ship.level(), getBoundingBoxForCulling(ship), camX, camY, camZ);
	}

	/**
	 * Boîte d'élagage de la pose de rendu : le vaisseau est dessiné entre la pose du tick client précédent et la
	 * courante (déjà retardées de {@link ClientShipState#INTERPOLATION_DELAY_TICKS} ticks par rapport au serveur),
	 * jamais à la pose physique du tick.
	 */
	@Override
	protected AABB getBoundingBoxForCulling(ShipEntity ship) {
		BoundingBox bounds = ship.getStorage().bounds();
		if (bounds == null || !(ship.getClientExtension() instanceof ClientShipState client)) {
			return ship.getWorldBounds();
		}
		return renderBounds(client.previousTransform(), client.currentTransform(), withPlumes(ship, withWheels(ship, bounds)));
	}

	/**
	 * Boîte agrandie à la portée maximale des panaches (THRUSTER_EFFECTS_DESIGN §4.1, {@code ThrusterIndex#plumeBounds}) : un vaisseau
	 * dont seul un panache entre dans le champ de vision reste dessiné (élagage d'entités de vanilla et de Sodium). Portée fixe pour un
	 * jeu de propulseurs : rien n'apparaît brusquement quand la poussée change.
	 */
	static BoundingBox withPlumes(ShipEntity ship, BoundingBox bounds) {
		if (!ThrusterEffects.enabled()) {
			return bounds;
		}
		ClientThrust.Ship thrust = ClientThrust.of(ship.getId());
		double[] box = thrust == null ? null : thrust.plumeBounds();
		if (box == null) {
			return bounds;
		}
		return new BoundingBox(Math.min(bounds.minX(), (int) Math.floor(box[0])), Math.min(bounds.minY(), (int) Math.floor(box[1])),
			Math.min(bounds.minZ(), (int) Math.floor(box[2])), Math.max(bounds.maxX(), (int) Math.ceil(box[3]) - 1),
			Math.max(bounds.maxY(), (int) Math.ceil(box[4]) - 1), Math.max(bounds.maxZ(), (int) Math.ceil(box[5]) - 1));
	}

	/**
	 * Boîte des blocs agrandie aux volumes balayés des roues (WHEELS_DESIGN, risque 2 : jusqu'à 2,8 blocs sous une 3×3) : un vaisseau
	 * dont seules les roues entrent dans le champ de vision reste dessiné. Public : pivot et rayon de la caméra orbitale au volant
	 * ({@code OrbitTargets}, CAMERA_DESIGN décision 1).
	 */
	public static BoundingBox withWheels(ShipEntity ship, BoundingBox bounds) {
		ClientWheels.Wheels wheels = ClientWheels.of(ship.getId());
		double[] box = wheels == null ? null : wheels.bounds;
		if (box == null) {
			return bounds;
		}
		return new BoundingBox(Math.min(bounds.minX(), (int) Math.floor(box[0])), Math.min(bounds.minY(), (int) Math.floor(box[1])),
			Math.min(bounds.minZ(), (int) Math.floor(box[2])), Math.max(bounds.maxX(), (int) Math.ceil(box[3]) - 1),
			Math.max(bounds.maxY(), (int) Math.ceil(box[4]) - 1), Math.max(bounds.maxZ(), (int) Math.ceil(box[5]) - 1));
	}

	/** Boîte de toute pose interpolée entre deux poses ({@link ShipMeshSubmitter#renderBounds}). */
	static AABB renderBounds(ShipTransform from, ShipTransform to, BoundingBox bounds) {
		return ShipMeshSubmitter.renderBounds(from, to, bounds);
	}

	@Override
	public void extractRenderState(ShipEntity ship, ShipRenderState state, float partialTicks) {
		long start = System.nanoTime();
		try {
			extract(ship, state, partialTicks);
		} finally {
			ShipRenderStats.addExtract(System.nanoTime() - start);
		}
	}

	private void extract(ShipEntity ship, ShipRenderState state, float partialTicks) {
		super.extractRenderState(ship, state, partialTicks);
		state.sections = List.of();
		state.parts = List.of();
		state.inherited = null;
		state.inheritedLights = NO_LIGHTS;
		state.renderPose = null;
		state.frustum = null;
		if (!(ship.getClientExtension() instanceof ClientShipState client) || !(ship.level() instanceof ClientLevel level)) {
			return;
		}
		// Maillage : lots terminés installés, sections modifiées confiées aux fils de maillage (ou refaites ici en synchrone).
		ShipRenderStats.addMesh(client.mesh().update(ship, level));

		ShipTransform pose = client.renderTransform(partialTicks);
		Vector3dc position = pose.position();
		state.x = position.x();
		state.y = position.y();
		state.z = position.z();
		Quaterniondc rotation = pose.rotation();
		state.rotation.set((float) rotation.x(), (float) rotation.y(), (float) rotation.z(), (float) rotation.w());
		Vector3dc center = pose.centerOfMass();
		state.centerOfMass.set((float) center.x(), (float) center.y(), (float) center.z());
		if (state.shades.length != ShipLayerMesh.SHADE_COUNT) {
			state.shades = new float[ShipLayerMesh.SHADE_COUNT];
		}
		ShipMeshSubmitter.directionalShades(level.cardinalLighting(), rotation, state.shades);

		BoundingBox bounds = ship.getStorage().bounds();
		List<ShipRenderState.VisibleSection> visible = new ArrayList<>();
		for (ShipSectionMesh mesh : client.mesh().sections()) {
			if (lastFrustum != null && bounds != null && !lastFrustum.isVisible(ShipMeshSubmitter.sectionBounds(pose, mesh.sectionKey(), bounds))) {
				continue;
			}
			visible.add(new ShipRenderState.VisibleSection(mesh, client.sectionLight(mesh.sectionKey())));
		}
		state.sections = List.copyOf(visible);
		ShipMesh.Inherited inherited = client.mesh().inherited();
		if (inherited != null) {
			state.inherited = inherited;
			state.inheritedLights = inheritedLights(client, inherited);
		}
		// Pièces animées (P9, lot S : point d'accroche, vide tant qu'aucun lot n'y inscrit de rendu) : pose et champ de l'image.
		state.renderPose = pose;
		state.frustum = lastFrustum;
		state.parts = ShipPartRenderers.extract(ship, state, partialTicks);
	}

	@Override
	public void submit(ShipRenderState state, PoseStack poseStack, SubmitNodeCollector submitNodeCollector, CameraRenderState camera) {
		long start = System.nanoTime();
		List<ShipRenderState.VisibleSection> sections = state.sections;
		if (!sections.isEmpty() || !state.parts.isEmpty() || state.inherited != null) {
			ShipMeshSubmitter.pushLocalFrame(poseStack, state.rotation, state.centerOfMass);
			ShipPartRenderers.submit(state, poseStack, submitNodeCollector);
			ShipMeshSubmitter.submitSections(sections, state.shades, poseStack, submitNodeCollector, ShipRenderStats::addEmit);
			if (state.inherited != null) {
				ShipMeshSubmitter.submitInherited(state.inherited, state.inheritedLights, state.shades, poseStack, submitNodeCollector,
					ShipRenderStats::addEmit);
			}
			if (state.outlineColor != 0) {
				submitHalo(state, poseStack, submitNodeCollector);
			}
			poseStack.popPose();
		}
		ShipRenderStats.addExtract(System.nanoTime() - start);
		super.submit(state, poseStack, submitNodeCollector, camera);
	}

	/**
	 * Halo de la caméra (lot 5) : le vaisseau brille (cible cachée, M16 et K6 ; ou contour vanilla) → géométrie de contour de ses
	 * couches solide et découpée ({@link ShipMeshSubmitter#submitOutline}). Coupé avec un pack de shaders Iris (le type
	 * {@code OUTLINE} vanilla n'y est pas fiable) et au-delà du plafond de quads ; les deux cas sont comptés. Conséquence voulue
	 * (correction) : un vaisseau qui brille pour une raison vanilla (effet « Surbrillance », flèche spectrale, tag {@code Glowing})
	 * montre désormais son contour, couleur de son équipe, quel que soit le mode de caméra (vanilla compris), sous le même
	 * plafond ; avant le lot 5, sa géométrie (rendu personnalisé) n'écrivait jamais dans la cible de contour.
	 */
	private static void submitHalo(ShipRenderState state, PoseStack poseStack, SubmitNodeCollector submitNodeCollector) {
		if (ShaderPacks.inUse()) {
			CameraHalo.recordOutlineSkipped(true);
			return;
		}
		int quads = ShipMeshSubmitter.submitOutline(state.sections, state.inherited, state.outlineColor, poseStack, submitNodeCollector,
			CameraHalo::recordOutlineEmit);
		if (quads < 0) {
			CameraHalo.recordOutlineSkipped(false);
		} else if (quads > 0) {
			CameraHalo.recordOutline(quads);
		}
	}

	private static final int[] NO_LIGHTS = new int[0];

	/**
	 * Lumière monde des sections héritées : celle de la section du survivant où tombe le centre de chacune (les blocs de
	 * l'absorbé y sont désormais).
	 */
	private static int[] inheritedLights(ClientShipState client, ShipMesh.Inherited inherited) {
		int[] lights = new int[inherited.sections().size()];
		for (int i = 0; i < lights.length; i++) {
			long key = inherited.sections().get(i).sectionKey();
			Vec3 center = inherited.mapping().apply(new Vec3((SectionPos.x(key) << 4) + 8.0, (SectionPos.y(key) << 4) + 8.0,
				(SectionPos.z(key) << 4) + 8.0));
			lights[i] = client.sectionLight(SectionPos.asLong(SectionPos.blockToSectionCoord(center.x), SectionPos.blockToSectionCoord(center.y),
				SectionPos.blockToSectionCoord(center.z)));
		}
		return lights;
	}
}
