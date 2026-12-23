package com.spacecraft.client.preview;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.composition.BlueprintComposition;
import com.spacecraft.blueprint.preview.PreviewCamera;
import com.spacecraft.network.payload.BlueprintPreviewHidePayload;
import com.spacecraft.client.render.ship.ShipMeshExecutor;
import com.spacecraft.network.payload.BlueprintPreviewShowPayload;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.jspecify.annotations.Nullable;

/**
 * Aperçu 3D des plans côté client (P9_DESIGN §9.9) : réception des paquets du serveur, état de l'aperçu par conteneur, plans reçus
 * et vue (lacet, tangage, zoom). Fil du client.
 *
 * <p><b>Cible.</b> Un aperçu vise un conteneur ({@code containerId}). Il reste tant que le menu ouvert du joueur a ce
 * {@code containerId} ; il disparaît à la fermeture (une fois le conteneur vu ouvert), sur ordre du serveur, ou si le conteneur
 * ne s'est pas ouvert dans les {@value #UNMATCHED_TICKS} ticks (paquet arrivé avant la fenêtre). Le panneau
 * ({@link PreviewPanel}) s'accroche à tout écran de conteneur et ne dessine rien tant que la cible ne correspond pas à son menu :
 * un écran recréé avec le même {@code containerId} garde son panneau, quel que soit l'ordre d'arrivée des paquets.
 *
 * <p><b>Plans.</b> Les {@value #PLAN_CACHE} derniers plans reçus sont gardés : rouvrir l'aperçu d'un plan déjà vu ne coûte rien.
 * Leurs maillages sont gardés par {@link PreviewMeshes}, leurs compositions ici ({@link #composition}) : calculées une fois par
 * plan, hors du fil de rendu (fils de maillage des vaisseaux, comme les maillages), rangées par identifiant. Tout est vidé à la
 * connexion et à la déconnexion.
 *
 * <p><b>Composition.</b> Le panneau montre la vue 3D ou, au choix du joueur, la grille de la composition du plan
 * ({@link #compositionShown}) ; ce choix et le défilement de la grille sont gardés ici comme la vue, et reviennent à la vue 3D
 * quand un autre plan s'affiche.
 */
public final class BlueprintPreviewClient {
	/** Plans décodés gardés, rangés par identifiant (LRU). */
	public static final int PLAN_CACHE = 8;
	/** Ticks d'attente d'un conteneur pas encore ouvert. */
	public static final int UNMATCHED_TICKS = 40;

	/** Aperçu affiché : conteneur, plan, statut, tick de réception ; {@code matched} : le conteneur a été vu ouvert. */
	public record Target(int containerId, UUID planId, String name, int blocks, BlueprintPreviewShowPayload.Status status, long receivedTick,
		boolean matched) {
		Target asMatched() {
			return new Target(containerId, planId, name, blocks, status, receivedTick, true);
		}
	}

	private static final Map<UUID, BlueprintData> PLANS = new LinkedHashMap<>(16, 0.75F, true);
	/** Compositions calculées, par plan (LRU, {@value #PLAN_CACHE} au plus) ; calculs en cours (un jeton par demande) et terminés. */
	private static final Map<UUID, BlueprintComposition> COMPOSITIONS = new LinkedHashMap<>(16, 0.75F, true);
	private static final Map<UUID, Object> COMPOSING = new HashMap<>();
	private static final ConcurrentLinkedQueue<Composed> COMPOSED = new ConcurrentLinkedQueue<>();
	private static @Nullable Target current;
	private static long ticks;

	/** Vue, gardée ici et non dans l'écran : elle survit aux recréations d'écran ; remise à zéro quand le plan change. */
	private static final PreviewCamera CAMERA = new PreviewCamera();
	/** Grille de la composition affichée à la place de la vue 3D, son défilement (en lignes) et le reste de molette pas encore converti. */
	private static boolean compositionShown;
	private static int compositionScroll;
	private static double scrollRemainder;
	/** Mesures (tests) : compositions calculées depuis le démarrage, durée du dernier calcul. */
	private static int compositions;
	private static long lastCompositionNanos;
	private static String lastCompositionThread = "";

	/** Composition terminée, remise au fil du client ; {@code token} : la demande dont elle vient. */
	private record Composed(UUID planId, Object token, BlueprintComposition composition, long nanos, String thread) {
	}

	private BlueprintPreviewClient() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(BlueprintPreviewShowPayload.TYPE, (payload, context) -> onShow(payload));
		ClientPlayNetworking.registerGlobalReceiver(BlueprintPreviewHidePayload.TYPE, (payload, context) -> onHide(payload));
		ClientTickEvents.END_CLIENT_TICK.register(BlueprintPreviewClient::tick);
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> clear());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(BlueprintPreviewClient::clear));
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
			if (screen instanceof AbstractContainerScreen<?> container) {
				PreviewPanel.attach(container);
			}
		});
	}

	static void clear() {
		PLANS.clear();
		COMPOSITIONS.clear();
		COMPOSING.clear();
		COMPOSED.clear();
		CompositionView.clear();
		current = null;
		showComposition(false);
		PreviewMeshes.clear();
		BlueprintPreviewPipRenderer.forget();
	}

	// --- Réception ----------------------------------------------------------------------------------------

	static void onShow(BlueprintPreviewShowPayload payload) {
		BlueprintData contents = payload.contents();
		if (contents != null) {
			PLANS.put(contents.id(), contents);
			while (PLANS.size() > PLAN_CACHE) {
				PLANS.remove(PLANS.keySet().iterator().next());
			}
		}
		Target previous = current;
		if (previous == null || !previous.planId().equals(payload.planId())) {
			resetView();
		}
		current = new Target(payload.containerId(), payload.planId(), payload.name(), payload.blocks(), payload.status(), ticks, false);
	}

	static void onHide(BlueprintPreviewHidePayload payload) {
		Target target = current;
		if (target != null && target.containerId() == payload.containerId()) {
			current = null;
		}
	}

	private static void tick(Minecraft client) {
		ticks++;
		Target target = current;
		if (target == null) {
			return;
		}
		AbstractContainerMenu menu = client.player == null ? null : client.player.containerMenu;
		boolean open = menu != null && menu != client.player.inventoryMenu && menu.containerId == target.containerId();
		if (open) {
			if (!target.matched()) {
				current = target.asMatched();
			}
		} else if (target.matched() || ticks - target.receivedTick() > UNMATCHED_TICKS) {
			current = null;
		}
	}

	// --- Lecture --------------------------------------------------------------------------------------------

	/** Aperçu du conteneur {@code containerId}, ou null. */
	public static @Nullable Target target(int containerId) {
		Target target = current;
		return target != null && target.containerId() == containerId ? target : null;
	}

	/** Aperçu en cours, quel que soit son conteneur (tests), ou null. */
	public static @Nullable Target current() {
		return current;
	}

	/** Plan reçu {@code id}, ou null s'il n'est pas (ou plus) gardé. */
	public static @Nullable BlueprintData plan(UUID id) {
		return PLANS.get(id);
	}

	/** Caméra de l'aperçu (lacet, tangage, zoom, rotation automatique). */
	public static PreviewCamera camera() {
		return CAMERA;
	}

	/**
	 * Composition du plan {@code plan} si elle est prête ; sinon lance son calcul (une fois par plan, sur les fils de maillage, ou
	 * tout de suite sur le fil appelant s'ils sont arrêtés) et répond null : la bande et le bouton attendent. Le panneau la
	 * redemande à chaque image sans la recalculer. Un calcul qui échoue rend une composition vide (rien ne reste en attente).
	 */
	public static @Nullable BlueprintComposition composition(BlueprintData plan) {
		drainCompositions();
		BlueprintComposition composition = COMPOSITIONS.get(plan.id());
		if (composition == null && !COMPOSING.containsKey(plan.id()) && COMPOSING.size() < PLAN_CACHE) {
			Object token = new Object();
			COMPOSING.put(plan.id(), token);
			Runnable task = () -> compose(plan, token);
			if (!ShipMeshExecutor.execute(task)) {
				task.run();
			}
			drainCompositions();
			composition = COMPOSITIONS.get(plan.id());
		}
		return composition;
	}

	private static void compose(BlueprintData plan, Object token) {
		long start = System.nanoTime();
		BlueprintComposition composition = null;
		try {
			composition = BlueprintComposition.of(plan);
		} catch (RuntimeException e) {
			SpaceCraft.LOGGER.warn("Aperçu du plan {} : composition impossible", plan.id(), e);
		} finally {
			COMPOSED.add(new Composed(plan.id(), token, composition != null ? composition : new BlueprintComposition(List.of(), List.of(), 0),
				System.nanoTime() - start, Thread.currentThread().getName()));
		}
	}

	/** Installe les compositions terminées des demandes en cours ; jette celles d'avant un vidage. */
	private static void drainCompositions() {
		Composed composed;
		while ((composed = COMPOSED.poll()) != null) {
			if (!COMPOSING.remove(composed.planId(), composed.token())) {
				continue;
			}
			COMPOSITIONS.put(composed.planId(), composed.composition());
			while (COMPOSITIONS.size() > PLAN_CACHE) {
				COMPOSITIONS.remove(COMPOSITIONS.keySet().iterator().next());
			}
			lastCompositionNanos = composed.nanos();
			lastCompositionThread = composed.thread();
			compositions++;
		}
	}

	/** La grille de la composition remplace la vue 3D. */
	public static boolean compositionShown() {
		return compositionShown;
	}

	/** Affiche la grille de la composition ({@code true}) ou la vue 3D ; la grille repart du haut. */
	public static void showComposition(boolean shown) {
		compositionShown = shown;
		compositionScroll = 0;
		scrollRemainder = 0.0;
	}

	/** Défilement de la grille, en lignes (à borner par la grille affichée). */
	public static int compositionScroll() {
		return compositionScroll;
	}

	static void scrollComposition(int rows) {
		compositionScroll = Math.max(0, rows);
	}

	/**
	 * Lignes à faire défiler pour un mouvement de molette {@code vertical} (positif : vers le haut, donc lignes négatives) : les
	 * fractions s'accumulent (pavé tactile) et le reste repart de zéro quand le sens change, comme pour la barre d'objets du jeu.
	 */
	static int scrollRows(double vertical) {
		if (scrollRemainder != 0.0 && Math.signum(vertical) != Math.signum(scrollRemainder)) {
			scrollRemainder = 0.0;
		}
		scrollRemainder += vertical;
		int notches = (int) scrollRemainder;
		scrollRemainder -= notches;
		return -notches;
	}

	/** Compositions calculées depuis le démarrage du client (tests : une fois par plan, pas à chaque image). */
	public static int compositions() {
		return compositions;
	}

	/** Durée du dernier calcul de composition installé, en nanosecondes (tests). */
	public static long lastCompositionNanos() {
		return lastCompositionNanos;
	}

	/** Nom du fil qui a calculé la dernière composition installée (tests). */
	public static String lastCompositionThread() {
		return lastCompositionThread;
	}

	/** Nouveau plan : vue de départ et vue 3D (la grille de la composition se ferme). */
	static void resetView() {
		CAMERA.reset();
		showComposition(false);
	}
}
