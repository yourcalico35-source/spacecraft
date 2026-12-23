package com.spacecraft.remote.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Durée d'un verrou (REMOTE_CONTROL_DESIGN, lot 6 ; revue du lot 6, M-10) : prolongée sans jamais dépasser 60 s, durée impossible expirée. */
class TargetLockTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void refreshedLockNeverHoldsMoreThanItsDuration() {
		TargetLock lock = TargetLock.ship(UUID.fromString("4e5f6071-8293-44a5-b6c7-d8e9f0a1b2c3"), Vec3.ZERO, Level.OVERWORLD, 100L);
		assertFalse(lock.expiredAt(100L + TargetLock.DURATION_TICKS - 1));
		assertTrue(lock.expiredAt(100L + TargetLock.DURATION_TICKS));
		TargetLock later = lock;
		for (long tick = 200L; tick <= 5_000L; tick += 400L) {
			later = later.refreshed(tick, new Vec3(tick, 0.0, 0.0));
			assertFalse(later.expiredAt(tick), "prolongé au tick " + tick);
			assertEquals(TargetLock.DURATION_TICKS, later.ticksLeft(tick), "60 s depuis la dernière confirmation");
		}
		assertTrue(later.expiredAt(5_000L + TargetLock.DURATION_TICKS), "expire 60 s après la dernière confirmation (tick 5 000)");
	}

	@Test
	void impossibleDurationIsExpired() {
		TargetLock forged = new TargetLock(TargetLock.Kind.POINT, Optional.empty(), Vec3.ZERO, Level.OVERWORLD, 0L, TargetLock.DURATION_TICKS + 1);
		assertTrue(forged.expiredAt(1L), "plus de 60 s d'un coup : NBT abîmé ou modifié");
		TargetLock exact = new TargetLock(TargetLock.Kind.POINT, Optional.empty(), Vec3.ZERO, Level.OVERWORLD, 0L, TargetLock.DURATION_TICKS);
		assertFalse(exact.expiredAt(1L));
	}
}
