package com.spacecraft.client.suit;

import com.spacecraft.space.EntityGravity;
import com.spacecraft.space.gravity.FieldFallMotion;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.jetpack.JetpackMotion;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;

/**
 * Jetpack dans le repère du monde (joueur non attaché à un vaisseau), à la place de {@code Player#travel} : un pas de
 * {@link JetpackMotion} avec la gravité ressentie ({@link EntityGravity#felt}, de côté ou vers le haut dans le champ d'un
 * vaisseau penché ou retourné ; chute lente comprise), puis le {@code move}
 * vanilla, qui apporte les collisions avec le monde et avec les vaisseaux (M1), l'arrêt sur un mur ou un sol, le facteur
 * de vitesse des blocs, les sons et le contact par le dessus qui attache à un vaisseau. Pas de traînée. Le reste de
 * {@code aiStep} (effets des blocs, animation) s'exécute ensuite comme d'habitude.
 *
 * <p>Le serveur rejoue ce même {@code move} pour l'anticheat (« moved wrongly ») : aucune divergence par construction.
 *
 * <p>En vol libre ({@link FreeOrientation}), les axes de poussée sont ceux du corps (avant, gauche, haut tournés par son
 * orientation 3 axes) : tête en bas, Espace pousse vers le bas du monde.
 */
public final class JetpackWorldMotion {
	private JetpackWorldMotion() {
	}

	/** Vrai si le jetpack a déplacé le joueur (vanilla annulé), faux pour laisser vanilla. */
	public static boolean travel(LocalPlayer local) {
		if (!ClientSuit.jetpackEngaged(local)) {
			ClientSuit.recordThrottle(0.0F, false);
			return false;
		}
		JetpackMotion.Result result = step(local);
		if (local.isFallFlying()) {
			local.stopFallFlying();
		}
		local.setDeltaMovement(result.velocity());
		local.move(MoverType.SELF, result.velocity());
		ClientSuit.recordThrottle(result.throttle(), true);
		return true;
	}

	/** Sens (monde) où le poussent ses touches, sans amortisseurs ni gravité ; nul sans touche. */
	public static Vec3 commanded(LocalPlayer local) {
		return JetpackMotion.commanded(ClientSuit.command(local, Vec3.ZERO, FreeOrientation.basis(-1)), local.getYRot());
	}

	/** Vitesse et poussée du tick, avant collisions. */
	public static JetpackMotion.Result step(LocalPlayer local) {
		Vec3 velocity = local.getDeltaMovement();
		Vec3 gravity = EntityGravity.felt(local);
		if (local.hasEffect(MobEffects.SLOW_FALLING)) {
			gravity = FieldFallMotion.slowed(gravity, velocity);
		}
		// Vol libre en apesanteur (P6, point 7) : axes du corps ; sinon base du lacet.
		JetpackMotion.Command command = ClientSuit.command(local, ClientSuit.reference(local), FreeOrientation.basis(-1));
		return JetpackMotion.step(velocity, gravity, command, local.getYRot(), SuitSettings.jetpack());
	}
}
