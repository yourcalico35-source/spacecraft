package com.spacecraft.ship;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.limit.SingleBlockGrids;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Registre global des vaisseaux (stockage du serveur) : dernière pose connue de chaque vaisseau, chargé ou non. Sert à
 * la réapparition à bord d'un vaisseau déchargé (P5), à la reconnexion d'un joueur dont le vaisseau a changé de
 * dimension et à la garde anti-duplication des transitions orbitales (P6b : époque de transit). Depuis le 2026-12-09, chaque
 * entrée note aussi le propriétaire et si le vaisseau est une sous-grille (tête d'articulation reliée à une base posée sur un
 * vaisseau) : la limite de vaisseaux par joueur ({@code ShipLimits}) compte ainsi les vaisseaux déchargés sans lire leurs chunks.
 *
 * <p>Tenu à jour par {@link ShipEntity} : régulièrement en vol (si le vaisseau a bougé), à chaque sauvegarde et au
 * déchargement ; une entrée est retirée quand le vaisseau est détruit ou supprimé (désassemblage compris).
 *
 * <p>Transit orbital (P6b, garde anti-duplication) : l'entrée est écrite sur disque dès le passage, avec la nouvelle
 * époque <em>en attente</em> ({@link #recordTransit}) ; l'attente est levée une fois la copie d'arrivée sûrement écrite
 * ({@link #confirmTransit}, appelé par {@code TransitSaves}). Tant qu'elle dure, une copie d'époque inférieure qui se
 * charge est gardée (la plus récente n'a peut-être jamais atteint le disque : plantage avant la sauvegarde qui suit le
 * passage) et le registre revient à elle ; une fois levée, elle est périmée. Deux copies dans un même niveau : la plus
 * récente l'emporte ({@link #supersedeOlderCopy}, mixin M14), alors que vanilla garderait la première chargée.
 *
 * <p>Relocalisations (P8) : scissions et fusions déplacent des blocs d'un vaisseau à un autre ; le registre garde les
 * {@value #MAX_RELOCATIONS} dernières scissions et, à part, les {@value #MAX_ABSORPTIONS} dernières marques d'absorption des fusions
 * ({@link Relocation}), sauvegardées ensemble avec la table des vaisseaux (une seule liste, format inchangé). Avant l'audit de
 * sécurité du 2026-12-05 (5.B1), une file commune de 256 entrées laissait des scissions en nombre évincer les marques d'absorption,
 * donc la garde anti-duplication des fusions.
 */
public final class ShipRegistry extends SavedData {
	/**
	 * Pose d'un vaisseau.
	 *
	 * @param position     position monde du centre de masse
	 * @param rotation     quaternion (x, y, z, w)
	 * @param centerOfMass centre de masse local
	 * @param gameTime     tick de la dernière mise à jour
	 * @param name         nom personnalisé du vaisseau (P6b, GPS), absent par défaut
	 * @param transitEpoch époque de transit (P6b) : une copie chargée d'époque inférieure est périmée (anti-duplication)
	 * @param transitPending la copie de cette époque n'est peut-être pas encore écrite sur disque (passage récent)
	 * @param velocity     vitesse linéaire (m/s, monde) à la dernière mise à jour (revue de P6c : audit de la Terre) ; absente
	 *                     dans un registre écrit avant elle
	 * @param owner        propriétaire du vaisseau ({@code ShipOwnership}) à la dernière mise à jour, absent pour un vaisseau sans
	 *                     propriétaire ou un registre écrit avant la limite de vaisseaux (2026-12-09)
	 * @param ownerKnown   {@code owner} a été noté (faux dans un registre écrit avant la limite) : l'entrée se complète d'elle-même à
	 *                     la mise à jour suivante (sauvegarde, déchargement, déplacement, chargement)
	 * @param subgrid      sous-grille à la dernière mise à jour ({@code ShipDockState#isSubgrid} : tête d'articulation, que sa base
	 *                     soit sur un vaisseau ou dans le monde, chaînes comprises) : elle ne compte pas dans la limite de
	 *                     vaisseaux de son propriétaire ({@code ShipLimits}) ; dans un registre écrit avant le 2026-12-23, faux
	 *                     pour une base du monde jusqu'à la mise à jour suivante
	 * @param single       un seul bloc, sans tête d'articulation, à la dernière mise à jour ({@code SingleBlockGrids}, 2026-12-23) :
	 *                     il ne compte pas non plus ; faux dans un registre écrit avant ce champ, jusqu'à la mise à jour suivante
	 *                     du vaisseau
	 */
	public record Entry(ResourceKey<Level> dimension, Vec3 position, List<Double> rotation, Vec3 centerOfMass, long gameTime,
		Optional<String> name, long transitEpoch, boolean transitPending, Optional<Vec3> velocity, Optional<UUID> owner,
		boolean ownerKnown, boolean subgrid, boolean single) {
		// Champs P6b, P6c et de la limite de vaisseaux facultatifs avec valeurs par défaut : les registres sauvés avant eux se
		// relisent ; une version antérieure du mod relit celui-ci (champs inconnus ignorés).
		public static final Codec<Entry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(Entry::dimension),
			Vec3.CODEC.fieldOf("position").forGetter(Entry::position),
			Codec.DOUBLE.listOf(4, 4).fieldOf("rotation").forGetter(Entry::rotation),
			Vec3.CODEC.fieldOf("center_of_mass").forGetter(Entry::centerOfMass),
			Codec.LONG.fieldOf("time").forGetter(Entry::gameTime),
			Codec.STRING.optionalFieldOf("name").forGetter(Entry::name),
			Codec.LONG.optionalFieldOf("transit_epoch", 0L).forGetter(Entry::transitEpoch),
			Codec.BOOL.optionalFieldOf("transit_pending", false).forGetter(Entry::transitPending),
			Vec3.CODEC.lenientOptionalFieldOf("velocity").forGetter(Entry::velocity),
			UUIDUtil.CODEC.lenientOptionalFieldOf("owner").forGetter(Entry::owner),
			Codec.BOOL.optionalFieldOf("owner_known", false).forGetter(Entry::ownerKnown),
			Codec.BOOL.optionalFieldOf("subgrid", false).forGetter(Entry::subgrid),
			Codec.BOOL.optionalFieldOf("single", false).forGetter(Entry::single)
		).apply(instance, Entry::new));

		/** Entrée sans propriétaire connu (format d'avant la limite de vaisseaux ; tests). */
		public Entry(ResourceKey<Level> dimension, Vec3 position, List<Double> rotation, Vec3 centerOfMass, long gameTime,
				Optional<String> name, long transitEpoch, boolean transitPending, Optional<Vec3> velocity) {
			this(dimension, position, rotation, centerOfMass, gameTime, name, transitEpoch, transitPending, velocity, Optional.empty(), false,
				false, false);
		}

		static Entry of(ShipEntity ship, boolean transitPending) {
			ShipTransform pose = ship.getTransform();
			Quaterniondc q = pose.rotation();
			return new Entry(ship.level().dimension(), new Vec3(pose.position().x(), pose.position().y(), pose.position().z()),
				List.of(q.x(), q.y(), q.z(), q.w()), new Vec3(pose.centerOfMass().x(), pose.centerOfMass().y(), pose.centerOfMass().z()),
				ship.level().getGameTime(), Optional.ofNullable(ship.getCustomName()).map(Component::getString), ship.transitEpoch(),
				transitPending, Optional.of(new Vec3(ship.getVelocity().x(), ship.getVelocity().y(), ship.getVelocity().z())),
				Optional.ofNullable(ship.owner()), true, ship.dock().isSubgrid(), SingleBlockGrids.isSingle(ship));
		}

		Entry confirmed() {
			return new Entry(dimension, position, rotation, centerOfMass, gameTime, name, transitEpoch, false, velocity, owner, ownerKnown,
				subgrid, single);
		}

		/** Pose reconstruite (local ↔ monde). */
		public ShipTransform transform() {
			return new ShipTransform(new Vector3d(position.x, position.y, position.z),
				new Quaterniond(rotation.get(0), rotation.get(1), rotation.get(2), rotation.get(3)).normalize(),
				new Vector3d(centerOfMass.x, centerOfMass.y, centerOfMass.z));
		}
	}

	/**
	 * Relocalisation (P8) : des blocs du vaisseau {@code from} sont passés dans le vaisseau {@code to}, leurs positions
	 * locales transformées par {@code p_to = M·p_from + offset} ({@code M} : rotation axiale de rang {@code rotation}).
	 * Scission : {@code region} est la boîte (repère de {@code from}) de la partie partie, application identité ; fusion :
	 * pas de région, le vaisseau {@code from} entier a été absorbé ({@link #isWholeShip}). Sert à résoudre les références
	 * persistantes vers {@code from} (réapparition, ancres de reconnexion : {@link #resolve}) et à la garde anti-duplication
	 * des fusions (copie de {@code from} d'époque au plus {@code epoch} : périmée). Champs facultatifs (sauf les vaisseaux).
	 *
	 * @param epoch    époque de transit de {@code from} au moment de la relocalisation
	 * @param gameTime tick de jeu de la relocalisation
	 * @param resolved tick de jeu de la dernière résolution d'une référence par cette relocalisation (au moins
	 *                 {@code gameTime}) : une relocalisation de scission sans résolution depuis {@link #MAX_UNRESOLVED_TICKS}
	 *                 est oubliée (lot C)
	 */
	public record Relocation(UUID from, UUID to, int rotation, BlockPos offset, Optional<BoundingBox> region, long epoch, long gameTime,
			long resolved) {
		public static final Codec<Relocation> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			UUIDUtil.CODEC.fieldOf("from").forGetter(Relocation::from),
			UUIDUtil.CODEC.fieldOf("to").forGetter(Relocation::to),
			Codec.intRange(0, 23).optionalFieldOf("rotation", 0).forGetter(Relocation::rotation),
			BlockPos.CODEC.optionalFieldOf("offset", BlockPos.ZERO).forGetter(Relocation::offset),
			BoundingBox.CODEC.optionalFieldOf("region").forGetter(Relocation::region),
			Codec.LONG.optionalFieldOf("epoch", 0L).forGetter(Relocation::epoch),
			Codec.LONG.optionalFieldOf("time", 0L).forGetter(Relocation::gameTime),
			Codec.LONG.optionalFieldOf("resolved", Long.MIN_VALUE).forGetter(Relocation::resolved)
		).apply(instance, Relocation::new));

		public Relocation {
			offset = offset.immutable();
			resolved = Math.max(resolved, gameTime);
		}

		/** Relocalisation jamais résolue (date de dernière résolution = date de la relocalisation). */
		public Relocation(UUID from, UUID to, int rotation, BlockPos offset, Optional<BoundingBox> region, long epoch, long gameTime) {
			this(from, to, rotation, offset, region, epoch, gameTime, gameTime);
		}

		/** Application des positions locales de {@code from} vers {@code to}. */
		public AxisRotation axisRotation() {
			return AxisRotation.byIndex(rotation);
		}

		/** Application des positions locales de {@code from} vers {@code to} ({@code p_to = M·p_from + offset}). */
		public LocalMapping mapping() {
			return new LocalMapping(axisRotation(), offset);
		}

		/** Vaisseau entier absorbé (fusion) ; sinon une région seulement (scission). */
		public boolean isWholeShip() {
			return region.isEmpty();
		}

		/** La relocalisation concerne-t-elle cette position locale de {@code from} ? */
		public boolean covers(BlockPos local) {
			return region.map(box -> box.isInside(local)).orElse(true);
		}

		Relocation resolvedAt(long now) {
			return new Relocation(from, to, rotation, offset, region, epoch, gameTime, Math.max(resolved, now));
		}
	}

	/**
	 * Résolution d'une référence persistante (P8_DESIGN §6.7) : vaisseau qui porte maintenant la position, application des
	 * positions locales depuis le vaisseau de départ, nombre de relocalisations suivies.
	 */
	public record Resolution(UUID ship, LocalMapping mapping, int hops) {
		public BlockPos apply(BlockPos local) {
			return mapping.apply(local);
		}
	}

	/** Plafond des relocalisations de scission gardées : les plus anciennes sortent (P8_DESIGN §6.7). */
	public static final int MAX_RELOCATIONS = 256;
	/**
	 * Plafond des marques d'absorption (fusions) gardées, à part des scissions qui ne les évincent plus (audit de sécurité du
	 * 2026-12-05, 5.B1) : les plus anciennes sortent.
	 */
	public static final int MAX_ABSORPTIONS = 1024;
	/** Relocalisations suivies au plus par une résolution (chaîne de scissions et de fusions). */
	public static final int MAX_RESOLUTION_HOPS = 8;
	/** Relocalisation de scission oubliée sans résolution depuis ce délai : 7 jours de jeu (P8_DESIGN §6.7). */
	public static final long MAX_UNRESOLVED_TICKS = 7L * 24000L;

	/** Format d'avant P8 : la table des vaisseaux seule (registres P5 et P6b), relue telle quelle. */
	private static final Codec<ShipRegistry> LEGACY_CODEC = Codec.unboundedMap(UUIDUtil.STRING_CODEC, Entry.CODEC)
		.xmap(ShipRegistry::new, registry -> registry.ships);
	/**
	 * Format P8 : {@code {ships, relocations}}. La clé {@code ships} est obligatoire, ce qui fait échouer ce format sur un
	 * registre d'avant P8 (clés UUID), relu alors par {@link #LEGACY_CODEC}. Des relocalisations illisibles sont oubliées
	 * sans perdre la table des vaisseaux.
	 */
	static final Codec<ShipRegistry> CODEC = Codec.withAlternative(RecordCodecBuilder.<ShipRegistry>create(instance -> instance.group(
		Codec.unboundedMap(UUIDUtil.STRING_CODEC, Entry.CODEC).fieldOf("ships").forGetter(registry -> registry.ships),
		Relocation.CODEC.listOf().lenientOptionalFieldOf("relocations", List.of()).forGetter(ShipRegistry::relocations)
	).apply(instance, ShipRegistry::new)), LEGACY_CODEC);
	public static final SavedDataType<ShipRegistry> TYPE = new SavedDataType<>(SpaceCraft.id("ships"), ShipRegistry::new, CODEC, null);

	private final Map<UUID, Entry> ships;
	/** Relocalisations de scission, de la plus ancienne à la plus récente (au plus {@link #MAX_RELOCATIONS}). */
	private final List<Relocation> relocations = new ArrayList<>();
	/** Marques d'absorption (fusions, vaisseau entier), de la plus ancienne à la plus récente (au plus {@link #MAX_ABSORPTIONS}). */
	private final List<Relocation> absorptions = new ArrayList<>();
	/**
	 * Passages de cette session dont la copie d'arrivée n'est pas encore confirmée sur disque : une copie de l'époque en
	 * attente chargée dans la même session est la copie d'arrivée elle-même, pas une preuve d'écriture. Non sauvegardé.
	 */
	private final Set<UUID> awaitingSave = new HashSet<>();
	private @Nullable MinecraftServer server;

	public ShipRegistry() {
		this(Map.of());
	}

	private ShipRegistry(Map<UUID, Entry> ships) {
		this(ships, List.of());
	}

	private ShipRegistry(Map<UUID, Entry> ships, List<Relocation> relocations) {
		this.ships = new HashMap<>(ships);
		for (Relocation relocation : relocations) {
			addRelocationQuietly(relocation);
		}
	}

	public static ShipRegistry get(MinecraftServer server) {
		ShipRegistry registry = server.getDataStorage().computeIfAbsent(TYPE);
		registry.server = server;
		return registry;
	}

	public @Nullable Entry get(UUID ship) {
		return ships.get(ship);
	}

	/** Tous les vaisseaux connus, chargés ou non, par UUID (vue en lecture seule ; audit de la Terre, P6c). */
	public Map<UUID, Entry> entries() {
		return Collections.unmodifiableMap(ships);
	}

	/** Note la pose courante d'un vaisseau (serveur) ; l'attente d'un passage de la même époque est conservée. */
	public void update(ShipEntity ship) {
		Entry previous = ships.get(ship.getUUID());
		boolean pending = previous != null && previous.transitPending() && previous.transitEpoch() == ship.transitEpoch();
		ships.put(ship.getUUID(), Entry.of(ship, pending));
		setDirty();
	}

	/**
	 * Passage orbital réussi (copie d'arrivée {@code ship}, nouvelle époque) : entrée en attente, écrite sur disque tout de
	 * suite (sans attendre la prochaine sauvegarde) ; une copie d'époque inférieure ne sera périmée qu'une fois l'attente
	 * levée.
	 */
	public void recordTransit(ShipEntity ship) {
		ships.put(ship.getUUID(), Entry.of(ship, true));
		awaitingSave.add(ship.getUUID());
		setDirty();
		saveNow();
	}

	/** La copie d'époque {@code epoch} (au moins) est écrite sur disque : l'attente est levée et le registre réécrit. */
	public void confirmTransit(UUID ship, long epoch) {
		Entry entry = ships.get(ship);
		if (entry != null && entry.transitPending() && entry.transitEpoch() <= epoch) {
			ships.put(ship, entry.confirmed());
			setDirty();
			saveNow();
		}
		if (entry == null || entry.transitEpoch() <= epoch) {
			awaitingSave.remove(ship);
		}
	}

	/** Passage en attente d'écriture pour ce vaisseau (tests, débogage). */
	public boolean isTransitPending(UUID ship) {
		Entry entry = ships.get(ship);
		return entry != null && entry.transitPending();
	}

	/**
	 * Écrit tout de suite les données sauvegardées modifiées du serveur ({@code SavedDataStorage#scheduleSave}, écriture
	 * asynchrone ; le registre ne pèse que quelques kilo-octets). Sans effet si le stockage est déjà fermé (arrêt).
	 */
	private void saveNow() {
		if (server == null) {
			return;
		}
		try {
			server.getDataStorage().scheduleSave();
		} catch (IllegalStateException e) {
			// Arrêt du serveur en cours : la sauvegarde finale écrira le registre.
			SpaceCraft.LOGGER.debug("Registre des vaisseaux : écriture immédiate impossible ({})", e.getMessage());
		}
	}

	/**
	 * Garde anti-duplication (P6B_DESIGN §3.8), à l'arrivée d'un vaisseau dans un niveau serveur : faux si cette copie est
	 * périmée (époque inférieure à celle du registre, passage confirmé : une copie plus récente a été écrite ailleurs). Une
	 * copie plus récente met le registre à jour. Passage en attente : une copie plus ancienne est gardée (elle est peut-être
	 * la seule sur disque) et le registre revient à elle ; une copie de l'époque en attente lue sur disque (session
	 * précédente) prouve que la copie d'arrivée a été écrite (attente levée).
	 */
	public boolean acceptLoaded(ShipEntity ship) {
		UUID uuid = ship.getUUID();
		OptionalLong absorbed = absorbedEpoch(uuid);
		if (absorbed.isPresent() && ship.transitEpoch() <= absorbed.getAsLong()) {
			// Garde anti-duplication d'une fusion (P8_DESIGN §6.9, lot C) : ce vaisseau a été absorbé par un autre ; cette
			// copie date d'avant (plantage entre l'écriture du survivant et celle de son chunk).
			return false;
		}
		Entry entry = ships.get(uuid);
		if (entry != null && ship.transitEpoch() < entry.transitEpoch()) {
			if (!entry.transitPending()) {
				return false;
			}
			SpaceCraft.LOGGER.warn("Vaisseau {} : copie d'époque {} chargée alors que le passage vers l'époque {} n'a pas été confirmé sur "
				+ "disque (arrêt brutal ?) ; cette copie est gardée", uuid, ship.transitEpoch(), entry.transitEpoch());
			ships.put(uuid, Entry.of(ship, false));
			awaitingSave.remove(uuid);
			setDirty();
			saveNow();
			return true;
		}
		if (entry == null || ship.transitEpoch() > entry.transitEpoch()) {
			update(ship);
		} else if (entry.transitPending() && !awaitingSave.contains(uuid)) {
			// Copie de l'époque en attente lue sur disque (session précédente) : elle a bien été écrite.
			confirmTransit(uuid, ship.transitEpoch());
		}
		return true;
	}

	/**
	 * Mixin M14 ({@code PersistentEntitySectionManager#addEntityUuid}) : un vaisseau arrive dans un niveau qui connaît déjà
	 * son UUID. Si la copie présente (accessible) est d'une époque inférieure, elle est périmée : marquée, désindexée et
	 * retirée tout de suite, pour que vanilla accepte la plus récente au lieu de la refuser. Sinon (copie présente aussi
	 * récente, ou dans une section d'entités non accessible), vanilla refuse l'arrivante comme d'habitude.
	 */
	public static void supersedeOlderCopy(ShipEntity incoming) {
		if (!(incoming.level() instanceof ServerLevel level)) {
			return;
		}
		if (level.getEntity(incoming.getUUID()) instanceof ShipEntity existing && existing != incoming && !existing.isRemoved()
			&& existing.transitEpoch() < incoming.transitEpoch()) {
			SpaceCraft.LOGGER.warn("Vaisseau {} : deux copies dans {} ; celle d'époque {} est retirée au profit de celle d'époque {}",
				incoming.getUUID(), level.dimension().identifier(), existing.transitEpoch(), incoming.transitEpoch());
			existing.markStaleCopy();
			ShipManager.onShipUnloaded(existing);
			existing.discard();
			// Garde de persistance : l'arrivante est sur disque là où elle est lue, pas à l'ancre de la copie retirée.
			incoming.markSupersededOlderCopy();
		}
	}

	/** Époque de transit notée pour ce vaisseau (0 s'il est inconnu). */
	public long transitEpoch(UUID ship) {
		Entry entry = ships.get(ship);
		return entry == null ? 0L : entry.transitEpoch();
	}

	public void remove(UUID ship) {
		if (ships.remove(ship) != null) {
			setDirty();
		}
	}

	public int size() {
		return ships.size();
	}

	// --- Relocalisations (P8 : données au lot 0, résolution au lot C) -----------------------------

	/**
	 * Note une relocalisation : une scission avec les scissions (au-delà de {@link #MAX_RELOCATIONS}, la plus ancienne sort), une
	 * fusion avec les marques d'absorption (au-delà de {@link #MAX_ABSORPTIONS}). Les relocalisations de scission sans résolution
	 * depuis {@link #MAX_UNRESOLVED_TICKS} sont oubliées au passage.
	 */
	public void addRelocation(Relocation relocation) {
		forgetUnresolved(relocation.gameTime());
		addRelocationQuietly(relocation);
		setDirty();
	}

	private void addRelocationQuietly(Relocation relocation) {
		List<Relocation> kind = relocation.isWholeShip() ? absorptions : relocations;
		kind.add(relocation);
		int cap = relocation.isWholeShip() ? MAX_ABSORPTIONS : MAX_RELOCATIONS;
		if (kind.size() > cap) {
			kind.subList(0, kind.size() - cap).clear();
		}
	}

	/**
	 * Oublie les relocalisations de scission sans résolution depuis {@link #MAX_UNRESOLVED_TICKS} (P8_DESIGN §6.7). Les
	 * marques d'absorption (fusion) restent, sous leur seul plafond {@link #MAX_ABSORPTIONS} : elles gardent contre la copie
	 * d'avant la fusion, qui peut ne se recharger que bien plus tard avec son chunk.
	 */
	public void forgetUnresolved(long now) {
		if (relocations.removeIf(relocation -> now - relocation.resolved() > MAX_UNRESOLVED_TICKS)) {
			setDirty();
		}
	}

	/**
	 * Garde anti-duplication d'une fusion (P8_DESIGN §6.9) : le vaisseau {@code absorbed}, d'époque {@code epoch}, est
	 * absorbé par {@code survivor} ({@code p_S = M·p_A + offset}). Le registre est écrit tout de suite, comme pour un passage
	 * orbital : la marque doit atteindre le disque avant le chunk du survivant, qui porte désormais les blocs de l'absorbé.
	 */
	public void markAbsorbed(UUID absorbed, UUID survivor, AxisRotation rotation, BlockPos offset, long epoch, long gameTime) {
		addRelocation(new Relocation(absorbed, survivor, rotation.index(), offset, Optional.empty(), epoch, gameTime));
		saveNow();
	}

	/**
	 * Suit les relocalisations d'une référence persistante (lien de réapparition, ancre de reconnexion : P8_DESIGN §6.7)
	 * vers la position locale {@code local} du vaisseau {@code ship} : à chaque pas, la relocalisation la plus récente au
	 * départ du vaisseau courant qui couvre la position (région d'une scission, ou vaisseau entier absorbé) et qui ne précède
	 * pas le pas d'avant ; au plus {@link #MAX_RESOLUTION_HOPS} pas. Les relocalisations suivies sont datées de {@code now}
	 * (elles ne seront pas oubliées). Null si aucune ne s'applique.
	 *
	 * <p>Une région de scission est une boîte : elle peut couvrir des positions restées dans le vaisseau de départ ;
	 * l'appelant ne résout donc qu'une référence qui n'y trouve plus son bloc, ou dont le vaisseau a disparu.
	 */
	public @Nullable Resolution resolve(UUID ship, BlockPos local, long now) {
		UUID current = ship;
		BlockPos pos = local.immutable();
		LocalMapping total = LocalMapping.IDENTITY;
		long after = Long.MIN_VALUE;
		int hops = 0;
		boolean dated = false;
		while (hops < MAX_RESOLUTION_HOPS) {
			int split = latest(relocations, current, pos, after);
			int absorption = latest(absorptions, current, pos, after);
			if (split < 0 && absorption < 0) {
				break;
			}
			// La plus récente des deux listes ; à égalité de date, l'absorption : un vaisseau absorbé ne se scinde plus ensuite.
			boolean merge = absorption >= 0 && (split < 0 || absorptions.get(absorption).gameTime() >= relocations.get(split).gameTime());
			List<Relocation> kind = merge ? absorptions : relocations;
			int found = merge ? absorption : split;
			Relocation step = kind.get(found);
			pos = step.mapping().apply(pos);
			total = total.then(step.mapping());
			current = step.to();
			after = step.gameTime();
			hops++;
			Relocation resolvedNow = step.resolvedAt(now);
			if (!resolvedNow.equals(step)) {
				kind.set(found, resolvedNow);
				dated = true;
			}
		}
		if (dated) {
			setDirty();
		}
		return hops == 0 ? null : new Resolution(current, total, hops);
	}

	/**
	 * Indice de la plus récente relocalisation de {@code kind} au départ de {@code ship}, datée d'au moins {@code after}, qui couvre
	 * la position ; −1 sinon.
	 */
	private static int latest(List<Relocation> kind, UUID ship, BlockPos pos, long after) {
		for (int i = kind.size() - 1; i >= 0; i--) {
			Relocation candidate = kind.get(i);
			if (candidate.from().equals(ship) && candidate.gameTime() >= after && candidate.covers(pos)) {
				return i;
			}
		}
		return -1;
	}

	/** Époque la plus haute à laquelle ce vaisseau a été absorbé par une fusion, ou vide s'il ne l'a jamais été. */
	public OptionalLong absorbedEpoch(UUID ship) {
		long best = Long.MIN_VALUE;
		for (Relocation relocation : absorptions) {
			if (relocation.from().equals(ship)) {
				best = Math.max(best, relocation.epoch());
			}
		}
		return best == Long.MIN_VALUE ? OptionalLong.empty() : OptionalLong.of(best);
	}

	/** Relocalisations au départ de ce vaisseau, de la plus ancienne à la plus récente. */
	public List<Relocation> relocationsFrom(UUID ship) {
		List<Relocation> result = new ArrayList<>();
		for (Relocation relocation : relocations()) {
			if (relocation.from().equals(ship)) {
				result.add(relocation);
			}
		}
		return result;
	}

	/**
	 * Toutes les relocalisations, scissions et marques d'absorption fusionnées par date, de la plus ancienne à la plus récente (à
	 * égalité, la scission d'abord) : c'est la liste sauvegardée, au format d'avant la séparation (copie).
	 */
	public List<Relocation> relocations() {
		List<Relocation> merged = new ArrayList<>(relocations.size() + absorptions.size());
		int i = 0;
		int j = 0;
		while (i < relocations.size() || j < absorptions.size()) {
			if (j >= absorptions.size() || i < relocations.size() && relocations.get(i).gameTime() <= absorptions.get(j).gameTime()) {
				merged.add(relocations.get(i++));
			} else {
				merged.add(absorptions.get(j++));
			}
		}
		return List.copyOf(merged);
	}
}
