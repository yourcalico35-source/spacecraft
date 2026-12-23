package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.spacecraft.network.payload.BodyOrientationPayload;
import com.spacecraft.network.payload.SuitControlPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.orientation.BodyOrientation;
import com.spacecraft.survival.orientation.BodyOrientationState;
import com.spacecraft.survival.orientation.ServerBodyOrientation;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.vehicle.minecart.Minecart;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Orientation libre côté serveur (P6, point 7) avec des joueurs fictifs : acceptation en apesanteur (orbite de
 * l'overworld, y = 1300, facteur de gravité nul au-delà de 1200), refus hors conditions, validation des valeurs, débit
 * (rafale lue jusqu'au dernier payload, flot limité, retour vanilla jamais limité), expiration sans payload actif,
 * tolérance de 30 ticks, retrait à la mort et au changement de dimension ; à bord d'un vaisseau (étape 6), repère du
 * vaisseau exigé. Le serveur ne fait que filtrer et diffuser (attachement {@code spacecraft:body_orientation}) : le coût du
 * jetpack ne lit pas l'orientation (rien à tester côté serveur ; la poussée au contact est testée côté client).
 *
 * <p>Les joueurs fictifs ne sont jamais déplacés (leur connexion n'est pas tickée) : on les place à l'altitude voulue.
 */
public class BodyOrientationGameTests {
	private static final double ORBIT_Y = 1300.0;

	/** Joueur fictif au mode de jeu choisi (le mode par défaut du serveur de test est remplacé). */
	private static final class TestPlayer extends ServerPlayer {
		GameType mode = GameType.SURVIVAL;

		TestPlayer(MinecraftServer server, ServerLevel level, GameProfile profile, ClientInformation information) {
			super(server, level, profile, information);
		}

		@Override
		public GameType gameMode() {
			return mode;
		}
	}

	private static TestPlayer player(GameTestHelper helper, double dx, double y, boolean jetpack) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "test-orientation"), false);
		MinecraftServer server = helper.getLevel().getServer();
		TestPlayer player = new TestPlayer(server, helper.getLevel(), cookie.gameProfile(), cookie.clientInformation());
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		new EmbeddedChannel(connection);
		server.getPlayerList().placeNewPlayer(connection, player, cookie);
		player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
		player.setGameMode(GameType.SURVIVAL);
		BlockPos base = helper.absolutePos(new BlockPos(1, 1, 1));
		player.snapTo(base.getX() + 0.5 + dx, y, base.getZ() + 0.5, 0.0F, 0.0F);
		SuitService.runtime(player).set(SuitState.JETPACK_ON, jetpack);
		return player;
	}

	private static void remove(GameTestHelper helper, ServerPlayer... players) {
		for (ServerPlayer player : players) {
			player.level().getServer().getPlayerList().remove(player);
		}
	}

	private static Quaterniond look(double yaw, double pitch, double roll) {
		return BodyOrientation.fromLook(yaw, pitch, roll, new Quaterniond());
	}

	private static BodyOrientationPayload payload(Quaterniond q, double scale) {
		return new BodyOrientationPayload(-1, (float) (q.x * scale), (float) (q.y * scale), (float) (q.z * scale), (float) (q.w * scale), 10.0F,
			BodyOrientationPayload.ACTIVE);
	}

	private static BodyOrientationPayload payload(Quaterniond q) {
		return payload(q, 1.0);
	}

	private static @Nullable BodyOrientationState state(ServerPlayer player) {
		return player.getAttached(ModAttachments.BODY_ORIENTATION);
	}

	/** |cos| entre l'orientation diffusée et {@code q} (1 : même rotation). */
	private static double match(@Nullable BodyOrientationState state, Quaterniond q) {
		if (state == null) {
			return 0.0;
		}
		return Math.abs(state.x() * q.x + state.y() * q.y + state.z() * q.z + state.w() * q.w);
	}

	private static ServerBodyOrientation.Session session(ServerPlayer player) {
		return ServerBodyOrientation.session(player);
	}

	// --- (1) Acceptation -----------------------------------------------------------------------------

	/** En apesanteur, jetpack allumé : orientation acceptée et diffusée telle quelle, repère monde. */
	@GameTest(maxTicks = 40)
	public void acceptedInZeroGravityWithJetpack(GameTestHelper helper) {
		TestPlayer player = player(helper, 0.0, ORBIT_Y, true);
		Quaterniond q = look(30.0, 20.0, 90.0);
		helper.runAfterDelay(1, () -> ServerBodyOrientation.onPayload(player, payload(q)));
		helper.runAfterDelay(3, () -> {
			try {
				BodyOrientationState state = state(player);
				helper.assertTrue(state != null, "orientation non diffusée");
				helper.assertValueEqual(state.frameShipId(), -1, "repère");
				helper.assertTrue(match(state, q) > 0.99999, "orientation diffusée ≠ payload : " + state);
				helper.assertValueEqual(state.headPitch(), 10.0F, "tangage de tête");
				helper.assertValueEqual(session(player).accepted, 1, "payloads retenus");
				helper.assertValueEqual(session(player).syncs, 1, "diffusions");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	// --- (2) Refus -----------------------------------------------------------------------------------

	/** Refusée en gravité, jetpack éteint, assis, spectateur, mort : rien n'est diffusé. */
	@GameTest(maxTicks = 40)
	public void refusedOutsideTheConditions(GameTestHelper helper) {
		TestPlayer gravity = player(helper, 0.0, helper.absolutePos(new BlockPos(1, 1, 1)).getY() + 3.0, true);
		TestPlayer jetpackOff = player(helper, 1.0, ORBIT_Y, false);
		TestPlayer seated = player(helper, 2.0, ORBIT_Y, true);
		TestPlayer spectator = player(helper, 3.0, ORBIT_Y, true);
		TestPlayer dead = player(helper, 4.0, ORBIT_Y, true);
		spectator.mode = GameType.SPECTATOR;
		Minecart cart = EntityTypes.MINECART.create(helper.getLevel(), EntitySpawnReason.TRIGGERED);
		helper.assertTrue(cart != null, "chariot");
		cart.snapTo(seated.getX(), seated.getY(), seated.getZ(), 0.0F, 0.0F);
		helper.getLevel().addFreshEntity(cart);
		helper.assertTrue(seated.startRiding(cart, true, false), "joueur assis");
		dead.kill(helper.getLevel());
		TestPlayer[] players = {gravity, jetpackOff, seated, spectator, dead};
		Quaterniond q = look(0.0, 0.0, 45.0);
		helper.runAfterDelay(1, () -> {
			for (TestPlayer player : players) {
				ServerBodyOrientation.onPayload(player, payload(q));
			}
		});
		helper.runAfterDelay(3, () -> {
			try {
				String[] names = {"gravité", "jetpack éteint", "assis", "spectateur", "mort"};
				for (int i = 0; i < players.length; i++) {
					helper.assertTrue(state(players[i]) == null, "orientation diffusée malgré : " + names[i]);
					helper.assertValueEqual(session(players[i]).rejected, 1, "refus (" + names[i] + ")");
				}
			} finally {
				cart.discard();
				remove(helper, players);
			}
			helper.succeed();
		});
	}

	// --- (3) Validation ------------------------------------------------------------------------------

	/** NaN, infini, |q| = 0,5 ou 2 : ignorés (orientation précédente gardée) ; |q| = 1,05 : accepté et normalisé. */
	@GameTest(maxTicks = 40)
	public void invalidValuesAreIgnored(GameTestHelper helper) {
		TestPlayer player = player(helper, 0.0, ORBIT_Y, true);
		Quaterniond first = look(10.0, 0.0, 30.0);
		Quaterniond second = look(-60.0, 15.0, -100.0);
		helper.runAfterDelay(1, () -> ServerBodyOrientation.onPayload(player, payload(first)));
		helper.runAfterDelay(2, () -> ServerBodyOrientation.onPayload(player, new BodyOrientationPayload(-1, Float.NaN, 0.0F, 0.0F, 1.0F, 0.0F,
			BodyOrientationPayload.ACTIVE)));
		helper.runAfterDelay(3, () -> ServerBodyOrientation.onPayload(player, new BodyOrientationPayload(-1, 0.0F, Float.POSITIVE_INFINITY, 0.0F,
			1.0F, 0.0F, BodyOrientationPayload.ACTIVE)));
		helper.runAfterDelay(4, () -> ServerBodyOrientation.onPayload(player, payload(second, 0.5)));
		helper.runAfterDelay(5, () -> ServerBodyOrientation.onPayload(player, payload(second, 2.0)));
		helper.runAfterDelay(6, () -> ServerBodyOrientation.onPayload(player, new BodyOrientationPayload(-1, 0.0F, 0.0F, 0.0F, 1.0F, Float.NaN,
			BodyOrientationPayload.ACTIVE)));
		helper.runAfterDelay(8, () -> {
			helper.assertTrue(match(state(player), first) > 0.99999, "orientation précédente gardée : " + state(player));
			helper.assertValueEqual(session(player).rejected, 5, "valeurs refusées");
			ServerBodyOrientation.onPayload(player, payload(second, 1.05));
		});
		helper.runAfterDelay(10, () -> {
			try {
				BodyOrientationState state = state(player);
				helper.assertTrue(match(state, second) > 0.99999, "|q| = 1,05 accepté : " + state);
				double norm = state.x() * state.x() + state.y() * state.y() + state.z() * state.z() + state.w() * state.w();
				helper.assertTrue(Math.abs(norm - 1.0) < 1.0e-5, "orientation normalisée : |q|² = " + norm);
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	// --- (4) Débit -----------------------------------------------------------------------------------

	/**
	 * Rafale de dix payloads dans un tick (paquets groupés par le réseau) : tous lus dans la limite du seau, le dernier
	 * l'emporte, une seule diffusion.
	 */
	@GameTest(maxTicks = 40)
	public void burstKeepsTheLatestPayload(GameTestHelper helper) {
		TestPlayer player = player(helper, 0.0, ORBIT_Y, true);
		Quaterniond[] burst = new Quaterniond[10];
		for (int i = 0; i < burst.length; i++) {
			burst[i] = look(0.0, 0.0, 10.0 * (i + 1));
		}
		helper.runAfterDelay(1, () -> {
			for (Quaterniond q : burst) {
				ServerBodyOrientation.onPayload(player, payload(q));
			}
		});
		helper.runAfterDelay(3, () -> {
			try {
				BodyOrientationState state = state(player);
				helper.assertTrue(match(state, burst[burst.length - 1]) > 0.99999, "orientation diffusée ≠ la plus récente : " + state);
				helper.assertValueEqual(session(player).rejected, 0, "payloads refusés dans la rafale");
				helper.assertValueEqual(session(player).syncs, 1, "diffusions dans le tick");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Flot soutenu (dix payloads par tick pendant six ticks) : le seau en retient exactement dix, puis deux par tick
	 * (rafale + 2·(N − 1) sur N ticks) ; le reste est ignoré ; au plus une diffusion par tick.
	 */
	@GameTest(maxTicks = 40)
	public void sustainedFloodIsLimited(GameTestHelper helper) {
		TestPlayer player = player(helper, 0.0, ORBIT_Y, true);
		int[] sent = {0};
		int[] ticks = {0};
		helper.onEachTick(() -> {
			if (player.hasDisconnected() || sent[0] >= 60) {
				return;
			}
			ticks[0]++;
			for (int i = 0; i < 10; i++) {
				ServerBodyOrientation.onPayload(player, payload(look(0.0, 0.0, 3.0 * sent[0]++)));
			}
		});
		helper.runAfterDelay(10, () -> {
			try {
				ServerBodyOrientation.Session session = session(player);
				int expected = SuitSettings.orientationPacketBurst + SuitSettings.orientationPacketsPerTick * (ticks[0] - 1);
				helper.assertValueEqual(ticks[0], 6, "ticks de flot");
				helper.assertValueEqual(session.accepted, expected, "payloads retenus (rafale + 2 par tick)");
				helper.assertValueEqual(session.rejected, 60 - expected, "payloads ignorés");
				helper.assertTrue(session.syncs >= 1 && session.syncs <= ticks[0], "diffusions : " + session.syncs + " en " + ticks[0] + " ticks");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Un retour vanilla arrivé après une rafale qui a épuisé le seau est quand même pris : orientation retirée. */
	@GameTest(maxTicks = 40)
	public void inactiveIsNeverLimited(GameTestHelper helper) {
		TestPlayer player = player(helper, 0.0, ORBIT_Y, true);
		helper.runAfterDelay(1, () -> ServerBodyOrientation.onPayload(player, payload(look(0.0, 0.0, 45.0))));
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(state(player) != null, "orientation diffusée");
			for (int i = 0; i < 14; i++) {
				ServerBodyOrientation.onPayload(player, payload(look(0.0, 0.0, 50.0 + i)));
			}
			ServerBodyOrientation.onPayload(player, BodyOrientationPayload.inactive());
		});
		helper.runAfterDelay(5, () -> {
			try {
				helper.assertTrue(session(player).rejected > 0, "rafale au-delà du seau");
				helper.assertTrue(state(player) == null, "retour vanilla noyé dans la rafale : orientation encore diffusée");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Plus aucune orientation active reçue (retour vanilla perdu, client parti) alors que les conditions restent réunies :
	 * la diffusion expire après {@code orientationExpiryTicks} (50) ticks.
	 */
	@GameTest(maxTicks = 90)
	public void broadcastExpiresWithoutActivePayloads(GameTestHelper helper) {
		TestPlayer player = player(helper, 0.0, ORBIT_Y, true);
		helper.runAfterDelay(1, () -> ServerBodyOrientation.onPayload(player, payload(look(10.0, 5.0, 60.0))));
		helper.runAfterDelay(1 + SuitSettings.orientationExpiryTicks - 10, () -> helper.assertTrue(state(player) != null,
			"orientation retirée avant l'expiration"));
		helper.runAfterDelay(1 + SuitSettings.orientationExpiryTicks + 3, () -> {
			try {
				helper.assertTrue(state(player) == null, "orientation encore diffusée sans payload actif depuis "
					+ (SuitSettings.orientationExpiryTicks + 3) + " ticks");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	// --- (5) Tolérance -------------------------------------------------------------------------------

	/**
	 * Gravité rendue (joueur ramené au sol de la structure), payloads actifs à chaque tick : orientation gardée pendant la
	 * tolérance de 30 ticks, puis retirée. Un payload de retour vanilla la retire au tick suivant.
	 */
	@GameTest(maxTicks = 80)
	public void graceThenRemoval(GameTestHelper helper) {
		TestPlayer lingering = player(helper, 0.0, ORBIT_Y, true);
		TestPlayer leaving = player(helper, 2.0, ORBIT_Y, true);
		double ground = helper.absolutePos(new BlockPos(1, 1, 1)).getY() + 3.0;
		Quaterniond q = look(45.0, -10.0, 120.0);
		int[] tick = {0};
		helper.onEachTick(() -> {
			int now = tick[0]++;
			if (!lingering.hasDisconnected()) {
				ServerBodyOrientation.onPayload(lingering, payload(look(45.0, -10.0, 120.0 + 2.0 * now)));
			}
			if (now == 2) {
				ServerBodyOrientation.onPayload(leaving, payload(q));
			}
			if (now == 6) {
				ServerBodyOrientation.onPayload(leaving, BodyOrientationPayload.inactive());
			}
		});
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(state(lingering) != null && state(leaving) != null, "orientations diffusées en apesanteur");
			lingering.snapTo(lingering.getX(), ground, lingering.getZ());
		});
		helper.runAfterDelay(9, () -> helper.assertTrue(state(leaving) == null, "retour vanilla : orientation retirée tout de suite"));
		helper.runAfterDelay(5 + 25, () -> helper.assertTrue(state(lingering) != null, "orientation gardée pendant la tolérance"));
		helper.runAfterDelay(5 + 36, () -> {
			try {
				helper.assertTrue(state(lingering) == null, "orientation retirée après la tolérance");
				helper.assertTrue(session(lingering).rejected > 0, "payloads refusés après la tolérance");
			} finally {
				remove(helper, lingering, leaving);
			}
			helper.succeed();
		});
	}

	// --- (6) Mort et changement de dimension ---------------------------------------------------------

	/** Orientation diffusée retirée à la mort du joueur, et à son passage dans une autre dimension. */
	@GameTest(maxTicks = 60)
	public void removedOnDeathAndDimensionChange(GameTestHelper helper) {
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		if (nether == null) {
			throw helper.assertionException("pas de Nether dans le serveur de test");
		}
		TestPlayer dying = player(helper, 0.0, ORBIT_Y, true);
		TestPlayer traveller = player(helper, 2.0, ORBIT_Y, true);
		Quaterniond q = look(0.0, 30.0, 90.0);
		helper.runAfterDelay(1, () -> {
			ServerBodyOrientation.onPayload(dying, payload(q));
			ServerBodyOrientation.onPayload(traveller, payload(q));
		});
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(state(dying) != null && state(traveller) != null, "orientations diffusées");
			dying.kill(helper.getLevel());
			traveller.teleport(new TeleportTransition(nether, new Vec3(traveller.getX(), 200.0, traveller.getZ()), Vec3.ZERO, 0.0F, 0.0F,
				TeleportTransition.DO_NOTHING));
		});
		helper.runAfterDelay(5, () -> {
			try {
				helper.assertTrue(!dying.isAlive(), "joueur mort");
				helper.assertTrue(state(dying) == null, "orientation gardée après la mort");
				helper.assertTrue(traveller.level() == nether, "joueur passé dans le Nether");
				helper.assertTrue(state(traveller) == null, "orientation gardée après le changement de dimension");
			} finally {
				remove(helper, dying, traveller);
			}
			helper.succeed();
		});
	}

	/** Réapparition : la session de l'ancienne instance (morte) est oubliée, la nouvelle n'a ni session ni orientation. */
	@GameTest(maxTicks = 60)
	public void respawnForgetsTheOldInstance(GameTestHelper helper) {
		TestPlayer dying = player(helper, 0.0, ORBIT_Y, true);
		helper.runAfterDelay(1, () -> ServerBodyOrientation.onPayload(dying, payload(look(0.0, 0.0, 90.0))));
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(state(dying) != null, "orientation diffusée");
			helper.assertTrue(ServerBodyOrientation.sessionPlayer(dying.getUUID()) == dying, "session de l'instance vivante");
			dying.kill(helper.getLevel());
		});
		helper.runAfterDelay(6, () -> {
			ServerPlayer respawned = helper.getLevel().getServer().getPlayerList().respawn(dying, false, Entity.RemovalReason.KILLED);
			try {
				helper.assertTrue(respawned != dying, "nouvelle instance");
				helper.assertTrue(ServerBodyOrientation.sessionPlayer(dying.getUUID()) == null,
					"session encore tenue après la réapparition : " + ServerBodyOrientation.sessionPlayer(dying.getUUID()));
				helper.assertTrue(state(respawned) == null, "orientation sur la nouvelle instance");
			} finally {
				remove(helper, respawned);
			}
			helper.succeed();
		});
	}

	// --- Coût du jetpack (il ne lit ni l'orientation, ni le contact en apesanteur) -------------------

	/**
	 * Gravité naturelle nulle partout (lot isolé) : pour une même poussée annoncée (1,0 par tick), l'hydrogène facturé est
	 * le même avec ou sans orientation libre, en vol comme au contact d'un bloc (la poussée au contact est facturée comme
	 * en vol : le plancher est nul en apesanteur, seule la poussée annoncée compte).
	 */
	@GameTest(environment = "spacecraft-test:natural_gravity_off", maxTicks = 60)
	public void jetpackBillingIgnoresOrientationAndContact(GameTestHelper helper) {
		BlockPos base = helper.absolutePos(new BlockPos(1, 1, 1));
		TestPlayer orientedFlying = player(helper, 0.0, base.getY() + 4.0, true);
		TestPlayer plainFlying = player(helper, 2.0, base.getY() + 4.0, true);
		TestPlayer orientedOnBlock = player(helper, 4.0, base.getY(), true);
		helper.setBlock(new BlockPos(5, 0, 1), Blocks.STONE);
		TestPlayer[] players = {orientedFlying, plainFlying, orientedOnBlock};
		SuitControlPayload announced = new SuitControlPayload(0, (byte) 0, SuitControlPayload.encodeThrottle(1.0F), SuitControlPayload.ENGAGED);
		double[] start = new double[3];
		helper.onEachTick(() -> {
			for (TestPlayer player : players) {
				if (player.hasDisconnected()) {
					return;
				}
				SuitService.onControl(player, announced);
			}
			ServerBodyOrientation.onPayload(orientedFlying, payload(look(0.0, 70.0, 150.0)));
			ServerBodyOrientation.onPayload(orientedOnBlock, payload(look(0.0, -40.0, 90.0)));
		});
		helper.runAfterDelay(2, () -> {
			for (int i = 0; i < players.length; i++) {
				start[i] = SuitService.runtime(players[i]).hydrogen();
			}
		});
		helper.runAfterDelay(32, () -> {
			try {
				double[] burnt = new double[3];
				for (int i = 0; i < players.length; i++) {
					burnt[i] = start[i] - SuitService.runtime(players[i]).hydrogen();
				}
				helper.assertTrue(state(orientedFlying) != null && state(orientedOnBlock) != null, "orientations acceptées");
				helper.assertTrue(orientedFlying.getGravity() == 0.0, "apesanteur du lot : " + orientedFlying.getGravity());
				double expected = 30 * SuitSettings.jetpackHydrogenPerTick * announced.decodedThrottle();
				String report = String.format(Locale.ROOT, "orienté en vol %.6f L, sans orientation %.6f L, orienté au contact %.6f L (attendu %.6f)",
					burnt[0], burnt[1], burnt[2], expected);
				helper.assertTrue(Math.abs(burnt[0] - burnt[1]) < 1.0e-12 && Math.abs(burnt[2] - burnt[1]) < 1.0e-12, "coût différent : " + report);
				// 30 ticks de facturation entre les deux relevés (un de plus ou de moins selon l'ordre des rappels du tick).
				helper.assertTrue(Math.abs(burnt[1] - expected) <= SuitSettings.jetpackHydrogenPerTick + 1.0e-9, "facturation de la poussée annoncée : " + report);
			} finally {
				remove(helper, players);
			}
			helper.succeed();
		});
	}

	// --- (7) À bord : repère du vaisseau (étape 6) ---------------------------------------------------

	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	/**
	 * Pont 5×5 assemblé dans la structure puis placé en orbite (y = 1300, sans gravité), et pieds locaux au-dessus de son
	 * centre (relevés avant le déplacement).
	 */
	private static ShipEntity orbitingDeck(GameTestHelper helper, Vec3[] feet) {
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 5; z++) {
				helper.setBlock(new BlockPos(1 + x, 1, 1 + z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos top = helper.absolutePos(new BlockPos(3, 2, 3));
		feet[0] = ship.getTransform().toLocal(new Vec3(top.getX() + 0.5, top.getY() + 1.0, top.getZ() + 0.5));
		Vector3d position = new Vector3d(ship.getTransform().position()).add(0.0, ORBIT_Y - top.getY(), 0.0);
		ship.setPose(position, new Quaterniond());
		return ship;
	}

	/**
	 * Joueur attaché à un vaisseau en orbite : une orientation dans le repère du monde ou d'un autre vaisseau est ignorée,
	 * celle du repère du vaisseau acceptée et diffusée avec ce repère ; un joueur non attaché qui annonce ce vaisseau est
	 * ignoré.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void aboardTheShipFrameIsRequired(GameTestHelper helper) {
		Vec3[] feet = new Vec3[1];
		ShipEntity ship = orbitingDeck(helper, feet);
		TestPlayer aboard = player(helper, 0.0, ORBIT_Y, true);
		TestPlayer outside = player(helper, 3.0, ORBIT_Y, true);
		helper.assertTrue(ServerShipAttachments.serverAttach(aboard, ship, feet[0], 0.0F, 0.0F), "attache refusée");
		int shipId = ship.getId();
		Quaterniond q = look(30.0, -20.0, 90.0);
		helper.runAfterDelay(2, () -> {
			helper.assertTrue(ShipAttachable.isAttached(aboard), "joueur attaché");
			helper.assertTrue(aboard.getY() > 1200.0, "joueur en orbite avec le vaisseau : y = " + aboard.getY());
			ServerBodyOrientation.onPayload(aboard, new BodyOrientationPayload(-1, (float) q.x, (float) q.y, (float) q.z, (float) q.w, 0.0F,
				BodyOrientationPayload.ACTIVE));
			ServerBodyOrientation.onPayload(outside, new BodyOrientationPayload(shipId, (float) q.x, (float) q.y, (float) q.z, (float) q.w, 0.0F,
				BodyOrientationPayload.ACTIVE));
		});
		helper.runAfterDelay(3, () -> ServerBodyOrientation.onPayload(aboard, new BodyOrientationPayload(shipId + 7, (float) q.x, (float) q.y,
			(float) q.z, (float) q.w, 0.0F, BodyOrientationPayload.ACTIVE)));
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(state(aboard) == null, "repère monde ou d'un autre vaisseau accepté pour un joueur attaché");
			helper.assertValueEqual(session(aboard).rejected, 2, "orientations au mauvais repère refusées");
			helper.assertTrue(state(outside) == null, "repère d'un vaisseau accepté pour un joueur non attaché");
			helper.assertValueEqual(session(outside).rejected, 1, "refus du joueur non attaché");
			ServerBodyOrientation.onPayload(aboard, new BodyOrientationPayload(shipId, (float) q.x, (float) q.y, (float) q.z, (float) q.w, 5.0F,
				BodyOrientationPayload.ACTIVE));
		});
		helper.runAfterDelay(7, () -> {
			try {
				BodyOrientationState state = state(aboard);
				helper.assertTrue(state != null, "orientation au repère du vaisseau refusée");
				helper.assertValueEqual(state.frameShipId(), shipId, "repère diffusé");
				helper.assertTrue(match(state, q) > 0.99999, "orientation locale diffusée telle quelle : " + state);
			} finally {
				remove(helper, aboard, outside);
				ship.discard();
			}
			helper.succeed();
		});
	}
}
