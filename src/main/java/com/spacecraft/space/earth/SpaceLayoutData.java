package com.spacecraft.space.earth;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.space.SpaceDimensions;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Disposition de l'espace d'un monde ({@code SavedData} {@code spacecraft:space_layout}, serveur ; P6C_DESIGN §I, étape 11) :
 * version, migration unique, et trace des entités sorties de la Terre ({@link EarthClearance}).
 *
 * <ul>
 *   <li><b>Versions</b> : 1 (fichier absent) = l'espace d'avant P6c (une dimension, blocs de −256 à 511, couche orbitale) ;
 *       {@value #CURRENT_VERSION} = la pile de 15 tranches, la Terre de 2 km dans la tranche 0, le champ clairsemé.</li>
 *   <li><b>Migration 1 → 2</b>, une seule fois, au démarrage du serveur ({@code SERVER_STARTED}, avant le premier tick) :
 *       purge des entrées GPS des émetteurs <em>du monde</em> (pas ceux des vaisseaux) de l'ancien espace
 *       ({@code spacecraft:space}, devenu la tranche 0). La réinitialisation (P6C_DESIGN, « Procédure de réinitialisation »)
 *       efface les blocs de l'espace : ces entrées n'auraient plus d'émetteur, et la purge régulière du registre ne les
 *       retirerait qu'une fois leur chunk chargé. Sans réinitialisation, la purge est sans danger : un émetteur encore là
 *       se réinscrit dans les 20 ticks qui suivent le chargement de son chunk. Un monde neuf migre aussi (rien à purger).
 *       Une version plus récente que celle du jeu n'est pas touchée (journal).</li>
 *   <li><b>Sorties</b> : les {@value #MAX_RELOCATIONS} dernières entités sorties de la Terre (vaisseaux, joueurs), pour
 *       {@code /spacecraft earth audit} et l'essai à blanc de la réinitialisation ; et les décalages en attente des membres
 *       d'un groupe amarré pas encore chargés (au plus {@value #MAX_PENDING_SHIFTS}), appliqués à leur chargement pour
 *       garder les poses relatives du groupe. Un décalage n'est retiré qu'une fois appliqué ({@link #peekPendingShift}, puis
 *       {@link #takePendingShift} au déplacement) : un vaisseau retenu en attendant ses chunks, sauvegardé avant sa sortie, le
 *       garde pour son prochain chargement. Un décalage déjà posé n'est pas cumulé avec un autre ({@link #addPendingShift}).
 *       Enfin les vaisseaux déjà sortis (au plus {@value #MAX_CLEARED}, {@link #markCleared}) : ils ne reçoivent plus le
 *       décalage d'un partenaire, puisqu'ils ont déjà bougé.</li>
 * </ul>
 * Thread serveur.
 */
public final class SpaceLayoutData extends SavedData {
	/** Version de la disposition écrite par ce jeu (P6c). */
	public static final int CURRENT_VERSION = 2;
	/** Version d'un monde sans ce fichier : l'espace d'avant P6c. */
	public static final int LEGACY_VERSION = 1;
	public static final int MAX_RELOCATIONS = 64;
	public static final int MAX_PENDING_SHIFTS = 256;
	public static final int MAX_CLEARED = 4096;

	private static final Codec<EarthFace> FACE_CODEC = Codec.STRING.comapFlatMap(name -> {
		for (EarthFace face : EarthFace.values()) {
			if (face.name().equals(name)) {
				return DataResult.success(face);
			}
		}
		return DataResult.error(() -> "face de la Terre inconnue : " + name);
	}, EarthFace::name);

	/**
	 * Une sortie de la Terre.
	 *
	 * @param entity    UUID du vaisseau ou du joueur
	 * @param player    un joueur (à la connexion), sinon un vaisseau (au chargement)
	 * @param group     vaisseau déplacé avec un membre de son groupe amarré (même décalage), et non pour lui-même
	 * @param name      nom affiché (nom du vaisseau ou du joueur, vide : sans nom)
	 * @param dimension niveau (tranche 0)
	 * @param face      face par laquelle l'entité est sortie
	 * @param from      position avant (centre de masse d'un vaisseau, pieds d'un joueur)
	 * @param to        position après
	 * @param ticks     ticks vécus par l'entité dans la session au moment du déplacement (0 : avant son premier tick)
	 * @param gameTime  tick de jeu du déplacement
	 */
	public record Relocation(UUID entity, boolean player, boolean group, String name, ResourceKey<Level> dimension, EarthFace face, Vec3 from,
		Vec3 to, int ticks, long gameTime) {
		public static final Codec<Relocation> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			UUIDUtil.CODEC.fieldOf("entity").forGetter(Relocation::entity),
			Codec.BOOL.optionalFieldOf("player", false).forGetter(Relocation::player),
			Codec.BOOL.optionalFieldOf("group", false).forGetter(Relocation::group),
			Codec.STRING.optionalFieldOf("name", "").forGetter(Relocation::name),
			Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(Relocation::dimension),
			FACE_CODEC.fieldOf("face").forGetter(Relocation::face),
			Vec3.CODEC.fieldOf("from").forGetter(Relocation::from),
			Vec3.CODEC.fieldOf("to").forGetter(Relocation::to),
			Codec.INT.optionalFieldOf("ticks", 0).forGetter(Relocation::ticks),
			Codec.LONG.optionalFieldOf("time", 0L).forGetter(Relocation::gameTime)
		).apply(instance, Relocation::new));
	}

	private static final Codec<SpaceLayoutData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.INT.optionalFieldOf("version", LEGACY_VERSION).forGetter(data -> data.version),
		Codec.LONG.optionalFieldOf("migrated_at", -1L).forGetter(data -> data.migratedAt),
		Codec.INT.optionalFieldOf("purged_gps", 0).forGetter(data -> data.purgedGpsEntries),
		Relocation.CODEC.listOf().lenientOptionalFieldOf("relocations", List.of()).forGetter(data -> List.copyOf(data.relocations)),
		Codec.unboundedMap(UUIDUtil.STRING_CODEC, Vec3.CODEC).lenientOptionalFieldOf("pending_shifts", Map.of())
			.forGetter(data -> Map.copyOf(data.pendingShifts)),
		UUIDUtil.STRING_CODEC.listOf().lenientOptionalFieldOf("cleared", List.of()).forGetter(data -> List.copyOf(data.cleared))
	).apply(instance, SpaceLayoutData::new));
	public static final SavedDataType<SpaceLayoutData> TYPE = new SavedDataType<>(SpaceCraft.id("space_layout"), SpaceLayoutData::new, CODEC, null);

	private int version = LEGACY_VERSION;
	/** Tick de jeu (overworld) de la migration vers la version courante, −1 si elle n'a pas eu lieu dans ce monde. */
	private long migratedAt = -1L;
	private int purgedGpsEntries;
	/** Sorties, de la plus ancienne à la plus récente. */
	private final ArrayDeque<Relocation> relocations = new ArrayDeque<>();
	/** Décalages en attente par UUID de vaisseau, dans l'ordre d'insertion (le plus ancien sort au-delà du plafond). */
	private final Map<UUID, Vec3> pendingShifts = new LinkedHashMap<>();
	/** Vaisseaux déjà sortis de la Terre, dans l'ordre d'insertion (le plus ancien sort au-delà du plafond). */
	private final Set<UUID> cleared = new LinkedHashSet<>();

	/** Monde sans fichier : version 1 (la migration aura lieu au démarrage). */
	public SpaceLayoutData() {
	}

	private SpaceLayoutData(int version, long migratedAt, int purgedGpsEntries, List<Relocation> relocations, Map<UUID, Vec3> pendingShifts,
		List<UUID> cleared) {
		this.version = version;
		this.migratedAt = migratedAt;
		this.purgedGpsEntries = purgedGpsEntries;
		for (Relocation relocation : relocations) {
			addRelocationQuietly(relocation);
		}
		pendingShifts.forEach((uuid, shift) -> {
			if (Double.isFinite(shift.x) && Double.isFinite(shift.y) && Double.isFinite(shift.z)) {
				this.pendingShifts.put(uuid, shift);
			}
		});
		for (UUID ship : cleared) {
			addCleared(ship);
		}
	}

	public static SpaceLayoutData get(MinecraftServer server) {
		return server.getDataStorage().computeIfAbsent(TYPE);
	}

	/** Migration au démarrage du serveur (avant le premier tick, donc avant toute purge ou tout chargement du GPS). */
	public static void initialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(SpaceLayoutData::migrate);
	}

	public int version() {
		return version;
	}

	public long migratedAt() {
		return migratedAt;
	}

	public int purgedGpsEntries() {
		return purgedGpsEntries;
	}

	// --- Migration ---------------------------------------------------------------------------------------------------

	/**
	 * Migration unique vers la version {@value #CURRENT_VERSION} (voir la classe). Renvoie le nombre d'entrées GPS purgées,
	 * 0 si le monde était déjà à jour (rien n'est alors touché, même si des entrées de l'espace ont été ajoutées depuis).
	 */
	public static int migrate(MinecraftServer server) {
		SpaceLayoutData data = get(server);
		if (data.version > CURRENT_VERSION) {
			SpaceCraft.LOGGER.warn("Disposition de l'espace v{} plus récente que celle du jeu (v{}) : aucune migration", data.version, CURRENT_VERSION);
			return 0;
		}
		if (data.version == CURRENT_VERSION) {
			return 0;
		}
		int previous = data.version;
		int purged = purgeOldSpaceEmitters(GpsRegistry.get(server));
		data.version = CURRENT_VERSION;
		data.migratedAt = server.overworld().getGameTime();
		data.purgedGpsEntries = purged;
		data.setDirty();
		SpaceCraft.LOGGER.info("Espace : migration de la disposition v{} vers v{} (tranches, Terre) : {} entrées GPS d'émetteurs du monde de "
			+ "l'ancien espace purgées", previous, CURRENT_VERSION, purged);
		return purged;
	}

	/**
	 * Retire du registre GPS les entrées des émetteurs du monde (hors vaisseaux) de l'ancien espace ({@code spacecraft:space}).
	 * Les émetteurs de vaisseaux suivent leur vaisseau (registre des vaisseaux) et restent.
	 */
	public static int purgeOldSpaceEmitters(GpsRegistry registry) {
		List<GpsEntry.Key> stale = new ArrayList<>();
		for (GpsEntry entry : registry.entries()) {
			if (!entry.onShip() && SpaceDimensions.SPACE.equals(entry.dimension())) {
				stale.add(entry.key());
			}
		}
		stale.forEach(registry::remove);
		return stale.size();
	}

	// --- Sorties de la Terre -----------------------------------------------------------------------------------------

	/** Note une sortie (au-delà de {@link #MAX_RELOCATIONS}, la plus ancienne est oubliée). */
	public void recordRelocation(Relocation relocation) {
		addRelocationQuietly(relocation);
		setDirty();
	}

	private void addRelocationQuietly(Relocation relocation) {
		relocations.addLast(relocation);
		while (relocations.size() > MAX_RELOCATIONS) {
			relocations.removeFirst();
		}
	}

	/** Sorties notées, de la plus ancienne à la plus récente (copie). */
	public List<Relocation> relocations() {
		return List.copyOf(relocations);
	}

	/**
	 * Pose un décalage en attente pour ce vaisseau s'il n'en a pas déjà un ; renvoie faux (rien de changé) sinon. Pas de cumul :
	 * dans une chaîne A–B–C dont B est absent, A et C sortis chacun de leur côté ne lui donnent pas la somme de leurs décalages
	 * (il suit le premier). Au-delà du plafond, le plus ancien sort.
	 */
	public boolean addPendingShift(UUID ship, Vec3 shift) {
		if (pendingShifts.containsKey(ship)) {
			return false;
		}
		pendingShifts.put(ship, shift);
		Iterator<UUID> oldest = pendingShifts.keySet().iterator();
		while (pendingShifts.size() > MAX_PENDING_SHIFTS && oldest.hasNext()) {
			oldest.next();
			oldest.remove();
		}
		setDirty();
		return true;
	}

	/** Retire et renvoie le décalage en attente de ce vaisseau, ou null. */
	public @Nullable Vec3 takePendingShift(UUID ship) {
		Vec3 shift = pendingShifts.remove(ship);
		if (shift != null) {
			setDirty();
		}
		return shift;
	}

	/** Décalage en attente de ce vaisseau, sans le retirer (il ne l'est qu'une fois appliqué), ou null. */
	public @Nullable Vec3 peekPendingShift(UUID ship) {
		return pendingShifts.isEmpty() ? null : pendingShifts.get(ship);
	}

	/** Le vaisseau a un décalage en attente (lecture seule). */
	public boolean hasPendingShift(UUID ship) {
		return !pendingShifts.isEmpty() && pendingShifts.containsKey(ship);
	}

	/** Décalages en attente (copie ; tests, audit). */
	public Map<UUID, Vec3> pendingShifts() {
		return Map.copyOf(pendingShifts);
	}

	/** Note un vaisseau sorti de la Terre : il ne recevra plus le décalage d'un partenaire (il a déjà bougé). */
	public void markCleared(UUID ship) {
		cleared.remove(ship);
		addCleared(ship);
		setDirty();
	}

	private void addCleared(UUID ship) {
		cleared.add(ship);
		Iterator<UUID> oldest = cleared.iterator();
		while (cleared.size() > MAX_CLEARED && oldest.hasNext()) {
			oldest.next();
			oldest.remove();
		}
	}

	/** Le vaisseau a déjà été sorti de la Terre (lecture seule). */
	public boolean wasCleared(UUID ship) {
		return cleared.contains(ship);
	}
}
