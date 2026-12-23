package com.spacecraft.survival.orientation;

import com.spacecraft.network.payload.BodyOrientationPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;

/**
 * Orientation libre des joueurs, côté serveur (P6, point 7) : purement cosmétique. Le client en est la source de vérité ;
 * le serveur ne fait que la filtrer et la diffuser aux autres joueurs par l'attachement synchronisé
 * {@link ModAttachments#BODY_ORIENTATION}. Aucune physique n'en dépend : le jetpack, sa consommation (plancher compris) et
 * l'anticheat sont inchangés.
 *
 * <p>Réception ({@link #onPayload}, thread serveur) : un retour au regard vanilla (sans {@code ACTIVE}) est toujours
 * retenu, hors limiteur ; une orientation active consomme un jeton (seau de {@link SuitSettings#orientationPacketBurst}
 * jetons, {@link SuitSettings#orientationPacketsPerTick} par tick ; sans jeton, ignorée) puis doit avoir un quaternion fini,
 * de norme plausible, normalisé ({@link BodyOrientation#sanitize}), un tangage de tête dans ±90°, le repère de l'attache du
 * joueur (−1 s'il n'est pas attaché) et remplir les conditions d'acceptation ({@link #accepts}). Dans un tick, le dernier
 * payload retenu l'emporte (paquets groupés : le plus récent est l'état courant du client). Un payload refusé est ignoré :
 * l'orientation diffusée précédente est gardée.
 *
 * <p>Fin de tick du niveau ({@link #endLevelTick}) : la dernière orientation retenue du tick est diffusée si elle s'écarte
 * de plus de {@link SuitSettings#orientationBroadcastDegrees} de la précédente ou si le repère change (au plus une
 * diffusion par tick) ; l'attachement est retiré au retour vanilla, sans orientation active reçue depuis
 * {@link SuitSettings#orientationExpiryTicks} ticks, à l'expiration de la tolérance, à la mort, au siège, en spectateur,
 * au changement de repère ou de niveau, à la réapparition et au départ.
 */
public final class ServerBodyOrientation {
	/** Tangage de tête toléré au-delà de ±90° (arrondis du client). */
	private static final float HEAD_PITCH_SLACK = 1.0E-3F;

	/** État d'un joueur : débit, tolérance, orientation retenue du tick, orientation diffusée, compteurs. */
	public static final class Session {
		final ServerPlayer player;
		/** Seau à jetons du débit, rempli jusqu'au tick {@code tokenTick}. */
		double tokens = SuitSettings.orientationPacketBurst;
		long tokenTick = Long.MIN_VALUE;
		long lastEligibleTick = Long.MIN_VALUE / 2;
		/** Dernier tick où une orientation active a été retenue (expiration de la diffusion). */
		long lastActiveTick = Long.MIN_VALUE / 2;
		boolean pending;
		boolean pendingActive;
		int pendingFrame = -1;
		final Quaterniond pendingBody = new Quaterniond();
		float pendingHeadPitch;
		@Nullable BodyOrientationState broadcast;
		final Quaterniond broadcastBody = new Quaterniond();
		private final Quaterniond scratch = new Quaterniond();
		/** Compteurs (tests, débogage) : payloads retenus, ignorés, diffusions de l'attachement. */
		public int accepted;
		public int rejected;
		public int syncs;

		Session(ServerPlayer player) {
			this.player = player;
		}
	}

	private static final Map<UUID, Session> SESSIONS = new HashMap<>();

	private ServerBodyOrientation() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(BodyOrientationPayload.TYPE, (payload, context) -> onPayload(context.player(), payload));
		// Après la combinaison (SuitTicker, enregistré avant) : l'utilisabilité du jetpack est celle de ce tick.
		ServerTickEvents.END_LEVEL_TICK.register(ServerBodyOrientation::endLevelTick);
		ServerPlayerEvents.LEAVE.register(player -> SESSIONS.remove(player.getUUID()));
		// Changement de niveau (même instance) ou réapparition (nouvelle instance, attachements recopiés au retour de l'End).
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> clear(player));
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
			Session previous = SESSIONS.get(oldPlayer.getUUID());
			if (previous != null && previous.player == oldPlayer) {
				// Pas de référence forte sur l'ancienne instance (morte ou quittant l'End).
				SESSIONS.remove(oldPlayer.getUUID());
			}
			clear(newPlayer);
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> SESSIONS.clear());
	}

	/** Session du joueur (créée à la demande, recréée pour une nouvelle instance après une réapparition). */
	public static Session session(ServerPlayer player) {
		Session session = SESSIONS.get(player.getUUID());
		if (session == null || session.player != player) {
			session = new Session(player);
			SESSIONS.put(player.getUUID(), session);
		}
		return session;
	}

	/** Instance du joueur que tient la session de cet UUID, ou null (tests : rien ne retient l'instance d'avant la réapparition). */
	public static @Nullable ServerPlayer sessionPlayer(UUID uuid) {
		Session session = SESSIONS.get(uuid);
		return session == null ? null : session.player;
	}

	public static @Nullable Session existingSession(ServerPlayer player) {
		Session session = SESSIONS.get(player.getUUID());
		return session != null && session.player == player ? session : null;
	}

	/** Réception d'une orientation (thread serveur ; public pour les tests, qui injectent des payloads). */
	public static void onPayload(ServerPlayer player, BodyOrientationPayload payload) {
		Session session = session(player);
		long now = player.level().getGameTime();
		if (!payload.active()) {
			// Retour au regard vanilla : envoyé une seule fois par le client, jamais limité ; le dernier payload du tick l'emporte.
			session.pending = true;
			session.pendingActive = false;
			session.accepted++;
			return;
		}
		if (!takeToken(session, now)) {
			session.rejected++;
			return;
		}
		Quaterniond body = BodyOrientation.sanitize(payload.x(), payload.y(), payload.z(), payload.w(), session.scratch);
		float headPitch = payload.headPitch();
		if (body == null || !Float.isFinite(headPitch) || Math.abs(headPitch) > 90.0F + HEAD_PITCH_SLACK
			|| payload.frameShipId() != expectedFrame(player) || !accepts(player, session, now)) {
			session.rejected++;
			return;
		}
		session.pending = true;
		session.pendingActive = true;
		session.pendingFrame = payload.frameShipId();
		session.pendingBody.set(body);
		session.pendingHeadPitch = Math.clamp(headPitch, -90.0F, 90.0F);
		session.lastActiveTick = now;
		session.accepted++;
	}

	/** Seau à jetons : remplissage depuis le dernier payload, puis un jeton consommé si possible. */
	private static boolean takeToken(Session session, long now) {
		double burst = Math.max(1, SuitSettings.orientationPacketBurst);
		if (session.tokenTick == Long.MIN_VALUE) {
			session.tokens = burst;
		} else if (now > session.tokenTick) {
			session.tokens = Math.min(burst, session.tokens + (now - session.tokenTick) * (double) SuitSettings.orientationPacketsPerTick);
		}
		session.tokenTick = now;
		if (session.tokens < 1.0) {
			return false;
		}
		session.tokens -= 1.0;
		return true;
	}

	/**
	 * Conditions d'acceptation : vivant, ni spectateur, ni assis, ni endormi (sans tolérance) ; jetpack utilisable et
	 * gravité ressentie au plus {@link SuitSettings#freeOrientationExitGravity}, ou moins de
	 * {@link SuitSettings#orientationServerGraceTicks} ticks depuis la dernière fois où ils l'étaient (le client juge sur sa
	 * position et ses bascules prédites, en avance sur le serveur, et se redresse en douceur).
	 */
	static boolean accepts(ServerPlayer player, Session session, long now) {
		if (!FreeFlightRules.eligible(player)) {
			return false;
		}
		if (conditionsMet(player)) {
			session.lastEligibleTick = now;
			return true;
		}
		return now - session.lastEligibleTick < SuitSettings.orientationServerGraceTicks;
	}

	private static boolean conditionsMet(ServerPlayer player) {
		return SuitService.jetpackUsable(player) && feltGravity(player) <= SuitSettings.freeOrientationExitGravity;
	}

	private static double feltGravity(ServerPlayer player) {
		ShipAttachment attachment = ShipAttachable.of(player);
		ShipEntity ship = attachment != null ? ServerShipAttachments.shipOf(player) : null;
		return FreeFlightRules.feltGravity(player, attachment, ship, ship != null ? ship.getTransform() : null);
	}

	/** Repère attendu d'une orientation : celui de l'attache du joueur, −1 s'il n'est pas attaché. */
	private static int expectedFrame(ServerPlayer player) {
		ShipAttachment attachment = ShipAttachable.of(player);
		return attachment == null ? -1 : attachment.shipId;
	}

	/** Fin de tick du niveau : diffusion de l'orientation retenue, retraits. */
	static void endLevelTick(ServerLevel level) {
		if (SESSIONS.isEmpty() || level.players().isEmpty()) {
			return;
		}
		long now = level.getGameTime();
		for (ServerPlayer player : level.players()) {
			Session session = existingSession(player);
			if (session != null) {
				update(player, session, now);
			}
		}
	}

	private static void update(ServerPlayer player, Session session, long now) {
		if (!session.pending && session.broadcast == null) {
			return;
		}
		boolean eligible = FreeFlightRules.eligible(player);
		if (eligible && conditionsMet(player)) {
			session.lastEligibleTick = now;
		}
		boolean accepted = eligible && now - session.lastEligibleTick < SuitSettings.orientationServerGraceTicks;
		int frame = expectedFrame(player);
		if (session.pending) {
			session.pending = false;
			if (!session.pendingActive) {
				remove(player, session);
			} else if (accepted && session.pendingFrame == frame) {
				broadcast(player, session);
			}
		}
		if (session.broadcast != null && (!accepted || session.broadcast.frameShipId() != frame
			|| now - session.lastActiveTick >= SuitSettings.orientationExpiryTicks)) {
			// Conditions perdues, repère changé, ou plus rien d'actif reçu (retour vanilla perdu, client parti ailleurs).
			remove(player, session);
		}
	}

	private static void broadcast(ServerPlayer player, Session session) {
		BodyOrientationState current = session.broadcast;
		if (current != null && current.frameShipId() == session.pendingFrame
			&& BodyOrientation.angle(session.broadcastBody, session.pendingBody) <= SuitSettings.orientationBroadcastDegrees
			&& Math.abs(current.headPitch() - session.pendingHeadPitch) <= SuitSettings.orientationBroadcastDegrees) {
			return;
		}
		BodyOrientationState next = BodyOrientationState.of(session.pendingFrame, session.pendingBody, session.pendingHeadPitch);
		player.setAttached(ModAttachments.BODY_ORIENTATION, next);
		session.broadcast = next;
		session.broadcastBody.set(session.pendingBody);
		session.syncs++;
	}

	private static void remove(ServerPlayer player, Session session) {
		session.broadcast = null;
		if (player.hasAttached(ModAttachments.BODY_ORIENTATION)) {
			player.removeAttached(ModAttachments.BODY_ORIENTATION);
		}
	}

	/** Changement de niveau ou réapparition : plus d'orientation diffusée ni retenue, le client repart du regard vanilla. */
	private static void clear(ServerPlayer player) {
		Session session = existingSession(player);
		if (session != null) {
			session.pending = false;
			session.lastEligibleTick = Long.MIN_VALUE / 2;
			session.lastActiveTick = Long.MIN_VALUE / 2;
			remove(player, session);
		} else if (player.hasAttached(ModAttachments.BODY_ORIENTATION)) {
			player.removeAttached(ModAttachments.BODY_ORIENTATION);
		}
	}
}
