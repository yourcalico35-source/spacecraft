package com.spacecraft.survival.orientation;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalGravity;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.survival.SuitSettings;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Règles communes (client et serveur) du vol libre en jetpack (P6, point 7) : qui peut y entrer, quelle gravité il
 * ressent, et l'hystérésis d'entrée et de sortie. L'utilisabilité du jetpack (allumé, gaz et énergie, ni vol créatif, ni
 * eau, ni lave) est jugée par l'appelant, qui a l'état de la combinaison ({@code ClientSuit} ou {@code SuitService}).
 */
public final class FreeFlightRules {
	private FreeFlightRules() {
	}

	/** Le joueur peut avoir une orientation libre : vivant, ni spectateur, ni assis, ni endormi. */
	public static boolean eligible(Player player) {
		return player.isAlive() && !player.isSpectator() && !player.isPassenger() && !player.isSleeping();
	}

	/**
	 * Intensité de la gravité ressentie (blocs/tick²), champs artificiels compris, dans n'importe quelle direction : hors vaisseau,
	 * {@link EntityGravity#felt} ; à bord, la gravité locale du vaisseau ({@link ShipLocalGravity}) à ses pieds.
	 */
	public static double feltGravity(Player player, @Nullable ShipAttachment attachment, @Nullable ShipEntity ship, @Nullable ShipTransform pose) {
		if (attachment != null && ship != null && pose != null) {
			return ShipLocalGravity.at(ship, pose, player, attachment.actualFeet()).length();
		}
		return EntityGravity.feltStrength(player);
	}

	/**
	 * Vol libre voulu au tick suivant : jetpack utilisable, joueur éligible, et gravité sous le seuil d'entrée
	 * ({@link SuitSettings#freeOrientationEnterGravity}) ou, déjà en vol libre, jusqu'au seuil de sortie
	 * ({@link SuitSettings#freeOrientationExitGravity}) compris.
	 */
	public static boolean nextFree(boolean wasFree, boolean usable, boolean eligible, double gravity) {
		if (!usable || !eligible || !Double.isFinite(gravity)) {
			return false;
		}
		return wasFree ? gravity <= SuitSettings.freeOrientationExitGravity : gravity <= SuitSettings.freeOrientationEnterGravity;
	}
}
