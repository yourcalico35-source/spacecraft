package com.spacecraft.blueprint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.network.ByteBucket;
import com.spacecraft.network.payload.BlueprintContentsPayload;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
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
import org.jspecify.annotations.Nullable;

/**
 * Synchronisation des projections avec les clients (P9_DESIGN §9.4) : toutes les {@link BlueprintSettings#syncIntervalTicks}
 * ticks, chaque joueur reçoit les projections actives de son niveau dont le projecteur est à moins de
 * {@link BlueprintSettings#hologramRange} blocs ({@link ProjectionPayload}, seulement quand elles apparaissent ou changent),
 * et le retrait de celles qui ne le sont plus. Le contenu d'un plan ({@link BlueprintContentsPayload}) part juste avant la
 * première projection qui l'utilise, une fois : le serveur tient pour chaque joueur une copie conforme des plans que garde
 * son client ({@link PlanCache} de {@value #CLIENT_PLANS} plans, mêmes opérations dans l'ordre des paquets). Les couches montrées
 * voyagent avec la projection ; changées par un joueur, elles partent tout de suite ({@link #layersChanged}).
 *
 * <p>Parties mobiles (P9_DESIGN §9.12) : une projection de plus par partie dont la tête est là, envoyée après celle de la grille principale
 * et jamais sans elle ; son placement est dans la grille du vaisseau de la tête, donc une articulation qui bouge n'envoie rien. Retirer la
 * projection principale retire ses parties, des deux côtés, en un seul paquet. Une tête qui paraît ou s'en va part au même tick à ceux qui
 * voient cette projection ({@link #partsChanged}) : sinon la case de la tête resterait à viser alors que la base a déjà la sienne.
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

	/** Clé d'une projection chez le client : son projecteur, et la grille du plan (0 : la principale). */
	record Key(int shipId, BlockPos projector, int part) {
		Key main() {
			return part == 0 ? this : new Key(shipId, projector, 0);
		}
	}

	/**
	 * Dernier état envoyé ; les couches d'une partie mobile sont celles de sa projection principale ({@link ProjectionLayers#ALL} ici), comme les
	 * bases qui ont déjà une tête ({@code headed}, 0 ici).
	 */
	record Sent(UUID planId, BlueprintTransform transform, int gridShip, Identifier dimension, ProjectionLayers layers, int headed) {
	}

	/** État d'un joueur : projections qu'il a, plans que son client garde. */
	static final class Viewer {
		final Map<Key, Sent> sent = new LinkedHashMap<>();
		final PlanCache<Boolean> plans = new PlanCache<>(CLIENT_PLANS, PLAN_GRACE_TICKS);
		final ByteBucket bytes = new ByteBucket(BlueprintSettings.viewerPlanBytes, BlueprintSettings.viewerPlanBytesPerTick);

		/** Oublie cette projection, avec ses parties mobiles si c'est la principale : ce que fait le client au retrait. */
		void forget(Key key) {
			sent.remove(key);
			if (key.part() == 0) {
				sent.keySet().removeIf(other -> other.part() != 0 && other.main().equals(key));
			}
		}

		Set<UUID> referenced() {
			Set<UUID> ids = new HashSet<>();
			for (Sent sent : this.sent.values()) {
				ids.add(sent.planId());
			}
			return ids;
		}
	}

	private static final Map<UUID, Viewer> VIEWERS = new HashMap<>();
	/** Projections principales dont une tête a paru ou est partie à ce tick : leurs spectateurs n'attendent pas l'intervalle. */
	private static final Set<Key> URGENT = new HashSet<>();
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
			URGENT.clear();
			OVERSIZE_WARNED.clear();
		});
	}

	private static void tick(MinecraftServer server) {
		boolean due = server.getTickCount() % Math.max(1, BlueprintSettings.syncIntervalTicks) == 0;
		if (!due && URGENT.isEmpty()) {
			return;
		}
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if ((due || seesUrgent(player)) && ServerPlayNetworking.canSend(player, ProjectionPayload.TYPE)) {
				sync(player);
			}
		}
		URGENT.clear();
	}

	private static boolean seesUrgent(ServerPlayer player) {
		Viewer viewer = VIEWERS.get(player.getUUID());
		return viewer != null && !Collections.disjoint(viewer.sent.keySet(), URGENT);
	}

	/** Une tête a paru ou est partie dans cette projection ({@code main} : sa grille principale) : ses spectateurs le savent à la fin du tick. */
	static void partsChanged(ProjectorIndex.Entry main) {
		URGENT.add(key(main));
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
			Sent wanted = sent(item.getValue(), dimension);
			Sent shown = viewer.sent.get(item.getKey());
			if (wanted.equals(shown)) {
				continue;
			}
			if (item.getKey().part() != 0) {
				// Le contenu du plan part avec la grille principale : si elle attend, ses parties aussi.
				Sent main = viewer.sent.get(item.getKey().main());
				if (main == null || !main.planId().equals(plan.id())) {
					continue;
				}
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
						hide(player, viewer, item.getKey(), shown, tick);
					}
					continue;
				}
				if (limited && !viewer.bytes.canSend(tick)) {
					// Seau vide : cette projection (et son contenu) attend la synchronisation suivante ; un autre plan affiché à sa place
					// est retiré de l'écran plutôt que laissé périmé.
					deferredForBytes++;
					if (shown != null) {
						hide(player, viewer, item.getKey(), shown, tick);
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
			show(player, viewer, item.getKey(), wanted, tick);
		}
		List<Key> gone = new ArrayList<>();
		for (Key key : viewer.sent.keySet()) {
			// Une partie part avec sa projection principale, sans paquet à elle.
			if (!visible.containsKey(key) && (key.part() == 0 || visible.containsKey(key.main()))) {
				gone.add(key);
			}
		}
		for (Key key : gone) {
			hide(player, viewer, key, viewer.sent.get(key), tick);
		}
	}

	private static Sent sent(ProjectorIndex.Entry entry, Identifier dimension) {
		ProjectedPlan projection = entry.projection();
		return new Sent(projection.plan().id(), projection.transform(), shipId(entry.ship()), dimension,
			projection.index() == 0 ? entry.shown().layers() : ProjectionLayers.ALL, projection.index() == 0 ? entry.projector().headedParts() : 0);
	}

	/** Retire une projection de l'écran du joueur, avec ses parties mobiles si c'est la principale. */
	private static void hide(ServerPlayer player, Viewer viewer, Key key, Sent shown, long tick) {
		ServerPlayNetworking.send(player, ProjectionPayload.removal(key.shipId(), key.projector(), key.part(), shown.dimension(), tick));
		viewer.forget(key);
		viewer.plans.retain(viewer.referenced(), tick);
	}

	/** Envoie une projection dont le client a déjà le plan. */
	private static void show(ServerPlayer player, Viewer viewer, Key key, Sent wanted, long tick) {
		BlueprintTransform transform = wanted.transform();
		ServerPlayNetworking.send(player, new ProjectionPayload(key.shipId(), key.projector(), key.part(), wanted.dimension(), false, wanted.planId(),
			wanted.gridShip(), transform.origin(), transform.rotation().index(), transform.anchor(), wanted.layers(), wanted.headed(), tick));
		viewer.sent.put(key, wanted);
		viewer.plans.retain(viewer.referenced(), tick);
	}

	/**
	 * Couches changées par un joueur : envoyées aussitôt à ceux qui ont déjà cette projection, sans attendre la synchronisation. Un
	 * joueur à qui elle n'est pas encore partie, ou qui en est à un autre plan, les recevra avec elle.
	 */
	static void layersChanged(ServerLevel level, int shipId, BlockPos projector) {
		ProjectorIndex.Entry entry = find(level, shipId, projector);
		if (entry == null) {
			return;
		}
		Key key = key(entry);
		Sent wanted = sent(entry, level.dimension().identifier());
		for (ServerPlayer player : level.players()) {
			Viewer viewer = VIEWERS.get(player.getUUID());
			Sent shown = viewer == null ? null : viewer.sent.get(key);
			if (shown != null && shown.planId().equals(wanted.planId()) && shown.dimension().equals(wanted.dimension()) && !shown.equals(wanted)) {
				show(player, viewer, key, wanted, level.getServer().getTickCount());
			}
		}
	}

	/** Projection active que le client désigne ainsi ({@link ProjectionPayload#WORLD} : monde), par sa grille principale, ou null. */
	static ProjectorIndex.@Nullable Entry find(ServerLevel level, int shipId, BlockPos projector) {
		Key wanted = new Key(shipId, projector, 0);
		for (ProjectorIndex.Entry entry : ProjectorIndex.entries(level)) {
			if (key(entry).equals(wanted)) {
				return entry;
			}
		}
		return null;
	}

	private static Key key(ProjectorIndex.Entry entry) {
		return new Key(shipId(entry.carrier()), entry.projectorPos(), entry.projection().index());
	}

	private static int shipId(@Nullable ShipEntity ship) {
		return ship == null ? ProjectionPayload.WORLD : ship.getId();
	}

	/** Projections envoyées au joueur, une par grille du plan (tests). */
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
