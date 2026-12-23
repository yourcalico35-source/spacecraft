package com.spacecraft.ship.limit;

import com.spacecraft.grid.staticgrid.StaticGridManager;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Tenue du registre des bases ({@link BaseRegistry}) d'après les grilles statiques qu'un passage du gestionnaire vient de
 * construire ou de revoir (logique pure, sans niveau : le monde n'est vu qu'à travers une {@link View}). Une base est retrouvée
 * par son ancre (un de ses blocs fonctionnels) et son emprise (ses chunks) : les identifiants des grilles changent à chaque
 * reconstruction, ceux des bases restent. En cas de doute (chunk inaccessible, grille partielle), on compte moins plutôt que
 * plus : on rattache, on garde, on ne crée pas ; tout écart se corrige à la prochaine observation complète.
 *
 * <p>Ordre : les observations complètes, puis les partielles, puis la vérification des bases dont un chunk a changé (grille
 * dissoute, chunk redevenu accessible) ou qui attendent leur délai de grâce.
 */
public final class BaseReconciler {
	/**
	 * Délai de grâce d'une base dont l'ancre porte un bloc fonctionnel sans grille ni block entity suivie (chargement en cours)
	 * avant son retrait. Il ne court pas tant que la block entity de l'ancre attend sa grille ({@link View#awaitsGrid} : file du
	 * budget des reconstructions en multijoueur, revue 3, m11) : la base n'est jamais retirée puis recréée pour un retard.
	 */
	public static final long GRACE_TICKS = 2L * StaticGridManager.REBUILD_COOLDOWN;

	private BaseReconciler() {
	}

	/** Le monde vu par le rapprochement (le gestionnaire des grilles statiques ; une table dans les tests). */
	public interface View {
		/** Grille vivante qui indexe la position (jeton opaque), ou {@code null}. */
		@Nullable Object gridAt(BlockPos pos);

		/** Grille vue en entier : ni frontière, ni troncature, ni morceau d'une grille tronquée, ni à refaire. */
		boolean complete(Object grid);

		/** Base à laquelle la grille est rattachée (au moment de la demande, observations du passage comprises), ou 0. */
		long baseOf(Object grid);

		/** Chunk lisible ({@link ChunkPos#pack}) ; jamais chargé pour la cause. */
		boolean accessible(long chunk);

		/** Le bloc posé là est-il un bloc fonctionnel (sa block entity peut ne pas être encore suivie) ? Chunk accessible. */
		boolean mayHoldFunctional(BlockPos pos);

		/**
		 * La block entity de cette position est-elle suivie, sans grille encore (semence en attente, bloquée par une grille à
		 * refaire, reconstruction remise faute de budget) ? Elle aura une grille : sa base n'est pas retirée en attendant.
		 */
		boolean awaitsGrid(BlockPos pos);

		long tick();
	}

	/**
	 * Une grille observée : {@code complete} ({@link View#complete}) ; {@code chunks}, ses chunks ; {@code frontier}, les chunks
	 * inaccessibles qui la bordent ; {@code functional}, les positions ({@link BlockPos#asLong}) de ses blocs fonctionnels ;
	 * {@code placers}, ses blocs fonctionnels par poseur ; {@code linked}, les morceaux tronqués qu'elle touche (même base, coupée
	 * par le plafond des grilles), dont la base est lue au moment du rapprochement ({@link View#baseOf} : un morceau construit dans
	 * le même passage n'a sa base qu'une fois observé) ; {@code single}, ce qu'on en voit ne fait qu'un bloc, sans tête
	 * d'articulation ({@link SingleBlockGrids}).
	 */
	public record Observation(Object grid, boolean complete, LongSet chunks, LongSet frontier, LongList functional,
		Map<UUID, Integer> placers, List<Object> linked, boolean single) {
		public Observation {
			linked = List.copyOf(linked);
		}
	}

	/**
	 * Rapproche le registre des observations d'un passage, puis vérifie les bases de {@code touchedChunks} et celles qui
	 * attendent dans {@code orphanSince} (base → tick où son ancre a été vue sans grille). {@code assign} reçoit chaque grille
	 * observée et l'identifiant de sa base.
	 */
	public static void reconcile(BaseRegistry registry, ResourceKey<Level> dimension, View view, List<Observation> observations,
		LongSet touchedChunks, Long2LongMap orphanSince, BiConsumer<Object, Long> assign) {
		LongOpenHashSet seen = new LongOpenHashSet();
		for (Observation observation : observations) {
			if (observation.complete() && !observation.functional().isEmpty()) {
				complete(registry, dimension, view, observation, orphanSince, assign, seen);
			}
		}
		for (Observation observation : observations) {
			if (!observation.complete() && !observation.functional().isEmpty()) {
				partial(registry, dimension, view, observation, orphanSince, assign, seen);
			}
		}
		verify(registry, dimension, view, touchedChunks, orphanSince, seen);
	}

	// --- Observation complète ---------------------------------------------------------------------------------------

	private static void complete(BaseRegistry registry, ResourceKey<Level> dimension, View view, Observation observation,
		Long2LongMap orphanSince, BiConsumer<Object, Long> assign, LongOpenHashSet seen) {
		long[] candidates = sorted(registry.idsIn(dimension, observation.chunks()));
		LongArrayList matched = new LongArrayList();
		for (long id : candidates) {
			BaseRegistry.Base base = registry.get(id);
			if (base != null && (view.gridAt(base.anchor()) == observation.grid() || dead(view, base))) {
				matched.add(id);
			}
		}
		long id;
		if (matched.isEmpty()) {
			id = registry.create(dimension, BlockPos.of(min(observation.functional())), observation.chunks(),
				ShipLimitRules.majorityOwner(observation.placers(), Optional.empty()), observation.functional().size(), observation.single());
		} else {
			id = matched.getLong(0);
			BaseRegistry.Base base = registry.get(id);
			// Propriétaire précédent : celui de la base gardée, puis ceux des bases fusionnées, par identifiant croissant.
			List<Optional<UUID>> previous = new ArrayList<>(matched.size());
			for (int i = 0; i < matched.size(); i++) {
				previous.add(registry.get(matched.getLong(i)).owner());
				if (i > 0) {
					registry.remove(matched.getLong(i));
					orphanSince.remove(matched.getLong(i));
				}
			}
			registry.put(new BaseRegistry.Base(id, dimension, keepOrMin(base.anchor(), observation.functional()), observation.chunks(),
				majority(observation.placers(), previous), observation.functional().size(), observation.single()));
		}
		orphanSince.remove(id);
		seen.add(id);
		assign.accept(observation.grid(), id);
	}

	/**
	 * Propriétaire majoritaire d'une base réunie : à égalité, le premier de {@code previous} (anciens propriétaires) ex æquo la
	 * garde.
	 */
	public static Optional<UUID> majority(Map<UUID, Integer> placers, List<Optional<UUID>> previous) {
		for (Optional<UUID> candidate : previous) {
			if (candidate.isPresent() && ShipLimitRules.majorityOwner(placers, candidate).equals(candidate)) {
				return candidate;
			}
		}
		return ShipLimitRules.majorityOwner(placers, Optional.empty());
	}

	// --- Observation partielle --------------------------------------------------------------------------------------

	private static void partial(BaseRegistry registry, ResourceKey<Level> dimension, View view, Observation observation,
		Long2LongMap orphanSince, BiConsumer<Object, Long> assign, LongOpenHashSet seen) {
		LongOpenHashSet around = new LongOpenHashSet(observation.chunks());
		around.addAll(observation.frontier());
		long[] candidates = sorted(registry.idsIn(dimension, around));
		LongOpenHashSet strong = new LongOpenHashSet();
		for (long id : candidates) {
			BaseRegistry.Base base = registry.get(id);
			if (base != null && view.gridAt(base.anchor()) == observation.grid()) {
				strong.add(id);
			}
		}
		for (Object piece : observation.linked()) {
			long id = view.baseOf(piece);
			if (id != 0L && registry.get(id) != null) {
				strong.add(id);
			}
		}
		long id;
		if (!strong.isEmpty()) {
			id = strongLink(registry, dimension, view, observation, sorted(strong), orphanSince);
		} else {
			id = 0L;
			for (long candidate : candidates) {
				BaseRegistry.Base base = registry.get(candidate);
				if (base != null && !inCompleteGrid(view, base)) {
					id = candidate;
					break;
				}
			}
			if (id != 0L) {
				// Lien faible : la même base, sans doute ; on étend l'emprise, sans rien fusionner ni changer de propriétaire.
				BaseRegistry.Base base = registry.get(id);
				BlockPos anchor = dead(view, base) ? BlockPos.of(min(observation.functional())) : base.anchor();
				registry.put(base.withAnchor(anchor).withChunks(union(base.chunks(), observation.chunks()))
					.withSingle(base.single() && observation.single()));
			} else {
				// Vue en partie seulement : elle compte jusqu'à ce qu'on sache qu'elle n'a qu'un bloc.
				id = registry.create(dimension, BlockPos.of(min(observation.functional())), observation.chunks(),
					ShipLimitRules.majorityOwner(observation.placers(), Optional.empty()), observation.functional().size(), false);
			}
		}
		orphanSince.remove(id);
		seen.add(id);
		assign.accept(observation.grid(), id);
	}

	/**
	 * Liens forts (ancre dans la grille, ou morceau tronqué touché) : la plus ancienne base garde les autres (blocs fonctionnels
	 * additionnés, propriétaire de la plus grande), l'emprise s'étend ; propriétaire et blocs fonctionnels suivent l'observation
	 * seulement si elle en voit au moins autant qu'avant. Une base d'un seul bloc le reste tant qu'on n'en voit pas d'autre.
	 */
	private static long strongLink(BaseRegistry registry, ResourceKey<Level> dimension, View view, Observation observation, long[] strong,
		Long2LongMap orphanSince) {
		long id = strong[0];
		BaseRegistry.Base kept = registry.get(id);
		LongOpenHashSet chunks = new LongOpenHashSet(kept.chunks());
		int functional = kept.functional();
		Optional<UUID> owner = kept.owner();
		int largest = kept.functional();
		for (int i = 1; i < strong.length; i++) {
			BaseRegistry.Base merged = registry.remove(strong[i]);
			orphanSince.remove(strong[i]);
			chunks.addAll(merged.chunks());
			functional += merged.functional();
			if (merged.functional() > largest) {
				largest = merged.functional();
				owner = merged.owner();
			}
		}
		chunks.addAll(observation.chunks());
		BlockPos anchor = kept.anchor();
		if (dead(view, kept) || (view.gridAt(anchor) == observation.grid() && !observation.functional().contains(anchor.asLong()))) {
			anchor = BlockPos.of(min(observation.functional()));
		}
		if (observation.functional().size() >= functional) {
			owner = ShipLimitRules.majorityOwner(observation.placers(), owner);
			functional = observation.functional().size();
		}
		boolean single = strong.length == 1 && kept.single() && observation.single();
		registry.put(new BaseRegistry.Base(id, dimension, anchor, chunks, owner, functional, single));
		return id;
	}

	// --- Vérification -----------------------------------------------------------------------------------------------

	private static void verify(BaseRegistry registry, ResourceKey<Level> dimension, View view, LongSet touchedChunks, Long2LongMap orphanSince,
		LongOpenHashSet seen) {
		LongOpenHashSet check = new LongOpenHashSet(registry.idsIn(dimension, touchedChunks));
		check.addAll(orphanSince.keySet());
		long now = view.tick();
		for (long id : sorted(check)) {
			if (seen.contains(id)) {
				continue;
			}
			BaseRegistry.Base base = registry.get(id);
			if (base == null || !orphan(view, base)) {
				orphanSince.remove(id);
				continue;
			}
			if (anyInaccessible(view, base.chunks())) {
				// Son reste est peut-être déchargé : revue quand ce chunk redeviendra accessible.
				orphanSince.remove(id);
				continue;
			}
			if (!view.mayHoldFunctional(base.anchor())) {
				// Le bloc est parti (cassé, assemblé) : la base n'existe plus.
				registry.remove(id);
				orphanSince.remove(id);
				continue;
			}
			if (view.awaitsGrid(base.anchor())) {
				// Sa block entity attend sa grille (reconstruction remise faute de budget) : gardée, la grâce repart de maintenant.
				orphanSince.put(id, now);
				continue;
			}
			// Bloc fonctionnel là, sans grille : sa block entity n'est pas encore suivie (chargement en cours).
			long since = orphanSince.containsKey(id) ? orphanSince.get(id) : now;
			if (now - since >= GRACE_TICKS) {
				registry.remove(id);
				orphanSince.remove(id);
			} else {
				orphanSince.put(id, since);
			}
		}
	}

	/** Plus petite échéance de grâce ({@code orphanSince}), ou {@link Long#MAX_VALUE}. */
	public static long nextCheckTick(Long2LongMap orphanSince) {
		long next = Long.MAX_VALUE;
		for (long since : orphanSince.values()) {
			next = Math.min(next, since + GRACE_TICKS);
		}
		return next;
	}

	// --- Définitions ------------------------------------------------------------------------------------------------

	/** Ancre lisible et sans grille. */
	static boolean orphan(View view, BaseRegistry.Base base) {
		return view.accessible(chunkOf(base.anchor())) && view.gridAt(base.anchor()) == null;
	}

	/** Ancre orpheline dont le bloc fonctionnel est parti : la base qu'elle désignait n'existe plus là. */
	private static boolean dead(View view, BaseRegistry.Base base) {
		return orphan(view, base) && !view.mayHoldFunctional(base.anchor());
	}

	/** L'ancre est-elle dans une grille vivante vue en entier (elle n'a alors rien à voir avec une grille partielle voisine) ? */
	private static boolean inCompleteGrid(View view, BaseRegistry.Base base) {
		if (!view.accessible(chunkOf(base.anchor()))) {
			return false;
		}
		Object grid = view.gridAt(base.anchor());
		return grid != null && view.complete(grid);
	}

	private static boolean anyInaccessible(View view, LongSet chunks) {
		LongIterator iterator = chunks.iterator();
		while (iterator.hasNext()) {
			if (!view.accessible(iterator.nextLong())) {
				return true;
			}
		}
		return false;
	}

	/** L'ancre si elle porte encore un bloc fonctionnel de la grille, sinon la plus petite position (règle déterministe). */
	static BlockPos keepOrMin(BlockPos anchor, LongList functional) {
		return functional.contains(anchor.asLong()) ? anchor : BlockPos.of(min(functional));
	}

	private static long min(LongList values) {
		long min = Long.MAX_VALUE;
		for (int i = 0; i < values.size(); i++) {
			min = Math.min(min, values.getLong(i));
		}
		return min;
	}

	private static long[] sorted(LongSet ids) {
		long[] array = ids.toLongArray();
		Arrays.sort(array);
		return array;
	}

	private static LongSet union(LongSet a, LongSet b) {
		if (b.isEmpty()) {
			return a;
		}
		LongOpenHashSet union = new LongOpenHashSet(a);
		union.addAll(b);
		return LongSets.unmodifiable(union);
	}

	static long chunkOf(BlockPos pos) {
		return ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4);
	}

	/** Coordonnées d'un chunk empaqueté ({@link ChunkPos#pack}). */
	public static int chunkX(long chunk) {
		return ChunkPos.getX(chunk);
	}

	public static int chunkZ(long chunk) {
		return ChunkPos.getZ(chunk);
	}
}
