package com.spacecraft.test;

import com.spacecraft.network.payload.ShipViewPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.HullGuard;
import com.spacecraft.ship.attach.HullPath;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipEntityCollisions;
import com.spacecraft.ship.attach.ShipPoseHistory;
import com.spacecraft.ship.attach.ShipPusher;
import com.spacecraft.ship.math.PoseTimeline;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Client honnête simulé avec la vraie tête de lecture des poses ({@link PoseTimeline}, celle de {@code ClientShipState} ; audit du
 * 2026-12-05, 1.H2, septième passage, I1), pour un joueur fictif non attaché, sans gravité.
 * <ul>
 *   <li>Le serveur « diffuse » à chaque tick la pose de chaque vaisseau suivi : l'entrée de son historique du tick, comme
 *       {@code ShipSync.broadcastPose} (sans l'arrondi du paquet). Un vaisseau n'est suivi qu'à partir de son tick de suivi
 *       ({@code trackedFrom}, en ticks de simulation) : nouvellement suivi, sa première pose est tenue, puis interpolée.</li>
 *   <li>Chaque instantané arrive après un retard (motif {@code snapshotDelays}, en ticks serveur, cyclique), dans l'ordre d'envoi
 *       (comme TCP : un paquet en retard retient les suivants, qui arrivent ensuite en rafale). Au-delà du retard d'interpolation, la
 *       tête extrapole, puis fige.</li>
 *   <li>Chaque tick serveur compte un nombre de ticks client (motif {@code clientTicks}, cyclique) : plus d'un, le serveur tourne sous
 *       20 TPS, la tête prend de l'avance, extrapole, fige, puis se recale en arrière ({@link PoseTimeline#resyncs}).</li>
 *   <li>À chaque tick client : avance des têtes ; poussée hors de chaque coque à la pose échantillonnée, sortie libre dans le monde
 *       ({@link HullPath#exit}, comme {@code ShipPusher.exit} chez le client) ; pas (monde, puis collision M1 aux mêmes poses) ; vue
 *       annoncée (tick effectif, durée d'extrapolation, recalages : {@code ClientHullView}) et paquet {@code Pos}, livrés au serveur
 *       {@code uplink} ticks serveur plus tard.</li>
 *   <li>Huitième passage (I-4) : la vue n'annonce, comme {@code ClientHullView}, que les vaisseaux à moins de
 *       {@link AttachSettings#hullViewRadius} blocs, au plus {@link AttachSettings#hullViewMaxEntries}, ceux qui bougent d'abord, puis
 *       les plus proches. En option ({@link #heartbeats}), un vaisseau au repos n'est diffusé qu'une fois par seconde (battement de
 *       {@code ShipEntity#afterPhysics}) ; ({@link #splitEvery}) une paire sur n est coupée : la vue arrive, sa position au tick
 *       serveur suivant.</li>
 *   <li>Neuvième passage : mémoire de l'écrasement par vaisseau, comme {@code ClientAttachment} ({@link HullPath.Crush}) ; les
 *       autres vaisseaux sont des obstacles à leur pose échantillonnée, comme {@code ClientHullView#poseOf}.</li>
 * </ul>
 * Chaque position livrée doit être acceptée au bit près.
 */
final class TimelineClientSim {
	private final GameTestHelper helper;
	final ServerPlayer player;
	private final List<ShipEntity> ships = new ArrayList<>();
	private final List<Integer> trackedFrom = new ArrayList<>();
	private final List<PoseTimeline> timelines = new ArrayList<>();
	/** Pose de chaque vaisseau au tick client précédent (null : pas encore vu), comme {@code ClientShipState#previousTransform}. */
	private final List<@Nullable ShipTransform> previousPoses = new ArrayList<>();
	private final int[] snapshotDelays;
	private final int[] clientTicks;
	private final int uplink;
	private final ArrayDeque<InFlight> downlink = new ArrayDeque<>();
	private final ArrayDeque<Pending> queue = new ArrayDeque<>();
	/** Pieds du client. */
	Vec3 feet;
	private int index;
	private long lastArrival = Long.MIN_VALUE;
	/** Positions livrées, et celles que le serveur n'a pas reprises au bit près. */
	int delivered;
	int corrected;
	/** Poussées appliquées par le client simulé. */
	int pushes;
	/** Échantillons extrapolés ; tenus (tête avant le plus ancien instantané), par vaisseau ; ticks client. */
	int extrapolated;
	private final List<int[]> held = new ArrayList<>();
	int clientTickCount;
	private final int teleportsAtStart;
	private final int refusalsAtStart;
	private final int pushesAtStart;
	private final int crushAtStart;
	private @Nullable String firstCorrection;
	/** Vaisseaux au repos diffusés une fois par seconde seulement (et à chaque tick où leur pose change). */
	boolean heartbeats;
	/** Une paire sur {@code splitEvery} (0 : aucune) livrée en deux ticks serveur : la vue, puis sa position au tick suivant. */
	int splitEvery;
	/** Plus grand nombre d'entrées d'une vue ; vues où un vaisseau suivi (à portée) manquait. */
	int widestView;
	int truncatedViews;
	private final List<@Nullable ShipTransform> broadcast = new ArrayList<>();
	/** Mémoire de l'écrasement de chaque vaisseau (rang dans la liste), comme le client. */
	private final List<HullPath.Crush> crushes = new ArrayList<>();
	private @Nullable Vec3 postponed;
	private int pairs;

	private record InFlight(int ship, long arrival, PoseTimeline.Snapshot snapshot) {
	}

	private record Pending(long arrival, ShipViewPayload view, Vec3 feet) {
	}

	TimelineClientSim(GameTestHelper helper, ServerPlayer player, List<ShipEntity> ships, int[] trackedFrom, int[] snapshotDelays,
		int[] clientTicks, int uplink, Vec3 feet) {
		this.helper = helper;
		this.player = player;
		for (int i = 0; i < ships.size(); i++) {
			add(ships.get(i), trackedFrom[i]);
		}
		this.snapshotDelays = snapshotDelays.clone();
		this.clientTicks = clientTicks.clone();
		this.uplink = uplink;
		this.feet = feet;
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		this.teleportsAtStart = session.teleports;
		this.refusalsAtStart = session.hullRefusals;
		this.pushesAtStart = session.hullPushes;
		this.crushAtStart = session.hullCrushTicks;
	}

	private void add(ShipEntity ship, int from) {
		ships.add(ship);
		trackedFrom.add(from);
		timelines.add(new PoseTimeline());
		previousPoses.add(null);
		broadcast.add(null);
		crushes.add(new HullPath.Crush());
		held.add(new int[1]);
	}

	/** Vaisseau suivi à partir du tick de simulation suivant (vaisseau apparu en cours de route) ; son rang dans la liste. */
	int track(ShipEntity ship) {
		add(ship, index);
		return ships.size() - 1;
	}

	private AABB box(Vec3 at) {
		return AttachFrames.box(player.getBbWidth(), player.getBbHeight(), at);
	}

	/** Échantillons tenus du vaisseau {@code ship} (rang dans la liste). */
	int held(int ship) {
		return held.get(ship)[0];
	}

	/** Recalages d'horloge en arrière de la tête du vaisseau {@code ship} (rang dans la liste). */
	int resyncs(int ship) {
		return timelines.get(ship).resyncs();
	}

	/**
	 * Un tick serveur (après la physique : l'historique a l'entrée du tick) : diffusion des poses, ticks client (pas {@code input},
	 * blocs par tick client), livraison des paires arrivées.
	 */
	void tick(Vec3 input) {
		long now = helper.getLevel().getGameTime();
		int current = index++;
		int delay = snapshotDelays.length == 0 ? 0 : snapshotDelays[current % snapshotDelays.length];
		long arrival = Math.max(lastArrival, (long) current + delay);
		lastArrival = arrival;
		if (postponed != null) {
			// Position d'une paire coupée : livrée au début de ce tick, avant tout le reste.
			deliverPosition(postponed);
			postponed = null;
		}
		for (int i = 0; i < ships.size(); i++) {
			ShipEntity ship = ships.get(i);
			ShipPoseHistory.Entry entry = ship.isRemoved() || current < trackedFrom.get(i) ? null : ship.poseHistory().entry(now);
			if (entry != null && heartbeats && ShipEntityCollisions.isAtRest(ship) && entry.pose().equals(broadcast.get(i)) && now % 20 != 0) {
				// Au repos, pose inchangée : pas de diffusion hors battement.
				entry = null;
			}
			if (entry != null) {
				broadcast.set(i, entry.pose());
				downlink.add(new InFlight(i, arrival, new PoseTimeline.Snapshot(entry.tick(), entry.pose(), vec(entry.velocity()),
					vec(entry.angularVelocity()))));
			}
		}
		int count = clientTicks.length == 0 ? 1 : clientTicks[current % clientTicks.length];
		for (int c = 0; c < count; c++) {
			while (!downlink.isEmpty() && downlink.peek().arrival() <= current) {
				InFlight in = downlink.poll();
				timelines.get(in.ship()).add(in.snapshot());
			}
			clientTick(current, input);
		}
		while (!queue.isEmpty() && queue.peek().arrival() <= current) {
			deliver(queue.poll());
		}
	}

	private void clientTick(int current, Vec3 input) {
		clientTickCount++;
		ServerLevel level = helper.getLevel();
		ShipTransform[] poses = new ShipTransform[ships.size()];
		boolean[] moving = new boolean[ships.size()];
		List<Integer> seen = new ArrayList<>();
		AABB view = box(feet);
		for (int i = 0; i < ships.size(); i++) {
			PoseTimeline timeline = timelines.get(i);
			PoseTimeline.Sample sample = timeline.advance();
			if (sample == null || ships.get(i).isRemoved()) {
				continue;
			}
			poses[i] = sample.pose();
			ShipTransform previous = previousPoses.get(i);
			moving[i] = sample.velocity().lengthSquared() > 0.0 || sample.angularVelocity().lengthSquared() > 0.0
				|| previous != null && !previous.equals(poses[i]);
			if (timeline.viewExtrapolation() > 0.0) {
				extrapolated++;
			} else if (timeline.viewTick() > timeline.playbackTick() + 1.0E-9) {
				held.get(i)[0]++;
			}
			AABB local = AttachFrames.localBounds(ships.get(i));
			if (local != null && Math.sqrt(poses[i].toWorldAabb(local).distanceToSqr(view.getCenter())) <= AttachSettings.hullViewRadius + view.getXsize()) {
				seen.add(i);
			}
		}
		// Comme ClientHullView : les vaisseaux qui bougent d'abord, puis les plus proches ; huit au plus.
		seen.sort(java.util.Comparator.comparing((Integer i) -> !moving[i]).thenComparingDouble(i -> {
			AABB local = AttachFrames.localBounds(ships.get(i));
			return poses[i].toWorldAabb(local).distanceToSqr(view.getCenter());
		}));
		int limit = Math.min(AttachSettings.hullViewMaxEntries, ShipViewPayload.MAX_ENTRIES);
		if (seen.size() > limit) {
			truncatedViews++;
		}
		List<ShipViewPayload.Entry> entries = new ArrayList<>();
		for (int k = 0; k < Math.min(limit, seen.size()); k++) {
			int i = seen.get(k);
			PoseTimeline timeline = timelines.get(i);
			entries.add(new ShipViewPayload.Entry(ships.get(i).getId(), timeline.viewTick(), timeline.viewExtrapolation(),
				timeline.resyncs() & 0xFF));
		}
		widestView = Math.max(widestView, entries.size());
		// Ordre des identifiants, comme le client et le rejeu du serveur (neuvième passage, I-C).
		int[] order = IntStream.range(0, ships.size()).boxed().sorted(Comparator.comparingInt(k -> ships.get(k).getId()))
			.mapToInt(Integer::intValue).toArray();
		for (int i : order) {
			if (poses[i] == null) {
				crushes.get(i).reset();
				crushes.get(i).lastBox = null;
				continue;
			}
			// Comme le client : sortie selon le mouvement de la coque depuis le tick client précédent, mémoire de l'écrasement, autres
			// vaisseaux à leur pose échantillonnée.
			AABB at = box(feet);
			ShipTransform previous = previousPoses.get(i) != null ? previousPoses.get(i) : poses[i];
			HullPath.Crush memory = crushes.get(i);
			memory.appeared = ships.get(i).tickCount < AttachSettings.hullAppearTicks;
			memory.proof(ships.get(i).shapeChanges(), level.getGameTime() - AttachSettings.hullChangeTicks, level.getGameTime());
			HullPath.Exit exit = HullPath.exit(ships.get(i).getStorage(), poses[i], at, ShipPusher.MAX_PUSH,
				HullPath.obstacles(level, player, ships.get(i), ship -> {
					int other = ships.indexOf(ship);
					return other >= 0 ? poses[other] : null;
				}, ships), previous, memory.lastBox, memory);
			memory.lastBox = exit != null && !exit.isNone() ? at.move(exit.world()) : at;
			if (exit != null) {
				memory.reset();
			}
			if (exit != null && !exit.isNone()) {
				feet = feet.add(exit.world());
				pushes++;
			}
		}
		for (int i = 0; i < ships.size(); i++) {
			if (poses[i] != null) {
				previousPoses.set(i, poses[i]);
			}
		}
		AABB box = box(feet);
		Vec3 inWorld = Entity.collideBoundingBox(player, input, box, level, List.of());
		Vec3 moved = ShipEntityCollisions.collide(player, box, inWorld, ship -> {
			int at = ships.indexOf(ship);
			return at >= 0 ? poses[at] : null;
		}, true);
		feet = feet.add(moved);
		queue.add(new Pending((long) current + uplink, new ShipViewPayload(entries), feet));
	}

	/** Livre tout ce qui attend. */
	void flush() {
		if (postponed != null) {
			deliverPosition(postponed);
			postponed = null;
		}
		while (!queue.isEmpty()) {
			Pending pending = queue.poll();
			HullGuard.onView(player, pending.view());
			deliverPosition(pending.feet());
		}
	}

	private void deliver(Pending pending) {
		if (postponed != null) {
			deliverPosition(postponed);
			postponed = null;
		}
		HullGuard.onView(player, pending.view());
		pairs++;
		if (splitEvery > 0 && pairs % splitEvery == 0) {
			// Paire coupée par le réseau : la position arrive au tick serveur suivant.
			postponed = pending.feet();
			return;
		}
		deliverPosition(pending.feet());
	}

	private void deliverPosition(Vec3 feet) {
		player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(feet, false, false));
		delivered++;
		if (!player.position().equals(feet)) {
			corrected++;
			if (firstCorrection == null) {
				firstCorrection = "paquet " + delivered + " : " + feet + " → " + player.position();
			}
		}
	}

	/** Aucune correction : positions reprises au bit près, ni refus ni poussée du garde, aucune téléportation. */
	void assertNeverCorrected(String label) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		helper.assertTrue(delivered > 0, label + " : aucune position livrée");
		helper.assertTrue(corrected == 0, label + " : " + corrected + " positions corrigées, la première " + firstCorrection);
		helper.assertValueEqual(session.hullRefusals - refusalsAtStart, 0, label + " : refus du garde");
		helper.assertValueEqual(session.hullPushes - pushesAtStart, 0, label + " : poussées du garde");
		helper.assertValueEqual(session.teleports - teleportsAtStart, 0, label + " : téléportations");
		// Règle de l'écrasement (huitième passage) : poussé, jamais écrasé, aucun dégât.
		helper.assertValueEqual(session.hullCrushTicks - crushAtStart, 0, label + " : écrasé");
		helper.assertTrue(player.getHealth() >= player.getMaxHealth(), label + " : blessé (" + player.getHealth() + ")");
	}

	String summary(String label) {
		return label + " : " + delivered + " positions en " + clientTickCount + " ticks client, " + pushes + " poussées du client, "
			+ extrapolated + " échantillons extrapolés, " + held.stream().mapToInt(count -> count[0]).sum() + " tenus";
	}

	private static Vec3 vec(Vector3dc v) {
		return new Vec3(v.x(), v.y(), v.z());
	}
}
