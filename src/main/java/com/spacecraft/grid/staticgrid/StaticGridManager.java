package com.spacecraft.grid.staticgrid;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorGate;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.conveyor.ConveyorSink;
import com.spacecraft.grid.gas.GasNode;
import com.spacecraft.grid.link.PowerLinks;
import com.spacecraft.logic.GridAgent;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongLists;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

/**
 * Grilles statiques d'un {@link ServerLevel}. Rien n'est persisté : tout se reconstruit à partir
 * des block entities chargées.
 *
 * <ul>
 *   <li>Les événements (bloc membre posé ou retiré — mixin M11 —, BE chargée ou déchargée, chunk
 *       devenu accessible ou inaccessible) sont seulement notés. Le travail est fait par
 *       {@link #flush()} : au début du tick du niveau, ou à la demande (première requête qui suit
 *       un changement).</li>
 *   <li>Un bloc sans BE ni convoyeur posé contre une seule grille (tous ses voisins membres en font
 *       partie, ou sont posés dans le même lot) y est ajouté directement, sans parcours. Retirés, des blocs sans BE ni
 *       convoyeur la quittent de même, par régions connexes du lot, si les voisins vivants de chaque région restent
 *       reliés sans elle (parcours local borné, {@link #LOCAL_REMOVAL_REACH} positions) : une case de rideau de porte
 *       de hangar qui rentre ne refait pas toute la grille d'une base.</li>
 *   <li>Tout autre changement (retrait et scission, fusion, convoyeur, BE posée contre une grille,
 *       chunk) marque la grille sale. Elle reste en service et n'est refaite (parcours plafonné
 *       depuis ses BE) qu'une fois {@link #REBUILD_COOLDOWN} ticks écoulés depuis sa construction :
 *       poser et casser en boucle coûte au plus un parcours par grille et par délai.</li>
 *   <li>Un parcours ne lit jamais un chunk inaccessible et s'arrête aux positions d'une autre grille :
 *       les grilles ne se chevauchent pas, une BE n'est que dans un réseau électrique. Une BE dont le
 *       chunk est inaccessible n'a pas de grille ; elle attend, indexée par chunk, qu'il le redevienne.</li>
 *   <li>Une BE retirée ou déchargée quitte aussitôt le réseau électrique de sa grille.</li>
 *   <li>Ensuite, chaque grille résout son réseau électrique (une fois par tick).</li>
 * </ul>
 */
public final class StaticGridManager {
	/** Délai minimal (ticks) entre la construction d'une grille et sa reconstruction complète. */
	public static final int REBUILD_COOLDOWN = 10;
	/**
	 * Multijoueur ({@link GridAgent#ownerRequired}) : cases au plus des grilles refaites par niveau et par tick, une grille au moins
	 * (audit de sécurité du 2026-12-05, 5.B3 : chaque grille pouvait coûter un parcours de 32 768 cases toutes les 10 ticks, sans
	 * plafond commun). Les grilles dues au-delà restent en service et sont refaites aux ticks suivants, dans leur ordre. Solo : aucun
	 * plafond.
	 */
	public static long rebuildCellsPerTick = 4L * GridMembership.MAX_GRID_BLOCKS;

	/** Un gestionnaire par niveau, retiré au déchargement du niveau et à l'arrêt du serveur. */
	private static final Map<ServerLevel, StaticGridManager> MANAGERS = new IdentityHashMap<>();
	private static final Direction[] DIRECTIONS = Direction.values();
	private static long nextGridId = 1;

	private final ServerLevel level;
	private final StaticGrid emptyGrid;
	/** BE fonctionnelles chargées dans le monde, par position. */
	private final Long2ObjectOpenHashMap<SEBlockEntity> loaded = new Long2ObjectOpenHashMap<>();
	private final Long2ObjectOpenHashMap<StaticGrid> gridByPos = new Long2ObjectOpenHashMap<>();
	private final Set<StaticGrid> grids = new ReferenceLinkedOpenHashSet<>();
	/** Positions dont le bloc membre a changé, dans l'ordre des changements. */
	private final LongLinkedOpenHashSet dirtyPositions = new LongLinkedOpenHashSet();
	/** Grilles à refaire ; elles restent en service jusqu'à la fin de leur délai. */
	private final Set<StaticGrid> dirtyGrids = new ReferenceLinkedOpenHashSet<>();
	/** BE chargées depuis le dernier passage, sans grille. */
	private final Set<SEBlockEntity> pending = new ReferenceLinkedOpenHashSet<>();
	/** BE sans grille dont le parcours a rencontré une grille à refaire : reprises avec elle. */
	private final Map<StaticGrid, List<SEBlockEntity>> blocked = new IdentityHashMap<>();
	/**
	 * Grilles à refaire avant d'être de nouveau à jour, sans BE mise de côté avec elles (revue du lot 8, {@link #awaitsRebuild}) :
	 * seconde grille touchée par une semence (la première la garde), grille dont un chunk est devenu inaccessible. Oubliées à leur
	 * dissolution.
	 */
	private final Set<StaticGrid> awaited = new ReferenceLinkedOpenHashSet<>();
	/** BE sans grille dont le chunk est inaccessible, par chunk : reprises quand il le redevient. */
	private final Long2ObjectOpenHashMap<Set<SEBlockEntity>> waiting = new Long2ObjectOpenHashMap<>();
	/**
	 * Positions des BE retirées ou déchargées depuis le dernier passage : un bloc qui portait une BE ne quitte jamais sa grille par
	 * retrait incrémental (Fabric prévient du déchargement avant l'écriture du bloc, la position n'est donc plus dans
	 * {@link #loaded} au passage suivant).
	 */
	private final LongOpenHashSet removedBlockEntities = new LongOpenHashSet();
	/** Semences dont la troncature a déjà été journalisée (une fois par position). */
	private final LongOpenHashSet truncationLogged = new LongOpenHashSet();
	private long ticks;
	/** Résolutions sautées de grilles figées (revue du lot 6B, BL-1 ; tests). */
	private long frozenSkips;
	/** Cases des grilles dissoutes pour être refaites au tick {@link #budgetTick} (plafond multijoueur, audit 5.B3). */
	private long budgetTick = Long.MIN_VALUE;
	private long budgetUsed;
	/** Reconstructions remises au tick suivant faute de budget, depuis le chargement (tests, mesures). */
	private int deferredRebuilds;
	private long nextDueTick = Long.MAX_VALUE;
	private boolean dirty;
	private boolean flushing;
	/** Grilles construites (parcours complets) et temps passé à les dissoudre et construire, depuis le chargement (mesures, tests). */
	private int gridBuilds;
	private long gridBuildNanos;
	/** Bases de la limite de vaisseaux et de bases tenues d'après les grilles de ce niveau (rien tant qu'aucune limite n'est en usage). */
	private final StaticGridBases bases = new StaticGridBases(this);
	/** Contrôles « nouvelle base » faits à la pose depuis le chargement ({@link #wouldStartNewGrid} ; mesures, tests). */
	private int placementProbes;

	private StaticGridManager(ServerLevel level) {
		this.level = level;
		this.emptyGrid = StaticGrid.empty(level);
	}

	/** Branche les événements Fabric ; à appeler une fois à l'initialisation du mod. */
	public static void init() {
		ServerTickEvents.START_LEVEL_TICK.register(level -> {
			StaticGridManager manager = MANAGERS.get(level);
			if (manager != null) {
				manager.tick();
			}
		});
		ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((blockEntity, level) -> {
			if (blockEntity instanceof SEBlockEntity seBlockEntity) {
				get(level).onLoad(seBlockEntity);
			}
		});
		ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((blockEntity, level) -> {
			StaticGridManager manager = MANAGERS.get(level);
			if (manager != null && blockEntity instanceof SEBlockEntity seBlockEntity) {
				manager.onUnload(seBlockEntity);
			}
		});
		ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> {
			StaticGridManager manager = MANAGERS.get(level);
			if (manager != null) {
				manager.onChunkAccessible(chunk.getPos().pack());
			}
		});
		ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
			StaticGridManager manager = MANAGERS.get(level);
			if (manager != null) {
				manager.onChunkInaccessible(chunk.getPos().pack());
			}
		});
		// Un chunk peut rester en mémoire en devenant inaccessible (getChunkNow renvoie null, sans
		// déchargement de ses BE), puis le redevenir sans nouveau CHUNK_LOAD : on suit donc aussi
		// le passage du statut FULL dans les deux sens.
		ServerChunkEvents.FULL_CHUNK_STATUS_CHANGE.register((level, chunk, oldStatus, newStatus) -> {
			StaticGridManager manager = MANAGERS.get(level);
			if (manager == null || chunk == null) {
				return;
			}
			boolean wasAccessible = oldStatus.isOrAfter(FullChunkStatus.FULL);
			boolean accessible = newStatus.isOrAfter(FullChunkStatus.FULL);
			if (accessible && !wasAccessible) {
				manager.onChunkAccessible(chunk.getPos().pack());
			} else if (wasAccessible && !accessible) {
				manager.onChunkInaccessible(chunk.getPos().pack());
			}
		});
		ServerLevelEvents.UNLOAD.register((server, level) -> MANAGERS.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> MANAGERS.clear());
	}

	public static StaticGridManager get(ServerLevel level) {
		return MANAGERS.computeIfAbsent(level, StaticGridManager::new);
	}

	/** Gestionnaire de ce niveau s'il existe déjà, sans en créer. */
	static @Nullable StaticGridManager existing(ServerLevel level) {
		return MANAGERS.get(level);
	}

	/** Gestionnaires existants (copie). */
	static List<StaticGridManager> managers() {
		return List.copyOf(MANAGERS.values());
	}

	/**
	 * Point d'entrée du mixin M11 : un bloc vient de changer dans une section de chunk. Sans
	 * gestionnaire (aucune BE du mod dans ce niveau), il n'y a pas de grille à tenir à jour.
	 */
	public static void onBlockChanged(ServerLevel level, BlockPos pos, BlockState previous, BlockState state) {
		StaticGridManager manager = MANAGERS.get(level);
		if (manager != null && (GridMembership.isMember(previous) || GridMembership.isMember(state))) {
			manager.dirtyPositions.add(pos.asLong());
			manager.dirty = true;
		}
	}

	/** Reconstructions remises au tick suivant faute de budget (multijoueur), depuis le chargement (tests, mesures). */
	public int deferredRebuilds() {
		return deferredRebuilds;
	}

	/** Grilles construites par un parcours complet depuis le chargement du niveau (mesures, tests). */
	public int gridBuilds() {
		return gridBuilds;
	}

	/** Temps passé à dissoudre et construire des grilles depuis le chargement du niveau, en nanosecondes (mesures, tests). */
	public long gridBuildNanos() {
		return gridBuildNanos;
	}

	/** Contexte de la grille dont cette BE fait partie, ou null si elle n'en a pas (encore). */
	public @Nullable GridContext contextOf(SEBlockEntity blockEntity) {
		StaticGrid grid = gridAt(blockEntity.gridPos());
		return grid != null && grid.owns(blockEntity) ? grid.context() : null;
	}

	/** Contexte de la grille contenant ce bloc, sinon un contexte rattaché à une grille vide. */
	public GridContext contextAt(BlockPos pos) {
		StaticGrid grid = gridAt(pos);
		return grid != null ? grid.context() : emptyGrid.context();
	}

	public @Nullable StaticGrid gridAt(BlockPos pos) {
		flush();
		return gridByPos.get(pos.asLong());
	}

	/**
	 * La grille {@code grid} attend-elle sa reconstruction pour être de nouveau à jour ? Elle doit reprendre des BE chargées à des
	 * positions qu'elle tient encore, ou qui la touchent (chunk revenu avant la dissolution de l'ancienne grille, bloc remplacé moins
	 * de {@value #REBUILD_COOLDOWN} ticks après sa construction ; revue du lot 7, B-1), y compris quand la semence en touche deux et
	 * attend avec l'autre ; ou un de ses chunks est devenu inaccessible (revue du lot 8). Ces BE n'ont encore aucune grille : une
	 * station jointe n'est listée qu'une fois refaite. Les BE retirées ou déchargées entre-temps ne comptent plus (oubliées ici).
	 */
	public boolean awaitsRebuild(StaticGrid grid) {
		flush();
		if (awaited.contains(grid)) {
			return true;
		}
		List<SEBlockEntity> waiting = blocked.get(grid);
		if (waiting == null) {
			return false;
		}
		waiting.removeIf(blockEntity -> blockEntity.isRemoved() || loaded.get(blockEntity.gridPos().asLong()) != blockEntity);
		if (waiting.isEmpty()) {
			blocked.remove(grid);
			return false;
		}
		return true;
	}

	/**
	 * Une partie de la grille peut-elle manquer, faute de chunk chargé : son parcours s'est arrêté à un chunk inaccessible, ou elle
	 * attend d'être reconstruite ({@link #awaitsRebuild} : chunk perdu ou retrouvé ; vrai aussi quelques ticks après une pose, tout
	 * étant chargé) ? Ne charge rien.
	 */
	public boolean partlyLoaded(StaticGrid grid) {
		return !grid.frontierChunks().isEmpty() || awaitsRebuild(grid);
	}

	// --- Bases de la limite de vaisseaux et de bases (StaticGridBases) -------------------------

	/**
	 * Un bloc posé en {@code pos} (état {@code state}, toutes ses cases) commencerait-il à coup sûr une nouvelle grille, donc une
	 * nouvelle base ? Vrai seulement si c'est certain : aucun voisin, ni aucun membre relié par moins de
	 * {@value #LOCAL_REMOVAL_REACH} positions de membres sans grille (armure, convoyeur pas encore indexé), n'appartient à une
	 * grille ni ne porte de BE ; un chunk inaccessible ou un parcours trop long rendent faux (on ne refuse jamais dans le doute).
	 * Contrôle de la limite à la pose ({@code ShipLimits#baseRefusal}), pour un joueur limité seulement.
	 */
	public boolean wouldStartNewGrid(BlockPos pos, BlockState state) {
		placementProbes++;
		if (!GridMembership.isMember(state)) {
			// Une semence non membre forme une grille à elle seule.
			return true;
		}
		LongOpenHashSet cells = new LongOpenHashSet();
		cells.add(pos.asLong());
		for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(state, pos)) {
			cells.add(cell.pos().asLong());
		}
		return isolated(cells);
	}

	/**
	 * Comme {@link #wouldStartNewGrid(BlockPos, BlockState)} pour des blocs membres posés ensemble en {@code cells} (positions
	 * {@link BlockPos#asLong} ; désassemblage d'un vaisseau) : vrai seulement s'ils ne touchent, ni directement ni par moins de
	 * {@value #LOCAL_REMOVAL_REACH} positions de membres sans grille, aucune grille ni aucune BE.
	 */
	public boolean wouldStartNewGrid(LongCollection cells) {
		placementProbes++;
		return isolated(new LongOpenHashSet(cells));
	}

	private boolean isolated(LongOpenHashSet cells) {
		flush();
		ChunkCache chunkCache = new ChunkCache(level);
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		LongOpenHashSet visited = new LongOpenHashSet(cells);
		LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
		LongIterator iterator = cells.iterator();
		while (iterator.hasNext()) {
			queue.enqueue(iterator.nextLong());
		}
		int reached = 0;
		while (!queue.isEmpty()) {
			long key = queue.dequeueLong();
			for (Direction direction : DIRECTIONS) {
				long next = BlockPos.offset(key, direction);
				if (visited.contains(next) || level.isOutsideBuildHeight(BlockPos.getY(next))) {
					continue;
				}
				LevelChunk chunk = chunkCache.get(BlockPos.getX(next) >> 4, BlockPos.getZ(next) >> 4);
				if (chunk == null) {
					return false;
				}
				if (!GridMembership.isMember(chunk.getBlockState(cursor.set(next)))) {
					continue;
				}
				if (gridByPos.containsKey(next) || loaded.containsKey(next)) {
					// Agrandit ou relie des bases (ou une BE attend sa grille).
					return false;
				}
				if (++reached > LOCAL_REMOVAL_REACH) {
					return false;
				}
				visited.add(next);
				queue.enqueue(next);
			}
		}
		return true;
	}

	/** Contrôles « nouvelle base » faits à la pose depuis le chargement du niveau (mesures, tests). */
	public int placementProbes() {
		return placementProbes;
	}

	/**
	 * Le poseur d'une BE a changé ({@code SEBlockEntity}) : sa grille est revue au prochain passage (nouveau décompte du
	 * propriétaire majoritaire de sa base, sans reconstruction). Rien sans suivi des bases.
	 */
	public static void onPlacerChanged(SEBlockEntity blockEntity) {
		if (blockEntity.isHosted() || !(blockEntity.getLevel() instanceof ServerLevel serverLevel)) {
			return;
		}
		StaticGridManager manager = MANAGERS.get(serverLevel);
		if (manager == null || !manager.bases.tracking()) {
			return;
		}
		StaticGrid grid = manager.gridByPos.get(blockEntity.gridPos().asLong());
		if (grid != null && grid.owns(blockEntity)) {
			manager.bases.reobserve(grid);
			manager.dirty = true;
		}
	}

	/**
	 * Couture de test : un chunk devient inaccessible ou le redevient pour les grilles (avec {@link TestHooks#setChunkHidden},
	 * que lit {@link ChunkCache}), sans rien décharger.
	 */
	public void simulateChunkAccessibility(long chunk, boolean accessible) {
		if (!TestHooks.available()) {
			throw new IllegalStateException("Accessibilité des chunks simulée hors de l'environnement de test");
		}
		if (accessible) {
			onChunkAccessible(chunk);
		} else {
			onChunkInaccessible(chunk);
		}
	}

	ServerLevel level() {
		return level;
	}

	StaticGridBases bases() {
		return bases;
	}

	/** Grille qui indexe la position, sans passage ({@link StaticGridBases}, pendant un passage). */
	@Nullable StaticGrid indexedGrid(long pos) {
		return gridByPos.get(pos);
	}

	Collection<StaticGrid> liveGrids() {
		return grids;
	}

	boolean isLive(StaticGrid grid) {
		return grids.contains(grid);
	}

	boolean isDirty(StaticGrid grid) {
		return dirtyGrids.contains(grid);
	}

	/**
	 * Une BE fonctionnelle suivie est-elle là sans grille (elle en recevra une : semence en attente, bloquée par une grille à
	 * refaire, ou reconstruction remise faute de budget) ?
	 */
	boolean awaitsGrid(long pos) {
		return loaded.containsKey(pos) && !gridByPos.containsKey(pos);
	}

	long ticks() {
		return ticks;
	}

	/** Demande un passage (démarrage du suivi des bases : toutes les grilles à observer). */
	void requestFlush() {
		dirty = true;
	}

	// --- Événements -----------------------------------------------------------------------------

	private void onLoad(SEBlockEntity blockEntity) {
		if (blockEntity.isHosted()) {
			return;
		}
		loaded.put(blockEntity.gridPos().asLong(), blockEntity);
		pending.add(blockEntity);
		dirty = true;
	}

	private void onUnload(SEBlockEntity blockEntity) {
		long key = blockEntity.gridPos().asLong();
		if (loaded.get(key) == blockEntity) {
			loaded.remove(key);
		}
		pending.remove(blockEntity);
		stopWaiting(blockEntity, key);
		truncationLogged.remove(key);
		// La topologie sera refaite plus tard (changement de bloc ou de chunk), mais la BE quitte
		// tout de suite le réseau : une batterie déchargée ne doit plus fournir d'énergie.
		StaticGrid owner = gridByPos.get(key);
		if (owner != null) {
			owner.detach(blockEntity);
			removedBlockEntities.add(key);
			// Passage au prochain tick (il vide l'ensemble ; un retrait de bloc y est de toute façon déjà noté).
			dirty = true;
		}
	}

	private void onChunkAccessible(long chunk) {
		if (bases.chunkAccessible(chunk)) {
			// Bases de ce chunk à revoir (déchargées, effacées hors jeu) au prochain passage.
			dirty = true;
		}
		Set<SEBlockEntity> resumed = waiting.remove(chunk);
		if (resumed != null) {
			pending.addAll(resumed);
			dirty = true;
		}
		for (StaticGrid grid : grids) {
			if (grid.frontierChunks().contains(chunk)) {
				markGridDirty(grid);
			}
		}
	}

	private void onChunkInaccessible(long chunk) {
		for (StaticGrid grid : grids) {
			if (grid.chunks().contains(chunk)) {
				markGridDirty(grid);
				awaited.add(grid);
			}
		}
	}

	private void markGridDirty(StaticGrid grid) {
		if (grids.contains(grid) && dirtyGrids.add(grid)) {
			nextDueTick = Math.min(nextDueTick, dueTick(grid));
		}
	}

	private static long dueTick(StaticGrid grid) {
		return grid.builtTick() + REBUILD_COOLDOWN;
	}

	// --- Recalcul -------------------------------------------------------------------------------

	private void tick() {
		ticks++;
		flush();
		if (!level.tickRateManager().runsNormally()) {
			return;
		}
		// Copie : un rappel de résolution qui interrogerait les grilles ne doit pas modifier la collection parcourue.
		// Énergie partagée par les connecteurs verrouillés (P8, lot B, PowerLinks) : clé de tick serveur commune aux vaisseaux.
		long tickKey = level.getServer().getTickCount();
		for (StaticGrid grid : List.copyOf(grids)) {
			// Revue du lot 6B, BL-1 : hors simulation, une grille statique est figée, comme vanilla. Une station dont aucun chunk ne
			// simule ses blocs (chargée seulement : vue liée, jointure, bord de la zone chargée) ne résout plus son réseau : aucun
			// combustible brûlé, aucune batterie qui se vide ou se charge, aucun setChanged hors simulation. Ses blocs gardent leur
			// dernier état résolu ; la résolution reprend dès qu'un de ses chunks simule de nouveau.
			if (simulated(grid)) {
				PowerLinks.resolve(level, grid, tickKey);
			} else {
				frozenSkips++;
			}
		}
	}

	/** Un chunk au moins de la grille simule-t-il ses blocs ? */
	private boolean simulated(StaticGrid grid) {
		LongIterator chunks = grid.chunks().iterator();
		while (chunks.hasNext()) {
			if (level.shouldTickBlocksAt(chunks.nextLong())) {
				return true;
			}
		}
		return false;
	}

	/** La grille {@code grid} du monde est-elle figée (aucun de ses chunks ne simule ses blocs ; revue du lot 6B, BL-1) ? */
	public boolean frozen(BlockGrid grid) {
		return grid instanceof StaticGrid staticGrid && grids.contains(staticGrid) && !simulated(staticGrid);
	}

	/** Résolutions sautées de grilles figées depuis le démarrage (tests). */
	public long frozenSkips() {
		return frozenSkips;
	}

	/**
	 * Applique les changements notés depuis le dernier passage et refait les grilles dont le délai
	 * est écoulé. Sans effet si rien n'a changé ; protégé contre la ré-entrée (rappels des BE).
	 */
	public void flush() {
		if (flushing || (!dirty && ticks < nextDueTick)) {
			return;
		}
		flushing = true;
		try {
			dirty = false;
			bases.beginFlush();
			ChunkCache chunkCache = new ChunkCache(level);
			applyBlockChanges(chunkCache);

			Deque<SEBlockEntity> seeds = new ArrayDeque<>(pending);
			pending.clear();
			List<StaticGrid> built = new ArrayList<>();
			long start = System.nanoTime();
			// Une semence peut marquer sale une grille ancienne (délai déjà écoulé) : on la refait
			// dans le même passage. Une grille construite ici n'est jamais due avant REBUILD_COOLDOWN,
			// donc la boucle s'arrête.
			boolean deferred;
			do {
				deferred = dissolveDueGrids(seeds);
				buildFromSeeds(seeds, built, chunkCache);
			} while (!deferred && hasDueGrid());
			if (!built.isEmpty()) {
				gridBuilds += built.size();
				gridBuildNanos += System.nanoTime() - start;
			}
			bases.afterFlush(built);

			nextDueTick = Long.MAX_VALUE;
			for (StaticGrid grid : dirtyGrids) {
				nextDueTick = Math.min(nextDueTick, dueTick(grid));
			}
			nextDueTick = Math.min(nextDueTick, bases.nextCheckTick());
			for (StaticGrid grid : built) {
				if (grids.contains(grid)) {
					for (SEBlockEntity blockEntity : List.copyOf(grid.blockEntities())) {
						blockEntity.onGridRebuilt(grid);
					}
				}
			}
		} finally {
			flushing = false;
		}
	}

	/**
	 * Applique, en un lot, les changements de blocs notés depuis le dernier passage. Les retraits d'une même grille sont traités
	 * ensemble, par régions connexes ({@link #removeIncrementally}) : deux blocs voisins retirés dans le même tick (explosion,
	 * meuleuse de vaisseau, porte de 2 blocs, {@code /fill}) ne passent jamais l'un pour l'autre pour des feuilles. Puis les ajouts,
	 * en plusieurs passes ({@link #attachIncrementally}) : des blocs voisins posés ensemble contre une grille la rejoignent tous.
	 */
	private void applyBlockChanges(ChunkCache chunkCache) {
		if (dirtyPositions.isEmpty()) {
			removedBlockEntities.clear();
			return;
		}
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		Map<StaticGrid, LongOpenHashSet> removals = null;
		LongLinkedOpenHashSet additions = null;
		LongIterator iterator = dirtyPositions.iterator();
		while (iterator.hasNext()) {
			long key = iterator.nextLong();
			StaticGrid owner = gridByPos.get(key);
			LevelChunk chunk = chunkCache.get(BlockPos.getX(key) >> 4, BlockPos.getZ(key) >> 4);
			if (chunk == null) {
				// Chunk devenu inaccessible entre-temps : les événements de chunk s'occupent du reste.
				if (owner != null) {
					markGridDirty(owner);
					awaited.add(owner);
				}
				continue;
			}
			BlockState state = chunk.getBlockState(cursor.set(key));
			if (!GridMembership.isMember(state)) {
				// Retrait d'un membre : la grille peut se scinder (traité plus bas, avec les autres retraits du lot).
				if (owner != null) {
					if (removals == null) {
						removals = new IdentityHashMap<>();
					}
					removals.computeIfAbsent(owner, grid -> new LongOpenHashSet()).add(key);
				}
				continue;
			}
			boolean conveyor = state.getBlock() instanceof ConveyorConnectable;
			if (owner != null) {
				// Membre remplacé par un autre : seule la connexité des convoyeurs peut changer (une BE
				// nouvelle passe par les semences, une BE retirée a déjà quitté la grille).
				if (conveyor || owner.conveyorNetworkAt(key) != null) {
					markGridDirty(owner);
				}
				continue;
			}
			if (loaded.containsKey(key)) {
				continue;
			}
			if (additions == null) {
				additions = new LongLinkedOpenHashSet();
			}
			additions.add(key);
		}
		if (removals != null) {
			removals.forEach((owner, keys) -> removeIncrementally(owner, keys, chunkCache, cursor));
		}
		if (additions != null) {
			attachIncrementally(additions, chunkCache, cursor);
		}
		dirtyPositions.clear();
		removedBlockEntities.clear();
	}

	/**
	 * Retraits d'un lot dans la grille {@code owner} (HANGAR_SHUTTER_DESIGN, étape 12 et corrections après revue : une case de
	 * rideau qui rentre ne refait pas toute la grille d'une base). Les positions retirées sont groupées en régions connexes ;
	 * chaque région quitte la grille sans parcours complet si elle ne portait ni block entity ni convoyeur et si ses voisins
	 * vivants (membres de la grille encore présents) restent reliés entre eux sans passer par elle ({@link #locallyConnected},
	 * parcours borné à {@value #LOCAL_REMOVAL_REACH} positions ; une région à un seul voisin vivant l'est d'office). Toute région
	 * douteuse (scission possible, voisin hors de portée, chunk inaccessible, voisin indexé qui n'est plus membre, block entity
	 * retirée, grille déjà sale ou tronquée) fait refaire la grille, comme avant. Une grille qui n'a plus de block entity est
	 * refaite aussi (dissoute) : une grille sans block entity n'existe pas.
	 */
	private void removeIncrementally(StaticGrid owner, LongOpenHashSet removed, ChunkCache chunkCache, BlockPos.MutableBlockPos cursor) {
		if (owner.truncated() || dirtyGrids.contains(owner) || !grids.contains(owner)) {
			markGridDirty(owner);
			return;
		}
		LongOpenHashSet pending = new LongOpenHashSet(removed);
		while (!pending.isEmpty()) {
			long seed = pending.iterator().nextLong();
			LongArrayList region = new LongArrayList();
			LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
			pending.remove(seed);
			region.add(seed);
			queue.enqueue(seed);
			while (!queue.isEmpty()) {
				long pos = queue.dequeueLong();
				for (Direction direction : DIRECTIONS) {
					long next = BlockPos.offset(pos, direction);
					if (pending.remove(next)) {
						region.add(next);
						queue.enqueue(next);
					}
				}
			}
			if (!removeRegion(owner, region, chunkCache, cursor)) {
				markGridDirty(owner);
				return;
			}
		}
		if (owner.blockEntities().isEmpty()) {
			markGridDirty(owner);
		}
	}

	/** Une région connexe de positions retirées quitte la grille si c'est sûr (voir {@link #removeIncrementally}) ; sinon faux. */
	private boolean removeRegion(StaticGrid owner, LongArrayList region, ChunkCache chunkCache, BlockPos.MutableBlockPos cursor) {
		if (region.size() > LOCAL_REMOVAL_REACH) {
			return false;
		}
		LongOpenHashSet inside = new LongOpenHashSet(region);
		LongOpenHashSet seen = new LongOpenHashSet();
		LongArrayList neighbours = new LongArrayList();
		for (int i = 0; i < region.size(); i++) {
			long key = region.getLong(i);
			if (owner.conveyorNetworkAt(key) != null || removedBlockEntities.contains(key) || loaded.containsKey(key)) {
				return false;
			}
			for (Direction direction : DIRECTIONS) {
				long neighbour = BlockPos.offset(key, direction);
				if (inside.contains(neighbour) || gridByPos.get(neighbour) != owner || !seen.add(neighbour)) {
					continue;
				}
				// Voisin indexé à la grille : il doit être encore membre (sinon : chunk inaccessible, ou retiré sans être noté).
				if (membership(neighbour, chunkCache, cursor) != GridScan.MEMBER) {
					return false;
				}
				neighbours.add(neighbour);
			}
		}
		if (neighbours.isEmpty() || neighbours.size() > 1 && !locallyConnected(owner, inside, neighbours, chunkCache, cursor)) {
			return false;
		}
		for (int i = 0; i < region.size(); i++) {
			long key = region.getLong(i);
			owner.removeMember(key);
			gridByPos.remove(key, owner);
		}
		bases.resized(owner);
		return true;
	}

	/** Positions visitées au plus pour vérifier qu'un retrait ne scinde pas une grille (et taille maximale d'une région retirée). */
	static final int LOCAL_REMOVAL_REACH = 256;

	/**
	 * Les positions {@code sources} (membres vivants de {@code owner}) sont-elles reliées entre elles par des membres vivants de
	 * {@code owner}, sans passer par {@code excluded}, en au plus {@value #LOCAL_REMOVAL_REACH} positions visitées ? Parcours en
	 * largeur lancé depuis toutes les sources à la fois : deux fronts qui se rencontrent réunissent leurs sources (union-find) ; le
	 * rayon exploré est ainsi la moitié de la distance entre sources, même dans une dalle épaisse.
	 */
	private boolean locallyConnected(StaticGrid owner, LongOpenHashSet excluded, LongArrayList sources, ChunkCache chunkCache,
		BlockPos.MutableBlockPos cursor) {
		int count = sources.size();
		int[] parent = new int[count];
		for (int i = 0; i < count; i++) {
			parent[i] = i;
		}
		int components = count;
		Long2IntOpenHashMap labels = new Long2IntOpenHashMap();
		labels.defaultReturnValue(-1);
		LongOpenHashSet rejected = new LongOpenHashSet();
		LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
		for (int i = 0; i < count; i++) {
			long source = sources.getLong(i);
			labels.put(source, i);
			queue.enqueue(source);
		}
		while (!queue.isEmpty()) {
			long pos = queue.dequeueLong();
			int label = labels.get(pos);
			for (Direction direction : DIRECTIONS) {
				long next = BlockPos.offset(pos, direction);
				if (excluded.contains(next) || rejected.contains(next)) {
					continue;
				}
				int other = labels.get(next);
				if (other >= 0) {
					int a = root(parent, label);
					int b = root(parent, other);
					if (a != b) {
						parent[b] = a;
						if (--components == 1) {
							return true;
						}
					}
					continue;
				}
				if (gridByPos.get(next) != owner || membership(next, chunkCache, cursor) != GridScan.MEMBER) {
					rejected.add(next);
					continue;
				}
				if (labels.size() >= LOCAL_REMOVAL_REACH) {
					return false;
				}
				labels.put(next, label);
				queue.enqueue(next);
			}
		}
		return false;
	}

	/** Racine d'une source dans l'union-find de {@link #locallyConnected} (compression des chemins). */
	private static int root(int[] parent, int index) {
		int r = index;
		while (parent[r] != r) {
			r = parent[r];
		}
		int i = index;
		while (parent[i] != r) {
			int next = parent[i];
			parent[i] = r;
			i = next;
		}
		return r;
	}

	/** Appartenance actuelle d'une position (chunk inaccessible : {@link GridScan#INACCESSIBLE}). */
	private int membership(long pos, ChunkCache chunkCache, BlockPos.MutableBlockPos cursor) {
		if (level.isOutsideBuildHeight(BlockPos.getY(pos))) {
			return GridScan.NOT_MEMBER;
		}
		LevelChunk chunk = chunkCache.get(BlockPos.getX(pos) >> 4, BlockPos.getZ(pos) >> 4);
		if (chunk == null) {
			return GridScan.INACCESSIBLE;
		}
		return GridMembership.isMember(chunk.getBlockState(cursor.set(pos))) ? GridScan.MEMBER : GridScan.NOT_MEMBER;
	}

	/**
	 * Blocs membres sans BE posés hors de toute grille (un lot), en plusieurs passes. Un bloc dont tous les voisins membres
	 * appartiennent à une même grille, ou sont eux-mêmes des ajouts du lot, et qui n'est pas un convoyeur, y est simplement
	 * ajouté ; un voisin ajouté du lot la rejoindra par ses propres voisins (ou fera refaire les grilles s'il en touche une autre,
	 * ou une composante sans BE). Sinon (fusion, composante sans BE à absorber, convoyeur) les grilles voisines sont marquées
	 * sales. Un ajout sans grille voisine attend une passe suivante (un voisin du lot peut l'y relier) ; s'il n'en a toujours pas,
	 * il reste sans grille, comme avant.
	 */
	private void attachIncrementally(LongLinkedOpenHashSet additions, ChunkCache chunkCache, BlockPos.MutableBlockPos cursor) {
		boolean progress = true;
		while (progress && !additions.isEmpty()) {
			progress = false;
			LongIterator iterator = additions.iterator();
			while (iterator.hasNext()) {
				if (attach(iterator.nextLong(), additions, chunkCache, cursor)) {
					iterator.remove();
					progress = true;
				}
			}
		}
	}

	/** Un ajout du lot : vrai s'il est réglé (ajouté, grilles marquées sales, ou sans grille possible), faux s'il doit attendre. */
	private boolean attach(long key, LongLinkedOpenHashSet additions, ChunkCache chunkCache, BlockPos.MutableBlockPos cursor) {
		LevelChunk own = chunkCache.get(BlockPos.getX(key) >> 4, BlockPos.getZ(key) >> 4);
		if (own == null) {
			return true;
		}
		boolean conveyor = own.getBlockState(cursor.set(key)).getBlock() instanceof ConveyorConnectable;
		StaticGrid target = null;
		boolean incremental = !conveyor;
		boolean waitsForBatch = false;
		Set<StaticGrid> others = null;
		LongArrayList frontier = null;
		for (Direction direction : DIRECTIONS) {
			long neighbour = BlockPos.offset(key, direction);
			if (level.isOutsideBuildHeight(BlockPos.getY(neighbour))) {
				continue;
			}
			LevelChunk chunk = chunkCache.get(BlockPos.getX(neighbour) >> 4, BlockPos.getZ(neighbour) >> 4);
			if (chunk == null) {
				if (frontier == null) {
					frontier = new LongArrayList();
				}
				frontier.add(GridScan.chunkOf(neighbour));
				continue;
			}
			if (!GridMembership.isMember(chunk.getBlockState(cursor.set(neighbour)))) {
				continue;
			}
			StaticGrid grid = gridByPos.get(neighbour);
			if (grid == null) {
				if (additions.contains(neighbour)) {
					// Ajout du même lot : il rejoindra la grille par ses voisins (ou la fera refaire).
					waitsForBatch = true;
				} else {
					// Membre hors grille : composante sans BE à absorber, ou BE pas encore traitée.
					incremental = false;
				}
			} else if (target == null) {
				target = grid;
			} else if (grid != target) {
				incremental = false;
				if (others == null) {
					others = new ReferenceOpenHashSet<>();
				}
				others.add(grid);
			}
		}
		if (target == null) {
			// Aucune grille voisine : attendre qu'un ajout du lot en apporte une, sinon rien (composante sans BE).
			return !waitsForBatch;
		}
		if (incremental) {
			target.addMember(key, GridScan.chunkOf(key), frontier != null ? frontier : LongLists.EMPTY_LIST);
			gridByPos.put(key, target);
			bases.resized(target);
			return true;
		}
		markGridDirty(target);
		bases.grown(target);
		if (others != null) {
			others.forEach(this::markGridDirty);
		}
		return true;
	}

	private boolean hasDueGrid() {
		for (StaticGrid grid : dirtyGrids) {
			if (ticks >= dueTick(grid)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Dissout les grilles dues (leurs BE deviennent des semences). En multijoueur, tant que le budget du tick le permet
	 * ({@link #rebuildCellsPerTick}, une grille au moins par tick) ; vrai si une grille due a été remise au tick suivant.
	 */
	private boolean dissolveDueGrids(Deque<SEBlockEntity> seeds) {
		boolean limited = GridAgent.ownerRequired(level.getServer());
		if (budgetTick != ticks) {
			budgetTick = ticks;
			budgetUsed = 0L;
		}
		boolean deferred = false;
		List<StaticGrid> due = new ArrayList<>();
		for (StaticGrid grid : dirtyGrids) {
			if (ticks >= dueTick(grid)) {
				if (limited && budgetUsed > 0L && budgetUsed + grid.size() > rebuildCellsPerTick) {
					deferred = true;
					deferredRebuilds++;
					continue;
				}
				budgetUsed += Math.max(1, grid.size());
				due.add(grid);
			}
		}
		for (StaticGrid grid : due) {
			dissolve(grid, seeds);
		}
		return deferred;
	}

	private void dissolve(StaticGrid grid, Deque<SEBlockEntity> seeds) {
		dirtyGrids.remove(grid);
		awaited.remove(grid);
		if (!grids.remove(grid)) {
			return;
		}
		bases.dissolved(grid);
		LongIterator iterator = grid.members().iterator();
		while (iterator.hasNext()) {
			gridByPos.remove(iterator.nextLong(), grid);
		}
		seeds.addAll(grid.blockEntities());
		List<SEBlockEntity> unblocked = blocked.remove(grid);
		if (unblocked != null) {
			seeds.addAll(unblocked);
		}
	}

	private void buildFromSeeds(Deque<SEBlockEntity> seeds, List<StaticGrid> built, ChunkCache chunkCache) {
		WorldProbe probe = new WorldProbe(chunkCache);
		while (!seeds.isEmpty()) {
			SEBlockEntity seed = seeds.poll();
			long key = seed.gridPos().asLong();
			if (seed.isRemoved() || loaded.get(key) != seed) {
				continue;
			}
			StaticGrid owner = gridByPos.get(key);
			if (owner != null) {
				if (!owner.owns(seed)) {
					// Nouvelle BE sur une position déjà membre : sa grille la prendra en se refaisant.
					block(seed, owner);
				}
				continue;
			}
			GridScan.Result<StaticGrid> scan = GridScan.scan(key, GridMembership.MAX_GRID_BLOCKS, probe);
			if (scan == null) {
				// Chunk inaccessible : pas de grille (elle n'aurait ni voisins ni réseau électrique).
				startWaiting(seed, key);
				continue;
			}
			StaticGrid blocker = null;
			for (StaticGrid touched : scan.touched()) {
				// Une grille complète qui touche la composante doit l'absorber : on attend qu'elle se refasse.
				// Une grille tronquée ne l'atteindrait jamais : la composante forme alors sa propre grille.
				if (!touched.truncated()) {
					markGridDirty(touched);
					if (blocker == null) {
						blocker = touched;
					} else if (grids.contains(touched)) {
						// Seconde grille touchée : la semence attend avec la première, celle-ci sera refaite aussi (revue du lot 8).
						awaited.add(touched);
					}
				}
			}
			if (blocker != null) {
				block(seed, blocker);
				bases.grown(blocker);
				continue;
			}
			built.add(createGrid(seed, scan, chunkCache));
		}
	}

	/** Met la semence de côté jusqu'à la reconstruction de {@code grid} (marquée sale au passage). */
	private void block(SEBlockEntity seed, StaticGrid grid) {
		if (!grids.contains(grid)) {
			// Grille déjà dissoute : rien ne reprendrait la semence, on la retente au prochain passage.
			pending.add(seed);
			dirty = true;
			return;
		}
		markGridDirty(grid);
		blocked.computeIfAbsent(grid, g -> new ArrayList<>()).add(seed);
	}

	private void startWaiting(SEBlockEntity seed, long key) {
		waiting.computeIfAbsent(GridScan.chunkOf(key), chunk -> new ReferenceLinkedOpenHashSet<>()).add(seed);
	}

	private void stopWaiting(SEBlockEntity blockEntity, long key) {
		long chunk = GridScan.chunkOf(key);
		Set<SEBlockEntity> set = waiting.get(chunk);
		if (set != null && set.remove(blockEntity) && set.isEmpty()) {
			waiting.remove(chunk);
		}
	}

	private StaticGrid createGrid(SEBlockEntity seed, GridScan.Result<StaticGrid> scan, ChunkCache chunkCache) {
		LongList members = scan.members();
		List<SEBlockEntity> blockEntities = new ArrayList<>();
		Long2ObjectOpenHashMap<BlockState> conveyorStates = new Long2ObjectOpenHashMap<>();
		Long2ObjectOpenHashMap<BlockState> boundaryStates = new Long2ObjectOpenHashMap<>();
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		LongIterator iterator = members.iterator();
		while (iterator.hasNext()) {
			long key = iterator.nextLong();
			SEBlockEntity blockEntity = loaded.get(key);
			if (blockEntity != null && !blockEntity.isRemoved()) {
				blockEntities.add(blockEntity);
			}
			LevelChunk chunk = chunkCache.get(BlockPos.getX(key) >> 4, BlockPos.getZ(key) >> 4);
			if (chunk != null) {
				BlockState state = chunk.getBlockState(cursor.set(key));
				// Un bloc frontière (trieur) n'entre dans aucun réseau : ses deux côtés restent distincts ; ils le connaissent (passage).
				if (state.getBlock() instanceof ConveyorConnectable) {
					(ConveyorConnectable.isBoundary(state) ? boundaryStates : conveyorStates).put(key, state);
				}
			}
		}

		StaticGrid grid = new StaticGrid(level, nextGridId++, ticks, members, blockEntities, buildConveyorNetworks(conveyorStates, boundaryStates),
			scan.chunks(), scan.frontier(), scan.truncated(), new ArrayList<>(scan.touched()));
		iterator = members.iterator();
		while (iterator.hasNext()) {
			gridByPos.put(iterator.nextLong(), grid);
		}
		grids.add(grid);

		long seedKey = seed.gridPos().asLong();
		if (!scan.truncated()) {
			truncationLogged.remove(seedKey);
		} else if (truncationLogged.add(seedKey)) {
			SpaceCraft.LOGGER.warn("Grille statique tronquée à {} blocs près de {} (signalé une seule fois pour cette position)",
				GridMembership.MAX_GRID_BLOCKS, seed.gridPos());
		}
		return grid;
	}

	/**
	 * Découpe les blocs convoyeurs de la grille en réseaux connexes (liaisons {@link ConveyorConnectable#linked}, règle des bras des
	 * tubes) ; puits ({@link ConveyorSink} : connecteur en mode Éjecter) collectés avec les inventaires, et passages ({@link ConveyorGate} :
	 * trieurs de {@code boundaryStates}) avec chacun des réseaux qu'ils touchent.
	 */
	private Long2ObjectMap<ConveyorNetwork> buildConveyorNetworks(Long2ObjectOpenHashMap<BlockState> conveyorStates,
		Long2ObjectOpenHashMap<BlockState> boundaryStates) {
		Long2ObjectOpenHashMap<ConveyorNetwork> networks = new Long2ObjectOpenHashMap<>();
		LongSet visited = new LongOpenHashSet();
		LongIterator starts = conveyorStates.keySet().iterator();
		while (starts.hasNext()) {
			long start = starts.nextLong();
			if (!visited.add(start)) {
				continue;
			}
			LongArrayList component = new LongArrayList();
			List<ConveyorEndpoint> endpoints = new ArrayList<>();
			List<GasNode> gasNodes = new ArrayList<>();
			List<ConveyorSink> sinks = new ArrayList<>();
			Set<ConveyorGate> gates = new LinkedHashSet<>();
			LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
			queue.enqueue(start);
			while (!queue.isEmpty()) {
				long key = queue.dequeueLong();
				component.add(key);
				SEBlockEntity blockEntity = loaded.get(key);
				if (blockEntity instanceof ConveyorEndpoint endpoint) {
					endpoints.add(endpoint);
				}
				if (blockEntity instanceof GasNode gasNode) {
					gasNodes.add(gasNode);
				}
				if (blockEntity instanceof ConveyorSink sink) {
					sinks.add(sink);
				}
				BlockState state = conveyorStates.get(key);
				for (Direction direction : DIRECTIONS) {
					long neighbour = BlockPos.offset(key, direction);
					BlockState neighbourState = conveyorStates.get(neighbour);
					if (neighbourState != null && !visited.contains(neighbour)
						&& ConveyorConnectable.linked(state, direction, neighbourState)) {
						visited.add(neighbour);
						queue.enqueue(neighbour);
					}
					BlockState boundary = boundaryStates.get(neighbour);
					if (boundary != null && ConveyorConnectable.linked(state, direction, boundary) && loaded.get(neighbour) instanceof ConveyorGate gate) {
						gates.add(gate);
					}
				}
			}
			ConveyorNetwork network = new ConveyorNetwork(endpoints, gasNodes, sinks, gates);
			LongIterator iterator = component.iterator();
			while (iterator.hasNext()) {
				networks.put(iterator.nextLong(), network);
			}
		}
		return networks;
	}

	/** Lecture du monde pour {@link GridScan}, sans jamais charger de chunk. */
	private final class WorldProbe implements GridScan.Probe<StaticGrid> {
		private final ChunkCache chunks;
		private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

		WorldProbe(ChunkCache chunks) {
			this.chunks = chunks;
		}

		@Override
		public int probe(long pos) {
			if (level.isOutsideBuildHeight(BlockPos.getY(pos))) {
				return GridScan.NOT_MEMBER;
			}
			LevelChunk chunk = chunks.get(BlockPos.getX(pos) >> 4, BlockPos.getZ(pos) >> 4);
			if (chunk == null) {
				return GridScan.INACCESSIBLE;
			}
			return GridMembership.isMember(chunk.getBlockState(cursor.set(pos))) ? GridScan.MEMBER : GridScan.NOT_MEMBER;
		}

		@Override
		public @Nullable StaticGrid owner(long pos) {
			return gridByPos.get(pos);
		}
	}

	/**
	 * Accès non chargeant aux chunks (règle R5), avec mémoire du dernier chunk lu. Un chunk caché par un test
	 * ({@link TestHooks#chunkHidden}) est vu inaccessible.
	 */
	static final class ChunkCache {
		private final ServerLevel level;
		private long lastKey = Long.MIN_VALUE;
		private @Nullable LevelChunk last;

		ChunkCache(ServerLevel level) {
			this.level = level;
		}

		@Nullable LevelChunk get(int chunkX, int chunkZ) {
			long key = ChunkPos.pack(chunkX, chunkZ);
			if (key != lastKey) {
				lastKey = key;
				last = TestHooks.chunkHidden(level.dimension(), key) ? null : level.getChunkSource().getChunkNow(chunkX, chunkZ);
			}
			return last;
		}
	}
}
