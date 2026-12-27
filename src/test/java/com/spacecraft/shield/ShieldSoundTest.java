package com.spacecraft.shield;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.registry.SoundLimit;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Sons du bouclier et du champ de force : plafonds et hauteurs (docs/SHIELD_FIELD_DESIGN.md, « Sons »). */
class ShieldSoundTest {
	/** Canaux audio de Minecraft. */
	private static final int CHANNELS = 247;

	/** Durée de chaque son en écoute ({@code tools/shield_sounds.py}), en secondes. */
	private static double seconds(ShieldSound sound) {
		return switch (sound) {
			case RAISE -> 1.40;
			case FULL -> 0.60;
			case HIT -> 0.45;
			case BREAK, FIELD_SHIP -> 1.80;
			case DOWN -> 1.65;
			case FIELD_ON -> 0.95;
			case FIELD_OFF -> 0.85;
			case FIELD_TOUCH -> 0.34;
			case FIELD_PASS -> 0.32;
			case HUM -> 0.0;
		};
	}

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void everySoundIsCappedUnderFire() {
		for (ShieldSound sound : ShieldSound.values()) {
			SoundLimit limit = sound.limit();
			int windows = 10, admitted = 0;
			for (int tick = 0; tick < windows * ShieldSound.WINDOW_TICKS; tick++) {
				for (int i = 0; i < 40; i++) {
					admitted += limit.admit(tick, new Vec3(i * 0.2, 0.0, 0.0)) ? 1 : 0;
				}
			}
			assertEquals(windows * sound.max(), admitted, sound.name());
		}
	}

	@Test
	void allOfThemTogetherLeaveChannelsForTheRest() {
		int total = 0;
		for (ShieldSound sound : ShieldSound.values()) {
			// Tous les plafonds atteints sans répit ; les objets au sol ont le leur en plus des corps. Le ronron est une boucle.
			int windows = sound == ShieldSound.HUM ? 1 : (int) Math.ceil(seconds(sound) * 20.0 / ShieldSound.WINDOW_TICKS);
			total += sound.max() * windows * (sound == ShieldSound.FIELD_TOUCH ? 2 : 1);
		}
		assertTrue(total < 0.8 * CHANNELS, "canaux au pire : " + total);
	}

	@Test
	void aFightFarAwayDoesNotSilenceThisOne() {
		SoundLimit limit = ShieldSound.HIT.limit();
		for (int i = 0; i < ShieldSound.HIT.max(); i++) {
			assertTrue(limit.admit(0, Vec3.ZERO));
		}
		assertFalse(limit.admit(1, Vec3.ZERO));
		assertTrue(limit.admit(1, new Vec3(100.0, 0.0, 0.0)));
		assertTrue(limit.admit(ShieldSound.WINDOW_TICKS, Vec3.ZERO));
	}

	@Test
	void aHitGetsLowerAsTheReserveEmpties() {
		assertEquals(ShieldSound.HIT.pitch(), ShieldSound.hitPitch(1.0), 1.0e-4);
		assertTrue(ShieldSound.hitPitch(0.0) < ShieldSound.hitPitch(0.5) && ShieldSound.hitPitch(0.5) < ShieldSound.hitPitch(1.0));
		for (ShieldSound sound : ShieldSound.values()) {
			assertTrue(sound.pitch() >= 0.5F && sound.pitch() <= 2.0F, sound.name());
		}
		assertTrue(ShieldSound.hitPitch(-1.0) >= 0.5F, "hauteur hors des bornes de Minecraft");
	}
}
