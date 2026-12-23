package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Pas local d'une créature embarquée (P8, lot D, étape D3) : paramètres tirés des valeurs de l'entité, marche d'un mouton
 * à la vitesse vanilla, saut (sommet 1,2522 comme un joueur), bonus de saut, entrées de {@code travel}.
 */
class MobMotionParamsTest {
	private static final Vec3 GRAVITY = new Vec3(0, -0.08, 0);
	private static final double FLOOR_TOP = 1.0;
	/** Mouton : 0,9 × 1,3, marche 0,6, attribut de vitesse 0,23. */
	private static final MobMotionParams.Values SHEEP = new MobMotionParams.Values(0.9F, 1.3F, 0.6F, 0.23F, 0.42F, 0.0F, false, false, 0.0F, -1,
		false);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static ShipBlockStorage floor() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = -32; x < 32; x++) {
			for (int z = -32; z < 32; z++) {
				storage.setBlockState(x, 0, z, Blocks.STONE.defaultBlockState());
			}
		}
		return storage;
	}

	private static ShipAttachment standing(double x, double z) {
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(x, FLOOR_TOP, z), 0.0F, 0.0F);
		state.onGround = true;
		return state;
	}

	@Test
	void paramsAreThoseOfAGroundCreature() {
		ShipLocalMotion.Params params = MobMotionParams.params(SHEEP, GRAVITY);
		assertEquals(0.9F, params.width());
		assertEquals(1.3F, params.height());
		assertEquals(0.6F, params.maxUpStep());
		assertEquals(GRAVITY, params.gravity());
		assertEquals(0.23F, params.speed());
		assertEquals(MobMotionParams.FLYING_SPEED, params.flyingSpeed());
		assertEquals(0.42F, params.jumpStrength());
		assertFalse(params.flying(), "jamais en vol créatif");
		assertNull(params.jet(), "jamais de jetpack");
		assertEquals(-1, params.levitation());
		ShipLocalMotion.Input input = MobMotionParams.input(new Vec3(0.1, 0.0, 0.98 * 0.23), true);
		assertEquals(0.1F, input.xxa());
		assertEquals((float) (0.98 * 0.23), input.zza());
		assertTrue(input.jumping());
		assertEquals(0, input.flyVertical());
	}

	@Test
	void walkingSheepMatchesVanillaSteadySpeed() {
		// Mob#setSpeed fixe aussi zza (× 0,98 par applyInput) ; sur la pierre (friction 0,6), l'accélération au sol vaut
		// zza × vitesse × 0,216 / 0,6³ et le pas par tick se stabilise à a / (1 − 0,6 × 0,91).
		ShipBlockStorage storage = floor();
		ShipAttachment state = standing(0.5, -30.0);
		ShipLocalMotion.Params params = MobMotionParams.params(SHEEP, GRAVITY);
		ShipLocalMotion.Input input = MobMotionParams.input(new Vec3(0.0, 0.0, 0.98F * 0.23F), false);
		double before = 0.0;
		for (int tick = 0; tick < 200; tick++) {
			before = state.feet.z;
			ShipLocalMotion.step(storage, state, params, input);
		}
		double accel = 0.98F * 0.23F * 0.23F * (0.21600002F / (0.6F * 0.6F * 0.6F));
		double friction = 0.6F * 0.91F;
		assertEquals(accel / (1.0 - friction), state.feet.z - before, 1.0e-4);
		assertTrue(state.onGround);
		assertEquals(FLOOR_TOP, state.feet.y, 1.0e-9);
	}

	@Test
	void mobJumpApexMatchesVanilla() {
		assertEquals(1.2522, jumpApex(SHEEP), 1.0e-3);
	}

	@Test
	void jumpBoostRaisesTheApex() {
		MobMotionParams.Values boosted = new MobMotionParams.Values(0.9F, 1.3F, 0.6F, 0.23F, 0.42F, 0.1F, false, false, 0.0F, -1, false);
		assertTrue(jumpApex(boosted) > 1.7, "saut amplifié : " + jumpApex(boosted));
	}

	private static double jumpApex(MobMotionParams.Values values) {
		ShipBlockStorage storage = floor();
		ShipAttachment state = standing(0.5, 0.5);
		state.velocity = new Vec3(0.0, -0.0784, 0.0);
		ShipLocalMotion.Params params = MobMotionParams.params(values, GRAVITY);
		state.jumpRequested = true;
		double apex = 0.0;
		for (int tick = 0; tick < 60; tick++) {
			ShipLocalMotion.step(storage, state, params, ShipLocalMotion.Input.NONE);
			apex = Math.max(apex, state.feet.y - FLOOR_TOP);
		}
		assertTrue(state.onGround, "retombée");
		return apex;
	}
}
