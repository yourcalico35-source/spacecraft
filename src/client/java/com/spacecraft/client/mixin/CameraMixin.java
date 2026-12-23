package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.spacecraft.client.camera.CameraOccluders;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.remote.ClientCameraView;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.remote.RemoteFrame;
import com.spacecraft.client.render.LevelEntityExtraction;
import com.spacecraft.client.ship.ShipCameraFrame;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import net.minecraft.util.Mth;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * M5 (P2b) et K4 (P3) — caméra liée à un vaisseau, avec roulis. Vanilla construit l'orientation depuis le lacet et le
 * tangage seuls ({@code setRotation}, roulis forcé à 0) ; pendant le pilotage ou la marche à bord, on la remplace par
 * l'orientation de rendu interpolée du vaisseau composée avec celle du siège ou du regard local, et on place l'œil au
 * point local (siège, ou pieds interpolés + hauteur d'œil lissée) transformé par cette même pose : pas de saccade
 * relative au vaisseau. La matrice de vue, le frustum de la caméra, le ciel et les billboards dérivent tous de
 * {@code rotation}. Fournisseurs : {@link ShipCameraFrame}. P6 (point 7), sans changement ici : en vol libre (jetpack en
 * apesanteur), l'orientation 3 axes du joueur remplace celle de vanilla, l'œil reste celui de vanilla ; la vue miroir garde
 * son demi-tour autour du haut de la caméra.
 *
 * <p>Garde bon marché (R6) : la caméra suit le joueur local et celui-ci est assis à un poste, attaché à un vaisseau ou en
 * orientation libre.
 *
 * <p>Même cible, P6 (point 7) : la tête de {@code extractRenderState}, appelée juste avant l'extraction du niveau (et, avec
 * un pack de shaders Iris, avant celle de la passe d'ombre), ouvre la fenêtre {@link LevelEntityExtraction} (données de
 * rendu du monde, jamais pour la poupée de l'inventaire). Sans garde : un booléen.
 *
 * <p>M5c (caméra orbitale, {@code CAMERA_DESIGN.md}) : juste après l'écriture de {@code detached} dans
 * {@code alignWithEntity}, l'orientation et la position de la première personne (vanilla, siège, pont, vol libre) sont
 * celles des crochets ci-dessus ; à la troisième personne, {@link OrbitCamera} en tire l'orientation et la position de la
 * caméra, écrites ici, puis la suite vanilla (vue miroir, recul {@code getMaxZoom}) est annulée. Garde : {@code !detached}
 * (première personne) → retour. Les {@code setRotation} de la caméra orbitale passent par {@code spacecraft$rigWriting} : le
 * crochet TAIL ne rejoue pas les effets de bord du fournisseur de vaisseau ({@code FreeOrientation.frame}, regard dérivé).
 * Caméra vanilla (réglage) ou caméra inactive : rien ne change, le recul s'arrête toujours sur les coques (pas sur les cases des
 * postes de commande du vaisseau piloté).
 */
@Mixin(Camera.class)
abstract class CameraMixin {
	@Shadow
	private @Nullable Entity entity;
	@Shadow
	@Final
	private Quaternionf rotation;
	@Shadow
	@Final
	private Vector3f forwards;
	@Shadow
	@Final
	private Vector3f up;
	@Shadow
	@Final
	private Vector3f left;
	@Shadow
	@Final
	private Minecraft minecraft;

	@Shadow
	private @Nullable Level level;
	@Shadow
	private Vec3 position;
	@Shadow
	private float eyeHeight;
	@Shadow
	private float eyeHeightOld;

	@Shadow
	private boolean detached;
	@Shadow
	private float xRot;
	@Shadow
	private float yRot;

	@Shadow
	protected abstract void setPosition(Vec3 position);

	@Shadow
	protected abstract void setRotation(float yRot, float xRot);

	@Unique
	private float spacecraft$partialTicks;
	/** Nombre d'appels à {@code setRotation} depuis le début de {@code alignWithEntity} (le 2ᵉ = vue miroir). */
	@Unique
	private int spacecraft$rotationCalls;
	/** La caméra orbitale écrit son orientation : le crochet TAIL de {@code setRotation} ne fait rien. */
	@Unique
	private boolean spacecraft$rigWriting;

	@Inject(method = "extractRenderState", at = @At("HEAD"))
	private void spacecraft$beginLevelExtraction(CameraRenderState cameraState, float cameraEntityPartialTicks, CallbackInfo ci) {
		LevelEntityExtraction.begin();
	}

	@Inject(method = "alignWithEntity", at = @At("HEAD"))
	private void spacecraft$beginAlign(float partialTicks, CallbackInfo ci) {
		spacecraft$partialTicks = partialTicks;
		spacecraft$rotationCalls = 0;
		// Mesure du fournisseur « vue déportée » (lot 4) : l'image précédente est close.
		RemoteFrame.beginFrame();
	}

	@Inject(method = "setRotation", at = @At("TAIL"))
	private void spacecraft$applyShipRotation(float yRot, float xRot, CallbackInfo ci) {
		if (spacecraft$rigWriting) {
			return;
		}
		int call = spacecraft$rotationCalls++;
		if (ShipCameraFrame.rotation(entity, spacecraft$partialTicks, rotation) == null) {
			return;
		}
		if (call > 0 && minecraft.options.getCameraType().isMirrored()) {
			// Vue de face (troisième personne inversée) : demi-tour autour de l'axe haut de la caméra.
			rotation.rotateY((float) Math.PI);
		}
		forwards.set(0.0F, 0.0F, -1.0F).rotate(rotation);
		up.set(0.0F, 1.0F, 0.0F).rotate(rotation);
		left.set(-1.0F, 0.0F, 0.0F).rotate(rotation);
		// Le bit « matrice de vue à recalculer » a déjà été posé par setRotation.
	}

	/**
	 * Recul de la troisième personne : vanilla ne l'arrête que sur les blocs du monde ({@code level.clip}) ; la caméra
	 * traverserait la coque d'un vaisseau. Mêmes huit rayons décalés de 0,1 que vanilla, contre les blocs des vaisseaux, sauf les
	 * cases des postes de commande du vaisseau où l'entité de la caméra est assise ({@link CameraOccluders#vanillaZoomHit}) : assis au
	 * poste de pilotage, le recul partait de l'œil, dans la verrière, et s'arrêtait à 0 bloc sur le poste lui-même. Il s'arrête
	 * maintenant sur la coque derrière le poste ; les postes des autres vaisseaux l'arrêtent toujours.
	 * Garde : le niveau contient des vaisseaux.
	 */
	@ModifyReturnValue(method = "getMaxZoom", at = @At("RETURN"))
	private float spacecraft$stopZoomAtShipHulls(float original) {
		if (level == null || ShipManager.get(level).size() == 0) {
			return original;
		}
		float distance = original;
		Vec3 back = new Vec3(forwards).scale(-1.0);
		// Vue déportée (lot 4) : le recul part de l'œil du drone, devant sa commande à distance ; le drone tient lieu de vaisseau piloté.
		ShipEntity piloted = RemoteFrame.isActive() ? ClientRemoteView.drone()
			: entity != null && entity.getVehicle() instanceof ShipEntity ship ? ship : null;
		for (int i = 0; i < 8; i++) {
			Vec3 from = position.add(((i & 1) * 2 - 1) * 0.1F, ((i >> 1 & 1) * 2 - 1) * 0.1F, ((i >> 2 & 1) * 2 - 1) * 0.1F);
			double hit = CameraOccluders.vanillaZoomHit(level, from, from.add(back.scale(distance)), piloted);
			if (hit < distance) {
				distance = (float) hit;
			}
		}
		return distance;
	}

	/**
	 * Zoom de la vue de caméra (REMOTE_CONTROL_DESIGN, lot 6) : champ de vision divisé par le zoom à la molette (×1 à ×20 :
	 * 70° → 3,5°). Garde : un booléen ({@code ClientCameraView#isActive}).
	 */
	@ModifyReturnValue(method = "calculateFov", at = @At("RETURN"))
	private float spacecraft$cameraZoom(float original) {
		return ClientCameraView.isActive() ? ClientCameraView.fov(original) : original;
	}

	/** Juste après la pose vanilla (rotation + position), avant le recul de la vue à la troisième personne. */
	@Inject(method = "alignWithEntity", at = @At(value = "FIELD", target = "Lnet/minecraft/client/Camera;detached:Z", opcode = Opcodes.PUTFIELD))
	private void spacecraft$applySeatPosition(float partialTicks, CallbackInfo ci) {
		Vec3 eye = ShipCameraFrame.eyePosition(entity, partialTicks, Mth.lerp(partialTicks, eyeHeightOld, eyeHeight));
		if (eye != null) {
			setPosition(eye);
		}
	}

	/**
	 * M5c : caméra orbitale à la troisième personne. Juste après l'écriture de {@code detached} (et après
	 * {@link #spacecraft$applySeatPosition}, injecté avant la même instruction) : orientation et position de la première personne
	 * en entrée, orientation et position de la caméra orbitale en sortie, suite vanilla annulée.
	 */
	@Inject(method = "alignWithEntity", at = @At(value = "FIELD", target = "Lnet/minecraft/client/Camera;detached:Z", opcode = Opcodes.PUTFIELD,
		shift = At.Shift.AFTER), cancellable = true)
	private void spacecraft$orbitCamera(float partialTicks, CallbackInfo ci) {
		if (!detached) {
			OrbitCamera.deactivate();
			return;
		}
		if (!OrbitCamera.update((Camera) (Object) this, entity, level, position, rotation, yRot, xRot, partialTicks)) {
			return;
		}
		// Angles cohérents avec l'avant final (frustum des sections, état de rendu), puis orientation complète (roulis compris).
		spacecraft$rigWriting = true;
		try {
			setRotation(OrbitCamera.cameraYaw(), OrbitCamera.cameraPitch());
		} finally {
			spacecraft$rigWriting = false;
		}
		OrbitCamera.cameraRotation(rotation);
		forwards.set(0.0F, 0.0F, -1.0F).rotate(rotation);
		up.set(0.0F, 1.0F, 0.0F).rotate(rotation);
		left.set(-1.0F, 0.0F, 0.0F).rotate(rotation);
		setPosition(OrbitCamera.cameraPosition());
		ci.cancel();
	}
}
