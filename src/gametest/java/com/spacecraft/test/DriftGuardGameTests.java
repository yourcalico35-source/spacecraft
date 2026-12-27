package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.network.payload.SuitControlPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.SuitTicker;
import com.spacecraft.survival.drift.DriftGuard;
import com.spacecraft.survival.jetpack.JetpackMotion;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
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
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Élan et hydrogène en apesanteur, contrôlés par le serveur (P5_DESIGN §15, R2 ; audit de sécurité de la 0.3.0, fiche 50), par le vrai
 * chemin réseau : paquets de position vanilla d'un joueur fictif dont le « client » ({@link Client}) garde sa propre vitesse, applique les
 * paquets que le serveur lui envoie, et confirme ses téléportations.
 *
 * <p>Deux tests de la faille (vitesse sans cause, poussée tue), puis un témoin honnête par cause de vitesse : aucun déplacement refusé, et
 * rien pris sur la réserve des causes inconnues.
 */
public class DriftGuardGameTests {
	private static final String ZERO_G = "spacecraft-test:impact_zero_g";
	/** Le même lot, seul : la rafale d'un joueur viderait le seau du garde des coques près des vaisseaux d'un test voisin. */
	private static final String ZERO_G_ALONE = "spacecraft-test:drift_flood";
	private static final Vec3 UP = new Vec3(0.0, 1.0, 0.0);

	/** Client simulé : sa position, sa vitesse, et ce qu'il reçoit du serveur. */
	private static final class Client {
		final GameTestHelper helper;
		final Probe player;
		Vec3 feet;
		Vec3 velocity = Vec3.ZERO;
		private int seq;

		Client(GameTestHelper helper, BlockPos at) {
			this.helper = helper;
			this.player = TestPlayers.probe(helper, GameType.SURVIVAL, at, TestPlayers.uniqueName("derive"), false);
			TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
			this.feet = player.position();
			player.sentPackets();
		}

		Client jetpack(boolean on) {
			SuitService.runtime(player).set(SuitState.JETPACK_ON, on);
			return this;
		}

		DriftGuard.Stats stats() {
			return DriftGuard.stats(player);
		}

		/** Paquets reçus, dans l'ordre, comme {@code ClientPacketListener} : vitesse posée, impulsion, téléportation confirmée. */
		int receive() {
			int teleports = 0;
			for (Packet<?> packet : player.sentPackets()) {
				switch (packet) {
					case ClientboundSetEntityMotionPacket motion when motion.id() == player.getId() -> velocity = motion.movement();
					case ClientboundExplodePacket explosion -> velocity = velocity.add(explosion.playerKnockback().orElse(Vec3.ZERO));
					case ClientboundPlayerPositionPacket teleport -> {
						PositionMoveRotation next = PositionMoveRotation.calculateAbsolute(new PositionMoveRotation(feet, velocity, player.getYRot(),
							player.getXRot()), teleport.change(), teleport.relatives());
						feet = next.position();
						velocity = next.deltaMovement();
						player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(teleport.id()));
						player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.PosRot(feet, next.yRot(), next.xRot(), false, false));
						teleports++;
					}
					case ClientboundPingPacket ping -> player.connection.handlePong(new ServerboundPongPacket(ping.getId()));
					default -> {
					}
				}
			}
			return teleports;
		}

		/**
		 * Un tick de client à sa vitesse courante : un paquet de position. Les distances de vanilla (« moved too quickly ») repartent à chaque
		 * paquet, comme à chaque tick du serveur : la connexion fictive n'est pas tiquée. Vrai si le serveur l'a accepté.
		 */
		boolean move() {
			player.connection.resetPosition();
			feet = feet.add(velocity);
			player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(feet, false, false));
			return player.position().distanceToSqr(feet) < 1.0E-10;
		}

		boolean move(Vec3 next) {
			velocity = next;
			return move();
		}

		/** Pas de jetpack du client, suivi de sa poussée annoncée (ou tue). */
		boolean thrust(JetpackMotion.Command command, boolean announce) {
			JetpackMotion.Result result = JetpackMotion.step(velocity, Vec3.ZERO, command, 0.0F, SuitSettings.jetpack());
			boolean accepted = move(result.velocity());
			SuitService.onControl(player, new SuitControlPayload(seq, (byte) 0, SuitControlPayload.encodeThrottle(announce ? result.throttle() : 0.0F),
				SuitControlPayload.ENGAGED));
			return accepted;
		}

		/** Le serveur envoie sa vitesse au client, comme pour tout coup ({@code hurtMarked}, suivi des entités) ou un autre mod. */
		void push(Vec3 serverVelocity) {
			player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), serverVelocity));
		}

		/** Aucun refus, rien pris sur la réserve. */
		void assertHonest(String label) {
			DriftGuard.Stats stats = stats();
			helper.assertTrue(stats.refused == 0, label + " : " + stats.refused + " déplacement(s) refusé(s), " + stats.lastUnexplained + " en trop");
			helper.assertTrue(stats.tolerated == 0, label + " : cause non reconnue, " + stats.lastUnexplained + " pris sur la réserve");
		}
	}

	// --- La faille -----------------------------------------------------------------------------------------------

	/**
	 * Jetpack éteint, puis allumé réservoir vide : accélérer ne mène pas au-delà de la petite réserve. Le joueur revient à sa dernière
	 * position acceptée et retrouve sa vitesse d'avant ; ni dégâts, ni expulsion ; il dérive ensuite librement.
	 */
	@GameTest(environment = ZERO_G, skyAccess = true)
	public void speedWithoutACauseIsRefused(GameTestHelper helper) {
		for (boolean emptyTank : new boolean[] {false, true}) {
			Client client = new Client(helper, new BlockPos(emptyTank ? 6 : 1, 12, 1)).jetpack(emptyTank);
			if (emptyTank) {
				SuitService.runtime(client.player).setHydrogen(0.0);
			}
			String label = emptyTank ? "réservoir vide" : "jetpack éteint";
			double fastest = 0.0;
			int refused = 0;
			for (int i = 0; i < 60; i++) {
				if (client.move(UP.scale(0.05 * (i + 1)))) {
					fastest = Math.max(fastest, client.velocity.length());
				} else {
					refused++;
					SuitTicker.tickPlayer(helper.getLevel(), client.player, helper.getLevel().getGameTime());
					helper.assertValueEqual(client.receive(), 1, label + " : une téléportation par refus");
				}
			}
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Élan] %s : %.2f blocs/tick au plus, %d refus sur 60", label, fastest, refused));
			helper.assertTrue(fastest <= SuitSettings.driftUnexplainedSpeed + 0.02, label + " : " + fastest + " blocs/tick sans cause");
			helper.assertTrue(refused >= 40, label + " : " + refused + " refus seulement");
			helper.assertValueEqual(client.player.getHealth(), 20.0F, label + " : aucun dégât");
			helper.assertFalse(client.player.hasDisconnected(), label + " : aucune expulsion");
			// Vitesse rendue : le client dérive comme avant son premier refus.
			helper.assertTrue(Math.abs(client.velocity.y - fastest) < 0.01, label + " : vitesse rendue " + client.velocity);
			int before = client.stats().refused;
			for (int i = 0; i < 20; i++) {
				helper.assertTrue(client.move(), label + " : la dérive qui suit est libre");
			}
			helper.assertValueEqual(client.stats().refused, before, label + " : refus pendant la dérive");
		}
		helper.succeed();
	}

	/** Plus de déplacements que le temps écoulé n'en permet : la rafale d'un réseau figé passe, pas un client qui accélère le temps. */
	@GameTest(environment = ZERO_G_ALONE, skyAccess = true)
	public void floodOfStepsIsBounded(GameTestHelper helper) {
		Client client = new Client(helper, new BlockPos(3, 12, 3));
		client.push(UP.scale(0.05));
		client.receive();
		int accepted = 0;
		while (accepted < 2000 && client.move()) {
			accepted++;
		}
		helper.assertTrue(accepted >= SuitSettings.driftPacketBurst, "rafale refusée après " + accepted + " déplacements");
		helper.assertTrue(accepted <= SuitSettings.driftPacketBurst + 60, accepted + " déplacements acceptés dans un tick");
		helper.succeed();
	}

	/** La poussée tue est payée comme la poussée annoncée ; celle-ci n'est jamais payée deux fois. */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 100)
	public void silentThrustIsPaidLikeAnnouncedThrust(GameTestHelper helper) {
		Client honest = new Client(helper, new BlockPos(1, 12, 1)).jetpack(true);
		Client silent = new Client(helper, new BlockPos(6, 12, 6)).jetpack(true);
		int ticks = 60;
		int[] tick = {0};
		double[] announced = {0.0};
		helper.onEachTick(() -> {
			if (tick[0] >= ticks) {
				return;
			}
			// Aller-retour vertical : chaque tick pousse.
			JetpackMotion.Command command = new JetpackMotion.Command(0, 0, tick[0] / 6 % 2 == 0 ? 1 : -1, false);
			announced[0] += JetpackMotion.step(honest.velocity, Vec3.ZERO, command, 0.0F, SuitSettings.jetpack()).throttle();
			honest.thrust(command, true);
			silent.thrust(command, false);
			tick[0]++;
		});
		helper.runAfterDelay(ticks + 10, () -> {
			double full = SuitSettings.hydrogenCapacity;
			double paid = (full - SuitService.runtime(honest.player).hydrogen()) / SuitSettings.jetpackHydrogenPerTick;
			double paidSilent = (full - SuitService.runtime(silent.player).hydrogen()) / SuitSettings.jetpackHydrogenPerTick;
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Élan] poussée annoncée %.1f, payée %.1f ; tue, payée %.1f", announced[0], paid, paidSilent));
			honest.assertHonest("poussée annoncée");
			silent.assertHonest("poussée tue");
			helper.assertTrue(Math.abs(paid - announced[0]) <= SuitSettings.throttleValidityTicks + 1.0, "client honnête : " + paid + " payés pour " + announced[0]);
			helper.assertTrue(paidSilent >= 0.9 * announced[0] - SuitSettings.driftThrustTolerance, "poussée tue : " + paidSilent + " payés pour " + announced[0]);
			helper.succeed();
		});
	}

	// --- Témoins honnêtes ------------------------------------------------------------------------------------------

	/** Dérive rapide sans jetpack : ni refus, ni hydrogène, aussi longtemps qu'elle dure, quelle que soit l'origine de la vitesse. */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 80)
	public void fastDriftIsFree(GameTestHelper helper) {
		Client drifter = new Client(helper, new BlockPos(1, 12, 1));
		Client idle = new Client(helper, new BlockPos(6, 12, 6)).jetpack(true);
		drifter.push(new Vec3(0.0, 5.0, 0.0));
		idle.push(new Vec3(0.0, 4.0, 0.0));
		drifter.receive();
		idle.receive();
		int[] tick = {0};
		helper.onEachTick(() -> {
			if (tick[0]++ < 50) {
				drifter.move();
				// Jetpack allumé, amortisseurs coupés, aucune touche.
				idle.thrust(JetpackMotion.Command.idle(false), true);
			}
		});
		helper.runAfterDelay(55, () -> {
			drifter.assertHonest("dérive à 100 m/s");
			idle.assertHonest("dérive à 80 m/s, jetpack allumé");
			helper.assertValueEqual(SuitService.runtime(idle.player).hydrogen(), SuitSettings.hydrogenCapacity, "hydrogène d'une dérive");
			helper.succeed();
		});
	}

	/** Pilotage au jetpack, commandes au hasard, avec et sans amortisseurs, élan hérité compris. */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 220)
	public void jetpackFlightIsNeverRefused(GameTestHelper helper) {
		Client client = new Client(helper, new BlockPos(3, 60, 3)).jetpack(true);
		client.push(new Vec3(0.4, 2.0, -0.3));
		client.receive();
		Random random = new Random(50);
		int[] tick = {0};
		helper.onEachTick(() -> {
			if (tick[0]++ < 200) {
				client.thrust(new JetpackMotion.Command(random.nextInt(3) - 1, random.nextInt(3) - 1, random.nextInt(3) - 1, random.nextInt(3) != 0), true);
			}
		});
		helper.runAfterDelay(205, () -> {
			client.assertHonest("vol au jetpack");
			helper.succeed();
		});
	}

	/** Réseau saccadé : sept déplacements dans un tick, puis rien pendant six, coups reçus au milieu ; le prix reste celui de l'annonce. */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 160)
	public void jerkyNetworkChangesNothing(GameTestHelper helper) {
		Client client = new Client(helper, new BlockPos(3, 60, 3)).jetpack(true);
		int[] tick = {0};
		double[] thrust = {0.0};
		helper.onEachTick(() -> {
			if (tick[0]++ >= 140) {
				return;
			}
			if (tick[0] % 35 == 10) {
				client.push(new Vec3(0.6, 0.4, 0.0).add(client.player.getKnownMovement()));
			}
			if (tick[0] % 7 != 0) {
				return;
			}
			for (int i = 0; i < 7; i++) {
				if (i == 3) {
					// Les paquets du serveur arrivent au milieu de la rafale.
					client.receive();
				}
				JetpackMotion.Command command = new JetpackMotion.Command(0, 0, tick[0] / 14 % 2 == 0 ? 1 : -1, true);
				thrust[0] += JetpackMotion.step(client.velocity, Vec3.ZERO, command, 0.0F, SuitSettings.jetpack()).throttle();
				client.thrust(command, true);
			}
		});
		helper.runAfterDelay(150, () -> {
			client.assertHonest("réseau saccadé");
			double paid = (SuitSettings.hydrogenCapacity - SuitService.runtime(client.player).hydrogen()) / SuitSettings.jetpackHydrogenPerTick;
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Élan] réseau saccadé : poussée %.1f, payée %.1f", thrust[0], paid));
			helper.assertTrue(paid <= thrust[0] + 3.0 * SuitSettings.throttleValidityTicks + SuitSettings.driftThrustTolerance, "réseau saccadé : " + paid
				+ " payés pour " + thrust[0]);
			helper.succeed();
		});
	}

	/** Saut d'un vaisseau à pleine vitesse (100 m/s), annoncé par le client ou imposé par le serveur : l'élan du vaisseau est gardé. */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 40)
	public void leavingAShipAtFullSpeedKeepsItsMomentum(GameTestHelper helper) {
		for (boolean forced : new boolean[] {false, true}) {
			ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(forced ? 9 : 2, 12, 4));
			TestCleanups.always(helper, ship::discard);
			Client client = new Client(helper, new BlockPos(1, 12, 1));
			ShipInteractGameTests.attach(helper, ship, client.player, new Vec3(2.5, 1.0, 2.5), 0.0F, 0.0F);
			ship.setVelocity(new Vector3d(0.0, 100.0, 0.0));
			helper.runAfterDelay(8, () -> {
				String label = forced ? "détachement imposé à 100 m/s" : "saut à 100 m/s";
				helper.assertTrue(ShipAttachable.isAttached(client.player), label + " : à bord");
				ServerShipAttachments.Session session = ServerShipAttachments.session(client.player);
				if (forced) {
					ServerShipAttachments.forceDetach(client.player, ServerShipAttachments.Reason.INVALID, true);
				} else {
					ServerShipAttachments.onLocalMove(client.player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), -1,
						ship.level().getGameTime(), new Vec3(2.5, 1.0, 2.5), Vec3.ZERO, 0.0F, 0.0F, 0));
				}
				helper.assertFalse(ShipAttachable.isAttached(client.player), label + " : détaché");
				client.receive();
				client.feet = client.player.position();
				Vec3 momentum = AttachFrames.pointVelocityPerTick(ship, ship.getTransform(), client.player.getEyePosition());
				helper.assertTrue(momentum.y > 4.0, label + " : vaisseau à " + momentum);
				// Le long du vaisseau, un peu de côté, puis au jetpack, amortisseurs réglés sur le vaisseau quitté.
				for (int i = 0; i < 5; i++) {
					helper.assertTrue(client.move(momentum), label + " : déplacement refusé, " + client.stats().lastUnexplained);
				}
				client.jetpack(true);
				for (int i = 0; i < 5; i++) {
					JetpackMotion.Command command = new JetpackMotion.Command(1, 0, 1, true, momentum);
					helper.assertTrue(client.thrust(command, true), label + " : jetpack refusé, " + client.stats().lastUnexplained);
				}
				client.assertHonest(label);
			});
		}
		helper.runAfterDelay(12, helper::succeed);
	}

	private static ShipBlockStorage deck() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		return storage;
	}

	/** Flèche, coup, explosion, charge de vent, vitesse posée par un autre mod : chacun arrive au client et y est reconnu. */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 60)
	public void everyServerPushIsRecognised(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		record Push(String name, Consumer<Client> action) {
		}
		List<Push> pushes = List.of(
			new Push("flèche", client -> {
				Arrow arrow = new Arrow(level, client.feet.x - 1.0, client.feet.y + 1.0, client.feet.z, new ItemStack(Items.ARROW), null);
				client.player.hurtServer(level, level.damageSources().arrow(arrow, null), 2.0F);
			}),
			new Push("recul", client -> {
				client.player.knockback(1.5, 1.0, 0.0, level.damageSources().generic(), 1.0F);
				client.player.hurtMarked = true;
			}),
			new Push("explosion", client -> level.explode(null, client.feet.x + 1.5, client.feet.y + 0.5, client.feet.z, 2.0F, Level.ExplosionInteraction.NONE)),
			new Push("autre mod", client -> {
				client.player.setDeltaMovement(new Vec3(0.3, 2.0, -0.4));
				client.player.hurtMarked = true;
			}));
		List<Client> clients = new ArrayList<>();
		for (int i = 0; i < pushes.size(); i++) {
			// Loin les uns des autres : une explosion ne pousse que le sien.
			Client client = new Client(helper, new BlockPos(3, 14 + 12 * i, 3));
			clients.add(client);
			pushes.get(i).action().accept(client);
		}
		helper.runAfterDelay(4, () -> {
			for (int i = 0; i < clients.size(); i++) {
				Client client = clients.get(i);
				String name = pushes.get(i).name();
				// Un paquet encore parti d'avant, puis la poussée, puis la dérive qui suit.
				helper.assertTrue(client.move(Vec3.ZERO), name + " : avant");
				client.receive();
				helper.assertTrue(client.velocity.length() > 0.1, name + " : aucune poussée reçue, " + client.velocity);
				for (int step = 0; step < 6; step++) {
					helper.assertTrue(client.move(), name + " : déplacement refusé, " + client.stats().lastUnexplained);
				}
				client.assertHonest(name);
			}
			helper.succeed();
		});
	}

	/** Téléportation qui arrête, qui garde l'élan (perle), qui en donne un (portail, commande d'un mod). */
	@GameTest(environment = ZERO_G, skyAccess = true)
	public void teleportsSettleTheKnownSpeed(GameTestHelper helper) {
		Client client = new Client(helper, new BlockPos(3, 12, 3));
		client.push(UP.scale(0.8));
		client.receive();
		helper.assertTrue(client.move(), "élan de départ");
		Vec3 at = client.feet;
		client.player.connection.teleport(at.x, at.y + 3.0, at.z, 0.0F, 0.0F);
		helper.assertValueEqual(client.receive(), 1, "téléportation simple");
		helper.assertTrue(client.velocity.equals(Vec3.ZERO) && client.move(), "arrêté");
		client.push(UP.scale(0.8));
		client.receive();
		helper.assertTrue(client.move(), "relancé");
		client.player.teleport(new TeleportTransition(helper.getLevel(), at, Vec3.ZERO, 0.0F, 0.0F,
			Relative.union(Relative.ROTATION, Relative.DELTA), TeleportTransition.DO_NOTHING));
		helper.assertValueEqual(client.receive(), 1, "perle");
		helper.assertTrue(client.velocity.distanceTo(UP.scale(0.8)) < 1.0E-6 && client.move() && client.move(), "élan gardé : " + client.velocity);
		client.player.teleport(new TeleportTransition(helper.getLevel(), at, new Vec3(0.0, 3.0, 0.0), 0.0F, 0.0F, TeleportTransition.DO_NOTHING));
		helper.assertValueEqual(client.receive(), 1, "portail");
		helper.assertTrue(client.velocity.y == 3.0 && client.move() && client.move(), "élan donné : " + client.velocity);
		client.assertHonest("téléportations");
		helper.succeed();
	}

	/** Créatif, spectateur, vol permis, lévitation, élytres, eau : une autre règle mène le joueur, le contrôle suit sa vitesse sans la juger. */
	@GameTest(environment = ZERO_G, skyAccess = true)
	public void otherWaysToFlyAreLeftAlone(GameTestHelper helper) {
		record Way(String name, Consumer<Client> start, double speed) {
		}
		List<Way> ways = List.of(
			new Way("créatif", client -> client.player.switchMode(GameType.CREATIVE), 1.5),
			new Way("spectateur", client -> client.player.switchMode(GameType.SPECTATOR), 1.5),
			new Way("vol permis", client -> client.player.getAbilities().mayfly = true, 1.5),
			new Way("lévitation", client -> client.player.addEffect(new MobEffectInstance(MobEffects.LEVITATION, 200, 3)), 1.0),
			new Way("élytres et fusée", client -> {
				client.player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
				client.player.startFallFlying();
			}, 1.7));
		for (Way way : ways) {
			Client client = new Client(helper, new BlockPos(3, 12, 3));
			way.start().accept(client);
			for (int i = 1; i <= 10; i++) {
				helper.assertTrue(client.move(UP.scale(way.speed() * i / 10.0)), way.name() + " : refusé à " + client.velocity);
			}
			client.assertHonest(way.name());
		}
		helper.succeed();
	}

	/** Chute dans un champ de gravité, puis sortie : l'élan de la chute est gardé, et le premier échantillon d'après n'est pas suspect. */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 40)
	public void fallingOutOfAGravityFieldKeepsItsSpeed(GameTestHelper helper) {
		ShipEntity ship = GravityGeneratorGameTests.singleBlock(helper, new BlockPos(3, 16, 3), 180.0);
		TestCleanups.always(helper, ship::discard);
		GravityGeneratorGameTests.field(ship, BlockPos.ZERO, 5, 5, 5);
		Client client = new Client(helper, new BlockPos(1, 13, 1));
		helper.assertTrue(EntityGravity.felt(client.player).y > 0.05, "champ retourné : on y tombe vers le haut");
		double[] speed = {0.0};
		int[] tick = {0};
		helper.onEachTick(() -> {
			if (tick[0]++ < 30) {
				if (EntityGravity.feltStrength(client.player) > 0.05) {
					speed[0] = (speed[0] + 0.08) * 0.98;
				}
				helper.assertTrue(client.move(UP.scale(speed[0])), "refusé à " + speed[0] + " bloc/tick");
			}
		});
		helper.runAfterDelay(35, () -> {
			helper.assertTrue(speed[0] > 0.5 && client.stats().judged > 5, "sorti du champ à " + speed[0] + ", " + client.stats().judged + " jugés");
			client.assertHonest("chute hors d'un champ");
			helper.succeed();
		});
	}

	/** Poussé par une coque lancée, sans jetpack : le joueur prend la vitesse de la coque. */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 40)
	public void aMovingHullPushesThePlayer(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(2, 12, 2));
		TestCleanups.always(helper, ship::discard);
		Client client = new Client(helper, new BlockPos(4, 13, 4));
		ship.setVelocity(new Vector3d(0.0, 30.0, 0.0));
		helper.runAfterDelay(6, () -> {
			// Posé sur la coque telle qu'il la voit, puis emporté par elle.
			double top = ship.getTransform().toWorld(new Vec3(2.5, 1.0, 2.5)).y;
			Vec3 start = new Vec3(client.feet.x, top + 0.01, client.feet.z);
			client.player.connection.teleport(start.x, start.y, start.z, 0.0F, 0.0F);
			client.receive();
			for (int i = 0; i < 4; i++) {
				helper.assertTrue(client.move(UP.scale(1.5)), "poussé par la coque : refusé, " + client.stats().lastUnexplained);
			}
			client.assertHonest("poussé à 30 m/s");
			helper.succeed();
		});
	}

	/** Contre des blocs : marche montée, rebond, élan retrouvé au bord d'un bloc ; et loin de tout, les mêmes déplacements sont refusés. */
	@GameTest(environment = ZERO_G, skyAccess = true)
	public void blocksExplainStepsAndRebounds(GameTestHelper helper) {
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 1, z), z >= 4 ? Blocks.STONE_SLAB : Blocks.AIR);
				helper.setBlock(new BlockPos(x, 0, z), Blocks.SLIME_BLOCK);
			}
		}
		Client client = new Client(helper, new BlockPos(3, 1, 1));
		client.push(new Vec3(0.0, 0.0, 0.3));
		client.receive();
		for (int i = 0; i < 6; i++) {
			helper.assertTrue(client.move(), "glissade sur le sol");
		}
		// Marche d'une dalle : un demi-bloc plus haut dans le même tick, sans élan vertical ensuite.
		helper.assertTrue(client.move(new Vec3(0.0, 0.5, 0.3)), "marche refusée : " + client.stats().lastUnexplained);
		helper.assertTrue(client.move(new Vec3(0.0, 0.0, 0.3)), "suite de la marche");
		client.assertHonest("marche");

		Client bouncer = new Client(helper, new BlockPos(3, 4, 1));
		bouncer.push(UP.scale(-0.7));
		bouncer.receive();
		for (int i = 0; i < 4; i++) {
			bouncer.move();
		}
		Vec3 floor = new Vec3(bouncer.feet.x, helper.absoluteVec(new Vec3(0.0, 1.0, 0.0)).y, bouncer.feet.z);
		helper.assertTrue(bouncer.move(floor.subtract(bouncer.feet)), "arrivée sur le slime");
		helper.assertTrue(bouncer.move(UP.scale(0.7)), "rebond refusé : " + bouncer.stats().lastUnexplained);
		bouncer.assertHonest("rebond");

		Client far = new Client(helper, new BlockPos(3, 40, 3));
		far.push(UP.scale(-0.7));
		far.receive();
		helper.assertTrue(far.move(), "dérive");
		helper.assertFalse(far.move(UP.scale(0.7)), "demi-tour dans le vide accepté");
		helper.succeed();
	}

	/** Règle vanilla {@code playerMovementCheck} coupée, comme le propriétaire d'une partie solo : aucun contrôle. */
	@GameTest(environment = ZERO_G, skyAccess = true)
	public void uncheckedMovementIsNeverJudged(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Client client = new Client(helper, new BlockPos(3, 12, 3));
		level.getGameRules().set(GameRules.PLAYER_MOVEMENT_CHECK, false, level.getServer());
		try {
			for (int i = 1; i <= 20; i++) {
				helper.assertTrue(client.move(UP.scale(0.15 * i)), "refusé à " + client.velocity);
			}
		} finally {
			level.getGameRules().set(GameRules.PLAYER_MOVEMENT_CHECK, true, level.getServer());
		}
		helper.assertValueEqual(client.stats().judged, 0, "déplacements jugés");
		helper.succeed();
	}

	/** Coût d'un déplacement jugé, jetpack compris. */
	@GameTest(environment = ZERO_G_ALONE, skyAccess = true)
	public void judgingAStepCostsLittle(GameTestHelper helper) {
		Client client = new Client(helper, new BlockPos(3, 12, 3)).jetpack(true);
		SuitRuntime runtime = SuitService.runtime(client.player);
		long[] nanos = new long[300];
		for (int i = 0; i < nanos.length; i++) {
			int direction = i / 5 % 2 == 0 ? 1 : -1;
			Vec3 next = client.velocity.add(UP.scale(0.05 * direction));
			Vec3 to = client.feet.add(next);
			client.player.connection.resetPosition();
			long start = System.nanoTime();
			DriftGuard.refuses(client.player, client.player.getBoundingBox(), to.x, to.y, to.z);
			nanos[i] = System.nanoTime() - start;
			helper.assertTrue(client.move(next), "refusé à " + client.velocity);
			runtime.setHydrogen(SuitSettings.hydrogenCapacity);
			if (client.stats().judged >= SuitSettings.driftPacketBurst - 4) {
				break;
			}
		}
		Arrays.sort(nanos);
		double median = nanos[nanos.length / 2 + 50] / 1000.0;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Élan] déplacement jugé : %.1f µs", median));
		helper.assertTrue(median < 200.0, "coût d'un déplacement : " + median + " µs");
		helper.succeed();
	}
}
