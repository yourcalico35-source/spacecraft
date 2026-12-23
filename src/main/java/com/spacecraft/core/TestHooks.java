package com.spacecraft.core;

import com.spacecraft.space.earth.EarthLayout;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Crochets réservés aux tests, regroupés ici au lieu d'être des champs publics épars dans le code de jeu. Ils ne peuvent
 * être posés que dans l'environnement de test (le mod de test {@value #TEST_MOD_ID}, qui porte les GameTests, est
 * chargé) : ailleurs, poser un crochet lève une exception et les lectures rendent toujours la valeur neutre. Chaque
 * crochet est posé par un environnement de GameTest isolé (lot exécuté seul) et retiré à son démontage.
 */
public final class TestHooks {
	/** Mod de test (source set {@code gametest}) : sa présence définit l'environnement de test. */
	public static final String TEST_MOD_ID = "spacecraft-test";
	private static final boolean AVAILABLE = detect();

	private static double naturalGravity = Double.NaN;
	private static double shipNaturalGravity = Double.NaN;
	private static @Nullable ResourceKey<Level> orbitDestination;
	private static @Nullable Map<ResourceKey<Level>, Integer> sliceLevels;
	private static @Nullable EarthLayout earthLayout;
	/** Vaisseaux dont le passage est retenu comme si la destination n'était pas prête (P6c étape 5). */
	private static final Set<UUID> HELD_TRANSITS = ConcurrentHashMap.newKeySet();
	private static @Nullable Vec3 sunDirection;
	/** Transferts restants avant celui qui doit échouer (0 : aucun échec demandé). */
	private static int failTransferIn;
	/** Vaisseau dont la prochaine scission doit échouer à l'ajout du morceau (null : aucun). */
	private static @Nullable UUID failFragmentAddOf;
	/** Le serveur se comporte comme un serveur dédié pour les règles « automatiques » (armes, P9 lot 4). */
	private static boolean simulatedDedicatedServer;
	/** Le serveur se comporte comme une partie solo pour la logique (audit du 2026-12-05 : règles du multijoueur coupées). */
	private static boolean simulatedSingleplayer;
	/** Fantômes : les joueurs fictifs (sans client) sont servis comme des observateurs (P6c, étape 12). */
	private static boolean ghostAllObservers;
	private static boolean sliceTransitsSuspended;
	/** Coups des flammes journalisés (harnais règle vraie des dégâts des flammes). */
	private static boolean recordFlameHits;
	/** Dossier de la bibliothèque des plans imposé par le mod de test (jamais le vrai dossier du jeu) ; hors de {@link #reset}. */
	private static volatile @Nullable Path blueprintRoot;

	private TestHooks() {
	}

	private static boolean detect() {
		try {
			return FabricLoader.getInstance().isModLoaded(TEST_MOD_ID);
		} catch (RuntimeException | LinkageError e) {
			// Hors du lanceur Fabric (tests unitaires) : aucun crochet.
			return false;
		}
	}

	/** Vrai dans l'environnement de test. */
	public static boolean available() {
		return AVAILABLE;
	}

	private static void require() {
		if (!AVAILABLE) {
			throw new IllegalStateException("Crochet de test posé hors de l'environnement de test (" + TEST_MOD_ID + " absent)");
		}
	}

	// --- Gravité naturelle (EntityGravity, GravityField) ------------------------------------------------------------

	/** Facteur de gravité naturel imposé à toutes les dimensions ; NaN : profil normal. */
	public static double naturalGravity() {
		return naturalGravity;
	}

	public static void setNaturalGravity(double factor) {
		require();
		naturalGravity = factor;
	}

	/** Comme {@link #naturalGravity}, pour les vaisseaux ({@code GravityField}). */
	public static double shipNaturalGravity() {
		return shipNaturalGravity;
	}

	public static void setShipNaturalGravity(double factor) {
		require();
		shipNaturalGravity = factor;
	}

	// --- Transitions orbitales (OrbitTransitions, ShipTransfer) ---------------------------------------

	/**
	 * Dimension qui joue l'Overworld à l'arrivée d'une rentrée atmosphérique (entrée dans la Terre, P6c étape 5) : les
	 * structures de test sont dans l'overworld, la descente arrive donc ailleurs (le Nether) ; null : l'Overworld. La montée
	 * part toujours de l'overworld et arrive dans la tranche 0 ({@link #sliceLevels()}).
	 */
	public static @Nullable ResourceKey<Level> orbitDestination() {
		return orbitDestination;
	}

	public static void setOrbitDestination(@Nullable ResourceKey<Level> destination) {
		require();
		orbitDestination = destination;
	}

	/** Le prochain transfert échoue comme si la recréation dans la destination était impossible (retour en arrière). */
	public static void failNextTransfer() {
		failTransfer(1);
	}

	/**
	 * Le {@code n}-ième transfert à venir échoue (1 : le prochain), les précédents réussissent : sert au retour en arrière
	 * d'un groupe amarré dont un membre autre que le premier échoue (P8, lot B).
	 */
	public static void failTransfer(int n) {
		require();
		failTransferIn = Math.max(0, n);
	}

	/** Lu une fois par transfert : vrai si ce transfert est celui qui doit échouer (la demande est alors consommée). */
	public static boolean consumeTransferFailure() {
		if (failTransferIn <= 0) {
			return false;
		}
		return --failTransferIn == 0;
	}

	// --- Tranches de l'espace (SpaceSliceLevels, P6c) ------------------------------------------------------------------

	/**
	 * Correspondance dimension → indice de tranche imposée (le serveur de GameTest ne charge pas les dimensions des packs de
	 * données, donc aucune tranche : l'End et le Nether en jouent le rôle) ; null : la règle du jeu (nom de la clé, registre).
	 * Quand elle est posée, elle remplace entièrement cette règle : les vraies clés de tranche n'en sont plus.
	 */
	public static @Nullable Map<ResourceKey<Level>, Integer> sliceLevels() {
		return sliceLevels;
	}

	/**
	 * Pose (ou retire, null) la correspondance de tranches de test. Refusée si les indices ne forment pas une plage contiguë
	 * qui contient 0, s'ils se répètent, ou si l'overworld en fait partie (les structures de test y sont, et la gravité
	 * de l'overworld est lue avant la règle des tranches sur le chemin chaud).
	 */
	public static void setSliceLevels(@Nullable Map<ResourceKey<Level>, Integer> levels) {
		require();
		if (levels == null) {
			sliceLevels = null;
			return;
		}
		if (levels.containsKey(Level.OVERWORLD)) {
			throw new IllegalArgumentException("L'overworld ne peut pas jouer une tranche de l'espace");
		}
		Set<Integer> indices = new HashSet<>(levels.values());
		int lowest = indices.stream().mapToInt(Integer::intValue).min().orElse(1);
		int highest = indices.stream().mapToInt(Integer::intValue).max().orElse(-1);
		if (indices.size() != levels.size() || lowest > 0 || highest < 0 || highest - lowest + 1 != indices.size()) {
			throw new IllegalArgumentException("Tranches de test : indices distincts, contigus et contenant 0 attendus : " + levels);
		}
		sliceLevels = Map.copyOf(levels);
	}

	// --- Terre (OrbitMapping, P6c étape 5) ----------------------------------------------------------------------------

	/**
	 * Disposition de la Terre imposée (réduite et loin des structures dans les GameTests : h = 16 dans l'End qui joue la
	 * tranche 0) ; null : celle du jeu ({@code EarthLayouts#current}).
	 */
	public static @Nullable EarthLayout earthLayout() {
		return earthLayout;
	}

	public static void setEarthLayout(@Nullable EarthLayout layout) {
		require();
		earthLayout = layout;
	}

	/**
	 * Retient (ou relâche) le passage du vaisseau {@code ship} comme si ses chunks de destination n'étaient pas prêts (état
	 * {@code WAITING}) : vérifie que le point d'entrée dans la Terre ne dérive pas pendant l'attente. Ciblé sur un vaisseau :
	 * les GameTests d'un lot tournent en parallèle.
	 */
	public static void holdTransit(UUID ship, boolean held) {
		require();
		if (held) {
			HELD_TRANSITS.add(ship);
		} else {
			HELD_TRANSITS.remove(ship);
		}
	}

	/** Le passage de ce vaisseau est retenu ({@link #holdTransit}). */
	public static boolean transitHeld(UUID ship) {
		return !HELD_TRANSITS.isEmpty() && HELD_TRANSITS.contains(ship);
	}

	// --- Fantômes de la tranche voisine (SliceGhostService, P6c étape 12) ---------------------------------------------

	/**
	 * Les joueurs fictifs des GameTests (canal sans client, qui n'annonce aucun payload) sont servis comme des observateurs : leur
	 * sélection et leurs compteurs sont tenus, les payloads ne leur sont pas envoyés. Faux : seuls les clients qui annoncent les
	 * payloads de fantômes sont servis.
	 */
	public static boolean ghostAllObservers() {
		return ghostAllObservers;
	}

	/**
	 * Passages automatiques entre tranches coupés (vaisseaux et joueurs seuls) : les GameTests des fantômes simulent eux-mêmes
	 * les passages par {@code Entity#teleport} au même Y global, parfois au-delà d'un seuil ; les vrais passages sont vérifiés
	 * par les tests des transitions. La commande {@code /spacecraft orbit go} reste possible.
	 */
	public static boolean sliceTransitsSuspended() {
		return sliceTransitsSuspended;
	}

	public static void setSliceTransitsSuspended(boolean suspended) {
		require();
		sliceTransitsSuspended = suspended;
	}

	public static void setGhostAllObservers(boolean all) {
		require();
		ghostAllObservers = all;
	}

	// --- Scission (ShipSplitter, P8 lot C) --------------------------------------------------------------

	/**
	 * La prochaine scission du vaisseau {@code parent} échoue comme si le niveau refusait le morceau (rien ne doit être
	 * modifié). Ciblé sur un vaisseau : les GameTests tournent en parallèle dans le même niveau.
	 */
	public static void failNextFragmentAdd(UUID parent) {
		require();
		failFragmentAddOf = parent;
	}

	/** Lu une fois par scission : vrai si l'ajout du morceau de ce vaisseau doit échouer (la demande est alors consommée). */
	public static boolean consumeFragmentAddFailure(UUID parent) {
		if (failFragmentAddOf == null || !failFragmentAddOf.equals(parent)) {
			return false;
		}
		failFragmentAddOf = null;
		return true;
	}

	// --- Soleil (SolarExposure) -----------------------------------------------------------------------

	/** Direction du soleil imposée (repère monde) ; null : direction réelle. */
	public static @Nullable Vec3 sunDirection() {
		return sunDirection;
	}

	public static void setSunDirection(@Nullable Vec3 direction) {
		require();
		sunDirection = direction;
	}

	/** Retire tous les crochets (démontage d'un environnement de test). */
	public static void reset() {
		naturalGravity = Double.NaN;
		shipNaturalGravity = Double.NaN;
		orbitDestination = null;
		sliceLevels = null;
		earthLayout = null;
		HELD_TRANSITS.clear();
		sunDirection = null;
		failTransferIn = 0;
		failFragmentAddOf = null;
		simulatedDedicatedServer = false;
		simulatedSingleplayer = false;
		ghostAllObservers = false;
		sliceTransitsSuspended = false;
		recordFlameHits = false;
		BLUEPRINT_HOSTS.clear();
		BLUEPRINT_CHANNELS.clear();
		SHIP_LIMIT_META.clear();
		SHIP_LIMIT_BYPASS.clear();
		SHIP_LIMIT_REMOTE_META.clear();
		shipLimitRemoteTimeoutMillis = -1L;
		HIDDEN_CHUNKS.clear();
	}

	// --- Chunks cachés aux grilles statiques (bases de la limite, StaticGridManager) -------------------------------

	/**
	 * Chunks vus inaccessibles par les grilles statiques ({@code StaticGridManager.ChunkCache}) sans être déchargés : déchargement
	 * partiel d'une base sans attendre le vrai déchargement. Par dimension ; retirés par le test ou par {@link #reset}.
	 */
	private static final Map<ResourceKey<Level>, Set<Long>> HIDDEN_CHUNKS = new ConcurrentHashMap<>();

	/** Ce chunk ({@code ChunkPos.pack}) est-il caché aux grilles par un test ? Toujours faux hors des tests (une lecture). */
	public static boolean chunkHidden(ResourceKey<Level> dimension, long chunk) {
		if (HIDDEN_CHUNKS.isEmpty()) {
			return false;
		}
		Set<Long> hidden = HIDDEN_CHUNKS.get(dimension);
		return hidden != null && hidden.contains(chunk);
	}

	/** Cache (ou montre) un chunk aux grilles statiques ; à suivre de {@code StaticGridManager#simulateChunkAccessibility}. */
	public static void setChunkHidden(ResourceKey<Level> dimension, long chunk, boolean hidden) {
		if (hidden) {
			require();
			HIDDEN_CHUNKS.computeIfAbsent(dimension, key -> ConcurrentHashMap.newKeySet()).add(chunk);
		} else {
			Set<Long> set = HIDDEN_CHUNKS.get(dimension);
			if (set != null) {
				set.remove(chunk);
				if (set.isEmpty()) {
					HIDDEN_CHUNKS.remove(dimension);
				}
			}
		}
	}

	// --- Limite de vaisseaux par joueur (ShipLimits, 2026-12-09) ----------------------------------------------------

	/**
	 * Méta {@code spacecraft.max_ships} imposée par joueur, lue avant celle de LuckPerms (absent des tests) : valeur brute, comme
	 * LuckPerms la rendrait. Par joueur, parce que les tests d'un lot tournent ensemble ; retirées par le test ou par {@link #reset}.
	 */
	private static final Map<UUID, String> SHIP_LIMIT_META = new ConcurrentHashMap<>();
	/** Joueurs exemptés de la limite comme par la permission {@code spacecraft.max_ships.bypass} ; retirés de même. */
	private static final Set<UUID> SHIP_LIMIT_BYPASS = ConcurrentHashMap.newKeySet();

	/** Méta de limite imposée à ce joueur, ou null (celle de LuckPerms). Toujours null hors des tests. */
	public static @Nullable String shipLimitMeta(UUID player) {
		return SHIP_LIMIT_META.isEmpty() ? null : SHIP_LIMIT_META.get(player);
	}

	/** Impose (ou retire, null) la méta de limite d'un joueur. */
	public static void setShipLimitMeta(UUID player, @Nullable String value) {
		if (value == null) {
			SHIP_LIMIT_META.remove(player);
		} else {
			require();
			SHIP_LIMIT_META.put(player, value);
		}
	}

	/** Ce joueur est-il exempté par un test ? Toujours faux hors des tests. */
	public static boolean shipLimitBypass(UUID player) {
		return !SHIP_LIMIT_BYPASS.isEmpty() && SHIP_LIMIT_BYPASS.contains(player);
	}

	public static void setShipLimitBypass(UUID player, boolean bypass) {
		if (bypass) {
			require();
			SHIP_LIMIT_BYPASS.add(player);
		} else {
			SHIP_LIMIT_BYPASS.remove(player);
		}
	}

	/**
	 * Réponse à distance imposée pour la méta d'un joueur hors ligne ({@code /spacecraft ship limit <joueur>}) : future différé
	 * (jamais complété : délai dépassé) ou en échec, à la place de LuckPerms. Par joueur ; retirée par le test ou par {@link #reset}.
	 */
	private static final Map<UUID, CompletableFuture<Optional<String>>> SHIP_LIMIT_REMOTE_META = new ConcurrentHashMap<>();
	/** Délai d'attente des réponses à distance (ms), ou -1 : celui du mod. */
	private static volatile long shipLimitRemoteTimeoutMillis = -1L;

	/** Réponse à distance imposée pour la méta de ce joueur, ou null (LuckPerms). Toujours null hors des tests. */
	public static @Nullable CompletableFuture<Optional<String>> shipLimitRemoteMeta(UUID player) {
		return SHIP_LIMIT_REMOTE_META.isEmpty() ? null : SHIP_LIMIT_REMOTE_META.get(player);
	}

	/** Impose (ou retire, null) la réponse à distance pour la méta d'un joueur. */
	public static void setShipLimitRemoteMeta(UUID player, @Nullable CompletableFuture<Optional<String>> answer) {
		if (answer == null) {
			SHIP_LIMIT_REMOTE_META.remove(player);
		} else {
			require();
			SHIP_LIMIT_REMOTE_META.put(player, answer);
		}
	}

	/** Délai d'attente des réponses à distance imposé (ms), ou {@code fallback}. */
	public static long shipLimitRemoteTimeoutMillis(long fallback) {
		long imposed = shipLimitRemoteTimeoutMillis;
		return imposed >= 0L ? imposed : fallback;
	}

	/** Impose le délai d'attente des réponses à distance (ms ; -1 : celui du mod). */
	public static void setShipLimitRemoteTimeoutMillis(long millis) {
		if (millis >= 0L) {
			require();
		}
		shipLimitRemoteTimeoutMillis = millis;
	}

	// --- Flammes de propulseur (ThrusterFlames, relecture des lots B) ---------------------------------------------

	/** Les coups des flammes sont-ils journalisés ({@code ThrusterFlames#drainHits}) ? Jamais hors de l'environnement de test. */
	public static boolean recordFlameHits() {
		return recordFlameHits;
	}

	public static void setRecordFlameHits(boolean record) {
		require();
		recordFlameHits = record;
	}

	// --- Serveur dédié simulé (WeaponSettings, P9 lot 4) ----------------------------------------------------------

	/**
	 * Les règles « automatiques » des armes traitent le serveur de test (ni dédié ni ouvert au réseau local) comme un serveur
	 * dédié : vérifie le refus par défaut sans lancer de serveur dédié.
	 */
	public static boolean simulatedDedicatedServer() {
		return simulatedDedicatedServer;
	}

	public static void setSimulatedDedicatedServer(boolean simulated) {
		require();
		simulatedDedicatedServer = simulated;
	}

	// --- Partie solo simulée (GridAgent#ownerRequired, audit de sécurité du 2026-12-05) -----------------------------

	/**
	 * Le serveur de test (serveur dédié de Fabric) est traité comme une partie solo par {@code GridAgent#ownerRequired} : vérifie
	 * que les limites de la logique propres au multijoueur n'y jouent pas.
	 */
	public static boolean simulatedSingleplayer() {
		return simulatedSingleplayer;
	}

	public static void setSimulatedSingleplayer(boolean simulated) {
		require();
		simulatedSingleplayer = simulated;
	}

	// --- Bibliothèque des plans (BlueprintLibrary, 2026-10-29) ---------------------------------------------------

	/**
	 * Dossier de la bibliothèque des plans dans l'environnement de test, ou null (dossier du jeu). Posé une fois par le mod de
	 * test à son initialisation et jamais retiré par {@link #reset} : aucun test n'écrit dans le vrai dossier {@code blueprints}.
	 */
	public static @Nullable Path blueprintRoot() {
		return blueprintRoot;
	}

	public static void setBlueprintRoot(@Nullable Path root) {
		require();
		blueprintRoot = root;
	}

	// --- Bibliothèque côté client (BlueprintTransfer, 2026-12-05) ------------------------------------------------

	/**
	 * Joueurs traités comme l'hôte d'une partie solo, qui partage son dossier {@code blueprints/} avec le serveur
	 * ({@code BlueprintCapture#sharesFolder}) : le serveur de GameTest n'a pas d'hôte. Par joueur, parce que les tests d'un lot
	 * tournent ensemble ; retirés par le test ou par {@link #reset}.
	 */
	private static final Set<UUID> BLUEPRINT_HOSTS = ConcurrentHashMap.newKeySet();
	/**
	 * Joueurs fictifs dont le client est réputé connaître les paquets des plans : sans client réel, Fabric ne sait pas ce que la
	 * connexion accepte ({@code ServerPlayNetworking#canSend} faux). Retirés par le test ou par {@link #reset}.
	 */
	private static final Set<UUID> BLUEPRINT_CHANNELS = ConcurrentHashMap.newKeySet();
	/**
	 * Dossier des plans du client dans l'environnement de test (test client sur serveur dédié : le serveur et le client partagent
	 * le dossier du jeu, il faut deux dossiers distincts) ; null : {@code BlueprintLibrary#root()}. Posé et retiré par le test,
	 * hors de {@link #reset}.
	 */
	private static volatile @Nullable Path clientBlueprintRoot;

	public static boolean blueprintHost(UUID player) {
		return BLUEPRINT_HOSTS.contains(player);
	}

	public static void setBlueprintHost(UUID player, boolean host) {
		if (host) {
			require();
			BLUEPRINT_HOSTS.add(player);
		} else {
			BLUEPRINT_HOSTS.remove(player);
		}
	}

	public static boolean assumeBlueprintChannel(UUID player) {
		return BLUEPRINT_CHANNELS.contains(player);
	}

	public static void setAssumeBlueprintChannel(UUID player, boolean assume) {
		if (assume) {
			require();
			BLUEPRINT_CHANNELS.add(player);
		} else {
			BLUEPRINT_CHANNELS.remove(player);
		}
	}

	public static @Nullable Path clientBlueprintRoot() {
		return clientBlueprintRoot;
	}

	public static void setClientBlueprintRoot(@Nullable Path root) {
		if (root != null) {
			require();
		}
		clientBlueprintRoot = root;
	}

	// --- Détachements suivis (CarriedEntities, relecture finale des flammes) -------------------------------------

	/**
	 * Raisons des détachements des entités suivies ({@link #watchDetaches}), par UUID : un test ne compte que les siennes (le compteur
	 * global {@code CarriedEntities#detaches} bouge avec les tests voisins du lot). Retirées par le test ({@link #unwatchDetaches}) ;
	 * vide hors des tests qui en suivent.
	 */
	private static final Map<UUID, java.util.List<String>> WATCHED_DETACHES = new ConcurrentHashMap<>();

	/** Suit les détachements de l'entité {@code id} à partir de maintenant (liste remise à zéro). */
	public static void watchDetaches(UUID id) {
		require();
		WATCHED_DETACHES.put(id, new java.util.concurrent.CopyOnWriteArrayList<>());
	}

	public static void unwatchDetaches(UUID id) {
		WATCHED_DETACHES.remove(id);
	}

	/** Raisons des détachements de l'entité suivie {@code id} depuis {@link #watchDetaches} ; vide si elle n'est pas suivie. */
	public static java.util.List<String> detachesOf(UUID id) {
		java.util.List<String> reasons = WATCHED_DETACHES.get(id);
		return reasons == null ? java.util.List.of() : java.util.List.copyOf(reasons);
	}

	/** Appelé par {@code CarriedEntities} à chaque détachement : rien si aucune entité n'est suivie. */
	public static void detached(UUID id, Object reason) {
		if (WATCHED_DETACHES.isEmpty()) {
			return;
		}
		java.util.List<String> reasons = WATCHED_DETACHES.get(id);
		if (reasons != null) {
			reasons.add(String.valueOf(reason));
		}
	}

	// --- Occultation de la flamme dessinée (ClientFlameOcclusion, relecture du lot F) ----------------------------------

	/** Plafond de lectures de case par tick de l'occultation côté client imposé par un test (0 : celui du jeu) ; hors de {@link #reset}. */
	private static volatile int clientFlameCellBudget;

	/** Plafond de lectures de case de l'occultation client imposé par un test, ou 0 (celui du jeu). Toujours 0 hors des tests. */
	public static int clientFlameCellBudget() {
		return clientFlameCellBudget;
	}

	/** Pose le plafond de l'occultation client ({@code 0} : celui du jeu) ; le test qui le pose le remet à 0 en fin de test. */
	public static void setClientFlameCellBudget(int cells) {
		require();
		if (cells < 0) {
			throw new IllegalArgumentException("plafond de lectures négatif : " + cells);
		}
		clientFlameCellBudget = cells;
	}

	// --- Sons des propulseurs (ThrusterSounds, relecture des lots L4 et L5) ------------------------------------------------

	/** Budget de boucles du mixeur des sons de propulseurs imposé par un test (0 : celui du jeu) ; hors de {@link #reset}. */
	private static volatile int thrusterSoundLoopBudget;

	/** Budget de boucles imposé par un test (saturation), ou 0 (celui du jeu). Toujours 0 hors des tests. */
	public static int thrusterSoundLoopBudget() {
		return thrusterSoundLoopBudget;
	}

	/** Pose le budget de boucles des sons de propulseurs ({@code 0} : celui du jeu) ; le test qui le pose le remet à 0 en fin de test. */
	public static void setThrusterSoundLoopBudget(int loops) {
		require();
		if (loops < 0) {
			throw new IllegalArgumentException("budget de boucles négatif : " + loops);
		}
		thrusterSoundLoopBudget = loops;
	}

	/** Démarrages de boucle de propulseur à refuser encore ({@code NOT_STARTED} simulé) ; hors de {@link #reset}. */
	private static final AtomicInteger THRUSTER_SOUND_REFUSALS = new AtomicInteger();

	/**
	 * Fait refuser les {@code count} prochains démarrages de boucle des sons de propulseurs, comme le moteur sans canal libre
	 * ({@code NOT_STARTED}) : le test qui le pose attend qu'ils soient consommés, ou le remet à 0.
	 */
	public static void setThrusterSoundRefusals(int count) {
		require();
		if (count < 0) {
			throw new IllegalArgumentException("nombre de refus négatif : " + count);
		}
		THRUSTER_SOUND_REFUSALS.set(count);
	}

	/** Démarrages encore à refuser. */
	public static int thrusterSoundRefusals() {
		return THRUSTER_SOUND_REFUSALS.get();
	}

	/** Consomme un refus s'il en reste un : le démarrage de boucle en cours est alors refusé. Toujours faux hors des tests. */
	public static boolean takeThrusterSoundRefusal() {
		int left;
		do {
			left = THRUSTER_SOUND_REFUSALS.get();
			if (left <= 0) {
				return false;
			}
		} while (!THRUSTER_SOUND_REFUSALS.compareAndSet(left, left - 1));
		return true;
	}

	// --- Contrôle de version à la connexion (ServerVersionCheck, ClientVersionCheck, 2026-12-05) ---------------------------

	/**
	 * Empreinte et build que le client annonce au serveur à la place des siens (null : les vrais). Le test client sur serveur
	 * dédié partage le jar du serveur : c'est la seule façon de jouer un client d'une autre version. Posés et retirés par le test,
	 * hors de {@link #reset}.
	 */
	private static volatile @Nullable String clientVersionFingerprint;
	private static volatile @Nullable String clientVersionBuild;
	/** Le client ne répond pas à l'annonce du serveur (client muet : délai du contrôle) ; hors de {@link #reset}. */
	private static volatile boolean clientVersionSilent;
	/** Délai de réponse du contrôle imposé par un test, en millisecondes (0 : celui du jeu) ; hors de {@link #reset}. */
	private static volatile long versionCheckTimeoutMillis;

	/** Empreinte annoncée par le client à la place de la sienne, ou null. Toujours null hors des tests. */
	public static @Nullable String clientVersionFingerprint() {
		return clientVersionFingerprint;
	}

	/** Build annoncé par le client à la place du sien, ou null. Toujours null hors des tests. */
	public static @Nullable String clientVersionBuild() {
		return clientVersionBuild;
	}

	/** Falsifie l'annonce du client (null : la vraie valeur, pour chacun des deux champs). */
	public static void setClientVersionAnnouncement(@Nullable String fingerprint, @Nullable String build) {
		if (fingerprint != null || build != null) {
			require();
		}
		clientVersionFingerprint = fingerprint;
		clientVersionBuild = build;
	}

	/** Le client se tait-il face à l'annonce du serveur ? Toujours faux hors des tests. */
	public static boolean clientVersionSilent() {
		return clientVersionSilent;
	}

	public static void setClientVersionSilent(boolean silent) {
		if (silent) {
			require();
		}
		clientVersionSilent = silent;
	}

	/** Délai de réponse du contrôle imposé par un test, ou 0 (celui du jeu). Toujours 0 hors des tests. */
	public static long versionCheckTimeoutMillis() {
		return versionCheckTimeoutMillis;
	}

	public static void setVersionCheckTimeoutMillis(long millis) {
		if (millis < 0) {
			throw new IllegalArgumentException("délai négatif : " + millis);
		}
		if (millis > 0) {
			require();
		}
		versionCheckTimeoutMillis = millis;
	}
}
