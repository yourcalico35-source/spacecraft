package com.spacecraft.ship;

import com.spacecraft.SpaceCraft;
import com.spacecraft.mixin.ChunkMapAccessor;
import com.spacecraft.mixin.PersistentEntitySectionManagerInvoker;
import com.spacecraft.mixin.PlayerListInvoker;
import com.spacecraft.mixin.ServerLevelEntitiesAccessor;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.space.orbit.TransitSaves;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

/**
 * Garde de persistance des vaisseaux (audit de sécurité du 2026-12-05, lot F ; généralise l'écriture des passages orbitaux,
 * {@link TransitSaves}) : un arrêt brutal entre deux sauvegardes ne doit ni perdre ni doubler un vaisseau, ses blocs ou son contenu.
 *
 * <p><b>Le problème.</b> Vanilla écrit les entités d'un chunk à la sauvegarde automatique (toutes les 5 minutes) ou au
 * déchargement de ce chunk, chunk par chunk, et les blocs du terrain dès qu'ils changent (sauvegarde anticipée, 10 s au plus).
 * Un vaisseau qui quitte le chunk où il a été écrit pour la dernière fois y reste sur disque ; si ce chunk se décharge (sans joueur
 * ni ticket), il est réécrit vide avant que le chunk d'arrivée le soit : un plantage entre les deux perd le vaisseau (3.H1).
 *
 * <p><b>Ce qui est fait</b> (tickets de <em>chargement seul</em> {@link #HOLD}, rayon 0, sans délai ni simulation) :
 * <ol>
 *   <li><b>Ancre</b> (3.H1) : chunk où chaque vaisseau chargé est sur disque, notée à sa lecture ({@link #onLoaded}), à chaque
 *       sauvegarde ({@code AFTER_SAVE} : vaisseau chargé dans un niveau sauvegardé, entités de son chunk chargées), à son
 *       déchargement ({@link #onUnloaded}) et à une écriture immédiate. Dès que le vaisseau en sort ({@link #onMoved}, appelé au
 *       changement de chunk de l'entité, quel qu'en soit le chemin : {@code EntityMixin}), l'ancre est retenue : elle ne peut plus
 *       être écrite que par la sauvegarde qui écrit aussi le vaisseau à son nouvel endroit, ou par une écriture immédiate qui
 *       l'écrit avec lui.</li>
 *   <li><b>Retenues d'un autre vaisseau</b> : fusion ({@link #onMerged} : l'ancre de l'absorbé, rendue quand le survivant est
 *       écrit), passage orbital ({@link #onTransit} : l'ancre, ou le chunk de départ si elle est inconnue).</li>
 *   <li><b>Épingle</b> (3.M1) : ticket qui suit le vaisseau jusqu'à sa prochaine écriture, posé sur les deux vaisseaux d'une
 *       scission ({@link #onSplit}) et le survivant d'une fusion. Les vaisseaux épinglés ensemble forment un <em>groupe</em> : aucun
 *       n'est écrit sans les autres, ni par un déchargement, ni par une écriture immédiate.</li>
 *   <li><b>Écriture immédiate</b> (3.H2) : un assemblage ou un désassemblage déplace des blocs entre le terrain (écrit tout de
 *       suite par la sauvegarde anticipée de vanilla) et un vaisseau (écrit à la sauvegarde) ; retenir des chunks n'y suffit pas.
 *       Les chunks de terrain touchés ({@value #MAX_TERRAIN_CHUNKS_NOW} au plus, ceux qui portent un contenu d'abord ; le reste suit
 *       la sauvegarde anticipée) et les entités des chunks concernés sont écrits dans le même tick ({@link #onAssembled},
 *       {@link #onDisassembled}). Un vaisseau détruit est effacé du disque en fin de tick ({@link #onDestroyed}).</li>
 *   <li><b>Déchargé ailleurs que là où il est sur disque</b> (2026-12-22) : ses anciens chunks sont réécrits en fin de tick, sans
 *       attendre qu'ils se déchargent à leur tour ({@link #onUnloaded}). Un joueur resté au départ les gardait chargés, avec
 *       l'ancienne copie sur disque, jusqu'à la sauvegarde suivante : un plantage la rendait en double.</li>
 *   <li><b>Joueur qui part</b> (2026-12-22) : vanilla écrit son inventaire à la déconnexion, et le vaisseau où il a pris des objets
 *       seulement à la sauvegarde suivante : un plantage entre les deux les doublait. Les vaisseaux dont il a pu changer le contenu
 *       depuis leur dernière écriture ({@link #touchedBy}) sont écrits à la fin du tick de son départ.</li>
 * </ol>
 * <b>Écritures immédiates fermées</b> ({@link #writeTogether}) : écrire un chunk d'entités écrit tout ce qui s'y trouve. On écrit
 * donc avec lui les ancres et retenues de chaque vaisseau qui s'y trouve, le chunk de chaque vaisseau qui y est ancré ailleurs, et
 * tout le groupe d'un vaisseau épinglé, de proche en proche ; sinon une moitié de scission serait écrite seule, ou une ancre
 * réécrite sans le vaisseau qui en est parti. De même, si possible, pour ce qui a échangé des objets avec lui depuis sa dernière
 * écriture : les vaisseaux amarrés (convoyeurs, transferts des connecteurs) et les joueurs qui l'ont touché ; écrit seul, il garderait
 * ce qu'un joueur a encore dans son inventaire sur disque, ou l'inverse. Si l'un des chunks stricts n'est pas prêt (entités en
 * lecture), rien n'est écrit et l'ensemble, terrain compris, attend ce chunk ({@link #writePending}, {@value #PENDING_TICKS} ticks
 * au plus). Au-delà de {@value #MAX_ENTITY_CHUNKS_NOW} chunks d'entités, à l'échéance, ou si un vaisseau de l'ensemble est masqué (suivi par aucun
 * niveau), l'écriture est abandonnée : vanilla reprend la main, la sauvegarde suivante s'en charge.
 *
 * <p>À chaque sauvegarde, <em>toutes</em> les retenues et épingles des niveaux sauvegardés sont rendues : leurs chunks viennent d'être
 * écrits. Coût : au plus un chunk retenu par vaisseau qui a changé de chunk depuis la sauvegarde précédente, plus un par scission,
 * fusion, passage ou destruction, chacun pendant au plus un intervalle de sauvegarde automatique ; les tickets sont partagés
 * ({@link SharedTickets}). Un chunk retenu loin de tout joueur est seul au statut FULL (entités chargées, rien ne tique), mais vanilla
 * garde en mémoire, à des statuts inférieurs, les chunks déjà chargés à moins de 11 chunks de lui (23 × 23 au plus, mesuré : comme
 * pour tout chunk FULL, et comme l'ancien ticket des passages orbitaux). Rien n'est sauvegardé ici : après un redémarrage, les
 * ancres se reconstruisent à la lecture.
 * Thread serveur.
 */
public final class ShipSaves {
	/** Chargement seul d'un chunk où un vaisseau est sur disque, ou qu'il doit garder chargé jusqu'à sa prochaine écriture. */
	public static final TicketType HOLD = Registry.register(BuiltInRegistries.TICKET_TYPE, SpaceCraft.id("save_hold"),
		new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING));
	/**
	 * Chunks de terrain écrits tout de suite au plus par assemblage ou désassemblage (copie du chunk sur le thread serveur, comme la
	 * sauvegarde anticipée de vanilla, qui en écrit 20 par tick) ; les autres restent à la sauvegarde anticipée.
	 */
	public static final int MAX_TERRAIN_CHUNKS_NOW = 16;
	/**
	 * Chunks d'entités écrits ensemble au plus par une écriture immédiate (environ 0,1 ms chacun, mesuré pour de petits vaisseaux).
	 * Au-delà (groupe d'épingles de dizaines de débris), rien n'est écrit tout de suite : tout attend la sauvegarde suivante, comme
	 * avant le lot F.
	 */
	public static final int MAX_ENTITY_CHUNKS_NOW = 64;
	/**
	 * Ticks au plus pendant lesquels une écriture immédiate attend qu'un de ses chunks soit prêt (entités en lecture) ; ensuite elle est
	 * abandonnée comme au-delà de {@link #MAX_ENTITY_CHUNKS_NOW}.
	 */
	public static final int PENDING_TICKS = 40;

	/** Un chunk d'un niveau. */
	public record Place(ServerLevel level, ChunkPos chunk) {
		static Place of(ShipEntity ship) {
			return new Place((ServerLevel) ship.level(), ship.chunkPosition());
		}
	}

	/** Vaisseaux épinglés ensemble (scission, fusion) : écrits ensemble. */
	private static final class PinGroup {
		final Set<UUID> members = new HashSet<>();
	}

	/** État d'un vaisseau chargé (par UUID : une copie recréée par un passage le reprend). */
	private static final class State {
		/** Chunk où le vaisseau est sur disque, ou null (jamais écrit, ou manqué par la dernière sauvegarde). */
		@Nullable Place written;
		/** Chunks retenus jusqu'à la prochaine écriture de ce vaisseau (sans doublon). */
		final List<Place> holds = new ArrayList<>(2);
		/** Chunk retenu qui suit le vaisseau jusqu'à sa prochaine écriture, ou null. */
		@Nullable Place pin;
		/** Groupe d'épingles, ou null. */
		@Nullable PinGroup group;
		/** Joueurs qui ont pu changer son contenu depuis sa dernière écriture ({@link #touchedBy}), ou null. */
		@Nullable Set<UUID> touchedBy;
		/** Vaisseaux dont il s'est désamarré depuis sa dernière écriture ({@link #onUndocked}), ou null. */
		@Nullable Set<UUID> undocked;
	}

	/** Ce qui a pu échanger des objets avec un vaisseau depuis sa dernière écriture : joueurs, vaisseaux amarrés. */
	record Exchanges(Set<UUID> players, Set<UUID> ships) {
		static final Exchanges NONE = new Exchanges(Set.of(), Set.of());

		static Exchanges of(@Nullable ShipEntity ship, @Nullable State state) {
			ShipCluster cluster = ship == null ? null : ship.dock().cluster();
			Set<UUID> players = state == null || state.touchedBy == null ? Set.of() : Set.copyOf(state.touchedBy);
			Set<UUID> undocked = state == null || state.undocked == null ? Set.of() : Set.copyOf(state.undocked);
			if (cluster == null || cluster.size() < 2) {
				return players.isEmpty() && undocked.isEmpty() ? NONE : new Exchanges(players, undocked);
			}
			Set<UUID> ships = new HashSet<>(undocked);
			for (ShipEntity member : cluster.members()) {
				if (member != ship && !member.isRemoved()) {
					ships.add(member.getUUID());
				}
			}
			return new Exchanges(players, ships);
		}

		boolean isEmpty() {
			return players.isEmpty() && ships.isEmpty();
		}
	}

	private static final Map<UUID, State> STATES = new HashMap<>();
	/** Retenues d'un vaisseau détruit, désassemblé ou déchargé : rendues dès que leurs chunks sont réécrits, ou à la sauvegarde suivante. */
	private static final List<Place> ORPHANS = new ArrayList<>();
	/** Vaisseaux à écrire dès que possible (manqués par une sauvegarde ou une écriture immédiate, partenaires d'un vaisseau parti). */
	private static final Map<UUID, ShipEntity> UNWRITTEN = new LinkedHashMap<>();
	/** Écritures immédiates à faire en fin de tick (vaisseau détruit ou déchargé) ou qui attendent qu'un chunk soit prêt. */
	private static final List<Pending> PENDING = new ArrayList<>();

	/** Terrain à écrire avec une écriture immédiate d'entités (assemblage, désassemblage) : positions, celles d'un contenu d'abord. */
	private record Terrain(ServerLevel level, Collection<BlockPos> positions, Collection<BlockPos> first) {
	}

	/**
	 * Écriture immédiate en attente : graines, vaisseaux, échanges d'un vaisseau disparu et terrain à écrire avec eux ; chunk qui la
	 * bloque (null : à faire en fin de tick), ensemble calculé quand il a bloqué (vide sinon) et échéance (tick serveur).
	 */
	private record Pending(Set<Place> seeds, Set<UUID> ships, Exchanges exchanges, List<Terrain> terrain, @Nullable Place blocking,
		Set<Place> closure, long expiry) {
	}

	/** Mesures de la dernière écriture immédiate (tests, débogage) : chunks d'entités écrits ensemble et durée (ns). */
	public static int lastEntityChunks;
	public static long lastEntityNanos;
	/** Mesures de la dernière écriture de terrain : chunks à écrire, chunks écrits tout de suite et durée (ns). */
	public static int lastTerrainChunks;
	public static int lastTerrainWritten;
	public static long lastTerrainNanos;

	private ShipSaves() {
	}

	public static void initialize() {
		ServerLifecycleEvents.AFTER_SAVE.register(ShipSaves::afterSave);
		ServerTickEvents.END_SERVER_TICK.register(ShipSaves::writePending);
		ServerPlayerEvents.LEAVE.register(ShipSaves::onLeave);
		// Niveau déchargé : ses tickets disparaissent avec lui (SharedTickets l'oublie aussi) ; rien n'est rendu.
		ServerLevelEvents.UNLOAD.register((server, level) -> forgetLevel(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			STATES.clear();
			ORPHANS.clear();
			UNWRITTEN.clear();
			PENDING.clear();
		});
	}

	// --- Événements des vaisseaux -----------------------------------------------------------------

	/**
	 * Vaisseau arrivé dans un niveau ({@code ENTITY_LOAD}, copie acceptée) : relu d'une sauvegarde, il est sur disque dans son chunk.
	 * Une ancre déjà connue est gardée (copie rétablie à son départ après un passage manqué : l'ancienne est encore sur disque), sauf
	 * si cette copie en remplace une plus ancienne encore chargée, dans un autre niveau ou dans celui-ci (M14) ({@code replacedCopy}) :
	 * c'est elle qui est sur disque ici.
	 * Une ancre de trop (copie qui n'a jamais été écrite) ne coûte qu'un ticket jusqu'à la sauvegarde suivante. La copie d'arrivée
	 * d'un passage, elle aussi relue d'un NBT, n'est pas sur disque là où elle arrive : c'est {@link #onTransit} qui la prend en charge.
	 */
	public static void onLoaded(ShipEntity ship, boolean replacedCopy) {
		if (!(ship.level() instanceof ServerLevel) || !ship.loadedFromSave() || ship.isStaleCopy() || ship.isRemoved()
			|| ShipTransfer.isArriving(ship)) {
			return;
		}
		State state = STATES.computeIfAbsent(ship.getUUID(), uuid -> new State());
		if (state.written == null || replacedCopy) {
			state.written = Place.of(ship);
		}
		onMoved(ship);
	}

	/**
	 * Le vaisseau vient de changer de chunk (tout déplacement de l'entité, {@code EntityMixin}) ou de niveau : son ancre est retenue
	 * s'il l'a quittée, son épingle le suit. Rien sans état (vaisseau qui n'est sur disque nulle part) : une recherche dans une table.
	 * Une copie pas encore suivie par son niveau (lecture d'un NBT, copie d'un passage en cours) est ignorée : l'état est celui de
	 * l'instance vivante.
	 */
	public static void onMoved(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level) || ship.isStaleCopy()) {
			return;
		}
		State state = STATES.get(ship.getUUID());
		if (state == null || level.getEntity(ship.getUUID()) != ship) {
			return;
		}
		Place here = new Place(level, ship.chunkPosition());
		if (state.written != null && !state.written.equals(here)) {
			hold(state, state.written);
		}
		if (state.pin != null && !state.pin.equals(here)) {
			// Nouveau ticket posé avant de rendre l'ancien : les chunks communs ne sont jamais libérés.
			acquire(here);
			release(state.pin);
			state.pin = here;
		}
	}

	/**
	 * Ce joueur a pu changer le contenu du vaisseau (écran d'un bloc ouvert, noté à chaque contrôle de validité ; bloc posé, cassé,
	 * soudé ou meulé) : s'il part avant la prochaine écriture du vaisseau, elle est faite à son départ.
	 */
	public static void touchedBy(ServerPlayer player, ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel) || ship.isRemoved() || ship.isStaleCopy()) {
			return;
		}
		State state = STATES.computeIfAbsent(ship.getUUID(), uuid -> new State());
		if (state.touchedBy == null) {
			state.touchedBy = new HashSet<>(2);
		}
		state.touchedBy.add(player.getUUID());
	}

	/**
	 * Groupe amarré défait ou recomposé : ses membres ont pu échanger des objets (convoyeurs, transferts des connecteurs), ils restent
	 * liés jusqu'à leur prochaine écriture.
	 */
	public static void onUndocked(List<ShipEntity> members) {
		if (members.size() < 2) {
			return;
		}
		for (ShipEntity ship : members) {
			if (ship.isRemoved() || ship.isStaleCopy() || !(ship.level() instanceof ServerLevel)) {
				continue;
			}
			State state = STATES.computeIfAbsent(ship.getUUID(), uuid -> new State());
			if (state.undocked == null) {
				state.undocked = new HashSet<>(2);
			}
			for (ShipEntity other : members) {
				if (other != ship) {
					state.undocked.add(other.getUUID());
				}
			}
		}
	}

	/** Départ d'un joueur, juste avant l'écriture de son inventaire : les vaisseaux qu'il a touchés sont écrits en fin de tick. */
	private static void onLeave(ServerPlayer player) {
		UUID uuid = player.getUUID();
		Set<UUID> touched = new HashSet<>();
		for (Map.Entry<UUID, State> entry : STATES.entrySet()) {
			Set<UUID> touchedBy = entry.getValue().touchedBy;
			if (touchedBy != null && touchedBy.remove(uuid)) {
				touched.add(entry.getKey());
			}
		}
		if (touched.isEmpty()) {
			return;
		}
		for (ServerLevel level : player.level().getServer().getAllLevels()) {
			for (ShipEntity ship : ShipManager.get(level).ships()) {
				if (touched.contains(ship.getUUID()) && !ship.isRemoved() && !ship.isStaleCopy() && ship.level() == level) {
					UNWRITTEN.put(ship.getUUID(), ship);
				}
			}
		}
	}

	/**
	 * Déchargé avec son chunk : vanilla vient de l'écrire là. S'il est encore sur disque ailleurs (il a changé de chunk ou de niveau
	 * depuis sa dernière écriture), ces chunks sont réécrits sans lui en fin de tick, et leurs retenues rendues alors ; son état est
	 * oublié. Les autres vaisseaux de son groupe d'épingles (s'il était épinglé : arrêt, niveau déchargé) sont écrits aussitôt que
	 * possible, ainsi que ce qui a échangé des objets avec lui.
	 */
	public static void onUnloaded(ShipEntity ship) {
		if (ship.isStaleCopy() || !(ship.level() instanceof ServerLevel)) {
			return;
		}
		State state = STATES.get(ship.getUUID());
		if (state != null && state.group != null) {
			queuePartners(ship.getUUID(), state.group);
		}
		Place here = Place.of(ship);
		if (state != null) {
			Set<Place> left = new LinkedHashSet<>(state.holds);
			if (state.written != null) {
				left.add(state.written);
			}
			left.remove(here);
			Exchanges exchanges = Exchanges.of(ship, state);
			if (!left.isEmpty() || !exchanges.isEmpty()) {
				for (Place place : state.holds) {
					if (!place.equals(here)) {
						ORPHANS.add(place);
					}
				}
				state.holds.removeAll(left);
				PENDING.add(new Pending(left, Set.of(), exchanges, List.of(), null, Set.of(), expiry(ship.level().getServer())));
			}
		}
		written(ship, here, true);
		STATES.remove(ship.getUUID());
	}

	/**
	 * Détruit ou supprimé (hors désassemblage et fusion, qui reprennent son état avant) : les chunks où il est encore sur disque et
	 * celui où il disparaît (son butin) sont réécrits en fin de tick, avec les autres vaisseaux de son groupe d'épingles et ce qui a
	 * échangé des objets avec lui (joueur qui l'a meulé, par exemple) ; ses retenues sont rendues alors. Sans cela, une retenue
	 * gardait sa copie sur disque jusqu'à la sauvegarde suivante, pendant que son butin pouvait être écrit ailleurs (déchargement,
	 * inventaire d'un joueur qui se déconnecte) : un plantage le doublait.
	 */
	public static void onDestroyed(ShipEntity ship) {
		if (ship.isStaleCopy()) {
			return;
		}
		UNWRITTEN.remove(ship.getUUID());
		State state = STATES.remove(ship.getUUID());
		if (state == null || !(ship.level() instanceof ServerLevel)) {
			// Sur disque nulle part selon la garde (jamais écrit) : rien à effacer.
			return;
		}
		Set<Place> rewrite = new LinkedHashSet<>();
		rewrite.add(Place.of(ship));
		rewrite.addAll(state.holds);
		ORPHANS.addAll(state.holds);
		if (state.written != null) {
			rewrite.add(state.written);
		}
		if (state.pin != null) {
			ORPHANS.add(state.pin);
		}
		PENDING.add(new Pending(rewrite, Set.of(), Exchanges.of(ship, state), List.of(), null, Set.of(), expiry(ship.level().getServer())));
		if (state.group != null) {
			queuePartners(ship.getUUID(), state.group);
			state.group.members.remove(ship.getUUID());
		}
	}

	// --- Opérations ---------------------------------------------------------------------------------

	/** Passage orbital réussi : l'ancre (ou, inconnue, le chunk de départ) reste chargée jusqu'à l'écriture de la copie d'arrivée. */
	public static void onTransit(ServerLevel source, ChunkPos departure, ShipEntity arrived) {
		State state = STATES.computeIfAbsent(arrived.getUUID(), uuid -> new State());
		hold(state, state.written != null ? state.written : new Place(source, departure));
		onMoved(arrived);
	}

	/**
	 * Scission (3.M1) : l'ancien vaisseau et le morceau sont épinglés et groupés jusqu'à leur prochaine écriture, celle de la même
	 * sauvegarde ou d'une écriture immédiate qui les prend tous les deux. Sans cela, le morceau déchargé (écrit) avant l'ancien
	 * vaisseau doublait ses blocs pendant des minutes, et l'inverse les perdait.
	 */
	public static void onSplit(ShipEntity old, ShipEntity piece) {
		pin(old);
		pin(piece);
		group(old.getUUID(), piece.getUUID());
	}

	/**
	 * Fusion, juste avant le retrait de l'absorbé : là où il est encore sur disque reste chargé jusqu'à l'écriture du survivant, qui
	 * porte désormais ses blocs, et le survivant est épinglé et rejoint le groupe de l'absorbé (scission en attente). Si le survivant
	 * est écrit d'abord, la marque d'absorption du registre périme l'ancienne copie (P8_DESIGN §6.9).
	 */
	public static void onMerged(ShipEntity absorbed, ShipEntity survivor) {
		State to = STATES.computeIfAbsent(survivor.getUUID(), uuid -> new State());
		State from = STATES.remove(absorbed.getUUID());
		UNWRITTEN.remove(absorbed.getUUID());
		if (from == null) {
			// Inconnu (jamais vu écrit) : par prudence, son chunk, comme avant le lot F.
			hold(to, Place.of(absorbed));
		} else {
			for (Place place : from.holds) {
				adopt(to, place);
			}
			if (from.written != null) {
				hold(to, from.written);
			}
			if (from.pin != null) {
				release(from.pin);
			}
			if (from.touchedBy != null) {
				if (to.touchedBy == null) {
					to.touchedBy = from.touchedBy;
				} else {
					to.touchedBy.addAll(from.touchedBy);
				}
			}
			if (from.undocked != null) {
				if (to.undocked == null) {
					to.undocked = from.undocked;
				} else {
					to.undocked.addAll(from.undocked);
				}
			}
		}
		pin(survivor);
		if (from != null && from.group != null) {
			from.group.members.remove(absorbed.getUUID());
			for (UUID member : List.copyOf(from.group.members)) {
				group(survivor.getUUID(), member);
			}
		}
	}

	/**
	 * Assemblage réussi (3.H2) : le vaisseau (et ce qu'il faut écrire avec lui) puis les chunks de terrain d'où ses blocs sont partis
	 * sont écrits tout de suite, ceux qui portaient un contenu ({@code contents}) d'abord. Sinon les blocs retirés atteignaient le disque
	 * en quelques secondes (sauvegarde anticipée) et le vaisseau seulement à la sauvegarde suivante : un plantage entre les deux les
	 * perdait. Si l'écriture des entités attend, le terrain attend avec elle (seule la sauvegarde anticipée de vanilla peut le devancer).
	 */
	public static void onAssembled(ShipEntity ship, Collection<BlockPos> removed, Collection<BlockPos> contents) {
		onAssembled(ship, List.of(), removed, contents);
	}

	/**
	 * Comme {@link #onAssembled(ShipEntity, Collection, Collection)}, avec les têtes d'articulation du vaisseau : leur lien, qui citait
	 * la base du monde, cite maintenant le vaisseau. Écrites sans lui (ou lui sans elles), un arrêt brutal les détacherait.
	 */
	public static void onAssembled(ShipEntity ship, Collection<ShipEntity> heads, Collection<BlockPos> removed, Collection<BlockPos> contents) {
		if (!(ship.level() instanceof ServerLevel level) || ship.isRemoved() || ship.isStaleCopy()) {
			return;
		}
		List<UUID> ships = new ArrayList<>(heads.size() + 1);
		ships.add(ship.getUUID());
		heads.forEach(head -> ships.add(head.getUUID()));
		writeTogether(level.getServer(), List.of(Place.of(ship)), ships, Exchanges.NONE,
			List.of(new Terrain(level, removed, contents)), expiry(level.getServer()));
	}

	/**
	 * Juste avant le retrait d'un vaisseau désassemblé : son état est détaché (ses tickets passent au résultat), pour que
	 * {@link #onDisassembled} réécrive les chunks où il est encore sur disque, avec son groupe d'épingles, une fois ses blocs posés.
	 */
	public static Detached detach(ShipEntity ship) {
		UNWRITTEN.remove(ship.getUUID());
		State state = STATES.remove(ship.getUUID());
		Exchanges exchanges = Exchanges.of(ship, state);
		List<Place> held = new ArrayList<>();
		List<UUID> partners = new ArrayList<>();
		Place written = null;
		if (state != null) {
			held.addAll(state.holds);
			if (state.pin != null) {
				held.add(state.pin);
			}
			written = state.written;
			if (state.group != null) {
				state.group.members.remove(ship.getUUID());
				partners.addAll(state.group.members);
			}
		}
		return new Detached((ServerLevel) ship.level(), Place.of(ship), written, held, partners, exchanges);
	}

	/**
	 * Désassemblage terminé, ou interrompu (3.H2 ; appelé dans un {@code finally}) : chunks de terrain où les blocs sont posés,
	 * contenus d'abord, puis, ensemble, les chunks où le vaisseau était sur disque et son groupe d'épingles (une scission en attente
	 * porte peut-être une partie des mêmes blocs), écrits dans ce tick ; ses retenues sont rendues une fois réécrites. Sinon les blocs
	 * posés atteignaient le disque en quelques secondes et le retrait du vaisseau seulement à la sauvegarde suivante : un plantage
	 * entre les deux le doublait. Si un de ces chunks n'est pas prêt, l'ensemble, terrain compris, attend qu'il le soit.
	 */
	public static void onDisassembled(Detached detached, Collection<BlockPos> placed, Collection<BlockPos> contents) {
		Set<Place> rewrite = new LinkedHashSet<>(detached.held());
		rewrite.add(detached.at());
		if (detached.written() != null) {
			rewrite.add(detached.written());
		}
		ORPHANS.addAll(detached.held());
		MinecraftServer server = detached.level().getServer();
		writeTogether(server, rewrite, detached.partners(), detached.exchanges(), List.of(new Terrain(detached.level(), placed, contents)),
			expiry(server));
	}

	/** État d'un vaisseau désassemblé : son niveau, son chunk, son ancre, ses tickets retenus (à rendre), son groupe d'épingles, ses échanges. */
	public record Detached(ServerLevel level, Place at, @Nullable Place written, List<Place> held, List<UUID> partners, Exchanges exchanges) {
		/**
		 * Le même, écrit aussi avec {@code arms} : bras d'articulation déplacés avec la grille, dont les têtes citent maintenant une base
		 * du monde. Relus à leur ancienne place, ils en seraient détachés.
		 */
		public Detached with(Collection<ShipEntity> arms) {
			List<UUID> all = new ArrayList<>(partners);
			arms.forEach(arm -> all.add(arm.getUUID()));
			return new Detached(level, at, written, held, all, exchanges);
		}
	}

	// --- Écritures ------------------------------------------------------------------------------------

	/**
	 * Écrit tout de suite le vaisseau, avec ce qu'il faut écrire avec lui ({@link #writeTogether}). Faux si un des chunks n'est pas
	 * prêt (entités encore en lecture, niveau qui ne sauvegarde pas) : il le sera dès que possible ({@value #PENDING_TICKS} ticks au
	 * plus) ; faux aussi si l'écriture est abandonnée (voir {@link #writeTogether}) : il le sera à la sauvegarde suivante.
	 */
	public static boolean writeNow(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level) || ship.isRemoved() || ship.isStaleCopy()) {
			return false;
		}
		return writeTogether(level.getServer(), List.of(Place.of(ship)), List.of(ship.getUUID()), Exchanges.NONE, List.of(),
			expiry(level.getServer()));
	}

	/**
	 * Écriture immédiate fermée : les chunks {@code seeds} et les vaisseaux {@code ships}, plus, de proche en proche, tout ce qui doit
	 * être écrit avec eux pour que le disque reste cohérent :
	 * <ul>
	 *   <li>pour chaque chunk : les vaisseaux qui s'y trouvent (ils y sont écrits) et ceux qui y sont ancrés ou retenus ;</li>
	 *   <li>pour chaque vaisseau : son chunk, ses ancre et retenues (sa copie y est effacée), les autres vaisseaux de son groupe
	 *       d'épingles ;</li>
	 *   <li>ce qui a échangé des objets avec lui depuis sa dernière écriture : les vaisseaux amarrés, ou qui l'étaient
	 *       ({@link #onUndocked}), les joueurs qui l'ont touché ({@link #touchedBy}), écrits s'ils sont connectés, et les autres
	 *       vaisseaux que ceux-ci ont touchés ; {@code exchanges} : ceux d'un vaisseau disparu.</li>
	 * </ul>
	 * Si l'ensemble avec échanges ne peut pas être écrit tout de suite (trop grand, chunk pas prêt, vaisseau masqué), l'ensemble strict,
	 * sans eux, est pris à la place : un échange lointain n'empêche jamais l'écriture d'un assemblage.
	 *
	 * <p>Tout ou rien. Si un chunk n'est pas prêt, rien n'est écrit : l'écriture attend ce chunk (seul lui est testé à chaque fin de
	 * tick), jusqu'à {@code expiry}. Elle est abandonnée, sans reprise, au-delà de {@value #MAX_ENTITY_CHUNKS_NOW} chunks, à
	 * l'échéance, ou si un vaisseau de l'ensemble a un état sans être suivi par son niveau (masqué, déchargement en cours : son chunk
	 * actuel est inconnu, l'écriture de son ancre le perdrait) ; ses retenues orphelines sont alors rendues sans être réécrites, et
	 * vanilla reprend la main comme avant le lot F (la sauvegarde suivante écrit tout). Sinon les vaisseaux de l'ensemble sont écrits là
	 * où ils sont (nouvelle ancre, retenues et épingles rendues), les retenues orphelines réécrites, rendues, puis le terrain et les
	 * joueurs écrits.
	 */
	private static boolean writeTogether(MinecraftServer server, Collection<Place> seeds, Collection<UUID> ships, Exchanges exchanges,
		List<Terrain> terrain, long expiry) {
		long start = System.nanoTime();
		Map<UUID, ShipEntity> loaded = new HashMap<>();
		Map<Place, List<UUID>> related = new HashMap<>();
		for (ServerLevel level : server.getAllLevels()) {
			for (ShipEntity ship : ShipManager.get(level).ships()) {
				if (!ship.isRemoved() && !ship.isStaleCopy() && ship.level() == level) {
					loaded.put(ship.getUUID(), ship);
					related.computeIfAbsent(Place.of(ship), place -> new ArrayList<>(1)).add(ship.getUUID());
				}
			}
		}
		for (Map.Entry<UUID, State> entry : STATES.entrySet()) {
			State state = entry.getValue();
			for (Place place : state.holds) {
				related.computeIfAbsent(place, p -> new ArrayList<>(1)).add(entry.getKey());
			}
			if (state.written != null) {
				related.computeIfAbsent(state.written, p -> new ArrayList<>(1)).add(entry.getKey());
			}
		}
		Closure closure = closure(seeds, ships, exchanges, loaded, related);
		boolean whole = closure.abandon() == null && closure.blocking() == null;
		if (!whole) {
			closure = closure(seeds, ships, null, loaded, related);
		}
		Set<Place> places = closure.places();
		Place blocking = closure.blocking();
		String abandon = closure.abandon();
		if (blocking != null && server.getTickCount() >= expiry) {
			abandon = "chunk " + blocking.chunk() + " pas prêt";
		}
		lastEntityChunks = places.size();
		if (abandon != null) {
			abandon(places, abandon);
			lastEntityNanos = System.nanoTime() - start;
			return false;
		}
		if (blocking != null) {
			// Pas prêt : rien n'est écrit (une moitié d'ensemble serait pire que rien) ; l'écriture attend ce chunk-là.
			PENDING.add(new Pending(new LinkedHashSet<>(seeds), new LinkedHashSet<>(ships), exchanges, List.copyOf(terrain), blocking, places, expiry));
			lastEntityNanos = System.nanoTime() - start;
			return false;
		}
		for (Place place : places) {
			storeEntitiesNow(place.level(), place.chunk());
		}
		for (UUID uuid : closure.members()) {
			ShipEntity ship = loaded.get(uuid);
			if (ship != null) {
				written(ship, Place.of(ship), whole);
			}
		}
		ORPHANS.removeIf(place -> {
			if (places.contains(place)) {
				release(place);
				return true;
			}
			return false;
		});
		lastEntityNanos = System.nanoTime() - start;
		for (Terrain part : terrain) {
			saveTerrainNow(part.level(), part.positions(), part.first());
		}
		for (UUID uuid : closure.players()) {
			// Absent : il vient de partir, ses données ont été écrites à son départ.
			ServerPlayer player = server.getPlayerList().getPlayer(uuid);
			if (player != null) {
				((PlayerListInvoker) server.getPlayerList()).spacecraft$save(player);
			}
		}
		return true;
	}

	/** Ensemble à écrire : chunks, vaisseaux et joueurs ; raison d'y renoncer, ou premier chunk pas prêt (null, null : il peut l'être). */
	private record Closure(Set<Place> places, Set<UUID> members, Set<UUID> players, @Nullable String abandon, @Nullable Place blocking) {
	}

	/** Ensemble de {@link #writeTogether}, avec ce qui a échangé des objets, ou l'ensemble strict si {@code exchanges} est null. */
	private static Closure closure(Collection<Place> seeds, Collection<UUID> ships, @Nullable Exchanges exchanges, Map<UUID, ShipEntity> loaded,
		Map<Place, List<UUID>> related) {
		Set<Place> places = new LinkedHashSet<>();
		Set<UUID> members = new LinkedHashSet<>();
		Set<UUID> players = new LinkedHashSet<>();
		Deque<Place> placeQueue = new ArrayDeque<>(seeds);
		Deque<UUID> shipQueue = new ArrayDeque<>(ships);
		Map<UUID, List<UUID>> touchedShips = new HashMap<>();
		if (exchanges != null) {
			for (Map.Entry<UUID, State> entry : STATES.entrySet()) {
				if (entry.getValue().touchedBy != null && loaded.containsKey(entry.getKey())) {
					for (UUID player : entry.getValue().touchedBy) {
						touchedShips.computeIfAbsent(player, p -> new ArrayList<>(1)).add(entry.getKey());
					}
				}
			}
			follow(exchanges, players, touchedShips, shipQueue);
		}
		while (!placeQueue.isEmpty() || !shipQueue.isEmpty()) {
			Place place = placeQueue.poll();
			if (place != null) {
				if (places.add(place)) {
					shipQueue.addAll(related.getOrDefault(place, List.of()));
				}
				continue;
			}
			UUID uuid = shipQueue.poll();
			if (!members.add(uuid)) {
				continue;
			}
			ShipEntity ship = loaded.get(uuid);
			if (ship != null) {
				placeQueue.add(Place.of(ship));
			}
			State state = STATES.get(uuid);
			if (exchanges != null) {
				follow(Exchanges.of(ship, state), players, touchedShips, shipQueue);
			}
			if (state != null) {
				placeQueue.addAll(state.holds);
				if (state.written != null) {
					placeQueue.add(state.written);
				}
				if (state.group != null) {
					shipQueue.addAll(state.group.members);
				}
			}
		}
		if (places.size() > MAX_ENTITY_CHUNKS_NOW) {
			// Trop pour un tick (ce serait aussi gros au tick suivant).
			return new Closure(places, members, players, "plus de " + MAX_ENTITY_CHUNKS_NOW + " chunks d'entités", null);
		}
		for (UUID uuid : members) {
			if (STATES.containsKey(uuid) && !loaded.containsKey(uuid)) {
				return new Closure(places, members, players, "vaisseau " + uuid + " masqué", null);
			}
		}
		for (Place place : places) {
			if (!ready(place)) {
				return new Closure(places, members, players, null, place);
			}
		}
		return new Closure(places, members, players, null, null);
	}

	/** Ajoute à l'ensemble les vaisseaux de ces échanges, leurs joueurs et les autres vaisseaux que ceux-ci ont touchés. */
	private static void follow(Exchanges exchanges, Set<UUID> players, Map<UUID, List<UUID>> touchedShips, Deque<UUID> shipQueue) {
		shipQueue.addAll(exchanges.ships());
		for (UUID player : exchanges.players()) {
			if (players.add(player)) {
				shipQueue.addAll(touchedShips.getOrDefault(player, List.of()));
			}
		}
	}

	/**
	 * Écriture immédiate abandonnée : rien n'est écrit ni repris ; les retenues orphelines de l'ensemble sont rendues sans être
	 * réécrites (vanilla reprend la main, comme avant le lot F) ; la sauvegarde suivante écrit tout.
	 */
	private static void abandon(Set<Place> places, String reason) {
		ORPHANS.removeIf(place -> {
			if (places.contains(place)) {
				release(place);
				return true;
			}
			return false;
		});
		SpaceCraft.LOGGER.debug("Écriture immédiate de {} chunks d'entités abandonnée ({}) : laissée à la sauvegarde", places.size(), reason);
	}

	/** Échéance d'une écriture immédiate qui commence maintenant. */
	private static long expiry(MinecraftServer server) {
		return server.getTickCount() + (long) PENDING_TICKS;
	}

	/**
	 * Écrit tout de suite les entités d'un chunk ({@code storeChunkSections} de vanilla). Faux si elles sont encore en lecture, ou si
	 * le niveau ne sauvegarde pas ({@code /save-off}). Seule, elle ne garde pas le disque cohérent : passer par {@link #writeTogether}.
	 */
	public static boolean storeEntitiesNow(ServerLevel level, ChunkPos chunk) {
		if (level.noSave() || !level.areEntitiesLoaded(chunk.pack())) {
			return false;
		}
		return ((PersistentEntitySectionManagerInvoker) ((ServerLevelEntitiesAccessor) level).spacecraft$entityManager())
			.spacecraft$storeChunkSections(chunk.pack(), entity -> {
			});
	}

	/**
	 * Écrit tout de suite les chunks de terrain modifiés qui contiennent ces positions (celle de la sauvegarde anticipée, sans délai),
	 * ceux des positions {@code first} d'abord, {@value #MAX_TERRAIN_CHUNKS_NOW} au plus : chacun est copié sur le thread serveur. Les
	 * autres restent marqués à écrire et suivent la sauvegarde anticipée de vanilla (20 chunks par tick, 10 s au plus pour un chunk
	 * écrit depuis peu).
	 */
	static void saveTerrainNow(ServerLevel level, Collection<BlockPos> positions, Collection<BlockPos> first) {
		long start = System.nanoTime();
		LongLinkedOpenHashSet chunks = new LongLinkedOpenHashSet();
		for (BlockPos pos : first) {
			chunks.add(ChunkPos.pack(pos));
		}
		for (BlockPos pos : positions) {
			chunks.add(ChunkPos.pack(pos));
		}
		lastTerrainChunks = chunks.size();
		int saved = 0;
		if (!level.noSave()) {
			ChunkMapAccessor access = (ChunkMapAccessor) level.getChunkSource().chunkMap;
			for (long key : chunks) {
				if (saved >= MAX_TERRAIN_CHUNKS_NOW) {
					break;
				}
				ChunkHolder holder = access.spacecraft$getVisibleChunkIfPresent(key);
				if (holder == null || !holder.isReadyForSaving()) {
					// Promotion du chunk en cours (futurs de génération ou de passage à un statut supérieur pas terminés) : vanilla
					// n'écrit pas un tel chunk ; la sauvegarde anticipée s'en charge une fois la promotion faite.
					continue;
				}
				ChunkAccess chunk = holder.getLatestChunk();
				if (chunk instanceof LevelChunk && chunk.isUnsaved() && access.spacecraft$save(chunk)) {
					saved++;
				}
			}
		}
		lastTerrainWritten = saved;
		lastTerrainNanos = System.nanoTime() - start;
	}

	/**
	 * Fin de tick serveur : écritures en attente et vaisseaux à écrire, ensemble, dès que leurs chunks sont prêts. Une écriture bloquée
	 * ne coûte que le test de son chunk bloquant ; à l'échéance, elle est abandonnée.
	 */
	static void writePending(MinecraftServer server) {
		if (UNWRITTEN.isEmpty() && PENDING.isEmpty()) {
			return;
		}
		UNWRITTEN.values().removeIf(ship -> ship.isRemoved() || ship.isStaleCopy() || !(ship.level() instanceof ServerLevel));
		long now = server.getTickCount();
		Set<Place> seeds = new LinkedHashSet<>();
		Set<UUID> ships = new LinkedHashSet<>();
		List<Terrain> terrain = new ArrayList<>();
		Exchanges exchanges = new Exchanges(new LinkedHashSet<>(), new LinkedHashSet<>());
		long expiry = now + PENDING_TICKS;
		for (Iterator<Pending> it = PENDING.iterator(); it.hasNext(); ) {
			Pending pending = it.next();
			if (pending.blocking() == null || ready(pending.blocking())) {
				seeds.addAll(pending.seeds());
				ships.addAll(pending.ships());
				terrain.addAll(pending.terrain());
				exchanges.players().addAll(pending.exchanges().players());
				exchanges.ships().addAll(pending.exchanges().ships());
				expiry = Math.min(expiry, pending.expiry());
				it.remove();
			} else if (now >= pending.expiry()) {
				abandon(pending.closure(), "chunk " + pending.blocking().chunk() + " toujours pas prêt");
				it.remove();
			}
		}
		// Test bon marché avant de construire l'ensemble : un vaisseau dont le chunk n'est pas prêt attend sans rien parcourir.
		for (Iterator<ShipEntity> it = UNWRITTEN.values().iterator(); it.hasNext(); ) {
			ShipEntity ship = it.next();
			Place place = Place.of(ship);
			if (ready(place)) {
				seeds.add(place);
				ships.add(ship.getUUID());
				it.remove();
			}
		}
		if (!seeds.isEmpty() || !exchanges.isEmpty()) {
			writeTogether(server, seeds, ships, exchanges, terrain, expiry);
		}
	}

	private static boolean ready(Place place) {
		return !place.level().noSave() && place.level().areEntitiesLoaded(place.chunk().pack());
	}

	/**
	 * Le vaisseau vient d'être écrit en {@code place} : nouvelle ancre, retenues et épingle rendues, groupe quitté. Ses échanges ne sont
	 * oubliés que s'ils ont été écrits avec lui ({@code whole}).
	 */
	private static void written(ShipEntity ship, Place place, boolean whole) {
		UNWRITTEN.remove(ship.getUUID());
		State state = STATES.computeIfAbsent(ship.getUUID(), uuid -> new State());
		releaseAll(state);
		leaveGroup(ship.getUUID(), state);
		if (whole) {
			state.touchedBy = null;
			state.undocked = null;
		}
		state.written = place;
		TransitSaves.onWritten(ship);
	}

	/**
	 * Fin d'une sauvegarde (automatique, {@code save-all}, arrêt). Chaque vaisseau chargé d'un niveau sauvegardé, entités de son
	 * chunk chargées, vient d'être écrit là : c'est sa nouvelle ancre. Toutes les retenues et épingles des niveaux sauvegardés sont
	 * rendues (leurs chunks viennent d'être écrits), ainsi que les écritures en attente de ces niveaux ; un vaisseau manqué (entités de
	 * son chunk encore en lecture) est écrit dès qu'elles le sont. Les passages orbitaux écrits à la sauvegarde précédente sont
	 * confirmés au registre.
	 */
	public static void afterSave(MinecraftServer server, boolean flush, boolean force) {
		TransitSaves.confirmWritten(server);
		Set<UUID> seen = new HashSet<>();
		Set<ServerLevel> saved = new HashSet<>();
		for (ServerLevel level : server.getAllLevels()) {
			if (force || !level.noSave()) {
				saved.add(level);
			}
		}
		for (ServerLevel level : server.getAllLevels()) {
			for (ShipEntity ship : List.copyOf(ShipManager.get(level).ships())) {
				if (ship.isRemoved() || ship.isStaleCopy() || ship.level() != level) {
					continue;
				}
				seen.add(ship.getUUID());
				if (!saved.contains(level)) {
					continue;
				}
				if (level.areEntitiesLoaded(ship.chunkPosition().pack())) {
					written(ship, Place.of(ship), true);
				} else {
					missed(ship, saved);
				}
			}
		}
		for (Iterator<Map.Entry<UUID, State>> it = STATES.entrySet().iterator(); it.hasNext(); ) {
			Map.Entry<UUID, State> entry = it.next();
			if (!seen.contains(entry.getKey())) {
				// Plus chargé nulle part sans être passé par le déchargement ni la destruction : rien de plus à protéger.
				State state = entry.getValue();
				state.holds.removeIf(place -> releaseIfSaved(place, saved));
				if (state.pin != null && releaseIfSaved(state.pin, saved)) {
					state.pin = null;
				}
				if (state.holds.isEmpty() && state.pin == null) {
					leaveGroup(entry.getKey(), state);
					it.remove();
				}
			}
		}
		ORPHANS.removeIf(place -> releaseIfSaved(place, saved));
		PENDING.removeIf(pending -> pending.seeds().stream().allMatch(place -> saved.contains(place.level())));
		if (flush) {
			// Sauvegarde complète : les écritures sont terminées.
			TransitSaves.confirmWritten(server);
		}
	}

	/** Vaisseau que la sauvegarde n'a pas écrit : retenues des niveaux sauvegardés rendues (déjà réécrites), écrit dès que possible. */
	private static void missed(ShipEntity ship, Set<ServerLevel> saved) {
		State state = STATES.computeIfAbsent(ship.getUUID(), uuid -> new State());
		state.holds.removeIf(place -> releaseIfSaved(place, saved));
		if (state.pin != null && releaseIfSaved(state.pin, saved)) {
			state.pin = null;
		}
		state.written = null;
		UNWRITTEN.put(ship.getUUID(), ship);
		SpaceCraft.LOGGER.debug("Vaisseau {} : chunk {} encore en lecture à la sauvegarde, écrit dès qu'il sera chargé", ship.getUUID(),
			ship.chunkPosition());
	}

	// --- Tickets et groupes ---------------------------------------------------------------------------

	private static void pin(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level) || ship.isRemoved()) {
			return;
		}
		State state = STATES.computeIfAbsent(ship.getUUID(), uuid -> new State());
		Place here = new Place(level, ship.chunkPosition());
		if (state.pin == null) {
			acquire(here);
			state.pin = here;
		} else {
			onMoved(ship);
		}
	}

	/** Met deux vaisseaux dans le même groupe d'épingles (réunit leurs groupes). */
	private static void group(UUID a, UUID b) {
		State sa = STATES.computeIfAbsent(a, uuid -> new State());
		State sb = STATES.computeIfAbsent(b, uuid -> new State());
		if (sa.group == null && sb.group == null) {
			PinGroup group = new PinGroup();
			group.members.add(a);
			group.members.add(b);
			sa.group = group;
			sb.group = group;
		} else if (sa.group == null) {
			sb.group.members.add(a);
			sa.group = sb.group;
		} else if (sb.group == null) {
			sa.group.members.add(b);
			sb.group = sa.group;
		} else if (sa.group != sb.group) {
			PinGroup keep = sa.group.members.size() >= sb.group.members.size() ? sa.group : sb.group;
			PinGroup drop = keep == sa.group ? sb.group : sa.group;
			for (UUID member : drop.members) {
				keep.members.add(member);
				State state = STATES.get(member);
				if (state != null) {
					state.group = keep;
				}
			}
		}
	}

	private static void leaveGroup(UUID ship, State state) {
		if (state.group != null) {
			state.group.members.remove(ship);
			state.group = null;
		}
	}

	/** Les autres vaisseaux chargés de ce groupe sont écrits dès que possible (en fin de tick, ensemble). */
	private static void queuePartners(UUID ship, PinGroup group) {
		for (UUID member : group.members) {
			if (!member.equals(ship)) {
				ShipEntity partner = findLoaded(member);
				if (partner != null) {
					UNWRITTEN.put(member, partner);
				}
			}
		}
	}

	private static @Nullable ShipEntity findLoaded(UUID uuid) {
		State state = STATES.get(uuid);
		if (state == null || state.pin == null) {
			return null;
		}
		return state.pin.level().getEntity(uuid) instanceof ShipEntity ship && !ship.isRemoved() ? ship : null;
	}

	/** Retient {@code place} pour ce vaisseau (une seule fois). */
	private static void hold(State state, Place place) {
		if (!state.holds.contains(place)) {
			acquire(place);
			state.holds.add(place);
		}
	}

	/** Reprend une retenue déjà acquise (fusion) : rendue tout de suite si elle fait doublon. */
	private static void adopt(State state, Place place) {
		if (state.holds.contains(place)) {
			release(place);
		} else {
			state.holds.add(place);
		}
	}

	private static void releaseAll(State state) {
		for (Place place : state.holds) {
			release(place);
		}
		state.holds.clear();
		if (state.pin != null) {
			release(state.pin);
			state.pin = null;
		}
	}

	private static boolean releaseIfSaved(Place place, Set<ServerLevel> saved) {
		if (!saved.contains(place.level())) {
			return false;
		}
		release(place);
		return true;
	}

	private static void acquire(Place place) {
		SharedTickets.acquire(place.level(), HOLD, place.chunk(), 0);
	}

	private static void release(Place place) {
		SharedTickets.release(place.level(), HOLD, place.chunk(), 0);
	}

	private static void forgetLevel(ServerLevel level) {
		for (Iterator<Map.Entry<UUID, State>> it = STATES.entrySet().iterator(); it.hasNext(); ) {
			Map.Entry<UUID, State> entry = it.next();
			State state = entry.getValue();
			state.holds.removeIf(place -> place.level() == level);
			if (state.pin != null && state.pin.level() == level) {
				state.pin = null;
			}
			if (state.written != null && state.written.level() == level) {
				state.written = null;
			}
			if (state.holds.isEmpty() && state.pin == null && state.written == null) {
				leaveGroup(entry.getKey(), state);
				it.remove();
			}
		}
		ORPHANS.removeIf(place -> place.level() == level);
		PENDING.removeIf(pending -> pending.seeds().stream().anyMatch(place -> place.level() == level));
		UNWRITTEN.values().removeIf(ship -> ship.level() == level);
	}

	// --- Tests, débogage ---------------------------------------------------------------------------

	/** Chunks retenus jusqu'à la prochaine écriture de ce vaisseau (copie). */
	public static List<Place> holds(UUID ship) {
		State state = STATES.get(ship);
		return state == null ? List.of() : List.copyOf(state.holds);
	}

	/** Chunk où ce vaisseau est sur disque selon la garde, ou null. */
	public static @Nullable Place written(UUID ship) {
		State state = STATES.get(ship);
		return state == null ? null : state.written;
	}

	/** Chunk de l'épingle de ce vaisseau, ou null. */
	public static @Nullable Place pin(UUID ship) {
		State state = STATES.get(ship);
		return state == null ? null : state.pin;
	}

	/** Autres vaisseaux du groupe d'épingles de ce vaisseau (copie, vide sans groupe). */
	public static Set<UUID> partners(UUID ship) {
		State state = STATES.get(ship);
		if (state == null || state.group == null) {
			return Set.of();
		}
		Set<UUID> others = new HashSet<>(state.group.members);
		others.remove(ship);
		return others;
	}

	/** Écritures immédiates en attente (fin de tick ou chunk pas prêt). */
	public static int pendingWrites() {
		return PENDING.size();
	}

	/** Vaisseau en attente d'écriture. */
	public static boolean isUnwritten(UUID ship) {
		return UNWRITTEN.containsKey(ship);
	}

	/** Retenues de vaisseaux détruits ou désassemblés, pas encore réécrites. */
	public static int orphans() {
		return ORPHANS.size();
	}
}
