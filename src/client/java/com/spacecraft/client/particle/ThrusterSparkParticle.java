package com.spacecraft.client.particle;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.RandomSource;

/**
 * Étincelle ionique ou braise d'hydrogène (THRUSTER_EFFECTS_DESIGN §4.3) : pleine lumière, sans gravité ni collision, frottement
 * 0,92, vie de 4 à 8 ticks, qui pâlit et rétrécit en fin de vie. La vitesse donnée à la création est celle de l'émetteur, en blocs par
 * tick (aucun aléa ajouté ici) ; la couleur vient de la palette du propulseur (texture blanche à alpha).
 */
public final class ThrusterSparkParticle extends SingleQuadParticle {
	private final float baseSize;

	ThrusterSparkParticle(ClientLevel level, double x, double y, double z, double xd, double yd, double zd, SpriteSet sprites, RandomSource random) {
		super(level, x, y, z, sprites.get(random));
		setParticleSpeed(xd, yd, zd);
		this.friction = 0.92F;
		this.gravity = 0.0F;
		this.hasPhysics = false;
		this.lifetime = 4 + random.nextInt(5);
		this.baseSize = 0.035F + random.nextFloat() * 0.035F;
		this.quadSize = baseSize;
	}

	@Override
	protected SingleQuadParticle.Layer getLayer() {
		return SingleQuadParticle.Layer.TRANSLUCENT;
	}

	@Override
	public int getLightCoords(float partialTick) {
		return LightCoordsUtil.FULL_BRIGHT;
	}

	@Override
	public void tick() {
		super.tick();
		float life = (float) age / Math.max(1, lifetime);
		setAlpha(Math.max(0.0F, 1.0F - life * life));
		quadSize = baseSize * (1.0F - 0.5F * life);
	}

	/** Couleur RGB de la particule (palette du propulseur). */
	public void tint(int rgb) {
		setColor(((rgb >> 16) & 0xFF) / 255.0F, ((rgb >> 8) & 0xFF) / 255.0F, (rgb & 0xFF) / 255.0F);
	}

	/** Fournisseur : la couleur est donnée ensuite par l'émetteur ({@link #tint}). */
	public record Provider(SpriteSet sprites) implements ParticleProvider<SimpleParticleType> {
		@Override
		public Particle createParticle(SimpleParticleType options, ClientLevel level, double x, double y, double z, double xd, double yd, double zd,
				RandomSource random) {
			return new ThrusterSparkParticle(level, x, y, z, xd, yd, zd, sprites, random);
		}
	}
}
