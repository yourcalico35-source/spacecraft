package com.spacecraft.ship.dock;

import com.google.common.primitives.Booleans;
import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.link.ConveyorLinks;
import com.spacecraft.grid.link.GridLinkTable;
import com.spacecraft.grid.link.PowerLinks;
import com.spacecraft.logic.LogThrottle;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.network.payload.ShipClusterPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipTopologyHooks;
import com.spacecraft.ship.joint.JointAxis;
import com.spacecraft.ship.joint.JointBases;
import com.spacecraft.ship.joint.JointEnd;
import com.spacecraft.ship.joint.JointKey;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.joint.JointService;
import com.spacecraft.ship.joint.JointSettings;
import com.spacecraft.ship.joint.WorldJointLink;
import com.spacecraft.ship.math.BoxNeighbors;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.wheel.WheelService;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Amarrage d'un niveau serveur (P8_DESIGN §5) : validation des liens, connecteurs (état prêt, verrouillage, recalage,
 * déverrouillage), patins sur un autre vaisseau, composition des groupes rigides et table des connecteurs qui partagent
 * leurs réseaux. Tout se passe en fin de tick du niveau, phase {@link ShipTopologyHooks#DOCKING_PHASE} (après la physique,
 * les dégâts et la topologie du lot C) :
 * <ol>
 *   <li>liens : partenaire chargé et réciproque (actif), absent (retenu, ou rompu : absent du registre, chunk chargé sans
 *       lui, attente trop longue alors que son chunk est chargé), masqué par vanilla sans être retiré (retenu ; à sa
 *       réapparition, figé et dispensé du contrôle d'écart jusqu'à la reformation du groupe), bloc cassé ou non fonctionnel
 *       (déverrouillé), écart de pose de plus de 0,5 bloc ou 2° à l'activation (rompu) ;</li>
 *   <li>patins : entrée du pilote du vaisseau qui porte le patin (déverrouillé) ;</li>
 *   <li>connecteurs : paires prêtes (jamais dans une même construction articulée), demandes des joueurs (clic, touche P),
 *       verrouillage automatique, état visible ;</li>
 *   <li>patins : contacts et verrouillage automatique ({@link GearLinks}) ;</li>
 *   <li>groupes recomposés si quelque chose a changé ({@link ClusterGraph}, conservation de la quantité de mouvement à la
 *       formation) ; membre de commande (D4) ; table des connecteurs actifs ({@link GridLinkTable}) ;</li>
 *   <li>transfert d'objets des connecteurs « vider » vers les connecteurs « recevoir » verrouillés ({@link ConnectorTransfer}).</li>
 * </ol>
 * Une instance par niveau, oubliée au déchargement du niveau et à l'arrêt du serveur. Thread du serveur.
 */
public final class DockingService {
	private static final Map<ServerLevel, DockingService> SERVICES = new IdentityHashMap<>();
	/** Écart de pose maximal à l'activation d'un lien (P8_DESIGN §5.2). */
	static final double MAX_LINK_DEVIATION = 0.5;
	static final double MAX_LINK_ANGLE = Math.toRadians(2.0);
	/** Pénétration tolérée au recalage d'un connecteur (blocs). */
	static final double OBSTRUCTION_TOLERANCE = 0.1;
	/** Après un verrouillage automatique refusé (obstrué), délai avant un nouvel essai pour cette paire (ticks). */
	static final int REFUSAL_COOLDOWN_TICKS = 40;
	/**
	 * Points de coque ({@link DockObstruction#examined}) après lesquels une phase n'essaie plus d'autre paire en verrouillage automatique :
	 * environ 2 ms. L'essai commencé va à son terme, plus long pour une grande coque près d'un terrain, même de biais : 5 à 9 ms mesurés pour
	 * 10 808 blocs creux ou 16 384 ajourés, proportionnel à la taille au-delà. Modifiable par les tests.
	 */
	public static long autoLockPoints = 50_000L;
	/**
	 * Demandes explicites (touche P, clic, automate) : réserve de points examinés, environ 10 ms, regagnée à raison de
	 * {@link #REQUEST_REFILL} par phase. Tant qu'il en reste, un essai est fait, jusqu'à son terme ; sinon le verrouillage attend la phase
	 * suivante ({@link #processRequests}). Une demande isolée trouve la réserve pleine. Modifiable par les tests.
	 */
	public static long requestPoints = 250_000L;
	static final long REQUEST_REFILL = 100_000L;
	/** Rappel au pilote privé de commandes dans un groupe amarré (argument : propriétaire du vaisseau qu'il ne peut pas piloter). */
	public static final String BARRED_MESSAGE = "message.spacecraft.dock.command_denied";
	/** Intervalle du rappel (ticks) : le message de la barre d'action reste affiché sans être envoyé à chaque tick. */
	public static final int BARRED_NOTICE_TICKS = 40;
	/** Dernier rappel envoyé à chaque pilote privé de commandes (tick de jeu). */
	private static final Map<ServerPlayer, Long> BARRED_NOTICES = new WeakHashMap<>();
	/** Dernier rappel « P pour libérer » envoyé à chaque pilote tenu par un verrou de patin posé à la main (tick de jeu). */
	private static final Map<ServerPlayer, Long> HELD_NOTICES = new WeakHashMap<>();
	/** Touche de verrouillage (nom affiché par le client, {@code Component#keybind}). */
	static final String LOCK_KEY = "key.spacecraft.ship_lock";
	/** Vaisseau saisi par un verrou de patin posé à la main (argument : propriétaire du remorqueur). */
	public static final String GRABBED_MESSAGE = "message.spacecraft.dock.grabbed";

	private final ServerLevel level;
	/**
	 * Journaux qu'une minuterie peut déclencher en boucle (verrouiller, déverrouiller, former, dissoudre) : limités par sorte, avec le
	 * nombre de lignes tues (audit de sécurité du 2026-12-05, 5.M2 ; {@link LogThrottle#flood}).
	 */
	private final LogThrottle removedLog = LogThrottle.flood();
	private final LogThrottle unlockLog = LogThrottle.flood();
	private final LogThrottle breakLog = LogThrottle.flood();
	private final LogThrottle lockLog = LogThrottle.flood();
	private final LogThrottle gearLog = LogThrottle.flood();
	private final LogThrottle dissolvedLog = LogThrottle.flood();
	private final LogThrottle formedLog = LogThrottle.flood();
	final ConnectorIndex connectors = new ConnectorIndex();
	private final GearLinks gears = new GearLinks();
	/** Arrachement des vaisseaux saisis par patin (remorquage, P8_DESIGN §5.6). */
	private final GearBreakaway breakaway = new GearBreakaway();
	private final LogThrottle breakawayLog = LogThrottle.flood();
	/** Qui mène les vaisseaux saisis : il répond de leur lancée une fois qu'il les a lâchés. */
	private final TowMemory tows = new TowMemory();
	/** Transfert Vider/Recevoir des connecteurs verrouillés (état par paire : droits, attente, curseur). */
	private final ConnectorTransfer transfer = new ConnectorTransfer();
	private List<ShipCluster> clusters = new ArrayList<>();
	/** Vaisseaux à liens pris en compte par la dernière composition (un nouveau venu la refait). */
	private final Set<ShipEntity> known = Collections.newSetFromMap(new IdentityHashMap<>());
	private boolean dirty;
	/** Demandes en attente, une seule par identité ({@link RequestKey}), dans l'ordre d'arrivée. */
	private final Map<RequestKey, Request> requests = new LinkedHashMap<>();
	/** Réserve des demandes ({@link #requestPoints}) ; négative après un essai plus coûteux que ce qui restait. */
	private long requestLeft = requestPoints;
	/** Rang du dernier essai de chaque auteur, tant que des demandes attendent : le plus anciennement servi passe d'abord. */
	private final Map<Author, Long> lastExam = new HashMap<>();
	/** Case du monde du bloc qui a obstrué le dernier verrouillage refusé, ou null : pour le message. */
	private @Nullable BlockPos obstructedAt;
	/** Paires de connecteurs prêts du tick courant (dans les deux sens). */
	private final Map<ConnectorEnd.Key, ConnectorEnd> readyPartner = new HashMap<>();
	/**
	 * Groupes mécaniques (articulations, monde compris), relevés par {@link #findReadyPairs} à la première paire proche ; valables
	 * pendant cet appel seulement.
	 */
	private final MechanicalGroups mechanicalGroups = new MechanicalGroups();
	private boolean groupsCollected;
	/** Jusqu'à ce nombre de connecteurs dans le niveau, les comparer tous coûte moins cher que de les ranger ({@link #findReadyPairs}). */
	private static final int FEW_CONNECTORS = 16;
	private static final int[] NO_PARTNER = {};
	/** Le monde, à la place d'un vaisseau ({@link #shipsOf}). */
	private static final UUID WORLD = new UUID(0L, 0L);
	/** Objet d'une demande de la touche P ({@link RequestKey}). */
	private static final Object PILOT_KEY = new Object();
	private final Set<UUID> shipsWithReadyConnector = new HashSet<>();
	/**
	 * Drapeaux du HUD venus de la construction articulée (2026-12-02, {@link #updateConstructionHud}) : pour chaque vaisseau
	 * relié à d'autres grilles par des articulations, l'union des drapeaux de connecteur et de patin de toute sa construction
	 * (absent : aucun). Refait en fin de phase d'amarrage.
	 */
	private final Map<UUID, Integer> constructionHud = new HashMap<>();
	/** Une construction a déjà été tronquée ({@link #construction}) : journalisé une seule fois. */
	private boolean constructionTruncated;
	/**
	 * Groupes déjà verrouillés pendant cette phase (touche, clic, automatique, patins), tenus pour fixes par les verrouillages
	 * suivants de la phase ({@link #lock}) : un appui de la touche P verrouille toutes les paires prêtes, et un deuxième
	 * recalage déplacerait le groupe que la première paire vient de lier (ce premier lien, enregistré avant, serait perdu à la
	 * validation : « Lien perdu »). Tant qu'il n'est pas vide, une paire n'est verrouillée que si elle est encore prête sur les
	 * poses courantes ({@link #stillReady}) : un recalage a pu l'écarter depuis le relevé. Vidé après le balayage des patins,
	 * et après {@link #lockForTests}.
	 */
	private final Set<ShipEntity> lockedThisPhase = Collections.newSetFromMap(new IdentityHashMap<>());
	private final DockObstruction obstruction = new DockObstruction();
	/** Tour des paires en verrouillage automatique et délai après un refus ({@link #autoLockConnectors}). */
	private final AutoLockQueue<Set<ConnectorEnd.Key>, Set<UUID>> autoLocks = new AutoLockQueue<>();
	/** Liens qui attendent un partenaire dont le chunk est chargé, depuis tel tick. */
	private final Map<LinkKey, Long> waitingSince = new HashMap<>();
	/**
	 * Vaisseaux masqués : vanilla a cessé de les suivre ({@code ENTITY_UNLOAD}) sans les retirer. Cas d'un vaisseau rapide
	 * entré dans un chunk dont les blocs sont lisibles mais pas encore « complet » côté entités : {@code getEntity} ne le
	 * trouve plus, alors que les entités de son ancien chunk sont chargées. Il existe toujours et redevient visible dès la
	 * promotion du chunk : ses partenaires l'attendent ({@link #partnerAbsent}) au lieu de rompre le lien (retour de jeu :
	 * têtes d'articulation décrochées à grande vitesse, puis coques chevauchées et détruites).
	 */
	private final Map<UUID, Hidden> hiddenShips = new HashMap<>();
	/**
	 * Vaisseaux redevenus visibles après un masquage, depuis tel tick. Figés ({@link ShipDockState#setRejoinHold}) et
	 * dispensés du contrôle d'écart de pose jusqu'à ce que leur groupe soit reformé avec tous leurs liens actifs (ou
	 * {@link #REJOIN_TIMEOUT_TICKS}). Ce contrôle vise une pose incohérente au chargement ; un vaisseau masqué n'a été ni
	 * simulé ni modifiable (hors de l'index des vaisseaux, introuvable par UUID), et la formation du groupe le recale.
	 */
	private final Map<UUID, Long> rejoiningSince = new HashMap<>();
	/** Attente maximale d'un partenaire masqué, puis cas ordinaire (entités du chunk jamais chargées : erreur d'E/S…). */
	private static final long HIDDEN_WAIT_TICKS = 600L;
	/** Durée maximale du gel d'un vaisseau qui revient d'un masquage sans que son groupe se reforme. */
	private static final long REJOIN_TIMEOUT_TICKS = 100L;

	/** Vaisseau masqué depuis tel tick. */
	private record Hidden(ShipEntity ship, long since) {
	}
	/** Liens retenus ou actifs de la dernière validation (l'écart de pose n'est contrôlé qu'à l'activation). */
	private final LinkSignature links = new LinkSignature();
	/** Dernière entrée non nulle de chaque vaisseau (membre de commande, D4). */
	private final Map<ShipEntity, Long> lastInputTick = new WeakHashMap<>();

	// Résultat de la validation du tick, lu par la composition des groupes.
	private final List<ClusterGraph.Edge<UUID>> activeEdges = new ArrayList<>();
	private final Set<UUID> worldLinked = new HashSet<>();
	private final Set<UUID> heldShips = new HashSet<>();
	private final List<GridLinkTable.Pair> activeConnectorPairs = new ArrayList<>();
	/** Articulations actives du tick (P9, lot 1) : données relevées sur le lien de la tête et la block entity de la base. */
	private final Map<JointKey, JointInfo> jointInfos = new HashMap<>();
	/** Têtes dont la base est dans le monde : clé de leur articulation. */
	private final Map<UUID, JointKey> worldJointHeads = new HashMap<>();

	/** Articulation active relevée à la validation des liens (P9, lot 1). */
	private record JointInfo(JointKey key, @Nullable ShipEntity base, ShipEntity head, BlockPos headPos, JointAxis axis, LocalTransform zero,
			double value, double rate) {
	}

	/** Compteurs (tests, débogage). */
	public int formations;
	public int dissolutions;
	public int locks;
	/** Paires essayées par le verrouillage automatique, refusées comprises. */
	public int autoLockTries;
	/** Examens de coque faits pour un recalage ({@link DockObstruction}), demandés ou automatiques. */
	public int lockExams;
	/** Points examinés par ces examens ({@link DockObstruction#examined}). */
	public long lockPoints;
	public int unlocks;
	public int breaks;
	/** Compositions des groupes refaites ({@link #rebuildClusters}), même quand elles gardent tous les groupes. */
	public int recompositions;
	/** Saisies par patin arrachées par le vaisseau saisi ({@link #breakGrab}). */
	public int breakaways;
	/** Saisies par patin relâchées parce qu'un étranger est monté à bord sans PvP ({@link #breakGrab}). */
	public int occupiedReleases;

	/** Demandes de joueurs en attente de la prochaine phase d'amarrage (tests, débogage). */
	public int pendingRequests() {
		return requests.size();
	}

	/** Identité d'un lien porté par un vaisseau. */
	record LinkKey(UUID ship, DockLink.Kind kind, BlockPos selfPos) {
	}

	/** Auteur d'une demande : un joueur, ou les automates qui agissent en son nom. */
	private record Author(UUID id, boolean automated) {
		static Author of(ServerPlayer player) {
			return new Author(player.getUUID(), player instanceof FakePlayer);
		}
	}

	/**
	 * Identité d'une demande en attente : son auteur et son objet (connecteur, grille, ou touche du pilote). Par auteur : la demande d'un
	 * inconnu, refusée, ne doit pas prendre la place de celle du propriétaire.
	 */
	private record RequestKey(Author author, Object target) {
	}

	/** Demande d'un joueur, traitée en phase d'amarrage. */
	private sealed interface Request permits ToggleRequest, KeyRequest {
		ServerPlayer player();

		/** Verrouillage remis d'une phase précédente ({@link #processRequests}) : il ne déverrouille donc jamais. */
		boolean resumed();
	}

	/** Clic sur un connecteur. */
	private record ToggleRequest(ServerPlayer player, ConnectorEnd.Key connector, boolean resumed) implements Request {
	}

	/**
	 * Touche de verrouillage ({@link #processKey}) ; {@code construction} : portée de la demande, toute la construction articulée
	 * du vaisseau (touche P du pilote), ou la seule grille (action de grille {@code lock_toggle} d'un bloc). {@code left} : connecteurs
	 * qui restent à essayer d'une touche commencée à une phase précédente, et {@code locked}, si elle a déjà verrouillé quelque chose ;
	 * null : tous.
	 */
	private record KeyRequest(ServerPlayer player, ShipEntity ship, boolean handbrake, boolean construction,
			@Nullable Set<ConnectorEnd.Key> left, boolean locked) implements Request {
		@Override
		public boolean resumed() {
			return left != null;
		}
	}

	/**
	 * Résultat d'un verrouillage. {@code GRABBED} : l'un des deux vaisseaux est dans une construction saisie dont l'autre ne fait pas
	 * partie ({@link DockPermissions#grabbedApart}, contre-revue du remorquage).
	 */
	public enum LockResult {
		LOCKED, OBSTRUCTED, DENIED, NOT_READY, GRABBED
	}

	private DockingService(ServerLevel level) {
		this.level = level;
	}

	/** Phases, événements et nettoyage ; à appeler une fois à l'initialisation du mod (après {@code ShipPhysicsWorld}). */
	public static void initialize() {
		ServerTickEvents.END_LEVEL_TICK.register(ShipTopologyHooks.DOCKING_PHASE, level -> {
			DockingService service = SERVICES.get(level);
			if (service == null && ShipManager.get(level).size() == 0) {
				return;
			}
			get(level).tick();
		});
		ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
			if (entity instanceof ShipEntity ship && !ship.isStaleCopy()) {
				DockingService service = SERVICES.get(level);
				if (service != null && service.hiddenShips.remove(ship.getUUID()) != null) {
					// Figé dès maintenant (la physique précède l'amarrage) : il ne vole pas seul en attendant son groupe.
					service.rejoiningSince.put(ship.getUUID(), level.getGameTime());
					ship.dock().setRejoinHold(true);
				}
				if (ship.dock().hasLinks()) {
					get(level).dirty = true;
				}
			}
		});
		ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
			if (entity instanceof ShipEntity ship) {
				DockingService service = SERVICES.get(level);
				if (service != null) {
					service.onShipUnloaded(ship);
				}
			}
		});
		ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((blockEntity, level) -> {
			if (blockEntity instanceof ConnectorBlockEntity connector && !connector.isHosted()) {
				get(level).connectors.addWorld(connector);
			}
		});
		ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((blockEntity, level) -> {
			DockingService service = SERVICES.get(level);
			if (service != null && blockEntity instanceof ConnectorBlockEntity connector) {
				service.connectors.removeWorld(connector);
			}
		});
		// Un joueur qui commence à suivre un membre apprend son groupe (pose dérivée du repère côté client).
		EntityTrackingEvents.START_TRACKING.register((entity, player) -> {
			if (entity instanceof ShipEntity ship && ship.dock().cluster() != null) {
				sendCluster(ship.dock().cluster(), player);
			}
		});
		ServerLevelEvents.UNLOAD.register((server, level) -> {
			SERVICES.remove(level);
			GridLinkTable.forget(level);
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			SERVICES.clear();
			GridLinkTable.clear();
			PowerLinks.clear();
			ConveyorLinks.clear();
		});
	}

	/** Service du niveau (créé à la demande). */
	public static DockingService get(ServerLevel level) {
		return SERVICES.computeIfAbsent(level, DockingService::new);
	}

	/** Groupes du niveau (tests, débogage). */
	public List<ShipCluster> clusters() {
		return Collections.unmodifiableList(clusters);
	}

	public void markDirty() {
		dirty = true;
	}

	// --- Tick --------------------------------------------------------------------------------------

	/** Phase d'amarrage du niveau (voir la classe). Publique pour les GameTests qui enchaînent les étapes à la main. */
	public void tick() {
		long now = level.getGameTime();
		// Masqués retirés depuis (déchargés avec leur chunk, détruits) : plus rien à attendre.
		hiddenShips.values().removeIf(hidden -> hidden.ship().isRemoved());
		List<ShipEntity> ships = new ArrayList<>();
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (usable(ship)) {
				ships.add(ship);
			}
		}
		validateLinks(ships, now);
		unlockGearsByPilotInput(ships, now);
		breakaway.tick(ships, this, now);
		List<ConnectorEnd> ends = connectors.ends(ships);
		findReadyPairs(ships, ends);
		processRequests(ends, now);
		autoLockConnectors(now);
		updateConnectorStates(ends);
		gears.scan(level, ships, this);
		lockedThisPhase.clear();
		if (!dirty) {
			for (ShipEntity ship : ships) {
				if (ship.dock().hasLinks() != known.contains(ship)) {
					dirty = true;
					break;
				}
			}
		}
		if (dirty) {
			validateLinks(ships, now);
			rebuildClusters(ships);
		}
		updateControl(now);
		tows.tick(level, ships, this, now);
		refreshLinkTable();
		updateRejoining(ships, now);
		updateConstructionHud(ships);
		// Connecteurs « vider » → « recevoir » des paires actives de la table à jour (2026-10-14).
		transfer.tick(level, GridLinkTable.of(level));
	}

	/**
	 * Fin du gel des vaisseaux revenus d'un masquage : groupe reformé avec tous leurs liens actifs, plus aucun lien, vaisseau
	 * disparu, ou attente de plus de {@link #REJOIN_TIMEOUT_TICKS} (il reprend alors sa propre physique).
	 */
	private void updateRejoining(List<ShipEntity> ships, long now) {
		if (rejoiningSince.isEmpty()) {
			return;
		}
		Map<UUID, ShipEntity> byId = new HashMap<>();
		for (ShipEntity ship : ships) {
			if (rejoiningSince.containsKey(ship.getUUID())) {
				byId.put(ship.getUUID(), ship);
			}
		}
		rejoiningSince.entrySet().removeIf(entry -> {
			ShipEntity ship = byId.get(entry.getKey());
			if (ship == null) {
				return now - entry.getValue() > REJOIN_TIMEOUT_TICKS;
			}
			boolean done = !ship.dock().hasLinks() || ship.dock().cluster() != null && allLinksActive(ship)
				|| now - entry.getValue() > REJOIN_TIMEOUT_TICKS;
			if (done) {
				ship.dock().setRejoinHold(false);
			}
			return done;
		});
	}

	private boolean allLinksActive(ShipEntity ship) {
		for (DockLink link : ship.dock().links()) {
			if (!links.isActive(new LinkKey(ship.getUUID(), link.kind(), link.selfPos()))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Validation des liens et composition des groupes tout de suite, hors phase d'amarrage (arrivée d'un groupe après un
	 * transit orbital : le groupe est reformé avant le prochain tick, ses membres ne volent pas un tick chacun de leur côté).
	 */
	public void refreshNow() {
		List<ShipEntity> ships = new ArrayList<>();
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (usable(ship)) {
				ships.add(ship);
			}
		}
		validateLinks(ships, level.getGameTime());
		rebuildClusters(ships);
		refreshLinkTable();
	}

	private boolean usable(ShipEntity ship) {
		return !ship.isRemoved() && !ship.isStaleCopy() && !ship.isUnreadable() && ship.level() == level;
	}

	@Nullable ShipEntity loadedShip(@Nullable UUID uuid) {
		if (uuid == null) {
			return null;
		}
		Entity entity = level.getEntity(uuid);
		return entity instanceof ShipEntity ship && usable(ship) ? ship : null;
	}

	private void onShipUnloaded(ShipEntity ship) {
		if (ship.dock().cluster() != null || ship.dock().hasLinks()) {
			dirty = true;
		}
		if (!ship.isRemoved() && !ship.isStaleCopy() && ship.dock().hasLinks()) {
			// Plus suivi mais pas retiré : masqué (chunk pas encore promu côté entités), il reviendra.
			hiddenShips.put(ship.getUUID(), new Hidden(ship, level.getGameTime()));
		} else {
			hiddenShips.remove(ship.getUUID());
		}
		rejoiningSince.remove(ship.getUUID());
		ship.dock().setRejoinHold(false);
		Entity.RemovalReason reason = ship.getRemovalReason();
		if (reason != null && reason.shouldDestroy() && !ship.isStaleCopy() && ship.dock().hasLinks()) {
			// Détruit ou supprimé (désassemblage compris) : déverrouillage préalable chez les partenaires.
			for (DockLink link : List.copyOf(ship.dock().links())) {
				removeReciprocal(ship, link);
			}
			removedLog.info(SpaceCraft.LOGGER, logTime(), "Vaisseau {} retiré : ses {} lien(s) d'amarrage sont rompus chez ses partenaires",
				ship.getUUID(), ship.dock().links().size());
		}
		ship.dock().setCluster(null);
		known.remove(ship);
		// Rechargé plus tard (même UUID) : ses liens seront contrôlés de nouveau à leur réactivation (écart de pose).
		links.forget(ship.getUUID());
	}

	// --- Liens -------------------------------------------------------------------------------------

	/** Validation de tous les liens des vaisseaux chargés ; remplit les arêtes actives de la composition. */
	private void validateLinks(List<ShipEntity> ships, long now) {
		activeEdges.clear();
		worldLinked.clear();
		heldShips.clear();
		activeConnectorPairs.clear();
		jointInfos.clear();
		worldJointHeads.clear();
		links.begin();
		for (ShipEntity ship : ships) {
			if (!ship.dock().hasLinks()) {
				continue;
			}
			Endpoint self = new Endpoint.ShipEndpoint(ship.getUUID());
			for (DockLink link : List.copyOf(ship.dock().links())) {
				LinkKey key = links.key(ship.getUUID(), link.kind(), link.selfPos());
				if (link.kind() == DockLink.Kind.JOINT) {
					validateJoint(ship, link, key, self, now);
					continue;
				}
				if (link.kind() == DockLink.Kind.CONNECTOR && !connectorFunctional(ship, link.selfPos())) {
					unlockLink(ship, link, "connecteur cassé ou non fonctionnel", true);
					continue;
				}
				if (link.kind() == DockLink.Kind.GEAR && GearLinks.isPadSide(ship, link) && !GearLinks.isOperationalGear(ship, link.selfPos())) {
					unlockLink(ship, link, "patin cassé ou non fonctionnel", true);
					continue;
				}
				switch (link.other()) {
					case Endpoint.ShipEndpoint shipEndpoint -> {
						ShipEntity partner = loadedShip(shipEndpoint.ship());
						if (partner == null) {
							if (partnerAbsent(ship, link, key, shipEndpoint.ship(), now)) {
								heldShips.add(ship.getUUID());
								links.add(key, LinkSignature.State.HELD, null);
							}
							continue;
						}
						DockLink reciprocal = partner.dock().reciprocalOf(link, self);
						if (reciprocal == null) {
							breakLink(ship, link, "le partenaire ne porte pas le lien réciproque");
							continue;
						}
						if (link.kind() == DockLink.Kind.CONNECTOR && !connectorFunctional(partner, link.otherPos())) {
							unlockLink(ship, link, "connecteur du partenaire cassé ou non fonctionnel", true);
							continue;
						}
						if (!links.isActive(key) && !sameCluster(ship, partner) && !rejoining(ship, partner)) {
							LocalTransform actual = LocalTransform.between(ship.getTransform().position(), ship.getTransform().rotation(),
								ship.getCenterOfMass(), partner.getTransform().position(), partner.getTransform().rotation(), partner.getCenterOfMass());
							if (!concordant(link, actual)) {
								breakLink(ship, link, "écart de pose de plus de 0,5 bloc ou 2°");
								continue;
							}
						}
						waitingSince.remove(key);
						links.add(key, LinkSignature.State.SHIP, partner.getUUID());
						activeEdges.add(new ClusterGraph.Edge<>(ship.getUUID(), partner.getUUID(), link.transform()));
						if (link.kind() == DockLink.Kind.CONNECTOR && ship.getUUID().compareTo(partner.getUUID()) < 0) {
							activeConnectorPairs.add(new GridLinkTable.Pair(new GridLinkTable.Side(ship, link.selfPos()),
								new GridLinkTable.Side(partner, link.otherPos()), DockPermissions.sharesNetworks(ship, partner), false));
						}
					}
					case Endpoint.WorldEndpoint worldEndpoint -> {
						if (!worldEndpoint.dimension().equals(level.dimension())) {
							breakLink(ship, link, "connecteur du monde dans une autre dimension");
							continue;
						}
						BlockPos pos = worldEndpoint.pos();
						if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
							heldShips.add(ship.getUUID());
							links.add(key, LinkSignature.State.HELD, null);
							continue;
						}
						ConnectorBlockEntity connector = level.getBlockEntity(pos) instanceof ConnectorBlockEntity c ? c : null;
						ConnectorBlockEntity.WorldLink worldLink = connector == null ? null : connector.worldLink();
						if (worldLink == null || !worldLink.ship().equals(ship.getUUID()) || !worldLink.pos().equals(link.selfPos())) {
							breakLink(ship, link, "connecteur du monde absent ou lié ailleurs");
							continue;
						}
						if (!connector.isFunctional()) {
							unlockLink(ship, link, "connecteur du monde cassé ou non fonctionnel", true);
							continue;
						}
						if (!links.isActive(key) && !(ship.dock().cluster() != null && ship.dock().cluster().isWorldLinked())
							&& !rejoining(ship, null)) {
							LocalTransform actual = LocalTransform.between(ship.getTransform().position(), ship.getTransform().rotation(),
								ship.getCenterOfMass(), new Vector3d(), new Quaterniond(), new Vector3d());
							if (!concordant(link, actual)) {
								breakLink(ship, link, "écart de pose avec le connecteur du monde");
								continue;
							}
						}
						links.add(key, LinkSignature.State.WORLD, null);
						worldLinked.add(ship.getUUID());
						if (link.kind() == DockLink.Kind.CONNECTOR) {
							activeConnectorPairs.add(new GridLinkTable.Pair(new GridLinkTable.Side(ship, link.selfPos()),
								new GridLinkTable.Side(null, pos), DockPermissions.sharesNetworks(ship, connector), false));
						}
					}
				}
			}
		}
		if (links.end()) {
			dirty = true;
		}
	}

	/**
	 * Partenaire non chargé : vrai si le lien est retenu (on l'attend), faux s'il vient d'être rompu (absent du registre,
	 * autre dimension, chunk chargé avec ses entités sans lui, ou attente de plus de {@link ShipSettings#dockPartnerWaitTicks}
	 * alors que son chunk est chargé). Tant que le chunk du partenaire n'est pas chargé du tout, on attend sans limite. Un
	 * partenaire masqué ({@link #hiddenShips} : vanilla a cessé de le suivre sans le retirer) est attendu jusqu'à
	 * {@link #HIDDEN_WAIT_TICKS}, même si les entités de son ancien chunk sont chargées.
	 */
	private boolean partnerAbsent(ShipEntity ship, DockLink link, LinkKey key, UUID partner, long now) {
		Hidden hidden = hiddenShips.get(partner);
		if (hidden != null) {
			ShipEntity hiddenShip = hidden.ship();
			if (!hiddenShip.isRemoved() && !hiddenShip.isStaleCopy() && hiddenShip.level() == level && now - hidden.since() <= HIDDEN_WAIT_TICKS) {
				// Masqué, pas absent : on attend qu'il redevienne visible, comme un partenaire dont le chunk n'est pas chargé.
				waitingSince.remove(key);
				return true;
			}
			// Retiré depuis (déchargé avec son chunk, détruit), ou masqué depuis trop longtemps : cas ordinaire ci-dessous.
			hiddenShips.remove(partner);
		}
		ShipRegistry.Entry entry = ShipRegistry.get(level.getServer()).get(partner);
		if (entry == null) {
			breakLink(ship, link, "partenaire absent du registre des vaisseaux");
			return false;
		}
		if (!entry.dimension().equals(level.dimension())) {
			breakLink(ship, link, "partenaire dans une autre dimension (" + entry.dimension().identifier() + ")");
			return false;
		}
		BlockPos pos = BlockPos.containing(entry.position());
		long chunk = ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4);
		if (level.areEntitiesLoaded(chunk)) {
			breakLink(ship, link, "chunk du partenaire chargé sans lui");
			return false;
		}
		if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
			waitingSince.remove(key);
			return true;
		}
		long since = waitingSince.computeIfAbsent(key, k -> now);
		if (now - since > ShipSettings.dockPartnerWaitTicks) {
			waitingSince.remove(key);
			breakLink(ship, link, "partenaire attendu depuis plus de " + ShipSettings.dockPartnerWaitTicks + " ticks");
			return false;
		}
		return true;
	}

	/**
	 * Vaisseau introuvable en ce moment, mais que ce niveau peut retrouver : masqué, ou inscrit au registre ici, dans un chunk dont les
	 * entités ne sont pas chargées. Simple lecture : aucun lien n'est rompu, et les délais de {@link #partnerAbsent} ne comptent pas.
	 */
	public boolean mayComeBack(UUID uuid) {
		Hidden hidden = hiddenShips.get(uuid);
		if (hidden != null && !hidden.ship().isRemoved() && !hidden.ship().isStaleCopy() && hidden.ship().level() == level) {
			return true;
		}
		ShipRegistry.Entry entry = ShipRegistry.get(level.getServer()).get(uuid);
		return entry != null && entry.dimension().equals(level.dimension())
			&& !level.areEntitiesLoaded(ChunkPos.pack(BlockPos.containing(entry.position())));
	}

	private static boolean concordant(DockLink link, LocalTransform actual) {
		return concordant(link.selfPos(), link.transform(), actual);
	}

	private static boolean concordant(BlockPos selfPos, LocalTransform expected, LocalTransform actual) {
		Vector3d center = new Vector3d(selfPos.getX() + 0.5, selfPos.getY() + 0.5, selfPos.getZ() + 0.5);
		double deviation = expected.apply(center, new Vector3d()).distance(actual.apply(center, new Vector3d()));
		return deviation <= MAX_LINK_DEVIATION && expected.angleTo(actual) <= MAX_LINK_ANGLE;
	}

	// --- Articulations (P9, lot 1) -------------------------------------------------------------------

	/**
	 * Validation d'un lien {@code JOINT} (P9_DESIGN §5.3, §5.8) : blocs de base et de tête présents (n'importe quel palier :
	 * une base sous son seuil critique reste liée, immobile), partenaire chargé et réciproque (ou base du monde chargée et
	 * liée à cette tête), block entity de la base disponible (sinon retenu), concordance à l'activation avec la
	 * transformation de l'articulation à sa valeur courante (0,5 bloc, 2° ; la formation du groupe recale ensuite la tête).
	 * Une articulation active donne une arête de groupe portant sa clé (ou, base du monde, une tête reliée au monde) et une
	 * paire d'énergie partagée (convoyeurs selon {@link #jointSharesConveyors}).
	 */
	private void validateJoint(ShipEntity ship, DockLink link, LinkKey key, Endpoint self, long now) {
		JointEnd joint = link.joint();
		if (joint == null) {
			breakLink(ship, link, "lien d'articulation sans géométrie");
			return;
		}
		JointKind kind = joint.axis().kind();
		if (!JointBases.blockPresent(ship.getBlockState(link.selfPos()), joint.base(), kind)) {
			breakLink(ship, link, joint.base() ? "base d'articulation absente" : "tête d'articulation absente");
			return;
		}
		switch (link.other()) {
			case Endpoint.ShipEndpoint shipEndpoint -> {
				ShipEntity partner = loadedShip(shipEndpoint.ship());
				if (partner == null) {
					if (partnerAbsent(ship, link, key, shipEndpoint.ship(), now)) {
						heldShips.add(ship.getUUID());
						links.add(key, LinkSignature.State.HELD, null);
					}
					return;
				}
				if (partner.dock().reciprocalOf(link, self) == null) {
					breakLink(ship, link, "le partenaire ne porte pas le lien réciproque");
					return;
				}
				if (!JointBases.blockPresent(partner.getBlockState(link.otherPos()), !joint.base(), kind)) {
					breakLink(ship, link, joint.base() ? "tête d'articulation absente" : "base d'articulation absente");
					return;
				}
				ShipEntity baseShip = joint.base() ? ship : partner;
				BlockPos basePos = joint.base() ? link.selfPos() : link.otherPos();
				JointBaseBlockEntity base = JointBases.onShip(baseShip, basePos);
				if (base == null) {
					// Block entities du vaisseau de la base pas encore instanciées (il n'a pas encore tické) : on attend.
					heldShips.add(ship.getUUID());
					links.add(key, LinkSignature.State.HELD, null);
					return;
				}
				LocalTransform live = link.liveTransform(base.value());
				if (!links.isActive(key) && !sameCluster(ship, partner) && !rejoining(ship, partner)) {
					LocalTransform actual = LocalTransform.between(ship.getTransform().position(), ship.getTransform().rotation(),
						ship.getCenterOfMass(), partner.getTransform().position(), partner.getTransform().rotation(), partner.getCenterOfMass());
					if (!concordant(link.selfPos(), live, actual)) {
						breakLink(ship, link, "écart de pose de plus de 0,5 bloc ou 2° avec l'articulation");
						return;
					}
				}
				waitingSince.remove(key);
				links.add(key, LinkSignature.State.SHIP, partner.getUUID());
				JointKey jointKey = new JointKey(baseShip.getUUID(), basePos);
				activeEdges.add(new ClusterGraph.Edge<>(ship.getUUID(), partner.getUUID(), live, jointKey));
				if (!joint.base()) {
					jointInfos.put(jointKey, new JointInfo(jointKey, baseShip, ship, link.selfPos(), joint.axis(), link.transform(), base.value(),
						base.rate()));
				} else {
					activeConnectorPairs.add(new GridLinkTable.Pair(new GridLinkTable.Side(ship, link.selfPos()),
						new GridLinkTable.Side(partner, link.otherPos()), jointSharesConveyors(base, partner.getBlockState(link.otherPos()))
						&& DockPermissions.sharesNetworks(ship, partner), true));
				}
			}
			case Endpoint.WorldEndpoint worldEndpoint -> {
				if (joint.base()) {
					breakLink(ship, link, "base d'articulation de vaisseau liée au monde");
					return;
				}
				if (!worldEndpoint.dimension().equals(level.dimension())) {
					breakLink(ship, link, "base d'articulation du monde dans une autre dimension");
					return;
				}
				BlockPos pos = worldEndpoint.pos();
				if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
					heldShips.add(ship.getUUID());
					links.add(key, LinkSignature.State.HELD, null);
					return;
				}
				JointBaseBlockEntity base = level.getBlockEntity(pos) instanceof JointBaseBlockEntity b ? b : null;
				WorldJointLink worldLink = base == null ? null : base.worldLink();
				if (worldLink == null || !worldLink.ship().equals(ship.getUUID()) || !worldLink.head().equals(link.selfPos())) {
					breakLink(ship, link, "base d'articulation du monde absente ou liée ailleurs");
					return;
				}
				LocalTransform live = link.liveTransform(base.value());
				if (!links.isActive(key) && !(ship.dock().cluster() != null && ship.dock().cluster().isWorldLinked())
					&& !rejoining(ship, null)) {
					LocalTransform actual = LocalTransform.between(ship.getTransform().position(), ship.getTransform().rotation(),
						ship.getCenterOfMass(), new Vector3d(), new Quaterniond(), new Vector3d());
					if (!concordant(link.selfPos(), live, actual)) {
						breakLink(ship, link, "écart de pose avec la base d'articulation du monde");
						return;
					}
				}
				links.add(key, LinkSignature.State.WORLD_JOINT, null);
				worldLinked.add(ship.getUUID());
				JointKey jointKey = new JointKey(null, pos);
				jointInfos.put(jointKey, new JointInfo(jointKey, null, ship, link.selfPos(), joint.axis(), link.transform(), base.value(), base.rate()));
				worldJointHeads.put(ship.getUUID(), jointKey);
				activeConnectorPairs.add(new GridLinkTable.Pair(new GridLinkTable.Side(ship, link.selfPos()), new GridLinkTable.Side(null, pos),
					jointSharesConveyors(base, ship.getBlockState(link.selfPos())) && DockPermissions.sharesNetworks(ship, base), true));
			}
		}
	}

	/**
	 * Une articulation fait passer objets et gaz ({@link JointSettings#shareConveyors}) seulement si elle est opérationnelle,
	 * comme un tube (palier) ou un connecteur (fonctionnel) : base fonctionnelle et tête complète ou endommagée sans perte (sans
	 * block entity, son état se lit dans le palier). Une tête qui vient d'apparaître en squelette ne fait donc rien passer avant
	 * d'être soudée. La paire est recalculée à chaque tick : le partage commence ou cesse au soudage ou à l'endommagement.
	 * L'énergie, elle, passe toujours.
	 */
	private static boolean jointSharesConveyors(JointBaseBlockEntity base, BlockState headState) {
		return JointSettings.shareConveyors && base.isFunctional() && BuildStage.isOperational(headState);
	}

	/** Un des deux vaisseaux revient d'un masquage ({@link #rejoiningSince}) : pas de contrôle d'écart de pose. */
	private boolean rejoining(ShipEntity ship, @Nullable ShipEntity partner) {
		return rejoiningSince.containsKey(ship.getUUID()) || partner != null && rejoiningSince.containsKey(partner.getUUID());
	}

	private static boolean sameCluster(ShipEntity a, ShipEntity b) {
		ShipCluster cluster = a.dock().cluster();
		return cluster != null && cluster.contains(b);
	}

	private static boolean connectorFunctional(ShipEntity ship, BlockPos pos) {
		if (!(ship.getBlockState(pos).getBlock() instanceof ConnectorBlock)) {
			return false;
		}
		var host = ship.blockEntityHost();
		return host != null && host.get(pos) instanceof ConnectorBlockEntity connector && connector.isFunctional();
	}

	/** Déverrouillage normal (clic, touche, bloc cassé) : les deux côtés, message « Déverrouillé ». */
	void unlockLink(ShipEntity ship, DockLink link, String reason, boolean notify) {
		ship.dock().removeLinks(candidate -> candidate == link);
		removeReciprocal(ship, link);
		unlocks++;
		dirty = true;
		unlockLog.info(SpaceCraft.LOGGER, logTime(), "Vaisseau {} : lien {} en {} déverrouillé ({})", ship.getId(),
			link.kind().getSerializedName(), link.selfPos().toShortString(), reason);
		if (notify) {
			String key = switch (link.kind()) {
				case GEAR -> "message.spacecraft.dock.gear_unlocked";
				case JOINT -> "message.spacecraft.joint.detached";
				default -> "message.spacecraft.dock.unlocked";
			};
			notifyOccupants(ship, Component.translatable(key));
			ShipEntity partner = loadedShip(link.other().shipOrNull());
			if (partner != null) {
				notifyOccupants(partner, Component.translatable(key));
			}
		}
	}

	/**
	 * La prise sur la construction saisie {@code construction} cède ({@link GearBreakaway}) : tous ses liens de patin {@code pads}
	 * (côté pont) sont retirés des deux côtés, sans le message habituel ; verrouillage automatique de chaque paire (vaisseau de
	 * patin, vaisseau tenu) suspendu tant qu'un patin la touche ; gerbe d'étincelles et chaîne qui casse ; « arraché » aux
	 * occupants de la construction et des vaisseaux {@code tow} (constructions des patins : le remorqueur et ses têtes).
	 * {@code breakaway} : arrachement par la force (compté), saisie avec P refusée pendant {@link GrabStrain#GRAB_COOLDOWN_TICKS}
	 * ticks entre chaque vaisseau de {@code tow}, patin ou non, et chaque vaisseau de la construction (contre-revue finale, M1 :
	 * aucune plaque du remorqueur ni de ses têtes ne reprend aussitôt) ; sinon relâche sans délai (étranger monté à bord sans PvP,
	 * {@link DockPermissions#strangerAboard}).
	 */
	void breakGrab(List<ShipEntity> construction, List<ShipEntity> tow, List<GearBreakaway.Pad> pads, long now, boolean breakaway) {
		for (GearBreakaway.Pad pad : pads) {
			unlockLink(pad.held(), pad.link(), breakaway ? "arrachement du vaisseau saisi" : "étranger à bord sans PvP", false);
			gears.inhibit(pad.ship(), pad.held());
		}
		if (breakaway) {
			breakaways++;
			for (ShipEntity towMember : tow) {
				for (ShipEntity member : construction) {
					gears.noteBreakaway(towMember, member, now + GrabStrain.GRAB_COOLDOWN_TICKS);
				}
			}
		} else {
			occupiedReleases++;
		}
		GearBreakaway.burst(level, pads);
		Component message = Component.translatable("message.spacecraft.dock.broke_free");
		construction.forEach(member -> notifyOccupants(member, message));
		tow.forEach(member -> notifyOccupants(member, message));
		ShipEntity first = construction.getFirst();
		ShipEntity towFirst = tow.getFirst();
		breakawayLog.info(SpaceCraft.LOGGER, logTime(), "Vaisseau {} ({}, construction de {} vaisseau(x)) {} de {} patin(s) du remorqueur "
				+ "{} ({}, {} vaisseau(x))", first.getId(), ShipOwnership.ownerLabel(first).getString(), construction.size(),
			breakaway ? "arraché" : "relâché (étranger à bord sans PvP)", pads.size(), towFirst.getId(), ShipOwnership.ownerLabel(towFirst).getString(),
			tow.size());
	}

	/** Détache une articulation (P9 : action « détacher », écran) : les deux côtés, message « Tête détachée ». */
	public void detachJoint(ShipEntity ship, DockLink link, String reason) {
		if (link.kind() == DockLink.Kind.JOINT) {
			unlockLink(ship, link, reason, true);
		}
	}

	/**
	 * Après une fusion (audit du 2026-12-05, 2.C1) : les liens de {@code ship} choisis par {@code candidates} vers un vaisseau
	 * chargé dont le propriétaire n'est pas allié au sien ({@link ShipOwnership#sameCrew} : un côté public reste allié) sont
	 * déverrouillés des deux côtés, avec le message habituel. Sans quoi le vaisseau possédé reprendrait les liens d'un vaisseau
	 * public absorbé (vers le vaisseau d'un étranger, qui le remorquerait ou partagerait ses réseaux). Renvoie leur nombre.
	 */
	public int unlockForeignLinks(ShipEntity ship, Predicate<DockLink> candidates) {
		int count = 0;
		for (DockLink link : List.copyOf(ship.dock().links())) {
			if (candidates.test(link) && link.other() instanceof Endpoint.ShipEndpoint end) {
				ShipEntity partner = loadedShip(end.ship());
				if (partner != null && !ShipOwnership.sameCrew(ship, partner)) {
					unlockLink(ship, link, "fusion : vaisseau non allié au propriétaire", true);
					count++;
				}
			}
		}
		return count;
	}

	/**
	 * Lien de patin posé à la main vu du pont ({@link GearLinks#isHeldDeck}) : le vaisseau {@code ship} est tenu (saisi, ou porté).
	 * Pour la fusion (revue M2) : un vaisseau saisi qui en absorbe un autre lâche aussi sa prise si le remorqueur n'est pas de son
	 * équipage ({@link #unlockForeignLinks}).
	 */
	public static boolean isHeldDeck(ShipEntity ship, DockLink link) {
		return GearLinks.isHeldDeck(ship, link);
	}

	/**
	 * La construction articulée du vaisseau est-elle saisie ({@link DockPermissions#grabbed}) ? Pour les articulations
	 * (contre-revue) : une base de cette construction ne rattache aucune tête libre, qui serait emportée sans contrôle.
	 */
	public static boolean isGrabbed(ShipEntity ship) {
		return DockPermissions.grabbed(ship);
	}

	/**
	 * Fusion d'un vaisseau de la construction articulée de {@code ship} (contre-revue) : chaque saisie ({@link DockLink.LockMode#GRAB},
	 * vue du pont) d'un vaisseau de cette construction est relâchée (message habituel), avant que la fusion n'y fasse entrer un
	 * vaisseau jamais vérifié (tête absorbée par un tiers, ou qui en absorbe un) ; sans regarder les équipages (contre-revue finale,
	 * M2 : une coque publique, alliée de tous, portait la tête d'un autre équipage). Les verrous posés à la main sans saisie
	 * ({@code MANUAL}) ne sont relâchés que vers un vaisseau non allié ({@link #unlockForeignLinks}). Renvoie leur nombre.
	 */
	public int releaseForeignHolds(ShipEntity ship) {
		int count = 0;
		for (ShipEntity member : GrabScope.joined(ship, this::loadedShip)) {
			for (DockLink link : List.copyOf(member.dock().links())) {
				if (GearLinks.isHeldDeck(member, link) && link.mode() == DockLink.LockMode.GRAB) {
					unlockLink(member, link, "fusion d'un vaisseau de la construction saisie", true);
					count++;
				}
			}
			count += unlockForeignLinks(member, link -> GearLinks.isHeldDeck(member, link));
		}
		return count;
	}

	/** Rupture (incohérence, partenaire perdu) : les deux côtés, journal INFO, message « Lien perdu ». */
	private void breakLink(ShipEntity ship, DockLink link, String reason) {
		ship.dock().removeLinks(candidate -> candidate == link);
		removeReciprocal(ship, link);
		breaks++;
		dirty = true;
		breakLog.info(SpaceCraft.LOGGER, logTime(), "Vaisseau {} ({}) : lien d'amarrage {} en {} vers {} rompu : {}", ship.getId(),
			ship.getUUID(), link.kind().getSerializedName(), link.selfPos().toShortString(), link.other(), reason);
		notifyOccupants(ship, Component.translatable("message.spacecraft.dock.broken"));
	}

	/** Retire le lien réciproque chez le partenaire chargé (vaisseau) ou dans la block entity du connecteur du monde. */
	private void removeReciprocal(ShipEntity ship, DockLink link) {
		Endpoint self = new Endpoint.ShipEndpoint(ship.getUUID());
		switch (link.other()) {
			case Endpoint.ShipEndpoint shipEndpoint -> {
				ShipEntity partner = loadedShip(shipEndpoint.ship());
				if (partner != null) {
					partner.dock().removeLinks(candidate -> link.isReciprocal(candidate, self));
					setConnectorState(partner, link.otherPos(), link.kind());
				}
			}
			case Endpoint.WorldEndpoint worldEndpoint -> {
				if (worldEndpoint.dimension().equals(level.dimension())
					&& level.getChunkSource().getChunkNow(worldEndpoint.pos().getX() >> 4, worldEndpoint.pos().getZ() >> 4) != null) {
					if (level.getBlockEntity(worldEndpoint.pos()) instanceof ConnectorBlockEntity connector) {
						ConnectorBlockEntity.WorldLink worldLink = connector.worldLink();
						if (worldLink != null && worldLink.ship().equals(ship.getUUID())) {
							connector.setWorldLink(null);
							setWorldConnectorState(connector, ConnectorBlock.LinkState.UNLINKED);
						}
					} else if (level.getBlockEntity(worldEndpoint.pos()) instanceof JointBaseBlockEntity base) {
						WorldJointLink worldLink = base.worldLink();
						if (worldLink != null && worldLink.ship().equals(ship.getUUID())) {
							base.setWorldLink(null);
							base.setMotion(base.value(), 0.0);
						}
					}
				}
			}
		}
		if (!ship.isRemoved()) {
			setConnectorState(ship, link.selfPos(), link.kind());
		}
	}

	/** État visible d'un connecteur de vaisseau d'après ses liens (après un changement de lien). */
	private static void setConnectorState(ShipEntity ship, BlockPos pos, DockLink.Kind kind) {
		if (kind != DockLink.Kind.CONNECTOR) {
			return;
		}
		BlockState state = ship.getBlockState(pos);
		if (state.getBlock() instanceof ConnectorBlock) {
			ConnectorBlock.LinkState wanted = ship.dock().linkAt(DockLink.Kind.CONNECTOR, pos) != null
				? ConnectorBlock.LinkState.LOCKED : ConnectorBlock.LinkState.UNLINKED;
			if (state.getValue(ConnectorBlock.LINK) != wanted) {
				ship.setBlockState(pos, state.setValue(ConnectorBlock.LINK, wanted));
			}
		}
	}

	private void setWorldConnectorState(ConnectorBlockEntity connector, ConnectorBlock.LinkState wanted) {
		BlockState state = connector.getBlockState();
		if (state.getBlock() instanceof ConnectorBlock && state.getValue(ConnectorBlock.LINK) != wanted && !connector.isRemoved()) {
			level.setBlock(connector.getBlockPos(), state.setValue(ConnectorBlock.LINK, wanted), Block.UPDATE_CLIENTS);
		}
	}

	private static void notifyOccupants(ShipEntity ship, Component message) {
		for (int id : ship.seats().occupantIds()) {
			if (ship.level().getEntity(id) instanceof ServerPlayer player) {
				player.sendOverlayMessage(message);
			}
		}
	}

	// --- Connecteurs -------------------------------------------------------------------------------

	/**
	 * Paires de connecteurs prêts : grilles différentes et pas de la même construction, fonctionnels, non verrouillés,
	 * alignés, quasi immobiles. Même construction (2026-12-02) : même groupe mécanique ({@link MechanicalGroups}), grilles
	 * reliées de proche en proche par des articulations, le monde compris (tête d'une articulation dont la base est posée
	 * dans le monde ; le monde est un seul nœud, deux têtes posées dans le monde sont donc de la même construction). But :
	 * éviter l'accrochage involontaire d'un connecteur à sa propre construction articulée, par exemple un connecteur posé sur
	 * la tête d'un piston face au vaisseau qui porte le piston. Les connecteurs et les patins n'unissent rien : face à un
	 * vaisseau amarré par connecteur, la paire peut être prête. Une boucle reste donc possible par un tiers (A–piston–tête,
	 * A–connecteur–B, puis tête–connecteur–B) : l'articulation passe alors en conflit et reste immobile. Toutes les demandes
	 * des joueurs (clic, touche P) et le verrouillage automatique passent par ces paires ; {@link #lockForTests} les contourne.
	 *
	 * <p>Coût (audit de sécurité de la 0.3.0) : jusqu'à {@link #FEW_CONNECTORS} connecteurs dans le niveau, toutes les paires sont
	 * comparées ; au-delà, les vaisseaux sans voisin sont écartés d'un coup et chaque connecteur n'est comparé qu'à ceux qui l'entourent.
	 * Mêmes paires dans les deux cas.
	 *
	 * <p>Groupes relevés au plus une fois par tick, à la première paire proche : pas du tout s'il y a moins
	 * de deux connecteurs ou aucune paire proche. Ils viennent des liens {@code JOINT} des vaisseaux chargés tels que la
	 * validation les a laissés : une articulation active, retenue (partenaire ou block entity de la base pas encore là) ou en
	 * conflit (boucle : celle qui la ferme ne figure même pas dans {@link ShipCluster#joints()}) unit ses deux grilles ; une
	 * articulation rompue (base cassée) ne compte plus. Un lien de connecteur déjà verrouillé n'est pas remis en cause.
	 */
	private void findReadyPairs(List<ShipEntity> ships, List<ConnectorEnd> ends) {
		readyPartner.clear();
		shipsWithReadyConnector.clear();
		groupsCollected = false;
		int[] partner = ends.size() <= FEW_CONNECTORS ? partnersAmongFew(ships, ends) : partnersAmongMany(ships, ends);
		for (int i = 0; i < partner.length; i++) {
			int j = partner[i];
			if (j >= 0 && partner[j] == i) {
				ConnectorEnd a = ends.get(i);
				readyPartner.put(a.key(), ends.get(j));
				if (a.ship() != null) {
					shipsWithReadyConnector.add(a.ship().getUUID());
				}
			}
		}
	}

	/** Partenaire de chaque connecteur (rang, ou -1) : le plus proche, le premier de la liste à distance égale. Toutes les paires. */
	private int[] partnersAmongFew(List<ShipEntity> ships, List<ConnectorEnd> ends) {
		int n = ends.size();
		if (n < 2) {
			return NO_PARTNER;
		}
		double[] best = new double[n];
		int[] partner = new int[n];
		Arrays.fill(best, Double.MAX_VALUE);
		Arrays.fill(partner, ConnectorPairs.NONE);
		Vector3d centerA = new Vector3d();
		Vector3d centerB = new Vector3d();
		for (int i = 0; i < n; i++) {
			ConnectorEnd a = ends.get(i);
			if (!a.functional() || a.isLocked()) {
				continue;
			}
			for (int j = i + 1; j < n; j++) {
				ConnectorEnd b = ends.get(j);
				if (a.sameGrid(b) || !b.functional() || b.isLocked() || !near(a, b) || sameMechanicalGroup(ships, a, b)) {
					continue;
				}
				a.faceCenterWorld(centerA);
				b.faceCenterWorld(centerB);
				double distance = centerA.distance(centerB);
				if (distance <= ShipSettings.connectorCaptureDistance && aligned(a, b) && slow(a, b, centerA)) {
					if (distance < best[i]) {
						best[i] = distance;
						partner[i] = j;
					}
					if (distance < best[j]) {
						best[j] = distance;
						partner[j] = i;
					}
				}
			}
		}
		return partner;
	}

	/** Mêmes partenaires que {@link #partnersAmongFew}, sans comparer toutes les paires ({@link ConnectorPairs}). */
	private int[] partnersAmongMany(List<ShipEntity> ships, List<ConnectorEnd> ends) {
		// Vaisseaux qui portent un connecteur (la liste les donne vaisseau par vaisseau, ConnectorIndex#ends) et connecteurs du monde.
		List<ShipEntity> carriers = new ArrayList<>();
		List<AABB> bounds = new ArrayList<>();
		List<BlockPos> world = new ArrayList<>();
		for (ConnectorEnd end : ends) {
			if (end.isWorld()) {
				world.add(end.pos());
			} else if (carriers.isEmpty() || carriers.getLast() != end.ship()) {
				carriers.add(end.ship());
				bounds.add(end.ship().getWorldBounds());
			}
		}
		boolean[] near = ConnectorPairs.nearShips(bounds, world);
		if (!Booleans.contains(near, true)) {
			return NO_PARTNER;
		}
		// Connecteurs fonctionnels et non verrouillés de ces vaisseaux et du monde, dans le même ordre.
		int[] ranks = new int[ends.size()];
		List<ConnectorPairs.Face> faces = new ArrayList<>();
		int carrier = -1;
		Set<BlockPos> locked = Set.of();
		for (int i = 0; i < ends.size(); i++) {
			ConnectorEnd end = ends.get(i);
			if (!end.isWorld() && (carrier < 0 || carriers.get(carrier) != end.ship())) {
				carrier++;
				locked = near[carrier] ? lockedConnectors(end.ship()) : Set.of();
			}
			boolean taken = end.isWorld() ? end.isLocked() : locked.contains(end.pos());
			if ((end.isWorld() || near[carrier]) && !taken && end.functional()) {
				ranks[faces.size()] = i;
				faces.add(new ConnectorPairs.Face(end.isWorld() ? ConnectorPairs.WORLD : carrier, end.pos(), end.faceCenterWorld(new Vector3d())));
			}
		}
		int[] match = ConnectorPairs.match(bounds, faces, ShipSettings.connectorCaptureDistance, (i, j) -> {
			ConnectorEnd a = ends.get(ranks[i]);
			ConnectorEnd b = ends.get(ranks[j]);
			return !sameMechanicalGroup(ships, a, b) && aligned(a, b) && slow(a, b, faces.get(i).center());
		});
		int[] partner = new int[ends.size()];
		Arrays.fill(partner, ConnectorPairs.NONE);
		for (int i = 0; i < match.length; i++) {
			if (match[i] != ConnectorPairs.NONE) {
				partner[ranks[i]] = ranks[match[i]];
			}
		}
		return partner;
	}

	/** Connecteurs verrouillés du vaisseau ({@link ConnectorEnd#isLocked}), relevés une fois au lieu de relire ses liens pour chacun. */
	private static Set<BlockPos> lockedConnectors(ShipEntity ship) {
		if (!ship.dock().hasLinks()) {
			return Set.of();
		}
		Set<BlockPos> locked = new HashSet<>();
		for (DockLink link : ship.dock().links()) {
			if (link.kind() == DockLink.Kind.CONNECTOR) {
				locked.add(link.selfPos());
			}
		}
		return locked;
	}

	/** Groupes mécaniques : chaque lien {@code JOINT} relie son vaisseau à l'autre extrémité (vaisseau, ou monde). */
	private void collectMechanicalGroups(List<ShipEntity> ships) {
		mechanicalGroups.clear();
		for (ShipEntity ship : ships) {
			if (!ship.dock().hasLinks()) {
				continue;
			}
			for (DockLink link : ship.dock().links()) {
				if (link.kind() == DockLink.Kind.JOINT) {
					mechanicalGroups.join(ship.getUUID(), link.other().shipOrNull());
				}
			}
		}
	}

	/**
	 * Construction articulée du vaisseau, lui en premier (2026-12-02, touche P et HUD du pilote) : grilles chargées reliées de
	 * proche en proche par des liens {@code JOINT}, monde exclu ({@link MechanicalGroups#construction}), au plus
	 * {@link #constructionLimit()} (troncature journalisée une fois). Les connecteurs et les patins n'en font pas partie : un
	 * vaisseau amarré reste à part.
	 */
	private List<ShipEntity> construction(ShipEntity ship) {
		int limit = constructionLimit();
		List<ShipEntity> construction = MechanicalGroups.construction(ship, this::jointNeighbours, limit + 1);
		if (construction.size() <= limit) {
			return construction;
		}
		if (!constructionTruncated) {
			constructionTruncated = true;
			SpaceCraft.LOGGER.warn("Construction articulée du vaisseau {} tronquée à {} grilles (touche P, HUD) ; message unique", ship.getId(), limit);
		}
		return construction.subList(0, limit);
	}

	/**
	 * Borne d'une construction articulée : elle tient dans un groupe, qui a au plus {@link JointSettings#maxJointsPerCluster}
	 * articulations, donc une grille de plus ; marge du double (liens relus d'une sauvegarde d'avant la limite).
	 */
	static int constructionLimit() {
		return 2 * (JointSettings.maxJointsPerCluster + 1);
	}

	/** Autres extrémités chargées des articulations du vaisseau (vaisseaux seulement : une base du monde ne relie rien). */
	private List<ShipEntity> jointNeighbours(ShipEntity ship) {
		if (!ship.dock().hasLinks()) {
			return List.of();
		}
		List<ShipEntity> neighbours = new ArrayList<>();
		for (DockLink link : ship.dock().links()) {
			if (link.kind() == DockLink.Kind.JOINT) {
				ShipEntity other = loadedShip(link.other().shipOrNull());
				if (other != null) {
					neighbours.add(other);
				}
			}
		}
		return neighbours;
	}

	/** Le vaisseau porte une articulation vers un autre vaisseau (chargé ou non). */
	private static boolean hasShipJoint(ShipEntity ship) {
		if (!ship.dock().hasLinks()) {
			return false;
		}
		for (DockLink link : ship.dock().links()) {
			if (link.kind() == DockLink.Kind.JOINT && link.other().shipOrNull() != null) {
				return true;
			}
		}
		return false;
	}

	/**
	 * HUD de la construction articulée (2026-12-02) : le pilote d'un vaisseau lit « connecteur prêt », « verrouillé » (et de
	 * même pour les patins) quand c'est un connecteur ou un patin d'une autre grille de sa construction (tête d'un piston,
	 * d'un rotor) qui l'est. Une fois par phase, pour les seuls vaisseaux reliés à d'autres par des articulations ;
	 * {@link #hudFlags} n'a plus qu'à lire la table.
	 */
	private void updateConstructionHud(List<ShipEntity> ships) {
		// Connecteurs prêts au relevé, moins ceux verrouillés depuis dans la phase (le HUD affiche « prêt » en priorité).
		shipsWithReadyConnector.clear();
		for (ConnectorEnd end : readyPartner.values()) {
			if (end.ship() != null) {
				shipsWithReadyConnector.add(end.ship().getUUID());
			}
		}
		constructionHud.clear();
		Set<ShipEntity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		for (ShipEntity ship : ships) {
			if (seen.contains(ship) || !hasShipJoint(ship)) {
				continue;
			}
			List<ShipEntity> construction = construction(ship);
			seen.addAll(construction);
			if (construction.size() < 2) {
				continue;
			}
			int flags = 0;
			for (ShipEntity member : construction) {
				flags |= ownFlags(member);
			}
			if (flags != 0) {
				for (ShipEntity member : construction) {
					constructionHud.put(member.getUUID(), flags);
				}
			}
		}
	}

	/** Drapeaux de connecteur et de patin de la grille elle-même (prêt, verrouillé). */
	private int ownFlags(ShipEntity ship) {
		int flags = lockedFlags(ship);
		if (shipsWithReadyConnector.contains(ship.getUUID())) {
			flags |= PilotStatusPayload.CONNECTOR_READY;
		}
		if (gears.isReady(ship)) {
			flags |= PilotStatusPayload.GEAR_READY;
		}
		return flags;
	}

	/** Drapeaux « verrouillé » de la grille : un lien de connecteur, un lien de patin. */
	private static int lockedFlags(ShipEntity ship) {
		int flags = 0;
		for (DockLink link : ship.dock().links()) {
			if (link.kind() == DockLink.Kind.CONNECTOR) {
				flags |= PilotStatusPayload.CONNECTOR_LOCKED;
			} else if (link.kind() == DockLink.Kind.GEAR) {
				flags |= PilotStatusPayload.GEAR_LOCKED;
			}
		}
		return flags;
	}

	/** Les deux connecteurs sont dans le même groupe mécanique ; groupes relevés au premier appel de {@link #findReadyPairs}. */
	private boolean sameMechanicalGroup(List<ShipEntity> ships, ConnectorEnd a, ConnectorEnd b) {
		if (!groupsCollected) {
			collectMechanicalGroups(ships);
			groupsCollected = true;
		}
		return !mechanicalGroups.isEmpty() && mechanicalGroups.same(a.ship() == null ? null : a.ship().getUUID(),
			b.ship() == null ? null : b.ship().getUUID());
	}

	/** Grilles voisines, d'après la boîte des vaisseaux ; {@code a} est la première de la liste. */
	private static boolean near(ConnectorEnd a, ConnectorEnd b) {
		if (a.ship() != null && b.ship() != null) {
			return BoxNeighbors.close(a.ship().getWorldBounds(), b.ship().getWorldBounds());
		}
		ConnectorEnd ship = a.ship() != null ? a : b;
		ConnectorEnd world = a.ship() != null ? b : a;
		return ConnectorPairs.nearWorld(ship.ship().getWorldBounds(), world.pos());
	}

	private static boolean aligned(ConnectorEnd a, ConnectorEnd b) {
		Vector3d na = a.normalWorld(new Vector3d());
		Vector3d nb = b.normalWorld(new Vector3d());
		return na.dot(nb) <= -Math.cos(Math.toRadians(ShipSettings.connectorCaptureAngleDeg));
	}

	private static boolean slow(ConnectorEnd a, ConnectorEnd b, Vector3dc point) {
		Vector3d va = a.pointVelocity(point, new Vector3d());
		Vector3d vb = b.pointVelocity(point, new Vector3d());
		double angular = new Vector3d(a.angularVelocity()).sub(b.angularVelocity()).length();
		return va.distance(vb) <= ShipSettings.dockMaxRelativeSpeed && angular <= ShipSettings.dockMaxRelativeAngular;
	}

	/** Paire prête dont chaque vaisseau consent au verrouillage automatique. */
	private record AutoPair(ConnectorEnd a, ConnectorEnd b, Set<ConnectorEnd.Key> pair, Set<UUID> ships)
			implements AutoLockQueue.Candidate<Set<ConnectorEnd.Key>, Set<UUID>> {
		static AutoPair of(ConnectorEnd a, ConnectorEnd b) {
			return new AutoPair(a, b, Set.of(a.key(), b.key()), shipsOf(a, b));
		}
	}

	/** Couple de vaisseaux de deux connecteurs de grilles différentes ({@link #WORLD} : le monde). */
	private static Set<UUID> shipsOf(ConnectorEnd a, ConnectorEnd b) {
		return Set.of(a.ship() == null ? WORLD : a.ship().getUUID(), b.ship() == null ? WORLD : b.ship().getUUID());
	}

	/**
	 * Verrouillage automatique des paires prêtes dont chaque vaisseau y consent ({@link DockPermissions}) ; un par tick. Un essai examine
	 * la coque du côté recalé : essais et points examinés sont bornés par phase ({@link #autoLockPoints} ; un essai au moins), et chaque
	 * paire a son tour ({@link AutoLockQueue}).
	 */
	private void autoLockConnectors(long now) {
		List<AutoPair> ready = new ArrayList<>();
		for (Map.Entry<ConnectorEnd.Key, ConnectorEnd> entry : readyPartner.entrySet()) {
			ConnectorEnd b = entry.getValue();
			ConnectorEnd a = readyPartner.get(b.key());
			if (a == null || !entry.getKey().equals(a.key()) || compareKeys(a.key(), b.key()) > 0) {
				continue;
			}
			if (!a.isLocked() && !b.isLocked() && DockPermissions.autoLockAllowed(a, b)) {
				ready.add(AutoPair.of(a, b));
			}
		}
		long start = obstruction.examined();
		boolean first = true;
		for (AutoPair candidate : autoLocks.next(ready, now)) {
			if (!first && obstruction.examined() - start >= autoLockPoints) {
				autoLocks.cutShort();
				return;
			}
			first = false;
			autoLocks.tried(candidate);
			autoLockTries++;
			LockResult result = lock(candidate.a(), candidate.b(), null);
			if (result == LockResult.OBSTRUCTED || result == LockResult.GRABBED) {
				autoLocks.refused(candidate.pair(), now, REFUSAL_COOLDOWN_TICKS);
			} else if (result == LockResult.LOCKED) {
				// Un recalage a pu déplacer un groupe : les autres paires prêtes de ce tick seront réévaluées au suivant.
				return;
			}
		}
	}

	/**
	 * Ordre des deux connecteurs d'une paire : celui des textes « UUID puis position ». Entre deux vaisseaux, sans les écrire : l'ordre du
	 * texte hexadécimal d'un UUID est celui de ses deux moitiés non signées (celui de {@link UUID#compareTo} est signé).
	 */
	static int compareKeys(ConnectorEnd.Key a, ConnectorEnd.Key b) {
		if (a.ship() != null && b.ship() != null && !a.ship().equals(b.ship())) {
			int most = Long.compareUnsigned(a.ship().getMostSignificantBits(), b.ship().getMostSignificantBits());
			return most != 0 ? most : Long.compareUnsigned(a.ship().getLeastSignificantBits(), b.ship().getLeastSignificantBits());
		}
		String sa = (a.ship() == null ? "" : a.ship().toString()) + a.pos().asLong();
		String sb = (b.ship() == null ? "" : b.ship().toString()) + b.pos().asLong();
		return sa.compareTo(sb);
	}

	/** État visible de chaque connecteur : verrouillé, prêt ou libre ; écrit seulement s'il change. */
	private void updateConnectorStates(List<ConnectorEnd> ends) {
		for (ConnectorEnd end : ends) {
			if (!(end.state().getBlock() instanceof ConnectorBlock)) {
				continue;
			}
			ConnectorBlock.LinkState wanted = end.isLocked() ? ConnectorBlock.LinkState.LOCKED
				: readyPartner.containsKey(end.key()) ? ConnectorBlock.LinkState.READY : ConnectorBlock.LinkState.UNLINKED;
			BlockState current = end.ship() != null ? end.ship().getBlockState(end.pos()) : end.blockEntity().getBlockState();
			if (!(current.getBlock() instanceof ConnectorBlock) || current.getValue(ConnectorBlock.LINK) == wanted) {
				continue;
			}
			if (end.ship() != null) {
				end.ship().setBlockState(end.pos(), current.setValue(ConnectorBlock.LINK, wanted));
			} else {
				setWorldConnectorState(end.blockEntity(), wanted);
			}
		}
	}

	/** Groupe d'une grille (ses membres), ou la grille seule ; vide pour le monde. */
	private static List<ShipEntity> groupOf(@Nullable ShipEntity ship) {
		if (ship == null) {
			return List.of();
		}
		ShipCluster cluster = ship.dock().cluster();
		return cluster != null ? cluster.members() : List.of(ship);
	}

	/** Groupe immobile au recalage : monde, membre ancré, groupe statique ou retenu. */
	private static boolean immovable(@Nullable ShipEntity ship) {
		if (ship == null) {
			return true;
		}
		ShipCluster cluster = ship.dock().cluster();
		if (cluster != null) {
			return !cluster.isDynamic();
		}
		return ship.isAnchored();
	}

	private static double groupMass(List<ShipEntity> group) {
		double total = 0.0;
		for (ShipEntity ship : group) {
			total += ship.getMass();
		}
		return total;
	}

	/**
	 * Verrouille deux connecteurs prêts (P8_DESIGN §5.5) : groupe déplacé (le plus léger ; jamais le monde, un groupe statique
	 * ni un groupe déjà verrouillé dans la phase ; aucun entre deux membres du même groupe), recalage (normales opposées, roulis
	 * arrondi, centres des faces confondus), contrôle de recouvrement, liens
	 * des deux côtés, puis composition du groupe en fin de phase. {@code requester} : joueur à l'origine (droits vérifiés),
	 * null pour le verrouillage automatique. Construction saisie amarrée à ce qui n'en fait pas partie : refusé quel que soit
	 * l'auteur, touche P, clic, automate ou verrouillage automatique ({@link LockResult#GRABBED}).
	 */
	LockResult lock(ConnectorEnd a, ConnectorEnd b, @Nullable ServerPlayer requester) {
		if (requester != null && !DockPermissions.mayLock(requester, a, b)) {
			return LockResult.DENIED;
		}
		if (DockPermissions.grabbedApart(a.ship(), b.ship())) {
			return LockResult.GRABBED;
		}
		if (a.isLocked() || b.isLocked() || !a.functional() || !b.functional()) {
			return LockResult.NOT_READY;
		}
		// Plusieurs verrouillages dans la phase (appui de la touche P, clic traité après elle) : un recalage a pu écarter la paire
		// depuis le relevé des paires prêtes ; elle sera reprise au tick suivant si elle le redevient.
		if (!lockedThisPhase.isEmpty() && !stillReady(a, b)) {
			// Plus prête : ni pour le HUD ni pour l'état visible, jusqu'au prochain relevé.
			readyPartner.remove(a.key());
			readyPartner.remove(b.key());
			return LockResult.NOT_READY;
		}
		// Deux membres du même groupe (vaisseaux déjà amarrés l'un à l'autre) : le recalage déplacerait le groupe entier, les deux
		// côtés avec. Verrouillée telle quelle, sans recalage ni lien axial.
		boolean sameGroup = a.ship() != null && b.ship() != null && groupOf(a.ship()).contains(b.ship());
		boolean aFixed = sameGroup || immovable(a.ship()) || lockedThisPhase.contains(a.ship());
		boolean bFixed = sameGroup || immovable(b.ship()) || lockedThisPhase.contains(b.ship());
		ConnectorEnd moved = null;
		ConnectorEnd fixed = null;
		if (!aFixed || !bFixed) {
			if (aFixed) {
				moved = b;
				fixed = a;
			} else if (bFixed) {
				moved = a;
				fixed = b;
			} else if (groupMass(groupOf(a.ship())) < groupMass(groupOf(b.ship()))) {
				moved = a;
				fixed = b;
			} else {
				moved = b;
				fixed = a;
			}
		}
		boolean axial = false;
		if (moved != null) {
			DockSnap.Result snap = DockSnap.snap(moved.rotation(), moved.facing(), fixed.rotation(), fixed.facing(),
				ShipSettings.connectorRollSnapDeg);
			Quaterniond correction = new Quaterniond(snap.rotation()).mul(new Quaterniond(moved.rotation()).conjugate()).normalize();
			Vector3d pivot = moved.faceCenterWorld(new Vector3d());
			Vector3d target = fixed.faceCenterWorld(new Vector3d());
			List<ShipEntity> group = groupOf(moved.ship());
			List<ShipTransform> poses = new ArrayList<>(group.size());
			for (ShipEntity member : group) {
				ShipTransform pose = member.getTransform();
				Vector3d position = correction.transform(new Vector3d(pose.position()).sub(pivot)).add(target);
				Quaterniond rotation = new Quaterniond(correction).mul(pose.rotation()).normalize();
				poses.add(new ShipTransform(position, rotation, pose.centerOfMass()));
			}
			long before = obstruction.examined();
			lockExams++;
			boolean obstructed = obstruction.obstructed(level, group, poses, OBSTRUCTION_TOLERANCE, Set.of(a.key(), b.key()));
			lockPoints += obstruction.examined() - before;
			if (requester != null) {
				requestLeft -= obstruction.examined() - before;
				lastExam.put(Author.of(requester), (long) lockExams);
			}
			if (obstructed) {
				obstructedAt = obstruction.blocking();
				return LockResult.OBSTRUCTED;
			}
			for (int i = 0; i < group.size(); i++) {
				group.get(i).setPose(poses.get(i).position(), poses.get(i).rotation());
			}
			axial = snap.axial();
		}
		createConnectorLink(a, b, axial);
		locks++;
		dirty = true;
		lockedThisPhase.addAll(groupOf(a.ship()));
		lockedThisPhase.addAll(groupOf(b.ship()));
		// Plus prêts : ni pour un autre verrouillage de la phase, ni pour le HUD (voir updateConstructionHud).
		readyPartner.remove(a.key());
		readyPartner.remove(b.key());
		lockLog.info(SpaceCraft.LOGGER, logTime(), "Connecteurs verrouillés : {} et {} ({}{})", describe(a), describe(b),
			axial ? "axial" : "non axial", moved == null ? ", sans recalage" : ", recalage de " + describe(moved));
		Component message = Component.translatable("message.spacecraft.dock.locked");
		if (a.ship() != null) {
			notifyOccupants(a.ship(), message);
		}
		if (b.ship() != null) {
			notifyOccupants(b.ship(), message);
		}
		return LockResult.LOCKED;
	}

	/** Paire encore prête sur les poses courantes : faces à portée, ports face à face (mêmes seuils que {@link #findReadyPairs}). */
	private static boolean stillReady(ConnectorEnd a, ConnectorEnd b) {
		Vector3d centerA = a.faceCenterWorld(new Vector3d());
		Vector3d centerB = b.faceCenterWorld(new Vector3d());
		return centerA.distance(centerB) <= ShipSettings.connectorCaptureDistance && aligned(a, b);
	}

	private static String describe(ConnectorEnd end) {
		return end.ship() == null ? "monde " + end.pos().toShortString() : "vaisseau " + end.ship().getId() + " " + end.pos().toShortString();
	}

	/** Liens des deux côtés, d'après les poses courantes (recalées) ; transformation axiale exacte si le recalage l'est. */
	private void createConnectorLink(ConnectorEnd a, ConnectorEnd b, boolean axial) {
		ShipTransform pa = a.pose();
		ShipTransform pb = b.pose();
		LocalTransform transform = LocalTransform.between(pa.position(), pa.rotation(), pa.centerOfMass(), pb.position(), pb.rotation(),
			pb.centerOfMass());
		if (axial) {
			transform = exactAxial(transform);
		}
		if (a.ship() != null) {
			a.ship().dock().addLink(new DockLink(DockLink.Kind.CONNECTOR, a.pos(), b.endpoint(level), b.pos(), transform, axial));
			setConnectorState(a.ship(), a.pos(), DockLink.Kind.CONNECTOR);
		} else {
			a.blockEntity().setWorldLink(new ConnectorBlockEntity.WorldLink(b.ship().getUUID(), b.pos()));
			setWorldConnectorState(a.blockEntity(), ConnectorBlock.LinkState.LOCKED);
		}
		if (b.ship() != null) {
			b.ship().dock().addLink(new DockLink(DockLink.Kind.CONNECTOR, b.pos(), a.endpoint(level), a.pos(), transform.inverse(), axial));
			setConnectorState(b.ship(), b.pos(), DockLink.Kind.CONNECTOR);
		} else {
			b.blockEntity().setWorldLink(new ConnectorBlockEntity.WorldLink(a.ship().getUUID(), a.pos()));
			setWorldConnectorState(b.blockEntity(), ConnectorBlock.LinkState.LOCKED);
		}
	}

	/** Rotation axiale la plus proche et translation arrondie à l'entier (lien axial sans dérive numérique). */
	static LocalTransform exactAxial(LocalTransform transform) {
		Quaterniond rotation = com.spacecraft.ship.math.AxisRotation.nearest(transform.rotation()).toQuaternion();
		Vector3d translation = new Vector3d(Math.rint(transform.translation().x()), Math.rint(transform.translation().y()),
			Math.rint(transform.translation().z()));
		return new LocalTransform(rotation, translation);
	}

	// --- Demandes des joueurs ----------------------------------------------------------------------

	/**
	 * Clic droit sur un connecteur (monde ou bord), ou action {@code lock_toggle} : demande traitée en phase d'amarrage, une seule en attente
	 * par connecteur et par auteur (audit de sécurité de la 0.3.0).
	 */
	public void requestToggle(GridContext context, BlockPos gridPos, Player player) {
		if (player instanceof ServerPlayer author) {
			ConnectorEnd.Key connector = keyOf(context, gridPos);
			request(connector, new ToggleRequest(author, connector, false), true);
		}
	}

	/** Action {@code lock} d'un connecteur libre : comme un clic, mais répétée, elle laisse la demande en attente à son tour. */
	public void requestLock(GridContext context, BlockPos gridPos, Player player) {
		if (player instanceof ServerPlayer author) {
			ConnectorEnd.Key connector = keyOf(context, gridPos);
			request(connector, new ToggleRequest(author, connector, false), false);
		}
	}

	/**
	 * Action {@code unlock} d'un connecteur, {@code locked} ou non : déverrouillé s'il l'est, et le verrouillage que le même auteur y avait en
	 * attente est retiré. Faux s'il n'y avait rien à faire.
	 */
	public boolean requestUnlock(GridContext context, BlockPos gridPos, Player player, boolean locked) {
		if (!(player instanceof ServerPlayer serverPlayer)) {
			return false;
		}
		ConnectorEnd.Key connector = keyOf(context, gridPos);
		Author author = Author.of(serverPlayer);
		RequestKey key = new RequestKey(author, connector);
		Request waiting = requests.get(key);
		boolean withdrawn = waiting != null && (waiting.resumed() || !locked) && requests.remove(key, waiting);
		for (Map.Entry<RequestKey, Request> other : requests.entrySet()) {
			// Même connecteur, dans ce qui reste d'une demande de toute la grille.
			if (other.getKey().author().equals(author) && other.getValue() instanceof KeyRequest rest && rest.left() != null) {
				withdrawn |= rest.left().remove(connector);
			}
		}
		if (locked) {
			request(connector, new ToggleRequest(serverPlayer, connector, false), false);
		} else if (withdrawn) {
			serverPlayer.sendOverlayMessage(Component.translatable("message.spacecraft.dock.lock_cancelled"));
		}
		return locked || withdrawn;
	}

	private static ConnectorEnd.Key keyOf(GridContext context, BlockPos gridPos) {
		return new ConnectorEnd.Key(context.ship().orElse(null) instanceof ShipEntity ship ? ship.getUUID() : null, gridPos);
	}

	/**
	 * Une seule demande en attente par auteur et par objet : la même, refaite dans la phase, est ignorée. Si la première attend depuis une
	 * phase précédente, un nouvel appui ({@code press}) du joueur l'annule ; un automate en boucle la laisse à son tour.
	 */
	private void request(Object target, Request request, boolean press) {
		RequestKey key = new RequestKey(Author.of(request.player()), target);
		Request waiting = requests.putIfAbsent(key, request);
		if (!press || waiting == null || !waiting.resumed() || key.author().automated()) {
			return;
		}
		requests.remove(key);
		if (request instanceof KeyRequest again && waiting instanceof KeyRequest first && first.locked()) {
			releaseSharedHandbrake(again);
		}
		request.player().sendOverlayMessage(Component.translatable("message.spacecraft.dock.lock_cancelled"));
	}

	/**
	 * Touche P du pilote aux commandes ({@code PilotInputPayload#FLAG_TOGGLE_LOCK}) : demande traitée en phase d'amarrage, sur
	 * toute la construction articulée du vaisseau ({@link #construction}).
	 */
	public void requestLockKey(ShipEntity ship, ServerPlayer pilot) {
		requestLockKey(ship, pilot, false);
	}

	/**
	 * Comme {@link #requestLockKey(ShipEntity, ServerPlayer)} ; {@code handbrake} : la même touche a basculé le frein à main des roues
	 * (WHEELS_DESIGN, lot R3, touche P partagée). S'il n'y a alors rien à verrouiller ni à déverrouiller, le pilote lit l'état du
	 * frein à main au lieu de « rien à verrouiller » ; sinon le frein est desserré ({@link #releaseSharedHandbrake}).
	 */
	public void requestLockKey(ShipEntity ship, ServerPlayer pilot, boolean handbrake) {
		// Une seule demande de la touche en attente par pilote (audit de sécurité du 2026-12-05, 1.B1) : chacune parcourt tous les
		// connecteurs du niveau à la phase d'amarrage, et un client ne peut pas en empiler. Le client honnête n'en envoie qu'une
		// par tick, et la phase d'amarrage les traite à chaque tick.
		request(PILOT_KEY, new KeyRequest(pilot, ship, handbrake, true, null, false), true);
	}

	/**
	 * Action de grille {@code lock_toggle} d'un bloc (logique, P9 lot S) : même effet que la touche P, mais sur la seule grille
	 * du bloc, comme avant la portée de la construction articulée (2026-12-02). Un automatisme vise un connecteur de tête par
	 * les actions de ce connecteur ({@code lock}, {@code unlock}, {@code lock_toggle}).
	 */
	public void requestGridLockToggle(ShipEntity ship, ServerPlayer actor) {
		// Une seule demande en attente par grille et par auteur (revue M6) : chacune parcourt les connecteurs du niveau, et un
		// automate en boucle (minuterie, programme) ne doit pas en empiler dans un tick.
		request(ship.getUUID(), new KeyRequest(actor, ship, false, false, null, false), true);
	}

	/**
	 * Demandes en attente, dans l'ordre d'arrivée. Un verrouillage examine la coque du côté recalé : quand la réserve de points est épuisée
	 * ({@link #requestPoints}), ceux qui restent sont repris à la phase suivante, aucun n'est perdu (audit de sécurité de la 0.3.0) ; le
	 * joueur lit « en attente » la première fois, et un nouvel appui annule ({@link #request}). Le reste d'une demande (déverrouiller,
	 * répondre « rien à verrouiller ») n'attend jamais.
	 */
	private void processRequests(List<ConnectorEnd> ends, long now) {
		requestLeft = Math.min(requestPoints, requestLeft + REQUEST_REFILL);
		if (requests.isEmpty()) {
			lastExam.clear();
			return;
		}
		Map<ConnectorEnd.Key, ConnectorEnd> byKey = new HashMap<>();
		if (requests.values().stream().anyMatch(ToggleRequest.class::isInstance)) {
			ends.forEach(end -> byKey.putIfAbsent(end.key(), end));
		}
		List<Map.Entry<RequestKey, Request>> pending = inTurn();
		requests.clear();
		for (Map.Entry<RequestKey, Request> request : pending) {
			Request left = switch (request.getValue()) {
				case ToggleRequest toggle -> processToggle(toggle, byKey.get(toggle.connector()));
				case KeyRequest key -> processKey(key, ends, now);
			};
			if (left != null) {
				requests.put(request.getKey(), left);
			}
		}
		if (requests.isEmpty()) {
			lastExam.clear();
		}
	}

	/**
	 * Demandes dans l'ordre où les traiter : celui de leur arrivée. Si certaines attendaient, une de chaque auteur à tour de rôle, le plus
	 * anciennement servi d'abord : celui dont les demandes occupent la réserve ne retient pas les autres.
	 */
	private List<Map.Entry<RequestKey, Request>> inTurn() {
		List<Map.Entry<RequestKey, Request>> arrived = new ArrayList<>();
		requests.forEach((key, request) -> arrived.add(Map.entry(key, request)));
		if (lastExam.isEmpty()) {
			return arrived;
		}
		Map<Author, ArrayDeque<Map.Entry<RequestKey, Request>>> byAuthor = new LinkedHashMap<>();
		arrived.forEach(request -> byAuthor.computeIfAbsent(request.getKey().author(), author -> new ArrayDeque<>()).add(request));
		List<Author> authors = new ArrayList<>(byAuthor.keySet());
		authors.sort(Comparator.comparingLong(author -> lastExam.getOrDefault(author, Long.MIN_VALUE)));
		List<Map.Entry<RequestKey, Request>> ordered = new ArrayList<>(arrived.size());
		while (ordered.size() < arrived.size()) {
			for (Author author : authors) {
				Map.Entry<RequestKey, Request> next = byAuthor.get(author).poll();
				if (next != null) {
					ordered.add(next);
				}
			}
		}
		return ordered;
	}

	/** Auteur déconnecté, mort ou parti dans une autre dimension : sa demande est abandonnée. */
	private boolean gone(ServerPlayer player) {
		return player.isRemoved() || player.level() != level;
	}

	/**
	 * Clic sur un connecteur : déverrouillé s'il est verrouillé, sinon verrouillé avec son partenaire prêt. Deux demandes de
	 * bascule dans la même phase (touche P puis clic, clics sur les deux connecteurs) peuvent donc verrouiller puis déverrouiller la
	 * même paire : verrouillée par la première, elle sort des paires prêtes et la seconde la trouve verrouillée. Renvoie ce qui reste à
	 * faire à la phase suivante, ou null.
	 */
	private @Nullable Request processToggle(ToggleRequest request, @Nullable ConnectorEnd end) {
		ServerPlayer player = request.player();
		if (end == null || gone(player)) {
			return null;
		}
		if (end.isLocked()) {
			if (request.resumed()) {
				// Verrouillé entre-temps par une autre demande : le joueur a lu « en attente », il lit la fin.
				player.sendOverlayMessage(Component.translatable("message.spacecraft.dock.locked"));
			} else {
				unlockConnector(end, player);
			}
			return null;
		}
		ConnectorEnd partner = readyPartner.get(end.key());
		if (partner == null) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.dock.not_ready"));
			return null;
		}
		if (requestLeft <= 0L) {
			noticePending(request);
			return new ToggleRequest(player, request.connector(), true);
		}
		reportLock(player, lock(end, partner, player), end, partner);
		return null;
	}

	/** Première remise d'un verrouillage à la phase suivante : le joueur est prévenu, une fois. */
	private static void noticePending(Request request) {
		if (!request.resumed()) {
			request.player().sendOverlayMessage(Component.translatable("message.spacecraft.dock.lock_pending"));
		}
	}

	private void reportLock(ServerPlayer player, LockResult result, ConnectorEnd a, ConnectorEnd b) {
		switch (result) {
			case LOCKED -> player.sendOverlayMessage(Component.translatable("message.spacecraft.dock.locked"));
			case OBSTRUCTED -> player.sendOverlayMessage(obstructedAt == null ? Component.translatable("message.spacecraft.dock.obstructed")
				: Component.translatable("message.spacecraft.dock.obstructed_at", obstructedAt.toShortString()));
			case DENIED -> player.sendOverlayMessage(Component.translatable("message.spacecraft.dock.denied", ownerLabel(a, b, player)));
			case NOT_READY -> player.sendOverlayMessage(Component.translatable("message.spacecraft.dock.not_ready"));
			case GRABBED -> player.sendOverlayMessage(Component.translatable(DockPermissions.GRAB_NO_DOCK));
		}
	}

	private static Component ownerLabel(ConnectorEnd a, ConnectorEnd b, ServerPlayer player) {
		for (ConnectorEnd end : List.of(a, b)) {
			if (end.ship() != null && !ShipOwnership.mayModify(player, end.ship())) {
				return ShipOwnership.ownerLabel(end.ship());
			}
			if (end.ship() == null && !DockPermissions.mayUseWorldConnector(player, end.blockEntity())) {
				return worldOwnerLabel(end.blockEntity());
			}
		}
		return Component.translatable("message.spacecraft.ship.owner.none");
	}

	/** Nom du poseur d'un connecteur du monde (refus), ou « aucun ». */
	private static Component worldOwnerLabel(ConnectorBlockEntity connector) {
		UUID placer = connector.placer();
		return AccessRules.ownerLabel(connector.getLevel() == null ? null : connector.getLevel().getServer(),
			placer == null ? null : new BlockOwner(placer, connector.placerName() == null ? "" : connector.placerName()));
	}

	/**
	 * Déverrouille le connecteur : droit sur l'un des deux vaisseaux ; pour un connecteur du monde, son poseur (ou qui y a droit)
	 * le peut aussi (audit du 2026-12-05, 2.M1).
	 */
	private void unlockConnector(ConnectorEnd end, @Nullable ServerPlayer player) {
		if (end.ship() != null) {
			DockLink link = end.ship().dock().linkAt(DockLink.Kind.CONNECTOR, end.pos());
			if (link == null) {
				return;
			}
			ShipEntity partner = loadedShip(link.other().shipOrNull());
			if (player != null && !DockPermissions.mayUnlock(player, end.ship(), partner)) {
				player.sendOverlayMessage(Component.translatable("message.spacecraft.dock.denied", ShipOwnership.ownerLabel(end.ship())));
				return;
			}
			unlockLink(end.ship(), link, player == null ? "demande" : "demande de " + player.getScoreboardName(), true);
		} else {
			ConnectorBlockEntity.WorldLink worldLink = end.blockEntity().worldLink();
			ShipEntity ship = worldLink == null ? null : loadedShip(worldLink.ship());
			if (worldLink == null) {
				return;
			}
			if (player != null && !DockPermissions.mayUnlockWorld(player, ship, end.blockEntity())) {
				player.sendOverlayMessage(Component.translatable("message.spacecraft.dock.denied",
					ship != null ? ShipOwnership.ownerLabel(ship) : worldOwnerLabel(end.blockEntity())));
				return;
			}
			DockLink link = ship == null ? null : ship.dock().linkAt(DockLink.Kind.CONNECTOR, worldLink.pos());
			if (link != null) {
				unlockLink(ship, link, player == null ? "demande" : "demande de " + player.getScoreboardName(), true);
			} else {
				end.blockEntity().setWorldLink(null);
				setWorldConnectorState(end.blockEntity(), ConnectorBlock.LinkState.UNLINKED);
				unlocks++;
				dirty = true;
			}
		}
		if (player != null) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.dock.unlocked"));
		}
	}

	/**
	 * Touche P (P8_DESIGN §5.10) : si la construction articulée du vaisseau du pilote (lui et les grilles reliées par des
	 * articulations, monde exclu, {@link #construction}) a un connecteur ou un patin prêt et verrouillable, tout ce qui est prêt
	 * est verrouillé ; sinon tout ce qu'elle a de verrouillé est déverrouillé. Droits vérifiés pour chaque paire, chaque lien.
	 * Action de grille {@code lock_toggle} ({@link #requestGridLockToggle}) : la seule grille du vaisseau.
	 *
	 * <p>Patins (remorquage) : les contacts prêts sont d'abord triés par un contrôle léger ({@link DockPermissions#manualGearLock}
	 * sans claims : droits, vaisseau ancré ou amarré ; puis délai après un arrachement, {@link GearLinks#regrabBlocked}). Rien de
	 * verrouillable : la touche déverrouille (sinon on ne lâcherait pas une épave tant qu'une autre plaque touche une station
	 * ennemie), ou montre le premier refus. Les claims ne sont vérifiés qu'au moment de saisir. Un verrou de patin posé à la main,
	 * vu du pont touché, ne se libère que si le joueur peut modifier le vaisseau du patin (« seul le remorqueur libère »), y
	 * compris par l'action {@code lock_toggle} d'un automate du vaisseau saisi. Seule la touche P d'un vrai pilote saisit (revue
	 * I2) : l'action {@code lock_toggle} (automate, faux joueur) ne pose qu'un verrou à la main là où elle le pouvait déjà. Chaque
	 * refus n'est montré qu'une fois par appui (revue M6).
	 *
	 * <p>Réserve de points épuisée ({@link #requestPoints}) : les paires qui restent sont renvoyées, à reprendre à la phase suivante, et les
	 * patins attendent la fin des paires ; null : plus rien à faire.
	 */
	private @Nullable Request processKey(KeyRequest request, List<ConnectorEnd> ends, long now) {
		ShipEntity ship = request.ship();
		ServerPlayer player = request.player();
		if (!usable(ship) || gone(player)) {
			return null;
		}
		// Connecteur sur la tête d'un piston du vaisseau (« plug rétractable ») : la touche du poste de A le prend aussi.
		List<ShipEntity> construction = request.construction() ? construction(ship) : List.of(ship);
		Set<ShipEntity> members = Collections.newSetFromMap(new IdentityHashMap<>());
		members.addAll(construction);
		List<ConnectorEnd[]> readyPairs = new ArrayList<>();
		for (ConnectorEnd end : ends) {
			ConnectorEnd partner = end.ship() != null && members.contains(end.ship()) ? readyPartner.get(end.key()) : null;
			if (partner != null && (request.left() == null || request.left().contains(end.key()))) {
				readyPairs.add(new ConnectorEnd[] {end, partner});
			}
		}
		// Saisie (revue I2) : touche P d'un vrai joueur aux commandes d'un poste de la construction, jamais l'action d'un automate.
		boolean mayGrab = request.construction() && !(player instanceof FakePlayer)
			&& construction.stream().anyMatch(member -> member.commander() == player);
		// Patins prêts : éligibles (contrôle léger) ou refusés (message gardé, une fois).
		List<GearLinks.GearContact> readyGears = new ArrayList<>();
		List<GearLinks.GearContact> readyGrabs = new ArrayList<>();
		Set<Component> refusals = new LinkedHashSet<>();
		for (ShipEntity member : construction) {
			for (GearLinks.GearContact contact : gears.contactsOf(member)) {
				if (!contact.slow() || member.dock().linkAt(DockLink.Kind.GEAR, contact.gearPos()) != null) {
					continue;
				}
				DockPermissions.GearGrant grant = DockPermissions.manualGearLock(player, contact.gearShip(), contact.carrier(), contact.touched(),
					mayGrab, false);
				if (grant.mode() == null) {
					refusals.add(grant.refusal());
				} else if (gears.regrabBlocked(contact.gearShip(), contact.carrier(), now)) {
					refusals.add(Component.translatable("message.spacecraft.dock.grab_too_soon"));
				} else {
					(grant.mode() == DockLink.LockMode.GRAB ? readyGrabs : readyGears).add(contact);
				}
			}
		}
		// Verrous sur ce que le joueur peut modifier d'abord : un train à cheval se pose sur son propre pont, il ne saisit pas l'autre vaisseau.
		readyGears.addAll(readyGrabs);
		if (!readyPairs.isEmpty() || !readyGears.isEmpty()) {
			// « Verrouillé » en dernier dès qu'une paire l'a été, même si une autre a échoué (refusée, obstruée, écartée par un
			// recalage du même appui) : les échecs sont signalés avant.
			boolean locked = false;
			Set<ConnectorEnd.Key> left = new HashSet<>();
			for (ConnectorEnd[] pair : readyPairs) {
				if (requestLeft <= 0L) {
					left.add(pair[0].key());
					continue;
				}
				LockResult result = lock(pair[0], pair[1], player);
				if (result == LockResult.LOCKED) {
					locked = true;
				} else {
					reportLock(player, result, pair[0], pair[1]);
				}
			}
			if (left.isEmpty()) {
				refusals.forEach(player::sendOverlayMessage);
			} else {
				readyGears.clear();
			}
			for (GearLinks.GearContact contact : readyGears) {
				if (contact.gearShip().dock().linkAt(DockLink.Kind.GEAR, contact.gearPos()) != null) {
					// Train à cheval sur deux vaisseaux : déjà verrouillé au premier.
					continue;
				}
				// Contrôle complet, claims compris, sur l'état courant (un patin précédent du même appui a pu lier ce vaisseau).
				DockPermissions.GearGrant grant = DockPermissions.manualGearLock(player, contact.gearShip(), contact.carrier(), contact.touched(),
					mayGrab, true);
				if (grant.mode() == null) {
					if (refusals.add(grant.refusal())) {
						player.sendOverlayMessage(grant.refusal());
					}
					continue;
				}
				lockGear(contact, player, grant.mode());
				locked = true;
			}
			if (locked) {
				releaseSharedHandbrake(request);
			}
			locked |= request.locked();
			if (!left.isEmpty()) {
				noticePending(request);
				return new KeyRequest(player, ship, request.handbrake(), request.construction(), left, locked);
			}
			if (locked) {
				player.sendOverlayMessage(Component.translatable("message.spacecraft.dock.locked"));
			}
			return null;
		}
		if (request.resumed()) {
			// Plus rien de prêt à la reprise : le joueur a lu « en attente », il lit la fin (sauf s'il a tout retiré, requestUnlock).
			if (request.locked() || !request.left().isEmpty()) {
				player.sendOverlayMessage(Component.translatable(request.locked() ? "message.spacecraft.dock.locked"
					: "message.spacecraft.dock.not_ready"));
			}
			return null;
		}
		if (construction.stream().allMatch(member -> member.dock().links().stream().allMatch(link -> link.kind() == DockLink.Kind.JOINT))) {
			player.sendOverlayMessage(refusals.isEmpty() ? nothingMessage(request) : refusals.iterator().next());
			return null;
		}
		boolean any = false;
		boolean held = false;
		for (ShipEntity member : construction) {
			// Copie relue à chaque grille : un lien entre deux grilles de la construction est retiré des deux côtés au premier.
			for (DockLink link : List.copyOf(member.dock().links())) {
				if (link.kind() == DockLink.Kind.JOINT) {
					// Les articulations ne se détachent pas à la touche P (action « détacher » de la base, P9).
					continue;
				}
				ShipEntity partner = loadedShip(link.other().shipOrNull());
				if (GearLinks.isHeldDeck(member, link) && (partner == null || !ShipOwnership.mayModify(player, partner))) {
					// Prise posée à la main, vue du vaisseau saisi : seul qui peut modifier le vaisseau du patin la libère.
					held = true;
					continue;
				}
				if (!DockPermissions.mayUnlock(player, member, partner)) {
					continue;
				}
				if (link.kind() == DockLink.Kind.GEAR && partner != null) {
					boolean pad = GearLinks.isPadSide(member, link);
					gears.inhibit(pad ? member : partner, pad ? partner : member);
				}
				unlockLink(member, link, "touche de verrouillage de " + player.getScoreboardName(), true);
				any = true;
			}
		}
		if (any) {
			releaseSharedHandbrake(request);
		}
		// Un refus dit ce que la touche n'a pas pu saisir (« votre vaisseau est lui-même saisi » contre un tiers, contre-revue) ;
		// sans refus, la prise qui tient le vaisseau, ou rien.
		Component nothing = !refusals.isEmpty() ? refusals.iterator().next() : held ? heldMessage() : nothingMessage(request);
		player.sendOverlayMessage(any ? Component.translatable("message.spacecraft.dock.unlocked") : nothing);
		return null;
	}

	/**
	 * Prise vue du vaisseau saisi : seul le remorqueur libère ; « poussez fort » seulement si la prise peut céder (tenue non nulle,
	 * revue M8).
	 */
	private static Component heldMessage() {
		return Component.translatable(DockSettings.GRAB_BREAK_FORCE_KN.get() > 0 ? "message.spacecraft.dock.grab_held"
			: "message.spacecraft.dock.grab_held_unbreakable");
	}

	/**
	 * Touche P partagée avec le frein à main (roues) : l'appui a déjà basculé le frein ; s'il a verrouillé ou déverrouillé quelque
	 * chose, le frein est desserré. Sinon chaque appui inversait le verrou et le frein ensemble : une remorque attelée serrait le
	 * frein, et un véhicule détaché du quai frein serré ne pouvait le desserrer qu'en se reverrouillant.
	 */
	private static void releaseSharedHandbrake(KeyRequest request) {
		if (request.handbrake()) {
			request.ship().control().setHandbrake(false);
		}
	}

	/** Rien à verrouiller ni à déverrouiller : état du frein à main si la touche l'a basculé (roues), sinon le message habituel. */
	private static Component nothingMessage(KeyRequest request) {
		return request.handbrake() ? WheelService.handbrakeMessage(request.ship()) : Component.translatable("message.spacecraft.dock.nothing");
	}

	// --- Patins ------------------------------------------------------------------------------------

	/**
	 * Verrouille un patin au contact d'un autre vaisseau (lien {@code GEAR}, transformation courante, sans recalage) : côté du patin
	 * ({@link DockLink.GearSide#PAD}) chez le vaisseau du patin, côté du pont chez le vaisseau touché. {@code mode} : verrouillage
	 * automatique d'atterrissage, ou touche P ({@link DockPermissions#manualGearLock}). Posé à la main : les occupants de chaque
	 * vaisseau de la construction articulée touchée dont le joueur n'est pas de l'équipage sont prévenus, au nom du propriétaire du
	 * remorqueur (revue C1 : le pilote d'une tête du vaisseau saisi aussi).
	 */
	void lockGear(GearLinks.GearContact contact, @Nullable ServerPlayer requester, DockLink.LockMode mode) {
		ShipEntity gearShip = contact.gearShip();
		ShipEntity carrier = contact.carrier();
		ShipTransform a = gearShip.getTransform();
		ShipTransform b = carrier.getTransform();
		LocalTransform transform = LocalTransform.between(a.position(), a.rotation(), a.centerOfMass(), b.position(), b.rotation(), b.centerOfMass());
		DockLink link = new DockLink(DockLink.Kind.GEAR, contact.gearPos(), new Endpoint.ShipEndpoint(carrier.getUUID()), contact.touched(),
			transform, false, null, mode, DockLink.GearSide.PAD);
		gearShip.dock().addLink(link);
		carrier.dock().addLink(link.reversed(new Endpoint.ShipEndpoint(gearShip.getUUID())));
		locks++;
		dirty = true;
		// Comme un connecteur (lock) : les deux groupes restent fixes pour les verrouillages suivants de la phase.
		lockedThisPhase.addAll(groupOf(gearShip));
		lockedThisPhase.addAll(groupOf(carrier));
		gearLog.info(SpaceCraft.LOGGER, logTime(), "Patin {} du vaisseau {} verrouillé sur le vaisseau {} (bloc {}, {}){}",
			contact.gearPos().toShortString(), gearShip.getId(), carrier.getId(), contact.touched().toShortString(), mode.getSerializedName(),
			requester == null ? "" : " par " + requester.getScoreboardName());
		notifyOccupants(gearShip, Component.translatable("message.spacecraft.dock.gear_locked"));
		if (mode.manual() && requester != null) {
			Component grabbed = Component.translatable(GRABBED_MESSAGE, ShipOwnership.ownerLabel(gearShip));
			for (ShipEntity member : GrabScope.joined(carrier, this::loadedShip)) {
				if (!ShipOwnership.isCrew(requester, member)) {
					notifyOccupants(member, grabbed);
				}
			}
		}
	}

	/**
	 * Entrée fraîche non nulle d'un pilote du vaisseau qui porte un patin verrouillé automatiquement : déverrouillage et départ
	 * (même règle que le garage) ; le verrouillage automatique de la paire est suspendu tant qu'un patin la touche. Un verrou posé à
	 * la main (touche P) tient : seuls P, un patin cassé ou meulé et l'arrachement ({@link GearBreakaway}) le libèrent ; dans un
	 * groupe statique, où la commande ne fait rien, le pilote lit « P pour libérer » ({@link #noticeHeld}).
	 */
	private void unlockGearsByPilotInput(List<ShipEntity> ships, long now) {
		for (ShipEntity ship : ships) {
			if (!ship.dock().hasLinks() || ship.control().inputAt(now).isZero()) {
				continue;
			}
			boolean held = false;
			for (DockLink link : List.copyOf(ship.dock().links())) {
				if (link.kind() != DockLink.Kind.GEAR || !GearLinks.isPadSide(ship, link)) {
					continue;
				}
				if (link.mode().manual()) {
					held = true;
					continue;
				}
				ShipEntity carrier = loadedShip(link.other().shipOrNull());
				if (carrier != null) {
					gears.inhibit(ship, carrier);
				}
				unlockLink(ship, link, "commande du pilote", true);
			}
			ShipCluster cluster = ship.dock().cluster();
			if (held && (cluster == null || !cluster.isDynamic()) && ship.commander() instanceof ServerPlayer pilot) {
				noticeHeld(pilot, now);
			}
		}
	}

	/**
	 * Rappel « P pour libérer » au pilote d'un vaisseau tenu par un verrou de patin posé à la main dans un groupe statique, au plus
	 * toutes les {@value #BARRED_NOTICE_TICKS} ticks.
	 */
	private static void noticeHeld(ServerPlayer pilot, long gameTime) {
		Long last = HELD_NOTICES.get(pilot);
		if (last != null && gameTime - last < BARRED_NOTICE_TICKS && gameTime >= last) {
			return;
		}
		HELD_NOTICES.put(pilot, gameTime);
		pilot.sendOverlayMessage(Component.translatable("message.spacecraft.dock.gear_held", Component.keybind(LOCK_KEY)));
	}

	// --- Groupes -----------------------------------------------------------------------------------

	/** Composition des groupes d'après les liens actifs ; un groupe de même structure est gardé tel quel. */
	private void rebuildClusters(List<ShipEntity> ships) {
		dirty = false;
		recompositions++;
		Map<UUID, ShipEntity> byId = new HashMap<>();
		List<ClusterGraph.Node<UUID>> nodes = new ArrayList<>();
		known.clear();
		for (ShipEntity ship : ships) {
			if (!ship.dock().hasLinks()) {
				continue;
			}
			known.add(ship);
			byId.put(ship.getUUID(), ship);
			nodes.add(new ClusterGraph.Node<>(ship.getUUID(), ship.getMass(), ship.isAnchored(), worldLinked.contains(ship.getUUID()),
				heldShips.contains(ship.getUUID()), worldJointHeads.containsKey(ship.getUUID())));
		}
		List<ClusterGraph.Component<UUID>> components = ClusterGraph.build(nodes, activeEdges);
		List<ShipCluster> fresh = new ArrayList<>();
		List<ShipCluster> created = new ArrayList<>();
		for (ClusterGraph.Component<UUID> component : components) {
			boolean world = false;
			for (UUID id : component.members()) {
				world |= worldLinked.contains(id);
			}
			if (component.size() < 2 && !world && !component.held()) {
				continue;
			}
			List<ShipEntity> members = new ArrayList<>();
			Map<ShipEntity, LocalTransform> transforms = new IdentityHashMap<>();
			for (UUID id : component.members()) {
				ShipEntity member = byId.get(id);
				members.add(member);
				transforms.put(member, component.transforms().get(id));
			}
			ShipCluster candidate = withJoints(component, byId, members, transforms, world);
			ShipCluster existing = null;
			for (ShipCluster old : clusters) {
				if (old.sameStructure(candidate)) {
					existing = old;
					break;
				}
			}
			if (existing != null) {
				fresh.add(existing);
			} else {
				fresh.add(candidate);
				created.add(candidate);
			}
		}
		// Groupes dissous : leurs membres hors de tout nouveau groupe reprennent leur propre physique.
		Set<ShipEntity> inFresh = Collections.newSetFromMap(new IdentityHashMap<>());
		for (ShipCluster cluster : fresh) {
			inFresh.addAll(cluster.members());
		}
		for (ShipCluster old : clusters) {
			if (fresh.contains(old)) {
				continue;
			}
			dissolutions++;
			ShipSaves.onUndocked(old.members());
			for (ShipEntity member : old.members()) {
				if (member.dock().cluster() == old) {
					member.dock().setCluster(null);
				}
				if (!inFresh.contains(member) && !member.isRemoved() && old.isDynamic() && member != old.frame()) {
					member.getCollisionBody().clearContacts();
					member.wakeUp();
				} else if (!inFresh.contains(member) && !member.isRemoved() && old.isDynamic() && member == old.frame()) {
					// Ancien repère (B5) : son état de collision portait les coques de tout le groupe ; il revient à la sienne, et
					// son appui ou ses patins au sol (peut-être ceux d'un autre membre) sont réévalués au tick suivant.
					member.getCollisionBody().bindShip(member, member.getStorage());
					member.wakeUp();
				} else if (!inFresh.contains(member) && !member.isRemoved() && old.hasJoints()) {
					// Groupe statique à articulations (P9) : une tête détachée part avec la vitesse de son point, même en apesanteur.
					member.getCollisionBody().clearContacts();
					member.wakeUp();
				}
			}
			broadcastDissolved(old);
			dissolvedLog.info(SpaceCraft.LOGGER, logTime(), "Amarrage : {} dissous", old);
		}
		clusters = fresh;
		for (ShipCluster cluster : fresh) {
			for (ShipEntity member : cluster.members()) {
				member.dock().setCluster(cluster);
			}
		}
		for (ShipCluster cluster : created) {
			form(cluster);
			broadcastCluster(cluster);
		}
	}

	/**
	 * Groupe candidat avec ses articulations (P9, lot 1) : arbre couvrant (parent et arête de chaque membre), articulations
	 * des arêtes de l'arbre (enfant = membre du côté opposé au repère), articulation du monde du repère, conflits :
	 * <ul>
	 *   <li>boucle (arête en trop qui ferme un cycle passant par l'articulation, {@link ClusterGraph}) ; si l'arête en trop
	 *       est l'articulation elle-même, elle est hors de l'arbre : pas de {@link ClusterJoint}, sa clé va dans
	 *       {@link ShipCluster#conflictsOutsideTree()} (la base affiche le conflit, pas « retenue ») ;</li>
	 *   <li>articulation du monde d'une tête qui n'est pas le repère : la tête est tenue aussi par un membre ancré (le repère)
	 *       ou par une autre articulation du monde, entre deux points fixes ; clé dans
	 *       {@link ShipCluster#conflictsOutsideTree()} ;</li>
	 *   <li>groupe statique : sous-arborescence mobile qui contient un membre ancré ou relié au monde (elle ne peut pas bouger
	 *       sans arracher ce lien) ; pour l'articulation du monde du repère, tout autre membre ancré ou relié au monde.</li>
	 * </ul>
	 * Une articulation du monde d'une tête qui n'est pas le repère n'est pas mobile (le groupe est tenu par un autre lien).
	 */
	private ShipCluster withJoints(ClusterGraph.Component<UUID> component, Map<UUID, ShipEntity> byId, List<ShipEntity> members,
			Map<ShipEntity, LocalTransform> transforms, boolean world) {
		ShipEntity frame = byId.get(component.frame());
		List<ClusterJoint> joints = new ArrayList<>();
		ClusterJoint worldJoint = null;
		JointKey frameWorld = worldJointHeads.get(component.frame());
		JointInfo frameInfo = frameWorld == null ? null : jointInfos.get(frameWorld);
		if (frameInfo != null) {
			worldJoint = new ClusterJoint(frameInfo.key(), null, frameInfo.head(), frameInfo.headPos(), frameInfo.axis(), frameInfo.zero(), null,
				false, frameInfo.value(), frameInfo.rate());
			joints.add(worldJoint);
		}
		Map<ShipEntity, ShipCluster.Parent> tree = new IdentityHashMap<>();
		for (UUID id : component.members()) {
			ClusterGraph.TreeEdge<UUID> edge = component.tree().get(id);
			if (edge == null) {
				continue;
			}
			ShipEntity member = byId.get(id);
			ClusterJoint joint = null;
			if (edge.joint() instanceof JointKey key && jointInfos.get(key) instanceof JointInfo info) {
				joint = new ClusterJoint(key, info.base(), info.head(), info.headPos(), info.axis(), info.zero(), member,
					component.conflicts().contains(key), info.value(), info.rate());
				joints.add(joint);
			}
			tree.put(member, new ShipCluster.Parent(byId.get(edge.parent()), edge.toParent(), joint));
		}
		Set<JointKey> conflictsOutsideTree = new HashSet<>();
		for (Object conflict : component.conflicts()) {
			if (conflict instanceof JointKey key) {
				conflictsOutsideTree.add(key);
			}
		}
		for (UUID id : component.members()) {
			JointKey headWorld = worldJointHeads.get(id);
			if (headWorld != null && !id.equals(component.frame())) {
				conflictsOutsideTree.add(headWorld);
			}
		}
		for (ClusterJoint joint : joints) {
			conflictsOutsideTree.remove(joint.key());
		}
		ShipCluster cluster = new ShipCluster(frame, members, transforms, component.isStatic(), component.held(), world, tree, joints, worldJoint,
			conflictsOutsideTree);
		if (component.isStatic()) {
			for (ClusterJoint joint : joints) {
				List<ShipEntity> moving = joint.child() == null ? members : cluster.subtree(joint.child());
				for (ShipEntity member : moving) {
					boolean pinned = member.isAnchored() || worldLinked.contains(member.getUUID()) && !(joint == worldJoint && member == frame);
					if (pinned) {
						joint.setConflict(true);
						break;
					}
				}
			}
		}
		return cluster;
	}

	/**
	 * Formation d'un groupe : groupe dynamique, vitesses par conservation de la quantité de mouvement (nulles si le repère
	 * est garé) puis poses et vitesses de chaque membre dérivées ; groupe statique, poses dérivées une fois, vitesses
	 * nulles (le repère tête d'une articulation du monde est d'abord posé par elle, P9) ; groupe retenu, rien ne bouge.
	 */
	private void form(ShipCluster cluster) {
		formations++;
		ShipEntity frame = cluster.frame();
		if (cluster.isHeld()) {
			formedLog.info(SpaceCraft.LOGGER, logTime(), "Amarrage : {} formé (retenu : un partenaire n'est pas chargé)", cluster);
			return;
		}
		ClusterJoint worldJoint = cluster.worldJoint();
		if (worldJoint != null) {
			LocalTransform world = worldJoint.headToBase(worldJoint.value());
			frame.setDerivedPose(world.apply(frame.getCenterOfMass(), new Vector3d()), new Quaterniond(world.rotation()), new Vector3d(),
				new Vector3d());
			frame.dock().markPoseChanged();
		}
		ClusterMass.Composite composite = cluster.composite();
		RigidBodyState group = new RigidBodyState();
		ShipTransform pose = frame.getTransform();
		ClusterMass.centerWorld(pose.position(), pose.rotation(), frame.getCenterOfMass(), composite.centerOfMass(), group.position);
		group.rotation.set(pose.rotation());
		if (cluster.isDynamic() && !frame.isParked()) {
			List<ClusterMass.MemberMotion> motions = new ArrayList<>();
			for (ShipEntity member : cluster.members()) {
				ShipTransform memberPose = member.getTransform();
				motions.add(new ClusterMass.MemberMotion(member.getMass(), new Vector3d(memberPose.position()), new Quaterniond(memberPose.rotation()),
					member.getInertia(new Matrix3d()), new Vector3d(member.getVelocity()), new Vector3d(member.getAngularVelocity())));
			}
			ClusterMass.formationVelocity(motions, composite, group.position, group.rotation, group.velocity, group.angularVelocity);
			// Articulation en mouvement (P9) : les vitesses des membres comprennent le mouvement interne ; la vitesse angulaire du
			// repère en est déduite (L = I·ω_c + L_int), et le mouvement interne est gardé pour la dérivation des membres.
			if (cluster.joints().stream().anyMatch(joint -> joint.rate() != 0.0)) {
				Vector3d internalMomentum = new Vector3d();
				Vector3d internalAngular = new Vector3d();
				Map<ShipEntity, Vector3d[]> motion = JointService.internalState(cluster, group.position, internalMomentum, internalAngular);
				Matrix3d rotation = group.rotation.get(new Matrix3d());
				Matrix3d inertiaWorld = new Matrix3d(rotation).mul(composite.inertia()).mul(new Matrix3d(rotation).transpose());
				group.angularVelocity.sub(com.spacecraft.ship.physics.ShipPhysics.invertInertia(inertiaWorld, new Matrix3d()).transform(internalAngular));
				cluster.setInternalMotion(level.getGameTime(), motion, internalMomentum);
			}
		}
		cluster.deriveMembers(group, composite);
		for (ShipEntity member : cluster.members()) {
			if (member != frame) {
				member.getCollisionBody().clearContacts();
			}
			if (cluster.hasJoints() && !cluster.isDynamic()) {
				// Poses recalées (articulation d'un groupe statique) : diffusées au prochain post-tick.
				member.dock().markPoseChanged();
			}
		}
		if (cluster.isDynamic()) {
			frame.wakeUp();
		}
		formedLog.info(SpaceCraft.LOGGER, logTime(), () -> String.format(Locale.ROOT, "Amarrage : %s formé, masse %.0f kg, v = %.3f m/s, "
			+ "ω = %.4f rad/s", cluster, composite.mass(), group.velocity.length(), group.angularVelocity.length()));
	}

	/** Temps des limiteurs de journaux : ticks du serveur (communs à tous les niveaux). */
	private long logTime() {
		return level.getServer().getTickCount();
	}

	/**
	 * Membre de commande de chaque groupe dynamique (D4) : celui du pilote dont l'entrée non nulle est la plus récente ;
	 * sinon le membre de commande courant s'il a encore un poste ; sinon le repère s'il a un poste ; sinon le premier membre
	 * qui en a un. L'entrée récente ne compte que d'un pilote qualifié ({@link #mayCommand}) ; les replis ne regardent pas le
	 * pilote : le groupe garde toujours un membre de commande, donc ses amortisseurs. Un pilote disqualifié retenu ainsi n'a
	 * aucune commande ({@link #barredFromCommand} : entrée remise à zéro à chaque tick) — audit du 2026-12-05, 2.C1.
	 */
	private void updateControl(long now) {
		for (ShipCluster cluster : clusters) {
			for (ShipEntity member : cluster.members()) {
				if (!member.control().inputAt(now).isZero()) {
					lastInputTick.put(member, now);
				}
			}
			if (!cluster.isDynamic()) {
				cluster.setControlMember(null);
				continue;
			}
			ShipEntity best = null;
			long bestTick = Long.MIN_VALUE;
			for (ShipEntity member : cluster.members()) {
				Long tick = lastInputTick.get(member);
				// Commandant assis ou à distance (REMOTE_CONTROL_DESIGN, lot 2), à un poste ou une commande à distance.
				if (member.seats().hasCommander() && member.seats().hasControls() && tick != null && tick > bestTick
					&& mayCommand(cluster, member)) {
					best = member;
					bestTick = tick;
				}
			}
			if (best == null) {
				ShipEntity current = cluster.controlMember();
				if (current != null && cluster.contains(current) && current.seats().hasControls()) {
					best = current;
				} else if (cluster.frame().seats().hasControls()) {
					best = cluster.frame();
				} else {
					for (ShipEntity member : cluster.members()) {
						if (member.seats().hasControls()) {
							best = member;
							break;
						}
					}
				}
			}
			cluster.setControlMember(best);
		}
	}

	/**
	 * Le pilote aux commandes de {@code member} peut-il commander tout le groupe : piloter chaque membre possédé
	 * ({@link ShipOwnership#mayPilot}) ? Sans pilote : oui (aucune entrée). Audit du 2026-12-05, 2.C1 : le consentement d'un
	 * vaisseau possédé à l'amarrage d'un vaisseau public ne vaut qu'au verrouillage ; l'étranger qui s'assoit ensuite dans le
	 * vaisseau public (ouvert à tous) ne remorque pas le vaisseau possédé. Protection inactive : toujours.
	 */
	private static boolean mayCommand(ShipCluster cluster, ShipEntity member) {
		return foreignMember(cluster, member) == null;
	}

	/**
	 * Premier membre possédé du groupe que le pilote de {@code member} ne peut pas piloter, ou null (sans pilote : null). Remorquage
	 * (P8_DESIGN §5.6) : un vaisseau saisi par un remorqueur que ce pilote peut piloter ne compte pas ({@link #grabbedFor}, calculé
	 * seulement si un membre étranger est trouvé).
	 */
	private static @Nullable ShipEntity foreignMember(ShipCluster cluster, ShipEntity member) {
		if (!(member.commander() instanceof Player pilot)) {
			return null;
		}
		Set<ShipEntity> grabbed = null;
		for (ShipEntity other : cluster.members()) {
			if (other.owner() != null && !ShipOwnership.mayPilot(pilot, other)) {
				if (grabbed == null) {
					grabbed = grabbedFor(cluster, pilot);
				}
				if (!grabbed.contains(other)) {
					return other;
				}
			}
		}
		return null;
	}

	/**
	 * Membres du groupe saisis pour le compte de {@code pilot} : ceux qui portent un lien {@link DockLink.LockMode#GRAB} côté pont
	 * dont le vaisseau du patin est dans le groupe et pilotable par lui, puis leurs têtes d'articulation, de proche en proche et
	 * vers le bas seulement ({@link GrabScope#heads} : ce que la saisie emporte et a vérifié ; jamais le parent d'un vaisseau saisi,
	 * revue C1), sans jamais y ajouter un vaisseau qui porte un patin posé à la main. Seule une saisie exempte de la règle 2.C1 :
	 * un vaisseau public posé à la main ({@code MANUAL}) sur un vaisseau possédé laisse l'étranger assis dedans sans commandes.
	 */
	private static Set<ShipEntity> grabbedFor(ShipCluster cluster, Player pilot) {
		Set<ShipEntity> grabbed = Collections.newSetFromMap(new IdentityHashMap<>());
		for (ShipEntity member : cluster.members()) {
			for (DockLink link : member.dock().links()) {
				if (link.kind() == DockLink.Kind.GEAR && link.mode() == DockLink.LockMode.GRAB && link.side() == DockLink.GearSide.DECK
					&& memberOf(cluster, link.other().shipOrNull()) instanceof ShipEntity pad && ShipOwnership.mayPilot(pilot, pad)) {
					grabbed.add(member);
					for (ShipEntity head : GrabScope.heads(member, uuid -> memberOf(cluster, uuid))) {
						if (!carriesHeldPad(head)) {
							grabbed.add(head);
						}
					}
					break;
				}
			}
		}
		return grabbed;
	}

	/** Membre du groupe d'identifiant {@code uuid}, ou null. */
	private static @Nullable ShipEntity memberOf(ShipCluster cluster, @Nullable UUID uuid) {
		if (uuid == null) {
			return null;
		}
		for (ShipEntity member : cluster.members()) {
			if (member.getUUID().equals(uuid)) {
				return member;
			}
		}
		return null;
	}

	/** Le vaisseau porte-t-il un patin verrouillé à la main (remorqueur) ? */
	private static boolean carriesHeldPad(ShipEntity ship) {
		for (DockLink link : ship.dock().links()) {
			if (link.kind() == DockLink.Kind.GEAR && link.mode().manual() && GearLinks.isPadSide(ship, link)) {
				return true;
			}
		}
		return false;
	}

	/** Le vaisseau est-il tenu par un verrou de patin posé à la main, vu du pont ({@link GearLinks#isHeldDeck}) ? */
	static boolean heldByPad(ShipEntity ship) {
		for (DockLink link : ship.dock().links()) {
			if (GearLinks.isHeldDeck(ship, link)) {
				return true;
			}
		}
		return false;
	}

	/** Un vaisseau de la construction articulée de {@code ship} (dans le groupe) est-il tenu par un verrou de patin posé à la main ? */
	private static boolean heldConstruction(ShipCluster cluster, ShipEntity ship) {
		for (ShipEntity member : GrabScope.joined(ship, uuid -> memberOf(cluster, uuid))) {
			if (heldByPad(member)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Groupe statique (revue M4) : la construction articulée de {@code ship} est-elle saisie (lien {@link DockLink.LockMode#GRAB}
	 * côté pont) par un vaisseau de patin, membre du groupe, que {@code pilot} ne pilote pas ? Le pilote saisi n'y a alors pas plus
	 * de commandes (gâchette comprise) que dans un groupe dynamique ; il peut s'arracher ({@link GearBreakaway}). Un verrou
	 * {@code MANUAL} (vaisseau public, ou de son équipage) ne change rien dans un groupe statique.
	 */
	private static boolean heldAgainst(ShipCluster cluster, ShipEntity ship, Player pilot) {
		for (ShipEntity member : GrabScope.joined(ship, uuid -> memberOf(cluster, uuid))) {
			for (DockLink link : member.dock().links()) {
				if (link.mode() == DockLink.LockMode.GRAB && GearLinks.isHeldDeck(member, link)
					&& memberOf(cluster, link.other().shipOrNull()) instanceof ShipEntity pad
					&& !ShipOwnership.mayPilot(pilot, pad)) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Le pilote de {@code ship} est-il privé de commandes parce que le groupe amarré (dynamique) du vaisseau comprend un
	 * vaisseau possédé qu'il ne peut pas piloter (audit du 2026-12-05, 2.C1) ? Son entrée est alors remise à zéro à chaque
	 * tick, gâchette et amortisseurs compris ({@code ShipEntity}, {@code ShipServerHandlers#onPilotInput}) : il ne remorque
	 * pas le vaisseau d'autrui, et les amortisseurs du membre de commande tiennent le groupe. Frein à main et touche de
	 * verrouillage lui restent (on libère toujours le sien ; une prise de patin, seul le remorqueur la libère). Hors groupe ou
	 * protection inactive : non ; groupe statique : seulement le pilote d'une construction saisie (voir plus bas). Exception, le
	 * remorquage (P8_DESIGN §5.6) : le vaisseau saisi avec P par un remorqueur que ce pilote peut piloter ne le prive pas de
	 * commandes ({@link #grabbedFor}) ; le pilote du vaisseau saisi, lui,
	 * reste privé de commandes et ne peut que s'arracher ({@link GearBreakaway}), y compris dans un groupe statique (revue M4,
	 * {@link #heldAgainst} : un remorqueur posé sur sa station, ancré).
	 */
	public static boolean barredFromCommand(ShipEntity ship) {
		ShipCluster cluster = ship.dock().cluster();
		if (cluster == null) {
			return false;
		}
		if (cluster.isDynamic()) {
			return foreignMember(cluster, ship) != null;
		}
		return ship.commander() instanceof Player pilot && heldAgainst(cluster, ship, pilot);
	}

	/**
	 * Rappel au pilote privé de commandes ({@link #barredFromCommand}) qui essaie de piloter : barre d'action, au plus toutes
	 * les {@value #BARRED_NOTICE_TICKS} ticks. Rien pour une construction tenue par un verrou de patin posé à la main (le vaisseau,
	 * ou une autre grille de sa construction articulée) : son pilote lit l'avancement de son arrachement ({@link GearBreakaway}).
	 */
	public static void noticeBarred(ServerPlayer pilot, ShipEntity ship, long gameTime) {
		ShipCluster cluster = ship.dock().cluster();
		ShipEntity foreign = cluster == null ? null : foreignMember(cluster, ship);
		if (foreign == null || heldConstruction(cluster, ship)) {
			return;
		}
		Long last = BARRED_NOTICES.get(pilot);
		if (last != null && gameTime - last < BARRED_NOTICE_TICKS && gameTime >= last) {
			return;
		}
		BARRED_NOTICES.put(pilot, gameTime);
		pilot.sendOverlayMessage(Component.translatable(BARRED_MESSAGE, ShipOwnership.ownerLabel(foreign)));
	}

	/** Table des connecteurs actifs du niveau (réseaux partagés), remplacée seulement si elle change. */
	private void refreshLinkTable() {
		GridLinkTable current = GridLinkTable.of(level);
		if (current == null ? activeConnectorPairs.isEmpty() : current.samePairs(activeConnectorPairs)) {
			return;
		}
		GridLinkTable.set(level, new GridLinkTable(level, activeConnectorPairs));
	}

	// --- Client ------------------------------------------------------------------------------------

	/**
	 * Composition du groupe pour les clients (v2, P9) : {@code T_i} de chaque membre à l'envoi, parent et arête dans l'arbre
	 * (rigide, ou articulation avec sa géométrie et sa valeur), articulation du monde de la tête-repère.
	 */
	public static ShipClusterPayload payload(ShipCluster cluster) {
		List<ShipClusterPayload.Member> members = new ArrayList<>();
		for (ShipEntity member : cluster.members()) {
			if (member != cluster.frame() && members.size() < ShipClusterPayload.MAX_MEMBERS) {
				LocalTransform transform = cluster.transformOf(member);
				ShipCluster.Parent parent = cluster.parentOf(member);
				if (parent == null) {
					members.add(new ShipClusterPayload.Member(member.getId(), new Quaterniond(transform.rotation()), new Vector3d(transform.translation())));
					continue;
				}
				ClusterJoint joint = parent.joint();
				members.add(new ShipClusterPayload.Member(member.getId(), new Quaterniond(transform.rotation()), new Vector3d(transform.translation()),
					parent.parent().getId(), new Quaterniond(parent.rigid().rotation()), new Vector3d(parent.rigid().translation()),
					joint == null ? null : jointWire(joint)));
			}
		}
		ClusterJoint worldJoint = cluster.worldJoint();
		return new ShipClusterPayload(cluster.frame().getId(), members, cluster.frame().level().getGameTime(),
			worldJoint == null ? null : jointWire(worldJoint));
	}

	private static ShipClusterPayload.Joint jointWire(ClusterJoint joint) {
		return new ShipClusterPayload.Joint(joint.id(), joint.axis().kind(), new Vector3d(joint.axis().origin()), new Vector3d(joint.axis().axis()),
			new Quaterniond(joint.zero().rotation()), new Vector3d(joint.zero().translation()), joint.child() == null || joint.childIsHead(),
			joint.value(), (float) joint.rate());
	}

	private static void sendCluster(ShipCluster cluster, ServerPlayer player) {
		if (ServerPlayNetworking.canSend(player, ShipClusterPayload.TYPE)) {
			ServerPlayNetworking.send(player, payload(cluster));
		}
	}

	private static void broadcastCluster(ShipCluster cluster) {
		ShipClusterPayload payload = payload(cluster);
		for (ServerPlayer player : trackers(cluster.members())) {
			if (ServerPlayNetworking.canSend(player, ShipClusterPayload.TYPE)) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	private static void broadcastDissolved(ShipCluster cluster) {
		ShipClusterPayload payload = new ShipClusterPayload(cluster.frame().getId(), List.of());
		for (ServerPlayer player : trackers(cluster.members())) {
			if (ServerPlayNetworking.canSend(player, ShipClusterPayload.TYPE)) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	private static Collection<ServerPlayer> trackers(List<ShipEntity> ships) {
		Set<ServerPlayer> players = Collections.newSetFromMap(new IdentityHashMap<>());
		for (ShipEntity ship : ships) {
			if (!ship.isRemoved()) {
				players.addAll(PlayerLookup.tracking(ship));
			}
		}
		return players;
	}

	// --- HUD -----------------------------------------------------------------------------------------

	/**
	 * Drapeaux d'amarrage du HUD du pilote ({@code PilotStatusPayload#dockState}) : connecteurs et patins du vaisseau et de
	 * toute sa construction articulée (table de la dernière phase, {@link #updateConstructionHud}).
	 */
	public static byte hudFlags(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return 0;
		}
		DockingService service = SERVICES.get(level);
		int flags = service == null ? lockedFlags(ship) : service.ownFlags(ship) | service.constructionHud.getOrDefault(ship.getUUID(), 0);
		ShipCluster cluster = ship.dock().cluster();
		if (cluster != null && cluster.isDynamic() && cluster.controlMember() != null && cluster.controlMember() != ship) {
			flags |= PilotStatusPayload.CONTROLLED_BY_OTHER;
		}
		return (byte) flags;
	}

	/** Le connecteur de ce vaisseau (ou du monde : {@code ship} null) est prêt (tests). */
	public boolean isReady(@Nullable ShipEntity ship, BlockPos pos) {
		return readyPartner.containsKey(new ConnectorEnd.Key(ship == null ? null : ship.getUUID(), pos));
	}

	/**
	 * Verrouille tout de suite deux connecteurs (tests) : même chemin que le verrouillage automatique ({@link #lock}), mais
	 * sans la condition « prêt » ({@link #findReadyPairs}) : ni alignement, ni vitesse, ni règle de la même construction (deux
	 * connecteurs d'un même groupe mécanique se verrouillent quand même).
	 */
	public LockResult lockForTests(@Nullable ShipEntity a, BlockPos posA, @Nullable ShipEntity b, BlockPos posB) {
		ConnectorEnd endA = endFor(a, posA);
		ConnectorEnd endB = endFor(b, posB);
		if (endA == null || endB == null) {
			return LockResult.NOT_READY;
		}
		LockResult result = lock(endA, endB, null);
		lockedThisPhase.clear();
		if (result == LockResult.LOCKED) {
			refreshNow();
		}
		return result;
	}

	private @Nullable ConnectorEnd endFor(@Nullable ShipEntity ship, BlockPos pos) {
		if (ship != null) {
			var host = ship.blockEntityHost();
			return host != null && host.get(pos) instanceof ConnectorBlockEntity connector
				? new ConnectorEnd(ship, pos, connector, ship.getBlockState(pos)) : null;
		}
		ConnectorBlockEntity connector = connectors.worldAt(pos);
		return connector == null ? null : new ConnectorEnd(null, pos, connector, connector.getBlockState());
	}
}
