package com.spacecraft.remote.camera;

import com.spacecraft.content.block.logic.CameraBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.Crew;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.space.SpaceRules;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Balayage d'une caméra (REMOTE_CONTROL_DESIGN, D9, lot 6, étape 2) : un rayon tiré de l'œil de la caméra, dans l'axe de sa lentille,
 * sur la longueur payée par sa charge ({@link ScanCharge}). Il rapporte ce qu'il touche en premier ({@link ScanResult}) :
 * <ul>
 *   <li>un bloc du monde ({@link WorldClip}, Q2 : dans une dimension spatiale il traverse les zones non chargées ; ailleurs il s'y
 *       arrête et le résultat le dit) ;</li>
 *   <li>un bloc de vaisseau ({@code ShipManager#raycast}, sans les vaisseaux de la construction de la caméra du même équipage) ;</li>
 *   <li>une entité vivante (joueur ou créature, jamais un spectateur ni celui qui balaie), cherchée par tranches de
 *       {@value #ENTITY_SLICE} m jusqu'au plus proche obstacle.</li>
 * </ul>
 * Le plus proche l'emporte. Les grilles de la construction de la caméra du même équipage qu'elle (grilles du monde comprises) sont
 * traversées : sa propre grille toujours, un vaisseau ou une station d'un autre équipage auquel elle est amarrée arrête le rayon (revue
 * du lot 6, M-5).
 *
 * <p>Plafonds (R2) : un balayage par caméra et par tick, {@value #MAX_PER_TICK} par tick pour tout le serveur ; au-delà, refus sans
 * effet ({@link Outcome#act} faux, charge intacte). Les places du plafond sont partagées (revue du lot 8, I-1) : les automatismes
 * (programmes, minuteries, tout bloc qui agit, {@link #scanAutomated}) en prennent au plus {@value #MAX_AUTOMATED_PER_TICK} par tick sur
 * tout le serveur, et au plus {@value #MAX_AUTOMATED_PER_OWNER} par tick et par propriétaire (un seau commun pour les blocs sans
 * propriétaire) ; les autres places restent aux joueurs, qui peuvent aussi prendre celles que les automatismes laissent libres. Entre
 * propriétaires d'automatismes, un tourniquet ({@link ScanShare}, revue finale, M-1) : ceux qui ont été refusés faute de place au
 * tick précédent ont une place gardée au tick suivant, les premiers servis d'un tick ne prennent donc pas toute la part à chaque tick.
 * Un balayage qui touche la cible d'un verrou de la construction (celui de la caméra et ceux de ses commandes à distance) le prolonge
 * ({@link TargetLock#refreshed}) ; les commandes à distance de la construction sont relevées une fois par
 * {@value #CONTROLS_REFRESH_TICKS} ticks au plus ({@link #remoteControls}, revue du lot 6, M-6). Thread du serveur.
 */
public final class CameraScan {
	/** Balayages au plus par tick, tout le serveur. */
	public static final int MAX_PER_TICK = 8;
	/** Balayages des automatismes au plus par tick, tout le serveur : les autres places du plafond restent aux joueurs. */
	public static final int MAX_AUTOMATED_PER_TICK = 4;
	/** Balayages des automatismes d'un même propriétaire au plus par tick. */
	public static final int MAX_AUTOMATED_PER_OWNER = 2;
	/** Longueur des tranches de recherche des entités (m). */
	public static final double ENTITY_SLICE = 32.0;
	/** Marge (m) autour d'une tranche : boîtes d'entités tangentes au rayon. */
	private static final double SLICE_MARGIN = 0.05;
	/** Délai au-delà duquel la liste des commandes à distance d'une construction est refaite (ticks). */
	public static final int CONTROLS_REFRESH_TICKS = 100;

	/** Commandes à distance d'une construction relevées au tick {@code tick}, pour ses grilles membres et leurs nombres de blocs. */
	private record Controls(List<BlockGrid> members, int[] sizes, long tick, List<RemoteControlBlockEntity> controls) {
	}

	/**
	 * Par grille racine de la construction (identité) ; élagué à chaque liste refaite et à chaque tick du serveur (revue du lot 6B, M-e :
	 * une construction retirée ne garde pas ses grilles et ses commandes en mémoire), vidé à l'arrêt du serveur.
	 */
	private static final Map<BlockGrid, Controls> CONTROLS = new IdentityHashMap<>();
	/** Listes de commandes refaites (tests). */
	private static long controlRebuilds;

	/** Pourquoi un balayage est refusé (aucun effet). */
	public enum Refusal {
		/** Caméra éteinte, non fonctionnelle ou non alimentée. */
		OFF("off"),
		/** Plus de charge. */
		NO_CHARGE("no_charge"),
		/** Déjà un balayage de cette caméra ce tick. */
		CAMERA_BUSY("busy"),
		/** Plafond du serveur atteint ce tick. */
		SERVER_BUSY("busy"),
		/** Caméra hors de toute grille (retirée). */
		NO_GRID("off");

		private final String key;

		Refusal(String key) {
			this.key = key;
		}

		/** Clé du message de refus. */
		public String messageKey() {
			return "message.spacecraft.camera.scan." + key;
		}
	}

	/** Issue d'une demande : le résultat, ou le refus. */
	public record Outcome(@Nullable ScanResult result, @Nullable Refusal refusal) {
		/** Le balayage a eu lieu. */
		public boolean act() {
			return result != null;
		}
	}

	/**
	 * Places du plafond du serveur, par tick du serveur : partagées entre joueurs et automatismes, et entre propriétaires d'automatismes
	 * par un tourniquet (revue finale, M-1 : {@link ScanShare}).
	 */
	private static final ScanShare SHARE = new ScanShare(MAX_PER_TICK, MAX_AUTOMATED_PER_TICK, MAX_AUTOMATED_PER_OWNER);

	private CameraScan() {
	}

	public static void initialize() {
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			CONTROLS.clear();
			SHARE.clear();
		});
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			if (!CONTROLS.isEmpty()) {
				long now = server.overworld().getGameTime();
				CONTROLS.values().removeIf(old -> now < old.tick() || now - old.tick() >= CONTROLS_REFRESH_TICKS);
			}
		});
	}

	/**
	 * Balayage de la caméra {@code camera} sur {@code requested} m au plus (bornés par la charge et le plafond {@code cameras.max_scan_range}),
	 * demandé par un joueur {@code scanner} (null : un test ou une mesure, sans auteur) qui n'est jamais touché : toutes les places du
	 * plafond du serveur. Le résultat est noté sur la caméra.
	 */
	public static Outcome scan(CameraBlockEntity camera, double requested, @Nullable Entity scanner) {
		return scan(camera, requested, scanner, false, null);
	}

	/**
	 * Balayage demandé par un automatisme (programme, minuterie, capteur, contrôleur) qui agit pour le propriétaire {@code owner} (null :
	 * sans propriétaire) : au plus {@value #MAX_AUTOMATED_PER_TICK} places du plafond par tick pour tous les automatismes, et au plus
	 * {@value #MAX_AUTOMATED_PER_OWNER} par propriétaire ({@link Refusal#SERVER_BUSY} au-delà). Revue du lot 8, I-1.
	 */
	public static Outcome scanAutomated(CameraBlockEntity camera, double requested, @Nullable UUID owner) {
		return scan(camera, requested, null, true, owner);
	}

	private static Outcome scan(CameraBlockEntity camera, double requested, @Nullable Entity scanner, boolean automated, @Nullable UUID owner) {
		GridContext context = camera.gridContext();
		if (context == null || camera.isRemoved() || !(context.level() instanceof ServerLevel level)) {
			return new Outcome(null, Refusal.NO_GRID);
		}
		if (!camera.isEnabled() || !camera.isPowered() || !CameraBlock.isOperational(camera.getBlockState())) {
			return new Outcome(null, Refusal.OFF);
		}
		long gameTime = level.getGameTime();
		if (camera.lastScanTick() == gameTime) {
			return new Outcome(null, Refusal.CAMERA_BUSY);
		}
		// Œil et axe d'abord (revue du lot 8) : une caméra sans pose ne prend ni place du plafond ni charge.
		Vec3 eye = camera.eyeWorld();
		Vec3 forward = camera.forwardWorld();
		if (eye == null || forward == null) {
			return new Outcome(null, Refusal.NO_GRID);
		}
		double cap = CameraSettings.maxScanRange();
		if (camera.scanCharge() < 1.0 || !(requested >= 1.0)) {
			return new Outcome(null, Refusal.NO_CHARGE);
		}
		if (!takeServerSlot(level.getServer(), automated, owner)) {
			return new Outcome(null, Refusal.SERVER_BUSY);
		}
		double length = camera.charge().consume(Math.min(requested, cap), cap);
		camera.markScanned(gameTime);
		List<GridContext> members = ConstructResolver.contexts(context);
		ScanResult result = cast(level, members, context, camera, eye, forward, length, scanner, gameTime);
		camera.setLastScan(result);
		refreshLocks(level, members, camera, result, gameTime);
		return new Outcome(result, null);
	}

	/**
	 * Rayon seul, sans charge ni plafond ni effet : de {@code from}, direction {@code direction}, sur {@code length} m, dans le niveau
	 * {@code level}, en traversant la construction de {@code cameraContext} ; {@code camera} sert à l'équipage du résultat. Pour
	 * {@link #scan}, les tests et les mesures.
	 */
	public static ScanResult cast(ServerLevel level, GridContext cameraContext, @Nullable SEBlockEntity camera, Vec3 from, Vec3 direction,
		double length, @Nullable Entity scanner, long gameTime) {
		return cast(level, ConstructResolver.contexts(cameraContext), cameraContext, camera, from, direction, length, scanner, gameTime);
	}

	/** Comme {@link #cast(ServerLevel, GridContext, SEBlockEntity, Vec3, Vec3, double, Entity, long)}, construction déjà résolue. */
	public static ScanResult cast(ServerLevel level, List<GridContext> members, GridContext cameraContext, @Nullable SEBlockEntity camera,
		Vec3 from, Vec3 direction, double length, @Nullable Entity scanner, long gameTime) {
		Vec3 dir = direction.normalize();
		if (!(length > 0.0) || dir.lengthSqr() < 0.5) {
			return new ScanResult(ScanResult.Kind.NONE, 0.0, from, Optional.empty(), Vec3.ZERO, ScanResult.UNOWNED, gameTime, 0.0, false,
				Optional.empty());
		}
		Construction own = construction(level, members, cameraContext, camera);
		Vec3 to = from.add(dir.scale(length));
		WorldClip.Result world = WorldClip.clip(level, from, to, SpaceRules.isSpaceLike(level), own.ignoredBlocks());
		boolean unloaded = world.stop() == WorldClip.Stop.UNLOADED;
		double reach = world.stop() == WorldClip.Stop.CLEAR ? length : world.distance();
		Vec3 end = from.add(dir.scale(reach));

		ScanResult.Kind kind = world.stop() == WorldClip.Stop.BLOCK ? ScanResult.Kind.BLOCK : ScanResult.Kind.NONE;
		double best = reach;
		Vec3 point = end;
		UUID target = null;
		Vec3 velocity = Vec3.ZERO;
		int relation = ScanResult.UNOWNED;

		Optional<ShipRaycast.Hit> shipHit = reach > 0.0 ? ShipManager.get(level).raycast(from, end, own.ships()::contains) : Optional.empty();
		if (shipHit.isPresent() && shipHit.get().distance() <= best) {
			ShipRaycast.Hit hit = shipHit.get();
			ShipEntity ship = hit.ship();
			kind = ScanResult.Kind.SHIP;
			best = hit.distance();
			point = hit.location();
			target = ship.getUUID();
			Vector3dc v = ship.getVelocity();
			velocity = new Vec3(v.x(), v.y(), v.z());
			relation = relation(level, cameraContext, camera, ship.owner(), ship.ownerName());
		}

		EntityHit living = nearestLiving(level, from, dir, best, scanner, own.ships(),
			player -> !player.isInvisible() || relation(level, cameraContext, camera, player.getUUID(), player.getScoreboardName()) == ScanResult.CREW);
		if (living != null && living.distance < best) {
			LivingEntity entity = living.entity;
			boolean player = entity instanceof Player;
			kind = player ? ScanResult.Kind.PLAYER : ScanResult.Kind.CREATURE;
			best = living.distance;
			point = living.point;
			target = entity.getUUID();
			velocity = entity.getDeltaMovement().scale(20.0);
			relation = player ? relation(level, cameraContext, camera, entity.getUUID(), entity.getScoreboardName()) : ScanResult.UNOWNED;
		}
		if (kind == ScanResult.Kind.NONE) {
			best = reach;
		}
		return new ScanResult(kind, best, point, Optional.ofNullable(target), velocity, relation, gameTime, length,
			unloaded && kind == ScanResult.Kind.NONE, Optional.ofNullable(world.pos()));
	}

	/** Vaisseaux et grilles du monde de la construction d'une caméra (traversés par son rayon). */
	private record Construction(Set<ShipEntity> ships, List<StaticGrid> worldGrids) {
		@Nullable Predicate<BlockPos> ignoredBlocks() {
			if (worldGrids.isEmpty()) {
				return null;
			}
			return pos -> {
				for (StaticGrid grid : worldGrids) {
					if (grid.contains(pos)) {
						return true;
					}
				}
				return false;
			};
		}
	}

	/**
	 * Grilles traversées par le rayon (revue du lot 6, M-5) : celle de la caméra, et les autres grilles de sa construction du même
	 * équipage que le propriétaire de la caméra ({@link GridOwners}) : un vaisseau de son équipage (ou sans propriétaire comme elle),
	 * une grille du monde dont chaque bloc à poseur est de son équipage.
	 */
	private static Construction construction(ServerLevel level, List<GridContext> members, GridContext cameraContext,
		@Nullable SEBlockEntity camera) {
		Set<ShipEntity> ships = Collections.newSetFromMap(new IdentityHashMap<>());
		List<StaticGrid> worldGrids = new ArrayList<>(1);
		CrewCheck crew = null;
		for (GridContext member : members) {
			boolean own = member.grid() == cameraContext.grid();
			if (!own && crew == null) {
				crew = new CrewCheck(level, GridOwners.ownerOf(cameraContext, camera), GridOwners.ownerNameOf(cameraContext, camera));
			}
			if (member.ship().orElse(null) instanceof ShipEntity ship) {
				if (own || crew.matches(ship.owner(), ship.ownerName())) {
					ships.add(ship);
				}
			} else if (member.grid() instanceof StaticGrid grid && (own || crew.ownsWorldGrid(grid))) {
				worldGrids.add(grid);
			}
		}
		return new Construction(ships, worldGrids);
	}

	/** Même équipage que le propriétaire de la caméra, réponses gardées par propriétaire pour un balayage. */
	private static final class CrewCheck {
		private final ServerLevel level;
		private final @Nullable UUID mine;
		private final @Nullable String mineName;
		private final Map<UUID, Boolean> known = new HashMap<>();

		CrewCheck(ServerLevel level, @Nullable UUID mine, @Nullable String mineName) {
			this.level = level;
			this.mine = mine;
			this.mineName = mineName;
		}

		/** Propriétaire {@code owner} (null : sans) du même équipage, ou sans propriétaire comme la caméra. */
		boolean matches(@Nullable UUID owner, @Nullable String ownerName) {
			if (owner == null || mine == null) {
				return owner == mine;
			}
			return known.computeIfAbsent(owner, id -> Crew.sameCrew(level, mine, mineName, id, ownerName));
		}

		/** Chaque poseur des blocs de la grille du monde est-il du même équipage (sans poseur du tout : caméra sans propriétaire) ? */
		boolean ownsWorldGrid(StaticGrid grid) {
			boolean placed = false;
			for (SEBlockEntity blockEntity : grid.blockEntities()) {
				UUID placer = blockEntity.placer();
				if (placer == null) {
					continue;
				}
				placed = true;
				if (!matches(placer, blockEntity.placerName())) {
					return false;
				}
			}
			return placed || mine == null;
		}
	}

	private record EntityHit(LivingEntity entity, double distance, Vec3 point) {
	}

	/**
	 * Entité vivante la plus proche sur le rayon, jusqu'à {@code limit} m : tranches de {@value #ENTITY_SLICE} m dans l'ordre, arrêt à
	 * la première qui en touche une (une boîte coupée plus tôt l'aurait été dans une tranche précédente). Les passagers des vaisseaux
	 * de la construction comptent (un intrus à bord se voit). Un joueur que {@code visible} refuse (invisible, hors de l'équipage de la
	 * caméra) est traversé : ni message, ni résultat pour un programme.
	 */
	private static @Nullable EntityHit nearestLiving(ServerLevel level, Vec3 from, Vec3 dir, double limit, @Nullable Entity scanner,
		Set<ShipEntity> ownShips, Predicate<Player> visible) {
		Vec3 to = from.add(dir.scale(limit));
		Predicate<Entity> candidate = entity -> entity instanceof LivingEntity living && living.isAlive() && !living.isSpectator()
			&& entity != scanner && (!(entity instanceof Player player) || visible.test(player));
		EntityHit best = null;
		for (double start = 0.0; start < limit; start += ENTITY_SLICE) {
			double stop = Math.min(limit, start + ENTITY_SLICE);
			Vec3 a = from.add(dir.scale(start));
			Vec3 b = from.add(dir.scale(stop));
			AABB slice = new AABB(a, b).inflate(SLICE_MARGIN);
			for (Entity entity : level.getEntities((Entity) null, slice, candidate)) {
				Optional<Vec3> clip = entity.getBoundingBox().clip(from, to);
				if (clip.isEmpty() && !entity.getBoundingBox().contains(from)) {
					continue;
				}
				Vec3 at = clip.orElse(from);
				double distance = at.distanceTo(from);
				if (best == null || distance < best.distance) {
					best = new EntityHit((LivingEntity) entity, distance, at);
				}
			}
			// Une boîte vue dans cette tranche peut n'être coupée qu'au-delà (revue du lot 6, M-4) : la suivante peut avoir plus proche.
			if (best != null && best.distance <= stop) {
				return best;
			}
		}
		return best;
	}

	/** Relation de la cible de propriétaire {@code owner} avec le propriétaire de la caméra. */
	private static int relation(ServerLevel level, GridContext cameraContext, @Nullable SEBlockEntity camera, @Nullable UUID owner,
		@Nullable String ownerName) {
		if (owner == null) {
			return ScanResult.UNOWNED;
		}
		UUID mine = GridOwners.ownerOf(cameraContext, camera);
		String mineName = GridOwners.ownerNameOf(cameraContext, camera);
		return Crew.sameCrew(level, mine, mineName, owner, ownerName) ? ScanResult.CREW : ScanResult.OTHER;
	}

	/**
	 * Prolonge les verrous de la construction {@code members} (caméra et commandes à distance) dont le balayage {@code result} a touché
	 * la cible (public pour les mesures).
	 */
	public static void refreshLocks(ServerLevel level, List<GridContext> members, CameraBlockEntity camera, ScanResult result, long gameTime) {
		TargetLock seen = seenTarget(level, result, gameTime);
		if (seen == null) {
			return;
		}
		TargetLock own = camera.rawLock();
		if (own != null && own.sameTarget(seen)) {
			camera.setLock(own.refreshed(gameTime, seen.point()));
		}
		for (RemoteControlBlockEntity remote : remoteControls(members, gameTime)) {
			TargetLock lock = remote.rawTargetLock();
			if (lock != null && !remote.isRemoved() && lock.sameTarget(seen)) {
				remote.setTargetLock(lock.refreshed(gameTime, seen.point()));
			}
		}
	}

	/**
	 * Commandes à distance de la construction {@code members} (la racine en premier ; revue du lot 6, M-6) : gardées et refaites au plus
	 * tôt après {@value #CONTROLS_REFRESH_TICKS} ticks, ou dès que l'ensemble des grilles membres, le nombre de blocs d'une grille ou une
	 * commande de la liste change (posée ou retirée). Une commande posée au même tick qu'une autre est retirée compte au plus
	 * {@value #CONTROLS_REFRESH_TICKS} ticks plus tard. Les GS du lot 8 balaient jusqu'à {@value #MAX_PER_TICK} fois par tick : sans
	 * cela, chaque balayage relirait toutes les block entities de la construction.
	 */
	public static List<RemoteControlBlockEntity> remoteControls(List<GridContext> members, long now) {
		BlockGrid root = members.getFirst().grid();
		Controls cached = CONTROLS.get(root);
		if (cached != null && now >= cached.tick() && now - cached.tick() < CONTROLS_REFRESH_TICKS && unchanged(cached, members)) {
			return cached.controls();
		}
		List<BlockGrid> grids = new ArrayList<>(members.size());
		int[] sizes = new int[members.size()];
		List<RemoteControlBlockEntity> controls = new ArrayList<>();
		for (int i = 0; i < members.size(); i++) {
			BlockGrid grid = members.get(i).grid();
			grids.add(grid);
			sizes[i] = grid.blockEntities().size();
			for (SEBlockEntity blockEntity : grid.blockEntities()) {
				if (blockEntity instanceof RemoteControlBlockEntity remote && !remote.isRemoved()) {
					controls.add(remote);
				}
			}
		}
		CONTROLS.values().removeIf(old -> now < old.tick() || now - old.tick() >= CONTROLS_REFRESH_TICKS);
		Controls fresh = new Controls(grids, sizes, now, List.copyOf(controls));
		CONTROLS.put(root, fresh);
		controlRebuilds++;
		return fresh.controls();
	}

	/** Mêmes grilles membres (identités, ordre), mêmes nombres de blocs, aucune commande retirée. */
	private static boolean unchanged(Controls cached, List<GridContext> members) {
		if (cached.members().size() != members.size()) {
			return false;
		}
		for (int i = 0; i < members.size(); i++) {
			BlockGrid grid = members.get(i).grid();
			if (cached.members().get(i) != grid || cached.sizes()[i] != grid.blockEntities().size()) {
				return false;
			}
		}
		for (RemoteControlBlockEntity remote : cached.controls()) {
			if (remote.isRemoved()) {
				return false;
			}
		}
		return true;
	}

	/** Listes de commandes à distance refaites depuis le démarrage (tests). */
	public static long controlRebuilds() {
		return controlRebuilds;
	}

	/** Verrou que donnerait ce résultat (vaisseau ou point fixe), ou null (rien, entité). */
	public static @Nullable TargetLock seenTarget(ServerLevel level, ScanResult result, long gameTime) {
		return switch (result.kind()) {
			case SHIP -> result.target()
				.map(uuid -> level.getEntity(uuid) instanceof ShipEntity ship ? ship : null)
				.map(ship -> TargetLock.ship(ship.getUUID(), ship.getWorldBounds().getCenter(), level.dimension(), gameTime))
				.orElse(null);
			// Point fixe : le point d'impact (sur la face touchée) et le bloc touché ; un balayage du même bloc tombe dans la tolérance du
			// verrou.
			case BLOCK -> TargetLock.point(result.point(), result.block().orElse(null), level.dimension(), gameTime);
			default -> null;
		};
	}

	/**
	 * Réserve un des {@value #MAX_PER_TICK} balayages du tick du serveur ; pour un automatisme ({@code automated}), dans sa part (tous
	 * les automatismes, puis son propriétaire {@code owner}), hors des places gardées aux propriétaires refusés au tick précédent
	 * ({@link ScanShare}, revue finale, M-1). Faux si le plafond, ou la part, est atteint.
	 */
	private static boolean takeServerSlot(@Nullable MinecraftServer server, boolean automated, @Nullable UUID owner) {
		return SHARE.take(tick(server), automated, owner);
	}

	private static long tick(@Nullable MinecraftServer server) {
		return server == null ? 0L : server.getTickCount();
	}

	/**
	 * Un automatisme du propriétaire {@code owner} serait-il refusé ce tick (refus du moment d'{@code act}) ? Refusé faute de place
	 * commune, le propriétaire entre dans le tourniquet ({@link ScanShare#refusesAutomated}, revue finale, M-1).
	 */
	public static boolean automatedRefused(@Nullable MinecraftServer server, @Nullable UUID owner) {
		return SHARE.refusesAutomated(tick(server), owner);
	}

	/** Balayages encore permis ce tick à un joueur (toutes les places libres du plafond). */
	public static int serverSlotsLeft(@Nullable MinecraftServer server) {
		return SHARE.slotsLeft(tick(server));
	}

	/**
	 * Balayages encore permis ce tick à un automatisme du propriétaire {@code owner} (null : sans propriétaire) : le plus petit des
	 * places libres du plafond, de la part des automatismes (moins les places gardées aux autres propriétaires prioritaires du
	 * tourniquet) et de celle du propriétaire.
	 */
	public static int automatedSlotsLeft(@Nullable MinecraftServer server, @Nullable UUID owner) {
		return SHARE.automatedSlotsLeft(tick(server), owner);
	}
}
