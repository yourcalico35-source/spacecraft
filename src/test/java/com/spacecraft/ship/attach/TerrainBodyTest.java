package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Random;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Corps penché parmi les blocs du monde ({@link TerrainBody}, docs/TRAVERSEE_DESIGN.md) : contact exact sous toute inclinaison, un bloc déjà
 * recoupé ne laisse que sortir, glissade le long d'un mur de biais, bloc amené contre le joueur par le vaisseau, place au détachement, et
 * appartenance au monde ({@link ShipHold}). Les recouvrements sont mesurés par {@link SweptObb.Obb}, un autre calcul.
 */
class TerrainBodyTest {
	static {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static final BlockState STONE = Blocks.STONE.defaultBlockState();
	private static final ShipBlockStorage NO_SHIP = new ShipBlockStorage();

	/** Pleins et découpés : dalles, escaliers, clôtures, murets, vitres, chaudrons, entonnoirs, bougies, lanternes, alambics. */
	private static final BlockState[] DECOR = {STONE, STONE, STONE, Blocks.STONE_SLAB.defaultBlockState(), Blocks.OAK_STAIRS.defaultBlockState(),
		Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.HALF, Half.TOP).setValue(StairBlock.FACING, Direction.EAST),
		Blocks.OAK_FENCE.defaultBlockState(), Blocks.OAK_FENCE.defaultBlockState().setValue(FenceBlock.NORTH, true).setValue(FenceBlock.EAST, true),
		Blocks.COBBLESTONE_WALL.defaultBlockState(), Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.WEST, true),
		Blocks.CAULDRON.defaultBlockState(), Blocks.HOPPER.defaultBlockState(), Blocks.LANTERN.defaultBlockState(),
		Blocks.BREWING_STAND.defaultBlockState(), Blocks.FLOWER_POT.defaultBlockState(), Blocks.ANVIL.defaultBlockState()};

	private static ShipTransform pose(double x, double y, double z, Quaterniond rotation) {
		return new ShipTransform(new Vector3d(x, y, z), rotation, new Vector3d());
	}

	private static ShipTransform tilted(double x, double y, double z, double degrees) {
		return pose(x, y, z, new Quaterniond().rotationZ(Math.toRadians(degrees)));
	}

	private static AABB body(Vec3 feet) {
		return AttachFrames.box(0.6F, 1.8F, feet);
	}

	private static ShipWorldShapesTest.World slab(int x0, int y0, int z0, int x1, int y1, int z1) {
		ShipWorldShapesTest.World world = new ShipWorldShapesTest.World();
		for (int x = x0; x <= x1; x++) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					world.set(x, y, z, STONE);
				}
			}
		}
		return world;
	}

	/** Le corps, réduit de {@code slack}, recoupe-t-il un bloc du monde (calcul de {@link SweptObb}) ? */
	private static boolean inside(ShipWorldShapesTest.World world, ShipTransform pose, AABB box, double slack) {
		SweptObb.Obb obb = SweptObb.Obb.ofLocal(pose, box.deflate(slack), null);
		for (VoxelShape shape : world.getBlockCollisions(null, obb.bounds())) {
			if (obb.overlaps(shape)) {
				return true;
			}
		}
		return false;
	}

	/** Un bloc que la boîte locale englobante recoupait déjà arrête le corps penché à 45°, à son contact exact. */
	@Test
	void aTiltedBodyStopsAtTheRealFaceOfTheWall() {
		ShipWorldShapesTest.World world = slab(3, -5, -3, 5, 5, 3);
		ShipTransform pose = tilted(0.0, 0.0, 0.0, 45.0);
		ShipWorldShapes shapes = new ShipWorldShapes(world, pose);
		// Coin bas droit du corps, son point le plus à l'est : à 0,02 de la face x = 3, à mi-hauteur du bloc y = 0.
		Vec3 corner = pose.toLocal(new Vec3(2.98, 0.5, 0.0));
		AABB box = body(new Vec3(corner.x - 0.3001, corner.y, 0.0));
		assertFalse(inside(world, pose, box, 0.0));
		assertTrue(pose.toLocalAabb(new AABB(3, 0, 0, 4, 1, 1)).intersects(box), "montage : la boîte englobante du bloc recoupe déjà le corps");
		Vec3 into = pose.toLocalDir(new Vec3(1.0, 0.0, 0.0));
		AABB at = box;
		for (int i = 0; i < 20; i++) {
			at = at.move(ShipLocalCollider.collide(NO_SHIP, shapes, at, into, 0.0F, false).movement());
			assertFalse(inside(world, pose, at, 1.0E-6), "corps dans la pierre au pas " + i);
		}
	}

	/** Déjà enfoncé : il peut sortir et longer, pas s'enfoncer ni traverser. */
	@Test
	void anOverlappedBlockOnlyLetsTheBodyOut() {
		ShipWorldShapesTest.World world = slab(3, 0, -3, 3, 3, 3);
		ShipWorldShapes shapes = new ShipWorldShapes(world, tilted(0.0, 0.0, 0.0, 0.0));
		AABB box = body(new Vec3(2.9, 0.5, 0.0));
		assertEquals(0.0, ShipLocalCollider.collide(NO_SHIP, shapes, box, new Vec3(2.0, 0.0, 0.0), 0.0F, false).movement().x, 1.0E-9);
		assertEquals(-1.0, ShipLocalCollider.collide(NO_SHIP, shapes, box, new Vec3(-1.0, 0.0, 0.0), 0.0F, false).movement().x, 1.0E-9);
		assertEquals(0.4, ShipLocalCollider.collide(NO_SHIP, shapes, box, new Vec3(0.0, 0.0, 0.4), 0.0F, false).movement().z, 1.0E-9);
		// À cheval sur la jointure de deux blocs, la plus petite sortie de chacun est vers l'autre : il ne traverse pas pour autant.
		for (double x = 2.75; x < 3.45; x += 0.05) {
			AABB deep = body(new Vec3(x, 0.5, 0.0));
			for (double dx : new double[] {0.1, 0.5, 2.0}) {
				assertEquals(0.0, ShipLocalCollider.collide(NO_SHIP, shapes, deep, new Vec3(dx, 0.0, 0.0), 0.0F, false).movement().x, 1.0E-9, "depuis " + x);
			}
			assertEquals(-1.0, ShipLocalCollider.collide(NO_SHIP, shapes, deep, new Vec3(-1.0, 0.0, 0.0), 0.0F, false).movement().x, 1.0E-9, "depuis " + x);
		}
	}

	/** Contre un mur du monde vu de biais (lacet de 30°), le pas glisse le long du mur et la vitesse parallèle est gardée. */
	@Test
	void aStepSlidesAlongASlantedWall() {
		ShipWorldShapesTest.World world = slab(3, -3, -20, 4, 5, 20);
		ShipTransform pose = pose(0.0, 0.0, 0.0, new Quaterniond().rotationY(Math.toRadians(30.0)));
		ShipWorldShapes shapes = new ShipWorldShapes(world, pose);
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), pose.toLocal(new Vec3(2.0, 0.0, -5.0)), 0.0F, 0.0F);
		ShipLocalMotion.Params drift = new ShipLocalMotion.Params(0.6F, 1.8F, 0.6F, Vec3.ZERO, 0.1F, 0.02F, 0.05F, 0.42F, 0.0F, false, false, false,
			0.0F, -1, false, null, true);
		state.velocity = pose.toLocalDir(new Vec3(0.2, 0.0, 0.2));
		for (int i = 0; i < 40; i++) {
			ShipLocalMotion.step(NO_SHIP, shapes, state, drift, ShipLocalMotion.Input.NONE);
			assertFalse(inside(world, pose, body(state.feet), 1.0E-6));
		}
		Vec3 end = pose.toWorld(state.feet);
		assertTrue(end.z > 2.5, "glissé le long du mur : " + end);
		assertEquals(0.2, pose.toWorldDir(state.velocity).z, 1.0E-3, "vitesse le long du mur");
		assertEquals(0.0, pose.toWorldDir(state.velocity).x, 1.0E-3, "vitesse vers le mur");
	}

	/** Dans le coin d'un mur du monde de biais et d'une cloison du vaisseau, il s'arrête : il ne garde pas une vitesse qu'il n'a plus. */
	@Test
	void aStepStopsInTheCornerOfASlantedWallAndABulkhead() {
		ShipWorldShapesTest.World world = slab(3, -3, -20, 4, 5, 20);
		ShipTransform pose = pose(0.0, 0.0, 0.0, new Quaterniond().rotationY(Math.toRadians(30.0)));
		// Vers le côté où la cloison et le mur se referment.
		Vec3 along = pose.toLocalDir(new Vec3(0.0, 0.0, -1.0));
		Vec3 start = pose.toLocal(new Vec3(2.55, 0.0, 0.0));
		// Cloison du vaisseau en travers, un peu plus loin le long du mur.
		boolean acrossX = Math.abs(along.x) > Math.abs(along.z);
		ShipBlockStorage ship = new ShipBlockStorage();
		int at = (int) Math.floor((acrossX ? start.x : start.z) + 2.0 * Math.signum(acrossX ? along.x : along.z));
		for (int y = -1; y <= 3; y++) {
			for (int i = -8; i <= 8; i++) {
				ship.setBlockState(acrossX ? at : i, y, acrossX ? i : at, STONE);
			}
		}
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), start, 0.0F, 0.0F);
		ShipLocalMotion.Params drift = new ShipLocalMotion.Params(0.6F, 1.8F, 0.6F, Vec3.ZERO, 0.1F, 0.02F, 0.05F, 0.42F, 0.0F, false, false, false,
			0.0F, -1, false, null, true);
		state.velocity = pose.toLocalDir(new Vec3(0.2, 0.0, -0.2));
		for (int i = 0; i < 40; i++) {
			ShipLocalMotion.step(ship, new ShipWorldShapes(world, pose), state, drift, ShipLocalMotion.Input.NONE);
		}
		assertTrue(pose.toWorld(state.feet).z < -0.5, "montage : arrêté avant la cloison");
		assertEquals(0.0, state.velocity.horizontalDistance(), 1.0E-3, "vitesse gardée dans le coin : " + state.velocity);
	}

	/** Marche du monde montée depuis un pont tourné de 30°. */
	@Test
	void aWorldStepIsClimbedFromATurnedDeck() {
		ShipWorldShapesTest.World world = slab(-5, -1, -5, 5, -1, 5);
		for (int z = -5; z <= 5; z++) {
			world.set(2, 0, z, Blocks.STONE_SLAB.defaultBlockState());
			world.set(3, 0, z, Blocks.STONE_SLAB.defaultBlockState());
		}
		ShipTransform pose = pose(0.0, 0.0, 0.0, new Quaterniond().rotationY(Math.toRadians(30.0)));
		AABB box = body(pose.toLocal(new Vec3(1.5, 0.0, 0.0)));
		Vec3 moved = ShipLocalCollider.collide(NO_SHIP, new ShipWorldShapes(world, pose), box, pose.toLocalDir(new Vec3(0.5, 0.0, 0.0)).add(0.0, -0.08, 0.0),
			0.6F, true).movement();
		assertEquals(0.5, moved.y, 1.0E-6, "monté sur la dalle");
		assertEquals(0.5, moved.horizontalDistance(), 1.0E-6);
	}

	/** Le vaisseau avance, monte, tourne : le bloc du monde retient le joueur, qui n'y entre jamais. */
	@Test
	void aBlockBroughtByTheShipHoldsThePlayer() {
		ShipWorldShapesTest.World world = slab(3, -3, -3, 6, 5, 3);
		ShipTransform from = tilted(0.0, 0.0, 0.0, 20.0);
		AABB box = body(new Vec3(1.7, -0.6, 0.0));
		assertFalse(inside(world, from, box, 0.0), "montage");
		assertSame(Vec3.ZERO, TerrainBody.carry(world, NO_SHIP, from, from, box), "vaisseau immobile");
		ShipTransform to = tilted(1.5, 0.3, 0.0, 26.0);
		assertTrue(inside(world, to, box, 0.0), "montage : le vaisseau l'amène dans la pierre");
		Vec3 held = TerrainBody.carry(world, NO_SHIP, from, to, box);
		assertNotNull(held);
		assertFalse(inside(world, to, box.move(held), 1.0E-6), "retenu dehors");
		assertTrue(to.toWorld(box.move(held).getCenter()).x < 3.0, "du même côté de la paroi");
		// Une cloison du vaisseau derrière lui et un plafond au-dessus : aucune place entre eux et la pierre.
		ShipBlockStorage wall = new ShipBlockStorage();
		for (int y = -2; y <= 2; y++) {
			wall.setBlockState(0, y, -1, STONE);
			wall.setBlockState(0, y, 0, STONE);
		}
		for (int x = 0; x <= 3; x++) {
			wall.setBlockState(x, 1, -1, STONE);
			wall.setBlockState(x, 1, 0, STONE);
		}
		AABB low = body(new Vec3(1.7, -0.8, 0.0));
		assertFalse(inside(world, from, low, 0.0), "montage");
		assertTrue(ShipLocalCollider.isFree(wall, low), "montage");
		assertNull(TerrainBody.carry(world, wall, from, to, low), "coincé entre la cloison, le plafond et la pierre");
		assertSame(Vec3.ZERO, TerrainBody.carry(world, NO_SHIP, from, tilted(100.0, 0.0, 0.0, 0.0), box), "vaisseau téléporté");
	}

	/**
	 * Debout sur un pont qui descend vers la paroi, donc remonte derrière lui : la paroi le repousse le long du pont, sans l'enfoncer dedans
	 * ni le déclarer coincé.
	 */
	@Test
	void aBlockPushesThePlayerUpTheDeck() {
		ShipWorldShapesTest.World world = slab(3, -3, -3, 6, 5, 3);
		ShipBlockStorage deck = new ShipBlockStorage();
		for (int x = -8; x <= 0; x++) {
			for (int z = -2; z <= 2; z++) {
				deck.setBlockState(x, -1, z, STONE);
			}
		}
		AABB box = body(new Vec3(0.95, 0.0, 0.5));
		ShipTransform from = tilted(1.2, 0.5, 0.0, -15.0);
		assertFalse(inside(world, from, box, 0.0), "montage");
		for (int tick = 1; tick <= 10; tick++) {
			ShipTransform to = tilted(1.2 + 0.05 * tick, 0.5, 0.0, -15.0);
			Vec3 held = TerrainBody.carry(world, deck, from, to, box);
			assertNotNull(held, "coincé au tick " + tick);
			box = box.move(held);
			assertFalse(inside(world, to, box, 1.0E-6), "dans la pierre au tick " + tick);
			assertEquals(0.0, box.minY, 1.0E-6, "sur le pont au tick " + tick);
			from = to;
		}
		assertTrue(box.getCenter().x < 0.8, "repoussé sur le pont : " + box.getCenter().x);
	}

	/**
	 * Fin de tick du serveur : le client, en retard ou muet, annonce toujours les mêmes pieds, que le vaisseau emmène derrière une paroi d'un
	 * bloc. Porté de sa dernière place, et non de ces pieds, le corps reste devant la paroi et hors d'elle, quels que soient les mouvements.
	 */
	@Test
	void feetTakenBehindAWallNeverTakeTheBodyThere() {
		Random random = new Random(20261225L);
		ShipWorldShapesTest.World world = slab(3, -12, -12, 3, 12, 12);
		int held = 0;
		int behind = 0;
		for (int trial = 0; trial < 300; trial++) {
			ShipTransform pose = pose(0.0, 0.0, 0.0, new Quaterniond().rotationXYZ(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()));
			AABB feet = body(new Vec3(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).scale(0.5));
			if (inside(world, pose, feet, 0.0) || pose.toWorld(feet.getCenter()).x > 3.0) {
				continue;
			}
			AABB last = feet;
			for (int tick = 0; tick < 40; tick++) {
				ShipTransform next = pose(pose.position().x() + 0.25 * random.nextDouble(), pose.position().y() + 0.05 * random.nextGaussian(),
					pose.position().z() + 0.05 * random.nextGaussian(), new Quaterniond(pose.rotation()).rotateXYZ(0.03 * random.nextGaussian(),
						0.03 * random.nextGaussian(), 0.03 * random.nextGaussian()));
				Vec3 kept = TerrainBody.tooFar(pose, last, next, feet) ? null : TerrainBody.carry(world, NO_SHIP, pose, last, next, feet);
				if (kept == null) {
					// Rendu au monde à sa dernière place.
					break;
				}
				held += kept.equals(Vec3.ZERO) ? 0 : 1;
				behind += next.toWorld(feet.getCenter()).x > 4.0 ? 1 : 0;
				last = feet.move(kept);
				pose = next;
				assertFalse(inside(world, pose, last, 1.0E-5), "essai " + trial + ", dans la paroi au tick " + tick);
				assertTrue(pose.toWorld(last.getCenter()).x < 3.0, "essai " + trial + ", derrière la paroi au tick " + tick);
			}
		}
		assertTrue(held > 2000 && behind > 1000, "montage : retenu " + held + " fois, pieds derrière " + behind + " fois");
	}

	/** Le serveur se contente de la boîte droite : le corps qui a mordu la paroi en est sorti du côté de cette boîte, ou refusé. */
	@Test
	void aBodyBitingAWallIsPutBackOnTheSideOfTheUprightBox() {
		ShipWorldShapesTest.World world = slab(3, -3, -3, 3, 5, 3);
		int moved = 0;
		for (double degrees = -60.0; degrees <= 60.0; degrees += 5.0) {
			for (double bite = 0.0; bite < 0.3; bite += 0.02) {
				ShipTransform pose = tilted(0.0, 0.0, 0.0, degrees);
				double eyeX = 2.7 - 1.0E-6;
				Vec3 eye = new Vec3(eyeX, 1.0, 0.0);
				Vec3 feet = AttachFrames.feetFromEye(pose, eye, 1.62).add(pose.toLocalDir(new Vec3(bite, 0.0, 0.0)));
				AABB body = body(feet);
				AABB upright = body(eye.subtract(0.0, 1.62, 0.0));
				AABB beside = TerrainBody.beside(world, pose, body, upright);
				if (beside == null) {
					continue;
				}
				moved += beside.equals(body) ? 0 : 1;
				assertFalse(inside(world, pose, beside, 1.0E-6), "dans la paroi à " + degrees + "°, enfoncé de " + bite);
				assertTrue(pose.toWorld(beside.getCenter()).x < 3.0, "derrière la paroi à " + degrees + "°, enfoncé de " + bite);
			}
		}
		assertTrue(moved > 150, "montage : sorti " + moved + " fois");
		// Boîte droite de l'autre côté : jamais rendu à la place la plus proche.
		ShipTransform pose = tilted(0.0, 0.0, 0.0, 10.0);
		AABB body = body(AttachFrames.feetFromEye(pose, new Vec3(2.75, 1.0, 0.0), 1.62));
		assertTrue(inside(world, pose, body, 0.0), "montage : le corps mord la paroi");
		assertNull(TerrainBody.beside(world, pose, body, body(new Vec3(4.5, -0.62, 0.0))), "séparé de sa boîte droite par la paroi");
	}

	/** Rendu au monde, il se redresse à l'œil ; contre une paroi, au plus près dans une place libre du même côté. */
	@Test
	void anUprightPlaceIsFreeAndOnTheSameSide() {
		ShipWorldShapesTest.World world = slab(-6, -4, -6, 6, -1, 6);
		ShipTransform pose = tilted(0.0, 0.0, 0.0, 180.0);
		// Retourné, les pieds en haut, l'œil à 0,2 bloc du sol : droit dans le monde au même œil, il serait dans la pierre.
		AABB box = body(new Vec3(0.0, -1.82, 0.0));
		Vec3 atEye = new Vec3(0.0, 0.2 - 1.62, 0.0);
		assertFalse(inside(world, pose, box, 0.0), "montage");
		Vec3 placed = TerrainBody.uprightPlace(world, NO_SHIP, 0.6F, 1.8F, atEye, pose, box);
		assertNotNull(placed);
		assertEquals(0.0, placed.y, 1.0E-6, "posé sur le sol");
		assertSame(atEye, TerrainBody.uprightPlace(new ShipWorldShapesTest.World(), NO_SHIP, 0.6F, 1.8F, atEye, pose, box), "libre : à l'œil");
	}

	/**
	 * Couché dans un boyau d'un bloc par un vaisseau tourné d'un quart de tour, la tête contre un mur d'un bloc : la seule place où se
	 * redresser est derrière le mur. Il n'y est pas envoyé.
	 */
	@Test
	void anUprightPlaceIsNeverBehindAWall() {
		ShipWorldShapesTest.World world = slab(3, -4, -3, 3, 4, 3);
		for (int x = -3; x <= 2; x++) {
			for (int z = -3; z <= 3; z++) {
				for (int y = 1; y <= 3; y++) {
					world.set(x, y, z, STONE);
					world.set(x, -y, z, STONE);
				}
			}
		}
		ShipTransform pose = tilted(0.0, 0.0, 0.0, -90.0);
		AABB box = body(new Vec3(-0.5, 1.19, 0.0));
		Vec3 atEye = new Vec3(1.19 + 1.62, 0.5 - 1.62, 0.0);
		assertFalse(inside(world, pose, box, 0.0), "montage : couché dans le boyau");
		assertNull(TerrainBody.uprightPlace(world, NO_SHIP, 0.6F, 1.8F, atEye, pose, box));
		AABB behind = AttachFrames.box(0.6F, 1.8F, new Vec3(4.31, atEye.y, 0.0));
		assertFalse(inside(world, tilted(0.0, 0.0, 0.0, 0.0), behind, 0.0), "montage : place libre derrière le mur, à portée");
	}

	private static ShipBlockStorage hull(int x0, int y0, int z0, int x1, int y1, int z1, BlockState state) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = x0; x <= x1; x++) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					storage.setBlockState(x, y, z, state);
				}
			}
		}
		return storage;
	}

	/**
	 * Au ras du flanc d'un vaisseau penché, qu'il quitte : redressé autour de l'œil, ses pieds basculeraient dans la coque. Il est posé hors
	 * d'elle, au critère de l'écrasement ({@link HullGuard} : boîte locale englobante), du même côté, au-dessus du vide comme au sol.
	 */
	@Test
	void anUprightPlaceIsAlsoFreeOfTheShip() {
		ShipBlockStorage plating = hull(0, -6, -6, 0, 8, 6, STONE);
		ShipBlockStorage glass = hull(0, -6, -6, 0, 8, 6, Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.NORTH, true)
			.setValue(IronBarsBlock.SOUTH, true));
		for (ShipBlockStorage ship : new ShipBlockStorage[] {plating, glass}) {
			double face = ship == glass ? 0.4375 : 0.0;
			for (int degrees = 5; degrees <= 90; degrees += 5) {
				for (boolean grounded : new boolean[] {false, true}) {
					String what = (ship == glass ? "vitre" : "coque") + " à " + degrees + "°" + (grounded ? ", au sol" : "");
					ShipTransform pose = pose(0.0, 0.0, 0.0, new Quaterniond().rotationY(0.4).rotateZ(Math.toRadians(-degrees)));
					AABB box = body(new Vec3(face - 0.3 - 1.0E-6, 0.0, 0.0));
					Vec3 atEye = AttachFrames.worldPosition(pose, new Vec3(face - 0.3 - 1.0E-6, 0.0, 0.0), 1.62);
					ShipWorldShapesTest.World world = new ShipWorldShapesTest.World();
					if (grounded) {
						int top = (int) Math.floor(pose.toWorldAabb(box).minY);
						world = slab(-8, top - 1, -8, 8, top - 1, 8);
					}
					assertFalse(ShipLocalCollider.isFree(ship, pose.toLocalAabb(AttachFrames.box(0.6F, 1.8F, atEye))), "montage : pas dans la " + what);
					assertFalse(inside(world, pose, box, 0.0), "montage : corps dans le sol, " + what);
					Vec3 placed = TerrainBody.uprightPlace(world, ship, 0.6F, 1.8F, atEye, pose, box);
					assertNotNull(placed, "aucune place, " + what);
					AABB upright = AttachFrames.box(0.6F, 1.8F, placed);
					assertTrue(ShipLocalCollider.isFree(ship, pose.toLocalAabb(upright)), "dans la " + what);
					assertFalse(inside(world, tilted(0.0, 0.0, 0.0, 0.0), upright, 1.0E-6), "dans le sol, " + what);
					assertTrue(pose.toLocal(upright.getCenter()).x < face, "de l'autre côté de la " + what);
				}
			}
		}
	}

	/** Dans un conduit d'un bloc du vaisseau, couché dans le monde : aucune place où se redresser, il reste à bord. */
	@Test
	void anUprightPlaceIsNotFoundInsideAShaft() {
		ShipBlockStorage shaft = hull(-3, -6, -3, 3, 6, 3, STONE);
		for (int y = -6; y <= 6; y++) {
			shaft.setBlockState(0, y, 0, Blocks.AIR.defaultBlockState());
		}
		ShipTransform pose = tilted(0.0, 0.0, 0.0, 60.0);
		AABB box = body(new Vec3(0.5, 0.0, 0.5));
		assertTrue(ShipLocalCollider.isFree(shaft, box), "montage");
		Vec3 atEye = AttachFrames.worldPosition(pose, new Vec3(0.5, 0.0, 0.5), 1.62);
		assertNull(TerrainBody.uprightPlace(new ShipWorldShapesTest.World(), shaft, 0.6F, 1.8F, atEye, pose, box));
	}

	/**
	 * Le corps déjà entré de 0,5 bloc dans une vitre du monde (vaisseau rapide) : la place la plus proche est derrière elle. Il n'y est pas
	 * envoyé.
	 */
	@Test
	void anUprightPlaceIsNotGivenToABodyInAWall() {
		ShipWorldShapesTest.World world = new ShipWorldShapesTest.World();
		for (int y = -3; y <= 3; y++) {
			for (int z = -3; z <= 3; z++) {
				world.set(3, y, z, Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.NORTH, true).setValue(IronBarsBlock.SOUTH, true));
			}
		}
		ShipTransform pose = tilted(0.0, 0.0, 0.0, 0.0);
		Vec3 feet = new Vec3(3.4375 + 0.5 - 0.3, 0.0, 0.5);
		assertTrue(inside(world, pose, body(feet), 0.0), "montage");
		assertNull(TerrainBody.uprightPlace(world, NO_SHIP, 0.6F, 1.8F, feet, pose, body(feet)));
	}

	/**
	 * Terrains, vaisseaux et corps à bord tirés au sort : la place droite est libre des deux et touche le corps. Il est rare (moins
	 * de 2 %) qu'elle ne soit pas trouvée quand il y en a une à moins de 0,75 bloc.
	 */
	@Test
	void randomUprightPlacesAreFree() {
		Random random = new Random(20261225L);
		int moved = 0;
		int none = 0;
		int missed = 0;
		for (int trial = 0; trial < 6000; trial++) {
			ShipWorldShapesTest.World world = new ShipWorldShapesTest.World();
			ShipBlockStorage ship = new ShipBlockStorage();
			for (int i = 0; i < 60; i++) {
				world.set(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) - 4, DECOR[random.nextInt(DECOR.length)]);
				ship.setBlockState(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) - 4, DECOR[random.nextInt(DECOR.length)]);
			}
			ShipTransform pose = pose(random.nextGaussian(), random.nextGaussian(), random.nextGaussian(),
				new Quaterniond().rotationXYZ(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()));
			Vec3 feet = new Vec3(random.nextGaussian(), random.nextGaussian(), random.nextGaussian());
			AABB box = body(feet);
			if (inside(world, pose, box, 0.0) || !ShipLocalCollider.isFree(ship, box)) {
				continue;
			}
			Vec3 atEye = AttachFrames.worldPosition(pose, feet, 1.62);
			Vec3 placed = TerrainBody.uprightPlace(world, ship, 0.6F, 1.8F, atEye, pose, box);
			SweptObb.Obb aboard = SweptObb.Obb.ofLocal(pose, box, null);
			if (placed != null) {
				moved += placed == atEye ? 0 : 1;
				assertTrue(uprightFree(world, ship, pose, aboard, placed, 1.0E-6), "essai " + trial + " : " + placed);
				continue;
			}
			none++;
			for (int i = 0; i < 400; i++) {
				Vec3 near = atEye.add(1.5 * random.nextDouble() - 0.75, 1.5 * random.nextDouble() - 0.75, 1.5 * random.nextDouble() - 0.75);
				if (uprightFree(world, ship, pose, aboard, near, 0.0)) {
					missed++;
					break;
				}
			}
		}
		assertTrue(moved > 500 && none > 20, moved + " places déplacées, " + none + " sans place");
		assertTrue(missed * 50 < moved + none, missed + " places manquées sur " + (moved + none));
	}

	private static boolean uprightFree(ShipWorldShapesTest.World world, ShipBlockStorage ship, ShipTransform pose, SweptObb.Obb aboard, Vec3 feet,
		double slack) {
		AABB at = AttachFrames.box(0.6F, 1.8F, feet);
		return !inside(world, tilted(0.0, 0.0, 0.0, 0.0), at, slack) && ShipLocalCollider.isFree(ship, pose.toLocalAabb(at))
			&& aboard.overlaps(at.minX, at.minY, at.minZ, at.maxX, at.maxY, at.maxZ);
	}

	/** Un décor fait exprès (formes très découpées partout, monde et vaisseau) ne fait pas durer la recherche d'une place. */
	@Test
	void aDenseDecorDoesNotSlowTheUprightPlace() {
		Random random = new Random(20261225L);
		ShipWorldShapesTest.World world = new ShipWorldShapesTest.World();
		ShipBlockStorage ship = new ShipBlockStorage();
		for (int x = -5; x <= 5; x++) {
			for (int y = -5; y <= 5; y++) {
				for (int z = -5; z <= 5; z++) {
					world.set(x, y, z, DECOR[random.nextInt(DECOR.length)]);
					ship.setBlockState(x, y, z, DECOR[random.nextInt(DECOR.length)]);
				}
			}
		}
		// Le corps : une petite place dégagée, couché dans le monde.
		ShipTransform pose = pose(0.0, 0.0, 0.0, new Quaterniond().rotationXYZ(0.3, 0.2, 1.2));
		AABB box = AttachFrames.box(0.05F, 0.05F, new Vec3(0.5, 0.0, 0.5));
		for (int x = -1; x <= 1; x++) {
			for (int y = -1; y <= 1; y++) {
				for (int z = -1; z <= 1; z++) {
					world.set(x, y, z, Blocks.AIR.defaultBlockState());
				}
			}
		}
		assertFalse(inside(world, pose, box, 0.0), "montage");
		Vec3 atEye = AttachFrames.worldPosition(pose, new Vec3(0.5, 0.0, 0.5), 1.62);
		long best = Long.MAX_VALUE;
		for (int i = 0; i < 60; i++) {
			long start = System.nanoTime();
			TerrainBody.uprightPlace(world, ship, 0.6F, 1.8F, atEye, pose, box);
			best = Math.min(best, System.nanoTime() - start);
		}
		assertTrue(best < 4_000_000, "recherche d'une place en " + best / 1000 + " µs");
	}

	/** Le sol du monde le plus proche porte le joueur, pas le pont dessous ; un intérieur du vaisseau le garde à bord. */
	@Test
	void theWorldFloorHidesTheDeckBelow() {
		ShipBlockStorage ship = new ShipBlockStorage();
		for (int x = -3; x <= 3; x++) {
			for (int z = -3; z <= 3; z++) {
				ship.setBlockState(x, -2, z, STONE);
			}
		}
		AABB box = body(new Vec3(0.5, 0.5, 0.5));
		ShipTransform flat = tilted(0.0, 0.0, 0.0, 0.0);
		assertEquals(1.5, ShipHold.support(ship, new ShipWorldShapes(new ShipWorldShapesTest.World(), flat), box, 2.5), 1.0E-9);
		assertEquals(2.5, ShipHold.support(ship, new ShipWorldShapes(slab(-3, -1, -3, 3, -1, 3), flat), box, 2.5), 0.0);
		AABB bounds = new AABB(-3, -2, -3, 4, 5, 4);
		assertFalse(ShipHold.enclosed(ship, bounds, box), "pont ouvert");
		for (int y = -1; y <= 4; y++) {
			for (int i = -3; i <= 3; i++) {
				ship.setBlockState(i, y, -3, STONE);
				ship.setBlockState(-3, y, i, STONE);
				ship.setBlockState(3, y, i, STONE);
			}
		}
		assertFalse(ShipHold.enclosed(ship, bounds, box), "sans toit");
		for (int x = -3; x <= 3; x++) {
			for (int z = -3; z <= 3; z++) {
				ship.setBlockState(x, 4, z, STONE);
			}
		}
		assertTrue(ShipHold.enclosed(ship, bounds, box), "trois parois et un toit, porte ouverte");
		for (int y = -1; y <= 3; y++) {
			for (int z = -2; z <= 3; z++) {
				ship.setBlockState(-3, y, z, Blocks.AIR.defaultBlockState());
			}
		}
		assertFalse(ShipHold.enclosed(ship, bounds, box), "deux parois et un toit : auvent");
	}

	/** Un champ de gravité l'amène vite vers le pont : il le porte déjà de plus loin. En l'air sans tomber, non. */
	@Test
	void aFastFallIsHeldByTheDeckItReaches() {
		ShipBlockStorage deck = hull(-3, -1, -3, 3, -1, 3, STONE);
		AABB box = body(new Vec3(0.5, 3.4, 0.5));
		assertFalse(ShipHold.holds(deck, null, box, Vec3.ZERO));
		assertFalse(ShipHold.holds(deck, null, box, new Vec3(1.0, 2.0, 1.0)));
		assertTrue(ShipHold.holds(deck, null, box, new Vec3(0.0, -2.0, 0.0)));
		assertFalse(ShipHold.holds(deck, null, box.move(0.0, 1.2, 0.0), new Vec3(0.0, -2.0, 0.0)));
	}

	/** Une échelle ou une trappe ouverte dans la case du joueur n'est un mur que de son côté : dehors, elle ne le garde pas à bord. */
	@Test
	void aLadderIsNotAnInterior() {
		AABB bounds = new AABB(-3, -2, -3, 4, 5, 4);
		AABB box = body(new Vec3(0.5, 0.0, 0.5));
		for (BlockState thin : new BlockState[] {Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.WEST),
			Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true).setValue(TrapDoorBlock.FACING, Direction.WEST)}) {
			// Contre le flanc est, à l'air libre : rien au-dessus, rien des autres côtés.
			ShipBlockStorage ship = hull(1, -2, -3, 1, 4, 3, STONE);
			for (int y = 0; y <= 2; y++) {
				ship.setBlockState(0, y, 0, thin);
			}
			assertFalse(ShipHold.enclosed(ship, bounds, box), "dehors, au pied de " + thin);
			// Sous un toit, avec deux parois de plus : dedans.
			for (int y = -2; y <= 4; y++) {
				for (int x = -3; x <= 1; x++) {
					ship.setBlockState(x, y, -3, STONE);
					ship.setBlockState(x, y, 3, STONE);
				}
			}
			for (int x = -3; x <= 1; x++) {
				for (int z = -3; z <= 3; z++) {
					ship.setBlockState(x, 4, z, STONE);
				}
			}
			assertTrue(ShipHold.enclosed(ship, bounds, box), "dedans, au pied de " + thin);
		}
		// Collé à une vitre qui passe dans sa case : elle compte de son côté.
		ShipBlockStorage cabin = hull(-1, 3, -1, 1, 3, 1, STONE);
		BlockState pane = Blocks.GLASS_PANE.defaultBlockState();
		for (int y = 0; y <= 2; y++) {
			cabin.setBlockState(0, y, 0, pane.setValue(IronBarsBlock.NORTH, true).setValue(IronBarsBlock.SOUTH, true));
			cabin.setBlockState(1, y, -1, STONE);
			cabin.setBlockState(1, y, 1, STONE);
			cabin.setBlockState(0, y, -1, STONE);
			cabin.setBlockState(0, y, 1, STONE);
		}
		assertTrue(ShipHold.enclosed(cabin, bounds, body(new Vec3(0.88, 0.0, 0.5))), "cabine vitrée, porte ouverte");
	}

	/**
	 * Terrains, vaisseaux (blocs pleins, dalles, escaliers, clôtures et autres formes), poses et pas tirés au sort : parti d'une place libre,
	 * un corps n'est jamais dans un bloc, porté ou marchant. Coincé par le mouvement du vaisseau : rare.
	 */
	@Test
	void randomWalksNeverEnterTheTerrain() {
		Random random = new Random(20261224L);
		int walks = 0;
		int blocked = 0;
		int carried = 0;
		int wedged = 0;
		for (int trial = 0; trial < 800; trial++) {
			ShipWorldShapesTest.World world = new ShipWorldShapesTest.World();
			ShipBlockStorage ship = new ShipBlockStorage();
			for (int i = 0; i < 90; i++) {
				world.set(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) - 4, DECOR[random.nextInt(DECOR.length)]);
				if (i < 40) {
					ship.setBlockState(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) - 4, DECOR[random.nextInt(DECOR.length)]);
				}
			}
			Quaterniond rotation = new Quaterniond().rotationXYZ(random.nextGaussian(), random.nextGaussian(), random.nextGaussian());
			ShipTransform pose = pose(random.nextGaussian(), random.nextGaussian(), random.nextGaussian(), rotation);
			AABB box = body(new Vec3(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()));
			if (inside(world, pose, box, 0.0) || !ShipLocalCollider.isFree(ship, box)) {
				continue;
			}
			walks++;
			for (int tick = 0; tick < 40; tick++) {
				Vec3 step = new Vec3(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).scale(0.4);
				Vec3 moved = ShipLocalCollider.collide(ship, new ShipWorldShapes(world, pose), box, step, 0.6F, random.nextBoolean()).movement();
				blocked += moved.equals(step) ? 0 : 1;
				box = box.move(moved);
				assertFalse(inside(world, pose, box, 1.0E-5), "essai " + trial + ", pas " + tick);
				assertTrue(ShipLocalCollider.isFree(ship, box.deflate(1.0E-5)), "essai " + trial + ", dans le vaisseau au pas " + tick);
				ShipTransform next = pose(pose.position().x() + 0.1 * random.nextGaussian(), pose.position().y() + 0.1 * random.nextGaussian(),
					pose.position().z() + 0.1 * random.nextGaussian(), new Quaterniond(pose.rotation()).rotateXYZ(0.03 * random.nextGaussian(),
						0.03 * random.nextGaussian(), 0.03 * random.nextGaussian()));
				Vec3 held = TerrainBody.carry(world, ship, pose, next, box);
				if (held == null) {
					// Coincé entre plusieurs blocs : le vaisseau de l'essai n'avance pas.
					wedged++;
					continue;
				}
				carried += held.equals(Vec3.ZERO) ? 0 : 1;
				box = box.move(held);
				pose = next;
				assertFalse(inside(world, pose, box, 1.0E-5), "essai " + trial + ", porté au pas " + tick);
				assertTrue(ShipLocalCollider.isFree(ship, box.deflate(1.0E-5)), "essai " + trial + ", porté dans le vaisseau au pas " + tick);
			}
		}
		assertTrue(walks > 100 && blocked > 1000 && carried > 500, walks + " marches, " + blocked + " pas arrêtés, " + carried + " reports");
		assertTrue(wedged < carried / 10, wedged + " fois coincé pour " + carried + " reports");
	}

	@Test
	void limitIsExactAlongAnAxis() {
		ShipWorldShapesTest.World world = slab(3, 0, 0, 3, 3, 0);
		ShipTransform flat = tilted(0.0, 0.0, 0.0, 0.0);
		AABB box = body(new Vec3(1.0, 0.0, 0.5));
		TerrainBody terrain = new ShipWorldShapes(world, flat).around(box, box.expandTowards(5.0, 0.0, 0.0));
		assertEquals(3.0 - box.maxX, terrain.limit(box, Direction.Axis.X, 5.0), 1.0E-9);
		assertEquals(-5.0, terrain.limit(box, Direction.Axis.X, -5.0), 0.0);
		AABB against = box.move(3.0 - box.maxX, 0.0, 0.0);
		assertEquals(0.0, terrain.limit(against, Direction.Axis.X, 1.0), 1.0E-9, "au contact");
		assertEquals(1.0, terrain.limit(against, Direction.Axis.Y, 1.0), 0.0, "le long du mur");
	}
}
