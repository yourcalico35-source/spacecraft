package com.spacecraft.logic;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import org.jspecify.annotations.Nullable;

/**
 * Index d'une grille (P9_DESIGN §4.2) : identifiant stable → bloc, nom de groupe → blocs. Construit d'un coup à partir des
 * blocs de la grille ; un identifiant en double (copie du NBT d'un bloc en créatif) garde le premier bloc trouvé, les
 * suivants sont notés dans {@link #duplicates()} (l'appelant les journalise une fois). Les membres de chaque groupe sont aussi
 * rangés par propriétaire ({@link #groupByOwner}, relecture de l'audit 6.C1 du 2026-12-05) : une action de groupe saute d'un
 * coup tous les blocs d'un propriétaire que son auteur ne peut pas commander. Logique pure, testée en JUnit avec de faux blocs.
 *
 * @param <N> bloc indexé
 */
public final class BlockIndex<N> {
	/** Membres d'un groupe qui ont le même propriétaire ({@code owner}, null : sans propriétaire), dans l'ordre de l'index. */
	public record Owned<N>(@Nullable Object owner, List<N> members) {
	}

	private record Group<N>(List<N> members, List<Owned<N>> byOwner) {
	}

	/** Clé des blocs sans propriétaire pendant la construction de l'index. */
	private static final Object NO_OWNER = new Object();

	private final Long2ObjectOpenHashMap<N> byId;
	private final Map<String, Group<N>> byGroup;
	private final LongList duplicates;

	private BlockIndex(Long2ObjectOpenHashMap<N> byId, Map<String, Group<N>> byGroup, LongList duplicates) {
		this.byId = byId;
		this.byGroup = byGroup;
		this.duplicates = duplicates;
	}

	/**
	 * Index des blocs {@code nodes} (dans l'ordre donné).
	 *
	 * @param id identifiant stable de chaque bloc (non nul ; 0 : bloc ignoré par l'index des identifiants)
	 * @param groups groupes de chaque bloc
	 */
	public static <N> BlockIndex<N> build(Collection<? extends N> nodes, ToLongFunction<? super N> id, Function<? super N, ? extends Collection<String>> groups) {
		return build(nodes, id, groups, node -> null);
	}

	/**
	 * Comme {@link #build(Collection, ToLongFunction, Function)}, les membres de chaque groupe rangés aussi par propriétaire.
	 *
	 * @param owner propriétaire de chaque bloc (null : sans propriétaire ; comparé par {@code equals})
	 */
	public static <N> BlockIndex<N> build(Collection<? extends N> nodes, ToLongFunction<? super N> id, Function<? super N, ? extends Collection<String>> groups,
			Function<? super N, ?> owner) {
		Long2ObjectOpenHashMap<N> byId = new Long2ObjectOpenHashMap<>(nodes.size());
		Map<String, List<N>> members = new LinkedHashMap<>();
		Map<String, Map<Object, List<N>>> owned = new HashMap<>();
		LongList duplicates = new LongArrayList();
		for (N node : nodes) {
			long key = id.applyAsLong(node);
			if (key != 0L) {
				N previous = byId.putIfAbsent(key, node);
				if (previous != null && previous != node) {
					duplicates.add(key);
				}
			}
			Collection<String> names = groups.apply(node);
			if (names.isEmpty()) {
				continue;
			}
			Object nodeOwner = owner.apply(node);
			Object ownerKey = nodeOwner == null ? NO_OWNER : nodeOwner;
			for (String group : names) {
				members.computeIfAbsent(group, name -> new ArrayList<>()).add(node);
				owned.computeIfAbsent(group, name -> new LinkedHashMap<>()).computeIfAbsent(ownerKey, k -> new ArrayList<>()).add(node);
			}
		}
		Map<String, Group<N>> byGroup = new LinkedHashMap<>();
		for (Map.Entry<String, List<N>> entry : members.entrySet()) {
			List<Owned<N>> byOwner = new ArrayList<>();
			for (Map.Entry<Object, List<N>> part : owned.get(entry.getKey()).entrySet()) {
				byOwner.add(new Owned<>(part.getKey() == NO_OWNER ? null : part.getKey(), Collections.unmodifiableList(part.getValue())));
			}
			byGroup.put(entry.getKey(), new Group<>(Collections.unmodifiableList(entry.getValue()), Collections.unmodifiableList(byOwner)));
		}
		return new BlockIndex<>(byId, byGroup, duplicates);
	}

	public @Nullable N get(long blockId) {
		return blockId == 0L ? null : byId.get(blockId);
	}

	/** Blocs du groupe (liste vide s'il n'existe pas). */
	public List<N> group(String name) {
		Group<N> group = byGroup.get(name);
		return group == null ? List.of() : group.members();
	}

	/** Blocs du groupe rangés par propriétaire, dans l'ordre où chaque propriétaire apparaît (liste vide s'il n'existe pas). */
	public List<Owned<N>> groupByOwner(String name) {
		Group<N> group = byGroup.get(name);
		return group == null ? List.of() : group.byOwner();
	}

	/** Noms des groupes présents, dans l'ordre de découverte. */
	public Set<String> groupNames() {
		return Collections.unmodifiableSet(byGroup.keySet());
	}

	/** Nombre de blocs indexés par identifiant. */
	public int size() {
		return byId.size();
	}

	/** Identifiants vus plus d'une fois (premier bloc gardé). */
	public LongList duplicates() {
		return duplicates;
	}
}
