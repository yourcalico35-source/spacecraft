package com.spacecraft.blueprint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.network.ByteBucket;
import com.spacecraft.network.payload.BlueprintContentsPayload;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Synchronisation des projections avec les clients (P9_DESIGN §9.4) : toutes les {@link BlueprintSettings#syncIntervalTicks}
 * ticks, chaque joueur reçoit les projections actives de son niveau dont le projecteur est à moins de
 * {@link BlueprintSettings#hologramRange} blocs ({@link ProjectionPayload}, seulement quand elles apparaissent ou changent),
 * et le retrait de celles qui ne le sont plus. Le contenu d'un plan ({@link BlueprintContentsPayload}) part juste avant la
 * première projection qui l'utilise, une fois : le serveur tient pour chaque joueur une copie conforme des plans que garde
 * son client ({@link PlanCache} de {@value #CLIENT_PLANS} plans, mêmes opérations dans l'ordre des paquets).
 *
 * <p>Audit de sécurité du 2026-12-05, 5.M1 et 1.M1 (projecteurs basculés par une minuterie : jusqu'à 10 Mio/s par joueur) :
 * <ul>
 *   <li>un plan qui n'est plus affiché reste dans la table du client {@value #PLAN_GRACE_TICKS} ticks au moins (délai de grâce
 *       de {@link PlanCache}, au tick du serveur que porte chaque {@link ProjectionPayload}) : une bascule ne le fait plus renvoyer ;</li>
 *   <li>en multijoueur seulement ({@link GridAgent#ownerRequired}), seau d'octets par joueur ({@link BlueprintSettings#viewerPlanBytes}) :
 *       un contenu qui n'y tient pas attend la synchronisation suivante, avec sa projection. Les changements de plan d'une projection
 *       déjà affichée passent en premier, puis les plus proches ; un changement qui doit attendre retire l'ancien plan de l'écran
 *       (jamais un plan périmé affiché). Solo : aucune limite ;</li>
 *   <li>octets de chaque plan encodés une fois ({@link BlueprintData#networkBytes}).</li>
 * </ul>
 *
 * <p>Un plan dont le contenu ne tient pas dans {@link BlueprintContentsPayload#MAX_SIZE} (relu du NBT d'un projecteur, jusqu'aux
 * plafonds absolus de {@link BlueprintData}, au-delà de l'enveloppe des plans) n'est jamais envoyé, ni sa projection : l'encodage
 * du paquet échouerait et déconnecterait le joueur. Une ligne WARN par plan, une seule fois ; le projecteur garde son plan.
 */
public final class ProjectionSync {
	/** Capacité de la table des plans du client, et de sa copie côté serveur (constante commune : jamais un réglage). */
	public static final int CLIENT_PLANS = 16;
	/** Délai de grâce de cette table (ticks du serveur ; constante commune au client et au serveur, jamais un réglage). */
	public static final long PLAN_GRACE_TICKS = 200L;

	/** Clé d'une projection chez le client. */
	record Key(int shipId, BlockPos projector) {
	}

	/** Dernier état envoyé. */
	record Sent(UUID planId, BlueprintTransform transform, Identifier dimension) {
	}

	/** État d'un joueur : projections qu'il a, plans que son client garde. */
	static final class Viewer {
		final Map<Key, Sent> sent = new LinkedHashMap<>();
		final PlanCache<Boolean> plans = new PlanCache<>(CLIENT_PLANS, PLAN_GRACE_TICKS);
		final ByteBucket bytes = new ByteBucket(BlueprintSettings.viewerPlanBytes, BlueprintSettings.viewerPlanBytesPerTick);

		Set<UUID> referenced() {
			Set<UUID> ids = new HashSet<>();
			for (Sent sent : this.sent.values()) {
				ids.add(sent.planId());
			}
			return ids;
		}
	}

	private static final Map<UUID, Viewer> VIEWERS = new HashMap<>();
	/** Plans trop gros pour le paquet de contenu déjà signalés au journal (une ligne par plan). */
	private static final Set<UUID> OVERSIZE_WARNED = new HashSet<>();
	/** Contenus de plans envoyés, projections remises faute d'octets, projections jamais envoyées faute de taille (tests, mesures). */
	private static long contentsSent;
	private static long deferredForBytes;
	private static long hiddenForBytes;
	private static long skippedOversize;

	private ProjectionSync() {
	}

	public static void initialize() {
		ServerTickEvents.END_SERVER_TICK.register(ProjectionSync::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> VIEWERS.remove(handler.player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			VIEWERS.clear();
			OVERSIZE_WARNED.clear();
		});
	}

	private static void tick(MinecraftServer server) {
		if (server.getTickCount() % Math.max(1, BlueprintSettings.syncIntervalTicks) != 0) {
			return;
		}
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (ServerPlayNetworking.canSend(player, ProjectionPayload.TYPE)) {
				sync(player);
			}
		}
	}

	/** Met à jour les projections d'un joueur (public pour les tests). */
	public static void sync(ServerPlayer player) {
		Viewer viewer = VIEWERS.computeIfAbsent(player.getUUID(), uuid -> new Viewer());
		ServerLevel level = player.level();
		Identifier dimension = level.dimension().identifier();
		long tick = level.getServer().getTickCount();
		double range = Math.max(0, BlueprintSettings.hologramRange);
		Vec3 eye = player.getEyePosition();
		// Vue déportée (revue du lot 3, I-B) : projections vues de l'œil du drone, et toujours de celui du corps.
		Vec3 view = RemoteView.viewEyeOrNull(player);
		boolean limited = GridAgent.ownerRequired(level.getServer());
		Map<Key, ProjectorIndex.Entry> visible = new LinkedHashMap<>();
		for (ProjectorIndex.Entry entry : ProjectorIndex.entries(level)) {
			if (RemoteView.nearestDistanceSqr(entry.worldCenter(), eye, view) <= range * range) {
				visible.put(key(entry), entry);
			}
		}
		List<Map.Entry<Key, ProjectorIndex.Entry>> order = new ArrayList<>(visible.entrySet());
		if (limited) {
			// Seau partagé : d'abord les changements de ce que le joueur voit déjà, puis du plus proche au plus loin.
			order.sort(Comparator.<Map.Entry<Key, ProjectorIndex.Entry>>comparingInt(item -> viewer.sent.containsKey(item.getKey()) ? 0 : 1)
				.thenComparingDouble(item -> RemoteView.nearestDistanceSqr(item.getValue().worldCenter(), eye, view)));
		}
		for (Map.Entry<Key, ProjectorIndex.Entry> item : order) {
			ProjectedPlan projection = item.getValue().projection();
			BlueprintData plan = projection.plan();
			Sent wanted = new Sent(plan.id(), projection.transform(), dimension);
			Sent shown = viewer.sent.get(item.getKey());
			if (wanted.equals(shown)) {
				continue;
			}
			if (!viewer.plans.contains(plan.id())) {
				if (!BlueprintContentsPayload.fits(plan)) {
					// Trop gros pour le paquet : ni contenu ni projection (un autre plan affiché à sa place est retiré de l'écran).
					skippedOversize++;
					if (OVERSIZE_WARNED.add(plan.id())) {
						SpaceCraft.LOGGER.warn("Plan {} « {} » : contenu de {} octets au-delà de la taille du paquet ({} octets), projection non envoyée",
							plan.id(), plan.name(), plan.networkBytes().length, BlueprintContentsPayload.MAX_SIZE);
					}
					if (shown != null) {
						ServerPlayNetworking.send(player, ProjectionPayload.removal(item.getKey().shipId(), item.getKey().projector(), shown.dimension(), tick));
						viewer.sent.remove(item.getKey());
						viewer.plans.retain(viewer.referenced(), tick);
					}
					continue;
				}
				if (limited && !viewer.bytes.canSend(tick)) {
					// Seau vide : cette projection (et son contenu) attend la synchronisation suivante ; un autre plan affiché à sa place
					// est retiré de l'écran plutôt que laissé périmé.
					deferredForBytes++;
					if (shown != null) {
						ServerPlayNetworking.send(player, ProjectionPayload.removal(item.getKey().shipId(), item.getKey().projector(), shown.dimension(), tick));
						viewer.sent.remove(item.getKey());
						viewer.plans.retain(viewer.referenced(), tick);
						hiddenForBytes++;
					}
					continue;
				}
				if (limited) {
					viewer.bytes.consume(plan.networkBytes().length);
				}
				ServerPlayNetworking.send(player, new BlueprintContentsPayload(plan));
				viewer.plans.put(plan.id(), Boolean.TRUE);
				contentsSent++;
			}
			BlueprintTransform transform = projection.transform();
			ServerPlayNetworking.send(player, new ProjectionPayload(item.getKey().shipId(), item.getKey().projector(), dimension, false, plan.id(),
				transform.origin(), transform.rotation().index(), transform.anchor(), tick));
			viewer.sent.put(item.getKey(), wanted);
			viewer.plans.retain(viewer.referenced(), tick);
		}
		for (Iterator<Map.Entry<Key, Sent>> it = viewer.sent.entrySet().iterator(); it.hasNext(); ) {
			Map.Entry<Key, Sent> item = it.next();
			if (!visible.containsKey(item.getKey())) {
				ServerPlayNetworking.send(player, ProjectionPayload.removal(item.getKey().shipId(), item.getKey().projector(), item.getValue().dimension(),
					tick));
				it.remove();
				viewer.plans.retain(viewer.referenced(), tick);
			}
		}
	}

	private static Key key(ProjectorIndex.Entry entry) {
		ShipEntity ship = entry.ship();
		return new Key(ship == null ? ProjectionPayload.WORLD : ship.getId(), entry.projectorPos());
	}

	/** Projections envoyées au joueur (tests). */
	public static int sentCount(ServerPlayer player) {
		Viewer viewer = VIEWERS.get(player.getUUID());
		return viewer == null ? 0 : viewer.sent.size();
	}

	/** Contenus de plans envoyés depuis le démarrage (tests, mesures). */
	public static long contentsSent() {
		return contentsSent;
	}

	/** Projections remises à la synchronisation suivante faute d'octets dans le seau du joueur (tests, mesures). */
	public static long deferredForBytes() {
		return deferredForBytes;
	}

	/** Projections jamais envoyées parce que leur plan ne tient pas dans le paquet de contenu (tests, mesures). */
	public static long skippedOversize() {
		return skippedOversize;
	}

	/** Plans périmés retirés de l'écran faute d'octets pour le nouveau plan de leur projecteur (tests, mesures). */
	public static long hiddenForBytes() {
		return hiddenForBytes;
	}

	/** Le client du joueur a-t-il ce plan (copie conforme côté serveur ; tests) ? */
	public static boolean clientHasPlan(ServerPlayer player, UUID planId) {
		Viewer viewer = VIEWERS.get(player.getUUID());
		return viewer != null && viewer.plans.contains(planId);
	}
}
