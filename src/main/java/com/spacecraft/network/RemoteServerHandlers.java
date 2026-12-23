package com.spacecraft.network;

import com.spacecraft.content.block.ship.RemoteControlBlock;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.CameraViewRequestPayload;
import com.spacecraft.network.payload.RemoteListPayload;
import com.spacecraft.network.payload.RemoteRequestPayload;
import com.spacecraft.remote.RemoteCandidates;
import com.spacecraft.remote.RemoteMessages;
import com.spacecraft.remote.RemotePreload;
import com.spacecraft.remote.RemoteRules;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.camera.CameraDirectory;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Entrées serveur de la commande à distance (REMOTE_CONTROL_DESIGN, lots 2 et 3) : le paquet {@link RemoteRequestPayload} et la
 * commande de test {@code /spacecraft remote take <x y z>} (commande désignée par sa position dans le monde, comme les autres
 * commandes {@code /spacecraft ship}).
 * <ul>
 *   <li>TAKE : prise en main d'un drone chargé (identifiant d'entité, position locale de sa commande) ; un drone hors des chunks
 *       simulés est d'abord mis en route ({@link RemotePreload#warmUp}) ;</li>
 *   <li>RELEASE : fin de session ;</li>
 *   <li>LIST (lot 3) : drones joignables ({@link RemoteCandidates}), envoyés au client qui sait lire {@link RemoteListPayload} ;</li>
 *   <li>JOIN (lot 3) : drone désigné par son UUID, préparé s'il est hors zone ({@link RemotePreload#join}).</li>
 * </ul>
 * Et les vues de caméra (lot 6, {@link CameraViewRequestPayload}, {@link #onCameraRequest}) : ENTER, NEXT et PREV
 * ({@link RateLimits.Channel#CAMERA_VIEW}, {@value #CAMERA_VIEW_PER_SECOND} par seconde), LOCK ({@link RateLimits.Channel#CAMERA_LOCK},
 * {@value #CAMERA_LOCK_PER_SECOND} par seconde, en plus des plafonds de balayage), EXIT ({@link RateLimits.Channel#CAMERA_EXIT},
 * {@value #CAMERA_EXIT_PER_SECOND} par seconde) ; lot 6B : LIST (caméras
 * visibles, {@link CameraDirectory} ; {@link RateLimits.Channel#CAMERA_LIST}, {@value #CAMERA_LIST_PER_SECOND} par seconde) et JOIN
 * (station hors zone préparée, {@link RemotePreload#joinStation} ; débit des prises en main).
 * Rien n'est cru : débits bornés (prises en main et liaisons : {@link RateLimits.Channel#REMOTE_REQUEST}, {@value #TAKE_PER_SECOND}
 * par seconde ; listes : {@link RateLimits.Channel#REMOTE_LIST}, {@value #LIST_PER_SECOND} par seconde), et {@link RemoteSessions#take}
 * vérifie toutes les conditions.
 */
public final class RemoteServerHandlers {
	/** Prises en main au plus par seconde et par joueur ; rendre la main n'est pas limité (sans session : une lecture). */
	public static final int TAKE_PER_SECOND = 4;
	/** Listes des drones au plus par seconde et par joueur (une passe sur le registre GPS chacune). */
	public static final int LIST_PER_SECOND = 1;
	/** Ouvertures et changements de vue de caméra au plus par seconde et par joueur. */
	public static final int CAMERA_VIEW_PER_SECOND = 8;
	/** Verrouillages au plus par seconde et par joueur (chacun est un balayage). */
	public static final int CAMERA_LOCK_PER_SECOND = 2;
	/** Listes des caméras au plus par seconde et par joueur (lot 6B : une passe sur le registre GPS chacune). */
	public static final int CAMERA_LIST_PER_SECOND = 1;
	/** Sorties de vue au plus par seconde et par joueur (revue du lot 6B, I-2 : large, une sortie ne coûte presque rien). */
	public static final int CAMERA_EXIT_PER_SECOND = 16;

	private RemoteServerHandlers() {
	}

	public static void register() {
		ServerPlayNetworking.registerGlobalReceiver(RemoteRequestPayload.TYPE, (payload, context) -> onRequest(context.player(), payload));
		ServerPlayNetworking.registerGlobalReceiver(CameraViewRequestPayload.TYPE,
			(payload, context) -> onCameraRequest(context.player(), payload));
	}

	/**
	 * Demande de vue de caméra reçue d'un client (public pour les GameTests). Vrai si la vue a été ouverte, changée ou fermée, ou si le
	 * balayage du verrouillage a eu lieu ; {@link CameraViews} vérifie toutes les conditions.
	 */
	public static boolean onCameraRequest(ServerPlayer player, CameraViewRequestPayload payload) {
		return switch (payload.op()) {
			case LIST -> sendCameraList(player);
			case JOIN -> payload.camera() != null
				&& RateLimits.tryConsume(player, RateLimits.Channel.REMOTE_REQUEST, TAKE_PER_SECOND)
				&& RemotePreload.joinStation(player, payload.camera()) != RemotePreload.Outcome.REFUSED;
			case EXIT -> RateLimits.tryConsume(player, RateLimits.Channel.CAMERA_EXIT, CAMERA_EXIT_PER_SECOND) && CameraViews.exit(player);
			case ENTER -> payload.camera() != null
				&& RateLimits.tryConsume(player, RateLimits.Channel.CAMERA_VIEW, CAMERA_VIEW_PER_SECOND)
				&& CameraViews.enter(player, payload.camera()).act();
			case NEXT, PREV -> RateLimits.tryConsume(player, RateLimits.Channel.CAMERA_VIEW, CAMERA_VIEW_PER_SECOND)
				&& CameraViews.cycle(player, payload.op() == CameraViewRequestPayload.Op.NEXT ? 1 : -1).act();
			case LOCK -> RateLimits.tryConsume(player, RateLimits.Channel.CAMERA_LOCK, CAMERA_LOCK_PER_SECOND)
				&& CameraViews.lock(player).act();
		};
	}

	/**
	 * Liste des caméras faite et envoyée sous le débit {@link RateLimits.Channel#CAMERA_LIST} ({@value #CAMERA_LIST_PER_SECOND} par
	 * seconde) : seule porte de la liste demandée par le joueur, LIST ou jointure d'une station déjà chargée (revue du lot 6B, I-1).
	 * Faux si le débit est dépassé.
	 */
	public static boolean sendCameraList(ServerPlayer player) {
		if (!RateLimits.tryConsume(player, RateLimits.Channel.CAMERA_LIST, CAMERA_LIST_PER_SECOND)) {
			return false;
		}
		CameraDirectory.send(player);
		return true;
	}

	/**
	 * Demande reçue d'un client (public pour les GameTests, qui simulent le paquet). Vrai si une session a commencé ou pris fin, si une
	 * préparation a commencé (TAKE, JOIN), ou si la liste a été faite (LIST).
	 */
	public static boolean onRequest(ServerPlayer player, RemoteRequestPayload payload) {
		switch (payload.op()) {
			case RELEASE -> {
				return RemoteSessions.release(player);
			}
			case LIST -> {
				return onList(player);
			}
			case JOIN -> {
				return RateLimits.tryConsume(player, RateLimits.Channel.REMOTE_REQUEST, TAKE_PER_SECOND)
					&& RemotePreload.join(player, payload.ship()) != RemotePreload.Outcome.REFUSED;
			}
			case TAKE_CONTROL -> {
				if (!RateLimits.tryConsume(player, RateLimits.Channel.REMOTE_REQUEST, TAKE_PER_SECOND)) {
					return false;
				}
				ShipEntity ship = ShipManager.get(player.level()).byId(payload.shipId());
				if (ship == null || ship.isRemoved()) {
					// Même refus générique qu'un drone d'autrui (revue du lot 2, I-2).
					RemoteMessages.tell(player, RemoteRules.Refusal.DRONE_UNAVAILABLE.message(Component.empty()));
					return false;
				}
				if (!RemotePreload.simulated(ship)) {
					// Chargé mais pas simulé : ses blocs ne savent ni leur énergie ni leurs antennes ; mis en route d'abord (lot 3).
					return RemotePreload.warmUp(player, ship, payload.pos()) != RemotePreload.Outcome.REFUSED;
				}
				return RemoteSessions.take(player, ship, payload.pos()).accepted();
			}
		}
		return false;
	}

	/** LIST : drones joignables envoyés au client qui sait les lire ; faux si le débit est dépassé. */
	private static boolean onList(ServerPlayer player) {
		if (!RateLimits.tryConsume(player, RateLimits.Channel.REMOTE_LIST, LIST_PER_SECOND)) {
			return false;
		}
		RemoteListPayload list = new RemoteListPayload(RemoteCandidates.list(player));
		if (ServerPlayNetworking.canSend(player, RemoteListPayload.TYPE)) {
			ServerPlayNetworking.send(player, list);
		}
		return true;
	}

	/** Commande à distance d'un vaisseau à la position monde {@code world} du niveau {@code level} : le vaisseau et sa position locale. */
	public record Target(ShipEntity ship, BlockPos local) {
	}

	/**
	 * Commande à distance (en service ou non) d'un vaisseau chargé qui occupe la case monde {@code world}, ou null : le vaisseau dont
	 * la case locale qui contient le centre de cette case porte une commande à distance.
	 */
	public static @Nullable Target targetAt(ServerLevel level, BlockPos world) {
		Vec3 center = Vec3.atCenterOf(world);
		for (ShipEntity ship : ShipManager.get(level).intersecting(new AABB(world).inflate(0.5))) {
			if (ship.isRemoved() || ship.isUnreadable()) {
				continue;
			}
			BlockPos local = BlockPos.containing(ship.getTransform().toLocal(center));
			if (ship.getBlockState(local).getBlock() instanceof RemoteControlBlock) {
				return new Target(ship, local);
			}
		}
		return null;
	}
}
