package com.spacecraft.client.projection;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintPart;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.BlueprintTransform;
import com.spacecraft.blueprint.GridCells;
import com.spacecraft.blueprint.PlanCache;
import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.blueprint.ProjectionLayersService;
import com.spacecraft.blueprint.ProjectionSync;
import com.spacecraft.client.render.ship.ShipMeshExecutor;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.network.payload.BlueprintContentsPayload;
import com.spacecraft.network.payload.ProjectionLayersAnswerPayload;
import com.spacecraft.network.payload.ProjectionLayersRequestPayload;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.AxisRotation;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Projections reçues du serveur (P9_DESIGN §9.4), fil du client : {@link ProjectionPayload} (apparition, changement,
 * retrait) et contenu des plans ({@link BlueprintContentsPayload}), gardé dans une {@link PlanCache} dont le serveur tient la
 * copie conforme (mêmes opérations dans l'ordre des paquets : jamais vidée d'elle-même, sauf à la déconnexion).
 *
 * <p>Pour chaque projection de la dimension courante dont le plan est connu, la comparaison plan ↔ réalité
 * ({@link ProjectionCompare}, mêmes règles que le serveur) est refaite quand la grille change (version du stockage d'un
 * vaisseau ; toutes les {@value #WORLD_CHECK_TICKS} ticks dans le monde) : cases à construire, en attente d'appui,
 * indicatives, en conflit, blocs en trop ; les cases construites sont masquées. Si l'empreinte des cases montrées change,
 * l'hologramme est remaillé sur un fil de maillage des vaisseaux ({@link HologramMesh}) et installé au tick suivant ; l'ancien
 * reste affiché jusque-là.
 *
 * <p>Couches (P9_DESIGN §9.11, {@link ProjectionLayers}) : réglage du projecteur, reçu avec la projection et commun à tous. Une case
 * masquée n'est ni montrée ni visée par la soudeuse à main ; le bilan reste celui de tout le plan. Un choix de ce joueur
 * ({@link #setLayers}) se montre aussitôt et part au serveur ; pendant une rafale, une seule demande court à la fois, puis la dernière
 * valeur part seule. Ce joueur garde ce qu'il a choisi jusqu'à la réponse, et revient aux couches du serveur si elle est un refus ;
 * remise à plus tard (débit épuisé, serveur ralenti), elle repart d'elle-même, {@link #MAX_RETRIES} fois au plus.
 *
 * <p>Parties mobiles (P9_DESIGN §9.12) : une projection par grille du plan. Chacune se compare, se maille et se vise dans la grille du vaisseau
 * de sa tête ; les couches et le bilan sont ceux du plan entier, tenus par la projection principale ({@link Projection#main}). Une partie que
 * le serveur n'a pas envoyée attend sa tête : elle se montre en gris, au repos, dans la grille reçue la plus proche parmi celles qui la portent,
 * et ne se vise pas. Seule la case de sa tête se vise, quand la base est là et en état ({@link #resting}). Si la base a déjà une tête
 * ({@link Projection#headed}), rien n'y naîtra : ni la partie ni ce qu'elle porte ne se montrent.
 */
public final class ClientProjections {
	/** Intervalle de la comparaison dans le monde, et au plus tard à bord (ticks). */
	static final int WORLD_CHECK_TICKS = 10;
	private static final int SHIP_CHECK_TICKS = 40;
	/**
	 * Ticks du client entre deux demandes de couches : la moitié du débit admis ({@code LogicSettings#configPerSecond}, compté en ticks du
	 * serveur). Un serveur sous 10 ticks par seconde peut donc remettre une demande à plus tard ({@link #RETRY_TICKS}).
	 */
	private static final int REQUEST_TICKS = 4;
	/** Attente avant de redemander des couches que le serveur a remises à plus tard. */
	private static final int RETRY_TICKS = 20;
	/** Demandes remises à plus tard avant d'abandonner un choix : dix secondes, soit un serveur tombé à 2 ticks par seconde. */
	private static final int MAX_RETRIES = 10;
	/** {@link #resting}, à la place d'un numéro de grille : partie reçue, partie que rien ne montre. */
	private static final int RECEIVED = -1;
	private static final int HIDDEN = -2;

	/**
	 * Clé d'une projection : vaisseau porteur ({@link ProjectionPayload#WORLD} : monde) et position de grille du projecteur, grille du plan (0 :
	 * la principale, k : la k-ième partie mobile).
	 */
	public record Key(int shipId, BlockPos projector, int part) {
		Key main() {
			return part == 0 ? this : new Key(shipId, projector, 0);
		}
	}

	/** Ce qui reste à une partie mobile qui attend sa tête : bilan, et cases parmi les couches montrées. */
	private record Waiting(ProjectionCompare.Report report, int layerRemaining) {
	}

	/**
	 * Partie qui attend sa tête, montrée au repos dans une grille reçue.
	 *
	 * @param plan la partie, dans cette grille
	 * @param head case de sa tête si une soudeuse peut la demander à la base ; sinon null
	 */
	private record Resting(ProjectedPlan plan, @Nullable BlockPos head) {
	}

	/** Projection reçue et son hologramme. */
	public static final class Projection {
		final Key key;
		/** Projection de la grille principale du même projecteur (elle-même pour la principale) : couches et bilan du plan entier. */
		final Projection main;
		/** Vaisseau où les blocs se posent ({@link ProjectionPayload#WORLD} : monde). */
		int gridShip;
		Identifier dimension;
		UUID planId;
		BlueprintTransform transform;
		@Nullable ProjectedPlan projected;
		long checkedVersion = Long.MIN_VALUE;
		int sinceCheck = Integer.MAX_VALUE / 2;
		long signature;
		boolean checked;
		@Nullable HologramMesh mesh;
		long meshSignature;
		@Nullable BlockStateModelSet meshModels;
		boolean building;
		/** Durée du dernier maillage installé, du relevé des cases à la fin du fil de maillage (ns ; mesures). */
		long lastBuildNanos;
		/** Part du fil du client dans le dernier maillage demandé : relevé des cases (ns ; mesures). */
		long lastCaptureNanos;
		/** Bilan de cette grille seule. */
		ProjectionCompare.Report report = ProjectionCompare.Report.EMPTY;
		/** Grille principale : bilan et reste du plan entier ({@link #total}), et parties en attente déjà comptées. */
		ProjectionCompare.Report total = ProjectionCompare.Report.EMPTY;
		int totalRemaining;
		final Map<Integer, Waiting> waiting = new HashMap<>();
		/** Grille principale : parties en attente dont la base a pourtant une tête ({@link ProjectionPayload#headed}). */
		int headed;
		ProjectionLayers layers = ProjectionLayers.ALL;
		/** Dernières couches connues du serveur : celles de {@link #layers}, sauf pendant un choix de ce joueur ({@link #choosing}). */
		ProjectionLayers confirmed = ProjectionLayers.ALL;
		boolean choosing;
		/** Demande en cours : couches demandées et numéro (0 : aucune). */
		ProjectionLayers requested = ProjectionLayers.ALL;
		int awaited;
		/** Fois où ce choix a été remis à plus tard par le serveur. */
		int postponed;
		int layerRemaining;
		/** Cases montrées où une soudeuse peut poser un squelette (visée), positions de grille compactes. */
		LongOpenHashSet buildable = new LongOpenHashSet();
		/** Parmi elles, les têtes à demander à leur base : état prévu de chacune. */
		Map<BlockPos, BlockState> heads = Map.of();

		Projection(Key key, @Nullable Projection main) {
			this.key = key;
			this.main = main == null ? this : main;
		}

		public Key key() {
			return key;
		}

		public @Nullable BlueprintData plan() {
			return projected == null ? null : projected.plan();
		}

		/** Projection de la grille principale du même projecteur : c'est elle que règlent les touches et l'écran. */
		public Projection main() {
			return main;
		}

		/** Bilan du plan entier, parties mobiles comprises. */
		public ProjectionCompare.Report report() {
			return main.total;
		}

		/** Couches montrées (choix de ce joueur compris, avant même la réponse du serveur). */
		public ProjectionLayers layers() {
			return main.layers;
		}

		/** Nombre de couches du plan entier (0 : plan inconnu). */
		public int layerCount() {
			return main.projected == null ? 0 : main.projected.layerCount();
		}

		/** Cases du plan entier restant à construire ou à souder parmi les couches montrées. */
		public int layerRemaining() {
			return main.totalRemaining;
		}

		/**
		 * Rien n'est plus connu de cette grille : placée ailleurs, ou sur une autre tête. Ce qui a été lu d'une grille ne dit rien d'une autre,
		 * ni son bilan (le plan se dirait achevé à tort), ni ses cases posables. Relue au prochain passage de {@link #tick}.
		 */
		private void unread() {
			checkedVersion = Long.MIN_VALUE;
			sinceCheck = Integer.MAX_VALUE / 2;
			checked = false;
			report = ProjectionCompare.Report.EMPTY;
			layerRemaining = 0;
			buildable = new LongOpenHashSet();
			heads = Map.of();
		}

		/** Bilan de cette grille ; pas encore lue (vaisseau de la tête pas encore reçu) : ses blocs sont inconnus, le plan n'est pas achevé. */
		private ProjectionCompare.Report ownReport() {
			return checked || projected == null ? report : ProjectionCompare.Report.unread(projected.grid().blockCount());
		}

		/** Ce qui reste à cette grille dans les couches montrées ; pas encore lue : tous ses blocs. */
		private int ownRemaining() {
			return checked || projected == null ? layerRemaining : projected.grid().blockCount();
		}

		public @Nullable HologramMesh mesh() {
			return mesh;
		}

		/** Durée du dernier maillage installé (ns, relevé des cases compris ; mesures, tests). */
		public long lastBuildNanos() {
			return lastBuildNanos;
		}

		/** Part du fil du client dans le dernier maillage demandé (ns ; mesures, tests). */
		public long lastCaptureNanos() {
			return lastCaptureNanos;
		}

		/** Quads de l'hologramme installé (0 sans maillage ; mesures, tests). */
		public int meshQuads() {
			HologramMesh current = mesh;
			return current == null ? 0 : current.quadCount();
		}

		public BlueprintTransform transform() {
			return transform;
		}

		/** Centre du projecteur, repère monde, ou null si le vaisseau qui le porte n'est pas reçu. */
		@Nullable Vec3 projectorCenter(ClientLevel level) {
			Vec3 center = Vec3.atCenterOf(key.projector());
			if (key.shipId() == ProjectionPayload.WORLD) {
				return center;
			}
			ShipEntity carrier = ShipManager.get(level).byId(key.shipId());
			return carrier == null ? null : carrier.getTransform().toWorld(center);
		}

		/** Vaisseau où les blocs se posent, chez le client (null : monde, ou vaisseau pas encore reçu). */
		public @Nullable ShipEntity ship(ClientLevel level) {
			return gridShip == ProjectionPayload.WORLD ? null : ShipManager.get(level).byId(gridShip);
		}

		public boolean isWorld() {
			return gridShip == ProjectionPayload.WORLD;
		}

		/** Squelette posable en cette case de grille (jamais dans une couche masquée) ? */
		public boolean isBuildable(BlockPos gridPos) {
			return buildable.contains(gridPos.asLong());
		}

		/** État prévu en cette case de grille (null : rien au plan, ou plan inconnu). */
		public @Nullable BlockState plannedAt(BlockPos gridPos) {
			ProjectedPlan current = projected;
			ProjectedPlan.Cell cell = current == null ? null : current.cellAt(gridPos);
			return cell == null ? heads.get(gridPos) : cell.projected();
		}
	}

	/** Maillage terminé, à installer sur le fil du client. */
	private record Built(Projection projection, long signature, BlockStateModelSet models, HologramMesh mesh, long nanos) {
	}

	private static final Map<Key, Projection> PROJECTIONS = new LinkedHashMap<>();
	private static final PlanCache<BlueprintData> PLANS = new PlanCache<>(ProjectionSync.CLIENT_PLANS, ProjectionSync.PLAN_GRACE_TICKS);
	private static final ConcurrentLinkedQueue<Built> BUILT = new ConcurrentLinkedQueue<>();
	/** Numéro de la dernière demande de couches, et ticks avant de pouvoir en envoyer une autre (débit compté par joueur). */
	private static int lastRequest;
	private static int requestCooldown;

	private ClientProjections() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(BlueprintContentsPayload.TYPE, (payload, context) -> onContents(payload));
		ClientPlayNetworking.registerGlobalReceiver(ProjectionPayload.TYPE, (payload, context) -> onProjection(payload));
		ClientPlayNetworking.registerGlobalReceiver(ProjectionLayersAnswerPayload.TYPE, (payload, context) -> onAnswer(payload));
		ClientTickEvents.END_CLIENT_TICK.register(ClientProjections::tick);
		// Vidées aussi à l'entrée dans une partie (fil du client, fin de handleLogin, avant tout ProjectionPayload) : la tâche
		// postée par DISCONNECT (souvent émis sur le fil réseau) ne suffit pas, l'hologramme d'un monde quitté restait affiché
		// dans le monde suivant (captures joint_01 et programme_03 de la fusion du lot 6). Même filet que ClientDocking.
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> clear());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientProjections::clear));
	}

	static void clear() {
		PROJECTIONS.clear();
		PLANS.clear();
		BUILT.clear();
	}

	// --- Réception --------------------------------------------------------------------------------------

	static void onContents(BlueprintContentsPayload payload) {
		BlueprintData data = payload.data();
		PLANS.put(data.id(), data);
		for (Projection projection : PROJECTIONS.values()) {
			if (projection.planId.equals(data.id()) && projection.projected == null) {
				place(projection, data);
			}
		}
		PROJECTIONS.values().forEach(ClientProjections::sum);
	}

	static void onProjection(ProjectionPayload payload) {
		Key key = new Key(payload.shipId(), payload.projector().immutable(), payload.part());
		Projection main = PROJECTIONS.get(key.main());
		if (payload.remove()) {
			PROJECTIONS.remove(key);
			if (key.part() == 0) {
				// Les parties mobiles partent avec elle, comme dans la copie que tient le serveur.
				PROJECTIONS.keySet().removeIf(other -> other.main().equals(key));
			}
		} else if (key.part() == 0 || main != null) {
			Projection projection = PROJECTIONS.computeIfAbsent(key, k -> new Projection(k, k.part() == 0 ? null : main));
			BlueprintTransform transform = new BlueprintTransform(payload.origin(), AxisRotation.byIndex(payload.rotation()), payload.anchor());
			boolean samePlan = payload.planId().equals(projection.planId);
			boolean unmoved = samePlan && projection.projected != null && transform.equals(projection.transform)
				&& payload.gridShip() == projection.gridShip && payload.dimension().equals(projection.dimension);
			projection.gridShip = payload.gridShip();
			projection.dimension = payload.dimension();
			projection.planId = payload.planId();
			projection.transform = transform;
			projection.confirmed = payload.layers();
			projection.headed = payload.headed();
			if (!samePlan) {
				// Autre plan : le choix en cours portait sur l'ancien.
				projection.choosing = false;
				projection.awaited = 0;
			}
			if (unmoved) {
				// Seules les couches ont pu changer : le plan reste placé.
				if (!projection.choosing && !projection.confirmed.equals(projection.layers)) {
					show(projection, projection.confirmed);
					ProjectionLayerKeys.changedByCrew(projection);
				}
			} else {
				BlueprintData data = PLANS.get(payload.planId());
				projection.projected = null;
				if (data != null) {
					place(projection, data);
				}
			}
		}
		if (main != null) {
			// Une tête est apparue ou partie : ce que montre la grille qui porte sa base change aussi.
			recheck(main);
			sum(main);
		}
		Set<UUID> referenced = new HashSet<>();
		for (Projection projection : PROJECTIONS.values()) {
			referenced.add(projection.planId);
		}
		// Tick du serveur porté par le paquet : même délai de grâce que la copie du serveur (audit 5.M1).
		PLANS.retain(referenced, payload.tick());
	}

	/** Place une projection dont le plan est connu ; les parties d'une grille principale déplacée changent de place au repos, donc de couches. */
	private static void place(Projection projection, BlueprintData data) {
		int part = projection.key.part();
		projection.unread();
		if (part != 0) {
			// Le serveur envoie une partie après sa grille principale, et du même plan ; sinon, elle sera placée avec elle.
			projection.projected = part <= data.parts().size() && projection.main.projected != null && projection.main.projected.plan() == data
				? new ProjectedPlan(data, part, projection.transform, data.atRest(part, projection.main.transform)) : null;
			return;
		}
		projection.projected = new ProjectedPlan(data, projection.transform);
		for (Projection other : group(projection)) {
			if (other != projection) {
				other.projected = null;
				other.unread();
				if (other.planId.equals(data.id())) {
					place(other, data);
				}
			}
		}
		show(projection, projection.choosing ? projection.layers : projection.confirmed);
	}

	/** Projections du même projecteur que la grille principale {@code main}, elle comprise. */
	private static List<Projection> group(Projection main) {
		List<Projection> group = new ArrayList<>();
		for (Projection projection : PROJECTIONS.values()) {
			if (projection.main == main) {
				group.add(projection);
			}
		}
		return group;
	}

	/** Montre ces couches (numéro borné) dans tout le plan ; la comparaison est refaite au prochain passage de {@link #tick}. */
	private static void show(Projection main, ProjectionLayers layers) {
		main.layers = layers.clamped(main.layerCount());
		main.waiting.clear();
		recheck(main);
		sum(main);
	}

	/** Toutes les grilles de ce projecteur sont comparées au prochain passage de {@link #tick}. */
	private static void recheck(Projection main) {
		for (Projection projection : group(main)) {
			projection.sinceCheck = Integer.MAX_VALUE / 2;
		}
	}

	/** Bilan du plan entier : les grilles reçues, et les parties qui attendent leur tête. Rien pour une partie : tout est à la principale. */
	private static void sum(Projection main) {
		ProjectedPlan projected = main.projected;
		if (main.main != main || projected == null) {
			return;
		}
		ProjectionCompare.Report total = main.ownReport();
		int remaining = main.ownRemaining();
		for (int part = 1; part <= projected.plan().parts().size(); part++) {
			Projection received = PROJECTIONS.get(new Key(main.key.shipId(), main.key.projector(), part));
			if (received != null && received.projected != null) {
				total = total.plus(received.ownReport());
				remaining += received.ownRemaining();
			} else {
				Waiting waiting = main.waiting.computeIfAbsent(part, index -> waiting(projected, index, main.layers));
				total = total.plus(waiting.report());
				remaining += waiting.layerRemaining();
			}
		}
		main.total = total;
		main.totalRemaining = remaining;
	}

	private static Waiting waiting(ProjectedPlan main, int part, ProjectionLayers layers) {
		BlueprintTransform rest = main.plan().atRest(part, main.transform());
		ProjectedPlan projected = new ProjectedPlan(main.plan(), part, rest, rest);
		ProjectionLayers.Filter filter = layers.filter(projected);
		int[] remaining = new int[1];
		ProjectionCompare.Report report = ProjectionCompare.waiting(projected, ClientProjections::constructible, (gridPos, cell, status) -> {
			if (status.remaining() && filter.cell(gridPos, cell)) {
				remaining[0]++;
			}
		});
		return new Waiting(report, remaining[0]);
	}

	/** Ce joueur change les couches montrées à tous (numéro borné) : aussitôt chez lui, puis sur demande au serveur ({@link #tick}). */
	public static void setLayers(Projection any, ProjectionLayers wanted) {
		Projection projection = any.main;
		ProjectionLayers layers = wanted.clamped(projection.layerCount());
		if (projection.projected == null || layers.equals(projection.layers)) {
			return;
		}
		show(projection, layers);
		projection.choosing = true;
		projection.postponed = 0;
	}

	/** Envoie le choix de ce joueur s'il en reste un à envoyer, qu'aucune demande ne court et que le débit le permet. */
	private static void request(Projection projection) {
		if (!projection.choosing || projection.awaited != 0) {
			return;
		}
		if (projection.layers.equals(projection.confirmed)) {
			projection.choosing = false;
		} else if (requestCooldown == 0) {
			requestCooldown = REQUEST_TICKS;
			projection.awaited = ++lastRequest;
			projection.requested = projection.layers;
			ClientPlayNetworking.send(new ProjectionLayersRequestPayload(projection.key.shipId(), projection.key.projector(), projection.planId,
				projection.requested, projection.awaited));
		}
	}

	/** Réponse à une demande ; celle d'une projection retirée ou passée à un autre plan depuis ne dit plus rien. */
	static void onAnswer(ProjectionLayersAnswerPayload payload) {
		for (Projection projection : PROJECTIONS.values()) {
			if (projection.awaited != payload.sequence()) {
				continue;
			}
			projection.awaited = 0;
			switch (payload.verdict()) {
				case ACCEPTED -> {
					// Rien choisi depuis : fini, le prochain changement reçu est celui d'un autre joueur. Sinon la suite part à son tour.
					projection.confirmed = projection.requested;
					projection.choosing = !projection.layers.equals(projection.confirmed);
					projection.postponed = 0;
				}
				case LATER -> {
					// Le choix reste affiché et repart ({@link #request}) ; le débit est celui du joueur : aucune autre demande d'ici là.
					requestCooldown = RETRY_TICKS;
					if (++projection.postponed > MAX_RETRIES) {
						giveUp(projection);
						LocalPlayer player = Minecraft.getInstance().player;
						if (player != null) {
							player.sendOverlayMessage(Component.translatable(ProjectionLayersService.REFUSED));
						}
					}
				}
				case REFUSED -> giveUp(projection);
			}
			return;
		}
	}

	/** Abandonne le choix de ce joueur et montre de nouveau les couches du serveur. */
	private static void giveUp(Projection projection) {
		projection.choosing = false;
		show(projection, projection.confirmed);
	}

	// --- Lecture (rendu, visée, HUD, tests) -------------------------------------------------------------

	/** Projections de la dimension courante dont le plan est connu, une par grille du plan ; la principale avant ses parties. */
	public static List<Projection> current() {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level == null || PROJECTIONS.isEmpty()) {
			return List.of();
		}
		Identifier dimension = minecraft.level.dimension().identifier();
		List<Projection> result = new ArrayList<>();
		for (Projection projection : PROJECTIONS.values()) {
			if (projection.projected != null && dimension.equals(projection.dimension)) {
				result.add(projection);
			}
		}
		return result;
	}

	/** Projection principale de ce projecteur ({@link ProjectionPayload#WORLD} : monde) si elle est reçue et son plan connu, sinon null. */
	public static @Nullable Projection byKey(int shipId, BlockPos projector) {
		Projection projection = PROJECTIONS.get(new Key(shipId, projector, 0));
		return projection == null || projection.projected == null ? null : projection;
	}

	/** Toutes les projections reçues (tests). */
	public static Collection<Projection> all() {
		return List.copyOf(PROJECTIONS.values());
	}

	/** Plans gardés par le client (tests). */
	public static Set<UUID> knownPlans() {
		return PLANS.ids();
	}

	// --- Comparaison et maillage ------------------------------------------------------------------------

	private static void tick(Minecraft minecraft) {
		Built built;
		while ((built = BUILT.poll()) != null) {
			Projection projection = built.projection();
			projection.building = false;
			if (PROJECTIONS.get(projection.key) == projection) {
				projection.mesh = built.mesh();
				projection.meshSignature = built.signature();
				projection.meshModels = built.models();
				projection.lastBuildNanos = built.nanos();
			}
		}
		ClientLevel level = minecraft.level;
		if (level == null) {
			return;
		}
		if (requestCooldown > 0) {
			requestCooldown--;
		}
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		Set<Projection> changed = new HashSet<>();
		for (Projection projection : current()) {
			if (projection.main == projection) {
				request(projection);
			}
			projection.sinceCheck++;
			ShipEntity ship = projection.ship(level);
			if (!projection.isWorld() && ship == null) {
				continue;
			}
			long version = ship == null ? 0L : ship.getStorage().modificationCount();
			boolean due = ship == null ? projection.sinceCheck >= WORLD_CHECK_TICKS
				: version != projection.checkedVersion || projection.sinceCheck >= SHIP_CHECK_TICKS;
			if (due) {
				check(projection, ship, level);
				changed.add(projection.main);
				projection.checkedVersion = version;
				projection.sinceCheck = 0;
			}
			if (projection.checked && !projection.building
				&& (projection.mesh == null || projection.meshSignature != projection.signature || projection.meshModels != models)) {
				schedule(projection, ship, level, models);
			}
		}
		changed.forEach(ClientProjections::sum);
	}

	/** Règles de la grille de la projection (mêmes que le serveur). */
	private static ProjectionCompare.Rules rules(@Nullable ShipEntity ship) {
		return ship != null ? GridCells.shipRules(ClientProjections::constructible)
			: GridCells.worldRules(ClientProjections::constructible, BlueprintSettings.maxScanVolume);
	}

	private static boolean constructible(BlockState state) {
		return GridCells.constructible(state);
	}

	private static ProjectionCompare.Reader reader(@Nullable ShipEntity ship, ClientLevel level) {
		return ship != null ? GridCells.ship(ship.getStorage()) : GridCells.level(level);
	}

	/**
	 * Parties qui attendent leur tête et que montre cette grille : celles dont elle porte la base, et celles que portent ces parties-là, sauf si la
	 * base a déjà une tête. Vide pour un plan sans partie mobile.
	 */
	private static List<Resting> resting(Projection projection, ProjectedPlan projected, ProjectionCompare.Reader reader) {
		List<BlueprintPart> parts = projected.plan().parts();
		List<Resting> resting = List.of();
		// Grille reçue qui montre chaque partie en attente (parents d'abord) ; RECEIVED : la partie est reçue ; HIDDEN : rien à montrer.
		int[] shownBy = new int[parts.size() + 1];
		for (int index = 1; index <= parts.size(); index++) {
			if (PROJECTIONS.containsKey(new Key(projection.key.shipId(), projection.key.projector(), index))) {
				shownBy[index] = RECEIVED;
				continue;
			}
			BlueprintPart part = parts.get(index - 1);
			int parent = part.parent();
			if ((projection.main.headed & 1 << index - 1) != 0 || parent != 0 && shownBy[parent] == HIDDEN) {
				shownBy[index] = HIDDEN;
				continue;
			}
			boolean next = parent == 0 || shownBy[parent] == RECEIVED;
			shownBy[index] = next ? parent : shownBy[parent];
			if (shownBy[index] == projected.index()) {
				ProjectedPlan plan = projected.atRest(index);
				resting = resting.isEmpty() ? new ArrayList<>() : resting;
				resting.add(new Resting(plan, next ? headCell(projected, plan, part, reader) : null));
			}
		}
		return resting;
	}

	/** Case de la tête que la base de {@code part} peut créer : base du plan en place et en état, case libre ; sinon null. */
	private static @Nullable BlockPos headCell(ProjectedPlan projected, ProjectedPlan plan, BlueprintPart part, ProjectionCompare.Reader reader) {
		BlockPos cell = plan.transform().toGrid(part.head());
		BlockPos base = projected.transform().toGrid(part.base());
		ProjectedPlan.Cell planned = projected.cellAt(base);
		BlockState real = reader.get(base);
		BlockState there = reader.get(cell);
		return planned != null && planned.projected() != null && real != null && BlueprintData.matches(planned.projected(), real)
			&& BuildStage.isOperational(real) && there != null && there.canBeReplaced() && projected.cellAt(cell) == null ? cell : null;
	}

	/** Comparaison d'une grille : son bilan, toutes couches comprises ; cases posables, restantes et empreinte des couches montrées. */
	private static void check(Projection projection, @Nullable ShipEntity ship, ClientLevel level) {
		ProjectedPlan projected = projection.projected;
		if (projected == null) {
			return;
		}
		ProjectionLayers.Filter layers = projection.layers().filter(projected);
		LongOpenHashSet buildable = new LongOpenHashSet();
		int[] remaining = new int[1];
		long[] hash = {1469598103934665603L};
		projection.report = ProjectionCompare.compare(projected, reader(ship, level), rules(ship), new ProjectionCompare.Visitor() {
			@Override
			public void cell(BlockPos gridPos, ProjectedPlan.Cell cell, ProjectionCompare.Status status) {
				if (!layers.cell(gridPos, cell)) {
					return;
				}
				if (status.remaining()) {
					remaining[0]++;
				}
				if (status == ProjectionCompare.Status.MISSING) {
					buildable.add(gridPos.asLong());
				}
				if (status.displayed()) {
					hash[0] = mix(hash[0], gridPos.asLong() * 31 + status.ordinal());
				}
			}

			@Override
			public void extra(BlockPos gridPos, BlockState real) {
				if (layers.extra(gridPos)) {
					hash[0] = mix(hash[0], gridPos.asLong() * 37 + Block.getId(real));
				}
			}
		});
		Map<BlockPos, BlockState> heads = new HashMap<>();
		for (Resting part : resting(projection, projected, reader(ship, level))) {
			hash[0] = mix(hash[0], signature(part, projection.layers()));
			ProjectedPlan.Cell head = part.head() == null ? null : part.plan().cellAt(part.head());
			if (head != null && projection.layers().filter(part.plan()).cell(part.head(), head)) {
				buildable.add(part.head().asLong());
				heads.put(part.head(), head.projected() != null ? head.projected() : head.planState());
			}
		}
		projection.buildable = buildable;
		projection.heads = heads;
		projection.layerRemaining = remaining[0];
		projection.signature = hash[0];
		projection.checked = true;
	}

	/** Empreinte de ce que montre une partie en attente : la partie, sa place, les couches et l'état de sa tête, sans relire ses cases. */
	private static long signature(Resting part, ProjectionLayers layers) {
		BlueprintTransform placement = part.plan().transform();
		return Objects.hash(part.plan().plan().id(), part.plan().index(), placement.origin(), placement.rotation().index(), placement.anchor(),
			layers.mode().ordinal(), layers.layer(), part.head() != null);
	}

	private static long mix(long hash, long value) {
		long h = (hash ^ value) * 0x100000001B3L;
		return h ^ (h >>> 29);
	}

	/**
	 * Relève les cases montrées (fil du client : lecture de la grille, faces cachées contre les voisins montrés ou les blocs
	 * réels opaques), puis maille sur un fil de maillage des vaisseaux. Même empreinte que {@link #check}, couches comprises, sinon
	 * l'hologramme serait refait sans fin.
	 */
	private static void schedule(Projection projection, @Nullable ShipEntity ship, ClientLevel level, BlockStateModelSet models) {
		ProjectedPlan projected = projection.projected;
		if (projected == null) {
			return;
		}
		long started = System.nanoTime();
		ProjectionCompare.Reader reader = reader(ship, level);
		ProjectionLayers.Filter layers = projection.layers().filter(projected);
		Long2ObjectOpenHashMap<HologramMesh.Cell> shown = new Long2ObjectOpenHashMap<>();
		List<BlockPos> extras = new ArrayList<>();
		long[] hash = {1469598103934665603L};
		ProjectionCompare.compare(projected, reader, rules(ship), new ProjectionCompare.Visitor() {
			@Override
			public void cell(BlockPos gridPos, ProjectedPlan.Cell cell, ProjectionCompare.Status status) {
				if (!status.displayed() || !layers.cell(gridPos, cell)) {
					return;
				}
				hash[0] = mix(hash[0], gridPos.asLong() * 31 + status.ordinal());
				int kind = switch (status) {
					case MISSING -> HologramMesh.BUILDABLE;
					case FLOATING -> HologramMesh.FLOATING;
					case INDICATIVE -> HologramMesh.INDICATIVE;
					default -> HologramMesh.CONFLICT;
				};
				BlockState state = cell.projected() != null ? cell.projected() : cell.planState();
				shown.put(gridPos.asLong(), new HologramMesh.Cell(gridPos.immutable(), state, kind, 0));
			}

			@Override
			public void extra(BlockPos gridPos, BlockState real) {
				if (layers.extra(gridPos)) {
					hash[0] = mix(hash[0], gridPos.asLong() * 37 + Block.getId(real));
					extras.add(gridPos.immutable());
				}
			}
		});
		for (Resting part : resting(projection, projected, reader)) {
			hash[0] = mix(hash[0], signature(part, projection.layers()));
			ProjectionLayers.Filter shownLayers = projection.layers().filter(part.plan());
			part.plan().forEachCell((gridPos, cell) -> {
				if (shownLayers.cell(gridPos, cell)) {
					// Deux grilles au repos peuvent se croiser : la case à bâtir l'emporte.
					shown.putIfAbsent(gridPos.asLong(), new HologramMesh.Cell(gridPos.immutable(), cell.projected() != null ? cell.projected()
						: cell.planState(), gridPos.equals(part.head()) ? HologramMesh.BUILDABLE : HologramMesh.WAITING, 0));
				}
			});
		}
		List<HologramMesh.Cell> cells = new ArrayList<>(shown.size());
		BlockPos.MutableBlockPos neighbour = new BlockPos.MutableBlockPos();
		for (HologramMesh.Cell cell : shown.values()) {
			int mask = 0;
			if (cell.kind() != HologramMesh.CONFLICT) {
				for (Direction direction : Direction.values()) {
					neighbour.setWithOffset(cell.pos(), direction);
					HologramMesh.Cell other = shown.get(neighbour.asLong());
					boolean hidden;
					if (other != null) {
						hidden = other.kind() == cell.kind() && other.state().isSolidRender() && cell.state().isSolidRender();
					} else {
						BlockState real = reader.get(neighbour);
						hidden = real != null && real.isSolidRender();
					}
					if (hidden) {
						mask |= 1 << direction.ordinal();
					}
				}
			}
			cells.add(mask == 0 ? cell : new HologramMesh.Cell(cell.pos(), cell.state(), cell.kind(), mask));
		}
		long signature = hash[0];
		projection.signature = signature;
		projection.building = true;
		projection.lastCaptureNanos = System.nanoTime() - started;
		BlockPos origin = projected.transform().origin();
		Runnable task = () -> {
			HologramMesh mesh;
			try {
				mesh = HologramMesh.build(origin, cells, extras, models);
			} catch (RuntimeException e) {
				com.spacecraft.SpaceCraft.LOGGER.error("Hologramme de projection : maillage impossible", e);
				mesh = HologramMesh.EMPTY;
			}
			BUILT.add(new Built(projection, signature, models, mesh, System.nanoTime() - started));
		};
		if (!ShipMeshExecutor.execute(task)) {
			task.run();
		}
	}
}
