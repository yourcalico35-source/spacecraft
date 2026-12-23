package com.spacecraft.gps;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.comms.TransmitterBlock;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Registre GPS persistant ({@code SavedData} {@code spacecraft:gps}, serveur ; P6B_DESIGN §7.3) : une entrée par émetteur
 * (balise, antenne), dans le monde ou à bord d'un vaisseau. Tenu à jour par les émetteurs chargés (toutes les 20 ticks,
 * écrit seulement si un champ change ou si la position bouge de plus d'un bloc) et par les transitions orbitales.
 *
 * <p>Retraits : bloc cassé ({@code SEBlockEntity#onBlockRemoved}), vaisseau détruit ({@link #removeShip}). Un émetteur
 * déchargé garde son entrée et son dernier état. Une purge (toutes les 200 ticks) retire les entrées que plus rien n'a
 * rafraîchies depuis 100 ticks et dont on sait l'émetteur disparu : dans le monde, chunk chargé sans émetteur à cette
 * position (bloc retiré hors jeu, assemblé en vaisseau) ; à bord, vaisseau inconnu du registre des vaisseaux, vaisseau
 * chargé sans émetteur à cette position, ou vaisseau introuvable alors que les entités du chunk de sa dernière pose
 * connue sont chargées (vaisseau disparu sans passer par sa suppression : région effacée, chunk régénéré…).
 */
public final class GpsRegistry extends SavedData {
	/**
	 * Poseur d'une antenne de station enregistré (revue du lot 6B, I-7) : clé monde de l'antenne, poseur et son nom, antenne qui représente
	 * la station (M-b).
	 */
	private record SavedOwner(ResourceKey<Level> dimension, BlockPos pos, Optional<UUID> owner, Optional<String> name, Optional<BlockPos> station) {
		static final Codec<SavedOwner> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(SavedOwner::dimension),
			BlockPos.CODEC.fieldOf("pos").forGetter(SavedOwner::pos),
			UUIDUtil.CODEC.optionalFieldOf("owner").forGetter(SavedOwner::owner),
			Codec.STRING.optionalFieldOf("name").forGetter(SavedOwner::name),
			BlockPos.CODEC.optionalFieldOf("station").forGetter(SavedOwner::station)
		).apply(instance, SavedOwner::new));
	}

	/** Forme écrite depuis la revue du lot 6B (I-7) : entrées, et poseurs des antennes de station. */
	private static final Codec<GpsRegistry> SAVED = RecordCodecBuilder.create(instance -> instance.group(
		GpsEntry.CODEC.listOf().fieldOf("entries").forGetter(registry -> List.copyOf(registry.entries.values())),
		SavedOwner.CODEC.listOf().optionalFieldOf("station_owners", List.of()).forGetter(GpsRegistry::savedOwners)
	).apply(instance, GpsRegistry::new));
	/** Ancienne forme (liste seule) relue ; réécrite dans la nouvelle à la prochaine sauvegarde. */
	private static final Codec<GpsRegistry> CODEC = Codec.withAlternative(SAVED,
		GpsEntry.CODEC.listOf().xmap(list -> new GpsRegistry(list, List.of()), registry -> List.copyOf(registry.entries.values())));
	public static final SavedDataType<GpsRegistry> TYPE = new SavedDataType<>(SpaceCraft.id("gps"), GpsRegistry::new, CODEC, null);
	/** Une entrée du monde non rafraîchie depuis ce délai, chunk chargé, est orpheline. */
	private static final long STALE_TICKS = 100L;

	private final Map<GpsEntry.Key, GpsEntry> entries = new LinkedHashMap<>();
	/**
	 * Poseur des émetteurs du monde (stations), relevé par l'émetteur chargé à chaque publication et tout de suite à chaque changement de
	 * poseur ({@code /spacecraft owner}, transfert), pour lister une station hors zone sans charger ses chunks (REMOTE_CONTROL_DESIGN,
	 * lot 6B). Enregistré avec le registre (revue du lot 6B, I-7) : après un redémarrage, une station lointaine reste listée. Inconnu
	 * (station jamais chargée depuis sa pose, sauvegarde d'avant la revue) : la station n'est pas listée hors zone quand la protection est
	 * active.
	 */
	private final Map<GpsEntry.Key, StationOwner> stationOwners = new HashMap<>();

	/**
	 * Poseur d'une antenne de station : UUID et nom gardé à la pose (null : sans poseur), et antenne qui représente sa station (plus
	 * petite position des antennes de sa grille, null : inconnue ; revue du lot 6B, M-b).
	 */
	public record StationOwner(@Nullable UUID owner, @Nullable String name, @Nullable BlockPos station) {
	}

	public GpsRegistry() {
	}

	private GpsRegistry(List<GpsEntry> list, List<SavedOwner> owners) {
		for (GpsEntry entry : list) {
			entries.put(entry.key(), entry);
		}
		for (SavedOwner owner : owners) {
			GpsEntry.Key key = GpsEntry.Key.world(owner.dimension(), owner.pos());
			if (entries.containsKey(key)) {
				stationOwners.put(key, new StationOwner(owner.owner().orElse(null), owner.name().orElse(null), owner.station().orElse(null)));
			}
		}
	}

	private List<SavedOwner> savedOwners() {
		List<SavedOwner> saved = new ArrayList<>(stationOwners.size());
		for (Map.Entry<GpsEntry.Key, StationOwner> slot : stationOwners.entrySet()) {
			GpsEntry.Key key = slot.getKey();
			StationOwner owner = slot.getValue();
			if (key.dimension() != null && entries.containsKey(key)) {
				saved.add(new SavedOwner(key.dimension(), key.pos(), Optional.ofNullable(owner.owner()), Optional.ofNullable(owner.name()),
					Optional.ofNullable(owner.station())));
			}
		}
		return saved;
	}

	public static GpsRegistry get(MinecraftServer server) {
		return server.getDataStorage().computeIfAbsent(TYPE);
	}

	public Collection<GpsEntry> entries() {
		return Collections.unmodifiableCollection(entries.values());
	}

	public GpsEntry get(GpsEntry.Key key) {
		return entries.get(key);
	}

	public int size() {
		return entries.size();
	}

	/** Note l'état d'un émetteur chargé ; l'écriture n'a lieu que si un champ visible change (voir {@link GpsEntry#sameAs}). */
	public void update(GpsEntry entry) {
		GpsEntry previous = entries.put(entry.key(), entry);
		if (previous == null || !previous.sameAs(entry)) {
			setDirty();
		}
	}

	public void remove(GpsEntry.Key key) {
		stationOwners.remove(key);
		if (entries.remove(key) != null) {
			setDirty();
		}
	}

	/**
	 * Note le poseur de l'émetteur du monde {@code key} et l'antenne qui représente sa station (voir {@link #stationOwner}) ; écrit à la
	 * prochaine sauvegarde s'il a changé (revue du lot 6B, I-7).
	 */
	public void noteStationOwner(GpsEntry.Key key, @Nullable UUID owner, @Nullable String name, @Nullable BlockPos station) {
		StationOwner known = stationOwners.get(key);
		if (known == null || !Objects.equals(known.owner(), owner) || !Objects.equals(known.name(), name)
			|| !Objects.equals(known.station(), station)) {
			stationOwners.put(key, new StationOwner(owner, name, station));
			setDirty();
		}
	}

	/** Poseur connu de l'émetteur du monde {@code key}, ou null : jamais vu chargé depuis sa pose (ni enregistré). */
	public @Nullable StationOwner stationOwner(GpsEntry.Key key) {
		return stationOwners.get(key);
	}

	/** Vaisseau détruit, supprimé ou désassemblé : ses émetteurs disparaissent du registre. */
	public void removeShip(UUID ship) {
		if (entries.values().removeIf(entry -> entry.ship().map(ship::equals).orElse(false))) {
			setDirty();
		}
	}

	/**
	 * Émetteurs passés d'un vaisseau à un autre (P8, lot C : scission, fusion) : les entrées de {@code from} dont la position
	 * locale satisfait {@code moved} sont réindexées sous {@code to}, position locale transformée par {@code mapping}
	 * (identité pour une scission). Leur état (libellé, portée, position monde) est gardé : l'émetteur, relu à bord de
	 * {@code to}, le rafraîchira. Renvoie le nombre d'entrées déplacées.
	 */
	public int relocate(UUID from, UUID to, Predicate<BlockPos> moved, LocalMapping mapping) {
		List<GpsEntry> relocated = new ArrayList<>();
		entries.values().removeIf(entry -> {
			if (entry.ship().map(from::equals).orElse(false) && moved.test(entry.pos())) {
				relocated.add(new GpsEntry(Optional.of(to), entry.dimension(), mapping.apply(entry.pos()), entry.kind(), entry.label(), entry.range(),
					entry.active(), entry.position(), entry.updated()));
				return true;
			}
			return false;
		});
		for (GpsEntry entry : relocated) {
			entries.put(entry.key(), entry);
		}
		if (!relocated.isEmpty()) {
			setDirty();
		}
		return relocated.size();
	}

	/** Vaisseau déplacé d'un coup (transition orbitale) : dimension et position de ses émetteurs suivent sa pose. */
	public void onShipMoved(ShipEntity ship) {
		ShipTransform pose = ship.getTransform();
		boolean changed = false;
		for (Map.Entry<GpsEntry.Key, GpsEntry> slot : entries.entrySet()) {
			GpsEntry entry = slot.getValue();
			if (entry.ship().map(ship.getUUID()::equals).orElse(false)) {
				Vec3 position = pose.toWorld(Vec3.atCenterOf(entry.pos()));
				slot.setValue(new GpsEntry(entry.ship(), ship.level().dimension(), entry.pos(), entry.kind(), entry.label(), entry.range(),
					entry.active(), position, ship.level().getGameTime()));
				changed = true;
			}
		}
		if (changed) {
			setDirty();
		}
	}

	/**
	 * Purge des entrées orphelines, plus rafraîchies depuis {@link #STALE_TICKS} : dans le monde, chunk chargé sans émetteur
	 * à cette position (un chunk chargé mais non simulé ne tique pas ses blocs : on vérifie la block entity elle-même, sans
	 * rien charger) ; à bord, voir {@link #orphanOnShip}.
	 */
	public void purge(MinecraftServer server) {
		long now = server.overworld().getGameTime();
		boolean removed = entries.values().removeIf(entry -> {
			if (now - entry.updated() < STALE_TICKS) {
				return false;
			}
			if (entry.onShip()) {
				return orphanOnShip(server, entry);
			}
			ServerLevel level = server.getLevel(entry.dimension());
			if (level == null) {
				return true;
			}
			BlockPos pos = entry.pos();
			LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
			return chunk != null && !(chunk.getBlockEntity(pos) instanceof TransmitterBlockEntity);
		});
		if (removed) {
			stationOwners.keySet().retainAll(entries.keySet());
			setDirty();
		}
	}

	/**
	 * Entrée d'émetteur de vaisseau orpheline : vaisseau inconnu du registre, chargé sans émetteur à cette position, ou
	 * introuvable alors que les entités du chunk de sa dernière pose connue sont chargées (sans rien charger).
	 */
	private static boolean orphanOnShip(MinecraftServer server, GpsEntry entry) {
		UUID uuid = entry.ship().orElse(null);
		ShipRegistry.Entry registered = uuid == null ? null : ShipRegistry.get(server).get(uuid);
		ServerLevel level = registered == null ? null : server.getLevel(registered.dimension());
		if (level == null) {
			return true;
		}
		if (level.getEntity(uuid) instanceof ShipEntity ship && !ship.isRemoved()) {
			// Lecture du bloc seul (pas des block entities : un vaisseau non simulé n'a pas forcément d'hôte, on n'en crée pas).
			return !ship.isUnreadable() && !(ship.getBlockState(entry.pos()).getBlock() instanceof TransmitterBlock);
		}
		BlockPos last = BlockPos.containing(registered.position());
		return level.areEntitiesLoaded(ChunkPos.containing(last).pack());
	}

	/** Entrée d'un émetteur de vaisseau (tests). */
	public Optional<GpsEntry> find(UUID ship, BlockPos local) {
		return Optional.ofNullable(entries.get(GpsEntry.Key.onShip(ship, local)));
	}
}
