package com.spacecraft.ship.limit;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.ActionList;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.jspecify.annotations.Nullable;

/**
 * Bases du monde qui comptent dans la limite de vaisseaux et de bases ({@link ShipLimits}) : une base est une grille statique,
 * des blocs du mod posés dans le monde qui se touchent avec au moins un bloc fonctionnel. Seule source du compte des bases : tenu
 * à jour à la fin de chaque passage du gestionnaire des grilles statiques ({@code StaticGridBases}, {@link BaseReconciler}), à
 * partir des grilles que ce passage vient de construire ; aucun parcours de plus. Une base y a un identifiant stable (ceux des
 * grilles changent à chaque reconstruction), une ancre (un de ses blocs fonctionnels), une emprise (ses chunks), un propriétaire
 * (le poseur du plus de blocs fonctionnels) et le nombre de ses blocs fonctionnels à la dernière observation.
 *
 * <p>Le suivi ne démarre qu'une fois une limite en usage ({@link #active}, persistant) ; avant, rien n'est écrit : par défaut,
 * aucun fichier. Global au serveur (toutes les dimensions). Fil du serveur.
 */
public final class BaseRegistry extends SavedData {
	/**
	 * Base notée : {@code id} stable ; {@code anchor}, un bloc fonctionnel (position représentative, affichée) ; {@code chunks},
	 * l'emprise d'après la dernière observation ({@code ChunkPos.pack}) ; {@code owner}, le propriétaire majoritaire (vide : aucun
	 * poseur, elle ne compte pour personne) ; {@code functional}, ses blocs fonctionnels à la dernière observation ; {@code single},
	 * un seul bloc en tout, armure comprise ({@link SingleBlockGrids}), et aucune tête d'articulation : elle ne compte pas (faux dans un registre écrit avant ce
	 * champ, jusqu'à l'observation suivante).
	 */
	public record Base(long id, ResourceKey<Level> dimension, BlockPos anchor, LongSet chunks, Optional<UUID> owner, int functional,
		boolean single) {
		private static final Codec<LongSet> CHUNKS_CODEC = Codec.LONG_STREAM.xmap(stream -> new LongOpenHashSet(stream.toArray()),
			set -> Arrays.stream(set.toLongArray()));
		static final Codec<Base> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.LONG.fieldOf("id").forGetter(Base::id),
			Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(Base::dimension),
			BlockPos.CODEC.fieldOf("anchor").forGetter(Base::anchor),
			CHUNKS_CODEC.lenientOptionalFieldOf("chunks", LongSets.EMPTY_SET).forGetter(Base::chunks),
			UUIDUtil.CODEC.lenientOptionalFieldOf("owner").forGetter(Base::owner),
			Codec.intRange(0, Integer.MAX_VALUE).lenientOptionalFieldOf("functional", 0).forGetter(Base::functional),
			Codec.BOOL.lenientOptionalFieldOf("single", false).forGetter(Base::single)
		).apply(instance, Base::new));

		public Base {
			anchor = anchor.immutable();
			chunks = LongSets.unmodifiable(new LongOpenHashSet(chunks));
			functional = Math.max(0, functional);
		}

		Base withAnchor(BlockPos value) {
			return new Base(id, dimension, value, chunks, owner, functional, single);
		}

		Base withSingle(boolean value) {
			return new Base(id, dimension, anchor, chunks, owner, functional, value);
		}

		Base withChunks(LongSet value) {
			return new Base(id, dimension, anchor, value, owner, functional, single);
		}

		Base withOwner(Optional<UUID> value, int functionalCount) {
			return new Base(id, dimension, anchor, chunks, value, functionalCount, single);
		}
	}

	/**
	 * Bases illisibles ignorées une à une ({@link ActionList#lenientList}) ; identifiant en double : la première gardée, avec un
	 * avertissement ; {@code next_id} toujours au-delà du plus grand identifiant.
	 */
	static final Codec<BaseRegistry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.LONG.optionalFieldOf("next_id", 1L).forGetter(registry -> registry.nextId),
		Codec.BOOL.optionalFieldOf("active", false).forGetter(registry -> registry.active),
		ActionList.lenientList(Base.CODEC).optionalFieldOf("bases", List.of()).forGetter(registry -> List.copyOf(registry.bases.values()))
	).apply(instance, BaseRegistry::new));
	public static final SavedDataType<BaseRegistry> TYPE = new SavedDataType<>(SpaceCraft.id("ship_bases"), BaseRegistry::new, CODEC, null);

	private final Long2ObjectLinkedOpenHashMap<Base> bases = new Long2ObjectLinkedOpenHashMap<>();
	/** Dimension → chunk → bases dont l'emprise le contient. */
	private final Map<ResourceKey<Level>, Long2ObjectOpenHashMap<LongOpenHashSet>> byChunk = new HashMap<>();
	private final Map<UUID, LongOpenHashSet> byOwner = new HashMap<>();
	private long nextId;
	private boolean active;
	/** Tout juste créé (rien lu sur le disque) : la création seule ne doit pas écrire de fichier. */
	private boolean created;

	public BaseRegistry() {
		this(1L, false, List.of());
		created = true;
	}

	BaseRegistry(long nextId, boolean active, List<Base> read) {
		this.active = active;
		long next = Math.max(1L, nextId);
		for (Base base : read) {
			if (bases.containsKey(base.id())) {
				SpaceCraft.LOGGER.warn("Limite de vaisseaux : base {} en double dans le registre des bases, la première est gardée", base.id());
				continue;
			}
			bases.put(base.id(), base);
			index(base);
			next = Math.max(next, base.id() + 1L);
		}
		this.nextId = next;
	}

	public static BaseRegistry get(MinecraftServer server) {
		return get(server.getDataStorage());
	}

	/** Comme {@link #get(MinecraftServer)} sur un stockage donné (tests). */
	static BaseRegistry get(SavedDataStorage storage) {
		BaseRegistry registry = storage.computeIfAbsent(TYPE);
		if (registry.created) {
			// computeIfAbsent marque à sauvegarder ce qu'il crée : rien à écrire tant que le suivi n'a pas démarré.
			registry.created = false;
			registry.setDirty(false);
		}
		return registry;
	}

	/** Le suivi des bases a-t-il démarré (une limite a été en usage) ? */
	public boolean active() {
		return active;
	}

	/** Démarre le suivi (une fois pour toutes) ; le registre est écrit dès lors. */
	public void activate() {
		if (!active) {
			active = true;
			setDirty();
		}
	}

	private void changed() {
		if (active) {
			setDirty();
		}
	}

	/** Crée une base ; rend son identifiant. */
	public long create(ResourceKey<Level> dimension, BlockPos anchor, LongSet chunks, Optional<UUID> owner, int functional, boolean single) {
		long id = nextId++;
		Base base = new Base(id, dimension, anchor, chunks, owner, functional, single);
		bases.put(id, base);
		index(base);
		changed();
		return id;
	}

	/**
	 * Remplace une base notée (même identifiant) ; réindexe ce qui change. Sans effet pour une base inconnue ou identique. Passée
	 * à un autre propriétaire, ou réduite à un seul bloc : le compte de l'ancien baisse ({@link ShipLimits#countDropped}).
	 */
	public void put(Base base) {
		Base previous = bases.get(base.id());
		if (previous == null || previous.equals(base)) {
			return;
		}
		unindex(previous);
		bases.put(base.id(), base);
		index(base);
		changed();
		if (!previous.owner().equals(base.owner()) || base.single() && !previous.single()) {
			ShipLimits.countDropped(previous.owner().orElse(null));
		}
	}

	/** La base {@code id} reçoit un bloc de plus : elle compte dès maintenant, sans attendre que sa grille soit refaite. */
	public void grown(long id) {
		Base base = bases.get(id);
		if (base != null && base.single()) {
			put(base.withSingle(false));
		}
	}

	/** Retire une base ; rend celle qui l'était, ou {@code null}. Le compte de son propriétaire baisse. */
	public @Nullable Base remove(long id) {
		Base previous = bases.remove(id);
		if (previous != null) {
			unindex(previous);
			changed();
			ShipLimits.countDropped(previous.owner().orElse(null));
		}
		return previous;
	}

	/**
	 * Nombre de bases par dimension absente de {@code dimensions}, sans rien retirer (revue 3, n1) : la dimension d'un mod retiré
	 * ne se chargera plus, mais celle d'un mod qui crée ses mondes en cours de partie (Fantasy, multimondes) reviendra, et ses
	 * bases doivent garder leur identifiant. Triées par dimension.
	 */
	public Map<ResourceKey<Level>, Integer> countOutside(Set<ResourceKey<Level>> dimensions) {
		Map<ResourceKey<Level>, Integer> counted = new TreeMap<>((a, b) -> a.identifier().compareTo(b.identifier()));
		for (Base base : bases.values()) {
			if (!dimensions.contains(base.dimension())) {
				counted.merge(base.dimension(), 1, Integer::sum);
			}
		}
		return counted;
	}

	public @Nullable Base get(long id) {
		return bases.get(id);
	}

	/** Bases de cette dimension dont l'emprise contient l'un de ces chunks. */
	public LongSet idsIn(ResourceKey<Level> dimension, LongCollection chunks) {
		Long2ObjectOpenHashMap<LongOpenHashSet> index = byChunk.get(dimension);
		LongOpenHashSet ids = new LongOpenHashSet();
		if (index == null) {
			return ids;
		}
		LongIterator iterator = chunks.iterator();
		while (iterator.hasNext()) {
			LongOpenHashSet in = index.get(iterator.nextLong());
			if (in != null) {
				ids.addAll(in);
			}
		}
		return ids;
	}

	/** Bases du joueur, par identifiant croissant ; celles d'un seul bloc comprises, qui ne comptent pas ({@link Base#single}). */
	public List<Base> ownedBy(UUID owner) {
		LongOpenHashSet ids = byOwner.get(owner);
		if (ids == null || ids.isEmpty()) {
			return List.of();
		}
		long[] sorted = ids.toLongArray();
		Arrays.sort(sorted);
		List<Base> owned = new ArrayList<>(sorted.length);
		for (long id : sorted) {
			owned.add(bases.get(id));
		}
		return owned;
	}

	/** Nombre de bases du joueur (sans copie), celles d'un seul bloc comprises. */
	public int countOf(UUID owner) {
		LongOpenHashSet ids = byOwner.get(owner);
		return ids == null ? 0 : ids.size();
	}

	/** Toutes les bases (lecture seule). */
	public Collection<Base> bases() {
		return Collections.unmodifiableCollection(bases.values());
	}

	public int size() {
		return bases.size();
	}

	private void index(Base base) {
		Long2ObjectOpenHashMap<LongOpenHashSet> index = byChunk.computeIfAbsent(base.dimension(), key -> new Long2ObjectOpenHashMap<>());
		LongIterator iterator = base.chunks().iterator();
		while (iterator.hasNext()) {
			index.computeIfAbsent(iterator.nextLong(), key -> new LongOpenHashSet()).add(base.id());
		}
		base.owner().ifPresent(owner -> byOwner.computeIfAbsent(owner, key -> new LongOpenHashSet()).add(base.id()));
	}

	private void unindex(Base base) {
		Long2ObjectOpenHashMap<LongOpenHashSet> index = byChunk.get(base.dimension());
		if (index != null) {
			LongIterator iterator = base.chunks().iterator();
			while (iterator.hasNext()) {
				long chunk = iterator.nextLong();
				LongOpenHashSet in = index.get(chunk);
				if (in != null && in.remove(base.id()) && in.isEmpty()) {
					index.remove(chunk);
				}
			}
		}
		base.owner().ifPresent(owner -> {
			LongOpenHashSet ids = byOwner.get(owner);
			if (ids != null && ids.remove(base.id()) && ids.isEmpty()) {
				byOwner.remove(owner);
			}
		});
	}
}
