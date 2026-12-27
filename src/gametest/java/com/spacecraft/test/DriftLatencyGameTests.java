package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.network.payload.SuitControlPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.drift.DriftGuard;
import com.spacecraft.survival.jetpack.JetpackMotion;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DirectionalBlock;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Élan en apesanteur (P5_DESIGN §15, R2), client <b>en retard</b> : paquets du serveur et du client chacun en route pendant
 * {@link #ONE_WAY} ticks (300 ms aller-retour), poses de vaisseau vues avec l'interpolation en plus, un ou deux ticks de client par tick du
 * serveur (10 TPS). Un joueur honnête n'est jamais refusé, et ne prend rien sur la réserve des causes inconnues ; les gains sans cause que
 * ces situations pouvaient couvrir restent refusés.
 */
public class DriftLatencyGameTests {
	private static final String ZERO_G = "spacecraft-test:impact_zero_g";
	private static final String ZERO_G_ALONE = "spacecraft-test:drift_flood";
	/** Le même lot, pour le seul test qui coupe la règle : les autres tests du contrôle la veulent active. */
	private static final String RULE_OFF = "spacecraft-test:drift_rule_off";
	private static final Vec3 UP = new Vec3(0.0, 1.0, 0.0);
	/** Trajet d'un paquet (ticks du serveur), dans chaque sens. */
	private static final int ONE_WAY = 3;
	/** Retard d'affichage des vaisseaux chez le client (ticks), en plus du trajet. */
	private static final int INTERPOLATION = 2;

	/** Client simulé dont les paquets mettent {@link #ONE_WAY} ticks, comme ceux qu'il reçoit. */
	private static final class LateClient {
		final GameTestHelper helper;
		final Probe player;
		final int ticksPerServerTick;
		Vec3 feet;
		Vec3 velocity = Vec3.ZERO;
		/** Commande du jetpack pour chaque tick du client ; null : dérive. */
		@Nullable IntFunction<JetpackMotion.Command> pilot;
		/** Vaisseau à bord duquel le client se voit, et place qu'il y a ; puis repère de ses amortisseurs. */
		@Nullable ShipEntity aboard;
		Vec3 seat = Vec3.ZERO;
		@Nullable ShipEntity reference;
		boolean frozen;
		/** Retard d'affichage des vaisseaux (ticks), en plus de la latence. */
		int interpolation = INTERPOLATION;
		/** Sur une monture : le client répond aux paquets, sans se déplacer. */
		boolean riding;
		int clientTick;
		private boolean attached;
		private int seq;
		/** Téléportations reçues, et écart entre la place donnée par le serveur et celle du client au dernier détachement. */
		private int corrections;
		private double leap;
		private final ArrayDeque<Parcel> down = new ArrayDeque<>();
		private final ArrayDeque<Parcel> up = new ArrayDeque<>();
		/** Ce que les blocs du monde du client lui font (piston), après les paquets du tick, comme dans le jeu. */
		private final ArrayDeque<Parcel> world = new ArrayDeque<>();

		private record Parcel(long due, Runnable content) {
		}

		LateClient(GameTestHelper helper, BlockPos at, int ticksPerServerTick) {
			this.helper = helper;
			this.ticksPerServerTick = ticksPerServerTick;
			this.player = TestPlayers.probe(helper, GameType.SURVIVAL, at, TestPlayers.uniqueName("retard"), false);
			TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
			ShipReachGameTests.latency(helper, player, 2 * ONE_WAY * 50);
			this.feet = player.position();
			player.sentPackets();
			helper.onEachTick(this::serverTick);
		}

		LateClient flying(IntFunction<JetpackMotion.Command> commands) {
			SuitService.runtime(player).set(SuitState.JETPACK_ON, true);
			pilot = commands;
			return this;
		}

		/** À bord de {@code ship}, aux pieds {@code local}, des deux côtés. */
		LateClient board(ShipEntity ship, Vec3 local) {
			ShipInteractGameTests.attach(helper, ship, player, local, 0.0F, 0.0F);
			aboard = ship;
			seat = local;
			attached = true;
			player.sentPackets();
			return this;
		}

		private long now() {
			return helper.getLevel().getGameTime();
		}

		private double seenTick() {
			return now() - ONE_WAY - interpolation;
		}

		private Vec3 speedOf(ShipEntity ship) {
			return ship.poseHistory().pointVelocityPerTick(seenTick(), feet);
		}

		/** Un tick du serveur : ce qu'il envoie, ce que le client reçoit et fait, ce que le serveur reçoit. */
		private void serverTick() {
			long now = now();
			// Les ordres de détachement partent avant la téléportation du même tick.
			if (attached && !ShipAttachable.isAttached(player)) {
				attached = false;
				down.add(new Parcel(now + ONE_WAY, this::leaveShip));
			}
			for (Packet<?> packet : player.sentPackets()) {
				down.add(new Parcel(now + ONE_WAY, () -> receive(packet)));
			}
			if (!frozen) {
				deliver(down, now);
				deliver(world, now);
				for (int i = 0; i < ticksPerServerTick; i++) {
					clientTick(now);
				}
			}
			deliver(up, now);
		}

		private static void deliver(ArrayDeque<Parcel> queue, long now) {
			while (!queue.isEmpty() && queue.getFirst().due() <= now) {
				queue.removeFirst().content().run();
			}
		}

		private void send(Runnable content) {
			up.add(new Parcel(now() + ONE_WAY, content));
		}

		/** {@code ClientAttachment#detach} : place et vitesse du point du vaisseau, tels que le client les voit. */
		private void leaveShip() {
			ShipEntity ship = aboard;
			if (ship == null) {
				return;
			}
			aboard = null;
			reference = ship;
			ShipTransform pose = ship.poseHistory().at(seenTick());
			feet = AttachFrames.worldPosition(pose != null ? pose : ship.getTransform(), seat, player.getEyeHeight());
			leap = feet.distanceTo(player.position());
			velocity = speedOf(ship);
		}

		private void receive(Packet<?> packet) {
			switch (packet) {
				case ClientboundSetEntityMotionPacket motion when motion.id() == player.getId() -> velocity = motion.movement();
				case ClientboundExplodePacket explosion -> velocity = velocity.add(explosion.playerKnockback().orElse(Vec3.ZERO));
				case ClientboundPingPacket ping -> send(() -> player.connection.handlePong(new ServerboundPongPacket(ping.getId())));
				case ClientboundPlayerPositionPacket teleport -> {
					corrections++;
					PositionMoveRotation next = PositionMoveRotation.calculateAbsolute(new PositionMoveRotation(feet, velocity, player.getYRot(),
						player.getXRot()), teleport.change(), teleport.relatives());
					feet = next.position();
					velocity = next.deltaMovement();
					send(() -> player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(teleport.id())));
					position(feet);
				}
				default -> {
				}
			}
		}

		private void clientTick(long now) {
			int tick = clientTick++;
			if (aboard != null || riding) {
				return;
			}
			if (pilot != null) {
				JetpackMotion.Command command = pilot.apply(tick);
				Vec3 frame = reference == null ? Vec3.ZERO : speedOf(reference);
				JetpackMotion.Result result = JetpackMotion.step(velocity, Vec3.ZERO, new JetpackMotion.Command(command.forward(), command.strafe(),
					command.vertical(), command.dampeners(), frame), 0.0F, SuitSettings.jetpack());
				velocity = result.velocity();
				int number = seq++;
				send(() -> SuitService.onControl(player, new SuitControlPayload(number, (byte) 0, SuitControlPayload.encodeThrottle(result.throttle()),
					SuitControlPayload.ENGAGED)));
			}
			feet = feet.add(velocity);
			position(feet);
		}

		private void position(Vec3 at) {
			send(() -> {
				player.connection.resetPosition();
				player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(at, false, false));
			});
		}

		void assertHonest(String label) {
			DriftGuard.Stats stats = DriftGuard.stats(player);
			SpaceCraft.LOGGER.info("[Élan] {} : {} déplacement(s) jugé(s), {} avec un contact cherché, {} replacement(s), dernier saut {}", label, stats.judged,
				stats.searched, corrections, leap);
			helper.assertTrue(stats.judged > 0, label + " : aucun déplacement jugé");
			helper.assertTrue(stats.refused == 0, label + " : " + stats.refused + " déplacement(s) refusé(s), " + stats.lastUnexplained + " en trop");
			helper.assertTrue(stats.tolerated == 0, label + " : cause non reconnue, " + stats.lastUnexplained + " pris sur la réserve");
		}
	}

	private static ShipBlockStorage deck() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		return storage;
	}

	/** Pleine poussée sur les trois axes tant que {@code burning[0]}, sinon amortisseurs seuls. */
	private static IntFunction<JetpackMotion.Command> throttle(boolean[] burning) {
		return tick -> burning[0] ? new JetpackMotion.Command(1, 1, 1, true) : new JetpackMotion.Command(0, 0, 0, true);
	}

	private static void pearl(ServerPlayer player, Vec3 to) {
		player.teleport(new TeleportTransition(player.level(), to, Vec3.ZERO, 0.0F, 0.0F, Relative.union(Relative.ROTATION, Relative.DELTA),
			TeleportTransition.DO_NOTHING));
	}

	/**
	 * Perle, puis fruit de chorus ({@code teleportTo}), deux fois dans la même minute, au départ d'une pleine poussée : le client pousse tout
	 * l'aller-retour pendant que ses déplacements sont ignorés, et revient à pleine vitesse.
	 */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 100)
	public void thrustGoesOnWhileATeleportWaits(GameTestHelper helper) {
		boolean[] burning = {false};
		LateClient client = new LateClient(helper, new BlockPos(3, 12, 3), 1).flying(throttle(burning));
		int[] confirmed = {0};
		helper.runAfterDelay(12, () -> {
			pearl(client.player, client.player.position().add(4.0, 6.0, 0.0));
			burning[0] = true;
		});
		helper.runAfterDelay(35, () -> {
			client.assertHonest("perle au départ d'une pleine poussée, 300 ms");
			// Arrêt, puis nouvel élan coupé par le chorus.
			client.player.connection.teleport(client.player.getX(), client.player.getY(), client.player.getZ(), 0.0F, 0.0F);
			burning[0] = false;
			confirmed[0] = DriftGuard.stats(client.player).judged;
		});
		helper.runAfterDelay(52, () -> {
			client.player.teleportTo(client.player.getX() - 4.0, client.player.getY() + 5.0, client.player.getZ());
			burning[0] = true;
		});
		helper.runAfterDelay(80, () -> {
			helper.assertTrue(confirmed[0] > 5 && DriftGuard.stats(client.player).judged > confirmed[0] + 15, "déplacements jugés entre les téléportations");
			helper.assertTrue(client.velocity.length() > 0.9, "pleine vitesse : " + client.velocity);
			client.assertHonest("chorus dans la même minute");
			helper.succeed();
		});
	}

	/** La même chose quand le serveur rame à 10 TPS : le client fait deux ticks par tick du serveur, l'attente se compte en temps réel. */
	@GameTest(environment = ZERO_G_ALONE, skyAccess = true, maxTicks = 60)
	public void thrustGoesOnWhileATeleportWaitsOnASlowServer(GameTestHelper helper) {
		boolean[] burning = {false};
		LateClient client = new LateClient(helper, new BlockPos(3, 12, 3), 2).flying(throttle(burning));
		int[] tick = {0};
		helper.onEachTick(() -> {
			int t = tick[0]++;
			if (t >= 7 && t < 18) {
				try {
					Thread.sleep(100L);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
		});
		helper.runAfterDelay(9, () -> {
			client.player.teleportTo(client.player.getX(), client.player.getY() + 5.0, client.player.getZ());
			burning[0] = true;
		});
		helper.runAfterDelay(40, () -> {
			helper.assertTrue(client.velocity.length() > 0.9, "pleine vitesse : " + client.velocity);
			client.assertHonest("chorus au départ d'une pleine poussée, 300 ms à 10 TPS");
			helper.succeed();
		});
	}

	/**
	 * Quitter un vaisseau à 30 m/s par une téléportation : perle et {@code /tp ~ ~ ~} gardent l'élan, {@code /tp} absolu arrête ; dans tous
	 * les cas le client garde le vaisseau quitté comme repère de ses amortisseurs, et y revient au jetpack.
	 */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 90)
	public void teleportsOffAFastShipKeepItsFrame(GameTestHelper helper) {
		record Exit(String name, Consumer<LateClient> action) {
		}
		Exit[] exits = {
			new Exit("perle", client -> pearl(client.player, client.player.position().add(6.0, 3.0, 0.0))),
			new Exit("/tp relatif", client -> client.player.teleportTo(client.player.level(), client.player.getX() + 6.0, client.player.getY() + 3.0,
				client.player.getZ(), Relative.DELTA, 0.0F, 0.0F, true)),
			new Exit("/tp absolu", client -> client.player.teleportTo(client.player.level(), client.player.getX() + 6.0, client.player.getY() + 3.0,
				client.player.getZ(), Set.of(), 0.0F, 0.0F, true))};
		for (int i = 0; i < exits.length; i++) {
			Exit exit = exits[i];
			ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(2, 12 + 40 * i, 4));
			TestCleanups.always(helper, ship::discard);
			ship.setVelocity(new Vector3d(0.0, 30.0, 0.0));
			LateClient client = new LateClient(helper, new BlockPos(1, 12, 1), 1).flying(tick -> new JetpackMotion.Command(tick % 40 < 20 ? 1 : 0, 0, 0, true));
			client.board(ship, new Vec3(2.5, 1.0, 2.5));
			helper.runAfterDelay(12, () -> {
				helper.assertTrue(ShipAttachable.isAttached(client.player), exit.name() + " : encore à bord");
				exit.action().accept(client);
				helper.assertFalse(ShipAttachable.isAttached(client.player), exit.name() + " : détaché");
			});
			helper.runAfterDelay(80, () -> {
				helper.assertTrue(client.velocity.y > 1.3, exit.name() + " : le client suit le vaisseau, " + client.velocity);
				client.assertHonest(exit.name() + " depuis un vaisseau à 30 m/s");
			});
		}
		helper.runAfterDelay(82, helper::succeed);
	}

	/**
	 * Détachement imposé par le serveur à vitesse croissante : le client part de la place où il se voyait, plusieurs poses derrière quand
	 * son affichage a pris du retard. Au-delà de 10 blocs d'écart, vanilla le replace d'elle-même.
	 */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 70)
	public void anImposedExitStartsWhereTheClientWas(GameTestHelper helper) {
		double[] speeds = {10.0, 50.0, 65.0, 100.0};
		for (int i = 0; i < speeds.length; i++) {
			double speed = speeds[i];
			// Un coin de la zone chacun : aucun vaisseau ne passe près d'un autre joueur, de ce test ou d'un voisin.
			ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(1 + 9 * (i % 2), 12, 1 + 9 * (i / 2)));
			TestCleanups.always(helper, ship::discard);
			ship.setVelocity(new Vector3d(0.0, speed, 0.0));
			LateClient client = new LateClient(helper, new BlockPos(1, 12, 1), 1).flying(tick -> new JetpackMotion.Command(0, 0, 0, true));
			client.interpolation = 5;
			client.board(ship, new Vec3(2.5, 1.0, 2.5));
			helper.runAfterDelay(12, () -> ServerShipAttachments.forceDetach(client.player, ServerShipAttachments.Reason.INVALID, true));
			if (speed < 20.0) {
				// Le pont rattrape le joueur avant ses premiers déplacements : le serveur le remet à bord (SafeArrival#rejoin).
				helper.runAfterDelay(55, () -> {
					ShipAttachment aboard = ShipAttachable.of(client.player);
					helper.assertTrue(aboard != null && aboard.shipId == ship.getId(), "détaché à " + speed + " m/s devant le pont : pas remis à bord");
					helper.assertValueEqual(client.corrections, 0, "replacements à " + speed + " m/s");
				});
				continue;
			}
			helper.runAfterDelay(55, () -> client.assertHonest("détachement imposé à " + speed + " m/s"));
		}
		helper.runAfterDelay(57, helper::succeed);
	}

	/**
	 * Attache refusée à un vaisseau à 30 m/s : le client s'était déjà placé à bord ; il en repart avec la vitesse du vaisseau, puis à l'arrêt
	 * (position rendue par le serveur), et ses amortisseurs suivent ce vaisseau.
	 */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 90)
	public void aRefusedBoardingIsNotAGain(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(6, 12, 4));
		TestCleanups.always(helper, ship::discard);
		LateClient client = new LateClient(helper, new BlockPos(1, 30, 1), 1).flying(tick -> new JetpackMotion.Command(0, 0, 0, true));
		helper.runAfterDelay(6, () -> ship.setVelocity(new Vector3d(0.0, 30.0, 0.0)));
		helper.runAfterDelay(14, () -> {
			client.aboard = ship;
			client.seat = new Vec3(2.5, 1.0, 2.5);
			int before = ServerShipAttachments.session(client.player).rejectedClaims;
			client.send(() -> {
				ServerShipAttachments.Session session = ServerShipAttachments.session(client.player);
				// Bien trop loin du vaisseau : refusée.
				ServerShipAttachments.onLocalMove(client.player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), ship.getId(),
					helper.getLevel().getGameTime(), client.seat, Vec3.ZERO, 0.0F, 0.0F, 0));
				helper.assertValueEqual(session.rejectedClaims, before + 1, "attache refusée");
				client.down.add(new LateClient.Parcel(helper.getLevel().getGameTime() + ONE_WAY, client::leaveShip));
			});
		});
		helper.runAfterDelay(75, () -> {
			helper.assertTrue(client.velocity.y > 1.3, "le client suit le vaisseau, " + client.velocity);
			client.assertHonest("attache refusée");
			helper.succeed();
		});
	}

	/**
	 * Un piston pousse un joueur à l'arrêt : 0,8 bloc en deux ticks, ou un lancer à un bloc par tick par son bloc de slime. À 300 ms, il a fini
	 * depuis longtemps quand les positions arrivent, et peut même s'être rétracté ({@code pulse}).
	 */
	private static void pushedByAPiston(GameTestHelper helper, boolean slime, boolean pulse, String label) {
		BlockPos base = new BlockPos(1, 12, 3);
		BlockPos lever = base.west();
		helper.setBlock(base, (slime ? Blocks.STICKY_PISTON : Blocks.PISTON).defaultBlockState().setValue(DirectionalBlock.FACING, Direction.EAST));
		if (slime) {
			helper.setBlock(base.east(), Blocks.SLIME_BLOCK);
		}
		LateClient client = new LateClient(helper, base.east(slime ? 2 : 1), 1);
		boolean[] moving = {false};
		int[] seen = {-1};
		helper.onEachTick(() -> {
			moving[0] |= helper.getBlockState(base.east(slime ? 2 : 1)).is(Blocks.MOVING_PISTON) || helper.getBlockState(base.east()).is(Blocks.MOVING_PISTON);
			if (moving[0] && seen[0] < 0) {
				seen[0] = 0;
				// Ce que ce client en voit, un trajet plus tard : la boîte repoussée d'un demi-bloc par tick, et l'élan du slime.
				client.world.add(new LateClient.Parcel(client.now() + ONE_WAY, () -> {
					client.feet = client.feet.add(0.31, 0.0, 0.0);
					client.velocity = slime ? new Vec3(1.0, 0.0, 0.0) : Vec3.ZERO;
				}));
				client.world.add(new LateClient.Parcel(client.now() + ONE_WAY + 1, () -> client.feet = client.feet.add(slime ? 0.0 : 0.5, 0.0, 0.0)));
			}
		});
		helper.runAfterDelay(12, () -> helper.setBlock(lever, Blocks.REDSTONE_BLOCK));
		if (pulse) {
			helper.runAfterDelay(16, () -> helper.setBlock(lever, Blocks.AIR));
		}
		helper.runAfterDelay(32, () -> {
			helper.assertTrue(moving[0], "le piston n'a pas bougé");
			helper.assertTrue(client.player.position().distanceTo(helper.absoluteVec(Vec3.atBottomCenterOf(base.east(slime ? 2 : 1)))) > 0.75,
				"le joueur n'a pas été poussé : " + client.player.position());
			helper.assertTrue(DriftGuard.stats(client.player).searched > 0, "la poussée n'a pas eu besoin d'être expliquée");
			client.assertHonest(label);
			helper.succeed();
		});
	}

	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void aPistonAlreadyStillExplainsItsPush(GameTestHelper helper) {
		pushedByAPiston(helper, false, false, "piston simple, 300 ms");
	}

	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void aSlimeBlockAlreadyStillExplainsItsThrow(GameTestHelper helper) {
		pushedByAPiston(helper, true, false, "piston et slime, 300 ms");
	}

	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void aRetractedSlimeBlockExplainsItsThrow(GameTestHelper helper) {
		pushedByAPiston(helper, true, true, "impulsion de piston et slime, 300 ms");
	}

	/** Un piston qui ne bouge pas n'est pas un moteur : les demi-tours à 30 m/s devant lui sont vite refusés, et un élan plus grand tout de suite. */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 80)
	public void anIdlePistonIsNoEngine(GameTestHelper helper) {
		BlockPos base = new BlockPos(6, 12, 8);
		helper.setBlock(base, Blocks.PISTON.defaultBlockState().setValue(DirectionalBlock.FACING, Direction.EAST));
		LateClient client = new LateClient(helper, base.east(), 1);
		LateClient fast = new LateClient(helper, base.west(), 1);
		int[] turns = {0};
		helper.runAfterDelay(12, () -> fast.velocity = new Vec3(0.0, 0.0, 1.8));
		helper.onEachTick(() -> {
			if (turns[0]++ >= 12 && DriftGuard.stats(client.player).refused == 0) {
				client.velocity = new Vec3(0.0, 0.0, turns[0] % 2 == 0 ? 1.5 : -1.5);
			}
		});
		helper.runAfterDelay(60, () -> {
			SpaceCraft.LOGGER.info("[Élan] piston immobile : demi-tours, {} refus ; à 1,8 bloc par tick, {} refus", DriftGuard.stats(client.player).refused,
				DriftGuard.stats(fast.player).refused);
			helper.assertTrue(DriftGuard.stats(client.player).refused > 0, "un piston immobile fait un moteur");
			helper.assertTrue(DriftGuard.stats(fast.player).refused > 0, "un piston explique plus qu'il ne donne");
			helper.succeed();
		});
	}

	/** Client figé huit secondes, un coup reçu au début : il l'applique en revenant, bien après ; puis plus rien ne l'explique. */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 260)
	public void aFrozenClientStillGetsItsPush(GameTestHelper helper) {
		LateClient client = new LateClient(helper, new BlockPos(3, 12, 3), 1);
		helper.runAfterDelay(10, () -> {
			client.frozen = true;
			client.player.connection.send(new ClientboundSetEntityMotionPacket(client.player.getId(), new Vec3(0.0, 1.8, 0.0)));
		});
		helper.runAfterDelay(170, () -> client.frozen = false);
		helper.runAfterDelay(200, () -> {
			helper.assertTrue(client.velocity.y == 1.8, "poussée reçue : " + client.velocity);
			client.assertHonest("coup reçu par un client figé");
			client.velocity = UP.scale(-1.8);
		});
		helper.runAfterDelay(210, () -> {
			helper.assertTrue(DriftGuard.stats(client.player).refused > 0, "demi-tour sans cause accepté");
			helper.succeed();
		});
	}

	/**
	 * Vaisseau à 40 m/s qui double lentement un joueur lancé, champ de gravité compris : le client voit ce champ dix blocs derrière sa vraie
	 * place, et y tombe bien après que le serveur l'en croit sorti. Vaisseau renversé : sa pesanteur accélère le joueur.
	 */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 90)
	public void thePassingFieldOfAFastShipStillPulls(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(4, 2, 4));
		TestCleanups.always(helper, ship::discard);
		GravityGeneratorGameTests.field(ship, new BlockPos(2, 0, 2), 5, 5, 5);
		ship.teleportPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotateX(Math.PI));
		LateClient client = new LateClient(helper, new BlockPos(1, 14, 6), 1);
		client.player.connection.send(new ClientboundSetEntityMotionPacket(client.player.getId(), new Vec3(0.0, 1.6, 0.0)));
		ship.setVelocity(new Vector3d(0.0, 40.0, 0.0));
		double[] seen = {0.0, 0.0};
		helper.onEachTick(() -> {
			// Champ à la pose que le client voit : il y tombe de 0,08 bloc/tick².
			ShipTransform pose = ship.poseHistory().at(client.seenTick());
			if (pose != null) {
				Vec3 local = pose.toLocal(client.feet.add(0.0, 0.9, 0.0));
				Vector3d sum = new Vector3d();
				if (ship.gravityFields().addSum(local.x, local.y, local.z, sum) && sum.lengthSquared() > 0.0) {
					client.velocity = client.velocity.add(pose.toWorldDir(new Vec3(sum.x, sum.y, sum.z)).normalize().scale(0.08));
					seen[0]++;
					if (EntityGravity.feltStrength(client.player) == 0.0) {
						seen[1]++;
					}
				}
			}
		});
		helper.runAfterDelay(70, () -> {
			helper.assertTrue(seen[0] > 2 && seen[1] > 0, "champ vu " + seen[0] + " ticks, dont " + seen[1] + " hors du champ pour le serveur");
			helper.assertTrue(client.velocity.y > 1.8, "accéléré par le champ : " + client.velocity);
			client.assertHonest("champ d'un vaisseau qui passe");
			helper.succeed();
		});
	}

	/**
	 * Contre une coque, dégagé d'un coup de près de deux blocs sans élan ({@code ShipPusher}) : admis, mais pas à chaque tick. Le long de la
	 * coque : le garde des coques juge lui-même les passages à travers.
	 */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void leavingAHullTakesOneLeap(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(2, 12, 2));
		TestCleanups.always(helper, ship::discard);
		// Tête juste sous le pont.
		LateClient client = new LateClient(helper, new BlockPos(3, 10, 4), 1);
		Vec3 clear = client.feet.add(1.9, 0.0, 0.0);
		helper.runAfterDelay(8, () -> client.feet = clear);
		helper.runAfterDelay(20, () -> {
			client.assertHonest("dégagé d'une coque");
			helper.assertTrue(client.player.position().distanceTo(clear) < 1.0E-6, "dégagement refusé : " + client.player.position() + " au lieu de " + clear);
			for (int i = 0; i < 6; i++) {
				client.feet = client.feet.add(i % 2 == 0 ? -1.5 : 1.5, 0.0, 0.0);
				client.position(client.feet);
			}
		});
		helper.runAfterDelay(30, () -> {
			DriftGuard.Stats stats = DriftGuard.stats(client.player);
			helper.assertTrue(stats.refused > 0, "dégagements à volonté : " + stats.searched + " gains sans cause vus sur " + stats.judged);
			helper.succeed();
		});
	}

	/** Élytres au-delà du plafond : l'élan gardé reste libre, l'augmenter est refusé. */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 60)
	public void glidersKeepASpeedTheyCannotGain(GameTestHelper helper) {
		LateClient client = new LateClient(helper, new BlockPos(3, 12, 3), 1);
		client.player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
		client.player.startFallFlying();
		Vec3 fast = new Vec3(0.0, 4.5, 0.0);
		client.player.connection.send(new ClientboundSetEntityMotionPacket(client.player.getId(), fast));
		helper.runAfterDelay(15, () -> {
			helper.assertTrue(client.velocity.equals(fast), "élan reçu : " + client.velocity);
			// Virage à vitesse égale.
			client.velocity = new Vec3(0.3, Math.sqrt(4.5 * 4.5 - 0.3 * 0.3), 0.0);
		});
		helper.runAfterDelay(25, () -> {
			client.assertHonest("vol plané rapide");
			client.velocity = client.velocity.scale(1.3);
		});
		helper.runAfterDelay(35, () -> {
			helper.assertTrue(DriftGuard.stats(client.player).refused > 0, "accélérer au-delà du plafond est accepté");
			helper.succeed();
		});
	}

	/** Se lever d'un siège ou d'une monture : l'élan de la monture reste, pas davantage. */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 80)
	public void standingUpKeepsTheSpeedOfTheMount(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		for (double extra : new double[] {0.0, 3.0}) {
			LateClient client = new LateClient(helper, new BlockPos(extra > 0.0 ? 7 : 1, 12, 3), 1);
			var cart = EntityTypes.MINECART.create(level, EntitySpawnReason.COMMAND);
			helper.assertTrue(cart != null, "wagonnet");
			cart.setNoGravity(true);
			cart.setPos(client.player.position());
			level.addFreshEntity(cart);
			TestCleanups.always(helper, cart::discard);
			helper.assertTrue(client.player.startRiding(cart, true, false), "assis");
			client.riding = true;
			Vec3 speed = new Vec3(0.0, 0.8, 0.0);
			int[] tick = {0};
			helper.onEachTick(() -> {
				if (tick[0]++ < 25) {
					cart.setPos(cart.position().add(speed));
					cart.positionRider(client.player);
				}
			});
			helper.runAfterDelay(20, () -> {
				client.player.stopRiding();
				client.feet = client.player.position();
				client.velocity = speed.add(0.0, extra, 0.0);
				client.riding = false;
			});
			helper.runAfterDelay(50, () -> {
				if (extra == 0.0) {
					client.assertHonest("levé d'un wagonnet lancé");
				} else {
					helper.assertTrue(DriftGuard.stats(client.player).refused > 0, "levé avec " + client.velocity + " : accepté");
				}
			});
		}
		helper.runAfterDelay(52, helper::succeed);
	}

	/** Règle de jeu {@code spacecraft:zero_gravity_movement_check} fausse : rien n'est jugé, les autres contrôles restent. */
	@GameTest(environment = RULE_OFF, skyAccess = true, maxTicks = 60)
	public void anAdministratorCanSwitchTheCheckOff(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		TestCleanups.always(helper, () -> level.getGameRules().set(DriftGuard.RULE, true, level.getServer()));
		helper.assertTrue(level.getGameRules().get(DriftGuard.RULE), "actif par défaut");
		level.getGameRules().set(DriftGuard.RULE, false, level.getServer());
		LateClient client = new LateClient(helper, new BlockPos(3, 12, 3), 1);
		client.velocity = UP.scale(2.0);
		helper.runAfterDelay(15, () -> {
			DriftGuard.Stats stats = DriftGuard.stats(client.player);
			helper.assertValueEqual(stats.judged, 0, "déplacements jugés, règle coupée");
			helper.assertTrue(client.player.position().distanceTo(client.feet) < 2.0 * 2 * ONE_WAY + 1.0, "grappin d'un autre mod : suivi");
			level.getGameRules().set(DriftGuard.RULE, true, level.getServer());
			client.velocity = UP.scale(-2.0);
		});
		helper.runAfterDelay(30, () -> {
			helper.assertTrue(DriftGuard.stats(client.player).refused > 0, "règle rétablie : rien n'est refusé");
			helper.succeed();
		});
	}
}
