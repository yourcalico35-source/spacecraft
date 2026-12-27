package com.spacecraft.grid.staticgrid;

import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.limit.BaseReconciler;
import com.spacecraft.ship.limit.BaseRegistry;
import com.spacecraft.ship.limit.ShipLimitCache;
import com.spacecraft.ship.limit.ShipLimitRules;
import com.spacecraft.ship.limit.ShipLimitSettings;
import com.spacecraft.ship.limit.SingleBlockGrids;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

/**
 * Liaison entre le gestionnaire des grilles statiques d'un niveau et le registre des bases de la limite de vaisseaux et de bases
 * ({@link BaseRegistry}, {@link BaseReconciler}). À la fin de chaque passage du gestionnaire, les grilles qu'il vient de
 * construire (et celles dont un poseur a changé) sont observées : aucun parcours de plus. Rien n'est fait ni écrit tant qu'aucune
 * limite n'est en usage ({@link #ensureActive}) ; le suivi démarré, il continue (drapeau persistant du registre). Fil du serveur.
 */
public final class StaticGridBases {
	private final StaticGridManager manager;
	/** Suivi actif pour ce passage (évalué au début de chaque passage). */
	private boolean tracking;
	/** Chunks des grilles dissoutes et chunks redevenus accessibles : leurs bases sont vérifiées à la fin du passage. */
	private final LongOpenHashSet touched = new LongOpenHashSet();
	/** Grilles dont un poseur a changé : nouveau décompte du propriétaire majoritaire. */
	private final Set<StaticGrid> reobserve = new ReferenceLinkedOpenHashSet<>();
	/** Toutes les grilles sont à observer (démarrage du suivi). */
	private boolean fullObservation;
	/** Bases dont l'ancre porte un bloc fonctionnel sans grille → tick où elle a été vue ainsi (délai de grâce). */
	private final Long2LongOpenHashMap orphanSince = new Long2LongOpenHashMap();

	StaticGridBases(StaticGridManager manager) {
		this.manager = manager;
	}

	/**
	 * Le suivi des bases est-il démarré ? Sinon, il démarre si une limite est en usage (réglage du serveur au-dessus de 0, ou un
	 * joueur noté avec une méta au-dessus de 0) : toutes les grilles existantes sont alors observées au prochain passage.
	 */
	public static boolean ensureActive(MinecraftServer server) {
		BaseRegistry registry = BaseRegistry.get(server);
		// Lue sans être créée : par défaut, aucun fichier ni aucune table à sauvegarder.
		ShipLimitCache cache = ShipLimitCache.existing(server);
		if (registry.active()) {
			// Suivi déjà démarré (relu avec le monde) : une valeur notée pendant qu'aucune limite n'était en usage s'écrit dès
			// qu'une limite le redevient (revue 3, n3).
			if (cache != null) {
				cache.limitsNowInUse();
			}
			return true;
		}
		if (!ShipLimitRules.limitsInUse(ShipLimitSettings.DEFAULT_LIMIT.get(), cache == null ? 0 : cache.rankLimited())) {
			return false;
		}
		registry.activate();
		if (cache != null) {
			cache.limitsNowInUse();
		}
		SpaceCraft.LOGGER.info("Limite de vaisseaux en usage : suivi des bases démarré ; les bases existantes comptent à mesure que leurs "
			+ "chunks se chargent");
		for (StaticGridManager manager : StaticGridManager.managers()) {
			if (manager.level().getServer() == server) {
				manager.bases().fullObservation = true;
				manager.requestFlush();
			}
		}
		return true;
	}

	/** Met le registre à jour de tous les niveaux (passage de chaque gestionnaire ; sans effet si rien n'a changé). */
	public static void refresh(MinecraftServer server) {
		if (!ensureActive(server)) {
			return;
		}
		for (StaticGridManager manager : StaticGridManager.managers()) {
			if (manager.level().getServer() == server) {
				manager.flush();
			}
		}
	}

	/**
	 * La base {@code id} de {@code dimension} vient d'être oubliée du registre ({@code ShipLimits#forgetBase}) : ses grilles
	 * chargées sont revues au prochain passage (une base encore réelle est retrouvée, sous un nouvel identifiant).
	 */
	public static void forgotten(MinecraftServer server, ResourceKey<Level> dimension, long id) {
		for (StaticGridManager manager : StaticGridManager.managers()) {
			if (manager.level().getServer() != server || manager.level().dimension() != dimension) {
				continue;
			}
			for (StaticGrid grid : manager.liveGrids()) {
				if (grid.baseId() == id) {
					grid.baseId(0L);
					manager.bases().reobserve(grid);
					manager.requestFlush();
				}
			}
		}
	}

	/** Propriétaire de la base qui contient cette position (après un passage), ou vide (aucune base, aucun propriétaire, pas de suivi). */
	public static Optional<UUID> ownerOfBaseAt(ServerLevel level, BlockPos pos) {
		BaseRegistry.Base base = baseAt(level, pos);
		return base == null ? Optional.empty() : base.owner();
	}

	/** Joueur à qui revient un bloc posé dans le monde, et son nom enregistré à la pose (null : inconnu). */
	public record Builder(UUID id, @Nullable String name) {
	}

	/**
	 * À qui revient le bloc du mod posé en {@code pos} (toute case d'un bloc à plusieurs cases) : à son poseur s'il en garde un, sinon
	 * (armure, fenêtre, convoyeur) à tous ceux qui ont posé un bloc fonctionnel de sa grille, quel que soit leur nombre de blocs : le
	 * décompte de la limite de vaisseaux ({@link ShipLimitRules#majorityOwner}) laisserait un joueur prendre la base d'un autre en y posant
	 * plus de blocs que lui. Vide : aucun poseur. Lu dans la grille elle-même : marche sans limite en usage et ne démarre pas le suivi des
	 * bases. Grille vue en partie (chunks non chargés) : d'après ce qui est chargé.
	 */
	public static List<Builder> buildersOf(ServerLevel level, BlockPos pos) {
		StaticGridManager manager = StaticGridManager.existing(level);
		StaticGrid grid = manager == null ? null : manager.gridAt(pos);
		if (grid == null) {
			return List.of();
		}
		GridContext context = grid.context();
		if (context.getBlockEntity(MultiCellBlock.owner(context, pos)) instanceof SEBlockEntity blockEntity && blockEntity.placer() != null) {
			return List.of(new Builder(blockEntity.placer(), blockEntity.placerName()));
		}
		return grid.builders(level.getGameTime());
	}

	/** Joueurs qui ont posé un bloc fonctionnel de {@code grid}, chacun une fois ({@link StaticGrid#builders}). */
	static List<Builder> builders(StaticGrid grid) {
		Map<UUID, Builder> builders = new LinkedHashMap<>();
		for (SEBlockEntity blockEntity : grid.blockEntities()) {
			UUID placer = blockEntity.placer();
			if (placer != null) {
				Builder known = builders.get(placer);
				if (known == null || known.name() == null) {
					builders.put(placer, new Builder(placer, blockEntity.placerName()));
				}
			}
		}
		return List.copyOf(builders.values());
	}

	/**
	 * Grille du monde d'une base, vue pour la supprimer ({@code ship.limit.GridDeletion}) : ses cases ({@link BlockPos#asLong}, armure
	 * comprise) et ses blocs fonctionnels, copiés ; {@code frontier}, les chunks non chargés où elle continue peut-être ;
	 * {@code truncated}, coupée par le plafond de taille ; {@code settled}, à jour (aucune reconstruction en attente).
	 */
	public record Site(LongOpenHashSet members, List<SEBlockEntity> blockEntities, LongOpenHashSet frontier, boolean truncated,
		boolean settled) {
	}

	/** Grille du monde qui contient {@code pos} (après un passage), ou {@code null}. Ne charge rien. */
	public static @Nullable Site siteAt(ServerLevel level, BlockPos pos) {
		StaticGridManager manager = StaticGridManager.existing(level);
		StaticGrid grid = manager == null ? null : manager.gridAt(pos);
		return grid == null ? null : new Site(new LongOpenHashSet(grid.members()), List.copyOf(grid.blockEntities()),
			new LongOpenHashSet(grid.frontierChunks()), grid.truncated() || grid.partOfTruncated(),
			!manager.isDirty(grid) && !manager.awaitsRebuild(grid));
	}

	/** Base qui contient cette position (après un passage), ou {@code null} (aucune base, pas de suivi). */
	public static BaseRegistry.@Nullable Base baseAt(ServerLevel level, BlockPos pos) {
		if (!ensureActive(level.getServer())) {
			return null;
		}
		StaticGridManager manager = StaticGridManager.existing(level);
		StaticGrid grid = manager == null ? null : manager.gridAt(pos);
		return grid == null || grid.baseId() == 0L ? null : BaseRegistry.get(level.getServer()).get(grid.baseId());
	}

	/**
	 * Le bloc {@code state} posé en {@code pos} (toutes ses cases) par {@code placer} donnerait-il un deuxième bloc à une base d'un
	 * seul bloc qui, alors, compterait pour lui ? Vrai seulement si c'est certain : toutes les bases qu'il touche n'ont qu'un bloc et
	 * leur réunion, ce bloc compris, lui reviendrait ({@link BaseReconciler#majority}). Toucher une base qui compte déjà, la base d'un
	 * autre joueur, un chunk inaccessible ou un bloc encore sans grille rend faux. Contrôle de la limite à la pose
	 * ({@code ShipLimits#baseRefusal}), pour un joueur limité seulement.
	 */
	public static boolean growsSingleBase(ServerLevel level, BlockPos pos, BlockState state, UUID placer) {
		if (!GridMembership.isMember(state)) {
			return false;
		}
		MultiCellBlock.Cell main = MultiCellBlock.main(pos, state);
		LongOpenHashSet cells = new LongOpenHashSet();
		cells.add(pos.asLong());
		if (main != null) {
			cells.add(main.pos().asLong());
			for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(main.state(), main.pos())) {
				cells.add(cell.pos().asLong());
			}
		}
		return growsSingleBase(level, cells, SEEntityBlock.isFunctional(main == null ? state : main.state()) ? 1 : 0, placer);
	}

	/**
	 * Comme {@link #growsSingleBase(ServerLevel, BlockPos, BlockState, UUID)} pour des blocs membres posés ensemble en {@code cells}
	 * (positions {@link BlockPos#asLong} ; désassemblage d'un vaisseau), dont {@code functional} blocs fonctionnels au nom de
	 * {@code placer}.
	 */
	public static boolean growsSingleBase(ServerLevel level, LongOpenHashSet cells, int functional, UUID placer) {
		StaticGridManager manager = StaticGridManager.existing(level);
		if (manager == null || !ensureActive(level.getServer())) {
			return false;
		}
		LongOpenHashSet around = new LongOpenHashSet();
		for (long cell : cells) {
			for (Direction direction : Direction.values()) {
				long next = BlockPos.offset(cell, direction);
				if (cells.contains(next) || level.isOutsideBuildHeight(BlockPos.getY(next))) {
					continue;
				}
				StaticGrid grid = manager.indexedGrid(next);
				if (grid != null && grid.size() > SingleBlockGrids.MAX_CELLS) {
					// Cas courant, sans passage des grilles : on agrandit une vraie base.
					return false;
				}
				around.add(next);
			}
		}
		manager.flush();
		StaticGridManager.ChunkCache chunks = new StaticGridManager.ChunkCache(level);
		Set<StaticGrid> touched = new ReferenceLinkedOpenHashSet<>();
		for (long next : around) {
			if (chunks.get(BlockPos.getX(next) >> 4, BlockPos.getZ(next) >> 4) == null || manager.awaitsGrid(next)) {
				return false;
			}
			StaticGrid grid = manager.indexedGrid(next);
			if (grid != null) {
				touched.add(grid);
			}
		}
		BaseRegistry registry = BaseRegistry.get(level.getServer());
		List<BaseRegistry.Base> bases = new ArrayList<>(touched.size());
		Map<UUID, Integer> placers = new HashMap<>();
		for (StaticGrid grid : touched) {
			BaseRegistry.Base base = registry.get(grid.baseId());
			if (base == null || !base.single()) {
				return false;
			}
			bases.add(base);
			countPlacers(grid, placers);
		}
		if (bases.isEmpty()) {
			return false;
		}
		if (functional > 0) {
			placers.merge(placer, functional, Integer::sum);
		}
		bases.sort(Comparator.comparingLong(BaseRegistry.Base::id));
		return BaseReconciler.majority(placers, bases.stream().map(BaseRegistry.Base::owner).toList()).filter(placer::equals).isPresent();
	}

	/**
	 * La base d'articulation posée en {@code pos} vient de recevoir ou de perdre sa tête : une base réduite à ce bloc compte avec une
	 * tête, plus sans ({@link SingleBlockGrids}). Sans effet si les bases ne sont pas suivies.
	 */
	public static void headChanged(ServerLevel level, BlockPos pos) {
		StaticGridManager manager = StaticGridManager.existing(level);
		StaticGrid grid = manager == null || !manager.bases().tracking ? null : manager.indexedGrid(pos.asLong());
		if (grid == null) {
			return;
		}
		if (carriesHead(grid)) {
			manager.bases().grown(grid);
		} else {
			manager.bases().resized(grid);
			manager.requestFlush();
		}
	}

	/** Un des blocs de cette grille est-il une base d'articulation avec sa tête ? Lu pour une grille d'un seul bloc fonctionnel. */
	private static boolean carriesHead(StaticGrid grid) {
		for (SEBlockEntity blockEntity : grid.blockEntities()) {
			if (blockEntity instanceof JointBaseBlockEntity base && base.hasHead()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * La grille en {@code pos} n'a-t-elle à coup sûr qu'un bloc, sans compter ce que porte sa tête d'articulation (après un passage) ?
	 * Faux pour une grille vue en partie ou en attente de reconstruction : un bloc de plus peut y attendre.
	 */
	public static boolean isOneBlock(ServerLevel level, BlockPos pos) {
		StaticGridManager manager = StaticGridManager.existing(level);
		StaticGrid grid = manager == null ? null : manager.gridAt(pos);
		if (grid == null) {
			return false;
		}
		View view = manager.bases().new View(new StaticGridManager.ChunkCache(level));
		return view.complete(grid) && view.oneBlock(grid);
	}

	boolean tracking() {
		return tracking;
	}

	void beginFlush() {
		tracking = ensureActive(manager.level().getServer());
	}

	void dissolved(StaticGrid grid) {
		if (tracking) {
			touched.addAll(grid.chunks());
			reobserve.remove(grid);
		}
	}

	/** Vrai si un passage est à faire pour revoir les bases de ce chunk. */
	boolean chunkAccessible(long chunk) {
		if (!tracking) {
			return false;
		}
		touched.add(chunk);
		return true;
	}

	/**
	 * Des blocs sans BE viennent de rejoindre ou de quitter {@code grid} sans la reconstruire : sa base est revue à la fin du passage
	 * si elle a pu passer d'un seul bloc à plusieurs, ou l'inverse ({@link SingleBlockGrids}).
	 */
	void resized(StaticGrid grid) {
		if (tracking && grid.blockEntities().size() == 1 && grid.size() <= SingleBlockGrids.MAX_CELLS + 1) {
			reobserve.add(grid);
		}
	}

	/** Un bloc de plus attend que {@code grid} soit refaite (bloc fonctionnel, convoyeur) : sa base compte déjà. */
	void grown(StaticGrid grid) {
		if (tracking && grid.baseId() != 0L) {
			BaseRegistry.get(manager.level().getServer()).grown(grid.baseId());
		}
	}

	void reobserve(StaticGrid grid) {
		reobserve.add(grid);
	}

	/** Plus petite échéance de grâce, ou {@link Long#MAX_VALUE}. */
	long nextCheckTick() {
		return tracking ? BaseReconciler.nextCheckTick(orphanSince) : Long.MAX_VALUE;
	}

	/** Fin d'un passage : observe les grilles construites (et à revoir), puis rapproche le registre. */
	void afterFlush(List<StaticGrid> built) {
		if (!tracking) {
			return;
		}
		Set<StaticGrid> observed = new ReferenceLinkedOpenHashSet<>();
		if (fullObservation) {
			fullObservation = false;
			observed.addAll(manager.liveGrids());
		}
		for (StaticGrid grid : built) {
			if (manager.isLive(grid)) {
				observed.add(grid);
			}
		}
		for (StaticGrid grid : reobserve) {
			if (manager.isLive(grid)) {
				observed.add(grid);
			}
		}
		reobserve.clear();
		if (observed.isEmpty() && touched.isEmpty() && orphanSince.isEmpty()) {
			return;
		}
		ServerLevel level = manager.level();
		StaticGridManager.ChunkCache chunkCache = new StaticGridManager.ChunkCache(level);
		View view = new View(chunkCache);
		List<BaseReconciler.Observation> observations = new ArrayList<>(observed.size());
		for (StaticGrid grid : observed) {
			observations.add(observe(grid, view));
		}
		BaseReconciler.reconcile(BaseRegistry.get(level.getServer()), level.dimension(), view, observations, touched, orphanSince,
			(grid, id) -> ((StaticGrid) grid).baseId(id));
		touched.clear();
		for (StaticGrid grid : observed) {
			grid.forgetTouchedTruncated();
		}
	}

	private BaseReconciler.Observation observe(StaticGrid grid, View view) {
		LongArrayList functional = new LongArrayList(grid.blockEntities().size());
		Map<UUID, Integer> placers = new HashMap<>();
		for (SEBlockEntity blockEntity : grid.blockEntities()) {
			functional.add(blockEntity.gridPos().asLong());
		}
		countPlacers(grid, placers);
		List<Object> linked = new ArrayList<>(grid.touchedTruncated());
		return new BaseReconciler.Observation(grid, view.complete(grid), LongSets.unmodifiable(new LongOpenHashSet(grid.chunks())),
			LongSets.unmodifiable(new LongOpenHashSet(grid.frontierChunks())), functional, placers, linked,
			view.single(grid));
	}

	/** Ajoute à {@code placers} les blocs fonctionnels de la grille, par poseur. */
	private static void countPlacers(StaticGrid grid, Map<UUID, Integer> placers) {
		for (SEBlockEntity blockEntity : grid.blockEntities()) {
			UUID placer = blockEntity.placer();
			if (placer != null) {
				placers.merge(placer, 1, Integer::sum);
			}
		}
	}

	/** Le monde vu par le rapprochement : index des grilles du gestionnaire, chunks sans chargement. */
	private final class View implements BaseReconciler.View {
		private final StaticGridManager.ChunkCache chunks;
		private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

		View(StaticGridManager.ChunkCache chunks) {
			this.chunks = chunks;
		}

		/** Ce qu'on voit de la grille ne fait-il qu'un bloc, sans tête d'articulation à porter ? */
		boolean single(StaticGrid grid) {
			return oneBlock(grid) && !carriesHead(grid);
		}

		/** Ce qu'on voit de la grille ne fait-il qu'un bloc (fonctionnel, de plusieurs cases ou non) ? */
		boolean oneBlock(StaticGrid grid) {
			if (grid.blockEntities().size() != 1 || grid.size() > SingleBlockGrids.MAX_CELLS) {
				return false;
			}
			SingleBlockGrids.Cells cells = new SingleBlockGrids.Cells();
			for (long member : grid.members()) {
				LevelChunk chunk = this.chunks.get(BlockPos.getX(member) >> 4, BlockPos.getZ(member) >> 4);
				if (chunk == null) {
					return false;
				}
				BlockPos pos = BlockPos.of(member);
				cells.add(pos, chunk.getBlockState(pos));
			}
			return grid.size() <= 1 || cells.single();
		}

		@Override
		public @Nullable Object gridAt(BlockPos pos) {
			return manager.indexedGrid(pos.asLong());
		}

		@Override
		public boolean complete(Object grid) {
			StaticGrid staticGrid = (StaticGrid) grid;
			return !staticGrid.truncated() && staticGrid.frontierChunks().isEmpty() && !staticGrid.partOfTruncated()
				&& !manager.isDirty(staticGrid);
		}

		@Override
		public long baseOf(Object grid) {
			return ((StaticGrid) grid).baseId();
		}

		@Override
		public boolean accessible(long chunk) {
			return chunks.get(BaseReconciler.chunkX(chunk), BaseReconciler.chunkZ(chunk)) != null;
		}

		@Override
		public boolean awaitsGrid(BlockPos pos) {
			return manager.awaitsGrid(pos.asLong());
		}

		@Override
		public boolean mayHoldFunctional(BlockPos pos) {
			LevelChunk chunk = chunks.get(pos.getX() >> 4, pos.getZ() >> 4);
			return chunk != null && SEEntityBlock.isFunctional(chunk.getBlockState(cursor.set(pos)));
		}

		@Override
		public long tick() {
			return manager.ticks();
		}
	}
}
