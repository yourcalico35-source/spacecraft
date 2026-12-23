package com.spacecraft.client.preview;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.client.render.ship.ShipMeshExecutor;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import org.jspecify.annotations.Nullable;

/**
 * Maillages de l'aperçu 3D (P9_DESIGN §9.9) : les {@value #CAPACITY} derniers maillages, rangés par plan (LRU), construits sur les
 * fils de maillage des vaisseaux ({@link ShipMeshExecutor}), ou tout de suite sur le fil appelant si ces fils sont arrêtés. Le
 * cache est vidé quand le jeu de modèles change (rechargement des ressources : nouvelle instance de {@link BlockStateModelSet}),
 * à la connexion et à la déconnexion. Au plus {@value #CAPACITY} constructions en cours : un serveur qui enchaîne les aperçus ne
 * remplit pas la file des fils de maillage ; un plan de plus attend (« Préparation… ») qu'une se termine. Une construction rend
 * toujours un résultat, même si elle échoue (vue vide) : un plan ne reste jamais en préparation. Fil du client, sauf la
 * construction.
 */
public final class PreviewMeshes {
	public static final int CAPACITY = 4;

	/** Maillage terminé, remis au fil du client ; {@code token} : la demande dont il vient. */
	private record Built(UUID planId, Object token, BlockStateModelSet models, PreviewMesh mesh, long nanos, String thread) {
	}

	private static final Map<UUID, PreviewMesh> READY = new LinkedHashMap<>(8, 0.75F, true);
	/** Demandes en cours, par plan : un jeton par demande, pour ignorer un résultat d'avant un vidage. */
	private static final Map<UUID, Object> PENDING = new HashMap<>();
	private static final ConcurrentLinkedQueue<Built> DONE = new ConcurrentLinkedQueue<>();
	private static @Nullable BlockStateModelSet models;

	/** Mesures du dernier maillage installé (tests) : durée de construction et fil qui l'a construit. */
	private static long lastBuildNanos;
	private static String lastBuildThread = "";
	private static int builds;

	private PreviewMeshes() {
	}

	/**
	 * Maillage du plan s'il est prêt ; sinon lance sa construction (une seule à la fois par plan) et répond null : le panneau
	 * affiche « Préparation… ».
	 */
	public static @Nullable PreviewMesh get(BlueprintData plan) {
		Minecraft minecraft = Minecraft.getInstance();
		BlockStateModelSet current = minecraft.getModelManager().getBlockStateModelSet();
		if (current != models) {
			clear();
			models = current;
		}
		drain(current);
		PreviewMesh mesh = READY.get(plan.id());
		if (mesh == null && !PENDING.containsKey(plan.id()) && PENDING.size() < CAPACITY) {
			start(plan, current, minecraft.getBlockColors());
			drain(current);
			mesh = READY.get(plan.id());
		}
		return mesh;
	}

	private static void start(BlueprintData plan, BlockStateModelSet set, BlockColors colors) {
		Object token = new Object();
		PENDING.put(plan.id(), token);
		Runnable task = () -> build(plan, token, set, colors);
		if (!ShipMeshExecutor.execute(task)) {
			task.run();
		}
	}

	/** Construit le maillage et le remet au fil du client ; une erreur (même {@link Error}) remet une vue vide, puis remonte. */
	private static void build(BlueprintData plan, Object token, BlockStateModelSet set, BlockColors colors) {
		long start = System.nanoTime();
		PreviewMesh mesh = null;
		try {
			mesh = PreviewMesh.build(plan, set, colors);
			if (mesh.tooDetailed()) {
				SpaceCraft.LOGGER.warn("Aperçu du plan {} : plus de {} quads, maillage abandonné", plan.id(), PreviewMesh.MAX_QUADS);
			}
		} catch (RuntimeException e) {
			SpaceCraft.LOGGER.warn("Aperçu du plan {} : maillage impossible, vue vide", plan.id(), e);
		} finally {
			DONE.add(new Built(plan.id(), token, set, mesh != null ? mesh : PreviewMesh.empty(plan), System.nanoTime() - start,
				Thread.currentThread().getName()));
		}
	}

	/** Installe les maillages terminés de la demande en cours et du jeu de modèles courant ; jette les autres. */
	private static void drain(BlockStateModelSet set) {
		Built built;
		while ((built = DONE.poll()) != null) {
			if (!PENDING.remove(built.planId(), built.token()) || built.models() != set) {
				continue;
			}
			READY.put(built.planId(), built.mesh());
			while (READY.size() > CAPACITY) {
				READY.remove(READY.keySet().iterator().next());
			}
			lastBuildNanos = built.nanos();
			lastBuildThread = built.thread();
			builds++;
		}
	}

	/** Vide tout (connexion, déconnexion, jeu de modèles changé) ; les constructions en cours seront ignorées. */
	static void clear() {
		READY.clear();
		PENDING.clear();
		DONE.clear();
	}

	/** Maillage du plan {@code id} s'il est prêt, sans rien lancer (tests). */
	public static @Nullable PreviewMesh ready(UUID id) {
		return READY.get(id);
	}

	/** Durée de construction du dernier maillage installé, en nanosecondes (tests). */
	public static long lastBuildNanos() {
		return lastBuildNanos;
	}

	/** Nom du fil qui a construit le dernier maillage installé (tests). */
	public static String lastBuildThread() {
		return lastBuildThread;
	}

	/** Maillages installés depuis le démarrage du client (tests). */
	public static int builds() {
		return builds;
	}
}
