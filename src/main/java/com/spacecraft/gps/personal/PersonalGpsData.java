package com.spacecraft.gps.personal;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import org.jspecify.annotations.Nullable;

/**
 * Points GPS personnels de tous les joueurs ({@code SavedData} {@code spacecraft:personal_gps}, {@code version: 1} ;
 * docs/SOCIAL_DESIGN.md §3) : par joueur, ses points (au plus {@value #MAX_POINTS}) et sa boîte de réception (au plus
 * {@value #MAX_INBOX} partages en attente). Codec indulgent : champs facultatifs à leur valeur par défaut, une entrée illisible
 * sautée sans perdre les autres. Aucune commande ne liste ces points (confidentialité). Fil du serveur.
 */
public final class PersonalGpsData extends SavedData {
	public static final int MAX_POINTS = 128;
	public static final int MAX_INBOX = 32;

	/** Points et boîte d'un joueur, dans l'ordre de création et d'arrivée. */
	public static final class Book {
		final LinkedHashMap<UUID, PersonalGps> points = new LinkedHashMap<>();
		final LinkedHashMap<UUID, PendingShare> inbox = new LinkedHashMap<>();

		public Collection<PersonalGps> points() {
			return Collections.unmodifiableCollection(points.values());
		}

		public @Nullable PersonalGps point(UUID id) {
			return points.get(id);
		}

		public Collection<PendingShare> inbox() {
			return Collections.unmodifiableCollection(inbox.values());
		}

		public @Nullable PendingShare share(UUID id) {
			return inbox.get(id);
		}

		public int size() {
			return points.size();
		}

		boolean isEmpty() {
			return points.isEmpty() && inbox.isEmpty();
		}
	}

	private record Stored(UUID player, List<PersonalGps> points, List<PendingShare> inbox) {
		static final Codec<Stored> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			UUIDUtil.CODEC.fieldOf("player").forGetter(Stored::player),
			PersonalGps.CODEC.listOf().optionalFieldOf("points", List.of()).forGetter(Stored::points),
			PendingShare.CODEC.listOf().optionalFieldOf("inbox", List.of()).forGetter(Stored::inbox)
		).apply(instance, Stored::new));
	}

	static final Codec<PersonalGpsData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.INT.optionalFieldOf("version").forGetter(data -> Optional.of(1)),
		Stored.CODEC.listOf().optionalFieldOf("players", List.of()).forGetter(PersonalGpsData::stored)
	).apply(instance, (version, players) -> {
		PersonalGpsData data = new PersonalGpsData();
		for (Stored stored : players) {
			Book book = data.books.computeIfAbsent(stored.player(), id -> new Book());
			for (PersonalGps point : stored.points()) {
				if (book.points.size() < MAX_POINTS) {
					book.points.put(point.id(), point);
				}
			}
			for (PendingShare share : stored.inbox()) {
				if (book.inbox.size() < MAX_INBOX) {
					book.inbox.put(share.id(), share);
				}
			}
		}
		return data;
	}));
	public static final SavedDataType<PersonalGpsData> TYPE = new SavedDataType<>(SpaceCraft.id("personal_gps"), PersonalGpsData::new, CODEC, null);

	private final Map<UUID, Book> books = new HashMap<>();

	public PersonalGpsData() {
	}

	public static PersonalGpsData get(MinecraftServer server) {
		return server.getDataStorage().computeIfAbsent(TYPE);
	}

	private List<Stored> stored() {
		return books.entrySet().stream().filter(entry -> !entry.getValue().isEmpty())
			.map(entry -> new Stored(entry.getKey(), List.copyOf(entry.getValue().points.values()), List.copyOf(entry.getValue().inbox.values())))
			.toList();
	}

	/** Carnet du joueur (vide s'il n'a rien) ; ne crée rien. */
	public Book of(UUID player) {
		Book book = books.get(player);
		return book != null ? book : new Book();
	}

	/** Carnet du joueur, créé au besoin (avant une écriture). */
	Book edit(UUID player) {
		return books.computeIfAbsent(player, id -> new Book());
	}

	/** Point ajouté si la limite le permet ; vrai s'il l'a été. */
	public boolean add(UUID player, PersonalGps point) {
		Book book = edit(player);
		if (book.points.size() >= MAX_POINTS) {
			return false;
		}
		book.points.put(point.id(), point);
		setDirty();
		return true;
	}

	/** Point remplacé (même identifiant) ; vrai s'il existait. */
	public boolean replace(UUID player, PersonalGps point) {
		Book book = books.get(player);
		if (book == null || !book.points.containsKey(point.id())) {
			return false;
		}
		book.points.put(point.id(), point);
		setDirty();
		return true;
	}

	/** Points retirés ; renvoie le nombre retiré. */
	public int remove(UUID player, Collection<UUID> ids) {
		Book book = books.get(player);
		if (book == null) {
			return 0;
		}
		int removed = 0;
		for (UUID id : ids) {
			if (book.points.remove(id) != null) {
				removed++;
			}
		}
		if (removed > 0) {
			setDirty();
		}
		return removed;
	}

	/** Partage déposé dans la boîte si elle n'est pas pleine ; vrai s'il l'a été. */
	public boolean deliver(UUID player, PendingShare share) {
		Book book = edit(player);
		if (book.inbox.size() >= MAX_INBOX) {
			return false;
		}
		book.inbox.put(share.id(), share);
		setDirty();
		return true;
	}

	/** Partage retiré de la boîte, ou null. */
	public @Nullable PendingShare take(UUID player, UUID shareId) {
		Book book = books.get(player);
		PendingShare share = book == null ? null : book.inbox.remove(shareId);
		if (share != null) {
			setDirty();
		}
		return share;
	}

	/** Partages expirés retirés ; renvoie les joueurs dont la boîte a changé. */
	public List<UUID> expire(long now) {
		List<UUID> touched = new ArrayList<>();
		for (Map.Entry<UUID, Book> entry : books.entrySet()) {
			if (entry.getValue().inbox.values().removeIf(share -> share.expired(now))) {
				touched.add(entry.getKey());
			}
		}
		if (!touched.isEmpty()) {
			setDirty();
		}
		return touched;
	}
}
