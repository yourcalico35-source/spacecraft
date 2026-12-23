package com.spacecraft.client.render.ship;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.light.ShipLightEngine;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;

/**
 * Compilation des maillages d'un vaisseau (P8 lot F1, P8_DESIGN §9.2), une par {@link ShipMesh}. Thread de rendu, sauf
 * {@link Batch#run()} (fils de {@link ShipMeshExecutor}).
 *
 * <ul>
 *   <li><b>Sections sales et versions</b> : chaque marque donne à la section une version croissante ; une section n'est
 *       installée que si sa version n'est pas plus ancienne que celle déjà affichée (jamais de retour en arrière, même quand
 *       deux lots se croisent). Une section modifiée pendant que son lot est en vol redevient sale et repart au lot suivant.</li>
 *   <li><b>Lot</b> : toutes les sections sales d'une passe (sous le budget d'instantanés de l'image), copiées sur le thread
 *       de rendu ({@link SectionSnapshot}), puis tessellées par au plus {@link ShipMeshExecutor#threads()} tâches qui se
 *       partagent les sections. Un seul lot en vol par vaisseau. Le lot est installé <b>d'un coup</b> quand toutes ses
 *       sections sont prêtes : les sections touchées par une même modification (faces cachées, occlusion des coins de part et
 *       d'autre d'une limite de section) changent dans la même image, sans déchirure. L'ancien maillage reste affiché jusque-là.</li>
 *   <li><b>Génération</b> : changée au rechargement des ressources ou d'un réglage de rendu ; les lots d'une génération
 *       précédente sont jetés à leur retour.</li>
 *   <li><b>Repli synchrone</b> ({@code -Dspacecraft.shipMeshAsync=false}, ou {@link #setAsyncOverride} en test) : même
 *       instantané et même tessellation, sur le thread de rendu, sous le budget de {@link ShipMeshBudget}.</li>
 * </ul>
 */
public final class ShipMeshCompiler {
	private static final boolean ASYNC_PROPERTY = !"false".equalsIgnoreCase(System.getProperty("spacecraft.shipMeshAsync", "true"));
	private static @Nullable Boolean asyncOverride;

	/**
	 * Ce que lit la tessellation en plus des blocs (immuable, partagé par les sections d'un lot). {@code keepRotors} : les quads
	 * d'hélice restent dans le maillage (hélice fixe : vaisseaux fantômes de la tranche voisine, qui n'ont pas de pièce tournante).
	 */
	record Context(BlockPos seedOrigin, ShipTransform pose, ClientLevel level, BlockStateModelSet models, BlockColors colors,
		boolean ambientOcclusion, boolean cutoutLeaves, ShipLightEngine.Field light, long generation, boolean keepRotors) {
	}

	private final LongLinkedOpenHashSet dirty = new LongLinkedOpenHashSet();
	private final Long2LongOpenHashMap versions = new Long2LongOpenHashMap();
	private final Long2LongOpenHashMap installed = new Long2LongOpenHashMap();
	private final ConcurrentLinkedQueue<Batch> completed = new ConcurrentLinkedQueue<>();
	private long versionCounter;
	private long generation;
	private @Nullable Batch inFlight;
	private int installedBatches;
	private int rejectedSections;
	private int failures;
	private long lastBatchNanos;
	private int lastBatchSections;
	private long lastScheduleNanos;

	/** Maillage asynchrone actif (réglage {@code spacecraft.shipMeshAsync}, sauf forçage de test). */
	public static boolean isAsync() {
		return asyncOverride != null ? asyncOverride : ASYNC_PROPERTY;
	}

	/** Tests : impose le chemin asynchrone ({@code true}) ou synchrone ({@code false}) ; {@code null} rend le réglage. */
	public static void setAsyncOverride(@Nullable Boolean async) {
		asyncOverride = async;
	}

	// --- Sections sales -------------------------------------------------------------------------

	void markDirty(long key) {
		dirty.add(key);
		versions.put(key, ++versionCounter);
	}

	boolean isDirty(long key) {
		return dirty.contains(key);
	}

	int dirtyCount() {
		return dirty.size();
	}

	/** Rien à faire : aucune section sale, aucun lot en vol ni en attente d'installation. */
	boolean isIdle() {
		return dirty.isEmpty() && inFlight == null && completed.isEmpty();
	}

	boolean hasBatchInFlight() {
		return inFlight != null;
	}

	/** Section dans le lot en vol (tessellée ou à tesseller). */
	boolean isInFlight(long key) {
		Batch batch = inFlight;
		if (batch == null) {
			return false;
		}
		for (long k : batch.keys) {
			if (k == key) {
				return true;
			}
		}
		for (long k : batch.emptyKeys) {
			if (k == key) {
				return true;
			}
		}
		return false;
	}

	/** Version de la dernière marque de la section (0 : jamais marquée). */
	long version(long key) {
		return versions.get(key);
	}

	/**
	 * Version la plus récente traitée pour la section : installée (géométrie ou retrait), ou écartée parce que la section,
	 * vide, n'avait rien d'affiché (0 : rien encore). Une section est à jour pour une marque de version {@code v} dès que
	 * cette valeur atteint {@code v} (maillages hérités d'une fusion, P8 lot G).
	 */
	long resolvedVersion(long key) {
		return installed.get(key);
	}

	/** Sections dont le maillage affiché n'est peut-être pas à jour : sales ou dans le lot en vol (reprise d'un maillage). */
	LongSet pendingKeys() {
		LongOpenHashSet keys = new LongOpenHashSet(dirty);
		Batch batch = inFlight;
		if (batch != null) {
			keys.addAll(LongArrayList.wrap(batch.keys));
			keys.addAll(LongArrayList.wrap(batch.emptyKeys));
		}
		return keys;
	}

	/** Nouvelle génération (ressources ou réglages changés) : le lot en vol sera jeté ; l'appelant marque tout sale. */
	void newGeneration() {
		generation++;
		inFlight = null;
		installed.clear();
	}

	/** Oublie tout (maillage vidé). */
	void reset() {
		newGeneration();
		dirty.clear();
		versions.clear();
		completed.clear();
	}

	long generation() {
		return generation;
	}

	// --- Installation ---------------------------------------------------------------------------

	/** Installe les lots terminés (thread de rendu, au début de chaque passe). */
	void installCompleted(ShipMesh mesh) {
		Batch batch;
		while ((batch = completed.poll()) != null) {
			if (batch == inFlight) {
				inFlight = null;
			}
			if (batch.context.generation() != generation) {
				rejectedSections += batch.keys.length + batch.emptyKeys.length;
				continue;
			}
			for (int i = 0; i < batch.keys.length; i++) {
				if (batch.failed[i]) {
					// L'ancien maillage reste ; la section sera refaite à sa prochaine modification.
					reportFailure(batch.keys[i], batch.failure);
					continue;
				}
				install(mesh, batch.keys[i], batch.versions[i], batch.results[i]);
			}
			for (int i = 0; i < batch.emptyKeys.length; i++) {
				install(mesh, batch.emptyKeys[i], batch.emptyVersions[i], null);
			}
			installedBatches++;
			lastBatchSections = batch.keys.length;
			lastBatchNanos = batch.finishedNanos - batch.submittedNanos;
		}
	}

	private void install(ShipMesh mesh, long key, long version, @Nullable ShipSectionMesh section) {
		if (version < installed.get(key)) {
			rejectedSections++;
			return;
		}
		installed.put(key, version);
		mesh.put(key, section);
	}

	private void reportFailure(long key, @Nullable Throwable cause) {
		failures++;
		if (failures <= 3) {
			SpaceCraft.LOGGER.error("Maillage de la section {} d'un vaisseau impossible ; l'ancien reste affiché", SectionPos.of(key), cause);
		}
	}

	// --- Lots asynchrones ------------------------------------------------------------------------

	/**
	 * Lance un lot avec les sections sales si aucun n'est en vol, sous un budget d'instantanés (au moins une section par
	 * lot). Renvoie le temps passé sur le thread de rendu (ns).
	 */
	long schedule(ShipMesh mesh, Context context, ShipBlockStorage storage, long budgetNanos) {
		if (inFlight != null || dirty.isEmpty()) {
			return 0L;
		}
		long start = System.nanoTime();
		Long2ObjectOpenHashMap<ShipSection> copies = new Long2ObjectOpenHashMap<>();
		LongArrayList keys = new LongArrayList();
		LongArrayList keyVersions = new LongArrayList();
		List<SectionSnapshot> snapshots = new ArrayList<>();
		LongArrayList emptyKeys = new LongArrayList();
		LongArrayList emptyVersions = new LongArrayList();
		LongIterator iterator = dirty.iterator();
		while (iterator.hasNext()) {
			long key = iterator.nextLong();
			iterator.remove();
			long version = versions.get(key);
			ShipSection section = storage.section(key);
			if (section == null || section.isEmpty()) {
				if (mesh.has(key)) {
					emptyKeys.add(key);
					emptyVersions.add(version);
				} else if (version > installed.get(key)) {
					// Rien d'affiché, rien à afficher : la marque est traitée (un lot plus ancien en vol sera refusé).
					installed.put(key, version);
				}
			} else {
				keys.add(key);
				keyVersions.add(version);
				snapshots.add(SectionSnapshot.capture(key, storage, copies));
			}
			if (System.nanoTime() - start > budgetNanos) {
				break;
			}
		}
		if (keys.isEmpty() && emptyKeys.isEmpty()) {
			return System.nanoTime() - start;
		}
		long snapshotted = System.nanoTime();
		Batch batch = new Batch(context, keys.toLongArray(), keyVersions.toLongArray(), snapshots.toArray(new SectionSnapshot[0]),
			emptyKeys.toLongArray(), emptyVersions.toLongArray(), completed, start);
		if (batch.keys.length == 0) {
			batch.finishedNanos = System.nanoTime();
			completed.add(batch);
		} else {
			inFlight = batch;
			int tasks = Math.min(batch.keys.length, ShipMeshExecutor.threads());
			for (int i = 0; i < tasks; i++) {
				if (!ShipMeshExecutor.execute(batch)) {
					// Fils arrêtés (client en cours d'arrêt) : sur ce thread.
					batch.run();
					break;
				}
			}
		}
		lastScheduleNanos = snapshotted - start;
		return System.nanoTime() - start;
	}

	// --- Chemin synchrone -----------------------------------------------------------------------

	/**
	 * Reconstruit sur le thread courant des sections sales jusqu'à épuisement du budget (au moins une), avec les mêmes
	 * instantanés que les lots. Renvoie le nombre de sections traitées.
	 */
	int buildNow(ShipMesh mesh, Context context, ShipBlockStorage storage, long budgetNanos) {
		long start = System.nanoTime();
		Long2ObjectOpenHashMap<ShipSection> copies = new Long2ObjectOpenHashMap<>();
		int built = 0;
		LongIterator iterator = dirty.iterator();
		while (iterator.hasNext()) {
			long key = iterator.nextLong();
			iterator.remove();
			long version = versions.get(key);
			ShipSection section = storage.section(key);
			if (section == null || section.isEmpty()) {
				install(mesh, key, version, null);
			} else {
				try {
					install(mesh, key, version, build(context, SectionSnapshot.capture(key, storage, copies)));
				} catch (RuntimeException e) {
					reportFailure(key, e);
				}
			}
			built++;
			if (System.nanoTime() - start > budgetNanos) {
				break;
			}
		}
		return built;
	}

	/** Tessellation d'une section (fil de maillage ou thread de rendu) ; null si elle ne produit aucune géométrie. */
	static @Nullable ShipSectionMesh build(Context context, SectionSnapshot snapshot) {
		ShipMeshBuilder builder = ShipMeshBuilder.forCurrentThread(context.colors(), context.ambientOcclusion(), context.cutoutLeaves());
		ShipBlockAndTintGetter getter = new ShipBlockAndTintGetter(snapshot, context.light(), context.seedOrigin(), context.level(), context.pose());
		ShipSectionMesh mesh = builder.build(getter, context.models(), snapshot.key(), snapshot.center(), context.keepRotors());
		return mesh.isEmpty() ? null : mesh;
	}

	// --- Mesures (tests) ------------------------------------------------------------------------

	int installedBatches() {
		return installedBatches;
	}

	int rejectedSections() {
		return rejectedSections;
	}

	int failures() {
		return failures;
	}

	/** Durée (ns) entre le lancement et la fin du dernier lot installé, et son nombre de sections tessellées. */
	long lastBatchNanos() {
		return lastBatchNanos;
	}

	int lastBatchSections() {
		return lastBatchSections;
	}

	/** Durée des instantanés du dernier lot lancé (ns, thread de rendu). */
	long lastScheduleNanos() {
		return lastScheduleNanos;
	}

	/**
	 * Lot de sections à tesseller : instantanés, résultats et compte à rebours. Exécuté par plusieurs tâches à la fois, qui se
	 * partagent les sections ; la dernière section finie remet le lot au thread de rendu (file {@code sink}). Les résultats
	 * écrits par chaque fil sont visibles du thread de rendu : écriture, puis décompte atomique, puis dépôt dans la file.
	 */
	static final class Batch implements Runnable {
		final Context context;
		final long[] keys;
		final long[] versions;
		final SectionSnapshot[] snapshots;
		final long[] emptyKeys;
		final long[] emptyVersions;
		final @Nullable ShipSectionMesh[] results;
		final boolean[] failed;
		final long submittedNanos;
		volatile long finishedNanos;
		volatile @Nullable Throwable failure;
		private final AtomicInteger next = new AtomicInteger();
		private final AtomicInteger remaining;
		private final ConcurrentLinkedQueue<Batch> sink;

		Batch(Context context, long[] keys, long[] versions, SectionSnapshot[] snapshots, long[] emptyKeys, long[] emptyVersions,
			ConcurrentLinkedQueue<Batch> sink, long submittedNanos) {
			this.context = context;
			this.keys = keys;
			this.versions = versions;
			this.snapshots = snapshots;
			this.emptyKeys = emptyKeys;
			this.emptyVersions = emptyVersions;
			this.results = new ShipSectionMesh[keys.length];
			this.failed = new boolean[keys.length];
			this.remaining = new AtomicInteger(keys.length);
			this.sink = sink;
			this.submittedNanos = submittedNanos;
		}

		@Override
		public void run() {
			int index;
			while ((index = next.getAndIncrement()) < snapshots.length) {
				try {
					results[index] = build(context, snapshots[index]);
				} catch (Throwable t) {
					failed[index] = true;
					failure = t;
				}
				if (remaining.decrementAndGet() == 0) {
					finishedNanos = System.nanoTime();
					sink.add(this);
				}
			}
		}
	}
}
