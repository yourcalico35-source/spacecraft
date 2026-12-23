package com.spacecraft.ship.limit;

import com.mojang.serialization.Codec;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.jspecify.annotations.Nullable;

/**
 * Dernières limite et exemption connues de chaque joueur ({@link ShipLimits}), sauvegardées avec le monde : ce que le contrôle
 * d'un propriétaire <em>hors ligne</em> applique (tête d'articulation créée par un automate, détachement ou désassemblage par un
 * allié), sa méta LuckPerms ne se lisant pas sans attendre. Notées à la connexion et à chaque contrôle en ligne (assemblage,
 * articulation, commande), et par la réponse d'une demande à LuckPerms ({@link RemoteLimits} : commande
 * {@code /spacecraft ship limit <joueur>}, propriétaire hors ligne encore inconnu). Une limite venue du réglage du serveur n'est
 * pas figée : c'est le réglage du moment qui s'applique.
 *
 * <p><b>Écriture</b> (revue 3, I-1) : par défaut, aucun fichier. Seules les entrées qui portent une information sont écrites
 * ({@link Known#informative} : méta du grade notée, ou exemption) ; un joueur sans méta ni exemption n'est gardé qu'en mémoire
 * (il évite une nouvelle demande à LuckPerms jusqu'à l'arrêt). Et rien n'est écrit tant qu'aucune limite n'est en usage
 * ({@link ShipLimitRules#limitsInUse}) : un changement fait avant attend ({@link #limitsNowInUse}), sauf si le fichier existe déjà
 * (il est alors tenu à jour). Créée sans fichier, l'instance n'est pas à sauvegarder. Fil du serveur.
 */
public final class ShipLimitCache extends SavedData {
	/**
	 * Limite et exemption connues : {@code rank}, la méta du grade lue (vide : aucune ou illisible, le réglage
	 * {@link ShipLimitSettings#DEFAULT_LIMIT} du moment s'applique) ; {@code exempt}, l'exemption.
	 */
	public record Known(Optional<Integer> rank, boolean exempt) {
		/** Champs illisibles (limite négative, type inattendu) : absents, sans perdre le reste. */
		static final Codec<Known> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.intRange(0, Integer.MAX_VALUE).lenientOptionalFieldOf("rank").forGetter(Known::rank),
			Codec.BOOL.lenientOptionalFieldOf("exempt", false).forGetter(Known::exempt)
		).apply(instance, Known::new));

		public Known {
			rank = rank.filter(value -> value >= 0);
		}

		/** Ce qu'une limite résolue devient une fois notée : la méta du grade si elle venait de lui, sinon rien. */
		static Known of(ShipLimits.Limit limit, boolean exempt) {
			return new Known(limit.source() == ShipLimits.Source.RANK ? Optional.of(limit.value()) : Optional.empty(), exempt);
		}

		/** Limite à appliquer : celle du grade notée, sinon le réglage du serveur du moment. */
		public ShipLimits.Limit limit() {
			return rank.map(value -> new ShipLimits.Limit(value, ShipLimits.Source.RANK)).orElseGet(ShipLimits::defaultLimit);
		}

		/** Porte une information à garder avec le monde : une méta de grade notée, ou l'exemption. */
		public boolean informative() {
			return rank.isPresent() || exempt;
		}
	}

	/**
	 * Table des joueurs, décodée entrée par entrée : une clé qui n'est pas un UUID ou une valeur illisible ne coûte que son entrée
	 * (journalisée), jamais toute la table. Écrite sans les entrées sans information.
	 */
	private static final Codec<Map<UUID, Known>> PLAYERS_CODEC = Codec.unboundedMap(Codec.STRING, Codec.PASSTHROUGH).xmap(
		ShipLimitCache::decodePlayers,
		players -> {
			Map<String, Dynamic<?>> raw = new LinkedHashMap<>();
			for (Map.Entry<UUID, Known> entry : players.entrySet()) {
				if (entry.getValue().informative()) {
					raw.put(entry.getKey().toString(), new Dynamic<>(NbtOps.INSTANCE, Known.CODEC.encodeStart(NbtOps.INSTANCE, entry.getValue())
						.getOrThrow()));
				}
			}
			return raw;
		});
	static final Codec<ShipLimitCache> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		PLAYERS_CODEC.lenientOptionalFieldOf("players", Map.of()).forGetter(cache -> cache.players)
	).apply(instance, players -> new ShipLimitCache(players, true)));
	public static final SavedDataType<ShipLimitCache> TYPE = new SavedDataType<>(SpaceCraft.id("ship_limits"), ShipLimitCache::new, CODEC,
		null);

	private final Map<UUID, Known> players;
	/** Joueurs notés avec une méta de grade au-dessus de 0 (suivi des bases : {@link ShipLimitRules#limitsInUse}). */
	private int rankLimited;
	/** Le fichier existe, ou va exister : relu du disque, ou déjà marqué à sauvegarder. Il est alors tenu à jour. */
	private boolean stored;
	/** Une entrée à écrire a changé alors qu'aucune limite n'était en usage : écrite dès qu'une limite le sera. */
	private boolean pending;
	/** Créée par {@link #get} sans fichier : {@code computeIfAbsent} la marque à sauvegarder, ce qui est effacé. */
	private boolean created;

	public ShipLimitCache() {
		this(Map.of(), false);
		created = true;
	}

	ShipLimitCache(Map<UUID, Known> players, boolean stored) {
		this.players = new HashMap<>(players);
		this.stored = stored;
		for (Known known : this.players.values()) {
			rankLimited += rankLimited(known);
		}
	}

	private static Map<UUID, Known> decodePlayers(Map<String, Dynamic<?>> raw) {
		Map<UUID, Known> players = new HashMap<>();
		int dropped = 0;
		for (Map.Entry<String, Dynamic<?>> entry : raw.entrySet()) {
			Optional<UUID> id = UUIDUtil.STRING_CODEC.parse(NbtOps.INSTANCE, StringTag.valueOf(entry.getKey())).result();
			Optional<Known> known = Known.CODEC.parse(entry.getValue()).result();
			if (id.isPresent() && known.isPresent()) {
				players.put(id.get(), known.get());
			} else {
				dropped++;
			}
		}
		if (dropped > 0) {
			SpaceCraft.LOGGER.warn("Limite de vaisseaux : {} entrée(s) illisible(s) ignorée(s) dans les dernières limites connues des joueurs",
				dropped);
		}
		return players;
	}

	private static int rankLimited(@Nullable Known known) {
		return known != null && known.rank().filter(value -> value > 0).isPresent() ? 1 : 0;
	}

	/** Joueurs notés avec une méta de grade au-dessus de 0 : une limite de grade est en usage. */
	public int rankLimited() {
		return rankLimited;
	}

	public static ShipLimitCache get(MinecraftServer server) {
		return get(server.getDataStorage());
	}

	/** Comme {@link #get(MinecraftServer)} sur un stockage donné (tests). */
	static ShipLimitCache get(SavedDataStorage storage) {
		ShipLimitCache cache = storage.computeIfAbsent(TYPE);
		if (cache.created) {
			// computeIfAbsent marque à sauvegarder ce qu'il crée : rien à écrire tant que rien d'utile n'y est noté.
			cache.created = false;
			cache.setDirty(false);
		}
		return cache;
	}

	/** La table déjà chargée ou présente sur le disque, ou {@code null} : jamais créée pour être lue. */
	public static @Nullable ShipLimitCache existing(MinecraftServer server) {
		return server.getDataStorage().get(TYPE);
	}

	/** Dernières valeurs connues du joueur, ou {@code null} (jamais vu, ou oublié). */
	public @Nullable Known known(UUID player) {
		return players.get(player);
	}

	/**
	 * Note les valeurs du joueur. Sauvegarde demandée seulement si ce qui s'écrit change (entrée avec information ajoutée,
	 * changée ou retirée) et qu'une limite est en usage, avant ou après le changement, ou que le fichier existe déjà.
	 */
	public void remember(UUID player, Known known) {
		Known previous = players.put(player, known);
		if (!known.equals(previous)) {
			changed(previous, known);
		}
	}

	/** Oublie le joueur (tests). */
	public void forget(UUID player) {
		Known previous = players.remove(player);
		if (previous != null) {
			changed(previous, null);
		}
	}

	private void changed(@Nullable Known previous, @Nullable Known current) {
		boolean inUseBefore = limitsInUse();
		rankLimited += rankLimited(current) - rankLimited(previous);
		boolean written = previous != null && previous.informative();
		boolean toWrite = current != null && current.informative();
		if (!written && !toWrite) {
			return;
		}
		if (stored || inUseBefore || limitsInUse()) {
			save();
		} else {
			pending = true;
		}
	}

	/**
	 * Écrit les valeurs notées pendant qu'aucune limite n'était en usage, si une limite l'est maintenant ; sinon, elles attendent
	 * encore. Appelée au démarrage du suivi des bases et à chaque contrôle une fois le suivi démarré (revue 3, n3 : une limite
	 * qui redevient en usage, réglage du serveur relevé), pour presque rien quand rien n'attend.
	 */
	public void limitsNowInUse() {
		if (pending && limitsInUse()) {
			save();
		}
	}

	private boolean limitsInUse() {
		return ShipLimitRules.limitsInUse(ShipLimitSettings.DEFAULT_LIMIT.get(), rankLimited);
	}

	private void save() {
		pending = false;
		stored = true;
		setDirty();
	}

	/** Toutes les entrées (lecture seule). */
	public Map<UUID, Known> entries() {
		return Collections.unmodifiableMap(players);
	}
}
