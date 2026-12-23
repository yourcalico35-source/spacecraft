package com.spacecraft.client.suit;

import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.ship.attach.AttachmentHooks;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * Répartiteur unique du déplacement du joueur local, installé dans {@link AttachmentHooks#client} (mixin C2a, tête de
 * {@code Player#travel}) : un seul chemin de mouvement pour la vie à bord et le jetpack (P5_DESIGN §6.3).
 * <ol>
 *   <li>attaché à un vaisseau (marche ou jetpack dans le repère local), gelé ou attache en cours : {@link ClientAttachment} ;</li>
 *   <li>sinon, jetpack engagé dans le monde : {@link JetpackWorldMotion} ;</li>
 *   <li>sinon, en apesanteur sans jetpack, dérive : {@link ZeroGravityDrift} (vitesse conservée, collisions seules) ;</li>
 *   <li>sinon, dans le champ de gravité d'un vaisseau penché ou lancé, chute vers lui : {@link ShipFieldFall} ;</li>
 *   <li>sinon vanilla.</li>
 * </ol>
 * Toute future modification du mouvement du joueur passe par ici : aucun autre point d'injection dans {@code travel}.
 */
public final class ClientMotion {
	private ClientMotion() {
	}

	public static void install() {
		AttachmentHooks.client = ClientMotion::travel;
	}

	/** Vrai si le déplacement vanilla doit être annulé. */
	public static boolean travel(Player player, Vec3 input) {
		if (!(player instanceof LocalPlayer local)) {
			return false;
		}
		if (ClientAttachment.travel(local, input)) {
			return true;
		}
		return JetpackWorldMotion.travel(local) || ZeroGravityDrift.travel(local) || ShipFieldFall.travel(local);
	}
}
