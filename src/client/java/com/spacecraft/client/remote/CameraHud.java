package com.spacecraft.client.remote;

import com.spacecraft.client.hud.GpsHudElement;
import com.spacecraft.client.hud.HudPalette;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.network.payload.CameraViewPayload;
import com.spacecraft.remote.camera.CameraRef;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/**
 * Superposition de la vue de caméra (REMOTE_CONTROL_DESIGN, lot 6, étape 6) : réticule (quatre équerres ambre autour du centre, qui se
 * resserrent avec le zoom) et, en haut à droite, le panneau de la caméra : nom, charge de balayage sur son plafond (barre), zoom, cible
 * verrouillée (nom ou « point fixe », distance depuis l'œil de la caméra, secondes restantes) et touches (caméras précédente et
 * suivante, verrouiller, Maj pour sortir). Lot 6B, vue liée par antenne : sous le titre, la construction de la caméra (« Liaison… »
 * tant que le client ne la connaît pas : chunk ou vaisseau en route), la distance du corps à l'antenne qui relie sur sa portée et la
 * barre de signal (1 − distance / portée). Style {@link HudPalette}. Rien hors vue, ni HUD masqué (F1).
 */
public final class CameraHud implements HudElement {
	private static final int ROWS = 6;
	/** Lignes de la liaison d'une vue liée (lot 6B) : construction, distance sur portée, signal. */
	private static final int LINK_ROWS = 3;
	/** Signal faible (fraction de la portée restante) : distance et barre au rouge. */
	private static final double WEAK = 0.2;
	/** Demi-côté du réticule sans zoom, et au zoom maximal (px). */
	private static final int RETICLE_WIDE = 14;
	private static final int RETICLE_TIGHT = 7;
	/** Longueur des branches des équerres (px). */
	private static final int ARM = 4;
	/** Charge faible (fraction du plafond) : la barre passe au rouge. */
	private static final double LOW = 0.1;
	/** Images où la superposition a été dessinée (tests). */
	public static int drawn;

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		Minecraft minecraft = Minecraft.getInstance();
		if (!ClientCameraView.isActive() || minecraft.player == null || minecraft.gui.hud.isHidden()) {
			return;
		}
		drawn++;
		Font font = minecraft.font;
		reticle(graphics, graphics.guiWidth() / 2, graphics.guiHeight() / 2);
		int x0 = graphics.guiWidth() - HudPalette.WIDTH - HudPalette.MARGIN;
		int y0 = HudPalette.MARGIN;
		Component title = Component.translatable("hud.spacecraft.camera.title", ClientCameraView.name());
		boolean linked = ClientCameraView.linked();
		HudPalette.panel(graphics, font, x0, y0, HudPalette.panelHeight(linked ? ROWS + LINK_ROWS : ROWS),
			Component.literal(LogicUi.trim(font, title.getString(), HudPalette.WIDTH - 10)));
		int y = y0 + HudPalette.TITLE + HudPalette.PADDING;
		if (linked) {
			y = link(graphics, font, x0, y);
		}
		int max = ClientCameraView.max();
		int charge = ClientCameraView.charge();
		double fraction = max > 0 ? charge / (double) max : 0.0;
		int color = fraction > LOW ? HudPalette.AMBER : HudPalette.BAD;
		row(graphics, font, x0, y, Component.translatable("hud.spacecraft.camera.charge"),
			Component.literal(GpsHudElement.formatDistance(charge) + " / " + GpsHudElement.formatDistance(max)), color);
		y += HudPalette.ROW;
		HudPalette.bar(graphics, x0 + HudPalette.PADDING, y + 1, HudPalette.WIDTH - 2 * HudPalette.PADDING, fraction, color);
		y += HudPalette.ROW - 3;
		row(graphics, font, x0, y, Component.translatable("hud.spacecraft.camera.zoom"),
			Component.literal(String.format(Locale.ROOT, "×%.1f", ClientCameraView.zoom())), HudPalette.AMBER);
		y += HudPalette.ROW;
		CameraViewPayload.Target target = ClientCameraView.target();
		Vec3 position = ClientCameraView.targetPosition();
		Vec3 eye = RemoteFrame.lastEye();
		if (target.present() && position != null) {
			// Vaisseau sans nom transmis (autre équipage, revue du lot 6) : « Vaisseau ».
			String name = target.kind() != CameraViewPayload.Target.SHIP ? Component.translatable("hud.spacecraft.camera.point").getString()
				: target.name().isEmpty() ? Component.translatable("hud.spacecraft.camera.ship").getString() : target.name();
			String distance = eye == null ? "" : " " + GpsHudElement.formatDistance(eye.distanceTo(position));
			String value = LogicUi.trim(font, name, 70) + distance + " · " + ClientCameraView.targetSecondsLeft() + " s";
			row(graphics, font, x0, y, Component.translatable("hud.spacecraft.camera.target"), Component.literal(value), HudPalette.AMBER);
		} else {
			row(graphics, font, x0, y, Component.translatable("hud.spacecraft.camera.target"), Component.translatable("hud.spacecraft.camera.none"),
				HudPalette.LABEL);
		}
		y += HudPalette.ROW;
		keys(graphics, font, x0, y, Component.translatable("hud.spacecraft.camera.switch"),
			ModKeyMappings.CAMERA_PREV.getTranslatedKeyMessage().getString() + " " + ModKeyMappings.CAMERA_NEXT.getTranslatedKeyMessage().getString());
		y += HudPalette.ROW;
		keys(graphics, font, x0, y, Component.translatable("hud.spacecraft.camera.lock_exit"),
			ModKeyMappings.CAMERA_LOCK.getTranslatedKeyMessage().getString() + " · " + minecraft.options.keyShift.getTranslatedKeyMessage().getString());
	}

	/** Liaison d'une vue liée (lot 6B) : construction ou « Liaison… », distance du corps à l'antenne sur sa portée, signal ; y suivant. */
	private static int link(GuiGraphicsExtractor graphics, Font font, int x0, int y) {
		CameraViewPayload.Link link = ClientCameraView.link();
		Component label = Component.translatable("hud.spacecraft.camera.link");
		if (!ClientCameraView.cameraKnown()) {
			row(graphics, font, x0, y, label, Component.translatable("hud.spacecraft.camera.linking"), HudPalette.AMBER);
		} else {
			// Nom caché (antenne hors de l'équipage, revue du lot 6B, I-6) ou absent : « Vaisseau » ou « Station » selon la caméra.
			String construction = !link.construction().isEmpty() ? link.construction()
				: Component.translatable(ClientCameraView.camera() instanceof CameraRef.Ship ? "hud.spacecraft.camera.ship"
					: "gui.spacecraft.remote.station").getString();
			int room = HudPalette.WIDTH - 3 * HudPalette.PADDING - font.width(label);
			row(graphics, font, x0, y, label, Component.literal(LogicUi.trim(font, construction, Math.max(10, room))), HudPalette.AMBER);
		}
		y += HudPalette.ROW;
		int range = link.range();
		double distance = link.distance();
		double signal = range > 0 ? Math.max(0.0, 1.0 - distance / range) : 0.0;
		int color = signal > WEAK ? HudPalette.AMBER : HudPalette.BAD;
		String value = GpsHudElement.formatDistance(distance) + (range > 0 ? " / " + GpsHudElement.formatDistance(range) : "");
		row(graphics, font, x0, y, Component.translatable("hud.spacecraft.remote.distance"), Component.literal(value), color);
		y += HudPalette.ROW;
		graphics.text(font, Component.translatable("hud.spacecraft.camera.signal"), x0 + HudPalette.PADDING, y, HudPalette.LABEL, false);
		HudPalette.bar(graphics, x0 + 62, y + 2, HudPalette.WIDTH - 62 - HudPalette.PADDING, signal, color);
		return y + HudPalette.ROW;
	}

	/** Ligne d'aide des touches : libellé à gauche, touches à droite (coupées si elles débordent). */
	private static void keys(GuiGraphicsExtractor graphics, Font font, int x0, int y, Component label, String keys) {
		graphics.text(font, label, x0 + HudPalette.PADDING, y, HudPalette.LABEL, false);
		int room = HudPalette.WIDTH - 3 * HudPalette.PADDING - font.width(label);
		Component value = Component.literal(LogicUi.trim(font, keys, Math.max(10, room)));
		graphics.text(font, value, x0 + HudPalette.WIDTH - HudPalette.PADDING - font.width(value), y, HudPalette.AMBER_DIM, false);
	}

	/** Quatre équerres autour de ({@code cx}, {@code cy}), resserrées avec le zoom. */
	private static void reticle(GuiGraphicsExtractor graphics, int cx, int cy) {
		float t = (ClientCameraView.zoomStep()) / (float) (ClientCameraView.ZOOM_STEPS - 1);
		int half = Math.round(RETICLE_WIDE + (RETICLE_TIGHT - RETICLE_WIDE) * t);
		int color = HudPalette.AMBER;
		for (int sx = -1; sx <= 1; sx += 2) {
			for (int sy = -1; sy <= 1; sy += 2) {
				int x = cx + sx * half;
				int y = cy + sy * half;
				// Branche horizontale puis verticale, tournées vers le centre.
				int hx0 = sx < 0 ? x : x - ARM + 1;
				graphics.fill(hx0, y, hx0 + ARM, y + 1, color);
				int vy0 = sy < 0 ? y : y - ARM + 1;
				graphics.fill(x, vy0, x + 1, vy0 + ARM, color);
			}
		}
	}

	private static void row(GuiGraphicsExtractor graphics, Font font, int x0, int y, Component label, Component value, int color) {
		graphics.text(font, label, x0 + HudPalette.PADDING, y, HudPalette.LABEL, false);
		graphics.text(font, value, x0 + HudPalette.WIDTH - HudPalette.PADDING - font.width(value), y, color, false);
	}
}
