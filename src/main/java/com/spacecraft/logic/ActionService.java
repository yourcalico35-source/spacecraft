package com.spacecraft.logic;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipEntity;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Exécution des actions (D7, D8, P9_DESIGN §4.3) : tout ce qui « agit » (terminal, barre d'outils, minuterie, capteur,
 * contrôleur d'événements, bouton, programme) passe par {@link #perform}.
 *
 * <p>Règles :
 * <ul>
 *   <li>la cible est résolue côté serveur dans la construction de la source ({@link ConstructResolver}), à chaque
 *       exécution ; absente : {@link Result#MISSING}, rien ne se passe ;</li>
 *   <li>un groupe agit sur ses blocs dont le type déclare l'action, les autres sont ignorés ;</li>
 *   <li>action inconnue du type ou argument hors du type déclaré : refus, rien ne se passe ;</li>
 *   <li>chaque cible, de la grille de la source comme d'un autre membre de la construction, doit être commandable par
 *       l'auteur — joueur, ou propriétaire de la source ({@link TargetRights} : protections à sa position et règle de
 *       propriété) —, à l'offre comme à chaque exécution (revue finale de P9, B1 : une grille statique peut mêler les blocs
 *       de plusieurs joueurs ; amarrer une grille à celle d'un autre ne donne aucun pouvoir sur ses blocs) ; sinon refus ;</li>
 *   <li>action que la cible refuse en ce moment ({@link ActionGate} : armes désactivées sur ce serveur) : refus, rien ne se
 *       passe ;</li>
 *   <li>une action différée (D8) entre dans la file du niveau, exécutée au début d'un tick suivant ({@link #tickDeferred},
 *       phase {@link #LOGIC_PHASE} avant les grilles) ; une même cible au plus une fois par tick ; file bornée, entrées
 *       reportées comprises, et au plus {@link LogicSettings#deferredPerConstruct} entrées en attente par construction et par
 *       propriétaire de la source ({@link Result#THROTTLED} au-delà, revue finale, I3) ; en multijoueur, au plus
 *       {@link LogicSettings#deferredPerOwner} par propriétaire de la source (audit 6.M1), les
 *       {@link LogicSettings#deferredReservedForPlayers} dernières places réservées aux actions qu'un joueur déclenche
 *       lui-même ({@link #direct}) ; une entrée ne garde ni joueur ni block entity : l'auteur est retrouvé au tick d'exécution
 *       (joueur déconnecté ou source retirée entre-temps : rien) ;</li>
 *   <li>par construction, par propriétaire de l'auteur (audit 2.B4) et par tick : au plus
 *       {@link LogicSettings#actionsPerConstructPerTick} actions exécutées et {@link LogicSettings#visitsPerConstructPerTick}
 *       visites (cible résolue, membre de groupe parcouru ; audit 6.C1) ; en multijoueur, au plus
 *       {@link LogicSettings#visitsPerOwnerPerTick} visites par propriétaire dans le niveau. Les membres d'un groupe qui
 *       appartiennent à un propriétaire que l'auteur ne commande pas sont sautés d'un coup, pour une visite, et ceux sans
 *       poseur après {@value #NO_PLACER_REFUSALS} refus consécutifs des protections (multijoueur). Une action de groupe
 *       s'arrête dès qu'un budget ou un quota est épuisé ; une liste aussi, dès que les visites le sont ;</li>
 *   <li>en multijoueur, la file différée d'un niveau fait au plus {@link LogicSettings#deferredWorkPerTick} unités de travail
 *       et {@link LogicSettings#deferredMillisPerTick} ms par tick (audit 6.C1) : le reste attend le tick suivant, à son rang ;
 *       elle sert une action directe par propriétaire, puis le reste à tour de rôle par propriétaire, et un propriétaire n'y
 *       prend pas plus de la moitié du travail tant que d'autres attendent (contre-revue). En solo, elle s'exécute en
 *       entier, dans l'ordre d'arrivée ;</li>
 *   <li>une exception dans une entrée différée l'abandonne seule, journalisée au plus une fois par minute (audit 6.B5) ;</li>
 *   <li>une action qui en appellerait une autre directement est bornée en profondeur ({@value #MAX_DEPTH}).</li>
 * </ul>
 * Les droits du joueur sur la source ({@link LogicPermissions}) sont vérifiés par l'appelant. Thread du serveur.
 */
public final class ActionService {
	/** Phase de début de tick du niveau, avant la phase par défaut (grilles statiques). */
	public static final Identifier LOGIC_PHASE = SpaceCraft.id("logic");
	/** Profondeur maximale d'appels imbriqués (une action immédiate qui en exécute une autre). */
	public static final int MAX_DEPTH = 4;
	/**
	 * Travail de la file différée en deçà duquel le garde-fou en temps ne coupe pas le lot (audit 6.C1) : un petit lot n'est
	 * jamais décalé d'un tick par une lenteur passagère (compilation à chaud), ce qui changerait l'heure exacte d'une minuterie.
	 */
	public static final int TIME_GUARD_MIN_WORK = 256;
	/**
	 * Refus consécutifs des droits après lesquels le parcours des membres sans poseur d'un groupe s'arrête (multijoueur,
	 * contre-revue de l'audit) : des blocs sans poseur collés dans le claim d'autrui n'usent pas le budget de visites, une
	 * question aux mods de protection par membre.
	 */
	public static final int NO_PLACER_REFUSALS = 64;

	public enum Result {
		/** Exécutée, avec effet. */
		OK,
		/** Placée dans la file (ou déjà en attente) : exécutée au tick suivant. */
		DEFERRED,
		/** Exécutée, sans effet (déjà dans l'état demandé). */
		NO_EFFECT,
		/** Cible introuvable dans la construction. */
		MISSING,
		/** Action non déclarée par la cible. */
		UNKNOWN_ACTION,
		/** Argument d'un autre type ou hors bornes. */
		BAD_ARG,
		/**
		 * Plafond d'actions ou de visites de la construction atteint pour ce tick (par propriétaire de l'auteur), ou quota de la
		 * file différée (construction, propriétaire de la source).
		 */
		THROTTLED,
		/** Refusée (hors serveur, profondeur, file pleine, droits, ou par la cible : {@link ActionGate}). */
		REFUSED;

		/** L'action a été prise en compte (exécutée ou différée). */
		public boolean accepted() {
			return this == OK || this == DEFERRED || this == NO_EFFECT;
		}
	}

	/**
	 * Entrée de la file : la source (bloc, suivi par ses relocalisations, ou grille seule), la cible par son identifiant
	 * stable, l'action et son argument, l'auteur (joueur par son UUID ; null : le bloc source). Rien n'est gardé par
	 * référence directe d'un tick à l'autre.
	 */
	private record Deferred(GridKey sourceGrid, @Nullable BlockLocator sourceBlock, ActionSlot slot, @Nullable UUID player) {
	}

	/** Groupe d'un quota de la file différée : construction et propriétaire de la source (relecture de l'audit, 2026-12-05). */
	private record QueueGroup(long construct, @Nullable UUID owner) {
	}

	private static final class LevelState {
		final DeferredQueue<Deferred> queue = new DeferredQueue<>(() -> LogicSettings.deferredQueueMax, () -> LogicSettings.deferredReservedForPlayers);
		final ActionBudget budget = new ActionBudget();
		/** Avertissement « file pleine » : une ligne par minute au plus, avec le nombre de refus tus (audit 6.M1). */
		final LogThrottle fullLog = new LogThrottle(LogThrottle.MINUTE);
	}

	/**
	 * Passage d'une action (une cible, tous les membres d'un groupe, ou un lot du terminal) : compteurs du couple (construction, propriétaire) et
	 * plafonds de visites, auteur direct ou non, règles du multijoueur, et l'arrêt demandé quand un budget, un quota ou la file
	 * sont épuisés (les membres suivants seraient refusés un par un).
	 */
	private static final class Pass {
		final ActionBudget.Usage usage;
		final boolean direct;
		final boolean multiplayer;
		final int visitLimit;
		final int ownerVisitLimit;
		boolean stop;
		/** Un refus a déjà été dit au joueur pendant ce passage : un groupe n'en dit qu'un. */
		boolean told;

		Pass(ActionBudget.Usage usage, boolean direct, boolean multiplayer) {
			this.usage = usage;
			this.direct = direct;
			this.multiplayer = multiplayer;
			this.visitLimit = visitLimit();
			this.ownerVisitLimit = ownerVisitLimit(multiplayer);
		}

		/** Une visite de plus (cible ou membre) ; faux, compté comme refus de budget, si les visites sont épuisées. */
		boolean tryVisit() {
			if (!usage.tryVisit(visitLimit, ownerVisitLimit)) {
				throttled++;
				return false;
			}
			visited++;
			return true;
		}
	}

	/** Parcours d'un groupe : un membre trouvé, et le meilleur résultat jusqu'ici. */
	private static final class GroupWalk {
		boolean found;
		@Nullable Result combined;

		void add(Result result) {
			combined = combine(combined, result);
		}

		/** Résultat d'un parcours interrompu (au moins un résultat noté). */
		Result stopped() {
			return combined == null ? Result.THROTTLED : combined;
		}

		Result finish() {
			if (!found) {
				return Result.MISSING;
			}
			return combined == null ? Result.UNKNOWN_ACTION : combined;
		}
	}

	private static final Map<ServerLevel, LevelState> LEVELS = new IdentityHashMap<>();
	/** Exceptions des actions (entrées différées, listes des blocs, paquets des joueurs) : une ligne par minute au plus (audit 6.B5). */
	private static final LogThrottle FAILURE_LOG = new LogThrottle(LogThrottle.MINUTE);
	private static int depth;
	/** Exécution de la file différée en cours ({@link #tickDeferred}) : ce qui s'y offre n'est jamais « direct ». */
	private static boolean draining;

	/** Compteurs (tests, débogage). */
	public static int executed;
	public static int deferredRuns;
	public static int throttled;
	/** Actions refusées faute de droit sur leur cible (revue finale, B1) ; un propriétaire sauté d'un coup compte une fois. */
	public static int denied;
	/** Visites depuis le démarrage : cibles résolues et membres de groupes parcourus (audit 6.C1 ; tests, mesures). */
	public static long visited;
	/** Entrées différées laissées au tick suivant par le budget de travail ou le garde-fou en temps (tests, mesures). */
	public static int carried;
	/**
	 * Refus dits précisément au joueur auteur par la cible ({@link ActionGate#tellRefusal}) depuis le démarrage : la barre d'outils le
	 * relève autour de {@link #perform} pour ne pas y ajouter son avertissement générique (revue finale, M-4).
	 */
	public static long refusalsTold;
	/** Exceptions arrêtées par une barrière (audit 6.B5 ; tests). */
	public static int failures;

	private ActionService() {
	}

	public static void initialize() {
		ServerTickEvents.START_LEVEL_TICK.addPhaseOrdering(LOGIC_PHASE, Event.DEFAULT_PHASE);
		ServerTickEvents.START_LEVEL_TICK.register(LOGIC_PHASE, ActionService::tickDeferred);
		ServerLevelEvents.UNLOAD.register((server, level) -> {
			LEVELS.remove(level);
			ClaimsMemo.forget(level);
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			LEVELS.clear();
			ClaimsMemo.clear();
			GridIndexes.clear();
		});
	}

	private static LevelState state(ServerLevel level) {
		return LEVELS.computeIfAbsent(level, key -> new LevelState());
	}

	/**
	 * Règles du multijoueur (relecture de l'audit, 2026-12-05) : les limites par propriétaire ou fondées sur le temps ne jouent
	 * que sur un serveur qui exige un propriétaire ({@link GridAgent#ownerRequired}) ; une partie solo garde son comportement.
	 */
	static boolean multiplayer(ServerLevel level) {
		return GridAgent.ownerRequired(level.getServer());
	}

	/**
	 * Exécute (ou diffère) l'action de l'emplacement dans la construction de {@code source}. Pour un bloc automatique,
	 * {@code agent} est un {@link Agent.BlockAgent} dont le bloc est dans {@code source}.
	 */
	public static Result perform(GridContext source, Agent agent, ActionSlot slot) {
		return performEach(source, agent, List.of(slot)).getFirst();
	}

	/**
	 * Exécute une liste entière (emplacements vides ignorés) ; renvoie le nombre d'actions prises en compte. La construction
	 * est résolue de nouveau avant un emplacement si le précédent a exécuté une action (elle peut l'avoir changée : détacher une
	 * tête) ; sinon elle n'a pas pu changer et sert telle quelle. La liste s'arrête dès que les visites de la construction (ou
	 * du propriétaire) sont épuisées pour ce tick (audit 6.C1).
	 */
	public static int performAll(GridContext source, Agent agent, ActionList list) {
		if (!(source.level() instanceof ServerLevel level)) {
			return 0;
		}
		TargetRights rights = null;
		Construct construct = null;
		ActionBudget.Usage usage = null;
		GridKey grid = null;
		BlockLocator block = null;
		int ownerVisitLimit = ownerVisitLimit(multiplayer(level));
		int executedAtResolve = 0;
		int accepted = 0;
		for (int i = 0; i < ActionList.SIZE; i++) {
			ActionSlot slot = list.get(i).orElse(null);
			if (slot == null) {
				continue;
			}
			if (usage != null && !usage.canVisit(visitLimit(), ownerVisitLimit)) {
				// Budget épuisé ce tick : chaque emplacement suivant serait refusé un par un.
				throttled++;
				break;
			}
			if (rights == null) {
				rights = new TargetRights(agent, level);
			}
			if (construct == null || executed != executedAtResolve) {
				construct = ConstructResolver.resolve(source);
				usage = usage(level, construct, rights);
				grid = sourceGrid(source, agent);
				block = sourceBlock(agent);
				executedAtResolve = executed;
			}
			if (execute(level, construct, grid, block, rights, slot, false).accepted()) {
				accepted++;
			}
		}
		return accepted;
	}

	/**
	 * Exécute des emplacements dans l'ordre pour un même auteur, la construction de la source résolue une seule fois (lot 6 :
	 * actions d'un lancement de programme) ; mêmes règles que {@link #perform}, un résultat par emplacement.
	 */
	public static List<Result> performEach(GridContext source, Agent agent, List<ActionSlot> slots) {
		if (!(source.level() instanceof ServerLevel level)) {
			List<Result> results = new ArrayList<>(slots.size());
			slots.forEach(slot -> results.add(Result.REFUSED));
			return results;
		}
		return performEach(source, new TargetRights(agent, level), slots);
	}

	/**
	 * Comme {@link #performEach(GridContext, Agent, List)}, avec les droits {@code rights} déjà ouverts pour cet auteur (un
	 * programme garde ceux de son lancement). Une fois les visites épuisées pour ce tick, les emplacements restants sont
	 * {@link Result#THROTTLED} sans être résolus (audit 6.C1).
	 */
	public static List<Result> performEach(GridContext source, TargetRights rights, List<ActionSlot> slots) {
		List<Result> results = new ArrayList<>(slots.size());
		ServerLevel level = rights.level();
		if (source.level() != level) {
			slots.forEach(slot -> results.add(Result.REFUSED));
			return results;
		}
		Agent agent = rights.agent();
		Construct construct = ConstructResolver.resolve(source);
		GridKey grid = sourceGrid(source, agent);
		BlockLocator block = sourceBlock(agent);
		ActionBudget.Usage usage = usage(level, construct, rights);
		int ownerVisitLimit = ownerVisitLimit(multiplayer(level));
		for (ActionSlot slot : slots) {
			if (!usage.canVisit(visitLimit(), ownerVisitLimit)) {
				throttled++;
				results.add(Result.THROTTLED);
				continue;
			}
			results.add(execute(level, construct, grid, block, rights, slot, false));
		}
		return results;
	}

	/**
	 * La même action sans argument sur des blocs désignés un par un (lot du terminal de grille), aux règles d'une action de groupe :
	 * construction résolue une fois, une visite par bloc, et un seul passage, qui s'arrête au premier budget, quota ou file épuisé (les blocs
	 * suivants sont {@link Result#THROTTLED}, sans être résolus) et ne dit qu'un refus au joueur. Une exception n'abandonne que son bloc
	 * (audit 6.B5). Un résultat par bloc, dans l'ordre.
	 */
	public static List<Result> performBlocks(GridContext source, TargetRights rights, List<Long> blockIds, String actionId) {
		ServerLevel level = rights.level();
		if (blockIds.isEmpty() || source.level() != level) {
			return Collections.nCopies(blockIds.size(), Result.REFUSED);
		}
		Agent agent = rights.agent();
		Construct construct = ConstructResolver.resolve(source);
		GridKey grid = sourceGrid(source, agent);
		BlockLocator block = sourceBlock(agent);
		Pass pass = new Pass(usage(level, construct, rights), direct(agent), multiplayer(level));
		List<Result> results = new ArrayList<>(blockIds.size());
		for (long blockId : blockIds) {
			Result result = Result.THROTTLED;
			if (!pass.stop) {
				try {
					result = execute(level, construct, grid, block, rights, new ActionSlot(new ActionTarget.BlockRef(blockId), actionId), pass, false);
				} catch (RuntimeException e) {
					failure(level, "lot du terminal, action " + actionId, e);
					result = Result.REFUSED;
				}
			}
			results.add(result);
		}
		return results;
	}

	/**
	 * Début du tick du niveau : exécute les actions différées aux ticks précédents. En solo, toutes, dans l'ordre d'arrivée
	 * (comme avant l'audit). En multijoueur, tant que le travail du tick ({@link LogicSettings#deferredWorkPerTick} : une
	 * unité par entrée et par visite) et sa durée ({@link LogicSettings#deferredMillisPerTick}, au-delà de
	 * {@value #TIME_GUARD_MIN_WORK} unités de travail) le permettent, une entrée au moins ; le reste attend le tick suivant, à
	 * son rang, toujours compté dans la file et ses quotas (audit 6.C1). Ordre multijoueur : une action directe par
	 * propriétaire, puis à tour de rôle par propriétaire ; un propriétaire qui a déjà pris la moitié du travail du tick laisse
	 * ses entrées suivantes au tick d'après tant que d'autres propriétaires attendent (contre-revue : un joueur aux boutons
	 * appuyés à chaque tick n'affame pas les automatismes des autres). Chaque entrée est isolée : une exception l'abandonne
	 * seule (audit 6.B5).
	 */
	public static void tickDeferred(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		if (state == null || state.queue.size() == 0) {
			return;
		}
		boolean multiplayer = multiplayer(level);
		state.queue.beginBatch(multiplayer);
		long deadline = multiplayer && LogicSettings.deferredMillisPerTick > 0.0
			? System.nanoTime() + (long) (LogicSettings.deferredMillisPerTick * 1.0e6) : Long.MAX_VALUE;
		long budget = multiplayer ? Math.max(1, LogicSettings.deferredWorkPerTick) : Long.MAX_VALUE;
		long ownerShare = Math.max(1L, budget / 2);
		Object2LongOpenHashMap<Object> ownerWork = multiplayer ? new Object2LongOpenHashMap<>() : null;
		long visitsBefore = visited;
		int done = 0;
		draining = true;
		try {
			while (state.queue.remaining() > 0) {
				long work = done + visited - visitsBefore;
				if (done > 0 && (work >= budget || work >= TIME_GUARD_MIN_WORK && System.nanoTime() > deadline)) {
					carried += state.queue.remaining();
					break;
				}
				Object owner = state.queue.nextOwner();
				if (ownerWork != null && owner != null && ownerWork.getLong(owner) >= ownerShare && state.queue.othersRemaining(owner) > 0) {
					// Sa part du tick est prise et d'autres attendent : cette entrée passe au tick suivant, à son rang.
					state.queue.skip();
					carried++;
					continue;
				}
				long entryVisits = visited;
				Deferred entry = state.queue.next();
				done++;
				try {
					runDeferred(level, entry);
				} catch (RuntimeException e) {
					failure(level, "entrée différée " + entry.slot().actionId(), e);
				}
				if (ownerWork != null && owner != null) {
					ownerWork.addTo(owner, 1 + visited - entryVisits);
				}
			}
		} finally {
			draining = false;
		}
	}

	private static void runDeferred(ServerLevel level, Deferred entry) {
		GridContext source = null;
		Agent agent;
		if (entry.player() != null) {
			// Joueur retrouvé par son UUID : déconnecté entre-temps, son action n'a plus lieu.
			ServerPlayer player = level.getServer().getPlayerList().getPlayer(entry.player());
			if (player == null || player.hasDisconnected()) {
				return;
			}
			agent = new Agent.PlayerAgent(player);
		} else {
			// Bloc source retrouvé (relocalisations suivies) : retiré entre-temps, son action n'a plus lieu.
			BlockLocator.Found found = entry.sourceBlock() == null ? null : entry.sourceBlock().resolve(level);
			if (found == null) {
				return;
			}
			source = found.context();
			agent = new Agent.BlockAgent(found.blockEntity());
		}
		if (source == null) {
			source = entry.sourceGrid().resolve(level);
		}
		if (source == null) {
			return;
		}
		deferredRuns++;
		Construct construct = ConstructResolver.resolve(source);
		execute(level, construct, entry.sourceGrid(), entry.sourceBlock(), new TargetRights(agent, level), entry.slot(), true);
	}

	/**
	 * Barrière d'exception (audit 6.B5) : une exception d'une action, d'une liste, d'une entrée différée ou d'une action d'un
	 * joueur est arrêtée ici et journalisée au plus une fois par minute (avec le nombre d'exceptions tues), jamais propagée au
	 * tick du serveur ni au paquet du joueur.
	 */
	public static void failure(@Nullable ServerLevel level, String what, RuntimeException e) {
		failures++;
		long now = level != null ? level.getServer().getTickCount() : 0L;
		if (FAILURE_LOG.shouldLog(now)) {
			int more = FAILURE_LOG.takeSuppressed();
			SpaceCraft.LOGGER.error("Exception dans la logique ({}){} : action abandonnée", what,
				more > 0 ? ", " + more + " autres depuis le message précédent" : "", e);
		}
	}

	private static int visitLimit() {
		return Math.max(1, LogicSettings.visitsPerConstructPerTick);
	}

	/** Visites d'un propriétaire par tick dans le niveau : en multijoueur seulement. */
	private static int ownerVisitLimit(boolean multiplayer) {
		return multiplayer ? Math.max(1, LogicSettings.visitsPerOwnerPerTick) : Integer.MAX_VALUE;
	}

	private static int actionLimit() {
		return Math.max(0, LogicSettings.actionsPerConstructPerTick);
	}

	/** Compteurs de la construction pour le propriétaire de l'auteur, ce tick (audit 2.B4). */
	private static ActionBudget.Usage usage(ServerLevel level, Construct construct, TargetRights rights) {
		return state(level).budget.usage(construct.budgetKey(), rights.author(), level.getGameTime());
	}

	/** Oublie les actions différées qui attendent sur ce bloc (paquet d'un joueur : jamais pendant {@link #tickDeferred}). */
	public static void cancelDeferred(ServerLevel level, SEBlockEntity target) {
		LevelState state = LEVELS.get(level);
		if (state != null) {
			state.queue.cancel(target);
		}
	}

	/** Entrées en attente dans la file différée du niveau, reportées comprises (tests). */
	public static int queued(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0 : state.queue.size();
	}

	/**
	 * L'auteur déclenche-t-il lui-même cette action (audit 6.M1) ? Un vrai joueur (terminal, écran, barre d'outils, bouton ;
	 * jamais un faux joueur), ou un panneau qu'un joueur actionne avec les droits de son propriétaire (bouton « utilisable par
	 * tous », barre d'outils d'un poste) ; jamais une action offerte pendant l'exécution d'une autre ou depuis la file différée.
	 * Une commande à distance (REMOTE_CONTROL_DESIGN, lot 5) n'est un panneau actionné par un joueur que pendant une session
	 * distante prise depuis elle : sans pilote distant (pilote automatique, drone seul), elle agit comme un bloc automatique.
	 */
	private static boolean direct(Agent agent) {
		if (depth > 0 || draining) {
			return false;
		}
		return switch (agent) {
			case Agent.PlayerAgent player -> !(player.player() instanceof FakePlayer);
			case Agent.BlockAgent block -> block.source() instanceof ButtonPanelBlockEntity
				|| (block.source() instanceof RemoteControlBlockEntity remote ? remotelyPiloted(remote) : block.source() instanceof CockpitBlockEntity);
		};
	}

	/** Un pilote distant tient-il les commandes du vaisseau de cette commande à distance, depuis elle ? */
	private static boolean remotelyPiloted(RemoteControlBlockEntity remote) {
		ShipEntity ship = remote.ship();
		return ship != null && ship.seats().remoteId() != -1 && remote.gridPos().equals(ship.seats().remotePos());
	}

	/** {@link #direct} hors de toute exécution (public pour les GameTests). */
	public static boolean isDirect(Agent agent) {
		return direct(agent);
	}

	private static Result execute(ServerLevel level, Construct construct, GridKey sourceGrid, @Nullable BlockLocator sourceBlock,
			TargetRights rights, ActionSlot slot, boolean fromQueue) {
		return execute(level, construct, sourceGrid, sourceBlock, rights, slot,
			new Pass(usage(level, construct, rights), direct(rights.agent()), multiplayer(level)), fromQueue);
	}

	private static Result execute(ServerLevel level, Construct construct, GridKey sourceGrid, @Nullable BlockLocator sourceBlock,
			TargetRights rights, ActionSlot slot, Pass pass, boolean fromQueue) {
		if (depth >= MAX_DEPTH) {
			return Result.REFUSED;
		}
		if (!pass.tryVisit()) {
			pass.stop = true;
			return Result.THROTTLED;
		}
		return switch (slot.target()) {
			case ActionTarget.GridRef grid -> {
				ActionDef def = GridActions.find(slot.actionId());
				if (def == null) {
					yield Result.UNKNOWN_ACTION;
				}
				if (!def.arg().accepts(slot.arg())) {
					yield Result.BAD_ARG;
				}
				yield dispatch(level, construct, construct.root().context(), null, def, slot, sourceGrid, sourceBlock, rights, pass, fromQueue);
			}
			case ActionTarget.BlockRef block -> {
				Construct.Located located = construct.find(block.blockId());
				if (located == null) {
					yield Result.MISSING;
				}
				ActionDef def = BlockActions.find(located.blockEntity().getType(), slot.actionId());
				if (def == null) {
					yield Result.UNKNOWN_ACTION;
				}
				if (!def.arg().accepts(slot.arg())) {
					yield Result.BAD_ARG;
				}
				yield dispatch(level, construct, located.context(), located.blockEntity(), def, slot, sourceGrid, sourceBlock, rights, pass, fromQueue);
			}
			case ActionTarget.GroupRef group -> group(level, construct, group.name(), slot, sourceGrid, sourceBlock, rights, pass, fromQueue);
		};
	}

	/**
	 * Action de groupe (audit 6.C1) : chaque membre parcouru coûte une visite, exécuté, ignoré (type sans l'action) ou refusé
	 * (droits) ; le parcours s'arrête dès que les visites sont épuisées, ou au premier refus de budget, de quota ou de file pleine
	 * (les membres suivants seraient refusés un par un). En multijoueur, les membres sont lus par propriétaire : ceux d'un
	 * propriétaire que l'auteur ne peut pas commander sont sautés d'un coup, pour une seule visite (relecture de l'audit : les
	 * blocs qu'un autre ajoute au groupe ne coûtent rien à son auteur). Les membres sont lus dans les index, sans liste
	 * intermédiaire ni emplacement construit par membre.
	 */
	private static Result group(ServerLevel level, Construct construct, String name, ActionSlot slot, GridKey sourceGrid,
			@Nullable BlockLocator sourceBlock, TargetRights rights, Pass pass, boolean fromQueue) {
		GroupWalk walk = new GroupWalk();
		for (Construct.Member member : construct.members()) {
			if (!pass.multiplayer) {
				if (!walkMembers(level, construct, member, member.index().group(name), slot, sourceGrid, sourceBlock, rights, pass, fromQueue, walk,
						Integer.MAX_VALUE)) {
					return walk.stopped();
				}
				continue;
			}
			for (BlockIndex.Owned<SEBlockEntity> owned : member.index().groupByOwner(name)) {
				List<SEBlockEntity> blocks = owned.members();
				if (!rights.mayOwn(member.context(), owned.owner() instanceof UUID owner ? owner : null, blocks.getFirst())) {
					if (!pass.tryVisit()) {
						walk.add(Result.THROTTLED);
						return walk.stopped();
					}
					walk.found = true;
					walk.add(Result.REFUSED);
					denied++;
					continue;
				}
				int refusals = owned.owner() == null ? NO_PLACER_REFUSALS : Integer.MAX_VALUE;
				if (!walkMembers(level, construct, member, blocks, slot, sourceGrid, sourceBlock, rights, pass, fromQueue, walk, refusals)) {
					return walk.stopped();
				}
			}
		}
		return walk.finish();
	}

	/**
	 * Membres {@code blocks} d'un groupe, un par un ; faux si le parcours doit s'arrêter (budget, quota, file pleine). Après
	 * {@code refusalLimit} refus consécutifs des droits, le reste de ces membres est laissé (le parcours continue ailleurs).
	 */
	private static boolean walkMembers(ServerLevel level, Construct construct, Construct.Member member, List<SEBlockEntity> blocks, ActionSlot slot,
			GridKey sourceGrid, @Nullable BlockLocator sourceBlock, TargetRights rights, Pass pass, boolean fromQueue, GroupWalk walk,
			int refusalLimit) {
		int refusals = 0;
		for (SEBlockEntity blockEntity : blocks) {
			if (!pass.tryVisit()) {
				walk.add(Result.THROTTLED);
				return false;
			}
			if (blockEntity.isRemoved()) {
				continue;
			}
			walk.found = true;
			ActionDef def = BlockActions.find(blockEntity.getType(), slot.actionId());
			if (def == null) {
				continue;
			}
			int deniedBefore = denied;
			walk.add(def.arg().accepts(slot.arg())
				? dispatch(level, construct, member.context(), blockEntity, def, slot, sourceGrid, sourceBlock, rights, pass, fromQueue)
				: Result.BAD_ARG);
			if (pass.stop) {
				return false;
			}
			refusals = denied != deniedBefore ? refusals + 1 : 0;
			if (refusals >= refusalLimit) {
				return true;
			}
		}
		return true;
	}

	/** Résultat d'un groupe : le meilleur des résultats de ses membres (exécutée, différée, sans effet, puis échecs). */
	private static Result combine(@Nullable Result a, Result b) {
		if (a == null) {
			return b;
		}
		return b.ordinal() < a.ordinal() ? b : a;
	}

	private static Result dispatch(ServerLevel level, Construct construct, GridContext context, @Nullable SEBlockEntity target, ActionDef def,
			ActionSlot slot, GridKey sourceGrid, @Nullable BlockLocator sourceBlock, TargetRights rights, Pass pass, boolean fromQueue) {
		if (target != null ? !rights.allows(context, target) : !rights.allowsGrid(context)) {
			// Revue finale (B1) : la cible doit être commandable par l'auteur, sur sa grille comme sur une grille reliée ; être
			// collé à la base d'un autre ou amarré à son vaisseau ne donne aucun pouvoir sur ses blocs. Vérifié à l'offre et à
			// chaque exécution (une protection ou un propriétaire peut changer entre-temps).
			denied++;
			return Result.REFUSED;
		}
		LevelState state = state(level);
		Agent agent = rights.agent();
		if (def.deferred() && !fromQueue) {
			Object key = target != null ? target : context.grid();
			// Un emplacement par cible différée seulement (un groupe en garde un pour chaque membre mis en file).
			ActionSlot single = target == null || slot.target() instanceof ActionTarget.BlockRef ref && ref.blockId() == target.blockId() ? slot
				: slot.withTarget(new ActionTarget.BlockRef(target.blockId()));
			UUID player = agent instanceof Agent.PlayerAgent playerAgent ? playerAgent.player().getUUID() : null;
			UUID author = rights.author();
			// Solo : ni quota par propriétaire ni part réservée (toute entrée y a accès), comme avant l'audit.
			DeferredQueue.Quota quota = new DeferredQueue.Quota(new QueueGroup(construct.budgetKey(), author), Math.max(1, LogicSettings.deferredPerConstruct),
				author, pass.multiplayer ? Math.max(1, LogicSettings.deferredPerOwner) : Integer.MAX_VALUE, pass.direct || !pass.multiplayer);
			return switch (state.queue.offer(key, quota, new Deferred(sourceGrid, sourceBlock, single, player))) {
				case ACCEPTED, DUPLICATE -> Result.DEFERRED;
				case QUOTA, OWNER_QUOTA -> {
					throttled++;
					pass.stop = true;
					yield Result.THROTTLED;
				}
				case FULL -> {
					pass.stop = true;
					if (state.fullLog.shouldLog(level.getServer().getTickCount())) {
						int more = state.fullLog.takeSuppressed();
						SpaceCraft.LOGGER.warn("File d'actions différées pleine en {} ({} entrées) : actions refusées{}", level.dimension().identifier(),
							LogicSettings.deferredQueueMax, more > 0 ? " (" + more + " refus depuis le message précédent)" : "");
					}
					yield Result.REFUSED;
				}
			};
		}
		if (target instanceof ActionGate gate && gate.refuses(def.id(), agent, slot.arg())) {
			// Refusée par la cible (règle du serveur, état : armes désactivées sur ce serveur) ; rien n'est compté ni exécuté. Un joueur
			// auteur apprend pourquoi quand la cible sait le dire (revue finale, M-4), une fois par passage.
			if (!pass.told && agent instanceof Agent.PlayerAgent player && gate.tellRefusal(def.id(), player.player(), slot.arg())) {
				pass.told = true;
				refusalsTold++;
			}
			return Result.REFUSED;
		}
		if (!pass.usage.tryAction(actionLimit())) {
			throttled++;
			pass.stop = true;
			return Result.THROTTLED;
		}
		depth++;
		try {
			executed++;
			return def.exec().execute(new ActionCall(context, target, slot.arg(), agent)) ? Result.OK : Result.NO_EFFECT;
		} finally {
			depth--;
		}
	}

	/** Grille de la source, ancrée au bloc de l'auteur s'il en a un, sinon au premier bloc de la grille. */
	private static GridKey sourceGrid(GridContext source, Agent agent) {
		BlockPos anchor = agent instanceof Agent.BlockAgent block ? block.source().gridPos() : BlockPos.ZERO;
		if (!(agent instanceof Agent.BlockAgent) && !source.isShip()) {
			for (SEBlockEntity blockEntity : source.grid().blockEntities()) {
				anchor = blockEntity.gridPos();
				break;
			}
		}
		return GridKey.of(source, anchor);
	}

	private static @Nullable BlockLocator sourceBlock(Agent agent) {
		return agent instanceof Agent.BlockAgent block ? BlockLocator.of(block.source()) : null;
	}
}
