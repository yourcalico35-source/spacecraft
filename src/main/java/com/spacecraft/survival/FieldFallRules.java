package com.spacecraft.survival;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipFieldSum;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.space.EntityGravity;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Règles communes (client et serveur) de la chute d'un joueur dans le champ de gravité d'un vaisseau dont il n'est pas l'occupant,
 * sans jetpack. Le client la calcule ({@code ShipFieldFall}) ; le serveur s'en sert pour ne pas simuler autre chose à sa place
 * ({@link SuitMotion}) et pour juger ses chocs comme ceux d'une dérive ({@code PlayerImpacts}).
 */
public final class FieldFallRules {
	/** Écart à la verticale (blocs/tick²) sous lequel la gravité est droite vers le bas : les arrondis d'un vaisseau à plat. */
	private static final double STRAIGHT = 1.0e-5;
	/** Vitesse (blocs/tick) sous laquelle un vaisseau est immobile : 0,02 m/s. */
	private static final double STILL = 1.0e-3;

	private FieldFallRules() {
	}

	/** Le joueur tombe comme un corps : à bord d'aucun vaisseau, et sans rien qui remplace la gravité vanilla (vol, eau, échelle…). */
	public static boolean eligible(Player player) {
		return !ShipAttachable.isAttached(player) && player.isAlive() && !player.isSpectator() && !player.isPassenger() && !player.isSleeping()
			&& !player.getAbilities().flying && !player.isInLiquid() && !player.isFallFlying() && !player.onClimbable()
			&& !player.hasEffect(MobEffects.LEVITATION);
	}

	/**
	 * Vitesse (blocs/tick), au point du joueur, du vaisseau dont le champ l'attire le plus, si vanilla ne sait pas faire sa chute ; null
	 * si elle le sait : aucun champ de vaisseau, ou gravité droite vers le bas près d'un vaisseau immobile.
	 *
	 * @param gravity gravité ressentie ({@link EntityGravity#felt})
	 */
	public static @Nullable Vec3 frame(Player player, Vec3 gravity) {
		if (gravity.lengthSqr() < STRAIGHT * STRAIGHT || !eligible(player)) {
			return null;
		}
		ShipFieldSum fields = EntityGravity.shipFields(player);
		ShipEntity ship = fields == null ? null : fields.strongest();
		if (ship == null) {
			return null;
		}
		// Au point de l'œil, comme à l'attache et au détachement : un vaisseau qui tourne donne la même vitesse des deux côtés.
		Vec3 velocity = AttachFrames.pointVelocityPerTick(ship, ship.getTransform(), player.getEyePosition());
		boolean straight = gravity.y < 0.0 && gravity.horizontalDistanceSqr() < STRAIGHT * STRAIGHT;
		return straight && velocity.lengthSqr() < STILL * STILL ? null : velocity;
	}

	/**
	 * Sans les champs des vaisseaux, ce joueur dériverait en apesanteur. Dans un tel champ, ses chocs restent ceux de la dérive : tomber
	 * vers un vaisseau, ou le long de lui, ne protège pas d'un mur pris à pleine vitesse.
	 */
	public static boolean weightlessWithoutShips(Player player) {
		return eligible(player)
			&& EntityGravity.base(player) * EntityGravity.worldFactor(player, EntityGravity.natural(player)) <= SuitSettings.freeOrientationExitGravity;
	}
}
