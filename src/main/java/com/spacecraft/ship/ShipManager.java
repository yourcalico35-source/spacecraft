package com.spacecraft.ship;

import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.math.ShipTransform;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Index des vaisseaux chargés d'un {@link Level} (serveur ou client). Toutes les requêtes spatiales sur les
 * vaisseaux passent par ici et non par {@code level.getEntities} : les requêtes d'entités vanilla ne
 * parcourent que les sections à ±2 blocs de la zone demandée, et un grand vaisseau dont le centre est loin
 * n'y serait pas trouvé.
 *
 * <p>Alimenté par les événements de chargement/déchargement d'entités (Fabric). Chaque gestionnaire n'est
 * utilisé que par le thread de son niveau ; seule la table des gestionnaires est partagée (solo : serveur
 * intégré + client dans la même JVM). Elle est concurrente et non synchronisée : les collisions des entités
 * (mixin M1) l'interrogent à chaque déplacement, sur les deux threads.
 *
 * <p>Serveur : les vaisseaux au repos (endormis ou garés), seuls concernés par les changements de blocs du monde
 * ({@link #onWorldBlockChanged}), sont indexés par colonne de chunk de leur AABB monde élargie d'un bloc : un
 * changement de bloc ne coûte que les vaisseaux de sa colonne, et non plus tous les vaisseaux chargés. L'index suit
 * chaque vaisseau à la fin de son tick ({@link #updateRestingIndex}) : un vaisseau au repos ne bouge pas, il n'est
 * refait qu'aux transitions (réveil, garage, sommeil) ou quand ses blocs changent.
 *
 * <p><b>Index spatial de tous les vaisseaux</b> (serveur et client, audit de sécurité du 2026-12-05, 5.H1) : les requêtes
 * ({@link #anyIntersecting}, {@link #intersecting}, {@link #raycast}, {@link #nearest}, {@link #forEachNear}) ne testent plus
 * chaque vaisseau chargé, mais les seuls candidats de leurs colonnes ({@link SpatialColumns}), dans l'ordre de {@link #ships()} :
 * même résultat, à l'identique, que le parcours complet, gardé pour les requêtes trop étendues ({@code *Scan}, aussi référence
 * des tests d'équivalence). L'index suit {@link ShipEntity#getWorldBounds} sans jamais la calculer à la place de ses lecteurs :
 * un vaisseau dont la pose est invalidée ({@link #markMoved}) est relu par {@link ShipEntity#peekIndexBounds} avant la requête
 * suivante, et le reste tant que ses bornes ne sont pas en cache.
 *
 * <p><b>Index des champs de gravité</b> (serveur et client) : les vaisseaux qui portent un champ actif, rangés de même selon la boîte
 * monde de leurs champs, bien plus grande que leur coque. {@link #fieldsAt} est lue pour chaque entité à chaque tick (mixin M3) : sans
 * aucun champ actif dans le niveau, elle ne coûte qu'un test ; sinon une colonne, et les vaisseaux dont le champ peut l'atteindre.
 */
public final class ShipManager {
	private static final Map<Level, ShipManager> MANAGERS = new ConcurrentHashMap<>();
	/** Gestionnaire vide renvoyé pour un niveau sans vaisseau (évite de garder une référence au niveau). */
	private static final ShipManager EMPTY = new ShipManager();

	/** Au-delà de ce nombre de colonnes de chunk, un vaisseau au repos est testé à chaque changement (liste à part). */
	private static final int MAX_INDEXED_COLUMNS = 256;

	private final Int2ObjectLinkedOpenHashMap<ShipEntity> ships = new Int2ObjectLinkedOpenHashMap<>();
	/** Serveur : vaisseaux au repos par colonne de chunk ({@link ChunkPos#pack}). */
	private final Long2ObjectOpenHashMap<List<ShipEntity>> restingByColumn = new Long2ObjectOpenHashMap<>();
	/** Serveur : vaisseaux au repos trop étendus pour l'index. */
	private final List<ShipEntity> restingLarge = new ArrayList<>();
	/** Serveur : zone indexée de chaque vaisseau au repos (identifiant d'entité). */
	private final Int2ObjectOpenHashMap<RestingArea> restingAreas = new Int2ObjectOpenHashMap<>();

	/** Colonnes de chunk couvertes (bornes incluses) ; {@code large} : liste à part. */
	private record RestingArea(int minX, int minZ, int maxX, int maxZ, boolean large) {
	}

	/** Marge des requêtes de l'index (blocs) : sur-ensemble sûr malgré les arrondis des rayons et des distances. */
	private static final double QUERY_MARGIN = 1.0e-6;
	/** Index spatial de tous les vaisseaux, par rang de chargement ({@link #rankById}). */
	private final SpatialColumns columns = new SpatialColumns();
	/**
	 * Rang de chaque vaisseau dans l'ordre de {@link #ships} (ordre d'insertion de ses clés) : les candidats triés par rang sortent
	 * dans l'ordre du parcours complet, condition des résultats identiques (premier touché, égalités de distance).
	 */
	private final Int2IntOpenHashMap rankById = new Int2IntOpenHashMap();
	private final Int2ObjectOpenHashMap<ShipEntity> byRank = new Int2ObjectOpenHashMap<>();
	private int nextRank;
	/** Vaisseaux dont les bornes ont pu changer depuis leur dernier rangement dans l'index. */
	private final ReferenceLinkedOpenHashSet<ShipEntity> moved = new ReferenceLinkedOpenHashSet<>();
	/**
	 * Les valeurs de {@link #ships}, par identité : {@link #markMoved} ne lit pas l'identifiant d'entité, que le client n'attribue
	 * qu'après la première pose d'un vaisseau reçu ({@code Entity#recreateFromPacket} : position, puis identifiant).
	 */
	private final ReferenceOpenHashSet<ShipEntity> members = new ReferenceOpenHashSet<>();
	/**
	 * Changements de l'ensemble (vaisseau chargé, déchargé) ou d'une pose ({@link #markMoved}) : un compteur qui avance, pour les mémos
	 * d'un tick qui doivent tomber dès qu'un vaisseau bouge ({@code HullGuard#shipsAround}, M-12.1).
	 */
	private long changes;
	/** Candidats de {@link #anyIntersecting} (sans allocation : appelé à chaque déplacement d'entité). */
	private final IntArrayList scratch = new IntArrayList();
	/**
	 * Rayon englobant (blocs) au-delà duquel un vaisseau est un « très grand vaisseau » pour {@link #collectNear} : rendu par toute
	 * requête, parce qu'en tournant ses extrémités parcourent plus que la portée que l'appelant ajoute à sa zone.
	 */
	public static final double LARGE_RADIUS = 64.0;
	/**
	 * Colonnes au plus d'une requête de {@link #collectNear} (contre-revue du cinquième passage, M4) : la portée des vaisseaux au
	 * retard maximal de 36 ticks (244 blocs de chaque côté) et le plafond d'un balayage (256 blocs) en couvrent au plus 25 × 25 ;
	 * quelques microsecondes de recherche dans la table, quel que soit le nombre de vaisseaux.
	 */
	static final int NEAR_QUERY_CELLS = 1024;
	/** Rangs des très grands vaisseaux ({@link #LARGE_RADIUS}), relus avec l'index ({@link #flushMoved}). */
	private final IntOpenHashSet largeRanks = new IntOpenHashSet();
	/** Candidats de {@link #collectNear} (sans allocation). */
	private final IntArrayList nearScratch = new IntArrayList();
	/** Vaisseaux qui portent au moins un champ de gravité actif, par rang ({@link #rankById}). */
	private final Int2ObjectOpenHashMap<FieldShip> fieldByRank = new Int2ObjectOpenHashMap<>();
	/** Colonnes de leurs boîtes ({@link FieldShip#bounds}), par rang. */
	private final SpatialColumns fieldColumns = new SpatialColumns();
	/** Vaisseaux de {@link #fieldByRank} dont la pose a changé depuis leur dernier rangement. */
	private final ReferenceOpenHashSet<ShipEntity> fieldMoved = new ReferenceOpenHashSet<>();

	/** Vaisseau de l'index des champs et boîte monde de ses champs actifs à son dernier rangement, élargie de {@link #QUERY_MARGIN}. */
	private record FieldShip(ShipEntity ship, AABB bounds) {
	}

	/** Marge (blocs) autour du champ d'un vaisseau qui a tourné ou changé de vitesse dans la fenêtre de {@link #fieldPassed}. */
	private static final double FIELD_PASS_MARGIN = 8.0;
	/** Tampons de {@link #fieldsAt} (sans allocation) : candidats, point local, champ d'un vaisseau, réponse. */
	private final IntArrayList fieldScratch = new IntArrayList();
	private final Vector3d fieldPoint = new Vector3d();
	private final Vector3d fieldVector = new Vector3d();
	private final ShipFieldSum fieldSum = new ShipFieldSum();
	/** Requêtes servies par l'index et par le parcours complet (tests, mesures). */
	private long indexedQueries;
	private long scannedQueries;

	private ShipManager() {
	}

	/** Vaisseaux chargés du niveau (vue vide s'il n'y en a aucun). */
	public static ShipManager get(Level level) {
		return MANAGERS.getOrDefault(level, EMPTY);
	}

	/** Oublie un niveau (déchargement de dimension, déconnexion). */
	public static void forget(Level level) {
		MANAGERS.remove(level);
	}

	public static void onShipLoaded(ShipEntity ship) {
		ShipManager manager = MANAGERS.computeIfAbsent(ship.level(), level -> new ShipManager());
		ShipEntity previous = manager.ships.put(ship.getId(), ship);
		// Rang : une clé déjà présente garde sa place dans la table liée, donc son rang.
		int rank;
		if (previous == null || !manager.rankById.containsKey(ship.getId())) {
			rank = manager.nextRank++;
			manager.rankById.put(ship.getId(), rank);
		} else {
			rank = manager.rankById.get(ship.getId());
			manager.moved.remove(previous);
			manager.fieldMoved.remove(previous);
		}
		manager.byRank.put(rank, ship);
		if (previous != null) {
			manager.members.remove(previous);
		}
		manager.members.add(ship);
		manager.moved.add(ship);
		manager.changes++;
		manager.updateFields(ship);
		if (!ship.level().isClientSide()) {
			manager.reindex(ship);
		}
	}

	/**
	 * La pose du vaisseau a été invalidée, ou ses roues ont changé (audit 5.H1) : ses bornes seront relues avant la prochaine requête
	 * de l'index. Appelé très souvent ({@code ShipEntity#invalidatePose}) : une recherche de table et un ajout dans un ensemble.
	 */
	public static void markMoved(ShipEntity ship) {
		ShipManager manager = MANAGERS.get(ship.level());
		// Par identité, sans getId() : un vaisseau en cours de création côté client n'a pas encore d'identifiant.
		if (manager != null && manager.members.contains(ship)) {
			manager.moved.add(ship);
			manager.changes++;
			if (ship.gravityFields().activeBounds() != null) {
				manager.fieldMoved.add(ship);
			}
		}
	}

	/** Les champs de gravité du vaisseau ont changé ({@code ShipGravityFields}) : posé, réglé, coupé, retiré, ou reçu côté client. */
	public static void markFieldsChanged(ShipEntity ship) {
		ShipManager manager = MANAGERS.get(ship.level());
		// Pas encore chargé : ses champs seront lus à son arrivée (onShipLoaded).
		if (manager != null && manager.members.contains(ship)) {
			manager.updateFields(ship);
		}
	}

	/** Compteur des changements de l'ensemble ou d'une pose de ses vaisseaux : égal, rien n'a bougé ni n'est arrivé ni parti. */
	public long changes() {
		return changes;
	}

	/**
	 * Un bloc du monde a changé (mixin M11, serveur) : les vaisseaux endormis ou garés à son contact se réveillent.
	 * Garde bon marché : rien à faire si le niveau n'a aucun vaisseau au repos ; sinon seuls ceux de la colonne de chunk
	 * du bloc (et les très grands) sont testés.
	 */
	public static void onWorldBlockChanged(Level level, BlockPos pos) {
		ShipManager manager = MANAGERS.get(level);
		if (manager == null || manager.restingAreas.isEmpty()) {
			return;
		}
		List<ShipEntity> column = manager.restingByColumn.get(ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4));
		if (column != null) {
			// Par indice : un réveil ne modifie pas l'index (refait à la fin du tick du vaisseau).
			for (int i = 0; i < column.size(); i++) {
				column.get(i).onWorldBlockChanged(pos);
			}
		}
		for (int i = 0; i < manager.restingLarge.size(); i++) {
			manager.restingLarge.get(i).onWorldBlockChanged(pos);
		}
	}

	/**
	 * Réveil par un vaisseau qui bouge (P8 lot A, pendant de M11, serveur) : les vaisseaux au repos (endormis ou garés) de
	 * l'index dont l'AABB monde recoupe {@code area} sont réveillés, sauf ceux de {@code except} (le corps qui bouge).
	 * Seules les colonnes de chunk de la zone sont parcourues. Renvoie le nombre de vaisseaux réveillés.
	 */
	public static int wakeRestingTouching(Level level, AABB area, Collection<ShipEntity> except) {
		ShipManager manager = MANAGERS.get(level);
		if (manager == null || manager.restingAreas.isEmpty()) {
			return 0;
		}
		List<ShipEntity> woken = new ArrayList<>(2);
		int minX = Mth.floor(area.minX) >> 4;
		int minZ = Mth.floor(area.minZ) >> 4;
		int maxX = Mth.floor(area.maxX) >> 4;
		int maxZ = Mth.floor(area.maxZ) >> 4;
		if ((long) (maxX - minX + 1) * (maxZ - minZ + 1) <= MAX_INDEXED_COLUMNS) {
			for (int x = minX; x <= maxX; x++) {
				for (int z = minZ; z <= maxZ; z++) {
					List<ShipEntity> column = manager.restingByColumn.get(ChunkPos.pack(x, z));
					if (column != null) {
						collectTouching(column, area, except, woken);
					}
				}
			}
		} else {
			for (ShipEntity ship : manager.ships.values()) {
				if (manager.restingAreas.containsKey(ship.getId())) {
					collectTouching(List.of(ship), area, except, woken);
				}
			}
		}
		collectTouching(manager.restingLarge, area, except, woken);
		// Réveil après le parcours : l'index n'est refait qu'en fin de tick du vaisseau.
		for (ShipEntity ship : woken) {
			ship.wakeUp();
		}
		return woken.size();
	}

	private static void collectTouching(List<ShipEntity> candidates, AABB area, Collection<ShipEntity> except, List<ShipEntity> out) {
		for (int i = 0; i < candidates.size(); i++) {
			ShipEntity ship = candidates.get(i);
			if (!ship.isRemoved() && !except.contains(ship) && !out.contains(ship) && ship.reactsToWorldChanges()
				&& ship.getWorldBounds().intersects(area)) {
				out.add(ship);
			}
		}
	}

	/** Fin du tick serveur d'un vaisseau : il entre dans l'index des vaisseaux au repos, en sort ou y change de zone. */
	public static void updateRestingIndex(ShipEntity ship) {
		ShipManager manager = MANAGERS.get(ship.level());
		if (manager != null && manager.ships.get(ship.getId()) == ship) {
			manager.reindex(ship);
		}
	}

	/** Vrai si ce vaisseau est dans l'index des vaisseaux au repos (tests). */
	public boolean isIndexedAsResting(ShipEntity ship) {
		return restingAreas.containsKey(ship.getId());
	}

	private void reindex(ShipEntity ship) {
		RestingArea wanted = !ship.isRemoved() && ship.reactsToWorldChanges() ? areaOf(ship.getWorldBounds()) : null;
		RestingArea current = restingAreas.get(ship.getId());
		if (Objects.equals(wanted, current)) {
			return;
		}
		if (current != null) {
			unindex(ship, current);
		}
		if (wanted != null) {
			restingAreas.put(ship.getId(), wanted);
			if (wanted.large()) {
				restingLarge.add(ship);
			} else {
				for (int x = wanted.minX(); x <= wanted.maxX(); x++) {
					for (int z = wanted.minZ(); z <= wanted.maxZ(); z++) {
						restingByColumn.computeIfAbsent(ChunkPos.pack(x, z), key -> new ArrayList<>(2)).add(ship);
					}
				}
			}
		}
	}

	private void unindex(ShipEntity ship, RestingArea area) {
		restingAreas.remove(ship.getId());
		if (area.large()) {
			restingLarge.remove(ship);
			return;
		}
		for (int x = area.minX(); x <= area.maxX(); x++) {
			for (int z = area.minZ(); z <= area.maxZ(); z++) {
				long key = ChunkPos.pack(x, z);
				List<ShipEntity> column = restingByColumn.get(key);
				if (column != null) {
					column.remove(ship);
					if (column.isEmpty()) {
						restingByColumn.remove(key);
					}
				}
			}
		}
	}

	/** Colonnes des blocs dont le changement peut toucher le vaisseau : AABB monde élargie d'un bloc ({@code ShipEntity}). */
	private static RestingArea areaOf(AABB bounds) {
		int minX = Mth.floor(bounds.minX - 2.0) >> 4;
		int minZ = Mth.floor(bounds.minZ - 2.0) >> 4;
		int maxX = Mth.floor(bounds.maxX + 1.0) >> 4;
		int maxZ = Mth.floor(bounds.maxZ + 1.0) >> 4;
		long columns = (long) (maxX - minX + 1) * (maxZ - minZ + 1);
		return new RestingArea(minX, minZ, maxX, maxZ, columns > MAX_INDEXED_COLUMNS);
	}

	public static void onShipUnloaded(ShipEntity ship) {
		// Un groupe qui le comptait parmi ses membres occupés refait son relevé (ShipCluster#anyOccupied, audit 5.M3).
		Occupancy.changed();
		// Drone commandé à distance (REMOTE_CONTROL_DESIGN, lot 2) : retiré, déchargé, rangé, désassemblé ou en transit, sa session
		// finit (sans session sur le serveur : une lecture de table vide).
		if (!ship.level().isClientSide()) {
			RemoteSessions.onShipRemoved(ship);
		}
		ShipManager manager = MANAGERS.get(ship.level());
		if (manager != null) {
			manager.changes++;
			ShipEntity removed = manager.ships.remove(ship.getId());
			if (manager.rankById.containsKey(ship.getId())) {
				int rank = manager.rankById.remove(ship.getId());
				manager.byRank.remove(rank);
				manager.columns.remove(rank);
				manager.largeRanks.remove(rank);
				manager.removeFields(rank);
			}
			manager.moved.remove(ship);
			manager.fieldMoved.remove(ship);
			manager.members.remove(ship);
			if (removed != null) {
				manager.moved.remove(removed);
				manager.fieldMoved.remove(removed);
				manager.members.remove(removed);
			}
			RestingArea area = manager.restingAreas.get(ship.getId());
			if (area != null) {
				manager.unindex(ship, area);
			}
			if (manager.ships.isEmpty()) {
				// Pas de référence forte au niveau quand il n'y a plus de vaisseau.
				MANAGERS.remove(ship.level(), manager);
			}
		}
	}

	public Collection<ShipEntity> ships() {
		return Collections.unmodifiableCollection(ships.values());
	}

	public int size() {
		return ships.size();
	}

	public @Nullable ShipEntity byId(int entityId) {
		return ships.get(entityId);
	}

	// --- Requêtes spatiales (index, audit 5.H1) -------------------------------------------------------

	/**
	 * Range de nouveau dans l'index les vaisseaux déplacés : bornes lues sans mise en cache ({@link ShipEntity#peekIndexBounds}) ;
	 * un vaisseau dont les bornes ne sont pas encore en cache reste à relire (sa valeur peut encore changer sans invalidation).
	 */
	private void flushMoved() {
		if (moved.isEmpty()) {
			return;
		}
		for (Iterator<ShipEntity> it = moved.iterator(); it.hasNext(); ) {
			ShipEntity ship = it.next();
			int rank = rankById.getOrDefault(ship.getId(), -1);
			if (rank < 0 || byRank.get(rank) != ship) {
				it.remove();
				continue;
			}
			AABB bounds = ship.peekIndexBounds();
			if (bounds == null) {
				columns.putWide(rank);
			} else {
				columns.put(rank, bounds.minX, bounds.minZ, bounds.maxX, bounds.maxZ);
			}
			if (ship.getBoundingRadius() > LARGE_RADIUS) {
				largeRanks.add(rank);
			} else {
				largeRanks.remove(rank);
			}
			if (ship.worldBoundsSettled()) {
				it.remove();
			}
		}
	}

	/** Rangs des candidats de la boîte (triés), ou faux : requête trop étendue, parcours complet. */
	private boolean candidates(double minX, double minZ, double maxX, double maxZ, IntArrayList out) {
		return candidates(minX, minZ, maxX, maxZ, SpatialColumns.MAX_QUERY_CELLS, out);
	}

	private boolean candidates(double minX, double minZ, double maxX, double maxZ, int maxCells, IntArrayList out) {
		flushMoved();
		boolean indexed = columns.query(minX - QUERY_MARGIN, minZ - QUERY_MARGIN, maxX + QUERY_MARGIN, maxZ + QUERY_MARGIN, maxCells, out);
		if (indexed) {
			indexedQueries++;
		} else {
			scannedQueries++;
		}
		return indexed;
	}

	/** Vrai si au moins un vaisseau (non retiré) a une AABB monde qui intersecte la boîte ; sans allocation. */
	public boolean anyIntersecting(AABB box) {
		if (ships.isEmpty()) {
			return false;
		}
		if (!candidates(box.minX, box.minZ, box.maxX, box.maxZ, scratch)) {
			return anyIntersectingScan(box);
		}
		for (int i = 0; i < scratch.size(); i++) {
			ShipEntity ship = byRank.get(scratch.getInt(i));
			if (!ship.isRemoved() && ship.getWorldBounds().intersects(box)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Vaisseaux (non retirés) dont l'AABB monde recoupe la boîte {@code [minX, maxX] × [minY, maxY] × [minZ, maxZ]} (même test que
	 * {@link #anyIntersecting}), ajoutés à {@code out} dans l'ordre de {@link #ships()}. Sans allocation hors de {@code out}, et sans
	 * les très grands vaisseaux ({@link #LARGE_RADIUS}) que {@link #collectNear} ajoute toujours : l'index les range déjà par leurs
	 * bornes courantes. Requête trop étendue : parcours complet. Pour les requêtes ponctuelles et fréquentes (météo sous les vaisseaux,
	 * revue I2 du 2026-12-16).
	 */
	public void collectIntersecting(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, List<ShipEntity> out) {
		if (ships.isEmpty()) {
			return;
		}
		if (!candidates(minX, minZ, maxX, maxZ, scratch)) {
			for (ShipEntity ship : ships.values()) {
				if (!ship.isRemoved() && ship.getWorldBounds().intersects(minX, minY, minZ, maxX, maxY, maxZ)) {
					out.add(ship);
				}
			}
			return;
		}
		for (int i = 0; i < scratch.size(); i++) {
			ShipEntity ship = byRank.get(scratch.getInt(i));
			if (ship != null && !ship.isRemoved() && ship.getWorldBounds().intersects(minX, minY, minZ, maxX, maxY, maxZ)) {
				out.add(ship);
			}
		}
	}

	/** Parcours complet de {@link #anyIntersecting} (requête trop étendue ; référence des tests d'équivalence). */
	public boolean anyIntersectingScan(AABB box) {
		for (ShipEntity ship : ships.values()) {
			if (!ship.isRemoved() && ship.getWorldBounds().intersects(box)) {
				return true;
			}
		}
		return false;
	}

	/** Vaisseaux dont l'AABB monde intersecte la boîte, dans l'ordre de {@link #ships()}. */
	public List<ShipEntity> intersecting(AABB box) {
		IntArrayList ranks = new IntArrayList();
		if (ships.isEmpty() || !candidates(box.minX, box.minZ, box.maxX, box.maxZ, ranks)) {
			return intersectingScan(box);
		}
		List<ShipEntity> result = new ArrayList<>();
		for (int i = 0; i < ranks.size(); i++) {
			ShipEntity ship = byRank.get(ranks.getInt(i));
			if (!ship.isRemoved() && ship.getWorldBounds().intersects(box)) {
				result.add(ship);
			}
		}
		return result;
	}

	/** Parcours complet de {@link #intersecting} (requête trop étendue ; référence des tests d'équivalence). */
	public List<ShipEntity> intersectingScan(AABB box) {
		List<ShipEntity> result = new ArrayList<>();
		for (ShipEntity ship : ships.values()) {
			if (!ship.isRemoved() && ship.getWorldBounds().intersects(box)) {
				result.add(ship);
			}
		}
		return result;
	}

	/**
	 * Candidats d'un balayage du joueur porté ({@code CarrySweep}, audit 5.H1 et 1.H2, cinquième passage) : vaisseaux (non retirés)
	 * dont l'AABB monde courante peut recouper {@code [minX, maxX] × [minZ, maxZ]} (l'appelant y a ajouté la portée de leur
	 * mouvement), plus tous les très grands ({@link #LARGE_RADIUS}), ajoutés à {@code out} dans l'ordre de {@link #ships()}, sans
	 * doublon. Faux, {@code out} inchangée, si la requête est trop étendue : l'appelant parcourt {@link #ships()}. Sans allocation
	 * hors de {@code out}.
	 */
	public boolean collectNear(double minX, double minZ, double maxX, double maxZ, List<ShipEntity> out) {
		if (ships.isEmpty()) {
			return true;
		}
		if (!candidates(minX, minZ, maxX, maxZ, NEAR_QUERY_CELLS, nearScratch)) {
			return false;
		}
		if (!largeRanks.isEmpty()) {
			nearScratch.addAll(largeRanks);
			int[] ranks = nearScratch.elements();
			IntArrays.quickSort(ranks, 0, nearScratch.size());
			int unique = 1;
			for (int i = 1; i < nearScratch.size(); i++) {
				if (ranks[i] != ranks[unique - 1]) {
					ranks[unique++] = ranks[i];
				}
			}
			nearScratch.size(unique);
		}
		for (int i = 0; i < nearScratch.size(); i++) {
			ShipEntity ship = byRank.get(nearScratch.getInt(i));
			if (ship != null && !ship.isRemoved()) {
				out.add(ship);
			}
		}
		return true;
	}

	/** Très grands vaisseaux ({@link #LARGE_RADIUS}) rangés à part par {@link #collectNear} (tests, mesures). */
	public int largeCount() {
		flushMoved();
		return largeRanks.size();
	}

	/**
	 * Vaisseaux (non retirés) candidats d'une boîte monde, dans l'ordre de {@link #ships()} : tous ceux dont l'AABB monde peut la
	 * recouper (bornes comprises), et peut-être d'autres. Le test exact revient à l'appelant. Requête trop étendue : tous les
	 * vaisseaux. Pour les parcours de la physique et des projectiles ({@code ShipPhysicsWorld}).
	 */
	public void forEachNear(double minX, double minZ, double maxX, double maxZ, Consumer<ShipEntity> action) {
		IntArrayList ranks = new IntArrayList();
		if (ships.isEmpty()) {
			return;
		}
		if (!candidates(minX, minZ, maxX, maxZ, ranks)) {
			for (ShipEntity ship : List.copyOf(ships.values())) {
				if (!ship.isRemoved()) {
					action.accept(ship);
				}
			}
			return;
		}
		for (int i = 0; i < ranks.size(); i++) {
			// Rangs copiés : un vaisseau déchargé par l'action elle-même n'a plus de rang (null), il est sauté.
			ShipEntity ship = byRank.get(ranks.getInt(i));
			if (ship != null && !ship.isRemoved()) {
				action.accept(ship);
			}
		}
	}

	/** Premier bloc de vaisseau touché par le segment monde {@code [from, to]} (tous vaisseaux confondus). */
	public Optional<ShipRaycast.Hit> raycast(Vec3 from, Vec3 to) {
		IntArrayList ranks = new IntArrayList();
		if (ships.isEmpty() || !candidates(Math.min(from.x, to.x), Math.min(from.z, to.z), Math.max(from.x, to.x), Math.max(from.z, to.z), ranks)) {
			return raycastScan(from, to);
		}
		ShipRaycast.Hit best = null;
		for (int i = 0; i < ranks.size(); i++) {
			ShipEntity ship = byRank.get(ranks.getInt(i));
			if (ship.isRemoved()) {
				continue;
			}
			ShipRaycast.Hit hit = ShipRaycast.clip(ship, from, to);
			if (hit != null && (best == null || hit.distance() < best.distance())) {
				best = hit;
			}
		}
		return Optional.ofNullable(best);
	}

	/**
	 * Comme {@link #raycast(Vec3, Vec3)}, sans les vaisseaux acceptés par {@code skipped} (balayage d'une caméra : ceux de sa
	 * construction, REMOTE_CONTROL_DESIGN lot 6) : ils sont traversés.
	 */
	public Optional<ShipRaycast.Hit> raycast(Vec3 from, Vec3 to, Predicate<ShipEntity> skipped) {
		IntArrayList ranks = new IntArrayList();
		ShipRaycast.Hit best = null;
		if (ships.isEmpty() || !candidates(Math.min(from.x, to.x), Math.min(from.z, to.z), Math.max(from.x, to.x), Math.max(from.z, to.z), ranks)) {
			for (ShipEntity ship : ships.values()) {
				best = closer(best, ship, from, to, skipped);
			}
			return Optional.ofNullable(best);
		}
		for (int i = 0; i < ranks.size(); i++) {
			best = closer(best, byRank.get(ranks.getInt(i)), from, to, skipped);
		}
		return Optional.ofNullable(best);
	}

	private static ShipRaycast.@Nullable Hit closer(ShipRaycast.@Nullable Hit best, ShipEntity ship, Vec3 from, Vec3 to,
		Predicate<ShipEntity> skipped) {
		if (ship.isRemoved() || skipped.test(ship)) {
			return best;
		}
		ShipRaycast.Hit hit = ShipRaycast.clip(ship, from, to);
		return hit != null && (best == null || hit.distance() < best.distance()) ? hit : best;
	}

	/** Parcours complet de {@link #raycast} (requête trop étendue ; référence des tests d'équivalence). */
	public Optional<ShipRaycast.Hit> raycastScan(Vec3 from, Vec3 to) {
		ShipRaycast.Hit best = null;
		for (ShipEntity ship : ships.values()) {
			if (ship.isRemoved()) {
				continue;
			}
			ShipRaycast.Hit hit = ShipRaycast.clip(ship, from, to);
			if (hit != null && (best == null || hit.distance() < best.distance())) {
				best = hit;
			}
		}
		return Optional.ofNullable(best);
	}

	/** Vaisseau le plus proche (distance au bord de son AABB monde), dans un rayon donné. */
	public Optional<ShipEntity> nearest(Vec3 point, double maxDistance) {
		IntArrayList ranks = new IntArrayList();
		if (ships.isEmpty() || !(maxDistance >= 0.0)
			|| !candidates(point.x - maxDistance, point.z - maxDistance, point.x + maxDistance, point.z + maxDistance, ranks)) {
			return nearestScan(point, maxDistance);
		}
		ShipEntity best = null;
		double bestDistanceSq = maxDistance * maxDistance;
		for (int i = 0; i < ranks.size(); i++) {
			ShipEntity ship = byRank.get(ranks.getInt(i));
			if (ship.isRemoved()) {
				continue;
			}
			double distanceSq = ship.getWorldBounds().distanceToSqr(point);
			if (distanceSq <= bestDistanceSq) {
				bestDistanceSq = distanceSq;
				best = ship;
			}
		}
		return Optional.ofNullable(best);
	}

	/** Parcours complet de {@link #nearest} (requête trop étendue ; référence des tests d'équivalence). */
	public Optional<ShipEntity> nearestScan(Vec3 point, double maxDistance) {
		ShipEntity best = null;
		double bestDistanceSq = maxDistance * maxDistance;
		for (ShipEntity ship : ships.values()) {
			if (ship.isRemoved()) {
				continue;
			}
			double distanceSq = ship.getWorldBounds().distanceToSqr(point);
			if (distanceSq <= bestDistanceSq) {
				bestDistanceSq = distanceSq;
				best = ship;
			}
		}
		return Optional.ofNullable(best);
	}

	// --- Champs de gravité ----------------------------------------------------------------------------

	/** Le vaisseau (présent) entre dans l'index des champs, y est rangé de nouveau, ou en sort s'il n'a plus de champ actif. */
	private void updateFields(ShipEntity ship) {
		int rank = rankById.get(ship.getId());
		AABB bounds = ship.peekFieldBounds();
		if (bounds == null) {
			removeFields(rank);
		} else {
			fieldByRank.put(rank, new FieldShip(ship, bounds.inflate(QUERY_MARGIN)));
			fieldColumns.put(rank, bounds.minX, bounds.minZ, bounds.maxX, bounds.maxZ);
		}
	}

	/** Sans effet si le vaisseau n'y est pas. */
	private void removeFields(int rank) {
		if (fieldByRank.remove(rank) != null) {
			fieldColumns.remove(rank);
			// La dernière réponse ne retient pas un vaisseau parti.
			fieldSum.clear();
		}
	}

	/**
	 * Champs de gravité des vaisseaux au point monde, sauf ceux de {@code except} (le porteur d'une entité à bord, dont le champ est lu dans
	 * son repère), ou null s'il n'y en a aucun. Tampon réutilisé : à lire avant la requête suivante. Aucune allocation.
	 */
	public @Nullable ShipFieldSum fieldsAt(double x, double y, double z, @Nullable ShipEntity except) {
		return fieldsAt(x, y, z, except, null);
	}

	/** Comme {@link #fieldsAt}, sans les champs de {@code ship} ni de son groupe amarré : ceux qui peuvent l'attirer (véhicule à roues). */
	public @Nullable ShipFieldSum fieldsAround(double x, double y, double z, ShipEntity ship) {
		return fieldsAt(x, y, z, ship, ship.dock().cluster());
	}

	private @Nullable ShipFieldSum fieldsAt(double x, double y, double z, @Nullable ShipEntity except, @Nullable ShipCluster exceptGroup) {
		if (fieldByRank.isEmpty()) {
			return null;
		}
		if (!fieldMoved.isEmpty()) {
			for (ShipEntity ship : fieldMoved) {
				updateFields(ship);
			}
			fieldMoved.clear();
		}
		if (!fieldColumns.query(x - QUERY_MARGIN, z - QUERY_MARGIN, x + QUERY_MARGIN, z + QUERY_MARGIN, fieldScratch)) {
			// Refusée pour un point non fini seulement : il n'est dans aucun champ.
			return null;
		}
		fieldSum.clear();
		for (int i = 0; i < fieldScratch.size(); i++) {
			FieldShip entry = fieldByRank.get(fieldScratch.getInt(i));
			ShipEntity ship = entry.ship();
			// La boîte du monde d'abord : des vaisseaux empilés partagent leurs colonnes, sans calcul de repère pour chacun.
			if (!entry.bounds().contains(x, y, z) || ship == except || exceptGroup != null && ship.dock().cluster() == exceptGroup
				|| ship.isRemoved() || ship.isUnreadable()) {
				continue;
			}
			ShipTransform pose = ship.getTransform();
			pose.worldToLocal(x, y, z, fieldPoint);
			fieldVector.zero();
			if (!ship.gravityFields().addSum(fieldPoint.x, fieldPoint.y, fieldPoint.z, fieldVector)) {
				continue;
			}
			// Norme prise avant la rotation : deux champs de 1 g restent à égalité stricte.
			double strengthSq = fieldVector.lengthSquared();
			if (strengthSq > 0.0) {
				pose.rotation().transform(fieldVector);
				fieldSum.add(ship, fieldVector, strengthSq);
			}
		}
		return fieldSum.strongest() == null ? null : fieldSum;
	}

	/**
	 * Ce point a-t-il été dans le champ de gravité d'un vaisseau à l'une de ses poses des {@code lag} derniers ticks (celle que voyait un
	 * client en retard), sans tenir compte de la gravité naturelle ? Rare : posée seulement quand rien d'autre n'explique un déplacement.
	 */
	public boolean fieldPassed(double x, double y, double z, double lag) {
		if (fieldByRank.isEmpty()) {
			return false;
		}
		int ticks = (int) Math.ceil(lag);
		for (FieldShip entry : fieldByRank.values()) {
			ShipEntity ship = entry.ship();
			if (ship.isRemoved() || ship.isUnreadable()) {
				continue;
			}
			long now = ship.level().getGameTime();
			// Chemin du vaisseau dans la fenêtre : la boîte de son champ, ramenée d'autant, ne l'atteint pas : aucune pose à essayer.
			ShipTransform oldest = ship.poseHistory().at(now - ticks);
			double reach = oldest == null ? 0.0 : ship.getTransform().position().distance(oldest.position()) * 1.5 + FIELD_PASS_MARGIN;
			if (!entry.bounds().inflate(reach).contains(x, y, z)) {
				continue;
			}
			for (int i = 0; i <= ticks; i++) {
				ShipTransform pose = i == 0 ? ship.getTransform() : ship.poseHistory().at(now - i);
				if (pose == null) {
					break;
				}
				pose.worldToLocal(x, y, z, fieldPoint);
				fieldVector.zero();
				if (ship.gravityFields().addSum(fieldPoint.x, fieldPoint.y, fieldPoint.z, fieldVector) && fieldVector.lengthSquared() > 0.0) {
					return true;
				}
			}
		}
		return false;
	}

	/** Vaisseaux de l'index des champs (tests). */
	public int fieldShips() {
		return fieldByRank.size();
	}

	/** Requêtes servies par l'index depuis le chargement du niveau (tests, mesures). */
	public long indexedQueries() {
		return indexedQueries;
	}

	/** Requêtes servies par le parcours complet (trop étendues) depuis le chargement du niveau (tests, mesures). */
	public long scannedQueries() {
		return scannedQueries;
	}
}
