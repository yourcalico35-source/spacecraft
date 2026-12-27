package com.spacecraft.ship.attach;

import com.spacecraft.SpaceCraft;
import com.spacecraft.mixin.ServerGamePacketListenerImplAccessor;
import com.spacecraft.network.payload.EntityShipAttachPayload;
import com.spacecraft.network.payload.ShipAttachStatePayload;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.network.payload.ShipViewPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.ShipRelocations;
import com.spacecraft.ship.interact.ShipBreakTracker;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.drift.DriftGuard;
import com.spacecraft.survival.impact.PlayerImpacts;
import com.spacecraft.survival.respawn.RespawnService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Serveur : attache des joueurs aux vaisseaux (vie à bord). Le client fait foi sur sa position locale (il simule sa
 * physique contre son propre stockage du vaisseau) ; le serveur fait foi sur l'état d'attache : il valide chaque pas
 * ({@link ShipMoveValidator}), accepte ou refuse les revendications, impose corrections et détachements, et place le
 * joueur dans le monde à chaque fin de tick de niveau avec <em>sa</em> pose du vaisseau.
 *
 * <p>Anticheat vanilla : pendant l'attache, les paquets de position vanilla passent par la branche « passager » de
 * {@code handleMovePlayer} (mixin C3a) ; l'état « en l'air » vanilla est effacé à l'attache (les paquets vanilla ne le
 * mettent plus à jour), le vol à bord est jugé ici ; au détachement, la position et l'élan (vitesse du point du vaisseau +
 * vitesse locale) sont recalculés avec la pose que voyait le client ({@link ShipPoseHistory}), puis {@code resetPosition}
 * et un délai de grâce absorbent la transition.
 *
 * <p>Bornes (audit de sécurité du 2026-12-05, 1.H1 et 1.H2), quand le serveur contrôle les déplacements (ni propriétaire
 * d'une partie solo, ni règle {@code PLAYER_MOVEMENT_CHECK} coupée, comme vanilla) :
 * <ul>
 *   <li>seau de pas ({@link StepBudget}) : la distance locale acceptée est bornée par tick serveur, quel que soit le nombre
 *       de paquets ;</li>
 *   <li>{@code poseTick} annoncé ramené dans {@code [t − 64, t]}, aussi pour compter les ticks d'un pas, jamais plus de
 *       {@link AttachSettings#poseTickRewind} ticks derrière le plus grand retenu dans la session (claims, pas, détachements), ni
 *       plus que le retard maximal du client derrière le tick courant ({@code maxPoseLag} : 16 ticks plus la latence plafonnée) ;</li>
 *   <li>revendication : une par tick (la suivante reportée à la fin du tick, après le placement), boîte libre aussi dans le
 *       monde (en coordonnées monde, exacte), chemin local libre depuis la position serveur (aucune paroi du vaisseau traversée),
 *       chemin dans le monde balayé ({@link CarrySweep}, autres vaisseaux à la pose que voyait le client), celle du vaisseau
 *       quitté depuis au plus {@link AttachSettings#reclaimWindow} ticks joignable depuis le point du détachement ; distance prise
 *       dans le seau de pas, longueur balayée dans le seau de balayage ;</li>
 *   <li>joueur porté balayé dans le monde ({@link CarrySweep}, toute la distance) à chaque placement de fin de tick, détachement
 *       annoncé ou forcé : au premier nouveau contact avec le monde ou un autre vaisseau, détachement forcé
 *       {@link Reason#OBSTRUCTED} au point atteint ; détaché, il est sorti des jeux de contact. Un détachement dont le balayage
 *       dépasse le seau de balayage ou le plafond part de la pose courante ;</li>
 *   <li>restauration à bord (reconnexion, transition orbitale) seulement vers une place joignable depuis le vaisseau
 *       ({@link CarrySweep#restorable}) ; sinon le joueur reste où il est ;</li>
 *   <li>collisions comme vanilla : boîte de départ jugée à la pose du dernier pas accepté, aucun nouveau contact
 *       ({@link ShipMoveValidator}) ;</li>
 *   <li>détachement hors des limites du vaisseau élargies de {@link AttachSettings#serverBoundsMargin}, ou après
 *       {@link AttachSettings#maxUnsupportedTicks} ticks (règle vanilla de {@code getMaximumFlyingTicks}) sans aucun bloc
 *       autour, ticks de descente non comptés, sauf vol permis (serveur {@code allow-flight}, créatif), jetpack utilisable,
 *       lévitation ou apesanteur (compteur à zéro) ;</li>
 *   <li>vitesse connue ({@code setKnownMovement} : projectiles, lances, portée de mêlée) = vitesse du point du vaisseau
 *       + déplacement local accepté ÷ ticks, jamais la vitesse annoncée par le client (règle appliquée aussi en solo).</li>
 * </ul>
 *
 * <p>Rejeu des collisions : blocs du vaisseau et blocs du monde ({@link ShipWorldShapes}) à la pose du {@code poseTick}
 * retenu, comme la physique du client (P3_DESIGN §19).
 *
 * <p>Séquences (robustesse sous latence) : le client numérote ses transitions ({@code clientSeq}) et renvoie la
 * dernière imposition vue ({@code serverSeqSeen}) ; un payload antérieur à une imposition est ignoré, et le client
 * n'applique une imposition que si elle répond à sa séquence courante.
 *
 * <p>Tout s'exécute sur le thread serveur (récepteurs de payloads Fabric et événements de tick).
 */
public final class ServerShipAttachments {
	/** Au-delà de cette taille, une coordonnée locale est absurde (déconnexion évitée : simple refus). */
	private static final double MAX_LOCAL_COORDINATE = 30_000.0;
	/** Vitesse locale annoncée plafonnée (blocs/tick) avant d'en faire un élan monde. */
	private static final double MAX_LOCAL_SPEED = 10.0;
	/** Délai de grâce de l'anticheat après une transition (ticks), comme après une impulsion vanilla. */
	private static final int TRANSITION_GRACE_TICKS = 10;
	/** Ticks sans pas après un pas de descente encore comptés comme descente (paquets groupés par le réseau). */
	private static final int FALL_GRACE_TICKS = 2;
	/** Chute locale à partir de laquelle l'atterrissage blesse (comme vanilla : au-delà de 3 blocs). */
	private static final double SAFE_FALL = 3.0;

	/** Raisons d'un détachement imposé (journal et tests). */
	public enum Reason {
		TELEPORT, SHIP_GONE, DEAD, SPECTATOR, PASSENGER, SLEEPING, EXTERNAL_MOVE, TOO_MANY_CORRECTIONS, INVALID, DISASSEMBLED,
		/** Transition orbitale (P6b) : détaché sans déplacement avant le changement de dimension, ré-attaché à l'arrivée. */
		ORBIT_TRANSIT,
		/** Pas annoncé, ou position tenue, hors des limites du vaisseau élargies de la marge du serveur (audit 2026-12-05, 1.H2). */
		OUT_OF_BOUNDS,
		/** Trop longtemps sans aucun bloc autour, sans vol permis, jetpack, lévitation ni apesanteur (audit 2026-12-05, 1.H2). */
		FLOATING,
		/**
		 * Porté par le vaisseau contre un bloc du monde ou d'un autre vaisseau (balayage du placement, audit 2026-12-05, 1.H2) :
		 * raclé, il reste au point du contact.
		 */
		OBSTRUCTED
	}

	/** État de session d'un joueur, conservé entre ses attaches (séquences, corrections, diffusion, compteurs). */
	public static final class Session {
		int lastClientSeq;
		int serverSeq;
		int consecutiveCorrections;
		long lastCorrectionTick = Long.MIN_VALUE / 2;
		/** Dernier {@code poseTick} accepté, déjà ramené dans {@code [t − 64, t]}. */
		double lastPoseTick = Double.NaN;
		/** Tick serveur du dernier pas accepté, ou de l'attache ({@link AttachSettings#heldAlignTicks}). */
		long lastStepTick = Long.MIN_VALUE / 2;
		/** Pieds annoncés ramenés à la place tenue depuis le dernier pas accepté ({@link #realign}). */
		boolean realigned;
		/** Plus grand {@code poseTick} retenu dans la session, claims, pas et détachements compris, acceptés ou non (1.H2). */
		double poseTickFloor = Double.NaN;
		/** Tick serveur de la dernière revendication traitée (1.H2 : une par tick). */
		long lastClaimTick = Long.MIN_VALUE / 2;
		/** Revendication reçue dans un tick qui en a déjà traité une, ou après un pas du même tick : reportée à la fin de ce tick. */
		@Nullable ShipLocalMovePayload deferredClaim;
		/** Dernier détachement (1.H2) : vaisseau, pieds locaux du point où le joueur a été posé, tick serveur. */
		@Nullable DetachMark detachMark;
		double localFall;
		/** Hauteur des pieds dans le monde au début de cette chute ({@link #handOverFall}). */
		double fallTop = Double.NaN;
		/** Seau de pas (1.H2), gardé d'une attache à l'autre. */
		final StepBudget stepBudget = new StepBudget();
		/** Seau de balayage dans le monde des revendications et détachements (1.H2, quatrième passage). */
		final StepBudget sweepBudget = new StepBudget();
		/** Ticks serveur sans aucun bloc autour, descentes non comptées, depuis le dernier appui (1.H2). */
		int unsupportedTicks;
		/** Point le plus bas atteint selon la gravité locale depuis le dernier appui, et tick du dernier pas qui y descendait. */
		double floatDeepest = Double.NaN;
		long lastFallTick = Long.MIN_VALUE / 2;
		long lastBroadcastTick = Long.MIN_VALUE / 2;
		@Nullable EntityShipAttachPayload lastBroadcast;
		/** Compteurs (tests, débogage). */
		public int corrections;
		public int rejectedClaims;
		public int acceptedClaims;
		/** Pas refusés faute de place dans le seau de pas (1.H2). */
		public int budgetRefusals;
		/** Revendications reportées à la fin du tick (une par tick, 1.H2 ; pas après un pas du même tick). */
		public int deferredClaims;
		/** Détachements au contact d'un obstacle (balayage du placement, 1.H2). */
		public int obstructions;
		/** Recherches de la place où un bloc du monde retient le joueur à bord ({@link #heldFeet} ; tests de coût). */
		public int heldSearches;
		/**
		 * Balayages refusés (seau de balayage vide, plafond, vaisseau téléporté depuis le {@code poseTick}) : revendication refusée,
		 * ou détachement ramené à la pose courante (1.H2, quatrième passage).
		 */
		public int sweepRefusals;
		/** Restaurations à bord refusées : place hors d'atteinte depuis le vaisseau (1.H2, quatrième passage). */
		public int unsafeRestores;
		public int forcedDetaches;
		/** Téléportations serveur du joueur (mixin C3c), dont celles reçues pendant l'attache. */
		public int teleports;
		public int teleportsWhileAttached;
		public @Nullable Reason lastForcedReason;
		/** Restauration après reconnexion en attente du vaisseau (ancre), depuis ce tick, abandonnée après ce délai. */
		@Nullable ShipAnchor restore;
		long restoreSince;
		int restoreTimeout = AttachSettings.restoreTimeout;
		/** Ticks déjà attendus pour cette ancre avant la reconnexion ({@link ShipAnchor#waited}) : comptés dans le délai. */
		int restoreWaited;
		/** Condition revue sur le vaisseau chargé avant l'attache (réapparition), et suite en cas de refus ; null : aucune. */
		@Nullable Predicate<ShipEntity> restoreGuard;
		@Nullable Runnable restoreDenied;
		/** Restauration à distance ({@link RemoteRestore}, cinquième passage) ; null : vaisseau attendu près du joueur, à l'ancre. */
		@Nullable RemoteRestore remote;
		/**
		 * Point d'attente d'une restauration protégée ({@link RemoteRestore#shielded}) et son niveau, tant que le bouclier tient ; null :
		 * pas de bouclier, ou levé (première action du joueur, ou éloigné du point, {@link #isShieldedWait}).
		 */
		@Nullable Vec3 shieldPoint;
		@Nullable ResourceKey<Level> shieldLevel;
		/** Vrai pendant la téléportation de la restauration (elle ne l'annule pas). */
		boolean restoring;
		/** Attache à faire en fin de tick : sortie d'un poste de pilotage, debout dans le vaisseau. */
		@Nullable PendingExit pendingExit;
		/** Non attaché, face aux coques en mouvement (1.H2, sixième passage, {@link HullGuard}) : vues, poses jugées, seau. */
		final HullView hullView = new HullView();
		/** Déplacements vanilla refusés par le garde des coques (nouveau contact avec une coque en mouvement à la pose vue). */
		public int hullRefusals;
		/** Poussées du garde des coques (rejeu à l'arrêt, fin de tick d'un client muet), avec téléportation du client. */
		public int hullPushes;
		/** Fins de tick où le joueur restait dans une coque sans sortie libre à {@link AttachSettings#hullPinnedReach} blocs. */
		public int hullPinned;
		/** Fins de tick où le joueur était écrasé par une coque (huitième passage, {@link HullGuard#crushTick}) : dégâts, sauf un tick isolé. */
		public int hullCrushTicks;
		/** Fins de tick de suite dans une coque sans sortie, dégâts ou non ; 0 : libre. */
		int crushStreak;
		/** Place où cet écrasement a commencé, celle de sa monture s'il est en selle ({@link SafeArrival#leaveCrush}). */
		@Nullable Vec3 crushAt;
		/** Ce qui a amené le joueur non attaché là où il est ({@link SafeArrival}) ; null : attaché, ou rien de connu. */
		SafeArrival.@Nullable Mark arrival;
		/** Tick à partir duquel une nouvelle recherche de place est permise ({@link SafeArrival}). */
		long nextRescue = Long.MIN_VALUE;
		/** Même tick, pour un joueur coincé sous la coque d'un autre, armes coupées ({@link SafeArrival#release}). */
		long nextRelease = Long.MIN_VALUE;
		/** Tick à partir duquel une nouvelle ligne INFO sur un joueur replacé est permise ({@link SafeArrival}). */
		long nextArrivalNote = Long.MIN_VALUE;
		/** Vrai pendant la téléportation d'un joueur replacé par {@link SafeArrival} (elle n'est pas une arrivée). */
		boolean rescuing;
		/** Position avant la téléportation en cours (tête du mixin C3c). */
		@Nullable Vec3 teleportFrom;
		/** Vraiment téléporté (ni correction, ni replacé) depuis la dernière fin de tick. */
		boolean teleported;
		/**
		 * Téléporté dans la coque d'un autre équipage qui l'écrasait déjà ({@link SafeArrival#leaveCrush}) : une recherche de place lui
		 * reste, sans dégâts jusqu'à ce tick exclu. {@link SafeArrival#NO_ESCAPE} : aucune.
		 */
		long escapeUntil = SafeArrival.NO_ESCAPE;
		/** Sortie d'un joueur détaché par une téléportation alors que sa boîte droite mordait un bloc ({@link #afterTeleport}) ; null : aucune. */
		@Nullable WedgeExit wedgeExit;
		/** Joueur replacé hors d'une coque ({@link SafeArrival}). */
		public int arrivalRescues;
		/** Recherches d'une place à bord autour d'un point, pour ce joueur ({@link SafeArrival} ; tests du budget). */
		public int arrivalSearches;
		/** Verdicts de {@link UnarmedCrush} sur les vaisseaux qui le coincent, gardés quelques ticks. */
		final List<UnarmedCrush.Verdict> crushVerdicts = new ArrayList<>(0);
		/** Fins de tick où il était coincé sans dégâts, armes coupées ({@link UnarmedCrush}). */
		public int sparedCrushTicks;
		/** Responsables cherchés pour ces verdicts (tests). */
		public int crushVerdictCount;
		/** Tick de la dernière fin de tick coincé dans une coque, dégâts ou non ({@link HullGuard#crushTick}). */
		long lastCrushTick = Long.MIN_VALUE / 2;

		/** Dernière imposition envoyée (le client renvoie la plus grande vue). */
		public int serverSeq() {
			return serverSeq;
		}

		/** {@code poseTick} retenu du dernier pas accepté, ou NaN (tests). */
		public double lastPoseTick() {
			return lastPoseTick;
		}

		public int lastClientSeq() {
			return lastClientSeq;
		}
	}

	/**
	 * Sortie de poste à attacher : vaisseau, pieds et regard locaux ; tick du niveau et compteur des téléportations de la session à la
	 * programmation (contre-revue du treizième passage, I1 : seule la téléportation de la descente doit suivre).
	 */
	record PendingExit(int shipId, Vec3 feet, float yaw, float pitch, long tick, int teleports) {
	}

	/** Place retenue d'une restauration : verdict ; pieds et regard locaux si {@link CarrySweep.Restore#SAFE}. */
	public record RestorePlace(CarrySweep.Restore verdict, Vec3 feet, float yaw, float pitch) {
		public static RestorePlace of(CarrySweep.Restore verdict) {
			return new RestorePlace(verdict, Vec3.ZERO, 0.0F, 0.0F);
		}
	}

	/** Recherche de la place d'une restauration sur le vaisseau chargé ({@code load} : chunks manquants chargés sur le champ). */
	@FunctionalInterface
	public interface PlaceFinder {
		RestorePlace find(ServerPlayer player, ShipEntity ship, boolean load);
	}

	/**
	 * Restauration à distance (audit du 2026-12-05, 1.H2, cinquième passage) : le vaisseau est attendu dans le niveau {@code level},
	 * près de {@code shipPosition} (registre, ou pose d'arrivée d'une transition), chargé par un ticket ({@link #RESTORE_TICKET}) sans
	 * que le joueur s'y rende ; le joueur n'y est téléporté qu'une fois une place jugée sûre. {@code finder} : place à bord (null :
	 * l'ancre) ; {@code refused} : suite d'un refus, après la fin de l'attente (null : message, le joueur reste où il est) ;
	 * {@code shielded} : le joueur attend au point d'apparition du monde (réapparition) et y est protégé des dégâts, jusqu'à sa première
	 * action ou qu'il s'éloigne du point ({@link #isShieldedWait}, contre-revue du cinquième passage, M5).
	 */
	public record RemoteRestore(ResourceKey<Level> level, Vec3 shipPosition, @Nullable PlaceFinder finder, @Nullable Runnable refused,
		boolean shielded) {
		RemoteRestore movedTo(ResourceKey<Level> destination, Vec3 position) {
			return new RemoteRestore(destination, position, finder, refused, shielded);
		}
	}

	/**
	 * Chargement (sans simulation) autour d'un vaisseau qu'une restauration à distance attend, renouvelé à chaque tick d'attente ; puis
	 * autour de celui où un joueur vient d'être attaché, le temps que ses propres tickets arrivent ({@link #serverAttach}).
	 */
	public static final TicketType RESTORE_TICKET = Registry.register(BuiltInRegistries.TICKET_TYPE, SpaceCraft.id("restore"),
		new TicketType(100L, TicketType.FLAG_LOADING));
	/** Rayon (chunks) du ticket d'une restauration à distance : le chunk du vaisseau et ses voisins sont complets, ses entités lues. */
	private static final int RESTORE_TICKET_RADIUS = 2;
	/** Phase des écouteurs d'action qui lèvent le bouclier d'une attente ({@link #isShieldedWait}) : avant ceux qui refusent l'action. */
	private static final Identifier SHIELD_PHASE = SpaceCraft.id("restore_shield");
	/** Éloignement (carré, blocs) du point d'attente qui lève le bouclier. */
	private static final double SHIELD_RANGE_SQR = 1.0;

	/** Point de détachement (repère du vaisseau quitté) : départ de la continuité d'une revendication qui suit (1.H2). */
	record DetachMark(int shipId, Vec3 feet, long tick) {
	}

	/** Détaché par une téléportation, boîte droite dans un bloc : position d'alors {@code from}, place libre {@code to}, tick. */
	record WedgeExit(Vec3 from, Vec3 to, long tick) {
	}

	private static final Map<UUID, Session> SESSIONS = new HashMap<>();

	private ServerShipAttachments() {
	}

	public static void register() {
		ServerPlayNetworking.registerGlobalReceiver(ShipLocalMovePayload.TYPE, (payload, context) -> onLocalMove(context.player(), payload));
		ServerPlayNetworking.registerGlobalReceiver(ShipViewPayload.TYPE, (payload, context) -> HullGuard.onView(context.player(), payload));
		ServerTickEvents.END_LEVEL_TICK.register(ServerShipAttachments::endLevelTick);
		ServerTickEvents.END_SERVER_TICK.register(ShipBreakTracker::tick);
		// Les observateurs qui commencent à suivre un joueur attaché reçoivent son état (sinon ils le verraient flotter).
		EntityTrackingEvents.START_TRACKING.register((entity, observer) -> {
			if (entity instanceof ServerPlayer player && ShipAttachable.isAttached(player)
				&& ServerPlayNetworking.canSend(observer, EntityShipAttachPayload.TYPE)) {
				ServerPlayNetworking.send(observer, broadcastPayload(player, ShipAttachable.of(player)));
			}
		});
		// Arrivée : un joueur sauvegardé à bord (ancre) attend que son vaisseau soit chargé pour y être restauré.
		ServerPlayerEvents.JOIN.register(ServerShipAttachments::onJoin);
		SafeArrival.register();
		// Départ du joueur (thread serveur, avant sa sauvegarde, ancre comprise) : sa session n'a plus d'objet. Une restauration en
		// attente laisse son attente dans l'ancre (M6) : une reconnexion en boucle ne relance pas le délai, ni le ticket qui va avec.
		ServerPlayerEvents.LEAVE.register(ServerShipAttachments::leave);
		// Mémoires de l'écrasement des joueurs partis (dixième passage) : rien ne passe d'un monde à l'autre.
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> CrushArchive.clear());
		// Bouclier de l'attente au point d'apparition (M5) : levé à la première action du joueur, comme l'invulnérabilité vanilla tant
		// que le client n'a pas chargé le monde. Une attaque portée sous le bouclier est annulée ; les autres actions ont lieu, sans
		// bouclier. Phase d'avance : une action refusée par un autre écouteur le lève aussi.
		AttackEntityCallback.EVENT.addPhaseOrdering(SHIELD_PHASE, Event.DEFAULT_PHASE);
		AttackEntityCallback.EVENT.register(SHIELD_PHASE, (player, level, hand, entity, hit) ->
			actedUnderShield(player, "attaque") ? InteractionResult.FAIL : InteractionResult.PASS);
		UseItemCallback.EVENT.addPhaseOrdering(SHIELD_PHASE, Event.DEFAULT_PHASE);
		UseItemCallback.EVENT.register(SHIELD_PHASE, (player, level, hand) -> passAfter(player, "objet utilisé"));
		UseBlockCallback.EVENT.addPhaseOrdering(SHIELD_PHASE, Event.DEFAULT_PHASE);
		UseBlockCallback.EVENT.register(SHIELD_PHASE, (player, level, hand, hit) -> passAfter(player, "bloc utilisé ou posé"));
		UseEntityCallback.EVENT.addPhaseOrdering(SHIELD_PHASE, Event.DEFAULT_PHASE);
		UseEntityCallback.EVENT.register(SHIELD_PHASE, (player, level, hand, entity, hit) -> passAfter(player, "entité utilisée"));
		AttackBlockCallback.EVENT.addPhaseOrdering(SHIELD_PHASE, Event.DEFAULT_PHASE);
		AttackBlockCallback.EVENT.register(SHIELD_PHASE, (player, level, hand, pos, direction) -> passAfter(player, "bloc frappé"));
		PlayerBlockBreakEvents.BEFORE.addPhaseOrdering(SHIELD_PHASE, Event.DEFAULT_PHASE);
		PlayerBlockBreakEvents.BEFORE.register(SHIELD_PHASE, (level, player, pos, state, blockEntity) -> {
			actedUnderShield(player, "bloc cassé");
			return true;
		});
		// Entités embarquées (P8, lot D) : objets et créatures, le serveur fait foi ; après les joueurs en fin de tick.
		CarriedEntities.register();
	}

	/**
	 * Départ du joueur (thread serveur, avant sa sauvegarde, ancre comprise) : sa session n'a plus d'objet ; les mémoires de
	 * l'écrasement de son garde sont gardées quelques minutes et rendues à son retour (dixième passage, B-1 : {@link CrushArchive}).
	 * Publique pour les tests (reconnexion simulée).
	 */
	public static void leave(ServerPlayer player) {
		ShipAttachment aboard = ShipAttachable.of(player);
		if (aboard != null && aboard.wedged) {
			// Sauvegardé debout dans un bloc du monde, il pourrait le traverser au retour si la restauration à bord échoue.
			Vec3 free = unwedged(player, shipOf(player), lastEye(player, aboard));
			player.setPos(free.x, free.y, free.z);
		}
		Session leaving = SESSIONS.remove(player.getUUID());
		ShipAnchor anchor = player.getAttached(ModAttachments.SHIP_ANCHOR);
		if (leaving != null && leaving.restore != null && anchor != null) {
			player.setAttached(ModAttachments.SHIP_ANCHOR, anchor.withWaited(restoreWaited(player, leaving)));
		}
		if (leaving != null) {
			CrushArchive.save(player, leaving.hullView);
		}
		ShipBreakTracker.forget(player.getUUID());
	}

	/** Session du joueur (créée à la demande). */
	public static Session session(ServerPlayer player) {
		return SESSIONS.computeIfAbsent(player.getUUID(), id -> new Session());
	}

	public static @Nullable Session existingSession(ServerPlayer player) {
		return SESSIONS.get(player.getUUID());
	}

	/** Vaisseau porteur d'un joueur attaché, ou null. */
	public static @Nullable ShipEntity shipOf(ServerPlayer player) {
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment == null) {
			return null;
		}
		ShipEntity ship = ShipManager.get(player.level()).byId(attachment.shipId);
		return ship == null || ship.isRemoved() ? null : ship;
	}

	/** Joueurs attachés à ce vaisseau. */
	public static List<ServerPlayer> attachedTo(ShipEntity ship) {
		List<ServerPlayer> result = new ArrayList<>();
		if (ship.level() instanceof ServerLevel level) {
			for (ServerPlayer player : level.players()) {
				ShipAttachment attachment = ShipAttachable.of(player);
				if (attachment != null && attachment.shipId == ship.getId()) {
					result.add(player);
				}
			}
		}
		return result;
	}

	/**
	 * Vrai si au moins un joueur est attaché à ce vaisseau (appelé à chaque tick du vaisseau). O(1) : instantané par niveau, refait au
	 * plus une fois par tick ou à chaque changement d'occupation ({@link AttachedShips}, audit du 2026-12-05, 5.H1).
	 */
	public static boolean hasAttached(ShipEntity ship) {
		return ship.level() instanceof ServerLevel level && AttachedShips.hasAttached(level, ship.getId());
	}

	// --- Réception -----------------------------------------------------------------------------

	/** Réception de {@link ShipLocalMovePayload} (thread serveur) ; public pour les tests, qui injectent des payloads. */
	public static void onLocalMove(ServerPlayer player, ShipLocalMovePayload move) {
		if (!move.isFinite()) {
			// Comme vanilla pour un paquet de position non fini.
			player.connection.disconnect(Component.translatable("multiplayer.disconnect.invalid_player_movement"));
			return;
		}
		Session session = session(player);
		if (move.clientSeq() < session.lastClientSeq || move.serverSeqSeen() < session.serverSeq) {
			// Antérieur à une imposition que le client n'avait pas encore vue : sans objet.
			return;
		}
		session.lastClientSeq = move.clientSeq();
		ShipAttachment attachment = ShipAttachable.of(player);
		if (move.isDetach()) {
			if (attachment != null) {
				detachFromClient(player, session, attachment, move);
			}
			return;
		}
		dispatch(player, session, attachment, move);
	}

	/**
	 * Pas ou revendication (payload déjà admis par les séquences) : vaisseau valide, puis revendication ou pas local. Quand le serveur
	 * contrôle les déplacements, une seule revendication par tick, et aucune après un pas du même tick, vaisseau inconnu compris : chaque
	 * refus a des suites ({@link DriftGuard#onRejected}, réponse au client).
	 */
	private static void dispatch(ServerPlayer player, Session session, @Nullable ShipAttachment attachment, ShipLocalMovePayload move) {
		if (attachment == null || attachment.shipId != move.shipId()) {
			long now = player.level().getGameTime();
			if ((session.lastClaimTick == now || attachment != null && attachment.unswept) && movementChecked(player)) {
				// Paquets groupés par le réseau, ou boucle d'un client modifié : la dernière transition est traitée à la fin du tick, avec toutes les
				// règles. Les pas qui la suivent portent son numéro : c'est sa place qui est jugée, pas la leur, plus loin.
				if (session.deferredClaim == null || session.deferredClaim.clientSeq() != move.clientSeq()) {
					session.deferredClaim = move;
					session.deferredClaims++;
				}
				return;
			}
			session.lastClaimTick = now;
		}
		ShipEntity ship = ShipManager.get(player.level()).byId(move.shipId());
		if (ship == null || ship.isRemoved() || ship.isUnreadable() || !isEligible(player) || move.feet().lengthSqr() > MAX_LOCAL_COORDINATE * MAX_LOCAL_COORDINATE) {
			if (attachment != null) {
				forceDetach(player, Reason.INVALID, true);
			} else {
				DriftGuard.onRejected(player, null, null);
				impose(player, session, ShipAttachStatePayload.Kind.REJECT, -1, Vec3.ZERO, 0.0F, 0.0F);
			}
			return;
		}
		if (attachment == null || attachment.shipId != ship.getId()) {
			claim(player, session, ship, move, attachment);
		} else {
			step(player, session, ship, attachment, move);
		}
	}

	/**
	 * Revendication d'attache (ou transfert vers un autre vaisseau) : {@link ShipMoveValidator#claim} à la pose du {@code poseTick}
	 * retenu ; quand le serveur contrôle les déplacements (1.H2) :
	 * <ul>
	 *   <li>une seule par tick, et pas après un pas du même tick, que seule la fin du tick balaiera contre les autres vaisseaux, le revendiqué
	 *       compris ({@link #dispatch}, {@link ShipAttachment#unswept}) : la suivante est reportée juste après ce balayage (le joueur n'est pas
	 *       renvoyé en arrière) ;</li>
	 *   <li>corps du joueur, droit dans le vaisseau, libre dans le monde aux pieds annoncés ({@link #clearOfTerrain}) ; sa boîte droite aussi, à
	 *       l'œil annoncé, sauf si le corps va jusque-là sans rien toucher ({@link CarrySweep#bodyBoards}) ;</li>
	 *   <li>chemin local, de la position serveur ramenée à la pose retenue jusqu'aux pieds annoncés, sans nouveau contact avec les
	 *       blocs du vaisseau, ou redressé sur le pont très penché qu'il touche ({@link #claimPath}) ;</li>
	 *   <li>juste après un détachement du même vaisseau, continuité locale depuis le point de détachement ({@link #reclaimPath}) ;</li>
	 *   <li>chemin du monde libre de sa position serveur au point où il sera placé ({@link CarrySweep}, autres vaisseaux depuis leur
	 *       pose au {@code poseTick}), sa longueur prise dans le seau de balayage ({@link #sweepAffordable}) ;</li>
	 *   <li>distance de l'œil serveur à l'œil annoncé, et chemin local d'une telle revendication, pris dans le seau de pas.</li>
	 * </ul>
	 * Créatif : ni monde libre, ni balayage, ni collisions des chemins locaux (comme le rejeu des pas).
	 */
	private static void claim(ServerPlayer player, Session session, ShipEntity ship, ShipLocalMovePayload move, @Nullable ShipAttachment previous) {
		boolean checked = movementChecked(player);
		long now = player.level().getGameTime();
		double poseTick = effectivePoseTick(player, session, ship, move.poseTick());
		ShipTransform pose = historicalPose(ship, poseTick);
		AABB bounds = AttachFrames.localBounds(ship);
		AABB box = AttachFrames.localBox(player, move.feet());
		Vec3 claimedEye = AttachFrames.eyeWorld(pose, move.feet(), player.getEyeHeight());
		Vec3 serverEye = player.getEyePosition();
		double pointSpeed = ship.poseHistory().pointVelocityPerTick(poseTick, claimedEye).length();
		// En jetpack comme en vol créatif, la zone suffit : pas d'appui exigé sous le joueur.
		boolean flying = player.getAbilities().flying || SuitService.jetpackUsable(player);
		boolean swept = sweepChecked(player);
		DetachMark mark = session.detachMark;
		boolean reclaim = checked && mark != null && mark.shipId() == ship.getId() && now - mark.tick() <= AttachSettings.reclaimWindow;
		double localPath = reclaim ? move.feet().distanceTo(mark.feet()) : 0.0;
		Vec3 placement = AttachFrames.worldPosition(ship.getTransform(), move.feet(), player.getEyeHeight());
		// Autres vaisseaux depuis la pose que voyait le client (un vaisseau amarré au porteur bouge avec lui) ; un transfert part de la
		// place courante du joueur, à la pose courante.
		double sweepFrom = previous == null ? poseTick : now;
		// Téléportation non confirmée (huitième passage, BL-3) : la position est au serveur, le client ne l'a pas encore ; refusée. En solo
		// aussi : acceptée, elle ramènerait le joueur d'où il vient d'être téléporté.
		boolean awaiting = ((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$awaitingPosition() != null;
		boolean upright = !swept || worldFree(player, claimedEye);
		boolean ok = !awaiting && bounds != null && ShipMoveValidator.claim(ship.getStorage(), bounds, box, claimedEye, serverEye, pointSpeed, flying)
			&& (upright || previous == null) && (!swept || clearOfTerrain(player, pose, move))
			&& (!checked || player.isCreative() || claimPath(player, ship, pose, claimStart(player, ship, pose, poseTick, serverEye, previous), move.feet(), previous != null))
			&& (!reclaim || reclaimPath(player, ship, mark, move.feet(), now));
		// Boîte droite dans un bloc du monde (vaisseau penché contre la roche) : un trajet qui en part ignorerait ce bloc. Pas de transfert.
		boolean unaffordable = previous != null && previous.wedged;
		ok = ok && !unaffordable;
		if (ok && swept) {
			unaffordable = !sweepAffordable(player, session, ship, poseTick, player.position(), placement);
			// Vaisseau penché contre la roche : la boîte droite y entrerait, le corps, droit dans le vaisseau, y tient peut-être.
			ok = !unaffordable && (upright && CarrySweep.clear(player, ship, player.position(), placement, sweepFrom)
				|| previous == null && CarrySweep.bodyBoards(player, ship, move.feet()));
		}
		ok = ok && (!checked || takeStepBudget(player, session, claimedEye.distanceTo(serverEye) + localPath));
		if (!ok) {
			session.rejectedClaims++;
			SpaceCraft.LOGGER.debug("Attache de {} au vaisseau {} refusée (œil annoncé {}, serveur {}{})", player.getScoreboardName(), ship.getId(),
				claimedEye, serverEye, reclaim ? ", juste après un détachement" : "");
			if (previous != null) {
				realign(session, previous);
			}
			if (previous != null && unaffordable) {
				// Transfert refusé sans balayage (seau de balayage vide, plafond, vaisseau téléporté depuis le poseTick) : rien ne dit
				// que le joueur a quitté le vaisseau précédent ; il y reste, à la place que le serveur lui connaît.
				impose(player, session, ShipAttachStatePayload.Kind.SERVER_ATTACH, previous.shipId, previous.feet, previous.yaw, previous.pitch);
				return;
			}
			if (previous != null) {
				// Transfert refusé : le joueur quitte le vaisseau précédent là où le serveur le tenait.
				ShipAttachable.set(player, null);
				player.removeAttached(ModAttachments.SHIP_ANCHOR);
				broadcast(player, EntityShipAttachPayload.detached(player.getId(), now));
				session.detachMark = new DetachMark(previous.shipId, previous.actualFeet(), now);
				if (swept) {
					Vec3 settled = CarrySweep.settle(player, player.position());
					player.setPos(settled.x, settled.y, settled.z);
				}
			}
			ShipEntity left = previous == null ? null : ShipManager.get(player.level()).byId(previous.shipId);
			DriftGuard.onRejected(player, ship, left == null ? null : velocityAboard(left, previous, player));
			impose(player, session, ShipAttachStatePayload.Kind.REJECT, ship.getId(), Vec3.ZERO, 0.0F, 0.0F);
			// Le client reprend la position que le serveur connaît (il s'était déjà déplacé dans le repère du vaisseau) ; pendant l'attente
			// d'une confirmation, à la confirmation (aucun nouvel identifiant, HullGuard#resync).
			HullGuard.resync(player);
			return;
		}
		if (previous == null && move.has(ShipLocalMovePayload.ON_GROUND) && player.fallDistance > 0.0) {
			// Atterrissage sur le vaisseau après une chute dans le monde.
			player.causeFallDamage(player.fallDistance, 1.0F, player.damageSources().fall());
		}
		player.resetFallDistance();
		ShipAttachment attachment = new ShipAttachment(ship.getId(), ship.getUUID(), move.feet(), move.yaw(), Mth.clamp(move.pitch(), -90.0F, 90.0F));
		// Vitesse locale inconnue tant qu'aucun pas n'a été accepté dans ce repère (1.H1 : jamais celle annoncée).
		apply(attachment, move, Vec3.ZERO);
		attachment.wedged = swept && !CarrySweep.uprightFree(player, ship, placement);
		ShipAttachable.set(player, attachment);
		HullGuard.onAttached(player);
		session.acceptedClaims++;
		session.pendingExit = null;
		session.restore = null;
		session.consecutiveCorrections = 0;
		session.lastPoseTick = poseTick;
		session.lastStepTick = now;
		session.realigned = false;
		session.localFall = 0.0;
		session.detachMark = null;
		resetFloating(session);
		clearVanillaFloating(player);
		player.stopFallFlying();
		// Chocs du personnage : l'élan monde devient la vitesse relative au vaisseau (pose que voyait le client).
		PlayerImpacts.onAttached(player, ship, pose, poseTick, move.feet());
		impose(player, session, ShipAttachStatePayload.Kind.CONFIRM, ship.getId(), move.feet(), move.yaw(), move.pitch());
		placeInWorld(player, ship, attachment, attachment.feet);
		SpaceCraft.LOGGER.debug("{} attaché au vaisseau {} en {}", player.getScoreboardName(), ship.getId(), move.feet());
	}

	/**
	 * Pas local d'un joueur déjà attaché à ce vaisseau : pas maximal et collisions ({@link ShipMoveValidator}), puis, quand le
	 * serveur contrôle les déplacements, seau de pas et limites du vaisseau (1.H2). La vitesse locale retenue est celle du pas
	 * accepté (1.H1).
	 */
	private static void step(ServerPlayer player, Session session, ShipEntity ship, ShipAttachment attachment, ShipLocalMovePayload move) {
		// Tick de pose retenu (P3 §11, 1.H2) avant de compter les ticks du pas : un tick futur est ramené au tick serveur, un tick
		// passé ne recule pas de plus de 3 ticks derrière le plus grand retenu ; l'écart est compté entre 1 et 5 ticks.
		double poseTick = effectivePoseTick(player, session, ship, move.poseTick());
		int ticks = Double.isNaN(session.lastPoseTick) ? 1 : Mth.clamp((int) Math.round(poseTick - session.lastPoseTick), 1, 5);
		boolean checkSpeed = movementChecked(player);
		boolean checkCollision = !player.isCreative() && !player.isSpectator();
		// Blocs du monde à la pose que voyait le client : même règle que sa physique ; la boîte de départ est jugée à la pose où elle a
		// été acceptée, ou là où un bloc du monde l'a retenue depuis.
		ShipTransform pose = historicalPose(ship, poseTick);
		StepStart start = stepStart(player, session, ship, attachment, pose, checkCollision && ShipMoveValidator.inReach(attachment.feet, move.feet()));
		ShipMoveValidator.Verdict verdict = ShipMoveValidator.move(ship.getStorage(), new ShipWorldShapes(player.level(), pose), start.world(),
			AttachFrames.localBox(player, start.feet()), contactHeight(player, move), start.feet(), move.feet(), attachment.onGround,
			player.maxUpStep(), ticks, checkSpeed, checkCollision);
		if (checkSpeed && verdict == ShipMoveValidator.Verdict.OK) {
			if (outOfBounds(player, ship, move.feet())) {
				// Hors des limites du vaisseau et de la marge : le joueur quitte le vaisseau là où il était encore accepté (le
				// client honnête se détache lui-même bien avant).
				SpaceCraft.LOGGER.warn("{} : pas annoncé hors des limites du vaisseau {} ({}), détaché", player.getScoreboardName(), ship.getId(),
					move.feet());
				forceDetach(player, Reason.OUT_OF_BOUNDS, ship, null, true);
				return;
			}
			if (!takeStepBudget(player, session, move.feet().distanceTo(start.feet()))) {
				// Seau de pas vide : trop de distance pour le temps écoulé, quel que soit le nombre de paquets.
				session.budgetRefusals++;
				verdict = ShipMoveValidator.Verdict.CORRECT;
			}
		}
		if (verdict != ShipMoveValidator.Verdict.OK) {
			session.consecutiveCorrections++;
			if (session.consecutiveCorrections > AttachSettings.maxCorrections) {
				SpaceCraft.LOGGER.warn("{} : {} pas refusés de suite à bord du vaisseau {}, détaché", player.getScoreboardName(),
					session.consecutiveCorrections, ship.getId());
				forceDetach(player, Reason.TOO_MANY_CORRECTIONS, ship, null, true);
				return;
			}
			long now = player.level().getGameTime();
			if (now - session.lastCorrectionTick >= AttachSettings.correctionCooldown) {
				session.lastCorrectionTick = now;
				session.corrections++;
				SpaceCraft.LOGGER.debug("{} : pas local refusé ({} → {}), correction", player.getScoreboardName(), attachment.feet, move.feet());
				realign(session, attachment);
				impose(player, session, ShipAttachStatePayload.Kind.CORRECTION, ship.getId(), attachment.feet, attachment.yaw, attachment.pitch);
			}
			// Chocs du personnage : le pas suivant partira d'un point périmé (ou corrigé), pas d'une vitesse d'un tick.
			PlayerImpacts.onCorrected(player);
			return;
		}
		session.consecutiveCorrections = 0;
		session.lastPoseTick = poseTick;
		session.lastStepTick = player.level().getGameTime();
		// Reparti de sa place tenue ({@link #realign}) : ce pas rattrape le retard de son client, ce n'est ni une vitesse ni une chute.
		boolean resumed = session.realigned;
		session.realigned = false;
		Vec3 delta = move.feet().subtract(start.feet());
		boolean onGround = move.has(ShipLocalMovePayload.ON_GROUND);
		// Chute locale, dégâts à l'atterrissage (comme vanilla : au-delà de 3 blocs, sauf vol créatif, en jetpack, ou dans le
		// régime des chocs du personnage, qui juge alors l'atterrissage).
		boolean carried = notFalling(player, ship, move.feet());
		if (onGround) {
			if (session.localFall > SAFE_FALL && !carried) {
				player.causeFallDamage(session.localFall, 1.0F, player.damageSources().fall());
			}
			session.localFall = 0.0;
		} else if (carried) {
			session.localFall = 0.0;
		} else if (delta.y < 0.0 && !resumed) {
			if (session.localFall == 0.0) {
				session.fallTop = AttachFrames.worldPosition(pose, start.feet(), player.getEyeHeight()).y;
			}
			session.localFall -= delta.y;
		}
		Vec3 previousFeet = start.feet();
		// Vitesse locale connue du serveur (1.H1) : le pas accepté, rapporté aux ticks client qu'il couvre.
		apply(attachment, move, resumed ? Vec3.ZERO : delta.scale(1.0 / ticks));
		attachment.unswept = sweepChecked(player);
		if (resumed) {
			PlayerImpacts.onCorrected(player);
		} else {
			PlayerImpacts.onLocalStep(player, ship, previousFeet, move.feet());
		}
		player.checkMovementStatistics(delta.x, delta.y, delta.z);
		playStepSoundForOthers(player, ship, attachment, delta);
		if (move.has(ShipLocalMovePayload.JUMPED)) {
			// Recopie de ServerPlayer#jumpFromGround (statistique et faim).
			player.awardStat(Stats.JUMP);
			player.causeFoodExhaustion(player.isSprinting() ? 0.2F : 0.05F);
		}
		player.resetLastActionTime();
	}

	/** À bord, aux pieds {@code feet} : vol, jetpack, régime des chocs, échelle, chute lente ou lévitation, comme vanilla. */
	private static boolean notFalling(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		return player.getAbilities().flying || SuitService.jetpackUsable(player) || PlayerImpacts.owns(player)
			|| ShipLocalMotion.onClimbable(ship.getStorage(), feet) || player.hasEffect(MobEffects.SLOW_FALLING) || player.hasEffect(MobEffects.LEVITATION);
	}

	/**
	 * Le joueur, rendu au monde, tombait à bord (docs/TRAVERSEE_DESIGN.md) : la chute vanilla continue de la hauteur descendue à la fois dans
	 * le vaisseau et dans le monde. Un vaisseau qui monte sous lui, qui descend avec lui ou qui est retourné ne le fait pas tomber.
	 */
	private static void handOverFall(ServerPlayer player, Session session, ShipEntity ship, ShipTransform pose, Vec3 feet) {
		double fallen = Math.min(session.localFall * pose.toWorldDir(new Vec3(0.0, 1.0, 0.0)).y, session.fallTop - player.getY());
		session.localFall = 0.0;
		if (fallen > 0.0 && !notFalling(player, ship, feet) && !PlayerImpacts.drifting(player, null, null)) {
			player.fallDistance = Math.max(player.fallDistance, fallen);
		}
	}

	/**
	 * Bruits de pas d'un joueur attaché, pour les autres joueurs (le client joue les siens) : vanilla les déclenche dans
	 * {@code Entity#move}, que le serveur n'exécute pas pour un joueur attaché ; le bloc porteur est celui du vaisseau.
	 */
	private static void playStepSoundForOthers(ServerPlayer player, ShipEntity ship, ShipAttachment attachment, Vec3 delta) {
		if (!attachment.onGround || player.isSilent() || player.isShiftKeyDown()) {
			return;
		}
		attachment.stepDistance += (float) delta.horizontalDistance() * 0.6F;
		if (attachment.stepDistance < attachment.nextStep) {
			return;
		}
		attachment.nextStep = attachment.stepDistance + 1.0F;
		BlockPos support = ShipLocalCollider.supportingBlock(ship.getStorage(), AttachFrames.localBox(player, attachment.feet), attachment.feet);
		if (support != null) {
			SoundType sound = ship.getBlockState(support).getSoundType();
			player.level().playSound(player, player.getX(), player.getY(), player.getZ(), sound.getStepSound(), SoundSource.PLAYERS,
				sound.getVolume() * 0.15F, sound.getPitch());
		}
	}

	/**
	 * Applique un pas accepté (ou une revendication) : pieds, regard et drapeaux annoncés ; la vitesse locale est
	 * {@code velocity}, établie par le serveur (audit du 2026-12-05, 1.H1), jamais celle annoncée par le client, qui ferait
	 * hériter flèches et lances d'une vitesse fictive.
	 */
	private static void apply(ShipAttachment attachment, ShipLocalMovePayload move, Vec3 velocity) {
		attachment.feet = move.feet();
		attachment.velocity = clampSpeed(velocity);
		attachment.yaw = move.yaw();
		attachment.pitch = Mth.clamp(move.pitch(), -90.0F, 90.0F);
		attachment.onGround = move.has(ShipLocalMovePayload.ON_GROUND);
		attachment.horizontalCollision = move.has(ShipLocalMovePayload.HORIZONTAL_COLLISION);
		attachment.minorHorizontalCollision = move.has(ShipLocalMovePayload.MINOR_HORIZONTAL_COLLISION);
	}

	/**
	 * Détachement annoncé par le client : position et élan calculés avec la pose qu'il voyait. Quand le serveur contrôle les
	 * déplacements (1.H2), le point de départ est aussi balayé dans le repère du monde depuis le dernier placement
	 * ({@link CarrySweep}, déplacement local nul compris, toute la distance) : bloqué, le joueur part du point du contact, et le
	 * client est corrigé. Un balayage plus long que le seau de balayage ou le plafond ({@link #sweepAffordable}) n'est pas fait :
	 * le joueur part de la pose courante (balayée depuis le dernier placement, un tick au plus).
	 */
	private static void detachFromClient(ServerPlayer player, Session session, ShipAttachment attachment, ShipLocalMovePayload move) {
		ShipEntity ship = ShipManager.get(player.level()).byId(attachment.shipId);
		ShipAttachable.set(player, null);
		boolean corrected = false;
		if (ship != null && !ship.isRemoved()) {
			double poseTick = effectivePoseTick(player, session, ship, move.poseTick());
			ShipTransform pose = historicalPose(ship, poseTick);
			ShipTransform heard = pose;
			// Le point de départ annoncé est validé comme un pas ordinaire (seau de pas et limites compris) ; sinon on part du
			// dernier point accepté.
			boolean checkSpeed = movementChecked(player);
			boolean checkCollision = !player.isCreative() && !player.isSpectator();
			boolean teleported = teleportedSincePlacement(ship, attachment);
			if (teleported) {
				restart(session, attachment);
			}
			StepStart start = stepStart(player, session, ship, attachment, pose, checkCollision && ShipMoveValidator.inReach(attachment.feet, move.feet()));
			ShipMoveValidator.Verdict verdict = ShipMoveValidator.move(ship.getStorage(), new ShipWorldShapes(player.level(), pose), start.world(),
				AttachFrames.localBox(player, start.feet()), contactHeight(player, move), start.feet(), move.feet(), attachment.onGround,
				player.maxUpStep(), 1, checkSpeed, checkCollision);
			boolean accepted = verdict == ShipMoveValidator.Verdict.OK && (!checkSpeed || !outOfBounds(player, ship, move.feet())
				&& takeStepBudget(player, session, move.feet().distanceTo(start.feet())));
			// Vaisseau téléporté : seule l'arrivée sera jugée, celle de sa place, pas d'un pas qu'aucun balayage ne verra.
			Vec3 feet = accepted && !(teleported && sweepChecked(player)) ? move.feet() : attachment.feet;
			Vec3 target = leavingFeet(player, ship, pose, feet);
			if (sweepChecked(player) && attachment.lastPlacedPosition != Vec3.ZERO
				&& !sweepAffordable(player, session, ship, poseTick, attachment.lastPlacedPosition, target)) {
				// Balayage trop long, seau vide ou vaisseau téléporté depuis : départ à la pose courante, client corrigé.
				poseTick = player.level().getGameTime();
				pose = ship.getTransform();
				target = leavingFeet(player, ship, pose, feet);
			}
			Vec3 placed = sweptPlacement(player, ship, attachment, pose, feet, target);
			corrected = !placed.equals(target) || pose != heard;
			Vec3 eye = placed.add(0.0, player.getEyeHeight(), 0.0);
			feet = AttachFrames.feetFromEye(pose, eye, player.getEyeHeight());
			Vec3 pointVelocity = ship.poseHistory().pointVelocityPerTick(poseTick, eye);
			// Élan local annoncé (le client garde le sien) : il ne sert ici qu'à l'attente de l'anticheat vanilla, bornée au pas
			// maximal quand le serveur contrôle les déplacements (un pas plus rapide aurait été refusé à bord).
			Vec3 local = checkSpeed ? clampLength(move.velocity(), AttachSettings.maxStepPerTick) : clampSpeed(move.velocity());
			Vec3 velocity = pointVelocity.add(pose.toWorldDir(local));
			player.setPos(placed.x, placed.y, placed.z);
			followAwaitingTeleport(player);
			player.setDeltaMovement(velocity);
			player.level().getChunkSource().move(player);
			PlayerImpacts.onDetached(player, ship, pose, poseTick, feet, attachment.held ? attachment.placedMotion : null);
			// Élan gardé : celui du dernier pas accepté à bord, pas celui qu'annonce le client.
			DriftGuard.onDetached(player, ship, pointVelocity.add(pose.toWorldDir(attachment.velocity)), false);
			handOverFall(player, session, ship, pose, feet);
			session.detachMark = new DetachMark(ship.getId(), feet, player.level().getGameTime());
			// Coques en mouvement (1.H2, huitième passage, BL-1) : la place vaut au tick de la pose qui a servi au placement : la pose
			// retenue si le joueur y est placé ; maintenant s'il a été placé ailleurs (balayage arrêté entre le dernier placement, à la
			// pose courante, et la cible) ou que le serveur a remplacé la pose ({@code poseTick} vaut alors déjà maintenant).
			HullGuard.seed(player, ship, corrected ? player.level().getGameTime() : poseTick, attachment.placedFeet());
		} else {
			PlayerImpacts.onDetached(player, null, null, 0.0, attachment.actualFeet(), null);
			DriftGuard.onDetached(player, null, null, false);
		}
		endTransition(player);
		broadcast(player, EntityShipAttachPayload.detached(player.getId(), player.level().getGameTime()));
		if (corrected) {
			// Départ balayé : le client, qui se croit plus loin, reprend la position du serveur.
			player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
		}
		SafeArrival.mark(player, SafeArrival.Cause.DETACHED, null, ship != null ? SafeArrival.Aboard.last(ship, attachment) : null);
		SpaceCraft.LOGGER.debug("{} détaché du vaisseau {} (client) en {}", player.getScoreboardName(), attachment.shipId, player.position());
	}

	// --- Impositions ---------------------------------------------------------------------------

	/**
	 * Détachement imposé par le serveur. Avec {@code placeAtShip}, le joueur est d'abord placé au point courant du
	 * vaisseau avec l'élan de ce point ; sinon (téléportation imminente) sa position est laissée telle quelle.
	 */
	public static void forceDetach(ServerPlayer player, Reason reason, boolean placeAtShip) {
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment != null) {
			forceDetach(player, reason, placeAtShip ? ShipManager.get(player.level()).byId(attachment.shipId) : null);
		}
	}

	/** Vitesse dans le monde (blocs/tick) d'un joueur à bord : celle du point du vaisseau, plus la sienne. */
	private static Vec3 velocityAboard(ShipEntity ship, ShipAttachment attachment, ServerPlayer player) {
		ShipTransform pose = ship.getTransform();
		return AttachFrames.pointVelocityPerTick(ship, pose, AttachFrames.eyeWorld(pose, attachment.actualFeet(), player.getEyeHeight()))
			.add(pose.toWorldDir(attachment.velocity));
	}

	/** Détachement imposé, placé au point courant de {@code placeAt} (vaisseau en cours de retrait compris) s'il est donné. */
	public static void forceDetach(ServerPlayer player, Reason reason, @Nullable ShipEntity placeAt) {
		forceDetach(player, reason, placeAt, null, false);
	}

	/**
	 * Détachement imposé. Placé (si {@code placeAt} est donné) aux pieds monde {@code placement}, ou au point courant du vaisseau
	 * balayé depuis le dernier placement quand le serveur contrôle les déplacements (1.H2 : un détachement imposé ne fait pas
	 * traverser un mur) ; la position est renvoyée au client si le balayage l'a changée, ou toujours avec {@code correct}.
	 */
	private static void forceDetach(ServerPlayer player, Reason reason, @Nullable ShipEntity placeAt, @Nullable Vec3 placement, boolean correct) {
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment == null) {
			return;
		}
		ShipEntity ship = placeAt != null && placeAt.getId() == attachment.shipId ? placeAt : null;
		ShipAttachable.set(player, null);
		Session session = session(player);
		long now = player.level().getGameTime();
		boolean corrected = correct;
		if (ship != null) {
			ShipTransform pose = ship.getTransform();
			if (teleportedSincePlacement(ship, attachment)) {
				restart(session, attachment);
			}
			Vec3 held = attachment.actualFeet();
			Vec3 target = AttachFrames.worldPosition(pose, held, player.getEyeHeight());
			Vec3 placed = placement != null ? settled(player, placement) : sweptPlacement(player, ship, attachment, pose, held, target);
			corrected |= !placed.equals(target);
			Vec3 eye = placed.add(0.0, player.getEyeHeight(), 0.0);
			Vec3 feet = AttachFrames.feetFromEye(pose, eye, player.getEyeHeight());
			Vec3 velocity = AttachFrames.pointVelocityPerTick(ship, pose, eye).add(pose.toWorldDir(attachment.velocity));
			player.setPos(placed.x, placed.y, placed.z);
			player.setDeltaMovement(velocity);
			player.level().getChunkSource().move(player);
			PlayerImpacts.onDetached(player, ship, pose, now, feet, attachment.held ? attachment.placedMotion : null);
			DriftGuard.onDetached(player, ship, velocity, true);
			handOverFall(player, session, ship, pose, feet);
			session.detachMark = new DetachMark(ship.getId(), feet, now);
		} else {
			PlayerImpacts.onDetached(player, null, null, 0.0, attachment.actualFeet(), null);
			// Téléporté : le client quitte ce vaisseau avec son élan, et ses amortisseurs le suivent encore s'il arrive à portée.
			ShipEntity left = ShipManager.get(player.level()).byId(attachment.shipId);
			DriftGuard.onDetached(player, left, left == null ? null : velocityAboard(left, attachment, player), true);
			if (attachment.wedged && player.isAlive() && !player.isPassenger() && !CarrySweep.uprightFree(player, null, player.position())) {
				// Laissé à sa position, sa boîte droite dans un bloc du monde : la physique vanilla l'y laisserait passer.
				Vec3 from = player.position();
				Vec3 free = unwedged(player, left, lastEye(player, attachment));
				player.setPos(free.x, free.y, free.z);
				if (reason == Reason.TELEPORT) {
					session.wedgeExit = new WedgeExit(from, free, now);
				} else {
					corrected = true;
				}
			}
		}
		// Placé au point du vaisseau ou laissé à sa position (dernier placement à bord) : une téléportation encore en attente y
		// tombera, avant que le garde des coques note sa cible.
		followAwaitingTeleport(player);
		// Coques en mouvement (1.H2, huitième passage, BL-1) : placé au point courant du vaisseau (ou laissé à sa position, portée
		// jusqu'à maintenant), la place vaut maintenant ; un vaisseau en mouvement qui la recouvre en sort le joueur.
		HullGuard.seed(player, ship, now, attachment.placedFeet());
		session.forcedDetaches++;
		session.lastForcedReason = reason;
		impose(player, session, ShipAttachStatePayload.Kind.FORCED_DETACH, attachment.shipId, Vec3.ZERO, 0.0F, 0.0F);
		endTransition(player);
		broadcast(player, EntityShipAttachPayload.detached(player.getId(), now));
		if (corrected) {
			// Le client se détache là où il se voit : il reprend la position du serveur.
			player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
		}
		ShipEntity left = placeAt != null ? placeAt : ShipManager.get(player.level()).byId(attachment.shipId);
		SafeArrival.mark(player, SafeArrival.Cause.DETACHED, reason, left != null ? SafeArrival.Aboard.last(left, attachment) : null);
		SpaceCraft.LOGGER.debug("{} détaché du vaisseau {} : {}", player.getScoreboardName(), attachment.shipId, reason);
	}

	/**
	 * Attache imposée par le serveur (sortie de poste, reconnexion, scission) : le joueur est placé au point local
	 * donné, le client en est informé ({@code SERVER_ATTACH}). Les pieds doivent être libres (vérifié ici).
	 */
	public static boolean serverAttach(ServerPlayer player, ShipEntity ship, Vec3 feet, float yaw, float pitch) {
		return serverAttach(player, ship, feet, yaw, pitch, Vec3.ZERO, false);
	}

	/**
	 * Attache imposée avec une vitesse locale et un état « au sol » repris (transition orbitale : le joueur garde son
	 * mouvement dans le repère du vaisseau).
	 */
	public static boolean serverAttach(ServerPlayer player, ShipEntity ship, Vec3 feet, float yaw, float pitch, Vec3 localVelocity, boolean onGround) {
		ShipAttachment attachment = imposeAttach(player, ship, feet, yaw, pitch, localVelocity, onGround);
		if (attachment == null) {
			return false;
		}
		// Vaisseau penché contre la roche : sa boîte droite y entre, son corps non.
		attachment.wedged = sweepChecked(player)
			&& !CarrySweep.uprightFree(player, ship, AttachFrames.worldPosition(ship.getTransform(), attachment.feet, player.getEyeHeight()));
		placeInWorld(player, ship, attachment, attachment.feet);
		return true;
	}

	/**
	 * Vaisseau {@code left} absorbé par {@code ship}, ou dont {@code ship} est un morceau : le joueur y continue son attache {@code from}, à sa
	 * place ({@link ShipAttachment#actualFeet}) dans le nouveau repère ({@code mapping} ; regard {@code yaw}, {@code pitch} déjà tourné). Il
	 * n'est pas déplacé : quand le serveur contrôle les déplacements, l'écart du recalage (0,6 bloc au plus) est balayé au placement suivant,
	 * comme tout mouvement du vaisseau ({@link #endLevelTick}). Faux si sa place n'y est pas libre.
	 */
	static boolean carryOver(ServerPlayer player, ShipEntity left, ShipEntity ship, ShipAttachment from, LocalMapping mapping, float yaw, float pitch) {
		Vec3 feet = mapping.apply(from.actualFeet());
		Vec3 velocity = mapping.applyDirection(from.velocity);
		if (!sweepChecked(player) || from.lastPlacedPose == null || from.lastPlacedFeet == null) {
			return serverAttach(player, ship, feet, yaw, pitch, velocity, from.onGround);
		}
		boolean teleported = teleportedSincePlacement(left, from);
		ShipAttachment attachment = imposeAttach(player, ship, feet, yaw, pitch, velocity, from.onGround);
		if (attachment == null) {
			return false;
		}
		attachment.continuePlacement(from, mapping, ship.teleportCount() - (teleported ? 1 : 0));
		player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(ship.getUUID(), attachment.actualFeet(), attachment.yaw, attachment.pitch));
		return true;
	}

	/** Attache imposée, sans placement dans le monde ({@link #serverAttach}, {@link #carryOver}) ; null si le joueur ou la place ne s'y prête pas. */
	private static @Nullable ShipAttachment imposeAttach(ServerPlayer player, ShipEntity ship, Vec3 feet, float yaw, float pitch, Vec3 localVelocity,
		boolean onGround) {
		if (!isEligible(player) || ship.isRemoved()) {
			return null;
		}
		if (!ShipLocalCollider.isFree(ship.getStorage(), AttachFrames.localBox(player, feet))) {
			// Enfoncé de moins que le jeu de contact, que ses pas admettent : sorti d'autant. Plus : occupé.
			Vec3 out = outOfSlack(player, ship, feet);
			if (out == null) {
				return null;
			}
			feet = out;
		}
		ShipAttachment attachment = new ShipAttachment(ship.getId(), ship.getUUID(), feet, yaw, Mth.clamp(pitch, -90.0F, 90.0F));
		attachment.velocity = clampSpeed(localVelocity);
		attachment.onGround = onGround;
		ShipAttachable.set(player, attachment);
		HullGuard.onAttached(player);
		Session session = session(player);
		session.consecutiveCorrections = 0;
		session.lastPoseTick = Double.NaN;
		session.lastStepTick = player.level().getGameTime();
		session.realigned = false;
		session.localFall = 0.0;
		resetFloating(session);
		clearVanillaFloating(player);
		player.resetFallDistance();
		player.stopFallFlying();
		PlayerImpacts.onServerAttached(player, ship);
		impose(player, session, ShipAttachStatePayload.Kind.SERVER_ATTACH, ship.getId(), feet, yaw, pitch);
		// Joueur venu d'ailleurs : ses tickets de chargement n'arrivent qu'un ou plusieurs ticks plus tard. Un vaisseau tout juste chargé
		// (une simple lecture de son chunk suffit, comme celle de vanilla à la réapparition) repartirait avant, et le joueur en tomberait.
		((ServerLevel) ship.level()).getChunkSource().addTicketWithRadius(RESTORE_TICKET, ship.chunkPosition(), RESTORE_TICKET_RADIUS);
		return attachment;
	}

	/** Pieds locaux {@code feet} sortis d'un recouvrement d'au plus deux fois le jeu de contact, ou null s'il est plus profond. */
	private static @Nullable Vec3 outOfSlack(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		double[] pushes = ShipLocalCollider.pushDistances(ship.getStorage(), AttachFrames.localBox(player, feet), 2.0 * AttachSettings.contactSlack);
		Direction best = null;
		for (Direction direction : Direction.values()) {
			if (pushes[direction.ordinal()] > 0.0 && (best == null || pushes[direction.ordinal()] < pushes[best.ordinal()])) {
				best = direction;
			}
		}
		if (best == null) {
			return null;
		}
		double push = pushes[best.ordinal()];
		Vec3 out = feet.add(best.getStepX() * push, best.getStepY() * push, best.getStepZ() * push);
		return ShipLocalCollider.isFree(ship.getStorage(), AttachFrames.localBox(player, out)) ? out : null;
	}

	/**
	 * Chute locale reprise par la physique ordinaire à bord (fin du régime des chocs du personnage, jetpack coupé dans la
	 * gravité d'un vaisseau) : au moins {@code height} blocs, la hauteur équivalente à l'élan vers le bas.
	 */
	public static void seedLocalFall(ServerPlayer player, double height) {
		Session session = session(player);
		session.localFall = Math.max(session.localFall, height);
		session.fallTop = player.getY() + session.localFall;
	}

	/**
	 * Téléportation faite (retour du mixin C3c) : ramené par elle là où sa boîte droite mordait un bloc (fruit de chorus sans destination), le
	 * joueur en est sorti.
	 */
	static void afterTeleport(ServerPlayer player) {
		Session session = existingSession(player);
		WedgeExit exit = session != null ? session.wedgeExit : null;
		if (exit == null) {
			return;
		}
		session.wedgeExit = null;
		if (exit.tick() == player.level().getGameTime() && player.position().distanceToSqr(exit.from()) < 1.0
			&& !CarrySweep.uprightFree(player, null, player.position())) {
			player.connection.teleport(exit.to().x, exit.to().y, exit.to().z, player.getYRot(), player.getXRot());
		}
	}

	/** Mixin C3c : une téléportation (commande, perle, portail, montée en selle…) détache d'abord, avant le paquet de position. */
	public static void onTeleport(ServerPlayer player) {
		Session session = session(player);
		session.teleports++;
		if (session.restore != null && !session.restoring) {
			// Téléporté ailleurs avant d'avoir retrouvé son vaisseau : plus de restauration.
			endRestore(player, session, true);
		}
		if (ShipAttachable.isAttached(player)) {
			session.teleportsWhileAttached++;
			forceDetach(player, Reason.TELEPORT, false);
		}
		// Après le détachement, qui a pu le sortir d'un bloc où sa boîte droite mordait.
		session.teleportFrom = player.position();
		HullGuard.onTeleport(player);
	}

	/**
	 * Mixin C3l (par C3c) : renvoi vanilla d'une téléportation non confirmée ({@code updateAwaitingTeleport}, plus de 20 ticks)
	 * d'un joueur attaché. Sa cible est le dernier placement à bord ({@link #followAwaitingTeleport}) : ce n'est pas une
	 * téléportation, rien n'est détaché ni rompu ; seul le compteur des téléportations (identifiant vanilla) avance.
	 */
	public static void onTeleportResent(ServerPlayer player) {
		session(player).teleports++;
	}

	/**
	 * Une téléportation vanilla en attente de confirmation (descente de siège suivie d'une attache, restauration, renvoi…) : sa
	 * cible suit la position que le mod vient d'imposer au joueur (placement à bord, point de détachement), pour que la
	 * confirmation tombe sur la position serveur en vigueur et non sur un point périmé (faille de la sortie de poste en vol :
	 * {@code EXTERNAL_MOVE}, puis traversée des blocs). Aucune cible n'est créée ni effacée : rien n'attend, rien ne change.
	 */
	static void followAwaitingTeleport(ServerPlayer player) {
		if (player.connection == null) {
			return;
		}
		ServerGamePacketListenerImplAccessor connection = (ServerGamePacketListenerImplAccessor) player.connection;
		if (connection.spacecraft$awaitingPosition() != null) {
			connection.spacecraft$setAwaitingPosition(player.position());
		}
	}

	/**
	 * Vaisseau retiré (supprimé, vidé, déchargé, désassemblé) : ses joueurs sont détachés avec la pose courante ; ses
	 * entités embarquées aussi, ou, s'il est seulement déchargé, figées en attendant son retour (P8, lot D).
	 */
	public static void onShipRemoved(ShipEntity ship) {
		for (ServerPlayer player : attachedTo(ship)) {
			forceDetach(player, Reason.SHIP_GONE, ship);
		}
		CarriedEntities.onShipRemoved(ship);
	}

	/**
	 * Envoie une décision au joueur. Toute décision qui change l'état du client fait avancer la séquence serveur : les
	 * payloads qu'il a envoyés avant de la voir sont alors ignorés. Une confirmation ne change rien chez lui : elle ne
	 * l'avance pas (sinon ses pas en vol pendant un aller-retour seraient perdus).
	 */
	private static void impose(ServerPlayer player, Session session, ShipAttachStatePayload.Kind kind, int shipId, Vec3 feet, float yaw, float pitch) {
		if (kind != ShipAttachStatePayload.Kind.CONFIRM) {
			session.serverSeq++;
		}
		if (ServerPlayNetworking.canSend(player, ShipAttachStatePayload.TYPE)) {
			ServerPlayNetworking.send(player, new ShipAttachStatePayload(session.serverSeq, session.lastClientSeq, shipId, kind, feet, yaw, pitch));
		}
	}

	/**
	 * Fin d'une transition vers le monde : l'anticheat vanilla repart de la position courante, avec un délai de grâce ;
	 * l'ancre de reconnexion n'a plus d'objet.
	 */
	private static void endTransition(ServerPlayer player) {
		player.removeAttached(ModAttachments.SHIP_ANCHOR);
		player.connection.resetPosition();
		player.connection.resetFlyingTicks();
		player.applyPostImpulseGraceTime(TRANSITION_GRACE_TICKS);
	}

	// --- Fin de tick ---------------------------------------------------------------------------

	/**
	 * Après le tick des entités (les vaisseaux ont bougé) : chaque joueur attaché est placé dans le monde avec la pose courante de son
	 * vaisseau, ou détaché si son état n'est plus valide ; puis la revendication reportée est traitée, depuis cette
	 * place à jour. Quand le serveur contrôle les déplacements, le placement est balayé depuis le précédent ({@link CarrySweep},
	 * 1.H2) : porté contre un bloc du monde, le joueur y est retenu à bord s'il a la place ({@link #heldFeet}) ; sinon, ou contre un autre
	 * vaisseau, il est détaché au point du contact ({@link Reason#OBSTRUCTED}).
	 */
	static void endLevelTick(ServerLevel level) {
		if (level.players().isEmpty()) {
			return;
		}
		for (ServerPlayer player : List.copyOf(level.players())) {
			endPlayerTick(player, level);
			Session existing = existingSession(player);
			if (existing != null && existing.deferredClaim != null) {
				ShipLocalMovePayload deferred = existing.deferredClaim;
				existing.deferredClaim = null;
				// Toujours la dernière transition du client, sans imposition depuis : elle vaut encore.
				if (deferred.clientSeq() == existing.lastClientSeq && deferred.serverSeqSeen() >= existing.serverSeq) {
					dispatch(player, existing, ShipAttachable.of(player), deferred);
				}
			}
		}
	}

	/**
	 * Fin de tick d'un joueur : sortie de poste ou restauration s'il n'est pas attaché, puis coques en mouvement sur un client muet
	 * ({@link HullGuard#endTick}) ; sinon placement (ou détachement).
	 */
	private static void endPlayerTick(ServerPlayer player, ServerLevel level) {
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment == null) {
			Session session = existingSession(player);
			if (session != null && session.pendingExit != null) {
				attachAfterSeatExit(player, session, level);
			}
			if (session != null && session.restore != null) {
				tryRestore(player, session, level);
			}
			HullGuard.endTick(player);
			HullGuard.crushTick(player);
			return;
		}
		Reason invalid = invalidReason(player, attachment);
		if (invalid != null) {
			forceDetach(player, invalid, invalid != Reason.EXTERNAL_MOVE && invalid != Reason.SHIP_GONE);
			return;
		}
		ShipEntity ship = ShipManager.get(level).byId(attachment.shipId);
		Session session = session(player);
		Reason floating = movementChecked(player) ? floatingReason(player, session, ship, attachment) : null;
		if (floating != null) {
			SpaceCraft.LOGGER.warn("{} : {} à bord du vaisseau {} ({}), détaché", player.getScoreboardName(),
				floating == Reason.FLOATING ? "en l'air sans appui depuis " + session.unsupportedTicks + " ticks" : "hors des limites", ship.getId(),
				attachment.actualFeet());
			forceDetach(player, floating, true);
			return;
		}
		boolean teleported = teleportedSincePlacement(ship, attachment);
		if (teleported) {
			restart(session, attachment);
		}
		Vec3 feet = attachment.feet;
		// Part du trajet qu'un bloc du monde a arrêtée ; null : rien ne le retient.
		Vec3 lost = null;
		if (sweepChecked(player) && attachment.lastPlacedPosition != Vec3.ZERO) {
			Vec3 target = AttachFrames.worldPosition(ship.getTransform(), attachment.feet, player.getEyeHeight());
			if (!attachment.wedged && attachment.lastPlacedHeight != player.getBbHeight()) {
				// Il s'est relevé : sa boîte droite, plus haute, peut mordre un bloc que le balayage ignorerait.
				attachment.wedged = !CarrySweep.uprightFree(player, ship, attachment.lastPlacedPosition);
			}
			// Boîte droite déjà dans un bloc : ce balayage l'ignorerait, seul celui du corps compte.
			double fraction = attachment.wedged ? 0.0
				: CarrySweep.firstContact(player, ship, attachment.lastPlacedPosition, target, attachment.lastPlacedTick, teleported);
			if (fraction <= 1.0 && (attachment.wedged
				|| !CarrySweep.detour(player, ship, attachment.lastPlacedPosition, target, attachment.lastPlacedTick, teleported))) {
				// Second avis (docs/SUFFOCATION_DESIGN.md) : vaisseau penché, la boîte droite dépasse de la coque ; le corps, lui, passe.
				if (!bodyCarried(player, ship, attachment, ship.getTransform(), attachment.feet)) {
					Vec3 held = heldFeet(player, ship, attachment);
					if (held == null) {
						session.obstructions++;
						SpaceCraft.LOGGER.debug("{} : porté par le vaisseau {} contre un obstacle, détaché", player.getScoreboardName(), ship.getId());
						forceDetach(player, Reason.OBSTRUCTED, ship, attachment.wedged ? null
							: CarrySweep.reached(player, ship, attachment.lastPlacedPosition, target, attachment.lastPlacedTick, fraction, teleported), true);
						return;
					}
					feet = held;
					Vec3 kept = AttachFrames.worldPosition(ship.getTransform(), held, player.getEyeHeight());
					lost = target.subtract(kept);
					target = kept;
				}
				attachment.wedged = !CarrySweep.uprightFree(player, ship, target);
			}
		}
		long now = level.getGameTime();
		Vec3 motion = attachment.placedMotion;
		placeInWorld(player, ship, attachment, feet);
		attachment.held = lost != null;
		Vec3 shock = Vec3.ZERO;
		if (lost != null) {
			shock = stoppedBy(lost, player.getKnownMovement(), motion);
			attachment.placedMotion = attachment.placedMotion.subtract(stoppedBy(lost, attachment.placedMotion, attachment.placedMotion));
			if (now - session.lastStepTick >= AttachSettings.heldAlignTicks) {
				// Client muet : sans cela, ses pieds annoncés resteraient derrière le bloc, et sa place serait cherchée à chaque tick.
				realign(session, attachment);
			}
		}
		EntityShipAttachPayload state = broadcastPayload(player, attachment);
		EntityShipAttachPayload previous = session.lastBroadcast;
		boolean changed = previous == null || !sameState(previous, state);
		if (changed || now - session.lastBroadcastTick >= AttachSettings.keepalive) {
			if (changed && previous != null && previous.shipId() == state.shipId() && previous.tick() < now - 1) {
				// Après une pause, l'état précédent valait jusqu'au tick dernier : le redater évite aux observateurs
				// d'interpoler le départ sur toute la durée de la pause.
				broadcast(player, new EntityShipAttachPayload(previous.entityId(), previous.shipId(), now - 1, previous.feet(), previous.yaw(),
					previous.pitch(), previous.headYaw(), previous.flags()));
			}
			broadcast(player, state);
		}
		// En dernier : le choc peut le tuer.
		PlayerImpacts.onHeld(player, ship, attachment, shock);
	}

	/**
	 * Vitesse monde (blocs/tick) qu'un bloc du monde vient d'arrêter, axe par axe : celle que donnent au joueur son vaisseau et ses pas
	 * ({@code moving}), au plus celle qu'il avait vraiment au tick précédent ({@code before} : nulle quand ce bloc le retient déjà, un choc
	 * n'est donc compté qu'une fois), sur les axes où {@code lost}, le trajet perdu, va dans le même sens.
	 */
	private static Vec3 stoppedBy(Vec3 lost, Vec3 moving, Vec3 before) {
		return new Vec3(stoppedBy(lost.x, moving.x, before.x), stoppedBy(lost.y, moving.y, before.y), stoppedBy(lost.z, moving.z, before.z));
	}

	private static double stoppedBy(double lost, double moving, double before) {
		return Math.abs(lost) <= AttachSettings.contactSlack || moving * lost <= 0.0 || before * lost <= 0.0 ? 0.0
			: Math.copySign(Math.min(Math.abs(moving), Math.abs(before)), lost);
	}

	/**
	 * Un bloc du monde retient le joueur à bord ({@link #heldFeet}) : ses pieds annoncés, restés de l'autre côté, rejoignent la place où le
	 * serveur le tient, jugée à la pose de ce placement. Sinon rien : ce sont ceux de son dernier pas. Le client l'apprend par l'imposition
	 * qui suit, ou, muet, repart de là à son prochain pas.
	 */
	private static void realign(Session session, ShipAttachment attachment) {
		realign(session, attachment, attachment.actualFeet());
	}

	private static void realign(Session session, ShipAttachment attachment, Vec3 feet) {
		if (!attachment.feet.equals(feet)) {
			attachment.feet = feet;
			session.lastPoseTick = attachment.lastPlacedTick;
			session.realigned = true;
		}
	}

	/**
	 * Vaisseau téléporté depuis le dernier placement : seule l'arrivée sera jugée. Le joueur repart donc de ce placement, retenu ou non : ni de
	 * pieds annoncés restés derrière un mur, ni d'un pas du même tick qu'aucun balayage n'a vu ({@link ShipAttachment#placedFeet}).
	 */
	private static void restart(Session session, ShipAttachment attachment) {
		realign(session, attachment, attachment.placedFeet());
	}

	/** Des blocs arrivent dans le vaisseau de ce joueur (fusion) : ses pieds annoncés ne restent pas là où ils se poseraient ({@link #realign}). */
	public static void realign(ServerPlayer player) {
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment != null) {
			realign(session(player), attachment);
		}
	}

	/**
	 * Place le joueur attaché dans le monde (ancrage à l'œil) et remet à zéro la chute vanilla (la chute locale est comptée à
	 * bord). Le compteur de vol vanilla n'est plus remis à zéro ici (audit du 2026-12-05, 1.H2) : l'état « en l'air » vanilla
	 * est effacé à l'attache, et le vol à bord est jugé par {@link #floatingReason}. Une téléportation vanilla encore en attente
	 * (sortie de poste, restauration, réapparition, transit) suit le placement ({@link #followAwaitingTeleport}). {@code feet} : ses pieds
	 * locaux ; ceux de son dernier pas ({@code attachment.feet}), ou la place où un bloc du monde le retient depuis ({@link #heldFeet}).
	 */
	private static void placeInWorld(ServerPlayer player, ShipEntity ship, ShipAttachment attachment, Vec3 feet) {
		ShipTransform pose = ship.getTransform();
		Vec3 eye = AttachFrames.eyeWorld(pose, feet, player.getEyeHeight());
		player.setPos(eye.x, eye.y - player.getEyeHeight(), eye.z);
		followAwaitingTeleport(player);
		Vec3 before = attachment.lastPlacedPosition;
		boolean teleported = teleportedSincePlacement(ship, attachment);
		attachment.lastPlacedPosition = player.position();
		attachment.lastPlacedTick = player.level().getGameTime();
		attachment.lastPlacedTeleports = ship.teleportCount();
		attachment.lastPlacedFeet = feet;
		attachment.unswept = false;
		attachment.lastPlacedPose = pose;
		attachment.lastPlacedHeight = player.getBbHeight();
		player.level().getChunkSource().move(player);
		player.resetFallDistance();
		if (player.isFallFlying()) {
			player.stopFallFlying();
		}
		player.setOnGroundWithMovement(attachment.onGround, attachment.horizontalCollision, Vec3.ZERO);
		Vec3 relative = pose.toWorldDir(attachment.velocity);
		player.setDeltaMovement(relative);
		// Les projectiles tirés héritent de la vitesse absolue : celle du vaisseau en ce point (connue du serveur) et la vitesse
		// locale du dernier pas accepté (1.H1), pas celle qu'annonce le client.
		Vec3 absolute = AttachFrames.pointVelocityPerTick(ship, pose, eye).add(relative);
		player.setKnownMovement(absolute);
		attachment.placedMotion = before == Vec3.ZERO ? absolute : teleported ? Vec3.ZERO : player.position().subtract(before);
		// Ancre de reconnexion (sauvegardée avec le joueur), mise à jour seulement si elle change.
		ShipAnchor anchor = player.getAttached(ModAttachments.SHIP_ANCHOR);
		if (anchor == null || !anchor.shipUuid().equals(ship.getUUID()) || !anchor.feet().equals(feet) || anchor.yaw() != attachment.yaw
			|| anchor.pitch() != attachment.pitch) {
			player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(ship.getUUID(), feet, attachment.yaw, attachment.pitch));
		}
	}

	// --- Reconnexion et sortie de poste --------------------------------------------------------

	/**
	 * Arrivée d'un joueur sauvegardé à bord : restauration en attente. Le client gèle son mouvement ({@code PENDING}) ;
	 * le serveur attend que le vaisseau soit chargé ({@link #tryRestore}), au plus {@link AttachSettings#restoreTimeout}
	 * ticks.
	 *
	 * <p>Si le vaisseau a changé de dimension pendant l'absence du joueur (transition orbitale, P6b), le registre des
	 * vaisseaux le dit. Quand le serveur contrôle les déplacements (cinquième passage) : restauration à distance
	 * ({@link RemoteRestore}), le vaisseau chargé par un ticket et le joueur gardé à sa position de déconnexion, dans sa dimension,
	 * jusqu'au verdict ; refusée, il y reste. Sinon (solo, créatif), comme avant : le joueur est d'abord téléporté au point de son
	 * ancre transformé par la pose connue du vaisseau, dans sa dimension (le vaisseau s'y charge avec lui), puis la restauration
	 * commence, comme une réapparition à bord.
	 *
	 * <p>Lien de réapparition vers ce vaisseau (mort, puis déconnexion avant le chargement du vaisseau) : l'accès à la station
	 * est revu sur le vaisseau chargé, avant l'attache, comme à la réapparition ({@link RespawnService#restoreGuard}, audit du
	 * 2026-12-05, 2.H2) ; refusé, le lien est rompu et le joueur n'est pas attaché à bord.
	 *
	 * <p>Aucune sortie de poste ne passe une reconnexion (contre-revue du treizième passage, C1) : une session déjà là à l'arrivée
	 * n'en garde pas.
	 */
	static void onJoin(ServerPlayer player) {
		Session existing = existingSession(player);
		if (existing != null) {
			existing.pendingExit = null;
		}
		SafeArrival.mark(player, SafeArrival.Cause.JOIN);
		ShipAnchor anchor = player.getAttached(ModAttachments.SHIP_ANCHOR);
		RemoteRestore remote = null;
		if (anchor != null && !ShipAttachable.isAttached(player)) {
			ShipRegistry.Entry entry = ShipRegistry.get(player.level().getServer()).get(anchor.shipUuid());
			ServerLevel level = entry != null ? player.level().getServer().getLevel(entry.dimension()) : null;
			if (entry != null && level != null && level != player.level()) {
				if (restoreChecked(player)) {
					SpaceCraft.LOGGER.info("{} : son vaisseau {} est passé en {}, restauration à distance", player.getScoreboardName(),
						anchor.shipUuid(), entry.dimension().identifier());
					remote = new RemoteRestore(entry.dimension(), entry.position(), null, null, false);
				} else {
					Vec3 world = AttachFrames.worldPosition(entry.transform(), anchor.feet(), player.getEyeHeight());
					Vec3 view = AttachFrames.worldView(entry.transform().rotation(), anchor.yaw(), anchor.pitch());
					SpaceCraft.LOGGER.info("{} : son vaisseau {} est passé en {}, téléporté au point de son ancre", player.getScoreboardName(),
						anchor.shipUuid(), entry.dimension().identifier());
					player.teleport(new TeleportTransition(level, world, Vec3.ZERO, AttachFrames.yawOf(view), AttachFrames.pitchOf(view),
						TeleportTransition.DO_NOTHING));
				}
			}
		}
		Predicate<ShipEntity> guard = anchor == null ? null : RespawnService.restoreGuard(player, anchor.shipUuid());
		beginRestore(player, AttachSettings.restoreTimeout, guard, guard == null ? null : () -> RespawnService.revokedAtRestore(player), remote);
	}

	/** Vaisseau dont le joueur attend la restauration (reconnexion, réapparition), ou null. */
	public static @Nullable UUID restoringShip(ServerPlayer player) {
		Session session = existingSession(player);
		return session != null && session.restore != null ? session.restore.shipUuid() : null;
	}

	/**
	 * Exécute une téléportation sans annuler la restauration en attente du joueur (le mixin C3c l'annule sinon) :
	 * transition orbitale d'un vaisseau qu'un joueur attend.
	 */
	public static void teleportKeepingRestore(ServerPlayer player, Runnable teleport) {
		Session session = session(player);
		boolean previous = session.restoring;
		session.restoring = true;
		try {
			teleport.run();
		} finally {
			session.restoring = previous;
		}
		if (session.restore != null) {
			// Le délai repart : le vaisseau vient d'arriver dans la nouvelle dimension.
			session.restoreSince = player.level().getGameTime();
		}
	}

	/**
	 * Transition orbitale d'un vaisseau qu'un joueur attend (cinquième passage) : quand le serveur contrôle ses déplacements,
	 * l'attente se poursuit à distance ({@link RemoteRestore}) vers la pose d'arrivée, sans téléportation avant le verdict ; le délai
	 * repart. Faux (rien n'est changé) sinon : l'appelant téléporte le joueur au point de son ancre, comme avant
	 * ({@link #teleportKeepingRestore}).
	 */
	public static boolean followRestoreRemotely(ServerPlayer player, ShipEntity ship) {
		Session session = existingSession(player);
		if (session == null || session.restore == null || !restoreChecked(player)) {
			return false;
		}
		ResourceKey<Level> level = ship.level().dimension();
		Vec3 position = ship.position();
		session.remote = session.remote != null ? session.remote.movedTo(level, position) : new RemoteRestore(level, position, null, null, false);
		session.restoreSince = player.level().getGameTime();
		return true;
	}

	/** Oublie la sortie de poste programmée du joueur (transition orbitale : il est rassis, pas attaché debout). */
	public static void cancelSeatExit(ServerPlayer player) {
		Session session = existingSession(player);
		if (session != null) {
			session.pendingExit = null;
		}
	}

	/**
	 * Restauration en attente vers l'ancre du joueur ({@code SHIP_ANCHOR}) : reconnexion, ou réapparition à bord d'un
	 * vaisseau déchargé (P5). Le client gèle son mouvement ({@code PENDING}) ; le serveur attend que le vaisseau soit chargé
	 * ({@link #tryRestore}), au plus {@code timeout} ticks. Sans ancre, ou déjà attaché, rien.
	 */
	public static void beginRestore(ServerPlayer player, int timeout) {
		beginRestore(player, timeout, null, null);
	}

	/**
	 * Comme {@link #beginRestore(ServerPlayer, int)} ; {@code guard} : condition revue sur le vaisseau une fois chargé, avant
	 * l'attache (réapparition : accès à la station, audit du 2026-12-05, 2.H2) ; refusée, la restauration s'arrête sans
	 * téléportation ni attache et {@code denied} prend la suite.
	 */
	public static void beginRestore(ServerPlayer player, int timeout, @Nullable Predicate<ShipEntity> guard, @Nullable Runnable denied) {
		beginRestore(player, timeout, guard, denied, null);
	}

	/** Comme {@link #beginRestore(ServerPlayer, int, Predicate, Runnable)} ; {@code remote} : restauration à distance, ou null. */
	public static void beginRestore(ServerPlayer player, int timeout, @Nullable Predicate<ShipEntity> guard, @Nullable Runnable denied,
		@Nullable RemoteRestore remote) {
		ShipAnchor anchor = player.getAttached(ModAttachments.SHIP_ANCHOR);
		if (anchor == null || ShipAttachable.isAttached(player)) {
			return;
		}
		Session session = session(player);
		session.restore = anchor;
		session.restoreSince = player.level().getGameTime();
		session.restoreTimeout = timeout;
		session.restoreWaited = Math.max(0, anchor.waited());
		session.restoreGuard = guard;
		session.restoreDenied = denied;
		session.remote = remote;
		boolean shielded = remote != null && remote.shielded();
		session.shieldPoint = shielded ? player.position() : null;
		session.shieldLevel = shielded ? player.level().dimension() : null;
		impose(player, session, ShipAttachStatePayload.Kind.PENDING, -1, anchor.feet(), anchor.yaw(), anchor.pitch());
		SpaceCraft.LOGGER.debug("{} : restauration à bord du vaisseau {} en attente", player.getScoreboardName(), anchor.shipUuid());
	}

	/**
	 * Fin de tick : le vaisseau de l'ancre est-il chargé ? Si oui, téléportation au point local et attache imposée. Quand le serveur
	 * contrôle les déplacements (1.H2, quatrième et cinquième passages), la place doit être joignable depuis le vaisseau
	 * ({@link CarrySweep#judge}) : le vaisseau a pu être garé, depuis la déconnexion, la place contre l'intérieur d'une base, ou
	 * perdre les blocs sous elle. Sinon, ni téléportation ni attache : le joueur reste à sa position de déconnexion (ou la suite du
	 * refus d'une restauration à distance prend le relais). Restauration à distance ({@link RemoteRestore}) : le vaisseau est cherché
	 * dans son niveau, chargé par un ticket tant qu'il manque ; le joueur n'y est téléporté qu'après le verdict.
	 *
	 * <p>Joueur mort (tué pendant l'attente, ou encore mort à la reconnexion), assis, endormi ou spectateur : la restauration
	 * s'arrête avant que la place soit jugée, sans téléportation (contre-revue du cinquième passage, I1 ; l'attache le refuserait de
	 * toute façon). Délai compté depuis la première attente de l'ancre, reconnexions comprises ({@link ShipAnchor#waited}, M6) :
	 * passé, plus de ticket.
	 */
	private static void tryRestore(ServerPlayer player, Session session, ServerLevel level) {
		ShipAnchor anchor = session.restore;
		RemoteRestore remote = session.remote;
		if (!isEligible(player)) {
			player.sendSystemMessage(Component.translatable("message.spacecraft.ship.restore_failed"));
			endRestore(player, session, true);
			return;
		}
		player.connection.resetFlyingTicks();
		// Éloigné du point d'attente : le bouclier tombe dès ce tick (et ne revient pas s'il y retourne) ; l'attente continue.
		shieldActive(player, session);
		boolean expired = restoreWaited(player, session) > session.restoreTimeout;
		ServerLevel target = remote != null ? player.level().getServer().getLevel(remote.level()) : level;
		ShipEntity ship = null;
		if (target != null) {
			// Vaisseau scindé ou absorbé pendant l'absence du joueur (P8, lot C) : l'ancre suit les relocalisations du registre.
			ShipAnchor resolved = ShipRelocations.resolveAnchor(target, anchor);
			if (resolved != anchor) {
				anchor = resolved;
				session.restore = resolved;
				player.setAttached(ModAttachments.SHIP_ANCHOR, resolved);
			}
			ship = target.getEntity(anchor.shipUuid()) instanceof ShipEntity loaded && !loaded.isRemoved() && !loaded.isUnreadable() ? loaded : null;
			if (ship == null && remote != null && !expired) {
				// Le joueur n'est pas là pour charger le vaisseau : un ticket le fait (renouvelé à chaque tick d'attente).
				target.getChunkSource().addTicketWithRadius(RESTORE_TICKET, ChunkPos.containing(BlockPos.containing(remote.shipPosition())),
					RESTORE_TICKET_RADIUS);
			}
		}
		if (ship != null && session.restoreGuard != null && !session.restoreGuard.test(ship)) {
			Runnable denied = session.restoreDenied;
			endRestore(player, session, true);
			if (denied != null) {
				denied.run();
			}
			return;
		}
		// Vaisseau pas encore chargé, place encore occupée, ou blocs du monde pas encore chargés autour d'elle : on attend.
		RestorePlace place = ship == null ? RestorePlace.of(CarrySweep.Restore.NOT_LOADED)
			: remote != null && remote.finder() != null ? remote.finder().find(player, ship, true) : anchorPlace(player, ship, anchor, remote != null);
		if (place.verdict() == CarrySweep.Restore.UNSAFE) {
			session.unsafeRestores++;
			SpaceCraft.LOGGER.warn("{} : place {} à bord du vaisseau {} hors d'atteinte depuis le vaisseau, restauration refusée",
				player.getScoreboardName(), anchor.feet(), ship.getUUID());
			Runnable refused = remote != null ? remote.refused() : null;
			if (refused == null) {
				player.sendSystemMessage(Component.translatable("message.spacecraft.ship.restore_unsafe"));
			}
			endRestore(player, session, true);
			if (refused != null) {
				refused.run();
			} else {
				SafeArrival.mark(player, SafeArrival.Cause.RESTORE_REFUSED);
			}
			return;
		}
		if (place.verdict() == CarrySweep.Restore.SAFE) {
			ShipTransform pose = ship.getTransform();
			Vec3 world = AttachFrames.worldPosition(pose, place.feet(), player.getEyeHeight());
			Vec3 view = AttachFrames.worldView(pose.rotation(), place.yaw(), place.pitch());
			ServerPlayer arrived = player;
			session.restoring = true;
			try {
				if (ship.level() != player.level()) {
					// Restauration à distance dans une autre dimension : le joueur ne la rejoint qu'ici, la place jugée sûre.
					arrived = player.teleport(new TeleportTransition((ServerLevel) ship.level(), world, Vec3.ZERO, AttachFrames.yawOf(view),
						AttachFrames.pitchOf(view), TeleportTransition.DO_NOTHING));
				}
				if (arrived != null) {
					arrived.connection.teleport(world.x, world.y, world.z, AttachFrames.yawOf(view), AttachFrames.pitchOf(view));
				}
			} finally {
				session.restoring = false;
			}
			session.restore = null;
			session.restoreGuard = null;
			session.restoreDenied = null;
			session.remote = null;
			session.shieldPoint = null;
			if (arrived == null || !serverAttach(arrived, ship, place.feet(), place.yaw(), place.pitch())) {
				endRestore(arrived != null ? arrived : player, session, true);
			}
			return;
		}
		if (expired) {
			player.sendSystemMessage(Component.translatable("message.spacecraft.ship.restore_failed"));
			endRestore(player, session, true);
			SafeArrival.mark(player, SafeArrival.Cause.RESTORE_EXPIRED);
		}
	}

	/** Ticks attendus pour l'ancre en cours de restauration : avant la reconnexion ({@link ShipAnchor#waited}), puis depuis. */
	private static int restoreWaited(ServerPlayer player, Session session) {
		long since = Math.max(0L, player.level().getGameTime() - session.restoreSince);
		return (int) Math.min(Integer.MAX_VALUE, session.restoreWaited + since);
	}

	/**
	 * Réapparition à bord en attente au point d'apparition du monde ({@link RemoteRestore#shielded}) : le joueur y est protégé des
	 * dégâts et n'en inflige aucun, comme vanilla tant que le client n'a pas chargé le monde (M5). Le bouclier tombe à sa première
	 * action (attaque, objet utilisé, bloc frappé, cassé, utilisé ou posé, entité utilisée) ou dès qu'il s'éloigne d'environ un bloc
	 * du point d'attente ; il ne revient pas. L'attente, elle, continue.
	 */
	public static boolean isShieldedWait(ServerPlayer player) {
		Session session = existingSession(player);
		return session != null && shieldActive(player, session);
	}

	/** Bouclier de l'attente encore actif ; éloigné du point d'attente (autre niveau compris), le joueur le perd ici. */
	private static boolean shieldActive(ServerPlayer player, Session session) {
		if (session.shieldPoint == null) {
			return false;
		}
		if (session.restore == null || session.remote == null || !session.remote.shielded()) {
			session.shieldPoint = null;
			return false;
		}
		if (!player.level().dimension().equals(session.shieldLevel) || player.position().distanceToSqr(session.shieldPoint) > SHIELD_RANGE_SQR) {
			dropShield(player, session, "éloigné du point d'attente");
		}
		return session.shieldPoint != null;
	}

	/** Action du joueur (écouteurs de {@link #register}) : vrai s'il était protégé, et le bouclier vient de tomber. */
	private static boolean actedUnderShield(Player player, String action) {
		if (!(player instanceof ServerPlayer serverPlayer)) {
			return false;
		}
		Session session = existingSession(serverPlayer);
		if (session == null || !shieldActive(serverPlayer, session)) {
			return false;
		}
		dropShield(serverPlayer, session, action);
		return true;
	}

	private static InteractionResult passAfter(Player player, String action) {
		actedUnderShield(player, action);
		return InteractionResult.PASS;
	}

	private static void dropShield(ServerPlayer player, Session session, String cause) {
		session.shieldPoint = null;
		SpaceCraft.LOGGER.debug("{} : bouclier de l'attente levé ({})", player.getScoreboardName(), cause);
	}

	/**
	 * Place de l'ancre {@code anchor} à bord du vaisseau chargé : en attente tant qu'elle est occupée par un bloc du vaisseau ; sinon
	 * jugée ({@link #restoreSafety}).
	 */
	private static RestorePlace anchorPlace(ServerPlayer player, ShipEntity ship, ShipAnchor anchor, boolean load) {
		if (!ShipLocalCollider.isFree(ship.getStorage(), AttachFrames.localBox(player, anchor.feet()))) {
			Vec3 near = outOfSlack(player, ship, anchor.feet());
			if (near == null && ship.tickCount > AttachSettings.hullAppearTicks) {
				// Un bloc a été posé là pendant l'absence du joueur : une place voisine, jugée comme l'ancre.
				near = SafeArrival.nearAnchor(player, ship, anchor.feet(), load);
			}
			if (near == null) {
				return RestorePlace.of(CarrySweep.Restore.NOT_LOADED);
			}
			return new RestorePlace(restoreSafety(player, ship, near, load), near, anchor.yaw(), anchor.pitch());
		}
		return new RestorePlace(restoreSafety(player, ship, anchor.feet(), load), anchor.feet(), anchor.yaw(), anchor.pitch());
	}

	private static void endRestore(ServerPlayer player, Session session, boolean release) {
		session.restore = null;
		session.restoreGuard = null;
		session.restoreDenied = null;
		session.remote = null;
		session.shieldPoint = null;
		player.removeAttached(ModAttachments.SHIP_ANCHOR);
		if (release) {
			impose(player, session, ShipAttachStatePayload.Kind.RELEASE, -1, Vec3.ZERO, 0.0F, 0.0F);
		}
	}

	/** Restauration en attente (tests). */
	public static boolean isRestorePending(ServerPlayer player) {
		Session session = existingSession(player);
		return session != null && session.restore != null;
	}

	/**
	 * Sortie d'un poste de pilotage ({@code ShipEntity#getDismountLocationForPassenger}) : le joueur sera attaché debout à
	 * ce point local en fin de tick, une fois descendu (la descente le téléporte au point monde correspondant). Rien pour un joueur
	 * déconnecté (contre-revue du treizième passage, C1) : l'écouteur de départ le fait descendre après le retrait de sa session, et
	 * une session recréée ici garderait la sortie jusqu'à sa reconnexion, qui l'attacherait au vaisseau où qu'il soit (comme le
	 * cavalier, onzième passage, M-10.1).
	 */
	public static void scheduleSeatExit(ServerPlayer player, ShipEntity ship, Vec3 feet, float yaw, float pitch) {
		if (player.hasDisconnected()) {
			return;
		}
		Session session = session(player);
		session.pendingExit = new PendingExit(ship.getId(), feet, yaw, pitch, player.level().getGameTime(), session.teleports);
	}

	/**
	 * Attache de la sortie de poste programmée, en fin de tick. Abandonnée si elle n'est plus celle de la descente qui vient d'avoir
	 * lieu (contre-revue du treizième passage, I1) : programmée avant le tick précédent (une descente faite entre deux ticks, au
	 * traitement des paquets, est attachée à la fin du tick qui suit), ou si le compteur des téléportations n'est pas celui de la
	 * programmation plus un (la descente elle-même) : une vraie téléportation venue après (perle, commande, autre mod) l'emporte, le
	 * joueur reste à sa destination ; sans la téléportation de la descente, il reste où il est. Puis vaisseau chargé, joueur ni
	 * passager ni inéligible, place libre ({@link #serverAttach}) ; sinon il reste au point de la descente, face au garde des coques.
	 */
	private static void attachAfterSeatExit(ServerPlayer player, Session session, ServerLevel level) {
		PendingExit exit = session.pendingExit;
		session.pendingExit = null;
		long elapsed = level.getGameTime() - exit.tick();
		if (elapsed < 0L || elapsed > 1L || session.teleports != exit.teleports() + 1) {
			SpaceCraft.LOGGER.debug("{} : sortie de poste du vaisseau {} abandonnée ({} ticks, {} téléportations depuis)", player.getScoreboardName(),
				exit.shipId(), elapsed, session.teleports - exit.teleports());
			return;
		}
		ShipEntity ship = ShipManager.get(level).byId(exit.shipId());
		if (ship != null && !player.isPassenger() && isEligible(player)) {
			SafeArrival.attach(player, ship, exit.feet(), exit.yaw(), exit.pitch(), Vec3.ZERO, false, SafeArrival.Cause.SEAT_EXIT);
		}
	}

	private static @Nullable Reason invalidReason(ServerPlayer player, ShipAttachment attachment) {
		ShipEntity ship = ShipManager.get(player.level()).byId(attachment.shipId);
		if (ship == null || ship.isRemoved() || ship.isUnreadable()) {
			return Reason.SHIP_GONE;
		}
		if (player.isDeadOrDying()) {
			return Reason.DEAD;
		}
		if (player.isSpectator()) {
			return Reason.SPECTATOR;
		}
		if (player.isPassenger()) {
			return Reason.PASSENGER;
		}
		if (player.isSleeping()) {
			return Reason.SLEEPING;
		}
		double tolerance = AttachSettings.externalMoveTolerance;
		if (attachment.lastPlacedPosition != Vec3.ZERO && player.position().distanceToSqr(attachment.lastPlacedPosition) > tolerance * tolerance) {
			// Déplacé par un tiers sans téléportation (autre mod) : on ne l'écrase pas.
			return Reason.EXTERNAL_MOVE;
		}
		return null;
	}

	public static boolean isEligible(ServerPlayer player) {
		return player.isAlive() && !player.isSpectator() && !player.isPassenger() && !player.isSleeping();
	}

	// --- Diffusion aux observateurs ------------------------------------------------------------

	private static EntityShipAttachPayload broadcastPayload(ServerPlayer player, ShipAttachment attachment) {
		return new EntityShipAttachPayload(player.getId(), attachment.shipId, player.level().getGameTime(), attachment.actualFeet(), attachment.yaw,
			attachment.pitch, attachment.yaw, attachment.onGround ? EntityShipAttachPayload.ON_GROUND : 0);
	}

	private static boolean sameState(EntityShipAttachPayload a, EntityShipAttachPayload b) {
		return a.shipId() == b.shipId() && a.feet().equals(b.feet()) && a.yaw() == b.yaw() && a.pitch() == b.pitch() && a.flags() == b.flags();
	}

	private static void broadcast(ServerPlayer player, EntityShipAttachPayload payload) {
		Session session = session(player);
		session.lastBroadcast = payload;
		session.lastBroadcastTick = player.level().getGameTime();
		for (ServerPlayer observer : PlayerLookup.tracking(player)) {
			if (observer != player && ServerPlayNetworking.canSend(observer, EntityShipAttachPayload.TYPE)) {
				ServerPlayNetworking.send(observer, payload);
			}
		}
	}

	// --- Outils ---------------------------------------------------------------------------------

	/** Tick de pose annoncé ramené dans l'historique du vaisseau ({@code [maintenant − profondeur, maintenant]}). */
	private static double clampPoseTick(ShipEntity ship, double poseTick) {
		long now = ship.level().getGameTime();
		return Mth.clamp(poseTick, now - AttachSettings.poseHistoryTicks, now);
	}

	/**
	 * Tick de pose annoncé, ramené dans l'historique du vaisseau et, quand le serveur contrôle les déplacements, jamais plus vieux
	 * que le retard du client ({@link #maxPoseLag}). Règle commune des déplacements ({@link #effectivePoseTick}) et des gestes d'un
	 * joueur qui n'est pas à bord ({@link #seenPose}).
	 */
	public static double laggedPoseTick(ServerPlayer player, ShipEntity ship, double announced) {
		double poseTick = movementChecked(player) ? Math.max(announced, ship.level().getGameTime() - maxPoseLag(player)) : announced;
		return clampPoseTick(ship, poseTick);
	}

	/**
	 * Pose du vaisseau que voyait un joueur qui le vise sans être à bord (clic, casse, pose, outil), d'après le tick {@code announced}
	 * de son client, borné comme ses déplacements ({@link #laggedPoseTick}, audit de la 0.3.0, fiche 10), et non sur tout
	 * l'historique du vaisseau. Un client honnête, jusqu'à la latence admise pour les déplacements, retrouve exactement la pose qu'il
	 * voyait. Pose courante si le vaisseau a été téléporté depuis : l'ancienne place n'est plus la sienne.
	 */
	public static ShipTransform seenPose(ServerPlayer player, ShipEntity ship, double announced) {
		double poseTick = laggedPoseTick(player, ship, announced);
		return ship.teleportedSince(poseTick) ? ship.getTransform() : historicalPose(ship, poseTick);
	}

	/**
	 * Tick de pose retenu pour un payload (revendication, pas, détachement) : ramené dans l'historique du vaisseau et, quand le
	 * serveur contrôle les déplacements (1.H2) :
	 * <ul>
	 *   <li>jamais plus de {@link AttachSettings#poseTickRewind} ticks derrière le plus grand retenu dans la session, qu'il ait été
	 *       accepté ou non (recul seulement : rien ne borne un tick plus récent, sinon l'heure du serveur). Sans cela, un
	 *       détachement au tick t suivi d'une revendication à t − 64 déplaçait le joueur de 64 ticks de vitesse du vaisseau. Le client
	 *       honnête ne recule que sous un à-coup du serveur (resynchronisation de son horloge de lecture) : ses ticks sont alors
	 *       relevés de quelques ticks ;</li>
	 *   <li>jamais plus vieux que le retard du client ({@link #maxPoseLag}) : une première revendication, ou un client qui tient
	 *       son {@code poseTick} bas, ne dispose pas des 64 ticks de l'historique.</li>
	 * </ul>
	 */
	private static double effectivePoseTick(ServerPlayer player, Session session, ShipEntity ship, double announced) {
		double poseTick = laggedPoseTick(player, ship, announced);
		if (movementChecked(player) && !Double.isNaN(session.poseTickFloor)) {
			poseTick = clampPoseTick(ship, Math.max(poseTick, session.poseTickFloor - AttachSettings.poseTickRewind));
		}
		session.poseTickFloor = Double.isNaN(session.poseTickFloor) ? poseTick : Math.max(session.poseTickFloor, poseTick);
		return poseTick;
	}

	/**
	 * Retard maximal (ticks) d'un {@code poseTick} sur l'heure du serveur : retard d'affichage des vaisseaux chez le client et sa
	 * latence mesurée, plafonnée comme pour {@code noBlocksAround} ({@link ShipBlocksAround#lagTicks}), plus la dérive tolérée de
	 * son horloge de lecture ({@link AttachSettings#poseLagMargin}).
	 */
	public static double maxPoseLag(ServerPlayer player) {
		return ShipBlocksAround.lagTicks(player.connection.latency()) + AttachSettings.poseLagMargin;
	}

	/**
	 * Revendication du vaisseau quitté il y a au plus {@link AttachSettings#reclaimWindow} ticks (1.H2) : le chemin local du point
	 * de détachement aux pieds annoncés est jugé comme un pas, quels que soient les ticks de pose annoncés : au plus le pas maximal
	 * par tick écoulé, sans nouveau contact avec les blocs du vaisseau (sauf créatif ; la distance est prise dans le seau par
	 * l'appelant ; ce que la boîte du point de détachement recoupe déjà, jugé selon la mémoire de l'écrasement,
	 * {@link HullGuard#claimReachable}). Sans cela, un détachement à une pose ancienne suivi d'une revendication à la pose courante
	 * déplaçait le joueur de quelques ticks de vitesse du vaisseau, à travers les cloisons, sans rien prendre dans le seau.
	 */
	private static boolean reclaimPath(ServerPlayer player, ShipEntity ship, DetachMark mark, Vec3 feet, long now) {
		Vec3 delta = feet.subtract(mark.feet());
		double max = AttachSettings.maxStepPerTick * Math.max(1L, now - mark.tick());
		if (delta.lengthSqr() > max * max) {
			return false;
		}
		if (player.isCreative()) {
			return true;
		}
		return HullGuard.claimReachable(player, ship, AttachFrames.localBox(player, mark.feet()), delta);
	}

	/**
	 * Revendication (1.H2, quatrième passage) : chemin local, dans le repère du vaisseau revendiqué à la pose retenue, du départ
	 * {@code start} ({@link #claimStart}) aux pieds annoncés, sans nouveau contact avec ses blocs
	 * ({@link HullGuard#claimReachable} : ce que la boîte de départ recoupe déjà est jugé selon la mémoire de l'écrasement, dixième
	 * passage, I-1). Une station au repos ne se traverse pas par sa porte, ses barreaux ou sa vitre, quelle que soit la vitesse, et
	 * sans marque de détachement : revendiquer un troisième vaisseau entre-temps n'y change rien.
	 *
	 * <p>Joueur non attaché au pied d'un vaisseau penché (bas d'une rampe) : penché comme lui autour du même œil, son corps de départ
	 * recoupe le pont. Son départ est alors aussi celui où il est relevé dessus ({@link #raisedFeet}), si son corps, droit dans le monde, ne
	 * recoupe pas la coque : les deux corps, libres, contiennent l'œil que connaît le serveur, aucune paroi ne les sépare. De là, le chemin
	 * jusqu'aux pieds annoncés est balayé (docs/TRAVERSEE_DESIGN.md).
	 *
	 * <p>Joueur non attaché contre le pont d'un vaisseau penché de plus de 60° (le champ de gravité du vaisseau l'y a fait tomber) : debout
	 * dans le monde, sa boîte ancrée à l'œil traverse ce pont. Son départ est alors aussi celui où il se redresse
	 * ({@link AttachFrames#uprightFeet}), si son corps, droit dans le monde, ne recoupe pas la coque (un joueur en travers d'une paroi ne la
	 * passe pas en se redressant du côté de son œil), et si toute la boîte redressée est libre. À cette inclinaison elle contient l'œil que
	 * le serveur connaît : aucune paroi entre les deux, rien de plus ne se traverse.
	 */
	private static boolean claimPath(ServerPlayer player, ShipEntity ship, ShipTransform pose, @Nullable Vec3 start, Vec3 feet, boolean transfer) {
		if (start == null) {
			return false;
		}
		if (HullGuard.claimReachable(player, ship, AttachFrames.localBox(player, start), feet.subtract(start))) {
			return true;
		}
		if (transfer) {
			return false;
		}
		AABB body = AttachFrames.localBox(player, AttachFrames.worldPosition(pose, start, player.getEyeHeight()));
		if (HullPath.overlaps(ship.getStorage(), pose, body, AttachSettings.contactSlack)) {
			return false;
		}
		boolean steep = pose.toWorldDir(new Vec3(0.0, 1.0, 0.0)).y <= AttachSettings.attachMaxTiltCos;
		Vec3 departure = steep ? AttachFrames.uprightFeet(player, pose, start) : raisedFeet(player, ship, start);
		AABB box = AttachFrames.localBox(player, departure).deflate(AttachSettings.contactSlack);
		return ShipLocalCollider.isFree(ship.getStorage(), box) && ShipLocalCollider.clearPath(ship.getStorage(), box, feet.subtract(departure));
	}

	/**
	 * Pieds locaux {@code start} relevés à la première place libre du vaisseau, comme le client à l'attache : 0,6 bloc au plus, et moins que la
	 * hauteur de l'œil, pour que le corps relevé contienne toujours l'œil connu du serveur. La dernière essayée si aucune n'est libre.
	 */
	private static Vec3 raisedFeet(ServerPlayer player, ShipEntity ship, Vec3 start) {
		Vec3 raised = start;
		for (int step = 1; step <= 12 && step * 0.05 < player.getEyeHeight()
			&& !ShipLocalCollider.isFree(ship.getStorage(), AttachFrames.localBox(player, raised)); step++) {
			raised = start.add(0.0, step * 0.05, 0.0);
		}
		return raised;
	}

	/**
	 * Départ local du chemin d'une revendication ({@link #claimPath}) : la position serveur ramenée à la pose retenue ; pour un joueur
	 * non attaché qui revendique un vaisseau en mouvement ({@link HullGuard#moving} : même critère que les candidats du garde, un
	 * vaisseau arrêté pendant la fenêtre compte), contrôlé, la place où la coque l'a poussé depuis sa dernière pose jugée
	 * ({@link HullGuard#claimStart}, 1.H2, sixième et septième passages : sans cela, un {@code poseTick} avancé plaçait la position
	 * serveur derrière la paroi). Null : position engloutie dans la coque, revendication refusée.
	 */
	private static @Nullable Vec3 claimStart(ServerPlayer player, ShipEntity ship, ShipTransform pose, double poseTick, Vec3 serverEye,
		@Nullable ShipAttachment previous) {
		if (previous == null && HullGuard.guarded(player) && HullGuard.moving(player, ship)) {
			return HullGuard.claimStart(player, ship, pose, poseTick);
		}
		if (previous != null && previous.held) {
			// Un bloc du monde l'a retenu pendant que son vaisseau avançait : ni ses pieds annoncés, peut-être déjà derrière une paroi du
			// revendiqué, ni sa place ramenée à une pose passée ne disent où il est ; sa position et la pose courante, si.
			return AttachFrames.feetFromEye(ship.getTransform(), serverEye, player.getEyeHeight());
		}
		if (previous != null) {
			// Transfert (huitième passage, I-6) : l'œil sur le vaisseau quitté à la même pose retenue que le revendiqué (le client les
			// voyait ensemble), pas l'œil serveur, porté jusqu'à maintenant : un vaisseau amarré ou volant de conserve le placerait
			// sinon d'autant à l'intérieur du revendiqué.
			ShipEntity from = ShipManager.get(player.level()).byId(previous.shipId);
			if (from != null && !from.isRemoved()) {
				Vec3 eye = AttachFrames.eyeWorld(historicalPose(from, poseTick), previous.feet, player.getEyeHeight());
				return AttachFrames.feetFromEye(pose, eye, player.getEyeHeight());
			}
		}
		return AttachFrames.feetFromEye(pose, serverEye, player.getEyeHeight());
	}

	/**
	 * Seau de balayage (1.H2, quatrième passage) : prend la longueur du balayage dans le monde d'une revendication ou d'un
	 * détachement, de {@code from} à {@code to}. Faux, sans rien prendre ni balayer, si le seau n'en a pas assez, au-delà du plafond
	 * ({@link CarrySweep#MAX_SWEEP}), ou si le vaisseau a été téléporté depuis le {@code poseTick} (le client le voyait ailleurs) :
	 * la revendication est refusée, le détachement part de la pose courante.
	 */
	private static boolean sweepAffordable(ServerPlayer player, Session session, ShipEntity ship, double poseTick, Vec3 from, Vec3 to) {
		double length = from.distanceTo(to);
		if (length > CarrySweep.MAX_SWEEP || ship.teleportedSince(poseTick) || !session.sweepBudget.tryTake(length,
			player.level().getServer().getTickCount(), Util.getNanos(), AttachSettings.sweepBudgetPerTick, AttachSettings.sweepBudgetCapacity)) {
			session.sweepRefusals++;
			SpaceCraft.LOGGER.debug("{} : balayage de {} blocs refusé (seau de balayage, plafond ou téléportation)", player.getScoreboardName(),
				length);
			return false;
		}
		return true;
	}

	/**
	 * Verdict de restauration à bord : {@link CarrySweep#restorable} (chunks manquants chargés sur le champ avec {@code load}) quand
	 * la restauration est contrôlée ({@link #restoreChecked}, le critère qui choisit aussi la restauration à distance), sinon
	 * toujours sûre. Un joueur inéligible (mort…) n'arrive jamais ici ({@link #tryRestore}).
	 */
	private static CarrySweep.Restore restoreSafety(ServerPlayer player, ShipEntity ship, Vec3 feet, boolean load) {
		return restoreChecked(player) ? CarrySweep.restorable(player, ship, feet, load) : CarrySweep.Restore.SAFE;
	}

	/**
	 * Transition orbitale (1.H2, quatrième et cinquième passages) : place où ré-attacher un joueur porté, pieds locaux {@code feet}
	 * au départ. Sa place si elle est joignable depuis le vaisseau d'arrivée ({@link CarrySweep#judge}) ; sinon (en plein saut
	 * au-dessus d'un obstacle, jetpack près de la coque, tête dans un bloc à l'arrivée) son point sûr, posé sur le bloc du vaisseau
	 * sous lui, s'il est libre dans le monde ; sinon le haut du vaisseau dans la colonne la plus proche ({@link CarrySweep#roofPlace}).
	 * Les chunks du monde qui manquent sont chargés sur le champ (le vaisseau vient d'arriver). Null si rien de tout cela n'est libre :
	 * le joueur, déjà détaché, reste où il est. {@code feet} tel quel si le serveur ne contrôle pas ses déplacements.
	 */
	public static @Nullable Vec3 transitPlace(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		if (!sweepChecked(player)) {
			return feet;
		}
		CarrySweep.Judgement judgement = CarrySweep.judge(player, ship, feet, true);
		if (judgement.verdict() == CarrySweep.Restore.SAFE) {
			return feet;
		}
		session(player).unsafeRestores++;
		Vec3 safe = judgement.safeFeet();
		Vec3 place = safe != null && ShipLocalCollider.isFree(ship.getStorage(), AttachFrames.localBox(player, safe)) ? safe
			: CarrySweep.roofPlace(player, ship, feet, true);
		SpaceCraft.LOGGER.warn("{} : place {} à bord du vaisseau {} hors d'atteinte à l'arrivée ({}), {}", player.getScoreboardName(), feet,
			ship.getUUID(), judgement.verdict(), place != null ? "reposé en " + place : "pas d'attache");
		return place;
	}

	/**
	 * Balayage du joueur porté dans le repère du monde ({@link CarrySweep}, 1.H2) : quand le serveur contrôle les déplacements, hors
	 * créatif et spectateur (comme le rejeu des pas), joueur vivant et sans monture (son placement ne vient alors plus du vaisseau).
	 */
	private static boolean sweepChecked(ServerPlayer player) {
		return movementChecked(player) && !player.isCreative() && !player.isSpectator() && player.isAlive() && !player.isPassenger();
	}

	/**
	 * Restauration contrôlée (cinquième passage) : le serveur contrôle les déplacements du joueur, hors créatif et spectateur. Choisit
	 * la restauration à distance et le jugement de la place ({@link #restoreSafety}). Ne dit rien de la vie du joueur : une
	 * restauration en attente s'arrête, sans jugement ni téléportation, dès que le joueur est mort ou inéligible
	 * ({@link #tryRestore}).
	 */
	public static boolean restoreChecked(ServerPlayer player) {
		return movementChecked(player) && !player.isCreative() && !player.isSpectator();
	}

	/**
	 * Pieds monde d'un joueur attaché qui quitte le vaisseau à la pose {@code pose}, pieds locaux {@code feet}, vers les pieds monde
	 * {@code target} (1.H2) : balayés depuis le dernier placement (ligne droite, ou détour d'un chemin court) puis sortis des jeux de contact
	 * des blocs du monde et des vaisseaux ({@link CarrySweep}) ; tels quels si le serveur ne contrôle pas ses déplacements. Boîte droite dans
	 * un bloc ({@link ShipAttachment#wedged}) : ce balayage l'ignorerait ; c'est le corps qui est balayé. Il arrive : le joueur est posé en
	 * {@code target}, là où son client s'est posé ({@link #leavingFeet}), si la place est libre, sinon autour de son œil. Il est arrêté : autour
	 * de l'œil de son dernier placement ({@link #unwedged}).
	 */
	private static Vec3 sweptPlacement(ServerPlayer player, ShipEntity ship, ShipAttachment attachment, ShipTransform pose, Vec3 feet, Vec3 target) {
		if (!sweepChecked(player)) {
			return target;
		}
		if (attachment.wedged) {
			if (!bodyCarried(player, ship, attachment, pose, feet)) {
				return unwedged(player, ship, lastEye(player, attachment));
			}
			return CarrySweep.uprightFree(player, ship, target) ? target : unwedged(player, ship, AttachFrames.eyeWorld(pose, feet, player.getEyeHeight()));
		}
		Vec3 placed = target;
		if (attachment.lastPlacedPosition != Vec3.ZERO) {
			boolean teleported = teleportedSincePlacement(ship, attachment);
			double fraction = CarrySweep.firstContact(player, ship, attachment.lastPlacedPosition, target, attachment.lastPlacedTick, teleported);
			if (fraction <= 1.0 && !CarrySweep.detour(player, ship, attachment.lastPlacedPosition, target, attachment.lastPlacedTick, teleported)) {
				placed = CarrySweep.reached(player, ship, attachment.lastPlacedPosition, target, attachment.lastPlacedTick, fraction, teleported);
			}
		}
		return CarrySweep.settle(player, placed);
	}

	/**
	 * Le corps du joueur va-t-il de son dernier placement à la pose {@code pose}, pieds locaux {@code feet}, sans rien toucher
	 * ({@link CarrySweep#bodyCarried}) ? Vaisseau téléporté depuis : l'arrivée seule est jugée, à sa pose courante.
	 */
	private static boolean bodyCarried(ServerPlayer player, ShipEntity ship, ShipAttachment attachment, ShipTransform pose, Vec3 feet) {
		if (teleportedSincePlacement(ship, attachment)) {
			return pose == ship.getTransform() && CarrySweep.bodyFree(player, ship, feet);
		}
		return attachment.lastPlacedPose != null && attachment.lastPlacedFeet != null && CarrySweep.bodyCarried(player, ship, attachment.lastPlacedPose,
			attachment.lastPlacedFeet, attachment.lastPlacedTick, pose, feet);
	}

	/**
	 * Le vaisseau amène un bloc du monde contre le joueur : pieds locaux où ce bloc le retient à bord ({@link TerrainBody#carry}, la règle de
	 * son client et de {@link #stepStart}), de son dernier placement à la pose courante. Son client, qui voit le vaisseau en retard, y arrive
	 * quelques ticks plus tard. Null s'il n'a pas la place (serré contre le vaisseau), s'il sort de ses limites, ou si un autre vaisseau est sur
	 * le chemin. Le balayage se contente de la boîte droite : son corps a pu mordre le bloc avant elle, il en est d'abord sorti.
	 */
	private static @Nullable Vec3 heldFeet(ServerPlayer player, ShipEntity ship, ShipAttachment attachment) {
		session(player).heldSearches++;
		ShipTransform last = attachment.lastPlacedPose;
		if (last == null || attachment.lastPlacedFeet == null || teleportedSincePlacement(ship, attachment)) {
			return null;
		}
		ShipTransform pose = ship.getTransform();
		AABB before = AttachFrames.localBox(player, attachment.lastPlacedFeet);
		AABB body = AttachFrames.localBox(player, attachment.feet);
		if (TerrainBody.tooFar(last, before, pose, body)) {
			return null;
		}
		if (!TerrainBody.isFree(player.level(), last, before)) {
			before = attachment.wedged ? null : TerrainBody.beside(player.level(), last, before,
				AttachFrames.box(player.getBbWidth(), player.getBbHeight(), attachment.lastPlacedPosition));
			if (before == null) {
				return null;
			}
		}
		Vec3 held = TerrainBody.carry(player.level(), ship.getStorage(), last, before, pose, body);
		Vec3 feet = held == null ? null : attachment.feet.add(held);
		return feet == null || outOfBounds(player, ship, feet) || !CarrySweep.clearOfShips(player, ship, last, attachment.lastPlacedFeet,
			attachment.lastPlacedTick, pose, feet) ? null : feet;
	}

	/** Œil monde du joueur à son dernier placement : son corps y était libre. */
	private static Vec3 lastEye(ServerPlayer player, ShipAttachment attachment) {
		return attachment.lastPlacedPose != null && attachment.lastPlacedFeet != null
			? AttachFrames.eyeWorld(attachment.lastPlacedPose, attachment.lastPlacedFeet, player.getEyeHeight()) : player.getEyePosition();
	}

	/**
	 * Pieds monde d'un joueur dont la boîte droite mord un bloc ({@link ShipAttachment#wedged}) et qui quitte le vaisseau, son œil en
	 * {@code eye}, point que son corps a atteint. Laissé tel quel, il traverserait ce bloc : la physique vanilla ignore ce qu'une boîte
	 * recoupe déjà. Il est donc posé dans une boîte libre qui contient son œil : debout, sinon allongé, comme vanilla dans un passage d'un
	 * bloc de haut (la case de l'œil, libre, y suffit).
	 */
	private static Vec3 unwedged(ServerPlayer player, @Nullable ShipEntity ship, Vec3 eye) {
		Vec3 wanted = eye.subtract(0.0, player.getEyeHeight(), 0.0);
		Vec3 standing = CarrySweep.boxAround(player, ship, eye, player.getBbHeight(), wanted);
		if (standing != null) {
			return standing;
		}
		EntityDimensions crawling = player.getDimensions(Pose.SWIMMING);
		Vec3 low = eye.subtract(0.0, crawling.eyeHeight(), 0.0);
		Vec3 lying = CarrySweep.boxAround(player, ship, eye, crawling.height(), low);
		player.setPose(Pose.SWIMMING);
		return lying != null ? lying : low;
	}

	/**
	 * Le porteur a-t-il été téléporté par le serveur ({@link ShipEntity#markTeleported}) depuis le dernier placement du joueur ?
	 * Compteur relevé au placement, pas une comparaison de ticks : une téléportation entre deux ticks (commande) et une téléportation
	 * dans le tick avant le placement comptent toutes deux pour le seul placement suivant, jamais pour celui d'après.
	 */
	private static boolean teleportedSincePlacement(ShipEntity ship, ShipAttachment attachment) {
		return ship.teleportCount() != attachment.lastPlacedTeleports;
	}

	/**
	 * Désassemblage du vaisseau : pieds monde où poser un joueur à bord, que le redressement de la grille mènerait en {@code target}. Quand le
	 * serveur contrôle ses déplacements, il n'y va que par un chemin libre depuis sa position ({@link CarrySweep#clear}) ; sinon il reste où il
	 * est. Sa boîte droite dans un bloc du monde (vaisseau penché contre la roche) : il part de la boîte libre qui contient son œil ; null s'il
	 * n'y tient pas debout.
	 */
	public static @Nullable Vec3 disassemblyPlace(ServerPlayer player, ShipEntity ship, Vec3 target) {
		if (!sweepChecked(player)) {
			return target;
		}
		ShipAttachment attachment = ShipAttachable.of(player);
		Vec3 from = attachment != null && attachment.wedged
			? CarrySweep.boxAround(player, ship, player.getEyePosition(), player.getBbHeight(), player.position()) : player.position();
		return from != null && CarrySweep.clear(player, ship, from, target, player.level().getGameTime()) ? target : from;
	}

	/** Pieds monde imposés, sortis des jeux de contact (monde et vaisseaux) quand le serveur contrôle les déplacements. */
	public static Vec3 settled(ServerPlayer player, Vec3 feet) {
		return sweepChecked(player) ? CarrySweep.settle(player, feet) : feet;
	}

	/** Départ d'un pas : pieds locaux, et blocs du monde à la pose où la boîte y est jugée. */
	private record StepStart(Vec3 feet, ShipWorldShapes world) {
	}

	/**
	 * Départ d'un pas à la pose {@code pose} : les pieds du dernier pas accepté, jugés à la pose de ce pas (à la pose courante après une
	 * attache imposée, où le serveur a placé le joueur) ; ou, si le vaisseau a depuis amené un bloc du monde contre le joueur, la place où
	 * ce bloc l'a retenu, calculée par le serveur comme par le client ({@link TerrainBody#carry}, docs/TRAVERSEE_DESIGN.md).
	 * {@code collides} : faux en créatif, comme vanilla, ou quand même ce report n'expliquerait pas les pieds annoncés (pas refusé d'avance).
	 */
	private static StepStart stepStart(ServerPlayer player, Session session, ShipEntity ship, ShipAttachment attachment, ShipTransform pose,
		boolean collides) {
		ShipTransform last = Double.isNaN(session.lastPoseTick) ? ship.getTransform() : historicalPose(ship, session.lastPoseTick);
		Vec3 held = collides ? TerrainBody.carry(player.level(), ship.getStorage(), last, pose, AttachFrames.localBox(player, attachment.feet)) : null;
		return held == null || held == Vec3.ZERO ? new StepStart(attachment.feet, new ShipWorldShapes(player.level(), last))
			: new StepStart(attachment.feet.add(held), new ShipWorldShapes(player.level(), pose));
	}

	/**
	 * Pieds monde d'un joueur qui quitte le vaisseau de lui-même : hors des blocs du monde et de ceux du vaisseau, par la même règle que son
	 * client. Sans place (son corps est déjà dans un bloc à la pose annoncée), il reste à l'œil, et le balayage qui suit l'arrête devant ce bloc.
	 */
	private static Vec3 leavingFeet(ServerPlayer player, ShipEntity ship, ShipTransform pose, Vec3 feet) {
		Vec3 atEye = AttachFrames.worldPosition(pose, feet, player.getEyeHeight());
		Vec3 free = TerrainBody.uprightPlace(player.level(), ship.getStorage(), player.getBbWidth(), player.getBbHeight(), atEye, pose,
			AttachFrames.localBox(player, feet));
		return free != null ? free : atEye;
	}

	/**
	 * Revendication (docs/TRAVERSEE_DESIGN.md) : le corps du joueur, droit dans le vaisseau aux pieds annoncés, donc penché dans le monde,
	 * ne recoupe aucun bloc du monde (jeu de contact exclu), à la pose que voyait son client. Il contient l'œil, comme la boîte droite de
	 * {@link #worldFree} : libres tous les deux, aucune paroi ne les sépare. Les autres vaisseaux, et la pose courante, sont jugés par le
	 * balayage qui suit ({@link CarrySweep#bodyFree} répond pour les deux à la fois).
	 */
	private static boolean clearOfTerrain(ServerPlayer player, ShipTransform pose, ShipLocalMovePayload move) {
		return TerrainBody.isFree(player.level(), pose, AttachFrames.box(player.getBbWidth(), (float) contactHeight(player, move), move.feet()));
	}

	/**
	 * Hauteur de la boîte des tests de nouveau contact : celle que connaît le serveur, ou celle d'un joueur accroupi si le client
	 * l'annonce (la pose du serveur suit d'un tick la touche reçue : s'accroupir pour entrer sous un plafond bas n'est pas un
	 * nouveau contact).
	 */
	private static double contactHeight(ServerPlayer player, ShipLocalMovePayload move) {
		double height = player.getBbHeight();
		return move.has(ShipLocalMovePayload.CROUCHING) ? Math.min(height, player.getDimensions(Pose.CROUCHING).height()) : height;
	}

	/**
	 * Revendication (1.H2) : la boîte vanilla du joueur, à l'œil annoncé transformé par la pose retenue, ne recoupe aucun bloc du
	 * monde (contacts de surface et jeu de contact exclus). Testée en coordonnées monde, elle est exacte quelle que soit la pose du
	 * vaisseau : le client honnête revendique depuis la position où sa physique vanilla l'a laissé, libre.
	 */
	private static boolean worldFree(ServerPlayer player, Vec3 eye) {
		Vec3 feet = eye.subtract(0.0, player.getEyeHeight(), 0.0);
		AABB box = AttachFrames.box(player.getBbWidth(), player.getBbHeight(), feet).deflate(AttachSettings.contactSlack);
		return player.level().noBlockCollision(null, box);
	}

	private static ShipTransform historicalPose(ShipEntity ship, double poseTick) {
		ShipTransform pose = ship.poseHistory().at(poseTick);
		return pose != null ? pose : ship.getTransform();
	}

	private static Vec3 clampSpeed(Vec3 velocity) {
		return clampLength(velocity, MAX_LOCAL_SPEED);
	}

	private static Vec3 clampLength(Vec3 velocity, double max) {
		double length = velocity.length();
		return length > max ? velocity.scale(max / length) : velocity;
	}

	// --- Bornes du déplacement à bord (audit de sécurité du 2026-12-05, 1.H2) --------------------

	/**
	 * Le serveur contrôle-t-il les déplacements de ce joueur ? Comme l'anticheat vanilla : pas pour le propriétaire d'une partie
	 * solo, ni quand la règle {@code PLAYER_MOVEMENT_CHECK} est coupée. Pas maximal, seau de pas, limites du vaisseau et vol sans
	 * appui en dépendent, l'élan en apesanteur aussi ({@link DriftGuard}) : le solo garde son comportement d'avant l'audit. Sans propriétaire
	 * (serveur dédié), rien n'est alloué : lu à chaque fin de tick de chaque joueur par le garde des coques.
	 */
	public static boolean movementChecked(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		// Seul un serveur intégré a un propriétaire (isSingleplayerOwner le vérifie aussi) : nameAndId() alloue.
		return !(server.isSingleplayer() && server.isSingleplayerOwner(player.nameAndId())) && player.level().getGameRules().get(GameRules.PLAYER_MOVEMENT_CHECK);
	}

	/** Boîte locale aux pieds {@code feet} hors des limites des blocs du vaisseau élargies de la marge du serveur. */
	static boolean outOfBounds(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		AABB bounds = AttachFrames.localBounds(ship);
		return bounds == null || !AttachFrames.localBox(player, feet).intersects(bounds.inflate(AttachSettings.serverBoundsMargin));
	}

	/** Prend la distance d'un pas dans le seau de pas du joueur ; faux s'il n'y en a pas assez ({@link StepBudget}). */
	private static boolean takeStepBudget(ServerPlayer player, Session session, double distance) {
		return session.stepBudget.tryTake(distance, player.level().getServer().getTickCount(), Util.getNanos(), AttachSettings.stepBudgetPerTick,
			AttachSettings.stepBudgetCapacity);
	}

	/**
	 * Fin de tick, joueur attaché dont le serveur contrôle les déplacements : {@link Reason#OUT_OF_BOUNDS} si sa position tenue
	 * est hors des limites élargies (blocs retirés sous lui, client muet), {@link Reason#FLOATING} s'il est resté plus de
	 * {@link #maxUnsupportedTicks} ticks serveur sans aucun bloc autour, null sinon. Le compteur avance d'un tick par appel,
	 * que le client envoie des pas ou non (comme le compteur de vol vanilla), sauf en descente ({@link #descending}) ; il reste à
	 * zéro en apesanteur, où rien ne limite la dérive : au retour de la gravité, le joueur a de nouveau tout son délai.
	 */
	private static @Nullable Reason floatingReason(ServerPlayer player, Session session, ShipEntity ship, ShipAttachment attachment) {
		Vec3 feet = attachment.actualFeet();
		if (outOfBounds(player, ship, feet)) {
			return Reason.OUT_OF_BOUNDS;
		}
		if (mayFloat(player) || blocksAround(player, ship, feet)) {
			resetFloating(session);
			return null;
		}
		Vec3 gravity = ShipLocalGravity.at(ship, ship.getTransform(), player, feet);
		double g = gravity.length();
		if (!(g > SuitSettings.freeOrientationExitGravity)) {
			// Apesanteur (seuil de la dérive, ZeroGravityDrift) : le joueur dérive sans tomber.
			resetFloating(session);
			return null;
		}
		if (descending(player, session, attachment, gravity.scale(1.0 / g))) {
			return null;
		}
		session.unsupportedTicks++;
		return session.unsupportedTicks > maxUnsupportedTicks(g) ? Reason.FLOATING : null;
	}

	/** Compteur de vol sans appui à zéro (appui, vol permis, apesanteur, attache). */
	private static void resetFloating(Session session) {
		session.unsupportedTicks = 0;
		session.floatDeepest = Double.NaN;
		session.lastFallTick = Long.MIN_VALUE / 2;
	}

	/**
	 * Descente, non comptée comme vol (règle vanilla de {@code clientIsFloating} : déplacement vertical sous −0,03125) : le dernier
	 * pas accepté descend de plus de {@link AttachSettings#fallPerTick} par tick selon la gravité locale ({@code down}), vers un
	 * point plus bas que tous ceux atteints depuis le dernier appui, il y a au plus {@link #FALL_GRACE_TICKS} ticks (des paquets
	 * groupés par le réseau laissent des ticks sans pas). Un client qui alterne montées et descentes ne tombe que sur ses nouveaux
	 * points bas : il ne plane pas plus longtemps que ne dure une chute jusqu'au bas des limites.
	 */
	private static boolean descending(ServerPlayer player, Session session, ShipAttachment attachment, Vec3 down) {
		long now = player.level().getGameTime();
		double depth = attachment.feet.dot(down);
		if (Double.isNaN(session.floatDeepest)) {
			session.floatDeepest = depth;
		} else if (depth > session.floatDeepest) {
			session.floatDeepest = depth;
			if (attachment.velocity.dot(down) > AttachSettings.fallPerTick) {
				session.lastFallTick = now;
			}
		}
		return now - session.lastFallTick <= FALL_GRACE_TICKS;
	}

	/**
	 * Vol permis à bord sans appui, avec les exemptions de l'anticheat vanilla : vol autorisé par le serveur ({@code allow-flight},
	 * voir {@link AttachSettings#judgeFloatingWhenFlightAllowed}), créatif (ou vol donné par un autre mod, {@code mayfly}),
	 * lévitation ; et celle du mod : jetpack utilisable (il brûle de l'hydrogène pour se maintenir, SuitTicker). L'apesanteur est jugée à
	 * part ({@link #floatingReason}). Pas le régime des chocs du personnage : il couvre aussi un joueur qui pèse dans le champ d'un vaisseau
	 * voisin ({@link PlayerImpacts#owns}).
	 */
	private static boolean mayFloat(ServerPlayer player) {
		return player.level().getServer().allowFlight() && !AttachSettings.judgeFloatingWhenFlightAllowed || player.getAbilities().mayfly
			|| SuitService.jetpackUsable(player) || player.hasEffect(MobEffects.LEVITATION);
	}

	/**
	 * Un bloc autre que l'air (du vaisseau, ou du monde à la pose courante, s'il est chargé) à moins de
	 * {@link AttachSettings#supportReach} de la boîte du joueur, dans toutes les directions (la gravité locale suit la pose) :
	 * la règle de {@code noBlocksAround} vanilla.
	 */
	static boolean blocksAround(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		AABB area = AttachFrames.localBox(player, feet).inflate(AttachSettings.supportReach);
		if (ShipLocalCollider.hasBlockIn(ship.getStorage(), area)) {
			return true;
		}
		// Sol du monde sous un pont surélevé, mur voisin de la coque.
		return player.level().getBlockStatesIfLoaded(ship.getTransform().toWorldAabb(area)).anyMatch(state -> !state.isAir());
	}

	/**
	 * Ticks sans appui tolérés sous la gravité locale {@code gravity} (hors apesanteur), comme {@code getMaximumFlyingTicks}
	 * vanilla : {@link AttachSettings#maxUnsupportedTicks} à la gravité vanilla d'un joueur (0,08), multipliés par {@code 0,08 / g}
	 * sous une gravité plus faible (un saut y dure plus longtemps).
	 */
	private static int maxUnsupportedTicks(double gravity) {
		return Mth.ceil(AttachSettings.maxUnsupportedTicks * Math.max(0.08 / gravity, 1.0));
	}

	/**
	 * Attache : l'état « en l'air » vanilla tiré du dernier paquet de position d'avant l'attache ne vaut plus (les paquets
	 * vanilla passent par la branche « passager » pendant l'attache et ne le mettront plus à jour) ; le compteur de vol repart
	 * de zéro. Il n'est plus remis à zéro à chaque tick : le vol à bord est jugé par {@link #floatingReason}.
	 */
	private static void clearVanillaFloating(ServerPlayer player) {
		if (player.connection != null) {
			((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$setClientFloating(false);
			player.connection.resetFlyingTicks();
		}
	}

}
