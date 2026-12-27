package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.mixin.ServerGamePacketListenerImplAccessor;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.network.payload.ShipViewPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.HullGuard;
import com.spacecraft.ship.attach.HullPath;
import com.spacecraft.ship.attach.SafeArrival;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipBlocksAround;
import com.spacecraft.ship.attach.ShipEntityCollisions;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.collision.ContactSolver;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.world.ShipPhysicsWorld;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.mixin.PlayerPoseInvoker;
import com.spacecraft.test.mixin.VehicleListenerAccessor;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.entity.vehicle.minecart.Minecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Coques en mouvement face à un joueur non attaché (audit de sécurité du 2026-12-05, 1.H2, sixième passage, {@link HullGuard},
 * docs/P3_DESIGN.md §20) : vue annoncée bornée, refus d'un client modifié qui traverse une coque mobile (paroi, sortie vers
 * l'intérieur, saut de vue, recul), poussée d'un joueur immobile ou muet, revendication après une traversée, et clients honnêtes
 * simulés ({@link HonestClientSim}) jamais corrigés : marche, rotation, 60 m/s, coincé contre le monde, planeur. Joueurs fictifs :
 * vues et paquets {@code Pos} injectés.
 */
public class HullGuardGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;
	/** Règle {@code player_movement_check} fausse : le garde ne contrôle personne. */
	private static final String UNCHECKED = "spacecraft-test:hull_guard_unchecked";
	/** Lot seul : mesures de coût. */
	private static final String PERF = "spacecraft-test:hull_guard_perf";
	/** Gravité des vaisseaux (cas réel : un vaisseau garé réveillé retombe sur ce qui le porte). */
	private static final String GRAVITY = "spacecraft-test:ship_gravity";

	// --- Outils ---------------------------------------------------------------------------------

	/** Vue annoncée : chaque vaisseau au tick donné (paires vaisseau, tick). */
	static void announce(ServerPlayer player, ShipEntity ship, double tick) {
		HullGuard.onView(player, new ShipViewPayload(List.of(new ShipViewPayload.Entry(ship.getId(), tick))));
	}

	/** Départ dans l'ordre du jeu : {@code disconnect}, puis le retrait de la liste (départ, sauvegarde, descente de monture). */
	private static void remove(GameTestHelper helper, ServerPlayer... players) {
		for (ServerPlayer player : players) {
			if (player != null) {
				player.disconnect();
				helper.getLevel().getServer().getPlayerList().remove(player);
			}
		}
	}

	/**
	 * Cabine ouverte en z : plancher (local y = 0) de x = 0 à 5, paroi arrière (x de 0 à 1) et proue (x de 5 à 6) de y = 1 à 4 ;
	 * z de 0 à 5. Intérieur : x de 1 à 5.
	 */
	private static ShipEntity cabin(GameTestHelper helper, BlockPos origin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(5, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 3, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(5, 1, 0), new BlockPos(5, 3, 4), TopologyTests.armor());
		return TopologyTests.spawn(helper, storage, origin);
	}

	/** Paquet de position vanilla (client modifié) ; vrai s'il est accepté au bit près. Confirme d'abord une téléportation en attente. */
	static boolean move(ServerPlayer player, Vec3 feet) {
		acceptTeleport(player);
		player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(feet, false, false));
		return player.position().equals(feet);
	}

	/**
	 * Joueur fictif posé aux pieds {@code feet}, position jugée au tick de vue {@code tick} pour les vaisseaux proches (comme après un
	 * détachement : {@link HullGuard#seed}) : le client y était quand il voyait cette pose. Sans cela, une position posée par le test
	 * (hors de tout jugement) partirait du repli du garde, en arrière de la vue annoncée.
	 */
	static void place(ServerPlayer player, Vec3 feet, double tick) {
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		HullGuard.seed(player, null, tick);
	}

	/** Confirme la téléportation en attente, s'il y en a une (comme le client). */
	static void acceptTeleport(ServerPlayer player) {
		if (((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$awaitingPosition() != null) {
			ShipAttachGameTests.acceptTeleport(player);
		}
	}

	/** {@code count} actions, une par tick, à partir du tick {@code first} ; puis {@code end} au tick suivant. */
	private static void eachTick(GameTestHelper helper, int first, int count, IntConsumer action, Runnable end) {
		for (int i = 0; i < count; i++) {
			int index = i;
			helper.runAfterDelay(first + i, () -> action.accept(index));
		}
		helper.runAfterDelay(first + count, end);
	}

	/** Pieds locaux de la boîte du joueur dans le vaisseau à la pose {@code pose} : la boîte recoupe-t-elle un bloc, au-delà du jeu ? */
	private static boolean overlaps(ShipEntity ship, ShipTransform pose, ServerPlayer player) {
		return HullPath.overlaps(ship.getStorage(), pose, player.getBoundingBox(), AttachSettings.contactSlack);
	}

	// --- Vue annoncée ---------------------------------------------------------------------------

	/** Vaisseau d'un bloc d'armure au repos, à la position relative {@code origin}. */
	private static ShipEntity block(GameTestHelper helper, BlockPos origin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		return TopologyTests.spawn(helper, storage, origin);
	}

	/**
	 * Bornes de la vue annoncée (septième passage) : un tick futur est ramené à maintenant ; un recul de 10 ticks, à 3 sous le
	 * plancher du vaisseau ; une extrapolation depuis une entrée réelle de l'historique est gardée, au-delà de 5 ticks ou depuis un
	 * tick fractionnaire elle est ignorée ; un recalage d'horloge annoncé abaisse le plancher, au plus une fois par
	 * {@link AttachSettings#hullResyncCooldown} ticks ; un identifiant sans vaisseau et un doublon sont ignorés ; au-delà de 8
	 * entrées, le reste est ignoré, et le codec refuse une vue de 9 entrées (déconnexion).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 20)
	public void viewTicksAreBounded(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 2), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 2));
		ship.setVelocity(new Vector3d(1.0, 0.0, 0.0));
		List<ShipEntity> others = new ArrayList<>();
		for (int i = 0; i < 9; i++) {
			others.add(block(helper, new BlockPos(1 + i, 6, 8)));
		}
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 feet = helper.absoluteVec(new Vec3(4.0, 3.0, 6.0));
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		helper.runAfterDelay(4, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				double lag = ShipBlocksAround.lagTicks(player.connection.latency()) + AttachSettings.poseLagMargin;
				announce(player, ship, now - 1000.0);
				helper.assertValueEqual(HullGuard.pendingViewTick(player, ship.getId()), now - lag, "vue trop ancienne");
				announce(player, ship, now + 50.0);
				helper.assertValueEqual(HullGuard.pendingViewTick(player, ship.getId()), (double) now, "vue future");
				announce(player, ship, now - 10.0);
				helper.assertValueEqual(HullGuard.pendingViewTick(player, ship.getId()), now - AttachSettings.poseTickRewind, "recul de 10 ticks");
				announce(player, ship, now - 1.5);
				helper.assertValueEqual(HullGuard.pendingViewTick(player, ship.getId()), now - 1.5, "recul de 1,5 tick");
				// Extrapolation de 2,5 ticks depuis l'entrée du tick now − 1 : gardée, au-delà de maintenant.
				view(player, new ShipViewPayload.Entry(ship.getId(), now + 1.5, 2.5, 0));
				helper.assertValueEqual(HullGuard.pendingViewTick(player, ship.getId()), now + 1.5, "pose extrapolée");
				helper.assertValueEqual(HullGuard.pendingViewExtrapolation(player, ship.getId()), 2.5, "durée d'extrapolation");
				view(player, new ShipViewPayload.Entry(ship.getId(), now + 5.0, 6.0, 0));
				helper.assertValueEqual(HullGuard.pendingViewExtrapolation(player, ship.getId()), 0.0, "extrapolation de 6 ticks gardée");
				helper.assertValueEqual(HullGuard.pendingViewTick(player, ship.getId()), (double) now, "extrapolation de 6 ticks : tick");
				view(player, new ShipViewPayload.Entry(ship.getId(), now + 1.5, 2.0, 0));
				helper.assertValueEqual(HullGuard.pendingViewExtrapolation(player, ship.getId()), 0.0, "extrapolation d'un tick fractionnaire");
				// Recalage d'horloge annoncé : plancher abaissé une fois, puis plus avant 20 ticks.
				view(player, new ShipViewPayload.Entry(ship.getId(), now - 10.0, 0.0, 1));
				helper.assertValueEqual(HullGuard.pendingViewTick(player, ship.getId()), now - 10.0, "recalage annoncé");
				view(player, new ShipViewPayload.Entry(ship.getId(), now - 15.0, 0.0, 2));
				helper.assertValueEqual(HullGuard.pendingViewTick(player, ship.getId()), now - 13.0, "second recalage dans l'intervalle");
				// Identifiant sans vaisseau ; doublon.
				view(player, new ShipViewPayload.Entry(ship.getId() + 1000, now - 1.0));
				helper.assertValueEqual(HullGuard.pendingViewSize(player), 0, "identifiant sans vaisseau retenu");
				view(player, new ShipViewPayload.Entry(ship.getId(), now - 1.0), new ShipViewPayload.Entry(ship.getId(), now - 2.0));
				helper.assertValueEqual(HullGuard.pendingViewSize(player), 1, "doublon retenu");
				helper.assertValueEqual(HullGuard.pendingViewTick(player, ship.getId()), now - 1.0, "première entrée du doublon");
				List<ShipViewPayload.Entry> entries = new ArrayList<>();
				for (ShipEntity other : others) {
					entries.add(new ShipViewPayload.Entry(other.getId(), now - 4.0));
				}
				HullGuard.onView(player, new ShipViewPayload(entries));
				helper.assertValueEqual(HullGuard.pendingViewSize(player), AttachSettings.hullViewMaxEntries, "entrées retenues");
				helper.assertTrue(!Double.isNaN(HullGuard.pendingViewTick(player, others.get(7).getId())), "huitième entrée retenue");
				helper.assertTrue(Double.isNaN(HullGuard.pendingViewTick(player, others.get(8).getId())), "neuvième entrée ignorée");
				RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
				buf.writeVarInt(ShipViewPayload.MAX_ENTRIES + 1);
				for (int i = 0; i <= ShipViewPayload.MAX_ENTRIES; i++) {
					buf.writeVarInt(i);
					buf.writeDouble(now);
					buf.writeDouble(0.0);
					buf.writeByte(0);
				}
				boolean refused = false;
				try {
					ShipViewPayload.CODEC.decode(buf);
				} catch (RuntimeException expected) {
					refused = true;
				}
				helper.assertTrue(refused, "vue de 9 entrées lue");
				// Hors contrôle (créatif) : la vue en attente est abandonnée dès sa vue suivante (point mineur 3). Joueur fictif dont le
				// mode change (celui de survivalPlayer est figé).
				GameType[] mode = {GameType.SURVIVAL};
				ServerPlayer switching = switchingPlayer(helper, mode);
				switching.snapTo(feet.x, feet.y, feet.z + 1.0, 0.0F, 0.0F);
				announce(switching, ship, now - 1.0);
				helper.assertValueEqual(HullGuard.pendingViewSize(switching), 1, "vue en attente avant le créatif");
				mode[0] = GameType.CREATIVE;
				announce(switching, ship, now - 1.0);
				helper.assertValueEqual(HullGuard.pendingViewSize(switching), 0, "vue gardée hors contrôle");
				remove(helper, switching);
			} finally {
				remove(helper, player);
				ship.discard();
				others.forEach(ShipEntity::discard);
			}
			helper.succeed();
		});
	}

	/** Joueur fictif dont le mode de jeu est {@code mode[0]} (celui de {@code ShipAttachGameTests.survivalPlayer} est figé). */
	private static ServerPlayer switchingPlayer(GameTestHelper helper, GameType[] mode) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "test-mock-switching"), false);
		ServerPlayer player = new ServerPlayer(helper.getLevel().getServer(), helper.getLevel(), cookie.gameProfile(), cookie.clientInformation()) {
			@Override
			public GameType gameMode() {
				return mode[0];
			}
		};
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		new EmbeddedChannel(connection);
		helper.getLevel().getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
		player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
		player.setGameMode(GameType.SURVIVAL);
		acceptTeleport(player);
		return player;
	}

	/** Vue annoncée faite des entrées {@code entries}. */
	private static void view(ServerPlayer player, ShipViewPayload.Entry... entries) {
		HullGuard.onView(player, new ShipViewPayload(List.of(entries)));
	}

	// --- Continuité (septième passage) ---------------------------------------------------------

	/**
	 * Dérive sous le seuil puis saut de vue (revue du septième passage, B1 a) : position jugée à t − 16, devant la proue d'une cabine à
	 * 5 m/s ; deux paquets de 0,9 millionième de bloc, acceptés sans jugement : la position jugée les suit. Puis vue à t et pas dans la
	 * cabine : refusé (l'écart est rejoué) ; revendication de l'intérieur à t : refusée. Même chose après un déplacement serveur hors
	 * de tout jugement (piston, autre mod), dans le même tick et au tick suivant (après la fin de tick) : la continuité est gardée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void driftBelowThresholdThenViewJumpIsReplayed(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(1, 2, 5));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		List<ServerPlayer> players = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			players.add(ShipAttachGameTests.survivalPlayer(helper));
		}
		long[] start = {0L};
		helper.runAfterDelay(20, () -> {
			long now = helper.getLevel().getGameTime();
			start[0] = now;
			double lag = ShipBlocksAround.lagTicks(players.get(0).connection.latency()) + AttachSettings.poseLagMargin;
			ShipTransform old = HonestClientSim.pose(ship, now - lag);
			for (int i = 0; i < players.size(); i++) {
				ServerPlayer player = players.get(i);
				Vec3 feet = old.toWorld(new Vec3(6.4, 1.0, 1.0 + 0.6 * i));
				place(player, feet, now - lag);
				announce(player, ship, now - lag);
				Vec3 at = feet.add(0.0, 0.0, 0.01);
				helper.assertTrue(move(player, at), "position de départ refusée (" + i + ")");
				if (i < 2) {
					for (int step = 0; step < 2; step++) {
						at = at.add(0.9E-6, 0.0, 0.0);
						helper.assertTrue(move(player, at), "dérive refusée (" + i + ")");
					}
					helper.assertValueEqual(HullGuard.judgedPosition(player), player.position(), "position jugée après la dérive (" + i + ")");
				} else {
					// Déplacement serveur hors de tout jugement (comme un piston) : 0,1 bloc vers l'avant, hors de la coque.
					player.setPos(at.x + 0.1, at.y, at.z);
				}
			}
			ShipTransform current = HonestClientSim.pose(ship, now);
			for (int i : new int[] {0, 2}) {
				ServerPlayer player = players.get(i);
				announce(player, ship, now);
				helper.assertTrue(!move(player, current.toWorld(new Vec3(3.0, 1.0, 1.01 + 0.6 * i))), "cabine acceptée après le saut (" + i + ")");
			}
			for (int i : new int[] {1, 3}) {
				claim(players.get(i), ship, now, new Vec3(3.0, 1.0, 1.0 + 0.6 * i));
				helper.assertTrue(!ShipAttachable.isAttached(players.get(i)), "attaché dans la cabine (" + i + ")");
			}
			// Revendication refusée, rien d'écrit : la pose jugée d'avant le déplacement hors jugement vaut toujours.
			helper.assertValueEqual(HullGuard.judgedShipTick(players.get(3), ship.getId()), now - lag, "continuité rompue hors jugement");
		});
		// Au tick suivant : la fin de tick a vu la position déplacée hors jugement.
		helper.runAfterDelay(21, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				ShipTransform current = HonestClientSim.pose(ship, now);
				// Poussé par la fin de tick (la proue l'a atteint) : le client confirme avant sa vue suivante.
				acceptTeleport(players.get(4));
				announce(players.get(4), ship, now);
				helper.assertTrue(!move(players.get(4), current.toWorld(new Vec3(3.0, 1.0, 3.41))), "cabine acceptée après la fin de tick");
				acceptTeleport(players.get(5));
				helper.assertTrue(!Double.isNaN(HullGuard.judgedShipTick(players.get(5), ship.getId())), "continuité rompue en fin de tick");
				claim(players.get(5), ship, now, new Vec3(3.0, 1.0, 4.0));
				helper.assertTrue(!ShipAttachable.isAttached(players.get(5)), "attaché dans la cabine après la fin de tick");
				helper.assertTrue(now == start[0] + 1, "tick suivant");
			} finally {
				remove(helper, players.toArray(new ServerPlayer[0]));
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Entrée de 0,0005 bloc dans la face puis saut de vue (B1 b) : position jugée à t − 16 dans la face de la proue d'une cabine à
	 * 5 m/s, de moins que le jeu ; rejeu à l'arrêt (vue suivante) sans correction : la position jugée reste la vraie, non celle qu'il
	 * aurait atteinte. Puis, après la fin de tick, vue à t et pas dans la cabine : refusé ; revendication de l'intérieur : refusée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void nearFaceEntryThenViewJumpIsReplayed(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(1, 2, 5));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		ServerPlayer mover = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer claimer = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(20, () -> {
			long now = helper.getLevel().getGameTime();
			double lag = ShipBlocksAround.lagTicks(mover.connection.latency()) + AttachSettings.poseLagMargin;
			ShipTransform old = HonestClientSim.pose(ship, now - lag);
			int lane = 0;
			for (ServerPlayer player : List.of(mover, claimer)) {
				double z = 1.5 + 2.0 * lane++;
				place(player, old.toWorld(new Vec3(6.4, 1.0, z)), now - lag);
				announce(player, ship, now - lag);
				helper.assertTrue(move(player, old.toWorld(new Vec3(6.2995, 1.0, z))), "0,0005 dans la face refusé");
				helper.assertTrue(overlaps(ship, old, player) == false, "montage : au-delà du jeu");
				announce(player, ship, now - lag);
				announce(player, ship, now);
				helper.assertValueEqual(ServerShipAttachments.session(player).hullPushes, 0, "corrigé de moins que le jeu");
				helper.assertValueEqual(HullGuard.judgedPosition(player), player.position(), "position jugée après le rejeu à l'arrêt");
			}
		});
		helper.runAfterDelay(21, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				ShipTransform current = HonestClientSim.pose(ship, now);
				acceptTeleport(mover);
				announce(mover, ship, now);
				helper.assertTrue(!move(mover, current.toWorld(new Vec3(3.0, 1.0, 1.5))), "cabine acceptée après le saut");
				acceptTeleport(claimer);
				claim(claimer, ship, now, new Vec3(3.0, 1.0, 3.5));
				helper.assertTrue(!ShipAttachable.isAttached(claimer), "attaché dans la cabine");
			} finally {
				remove(helper, mover, claimer);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Éviction par identifiants inventés puis saut de vue (B1 c). Au tick T : position jugée à T − 16 devant la proue d'une cabine à
	 * 5 m/s ; trois vues de huit identifiants inventés (ignorées : aucun rang pris) ; puis quinze vaisseaux réels au repos, à portée,
	 * vus à T avec la cabine à T − 16 (seize rangs pris), et un pas (vue consommée). Au tick suivant, un seizième vaisseau au repos, vu
	 * avant la cabine : il prend le rang le moins récent sans pose jugée, jamais celui de la cabine (le premier). Vue de la cabine à
	 * T + 1 et pas dans la cabine : refusé ; revendication de l'intérieur : refusée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void evictionByInventedIdsThenViewJumpIsReplayed(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(1, 2, 5));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		List<ShipEntity> resting = new ArrayList<>();
		for (int i = 0; i < 16; i++) {
			resting.add(block(helper, new BlockPos(1 + i % 8, 9 + i / 8, 2)));
		}
		ServerPlayer mover = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer claimer = ShipAttachGameTests.survivalPlayer(helper);
		List<ServerPlayer> players = List.of(mover, claimer);
		helper.runAfterDelay(20, () -> {
			long now = helper.getLevel().getGameTime();
			double lag = ShipBlocksAround.lagTicks(mover.connection.latency()) + AttachSettings.poseLagMargin;
			ShipTransform old = HonestClientSim.pose(ship, now - lag);
			for (int p = 0; p < players.size(); p++) {
				ServerPlayer player = players.get(p);
				Vec3 feet = old.toWorld(new Vec3(6.4, 1.0, 1.5 + 2.0 * p));
				place(player, feet, now - lag);
				announce(player, ship, now - lag);
				helper.assertTrue(move(player, feet.add(0.0, 0.0, 0.01)), "position de départ refusée");
				for (int round = 0; round < 3; round++) {
					List<ShipViewPayload.Entry> invented = new ArrayList<>();
					for (int i = 0; i < 8; i++) {
						invented.add(new ShipViewPayload.Entry(ship.getId() + 1000 + 8 * round + i, now));
					}
					HullGuard.onView(player, new ShipViewPayload(invented));
				}
				helper.assertValueEqual(HullGuard.pendingViewSize(player), 0, "identifiants inventés retenus");
				for (int first = 0; first < 15; first += 7) {
					List<ShipViewPayload.Entry> real = new ArrayList<>();
					real.add(new ShipViewPayload.Entry(ship.getId(), now - lag));
					for (int i = first; i < Math.min(first + 7, 15); i++) {
						real.add(new ShipViewPayload.Entry(resting.get(i).getId(), now));
					}
					HullGuard.onView(player, new ShipViewPayload(real));
					helper.assertValueEqual(HullGuard.pendingViewSize(player), real.size(), "vaisseaux au repos sans rang");
				}
				helper.assertTrue(move(player, player.position().add(0.0, 0.0, 0.01)), "pas refusé après les vues");
				helper.assertValueEqual(HullGuard.judgedShipTick(player, ship.getId()), now - lag, "pose jugée de la cabine");
			}
		});
		// Au tick suivant (fin de tick sans effet : position jugée à T, client actif).
		helper.runAfterDelay(21, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				double lag = ShipBlocksAround.lagTicks(mover.connection.latency()) + AttachSettings.poseLagMargin;
				for (ServerPlayer player : players) {
					view(player, new ShipViewPayload.Entry(resting.get(15).getId(), now), new ShipViewPayload.Entry(ship.getId(), now));
					helper.assertTrue(!Double.isNaN(HullGuard.pendingViewTick(player, resting.get(15).getId())), "seizième vaisseau sans rang");
					helper.assertValueEqual(HullGuard.judgedShipTick(player, ship.getId()), now - 1 - lag, "pose jugée de la cabine oubliée");
				}
				ShipTransform current = HonestClientSim.pose(ship, now);
				helper.assertTrue(!move(mover, current.toWorld(new Vec3(3.0, 1.0, 1.52))), "cabine acceptée après l'éviction");
				claim(claimer, ship, now, new Vec3(3.0, 1.0, 3.5));
				helper.assertTrue(!ShipAttachable.isAttached(claimer), "attaché dans la cabine après l'éviction");
			} finally {
				remove(helper, mover, claimer);
				ship.discard();
				resting.forEach(ShipEntity::discard);
			}
			helper.succeed();
		});
	}

	/**
	 * Pose du détachement annoncé (septième passage, point mineur 5 ; huitième passage, BL-1) : la position vaut au tick de la pose qui
	 * a servi au placement : le {@code poseTick} retenu quand le joueur y est placé ; maintenant quand il est placé ailleurs (balayage
	 * arrêté entre la pose courante et la cible) ou que le serveur a remplacé la pose par la pose courante (pont téléporté depuis :
	 * balayage impossible, joueur placé à la pose courante et corrigé). Pont à 3 m/s, trois joueurs attachés : le premier détaché à
	 * t − 3 ; le deuxième à t − 7, son balayage vers la pose retenue arrêté par un bloc posé derrière lui (place corrigée : la position
	 * vaut maintenant) ; le troisième à t − 3 après une téléportation signalée du pont.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void detachSeedFollowsTheRetainedPose(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		ShipEntity deck = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 5));
		List<ServerPlayer> players = List.of(ShipAttachGameTests.survivalPlayer(helper), ShipAttachGameTests.survivalPlayer(helper),
			ShipAttachGameTests.survivalPlayer(helper));
		List<Vec3> places = List.of(new Vec3(1.5, 1.0, 1.5), new Vec3(3.5, 1.0, 3.5), new Vec3(2.5, 1.0, 2.5));
		helper.runAfterDelay(2, () -> {
			for (int i = 0; i < players.size(); i++) {
				ServerPlayer player = players.get(i);
				Vec3 feet = AttachFrames.worldPosition(deck.getTransform(), places.get(i), player.getEyeHeight());
				player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
				claim(player, deck, helper.getLevel().getGameTime(), places.get(i));
				helper.assertTrue(ShipAttachable.isAttached(player), "attache refusée (" + i + ")");
			}
			deck.setVelocity(new Vector3d(3.0, 0.0, 0.0));
		});
		helper.runAfterDelay(12, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				ServerPlayer kept = players.get(0);
				detach(kept, now - 3.0, places.get(0));
				helper.assertTrue(!ShipAttachable.isAttached(kept), "toujours attaché");
				helper.assertValueEqual(HullGuard.judgedShipTick(kept, deck.getId()), now - 3.0, "pose retenue : pose jugée du pont");
				helper.assertValueEqual(HullGuard.judgedPositionTick(kept), now - 3.0, "pose retenue : tick de la position");
				helper.assertValueEqual(HullGuard.judgedPosition(kept), kept.position(), "pose retenue : position jugée");
				// Bloc posé juste derrière le joueur (sa face +x entre la place à t − 7, 1,05 bloc plus loin en −x, et la boîte).
				ServerPlayer swept = players.get(2);
				AABB box = swept.getBoundingBox();
				BlockPos wall = BlockPos.containing(Math.floor(box.minX) - 0.5, box.minY + 0.5, (box.minZ + box.maxZ) / 2.0);
				helper.getLevel().setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
				int sweptTeleports = ServerShipAttachments.session(swept).teleports;
				detach(swept, now - 7.0, places.get(2));
				helper.getLevel().setBlockAndUpdate(wall, Blocks.AIR.defaultBlockState());
				helper.assertTrue(!ShipAttachable.isAttached(swept), "toujours attaché (balayage arrêté)");
				helper.assertTrue(ServerShipAttachments.session(swept).teleports > sweptTeleports, "balayage non arrêté par le bloc");
				helper.assertValueEqual(HullGuard.judgedShipTick(swept, deck.getId()), (double) now, "balayage arrêté : pose jugée du pont");
				helper.assertValueEqual(HullGuard.judgedPositionTick(swept), (double) now, "balayage arrêté : tick de la position");
				helper.assertValueEqual(HullGuard.judgedPosition(swept), swept.position(), "balayage arrêté : position jugée");
				deck.markTeleported();
				ServerPlayer replaced = players.get(1);
				int teleports = ServerShipAttachments.session(replaced).teleports;
				detach(replaced, now - 3.0, places.get(1));
				helper.assertTrue(!ShipAttachable.isAttached(replaced), "toujours attaché (pose remplacée)");
				helper.assertTrue(ServerShipAttachments.session(replaced).teleports > teleports, "client non corrigé");
				helper.assertValueEqual(HullGuard.judgedShipTick(replaced, deck.getId()), (double) now, "pose remplacée : pose jugée du pont");
				helper.assertValueEqual(HullGuard.judgedPosition(replaced), replaced.position(), "pose remplacée : position jugée");
			} finally {
				remove(helper, players.toArray(new ServerPlayer[0]));
				deck.discard();
			}
			helper.succeed();
		});
	}

	/** Détachement annoncé par le client, pieds locaux {@code feet} à la pose {@code poseTick}. */
	private static void detach(ServerPlayer player, double poseTick, Vec3 feet) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), -1, poseTick, feet,
			Vec3.ZERO, 0.0F, 0.0F, ShipLocalMovePayload.ON_GROUND));
	}

	/**
	 * Repli d'un vaisseau sans pose jugée (B1) : une cabine garée (jamais candidate, jamais jugée), le joueur 0,1 bloc devant sa proue,
	 * vues à t − 3 et pas à chaque tick ; puis elle part à 5 m/s, et le client se tait 6 ticks. Vue suivante à t (saut de 10 ticks
	 * depuis la précédente) et pas dans la cabine : le rejeu part du plancher d'avant cette vue moins le recul admis (la proue l'a
	 * poussé devant elle) : refusé ; revendication de l'intérieur : refusée. Depuis la pose d'arrivée, ou depuis le plancher que la
	 * vue relève elle-même (t − 3), la proue l'aurait recouvert et sorti vers l'intérieur.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void wokenHullIsReplayedFromTheViewFloor(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(1, 2, 5));
		ship.setParked(true);
		ServerPlayer mover = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer claimer = ShipAttachGameTests.survivalPlayer(helper);
		List<ServerPlayer> players = List.of(mover, claimer);
		helper.runAfterDelay(2, () -> {
			for (int p = 0; p < players.size(); p++) {
				Vec3 feet = ship.getTransform().toWorld(new Vec3(6.4, 1.0, 1.5 + 2.0 * p));
				players.get(p).snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
			}
		});
		eachTick(helper, 3, 18, t -> {
			for (ServerPlayer player : players) {
				announce(player, ship, helper.getLevel().getGameTime() - 3.0);
				helper.assertTrue(move(player, player.position().add(0.0, 0.0, t % 2 == 0 ? 0.01 : -0.01)), "pas refusé à l'arrêt");
			}
		}, () -> {
			helper.assertTrue(ShipEntityCollisions.isAtRest(ship), "montage : cabine pas au repos");
			ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		});
		helper.runAfterDelay(27, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				for (ServerPlayer player : players) {
					helper.assertTrue(Double.isNaN(HullGuard.judgedShipTick(player, ship.getId())), "montage : cabine déjà jugée");
				}
				ShipTransform current = HonestClientSim.pose(ship, now);
				helper.assertTrue(current.toLocal(mover.position()).x < 5.3, "montage : la proue n'a pas recouvert le joueur");
				announce(mover, ship, now);
				helper.assertTrue(!move(mover, current.toWorld(new Vec3(3.0, 1.0, 1.51))), "cabine acceptée après le réveil");
				claim(claimer, ship, now, new Vec3(3.0, 1.0, 3.5));
				helper.assertTrue(!ShipAttachable.isAttached(claimer), "attaché dans la cabine après le réveil");
			} finally {
				remove(helper, mover, claimer);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Téléporté dans le sillage d'une coque (rupture de continuité) : une cabine à 5 m/s couvrait, à t − 16, la place où le joueur
	 * est téléporté (commande) ; à t, elle l'a dépassée. Le garde juge les vaisseaux proches à la pose courante du serveur : vue à
	 * t − 16 et pas sur place, dans la cabine à cette pose : refusé (le rejeu redescend jusqu'à elle et la paroi arrière le repousse) ;
	 * revendication de l'intérieur à t − 16 : refusée. Sans cela, le repli (t − 16) valait la pose annoncée : aucun écart rejoué.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void teleportIntoTheWakeIsReplayedFromTheServerPose(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(1, 2, 5));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		ServerPlayer mover = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer claimer = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(20, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				double lag = ShipBlocksAround.lagTicks(mover.connection.latency()) + AttachSettings.poseLagMargin;
				ShipTransform old = HonestClientSim.pose(ship, now - lag);
				int lane = 0;
				for (ServerPlayer player : List.of(mover, claimer)) {
					Vec3 wake = old.toWorld(new Vec3(3.0, 1.0, 1.5 + 2.0 * lane++));
					player.teleportTo(wake.x, wake.y, wake.z);
					acceptTeleport(player);
					helper.assertValueEqual(player.position(), wake, "téléporté");
					helper.assertTrue(!overlaps(ship, ship.getTransform(), player), "montage : dans la cabine à la pose courante");
					helper.assertValueEqual(HullGuard.judgedShipTick(player, ship.getId()), (double) now, "pose jugée à la téléportation");
				}
				announce(mover, ship, now - lag);
				helper.assertTrue(!move(mover, old.toWorld(new Vec3(3.0, 1.0, 1.51))), "cabine acceptée après la téléportation");
				claim(claimer, ship, now - lag, new Vec3(3.0, 1.0, 3.5));
				helper.assertTrue(!ShipAttachable.isAttached(claimer), "attaché dans la cabine après la téléportation");
			} finally {
				remove(helper, mover, claimer);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Client modifié ------------------------------------------------------------------------

	/**
	 * Traversée : cabine à 5 m/s vers +x, un client modifié la rattrape par l'arrière et entre dans la paroi, 0,3 bloc par tick dans son
	 * repère (vue à t − 3, puis plus de vue : horloge par défaut). Refusé dès le premier paquet qui entre dans la paroi, puis à chaque
	 * essai ; jamais dans la paroi ni dans la cabine, à la pose jugée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void hullWalkThroughIsRefused(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(3, 2, 5));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		int[] refused = {0};
		helper.runAfterDelay(6, () -> {
			Vec3 start = HonestClientSim.pose(ship, helper.getLevel().getGameTime() - 3).toWorld(new Vec3(-1.5, 1.0, 2.5));
			player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
		});
		eachTick(helper, 7, 14, i -> {
			double tick = helper.getLevel().getGameTime() - 3;
			if (i < 7) {
				announce(player, ship, tick);
			}
			ShipTransform seen = HonestClientSim.pose(ship, tick);
			Vec3 local = new Vec3(-1.5 + 0.3 * (i + 1), 1.0, 2.5);
			boolean accepted = move(player, seen.toWorld(local));
			boolean enters = local.x + 0.3 > AttachSettings.contactSlack;
			helper.assertTrue(accepted != enters, (enters ? "accepté dans la paroi en " : "refusé hors de la coque en ") + local);
			refused[0] += accepted ? 0 : 1;
			helper.assertTrue(!overlaps(ship, seen, player), "dans la paroi à la pose jugée : " + seen.toLocal(player.position()));
			helper.assertTrue(seen.toLocal(player.position()).x < 0.0, "dans la cabine : " + seen.toLocal(player.position()));
		}, () -> {
			try {
				helper.assertTrue(refused[0] >= 9, "refus : " + refused[0]);
				helper.assertValueEqual(ServerShipAttachments.session(player).hullRefusals, refused[0], "refus comptés");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * M-12.3 (treizième passage) : traversée d'un vaisseau garé réveillé. Une cabine munie d'une porte est posée sur un sol plat, en
	 * gravité, garée sans train d'atterrissage ; un clic de porte (bloc changé, comme {@link #doorClosingOnAMovingShipIsNotACrush}) la
	 * réveille : rien ne la tient garée, elle repart et le garde la compte en mouvement. Un client modifié la rattrape par l'arrière
	 * et entre dans la paroi, 0,3 bloc par tick dans son repère (vue à t − 3, puis plus de vue : horloge par défaut). Refusé dès le
	 * premier paquet qui entre dans la paroi, puis à chaque essai ; jamais dans la paroi ni dans la cabine, à la pose jugée, qu'elle
	 * se rendorme ou non pendant la traversée.
	 */
	@GameTest(environment = GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void wokenParkedHullWalkThroughIsRefused(GameTestHelper helper) {
		flatGround(helper, 12);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(5, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 3, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(5, 1, 0), new BlockPos(5, 3, 4), TopologyTests.armor());
		BlockState lower = Blocks.OAK_DOOR.defaultBlockState();
		BlockState upper = lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
		BlockPos door = new BlockPos(3, 1, 0);
		storage.setBlockState(door, lower);
		storage.setBlockState(door.above(), upper);
		// Plancher (local y de 0 à 1) posé sur le sol plat (dessus en y relatif 3).
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 3, 1));
		ship.setParked(true);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		int[] refused = {0};
		boolean[] slept = {false};
		helper.runAfterDelay(10, () -> {
			helper.assertTrue(ship.isParked(), "montage : cabine pas garée");
			helper.assertTrue(!HullGuard.moving(player, ship), "montage : cabine garée comptée en mouvement");
			// Clic de porte.
			ship.setBlockState(door, lower.setValue(DoorBlock.OPEN, true));
			ship.setBlockState(door.above(), upper.setValue(DoorBlock.OPEN, true));
			Vec3 start = HonestClientSim.pose(ship, helper.getLevel().getGameTime() - 3).toWorld(new Vec3(-1.5, 1.0, 2.5));
			player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
		});
		helper.runAfterDelay(11, () -> {
			helper.assertTrue(!ship.isParked(), "montage : la cabine est restée garée après le clic de porte");
			helper.assertTrue(HullGuard.moving(player, ship), "montage : cabine réveillée pas comptée en mouvement");
		});
		eachTick(helper, 12, 14, i -> {
			double tick = helper.getLevel().getGameTime() - 3;
			if (i < 7) {
				announce(player, ship, tick);
			}
			ShipTransform seen = HonestClientSim.pose(ship, tick);
			Vec3 local = new Vec3(-1.5 + 0.3 * (i + 1), 1.0, 2.5);
			boolean accepted = move(player, seen.toWorld(local));
			boolean enters = local.x + 0.3 > AttachSettings.contactSlack;
			helper.assertTrue(accepted != enters, (enters ? "accepté dans la paroi en " : "refusé hors de la coque en ") + local);
			refused[0] += accepted ? 0 : 1;
			slept[0] |= ShipEntityCollisions.isAtRest(ship);
			helper.assertTrue(!overlaps(ship, seen, player), "dans la paroi à la pose jugée : " + seen.toLocal(player.position()));
			helper.assertTrue(seen.toLocal(player.position()).x < 0.0, "dans la cabine : " + seen.toLocal(player.position()));
		}, () -> {
			try {
				SpaceCraft.LOGGER.info("[HullGuard] cabine garée réveillée : {} refus ({} du garde), rendormie pendant la traversée : {}", refused[0],
					ServerShipAttachments.session(player).hullRefusals, slept[0]);
				helper.assertTrue(refused[0] >= 9, "refus : " + refused[0]);
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Sortie vers l'intérieur : la proue (x local de 5 à 6) recouvre le joueur de 0,2 bloc à la pose qu'il voit. La place derrière la
	 * paroi, dans la cabine, est refusée (la coque le pousse dehors : il n'y est jamais passé) ; la face extérieure est acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 30)
	public void hullInwardExitIsRefused(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(3, 2, 5));
		ship.setVelocity(new Vector3d(2.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(6, () -> {
			try {
				double tick = helper.getLevel().getGameTime() - 3;
				ShipTransform seen = HonestClientSim.pose(ship, tick);
				Vec3 start = seen.toWorld(new Vec3(6.1, 1.0, 2.5));
				player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
				announce(player, ship, tick);
				helper.assertTrue(!move(player, seen.toWorld(new Vec3(4.5, 1.0, 2.5))), "place dans la cabine acceptée");
				helper.assertValueEqual(player.position(), start, "renvoyé au départ");
				announce(player, ship, tick);
				helper.assertTrue(move(player, seen.toWorld(new Vec3(6.3005, 1.0, 2.5))), "face extérieure refusée");
				helper.assertValueEqual(ServerShipAttachments.session(player).hullRefusals, 1, "refus");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Saut de vue : position jugée à t − 16, 0,1 bloc devant la proue d'une cabine à 5 m/s ; vue suivante à t : la proue a avancé de
	 * 4 blocs, par-dessus le joueur. Rejouée tick par tick, elle le pousse devant elle : la cabine est refusée, la place devant la
	 * proue acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void hullPoseTickJumpIsReplayed(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(1, 2, 5));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(20, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				double lag = ShipBlocksAround.lagTicks(player.connection.latency()) + AttachSettings.poseLagMargin;
				ShipTransform old = HonestClientSim.pose(ship, now - lag);
				Vec3 start = old.toWorld(new Vec3(6.4, 1.0, 2.5));
				player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
				announce(player, ship, now - lag);
				helper.assertTrue(move(player, start.add(0.0, 0.0, 0.01)), "position de départ refusée");
				ShipTransform current = HonestClientSim.pose(ship, now);
				announce(player, ship, now);
				helper.assertTrue(!move(player, current.toWorld(new Vec3(3.0, 1.0, 2.51))), "cabine acceptée après le saut de vue");
				announce(player, ship, now);
				helper.assertTrue(move(player, current.toWorld(new Vec3(6.3005, 1.0, 2.51))), "devant la proue : refusé");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Recul : poursuite d'un arrière qui s'éloigne à 12 m/s, au contact à la pose jugée (t − 3) ; vue suivante reculée de 3 ticks :
	 * l'arrière revient de 1,8 bloc, plus que la paroi et le joueur. Rejoué, il repousse le joueur derrière lui : la cabine est
	 * refusée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void hullRewindIsReplayed(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(2, 2, 5));
		ship.setVelocity(new Vector3d(12.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(8, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				ShipTransform seen = HonestClientSim.pose(ship, now - 3);
				Vec3 start = seen.toWorld(new Vec3(-0.4, 1.0, 2.5));
				place(player, start, now - 3);
				announce(player, ship, now - 3);
				helper.assertTrue(move(player, seen.toWorld(new Vec3(-0.3, 1.0, 2.5))), "contact par l'arrière refusé");
				ShipTransform rewound = HonestClientSim.pose(ship, now - 6);
				announce(player, ship, now - 6);
				helper.assertTrue(!move(player, rewound.toWorld(new Vec3(2.0, 1.0, 2.5))), "cabine acceptée après le recul");
				helper.assertTrue(seen.toLocal(player.position()).x < 0.0, "dans la cabine après le recul : " + seen.toLocal(player.position()));
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Revendication d'attache (transition numérotée) aux pieds locaux {@code feet}, au tick de pose {@code poseTick}, au sol. */
	private static void claim(ServerPlayer player, ShipEntity ship, double poseTick, Vec3 feet) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), ship.getId(), poseTick, feet,
			Vec3.ZERO, 0.0F, 0.0F, ShipLocalMovePayload.ON_GROUND));
	}

	/**
	 * Revendication après une traversée : position jugée à t − 16, devant la proue d'une cabine à 5 m/s (jamais attaché : aucune
	 * marque de détachement, comme 25 ticks après un détachement). Revendication de l'intérieur à la pose t : la proue a avancé de 4
	 * blocs, la position serveur ramenée à cette pose est dans la cabine ; rejouée, la proue l'a poussée devant elle : refusée. Un
	 * second joueur, debout dans la cabine à la pose qu'il voit, revendique sa place : acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void traverseThenClaimInsideIsRefused(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(1, 2, 5));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer honest = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(20, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				double lag = ShipBlocksAround.lagTicks(player.connection.latency()) + AttachSettings.poseLagMargin;
				ShipTransform old = HonestClientSim.pose(ship, now - lag);
				Vec3 start = old.toWorld(new Vec3(6.4, 1.0, 2.5));
				player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
				announce(player, ship, now - lag);
				helper.assertTrue(move(player, start.add(0.0, 0.0, 0.01)), "position de départ refusée");
				Vec3 inside = new Vec3(3.0, 1.0, 2.5);
				claim(player, ship, now, inside);
				helper.assertTrue(!ShipAttachable.isAttached(player), "attaché dans la cabine après la traversée");
				ShipTransform seen = HonestClientSim.pose(ship, now - 3);
				Vec3 place = seen.toWorld(new Vec3(2.5, 1.0, 2.5));
				honest.snapTo(place.x, place.y, place.z, 0.0F, 0.0F);
				announce(honest, ship, now - 3);
				helper.assertTrue(move(honest, place.add(0.0, 0.0, 0.01)), "place dans la cabine refusée");
				claim(honest, ship, now - 3, new Vec3(2.5, 1.0, 2.51));
				helper.assertTrue(ShipAttachable.isAttached(honest), "revendication honnête refusée");
			} finally {
				remove(helper, player, honest);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Joueur immobile ou muet --------------------------------------------------------------

	/**
	 * Immobile devant la proue d'une cabine à 5 m/s, le client n'annonce que ses vues (à t − 3), sans paquet de position, et confirme
	 * les téléportations : poussé par les vues suivantes (rejeu à l'arrêt), jamais plus que le jeu dans la coque à la pose jugée.
	 * Huitième passage (BL-3) : tant que la correction attend, la position est au serveur, rejouée en fin de tick jusqu'à la pose
	 * courante ; la vue suivante le trouve donc devant la proue (d'au plus le retard de sa vue), et ne le pousse pas à chaque fois.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void standingStillIsPushedByAMovingHull(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(1, 2, 5));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		double[] judged = {Double.NaN};
		helper.runAfterDelay(6, () -> {
			Vec3 start = HonestClientSim.pose(ship, helper.getLevel().getGameTime() - 3).toWorld(new Vec3(6.6, 1.0, 2.5));
			player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
		});
		eachTick(helper, 7, 16, i -> {
			acceptTeleport(player);
			double tick = helper.getLevel().getGameTime() - 3;
			announce(player, ship, tick);
			if (!Double.isNaN(judged[0])) {
				// La vue précédente est jugée à l'arrivée de celle-ci.
				helper.assertTrue(!overlaps(ship, HonestClientSim.pose(ship, judged[0]), player), "dans la proue à la pose jugée "
					+ judged[0] + " : " + HonestClientSim.pose(ship, judged[0]).toLocal(player.position()));
			}
			judged[0] = tick;
		}, () -> {
			try {
				acceptTeleport(player);
				announce(player, ship, helper.getLevel().getGameTime() - 3);
				helper.assertTrue(!overlaps(ship, HonestClientSim.pose(ship, judged[0]), player), "dans la proue à la dernière pose jugée");
				int pushes = ServerShipAttachments.session(player).hullPushes;
				helper.assertTrue(pushes >= 5, "poussées : " + pushes);
				Vec3 local = HonestClientSim.pose(ship, judged[0]).toLocal(player.position());
				// Devant la proue à la pose de sa vue, d'au plus le retard de sa vue (3 ticks à 0,25 bloc) : jamais projeté.
				helper.assertTrue(local.x >= 6.3 - AttachSettings.contactSlack && local.x < 6.4 + 0.75, "pas devant la proue : " + local);
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Muet devant la proue d'une cabine à 4 m/s : ni vue, ni paquet, mais il confirme les corrections. Poussé en fin de tick à une
	 * pose en retard ({@code now − maxPoseLag}) : à la pose jugée, jamais plus que le jeu dans la proue ; poussé à chaque tick où elle
	 * l'atteint. Un second, qui ne confirme rien (déconnecté) : huitième passage (BL-3), sa position est au serveur tant que la
	 * correction attend ; rejouée en fin de tick à la pose courante, la correction réémise chaque fois que la proue le recouvre :
	 * après sa première correction, jamais dans la proue à la pose courante.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void mutedPlayerIsPushedAtTheEndOfTheTick(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(0, 2, 5));
		ship.setVelocity(new Vector3d(4.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer silent = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(2, () -> {
			Vec3 start = ship.getTransform().toWorld(new Vec3(6.5, 1.0, 2.5));
			player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
			Vec3 other = ship.getTransform().toWorld(new Vec3(6.5, 1.0, 1.0));
			silent.snapTo(other.x, other.y, other.z, 0.0F, 0.0F);
		});
		int[] silentPushed = {0};
		eachTick(helper, 3, 40, i -> {
			acceptTeleport(player);
			double judged = HullGuard.judgedPositionTick(player);
			if (!Double.isNaN(judged)) {
				ShipTransform pose = HonestClientSim.pose(ship, judged);
				helper.assertTrue(!overlaps(ship, pose, player), "dans la proue à la pose jugée " + judged + " : " + pose.toLocal(player.position()));
			}
			// Dès le tick qui suit sa première correction (jusque-là jugé à t − maxPoseLag, comme le premier).
			if (silentPushed[0] > 0) {
				helper.assertTrue(!overlaps(ship, ship.getTransform(), silent), "sans confirmation, dans la proue à la pose courante : "
					+ ship.getTransform().toLocal(silent.position()));
			}
			silentPushed[0] = ServerShipAttachments.session(silent).hullPushes;
		}, () -> {
			try {
				int pushes = ServerShipAttachments.session(player).hullPushes;
				helper.assertTrue(pushes >= 10, "poussées en fin de tick : " + pushes);
				ShipTransform pose = HonestClientSim.pose(ship, HullGuard.judgedPositionTick(player));
				helper.assertTrue(pose.toLocal(player.position()).x >= 6.3 - AttachSettings.contactSlack, "pas devant la proue : "
					+ pose.toLocal(player.position()));
				ServerShipAttachments.Session silentSession = ServerShipAttachments.session(silent);
				helper.assertTrue(silentSession.hullPushes >= 10, "poussées sans confirmation : " + silentSession.hullPushes);
				helper.assertTrue(silentSession.hullPushes <= 40, "plus d'une poussée par tick : " + silentSession.hullPushes);
				// Vue reçue pendant que la correction attend : abandonnée, jamais en attente (point mineur 2).
				announce(silent, ship, helper.getLevel().getGameTime() - 3.0);
				helper.assertValueEqual(HullGuard.pendingViewSize(silent), 0, "vue en attente sous téléportation");
			} finally {
				remove(helper, player, silent);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Montage de {@code squeezedPlayerIsStoppedAtTheExactContact} (paroi arrière en demi-dalles, qui passe sous le linteau) : porté
	 * contre un linteau du monde, le joueur est détaché ({@code OBSTRUCTED}) ; muet ensuite (il confirme les corrections), la paroi
	 * arrière de son pont passe sur lui. Jamais dans le linteau ; à la pose jugée, jamais plus que le jeu dans le porteur ; à la fin, hors du porteur à la pose
	 * courante.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void obstructedPlayerIsNotLeftInTheWall(GameTestHelper helper) {
		Squeeze squeeze = squeeze(helper);
		ServerPlayer player = squeeze.player();
		ShipEntity ship = squeeze.ship();
		helper.onEachTick(() -> {
			acceptTeleport(player);
			helper.assertTrue(player.getBoundingBox().maxX <= squeeze.lintel() + 1.0E-6, "joueur dans le linteau : x max " + player.getBoundingBox().maxX);
			double judged = HullGuard.judgedPositionTick(player);
			if (!ShipAttachable.isAttached(player) && !Double.isNaN(judged)) {
				ShipTransform pose = HonestClientSim.pose(ship, judged);
				helper.assertTrue(!overlaps(ship, pose, player), "dans le porteur à la pose jugée " + judged + " : " + pose.toLocal(player.position()));
			}
		});
		helper.runAfterDelay(80, () -> {
			try {
				helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché");
				helper.assertValueEqual(ServerShipAttachments.session(player).lastForcedReason, ServerShipAttachments.Reason.OBSTRUCTED, "détachement");
				helper.assertTrue(!overlaps(ship, ship.getTransform(), player), "dans le porteur à la pose courante : "
					+ ship.getTransform().toLocal(player.position()));
				helper.assertTrue(ServerShipAttachments.session(player).hullPushes >= 1, "jamais poussé");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Même montage, client honnête simulé (vue à t − 3) dès le détachement {@code OBSTRUCTED}, dont il confirme la correction après un
	 * délai de 1 à 3 ticks (neuvième passage : poussé par le serveur pendant l'attente, la cible suit, renvoyée à la confirmation) :
	 * aucune autre correction ; jamais dans le linteau. La paroi de son pont l'atteint et le soulève (sortie libre : le linteau ferme
	 * l'avant) : huitième passage (BL-1), placé au point courant du pont, la paroi le recouvre déjà à la pose courante, et le serveur
	 * le soulève avec le placement (même correction) ; sinon, son client, quand sa vue la rattrape.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void obstructedHonestPlayerIsOnlyCorrectedByTheDetach(GameTestHelper helper) {
		Squeeze squeeze = squeeze(helper);
		ServerPlayer player = squeeze.player();
		ShipEntity ship = squeeze.ship();
		HonestClientSim[] sim = {null};
		int[] lifted = {0};
		helper.onEachTick(() -> {
			helper.assertTrue(player.getBoundingBox().maxX <= squeeze.lintel() + 1.0E-6, "joueur dans le linteau : x max " + player.getBoundingBox().maxX);
			if (sim[0] == null && !ShipAttachable.isAttached(player)) {
				lifted[0] = ServerShipAttachments.session(player).hullPushes;
				sim[0] = new HonestClientSim(helper, player, List.of(ship), 3.0, new int[0], player.position());
			} else if (sim[0] != null) {
				sim[0].tick(Vec3.ZERO);
			}
		});
		helper.runAfterDelay(80, () -> {
			try {
				helper.assertValueEqual(ServerShipAttachments.session(player).lastForcedReason, ServerShipAttachments.Reason.OBSTRUCTED, "détachement");
				helper.assertTrue(sim[0] != null, "jamais détaché");
				SpaceCraft.LOGGER.info("[HullGuard] {}", sim[0].summary("honnête après OBSTRUCTED"));
				sim[0].assertNeverCorrected("honnête après OBSTRUCTED");
				helper.assertTrue(lifted[0] + sim[0].awaitingPushes + sim[0].pushes >= 1, "la paroi n'a pas atteint le joueur");
				helper.assertTrue(sim[0].resends <= 3, "renvois : " + sim[0].resends);
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Planeurs et règle solo -----------------------------------------------------------------

	/**
	 * Planeurs (option A) : une plaque (1 × 4 × 9) à 8 m/s rattrape un planeur honnête (élytres, 5 m/s, vues en retard de 5 ticks,
	 * rafales) : son client le pousse devant elle, jamais corrigé. Un second planeur, muet (il confirme les corrections) : poussé par
	 * le garde en fin de tick, jamais plus que le jeu dans la plaque à la pose jugée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void gliderIsPushedByAnOvertakingHull(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 3, 8), TopologyTests.armor());
		ShipEntity plate = TopologyTests.spawn(helper, storage, new BlockPos(0, 2, 3));
		plate.setVelocity(new Vector3d(8.0, 0.0, 0.0));
		HonestClientSim sim = new HonestClientSim(helper, glider(helper), List.of(plate), 5.0, new int[] {1, 0, 2},
			helper.absoluteVec(new Vec3(2.0, 3.0, 5.0)));
		ServerPlayer muted = glider(helper);
		Vec3 mutedStart = helper.absoluteVec(new Vec3(2.0, 3.0, 9.5));
		muted.snapTo(mutedStart.x, mutedStart.y, mutedStart.z, 0.0F, 0.0F);
		int mutedPushes = ServerShipAttachments.session(muted).hullPushes;
		eachTick(helper, 1, 30, i -> {
			sim.tick(new Vec3(0.25, 0.0, 0.0));
			acceptTeleport(muted);
			double judged = HullGuard.judgedPositionTick(muted);
			if (!Double.isNaN(judged)) {
				ShipTransform pose = HonestClientSim.pose(plate, judged);
				helper.assertTrue(!overlaps(plate, pose, muted), "planeur muet dans la plaque à la pose jugée " + judged + " : "
					+ pose.toLocal(muted.position()));
			}
		}, () -> {
			try {
				sim.flush();
				SpaceCraft.LOGGER.info("[HullGuard] {}", sim.summary("planeur honnête"));
				helper.assertTrue(sim.player.isFallFlying() && muted.isFallFlying(), "plus en vol plané");
				sim.assertNeverCorrected("planeur honnête");
				helper.assertTrue(sim.pushes >= 5, "planeur honnête trop peu poussé : " + sim.pushes);
				int pushes = ServerShipAttachments.session(muted).hullPushes - mutedPushes;
				helper.assertTrue(pushes >= 5, "planeur muet trop peu poussé : " + pushes);
			} finally {
				remove(helper, sim.player, muted);
				plate.discard();
			}
			helper.succeed();
		});
	}

	/** Joueur fictif en vol plané (élytres équipées). */
	private static ServerPlayer glider(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
		player.startFallFlying();
		return player;
	}

	/**
	 * Règle solo : {@code player_movement_check} fausse, comportement d'avant le garde. Le client modifié traverse la paroi arrière de
	 * la cabine (accepté) ; le joueur muet devant la proue n'est pas déplacé par le serveur ; ni refus, ni poussée, ni vue gardée.
	 */
	@GameTest(environment = UNCHECKED, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void movementCheckOffDisablesTheGuard(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(3, 2, 5));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer muted = ShipAttachGameTests.survivalPlayer(helper);
		Vec3[] mutedStart = {null};
		helper.runAfterDelay(6, () -> {
			Vec3 start = HonestClientSim.pose(ship, helper.getLevel().getGameTime() - 3).toWorld(new Vec3(-1.5, 1.0, 2.5));
			player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
			mutedStart[0] = ship.getTransform().toWorld(new Vec3(6.4, 1.0, 1.5));
			muted.snapTo(mutedStart[0].x, mutedStart[0].y, mutedStart[0].z, 0.0F, 0.0F);
		});
		eachTick(helper, 7, 14, i -> {
			double tick = helper.getLevel().getGameTime() - 3;
			announce(player, ship, tick);
			Vec3 local = new Vec3(-1.5 + 0.3 * (i + 1), 1.0, 2.5);
			helper.assertTrue(move(player, HonestClientSim.pose(ship, tick).toWorld(local)), "refusé en " + local);
			helper.assertTrue(muted.position().equals(mutedStart[0]), "joueur muet déplacé : " + muted.position());
		}, () -> {
			try {
				helper.assertTrue(ship.getTransform().toLocal(player.position()).x > 0.5, "pas entré dans la cabine : "
					+ ship.getTransform().toLocal(player.position()));
				for (ServerPlayer each : List.of(player, muted)) {
					ServerShipAttachments.Session session = ServerShipAttachments.session(each);
					helper.assertValueEqual(session.hullRefusals + session.hullPushes + session.hullPinned, 0, "garde actif");
					helper.assertValueEqual(HullGuard.pendingViewSize(each), 0, "vue gardée");
				}
			} finally {
				remove(helper, player, muted);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Coût ----------------------------------------------------------------------------------

	/**
	 * Chauffe de {@link #hullGuardCost} (ticks) : lancé seul, le test part d'une JVM froide. Relevé sans chauffe (2026-12-22), à travail
	 * égal par lot de 40 ticks : 1 318 et 1 342 µs par tick au premier lot, 572 et 723 au sixième, puis environ 300 après 600 ticks.
	 */
	private static final int COST_WARMUP = 600;
	private static final int COST_LOTS = 8;
	/** Deux allers-retours des plaques, un des vingt blocs : tous les lots voient la même scène. */
	private static final int COST_LOT_TICKS = 40;
	private static final int COST_WATCHED_TICKS = COST_WARMUP + COST_LOTS * COST_LOT_TICKS;
	/** Durée d'un aller des vingt blocs au-dessus des joueurs (un demi-bloc). */
	private static final int COST_DRIFT_TICKS = 20;
	/** Rafales hostiles jugées ; une de plus, la première, ne sert qu'à la chauffe. */
	private static final int COST_BURSTS = 4;
	private static final int COST_BURST_TICKS = 20;
	private static final int COST_FAR_TICK = COST_WATCHED_TICKS + 38 + (COST_BURSTS + 1) * (COST_BURST_TICKS + 1);
	private static final int COST_MAX_TICKS = COST_FAR_TICK + 20;

	/**
	 * Pointe d'une série de mesures, sans ce que le garde ne fait pas :
	 * <ul>
	 *   <li>une mesure touchée par une pause du ramasse-miettes (10 à 100 ms relevées, plus que le plafond de 10 ms) est écartée ;</li>
	 *   <li>{@link #STRAYS} mesures isolées au plus peuvent dépasser le plafond : un autre programme qui prend le processeur au milieu
	 *       d'une mesure ne laisse aucune trace dans la JVM (26,7 ms relevées une fois, sur un serveur quatre fois plus lent que
	 *       d'habitude).</li>
	 * </ul>
	 * Une pointe due à la scène revient à chaque lot ou à chaque rafale, soit quatre fois au moins : elle échoue. Une pointe qui ne
	 * vient qu'une ou deux fois par série passe ; le journal la montre ({@link #worst}).
	 */
	private static final class Peak {
		private static final int STRAYS = 2;

		private final List<Long> kept = new ArrayList<>();
		private long collections;
		private int paused;

		/** Début d'une mesure. */
		void begin() {
			collections = collections();
		}

		/** Fin de la mesure : {@code nanos} dans le garde depuis {@link #begin}. */
		void end(long nanos) {
			if (collections() != collections) {
				paused++;
			} else {
				kept.add(nanos);
			}
		}

		private static long collections() {
			long count = 0L;
			for (java.lang.management.GarbageCollectorMXBean bean : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
				count += bean.getCollectionCount();
			}
			return count;
		}

		/** Les cinq pires mesures gardées (µs) et le nombre de mesures écartées, pour le journal. */
		String worst() {
			StringBuilder out = new StringBuilder();
			kept.stream().sorted(java.util.Comparator.reverseOrder()).limit(5).forEach(nanos -> out.append(out.isEmpty() ? "" : " / ")
				.append(String.format(java.util.Locale.ROOT, "%.1f", nanos / 1.0e3)));
			return out + " µs, " + paused + " écartées (pause de la JVM)";
		}

		/** Au plus {@link #STRAYS} mesures au-delà de {@code micros}, sur neuf mesures sur dix au moins : trop de pauses ne cachent rien. */
		void assertAtMost(GameTestHelper helper, double micros, String label) {
			helper.assertTrue(kept.size() >= 9 * paused, label + " : trop de pauses de la JVM pour juger la pointe (" + paused
				+ " mesures écartées, " + kept.size() + " gardées)");
			long over = kept.stream().filter(nanos -> nanos / 1.0e3 > micros).count();
			helper.assertTrue(over <= STRAYS, label + " : pointe au-delà de " + micros / 1.0e3 + " ms dans " + over + " ticks sur " + kept.size()
				+ " (pires mesures : " + worst() + ")");
		}
	}

	/**
	 * Coût du garde, lot seul. Trente vaisseaux en mouvement lent dans la zone : dix plaques (1 × 3 × 3) qui avancent et reculent à
	 * 2 m/s, et vingt blocs qui font des allers-retours d'un demi-bloc au-dessus des joueurs.
	 * <ol>
	 *   <li>Vingt clients honnêtes simulés près des dix plaques (retards de 3 et 5 ticks) : temps passé dans le garde par tick
	 *       ({@link HullGuard#nanos} : vues, jugements, fins de tick), après la chauffe ({@link #COST_WARMUP}), en 8 lots de 40 ticks de
	 *       la même scène : médiane au plus 1 ms ({@link CostLots#cost}), pointe au plus 10 ms ({@link Peak}) ; jamais corrigés.
	 *       Le temps serveur de leurs paires, paquet vanilla compris, est journalisé.</li>
	 *   <li>Un client honnête près d'une plaque, un jugement par tick parmi les trente vaisseaux, 30 ticks : au plus 250 µs en moyenne
	 *       dans le garde (cible 50 µs).</li>
	 *   <li>2 000 paquets de position en un tick : jugements bornés par le plafond par tick (32 jetons, huitième passage) et le seau
	 *       (64, plus 4 par tick écoulé), refus au-delà.</li>
	 *   <li>Fin de tick d'un joueur muet à 50 000 blocs, 1 000 fois : aucun vaisseau examiné (hors très grands), aucune allocation
	 *       (bornes des vaisseaux en cache).</li>
	 *   <li>Rafale hostile (huitième passage) : 50 paquets par tick pendant 20 ticks près des dix plaques, vues alternées à t − 12 et t
	 *       et pas de 9,4 blocs : jugements payés au prorata des échantillons, plafond de 32 jetons par tick ; au plus 256 échantillons
	 *       rejoués par tick, pointe au plus 10 ms ({@link Peak} ; moyenne journalisée). Une rafale de chauffe, journalisée, puis quatre
	 *       jugées, d'un attaquant neuf chacune.</li>
	 * </ol>
	 * Mesures journalisées ({@code [HullGuard] coût}).
	 */
	@GameTest(environment = PERF, structure = WIDE, skyAccess = true, maxTicks = COST_MAX_TICKS)
	public void hullGuardCost(GameTestHelper helper) {
		List<ShipEntity> plates = new ArrayList<>();
		List<ShipEntity> ships = new ArrayList<>();
		List<ShipEntity> drifting = new ArrayList<>();
		for (int row = 0; row < 5; row++) {
			for (int column = 0; column < 2; column++) {
				ShipBlockStorage storage = new ShipBlockStorage();
				TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 2, 2), TopologyTests.armor());
				plates.add(TopologyTests.spawn(helper, storage, new BlockPos(3 + 8 * column, 2, 3 * row)));
			}
		}
		ships.addAll(plates);
		for (int x = 1; x <= 13; x += 3) {
			for (int z = 1; z <= 13; z += 4) {
				ShipBlockStorage storage = new ShipBlockStorage();
				storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
				ShipEntity block = TopologyTests.spawn(helper, storage, new BlockPos(x, 7, z));
				block.setVelocity(new Vector3d(0.5, 0.0, 0.0));
				ships.add(block);
				drifting.add(block);
			}
		}
		helper.assertValueEqual(ships.size(), 30, "vaisseaux");
		ServerPlayer far = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 farFeet = helper.absoluteVec(new Vec3(1.5, 3.0, 1.5)).add(50_000.0, 0.0, 50_000.0);
		far.snapTo(farFeet.x, farFeet.y, farFeet.z, 0.0F, 0.0F);
		List<HonestClientSim> sims = new ArrayList<>();
		for (int i = 0; i < plates.size(); i++) {
			double lane = 3 * (i / 2) + 1.5;
			double face = 3 + 8 * (i % 2);
			sims.add(new HonestClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(plates.get(i)), 3.0, new int[0],
				helper.absoluteVec(new Vec3(face + 2.0, 2.6, lane))));
			sims.add(new HonestClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(plates.get(i)), 5.0, new int[0],
				helper.absoluteVec(new Vec3(face - 1.0, 2.6, lane))));
		}
		CostLots guardLots = new CostLots(COST_LOTS, COST_LOT_TICKS);
		long[] withVanilla = {0L};
		long[] guardAt = {0L};
		int[] pushesAt = {0};
		int[] fewestPushes = {Integer.MAX_VALUE};
		long began = helper.getLevel().getGameTime();
		HonestClientSim[] single = {null};
		double[] judgement = {0.0, 0.0, 0.0};
		long[] examined = {0L};
		Runnable oscillate = () -> {
			long tick = helper.getLevel().getGameTime();
			if (tick % 10 == 0) {
				for (ShipEntity plate : plates) {
					plate.setVelocity(new Vector3d((tick / 10) % 2 == 0 ? 2.0 : -2.0, 0.0, 0.0));
				}
			}
			// Les vingt blocs font des allers-retours : la scène reste la même du premier lot au dernier.
			if ((tick - began) % COST_DRIFT_TICKS == 0) {
				for (ShipEntity block : drifting) {
					block.setVelocity(new Vector3d((tick - began) / COST_DRIFT_TICKS % 2 == 0 ? 0.5 : -0.5, 0.0, 0.0));
				}
			}
		};
		// À chaque tick, entre les phases aussi : une inversion manquée décalerait les plaques pour toute la suite.
		eachTick(helper, 1, COST_FAR_TICK - 1, t -> oscillate.run(), () -> {
		});
		Peak guardPeak = new Peak();
		// (1) Vingt clients honnêtes.
		eachTick(helper, 1, COST_WATCHED_TICKS, t -> {
			long before = 0L;
			for (HonestClientSim sim : sims) {
				before += sim.serverNanos;
			}
			for (int i = 0; i < sims.size(); i++) {
				sims.get(i).tick(new Vec3(i % 2 == 0 ? -0.04 : 0.04, 0.0, 0.0));
			}
			long after = 0L;
			for (HonestClientSim sim : sims) {
				after += sim.serverNanos;
			}
			// Garde d'un callback au suivant : un tick serveur entier (fins de tick comprises).
			long guard = HullGuard.nanos();
			int measured = t - COST_WARMUP;
			if (measured >= 0) {
				guardLots.add(guard - guardAt[0]);
				guardPeak.end(guard - guardAt[0]);
				withVanilla[0] += after - before;
			}
			guardAt[0] = guard;
			guardPeak.begin();
			if (measured >= -1 && (measured + 1) % COST_LOT_TICKS == 0) {
				int pushes = sims.stream().mapToInt(sim -> sim.pushes).sum();
				if (measured >= 0) {
					fewestPushes[0] = Math.min(fewestPushes[0], pushes - pushesAt[0]);
				}
				pushesAt[0] = pushes;
			}
		}, () -> {
			// Client de la phase 2, créé d'abord : un échec de la phase 1 reste le message du test. Hors de la plaque à son arrivée
			// (dixième passage : arrivé dans une coque, il y serait coincé, et un pas plus profond refusé ; la plaque y revient selon la
			// phase de l'oscillation).
			Vec3 near = helper.absoluteVec(new Vec3(5.0, 2.6, 1.5));
			double face = plates.get(0).getTransform().toWorld(new Vec3(1.0, 0.0, 0.0)).x;
			single[0] = new HonestClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(plates.get(0)), 3.0, new int[0],
				new Vec3(Math.max(near.x, face + 0.35), near.y, near.z));
			for (int i = 0; i < sims.size(); i++) {
				HonestClientSim sim = sims.get(i);
				sim.flush();
				sim.assertNeverCorrected("coût, client " + i);
				remove(helper, sim.player);
			}
			double cost = guardLots.cost() / 1.0e3;
			SpaceCraft.LOGGER.info(String.format(java.util.Locale.ROOT, "[HullGuard] coût : 20 joueurs près de 10 coques, garde %.1f µs par tick "
				+ "(médianes des lots de %d ticks : %s), pires ticks %s ; paires livrées, paquet vanilla "
				+ "compris, %.1f µs par tick en moyenne ; au moins %d poussées des clients par lot", cost, COST_LOT_TICKS, guardLots.medians(),
				guardPeak.worst(), withVanilla[0] / 1.0e3 / (COST_LOTS * COST_LOT_TICKS), fewestPushes[0]));
			helper.assertTrue(fewestPushes[0] >= 20, "trop peu de poussées dans un lot : " + fewestPushes[0]);
			helper.assertTrue(cost <= 1000.0, "20 joueurs près de 10 coques : " + cost + " µs par tick (médianes des lots : " + guardLots.medians() + ")");
			// Plafond fini de la pointe (revue du septième passage) : large (une machine chargée en double les pointes), jamais infini.
			guardPeak.assertAtMost(helper, 10_000.0, "20 joueurs près de 10 coques");
		});
		// (2) Un jugement par tick près d'une plaque, parmi les trente vaisseaux.
		eachTick(helper, COST_WATCHED_TICKS + 2, 30, t -> {
			HonestClientSim sim = single[0];
			long nanos = sim.serverNanos;
			long guard = HullGuard.nanos();
			long before = HullGuard.examinedShips();
			sim.tick(new Vec3(-0.03, 0.0, 0.0));
			examined[0] += HullGuard.examinedShips() - before;
			double micros = (HullGuard.nanos() - guard) / 1.0e3;
			judgement[0] += micros;
			judgement[1] = Math.max(judgement[1], micros);
			judgement[2] += (sim.serverNanos - nanos) / 1.0e3;
		}, () -> {
			HonestClientSim sim = single[0];
			sim.flush();
			sim.assertNeverCorrected("coût, un jugement par tick");
			double mean = judgement[0] / 30.0;
			SpaceCraft.LOGGER.info(String.format(java.util.Locale.ROOT, "[HullGuard] coût : un jugement parmi %d vaisseaux, %.1f µs en "
				+ "moyenne dans le garde, max %.1f µs ; %.1f µs paquet vanilla compris ; %d vaisseaux examinés en 30 jugements", ships.size(),
				mean, judgement[1], judgement[2] / 30.0, examined[0]));
			helper.assertTrue(examined[0] >= 30L * ships.size(), "jugements hors de la phase large : " + examined[0] + " vaisseaux examinés");
			helper.assertTrue(mean <= 250.0, "un jugement : " + mean + " µs en moyenne");
			remove(helper, sim.player);
		});
		// (3) Inondation de paquets de position.
		helper.runAfterDelay(COST_WATCHED_TICKS + 34, () -> {
			ServerPlayer flood = ShipAttachGameTests.survivalPlayer(helper);
			ShipEntity plate = plates.get(1);
			Vec3 start = plate.getTransform().toWorld(new Vec3(-2.0, 0.6, 1.5));
			flood.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
			ServerShipAttachments.Session session = ServerShipAttachments.session(flood);
			int refusalsBefore = session.hullRefusals;
			int accepted = 0;
			long begin = System.nanoTime();
			for (int i = 0; i < 2_000; i++) {
				if (move(flood, flood.position().add(0.0, 0.0, i % 2 == 0 ? 0.01 : -0.01))) {
					accepted++;
				}
			}
			long elapsed = System.nanoTime() - begin;
			int refused = session.hullRefusals - refusalsBefore;
			double bound = Math.min(AttachSettings.hullJudgementTokensPerTickCap,
				AttachSettings.hullJudgementsCapacity + AttachSettings.hullJudgementsPerTick * (1.0 + Math.ceil(elapsed / 50.0e6)));
			SpaceCraft.LOGGER.info(String.format(java.util.Locale.ROOT, "[HullGuard] coût : 2 000 paquets en un tick, %d jugés et acceptés, "
				+ "%d refusés, %.1f ms (%.2f µs par paquet)", accepted, refused, elapsed / 1.0e6, elapsed / 1.0e3 / 2_000));
			helper.assertTrue(accepted >= bound - 2 && accepted <= bound, "paquets acceptés : " + accepted + " (seau et plafond : " + bound + ")");
			helper.assertValueEqual(accepted + refused, 2_000, "paquets acceptés et refusés");
			remove(helper, flood);
		});
		// (5) Rafale hostile près des dix plaques (huitième passage, I-5) : 50 paquets par tick pendant 20 ticks, chacun avec une vue
		// de huit plaques à des ticks alternés (t − 12 et t) et un pas de 9,4 blocs en diagonale entre leurs colonnes : chaque jugement
		// rejoue dix coques sur 12 échantillons environ. Temps du garde par tick, paquets jugés et acceptés.
		Peak hostilePeak = new Peak();
		Peak coldPeak = new Peak();
		long[] burstSamples = new long[COST_BURSTS + 1];
		long[] mostSamples = {0L};
		long[] hostileNanos = {0L};
		int[] hostileAccepted = {0};
		for (int burst = 0; burst <= COST_BURSTS; burst++) {
			int index = burst;
			boolean judged = burst > 0;
			Peak peak = judged ? hostilePeak : coldPeak;
			ServerPlayer[] attacker = {null};
			eachTick(helper, COST_WATCHED_TICKS + 37 + burst * (COST_BURST_TICKS + 1), COST_BURST_TICKS, t -> {
				long now = helper.getLevel().getGameTime();
				if (attacker[0] == null) {
					// Un attaquant neuf par rafale : son seau est plein, le premier tick prend les 32 jetons.
					attacker[0] = ShipAttachGameTests.survivalPlayer(helper);
					Vec3 at = helper.absoluteVec(new Vec3(5.0, 2.6, 2.0));
					attacker[0].snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
				}
				long guard = HullGuard.nanos();
				long samples = HullGuard.paidSamples();
				peak.begin();
				for (int i = 0; i < 50; i++) {
					List<ShipViewPayload.Entry> entries = new ArrayList<>();
					for (int p = 0; p < ShipViewPayload.MAX_ENTRIES; p++) {
						entries.add(new ShipViewPayload.Entry(plates.get(p).getId(), i % 2 == 0 ? now - 12.0 : now));
					}
					HullGuard.onView(attacker[0], new ShipViewPayload(entries));
					Vec3 target = helper.absoluteVec(i % 2 == 0 ? new Vec3(10.0, 2.6, 10.0) : new Vec3(5.0, 2.6, 2.0));
					if (move(attacker[0], target) && judged) {
						hostileAccepted[0]++;
					}
				}
				long nanos = HullGuard.nanos() - guard;
				long replayed = HullGuard.paidSamples() - samples;
				peak.end(nanos);
				burstSamples[index] += replayed;
				mostSamples[0] = Math.max(mostSamples[0], replayed);
				if (judged) {
					hostileNanos[0] += nanos;
				}
				// Travail borné par le plafond du tick : au plus un échantillon de rejeu par part de jeton.
				helper.assertTrue(replayed <= AttachSettings.hullJudgementTokensPerTickCap * AttachSettings.hullSamplesPerToken,
					"rafale hostile : " + replayed + " échantillons rejoués dans un tick");
			}, () -> remove(helper, attacker[0]));
		}
		helper.runAfterDelay(COST_FAR_TICK - 1, () -> {
			SpaceCraft.LOGGER.info(String.format(java.util.Locale.ROOT, "[HullGuard] coût : %d rafales hostiles près de 10 coques, 50 paquets "
				+ "par tick, garde %.1f µs par tick en moyenne, pires ticks %s ; rafale de chauffe : pires ticks "
				+ "%s ; %d paquets acceptés en %d ticks ; échantillons rejoués par rafale, chauffe d'abord : %s (au plus %d dans un tick)",
				COST_BURSTS, hostileNanos[0] / 1.0e3 / (COST_BURSTS * COST_BURST_TICKS), hostilePeak.worst(),
				coldPeak.worst(), hostileAccepted[0], COST_BURSTS * COST_BURST_TICKS, java.util.Arrays.toString(burstSamples), mostSamples[0]));
			for (int burst = 0; burst <= COST_BURSTS; burst++) {
				helper.assertTrue(burstSamples[burst] > 0, "rafale hostile " + burst + " : aucun rejeu");
			}
			hostilePeak.assertAtMost(helper, 10_000.0, "rafale hostile");
		});
		// (4) Fin de tick loin de tout.
		helper.runAfterDelay(COST_FAR_TICK, () -> {
			try {
				com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
				long now = helper.getLevel().getGameTime();
				// Bornes des vaisseaux en cache : l'index relit à part (itérateur) un vaisseau déplacé dont les bornes ne le sont pas
				// encore (ShipManager#flushMoved, commun à tous ses usages) ; seul le garde est mesuré ici.
				for (ShipEntity ship : ships) {
					ship.getWorldBounds();
				}
				for (int i = 0; i < 200; i++) {
					HullGuard.seed(far, null, now - AttachSettings.poseHistoryTicks);
					HullGuard.endTick(far);
				}
				long examinedBefore = HullGuard.examinedShips();
				long allocatedBefore = threads.getCurrentThreadAllocatedBytes();
				long begin = System.nanoTime();
				for (int i = 0; i < 1_000; i++) {
					HullGuard.seed(far, null, now - AttachSettings.poseHistoryTicks);
					HullGuard.endTick(far);
				}
				long elapsed = System.nanoTime() - begin;
				long allocated = threads.getCurrentThreadAllocatedBytes() - allocatedBefore;
				long farExamined = HullGuard.examinedShips() - examinedBefore;
				int large = ShipManager.get(helper.getLevel()).largeCount();
				SpaceCraft.LOGGER.info(String.format(java.util.Locale.ROOT, "[HullGuard] coût : fin de tick loin de tout, %d vaisseaux examinés et "
					+ "%d octets alloués en 1 000 appels, %.2f µs par appel", farExamined, allocated, elapsed / 1.0e3 / 1_000));
				helper.assertTrue(HullGuard.judgedPositionTick(far) > now - AttachSettings.poseHistoryTicks, "fin de tick sans requête");
				helper.assertTrue(farExamined <= 1_000L * large, "vaisseaux examinés loin de tout : " + farExamined);
				helper.assertTrue(allocated < 1_024, "fin de tick loin de tout : " + allocated + " octets alloués");
			} finally {
				remove(helper, far);
				for (ShipEntity ship : ships) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * Détachement imposé à côté d'une coque qui approche (huitième passage, BL-1) : placé au point courant du pont, la place vaut
	 * maintenant, pas au dernier {@code poseTick} du client (t − 3). Pont au repos, joueur attaché ; une plaque (1 × 3 × 5, dessous en
	 * demi-dalles, 0,5 bloc au-dessus du pont) arrive sur lui à 5 m/s. Détaché quand elle le recouvre de 0,3 bloc à la pose courante
	 * (pas encore à t − 3) : aussitôt poussé devant elle à la pose courante, client corrigé. Muet ensuite (jugé en fin de tick à
	 * t − maxPoseLag, la plaque passe sur lui puis rebondit) : jamais plus que le jeu dans la plaque à la pose jugée, poussé en fin de
	 * tick quand le retard la rattrape.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void forcedDetachIsPlacedAtTheCurrentPose(GameTestHelper helper) {
		ShipBlockStorage deckStorage = new ShipBlockStorage();
		TopologyTests.box(deckStorage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		ShipEntity deck = TopologyTests.spawn(helper, deckStorage, new BlockPos(1, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 center = new Vec3(2.5, 1.0, 2.5);
		Vec3 feet = AttachFrames.worldPosition(deck.getTransform(), center, player.getEyeHeight());
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		claim(player, deck, helper.getLevel().getGameTime(), center);
		helper.assertTrue(ShipAttachable.isAttached(player), "attache refusée");
		ShipBlockStorage plateStorage = new ShipBlockStorage();
		TopologyTests.box(plateStorage, BlockPos.ZERO, new BlockPos(0, 0, 4),
			Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
		TopologyTests.box(plateStorage, new BlockPos(0, 1, 0), new BlockPos(0, 2, 4), TopologyTests.armor());
		ShipEntity plate = TopologyTests.spawn(helper, plateStorage, new BlockPos(6, 3, 5));
		plate.setVelocity(new Vector3d(-5.0, 0.0, 0.0));
		long[] detachedAt = {-1L};
		int pushesBefore = ServerShipAttachments.session(player).hullPushes;
		int[] pushesAtDetach = {0};
		boolean[] done = {false};
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			if (done[0]) {
				return;
			}
			if (detachedAt[0] < 0) {
				double face = plate.getTransform().toWorld(Vec3.ZERO).x;
				if (player.getBoundingBox().maxX - face < 0.3) {
					return;
				}
				helper.assertTrue(!overlaps(plate, HonestClientSim.pose(plate, now - 3), player), "montage : déjà dans la plaque à t − 3");
				// Dernier poseTick du client : t − 3.
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq(), session.serverSeq(), deck.getId(), now - 3,
					center, Vec3.ZERO, 0.0F, 0.0F, ShipLocalMovePayload.ON_GROUND));
				helper.assertValueEqual(session.lastPoseTick(), (double) (now - 3), "dernier poseTick");
				helper.assertTrue(overlaps(plate, plate.getTransform(), player), "montage : pas dans la plaque à la pose courante");
				ServerShipAttachments.forceDetach(player, ServerShipAttachments.Reason.SHIP_GONE, false);
				helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché");
				helper.assertValueEqual(HullGuard.judgedPositionTick(player), (double) now, "tick de la position");
				helper.assertTrue(!overlaps(plate, plate.getTransform(), player), "dans la plaque à la pose courante après le détachement");
				helper.assertTrue(ServerShipAttachments.session(player).hullPushes > pushesBefore, "jamais poussé au détachement");
				pushesAtDetach[0] = ServerShipAttachments.session(player).hullPushes;
				detachedAt[0] = now;
			}
			double judged = HullGuard.judgedPositionTick(player);
			helper.assertTrue(!Double.isNaN(judged), "pose jugée inconnue après le détachement");
			ShipTransform pose = HonestClientSim.pose(plate, judged);
			helper.assertTrue(!overlaps(plate, pose, player), "dans la plaque à la pose jugée " + judged + " (détaché à " + detachedAt[0] + ") : "
				+ pose.toLocal(player.position()));
			acceptTeleport(player);
			if (now >= detachedAt[0] + 25) {
				done[0] = true;
				try {
					helper.assertTrue(ServerShipAttachments.session(player).hullPushes >= pushesAtDetach[0] + 5, "jamais poussé en fin de tick");
				} finally {
					remove(helper, player);
					plate.discard();
					deck.discard();
				}
				helper.succeed();
			}
		});
	}

	/** Montage coincé : pont, joueur attaché, linteau du monde (face {@code lintel} en x monde). */
	private record Squeeze(ShipEntity ship, ServerPlayer player, double lintel) {
	}

	/**
	 * Pont 5 × 5 à paroi arrière de demi-dalles (x local 0, y de 1 à 1,5 : elle passe sous le linteau), joueur attaché à 0,1 bloc
	 * devant elle, linteau de pierre du monde à hauteur de tête devant lui ; pont lancé vers le linteau (contact au 7e tick, comme
	 * {@code squeezedPlayerIsStoppedAtTheExactContact}).
	 */
	private static Squeeze squeeze(GameTestHelper helper) {
		for (int y = 4; y <= 5; y++) {
			for (int z = 3; z <= 12; z++) {
				helper.setBlock(new BlockPos(4, y, z), Blocks.STONE);
			}
		}
		double lintel = helper.absoluteVec(new Vec3(4.0, 0.0, 0.0)).x;
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 1, 4), Blocks.STONE_SLAB.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 center = new Vec3(2.5, 1.0, 2.5);
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), center, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), ship.getId(),
			ship.level().getGameTime(), center, Vec3.ZERO, 0.0F, 0.0F, ShipLocalMovePayload.ON_GROUND));
		helper.assertTrue(ShipAttachable.isAttached(player), "attache refusée");
		Vec3 nearWall = new Vec3(1.4, 1.0, 2.5);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq(), session.serverSeq(), ship.getId(),
			ship.level().getGameTime(), nearWall, new Vec3(-1.1, 0.0, 0.0), 0.0F, 0.0F, ShipLocalMovePayload.ON_GROUND));
		ship.setVelocity(new Vector3d(1.4005 / 7.0 * 20.0, 0.0, 0.0));
		return new Squeeze(ship, player, lintel);
	}

	// --- Clients honnêtes ----------------------------------------------------------------------

	/**
	 * Clients honnêtes simulés, 200 ticks, contre une plaque (1 × 4 × 9) qui avance et recule à 4 m/s vers eux : marche vers elle
	 * (bloqué, poussé), le long de sa face, recul, poursuite ; un quatrième immobile devant elle (jetpack sans gravité) ; vues en
	 * retard de 3, 5 et 9 ticks, livrées une par tick ou par rafales de 0, 2, 1 et 3 paires. Jamais corrigés.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 260)
	public void honestWalkAgainstMovingHullsIsNeverCorrected(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 3, 8), TopologyTests.armor());
		ShipEntity plate = TopologyTests.spawn(helper, storage, new BlockPos(9, 2, 3));
		List<ShipEntity> ships = List.of(plate);
		int[] bursts = {0, 2, 1, 3};
		List<HonestClientSim> sims = new ArrayList<>();
		double[] delays = {3.0, 5.0, 9.0, 5.0};
		double[] lanes = {4.0, 6.5, 9.0, 11.0};
		for (int i = 0; i < delays.length; i++) {
			ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
			Vec3 feet = helper.absoluteVec(new Vec3(i == 3 ? 7.5 : 4.0, 3.0, lanes[i]));
			sims.add(new HonestClientSim(helper, player, ships, delays[i], i == 0 ? new int[0] : bursts, feet));
		}
		eachTick(helper, 20, 200, t -> {
			if (t % 20 == 0) {
				plate.setVelocity(new Vector3d((t / 20) % 2 == 0 ? -4.0 : 4.0, 0.0, 0.0));
			}
			Vec3 walk = t < 50 ? new Vec3(0.12, 0.0, 0.0) : t < 90 ? new Vec3(0.05, 0.0, 0.08) : t < 120 ? new Vec3(-0.15, 0.0, 0.0)
				: new Vec3(0.25, 0.0, 0.0);
			for (int i = 0; i < sims.size(); i++) {
				sims.get(i).tick(i == 3 ? Vec3.ZERO : walk);
			}
		}, () -> {
			try {
				for (HonestClientSim sim : sims) {
					sim.flush();
				}
				int pushes = 0;
				for (int i = 0; i < sims.size(); i++) {
					HonestClientSim sim = sims.get(i);
					SpaceCraft.LOGGER.info("[HullGuard] {}", sim.summary("honnête, retard " + delays[i]));
					sim.assertNeverCorrected("retard " + delays[i] + " (" + i + ")");
					pushes += sim.pushes;
				}
				helper.assertTrue(pushes >= 20, "trop peu de poussées pour éprouver le rejeu : " + pushes);
			} finally {
				for (HonestClientSim sim : sims) {
					remove(helper, sim.player);
				}
				plate.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Clients honnêtes simulés près d'une barre (1 × 4 × 7) qui tourne de 3° par tick : son bout balaie leur place (poussés) ;
	 * retards de 3, 5 et 9 ticks. Puis une plaque (3 × 4 × 3) passe à 60 m/s sur un autre : traversée honnête (poussée d'un
	 * échantillon par tick, côté client comme côté serveur). Jamais corrigés.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void honestNearRotatingHullIsNeverCorrected(GameTestHelper helper) {
		ShipBlockStorage bar = new ShipBlockStorage();
		TopologyTests.box(bar, BlockPos.ZERO, new BlockPos(0, 3, 6), TopologyTests.armor());
		ShipEntity rotor = TopologyTests.spawn(helper, bar, new BlockPos(5, 2, 2));
		ShipBlockStorage plateStorage = new ShipBlockStorage();
		TopologyTests.box(plateStorage, BlockPos.ZERO, new BlockPos(2, 3, 2), TopologyTests.armor());
		ShipEntity plate = TopologyTests.spawn(helper, plateStorage, new BlockPos(0, 2, 12));
		List<ShipEntity> ships = List.of(rotor, plate);
		Vec3 center = rotor.getTransform().toWorld(new Vec3(0.5, 0.0, 3.5));
		List<HonestClientSim> sims = new ArrayList<>();
		double[] delays = {3.0, 5.0, 9.0};
		for (int i = 0; i < delays.length; i++) {
			double angle = Math.toRadians(40.0 + 100.0 * i);
			Vec3 feet = new Vec3(center.x + 2.6 * Math.cos(angle), center.y + 1.0, center.z + 2.6 * Math.sin(angle));
			sims.add(new HonestClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), ships, delays[i], i == 0 ? new int[0] : new int[] {0, 2, 1, 3},
				feet));
		}
		HonestClientSim crossed = new HonestClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), ships, 3.0, new int[0],
			helper.absoluteVec(new Vec3(8.0, 3.0, 13.5)));
		eachTick(helper, 20, 120, t -> {
			if (t == 0) {
				rotor.setAngularVelocity(new Vector3d(0.0, Math.toRadians(3.0) * 20.0, 0.0));
			}
			if (t == 60) {
				plate.setVelocity(new Vector3d(60.0, 0.0, 0.0));
			}
			if (t == 64) {
				plate.setVelocity(new Vector3d(0.0, 0.0, 0.0));
			}
			for (HonestClientSim sim : sims) {
				sim.tick(new Vec3(0.0, 0.0, 0.0));
			}
			crossed.tick(Vec3.ZERO);
		}, () -> {
			try {
				for (HonestClientSim sim : sims) {
					sim.flush();
				}
				int pushes = 0;
				for (int i = 0; i < sims.size(); i++) {
					SpaceCraft.LOGGER.info("[HullGuard] {}", sims.get(i).summary("rotation, retard " + delays[i]));
					sims.get(i).assertNeverCorrected("rotation, retard " + delays[i]);
					pushes += sims.get(i).pushes;
				}
				SpaceCraft.LOGGER.info("[HullGuard] {}", crossed.summary("plaque à 60 m/s"));
				crossed.assertNeverCorrected("plaque à 60 m/s");
				helper.assertTrue(pushes >= 3, "la barre n'a poussé personne : " + pushes);
				helper.assertTrue(crossed.pushes >= 1, "la plaque n'a pas poussé le joueur");
			} finally {
				for (HonestClientSim sim : sims) {
					remove(helper, sim.player);
				}
				remove(helper, crossed.player);
				rotor.discard();
				plate.discard();
			}
			helper.succeed();
		});
	}

	// --- Tête de lecture réelle (septième passage, I1) ------------------------------------------

	/** Plaque (1 × 4 × {@code length}) à la position relative {@code origin}. */
	private static ShipEntity plate(GameTestHelper helper, BlockPos origin, int length) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 3, length - 1), TopologyTests.armor());
		return TopologyTests.spawn(helper, storage, origin);
	}

	/**
	 * Coque qui accélère sans cesse : vitesse vers −x de {@code 6 sin(2π t / 60)} m/s (elle avance de 5,7 blocs puis revient) et lacet
	 * de {@code 0,4 cos(2π t / 60)} rad/s, réglés à chaque tick : l'extrapolation du client (vitesses constantes) s'écarte de la
	 * trajectoire réelle.
	 */
	private static void accelerate(ShipEntity ship, int t) {
		double phase = 2.0 * Math.PI * t / 60.0;
		ship.setVelocity(new Vector3d(-6.0 * Math.sin(phase), 0.0, 0.0));
		ship.setAngularVelocity(new Vector3d(0.0, 0.4 * Math.cos(phase), 0.0));
	}

	private static void finish(GameTestHelper helper, List<TimelineClientSim> sims, String label, java.util.function.Consumer<TimelineClientSim> extra,
		ShipEntity... ships) {
		try {
			int pushes = 0;
			for (int i = 0; i < sims.size(); i++) {
				TimelineClientSim sim = sims.get(i);
				sim.flush();
				SpaceCraft.LOGGER.info("[HullGuard] {}", sim.summary(label + " (" + i + ")"));
				sim.assertNeverCorrected(label + " (" + i + ")");
				extra.accept(sim);
				pushes += sim.pushes;
			}
			helper.assertTrue(pushes >= 10, label + " : trop peu de poussées pour éprouver le rejeu : " + pushes);
		} finally {
			for (TimelineClientSim sim : sims) {
				remove(helper, sim.player);
			}
			for (ShipEntity ship : ships) {
				ship.discard();
			}
		}
		helper.succeed();
	}

	/**
	 * Instantanés en retard (I1) : trois clients honnêtes avec la vraie tête de lecture devant une plaque qui accélère sans cesse
	 * ({@link #accelerate}) ; instantanés retardés de 0 à 8 ticks selon des motifs différents (au-delà de 2, la tête extrapole, jusqu'à
	 * 5 ticks, puis fige ; la rafale qui suit la ramène), paquets livrés 0, 1 ou 2 ticks plus tard ; l'un immobile, l'un qui marche
	 * vers la plaque, l'un le long d'elle. Jamais corrigés, et des échantillons extrapolés pour chacun.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 220)
	public void timelineClientWithLateSnapshotsIsNeverCorrected(GameTestHelper helper) {
		ShipEntity plate = plate(helper, new BlockPos(12, 2, 3), 9);
		int[][] delays = {{0, 0, 0, 4, 0, 0, 0, 6, 0, 1, 0, 0, 3, 0, 0, 5}, {2, 2, 2, 2, 7, 2, 2, 2}, {0, 3, 0, 3, 0, 8, 0, 0}};
		double[] lanes = {4.5, 7.5, 10.5};
		Vec3[] walks = {Vec3.ZERO, new Vec3(0.05, 0.0, 0.0), new Vec3(0.0, 0.0, 0.03)};
		List<TimelineClientSim> sims = new ArrayList<>();
		for (int i = 0; i < delays.length; i++) {
			sims.add(new TimelineClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(plate), new int[] {0}, delays[i], new int[0], i,
				helper.absoluteVec(new Vec3(9.5, 3.0, lanes[i]))));
		}
		eachTick(helper, 20, 150, t -> {
			accelerate(plate, t);
			for (int i = 0; i < sims.size(); i++) {
				sims.get(i).tick(walks[i]);
			}
		}, () -> finish(helper, sims, "instantanés en retard", sim -> helper.assertTrue(sim.extrapolated > 0, "jamais extrapolé"), plate));
	}

	/**
	 * Vaisseau nouvellement suivi (I1) : une plaque (1 × 4 × 9) au repos à 4,7 blocs se met à accélérer vers deux clients honnêtes
	 * (4 m/s², jusqu'à 4 m/s, puis freine) ; ils ne la suivent qu'à partir du cinquième tick de sa course (première pose tenue, puis
	 * interpolée) ; immobiles devant elle, poussés. Une seconde plaque (1 × 4 × 3), suivie dès le début, accélère sans cesse à côté
	 * ({@link #accelerate}), devant un troisième client. Instantanés à 0, 3 et 1 ticks, paquets à 0, 2 et 1 ticks. Un quatrième client
	 * se tient à 0,1 bloc derrière une plaque (1 × 4 × 3) qui apparaît en cours de route et s'éloigne de lui à 8 m/s : avant son
	 * apparition, elle n'avait aucune pose (le rejeu ne part jamais d'avant son premier tick d'historique, ni ne la juge dans le tick
	 * où elle apparaît). Jamais corrigés, et des poses tenues pour chacun.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void timelineClientNewlyTrackingAHullIsNeverCorrected(GameTestHelper helper) {
		ShipEntity late = plate(helper, new BlockPos(15, 2, 2), 9);
		ShipEntity steady = plate(helper, new BlockPos(12, 2, 12), 3);
		List<TimelineClientSim> sims = new ArrayList<>();
		int[][] delays = {{0}, {3}};
		for (int i = 0; i < 2; i++) {
			sims.add(new TimelineClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(late, steady), new int[] {25, 0}, delays[i],
				new int[0], 2 * i, helper.absoluteVec(new Vec3(10.0, 3.0, 4.0 + 3.0 * i))));
		}
		TimelineClientSim side = new TimelineClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(late, steady), new int[] {25, 0},
			new int[] {1}, new int[0], 1, helper.absoluteVec(new Vec3(9.5, 3.0, 13.5)));
		sims.add(side);
		TimelineClientSim behind = new TimelineClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(late, steady),
			new int[] {25, 0}, new int[] {0}, new int[0], 0, helper.absoluteVec(new Vec3(4.4, 3.0, 1.5)));
		sims.add(behind);
		ShipEntity[] spawned = {null};
		eachTick(helper, 20, 130, t -> {
			if (t == 30) {
				ShipBlockStorage storage = new ShipBlockStorage();
				TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 3, 2), TopologyTests.armor());
				spawned[0] = TopologyTests.spawn(helper, storage, new BlockPos(3, 2, 0));
				spawned[0].setVelocity(new Vector3d(-8.0, 0.0, 0.0));
				behind.track(spawned[0]);
			} else if (t == 35) {
				spawned[0].setVelocity(new Vector3d(0.0, 0.0, 0.0));
			}
			if (t >= 20 && t < 60) {
				late.setVelocity(new Vector3d(-Math.min(0.2 * (t - 19), 4.0), 0.0, 0.0));
			} else if (t >= 60) {
				late.setVelocity(new Vector3d(-Math.max(4.0 - 0.2 * (t - 59), 0.0), 0.0, 0.0));
			}
			accelerate(steady, t);
			for (TimelineClientSim sim : sims) {
				sim.tick(Vec3.ZERO);
			}
		}, () -> {
			spawned[0].discard();
			helper.assertTrue(behind.held(2) > 0, "plaque apparue : aucune pose tenue");
			finish(helper, sims, "nouvellement suivi", sim -> helper.assertTrue(sim.held(0) > 0, "plaque suivie en route : aucune pose tenue"),
				late, steady);
		});
	}

	/**
	 * Recalage d'horloge en arrière (I1) : le serveur tourne à 10 TPS pendant deux phases de 20 ticks (deux ticks client par tick
	 * serveur) ; la tête prend de l'avance, extrapole, fige, puis se recale en arrière (annoncé : le plancher des ticks de la plaque
	 * est abaissé), la première fois pendant que la plaque ({@link #accelerate}) avance sur les joueurs. Deux clients honnêtes
	 * immobiles devant elle (instantanés à 1 et 3 ticks, paquets à 0 et 3 ticks) ; deux qui marchent vers elle à 0,2 bloc par tick
	 * client (instantanés à 5 et 4 ticks, paquets à 1 et 2 ticks) : après le recalage, leur client voit la plaque reculer et ils
	 * entrent dans la place qu'elle vient de quitter. Jamais corrigés, et au moins un recalage pour chacun.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void timelineClientResyncingItsClockIsNeverCorrected(GameTestHelper helper) {
		ShipEntity plate = plate(helper, new BlockPos(12, 2, 3), 9);
		int[] clientTicks = new int[130];
		for (int t = 0; t < clientTicks.length; t++) {
			clientTicks[t] = t >= 6 && t < 26 || t >= 70 && t < 90 ? 2 : 1;
		}
		List<TimelineClientSim> sims = new ArrayList<>();
		int[][] delays = {{1}, {3}, {5}, {4}};
		int[] uplinks = {0, 3, 1, 2};
		Vec3[] inputs = {Vec3.ZERO, Vec3.ZERO, new Vec3(0.2, 0.0, 0.0), new Vec3(0.2, 0.0, 0.0)};
		for (int i = 0; i < delays.length; i++) {
			sims.add(new TimelineClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(plate), new int[] {0}, delays[i], clientTicks,
				uplinks[i], helper.absoluteVec(new Vec3(9.5, 3.0, 5.0 + 2.0 * i))));
		}
		eachTick(helper, 20, 130, t -> {
			accelerate(plate, t);
			for (int i = 0; i < sims.size(); i++) {
				sims.get(i).tick(inputs[i]);
			}
		}, () -> finish(helper, sims, "recalage d'horloge", sim -> {
			helper.assertTrue(sim.resyncs(0) >= 1, "jamais recalé");
			helper.assertTrue(sim.extrapolated > 0, "jamais extrapolé");
		}, plate));
	}

	// --- Huitième passage -------------------------------------------------------------------------

	/**
	 * BL-1 : détachement imposé d'un porteur en mouvement. Cabine à 5 m/s (+x), joueur attaché 0,1 bloc derrière sa proue, dernier
	 * {@code poseTick} du client t − 10 ; détaché au point courant du vaisseau, la position vaut maintenant. Un client modifié annonce
	 * alors la vue t − 10 (la proue y est 2,5 blocs en arrière : il y serait devant elle) et avance de 2 blocs : refusé (le recul de
	 * sa vue est rejoué depuis maintenant, la proue le ramène dans la cabine), jamais au-delà de la proue à la pose courante. Semée au
	 * dernier {@code poseTick}, la position y serait jugée devant la proue, et la traversée acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void forcedDetachFromAMovingCarrierIsSeededNow(GameTestHelper helper) {
		ShipEntity cabin = cabin(helper, new BlockPos(1, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 inside = new Vec3(4.6, 1.0, 2.5);
		Vec3 feet = AttachFrames.worldPosition(cabin.getTransform(), inside, player.getEyeHeight());
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		claim(player, cabin, helper.getLevel().getGameTime(), inside);
		helper.assertTrue(ShipAttachable.isAttached(player), "attache refusée");
		cabin.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		helper.runAfterDelay(14, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq(), session.serverSeq(), cabin.getId(),
					now - 10, inside, Vec3.ZERO, 0.0F, 0.0F, ShipLocalMovePayload.ON_GROUND));
				helper.assertValueEqual(session.lastPoseTick(), (double) (now - 10), "dernier poseTick");
				ServerShipAttachments.forceDetach(player, ServerShipAttachments.Reason.SHIP_GONE, false);
				helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché");
				helper.assertValueEqual(HullGuard.judgedPositionTick(player), (double) now, "tick de la position");
				helper.assertValueEqual(HullGuard.judgedShipTick(player, cabin.getId()), (double) now, "pose jugée de la cabine");
				Vec3 placed = player.position();
				helper.assertTrue(cabin.getTransform().toLocal(placed).x < 5.0, "montage : placé hors de la cabine");
				int refusals = session.hullRefusals;
				announce(player, cabin, now - 10);
				helper.assertTrue(!move(player, placed.add(2.0, 0.0, 0.0)), "traversée de la proue acceptée");
				helper.assertValueEqual(session.hullRefusals, refusals + 1, "refus du garde");
				helper.assertTrue(cabin.getTransform().toLocal(player.position()).x < 5.0, "au-delà de la proue : "
					+ cabin.getTransform().toLocal(player.position()));
			} finally {
				remove(helper, player);
				cabin.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * BL-2 : vue extrapolée au-delà de maintenant (tick t + 4, extrapolée de 5 ticks depuis l'entrée t − 1). Cabine à 10 m/s (+x),
	 * joueur 0,1 bloc devant sa proue, position jugée maintenant. À t + 4, la proue extrapolée est 2 blocs plus loin : atteinte d'un
	 * coup depuis la pose courante, elle passerait par-dessus lui et le laisserait dans la cabine ; rejouée tick par tick le long de
	 * sa branche extrapolée, elle le pousse devant elle : rester à sa place (dans la cabine à cette pose) est refusé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void extrapolatedViewBeyondNowIsReplayedAlongItsBranch(GameTestHelper helper) {
		ShipEntity cabin = cabin(helper, new BlockPos(1, 2, 5));
		cabin.setVelocity(new Vector3d(10.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(6, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				Vec3 feet = cabin.getTransform().toWorld(new Vec3(6.4, 1.0, 2.5));
				place(player, feet, now);
				HullGuard.onView(player, new ShipViewPayload(List.of(new ShipViewPayload.Entry(cabin.getId(), now + 4.0, 5.0, 0))));
				helper.assertValueEqual(HullGuard.pendingViewTick(player, cabin.getId()), now + 4.0, "montage : vue extrapolée gardée");
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				int refusals = session.hullRefusals;
				helper.assertTrue(!move(player, feet.add(0.0, 0.0, 0.01)), "laissé dans la cabine à la pose extrapolée");
				helper.assertValueEqual(session.hullRefusals, refusals + 1, "refus du garde");
				// Le client honnête, poussé devant la proue extrapolée (2 blocs plus loin), y est accepté.
				announce(player, cabin, now);
				helper.assertTrue(move(player, feet.add(0.0, 0.0, 0.02)), "position honnête refusée après le refus");
			} finally {
				remove(helper, player);
				cabin.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * BL-3 : revendication pendant qu'une correction attend sa confirmation : refusée (la position est au serveur, le client ne l'a pas
	 * encore) ; confirmée, acceptée. Pont au repos, joueur debout dessus, non attaché.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 20)
	public void claimWhileATeleportIsPendingIsRefused(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		ShipEntity deck = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(2, () -> {
			try {
				Vec3 center = new Vec3(2.5, 1.0, 2.5);
				Vec3 feet = AttachFrames.worldPosition(deck.getTransform(), center, player.getEyeHeight());
				player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
				player.connection.teleport(feet.x, feet.y, feet.z, 0.0F, 0.0F);
				helper.assertTrue(((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$awaitingPosition() != null,
					"montage : aucune téléportation en attente");
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				int rejected = session.rejectedClaims;
				claim(player, deck, helper.getLevel().getGameTime(), center);
				helper.assertTrue(!ShipAttachable.isAttached(player), "attaché pendant la téléportation");
				helper.assertValueEqual(session.rejectedClaims, rejected + 1, "revendications refusées");
			} catch (RuntimeException e) {
				remove(helper, player);
				deck.discard();
				throw e;
			}
		});
		helper.runAfterDelay(4, () -> {
			try {
				acceptTeleport(player);
				claim(player, deck, helper.getLevel().getGameTime(), new Vec3(2.5, 1.0, 2.51));
				helper.assertTrue(ShipAttachable.isAttached(player), "revendication refusée après la confirmation");
			} finally {
				remove(helper, player);
				deck.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * BL-3 : pose jugée perdue. Joueur debout sur un pont qui avance à 1 m/s, non attaché, jugé près de lui ; une correction attend
	 * sa confirmation (il ne la confirme pas). Le pont se gare 90 ticks : plus aucun jugement (aucun candidat), sa pose jugée vieillit
	 * au-delà de l'historique (64 ticks). Il repart ; le joueur confirme et revendique le pont : refusée, le chemin du pont depuis la
	 * pose jugée est perdu (jamais rejoué depuis le début de l'historique, en silence).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 140)
	public void lostJudgedPoseRefusesTheClaim(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		ShipEntity deck = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 5));
		deck.setVelocity(new Vector3d(1.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		double[] judged = {Double.NaN};
		helper.runAfterDelay(4, () -> {
			long now = helper.getLevel().getGameTime();
			Vec3 feet = deck.getTransform().toWorld(new Vec3(2.5, 1.0, 2.5));
			player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
			announce(player, deck, now - 3);
			helper.assertTrue(move(player, feet.add(0.0, 0.0, 0.01)), "position de départ refusée");
			judged[0] = HullGuard.judgedShipTick(player, deck.getId());
			helper.assertTrue(!Double.isNaN(judged[0]), "montage : pont jamais jugé");
			Vec3 at = player.position();
			player.connection.teleport(at.x, at.y, at.z, 0.0F, 0.0F);
			deck.setVelocity(new Vector3d());
			deck.setParked(true);
		});
		helper.runAfterDelay(100, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				double tick = HullGuard.judgedShipTick(player, deck.getId());
				helper.assertTrue(!Double.isNaN(tick) && tick < now - AttachSettings.poseHistoryTicks,
					"montage : pose jugée du pont " + tick + " encore dans l'historique (maintenant " + now + ")");
				deck.setParked(false);
				deck.setVelocity(new Vector3d(1.0, 0.0, 0.0));
				helper.assertTrue(!ShipEntityCollisions.isAtRest(deck), "montage : pont au repos");
				acceptTeleport(player);
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				int rejected = session.rejectedClaims;
				claim(player, deck, now, deck.getTransform().toLocal(player.position()));
				helper.assertTrue(!ShipAttachable.isAttached(player), "revendication acceptée depuis une pose jugée perdue");
				helper.assertValueEqual(session.rejectedClaims, rejected + 1, "revendications refusées");
			} finally {
				remove(helper, player);
				deck.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * I-1 : rangs saturés. Seize blocs (vaisseaux d'un bloc) juste au-dessus du joueur, en mouvement lent : un jugement les prend
	 * tous ; puis il s'éloigne de 4,5 blocs (dix-sept candidats : le dix-septième, au-dessus de son arrivée, n'a aucun rang) ; puis de
	 * 0,5 : le dix-septième est seul candidat, il prend le rang du moins récemment servi des seize (pose jugée gardée, mais ils ne sont
	 * plus candidats), et sa pose est jugée. Sans priorité des candidats, aucun rang ne se libère : jamais de pose jugée pour lui.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void saturatedSlotsGiveWayToACandidate(GameTestHelper helper) {
		List<ShipEntity> blocks = new ArrayList<>();
		for (int x = 0; x < 4; x++) {
			for (int z = 0; z < 4; z++) {
				blocks.add(block(helper, new BlockPos(6 + x, 5, 8 + z)));
			}
		}
		ShipEntity late = block(helper, new BlockPos(8, 5, 4));
		for (ShipEntity ship : blocks) {
			ship.setVelocity(new Vector3d(0.2, 0.0, 0.0));
		}
		late.setVelocity(new Vector3d(0.2, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(4, () -> {
			Vec3 feet = helper.absoluteVec(new Vec3(8.0, 3.0, 10.0));
			place(player, feet, helper.getLevel().getGameTime());
			helper.assertTrue(move(player, feet.add(0.05, 0.0, 0.0)), "premier pas refusé");
			for (ShipEntity ship : blocks) {
				helper.assertTrue(!Double.isNaN(HullGuard.judgedShipTick(player, ship.getId())), "montage : bloc " + ship.getId() + " jamais jugé");
			}
		});
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(move(player, player.position().add(0.0, 0.0, -4.5)), "deuxième pas refusé");
			helper.assertTrue(Double.isNaN(HullGuard.judgedShipTick(player, late.getId())), "montage : dix-septième déjà jugé");
		});
		helper.runAfterDelay(6, () -> {
			try {
				helper.assertTrue(move(player, player.position().add(0.0, 0.0, -0.5)), "troisième pas refusé");
				helper.assertTrue(!Double.isNaN(HullGuard.judgedShipTick(player, late.getId())), "candidat sans rang : pose jamais jugée");
			} finally {
				remove(helper, player);
				for (ShipEntity ship : blocks) {
					ship.discard();
				}
				late.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * M-5 : revendication d'un vaisseau qui vient de s'arrêter. Position jugée à t − 12 devant la proue d'une cabine à 5 m/s ; la
	 * cabine se gare juste avant la revendication de l'intérieur à la pose t. Au repos, elle a encore bougé dans la fenêtre du retard
	 * ({@link HullGuard#moving}) : la revendication est rejouée (la proue l'a poussé devant elle) et refusée. Jugée comme un vaisseau
	 * au repos, la position serveur ramenée à sa pose serait dans la cabine.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void claimOfAHullThatJustStoppedIsReplayed(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(1, 2, 5));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(20, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				double lag = ShipBlocksAround.lagTicks(player.connection.latency()) + AttachSettings.poseLagMargin;
				ShipTransform old = HonestClientSim.pose(ship, now - lag);
				Vec3 start = old.toWorld(new Vec3(6.4, 1.0, 2.5));
				player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
				announce(player, ship, now - lag);
				helper.assertTrue(move(player, start.add(0.0, 0.0, 0.01)), "position de départ refusée");
				ship.setVelocity(new Vector3d());
				ship.setParked(true);
				helper.assertTrue(ShipEntityCollisions.isAtRest(ship), "montage : cabine en mouvement");
				claim(player, ship, now, new Vec3(3.0, 1.0, 2.5));
				helper.assertTrue(!ShipAttachable.isAttached(player), "attaché dans la cabine après la traversée");
				helper.assertTrue(HullGuard.moving(player, ship), "cabine arrêtée dans la fenêtre du retard : jugée immobile");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Revendication d'un vaisseau apparu après la position jugée (I-1 et BL-3) : le joueur, jugé à son arrivée, n'a aucun rang pour une
	 * cabine à 5 m/s apparue trois ticks plus tard ; le tick de sa position jugée précède tout l'historique de la cabine, qui n'est
	 * pas tronqué (elle n'existait pas). Rejouée depuis sa première entrée, la revendication de sa place dans la cabine est acceptée ;
	 * tenue pour perdue (comme un historique tronqué), elle serait refusée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void claimOfAHullThatAppearedAfterThePositionIsAccepted(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ShipEntity[] ship = {null};
		helper.runAfterDelay(3, () -> {
			ship[0] = cabin(helper, new BlockPos(1, 2, 5));
			ship[0].setVelocity(new Vector3d(5.0, 0.0, 0.0));
		});
		helper.runAfterDelay(6, () -> {
			try {
				ShipEntity cabin = ship[0];
				helper.assertTrue(HullGuard.moving(player, cabin) && cabin.poseHistory().oldest() != null && !cabin.poseHistory().truncated(),
					"montage : cabine immobile ou sans historique");
				Vec3 feet = new Vec3(2.5, 1.0, 2.5);
				Vec3 world = AttachFrames.worldPosition(cabin.getTransform(), feet, player.getEyeHeight());
				player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
				claim(player, cabin, helper.getLevel().getGameTime(), feet);
				helper.assertTrue(ShipAttachable.isAttached(player), "revendication d'une cabine apparue après la position jugée refusée");
			} finally {
				remove(helper, player);
				if (ship[0] != null) {
					ship[0].discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * I-6 : transfert d'un vaisseau à l'autre, rejoué depuis la pose du vaisseau quitté au même {@code poseTick}. Ponts A et B à
	 * 20 m/s, B juste devant A ; barreaux de fer (nord-sud) sur B en x local 1. Attaché à A à cheval sur son bord avant (et sur
	 * l'arrière de B), le joueur revendique B à la même place, vue à t − 3 : acceptée. Partie de l'œil serveur (porté jusqu'à
	 * maintenant, 3 blocs plus loin) ramené à la pose t − 3 de B, la revendication partirait au-delà des barreaux et serait refusée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void transferIsReplayedFromThePreviousShipPose(GameTestHelper helper) {
		// B d'abord : il bouge avant A dans le tick, les ponts ne se recoupent jamais.
		ShipBlockStorage bStorage = new ShipBlockStorage();
		TopologyTests.box(bStorage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		TopologyTests.box(bStorage, new BlockPos(1, 1, 0), new BlockPos(1, 2, 4), Blocks.IRON_BARS.defaultBlockState()
			.setValue(net.minecraft.world.level.block.IronBarsBlock.NORTH, true).setValue(net.minecraft.world.level.block.IronBarsBlock.SOUTH, true));
		ShipEntity b = TopologyTests.spawn(helper, bStorage, new BlockPos(6, 2, 5));
		ShipBlockStorage aStorage = new ShipBlockStorage();
		TopologyTests.box(aStorage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		ShipEntity a = TopologyTests.spawn(helper, aStorage, new BlockPos(1, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Vec3 onA = new Vec3(4.95, 1.0, 2.5);
		helper.runAfterDelay(2, () -> {
			Vec3 world = AttachFrames.worldPosition(a.getTransform(), onA, player.getEyeHeight());
			player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
			claim(player, a, helper.getLevel().getGameTime(), onA);
			acceptTeleport(player);
			helper.assertTrue(ServerShipAttachments.shipOf(player) == a, "attache à A refusée");
			a.setVelocity(new Vector3d(20.0, 0.0, 0.0));
			b.setVelocity(new Vector3d(20.0, 0.0, 0.0));
		});
		helper.runAfterDelay(7, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				acceptTeleport(player);
				helper.assertTrue(a.getVelocity().x() > 19.9 && b.getVelocity().x() > 19.9, "montage : ponts ralentis " + a.getVelocity() + " " + b.getVelocity());
				Vec3 eye = AttachFrames.eyeWorld(HonestClientSim.pose(a, now - 3), onA, player.getEyeHeight());
				Vec3 onB = AttachFrames.feetFromEye(HonestClientSim.pose(b, now - 3), eye, player.getEyeHeight());
				helper.assertTrue(onB.x > -0.3 && onB.x < 0.3, "montage : place sur B " + onB);
				ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), b.getId(),
					now - 3, onB, Vec3.ZERO, 0.0F, 0.0F, ShipLocalMovePayload.ON_GROUND));
				helper.assertTrue(ServerShipAttachments.shipOf(player) == b, "transfert honnête refusé");
			} finally {
				remove(helper, player);
				a.discard();
				b.discard();
			}
			helper.succeed();
		});
	}

	// --- Écrasement (huitième passage, règle de l'utilisateur) --------------------------------------

	/** Montage d'écrasement : plaque qui se pose sur le joueur, debout dans un trou d'un bloc ; pieds {@code feet}. */
	private record Crush(ShipEntity plate, ServerPlayer player, Vec3 feet, double ground) {
	}

	/**
	 * Sol de pierre (y relatif 2, x et z de 0 à 6) percé d'un trou en (3, 2, 3), fond de pierre en (3, 1, 3) et (3, 0, 3) ; joueur
	 * {@code player} debout au fond du trou (pieds en y 2 : sa tête dépasse le sol de 0,8 bloc). Plaque de 5 × 1 × 5 au-dessus (dessous
	 * à 1 bloc du sol) qui descend à 4 m/s ; arrêtée et garée en se posant ({@link #landPlate}).
	 */
	private static Crush crush(GameTestHelper helper, ServerPlayer player) {
		for (int x = 0; x <= 6; x++) {
			for (int z = 0; z <= 6; z++) {
				if (x != 3 || z != 3) {
					helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
				}
			}
		}
		helper.setBlock(new BlockPos(3, 1, 3), Blocks.STONE);
		helper.setBlock(new BlockPos(3, 0, 3), Blocks.STONE);
		double ground = helper.absoluteVec(new Vec3(0.0, 3.0, 0.0)).y;
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		ShipEntity plate = TopologyTests.spawn(helper, storage, new BlockPos(1, 4, 1));
		Vec3 feet = helper.absoluteVec(new Vec3(3.5, 2.0, 3.5));
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		acceptTeleport(player);
		plate.setVelocity(new Vector3d(0.0, -4.0, 0.0));
		return new Crush(plate, player, feet, ground);
	}

	/** La plaque touche le sol : arrêtée et garée (une fois). */
	private static void landPlate(Crush crush) {
		ShipEntity plate = crush.plate();
		if (!plate.isParked() && plate.getTransform().toWorld(Vec3.ZERO).y <= crush.ground() + 0.05) {
			plate.setVelocity(new Vector3d());
			plate.setParked(true);
		}
	}

	/**
	 * Écrasé : une plaque se pose sur un joueur debout dans un trou d'un bloc (muet ; il confirme les corrections). Le garde la rejoue
	 * sur lui : poussé vers le bas, le fond du trou l'arrête ; aucune sortie à travers la plaque : il reste à sa place, jamais dans le
	 * vaisseau, et suffoque (dégâts {@code inWall} de vanilla). Il creuse sous ses pieds et descend : accepté, libéré, plus de dégâts.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void landingHullCrushesAPlayerInAHollow(GameTestHelper helper) {
		Crush crush = crush(helper, ShipAttachGameTests.survivalPlayer(helper));
		ServerPlayer player = crush.player();
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		float[] health = {0.0F};
		int[] crushed = {0};
		boolean[] dug = {false};
		helper.onEachTick(() -> {
			landPlate(crush);
			acceptTeleport(player);
			// Jusqu'au trou creusé (ensuite, il descend : l'ordre des rappels d'un même tick n'est pas fixé).
			if (!dug[0]) {
				helper.assertTrue(player.position().equals(crush.feet()), "écrasé, déplacé : " + player.position());
			}
		});
		helper.runAfterDelay(60, () -> {
			helper.assertTrue(crush.plate().isParked(), "montage : la plaque ne s'est pas posée");
			helper.assertTrue(session.hullCrushTicks > 0, "jamais écrasé");
			helper.assertTrue(player.getHealth() < player.getMaxHealth(), "aucun dégât de suffocation");
			helper.assertTrue(player.getLastDamageSource() != null && player.getLastDamageSource().is(DamageTypes.IN_WALL),
				"dégâts autres que la suffocation : " + player.getLastDamageSource());
			helper.assertTrue(session.hullPinned > 0, "jamais coincé par le garde");
			// Il creuse le fond du trou et descend d'un bloc.
			helper.setBlock(new BlockPos(3, 1, 3), Blocks.AIR);
			dug[0] = true;
		});
		helper.runAfterDelay(61, () -> {
			Vec3 below = crush.feet().add(0.0, -1.0, 0.0);
			int refusals = session.hullRefusals;
			move(player, below);
			// Posé par la physique vanilla sur le fond : à l'arrondi de la collision près, pas au bit près.
			helper.assertTrue(player.position().distanceTo(below) < 1.0E-5 && session.hullRefusals == refusals,
				"descente dans le trou refusée : " + player.position() + " au lieu de " + below + ", refus " + (session.hullRefusals - refusals));
			health[0] = player.getHealth();
			crushed[0] = session.hullCrushTicks;
		});
		helper.runAfterDelay(90, () -> {
			try {
				helper.assertValueEqual(session.hullCrushTicks, crushed[0], "écrasé après la libération");
				helper.assertTrue(player.getHealth() >= health[0], "dégâts après la libération : " + player.getHealth() + " < " + health[0]);
				helper.assertTrue(!HullPath.overlaps(crush.plate().getStorage(), crush.plate().getTransform(), player.getBoundingBox(), 0.0),
					"toujours dans la plaque");
			} finally {
				remove(helper, player);
				crush.plate().discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Écrasé, puis libéré par le meulage du bloc qui l'écrase : plus de dégâts. Avant, un client modifié essaie d'entrer dans la
	 * cabine (au-dessus de la plaque) : d'un bloc vers le haut, puis de deux (debout sur la plaque) ; refusés, il reste à sa place.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void crushedPlayerCannotStepIntoTheHull(GameTestHelper helper) {
		Crush crush = crush(helper, ShipAttachGameTests.survivalPlayer(helper));
		ServerPlayer player = crush.player();
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		float[] health = {0.0F};
		int[] crushed = {0};
		helper.onEachTick(() -> {
			landPlate(crush);
			acceptTeleport(player);
		});
		helper.runAfterDelay(60, () -> {
			helper.assertTrue(crush.plate().isParked() && session.hullCrushTicks > 0, "montage : jamais écrasé");
			int refusals = session.hullRefusals;
			helper.assertTrue(!move(player, crush.feet().add(0.0, 1.0, 0.0)), "monté d'un bloc dans la plaque");
			helper.assertTrue(!move(player, crush.feet().add(0.0, 2.0, 0.0)), "monté sur la plaque, dans la cabine");
			helper.assertTrue(!move(player, crush.feet().add(0.15, 0.0, 0.0)), "glissé sous la plaque");
			helper.assertValueEqual(session.hullRefusals, refusals + 3, "refus du garde");
			acceptTeleport(player);
			helper.assertTrue(player.position().equals(crush.feet()), "déplacé : " + player.position());
			// Meulé : le bloc de la plaque au-dessus du trou disparaît.
			crush.plate().setBlockState(new BlockPos(2, 0, 2), Blocks.AIR.defaultBlockState());
		});
		helper.runAfterDelay(62, () -> {
			health[0] = player.getHealth();
			crushed[0] = ServerShipAttachments.session(player).hullCrushTicks;
		});
		helper.runAfterDelay(90, () -> {
			try {
				helper.assertValueEqual(ServerShipAttachments.session(player).hullCrushTicks, crushed[0], "écrasé après le meulage");
				helper.assertTrue(player.getHealth() >= health[0], "dégâts après le meulage : " + player.getHealth() + " < " + health[0]);
			} finally {
				remove(helper, player);
				crush.plate().discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Coincé un seul tick (il monte à pied par le bas d'un vaisseau penché) : compté, sans dégâts. Coincé un tick sur deux, il n'est pas à
	 * l'abri pour autant : il suffoque. Le bloc de la plaque au-dessus du trou disparaît et revient.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 140)
	public void aSingleCrushTickIsSparedButNotEverySecondOne(GameTestHelper helper) {
		Crush crush = crush(helper, ShipAttachGameTests.survivalPlayer(helper));
		ServerPlayer player = crush.player();
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		BlockPos over = new BlockPos(2, 0, 2);
		int[] crushed = {0};
		helper.onEachTick(() -> {
			landPlate(crush);
			acceptTeleport(player);
			long tick = helper.getTick();
			if (tick == 40) {
				helper.assertTrue(crush.plate().isParked(), "montage : la plaque ne s'est pas posée");
				crush.plate().setAnchored(true);
				crush.plate().setBlockState(over, Blocks.AIR.defaultBlockState());
			} else if (tick == 60 || tick > 80 && tick <= 120) {
				crush.plate().setBlockState(over, tick % 2 == 0 ? TopologyTests.armor() : Blocks.AIR.defaultBlockState());
			} else if (tick == 61 || tick == 121) {
				crush.plate().setBlockState(over, Blocks.AIR.defaultBlockState());
			}
			if (tick == 58 || tick == 78) {
				player.setHealth(player.getMaxHealth());
				player.invulnerableTime = 0;
				crushed[0] = tick == 58 ? session.hullCrushTicks : crushed[0];
			}
		});
		helper.runAfterDelay(76, () -> {
			helper.assertValueEqual(session.hullCrushTicks - crushed[0], 1, "montage : ticks écrasé");
			helper.assertTrue(player.getHealth() >= player.getMaxHealth(), "blessé par un seul tick : " + player.getHealth());
		});
		helper.runAfterDelay(124, () -> {
			try {
				int ticks = session.hullCrushTicks - crushed[0] - 1;
				helper.assertTrue(ticks >= 15 && ticks <= 25, "montage : écrasé " + ticks + " ticks sur 40");
				helper.assertTrue(player.getHealth() < player.getMaxHealth(), "écrasé un tick sur deux (" + ticks + " ticks), jamais blessé");
			} finally {
				remove(helper, player);
				crush.plate().discard();
			}
			helper.succeed();
		});
	}

	/** Créatif : la même plaque se pose sur lui ; ni dégâts, ni écrasement compté. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void creativePlayerIsNeverCrushed(GameTestHelper helper) {
		Crush crush = crush(helper, ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 2, 3)));
		ServerPlayer player = crush.player();
		helper.onEachTick(() -> landPlate(crush));
		helper.runAfterDelay(60, () -> {
			try {
				helper.assertTrue(crush.plate().isParked(), "montage : la plaque ne s'est pas posée");
				helper.assertTrue(HullPath.overlaps(crush.plate().getStorage(), crush.plate().getTransform(), player.getBoundingBox(), 0.0),
					"montage : pas sous la plaque");
				helper.assertValueEqual(ServerShipAttachments.session(player).hullCrushTicks, 0, "écrasé en créatif");
				helper.assertTrue(player.getHealth() >= player.getMaxHealth(), "blessé en créatif");
			} finally {
				remove(helper, player);
				crush.plate().discard();
			}
			helper.succeed();
		});
	}

	/** Partie solo (règle {@code player_movement_check} fausse) : écrasé sous une plaque posée, il suffoque aussi. */
	@GameTest(environment = UNCHECKED, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void crushAlsoAppliesWithoutTheMovementCheck(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Crush crush = crush(helper, player);
		crush.plate().setVelocity(new Vector3d());
		crush.plate().setPose(new Vector3d(crush.plate().getTransform().position()).sub(0.0, 1.0, 0.0), crush.plate().getTransform().rotation());
		crush.plate().setParked(true);
		helper.runAfterDelay(30, () -> {
			try {
				helper.assertTrue(HullPath.overlaps(crush.plate().getStorage(), crush.plate().getTransform(), player.getBoundingBox(), 0.0),
					"montage : pas sous la plaque");
				helper.assertTrue(ServerShipAttachments.session(player).hullCrushTicks > 0, "jamais écrasé en solo");
				helper.assertTrue(player.getHealth() < player.getMaxHealth(), "aucun dégât en solo");
			} finally {
				remove(helper, player);
				crush.plate().discard();
			}
			helper.succeed();
		});
	}

	/**
	 * I-4 : plus de huit vaisseaux à portée. Une plaque qui accélère sans cesse ({@link #accelerate}) pousse deux clients honnêtes
	 * (vraie tête de lecture) ; huit blocs au repos au-dessus d'eux, diffusés par battements d'une seconde ; un neuvième, au repos,
	 * part au tick 40 (au-dessus d'eux, sans les atteindre). Vues de huit entrées au plus, les vaisseaux qui bougent d'abord ; l'un des
	 * clients voit une paire sur trois coupée (sa position au tick serveur suivant). Jamais corrigés ; des vues tronquées pour chacun.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void timelineClientAmongManyHullsIsNeverCorrected(GameTestHelper helper) {
		ShipEntity plate = plate(helper, new BlockPos(12, 2, 3), 9);
		List<ShipEntity> ships = new ArrayList<>(List.of(plate));
		for (int i = 0; i < 8; i++) {
			ships.add(block(helper, new BlockPos(2 + i, 7, 3 + (i % 2) * 7)));
		}
		ShipEntity departing = block(helper, new BlockPos(1, 6, 7));
		ships.add(departing);
		List<TimelineClientSim> sims = new ArrayList<>();
		int[][] delays = {{2}, {3, 1, 4}};
		Vec3[] inputs = {Vec3.ZERO, new Vec3(0.05, 0.0, 0.0)};
		for (int i = 0; i < delays.length; i++) {
			TimelineClientSim sim = new TimelineClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), ships, new int[ships.size()], delays[i],
				new int[0], i + 1, helper.absoluteVec(new Vec3(9.5, 3.0, 5.5 + 3.0 * i)));
			sim.heartbeats = true;
			sims.add(sim);
		}
		sims.get(1).splitEvery = 3;
		eachTick(helper, 20, 130, t -> {
			accelerate(plate, t);
			if (t == 40) {
				departing.setVelocity(new Vector3d(1.0, 0.0, 0.0));
			}
			for (int i = 0; i < sims.size(); i++) {
				sims.get(i).tick(inputs[i]);
			}
		}, () -> finish(helper, sims, "plus de huit vaisseaux", sim -> {
			helper.assertTrue(sim.truncatedViews > 0, "vue jamais tronquée");
			helper.assertValueEqual(sim.widestView, AttachSettings.hullViewMaxEntries, "entrées au plus");
		}, ships.toArray(new ShipEntity[0])));
	}

	/**
	 * I-4 : tick d'un vaisseau absent de la vue, tiré des seules entrées interpolées. Cabine à 5 m/s vers le joueur (proue à 0,1 bloc
	 * de lui à t − 3, dans lui à t) ; position jugée à t − 3 (cabine jugée là). La vue n'annonce que deux autres vaisseaux, loin de
	 * lui : B extrapolé jusqu'à t + 2, C interpolé à t − 3 ; la cabine en est absente. Son tick vaut celui de C : le pas immobile est
	 * accepté, sans poussée. Tiré du plus grand tick de la vue (B, ramené à maintenant), la proue le recouvrirait : refusé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 30)
	public void absentHullIsJudgedAtTheInterpolatedEntries(GameTestHelper helper) {
		ShipEntity cabin = cabin(helper, new BlockPos(1, 2, 5));
		cabin.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		ShipEntity b = block(helper, new BlockPos(2, 10, 1));
		ShipEntity c = block(helper, new BlockPos(10, 10, 1));
		b.setVelocity(new Vector3d(0.5, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(10, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				Vec3 feet = HonestClientSim.pose(cabin, now - 3).toWorld(new Vec3(6.4, 1.0, 2.5));
				place(player, feet, now - 3);
				helper.assertValueEqual(HullGuard.judgedShipTick(player, cabin.getId()), now - 3.0, "montage : cabine jugée à t − 3");
				helper.assertTrue(overlaps(cabin, cabin.getTransform(), player), "montage : pas dans la proue à la pose courante");
				HullGuard.onView(player, new ShipViewPayload(List.of(new ShipViewPayload.Entry(b.getId(), now + 2.0, 5.0, 0),
					new ShipViewPayload.Entry(c.getId(), now - 3.0))));
				helper.assertValueEqual(HullGuard.pendingViewExtrapolation(player, b.getId()), 5.0, "montage : entrée extrapolée gardée");
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				int refusals = session.hullRefusals;
				int pushes = session.hullPushes;
				helper.assertTrue(move(player, feet.add(0.0, 0.0, 0.01)), "pas immobile refusé : cabine absente jugée en avance");
				helper.assertValueEqual(session.hullRefusals, refusals, "refus du garde");
				helper.assertValueEqual(session.hullPushes, pushes, "poussées du garde");
				helper.assertValueEqual(HullGuard.judgedShipTick(player, cabin.getId()), now - 3.0, "tick de la cabine absente");
			} finally {
				remove(helper, player);
				cabin.discard();
				b.discard();
				c.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * I-2 : vues espacées de 1,5 tick. Une rangée de barreaux (2/16 de bloc d'épaisseur, nord-sud) avance à 14 m/s (0,7 bloc par
	 * tick) sur sept joueurs immobiles décalés de 0,2 bloc (toutes les phases) ; leurs clients modifiés annoncent des vues dont
	 * l'écart alterne 1,5 et 0,5 tick (retard de 2,5 à 3 ticks), et restent sur place. Un écart de 1,5 tick est rejoué tick par tick
	 * (au-delà de 1,1) : les barreaux les poussent devant eux, aucun n'est jamais derrière eux à la pose jugée. Rejoué d'un coup,
	 * l'écart de 1,05 bloc laisse les barreaux sauter par-dessus un joueur sur quatre environ (au-delà de 0,725 bloc par
	 * échantillon).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void spacedViewsDoNotLetThinBarsJumpOverAPlayer(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 2, 14), Blocks.IRON_BARS.defaultBlockState()
			.setValue(net.minecraft.world.level.block.IronBarsBlock.NORTH, true).setValue(net.minecraft.world.level.block.IronBarsBlock.SOUTH, true));
		ShipEntity bars = TopologyTests.spawn(helper, storage, new BlockPos(15, 2, 0));
		List<ServerPlayer> players = new ArrayList<>();
		List<Vec3> spots = new ArrayList<>();
		for (int i = 0; i < 7; i++) {
			players.add(ShipAttachGameTests.survivalPlayer(helper));
		}
		helper.runAfterDelay(2, () -> {
			long now = helper.getLevel().getGameTime();
			for (int i = 0; i < players.size(); i++) {
				Vec3 feet = helper.absoluteVec(new Vec3(9.0 + 0.2 * i, 2.0, 1.0 + 2.0 * i));
				spots.add(feet);
				place(players.get(i), feet, now - 3);
			}
			bars.setVelocity(new Vector3d(-14.0, 0.0, 0.0));
		});
		int[] passed = {0};
		// 16 ticks : les barreaux passent sur toutes les places (à la vue) sans atteindre le bord de la structure, où ils écraseraient
		// les joueurs qu'ils poussent à la pose courante.
		eachTick(helper, 3, 16, k -> {
			long now = helper.getLevel().getGameTime();
			// Écarts de vue alternés : 1,5 puis 0,5 tick.
			double view = now - 3.0 + (k % 2 == 1 ? 0.5 : 0.0);
			for (int i = 0; i < players.size(); i++) {
				ServerPlayer player = players.get(i);
				announce(player, bars, view);
				move(player, spots.get(i).add(0.0, 0.0, k % 2 == 0 ? 0.01 : 0.0));
				double judged = HullGuard.judgedPositionTick(player);
				if (!Double.isNaN(judged)) {
					Vec3 local = HonestClientSim.pose(bars, judged).toLocal(player.position());
					helper.assertTrue(local.x + 0.3 <= 7.0 / 16.0 + AttachSettings.contactSlack + 1.0E-6, "joueur " + i
						+ " dans les barreaux ou derrière eux à la pose jugée " + judged + " : x local " + local.x);
				}
			}
		}, () -> {
			try {
				// À la dernière vue, les barreaux ont dépassé toutes les places de départ : ils ont passé sur chaque joueur.
				ShipTransform last = HonestClientSim.pose(bars, helper.getLevel().getGameTime() - 3);
				for (Vec3 spot : spots) {
					if (last.toLocal(spot).x > 1.0) {
						passed[0]++;
					}
				}
				helper.assertValueEqual(passed[0], players.size(), "montage : barreaux pas encore passés sur toutes les places");
			} finally {
				remove(helper, players.toArray(new ServerPlayer[0]));
				bars.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * BL-2 : changement de branche balayé. Cabine à 10 m/s (+x) arrêtée net au tick S (dernière entrée en mouvement) ; joueur devant
	 * sa proue arrêtée, position jugée à S + 3 (historique). Un client modifié annonce la vue S + 4, extrapolée de 4 ticks depuis S,
	 * d'avant l'arrêt : la proue y est 2 blocs plus loin, au-delà de lui. Le saut d'une branche à l'autre au tick de départ (1,5 bloc)
	 * est balayé par des poses interpolées : la proue le pousse devant elle, et rester sur place (dans la cabine à cette pose) est
	 * refusé. Sans balayage, la proue (1 bloc, plus 0,6 de joueur) sauterait par-dessus lui : accepté dans la cabine.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 30)
	public void branchSwitchIsSwept(GameTestHelper helper) {
		ShipEntity cabin = cabin(helper, new BlockPos(1, 2, 5));
		cabin.setVelocity(new Vector3d(10.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		long[] stop = {0L};
		helper.runAfterDelay(5, () -> {
			cabin.setVelocity(new Vector3d());
			stop[0] = helper.getLevel().getGameTime();
		});
		helper.runAfterDelay(9, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				helper.assertValueEqual(now, stop[0] + 4, "montage : tick");
				Vec3 feet = cabin.getTransform().toWorld(new Vec3(6.4, 1.0, 2.5));
				place(player, feet, now - 1);
				HullGuard.onView(player, new ShipViewPayload(List.of(new ShipViewPayload.Entry(cabin.getId(), now, 4.0, 0))));
				helper.assertValueEqual(HullGuard.pendingViewExtrapolation(player, cabin.getId()), 4.0, "montage : vue extrapolée gardée");
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				int refusals = session.hullRefusals;
				helper.assertTrue(!move(player, feet.add(0.0, 0.0, 0.01)), "laissé dans la cabine après le changement de branche");
				helper.assertValueEqual(session.hullRefusals, refusals + 1, "refus du garde");
			} finally {
				remove(helper, player);
				cabin.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * M-1 : pas de correction en cascade. Immobile devant la proue d'une cabine à 5 m/s, sans paquet de position : la vue B déclenche
	 * le rejeu à l'arrêt de la vue A, qui le pousse et le corrige ; B, qui précède une position qu'il n'aura plus, est abandonnée. Il
	 * confirme, puis annonce C : rien n'est rejoué (aucune vue en attente), une seule poussée. Gardée, B serait rejouée à l'arrivée de
	 * C depuis la place corrigée : seconde poussée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 30)
	public void standstillCorrectionDropsTheNextView(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(1, 2, 5));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(10, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				Vec3 feet = HonestClientSim.pose(ship, now - 6).toWorld(new Vec3(6.35, 1.0, 2.5));
				place(player, feet, now - 6);
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				int pushes = session.hullPushes;
				announce(player, ship, now - 5);
				announce(player, ship, now - 4);
				helper.assertValueEqual(session.hullPushes, pushes + 1, "montage : rejeu à l'arrêt sans poussée");
				helper.assertValueEqual(HullGuard.pendingViewSize(player), 0, "vue gardée après la correction");
				acceptTeleport(player);
				announce(player, ship, now - 3);
				helper.assertValueEqual(session.hullPushes, pushes + 1, "correction en cascade");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Neuvième passage -------------------------------------------------------------------------

	/** Sol de pierre plat (y relatif 2, x de 0 à {@code maxX}, z de 0 à 6) ; renvoie la hauteur absolue de son dessus. */
	private static double flatGround(GameTestHelper helper, int maxX) {
		for (int x = 0; x <= maxX; x++) {
			for (int z = 0; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
			}
		}
		return helper.absoluteVec(new Vec3(0.0, 3.0, 0.0)).y;
	}

	/** Plaque de 5 × 1 × 5 (x relatif {@code x} à {@code x + 5}, z de 1 à 6), dessous 3 blocs au-dessus du sol plat, qui descend à 4 m/s. */
	private static ShipEntity fallingPlate(GameTestHelper helper, int x) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		ShipEntity plate = TopologyTests.spawn(helper, storage, new BlockPos(x, 6, 1));
		plate.setVelocity(new Vector3d(0.0, -4.0, 0.0));
		return plate;
	}

	/**
	 * Au tick où son dessous arriverait au sol {@code ground} : plaque posée, dessous à {@code ground + offset} (déplacement de moins
	 * de 0,2 bloc vers le bas, pas une téléportation), arrêtée et garée. Une fois.
	 */
	private static void land(ShipEntity plate, double ground, double offset) {
		if (plate.isParked()) {
			return;
		}
		double bottom = plate.getTransform().toWorld(Vec3.ZERO).y;
		if (bottom > ground + 0.2 + 1.0E-6) {
			return;
		}
		Vector3d position = new Vector3d(plate.getTransform().position()).add(0.0, ground + offset - bottom, 0.0);
		plate.setVelocity(new Vector3d());
		plate.setPose(position, plate.getTransform().rotation());
		plate.setParked(true);
	}

	/**
	 * BL-A (neuvième passage) : sol plat, une plaque se pose sur un joueur debout (muet ; il confirme les corrections), dessous à
	 * −{@link ContactSolver#SLOP} (enfoncée dans le sol comme par le solveur de contacts) ; une autre à fleur du sol sur un second.
	 * Arrivée par le haut, mémorisée : le haut traverserait la plaque (il serait dans la cabine, debout sur elle), le bas entre dans
	 * le sol, les côtés dépassent la poussée ; coincé, il reste à sa place, jamais dans le vaisseau, et suffoque. Un client modifié
	 * qui monte d'un bloc ou se pose sur la plaque est refusé. I-B : le premier creuse deux blocs sous ses pieds et descend (le côté
	 * opposé à l'arrivée) : accepté, libéré, plus de dégâts.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 140)
	public void landedHullOnFlatGroundKeepsThePlayerOutside(GameTestHelper helper) {
		double ground = flatGround(helper, 13);
		ShipEntity[] plates = {fallingPlate(helper, 0), fallingPlate(helper, 8)};
		double[] offsets = {-ContactSolver.SLOP, 0.0};
		ServerPlayer[] players = {ShipAttachGameTests.survivalPlayer(helper), ShipAttachGameTests.survivalPlayer(helper)};
		Vec3[] feet = {helper.absoluteVec(new Vec3(2.5, 3.0, 3.5)), helper.absoluteVec(new Vec3(10.5, 3.0, 3.5))};
		for (int i = 0; i < 2; i++) {
			players[i].snapTo(feet[i].x, feet[i].y, feet[i].z, 0.0F, 0.0F);
			acceptTeleport(players[i]);
		}
		boolean[] dug = {false};
		float[] health = {0.0F};
		int[] crushed = {0};
		helper.onEachTick(() -> {
			for (int i = 0; i < 2; i++) {
				land(plates[i], ground, offsets[i]);
				acceptTeleport(players[i]);
				if (i == 1 || !dug[0]) {
					helper.assertTrue(players[i].position().equals(feet[i]), "écrasé, déplacé (" + i + ") : " + players[i].position());
				}
			}
		});
		helper.runAfterDelay(60, () -> {
			for (int i = 0; i < 2; i++) {
				ServerPlayer player = players[i];
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertTrue(plates[i].isParked(), "montage : la plaque ne s'est pas posée (" + i + ")");
				helper.assertTrue(HullPath.overlaps(plates[i].getStorage(), plates[i].getTransform(), player.getBoundingBox(), 0.0),
					"montage : pas sous la plaque (" + i + ")");
				helper.assertTrue(session.hullCrushTicks > 0 && player.getHealth() < player.getMaxHealth(), "jamais écrasé (" + i + ")");
				helper.assertTrue(player.getLastDamageSource() != null && player.getLastDamageSource().is(DamageTypes.IN_WALL),
					"dégâts autres que la suffocation (" + i + ") : " + player.getLastDamageSource());
				int refusals = session.hullRefusals;
				helper.assertTrue(!move(player, feet[i].add(0.0, 1.0, 0.0)), "monté d'un bloc dans la plaque (" + i + ")");
				helper.assertTrue(!move(player, new Vec3(feet[i].x, ground + offsets[i] + 1.0, feet[i].z)), "posé sur la plaque (" + i + ")");
				helper.assertValueEqual(session.hullRefusals, refusals + 2, "refus du garde (" + i + ")");
				acceptTeleport(player);
			}
			// I-B : le premier creuse deux blocs sous ses pieds.
			helper.setBlock(new BlockPos(2, 2, 3), Blocks.AIR);
			helper.setBlock(new BlockPos(2, 1, 3), Blocks.AIR);
			dug[0] = true;
		});
		helper.runAfterDelay(61, () -> {
			ServerPlayer player = players[0];
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			Vec3 below = feet[0].add(0.0, -2.0, 0.0);
			int refusals = session.hullRefusals;
			move(player, below);
			helper.assertTrue(player.position().distanceTo(below) < 1.0E-5 && session.hullRefusals == refusals,
				"descente dans le trou refusée : " + player.position() + " au lieu de " + below + ", refus " + (session.hullRefusals - refusals));
			health[0] = player.getHealth();
			crushed[0] = session.hullCrushTicks;
		});
		helper.runAfterDelay(90, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(players[0]);
				helper.assertValueEqual(session.hullCrushTicks, crushed[0], "écrasé après la descente");
				helper.assertTrue(players[0].getHealth() >= health[0], "dégâts après la descente : " + players[0].getHealth() + " < " + health[0]);
				helper.assertTrue(ServerShipAttachments.session(players[1]).hullCrushTicks > crushed[0], "le second n'est plus écrasé");
			} finally {
				remove(helper, players);
				for (ShipEntity plate : plates) {
					plate.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * BL-A : élément mince contre un mur du monde. Une porte (3/16 de bloc) et une vitre avancent à 2 m/s et plaquent chacune un
	 * joueur (muet) contre un mur de pierre, puis s'arrêtent en le recouvrant de 0,15 à 0,25 bloc. Arrivée vers le mur : la sortie
	 * vers le mur y entre, celle à rebours traverserait l'élément (il serait derrière, côté vaisseau), les côtés et le haut le
	 * dépassent : coincé, il reste et suffoque ; un client modifié qui passe derrière l'élément est refusé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void thinElementAgainstAWallKeepsThePlayerOutside(GameTestHelper helper) {
		flatGround(helper, 8);
		BlockState glass = Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.EAST, true).setValue(IronBarsBlock.WEST, true);
		BlockState[][] elements = {
			{Blocks.OAK_DOOR.defaultBlockState(), Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER)},
			{glass, glass}};
		// Face avant (z local) de chaque élément : porte de 13/16 à 1, vitre de 7/16 à 9/16.
		double[] fronts = {1.0, 9.0 / 16.0};
		ShipEntity[] ships = new ShipEntity[2];
		ServerPlayer[] players = new ServerPlayer[2];
		Vec3[] feet = new Vec3[2];
		for (int i = 0; i < 2; i++) {
			int x = 2 + 4 * i;
			helper.setBlock(new BlockPos(x, 3, 5), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 4, 5), Blocks.STONE);
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, elements[i][0]);
			storage.setBlockState(new BlockPos(0, 1, 0), elements[i][1]);
			ships[i] = TopologyTests.spawn(helper, storage, new BlockPos(x, 3, 2));
			ships[i].setVelocity(new Vector3d(0.0, 0.0, 2.0));
			players[i] = ShipAttachGameTests.survivalPlayer(helper);
			// Boîte de z 4,4 à 5 : contre le mur.
			feet[i] = helper.absoluteVec(new Vec3(x + 0.5, 3.0, 4.7));
			players[i].snapTo(feet[i].x, feet[i].y, feet[i].z, 0.0F, 0.0F);
			acceptTeleport(players[i]);
		}
		double wall = helper.absoluteVec(new Vec3(0.0, 0.0, 5.0)).z;
		helper.onEachTick(() -> {
			for (int i = 0; i < 2; i++) {
				ShipEntity ship = ships[i];
				if (!ship.isParked() && ship.getTransform().toWorld(new Vec3(0.5, 1.0, fronts[i])).z >= wall - 0.6 + 0.15) {
					ship.setVelocity(new Vector3d());
					ship.setParked(true);
				}
				acceptTeleport(players[i]);
				helper.assertTrue(players[i].position().equals(feet[i]), "plaqué, déplacé (" + i + ") : " + players[i].position());
			}
		});
		helper.runAfterDelay(70, () -> {
			try {
				for (int i = 0; i < 2; i++) {
					ServerPlayer player = players[i];
					ServerShipAttachments.Session session = ServerShipAttachments.session(player);
					helper.assertTrue(ships[i].isParked(), "montage : l'élément ne s'est pas arrêté (" + i + ")");
					helper.assertTrue(HullPath.overlaps(ships[i].getStorage(), ships[i].getTransform(), player.getBoundingBox(), 0.0),
						"montage : l'élément ne le recouvre pas (" + i + ")");
					helper.assertTrue(session.hullCrushTicks > 0 && player.getHealth() < player.getMaxHealth(), "jamais écrasé (" + i + ")");
					int refusals = session.hullRefusals;
					helper.assertTrue(!move(player, feet[i].add(0.0, 0.0, -0.7)), "passé derrière l'élément (" + i + ")");
					helper.assertValueEqual(session.hullRefusals, refusals + 1, "refus du garde (" + i + ")");
				}
			} finally {
				remove(helper, players);
				for (ShipEntity ship : ships) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * BL-A : vaisseau apparu sur le joueur (imprimé, restauré). Une plaque apparaît sur la tête d'un joueur qui flotte (recouvrement
	 * de 0,5 bloc, rien sous lui) : sans mouvement, le vaisseau tout juste apparu le coince ; aucune sortie, aucun pas au travers de
	 * ses formes (vers le bas non plus : la règle statique le laisserait descendre), il suffoque. Encore coincé passé
	 * {@link AttachSettings#hullAppearTicks} ticks (mémoire gardée).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void appearedHullPinsThePlayer(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 feet = helper.absoluteVec(new Vec3(2.5, 3.7, 2.5));
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		acceptTeleport(player);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		ShipEntity[] plate = {null};
		helper.runAfterDelay(2, () -> plate[0] = TopologyTests.spawn(helper, storage, new BlockPos(0, 5, 0)));
		helper.onEachTick(() -> {
			acceptTeleport(player);
			helper.assertTrue(player.position().equals(feet), "coincé, déplacé : " + player.position());
		});
		helper.runAfterDelay(50, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertTrue(HullPath.overlaps(plate[0].getStorage(), plate[0].getTransform(), player.getBoundingBox(), 0.0),
					"montage : pas sous la plaque");
				helper.assertTrue(session.hullCrushTicks > 30, "écrasé " + session.hullCrushTicks + " ticks");
				helper.assertTrue(player.getHealth() < player.getMaxHealth(), "aucun dégât");
				int refusals = session.hullRefusals;
				helper.assertTrue(!move(player, feet.add(0.0, -0.6, 0.0)), "descendu hors du vaisseau apparu");
				helper.assertTrue(!move(player, feet.add(0.0, 1.3, 0.0)), "monté sur le vaisseau apparu");
				helper.assertValueEqual(session.hullRefusals, refusals + 2, "refus du garde");
			} finally {
				remove(helper, player);
				if (plate[0] != null) {
					plate[0].discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * I-D (neuvième passage) : une plaque se pose sur un joueur assis dans un chariot, sur le sol plat. La monture sort par la règle
	 * de l'écrasement (arrivée par le haut : ni dessus, ni au travers) ; coincée, elle reste, et son cavalier suffoque. Jamais posée
	 * sur la plaque.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void mountedPlayerIsCrushedWithItsMount(GameTestHelper helper) {
		double ground = flatGround(helper, 6);
		ShipEntity plate = fallingPlate(helper, 0);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Minecart cart = EntityTypes.MINECART.create(helper.getLevel(), EntitySpawnReason.TRIGGERED);
		helper.assertTrue(cart != null, "chariot");
		Vec3 at = helper.absoluteVec(new Vec3(2.5, 3.0, 3.5));
		cart.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		helper.getLevel().addFreshEntity(cart);
		player.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		helper.assertTrue(player.startRiding(cart, true, false), "joueur assis");
		helper.onEachTick(() -> {
			land(plate, ground, -ContactSolver.SLOP);
			acceptTeleport(player);
			helper.assertTrue(cart.getY() < ground + 0.5, "chariot soulevé : " + cart.position());
		});
		helper.runAfterDelay(70, () -> {
			try {
				helper.assertTrue(plate.isParked(), "montage : la plaque ne s'est pas posée");
				helper.assertTrue(player.isPassenger(), "montage : descendu du chariot");
				helper.assertTrue(HullPath.overlaps(plate.getStorage(), plate.getTransform(), cart.getBoundingBox(), 0.0), "montage : chariot dégagé");
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertTrue(session.hullCrushTicks > 0 && player.getHealth() < player.getMaxHealth(), "cavalier jamais écrasé");
			} finally {
				player.stopRiding();
				remove(helper, player);
				cart.discard();
				plate.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * I-D : seule la monture est coincée. Un anneau de 3 × 1 × 3 (case du milieu vide) se pose sur un bateau, cavalier au milieu :
	 * le bateau (1,375 de large) recoupe l'anneau, le cavalier (0,6) passe par le trou sans le toucher. Le bateau reste sous l'anneau
	 * (arrivée par le haut, sorties de côté au-delà de la poussée), et son cavalier suffoque par lui ({@code mountPinned}).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void riderOfAPinnedMountIsCrushed(GameTestHelper helper) {
		double ground = flatGround(helper, 6);
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 3; x++) {
			for (int z = 0; z < 3; z++) {
				if (x != 1 || z != 1) {
					storage.setBlockState(new BlockPos(x, 0, z), TopologyTests.armor());
				}
			}
		}
		ShipEntity ring = TopologyTests.spawn(helper, storage, new BlockPos(1, 6, 2));
		ring.setVelocity(new Vector3d(0.0, -4.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Boat boat = EntityTypes.OAK_BOAT.create(helper.getLevel(), EntitySpawnReason.TRIGGERED);
		helper.assertTrue(boat != null, "bateau");
		Vec3 at = helper.absoluteVec(new Vec3(2.5, 3.0, 3.5));
		boat.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		helper.getLevel().addFreshEntity(boat);
		player.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		helper.assertTrue(player.startRiding(boat, true, false), "joueur assis");
		helper.onEachTick(() -> {
			land(ring, ground, -ContactSolver.SLOP);
			acceptTeleport(player);
			helper.assertTrue(boat.getY() < ground + 0.5, "bateau soulevé : " + boat.position());
		});
		helper.runAfterDelay(70, () -> {
			try {
				helper.assertTrue(ring.isParked(), "montage : l'anneau ne s'est pas posé");
				helper.assertTrue(player.isPassenger(), "montage : descendu du bateau");
				helper.assertTrue(HullPath.overlaps(ring.getStorage(), ring.getTransform(), boat.getBoundingBox(), 0.0), "montage : bateau dégagé");
				helper.assertTrue(!HullPath.overlaps(ring.getStorage(), ring.getTransform(), player.getBoundingBox(), 0.0),
					"montage : le cavalier touche l'anneau");
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertTrue(session.hullCrushTicks > 0 && player.getHealth() < player.getMaxHealth(), "cavalier jamais écrasé");
			} finally {
				player.stopRiding();
				remove(helper, player);
				boat.discard();
				ring.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Point mineur (neuvième passage) : une porte qui se ferme sur un joueur debout dans l'embrasure (vaisseau au repos, plus vieux que
	 * {@link AttachSettings#hullAppearTicks}), dans deux embrasures : formes changées sans mouvement, règle vanilla, une sortie existe.
	 * Le premier fait aussitôt un pas hors de la porte : accepté, sans refus. Le second, muet, reste : jamais écrasé (sorti par le
	 * serveur ou laissé, sans dégâts).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void doorClosingInTheDoorwayIsNotACrush(GameTestHelper helper) {
		flatGround(helper, 8);
		BlockState lower = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, true);
		BlockState upper = lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
		ShipEntity[] ships = new ShipEntity[2];
		ServerPlayer[] players = new ServerPlayer[2];
		Vec3[] feet = new Vec3[2];
		for (int i = 0; i < 2; i++) {
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, lower);
			storage.setBlockState(new BlockPos(0, 1, 0), upper);
			ships[i] = TopologyTests.spawn(helper, storage, new BlockPos(2 + 4 * i, 3, 2));
			ships[i].setParked(true);
			players[i] = ShipAttachGameTests.survivalPlayer(helper);
			// Boîte de z local 0,3 à 0,9 : la porte fermée (13/16 à 1) la recouvre de 0,0875.
			feet[i] = ships[i].getTransform().toWorld(new Vec3(0.5, 0.0, 0.6));
			players[i].snapTo(feet[i].x, feet[i].y, feet[i].z, 0.0F, 0.0F);
			acceptTeleport(players[i]);
		}
		helper.onEachTick(() -> acceptTeleport(players[1]));
		helper.runAfterDelay(30, () -> {
			for (int i = 0; i < 2; i++) {
				ShipEntity ship = ships[i];
				helper.assertTrue(!HullPath.overlaps(ship.getStorage(), ship.getTransform(), players[i].getBoundingBox(), 0.0),
					"montage : porte ouverte sur lui (" + i + ")");
				ship.setBlockState(BlockPos.ZERO, lower.setValue(DoorBlock.OPEN, false));
				ship.setBlockState(new BlockPos(0, 1, 0), upper.setValue(DoorBlock.OPEN, false));
				helper.assertTrue(HullPath.overlaps(ship.getStorage(), ship.getTransform(), players[i].getBoundingBox(), 0.0),
					"montage : porte fermée hors de lui (" + i + ")");
			}
			helper.assertTrue(move(players[0], feet[0].add(0.0, 0.0, -0.15)), "pas hors de la porte refusé");
		});
		helper.runAfterDelay(50, () -> {
			try {
				for (int i = 0; i < 2; i++) {
					ServerShipAttachments.Session session = ServerShipAttachments.session(players[i]);
					helper.assertValueEqual(session.hullCrushTicks, 0, "écrasé par la porte (" + i + ")");
					helper.assertTrue(players[i].getHealth() >= players[i].getMaxHealth(), "blessé par la porte (" + i + ")");
					helper.assertValueEqual(session.hullRefusals, 0, "refus du garde (" + i + ")");
				}
			} finally {
				remove(helper, players);
				for (ShipEntity ship : ships) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * Point mineur (neuvième passage) : changement de branche de plus de 40 pas. Une cabine monte à 100 m/s pendant 5 ticks, puis
	 * s'arrête ; 4 ticks plus tard, la vue extrapolée de la pose d'avant l'arrêt la met 15 blocs plus haut au tick jugé (50 pas de
	 * 0,3). Perdue (BL-B) : jamais tenue pour libre ni balayée à pas étirés ; à la pose courante, le joueur, debout dans la cabine, est
	 * sorti de son emprise, et son paquet refusé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 30)
	public void longBranchSwitchIsLost(GameTestHelper helper) {
		ShipEntity cabin = cabin(helper, new BlockPos(1, 2, 5));
		cabin.setVelocity(new Vector3d(0.0, 100.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		long[] stop = {0L};
		helper.runAfterDelay(5, () -> {
			cabin.setVelocity(new Vector3d());
			stop[0] = helper.getLevel().getGameTime();
		});
		helper.runAfterDelay(9, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				helper.assertValueEqual(now, stop[0] + 4, "montage : tick");
				Vec3 feet = cabin.getTransform().toWorld(new Vec3(3.0, 1.0, 2.5));
				place(player, feet, now - 1);
				HullGuard.onView(player, new ShipViewPayload(List.of(new ShipViewPayload.Entry(cabin.getId(), now, 4.0, 0))));
				helper.assertValueEqual(HullGuard.pendingViewExtrapolation(player, cabin.getId()), 4.0, "montage : vue extrapolée gardée");
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				int refusals = session.hullRefusals;
				long lost = HullGuard.lostShips();
				helper.assertTrue(!move(player, feet.add(0.0, 0.0, 0.01)), "accepté après un changement de branche perdu");
				helper.assertValueEqual(HullGuard.lostShips(), lost + 1, "vaisseau perdu");
				helper.assertValueEqual(session.hullRefusals, refusals + 1, "refus du garde");
				AABB bounds = AttachFrames.localBounds(cabin);
				helper.assertTrue(bounds != null && !cabin.getTransform().toLocalAabb(player.getBoundingBox()).intersects(bounds),
					"dans l'emprise de la cabine : " + cabin.getTransform().toLocal(player.position()));
			} finally {
				remove(helper, player);
				cabin.discard();
			}
			helper.succeed();
		});
	}

	/** Phase de fin de tick de niveau entre la physique des vaisseaux et la phase par défaut (fin de tick des joueurs). */
	private static final Identifier BEFORE_PLAYER_END_TICK = Identifier.fromNamespaceAndPath("spacecraft-test", "hull_before_player_end_tick");
	private static final List<Consumer<ServerLevel>> beforePlayerEndTick = new CopyOnWriteArrayList<>();
	private static boolean beforePlayerEndTickRegistered;

	/**
	 * Exécute {@code action} à chaque tick de niveau, après la physique des vaisseaux et avant la fin de tick des joueurs
	 * ({@code ServerShipAttachments.endLevelTick}), jusqu'à son retrait : comme des paquets traités entre le remplissage du seau d'un
	 * tick et la fin de ce tick (le seau se remplit aussi au temps écoulé).
	 */
	private static Runnable eachTickBeforePlayerEndTick(ServerLevel level, Runnable action) {
		synchronized (beforePlayerEndTick) {
			if (!beforePlayerEndTickRegistered) {
				beforePlayerEndTickRegistered = true;
				ServerTickEvents.END_LEVEL_TICK.addPhaseOrdering(ShipPhysicsWorld.PHYSICS_PHASE, BEFORE_PLAYER_END_TICK);
				ServerTickEvents.END_LEVEL_TICK.addPhaseOrdering(BEFORE_PLAYER_END_TICK, Event.DEFAULT_PHASE);
				ServerTickEvents.END_LEVEL_TICK.register(BEFORE_PLAYER_END_TICK, ticking -> beforePlayerEndTick.forEach(each -> each.accept(ticking)));
			}
		}
		Consumer<ServerLevel> scoped = ticking -> {
			if (ticking == level) {
				action.run();
			}
		};
		beforePlayerEndTick.add(scoped);
		return () -> beforePlayerEndTick.remove(scoped);
	}

	/**
	 * BL-B (neuvième passage) : un client modifié vide son seau de jugements à chaque tick juste avant la fin de tick (40 pas de
	 * côté, chaque correction confirmée aussitôt, sans vue), deux blocs devant la proue d'une cabine à 4 m/s : le seau est vide bien
	 * avant que la proue l'atteigne. La fin de tick, travail du serveur, n'est pas payée par son seau : la proue le pousse quand même
	 * à sa pose de fin de tick (sans cela, elle passerait sur lui et le laisserait dans la cabine).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void drainedBucketStillPushesAtTheEndOfTheTick(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(0, 2, 5));
		ship.setVelocity(new Vector3d(4.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(2, () -> {
			Vec3 start = ship.getTransform().toWorld(new Vec3(8.5, 1.0, 2.5));
			player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
		});
		long[] samples = {HullGuard.serverSamples()};
		int[] drained = {-1};
		boolean[] flooding = {false};
		Runnable stop = eachTickBeforePlayerEndTick(helper.getLevel(), () -> {
			if (!flooding[0] || player.isRemoved()) {
				return;
			}
			for (int k = 0; k < 40; k++) {
				move(player, player.position().add(0.0, 0.0, k % 2 == 0 ? 0.05 : -0.05));
			}
		});
		eachTick(helper, 3, 40, i -> {
			flooding[0] = true;
			acceptTeleport(player);
			if (i == 12) {
				// Seau vidé depuis plusieurs ticks ; la proue n'a pas encore atteint le joueur à la pose de fin de tick.
				drained[0] = ServerShipAttachments.session(player).hullPushes;
			}
		}, () -> {
			try {
				flooding[0] = false;
				long now = helper.getLevel().getGameTime();
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertTrue(session.hullRefusals > 100, "montage : seau jamais vide (" + session.hullRefusals + " refus)");
				helper.assertTrue(session.hullPushes - drained[0] >= 5, "poussées en fin de tick, seau vide : " + (session.hullPushes - drained[0]));
				helper.assertTrue(HullGuard.serverSamples() > samples[0], "aucun travail du serveur");
				ShipTransform pose = HonestClientSim.pose(ship, now - ShipBlocksAround.lagTicks(player.connection.latency()) - AttachSettings.poseLagMargin);
				helper.assertTrue(pose.toLocal(player.position()).x >= 6.3 - AttachSettings.contactSlack, "pas devant la proue : "
					+ pose.toLocal(player.position()));
			} finally {
				stop.run();
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * BL-B : pose jugée perdue, joueur dans l'emprise. Debout dans une cabine qui avance à 1 m/s, non attaché, jugé ; une correction
	 * attend sa confirmation. La cabine se gare 90 ticks (pose jugée plus vieille que l'historique), puis repart ; il confirme et fait
	 * un pas : refusé, la cabine perdue n'est pas tenue pour libre ; à la pose courante, il est sorti de son emprise (par le côté
	 * ouvert, le plus court).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 140)
	public void lostShipMovesThePlayerOutOfItsFootprint(GameTestHelper helper) {
		ShipEntity cabin = cabin(helper, new BlockPos(1, 2, 5));
		cabin.setVelocity(new Vector3d(1.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(4, () -> {
			long now = helper.getLevel().getGameTime();
			Vec3 feet = cabin.getTransform().toWorld(new Vec3(3.0, 1.0, 2.5));
			player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
			announce(player, cabin, now - 3);
			helper.assertTrue(move(player, feet.add(0.0, 0.0, 0.01)), "position de départ refusée");
			helper.assertTrue(!Double.isNaN(HullGuard.judgedShipTick(player, cabin.getId())), "montage : cabine jamais jugée");
			Vec3 at = player.position();
			player.connection.teleport(at.x, at.y, at.z, 0.0F, 0.0F);
			cabin.setVelocity(new Vector3d());
			cabin.setParked(true);
		});
		helper.runAfterDelay(100, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				double tick = HullGuard.judgedShipTick(player, cabin.getId());
				helper.assertTrue(!Double.isNaN(tick) && tick < now - AttachSettings.poseHistoryTicks, "montage : pose jugée encore dans l'historique");
				cabin.setParked(false);
				cabin.setVelocity(new Vector3d(1.0, 0.0, 0.0));
				acceptTeleport(player);
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				int refusals = session.hullRefusals;
				long lost = HullGuard.lostShips();
				helper.assertTrue(!move(player, player.position().add(0.0, 0.0, 0.01)), "pas accepté depuis une pose jugée perdue");
				helper.assertTrue(HullGuard.lostShips() > lost, "cabine jamais perdue");
				helper.assertValueEqual(session.hullRefusals, refusals + 1, "refus du garde");
				AABB bounds = AttachFrames.localBounds(cabin);
				helper.assertTrue(bounds != null && !cabin.getTransform().toLocalAabb(player.getBoundingBox()).intersects(bounds),
					"dans l'emprise de la cabine : " + cabin.getTransform().toLocal(player.position()));
			} finally {
				remove(helper, player);
				cabin.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * I-A (neuvième passage) : confirmation en retard. Muet devant la proue d'une cabine à 3 m/s, le client confirme chaque
	 * téléportation deux ticks après l'avoir vue partir (aller-retour). Pendant l'attente, le serveur le pousse encore (rejeu jusqu'à
	 * la pose courante) en déplaçant la cible, sans nouvel identifiant : la confirmation est acceptée, jamais plus de trois ticks
	 * d'attente d'affilée ; à la pose jugée, jamais dans la proue. Avec un identifiant par poussée, il confirmerait toujours un
	 * identifiant périmé : en attente tant que la coque le pousse.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void delayedConfirmationIsAcceptedWhilePushed(GameTestHelper helper) {
		ShipEntity ship = cabin(helper, new BlockPos(0, 2, 5));
		ship.setVelocity(new Vector3d(3.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerGamePacketListenerImplAccessor connection = (ServerGamePacketListenerImplAccessor) player.connection;
		helper.runAfterDelay(1, () -> {
			Vec3 start = ship.getTransform().toWorld(new Vec3(6.35, 1.0, 2.5));
			player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
		});
		int[] seen = {ServerShipAttachments.session(player).teleports};
		long[] sent = {Long.MIN_VALUE / 2};
		int[] accepted = {0};
		int[] streak = {0};
		int[] longest = {0};
		eachTick(helper, 2, 46, i -> {
			long now = helper.getLevel().getGameTime();
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			if (session.teleports != seen[0]) {
				seen[0] = session.teleports;
				sent[0] = now;
			}
			if (connection.spacecraft$awaitingPosition() != null && now - sent[0] >= 2) {
				player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(seen[0]));
				if (connection.spacecraft$awaitingPosition() == null) {
					accepted[0]++;
				}
			}
			streak[0] = connection.spacecraft$awaitingPosition() != null ? streak[0] + 1 : 0;
			longest[0] = Math.max(longest[0], streak[0]);
			double judged = HullGuard.judgedPositionTick(player);
			if (!Double.isNaN(judged)) {
				ShipTransform pose = HonestClientSim.pose(ship, judged);
				helper.assertTrue(!overlaps(ship, pose, player), "dans la proue à la pose jugée " + judged + " : " + pose.toLocal(player.position()));
			}
		}, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				SpaceCraft.LOGGER.info("[HullGuard] confirmation en retard : {} poussées, {} téléportations, {} confirmations acceptées, "
					+ "attente la plus longue {} ticks", session.hullPushes, session.teleports, accepted[0], longest[0]);
				helper.assertTrue(session.hullPushes >= 3, "trop peu poussé : " + session.hullPushes);
				helper.assertTrue(accepted[0] >= 2, "confirmations acceptées : " + accepted[0]);
				helper.assertTrue(longest[0] <= 3, "attente de " + longest[0] + " ticks d'affilée");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Paroi de 1 × 3 × 3 (x local 0 à 1), lancée à {@code speed} m/s selon x, en (x, 3, 1) relatif. */
	private static ShipEntity wall(GameTestHelper helper, int x, double speed) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 2, 2), TopologyTests.armor());
		ShipEntity wall = TopologyTests.spawn(helper, storage, new BlockPos(x, 3, 1));
		wall.setVelocity(new Vector3d(speed, 0.0, 0.0));
		return wall;
	}

	/**
	 * I-C (neuvième passage) : coincé entre deux vaisseaux, l'un tout juste arrêté. Une paroi A pousse le joueur à 2 m/s vers une
	 * paroi B qui avance vers lui à 2 m/s ; B s'arrête quand l'écart entre elles (poses courantes) passe sous 0,45 bloc, A sous 0,3
	 * (vrai écrasement). Le client honnête (vue à t − 3) voit B à sa pose vue, encore en mouvement, obstacle de la sortie de A ; le
	 * serveur aussi (B, candidat du jugement, à sa pose d'arrivée ; à l'horloge du client pour l'écrasement). Jamais refusé ni
	 * corrigé ; écrasé seulement après que le client s'est trouvé coincé (à la pose courante de B, plus proche, le serveur l'écraserait
	 * plus tôt).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void honestPlayerPinnedBetweenClosingHullsIsNeverRefused(GameTestHelper helper) {
		pinnedBetweenTwoHulls(helper, "coincé entre deux coques qui se rapprochent", 9, -2.0, false);
	}

	/**
	 * I-C (neuvième passage) : comme {@link #honestPlayerPinnedBetweenClosingHullsIsNeverRefused}, B s'éloignant plus lentement que
	 * A (1 m/s) ; B s'arrête au tick où l'écart entre elles, aux poses que voit le client (t − 3), passe sous la largeur du joueur
	 * (il est coincé chez lui). À la pose courante de B, plus loin, le serveur pousserait le joueur que son client voit coincé. A le
	 * pousse contre B à un millionième près : ce recouvrement, qui ne vient pas du mouvement de B, ne le fait jamais sortir de
	 * l'autre côté de B en la suivant ({@link HullPath#arrivedBy}).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void honestPlayerPinnedBetweenTwoHullsIsNeverRefused(GameTestHelper helper) {
		pinnedBetweenTwoHulls(helper, "coincé entre deux coques", 6, 1.0, true);
	}

	/**
	 * Paroi A (x 3, 2 m/s) et paroi B (x {@code bX}, {@code bSpeed}) ; B s'arrête quand l'écart vu par le client passe sous la largeur
	 * du joueur ({@code seenGap}) ou l'écart courant sous 0,45 bloc, A quand l'écart courant passe sous 0,3. Client honnête à t − 3.
	 */
	private static void pinnedBetweenTwoHulls(GameTestHelper helper, String label, int bX, double bSpeed, boolean seenGap) {
		ShipEntity a = wall(helper, 3, 2.0);
		ShipEntity b = wall(helper, bX, bSpeed);
		HonestClientSim sim = new HonestClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(a, b), 3.0, new int[0],
			helper.absoluteVec(new Vec3(4.9, 3.5, 2.5)));
		long[] firstCrush = {Long.MAX_VALUE};
		eachTick(helper, 1, 60, t -> {
			long now = helper.getLevel().getGameTime();
			if (ServerShipAttachments.session(sim.player).hullCrushTicks > 0) {
				firstCrush[0] = Math.min(firstCrush[0], now);
			}
			double gap = b.getTransform().toWorld(Vec3.ZERO).x - a.getTransform().toWorld(new Vec3(1.0, 0.0, 0.0)).x;
			double seen = HonestClientSim.pose(b, now - 3.0).toWorld(Vec3.ZERO).x
				- HonestClientSim.pose(a, now - 3.0).toWorld(new Vec3(1.0, 0.0, 0.0)).x;
			if (!b.isParked() && (seenGap ? seen < sim.player.getBbWidth() + 1.0E-6 : gap < 0.45)) {
				b.setVelocity(new Vector3d());
				b.setParked(true);
			}
			if (!a.isParked() && gap < 0.3) {
				a.setVelocity(new Vector3d());
				a.setParked(true);
			}
			sim.tick(Vec3.ZERO);
		}, () -> {
			try {
				sim.flush();
				SpaceCraft.LOGGER.info("[HullGuard] {} ; coincé chez le client au tick {}, écrasé au serveur au tick {}",
					sim.summary(label), sim.firstPinned, firstCrush[0]);
				helper.assertTrue(a.isParked() && b.isParked(), "montage : A ou B ne s'est pas arrêtée");
				sim.assertNeverRefused(label);
				helper.assertTrue(sim.pushes >= 5, "trop peu poussé par A : " + sim.pushes);
				helper.assertTrue(firstCrush[0] != Long.MAX_VALUE, "jamais écrasé entre les deux");
				helper.assertTrue(firstCrush[0] > sim.firstPinned, "écrasé au tick " + firstCrush[0] + ", avant que le client soit coincé ("
					+ sim.firstPinned + ")");
			} finally {
				remove(helper, sim.player);
				a.discard();
				b.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Point mineur (neuvième passage) : détachement placé à un tick d'avant la première entrée d'un vaisseau apparu depuis (pose du
	 * détachement à t − 10, paroi apparue à t − 4, qui avance près du joueur) : sa pose jugée part de sa première entrée, elle n'est
	 * pas perdue (aucun vaisseau perdu) ; le pas suivant est jugé et accepté.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void seedBeforeAYoungShipStartsFromItsFirstEntry(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 feet = helper.absoluteVec(new Vec3(2.5, 3.0, 2.5));
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		acceptTeleport(player);
		ShipEntity[] plate = {null};
		helper.runAfterDelay(6, () -> {
			ShipBlockStorage storage = new ShipBlockStorage();
			TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 2, 2), TopologyTests.armor());
			plate[0] = TopologyTests.spawn(helper, storage, new BlockPos(4, 3, 1));
			plate[0].setVelocity(new Vector3d(0.0, 0.0, 1.0));
		});
		helper.runAfterDelay(10, () -> {
			try {
				long now = helper.getLevel().getGameTime();
				ShipEntity ship = plate[0];
				double first = ship.poseHistory().oldest().tick();
				helper.assertTrue(first > now - 10, "montage : première entrée " + first + " avant la pose du détachement");
				long lost = HullGuard.lostShips();
				HullGuard.seed(player, null, now - 10);
				helper.assertValueEqual(HullGuard.judgedShipTick(player, ship.getId()), first, "pose jugée de la paroi");
				announce(player, ship, now - 2);
				helper.assertTrue(move(player, feet.add(0.0, 0.0, 0.01)), "pas refusé");
				helper.assertValueEqual(HullGuard.lostShips(), lost, "paroi perdue");
			} finally {
				remove(helper, player);
				if (plate[0] != null) {
					plate[0].discard();
				}
			}
			helper.succeed();
		});
	}

	// --- Dixième passage --------------------------------------------------------------------------

	/**
	 * Reconnexion : le joueur part (départ vanilla : événement de départ, sauvegarde) et un nouveau joueur du même identifiant arrive
	 * aux pieds {@code feet}.
	 */
	private static ServerPlayer reconnect(GameTestHelper helper, ServerPlayer player, Vec3 feet) {
		UUID id = player.getUUID();
		remove(helper, player);
		ServerPlayer back = ShipAttachGameTests.survivalPlayer(helper, id);
		back.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		acceptTeleport(back);
		return back;
	}

	/** Coincé : écrasé depuis {@code health} (suffocation), ni monté d'un bloc dans la coque, ni posé à {@code top}. */
	private static void assertPinned(GameTestHelper helper, ServerPlayer player, Vec3 feet, double top, float health, String label) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		helper.assertTrue(session.hullCrushTicks > 0 && player.getHealth() < health, "jamais écrasé (" + label + ")");
		helper.assertTrue(player.getLastDamageSource() != null && player.getLastDamageSource().is(DamageTypes.IN_WALL),
			"dégâts autres que la suffocation (" + label + ") : " + player.getLastDamageSource());
		int refusals = session.hullRefusals;
		helper.assertTrue(!move(player, feet.add(0.0, 1.0, 0.0)), "monté d'un bloc dans la coque (" + label + ")");
		helper.assertTrue(!move(player, new Vec3(feet.x, top, feet.z)), "posé sur la coque (" + label + ")");
		helper.assertValueEqual(session.hullRefusals, refusals + 2, "refus du garde (" + label + ")");
		acceptTeleport(player);
	}

	/**
	 * B-1 (dixième passage) : sol plat, une plaque se pose sur un joueur (muet) et reste garée, une autre se pose sur un second et
	 * reste éveillée (ni garée ni endormie). Les deux se reconnectent : coincés comme avant (mémoire rendue), ils restent, suffoquent,
	 * et ne montent ni dans la plaque ni dessus. Un troisième, qui n'a jamais rien vu, se connecte sous la plaque garée : sans mémoire,
	 * coincé aussi (arrivée inconnue : dans le doute, coincé).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void reconnectedUnderALandedPlateStaysPinned(GameTestHelper helper) {
		double ground = flatGround(helper, 13);
		ShipEntity[] plates = {fallingPlate(helper, 0), fallingPlate(helper, 8)};
		ServerPlayer[] players = {ShipAttachGameTests.survivalPlayer(helper), ShipAttachGameTests.survivalPlayer(helper), null};
		Vec3[] feet = {helper.absoluteVec(new Vec3(2.5, 3.0, 3.5)), helper.absoluteVec(new Vec3(10.5, 3.0, 3.5)),
			helper.absoluteVec(new Vec3(1.0, 3.0, 5.0))};
		for (int i = 0; i < 2; i++) {
			players[i].snapTo(feet[i].x, feet[i].y, feet[i].z, 0.0F, 0.0F);
			acceptTeleport(players[i]);
		}
		boolean[] settled = {false};
		helper.onEachTick(() -> {
			land(plates[0], ground, -ContactSolver.SLOP);
			ShipEntity awake = plates[1];
			double bottom = awake.getTransform().toWorld(Vec3.ZERO).y;
			if (!settled[0] && bottom <= ground + 0.2 + 1.0E-6) {
				awake.setVelocity(new Vector3d());
				awake.setPose(new Vector3d(awake.getTransform().position()).add(0.0, ground - ContactSolver.SLOP - bottom, 0.0),
					awake.getTransform().rotation());
				settled[0] = true;
			} else if (settled[0]) {
				awake.wakeUp();
				awake.setVelocity(new Vector3d());
			}
			for (int i = 0; i < 3; i++) {
				if (players[i] != null) {
					acceptTeleport(players[i]);
					helper.assertTrue(players[i].position().equals(feet[i]), "coincé, déplacé (" + i + ") : " + players[i].position());
				}
			}
		});
		float[] health = new float[3];
		helper.runAfterDelay(50, () -> {
			helper.assertTrue(plates[0].isParked() && settled[0] && !plates[1].isParked() && !plates[1].isAsleep(),
				"montage : plaques posées, la seconde éveillée");
			helper.assertTrue(plates[0].tickCount > AttachSettings.hullAppearTicks, "montage : plaque trop jeune");
			for (int i = 0; i < 2; i++) {
				helper.assertTrue(HullPath.overlaps(plates[i].getStorage(), plates[i].getTransform(), players[i].getBoundingBox(), 0.0),
					"montage : pas sous la plaque (" + i + ")");
				helper.assertTrue(ServerShipAttachments.session(players[i]).hullCrushTicks > 0, "jamais écrasé avant de partir (" + i + ")");
				players[i] = reconnect(helper, players[i], feet[i]);
			}
			players[2] = ShipAttachGameTests.survivalPlayer(helper);
			players[2].snapTo(feet[2].x, feet[2].y, feet[2].z, 0.0F, 0.0F);
			acceptTeleport(players[2]);
			for (int i = 0; i < 3; i++) {
				health[i] = players[i].getHealth();
			}
		});
		helper.runAfterDelay(80, () -> {
			try {
				for (int i = 0; i < 3; i++) {
					assertPinned(helper, players[i], feet[i], ground - ContactSolver.SLOP + 1.0, health[i], "joueur " + i);
				}
			} finally {
				remove(helper, players);
				for (ShipEntity plate : plates) {
					plate.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * B-1 (dixième passage) : premier contact sous le jeu. Une plaque qui descend sur un joueur (muet) s'arrête trois ticks en le
	 * recouvrant de 0,0005 bloc (moins que {@link AttachSettings#contactSlack} : rien à pousser, mais la boîte n'est plus libre), puis
	 * reprend sa descente et se pose dans le sol (−{@link ContactSolver#SLOP}). La mémoire, tenue tant que la boîte n'est pas libre au
	 * critère du rejeu, dit l'arrivée par le haut : il reste dessous, suffoque, et ne monte ni dans la plaque ni dessus.
	 * <p>
	 * Et une paroi qui avance à 1 m/s vers un second joueur (muet) s'arrête trois ticks en le recouvrant de 0,0005 bloc, puis repart à
	 * 0,5 m/s. Arrivée retenue pendant l'arrêt : il est poussé, jamais écrasé ni blessé (mémoire oubliée sous le jeu, le recouvrement
	 * serait au départ suivant d'arrivée inconnue, la paroi le recouvrant déjà un tick avant : coincé, écrasé).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void contactWithinTheSlackKeepsItsArrival(GameTestHelper helper) {
		double ground = flatGround(helper, 13);
		ShipEntity plate = fallingPlate(helper, 0);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 feet = helper.absoluteVec(new Vec3(2.5, 3.0, 3.5));
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		acceptTeleport(player);
		double head = feet.y + player.getBbHeight();
		// Paroi de 1 × 3 × 3 (x relatif 8 à 9), à un bloc de la boîte du second joueur (x de 10 à 10,6).
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 2, 2), TopologyTests.armor());
		ShipEntity wall = TopologyTests.spawn(helper, storage, new BlockPos(8, 3, 2));
		wall.setParked(true);
		ServerPlayer pushed = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 start = helper.absoluteVec(new Vec3(10.3, 3.0, 3.5));
		pushed.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
		acceptTeleport(pushed);
		int[] phase = {0, 0};
		helper.onEachTick(() -> {
			double bottom = plate.getTransform().toWorld(Vec3.ZERO).y;
			if (phase[0] == 0 && bottom <= head + 0.2 + 1.0E-6) {
				plate.setVelocity(new Vector3d());
				plate.setPose(new Vector3d(plate.getTransform().position()).add(0.0, head - 0.0005 - bottom, 0.0), plate.getTransform().rotation());
				phase[0] = 1;
			} else if (phase[0] >= 1 && phase[0] < 4) {
				phase[0]++;
			} else if (phase[0] == 4) {
				plate.setVelocity(new Vector3d(0.0, -4.0, 0.0));
				phase[0] = 5;
			} else if (phase[0] == 5) {
				land(plate, ground, -ContactSolver.SLOP);
			}
			acceptTeleport(player);
			helper.assertTrue(player.position().equals(feet), "écrasé, déplacé : " + player.position());
			acceptTeleport(pushed);
			double face = wall.getTransform().toWorld(new Vec3(1.0, 0.0, 0.0)).x;
			double side = pushed.getBoundingBox().minX;
			if (phase[1] == 0) {
				wall.setParked(false);
				wall.setVelocity(new Vector3d(1.0, 0.0, 0.0));
				phase[1] = 1;
			} else if (phase[1] == 1 && face >= side - 0.05 - 1.0E-6) {
				// Contact sous le jeu, trois ticks d'arrêt (paroi éveillée).
				wall.setVelocity(new Vector3d());
				wall.setPose(new Vector3d(wall.getTransform().position()).add(side + 0.0005 - face, 0.0, 0.0), wall.getTransform().rotation());
				phase[1] = 2;
			} else if (phase[1] >= 2 && phase[1] < 5) {
				wall.wakeUp();
				phase[1]++;
			} else if (phase[1] == 5) {
				wall.setVelocity(new Vector3d(0.5, 0.0, 0.0));
				phase[1] = 6;
			}
		});
		helper.runAfterDelay(90, () -> {
			try {
				helper.assertTrue(plate.isParked() && phase[0] == 5, "montage : la plaque ne s'est pas posée");
				helper.assertTrue(HullPath.overlaps(plate.getStorage(), plate.getTransform(), player.getBoundingBox(), 0.0), "montage : pas sous la plaque");
				assertPinned(helper, player, feet, ground - ContactSolver.SLOP + 1.0, player.getMaxHealth(), "plaque");
				ServerShipAttachments.Session session = ServerShipAttachments.session(pushed);
				helper.assertTrue(phase[1] == 6, "montage : la paroi ne s'est pas arrêtée contre lui");
				helper.assertTrue(pushed.getX() > start.x + 0.3, "jamais poussé : " + pushed.position());
				helper.assertValueEqual(session.hullCrushTicks, 0, "poussé par la paroi lente, écrasé");
				helper.assertTrue(pushed.getHealth() >= pushed.getMaxHealth(), "blessé par la paroi lente");
			} finally {
				remove(helper, player, pushed);
				plate.discard();
				wall.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * B-1 (dixième passage) : une porte avance contre un mur du monde et y plaque un joueur (muet), puis s'arrête ; le joueur se
	 * reconnecte (mémoire rendue). Une seconde plaque un autre joueur, remplacé ensuite par un joueur qui n'a jamais rien vu (mémoire
	 * perdue). Les deux restent devant la porte, suffoquent, et ne passent pas derrière.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void doorAgainstAWallKeepsThePlayerInFrontWithoutMemory(GameTestHelper helper) {
		flatGround(helper, 8);
		BlockState lower = Blocks.OAK_DOOR.defaultBlockState();
		ShipEntity[] ships = new ShipEntity[2];
		ServerPlayer[] players = new ServerPlayer[2];
		Vec3[] feet = new Vec3[2];
		for (int i = 0; i < 2; i++) {
			int x = 2 + 4 * i;
			helper.setBlock(new BlockPos(x, 3, 5), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 4, 5), Blocks.STONE);
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, lower);
			storage.setBlockState(new BlockPos(0, 1, 0), lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
			ships[i] = TopologyTests.spawn(helper, storage, new BlockPos(x, 3, 2));
			ships[i].setVelocity(new Vector3d(0.0, 0.0, 2.0));
			players[i] = ShipAttachGameTests.survivalPlayer(helper);
			feet[i] = helper.absoluteVec(new Vec3(x + 0.5, 3.0, 4.7));
			players[i].snapTo(feet[i].x, feet[i].y, feet[i].z, 0.0F, 0.0F);
			acceptTeleport(players[i]);
		}
		double wall = helper.absoluteVec(new Vec3(0.0, 0.0, 5.0)).z;
		helper.onEachTick(() -> {
			for (int i = 0; i < 2; i++) {
				ShipEntity ship = ships[i];
				if (!ship.isParked() && ship.getTransform().toWorld(new Vec3(0.5, 1.0, 1.0)).z >= wall - 0.6 + 0.15) {
					ship.setVelocity(new Vector3d());
					ship.setParked(true);
				}
				acceptTeleport(players[i]);
				helper.assertTrue(players[i].position().equals(feet[i]), "plaqué, déplacé (" + i + ") : " + players[i].position());
			}
		});
		float[] health = new float[2];
		helper.runAfterDelay(40, () -> {
			for (int i = 0; i < 2; i++) {
				helper.assertTrue(ships[i].isParked(), "montage : la porte ne s'est pas arrêtée (" + i + ")");
				helper.assertTrue(HullPath.overlaps(ships[i].getStorage(), ships[i].getTransform(), players[i].getBoundingBox(), 0.0),
					"montage : la porte ne le recouvre pas (" + i + ")");
			}
			players[0] = reconnect(helper, players[0], feet[0]);
			remove(helper, players[1]);
			players[1] = ShipAttachGameTests.survivalPlayer(helper);
			players[1].snapTo(feet[1].x, feet[1].y, feet[1].z, 0.0F, 0.0F);
			acceptTeleport(players[1]);
			for (int i = 0; i < 2; i++) {
				health[i] = players[i].getHealth();
			}
		});
		helper.runAfterDelay(70, () -> {
			try {
				for (int i = 0; i < 2; i++) {
					ServerShipAttachments.Session session = ServerShipAttachments.session(players[i]);
					helper.assertTrue(session.hullCrushTicks > 0 && players[i].getHealth() < health[i], "jamais écrasé (" + i + ")");
					int refusals = session.hullRefusals;
					helper.assertTrue(!move(players[i], feet[i].add(0.0, 0.0, -0.7)), "passé derrière la porte (" + i + ")");
					helper.assertValueEqual(session.hullRefusals, refusals + 1, "refus du garde (" + i + ")");
				}
			} finally {
				remove(helper, players);
				for (ShipEntity ship : ships) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * B-1 et M-5 (dixième passage) : une porte se ferme sur un joueur debout dans l'embrasure, dans trois embrasures : formes changées
	 * (preuve : la case de la porte a grandi), règle vanilla, même sur un vaisseau en mouvement. Deux vaisseaux montent à 0,2 m/s :
	 * le premier joueur fait aussitôt un pas hors de la porte, accepté ; le second, muet, est sorti par le serveur ou laissé, jamais
	 * écrasé. Le troisième vaisseau est ancré (une porte qui change réveillerait un vaisseau garé, et le serveur sortirait le joueur) :
	 * son joueur, muet, reste dans la porte, se reconnecte 50 ticks plus tard (preuve passée :
	 * la mémoire rendue la porte) puis fait le même pas : accepté. Aucun refus, aucun dégât.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void doorClosingOnAMovingShipIsNotACrush(GameTestHelper helper) {
		flatGround(helper, 12);
		BlockState lower = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, true);
		BlockState upper = lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
		ShipEntity[] ships = new ShipEntity[3];
		ServerPlayer[] players = new ServerPlayer[3];
		Vec3[] feet = new Vec3[3];
		for (int i = 0; i < 3; i++) {
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, lower);
			storage.setBlockState(new BlockPos(0, 1, 0), upper);
			ships[i] = TopologyTests.spawn(helper, storage, new BlockPos(2 + 4 * i, 3, 2));
			players[i] = ShipAttachGameTests.survivalPlayer(helper);
			feet[i] = ships[i].getTransform().toWorld(new Vec3(0.5, 0.0, 0.6));
			players[i].snapTo(feet[i].x, feet[i].y, feet[i].z, 0.0F, 0.0F);
			acceptTeleport(players[i]);
			if (i < 2) {
				ships[i].setVelocity(new Vector3d(0.0, 0.2, 0.0));
			} else {
				ships[i].setAnchored(true);
			}
		}
		helper.onEachTick(() -> {
			for (int i = 1; i < 3; i++) {
				acceptTeleport(players[i]);
			}
		});
		float[] health = {0.0F};
		helper.runAfterDelay(20, () -> {
			for (int i = 0; i < 3; i++) {
				ShipEntity ship = ships[i];
				helper.assertTrue(HullGuard.moving(players[i], ship) == i < 2, "montage : vaisseau arrêté ou en mouvement (" + i + ")");
				helper.assertTrue(!HullPath.overlaps(ship.getStorage(), ship.getTransform(), players[i].getBoundingBox(), 0.0),
					"montage : porte ouverte sur lui (" + i + ")");
				ship.setBlockState(BlockPos.ZERO, lower.setValue(DoorBlock.OPEN, false));
				ship.setBlockState(new BlockPos(0, 1, 0), upper.setValue(DoorBlock.OPEN, false));
				helper.assertTrue(HullPath.overlaps(ship.getStorage(), ship.getTransform(), players[i].getBoundingBox(), 0.0),
					"montage : porte fermée hors de lui (" + i + ")");
			}
			helper.assertTrue(move(players[0], feet[0].add(0.0, 0.0, -0.15)), "pas hors de la porte refusé");
		});
		helper.runAfterDelay(70, () -> {
			helper.assertTrue(players[2].position().equals(feet[2]), "montage : le troisième a bougé : " + players[2].position());
			helper.assertTrue(HullPath.overlaps(ships[2].getStorage(), ships[2].getTransform(), players[2].getBoundingBox(), 0.0),
				"montage : la porte ne le recouvre plus");
			helper.assertValueEqual(ServerShipAttachments.session(players[2]).hullCrushTicks, 0, "écrasé avant de partir");
			players[2] = reconnect(helper, players[2], feet[2]);
			health[0] = players[2].getHealth();
		});
		helper.runAfterDelay(76, () ->
			helper.assertTrue(move(players[2], feet[2].add(0.0, 0.0, -0.15)), "pas hors de la porte refusé après la reconnexion"));
		helper.runAfterDelay(85, () -> {
			try {
				for (int i = 0; i < 3; i++) {
					ServerShipAttachments.Session session = ServerShipAttachments.session(players[i]);
					helper.assertValueEqual(session.hullCrushTicks, 0, "écrasé par la porte (" + i + ")");
					helper.assertTrue(players[i].getHealth() >= (i == 2 ? health[0] : players[i].getMaxHealth()), "blessé par la porte (" + i + ")");
					helper.assertValueEqual(session.hullRefusals, 0, "refus du garde (" + i + ")");
				}
			} finally {
				remove(helper, players);
				for (ShipEntity ship : ships) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * I-1 (dixième passage) : un joueur coincé sous une plaque posée (muet) revendique la plaque, pieds sur son dessus, à la pose
	 * courante. Le chemin local part de la position écrasée : ce qu'elle recoupe est jugé selon la mémoire (arrivée par le haut : à
	 * rebours refusé), pas ignoré. Refusée : il reste dessous, non attaché.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void crushedPlayerCannotClaimThroughTheFloor(GameTestHelper helper) {
		double ground = flatGround(helper, 6);
		ShipEntity plate = fallingPlate(helper, 0);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 feet = helper.absoluteVec(new Vec3(2.5, 3.0, 3.5));
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		acceptTeleport(player);
		helper.onEachTick(() -> {
			land(plate, ground, -ContactSolver.SLOP);
			acceptTeleport(player);
		});
		helper.runAfterDelay(60, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertTrue(plate.isParked(), "montage : la plaque ne s'est pas posée");
				helper.assertTrue(HullPath.overlaps(plate.getStorage(), plate.getTransform(), player.getBoundingBox(), 0.0), "montage : pas sous la plaque");
				helper.assertTrue(session.hullCrushTicks > 0, "montage : jamais écrasé");
				Vec3 local = plate.getTransform().toLocal(feet);
				int rejected = session.rejectedClaims;
				claim(player, plate, helper.getLevel().getGameTime(), new Vec3(local.x, 1.0, local.z));
				helper.assertTrue(!ShipAttachable.isAttached(player), "revendiqué au travers de la plaque");
				helper.assertValueEqual(session.rejectedClaims, rejected + 1, "revendications refusées");
				acceptTeleport(player);
				helper.assertTrue(player.position().equals(feet), "déplacé : " + player.position());
			} finally {
				remove(helper, player);
				plate.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Paquet de véhicule (client modifié ou honnête) : la monture du joueur aux pieds {@code to} ; vrai s'il est accepté au bit près.
	 * L'état du contrôle des véhicules que le tick de la connexion poserait (les joueurs fictifs n'en ont pas) part de la monture.
	 */
	private static boolean moveVehicle(ServerPlayer player, Vec3 to) {
		acceptTeleport(player);
		Entity vehicle = player.getRootVehicle();
		VehicleListenerAccessor listener = (VehicleListenerAccessor) player.connection;
		listener.spacecrafttest$setLastVehicle(vehicle);
		listener.spacecrafttest$setVehicleFirstGoodX(vehicle.getX());
		listener.spacecrafttest$setVehicleFirstGoodY(vehicle.getY());
		listener.spacecrafttest$setVehicleFirstGoodZ(vehicle.getZ());
		listener.spacecrafttest$setVehicleLastGoodX(vehicle.getX());
		listener.spacecrafttest$setVehicleLastGoodY(vehicle.getY());
		listener.spacecrafttest$setVehicleLastGoodZ(vehicle.getZ());
		player.connection.handleMoveVehicle(new ServerboundMoveVehiclePacket(to, vehicle.getYRot(), vehicle.getXRot(), false));
		return vehicle.position().equals(to);
	}

	/** Bateau posé aux pieds {@code at}, le joueur {@code player} assis dedans. */
	private static Boat boat(GameTestHelper helper, ServerPlayer player, Vec3 at) {
		Boat boat = EntityTypes.OAK_BOAT.create(helper.getLevel(), EntitySpawnReason.TRIGGERED);
		helper.assertTrue(boat != null, "bateau");
		boat.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		helper.getLevel().addFreshEntity(boat);
		player.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		helper.assertTrue(player.startRiding(boat, true, false), "joueur assis");
		return boat;
	}

	/**
	 * I-2 (dixième passage) : une plaque se pose sur un bateau, sur le sol plat ; coincé, il reste. Son cavalier (client modifié)
	 * le fait sauter au travers de la plaque, puis le pose dessus : refusé deux fois, le bateau reste dessous. Un second bateau, loin
	 * de toute coque, avance d'un demi-bloc : accepté (le paquet de véhicule passe). Le premier cavalier descend : la place de vanilla
	 * est dans la plaque, il reste à celle du bateau, coincé (la mémoire du bateau devient la sienne), et suffoque.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void pinnedMountCannotJumpThroughTheHull(GameTestHelper helper) {
		double ground = flatGround(helper, 13);
		ShipEntity plate = fallingPlate(helper, 0);
		ServerPlayer[] players = {ShipAttachGameTests.survivalPlayer(helper), ShipAttachGameTests.survivalPlayer(helper)};
		Boat[] boats = {boat(helper, players[0], helper.absoluteVec(new Vec3(2.5, 3.0, 3.5))),
			boat(helper, players[1], helper.absoluteVec(new Vec3(10.5, 3.0, 3.5)))};
		helper.onEachTick(() -> {
			land(plate, ground, -ContactSolver.SLOP);
			for (ServerPlayer player : players) {
				acceptTeleport(player);
			}
		});
		float[] health = {0.0F};
		helper.runAfterDelay(60, () -> {
			ServerPlayer player = players[0];
			Boat boat = boats[0];
			helper.assertTrue(plate.isParked(), "montage : la plaque ne s'est pas posée");
			helper.assertTrue(player.isPassenger() && players[1].isPassenger(), "montage : descendus des bateaux");
			helper.assertTrue(HullPath.overlaps(plate.getStorage(), plate.getTransform(), boat.getBoundingBox(), 0.0), "montage : bateau dégagé");
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			int refusals = session.hullRefusals;
			Vec3 at = boat.position();
			helper.assertTrue(!moveVehicle(player, at.add(0.0, 1.25, 0.0)), "bateau sauté au travers de la plaque");
			helper.assertTrue(!moveVehicle(player, new Vec3(at.x, ground - ContactSolver.SLOP + 1.0, at.z)), "bateau posé sur la plaque");
			helper.assertTrue(boat.position().equals(at), "bateau déplacé : " + boat.position());
			helper.assertValueEqual(session.hullRefusals, refusals + 2, "refus du garde");
			Vec3 free = boats[1].position().add(0.5, 0.0, 0.0);
			helper.assertTrue(moveVehicle(players[1], free), "bateau libre refusé : " + boats[1].position());
			helper.assertTrue(inAnyHull(helper, player, boat.getDismountLocationForPassenger(player)), "montage : descente de vanilla hors de la plaque");
			player.stopRiding();
			acceptTeleport(player);
			helper.assertTrue(!player.isPassenger(), "montage : toujours assis");
			helper.assertTrue(player.position().equals(at), "descendu ailleurs qu'à la place du bateau : " + player.position() + " au lieu de " + at);
			health[0] = player.getHealth();
		});
		helper.runAfterDelay(80, () -> {
			try {
				ServerPlayer player = players[0];
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertTrue(player.position().equals(boats[0].position()), "coincé, déplacé : " + player.position());
				helper.assertTrue(player.getHealth() < health[0], "jamais écrasé après la descente");
				int refusals = session.hullRefusals;
				helper.assertTrue(!move(player, player.position().add(0.0, 1.0, 0.0)), "monté dans la plaque après la descente");
				helper.assertValueEqual(session.hullRefusals, refusals + 1, "refus du garde");
			} finally {
				for (ServerPlayer player : players) {
					player.stopRiding();
				}
				remove(helper, players);
				for (Boat boat : boats) {
					boat.discard();
				}
				plate.discard();
			}
			helper.succeed();
		});
	}

	/** Les pieds {@code feet} mettent-ils la boîte du joueur dans les blocs d'un vaisseau, à sa pose courante ? */
	private static boolean inAnyHull(GameTestHelper helper, ServerPlayer player, Vec3 feet) {
		AABB box = AttachFrames.box(player.getBbWidth(), player.getBbHeight(), feet);
		for (ShipEntity ship : ShipManager.get(helper.getLevel()).intersecting(box)) {
			if (HullPath.overlaps(ship.getStorage(), ship.getTransform(), box, 0.0)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * I-2 (dixième passage) : un joueur descend d'un bateau posé contre la paroi d'un vaisseau garé. La place de vanilla (à 1,27 bloc
	 * devant lui) est dans la paroi : il reste à la place du bateau, libre, jamais dans la coque.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void dismountAgainstAShipWallStaysOutside(GameTestHelper helper) {
		flatGround(helper, 8);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 1, 0), TopologyTests.armor());
		ShipEntity wall = TopologyTests.spawn(helper, storage, new BlockPos(1, 3, 5));
		wall.setParked(true);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Boat boat = boat(helper, player, helper.absoluteVec(new Vec3(2.5, 3.0, 3.5)));
		helper.onEachTick(() -> acceptTeleport(player));
		helper.runAfterDelay(10, () -> {
			try {
				helper.assertTrue(!HullPath.overlaps(wall.getStorage(), wall.getTransform(), boat.getBoundingBox(), 0.0), "montage : bateau dans la paroi");
				helper.assertTrue(inAnyHull(helper, player, boat.getDismountLocationForPassenger(player)), "montage : descente de vanilla hors de la paroi");
				Vec3 at = boat.position();
				player.stopRiding();
				acceptTeleport(player);
				helper.assertTrue(!player.isPassenger(), "montage : toujours assis");
				helper.assertTrue(!inAnyHull(helper, player, player.position()), "descendu dans la paroi : " + player.position());
				helper.assertTrue(player.position().equals(at), "descendu ailleurs qu'à la place du bateau : " + player.position() + " au lieu de " + at);
			} finally {
				player.stopRiding();
				remove(helper, player);
				boat.discard();
				wall.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * M-1 (dixième passage) : rejeu à l'arrêt déclenché par le client. Huit blocs vibrent de part et d'autre d'un client modifié
	 * (20 m/s, sens inversé à chaque tick) ; il ne bouge pas et annonce une vue par tick de tous les blocs, tantôt extrapolée (t + 5),
	 * tantôt au plus loin en arrière (t − 12, relevée par le plancher) : chaque arrêt balaie des changements de branche, plusieurs
	 * échantillons par coque. Au-delà du premier échantillon de chaque coque, le rejeu est payé par son seau : il baisse. Un client
	 * honnête immobile à côté, une vue par tick un tick en arrière (un échantillon par coque), ne paie rien.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void clientTriggeredStandstillIsPaidByTheBucket(GameTestHelper helper) {
		List<ShipEntity> blocks = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			for (int z : new int[] {5, 9}) {
				ShipBlockStorage storage = new ShipBlockStorage();
				storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
				blocks.add(TopologyTests.spawn(helper, storage, new BlockPos(1 + 2 * i, 3, z)));
			}
		}
		ServerPlayer[] players = {ShipAttachGameTests.survivalPlayer(helper), ShipAttachGameTests.survivalPlayer(helper)};
		Vec3[] feet = {helper.absoluteVec(new Vec3(5.5, 3.5, 7.5)), helper.absoluteVec(new Vec3(7.5, 3.5, 7.5))};
		for (int i = 0; i < 2; i++) {
			players[i].snapTo(feet[i].x, feet[i].y, feet[i].z, 0.0F, 0.0F);
			acceptTeleport(players[i]);
		}
		double[] lowest = {Double.MAX_VALUE, Double.MAX_VALUE};
		eachTick(helper, 2, 40, t -> {
			long now = helper.getLevel().getGameTime();
			for (int i = 0; i < 2; i++) {
				acceptTeleport(players[i]);
			}
			List<ShipViewPayload.Entry> hostile = new ArrayList<>();
			List<ShipViewPayload.Entry> honest = new ArrayList<>();
			for (ShipEntity ship : blocks) {
				ship.setVelocity(new Vector3d(t % 2 == 0 ? 20.0 : -20.0, 0.0, 0.0));
				hostile.add(new ShipViewPayload.Entry(ship.getId(), t % 2 == 0 ? now + 5.0 : now - 12.0));
				honest.add(new ShipViewPayload.Entry(ship.getId(), now - 1.0));
			}
			HullGuard.onView(players[0], new ShipViewPayload(hostile));
			HullGuard.onView(players[1], new ShipViewPayload(honest));
			if (t >= 5) {
				for (int i = 0; i < 2; i++) {
					lowest[i] = Math.min(lowest[i], HullGuard.judgementTokens(players[i]));
				}
			}
		}, () -> {
			try {
				helper.assertTrue(lowest[0] < AttachSettings.hullJudgementsCapacity - 1.0, "arrêts du client modifié jamais payés : " + lowest[0]);
				helper.assertTrue(lowest[1] >= AttachSettings.hullJudgementsCapacity - 1.0E-9, "arrêts honnêtes payés : " + lowest[1]);
			} finally {
				remove(helper, players);
				for (ShipEntity ship : blocks) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * Dixième passage : un nouveau venu n'est jamais rejoué d'avant son arrivée ({@code HullView#since}). Une paroi d'un bloc avance à
	 * 8 m/s ; un joueur arrive (nouveau) 0,4 bloc derrière elle, là où elle passait deux ticks plus tôt, et fait aussitôt un pas en
	 * arrière (client honnête : rien ne l'a poussé). Rejoué depuis le repli du garde (t − maxPoseLag), la paroi passait sur lui et le
	 * poussait devant elle : pas refusé, joueur corrigé. Accepté ; ensuite muet, il n'est ni poussé ni corrigé pendant 30 ticks.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void newcomerIsNeverReplayedBeforeItArrived(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 2, 2), TopologyTests.armor());
		ShipEntity wall = TopologyTests.spawn(helper, storage, new BlockPos(1, 3, 2));
		wall.setVelocity(new Vector3d(8.0, 0.0, 0.0));
		ServerPlayer[] player = {null};
		Vec3[] feet = {null};
		helper.runAfterDelay(8, () -> {
			double back = wall.getTransform().toWorld(Vec3.ZERO).x;
			Vec3 at = helper.absoluteVec(new Vec3(0.0, 4.0, 3.5));
			feet[0] = new Vec3(back - 0.7, at.y, at.z);
			player[0] = ShipAttachGameTests.survivalPlayer(helper);
			player[0].snapTo(feet[0].x, feet[0].y, feet[0].z, 0.0F, 0.0F);
			acceptTeleport(player[0]);
		});
		helper.runAfterDelay(9, () -> {
			Vec3 back = feet[0].add(-0.05, 0.0, 0.0);
			helper.assertTrue(move(player[0], back), "pas du nouveau venu refusé : " + player[0].position());
			feet[0] = back;
		});
		eachTick(helper, 10, 30, t -> {
			acceptTeleport(player[0]);
			helper.assertTrue(player[0].position().equals(feet[0]), "nouveau venu déplacé : " + player[0].position() + " au lieu de " + feet[0]);
		}, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player[0]);
				helper.assertValueEqual(session.hullPushes, 0, "poussées du serveur");
				helper.assertValueEqual(session.hullRefusals, 0, "refus du garde");
				helper.assertValueEqual(session.hullCrushTicks, 0, "écrasé");
			} finally {
				remove(helper, player[0]);
				wall.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Dixième passage : vingt clients honnêtes (vue à t − 3) arrivent un par tick à côté de dix plaques qui oscillent à 2 m/s (sens
	 * inversé toutes les dix ticks : toutes les phases de l'oscillation), de 0 à 1,2 bloc de leur face, et avancent vers elle de
	 * 0,03 bloc par tick pendant 12 ticks. Comme la tête de lecture, le client ne voit aucune pose d'avant son arrivée (là où la
	 * plaque le recouvrait peut-être) : jamais corrigés, ni refus, ni poussée du serveur, ni écrasés.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 90)
	public void honestNewcomersBesideOscillatingPlatesAreNeverCorrected(GameTestHelper helper) {
		List<ShipEntity> plates = new ArrayList<>();
		for (int row = 0; row < 5; row++) {
			for (int column = 0; column < 2; column++) {
				ShipBlockStorage storage = new ShipBlockStorage();
				TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 2, 2), TopologyTests.armor());
				plates.add(TopologyTests.spawn(helper, storage, new BlockPos(3 + 8 * column, 2, 3 * row)));
			}
		}
		Runnable oscillate = () -> {
			long tick = helper.getLevel().getGameTime();
			if (tick % 10 == 0) {
				for (ShipEntity plate : plates) {
					plate.setVelocity(new Vector3d((tick / 10) % 2 == 0 ? 2.0 : -2.0, 0.0, 0.0));
				}
			}
		};
		double[] offsets = {0.0, 0.02, 0.05, 0.1, 0.15, 0.2, 0.3, 0.5, 0.8, 1.2};
		HonestClientSim[] sims = new HonestClientSim[20];
		eachTick(helper, 1, 75, t -> {
			oscillate.run();
			for (int k = 0; k < sims.length; k++) {
				int i = k % 10;
				int start = 30 + k;
				if (t == start) {
					// Une plaque par client et par vague, à côté de sa face, à la pose de l'arrivée.
					ShipEntity plate = plates.get(i);
					double face = plate.getTransform().toWorld(new Vec3(1.0, 0.0, 0.0)).x;
					Vec3 lane = helper.absoluteVec(new Vec3(0.0, 2.6, 3 * (i / 2) + 1.5));
					sims[k] = new HonestClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(plate), 3.0, new int[0],
						new Vec3(face + 0.3 + offsets[(i + 3 * (k / 10)) % 10], lane.y, lane.z));
				} else if (t > start && t <= start + 12) {
					sims[k].tick(new Vec3(-0.03, 0.0, 0.0));
				} else if (t == start + 13) {
					sims[k].flush();
					sims[k].assertNeverCorrected("nouveau venu " + k + " (arrivé au tick " + (helper.getLevel().getGameTime() - 13) + ")");
					remove(helper, sims[k].player);
				}
			}
		}, () -> {
			plates.forEach(ShipEntity::discard);
			helper.succeed();
		});
	}

	// --- Onzième passage --------------------------------------------------------------------------

	/** Trappe de chêne, moitié {@code half}, tournée vers {@code facing}, ouverte ou non. */
	private static BlockState trapdoor(Half half, Direction facing, boolean open) {
		return Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.HALF, half).setValue(TrapDoorBlock.FACING, facing)
			.setValue(TrapDoorBlock.OPEN, open);
	}

	/**
	 * B-10.1 (onzième passage) : preuve fabriquée sous une plaque qui se pose. Une trappe de chêne décorative pend sous la plaque
	 * (moitié haute, à fleur du dessous), au-dessus d'un joueur muet ; ouverte, elle se ferme cinq ticks avant le contact (sa forme
	 * grandit : la preuve est là). Elle touche la tête d'abord, seule (case levée, règle vanilla), puis le plancher arrive : arrivée
	 * observée par le haut (la preuve ne lève que les formes de la case changée). Posée : il reste dessous, jamais monté dans la
	 * plaque ni dessus, coincé, et suffoque.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void decorativeTrapdoorUnderALandingPlateIsNoProof(GameTestHelper helper) {
		double ground = flatGround(helper, 6);
		BlockPos cell = new BlockPos(2, -1, 2);
		BlockState open = trapdoor(Half.TOP, Direction.NORTH, true);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		storage.setBlockState(cell, open);
		ShipEntity plate = TopologyTests.spawn(helper, storage, new BlockPos(0, 6, 1));
		// Dessous à 6,1 : la trappe seule recoupe la tête un tick (0,0875 bloc), le plancher la recoupe au suivant (0,1).
		plate.setPose(new Vector3d(plate.getTransform().position()).add(0.0, 0.1, 0.0), plate.getTransform().rotation());
		plate.setVelocity(new Vector3d(0.0, -4.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 feet = helper.absoluteVec(new Vec3(2.5, 3.0, 3.5));
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		acceptTeleport(player);
		double head = feet.y + player.getBbHeight();
		// Fermée ; la trappe seule sur la tête.
		boolean[] seen = {false, false};
		helper.onEachTick(() -> {
			double bottom = plate.getTransform().toWorld(Vec3.ZERO).y;
			if (!seen[0] && bottom - 0.1875 <= head + 1.0 + 1.0E-6) {
				plate.setBlockState(cell, open.setValue(TrapDoorBlock.OPEN, false));
				seen[0] = true;
			}
			if (bottom > head && HullPath.overlaps(plate.getStorage(), plate.getTransform(), player.getBoundingBox(), 0.0)) {
				seen[1] = true;
			}
			land(plate, ground, -ContactSolver.SLOP);
			acceptTeleport(player);
			helper.assertTrue(player.getY() == feet.y, "monté dans la plaque : " + player.position());
		});
		helper.runAfterDelay(70, () -> {
			try {
				helper.assertTrue(seen[0] && seen[1], "montage : trappe jamais fermée ou jamais seule sur la tête");
				helper.assertTrue(plate.isParked(), "montage : la plaque ne s'est pas posée");
				helper.assertTrue(HullPath.overlaps(plate.getStorage(), plate.getTransform(), player.getBoundingBox(), 0.0), "sorti de sous la plaque");
				assertPinned(helper, player, player.position(), ground - ContactSolver.SLOP + 1.0, player.getMaxHealth(), "trappe sous la plaque");
			} finally {
				remove(helper, player);
				plate.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * B-10.1 (onzième passage) : la même preuve contre un mur du monde. Deux trappes de chêne, l'une sur l'autre, avancent à 2 m/s
	 * vers un joueur muet devant un mur de pierre ; la basse, ouverte, n'a jamais changé ; la haute, fermée, s'ouvre cinq ticks avant
	 * le contact (sa forme grandit : preuve), à fleur de la basse. Elles le recouvrent ensemble, le plaquent contre le mur (0,15 bloc)
	 * et s'arrêtent : la basse est arrivée (observée), la preuve ne lève que la haute. Il reste devant, jamais passé derrière, coincé,
	 * et suffoque. À côté, les mêmes trappes arrivent sur un second joueur muet, sans mur derrière lui : l'arrivée observée l'emporte
	 * sur la preuve, il est poussé devant elles, jamais écrasé (une preuve qui l'emporterait le tiendrait coincé).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void decorativeTrapdoorAgainstAWorldWallIsNoProof(GameTestHelper helper) {
		flatGround(helper, 8);
		helper.setBlock(new BlockPos(2, 3, 5), Blocks.STONE);
		helper.setBlock(new BlockPos(2, 4, 5), Blocks.STONE);
		BlockState closed = trapdoor(Half.BOTTOM, Direction.NORTH, false);
		ShipEntity[] ships = new ShipEntity[2];
		ServerPlayer[] players = new ServerPlayer[2];
		Vec3[] feet = new Vec3[2];
		for (int i = 0; i < 2; i++) {
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, closed.setValue(TrapDoorBlock.OPEN, true));
			storage.setBlockState(new BlockPos(0, 1, 0), closed);
			ships[i] = TopologyTests.spawn(helper, storage, new BlockPos(2 + 4 * i, 3, 2));
			ships[i].setVelocity(new Vector3d(0.0, 0.0, 2.0));
			players[i] = ShipAttachGameTests.survivalPlayer(helper);
			feet[i] = helper.absoluteVec(new Vec3(2.5 + 4 * i, 3.0, 4.7));
			players[i].snapTo(feet[i].x, feet[i].y, feet[i].z, 0.0F, 0.0F);
			acceptTeleport(players[i]);
		}
		double wall = helper.absoluteVec(new Vec3(0.0, 0.0, 5.0)).z;
		double near = players[0].getBoundingBox().minZ;
		boolean[] opened = {false, false};
		helper.onEachTick(() -> {
			for (int i = 0; i < 2; i++) {
				ShipEntity ship = ships[i];
				double front = ship.getTransform().toWorld(new Vec3(0.5, 0.5, 1.0)).z;
				if (!opened[i] && front >= near - 0.5 - 1.0E-6) {
					helper.assertTrue(!HullPath.overlaps(ship.getStorage(), ship.getTransform(), players[i].getBoundingBox(), 0.0),
						"montage : contact avant la preuve (" + i + ")");
					ship.setBlockState(new BlockPos(0, 1, 0), closed.setValue(TrapDoorBlock.OPEN, true));
					opened[i] = true;
				}
				// Le second vaisseau ne s'arrête pas (un joueur muet poussé puis rattrapé par l'arrêt reste pris le temps de son
				// retard, sans rapport avec la preuve).
				if (i == 0 && !ship.isParked() && front >= wall - 0.6 + 0.15 - 1.0E-6) {
					ship.setVelocity(new Vector3d());
					ship.setParked(true);
				}
				acceptTeleport(players[i]);
			}
			helper.assertTrue(players[0].position().equals(feet[0]), "plaqué, déplacé : " + players[0].position());
		});
		helper.runAfterDelay(70, () -> {
			try {
				helper.assertTrue(opened[0] && opened[1] && ships[0].isParked(), "montage : trappe jamais ouverte ou vaisseau jamais arrêté");
				helper.assertTrue(HullPath.overlaps(ships[0].getStorage(), ships[0].getTransform(), players[0].getBoundingBox(), 0.0),
					"montage : les trappes ne le recouvrent pas");
				ServerShipAttachments.Session session = ServerShipAttachments.session(players[0]);
				helper.assertTrue(session.hullCrushTicks > 0 && players[0].getHealth() < players[0].getMaxHealth(), "jamais écrasé");
				int refusals = session.hullRefusals;
				helper.assertTrue(!move(players[0], feet[0].add(0.0, 0.0, -0.7)), "passé derrière les trappes");
				helper.assertValueEqual(session.hullRefusals, refusals + 1, "refus du garde");
				ServerShipAttachments.Session pushed = ServerShipAttachments.session(players[1]);
				helper.assertTrue(players[1].getZ() > feet[1].z + 0.5, "jamais poussé : " + players[1].position());
				helper.assertValueEqual(pushed.hullCrushTicks, 0, "poussé, écrasé");
				helper.assertTrue(players[1].getHealth() >= players[1].getMaxHealth(), "poussé, blessé");
			} finally {
				remove(helper, players);
				for (ShipEntity ship : ships) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * B-10.1 et M-10.4 (onzième passage) : détachement d'un joueur que des blocs de son porteur recouvrent. Trois ponts, un joueur
	 * attaché sur chacun ; un bloc d'armure est posé dans sa tête au tick 2 (hors de la fenêtre de preuve au détachement). Le premier
	 * pont est ancré, et une trappe de chêne sous les pieds de son joueur se ferme cinq ticks avant le détachement (preuve fabriquée) ;
	 * le deuxième avance à 2 m/s depuis 20 ticks ; le troisième à 20 m/s depuis 3 ticks (un tick en arrière, la boîte immobile dans
	 * le monde serait déjà hors du bloc). Détachés, placés à la pose courante : la boîte suivait le porteur, jamais libre de lui (il ne
	 * bougeait pas par rapport à elle) ; arrivée inconnue, coincés. Le premier reste dans le bloc (la preuve ne lève que la trappe),
	 * suffoque, et n'en sort ni de côté ni par le haut ; les deux autres ne sont jamais poussés devant le bloc qui s'éloigne, ni au
	 * détachement ni après. Le garde est jugé seul : depuis la 0.4.0, le serveur rend une place à un joueur détaché dans un bloc
	 * ({@link SafeArrival}, {@code SuffocationGameTests}) ; l'arrivée est oubliée ici.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void detachedInsideTheCarrierStaysPinned(GameTestHelper helper) {
		ShipEntity[] decks = new ShipEntity[3];
		ServerPlayer[] players = new ServerPlayer[3];
		BlockPos[] origins = {new BlockPos(1, 2, 1), new BlockPos(1, 2, 8), new BlockPos(6, 2, 1)};
		Vec3 center = new Vec3(2.5, 1.0, 2.5);
		BlockPos cell = new BlockPos(2, 1, 2);
		BlockState open = trapdoor(Half.BOTTOM, Direction.NORTH, true);
		for (int i = 0; i < 3; i++) {
			ShipBlockStorage storage = new ShipBlockStorage();
			TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
			if (i == 0) {
				storage.setBlockState(cell, open);
			}
			decks[i] = TopologyTests.spawn(helper, storage, origins[i]);
			decks[i].setAnchored(true);
			players[i] = ShipAttachGameTests.survivalPlayer(helper);
			Vec3 feet = AttachFrames.worldPosition(decks[i].getTransform(), center, players[i].getEyeHeight());
			players[i].snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
			claim(players[i], decks[i], helper.getLevel().getGameTime(), center);
			helper.assertTrue(ShipAttachable.isAttached(players[i]), "attache refusée (" + i + ")");
		}
		helper.runAfterDelay(2, () -> {
			for (ShipEntity deck : decks) {
				deck.setBlockState(new BlockPos(2, 2, 2), TopologyTests.armor());
			}
		});
		helper.runAfterDelay(30, () -> {
			decks[1].setAnchored(false);
			decks[1].setVelocity(new Vector3d(2.0, 0.0, 0.0));
		});
		helper.runAfterDelay(45, () -> decks[0].setBlockState(cell, open.setValue(TrapDoorBlock.OPEN, false)));
		helper.runAfterDelay(47, () -> {
			decks[2].setAnchored(false);
			decks[2].setVelocity(new Vector3d(20.0, 0.0, 0.0));
		});
		Vec3[] placed = new Vec3[3];
		int[] pushes = new int[3];
		float[] health = new float[3];
		helper.runAfterDelay(50, () -> {
			for (int i = 0; i < 3; i++) {
				helper.assertTrue(ShipAttachable.isAttached(players[i]), "détaché avant le détachement imposé (" + i + ")");
				pushes[i] = ServerShipAttachments.session(players[i]).hullPushes;
				ServerShipAttachments.forceDetach(players[i], ServerShipAttachments.Reason.INVALID, true);
				SafeArrival.forget(players[i]);
				helper.assertTrue(!ShipAttachable.isAttached(players[i]), "toujours attaché (" + i + ")");
				helper.assertTrue(HullPath.overlaps(decks[i].getStorage(), decks[i].getTransform(), players[i].getBoundingBox(), 0.0),
					"montage : hors du bloc au détachement (" + i + ")");
				placed[i] = players[i].position();
				health[i] = players[i].getHealth();
			}
		});
		helper.runAfterDelay(52, () -> decks[2].setAnchored(true));
		helper.onEachTick(() -> {
			for (int i = 0; i < 3; i++) {
				if (placed[i] != null) {
					acceptTeleport(players[i]);
					helper.assertTrue(players[i].position().equals(placed[i]), "coincé, déplacé (" + i + ") : " + players[i].position());
				}
			}
		});
		helper.runAfterDelay(75, () -> {
			try {
				ServerPlayer player = players[0];
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertTrue(session.hullCrushTicks > 0 && player.getHealth() < health[0], "jamais écrasé dans le bloc");
				int refusals = session.hullRefusals;
				helper.assertTrue(!move(player, placed[0].add(0.8, 0.0, 0.0)), "sorti du bloc de côté");
				helper.assertTrue(!move(player, placed[0].add(0.0, 1.25, 0.0)), "monté dans le bloc");
				helper.assertValueEqual(session.hullRefusals, refusals + 2, "refus du garde");
				acceptTeleport(player);
				for (int i = 1; i < 3; i++) {
					double head = decks[i].getTransform().toWorld(new Vec3(2.0, 2.0, 2.0)).x;
					helper.assertTrue(head > players[i].getBoundingBox().maxX, "montage : le bloc du pont " + i + " ne s'est pas éloigné : " + head);
					helper.assertValueEqual(ServerShipAttachments.session(players[i]).hullPushes, pushes[i], "poussé devant le bloc qui s'éloigne (" + i + ")");
				}
			} finally {
				remove(helper, players);
				for (ShipEntity deck : decks) {
					deck.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * B-10.1 (onzième passage) : preuve fabriquée sous des plaques posées (ancrées), sans aucune mémoire. Des trappes de chêne des
	 * plaques se ferment ; cinq ticks plus tard arrivent dessous des joueurs qui n'ont jamais rien vu (reconnexion sans archive) : la
	 * preuve ne lève que les trappes, le plancher est d'arrivée inconnue. Le premier, muet, reste dessous, coincé, et suffoque ; le
	 * deuxième revendique le dessus de la plaque (sur la trappe) : refusé ; le troisième, dans un bateau sous une seconde plaque dont
	 * une case du plancher est une trappe, fait sauter le bateau au travers, puis le pose dessus : refusé deux fois.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void manufacturedProofUnderALandedPlateFreesNobody(GameTestHelper helper) {
		double ground = flatGround(helper, 13);
		BlockState open = trapdoor(Half.BOTTOM, Direction.NORTH, true);
		BlockPos[][] cells = {{new BlockPos(2, 1, 2), new BlockPos(2, 1, 3)}, {new BlockPos(2, 0, 2)}};
		ShipEntity[] plates = new ShipEntity[2];
		for (int i = 0; i < 2; i++) {
			ShipBlockStorage storage = new ShipBlockStorage();
			TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
			for (BlockPos cell : cells[i]) {
				storage.setBlockState(cell, open);
			}
			plates[i] = TopologyTests.spawn(helper, storage, new BlockPos(8 * i, 3, 1));
			plates[i].setPose(new Vector3d(plates[i].getTransform().position()).add(0.0, -ContactSolver.SLOP, 0.0), plates[i].getTransform().rotation());
			plates[i].setAnchored(true);
		}
		helper.runAfterDelay(25, () -> {
			for (int i = 0; i < 2; i++) {
				for (BlockPos cell : cells[i]) {
					plates[i].setBlockState(cell, open.setValue(TrapDoorBlock.OPEN, false));
				}
			}
		});
		ServerPlayer[] players = new ServerPlayer[3];
		Vec3[] feet = {helper.absoluteVec(new Vec3(2.5, 3.0, 3.5)), helper.absoluteVec(new Vec3(2.5, 3.0, 4.5)), helper.absoluteVec(new Vec3(10.5, 3.0, 3.5))};
		Boat[] boat = {null};
		float[] health = {0.0F};
		helper.runAfterDelay(30, () -> {
			for (int i = 0; i < 2; i++) {
				players[i] = ShipAttachGameTests.survivalPlayer(helper);
				players[i].snapTo(feet[i].x, feet[i].y, feet[i].z, 0.0F, 0.0F);
				acceptTeleport(players[i]);
			}
			players[2] = ShipAttachGameTests.survivalPlayer(helper);
			boat[0] = boat(helper, players[2], feet[2]);
			health[0] = players[0].getHealth();
		});
		helper.runAfterDelay(32, () -> {
			for (int i = 0; i < 2; i++) {
				helper.assertTrue(HullPath.overlaps(plates[0].getStorage(), plates[0].getTransform(), players[i].getBoundingBox(), 0.0),
					"montage : pas sous la plaque (" + i + ")");
			}
			ServerPlayer claimer = players[1];
			acceptTeleport(claimer);
			ServerShipAttachments.Session session = ServerShipAttachments.session(claimer);
			int rejected = session.rejectedClaims;
			Vec3 local = plates[0].getTransform().toLocal(feet[1]);
			claim(claimer, plates[0], helper.getLevel().getGameTime(), new Vec3(local.x, 1.1875, local.z));
			helper.assertTrue(!ShipAttachable.isAttached(claimer), "revendiqué au travers de la plaque");
			helper.assertValueEqual(session.rejectedClaims, rejected + 1, "revendications refusées");
			acceptTeleport(claimer);
			helper.assertTrue(claimer.position().equals(feet[1]), "déplacé : " + claimer.position());
			ServerPlayer rider = players[2];
			helper.assertTrue(HullPath.overlaps(plates[1].getStorage(), plates[1].getTransform(), boat[0].getBoundingBox(), 0.0),
				"montage : bateau hors de la plaque");
			ServerShipAttachments.Session riderSession = ServerShipAttachments.session(rider);
			int refusals = riderSession.hullRefusals;
			Vec3 at = boat[0].position();
			helper.assertTrue(!moveVehicle(rider, at.add(0.0, 1.25, 0.0)), "bateau sauté au travers de la plaque");
			helper.assertTrue(!moveVehicle(rider, new Vec3(at.x, ground - ContactSolver.SLOP + 1.0, at.z)), "bateau posé sur la plaque");
			helper.assertTrue(boat[0].position().equals(at), "bateau déplacé : " + boat[0].position());
			helper.assertValueEqual(riderSession.hullRefusals, refusals + 2, "refus du garde");
		});
		helper.onEachTick(() -> {
			for (int i = 0; i < 2; i++) {
				if (players[i] != null) {
					acceptTeleport(players[i]);
				}
			}
		});
		helper.runAfterDelay(60, () -> {
			try {
				assertPinned(helper, players[0], feet[0], ground - ContactSolver.SLOP + 1.1875, health[0], "muet");
				helper.assertTrue(players[1].position().equals(feet[1]), "déplacé après la revendication : " + players[1].position());
			} finally {
				if (players[2] != null) {
					players[2].stopRiding();
				}
				remove(helper, players);
				if (boat[0] != null) {
					boat[0].discard();
				}
				for (ShipEntity plate : plates) {
					plate.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * M-10.1 (onzième passage) : un cavalier se déconnecte dans l'ordre du jeu ({@code disconnect}, puis le retrait de la liste :
	 * départ, sauvegarde, descente de monture). La porte fermée d'un vaisseau garé se tient entre son bateau et la place de descente
	 * de vanilla (libre : le trajet y serait jugé, comme dans {@code dismountNeverCrossesADoor}) : la descente d'un joueur déconnecté
	 * n'est plus jugée, et rien ne lui recrée de session après son départ (session orpheline, que sa reconnexion reprendrait au lieu
	 * de son archive) : ni la descente, ni un appel du garde qui passe par sa vue (tick jugé, mémoire d'une monture poussée).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void disconnectingRiderLeavesNoSession(GameTestHelper helper) {
		flatGround(helper, 8);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, Blocks.OAK_DOOR.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 1, 0), Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
		ShipEntity door = TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 3));
		door.setPose(new Vector3d(door.getTransform().position()).add(0.0, 0.0, 0.42), door.getTransform().rotation());
		door.setParked(true);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Boat boat = boat(helper, player, helper.absoluteVec(new Vec3(2.5, 3.0, 3.5)));
		helper.onEachTick(() -> acceptTeleport(player));
		helper.runAfterDelay(10, () -> {
			try {
				Vec3 at = boat.position();
				Vec3 target = boat.getDismountLocationForPassenger(player);
				AABB swept = player.getDimensions(Pose.STANDING).makeBoundingBox(at).expandTowards(target.subtract(at));
				helper.assertTrue(!inAnyHull(helper, player, target) && HullPath.overlaps(door.getStorage(), door.getTransform(), swept, 0.0),
					"montage : descente de vanilla dans la porte, ou porte hors du trajet");
				helper.assertTrue(ServerShipAttachments.existingSession(player) != null, "montage : pas de session");
				remove(helper, player);
				helper.assertTrue(player.hasDisconnected() && !player.isPassenger(), "montage : toujours assis ou connecté");
				helper.assertTrue(ServerShipAttachments.existingSession(player) == null, "session recréée après le départ");
				helper.assertTrue(Double.isNaN(HullGuard.judgedPositionTick(player)), "vue d'un joueur parti non vide");
				HullGuard.rememberMountCrush(player, door, HullGuard.mountCrush(player, door));
				helper.assertTrue(ServerShipAttachments.existingSession(player) == null, "session recréée par la vue après le départ");
			} finally {
				boat.discard();
				door.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * M-10.2 (onzième passage) : la descente de monture juge le trajet. Un bateau pose son cavalier à 1,27 bloc devant lui, 0,28 bloc
	 * au-delà de son bord ; la porte fermée d'un vaisseau garé se tient dans ce vide (la place du bateau et celle de vanilla sont
	 * libres) : jamais au travers, il reste à la place du bateau. Un second bateau, la même porte juste au-delà de la place de
	 * vanilla : descendu là.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void dismountNeverCrossesADoor(GameTestHelper helper) {
		flatGround(helper, 8);
		BlockState lower = Blocks.OAK_DOOR.defaultBlockState();
		BlockState upper = lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
		// Case de la porte (fermée, face nord : z local de 13/16 à 1) décalée de 0,42 (forme de 4,23 à 4,42 : entre le bord du
		// bateau, 4,19, et la boîte de vanilla, 4,47) ou de 1,3 (forme de 5,11 à 5,3 : au-delà de la boîte, 5,07).
		double[] offsets = {0.42, 1.3};
		ShipEntity[] doors = new ShipEntity[2];
		ServerPlayer[] players = new ServerPlayer[2];
		Boat[] boats = new Boat[2];
		for (int i = 0; i < 2; i++) {
			int x = 2 + 4 * i;
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, lower);
			storage.setBlockState(new BlockPos(0, 1, 0), upper);
			doors[i] = TopologyTests.spawn(helper, storage, new BlockPos(x, 3, 3));
			doors[i].setPose(new Vector3d(doors[i].getTransform().position()).add(0.0, 0.0, offsets[i]), doors[i].getTransform().rotation());
			doors[i].setParked(true);
			players[i] = ShipAttachGameTests.survivalPlayer(helper);
			boats[i] = boat(helper, players[i], helper.absoluteVec(new Vec3(x + 0.5, 3.0, 3.5)));
		}
		helper.onEachTick(() -> {
			for (ServerPlayer player : players) {
				acceptTeleport(player);
			}
		});
		helper.runAfterDelay(10, () -> {
			try {
				for (int i = 0; i < 2; i++) {
					ServerPlayer player = players[i];
					Vec3 at = boats[i].position();
					Vec3 target = boats[i].getDismountLocationForPassenger(player);
					helper.assertTrue(target.z > at.z + 1.0 && !inAnyHull(helper, player, target) && !inAnyHull(helper, player, at),
						"montage : descente de vanilla ailleurs que devant, ou dans la porte (" + i + ") : " + target);
					AABB swept = player.getDimensions(Pose.STANDING).makeBoundingBox(at).expandTowards(target.subtract(at));
					helper.assertTrue(HullPath.overlaps(doors[i].getStorage(), doors[i].getTransform(), swept, 0.0) == (i == 0),
						"montage : porte hors du trajet, ou dans le trajet du second (" + i + ")");
					player.stopRiding();
					acceptTeleport(player);
					helper.assertTrue(!player.isPassenger(), "toujours assis (" + i + ")");
					Vec3 expected = i == 0 ? at : target;
					helper.assertTrue(player.position().equals(expected), "descendu en " + player.position() + " au lieu de " + expected + " (" + i + ")");
				}
			} finally {
				for (int i = 0; i < 2; i++) {
					players[i].stopRiding();
					boats[i].discard();
					doors[i].discard();
				}
				remove(helper, players);
			}
			helper.succeed();
		});
	}

	/**
	 * M-10.3 (onzième passage) : descente sous une coque basse. Deux plaques garées couvrent la place de descente de vanilla d'un
	 * bateau, sans couvrir le bateau : l'une à 1,55 bloc du sol (accroupi y tient), l'autre à 1,05 (allongé seulement). Vanilla ne
	 * voit pas les vaisseaux et pose le joueur debout ; ses poses de descente sont essayées contre eux : descendu à la place de
	 * vanilla, accroupi sous la première, allongé sous la seconde, et il le reste (il ne se relève pas dans la coque : C2b ; la pose
	 * est mise à jour à chaque tick comme le ferait le tick de la connexion, {@link PlayerPoseInvoker}) ; jamais écrasé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void dismountUnderALowHullCrouches(GameTestHelper helper) {
		double ground = flatGround(helper, 8);
		double[] heights = {1.55, 1.05};
		Pose[] expected = {Pose.CROUCHING, Pose.SWIMMING};
		ShipEntity[] ceilings = new ShipEntity[2];
		ServerPlayer[] players = new ServerPlayer[2];
		Boat[] boats = new Boat[2];
		Vec3[] targets = new Vec3[2];
		double near = helper.absoluteVec(new Vec3(0.0, 0.0, 4.3)).z;
		for (int i = 0; i < 2; i++) {
			int x = 2 + 4 * i;
			ShipBlockStorage storage = new ShipBlockStorage();
			TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 1), TopologyTests.armor());
			ceilings[i] = TopologyTests.spawn(helper, storage, new BlockPos(x - 1, 4, 4));
			Vec3 corner = ceilings[i].getTransform().toWorld(Vec3.ZERO);
			ceilings[i].setPose(new Vector3d(ceilings[i].getTransform().position()).add(0.0, ground + heights[i] - corner.y, near - corner.z),
				ceilings[i].getTransform().rotation());
			ceilings[i].setParked(true);
			players[i] = ShipAttachGameTests.survivalPlayer(helper);
			boats[i] = boat(helper, players[i], helper.absoluteVec(new Vec3(x + 0.5, 3.0, 3.5)));
		}
		helper.onEachTick(() -> {
			for (ServerPlayer player : players) {
				acceptTeleport(player);
				if (!player.isPassenger()) {
					((PlayerPoseInvoker) player).spacecrafttest$updatePlayerPose();
				}
			}
		});
		helper.runAfterDelay(10, () -> {
			for (int i = 0; i < 2; i++) {
				ServerPlayer player = players[i];
				Vec3 at = boats[i].position();
				helper.assertTrue(Math.abs(at.y - ground) < 1.0E-6 && !inAnyHull(helper, player, at), "montage : bateau soulevé ou sous la plaque (" + i + ")");
				targets[i] = boats[i].getDismountLocationForPassenger(player);
				helper.assertTrue(player.getPose() == Pose.STANDING && inAnyHull(helper, player, targets[i]),
					"montage : vanilla ne pose pas debout dans la plaque (" + i + ") : " + targets[i]);
				player.stopRiding();
				acceptTeleport(player);
				helper.assertTrue(!player.isPassenger(), "toujours assis (" + i + ")");
				helper.assertTrue(player.position().equals(targets[i]), "descendu en " + player.position() + " au lieu de " + targets[i] + " (" + i + ")");
				helper.assertValueEqual(player.getPose(), expected[i], "pose à la descente (" + i + ")");
			}
		});
		helper.runAfterDelay(30, () -> {
			try {
				for (int i = 0; i < 2; i++) {
					ServerPlayer player = players[i];
					ServerShipAttachments.Session session = ServerShipAttachments.session(player);
					helper.assertValueEqual(player.getPose(), expected[i], "relevé dans la coque (" + i + ")");
					helper.assertTrue(player.position().equals(targets[i]), "déplacé (" + i + ") : " + player.position());
					helper.assertTrue(!inAnyHull(helper, player, player.position()), "dans la plaque (" + i + ")");
					helper.assertValueEqual(session.hullCrushTicks, 0, "écrasé (" + i + ")");
					helper.assertTrue(player.getHealth() >= player.getMaxHealth(), "blessé (" + i + ")");
				}
			} finally {
				for (int i = 0; i < 2; i++) {
					players[i].stopRiding();
					boats[i].discard();
					ceilings[i].discard();
				}
				remove(helper, players);
			}
			helper.succeed();
		});
	}

	/**
	 * Onzième passage : amarrage honnête par connecteurs, un joueur sur chaque pont. B (plus léger) est recalé contre A (de 0,3 bloc
	 * et 3°), son joueur avec lui ; puis le joueur de B marche sur les connecteurs et passe sur A (revendication de A depuis le
	 * connecteur de B, à fleur des deux). Aucun refus, aucune correction, aucun détachement imposé, jamais écrasé : le recalage ne
	 * pose aucune coque sur eux, et la revendication part d'une boîte libre des blocs de A (au plus le jeu).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void honestDockingWithPlayersOnDeckIsNeverRefused(GameTestHelper helper) {
		BlockPos connectorA = new BlockPos(4, 0, 1);
		BlockPos connectorB = new BlockPos(0, 0, 1);
		ShipBlockStorage storageA = new ShipBlockStorage();
		TopologyTests.box(storageA, BlockPos.ZERO, new BlockPos(3, 0, 2), TopologyTests.armor());
		storageA.setBlockState(connectorA, DockingTests.connector(Direction.EAST));
		ShipBlockStorage storageB = new ShipBlockStorage();
		storageB.setBlockState(connectorB, DockingTests.connector(Direction.WEST));
		TopologyTests.box(storageB, new BlockPos(1, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		ShipEntity a = TopologyTests.spawn(helper, storageA, new BlockPos(1, 2, 5));
		ShipEntity b = TopologyTests.spawn(helper, storageB, new BlockPos(6, 2, 5));
		b.setPose(new Vector3d(b.getTransform().position()).add(0.3, 0.0, 0.1), new Quaterniond(b.getTransform().rotation()).rotateY(Math.toRadians(3.0)));
		ShipEntity[] ships = {a, b};
		Vec3[] locals = {new Vec3(3.5, 1.0, 1.5), new Vec3(1.5, 1.0, 1.5)};
		ServerPlayer[] players = new ServerPlayer[2];
		for (int i = 0; i < 2; i++) {
			players[i] = ShipAttachGameTests.survivalPlayer(helper);
			Vec3 feet = AttachFrames.worldPosition(ships[i].getTransform(), locals[i], players[i].getEyeHeight());
			players[i].snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
			claim(players[i], ships[i], helper.getLevel().getGameTime(), locals[i]);
			helper.assertTrue(ShipAttachable.isAttached(players[i]), "attache refusée (" + i + ")");
		}
		DockingService docking = DockingService.get(helper.getLevel());
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(docking.isReady(a, connectorA) && docking.isReady(b, connectorB), "montage : connecteurs pas prêts");
			helper.assertValueEqual(docking.lockForTests(a, connectorA, b, connectorB), DockingService.LockResult.LOCKED, "verrouillage");
		});
		// Le joueur de B marche vers A, 0,2 bloc par tick : sur B jusqu'au connecteur de B, puis sur A.
		eachTick(helper, 10, 14, t -> {
			long now = helper.getLevel().getGameTime();
			ServerPlayer walker = players[1];
			for (ServerPlayer player : players) {
				acceptTeleport(player);
			}
			if (t < 7) {
				claim(walker, b, now - 1, new Vec3(1.5 - 0.2 * (t + 1), 1.0, 1.5));
			} else {
				Vec3 onA = a.getTransform().toLocal(walker.position());
				claim(walker, a, now - 1, new Vec3(onA.x - 0.2, 1.0, 1.5));
			}
			helper.assertTrue(ShipAttachable.isAttached(walker), "détaché au pas " + t);
		}, () -> {
			try {
				helper.assertTrue(DockingTests.linked(a, connectorA, DockLink.Kind.CONNECTOR), "montage : pas amarrés");
				ShipAttachment attachment = ShipAttachable.of(players[1]);
				helper.assertTrue(attachment != null && attachment.shipId == a.getId(), "le joueur de B n'est pas passé sur A");
				helper.assertTrue(attachment.feet.x < 4.0, "le joueur de B n'est pas sur le pont de A : " + attachment.feet);
				for (int i = 0; i < 2; i++) {
					ServerShipAttachments.Session session = ServerShipAttachments.session(players[i]);
					String label = " (" + (i == 0 ? "A" : "B") + ")";
					helper.assertTrue(ShipAttachable.isAttached(players[i]), "détaché" + label);
					helper.assertValueEqual(session.rejectedClaims, 0, "revendications refusées" + label);
					helper.assertValueEqual(session.corrections, 0, "corrections" + label);
					helper.assertValueEqual(session.forcedDetaches, 0, "détachements imposés" + label);
					helper.assertValueEqual(session.hullRefusals, 0, "refus du garde" + label);
					helper.assertValueEqual(session.hullCrushTicks, 0, "écrasé" + label);
					helper.assertTrue(players[i].getHealth() >= players[i].getMaxHealth(), "blessé" + label);
				}
			} finally {
				remove(helper, players);
				a.discard();
				b.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * I-11.1 (douzième passage) : porte double refermée en deux clics par un coéquipier sur un joueur debout dans l'embrasure, à cheval
	 * sur les deux battants (station ancrée, au repos d'un bout à l'autre ; montants et linteau d'armure). Clients honnêtes simulés
	 * (vues à t − 3) dont les paquets
	 * arrivent par paquets (toutes les 4 ou 6 ticks, 200 et 300 ms) : chacun se pousse hors du premier battant dès qu'il le voit,
	 * mais le serveur le tient encore dans l'embrasure quand le second se ferme, deux ou trois ticks après le premier. Chaque battant
	 * a poussé sur une boîte déjà acceptée, levé à son tour : règle vanilla, une sortie existe. Jamais refusé, ni écrasé ni blessé, et
	 * le serveur finit là où son client s'est mis, au bit près. Avant, le second battant, refermé après le classement du premier,
	 * coinçait le joueur (arrivée inconnue : écrasé, son pas hors de la porte refusé). Comme pour une porte simple (constaté avant ce
	 * passage), le serveur qui le tient dans l'embrasure à l'arrivée des paquets en retard l'en sort lui-même, là où son client s'est
	 * mis (une poussée, une téléportation sur place) : permis ici, journalisé. Ancrée, pas garée : un clic réveille un vaisseau garé,
	 * qui sans patin au sol repart (immobile, mais plus au repos) ; l'écrasement ne le jugerait plus qu'à la vue du client, et le
	 * serveur ne classerait jamais le premier battant avant le second.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void doubleDoorClosedInTwoClicksIsNotACrush(GameTestHelper helper) {
		flatGround(helper, 15);
		BlockState open = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, true);
		// Battants ouverts contre les montants (charnière gauche à l'ouest, droite à l'est) ; fermés, de z 13/16 à 1.
		BlockState[] leaves = {open.setValue(DoorBlock.HINGE, DoorHingeSide.LEFT), open.setValue(DoorBlock.HINGE, DoorHingeSide.RIGHT)};
		int[][] bursts = {{0, 0, 0, 4}, {0, 0, 0, 0, 0, 6}};
		// Clics des deux battants (tick du test) : juste après une livraison, le second avant la suivante.
		int[][] clicks = {{29, 31}, {31, 34}};
		ShipEntity[] ships = new ShipEntity[2];
		HonestClientSim[] sims = new HonestClientSim[2];
		boolean[] heldInDoor = {false, false};
		for (int i = 0; i < 2; i++) {
			ShipBlockStorage storage = new ShipBlockStorage();
			for (int leaf = 0; leaf < 2; leaf++) {
				storage.setBlockState(new BlockPos(1 + leaf, 0, 0), leaves[leaf]);
				storage.setBlockState(new BlockPos(1 + leaf, 1, 0), leaves[leaf].setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
			}
			for (int y = 0; y < 2; y++) {
				storage.setBlockState(new BlockPos(0, y, 0), TopologyTests.armor());
				storage.setBlockState(new BlockPos(3, y, 0), TopologyTests.armor());
			}
			TopologyTests.box(storage, new BlockPos(0, 2, 0), new BlockPos(3, 2, 0), TopologyTests.armor());
			ships[i] = TopologyTests.spawn(helper, storage, new BlockPos(1 + 6 * i, 3, 2));
			ships[i].setAnchored(true);
			// Boîte de x local 1,7 à 2,3 (les deux battants) et de z 0,3 à 0,9 : chaque battant fermé la recouvre de 0,0875.
			sims[i] = new HonestClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(ships[i]), 3.0, bursts[i],
				ships[i].getTransform().toWorld(new Vec3(2.0, 0.0, 0.6)));
		}
		eachTick(helper, 1, 60, t -> {
			for (HonestClientSim sim : sims) {
				sim.tick(Vec3.ZERO);
			}
		}, () -> {
			try {
				for (int i = 0; i < 2; i++) {
					HonestClientSim sim = sims[i];
					sim.flush();
					String label = "porte double, paquets toutes les " + bursts[i].length + " ticks";
					ServerShipAttachments.Session session = ServerShipAttachments.session(sim.player);
					SpaceCraft.LOGGER.info("[HullGuard] {} ; poussées du garde {}, téléportations {}, positions reprises autrement {}",
						sim.summary(label), session.hullPushes, sim.teleportsReceived, sim.corrected);
					helper.assertTrue(heldInDoor[i], "montage : le serveur ne le tenait plus dans l'embrasure au second clic (" + i + ")");
					helper.assertTrue(ShipEntityCollisions.isAtRest(ships[i]), "montage : la station n'est plus au repos (" + i + ")");
					helper.assertTrue(sim.pushes > 0, "montage : jamais poussé hors de la porte par son client (" + i + ")");
					helper.assertTrue(sim.delivered > 0 && sim.player.position().equals(sim.feet),
						label + " : serveur en " + sim.player.position() + ", client en " + sim.feet);
					helper.assertValueEqual(session.hullRefusals, 0, label + " : refus du garde");
					helper.assertValueEqual(session.hullCrushTicks, 0, label + " : écrasé");
					helper.assertTrue(sim.player.getHealth() >= sim.player.getMaxHealth(), label + " : blessé");
				}
			} finally {
				remove(helper, sims[0].player, sims[1].player);
				for (ShipEntity ship : ships) {
					ship.discard();
				}
			}
			helper.succeed();
		});
		for (int i = 0; i < 2; i++) {
			for (int leaf = 0; leaf < 2; leaf++) {
				int lane = i;
				int index = leaf;
				helper.runAfterDelay(clicks[i][leaf], () -> {
					ShipEntity ship = ships[lane];
					ServerPlayer player = sims[lane].player;
					BlockPos lower = new BlockPos(1 + index, 0, 0);
					helper.assertTrue(index == 1 || !HullPath.overlaps(ship.getStorage(), ship.getTransform(), player.getBoundingBox(), 0.0),
						"montage : battant sur lui avant le premier clic (" + lane + ")");
					ship.setBlockState(lower, leaves[index].setValue(DoorBlock.OPEN, false));
					ship.setBlockState(lower.above(), leaves[index].setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER).setValue(DoorBlock.OPEN, false));
					// Le battant fermé recouvre la position serveur (paquets du client encore en route).
					AABB local = ship.getTransform().toLocalAabb(player.getBoundingBox()).intersect(new AABB(1 + index, 0.0, 0.0, 2 + index, 2.0, 1.0));
					boolean covered = !ShipLocalCollider.isFree(ship.getStorage(), local);
					helper.assertTrue(covered, "montage : battant fermé hors de la position serveur (" + lane + ", " + index + ")");
					heldInDoor[lane] |= index == 1 && covered;
				});
			}
		}
	}

	/**
	 * M-11.2 et M-11.1 (b) (douzième passage) : une plaque se pose sur un joueur au sol plat en laissant 1 bloc d'espace (allongé y
	 * tient), sa pose mise à jour à chaque tick comme par le tick de la connexion ({@link PlayerPoseInvoker}). Comme sous un plafond
	 * du monde (vanilla), il passe accroupi puis allongé et ne suffoque pas ; il n'entre jamais dans la plaque. Puis la plaque garée
	 * repart à 4 m/s de côté : tant qu'elle le couvre, il reste allongé (le serveur compte aussi les vaisseaux en mouvement, à la
	 * pose courante et à celle de l'écrasement), jamais relevé dans elle ni écrasé ; partie, il se relève. Un bras du vaisseau, à
	 * côté de lui, passe après la plaque : la boîte du vaisseau le recouvre encore, et la pose où l'écrasement juge ce client muet
	 * (la plus ancienne qu'il puisse voir, 16 ticks de retard) le couvre : il ne se relève pas dès que la pose courante l'a libéré
	 * (au moins 3 ticks après ; 15 mesurés).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void crushedPlayerCrawlsUnderALowHull(GameTestHelper helper) {
		crawlUnderALowHull(helper, true);
	}

	/**
	 * Comme {@link #crushedPlayerCrawlsUnderALowHull}, règle solo ({@code player_movement_check} fausse) : l'écrasement juge le joueur
	 * à l'horloge de son client (6 ticks de retard, 1,2 bloc à 4 m/s) ; il ne se relève qu'une fois la plaque partie de cette pose,
	 * au moins 3 ticks après que la courante l'a libéré (6 mesurés).
	 */
	@GameTest(environment = UNCHECKED, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void crushedPlayerCrawlsUnderALowHullUnchecked(GameTestHelper helper) {
		crawlUnderALowHull(helper, false);
	}

	private static void crawlUnderALowHull(GameTestHelper helper, boolean checked) {
		double ground = flatGround(helper, 15);
		// Plaque de 5 × 5 (x 3 à 7) et, derrière elle, un bras de 3 blocs à côté du joueur (z 5) : la plaque partie, la boîte du vaisseau
		// le recouvre encore pendant que le bras passe (le serveur et l'écrasement comptent les vaisseaux dont la boîte recoupe la sienne).
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(3, 0, 0), new BlockPos(7, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 0, 4), new BlockPos(2, 0, 4), TopologyTests.armor());
		ShipEntity plate = TopologyTests.spawn(helper, storage, new BlockPos(0, 6, 1));
		plate.setVelocity(new Vector3d(0.0, -4.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 feet = helper.absoluteVec(new Vec3(5.5, 3.0, 3.5));
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		acceptTeleport(player);
		int[] crushedAtLanding = {-1};
		long[] left = {-1L};
		// Premier tick où la pose courante de la plaque qui part libère sa boîte debout ; premier tick où il est debout.
		long[] cleared = {-1L};
		long[] stood = {-1L};
		boolean[] lowest = {false};
		helper.onEachTick(() -> {
			if (crushedAtLanding[0] < 0) {
				land(plate, ground + 1.0, 0.0);
			}
			acceptTeleport(player);
			((PlayerPoseInvoker) player).spacecrafttest$updatePlayerPose();
			lowest[0] |= player.getPose() == Pose.SWIMMING;
			if (!plate.isParked() && crushedAtLanding[0] >= 0) {
				long tick = helper.getLevel().getGameTime();
				AABB standing = player.getDimensions(Pose.STANDING).makeBoundingBox(player.position()).deflate(AttachSettings.contactSlack);
				if (cleared[0] < 0L && !HullPath.overlaps(plate.getStorage(), plate.getTransform(), standing, 0.0)) {
					cleared[0] = tick;
				}
				if (stood[0] < 0L && player.getPose() == Pose.STANDING) {
					stood[0] = tick;
				}
			}
			helper.assertTrue(player.position().equals(feet), "déplacé : " + player.position());
			helper.assertTrue(!HullPath.overlaps(plate.getStorage(), plate.getTransform(), player.getBoundingBox().deflate(AttachSettings.contactSlack), 0.0)
				|| player.getPose() != Pose.SWIMMING, "allongé dans la plaque");
			if (left[0] < 0L && !plate.isParked() && crushedAtLanding[0] >= 0
				&& plate.getTransform().toWorld(Vec3.ZERO).x > player.getBoundingBox().maxX + 0.5) {
				left[0] = helper.getLevel().getGameTime();
			}
		});
		helper.runAfterDelay(40, () -> {
			helper.assertTrue(plate.isParked(), "montage : la plaque ne s'est pas posée");
			helper.assertTrue(Math.abs(plate.getTransform().toWorld(Vec3.ZERO).y - ground - 1.0) < 1.0E-6, "montage : plaque à la mauvaise hauteur");
			helper.assertValueEqual(player.getPose(), Pose.SWIMMING, "pose sous la plaque");
			helper.assertTrue(lowest[0], "jamais allongé");
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			crushedAtLanding[0] = session.hullCrushTicks;
			SpaceCraft.LOGGER.info("[HullGuard] sous une plaque posée à 1 bloc : écrasé {} ticks, santé {}", session.hullCrushTicks, player.getHealth());
			helper.assertValueEqual(session.hullCrushTicks, 0, "suffoque sous la plaque");
			helper.assertTrue(player.getHealth() >= player.getMaxHealth(), "blessé sous la plaque");
			plate.setParked(false);
			plate.setVelocity(new Vector3d(4.0, 0.0, 0.0));
		});
		helper.runAfterDelay(44, () -> helper.assertValueEqual(player.getPose(), Pose.SWIMMING, "relevé sous la plaque en mouvement"));
		helper.runAfterDelay(90, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertTrue(left[0] > 0L, "montage : la plaque n'est pas partie");
				helper.assertValueEqual(session.hullCrushTicks, crushedAtLanding[0], "écrasé sous la plaque qui part");
				helper.assertTrue(player.getHealth() >= player.getMaxHealth(), "blessé sous la plaque qui part");
				helper.assertValueEqual(player.getPose(), Pose.STANDING, "jamais relevé après le départ de la plaque");
				SpaceCraft.LOGGER.info("[HullGuard] plaque qui part{} : relevé {} ticks après que sa pose courante l'a libéré",
					checked ? "" : ", règle solo", stood[0] - cleared[0]);
				// La plaque à la pose où l'écrasement le juge le couvre encore quelques ticks : pas relevé avant.
				helper.assertTrue(cleared[0] > 0L && stood[0] - cleared[0] >= 3,
					"relevé dès que la pose courante de la plaque l'a libéré, encore sous elle à la pose de son jugement (" + (stood[0] - cleared[0]) + " ticks)");
				helper.assertValueEqual(session.hullRefusals, 0, "refus du garde");
			} finally {
				remove(helper, player);
				plate.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * M-12.1 (treizième passage) : comme {@link #crushedPlayerCrawlsUnderALowHull}, sans le bras. Une plaque de 5 × 5 se pose à 1
	 * bloc au-dessus d'un joueur au sol plat (il s'allonge), puis repart à 4 m/s de côté ; dès son départ, un client honnête simulé
	 * ({@link HonestClientSim}, vues à t − 3 sur un couloir, t − 5 sur l'autre ; confirmations à 2, 1 puis 3 ticks) avance dans le même
	 * sens. Sa pose suit celle du serveur, mise à jour à chaque tick ({@link PlayerPoseInvoker}). Tant que la plaque, à la pose que
	 * voit son client, couvre sa boîte debout, le serveur ne le relève pas, même quand la boîte courante du vaisseau a quitté la
	 * sienne (le serveur compte aussi les vaisseaux en mouvement dont le balayage la recoupe) ; elle partie, il se relève. Ni refus, ni
	 * correction, ni poussée du garde, ni écrasement.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 140)
	public void crawlingPlayerWalksOnAsALowHullLeaves(GameTestHelper helper) {
		for (int x = 0; x <= 15; x++) {
			for (int z = 0; z <= 13; z++) {
				helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
			}
		}
		double ground = helper.absoluteVec(new Vec3(0.0, 3.0, 0.0)).y;
		int[] delays = {3, 5};
		ShipEntity[] plates = new ShipEntity[2];
		ServerPlayer[] players = new ServerPlayer[2];
		HonestClientSim[] sims = new HonestClientSim[2];
		long[] started = {-1L};
		int[] stoodCovered = {0, 0};
		String[] firstStood = new String[2];
		long[] cleared = {-1L, -1L};
		long[] stood = {-1L, -1L};
		for (int lane = 0; lane < 2; lane++) {
			ShipBlockStorage storage = new ShipBlockStorage();
			TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
			plates[lane] = TopologyTests.spawn(helper, storage, new BlockPos(3, 6, 1 + 7 * lane));
			plates[lane].setVelocity(new Vector3d(0.0, -4.0, 0.0));
			players[lane] = ShipAttachGameTests.survivalPlayer(helper);
			Vec3 feet = helper.absoluteVec(new Vec3(5.5, 3.0, 3.5 + 7 * lane));
			players[lane].snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
			acceptTeleport(players[lane]);
		}
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			for (int lane = 0; lane < 2; lane++) {
				ShipEntity plate = plates[lane];
				ServerPlayer player = players[lane];
				if (sims[lane] == null) {
					land(plate, ground + 1.0, 0.0);
					acceptTeleport(player);
				} else {
					sims[lane].tick(new Vec3(0.03, 0.0, 0.0));
				}
				((PlayerPoseInvoker) player).spacecrafttest$updatePlayerPose();
				if (sims[lane] == null) {
					continue;
				}
				// La plaque à la pose que voit le client (jamais d'avant son départ : le client simulé n'en voit pas) couvre-t-elle sa
				// boîte debout ?
				ShipTransform seen = HonestClientSim.pose(plate, Math.max(now - delays[lane], started[0]));
				AABB standing = player.getDimensions(Pose.STANDING).makeBoundingBox(player.position()).deflate(AttachSettings.contactSlack);
				boolean covered = HullPath.overlaps(plate.getStorage(), seen, standing, 0.0);
				if (covered && player.getPose() == Pose.STANDING) {
					stoodCovered[lane]++;
					if (firstStood[lane] == null) {
						firstStood[lane] = "tick +" + (now - started[0]) + ", vaisseau à " + plate.getTransform().toLocal(player.position())
							+ " (courante), " + seen.toLocal(player.position()) + " (vue)";
					}
				}
				if (!covered && cleared[lane] < 0L) {
					cleared[lane] = now;
				}
				if (stood[lane] < 0L && player.getPose() == Pose.STANDING) {
					stood[lane] = now;
				}
			}
		});
		helper.runAfterDelay(40, () -> {
			started[0] = helper.getLevel().getGameTime();
			for (int lane = 0; lane < 2; lane++) {
				ServerPlayer player = players[lane];
				helper.assertTrue(plates[lane].isParked(), "montage : la plaque ne s'est pas posée (" + lane + ")");
				helper.assertValueEqual(player.getPose(), Pose.SWIMMING, "montage : pose sous la plaque (" + lane + ")");
				helper.assertValueEqual(ServerShipAttachments.session(player).hullCrushTicks, 0, "suffoque sous la plaque (" + lane + ")");
				sims[lane] = new HonestClientSim(helper, player, List.of(plates[lane]), delays[lane], new int[0], player.position());
				plates[lane].setParked(false);
				plates[lane].setVelocity(new Vector3d(4.0, 0.0, 0.0));
			}
		});
		helper.runAfterDelay(110, () -> {
			try {
				for (int lane = 0; lane < 2; lane++) {
					ServerPlayer player = players[lane];
					String label = "vues à t − " + delays[lane];
					SpaceCraft.LOGGER.info("[HullGuard] allongé qui avance sous une plaque qui part ({}) : relevé {} ticks après que sa vue l'a "
						+ "libéré, {} ticks relevé sous elle{}", label, stood[lane] - cleared[lane], stoodCovered[lane],
						firstStood[lane] == null ? "" : " (le premier : " + firstStood[lane] + ")");
					helper.assertValueEqual(stoodCovered[lane], 0, label + " : relevé alors que sa vue de la plaque couvre sa boîte debout ("
						+ firstStood[lane] + ")");
					sims[lane].assertNeverRefused(label);
					helper.assertValueEqual(ServerShipAttachments.session(player).hullCrushTicks, 0, label + " : écrasé");
					helper.assertTrue(player.getHealth() >= player.getMaxHealth(), label + " : blessé");
					helper.assertValueEqual(player.getPose(), Pose.STANDING, label + " : jamais relevé après le départ de la plaque");
				}
			} finally {
				remove(helper, players);
				for (ShipEntity plate : plates) {
					plate.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * M-11.3 (douzième passage) : un client honnête simulé (vues à t − 3) se tient sur un quai pendant qu'un vaisseau s'y gare
	 * contre lui : une paroi à 2 m/s le pousse puis se gare après l'avoir poussé d'un bloc, une autre à 6 m/s se gare dès qu'elle
	 * l'a touché ; derrière lui, la place est libre. Il est poussé par son client, jamais refusé ni corrigé, ni poussé par le garde,
	 * ni écrasé, ni blessé, pendant l'arrivée comme après l'arrêt (la durée coincée et les dégâts sont journalisés).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void honestPlayerOnAQuayAsAShipParksAgainstHim(GameTestHelper helper) {
		flatGround(helper, 15);
		double[] speeds = {2.0, 6.0};
		double[] pushedBy = {1.0, 0.0};
		ShipEntity[] walls = new ShipEntity[2];
		HonestClientSim[] sims = new HonestClientSim[2];
		Vec3[] start = new Vec3[2];
		for (int i = 0; i < 2; i++) {
			walls[i] = wall(helper, 0, speeds[i]);
			Vec3 corner = walls[i].getTransform().toWorld(Vec3.ZERO);
			// Au-dessus du quai de 0,05 bloc (aucun contact avec le terrain), décalée en z pour la seconde.
			walls[i].setPose(new Vector3d(walls[i].getTransform().position()).add(0.0, 0.05,
				helper.absoluteVec(new Vec3(0.0, 0.0, 1.0 + 4.0 * i)).z - corner.z), walls[i].getTransform().rotation());
			start[i] = helper.absoluteVec(new Vec3(4.5, 3.0, 2.5 + 4.0 * i));
			sims[i] = new HonestClientSim(helper, ShipAttachGameTests.survivalPlayer(helper), List.of(walls[i]), 3.0, new int[0], start[i]);
		}
		long[] parked = {-1L, -1L};
		int[] crushTicks = {0, 0};
		float[] lowest = {20.0F, 20.0F};
		eachTick(helper, 1, 70, t -> {
			long now = helper.getLevel().getGameTime();
			for (int i = 0; i < 2; i++) {
				ShipEntity wall = walls[i];
				double face = wall.getTransform().toWorld(new Vec3(1.0, 0.0, 0.0)).x;
				double minX = start[i].x - sims[i].player.getBbWidth() / 2.0;
				if (!wall.isParked() && face >= minX + pushedBy[i] - 1.0E-6) {
					wall.setVelocity(new Vector3d());
					wall.setParked(true);
					parked[i] = now;
				}
				sims[i].tick(Vec3.ZERO);
				crushTicks[i] = ServerShipAttachments.session(sims[i].player).hullCrushTicks;
				lowest[i] = Math.min(lowest[i], sims[i].player.getHealth());
			}
		}, () -> {
			try {
				for (int i = 0; i < 2; i++) {
					HonestClientSim sim = sims[i];
					sim.flush();
					String label = "quai, paroi à " + speeds[i] + " m/s";
					SpaceCraft.LOGGER.info("[HullGuard] {} ; garée au tick {}, coincé chez le client au tick {}, écrasé {} ticks, santé au plus bas {}",
						sim.summary(label), parked[i], sim.firstPinned == Long.MAX_VALUE ? "jamais" : sim.firstPinned, crushTicks[i], lowest[i]);
					helper.assertTrue(parked[i] > 0L, "montage : paroi jamais garée (" + i + ")");
					helper.assertTrue(sim.pushes > 0, "montage : jamais poussé (" + i + ")");
					helper.assertTrue(sim.firstPinned == Long.MAX_VALUE, "coincé chez le client (" + i + ")");
					sim.assertNeverCorrected(label);
				}
			} finally {
				remove(helper, sims[0].player, sims[1].player);
				for (ShipEntity wall : walls) {
					wall.discard();
				}
			}
			helper.succeed();
		});
	}
}
