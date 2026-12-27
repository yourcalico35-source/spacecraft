package com.spacecraft.ship.limit;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.grid.staticgrid.StaticGridBases;
import com.spacecraft.logic.Crew;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.interact.HeldContents;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.joint.WorldJointLink;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Ce que supprime {@code /spacecraft ship limit delete} ({@link GridDeletion}), selon la règle du compte « un groupe = une grille »
 * ({@link ShipLimits}) : le vaisseau ou la base, et les têtes de rotor, de charnière et de piston montées dessus, chaînes comprises
 * (seules, elles compteraient aussitôt). Jamais un vaisseau amarré par connecteur, train ou aimant ; une tête que porte aussi une
 * autre grille reste à celle-ci. D'une base, seuls partent les blocs du mod ({@link #removed}) : les blocs de Minecraft et des autres
 * mods qui la touchent (une maison, un coffre et son contenu) restent en place, et ne comptent plus sans elle. Un vaisseau et une tête
 * partent toujours entiers.
 *
 * <p>Lecture seule, sans rien charger : ce qui manque est donné par {@link #missing} (chunks où attendre un vaisseau ou la base) et
 * {@link #frontier} (chunks où la base continue peut-être). Fil du serveur.
 */
final class DeletionGroup {
	/** Un chunk d'une dimension. */
	record Place(ResourceKey<Level> dimension, long chunk) {
		static Place of(ResourceKey<Level> dimension, BlockPos pos) {
			return new Place(dimension, ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4));
		}
	}

	/**
	 * Examen d'un groupe complet : {@code refusal}, pourquoi le joueur ne peut pas le supprimer (null : il le peut) ; blocs retirés, et
	 * objets perdus avec eux ; {@code kept}, des blocs de la base restent en place.
	 */
	record Inspection(@Nullable Component refusal, int blocks, boolean kept, long items) {
	}

	static final String REFUSED = "message.spacecraft.ship.limit.delete.refused.";

	/** Base du monde ({@code null} : un vaisseau) : son niveau, un de ses blocs, sa grille (null : pas chargée). */
	final @Nullable ServerLevel level;
	final @Nullable BlockPos anchor;
	final StaticGridBases.@Nullable Site site;
	/** Vaisseaux chargés du groupe : le vaisseau désigné d'abord, puis les têtes, chacune après ce qui la porte. */
	final List<ShipEntity> ships;
	final Set<Place> missing;
	final Set<Place> frontier;
	/** Tout est chargé, mais pas encore prêt (entités en lecture, grille à refaire). */
	private final boolean waiting;
	/** Cases de la base à retirer (ses blocs du mod, armure comprise), relevées par {@link #inspect}. */
	final LongOpenHashSet removed = new LongOpenHashSet();
	/** Block entities de ces cases, par position. */
	final Long2ObjectLinkedOpenHashMap<BlockEntity> worldBlockEntities = new Long2ObjectLinkedOpenHashMap<>();

	private DeletionGroup(@Nullable ServerLevel level, @Nullable BlockPos anchor, StaticGridBases.@Nullable Site site, List<ShipEntity> ships,
		Set<Place> missing, Set<Place> frontier, boolean waiting) {
		this.level = level;
		this.anchor = anchor;
		this.site = site;
		this.ships = ships;
		this.missing = missing;
		this.frontier = frontier;
		this.waiting = waiting;
	}

	/** Tout le groupe est chargé et à jour : il peut être examiné, puis supprimé. */
	boolean complete() {
		return missing.isEmpty() && frontier.isEmpty() && !waiting;
	}

	/** Têtes d'articulation du groupe. */
	int heads() {
		return level == null ? Math.max(0, ships.size() - 1) : ships.size();
	}

	/**
	 * Groupe de la grille {@code target}, ou null si elle n'existe plus (absente des registres). {@code absent} : chunks qui
	 * n'existent pas sur le disque, où la base ne peut pas continuer.
	 */
	static @Nullable DeletionGroup find(MinecraftServer server, GridIds.Target target, Set<Place> absent) {
		Set<Place> missing = new LinkedHashSet<>();
		Set<Place> frontier = new LinkedHashSet<>();
		boolean waiting = false;
		ServerLevel level = null;
		BlockPos anchor = null;
		StaticGridBases.Site site = null;
		Search search;
		if (target instanceof GridIds.Target.Base(long id)) {
			BaseRegistry.Base base = BaseRegistry.get(server).get(id);
			level = base == null ? null : server.getLevel(base.dimension());
			if (level == null) {
				return null;
			}
			anchor = base.anchor();
			Place home = Place.of(base.dimension(), anchor);
			unloaded(level, base.chunks(), absent, frontier);
			if (level.getChunkSource().getChunkNow(anchor.getX() >> 4, anchor.getZ() >> 4) == null) {
				frontier.remove(home);
				missing.add(home);
			} else {
				site = StaticGridBases.siteAt(level, anchor);
				if (site == null) {
					waiting = true;
				} else {
					unloaded(level, site.frontier(), absent, frontier);
					waiting = !site.settled();
				}
			}
			search = new Search(server, null, level, site);
		} else {
			UUID ship = ((GridIds.Target.Ship) target).ship();
			if (loaded(server, ship) == null && ShipRegistry.get(server).get(ship) == null) {
				return null;
			}
			search = new Search(server, ship, null, null);
		}
		List<ShipEntity> ships = search.run(missing);
		return new DeletionGroup(level, anchor, site, ships, missing, frontier, waiting);
	}

	/** Ajoute à {@code out} les chunks de {@code chunks} qui ne sont pas chargés et existent peut-être. */
	private static void unloaded(ServerLevel level, Iterable<Long> chunks, Set<Place> absent, Set<Place> out) {
		for (long chunk : chunks) {
			Place place = new Place(level.dimension(), chunk);
			if (level.getChunkSource().getChunkNow(ChunkPos.getX(chunk), ChunkPos.getZ(chunk)) == null && !absent.contains(place)) {
				out.add(place);
			}
		}
	}

	/** Vaisseau chargé, copie valide, dans n'importe quelle dimension, ou null. */
	static @Nullable ShipEntity loaded(MinecraftServer server, UUID ship) {
		for (ServerLevel level : server.getAllLevels()) {
			if (level.getEntity(ship) instanceof ShipEntity found && !found.isRemoved() && !found.isStaleCopy()) {
				return found;
			}
		}
		return null;
	}

	/** Parcours du groupe, de ce qui porte vers les têtes. */
	private record Search(MinecraftServer server, @Nullable UUID root, @Nullable ServerLevel level, StaticGridBases.@Nullable Site site) {
		/** Vaisseaux chargés du groupe ; ceux qui ne le sont pas ajoutent leur chunk à {@code missing}. */
		List<ShipEntity> run(Set<Place> missing) {
			Set<UUID> left = new HashSet<>();
			while (true) {
				Map<UUID, ShipEntity> found = reach(left, missing);
				if (!missing.isEmpty() || !leaveShared(found, left)) {
					return new ArrayList<>(found.values());
				}
			}
		}

		/** Têtes de {@code found} que porte aussi une grille hors du groupe : ajoutées à {@code left}. Vrai s'il y en a. */
		private boolean leaveShared(Map<UUID, ShipEntity> found, Set<UUID> left) {
			boolean changed = false;
			for (ShipEntity head : found.values()) {
				if (head.getUUID().equals(root)) {
					continue;
				}
				for (DockLink link : head.dock().links()) {
					if (link.kind() == DockLink.Kind.JOINT && link.joint() != null && !link.joint().base() && !inside(link.other(), found)) {
						changed |= left.add(head.getUUID());
					}
				}
			}
			return changed;
		}

		private boolean inside(Endpoint carrier, Map<UUID, ShipEntity> found) {
			return switch (carrier) {
				case Endpoint.ShipEndpoint(UUID ship) -> found.containsKey(ship);
				case Endpoint.WorldEndpoint(ResourceKey<Level> dimension, BlockPos pos) -> site != null && level.dimension().equals(dimension)
					&& site.members().contains(pos.asLong());
			};
		}

		private Map<UUID, ShipEntity> reach(Set<UUID> left, Set<Place> missing) {
			Map<UUID, ShipEntity> found = new LinkedHashMap<>();
			Deque<ShipEntity> queue = new ArrayDeque<>();
			if (root != null) {
				ShipEntity ship = loaded(server, root);
				if (ship == null) {
					await(root, missing);
				} else {
					found.put(root, ship);
					queue.add(ship);
				}
			} else if (site != null) {
				for (SEBlockEntity blockEntity : site.blockEntities()) {
					WorldJointLink link = blockEntity instanceof JointBaseBlockEntity base ? base.worldLink() : null;
					if (link != null) {
						head(link.ship(), new Endpoint.WorldEndpoint(level.dimension(), blockEntity.gridPos()), blockEntity.gridPos(), left, found,
							queue, missing);
					}
				}
			}
			while (!queue.isEmpty()) {
				ShipEntity ship = queue.poll();
				if (ship.isUnreadable()) {
					continue;
				}
				for (DockLink link : ship.dock().links()) {
					UUID head = link.kind() == DockLink.Kind.JOINT && link.joint() != null && link.joint().base() ? link.other().shipOrNull() : null;
					if (head != null) {
						head(head, new Endpoint.ShipEndpoint(ship.getUUID()), link.selfPos(), left, found, queue, missing);
					}
				}
			}
			return found;
		}

		/**
		 * Tête {@code head} liée à la base d'articulation {@code pos} de {@code carrier} : du groupe si elle porte le lien réciproque
		 * (sinon le lien est périmé) ; pas chargée, elle est attendue si le registre la connaît.
		 */
		private void head(UUID head, Endpoint carrier, BlockPos pos, Set<UUID> left, Map<UUID, ShipEntity> found, Deque<ShipEntity> queue,
			Set<Place> missing) {
			if (left.contains(head) || found.containsKey(head)) {
				return;
			}
			ShipEntity ship = loaded(server, head);
			if (ship == null) {
				await(head, missing);
			} else if (ship.isUnreadable() || isHeadOf(ship, carrier, pos)) {
				found.put(head, ship);
				queue.add(ship);
			}
		}

		private void await(UUID ship, Set<Place> missing) {
			ShipRegistry.Entry entry = ShipRegistry.get(server).get(ship);
			if (entry != null) {
				missing.add(Place.of(entry.dimension(), BlockPos.containing(entry.position())));
			}
		}

		private static boolean isHeadOf(ShipEntity ship, Endpoint carrier, BlockPos pos) {
			for (DockLink link : ship.dock().links()) {
				if (link.kind() == DockLink.Kind.JOINT && link.joint() != null && !link.joint().base() && link.otherPos().equals(pos)
					&& link.other().equals(carrier)) {
					return true;
				}
			}
			return false;
		}
	}

	// --- Examen -----------------------------------------------------------------------------------------------------

	/**
	 * Contrôles d'un groupe complet, au nom de son propriétaire {@code player} (déjà vérifié par le compte). Refusé si une tête est à
	 * quelqu'un d'autre, si un joueur est à bord ou tout près, si un bloc fonctionnel ou un conteneur a été posé par un joueur hors de
	 * son équipage, si un contenu n'est à personne de connu ({@link #refuseBlock}) ou n'est pas lisible. Pour une base, seuls comptent
	 * les blocs retirés ({@link #removed}), et un mod de protection, le point d'apparition ou la bordure du monde qui en protège un seul
	 * les garde tous ; un vaisseau s'efface où qu'il soit posé. Un bloc sans poseur connu et vide (armure comprise) suit la grille. Rien
	 * n'est modifié.
	 */
	Inspection inspect(ServerPlayer player) {
		Tally tally = new Tally();
		Component refusal = refuse(player, tally);
		return new Inspection(refusal, tally.blocks, tally.kept, tally.items);
	}

	private static final class Tally {
		int blocks;
		boolean kept;
		long items;
	}

	/** Objets que contient ce bloc. */
	private static long contents(BlockEntity blockEntity) {
		long items = 0L;
		if (blockEntity instanceof Container container) {
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				items += container.getItem(slot).getCount();
			}
			return items;
		}
		for (ItemStack stack : HeldContents.peek(blockEntity)) {
			items += stack.getCount();
		}
		return items;
	}

	private @Nullable Component refuse(ServerPlayer player, Tally tally) {
		MinecraftServer server = player.level().getServer();
		if (!player.mayBuild()) {
			return refused("mode", "Votre mode de jeu ne permet pas de casser des blocs : rien n'est supprimé");
		}
		if (site != null && site.truncated()) {
			return refused("too_big", "Cette base est trop grande pour être supprimée d'un coup : séparez-la d'abord en deux");
		}
		for (ShipEntity ship : ships) {
			if (ship.isUnreadable()) {
				return refused("unreadable", "Le contenu de cette grille est illisible (mod manquant ou version plus récente) : rien n'est supprimé");
			}
			if (ShipRegistry.get(server).isTransitPending(ship.getUUID())) {
				return refused("transit", "Cette grille vient de changer de dimension : réessayez dans quelques minutes");
			}
			if (ship.owner() != null && !ship.owner().equals(player.getUUID())) {
				return refused("head", "Une tête d'articulation de cette grille appartient à %s : détachez-la d'abord",
					AccessRules.ownerLabel(server, new BlockOwner(ship.owner(), ship.ownerName() == null ? "" : ship.ownerName())));
			}
		}
		if (site != null) {
			collect(tally);
		}
		ServerPlayer aboard = aboard(server);
		if (aboard != null) {
			return refused("aboard", "%s est à bord ou tout près de cette grille : il faut s'en éloigner d'abord", label(player, aboard));
		}
		for (ShipEntity ship : ships) {
			Component refusal = refuseShip(player, ship, tally);
			if (refusal != null) {
				return refusal;
			}
		}
		return site == null ? null : refuseBase(player, tally);
	}

	/** Relève les blocs de la base à retirer : ceux du mod. */
	private void collect(Tally tally) {
		removed.clear();
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (LongIterator members = site.members().iterator(); members.hasNext();) {
			long key = members.nextLong();
			BlockState state = level.getBlockState(cursor.set(key));
			if (!BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals(SpaceCraft.MOD_ID)) {
				tally.kept |= GridMembership.isMember(state);
			} else if (GridMembership.isMember(state) || state.hasBlockEntity()) {
				removed.add(key);
			}
		}
		tally.blocks += removed.size();
	}

	/**
	 * Un bloc fonctionnel ou un conteneur à supprimer : refusé s'il est à un joueur hors de l'équipage, ou si, sans poseur connu
	 * ({@code owner} null), il n'est pas vide — son contenu est peut-être à un autre ; {@code own} : il est à bord d'un vaisseau du
	 * joueur, son contenu aussi. Sinon son contenu est compté.
	 */
	private static @Nullable Component refuseBlock(ServerPlayer player, BlockEntity blockEntity, BlockPos pos, @Nullable BlockOwner owner,
		boolean own, Tally tally) {
		Component name = blockEntity.getBlockState().getBlock().getName();
		if (owner != null && !Crew.isCrew(player, owner.id(), owner.knownName(), player.level())) {
			return refused("blocks", "Cette grille contient un bloc de %1$s, qui n'est pas de votre équipage : %2$s (%3$s %4$s %5$s)",
				AccessRules.ownerLabel(player.level().getServer(), owner), name, pos.getX(), pos.getY(), pos.getZ());
		}
		long items = contents(blockEntity);
		if (owner == null && !own && items > 0L) {
			return refused("contents", "On ne sait pas à qui est le contenu de ce bloc : %1$s (%2$s %3$s %4$s). Videz-le d'abord", name,
				pos.getX(), pos.getY(), pos.getZ());
		}
		tally.items += items;
		return null;
	}

	private static @Nullable Component refuseShip(ServerPlayer player, ShipEntity ship, Tally tally) {
		boolean own = player.getUUID().equals(ship.owner());
		tally.blocks += ship.getStorage().builtCount();
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (host != null) {
			host.ensureLoaded();
			for (SEBlockEntity blockEntity : host.blockEntities()) {
				BlockOwner placer = blockEntity.placer() == null ? null
					: new BlockOwner(blockEntity.placer(), blockEntity.placerName() == null ? "" : blockEntity.placerName());
				Component refusal = refuseBlock(player, blockEntity, ShipProtection.worldPos(ship, blockEntity.gridPos()), placer, own, tally);
				if (refusal != null) {
					return refusal;
				}
			}
		}
		// Conteneurs vanilla : relus de leur NBT, leur poseur y est gardé. Un four allumé à bord n'y est écrit qu'à la sauvegarde.
		ship.flushBlockEntities();
		Component[] refusal = new Component[1];
		ship.getStorage().forEachBlockEntity((pos, data) -> {
			BlockEntity blockEntity = refusal[0] != null ? null : ship.blockEntityAt(pos);
			if (blockEntity != null && !(blockEntity instanceof SEBlockEntity)) {
				refusal[0] = refuseBlock(player, blockEntity, ShipProtection.worldPos(ship, pos), ContainerOwnership.owner(blockEntity), own, tally);
			}
		});
		return refusal[0];
	}

	private @Nullable Component refuseBase(ServerPlayer player, Tally tally) {
		worldBlockEntities.clear();
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		// Deux passes : les poseurs d'abord, les mods de protection ne sont interrogés que pour une base à soi.
		for (LongIterator keys = removed.iterator(); keys.hasNext();) {
			long key = keys.nextLong();
			BlockEntity blockEntity = level.getBlockState(cursor.set(key)).hasBlockEntity() ? level.getBlockEntity(cursor.immutable()) : null;
			if (blockEntity == null) {
				continue;
			}
			Component refusal = refuseBlock(player, blockEntity, cursor.immutable(), ContainerOwnership.owner(blockEntity), false, tally);
			if (refusal != null) {
				return refusal;
			}
			worldBlockEntities.put(key, blockEntity);
		}
		for (LongIterator keys = removed.iterator(); keys.hasNext();) {
			long key = keys.nextLong();
			BlockPos pos = BlockPos.of(key);
			if (!level.mayInteract(player, pos)
				|| !ShipProtection.allowBreakSimulated(player, level, pos, level.getBlockState(pos), worldBlockEntities.get(key))) {
				return refused("protected", "Un bloc de cette base est dans une zone protégée (%1$s %2$s %3$s) : rien n'est supprimé", pos.getX(),
					pos.getY(), pos.getZ());
			}
		}
		return null;
	}

	static Component refused(String reason, String fallback, Object... args) {
		return Component.translatableWithFallback(REFUSED + reason, fallback, args);
	}

	// --- Joueurs à bord ---------------------------------------------------------------------------------------------

	/**
	 * Nom de {@code occupant} pour {@code player} : le sien ou celui de son équipage ; sinon « Un joueur », la commande ne doit pas dire
	 * de loin qui visite une base.
	 */
	private static Component label(ServerPlayer player, ServerPlayer occupant) {
		return occupant == player || Crew.isCrew(player, occupant.getUUID(), occupant.getScoreboardName(), player.level()) ? occupant.getDisplayName()
			: Component.translatableWithFallback(REFUSED + "someone", "Un joueur");
	}

	/** Joueur à bord, assis, aux commandes (même à distance), attendu à bord, ou dans l'enveloppe de la grille ; null : aucun. */
	private @Nullable ServerPlayer aboard(MinecraftServer server) {
		for (ShipEntity ship : ships) {
			ServerPlayer occupant = aboardShip(server, ship);
			if (occupant != null) {
				return occupant;
			}
		}
		return site == null ? null : nearBase();
	}

	private static @Nullable ServerPlayer aboardShip(MinecraftServer server, ShipEntity ship) {
		for (ServerPlayer player : ServerShipAttachments.attachedTo(ship)) {
			return player;
		}
		for (int id : ship.seats().occupantIds()) {
			if (ship.level().getEntity(id) instanceof ServerPlayer occupant) {
				return occupant;
			}
		}
		// Le pilote distant compris.
		if (ship.commander() instanceof ServerPlayer commander) {
			return commander;
		}
		BoundingBox box = ship.getStorage().bounds();
		AABB hull = box == null ? null : AABB.of(box);
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (ship.getUUID().equals(ServerShipAttachments.restoringShip(player))) {
				return player;
			}
			if (hull != null && player.level() == ship.level() && !player.isSpectator()) {
				Vec3 center = player.getBoundingBox().getCenter();
				if (hull.contains(ship.getTransform().toLocal(center))) {
					return player;
				}
			}
		}
		return null;
	}

	/** Joueur dans l'enveloppe des blocs à retirer, ou à un bloc au plus de l'un d'eux (assis à un siège de la base compris). */
	private @Nullable ServerPlayer nearBase() {
		AABB box = null;
		for (ServerPlayer player : level.players()) {
			if (player.isSpectator()) {
				continue;
			}
			if (box == null) {
				box = AABB.of(bounds(removed));
			}
			AABB body = player.getBoundingBox();
			if (box.contains(body.getCenter())) {
				return player;
			}
			if (!box.inflate(1.0).intersects(body)) {
				continue;
			}
			for (BlockPos pos : BlockPos.betweenClosed(body.inflate(1.0))) {
				if (removed.contains(pos.asLong())) {
					return player;
				}
			}
		}
		return null;
	}

	private static BoundingBox bounds(LongOpenHashSet cells) {
		int minX = Integer.MAX_VALUE;
		int minY = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxY = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (LongIterator iterator = cells.iterator(); iterator.hasNext();) {
			long key = iterator.nextLong();
			minX = Math.min(minX, BlockPos.getX(key));
			minY = Math.min(minY, BlockPos.getY(key));
			minZ = Math.min(minZ, BlockPos.getZ(key));
			maxX = Math.max(maxX, BlockPos.getX(key));
			maxY = Math.max(maxY, BlockPos.getY(key));
			maxZ = Math.max(maxZ, BlockPos.getZ(key));
		}
		return new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ);
	}
}
