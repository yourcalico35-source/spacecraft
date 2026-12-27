package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.jetpack.JetpackMotion;
import com.spacecraft.survival.orientation.BodyOrientation;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Physique locale : parité avec les valeurs vanilla (marche, sprint, saut, vitesse terminale, glace), recul au bord,
 * adhérence sur un pont incliné, zéro G et vol créatif.
 */
class ShipLocalMotionTest {
	private static final Vec3 GRAVITY = new Vec3(0, -0.08, 0);
	private static final double FLOOR_TOP = 1.0;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Plancher de 64 × 64 en y = 0. */
	private static ShipBlockStorage floor(BlockState block) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = -32; x < 32; x++) {
			for (int z = -32; z < 32; z++) {
				storage.setBlockState(x, 0, z, block);
			}
		}
		return storage;
	}

	private static ShipLocalMotion.Params params(float speed, Vec3 gravity, boolean sprinting, boolean shift, boolean flying) {
		return new ShipLocalMotion.Params(0.6F, 1.8F, 0.6F, gravity, speed, sprinting ? 0.026F : 0.02F, 0.05F, 0.42F, 0.0F,
			sprinting, shift, flying, 0.0F, -1, false, null);
	}

	private static ShipAttachment standing(double x, double z) {
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(x, FLOOR_TOP, z), 0.0F, 0.0F);
		state.onGround = true;
		// Vitesse au repos d'un joueur debout chez vanilla : la gravité d'un tick, amortie (0,08 × 0,98).
		state.velocity = new Vec3(0, -0.0784, 0);
		return state;
	}

	/** Déplacement par tick en régime établi en avançant (lacet 0 : vers +Z). */
	private static double steadyWalk(BlockState block, float speed, boolean sprinting) {
		ShipBlockStorage storage = floor(block);
		ShipAttachment state = standing(0.5, -30);
		ShipLocalMotion.Params params = params(speed, GRAVITY, sprinting, false, false);
		ShipLocalMotion.Input input = new ShipLocalMotion.Input(0.0F, 0.98F, false, 0);
		double before = 0;
		for (int tick = 0; tick < 200; tick++) {
			before = state.feet.z;
			ShipLocalMotion.step(storage, state, params, input);
		}
		assertTrue(state.onGround);
		assertEquals(FLOOR_TOP, state.feet.y, 1.0e-9);
		return state.feet.z - before;
	}

	@Test
	void walkingMatchesVanillaSteadySpeed() {
		assertEquals(0.21586, steadyWalk(Blocks.STONE.defaultBlockState(), 0.1F, false), 1.0e-4);
	}

	@Test
	void sprintingMatchesVanillaSteadySpeed() {
		assertEquals(0.2806, steadyWalk(Blocks.STONE.defaultBlockState(), 0.13F, true), 1.0e-4);
	}

	@Test
	void jumpApexMatchesVanilla() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		ShipAttachment state = standing(0.5, 0.5);
		ShipLocalMotion.Params params = params(0.1F, GRAVITY, false, false, false);
		state.jumpRequested = true;
		double apex = 0;
		boolean left = false;
		for (int tick = 0; tick < 40; tick++) {
			ShipLocalMotion.step(storage, state, params, ShipLocalMotion.Input.NONE);
			apex = Math.max(apex, state.feet.y - FLOOR_TOP);
			left |= !state.onGround;
		}
		assertTrue(left, "le joueur a quitté le pont");
		assertEquals(1.2522, apex, 1.0e-3);
		assertTrue(state.onGround, "et il est retombé");
		assertEquals(FLOOR_TOP, state.feet.y, 1.0e-9);
	}

	@Test
	void terminalVelocityMatchesVanilla() {
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0, 0, 0), 0.0F, 0.0F);
		ShipLocalMotion.Params params = params(0.1F, GRAVITY, false, false, false);
		for (int tick = 0; tick < 600; tick++) {
			ShipLocalMotion.step(new ShipBlockStorage(), state, params, ShipLocalMotion.Input.NONE);
		}
		assertEquals(-3.92, state.velocity.y, 1.0e-3);
	}

	@Test
	void iceKeepsSliding() {
		ShipBlockStorage storage = floor(Blocks.ICE.defaultBlockState());
		ShipAttachment state = standing(0.5, -30);
		state.velocity = new Vec3(0, -0.0784, 0.3);
		ShipLocalMotion.Params params = params(0.1F, GRAVITY, false, false, false);
		ShipLocalMotion.step(storage, state, params, ShipLocalMotion.Input.NONE);
		// Friction de la glace 0,98 × 0,91.
		assertEquals(0.3 * 0.98F * 0.91F, state.velocity.z, 1.0e-6);
		ShipBlockStorage stone = floor(Blocks.STONE.defaultBlockState());
		ShipAttachment onStone = standing(0.5, -30);
		onStone.velocity = new Vec3(0, -0.0784, 0.3);
		ShipLocalMotion.step(stone, onStone, params, ShipLocalMotion.Input.NONE);
		assertEquals(0.3 * 0.6F * 0.91F, onStone.velocity.z, 1.0e-6);
	}

	@Test
	void crouchingAtTheEdgeDoesNotFall() {
		// Plancher 3 × 3 : on avance vers le bord +Z accroupi (entrée réduite comme vanilla : 0,98 × 0,3).
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 3; x++) {
			for (int z = 0; z < 3; z++) {
				storage.setBlockState(x, 0, z, Blocks.STONE.defaultBlockState());
			}
		}
		ShipAttachment state = standing(1.5, 1.5);
		ShipLocalMotion.Params params = params(0.1F, GRAVITY, false, true, false);
		ShipLocalMotion.Input input = new ShipLocalMotion.Input(0.0F, 0.98F * 0.3F, false, 0);
		for (int tick = 0; tick < 100; tick++) {
			ShipLocalMotion.step(storage, state, params, input);
			assertTrue(state.onGround, "toujours au sol au tick " + tick);
		}
		assertTrue(state.feet.z > 2.9 && state.feet.z < 3.3, "arrêté au bord : " + state.feet.z);
		assertEquals(FLOOR_TOP, state.feet.y, 1.0e-9);
		// Sans s'accroupir, il tombe.
		ShipAttachment walking = standing(1.5, 1.5);
		ShipLocalMotion.Params upright = params(0.1F, GRAVITY, false, false, false);
		for (int tick = 0; tick < 60; tick++) {
			ShipLocalMotion.step(storage, walking, upright, new ShipLocalMotion.Input(0.0F, 0.98F, false, 0));
		}
		assertTrue(walking.feet.y < 0.0, "tombé du bord : " + walking.feet);
	}

	/** Gravité d'un pont incliné de {@code degrees} autour de X (pente vers +Z). */
	private static Vec3 tilted(double degrees) {
		double radians = Math.toRadians(degrees);
		return new Vec3(0, -0.08 * Math.cos(radians), 0.08 * Math.sin(radians));
	}

	@Test
	void stictionHoldsOnGentleSlopeButNotOnSteepOne() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		ShipAttachment gentle = standing(0.5, 0.5);
		ShipLocalMotion.Params params20 = params(0.1F, tilted(20), false, false, false);
		for (int tick = 0; tick < 100; tick++) {
			ShipLocalMotion.step(storage, gentle, params20, ShipLocalMotion.Input.NONE);
		}
		assertEquals(0.5, gentle.feet.z, 1.0e-9, "immobile sur 20°");
		assertTrue(gentle.onGround);

		ShipAttachment steep = standing(0.5, 0.5);
		ShipLocalMotion.Params params45 = params(0.1F, tilted(45), false, false, false);
		for (int tick = 0; tick < 40; tick++) {
			ShipLocalMotion.step(storage, steep, params45, ShipLocalMotion.Input.NONE);
		}
		assertTrue(steep.feet.z > 1.0, "glisse sur 45° : " + steep.feet.z);
	}

	/** Dans le champ d'un vaisseau : debout et marche ordinaire jusqu'à 45°, au pas près de celle à plat ; glissade au-delà. */
	@Test
	void fieldGripHoldsUpTo45Degrees() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		for (int degrees : new int[] {30, 45}) {
			ShipAttachment still = standing(0.5, 0.5);
			ShipAttachment walking = standing(0.5, 0.5);
			ShipAttachment flat = standing(0.5, 0.5);
			ShipLocalMotion.Params tilted = params(0.1F, tilted(degrees), false, false, false).withField(1.0);
			ShipLocalMotion.Params straight = params(0.1F, GRAVITY, false, false, false);
			ShipLocalMotion.Input uphill = new ShipLocalMotion.Input(0.0F, -0.98F, false, 0);
			for (int tick = 0; tick < 40; tick++) {
				ShipLocalMotion.step(storage, still, tilted, ShipLocalMotion.Input.NONE);
				ShipLocalMotion.step(storage, walking, tilted, uphill);
				ShipLocalMotion.step(storage, flat, straight, uphill);
			}
			assertEquals(0.5, still.feet.z, 1.0e-12, "immobile sur " + degrees + "°");
			assertTrue(still.onGround && walking.onGround);
			assertEquals(flat.feet.z, walking.feet.z, 1.0e-9, "marche sur " + degrees + "° comme à plat");
		}
		ShipAttachment steep = standing(0.5, 0.5);
		for (int tick = 0; tick < 40; tick++) {
			ShipLocalMotion.step(storage, steep, params(0.1F, tilted(60), false, false, false).withField(1.0), ShipLocalMotion.Input.NONE);
		}
		assertTrue(steep.feet.z > 1.0, "glisse sur 60° : " + steep.feet.z);
	}

	/** Vitesse et place d'un joueur en l'air, sans aucun bloc autour, après {@code ticks} ticks. */
	private static ShipAttachment fallen(ShipLocalMotion.Params params, Vec3 velocity, int ticks) {
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), Vec3.ZERO, 0.0F, 0.0F);
		state.velocity = velocity;
		for (int tick = 0; tick < ticks; tick++) {
			ShipLocalMotion.step(new ShipBlockStorage(), state, params, ShipLocalMotion.Input.NONE);
		}
		return state;
	}

	/** Dans le champ d'un vaisseau, on tombe tout droit dans le sens de la gravité, aussi loin et aussi vite que vers le bas. */
	@Test
	void aFallInAFieldFollowsGravity() {
		for (int degrees : new int[] {5, 30, 45, 60, 90, 135, 180, -45}) {
			Vec3 way = tilted(degrees).scale(1.0 / 0.08);
			for (int ticks : new int[] {10, 20, 40}) {
				ShipAttachment state = fallen(params(0.1F, tilted(degrees), false, false, false).withField(1.0), Vec3.ZERO, ticks);
				ShipAttachment straight = fallen(params(0.1F, GRAVITY, false, false, false), Vec3.ZERO, ticks);
				assertEquals(0.0, state.feet.distanceTo(way.scale(-straight.feet.y)), 1.0e-9, degrees + "°, " + ticks + " ticks : " + state.feet);
				assertEquals(0.0, state.velocity.distanceTo(way.scale(-straight.velocity.y)), 1.0e-9, "vitesse à " + degrees + "°");
			}
		}
	}

	/** Gravité droite, vers le bas comme vers le haut : le champ ne change pas un bit, ni en l'air, ni au sol, ni au saut. */
	@Test
	void aStraightFieldChangesNothing() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		Random random = new Random(26);
		for (int round = 0; round < 200; round++) {
			Vec3 gravity = round % 2 == 0 ? GRAVITY : GRAVITY.scale(-1.0);
			double field = round % 3 == 0 ? 1.0 : random.nextDouble();
			ShipAttachment without = standing(0.5, 0.5);
			ShipAttachment with = new ShipAttachment(1, without.shipUuid, without.feet, 0.0F, 0.0F);
			with.onGround = true;
			with.velocity = without.velocity;
			for (int tick = 0; tick < 40; tick++) {
				ShipLocalMotion.Input input = new ShipLocalMotion.Input(random.nextFloat() - 0.5F, random.nextFloat() - 0.5F, false, 0);
				boolean jump = without.onGround && random.nextInt(4) == 0;
				without.jumpRequested = jump;
				with.jumpRequested = jump;
				ShipLocalMotion.step(storage, without, params(0.1F, gravity, false, false, false), input);
				ShipLocalMotion.step(storage, with, params(0.1F, gravity, false, false, false).withField(field), input);
				assertEquals(without.feet, with.feet, "tirage " + round + ", tick " + tick);
				assertEquals(without.velocity, with.velocity, "tirage " + round + ", tick " + tick);
			}
		}
	}

	/** De 0° à 5° : la chute change peu à peu, sans saut, même avec de l'élan. */
	@Test
	void theFallChangesSmoothlyFromStraightToTilted() {
		Vec3 thrown = new Vec3(0.2, 0.3, -0.15);
		Vec3 straight = fallen(params(0.1F, GRAVITY, false, false, false).withField(1.0), thrown, 40).feet;
		double before = 0.0;
		for (double degrees : new double[] {1.0e-6, 0.001, 0.1, 1.0, 2.0, 5.0}) {
			double gap = fallen(params(0.1F, tilted(degrees), false, false, false).withField(1.0), thrown, 40).feet.distanceTo(straight);
			assertTrue(gap > before && gap < 60.0 * Math.toRadians(degrees), "écart à " + degrees + "° : " + gap);
			before = gap;
		}
	}

	/** Sans champ de vaisseau, en vol créatif ou en lévitation : la traînée de vanilla, même de biais. L'échelle : {@code GravityAngleGameTests}. */
	@Test
	void onlyAFreeFallInAFieldChangesItsDrag() {
		Vec3 thrown = new Vec3(0.1, -0.2, 0.3);
		Vec3 pull = tilted(45);
		ShipAttachment free = fallen(params(0.1F, pull, false, false, false), thrown, 1);
		assertEquals(new Vec3((thrown.x + pull.x) * 0.91F, (thrown.y + pull.y) * 0.98F, (thrown.z + pull.z) * 0.91F), free.velocity, "sans champ");
		ShipLocalMotion.Params flying = params(0.1F, pull, false, false, true);
		assertEquals(fallen(flying, thrown, 10).feet, fallen(flying.withField(1.0), thrown, 10).feet, "vol créatif");
		ShipLocalMotion.Params levitating = new ShipLocalMotion.Params(0.6F, 1.8F, 0.6F, pull, 0.1F, 0.02F, 0.05F, 0.42F, 0.0F, false, false, false, 0.0F, 0,
			false, null);
		assertEquals(fallen(levitating, thrown, 10).feet, fallen(levitating.withField(1.0), thrown, 10).feet, "lévitation");
		// Champs qui s'annulent aux arrondis près : aucune direction, aucune vitesse aberrante.
		Vec3 rest = fallen(params(0.1F, new Vec3(1.0e-17, 0.0, -1.0e-17), false, false, false).withField(1.0), thrown, 10).velocity;
		assertTrue(Double.isFinite(rest.x) && Double.isFinite(rest.y) && Double.isFinite(rest.z), "gravité presque nulle : " + rest);
	}

	/** Saut sur un pont penché de 30° dans un champ : la hauteur habituelle, à un dixième de bloc près, et on retombe sur le pont, en aval. */
	@Test
	void aJumpOnATiltedDeckLandsBackOnIt() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		ShipAttachment state = standing(0.5, 0.5);
		ShipLocalMotion.Params params = params(0.1F, tilted(30), false, false, false).withField(1.0);
		state.jumpRequested = true;
		double apex = 0.0;
		int landed = -1;
		for (int tick = 1; tick <= 40; tick++) {
			ShipLocalMotion.step(storage, state, params, ShipLocalMotion.Input.NONE);
			apex = Math.max(apex, state.feet.y - FLOOR_TOP);
			landed = landed < 0 && state.onGround ? tick : landed;
		}
		assertEquals(1.2522, apex, 0.1, "sommet");
		assertTrue(landed >= 11 && landed <= 14, "retombé au tick " + landed);
		assertTrue(state.onGround && state.feet.z > 2.0 && state.feet.z < 3.5, "sur le pont, en aval : " + state.feet);
		assertEquals(FLOOR_TOP, state.feet.y, 1.0e-9);
	}

	@Test
	void zeroGravityFloats() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0.5, 3.0, 0.5), 0.0F, 0.0F);
		ShipLocalMotion.Params params = params(0.1F, Vec3.ZERO, false, false, false);
		for (int tick = 0; tick < 100; tick++) {
			ShipLocalMotion.step(storage, state, params, ShipLocalMotion.Input.NONE);
		}
		assertEquals(3.0, state.feet.y, 1.0e-12);
		assertFalse(state.onGround);
	}

	@Test
	void creativeFlightDampsVerticalSpeed() {
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0.5, 10.0, 0.5), 0.0F, 0.0F);
		state.velocity = new Vec3(0, 0.5, 0);
		ShipLocalMotion.Params params = params(0.1F, GRAVITY, false, false, true);
		ShipLocalMotion.step(new ShipBlockStorage(), state, params, ShipLocalMotion.Input.NONE);
		assertEquals(0.3, state.velocity.y, 1.0e-9);
		assertEquals(10.5, state.feet.y, 1.0e-9);
		// Montée : +0,15 par tick (vitesse de vol 0,05 × 3), puis × 0,6.
		state.velocity = Vec3.ZERO;
		ShipLocalMotion.step(new ShipBlockStorage(), state, params, new ShipLocalMotion.Input(0.0F, 0.0F, true, 1));
		assertEquals(0.15 * 0.6, state.velocity.y, 1.0e-6);
	}

	@Test
	void wallStopsWalkingAndFlagsCollision() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		for (int x = -32; x < 32; x++) {
			storage.setBlockState(x, 1, 3, Blocks.STONE.defaultBlockState());
			storage.setBlockState(x, 2, 3, Blocks.STONE.defaultBlockState());
		}
		ShipAttachment state = standing(0.5, 0.5);
		ShipLocalMotion.Params params = params(0.1F, GRAVITY, false, false, false);
		for (int tick = 0; tick < 40; tick++) {
			ShipLocalMotion.step(storage, state, params, new ShipLocalMotion.Input(0.0F, 0.98F, false, 0));
		}
		assertEquals(2.7, state.feet.z, 1.0e-6);
		assertTrue(state.horizontalCollision);
		assertFalse(state.minorHorizontalCollision, "bloqué de face : collision franche (le sprint s'arrête, comme vanilla)");
	}

	/**
	 * Coût d'un pas local (critère P3 : moins de 0,02 ms par joueur et par tick) : marche, virages et sauts sur un pont
	 * avec murs. Borne lâche ici (machines de test variées), valeur mesurée dans la sortie du test.
	 */
	@Test
	void localStepIsCheap() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		for (int x = -32; x < 32; x++) {
			storage.setBlockState(x, 1, 10, Blocks.STONE.defaultBlockState());
			storage.setBlockState(x, 2, 10, Blocks.STONE.defaultBlockState());
		}
		ShipLocalMotion.Params params = params(0.13F, GRAVITY, true, false, false);
		ShipAttachment state = standing(0.5, 0.5);
		int warmUp = 20_000;
		int measured = 50_000;
		for (int i = 0; i < warmUp + measured; i++) {
			if (i == warmUp) {
				state = standing(0.5, 0.5);
			}
			state.yaw = (i / 40) % 2 == 0 ? 0.0F : 180.0F;
			state.jumpRequested = i % 25 == 0 && state.onGround;
			ShipLocalMotion.step(storage, state, params, new ShipLocalMotion.Input(0.0F, 0.98F, false, 0));
		}
		long start = System.nanoTime();
		for (int i = 0; i < measured; i++) {
			state.yaw = (i / 40) % 2 == 0 ? 0.0F : 180.0F;
			state.jumpRequested = i % 25 == 0 && state.onGround;
			ShipLocalMotion.step(storage, state, params, new ShipLocalMotion.Input(0.0F, 0.98F, false, 0));
		}
		double millisPerStep = (System.nanoTime() - start) / 1.0e6 / measured;
		System.out.printf(Locale.ROOT, "[ShipLocalMotionTest] pas local : %.4f ms%n", millisPerStep);
		assertTrue(millisPerStep < 0.1, "pas local trop coûteux : " + millisPerStep + " ms");
	}

	// --- Jetpack (P5) --------------------------------------------------------------------------------

	private static ShipLocalMotion.Params jetParams(Vec3 gravity, JetpackMotion.Command jet) {
		return new ShipLocalMotion.Params(0.6F, 1.8F, 0.6F, gravity, 0.1F, 0.02F, 0.05F, 0.42F, 0.0F,
			false, false, false, 0.0F, -1, false, jet);
	}

	/** Hangar fermé : plancher en y = 0, plafond en y = 6, murs autour de [-4, 4]. */
	private static ShipBlockStorage hangar() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState wall = Blocks.STONE.defaultBlockState();
		for (int x = -5; x <= 5; x++) {
			for (int z = -5; z <= 5; z++) {
				storage.setBlockState(x, 0, z, wall);
				storage.setBlockState(x, 6, z, wall);
				for (int y = 1; y < 6; y++) {
					if (Math.abs(x) == 5 || Math.abs(z) == 5) {
						storage.setBlockState(x, y, z, wall);
					}
				}
			}
		}
		return storage;
	}

	@Test
	void jetpackHoversInLocalOneG() {
		ShipBlockStorage storage = hangar();
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0.5, 3.0, 0.5), 0.0F, 0.0F);
		ShipLocalMotion.Params params = jetParams(GRAVITY, JetpackMotion.Command.idle(true));
		for (int tick = 0; tick < 200; tick++) {
			ShipLocalMotion.step(storage, state, params, ShipLocalMotion.Input.NONE);
		}
		assertEquals(3.0, state.feet.y, 1.0e-9, "vol stationnaire : altitude locale tenue");
		assertFalse(state.onGround);
		assertEquals(0.08 / 0.12, state.jetThrottle, 1.0e-6);
	}

	@Test
	void jetpackStopsAtTheCeilingWithoutPenetrating() {
		ShipBlockStorage storage = hangar();
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0.5, 3.0, 0.5), 0.0F, 0.0F);
		ShipLocalMotion.Params params = jetParams(GRAVITY, new JetpackMotion.Command(0, 0, 1, true));
		for (int tick = 0; tick < 80; tick++) {
			ShipLocalMotion.step(storage, state, params, ShipLocalMotion.Input.NONE);
			assertTrue(state.feet.y + 1.8 <= 6.0 + 1.0e-7, "tête dans le plafond au tick " + tick + " : " + state.feet.y);
		}
		assertEquals(6.0 - 1.8, state.feet.y, 1.0e-6, "arrêté contre le plafond");
		assertTrue(state.verticalCollision);
	}

	@Test
	void walkingOnTheDeckIsUnchangedWithJetpackOn() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		ShipAttachment withJet = standing(0.5, -30);
		ShipAttachment without = standing(0.5, -30);
		ShipLocalMotion.Params jet = jetParams(GRAVITY, JetpackMotion.Command.idle(true));
		ShipLocalMotion.Params walk = params(0.1F, GRAVITY, false, false, false);
		ShipLocalMotion.Input forward = new ShipLocalMotion.Input(0.0F, 0.98F, false, 0);
		for (int tick = 0; tick < 100; tick++) {
			ShipLocalMotion.step(storage, withJet, jet, forward);
			ShipLocalMotion.step(storage, without, walk, forward);
			assertEquals(without.feet, withJet.feet, "au sol sans montée, c'est la marche (tick " + tick + ")");
		}
		assertEquals(0.0F, withJet.jetThrottle);
	}

	// --- Orientation libre (P6, point 7) -------------------------------------------------------------

	private static JetpackMotion.Command bodyJet(int forward, int strafe, int vertical, double yaw, double pitch, double roll) {
		JetpackMotion.Basis basis = BodyOrientation.basis(BodyOrientation.fromLook(yaw, pitch, roll, new Quaterniond()));
		return new JetpackMotion.Command(forward, strafe, vertical, true, Vec3.ZERO, basis);
	}

	@Test
	void freeOrientationJetpackCarriesEvenOnTheDeckAlongTheLocalBasis() {
		ShipBlockStorage storage = hangar();
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0.5, 1.0, 0.5), 0.0F, 0.0F);
		state.onGround = true;
		// Regard local vers le haut (tangage −90) : « avancer » pousse vers le plafond, au contact du pont compris.
		ShipLocalMotion.Params params = jetParams(Vec3.ZERO, bodyJet(1, 0, 0, 0.0, -90.0, 0.0));
		ShipLocalMotion.step(storage, state, params, ShipLocalMotion.Input.NONE);
		assertTrue(state.feet.y > 1.0 + 0.1, "poussée selon l'avant local, décollage sans montée : " + state.feet.y);
		assertEquals(1.0F, state.jetThrottle, 1.0e-6F);
		assertFalse(state.onGround);

		// Au contact, sans entrée, en apesanteur : la branche jetpack tourne (amortisseurs), rien ne bouge.
		ShipAttachment resting = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0.5, 1.0, 0.5), 0.0F, 0.0F);
		resting.onGround = true;
		resting.velocity = new Vec3(0.2, 0.0, 0.0);
		ShipLocalMotion.step(storage, resting, jetParams(Vec3.ZERO, bodyJet(0, 0, 0, 0.0, 0.0, 180.0)), ShipLocalMotion.Input.NONE);
		assertTrue(resting.jetThrottle > 0.0F, "amortisseurs du jetpack au contact (freinage)");
		assertEquals(0.1, resting.velocity.x, 1.0e-9, "freinage proportionnel (τ = 2 ticks) au lieu de la friction du sol");
	}

	@Test
	void withoutBasisTheDeckContactRuleIsUnchanged() {
		ShipBlockStorage storage = floor(Blocks.STONE.defaultBlockState());
		ShipAttachment withJet = standing(0.5, -30);
		ShipLocalMotion.step(storage, withJet, jetParams(GRAVITY, JetpackMotion.Command.idle(true)), ShipLocalMotion.Input.NONE);
		assertEquals(0.0F, withJet.jetThrottle, "sans base ni montée, au sol : marche");
	}

	// --- Dérive en apesanteur sans jetpack -------------------------------------------------------------

	private static ShipLocalMotion.Params driftParams(Vec3 gravity, boolean drift) {
		return new ShipLocalMotion.Params(0.6F, 1.8F, 0.6F, gravity, 0.1F, 0.02F, 0.05F, 0.42F, 0.0F,
			true, false, false, 0.0F, -1, false, null, drift);
	}

	/** Toutes les entrées tenues (avancer, côté, saut demandé, sprint) : aucune accélération, vitesse et gravité ignorées. */
	private static final ShipLocalMotion.Input ALL_KEYS = new ShipLocalMotion.Input(0.98F, 0.98F, true, 0);

	@Test
	void driftIgnoresInputsAndKeepsItsVelocityWithoutDrag() {
		ShipBlockStorage storage = hangar();
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0.5, 3.0, 0.5), 0.0F, 0.0F);
		Vec3 velocity = new Vec3(0.05, 0.02, -0.03);
		state.velocity = velocity;
		// Gravité résiduelle (bande d'hystérésis) : ignorée aussi.
		ShipLocalMotion.Params params = driftParams(new Vec3(0.0, -0.006, 0.0), true);
		for (int tick = 0; tick < 40; tick++) {
			state.jumpRequested = true;
			ShipLocalMotion.step(storage, state, params, ALL_KEYS);
			assertEquals(velocity, state.velocity, "vitesse conservée, sans traînée ni gravité (tick " + tick + ")");
			assertFalse(state.jumped, "pas de saut en dérive");
		}
		assertTrue(state.feet.distanceTo(new Vec3(0.5, 3.0, 0.5).add(velocity.scale(40))) < 1.0e-9, "dérive rectiligne : " + state.feet);
		assertEquals(0.0F, state.jetThrottle);
	}

	@Test
	void driftAtRestDoesNotMove() {
		ShipBlockStorage storage = hangar();
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0.5, 1.0, 0.5), 0.0F, 0.0F);
		state.onGround = true;
		state.velocity = Vec3.ZERO;
		ShipLocalMotion.Params params = driftParams(Vec3.ZERO, true);
		for (int tick = 0; tick < 20; tick++) {
			state.jumpRequested = true;
			ShipLocalMotion.step(storage, state, params, ALL_KEYS);
		}
		assertEquals(new Vec3(0.5, 1.0, 0.5), state.feet, "immobile : ni marche, ni saut");
		assertEquals(Vec3.ZERO, state.velocity);
	}

	@Test
	void driftStopsAgainstAWallAndKeepsTheOtherComponents() {
		ShipBlockStorage storage = hangar();
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(3.5, 3.0, 0.5), 0.0F, 0.0F);
		state.velocity = new Vec3(0.3, 0.0, 0.02);
		ShipLocalMotion.Params params = driftParams(Vec3.ZERO, true);
		for (int tick = 0; tick < 10; tick++) {
			ShipLocalMotion.step(storage, state, params, ShipLocalMotion.Input.NONE);
		}
		assertEquals(5.0 - 0.3, state.feet.x, 1.0e-6, "arrêté contre le mur");
		assertEquals(0.0, state.velocity.x, 0.0, "composante bloquée annulée");
		assertEquals(0.02, state.velocity.z, 1.0e-12, "composante libre conservée");
	}

	@Test
	void withoutTheDriftFlagTheSameInputsStillMove() {
		ShipBlockStorage storage = hangar();
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0.5, 3.0, 0.5), 0.0F, 0.0F);
		state.velocity = Vec3.ZERO;
		ShipLocalMotion.Params params = driftParams(Vec3.ZERO, false);
		for (int tick = 0; tick < 20; tick++) {
			ShipLocalMotion.step(storage, state, params, ALL_KEYS);
		}
		assertTrue(state.feet.horizontalDistanceSqr() > 0.5 * 0.5 + 0.01, "contrôle aérien vanilla sans le drapeau : " + state.feet);
		assertTrue(state.velocity.horizontalDistance() < 0.3, "traînée vanilla sans le drapeau");
	}
}
