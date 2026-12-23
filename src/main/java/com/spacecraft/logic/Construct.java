package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Construction (D7, P9_DESIGN §4.2) : la grille d'une source, plus les grilles qui lui sont reliées logiquement
 * ({@link ConstructExtensions} : connecteurs P8 verrouillés et articulations actives du lot 1, toutes paires de
 * {@code GridLinkTable}). Une action ne vise que
 * des blocs de la construction de sa source. Instantané d'un tick : à refaire à chaque utilisation
 * ({@link ConstructResolver#resolve}), les index de grilles étant en cache.
 */
public final class Construct {
	/** Grille membre : contexte (pour agir sur ses blocs) et index de ses blocs. */
	public record Member(GridContext context, BlockIndex<SEBlockEntity> index) {
		public BlockGrid grid() {
			return context.grid();
		}
	}

	/** Bloc trouvé dans un membre. */
	public record Located(Member member, SEBlockEntity blockEntity) {
		public GridContext context() {
			return member.context();
		}
	}

	private final List<Member> members;

	Construct(List<Member> members) {
		if (members.isEmpty()) {
			throw new IllegalArgumentException("construction vide");
		}
		this.members = List.copyOf(members);
	}

	/** Membres, la grille de la source en premier. */
	public List<Member> members() {
		return members;
	}

	/** Grille de la source. */
	public Member root() {
		return members.getFirst();
	}

	/**
	 * Clé de la construction pour le plafond d'actions par tick : plus petit identifiant de grille des membres (le même quel
	 * que soit le membre d'où l'on part).
	 */
	public long budgetKey() {
		long key = Long.MAX_VALUE;
		for (Member member : members) {
			key = Math.min(key, member.grid().id());
		}
		return key;
	}

	/** Bloc d'identifiant {@code blockId} (premier membre qui le contient), ou null. */
	public @Nullable Located find(long blockId) {
		for (Member member : members) {
			SEBlockEntity blockEntity = member.index().get(blockId);
			if (blockEntity != null && !blockEntity.isRemoved()) {
				return new Located(member, blockEntity);
			}
		}
		return null;
	}

	/** Blocs du groupe {@code name}, tous membres confondus. */
	public List<Located> group(String name) {
		List<Located> result = new ArrayList<>();
		for (Member member : members) {
			for (SEBlockEntity blockEntity : member.index().group(name)) {
				if (!blockEntity.isRemoved()) {
					result.add(new Located(member, blockEntity));
				}
			}
		}
		return result;
	}

	/** Le bloc fait-il partie de la construction ? */
	public boolean contains(SEBlockEntity blockEntity) {
		Located found = find(blockEntity.blockId());
		return found != null && found.blockEntity() == blockEntity;
	}

	/** Noms de groupes présents dans la construction (ordre de découverte, au plus {@code limit}). */
	public List<String> groupNames(int limit) {
		Set<String> names = new LinkedHashSet<>();
		for (Member member : members) {
			for (String name : member.index().groupNames()) {
				if (names.size() >= limit) {
					return List.copyOf(names);
				}
				names.add(name);
			}
		}
		return Collections.unmodifiableList(new ArrayList<>(names));
	}
}
