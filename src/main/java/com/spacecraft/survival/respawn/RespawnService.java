package com.spacecraft.survival.respawn;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ConstructionAccess;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.ShipRelocations;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarrySweep;
import com.spacecraft.ship.attach.SafeArrival;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAnchor;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.survival.SuitStation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.Event;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Réapparition aux stations de soin (P5_DESIGN §8.3), sans mixin : une configuration de réapparition vanilla
 * <em>forcée</em> (vanilla y accepte toute position où deux blocs sont libres) plus un lien persistant
 * ({@link RespawnLink}, copié à la mort).
 * <ul>
 *   <li>Lien : bouton du menu de la station ; configuration forcée sur la case d'arrivée (à bord : sa position monde
 *       courante). Le dernier choix l'emporte : un lit ou une ancre utilisés ensuite remplacent la configuration, et le
 *       lien, périmé, est retiré à la mort suivante.</li>
 *   <li>Le lien suit sa station : scission et fusion ({@link #relocateLinks}), base assemblée ({@link #onAssembled}), vaisseau reposé
 *       ({@link #onDisassembled}) ; pour un joueur déconnecté à ce moment-là, à sa mort suivante ({@link #resolveRelocated}).</li>
 *   <li>À la mort ({@code AFTER_DEATH}) : station du monde vérifiée (présente, fonctionnelle, alimentée par sa grille ou une
 *       grille reliée, ou avec une partie de sa construction pas chargée : {@code SuitStation#respawnPowered}) ; à bord, la
 *       configuration est reposée sur la position monde actuelle de la case d'arrivée, prise sur le vaisseau chargé ou,
 *       s'il est déchargé, dans le registre des vaisseaux.</li>
 *   <li>À la réapparition ({@code AFTER_RESPAWN}) : à bord d'un vaisseau chargé, téléportation au point courant et
 *       attache imposée ; vaisseau déchargé, restauration en attente (comme une reconnexion) au point connu : le vaisseau
 *       se charge avec le joueur et l'attache se fait alors.</li>
 *   <li>Place contrôlée (audit du 2026-12-05, 1.H2, cinquième passage), quand le serveur contrôle les déplacements : la case
 *       d'arrivée peut être hors de la coque, contre le mur d'une base où le vaisseau est garé. Elle doit être joignable depuis la
 *       station ({@link CarrySweep#stationPlace}) ; sinon les autres cases voisines de la station dans le vaisseau ; sinon
 *       réapparition au point d'apparition du monde, message {@code respawn.blocked} (le lien reste). Vaisseau déchargé : le joueur
 *       attend au point d'apparition du monde, le vaisseau chargé par un ticket, et n'est téléporté à bord qu'une fois la place
 *       jugée ({@link ServerShipAttachments.RemoteRestore}).</li>
 *   <li>Accès (audit du 2026-12-05, 2.H2) : à la mort et à la réapparition, le joueur doit encore avoir accès à la station
 *       ({@link AccessRules#mayAccess} : propriétaire, son équipe ou son groupe, opérateur ; station publique ou protection
 *       inactive : tout le monde). Sinon le lien est rompu, la configuration forcée retirée, avec le message
 *       {@value #REVOKED_MESSAGE} ; à la réapparition, le joueur part du point d'apparition du monde. Vaisseau déchargé : revu
 *       quand il se charge, avant l'attache, y compris après une reconnexion ({@link #restoreGuard}).</li>
 * </ul>
 */
public final class RespawnService {
	/** Délai propre à la réapparition à bord d'un vaisseau déchargé (son chargement peut être long). */
	public static final int SHIP_RESTORE_TIMEOUT = 400;
	/** Lien rompu parce que le joueur n'a plus accès à la station (audit du 2026-12-05, 2.H2). */
	public static final String REVOKED_MESSAGE = "message.spacecraft.respawn.revoked";
	/** Aucune place joignable autour de la station à bord : point d'apparition du monde (audit du 2026-12-05, 1.H2). */
	public static final String BLOCKED_MESSAGE = "message.spacecraft.respawn.blocked";
	/**
	 * Phase de {@code AFTER_RESPAWN} après la phase par défaut : Fabric y copie les attachements de l'ancienne instance du
	 * joueur (dont le lien, {@code copyOnDeath}) ; sans cet ordre, la copie écraserait le lien mis à jour ici.
	 */
	private static final Identifier AFTER_ATTACHMENTS = SpaceCraft.id("after_attachments");

	private RespawnService() {
	}

	public static void initialize() {
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof ServerPlayer player) {
				prepareRespawn(player);
			}
		});
		// Attente au point d'apparition du monde d'une réapparition à bord (contre-revue du cinquième passage, M5) : protégé des dégâts
		// jusqu'à sa première action ou qu'il s'éloigne du point, comme vanilla tant que le client n'a pas chargé le monde ; /kill et
		// le vide passent. Sous le bouclier, il n'en inflige aucun (projectiles compris : la source est le tireur).
		ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> !(entity instanceof ServerPlayer player
			&& !source.is(DamageTypeTags.BYPASSES_INVULNERABILITY) && ServerShipAttachments.isShieldedWait(player))
			&& !(source.getEntity() instanceof ServerPlayer attacker && ServerShipAttachments.isShieldedWait(attacker)));
		ServerPlayerEvents.AFTER_RESPAWN.addPhaseOrdering(Event.DEFAULT_PHASE, AFTER_ATTACHMENTS);
		ServerPlayerEvents.AFTER_RESPAWN.register(AFTER_ATTACHMENTS, (oldPlayer, newPlayer, alive) -> {
			if (!alive) {
				afterRespawn(newPlayer);
			}
		});
		// Avant l'écriture du joueur.
		ServerPlayerEvents.LEAVE.register(RespawnService::onLeave);
	}

	// --- Lien ------------------------------------------------------------------------------------------

	/** Lie le joueur à cette station ; renvoie le message à afficher (succès ou raison du refus). */
	public static Component link(ServerPlayer player, SEBlockEntity station) {
		GridContext context = station.gridContext();
		if (!(station instanceof RespawnPoint point) || context == null) {
			return Component.translatable("message.spacecraft.respawn.unavailable");
		}
		BlockPos cell = point.respawnCell(context);
		if (cell == null) {
			return Component.translatable("message.spacecraft.respawn.no_room");
		}
		Component name = Component.translatable(station.getBlockState().getBlock().getDescriptionId());
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			RespawnLink link = new RespawnLink(RespawnLink.Kind.SHIP, ship.level().dimension(), station.gridPos(), cell, point.respawnYaw(),
				Optional.of(ship.getUUID()), Optional.empty(), station.blockId());
			ShipRegistry.get(player.level().getServer()).update(ship);
			setConfig(player, link, worldCell(ship.getTransform(), cell));
			return linked("message.spacecraft.respawn.linked_ship", name, point, context);
		}
		ResourceKey<Level> dimension = context.level().dimension();
		RespawnLink link = new RespawnLink(RespawnLink.Kind.WORLD, dimension, station.gridPos(), cell, point.respawnYaw(), Optional.empty(),
			Optional.empty(), station.blockId());
		setConfig(player, link, cell);
		return linked("message.spacecraft.respawn.linked", name, point, context);
	}

	/** Lien pris ; averti si la station ne pourrait pas faire réapparaître en l'état : la mort effacerait le lien. */
	private static Component linked(String key, Component name, RespawnPoint point, GridContext context) {
		MutableComponent message = Component.translatable(key, name);
		return point.respawnAvailable(context) ? message
			: message.append(" ").append(Component.translatable("message.spacecraft.respawn.no_power").withStyle(ChatFormatting.GOLD));
	}

	/** Le joueur est-il lié à cette station ? */
	public static boolean isLinked(ServerPlayer player, SEBlockEntity station) {
		RespawnLink link = player.getAttached(ModAttachments.RESPAWN_LINK);
		GridContext context = station.gridContext();
		if (link == null || context == null || !link.stationPos().equals(station.gridPos())) {
			return false;
		}
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return link.kind() == RespawnLink.Kind.SHIP && link.ship().map(ship.getUUID()::equals).orElse(false);
		}
		return link.kind() == RespawnLink.Kind.WORLD && link.dimension() == context.level().dimension();
	}

	// --- Relocalisations (P8, lot C : scission, fusion ; P5 R8) ----------------------------------------

	/**
	 * Base devenue le vaisseau {@code ship} ({@code origin} : case du monde de son origine locale) : ses stations passent à bord, les
	 * liens les suivent.
	 */
	public static void onAssembled(ServerLevel level, ShipEntity ship, BlockPos origin) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (host == null) {
			return;
		}
		boolean noted = false;
		for (SEBlockEntity block : host.blockEntities()) {
			if (isStation(block)) {
				BlockPos local = block.gridPos();
				noted |= stationMoved(level, block, StationMoves.Place.world(level.dimension(), local.offset(origin)),
					StationMoves.Place.aboard(ship.getUUID(), local), SuitStation.arrivalCell(host.context(), local, block.getBlockState()));
			}
		}
		if (noted) {
			StationMoves.saveNow(level.getServer());
		}
	}

	/**
	 * Vaisseau {@code ship} reposé dans le monde, chaque case locale en {@code toWorld} : ses stations, relues parmi les blocs posés
	 * {@code placed}, redeviennent des stations du monde, les liens les suivent.
	 */
	public static void onDisassembled(ServerLevel level, UUID ship, LocalMapping toWorld, Iterable<BlockPos> placed) {
		LocalMapping toLocal = toWorld.inverse();
		boolean noted = false;
		for (BlockPos pos : placed) {
			if (level.getBlockEntity(pos) instanceof SEBlockEntity block && isStation(block)) {
				noted |= stationMoved(level, block, StationMoves.Place.aboard(ship, toLocal.apply(pos)), StationMoves.Place.world(level.dimension(), pos),
					SuitStation.arrivalCell(level, pos, block.getBlockState()));
			}
		}
		if (noted) {
			StationMoves.saveNow(level.getServer());
		}
	}

	/**
	 * Station convertie, de {@code from} à {@code to} ({@code cell} : sa case d'arrivée, null si tout est pris) : liens des joueurs en
	 * ligne réécrits, configuration comprise, et nouvelle place notée pour les autres. Renvoie vrai si elle l'a été : une station sans
	 * identifiant n'a jamais été choisie par personne.
	 */
	private static boolean stationMoved(ServerLevel level, SEBlockEntity station, StationMoves.Place from, StationMoves.Place to,
			@Nullable BlockPos cell) {
		StationMoves.Spot spot = spotOf(station, to, cell);
		for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
			RespawnLink link = player.getAttached(ModAttachments.RESPAWN_LINK);
			if (link == null || !StationMoves.Place.of(link).equals(from) || !isStationOf(link, station) && isElsewhere(level.getServer(), link)) {
				continue;
			}
			boolean stale = superseded(player, link);
			RespawnLink moved = link.movedTo(to, level.dimension(), spot.arrival(), spot.yaw())
				.refreshed(level.dimension(), spot.arrival(), spot.yaw(), station.blockId());
			if (stale) {
				// Un lit choisi depuis garde la main : le lien, périmé, sera retiré à la mort.
				player.setAttached(ModAttachments.RESPAWN_LINK, moved);
			} else {
				setConfig(player, moved);
			}
		}
		return note(level.getServer(), station, spot);
	}

	/** Station passée en {@code to} ; {@code cell} null (tout est pris) : la case de devant, revue à la mort et à la réapparition. */
	private static StationMoves.Spot spotOf(SEBlockEntity station, StationMoves.Place to, @Nullable BlockPos cell) {
		return new StationMoves.Spot(to, cell != null ? cell : to.pos().relative(SEBlock.facing(station.getBlockState())),
			((RespawnPoint) station).respawnYaw());
	}

	/** Note la place d'une station pour les joueurs absents ; faux si elle n'a pas d'identifiant (aucun lien ne la nomme). */
	private static boolean note(MinecraftServer server, SEBlockEntity station, StationMoves.Spot spot) {
		if (station.assignedBlockId() == 0L) {
			return false;
		}
		StationMoves.get(server).put(station.assignedBlockId(), spot);
		return true;
	}

	/** Ce bloc est-il la station même du lien, et non une autre posée à sa place ? Lien sans identifiant : n'importe quelle station. */
	private static boolean isStationOf(RespawnLink link, @Nullable BlockEntity blockEntity) {
		return isStation(blockEntity) && (link.station() == 0L || ((SEBlockEntity) blockEntity).assignedBlockId() == link.station());
	}

	/**
	 * La station du lien a-t-elle été notée ailleurs qu'à la place du lien ? Sinon, celle qui occupe cette place l'a remplacée (kit de
	 * survie meulé, salle médicale posée au même endroit) : elle convient au joueur.
	 */
	private static boolean isElsewhere(MinecraftServer server, RespawnLink link) {
		StationMoves.Spot spot = StationMoves.get(server).get(link.station());
		return spot != null && !spot.place().equals(StationMoves.Place.of(link));
	}

	private static boolean isStation(@Nullable BlockEntity blockEntity) {
		return blockEntity instanceof RespawnPoint point && point.isRespawnStation();
	}

	/**
	 * Scission ou fusion : les liens des joueurs en ligne vers une station de {@code from} passée dans {@code to}
	 * ({@code moved} : position locale de la station dans {@code from}) sont réécrits vers {@code to}, station, case
	 * d'arrivée et lacet transformés par {@code mapping} (identité pour une scission). La configuration de réapparition
	 * vanilla reste valable : la station n'a pas bougé dans le monde. Renvoie le nombre de liens réécrits. La nouvelle place est
	 * notée pour les joueurs hors ligne ({@link StationMoves}), dont le lien est résolu à leur mort ou à leur réapparition.
	 */
	public static int relocateLinks(MinecraftServer server, UUID from, ShipEntity to, Predicate<BlockPos> moved, LocalMapping mapping) {
		ShipBlockEntityHost host = to.blockEntityHost();
		if (host != null) {
			LocalMapping back = mapping.inverse();
			for (SEBlockEntity block : host.blockEntities()) {
				if (isStation(block) && moved.test(back.apply(block.gridPos()))) {
					note(server, block, spotOf(block, StationMoves.Place.aboard(to.getUUID(), block.gridPos()),
						SuitStation.arrivalCell(host.context(), block.gridPos(), block.getBlockState())));
				}
			}
		}
		int count = 0;
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			RespawnLink link = player.getAttached(ModAttachments.RESPAWN_LINK);
			if (link == null || link.kind() != RespawnLink.Kind.SHIP || !link.ship().map(from::equals).orElse(false)
				|| !moved.test(link.stationPos())) {
				continue;
			}
			player.setAttached(ModAttachments.RESPAWN_LINK, identified(player.level().getServer(),
				relocated(link, to.getUUID(), to.level().dimension(), mapping)));
			count++;
		}
		return count;
	}

	/** Lien réécrit vers une station passée d'un vaisseau à un autre par une scission ou une fusion. */
	private static RespawnLink relocated(RespawnLink link, UUID ship, ResourceKey<Level> dimension, LocalMapping mapping) {
		return link.movedTo(StationMoves.Place.aboard(ship, mapping.apply(link.stationPos())), dimension, mapping.apply(link.arrival()),
			ShipRelocations.mapYaw(mapping, link.yaw()));
	}

	/**
	 * Lien sans identifiant de station (pris avant la 0.3.0) complété si une station se voit à sa place, sinon tel quel. Fait au départ
	 * du joueur : sa station sera suivie pendant son absence.
	 */
	private static RespawnLink identified(MinecraftServer server, RespawnLink link) {
		return link.station() == 0L && stationAt(server, link) instanceof SEBlockEntity station
			? link.refreshed(link.dimension(), link.arrival(), link.yaw(), station.blockId()) : link;
	}

	/** Au départ d'un joueur : {@link #identified}. Public pour les tests. */
	public static void onLeave(ServerPlayer player) {
		RespawnLink link = player.getAttached(ModAttachments.RESPAWN_LINK);
		if (link != null && link.station() == 0L) {
			player.setAttached(ModAttachments.RESPAWN_LINK, identified(player.level().getServer(), link));
		}
	}

	/**
	 * Lien vers une station partie pendant l'absence du joueur (P8_DESIGN §6.7) : base assemblée, vaisseau reposé, scission, fusion.
	 * Sa dernière place notée ({@link StationMoves}) fait foi, même si le vaisseau ou le chunk du lien n'est pas chargé. Lien sans
	 * identifiant (d'avant la 0.3.0) : relocalisations du registre des vaisseaux, scissions et fusions seulement. Le lien suivi est
	 * réécrit. Rien à suivre, ou piste perdue : lien laissé tel quel, jugé à sa place (une station refaite au même endroit convient).
	 * Ne charge aucun chunk.
	 */
	static RespawnLink resolveRelocated(ServerPlayer player, RespawnLink link) {
		MinecraftServer server = player.level().getServer();
		RespawnLink followed = link.station() != 0L ? noted(server, link) : resolvedByRegistry(server, link, player.level().getGameTime());
		if (followed == null) {
			return link;
		}
		player.setAttached(ModAttachments.RESPAWN_LINK, followed);
		SpaceCraft.LOGGER.info("Lien de réapparition de {} : station suivie de {} à {}", player.getScoreboardName(), StationMoves.Place.of(link),
			StationMoves.Place.of(followed));
		return followed;
	}

	/**
	 * Lien à la dernière place notée de sa station ; null si elle n'a jamais changé de grille, si elle se voit à la place du lien (sa
	 * note vient alors d'une copie par commande, qui porte le même identifiant), ou si elle a disparu de la place notée.
	 */
	private static @Nullable RespawnLink noted(MinecraftServer server, RespawnLink link) {
		if (!isElsewhere(server, link) || isStationOf(link, stationAt(server, link))) {
			return null;
		}
		StationMoves.Spot spot = StationMoves.get(server).get(link.station());
		ResourceKey<Level> dimension = spot.place().dimension()
			.orElseGet(() -> dimensionOf(server, spot.place().ship().orElseThrow(), link.dimension()));
		RespawnLink moved = link.movedTo(spot.place(), dimension, spot.arrival(), spot.yaw());
		return isGone(server, moved) ? null : moved;
	}

	/** Lien sans identifiant dont la station n'est plus à bord : suivi par les relocalisations du registre ; null si rien ne s'applique. */
	private static @Nullable RespawnLink resolvedByRegistry(MinecraftServer server, RespawnLink link, long now) {
		UUID uuid = link.ship().orElse(null);
		if (uuid == null || !isGone(server, link)) {
			return null;
		}
		ShipRegistry.Resolution resolution = ShipRegistry.get(server).resolve(uuid, link.stationPos(), now);
		return resolution == null || resolution.ship().equals(uuid) ? null
			: relocated(link, resolution.ship(), dimensionOf(server, resolution.ship(), link.dimension()), resolution.mapping());
	}

	/**
	 * La station du lien n'est-elle, à coup sûr, plus à sa place ? Vaisseau déchargé mais connu, vaisseau illisible ou chunk pas chargé :
	 * on ne peut pas le dire, faux.
	 */
	private static boolean isGone(MinecraftServer server, RespawnLink link) {
		if (link.kind() == RespawnLink.Kind.WORLD) {
			ServerLevel level = server.getLevel(link.dimension());
			return level != null && SuitStation.readable(level, link.stationPos()) && !isStationOf(link, stationAt(server, link));
		}
		ShipEntity ship = loadedShip(server, link);
		return ship == null ? registeredEntry(server, link) == null : !ship.isUnreadable() && !isStationOf(link, stationAt(server, link));
	}

	/** Station posée à la place du lien, quelle qu'elle soit ; null s'il n'y en a pas, ou si on ne peut pas la lire sans rien charger. */
	private static @Nullable BlockEntity stationAt(MinecraftServer server, RespawnLink link) {
		BlockEntity found = null;
		if (link.kind() == RespawnLink.Kind.WORLD) {
			ServerLevel level = server.getLevel(link.dimension());
			found = level != null && SuitStation.readable(level, link.stationPos()) ? level.getBlockEntity(link.stationPos()) : null;
		} else if (loadedShip(server, link) instanceof ShipEntity ship && ship.blockEntityHost() instanceof ShipBlockEntityHost host) {
			found = host.get(link.stationPos());
		}
		return isStation(found) ? found : null;
	}

	/** Dimension actuelle d'un vaisseau, chargé ou connu du registre ; {@code fallback} sinon. */
	private static ResourceKey<Level> dimensionOf(MinecraftServer server, UUID uuid, ResourceKey<Level> fallback) {
		ShipEntity ship = loadedShip(server, uuid);
		ShipRegistry.Entry entry = ShipRegistry.get(server).get(uuid);
		return ship != null ? ship.level().dimension() : entry != null ? entry.dimension() : fallback;
	}

	/** Un lit, une ancre ou une commande ont-ils pris le relais du lien ? Le dernier choix l'emporte. */
	private static boolean superseded(ServerPlayer player, RespawnLink link) {
		ServerPlayer.RespawnConfig config = player.getRespawnConfig();
		return link.lastConfig().isPresent() && (config == null || !config.respawnData().globalPos().equals(link.lastConfig().get()));
	}

	/** Pose la configuration forcée sur la case d'arrivée du lien, à sa place actuelle dans le monde. */
	private static void setConfig(ServerPlayer player, RespawnLink link) {
		if (link.kind() == RespawnLink.Kind.WORLD) {
			setConfig(player, link, link.arrival());
			return;
		}
		ShipEntity ship = loadedShip(player.level().getServer(), link);
		ShipTransform pose = ship != null ? ship.getTransform() : registeredPose(player.level().getServer(), link);
		if (pose != null) {
			setConfig(player, link, worldCell(pose, link.arrival()));
		} else {
			player.setAttached(ModAttachments.RESPAWN_LINK, link);
		}
	}

	/** Pose la configuration forcée sur {@code worldCell} et mémorise le lien avec cette configuration. */
	private static void setConfig(ServerPlayer player, RespawnLink link, BlockPos worldCell) {
		ResourceKey<Level> dimension = link.dimension();
		float yaw = link.yaw();
		if (link.kind() == RespawnLink.Kind.SHIP) {
			ShipEntity ship = loadedShip(player.level().getServer(), link);
			ShipTransform pose = ship != null ? ship.getTransform() : registeredPose(player.level().getServer(), link);
			if (pose != null) {
				yaw = AttachFrames.yawOf(AttachFrames.worldView(pose.rotation(), link.yaw(), 0.0F));
			}
		}
		player.setRespawnPosition(new ServerPlayer.RespawnConfig(LevelData.RespawnData.of(dimension, worldCell, yaw, 0.0F), true), false);
		player.setAttached(ModAttachments.RESPAWN_LINK, link.withLastConfig(GlobalPos.of(dimension, worldCell)));
	}

	/** Case du monde qui contient le milieu du bas de la case locale {@code cell} (pieds du joueur à bord). */
	private static BlockPos worldCell(ShipTransform pose, BlockPos cell) {
		return BlockPos.containing(pose.toWorld(new Vec3(cell.getX() + 0.5, cell.getY() + 0.05, cell.getZ() + 0.5)));
	}

	private static Vec3 localFeet(BlockPos cell) {
		return new Vec3(cell.getX() + 0.5, cell.getY(), cell.getZ() + 0.5);
	}

	// --- Mort ------------------------------------------------------------------------------------------

	/**
	 * À la mort : lien périmé retiré ; station du monde vérifiée ; à bord, configuration reposée à la position monde
	 * actuelle (vaisseau chargé) ou connue (registre). Public pour les tests.
	 */
	public static void prepareRespawn(ServerPlayer player) {
		RespawnLink link = player.getAttached(ModAttachments.RESPAWN_LINK);
		if (link == null) {
			return;
		}
		if (superseded(player, link)) {
			player.removeAttached(ModAttachments.RESPAWN_LINK);
			return;
		}
		MinecraftServer server = player.level().getServer();
		// Station partie avec une scission, une fusion, un assemblage ou un désassemblage : le lien la suit.
		link = resolveRelocated(player, link);
		if (link.kind() == RespawnLink.Kind.WORLD) {
			ServerLevel level = server.getLevel(link.dimension());
			if (level == null || !SuitStation.readable(level, link.stationPos())) {
				// Station pas relisible : revue à la réapparition, qui charge son chunk.
				setConfig(player, link);
				return;
			}
			BlockEntity station = level.getBlockEntity(link.stationPos());
			if (!available(station)) {
				unavailable(player);
			} else if (!mayUse(player, station)) {
				revoked(player);
			} else {
				// La case du lien a pu être bouchée depuis (bloc posé devant la station) : celle d'aujourd'hui.
				setConfig(player, atStation(level, link, station));
			}
			return;
		}
		ShipEntity ship = loadedShip(server, link);
		if (ship != null) {
			ShipBlockEntityHost host = ship.blockEntityHost();
			SEBlockEntity station = host != null ? host.get(link.stationPos()) : null;
			if (!available(station) || !(station instanceof RespawnPoint point)) {
				unavailable(player);
				return;
			}
			if (!mayUse(player, station)) {
				revoked(player);
				return;
			}
			BlockPos cell = point.respawnCell(host.context());
			if (cell == null) {
				unavailable(player);
				return;
			}
			RespawnLink updated = link.refreshed(ship.level().dimension(), cell, point.respawnYaw(), station.blockId());
			setConfig(player, updated, worldCell(ship.getTransform(), cell));
			return;
		}
		ShipRegistry.Entry entry = registeredEntry(server, link);
		if (entry == null) {
			unavailable(player);
			return;
		}
		// Vaisseau déchargé : on fait confiance au registre (la station n'est pas relisible).
		RespawnLink updated = link.refreshed(entry.dimension(), link.arrival(), link.yaw(), link.station());
		setConfig(player, updated, worldCell(entry.transform(), link.arrival()));
	}

	/**
	 * La station peut-elle accueillir une réapparition ? Station du monde encore sans grille (vaisseau reposé contre une base, chunk
	 * voisin d'une base déjà chargée : sa grille n'est refaite que quelques ticks plus tard) : son énergie n'est pas lisible, on fait
	 * confiance au lien au lieu de l'effacer pour de bon, comme pour une construction chargée en partie.
	 */
	private static boolean available(@Nullable BlockEntity blockEntity) {
		if (!isStation(blockEntity)) {
			return false;
		}
		SEBlockEntity station = (SEBlockEntity) blockEntity;
		GridContext context = station.gridContext();
		// Sans grille, le drapeau de la station n'est pas encore recalculé : son intégrité est lue dans le chunk.
		return (context != null ? ((RespawnPoint) station).respawnAvailable(context) : station.getLevel() instanceof ServerLevel level
			&& ConstructionAccess.isFunctional(station.getBlockState(), ChunkConstructionStore.get(level, station.gridPos())))
			&& arrivalOf(station) != null;
	}

	/** Case d'arrivée actuelle d'une station ; lue dans le monde si elle n'a pas encore de grille. Null s'il n'y a pas de place. */
	private static @Nullable BlockPos arrivalOf(SEBlockEntity station) {
		GridContext context = station.gridContext();
		if (context != null) {
			return ((RespawnPoint) station).respawnCell(context);
		}
		return station.getLevel() instanceof ServerLevel level && !station.isRemoved()
			? SuitStation.arrivalCell(level, station.gridPos(), station.getBlockState()) : null;
	}

	/**
	 * Lien du monde remis à la case d'arrivée et au lacet actuels de sa station, jugée disponible ({@link #available}). Case dans un
	 * chunk pas chargé : celle du lien est gardée, la nouvelle n'a pas pu être lue.
	 */
	private static RespawnLink atStation(ServerLevel level, RespawnLink link, BlockEntity blockEntity) {
		SEBlockEntity station = (SEBlockEntity) blockEntity;
		BlockPos cell = arrivalOf(station);
		return link.refreshed(link.dimension(), SuitStation.readable(level, cell) ? cell : link.arrival(), ((RespawnPoint) station).respawnYaw(),
			station.blockId());
	}

	private static void unavailable(ServerPlayer player) {
		player.setRespawnPosition(null, false);
		player.removeAttached(ModAttachments.RESPAWN_LINK);
		player.sendSystemMessage(Component.translatable("message.spacecraft.respawn.lost"));
	}

	/**
	 * Le joueur a-t-il encore accès à la station (audit du 2026-12-05, 2.H2) : propriétaire (poseur ; à bord, celui du
	 * vaisseau), son équipe ou son groupe, opérateur ({@link AccessRules#mayAccess}) ; station publique ou protection inactive :
	 * oui. Le lien se prend par le menu de la station, réservé aux mêmes ; un joueur exclu du groupe depuis ne doit plus
	 * réapparaître dans la base ou le vaisseau scellé de son ancien allié.
	 */
	private static boolean mayUse(ServerPlayer player, @Nullable BlockEntity station) {
		return !(station instanceof SEBlockEntity block) || AccessRules.mayAccess(player, AccessRules.ownerOf(block), AccessRules.ownerNameOf(block));
	}

	/** Accès perdu à la mort : lien rompu et configuration forcée retirée, message. */
	private static void revoked(ServerPlayer player) {
		player.setRespawnPosition(null, false);
		player.removeAttached(ModAttachments.RESPAWN_LINK);
		player.sendSystemMessage(Component.translatable(REVOKED_MESSAGE));
	}

	// --- Réapparition ----------------------------------------------------------------------------------

	/** Après la réapparition (nouvelle instance du joueur) ; public pour les tests. */
	public static void afterRespawn(ServerPlayer player) {
		RespawnLink saved = player.getAttached(ModAttachments.RESPAWN_LINK);
		if (saved == null) {
			return;
		}
		MinecraftServer server = player.level().getServer();
		RespawnLink link = resolveRelocated(player, saved);
		if (link.kind() == RespawnLink.Kind.WORLD) {
			respawnInWorld(player, link, link != saved);
			return;
		}
		if (link != saved || player.getRespawnConfig() == null) {
			// Station suivie, ou configuration oubliée par vanilla (case du monde prise) : reposée, sinon la mort suivante croirait qu'un lit
			// a pris le relais et retirerait le lien.
			setConfig(player, link);
		}
		Vec3 feet = localFeet(link.arrival());
		ShipEntity ship = loadedShip(server, link);
		if (ship != null) {
			ShipBlockEntityHost host = ship.blockEntityHost();
			SEBlockEntity station = host != null ? host.get(link.stationPos()) : null;
			if (!available(station)) {
				// Station meulée (ou hors service) entre la mort et la réapparition : pas sur l'ancienne case du vaisseau.
				lostAtRespawn(player, "message.spacecraft.respawn.lost");
				return;
			}
			if (!mayUse(player, station)) {
				lostAtRespawn(player, REVOKED_MESSAGE);
				return;
			}
		}
		if (ship != null && ship.blockEntityHost() != null && ship.blockEntityHost().get(link.stationPos()) instanceof RespawnPoint point) {
			float yaw = point.respawnYaw();
			RespawnLink current = link.refreshed(ship.level().dimension(), link.arrival(), yaw, link.station());
			if (ServerShipAttachments.restoreChecked(player)) {
				ServerShipAttachments.RestorePlace place = stationPlace(player, ship, current, true);
				if (place.verdict() == CarrySweep.Restore.SAFE) {
					arriveAboard(player, ship, place);
					setConfig(player, current, worldCell(ship.getTransform(), link.arrival()));
				} else if (place.verdict() == CarrySweep.Restore.UNSAFE) {
					blockedAtRespawn(player);
				} else {
					// Trop de chunks à charger sur le champ autour des cases : attente au point d'apparition, comme un vaisseau déchargé.
					holdAndRestore(player, current, ship.level().dimension(), ship.position());
				}
				return;
			}
			if (ship.level() != player.level()) {
				Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
				sendTo(player, new TeleportTransition((ServerLevel) ship.level(), world, Vec3.ZERO, player.getYRot(), 0.0F, TeleportTransition.DO_NOTHING));
			}
			Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
			Vec3 view = AttachFrames.worldView(ship.getTransform().rotation(), yaw, 0.0F);
			player.connection.teleport(world.x, world.y, world.z, AttachFrames.yawOf(view), AttachFrames.pitchOf(view));
			if (!SafeArrival.attach(player, ship, feet, yaw, 0.0F, Vec3.ZERO, false, SafeArrival.Cause.RESPAWN)) {
				SpaceCraft.LOGGER.warn("Réapparition de {} à bord du vaisseau {} : attache refusée en {}", player.getScoreboardName(), ship.getId(), feet);
			}
			setConfig(player, current, worldCell(ship.getTransform(), link.arrival()));
			return;
		}
		ShipRegistry.Entry entry = registeredEntry(server, link);
		ServerLevel level = entry != null ? server.getLevel(entry.dimension()) : null;
		if (entry == null || level == null) {
			// Vaisseau disparu entre la mort et la réapparition : pas dans le vide, à son ancienne place.
			lostAtRespawn(player, "message.spacecraft.respawn.lost");
			return;
		}
		if (ServerShipAttachments.restoreChecked(player)) {
			holdAndRestore(player, link, entry.dimension(), entry.position());
			return;
		}
		// Vaisseau déchargé : au point connu (le vaisseau se charge avec le joueur), puis restauration en attente.
		Vec3 world = AttachFrames.worldPosition(entry.transform(), feet, player.getEyeHeight());
		if (player.level() != level || player.position().distanceToSqr(world) > 4.0) {
			sendTo(player, new TeleportTransition(level, world, Vec3.ZERO, player.getYRot(), 0.0F, TeleportTransition.DO_NOTHING));
		}
		player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(link.ship().orElseThrow(), feet, link.yaw(), 0.0F));
		// Le vaisseau chargé, l'accès à la station est revu avant l'attache (audit du 2026-12-05, 2.H2) : le propriétaire n'est
		// connu qu'avec l'entité.
		RespawnLink pending = link;
		ServerShipAttachments.beginRestore(player, SHIP_RESTORE_TIMEOUT, loaded -> mayUseAboard(player, loaded, pending),
			() -> lostAtRespawn(player, REVOKED_MESSAGE));
	}

	/**
	 * Réapparition à une station du monde : vanilla vient d'y placer le joueur, on revoit la station. Son chunk est lu même s'il n'est
	 * pas chargé : vanilla n'a chargé que celui de la case d'arrivée, qui peut être le voisin. Le joueur est amené ici si la station
	 * vient d'être retrouvée ailleurs ({@code moved}), ou si vanilla a trouvé la case du lien prise (station pas chargée à la mort) et a
	 * oublié la configuration, alors que la station a une autre case libre.
	 */
	private static void respawnInWorld(ServerPlayer player, RespawnLink link, boolean moved) {
		ServerLevel level = player.level().getServer().getLevel(link.dimension());
		if (level == null) {
			return;
		}
		BlockEntity station = level.getBlockEntity(link.stationPos());
		if (isStation(station)) {
			// Case de devant lue pour de bon, et non tenue pour libre.
			level.getChunkAt(link.stationPos().relative(SEBlock.facing(station.getBlockState())));
		}
		if (!available(station)) {
			// Station disparue entre la mort et la réapparition : point d'apparition du monde.
			lostAtRespawn(player, "message.spacecraft.respawn.lost");
		} else if (!mayUse(player, station)) {
			// Accès perdu (station déchargée à la mort, revue ici : le joueur vient d'y être placé).
			lostAtRespawn(player, REVOKED_MESSAGE);
		} else if (moved || player.getRespawnConfig() == null) {
			RespawnLink current = atStation(level, link, station);
			setConfig(player, current);
			BlockPos cell = current.arrival();
			sendTo(player, new TeleportTransition(level, new Vec3(cell.getX() + 0.5, cell.getY() + 0.1, cell.getZ() + 0.5), Vec3.ZERO, current.yaw(),
				0.0F, TeleportTransition.DO_NOTHING));
		}
	}

	/**
	 * Place de réapparition à bord (audit du 2026-12-05, 1.H2, cinquième passage) : la case d'arrivée du lien, puis les autres cases
	 * voisines de la station par une face (côtés, dessus ; de toutes ses cases si elle en a plusieurs, jamais l'une d'elles), dans les
	 * limites des blocs du vaisseau ; la première joignable depuis la station ({@link CarrySweep#stationPlace}), regard vers elle. En attente ({@code NOT_LOADED}) si aucune n'est sûre et qu'il manque
	 * des chunks autour de l'une d'elles ; refusée si toutes le sont. Public pour les tests.
	 */
	public static ServerShipAttachments.RestorePlace stationPlace(ServerPlayer player, ShipEntity ship, RespawnLink link, boolean load) {
		BlockPos station = link.stationPos();
		boolean waiting = false;
		List<BlockPos> stationCells = SuitStation.stationCells(ship.getBlockState(station), station);
		for (Candidate candidate : candidateCells(stationCells, link.arrival())) {
			BlockPos cell = candidate.cell();
			boolean arrival = cell.equals(link.arrival());
			CarrySweep.Restore verdict = CarrySweep.stationPlace(player, ship, candidate.against(), cell, !arrival, load).verdict();
			if (verdict == CarrySweep.Restore.SAFE) {
				float yaw = arrival ? link.yaw() : yawToward(candidate.against(), cell);
				return new ServerShipAttachments.RestorePlace(verdict, localFeet(cell), yaw, 0.0F);
			}
			waiting |= verdict == CarrySweep.Restore.NOT_LOADED;
		}
		return ServerShipAttachments.RestorePlace.of(waiting ? CarrySweep.Restore.NOT_LOADED : CarrySweep.Restore.UNSAFE);
	}

	/** Case où essayer de réapparaître et case de la station contre laquelle elle est. */
	private record Candidate(BlockPos cell, BlockPos against) {
	}

	/**
	 * Case d'arrivée, puis les autres cases voisines de la station ({@code station} : ses cases, la principale d'abord) par un côté, puis par
	 * le dessus ; jamais une case de la station.
	 */
	private static List<Candidate> candidateCells(List<BlockPos> station, BlockPos arrival) {
		List<Candidate> candidates = new ArrayList<>(5 * station.size());
		Set<BlockPos> seen = new HashSet<>(station);
		if (seen.add(arrival)) {
			BlockPos against = station.getFirst();
			for (BlockPos own : station) {
				if (own.distManhattan(arrival) == 1) {
					against = own;
					break;
				}
			}
			candidates.add(new Candidate(arrival, against));
		}
		for (BlockPos own : station) {
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				addCandidate(candidates, seen, own.relative(direction), own);
			}
		}
		for (BlockPos own : station) {
			addCandidate(candidates, seen, own.above(), own);
		}
		return candidates;
	}

	private static void addCandidate(List<Candidate> candidates, Set<BlockPos> seen, BlockPos cell, BlockPos against) {
		if (seen.add(cell)) {
			candidates.add(new Candidate(cell, against));
		}
	}

	/** Lacet local qui regarde la station depuis la case {@code cell} (case du dessus : vers le nord). */
	private static float yawToward(BlockPos station, BlockPos cell) {
		int dx = station.getX() - cell.getX();
		int dz = station.getZ() - cell.getZ();
		return dx == 0 && dz == 0 ? 0.0F : Direction.getNearest(dx, 0, dz, Direction.NORTH).toYRot();
	}

	/** Téléportation à la place jugée sûre à bord, puis attache imposée. */
	private static void arriveAboard(ServerPlayer player, ShipEntity ship, ServerShipAttachments.RestorePlace place) {
		ShipTransform pose = ship.getTransform();
		Vec3 world = AttachFrames.worldPosition(pose, place.feet(), player.getEyeHeight());
		Vec3 view = AttachFrames.worldView(pose.rotation(), place.yaw(), place.pitch());
		ServerPlayer arrived = player;
		if (ship.level() != player.level()) {
			arrived = player.teleport(new TeleportTransition((ServerLevel) ship.level(), world, Vec3.ZERO, AttachFrames.yawOf(view),
				AttachFrames.pitchOf(view), TeleportTransition.DO_NOTHING));
		}
		if (arrived == null) {
			return;
		}
		arrived.connection.teleport(world.x, world.y, world.z, AttachFrames.yawOf(view), AttachFrames.pitchOf(view));
		if (!SafeArrival.attach(arrived, ship, place.feet(), place.yaw(), place.pitch(), Vec3.ZERO, false, SafeArrival.Cause.RESPAWN)) {
			SpaceCraft.LOGGER.warn("Réapparition de {} à bord du vaisseau {} : attache refusée en {}", arrived.getScoreboardName(), ship.getId(),
				place.feet());
		}
	}

	/**
	 * Aucune place joignable autour de la station : réapparition au point d'apparition du monde, message ; le lien reste (le
	 * vaisseau peut repartir de là où il est garé).
	 */
	private static void blockedAtRespawn(ServerPlayer player) {
		SpaceCraft.LOGGER.warn("Réapparition de {} : aucune place joignable autour de sa station à bord, point d'apparition du monde",
			player.getScoreboardName());
		sendTo(player, TeleportTransition.createDefault(player, TeleportTransition.DO_NOTHING));
		player.sendSystemMessage(Component.translatable(BLOCKED_MESSAGE));
	}

	/**
	 * Réapparition contrôlée à bord d'un vaisseau déchargé, ou dont les cases attendent des chunks : le joueur attend au point
	 * d'apparition du monde (jamais à la case d'arrivée avant le verdict), le vaisseau chargé par un ticket près de
	 * {@code shipPosition} dans {@code dimension} ; place jugée ({@link #stationPlace}), téléportation et attache ; refusée, le joueur
	 * reste au point d'apparition (message {@code respawn.blocked}) ; accès revu avant (2.H2).
	 */
	private static void holdAndRestore(ServerPlayer player, RespawnLink link, ResourceKey<Level> dimension, Vec3 shipPosition) {
		sendTo(player, TeleportTransition.createDefault(player, TeleportTransition.DO_NOTHING));
		player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(link.ship().orElseThrow(), localFeet(link.arrival()), link.yaw(), 0.0F));
		RespawnLink pending = link;
		ServerShipAttachments.beginRestore(player, SHIP_RESTORE_TIMEOUT, loaded -> mayUseAboard(player, loaded, pending),
			() -> lostAtRespawn(player, REVOKED_MESSAGE), new ServerShipAttachments.RemoteRestore(dimension, shipPosition,
				(target, ship, load) -> stationPlace(target, ship, pending, load), () -> {
					SpaceCraft.LOGGER.warn("Réapparition de {} : aucune place joignable autour de sa station à bord", player.getScoreboardName());
					player.sendSystemMessage(Component.translatable(BLOCKED_MESSAGE));
				}, true));
	}

	/**
	 * Reconnexion (audit du 2026-12-05, 2.H2) : garde de la restauration à bord du vaisseau {@code ship} si le lien de
	 * réapparition du joueur vise ce vaisseau — mort à bord d'un vaisseau déchargé puis déconnecté avant son chargement, ou
	 * simplement déconnecté à bord du vaisseau de sa station : l'accès à la station est revu sur le vaisseau chargé, avant
	 * l'attache. Null si le lien ne vise pas ce vaisseau (reconnexion ordinaire). Refusée : {@link #revokedAtRestore}.
	 */
	public static @Nullable Predicate<ShipEntity> restoreGuard(ServerPlayer player, UUID ship) {
		RespawnLink link = player.getAttached(ModAttachments.RESPAWN_LINK);
		if (link == null || link.kind() != RespawnLink.Kind.SHIP || !link.ship().map(ship::equals).orElse(false)) {
			return null;
		}
		return loaded -> mayUseAboard(player, loaded, link);
	}

	/** Accès perdu, vu à la restauration d'une reconnexion : lien rompu, joueur au point d'apparition du monde, message. */
	public static void revokedAtRestore(ServerPlayer player) {
		lostAtRespawn(player, REVOKED_MESSAGE);
	}

	/** Accès du joueur à la station du lien à bord du vaisseau chargé {@code ship} (station absente : la règle du vaisseau). */
	private static boolean mayUseAboard(ServerPlayer player, ShipEntity ship, RespawnLink link) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		SEBlockEntity station = host != null ? host.get(link.stationPos()) : null;
		return station != null ? mayUse(player, station) : AccessRules.mayAccess(player, ship.owner(), ship.ownerName());
	}

	/**
	 * Téléporte le joueur qui réapparaît. La connexion porte encore l'ancien joueur, mort, jusqu'au retour de
	 * {@code PlayerList#respawn} : c'est lui que la téléportation déplace, et la nouvelle instance resterait là où vanilla l'a posée
	 * jusqu'à la confirmation du client. Elle est donc placée ici : l'attente d'un vaisseau déchargé protège le joueur là où il attend,
	 * et les chunks se chargent autour de sa destination, non du point choisi par vanilla.
	 */
	private static void sendTo(ServerPlayer player, TeleportTransition place) {
		ServerPlayer arrived = player.teleport(place);
		if (arrived != null) {
			arrived.snapTo(place.position(), place.yRot(), place.xRot());
			arrived.level().getChunkSource().move(arrived);
		}
	}

	/**
	 * Station perdue (ou accès perdu) entre la mort et la réapparition : lien et configuration forcée retirés (la mort suivante
	 * ne ramène pas sur cette case), joueur au point d'apparition normal, message {@code key}.
	 */
	private static void lostAtRespawn(ServerPlayer player, String key) {
		player.removeAttached(ModAttachments.RESPAWN_LINK);
		player.setRespawnPosition(null, false);
		sendTo(player, TeleportTransition.createDefault(player, TeleportTransition.DO_NOTHING));
		player.sendSystemMessage(Component.translatable(key));
	}

	private static @Nullable ShipEntity loadedShip(MinecraftServer server, RespawnLink link) {
		UUID uuid = link.ship().orElse(null);
		return uuid == null ? null : loadedShip(server, uuid);
	}

	private static @Nullable ShipEntity loadedShip(MinecraftServer server, UUID uuid) {
		for (ServerLevel level : server.getAllLevels()) {
			if (level.getEntity(uuid) instanceof ShipEntity ship && !ship.isRemoved()) {
				return ship;
			}
		}
		return null;
	}

	private static ShipRegistry.@Nullable Entry registeredEntry(MinecraftServer server, RespawnLink link) {
		return link.ship().map(uuid -> ShipRegistry.get(server).get(uuid)).orElse(null);
	}

	private static @Nullable ShipTransform registeredPose(MinecraftServer server, RespawnLink link) {
		ShipRegistry.Entry entry = registeredEntry(server, link);
		return entry != null ? entry.transform() : null;
	}
}
