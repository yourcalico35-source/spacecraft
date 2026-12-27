package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.HullPath;
import com.spacecraft.ship.attach.SafeArrival;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntConsumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import org.joml.Vector3d;

/**
 * Joueur coincé sous une coque, armes coupées (docs/SUFFOCATION_DESIGN.md, {@code UnarmedCrush}) : sur un serveur multijoueur, la coque d'un
 * vaisseau dont le responsable n'est pas de son équipage ne l'étouffe pas, et le serveur le pose à côté au bout de trois secondes, de son
 * côté, sans lui faire traverser ni mur ni autre vaisseau. Sa coque, celle d'un allié, une épave, le solo et les armes actives l'étouffent
 * comme avant.
 */
public class UnarmedCrushGameTests {
	private static final String UNARMED = "spacecraft-test:crush_unarmed";
	private static final String ARMED = "spacecraft-test:crush_armed";
	private static final String SOLO = "spacecraft-test:crush_solo";
	/** Coin du vaisseau posé (5 × 2 × 5, de 4 à 9 en x et en z) et joueur dessous, près du bord x = 9, puis du bord z = 9. */
	private static final BlockPos HULL = new BlockPos(4, 4, 4);
	private static final Vec3 UNDER = new Vec3(8.4, 1.0, 7.5);
	private static final double EDGE = 9.0;
	/** Bateau au milieu : trop large pour être poussé dehors. */
	private static final Vec3 SADDLE = new Vec3(6.7, 1.0, 6.5);
	/** Descente, et moment du verdict : bien après la sortie. */
	private static final double SPEED = -4.0;
	private static final int VERDICT = 130;

	/** À qui est le vaisseau qui se pose, vu du joueur. */
	private enum Owner {
		STRANGER, OWN, ALLY, NOBODY
	}

	private static final class Scene {
		final GameTestHelper helper;
		final Probe player;
		final ShipEntity hull;
		/** Dessous de la coque une fois posée, relatif à la zone de test. */
		double floor = 1.0;
		boolean landed;
		/** Premier tick où il était coincé, et tick de sa sortie (−1 : pas encore). */
		int pinnedAt = -1;
		int outAt = -1;
		int tick;

		Scene(GameTestHelper helper, Probe player, ShipEntity hull) {
			this.helper = helper;
			this.player = player;
			this.hull = hull;
		}

		ServerShipAttachments.Session session() {
			return ServerShipAttachments.session(player);
		}

		Vec3 place() {
			return player.position().subtract(helper.absoluteVec(Vec3.ZERO));
		}

		void tick() {
			tick++;
			if (!landed && !hull.isRemoved()) {
				double bottom = hull.getTransform().toWorld(Vec3.ZERO).y;
				double ground = helper.absoluteVec(new Vec3(0.0, floor, 0.0)).y;
				if (bottom <= ground + 0.2 + 1.0E-6) {
					hull.setVelocity(new Vector3d());
					hull.setPose(new Vector3d(hull.getTransform().position()).add(0.0, ground - bottom, 0.0), hull.getTransform().rotation());
					hull.setParked(true);
					landed = true;
				}
			}
			HullGuardGameTests.acceptTeleport(player);
			if (pinnedAt < 0 && session().sparedCrushTicks + session().hullCrushTicks > 0) {
				pinnedAt = tick;
			}
			if (outAt < 0 && session().arrivalRescues > 0) {
				outAt = tick;
			}
		}

		String state() {
			return String.format(Locale.ROOT, "vie %.1f, épargné %d ticks, écrasé %d ticks, coincé au tick %d, sorti au tick %d, en %s, %d responsable(s) cherché(s)",
				player.getHealth(), session().sparedCrushTicks, session().hullCrushTicks, pinnedAt, outAt, place(), session().crushVerdictCount);
		}

		boolean free() {
			for (ShipEntity ship : ShipManager.get(player.level()).intersecting(player.getBoundingBox())) {
				if (HullPath.overlaps(ship.getStorage(), ship.getTransform(), player.getBoundingBox(), AttachSettings.contactSlack)) {
					return false;
				}
			}
			return helper.getLevel().noBlockCollision(null, player.getBoundingBox().deflate(1.0E-4));
		}

		void assertUnhurt(String label) {
			helper.assertTrue(pinnedAt > 0 && session().sparedCrushTicks > 0, label + " : montage, jamais coincé ; " + state());
			helper.assertTrue(player.isAlive() && player.getHealth() >= player.getMaxHealth() && session().hullCrushTicks == 0,
				label + " : blessé ; " + state());
		}

		/** Sans blessure, puis à côté de la coque après trois secondes, à pied, libre. */
		void assertReleased(String label) {
			assertUnhurt(label);
			SpaceCraft.LOGGER.info("[Écrasement] {} : {}", label, state());
			helper.assertTrue(outAt - pinnedAt >= 55 && outAt - pinnedAt <= 90, label + " : pas sorti à temps ; " + state());
			helper.assertTrue(!ShipAttachable.isAttached(player) && !player.isPassenger() && free(), label + " : pas dehors ; " + state());
			Vec3 at = place();
			helper.assertTrue(at.x > 9.2 || at.x < 3.8 || at.z > 9.2 || at.z < 3.8, label + " : encore sous la coque ; " + state());
			helper.assertTrue(session().crushVerdictCount <= session().sparedCrushTicks / 20 + 2, label + " : responsable cherché trop souvent ; " + state());
		}

		/** Toujours coincé à sa place, sans blessure. */
		void assertHeld(String label) {
			assertUnhurt(label);
			helper.assertTrue(session().arrivalRescues == 0 && player.position().distanceTo(helper.absoluteVec(UNDER)) < 0.2, label + " : a bougé ; " + state());
		}

		void assertCrushed(String label) {
			helper.assertTrue(landed && session().hullCrushTicks > 0 && player.getHealth() < player.getMaxHealth(), label + " : pas écrasé ; " + state());
			helper.assertTrue(session().arrivalRescues == 0 && session().sparedCrushTicks == 0 && player.position().distanceTo(helper.absoluteVec(UNDER)) < 0.2,
				label + " : épargné ou déplacé ; " + state());
		}
	}

	private static ShipEntity ship(GameTestHelper helper, BlockPos size, BlockPos origin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, size, TopologyTests.armor());
		return kept(helper, TopologyTests.spawn(helper, storage, origin));
	}

	private static ShipEntity kept(GameTestHelper helper, ShipEntity ship) {
		TestCleanups.always(helper, () -> {
			if (!ship.isRemoved()) {
				ship.discard();
			}
		});
		return ship;
	}

	private static void ground(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(15, 0, 15))) {
			helper.setBlock(pos, Blocks.STONE);
		}
	}

	private static Probe victim(GameTestHelper helper, Vec3 at) {
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, BlockPos.containing(at), TestPlayers.uniqueName("dessous"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		Vec3 world = helper.absoluteVec(at);
		player.connection.teleport(world.x, world.y, world.z, 0.0F, 0.0F);
		ShipAttachGameTests.acceptTeleport(player);
		return player;
	}

	private static void own(GameTestHelper helper, ShipEntity ship, Probe player, Owner owner) {
		if (owner == Owner.OWN) {
			ship.setOwner(player.getUUID(), player.getScoreboardName());
		} else if (owner != Owner.NOBODY) {
			String name = TestPlayers.uniqueName("autre");
			ship.setOwner(UUID.randomUUID(), name);
			if (owner == Owner.ALLY) {
				PlayerTeam team = helper.getLevel().getScoreboard().addPlayerTeam(TestPlayers.uniqueName("eq"));
				helper.getLevel().getScoreboard().addPlayerToTeam(name, team);
				helper.getLevel().getScoreboard().addPlayerToTeam(player.getScoreboardName(), team);
				TestCleanups.always(helper, () -> helper.getLevel().getScoreboard().removePlayerTeam(team));
			}
		}
	}

	/** Sol plat, joueur en {@code at}, vaisseau de {@code owner} au-dessus ; il descend dès que l'arrivée du joueur est oubliée. */
	private static Scene scene(GameTestHelper helper, Owner owner, Vec3 at) {
		ground(helper);
		Probe player = victim(helper, at);
		ShipEntity hull = ship(helper, new BlockPos(4, 1, 4), HULL);
		own(helper, hull, player, owner);
		return drive(new Scene(helper, player, hull));
	}

	private static Scene drive(Scene scene) {
		scene.helper.onEachTick(scene::tick);
		scene.helper.runAfterDelay(10, () -> scene.hull.setVelocity(new Vector3d(0.0, SPEED, 0.0)));
		return scene;
	}

	private static void verdict(Scene scene, int tick, Runnable check) {
		scene.helper.runAfterDelay(tick, () -> {
			check.run();
			scene.helper.succeed();
		});
	}

	/** Mur de {@code block} de {@code from} à {@code to}. */
	private static void wall(GameTestHelper helper, BlockPos from, BlockPos to, Block block) {
		for (BlockPos pos : BlockPos.betweenClosed(from, to)) {
			helper.setBlock(pos.immutable(), block);
		}
	}

	// --- Qui est épargné ----------------------------------------------------------------------------------------------

	private static void crushed(GameTestHelper helper, Owner owner) {
		Scene scene = scene(helper, owner, UNDER);
		verdict(scene, 60, () -> scene.assertCrushed("coque " + owner));
	}

	/** Un inconnu se pose sur lui : aucun dégât, puis dehors, du côté où il était. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void aStrangersHullPinsWithoutHurting(GameTestHelper helper) {
		Scene scene = scene(helper, Owner.STRANGER, UNDER);
		verdict(scene, VERDICT, () -> {
			scene.assertReleased("inconnu");
			helper.assertTrue(scene.place().x > EDGE, "pas du côté le plus proche ; " + scene.state());
		});
	}

	@GameTest(environment = ARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 100)
	public void armedAStrangersHullStillCrushes(GameTestHelper helper) {
		crushed(helper, Owner.STRANGER);
	}

	@GameTest(environment = SOLO, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 100)
	public void singleplayerAStrangersHullStillCrushes(GameTestHelper helper) {
		crushed(helper, Owner.STRANGER);
	}

	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 100)
	public void yourOwnHullStillCrushes(GameTestHelper helper) {
		crushed(helper, Owner.OWN);
	}

	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 100)
	public void anAllysHullStillCrushes(GameTestHelper helper) {
		crushed(helper, Owner.ALLY);
	}

	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 100)
	public void aWreckStillCrushes(GameTestHelper helper) {
		crushed(helper, Owner.NOBODY);
	}

	/** Debout sur son pont, non attaché, un inconnu se pose sur lui : épargné, reposé sur son pont à côté de l'autre coque. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void betweenHisDeckAndAStrangersHull(GameTestHelper helper) {
		ground(helper);
		Probe player = victim(helper, UNDER.add(0.0, 1.0, 0.0));
		ShipEntity deck = ship(helper, new BlockPos(11, 0, 11), new BlockPos(2, 1, 2));
		own(helper, deck, player, Owner.OWN);
		deck.setParked(true);
		ShipEntity hull = ship(helper, new BlockPos(4, 1, 4), HULL.above());
		own(helper, hull, player, Owner.STRANGER);
		Scene scene = drive(new Scene(helper, player, hull));
		scene.floor = 2.0;
		verdict(scene, VERDICT, () -> {
			scene.assertReleased("entre deux coques");
			helper.assertTrue(Math.abs(scene.place().y - 2.0) < 0.1, "plus sur son pont ; " + scene.state());
		});
	}

	/** Son pont monte et le serre sous la coque immobile d'un inconnu : c'est sa coque qui le recoupe, l'autre lui ferme la sortie. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 100)
	public void liftedByHisDeckAgainstAStrangersHull(GameTestHelper helper) {
		lifted(helper, Owner.STRANGER);
	}

	/** Les deux coques sont à lui : il est écrasé entre elles comme avant. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 100)
	public void liftedByHisDeckAgainstHisOwnHull(GameTestHelper helper) {
		lifted(helper, Owner.OWN);
	}

	private static void lifted(GameTestHelper helper, Owner above) {
		ground(helper);
		Probe player = victim(helper, UNDER.add(0.0, 1.0, 0.0));
		ShipEntity roof = ship(helper, new BlockPos(4, 1, 4), HULL);
		own(helper, roof, player, above);
		roof.setParked(true);
		ShipEntity deck = ship(helper, new BlockPos(11, 0, 11), new BlockPos(2, 1, 2));
		own(helper, deck, player, Owner.OWN);
		Scene scene = new Scene(helper, player, deck);
		scene.landed = true;
		helper.onEachTick(() -> {
			scene.tick();
			if (deck.getTransform().toWorld(Vec3.ZERO).y >= helper.absoluteVec(new Vec3(0.0, 1.6, 0.0)).y) {
				deck.setVelocity(new Vector3d());
			}
		});
		helper.runAfterDelay(10, () -> {
			// Son arrivée (montage) oubliée : sinon le serveur le replacerait sur son pont sans qu'aucune coque l'ait écrasé.
			SafeArrival.forget(player);
			deck.setVelocity(new Vector3d(0.0, 2.0, 0.0));
		});
		verdict(scene, 50, () -> {
			if (above == Owner.STRANGER) {
				scene.assertUnhurt("sous la coque d'un inconnu");
			} else {
				helper.assertTrue(scene.session().hullCrushTicks > 0 && scene.session().sparedCrushTicks == 0
					&& player.getHealth() < player.getMaxHealth(), "sous sa coque : pas écrasé ; " + scene.state());
			}
		});
	}

	/** Un inconnu gare son vaisseau à la place où il s'est déconnecté : la coque n'est pas arrivée sur lui, il est posé à côté quand même. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 200)
	public void aStrangersShipParkedWhereHeLeft(GameTestHelper helper) {
		ground(helper);
		Vec3 left = new Vec3(9.5, 1.0, 7.5);
		Probe leaving = victim(helper, left);
		Scene[] scene = {null};
		helper.runAfterDelay(5, () -> TestPlayers.disconnect(helper, leaving));
		helper.runAfterDelay(10, () -> {
			ShipEntity hull = ship(helper, new BlockPos(8, 1, 8), new BlockPos(3, 1, 3));
			own(helper, hull, leaving, Owner.STRANGER);
			hull.setParked(true);
		});
		helper.runAfterDelay(40, () -> {
			Probe back = TestPlayers.reconnect(helper, leaving, BlockPos.containing(left));
			TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, back));
			scene[0] = new Scene(helper, back, ship(helper, BlockPos.ZERO, new BlockPos(1, 6, 1)));
			scene[0].landed = true;
		});
		helper.onEachTick(() -> {
			if (scene[0] != null) {
				scene[0].tick();
			}
		});
		helper.runAfterDelay(160, () -> {
			Scene back = scene[0];
			helper.assertTrue(back.player.getHealth() >= back.player.getMaxHealth() && back.session().hullCrushTicks == 0, "blessé ; " + back.state());
			helper.assertTrue(back.free() && back.outAt > 0 && back.place().x > 12.0, "resté sous la coque ; " + back.state());
			helper.succeed();
		});
	}

	/** Cavalier dont la monture est coincée : épargné, puis posé dehors à pied. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void aRiderIsSparedToo(GameTestHelper helper) {
		Scene scene = scene(helper, Owner.STRANGER, SADDLE);
		mount(helper, scene);
		verdict(scene, VERDICT, () -> scene.assertReleased("cavalier"));
	}

	@GameTest(environment = ARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 100)
	public void armedARiderIsStillCrushed(GameTestHelper helper) {
		Scene scene = scene(helper, Owner.STRANGER, SADDLE);
		mount(helper, scene);
		verdict(scene, 60, () -> helper.assertTrue(scene.session().hullCrushTicks > 0 && scene.player.getHealth() < scene.player.getMaxHealth()
			&& scene.player.isPassenger(), "cavalier pas écrasé ; " + scene.state()));
	}

	/** Il descend de sa monture sous sa propre coque : cette petite téléportation ne le sort pas de l'écrasement. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void dismountingUnderYourOwnHullStillCrushes(GameTestHelper helper) {
		Scene scene = scene(helper, Owner.OWN, SADDLE);
		mount(helper, scene);
		int[] crushed = {0};
		helper.runAfterDelay(50, () -> {
			crushed[0] = scene.session().hullCrushTicks;
			helper.assertTrue(crushed[0] > 0 && scene.player.isPassenger(), "montage : cavalier pas écrasé ; " + scene.state());
			scene.player.stopRiding();
		});
		verdict(scene, 90, () -> helper.assertTrue(scene.session().hullCrushTicks > crushed[0] + 20 && scene.session().arrivalRescues == 0
			&& !ShipAttachable.isAttached(scene.player), "descendu : plus écrasé ; " + scene.state()));
	}

	/** Endormi dans son lit sous la coque d'un inconnu : il n'est ni blessé ni déplacé dans son sommeil ; réveillé, il est posé dehors. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 220)
	public void aSleeperIsNotMovedInHisSleep(GameTestHelper helper) {
		Scene scene = scene(helper, Owner.STRANGER, UNDER);
		scene.floor = 1.6;
		BlockPos head = new BlockPos(7, 1, 7);
		helper.setBlock(head.south(), Blocks.BED.pick(DyeColor.RED).defaultBlockState().setValue(BedBlock.PART, BedPart.FOOT));
		helper.setBlock(head, Blocks.BED.pick(DyeColor.RED).defaultBlockState().setValue(BedBlock.PART, BedPart.HEAD));
		Vec3[] asleep = {Vec3.ZERO};
		helper.runAfterDelay(5, () -> {
			scene.player.soundAsleep = true;
			scene.player.startSleeping(helper.absolutePos(head));
			asleep[0] = scene.player.position();
		});
		helper.runAfterDelay(VERDICT, () -> {
			scene.assertUnhurt("endormi");
			helper.assertTrue(scene.player.isSleeping() && scene.session().arrivalRescues == 0 && scene.player.position().distanceTo(asleep[0]) < 0.05,
				"déplacé dans son sommeil ; " + scene.state());
			scene.player.soundAsleep = false;
			scene.player.stopSleepInBed(true, true);
		});
		verdict(scene, VERDICT + 80, () -> {
			scene.assertUnhurt("réveillé");
			helper.assertTrue(scene.free() && !scene.player.isSleeping() && !ShipAttachable.isAttached(scene.player), "réveillé, resté coincé ; " + scene.state());
		});
	}

	private static void mount(GameTestHelper helper, Scene scene) {
		Boat boat = EntityTypes.OAK_BOAT.create(helper.getLevel(), EntitySpawnReason.TRIGGERED);
		helper.assertTrue(boat != null, "montage : bateau");
		mount(helper, scene, boat);
	}

	private static void mount(GameTestHelper helper, Scene scene, Entity mount) {
		Vec3 at = scene.player.position();
		mount.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		helper.getLevel().addFreshEntity(mount);
		TestCleanups.always(helper, mount::discard);
		helper.assertTrue(scene.player.startRiding(mount, true, false), "montage : en selle");
	}

	// --- Téléporté sous la coque qui l'écrase déjà ---------------------------------------------------------------------

	/** Grande coque de 14 blocs de côté : en son milieu, posée au sol, aucune sortie. */
	private static Scene bigHull(GameTestHelper helper, Owner owner, Vec3 at) {
		ground(helper);
		Probe player = victim(helper, at);
		ShipEntity hull = ship(helper, new BlockPos(13, 1, 13), new BlockPos(1, 4, 1));
		own(helper, hull, player, owner);
		return drive(new Scene(helper, player, hull));
	}

	private static void chorus(Scene scene, Vec3 to) {
		Vec3 at = scene.helper.absoluteVec(to);
		scene.helper.assertTrue(scene.player.randomTeleport(at.x, at.y, at.z, true), "montage : fruit de chorus refusé ; " + scene.state());
	}

	private static void pearl(Scene scene, Vec3 to) {
		scene.player.teleport(new TeleportTransition(scene.helper.getLevel(), scene.helper.absoluteVec(to), Vec3.ZERO, 0.0F, 0.0F,
			TeleportTransition.DO_NOTHING));
	}

	/** Ticks coincé avant le saut : la coque à peine posée, puis immobile depuis plus longtemps que tout retard d'un client. */
	private static final int JUST_LANDED = 10;
	private static final int LONG_LANDED = 55;

	/** Coincé depuis {@code since} ticks : {@code jump}, puis {@code check} (ticks d'écrasement depuis) après {@code ticks}. */
	private static void whilePinned(Scene scene, int since, Runnable jump, int ticks, IntConsumer check) {
		int[] at = {-1, 0};
		scene.helper.runAfterDelay(65 + since, () -> scene.helper.assertTrue(at[0] >= 0, "montage : jamais coincé, posée " + scene.landed + " ; "
			+ scene.state()));
		scene.helper.onEachTick(() -> {
			if (at[0] < 0 && scene.landed && scene.session().hullCrushTicks + scene.session().sparedCrushTicks >= since) {
				at[0] = 0;
				at[1] = scene.session().hullCrushTicks;
				jump.run();
			} else if (at[0] >= 0 && ++at[0] == ticks) {
				check.accept(scene.session().hullCrushTicks - at[1]);
				scene.helper.succeed();
			}
		});
	}

	/** Toujours écrasé là où il est retombé : épargné quelques ticks au plus, le temps de chercher une place. */
	private static void stillCrushed(Scene scene, int since, Runnable jump, Vec3 to, String label) {
		whilePinned(scene, since, jump, 40, crushed -> {
			SpaceCraft.LOGGER.info("[Écrasement] {} : écrasé {} ticks sur 40 depuis ; {}", label, crushed, scene.state());
			scene.helper.assertTrue(crushed >= 33, label + " : plus écrasé (" + crushed + " ticks sur 40) ; " + scene.state());
			scene.helper.assertTrue(scene.session().arrivalRescues == 0 && !ShipAttachable.isAttached(scene.player)
				&& scene.player.position().distanceTo(scene.helper.absoluteVec(to)) < 0.3, label + " : déplacé ; " + scene.state());
		});
	}

	/** Un fruit de chorus à plus de trois blocs, sous la même coque : il retombe dedans, elle l'écrase toujours. */
	@GameTest(environment = ARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void armedAChorusUnderTheSameHullStillCrushes(GameTestHelper helper) {
		Scene scene = bigHull(helper, Owner.STRANGER, new Vec3(3.5, 1.0, 8.0));
		Vec3 to = new Vec3(8.5, 1.0, 8.0);
		stillCrushed(scene, LONG_LANDED, () -> chorus(scene, to), to, "chorus au milieu");
	}

	@GameTest(environment = ARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void armedAPearlUnderTheSameHullStillCrushes(GameTestHelper helper) {
		Scene scene = bigHull(helper, Owner.STRANGER, new Vec3(3.5, 1.0, 8.0));
		Vec3 to = new Vec3(8.5, 1.0, 8.0);
		stillCrushed(scene, JUST_LANDED, () -> pearl(scene, to), to, "perle au milieu");
	}

	/** À pied par un fruit de chorus, il était en selle : la coque écrasait sa monture. */
	@GameTest(environment = ARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void armedARidersChorusUnderTheSameHullStillCrushes(GameTestHelper helper) {
		Scene scene = bigHull(helper, Owner.STRANGER, new Vec3(4.0, 1.0, 8.0));
		mount(helper, scene);
		Vec3 to = new Vec3(9.0, 1.0, 8.0);
		stillCrushed(scene, LONG_LANDED, () -> {
			helper.assertTrue(scene.player.isPassenger(), "montage : en selle ; " + scene.state());
			scene.player.stopRiding();
			chorus(scene, to);
		}, to, "cavalier, chorus au milieu");
	}

	/** Un fruit de chorus d'un bloc : pas même une recherche, chez un inconnu. */
	@GameTest(environment = ARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void armedAShortChorusUnderAStrangersHullStillCrushes(GameTestHelper helper) {
		Scene scene = bigHull(helper, Owner.STRANGER, new Vec3(14.5, 1.0, 7.0));
		Vec3 to = new Vec3(14.5, 1.0, 8.0);
		stillCrushed(scene, JUST_LANDED, () -> chorus(scene, to), to, "chorus d'un bloc");
	}

	/** Retombé près d'un bord libre : une vraie place existe, il y est posé. */
	@GameTest(environment = ARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void armedAChorusNearTheEdgeIsPutOutside(GameTestHelper helper) {
		Scene scene = bigHull(helper, Owner.STRANGER, new Vec3(8.5, 1.0, 8.0));
		whilePinned(scene, JUST_LANDED, () -> chorus(scene, new Vec3(14.5, 1.0, 8.0)), 40, crushed -> {
			SpaceCraft.LOGGER.info("[Écrasement] chorus près du bord : écrasé {} ticks sur 40 depuis ; {}", crushed, scene.state());
			helper.assertTrue(scene.session().arrivalRescues == 1 && scene.free() && !ShipAttachable.isAttached(scene.player) && scene.place().x > 15.0,
				"pas posé dehors ; " + scene.state());
			helper.assertTrue(crushed <= 10, "écrasé " + crushed + " ticks avant de sortir ; " + scene.state());
		});
	}

	/** Armes coupées, le même fruit de chorus au milieu : jamais blessé, puis posé au bord. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 200)
	public void aChorusUnderAStrangersHullStaysUnhurt(GameTestHelper helper) {
		Scene scene = bigHull(helper, Owner.STRANGER, new Vec3(3.5, 1.0, 8.0));
		whilePinned(scene, JUST_LANDED, () -> chorus(scene, new Vec3(9.0, 1.0, 8.0)), 100, crushed -> {
			scene.assertUnhurt("chorus, armes coupées");
			helper.assertTrue(scene.session().arrivalRescues == 1 && scene.free() && !ShipAttachable.isAttached(scene.player), "pas posé dehors ; " + scene.state());
		});
	}

	/** Descendu de sa monture sous une coque posée depuis longtemps, armes actives : elle l'écrase toujours, celle d'un inconnu ou la sienne. */
	@GameTest(environment = ARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void armedDismountingUnderAStrangersHullStillCrushes(GameTestHelper helper) {
		dismounting(helper, Owner.STRANGER, false);
	}

	@GameTest(environment = ARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void armedDismountingUnderYourOwnHullStillCrushes(GameTestHelper helper) {
		dismounting(helper, Owner.OWN, false);
	}

	/** D'un cheval, la descente est de plus d'un demi-bloc : ce n'est pas un retour à bord. */
	@GameTest(environment = ARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void armedDismountingAHorseUnderYourOwnHullStillCrushes(GameTestHelper helper) {
		dismounting(helper, Owner.OWN, true);
	}

	private static void dismounting(GameTestHelper helper, Owner owner, boolean horse) {
		Scene scene = bigHull(helper, owner, new Vec3(8.0, 1.0, 8.0));
		if (horse) {
			Mob mount = EntityTypes.HORSE.create(helper.getLevel(), EntitySpawnReason.TRIGGERED);
			helper.assertTrue(mount != null, "montage : cheval");
			mount.setNoAi(true);
			mount.setInvulnerable(true);
			mount(helper, scene, mount);
			helper.assertTrue(scene.player.getY() - mount.getY() > 0.6, "montage : assis trop bas ; " + scene.state());
		} else {
			mount(helper, scene);
		}
		whilePinned(scene, LONG_LANDED, () -> scene.player.stopRiding(), 40, crushed -> {
			SpaceCraft.LOGGER.info("[Écrasement] descendu{}, coque {} : écrasé {} ticks sur 40 depuis ; {}", horse ? " de cheval" : "", owner, crushed,
				scene.state());
			helper.assertTrue(crushed >= 33 && scene.session().arrivalRescues == 0 && !scene.player.isPassenger() && !ShipAttachable.isAttached(scene.player),
				"descendu : plus écrasé (" + crushed + " ticks sur 40) ; " + scene.state());
		});
	}

	/** Écrasé en selle sous son petit vaisseau, un {@code /home} sur son pont, deux blocs plus haut (5 cm trop bas), l'en sort. */
	@GameTest(environment = ARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void aRidersHomeAboardHisShipGetsHimOut(GameTestHelper helper) {
		Scene scene = scene(helper, Owner.OWN, SADDLE);
		mount(helper, scene);
		whilePinned(scene, LONG_LANDED, () -> {
			helper.assertTrue(scene.player.isPassenger(), "montage : en selle ; " + scene.state());
			Vec3 to = helper.absoluteVec(SADDLE.add(0.0, 1.95, 0.0));
			scene.player.teleportTo(helper.getLevel(), to.x, to.y, to.z, Set.of(), 0.0F, 0.0F, false);
		}, 40, crushed -> {
			SpaceCraft.LOGGER.info("[Écrasement] cavalier, /home sur son pont : écrasé {} ticks sur 40 depuis ; {}", crushed, scene.state());
			helper.assertTrue(crushed == 0 && scene.session().arrivalRescues == 1 && scene.place().y >= 3.0 - 1.0E-4, "encore écrasé ; " + scene.state());
		});
	}

	// --- Où il est posé -----------------------------------------------------------------------------------------------

	/** Mur du monde au ras de la coque, de son côté : il ressort par un autre côté, jamais derrière le mur. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void neverThroughAWallOfTheWorld(GameTestHelper helper) {
		Scene scene = scene(helper, Owner.STRANGER, UNDER);
		wall(helper, new BlockPos(9, 1, 0), new BlockPos(9, 4, 15), Blocks.STONE);
		helper.onEachTick(() -> helper.assertTrue(scene.place().x < EDGE, "passé derrière le mur ; " + scene.state()));
		verdict(scene, VERDICT, () -> scene.assertReleased("contre un mur"));
	}

	/** La coque d'un tiers à la place du mur. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void neverThroughAnotherShip(GameTestHelper helper) {
		Scene scene = scene(helper, Owner.STRANGER, UNDER);
		ShipEntity base = ship(helper, new BlockPos(0, 3, 15), new BlockPos(9, 1, 0));
		own(helper, base, scene.player, Owner.STRANGER);
		base.setParked(true);
		helper.onEachTick(() -> helper.assertTrue(scene.place().x < EDGE, "passé derrière l'autre vaisseau ; " + scene.state()));
		verdict(scene, VERDICT, () -> scene.assertReleased("contre un autre vaisseau"));
	}

	/**
	 * Ses côtés murés, les côtés opposés libres : il ne ressort pas de l'autre côté de la coque, il reste sans dégâts ; le mur ouvert, il
	 * est posé dehors à la recherche suivante.
	 */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 220)
	public void withoutAFreeSideHeWaitsUnhurt(GameTestHelper helper) {
		Scene scene = scene(helper, Owner.STRANGER, UNDER);
		wall(helper, new BlockPos(9, 1, 0), new BlockPos(9, 4, 9), Blocks.STONE);
		wall(helper, new BlockPos(0, 1, 9), new BlockPos(9, 4, 9), Blocks.STONE);
		helper.runAfterDelay(VERDICT, () -> {
			scene.assertHeld("sans place");
			wall(helper, new BlockPos(9, 1, 6), new BlockPos(9, 2, 8), Blocks.AIR);
		});
		verdict(scene, VERDICT + 40, () -> {
			scene.assertUnhurt("mur ouvert");
			helper.assertTrue(scene.outAt > VERDICT && scene.free() && scene.place().x > EDGE, "mur ouvert, pas sorti ; " + scene.state());
		});
	}

	/** Une marche d'un bloc n'est pas un mur : il passe dessus, comme il l'aurait sautée. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void aStepIsNotAWall(GameTestHelper helper) {
		Scene scene = scene(helper, Owner.STRANGER, UNDER);
		wall(helper, new BlockPos(9, 1, 0), new BlockPos(15, 1, 15), Blocks.STONE);
		verdict(scene, VERDICT, () -> {
			scene.assertReleased("marche");
			helper.assertTrue(scene.place().x > EDGE && scene.place().y > 1.9, "pas sur la marche ; " + scene.state());
		});
	}

	/** De la lave au bord le plus proche, le vide au suivant : ni l'une ni l'autre. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void neverIntoLava(GameTestHelper helper) {
		Scene scene = scene(helper, Owner.STRANGER, UNDER);
		wall(helper, new BlockPos(9, 0, 1), new BlockPos(11, 0, 14), Blocks.LAVA);
		verdict(scene, VERDICT, () -> {
			scene.assertReleased("lave");
			helper.assertTrue(scene.place().x < EDGE, "posé dans la lave ; " + scene.state());
		});
	}
}
