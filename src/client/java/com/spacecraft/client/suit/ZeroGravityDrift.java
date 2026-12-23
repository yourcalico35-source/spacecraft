package com.spacecraft.client.suit;

import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachmentHooks;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.orientation.FreeFlightRules;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.MoverType;

/**
 * Dérive en apesanteur sans jetpack (joueur local), comme dans Space Engineers : dans le vide, sans jetpack, on ne se
 * déplace plus. Remplace la décision d'origine de P5 (D8 : contrôle aérien vanilla de 0,02 bloc/tick² freiné ×0,91, qui
 * permettait de « marcher » dans le vide).
 *
 * <p>Conditions : gravité ressentie (celle de l'orientation libre : {@link EntityGravity#felt} hors vaisseau, gravité locale du
 * vaisseau à bord) sous {@link SuitSettings#freeOrientationEnterGravity}, gardée jusqu'à
 * {@link SuitSettings#freeOrientationExitGravity} (même hystérésis que l'orientation libre : pas de battement en bord de
 * zone, et les deux comportements basculent ensemble) ; jetpack inutilisable (éteint, à sec) ; vivant, ni spectateur, ni
 * passager, ni endormi, ni en vol créatif, ni dans un fluide, ni sur une échelle, ni en élytres, ni sous lévitation.
 *
 * <p>Effet : aucune accélération par les touches de déplacement, ni saut (sprint sans effet), ni gravité, ni traînée : la
 * vitesse se conserve ; seules les collisions l'arrêtent ou la dévient. Hors vaisseau, dans le chemin unique du
 * déplacement ({@link ClientMotion}, après le jetpack) : un {@code move} vanilla de la vitesse courante, que le serveur
 * rejoue pour l'anticheat. À bord : le drapeau {@code ShipLocalMotion.Params#drift} posé par {@code ClientAttachment} (les
 * créatures embarquées n'en ont pas). Le saut est retenu par la garde du mixin C4b ({@link AttachmentHooks#clientJumpBlocked}).
 */
public final class ZeroGravityDrift {
	/** Le joueur local dérivait au dernier déplacement (mémoire de l'hystérésis). */
	private static boolean drifting;

	private ZeroGravityDrift() {
	}

	public static void initialize() {
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> drifting = false);
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(() -> drifting = false));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> drifting = false);
		AttachmentHooks.clientJumpBlocked = player -> player instanceof LocalPlayer local && local == Minecraft.getInstance().player
			&& shouldDrift(local, feltGravity(local));
	}

	/** Le joueur local dérivait au dernier déplacement (HUD, tests). */
	public static boolean isDrifting() {
		return drifting;
	}

	/** Conditions de la dérive autres que la gravité. */
	static boolean eligible(LocalPlayer local) {
		return local.isAlive() && !local.isSpectator() && !local.isPassenger() && !local.isSleeping() && !local.getAbilities().flying
			&& !local.isInLiquid() && !local.isFallFlying() && !local.hasEffect(MobEffects.LEVITATION) && !ClientSuit.jetpackUsable(local)
			&& (ShipAttachable.isAttached(local) || !local.onClimbable());
	}

	/** Dérive voulue pour cette gravité ressentie (blocs/tick²), sans changer l'état. */
	public static boolean shouldDrift(LocalPlayer local, double gravity) {
		if (!Double.isFinite(gravity) || !eligible(local)) {
			return false;
		}
		return gravity <= (drifting ? SuitSettings.freeOrientationExitGravity : SuitSettings.freeOrientationEnterGravity);
	}

	/** Dérive du tick (appelée par le déplacement : hors vaisseau ici, à bord par {@code ClientAttachment}). */
	public static boolean update(LocalPlayer local, double gravity) {
		drifting = shouldDrift(local, gravity);
		return drifting;
	}

	/**
	 * Hors vaisseau, après le jetpack ({@link ClientMotion}) : vrai si le joueur dérive, le déplacement vanilla est alors
	 * annulé et remplacé par un {@code move} de la vitesse courante (collisions, arrêt sur un mur ou un sol, sons).
	 */
	public static boolean travel(LocalPlayer local) {
		if (!update(local, EntityGravity.feltStrength(local))) {
			return false;
		}
		local.move(MoverType.SELF, local.getDeltaMovement());
		return true;
	}

	/**
	 * Gravité ressentie par le joueur local (blocs/tick²), à bord comprise (même mesure que l'orientation libre) ; {@code NaN} tant que
	 * la pose du vaisseau n'est pas connue.
	 */
	public static double feltGravity(LocalPlayer local) {
		ShipAttachment attachment = ShipAttachable.of(local);
		ShipEntity ship = attachment != null ? ClientAttachment.shipOf(local) : null;
		if (attachment != null) {
			if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state) || Double.isNaN(state.playbackTick())) {
				return Double.NaN;
			}
			return FreeFlightRules.feltGravity(local, attachment, ship, state.currentTransform());
		}
		return FreeFlightRules.feltGravity(local, null, null, null);
	}
}
