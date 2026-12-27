package com.spacecraft.client.sound;

import com.spacecraft.registry.SESound;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.sounds.SoundManager;

/** Clic des écrans du mod ({@link SESound#UI_CLICK}), à la place de celui des boutons de Minecraft. */
public final class UiSounds {
	private UiSounds() {
	}

	public static void click(SoundManager sounds) {
		sounds.play(SimpleSoundInstance.forUI(SESound.UI_CLICK.event(), SESound.UI_CLICK.pitch(), SESound.UI_CLICK.volume()));
	}
}
