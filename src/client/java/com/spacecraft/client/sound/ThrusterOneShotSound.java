package com.spacecraft.client.sound;

import com.spacecraft.ship.thrust.sound.ThrusterSoundTuning;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/**
 * Son ponctuel d'une voix de propulseurs (allumage ou coupure, THRUSTER_SOUNDS_DESIGN §4.4), normal ou coque : volume et hauteur figés
 * au déclenchement, position qui suit le proxy de panoramique de la voix (la coque reste relative, en (0, 0, 0)). Le volume suit
 * pourtant le poids de l'air de sa variante, rapporté à celui du déclenchement : une coque dont l'auditeur n'est plus à bord, une
 * normale dont l'air disparaît (un étranger ne s'entend jamais dans le vide) descendent vers 0 en
 * {@value ThrusterSoundTuning#ONE_SHOT_FOLLOW_TICKS} ticks au plus, puis s'arrêtent. Démarré par {@link ThrusterSounds}, il s'arrête de
 * lui-même au bout du fichier, ou à son tick si la voix n'existe plus (vaisseau absent, nettoyage). Catégorie « Blocs », atténuation
 * OpenAL coupée, comme les boucles.
 */
final class ThrusterOneShotSound extends AbstractTickableSoundInstance {
	/** Pas de suivi du poids, par tick. */
	private static final double FOLLOW_STEP = 1.0 / ThrusterSoundTuning.ONE_SHOT_FOLLOW_TICKS;

	private final ThrusterVoice voice;
	private final boolean hull;
	/** Volume au déclenchement, et poids de l'air de la variante à cet instant (strictement positif : le son était audible). */
	private final float base;
	private final double weight;
	/** Facteur courant, dans [0, 1] : suit {@code poids / poids au déclenchement}. */
	private double gain = 1.0;

	ThrusterOneShotSound(SoundEvent event, ThrusterVoice voice, boolean hull, float volume) {
		super(event, SoundSource.BLOCKS, SoundInstance.createUnseededRandom());
		this.voice = voice;
		this.hull = hull;
		this.looping = false;
		this.delay = 0;
		this.attenuation = SoundInstance.Attenuation.NONE;
		this.relative = hull;
		this.volume = volume;
		this.base = volume;
		this.weight = weight(voice, hull);
		this.pitch = (float) voice.pitch;
		place();
	}

	/** Comme les boucles : un curseur « Blocs » à 0 ne fait pas refuser l'instance. */
	@Override
	public boolean canStartSilent() {
		return true;
	}

	@Override
	public void tick() {
		if (voice.dropped) {
			stop();
			return;
		}
		double target = weight > 0.0 ? Math.clamp(weight(voice, hull) / weight, 0.0, 1.0) : 0.0;
		gain = target < gain ? Math.max(target, gain - FOLLOW_STEP) : Math.min(target, gain + FOLLOW_STEP);
		if (gain <= 0.0) {
			stop();
			return;
		}
		volume = (float) (base * gain);
		place();
	}

	private static double weight(ThrusterVoice voice, boolean hull) {
		return hull ? voice.hullWeight : voice.normalWeight;
	}

	private void place() {
		if (hull) {
			x = 0.0;
			y = 0.0;
			z = 0.0;
		} else {
			x = voice.panX;
			y = voice.panY;
			z = voice.panZ;
		}
	}
}
