package com.spacecraft.logic;

import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.network.payload.ButtonLabelsPayload;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.List;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Libellés des boutons pour l'indication de visée du client ({@link ButtonLabelsPayload}) : le client qui vise un panneau les
 * demande, le serveur répond au seul demandeur. Ce sont les inscriptions du panneau, lisibles par qui le regarde : aucun
 * droit n'est demandé, mais le panneau doit être à portée (portée d'interaction + {@value #REACH_MARGIN} blocs, de l'œil au
 * centre du bloc, en repère monde) et le débit est borné ({@value #PER_SECOND} demandes par seconde). Thread du serveur.
 */
public final class ButtonLabels {
	/** Demandes admises par seconde et par joueur (le client en fait une par panneau visé, puis une toutes les 2 s). */
	public static final int PER_SECOND = 10;
	/** Marge de portée, en blocs (la cible bouge entre la visée et la réponse, à bord d'un vaisseau en vol). */
	public static final double REACH_MARGIN = 2.0;
	/** Coordonnées locales admises à bord, comme {@code ShipInteractionService}. */
	private static final double MAX_LOCAL_COORDINATE = 30_000.0;

	private ButtonLabels() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(ButtonLabelsPayload.TYPE, (payload, context) -> onRequest(context.player(), payload));
	}

	/** Demande reçue (public pour les GameTests) : les libellés envoyés, ou null si la demande est écartée. */
	public static @Nullable List<String> onRequest(ServerPlayer player, ButtonLabelsPayload payload) {
		if (!player.isAlive() || player.isSpectator() || !(player.level() instanceof ServerLevel level)) {
			return null;
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.BUTTON_LABELS, PER_SECOND)) {
			return null;
		}
		BlockPos pos = payload.pos();
		GridContext context;
		Vec3 center;
		if (payload.shipId() == ButtonLabelsPayload.WORLD) {
			if (!level.isInValidBounds(pos) || !level.isLoaded(pos)) {
				return null;
			}
			context = StaticGridManager.get(level).contextAt(pos);
			center = Vec3.atCenterOf(pos);
		} else {
			ShipEntity ship = ShipManager.get(level).byId(payload.shipId());
			if (ship == null || ship.isRemoved() || ship.isUnreadable() || Math.abs(pos.getX()) > MAX_LOCAL_COORDINATE
				|| Math.abs(pos.getY()) > MAX_LOCAL_COORDINATE || Math.abs(pos.getZ()) > MAX_LOCAL_COORDINATE) {
				return null;
			}
			context = ship.gridContext();
			center = ship.getTransform().toWorld(Vec3.atCenterOf(pos));
		}
		double reach = player.blockInteractionRange() + REACH_MARGIN;
		// Vue déportée (revue du lot 4) : à portée du corps ou de l'œil du drone, d'où le pilote regarde.
		if (context == null || RemoteView.nearestDistanceSqr(center, player.getEyePosition(), RemoteView.viewEyeOrNull(player)) > reach * reach
			|| !(context.getBlockEntity(pos) instanceof ButtonPanelBlockEntity panel)) {
			return null;
		}
		List<String> labels = panel.labels();
		if (ServerPlayNetworking.canSend(player, ButtonLabelsPayload.TYPE)) {
			ServerPlayNetworking.send(player, new ButtonLabelsPayload(payload.shipId(), pos, labels));
		}
		return labels;
	}
}
