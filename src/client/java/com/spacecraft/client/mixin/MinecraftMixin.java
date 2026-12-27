package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.platform.InputConstants;
import com.spacecraft.client.ModUiScale;
import com.spacecraft.client.camera.CameraHalo;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientToolbar;
import com.spacecraft.client.remote.ClientCameraView;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.remote.RemoteBodyKeys;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.client.ship.ShipBreakController;
import com.spacecraft.client.ship.ShipTargeting;
import com.spacecraft.client.suit.FreeOrientation;
import com.spacecraft.ship.ShipRaycast;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * M8, M9 et M10 (P2b), étendus en K5 (P3) — entrées liées aux vaisseaux.
 * <ul>
 *   <li>K5a (M9) {@code pick} (TAIL) : visée des blocs de vaisseau ; plus proche que la cible vanilla, elle la remplace
 *       par un « raté » (pas de casse ni d'utilisation du monde à travers une coque). Garde : vaisseaux dans le niveau.</li>
 *   <li>K5b {@code startAttack} (HEAD) : clic gauche sur un bloc de vaisseau visé, début de casse.</li>
 *   <li>K5c {@code continueAttack} (HEAD) : bouton tenu, casse progressive ; relâché, abandon (vanilla continue). P9 (lot 2) :
 *       gâchette d'un équipement du poste tenue, rien n'est cassé (annulé).</li>
 *   <li>K5d (M8) {@code startUseItem} (HEAD) : clic droit sur un bloc de vaisseau visé : utiliser le bloc ou poser le bloc
 *       tenu ; sinon (objet à utiliser, outil de vaisseau comme le convertisseur de grille), vanilla utilise l'objet
 *       comme sur une cible vide. Une seule action par clic, pas une par main.</li>
 *   <li>M10 {@code handleKeybinds} : pendant le pilotage, Q/E (roulis) ne jettent pas l'objet et n'ouvrent pas
 *       l'inventaire, et C (descendre) + chiffre choisit l'emplacement au lieu de sauvegarder la barre d'outils.
 *       Garde : le joueur est le pilote aux commandes (un passager garde toutes ses touches). P9 (lot 2), sans nouvelle
 *       injection : assis à un poste dont la barre n'est pas vide (pilote ou passager), les chiffres 1 à 9 vont à la barre
 *       du poste (sauf F3 + chiffre) ; le pilote équipé n'envoie plus ses clics d'attaque à vanilla. P6 (point 7), sans
 *       nouvelle injection : en vol libre (jetpack en apesanteur), A/E roulent sans jeter ni ouvrir l'inventaire et C +
 *       chiffre choisit l'emplacement (garde : {@code FreeOrientation#isFree}) ; la touche I ouvre l'inventaire en toutes
 *       circonstances. Caméra orbitale ({@code CAMERA_DESIGN.md} décision 3), sans nouvelle injection : touche d'orbite tenue,
 *       le clic molette recentre la caméra au lieu de choisir le bloc (appuis consommés avant vanilla).</li>
 *   <li>M10b {@code handleGlobalKeyPress} (HEAD) : appui d'une touche ou d'un bouton de souris, avant tout le reste ; Ctrl + chiffre
 *       aux commandes change la barre d'outils affichée ({@link ClientToolbar#onPress}). {@code handleKeybinds} ne lit les appuis
 *       qu'au tick suivant, quand Ctrl peut déjà être relâché. Garde : barre d'un poste reçue, aucun écran.</li>
 *   <li>Vue déportée (REMOTE_CONTROL_DESIGN, lot 4), sans nouvelle injection : pendant une session distante, le corps est
 *       neutralisé côté client pour qu'aucun refus du serveur ne se voie : {@code pick} ne vise rien, {@code startAttack},
 *       {@code continueAttack} et {@code startUseItem} sont annulés, et en tête de {@code handleKeybinds} les appuis « lâcher »,
 *       « changer de main », « choisir le bloc », « utiliser », « attaquer » et les chiffres non pris par la barre du drone sont
 *       vidés ({@link RemoteBodyKeys}) ; Maj rend la main. Clavier et souris pilotent le drone comme au poste
 *       ({@code PilotView#isCommanding}). Garde : {@code ClientRemoteView#isViewing} (un booléen).</li>
 *   <li>M16 {@code shouldEntityAppearGlowing} (RETURN, caméra, lot 5) : vrai aussi pour la cible du halo cachée (joueur local
 *       ou vaisseau de son poste, {@link CameraHalo}) : contour vanilla visible à travers le terrain, et exemption de
 *       l'élagage d'entités de Sodium, qui lit la même méthode. Garde : {@link CameraHalo#anyTarget()}.</li>
 *   <li>M23c {@code resizeGui} (échelle des interfaces du mod, {@link ModUiScale}) : fenêtre redimensionnée ou option changée avec un
 *       écran du mod ouvert, l'échelle de la fenêtre est celle de cet écran ; sinon celle que Minecraft vient de calculer.</li>
 * </ul>
 * Aucun événement Fabric ne couvre ces points : {@code AttackBlockCallback} et {@code UseBlockCallback} ne reçoivent que
 * des positions monde sur des cibles vanilla. Gardes de K5b à K5d : un bloc de vaisseau est visé (ou une casse est en
 * cours).
 */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	@Shadow
	private int rightClickDelay;
	@Shadow
	public int missTime;
	@Shadow
	@Final
	public Options options;
	@Shadow
	public @Nullable LocalPlayer player;
	@Shadow
	public @Nullable MultiPlayerGameMode gameMode;

	@Inject(method = "pick", at = @At("TAIL"))
	private void spacecraft$pickShipBlocks(float partialTicks, CallbackInfo ci) {
		if (ClientRemoteView.isViewing()) {
			// Vue déportée (lot 4) : le corps ne vise rien (ni bloc, ni entité, ni bloc de vaisseau) : rien à frapper ni à utiliser.
			RemoteBodyKeys.clearAim((Minecraft) (Object) this);
			return;
		}
		ShipTargeting.afterPick((Minecraft) (Object) this, partialTicks);
	}

	@Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
	private void spacecraft$startBreakingShipBlock(CallbackInfoReturnable<Boolean> cir) {
		if (ClientRemoteView.isViewing()) {
			// Le corps ne frappe pas (le serveur le refuserait).
			cir.setReturnValue(false);
			return;
		}
		ShipRaycast.Hit hit = ShipTargeting.current();
		if (hit == null || missTime > 0 || player == null || player.isHandsBusy() || gameMode == null || gameMode.isSpectator()) {
			return;
		}
		boolean instant = ShipBreakController.start(player, hit);
		player.swing(InteractionHand.MAIN_HAND);
		cir.setReturnValue(instant);
	}

	@Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
	private void spacecraft$continueBreakingShipBlock(boolean down, CallbackInfo ci) {
		if (ClientToolbar.isFiring() || ClientRemoteView.isViewing()) {
			// Gâchette d'un équipement du poste (P9, lot 2), ou vue déportée (lot 4) : aucune casse, ni du monde ni du vaisseau.
			if (ShipBreakController.isBreaking()) {
				ShipBreakController.abort();
			}
			if (gameMode != null) {
				gameMode.stopDestroyBlock();
			}
			ci.cancel();
			return;
		}
		ShipRaycast.Hit hit = ShipTargeting.current();
		if (!down || hit == null) {
			if (ShipBreakController.isBreaking()) {
				ShipBreakController.abort();
			}
			return;
		}
		if (player != null && missTime <= 0 && !player.isUsingItem() && gameMode != null && !gameMode.isSpectator()) {
			ShipBreakController.continueBreaking(player, hit);
		}
		ci.cancel();
	}

	@Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
	private void spacecraft$useShipBlock(CallbackInfo ci) {
		if (ClientRemoteView.isViewing()) {
			// Le corps n'utilise rien (clic droit tenu compris : vanilla rappelle startUseItem à chaque tick).
			rightClickDelay = 4;
			ci.cancel();
			return;
		}
		if (ShipTargeting.onUse((Minecraft) (Object) this)) {
			rightClickDelay = 4;
			ci.cancel();
		}
	}

	@Inject(method = "handleGlobalKeyPress", at = @At("HEAD"))
	private void spacecraft$chooseSeatToolbar(InputConstants.Key key, boolean controlDown, CallbackInfoReturnable<Boolean> cir) {
		ClientToolbar.onPress((Minecraft) (Object) this, key);
	}

	@Inject(method = "handleKeybinds", at = @At("HEAD"))
	private void spacecraft$pilotKeysTakePrecedence(CallbackInfo ci) {
		if (player == null) {
			return;
		}
		// Caméra orbitale : orbite tenue + clic molette = recentrage, pas « choisir le bloc » (sauf si la touche d'orbite est elle-même
		// le clic molette : chaque appui recentrerait).
		if (OrbitCamera.orbitHeld() && !ModKeyMappings.orbitIsPickKey(options)) {
			while (options.keyPickItem.consumeClick()) {
				OrbitCamera.recenter();
			}
		}
		// Barre d'outils du poste (P9, lot 2) : assis, barre non vide, sans la touche de débogage ; avant tout le reste. En session
		// distante (lot 4) : celle du drone.
		ClientToolbar.handleKeys(options);
		// Caméras (lot 6) : ] et [ assis ou en session, R en vue ; avant Maj (une sortie demandée dans la même image reste la dernière).
		ClientCameraView.handleKeys((Minecraft) (Object) this);
		if (ClientRemoteView.isViewing()) {
			// Vue déportée (lot 4) : Maj rend la main ; le corps ne lance, ne change de main, ne choisit ni n'utilise rien.
			ClientRemoteView.handleKeys(options);
			RemoteBodyKeys.absorb(options);
		}
		if (PilotView.isCommanding()) {
			ModKeyMappings.suppressConflictingVanillaKeys(options, player);
			ClientToolbar.absorbAttack(options);
		} else if (ClientSeat.worldSeat() != null && !ClientRemoteView.isViewing()) {
			// Siège d'une grille du monde : pas de pilotage, mais la gâchette d'un équipement de la barre.
			ClientToolbar.absorbAttack(options);
		} else if (FreeOrientation.isFree() && !ClientRemoteView.isViewing()) {
			// Vol libre en jetpack : A/E sont le roulis, C la descente ; le sens vanilla de ces touches revient hors vol libre.
			ModKeyMappings.suppressConflictingVanillaKeys(options, player, ModKeyMappings.FREE_FLIGHT_KEYS);
		}
		// Inventaire par I (E sert au roulis en vol libre et au pilotage).
		ModKeyMappings.handleInventoryKey((Minecraft) (Object) this, player);
	}

	/**
	 * M16 (caméra, lot 5) : halo. La cible cachée (joueur local, vaisseau de son poste) « brille » : vanilla l'extrait avec un
	 * contour (couleur ambre posée par K6) et active la post-chaîne {@code entity_outline}, fusionnée sans test de profondeur.
	 * Seuls appelants : {@code EntityRenderer#extractRenderState} et l'élagage d'entités de Sodium
	 * ({@code SodiumWorldRenderer#isEntityVisible}, qui garde toute entité brillante).
	 */
	@ModifyReturnValue(method = "shouldEntityAppearGlowing", at = @At("RETURN"))
	private boolean spacecraft$cameraHalo(boolean original, Entity entity) {
		return original || CameraHalo.anyTarget() && CameraHalo.isTarget(entity);
	}

	/** M23c : échelle de l'écran ouvert. Le changement d'écran, sans redimensionnement, est couvert par {@link GuiMixin} (M23a). */
	@ModifyExpressionValue(method = "resizeGui", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/Window;calculateScale(IZ)I"))
	private int spacecraft$scaleOfScreen(int original) {
		return ModUiScale.onResize((Minecraft) (Object) this, original);
	}
}
