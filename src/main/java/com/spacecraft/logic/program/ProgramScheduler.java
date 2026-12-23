package com.spacecraft.logic.program;

import com.spacecraft.SpaceCraft;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * Ordonnanceur des programmes (P9_DESIGN §10.2) : une file par propriétaire (propriétaire effectif du bloc programmable,
 * {@code GridOwners}), servies à tour de rôle en fin de tick serveur ({@code END_SERVER_TICK}, après tous les niveaux) : un
 * lancement par propriétaire et par tour, dans l'ordre d'arrivée de chaque file. Un lancement ne démarre que si le budget
 * du tick ({@link ProgramSettings#globalStepsPerTick}) n'est pas épuisé : le coût d'un tick est donc au plus le budget plus
 * un lancement ({@link ProgramSettings#stepsPerRun} instructions, plus le travail de ses actions, compté depuis l'audit 6.H1
 * du 2026-12-05 et borné par {@code LogicSettings.visitsPerConstructPerTick}). Les propriétaires non servis restent en tête du tour suivant (aucune
 * famine) ; un bloc qui a encore des lancements en attente repasse en queue de sa file.
 *
 * <p>Équité (revue finale de P9, I2) : un propriétaire ne prend pas plus de sa part du budget d'un tick
 * ({@code max(budget / propriétaires en attente, stepsPerRun)}) tant que d'autres attendent (servis, ils laissent le reste
 * du budget à ceux qui restent) ; sa file est bornée
 * ({@link ProgramSettings#queuePerOwner}), la file entière aussi ({@link ProgramSettings#queueMax}) : un seul joueur ne peut
 * ni remplir la file, ni bloquer les lancements des autres. Chaque lancement coûte au moins
 * {@link ProgramSettings#minRunCost} plus le nombre de grilles de sa construction ({@link ProgrammableBlockEntity}), même
 * s'il n'exécute presque rien : des milliers de programmes vides ne passent pas pour gratuits.
 *
 * <p>Garde-fou temps réel ({@link ProgramSettings#tickMillisBudget}) : au-delà de cette durée dans le tick, aucun nouveau
 * lancement ne démarre (un au moins par tick) ; les autres attendent, dans l'ordre. Il ne joue qu'en cas anormal (code pas
 * encore compilé par la JVM au démarrage, monde très lent) : le budget d'instructions reste la règle. Thread du serveur.
 */
public final class ProgramScheduler {
	/** Clé des blocs sans propriétaire (ils partagent une seule file). */
	static final UUID NO_OWNER = new UUID(0L, 0L);

	private static final Map<UUID, ArrayDeque<ProgrammableBlockEntity>> QUEUES = new HashMap<>();
	/** Propriétaires qui ont des lancements en attente, dans l'ordre du tour (chacun une fois). */
	private static final ArrayDeque<UUID> TURNS = new ArrayDeque<>();
	private static int size;
	private static boolean fullLogged;
	/** Instructions consommées au dernier tick, lancements faits au dernier tick (tests, mesures). */
	public static int lastTickSteps;
	public static int lastTickRuns;
	/** Pire coût d'un tick depuis le démarrage (tests). */
	public static int maxTickSteps;
	/** Durée du dernier tick qui a lancé des programmes, et la pire (nanosecondes ; mesures). */
	public static long lastTickNanos;
	public static long maxTickNanos;
	/** Ticks interrompus par le garde-fou temps réel (tests, mesures). */
	public static int timeLimited;
	/** Demandes refusées par le quota d'un propriétaire (tests, mesures). */
	public static int ownerRefused;

	private ProgramScheduler() {
	}

	static void initialize() {
		ServerTickEvents.END_SERVER_TICK.register(ProgramScheduler::tick);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> clear());
	}

	/** Met le bloc dans la file de son propriétaire s'il n'y est pas ; faux si cette file ou la file entière est pleine. */
	static boolean enqueue(ProgrammableBlockEntity program) {
		if (program.queued) {
			return true;
		}
		UUID owner = program.schedulerOwner();
		ArrayDeque<ProgrammableBlockEntity> queue = QUEUES.get(owner);
		if (queue != null && queue.size() >= Math.max(1, ProgramSettings.queuePerOwner)) {
			ownerRefused++;
			return false;
		}
		if (size >= Math.max(1, ProgramSettings.queueMax)) {
			if (!fullLogged) {
				fullLogged = true;
				SpaceCraft.LOGGER.warn("File des programmes pleine ({} blocs) : lancements refusés", ProgramSettings.queueMax);
			}
			return false;
		}
		if (queue == null) {
			queue = new ArrayDeque<>();
			QUEUES.put(owner, queue);
			TURNS.addLast(owner);
		}
		program.queued = true;
		queue.addLast(program);
		size++;
		return true;
	}

	/** Blocs en attente (tests). */
	public static int queued() {
		return size;
	}

	/** Blocs en attente du propriétaire {@code owner} (null : sans propriétaire ; tests). */
	public static int queuedFor(@org.jspecify.annotations.Nullable UUID owner) {
		ArrayDeque<ProgrammableBlockEntity> queue = QUEUES.get(owner == null ? NO_OWNER : owner);
		return queue == null ? 0 : queue.size();
	}

	/** Premier bloc en attente du propriétaire, retiré de sa file (le propriétaire sort du tour si elle se vide). */
	private static ProgrammableBlockEntity poll(UUID owner) {
		ArrayDeque<ProgrammableBlockEntity> queue = QUEUES.get(owner);
		ProgrammableBlockEntity program = queue.pollFirst();
		size--;
		if (queue.isEmpty()) {
			QUEUES.remove(owner);
		} else {
			TURNS.addLast(owner);
		}
		program.queued = false;
		return program;
	}

	/** Fin de tick serveur : lancements dans le budget, à tour de rôle par propriétaire. */
	public static void tick(MinecraftServer server) {
		int budget = Math.max(1, ProgramSettings.globalStepsPerTick);
		int used = 0;
		int runs = 0;
		int count = size;
		if (count == 0) {
			lastTickSteps = 0;
			lastTickRuns = 0;
			return;
		}
		long start = System.nanoTime();
		long deadline = ProgramSettings.tickMillisBudget > 0.0 ? start + (long) (ProgramSettings.tickMillisBudget * 1.0e6) : Long.MAX_VALUE;
		int share = Math.max(Math.max(1, ProgramSettings.stepsPerRun), budget / Math.max(1, TURNS.size()));
		Map<UUID, Integer> usedBy = new HashMap<>();
		int skipped = 0;
		int processed = 0;
		while (processed < count && used < budget && !TURNS.isEmpty()) {
			if (runs > 0 && System.nanoTime() > deadline) {
				timeLimited++;
				break;
			}
			UUID owner = TURNS.pollFirst();
			if (usedBy.getOrDefault(owner, 0) >= share) {
				// Part du tick épuisée : le propriétaire repasse en fin de tour. Tous dans ce cas (les autres sont servis ou
				// absents) : le reste du budget du tick n'est plus partagé.
				TURNS.addLast(owner);
				if (++skipped >= TURNS.size()) {
					share = Integer.MAX_VALUE;
				}
				continue;
			}
			skipped = 0;
			processed++;
			ProgrammableBlockEntity program = poll(owner);
			if (program.isRemoved() || !(program.getLevel() instanceof ServerLevel level)) {
				program.dropPending();
				continue;
			}
			if (!level.tickRateManager().runsNormally()) {
				// Niveau gelé (commande /tick freeze) : le lancement attend.
				enqueue(program);
				continue;
			}
			int cost = program.runPending();
			used += cost;
			usedBy.merge(owner, cost, Integer::sum);
			runs++;
			if (program.hasPending()) {
				enqueue(program);
			}
		}
		fullLogged = fullLogged && size >= ProgramSettings.queueMax;
		lastTickSteps = used;
		lastTickRuns = runs;
		maxTickSteps = Math.max(maxTickSteps, used);
		lastTickNanos = System.nanoTime() - start;
		maxTickNanos = Math.max(maxTickNanos, lastTickNanos);
	}

	/** Oublie la file (arrêt du serveur, tests). */
	public static void clear() {
		for (ArrayDeque<ProgrammableBlockEntity> queue : QUEUES.values()) {
			for (ProgrammableBlockEntity program : queue) {
				program.queued = false;
			}
		}
		QUEUES.clear();
		TURNS.clear();
		size = 0;
		fullLogged = false;
		lastTickSteps = 0;
		lastTickRuns = 0;
		maxTickSteps = 0;
		lastTickNanos = 0L;
		maxTickNanos = 0L;
		timeLimited = 0;
		ownerRefused = 0;
	}
}
