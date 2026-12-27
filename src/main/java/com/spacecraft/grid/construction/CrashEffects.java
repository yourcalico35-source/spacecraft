package com.spacecraft.grid.construction;

import com.spacecraft.registry.SESound;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Explosion visuelle et sonore d'un choc violent (COLLISION_DAMAGE.md §2.6) : particules et son vanilla au point d'impact,
 * taille {@code clamp(∛(E / impactExplosionEnergy), 1, 6)}. Simple effet : aucun dégât aux blocs (terrain compris) ni aux
 * entités, aucun recul.
 */
public final class CrashEffects {
	/** Effets joués depuis le démarrage du serveur (tests). */
	private static long played;

	private CrashEffects() {
	}

	/** Taille de l'effet d'un choc d'énergie {@code energy} (J), 0 sous le seuil {@link ConstructionSettings#impactExplosionEnergy}. */
	public static double size(double energy) {
		if (!(energy >= ConstructionSettings.impactExplosionEnergy) || !(ConstructionSettings.impactExplosionEnergy > 0.0)) {
			return 0.0;
		}
		return Mth.clamp(Math.cbrt(energy / ConstructionSettings.impactExplosionEnergy), 1.0, 6.0);
	}

	/** Effets joués depuis le démarrage du serveur (tests). */
	public static long played() {
		return played;
	}

	/** Joue l'effet d'un choc d'énergie {@code energy} au point monde {@code at} (rien sous le seuil). */
	public static void play(ServerLevel level, Vec3 at, double energy) {
		double size = size(energy);
		if (size <= 0.0) {
			return;
		}
		played++;
		double spread = 0.5 * size;
		level.sendParticles(ParticleTypes.EXPLOSION, true, false, at.x, at.y + 0.5, at.z, (int) Math.ceil(6.0 * size), spread, 0.5 * spread, spread,
			0.0);
		if (size >= 1.5) {
			// Gerbe (6 explosions par tick pendant 8 ticks, sur 4 blocs) : une par tranche de 1,5 de taille.
			level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, true, false, at.x, at.y + 0.5, at.z, (int) (size / 1.5), 0.5 * spread, 0.25 * spread,
				0.5 * spread, 0.0);
		}
		level.sendParticles(ParticleTypes.LARGE_SMOKE, true, false, at.x, at.y + 0.5, at.z, (int) Math.ceil(12.0 * size), spread, 0.6 * spread,
			spread, 0.08);
		level.sendParticles(ParticleTypes.LAVA, false, false, at.x, at.y + 0.3, at.z, (int) Math.ceil(4.0 * size), 0.5 * spread, 0.2, 0.5 * spread,
			0.0);
		// Hauteur 1 pour un choc moyen (taille 2), plus grave s'il est plus gros.
		float pitch = (float) Mth.clamp(1.1 - 0.05 * size, 0.8, 1.05) * (0.97F + 0.06F * level.getRandom().nextFloat());
		SESound.COLLISION.play(level, null, at, SoundSource.BLOCKS, (float) (2.0 + size), pitch);
	}
}
