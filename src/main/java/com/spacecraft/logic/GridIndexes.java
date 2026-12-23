package com.spacecraft.logic;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.grid.ShipGrid;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Index {@code block_id} → block entity et groupes de chaque grille (P9_DESIGN §4.2), reconstruit paresseusement :
 * <ul>
 *   <li>vaisseau : à chaque changement de {@code ShipBlockEntityHost#version} (block entities ajoutées, retirées,
 *       relocalisées par une scission ou une fusion) ;</li>
 *   <li>grille statique : à chaque nouvelle grille (reconstruction) ou quand une block entity la quitte ;</li>
 *   <li>quand un groupe ou le poseur d'un de ses blocs change ({@link #invalidate(SEBlockEntity)}) : seul l'index de la grille
 *       qui contient ce bloc est oublié (audit 6.B4, 2026-12-05 ; avant, un compteur global faisait refaire tous les index du
 *       serveur à chaque modification de groupe, à la portée de n'importe quel joueur).</li>
 * </ul>
 * Les membres de chaque groupe y sont aussi rangés par poseur ({@link BlockIndex#groupByOwner}). Les identifiants des blocs
 * qui n'en ont pas encore sont tirés à la construction de l'index (sauvegardés ensuite). Un
 * identifiant en double garde le premier bloc et est journalisé une fois. Thread du serveur.
 */
public final class GridIndexes {
	private record Entry(long stamp, BlockIndex<SEBlockEntity> index) {
	}

	private static final Map<BlockGrid, Entry> CACHE = new WeakHashMap<>();
	private static final LongOpenHashSet LOGGED_DUPLICATES = new LongOpenHashSet();
	/** Index reconstruits (tests, mesures). */
	public static int rebuilds;

	private GridIndexes() {
	}

	/**
	 * Un groupe ou le poseur du bloc {@code blockEntity} a changé : l'index de la grille qui le contient sera refait à sa prochaine lecture,
	 * les autres restent (audit 6.B4). Le bloc est retrouvé par son identifiant dans les index en cache (un index qui le tient
	 * en double est oublié aussi, par prudence) ; un bloc qu'aucun index ne contient n'en invalide aucun : son groupe sera lu
	 * quand l'index de sa grille sera construit.
	 */
	public static void invalidate(SEBlockEntity blockEntity) {
		long id = blockEntity.assignedBlockId();
		if (id == 0L || CACHE.isEmpty()) {
			return;
		}
		Iterator<Entry> it = CACHE.values().iterator();
		while (it.hasNext()) {
			BlockIndex<SEBlockEntity> index = it.next().index();
			if (index.get(id) == blockEntity || index.duplicates().contains(id)) {
				it.remove();
			}
		}
	}

	/**
	 * Le poseur ou un groupe de ces blocs a changé d'un coup (désassemblage, lot de groupes du terminal de grille) : l'index de
	 * chacune de leurs grilles est oublié une fois, au lieu d'un parcours des index en cache par bloc
	 * ({@link #invalidate(SEBlockEntity)}). Un bloc encore sans grille n'est dans aucun index : son poseur et ses groupes seront
	 * lus quand celui de sa grille sera construit.
	 */
	public static void invalidateGridsOf(Collection<? extends SEBlockEntity> blockEntities) {
		if (CACHE.isEmpty()) {
			return;
		}
		Set<BlockGrid> grids = Collections.newSetFromMap(new IdentityHashMap<>());
		for (SEBlockEntity blockEntity : blockEntities) {
			GridContext context = blockEntity.gridContext();
			if (context != null) {
				grids.add(context.grid());
			}
		}
		for (BlockGrid grid : grids) {
			CACHE.remove(grid);
		}
	}

	/** Index de la grille (refait si elle a changé). */
	public static BlockIndex<SEBlockEntity> of(BlockGrid grid) {
		long stamp = stamp(grid);
		Entry entry = CACHE.get(grid);
		if (entry != null && entry.stamp() == stamp) {
			return entry.index();
		}
		List<SEBlockEntity> live = new ArrayList<>(grid.blockEntities().size());
		for (SEBlockEntity blockEntity : grid.blockEntities()) {
			if (!blockEntity.isRemoved()) {
				live.add(blockEntity);
			}
		}
		BlockIndex<SEBlockEntity> index = BlockIndex.build(live, SEBlockEntity::blockId, SEBlockEntity::groups, SEBlockEntity::placer);
		for (LongIterator it = index.duplicates().iterator(); it.hasNext(); ) {
			long duplicate = it.nextLong();
			if (LOGGED_DUPLICATES.add(duplicate)) {
				SEBlockEntity kept = index.get(duplicate);
				SpaceCraft.LOGGER.warn("Identifiant de bloc {} en double dans la grille {} (copie de NBT ?) : seul le bloc en {} est adressable "
					+ "(signalé une seule fois)", Long.toHexString(duplicate), grid.id(), kept == null ? "?" : kept.gridPos().toShortString());
			}
		}
		CACHE.put(grid, new Entry(stamp, index));
		rebuilds++;
		return index;
	}

	/**
	 * Empreinte de l'ensemble des block entities de la grille (version de l'hôte à bord, nombre dans le monde) : elle change quand une
	 * block entity est ajoutée, retirée ou relocalisée (une grille statique changée est une nouvelle grille). Publique pour les autres
	 * caches par grille (lot 6B : caméras de {@code CameraDirectory}).
	 */
	public static long stamp(BlockGrid grid) {
		if (grid instanceof ShipGrid shipGrid) {
			ShipBlockEntityHost host = shipGrid.ship().blockEntityHost();
			return host == null ? -1L : ((long) host.version() << 32) | (grid.blockEntities().size() & 0xFFFFFFFFL);
		}
		return grid.blockEntities().size();
	}

	/** Oublie tout (arrêt du serveur). */
	public static void clear() {
		CACHE.clear();
		LOGGED_DUPLICATES.clear();
	}
}
