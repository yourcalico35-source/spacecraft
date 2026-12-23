package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.DoubleFunction;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Géométrie des coques en mouvement face à un joueur non attaché ({@link HullPath}, audit du 2026-12-05, 1.H2, sixième et septième
 * passages) : sortie libre dans le monde identique à la poussée d'avant quand rien ne la gêne, coincé entre une coque et un mur du
 * monde, préférence du haut, englouti ; sortie balayée (ni vitre, ni porte, ni mur, ni plancher traversés) ; rejeu tick par tick d'une paroi qui avance, d'un saut de pose et d'un recul ; pas du joueur
 * (barreaux, glissade, coin contourné dans l'ordre des axes, marche, vraie boîte sous rotation, départ englouti).
 */
class HullPathTest {
	static {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static final BlockState STONE = Blocks.STONE.defaultBlockState();
	private static final float WIDTH = 0.6F;
	private static final float HEIGHT = 1.8F;
	private static final double SLACK = AttachSettings.contactSlack;

	/** Monde minimal : quelques blocs posés, de l'air ailleurs. */
	private static final class World implements CollisionGetter {
		private final Map<BlockPos, BlockState> blocks = new HashMap<>();
		private final WorldBorder border = new WorldBorder();

		World set(int x, int y, int z, BlockState state) {
			blocks.put(new BlockPos(x, y, z), state);
			return this;
		}

		@Override
		public WorldBorder getWorldBorder() {
			return border;
		}

		@Override
		public BlockGetter getChunkForCollisions(int chunkX, int chunkZ) {
			return this;
		}

		@Override
		public List<VoxelShape> getEntityCollisions(@Nullable Entity source, AABB testArea) {
			return List.of();
		}

		@Override
		public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
			return null;
		}

		@Override
		public BlockState getBlockState(BlockPos pos) {
			return blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState());
		}

		@Override
		public FluidState getFluidState(BlockPos pos) {
			return getBlockState(pos).getFluidState();
		}

		@Override
		public int getHeight() {
			return 384;
		}

		@Override
		public int getMinY() {
			return -64;
		}
	}

	/** Pose sans rotation, l'origine locale au point monde {@code origin} (centre de masse en l'origine locale). */
	private static ShipTransform at(double x, double y, double z) {
		return new ShipTransform(new Vector3d(x, y, z), new Quaterniond(), new Vector3d());
	}

	/** Pose tournée de {@code yawDegrees} autour de y, l'origine locale en l'origine du monde. */
	private static ShipTransform yaw(double yawDegrees) {
		return new ShipTransform(new Vector3d(), new Quaterniond().rotationY(Math.toRadians(yawDegrees)), new Vector3d());
	}

	private static void fill(ShipBlockStorage storage, int x0, int y0, int z0, int x1, int y1, int z1, BlockState state) {
		for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
			storage.setBlockState(pos.getX(), pos.getY(), pos.getZ(), state);
		}
	}

	/** Paroi d'un bloc d'épaisseur : x local de 0 à 1, y de 0 à 3, z de −2 à 3. */
	private static ShipBlockStorage wall() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, -2, 0, 2, 2, STONE);
		return storage;
	}

	/** Cabine ouverte en z : parois en x local 0 et 5 (y de 0 à 3, z de −2 à 3), plancher en y = −1 ; intérieur x de 1 à 5. */
	private static ShipBlockStorage cabin() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, -2, 0, 2, 2, STONE);
		fill(storage, 5, 0, -2, 5, 2, 2, STONE);
		fill(storage, 0, -1, -2, 5, -1, 2, STONE);
		return storage;
	}

	private static AABB box(Vec3 feet) {
		return AttachFrames.box(WIDTH, HEIGHT, feet);
	}

	private static void assertVec(Vec3 expected, Vec3 actual) {
		assertEquals(expected.x, actual.x, 1.0e-9, "x de " + actual);
		assertEquals(expected.y, actual.y, 1.0e-9, "y de " + actual);
		assertEquals(expected.z, actual.z, 1.0e-9, "z de " + actual);
	}

	/** Comme {@link #assertVec}, au cent-millième (distances de sortie). */
	private static void assertNear(Vec3 expected, Vec3 actual) {
		assertTrue(expected.distanceTo(actual) < 1.0e-5, "attendu " + expected + ", obtenu " + actual);
	}

	// --- Sorties ------------------------------------------------------------------------------------

	/**
	 * Régression « aucune différence » : sans monde, quand la coque vient de passer sur la boîte en suivant sa sortie (joueur honnête
	 * poussé), la sortie est celle de {@link ShipLocalCollider#minimumTranslation} (la poussée d'avant), pour des boîtes et des poses
	 * tirées au hasard autour d'un vaisseau en escalier (pont, paroi, dalles, barreaux, bloc massif), à plat et tourné. Coque
	 * immobile (huitième passage) : la même sortie si elle ne traverse pas la coque ; sinon une autre qui ne la traverse pas, ou
	 * aucune (écrasé).
	 */
	@Test
	void exitEqualsMinimumTranslationWhenWorldIsFree() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, 0, 4, 0, 4, STONE);
		fill(storage, 0, 1, 0, 0, 2, 4, STONE);
		fill(storage, 2, 1, 2, 3, 1, 3, Blocks.STONE_SLAB.defaultBlockState());
		storage.setBlockState(4, 1, 1, Blocks.IRON_BARS.defaultBlockState().setValue(IronBarsBlock.EAST, true));
		// Bloc massif de 5 × 5 × 5 : des boîtes englouties.
		fill(storage, 6, 0, 0, 10, 4, 4, STONE);
		ShipTransform[] poses = {at(0.0, 0.0, 0.0), yaw(30.0),
			new ShipTransform(new Vector3d(1.5, -0.25, 0.75), new Quaterniond().rotationXYZ(0.2, 0.7, -0.1), new Vector3d(2.0, 0.5, 2.0))};
		Random random = new Random(42L);
		int pushed = 0;
		int engulfed = 0;
		int same = 0;
		int pinned = 0;
		int vanilla = 0;
		for (ShipTransform pose : poses) {
			for (int i = 0; i < 4_000; i++) {
				Vec3 local = new Vec3(-1.0 + 13.0 * random.nextDouble(), -1.5 + 6.5 * random.nextDouble(), -1.0 + 7.0 * random.nextDouble());
				AABB world = box(pose.toWorld(local));
				AABB localBox = pose.toLocalAabb(world);
				Vec3 expected = ShipLocalCollider.minimumTranslation(storage, localBox, ShipPusher.MAX_PUSH);
				// La coque arrive de 3 blocs dans le sens de la sortie : la boîte en était libre à l'échantillon d'avant.
				Vec3 motion = expected == null || expected.lengthSqr() == 0.0 ? Vec3.ZERO : expected.normalize().scale(3.0);
				HullPath.Exit exit = HullPath.exit(storage, pose, world, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, motion);
				// Coque arrêtée (neuvième passage) : arrivée à rebours de la sortie la plus courte, la mémoire seule décide.
				HullPath.Exit still = expected == null || expected.lengthSqr() == 0.0 ? null
					: HullPath.exit(storage, pose, world, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, Vec3.ZERO, HullPath.Crush.arrived(expected.scale(-1.0)));
				if (expected == null) {
					assertNull(exit, "sortie trouvée en " + local);
					engulfed++;
				} else if (expected.lengthSqr() == 0.0) {
					assertSame(HullPath.Exit.NONE, exit, "boîte libre en " + local);
				} else {
					assertNotNull(exit, "aucune sortie en " + local);
					assertVec(expected, exit.local());
					assertVec(pose.toWorldDir(expected), exit.world());
					pushed++;
					// Formes apparues sans mouvement (porte qui se ferme) : règle vanilla, la plus courte, sauf au travers d'une forme que
					// la boîte ne recoupait pas ; vaisseau apparu : coincé.
					HullPath.Exit changed = HullPath.exit(storage, pose, world, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, Vec3.ZERO,
						changed(storage, pose, world));
					if (changed != null) {
						assertTrue(changed.local().length() >= expected.length() - 1.0e-6, "formes changées : plus courte que vanilla en " + local);
						assertTrue(ShipLocalCollider.isFree(storage, localBox.move(changed.local())), "formes changées : non libre en " + local);
						if (changed.local().distanceToSqr(expected) < 1.0e-10) {
							vanilla++;
						}
					}
					assertNull(HullPath.exit(storage, pose, world, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, Vec3.ZERO,
						HullPath.Crush.of(HullPath.Crush.APPEARED)), "vaisseau apparu : sortie en " + local);
					if (still == null) {
						pinned++;
					} else {
						assertTrue(still.local().dot(expected) <= 1.0e-9, "sortie à rebours de l'arrivée en " + local);
						assertTrue(ShipLocalCollider.isFree(storage, localBox.move(still.local())), "sortie non libre en " + local);
						same++;
					}
				}
			}
		}
		assertTrue(pushed > 1_000 && engulfed > 10, "échantillon trop pauvre : " + pushed + " poussées, " + engulfed + " englouties");
		assertTrue(same > 100 && pinned > 100, "coque arrêtée : " + same + " sorties de biais, " + pinned + " écrasés");
		assertTrue(vanilla > pushed / 2, "formes changées : " + vanilla + " sorties vanilla sur " + pushed);
	}

	/**
	 * Écrasé (huitième passage, règle de l'utilisateur) : la paroi recouvre le joueur de 0,1 bloc, un mur du monde touche l'autre face
	 * de sa boîte, le sol est sous lui. La sortie la plus courte (0,1 bloc, vers le mur) est écartée ; celle par l'arrière (1,5 bloc)
	 * traverserait la paroi : aucune sortie, le joueur reste, que la coque soit immobile, qu'elle avance vers le mur ou qu'elle recule
	 * (il la recoupait déjà : elle ne l'emporte pas au travers). Rejeu d'une paroi qui avance jusqu'à le recouvrir : il ne bouge pas.
	 */
	@Test
	void crushedAgainstTheWorldStaysPut() {
		ShipBlockStorage storage = wall();
		// Paroi en x monde de 0,5 à 1,5 ; boîte de 1,4 à 2,0 ; pierre du monde de 2 à 3 ; sol sous la boîte.
		ShipTransform pose = at(0.5, 0.0, 0.0);
		Vec3 feet = new Vec3(1.7, 0.0, 0.5);
		AABB player = box(feet);
		World world = new World().set(2, 0, 0, STONE).set(2, 1, 0, STONE).set(1, -1, 0, STONE);
		HullPath.WorldProbe probe = HullPath.world(world, null);
		// Formes changées (règle vanilla) : la sortie la plus courte ; sans mémoire ni mouvement, coincé (dixième passage).
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD), "arrivée inconnue : coincé");
		HullPath.Exit free = HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, Vec3.ZERO,
			changed(storage, pose, player));
		assertNotNull(free);
		assertEquals(0.1, free.world().x, 1.0e-5, "sans monde : vers l'avant");
		assertTrue(probe.entersNew(player, free.world()), "la sortie vers l'avant entre dans le mur");
		HullPath.Crush toWall = HullPath.Crush.arrived(new Vec3(1.0, 0.0, 0.0));
		assertTrue(HullPath.crossesHull(storage, pose.toLocalAabb(player), new Vec3(-1.5, 0.0, 0.0), Vec3.ZERO, toWall), "l'arrière traverse la paroi");
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, probe, Vec3.ZERO, toWall), "coque arrêtée");
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, probe, new Vec3(0.25, 0.0, 0.0)), "coque qui avance");
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, probe, new Vec3(-0.25, 0.0, 0.0), toWall), "coque qui recule");
		// Paroi qui avance de 0,25 bloc par tick : au contact au tick 4, elle recouvre toute la boîte au tick 7.
		DoubleFunction<ShipTransform> poses = tick -> at(-0.5 + 0.25 * tick, 0.0, 0.0);
		HullPath.Replay replay = HullPath.replay(storage, poses, 0.0, 7.0, feet, WIDTH, HEIGHT, probe);
		assertTrue(replay.engulfed(), "écrasé : aucune sortie");
		assertVec(feet, replay.feet());
		assertEquals(0, replay.pushes());
	}

	/**
	 * Écrasé sous un plancher qui descend (huitième passage) : le haut traverserait le plancher (à rebours du mouvement), les côtés
	 * aussi (il dépasse les deux faces) ; seul le bas le suit, et le sol l'arrête. Au bord du plancher, le côté qui s'en éloigne vaut.
	 */
	@Test
	void descendingFloorPinsThePlayer() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, -2, 0, -2, 2, 0, 2, STONE);
		// Plancher en y monde de 1,5 à 2,5 qui descend de 0,25 bloc par tick ; boîte de 0,6 à 2,4 ; sol en y < 0.
		ShipTransform pose = at(0.0, 1.5, 0.0);
		Vec3 down = new Vec3(0.0, -0.25, 0.0);
		World ground = new World();
		for (int x = -3; x <= 3; x++) {
			for (int z = -3; z <= 3; z++) {
				ground.set(x, -1, z, STONE);
			}
		}
		HullPath.WorldProbe probe = HullPath.world(ground, null);
		AABB under = box(new Vec3(0.5, 0.6, 0.5));
		AABB local = pose.toLocalAabb(under);
		// Enfoncée de 0,9 bloc, plus que le mouvement d'un échantillon : arrivée inconnue sans mémoire (coincé, dixième passage) ;
		// arrivée par le haut connue, le bas suit.
		assertNull(HullPath.exit(storage, pose, under, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, down), "arrivée inconnue : coincé");
		HullPath.Crush fromAbove = HullPath.Crush.arrived(down);
		HullPath.Exit free = HullPath.exit(storage, pose, under, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, down, fromAbove);
		assertNotNull(free);
		assertNear(new Vec3(0.0, -0.9, 0.0), free.world());
		assertEquals(1.9, HullPath.exits(storage, pose, under, ShipPusher.MAX_PUSH).get(1).y, 1.0e-5, "montage : le haut à 1,9 bloc");
		assertTrue(HullPath.crossesHull(storage, local, new Vec3(0.0, 1.9, 0.0), down), "le haut traverse le plancher");
		assertTrue(HullPath.crossesHull(storage, local, new Vec3(0.0, 1.9, 0.0), new Vec3(0.0, -1.0, 0.0)), "plancher neuf, à rebours");
		assertNull(HullPath.exit(storage, pose, under, ShipPusher.MAX_PUSH, probe, down), "écrasé contre le sol");
		assertNull(HullPath.exit(storage, pose, under, ShipPusher.MAX_PUSH, probe, Vec3.ZERO, HullPath.Crush.arrived(down)), "coque arrêtée");
		// Au bord est du plancher (x de −2 à 3) : la boîte de 2,8 à 3,4 en sort vers l'est.
		HullPath.Exit edge = HullPath.exit(storage, pose, box(new Vec3(3.1, 0.6, 0.5)), ShipPusher.MAX_PUSH, probe, down,
			HullPath.Crush.arrived(down));
		assertNotNull(edge, "au bord : sortie de côté");
		assertNear(new Vec3(0.2, 0.0, 0.0), edge.world());
	}

	/**
	 * Élément mince traversé d'un coup (huitième passage) : une proue d'un bloc qui avance de 1,2 bloc en un échantillon recouvre la
	 * boîte, qui en dépasse vers l'intérieur. La sortie la plus courte (vers l'intérieur) irait à rebours : la boîte est poussée devant
	 * la proue, d'où elle venait.
	 */
	@Test
	void thinProwJumpPushesAlongTheMotion() {
		ShipBlockStorage storage = wall();
		// Proue en x monde de 0,5 à 1,5 ; boîte de 0,4 à 1,0 (venue de 1,6 à 2,2, devant la proue).
		ShipTransform pose = at(0.5, 0.0, 0.0);
		AABB player = box(new Vec3(0.7, 0.0, 0.5));
		Vec3 motion = new Vec3(1.2, 0.0, 0.0);
		List<Vec3> exits = HullPath.exits(storage, pose, player, ShipPusher.MAX_PUSH);
		assertEquals(-0.5, exits.get(0).x, 1.0e-5, "la plus courte vers l'intérieur : " + exits);
		HullPath.Exit exit = HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, motion);
		assertNotNull(exit);
		assertNear(new Vec3(1.1, 0.0, 0.0), exit.world());
	}

	/** Le haut est préféré s'il ne dépasse pas la sortie la plus courte de plus de 0,1 bloc ; au-delà, la plus courte. */
	@Test
	void upIsPreferredWithinATenth() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, 0, 4, 0, 4, STONE);
		// Recouvre le bord ouest du pont de 0,04 bloc et son dessus de 0,12 : le haut (0,12) l'emporte sur l'ouest (0,04).
		// Formes changées (règle vanilla : sortie la plus courte, le haut préféré) ; sans mémoire, coincé (dixième passage).
		HullPath.Exit up = HullPath.exit(storage, ShipTransform.IDENTITY, box(new Vec3(-0.26, 0.88, 2.0)), ShipPusher.MAX_PUSH, HullPath.NO_WORLD,
			Vec3.ZERO, changed(storage, ShipTransform.IDENTITY, box(new Vec3(-0.26, 0.88, 2.0))));
		assertNotNull(up);
		assertTrue(up.lifted(), "poussée vers le haut attendue : " + up.local());
		assertEquals(0.12, up.local().y, 1.0e-5);
		// Dessus recouvert de 0,2 : l'ouest (0,04) l'emporte.
		HullPath.Exit west = HullPath.exit(storage, ShipTransform.IDENTITY, box(new Vec3(-0.26, 0.8, 2.0)), ShipPusher.MAX_PUSH, HullPath.NO_WORLD,
			Vec3.ZERO, changed(storage, ShipTransform.IDENTITY, box(new Vec3(-0.26, 0.8, 2.0))));
		assertNotNull(west);
		assertFalse(west.lifted());
		assertEquals(-0.04, west.local().x, 1.0e-5);
		List<Vec3> exits = HullPath.exits(storage, ShipTransform.IDENTITY, box(new Vec3(-0.26, 0.8, 2.0)), ShipPusher.MAX_PUSH);
		assertEquals(0.2, exits.get(1).y, 1.0e-5, "le haut ensuite : " + exits);
	}

	/**
	 * Englouti dans la masse : aucune sortie à 2 blocs ; à 4 blocs, il y en a (paroi épaisse), mais toutes traversent la coque
	 * (huitième passage) : seule vaut celle qui suit la masse qui vient de passer sur lui.
	 */
	@Test
	void noExitBeyondMaxPush() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, 0, 4, 4, 4, STONE);
		AABB player = box(new Vec3(2.5, 1.5, 2.5));
		assertTrue(HullPath.exits(storage, ShipTransform.IDENTITY, player, ShipPusher.MAX_PUSH).isEmpty());
		assertNull(HullPath.exit(storage, ShipTransform.IDENTITY, player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD));
		assertEquals(6, HullPath.exits(storage, ShipTransform.IDENTITY, player, AttachSettings.hullPinnedReach).size());
		assertNull(HullPath.exit(storage, ShipTransform.IDENTITY, player, AttachSettings.hullPinnedReach, HullPath.NO_WORLD), "à travers la masse");
		HullPath.Exit far = HullPath.exit(storage, ShipTransform.IDENTITY, player, AttachSettings.hullPinnedReach, HullPath.NO_WORLD,
			new Vec3(3.0, 0.0, 0.0));
		assertNotNull(far, "aucune sortie à 4 blocs");
		assertNear(new Vec3(2.8, 0.0, 0.0), far.local());
	}

	// --- Sorties balayées (septième passage) -------------------------------------------------------

	/** Le balayage d'une boîte qui glisse : entrée, traversée complète, contact de surface, départ déjà dedans, sens contraire. */
	@Test
	void sweepHitsFollowsTheWholePath() {
		AABB box = new AABB(0.0, 0.0, 0.0, 0.6, 1.8, 0.6);
		// Plaque de 0,125 en x de 1,0 à 1,125 : traversée de part en part par un pas de 2 blocs, atteinte par un pas de 0,45.
		assertTrue(HullPath.sweepHits(box, new Vec3(2.0, 0.0, 0.0), 1.0, 0.0, 0.0, 1.125, 1.0, 1.0));
		assertTrue(HullPath.sweepHits(box, new Vec3(0.45, 0.0, 0.0), 1.0, 0.0, 0.0, 1.125, 1.0, 1.0));
		assertFalse(HullPath.sweepHits(box, new Vec3(0.4, 0.0, 0.0), 1.0, 0.0, 0.0, 1.125, 1.0, 1.0), "contact de surface");
		assertFalse(HullPath.sweepHits(box, new Vec3(-2.0, 0.0, 0.0), 1.0, 0.0, 0.0, 1.125, 1.0, 1.0), "sens contraire");
		// En diagonale : passe à côté (le coin de la boîte ne l'atteint jamais en même temps sur les deux axes).
		assertFalse(HullPath.sweepHits(box, new Vec3(2.0, 0.0, 2.0), 1.0, 0.0, -1.5, 1.125, 1.0, -0.5));
		assertTrue(HullPath.sweepHits(box, new Vec3(2.0, 0.0, 0.0), 1.0, 0.0, 0.5, 1.125, 1.0, 1.5));
	}

	/**
	 * Vitre (B2) : la paroi recouvre le joueur ; sa sortie la plus courte (+x, 0,73 bloc) passerait une vitre du monde qui tient dans
	 * l'écart de 0,13 bloc entre sa boîte et la face de la paroi : la boîte d'arrivée est libre, le chemin ne l'est pas. L'arrière
	 * (−x, 0,87) traverserait la paroi (huitième passage) : il sort par le bas (1,8) ; sol dessous, il est écrasé.
	 */
	@Test
	void exitDoesNotPassAGlassPane() {
		ShipBlockStorage storage = wall();
		// Paroi en x monde de 1,565 à 2,565 ; boîte de 1,835 à 2,435 ; vitre nord-sud en x de 2,4375 à 2,5625.
		ShipTransform pose = at(1.565, 0.0, 0.0);
		AABB player = box(new Vec3(2.135, 0.0, 0.5));
		BlockState pane = Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.NORTH, true).setValue(IronBarsBlock.SOUTH, true);
		World world = new World().set(2, 0, 0, pane).set(2, 1, 0, pane);
		// La paroi vient de passer sur lui vers +x (huitième passage : l'arrière irait à rebours, à travers elle).
		Vec3 motion = new Vec3(2.0, 0.0, 0.0);
		HullPath.Exit free = HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, motion);
		assertNotNull(free);
		assertEquals(0.73, free.world().x, 1.0e-5, "sans monde : vers l'avant");
		assertTrue(world.noCollision(player.move(free.world())), "montage : la boîte d'arrivée recoupe la vitre");
		assertTrue(world.noCollision(player), "montage : départ dans la vitre");
		HullPath.Exit exit = HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.world(world, null), motion);
		assertNotNull(exit, "aucune sortie libre");
		assertNear(new Vec3(0.0, -1.8, 0.0), exit.world());
		world.set(1, -1, 0, STONE).set(2, -1, 0, STONE);
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.world(world, null), motion), "sol : écrasé");
	}

	/**
	 * Porte fermée (B2) : la paroi vient de passer sur lui vers +x ; la sortie qui la suit (+x, 0,8) passerait une porte de 3/16 de
	 * bloc ; l'arrière (−x, 0,8) entre dans un mur du monde (et traverserait la paroi), le bas (1,8) dans le sol ; le haut et les côtés
	 * sont au-delà de 2 blocs. Aucune sortie : le joueur reste où il est (le rejeu, coque immobile, le laisse, englouti).
	 */
	@Test
	void exitDoesNotPassAClosedDoor() {
		ShipBlockStorage storage = wall();
		// Paroi en x monde de 1,194 à 2,194 ; boîte de 1,394 à 1,994 ; porte fermée tournée vers l'est : x de 2 à 2,1875.
		ShipTransform pose = at(1.194, 0.0, 0.0);
		AABB player = box(new Vec3(1.694, 0.0, 0.5));
		BlockState door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.EAST);
		World world = new World().set(2, 0, 0, door).set(2, 1, 0, door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER))
			.set(0, 0, 0, STONE).set(0, 1, 0, STONE).set(1, -1, 0, STONE).set(2, -1, 0, STONE);
		AABB shape = door.getCollisionShape(world, new BlockPos(2, 0, 0)).bounds();
		assertEquals(0.0, shape.minX, 1.0e-9, "montage : porte du côté ouest du bloc");
		assertEquals(0.1875, shape.maxX, 1.0e-9, "montage : porte de 3/16");
		Vec3 motion = new Vec3(2.0, 0.0, 0.0);
		HullPath.Exit free = HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, motion);
		assertNotNull(free);
		assertEquals(0.8, free.world().x, 1.0e-5, "sans monde : 0,8 bloc vers l'avant");
		Vec3 forward = new Vec3(0.8, 0.0, 0.0);
		assertTrue(world.noCollision(player.move(forward)), "montage : la boîte d'arrivée recoupe la porte");
		assertTrue(world.noCollision(player), "montage : départ dans le monde");
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.world(world, null), motion), "sortie à travers la porte");
		HullPath.Replay replay = HullPath.replay(storage, tick -> pose, 0.0, 1.0, new Vec3(1.694, 0.0, 0.5), WIDTH, HEIGHT,
			HullPath.world(world, null));
		assertTrue(replay.engulfed(), "rejeu : sortie trouvée");
		assertVec(new Vec3(1.694, 0.0, 0.5), replay.feet());
	}

	/**
	 * Mur du monde (B2) : englouti dans une masse de 3 blocs d'épaisseur qui vient de passer sur lui vers +x, la sortie qui la suit
	 * (+x, 1,62) traverserait un bloc de pierre du monde de part en part (arrivée libre au-delà) ; il sort par le bas (1,8), qui
	 * s'éloigne de la masse (la masse dépasse sa tête, pas ses pieds).
	 */
	@Test
	void exitDoesNotCrossAStoneWall() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, -2, 2, 2, 2, STONE);
		// Masse en x monde de 1,01 à 4,01 ; boîte de 2,39 à 2,99 ; pierre de 3 à 4.
		ShipTransform pose = at(1.01, 0.0, 0.0);
		AABB player = box(new Vec3(2.69, 0.0, 0.5));
		World world = new World().set(3, 0, 0, STONE).set(3, 1, 0, STONE);
		Vec3 motion = new Vec3(2.0, 0.0, 0.0);
		HullPath.Exit free = HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, motion);
		assertNotNull(free);
		assertEquals(1.62, free.world().x, 1.0e-5, "sans monde : vers l'avant");
		assertTrue(world.noCollision(player.move(free.world())), "montage : la boîte d'arrivée recoupe la pierre");
		HullPath.Exit exit = HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.world(world, null), motion);
		assertNotNull(exit, "aucune sortie libre");
		assertNear(new Vec3(0.0, -1.8, 0.0), exit.world());
	}

	/**
	 * Plancher (B2, sortie lointaine de la fin de tick, {@link AttachSettings#hullPinnedReach}) : englouti au cœur d'une masse de
	 * 5 × 5 × 5 qui vient de passer sur lui vers le haut ; les quatre côtés (2,8) et le bas (3,3) traverseraient la masse (huitième
	 * passage), il sort par le haut (3,5). Une dalle du monde en travers du haut : aucune sortie.
	 */
	@Test
	void farExitDoesNotCrossAFloor() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, 0, 4, 4, 4, STONE);
		AABB player = box(new Vec3(2.5, 1.5, 2.5));
		World world = new World().set(2, 2, 0, STONE).set(2, 2, 4, STONE).set(0, 2, 2, STONE).set(4, 2, 2, STONE)
			.set(2, 0, 2, Blocks.STONE_SLAB.defaultBlockState());
		double reach = AttachSettings.hullPinnedReach;
		Vec3 motion = new Vec3(0.0, 6.0, 0.0);
		assertEquals(2.8, HullPath.exits(storage, ShipTransform.IDENTITY, player, reach).get(0).length(), 1.0e-5, "montage : un côté d'abord");
		HullPath.Exit free = HullPath.exit(storage, ShipTransform.IDENTITY, player, reach, HullPath.NO_WORLD, motion);
		assertNotNull(free);
		assertNear(new Vec3(0.0, 3.5, 0.0), free.world());
		HullPath.Exit exit = HullPath.exit(storage, ShipTransform.IDENTITY, player, reach, HullPath.world(world, null), motion);
		assertNotNull(exit, "aucune sortie libre");
		assertNear(new Vec3(0.0, 3.5, 0.0), exit.world());
		world.set(2, 4, 2, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
		assertTrue(world.noCollision(player.move(exit.world())), "montage : la boîte d'arrivée est au-dessus de la dalle");
		assertNull(HullPath.exit(storage, ShipTransform.IDENTITY, player, reach, HullPath.world(world, null), motion), "sortie à travers la dalle");
	}

	// --- Rejeu --------------------------------------------------------------------------------------

	@Test
	void samplesFollowTheGap() {
		assertArrayEquals(new double[] {101.0}, HullPath.samples(100.0, 101.0));
		assertArrayEquals(new double[] {100.6}, HullPath.samples(101.6, 100.6));
		assertArrayEquals(new double[] {101.1}, HullPath.samples(100.0, 101.1));
		// Huitième passage : au-delà de 1,1 tick, chaque tick entier (1,5 avant).
		assertArrayEquals(new double[] {101.0, 101.2}, HullPath.samples(100.0, 101.2));
		assertArrayEquals(new double[] {101.0, 100.4}, HullPath.samples(101.6, 100.4));
		assertArrayEquals(new double[] {101.0, 102.0, 103.0, 103.2}, HullPath.samples(100.0, 103.2));
		assertArrayEquals(new double[] {101.0, 102.0, 103.0}, HullPath.samples(100.0, 103.0));
		assertArrayEquals(new double[] {100.0, 99.0, 98.0}, HullPath.samples(100.3, 98.0));
		assertArrayEquals(new double[] {99.0, 98.0, 97.0}, HullPath.samples(100.0, 97.0));
		assertEquals(HullPath.MAX_SAMPLES, HullPath.samples(0.0, 1.0e9).length);
		assertArrayEquals(new double[] {5.0}, HullPath.samples(Double.NaN, 5.0));
	}

	/** Paroi qui avance vers −x à 0,25 bloc par tick : rejouée tick par tick, le joueur reste à sa face, jamais derrière. */
	@Test
	void approachingWallIsReplayedTickByTick() {
		ShipBlockStorage storage = wall();
		DoubleFunction<ShipTransform> poses = tick -> at(3.0 - 0.25 * tick, 0.0, 0.0);
		Vec3 feet = new Vec3(2.0, 0.0, 0.5);
		HullPath.Replay replay = HullPath.replay(storage, poses, 0.0, 10.0, feet, WIDTH, HEIGHT, HullPath.NO_WORLD);
		double face = 3.0 - 2.5;
		assertTrue(replay.pushes() >= 6, "poussées : " + replay.pushes());
		assertEquals(face - 0.3, replay.feet().x, 1.0e-4, "pas à la face de la paroi : " + replay.feet());
		assertFalse(HullPath.overlaps(storage, poses.apply(10.0), box(replay.feet()), SLACK));
		// Un seul échantillon à l'arrivée : la paroi est déjà passée par-dessus le joueur.
		HullPath.Replay once = HullPath.replay(storage, poses, 9.0, 10.0, feet, WIDTH, HEIGHT, HullPath.NO_WORLD);
		assertEquals(0, once.pushes(), "la paroi a sauté le joueur");
		assertTrue(once.feet().x > face + 1.0, "derrière la paroi : " + once.feet());
	}

	/**
	 * Saut de pose de 16 ticks (vue de t − 16 à t) devant la proue d'une cabine à 5 m/s : la proue passerait par-dessus le joueur
	 * (4 blocs) et le laisserait dans la cabine ; rejouée, elle le pousse devant elle.
	 */
	@Test
	void poseJumpBeyondTheWallIsCaughtByTheReplay() {
		ShipBlockStorage storage = cabin();
		// Cabine qui avance vers +x ; sa paroi de proue (x local 5 à 6) part 0,1 bloc derrière le joueur.
		DoubleFunction<ShipTransform> poses = tick -> at(0.25 * tick, 0.0, 0.0);
		Vec3 feet = new Vec3(6.4, 0.0, 0.5);
		HullPath.Replay replay = HullPath.replay(storage, poses, 0.0, 16.0, feet, WIDTH, HEIGHT, HullPath.NO_WORLD);
		double prow = 6.0 + 4.0;
		assertEquals(prow + 0.3, replay.feet().x, 1.0e-4, "devant la proue : " + replay.feet());
		HullPath.Replay once = HullPath.replay(storage, poses, 15.0, 16.0, feet, WIDTH, HEIGHT, HullPath.NO_WORLD);
		Vec3 local = poses.apply(16.0).toLocal(once.feet());
		assertTrue(local.x > 1.0 && local.x < 5.0, "sans rejeu de l'écart, dans la cabine : x local " + local.x);
	}

	/**
	 * Poursuite d'un arrière qui s'éloigne à 12 m/s (0,6 bloc par tick), recul de vue de 3 ticks : l'arrière revient de 1,8 bloc,
	 * plus que la paroi (1 bloc) et le joueur (0,6) ; rejoué tick par tick, le joueur recule devant lui, jamais dans la cabine.
	 */
	@Test
	void rewindIsReplayed() {
		ShipBlockStorage storage = cabin();
		DoubleFunction<ShipTransform> poses = tick -> at(0.6 * tick, 0.0, 0.0);
		// Au tick 10, l'arrière (x local 0) est en x = 6 ; le joueur le touche par derrière.
		Vec3 feet = new Vec3(6.0 - 0.3, 0.0, 0.5);
		HullPath.Replay replay = HullPath.replay(storage, poses, 10.0, 7.0, feet, WIDTH, HEIGHT, HullPath.NO_WORLD);
		assertEquals(3, replay.pushes());
		assertEquals(4.2 - 0.3, replay.feet().x, 1.0e-4, "derrière l'arrière au tick 7 : " + replay.feet());
		Vec3 local = poses.apply(7.0).toLocal(HullPath.replay(storage, poses, 8.0, 7.0, feet, WIDTH, HEIGHT, HullPath.NO_WORLD).feet());
		assertTrue(local.x > 1.0 && local.x < 5.0, "recul non rejoué : dans la cabine, x local " + local.x);
	}

	// --- Pas -----------------------------------------------------------------------------------------

	/** Barreaux de 0,125 bloc d'épaisseur : un pas de 0,8 bloc qui les franchit fait un nouveau contact ; un pas qui s'arrête avant, non. */
	@Test
	void straightMoveThroughBarsIsBlocked() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState bars = Blocks.IRON_BARS.defaultBlockState().setValue(IronBarsBlock.EAST, true).setValue(IronBarsBlock.WEST, true);
		fill(storage, -1, 0, 0, 1, 1, 0, bars);
		AABB start = box(new Vec3(0.5, 0.0, 0.4375 - 0.3));
		assertFalse(HullPath.reachable(storage, ShipTransform.IDENTITY, start, new Vec3(0.0, 0.0, 0.8), SLACK));
		assertFalse(HullPath.reachable(storage, yaw(90.0), yaw(90.0).toWorldAabb(start), yaw(90.0).toWorldDir(new Vec3(0.0, 0.0, 0.8)), SLACK));
		assertTrue(HullPath.reachable(storage, ShipTransform.IDENTITY, start, new Vec3(0.0, 0.0, -0.8), SLACK));
	}

	/** Glissade le long d'une face (boîte au contact) : aucun nouveau contact. */
	@Test
	void slidingAlongAFaceIsClear() {
		ShipBlockStorage storage = wall();
		AABB start = box(new Vec3(1.3, 0.0, 0.5));
		assertTrue(HullPath.reachable(storage, ShipTransform.IDENTITY, start, new Vec3(0.0, 0.1, 0.9), SLACK));
		assertFalse(HullPath.reachable(storage, ShipTransform.IDENTITY, start, new Vec3(-0.05, 0.0, 0.9), SLACK), "pas vers la paroi");
	}

	/**
	 * Coin contourné (vanilla résout Y, puis Z, puis X quand |z| > |x|) : la ligne droite coupe le coin du bloc, les jambes Y, Z, X
	 * passent ; Y, X, Z seules ne passeraient pas.
	 */
	@Test
	void cornerCutIsClearInTheAxisOrder() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(1, 0, 1, STONE);
		storage.setBlockState(1, 1, 1, STONE);
		AABB start = box(new Vec3(0.6, 0.0, 1.5));
		Vec3 delta = new Vec3(0.8, 0.0, 1.0);
		assertTrue(HullPath.reachable(storage, ShipTransform.IDENTITY, start, delta, SLACK));
		assertFalse(HullPath.reachable(storage, ShipTransform.IDENTITY, start, new Vec3(0.8, 0.0, 0.4), SLACK), "dans le bloc");
		// Plus long que les jambes permises : la ligne droite seule.
		assertFalse(HullPath.reachable(storage, ShipTransform.IDENTITY, start, delta.scale(4.0), SLACK));
	}

	/** Marche montée du monde sur un pont d'une demi-dalle : monte, puis avance ; la ligne droite couperait l'arête. */
	@Test
	void stepUpOntoAFlatDeckIsClear() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, 0, 2, 0, 2, Blocks.STONE_SLAB.defaultBlockState());
		AABB start = box(new Vec3(1.5, 0.0, -0.3));
		assertTrue(HullPath.reachable(storage, ShipTransform.IDENTITY, start, new Vec3(0.0, 0.5, 0.4), SLACK));
		assertFalse(HullPath.reachable(storage, ShipTransform.IDENTITY, start, new Vec3(0.0, 0.4, 0.4), SLACK), "dans la dalle");
	}

	/**
	 * Vaisseau tourné de 30° : près du coin d'un bloc, la boîte locale englobante le recoupe au départ (la règle « déjà recoupé » le
	 * laisserait traverser), pas la vraie boîte : un pas qui y entre est un nouveau contact.
	 */
	@Test
	void rotatedCornerUsesTheRealBox() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(1, 0, 1, STONE);
		storage.setBlockState(1, 1, 1, STONE);
		ShipTransform pose = yaw(30.0);
		Vec3 center = pose.toWorld(new Vec3(0.65, 0.9, 0.65));
		AABB start = new AABB(center, center).inflate(WIDTH / 2.0, HEIGHT / 2.0, WIDTH / 2.0);
		AABB enclosing = pose.toLocalAabb(start);
		assertFalse(ShipLocalCollider.isFree(storage, enclosing), "la boîte englobante recoupe le bloc");
		assertFalse(HullPath.overlaps(storage, pose, start, 0.0), "la vraie boîte ne le recoupe pas");
		Vec3 inward = new Vec3(0.6, 0.0, 0.6);
		assertTrue(ShipLocalCollider.clearPath(storage, enclosing, inward), "règle englobante : bloc ignoré");
		assertFalse(HullPath.reachable(storage, pose, start, pose.toWorldDir(inward), SLACK), "vraie boîte : nouveau contact");
		assertTrue(HullPath.reachable(storage, pose, start, pose.toWorldDir(inward.scale(-1.0)), SLACK));
	}

	/**
	 * Départ englouti ou écrasé (huitième passage) : la boîte ne va pas plus avant dans une forme qu'elle recoupe, ni au travers d'une
	 * forme qu'elle chevauche ; elle s'éloigne de celles qui ne couvrent que sa face arrière (vers le bas dans un trou creusé).
	 */
	@Test
	void pinnedBoxGoesNoDeeper() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, 0, 6, 6, 6, STONE);
		AABB start = box(new Vec3(3.5, 3.1, 3.5));
		assertNull(HullPath.exit(storage, ShipTransform.IDENTITY, start, ShipPusher.MAX_PUSH, HullPath.NO_WORLD));
		assertFalse(HullPath.reachable(storage, ShipTransform.IDENTITY, start, new Vec3(0.1, 0.0, 0.0), SLACK), "plus avant dans la masse");
		assertFalse(HullPath.reachable(storage, ShipTransform.IDENTITY, start, new Vec3(0.5, 0.0, 0.0), SLACK));
		// Plancher (y de 0 à 1) sur la tête : la boîte de −0,9 à 0,9 descend, ni ne monte ni ne glisse.
		ShipBlockStorage floor = new ShipBlockStorage();
		fill(floor, -2, 0, -2, 2, 0, 2, STONE);
		AABB under = box(new Vec3(0.5, -0.9, 0.5));
		assertTrue(HullPath.reachable(floor, ShipTransform.IDENTITY, under, new Vec3(0.0, -1.0, 0.0), SLACK), "descend dans son trou");
		assertFalse(HullPath.reachable(floor, ShipTransform.IDENTITY, under, new Vec3(0.0, 0.5, 0.0), SLACK), "monte dans le plancher");
		assertFalse(HullPath.reachable(floor, ShipTransform.IDENTITY, under, new Vec3(0.2, 0.0, 0.0), SLACK), "glisse sous le plancher");
		// Plancher à cheval (tête au-dessus, dans la cabine) : ni vers le haut, ni vers le bas.
		AABB straddling = box(new Vec3(0.5, -0.4, 0.5));
		assertFalse(HullPath.reachable(floor, ShipTransform.IDENTITY, straddling, new Vec3(0.0, 0.5, 0.0), SLACK), "monte dans la cabine");
		assertFalse(HullPath.reachable(floor, ShipTransform.IDENTITY, straddling, new Vec3(0.0, -0.5, 0.0), SLACK));
		// Arrivée de biais (règle statique) : ni vers le haut, ni vers le bas ; arrivée par le haut (neuvième passage) : le bas suit.
		HullPath.Crush sideways = HullPath.Crush.arrived(new Vec3(1.0, 0.0, 0.0));
		assertTrue(HullPath.crossesHull(floor, straddling, new Vec3(0.0, 1.4, 0.0), Vec3.ZERO, sideways), "sortie vers la cabine");
		assertTrue(HullPath.crossesHull(floor, straddling, new Vec3(0.0, -1.4, 0.0), Vec3.ZERO, sideways), "sortie au travers du plancher");
		HullPath.Crush fromAbove = HullPath.Crush.arrived(new Vec3(0.0, -1.0, 0.0));
		assertTrue(HullPath.crossesHull(floor, straddling, new Vec3(0.0, 1.4, 0.0), Vec3.ZERO, fromAbove), "arrivé par le haut : vers la cabine");
		assertFalse(HullPath.crossesHull(floor, straddling, new Vec3(0.0, -1.4, 0.0), Vec3.ZERO, fromAbove), "arrivé par le haut : le bas");
		// Demi-dalle au ras des pieds (y de 0 à 0,5) : il en sort par le haut, il peut monter.
		ShipBlockStorage slab = new ShipBlockStorage();
		fill(slab, -2, 0, -2, 2, 0, 2, Blocks.STONE_SLAB.defaultBlockState());
		AABB standing = box(new Vec3(0.5, 0.0, 0.5));
		// Dalle posée sous lui (preuve : formes changées) : le haut ; sans preuve ni mémoire, coincé (dixième passage).
		assertFalse(HullPath.crossesHull(slab, standing, new Vec3(0.0, 0.5, 0.0), Vec3.ZERO, changed(slab, ShipTransform.IDENTITY, standing)),
			"sur la dalle");
		assertTrue(HullPath.crossesHull(slab, standing, new Vec3(0.0, 0.5, 0.0), Vec3.ZERO), "sur la dalle, arrivée inconnue");
		assertTrue(HullPath.reachable(slab, ShipTransform.IDENTITY, standing, new Vec3(0.0, 0.6, 0.0), SLACK));
	}

	/**
	 * Onzième passage, B-10.1 : preuve fabriquée. Une trappe décorative pend sous un plancher (moitié haute, à fleur du dessous) et
	 * vient de se fermer (sa forme a grandi). Le plancher descend sur la boîte : la trappe la recoupe seule d'abord (case levée,
	 * formes changées, provisoire), puis le plancher : arrivée observée par le haut, qui l'emporte (la trappe reste levée). Sans
	 * mouvement (reconnexion, aucune mémoire), la même preuve laisse le plancher d'arrivée inconnue : coincé. Jamais monté au travers.
	 */
	@Test
	void proofLiftsOnlyTheChangedCells() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, 0, 2, 0, 2, STONE);
		BlockPos cell = new BlockPos(1, -1, 1);
		BlockState trapdoor = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.HALF, Half.TOP);
		storage.setBlockState(cell.getX(), cell.getY(), cell.getZ(), trapdoor.setValue(TrapDoorBlock.OPEN, true));
		BlockState previous = storage.setBlockState(cell.getX(), cell.getY(), cell.getZ(), trapdoor);
		ShapeChanges changes = new ShapeChanges();
		changes.onChanged(cell, previous, trapdoor, 995L);
		Vec3 down = new Vec3(0.0, -0.2, 0.0);
		// Trappe seule (de −0,1875 à 0) sur la tête (boîte de −1,85 à −0,05).
		HullPath.Crush memory = new HullPath.Crush();
		memory.proof(changes, 990L, 1000L);
		HullPath.classify(storage, box(new Vec3(1.5, -1.85, 1.5)), down, memory);
		assertEquals(HullPath.Crush.CHANGED, memory.kind());
		assertEquals(1, memory.liftedCount());
		// Le plancher arrive (boîte de −1,65 à 0,15) : arrivée par le haut.
		AABB crushed = box(new Vec3(1.5, -1.65, 1.5));
		HullPath.classify(storage, crushed, down, memory);
		assertEquals(HullPath.Crush.ARRIVED, memory.kind(), "l'arrivée observée l'emporte sur la preuve");
		assertEquals(-1.0, memory.arrival().y, 1.0e-9);
		assertEquals(1, memory.liftedCount());
		Vec3 up = new Vec3(0.0, 1.25, 0.0);
		assertFalse(HullPath.reachable(storage, ShipTransform.IDENTITY, crushed, up, SLACK, memory), "monté au travers du plancher");
		// Sans mouvement ni mémoire : la trappe levée, le plancher coincé.
		HullPath.Crush lost = new HullPath.Crush();
		lost.proof(changes, 990L, 1000L);
		HullPath.classify(storage, crushed, Vec3.ZERO, lost);
		assertEquals(HullPath.Crush.UNKNOWN, lost.kind());
		assertEquals(1, lost.liftedCount());
		assertFalse(HullPath.reachable(storage, ShipTransform.IDENTITY, crushed, up, SLACK, lost), "monté au travers du plancher sans mémoire");
		// Preuve passée : rien n'est levé.
		HullPath.Crush stale = new HullPath.Crush();
		stale.proof(changes, 996L, 1006L);
		HullPath.classify(storage, crushed, Vec3.ZERO, stale);
		assertEquals(HullPath.Crush.UNKNOWN, stale.kind());
		assertEquals(0, stale.liftedCount());
	}

	/**
	 * Douzième passage, I-11.1 : trappe double (deux trappes basses en (0, 0, 0) et (1, 0, 0)) refermée en deux clics sur un joueur à
	 * cheval sur les deux (x = 1). Le premier battant, refermé au tick 995 : formes changées. Le second, refermé au tick 999, après
	 * ce classement : levé à son tour, formes changées, ni haut ni bas retenus (comme si les deux étaient refermés avant le premier
	 * classement). Une case changée avant le dernier classement n'est pas levée : coincé ; et une forme jamais changée reste
	 * classée sur elle seule.
	 */
	@Test
	void secondLeafClosedLaterIsLiftedToo() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, -2, -1, -2, 3, -1, 2, STONE);
		storage.setBlockState(0, -1, 0, Blocks.AIR.defaultBlockState());
		storage.setBlockState(1, -1, 0, Blocks.AIR.defaultBlockState());
		BlockState open = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.HALF, Half.BOTTOM)
			.setValue(TrapDoorBlock.FACING, Direction.NORTH).setValue(TrapDoorBlock.OPEN, true);
		BlockState closed = open.setValue(TrapDoorBlock.OPEN, false);
		storage.setBlockState(0, 0, 0, open);
		storage.setBlockState(1, 0, 0, open);
		AABB local = box(new Vec3(1.0, 0.1, 0.5));
		Vec3 up = new Vec3(0.0, 0.3, 0.0);
		Vec3 down = new Vec3(0.0, -0.6, 0.0);
		ShapeChanges changes = new ShapeChanges();
		changes.onChanged(new BlockPos(0, 0, 0), storage.setBlockState(0, 0, 0, closed), closed, 995L);
		HullPath.Crush memory = new HullPath.Crush();
		memory.proof(changes, 996L - AttachSettings.hullChangeTicks, 996L);
		HullPath.classify(storage, local, (AABB) null, memory);
		assertEquals(HullPath.Crush.CHANGED, memory.kind(), "premier battant");
		assertEquals(1, memory.liftedCount());
		changes.onChanged(new BlockPos(1, 0, 0), storage.setBlockState(1, 0, 0, closed), closed, 999L);
		memory.proof(changes, 1000L - AttachSettings.hullChangeTicks, 1000L);
		HullPath.classify(storage, local, local, memory);
		assertEquals(HullPath.Crush.CHANGED, memory.kind(), "second battant, refermé après le classement : coincé");
		assertEquals(2, memory.liftedCount());
		assertTrue(HullPath.reachable(storage, ShipTransform.IDENTITY, local, up, SLACK, memory), "haut retenu");
		assertTrue(HullPath.reachable(storage, ShipTransform.IDENTITY, local, down, SLACK, memory), "bas retenu");
		// Les deux refermés avant le premier classement : le même résultat.
		HullPath.Crush both = new HullPath.Crush();
		both.proof(changes, 1000L - AttachSettings.hullChangeTicks, 1000L);
		HullPath.classify(storage, local, (AABB) null, both);
		assertEquals(HullPath.Crush.CHANGED, both.kind());
		assertEquals(2, both.liftedCount());
		// Une case changée avant le dernier classement (au tick 996, classée au 997 sans la recouper), recoupée ensuite : la boîte y
		// serait entrée d'elle-même ; jamais levée, classée sur elle (sans mouvement : coincé).
		HullPath.Crush pinned = new HullPath.Crush();
		ShapeChanges older = new ShapeChanges();
		older.record(0, 0, 0, 995L);
		older.record(1, 0, 0, 996L);
		pinned.proof(older, 997L - AttachSettings.hullChangeTicks, 997L);
		HullPath.classify(storage, box(new Vec3(0.5, 0.1, 0.5)), (AABB) null, pinned);
		assertEquals(HullPath.Crush.CHANGED, pinned.kind());
		assertEquals(1, pinned.liftedCount(), "montage : la boîte ne recoupe que le premier battant");
		pinned.proof(older, 1000L - AttachSettings.hullChangeTicks, 1000L);
		HullPath.classify(storage, local, (AABB) null, pinned);
		assertEquals(HullPath.Crush.UNKNOWN, pinned.kind(), "case changée avant le dernier classement : levée");
		assertEquals(1, pinned.liftedCount());
		assertFalse(HullPath.reachable(storage, ShipTransform.IDENTITY, local, up, SLACK, pinned), "coincé : haut");
		// Une forme jamais changée (le plancher de pierre) reste classée sur elle seule.
		HullPath.Crush floor = new HullPath.Crush();
		floor.set(memory);
		floor.proof(changes, 1001L - AttachSettings.hullChangeTicks, 1001L);
		HullPath.classify(storage, box(new Vec3(2.5, -0.1, 0.5)), Vec3.ZERO, floor);
		assertEquals(HullPath.Crush.UNKNOWN, floor.kind(), "pierre recoupée sans changement");
	}

	/** Onzième passage : une boîte à fleur d'un plancher (recouvrement sous EPSILON) n'a aucune mémoire ; recouvert, coincé. */
	@Test
	void flushContactLeavesNoMemory() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, 0, 2, 0, 2, STONE);
		HullPath.Crush memory = new HullPath.Crush();
		HullPath.classify(storage, box(new Vec3(1.5, 1.0 - 1.0e-9, 1.5)), Vec3.ZERO, memory);
		assertEquals(HullPath.Crush.NONE, memory.kind());
		HullPath.classify(storage, box(new Vec3(1.5, 0.9, 1.5)), Vec3.ZERO, memory);
		assertEquals(HullPath.Crush.UNKNOWN, memory.kind());
	}

	/**
	 * Formes changées (règle vanilla) sur toutes les cases que la boîte monde {@code world} recoupe à la pose {@code pose} (onzième
	 * passage, B-10.1 : la preuve ne lève que les formes des cases changées).
	 */
	private static HullPath.Crush changed(ShipBlockStorage storage, ShipTransform pose, AABB world) {
		HullPath.Crush crush = HullPath.Crush.of(HullPath.Crush.CHANGED);
		ShipLocalCollider.forEachShape(storage, pose.toLocalAabb(world), (pos, state, shape) -> {
			crush.lift(pos.immutable());
			return true;
		});
		return crush;
	}

	/** Sol plat (y < 0) et plancher d'un bloc large de cinq, posé à la hauteur {@code y} sur un joueur debout en (0,5 ; 0 ; 0,5). */
	private static World flatGround() {
		World ground = new World();
		for (int x = -4; x <= 4; x++) {
			for (int z = -4; z <= 4; z++) {
				ground.set(x, -1, z, STONE);
			}
		}
		return ground;
	}

	/**
	 * BL-A (neuvième passage) : un plancher d'un bloc posé sur un joueur au sol plat, enfoncé de {@code ContactSolver.SLOP} (0,01) ou à
	 * fleur, ne le met pas dans la cabine : arrivé par le haut, le haut traverserait le plancher, le bas entre dans le sol, les côtés
	 * dépassent la poussée. Coincé : aucune sortie, aucun pas vers le haut. Le rejeu de la descente le coince de même, et la mémoire
	 * rendue le tient à l'arrêt.
	 */
	@Test
	void landedFloorKeepsThePlayerOutside() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, -2, 0, -2, 2, 0, 2, STONE);
		HullPath.WorldProbe ground = HullPath.world(flatGround(), null);
		Vec3 feet = new Vec3(0.5, 0.0, 0.5);
		AABB player = box(feet);
		HullPath.Crush fromAbove = HullPath.Crush.arrived(new Vec3(0.0, -1.0, 0.0));
		for (double y : new double[] {-0.01, 0.0}) {
			ShipTransform pose = at(0.0, y, 0.0);
			assertNotNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, ground, Vec3.ZERO, changed(storage, pose, player)),
				"montage : la sortie vers le haut existe");
			assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, ground, Vec3.ZERO, fromAbove), "plancher à " + y + " : sorti");
			assertFalse(HullPath.reachable(storage, pose, player, new Vec3(0.0, 1.0, 0.0), SLACK, fromAbove), "plancher à " + y + " : monte");
			assertFalse(HullPath.reachable(storage, pose, player, new Vec3(0.3, 0.0, 0.0), SLACK, fromAbove), "plancher à " + y + " : glisse");
		}
		// Descente de 0,25 bloc par tick, de y = 2 à −0,01 : coincé, jamais poussé ; la mémoire rendue tient à l'arrêt.
		DoubleFunction<ShipTransform> poses = tick -> at(0.0, Math.max(-0.01, 2.0 - 0.25 * tick), 0.0);
		HullPath.Crush memory = new HullPath.Crush();
		ShipTransform[] path = new ShipTransform[12];
		for (int i = 0; i < path.length; i++) {
			path[i] = poses.apply(i);
		}
		HullPath.Replay replay = HullPath.replay(storage, path, path.length, feet, WIDTH, HEIGHT, ShipPusher.MAX_PUSH, ground, memory);
		assertTrue(replay.engulfed(), "descente : coincé");
		assertVec(feet, replay.feet());
		assertEquals(HullPath.Crush.ARRIVED, memory.kind(), "descente : arrivée gardée");
		assertTrue(memory.arrival().y < -0.99, "arrivée par le haut : " + memory.arrival());
		HullPath.Replay stopped = HullPath.replay(storage, new ShipTransform[] {path[11], path[11]}, 2, feet, WIDTH, HEIGHT, ShipPusher.MAX_PUSH, ground,
			memory);
		assertTrue(stopped.engulfed(), "arrêté : coincé");
		assertVec(feet, stopped.feet());
	}

	/**
	 * BL-A : porte (3/16 de bloc) qui plaque le joueur contre un mur du monde, arrêtée en le recouvrant de 0,1775 bloc ; une vitre de
	 * même. Arrivée vers le mur : la sortie à rebours traverserait l'élément, celle vers le mur y entre : coincé. Une porte qui se ferme
	 * sur un joueur debout dans l'embrasure (formes changées sans mouvement) le laisse sortir, comme vanilla.
	 */
	@Test
	void thinElementAgainstAWallKeepsThePlayerOutside() {
		ShipBlockStorage door = new ShipBlockStorage();
		door.setBlockState(0, 0, 0, Blocks.OAK_DOOR.defaultBlockState());
		door.setBlockState(0, 1, 0, Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
		ShipBlockStorage pane = new ShipBlockStorage();
		BlockState glass = Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.EAST, true).setValue(IronBarsBlock.WEST, true);
		pane.setBlockState(0, 0, 0, glass);
		pane.setBlockState(0, 1, 0, glass);
		World world = flatGround();
		for (int x = -1; x <= 1; x++) {
			world.set(x, 0, 2, STONE).set(x, 1, 2, STONE);
		}
		HullPath.WorldProbe probe = HullPath.world(world, null);
		// Boîte de z 1,4 à 2,0 contre le mur (z ≥ 2) ; porte (z local 13/16 à 1) ou vitre (7/16 à 9/16) recouvrant 0,1775 de sa face arrière.
		AABB player = box(new Vec3(0.5, 0.0, 1.7));
		HullPath.Crush toWall = HullPath.Crush.arrived(new Vec3(0.0, 0.0, 1.0));
		ShipTransform doorPose = at(0.0, 0.0, 1.5775 - 1.0);
		ShipTransform panePose = at(0.0, 0.0, 1.5775 - 9.0 / 16.0);
		assertTrue(HullPath.overlaps(door, doorPose, player, 0.0) && HullPath.overlaps(pane, panePose, player, 0.0), "montage : rien de recouvert");
		assertNull(HullPath.exit(door, doorPose, player, ShipPusher.MAX_PUSH, probe, Vec3.ZERO, toWall), "porte : sorti derrière elle");
		assertNull(HullPath.exit(pane, panePose, player, ShipPusher.MAX_PUSH, probe, Vec3.ZERO, toWall), "vitre : sorti derrière elle");
		assertFalse(HullPath.reachable(door, doorPose, player, new Vec3(0.0, 0.0, -0.7), SLACK, toWall), "porte : pas au travers");
		HullPath.Exit closing = HullPath.exit(door, doorPose, player, ShipPusher.MAX_PUSH, probe, Vec3.ZERO, changed(door, doorPose, player));
		assertNotNull(closing, "porte qui se ferme : aucune sortie");
		assertTrue(closing.world().z < 0.0, "porte qui se ferme : sortie " + closing.world());
		assertTrue(HullPath.reachable(door, doorPose, player, new Vec3(0.0, 0.0, -0.7), SLACK, changed(door, doorPose, player)),
			"porte qui se ferme : pas refusé");
	}

	/** BL-A : vaisseau apparu sur le joueur (imprimé, restauré) : ni sortie ni pas au travers de ses formes, quel que soit le sens. */
	@Test
	void appearedHullPinsThePlayer() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, -2, 0, -2, 2, 0, 2, STONE);
		ShipTransform pose = at(0.0, -0.01, 0.0);
		AABB player = box(new Vec3(0.5, 0.0, 0.5));
		HullPath.Crush appeared = HullPath.Crush.of(HullPath.Crush.APPEARED);
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, Vec3.ZERO, appeared));
		for (Vec3 step : new Vec3[] {new Vec3(0.0, 1.0, 0.0), new Vec3(0.0, -1.0, 0.0), new Vec3(0.3, 0.0, 0.0)}) {
			assertFalse(HullPath.reachable(storage, pose, player, step, SLACK, appeared), "pas " + step);
		}
		// Sans mémoire, un recouvrement sans mouvement d'un vaisseau tout juste apparu est classé apparu.
		HullPath.Crush fresh = new HullPath.Crush();
		fresh.appeared = true;
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, Vec3.ZERO, fresh));
		assertEquals(HullPath.Crush.APPEARED, fresh.kind());
	}

	/**
	 * I-B (neuvième passage) : demi-dalle arrêtée entre les pieds et la tête (y de 0,9 à 1,4), arrivée par le haut : le pas vers le bas
	 * (dans un trou creusé) est permis et le libère, monter est refusé ; la sortie vers le bas vaut quand le monde est libre, le sol la
	 * retient sinon.
	 */
	@Test
	void floorStoppedBetweenFeetAndHeadLetsThePlayerDown() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, -2, 0, -2, 2, 0, 2, Blocks.STONE_SLAB.defaultBlockState());
		ShipTransform pose = at(0.0, 0.9, 0.0);
		AABB player = box(new Vec3(0.5, 0.0, 0.5));
		HullPath.Crush fromAbove = HullPath.Crush.arrived(new Vec3(0.0, -1.0, 0.0));
		assertTrue(HullPath.reachable(storage, pose, player, new Vec3(0.0, -1.0, 0.0), SLACK, fromAbove), "descend dans le trou");
		assertFalse(HullPath.reachable(storage, pose, player, new Vec3(0.0, 0.5, 0.0), SLACK, fromAbove), "monte dans la dalle");
		assertFalse(HullPath.reachable(storage, pose, player, new Vec3(0.0, -1.0, 0.0), SLACK), "règle statique : dalle à cheval");
		World ground = flatGround();
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.world(ground, null), Vec3.ZERO, fromAbove), "sol : coincé");
		ground.set(0, -1, 0, Blocks.AIR.defaultBlockState());
		HullPath.Exit down = HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, HullPath.world(ground, null), Vec3.ZERO, fromAbove);
		assertNotNull(down, "trou creusé : aucune sortie");
		assertNear(new Vec3(0.0, -0.9, 0.0), down.world());
	}

	/**
	 * I-C (neuvième passage) : un autre vaisseau, obstacle d'une sortie, n'est jamais traversé par une boîte qui le frôle (posée contre
	 * lui à un millionième près : la règle vanilla l'ignorerait comme « déjà recoupé ») ni enfoncée dans un bloc qu'elle recoupe déjà
	 * (coincée entre deux coques qui avancent ensemble) ; elle s'en éloigne, et en sort.
	 */
	@Test
	void anotherHullIsNeverEnteredDeeper() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, STONE);
		ShipTransform pose = at(0.0, 0.0, 0.0);
		AABB grazing = new AABB(-0.6 + 1.0E-6, 0.0, 0.2, 1.0E-6, 1.8, 0.8);
		assertTrue(HullPath.entersShip(storage, pose, grazing, new Vec3(0.2, 0.0, 0.0)), "frôlé, traversé");
		assertFalse(HullPath.entersShip(storage, pose, grazing, new Vec3(-0.2, 0.0, 0.0)), "frôlé, quitté");
		AABB inside = grazing.move(0.1, 0.0, 0.0);
		assertTrue(HullPath.entersShip(storage, pose, inside, new Vec3(0.1, 0.0, 0.0)), "recoupé, enfoncé");
		assertTrue(HullPath.entersShip(storage, pose, inside, new Vec3(-0.05, 0.0, 0.0)), "recoupé, encore dedans");
		assertFalse(HullPath.entersShip(storage, pose, inside, new Vec3(-0.2, 0.0, 0.0)), "recoupé, sorti");
	}

	/**
	 * I-C (neuvième passage) : boîte poussée contre une paroi qui s'éloigne (par une autre coque ; le monde ne laisse ici que la
	 * sortie en +x), à un millionième près : le recouvrement ne vient pas du mouvement de la paroi, il n'est pas classé « arrivé »,
	 * et la boîte n'est pas sortie de l'autre côté en suivant la paroi (1,6 bloc au travers) : coincée. La même paroi qui avance
	 * vers elle est, elle, arrivée.
	 */
	@Test
	void recedingHullIsNeverFollowedThrough() {
		ShipBlockStorage storage = wall();
		ShipTransform pose = at(0.0, 0.0, 0.0);
		AABB pushed = box(new Vec3(-WIDTH / 2.0 + 1.0E-6, 0.0, 0.5));
		Vec3 receding = new Vec3(0.05, 0.0, 0.0);
		assertFalse(HullPath.arrivedBy(storage, pushed, receding), "paroi qui s'éloigne : pas arrivée");
		assertTrue(HullPath.arrivedBy(storage, pushed, receding.reverse()), "paroi qui avance : arrivée");
		HullPath.WorldProbe behind = (start, delta) -> delta.x <= 0.0;
		HullPath.Crush memory = new HullPath.Crush();
		assertNull(HullPath.exit(storage, pose, pushed, ShipPusher.MAX_PUSH, behind, receding, memory), "suivie au travers");
		assertEquals(HullPath.Crush.UNKNOWN, memory.kind());
	}

	// --- Dixième passage ------------------------------------------------------------------------------

	/**
	 * B-1 : sans mémoire ni preuve, un recouvrement est d'arrivée inconnue, coincé. Un plancher posé (−SLOP) sur un joueur au sol plat
	 * ne le laisse ni sortir (vers le haut, dans la cabine) ni monter, à un contrôle comme au départ d'un rejeu. Une case recoupée qui
	 * a grandi dans la fenêtre de la preuve en fait des formes changées (sortie vanilla) ; une preuve passée, ou une case grandie
	 * ailleurs, non.
	 */
	@Test
	void unknownOverlapIsPinnedUnlessShapesChanged() {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, -2, 0, -2, 2, 0, 2, STONE);
		HullPath.WorldProbe ground = HullPath.world(flatGround(), null);
		Vec3 feet = new Vec3(0.5, 0.0, 0.5);
		AABB player = box(feet);
		ShipTransform pose = at(0.0, -0.01, 0.0);
		HullPath.Crush memory = new HullPath.Crush();
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, ground, Vec3.ZERO, memory), "sans mémoire : sorti");
		assertEquals(HullPath.Crush.UNKNOWN, memory.kind(), "sans mémoire");
		assertTrue(memory.pinned(), "arrivée inconnue : coincé");
		assertFalse(HullPath.reachable(storage, pose, player, new Vec3(0.0, 1.0, 0.0), SLACK, memory), "arrivée inconnue : monte");
		HullPath.Crush start = new HullPath.Crush();
		HullPath.Replay replay = HullPath.replay(storage, new ShipTransform[] {pose, pose}, 2, feet, WIDTH, HEIGHT, ShipPusher.MAX_PUSH, ground,
			start);
		assertTrue(replay.engulfed(), "rejeu sans mémoire : sorti");
		assertVec(feet, replay.feet());
		assertEquals(HullPath.Crush.UNKNOWN, start.kind(), "rejeu sans mémoire");
		ShapeChanges changes = new ShapeChanges();
		changes.record(0, 0, 0, 100L);
		HullPath.Crush proved = new HullPath.Crush();
		proved.proof(changes, 90L, 101L);
		assertNotNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, ground, Vec3.ZERO, proved), "preuve : aucune sortie");
		assertEquals(HullPath.Crush.CHANGED, proved.kind(), "preuve");
		HullPath.Crush stale = new HullPath.Crush();
		stale.proof(changes, 101L, 111L);
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, ground, Vec3.ZERO, stale), "preuve passée : sorti");
		ShapeChanges elsewhere = new ShapeChanges();
		elsewhere.record(2, 0, 2, 100L);
		HullPath.Crush other = new HullPath.Crush();
		other.proof(elsewhere, 90L, 101L);
		assertNull(HullPath.exit(storage, pose, player, ShipPusher.MAX_PUSH, ground, Vec3.ZERO, other), "case grandie ailleurs : sorti");
	}

	/**
	 * B-1 : arrivée exacte, jugée depuis la boîte du contrôle précédent à la pose d'alors. Une paroi qui avance sur une boîte : arrivée,
	 * selon son mouvement. Une boîte poussée dans une paroi immobile par une autre coque : arrivée aussi (sa boîte d'alors ne la
	 * recoupait pas ; la boîte de maintenant à la pose d'alors, si). Une paroi qui pivote sur une boîte libre l'instant d'avant :
	 * arrivée ; d'un degré, la boîte la recoupant déjà : inconnue. Un pas accepté qui entre dans une paroi au repos : arrivée à
	 * rebours du pas (sortie par où il est entré, jamais au travers).
	 */
	@Test
	void arrivalIsJudgedFromThePreviousBox() {
		ShipBlockStorage storage = wall();
		AABB player = box(new Vec3(1.2, 0.0, 0.5));
		HullPath.Crush advancing = new HullPath.Crush();
		assertNotNull(HullPath.exit(storage, at(0.0, 0.0, 0.0), player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, at(-0.3, 0.0, 0.0), null, advancing),
			"paroi qui avance : aucune sortie");
		assertEquals(HullPath.Crush.ARRIVED, advancing.kind(), "paroi qui avance");
		assertTrue(advancing.arrival().x > 0.99, "arrivée selon la paroi : " + advancing.arrival());
		HullPath.Crush pushed = new HullPath.Crush();
		HullPath.exit(storage, at(0.0, 0.0, 0.0), player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, at(0.0, 0.0, 0.0), player.move(0.2, 0.0, 0.0), pushed);
		assertEquals(HullPath.Crush.ARRIVED, pushed.kind(), "poussée par une autre coque");
		HullPath.Crush still = new HullPath.Crush();
		HullPath.exit(storage, at(0.0, 0.0, 0.0), player, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, at(0.0, 0.0, 0.0), null, still);
		assertEquals(HullPath.Crush.UNKNOWN, still.kind(), "rien n'a bougé");
		AABB end = box(new Vec3(1.2, 0.0, 2.5));
		HullPath.Crush swung = new HullPath.Crush();
		HullPath.exit(storage, yaw(0.0), end, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, yaw(-30.0), null, swung);
		assertEquals(HullPath.Crush.ARRIVED, swung.kind(), "paroi qui pivote");
		HullPath.Crush already = new HullPath.Crush();
		HullPath.exit(storage, yaw(0.0), end, ShipPusher.MAX_PUSH, HullPath.NO_WORLD, yaw(-1.0), null, already);
		assertEquals(HullPath.Crush.UNKNOWN, already.kind(), "déjà recoupée d'un degré");
		Vec3 step = new Vec3(0.3, 0.0, 0.0);
		AABB stepped = box(new Vec3(-0.3, 0.0, 0.5)).move(step);
		HullPath.Crush memory = new HullPath.Crush();
		HullPath.stepped(storage, stepped, step, memory);
		assertEquals(HullPath.Crush.ARRIVED, memory.kind(), "pas accepté");
		assertTrue(memory.arrival().x < -0.99, "à rebours du pas : " + memory.arrival());
		assertTrue(HullPath.reachable(storage, ShipTransform.IDENTITY, stepped, step.reverse(), SLACK, memory), "ressort par où il est entré");
		assertFalse(HullPath.reachable(storage, ShipTransform.IDENTITY, stepped, step, SLACK, memory), "au travers");
		HullPath.Crush free = new HullPath.Crush();
		HullPath.stepped(storage, box(new Vec3(2.0, 0.0, 0.5)), step, free);
		assertEquals(HullPath.Crush.NONE, free.kind(), "boîte libre");
	}
}
