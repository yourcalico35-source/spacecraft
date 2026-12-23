package com.spacecraft.space.orbit;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.menu.CarriedStacks;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.space.earth.EarthLayouts;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.transit.TransitPlan;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Passages des joueurs seuls (jetpack, vol créatif ; P6B_DESIGN §3.7, P6C_DESIGN §C) : mêmes situations et mêmes plans que
 * les vaisseaux ({@link OrbitTransitions#approach}, {@link OrbitTransitions#plan}). Point de transit : les pieds ; boîte :
 * celle du joueur (même déclencheur d'entrée dans la Terre, 2 blocs de pénétration). Concerne tout joueur vivant, non
 * spectateur, ni assis ni attaché à un vaisseau (ceux-là suivent leur vaisseau), sans restauration en attente ni
 * changement de dimension en cours, et sans passage dans les {@link OrbitSettings#transitCooldownTicks} derniers ticks.
 *
 * <p>Vérifié en fin de tick serveur sur la liste des joueurs. À l'approche (vitesse connue côté serveur, celle des paquets
 * du client), un ticket de préchargement de rayon 1 à la destination prévue ; au passage, chunk de destination complet et
 * boîte du joueur libre ({@link ArrivalFinder#findBox}, mêmes candidats), puis téléportation avec la vitesse et le regard
 * tournés par la rotation du plan (identité entre tranches : l'orientation libre du client est gardée, P6C §C) et la
 * distance de chute remise à zéro. La boîte d'un joueur reste droite : l'écart de la montée est mesuré depuis elle.
 */
public final class PlayerTransit {
	private static final int PRELOAD_RADIUS = 1;
	private static final Map<UUID, Tracker> TRACKERS = new HashMap<>();
	/** Passages de joueurs seuls (tests ; compteur global, partagé par les tests qui tournent ensemble). */
	public static int transits;
	/** Dernier passage d'un joueur seul (tests, débogage) : genre, vitesses (blocs/tick) avant et après. */
	public static TransitPlan.@Nullable Kind lastKind;
	public static Vec3 lastVelocityBefore = Vec3.ZERO;
	public static Vec3 lastVelocityAfter = Vec3.ZERO;
	/**
	 * Par joueur (UUID) : nombre de passages et genre du dernier, depuis sa connexion (oubliés à sa déconnexion,
	 * {@link #forget}). Les tests qui tournent en parallèle s'en servent pour ne vérifier que leur propre joueur (les compteurs
	 * globaux ci-dessus changent sous eux).
	 */
	private static final Map<UUID, Integer> TRANSITS_BY_PLAYER = new HashMap<>();
	private static final Map<UUID, TransitPlan.Kind> LAST_KIND_BY_PLAYER = new HashMap<>();

	private static final class Tracker {
		final OrbitPreload preload = new OrbitPreload();
		long cooldownUntil = Long.MIN_VALUE;
		long lastSeen;
		TransitPlan.@Nullable Kind kind;
		/** Point d'entrée dans la Terre, noté au premier déclenchement. */
		EarthMapping.@Nullable SurfacePoint entry;
	}

	private PlayerTransit() {
	}

	static void clear() {
		TRACKERS.clear();
		TRANSITS_BY_PLAYER.clear();
		LAST_KIND_BY_PLAYER.clear();
	}

	/** Joueur déconnecté : son suivi (préchargement rendu) et ses compteurs sont oubliés (tables jamais purgées sinon). */
	static void forget(UUID player) {
		Tracker tracker = TRACKERS.remove(player);
		if (tracker != null) {
			tracker.preload.release();
		}
		TRANSITS_BY_PLAYER.remove(player);
		LAST_KIND_BY_PLAYER.remove(player);
	}

	/** Passages de ce joueur seul depuis sa connexion (tests). */
	public static int transitsOf(UUID player) {
		return TRANSITS_BY_PLAYER.getOrDefault(player, 0);
	}

	/** Genre du dernier passage de ce joueur seul (tests), ou null. */
	public static TransitPlan.@Nullable Kind lastKindOf(UUID player) {
		return LAST_KIND_BY_PLAYER.get(player);
	}

	/** Point d'entrée dans la Terre noté pour ce joueur (tests), ou null. */
	public static EarthMapping.@Nullable SurfacePoint entryPoint(ServerPlayer player) {
		Tracker tracker = TRACKERS.get(player.getUUID());
		return tracker == null ? null : tracker.entry;
	}

	/** Vrai pendant le délai qui suit le passage du joueur. */
	public static boolean inCooldown(ServerPlayer player) {
		Tracker tracker = TRACKERS.get(player.getUUID());
		return tracker != null && player.level().getServer().overworld().getGameTime() < tracker.cooldownUntil;
	}

	static void tick(MinecraftServer server) {
		List<ServerPlayer> players = server.getPlayerList().getPlayers();
		if (!OrbitSettings.playerTransit || players.isEmpty() && TRACKERS.isEmpty()) {
			return;
		}
		long now = server.overworld().getGameTime();
		for (ServerPlayer player : List.copyOf(players)) {
			tick(player, now);
		}
		Iterator<Map.Entry<UUID, Tracker>> iterator = TRACKERS.entrySet().iterator();
		while (iterator.hasNext()) {
			Tracker tracker = iterator.next().getValue();
			if (now - tracker.lastSeen > 1 && now >= tracker.cooldownUntil) {
				tracker.preload.release();
				iterator.remove();
			}
		}
	}

	private static void tick(ServerPlayer player, long now) {
		ServerLevel level = player.level();
		if (!OrbitTransitions.hasTransits(level) || !eligible(player)) {
			return;
		}
		Tracker tracker = TRACKERS.get(player.getUUID());
		if (tracker != null) {
			tracker.lastSeen = now;
			if (now < tracker.cooldownUntil) {
				return;
			}
		}
		Vec3 velocity = player.getKnownMovement();
		OrbitTransitions.Subject subject = new OrbitTransitions.Subject(player.position(), player.getBoundingBox(), velocity.scale(20.0));
		OrbitMapping.Approach approach = OrbitTransitions.approach(level, subject, tracker == null || tracker.entry == null ? null : tracker.entry.face());
		if (approach == null || !approach.approaching()) {
			if (tracker != null) {
				tracker.preload.release();
				TRACKERS.remove(player.getUUID());
			}
			return;
		}
		OrbitTransitions.Subject predicted = OrbitTransitions.predicted(subject, approach);
		// Même point pour le niveau d'arrivée et le plan (saut direct d'un joueur resté loin dans l'ancien vide compris).
		OrbitTransitions.Subject target = approach.past() ? subject : predicted;
		ServerLevel dest = OrbitTransitions.destination(level, approach.kind(), target.point());
		if (dest == null) {
			return;
		}
		if (tracker == null) {
			tracker = new Tracker();
			tracker.lastSeen = now;
			TRACKERS.put(player.getUUID(), tracker);
		}
		if (tracker.kind != approach.kind()) {
			tracker.kind = approach.kind();
			tracker.entry = null;
		}
		if (approach.kind() != TransitPlan.Kind.ORBIT_DOWN || !approach.past()) {
			tracker.entry = null;
		} else if (tracker.entry == null) {
			tracker.entry = EarthMapping.entryPoint(EarthLayouts.current(level.getServer()), subject.point());
		}
		TransitPlan plan = OrbitTransitions.plan(level, approach.kind(), target, tracker.entry, dest, false);
		tracker.preload.update(dest, ChunkPos.containing(BlockPos.containing(plan.arrival())), PRELOAD_RADIUS, now);
		if (!approach.past()) {
			return;
		}
		AABB box = player.getBoundingBox().move(plan.arrival().subtract(player.position()));
		if (!LevelOccupancyProbe.chunksReady(dest, box)) {
			return;
		}
		ArrivalFinder.BoxResult found = ArrivalFinder.findBox(new LevelOccupancyProbe(dest), box, plan.search());
		if (found.outcome() != ArrivalFinder.Outcome.FOUND || found.offset() == null) {
			return;
		}
		Vec3 arrival = plan.arrival().add(found.offset());
		Vec3 rotatedVelocity = plan.rotate(velocity);
		float yaw = player.getYRot();
		float pitch = player.getXRot();
		if (!plan.isIdentity()) {
			Vec3 view = plan.rotate(AttachFrames.viewVector(yaw, pitch));
			yaw = AttachFrames.yawOf(view);
			pitch = AttachFrames.pitchOf(view);
		}
		player.resetFallDistance();
		List<CarriedStacks.Held> held = new ArrayList<>(1);
		CarriedStacks.setAside(player, held);
		ServerPlayer moved;
		try {
			moved = player.teleport(new TeleportTransition(dest, arrival, rotatedVelocity, yaw, pitch, TeleportTransition.DO_NOTHING));
		} finally {
			CarriedStacks.giveBack(held);
		}
		if (moved != null) {
			moved.resetFallDistance();
			transits++;
			lastKind = plan.kind();
			TRANSITS_BY_PLAYER.merge(player.getUUID(), 1, Integer::sum);
			LAST_KIND_BY_PLAYER.put(player.getUUID(), plan.kind());
			lastVelocityBefore = velocity;
			lastVelocityAfter = rotatedVelocity;
			tracker.cooldownUntil = now + OrbitSettings.transitCooldownTicks;
			tracker.entry = null;
			// Arrivé : les tickets du joueur prennent le relais.
			tracker.preload.release();
			if (plan.message() != null) {
				moved.sendOverlayMessage(plan.message());
			}
			SpaceCraft.LOGGER.info("{} passé seul ({}) de {} à {} en {}", player.getScoreboardName(), plan.kind(), level.dimension().identifier(),
				dest.dimension().identifier(), BlockPos.containing(arrival).toShortString());
		}
	}

	/** Vivant, non spectateur, ni à bord d'un vaisseau, sans restauration ni changement de dimension en cours. */
	static boolean eligible(ServerPlayer player) {
		return player.isAlive() && !player.isSpectator() && !player.isPassenger() && !ShipAttachable.isAttached(player)
			&& ServerShipAttachments.restoringShip(player) == null && !player.isChangingDimension() && !player.isSleeping();
	}
}
