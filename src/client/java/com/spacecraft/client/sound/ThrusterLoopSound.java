package com.spacecraft.client.sound;

import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/**
 * Boucle d'une voix de propulseurs (THRUSTER_SOUNDS_DESIGN §4.4, §4.5), normale ou coque. Démarrée à volume nul par
 * {@link ThrusterSounds} (jamais depuis un {@link #tick}), elle recopie à chaque tick du moteur le volume, la hauteur et la position
 * lissés de sa voix :
 * <ul>
 *   <li>normale : au proxy de panoramique de la voix ;</li>
 *   <li>coque ({@code _vacuum}) : relative à l'auditeur, en (0, 0, 0), centrée et non localisée, comme le son transmis par la structure.</li>
 * </ul>
 * Catégorie « Blocs », atténuation OpenAL coupée (le mixeur applique sa propre loi de distance), boucle OpenAL exacte (tampon statique,
 * {@code delay} nul). {@link #fade} multiplie le volume pendant un recalage.
 */
final class ThrusterLoopSound extends AbstractTickableSoundInstance {
	private final ThrusterVoice voice;
	private final boolean hull;
	private float fade = 1.0F;
	private boolean released;

	ThrusterLoopSound(SoundEvent event, ThrusterVoice voice, boolean hull) {
		super(event, SoundSource.BLOCKS, SoundInstance.createUnseededRandom());
		this.voice = voice;
		this.hull = hull;
		this.looping = true;
		this.delay = 0;
		this.attenuation = SoundInstance.Attenuation.NONE;
		// Posé une seule fois, au démarrage (SoundEngine#play) : la coque reste relative tant qu'elle vit.
		this.relative = hull;
		this.volume = 0.0F;
		this.pitch = (float) voice.pitch;
		place();
	}

	/** Démarre à volume nul : sans cela, le moteur refuse l'instance ({@code NOT_STARTED}) et rien ne joue jamais. */
	@Override
	public boolean canStartSilent() {
		return true;
	}

	/** Relâchée par le mixeur : elle s'arrête à son prochain tick. */
	void release() {
		released = true;
	}

	/** Multiplicateur du volume, dans [0, 1] (fondu croisé du recalage). */
	void fade(float value) {
		fade = Math.clamp(value, 0.0F, 1.0F);
	}

	@Override
	public void tick() {
		if (released || voice.dropped) {
			stop();
			return;
		}
		volume = (float) ((hull ? voice.hullVolume : voice.normalVolume) * fade);
		pitch = (float) voice.pitch;
		place();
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
