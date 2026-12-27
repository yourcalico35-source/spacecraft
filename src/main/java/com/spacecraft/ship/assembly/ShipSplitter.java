package com.spacecraft.ship.assembly;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.menu.SEMenu;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.grid.construction.ConstructionAccess;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.logic.LogThrottle;
import com.spacecraft.network.payload.ShipSplitPayload;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.SafeArrival;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.joint.JointBases;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.grid.ShipFurnace;
import com.spacecraft.ship.interact.HeldContents;
import com.spacecraft.ship.interact.ShipBreakTracker;
import com.spacecraft.ship.interact.ShipCraftingMenu;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ExtractedBlocks;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.respawn.RespawnService;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Scission des vaisseaux (P8_DESIGN §6.2 à §6.4, lot C). Un bloc retiré d'un vaisseau ({@link ShipTopologyHooks}) est noté ;
 * en fin de tick du niveau, phase {@link ShipTopologyHooks#TOPOLOGY_PHASE} (après la physique, les dégâts et le placement
 * des joueurs attachés, avant l'amarrage et la sauvegarde automatique), les retraits du tick sont vérifiés ensemble
 * ({@link ShipConnectivity}) et chaque morceau détaché devient un vaisseau ({@link #splitOff}) qui garde le repère local de
 * l'ancien (D8) : rien n'est réindexé, la vitesse de chaque morceau est celle de son centre de masse ({@code v + ω×r}).
 *
 * <p>Ce qui reste dans l'entité est la plus grande composante (à égalité : celle du poste du pilote aux commandes, puis la
 * plus petite position). Un morceau sans aucune forme de collision (torche, levier…) est dissous en objets plutôt que de
 * devenir un vaisseau fantôme (§6.4). Garde : chunk du futur centre de masse au moins « block ticking », sinon nouvel
 * essai 20 ticks plus tard (le morceau reste solidaire). Thread du serveur.
 *
 * <p>Audit de sécurité du 2026-12-05, 5.H3 (vaisseau « peigne » dont on coupe le dos : des milliers de morceaux d'un coup) :
 * <ul>
 *   <li>les block entities de l'ancien vaisseau sont vidées dans son stockage une seule fois par passe, et non une fois par morceau
 *       (O(morceaux × block entities) ; chaque morceau recopie de toute façon l'état vivant des siennes, {@code ShipEntity#copyBlocks}) ;</li>
 *   <li>en multijoueur ({@link GridAgent#ownerRequired}), au plus {@link ShipSettings#splitPiecesPerTick} morceaux par niveau et par
 *       tick ; les autres restent solidaires et partent aux ticks suivants (mêmes suites : {@code ShipSaves.onSplit} et
 *       {@code GridDamage.onSplit} pour chacun). Les morceaux décidés à la première passe sont gardés en file ({@link Pending#queue})
 *       tant que le stockage du vaisseau (même objet, même version) ne change pas : pas de nouvel étiquetage à chaque tick. La file ne
 *       garde que des morceaux remis par le plafond : la garde est vérifiée avant de prendre une place du tick, un morceau qu'elle reporte
 *       ne compte pas dans le budget et n'entre jamais dans la file ; refusé par le niveau, il en sort (contre-revue du lot D, BL2 et sa
 *       variante) ; ses retraits restent notés et la connexité est revérifiée {@link #RETRY_TICKS} ticks plus tard, comme avant le lot,
 *       sauf si rien n'a changé et qu'aucun morceau reporté n'est encore dans un chunk simulé ({@link #stillDeferred}).
 *       Un vaisseau plafonné repasse en fin de file des vaisseaux en attente ; quand le budget du tick est épuisé, les suivants
 *       attendent sans rien recalculer. À taille égale, le morceau gardé reste celui de la première passe ({@link Pending#keptAnchor}).
 *       Files et retraits pas encore examinés sont terminés sans plafond à l'arrêt du serveur ({@link #finishQueued}) ; une fusion
 *       les attend ({@link #splitPending}) ; un vaisseau qui a une file retient ses chunks au plus {@link #QUEUE_TICKET_TICKS} ticks
 *       après les retraits qui l'ont décidée, nouveaux essais compris ({@link #holdsChunks}, {@code ShipEntity#wantsChunkTicket}).
 *       Solo : aucun plafond, aucune file, comportement inchangé ;</li>
 *   <li>une ligne de journal INFO par passe (bilan), limitée ({@link LogThrottle#flood}) ; le détail de chaque morceau passe en
 *       DEBUG.</li>
 * </ul>
 */
public final class ShipSplitter {
	/** Délai (ticks) avant un nouvel essai d'une scission refusée par la garde. */
	public static final int RETRY_TICKS = 20;

	/**
	 * Durée (ticks) au plus pendant laquelle un vaisseau retient ses chunks pour sa file de scission (morceaux remis par le plafond),
	 * comptée depuis les retraits qui l'ont décidée : une file se vide en quelques ticks ; un nouvel essai après un report ou une file
	 * redécidée garde cette date, si bien que la borne vaut pour toute la suite des files d'une scission et qu'aucun vaisseau ne devient
	 * un chargeur de chunks permanent (contre-revue du lot D).
	 */
	public static final long QUEUE_TICKET_TICKS = 200L;

	/** Clé de position absente ({@link Pending#keptAnchor}). */
	static final long NO_ANCHOR = Long.MIN_VALUE;
	/** Aucun nouvel essai prévu pour un morceau reporté ({@link Pending#deferredRetryAt}). */
	private static final long NO_RETRY = Long.MIN_VALUE;

	/** Retraits en attente d'un vaisseau. */
	private static final class Pending {
		/**
		 * Retraits à vérifier ; pendant une file, ceux de la première passe (pour revérifier si le stockage change) ; après un morceau
		 * reporté par la garde, gardés pour le nouvel essai.
		 */
		final LongOpenHashSet removed = new LongOpenHashSet();
		/** Des retraits n'ont pas encore été examinés (aucune passe ne les a vus) : une fusion attend, l'arrêt les termine. */
		boolean unchecked;
		long retryAt = Long.MIN_VALUE;
		boolean fullLabel;
		/**
		 * Multijoueur : morceaux décidés que le plafond du tick a remis à plus tard, valables tant que le stockage reste
		 * {@link #queueStorage} à la version {@link #version} (les morceaux partis n'en touchent pas un autre : chacun est une
		 * composante fermée).
		 */
		@Nullable List<LongOpenHashSet> queue;
		@Nullable ShipBlockStorage queueStorage;
		long version;
		/**
		 * Tick de la dernière passe née de retraits nouveaux ({@link #unchecked}) : les chunks ne sont retenus pour la file que
		 * {@link #QUEUE_TICKET_TICKS} ticks après. Un nouvel essai après un report, ou une file redécidée, ne la change pas.
		 */
		long queuedAt;
		/** Morceau reporté par la garde ou refusé pendant cette file : nouvel essai complet à ce tick, une fois la file vide. */
		long deferredRetryAt = NO_RETRY;
		/**
		 * Centres de masse locaux des morceaux reportés par la garde depuis le dernier étiquetage ({@code null} : aucun), avec le stockage
		 * et sa version à la fin de la dernière passe ({@link #stillDeferred}).
		 */
		@Nullable List<Vec3> deferredCenters;
		@Nullable ShipBlockStorage deferredStorage;
		long deferredVersion;
		/** Un morceau a été refusé autrement que par la garde (niveau) depuis le dernier étiquetage : le nouvel essai réétiquette. */
		boolean deferredOther;
		/** Un bloc du morceau gardé à la première passe : à taille égale, ce morceau reste gardé si la connexité est revérifiée. */
		long keptAnchor = NO_ANCHOR;
	}

	/** Issue d'une scission. */
	public enum Outcome {
		/** Le morceau est devenu un vaisseau. */
		SPLIT,
		/** Le morceau, sans forme de collision, a été dissous en objets. */
		DISSOLVED,
		/** Garde : chunk du morceau pas assez chargé, nouvel essai plus tard ; rien n'a changé. */
		DEFERRED,
		/** Refusé (vaisseau inutilisable, ajout du morceau refusé par le niveau) ; rien n'a changé. */
		FAILED
	}

	private record Seated(ServerPlayer player, BlockPos seat, boolean controller) {
	}

	/** Une passe de scission d'un vaisseau ({@link #process}) : un seul vidage des block entities, bilan d'une ligne. */
	static final class Pass {
		boolean flushed;
		int split;
		int splitBlocks;
		int dissolved;
		int dissolvedBlocks;
		int dissolvedItems;
		int deferred;
		int failed;
		int postponed;
		final List<String> children = new ArrayList<>();
	}

	/** Morceaux traités au tick {@code tick} dans un niveau (plafond multijoueur). */
	private static final class TickBudget {
		long tick = Long.MIN_VALUE;
		int used;
	}

	private record Attached(ServerPlayer player, ShipAttachment attachment) {
	}

	private static final Map<ServerLevel, Map<ShipEntity, Pending>> LEVELS = new IdentityHashMap<>();
	private static final Map<ServerLevel, TickBudget> BUDGETS = new IdentityHashMap<>();
	/** Bilan des passes : une ligne INFO par passe, limitée (audit 5.M2 et 5.H3). */
	private static final LogThrottle PASS_LOG = LogThrottle.flood();
	/** Vrai pendant {@link #finishQueued} : aucun plafond. */
	private static boolean uncapped;

	/** Compteurs (tests, débogage). */
	public static int splits;
	public static int dissolutions;
	public static int deferrals;
	public static int failures;
	public static int fullLabelings;
	/** Vérifications de connexité faites (seeds, partielles ou complètes) : une par passe recalculée, aucune pour une file reprise. */
	public static int labelings;
	/** Vidages des block entities de l'ancien vaisseau (un par passe au plus), morceaux remis au tick suivant (plafond). */
	public static int blockEntityFlushes;
	public static int postponements;
	/** Bilans de passe (une ligne INFO chacun, avant limitation du journal) : un par passe, et non un par morceau. */
	public static int passReports;
	/** Dernière vérification de connexité : cases visitées et durée (ns) ; dernière scission : durée (ns). */
	public static int lastVisited;
	public static long lastCheckNanos;
	public static long lastSplitNanos;

	private ShipSplitter() {
	}

	/**
	 * Inscription (initialisation du mod) : écouteur des retraits de blocs, et phase de topologie (scissions, puis fusions
	 * {@link MergeService}).
	 */
	public static void initialize() {
		ShipTopologyHooks.registerBlockRemoved(ShipSplitter::onBlockRemoved);
		ServerTickEvents.END_LEVEL_TICK.register(ShipTopologyHooks.TOPOLOGY_PHASE, level -> {
			tick(level);
			MergeService.tick(level);
		});
		ServerLevelEvents.UNLOAD.register((server, level) -> {
			LEVELS.remove(level);
			BUDGETS.remove(level);
		});
		// Files en mémoire seulement : terminées sans plafond avant la sauvegarde de l'arrêt (sinon des dents resteraient soudées).
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			for (ServerLevel level : List.copyOf(LEVELS.keySet())) {
				finishQueued(level);
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			LEVELS.clear();
			BUDGETS.clear();
		});
	}

	/** Un bloc du vaisseau vient de devenir de l'air : noté, vérifié en phase de topologie. */
	static void onBlockRemoved(ShipEntity ship, BlockPos local) {
		if (ship.level() instanceof ServerLevel level && !ship.isStaleCopy()) {
			Pending state = LEVELS.computeIfAbsent(level, l -> new LinkedHashMap<>()).computeIfAbsent(ship, s -> new Pending());
			state.removed.add(local.asLong());
			state.unchecked = true;
		}
	}

	/** Le vaisseau a des retraits en attente de vérification (tests). */
	public static boolean hasPending(ShipEntity ship) {
		Map<ShipEntity, Pending> pending = ship.level() instanceof ServerLevel level ? LEVELS.get(level) : null;
		return pending != null && pending.containsKey(ship);
	}

	private static @Nullable Pending state(ShipEntity ship) {
		Map<ShipEntity, Pending> pending = ship.level() instanceof ServerLevel level ? LEVELS.get(level) : null;
		return pending == null ? null : pending.get(ship);
	}

	/** Le vaisseau a-t-il des morceaux décidés que le plafond du tick a remis à plus tard (file multijoueur) ? */
	public static boolean hasQueuedPieces(ShipEntity ship) {
		Pending state = state(ship);
		return state != null && state.queue != null;
	}

	/**
	 * Une scission du vaisseau est-elle en cours : file de morceaux remis par le plafond, ou retraits pas encore examinés (vaisseau
	 * passé faute de budget, gel d'une explosion) ? Une fusion attend qu'il n'y en ait plus. Un morceau seulement reporté par la garde
	 * n'en est pas une : il réessaie toutes les {@link #RETRY_TICKS} ticks, comme avant le lot, sans rien bloquer (contre-revue du lot D, BL2).
	 */
	public static boolean splitPending(ShipEntity ship) {
		Pending state = state(ship);
		return state != null && (state.queue != null || state.unchecked);
	}

	/**
	 * Le vaisseau doit-il retenir ses chunks pour sa scission ? Seulement pour une file de morceaux remis par le plafond, et au plus
	 * {@link #QUEUE_TICKET_TICKS} ticks après qu'elle a été décidée ({@code ShipEntity#wantsChunkTicket}).
	 */
	public static boolean holdsChunks(ShipEntity ship) {
		Pending state = state(ship);
		return state != null && state.queue != null && holdsChunks(state.queuedAt, ship.level().getGameTime());
	}

	/** Borne de durée de {@link #holdsChunks(ShipEntity)} : file décidée au tick {@code queuedAt}, temps {@code now} (pur, tests). */
	static boolean holdsChunks(long queuedAt, long now) {
		return now >= queuedAt && now - queuedAt <= QUEUE_TICKET_TICKS;
	}

	/** Termine sans plafond la scission en cours de ce vaisseau (fusion appelée directement) ; la garde vaut toujours. */
	public static void finishQueued(ShipEntity ship) {
		if (ship.level() instanceof ServerLevel level && splitPending(ship)) {
			finish(level, ship);
		}
	}

	/** Termine sans plafond les scissions en cours du niveau (arrêt du serveur) ; la garde vaut toujours. */
	public static void finishQueued(ServerLevel level) {
		Map<ShipEntity, Pending> pending = LEVELS.get(level);
		if (pending == null) {
			return;
		}
		for (ShipEntity ship : List.copyOf(pending.keySet())) {
			Pending state = pending.get(ship);
			if (state != null && (state.queue != null || state.unchecked)) {
				finish(level, ship);
			}
		}
	}

	private static void finish(ServerLevel level, ShipEntity ship) {
		Map<ShipEntity, Pending> pending = LEVELS.get(level);
		Pending state = pending == null ? null : pending.get(ship);
		if (state == null) {
			return;
		}
		uncapped = true;
		try {
			state.retryAt = Long.MIN_VALUE;
			if (usable(ship, level)) {
				process(level, ship, state);
			}
		} finally {
			uncapped = false;
		}
		if ((state.removed.isEmpty() && state.queue == null) || !usable(ship, level)) {
			pending.remove(ship);
		}
	}

	private static boolean usable(ShipEntity ship, ServerLevel level) {
		return !ship.isRemoved() && !ship.isStaleCopy() && !ship.isUnreadable() && ship.level() == level;
	}

	// --- Phase de topologie ------------------------------------------------------------------------

	/** Retraits du tick vérifiés vaisseau par vaisseau (phase de topologie ; publique pour les GameTests). */
	public static void tick(ServerLevel level) {
		Map<ShipEntity, Pending> pending = LEVELS.get(level);
		if (pending == null || pending.isEmpty()) {
			return;
		}
		long now = level.getGameTime();
		for (ShipEntity ship : List.copyOf(pending.keySet())) {
			Pending state = pending.get(ship);
			if (state == null) {
				continue;
			}
			if (!usable(ship, level)) {
				pending.remove(ship);
				continue;
			}
			if (now < state.retryAt) {
				continue;
			}
			// Explosion en cours de tranches sur ce vaisseau (au plus quelques dizaines de ticks) : la scission attend sa fin.
			if (ShipTopologyHooks.splitHeld(ship)) {
				continue;
			}
			// Multijoueur, plus aucun morceau possible ce tick : rien n'est recalculé, le vaisseau garde sa place (revue I1).
			if (budgetExhausted(level)) {
				continue;
			}
			boolean capped = process(level, ship, state);
			if (state.removed.isEmpty() && state.queue == null) {
				pending.remove(ship);
			} else if (capped) {
				// Plafonné : en fin de file, les autres vaisseaux en attente passent avant lui au tick suivant.
				pending.remove(ship);
				pending.put(ship, state);
			}
		}
	}

	/** Vérifie tout de suite les retraits en attente de ce vaisseau (GameTests : résultat dans le même tick). */
	public static void processNow(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return;
		}
		Map<ShipEntity, Pending> pending = LEVELS.get(level);
		Pending state = pending == null ? null : pending.get(ship);
		if (state == null) {
			return;
		}
		// Tout de suite, y compris un nouvel essai après un morceau reporté par la garde ou refusé (le plafond vaut toujours).
		state.retryAt = Long.MIN_VALUE;
		if (usable(ship, level)) {
			process(level, ship, state);
		}
		if ((state.removed.isEmpty() && state.queue == null) || !usable(ship, level)) {
			pending.remove(ship);
		}
	}

	/**
	 * Connexité après les retraits, puis scission des morceaux ; les retraits sont remis en attente si rien n'est décidé. Multijoueur :
	 * file des morceaux décidés reprise sans nouvel étiquetage tant que le stockage n'a pas changé. Vrai si le plafond du tick a remis
	 * des morceaux à plus tard.
	 */
	private static boolean process(ServerLevel level, ShipEntity ship, Pending state) {
		ShipBlockStorage storage = ship.getStorage();
		boolean requeued = false;
		if (state.queue != null) {
			if (state.queueStorage == storage && state.version == storage.modificationCount()) {
				return runQueue(level, ship, state, state.queue);
			}
			// Stockage modifié ou remplacé (même version possible : /data merge entity) depuis la dernière passe : morceaux à redécider,
			// depuis les retraits gardés. La file redécidée garde sa date : des retraits répétés ne prolongent pas la retenue des chunks.
			state.queue = null;
			state.queueStorage = null;
			requeued = true;
		}
		if (stillDeferred(level, ship, state, storage)) {
			// Nouvel essai d'un report sans rien de changé : les morceaux reportés le seraient encore, aucun étiquetage pour rien.
			state.retryAt = level.getGameTime() + RETRY_TICKS;
			return false;
		}
		long start = System.nanoTime();
		LongOpenHashSet removed = new LongOpenHashSet(state.removed);
		state.removed.clear();
		// Passe née de retraits nouveaux, et non d'un nouvel essai après un report : seule une telle passe date la file.
		boolean fresh = state.unchecked;
		state.unchecked = false;
		state.deferredRetryAt = NO_RETRY;
		forgetDeferred(state);
		int total = storage.blockCount();
		if (total == 0) {
			state.keptAnchor = NO_ANCHOR;
			return false;
		}
		labelings++;
		ShipConnectivity.Cells cells = pos -> !storage.getBlockState(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos)).isAir();
		LongArrayList seeds = ShipConnectivity.seeds(cells, removed);
		if (seeds.size() <= 1 && !state.fullLabel) {
			lastVisited = 0;
			lastCheckNanos = System.nanoTime() - start;
			state.keptAnchor = NO_ANCHOR;
			return false;
		}
		List<LongOpenHashSet> components;
		boolean restStays;
		if (state.fullLabel || seeds.size() > ShipSettings.splitSeedLimit) {
			// Retraits groupés (choc, foreuse) ou budget dépassé au tick précédent : étiquetage complet, O(N).
			state.fullLabel = false;
			fullLabelings++;
			LongArrayList all = new LongArrayList(total);
			storage.forEachBlock((x, y, z, blockState) -> all.add(BlockPos.asLong(x, y, z)));
			components = ShipConnectivity.components(cells, all.iterator());
			restStays = false;
			lastVisited = all.size();
		} else {
			ShipConnectivity.Result result = ShipConnectivity.fromSeeds(cells, seeds, total, ShipSettings.splitScanBudget);
			lastVisited = result.visited();
			if (!result.complete()) {
				SpaceCraft.LOGGER.debug("Vaisseau {} : connexité non décidée en {} cases, étiquetage complet au tick suivant", ship.getId(),
					result.visited());
				state.fullLabel = true;
				state.removed.addAll(removed);
				state.unchecked = true;
				state.retryAt = level.getGameTime() + 1;
				lastCheckNanos = System.nanoTime() - start;
				return false;
			}
			if (!result.splits()) {
				lastCheckNanos = System.nanoTime() - start;
				state.keptAnchor = NO_ANCHOR;
				return false;
			}
			restStays = result.rest() == null;
			components = restStays ? result.pieces() : result.enumerated();
		}
		lastCheckNanos = System.nanoTime() - start;
		List<LongOpenHashSet> leaving = new ArrayList<>(components);
		if (!restStays) {
			if (components.size() < 2) {
				state.keptAnchor = NO_ANCHOR;
				return false;
			}
			LongOpenHashSet keptPiece = kept(ship, components, state.keptAnchor);
			leaving.remove(keptPiece);
			state.keptAnchor = ShipConnectivity.minKey(keptPiece);
		}
		if (GridAgent.ownerRequired(level.getServer())) {
			// Multijoueur : file des morceaux décidés, reprise aux ticks suivants sans nouvel étiquetage (revue I1).
			state.removed.addAll(removed);
			// Un nouvel essai après un report, ou une file redécidée (stockage modifié), garde l'ancienne date : QUEUE_TICKET_TICKS borne
			// toute la suite des files d'une scission, et non chacune (contre-revue du lot D).
			if (fresh && !requeued) {
				state.queuedAt = level.getGameTime();
			}
			return runQueue(level, ship, state, leaving);
		}
		// Solo : tous les morceaux dans cette passe, aucun plafond ni file (comportement d'avant l'audit, un seul vidage par passe).
		state.keptAnchor = NO_ANCHOR;
		boolean deferred = false;
		Pass pass = new Pass();
		int keptBefore = storage.blockCount();
		for (LongOpenHashSet piece : leaving) {
			if (!usable(ship, level)) {
				// Vaisseau devenu inutilisable en cours de passe : plus rien à scinder ni à remettre (comme avant l'audit).
				logPass(level, ship, pass, keptBefore);
				return false;
			}
			Outcome outcome = splitOff(ship, piece, pass);
			// Garde refusée ou morceau refusé par le niveau : rien n'a changé, nouvel essai plus tard.
			deferred |= outcome == Outcome.DEFERRED || outcome == Outcome.FAILED;
		}
		if (deferred) {
			state.removed.addAll(removed);
			state.retryAt = level.getGameTime() + RETRY_TICKS;
		}
		logPass(level, ship, pass, keptBefore);
		return false;
	}

	/**
	 * Multijoueur : détache les morceaux de la file dans la limite du tick ; ceux que le plafond remet à plus tard sont gardés avec le
	 * stockage et sa version après la passe. La garde est vérifiée avant de prendre une place du tick : un morceau qu'elle reporte ne
	 * compte pas dans le budget et n'entre jamais dans la file ; refusé par le niveau, il en sort. Leurs retraits restent notés et tout est
	 * revérifié {@link #RETRY_TICKS} ticks plus tard, une fois la file vide (contre-revue du lot D, BL2 et sa variante). Vrai si le plafond a
	 * remis des morceaux à plus tard.
	 */
	private static boolean runQueue(ServerLevel level, ShipEntity ship, Pending state, List<LongOpenHashSet> queue) {
		long now = level.getGameTime();
		boolean wasQueued = state.queue != null;
		// File reprise : ses morceaux ont passé la garde en y entrant ; une fois le plafond atteint, les suivants y restent sans être revus.
		boolean resumed = queue == state.queue;
		Pass pass = new Pass();
		int keptBefore = ship.getStorage().blockCount();
		List<LongOpenHashSet> remaining = new ArrayList<>();
		boolean capped = false;
		for (LongOpenHashSet piece : queue) {
			if (!usable(ship, level)) {
				// Vaisseau devenu inutilisable en cours de passe : plus rien à scinder ni à remettre (comme avant l'audit).
				state.queue = null;
				state.queueStorage = null;
				state.removed.clear();
				state.unchecked = false;
				state.deferredRetryAt = NO_RETRY;
				state.keptAnchor = NO_ANCHOR;
				forgetDeferred(state);
				logPass(level, ship, pass, keptBefore);
				return false;
			}
			if (capped && resumed) {
				pass.postponed++;
				remaining.add(piece);
				continue;
			}
			// Garde avant le plafond : un morceau reporté ne prend pas de place du tick et n'entre pas dans la file (il ne retient pas de
			// chunks, la fusion ne l'attend pas) ; il sera redécidé depuis les retraits gardés, comme avant le lot.
			Vec3 center = centerOfMass(ship.getStorage(), piece);
			if (!guard(level, ship, piece, center, pass)) {
				if (state.deferredCenters == null) {
					state.deferredCenters = new ArrayList<>();
				}
				state.deferredCenters.add(center);
				state.deferredRetryAt = now + RETRY_TICKS;
				continue;
			}
			if (capped || !takePiece(level)) {
				// Plafond du tick atteint : ce morceau reste solidaire jusqu'à un prochain tick.
				capped = true;
				pass.postponed++;
				remaining.add(piece);
				continue;
			}
			Outcome outcome = splitOff(ship, piece, pass);
			if (outcome == Outcome.DEFERRED || outcome == Outcome.FAILED) {
				// Morceau refusé par le niveau (ou vaisseau changé entre-temps) : rien n'a changé ; il sort de la file et sera redécidé
				// depuis les retraits gardés, toujours par un nouvel étiquetage.
				state.deferredOther = true;
				state.deferredRetryAt = now + RETRY_TICKS;
			}
		}
		postponements += pass.postponed;
		if (state.deferredCenters != null) {
			// Les morceaux partis n'en touchent pas un reporté (composantes fermées) : la version d'après la passe vaut pour eux.
			state.deferredStorage = ship.getStorage();
			state.deferredVersion = ship.getStorage().modificationCount();
		}
		if (!remaining.isEmpty()) {
			state.queue = remaining;
			state.queueStorage = ship.getStorage();
			state.version = ship.getStorage().modificationCount();
			state.retryAt = now + 1;
		} else {
			state.queue = null;
			state.queueStorage = null;
			if (state.deferredRetryAt != NO_RETRY) {
				// Morceau reporté : retraits (et ancre du morceau gardé) conservés pour le nouvel essai complet.
				state.retryAt = state.deferredRetryAt;
				state.deferredRetryAt = NO_RETRY;
			} else {
				state.removed.clear();
				state.keptAnchor = NO_ANCHOR;
				forgetDeferred(state);
			}
		}
		if (wasQueued || !remaining.isEmpty()) {
			// Chunks retenus dès que la file est décidée, rendus dès qu'elle est vide : sans attendre le post-tick de la physique.
			ship.refreshChunkTicket();
		}
		logPass(level, ship, pass, keptBefore);
		return capped;
	}

	/**
	 * Nouvel essai d'une scission dont des morceaux ont été reportés par la garde : faut-il encore attendre ? Oui si rien n'a changé
	 * depuis le dernier étiquetage (aucun retrait nouveau, même stockage à la même version, aucun morceau refusé par le niveau) et si aucun
	 * morceau reporté n'a encore son centre de masse dans un chunk « block ticking » : un étiquetage donnerait les mêmes morceaux et la
	 * garde les reporterait tous. Les reports sont comptés comme s'ils avaient été essayés. Un vaisseau qui ne fait que reporter ne refait
	 * donc pas un étiquetage toutes les {@link #RETRY_TICKS} ticks ; un joueur qui revient près de lui n'attend pas davantage : le premier
	 * chunk simulé déclenche le nouvel essai complet (contre-revue du lot D).
	 */
	private static boolean stillDeferred(ServerLevel level, ShipEntity ship, Pending state, ShipBlockStorage storage) {
		List<Vec3> centers = state.deferredCenters;
		if (centers == null || state.deferredOther || state.unchecked || state.fullLabel || state.deferredStorage != storage
			|| state.deferredVersion != storage.modificationCount()) {
			return false;
		}
		ShipTransform pose = ship.getTransform();
		for (Vec3 center : centers) {
			if (ShipAssembler.isBlockTicking(level, BlockPos.containing(pose.toWorld(center)))) {
				return false;
			}
		}
		deferrals += centers.size();
		return true;
	}

	/** Oublie les morceaux reportés (nouvel étiquetage, scission terminée ou abandonnée). */
	private static void forgetDeferred(Pending state) {
		state.deferredCenters = null;
		state.deferredStorage = null;
		state.deferredOther = false;
	}

	/**
	 * Garde de la scission : le morceau, de centre de masse local {@code center}, naîtra-t-il dans un chunk au moins « block ticking » ?
	 * Sinon, report compté et noté dans la passe.
	 */
	private static boolean guard(ServerLevel level, ShipEntity old, LongOpenHashSet piece, Vec3 center, Pass pass) {
		BlockPos at = BlockPos.containing(old.getTransform().toWorld(center));
		if (ShipAssembler.isBlockTicking(level, at)) {
			return true;
		}
		deferrals++;
		pass.deferred++;
		SpaceCraft.LOGGER.debug("Vaisseau {} : scission de {} blocs reportée, chunk de {} pas assez chargé", old.getId(), piece.size(),
			at.toShortString());
		return false;
	}

	/**
	 * Un morceau de plus ce tick dans ce niveau : toujours en solo ; en multijoueur, tant que {@link ShipSettings#splitPiecesPerTick}
	 * n'est pas atteint (audit 5.H3). Sans plafond pendant {@link #finishQueued}.
	 */
	private static boolean takePiece(ServerLevel level) {
		if (uncapped || !GridAgent.ownerRequired(level.getServer())) {
			return true;
		}
		TickBudget budget = budget(level);
		if (budget.used >= Math.max(1, ShipSettings.splitPiecesPerTick)) {
			return false;
		}
		budget.used++;
		return true;
	}

	/** Multijoueur : le budget de morceaux du tick est-il épuisé dans ce niveau ? */
	private static boolean budgetExhausted(ServerLevel level) {
		return !uncapped && GridAgent.ownerRequired(level.getServer()) && budget(level).used >= Math.max(1, ShipSettings.splitPiecesPerTick);
	}

	private static TickBudget budget(ServerLevel level) {
		TickBudget budget = BUDGETS.computeIfAbsent(level, l -> new TickBudget());
		long now = level.getGameTime();
		if (budget.tick != now) {
			budget.tick = now;
			budget.used = 0;
		}
		return budget;
	}

	/** Bilan d'une passe : une ligne INFO (limitée) si quelque chose s'est passé. */
	private static void logPass(ServerLevel level, ShipEntity ship, Pass pass, int blocksBefore) {
		if (pass.split == 0 && pass.dissolved == 0 && pass.deferred == 0 && pass.failed == 0 && pass.postponed == 0) {
			return;
		}
		passReports++;
		int blocksAfter = ship.getStorage().blockCount();
		PASS_LOG.info(SpaceCraft.LOGGER, level.getServer().getTickCount(), () -> {
			String children = pass.children.size() <= 4 ? String.join(", ", pass.children)
				: String.join(", ", pass.children.subList(0, 4)) + ", …";
			return String.format(Locale.ROOT,
				"Vaisseau %d (%s) scindé : %d morceau(x) détaché(s) (%d blocs%s), %d partie(s) dissoute(s) (%d blocs, %d objet(s)), "
					+ "%d reportée(s) par la garde, %d refusée(s), %d remise(s) à plus tard ; reste %d blocs (avant : %d)",
				ship.getId(), ship.getUUID(), pass.split, pass.splitBlocks, children.isEmpty() ? "" : " : " + children, pass.dissolved,
				pass.dissolvedBlocks, pass.dissolvedItems, pass.deferred, pass.failed, pass.postponed, blocksAfter, blocksBefore);
		});
	}

	/**
	 * Composante qui reste dans l'entité : la plus grande ; à égalité, celle qui contient {@code anchor} (bloc du morceau gardé à la
	 * première passe d'une scission étalée sur plusieurs ticks, sinon {@link #NO_ANCHOR}), puis celle qui contient le poste du
	 * pilote aux commandes, puis celle de plus petite position.
	 */
	static LongOpenHashSet kept(ShipEntity ship, List<LongOpenHashSet> components, long anchor) {
		int controller = ship.seats().controllerId();
		BlockPos pilotSeat = controller == -1 ? null : ship.seats().seatOf(controller);
		long pilotKey = pilotSeat == null ? Long.MIN_VALUE : pilotSeat.asLong();
		LongOpenHashSet best = null;
		int heaviest = 0;
		for (LongOpenHashSet candidate : components) {
			int weight = weight(ship, candidate); // compté une seule fois par morceau
			if (best == null || compareForKeeping(candidate, weight, best, heaviest, anchor, pilotSeat != null, pilotKey) < 0) {
				best = candidate;
				heaviest = weight;
			}
		}
		return best;
	}

	/** Négatif si {@code a} doit rester plutôt que {@code b}. */
	static int compareForKeeping(LongOpenHashSet a, LongOpenHashSet b, long anchor, boolean hasPilot, long pilotKey) {
		return compareForKeeping(a, a.size(), b, b.size(), anchor, hasPilot, pilotKey);
	}

	/** Taille d'un morceau pour choisir celui qui reste : sans le voile d'un champ de force, qui n'est pas un bloc construit. */
	private static int weight(ShipEntity ship, LongOpenHashSet component) {
		if (ship.getStorage().builtCount() == ship.getStorage().blockCount()) {
			return component.size();
		}
		int count = 0;
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (long key : component) {
			count += ForceFieldBlock.is(ship.getBlockState(cursor.set(key))) ? 0 : 1;
		}
		return count;
	}

	private static int compareForKeeping(LongOpenHashSet a, int sizeA, LongOpenHashSet b, int sizeB, long anchor, boolean hasPilot, long pilotKey) {
		if (sizeA != sizeB) {
			return sizeA > sizeB ? -1 : 1;
		}
		if (anchor != NO_ANCHOR) {
			boolean anchorA = a.contains(anchor);
			boolean anchorB = b.contains(anchor);
			if (anchorA != anchorB) {
				return anchorA ? -1 : 1;
			}
		}
		if (hasPilot) {
			boolean pilotA = a.contains(pilotKey);
			boolean pilotB = b.contains(pilotKey);
			if (pilotA != pilotB) {
				return pilotA ? -1 : 1;
			}
		}
		return Long.compare(ShipConnectivity.minKey(a), ShipConnectivity.minKey(b));
	}

	// --- Transaction ------------------------------------------------------------------------------

	/**
	 * Détache la partie {@code piece} (positions locales occupées, fermée : aucun voisin dans le reste) du vaisseau
	 * {@code old} (P8_DESIGN §6.3) : garde, dissolution d'une partie sans forme de collision, fermeture des menus, instantanés
	 * (blocs, occupants assis, joueurs attachés et entités embarquées dont l'appui est dans la partie, liens d'amarrage, O2),
	 * création et ajout du morceau (un échec ne modifie rien), puis retrait relocalisé dans {@code old} et réinstallation dans
	 * le morceau (occupants, entités, liens des deux côtés, GPS, registre et relocalisation, liens de réapparition, O2). Les
	 * deux vaisseaux sont réveillés ; les groupes amarrés seront recomposés en phase d'amarrage.
	 */
	public static Outcome splitOff(ShipEntity old, LongOpenHashSet piece) {
		Pass pass = new Pass();
		int before = old.getStorage().blockCount();
		Outcome outcome = splitOff(old, piece, pass);
		if (old.level() instanceof ServerLevel level) {
			logPass(level, old, pass, before);
		}
		return outcome;
	}

	/** {@link #splitOff(ShipEntity, LongOpenHashSet)} au sein d'une passe : block entities vidées au premier morceau seulement. */
	static Outcome splitOff(ShipEntity old, LongOpenHashSet piece, Pass pass) {
		long start = System.nanoTime();
		if (!(old.level() instanceof ServerLevel level) || !usable(old, level) || piece.isEmpty()) {
			return Outcome.FAILED;
		}
		long now = level.getGameTime();
		ShipBlockStorage storage = old.getStorage();
		ShipTransform pose = old.getTransform();

		// 0. Garde : le morceau naîtra dans un chunk simulé.
		if (!guard(level, old, piece, centerOfMass(storage, piece), pass)) {
			return Outcome.DEFERRED;
		}

		// 1. Aucune forme de collision : dissolution en objets (§6.4).
		if (!hasCollision(storage, piece)) {
			dissolve(level, old, piece, pass);
			return Outcome.DISSOLVED;
		}

		// 2. Menus ouverts sur une block entity de la partie fermés avant la copie (anti-duplication), état vivant recopié : une seule
		// fois par passe (audit 5.H3) ; la copie des blocs du morceau relit de toute façon chacune de ses block entities.
		closeMenus(level, old, piece);
		if (!pass.flushed) {
			old.flushBlockEntities();
			pass.flushed = true;
			blockEntityFlushes++;
		}

		// 3. Instantanés, avant toute mutation.
		ExtractedBlocks extracted = old.copyBlocks(piece);
		AABB pieceBox = localBox(piece);
		List<Seated> seated = new ArrayList<>();
		List<Entity> released = new ArrayList<>();
		int controller = old.seats().controllerId();
		for (int id : old.seats().occupantIds()) {
			BlockPos seat = old.seats().seatOf(id);
			if (seat == null || !piece.contains(seat.asLong())) {
				continue;
			}
			Entity entity = level.getEntity(id);
			if (entity instanceof ServerPlayer player && player.isAlive() && !player.isRemoved() && player.getVehicle() == old) {
				seated.add(new Seated(player, seat.immutable(), id == controller));
			} else if (entity != null) {
				released.add(entity);
			}
		}
		List<Attached> attached = new ArrayList<>();
		for (ServerPlayer player : ServerShipAttachments.attachedTo(old)) {
			ShipAttachment attachment = ShipAttachable.of(player);
			if (attachment != null && player.isAlive() && leaves(storage, piece, pieceBox, attachment.actualFeet())) {
				attached.add(new Attached(player, attachment));
			}
		}
		List<CarriedEntities.Traveller> carried = new ArrayList<>();
		for (CarriedEntities.Traveller traveller : CarriedEntities.snapshot(old)) {
			if (leaves(storage, piece, pieceBox, traveller.feet())) {
				carried.add(traveller);
			}
		}
		ShipRoomManager rooms = old.existingRooms();
		ShipRoomManager.OxygenSplit oxygen = rooms == null ? null : rooms.splitOff(piece);
		PilotInput input = old.control().inputAt(now);

		// 4. Le morceau : même repère local, vitesse de son centre de masse ; apparié tout de suite avec les joueurs.
		ShipEntity child = ShipEntity.createFragment(level, extracted.storage(), old);
		sendSplitHint(old, child);
		boolean added;
		try {
			added = !TestHooks.consumeFragmentAddFailure(old.getUUID()) && level.addFreshEntity(child);
		} catch (RuntimeException e) {
			SpaceCraft.LOGGER.error("Vaisseau {} : exception à l'ajout du morceau détaché", old.getUUID(), e);
			added = false;
		}
		if (!added) {
			failures++;
			pass.failed++;
			SpaceCraft.LOGGER.error("Vaisseau {} : morceau de {} blocs refusé par le niveau ; rien n'est modifié, il reste solidaire",
				old.getUUID(), piece.size());
			return Outcome.FAILED;
		}

		// 5. Mutations de l'ancien vaisseau : occupants libérés sans position de sortie, puis retrait relocalisé.
		for (Seated entry : seated) {
			entry.player().removeVehicle();
			ServerShipAttachments.cancelSeatExit(entry.player());
			ShipBreakTracker.abort(entry.player());
		}
		for (Entity entity : released) {
			entity.removeVehicle();
		}
		CarriedEntities.release(old, carried);
		List<DockLink> links = old.dock().removeLinks(link -> piece.contains(link.selfPos().asLong()));
		Vector3d positionBefore = new Vector3d(pose.position());
		old.removeBlocksRelocated(piece);
		keepPointVelocity(old, positionBefore);
		if (rooms != null) {
			rooms.forgetAll();
			rooms.loadDeposits(oxygen.kept());
		}
		old.getCollisionBody().clearContacts();

		// 6. Réinstallation dans le morceau (même repère : mêmes postes, mêmes pieds, mêmes graines).
		for (Seated entry : seated) {
			if (!child.reseatAfterTransit(entry.player(), entry.seat())) {
				SpaceCraft.LOGGER.warn("Scission du vaisseau {} : {} n'a pas pu être rassis en {} sur le morceau {}", old.getId(),
					entry.player().getScoreboardName(), entry.seat().toShortString(), child.getId());
			} else if (entry.controller()) {
				child.control().setInput(input, now);
			}
		}
		for (Attached entry : attached) {
			if (!SafeArrival.carryOver(entry.player(), old, child, entry.attachment(), LocalMapping.IDENTITY)) {
				SpaceCraft.LOGGER.warn("Scission du vaisseau {} : {} n'a pas pu être attaché au morceau {} en {}", old.getId(),
					entry.player().getScoreboardName(), child.getId(), entry.attachment().actualFeet());
			}
		}
		for (CarriedEntities.Traveller traveller : carried) {
			Entity entity = traveller.entity();
			if (!entity.isRemoved() && !CarriedEntities.reattach(entity, child, traveller.feet(), traveller.velocity(), traveller.onGround())) {
				SpaceCraft.LOGGER.warn("Scission du vaisseau {} : {} n'a pas pu être rattachée au morceau {}", old.getId(), entity, child.getId());
			}
		}
		moveLinks(level, old, child, links);
		GpsRegistry.get(level.getServer()).relocate(old.getUUID(), child.getUUID(), pos -> piece.contains(pos.asLong()), LocalMapping.IDENTITY);
		ShipRegistry registry = ShipRegistry.get(level.getServer());
		registry.update(child);
		registry.addRelocation(new ShipRegistry.Relocation(old.getUUID(), child.getUUID(), 0, BlockPos.ZERO, Optional.of(bounds(piece)),
			old.transitEpoch(), now));
		RespawnService.relocateLinks(level.getServer(), old.getUUID(), child, pos -> piece.contains(pos.asLong()), LocalMapping.IDENTITY);
		if (oxygen != null && !oxygen.moved().isEmpty()) {
			child.rooms().loadDeposits(oxygen.moved());
		}
		// Ancien vaisseau et morceau épinglés jusqu'à leur prochaine écriture, celle de la même sauvegarde : aucun n'est écrit par un
		// déchargement avant l'autre (audit du 2026-12-05, 3.M1 : sinon un arrêt brutal doublait ou perdait le morceau).
		ShipSaves.onSplit(old, child);
		// Audit 4.H3 : le morceau garde les suites d'un éperonnage que subissait le vaisseau.
		GridDamage.onSplit(old, child);

		// 7. Groupes amarrés recomposés en phase d'amarrage ; deltas de l'ancien vaisseau diffusés avec l'apparition du morceau.
		DockingService.get(level).markDirty();
		old.flushBlockChangesNow();
		Component message = Component.translatable("message.spacecraft.split.detached", piece.size());
		notifyOccupants(old, message);
		notifyOccupants(child, message);
		splits++;
		lastSplitNanos = System.nanoTime() - start;
		pass.split++;
		pass.splitBlocks += child.getStorage().blockCount();
		pass.children.add(child.getId() + " (" + child.getUUID() + ")");
		// Détail par morceau en DEBUG ; le bilan de la passe est écrit en INFO (audit 5.M2, 5.H3).
		if (SpaceCraft.LOGGER.isDebugEnabled()) {
			SpaceCraft.LOGGER.debug(String.format(Locale.ROOT, "Vaisseau %d (%s) scindé : morceau %d (%s) de %d blocs, %.0f kg, v = %.3f m/s "
					+ "(reste %d blocs, %.0f kg ; %d assis, %d attaché(s), %d entité(s), %d lien(s) ; %.2f ms)", old.getId(), old.getUUID(),
				child.getId(), child.getUUID(), child.getStorage().blockCount(), child.getMass(), child.getVelocity().length(),
				old.getStorage().blockCount(), old.getMass(), seated.size(), attached.size(), carried.size(), links.size(), lastSplitNanos / 1.0e6));
		}
		return Outcome.SPLIT;
	}

	/**
	 * Après un retrait, le centre de masse du vaisseau s'est déplacé de {@code positionBefore} à sa position courante (le
	 * recentrage garde les blocs immobiles mais pas la vitesse) : sa vitesse devient celle de ce nouveau point du corps,
	 * {@code v + ω×(x' − x)}, comme celle du morceau (D8). Sans cela, la partie restante d'un vaisseau qui tourne perdrait la
	 * vitesse tangentielle de son centre (quantité de mouvement non conservée). Ni réveil ni contact effacé de plus.
	 */
	static void keepPointVelocity(ShipEntity ship, Vector3d positionBefore) {
		ShipTransform after = ship.getTransform();
		Vector3d angular = new Vector3d(ship.getAngularVelocity());
		if (angular.lengthSquared() == 0.0) {
			return;
		}
		Vector3d lever = new Vector3d(after.position()).sub(positionBefore);
		Vector3d velocity = new Vector3d(angular).cross(lever).add(ship.getVelocity());
		ship.setDerivedPose(new Vector3d(after.position()), new Quaterniond(after.rotation()), velocity, angular);
	}

	/** Liens d'amarrage de la partie : portés par le morceau, et l'autre extrémité réécrite (vaisseau ou connecteur du monde). */
	private static void moveLinks(ServerLevel level, ShipEntity old, ShipEntity child, List<DockLink> links) {
		for (DockLink link : links) {
			child.dock().addLink(link);
			switch (link.other()) {
				case Endpoint.ShipEndpoint shipEndpoint -> {
					if (level.getEntity(shipEndpoint.ship()) instanceof ShipEntity partner && !partner.isRemoved()) {
						partner.dock().rekey(old.getUUID(), child.getUUID(), LocalMapping.IDENTITY,
							candidate -> candidate.kind() == link.kind() && candidate.otherPos().equals(link.selfPos()));
					} else {
						SpaceCraft.LOGGER.warn("Scission du vaisseau {} : partenaire {} du lien {} non chargé ; le lien sera rompu à son retour",
							old.getUUID(), shipEndpoint.ship(), link.selfPos().toShortString());
					}
				}
				case Endpoint.WorldEndpoint worldEndpoint -> {
					BlockPos pos = worldEndpoint.pos();
					if (worldEndpoint.dimension().equals(level.dimension()) && level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null
						&& level.getBlockEntity(pos) instanceof ConnectorBlockEntity connector) {
						ConnectorBlockEntity.WorldLink worldLink = connector.worldLink();
						if (worldLink != null && worldLink.ship().equals(old.getUUID()) && worldLink.pos().equals(link.selfPos())) {
							connector.setWorldLink(new ConnectorBlockEntity.WorldLink(child.getUUID(), worldLink.pos()));
						}
					} else if (link.kind() == DockLink.Kind.JOINT && worldEndpoint.dimension().equals(level.dimension())) {
						// Tête d'une articulation dont la base est dans le monde (P9) : la base suit la tête dans le morceau.
						JointBases.rekeyWorldBase(level, pos, old.getUUID(), child.getUUID(), link.selfPos(), LocalMapping.IDENTITY);
					}
				}
			}
		}
	}

	/**
	 * Une entité part avec la partie si son appui (premier bloc non vide sous ses pieds, colonne de 3 blocs) en fait partie ;
	 * sans appui, si ses pieds sont dans la boîte de la partie élargie d'un demi-bloc.
	 */
	static boolean leaves(ShipBlockStorage storage, LongOpenHashSet piece, AABB pieceBox, Vec3 feet) {
		BlockPos support = ShipRelocations.supportOf(storage, feet);
		if (support != null) {
			return piece.contains(support.asLong());
		}
		return pieceBox.inflate(0.5).contains(feet);
	}

	/** Centre de masse local de la partie (blocs pondérés par leur masse ; centre géométrique pour une masse nulle). */
	private static Vec3 centerOfMass(ShipBlockStorage storage, LongOpenHashSet piece) {
		Vector3d weighted = new Vector3d();
		Vector3d plain = new Vector3d();
		double mass = 0.0;
		for (LongIterator it = piece.iterator(); it.hasNext(); ) {
			long key = it.nextLong();
			int x = BlockPos.getX(key);
			int y = BlockPos.getY(key);
			int z = BlockPos.getZ(key);
			double m = BlockMass.of(storage.getBlockState(x, y, z));
			weighted.add(m * (x + 0.5), m * (y + 0.5), m * (z + 0.5));
			plain.add(x + 0.5, y + 0.5, z + 0.5);
			mass += m;
		}
		Vector3d center = mass > 0.0 ? weighted.div(mass) : plain.div(Math.max(1, piece.size()));
		return new Vec3(center.x, center.y, center.z);
	}

	private static boolean hasCollision(ShipBlockStorage storage, LongOpenHashSet piece) {
		for (LongIterator it = piece.iterator(); it.hasNext(); ) {
			BlockPos pos = BlockPos.of(it.nextLong());
			if (!storage.getBlockState(pos).getCollisionShape(EmptyBlockGetter.INSTANCE, pos).isEmpty()) {
				return true;
			}
		}
		return false;
	}

	/** Boîte des positions (repère local), bornes réelles. */
	static AABB localBox(LongOpenHashSet piece) {
		BoundingBox box = bounds(piece);
		return new AABB(box.minX(), box.minY(), box.minZ(), box.maxX() + 1, box.maxY() + 1, box.maxZ() + 1);
	}

	static BoundingBox bounds(LongOpenHashSet piece) {
		int minX = Integer.MAX_VALUE;
		int minY = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxY = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (LongIterator it = piece.iterator(); it.hasNext(); ) {
			long key = it.nextLong();
			minX = Math.min(minX, BlockPos.getX(key));
			minY = Math.min(minY, BlockPos.getY(key));
			minZ = Math.min(minZ, BlockPos.getZ(key));
			maxX = Math.max(maxX, BlockPos.getX(key));
			maxY = Math.max(maxY, BlockPos.getY(key));
			maxZ = Math.max(maxZ, BlockPos.getZ(key));
		}
		return new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ);
	}

	/**
	 * Ferme les menus ouverts sur une block entity hébergée par {@code ship} à l'une des positions données : menus de nos
	 * blocs ({@link SEMenu}) et menus vanilla dont un emplacement lit une de ces block entities (cargo : {@code ChestMenu} ; four), et
	 * menu d'un établi de bord.
	 */
	static void closeMenus(ServerLevel level, ShipEntity ship, LongOpenHashSet positions) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (host == null || !host.isLoaded()) {
			return;
		}
		for (ServerPlayer player : List.copyOf(level.players())) {
			AbstractContainerMenu menu = player.containerMenu;
			if (menu != player.inventoryMenu && (opensOn(menu, host, positions)
				|| menu instanceof ShipCraftingMenu crafting && crafting.isOpenOn(ship, positions))) {
				player.closeContainer();
			}
		}
	}

	private static boolean opensOn(AbstractContainerMenu menu, ShipBlockEntityHost host, LongOpenHashSet positions) {
		if (menu instanceof SEMenu seMenu && seMenu.blockEntity() instanceof SEBlockEntity blockEntity && hostedAt(host, blockEntity, positions)) {
			return true;
		}
		for (Slot slot : menu.slots) {
			if (slot.container instanceof SEBlockEntity blockEntity && hostedAt(host, blockEntity, positions)) {
				return true;
			}
			if (slot.container instanceof ShipFurnace furnace && positions.contains(furnace.getBlockPos().asLong())
				&& host.furnace(furnace.getBlockPos()) == furnace) {
				return true;
			}
		}
		return false;
	}

	private static boolean hostedAt(ShipBlockEntityHost host, SEBlockEntity blockEntity, LongOpenHashSet positions) {
		return positions.contains(blockEntity.getBlockPos().asLong()) && host.get(blockEntity.getBlockPos()) == blockEntity;
	}

	/** Indice de maillage aux joueurs qui suivent l'ancien vaisseau (avant l'apparition du morceau). */
	private static void sendSplitHint(ShipEntity old, ShipEntity child) {
		ShipSplitPayload payload = new ShipSplitPayload(old.getId(), child.getId());
		for (ServerPlayer player : PlayerLookup.tracking(old)) {
			if (ServerPlayNetworking.canSend(player, ShipSplitPayload.TYPE)) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	/** Message dans la barre d'action des occupants (assis et attachés). */
	static void notifyOccupants(ShipEntity ship, Component message) {
		for (int id : ship.seats().occupantIds()) {
			if (ship.level().getEntity(id) instanceof ServerPlayer player) {
				player.sendOverlayMessage(message);
			}
		}
		for (ServerPlayer player : ServerShipAttachments.attachedTo(ship)) {
			player.sendOverlayMessage(message);
		}
	}

	// --- Dissolution (§6.4) -------------------------------------------------------------------------

	/**
	 * Partie sans forme de collision : chaque bloc rend ses objets au point monde de son centre, avec la vitesse de ce point
	 * (bloc constructible : composants montés, plus le contenu de son conteneur ; bloc vanilla : son butin sans outil, plus
	 * le contenu d'un conteneur inerte), puis il est retiré comme une casse ({@code onBlockRemoved} des registres compris).
	 * Les blocs ne deviennent jamais un vaisseau : aucune duplication.
	 */
	static void dissolve(ServerLevel level, ShipEntity ship, LongOpenHashSet piece, Pass pass) {
		ShipTransform pose = ship.getTransform();
		Vector3d positionBefore = new Vector3d(pose.position());
		int items = 0;
		for (LongIterator it = piece.iterator(); it.hasNext(); ) {
			BlockPos local = BlockPos.of(it.nextLong());
			BlockState state = ship.getBlockState(local);
			if (state.isAir()) {
				continue;
			}
			Vec3 center = pose.toWorld(Vec3.atCenterOf(local));
			BlockPos worldPos = BlockPos.containing(center);
			List<ItemStack> drops = new ArrayList<>();
			BlockEntity blockEntity = ship.blockEntityAt(local);
			if (blockEntity instanceof Container container) {
				// Jamais removeItem sur une block entity sans niveau (tourne-disque qui joue : plantage du tick ; HeldContents).
				drops.addAll(HeldContents.takeContainer(container));
			} else if (blockEntity != null) {
				// Livre d'un pupitre, aliments d'un feu de camp (audit du 2026-12-05, 3.B1) : rendus, et non plus perdus.
				drops.addAll(HeldContents.take(blockEntity));
			}
			ConstructionDefinition definition = ConstructionDefinitions.get(state);
			if (definition != null && MultiCellBlock.isSecondary(state)) {
				// Case secondaire (moitié haute d'une porte de 2 blocs) : ses composants sont ceux de sa case principale, rendus par
				// elle seule (jamais deux fois).
				ship.setBlockState(local, Blocks.AIR.defaultBlockState());
				continue;
			}
			if (definition != null) {
				ConstructionState construction = ConstructionAccess.read(definition, state, ship.getConstructionState(local));
				List<Item> units = new ArrayList<>(construction.mounted());
				for (int i = 0; i < construction.mounted(); i++) {
					units.add(definition.unit(i));
				}
				drops.addAll(ConstructionService.stacks(units));
			} else {
				drops.addAll(Block.getDrops(state, level, worldPos, blockEntity));
			}
			Vec3 velocity = AttachFrames.pointVelocityPerTick(ship, pose, center);
			for (ItemStack stack : drops) {
				ItemEntity item = new ItemEntity(level, center.x, center.y, center.z, stack, velocity.x, velocity.y, velocity.z);
				item.setDefaultPickUpDelay();
				if (level.addFreshEntity(item)) {
					items += stack.getCount();
				}
			}
			ship.setBlockState(local, Blocks.AIR.defaultBlockState());
		}
		if (!ship.getStorage().isEmpty()) {
			keepPointVelocity(ship, positionBefore);
		}
		dissolutions++;
		pass.dissolved++;
		pass.dissolvedBlocks += piece.size();
		pass.dissolvedItems += items;
		SpaceCraft.LOGGER.debug("Vaisseau {} : partie de {} bloc(s) sans forme de collision dissoute en {} objet(s)", ship.getId(), piece.size(),
			items);
	}

	/** Positions locales de tous les blocs d'un stockage (tests). */
	public static LongOpenHashSet allPositions(ShipBlockStorage storage) {
		LongOpenHashSet all = new LongOpenHashSet(storage.blockCount());
		storage.forEachBlock((x, y, z, state) -> all.add(BlockPos.asLong(x, y, z)));
		return all;
	}
}
