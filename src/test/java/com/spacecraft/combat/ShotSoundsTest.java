package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Plafond des sons de gatling (docs/BLOCK_SOUNDS_DESIGN.md §7.3). */
class ShotSoundsTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Sons admis pour {@code guns} armes serrées qui tirent pendant {@code ticks} ticks, chacune à son tour dans la fenêtre. */
	private static int admitted(ShotSounds sounds, int guns, int ticks, double x) {
		int count = 0;
		for (int tick = 0; tick < ticks; tick++) {
			for (int gun = tick % ShotSounds.WINDOW_TICKS; gun < guns; gun += ShotSounds.WINDOW_TICKS) {
				count += sounds.admit(tick, new Vec3(x + gun * 0.1, 0.0, 0.0)) ? 1 : 0;
			}
		}
		return count;
	}

	@Test
	void aFleetNeverTakesAllTheChannels() {
		int windows = 10;
		assertEquals(windows * ShotSounds.MAX, admitted(new ShotSounds(), 100, windows * ShotSounds.WINDOW_TICKS, 0.0));
		// Six canaux par arme : loin des 247 de Minecraft, même entre deux flottes.
		assertTrue(2 * ShotSounds.MAX * 6 < 247);
	}

	@Test
	void aFewGunsAreNeverSilenced() {
		assertEquals(10 * ShotSounds.MAX, admitted(new ShotSounds(), ShotSounds.MAX, 10 * ShotSounds.WINDOW_TICKS, 0.0));
	}

	@Test
	void aBattleFarAwayDoesNotCount() {
		ShotSounds sounds = new ShotSounds();
		assertEquals(ShotSounds.MAX, admitted(sounds, 100, ShotSounds.WINDOW_TICKS, 0.0));
		assertTrue(sounds.admit(ShotSounds.WINDOW_TICKS - 1, new Vec3(200.0, 0.0, 0.0)));
	}

	@Test
	void timeGoingBackDoesNotSilenceTheGuns() {
		ShotSounds sounds = new ShotSounds();
		admitted(sounds, 100, ShotSounds.WINDOW_TICKS, 0.0);
		for (int i = 0; i < ShotSounds.MAX; i++) {
			assertTrue(sounds.admit(1_000_000L + i % 2, Vec3.ZERO));
		}
		assertTrue(sounds.admit(5L, new Vec3(500.0, 0.0, 0.0)));
		assertTrue(sounds.admit(5L, Vec3.ZERO));
	}
}
