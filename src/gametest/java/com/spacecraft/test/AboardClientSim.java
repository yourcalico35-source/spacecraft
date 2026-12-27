package com.spacecraft.test;

import com.spacecraft.mixin.ServerGamePacketListenerImplAccessor;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.network.payload.ShipViewPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.FlightBoarding;
import com.spacecraft.ship.attach.HullGuard;
import com.spacecraft.ship.attach.HullPath;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipEntityCollisions;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.attach.ShipLocalGravity;
import com.spacecraft.ship.attach.ShipPusher;
import com.spacecraft.ship.attach.ShipWorldShapes;
import com.spacecraft.ship.attach.TerrainBody;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Client honnête simulé qui sait monter à bord (suffocation, docs/SUFFOCATION_DESIGN.md), pour un joueur fictif : il confirme les
 * téléportations du serveur après un délai, suit ses décisions d'attache, est poussé hors des coques, marche contre le monde et les
 * vaisseaux, et revendique l'attache selon les règles de {@code ClientAttachment} (zone d'appui, inclinaison, pieds relevés de 0,6 bloc).
 * À pied, ou en vol vers un vaisseau ({@link #fly}) : il monte alors aussi à son bord, et le quitte, selon {@link FlightBoarding}.
 * Il voit les vaisseaux {@code delay} ticks en retard. {@link HonestClientSim}, lui, ne s'attache jamais et vérifie le bit près.
 */
final class AboardClientSim {
	private static final double GRAVITY = 0.08;
	private final GameTestHelper helper;
	final ServerPlayer player;
	private final double delay;
	/** Position monde du client tant qu'il n'est pas attaché. */
	Vec3 feet;
	/** Pieds locaux et vaisseau de son attache ({@code -1} : aucune). */
	private Vec3 localFeet = Vec3.ZERO;
	private int attached = -1;
	/** Pose du vaisseau à son dernier pas à bord. */
	private @Nullable ShipTransform lastPose;
	private boolean onGround;
	private double fallSpeed;
	private int serverSeqSeen;
	private int teleportsSeen;
	private long confirmAt = Long.MAX_VALUE;
	private int cooldownShip = -1;
	private long cooldownUntil;
	private int contactShip = -1;
	private long contactTick = Long.MIN_VALUE / 2;
	private @Nullable AABB previousBox;
	private final Map<Integer, HullPath.Crush> crushes = new HashMap<>();
	/** Ticks entre une téléportation et sa confirmation. */
	int confirmDelay = 2;
	/** Pas horizontal voulu à chaque tick (monde, ou repère du vaisseau à bord). */
	Vec3 walk = Vec3.ZERO;
	/** Sans gravité ressentie (apesanteur) : le client flotte. */
	boolean weightless;
	/** En vol : vaisseau visé, et pas voulu à chaque tick depuis cet œil, tous deux dans son repère ; null à pied. */
	private @Nullable ShipEntity target;
	private @Nullable UnaryOperator<Vec3> flight;
	/** Plus grand déplacement de l'œil en un tick dans le repère du vaisseau visé. */
	double jump;
	int claims;
	int rejections;

	AboardClientSim(GameTestHelper helper, ServerPlayer player, double delay) {
		this.helper = helper;
		this.player = player;
		this.delay = delay;
		this.feet = player.position();
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		this.teleportsSeen = session.teleports;
		this.serverSeqSeen = session.serverSeq();
		ShipAttachment current = ShipAttachable.of(player);
		if (current != null) {
			attached = current.shipId;
			localFeet = current.feet;
		}
		if (awaiting() != null) {
			confirmAt = now() + confirmDelay;
		}
	}

	private long now() {
		return helper.getLevel().getServer().overworld().getGameTime();
	}

	private @Nullable Vec3 awaiting() {
		return ((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$awaitingPosition();
	}

	private ShipTransform seen(ShipEntity ship) {
		return HonestClientSim.pose(ship, now() - delay);
	}

	private AABB box(Vec3 at) {
		return AttachFrames.box(player.getBbWidth(), player.getBbHeight(), at);
	}

	/** Vole désormais vers {@code ship}, en jetpack : pas voulu (blocs par tick) depuis l'œil donné, dans son repère. */
	void fly(ShipEntity ship, UnaryOperator<Vec3> step) {
		target = ship;
		flight = step;
		weightless = true;
	}

	boolean aboardNow() {
		return attached != -1;
	}

	/** Œil du client dans le repère de {@code ship}. */
	Vec3 localEye(ShipEntity ship) {
		return attached == ship.getId() ? localFeet.add(0.0, player.getEyeHeight(), 0.0) : seen(ship).toLocal(feet.add(0.0, player.getEyeHeight(), 0.0));
	}

	/** Un tick de client. Rien si le joueur est mort, parti ou assis. */
	void tick() {
		Vec3 before = target == null ? null : localEye(target);
		move();
		if (before != null) {
			jump = Math.max(jump, before.distanceTo(localEye(target)));
		}
	}

	private void move() {
		if (player.hasDisconnected() || !player.isAlive() || player.isPassenger()) {
			return;
		}
		receive();
		if (awaiting() != null && attached == -1) {
			return;
		}
		if (attached != -1) {
			aboard();
			return;
		}
		List<Vec3> lifts = pushOut();
		if (!tryAttach()) {
			for (Vec3 lift : lifts) {
				feet = feet.add(lift);
			}
			walkInWorld();
		}
	}

	/** Décisions d'attache et téléportations du serveur. */
	private void receive() {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		if (session.serverSeq() != serverSeqSeen) {
			serverSeqSeen = session.serverSeq();
			ShipAttachment current = ShipAttachable.of(player);
			if (current != null) {
				attached = current.shipId;
				lastPose = null;
				localFeet = current.feet;
				onGround = current.onGround;
				fallSpeed = 0.0;
			} else if (attached != -1) {
				ShipEntity ship = ShipManager.get(player.level()).byId(attached);
				if (ship != null) {
					feet = AttachFrames.worldPosition(seen(ship), localFeet, player.getEyeHeight());
				} else {
					feet = player.position();
				}
				cooldownShip = attached;
				cooldownUntil = now() + AttachSettings.reattachCooldown;
				attached = -1;
				fallSpeed = 0.0;
				rejections++;
			}
		}
		Vec3 target = awaiting();
		if (target == null) {
			return;
		}
		if (session.teleports != teleportsSeen) {
			teleportsSeen = session.teleports;
			confirmAt = now() + confirmDelay;
		}
		if (now() >= confirmAt) {
			feet = target;
			fallSpeed = 0.0;
			crushes.clear();
			previousBox = null;
			ShipAttachGameTests.acceptTeleport(player);
		}
	}

	private void aboard() {
		ShipEntity ship = ShipManager.get(player.level()).byId(attached);
		if (ship == null) {
			return;
		}
		ShipTransform pose = seen(ship);
		Vec3 held = lastPose == null ? null : TerrainBody.carry(player.level(), ship.getStorage(), lastPose, pose, box(localFeet));
		lastPose = pose;
		localFeet = held == null ? localFeet : localFeet.add(held);
		fallSpeed = weightless ? 0.0 : (fallSpeed + GRAVITY) * 0.98;
		Vec3 wanted = flight != null ? flight.apply(localFeet.add(0.0, player.getEyeHeight(), 0.0)) : new Vec3(walk.x, -fallSpeed, walk.z);
		if (flight != null && leaves(ship, pose, box(localFeet).move(wanted))) {
			detach(ship, pose);
			return;
		}
		Vec3 step = ShipLocalCollider.collide(ship.getStorage(), new ShipWorldShapes(player.level(), pose), box(localFeet), wanted, player.maxUpStep(),
			onGround).movement();
		onGround = step.y != wanted.y;
		if (onGround) {
			fallSpeed = 0.0;
		}
		localFeet = localFeet.add(step);
		send(ship, ServerShipAttachments.session(player).lastClientSeq(), step);
	}

	/** Comme {@code ClientAttachment.leavesShip}, en vol, sans bloc du monde autour. */
	private boolean leaves(ShipEntity ship, ShipTransform pose, AABB predicted) {
		AABB bounds = AttachFrames.localBounds(ship);
		if (bounds == null || ShipLocalCollider.supportDistance(ship.getStorage(), predicted, AttachSettings.detachSupportDistance) < AttachSettings.detachSupportDistance) {
			return bounds == null;
		}
		Vec3 at = AttachFrames.worldPosition(pose, new Vec3(predicted.getCenter().x, predicted.minY, predicted.getCenter().z), player.getEyeHeight());
		return !predicted.intersects(bounds.inflate(AttachSettings.detachMargin)) && !FlightBoarding.againstHull(ship.getStorage(), pose, box(at));
	}

	/** Comme {@code ClientAttachment.detach} : l'œil où il est, ou redressé au plus près s'il touche une coque. */
	private void detach(ShipEntity ship, ShipTransform pose) {
		Vec3 at = AttachFrames.worldPosition(pose, localFeet, player.getEyeHeight());
		Vec3 placed = TerrainBody.uprightPlace(player.level(), ship.getStorage(), player.getBbWidth(), player.getBbHeight(), at, pose, box(localFeet));
		attached = -1;
		cooldownShip = ship.getId();
		cooldownUntil = now() + AttachSettings.reattachCooldown;
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), -1, now() - delay, localFeet,
			Vec3.ZERO, 0.0F, 0.0F, 0));
		feet = placed != null ? placed : at;
		walkInWorld();
	}

	private void send(ShipEntity ship, int clientSeq, Vec3 velocity) {
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(clientSeq, ServerShipAttachments.session(player).serverSeq(), ship.getId(),
			now() - delay, localFeet, velocity, 0.0F, 0.0F, onGround ? ShipLocalMovePayload.ON_GROUND : 0));
	}

	/** Comme {@code ClientAttachment.pushOutOfShips} : poussées qui le poseraient sur un pont presque à plat, rendues (contact par le dessus). */
	private List<Vec3> pushOut() {
		List<Vec3> lifts = new ArrayList<>();
		List<ShipEntity> touched = new ArrayList<>(ShipManager.get(player.level()).intersecting(box(feet)));
		touched.sort(Comparator.comparingInt(ShipEntity::getId));
		crushes.keySet().removeIf(id -> touched.stream().noneMatch(ship -> ship.getId() == id));
		for (ShipEntity ship : touched) {
			boolean young = ship.tickCount < AttachSettings.hullAppearTicks;
			HullPath.Crush memory = crushes.computeIfAbsent(ship.getId(), id -> {
				HullPath.Crush created = new HullPath.Crush();
				created.lastBox = young ? null : previousBox;
				return created;
			});
			memory.appeared = young;
			memory.proof(ship.shapeChanges(), now() - AttachSettings.hullChangeTicks, now());
			AABB at = box(feet);
			HullPath.Exit exit = HullPath.exit(ship.getStorage(), seen(ship), at, ShipPusher.MAX_PUSH,
				HullPath.obstacles(player.level(), player, ship, this::seen, touched), HonestClientSim.pose(ship, now() - delay - 1.0), memory.lastBox, memory);
			memory.lastBox = exit != null && !exit.isNone() ? at.move(exit.world()) : at;
			if (exit != null) {
				memory.reset();
				if (exit.lifted() && seen(ship).toWorldDir(new Vec3(0.0, 1.0, 0.0)).y > AttachSettings.attachMaxTiltCos) {
					contactShip = ship.getId();
					contactTick = now();
					lifts.add(exit.world());
				} else {
					feet = feet.add(exit.world());
				}
			}
		}
		previousBox = box(feet);
		return lifts;
	}

	/** Comme {@code ClientAttachment.tryAttach} : l'appui le plus proche l'emporte. */
	private boolean tryAttach() {
		ShipEntity best = null;
		Vec3 bestFeet = null;
		double bestSupport = Double.MAX_VALUE;
		Vec3 eye = feet.add(0.0, player.getEyeHeight(), 0.0);
		for (ShipEntity ship : ShipManager.get(player.level()).intersecting(box(feet).inflate(0.5, 2.0, 0.5))) {
			AABB bounds = AttachFrames.localBounds(ship);
			boolean contact = ship.getId() == contactShip && now() - contactTick <= 1;
			if (bounds == null || !contact && ship.getId() == cooldownShip && now() < cooldownUntil) {
				continue;
			}
			ShipTransform pose = seen(ship);
			Vec3 anchored = AttachFrames.feetFromEye(pose, eye, player.getEyeHeight());
			if (contact) {
				Vec3 onDeck = freeFeet(ship, anchored);
				if (onDeck == null) {
					onDeck = freeFeet(ship, AttachFrames.uprightFeet(player, pose, anchored));
				}
				if (onDeck == null) {
					onDeck = freeFeet(ship, pose.toLocal(feet));
				}
				if (onDeck != null) {
					best = ship;
					bestFeet = onDeck;
					bestSupport = 0.0;
				}
				continue;
			}
			boolean zone = anchored.x >= bounds.minX && anchored.x <= bounds.maxX && anchored.z >= bounds.minZ && anchored.z <= bounds.maxZ
				&& anchored.y >= bounds.minY - 0.01 && anchored.y <= bounds.maxY;
			if (flight != null) {
				Vec3 keys = pose.toWorldDir(flight.apply(pose.toLocal(eye)));
				Vec3 point = AttachFrames.pointVelocityPerTick(ship, pose, eye);
				if ((zone || ship == target && FlightBoarding.opens(ship.getStorage(), new ShipWorldShapes(player.level(), pose), bounds, pose, box(feet), box(anchored),
					keys.add(point), point, keys)) && AttachSettings.supportDistance < bestSupport) {
					best = ship;
					bestFeet = freeFeet(ship, anchored);
					bestSupport = AttachSettings.supportDistance;
				}
				continue;
			}
			if (!zone || !ShipLocalGravity.tiltAllowsAttach(ship, pose, player, anchored)) {
				continue;
			}
			Vec3 free = freeFeet(ship, anchored);
			if (free == null) {
				continue;
			}
			double support = ShipLocalCollider.supportDistance(ship.getStorage(), box(free), AttachSettings.supportDistance);
			if (support < AttachSettings.supportDistance && support + free.y - anchored.y < bestSupport) {
				best = ship;
				bestFeet = free;
				bestSupport = support + free.y - anchored.y;
			}
		}
		if (best == null || bestFeet == null) {
			return false;
		}
		attached = best.getId();
		lastPose = seen(best);
		localFeet = bestFeet;
		onGround = ShipLocalCollider.supportDistance(best.getStorage(), box(bestFeet), 0.01) < 1.0E-6;
		fallSpeed = 0.0;
		claims++;
		send(best, ServerShipAttachments.session(player).lastClientSeq() + 1, Vec3.ZERO);
		return true;
	}

	private @Nullable Vec3 freeFeet(ShipEntity ship, Vec3 from) {
		for (int step = 0; step <= 12; step++) {
			Vec3 candidate = from.add(0.0, step * 0.05, 0.0);
			if (ShipLocalCollider.isFree(ship.getStorage(), box(candidate))) {
				return candidate;
			}
		}
		return null;
	}

	private void walkInWorld() {
		fallSpeed = weightless ? 0.0 : (fallSpeed + GRAVITY) * 0.98;
		Vec3 wanted = new Vec3(walk.x, -fallSpeed, walk.z);
		if (flight != null) {
			ShipTransform pose = seen(target);
			Vec3 eye = feet.add(0.0, player.getEyeHeight(), 0.0);
			wanted = pose.toWorldDir(flight.apply(pose.toLocal(eye))).add(AttachFrames.pointVelocityPerTick(target, pose, eye));
		}
		AABB box = box(feet);
		Vec3 inWorld = Entity.collideBoundingBox(player, wanted, box, player.level(), List.of());
		Vec3 moved = ShipEntityCollisions.collide(player, box, inWorld, this::seen, true);
		onGround = moved.y != wanted.y;
		if (onGround) {
			fallSpeed = 0.0;
		}
		feet = feet.add(moved);
		List<ShipViewPayload.Entry> entries = new ArrayList<>();
		for (ShipEntity ship : ShipManager.get(player.level()).intersecting(box(feet).inflate(AttachSettings.hullViewRadius))) {
			entries.add(new ShipViewPayload.Entry(ship.getId(), now() - delay));
		}
		HullGuard.onView(player, new ShipViewPayload(entries));
		player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(feet, onGround, false));
	}
}
