package com.spacecraft.ship;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.ThrusterFlames;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.content.block.ship.LandingPad;
import com.spacecraft.content.block.ship.RemoteControlBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.network.ShipSync;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.paint.LegacyPainter;
import com.spacecraft.paint.PaintSections;
import com.spacecraft.pressure.ship.RoomOxygenList;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.remote.RemoteEnd;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.autopilot.AutopilotController;
import com.spacecraft.remote.autopilot.AutopilotTickets;
import com.spacecraft.seat.SeatExits;
import com.spacecraft.seat.SeatRights;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.shield.ShipShield;
import com.spacecraft.ship.assembly.ShipSplitter;
import com.spacecraft.ship.assembly.ShipTopologyHooks;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarrySweep;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShapeChanges;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.attach.ShipPoseHistory;
import com.spacecraft.ship.attach.ShipPusher;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.LandingGears;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.control.ShipControlState;
import com.spacecraft.ship.control.ShipSeats;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.ShipDockState;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.grid.ShipFurnace;
import com.spacecraft.ship.grid.ShipGravityFields;
import com.spacecraft.ship.grid.ShipSuitSupport;
import com.spacecraft.ship.interact.ShipBlockGetter;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.physics.MassProperties;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.ShipSimulation;
import com.spacecraft.ship.physics.VehicleGravity;
import com.spacecraft.ship.physics.world.ShipPhysicsWorld;
import com.spacecraft.ship.physics.world.SimBody;
import com.spacecraft.ship.physics.world.SingleShipBody;
import com.spacecraft.ship.storage.ExtractedBlocks;
import com.spacecraft.ship.storage.ImportedBlock;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.weather.ShipRainColumns;
import com.spacecraft.ship.wheel.ShipWheels;
import com.spacecraft.ship.wheel.WheelCast;
import com.spacecraft.ship.wheel.WheelService;
import com.spacecraft.space.SpaceRules;
import com.spacecraft.space.orbit.OrbitTransitions;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Grille dynamique : un ensemble de blocs qui se déplace comme un corps rigide (option A de l'architecture).
 *
 * <p>La position de l'entité est celle du centre de masse dans le monde ; les blocs sont dans
 * {@link ShipBlockStorage} en coordonnées locales. La pose ({@link ShipTransform}) relie les deux :
 * {@code monde(p) = x + R·(p − c)}. Le serveur fait autorité ; le client reçoit contenu, deltas et poses
 * par des payloads dédiés et n'exécute aucune physique.
 *
 * <p>Pas de physique vanilla : pas de gravité, pas de collision, non sélectionnable, non poussable. Un
 * déplacement imposé de l'extérieur ({@code /tp}, changement de dimension, monture) passe par
 * {@link #setPos(double, double, double)}, qui le recopie dans l'état physique.
 *
 * <p>Un vaisseau dont les blocs n'ont pas pu être relus est <em>illisible</em> : son NBT de blocs d'origine
 * est conservé et réécrit tel quel, et il reste figé (ni physique, ni modification, ni désassemblage,
 * jamais supprimé automatiquement) jusqu'à ce que la cause soit corrigée (mod retiré, donnée corrompue).
 *
 * <p>États de mouvement ({@link MotionState}) : éveillé (simulé), endormi (au repos, plus simulé ; réveillé par
 * une force, une modification de ses blocs ou un changement du monde à son contact), garé (un train
 * d'atterrissage touche le sol : pose figée, ni simulation ni gravité, jusqu'à ce qu'une source de force le
 * réveille), ancré (station : masse infinie, jamais simulé), gelé (un chunk de sa trajectoire n'est pas chargé :
 * rien n'est intégré, vitesse conservée) et sous le monde (centre de masse sous {@code minY − 64} : arrêté et figé,
 * seul un pilote peut le déplacer, sans descendre ; ses blocs ne sont jamais supprimés).
 *
 * <p>Tick serveur en trois temps (P8, lot 0) : pendant le tick des entités, le pré-tick (grille de bord : réseau
 * électrique résolu, block entities tickées, quel que soit l'état de mouvement) et l'inscription au monde physique du
 * niveau ; en fin de tick du niveau ({@link ShipPhysicsWorld}), la simulation (forces dont le pilotage, contacts) puis
 * sommeil ou garage, et enfin le post-tick : passagers placés, tickets de chunks ({@link #wantsChunkTicket}), diffusion
 * des blocs modifiés et de la pose, état du HUD des pilotes. Les postes de
 * pilotage utilisent le système de passagers vanilla ({@link #positionRider}, sortie sûre) ; une entrée pilote non
 * nulle réveille le vaisseau ou le libère s'il est garé, un pilote immobile ne le fait pas.
 *
 * <p>Un vaisseau posé sans train d'atterrissage, amortisseurs actifs, ne s'endort pas : ses propulseurs compensent la
 * gravité et puisent dans ses batteries, comme dans Space Engineers (un train le gare et coupe cette consommation).
 * Inoccupé, il ne retient plus ses chunks au-delà de {@link ShipSettings#unoccupiedTicketTicks} : loin des joueurs, il
 * est figé avec son chunk et ne consomme plus rien.
 */
public class ShipEntity extends Entity {
	/** Orientation sauvegardée (x, y, z, w) ; la taille est vérifiée à la lecture. */
	private static final Codec<List<Double>> QUATERNION_CODEC = Codec.DOUBLE.listOf();
	/** Clé de l'usure des blocs vanilla ({@link VanillaWearEntry}), à part de {@code blocks} : son décodage refuse les clés inconnues. */
	private static final String VANILLA_WEAR_KEY = "vanilla_wear";
	/** Clé de la peinture ({@link PaintSections}), à part de {@code blocks} pour la même raison. */
	private static final String PAINT_KEY = "paint";

	/** Usure sauvegardée d'un bloc vanilla : position locale ({@link BlockPos#asLong}) et fraction de sa résistance. */
	private record VanillaWearEntry(long pos, float wear) {
		static final Codec<VanillaWearEntry> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.LONG.fieldOf("pos").forGetter(VanillaWearEntry::pos),
			Codec.FLOAT.fieldOf("wear").forGetter(VanillaWearEntry::wear)
		).apply(i, VanillaWearEntry::new));
	}

	private ShipBlockStorage storage = new ShipBlockStorage();
	private final MassProperties massProperties = new MassProperties();
	private final RigidBodyState body = new RigidBodyState();
	private final Vector3d centerOfMass = new Vector3d();
	/** Position monde du bloc local (0,0,0) à l'assemblage : sert de graine aux variantes aléatoires de modèles. */
	private BlockPos seedOrigin = BlockPos.ZERO;

	private boolean asleep = true;
	private boolean justWoke;
	private int restTicks;
	private boolean poseDirty;
	private final Long2ObjectLinkedOpenHashMap<BlockState> pendingChanges = new Long2ObjectLinkedOpenHashMap<>();

	/** Blocs illisibles au chargement : le vaisseau est figé. */
	private boolean unreadable;
	/** NBT de blocs d'origine d'un vaisseau illisible, réécrit tel quel (null si la clé était absente). */
	private @Nullable Tag unreadableBlocks;
	/** Relu d'une sauvegarde (voir {@link #loadedFromSave()}). */
	private boolean loadedFromSave;
	/** Le dernier bloc a été retiré en jeu : seul cas de suppression automatique (jamais au chargement). */
	private boolean emptiedInGame;
	/**
	 * Retenu par {@code EarthClearance} avant sa sortie de la Terre (voir {@link #isClearanceHeld()}) : son tick ne fait rien.
	 * Transitoire.
	 */
	private boolean clearanceHold;
	/** Vrai pendant la recopie de l'état physique dans la position de l'entité (pas de retour vers le corps). */
	private boolean applyingBody;
	/** Client : une pose serveur a été appliquée ; les positions vanilla sont désormais ignorées. */
	private boolean clientPoseApplied;

	private @Nullable ShipTransform cachedTransform;
	private @Nullable AABB cachedWorldBounds;
	/** {@link #cachedWorldBounds} est la boîte de l'entité (stockage vide) et non celle des blocs. */
	private boolean cachedWorldBoundsFromEntity;
	/** Volumes balayés des roues (tableau de {@code ShipWheels}, refait à chaque changement) vus par {@link #cachedWorldBounds}. */
	private double @Nullable [] cachedWheelBounds;
	private @Nullable ShipClientExtension clientExtension;
	/**
	 * Carte des colonnes de pluie (chantier « weather », {@code ShipRainShelter}), créée à la demande et lue par le seul fil du niveau
	 * de ce vaisseau : portée par l'entité, elle meurt avec elle (ni table globale, ni carte reprise par un autre vaisseau).
	 */
	private @Nullable ShipRainColumns rainColumns;

	/** Collisions avec le monde : échantillons de coque en cache, contacts, appui (serveur). */
	private final CollisionBody collisionBody = new CollisionBody();
	/** Garé (train d'atterrissage ou commande) : pose figée, ni simulation ni gravité. Sauvegardé. */
	private boolean parked;
	/** Station ancrée : masse infinie, jamais simulée. Sauvegardé. */
	private boolean anchored;
	/** Le dernier tick a été gelé (chunk indisponible) : sert à ne journaliser que les transitions. */
	private boolean frozen;
	/** Ticks consécutifs « quasi immobile, patin au contact » (garage automatique). */
	private int parkTicks;
	/** Garage automatique suspendu après un « park off » explicite, jusqu'à ce qu'aucun patin ne touche. */
	private boolean autoParkInhibited;
	/** Vérifier au prochain tick qu'un patin touche encore (vaisseau garé modifié, déplacé, chargé ou monde changé). */
	private boolean parkCheckPending;
	/** Centre de masse sous {@code minY − 64} au dernier tick : arrêté et figé (voir {@link #beginBelowWorld}). */
	private boolean belowWorld;
	/** Ticks consécutifs gelé (chunk indisponible) : au-delà d'un seuil, un vaisseau inoccupé rend ses chunks. */
	private int frozenTicks;
	/**
	 * Dernier tick d'activité (occupé, réveillé, vitesse imposée, déplacé, chargé ou créé) : durée de vie des tickets de
	 * chunks d'un vaisseau inoccupé. Non sauvegardé : un vaisseau rechargé repart avec un délai neuf.
	 */
	private long lastActivityTick = NO_ACTIVITY;
	/** Tick du dernier emballement journalisé ({@link #reportRunaway}), ou {@link #NO_ACTIVITY}. Non sauvegardé. */
	private long lastRunawayLog = NO_ACTIVITY;
	/**
	 * Tick de jeu de la dernière intégration de la physique, ou {@link #NOT_SIMULATED} (HUD : poussée réelle, pas une valeur
	 * d'avant l'arrêt). Daté et non booléen : un vaisseau que vanilla ne tique pas ne repasse pas par {@link #beginPhysics},
	 * un booléen garderait l'état d'un tick passé.
	 */
	private long simulatedTick = NOT_SIMULATED;
	/** Les tickets de chunks ont été rendus faute d'occupant (journalisé une fois par épisode). */
	private boolean ticketAbandoned;

	// Pilotage et blocs fonctionnels à bord (P2b).
	private final ShipSeats seats = new ShipSeats();
	private final ShipControlState control = new ShipControlState();
	/** Roues à bord et jeu de roues du corps dont il est le repère (WHEELS_DESIGN, lot R2) ; serveur. */
	private final ShipWheels wheels = new ShipWheels();
	private final ShipChunkTicket chunkTicket = new ShipChunkTicket();
	/** Serveur : block entities de nos blocs à bord, grille et réseau électrique (créé à la demande). */
	private @Nullable ShipBlockEntityHost blockEntityHost;
	/** Recharge des combinaisons aux postes de pilotage (P5), nœud du réseau électrique du vaisseau ; serveur. */
	private @Nullable ShipSuitSupport suitSupport;
	/** Dernière pose notée dans le registre des vaisseaux ({@link ShipRegistry}), serveur. */
	private @Nullable Vec3 registeredPosition;
	private final Quaterniond registeredRotation = new Quaterniond();
	/** Poste demandé par {@link #trySeat} pendant {@code startRiding} (lu par canAddPassenger/addPassenger). */
	private @Nullable BlockPos pendingSeat;

	/** Serveur : poses des derniers ticks (vie à bord, P3) : validation et conversion des positions annoncées par les clients. */
	private final ShipPoseHistory poseHistory = new ShipPoseHistory();
	/** Cases dont la forme a grandi récemment (dixième passage, B-1 : preuve des « formes changées » d'un écrasement). */
	private final ShapeChanges shapeChanges = new ShapeChanges();
	/** Serveur : tick de la dernière téléportation signalée ({@link #markTeleported}), jamais si {@code Long.MIN_VALUE}. */
	private long teleportTick = Long.MIN_VALUE;
	/** Serveur : téléportations signalées depuis le chargement ({@link #markTeleported}), relevées au placement des joueurs portés. */
	private int teleports;

	/** Serveur : pièces pressurisées à bord (P7), créées à la demande (bouche, dépôt d'O2 relu, commande). */
	private @Nullable ShipRoomManager rooms;
	/** NBT brut de l'O2 des pièces d'un vaisseau illisible, réécrit tel quel (comme ses blocs). */
	private @Nullable Tag unreadableRoomOxygen;
	/** NBT brut de l'usure des blocs vanilla d'un vaisseau illisible, réécrit tel quel (comme ses blocs). */
	private @Nullable Tag unreadableVanillaWear;
	/** NBT brut de la peinture d'un vaisseau illisible, réécrit tel quel (comme ses blocs). */
	private @Nullable Tag unreadablePaint;

	/**
	 * Époque de transit (P6b, sauvegardée) : incrémentée à chaque changement de dimension orbital et notée dans
	 * {@link ShipRegistry}. Une copie chargée d'époque inférieure à celle du registre est périmée (plantage entre deux
	 * sauvegardes) : elle ne fait plus rien et est retirée en fin de tick ({@link #isStaleCopy()}).
	 */
	private long transitEpoch;
	/** Copie périmée détectée au chargement (garde anti-duplication) : ni tick, ni index, retirée en fin de tick. */
	private boolean staleCopy;
	/** A remplacé, à son arrivée, une copie plus ancienne du même niveau (M14) ; transitoire, lu une fois ({@code ShipSaves}). */
	private boolean supersededOlderCopy;
	/** Champs de gravité artificielle à bord (P6b), repère local ; client et serveur. */
	private final ShipGravityFields gravityFields = new ShipGravityFields(() -> ShipManager.markFieldsChanged(this));
	/** Attraction des générateurs, s'il porte des roues ; serveur. */
	private final VehicleGravity vehicleGravity = new VehicleGravity(this);
	/**
	 * Propriétaire (joueur qui a assemblé le vaisseau) et son nom au moment de l'assemblage, sauvegardés ; null pour un
	 * vaisseau assemblé par commande ou d'avant la protection des vaisseaux ({@link ShipOwnership}). Serveur.
	 */
	private @Nullable UUID owner;
	private @Nullable String ownerName;
	/** Liens d'amarrage et groupe (P8, lot B ; vide au lot 0), sauvegardés sous la clé {@code dock}. Serveur. */
	private final ShipDockState dock = new ShipDockState();
	/** Bouclier de la construction que porte ce vaisseau (docs/SHIELD_FIELD_DESIGN.md). Serveur. */
	private final ShipShield shield = new ShipShield();
	/** Occupé (joueur assis ou attaché) au pré-tick de ce tick : tickets de chunks du post-tick. Serveur. */
	private boolean tickOccupied;
	/** Physique de ce tick commandée par le pilote sous le monde : la descente est bornée après l'intégration. */
	private boolean belowWorldPilotStep;

	/** État de mouvement, pour l'affichage et les tests. */
	public enum MotionState {
		ACTIVE, ASLEEP, PARKED, ANCHORED, FROZEN, BELOW_WORLD
	}

	private static final long NO_ACTIVITY = Long.MIN_VALUE;
	/** Délai minimal (ticks) entre deux emballements journalisés pour un même vaisseau : une minute. */
	private static final long RUNAWAY_LOG_INTERVAL = 1200;
	/** Physique jamais intégrée depuis la création, le chargement ou le dernier début de physique. */
	private static final long NOT_SIMULATED = Long.MIN_VALUE;
	/** Profondeur sous {@code minY} (blocs) où un vaisseau est arrêté, comme le seuil de {@code Entity#checkBelowWorld}. */
	public static final int BELOW_WORLD_MARGIN = 64;
	/** Délai (ticks) entre deux changements de poste d'un même joueur : un client qui inonde le serveur n'y gagne rien. */
	public static final int SEAT_CHANGE_COOLDOWN_TICKS = 10;

	public ShipEntity(EntityType<? extends ShipEntity> type, Level level) {
		super(type, level);
		this.noPhysics = true;
		this.blocksBuilding = false;
	}

	/**
	 * Crée un vaisseau à partir de blocs déjà retirés du monde : le bloc local {@code p} est placé en
	 * {@code origin + p}, orientation identité.
	 */
	public static ShipEntity create(ServerLevel level, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = new ShipEntity(ModEntities.SHIP, level);
		ship.seedOrigin = origin.immutable();
		reconnectStoredTubes(ship, storage, "créé");
		ship.replaceStorage(storage);
		ship.body.position.set(origin.getX(), origin.getY(), origin.getZ()).add(ship.centerOfMass);
		ship.applyBodyToEntity();
		return ship;
	}

	/**
	 * Bras de tous les tubes d'un stockage qui devient celui d'un vaisseau (création, morceau, relecture) ramenés à la règle du
	 * réseau ({@link ConveyorTubeBlock#reconnectAll}), avant que le client ne reçoive le contenu ; journalisé s'il y en avait de
	 * périmés.
	 */
	private static void reconnectStoredTubes(ShipEntity ship, ShipBlockStorage storage, String moment) {
		int fixed = ConveyorTubeBlock.reconnectAll(storage);
		if (fixed > 0) {
			SpaceCraft.LOGGER.info("Vaisseau {} {} : bras de {} tube(s) convoyeur(s) recalculé(s) (règle du réseau)", ship.getStringUUID(), moment, fixed);
		}
	}

	// --- Accès ---------------------------------------------------------------------------------

	/** Blocs en coordonnées locales. Lecture seule : passer par {@link #setBlockState} pour modifier. */
	public ShipBlockStorage getStorage() {
		return storage;
	}

	public BlockState getBlockState(BlockPos local) {
		return storage.getBlockState(local);
	}

	public BlockPos getSeedOrigin() {
		return seedOrigin;
	}

	public double getMass() {
		return massProperties.mass();
	}

	/** 1/M ; 0 pour une station ancrée (masse infinie) ou un vaisseau vide. */
	public double getInverseMass() {
		double mass = getMass();
		return anchored || mass <= 0.0 ? 0.0 : 1.0 / mass;
	}

	/** Inverse du tenseur d'inertie autour du centre de masse, repère local ; nul pour une station ancrée. */
	public Matrix3d getInverseInertia(Matrix3d dest) {
		return anchored ? dest.zero() : ShipPhysics.invertInertia(getInertia(new Matrix3d()), dest);
	}

	/**
	 * Distance maximale entre le centre de masse et un coin de la boîte des blocs (vitesse des extrémités en rotation), volumes
	 * balayés des roues compris (serveur, WHEELS_DESIGN risque 2). Règle tenue par le garde des coques, qui la lit une fois par tick
	 * ({@code HullGuard#facts}) : tout changement des blocs, du centre de masse ou des roues d'un vaisseau chargé passe par
	 * {@code invalidatePose} ou {@link ShipManager#markMoved} avant la lecture suivante.
	 */
	public double getBoundingRadius() {
		BoundingBox bounds = storage.bounds();
		if (bounds == null) {
			return 0.0;
		}
		double[] wheelBounds = WheelService.cachedLocalBounds(this);
		if (wheelBounds == null) {
			double dx = Math.max(Math.abs(bounds.minX() - centerOfMass.x), Math.abs(bounds.maxX() + 1 - centerOfMass.x));
			double dy = Math.max(Math.abs(bounds.minY() - centerOfMass.y), Math.abs(bounds.maxY() + 1 - centerOfMass.y));
			double dz = Math.max(Math.abs(bounds.minZ() - centerOfMass.z), Math.abs(bounds.maxZ() + 1 - centerOfMass.z));
			return Math.sqrt(dx * dx + dy * dy + dz * dz);
		}
		double dx = Math.max(Math.abs(Math.min(bounds.minX(), wheelBounds[0]) - centerOfMass.x),
			Math.abs(Math.max(bounds.maxX() + 1, wheelBounds[3]) - centerOfMass.x));
		double dy = Math.max(Math.abs(Math.min(bounds.minY(), wheelBounds[1]) - centerOfMass.y),
			Math.abs(Math.max(bounds.maxY() + 1, wheelBounds[4]) - centerOfMass.y));
		double dz = Math.max(Math.abs(Math.min(bounds.minZ(), wheelBounds[2]) - centerOfMass.z),
			Math.abs(Math.max(bounds.maxZ() + 1, wheelBounds[5]) - centerOfMass.z));
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/** Centre de masse local. */
	public Vector3dc getCenterOfMass() {
		return centerOfMass;
	}

	/** Tenseur d'inertie autour du centre de masse, repère local. */
	public Matrix3d getInertia(Matrix3d dest) {
		return massProperties.inertiaAboutCenterOfMass(dest);
	}

	/** Pose courante (serveur : état physique ; client : pose interpolée du tick courant). */
	public ShipTransform getTransform() {
		if (cachedTransform == null) {
			cachedTransform = new ShipTransform(body.position, body.rotation, centerOfMass);
		}
		return cachedTransform;
	}

	public Vector3dc getVelocity() {
		return body.velocity;
	}

	public Vector3dc getAngularVelocity() {
		return body.angularVelocity;
	}

	public boolean isAsleep() {
		return asleep;
	}

	public boolean isParked() {
		return parked;
	}

	public boolean isAnchored() {
		return anchored;
	}

	/** Le dernier tick a été gelé : un chunk de la zone balayée par le vaisseau n'est pas chargé. */
	public boolean isFrozen() {
		return frozen;
	}

	/** Centre de masse sous {@code minY − 64} au dernier tick : vaisseau arrêté et figé. */
	public boolean isBelowWorld() {
		return belowWorld;
	}

	/**
	 * La physique a été intégrée au tick de jeu en cours (ni endormi, ni garé, ni ancré, ni gelé, ni figé sous le monde). À lire
	 * entre l'étape de physique et la fin du tick (post-tick, phases de fin de tick du niveau, GameTests) : avant la physique
	 * (pré-tick), il vaut faux. Faux aussi pour un vaisseau que vanilla n'a pas tické à ce tick (chunk pas encore « entity
	 * ticking ») : ni inscrit ni simulé. Sous {@code /tick freeze}, le temps de jeu n'avance pas : la valeur d'avant le gel reste.
	 */
	public boolean wasSimulatedLastTick() {
		return simulatedTick == level().getGameTime();
	}

	/**
	 * Vrai si le vaisseau est porté : garé, ancré, ou en appui sur le monde au dernier tick simulé. Un vaisseau
	 * porté peut s'endormir malgré la gravité ({@code GravityForce#keepsAwake}).
	 */
	public boolean isSupported() {
		return parked || anchored || collisionBody.isSupported();
	}

	public MotionState getMotionState() {
		if (anchored) {
			return MotionState.ANCHORED;
		}
		if (parked) {
			return MotionState.PARKED;
		}
		if (belowWorld) {
			return MotionState.BELOW_WORLD;
		}
		if (frozen) {
			return MotionState.FROZEN;
		}
		return asleep ? MotionState.ASLEEP : MotionState.ACTIVE;
	}

	/** État de collision (serveur) : échantillons de coque, contacts, appui, contact des trains d'atterrissage. */
	public CollisionBody getCollisionBody() {
		return collisionBody;
	}

	// --- Monde physique et amarrage (P8, lot 0) -------------------------------------------------

	/**
	 * Corps simulé de ce vaisseau pour le tick (serveur) : le sien ({@link SingleShipBody} : son état, sa masse et son
	 * inertie lues à l'appel), ou celui de son groupe amarré s'il en est le membre-repère (lot B,
	 * {@link ShipDockState#physicsBody}).
	 */
	public SimBody physicsBody() {
		SimBody custom = dock.physicsBody(this);
		return custom != null ? custom : new SingleShipBody(this, body);
	}

	/** Une source de forces du corps simulé demande qu'il reste éveillé (sommeil, garage). */
	private boolean bodyKeepsAwake() {
		SimBody custom = dock.physicsBody(this);
		return custom != null ? custom.keepsAwake() : ShipSimulation.anyKeepsAwake(this);
	}

	/** Masse vue par le contrôleur de vol (kg) : la sienne, ou celle de son groupe amarré (lot B). */
	public double physicsMass() {
		return dock.physicsMass(this);
	}

	/**
	 * Tenseur d'inertie autour du centre de masse vu par le contrôleur de vol, dans les axes de <b>ce</b> vaisseau : le
	 * sien, ou celui de son groupe amarré (lot B).
	 */
	public Matrix3d physicsInertia(Matrix3d dest) {
		return dock.physicsInertia(this, dest);
	}

	/**
	 * Commandes de vol actives (contrôleur) : le vaisseau a un poste de pilotage ou une commande à distance
	 * (REMOTE_CONTROL_DESIGN, D3 : amortisseurs d'un drone sans poste) et n'est pas en croisière d'après transition orbitale ;
	 * dans un groupe amarré, seul le membre de commande l'est (lot B).
	 */
	public boolean isFlightControlActive() {
		boolean own = seats.hasControls() && !control.isCoasting(level().getGameTime());
		return dock.isFlightControlActive(this, own);
	}

	/** Liens d'amarrage et appartenance à un groupe (vide au lot 0). */
	public ShipDockState dock() {
		return dock;
	}

	/** Bouclier de la construction que porte ce vaisseau. */
	public ShipShield shield() {
		return shield;
	}

	/**
	 * Pose et vitesses imposées par le corps qui porte ce vaisseau (membre d'un groupe amarré, lot B :
	 * {@code ClusterBody#writeBack}) : recopiées dans l'état physique <em>sans</em> passer par {@link #setPos} (pas de
	 * réveil, contacts et appui gardés). La diffusion de la pose reste à la charge de l'appelant. Serveur.
	 */
	public void setDerivedPose(Vector3dc position, Quaterniondc rotation, Vector3dc velocity, Vector3dc angularVelocity) {
		body.position.set(position);
		body.rotation.set(rotation);
		body.velocity.set(velocity);
		body.angularVelocity.set(angularVelocity);
		applyBodyToEntity();
	}

	/**
	 * Membre passif d'un groupe amarré (lot B) : reprend l'état de mouvement du membre-repère (endormi, garé, gelé, sous le
	 * monde, simulé au dernier tick) au lieu de simuler le sien ; tickets, index au repos et HUD suivent ainsi le groupe.
	 * Son ancrage propre est conservé (un groupe qui contient un membre ancré n'est jamais simulé). Serveur.
	 */
	public void mirrorMotionState(ShipEntity frame) {
		asleep = frame.asleep;
		parked = frame.parked;
		frozen = frame.frozen;
		frozenTicks = frame.frozenTicks;
		belowWorld = frame.belowWorld;
		simulatedTick = frame.simulatedTick;
		justWoke = false;
		restTicks = 0;
		parkTicks = 0;
		parkCheckPending = false;
	}

	/**
	 * Vrai si les blocs n'ont pas pu être relus au chargement : le vaisseau est figé et ses blocs d'origine
	 * sont conservés tels quels ({@link #getStorage()} n'en contient que la partie lisible, pour l'affichage).
	 */
	public boolean isUnreadable() {
		return unreadable;
	}

	/**
	 * AABB monde du vaisseau (tous ses blocs, et côté serveur les volumes balayés de ses roues : creuser sous un véhicule endormi le
	 * réveille), pour l'élagage et les requêtes spatiales. Même règle que {@link #getBoundingRadius} : un changement passe par
	 * {@code invalidatePose} ou {@link ShipManager#markMoved}.
	 */
	public AABB getWorldBounds() {
		double[] wheelBounds = WheelService.cachedLocalBounds(this);
		if (wheelBounds != cachedWheelBounds) {
			cachedWheelBounds = wheelBounds;
			cachedWorldBounds = null;
		}
		if (cachedWorldBounds == null) {
			BoundingBox local = storage.bounds();
			cachedWorldBoundsFromEntity = local == null;
			cachedWorldBounds = local == null ? getBoundingBox() : worldBoundsOf(getTransform(), local, wheelBounds);
		}
		return cachedWorldBounds;
	}

	/** Boîte monde des blocs (et des roues) à la pose donnée : calcul commun de {@link #getWorldBounds} et {@link #peekIndexBounds}. */
	private static AABB worldBoundsOf(ShipTransform pose, BoundingBox local, double @Nullable [] wheelBounds) {
		if (wheelBounds == null) {
			return pose.toWorldAabb(local.minX(), local.minY(), local.minZ(), local.maxX() + 1, local.maxY() + 1, local.maxZ() + 1);
		}
		return pose.toWorldAabb(Math.min(local.minX(), wheelBounds[0]), Math.min(local.minY(), wheelBounds[1]),
			Math.min(local.minZ(), wheelBounds[2]), Math.max(local.maxX() + 1, wheelBounds[3]), Math.max(local.maxY() + 1, wheelBounds[4]),
			Math.max(local.maxZ() + 1, wheelBounds[5]));
	}

	/**
	 * Index spatial de {@link ShipManager} (audit de sécurité du 2026-12-05, 5.H1) : la boîte que {@link #getWorldBounds} renverrait
	 * maintenant, <em>sans rien mettre en cache</em> (ni bornes ni transformation : l'index ne change jamais ce que voient les autres
	 * lecteurs, ni quand), ou null si ce serait la boîte de l'entité (stockage vide : le vaisseau est rendu par toute requête).
	 */
	public @Nullable AABB peekIndexBounds() {
		double[] wheelBounds = WheelService.cachedLocalBounds(this);
		if (cachedWorldBounds != null && wheelBounds == cachedWheelBounds) {
			return cachedWorldBoundsFromEntity ? null : cachedWorldBounds;
		}
		BoundingBox local = storage.bounds();
		if (local == null) {
			return null;
		}
		return worldBoundsOf(peekTransform(), local, wheelBounds);
	}

	/** Index des champs de {@link ShipManager} : boîte monde des champs de gravité actifs, sans rien mettre en cache, ou null sans champ. */
	public @Nullable AABB peekFieldBounds() {
		AABB local = gravityFields.activeBounds();
		return local == null ? null : peekTransform().toWorldAabb(local);
	}

	/** La pose que {@link #getTransform} renverrait maintenant, sans la mettre en cache. */
	private ShipTransform peekTransform() {
		return cachedTransform != null ? cachedTransform : new ShipTransform(body.position, body.rotation, centerOfMass);
	}

	/**
	 * Vrai si {@link #getWorldBounds} est en cache : sa valeur ne changera plus avant la prochaine invalidation de la pose (signalée
	 * à {@link ShipManager#markMoved}) ou le prochain changement des roues (signalé de même).
	 */
	public boolean worldBoundsSettled() {
		return cachedWorldBounds != null && WheelService.cachedLocalBounds(this) == cachedWheelBounds;
	}

	/**
	 * Cases dont la forme de collision a grandi récemment (porte, trappe qui se ferme, bloc posé), à l'horloge de ce niveau
	 * (dixième passage, B-1) : seule preuve qu'un recouvrement vient de formes apparues sans mouvement ({@code HullPath.Crush}).
	 * Le contenu initial d'un vaisseau (assemblage, chargement) n'y est pas : un vaisseau apparu sur un joueur le coince.
	 */
	public ShapeChanges shapeChanges() {
		return shapeChanges;
	}

	/** Serveur : historique des poses (vide côté client). */
	public ShipPoseHistory poseHistory() {
		return poseHistory;
	}

	/**
	 * Serveur : la pose vient d'être déplacée par le serveur sans trajet ({@link #teleportPose}, déplacement venu d'ailleurs par
	 * {@link #setPos}), pas par la physique. Le joueur porté n'est alors pas balayé le long du saut : seule sa boîte d'arrivée est
	 * jugée ({@code CarrySweep}, audit du 2026-12-05, 1.H2).
	 */
	public void markTeleported() {
		teleportTick = level().getGameTime();
		teleports++;
	}

	/**
	 * Serveur : téléporté ({@link #markTeleported}) au tick {@code tick} ou depuis. Prudent (vrai aussi pour une téléportation faite
	 * dans le tick {@code tick}, avant sa pose) : pour les poses vues par un client ({@code poseTick}), jamais pour le placement des
	 * joueurs portés, qui suit {@link #teleportCount}.
	 */
	public boolean teleportedSince(double tick) {
		return teleportTick != Long.MIN_VALUE && teleportTick >= tick;
	}

	/** Serveur : nombre de téléportations signalées ({@link #markTeleported}) depuis le chargement du vaisseau. */
	public int teleportCount() {
		return teleports;
	}

	public @Nullable ShipClientExtension getClientExtension() {
		return clientExtension;
	}

	public void setClientExtension(@Nullable ShipClientExtension clientExtension) {
		this.clientExtension = clientExtension;
	}

	/** Carte des colonnes de pluie de ce vaisseau (voir le champ), créée au premier appel. Fil du niveau du vaisseau seulement. */
	public ShipRainColumns rainColumns() {
		ShipRainColumns columns = rainColumns;
		if (columns == null) {
			columns = new ShipRainColumns();
			rainColumns = columns;
		}
		return columns;
	}

	// --- Modification (serveur) ----------------------------------------------------------------

	/**
	 * Change un bloc local (serveur). Le centre de masse est recalculé et la position décalée de
	 * {@code R·(c' − c)} pour que les autres blocs ne bougent pas. Le changement est diffusé au tick suivant.
	 * Le NBT de block entity de la position est effacé si le bloc change ({@link ShipBlockStorage#setBlockState}).
	 * Sans effet sur un vaisseau illisible.
	 *
	 * <p>Tubes convoyeurs : il n'y a pas de mises à jour de voisinage vanilla dans le stockage d'un vaisseau, et toute écriture
	 * d'un bloc de bord passe par ici (hors poses et retraits en masse, qui font de même par {@link #reconnectTubes}). Un tube
	 * écrit ici reçoit les bras de ses voisins de bord, quel que soit l'état fourni (palier de soudure, case d'un plan…), et
	 * les tubes voisins d'un bloc changé sont recalculés ({@link #reconnectTubesAround}) : comme {@code onPlace} et
	 * {@code updateShape} dans le monde.
	 */
	public BlockState setBlockState(BlockPos local, BlockState state) {
		if (unreadable) {
			SpaceCraft.LOGGER.warn("Vaisseau {} illisible : modification de bloc ignorée en {}", getId(), local.toShortString());
			return storage.getBlockState(local);
		}
		boolean server = !level().isClientSide();
		if (server) {
			state = ConveyorTubeBlock.connected(state, storage::getBlockState, local);
		}
		boolean worn = server && storage.vanillaWearCount() > 0 && storage.getVanillaWear(local) > 0.0F;
		BlockState previous = storage.setBlockState(local, state);
		if (worn && storage.getVanillaWear(local) <= 0.0F) {
			// Usure vanilla effacée avec le bloc (autre bloc, ou retrait) : la fissure envoyée aux joueurs l'est aussi.
			VanillaBlockDamage.clearShipCrack(this, local.immutable());
		}
		if (previous == state) {
			return previous;
		}
		shapeChanges.onChanged(local, previous, state, level().getGameTime());
		double previousMass = BlockMass.of(previous);
		double mass = BlockMass.of(state);
		// Simple changement d'état à masse égale (palier de construction, jauge d'une batterie) : centre de masse inchangé.
		boolean massChanged = previousMass != mass || previous.getBlock() != state.getBlock();
		if (massChanged) {
			if (!previous.isAir()) {
				massProperties.remove(local.getX(), local.getY(), local.getZ(), previousMass);
			}
			if (!state.isAir()) {
				massProperties.add(local.getX(), local.getY(), local.getZ(), mass);
			}
		}
		onLocalBlockChanged(local.immutable(), previous, state);
		if (rooms != null && !level().isClientSide()) {
			// Pièces de bord : celles de la case et de ses voisines seront refaites (P7), si l'étanchéité change.
			rooms.onBlockChanged(local, previous, state, level().getGameTime());
		}
		if (massChanged) {
			recenter();
		}
		boolean shapeChanged = changesCollisions(local, previous, state);
		if (shapeChanged) {
			collisionBody.invalidateHull();
		}
		if (!level().isClientSide()) {
			pendingChanges.put(local.asLong(), state);
			if (massChanged || shapeChanged) {
				// Un état visible (jauge d'une batterie) ne change ni la pose ni le centre de masse : pas de pose de plus à diffuser,
				// le changement de bloc part seul (flushBlockChanges).
				poseDirty = true;
			}
			emptiedInGame = storage.isEmpty();
			if (shapeChanged) {
				// Forme, masse et appui ont changé : nouvelle vérification des contacts (ou des patins, s'il est garé).
				wakeUp();
			}
		}
		if (server && !ConveyorTubeBlock.isArmsOnlyChange(previous, state) && !ConveyorConnectable.keepsConnections(previous, state)) {
			// Avant la scission éventuelle : les tubes voisins prennent ou perdent leur bras vers ce bloc (pas pour un état visible ou un
			// bloc qui garde ses faces reliées : jauge, cœur).
			reconnectTubesAround(local);
		}
		invalidatePose();
		if (server && !previous.isAir() && state.isAir() && !(ForceFieldBlock.is(previous) && ForceFieldBlock.isInner(this::getBlockState, local, previous))) {
			// Bloc retiré : le vaisseau a pu être coupé en morceaux (scission, P8 lot C). Le milieu d'un voile ne tient que du voile.
			ShipTopologyHooks.onBlockRemoved(this, local.immutable());
		}
		return previous;
	}

	/** Serveur : recalcule les bras des tubes voisins de {@code local} (un seul niveau : changer un bras ne change aucun accès). */
	private void reconnectTubesAround(BlockPos local) {
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (Direction side : Direction.values()) {
			cursor.setWithOffset(local, side);
			BlockState neighbour = storage.getBlockState(cursor);
			if (neighbour.getBlock() instanceof ConveyorTubeBlock) {
				BlockState connected = ConveyorTubeBlock.connected(neighbour, storage::getBlockState, cursor);
				if (connected != neighbour) {
					setBlockState(cursor.immutable(), connected);
				}
			}
		}
	}

	/**
	 * Serveur : recalcule les bras des tubes situés en {@code positions} ou à côté (poses et retraits en masse de la fusion et
	 * de la scission, qui écrivent le stockage sans passer par {@link #setBlockState}).
	 */
	private void reconnectTubes(LongCollection positions) {
		LongOpenHashSet seen = new LongOpenHashSet();
		for (LongIterator it = positions.iterator(); it.hasNext(); ) {
			long key = it.nextLong();
			reconnectTube(key, seen);
			for (Direction side : Direction.values()) {
				reconnectTube(BlockPos.offset(key, side), seen);
			}
		}
	}

	private void reconnectTube(long key, LongOpenHashSet seen) {
		if (!seen.add(key)) {
			return;
		}
		BlockPos pos = BlockPos.of(key);
		BlockState state = storage.getBlockState(pos);
		if (state.getBlock() instanceof ConveyorTubeBlock) {
			BlockState connected = ConveyorTubeBlock.connected(state, storage::getBlockState, pos);
			if (connected != state) {
				setBlockState(pos, connected);
			}
		}
	}

	// --- Blocs en masse (P8, lot 0 : scission et fusion) ---------------------------------------

	/**
	 * Copie des blocs locaux {@code positions} (les cases vides sont ignorées), aux <b>mêmes positions locales</b> : état,
	 * NBT de block entity (état vivant des block entities hébergées recopié d'abord), entrée de construction, usure vanilla et
	 * peinture. Rien n'est modifié. Vide pour un vaisseau illisible.
	 */
	public ExtractedBlocks copyBlocks(LongCollection positions) {
		ShipBlockStorage copy = new ShipBlockStorage();
		List<ImportedBlock> blocks = new ArrayList<>(positions.size());
		if (unreadable) {
			SpaceCraft.LOGGER.warn("Vaisseau {} illisible : copie de blocs refusée", getId());
			return new ExtractedBlocks(copy, blocks);
		}
		LongOpenHashSet seen = new LongOpenHashSet(positions.size());
		for (LongIterator it = positions.iterator(); it.hasNext(); ) {
			long key = it.nextLong();
			BlockPos pos = BlockPos.of(key);
			BlockState state = storage.getBlockState(pos);
			if (state.isAir() || !seen.add(key)) {
				continue;
			}
			if (blockEntityHost != null) {
				blockEntityHost.saveTo(storage, pos);
			}
			CompoundTag data = storage.getBlockEntityData(pos);
			ConstructionState construction = storage.getConstructionState(pos);
			float wear = storage.getVanillaWear(pos);
			copy.setBlockState(pos, state);
			copy.setBlockEntityData(pos, data);
			copy.setConstructionState(pos, construction);
			int paint = storage.getPaint(pos);
			copy.setVanillaWear(pos, wear);
			copy.setPaint(pos, paint);
			blocks.add(new ImportedBlock(pos, state, data == null ? null : data.copy(), construction, wear, paint));
		}
		return new ExtractedBlocks(copy, blocks);
	}

	/**
	 * Retrait en masse de blocs partis vers un autre vaisseau (scission, fusion), après {@link #copyBlocks} : stockage
	 * (NBT et construction effacés), masse, postes de pilotage, coque, pièces, changements à diffuser, un seul
	 * recentrage, puis réveil. Les block entities sont retirées sans {@code onBlockRemoved}
	 * ({@link ShipBlockEntityHost#releaseRelocated}) et aucun crochet de topologie n'est appelé. L'appelant a déjà fait
	 * descendre les occupants des postes retirés (aucune position de sortie n'est calculée ici). Renvoie le nombre de
	 * blocs retirés. Les tubes restés contre les cases vidées perdent leur bras vers elles. Les fissures des blocs vanilla usés retirés
	 * sont effacées chez les joueurs (le vaisseau qui les reçoit envoie les siennes).
	 */
	public int removeBlocksRelocated(LongCollection positions) {
		if (unreadable) {
			SpaceCraft.LOGGER.warn("Vaisseau {} illisible : retrait en masse ignoré", getId());
			return 0;
		}
		boolean server = !level().isClientSide();
		long gameTime = level().getGameTime();
		BlockState air = Blocks.AIR.defaultBlockState();
		LongArrayList removed = new LongArrayList(positions.size());
		LongArrayList worn = null;
		LongOpenHashSet seen = new LongOpenHashSet(positions.size());
		for (LongIterator it = positions.iterator(); it.hasNext(); ) {
			long key = it.nextLong();
			if (!seen.add(key)) {
				continue;
			}
			BlockPos pos = BlockPos.of(key);
			BlockState previous = storage.getBlockState(pos);
			if (previous.isAir()) {
				continue;
			}
			if (server && storage.vanillaWearCount() > 0 && storage.getVanillaWear(pos) > 0.0F) {
				if (worn == null) {
					worn = new LongArrayList();
				}
				worn.add(key);
			}
			storage.setBlockState(pos, air);
			massProperties.remove(pos.getX(), pos.getY(), pos.getZ(), BlockMass.of(previous));
			if (isSeat(previous)) {
				int occupant = untrackSeat(pos);
				if (occupant != -1) {
					SpaceCraft.LOGGER.warn("Vaisseau {} : poste {} retiré en masse avec son occupant {} encore assis", getId(),
						pos.toShortString(), occupant);
				}
			} else if (RemoteControlBlock.isOperational(previous) && seats.removeRemoteControl(pos) && server) {
				// Commande à distance d'une session retirée : la session finit (aucun bloc écrit, sûr dans cette boucle).
				RemoteSessions.endShip(this, RemoteEnd.CONTROL_LOST);
			}
			if (rooms != null && server) {
				rooms.onBlockChanged(pos, previous, air, gameTime);
			}
			if (server) {
				pendingChanges.put(key, air);
			}
			removed.add(key);
		}
		if (removed.isEmpty()) {
			return 0;
		}
		if (worn != null) {
			for (int i = 0; i < worn.size(); i++) {
				VanillaBlockDamage.clearShipCrack(this, BlockPos.of(worn.getLong(i)));
			}
		}
		if (blockEntityHost != null) {
			blockEntityHost.releaseRelocated(removed);
		}
		recenter();
		collisionBody.invalidateHull();
		if (server) {
			poseDirty = true;
			emptiedInGame = storage.isEmpty();
			wakeUp();
			// Tubes restés contre les cases vidées : leur bras vers elles disparaît.
			reconnectTubes(removed);
		}
		invalidatePose();
		return removed.size();
	}

	/**
	 * Pose en masse de blocs venus d'un autre vaisseau (scission, fusion) : chaque cible doit être vide et chaque état non
	 * vide, sinon rien n'est modifié et la méthode renvoie faux (journalisé). Stockage brut (bloc, puis NBT de block entity,
	 * puis entrée de construction, usure vanilla et peinture), masse, postes, coque, pièces, changements à diffuser, un seul recentrage,
	 * puis création des block entities depuis leur NBT ({@link ShipBlockEntityHost#adoptImported}), réveil, bras des tubes de la
	 * couture recalculés et fissures des blocs usés envoyées aux joueurs qui suivent le vaisseau.
	 */
	public boolean importBlocks(List<ImportedBlock> blocks) {
		if (unreadable) {
			SpaceCraft.LOGGER.warn("Vaisseau {} illisible : pose en masse refusée", getId());
			return false;
		}
		LongOpenHashSet targets = new LongOpenHashSet(blocks.size());
		for (ImportedBlock block : blocks) {
			if (block.state().isAir() || !storage.getBlockState(block.local()).isAir() || !targets.add(block.local().asLong())) {
				SpaceCraft.LOGGER.error("Vaisseau {} : pose en masse refusée en {} ({} sur {}, ou position en double) ; rien n'est modifié",
					getId(), block.local().toShortString(), block.state(), storage.getBlockState(block.local()));
				return false;
			}
		}
		if (blocks.isEmpty()) {
			return true;
		}
		boolean server = !level().isClientSide();
		long gameTime = level().getGameTime();
		BlockState air = Blocks.AIR.defaultBlockState();
		List<BlockPos> worn = new ArrayList<>();
		for (ImportedBlock block : blocks) {
			BlockPos pos = block.local();
			BlockState state = block.state();
			storage.setBlockState(pos, state);
			if (block.blockEntityData() != null && state.hasBlockEntity()) {
				storage.setBlockEntityData(pos, block.blockEntityData());
			}
			if (block.construction() != null && BuildStage.isConstructible(state)) {
				storage.setConstructionState(pos, block.construction());
			}
			// Usure vanilla (jamais sur un bloc constructible : refusée par le stockage), côté serveur seulement.
			if (server && block.vanillaWear() > 0.0F && storage.setVanillaWear(pos, block.vanillaWear())) {
				worn.add(pos);
			}
			storage.setPaint(pos, block.paint());
			massProperties.add(pos.getX(), pos.getY(), pos.getZ(), BlockMass.of(state));
			if (isSeat(state)) {
				trackSeat(pos, state);
			} else if (RemoteControlBlock.isOperational(state)) {
				seats.addRemoteControl(pos);
			}
			if (rooms != null && server) {
				rooms.onBlockChanged(pos, air, state, gameTime);
			}
			if (server) {
				pendingChanges.put(pos.asLong(), state);
			}
		}
		recenter();
		collisionBody.invalidateHull();
		if (blockEntityHost != null) {
			blockEntityHost.adoptImported(targets);
		}
		if (server) {
			poseDirty = true;
			emptiedInGame = false;
			wakeUp();
			// Couture de la fusion : tubes posés contre des blocs du survivant, et l'inverse.
			reconnectTubes(targets);
			if (!worn.isEmpty()) {
				VanillaBlockDamage.sendShipCracks(this, worn);
			}
		}
		invalidatePose();
		return true;
	}

	/**
	 * Morceau détaché d'un vaisseau (scission, P8 D8) : même repère local que {@code parent} (même rotation, même
	 * {@code seedOrigin}, mêmes positions locales des blocs de {@code storage}). Son centre de masse {@code c'} est placé
	 * en {@code x' = parent.toWorld(c')}, avec la vitesse de ce point {@code v' = v + ω×(x' − x)} et {@code ω' = ω}.
	 * Hérite de l'ancrage, des amortisseurs et du propriétaire ; garé si le parent l'était (patins revérifiés au premier
	 * tick), éveillé sinon. Non ajouté au niveau.
	 */
	public static ShipEntity createFragment(ServerLevel level, ShipBlockStorage storage, ShipEntity parent) {
		ShipEntity ship = new ShipEntity(ModEntities.SHIP, level);
		ship.seedOrigin = parent.seedOrigin;
		reconnectStoredTubes(ship, storage, "détaché");
		ship.replaceStorage(storage);
		Vector3d position = parent.getTransform().localToWorld(ship.centerOfMass, new Vector3d());
		ship.body.position.set(position);
		ship.body.rotation.set(parent.body.rotation);
		Vector3d lever = new Vector3d(position).sub(parent.body.position);
		ship.body.velocity.set(parent.body.angularVelocity).cross(lever).add(parent.body.velocity);
		ship.body.angularVelocity.set(parent.body.angularVelocity);
		ship.anchored = parent.anchored;
		ship.control.setDampeners(parent.control.dampeners());
		ship.control.setHandbrake(parent.control.handbrake());
		ship.owner = parent.owner;
		ship.ownerName = parent.ownerName;
		ship.applyBodyToEntity();
		if (ship.anchored) {
			ship.body.stop();
		} else if (parent.parked) {
			ship.park();
			ship.parkCheckPending = true;
		} else {
			ship.wakeUp();
		}
		ship.markActivity();
		return ship;
	}

	/**
	 * Faux pour un simple changement d'état qui garde le bloc (donc sa masse) et sa forme de collision, comme
	 * l'indicateur de charge d'une batterie de bord : ni la coque ni l'appui ne changent, le vaisseau endormi ou
	 * garé n'a pas à se réveiller. Un train d'atterrissage compte toujours (son patin suit son orientation). Sert aussi aux blocs
	 * du monde ({@code LevelChunkMixin}) : une jauge de batterie posée contre un vaisseau garé ne le réveille pas.
	 */
	public static boolean changesCollisions(BlockPos local, BlockState previous, BlockState state) {
		if (ForceFieldBlock.is(previous) && state.isAir() || previous.isAir() && ForceFieldBlock.is(state)) {
			// Voile d'un champ de force : sans masse ni collision, il ne réveille pas un vaisseau garé.
			return false;
		}
		if (previous.getBlock() != state.getBlock() || LandingPad.at(state)) {
			return true;
		}
		return previous.getCollisionShape(EmptyBlockGetter.INSTANCE, local) != state.getCollisionShape(EmptyBlockGetter.INSTANCE, local);
	}

	/**
	 * Impose une vitesse (commande de débogage…), bornée à {@link ShipSettings#maxLinearSpeed} comme la simulation : un
	 * vaisseau garé repart, une station ancrée l'ignore, une valeur non finie est refusée.
	 */
	public void setVelocity(Vector3dc velocity) {
		if (warnIfUnreadable("vitesse") || ignoreIfAnchored("vitesse") || rejectIfNotFinite("vitesse", velocity)) {
			return;
		}
		body.velocity.set(velocity);
		clampSpeed(body.velocity, ShipSettings.maxLinearSpeed, "vitesse");
		unpark();
		wakeUp();
		markActivity();
	}

	/** Impose une vitesse angulaire (repère monde), bornée à {@link ShipSettings#maxAngularSpeed} ; mêmes règles. */
	public void setAngularVelocity(Vector3dc angularVelocity) {
		if (warnIfUnreadable("vitesse angulaire") || ignoreIfAnchored("vitesse angulaire")
			|| rejectIfNotFinite("vitesse angulaire", angularVelocity)) {
			return;
		}
		body.angularVelocity.set(angularVelocity);
		clampSpeed(body.angularVelocity, ShipSettings.maxAngularSpeed, "vitesse angulaire");
		unpark();
		wakeUp();
		markActivity();
	}

	private boolean rejectIfNotFinite(String what, Vector3dc value) {
		if (Double.isFinite(value.x()) && Double.isFinite(value.y()) && Double.isFinite(value.z())) {
			return false;
		}
		SpaceCraft.LOGGER.warn("Vaisseau {} : {} imposée non finie {} refusée", getId(), what, value);
		return true;
	}

	/** Borne une vitesse imposée (commande, sauvegarde) ; journalise la réduction. */
	private void clampSpeed(Vector3d value, double max, String what) {
		double before = value.length();
		if (ShipPhysics.clampLength(value, max)) {
			SpaceCraft.LOGGER.info("Vaisseau {} : {} de {} ramenée au maximum {}", getStringUUID(), what, before, max);
		}
	}

	/**
	 * Vitesses relues d'une sauvegarde. Bornées comme en simulation : une sauvegarde modifiée ou d'une configuration plus
	 * permissive ne lance rien au-delà. Une vitesse linéaire au-delà de {@link ShipSimulation#RUNAWAY_FACTOR} fois la borne n'est
	 * plus un mouvement mais l'état laissé par un emballement des contacts (0.2.0 : jusqu'à 235 000 m/s enregistrés) : le
	 * vaisseau est arrêté, au lieu de repartir à la vitesse maximale dans une direction quelconque à chaque rechargement. La
	 * rotation seule ne décide pas de l'arrêt (même règle que {@link ShipSimulation#boundSpeeds}) : la 0.2.0 pouvait enregistrer
	 * la rotation, réelle, d'un petit vaisseau heurté de biais.
	 */
	private void restoreSavedSpeeds() {
		double linear = body.velocity.length();
		if (linear > ShipSimulation.RUNAWAY_FACTOR * ShipSettings.maxLinearSpeed) {
			SpaceCraft.LOGGER.warn("Vaisseau {} : vitesse sauvegardée de {} m/s et {} rad/s hors de toute borne ({} m/s), vaisseau arrêté",
				getStringUUID(), linear, body.angularVelocity.length(), ShipSettings.maxLinearSpeed);
			body.stop();
			return;
		}
		clampSpeed(body.velocity, ShipSettings.maxLinearSpeed, "vitesse sauvegardée");
		clampSpeed(body.angularVelocity, ShipSettings.maxAngularSpeed, "vitesse angulaire sauvegardée");
	}

	/**
	 * Signalé par la simulation ({@link ShipSimulation#boundSpeeds}) : les contacts d'un sous-pas ont laissé une vitesse très
	 * au-delà de la borne (ou qui n'est plus un nombre), qui vient d'être ramenée dedans avant tout déplacement. Trace au journal,
	 * au plus une fois par minute et par vaisseau, avec de quoi retrouver la scène (position, contacts).
	 */
	public void reportRunaway(double linear, boolean shipContact) {
		long gameTime = level().getGameTime();
		if (lastRunawayLog != NO_ACTIVITY && gameTime - lastRunawayLog < RUNAWAY_LOG_INTERVAL) {
			return;
		}
		lastRunawayLog = gameTime;
		SpaceCraft.LOGGER.warn("Vaisseau {} en {} : vitesse d'après contacts de {} m/s ramenée dans les bornes "
			+ "({} contact(s) avec le monde, contact avec un autre vaisseau : {}, {} bloc(s))", getStringUUID(),
			blockPosition().toShortString(), linear, collisionBody.tickContactCount(), shipContact, storage.blockCount());
	}

	/** Arrêt immédiat (vitesses nulles) ; le vaisseau s'endort au tick suivant. */
	public void stopMotion() {
		body.stop();
		poseDirty = true;
		restTicks = ShipSettings.sleepTicks;
	}

	/**
	 * Téléporte le vaisseau (pose du centre de masse) sans trajet : {@link #setPose} signalé comme téléportation
	 * ({@link #markTeleported}), les joueurs portés ne sont jugés qu'à l'arrivée.
	 */
	public void teleportPose(Vector3dc position, Quaterniondc rotation) {
		setPose(position, rotation);
		markTeleported();
	}

	/**
	 * Déplace/oriente le vaisseau (pose du centre de masse). Pas un signal de téléportation : les joueurs portés sont balayés le long
	 * du déplacement (mouvements imposés des têtes d'articulation et des groupes amarrés) ; un saut sans trajet passe par
	 * {@link #teleportPose}.
	 */
	public void setPose(Vector3dc position, Quaterniondc rotation) {
		body.position.set(position);
		body.rotation.set(rotation).normalize();
		applyBodyToEntity();
		poseDirty = true;
		// Déplacé d'ailleurs : l'appui d'avant ne vaut plus rien.
		collisionBody.clearContacts();
		wakeUp();
		markActivity();
	}

	/**
	 * Réveille un vaisseau endormi. Un vaisseau garé reste garé, mais vérifiera au prochain tick qu'un patin touche
	 * encore le sol (sinon il repart) ; une station ancrée n'est pas concernée.
	 */
	public void wakeUp() {
		poseDirty = true;
		if (unreadable || anchored) {
			return;
		}
		// Membre d'un groupe amarré (lot B) : le réveil est relayé au membre-repère.
		dock.onWakeRequested(this);
		if (parked) {
			parkCheckPending = true;
			return;
		}
		if (asleep) {
			asleep = false;
			justWoke = true;
			markActivity();
		}
		restTicks = 0;
	}

	/** Activité (serveur) : un vaisseau inoccupé retient de nouveau ses chunks pendant {@link ShipSettings#unoccupiedTicketTicks}. */
	private void markActivity() {
		if (!level().isClientSide()) {
			lastActivityTick = level().getGameTime();
		}
	}

	/** Gare (vitesses nulles, pose figée) ou libère le vaisseau, indépendamment des trains d'atterrissage. */
	public void setParked(boolean parked) {
		if (unreadable || anchored) {
			return;
		}
		if (parked) {
			park();
		} else if (this.parked) {
			unpark();
			// Sans cela, des patins encore au sol le regareraient aussitôt.
			autoParkInhibited = true;
		}
	}

	/** Ancre (station : masse infinie, jamais simulée) ou libère le vaisseau, qui reprend alors sa physique. */
	public void setAnchored(boolean anchored) {
		if (unreadable || this.anchored == anchored) {
			return;
		}
		this.anchored = anchored;
		body.stop();
		collisionBody.clearContacts();
		poseDirty = true;
		if (anchored) {
			parked = false;
			parkCheckPending = false;
		} else {
			wakeUp();
		}
	}

	private void park() {
		body.stop();
		parked = true;
		parkTicks = 0;
		parkCheckPending = false;
		autoParkInhibited = false;
		asleep = false;
		restTicks = 0;
		poseDirty = true;
	}

	private void unpark() {
		if (!parked) {
			return;
		}
		parked = false;
		parkCheckPending = false;
		parkTicks = 0;
		asleep = false;
		justWoke = true;
		restTicks = 0;
		poseDirty = true;
		markActivity();
	}

	/**
	 * Un bloc du monde a changé en {@code pos} (serveur) : un vaisseau endormi ou garé à son contact se réveille,
	 * son appui a pu disparaître. Appelé par {@link ShipManager#onWorldBlockChanged}.
	 */
	public void onWorldBlockChanged(BlockPos pos) {
		if (!reactsToWorldChanges()) {
			return;
		}
		AABB bounds = getWorldBounds();
		if (pos.getX() + 1 >= bounds.minX - 1.0 && pos.getX() <= bounds.maxX + 1.0
			&& pos.getY() + 1 >= bounds.minY - 1.0 && pos.getY() <= bounds.maxY + 1.0
			&& pos.getZ() + 1 >= bounds.minZ - 1.0 && pos.getZ() <= bounds.maxZ + 1.0) {
			wakeUp();
		}
	}

	/** Endormi ou garé (ni ancré ni illisible) : un changement de bloc du monde à son contact le réveille. */
	public boolean reactsToWorldChanges() {
		return !unreadable && !anchored && (asleep || parked);
	}

	private boolean warnIfUnreadable(String what) {
		if (unreadable) {
			SpaceCraft.LOGGER.warn("Vaisseau {} illisible : changement de {} ignoré", getId(), what);
		}
		return unreadable;
	}

	private boolean ignoreIfAnchored(String what) {
		if (anchored) {
			SpaceCraft.LOGGER.debug("Vaisseau {} ancré : changement de {} ignoré", getId(), what);
		}
		return anchored;
	}

	// --- Synchronisation client ----------------------------------------------------------------

	/**
	 * Client : remplace tout le contenu (payload de contenu complet), avec l'origine des graines de modèle du serveur (P8, lot
	 * G : variantes aléatoires identiques à celles du monde avant l'assemblage).
	 */
	public void applyContents(ShipBlockStorage newStorage, BlockPos seedOrigin) {
		this.seedOrigin = seedOrigin.immutable();
		replaceStorage(newStorage);
		if (clientExtension != null) {
			clientExtension.onContentsReplaced(this);
		}
	}

	/** Client : applique des changements de blocs et de peintures groupés. */
	public void applyBlockChanges(long[] positions, BlockState[] states, int[] paints) {
		boolean rebuilt = false;
		for (int i = 0; i < positions.length; i++) {
			int x = BlockPos.getX(positions[i]);
			int y = BlockPos.getY(positions[i]);
			int z = BlockPos.getZ(positions[i]);
			BlockState previous = storage.setBlockState(x, y, z, states[i]);
			if (previous != states[i]) {
				rebuilt = true;
				shapeChanges.onChanged(new BlockPos(x, y, z), previous, states[i], level().getGameTime());
				if (!previous.isAir()) {
					massProperties.remove(x, y, z, BlockMass.of(previous));
				}
				if (!states[i].isAir()) {
					massProperties.add(x, y, z, BlockMass.of(states[i]));
				}
				trackCockpit(new BlockPos(x, y, z), previous, states[i]);
			}
			storage.setPaint(x, y, z, paints[i]);
			if (clientExtension != null) {
				clientExtension.onBlockChanged(this, x, y, z);
			}
		}
		// Peinture seule : ni la coque ni la boîte ne changent.
		if (rebuilt) {
			collisionBody.invalidateHull();
			invalidatePose();
		}
	}

	/** Client : pose interpolée du tick courant (le centre de masse vient du serveur). */
	public void setClientPose(ShipTransform pose, Vector3dc velocity, Vector3dc angularVelocity) {
		body.position.set(pose.position());
		body.rotation.set(pose.rotation());
		body.velocity.set(velocity);
		body.angularVelocity.set(angularVelocity);
		centerOfMass.set(pose.centerOfMass());
		applyBodyToEntity();
		clientPoseApplied = true;
	}

	// --- Position ------------------------------------------------------------------------------

	/**
	 * Point de passage de tous les déplacements de l'entité. Serveur : un déplacement venu d'ailleurs que
	 * l'état physique ({@code /tp}, {@code teleportSetPosition} d'un changement de dimension, {@code positionRider}
	 * d'une monture…) est recopié dans le corps rigide, réveille le vaisseau, est signalé comme téléportation
	 * ({@link #markTeleported}) et sera diffusé au tick suivant.
	 * Client : la pose ne vient que de nos payloads ; avant la première, la position de spawn sert de point de départ.
	 */
	@Override
	public void setPos(double x, double y, double z) {
		if (body == null || applyingBody) {
			// Constructeur d'Entity (champs pas encore initialisés), ou recopie depuis l'état physique.
			super.setPos(x, y, z);
			return;
		}
		if (level().isClientSide()) {
			if (clientPoseApplied) {
				// Paquet de position vanilla (ou snapTo) : on revient à la pose reçue par nos payloads.
				super.setPos(body.position.x, body.position.y, body.position.z);
			} else {
				super.setPos(x, y, z);
				body.position.set(x, y, z);
				invalidatePose();
			}
			return;
		}
		super.setPos(x, y, z);
		if (body.position.x != x || body.position.y != y || body.position.z != z) {
			body.position.set(x, y, z);
			invalidatePose();
			// Déplacé d'ailleurs : l'appui d'avant ne vaut plus rien.
			collisionBody.clearContacts();
			wakeUp();
			markActivity();
			// Saut sans trajet (/tp d'un opérateur…) : les joueurs portés ne sont jugés qu'à l'arrivée (CarrySweep).
			markTeleported();
		}
	}

	// --- Tick ----------------------------------------------------------------------------------

	/**
	 * Tick d'entité vanilla. Côté serveur, seulement le <b>pré-tick</b> (P8_DESIGN §3.1, étape 2) : pièces de bord, grille
	 * de bord (réseau électrique résolu puis block entities tickées), entrée d'un pilote mort remise à zéro, puis
	 * inscription au monde physique du niveau ({@link ShipPhysicsWorld}). La physique ({@link #simulateRegistered}) puis le
	 * post-tick ({@link #afterPhysics}) s'exécutent en fin de tick du niveau, phase {@link ShipPhysicsWorld#PHYSICS_PHASE},
	 * tous vaisseaux en main (collisions entre vaisseaux, lot A). Un vaisseau qui n'a pas tické (chunk non « entity
	 * ticking », {@code /tick freeze}, niveau vide) ne s'inscrit pas : il n'est pas simulé.
	 */
	@Override
	public void tick() {
		if (level().isClientSide()) {
			if (clientExtension != null) {
				clientExtension.tick(this);
			}
			return;
		}
		if (staleCopy) {
			// Copie périmée (garde anti-duplication, P6b) : retirée en fin de tick serveur, elle ne fait plus rien.
			return;
		}
		if (clearanceHold) {
			// Retenu avant sa sortie de la Terre (EarthClearance) : ni grille de bord, ni simulation, ni transitions, jusqu'à ce
			// que les entités de sa zone soient chargées et qu'il soit déplacé avec elles.
			return;
		}
		if (emptiedInGame && storage.isEmpty()) {
			discard();
			return;
		}
		long gameTime = level().getGameTime();
		// Postes quittés sans calcul de sortie (passager retiré, mort, changé de dimension) : rien à retenir de plus.
		seats.forgetLastSeats();
		// Pilote distant (REMOTE_CONTROL_DESIGN, lot 2) : un drone commandé est occupé (chunks, activité, réveil). Pilote automatique
		// (lot 5) : de même tant qu'un joueur de l'équipage est connecté à portée (AutopilotTickets, décision Q1).
		tickOccupied = !seats.isEmpty() || seats.remoteId() != -1 || ServerShipAttachments.hasAttached(this)
			|| AutopilotTickets.retains(this, gameTime);
		if (tickOccupied || lastActivityTick == NO_ACTIVITY) {
			lastActivityTick = gameTime;
		}
		if (!unreadable) {
			// Pièces de bord d'abord (P7) : les bouches tickées ensuite voient des pièces fraîches.
			if (rooms != null) {
				rooms.tick(gameTime);
			}
			// Grille de bord, quel que soit l'état de mouvement : réseau électrique résolu puis block entities tickées,
			// avant le calcul des forces du vol (la demande des propulseurs date du tick précédent).
			blockEntityHost().tick();
		}
		// Postes réservés à l'équipage (2026-12-05) : un occupant qui ne l'est plus se lève avant toute commande de ce tick (sans
		// place à bord, il reste assis, sans aucune commande).
		SeatRights.dismountStrangers(this);
		// Entrées numérotées du pilote (P8, lot E) : une par tick, avant la physique de ce tick.
		consumePilotInput(gameTime);
		if (seats.hasCommander() && commander() instanceof LivingEntity pilot && !pilot.isAlive()) {
			// Pilote mort encore assis (avant sa réapparition), ou pilote distant mort avant la fin de sa session : plus aucune
			// commande, dès la physique de ce tick.
			control.setInput(PilotInput.ZERO, gameTime);
		}
		if (owner() == null && commander() instanceof ServerPlayer pilot) {
			GridDamage.notePilot(this, pilot);
		}
		if (!unreadable) {
			// Pilote automatique (REMOTE_CONTROL_DESIGN, lot 5) : coupures (entrée du commandant comprise), arrivée, but du tick.
			AutopilotController.preTick(this, gameTime);
		}
		// Braquage global des roues (WHEELS_DESIGN §2) : avancé à chaque tick, même endormi ou garé, avec l'entrée de ce tick.
		WheelService.advanceSteer(this, gameTime);
		if (!unreadable) {
			// Barre d'outils du poste (P9, lot 2) : gâchette du pilote vers les blocs équipés de son poste.
			EquipService.tick(this, gameTime);
		}
		if (level() instanceof ServerLevel serverLevel) {
			ShipPhysicsWorld.get(serverLevel).register(this);
		}
	}

	/**
	 * Physique du tick (serveur, appelée par {@link ShipPhysicsWorld} en fin de tick du niveau pour un vaisseau inscrit) :
	 * simulation du corps ({@link #physicsBody()} : forces dont le pilotage, contacts), puis sommeil ou garage ; rien sous
	 * le monde sans commande du pilote. Renvoie vrai si la pose doit être diffusée ({@link #afterPhysics}).
	 */
	public boolean simulateRegistered() {
		if (!beginPhysics()) {
			return false;
		}
		boolean simulated = ShipSimulation.tick(physicsBody(), physicsSettings(), ShipPhysics.TICK_SECONDS);
		return finishPhysics(simulated);
	}

	/**
	 * Première étape de {@link #simulateRegistered} : états de mouvement (sous le monde, garé, endormi, réveil par une
	 * source de forces). Vrai si le corps doit être intégré ce tick ; {@link #finishPhysics} doit alors suivre, avec le
	 * résultat de l'intégration. Publique pour la simulation d'un îlot de plusieurs corps (lot A). Toujours faux pour un
	 * membre d'un groupe amarré qui n'en est pas le repère (P8 B5) : porté par le corps du groupe, il ne doit jamais être
	 * simulé seul ; son état de mouvement est celui du repère ({@link #mirrorMotionState}).
	 */
	public boolean beginPhysics() {
		if (dock.physicsMode(this) != ShipDockState.PhysicsMode.OWN) {
			return false;
		}
		simulatedTick = NOT_SIMULATED;
		belowWorldPilotStep = false;
		if (unreadable || anchored) {
			return false;
		}
		long gameTime = level().getGameTime();
		if (updateBelowWorld()) {
			if (!beginBelowWorld(gameTime)) {
				return false;
			}
			belowWorldPilotStep = true;
		} else if (parked) {
			tickParked();
			return false;
		}
		if (asleep && bodyKeepsAwake()) {
			wakeUp();
		}
		if (asleep) {
			clampBelowWorldDescent();
			return false;
		}
		if (justWoke) {
			// Pose de repos datée du tick précédent : le client part d'un point fixe et non d'un vieux battement.
			ShipSync.broadcastPose(this, gameTime - 1);
			justWoke = false;
		}
		return true;
	}

	/**
	 * Dernière étape de {@link #simulateRegistered}, après l'intégration du corps ({@code simulated} : faux s'il a été gelé,
	 * zone non chargée sur sa trajectoire) : gel, garage automatique, sommeil. Renvoie vrai (pose à diffuser).
	 */
	public boolean finishPhysics(boolean simulated) {
		boolean moved = finishSimulation(simulated);
		clampBelowWorldDescent();
		return moved;
	}

	/**
	 * Post-tick (serveur, après la physique de tous les vaisseaux du niveau) : recopie exacte de la fin de l'ancien tick,
	 * plus le placement des passagers à la pose finale (vanilla les a placés avant la physique, pendant le tick des
	 * entités). {@code moved} : résultat de {@link #simulateRegistered}.
	 */
	public void afterPhysics(boolean moved) {
		long gameTime = level().getGameTime();
		if (moved) {
			// Les entités non attachées que la coque vient de chevaucher en sont sorties (vie à bord, P3).
			ShipPusher.pushEntities(this);
		}
		repositionPassengers(moved);
		updateChunkTicket(gameTime, tickOccupied || dock.groupOccupied(this));
		flushBlockChanges();
		if (gravityFields.takeDirty()) {
			// Générateurs de gravité à bord (P6b) : leurs champs vont aux clients qui suivent le vaisseau.
			ShipSync.broadcastGravityFields(this);
		}
		// Historique à chaque tick, même endormi : un client peut annoncer une position vue à n'importe quelle pose récente.
		poseHistory.record(gameTime, getTransform(), body.velocity, body.angularVelocity);
		// Pose à chaque tick tant qu'il bouge, sinon un battement par seconde ; et dès que la poussée quantifiée change (effets de
		// poussée, THRUSTER_EFFECTS_DESIGN §3.3 : un vaisseau qui pousse sans bouger).
		ShipThrust thrust = control.thrustAt(gameTime);
		boolean thrustChanged = !java.util.Objects.equals(thrust, control.sentThrust());
		boolean poseBroadcast = moved || poseDirty || thrustChanged || tickCount % 20 == 0;
		if (poseBroadcast) {
			ShipSync.broadcastPose(this, gameTime);
			poseDirty = false;
		}
		// Dégâts des flammes (THRUSTER_DAMAGE_DESIGN §3.8) : seul un vaisseau qui pousse à ce tick est offert, traité en fin de tick.
		if (thrust != null && !thrust.idle()) {
			ThrusterFlames.offer(this, thrust);
		}
		// Propulseurs muets (effets de poussée) : recalculés au plus tous les 10 ticks, envoyés quand ils changent.
		ShipSync.syncThrusterMutes(this, gameTime);
		// Roues (WHEELS_DESIGN, lot R3) : diffusées aux joueurs qui le suivent quand elles changent, avant le modèle de vol qui en
		// porte la version.
		ShipSync.syncWheels(this, gameTime);
		// Prédiction du pilote (P8, lot E) : pose de chaque tick (accusé) et modèle de vol, au seul pilote qui numérote ses entrées.
		ShipSync.sendPilotPrediction(this, gameTime, poseBroadcast);
		if (seats.isOccupied() && tickCount % PILOT_STATUS_INTERVAL == 0) {
			// Occupants assis, pilote et passagers, ou pilote distant (REMOTE_CONTROL_DESIGN, lot 2).
			ShipSync.sendPilotStatus(this);
		}
		// Réveil, garage ou déplacement : l'index des vaisseaux au repos (réveil par les changements du monde) suit.
		ShipManager.updateRestingIndex(this);
		if (tickCount % REGISTRY_INTERVAL == 0) {
			updateRegistry(false);
		}
		// Transitions orbitales (P6b) : approche d'un seuil, préchargement de la destination, passage en fin de tick serveur.
		OrbitTransitions.onShipTicked(this);
	}

	/**
	 * Passagers (postes de pilotage) placés à la pose finale du tick : vanilla les place pendant le tick des entités
	 * ({@code rideTick}), avant la physique. Un joueur déplacé est signalé au suivi des chunks, comme pour un véhicule.
	 */
	private void repositionPassengers(boolean moved) {
		if (!isVehicle()) {
			return;
		}
		for (Entity passenger : getPassengers()) {
			positionRider(passenger);
			if (moved && passenger instanceof ServerPlayer player && level() instanceof ServerLevel serverLevel) {
				serverLevel.getChunkSource().move(player);
			}
		}
	}

	/**
	 * Registre des vaisseaux (réapparition à bord d'un vaisseau déchargé) : pose notée si le vaisseau a bougé de plus d'un
	 * bloc ou tourné depuis la dernière fois, ou toujours si {@code force} (sauvegarde, déchargement).
	 */
	private void updateRegistry(boolean force) {
		if (!(level() instanceof ServerLevel serverLevel) || unreadable) {
			return;
		}
		ShipTransform pose = getTransform();
		Vec3 position = new Vec3(pose.position().x(), pose.position().y(), pose.position().z());
		if (!force && registeredPosition != null && position.distanceToSqr(registeredPosition) < 1.0
			&& 1.0 - Math.abs(registeredRotation.dot(new Quaterniond(pose.rotation()))) < 1.0e-5) {
			return;
		}
		ShipRegistry.get(serverLevel.getServer()).update(this);
		registeredPosition = position;
		registeredRotation.set(pose.rotation());
	}

	/**
	 * Tickets de chunks ({@link ShipChunkTicket}) :
	 * <ul>
	 *   <li>occupé (joueur assis ou attaché) : toujours, il doit rester simulé et chargé (vie à bord, P3) ;</li>
	 *   <li>file de scission (multijoueur, morceaux remis par le plafond du tick, {@link ShipSplitter#holdsChunks}) : jusqu'au dernier
	 *       morceau, et au plus {@link ShipSplitter#QUEUE_TICKET_TICKS} ticks ; déchargé entre deux tranches, il perdrait sa file et les
	 *       morceaux pas encore détachés resteraient soudés. Un morceau reporté par la garde ne retient rien ;</li>
	 *   <li>endormi, garé, ancré ou sous le monde, sans occupant : jamais, il est au repos ;</li>
	 *   <li>éveillé ou gelé, sans occupant : pendant {@link ShipSettings#unoccupiedTicketTicks} après la dernière activité
	 *       (départ du dernier occupant, réveil, vitesse imposée, déplacement, chargement), et pas plus de
	 *       {@link ShipSettings#frozenTicketReleaseTicks} de gel continu si sa zone dépasse ce que le ticket plafonné peut
	 *       charger (il ne se dégèlerait pas ; un vaisseau qui attend seulement la génération de ses chunks garde son délai).
	 *       Ensuite, vanilla le fige avec son chunk hors de portée des joueurs (vitesse conservée, il reprend quand un joueur
	 *       recharge la zone) : un vaisseau lâché qui dérive ou tombe, dans l'espace notamment, ne génère pas de chunks sans
	 *       fin.</li>
	 * </ul>
	 */
	boolean wantsChunkTicket(long gameTime, boolean occupied) {
		if (unreadable) {
			return false;
		}
		if (occupied || ShipSplitter.holdsChunks(this)) {
			return true;
		}
		MotionState state = getMotionState();
		if (state != MotionState.ACTIVE && state != MotionState.FROZEN) {
			return false;
		}
		if (frozen && frozenTicks >= ShipSettings.frozenTicketReleaseTicks && !ShipChunkTicket.canCover(this)) {
			return false;
		}
		return gameTime - lastActivityTick <= ShipSettings.unoccupiedTicketTicks;
	}

	/**
	 * Tickets de chunks recalculés tout de suite (serveur) : file de scission décidée ou terminée ({@link ShipSplitter}), sans
	 * attendre le post-tick de la physique d'un prochain tick (le vaisseau peut ne pas y être inscrit).
	 */
	public void refreshChunkTicket() {
		// Un pilote distant tout juste noté (prise en main d'un drone qui n'a pas encore tiqué) compte déjà comme occupant.
		updateChunkTicket(level().getGameTime(), tickOccupied || seats.remoteId() != -1 || dock.groupOccupied(this));
	}

	private void updateChunkTicket(long gameTime, boolean occupied) {
		boolean wanted = wantsChunkTicket(gameTime, occupied);
		MotionState state = getMotionState();
		boolean moving = state == MotionState.ACTIVE || state == MotionState.FROZEN;
		if (!wanted && moving && !unreadable && !ticketAbandoned) {
			ticketAbandoned = true;
			SpaceCraft.LOGGER.info("Vaisseau {} inoccupé en {} ({}) : ses chunks ne sont plus retenus ; hors de portée des joueurs, il sera "
				+ "figé avec son chunk et reprendra quand la zone sera rechargée", getId(), blockPosition().toShortString(),
				frozen ? "gelé depuis " + frozenTicks + " ticks" : "inactif depuis " + (gameTime - lastActivityTick) + " ticks");
		} else if (wanted) {
			ticketAbandoned = false;
		}
		// Drone commandé à distance avec vue déportée (REMOTE_CONTROL_DESIGN, lot 3) : zone chargée à la distance de vue du pilote.
		chunkTicket.update(this, wanted, seats.remoteId() != -1 ? RemoteView.loadRadius(this) : 0);
	}

	/**
	 * Met à jour l'état « sous le monde » (centre de masse sous {@code minY − 64}) ; journalise les transitions. Pas de fond du
	 * monde dans l'espace (P6C_DESIGN §D.1) : jamais dans une tranche ({@link SpaceRules#isSpaceLike}), où l'état est effacé ;
	 * ce fond y coïncide avec le seuil de passage vers la tranche du dessous (boucle verticale comprise), et un vaisseau qui
	 * attend son passage, ou trop grand pour passer, garde sa physique. Il reste actif dans l'overworld, le Nether et l'End.
	 * Garde : l'altitude d'abord, la dimension seulement sous le seuil.
	 */
	private boolean updateBelowWorld() {
		boolean below = getY() < level().getMinY() - BELOW_WORLD_MARGIN && !SpaceRules.isSpaceLike(level());
		if (below != belowWorld) {
			belowWorld = below;
			if (below) {
				SpaceCraft.LOGGER.warn("Vaisseau {} sous le monde en {} (y < {}) : arrêté et figé, blocs conservés ; un pilote peut le "
					+ "remonter, sinon /tp", getId(), blockPosition().toShortString(), level().getMinY() - BELOW_WORLD_MARGIN);
			} else if (getY() < level().getMinY() - BELOW_WORLD_MARGIN) {
				SpaceCraft.LOGGER.info("Vaisseau {} dans une tranche de l'espace en {} : pas de fond du monde, il reprend sa physique", getId(),
					blockPosition().toShortString());
			} else {
				SpaceCraft.LOGGER.info("Vaisseau {} revenu au-dessus du fond du monde en {}", getId(), blockPosition().toShortString());
			}
		}
		return below;
	}

	/**
	 * Sous le monde : arrêté et figé, ni gravité ni dérive (pas de chute sans fin dans le vide de l'End, aucun chunk
	 * retenu s'il est inoccupé) ; ses blocs ne sont jamais supprimés. Seule une commande du pilote aux commandes le simule,
	 * sans qu'il puisse descendre davantage : il peut remonter ou se déplacer à l'horizontale (espace, P6). Un vaisseau
	 * garé y reste garé (pose déjà figée). Renvoie vrai si le pilote le commande : la physique suit, descente bornée.
	 */
	private boolean beginBelowWorld(long gameTime) {
		if (parked) {
			return false;
		}
		if (commander() == null || control.inputAt(gameTime).isZero()) {
			boolean moving = !asleep || body.velocity.lengthSquared() > 0.0 || body.angularVelocity.lengthSquared() > 0.0;
			body.stop();
			asleep = true;
			justWoke = false;
			restTicks = 0;
			frozen = false;
			frozenTicks = 0;
			if (moving) {
				collisionBody.clearContacts();
				poseDirty = true;
			}
			return false;
		}
		return true;
	}

	/** Sous le monde, commandé par le pilote : il ne descend pas davantage. */
	private void clampBelowWorldDescent() {
		if (belowWorldPilotStep && body.velocity.y < 0.0 && getY() < level().getMinY() - BELOW_WORLD_MARGIN) {
			body.velocity.y = 0.0;
		}
	}

	/** Après l'intégration (ou le gel) d'un vaisseau ni garé ni ancré ; renvoie vrai : sa pose doit être diffusée. */
	private boolean finishSimulation(boolean simulated) {
		if (!simulated) {
			if (!frozen) {
				frozen = true;
				SpaceCraft.LOGGER.info("Vaisseau {} gelé en {} : zone non chargée sur sa trajectoire, vitesse conservée", getId(),
					blockPosition().toShortString());
			}
			frozenTicks++;
			// Pose diffusée à chaque tick : le client reste calé sur la pose figée au lieu d'extrapoler la vitesse.
			return true;
		}
		simulatedTick = level().getGameTime();
		frozenTicks = 0;
		if (frozen) {
			frozen = false;
			SpaceCraft.LOGGER.info("Vaisseau {} dégelé en {}", getId(), blockPosition().toShortString());
		}
		applyBodyToEntity();
		// Roues : demande d'énergie du tick suivant, mesures et état (WHEELS_DESIGN, lot R2).
		WheelService.afterPhysics(this);
		boolean forced = bodyKeepsAwake();
		if (updateAutoPark(forced)) {
			return true;
		}
		if (body.isAtRest(ShipSettings.sleepLinearSpeed, ShipSettings.sleepAngularSpeed) && !forced) {
			if (++restTicks >= ShipSettings.sleepTicks) {
				asleep = true;
				body.stop();
			}
		} else {
			restTicks = 0;
		}
		return true;
	}

	/**
	 * Garage automatique : un patin au contact du monde, ou frein à main serré et une roue au sol (WHEELS_DESIGN), vaisseau quasi
	 * immobile et aucune source de force active pendant {@link ShipSettings#parkTicks} ticks. Renvoie vrai si le vaisseau vient de
	 * se garer.
	 */
	private boolean updateAutoPark(boolean forced) {
		boolean held = collisionBody.gearsTouching() || collisionBody.wheelsTouching() && WheelService.handbrakeOn(this);
		if (!held) {
			autoParkInhibited = false;
			parkTicks = 0;
			return false;
		}
		boolean quasiImmobile = body.velocity.length() <= ShipSettings.parkMaxLinearSpeed
			&& body.angularVelocity.length() <= ShipSettings.parkMaxAngularSpeed;
		if (forced || autoParkInhibited || !quasiImmobile) {
			parkTicks = 0;
			return false;
		}
		if (++parkTicks < ShipSettings.parkTicks) {
			return false;
		}
		park();
		SpaceCraft.LOGGER.debug("Vaisseau {} garé sur ses {} en {}", getId(),
			collisionBody.gearsTouching() ? "trains d'atterrissage" : "roues (frein à main)", blockPosition().toShortString());
		return true;
	}

	/**
	 * Vaisseau garé : figé tant qu'un patin touche le sol (ou, frein à main serré, une roue) et qu'aucune source de force ne le
	 * réveille. Après un changement (et au chargement, ou au relâchement du frein à main), on vérifie que ce qui le tient touche
	 * encore ; si le monde dessous n'est pas encore chargé, on ne sait pas : la vérification attend le tick suivant au lieu de le
	 * lâcher dans le vide.
	 */
	private void tickParked() {
		if (parkCheckPending) {
			LandingGears.GearContact contact = gearContactNow();
			WheelCast.WheelContact wheelContact = WheelService.handbrakeOn(this) ? wheelContactNow() : WheelCast.WheelContact.FREE;
			if (contact == LandingGears.GearContact.FREE && wheelContact == WheelCast.WheelContact.FREE) {
				unpark();
				return;
			}
			parkCheckPending = contact != LandingGears.GearContact.TOUCHING && wheelContact != WheelCast.WheelContact.TOUCHING;
		}
		if (bodyKeepsAwake()) {
			unpark();
		}
	}

	/**
	 * Contact des patins à la pose actuelle (lecture non chargeante du monde) ; repère d'un groupe amarré : patins de tous
	 * les membres (P8 B5).
	 */
	private LandingGears.GearContact gearContactNow() {
		dock.configureCollision(this, collisionBody);
		collisionBody.setPose(body, centerOfMass);
		return LandingGears.contact(collisionBody, new LevelCollisionWorld(level()));
	}

	/** Contact des roues à la pose actuelle (lecture non chargeante du monde), roues de toutes les parties d'un groupe amarré. */
	private WheelCast.WheelContact wheelContactNow() {
		dock.configureCollision(this, collisionBody);
		collisionBody.setPose(body, centerOfMass);
		return WheelCast.contact(collisionBody, new LevelCollisionWorld(level()));
	}

	/**
	 * Diffuse tout de suite les blocs modifiés en attente (serveur ; P8 lot C, ajout minimal) : après une scission ou une
	 * fusion, les clients reçoivent le vaisseau réduit ou agrandi dans le même tick que l'apparition du morceau ou le retrait
	 * de l'absorbé, au lieu du tick suivant (géométrie absente ou dessinée deux fois pendant un tick). La pose suit au
	 * post-tick suivant, comme d'habitude (le recentrage garde les blocs immobiles : aucun écart visible entre les deux).
	 */
	public void flushBlockChangesNow() {
		if (!level().isClientSide()) {
			flushBlockChanges();
		}
	}

	private void flushBlockChanges() {
		if (pendingChanges.isEmpty()) {
			return;
		}
		long[] positions = new long[pendingChanges.size()];
		BlockState[] states = new BlockState[positions.length];
		int[] paints = new int[positions.length];
		int i = 0;
		for (Long2ObjectMap.Entry<BlockState> entry : pendingChanges.long2ObjectEntrySet()) {
			positions[i] = entry.getLongKey();
			states[i] = entry.getValue();
			paints[i] = storage.getPaint(BlockPos.getX(positions[i]), BlockPos.getY(positions[i]), BlockPos.getZ(positions[i]));
			i++;
		}
		pendingChanges.clear();
		ShipSync.broadcastBlockChanges(this, positions, states, paints);
	}

	private static ShipPhysics.Settings physicsSettings() {
		return new ShipPhysics.Settings(ShipSettings.maxLinearSpeed, ShipSettings.maxAngularSpeed,
			ShipSettings.linearDamping, ShipSettings.angularDamping);
	}

	// --- Interne -------------------------------------------------------------------------------

	private void replaceStorage(ShipBlockStorage newStorage) {
		storage = newStorage;
		collisionBody.setStorage(newStorage);
		massProperties.clear();
		seats.clearCockpits();
		seats.clearPassengerSeats();
		seats.clearRemoteControls();
		newStorage.forEachBlock((x, y, z, state) -> {
			massProperties.add(x, y, z, BlockMass.of(state));
			if (isSeat(state)) {
				trackSeat(new BlockPos(x, y, z), state);
			} else if (RemoteControlBlock.isOperational(state)) {
				seats.addRemoteControl(new BlockPos(x, y, z));
			}
		});
		if (blockEntityHost != null) {
			// Les block entities seront recréées depuis le nouveau stockage à la prochaine utilisation.
			blockEntityHost.unload();
		}
		if (rooms != null) {
			// Pièces abandonnées : elles seront refaites depuis les dépôts relus et les bouches.
			rooms.forgetAll();
		}
		massProperties.centerOfMass(centerOfMass);
		pendingChanges.clear();
		invalidatePose();
	}

	/** Recalcule le centre de masse et décale la position pour garder les blocs immobiles. */
	private void recenter() {
		Vector3d newCenter = massProperties.centerOfMass(new Vector3d());
		Vector3d shift = new Vector3d(newCenter).sub(centerOfMass);
		if (shift.lengthSquared() > 0.0) {
			body.rotation.transform(shift);
			body.position.add(shift);
			centerOfMass.set(newCenter);
			applyBodyToEntity();
		}
	}

	private void applyBodyToEntity() {
		applyingBody = true;
		try {
			setPos(body.position.x, body.position.y, body.position.z);
		} finally {
			applyingBody = false;
		}
		invalidatePose();
	}

	private void invalidatePose() {
		cachedTransform = null;
		cachedWorldBounds = null;
		// Index spatial des vaisseaux (audit 5.H1) : bornes à relire avant la prochaine requête.
		ShipManager.markMoved(this);
	}

	// --- Sauvegarde ----------------------------------------------------------------------------

	@Override
	protected void addAdditionalSaveData(ValueOutput output) {
		if (!unreadable) {
			// État vivant des block entities à bord → NBT du stockage, avant de l'écrire.
			flushBlockEntities();
			output.store("blocks", ShipBlockStorage.CODEC, storage);
		} else if (unreadableBlocks != null) {
			// Réécrit tel quel : rien n'est perdu tant que la cause de l'échec de lecture n'est pas corrigée.
			output.store("blocks", Codec.PASSTHROUGH, new Dynamic<>(NbtOps.INSTANCE, unreadableBlocks));
		}
		if (!unreadable) {
			// O2 des pièces (P7), sauvegardé atomiquement avec les blocs ; hors de ShipBlockStorage, dont le décodage refuse
			// les clés inconnues.
			RoomOxygenList oxygen = rooms == null ? RoomOxygenList.EMPTY : rooms.snapshot();
			if (!oxygen.isEmpty()) {
				output.store("room_oxygen", RoomOxygenList.CODEC, oxygen);
			}
			// Usure des blocs vanilla (jamais réparée à bord), de même à part : un vaisseau relu par un jar qui l'ignore reste lisible.
			if (storage.vanillaWearCount() > 0) {
				output.store(VANILLA_WEAR_KEY, VanillaWearEntry.CODEC.listOf(), vanillaWearEntries());
			}
			// Peinture : de même.
			if (storage.hasPaint()) {
				output.store(PAINT_KEY, PaintSections.CODEC, storage.paintSections());
			}
		} else {
			if (unreadableRoomOxygen != null) {
				output.store("room_oxygen", Codec.PASSTHROUGH, new Dynamic<>(NbtOps.INSTANCE, unreadableRoomOxygen));
			}
			if (unreadableVanillaWear != null) {
				output.store(VANILLA_WEAR_KEY, Codec.PASSTHROUGH, new Dynamic<>(NbtOps.INSTANCE, unreadableVanillaWear));
			}
			if (unreadablePaint != null) {
				output.store(PAINT_KEY, Codec.PASSTHROUGH, new Dynamic<>(NbtOps.INSTANCE, unreadablePaint));
			}
		}
		output.store("seed_origin", BlockPos.CODEC, seedOrigin);
		output.store("center_of_mass", Vec3.CODEC, new Vec3(centerOfMass.x, centerOfMass.y, centerOfMass.z));
		Quaterniond q = body.rotation;
		output.store("rotation", QUATERNION_CODEC, List.of(q.x, q.y, q.z, q.w));
		output.store("velocity", Vec3.CODEC, new Vec3(body.velocity.x, body.velocity.y, body.velocity.z));
		output.store("angular_velocity", Vec3.CODEC, new Vec3(body.angularVelocity.x, body.angularVelocity.y, body.angularVelocity.z));
		output.putBoolean("asleep", asleep);
		output.putBoolean("parked", parked);
		output.putBoolean("anchored", anchored);
		output.putBoolean("dampeners", control.dampeners());
		if (control.handbrake()) {
			output.putBoolean("handbrake", true);
		}
		if (control.steer() != 0.0) {
			output.putDouble("wheel_steer", control.steer());
		}
		output.putLong("transit_epoch", transitEpoch);
		// Liens d'amarrage (P8) : vides au lot 0, un NBT déjà présent est réécrit tel quel.
		dock.save(output);
		if (owner != null) {
			output.store("owner", UUIDUtil.CODEC, owner);
			if (ownerName != null) {
				output.putString("owner_name", ownerName);
			}
		}
		updateRegistry(true);
	}

	/**
	 * Vrai pour un vaisseau relu d'un NBT : chunk rechargé, mais aussi toute copie recréée par un changement de dimension
	 * ({@code Entity#teleport} vers un autre niveau relit le NBT de l'ancienne instance par {@code Entity#restoreFrom} : montée
	 * depuis l'Overworld, passage de tranche, {@code /tp}, vaisseau rétabli après une descente ratée). Faux pour un vaisseau
	 * créé dans la partie (assemblage, scission, fusion). Transitoire. Sert à {@code EarthClearance} : seul un vaisseau relu
	 * (monde d'avant la Terre, ou copie arrivée dans la marge) est sorti de la Terre à son chargement.
	 */
	public boolean loadedFromSave() {
		return loadedFromSave;
	}

	/**
	 * Vrai tant que {@code EarthClearance} retient le vaisseau avant de le sortir de la Terre : il attend que les entités des
	 * chunks de sa zone de départ et d'arrivée soient chargées, pour les déplacer avec lui dans le même tick. Son tick ne fait
	 * rien (ni grille de bord, ni simulation, ni transition) ; ses passagers et joueurs attachés suivent sa pose. Transitoire :
	 * un vaisseau retenu sauvegardé est simplement réexaminé à son prochain chargement.
	 */
	public boolean isClearanceHeld() {
		return clearanceHold;
	}

	/** Retient ou libère le vaisseau (serveur, {@code EarthClearance} seulement). */
	public void setClearanceHold(boolean held) {
		clearanceHold = held;
	}

	@Override
	protected void readAdditionalSaveData(ValueInput input) {
		loadedFromSave = true;
		justWoke = false;
		restTicks = 0;
		emptiedInGame = false;
		unreadable = false;
		unreadableBlocks = null;
		unreadableRoomOxygen = null;
		unreadableVanillaWear = null;
		unreadablePaint = null;
		ShipBlockStorage blocks = readBlocks(input);
		if (!unreadable) {
			// Migration douce : les sauvegardes d'avant le correctif des bras (2026-10-22) en contiennent de périmés.
			reconnectStoredTubes(this, blocks, "relu");
		}
		replaceStorage(blocks);
		readRoomOxygen(input);
		readVanillaWear(input);
		readPaint(input);
		seedOrigin = input.read("seed_origin", BlockPos.CODEC).orElse(BlockPos.ZERO);
		readRotation(input);
		Vec3 velocity = readFiniteVector(input, "velocity");
		Vec3 angularVelocity = readFiniteVector(input, "angular_velocity");
		body.velocity.set(velocity == null ? 0.0 : velocity.x, velocity == null ? 0.0 : velocity.y, velocity == null ? 0.0 : velocity.z);
		body.angularVelocity.set(angularVelocity == null ? 0.0 : angularVelocity.x, angularVelocity == null ? 0.0 : angularVelocity.y,
			angularVelocity == null ? 0.0 : angularVelocity.z);
		restoreSavedSpeeds();
		asleep = unreadable || input.getBooleanOr("asleep", true);
		parked = input.getBooleanOr("parked", false);
		anchored = input.getBooleanOr("anchored", false);
		frozen = false;
		frozenTicks = 0;
		belowWorld = false;
		simulatedTick = NOT_SIMULATED;
		ticketAbandoned = false;
		lastActivityTick = NO_ACTIVITY;
		parkTicks = 0;
		autoParkInhibited = false;
		// Le monde a pu changer pendant que le vaisseau était déchargé (sol retiré, terrain régénéré) : un vaisseau garé
		// vérifie à son premier tick qu'un patin touche encore (ou attend que le chunk sous ses patins soit chargé).
		parkCheckPending = parked && !anchored;
		collisionBody.clearContacts();
		control.setDampeners(input.getBooleanOr("dampeners", true));
		control.setHandbrake(input.getBooleanOr("handbrake", false));
		control.setSteer(input.getDoubleOr("wheel_steer", 0.0));
		transitEpoch = Math.max(0L, input.getLongOr("transit_epoch", 0L));
		dock.load(input);
		owner = input.read("owner", UUIDUtil.CODEC).orElse(null);
		ownerName = owner == null ? null : input.getString("owner_name").orElse(null);
		// La position vanilla (« Pos ») est déjà chargée : c'est le centre de masse sauvegardé.
		body.position.set(getX(), getY(), getZ());
		Vec3 savedCenter = readFiniteVector(input, "center_of_mass");
		if (savedCenter != null) {
			if (unreadable) {
				// Rien n'est recalculé : la partie lisible est affichée à sa place et la pose réécrite à l'identique.
				centerOfMass.set(savedCenter.x, savedCenter.y, savedCenter.z);
			} else {
				// Si la table des masses a changé depuis, le centre recalculé diffère : on décale x pour que les blocs restent en place.
				Vector3d shift = new Vector3d(centerOfMass).sub(savedCenter.x, savedCenter.y, savedCenter.z);
				body.rotation.transform(shift);
				body.position.add(shift);
			}
		}
		applyBodyToEntity();
	}

	/**
	 * Blocs sauvegardés, en distinguant « vide » (NBT lisible sans bloc) d'« illisible » (clé absente, bloc
	 * inconnu, donnée corrompue) : dans ce dernier cas le vaisseau devient figé et le NBT brut est conservé.
	 */
	private ShipBlockStorage readBlocks(ValueInput input) {
		Optional<Tag> raw = input.read("blocks", Codec.PASSTHROUGH).map(dynamic -> dynamic.convert(NbtOps.INSTANCE).getValue());
		if (raw.isEmpty()) {
			unreadable = true;
			SpaceCraft.LOGGER.error("Vaisseau {} en {} : aucune donnée de blocs dans la sauvegarde ; vaisseau figé "
				+ "(supprimable par /spacecraft ship delete)", getStringUUID(), blockPosition().toShortString());
			return new ShipBlockStorage();
		}
		ShipBlockStorage.DecodeResult decoded = ShipBlockStorage.decode(raw.get());
		if (!decoded.isComplete()) {
			unreadable = true;
			unreadableBlocks = raw.get().copy();
			SpaceCraft.LOGGER.error("Vaisseau {} en {} : blocs illisibles ({} problème(s), {} bloc(s) lisible(s)). Le NBT d'origine est "
				+ "conservé et réécrit tel quel ; le vaisseau reste figé jusqu'à correction (mod manquant ? donnée corrompue ?)",
				getStringUUID(), blockPosition().toShortString(), decoded.problems().size(), decoded.storage().blockCount());
			for (String problem : decoded.problems()) {
				SpaceCraft.LOGGER.error("  vaisseau {} : {}", getStringUUID(), problem);
			}
		} else if (decoded.storage().isEmpty()) {
			SpaceCraft.LOGGER.warn("Vaisseau {} en {} chargé sans aucun bloc : conservé (supprimable par /spacecraft ship delete)",
				getStringUUID(), blockPosition().toShortString());
		}
		return decoded.storage();
	}

	/**
	 * O2 des pièces sauvegardé (P7) : il devient des dépôts, absorbés au premier passage. Vaisseau illisible : ni pièce ni
	 * écriture, le NBT brut est gardé pour être réécrit tel quel.
	 */
	private void readRoomOxygen(ValueInput input) {
		if (unreadable) {
			unreadableRoomOxygen = input.read("room_oxygen", Codec.PASSTHROUGH).map(dynamic -> dynamic.convert(NbtOps.INSTANCE).getValue())
				.map(Tag::copy).orElse(null);
			return;
		}
		RoomOxygenList oxygen = input.read("room_oxygen", RoomOxygenList.CODEC).orElse(RoomOxygenList.EMPTY);
		if (!oxygen.isEmpty() && !level().isClientSide()) {
			rooms().loadDeposits(oxygen);
		}
	}

	/** Usures des blocs vanilla à sauvegarder. */
	private List<VanillaWearEntry> vanillaWearEntries() {
		List<VanillaWearEntry> entries = new ArrayList<>(storage.vanillaWearCount());
		storage.forEachVanillaWear((pos, wear) -> entries.add(new VanillaWearEntry(pos.asLong(), wear)));
		return entries;
	}

	/**
	 * Usure des blocs vanilla sauvegardée (clé {@value #VANILLA_WEAR_KEY}), lue après les blocs : seules les cases non vides, non
	 * constructibles et non immunisées la reçoivent ; un élément illisible ou invalide (fraction non finie ou nulle) est ignoré avec un
	 * avertissement, une fraction au-delà de 1 ramenée à 1. Vaisseau illisible : le NBT brut est gardé pour être réécrit tel quel.
	 * Serveur seulement.
	 */
	private void readVanillaWear(ValueInput input) {
		Optional<Tag> raw = input.read(VANILLA_WEAR_KEY, Codec.PASSTHROUGH).map(dynamic -> dynamic.convert(NbtOps.INSTANCE).getValue());
		if (unreadable) {
			unreadableVanillaWear = raw.map(Tag::copy).orElse(null);
			return;
		}
		if (raw.isEmpty() || level().isClientSide()) {
			return;
		}
		if (!(raw.get() instanceof ListTag list)) {
			SpaceCraft.LOGGER.warn("Vaisseau {} : usure des blocs vanilla illisible ({} au lieu d'une liste), ignorée", getStringUUID(),
				raw.get().getType().getName());
			return;
		}
		ShipBlockGetter getter = new ShipBlockGetter(storage);
		int ignored = 0;
		String first = null;
		for (int index = 0; index < list.size(); index++) {
			DataResult<VanillaWearEntry> parsed = VanillaWearEntry.CODEC.parse(NbtOps.INSTANCE, list.get(index));
			String problem;
			if (parsed.result().isEmpty()) {
				problem = parsed.error().map(DataResult.Error::message).orElse("?");
			} else {
				VanillaWearEntry entry = parsed.result().get();
				BlockPos pos = BlockPos.of(entry.pos());
				BlockState state = storage.getBlockState(pos);
				if (!(entry.wear() > 0.0F) || Float.isInfinite(entry.wear())) {
					problem = "usure invalide " + entry.wear() + " en " + pos.toShortString();
				} else if (VanillaBlockDamage.immune(state, getter, pos) || !storage.setVanillaWear(pos, entry.wear())) {
					problem = "aucun bloc vanilla abîmable en " + pos.toShortString() + " (" + state + ")";
				} else {
					continue;
				}
			}
			ignored++;
			if (first == null) {
				first = "élément " + index + " : " + problem;
			}
		}
		if (ignored > 0) {
			SpaceCraft.LOGGER.warn("Vaisseau {} : {} usure(s) de bloc vanilla ignorée(s) à la lecture ({})", getStringUUID(), ignored, first);
		}
	}

	/**
	 * Peinture sauvegardée (clé {@value #PAINT_KEY}), lue après les blocs : une section illisible ou une case sans bloc à peindre est
	 * ignorée. À défaut, celle de SC Painter ({@link LegacyPainter}). Vaisseau illisible : le NBT brut est gardé pour être réécrit tel quel.
	 */
	private void readPaint(ValueInput input) {
		if (unreadable) {
			unreadablePaint = input.read(PAINT_KEY, Codec.PASSTHROUGH).map(dynamic -> dynamic.convert(NbtOps.INSTANCE).getValue()).map(Tag::copy)
				.orElse(null);
			return;
		}
		input.read(PAINT_KEY, PaintSections.CODEC).ifPresentOrElse(storage::applyPaint,
			() -> input.read(LegacyPainter.KEY, LegacyPainter.Marks.CODEC).ifPresent(marks -> marks.applyTo(storage)));
	}

	/** Orientation sauvegardée ; identité (et avertissement) si elle est absente, mal formée, nulle ou non finie. */
	private void readRotation(ValueInput input) {
		List<Double> q = input.read("rotation", QUATERNION_CODEC).orElse(null);
		if (q != null && q.size() == 4) {
			Quaterniond rotation = new Quaterniond(q.get(0), q.get(1), q.get(2), q.get(3));
			double lengthSquared = rotation.lengthSquared();
			if (Double.isFinite(lengthSquared) && lengthSquared > 1.0e-12) {
				body.rotation.set(rotation).normalize();
				return;
			}
		}
		SpaceCraft.LOGGER.warn("Vaisseau {} : orientation sauvegardée invalide ({}), remplacée par l'identité", getStringUUID(), q);
		body.rotation.identity();
	}

	/** Vecteur sauvegardé, ou null s'il est absent ou non fini (avec avertissement dans ce dernier cas). */
	private @Nullable Vec3 readFiniteVector(ValueInput input, String name) {
		Vec3 value = input.read(name, Vec3.CODEC).orElse(null);
		if (value != null && !value.isFinite()) {
			SpaceCraft.LOGGER.warn("Vaisseau {} : « {} » sauvegardé non fini ({}), ignoré", getStringUUID(), name, value);
			return null;
		}
		return value;
	}

	/**
	 * Serveur : block entity de la position locale, pour le butin et les composants d'objet (casse et pose à bord) : celle
	 * de nos blocs et des fours, hébergée ; pour un bloc vanilla inerte (tonneau…), une instance temporaire relue de son NBT (ou neuve
	 * s'il n'en a pas), jamais rattachée au monde (sans niveau : ses {@code setChanged} ne touchent aucun chunk). Null sans
	 * block entity, côté client ou pour un vaisseau illisible.
	 */
	public @Nullable BlockEntity blockEntityAt(BlockPos local) {
		if (unreadable || level().isClientSide()) {
			return null;
		}
		BlockState state = storage.getBlockState(local);
		if (state.getBlock() instanceof SEEntityBlock) {
			ShipBlockEntityHost host = blockEntityHost();
			return host == null ? null : host.get(local);
		}
		if (!(state.getBlock() instanceof EntityBlock entityBlock)) {
			return null;
		}
		ShipBlockEntityHost furnaces = ShipFurnace.supports(state) ? blockEntityHost() : null;
		ShipFurnace furnace = furnaces == null ? null : furnaces.furnace(local);
		if (furnace != null) {
			return furnace;
		}
		BlockPos pos = local.immutable();
		CompoundTag data = storage.getBlockEntityData(pos);
		return data != null ? BlockEntity.loadStatic(pos, state, data, level().registryAccess()) : entityBlock.newBlockEntity(pos, state);
	}

	/**
	 * Serveur : réécrit dans le stockage le NBT d'une block entity vanilla inerte obtenue par {@link #blockEntityAt} et
	 * modifiée (composants d'un objet posé). Sans effet pour nos blocs et les fours, dont l'état vivant est hébergé.
	 */
	public void storeInertBlockEntity(BlockEntity blockEntity) {
		if (unreadable || level().isClientSide() || blockEntity instanceof SEBlockEntity || blockEntity instanceof ShipFurnace) {
			return;
		}
		BlockPos local = blockEntity.getBlockPos();
		if (blockEntity.getType().isValid(storage.getBlockState(local))) {
			storage.setBlockEntityData(local, blockEntity.saveWithFullMetadata(level().registryAccess()));
		}
	}

	/** Copie du NBT complet d'une block entity embarquée (état courant pour nos blocs), ou null. */
	public @Nullable CompoundTag getBlockEntityData(BlockPos local) {
		if (blockEntityHost != null && !unreadable) {
			blockEntityHost.saveTo(storage, local);
		}
		CompoundTag data = storage.getBlockEntityData(local);
		return data == null ? null : data.copy();
	}

	// --- Comportement d'entité -----------------------------------------------------------------

	@Override
	protected void defineSynchedData(SynchedEntityData.Builder entityData) {
	}

	@Override
	public boolean hurtServer(ServerLevel level, DamageSource source, float damage) {
		return false;
	}

	/**
	 * {@code /kill} (et tout « tuer » générique) est ignoré : un {@code /kill @e} ne doit pas effacer un vaisseau et
	 * son contenu. Seule la suppression explicite ({@code /spacecraft ship delete}, {@link #discard()}) le retire.
	 */
	@Override
	public void kill(ServerLevel level) {
		SpaceCraft.LOGGER.info("Vaisseau {} : demande de mise à mort ignorée (utiliser /spacecraft ship delete)", getId());
	}

	@Override
	public boolean isAttackable() {
		return false;
	}

	@Override
	public boolean ignoreExplosion(Explosion explosion) {
		return true;
	}

	@Override
	public PushReaction getPistonPushReaction() {
		return PushReaction.IGNORE;
	}

	@Override
	public boolean isIgnoringBlockTriggers() {
		return true;
	}

	@Override
	public boolean canUsePortal(boolean ignorePassenger) {
		return false;
	}

	@Override
	public boolean displayFireAnimation() {
		return false;
	}

	/** Distance de rendu proportionnelle à la taille réelle du vaisseau (et non à la petite boîte de l'entité). */
	@Override
	public boolean shouldRenderAtSqrDistance(double distance) {
		double size = Math.max(getWorldBounds().getSize(), 1.0) * 64.0 * getViewScale();
		return distance < size * size;
	}

	@Override
	public void onRemoval(RemovalReason reason) {
		super.onRemoval(reason);
		if (blockEntityHost != null) {
			// Le contenu a été sauvegardé ou transféré (désassemblage) : les menus encore ouverts à bord se ferment.
			blockEntityHost.unload();
		}
		chunkTicket.release();
		seats.clearOccupation();
		if (level() instanceof ServerLevel serverLevel) {
			// Registre : détruit ou supprimé, le vaisseau n'existe plus ; déchargé, on garde sa dernière pose. Un changement
			// de dimension est repris par la nouvelle instance.
			if (reason.shouldDestroy() && !staleCopy) {
				// (Une copie périmée retirée ne touche pas au registre : il décrit la copie valide.)
				ShipRegistry.get(serverLevel.getServer()).remove(getUUID());
				// Limite de vaisseaux et de bases : le compte de son propriétaire baisse, son refus de base mémorisé est oublié.
				ShipLimits.countDropped(owner());
				// Ses émetteurs GPS disparaissent avec lui (P6b) ; désassemblé, ses blocs se réinscrivent dans le monde.
				GpsRegistry.get(serverLevel.getServer()).removeShip(getUUID());
				// Garde de persistance : ses retenues restent jusqu'à la sauvegarde suivante (désassemblage et fusion les ont reprises).
				ShipSaves.onDestroyed(this);
			} else if (reason == RemovalReason.UNLOADED_TO_CHUNK || reason == RemovalReason.UNLOADED_WITH_PLAYER) {
				updateRegistry(true);
				// Vanilla vient de mettre cette copie en file d'écriture : ses anciens chunks sont réécrits sans elle en fin de tick.
				ShipSaves.onUnloaded(this);
			}
		}
		if (!level().isClientSide()) {
			// Joueurs à bord : détachés avec la pose courante et l'élan du vaisseau.
			ServerShipAttachments.onShipRemoved(this);
			// Index : retiré même si vanilla n'avait pas encore commencé à le suivre (arrivée d'une transition orbitale).
			ShipManager.onShipUnloaded(this);
		}
		if (clientExtension != null) {
			clientExtension.onRemoved(this);
		}
	}

	// --- Blocs fonctionnels à bord (P2b) --------------------------------------------------------

	/** Hôte des block entities s'il existe déjà (jamais créé par l'appel), sinon null ; toujours null côté client. */
	public @Nullable ShipBlockEntityHost existingBlockEntityHost() {
		return blockEntityHost;
	}

	/** Serveur : hôte des block entities, de la grille et du réseau électrique (créé à la demande) ; null côté client. */
	public @Nullable ShipBlockEntityHost blockEntityHost() {
		if (blockEntityHost == null && !level().isClientSide()) {
			blockEntityHost = new ShipBlockEntityHost(this);
		}
		return blockEntityHost;
	}

	/**
	 * Serveur : pièces pressurisées à bord (P7), créées à la demande. Côté client il n'y en a pas (aucun calcul de pièce
	 * côté client) : l'appel échoue.
	 */
	public ShipRoomManager rooms() {
		if (level().isClientSide()) {
			throw new IllegalStateException("Pièces de vaisseau demandées côté client");
		}
		if (rooms == null) {
			rooms = new ShipRoomManager(this);
		}
		return rooms;
	}

	/** Pièces de bord si elles existent déjà (serveur), sinon null : aucun calcul déclenché. */
	public @Nullable ShipRoomManager existingRooms() {
		return rooms;
	}

	/** Recharge des combinaisons aux postes (P5) : nœud du réseau électrique de bord, créé à la demande. */
	public ShipSuitSupport suitSupport() {
		if (suitSupport == null) {
			suitSupport = new ShipSuitSupport(this);
		}
		return suitSupport;
	}

	/** Serveur : contexte de grille du vaisseau (positions locales), ou null côté client. */
	public @Nullable GridContext gridContext() {
		ShipBlockEntityHost host = blockEntityHost();
		return host == null ? null : host.context();
	}

	/** Réécrit l'état courant des block entities à bord dans le stockage (sauvegarde, désassemblage). */
	public void flushBlockEntities() {
		if (blockEntityHost != null && !unreadable) {
			blockEntityHost.saveTo(storage);
		}
	}

	/** Suivi des postes de pilotage, des block entities et des occupants quand un bloc local change. */
	private void onLocalBlockChanged(BlockPos local, BlockState previous, BlockState state) {
		trackCockpit(local, previous, state);
		if (blockEntityHost != null) {
			blockEntityHost.onBlockChanged(local, previous, state);
		}
	}

	/**
	 * Suivi des sièges (poste de pilotage, siège de pilotage, siège passager) : seuls les sièges fonctionnels en sont (P4 :
	 * complets, ou endommagés sans composant perdu). Un siège qui cesse de l'être (retiré, meulé, composants détruits par un
	 * choc) fait descendre son occupant. Commandes à distance (REMOTE_CONTROL_DESIGN, lot 2) : même règle ; celle d'une session
	 * qui cesse de servir met fin à la session (aucun bloc écrit : sûr pendant ce changement de bloc).
	 */
	private void trackCockpit(BlockPos local, BlockState previous, BlockState state) {
		if (isSeat(state)) {
			trackSeat(local, state);
		} else if (isSeat(previous)) {
			// L'occupant descend d'abord : d'un siège déjà oublié, un passager compterait un instant comme pilote.
			int occupant = seats.occupant(local);
			if (occupant != -1 && !level().isClientSide() && level().getEntity(occupant) instanceof Entity passenger) {
				passenger.stopRiding();
			}
			untrackSeat(local);
		}
		if (RemoteControlBlock.isOperational(state)) {
			seats.addRemoteControl(local);
		} else if (RemoteControlBlock.isOperational(previous) && seats.removeRemoteControl(local) && !level().isClientSide()) {
			RemoteSessions.endShip(this, RemoteEnd.CONTROL_LOST);
		}
	}

	private static boolean isSeat(BlockState state) {
		return ControlSeat.isOperationalSeat(state);
	}

	/** Note le siège fonctionnel {@code state} à la position locale {@code pos} : siège passager, ou poste de commande. */
	private void trackSeat(BlockPos pos, BlockState state) {
		if (ControlSeat.isPassengerSeat(state)) {
			seats.addPassengerSeat(pos);
		} else {
			seats.addCockpit(pos);
		}
	}

	/** Oublie le siège, poste ou siège passager, de la position locale {@code pos} ; renvoie l'identifiant de son occupant, ou -1. */
	private int untrackSeat(BlockPos pos) {
		seats.removePassengerSeat(pos);
		return seats.removeCockpit(pos);
	}

	// --- Construction (P4) -----------------------------------------------------------------------

	/** Entrée de construction du bloc local (incomplet ou endommagé), ou null ; serveur seulement (jamais synchronisée). */
	public @Nullable ConstructionState getConstructionState(BlockPos local) {
		return storage.getConstructionState(local);
	}

	/** Serveur : écrit ({@code null} : retire) l'entrée de construction d'un bloc local. Sans effet sur un vaisseau illisible. */
	public void setConstructionState(BlockPos local, @Nullable ConstructionState state) {
		if (unreadable) {
			SpaceCraft.LOGGER.warn("Vaisseau {} illisible : construction ignorée en {}", getId(), local.toShortString());
			return;
		}
		storage.setConstructionState(local.immutable(), state);
	}

	// --- Usure des blocs vanilla (chantier vanilla-armor) ------------------------------------------

	/**
	 * Usure du bloc vanilla local : fraction de sa résistance à bord (0 : intact, 1 : il cède). Serveur seulement (jamais
	 * synchronisée : les fissures passent par {@code ShipBreakProgressPayload}). Jamais réparée à bord : elle reste jusqu'à la casse ou
	 * au remplacement du bloc, et suit le vaisseau (sauvegarde, scission, fusion, changement de dimension).
	 */
	public float getVanillaWear(BlockPos local) {
		return storage.getVanillaWear(local);
	}

	/**
	 * Serveur : écrit l'usure du bloc vanilla local (≤ 0 : retirée ; ignorée sur l'air ou un bloc constructible). Point d'entrée des
	 * dégâts réels (armes, flammes, chocs : {@code VanillaBlockDamage}) ; le chargement, la copie, l'import et l'assemblage écrivent le
	 * stockage directement. Sans effet sur un vaisseau illisible ou côté client.
	 */
	public void setVanillaWear(BlockPos local, float wear) {
		if (unreadable) {
			SpaceCraft.LOGGER.warn("Vaisseau {} illisible : usure ignorée en {}", getId(), local.toShortString());
			return;
		}
		if (level().isClientSide()) {
			return;
		}
		storage.setVanillaWear(local.immutable(), wear);
	}

	// --- Peinture ----------------------------------------------------------------------------------

	/** Peinture du bloc local ({@code Paint}, 0 : non peint), des deux côtés. */
	public int getPaint(BlockPos local) {
		return storage.getPaint(local);
	}

	/**
	 * Serveur : peint le bloc local ({@code Paint#NONE} : retire la peinture) et le diffuse au tick suivant avec les blocs changés. Ni la
	 * masse, ni la coque, ni le sommeil du vaisseau ne changent. Renvoie vrai si la peinture a changé ; sans effet sur un vaisseau illisible.
	 */
	public boolean setPaint(BlockPos local, int paint) {
		if (unreadable || level().isClientSide() || !storage.setPaint(local, paint)) {
			return false;
		}
		pendingChanges.put(local.asLong(), storage.getBlockState(local));
		return true;
	}

	/**
	 * Le joueur peut-il atteindre le bloc local (portée d'interaction + {@code buffer}) ? La distance est mesurée de son
	 * œil au bloc ; elle ne dépend pas de la rotation, d'où le calcul en local. Attaché à ce vaisseau (vie à bord), son œil
	 * local fait foi ; sinon son œil monde est ramené par la pose courante, avec une tolérance de
	 * {@value #INTERACTION_LAG_SECONDS} s de vitesse du vaisseau (sa pose côté client est en retard : interpolation de 2 à
	 * 3 ticks plus la latence).
	 */
	public boolean isWithinInteractionRange(Player player, BlockPos local, double buffer) {
		ShipAttachment attachment = ShipAttachable.of(player);
		Vec3 eye;
		double range = player.blockInteractionRange() + buffer;
		if (attachment != null && attachment.shipId == getId()) {
			eye = attachment.reachFeet().add(0.0, player.getEyeHeight(), 0.0);
		} else {
			eye = getTransform().toLocal(player.getEyePosition());
			range += body.velocity.length() * INTERACTION_LAG_SECONDS;
		}
		return new AABB(local).distanceToSqr(eye) < range * range;
	}

	/** Retard de la pose vue par un client non attaché, toléré dans la portée d'interaction (s). */
	private static final double INTERACTION_LAG_SECONDS = 0.25;

	// --- Pilotage (P2b) -------------------------------------------------------------------------

	/** Intervalle (ticks) d'envoi de l'état du vaisseau au HUD des pilotes. */
	private static final int PILOT_STATUS_INTERVAL = 2;
	/** Intervalle (ticks) de mise à jour du registre des vaisseaux en vol. */
	private static final int REGISTRY_INTERVAL = 20;
	/** Marge verticale d'une position de sortie. */
	private static final double EXIT_CLEARANCE = 0.1;
	/**
	 * Rayon (cases, sur chaque axe) de la recherche de la place libre la plus proche autour d'un poste dont ni les places ni la
	 * colonne de sortie ne conviennent ({@link #findFreeExit}) : 7 × 7 × 7 cases au plus.
	 */
	private static final int EXIT_SEARCH_RADIUS = 3;
	/**
	 * Nombre de places libres mais coupées du poste ({@link CarrySweep.ExitVerdict#CUT_OFF}, chacune un balayage) auquel la recherche
	 * de la place la plus proche s'arrête sans résultat : borne le pire cas (petit vaisseau ouvert derrière une paroi mince du monde
	 * ou d'un autre vaisseau, toutes ses places libres mais aucune joignable).
	 */
	private static final int EXIT_CUT_OFF_LIMIT = 16;
	/**
	 * Tick de jeu du dernier « non » de {@link #hasExitAboard}, par identifiant d'occupant : la question est posée à chaque tick
	 * pour un occupant sans droit gardé assis, et sa recherche (places du poste, colonne, cases autour, jugées contre le monde et
	 * les autres vaisseaux) n'est refaite que tous les {@link SeatExits#RETRY_TICKS} ticks, comme celle de la touche Maj. Il se
	 * lève donc au plus ce délai après qu'une place s'est libérée. Serveur ; oublié quand l'occupant quitte le vaisseau.
	 */
	private final Int2LongOpenHashMap exitRefusals = new Int2LongOpenHashMap();

	public ShipSeats seats() {
		return seats;
	}

	public ShipControlState control() {
		return control;
	}

	/** Roues à bord (serveur ; vide côté client avant le lot R3), tenues par {@link WheelService}. */
	public ShipWheels wheels() {
		return wheels;
	}

	/** Chunk retenu par les tickets du vaisseau, ou null (tests, débogage). */
	public @Nullable ChunkPos ticketChunk() {
		return chunkTicket.current();
	}

	/** Rayon (chunks) de la zone chargée autour du vaisseau, 0 sans ticket (tests, débogage). */
	public int ticketRadius() {
		return chunkTicket.loadRadius();
	}

	/** Pilote aux commandes (premier joueur assis à un poste, jamais un passager), ou null. */
	public @Nullable Entity controllingPilot() {
		int id = seats.controllerId();
		return id == -1 ? null : level().getEntity(id);
	}

	/**
	 * Commandant du vaisseau (REMOTE_CONTROL_DESIGN, lot 2) : le pilote assis aux commandes ({@link #controllingPilot}), sinon le
	 * pilote distant (serveur) ; null s'il n'y en a pas. C'est lui qui pilote, tire et répond des chocs.
	 */
	public @Nullable Entity commander() {
		int id = seats.commanderId();
		return id == -1 ? null : level().getEntity(id);
	}

	/**
	 * Serveur : assoit le joueur au poste de pilotage ou au siège passager local {@code cockpit} (système de passagers vanilla).
	 * Un seul occupant par siège ; un joueur déjà à bord change simplement de siège. Un poste est réservé à l'équipage et aux
	 * opérateurs ({@link ShipOwnership#mayPilot}, 2026-12-05) : un autre joueur reçoit le refus habituel et ne s'assoit pas. Un siège
	 * passager ne commande rien : tout joueur s'y assoit ({@link SeatRights}).
	 */
	public InteractionResult trySeat(ServerPlayer player, BlockPos cockpit) {
		if (unreadable || isRemoved() || !seats.isSeat(cockpit)) {
			return InteractionResult.FAIL;
		}
		if (seats.isCockpit(cockpit) && !ShipOwnership.checkPilot(player, this)) {
			return InteractionResult.FAIL;
		}
		int occupant = seats.occupant(cockpit);
		if (occupant == player.getId()) {
			return InteractionResult.SUCCESS;
		}
		if (occupant != -1) {
			player.sendOverlayMessage(Component.translatable(ControlSeat.orDefault(getBlockState(cockpit)).occupiedMessage()));
			return InteractionResult.FAIL;
		}
		if (player.getVehicle() == this) {
			long gameTime = level().getGameTime();
			if (gameTime - seats.seatedSince(player.getId()) < SEAT_CHANGE_COOLDOWN_TICKS) {
				// Délai de recharge : un client qui alterne deux postes à chaque tick ne fait rien de plus qu'un clic par demi-seconde.
				return InteractionResult.FAIL;
			}
			// Changement de poste : l'entrée en cours était exprimée dans le repère de l'ancien poste.
			clearPilotInputIfController(player);
			seats.release(player.getId(), false);
			seats.assign(player.getId(), cockpit.immutable(), gameTime);
			// Un passager qui passe à un poste peut prendre les commandes à un pilote distant.
			endRemoteIfSeatedPilot(player);
			ShipSync.broadcastSeats(this);
			return InteractionResult.SUCCESS;
		}
		pendingSeat = cockpit.immutable();
		try {
			return player.startRiding(this) ? InteractionResult.SUCCESS : InteractionResult.FAIL;
		} finally {
			pendingSeat = null;
		}
	}

	/**
	 * Serveur : entrée du pilote aux commandes (déjà validée par l'appelant), bascule éventuelle des amortisseurs. Une
	 * entrée nulle (envoyée à chaque tick de pilotage) ne réveille pas le vaisseau : il peut s'endormir sous un pilote
	 * immobile ; le contrôleur le réveille à la première commande ({@code ShipController#keepsAwake}).
	 */
	public void applyPilotInput(PilotInput input, boolean toggleDampeners) {
		if (unreadable) {
			return;
		}
		PilotInput sanitized = input.sanitized();
		control.setInput(sanitized, level().getGameTime());
		if (toggleDampeners) {
			control.setDampeners(!control.dampeners());
		}
		if (toggleDampeners || !sanitized.isZero()) {
			wakeUp();
		}
	}

	/**
	 * Serveur : entrée numérotée ({@code seq > 0}) du pilote aux commandes {@code pilot} (déjà validé par l'appelant), avec ses
	 * drapeaux ({@code PilotInputPayload} : amortisseurs, verrouillage). P8, lot E : mise en file, appliquée au pré-tick à
	 * raison d'une par tick ({@link ShipControlState#offer}, {@link ShipControlState#consume}) ; son numéro revient au client dans
	 * la pose (accusé de la prédiction). Drapeaux et réveil s'appliquent à la consommation, dans l'ordre des entrées.
	 */
	public void applyPilotInput(PilotInput input, int flags, int seq, ServerPlayer pilot) {
		if (unreadable) {
			return;
		}
		control.offer(pilot.getId(), seq, input.sanitized(), flags, level().getGameTime());
	}

	/**
	 * Pré-tick (P8, lot E) : consomme l'entrée numérotée du tick ; bascule des amortisseurs et du frein à main, demande de
	 * verrouillage (traitée en phase d'amarrage, droits du pilote vérifiés alors) et réveil, comme à la réception d'une entrée non
	 * numérotée. Pilote privé de commandes dans un groupe amarré ({@link DockingService#barredFromCommand}, audit du 2026-12-05,
	 * 2.C1) : entrée remise à zéro (numérotée ou non), ni amortisseurs ni gâchette ; frein à main et verrouillage gardés ; rappel
	 * s'il essaie de piloter. Son entrée brute est notée comme lutte ({@code ShipControlState#noteStruggle}) : arrachement d'une
	 * saisie par patin.
	 */
	private void consumePilotInput(long gameTime) {
		ShipControlState.Consumed consumed = control.consume(gameTime);
		boolean barred = seats.hasCommander() && DockingService.barredFromCommand(this);
		int flags = consumed == null ? 0 : consumed.flags();
		if (barred) {
			boolean tried = !control.inputAt(gameTime).isZero()
				|| (flags & (PilotInputPayload.FLAG_TOGGLE_DAMPENERS | PilotInputPayload.FLAG_FIRE)) != 0;
			if (consumed != null) {
				// Lutte d'un vaisseau saisi par patin : son arrachement lit cette entrée (GearBreakaway), jamais le vol.
				control.noteStruggle(consumed.input(), gameTime);
			}
			control.setInput(PilotInput.ZERO, gameTime);
			flags &= ~(PilotInputPayload.FLAG_TOGGLE_DAMPENERS | PilotInputPayload.FLAG_FIRE);
			if (tried && commander() instanceof ServerPlayer pilot) {
				DockingService.noticeBarred(pilot, this, gameTime);
			}
		}
		if (consumed == null) {
			return;
		}
		boolean toggleDampeners = (flags & PilotInputPayload.FLAG_TOGGLE_DAMPENERS) != 0;
		// Gâchette tenue (P9, lot 2) : appliquée aux blocs équipés par EquipService#tick, juste après.
		control.setFire((flags & PilotInputPayload.FLAG_FIRE) != 0, gameTime);
		if (toggleDampeners) {
			control.setDampeners(!control.dampeners());
		}
		boolean toggleHandbrake = (flags & PilotInputPayload.FLAG_TOGGLE_HANDBRAKE) != 0;
		if (toggleHandbrake) {
			// Frein à main des roues (WHEELS_DESIGN) : comme les amortisseurs, au moment où l'entrée prend effet.
			control.setHandbrake(!control.handbrake());
		}
		boolean toggleLock = (flags & PilotInputPayload.FLAG_TOGGLE_LOCK) != 0;
		if (toggleLock && level() instanceof ServerLevel serverLevel && commander() instanceof ServerPlayer pilot) {
			// Touche P partagée avec le frein à main (WHEELS_DESIGN, lot R3) : « rien à verrouiller » devient l'état du frein à main.
			DockingService.get(serverLevel).requestLockKey(this, pilot, toggleHandbrake);
		} else if (toggleHandbrake && commander() instanceof ServerPlayer pilot) {
			// Touche dédiée (ou barre d'outils) : état du frein à main dans la barre d'action.
			pilot.sendOverlayMessage(WheelService.handbrakeMessage(this));
		}
		if (toggleDampeners || toggleHandbrake || !barred && !consumed.input().isZero()) {
			wakeUp();
		}
	}

	// --- Transitions orbitales (P6b) -------------------------------------------------------------

	/** Champs de gravité artificielle à bord (repère local), pour toute entité dans leur boîte. */
	public ShipGravityFields gravityFields() {
		return gravityFields;
	}

	/** Attraction des générateurs de gravité sur ce vaisseau, s'il porte des roues (serveur). */
	public VehicleGravity vehicleGravity() {
		return vehicleGravity;
	}

	/** Propriétaire du vaisseau (voir le champ), ou null. */
	public @Nullable UUID owner() {
		return owner;
	}

	/** Nom du propriétaire noté à l'assemblage, ou null. */
	public @Nullable String ownerName() {
		return ownerName;
	}

	/** Pose le propriétaire (assemblage par un joueur, commande) ; null : vaisseau sans propriétaire. */
	public void setOwner(@Nullable UUID owner, @Nullable String ownerName) {
		this.owner = owner;
		this.ownerName = owner == null ? null : ownerName;
	}

	/** Époque de transit (voir le champ). */
	public long transitEpoch() {
		return transitEpoch;
	}

	/** Passage orbital qui commence : époque suivante, sauvegardée avec la copie recréée dans la destination. */
	public void beginTransit() {
		transitEpoch++;
	}

	/** Passage annulé (recréation impossible) : époque d'avant. */
	public void cancelTransit() {
		transitEpoch = Math.max(0L, transitEpoch - 1L);
	}

	/** Copie périmée détectée à son arrivée dans un niveau (garde anti-duplication) : retirée en fin de tick serveur. */
	public boolean isStaleCopy() {
		return staleCopy;
	}

	public void markStaleCopy() {
		staleCopy = true;
	}

	/** Cette copie remplace, dans le même niveau, une copie plus ancienne qui vient d'être retirée (M14). */
	public void markSupersededOlderCopy() {
		supersededOlderCopy = true;
	}

	/** Vrai, une seule fois, si cette copie a remplacé une copie plus ancienne du même niveau ({@link #markSupersededOlderCopy}). */
	public boolean takeSupersededOlderCopy() {
		boolean superseded = supersededOlderCopy;
		supersededOlderCopy = false;
		return superseded;
	}

	/**
	 * Serveur, juste après la recréation dans la destination ({@code ShipTransfer}) : activité notée, entrée du pilote
	 * recopiée, croisière ({@code ShipControlState#coastUntil}) s'il avait un pilote, tickets de chunks posés tout de suite
	 * (sinon un vaisseau inoccupé ne serait jamais tické dans un niveau sans joueur) et registre à jour (nouvelle époque
	 * en attente d'écriture, écrite tout de suite : {@link ShipRegistry#recordTransit}).
	 */
	public void onTransitArrival(long transitTick, PilotInput input, boolean hadPilot, int coastTicks) {
		// Indexé tout de suite (ses occupants le cherchent dans ce tick), sans attendre le suivi de son chunk par vanilla.
		ShipManager.onShipLoaded(this);
		markActivity();
		control.setInput(input, transitTick);
		if (hadPilot) {
			control.coastUntil(transitTick + coastTicks, transitTick);
		}
		chunkTicket.update(this, true);
		if (level() instanceof ServerLevel serverLevel) {
			// Nouvelle époque notée en attente et écrite tout de suite (TransitSaves lèvera l'attente).
			ShipRegistry.get(serverLevel.getServer()).recordTransit(this);
			GpsRegistry.get(serverLevel.getServer()).onShipMoved(this);
			ShipTransform pose = getTransform();
			registeredPosition = new Vec3(pose.position().x(), pose.position().y(), pose.position().z());
			registeredRotation.set(pose.rotation());
		}
	}

	/**
	 * Serveur : rassoit au poste {@code seat} un joueur déjà téléporté dans le niveau de ce vaisseau (transition orbitale, scission,
	 * fusion). Montée forcée (pas de délai d'embarquement) ; le poste est imposé par {@link #pendingSeat}. Le joueur n'a pas quitté
	 * son poste : sa barre d'outils affichée reste la même ({@link ToolbarService#onReseated}). Faux si le poste n'existe plus ou est
	 * pris.
	 */
	public boolean reseatAfterTransit(ServerPlayer player, BlockPos seat) {
		if (unreadable || isRemoved() || !seats.isFree(seat) || player.level() != level()) {
			return false;
		}
		pendingSeat = seat.immutable();
		try {
			if (!player.startRiding(this, true, false)) {
				return false;
			}
		} finally {
			pendingSeat = null;
		}
		ToolbarService.onReseated(player, getId(), seat);
		return true;
	}

	/** Remet l'entrée pilote à zéro si {@code entity} est le commandant, assis ou à distance (serveur). */
	private void clearPilotInputIfController(Entity entity) {
		if (!level().isClientSide() && seats.commanderId() == entity.getId()) {
			control.setInput(PilotInput.ZERO, level().getGameTime());
		}
	}

	/** Client : table d'occupation reçue du serveur. */
	public void applySeats(int[] entityIds, long[] positions) {
		seats.replaceOccupation(entityIds, positions);
	}

	/**
	 * Seuls des joueurs s'assoient, et seulement à un siège libre : un poste pour l'équipage et les opérateurs
	 * ({@link ShipOwnership#mayPilot} : toute montée non forcée, pas seulement {@link #trySeat}), un siège passager pour tous. Le
	 * client suit le serveur.
	 */
	@Override
	protected boolean canAddPassenger(Entity passenger) {
		if (level().isClientSide()) {
			return true;
		}
		if (!(passenger instanceof Player player) || unreadable) {
			return false;
		}
		BlockPos seat = pendingSeat != null ? pendingSeat : boardingSeat(player);
		return seat != null && seats.isFree(seat) && (seats.isPassengerSeat(seat) || ShipOwnership.mayPilot(player, this));
	}

	/**
	 * Siège d'une montée sans siège demandé ({@code /ride}, montée forcée) : le premier poste libre pour qui a le droit de piloter,
	 * sinon le premier siège passager libre ; à défaut un poste libre (montée forcée d'un joueur hors de l'équipage :
	 * {@link SeatRights} le lève au tick suivant). Null : aucune place.
	 */
	private @Nullable BlockPos boardingSeat(Entity passenger) {
		BlockPos cockpit = seats.firstFreeCockpit();
		if (cockpit != null && passenger instanceof Player player && ShipOwnership.mayPilot(player, this)) {
			return cockpit;
		}
		BlockPos seat = seats.firstFreePassengerSeat();
		return seat != null ? seat : cockpit;
	}

	/** Un pilote assis aux commandes l'emporte sur le pilote distant (REMOTE_CONTROL_DESIGN, lot 2) ; pas un passager. */
	private void endRemoteIfSeatedPilot(Entity seated) {
		if (seats.remoteId() != -1 && seats.controllerId() == seated.getId()) {
			RemoteSessions.endShip(this, RemoteEnd.SEATED_PILOT);
		}
	}

	@Override
	protected void addPassenger(Entity passenger) {
		super.addPassenger(passenger);
		if (!level().isClientSide()) {
			BlockPos seat = pendingSeat != null && seats.isFree(pendingSeat) ? pendingSeat : boardingSeat(passenger);
			if (seat != null) {
				seats.assign(passenger.getId(), seat, level().getGameTime());
			}
			endRemoteIfSeatedPilot(passenger);
			ShipSync.broadcastSeats(this);
			wakeUp();
		}
	}

	@Override
	protected void removePassenger(Entity passenger) {
		super.removePassenger(passenger);
		// Sortie, déconnexion (descendu avant sauvegarde) ou mort du pilote : sa dernière entrée ne survit pas 10 ticks.
		clearPilotInputIfController(passenger);
		// Client : ne rien libérer, la table reçue du serveur fait foi (rediffusée à chaque départ). À chaque nouvel arrivant, le paquet
		// des passagers de vanilla fait descendre puis remonter tout le monde, après cette table : libérer les sièges ici sortait les
		// autres du leur, et le premier assis de ses commandes (deux postes de pilotage, corrigé le 2026-12-22).
		if (!level().isClientSide()) {
			// Le poste quitté est retenu pour la position de sortie (calculée dans le même stopRiding).
			seats.release(passenger.getId(), true);
			// Corps d'un pilote distant descendu de son poste : sa session prend fin (revue du lot 2, I-1).
			RemoteSessions.onDismount(passenger);
			ShipSync.broadcastSeats(this);
			// Dernier occupant parti : le délai de rétention des chunks part d'ici.
			markActivity();
			// Délai de remontée de vanilla (60 ticks) : un siège du monde le respecte avant de créer sa monture.
			WorldSeats.noteDismount(passenger);
			exitRefusals.remove(passenger.getId());
		}
	}

	/**
	 * Jamais « un seul joueur à bord » pour vanilla : sinon un pilote qui se déconnecte emporterait le vaisseau dans
	 * son fichier de joueur et le retirerait du monde, comme un bateau. Le vaisseau reste sauvegardé avec son chunk ;
	 * le pilote est descendu de son siège avant sa propre sauvegarde ({@code ServerPlayerEvents.LEAVE}).
	 */
	@Override
	public boolean hasExactlyOnePlayerPassenger() {
		return false;
	}

	/**
	 * Place l'occupant d'un poste au siège transformé en monde : son œil à l'œil du siège, son regard (lacet et tangage
	 * monde) le long de l'axe avant du siège, ce qui garde justes les lancers de rayon vanilla (seul le roulis manque).
	 * Le lacet reste continu d'un tick à l'autre pour une interpolation sans saut. Avant vertical ou presque dans le monde (poste
	 * tourné vers le haut ou le bas) : le lacet vient du haut du poste, mêlé à celui de l'avant à moins de 3° de la verticale
	 * ({@link SeatFrame#riderYaw}), et non de la seule composante horizontale de l'avant, qui n'est que le bruit de la pose et ferait
	 * tourner le corps.
	 */
	@Override
	protected void positionRider(Entity passenger, MoveFunction moveFunction) {
		BlockPos seat = seats.seatOf(passenger.getId());
		if (seat == null) {
			super.positionRider(passenger, moveFunction);
			return;
		}
		BlockState seatState = getBlockState(seat);
		// Avant du poste = rotation du poste · (0, 0, −1), c'est-à-dire le nord de son orientation.
		Direction front = SeatFrame.orientation(seatState).north();
		ShipTransform pose = getTransform();
		Vector3d eye = pose.localToWorld(SeatFrame.eyeLocal(seat, seatState, new Vector3d()), new Vector3d());
		moveFunction.accept(passenger, eye.x, eye.y - passenger.getEyeHeight(), eye.z);
		Vector3d forward = pose.localDirToWorld(new Vector3d(front.getStepX(), front.getStepY(), front.getStepZ()), new Vector3d());
		Direction top = SeatFrame.orientation(seatState).up();
		Vector3d up = pose.localDirToWorld(new Vector3d(top.getStepX(), top.getStepY(), top.getStepZ()), new Vector3d());
		float yaw = (float) SeatFrame.riderYaw(forward.x, forward.y, forward.z, up.x, up.y, up.z);
		float pitch = (float) Math.toDegrees(-Math.asin(Mth.clamp(forward.y, -1.0, 1.0)));
		float continuousYaw = passenger.getYRot() + Mth.wrapDegrees(yaw - passenger.getYRot());
		passenger.setYRot(continuousYaw);
		passenger.setXRot(pitch);
		passenger.setYHeadRot(continuousYaw);
		if (passenger instanceof LivingEntity living) {
			living.setYBodyRot(continuousYaw);
		}
	}

	/**
	 * Sortie sûre ({@link #findExitLocal}) : devant le poste, puis sur ses côtés, derrière, au-dessus de sa colonne, enfin la place
	 * libre la plus proche autour de lui, sur un bloc du vaisseau. Une place convient à un joueur si sa boîte debout y est libre
	 * dans le vaisseau, dans le monde et hors des blocs des autres vaisseaux, et si rien du monde ni d'un autre vaisseau ne la
	 * sépare du poste. Il y est ensuite attaché debout (vie à bord, P3) : il reste dans le vaisseau même s'il bouge, et sa position
	 * monde est ancrée à l'œil comme pour tout joueur attaché. Une autre entité n'y descend que si le monde ne la bloque pas.
	 *
	 * <p>Aucune place libre : la touche Maj n'arrive pas jusqu'ici, le joueur reste assis ({@link #hasFreeExit},
	 * {@link SeatExits}), et un occupant sans droit n'est pas levé ({@link #hasExitAboard}). Seule une descente forcée y arrive
	 * (poste détruit, déconnexion) : repli sur l'ancienne règle, la première place libre dans la seule grille du vaisseau, et à
	 * défaut son toit au-dessus de la colonne de sortie du poste ({@link ControlSeat#exitColumn} ; et non plus au X/Z monde du
	 * joueur, qui pouvait tomber dans le terrain ou le vide). Le joueur y est attaché : ni écrasé ni étouffé tant qu'il l'est.
	 */
	@Override
	public Vec3 getDismountLocationForPassenger(LivingEntity passenger) {
		BlockPos seat = seats.takeLastSeat(passenger.getId());
		if (seat != null) {
			Vec3 exit = findExitLocal(passenger, seat, true);
			if (exit == null && passenger instanceof ServerPlayer) {
				// Descente forcée sans place libre : la grille du vaisseau seule, comme avant la vérification du monde.
				exit = findExitLocal(passenger, seat, false);
			}
			if (exit != null) {
				return dismountTo(passenger, seat, exit);
			}
			BoundingBox bounds = storage.bounds();
			if (bounds != null && passenger instanceof ServerPlayer) {
				// Toit du vaisseau au-dessus de la colonne de sortie du poste (au-dessus de sa verrière pour le poste de pilotage).
				BlockState seatState = getBlockState(seat);
				BlockPos column = ControlSeat.orDefault(seatState).exitColumn(seat, seatState);
				return dismountTo(passenger, seat, new Vec3(column.getX() + 0.5, bounds.maxY() + 1 + EXIT_CLEARANCE, column.getZ() + 0.5));
			}
		}
		return new Vec3(passenger.getX(), getWorldBounds().maxY + EXIT_CLEARANCE, passenger.getZ());
	}

	/**
	 * Serveur : la descente du passager assis {@code passenger} (celle de Maj, {@link #getDismountLocationForPassenger}) le
	 * laisserait-elle à bord, dans les bornes du vaisseau ? Faux s'il n'est pas assis à un poste, s'il n'a aucune place de sortie
	 * libre, ou si sa sortie est dehors : sur le toit, au-dessus de la colonne de sortie du poste, ou à côté d'un poste posé au bord
	 * de la coque. Pour lever un occupant sans le mettre dehors ({@link SeatRights#dismountStrangers}).
	 */
	public boolean hasExitAboard(LivingEntity passenger) {
		BlockPos seat = seats.seatOf(passenger.getId());
		BoundingBox bounds = storage.bounds();
		if (seat == null || bounds == null) {
			return false;
		}
		int id = passenger.getId();
		long now = level().getGameTime();
		if (exitRefusals.containsKey(id)) {
			long since = now - exitRefusals.get(id);
			if (since >= 0 && since < SeatExits.RETRY_TICKS) {
				return false;
			}
		}
		Vec3 exit = findExitLocal(passenger, seat, true);
		if (exit != null && bounds.isInside(BlockPos.containing(exit))) {
			exitRefusals.remove(id);
			return true;
		}
		exitRefusals.put(id, now);
		return false;
	}

	/**
	 * Serveur : le joueur assis {@code player} a-t-il une place de sortie libre ({@link #findExitLocal}, recherche vérifiée) ?
	 * C'est la question que pose la touche Maj avant de le lever ({@link SeatExits#mayStandUp}) : faux, il reste assis au lieu de
	 * descendre dans un bloc du monde ou dans la coque d'un autre vaisseau. Vrai s'il n'est pas assis à un poste (rien à juger :
	 * la descente garde son repli).
	 */
	public boolean hasFreeExit(ServerPlayer player) {
		BlockPos seat = seats.seatOf(player.getId());
		return seat == null || findExitLocal(player, seat, true) != null;
	}

	/**
	 * Position monde de descente au point local {@code feet} ; un joueur y sera attaché, regard dans l'axe du poste (lacet de son
	 * avant s'il est horizontal, 0 sinon).
	 */
	private Vec3 dismountTo(LivingEntity passenger, BlockPos seat, Vec3 feet) {
		ShipTransform pose = getTransform();
		if (passenger instanceof ServerPlayer player) {
			Direction front = SeatFrame.orientation(getBlockState(seat)).north();
			float yaw = front.getAxis().isHorizontal() ? front.toYRot() : 0.0F;
			ServerShipAttachments.scheduleSeatExit(player, this, feet, yaw, 0.0F);
			return AttachFrames.worldPosition(pose, feet, player.getEyeHeight());
		}
		return pose.toWorld(feet);
	}

	/**
	 * Pieds locaux d'une place de sortie du poste {@code seat}, ou null. Places essayées, dans l'ordre : celles du poste
	 * ({@link ControlSeat#exitCandidates}), puis les paires de cases libres de sa colonne ({@link ControlSeat#exitColumn}), de bas en
	 * haut jusqu'au-dessus du vaisseau. Une place n'est essayée que si sa case et celle du dessus sont libres dans la grille.
	 * <ul>
	 *   <li>Joueur, recherche vérifiée ({@code checked}) : la place doit être libre pour lui ({@link #exitVerdict}) ; si aucune de
	 *       celles-là ne l'est, la place libre la plus proche autour du siège ({@link #findFreeExit}). En solo et en créatif, une
	 *       seconde recherche se contente ensuite d'une place à bord où son corps tient (cabine d'un vaisseau à l'envers).</li>
	 *   <li>Joueur, sans vérification (repli d'une descente forcée qui n'a aucune place libre) : la première de ces places, jugée
	 *       dans la seule grille du vaisseau. C'était la règle avant la vérification.</li>
	 *   <li>Autre entité : la première de ces places que le monde ne bloque pas.</li>
	 * </ul>
	 */
	private @Nullable Vec3 findExitLocal(LivingEntity passenger, BlockPos seat, boolean checked) {
		BlockState seatState = getBlockState(seat);
		ControlSeat control = ControlSeat.orDefault(seatState);
		if (checked && passenger instanceof ServerPlayer player) {
			Vec3 exit = findFreeExit(player, seat, seatState, control, false);
			// Solo et créatif : rien ne détache un joueur à bord dont la boîte monde mord un bloc ; à défaut de mieux, son corps suffit.
			return exit != null || ServerShipAttachments.restoreChecked(player) ? exit : findFreeExit(player, seat, seatState, control, true);
		}
		List<BlockPos> candidates = new ArrayList<>(control.exitCandidates(seat, seatState));
		candidates.addAll(exitColumnPairs(seat, seatState, control));
		ShipTransform pose = getTransform();
		for (BlockPos candidate : candidates) {
			if (!isOpenPair(candidate)) {
				continue;
			}
			Vec3 feet = exitFeet(candidate);
			if (passenger instanceof ServerPlayer) {
				return feet;
			}
			AABB box = passenger.getDimensions(Pose.STANDING).makeBoundingBox(pose.toWorld(feet));
			if (level().noCollision(passenger, box)) {
				return feet;
			}
		}
		return null;
	}

	/** Cases de la colonne de sortie du poste dont la paire est libre dans la grille, de bas en haut jusqu'au-dessus du vaisseau. */
	private List<BlockPos> exitColumnPairs(BlockPos seat, BlockState seatState, ControlSeat control) {
		BoundingBox bounds = storage.bounds();
		if (bounds == null) {
			return List.of();
		}
		List<BlockPos> pairs = new ArrayList<>();
		BlockPos column = control.exitColumn(seat, seatState);
		for (int y = column.getY(); y <= bounds.maxY() + 1; y++) {
			BlockPos cell = new BlockPos(column.getX(), y, column.getZ());
			if (isOpenPair(cell)) {
				pairs.add(cell);
			}
		}
		return pairs;
	}

	/**
	 * Recherche vérifiée de {@link #findExitLocal} pour le joueur {@code player} : la première place libre pour lui
	 * ({@link #exitVerdict}) parmi celles du poste, puis celles de sa colonne (lue seulement si les premières sont refusées) ; à
	 * défaut, la plus proche du siège parmi les cases à {@value #EXIT_SEARCH_RADIUS} cases au plus sur chaque axe qui ont un bloc
	 * du vaisseau sous les pieds (tri stable par distance sur un parcours fixe : l'ordre est déterministe). Cette dernière
	 * recherche ne retient aucune place sans appui (à côté de la coque, au-dessus du vide) : rester assis est plus sûr que tomber.
	 * La colonne s'arrête à la première place libre mais coupée du poste, la recherche proche après {@value #EXIT_CUT_OFF_LIMIT}.
	 * {@code bodyOnly} : le corps du joueur dans le repère du vaisseau suffit, sans sa boîte monde ({@link CarrySweep#exitPlace}).
	 */
	private @Nullable Vec3 findFreeExit(ServerPlayer player, BlockPos seat, BlockState seatState, ControlSeat control,
		boolean bodyOnly) {
		List<BlockPos> tried = new ArrayList<>(control.exitCandidates(seat, seatState));
		Vec3 exit = firstFreeExit(player, seat, tried, EXIT_CUT_OFF_LIMIT, bodyOnly);
		if (exit != null) {
			return exit;
		}
		List<BlockPos> column = exitColumnPairs(seat, seatState, control);
		// Ce qui coupe une place de la colonne coupe aussi celles d'au-dessus.
		exit = firstFreeExit(player, seat, column, 1, bodyOnly);
		if (exit != null) {
			return exit;
		}
		tried.addAll(column);
		List<BlockPos> near = new ArrayList<>();
		for (int dx = -EXIT_SEARCH_RADIUS; dx <= EXIT_SEARCH_RADIUS; dx++) {
			for (int dy = -EXIT_SEARCH_RADIUS; dy <= EXIT_SEARCH_RADIUS; dy++) {
				for (int dz = -EXIT_SEARCH_RADIUS; dz <= EXIT_SEARCH_RADIUS; dz++) {
					BlockPos cell = seat.offset(dx, dy, dz);
					// Un bloc du vaisseau sous les pieds ; les places du poste et de sa colonne viennent d'être refusées.
					if (isOpenPair(cell) && !isOpenCell(cell.below()) && !tried.contains(cell)) {
						near.add(cell);
					}
				}
			}
		}
		near.sort(Comparator.comparingDouble(cell -> cell.distSqr(seat)));
		return firstFreeExit(player, seat, near, EXIT_CUT_OFF_LIMIT, bodyOnly);
	}

	/**
	 * Pieds locaux de la première des cases {@code cells} libre pour le joueur {@code player} ({@link #exitVerdict}), ou null.
	 * Le parcours s'arrête après {@code maxCutOffs} places libres mais coupées du poste {@code seat}.
	 */
	private @Nullable Vec3 firstFreeExit(ServerPlayer player, BlockPos seat, List<BlockPos> cells, int maxCutOffs, boolean bodyOnly) {
		int cutOffs = 0;
		for (BlockPos cell : cells) {
			CarrySweep.ExitVerdict verdict = exitVerdict(player, seat, cell, bodyOnly);
			if (verdict == CarrySweep.ExitVerdict.FREE) {
				return exitFeet(cell);
			}
			if (verdict == CarrySweep.ExitVerdict.CUT_OFF && ++cutOffs >= maxCutOffs) {
				return null;
			}
		}
		return null;
	}

	/**
	 * La place de sortie de la case {@code cell} pour le joueur {@code player}, assis au poste {@code seat}. Libre : sa boîte debout
	 * y est libre dans le vaisseau (vraie boîte, et non deux cases : une clôture de la case du dessous dépasse dans celle des
	 * pieds ; le prédicat de l'attache, {@code ServerShipAttachments#serverAttach}), libre dans le monde et hors des blocs des
	 * autres vaisseaux, et rien du monde ni d'un autre vaisseau ne la sépare du poste ({@link CarrySweep#exitPlace}, jugée depuis
	 * la place debout de la case du siège à la pose courante du vaisseau ; au-delà des cases voisines du siège si rien d'étranger
	 * ne recoupe cette place).
	 */
	private CarrySweep.ExitVerdict exitVerdict(ServerPlayer player, BlockPos seat, BlockPos cell, boolean bodyOnly) {
		if (!isOpenPair(cell)) {
			return CarrySweep.ExitVerdict.OCCUPIED;
		}
		Vec3 feet = exitFeet(cell);
		EntityDimensions standing = player.getDimensions(Pose.STANDING);
		if (!ShipLocalCollider.isFree(storage, AttachFrames.box(standing.width(), standing.height(), feet))) {
			return CarrySweep.ExitVerdict.OCCUPIED;
		}
		boolean adjacent = Math.abs(cell.getX() - seat.getX()) <= 1 && Math.abs(cell.getY() - seat.getY()) <= 1
			&& Math.abs(cell.getZ() - seat.getZ()) <= 1;
		return CarrySweep.exitPlace(player, this, exitFeet(seat), feet, adjacent, bodyOnly);
	}

	/** Pieds locaux d'une place de sortie dans la case {@code cell} : au milieu, {@link #EXIT_CLEARANCE} au-dessus de son bas. */
	private static Vec3 exitFeet(BlockPos cell) {
		return new Vec3(cell.getX() + 0.5, cell.getY() + EXIT_CLEARANCE, cell.getZ() + 0.5);
	}

	/** La case {@code local} et celle du dessus sont libres dans la grille : de quoi tenir debout. */
	private boolean isOpenPair(BlockPos local) {
		return isOpenCell(local) && isOpenCell(local.above());
	}

	private boolean isOpenCell(BlockPos local) {
		BlockState state = storage.getBlockState(local);
		return state.isAir() || state.getCollisionShape(EmptyBlockGetter.INSTANCE, local).isEmpty();
	}
}
