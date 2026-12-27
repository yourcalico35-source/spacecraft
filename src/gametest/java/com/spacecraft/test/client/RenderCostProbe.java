package com.spacecraft.test.client;

import com.mojang.blaze3d.systems.GpuQueryPool;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.jspecify.annotations.Nullable;

/**
 * Deux mesures que {@link FrameProbe} n'a pas, pour {@link ModelWeightClientGameTest} ; sans effet tant qu'elles ne sont pas armées.
 * <ul>
 *   <li><b>Carte graphique</b> : temps entre deux horodatages posés au début et à la fin de {@code GameRenderer#render}, comme la jauge
 *       « GPU » de l'écran F3. Quand le processeur est le plus lent des deux, la carte l'attend et ce temps suit le sien : seule sa hausse
 *       d'une scène à l'autre compte.</li>
 *   <li><b>Maillage d'une section de chunk</b> en vanilla ({@code SectionCompiler#compile}, sur les fils de fond) : durée de chaque passage,
 *       par section. Sodium maille autrement et n'y passe pas.</li>
 * </ul>
 */
public final class RenderCostProbe {
	/** Images dont les horodatages peuvent attendre leur valeur. */
	private static final int SLOTS = 8;
	private static final boolean[] PENDING = new boolean[SLOTS];
	private static final LongArrayList GPU = new LongArrayList();
	private static final ConcurrentMap<Long, LongArrayList> SECTIONS = new ConcurrentHashMap<>();
	private static @Nullable GpuQueryPool pool;
	private static int slot = -1;
	private static boolean gpuArmed;
	private static volatile boolean sectionsArmed;

	private RenderCostProbe() {
	}

	/** Début du rendu d'une image (thread de rendu). */
	public static void renderBegin() {
		if (!gpuArmed) {
			return;
		}
		if (pool == null) {
			pool = RenderSystem.getDevice().createTimestampQueryPool(2 * SLOTS);
		}
		collect();
		slot = -1;
		for (int i = 0; i < SLOTS && slot < 0; i++) {
			slot = PENDING[i] ? -1 : i;
		}
		if (slot >= 0) {
			RenderSystem.getDevice().createCommandEncoder().writeTimestamp(pool, 2 * slot);
		}
	}

	/** Fin du rendu d'une image. */
	public static void renderEnd() {
		if (gpuArmed && slot >= 0 && pool != null) {
			RenderSystem.getDevice().createCommandEncoder().writeTimestamp(pool, 2 * slot + 1);
			PENDING[slot] = true;
			slot = -1;
		}
	}

	private static void collect() {
		for (int i = 0; i < SLOTS; i++) {
			if (PENDING[i]) {
				OptionalLong[] values = pool.getValues(2 * i, 2);
				if (values[0].isPresent() && values[1].isPresent()) {
					GPU.add((long) ((values[1].getAsLong() - values[0].getAsLong()) * (double) RenderSystem.getDevice().getDeviceInfo().timestampPeriod()));
					PENDING[i] = false;
				}
			}
		}
	}

	static void armGpu() {
		GPU.clear();
		slot = -1;
		gpuArmed = true;
	}

	/** Médiane (ms) des images relevées depuis {@link #armGpu}, NaN si aucune. */
	static double disarmGpu() {
		gpuArmed = false;
		slot = -1;
		return medianMillis(GPU.toLongArray());
	}

	static void armSections() {
		SECTIONS.clear();
		sectionsArmed = true;
	}

	/** Un passage de maillage de la section {@code key} (fil de fond). */
	public static void section(long key, long nanos) {
		if (sectionsArmed) {
			LongArrayList times = SECTIONS.computeIfAbsent(key, k -> new LongArrayList());
			synchronized (times) {
				times.add(nanos);
			}
		}
	}

	/** Passages relevés pour la section {@code key}. */
	static int sectionRuns(long key) {
		LongArrayList times = SECTIONS.get(key);
		if (times == null) {
			return 0;
		}
		synchronized (times) {
			return times.size();
		}
	}

	/** Somme, sur les sections {@code keys}, du temps médian d'un maillage (ms). */
	static double disarmSections(Iterable<Long> keys) {
		sectionsArmed = false;
		double total = 0.0;
		for (long key : keys) {
			LongArrayList times = SECTIONS.get(key);
			if (times == null) {
				return Double.NaN;
			}
			synchronized (times) {
				total += medianMillis(times.toLongArray());
			}
		}
		return total;
	}

	private static double medianMillis(long[] nanos) {
		if (nanos.length == 0) {
			return Double.NaN;
		}
		java.util.Arrays.sort(nanos);
		return nanos[nanos.length / 2] / 1.0e6;
	}
}
