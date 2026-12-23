package com.spacecraft.client.remote;

import com.spacecraft.client.ship.ShipTargeting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Corps neutralisé pendant une vue déportée (REMOTE_CONTROL_DESIGN, lot 4 ; revue du lot 2, I-1), côté client : le serveur refuse
 * déjà les actions du corps ({@code RemoteBodyGuard}) ; le client ne les envoie pas, pour qu'aucun refus ne se voie (bras qui se
 * lève, bloc qui réapparaît, objet lâché puis rendu). Le mouvement, le saut et l'accroupissement sont mis à zéro dans l'entrée du
 * clavier (mixin {@code KeyboardInputMixin}) ; la main n'est pas dessinée ({@code GameRendererRemoteViewMixin}).
 */
public final class RemoteBodyKeys {
	private RemoteBodyKeys() {
	}

	/**
	 * Tête de {@code handleKeybinds}, après la barre d'outils du drone (qui a pris ses chiffres) : appuis vidés pour lâcher un objet,
	 * changer de main, choisir le bloc visé, utiliser, attaquer (la gâchette d'un équipement du drone se lit à la touche tenue), ouvrir
	 * l'inventaire, et chiffres restants (la sélection de la barre du corps ne change pas). L'inventaire ne s'ouvre plus en session
	 * (revue du lot 5, reste du lot 4) : le serveur y refuse tout clic, et l'objet porté d'une grille d'artisanat pleine tomberait au
	 * sol à la fermeture ; la touche I du mod non plus ({@code ModKeyMappings#openInventory}).
	 */
	public static void absorb(Options options) {
		for (KeyMapping key : new KeyMapping[] {options.keyDrop, options.keySwapOffhand, options.keyPickItem, options.keyUse, options.keyAttack,
				options.keyInventory}) {
			drain(key);
		}
		for (KeyMapping slot : options.keyHotbarSlots) {
			drain(slot);
		}
	}

	/** Fin de {@code Minecraft#pick} : le corps ne vise rien (raté à son œil). */
	public static void clearAim(Minecraft minecraft) {
		ShipTargeting.clear();
		LocalPlayer player = minecraft.player;
		Vec3 eye = player == null ? Vec3.ZERO : player.getEyePosition();
		minecraft.hitResult = BlockHitResult.miss(eye, Direction.UP, BlockPos.containing(eye));
		minecraft.crosshairPickEntity = null;
	}

	private static void drain(KeyMapping key) {
		while (key.consumeClick()) {
			// Action du corps : rien n'est envoyé.
		}
	}
}
