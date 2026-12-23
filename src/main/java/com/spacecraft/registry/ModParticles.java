package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import net.fabricmc.fabric.api.particle.v1.FabricParticleTypes;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;

/**
 * Types de particules du mod (THRUSTER_EFFECTS_DESIGN §4.3) : étincelles des propulseurs ioniques et braises des propulseurs à
 * hydrogène, émises côté client seulement (complément des panaches, pas leur corps). Textures dans {@code textures/particle},
 * générées par {@code tools/gen_textures.py} ; rendu par {@code ThrusterSparkParticle}.
 */
public final class ModParticles {
	/** Étincelle bleue d'un propulseur ionique. */
	public static final SimpleParticleType ION_SPARK = register("ion_spark");
	/** Braise orangée d'un propulseur à hydrogène. */
	public static final SimpleParticleType HYDROGEN_EMBER = register("hydrogen_ember");

	private ModParticles() {
	}

	private static SimpleParticleType register(String name) {
		return Registry.register(BuiltInRegistries.PARTICLE_TYPE, SpaceCraft.id(name), FabricParticleTypes.simple());
	}

	/** Force le chargement de la classe, donc l'enregistrement de ses champs statiques. */
	public static void initialize() {
	}
}
