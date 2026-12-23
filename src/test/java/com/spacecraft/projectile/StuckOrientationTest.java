package com.spacecraft.projectile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.network.payload.EntityShipAttachPayload;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Orientation des flèches plantées (docs/PROJECTILES_DESIGN.md §4) : direction ↔ {@code yRot}/{@code xRot} au sens de
 * {@code AbstractArrow#tick}, aller-retour des angles du paquet, drapeau {@code STUCK}.
 */
class StuckOrientationTest {
	/** Angles que vanilla donne à une flèche qui vole selon {@code d} ({@code AbstractArrow#tick}, branche avec physique). */
	private static float vanillaYaw(Vec3 d) {
		return (float) (Mth.atan2(d.x, d.z) * 180.0F / (float) Math.PI);
	}

	private static float vanillaPitch(Vec3 d) {
		return (float) (Mth.atan2(d.y, d.horizontalDistance()) * 180.0F / (float) Math.PI);
	}

	@Test
	void anglesMatchVanillaArrowConvention() {
		Vec3[] directions = {new Vec3(1, 0, 0), new Vec3(0, 0, 1), new Vec3(-1, 0, 0), new Vec3(0, 0, -1), new Vec3(0.3, -0.8, 0.5),
			new Vec3(-0.2, 0.9, -0.4), new Vec3(0.0, 1.0, 0.0)};
		for (Vec3 d : directions) {
			assertEquals(vanillaYaw(d), StuckOrientation.yaw(d), 1.0e-3, "lacet de " + d);
			assertEquals(vanillaPitch(d), StuckOrientation.pitch(d), 1.0e-3, "tangage de " + d);
		}
		assertEquals(90.0F, StuckOrientation.yaw(new Vec3(1, 0, 0)), 1.0e-4, "vers +X : lacet 90° (et non −90° comme un regard)");
		assertEquals(90.0F, StuckOrientation.pitch(new Vec3(0, 1, 0)), 1.0e-4, "vers le haut : tangage +90° (et non −90° comme un regard)");
	}

	@Test
	void directionRoundTrip() {
		for (int i = 0; i < 200; i++) {
			double a = i * 0.731;
			double b = Math.sin(i * 1.37) * 1.5;
			Vec3 d = new Vec3(Math.cos(a) * Math.cos(b), Math.sin(b), Math.sin(a) * Math.cos(b)).normalize();
			Vec3 back = StuckOrientation.direction(StuckOrientation.yaw(d), StuckOrientation.pitch(d));
			assertEquals(0.0, back.subtract(d).length(), 1.0e-5, "aller-retour de " + d);
			assertEquals(1.0, back.length(), 1.0e-9);
		}
	}

	@Test
	void payloadAnglesSurviveFloats() {
		Vec3 d = new Vec3(0.31, -0.62, 0.72).normalize();
		EntityShipAttachPayload payload = EntityShipAttachPayload.stuck(12, 7, 400L, new Vec3(2.95, 1.5, 0.5), StuckOrientation.yaw(d),
			StuckOrientation.pitch(d));
		assertTrue(payload.isStuck(), "drapeau STUCK");
		assertFalse(payload.isDetached());
		assertEquals(0, payload.flags() & EntityShipAttachPayload.ON_GROUND, "pas « au sol »");
		assertEquals(0.0, StuckOrientation.direction(payload.yaw(), payload.pitch()).subtract(d).length(), 1.0e-5);
		assertFalse(EntityShipAttachPayload.detached(12, 401L).isStuck());
	}
}
