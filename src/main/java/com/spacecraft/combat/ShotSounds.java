package com.spacecraft.combat;

import com.spacecraft.registry.SESound;
import com.spacecraft.registry.SoundLimit;

/**
 * Plafond des sons de gatling d'un niveau (docs/BLOCK_SOUNDS_DESIGN.md §7.3) : au plus {@value #MAX} par fenêtre de
 * {@value #WINDOW_TICKS} ticks à portée d'oreille les uns des autres. Un son de rafale dure 24 ticks, donc six canaux audio par arme, et
 * Minecraft n'en a qu'environ 247 : une flotte qui tire ne prend ainsi pas ceux des autres sons. Au-delà, une gatling de plus ne
 * s'entendrait pas : elle tire sans son. Thread du serveur.
 */
final class ShotSounds extends SoundLimit {
	static final int MAX = 16;
	/** Une arme en rafale sonne une fois par fenêtre. */
	static final int WINDOW_TICKS = 4;

	ShotSounds() {
		super(MAX, WINDOW_TICKS, SESound.GATLING.volume());
	}
}
