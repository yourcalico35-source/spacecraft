package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.FlightBoarding;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipEntityCollisions;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.attach.ShipMoveValidator;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Entrer et sortir en vol par l'ouverture d'un vaisseau penché, sans gravité (P3_DESIGN §21) : un joueur en jetpack, simulé par
 * {@link AboardClientSim} (client honnête en retard de deux ticks, contrôles du serveur actifs), entre, ressort, s'arrête juste devant,
 * rentre ; jamais bloqué, blessé, refusé ni déplacé d'un coup. Avec le vaisseau du joueur qui l'a signalé, puis d'autres ouvertures, dans
 * une paroi, le plancher ou le toit ; et ce qui ne doit pas changer : porte fermée, coque pleine, vaisseau qui avance sur lui, vaisseau à plat.
 */
public class DoorPassageGameTests {
	private static final String WEIGHTLESS = "spacecraft-test:station_gravity";
	private static final String LARGE = "spacecraft-test:empty_32x24x32";
	private static final double DELAY = 2.0;
	private static final double EYE_HEIGHT = 1.62;
	/** Vitesse du vol (blocs par tick). */
	private static final double PACE = 0.12;
	/** Ticks d'une scène : entrée, sortie, attente devant, rentrée. */
	private static final int LEG = 70;
	private static final int HOVER = 30;
	private static final int SCENE = 5 + 3 * LEG + HOVER;

	/** Œil d'un corps droit dans l'axe de la porte de la navette, à la face extérieure de sa paroi. */
	private static final Vec3 DOOR = new Vec3(7.5, 3.72, 7.0);
	private static final AABB ROOM = new AABB(0.0, 0.0, 0.0, 9.0, 6.0, 6.0);

	/** Vaisseau, sens où l'on en sort, et œil d'un corps droit dans l'axe de l'ouverture : dedans, puis arrêté juste devant. */
	private record Opening(ShipBlockStorage storage, Direction out, Vec3 inside, Vec3 front) {
		/** Dans une paroi {@code +z} de face extérieure {@code eye.z}. */
		static Opening wall(ShipBlockStorage storage, Vec3 eye) {
			return new Opening(storage, Direction.SOUTH, eye.add(0.0, 0.0, -2.4), eye.add(0.0, 0.0, 0.9));
		}
	}

	private static Opening shuttle() {
		return Opening.wall(TestShips.load(TestShips.SHUTTLE), DOOR);
	}

	/** Pièce vide dont la paroi {@code z = 5} a une ouverture de {@code width} × {@code height}, au ras du plancher. */
	private static ShipBlockStorage room(int width, int height) {
		return TestShips.room(new BlockPos(3, 1, 5), new BlockPos(2 + width, height, 5));
	}

	private static Opening hole(int width, int height) {
		return Opening.wall(room(width, height), new Vec3(3.0 + width / 2.0, 1.0 + (height - 1.8) / 2.0 + EYE_HEIGHT, 6.0));
	}

	/** Trappe d'un bloc sur un, dans le plancher ou dans le toit. */
	private static ShipBlockStorage hatched(boolean roof) {
		BlockPos pos = new BlockPos(3, roof ? 5 : 0, 3);
		return TestShips.room(pos, pos);
	}

	private static Opening hatch(boolean roof) {
		return new Opening(hatched(roof), roof ? Direction.UP : Direction.DOWN, new Vec3(3.5, 2.82, 3.5), new Vec3(3.5, roof ? 8.52 : -1.08, 3.5));
	}

	/** Deux portes coulissantes côte à côte, ouvertes : passage de 2 × 2. */
	private static Opening doubleDoor() {
		ShipBlockStorage storage = room(2, 2);
		for (int x = 3; x <= 4; x++) {
			for (DoorHalf half : new DoorHalf[] {DoorHalf.LOWER, DoorHalf.UPPER}) {
				storage.setBlockState(new BlockPos(x, half == DoorHalf.LOWER ? 1 : 2, 5), ModBlocks.SLIDING_DOOR.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH)
					.setValue(SlidingDoorBlock.HALF, half).setValue(SlidingDoorBlock.OPEN, true).setValue(SlidingDoorBlock.PHASE, 3));
			}
		}
		// Une porte fait 0,875 bloc de large : dans l'axe de l'une d'elles.
		return Opening.wall(storage, new Vec3(3.5, 1.1 + EYE_HEIGHT, 6.0));
	}

	/** Ferme la porte de la navette. */
	private static void shut(ShipBlockStorage shuttle) {
		for (int y = 2; y <= 3; y++) {
			BlockPos pos = new BlockPos(7, y, 6);
			shuttle.setBlockState(pos, shuttle.getBlockState(pos).setValue(SlidingDoorBlock.OPEN, false).setValue(SlidingDoorBlock.PHASE, 0));
		}
	}

	private static Quaterniond turn(double x, double y, double z, double degrees) {
		return new Quaterniond().rotateAxis(Math.toRadians(degrees), x, y, z);
	}

	private static ShipEntity spawn(GameTestHelper helper, Opening opening, Quaterniond rotation) {
		ShipEntity ship = TopologyTests.spawn(helper, opening.storage, new BlockPos(10, 8, 10));
		// L'ouverture au milieu de la zone de test : le vaisseau pivote autour.
		Vec3 pivot = helper.absoluteVec(new Vec3(16.0, 12.0, 16.0));
		Vector3d arm = rotation.transform(new Vector3d(opening.inside.x, opening.inside.y, opening.inside.z).sub(ship.getTransform().centerOfMass()));
		ship.setPose(new Vector3d(pivot.x, pivot.y, pivot.z).sub(arm), rotation);
		return ship;
	}

	private static ServerPlayer flyer(GameTestHelper helper, ShipEntity ship, Vec3 localEye) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		SuitService.runtime(player).set(SuitState.JETPACK_ON, true);
		Vec3 eye = ship.getTransform().toWorld(localEye);
		player.snapTo(eye.x, eye.y - player.getEyeHeight(), eye.z, 0.0F, 0.0F);
		return player;
	}

	/** Pas vers l'œil {@code goal}, à travers une ouverture d'axe {@code axis} : dans son axe d'abord. */
	private static Vec3 towards(Vec3 eye, Vec3 goal, Direction.Axis axis) {
		Vec3 way = goal.subtract(eye);
		Vec3 across = way.with(axis, 0.0);
		Vec3 wanted = across.length() > 0.02 ? across.with(axis, Mth.clamp(way.get(axis), -0.5 * PACE, 0.5 * PACE)) : way;
		return wanted.length() <= PACE ? wanted : wanted.normalize().scale(PACE);
	}

	private static void passes(GameTestHelper helper, Opening opening, Quaterniond rotation, Vector3d drift) {
		ShipEntity ship = spawn(helper, opening, rotation);
		ship.setVelocity(drift);
		Vec3 inside = opening.inside;
		Vec3 front = opening.front;
		ServerPlayer player = flyer(helper, ship, front.relative(opening.out, 2.1));
		AboardClientSim client = new AboardClientSim(helper, player, DELAY);
		Vec3[] goal = {inside};
		client.fly(ship, eye -> towards(eye, goal[0], opening.out.getAxis()));
		helper.onEachTick(() -> {
			SuitService.runtime(player).setHydrogen(SuitSettings.hydrogenCapacity);
			SuitService.runtime(player).setOxygen(SuitSettings.oxygenCapacity);
			client.tick();
		});
		helper.runAfterDelay(LEG, () -> {
			check(helper, client, ship, inside, "entrée");
			goal[0] = front;
		});
		helper.runAfterDelay(2 * LEG, () -> check(helper, client, ship, front, "sortie"));
		helper.runAfterDelay(2 * LEG + HOVER, () -> {
			check(helper, client, ship, front, "arrêté devant");
			goal[0] = inside;
		});
		helper.runAfterDelay(3 * LEG + HOVER, () -> {
			check(helper, client, ship, inside, "rentrée");
			finish(helper, player, ship);
		});
	}

	private static void check(GameTestHelper helper, AboardClientSim client, ShipEntity ship, Vec3 goal, String label) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(client.player);
		String state = String.format(Locale.ROOT, "%s : œil %s pour %s, %s, vie %.1f, écrasé %d, refus %d, corrections %d, détachements imposés %d, coque %d, saut %.2f",
			label, client.localEye(ship), goal, client.aboardNow() ? "à bord" : "libre", client.player.getHealth(), session.hullCrushTicks, session.rejectedClaims,
			session.corrections, session.forcedDetaches, session.hullRefusals, client.jump);
		helper.assertTrue(client.localEye(ship).distanceTo(goal) < 0.1, "bloqué, " + state);
		helper.assertTrue(client.player.getHealth() == client.player.getMaxHealth() && session.hullCrushTicks == 0, "blessé, " + state);
		helper.assertTrue(session.rejectedClaims + session.corrections + session.forcedDetaches + session.hullRefusals == 0, "refusé, " + state);
		helper.assertTrue(client.jump < 0.3, "déplacé d'un coup, " + state);
	}

	private static void finish(GameTestHelper helper, ServerPlayer player, ShipEntity ship) {
		helper.getLevel().getServer().getPlayerList().remove(player);
		ship.discard();
		helper.succeed();
	}

	// --- La navette du joueur ---------------------------------------------------------------------

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void theShuttleLevel(GameTestHelper helper) {
		passes(helper, shuttle(), new Quaterniond(), new Vector3d());
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void theShuttleRolledBy10(GameTestHelper helper) {
		passes(helper, shuttle(), turn(0, 0, 1, 10), new Vector3d());
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void theShuttleRolledBy20(GameTestHelper helper) {
		passes(helper, shuttle(), turn(0, 0, 1, 20), new Vector3d());
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void theShuttleRolledBy45Moving(GameTestHelper helper) {
		passes(helper, shuttle(), turn(0, 0, 1, 45), new Vector3d(0.3, 0.1, -0.2));
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void theShuttlePitchedUpBy45(GameTestHelper helper) {
		passes(helper, shuttle(), turn(1, 0, 0, -45), new Vector3d());
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void theShuttlePitchedDownBy45(GameTestHelper helper) {
		passes(helper, shuttle(), turn(1, 0, 0, 45), new Vector3d());
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void theShuttlePitchedUpBy90Moving(GameTestHelper helper) {
		passes(helper, shuttle(), turn(1, 0, 0, -90), new Vector3d(-0.2, 0.2, 0.3));
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void theShuttleTurnedEveryWay(GameTestHelper helper) {
		passes(helper, shuttle(), turn(1, 0.6, -0.8, 90), new Vector3d());
	}

	// --- Autres ouvertures ------------------------------------------------------------------------

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void aHoleOneBlockWide(GameTestHelper helper) {
		passes(helper, hole(1, 2), turn(1, 0.6, -0.8, 60), new Vector3d());
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void aDoubleDoor(GameTestHelper helper) {
		passes(helper, doubleDoor(), turn(0, 0, 1, 60), new Vector3d());
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void aHangar(GameTestHelper helper) {
		passes(helper, hole(4, 3), turn(1, 0, 0, -60), new Vector3d());
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void aFloorHatchTiltedBy20(GameTestHelper helper) {
		passes(helper, hatch(false), turn(0, 0, 1, 20), new Vector3d());
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void aFloorHatchTurnedEveryWayMoving(GameTestHelper helper) {
		passes(helper, hatch(false), turn(1, 0.6, -0.8, 45), new Vector3d(0.2, -0.3, 0.1));
	}

	/** Presque retourné : sa boîte droite, les pieds vers la trappe, est arrêtée au plus loin. */
	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void aFloorHatchTiltedBy150(GameTestHelper helper) {
		passes(helper, hatch(false), turn(0, 0, 1, 150), new Vector3d());
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void aRoofHatchTiltedBy45(GameTestHelper helper) {
		passes(helper, hatch(true), turn(1, 0, 0, 45), new Vector3d());
	}

	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = SCENE)
	public void aRoofHatchTiltedBy120Moving(GameTestHelper helper) {
		passes(helper, hatch(true), turn(1, 0.6, -0.8, 120), new Vector3d(-0.2, 0.1, 0.3));
	}

	// --- Ce qui ne change pas ---------------------------------------------------------------------

	/** Porte fermée, coque pleine à côté : il pousse trois secondes, dehors ; ni blessé, ni refusé. */
	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = 80)
	public void aClosedDoorAndTheHullStayShut(GameTestHelper helper) {
		Opening opening = shuttle();
		shut(opening.storage);
		ShipEntity ship = spawn(helper, opening, turn(1, 0.6, -0.8, 45));
		for (double x : new double[] {7.5, 6.0}) {
			ServerPlayer player = flyer(helper, ship, new Vec3(x, DOOR.y, DOOR.z + 2.5));
			AboardClientSim client = new AboardClientSim(helper, player, DELAY);
			Vec3 goal = new Vec3(x, DOOR.y, DOOR.z - 2.4);
			client.fly(ship, eye -> towards(eye, goal, Direction.Axis.Z));
			double[] deepest = {Double.MAX_VALUE};
			helper.onEachTick(() -> {
				client.tick();
				deepest[0] = Math.min(deepest[0], ship.getTransform().toLocal(player.getEyePosition()).z);
			});
			helper.runAfterDelay(70, () -> {
				helper.assertTrue(!client.aboardNow() && client.claims == 0, "monté à bord en x = " + x);
				helper.assertTrue(deepest[0] > DOOR.z - 0.4, "entré par une paroi en x = " + x + " : œil à z = " + deepest[0]);
				helper.assertTrue(player.getHealth() == player.getMaxHealth(), "blessé en x = " + x);
				helper.assertValueEqual(ServerShipAttachments.session(player).rejectedClaims, 0, "refus en x = " + x);
			});
			helper.runAfterDelay(75, () -> helper.getLevel().getServer().getPlayerList().remove(player));
		}
		helper.runAfterDelay(76, () -> {
			ship.discard();
			helper.succeed();
		});
	}

	/** Boîte droite mordue par la coque : debout sans poids, il le reste (elle le pousse) ; déjà baissé, il ne se relève pas dedans. */
	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = 10)
	public void aHullBendsNoFloater(GameTestHelper helper) {
		bends(helper, false);
	}

	/** Sous la gravité : la coque baisse un joueur à pied, comme avant, pas un joueur en vol créatif. */
	@GameTest(structure = LARGE, skyAccess = true, maxTicks = 10)
	public void aHullBendsAWalker(GameTestHelper helper) {
		bends(helper, true);
	}

	private static void bends(GameTestHelper helper, boolean standing) {
		Opening opening = shuttle();
		ShipEntity ship = spawn(helper, opening, turn(0, 0, 1, 45));
		ServerPlayer player = flyer(helper, ship, new Vec3(5.5, DOOR.y, DOOR.z + 0.2));
		SuitService.runtime(player).set(SuitState.JETPACK_ON, false);
		helper.assertTrue(ShipEntityCollisions.poseBlocked(player, 0.6F, 1.8F) == standing, "sans vol, debout dans la coque");
		player.getAbilities().flying = true;
		helper.assertTrue(!ShipEntityCollisions.poseBlocked(player, 0.6F, 1.8F), "en vol, baissé par la coque");
		player.setPose(Pose.SWIMMING);
		helper.assertTrue(ShipEntityCollisions.poseBlocked(player, 0.6F, 1.8F), "relevé dans la coque");
		finish(helper, player, ship);
	}

	/**
	 * Une revendication en vol ne traverse ni une paroi mince ni la porte fermée, à moins de 1,5 bloc : tout le reste la permet, seul le chemin
	 * la fait refuser. Par la même ouverture sans rien devant, acceptée.
	 */
	@GameTest(environment = WEIGHTLESS, structure = LARGE, skyAccess = true, maxTicks = 40)
	public void aClaimCrossesNoThinWall(GameTestHelper helper) {
		ShipBlockStorage thin = room(1, 2);
		for (int y = 1; y <= 2; y++) {
			thin.setBlockState(new BlockPos(3, y, 5), Blocks.IRON_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true).setValue(TrapDoorBlock.FACING, Direction.NORTH));
		}
		claimsThrough(helper, Opening.wall(thin, new Vec3(3.5, 2.72, 6.0)), false, "paroi mince");
		claimsThrough(helper, hole(1, 2), true, "ouverture libre");
		Opening shut = shuttle();
		shut(shut.storage);
		claimsThrough(helper, shut, false, "porte fermée");
		claimsThrough(helper, shuttle(), true, "porte ouverte");
		helper.succeed();
	}

	/** Un joueur dehors, contre la paroi, revendique la première place libre derrière sa face. */
	private static void claimsThrough(GameTestHelper helper, Opening opening, boolean accepted, String label) {
		ShipEntity ship = spawn(helper, opening, turn(0, 0, 1, 20));
		ShipTransform pose = ship.getTransform();
		Vec3 outside = opening.front.add(0.0, 0.0, -0.59);
		ServerPlayer player = flyer(helper, ship, outside);
		helper.assertTrue(ShipLocalCollider.isFree(opening.storage, pose.toLocalAabb(player.getBoundingBox())), label + " : montage, pris dans la coque");
		// Derrière la paroi : le premier endroit libre au-delà de sa face, d'où l'on n'en ressort pas en reculant.
		Vec3 inside = outside.add(0.0, 0.0, -0.62);
		while (!ShipLocalCollider.isFree(opening.storage, AttachFrames.localBox(player, inside.subtract(0.0, EYE_HEIGHT, 0.0)))) {
			inside = inside.add(0.0, 0.0, -0.05);
		}
		Vec3 feet = inside.subtract(0.0, EYE_HEIGHT, 0.0);
		helper.assertTrue(ShipMoveValidator.claim(opening.storage, AttachFrames.localBounds(ship), AttachFrames.localBox(player, feet), pose.toWorld(inside), player.getEyePosition(),
			0.0, true), label + " : refusée pour une autre raison, à " + outside.distanceTo(inside) + " bloc(s)");
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), ship.getId(), ship.level().getGameTime(), feet, Vec3.ZERO,
			0.0F, 0.0F, 0));
		helper.assertTrue(ShipAttachable.isAttached(player) == accepted && session.rejectedClaims == (accepted ? 0 : 1),
			label + (accepted ? " : refusée" : " : acceptée à travers la paroi") + ", à " + outside.distanceTo(inside) + " bloc(s)");
		helper.getLevel().getServer().getPlayerList().remove(player);
		ship.discard();
	}

	/** Le serveur accepte en vol une revendication jusqu'à 1,75 bloc des limites, à pied jusqu'à 1 bloc et sur un appui, comme avant. */
	@GameTest(maxTicks = 5)
	public void howFarAClaimMayBe(GameTestHelper helper) {
		ShipBlockStorage storage = room(1, 2);
		helper.assertTrue(claims(storage, ROOM, 1.7, true), "en vol, à 1,7 bloc");
		helper.assertTrue(!claims(storage, ROOM, 1.8, true), "en vol, à 1,8 bloc");
		helper.assertTrue(!claims(storage, ROOM, 1.7, false), "à pied, à 1,7 bloc");
		helper.succeed();
	}

	private static boolean claims(ShipBlockStorage storage, AABB bounds, double away, boolean flying) {
		Vec3 feet = new Vec3(3.5, 1.1, 6.0 + away + 0.3);
		Vec3 eye = feet.add(0.0, EYE_HEIGHT, 0.0);
		return ShipMoveValidator.claim(storage, bounds, AttachFrames.box(0.6F, 1.8F, feet), eye, eye, 0.0, flying);
	}

	private static final double[][] AXES = {{0, 0, 1}, {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {1, 0.6, -0.8}, {-0.3, 1, 0.9}};

	/**
	 * La règle seule, sur tous les penchants : devant une ouverture dans une paroi, le plancher ou le toit, la boîte droite est arrêtée et le
	 * joueur monte à bord, assez près pour le serveur et sans être aussitôt rendu au monde ; contre la paroi pleine d'à côté, il reste dehors.
	 */
	@GameTest(maxTicks = 5)
	public void onlyAnOpeningTakesHimAboard(GameTestHelper helper) {
		ShipBlockStorage wall = room(1, 2);
		ShipBlockStorage floor = hatched(false);
		ShipBlockStorage roof = hatched(true);
		for (double[] axis : AXES) {
			for (int degrees = 0; degrees <= 180; degrees += 15) {
				ShipTransform pose = pose(turn(axis[0], axis[1], axis[2], degrees));
				String where = String.format(Locale.ROOT, "axe %.1f %.1f %.1f, %d°", axis[0], axis[1], axis[2], degrees);
				helper.assertTrue(approach(helper, wall, ROOM, pose, new Vec3(3.5, 2.72, 9.0), Direction.NORTH, where), "bloqué devant l'ouverture, " + where);
				// La tête la première, sa boîte droite n'est large que de 0,6 bloc et glisse dans l'ouverture : pas besoin de monter à bord avant.
				if (pose.toLocalDir(new Vec3(0.0, 1.0, 0.0)).z > -0.9) {
					helper.assertTrue(approach(helper, wall, ROOM, pose, new Vec3(3.12, 2.45, 9.0), Direction.NORTH, where), "bloqué un peu à côté de l'ouverture, " + where);
				}
				helper.assertTrue(!approach(helper, wall, ROOM, pose, new Vec3(6.5, 2.72, 9.0), Direction.NORTH, where), "monté à bord contre la paroi pleine, " + where);
				helper.assertTrue(approach(helper, floor, ROOM, pose, new Vec3(3.5, -3.0, 3.5), Direction.UP, where), "bloqué sous la trappe, " + where);
				helper.assertTrue(!approach(helper, floor, ROOM, pose, new Vec3(6.5, -3.0, 3.5), Direction.UP, where), "monté à bord sous le plancher plein, " + where);
				helper.assertTrue(approach(helper, roof, ROOM, pose, new Vec3(3.5, 11.0, 3.5), Direction.DOWN, where), "bloqué au-dessus de la trappe, " + where);
			}
		}
		helper.succeed();
	}

	/** Vole droit vers {@code towards} depuis l'œil {@code eye} : vrai s'il monte à bord (zone comprise), faux s'il est arrêté dehors. */
	private static boolean approach(GameTestHelper helper, ShipBlockStorage storage, AABB bounds, ShipTransform pose, Vec3 eye, Direction towards, String where) {
		Vec3 step = Vec3.ZERO.relative(towards, 0.1);
		Vec3 keys = pose.toWorldDir(step);
		for (int tick = 0; tick < 60; tick++) {
			AABB upright = upright(pose, eye);
			AABB body = body(eye);
			if (bounds.contains(body.getBottomCenter())) {
				return true;
			}
			if (FlightBoarding.opens(storage, null, bounds, pose, upright, body, keys, Vec3.ZERO, keys)) {
				helper.assertTrue(FlightBoarding.againstHull(storage, pose, upright(pose, eye.add(step))), "aussitôt rendu au monde, " + where);
				// Son premier pas à bord peut l'éloigner : en vol créatif, 0,15 bloc.
				helper.assertTrue(body.intersects(bounds.inflate(AttachSettings.flightClaimMargin - 0.15)), "trop loin pour le serveur, " + where + ", œil " + eye);
				return true;
			}
			eye = eye.add(ShipLocalCollider.collide(storage, pose.toLocalAabb(upright), step, 0.0F, false).movement());
		}
		return false;
	}

	/**
	 * Toit, flancs et dessous de la navette, vaisseau droit ou penché : arrêté contre eux ailleurs que devant la porte, un joueur en vol n'est
	 * pas pris à bord, même quand son œil est déjà dans les limites, entre les tuyaux du dessous. Pas la poupe ni le nez : entre les
	 * propulseurs, son corps tient en entier dans les limites, où la zone le prend de toute façon.
	 */
	@GameTest(maxTicks = 5)
	public void theHullTakesNobodyAboard(GameTestHelper helper) {
		ShipBlockStorage storage = TestShips.load(TestShips.SHUTTLE);
		AABB bounds = new AABB(0.0, 0.0, 0.0, 14.0, 7.0, 7.0);
		List<String> aboard = new ArrayList<>();
		int stopped = 0;
		int within = 0;
		for (Quaterniond rotation : new Quaterniond[] {new Quaterniond(), turn(0, 0, 1, 20), turn(1, 0, 0, -45), turn(1, 0.6, -0.8, 45), turn(0, 0, 1, 150)}) {
			ShipTransform pose = pose(rotation);
			for (Direction towards : Direction.values()) {
				if (towards.getAxis() == Direction.Axis.X) {
					continue;
				}
				Direction.Axis second = towards.getAxis() == Direction.Axis.Z ? Direction.Axis.Y : Direction.Axis.Z;
				for (double a = 2.25; a < bounds.maxX; a += 0.5) {
					for (double b = 0.25; b < bounds.max(second); b += 0.5) {
						Vec3 start = new Vec3(a, 0.0, 0.0).with(second, b).with(towards.getAxis(), towards.getAxisDirection() == Direction.AxisDirection.POSITIVE ? -4.0
							: bounds.max(towards.getAxis()) + 4.0);
						if (towards == Direction.NORTH && Math.abs(a - DOOR.x) < 1.0 && Math.abs(b - DOOR.y) < 1.5) {
							continue;
						}
						Vec3 moved = ShipLocalCollider.collide(storage, pose.toLocalAabb(upright(pose, start)), Vec3.ZERO.relative(towards, 20.0), 0.0F, false).movement();
						Vec3 eye = start.add(moved);
						// Passé à côté, ou les pieds déjà dans ses limites, dans un creux : la zone l'y prend, comme avant.
						if (moved.length() > 19.9 || bounds.contains(body(eye).getBottomCenter())) {
							continue;
						}
						Vec3 keys = pose.toWorldDir(Vec3.ZERO.relative(towards, 0.1));
						stopped++;
						within += bounds.contains(eye) ? 1 : 0;
						if (FlightBoarding.opens(storage, null, bounds, pose, upright(pose, eye), body(eye), keys, Vec3.ZERO, keys)) {
							aboard.add(String.format(Locale.ROOT, "%s, œil %.2f %.2f %.2f", towards, eye.x, eye.y, eye.z));
						}
					}
				}
			}
		}
		helper.assertTrue(stopped > 1500 && within > 100, "montage : arrêté " + stopped + " fois, dont " + within + " l'œil dans les limites");
		helper.assertTrue(aboard.isEmpty(), aboard.size() + " fois à bord sur " + stopped + " : " + aboard.stream().limit(12).toList());
		helper.succeed();
	}

	/**
	 * Vaisseau penché dont l'ouverture arrive sur un joueur : immobile, emporté puis freiné par ses amortisseurs, ou poussant de côté, il est
	 * poussé ; il ne monte à bord que s'il va vers elle, par ses touches ou plus vite qu'elle ne vient.
	 */
	@GameTest(maxTicks = 5)
	public void anAdvancingShipPushesHim(GameTestHelper helper) {
		ShipBlockStorage storage = room(1, 2);
		for (double[] axis : AXES) {
			for (int degrees = 20; degrees <= 180; degrees += 40) {
				ShipTransform pose = pose(turn(axis[0], axis[1], axis[2], degrees));
				Vec3 start = new Vec3(3.5, 2.72, 9.0);
				Vec3 eye = start.add(ShipLocalCollider.collide(storage, pose.toLocalAabb(upright(pose, start)), new Vec3(0.0, 0.0, -4.0), 0.0F, false).movement());
				Vec3 toHim = pose.toWorldDir(new Vec3(0.0, 0.0, 1.0));
				Vec3 aside = pose.toWorldDir(new Vec3(1.0, 0.0, 0.0));
				if (ROOM.contains(eye)) {
					// Sa boîte droite passe d'elle-même.
					continue;
				}
				for (double speed : new double[] {0.05, 0.25, 0.7}) {
					String where = String.format(Locale.ROOT, "axe %.1f %.1f %.1f, %d°, à %.0f m/s", axis[0], axis[1], axis[2], degrees, 20.0 * speed);
					Vec3 point = toHim.scale(speed);
					helper.assertTrue(!meets(storage, pose, eye, Vec3.ZERO, point, Vec3.ZERO), "avalé immobile, " + where);
					helper.assertTrue(!meets(storage, pose, eye, point.scale(0.5), point, Vec3.ZERO), "avalé en freinant, " + where);
					helper.assertTrue(!meets(storage, pose, eye, point.scale(0.5).add(aside.scale(0.2)), point, aside), "avalé en poussant de côté, " + where);
					helper.assertTrue(meets(storage, pose, eye, point.scale(0.5), point, toHim.scale(-1.0)), "bloqué, touches vers l'ouverture, " + where);
					helper.assertTrue(meets(storage, pose, eye, toHim.scale(-speed - 0.05), point, Vec3.ZERO), "bloqué, lancé vers l'ouverture, " + where);
				}
			}
		}
		helper.succeed();
	}

	private static boolean meets(ShipBlockStorage storage, ShipTransform pose, Vec3 eye, Vec3 velocity, Vec3 point, Vec3 keys) {
		return FlightBoarding.opens(storage, null, ROOM, pose, upright(pose, eye), body(eye), velocity, point, keys);
	}

	private static ShipTransform pose(Quaterniond rotation) {
		return new ShipTransform(new Vector3d(100.0, 80.0, -50.0), rotation, new Vector3d(4.5, 3.0, 3.0));
	}

	/** Corps d'un joueur droit dans le vaisseau, l'œil en {@code eye}. */
	private static AABB body(Vec3 eye) {
		return AttachFrames.box(0.6F, 1.8F, eye.subtract(0.0, EYE_HEIGHT, 0.0));
	}

	/** Boîte droite dans le monde d'un joueur dont l'œil est en {@code eye} (repère du vaisseau). */
	private static AABB upright(ShipTransform pose, Vec3 eye) {
		return AttachFrames.box(0.6F, 1.8F, pose.toWorld(eye).subtract(0.0, EYE_HEIGHT, 0.0));
	}
}
