package com.spacecraft.combat;

import com.spacecraft.registry.SESound;
import net.minecraft.core.particles.ExplosionParticleInfo;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Explosions vanilla du mod, avec le son du mod ({@link SESound#EXPLOSION}) : {@code Level#explode} dans sa forme complète, mêmes
 * particules que sa forme courte. Le son voyage dans le paquet de l'explosion (64 blocs), sans paquet de plus.
 */
public final class ModExplosions {
	/** Copie de {@code Level.DEFAULT_EXPLOSION_BLOCK_PARTICLES} (privé). */
	private static final WeightedList<ExplosionParticleInfo> BLOCK_PARTICLES = WeightedList.<ExplosionParticleInfo>builder()
		.add(new ExplosionParticleInfo(ParticleTypes.POOF, 0.5F, 1.0F))
		.add(new ExplosionParticleInfo(ParticleTypes.SMOKE, 1.0F, 1.0F))
		.build();

	private ModExplosions() {
	}

	/** Comme {@code Level#explode}, sans feu. */
	public static void explode(ServerLevel level, @Nullable Entity source, @Nullable DamageSource damage, @Nullable ExplosionDamageCalculator calculator,
		Vec3 center, float power, Level.ExplosionInteraction interaction) {
		level.explode(source, damage, calculator, center.x, center.y, center.z, power, false, interaction, ParticleTypes.EXPLOSION,
			ParticleTypes.EXPLOSION_EMITTER, BLOCK_PARTICLES, SESound.EXPLOSION.holder());
	}
}
