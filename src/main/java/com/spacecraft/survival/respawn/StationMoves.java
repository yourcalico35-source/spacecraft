package com.spacecraft.survival.respawn;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import org.jspecify.annotations.Nullable;

/**
 * Où sont passées les stations de réapparition qui ont changé de grille : base devenue vaisseau, vaisseau reposé dans le monde,
 * scission, fusion (P5_DESIGN §8.3). Donnée sauvegardée du monde ({@code data/spacecraft/station_moves.dat}). Les joueurs en ligne ont
 * leur lien réécrit tout de suite ; elle sert à ceux qui étaient déconnectés, à leur mort suivante. Une station est reconnue à son
 * identifiant de bloc ({@code SEBlockEntity#blockId}), qui la suit partout, et non à sa place : une autre station peut occuper la même
 * ensuite. Tous les changements passent par ici, sinon une place notée plus tôt serait suivie à tort.
 */
public final class StationMoves extends SavedData {
	/** Stations gardées, une entrée chacune (une centaine d'octets) ; au-delà, celle qui a changé de grille il y a le plus longtemps sort. */
	public static final int MAX_STATIONS = 4096;

	/** Place d'une station : position du monde dans une dimension, ou position locale à bord d'un vaisseau. */
	public record Place(Optional<ResourceKey<Level>> dimension, Optional<UUID> ship, BlockPos pos) {
		public static final Codec<Place> CODEC = RecordCodecBuilder.<Place>create(instance -> instance.group(
			Level.RESOURCE_KEY_CODEC.optionalFieldOf("dimension").forGetter(Place::dimension),
			UUIDUtil.CODEC.optionalFieldOf("ship").forGetter(Place::ship),
			BlockPos.CODEC.fieldOf("pos").forGetter(Place::pos)
		).apply(instance, Place::new)).validate(place -> place.dimension.isPresent() != place.ship.isPresent() ? DataResult.success(place)
			: DataResult.error(() -> "Place de station sans dimension ni vaisseau, ou avec les deux : " + place));

		public Place {
			pos = pos.immutable();
		}

		public static Place world(ResourceKey<Level> dimension, BlockPos pos) {
			return new Place(Optional.of(dimension), Optional.empty(), pos);
		}

		public static Place aboard(UUID ship, BlockPos local) {
			return new Place(Optional.empty(), Optional.of(ship), local);
		}

		/** Place de la station d'un lien. */
		public static Place of(RespawnLink link) {
			return link.ship().map(ship -> aboard(ship, link.stationPos())).orElseGet(() -> world(link.dimension(), link.stationPos()));
		}
	}

	/** Dernière place connue d'une station, sa case d'arrivée et son lacet, dans le même repère. */
	public record Spot(Place place, BlockPos arrival, float yaw) {
		public static final Codec<Spot> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Place.CODEC.fieldOf("place").forGetter(Spot::place),
			BlockPos.CODEC.fieldOf("arrival").forGetter(Spot::arrival),
			Codec.FLOAT.optionalFieldOf("yaw", 0.0F).forGetter(Spot::yaw)
		).apply(instance, Spot::new));

		public Spot {
			arrival = arrival.immutable();
		}
	}

	private record Entry(long station, Spot spot) {
		private static final Codec<Entry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.LONG.fieldOf("block_id").forGetter(Entry::station),
			Spot.CODEC.fieldOf("spot").forGetter(Entry::spot)
		).apply(instance, Entry::new));
	}

	static final Codec<StationMoves> CODEC = Entry.CODEC.listOf().fieldOf("stations").codec().xmap(StationMoves::new,
		data -> data.spots.entrySet().stream().map(entry -> new Entry(entry.getKey(), entry.getValue())).toList());
	public static final SavedDataType<StationMoves> TYPE = new SavedDataType<>(SpaceCraft.id("station_moves"), StationMoves::new, CODEC, null);

	/** Par identifiant de bloc, du changement le plus ancien au plus récent. */
	private final Map<Long, Spot> spots = new LinkedHashMap<>();

	/** Registre vide (nouveau monde, ou tests : registre en mémoire). */
	public StationMoves() {
	}

	private StationMoves(List<Entry> saved) {
		for (Entry entry : saved) {
			spots.put(entry.station(), entry.spot());
		}
	}

	public static StationMoves get(MinecraftServer server) {
		return server.getDataStorage().computeIfAbsent(TYPE);
	}

	/** Note la nouvelle place de la station d'identifiant {@code station} ; elle remplace la précédente. */
	public void put(long station, Spot spot) {
		// Retirée d'abord : elle redevient la plus récente.
		spots.remove(station);
		spots.put(station, spot);
		if (spots.size() > MAX_STATIONS) {
			spots.remove(spots.keySet().iterator().next());
		}
		setDirty();
	}

	/** Place de la station après son dernier changement de grille, ou null. À ne suivre que si elle n'est plus où le lien la dit. */
	public @Nullable Spot get(long station) {
		return spots.get(station);
	}

	public int size() {
		return spots.size();
	}

	/**
	 * Écrit tout de suite, comme le registre des vaisseaux : la conversion écrit le vaisseau et le terrain dans le même tick, un arrêt
	 * brutal avant la sauvegarde suivante perdrait sinon les liens. Sans effet si le stockage est déjà fermé (arrêt du serveur).
	 */
	static void saveNow(MinecraftServer server) {
		try {
			server.getDataStorage().scheduleSave();
		} catch (IllegalStateException e) {
			SpaceCraft.LOGGER.debug("Stations converties : écriture immédiate impossible ({})", e.getMessage());
		}
	}
}
