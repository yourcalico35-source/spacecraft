package com.spacecraft.ship.physics.world;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipTopologyHooks;
import com.spacecraft.ship.collision.IslandSolver;
import com.spacecraft.ship.dock.ShipDockState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.ShipSimulation;
import com.spacecraft.ship.physics.VehicleGravity;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

/**
 * Monde physique d'un niveau serveur (P8_DESIGN §3.1, §3.2, §4.2, §5.4) : les vaisseaux qui ont tické s'y inscrivent
 * pendant le tick des entités ({@code ShipEntity#tick}, pré-tick), puis toute leur physique s'exécute en fin de tick du
 * niveau, phase {@link #PHYSICS_PHASE} (avant la phase par défaut de Fabric : dégâts de choc, placement des joueurs
 * attachés, combinaisons), suivie du post-tick de chaque vaisseau ({@code ShipEntity#afterPhysics}). Tous les corps sont
 * ainsi en main au même moment, quel que soit l'ordre des entités vanilla : condition des collisions entre vaisseaux.
 *
 * <p>Ordre de fin de tick du niveau posé ici : {@link #PHYSICS_PHASE} → {@code fabric:default} →
 * {@link ShipTopologyHooks#TOPOLOGY_PHASE} (scissions, fusions : lot C) → {@link ShipTopologyHooks#DOCKING_PHASE}
 * (amarrage : lot B).
 *
 * <p><b>Groupes amarrés</b> (lot B, branchés sur les îlots en B5) : seul un vaisseau en mode
 * {@link ShipDockState.PhysicsMode#OWN OWN} a un corps simulé ({@code ShipEntity#physicsBody()}) : un vaisseau seul, ou le
 * membre-repère d'un groupe dynamique, dont le corps est celui du groupe ({@code ClusterBody} : coques de tous les membres
 * en parties, P8_DESIGN §4.1). Les membres {@link ShipDockState.PhysicsMode#FOLLOW FOLLOW} sont portés par ce corps (exclus
 * des obstacles, jamais simulés seuls) et reprennent l'état de mouvement du repère avant les post-ticks ; les membres
 * {@link ShipDockState.PhysicsMode#FROZEN FROZEN} (groupe statique ou retenu) ne sont jamais simulés : ce sont des
 * obstacles de masse infinie. Un groupe étant un seul corps, aucune paire n'est formée entre deux de ses membres.
 *
 * <p><b>Étape</b> ({@link #step}) :
 * <ol>
 *   <li>début de physique de chaque inscrit en mode {@code OWN} ({@code ShipEntity#beginPhysics}) : les corps simulés ce
 *       tick, triés par identifiant d'entité croissant (ordre déterministe) ;</li>
 *   <li>réveil anticipé : un inscrit endormi dont la boîte recoupe la boîte balayée d'un corps qui bouge est réveillé et
 *       simulé dès ce tick (le premier choc conserve ainsi la quantité de mouvement) ; un membre dérivé réveille et fait
 *       simuler son groupe ;</li>
 *   <li>îlots ({@link IslandBuilder}) parmi les obstacles (les autres vaisseaux du niveau qui recoupent la boîte balayée d'un
 *       corps, trouvés par l'index de {@link ShipManager} depuis l'audit 5.H1 : masse infinie) ; un îlot
 *       d'un seul corps sans obstacle suit exactement le chemin d'avant ({@code ShipSimulation}), les autres
 *       {@link IslandSimulation} ;</li>
 *   <li>fin de physique de chaque corps ({@code ShipEntity#finishPhysics}) ; un obstacle endormi qui a reçu une impulsion
 *       au-delà de {@link ShipSettings#wakeImpulseFraction}{@code ·m·g·dt} (au moins 1 N·s) est réveillé pour le tick
 *       suivant, sauf si les corps de son îlot sont tous posés au repos sans force active (ils ne font que peser sur lui) ;
 *       puis les membres dérivés reprennent l'état de mouvement de leur repère ;</li>
 *   <li>post-tick de chaque inscrit ;</li>
 *   <li>réveil par un vaisseau qui bouge (pendant de M11) : les vaisseaux au repos que touche la boîte d'un corps encore en
 *       mouvement (toutes les parties d'un groupe), élargie d'un bloc, sont réveillés (un vaisseau posé sur un autre, ou
 *       sur un membre d'un groupe, ne reste pas suspendu quand celui-ci part).</li>
 * </ol>
 * Un vaisseau retiré ou passé dans un autre niveau entre son inscription et l'étape est ignoré. Une instance par niveau,
 * oubliée au déchargement du niveau et à l'arrêt du serveur. Thread du serveur uniquement.
 */
public final class ShipPhysicsWorld {
	/** Phase de fin de tick du niveau de la physique des vaisseaux, avant {@code fabric:default}. */
	public static final Identifier PHYSICS_PHASE = SpaceCraft.id("ship_physics");
	/** Gravité de référence du seuil de réveil d'un obstacle (m/s²). */
	private static final double WAKE_GRAVITY = 9.81;

	private static final Map<ServerLevel, ShipPhysicsWorld> WORLDS = new HashMap<>();

	private final ServerLevel level;
	/** Vaisseaux inscrits pour l'étape à venir, dans l'ordre du tick des entités. */
	private final List<ShipEntity> registered = new ArrayList<>();
	private final Set<ShipEntity> registeredSet = new ReferenceOpenHashSet<>();
	/** Mémoire des paires de corps en contact (démarrage à chaud d'un tick à l'autre). */
	private final IslandSolver.PairCaches pairCaches = new IslandSolver.PairCaches();
	/** Étapes exécutées (tests, débogage). */
	private long steps;
	/** Durée de la dernière étape (ns) et nombre de vaisseaux simulés (débogage, mesures). */
	private long lastStepNanos;
	private int lastStepShips;
	/** Dernière étape : îlots de plusieurs corps, contacts entre vaisseaux au dernier sous-pas, réveils (mesures, tests). */
	private int lastMultiBodyIslands;
	private int lastPairContacts;
	private int lastWakeUps;
	/** Obstacles retenus par l'index à la dernière étape qui en avait (audit 5.H1 ; mesures, tests). */
	private int lastIndexedObstacles;

	private ShipPhysicsWorld(ServerLevel level) {
		this.level = level;
	}

	/** Ordre des phases et écouteurs ; à appeler une fois à l'initialisation du mod. */
	public static void initialize() {
		ServerTickEvents.END_LEVEL_TICK.addPhaseOrdering(PHYSICS_PHASE, Event.DEFAULT_PHASE);
		ServerTickEvents.END_LEVEL_TICK.addPhaseOrdering(Event.DEFAULT_PHASE, ShipTopologyHooks.TOPOLOGY_PHASE);
		ServerTickEvents.END_LEVEL_TICK.addPhaseOrdering(ShipTopologyHooks.TOPOLOGY_PHASE, ShipTopologyHooks.DOCKING_PHASE);
		ServerTickEvents.END_LEVEL_TICK.register(PHYSICS_PHASE, level -> {
			ShipPhysicsWorld world = WORLDS.get(level);
			if (world != null) {
				world.step();
			}
		});
		ServerLevelEvents.UNLOAD.register((server, level) -> WORLDS.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> WORLDS.clear());
	}

	/** Monde physique du niveau (créé à la première inscription). */
	public static ShipPhysicsWorld get(ServerLevel level) {
		return WORLDS.computeIfAbsent(level, ShipPhysicsWorld::new);
	}

	/** Inscrit un vaisseau qui vient de faire son pré-tick ; une seule fois par étape. */
	public void register(ShipEntity ship) {
		if (registeredSet.add(ship)) {
			registered.add(ship);
		}
	}

	/** Vrai si le vaisseau est inscrit pour l'étape à venir (tests). */
	public boolean isRegistered(ShipEntity ship) {
		return registeredSet.contains(ship);
	}

	public long steps() {
		return steps;
	}

	public long lastStepNanos() {
		return lastStepNanos;
	}

	public int lastStepShips() {
		return lastStepShips;
	}

	/** Îlots de plusieurs corps (ou d'un corps et d'obstacles) résolus à la dernière étape. */
	public int lastMultiBodyIslands() {
		return lastMultiBodyIslands;
	}

	/** Contacts entre vaisseaux au dernier sous-pas de la dernière étape (tous îlots). */
	public int lastPairContacts() {
		return lastPairContacts;
	}

	/** Réveils dus à d'autres vaisseaux (anticipés, par impulsion, par un vaisseau qui bouge) à la dernière étape. */
	public int lastWakeUps() {
		return lastWakeUps;
	}

	/** Obstacles retenus par l'index de {@link ShipManager} à la dernière étape qui en a cherché (mesures, tests). */
	public int lastIndexedObstacles() {
		return lastIndexedObstacles;
	}

	/** Paires de corps dont la mémoire est gardée (tests). */
	public int pairCacheCount() {
		return pairCaches.size();
	}

	/**
	 * Étape de fin de tick du niveau : physique des inscrits (îlots), puis post-tick de chaque inscrit, puis réveils dus aux
	 * vaisseaux qui bougent.
	 */
	void step() {
		if (registered.isEmpty()) {
			return;
		}
		long start = System.nanoTime();
		List<ShipEntity> ships = new ArrayList<>(registered);
		registered.clear();
		registeredSet.clear();
		simulate(ships);
		// Mémoire des paires : seulement à l'étape réelle (pas dans stepForTests, qui ne simule qu'une partie des vaisseaux).
		pairCaches.sweep();
		steps++;
		lastStepShips = ships.size();
		lastStepNanos = System.nanoTime() - start;
	}

	/** Corps simulé ce tick (vaisseau seul ou groupe amarré) et ce qu'il en faut pour la phase large. */
	private static final class Dynamic {
		/** Vaisseau en mode {@code OWN} : le vaisseau seul, ou le membre-repère du groupe. */
		final ShipEntity ship;
		final SimBody body;
		final double[] sweptBox;
		boolean simulated;
		/** Résultat de {@code finishPhysics} : pose à diffuser au post-tick. */
		boolean moved;
		/** Encore en mouvement en fin de tick (réveil des vaisseaux au repos qu'il touche). */
		boolean moving;

		Dynamic(ShipEntity ship, SimBody body, double[] sweptBox) {
			this.ship = ship;
			this.body = body;
			this.sweptBox = sweptBox;
		}
	}

	private void simulate(List<ShipEntity> ships) {
		lastMultiBodyIslands = 0;
		lastPairContacts = 0;
		lastWakeUps = 0;
		double dt = ShipPhysics.TICK_SECONDS;
		List<ShipEntity> accepted = new ArrayList<>(ships.size());
		Set<ShipEntity> acceptedSet = new ReferenceOpenHashSet<>();
		boolean followers = false;
		for (ShipEntity ship : ships) {
			if (accepts(ship) && acceptedSet.add(ship)) {
				accepted.add(ship);
				ship.getCollisionBody().setShipContact(false);
			}
		}
		// 1. Début de physique : seuls les vaisseaux en mode OWN (vaisseau seul, ou membre-repère d'un groupe dynamique, dont
		// le corps est celui du groupe). Les membres dérivés (FOLLOW) suivent ce corps ; les membres figés (FROZEN, groupe
		// statique ou retenu) ne sont jamais simulés : obstacles de masse infinie.
		List<Dynamic> dynamic = new ArrayList<>();
		Set<ShipEntity> inBodies = new ReferenceOpenHashSet<>();
		for (ShipEntity ship : accepted) {
			switch (ship.dock().physicsMode(ship)) {
				case OWN -> {
					if (!inBodies.contains(ship) && ship.beginPhysics()) {
						addDynamic(ship, dynamic, inBodies, dt);
					}
				}
				case FOLLOW -> followers = true;
				case FROZEN -> {
				}
			}
		}
		// 2. Réveil anticipé des inscrits endormis au contact d'un corps qui bouge (inBodies peut compter des membres d'un groupe
		// non inscrits : on ne compare pas les tailles).
		if (!dynamic.isEmpty() && accepted.size() > dynamic.size()) {
			wakeAhead(accepted, acceptedSet, dynamic, inBodies, dt);
		}
		dynamic.sort(Comparator.comparingInt(entry -> entry.ship.getId()));
		// Générateurs de gravité : poids des véhicules à roues et recul des vaisseaux qui les portent, tous à leur pose de début de tick.
		VehicleGravity.prepare(level, dynamic.stream().map(entry -> entry.body).toList(), pairCaches);
		// 3. Îlots.
		ShipPhysics.Settings settings = physicsSettings();
		List<ShipEntity> obstacles = obstacles(inBodies, dynamic);
		if (obstacles.isEmpty() && dynamic.size() <= 1) {
			for (Dynamic entry : dynamic) {
				entry.simulated = ShipSimulation.tick(entry.body, settings, dt);
			}
		} else {
			simulateIslands(dynamic, obstacles, settings, dt);
		}
		// 4. Fin de physique, puis membres dérivés : état de mouvement du repère.
		Map<ShipEntity, Dynamic> byShip = new IdentityHashMap<>();
		for (Dynamic entry : dynamic) {
			entry.moved = entry.ship.finishPhysics(entry.simulated);
			entry.moving = entry.simulated && !entry.body.state().isAtRest(ShipSettings.sleepLinearSpeed, ShipSettings.sleepAngularSpeed);
			byShip.put(entry.ship, entry);
		}
		Set<ShipEntity> movedFollowers = followers ? followFrames(accepted, byShip) : Set.of();
		// 5. Post-tick.
		for (ShipEntity ship : accepted) {
			Dynamic entry = byShip.get(ship);
			// Pose imposée par une articulation hors simulation (groupe statique ou garé, P9) : diffusée comme une pose qui a bougé.
			boolean imposed = ship.dock().consumePoseChanged();
			ship.afterPhysics((entry != null ? entry.moved : movedFollowers.contains(ship)) || imposed);
		}
		// 6. Réveil par un vaisseau qui bouge.
		for (Dynamic entry : dynamic) {
			if (entry.moving) {
				wakeTouched(entry);
			}
		}
	}

	private void addDynamic(ShipEntity ship, List<Dynamic> dynamic, Set<ShipEntity> inBodies, double dt) {
		SimBody body = ship.physicsBody();
		double[] box = new double[6];
		if (!body.collision().worldBox(body.state(), body.centerOfMassLocal(), body.maxLinearAcceleration(), body.maxAngularAcceleration(),
			dt, box)) {
			box = null;
		}
		dynamic.add(new Dynamic(ship, body, box));
		inBodies.add(ship);
		inBodies.addAll(body.members());
	}

	/**
	 * Inscrits endormis (ni garés, ni ancrés) dont l'AABB recoupe la boîte balayée d'un corps qui bouge : réveillés et
	 * simulés dès ce tick. Un membre dérivé d'un groupe touché réveille son repère, qui est simulé avec le corps du groupe (s'il
	 * est inscrit) ; un membre figé reste un obstacle. Un corps au repos (posé sur un vaisseau endormi) ne réveille rien : pas
	 * d'aller-retour de réveils.
	 */
	private void wakeAhead(List<ShipEntity> accepted, Set<ShipEntity> acceptedSet, List<Dynamic> dynamic, Set<ShipEntity> inBodies,
			double dt) {
		List<Dynamic> movers = new ArrayList<>();
		for (Dynamic entry : dynamic) {
			if (entry.sweptBox != null && !entry.body.state().isAtRest(ShipSettings.sleepLinearSpeed, ShipSettings.sleepAngularSpeed)) {
				movers.add(entry);
			}
		}
		if (movers.isEmpty()) {
			return;
		}
		// Audit 5.H1 : seuls les vaisseaux que l'index donne près d'une boîte balayée sont examinés, toujours dans l'ordre des inscrits
		// (aucun vaisseau ne bouge pendant ces réveils : beginPhysics ne déplace rien). Boîte non finie : tous, comme avant.
		Set<ShipEntity> near = nearMovers(movers);
		for (ShipEntity ship : accepted) {
			if (near != null && !near.contains(ship)) {
				continue;
			}
			if (inBodies.contains(ship) || !ship.isAsleep() || ship.isParked() || ship.isAnchored() || ship.getStorage().isEmpty()) {
				continue;
			}
			ShipDockState.PhysicsMode mode = ship.dock().physicsMode(ship);
			if (mode == ShipDockState.PhysicsMode.FROZEN) {
				continue;
			}
			AABB bounds = ship.getWorldBounds();
			for (Dynamic mover : movers) {
				if (intersects(bounds, mover.sweptBox, 0.0)) {
					// Membre dérivé : le réveil est relayé au repère ({@code ShipDockState#onWakeRequested}), simulé à sa place.
					ShipEntity owner = mode == ShipDockState.PhysicsMode.FOLLOW ? ship.dock().frame(ship) : ship;
					ship.wakeUp();
					lastWakeUps++;
					if (owner == ship || acceptedSet.contains(owner) && !inBodies.contains(owner)) {
						if (owner.beginPhysics()) {
							addDynamic(owner, dynamic, inBodies, dt);
						}
					}
					break;
				}
			}
		}
	}

	/**
	 * Vaisseaux candidats d'au moins une boîte balayée de {@code movers} (index de {@link ShipManager}), ou null si une boîte n'est pas
	 * finie : l'appelant les examine alors tous. Sur-ensemble de ceux que {@link #intersects} retiendrait.
	 */
	private @Nullable Set<ShipEntity> nearMovers(List<Dynamic> movers) {
		ShipManager manager = ShipManager.get(level);
		Set<ShipEntity> near = new ReferenceOpenHashSet<>();
		for (Dynamic mover : movers) {
			double[] box = mover.sweptBox;
			if (!finiteAndOrdered(box)) {
				return null;
			}
			manager.forEachNear(box[0], box[2], box[3], box[5], near::add);
		}
		return near;
	}

	/**
	 * Autres vaisseaux chargés du niveau, obstacles possibles (masse infinie ce tick) : ceux qui ne sont portés par aucun corps simulé
	 * (membres d'un groupe simulé exclus), dont les membres d'un groupe statique ou retenu, triés par identifiant.
	 *
	 * <p>Audit de sécurité du 2026-12-05, 5.H1 : seuls ceux dont la boîte recoupe la boîte balayée d'un corps simulé (bornes
	 * comprises, le test de la phase large) sont gardés, trouvés par l'index de {@link ShipManager}. Un obstacle qui ne touche aucun
	 * corps n'entre dans aucun îlot : les îlots, leurs obstacles et leur ordre sont exactement ceux de la liste complète. Si une boîte
	 * balayée n'est pas une boîte finie bien formée (corps vide : boîte « impossible » de {@link #simulateIslands}), la phase large en
	 * décide seule, sur la liste complète, comme avant.
	 */
	private List<ShipEntity> obstacles(Set<ShipEntity> inBodies, List<Dynamic> dynamic) {
		if (dynamic.isEmpty()) {
			return List.of();
		}
		ShipManager manager = ShipManager.get(level);
		if (manager.size() <= inBodies.size()) {
			boolean all = true;
			for (ShipEntity ship : manager.ships()) {
				all &= inBodies.contains(ship);
			}
			if (all) {
				return List.of();
			}
		}
		List<ShipEntity> obstacles = nearObstacles(manager, inBodies, dynamic);
		if (obstacles == null) {
			obstacles = new ArrayList<>();
			for (ShipEntity ship : manager.ships()) {
				if (isObstacle(ship, inBodies)) {
					obstacles.add(ship);
				}
			}
		} else {
			lastIndexedObstacles = obstacles.size();
		}
		obstacles.sort(Comparator.comparingInt(ShipEntity::getId));
		return obstacles;
	}

	/**
	 * Obstacles dont la boîte recoupe une boîte balayée (index), ou null s'il faut la liste complète : une boîte balayée ou une boîte
	 * d'obstacle candidat qui n'est pas finie et bien formée (le balayage d'origine les traite d'une façon qui dépend de toutes les
	 * boîtes : seule la liste complète donne alors le même résultat). Toutes finies et bien formées, la phase large ne retient une paire
	 * que si les deux boîtes se recoupent : ôter un obstacle qui ne recoupe rien ne change aucun îlot.
	 */
	private @Nullable List<ShipEntity> nearObstacles(ShipManager manager, Set<ShipEntity> inBodies, List<Dynamic> dynamic) {
		for (Dynamic entry : dynamic) {
			if (entry.sweptBox == null || !finiteAndOrdered(entry.sweptBox)) {
				return null;
			}
		}
		List<ShipEntity> near = new ArrayList<>();
		Set<ShipEntity> seen = new ReferenceOpenHashSet<>();
		boolean[] degenerate = {false};
		for (Dynamic entry : dynamic) {
			double[] box = entry.sweptBox;
			manager.forEachNear(box[0], box[2], box[3], box[5], ship -> {
				if (degenerate[0] || seen.contains(ship) || !isObstacle(ship, inBodies)) {
					return;
				}
				double[] obstacle = obstacleBox(ship);
				if (!finiteAndOrdered(obstacle)) {
					// Bornes non finies : rangé à part par l'index, donc vu par toute requête ; la liste complète décide.
					degenerate[0] = true;
				} else if (IslandBuilder.overlaps(box, obstacle)) {
					seen.add(ship);
					near.add(ship);
				}
			});
			if (degenerate[0]) {
				return null;
			}
		}
		return near;
	}

	private boolean isObstacle(ShipEntity ship, Set<ShipEntity> inBodies) {
		return !inBodies.contains(ship) && !ship.isRemoved() && ship.level() == level && !ship.isStaleCopy() && !ship.getStorage().isEmpty();
	}

	/** Boîte monde d'un obstacle pour la phase large (celle de {@link #simulateIslands}). */
	private static double[] obstacleBox(ShipEntity ship) {
		AABB bounds = ship.getWorldBounds();
		return new double[] {bounds.minX, bounds.minY, bounds.minZ, bounds.maxX, bounds.maxY, bounds.maxZ};
	}

	/** Boîte finie dont chaque minimum est au plus son maximum. */
	private static boolean finiteAndOrdered(double[] box) {
		for (int k = 0; k < 3; k++) {
			if (!Double.isFinite(box[k]) || !Double.isFinite(box[k + 3]) || box[k] > box[k + 3]) {
				return false;
			}
		}
		return true;
	}

	private void simulateIslands(List<Dynamic> dynamic, List<ShipEntity> obstacles, ShipPhysics.Settings settings, double dt) {
		List<double[]> dynamicBoxes = new ArrayList<>(dynamic.size());
		for (Dynamic entry : dynamic) {
			// Corps vide : boîte impossible à recouper.
			dynamicBoxes.add(entry.sweptBox != null ? entry.sweptBox : new double[] {1, 1, 1, 0, 0, 0});
		}
		List<double[]> obstacleBoxes = new ArrayList<>(obstacles.size());
		for (ShipEntity ship : obstacles) {
			obstacleBoxes.add(obstacleBox(ship));
		}
		for (IslandBuilder.Island island : IslandBuilder.build(dynamicBoxes, obstacleBoxes)) {
			if (island.isSingle()) {
				Dynamic entry = dynamic.get(island.dynamic()[0]);
				entry.simulated = ShipSimulation.tick(entry.body, settings, dt);
				continue;
			}
			lastMultiBodyIslands++;
			List<SimBody> bodies = new ArrayList<>(island.dynamic().length);
			int[] keys = new int[island.dynamic().length];
			for (int i = 0; i < island.dynamic().length; i++) {
				Dynamic entry = dynamic.get(island.dynamic()[i]);
				bodies.add(entry.body);
				keys[i] = entry.ship.getId();
			}
			List<IslandSimulation.Obstacle> islandObstacles = new ArrayList<>(island.obstacles().length);
			for (int index : island.obstacles()) {
				islandObstacles.add(IslandSimulation.Obstacle.of(obstacles.get(index)));
			}
			IslandSimulation.Result result = IslandSimulation.simulate(bodies, keys, islandObstacles, pairCaches, settings, dt);
			lastPairContacts += result.pairContacts();
			// Corps posés au repos, sans force active : ils ne font que peser sur leurs obstacles endormis, qui restent endormis
			// (sinon deux vaisseaux empilés se réveilleraient l'un l'autre à tour de rôle sans jamais dormir ensemble).
			boolean settled = true;
			for (int i = 0; i < island.dynamic().length; i++) {
				SimBody body = dynamic.get(island.dynamic()[i]).body;
				settled &= !result.simulated()[i]
					|| body.state().isAtRest(ShipSettings.sleepLinearSpeed, ShipSettings.sleepAngularSpeed) && !body.keepsAwake();
			}
			for (int i = 0; i < island.dynamic().length; i++) {
				Dynamic entry = dynamic.get(island.dynamic()[i]);
				entry.simulated = result.simulated()[i];
				if (result.dynamicShipContact()[i]) {
					for (ShipEntity member : entry.body.members()) {
						member.getCollisionBody().setShipContact(true);
					}
				}
			}
			for (int j = 0; j < island.obstacles().length; j++) {
				ShipEntity obstacle = obstacles.get(island.obstacles()[j]);
				if (result.obstacleShipContact()[j]) {
					obstacle.getCollisionBody().setShipContact(true);
				}
				// Impulsion d'un vaisseau au repos contre un obstacle endormi : réveillé pour le tick suivant (un membre dérivé relaie
				// le réveil à son repère ; un membre figé, groupe statique ou retenu, reste immobile).
				double threshold = Math.max(1.0, ShipSettings.wakeImpulseFraction * obstacle.getMass() * WAKE_GRAVITY * dt);
				if (!settled && obstacle.isAsleep() && !obstacle.isAnchored() && result.obstacleImpulses()[j] > threshold
					&& obstacle.dock().physicsMode(obstacle) != ShipDockState.PhysicsMode.FROZEN) {
					obstacle.wakeUp();
					lastWakeUps++;
				}
			}
		}
	}

	/**
	 * Membres dérivés d'un groupe dynamique (lot B) : leur pose a été écrite par le corps du groupe ({@code writeBack}) ;
	 * ils reprennent l'état de mouvement du repère, et « ont bougé » (pose à diffuser) si leur repère a bougé à cette étape.
	 * Renvoie ces membres-là.
	 */
	private static Set<ShipEntity> followFrames(List<ShipEntity> accepted, Map<ShipEntity, Dynamic> byShip) {
		Set<ShipEntity> moved = new ReferenceOpenHashSet<>();
		for (ShipEntity ship : accepted) {
			if (ship.dock().physicsMode(ship) != ShipDockState.PhysicsMode.FOLLOW) {
				continue;
			}
			ShipEntity frame = ship.dock().frame(ship);
			ship.mirrorMotionState(frame);
			Dynamic entry = byShip.get(frame);
			if (entry != null && entry.moved) {
				moved.add(ship);
			}
		}
		return moved;
	}

	/** Réveille les vaisseaux au repos que touche la boîte du corps (début et fin du tick), élargie d'un bloc. */
	private void wakeTouched(Dynamic entry) {
		double[] end = new double[6];
		if (!entry.body.collision().worldBox(entry.body.state(), entry.body.centerOfMassLocal(), 0.0, 0.0, 0.0, end)) {
			return;
		}
		double[] box = end.clone();
		if (entry.sweptBox != null) {
			for (int k = 0; k < 3; k++) {
				box[k] = Math.min(box[k], entry.sweptBox[k]);
				box[k + 3] = Math.max(box[k + 3], entry.sweptBox[k + 3]);
			}
		}
		AABB area = new AABB(box[0] - 1.0, box[1] - 1.0, box[2] - 1.0, box[3] + 1.0, box[4] + 1.0, box[5] + 1.0);
		lastWakeUps += ShipManager.wakeRestingTouching(level, area, entry.body.members());
	}

	private static boolean intersects(AABB bounds, double[] box, double margin) {
		return bounds.minX <= box[3] + margin && bounds.maxX >= box[0] - margin
			&& bounds.minY <= box[4] + margin && bounds.maxY >= box[1] - margin
			&& bounds.minZ <= box[5] + margin && bounds.maxZ >= box[2] - margin;
	}

	/** Réglages d'intégration des vaisseaux (mêmes que {@code ShipEntity#simulateRegistered}). */
	static ShipPhysics.Settings physicsSettings() {
		return new ShipPhysics.Settings(ShipSettings.maxLinearSpeed, ShipSettings.maxAngularSpeed, ShipSettings.linearDamping,
			ShipSettings.angularDamping);
	}

	/** Vaisseau encore là, dans ce niveau, et pas une copie périmée. */
	private boolean accepts(ShipEntity ship) {
		return !ship.isRemoved() && ship.level() == level && !ship.isStaleCopy();
	}

	/**
	 * GameTests : physique et post-tick tout de suite pour ces vaisseaux (après leur {@code tick()}), comme à la fin du
	 * tick du niveau ; ils sont retirés de l'étape à venir (pas de double simulation) et peuvent se réinscrire.
	 */
	public void stepForTests(ShipEntity... ships) {
		List<ShipEntity> list = new ArrayList<>(ships.length);
		for (ShipEntity ship : ships) {
			if (registeredSet.remove(ship)) {
				registered.remove(ship);
			}
			list.add(ship);
		}
		simulate(list);
	}
}
