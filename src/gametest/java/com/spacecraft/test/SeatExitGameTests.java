package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.mixin.ServerGamePacketListenerImplAccessor;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.HullGuard;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Sortie de poste en vol (treizième passage, faille de la descente ; docs/P3_DESIGN.md §20.1) : en survie, un joueur qui descend
 * du poste d'un vaisseau en mouvement reste attaché à bord, debout sur une case libre, jamais dans une paroi ni dehors, quel que
 * soit le retard de la confirmation de la téléportation de descente (son client la confirme {@code d} ticks plus tard).
 *
 * <p>Cabine fermée (coque d'un bloc, 7 × 6 × 7) avec un poste de pilotage nez au nord, en vol en cercle à 64 blocs au-dessus de la
 * structure (vitesse dans l'axe avant, rotation autour de la verticale ; chunks du cercle forcés). Joueur fictif en survie dont la
 * connexion garde les paquets de position reçus ; son « client » ({@link TestClient}) confirme chaque téléportation après un délai,
 * envoie la position reçue, et un paquet de regard à chaque tick comme un client attaché (ce qui déclenche le renvoi vanilla au-delà
 * de 20 ticks sans confirmation). Maj passe par le vrai paquet d'entrée.
 *
 * <p>Vérifié à chaque tick après la descente (après la fin du tick de niveau), au moins 30 ticks après la dernière confirmation :
 * attaché au vaisseau et pas passager, aucun détachement imposé, position monde exacte à la pose courante, boîte libre et dans
 * l'intérieur de la cabine, plus aucune téléportation en attente après la dernière confirmation. Chaque cycle note son verdict au
 * journal ({@code [SeatExit]}), raison du détachement imposé comprise ; le test échoue à la fin si un cycle a échoué.
 */
public class SeatExitGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;
	/**
	 * Altitude du vol au-dessus de la structure (blocs) : loin du sol et des structures des autres tests ; chaque test vole 12 blocs
	 * au-dessus du précédent (les tests d'un lot tournent côte à côte, leurs cercles se recoupent).
	 */
	private static final int ALTITUDE = 40;
	private static final int LANE = 12;
	/** Poste de pilotage de la cabine (repère local), nez au nord : sortie à sa droite, à l'est. */
	private static final BlockPos SEAT = new BlockPos(3, 1, 3);
	/** Intérieur de la cabine (repère local) : coque d'un bloc tout autour. */
	private static final AABB INTERIOR = new AABB(1.0, 1.0, 1.0, 6.0, 5.0, 6.0);
	/** Ticks de vérification après la dernière confirmation. */
	private static final int WATCH_TICKS = 30;
	/** Délais de confirmation essayés en vol (ticks) ; 1 sert de témoin (confirmation avant l'attache). */
	private static final int[] DELAYS = {1, 2, 3, 5, 25};

	// --- Mise en place ---------------------------------------------------------------------------

	/** Cabine fermée 7 × 6 × 7 (coque d'un bloc), poste de pilotage en {@link #SEAT}, nez au nord. */
	private static ShipBlockStorage cabin() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 6, 5, 6)) {
			if (pos.getX() == 0 || pos.getX() == 6 || pos.getY() == 0 || pos.getY() == 5 || pos.getZ() == 0 || pos.getZ() == 6) {
				storage.setBlockState(pos, TopologyTests.armor());
			}
		}
		Cockpits.put(storage, SEAT, Direction.NORTH);
		return storage;
	}

	/** Connexion fictive qui garde les paquets de position et de maintien envoyés au joueur (ce que son client recevrait). */
	private static final class RecordingConnection extends Connection {
		final List<ClientboundPlayerPositionPacket> positions = new ArrayList<>();
		final List<Long> keepAlives = new ArrayList<>();

		RecordingConnection() {
			super(PacketFlow.SERVERBOUND);
		}

		@Override
		public void send(Packet<?> packet, @Nullable ChannelFutureListener listener, boolean flush) {
			if (packet instanceof ClientboundPlayerPositionPacket position) {
				positions.add(position);
			} else if (packet instanceof ClientboundKeepAlivePacket keepAlive) {
				keepAlives.add(keepAlive.getId());
			}
			super.send(packet, listener, flush);
		}
	}

	/**
	 * Client de test du joueur : relève chaque téléportation reçue ; {@link #delay} ticks après la première non confirmée, il les
	 * confirme toutes dans l'ordre (comme un client qui traite d'un coup les paquets retenus par un à-coup), chacune suivie d'un
	 * paquet {@code PosRot} à la cible reçue ; puis, à chaque tick, un paquet de regard, comme un client attaché ou assis.
	 */
	private static final class TestClient {
		final ServerPlayer player;
		final RecordingConnection connection;
		/** Délai (ticks) de la confirmation : 1, confirmée avant le tick suivant (solo sans charge). */
		int delay = 1;
		/** Confirmations retenues : rien n'est envoyé, regard compris (le client se tait). */
		boolean silent;
		private int read;
		private final List<ClientboundPlayerPositionPacket> pending = new ArrayList<>();
		private long firstPending;
		long lastConfirmTick = Long.MIN_VALUE;
		int lastId = -1;
		int received;
		/** Positions du joueur juste avant et juste après chaque confirmation (rien ne doit bouger : la cible suit la position serveur). */
		final List<Vec3[]> confirmations = new ArrayList<>();

		TestClient(ServerPlayer player, RecordingConnection connection) {
			this.player = player;
			this.connection = connection;
		}

		/**
		 * Tick de la connexion du joueur, comme le serveur le fait pour un vrai joueur après le tick des niveaux
		 * ({@code ServerConnectionListener#tick} : la connexion fictive n'y est pas inscrite) : tick du joueur ({@code doTick} : pose,
		 * délai d'embarquement…) et compteur de ticks de la connexion (renvoi vanilla d'une téléportation non confirmée). Les paquets de
		 * maintien reçus sont aussitôt rendus. À appeler en tête du tick du test.
		 */
		void serverTick() {
			player.connection.tick();
			for (long id : connection.keepAlives) {
				player.connection.handleKeepAlive(new ServerboundKeepAlivePacket(id));
			}
			connection.keepAlives.clear();
		}

		/** Paquets reçus depuis le dernier passage, relevés au tick {@code now} (après le tick des connexions). */
		void receive(long now) {
			while (read < connection.positions.size()) {
				ClientboundPlayerPositionPacket packet = connection.positions.get(read++);
				if (pending.isEmpty()) {
					firstPending = now;
				}
				pending.add(packet);
				lastId = packet.id();
				received++;
			}
		}

		/** Fin du tick {@code now} : confirmations dues (traitées avant le tick suivant), puis regard. */
		void tick(long now) {
			receive(now);
			if (!silent && !pending.isEmpty() && now >= firstPending + delay - 1) {
				for (ClientboundPlayerPositionPacket packet : pending) {
					Vec3 target = target(packet);
					Vec3 before = player.position();
					player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(packet.id()));
					confirmations.add(new Vec3[] {before, player.position()});
					player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.PosRot(target, player.getYRot(), player.getXRot(), false, false));
				}
				pending.clear();
				lastConfirmTick = now;
			}
			if (!silent) {
				player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Rot(player.getYRot(), player.getXRot(), false, false));
			}
			// Un renvoi déclenché par ce regard sera reçu au tick suivant.
		}

		/** Aucune téléportation reçue et pas encore confirmée. */
		boolean idle() {
			return read == connection.positions.size() && pending.isEmpty();
		}

		private Vec3 target(ClientboundPlayerPositionPacket packet) {
			Vec3 change = packet.change().position();
			Vec3 at = player.position();
			return new Vec3(packet.relatives().contains(Relative.X) ? at.x + change.x : change.x,
				packet.relatives().contains(Relative.Y) ? at.y + change.y : change.y, packet.relatives().contains(Relative.Z) ? at.z + change.z : change.z);
		}
	}

	/** Joueur fictif en survie, client chargé, dont la connexion garde les paquets de position (téléportation de connexion confirmée). */
	private static TestClient pilot(GameTestHelper helper) {
		return connect(helper, UUID.randomUUID(), null);
	}

	/**
	 * Comme {@link #pilot}, d'identifiant {@code id} (reconnexion d'un joueur parti). La téléportation de connexion est confirmée par
	 * l'identifiant reçu (le compteur d'une session laissée par un départ serait faux). {@code nest} (contre-revue, M4) : la prochaine
	 * fois que la position du joueur est posée par une téléportation ({@code teleportSetPosition}), une téléportation vers ce point
	 * y est imbriquée (comme un autre mod), puis le point est oublié.
	 */
	@SuppressWarnings("removal")
	private static TestClient connect(GameTestHelper helper, UUID id, Vec3 @Nullable [] nest) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(id, "test-seat-exit"), false);
		ServerPlayer player = new ServerPlayer(helper.getLevel().getServer(), helper.getLevel(), cookie.gameProfile(), cookie.clientInformation()) {
			@Override
			public GameType gameMode() {
				return GameType.SURVIVAL;
			}

			@Override
			public void teleportSetPosition(PositionMoveRotation destination, Set<Relative> relatives) {
				super.teleportSetPosition(destination, relatives);
				if (nest != null && nest[0] != null) {
					Vec3 to = nest[0];
					nest[0] = null;
					connection.teleport(to.x, to.y, to.z, getYRot(), getXRot());
				}
			}
		};
		RecordingConnection connection = new RecordingConnection();
		new EmbeddedChannel(connection);
		helper.getLevel().getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
		player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
		player.setGameMode(GameType.SURVIVAL);
		TestClient client = new TestClient(player, connection);
		client.receive(helper.getLevel().getGameTime());
		player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(client.lastId));
		client.pending.clear();
		return client;
	}

	private static void shift(ServerPlayer player, boolean down) {
		player.connection.handlePlayerInput(new ServerboundPlayerInputPacket(new Input(false, false, false, false, false, down, false)));
	}

	private static @Nullable Vec3 awaiting(ServerPlayer player) {
		return ((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$awaitingPosition();
	}

	/**
	 * Vol en cercle d'une cabine : vitesse horizontale {@code speed} (m/s) de cap {@code omega·t}, rotation {@code omega} (rad/s)
	 * autour de la verticale, imposées à chaque tick ; rayon {@code speed / omega}. L'altitude et l'assiette sont tenues (la
	 * cabine n'est pas symétrique : sa rotation autour de la verticale n'est pas un axe principal). Les chunks du cercle (et une marge)
	 * sont forcés et attendus avant le départ, libérés à la fin. Chaque test vole à sa propre altitude : les tests d'un lot tournent
	 * côte à côte.
	 */
	private static final class Flight {
		final GameTestHelper helper;
		final ShipEntity ship;
		final double speed;
		final double omega;
		final double altitude;
		final List<long[]> forced = new ArrayList<>();
		boolean ready;
		boolean flying;
		int waited;
		int steps;
		/** Lacet parcouru (radians, cumulé) et premier lacet : rotation observée, au journal. */
		double turned;
		double lastYaw = Double.NaN;
		final AABB area;

		Flight(GameTestHelper helper, double speed, double omega, int altitude) {
			this.helper = helper;
			this.speed = speed;
			this.omega = omega;
			ship = TopologyTests.spawn(helper, cabin(), new BlockPos(4, altitude, 4));
			this.altitude = ship.getTransform().position().y();
			Vec3 start = ship.position();
			double radius = omega > 0.0 ? speed / omega : 0.0;
			// Rotation positive autour de +y : l'avant (+x) tourne vers −z ; centre du cercle en z − rayon.
			area = new AABB(start.x - radius - 24.0, start.y - 8.0, start.z - 2.0 * radius - 24.0, start.x + radius + 24.0, start.y + 16.0,
				start.z + 24.0);
			ServerLevel level = helper.getLevel();
			for (int x = ((int) Math.floor(area.minX)) >> 4; x <= ((int) Math.floor(area.maxX)) >> 4; x++) {
				for (int z = ((int) Math.floor(area.minZ)) >> 4; z <= ((int) Math.floor(area.maxZ)) >> 4; z++) {
					level.setChunkForced(x, z, true);
					forced.add(new long[] {x, z});
				}
			}
		}

		/** Chunks forcés prêts (blocs, entités, simulation) ; sinon une courte pause laisse travailler les chargeurs. */
		boolean ready() {
			if (ready) {
				return true;
			}
			ServerLevel level = helper.getLevel();
			for (long[] chunk : forced) {
				int x = (int) chunk[0];
				int z = (int) chunk[1];
				if (level.getChunkSource().getChunkNow(x, z) == null || !level.areEntitiesLoaded(ChunkPos.pack(x, z))
					|| !level.isPositionEntityTicking(new BlockPos((x << 4) + 8, (int) ship.getY(), (z << 4) + 8))) {
					waited++;
					OrbitGameTests.letLoadersWork();
					return false;
				}
			}
			ready = true;
			return true;
		}

		/** Vitesses du tick suivant (à appeler à chaque tick une fois parti). */
		void steer() {
			if (!flying || ship.isRemoved()) {
				return;
			}
			double heading = omega * ShipPhysics.TICK_SECONDS * steps++;
			double climb = Mth.clamp((altitude - ship.getTransform().position().y()) * 4.0, -5.0, 5.0);
			ship.setVelocity(new Vector3d(speed * Math.cos(heading), climb, -speed * Math.sin(heading)));
			// Assiette tenue : le haut du vaisseau ramené vers le haut du monde (axe haut × vertical).
			Vector3d up = ship.getTransform().rotation().transform(new Vector3d(0.0, 1.0, 0.0), new Vector3d());
			Vector3d level = up.cross(new Vector3d(0.0, 1.0, 0.0), new Vector3d()).mul(5.0);
			ship.setAngularVelocity(new Vector3d(level.x, omega + level.y, level.z));
			Vector3d forward = ship.getTransform().rotation().transform(new Vector3d(1.0, 0.0, 0.0), new Vector3d());
			double yaw = Math.atan2(-forward.z, forward.x);
			if (!Double.isNaN(lastYaw)) {
				turned += Mth.wrapDegrees(Math.toDegrees(yaw - lastYaw));
			}
			lastYaw = yaw;
			if (!area.contains(ship.position())) {
				throw new IllegalStateException("montage : le vaisseau sort de la zone chargée : " + ship.position());
			}
		}

		/** Vitesse de lacet moyenne observée (rad/s) depuis le départ. */
		double observedOmega() {
			return steps > 1 ? Math.toRadians(turned) / ((steps - 1) * ShipPhysics.TICK_SECONDS) : 0.0;
		}

		void release() {
			for (long[] chunk : forced) {
				helper.getLevel().setChunkForced((int) chunk[0], (int) chunk[1], false);
			}
			ship.discard();
		}
	}

	// --- Vérifications ---------------------------------------------------------------------------

	/**
	 * Le joueur est-il à bord comme il le doit, au tick courant (après la fin du tick de niveau) ? Null si oui, sinon la première
	 * vérification qui échoue (raison du dernier détachement imposé comprise).
	 */
	private static @Nullable String aboard(TestClient client, ShipEntity ship, int forcedBefore, boolean settled) {
		ServerPlayer player = client.player;
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment == null || attachment.shipId != ship.getId()) {
			return "détaché (" + session.lastForcedReason + ", détachements imposés " + (session.forcedDetaches - forcedBefore) + ") en "
				+ player.position();
		}
		if (player.isPassenger()) {
			return "encore passager";
		}
		if (session.forcedDetaches != forcedBefore) {
			return "détachement imposé (" + session.lastForcedReason + ")";
		}
		Vec3 expected = AttachFrames.worldPosition(ship.getTransform(), attachment.feet, player.getEyeHeight());
		double error = player.position().distanceTo(expected);
		if (error > 1.0E-6) {
			return String.format(Locale.ROOT, "position monde à %.3e de la place d'ancrage (pieds locaux %s)", error, attachment.feet);
		}
		AABB box = AttachFrames.localBox(player, attachment.feet);
		if (!ShipLocalCollider.isFree(ship.getStorage(), box)) {
			return "boîte dans un bloc du vaisseau : pieds locaux " + attachment.feet;
		}
		if (!INTERIOR.inflate(1.0E-6).contains(box.minX, box.minY, box.minZ) || !INTERIOR.inflate(1.0E-6).contains(box.maxX - 1.0E-6, box.maxY - 1.0E-6,
			box.maxZ - 1.0E-6)) {
			return "hors de l'intérieur de la cabine : pieds locaux " + attachment.feet;
		}
		if (settled && awaiting(player) != null) {
			return "téléportation encore en attente après la dernière confirmation";
		}
		return null;
	}

	// --- Scénario des cycles ---------------------------------------------------------------------

	/**
	 * Un cycle de sortie : délai de confirmation {@code delay} ; Maj tenue jusqu'à la fin du cycle ({@code hold}, accroupi à bord) ou
	 * relâchée aussitôt descendu ; remise en selle forcée ({@code forced} : {@code reseatAfterTransit}) ou par clic après le délai
	 * d'embarquement vanilla ({@code trySeat}) ; {@code stacked} : remise en selle forcée alors que la téléportation de descente attend
	 * encore, puis nouvelle descente (identifiants empilés, tous confirmés d'un coup).
	 */
	private record Cycle(int delay, boolean hold, boolean forced, boolean stacked) {
	}

	private enum Phase { LOADING, SEATED, PRESSED, WATCH, RESEAT, DONE }

	/** Déroulé des cycles sur un vol : machine à états appelée à chaque tick (après le tick des connexions). */
	private static final class Scenario {
		final GameTestHelper helper;
		final Flight flight;
		final TestClient client;
		final List<Cycle> cycles;
		final String label;
		final List<String> report = new ArrayList<>();
		boolean red;
		Phase phase = Phase.LOADING;
		int index;
		long phaseTick;
		long exitTick;
		int forcedBefore;
		int stackStep;
		@Nullable String failure;
		long failureTick;

		Scenario(GameTestHelper helper, Flight flight, TestClient client, List<Cycle> cycles, String label) {
			this.helper = helper;
			this.flight = flight;
			this.client = client;
			this.cycles = cycles;
			this.label = label;
		}

		Cycle cycle() {
			return cycles.get(index);
		}

		void tick() {
			long now = helper.getLevel().getGameTime();
			client.serverTick();
			ServerPlayer player = client.player;
			ShipEntity ship = flight.ship;
			switch (phase) {
				case LOADING -> {
					if (flight.ready()) {
						helper.assertTrue(ship.trySeat(player, SEAT) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir");
						flight.flying = true;
						phase = Phase.SEATED;
						phaseTick = now + 5;
					}
				}
				case SEATED -> {
					helper.assertTrue(player.getVehicle() == ship, "montage : pilote pas assis au cycle " + index);
					if (now - phaseTick >= 3 && client.idle()) {
						client.delay = cycle().delay();
						forcedBefore = ServerShipAttachments.session(player).forcedDetaches;
						failure = null;
						stackStep = 0;
						shift(player, true);
						phase = Phase.PRESSED;
						phaseTick = now;
					}
				}
				case PRESSED -> {
					if (!player.isPassenger()) {
						exitTick = now;
						phase = Phase.WATCH;
						if (!cycle().hold() && !cycle().stacked()) {
							shift(player, false);
						}
					} else if (now - phaseTick > 5) {
						fail(now, "pas descendu du poste");
						phase = Phase.RESEAT;
					}
				}
				case WATCH -> watch(now);
				case RESEAT -> reseat(now);
				case DONE -> {
				}
			}
			flight.steer();
			if (phase != Phase.LOADING && phase != Phase.DONE) {
				client.tick(now);
			}
		}

		private void watch(long now) {
			ServerPlayer player = client.player;
			Cycle cycle = cycle();
			if (cycle.stacked() && stackStep < 3) {
				// Identifiants empilés : remise en selle forcée pendant l'attente de la descente, puis nouvelle descente.
				if (stackStep == 0) {
					shift(player, false);
					ServerShipAttachments.Session session = ServerShipAttachments.session(player);
					boolean attached = ShipAttachable.isAttached(player);
					helper.assertTrue(awaiting(player) != null, "montage : la descente n'attend plus sa confirmation");
					helper.assertTrue(flight.ship.reseatAfterTransit(player, SEAT), "montage : remise en selle refusée");
					// Remise en selle d'un joueur attaché : détachement imposé (téléportation de la montée), attendu.
					forcedBefore = session.forcedDetaches;
					if (!attached) {
						fail(now, "pas attaché avant la remise en selle (" + session.lastForcedReason + ")");
					}
					stackStep = 1;
				} else if (stackStep == 1) {
					shift(player, true);
					stackStep = 2;
				} else if (!player.isPassenger()) {
					exitTick = now;
					stackStep = 3;
				} else if (now - exitTick > 10) {
					fail(now, "pas redescendu du poste");
					phase = Phase.RESEAT;
				}
				return;
			}
			if (now > exitTick && failure == null) {
				boolean settled = client.idle() && client.lastConfirmTick >= exitTick && now > client.lastConfirmTick;
				String problem = aboard(client, flight.ship, forcedBefore, settled);
				if (problem != null) {
					fail(now, problem);
				}
			}
			boolean confirmed = client.idle() && client.lastConfirmTick >= exitTick;
			if (confirmed && now >= client.lastConfirmTick + 1 + WATCH_TICKS || now - exitTick > 40 + cycle.delay() + WATCH_TICKS) {
				if (!confirmed) {
					fail(now, "téléportation jamais confirmée");
				}
				report.add(String.format(Locale.ROOT, "d=%d : %s", cycle.delay(), failure == null ? "vert" : "ROUGE (" + failure + ")"));
				phase = Phase.RESEAT;
				phaseTick = now;
			}
		}

		private void reseat(long now) {
			ServerPlayer player = client.player;
			ShipEntity ship = flight.ship;
			shift(player, false);
			client.delay = 1;
			if (index + 1 >= cycles.size()) {
				phase = Phase.DONE;
				return;
			}
			Cycle cycle = cycle();
			player.setHealth(player.getMaxHealth());
			boolean seated;
			if (cycle.forced() || failure != null) {
				seated = ship.reseatAfterTransit(player, SEAT);
			} else if (now - exitTick < 62) {
				return;
			} else {
				seated = ship.trySeat(player, SEAT) == InteractionResult.SUCCESS;
				if (!seated && now - exitTick > 80) {
					helper.fail("remise en selle par clic refusée après " + (now - exitTick) + " ticks (cycle " + index + ")");
				}
			}
			if (seated) {
				index++;
				phase = Phase.SEATED;
				phaseTick = now;
			}
		}

		private void fail(long now, String problem) {
			if (failure == null) {
				failure = problem + " au tick +" + (now - exitTick);
				failureTick = now;
				red = true;
			}
		}

		/** Verdict des cycles, au journal ; le test échoue si un cycle a échoué. */
		void conclude() {
			helper.assertTrue(phase == Phase.DONE, "scénario inachevé : phase " + phase + ", cycle " + index + " (chargement : " + flight.waited
				+ " attentes)");
			String summary = String.format(Locale.ROOT, "[SeatExit] %s (lacet observé %.2f rad/s) : %s", label, flight.observedOmega(),
				String.join(" ; ", report));
			SpaceCraft.LOGGER.info(summary);
			helper.assertTrue(!red, summary);
		}
	}

	/**
	 * Lance les {@code cycles} sur une cabine en vol à {@code speed} m/s et {@code omega} rad/s, puis conclut au tick {@code end}
	 * (joueur retiré, vaisseau et chunks libérés).
	 */
	private static void fly(GameTestHelper helper, double speed, double omega, int lane, List<Cycle> cycles, String label, int end) {
		Flight flight = new Flight(helper, speed, omega, ALTITUDE + LANE * lane);
		TestClient client = pilot(helper);
		Scenario scenario = new Scenario(helper, flight, client, cycles, label);
		helper.onEachTick(scenario::tick);
		helper.runAfterDelay(end, () -> {
			try {
				scenario.conclude();
			} finally {
				remove(helper, client.player);
				flight.release();
			}
			helper.succeed();
		});
	}

	private static void remove(GameTestHelper helper, ServerPlayer player) {
		player.disconnect();
		helper.getLevel().getServer().getPlayerList().remove(player);
	}

	private static List<Cycle> inFlightCycles() {
		List<Cycle> cycles = new ArrayList<>();
		for (int delay : DELAYS) {
			cycles.add(new Cycle(delay, false, true, false));
		}
		return cycles;
	}

	// --- Tests de la faille -------------------------------------------------------------------------

	/** 10 m/s en virage (0,5 rad/s, rayon 20) : sortie de poste avec une confirmation à 1, 2, 3, 5 et 25 ticks. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 700)
	public void seatExitInFlightAt10StaysAboard(GameTestHelper helper) {
		fly(helper, 10.0, 0.5, 0, inFlightCycles(), "10 m/s", 680);
	}

	/** 50 m/s en virage (1,5 rad/s, rayon 33) : comme à 10 m/s. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 700)
	public void seatExitInFlightAt50StaysAboard(GameTestHelper helper) {
		fly(helper, 50.0, 1.5, 1, inFlightCycles(), "50 m/s", 680);
	}

	/** 100 m/s en virage (2,5 rad/s, rayon 40) : comme à 10 m/s. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 700)
	public void seatExitInFlightAt100StaysAboard(GameTestHelper helper) {
		fly(helper, 100.0, 2.5, 2, inFlightCycles(), "100 m/s", 680);
	}

	/**
	 * Maj tenue (50 m/s en virage) : cinq cycles réalistes, Maj relâchée, clic sur le poste après le délai d'embarquement vanilla
	 * (60 ticks), Maj pressée et tenue jusqu'à la fin du cycle (accroupi à bord) ; confirmations à 1, 2, 3, 5 et 8 ticks.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 1000)
	public void repeatedSeatExitsWithShiftHeldStayAboard(GameTestHelper helper) {
		List<Cycle> cycles = new ArrayList<>();
		for (int delay : new int[] {1, 2, 3, 5, 8}) {
			cycles.add(new Cycle(delay, true, false, false));
		}
		fly(helper, 50.0, 1.5, 3, cycles, "Maj tenue, 50 m/s", 980);
	}

	/**
	 * Identifiants empilés (100 m/s en virage) : remise en selle forcée alors que la téléportation de descente attend encore, puis
	 * nouvelle descente ; les trois téléportations (descente, montée, descente) sont confirmées d'un coup, 5 ticks après la première.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 500)
	public void stackedSeatExitTeleportsStayAboard(GameTestHelper helper) {
		fly(helper, 100.0, 2.5, 4, List.of(new Cycle(5, false, true, true)), "identifiants empilés, 100 m/s", 480);
	}

	// --- Tests génériques du correctif -------------------------------------------------------------

	/**
	 * Attache imposée d'un joueur dont la téléportation attend encore (restauration, réapparition, transit) : à 50 m/s en virage, le
	 * joueur est téléporté à bord puis attaché dans le même tick ; sa confirmation arrive 4 ticks plus tard. Il reste attaché, sans
	 * détachement imposé, à sa place d'ancrage.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 400)
	public void serverAttachAbsorbsPendingTeleport(GameTestHelper helper) {
		pendingAttach(helper, 4, false, 5, "attache imposée, confirmation à 4 ticks");
	}

	/**
	 * Renvoi vanilla (plus de 20 ticks sans confirmation, paquets de regard à chaque tick) d'un joueur attaché : il reste attaché, et
	 * le compteur de téléportations suit l'identifiant vanilla ; la confirmation du renvoi est acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 400)
	public void followedTeleportResendKeepsAttachment(GameTestHelper helper) {
		pendingAttach(helper, 26, true, 6, "renvoi vanilla, confirmation à 26 ticks");
	}

	/**
	 * Téléportation puis attache imposée sur une cabine à 50 m/s en virage, client confirmant après {@code delay} ticks ; avec
	 * {@code resend}, le renvoi vanilla doit avoir eu lieu, et le compteur de téléportations de la session suit l'identifiant vanilla.
	 */
	private static void pendingAttach(GameTestHelper helper, int delay, boolean resend, int lane, String label) {
		Flight flight = new Flight(helper, 50.0, 1.5, ALTITUDE + LANE * lane);
		TestClient client = pilot(helper);
		ServerPlayer player = client.player;
		Vec3 feet = new Vec3(4.5, 1.0, 3.5);
		long[] attachTick = {-1L};
		int[] flown = {0};
		int[] forcedBefore = {0};
		int[] receivedAtAttach = {0};
		String[] failure = {null};
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			client.serverTick();
			if (!flight.ready()) {
				return;
			}
			flight.flying = true;
			if (attachTick[0] < 0L) {
				// Cinq ticks de vol d'abord : l'historique des poses montre le mouvement.
				if (++flown[0] < 6) {
					flight.steer();
					client.tick(now);
					return;
				}
				Vec3 world = AttachFrames.worldPosition(flight.ship.getTransform(), feet, player.getEyeHeight());
				player.connection.teleport(world.x, world.y, world.z, 0.0F, 0.0F);
				helper.assertTrue(ServerShipAttachments.serverAttach(player, flight.ship, feet, 0.0F, 0.0F), "montage : attache imposée refusée");
				helper.assertTrue(awaiting(player) != null, "montage : téléportation pas en attente");
				attachTick[0] = now;
				forcedBefore[0] = ServerShipAttachments.session(player).forcedDetaches;
				client.delay = delay;
				client.receive(now);
				receivedAtAttach[0] = client.received;
			} else if (failure[0] == null) {
				// Renvoi fait au tick précédent (paquet de regard) : relevé avant de comparer les identifiants.
				client.receive(now);
				boolean settled = client.idle() && client.lastConfirmTick >= attachTick[0] && now > client.lastConfirmTick;
				String problem = aboard(client, flight.ship, forcedBefore[0], settled);
				if (problem == null && resend && client.received > receivedAtAttach[0]
					&& ServerShipAttachments.session(player).teleports != client.lastId) {
					problem = "compteur de téléportations " + ServerShipAttachments.session(player).teleports + " au lieu de l'identifiant vanilla "
						+ client.lastId;
				}
				if (problem != null) {
					failure[0] = problem + " au tick +" + (now - attachTick[0]);
				}
			}
			flight.steer();
			client.tick(now);
		});
		helper.runAfterDelay(380, () -> {
			try {
				helper.assertTrue(attachTick[0] > 0L, "montage : chunks jamais prêts (" + flight.waited + " attentes)");
				helper.assertTrue(client.lastConfirmTick >= attachTick[0], "montage : jamais confirmée");
				if (resend) {
					helper.assertTrue(client.received > receivedAtAttach[0], "montage : aucun renvoi vanilla");
				}
				String summary = "[SeatExit] " + label + " : " + (failure[0] == null ? "vert" : "ROUGE (" + failure[0] + ")");
				SpaceCraft.LOGGER.info(summary);
				helper.assertTrue(failure[0] == null, summary);
			} finally {
				remove(helper, player);
				flight.release();
			}
			helper.succeed();
		});
	}

	/**
	 * Détachement annoncé par le client pendant qu'une téléportation attend (cabine à 50 m/s en virage) : attaché avec une
	 * téléportation en attente (téléporté puis attaché dans le même tick), il se détache 2 ticks plus tard, à la pose du tick
	 * précédent (son retard), 0,1 bloc au-dessus du plancher (aucun contact : départ non corrigé) ; sa confirmation arrive juste
	 * après, avant toute fin de tick (le garde des coques n'a encore rien poussé). La confirmation ne le déplace pas : il reste au
	 * point de détachement, jamais ramené au dernier placement à bord ni à la cible d'origine.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 400)
	public void detachWhileTeleportPendingKeepsDetachPoint(GameTestHelper helper) {
		Flight flight = new Flight(helper, 50.0, 1.5, ALTITUDE + LANE * 7);
		TestClient client = pilot(helper);
		ServerPlayer player = client.player;
		Vec3 feet = new Vec3(4.5, 1.1, 3.5);
		long[] attachTick = {-1L};
		int[] flown = {0};
		Vec3[] lastPlacement = {null};
		Vec3[] detachPoint = {null};
		Vec3[] sent = {null};
		int[] confirmationsBefore = {0};
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			client.serverTick();
			if (!flight.ready()) {
				return;
			}
			flight.flying = true;
			if (attachTick[0] < 0L) {
				if (++flown[0] < 6) {
					flight.steer();
					client.tick(now);
					return;
				}
				Vec3 world = AttachFrames.worldPosition(flight.ship.getTransform(), feet, player.getEyeHeight());
				player.connection.teleport(world.x, world.y, world.z, 0.0F, 0.0F);
				sent[0] = world;
				helper.assertTrue(ServerShipAttachments.serverAttach(player, flight.ship, feet, 0.0F, 0.0F), "montage : attache imposée refusée");
				attachTick[0] = now;
				// Confirmation au tick + 2, juste après le détachement annoncé.
				client.delay = 3;
				confirmationsBefore[0] = client.confirmations.size();
			} else if (now == attachTick[0] + 2) {
				helper.assertTrue(ShipAttachable.isAttached(player), "montage : détaché avant le détachement annoncé");
				helper.assertTrue(awaiting(player) != null, "montage : téléportation plus en attente");
				lastPlacement[0] = player.position();
				int teleports = client.connection.positions.size();
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), -1, now - 1.0,
					ShipAttachable.of(player).feet, Vec3.ZERO, 0.0F, 0.0F, 0));
				helper.assertTrue(!ShipAttachable.isAttached(player), "montage : détachement annoncé refusé");
				helper.assertValueEqual(client.connection.positions.size(), teleports, "montage : départ corrigé (téléportation)");
				detachPoint[0] = player.position();
			}
			flight.steer();
			client.tick(now);
		});
		helper.runAfterDelay(380, () -> {
			try {
				helper.assertTrue(attachTick[0] > 0L, "montage : chunks jamais prêts (" + flight.waited + " attentes)");
				// La première confirmation qui suit l'attache : celle du tick + 2 (les suivantes répondent aux poussées du garde).
				helper.assertTrue(client.confirmations.size() > confirmationsBefore[0], "montage : jamais confirmée");
				Vec3[] confirmation = client.confirmations.get(confirmationsBefore[0]);
				helper.assertTrue(confirmation[0].equals(detachPoint[0]), "montage : déplacé avant la confirmation");
				double moved = confirmation[1].distanceTo(confirmation[0]);
				String summary = String.format(Locale.ROOT, "[SeatExit] détachement pendant l'attente : la confirmation déplace le joueur de %.3f bloc "
					+ "(arrivée à %.3f du dernier placement, %.3f de la cible envoyée ; point de détachement à %.3f du dernier placement)", moved,
					confirmation[1].distanceTo(lastPlacement[0]), confirmation[1].distanceTo(sent[0]), detachPoint[0].distanceTo(lastPlacement[0]));
				SpaceCraft.LOGGER.info(summary);
				helper.assertTrue(detachPoint[0].distanceTo(lastPlacement[0]) > 0.1, "montage : détaché au dernier placement : " + summary);
				helper.assertTrue(moved < 1.0E-9, summary);
			} finally {
				remove(helper, player);
				flight.release();
			}
			helper.succeed();
		});
	}

	/**
	 * Une vraie téléportation d'un joueur attaché, alors qu'une autre attend encore sa confirmation, le détache toujours
	 * ({@code TELEPORT}), juste après un vrai renvoi vanilla sur la même connexion (contre-revue, M1 : plus de 20 ticks sans
	 * confirmation, un paquet de regard par tick ; le drapeau de C3l passe à vrai pendant le renvoi, qui ne détache pas) : vers un
	 * autre point ; vers le même point avec des composantes relatives ({@code teleportTo} : élan et rotation relatifs) ; rotation
	 * relative seule ; vers une autre dimension ({@code teleport(TeleportTransition)}, le Nether). Le renvoi n'ouvre aucun trou.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 220)
	public void realTeleportWhileAttachedStillDetaches(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cabin(), new BlockPos(4, 2, 4));
		TestClient client = pilot(helper);
		ServerPlayer player = client.player;
		Vec3 feet = new Vec3(4.5, 1.0, 3.5);
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		List<Consumer<ServerPlayer>> teleports = List.of(
			p -> p.connection.teleport(p.getX() + 3.0, p.getY(), p.getZ(), 0.0F, 0.0F),
			p -> p.teleportTo(p.getX(), p.getY(), p.getZ()),
			p -> p.connection.teleport(new PositionMoveRotation(p.position(), Vec3.ZERO, 0.0F, 0.0F), Relative.ROTATION),
			p -> p.teleport(new TeleportTransition(nether, new Vec3(p.getX(), 64.0, p.getZ()), Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING)));
		int[] index = {0};
		long[] attachTick = {-1L};
		int[] receivedAtAttach = {0};
		List<String> report = new ArrayList<>();
		// Jamais confirmée : le client se contente d'envoyer son regard, le renvoi vanilla arrive au bout de 21 ticks.
		client.delay = 100_000;
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			if (index[0] >= teleports.size()) {
				return;
			}
			client.serverTick();
			int i = index[0];
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			if (attachTick[0] < 0L) {
				Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
				player.connection.teleport(world.x, world.y, world.z, 0.0F, 0.0F);
				helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "montage : attache imposée refusée (" + i + ")");
				helper.assertTrue(awaiting(player) != null, "montage : téléportation pas en attente (" + i + ")");
				attachTick[0] = now;
				client.receive(now);
				receivedAtAttach[0] = client.received;
				return;
			}
			client.tick(now);
			client.receive(now);
			if (client.received == receivedAtAttach[0]) {
				helper.assertTrue(now - attachTick[0] <= 30, "montage : aucun renvoi vanilla en 30 ticks (" + i + ")");
				return;
			}
			// Renvoi reçu : toujours attaché, le compteur suit l'identifiant vanilla.
			helper.assertTrue(ShipAttachable.isAttached(player), "détaché par le renvoi vanilla (" + i + ") : " + session.lastForcedReason);
			helper.assertValueEqual(session.teleports, client.lastId, "compteur de téléportations après le renvoi (" + i + ")");
			int forced = session.forcedDetaches;
			teleports.get(i).accept(player);
			helper.assertTrue(!ShipAttachable.isAttached(player), "attaché après une vraie téléportation qui suit un renvoi (" + i + ")");
			helper.assertValueEqual(session.forcedDetaches, forced + 1, "détachements imposés (" + i + ")");
			helper.assertValueEqual(session.lastForcedReason, ServerShipAttachments.Reason.TELEPORT, "raison du détachement (" + i + ")");
			report.add(i + " : renvoi " + (now - attachTick[0]) + " ticks après l'attache, puis détaché (" + session.lastForcedReason + ")");
			index[0]++;
			attachTick[0] = -1L;
		});
		helper.runAfterDelay(200, () -> {
			try {
				helper.assertValueEqual(index[0], teleports.size(), "cas faits");
				helper.assertTrue(player.level() == nether, "pas passé dans le Nether");
				SpaceCraft.LOGGER.info("[SeatExit] vraies téléportations après un renvoi : {}", String.join(" ; ", report));
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Contre-revue du treizième passage -----------------------------------------------------------

	/**
	 * C1 : un pilote se déconnecte assis (départ dans l'ordre du jeu : {@code disconnect}, puis le retrait de la liste, dont
	 * l'écouteur de départ le fait descendre du poste). Rien ne lui recrée de session après son départ (comme le cavalier,
	 * {@code disconnectingRiderLeavesNoSession}, M-10.1) ; reconnecté 5 ticks plus tard, loin du vaisseau toujours chargé (même
	 * identifiant), il n'y est jamais attaché : la sortie de poste programmée par la descente d'un joueur parti ne se rejoue pas.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void disconnectedPilotIsNotAttachedOnReconnect(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cabin(), new BlockPos(4, 2, 4));
		TestClient client = pilot(helper);
		ServerPlayer player = client.player;
		TestClient[] back = {null};
		String[] left = {null};
		Vec3 spot = helper.absoluteVec(new Vec3(14.5, 3.0, 1.5));
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			TestClient current = back[0] != null ? back[0] : player.hasDisconnected() ? null : client;
			if (current != null) {
				current.serverTick();
				current.tick(now);
			}
		});
		helper.runAfterDelay(1, () -> helper.assertTrue(ship.trySeat(player, SEAT) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir"));
		helper.runAfterDelay(8, () -> {
			helper.assertTrue(player.getVehicle() == ship && client.idle(), "montage : pas assis, ou téléportation non confirmée");
			remove(helper, player);
			helper.assertTrue(player.hasDisconnected() && !player.isPassenger(), "montage : toujours assis ou connecté");
			left[0] = ServerShipAttachments.existingSession(player) == null ? "aucune session après le départ" : "SESSION RECRÉÉE après le départ";
		});
		helper.runAfterDelay(13, () -> {
			back[0] = connect(helper, player.getUUID(), null);
			back[0].player.snapTo(spot.x, spot.y, spot.z, 0.0F, 0.0F);
		});
		helper.runAfterDelay(30, () -> {
			ServerPlayer again = back[0].player;
			try {
				ShipAttachment attachment = ShipAttachable.of(again);
				double moved = again.position().distanceTo(spot);
				String summary = String.format(Locale.ROOT, "[SeatExit] pilote parti assis : %s ; reconnecté : %s, à %.3f bloc de son point d'arrivée",
					left[0], attachment == null ? "pas attaché" : "ATTACHÉ au vaisseau " + attachment.shipId + " (pieds locaux " + attachment.feet + ")", moved);
				SpaceCraft.LOGGER.info(summary);
				helper.assertTrue(left[0].startsWith("aucune") && attachment == null && moved < 1.0E-6, summary);
			} finally {
				remove(helper, again);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * I1 : une vraie téléportation dans le tick d'une sortie de poste programmée (après la descente, avant la fin du tick de niveau)
	 * l'emporte : le joueur finit à sa destination, jamais rattaché au vaisseau. Un pilote par cas, assis puis descendu :
	 * téléportation d'une transition dans le même niveau (une perle), puis par la connexion (un autre mod).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void realTeleportInTheTickOfASeatExitWins(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cabin(), new BlockPos(4, 2, 4));
		List<BiConsumer<ServerPlayer, Vec3>> teleports = List.of(
			(p, to) -> p.teleport(new TeleportTransition(p.level(), to, Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING)),
			(p, to) -> p.connection.teleport(to.x, to.y, to.z, 0.0F, 0.0F));
		List<String> report = new ArrayList<>();
		boolean[] red = {false};
		for (int i = 0; i < teleports.size(); i++) {
			int index = i;
			Vec3 destination = helper.absoluteVec(new Vec3(14.5, 3.0, 1.5 + 2.0 * i));
			TestClient[] client = {null};
			helper.runAfterDelay(2 + 12 * i, () -> {
				client[0] = pilot(helper);
				helper.assertTrue(ship.trySeat(client[0].player, SEAT) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir (" + index + ")");
			});
			helper.runAfterDelay(6 + 12 * i, () -> {
				ServerPlayer player = client[0].player;
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				int forced = session.forcedDetaches;
				player.stopRiding();
				helper.assertTrue(!player.isPassenger() && !ShipAttachable.isAttached(player), "montage : pas descendu (" + index + ")");
				teleports.get(index).accept(player, destination);
				helper.assertTrue(player.position().distanceTo(destination) < 1.0E-9, "montage : pas téléporté (" + index + ")");
				helper.assertValueEqual(session.forcedDetaches, forced, "montage : détachement imposé (" + index + ")");
			});
			helper.runAfterDelay(7 + 12 * i, () -> {
				ServerPlayer player = client[0].player;
				ShipAttachment attachment = ShipAttachable.of(player);
				double off = player.position().distanceTo(destination);
				boolean ok = attachment == null && off < 1.0E-9;
				red[0] |= !ok;
				report.add(String.format(Locale.ROOT, "%d : %s, à %.3f bloc de la destination", index,
					attachment == null ? "pas attaché" : "RATTACHÉ au vaisseau (pieds locaux " + attachment.feet + ")", off));
				remove(helper, player);
			});
		}
		helper.runAfterDelay(40, () -> {
			try {
				String summary = "[SeatExit] vraie téléportation dans le tick d'une sortie de poste : " + String.join(" ; ", report);
				SpaceCraft.LOGGER.info(summary);
				helper.assertValueEqual(report.size(), teleports.size(), "cas faits");
				helper.assertTrue(!red[0], summary);
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * M4 : une téléportation imbriquée par un autre mod pendant le renvoi vanilla d'un joueur attaché (ici depuis
	 * {@code teleportSetPosition}, entre la tête et le retour du renvoi) est une vraie téléportation : détaché ({@code TELEPORT}) à sa
	 * destination. Seul le renvoi lui-même est absorbé (le drapeau de C3l est consommé à sa tête).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void teleportNestedInAResendStillDetaches(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cabin(), new BlockPos(4, 2, 4));
		Vec3[] nest = {null};
		TestClient client = connect(helper, UUID.randomUUID(), nest);
		ServerPlayer player = client.player;
		Vec3 feet = new Vec3(4.5, 1.0, 3.5);
		Vec3 destination = helper.absoluteVec(new Vec3(14.5, 3.0, 1.5));
		long[] attachTick = {-1L};
		String[] verdict = {null};
		client.delay = 100_000;
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			client.serverTick();
			if (verdict[0] != null) {
				return;
			}
			if (attachTick[0] < 0L) {
				Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
				player.connection.teleport(world.x, world.y, world.z, 0.0F, 0.0F);
				helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "montage : attache imposée refusée");
				attachTick[0] = now;
				client.receive(now);
				// Armé : la prochaine téléportation est le renvoi vanilla (joueur attaché, vaisseau au repos : rien d'autre).
				nest[0] = destination;
				return;
			}
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			int forced = session.forcedDetaches;
			client.tick(now);
			if (nest[0] != null) {
				helper.assertTrue(now - attachTick[0] <= 30, "montage : aucun renvoi vanilla en 30 ticks");
				return;
			}
			ShipAttachment attachment = ShipAttachable.of(player);
			verdict[0] = String.format(Locale.ROOT, "%s (détachements imposés %d, raison %s), à %.3f bloc de la destination, renvoi %d ticks après l'attache",
				attachment == null ? "détaché" : "TOUJOURS ATTACHÉ", session.forcedDetaches - forced, session.lastForcedReason,
				player.position().distanceTo(destination), now - attachTick[0]);
			helper.assertTrue(attachment == null && session.forcedDetaches == forced + 1 && session.lastForcedReason == ServerShipAttachments.Reason.TELEPORT
				&& player.position().distanceTo(destination) < 1.0E-9, "[SeatExit] téléportation imbriquée dans un renvoi : " + verdict[0]);
		});
		helper.runAfterDelay(50, () -> {
			try {
				helper.assertTrue(verdict[0] != null, "montage : renvoi jamais fait");
				SpaceCraft.LOGGER.info("[SeatExit] téléportation imbriquée dans un renvoi : {}", verdict[0]);
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * M5 : l'attache de fin de tick échoue (sa case est occupée : deux blocs posés à la place de sortie dans le tick de la descente) ;
	 * le joueur reste au point de sortie de la descente, dans la cabine qui vole en virage à 10 m/s (0,5 rad/s). Son client se tait
	 * ensuite (ni confirmation ni paquet : le garde seul). Le garde des coques le rattrape : la paroi qui arrive le pousse, et aucune
	 * poussée ne lui fait changer de côté d'une paroi. À chaque tick, à la pose où sa position est jugée, le centre de sa boîte est
	 * dans l'enveloppe de la cabine (7 × 6 × 7) ou dehors ; il ne passe de l'un à l'autre qu'en restant à sa place (écrasé ou coincé,
	 * sans sortie valide : la coque passe sur lui, règle de l'écrasement, jamais dans le vaisseau). Le vol en cercle ramène ensuite la
	 * cabine sur lui, du dehors. Au-delà de 32 m/s, une paroi d'un bloc passe entre deux échantillons (limite commune au client et au
	 * serveur, docs/P3_DESIGN.md §20.3).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 400)
	public void failedSeatExitAttachIsCaughtByTheHullGuard(GameTestHelper helper) {
		Flight flight = new Flight(helper, 10.0, 0.5, ALTITUDE + LANE * 8);
		TestClient client = pilot(helper);
		ServerPlayer player = client.player;
		ShipEntity ship = flight.ship;
		long[] seatedTick = {-1L};
		long[] exitTick = {-1L};
		int[] pushesBefore = {0};
		int[] checked = {0};
		Vec3[] previous = {null};
		long[] firstOutside = {-1L};
		Boolean[] wasInside = {null};
		String[] failure = {null};
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			client.serverTick();
			if (!flight.ready()) {
				return;
			}
			if (seatedTick[0] < 0L) {
				helper.assertTrue(ship.trySeat(player, SEAT) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir");
				flight.flying = true;
				seatedTick[0] = now;
			} else if (exitTick[0] < 0L && now - seatedTick[0] >= 8 && client.idle()) {
				player.stopRiding();
				helper.assertTrue(!player.isPassenger(), "montage : pas descendu");
				// Place de sortie occupée avant la fin du tick suivant (pose courante : celle de la descente).
				BlockPos cell = BlockPos.containing(ship.getTransform().toLocal(player.position().add(0.0, 0.5, 0.0)));
				helper.assertTrue(ship.getStorage().getBlockState(cell).isAir() && ship.getStorage().getBlockState(cell.above()).isAir(),
					"montage : place de sortie pas libre " + cell);
				ship.setBlockState(cell, TopologyTests.armor());
				ship.setBlockState(cell.above(), TopologyTests.armor());
				client.silent = true;
				exitTick[0] = now;
				pushesBefore[0] = ServerShipAttachments.session(player).hullPushes;
			} else if (exitTick[0] >= 0L && failure[0] == null) {
				if (now == exitTick[0] + 1) {
					helper.assertTrue(!ShipAttachable.isAttached(player), "montage : attaché malgré la place occupée");
				}
				double tick = HullGuard.judgedPositionTick(player);
				ShipTransform pose = Double.isNaN(tick) ? null : ship.poseHistory().at(tick);
				if (pose != null) {
					checked[0]++;
					Vec3 center = pose.toLocal(player.getBoundingBox().getCenter());
					// Profondeur dans l'enveloppe de la cabine : négative au-delà d'une paroi.
					double depth = Math.min(Math.min(Math.min(center.x, 7.0 - center.x), Math.min(center.y, 6.0 - center.y)),
						Math.min(center.z, 7.0 - center.z));
					boolean inside = depth > 0.0;
					if (!inside && firstOutside[0] < 0L) {
						firstOutside[0] = now;
					}
					// Changer de côté d'une paroi n'est permis qu'en restant à sa place (la coque passe sur un joueur écrasé ou coincé).
					if (wasInside[0] != null && inside != wasInside[0] && previous[0] != null && !player.position().equals(previous[0])) {
						failure[0] = String.format(Locale.ROOT, "déplacé %s la cabine au tick +%d (centre local %s à la pose jugée %.1f)",
							inside ? "dans" : "hors de", now - exitTick[0], center, tick);
					}
					wasInside[0] = inside;
				}
				previous[0] = player.position();
			}
			flight.steer();
			client.tick(now);
		});
		helper.runAfterDelay(380, () -> {
			try {
				helper.assertTrue(exitTick[0] > 0L && helper.getLevel().getGameTime() - exitTick[0] >= 80,
					"montage : descente trop tardive (chargement : " + flight.waited + " attentes)");
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				int pushes = session.hullPushes - pushesBefore[0];
				String summary = String.format(Locale.ROOT,
					"[SeatExit] attache de sortie refusée, 10 m/s : %s ; %d ticks vérifiés, %d poussées du garde, coincé %d, écrasé %d ; %s",
					failure[0] == null ? "jamais poussé au travers d'une paroi" : "ROUGE (" + failure[0] + ")", checked[0], pushes, session.hullPinned,
					session.hullCrushTicks, firstOutside[0] < 0L ? "toujours dans la cabine"
						: "laissé sur place par la coque à partir du tick +" + (firstOutside[0] - exitTick[0]) + " (écrasé ou coincé)");
				SpaceCraft.LOGGER.info(summary);
				helper.assertTrue(failure[0] == null && checked[0] > 0 && pushes > 0, summary);
				helper.assertTrue(firstOutside[0] < 0L || session.hullCrushTicks + session.hullPinned > 0, "sorti de la cabine sans écrasement : " + summary);
			} finally {
				remove(helper, player);
				flight.release();
			}
			helper.succeed();
		});
	}
}
