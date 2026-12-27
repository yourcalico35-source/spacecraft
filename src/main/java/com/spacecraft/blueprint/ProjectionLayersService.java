package com.spacecraft.blueprint;

import com.spacecraft.access.AccessRules;
import com.spacecraft.content.item.WelderItem;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.ProjectionLayersAnswerPayload;
import com.spacecraft.network.payload.ProjectionLayersAnswerPayload.Verdict;
import com.spacecraft.network.payload.ProjectionLayersRequestPayload;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Couches d'une projection changées par un joueur (P9_DESIGN §9.11), côté serveur : le réglage est au projecteur, commun à tous. Une
 * demande est revérifiée en entier : débit ({@link LogicSettings#configPerSecond}, comme les réglages de blocs) ; joueur en état de
 * bâtir ; projection active, à portée d'affichage et du plan que le client connaît ; numéro parmi ses couches ; droit de la bâtir
 * ({@link ProjectionService#mayBuild} : équipage), et non de configurer le bloc. Acceptée, elle part aussitôt à tous ceux qui ont la
 * projection ({@link ProjectionSync#layersChanged}). Toute demande reçoit une réponse : le client montre déjà ce qu'il a demandé et
 * n'en revient que sur un refus. Débit épuisé (serveur ralenti : la seconde du débit compte 20 de ses ticks), la demande n'est pas
 * refusée mais remise à plus tard, sans message. Thread du serveur.
 */
public final class ProjectionLayersService {
	/** Refus sans rapport avec les droits. */
	public static final String REFUSED = "message.spacecraft.projection.layers_refused";

	/** Réponse à une demande. */
	public enum Answer {
		ACCEPTED,
		/** Demandes trop rapprochées : au client de redemander plus tard. */
		TOO_FAST,
		/** Joueur mort, spectateur ou en aventure : aucune soudeuse ne lui obéirait. */
		UNABLE,
		/** Projection éteinte, retirée, ou d'un autre plan que celui du client. */
		STALE,
		/** Projecteur plus loin que {@link BlueprintSettings#hologramRange}. */
		TOO_FAR,
		/** Numéro hors des couches de la projection. */
		OUT_OF_BOUNDS,
		/** Projection d'autrui. */
		DENIED
	}

	private ProjectionLayersService() {
	}

	static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(ProjectionLayersRequestPayload.TYPE, (payload, context) -> request(context.player(), payload));
	}

	/** Demande d'un client : couches changées pour tous, ou refus annoncé (public pour les tests). */
	public static Answer request(ServerPlayer player, ProjectionLayersRequestPayload request) {
		ProjectorBlockEntity projector = null;
		Answer answer = Answer.TOO_FAST;
		if (RateLimits.tryConsume(player, RateLimits.Channel.PROJECTION_LAYERS, LogicSettings.configPerSecond)) {
			ProjectorIndex.Entry entry = ProjectionSync.find(player.level(), request.shipId(), request.projector());
			projector = entry == null ? null : entry.projector();
			answer = check(player, entry, request);
		}
		if (answer == Answer.ACCEPTED) {
			if (projector.setLayers(request.layers())) {
				ProjectionSync.layersChanged(player.level(), request.shipId(), request.projector());
			}
		} else if (answer == Answer.DENIED) {
			player.sendOverlayMessage(Component.translatable(WelderItem.PROJECTION_DENIED,
				AccessRules.ownerLabel(player.level().getServer(), ProjectionService.projectorOwner(projector))));
		} else if (answer != Answer.TOO_FAST) {
			player.sendOverlayMessage(Component.translatable(REFUSED));
		}
		Verdict verdict = switch (answer) {
			case ACCEPTED -> Verdict.ACCEPTED;
			case TOO_FAST -> Verdict.LATER;
			default -> Verdict.REFUSED;
		};
		ServerPlayNetworking.send(player, new ProjectionLayersAnswerPayload(request.sequence(), verdict));
		return answer;
	}

	private static Answer check(ServerPlayer player, ProjectorIndex.@Nullable Entry entry, ProjectionLayersRequestPayload request) {
		if (!player.isAlive() || player.isSpectator() || !player.mayBuild()) {
			return Answer.UNABLE;
		}
		ProjectedPlan projection = entry == null ? null : entry.projector().projection();
		if (projection == null || !projection.plan().id().equals(request.planId())) {
			return Answer.STALE;
		}
		double range = Math.max(0, BlueprintSettings.hologramRange);
		if (entry.worldCenter().distanceToSqr(player.getEyePosition()) > range * range) {
			return Answer.TOO_FAR;
		}
		int layer = request.layers().layer();
		if (layer < 1 || layer > projection.layerCount()) {
			return Answer.OUT_OF_BOUNDS;
		}
		return ProjectionService.mayBuild(player, entry.projector()) ? Answer.ACCEPTED : Answer.DENIED;
	}
}
