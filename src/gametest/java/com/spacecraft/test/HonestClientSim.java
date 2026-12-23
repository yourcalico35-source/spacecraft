package com.spacecraft.test;

import com.spacecraft.network.payload.ShipViewPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.mixin.ServerGamePacketListenerImplAccessor;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.HullPath;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipEntityCollisions;
import com.spacecraft.ship.attach.ShipPusher;
import com.spacecraft.ship.attach.HullGuard;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Client honnête simulé face aux coques en mouvement (1.H2, sixième passage), pour un joueur fictif non attaché, sans gravité : à
 * chaque tick client, les vaisseaux sont vus {@code delay} ticks en retard (pose de leur historique, comme la tête de lecture) ;
 * le joueur est poussé hors de chaque coque par la sortie libre dans le monde ({@link HullPath#exit}, comme
 * {@code ClientAttachment.pushOutOfShips}), puis fait son pas : monde par {@link Entity#collideBoundingBox}, vaisseaux par la
 * collision M1 à ces poses ({@link ShipEntityCollisions#collide(Entity, AABB, Vec3, java.util.function.Function, boolean)}). La
 * paire (vue, paquet {@code Pos}) part ensuite dans la file du réseau, livrée par rafales (motif {@code bursts}, paires par tick,
 * cyclique ; vide : une par tick). Chaque position livrée doit être acceptée au bit près.
 * <p>
 * Neuvième passage : la mémoire de l'écrasement par vaisseau, comme {@code ClientAttachment} ({@link HullPath.Crush}), et les autres
 * vaisseaux vus à la même pose en retard (obstacles d'une sortie). Une téléportation du serveur arrive au client après un délai
 * (motif {@link #confirmDelays}, 1 à 3 ticks, cyclique) : il s'y place et la confirme ; les paires parties avant, que vanilla
 * ignore, sont abandonnées. Le renvoi d'une correction confirmée (cible déplacée pendant l'attente, I-A) en fait partie.
 * <p>
 * Dixième passage : jamais de pose d'avant l'arrivée du joueur ({@link #arrival}). Comme la tête de lecture ({@code PoseTimeline}),
 * qui tient la première pose reçue, un client tout juste connecté ne voit ni n'annonce aucune pose plus ancienne.
 */
final class HonestClientSim {
	private final GameTestHelper helper;
	final ServerPlayer player;
	private final List<ShipEntity> ships;
	private final double delay;
	private final int[] bursts;
	private final ArrayDeque<Pending> queue = new ArrayDeque<>();
	/** Pieds du client (sa position, en avance sur celle du serveur tant que des paires attendent). */
	Vec3 feet;
	private int ticks;
	/** Positions livrées, et celles que le serveur n'a pas reprises au bit près. */
	int delivered;
	int corrected;
	/** Poussées appliquées par le client simulé. */
	int pushes;
	/** Premier tick serveur où le client simulé s'est trouvé coincé (aucune sortie valide), {@code Long.MAX_VALUE} sinon. */
	long firstPinned = Long.MAX_VALUE;
	/** Temps passé par le serveur sur les paires livrées (vue et paquet de position, vanilla compris), en nanosecondes. */
	long serverNanos;
	private final int refusalsAtStart;
	private final int pushesAtStart;
	private final int crushAtStart;
	/** Tick serveur de l'arrivée du joueur (son âge retranché) : aucune pose vue d'avant. */
	private final long arrival;
	private @Nullable String firstCorrection;
	/** Mémoire de l'écrasement par vaisseau, comme le client. */
	private final Map<Integer, HullPath.Crush> crushes = new HashMap<>();
	/** Délai (ticks serveur) d'une téléportation jusqu'à sa confirmation, motif cyclique. */
	int[] confirmDelays = {2, 1, 3};
	private int teleportsSeen;
	private int confirmations;
	private @Nullable Teleport inFlight;
	/** Téléportations reçues : renvois d'une correction confirmée (I-A), et corrections nouvelles. */
	int resends;
	int teleportsReceived;
	/** Poussées du garde pendant l'attente d'une confirmation (la correction se complète : renvoyée à la confirmation). */
	int awaitingPushes;
	private int pushesSeen;

	private record Pending(ShipViewPayload view, Vec3 feet) {
	}

	private record Teleport(int id, Vec3 target, long arrival) {
	}

	HonestClientSim(GameTestHelper helper, ServerPlayer player, List<ShipEntity> ships, double delay, int[] bursts, Vec3 feet) {
		this.helper = helper;
		this.player = player;
		// Ordre des identifiants, comme le client et le rejeu du serveur (neuvième passage, I-C).
		this.ships = ships.stream().sorted(Comparator.comparingInt(ShipEntity::getId)).toList();
		this.delay = delay;
		this.bursts = bursts.clone();
		this.feet = feet;
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		this.refusalsAtStart = session.hullRefusals;
		this.pushesAtStart = session.hullPushes;
		this.crushAtStart = session.hullCrushTicks;
		this.arrival = helper.getLevel().getGameTime() - player.tickCount;
		this.teleportsSeen = session.teleports;
		this.pushesSeen = session.hullPushes;
		// Correction en attente à la création (détachement…) : reçue comme les autres, ses renvois en font partie.
		Vec3 awaiting = ((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$awaitingPosition();
		if (awaiting != null) {
			this.feet = awaiting;
			this.inFlight = new Teleport(session.teleports, awaiting, helper.getLevel().getGameTime() + nextConfirmDelay());
		}
	}

	private int nextConfirmDelay() {
		return confirmDelays[confirmations++ % confirmDelays.length];
	}

	/**
	 * Téléportations du serveur (fin du tick précédent comprise) : la dernière part vers le client ; arrivée, il s'y place et la
	 * confirme. Vrai tant qu'une téléportation attend (le client n'envoie alors rien d'utile : vanilla ignore ses paquets).
	 */
	private boolean receiveTeleports(long now) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		if (inFlight != null) {
			awaitingPushes += session.hullPushes - pushesSeen;
		}
		pushesSeen = session.hullPushes;
		if (session.teleports != teleportsSeen) {
			teleportsSeen = session.teleports;
			Vec3 target = ((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$awaitingPosition();
			if (target != null) {
				teleportsReceived++;
				inFlight = new Teleport(session.teleports, target, now + nextConfirmDelay());
			}
		}
		if (inFlight == null || inFlight.arrival() > now) {
			return inFlight != null;
		}
		Teleport arrived = inFlight;
		inFlight = null;
		feet = arrived.target();
		queue.clear();
		crushes.clear();
		player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(arrived.id()));
		if (session.teleports != teleportsSeen) {
			// Renvoi de la correction confirmée (cible déplacée pendant l'attente, neuvième passage, I-A).
			teleportsSeen = session.teleports;
			resends++;
			Vec3 target = ((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$awaitingPosition();
			if (target != null) {
				inFlight = new Teleport(session.teleports, target, now + nextConfirmDelay());
				return true;
			}
		}
		return false;
	}

	/** Pose vue d'un vaisseau au tick serveur {@code tick} : son historique, sinon sa pose courante. */
	static ShipTransform pose(ShipEntity ship, double tick) {
		if (tick >= ship.level().getGameTime()) {
			return ship.getTransform();
		}
		ShipTransform pose = ship.poseHistory().at(tick);
		return pose != null ? pose : ship.getTransform();
	}

	private AABB box(Vec3 at) {
		return AttachFrames.box(player.getBbWidth(), player.getBbHeight(), at);
	}

	/** Un tick client : poussée hors des coques, pas {@code input} (blocs par tick), paire en file, livraison de la rafale. */
	void tick(Vec3 input) {
		ServerLevel level = helper.getLevel();
		if (receiveTeleports(level.getGameTime())) {
			return;
		}
		double tick = Math.max(level.getGameTime() - delay, arrival);
		for (ShipEntity ship : ships) {
			if (ship.isRemoved()) {
				crushes.remove(ship.getId());
				continue;
			}
			// Comme le client : sortie selon le mouvement de la coque depuis le tick précédent, mémoire de l'écrasement, autres
			// vaisseaux à la pose vue.
			ShipTransform pose = pose(ship, tick);
			AABB at = box(feet);
			HullPath.Crush memory = crushes.computeIfAbsent(ship.getId(), id -> new HullPath.Crush());
			memory.appeared = ship.tickCount < AttachSettings.hullAppearTicks;
			memory.proof(ship.shapeChanges(), level.getGameTime() - AttachSettings.hullChangeTicks, level.getGameTime());
			// Arrivée jugée depuis la boîte du contrôle précédent, à la pose précédente (dixième passage, comme ShipPusher#exit).
			ShipTransform before = pose(ship, Math.max(tick - 1.0, arrival));
			HullPath.Exit exit = HullPath.exit(ship.getStorage(), pose, at, ShipPusher.MAX_PUSH,
				HullPath.obstacles(level, player, ship, other -> pose(other, tick), ships), before, memory.lastBox, memory);
			memory.lastBox = exit != null && !exit.isNone() ? at.move(exit.world()) : at;
			if (exit != null) {
				memory.reset();
			} else {
				firstPinned = Math.min(firstPinned, level.getGameTime());
			}
			if (exit != null && !exit.isNone()) {
				feet = feet.add(exit.world());
				pushes++;
			}
		}
		AABB box = box(feet);
		Vec3 inWorld = Entity.collideBoundingBox(player, input, box, level, List.of());
		Vec3 moved = ShipEntityCollisions.collide(player, box, inWorld, ship -> ships.contains(ship) && !ship.isRemoved() ? pose(ship, tick) : null, true);
		feet = feet.add(moved);
		List<ShipViewPayload.Entry> entries = new ArrayList<>();
		for (ShipEntity ship : ships) {
			if (!ship.isRemoved()) {
				entries.add(new ShipViewPayload.Entry(ship.getId(), tick));
			}
		}
		queue.add(new Pending(new ShipViewPayload(entries), feet));
		int count = bursts.length == 0 ? queue.size() : Math.min(queue.size(), bursts[ticks % bursts.length]);
		ticks++;
		for (int i = 0; i < count; i++) {
			deliver(queue.poll());
		}
	}

	/** Livre tout ce qui attend (sauf sous une téléportation en route : vanilla l'ignorerait). */
	void flush() {
		if (inFlight != null) {
			queue.clear();
			return;
		}
		while (!queue.isEmpty()) {
			deliver(queue.poll());
		}
	}

	private void deliver(Pending pending) {
		ServerboundMovePlayerPacket.Pos packet = new ServerboundMovePlayerPacket.Pos(pending.feet(), false, false);
		long start = System.nanoTime();
		HullGuard.onView(player, pending.view());
		player.connection.handleMovePlayer(packet);
		serverNanos += System.nanoTime() - start;
		delivered++;
		if (!player.position().equals(pending.feet())) {
			corrected++;
			if (firstCorrection == null) {
				firstCorrection = "paquet " + delivered + " : " + pending.feet() + " → " + player.position();
			}
		}
	}

	/** Aucune correction : positions reprises au bit près, ni refus ni poussée du garde, aucune téléportation. */
	void assertNeverCorrected(String label) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		helper.assertTrue(delivered > 0, label + " : aucune position livrée");
		helper.assertTrue(corrected == 0, label + " : " + corrected + " positions corrigées, la première " + firstCorrection);
		helper.assertValueEqual(session.hullRefusals - refusalsAtStart, 0, label + " : refus du garde");
		helper.assertValueEqual(session.hullPushes - pushesAtStart - awaitingPushes - (inFlight != null ? session.hullPushes - pushesSeen : 0), 0,
			label + " : poussées du garde");
		helper.assertValueEqual(teleportsReceived + session.teleports - teleportsSeen, 0, label + " : téléportations");
		// Règle de l'écrasement (huitième passage) : poussé, jamais écrasé, aucun dégât.
		helper.assertValueEqual(session.hullCrushTicks - crushAtStart, 0, label + " : écrasé");
		helper.assertTrue(player.getHealth() >= player.getMaxHealth(), label + " : blessé (" + player.getHealth() + ")");
	}

	/**
	 * Aucun refus ni correction (positions reprises au bit près, ni refus ni poussée du garde, aucune téléportation), écrasement
	 * permis : un vrai écrasement (neuvième passage, I-C) suffoque sans correction.
	 */
	void assertNeverRefused(String label) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		helper.assertTrue(delivered > 0, label + " : aucune position livrée");
		helper.assertTrue(corrected == 0, label + " : " + corrected + " positions corrigées, la première " + firstCorrection);
		helper.assertValueEqual(session.hullRefusals - refusalsAtStart, 0, label + " : refus du garde");
		helper.assertValueEqual(session.hullPushes - pushesAtStart - awaitingPushes, 0, label + " : poussées du garde");
		helper.assertValueEqual(teleportsReceived + session.teleports - teleportsSeen, 0, label + " : téléportations");
	}

	String summary(String label) {
		return label + " : " + delivered + " positions, " + pushes + " poussées du client";
	}
}
