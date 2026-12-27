package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.impact.ImpactModel;
import com.spacecraft.survival.impact.PlayerImpacts;
import java.util.function.IntConsumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Place tenue d'un joueur à bord (docs/TRAVERSEE_DESIGN.md) : un vaisseau l'amène contre le mur d'une base, le mur l'y retient, et ses pieds
 * annoncés, ceux de son dernier pas, continuent avec le vaisseau jusque dans la base. Rien de ce qui change alors sa place (désassemblage,
 * fusion, scission, transfert, correction, téléportation du vaisseau) ne doit le poser à ces pieds-là. Un second joueur, honnête, qui voit le
 * vaisseau en retard, n'est ni renvoyé ni détaché à tort.
 *
 * <p>Même règle pour un pas accepté que la fin du tick n'a pas encore jugé contre les autres vaisseaux : rien, dans ce tick, n'en part.
 */
public class HeldPlaceGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;
	private static final String ZERO_G = "spacecraft-test:impact_zero_g";
	private static final String PVP_OFF = "spacecraft-test:impact_pvp_off";
	/** Face ouest du mur (relatif), et bloc de départ du vaisseau : le joueur, devant la proue, est à 2,2 blocs du mur. */
	private static final int WALL = 12;
	private static final BlockPos ORIGIN = new BlockPos(3, 2, 5);
	/** Pieds locaux devant la proue. */
	private static final double FRONT = 6.5;
	/** Avance du vaisseau par tick (blocs), et ticks d'avance : le mur touché au huitième, les pieds annoncés derrière lui au quatorzième. */
	private static final double ADVANCE = 0.3;
	private static final int TICKS = 14;
	private static final BlockPos STERN = new BlockPos(-1, 0, 2);
	private static final BlockState PANE = Blocks.GLASS_PANE.defaultBlockState().setValue(CrossCollisionBlock.EAST, true)
		.setValue(CrossCollisionBlock.WEST, true);

	// --- Mise en place ---------------------------------------------------------------------------

	/** Mur de {@code thickness} blocs, au-dessus du pont : le vaisseau passe dessous, pas le joueur. */
	private static void wall(GameTestHelper helper, int thickness) {
		for (BlockPos pos : BlockPos.betweenClosed(WALL, 4, 3, WALL + thickness - 1, 5, 12)) {
			helper.setBlock(pos, Blocks.STONE);
		}
	}

	private static ShipBlockStorage deck() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		return storage;
	}

	private static ShipEntity anchored(GameTestHelper helper, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		ship.setAnchored(true);
		return ship;
	}

	/** Joueur en survie, jetpack allumé, attaché au pont puis avancé devant la proue, aux pieds locaux ({@link #FRONT}, 1, {@code z}). */
	private static ServerPlayer front(GameTestHelper helper, ShipEntity ship, double z) {
		ServerPlayer player = aboard(helper, ship, new Vec3(1.5, 1.0, z));
		for (double x = 3.5; x < FRONT + 2.0; x += 2.0) {
			send(player, ship, new Vec3(Math.min(x, FRONT), 1.0, z));
		}
		helper.assertValueEqual(ShipAttachable.of(player).feet, new Vec3(FRONT, 1.0, z), "montage : devant la proue");
		return player;
	}

	private static ServerPlayer aboard(GameTestHelper helper, ShipEntity ship, Vec3 feet) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		SuitService.runtime(player).set(SuitState.JETPACK_ON, true);
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		claim(player, ship, feet);
		helper.assertTrue(ShipAttachable.isAttached(player), "montage : attache refusée en " + feet);
		return player;
	}

	static void send(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq(), session.serverSeq(), ship.getId(),
			ship.level().getGameTime(), feet, Vec3.ZERO, 0.0F, 0.0F, 0));
	}

	/** Il quitte le vaisseau de lui-même, aux pieds locaux {@code feet}. */
	private static void leave(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), -1,
			ship.level().getGameTime(), feet, Vec3.ZERO, 0.0F, 0.0F, 0));
	}

	private static void claim(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), ship.getId(),
			ship.level().getGameTime(), feet, Vec3.ZERO, 0.0F, 0.0F, 0));
	}

	/** Client honnête qui flotte et voit les vaisseaux {@code delay} ticks en retard. */
	private static AboardClientSim honest(GameTestHelper helper, ServerPlayer player, double delay) {
		AboardClientSim sim = new AboardClientSim(helper, player, delay);
		sim.weightless = true;
		return sim;
	}

	private static void advance(ShipEntity ship, double distance) {
		ShipTransform pose = ship.getTransform();
		ship.setPose(new Vector3d(pose.position()).add(distance, 0.0, 0.0), pose.rotation());
	}

	/**
	 * Le vaisseau avance de {@link #ADVANCE} pendant {@link #TICKS} ticks ; {@code each} à chaque tick, avant son avance. Le joueur
	 * {@code silent} fait son dernier pas, sur place, juste avant le mur ; {@code then} s'exécute alors que ses pieds annoncés sont dans la base.
	 */
	private static void push(GameTestHelper helper, ShipEntity ship, ServerPlayer silent, Runnable each, Runnable then) {
		push(helper, ship, silent, WALL + 1.0, each, then);
	}

	private static void push(GameTestHelper helper, ShipEntity ship, ServerPlayer silent, double behind, Runnable each, Runnable then) {
		Vec3 feet = ShipAttachable.of(silent).feet;
		for (int i = 1; i <= TICKS; i++) {
			int tick = i;
			helper.runAfterDelay(i, () -> {
				each.run();
				if (tick == 8) {
					send(silent, ship, feet);
				}
				advance(ship, ADVANCE);
			});
		}
		helper.runAfterDelay(TICKS + 1, () -> {
			each.run();
			assertOutside(helper, silent, "montage");
			helper.assertTrue(ShipAttachable.isAttached(silent), "montage : détaché, " + ServerShipAttachments.session(silent).lastForcedReason);
			Vec3 announced = helper.relativeVec(AttachFrames.worldPosition(ship.getTransform(), ShipAttachable.of(silent).feet, silent.getEyeHeight()));
			helper.assertTrue(announced.x - 0.3 >= behind, "montage : pieds annoncés hors de la base : " + announced);
			then.run();
		});
	}

	private static void eachTick(GameTestHelper helper, int from, int count, IntConsumer action) {
		for (int i = from; i < from + count; i++) {
			int tick = i;
			helper.runAfterDelay(i, () -> action.accept(tick));
		}
	}

	private static double east(GameTestHelper helper, ServerPlayer player) {
		return helper.relativeVec(player.position()).x + player.getBbWidth() / 2.0;
	}

	private static void assertOutside(GameTestHelper helper, ServerPlayer player, String when) {
		helper.assertTrue(east(helper, player) <= WALL + 2.0 * AttachSettings.contactSlack, when + " : joueur dans le mur ou la base, x "
			+ helper.relativeVec(player.position()).x);
	}

	/** Le joueur honnête : à bord de {@code ship}, ni corrigé ni détaché. */
	private static void assertHonest(GameTestHelper helper, ServerPlayer player, ShipEntity ship) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ShipAttachment attachment = ShipAttachable.of(player);
		helper.assertTrue(attachment != null && attachment.shipId == ship.getId(), "joueur honnête détaché : " + session.lastForcedReason);
		helper.assertValueEqual(session.forcedDetaches, 0, "détachements du joueur honnête");
		helper.assertValueEqual(session.corrections, 0, "corrections du joueur honnête");
	}

	private static void remove(GameTestHelper helper, ServerPlayer... players) {
		for (ServerPlayer player : players) {
			helper.getLevel().getServer().getPlayerList().remove(player);
		}
	}

	// --- Le vaisseau disparaît, ou change ----------------------------------------------------------

	/** Le vaisseau est désassemblé : les deux joueurs retenus restent devant le mur, celui du pont suit ses blocs. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void disassemblyLeavesTheHeldPlayerOutside(GameTestHelper helper) {
		wall(helper, 1);
		ShipEntity ship = anchored(helper, deck(), ORIGIN);
		ServerPlayer silent = front(helper, ship, 1.0);
		ServerPlayer player = front(helper, ship, 4.0);
		ServerPlayer onDeck = aboard(helper, ship, new Vec3(2.5, 1.0, 2.5));
		AboardClientSim sim = honest(helper, player, 2.0);
		push(helper, ship, silent, sim::tick, () -> {
			try {
				assertHonest(helper, player, ship);
				Vec3 before = player.position();
				ShipOperationResult result = ShipDisassembler.disassemble(ship);
				helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
				assertOutside(helper, silent, "désassemblé");
				assertOutside(helper, player, "désassemblé, joueur honnête");
				helper.assertTrue(player.position().distanceTo(before) < 0.6, "joueur honnête déplacé de " + player.position().distanceTo(before));
				Vec3 landed = helper.relativeVec(onDeck.position());
				helper.assertTrue(landed.distanceTo(new Vec3(9.5, 3.0, 7.5)) < 1.0e-6, "joueur du pont posé en " + landed);
			} finally {
				remove(helper, silent, player, onDeck);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Le vaisseau est absorbé, et recalé de 0,3 bloc vers le mur : les deux joueurs passent sur le survivant, toujours devant le mur. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void mergeLeavesTheHeldPlayerOutside(GameTestHelper helper) {
		merge(helper, true, AxisRotation.IDENTITY);
	}

	/** De même quand le survivant est tourné d'un quart de tour : la place tenue change de repère, le joueur ne bouge pas. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void aTurnedMergeLeavesTheHeldPlayerOutside(GameTestHelper helper) {
		merge(helper, true, AxisRotation.nearest(new Quaterniond().rotateY(Math.PI / 2.0)));
	}

	/** Le vaisseau en absorbe un autre, dont un bloc arrive là où sont les pieds annoncés : ils ne restent pas dedans. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void absorbedBlocksDoNotCoverTheAnnouncedFeet(GameTestHelper helper) {
		merge(helper, false, AxisRotation.IDENTITY);
	}

	/** {@code turn} : du repère de l'autre vaisseau à celui du vaisseau des joueurs. */
	private static void merge(GameTestHelper helper, boolean absorbed, AxisRotation turn) {
		wall(helper, 1);
		ShipBlockStorage storage = deck();
		storage.setBlockState(STERN, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		ShipEntity ship = anchored(helper, storage, ORIGIN);
		ShipBlockStorage dock = new ShipBlockStorage();
		AxisRotation back = turn.inverse();
		for (BlockPos pos : BlockPos.betweenClosed(-3, 0, -1, -1, 0, 1)) {
			dock.setBlockState(back.apply(pos.getX(), pos.getY(), pos.getZ()), TopologyTests.armor());
		}
		dock.setBlockState(BlockPos.ZERO, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, back.apply(Direction.EAST)));
		if (!absorbed) {
			// Potence au-dessus du mur : son montant descend sur la case (6, 1 à 5, 1) du vaisseau, celle des pieds annoncés.
			TopologyTests.box(dock, new BlockPos(-1, 1, 0), new BlockPos(-1, 5, 0), TopologyTests.armor());
			TopologyTests.box(dock, new BlockPos(0, 5, 0), new BlockPos(8, 5, 0), TopologyTests.armor());
			TopologyTests.box(dock, new BlockPos(8, 1, -1), new BlockPos(8, 5, -1), TopologyTests.armor());
		}
		ShipEntity other = anchored(helper, dock, new BlockPos(4, 24, 7));
		ShipEntity survivor = absorbed ? other : ship;
		ServerPlayer silent = front(helper, ship, 1.0);
		ServerPlayer player = front(helper, ship, 4.0);
		AboardClientSim sim = honest(helper, player, 2.0);
		push(helper, ship, silent, sim::tick, () -> {
			ShipMergeGameTests.align(ship, STERN, Direction.WEST, other, BlockPos.ZERO, turn, new Vector3d(0.3, 0.0, 0.0), 0.0);
			Vec3 position = silent.position();
			helper.assertValueEqual(absorbed ? MergeService.merge(other, BlockPos.ZERO, ship, STERN)
				: MergeService.merge(ship, STERN, other, BlockPos.ZERO), MergeService.Result.MERGED, "fusion");
			assertOutside(helper, silent, "fusionné");
			ShipAttachment attachment = ShipAttachable.of(silent);
			helper.assertTrue(attachment != null && ShipLocalCollider.isFree(survivor.getStorage(), AttachFrames.localBox(silent, attachment.feet)),
				"pieds annoncés dans un bloc du vaisseau fusionné");
			Vec3 placed = AttachFrames.worldPosition(attachment.lastPlacedPose, attachment.lastPlacedFeet, silent.getEyeHeight());
			helper.assertTrue(placed.distanceTo(position) < 1.0e-6 && silent.position().equals(position),
				"dernier placement repris en " + placed + ", joueur en " + position + " puis " + silent.position());
		});
		eachTick(helper, TICKS + 2, 10, tick -> {
			sim.tick();
			assertOutside(helper, silent, "après la fusion");
			assertOutside(helper, player, "après la fusion, joueur honnête");
			ShipAttachment attachment = ShipAttachable.of(silent);
			helper.assertTrue(attachment != null && attachment.shipId == survivor.getId(), "détaché du survivant");
			assertHonest(helper, player, survivor);
		});
		helper.runAfterDelay(TICKS + 13, () -> {
			remove(helper, silent, player);
			survivor.discard();
			helper.succeed();
		});
	}

	/** La proue se détache : les deux joueurs partent avec elle, toujours devant le mur. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void splitLeavesTheHeldPlayerOutside(GameTestHelper helper) {
		wall(helper, 1);
		// Poupe, pont d'un bloc, puis la proue et sa potence, au-dessus du mur : les pieds annoncés sont dans l'emprise de la proue.
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(-3, 0, 0), new BlockPos(1, 0, 4), TopologyTests.armor());
		BlockPos bridge = new BlockPos(2, 0, 2);
		storage.setBlockState(bridge, TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(3, 0, 0), new BlockPos(4, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(3, 1, 2), new BlockPos(3, 5, 2), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(4, 5, 2), new BlockPos(8, 5, 2), TopologyTests.armor());
		ShipEntity ship = anchored(helper, storage, ORIGIN);
		ServerPlayer silent = front(helper, ship, 1.0);
		ServerPlayer player = front(helper, ship, 4.0);
		AboardClientSim sim = honest(helper, player, 2.0);
		push(helper, ship, silent, sim::tick, () -> {
			TopologyTests.removeAndSplit(ship, bridge);
			TopologyTests.onlyChild(helper, ship).setAnchored(true);
			assertOutside(helper, silent, "scindé");
		});
		eachTick(helper, TICKS + 2, 10, tick -> {
			sim.tick();
			ShipEntity bow = TopologyTests.onlyChild(helper, ship);
			assertOutside(helper, silent, "après la scission");
			assertOutside(helper, player, "après la scission, joueur honnête");
			ShipAttachment attachment = ShipAttachable.of(silent);
			helper.assertTrue(attachment != null && attachment.shipId == bow.getId(), "détaché de la proue");
			assertHonest(helper, player, bow);
		});
		helper.runAfterDelay(TICKS + 13, () -> {
			remove(helper, silent, player);
			TopologyTests.onlyChild(helper, ship).discard();
			ship.discard();
			helper.succeed();
		});
	}

	/** Le vaisseau est téléporté d'un centième de bloc : seule l'arrivée est jugée, et ce n'est pas celle des pieds annoncés. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void teleportedShipLeavesTheHeldPlayerOutside(GameTestHelper helper) {
		wall(helper, 1);
		ShipEntity ship = anchored(helper, deck(), ORIGIN);
		ServerPlayer silent = front(helper, ship, 1.0);
		ServerPlayer leaving = front(helper, ship, 4.0);
		helper.runAfterDelay(7, () -> send(leaving, ship, new Vec3(FRONT, 1.0, 4.0)));
		push(helper, ship, silent, () -> {
		}, () -> {
			ShipTransform pose = ship.getTransform();
			ship.teleportPose(new Vector3d(pose.position()).sub(0.01, 0.0, 0.0), pose.rotation());
			leave(leaving, ship, ShipAttachable.of(leaving).feet);
			assertOutside(helper, leaving, "détaché après la téléportation");
		});
		helper.runAfterDelay(TICKS + 3, () -> {
			try {
				assertOutside(helper, silent, "vaisseau téléporté");
				helper.assertTrue(ShipAttachable.isAttached(silent), "détaché : " + ServerShipAttachments.session(silent).lastForcedReason);
			} finally {
				remove(helper, silent, leaving);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Sept ticks après leur dernier pas, pieds annoncés dans la base, pas encore ramenés : l'un part de lui-même, l'autre est détaché. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void theHeldPlayerLeavesOutside(GameTestHelper helper) {
		wall(helper, 1);
		ShipEntity ship = anchored(helper, deck(), ORIGIN);
		ServerPlayer leaving = front(helper, ship, 1.0);
		ServerPlayer forced = front(helper, ship, 4.0);
		Vec3 feet = ShipAttachable.of(leaving).feet;
		helper.runAfterDelay(8, () -> send(forced, ship, ShipAttachable.of(forced).feet));
		push(helper, ship, leaving, () -> {
		}, () -> {
			try {
				helper.assertTrue(ShipAttachable.of(leaving).feet.equals(feet) && ShipAttachable.of(forced).held, "montage : pieds déjà ramenés");
				leave(leaving, ship, feet);
				ServerShipAttachments.forceDetach(forced, ServerShipAttachments.Reason.INVALID, true);
				helper.assertFalse(ShipAttachable.isAttached(leaving) || ShipAttachable.isAttached(forced), "toujours à bord");
				assertOutside(helper, leaving, "parti de lui-même");
				assertOutside(helper, forced, "détaché");
			} finally {
				remove(helper, leaving, forced);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Un rocher sous les pieds du joueur, le vaisseau descend de deux blocs puis remonte : le client, muet, reprend de sa place d'avant, deux
	 * blocs plus bas que celle où la roche l'a tenu. Il rattrape son retard : ce n'est pas une chute.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void catchingUpAfterTheRockIsNotAFall(GameTestHelper helper) {
		helper.setBlock(new BlockPos(9, 5, 6), Blocks.STONE);
		ShipEntity ship = anchored(helper, deck(), ORIGIN.above(3));
		ServerPlayer player = front(helper, ship, 1.5);
		SuitService.runtime(player).set(SuitState.JETPACK_ON, false);
		Vec3 feet = ShipAttachable.of(player).feet;
		eachTick(helper, 1, 24, tick -> {
			ShipTransform pose = ship.getTransform();
			ship.setPose(new Vector3d(pose.position()).add(0.0, tick <= 12 ? -0.17 : 0.17, 0.0), pose.rotation());
		});
		helper.runAfterDelay(26, () -> {
			try {
				ShipAttachment attachment = ShipAttachable.of(player);
				helper.assertTrue(attachment != null && attachment.feet.y > feet.y + 1.9, "montage : pieds ramenés en "
					+ (attachment == null ? null : attachment.feet));
				send(player, ship, feet);
				helper.assertValueEqual(ShipAttachable.of(player).feet, feet, "pas de rattrapage");
				leave(player, ship, feet);
				helper.assertValueEqual(player.fallDistance, 0.0, "chute comptée");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Un pas que la fin du tick n'a pas encore jugé -----------------------------------------------

	/** Cabine posée au sud du joueur : un toit et, en z 8, une paroi {@code wall} de deux blocs de haut (null : ouverte). */
	private static ShipEntity cabin(GameTestHelper helper, @Nullable BlockState wall) {
		ShipBlockStorage storage = new ShipBlockStorage();
		if (wall != null) {
			TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 1, 0), wall);
		}
		TopologyTests.box(storage, new BlockPos(0, 2, 0), new BlockPos(4, 2, 3), TopologyTests.armor());
		return anchored(helper, storage, new BlockPos(8, 3, 8));
	}

	private static double south(GameTestHelper helper, ServerPlayer player) {
		return helper.relativeVec(player.position()).z;
	}

	/**
	 * Collé à la paroi de la cabine, que rien ne retient, le joueur fait dans un même tick un pas de {@code from} à {@code to} (z), jugé
	 * contre son vaisseau et le monde seulement, revendique la cabine à cette place, puis y avance encore. La cabine glisse le long de sa paroi
	 * à {@code speed} m/s.
	 */
	private static void stepThenBoard(GameTestHelper helper, @Nullable BlockState wall, double from, double to, double speed) {
		ShipEntity ship = anchored(helper, deck(), ORIGIN);
		ShipEntity cabin = cabin(helper, wall);
		if (speed != 0.0) {
			cabin.setAnchored(false);
			cabin.setVelocity(new Vector3d(speed, 0.0, 0.0));
		}
		ServerPlayer player = front(helper, ship, from - ORIGIN.getZ());
		helper.runAfterDelay(3, () -> {
			send(player, ship, new Vec3(FRONT, 1.0, to - ORIGIN.getZ()));
			Vec3 inside = cabin.getTransform().toLocal(helper.absoluteVec(new Vec3(ORIGIN.getX() + FRONT, 3.0, to)));
			claim(player, cabin, inside);
			send(player, cabin, inside.add(0.0, 0.0, 0.2));
		});
		helper.runAfterDelay(4, () -> {
			if (wall == null) {
				helper.assertTrue(ShipAttachable.isAttached(player) && ShipAttachable.of(player).shipId == cabin.getId(), "pas monté à la fin du tick");
				send(player, cabin, cabin.getTransform().toLocal(helper.absoluteVec(new Vec3(ORIGIN.getX() + FRONT, 3.0, to + 0.4))));
			}
		});
		helper.runAfterDelay(8, () -> {
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			ShipAttachment attachment = ShipAttachable.of(player);
			boolean boarded = attachment != null && attachment.shipId == cabin.getId();
			double z = south(helper, player);
			remove(helper, player);
			ship.discard();
			cabin.discard();
			if (wall != null) {
				helper.assertTrue(!boarded && z < 8.44, "à travers la paroi : z " + z + ", à bord de la cabine : " + boarded);
			} else {
				helper.assertTrue(boarded && Math.abs(z - to - 0.4) < 1.0e-6, "par l'ouverture : z " + z + ", à bord de la cabine : " + boarded);
				helper.assertTrue(session.corrections == 0 && session.forcedDetaches == 0 && session.rejectedClaims == 0, "corrigé " + session.corrections
					+ ", détaché " + session.forcedDetaches + ", refusé " + session.rejectedClaims);
			}
			helper.succeed();
		});
	}

	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void aStepThenAClaimDoNotCrossAPane(GameTestHelper helper) {
		stepThenBoard(helper, PANE, 8.1, 8.95, 0.0);
	}

	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void aStepThenAClaimDoNotCrossTheWallOfAMovingShip(GameTestHelper helper) {
		stepThenBoard(helper, TopologyTests.armor(), 7.69, 9.31, 2.0);
	}

	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void aStepThenAClaimGoThroughAnOpening(GameTestHelper helper) {
		stepThenBoard(helper, null, 8.1, 8.95, 0.0);
	}

	/**
	 * Le vaisseau est téléporté juste après le pas : seule l'arrivée sera jugée. Ni la fin du tick ni un départ annoncé aussitôt ne posent le
	 * joueur derrière la vitre. Un joueur qui marche sur le pont, à 300 ms, n'est pas corrigé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void aStepThenATeleportedShipDoNotCrossAPane(GameTestHelper helper) {
		ShipEntity ship = anchored(helper, deck(), ORIGIN);
		ShipEntity cabin = cabin(helper, PANE);
		ServerPlayer player = front(helper, ship, 3.1);
		ServerPlayer leaving = front(helper, ship, 3.1);
		ServerPlayer walker = aboard(helper, ship, new Vec3(0.7, 1.0, 1.0));
		AboardClientSim sim = honest(helper, walker, 6.0);
		sim.walk = new Vec3(0.2, 0.0, 0.0);
		eachTick(helper, 1, 14, tick -> {
			sim.tick();
			if (tick == 7) {
				Vec3 behind = new Vec3(FRONT, 1.0, 3.95);
				send(player, ship, behind);
				send(leaving, ship, behind);
				ShipTransform pose = ship.getTransform();
				ship.teleportPose(new Vector3d(pose.position()).add(0.01, 0.0, 0.0), pose.rotation());
				leave(leaving, ship, behind);
			}
		});
		helper.runAfterDelay(15, () -> {
			try {
				helper.assertTrue(south(helper, leaving) < 8.44, "parti de lui-même : z " + south(helper, leaving));
				helper.assertTrue(south(helper, player) < 8.44, "à bord : z " + south(helper, player));
				helper.assertTrue(ShipAttachable.isAttached(player), "détaché : " + ServerShipAttachments.session(player).lastForcedReason);
				assertHonest(helper, walker, ship);
				double walked = ShipAttachable.of(walker).feet.x - 0.7;
				helper.assertTrue(Math.abs(walked - 14 * 0.2) < 0.01, "marcheur avancé de " + walked);
			} finally {
				remove(helper, player, leaving, walker);
				ship.discard();
				cabin.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Un siège de son vaisseau, de l'autre côté d'une cloison d'un autre : hors de portée du joueur, même s'il annonce, juste avant de
	 * cliquer, des pas qui la traversent. À portée du joueur honnête dont trois pas et le clic arrivent dans le même tick.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void stepsThenASeatDoNotCrossAWall(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(11, 0, 4), TopologyTests.armor());
		BlockPos seat = new BlockPos(11, 1, 2);
		storage.setBlockState(seat, JointTests.base(ModBlocks.PASSENGER_SEAT, Direction.NORTH));
		ShipEntity ship = anchored(helper, storage, new BlockPos(1, 2, 5));
		ShipBlockStorage wall = new ShipBlockStorage();
		TopologyTests.box(wall, BlockPos.ZERO, new BlockPos(0, 3, 4), TopologyTests.armor());
		ShipEntity other = anchored(helper, wall, new BlockPos(5, 3, 5));
		ServerPlayer player = aboard(helper, ship, new Vec3(2.5, 1.0, 2.5));
		ServerPlayer near = aboard(helper, ship, new Vec3(5.35, 1.0, 1.5));
		helper.runAfterDelay(3, () -> {
			for (double x = 4.5; x < 9.0; x += 2.0) {
				send(player, ship, new Vec3(x, 1.0, 2.5));
			}
			ShipInteractPayload use = ShipInteractGameTests.action(ship, seat, Direction.WEST, ShipInteractPayload.Action.USE);
			ShipInteractionService.handle(player, use);
			boolean crossed = player.isPassenger();
			for (int step = 1; step <= 3; step++) {
				send(near, ship, new Vec3(5.35 + 0.28 * step, 1.0, 1.5));
			}
			ShipInteractionService.handle(near, use);
			boolean seated = near.getVehicle() == ship;
			near.stopRiding();
			remove(helper, player, near);
			ship.discard();
			other.discard();
			helper.assertFalse(crossed, "assis de l'autre côté de la cloison");
			helper.assertTrue(seated, "joueur honnête refusé");
			helper.succeed();
		});
	}

	// --- Le joueur change de vaisseau, ou est corrigé ----------------------------------------------

	/**
	 * Cabine posée contre un pilier de roche, sa paroi nord fermée d'une vitre ({@code closed}) ou ouverte. Le pilier retient le joueur devant
	 * la vitre ; ses pieds annoncés passent derrière le pilier, dans la cabine. Il revendique la cabine, juste de l'autre côté de la vitre.
	 */
	private static void board(GameTestHelper helper, boolean closed) {
		for (int y = 3; y <= 5; y++) {
			helper.setBlock(new BlockPos(WALL, y, 7), Blocks.STONE);
		}
		ShipEntity ship = anchored(helper, deck(), ORIGIN);
		ShipBlockStorage cabin = new ShipBlockStorage();
		if (closed) {
			TopologyTests.box(cabin, BlockPos.ZERO, new BlockPos(1, 1, 0), Blocks.GLASS_PANE.defaultBlockState()
				.setValue(CrossCollisionBlock.EAST, true).setValue(CrossCollisionBlock.WEST, true));
		}
		TopologyTests.box(cabin, new BlockPos(0, 2, 0), new BlockPos(4, 2, 2), TopologyTests.armor());
		ShipEntity other = anchored(helper, cabin, new BlockPos(9, 3, 8));
		advance(other, 0.5);
		ServerPlayer player = front(helper, ship, 2.5);
		push(helper, ship, player, WALL + 1.0, () -> {
		}, () -> {
			Vec3 inside = other.getTransform().toLocal(helper.absoluteVec(new Vec3(WALL - 0.3, 3.0, 8.95)));
			claim(player, other, inside);
			ShipAttachment attachment = ShipAttachable.of(player);
			boolean boarded = attachment != null && attachment.shipId == other.getId();
			helper.assertValueEqual(boarded, !closed, closed ? "monté à travers la vitre" : "montée par l'ouverture");
		});
		helper.runAfterDelay(TICKS + 6, () -> {
			double z = helper.relativeVec(player.position()).z;
			boolean boarded = ShipAttachable.isAttached(player) && ShipAttachable.of(player).shipId == other.getId();
			remove(helper, player);
			ship.discard();
			other.discard();
			helper.assertTrue(closed ? z < 8.44 : z > 8.6 && boarded, "joueur en z " + z + ", à bord de la cabine : " + boarded);
			helper.succeed();
		});
	}

	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void noTransferThroughAClosedPane(GameTestHelper helper) {
		board(helper, true);
	}

	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void transferThroughAnOpenSide(GameTestHelper helper) {
		board(helper, false);
	}

	/**
	 * À 300 ms de retard (6 ticks), la roche épaisse pousse le joueur à bord ; son réseau se tait 9 ticks, puis un pas est refusé. Corrigé une
	 * fois, il reprend de la place où la roche l'a retenu, et la suite de ses pas est acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void aRefusedStepWhileTheRockPushesIsCorrectedOnce(GameTestHelper helper) {
		wall(helper, 4);
		ShipEntity ship = anchored(helper, deck(), ORIGIN);
		ServerPlayer player = front(helper, ship, 1.0);
		ServerPlayer neighbour = front(helper, ship, 4.0);
		AboardClientSim sim = honest(helper, player, 6.0);
		AboardClientSim steady = honest(helper, neighbour, 6.0);
		eachTick(helper, 1, 60, tick -> {
			if (tick < 12 || tick > 21) {
				sim.tick();
			} else if (tick == 21) {
				send(player, ship, new Vec3(2.5, 0.2, 1.0));
			}
			steady.tick();
			if (tick <= 24) {
				advance(ship, 0.2);
			}
			assertOutside(helper, player, "tick " + tick);
			assertHonest(helper, neighbour, ship);
		});
		helper.runAfterDelay(61, () -> {
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			boolean attached = ShipAttachable.isAttached(player);
			remove(helper, player, neighbour);
			ship.discard();
			helper.assertTrue(attached && session.forcedDetaches == 0, "joueur détaché : " + session.lastForcedReason + ", corrections "
				+ session.corrections);
			helper.assertValueEqual(session.corrections, 1, "corrections");
			helper.succeed();
		});
	}

	/**
	 * Un client muet que la roche retient, 60 ticks après l'arrêt du vaisseau : ses pieds annoncés ont rejoint sa place, et le serveur ne la
	 * cherche plus.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 90)
	public void aSilentHeldClientStopsCosting(GameTestHelper helper) {
		wall(helper, 1);
		ShipEntity ship = anchored(helper, deck(), ORIGIN);
		ServerPlayer silent = front(helper, ship, 1.0);
		push(helper, ship, silent, () -> {
		}, () -> {
		});
		int[] searches = {0};
		helper.runAfterDelay(TICKS + 12, () -> searches[0] = ServerShipAttachments.session(silent).heldSearches);
		helper.runAfterDelay(TICKS + 60, () -> {
			ShipAttachment attachment = ShipAttachable.of(silent);
			int after = ServerShipAttachments.session(silent).heldSearches;
			Vec3 announced = attachment == null ? null : AttachFrames.worldPosition(ship.getTransform(), attachment.feet, silent.getEyeHeight());
			Vec3 position = silent.position();
			assertOutside(helper, silent, "client muet");
			remove(helper, silent);
			ship.discard();
			helper.assertTrue(searches[0] > 0 && searches[0] <= 20, "recherches jusqu'à l'alignement : " + searches[0]);
			helper.assertValueEqual(after, searches[0], "recherches 48 ticks plus tard");
			helper.assertTrue(announced != null && announced.distanceTo(position) < 1.0e-9, "pieds annoncés en " + announced + ", joueur en " + position);
			helper.succeed();
		});
	}

	// --- Le choc -----------------------------------------------------------------------------------

	private static ShipEntity launched(GameTestHelper helper, BlockPos origin, double speed) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), origin);
		ship.setVelocity(new Vector3d(speed, 0.0, 0.0));
		return ship;
	}

	/**
	 * À 20 m/s contre la roche, le joueur retenu à bord est blessé comme par tout choc à cette vitesse, que son client parle ou non ; une seule
	 * fois : quitter ensuite le vaisseau, contre la même roche, n'en est pas un second.
	 */
	@GameTest(environment = ZERO_G, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void theRockHurtsTheHeldPlayerOnce(GameTestHelper helper) {
		wall(helper, 1);
		ShipEntity ship = TopologyTests.spawn(helper, deck(), ORIGIN);
		ServerPlayer silent = front(helper, ship, 1.0);
		ServerPlayer player = front(helper, ship, 4.0);
		ship.setVelocity(new Vector3d(20.0, 0.0, 0.0));
		AboardClientSim sim = honest(helper, player, 2.0);
		eachTick(helper, 1, 7, tick -> sim.tick());
		helper.runAfterDelay(8, () -> {
			PlayerImpacts.Stats mute = PlayerImpacts.stats(silent);
			PlayerImpacts.Stats stats = PlayerImpacts.stats(player);
			boolean held = ShipAttachable.isAttached(silent) && ShipAttachable.isAttached(player);
			float[] health = {silent.getHealth(), player.getHealth()};
			ServerShipAttachments.forceDetach(silent, ServerShipAttachments.Reason.INVALID, true);
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), -1,
				ship.level().getGameTime() - 2, new Vec3(FRONT, 1.0, 4.0), Vec3.ZERO, 0.0F, 0.0F, 0));
			for (int i = 0; i < 4; i++) {
				PlayerImpacts.onWorldMove(silent, Vec3.ZERO);
				PlayerImpacts.onWorldMove(player, Vec3.ZERO);
			}
			boolean left = !ShipAttachable.isAttached(silent) && !ShipAttachable.isAttached(player);
			remove(helper, silent, player);
			ship.discard();
			helper.assertTrue(held, "détaché : " + ServerShipAttachments.session(silent).lastForcedReason + ", "
				+ ServerShipAttachments.session(player).lastForcedReason);
			float expected = 20.0F - ImpactModel.damage(20.0);
			helper.assertTrue(Math.abs(health[0] - expected) < 0.1F && mute.hurts == 1, "client muet : santé " + health[0] + ", chocs " + mute.hurts);
			helper.assertTrue(Math.abs(health[1] - expected) < 0.1F && stats.hurts == 1, "santé " + health[1] + ", chocs " + stats.hurts);
			helper.assertTrue(left && mute.impacts == 1 && stats.impacts == 1, "détachés " + left + ", chocs relevés " + mute.impacts + " et "
				+ stats.impacts);
			helper.succeed();
		});
	}

	/** À 1 m/s, la roche retient le joueur sans le blesser. */
	@GameTest(environment = ZERO_G, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void theRockHoldsWithoutHurtingAtLowSpeed(GameTestHelper helper) {
		wall(helper, 1);
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(5, 2, 5));
		ServerPlayer silent = front(helper, ship, 1.0);
		ServerPlayer player = front(helper, ship, 4.0);
		ship.setVelocity(new Vector3d(1.0, 0.0, 0.0));
		AboardClientSim sim = honest(helper, player, 2.0);
		eachTick(helper, 1, 40, tick -> sim.tick());
		helper.runAfterDelay(41, () -> {
			int searches = ServerShipAttachments.session(silent).heldSearches;
			int hurts = PlayerImpacts.stats(silent).hurts + PlayerImpacts.stats(player).hurts;
			float[] health = {silent.getHealth(), player.getHealth()};
			assertHonest(helper, player, ship);
			remove(helper, silent, player);
			ship.discard();
			helper.assertTrue(searches > 0, "montage : la roche n'a pas retenu le joueur");
			helper.assertTrue(hurts == 0 && health[0] == 20.0F && health[1] == 20.0F, "blessé à 1 m/s : " + health[0] + ", " + health[1]);
			helper.succeed();
		});
	}

	/**
	 * PvP coupé : le vaisseau de Bob plaque Alice contre la roche à 20 m/s, elle est indemne, comme sous toute coque de Bob ; Carol, à bord du
	 * sien, est blessée.
	 */
	@GameTest(environment = PVP_OFF, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void theRockSparesTheGuestWithoutPvp(GameTestHelper helper) {
		wall(helper, 1);
		ServerPlayer bob = ShipAttachGameTests.survivalPlayer(helper);
		ShipEntity ship = TopologyTests.spawn(helper, deck(), ORIGIN);
		ServerPlayer alice = front(helper, ship, 2.5);
		ship.setOwner(bob.getUUID(), bob.getScoreboardName());
		ship.setVelocity(new Vector3d(20.0, 0.0, 0.0));
		ShipEntity own = TopologyTests.spawn(helper, deck(), ORIGIN.above(12));
		for (BlockPos pos : BlockPos.betweenClosed(WALL, 16, 3, WALL, 17, 12)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		ServerPlayer carol = front(helper, own, 2.5);
		own.setOwner(carol.getUUID(), carol.getScoreboardName());
		own.setVelocity(new Vector3d(20.0, 0.0, 0.0));
		helper.runAfterDelay(6, () -> {
			PlayerImpacts.Stats guest = PlayerImpacts.stats(alice);
			float[] health = {alice.getHealth(), carol.getHealth()};
			remove(helper, alice, carol, bob);
			ship.discard();
			own.discard();
			helper.assertTrue(health[0] == 20.0F && guest.foreignRefused == 1, "Alice : santé " + health[0] + ", parts refusées " + guest.foreignRefused);
			helper.assertTrue(Math.abs(health[1] - 20.0F + ImpactModel.damage(20.0)) < 0.1F, "Carol : santé " + health[1]);
			helper.succeed();
		});
	}
}
