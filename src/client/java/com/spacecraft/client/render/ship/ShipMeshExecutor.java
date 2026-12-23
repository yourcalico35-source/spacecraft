package com.spacecraft.client.render.ship;

import com.spacecraft.SpaceCraft;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/**
 * Fils de maillage des vaisseaux (P8 lot F1, P8_DESIGN §9.2) : {@code clamp(cœurs / 4, 1, 2)} fils démons de priorité
 * réduite, créés à la première tâche et fermés à l'arrêt du client ({@code ClientLifecycleEvents.CLIENT_STOPPING}). Ils ne
 * lisent que des instantanés ({@link SectionSnapshot}) et écrivent des maillages neufs, installés par le thread de rendu.
 */
public final class ShipMeshExecutor {
	private static final int THREADS = Math.clamp(Runtime.getRuntime().availableProcessors() / 4, 1, 2);
	private static @Nullable ExecutorService executor;
	private static boolean shutdown;

	private ShipMeshExecutor() {
	}

	/** Nombre de fils de maillage. */
	public static int threads() {
		return THREADS;
	}

	/**
	 * Lance une tâche (thread de rendu). Faux si les fils sont arrêtés (client en cours d'arrêt). Public depuis P9 lot 5 : les
	 * hologrammes des projecteurs sont maillés sur les mêmes fils.
	 */
	public static synchronized boolean execute(Runnable task) {
		if (shutdown) {
			return false;
		}
		if (executor == null) {
			AtomicInteger counter = new AtomicInteger();
			executor = new ThreadPoolExecutor(THREADS, THREADS, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), runnable -> {
				Thread thread = new Thread(runnable, "SpaceCraft ship mesher #" + counter.incrementAndGet());
				thread.setDaemon(true);
				thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
				thread.setUncaughtExceptionHandler((t, e) -> SpaceCraft.LOGGER.error("Fil de maillage {} arrêté", t.getName(), e));
				return thread;
			});
		}
		try {
			executor.execute(task);
			return true;
		} catch (RejectedExecutionException e) {
			return false;
		}
	}

	/** Arrêt du client : tâches en attente abandonnées, fils interrompus. */
	public static synchronized void shutdown() {
		shutdown = true;
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
	}
}
