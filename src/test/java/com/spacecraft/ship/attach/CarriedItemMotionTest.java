package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Pas local d'un objet embarqué (P8, lot D, étape D3) : repos, chute et vitesse terminale vanilla, frottement du bloc,
 * adhérence statique jusqu'à ≈ 31° puis glissade, rebond sur le slime et arrêt sur la pierre.
 */
class CarriedItemMotionTest {
	/** Gravité d'un objet ({@code ItemEntity#getDefaultGravity}). */
	private static final double ITEM_GRAVITY = 0.04;
	private static final double FLOOR_TOP = 1.0;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Plancher de 32 × 32 en y = 0. */
	private static ShipBlockStorage floor(BlockState block) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = -16; x < 16; x++) {
			for (int z = -16; z < 16; z++) {
				storage.setBlockState(x, 0, z, block);
			}
		}
		return storage;
	}

	private static CarriedItemMotion.Params params(Vec3 gravity) {
		return new CarriedItemMotion.Params(0.25F, 0.25F, gravity);
	}

	private static ShipAttachment item(double x, double y, double z) {
		return new ShipAttachment(1, UUID.randomUUID(), new Vec3(x, y, z), 0.0F, 0.0F);
	}

	/** Gravité d'un pont incliné de {@code degrees} autour de X (pente vers +Z). */
	private static Vec3 tilted(double degrees) {
		double radians = Math.toRadians(degrees);
		return new Vec3(0.0, -ITEM_GRAVITY * Math.cos(radians), ITEM_GRAVITY * Math.sin(radians));
	}

	@Test
	void restingItemStaysPutAndIsResting() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		ShipAttachment state = item(0.5, FLOOR_TOP, 0.5);
		state.onGround = true;
		for (int tick = 0; tick < 200; tick++) {
			CarriedItemMotion.step(storage, state, params(new Vec3(0.0, -ITEM_GRAVITY, 0.0)));
		}
		assertEquals(new Vec3(0.5, FLOOR_TOP, 0.5), state.feet);
		assertTrue(state.onGround);
		assertEquals(0.0, state.velocity.y, 0.0);
		assertTrue(CarriedItemMotion.isResting(state));
	}

	@Test
	void fallingItemLandsExactlyOnTheDeck() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		ShipAttachment state = item(0.5, 4.0, 0.5);
		for (int tick = 0; tick < 60; tick++) {
			CarriedItemMotion.step(storage, state, params(new Vec3(0.0, -ITEM_GRAVITY, 0.0)));
		}
		assertTrue(state.onGround);
		assertEquals(FLOOR_TOP, state.feet.y, 1.0e-9);
		assertEquals(0.0, state.velocity.y, 0.0);
	}

	@Test
	void terminalVelocityMatchesVanilla() {
		// Vanilla : v ← (v − 0,04) × 0,98 ⇒ v∞ = −0,04 × 0,98 / 0,02 = −1,96 bloc/tick.
		ShipAttachment state = item(0.5, 0.0, 0.5);
		for (int tick = 0; tick < 1000; tick++) {
			CarriedItemMotion.step(new ShipBlockStorage(), state, params(new Vec3(0.0, -ITEM_GRAVITY, 0.0)));
		}
		assertEquals(-1.96, state.velocity.y, 1.0e-6);
		assertFalse(state.onGround);
	}

	@Test
	void groundFrictionIsTheBlockFrictionTimesVanillaDrag() {
		ShipBlockStorage stone = floor(Blocks.STONE.defaultBlockState());
		ShipAttachment onStone = item(0.5, FLOOR_TOP, 0.5);
		onStone.onGround = true;
		onStone.velocity = new Vec3(0.0, 0.0, 0.3);
		CarriedItemMotion.step(stone, onStone, params(new Vec3(0.0, -ITEM_GRAVITY, 0.0)));
		assertEquals(0.3 * 0.6F * 0.98F, onStone.velocity.z, 1.0e-6);
		assertEquals(0.5 + 0.3, onStone.feet.z, 1.0e-9);

		ShipBlockStorage ice = floor(Blocks.ICE.defaultBlockState());
		ShipAttachment onIce = item(0.5, FLOOR_TOP, 0.5);
		onIce.onGround = true;
		onIce.velocity = new Vec3(0.0, 0.0, 0.3);
		CarriedItemMotion.step(ice, onIce, params(new Vec3(0.0, -ITEM_GRAVITY, 0.0)));
		assertEquals(0.3 * 0.98F * 0.98F, onIce.velocity.z, 1.0e-6);
	}

	@Test
	void stictionHoldsUpTo31DegreesThenItSlides() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		for (double degrees : new double[] {10.0, 20.0, 30.0}) {
			ShipAttachment state = item(0.5, FLOOR_TOP, 0.5);
			state.onGround = true;
			for (int tick = 0; tick < 100; tick++) {
				CarriedItemMotion.step(storage, state, params(tilted(degrees)));
			}
			assertEquals(0.5, state.feet.z, 1.0e-12, "immobile sur " + degrees + "°");
			assertTrue(state.onGround);
		}
		for (double degrees : new double[] {32.0, 45.0}) {
			ShipAttachment state = item(0.5, FLOOR_TOP, 0.5);
			state.onGround = true;
			for (int tick = 0; tick < 40; tick++) {
				CarriedItemMotion.step(storage, state, params(tilted(degrees)));
			}
			assertTrue(state.feet.z > 0.6, "glisse sur " + degrees + "° : " + state.feet.z);
			assertTrue(state.onGround, "en glissant, il reste sur le pont");
			assertEquals(FLOOR_TOP, state.feet.y, 1.0e-9);
		}
	}

	/** Dans le champ d'un vaisseau, l'objet tient jusqu'à 45°, puis glisse sans quitter le pont. */
	@Test
	void fieldGripHoldsUpTo45Degrees() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		for (double degrees : new double[] {30.0, 45.0, 50.0, 60.0}) {
			ShipAttachment state = item(0.5, FLOOR_TOP, 0.5);
			state.onGround = true;
			CarriedItemMotion.Params params = new CarriedItemMotion.Params(0.25F, 0.25F, tilted(degrees), AttachSettings.grip(1.0));
			for (int tick = 0; tick < 40; tick++) {
				CarriedItemMotion.step(storage, state, params);
			}
			if (degrees <= 45.0) {
				assertEquals(0.5, state.feet.z, 1.0e-12, "immobile sur " + degrees + "°");
			} else {
				assertTrue(state.feet.z > 1.0, "glisse sur " + degrees + "° : " + state.feet.z);
			}
			assertTrue(state.onGround);
		}
		assertEquals(AttachSettings.stiction, AttachSettings.grip(0.0), 0.0, "champ annulé par la gravité naturelle : adhérence habituelle");
	}

	@Test
	void slimeBouncesAndStoneStops() {
		// Chute de 3 blocs : sur la pierre, arrêt net ; sur le slime, rebond à 0,8 de la vitesse d'arrivée (non-vivant).
		ShipAttachment onStone = item(0.5, 4.0, 0.5);
		ShipBlockStorage stone = floor(Blocks.STONE.defaultBlockState());
		double maxAfterLanding = 0.0;
		boolean landed = false;
		for (int tick = 0; tick < 80; tick++) {
			CarriedItemMotion.step(stone, onStone, params(new Vec3(0.0, -ITEM_GRAVITY, 0.0)));
			landed |= onStone.onGround;
			if (landed) {
				maxAfterLanding = Math.max(maxAfterLanding, onStone.feet.y - FLOOR_TOP);
			}
		}
		assertEquals(0.0, maxAfterLanding, 1.0e-12, "aucun rebond sur la pierre");

		ShipAttachment onSlime = item(0.5, 4.0, 0.5);
		ShipBlockStorage slime = floor(Blocks.SLIME_BLOCK.defaultBlockState());
		Vec3 arrival = null;
		Vec3 departure = null;
		double apex = 0.0;
		for (int tick = 0; tick < 80; tick++) {
			Vec3 before = onSlime.velocity;
			CarriedItemMotion.step(slime, onSlime, params(new Vec3(0.0, -ITEM_GRAVITY, 0.0)));
			if (onSlime.onGround && departure == null) {
				arrival = before.add(0.0, -ITEM_GRAVITY, 0.0);
				departure = onSlime.velocity;
			}
			if (departure != null) {
				apex = Math.max(apex, onSlime.feet.y - FLOOR_TOP);
			}
		}
		assertTrue(departure != null && departure.y > 0.0, "rebond sur le slime : " + departure);
		// Rebond (× 0,8) puis traînée verticale (× 0,98) du même tick.
		assertEquals(-arrival.y * 0.8 * 0.98, departure.y, 1.0e-9);
		assertTrue(apex > 1.0 && apex < 3.0, "remonte moins haut qu'il n'est tombé : " + apex);
	}
}
