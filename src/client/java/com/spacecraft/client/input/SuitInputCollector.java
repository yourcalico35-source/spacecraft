package com.spacecraft.client.input;

import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.survival.SuitState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.sounds.SoundEvents;

/**
 * Touches de la combinaison, en fin de tick client : J (casque), X (jetpack) et Z (amortisseurs de la combinaison, hors
 * poste de pilotage ; assis, Z appartient au vaisseau ; en vue déportée, au drone, et X ne fait rien), puis envoi de la poussée
 * du jetpack calculée pendant le déplacement ({@code SuitControlPayload}). Les sons des bascules du joueur sont joués tout de suite, sans attendre le
 * serveur.
 */
public final class SuitInputCollector {
	private static boolean wasEngaged;

	private SuitInputCollector() {
	}

	/** Début de tick client : la poussée sera recalculée par le déplacement du joueur (s'il a lieu). */
	public static void startTick(Minecraft minecraft) {
		wasEngaged = ClientSuit.engaged();
		ClientSuit.recordThrottle(0.0F, false);
	}

	public static void tick(Minecraft minecraft) {
		int mask = 0;
		while (ModKeyMappings.HELMET.consumeClick()) {
			mask ^= SuitState.HELMET_CLOSED;
		}
		// Vue déportée (REMOTE_CONTROL_DESIGN, lot 4) : aucun jetpack, le corps ne bouge pas ; Z est aux amortisseurs du drone. Le
		// casque reste à portée (l'oxygène du corps).
		boolean remote = ClientRemoteView.isViewing();
		while (ModKeyMappings.JETPACK.consumeClick()) {
			if (!remote) {
				mask ^= SuitState.JETPACK_ON;
			}
		}
		if (PilotView.pilotedShip() == null && !remote) {
			while (ModKeyMappings.DAMPENERS.consumeClick()) {
				mask ^= SuitState.DAMPENERS_ON;
			}
		}
		LocalPlayer local = minecraft.player;
		if (local == null) {
			return;
		}
		if (mask != 0 && local.isAlive() && !local.isSpectator()) {
			ClientSuit.flip(local, mask);
			playToggleSounds(local, mask);
		}
		ClientSuit.sendTick(local, wasEngaged);
	}

	private static void playToggleSounds(LocalPlayer local, int mask) {
		if ((mask & SuitState.HELMET_CLOSED) != 0) {
			boolean closed = ClientSuit.has(local, SuitState.HELMET_CLOSED);
			local.playSound(closed ? SoundEvents.ARMOR_EQUIP_IRON.value() : SoundEvents.ARMOR_EQUIP_GENERIC.value(), 0.8F, 1.0F);
		}
		if ((mask & SuitState.JETPACK_ON) != 0) {
			boolean on = ClientSuit.has(local, SuitState.JETPACK_ON);
			local.playSound(on ? SoundEvents.BEACON_ACTIVATE : SoundEvents.BEACON_DEACTIVATE, 0.3F, 1.8F);
		}
	}
}
