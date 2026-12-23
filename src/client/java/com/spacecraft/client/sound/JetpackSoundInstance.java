package com.spacecraft.client.sound;

import com.spacecraft.client.suit.ClientSuit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;

/**
 * Souffle du jetpack du joueur local (son provisoire : vol plané vanilla), au volume de la poussée du tick. Démarré
 * quand le jetpack se met à porter le joueur, il s'éteint en fondu une demi-seconde après.
 */
public final class JetpackSoundInstance extends AbstractTickableSoundInstance {
	private static final int FADE_TICKS = 10;
	private static JetpackSoundInstance playing;

	private final LocalPlayer player;
	private int idleTicks;

	private JetpackSoundInstance(LocalPlayer player) {
		super(SoundEvents.ELYTRA_FLYING, SoundSource.PLAYERS, SoundInstance.createUnseededRandom());
		this.player = player;
		this.looping = true;
		this.delay = 0;
		this.volume = 0.0F;
		this.x = player.getX();
		this.y = player.getY();
		this.z = player.getZ();
	}

	/** Fin de tick client : démarre le son si le jetpack porte le joueur et qu'aucun n'est en cours. */
	public static void tick(Minecraft minecraft) {
		LocalPlayer player = minecraft.player;
		if (player == null || !ClientSuit.engaged()) {
			return;
		}
		if (playing == null || playing.isStopped() || playing.player != player) {
			playing = new JetpackSoundInstance(player);
			minecraft.getSoundManager().play(playing);
		}
	}

	@Override
	public void tick() {
		if (player.isRemoved()) {
			stop();
			return;
		}
		x = player.getX();
		y = player.getY();
		z = player.getZ();
		float throttle = ClientSuit.throttle();
		idleTicks = ClientSuit.engaged() ? 0 : idleTicks + 1;
		if (idleTicks > FADE_TICKS) {
			stop();
			return;
		}
		float target = Mth.clamp(throttle / 2.0F, 0.0F, 0.6F);
		volume = idleTicks > 0 ? volume * 0.7F : Mth.lerp(0.5F, volume, target);
		pitch = 0.9F + 0.25F * Mth.clamp(throttle, 0.0F, 2.0F);
	}
}
