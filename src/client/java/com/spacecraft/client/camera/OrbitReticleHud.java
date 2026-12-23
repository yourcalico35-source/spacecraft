package com.spacecraft.client.camera;

import com.spacecraft.client.hud.HudPalette;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.client.ship.ShipTargeting;
import com.spacecraft.ship.ShipRaycast;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * Réticule projeté de la caméra orbitale ({@code CAMERA_DESIGN.md} décision 3) : la visée ne dépend pas de la caméra (elle part
 * de l'œil du personnage selon son regard ; le pilote vise dans l'axe du siège) et vanilla ne dessine aucun réticule à la
 * troisième personne. Une petite croix ambre marque donc, à l'écran, le point où porte la visée : bloc de vaisseau visé
 * ({@link ShipTargeting}), sinon cible vanilla ({@code Minecraft#hitResult}) ; raté : œil + regard × {@value #MISS_RANGE} ;
 * pilote aux commandes : œil du siège + avant × {@value #PILOT_RANGE}. À pied avec ψ = θ = 0, elle tombe au centre de l'écran.
 * Après le réticule vanilla, masquée par F1 et par F7 ({@code ModHud.gated}) ; réglage {@code camera.reticle}. Projection par la
 * matrice vue × projection de la caméra, dans des tampons préalloués.
 */
public final class OrbitReticleHud implements HudElement {
	private static final double MISS_RANGE = 64.0;
	private static final double PILOT_RANGE = 256.0;
	private static final int ARM = 3;
	private static final int SHADOW = 0x90000000;
	private final Matrix4f viewProjection = new Matrix4f();
	private final Vector4f clip = new Vector4f();
	/** Dernière croix dessinée (tests) : position et taille de l'interface, compteur d'images. */
	public static int lastX;
	public static int lastY;
	public static int lastGuiWidth;
	public static int lastGuiHeight;
	public static int drawn;

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		Minecraft minecraft = Minecraft.getInstance();
		Vec3 eye = OrbitCamera.eyePosition();
		if (minecraft.gui.hud.isHidden() || eye == null || !CameraSettings.reticle() || minecraft.player == null) {
			return;
		}
		double ax;
		double ay;
		double az;
		ShipRaycast.Hit ship = ShipTargeting.current();
		HitResult vanilla = minecraft.hitResult;
		// Aux commandes, ou drone commandé à distance (lot 4) : réticule dans l'axe du poste ou de la commande.
		if (PilotView.isCommanding()) {
			ax = eye.x + OrbitCamera.aimX() * PILOT_RANGE;
			ay = eye.y + OrbitCamera.aimY() * PILOT_RANGE;
			az = eye.z + OrbitCamera.aimZ() * PILOT_RANGE;
		} else if (ship != null) {
			ax = ship.location().x;
			ay = ship.location().y;
			az = ship.location().z;
		} else if (vanilla != null && vanilla.getType() != HitResult.Type.MISS) {
			ax = vanilla.getLocation().x;
			ay = vanilla.getLocation().y;
			az = vanilla.getLocation().z;
		} else {
			ax = eye.x + OrbitCamera.aimX() * MISS_RANGE;
			ay = eye.y + OrbitCamera.aimY() * MISS_RANGE;
			az = eye.z + OrbitCamera.aimZ() * MISS_RANGE;
		}
		Camera camera = minecraft.gameRenderer.mainCamera();
		Vec3 position = camera.position();
		camera.getViewRotationProjectionMatrix(viewProjection);
		clip.set((float) (ax - position.x), (float) (ay - position.y), (float) (az - position.z), 1.0F);
		viewProjection.transform(clip);
		if (clip.w <= 1.0e-4F) {
			// Derrière la caméra : pas de réticule.
			return;
		}
		float nx = clip.x / clip.w;
		float ny = clip.y / clip.w;
		if (Math.abs(nx) > 1.0F || Math.abs(ny) > 1.0F) {
			return;
		}
		int x = Math.round((nx + 1.0F) * 0.5F * graphics.guiWidth());
		int y = Math.round((1.0F - ny) * 0.5F * graphics.guiHeight());
		cross(graphics, x + 1, y + 1, SHADOW);
		cross(graphics, x, y, HudPalette.AMBER);
		lastX = x;
		lastY = y;
		lastGuiWidth = graphics.guiWidth();
		lastGuiHeight = graphics.guiHeight();
		drawn++;
	}

	/** Croix de {@value #ARM} pixels de bras autour de (x, y), centre vide. */
	private static void cross(GuiGraphicsExtractor graphics, int x, int y, int color) {
		graphics.fill(x - ARM, y, x - 1, y + 1, color);
		graphics.fill(x + 2, y, x + ARM + 1, y + 1, color);
		graphics.fill(x, y - ARM, x + 1, y - 1, color);
		graphics.fill(x, y + 2, x + 1, y + ARM + 1, color);
	}
}
