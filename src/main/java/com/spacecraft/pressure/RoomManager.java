package com.spacecraft.pressure;

import it.unimi.dsi.fastutil.longs.Long2DoubleMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleMaps;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Pièces d'un espace de cases : le monde d'un niveau ({@code WorldRoomManager}) ou un vaisseau ({@code ShipRoomManager}).
 * P7_DESIGN §5.
 *
 * <h2>Pièces paresseuses (D4)</h2>
 * Rien n'est calculé sans demande. Les pièces naissent de <b>graines</b> : la sortie d'une bouche ({@link #requestVent}),
 * un dépôt d'O2 relu d'une sauvegarde ({@link #putDeposit}), une demande explicite ({@link #computeNow}), puis leurs
 * anciennes cases à chaque recalcul. Elles sont indexées par case.
 *
 * <h2>Invalidation différée et budgétée</h2>
 * Un changement de bloc ({@link #onBlockChanged} : M11 dans le monde, {@code ShipEntity#setBlockState} à bord) qui change
 * l'étanchéité de la case rend sales les pièces de la case et de ses six voisines. Le recalcul a lieu
 * {@link PressureSettings#recomputeDelayTicks} ticks après le <b>premier</b> changement (jamais repoussé : un piston qui bat
 * coûte un parcours par délai). Chaque tick, au plus {@link PressureSettings#cellBudgetPerTick} cases sont parcourues ; un
 * parcours commencé n'est jamais coupé, les recalculs suivants attendent le tick d'après.
 *
 * <h2>Recalcul d'un groupe</h2>
 * Un groupe part d'une pièce sale (ou d'une graine libre). Graines : les cases modifiées et leurs voisines d'abord (une
 * brèche y est trouvée en une ou deux lectures), puis les anciennes cases (pièce étanche) ou les seules sorties de bouche
 * (pièce qui fuit : relancer depuis ses cases visitées coûterait O(V²)). Un parcours qui rencontre une case d'une autre
 * pièce l'ajoute au groupe : elle est reliée, son O2 est redistribué aussi. L'O2 est ensuite réparti au prorata des cases
 * ({@link OxygenRedistribution}) ; un parcours incomplet (chunk inaccessible) laisse les anciennes pièces telles quelles,
 * en attente ({@link RoomStatus#PENDING}, O2 figé).
 *
 * <h2>Rétention</h2>
 * Une pièce qui fuit n'est gardée que si une bouche l'a demandée récemment ; une pièce étanche, si elle a de l'O2 ou une
 * bouche récente. Revérifications périodiques : pièces qui fuient (un comblement hors des cases visitées doit être vu),
 * pièces étanches (filet de sécurité contre une écriture qui contournerait M11).
 *
 * <h2>Souffle (étape 9)</h2>
 * Une pièce étanche qui perd au moins {@link PressureSettings#blowoutMinLitres} par une brèche (pas par sa taille) donne une
 * {@link Decompression} : pendant {@link PressureSettings#blowoutTicks} ticks, chaque passage appelle {@link #applyBlowout},
 * qui pousse les entités de la région vers la brèche.
 *
 * <p>Thread du niveau uniquement.
 */
public abstract class RoomManager {
	private static final Direction[] DIRECTIONS = Direction.values();
	/** Litres sous lesquels une pièce est vide. */
	public static final double EPSILON = 1.0E-6;
	/** Nouvel essai d'une graine ou d'une pièce dont le parcours a buté sur un chunk inaccessible (ticks). */
	static final int INCOMPLETE_RETRY_TICKS = 20;
	/** Cadence du nettoyage des attentes de chunk. */
	private static final int PRUNE_TICKS = 200;

	private final Long2ObjectOpenHashMap<Room> roomByCell = new Long2ObjectOpenHashMap<>();
	private final ReferenceLinkedOpenHashSet<Room> rooms = new ReferenceLinkedOpenHashSet<>();
	/** Sorties de bouche (et graines demandées) : case → dernier tick de demande. */
	private final Long2LongOpenHashMap ventSeeds = new Long2LongOpenHashMap();
	/** Graines libres dont le parcours était incomplet : case → tick du prochain essai. */
	private final Long2LongOpenHashMap seedRetry = new Long2LongOpenHashMap();
	/** O2 relu d'une sauvegarde, en attente de sa pièce : graine de l'ancienne pièce → litres. */
	private final Long2DoubleOpenHashMap deposits = new Long2DoubleOpenHashMap();
	/**
	 * Dépôts écrits avant la 0.4.0, à partager entre les pièces d'aujourd'hui ({@link #shareOldDeposits}) → chunks inaccessibles
	 * que leur volume d'alors attend (vide : pas encore parcouru).
	 */
	private final Long2ObjectOpenHashMap<LongSet> oldDeposits = new Long2ObjectOpenHashMap<>();
	/** Pièces et graines en attente d'un chunk (clé {@code ChunkPos#pack}). */
	private final Long2ObjectOpenHashMap<Set<Room>> roomWaiters = new Long2ObjectOpenHashMap<>();
	private final Long2ObjectOpenHashMap<LongSet> seedWaiters = new Long2ObjectOpenHashMap<>();
	/** Souffles en cours (étape 9), appliqués à chaque passage par {@link #applyBlowout}. */
	private final List<Decompression> decompressions = new ArrayList<>();
	private final OxygenStore store;
	private final PressureStats stats = new PressureStats();
	/** Budget imposé (tests) ; −1 : {@link PressureSettings#cellBudgetPerTick}. */
	private int cellBudget = -1;
	private long now;
	private long nextPrune;

	protected RoomManager(OxygenStore store) {
		this.store = store;
	}

	/** Vue des cases pour un passage (elle peut garder des chunks en cache : ne pas la conserver d'un tick à l'autre). */
	protected abstract RoomSpace openSpace();

	/** Même vue avec la règle d'avant la 0.4.0 ({@link Airtightness#oldProfile}). */
	protected RoomSpace openOldSpace() {
		return openSpace();
	}

	/** Une pièce entre dans l'index (le monde l'indexe aussi par chunk). */
	protected void roomAdded(Room room) {
	}

	/** Une pièce quitte l'index. */
	protected void roomRemoved(Room room) {
	}

	/** Une pièce étanche vient de perdre au moins {@link PressureSettings#blowoutMinLitres} par une brèche (souffle, étape 9). */
	protected void onDecompression(Room room, double litres) {
	}

	/**
	 * Un tick de souffle : pousser vers la brèche les entités de la région ({@link Decompression#strength()} donne l'intensité
	 * de ce tick). Rien par défaut (gestionnaires sans monde des tests JUnit) ; le monde et les vaisseaux poussent leurs
	 * entités ({@code WorldRoomManager}, {@code ShipRoomManager}).
	 */
	protected void applyBlowout(Decompression blowout) {
	}

	// --- Lecture --------------------------------------------------------------------------------

	/** Pièce indexée à cette case, ou null. */
	public @Nullable Room roomAt(long cell) {
		return roomByCell.get(cell);
	}

	/**
	 * Pièce indexée à cette case, ou null. Une case que {@code BlockPos#asLong} ne code pas exactement (y hors de
	 * [−2048 ; 2047] sur 12 bits, x ou z au-delà de ±33 554 431 sur 26 bits) n'a jamais de pièce : sa clé replierait sur une
	 * autre case (P6C_DESIGN §D.3 ; un joueur à y 2 200 d'une tranche respirerait l'air d'une pièce à y −1 896).
	 */
	public @Nullable Room roomAt(BlockPos pos) {
		return isIndexable(pos) ? roomByCell.get(pos.asLong()) : null;
	}

	/**
	 * Vrai si la case a une clé exacte ({@code BlockPos#asLong} relu donne la même case) : seules ces cases peuvent porter une
	 * pièce ou une graine. À tester avant d'emballer une position venue d'une entité (joueur, vaisseau, objet), qui peut être
	 * n'importe où dans le vide d'une tranche, hors de sa hauteur de construction.
	 */
	public static boolean isIndexable(BlockPos pos) {
		long key = pos.asLong();
		return BlockPos.getY(key) == pos.getY() && BlockPos.getX(key) == pos.getX() && BlockPos.getZ(key) == pos.getZ();
	}

	/** Pièces vivantes (lecture seule). */
	public Collection<Room> rooms() {
		return Collections.unmodifiableSet(rooms);
	}

	public boolean hasRooms() {
		return !rooms.isEmpty();
	}

	/** Dépôts en attente (lecture seule). */
	public Long2DoubleMap deposits() {
		return Long2DoubleMaps.unmodifiable(deposits);
	}

	public PressureStats stats() {
		return stats;
	}

	/** Souffles en cours (lecture seule). */
	public List<Decompression> decompressions() {
		return Collections.unmodifiableList(decompressions);
	}

	/** Une pièce en attente, ou un dépôt pas encore absorbé, à moins de {@code radius} du point de grille ? */
	public boolean hasPendingNear(double x, double y, double z, double radius) {
		double radiusSqr = radius * radius;
		for (Long2DoubleMap.Entry entry : deposits.long2DoubleEntrySet()) {
			long seed = entry.getLongKey();
			double dx = BlockPos.getX(seed) + 0.5 - x;
			double dy = BlockPos.getY(seed) + 0.5 - y;
			double dz = BlockPos.getZ(seed) + 0.5 - z;
			if (dx * dx + dy * dy + dz * dz <= radiusSqr) {
				return true;
			}
		}
		for (Room room : rooms) {
			if ((room.status() == RoomStatus.PENDING || room.isDirty()) && room.distanceToSqr(x, y, z) <= radiusSqr) {
				return true;
			}
		}
		return false;
	}

	// --- Événements -----------------------------------------------------------------------------

	/**
	 * Un bloc a changé. Garde, du moins au plus coûteux : aucune pièce ; même profil d'étanchéité (instance canonique :
	 * jauge de batterie, torche) ; sinon les pièces de la case et de ses six voisines deviennent sales.
	 */
	public void onBlockChanged(BlockPos pos, BlockState previous, BlockState state, long now) {
		if (roomByCell.isEmpty() || Airtightness.profile(previous) == Airtightness.profile(state)) {
			return;
		}
		long key = pos.asLong();
		long due = now + PressureSettings.recomputeDelayTicks;
		markCell(key, key, due);
		for (Direction direction : DIRECTIONS) {
			markCell(BlockPos.offset(key, direction), key, due);
		}
	}

	private void markCell(long cell, long changed, long due) {
		Room room = roomByCell.get(cell);
		if (room != null) {
			markDirty(room, due);
			if (room.changedCells == null) {
				room.changedCells = new LongOpenHashSet();
			}
			room.changedCells.add(changed);
		}
	}

	/** Toutes les pièces à recalculer au prochain passage (tags rechargés, commande). */
	public void markAllDirty(long now) {
		for (Room room : rooms) {
			markDirty(room, now);
		}
	}

	private static void markDirty(Room room, long due) {
		room.dueTick = Math.min(room.dueTick, due);
	}

	/**
	 * Demande d'une bouche, chaque tick : la sortie {@code gridPos + facing} devient une graine (oubliée
	 * {@link PressureSettings#ventGraceTicks} ticks après la dernière demande). Renvoie la pièce de cette case, ou null :
	 * en attente (calculée au prochain passage) ou sortie obstruée.
	 */
	public @Nullable Room requestVent(BlockPos gridPos, Direction facing, long now) {
		return requestSeed(gridPos.relative(facing).asLong(), now);
	}

	/** Graine entretenue comme une sortie de bouche ; renvoie la pièce de la case, ou null. */
	public @Nullable Room requestSeed(long cell, long now) {
		ventSeeds.put(cell, now);
		Room room = roomByCell.get(cell);
		if (room != null) {
			room.lastVentTick = now;
		}
		return room;
	}

	/** Ajoute de l'O2 à une pièce étanche, borné à sa capacité ; renvoie les litres acceptés. */
	public double addOxygen(Room room, double litres) {
		if (!isLive(room) || room.status() != RoomStatus.SEALED || !(litres > 0.0)) {
			return 0.0;
		}
		double accepted = Math.min(litres, Math.max(0.0, room.capacity() - room.oxygen()));
		room.setOxygen(room.oxygen() + accepted);
		writeRecord(room, false);
		return accepted;
	}

	/** Retire de l'O2 d'une pièce étanche ; renvoie les litres retirés. */
	public double removeOxygen(Room room, double litres) {
		if (!isLive(room) || room.status() != RoomStatus.SEALED || !(litres > 0.0)) {
			return 0.0;
		}
		double removed = Math.min(litres, room.oxygen());
		room.setOxygen(room.oxygen() - removed);
		writeRecord(room, false);
		return removed;
	}

	/** Fixe l'O2 d'une pièce étanche (commandes, tests), borné à [0, capacité] ; enregistrement réécrit aussitôt. */
	public boolean setOxygen(Room room, double litres) {
		if (!isLive(room) || room.status() != RoomStatus.SEALED) {
			return false;
		}
		room.setOxygen(Math.clamp(litres, 0.0, room.capacity()));
		writeRecord(room, true);
		return true;
	}

	public boolean isLive(Room room) {
		return rooms.contains(room);
	}

	/** Dépôt d'O2 (relu d'une sauvegarde) : absorbé par la région étanche qui contient sa case. Idempotent par graine. */
	public void putDeposit(long seed, double litres) {
		putDeposit(seed, litres, false);
	}

	/**
	 * @param old écrit avant la 0.4.0 : une demi-face d'armure n'y fermait rien, donc deux pièces d'aujourd'hui pouvaient n'en
	 *            faire qu'une. Le dépôt est partagé entre elles avant d'être absorbé ({@link #shareOldDeposits}).
	 */
	public void putDeposit(long seed, double litres, boolean old) {
		if (litres > EPSILON) {
			deposits.put(seed, litres);
			seedRetry.remove(seed);
			if (old) {
				oldDeposits.put(seed, LongSets.EMPTY_SET);
			} else {
				oldDeposits.remove(seed);
			}
		}
	}

	/** Ajoute de l'O2 au dépôt de cette graine et l'enregistre ; la somme reste à partager si l'une des deux parts l'est. */
	public void addDeposit(long seed, double litres, boolean old) {
		putDeposit(seed, deposits.getOrDefault(seed, 0.0) + litres, old || isOldDeposit(seed));
		rewriteRecord(seed);
	}

	/** Le dépôt de cette graine attend-il encore son partage ? */
	protected boolean isOldDeposit(long seed) {
		return oldDeposits.containsKey(seed);
	}

	/** Oublie le dépôt de cette graine (son enregistrement reste là où il est). */
	protected void forgetDeposit(long seed) {
		deposits.remove(seed);
		oldDeposits.remove(seed);
		seedRetry.remove(seed);
	}

	/** Un chunk est redevenu accessible : les pièces et graines qui l'attendaient sont reprises au prochain passage. */
	public void onChunkAccessible(long chunk, long now) {
		Set<Room> waitingRooms = roomWaiters.remove(chunk);
		if (waitingRooms != null) {
			for (Room room : waitingRooms) {
				if (isLive(room)) {
					markDirty(room, now);
				}
			}
		}
		LongSet waitingSeeds = seedWaiters.remove(chunk);
		if (waitingSeeds != null) {
			LongIterator iterator = waitingSeeds.iterator();
			while (iterator.hasNext()) {
				seedRetry.remove(iterator.nextLong());
			}
		}
	}

	/**
	 * Retire une pièce de l'index sans toucher à son enregistrement (chunk qui devient inaccessible : l'appelant vient d'y
	 * écrire la valeur exacte).
	 */
	protected void detachRoom(Room room) {
		removeRoom(room, false);
	}

	/** Valeurs exactes de toutes les pièces dans leurs enregistrements (sauvegarde). */
	public void writeExactRecords() {
		for (Room room : rooms) {
			writeRecord(room, true);
		}
	}

	/** Oublie tout (niveau déchargé, tests), sans effacer les enregistrements. */
	public void forgetAll() {
		for (Room room : List.copyOf(rooms)) {
			removeRoom(room, false);
		}
		ventSeeds.clear();
		seedRetry.clear();
		deposits.clear();
		oldDeposits.clear();
		roomWaiters.clear();
		seedWaiters.clear();
		decompressions.clear();
	}

	/** Budget de cases par tick imposé (tests) ; −1 rétablit le réglage. */
	public void setCellBudget(int cellBudget) {
		this.cellBudget = cellBudget;
	}

	// --- Recalcul -------------------------------------------------------------------------------

	/** Un recalcul : une ou plusieurs pièces de départ, ou des graines libres. */
	private static final class Job {
		final ReferenceLinkedOpenHashSet<Room> rooms = new ReferenceLinkedOpenHashSet<>();
		final LongArrayList freeSeeds = new LongArrayList();

		int estimate() {
			int cells = 0;
			for (Room room : rooms) {
				cells += room.volume();
			}
			return Math.max(1, cells);
		}
	}

	/** Passage du gestionnaire : revérifications, dépôts, pièces sales échues, graines libres, puis rétention. */
	public void tick(long now) {
		this.now = now;
		if (rooms.isEmpty() && ventSeeds.isEmpty() && deposits.isEmpty() && decompressions.isEmpty()) {
			return;
		}
		long start = System.nanoTime();
		if (!oldDeposits.isEmpty()) {
			shareOldDeposits();
		}
		List<Job> jobs = new ArrayList<>();
		for (Room room : rooms) {
			if (now >= room.checkTick) {
				markDirty(room, now);
			}
		}
		LongOpenHashSet freeSeeds = new LongOpenHashSet();
		for (Long2DoubleMap.Entry entry : deposits.long2DoubleEntrySet()) {
			long seed = entry.getLongKey();
			if (isOldDeposit(seed)) {
				// Il attend son volume d'alors, et sa pièce avec lui (awaitedChunks) : rien à refaire d'ici là.
				continue;
			}
			Room room = roomByCell.get(seed);
			if (room != null) {
				// Dépôt dans une pièce déjà connue : elle est refaite tout de suite et l'absorbe.
				markDirty(room, now);
			} else if (now >= seedRetry.getOrDefault(seed, Long.MIN_VALUE)) {
				freeSeeds.add(seed);
			}
		}
		for (Room room : rooms) {
			if (room.dueTick <= now) {
				Job job = new Job();
				job.rooms.add(room);
				jobs.add(job);
			}
		}
		for (Long2LongMap.Entry entry : ventSeeds.long2LongEntrySet()) {
			long seed = entry.getLongKey();
			if (!roomByCell.containsKey(seed) && now >= seedRetry.getOrDefault(seed, Long.MIN_VALUE)) {
				freeSeeds.add(seed);
			}
		}
		LongIterator seeds = freeSeeds.iterator();
		while (seeds.hasNext()) {
			Job job = new Job();
			job.freeSeeds.add(seeds.nextLong());
			jobs.add(job);
		}
		if (!jobs.isEmpty()) {
			int budget = cellBudget >= 0 ? cellBudget : PressureSettings.cellBudgetPerTick;
			int used = 0;
			RoomSpace space = null;
			for (Job job : jobs) {
				int estimate = job.estimate();
				if (used > 0 && used + estimate > budget) {
					stats.deferred++;
					continue;
				}
				if (space == null) {
					space = openSpace();
				}
				used += process(job, space);
			}
		}
		retain();
		tickBlowouts();
		long elapsed = System.nanoTime() - start;
		stats.lastTickNanos = elapsed;
		stats.nanos += elapsed;
	}

	/**
	 * Partage chaque dépôt d'avant la 0.4.0 entre les pièces d'aujourd'hui que son volume d'alors contient, au prorata de leurs
	 * cases : sans cela, tout irait à celle de sa graine, et le surplus serait perdu. La règle d'aujourd'hui ferme tout ce que
	 * l'ancienne fermait : une pièce étanche d'alors ne peut qu'être coupée, jamais s'ouvrir. Un volume resté d'un seul tenant,
	 * ou qui fuyait, garde son dépôt tel quel ; un volume à cheval sur un chunk inaccessible attend, et la pièce de sa graine avec
	 * lui ({@link #awaitedChunks}). Hors budget : une seule fois par pièce, au premier chargement après la mise à jour.
	 */
	private void shareOldDeposits() {
		RoomSpace before = openOldSpace();
		RoomSpace today = openSpace();
		for (long seed : oldDeposits.keySet().toLongArray()) {
			if (now < seedRetry.getOrDefault(seed, Long.MIN_VALUE)) {
				continue;
			}
			RoomSolver.RoomScan old = RoomSolver.scan(before, seed, PressureSettings.maxRoomCells, cell -> false);
			if (old != null && old.status() == RoomSolver.Status.INCOMPLETE) {
				oldDeposits.put(seed, old.frontier());
				deferIncomplete(Set.of(), LongArrayList.of(seed), old.frontier());
				continue;
			}
			oldDeposits.remove(seed);
			if (old == null || old.status() != RoomSolver.Status.SEALED) {
				continue;
			}
			List<LongOpenHashSet> parts = new ArrayList<>();
			LongOpenHashSet seen = new LongOpenHashSet();
			int total = 0;
			LongIterator cells = old.cells().iterator();
			while (cells.hasNext()) {
				long cell = cells.nextLong();
				if (!seen.contains(cell)) {
					RoomSolver.RoomScan part = RoomSolver.scan(today, cell, PressureSettings.maxRoomCells, other -> false);
					if (part != null) {
						parts.add(part.cells());
						seen.addAll(part.cells());
						total += part.cells().size();
					}
				}
			}
			if (parts.size() < 2) {
				continue;
			}
			double litres = deposits.get(seed);
			forgetDeposit(seed);
			rewriteRecord(seed);
			for (LongOpenHashSet part : parts) {
				long partSeed = Long.MAX_VALUE;
				LongIterator iterator = part.iterator();
				while (iterator.hasNext()) {
					partSeed = Math.min(partSeed, iterator.nextLong());
				}
				addDeposit(partSeed, litres * part.size() / total, false);
			}
		}
	}

	/**
	 * Chunks qu'attend un dépôt d'avant la 0.4.0 resté entier dans cette région étanche, ou null. L'absorber ici donnerait tout à
	 * une seule des pièces de son volume d'alors, et le surplus serait perdu : la région attend ces chunks avec lui, comme la pièce
	 * d'alors les aurait attendus.
	 */
	private @Nullable LongSet awaitedChunks(RoomSolver.RoomScan scan) {
		if (scan.status() == RoomSolver.Status.SEALED) {
			for (Long2ObjectMap.Entry<LongSet> entry : oldDeposits.long2ObjectEntrySet()) {
				if (scan.cells().contains(entry.getLongKey())) {
					return entry.getValue();
				}
			}
		}
		return null;
	}

	/**
	 * Calcule tout de suite la pièce de cette case si besoin (commandes, tests), sans budget mais borné par le plafond de
	 * volume. Null : paroi, ou parcours incomplet.
	 */
	public @Nullable Room computeNow(long cell, long now) {
		this.now = now;
		Room room = roomByCell.get(cell);
		if (room != null && !room.isDirty()) {
			return room;
		}
		if (!oldDeposits.isEmpty()) {
			shareOldDeposits();
		}
		Job job = new Job();
		if (room != null) {
			job.rooms.add(room);
		} else {
			job.freeSeeds.add(cell);
		}
		process(job, openSpace());
		return roomByCell.get(cell);
	}

	/** Région en cours de construction (des parcours qui se rejoignent par une fuite sont fusionnés). */
	private static final class Region {
		final LongOpenHashSet cells;
		RoomSolver.Status status;
		@Nullable LeakReason reason;
		final LongArrayList breaches;
		boolean merged;

		Region(RoomSolver.RoomScan scan) {
			this.cells = scan.cells();
			this.status = scan.status();
			this.reason = scan.reason();
			this.breaches = scan.breaches();
		}
	}

	/** Recalcule un groupe ; renvoie le nombre de cases parcourues. */
	private int process(Job job, RoomSpace space) {
		ReferenceLinkedOpenHashSet<Room> olds = new ReferenceLinkedOpenHashSet<>();
		// Cases modifiées hors des pièces mais reliées à elles : essayées seulement tant qu'aucune région n'est trouvée (elles
		// servent à trouver une brèche en une ou deux lectures ; ensuite, chacune relancerait l'inondation des anciennes cases).
		LongArrayList breachSeeds = new LongArrayList();
		LongArrayList seeds = new LongArrayList();
		for (Room room : job.rooms) {
			if (isLive(room) && olds.add(room)) {
				addSeeds(room, breachSeeds, seeds, space);
			}
		}
		LongArrayList freeSeeds = new LongArrayList();
		for (int i = 0; i < job.freeSeeds.size(); i++) {
			long seed = job.freeSeeds.getLong(i);
			if (!roomByCell.containsKey(seed)) {
				freeSeeds.add(seed);
				seeds.add(seed);
			}
		}
		if (seeds.isEmpty() && breachSeeds.isEmpty() && olds.isEmpty()) {
			return 0;
		}
		List<Region> regions = new ArrayList<>();
		Long2IntOpenHashMap regionOf = new Long2IntOpenHashMap();
		regionOf.defaultReturnValue(-1);
		LongSet frontier = null;
		int visited = 0;
		int breachHead = 0;
		int head = 0;
		while (true) {
			long seed;
			if (breachHead < breachSeeds.size() && regions.isEmpty()) {
				seed = breachSeeds.getLong(breachHead++);
			} else if (head < seeds.size()) {
				seed = seeds.getLong(head++);
			} else {
				break;
			}
			if (regionOf.containsKey(seed)) {
				continue;
			}
			RoomSolver.RoomScan scan = RoomSolver.scan(space, seed, PressureSettings.maxRoomCells, roomByCell::containsKey);
			if (scan == null) {
				stats.probes++;
				if (freeSeeds.contains(seed) && deposits.containsKey(seed)) {
					// La case du dépôt est devenue une paroi pendant que sa pièce était déchargée : l'O2 est perdu.
					stats.lostLitres += deposits.get(seed);
					forgetDeposit(seed);
					store.erase(seed);
				}
				continue;
			}
			stats.scans++;
			stats.probes += scan.probes();
			stats.cells += scan.cells().size();
			visited += scan.cells().size();
			frontier = scan.status() == RoomSolver.Status.INCOMPLETE ? scan.frontier() : awaitedChunks(scan);
			if (frontier != null) {
				break;
			}
			absorb(regions, regionOf, scan);
			// Pièces rencontrées : reliées à ce volume, elles rejoignent le groupe (les cases fusionnées ont déjà été vues).
			LongIterator cells = scan.cells().iterator();
			while (cells.hasNext()) {
				Room touched = roomByCell.get(cells.nextLong());
				if (touched != null && olds.add(touched)) {
					addSeeds(touched, breachSeeds, seeds, space);
				}
			}
		}
		if (frontier != null) {
			deferIncomplete(olds, freeSeeds, frontier);
			return visited;
		}
		commit(olds, regions);
		return visited;
	}

	/**
	 * Ajoute le parcours aux régions : seul s'il ne touche aucune région déjà trouvée, sinon fusionné avec elles (cela
	 * n'arrive qu'à travers une région qui fuit, dont le parcours s'est arrêté à la fuite : même volume, qui fuit aussi).
	 */
	private static int absorb(List<Region> regions, Long2IntOpenHashMap regionOf, RoomSolver.RoomScan scan) {
		int target = -1;
		LongIterator iterator = scan.cells().iterator();
		while (iterator.hasNext()) {
			int existing = regionOf.get(iterator.nextLong());
			if (existing >= 0 && existing != target) {
				if (target < 0) {
					target = existing;
				} else {
					mergeInto(regions, regionOf, existing, target);
				}
			}
		}
		if (target < 0) {
			Region region = new Region(scan);
			regions.add(region);
			int index = regions.size() - 1;
			iterator = region.cells.iterator();
			while (iterator.hasNext()) {
				regionOf.put(iterator.nextLong(), index);
			}
			return index;
		}
		Region into = regions.get(target);
		iterator = scan.cells().iterator();
		while (iterator.hasNext()) {
			long cell = iterator.nextLong();
			if (into.cells.add(cell)) {
				regionOf.put(cell, target);
			}
		}
		combineStatus(into, scan.status(), scan.reason(), scan.breaches());
		return target;
	}

	private static void mergeInto(List<Region> regions, Long2IntOpenHashMap regionOf, int from, int target) {
		Region source = regions.get(from);
		if (source.merged) {
			return;
		}
		Region into = regions.get(target);
		LongIterator iterator = source.cells.iterator();
		while (iterator.hasNext()) {
			long cell = iterator.nextLong();
			into.cells.add(cell);
			regionOf.put(cell, target);
		}
		combineStatus(into, source.status, source.reason, source.breaches);
		source.merged = true;
	}

	private static void combineStatus(Region into, RoomSolver.Status status, @Nullable LeakReason reason, LongArrayList breaches) {
		if (status == RoomSolver.Status.LEAKING && into.status != RoomSolver.Status.LEAKING) {
			into.status = RoomSolver.Status.LEAKING;
			into.reason = reason;
		}
		if (into.breaches.isEmpty()) {
			into.breaches.addAll(breaches);
		}
	}

	/**
	 * Graines d'une ancienne pièce. {@code breachSeeds} : les cases modifiées hors de la pièce qui communiquent avec elle (une
	 * brèche y est trouvée en une ou deux lectures) ; jamais une case séparée de la pièce par une face fermée, qui lancerait
	 * un parcours dans un volume sans rapport. {@code seeds} : ses cases modifiées et leurs voisines, puis toutes ses cases
	 * (pièce étanche ou en attente) ou ses seules sorties de bouche (pièce qui fuit).
	 */
	private void addSeeds(Room room, LongArrayList breachSeeds, LongArrayList seeds, RoomSpace space) {
		if (room.changedCells != null) {
			LongIterator changed = room.changedCells.iterator();
			while (changed.hasNext()) {
				long cell = changed.nextLong();
				if (room.contains(cell)) {
					seeds.add(cell);
				} else if (opensInto(room, cell, space)) {
					breachSeeds.add(cell);
				}
			}
			changed = room.changedCells.iterator();
			while (changed.hasNext()) {
				long cell = changed.nextLong();
				for (Direction direction : DIRECTIONS) {
					long neighbour = BlockPos.offset(cell, direction);
					if (room.contains(neighbour)) {
						seeds.add(neighbour);
					}
				}
			}
		}
		if (room.status() == RoomStatus.LEAKING) {
			for (Long2LongMap.Entry entry : ventSeeds.long2LongEntrySet()) {
				if (roomByCell.get(entry.getLongKey()) == room) {
					seeds.add(entry.getLongKey());
				}
			}
		} else {
			LongIterator cells = room.cells().iterator();
			while (cells.hasNext()) {
				seeds.add(cells.nextLong());
			}
		}
	}

	/** La case {@code cell}, hors de la pièce, communique-t-elle avec l'une de ses cases par une face ouverte ? */
	private static boolean opensInto(Room room, long cell, RoomSpace space) {
		if (space.probe(cell) != RoomSpace.CELL) {
			return false;
		}
		AirtightProfile profile = space.profile();
		if (profile.wall()) {
			return false;
		}
		for (Direction direction : DIRECTIONS) {
			long neighbour = BlockPos.offset(cell, direction);
			if (room.contains(neighbour) && space.probe(neighbour) == RoomSpace.CELL
				&& !Airtightness.passageClosed(profile, direction, space.profile())) {
				return true;
			}
		}
		return false;
	}

	/** Parcours incomplet : anciennes pièces figées (en attente), graines libres reprises plus tard ou au chargement du chunk. */
	private void deferIncomplete(Set<Room> olds, LongArrayList freeSeeds, LongSet frontier) {
		stats.incomplete++;
		long retry = now + INCOMPLETE_RETRY_TICKS;
		for (Room room : olds) {
			room.setStatus(RoomStatus.PENDING);
			room.dueTick = Room.NOT_DIRTY;
			room.checkTick = retry;
		}
		for (int i = 0; i < freeSeeds.size(); i++) {
			seedRetry.put(freeSeeds.getLong(i), retry);
		}
		LongIterator chunks = frontier.iterator();
		while (chunks.hasNext()) {
			long chunk = chunks.nextLong();
			if (!olds.isEmpty()) {
				roomWaiters.computeIfAbsent(chunk, key -> new ReferenceOpenHashSet<>()).addAll(olds);
			}
			if (!freeSeeds.isEmpty()) {
				seedWaiters.computeIfAbsent(chunk, key -> new LongOpenHashSet()).addAll(freeSeeds);
			}
		}
	}

	/** Remplace les anciennes pièces par les nouvelles régions et leur répartit l'O2 (anciennes pièces et dépôts). */
	private void commit(Set<Room> olds, List<Region> found) {
		List<Region> regions = new ArrayList<>(found.size());
		for (Region region : found) {
			if (!region.merged) {
				regions.add(region);
			}
		}
		int count = regions.size();
		Reference2IntOpenHashMap<Room> oldIndex = new Reference2IntOpenHashMap<>();
		double[] oldOxygen = new double[olds.size()];
		int o = 0;
		for (Room old : olds) {
			oldIndex.put(old, o);
			oldOxygen[o++] = old.oxygen();
		}
		int[][] overlap = new int[olds.size()][count];
		for (int i = 0; i < count; i++) {
			LongIterator cells = regions.get(i).cells.iterator();
			while (cells.hasNext()) {
				Room old = roomByCell.get(cells.nextLong());
				if (old != null) {
					overlap[oldIndex.getInt(old)][i]++;
				}
			}
		}
		double[] depositLitres = new double[count];
		LongArrayList absorbed = new LongArrayList();
		if (!deposits.isEmpty()) {
			for (Long2DoubleMap.Entry entry : deposits.long2DoubleEntrySet()) {
				for (int i = 0; i < count; i++) {
					if (regions.get(i).cells.contains(entry.getLongKey())) {
						depositLitres[i] += entry.getDoubleValue();
						absorbed.add(entry.getLongKey());
						break;
					}
				}
			}
		}
		OxygenRedistribution.Region[] parameters = new OxygenRedistribution.Region[count];
		for (int i = 0; i < count; i++) {
			Region region = regions.get(i);
			parameters[i] = new OxygenRedistribution.Region(region.status == RoomSolver.Status.SEALED,
				PressureSettings.capacity(region.cells.size()), depositLitres[i]);
		}
		OxygenRedistribution.Result result = OxygenRedistribution.redistribute(oldOxygen, overlap, parameters);
		for (Room old : olds) {
			removeRoom(old, true);
		}
		for (int i = 0; i < absorbed.size(); i++) {
			long seed = absorbed.getLong(i);
			forgetDeposit(seed);
			store.erase(seed);
		}
		for (int i = 0; i < count; i++) {
			Region region = regions.get(i);
			boolean sealed = region.status == RoomSolver.Status.SEALED;
			Room room = new Room(region.cells, sealed ? RoomStatus.SEALED : RoomStatus.LEAKING, region.reason, region.breaches, result.oxygen()[i]);
			// Délai de grâce depuis la création : une pièce demandée par une commande n'est pas jetée aussitôt.
			room.createdTick = now;
			room.lastVentTick = now;
			room.checkTick = now + (sealed ? PressureSettings.sealedRecheckTicks : PressureSettings.leakRecheckTicks);
			addRoom(room);
			writeRecord(room, true);
			if (!sealed && region.reason != null && region.reason.hasBreach() && result.leakedInto()[i] >= PressureSettings.blowoutMinLitres) {
				stats.decompressions++;
				onDecompression(room, result.leakedInto()[i]);
				startBlowout(room, result.leakedInto()[i], pressurizedCells(olds, oldOxygen, overlap, i));
			}
		}
		stats.lostLitres += result.lost();
	}

	/** Cases de la région {@code region} qui appartenaient à une ancienne pièce contenant de l'O2. */
	private static int pressurizedCells(Set<Room> olds, double[] oldOxygen, int[][] overlap, int region) {
		int cells = 0;
		for (int o = 0; o < olds.size(); o++) {
			if (oldOxygen[o] > EPSILON) {
				cells += overlap[o][region];
			}
		}
		return cells;
	}

	/**
	 * Souffle de la pièce qui vient de fuir (P7_DESIGN §10) : intensité = O2 perdu rapporté à la capacité des cases qui en
	 * contenaient (un dépôt seul : à la capacité de la région), bornée à 1. Ignoré si le souffle est coupé, sans brèche, ou
	 * au-delà de {@link PressureSettings#blowoutMaxActive} souffles simultanés.
	 */
	private void startBlowout(Room room, double litres, int pressurizedCells) {
		if (!PressureSettings.blowoutEnabled || PressureSettings.blowoutTicks <= 0 || room.breaches().size() < 2
			|| decompressions.size() >= PressureSettings.blowoutMaxActive) {
			return;
		}
		double capacity = PressureSettings.capacity(pressurizedCells > 0 ? pressurizedCells : room.volume());
		float strength = capacity > 0.0 ? (float) Math.min(1.0, litres / capacity) : 1.0F;
		decompressions.add(new Decompression(room.cells(), room.breaches(), strength, PressureSettings.blowoutTicks));
	}

	/** Un tick de chaque souffle en cours ; un souffle terminé est retiré. */
	private void tickBlowouts() {
		if (decompressions.isEmpty()) {
			return;
		}
		List<Decompression> active = List.copyOf(decompressions);
		for (Decompression blowout : active) {
			applyBlowout(blowout);
			if (!blowout.advance()) {
				decompressions.remove(blowout);
			}
		}
	}

	private void addRoom(Room room) {
		rooms.add(room);
		LongIterator cells = room.cells().iterator();
		while (cells.hasNext()) {
			roomByCell.put(cells.nextLong(), room);
		}
		roomAdded(room);
	}

	private void removeRoom(Room room, boolean eraseRecord) {
		if (!rooms.remove(room)) {
			return;
		}
		LongIterator cells = room.cells().iterator();
		while (cells.hasNext()) {
			roomByCell.remove(cells.nextLong(), room);
		}
		if (eraseRecord && !Double.isNaN(room.recordedOxygen)) {
			rewriteRecord(room.seed());
		}
		room.recordedOxygen = Double.NaN;
		roomRemoved(room);
	}

	/**
	 * Enregistrement de l'O2 d'une pièce : écrit quand il change d'au moins un quantum (ou sur demande), effacé quand la pièce
	 * fuit ou se vide. Une pièce en attente garde le sien.
	 */
	private void writeRecord(Room room, boolean force) {
		boolean recorded = !Double.isNaN(room.recordedOxygen);
		if (!holdsOxygen(room) ? recorded : force || !recorded
			|| Math.abs(room.oxygen() - room.recordedOxygen) >= PressureSettings.recordQuantum(room.capacity())) {
			rewriteRecord(room.seed());
		}
	}

	private static boolean holdsOxygen(Room room) {
		return room.status() != RoomStatus.LEAKING && room.oxygen() > EPSILON;
	}

	/**
	 * Réécrit l'enregistrement d'une graine : l'O2 de sa pièce, plus le dépôt de même graine pas encore absorbé (l'une effacerait
	 * l'autre). Relue, la somme est un seul dépôt : rien n'est compté deux fois. Elle reste à partager si le dépôt l'était.
	 */
	private void rewriteRecord(long seed) {
		double litres = deposits.getOrDefault(seed, 0.0);
		Room room = roomByCell.get(seed);
		if (room != null && room.seed() == seed) {
			boolean holds = holdsOxygen(room);
			litres += holds ? room.oxygen() : 0.0;
			room.recordedOxygen = holds ? room.oxygen() : Double.NaN;
		}
		if (litres > EPSILON) {
			store.write(seed, litres, isOldDeposit(seed));
		} else {
			store.erase(seed);
		}
	}

	/** Rétention des pièces et des graines (voir la documentation de la classe), puis nettoyage des attentes. */
	private void retain() {
		List<Room> dropped = null;
		for (Room room : rooms) {
			boolean recentVent = now - room.lastVentTick < PressureSettings.ventGraceTicks;
			boolean keep = room.status() == RoomStatus.LEAKING ? recentVent : recentVent || room.oxygen() > EPSILON;
			if (!keep) {
				if (dropped == null) {
					dropped = new ArrayList<>();
				}
				dropped.add(room);
			}
		}
		if (dropped != null) {
			for (Room room : dropped) {
				removeRoom(room, true);
			}
		}
		ObjectIterator<Long2LongMap.Entry> vents = ventSeeds.long2LongEntrySet().fastIterator();
		while (vents.hasNext()) {
			Long2LongMap.Entry entry = vents.next();
			if (now - entry.getLongValue() >= PressureSettings.ventGraceTicks) {
				if (!deposits.containsKey(entry.getLongKey())) {
					seedRetry.remove(entry.getLongKey());
				}
				vents.remove();
			}
		}
		if (now >= nextPrune) {
			nextPrune = now + PRUNE_TICKS;
			roomWaiters.values().removeIf(set -> {
				set.removeIf(room -> !isLive(room));
				return set.isEmpty();
			});
			seedWaiters.values().removeIf(set -> {
				set.removeIf(seed -> !ventSeeds.containsKey(seed) && !deposits.containsKey(seed));
				return set.isEmpty();
			});
		}
	}
}
