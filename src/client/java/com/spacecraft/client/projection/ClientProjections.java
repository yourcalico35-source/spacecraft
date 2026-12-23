package com.spacecraft.client.projection;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.BlueprintTransform;
import com.spacecraft.blueprint.GridCells;
import com.spacecraft.blueprint.PlanCache;
import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.blueprint.ProjectionSync;
import com.spacecraft.client.render.ship.ShipMeshExecutor;
import com.spacecraft.network.payload.BlueprintContentsPayload;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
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
 * <p>Couches (P9_DESIGN §9.11, {@link ProjectionLayers}) : réglage de ce joueur pour chaque projection ({@link #setLayers}), gardé
 * jusqu'à la déconnexion. Une case masquée n'est ni montrée ni visée par la soudeuse à main ; le bilan reste celui de tout le plan.
 */
public final class ClientProjections {
	/** Intervalle de la comparaison dans le monde, et au plus tard à bord (ticks). */
	static final int WORLD_CHECK_TICKS = 10;
	private static final int SHIP_CHECK_TICKS = 40;

	/** Clé d'une projection : vaisseau porteur ({@link ProjectionPayload#WORLD} : monde) et position de grille du projecteur. */
	public record Key(int shipId, BlockPos projector) {
	}

	/** Projection reçue et son hologramme. */
	public static final class Projection {
		final Key key;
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
		ProjectionCompare.Report report = ProjectionCompare.Report.EMPTY;
		ProjectionLayers layers = ProjectionLayers.ALL;
		/** Réglage gardé relu ? Pas avant que le vaisseau porteur soit reçu : c'est lui qui le désigne. */
		boolean layersRead;
		int layerRemaining;
		/** Cases montrées où une soudeuse peut poser un squelette (visée), positions de grille compactes. */
		LongOpenHashSet buildable = new LongOpenHashSet();

		Projection(Key key) {
			this.key = key;
		}

		public Key key() {
			return key;
		}

		public @Nullable BlueprintData plan() {
			return projected == null ? null : projected.plan();
		}

		public ProjectionCompare.Report report() {
			return report;
		}

		/** Couches montrées à ce joueur. */
		public ProjectionLayers layers() {
			return layers;
		}

		/** Nombre de couches de la projection (0 : plan inconnu). */
		public int layerCount() {
			return projected == null ? 0 : ProjectionLayers.count(projected.gridBounds());
		}

		/** Cases restant à construire ou à souder parmi les couches montrées. */
		public int layerRemaining() {
			return layerRemaining;
		}

		public @Nullable HologramMesh mesh() {
			return mesh;
		}

		/** Durée du dernier maillage installé (ns, relevé des cases compris ; mesures, tests). */
		public long lastBuildNanos() {
			return lastBuildNanos;
		}

		/** Quads de l'hologramme installé (0 sans maillage ; mesures, tests). */
		public int meshQuads() {
			HologramMesh current = mesh;
			return current == null ? 0 : current.quadCount();
		}

		public BlueprintTransform transform() {
			return transform;
		}

		/** Vaisseau porteur chez le client (null : monde, ou vaisseau pas encore reçu). */
		public @Nullable ShipEntity ship(ClientLevel level) {
			return key.shipId() == ProjectionPayload.WORLD ? null : ShipManager.get(level).byId(key.shipId());
		}

		public boolean isWorld() {
			return key.shipId() == ProjectionPayload.WORLD;
		}

		/** Squelette posable en cette case de grille (jamais dans une couche masquée) ? */
		public boolean isBuildable(BlockPos gridPos) {
			return buildable.contains(gridPos.asLong());
		}

		/** État prévu en cette case de grille (null : rien au plan, ou plan inconnu). */
		public @Nullable BlockState plannedAt(BlockPos gridPos) {
			ProjectedPlan current = projected;
			ProjectedPlan.Cell cell = current == null ? null : current.cellAt(gridPos);
			return cell == null ? null : cell.projected();
		}
	}

	/** Maillage terminé, à installer sur le fil du client. */
	private record Built(Projection projection, long signature, BlockStateModelSet models, HologramMesh mesh, long nanos) {
	}

	/** Clé d'un réglage gardé : le vaisseau par son UUID (null : monde), son identifiant d'entité change à chaque rechargement. */
	private record LayersKey(@Nullable UUID ship, BlockPos projector) {
	}

	/** Couches choisies pour un plan. */
	private record SavedLayers(UUID planId, ProjectionLayers layers) {
	}

	private static final Map<Key, Projection> PROJECTIONS = new LinkedHashMap<>();
	/** Couches choisies par projection, à part : la projection est retirée puis recréée quand on s'éloigne ou que le courant tombe. */
	private static final Map<LayersKey, SavedLayers> LAYERS = new HashMap<>();
	private static final PlanCache<BlueprintData> PLANS = new PlanCache<>(ProjectionSync.CLIENT_PLANS, ProjectionSync.PLAN_GRACE_TICKS);
	private static final ConcurrentLinkedQueue<Built> BUILT = new ConcurrentLinkedQueue<>();

	private ClientProjections() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(BlueprintContentsPayload.TYPE, (payload, context) -> onContents(payload));
		ClientPlayNetworking.registerGlobalReceiver(ProjectionPayload.TYPE, (payload, context) -> onProjection(payload));
		ClientTickEvents.END_CLIENT_TICK.register(ClientProjections::tick);
		// Vidées aussi à l'entrée dans une partie (fil du client, fin de handleLogin, avant tout ProjectionPayload) : la tâche
		// postée par DISCONNECT (souvent émis sur le fil réseau) ne suffit pas, l'hologramme d'un monde quitté restait affiché
		// dans le monde suivant (captures joint_01 et programme_03 de la fusion du lot 6). Même filet que ClientDocking.
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> clear());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientProjections::clear));
	}

	static void clear() {
		PROJECTIONS.clear();
		LAYERS.clear();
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
	}

	static void onProjection(ProjectionPayload payload) {
		Key key = new Key(payload.shipId(), payload.projector().immutable());
		if (payload.remove()) {
			PROJECTIONS.remove(key);
		} else {
			Projection projection = PROJECTIONS.computeIfAbsent(key, Projection::new);
			projection.dimension = payload.dimension();
			projection.planId = payload.planId();
			projection.transform = new BlueprintTransform(payload.origin(), AxisRotation.byIndex(payload.rotation()), payload.anchor());
			BlueprintData data = PLANS.get(payload.planId());
			projection.projected = null;
			if (data != null) {
				place(projection, data);
			}
		}
		Set<UUID> referenced = new HashSet<>();
		for (Projection projection : PROJECTIONS.values()) {
			referenced.add(projection.planId);
		}
		// Tick du serveur porté par le paquet : même délai de grâce que la copie du serveur (audit 5.M1).
		PLANS.retain(referenced, payload.tick());
	}

	private static void place(Projection projection, BlueprintData data) {
		projection.projected = new ProjectedPlan(data, projection.transform);
		ClientLevel level = Minecraft.getInstance().level;
		readLayers(projection, level == null ? null : projection.ship(level));
		projection.checkedVersion = Long.MIN_VALUE;
		projection.sinceCheck = Integer.MAX_VALUE / 2;
	}

	/** Reprend les couches choisies pour ce plan ; vaisseau pas encore reçu : tout, et relues par {@link #tick} à son arrivée. */
	private static void readLayers(Projection projection, @Nullable ShipEntity ship) {
		LayersKey key = layersKey(projection, ship);
		SavedLayers saved = key == null ? null : LAYERS.get(key);
		ProjectionLayers layers = saved != null && saved.planId().equals(projection.planId) ? saved.layers() : ProjectionLayers.ALL;
		projection.layers = layers.clamped(projection.layerCount());
		projection.layersRead = key != null;
	}

	private static @Nullable LayersKey layersKey(Projection projection, @Nullable ShipEntity ship) {
		return projection.isWorld() || ship != null ? new LayersKey(ship == null ? null : ship.getUUID(), projection.key.projector()) : null;
	}

	/** Change les couches montrées de cette projection (numéro borné) ; la comparaison est refaite au prochain passage de {@link #tick}. */
	public static void setLayers(Projection projection, ProjectionLayers wanted) {
		ProjectionLayers layers = wanted.clamped(projection.layerCount());
		if (projection.projected == null || layers.equals(projection.layers)) {
			return;
		}
		projection.layers = layers;
		ClientLevel level = Minecraft.getInstance().level;
		LayersKey key = layersKey(projection, level == null ? null : projection.ship(level));
		if (key != null) {
			LAYERS.put(key, new SavedLayers(projection.planId, layers));
			projection.layersRead = true;
		}
		projection.sinceCheck = Integer.MAX_VALUE / 2;
	}

	// --- Lecture (rendu, visée, HUD, tests) -------------------------------------------------------------

	/** Projections de la dimension courante dont le plan est connu. */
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

	/** Projection de ce projecteur ({@link ProjectionPayload#WORLD} : monde) si elle est reçue et son plan connu, sinon null. */
	public static @Nullable Projection byKey(int shipId, BlockPos projector) {
		Projection projection = PROJECTIONS.get(new Key(shipId, projector));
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
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		for (Projection projection : current()) {
			projection.sinceCheck++;
			ShipEntity ship = projection.ship(level);
			if (!projection.isWorld() && ship == null) {
				continue;
			}
			if (!projection.layersRead) {
				readLayers(projection, ship);
				projection.sinceCheck = Integer.MAX_VALUE / 2;
			}
			long version = ship == null ? 0L : ship.getStorage().modificationCount();
			boolean due = ship == null ? projection.sinceCheck >= WORLD_CHECK_TICKS
				: version != projection.checkedVersion || projection.sinceCheck >= SHIP_CHECK_TICKS;
			if (due) {
				check(projection, ship, level);
				projection.checkedVersion = version;
				projection.sinceCheck = 0;
			}
			if (projection.checked && !projection.building
				&& (projection.mesh == null || projection.meshSignature != projection.signature || projection.meshModels != models)) {
				schedule(projection, ship, level, models);
			}
		}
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

	/** Comparaison : bilan de tout le plan ; cases posables, restantes et empreinte des couches montrées. */
	private static void check(Projection projection, @Nullable ShipEntity ship, ClientLevel level) {
		ProjectedPlan projected = projection.projected;
		if (projected == null) {
			return;
		}
		ProjectionLayers.Filter layers = projection.layers.filter(projected);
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
		projection.buildable = buildable;
		projection.layerRemaining = remaining[0];
		projection.signature = hash[0];
		projection.checked = true;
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
		ProjectionLayers.Filter layers = projection.layers.filter(projected);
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
