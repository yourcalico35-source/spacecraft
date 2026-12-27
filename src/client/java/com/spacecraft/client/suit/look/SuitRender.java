package com.spacecraft.client.suit.look;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.spacecraft.client.suit.look.model.CockpitFit;
import com.spacecraft.client.suit.look.model.FoldPlate;
import com.spacecraft.client.suit.look.model.HelmetFold;
import com.spacecraft.client.suit.look.model.Material;
import com.spacecraft.client.suit.look.model.PieceModel;
import com.spacecraft.client.suit.look.model.Quad;
import com.spacecraft.client.suit.look.model.SuitModels;
import com.spacecraft.survival.look.Marking;
import com.spacecraft.survival.look.PieceLook;
import com.spacecraft.survival.look.SuitLook;
import com.spacecraft.survival.look.SuitSlot;
import com.spacecraft.survival.look.SuitStatus;
import com.spacecraft.survival.look.VisorLook;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Dessine la tenue, os par os, sur la pose déjà calculée du joueur (docs/SUIT_LOOK_DESIGN.md). Moins de détails avec la distance
 * ({@link Detail}) : une tenue entière coûte jusqu'à 1 250 faces, redessinées à chaque image pour chaque joueur visible.
 */
public final class SuitRender {
	/** Ce qui se dessine selon la distance à la caméra, ramenée au grossissement de la vue. */
	public enum Detail {
		FULL,
		/** À partir de 24 blocs : ni accessoires, ni flammes, ni marquage. */
		PLAIN,
		/** À partir de 48 blocs : les pavés principaux seulement. */
		FAR;

		private static final double PLAIN_FROM = 24.0;
		private static final double FAR_FROM = 48.0;

		/**
		 * @param distanceSq distance à la caméra, au carré
		 * @param zoom       grossissement de la vue ({@link #zoom}) : à 100 blocs dans une longue-vue ×10, un joueur est vu comme à 10
		 */
		public static Detail at(double distanceSq, double zoom) {
			double seen = distanceSq / (zoom * zoom);
			return seen > FAR_FROM * FAR_FROM ? FAR : seen > PLAIN_FROM * PLAIN_FROM ? PLAIN : FULL;
		}

		/**
		 * Grossissement d'une vue de champ {@code fov} pour un joueur dont le réglage est {@code normalFov} (degrés, verticaux). Au moins
		 * 1 : la course élargit le champ, elle ne doit pas faire perdre des détails aux joueurs proches.
		 */
		public static double zoom(double normalFov, double fov) {
			return Math.max(1.0, Math.tan(Math.toRadians(normalFov) / 2.0) / Math.tan(Math.toRadians(fov) / 2.0));
		}
	}

	/**
	 * Tenue d'un joueur pour une image, photographiée à l'extraction.
	 *
	 * @param visorOpen 0 fermée, 1 relevée (casque repliable : 0 formé, 1 replié)
	 * @param glass     couleur de la vitre (ARGB), buée comprise
	 * @param lights    couleur des voyants (0xRRGGBB), alarme d'oxygène comprise
	 * @param thrust    force des flammes, de 0 à 1
	 * @param cape      angle de la cape avec le dos, en degrés
	 * @param seated    assis à un poste : le dossier est là où seraient le sac et ce qui dépasse, ils ne se dessinent pas
	 * @param cockpit   assis au poste de pilotage fermé : la tenue s'y tasse ({@link CockpitFit})
	 * @param outline   couleur du contour (joueur brillant ou visé par une caméra), 0 sans contour
	 */
	public record State(SuitLook look, float visorOpen, int glass, int lights, float thrust, float cape, Detail detail, boolean seated,
		boolean cockpit, int outline) {
		static State of(SuitLook look, float visorOpen, SuitStatus.Oxygen oxygen, float fog, float thrust) {
			return new State(look, visorOpen, glassColor(look.visor(), fog), lightColor(look, oxygen), thrust, CAPE_REST, Detail.FULL, false, false, 0);
		}

		/** Une tenue au repos, visière fermée : vignettes. */
		static State still(SuitLook look) {
			return of(look, 0.0F, SuitStatus.Oxygen.GOOD, 0.0F, 0.0F);
		}

		public State seen(float capeAngle, Detail shown, boolean isSeated) {
			return new State(look, visorOpen, glass, lights, thrust, capeAngle, shown, isSeated, false, 0);
		}

		/** La même, au poste de pilotage fermé. */
		State inCockpit() {
			return new State(look, visorOpen, glass, lights, thrust, cape, detail, true, true, outline);
		}

		/** La même, entourée de cette couleur. */
		State outlined(int color) {
			return new State(look, visorOpen, glass, lights, thrust, cape, detail, seated, cockpit, color);
		}
	}

	public static final RenderStateDataKey<State> KEY = RenderStateDataKey.create(() -> "spacecraft:suit_look");

	/** Une cape pend un peu en arrière, pour ne pas traverser les jambes. */
	public static final float CAPE_REST = 6.0F;
	private static final float CAPE_HINGE_Z = 3.0F / 16.0F;
	private static final int CLEAR_GLASS = 0x40BFE4F2;
	private static final int FOG = 0xF0E4EEF2;
	private static final int LOW_LIGHTS = 0xFF8A1E;
	private static final int CRITICAL_LIGHTS = 0xFF2A20;
	private static final int CRITICAL_LIGHTS_DIM = 0x5A0A08;
	private static final long BLINK_MILLIS = 350L;
	/** Yeux du casque repliable derrière une visière transparente, qui n'a pas de couleur à leur donner. */
	private static final int RED_EYES = 0xFF2418;
	/** Une plaque qui se replie éclaire d'elle-même à partir de cette part de couleur chaude. */
	private static final float GLOWING_HEAT = 0.15F;
	private static final float HINGE_Y = -4.6F / 16.0F;
	private static final float HINGE_Z = -0.5F / 16.0F;
	private static final float OPEN_ANGLE = (float) Math.toRadians(-94.0);
	/** À mi-course, la visière s'écarte un peu pour ne pas traverser l'angle du casque. */
	private static final float SWING_OUT = 0.16F;
	/** Une flamme plus longue que cela (blocs) est le cœur, plus clair. */
	private static final float FLAME_CORE = 6.0F / 16.0F;

	private SuitRender() {
	}

	private static int glassColor(VisorLook visor, float fog) {
		int glass = switch (visor.type()) {
			case CLEAR -> CLEAR_GLASS;
			case OPAQUE -> ARGB.opaque(visor.color());
			case TINTED -> ARGB.color(visor.opacity() * 255 / 100, visor.color());
		};
		return fog <= 0.0F ? glass : ARGB.srgbLerp(fog * 0.75F, glass, FOG);
	}

	private static int lightColor(SuitLook look, SuitStatus.Oxygen oxygen) {
		return switch (oxygen) {
			case GOOD -> look.lights();
			case LOW -> LOW_LIGHTS;
			case CRITICAL -> Util.getMillis() / BLINK_MILLIS % 2L == 0L ? CRITICAL_LIGHTS : CRITICAL_LIGHTS_DIM;
		};
	}

	/** Couleur d'une matière de cette pièce (ARGB). */
	static int color(Material material, PieceLook piece, State state) {
		return switch (material) {
			case MAIN -> ARGB.opaque(piece.main());
			case DETAIL -> ARGB.opaque(piece.detail());
			case GLASS -> state.glass;
			case GLOW, FLAME -> ARGB.opaque(state.lights);
			case EYES -> ARGB.opaque(state.look.visor().type() == VisorLook.Type.CLEAR ? RED_EYES : state.look.visor().color());
			case FABRIC, METAL -> ARGB.opaque(material.fixedColor());
		};
	}

	static void submitAll(SuitBones bones, State state, PoseStack poseStack, SubmitNodeCollector collector, int light, int overlay) {
		for (SuitSlot slot : SuitSlot.ALL) {
			if (slot != SuitSlot.ACCESSORY && !(slot == SuitSlot.BACKPACK && state.seated)) {
				submitSlot(bones.of(slot), slot, state, poseStack, collector, light, overlay);
			}
		}
		if (state.detail != Detail.FULL) {
			return;
		}
		if (!state.seated) {
			PieceLook accessories = state.look.piece(SuitSlot.ACCESSORY);
			for (int i = 0; i < SuitSlot.ACCESSORY.models(); i++) {
				if (state.look.wears(i)) {
					poseStack.pushPose();
					bones.ofAccessory(i).translateAndRotate(poseStack);
					submitPart(SuitModels.get(SuitSlot.ACCESSORY, i).fixed(), accessories, null, state, poseStack, collector, light, overlay);
					poseStack.popPose();
				}
			}
		}
		// Au poste fermé, le pupitre cache la poitrine et le texte se confondrait avec sa plaque tassée.
		if (!state.cockpit) {
			submitMarking(bones.body(), state, poseStack, collector, light, overlay);
		}
	}

	public static void submitSlot(ModelPart bone, SuitSlot slot, State state, PoseStack poseStack, SubmitNodeCollector collector, int light, int overlay) {
		PieceLook piece = state.look.piece(slot);
		int index = slot.modelOf(piece.choice());
		if (index < 0) {
			return;
		}
		PieceModel model = SuitModels.get(slot, index);
		CockpitFit fit = state.cockpit ? CockpitFit.of(slot) : null;
		poseStack.pushPose();
		bone.translateAndRotate(poseStack);
		submitPart(model.fixed(), piece, fit, state, poseStack, collector, light, overlay);
		// Une visière relevée passerait à travers le toit du poste : elle y rentre dans le casque.
		if (!model.moving().isEmpty() && (fit == null || state.visorOpen == 0.0F)) {
			poseStack.pushPose();
			if (slot == SuitSlot.BACKPACK) {
				swingCape(poseStack, state.cape);
			} else {
				openVisor(poseStack, state.visorOpen);
			}
			submitPart(model.moving(), piece, fit, state, poseStack, collector, light, overlay);
			poseStack.popPose();
		}
		if (!model.folding().isEmpty()) {
			submitFold(model.folding(), piece, fit, state, poseStack, collector, light, overlay);
		}
		if (!model.flames().isEmpty() && state.thrust > 0.01F && state.detail == Detail.FULL) {
			submitFlames(model.flames(), piece, state, poseStack, collector);
		}
		poseStack.popPose();
	}

	private static void openVisor(PoseStack poseStack, float open) {
		float out = 1.0F + SWING_OUT * Mth.sin(Mth.PI * open);
		poseStack.translate(0.0F, HINGE_Y, HINGE_Z);
		poseStack.mulPose(Axis.XP.rotation(OPEN_ANGLE * open));
		poseStack.scale(1.0F, out, out);
		poseStack.translate(0.0F, -HINGE_Y, -HINGE_Z);
	}

	private static void swingCape(PoseStack poseStack, float angle) {
		poseStack.translate(0.0F, 0.0F, CAPE_HINGE_Z);
		poseStack.mulPose(Axis.XP.rotationDegrees(angle));
		poseStack.translate(0.0F, 0.0F, -CAPE_HINGE_Z);
	}

	private static void submitPart(PieceModel.Part part, PieceLook piece, @Nullable CockpitFit fit, State state, PoseStack poseStack,
		SubmitNodeCollector collector, int light, int overlay) {
		boolean far = state.detail == Detail.FAR;
		int solid = far ? part.farSolid() : part.solid().size();
		int glass = far ? part.farGlass() : part.glass().size();
		boolean seeThrough = ARGB.alpha(state.glass) != 255;
		if (solid > 0 || glass > 0 && !seeThrough) {
			RenderType type = RenderTypes.entitySolid(SuitTextures.texture(piece.finish()));
			collector.submitCustomGeometry(poseStack, type, (pose, buffer) -> {
				emit(part.solid(), solid, piece, fit, state, 0, pose, buffer, light, overlay);
				if (!seeThrough) {
					emit(part.glass(), glass, piece, fit, state, 0, pose, buffer, light, overlay);
				}
			});
		}
		if (glass > 0 && seeThrough) {
			// Après le corps et le casque, pour que le visage reste visible derrière la vitre.
			RenderType type = RenderTypes.entityTranslucent(SuitTextures.texture(piece.finish()));
			collector.order(1).submitCustomGeometry(poseStack, type,
				(pose, buffer) -> emit(part.glass(), glass, piece, fit, state, 0, pose, buffer, light, overlay));
		}
		if (state.outline != 0 && solid + glass > 0) {
			// Comme l'armure de Minecraft : la forme est redessinée dans l'image des contours, seulement pour un joueur qui en a un.
			// Type de la vitre : dessiné des deux côtés, sans quoi une visière relevée, vue par l'intérieur, serait un trou.
			RenderTypes.entityTranslucent(SuitTextures.texture(piece.finish())).outline().ifPresent(type ->
				collector.submitCustomGeometry(poseStack, type, (pose, buffer) -> {
					emit(part.solid(), solid, piece, fit, state, state.outline, pose, buffer, light, overlay);
					emit(part.glass(), glass, piece, fit, state, state.outline, pose, buffer, light, overlay);
				}));
		}
	}

	/**
	 * Écrit les {@code count} premières faces, sans rien allouer par face.
	 *
	 * @param flat couleur de toutes les faces (contour), ou 0 pour celles de la tenue
	 */
	private static void emit(List<Quad> quads, int count, PieceLook piece, @Nullable CockpitFit fit, State state, int flat, PoseStack.Pose pose,
		VertexConsumer buffer, int light, int overlay) {
		Matrix4f matrix = pose.pose();
		Vector3f normal = new Vector3f();
		Vector3f at = new Vector3f();
		for (int q = 0; q < count; q++) {
			Quad quad = quads.get(q);
			int color = flat != 0 ? flat : color(quad.material(), piece, state);
			int lit = quad.material().shines() ? LightCoordsUtil.FULL_BRIGHT : light;
			pose.transformNormal(quad.normalX(), quad.normalY(), quad.normalZ(), normal);
			for (int i = 0; i < 4; i++) {
				if (fit == null) {
					matrix.transformPosition(quad.x(i), quad.y(i), quad.z(i), at);
				} else {
					matrix.transformPosition(fit.x(quad.x(i)), fit.y(quad.y(i)), fit.z(quad.z(i)), at);
				}
				buffer.addVertex(at.x, at.y, at.z, color, quad.u(i), quad.v(i), overlay, lit, normal.x, normal.y, normal.z);
			}
		}
	}

	/** Casque repliable : d'un bloc tant qu'il est formé, plaque par plaque pendant qu'il se replie, rien une fois replié. */
	private static void submitFold(PieceModel.Fold fold, PieceLook piece, @Nullable CockpitFit fit, State state, PoseStack poseStack,
		SubmitNodeCollector collector, int light, int overlay) {
		if (state.visorOpen <= 0.0F) {
			submitPart(fold.formed(), piece, fit, state, poseStack, collector, light, overlay);
			return;
		}
		if (state.visorOpen >= 1.0F) {
			return;
		}
		List<FoldPlate> plates = state.detail == Detail.FAR ? fold.farPlates() : fold.plates();
		// Dessinées des deux côtés : entre les plaques écartées, on voit l'intérieur de celles d'en face.
		RenderType type = RenderTypes.entityCutout(SuitTextures.texture(piece.finish()));
		collector.submitCustomGeometry(poseStack, type, (pose, buffer) -> emitFold(plates, piece, fit, state, 0, pose, buffer, light, overlay));
		if (state.outline != 0) {
			type.outline().ifPresent(outline -> collector.submitCustomGeometry(poseStack, outline,
				(pose, buffer) -> emitFold(plates, piece, fit, state, state.outline, pose, buffer, light, overlay)));
		}
	}

	/** Écrit les plaques encore visibles, sans rien allouer par plaque ; {@code flat} comme pour {@link #emit}. */
	private static void emitFold(List<FoldPlate> plates, PieceLook piece, @Nullable CockpitFit fit, State state, int flat, PoseStack.Pose pose,
		VertexConsumer buffer, int light, int overlay) {
		Matrix4f matrix = pose.pose();
		Vector3f normal = new Vector3f();
		Vector3f at = new Vector3f();
		int hot = ARGB.srgbLerp(0.35F, ARGB.opaque(state.lights), 0xFFFFFFFF);
		for (int p = 0; p < plates.size(); p++) {
			FoldPlate plate = plates.get(p);
			float formed = plate.formed(state.visorOpen);
			if (formed <= HelmetFold.GONE) {
				continue;
			}
			Quad face = plate.face();
			float heat = HelmetFold.heat(formed);
			int color = flat != 0 ? flat : ARGB.srgbLerp(heat, color(face.material(), piece, state), hot);
			int lit = heat > GLOWING_HEAT || face.material().shines() ? LightCoordsUtil.FULL_BRIGHT : light;
			// Au poste fermé, les plaques glissent sans se soulever : la coque est au plus près du casque.
			float lift = fit == null ? HelmetFold.lift(formed) : 0.0F;
			pose.transformNormal(face.normalX(), face.normalY(), face.normalZ(), normal);
			for (int i = 0; i < 4; i++) {
				float x = plate.x(i, formed, lift);
				float y = plate.y(i, formed, lift);
				float z = plate.z(i, formed, lift);
				if (fit == null) {
					matrix.transformPosition(x, y, z, at);
				} else {
					matrix.transformPosition(fit.x(x), fit.y(y), fit.z(z), at);
				}
				buffer.addVertex(at.x, at.y, at.z, color, plate.u(i, formed), plate.v(i, formed), overlay, lit, normal.x, normal.y, normal.z);
			}
		}
	}

	/** Flammes qui vacillent, vives à la tuyère et transparentes au bout. */
	private static void submitFlames(List<Quad> flames, PieceLook piece, State state, PoseStack poseStack, SubmitNodeCollector collector) {
		float time = Util.getMillis() % 100000L / 1000.0F;
		float length = state.thrust * (0.85F + 0.15F * Mth.sin(time * 47.0F) + 0.10F * Mth.sin(time * 83.0F));
		int outer = ARGB.srgbLerp(0.15F, ARGB.opaque(state.lights), 0xFFFFFFFF);
		int nozzle = (int) (200 * state.thrust);
		RenderType type = RenderTypes.entityTranslucentEmissive(SuitTextures.texture(piece.finish()));
		collector.order(1).submitCustomGeometry(poseStack, type, (pose, buffer) -> {
			Matrix4f matrix = pose.pose();
			Vector3f normal = new Vector3f();
			Vector3f at = new Vector3f();
			for (int q = 0; q < flames.size(); q++) {
				Quad quad = flames.get(q);
				// Une flamme n'est pas inclinée : son premier coin est en haut, le troisième en bas.
				float top = quad.y(0);
				int color = quad.y(2) - top > FLAME_CORE ? 0xFFFFFFFF : outer;
				pose.transformNormal(quad.normalX(), quad.normalY(), quad.normalZ(), normal);
				for (int i = 0; i < 4; i++) {
					boolean end = i >= 2;
					float y = end ? top + (quad.y(i) - top) * length : top;
					matrix.transformPosition(quad.x(i), y, quad.z(i), at);
					buffer.addVertex(at.x, at.y, at.z, ARGB.color(end ? 0 : nozzle, color), quad.u(i), quad.v(i), OverlayTexture.NO_OVERLAY,
						LightCoordsUtil.FULL_BRIGHT, normal.x, normal.y, normal.z);
				}
			}
		});
	}

	private static void submitMarking(ModelPart body, State state, PoseStack poseStack, SubmitNodeCollector collector, int light, int overlay) {
		SuitLook look = state.look;
		Marking marking = look.marking();
		if (marking.text().isBlank()) {
			return;
		}
		PieceLook paint = look.piece(SuitSlot.TORSO);
		int torso = paint.choice();
		int back = look.piece(SuitSlot.BACKPACK).choice();
		poseStack.pushPose();
		body.translateAndRotate(poseStack);
		if (marking.chest()) {
			boolean over = SuitModels.wearsBandolier(look) && !state.seated;
			submitPart(SuitModels.chestPlate(torso, over).fixed(), paint, null, state, poseStack, collector, light, overlay);
			submitText(marking, false, SuitModels.chestTop(torso) + 1.1F, SuitModels.chestDepth(torso, over), 6.1F, 1.7F, poseStack, collector, light);
		}
		if (marking.back() && !state.seated) {
			if (back == SuitModels.CAPE_CHOICE) {
				swingCape(poseStack, state.cape);
			}
			submitPart(SuitModels.backPlate(back).fixed(), paint, null, state, poseStack, collector, light, overlay);
			submitText(marking, true, SuitModels.backTop(back) + 1.2F, SuitModels.backDepth(back), 6.3F, 2.0F, poseStack, collector, light);
		}
		poseStack.popPose();
	}

	/** Écrit le texte, centré et ajusté à la plaque (mesures en unités de modèle). */
	private static void submitText(Marking marking, boolean back, float centerY, float depth, float maxWidth, float maxHeight, PoseStack poseStack,
		SubmitNodeCollector collector, int light) {
		Font font = Minecraft.getInstance().font;
		Component text = Component.literal(marking.text());
		int width = Math.max(1, font.width(text) - 1);
		float scale = Math.min(maxHeight / 7.0F, maxWidth / width) / 16.0F;
		poseStack.pushPose();
		poseStack.translate(0.0F, centerY / 16.0F, (depth + (back ? 0.04F : -0.04F)) / 16.0F);
		if (back) {
			poseStack.mulPose(Axis.YP.rotation(Mth.PI));
		}
		poseStack.scale(scale, scale, -scale);
		collector.order(1).submitText(poseStack, -width / 2.0F, -3.5F, text.getVisualOrderText(), false, Font.DisplayMode.POLYGON_OFFSET, light,
			ARGB.opaque(marking.color()), 0, 0);
		poseStack.popPose();
	}
}
