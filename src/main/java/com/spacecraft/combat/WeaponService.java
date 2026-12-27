package com.spacecraft.combat;

import com.spacecraft.command.WeaponCommands;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.network.payload.TurretStatePayload;
import com.spacecraft.network.payload.WeaponFirePayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.SESound;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Service des armes (P9_DESIGN §8, lot 4), par niveau, sur le thread du serveur.
 * <ul>
 *   <li><b>Armes armées</b> : une arme qui veut tirer (gâchette réaffirmée, tir continu, coup demandé, tourelle en marche) s'inscrit
 *       ({@link #arm}) ; elle en sort quand elle n'en veut plus. Aucune arme au repos n'est parcourue.</li>
 *   <li><b>Fin de tick du niveau</b> (phase par défaut de {@code END_LEVEL_TICK}, après la physique des vaisseaux :
 *       {@code spacecraft:ship_physics} passe avant), dans cet ordre : pas des balles existantes ({@link BulletSystem}),
 *       pas et impacts des missiles en vol ({@link MissileEntity#serverStep}, {@link MissileEntity#collide} ; tous, dans un chunk
 *       simulé par vanilla ou seulement chargé), tirs et visée des armes armées avec la pose finale de leur grille, puis envoi
 *       des tirs ({@link WeaponFirePayload}) et des orientations de tourelles ({@link TurretStatePayload}). Les balles et les
 *       missiles tirés à ce tick ne bougent qu'au suivant (leur premier pas se fait contre les poses de ce tick et du
 *       suivant).</li>
 *   <li><b>Réglage serveur</b> : {@link WeaponSettings#active} est relu à chaque tick ; inactives, les armes ne tirent pas
 *       (état « désactivées », message au pilote qui presse la gâchette), balles et missiles en vol disparaissent.</li>
 *   <li><b>Plafonds</b> : {@link WeaponSettings#maxBullets} balles et {@link WeaponSettings#maxMissiles} missiles par niveau ; un
 *       tir au-delà est refusé sans consommer de munition.</li>
 * </ul>
 * Pas de recul sur le vaisseau tireur : la prédiction du pilote (P8, lot E) n'est jamais contredite par un tir.
 */
public final class WeaponService {
	/** Multijoueur (audit 5.B2) : un propriétaire qui a voulu tirer reste concurrent pour le partage du plafond pendant ce délai. */
	public static final long OWNER_ACTIVE_TICKS = 40L;
	/** Message « armes désactivées » au plus toutes les 40 ticks par joueur. */
	private static final int NOTICE_TICKS = 40;

	private static final Map<ServerLevel, LevelState> LEVELS = new IdentityHashMap<>();
	private static final Map<UUID, Long> NOTICES = new HashMap<>();

	/** État d'un niveau. */
	static final class LevelState {
		final Set<AbstractWeaponBlockEntity> armed = new LinkedHashSet<>();
		final BulletSystem bullets = new BulletSystem();
		/** Missiles en vol, inscrits au lancement ({@link MissileEntity#launch}), retirés quand ils disparaissent. */
		final Set<MissileEntity> missiles = new LinkedHashSet<>();
		final List<PendingShot> shots = new ArrayList<>();
		final List<PendingTurret> turrets = new ArrayList<>();
		final ShotSounds shotSounds = new ShotSounds();
		/** Missiles en vol (suivis au dernier tick), pour le plafond. */
		int missileCount;
		/** Multijoueur (audit 5.B2) : dernier tick où chaque propriétaire a voulu tirer, propriétaires concurrents de ce tick. */
		final Map<UUID, Long> requests = new HashMap<>();
		final Set<UUID> activeOwners = new HashSet<>();
		long activeTick = Long.MIN_VALUE;
		/** Durée du dernier passage de fin de tick (ns, mesures), dont celle des tourelles. */
		long lastTickNanos;
		long lastTurretNanos;
	}

	private record PendingShot(WeaponFirePayload.Shot shot, Vec3 world) {
	}

	private record PendingTurret(TurretStatePayload.Entry entry, @Nullable ShipEntity ship, Vec3 world) {
	}

	private WeaponService() {
	}

	public static void initialize() {
		ServerTickEvents.END_LEVEL_TICK.register(WeaponService::endLevelTick);
		// Flammes des propulseurs (THRUSTER_DAMAGE_DESIGN §3.8, règle de jeu spacecraft:thruster_damage) : après les armes et avant les
		// explosions et les destructions qu'elles déclenchent, pour que tout parte dans le même tick.
		ThrusterFlames.initialize();
		// Après les armes, dans la même fin de tick : explosions des blocs volatils détruits, puis destructions et retombée des
		// dégâts des blocs vanilla (règle de jeu spacecraft:weapon_block_damage enregistrée ici, au démarrage du mod).
		WeaponBlasts.initialize();
		// Explosions différées des réservoirs et des réacteurs (docs/REACTOR_EXPLOSION_DESIGN.md) : juste après les armes, pour faire
		// dans le même tick les détonations remises par les chocs (GridDamage, inscrit avant), les flammes et les armes.
		BlastJobs.initialize();
		// D1 (audit du 2026-12-05) : règle spacecraft:claims_protect_terrain, fausse par défaut, enregistrée au démarrage du mod.
		TerrainClaims.initialize();
		VanillaBlockDamage.initialize();
		ServerLevelEvents.UNLOAD.register((server, level) -> LEVELS.remove(level));
		// Revue finale : la date du dernier message d'un joueur ne survit pas à sa déconnexion.
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> NOTICES.remove(handler.player.getUUID()));
		ServerLifecycleEvents.SERVER_STARTED.register(WeaponSettingsData::load);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			LEVELS.clear();
			NOTICES.clear();
			WeaponSettings.apply(WeaponSettings.Rules.DEFAULTS);
		});
		registerActions();
		WeaponCommands.initialize();
	}

	/** Actions et propriétés (P9_DESIGN §6.1) des armes fixes et des tourelles. */
	private static void registerActions() {
		BlockActions.register(ModBlockEntities.WEAPON, List.of(
			ActionDef.of("shoot_toggle", ArgType.NONE, call -> weapon(call.block()).setContinuous(!weapon(call.block()).isContinuous())),
			ActionDef.of("shoot_on", ArgType.NONE, call -> weapon(call.block()).setContinuous(true)),
			ActionDef.of("shoot_off", ArgType.NONE, call -> weapon(call.block()).setContinuous(false)),
			ActionDef.of("shoot_once", ArgType.NONE, call -> weapon(call.block()).shootOnce())));
		// status : rang de WeaponStatus (0 à l'arrêt, 1 prête, 2 tir, 3 sans munitions, 4 désactivées sur ce serveur, 5 sans
		// énergie, 6 en veille, 7 sur une cible, 8 tir masqué ; valeurs ajoutées en fin), comme le status des outils de vaisseau
		// (fusion des lots 4 et 6) : un programme distingue « sans munitions » de « désactivées ».
		PropertyRegistry.register(ModBlockEntities.WEAPON, List.of(
			PropertyDef.number("ammo", be -> be instanceof AbstractWeaponBlockEntity weapon ? weapon.availableRounds() : 0.0),
			PropertyDef.bool("firing", be -> be instanceof WeaponBlockEntity weapon && weapon.isFiring()),
			PropertyDef.number("status", WeaponService::statusRank)));
		PropertyRegistry.register(ModBlockEntities.TURRET, List.of(
			PropertyDef.number("ammo", be -> be instanceof AbstractWeaponBlockEntity weapon ? weapon.availableRounds() : 0.0),
			PropertyDef.bool("has_target", be -> be instanceof TurretBlockEntity turret && turret.hasTarget()),
			PropertyDef.number("status", WeaponService::statusRank)));
	}

	private static double statusRank(SEBlockEntity blockEntity) {
		return blockEntity instanceof AbstractWeaponBlockEntity weapon ? weapon.shownStatus().ordinal() : 0.0;
	}

	private static WeaponBlockEntity weapon(SEBlockEntity blockEntity) {
		if (blockEntity instanceof WeaponBlockEntity weapon) {
			return weapon;
		}
		throw new IllegalStateException("action d'arme sur " + blockEntity.getType());
	}

	private static LevelState state(ServerLevel level) {
		return LEVELS.computeIfAbsent(level, key -> new LevelState());
	}

	// --- Inscriptions ---------------------------------------------------------------------------------------------------

	/** L'arme veut tirer (ou viser) : suivie en fin de tick jusqu'à ce qu'elle n'en veuille plus. */
	public static void arm(AbstractWeaponBlockEntity weapon) {
		if (weapon.getLevel() instanceof ServerLevel level && !weapon.isRemoved()) {
			state(level).armed.add(weapon);
		}
	}

	/**
	 * Missile lancé : son pas et ses impacts sont faits en fin de tick, jusqu'à ce qu'il disparaisse (simulé par vanilla ou non :
	 * il ne se fige jamais dans un chunk chargé hors de la distance de simulation).
	 */
	static void trackMissile(ServerLevel level, MissileEntity missile) {
		state(level).missiles.add(missile);
	}

	/**
	 * Place pour un projectile de plus, tiré par une arme du propriétaire de {@code shooter} (lu seulement en multijoueur) ?
	 * <ul>
	 *   <li>Solo : plafond du niveau seul ({@link #hasCapacity(ServerLevel, WeaponKind)}), comme avant.</li>
	 *   <li>Multijoueur ({@link GridAgent#ownerRequired}, audit de sécurité du 2026-12-05, 5.B2) : en plus, chaque propriétaire
	 *       concurrent (projectiles en vol, ou tir voulu depuis {@link #OWNER_ACTIVE_TICKS} ticks) a droit à une part égale du
	 *       plafond ({@link #ownerShare}) : un joueur ne peut plus remplir à lui seul le plafond du niveau et priver les autres de
	 *       tir. Seul à tirer, il a tout le plafond.</li>
	 * </ul>
	 */
	public static boolean hasCapacity(ServerLevel level, WeaponKind kind, Supplier<Shooter> shooter) {
		if (!GridAgent.ownerRequired(level.getServer())) {
			return hasCapacity(level, kind);
		}
		LevelState state = state(level);
		UUID owner = BulletSystem.ownerKey(shooter.get());
		long now = level.getGameTime();
		if (state.activeTick != now) {
			state.activeTick = now;
			state.activeOwners.clear();
			state.activeOwners.addAll(state.bullets.owners());
			for (MissileEntity missile : state.missiles) {
				state.activeOwners.add(BulletSystem.ownerKey(missile.shooter()));
			}
			state.requests.values().removeIf(tick -> now - tick > OWNER_ACTIVE_TICKS || now < tick);
			state.activeOwners.addAll(state.requests.keySet());
		}
		// Noté même refusé : un propriétaire privé de tir par le plafond plein devient concurrent, et la part des autres diminue.
		state.requests.put(owner, now);
		state.activeOwners.add(owner);
		if (!hasCapacity(level, kind)) {
			return false;
		}
		int cap = Math.max(0, kind.firesMissiles() ? WeaponSettings.maxMissiles : WeaponSettings.maxBullets);
		int used = kind.firesMissiles() ? missilesOf(state, owner) : state.bullets.countOf(owner);
		return used < ownerShare(cap, state.activeOwners.size());
	}

	/** Part du plafond {@code cap} de chacun de {@code owners} propriétaires concurrents : arrondie vers le haut, au moins 1. */
	public static int ownerShare(int cap, int owners) {
		if (cap <= 0) {
			return 0;
		}
		int count = Math.max(1, owners);
		return Math.max(1, (cap + count - 1) / count);
	}

	private static int missilesOf(LevelState state, UUID owner) {
		int count = 0;
		for (MissileEntity missile : state.missiles) {
			if (owner.equals(BulletSystem.ownerKey(missile.shooter()))) {
				count++;
			}
		}
		return count;
	}

	/** Place pour un projectile de plus dans ce niveau (plafond du niveau seul) ? */
	public static boolean hasCapacity(ServerLevel level, WeaponKind kind) {
		LevelState state = LEVELS.get(level);
		if (state == null) {
			return true;
		}
		return kind.firesMissiles() ? state.missileCount + countLaunchedThisTick(state) < Math.max(0, WeaponSettings.maxMissiles)
			: state.bullets.hasCapacity();
	}

	private static int countLaunchedThisTick(LevelState state) {
		int count = 0;
		for (PendingShot shot : state.shots) {
			if (shot.shot().kind() == WeaponFirePayload.MISSILE) {
				count++;
			}
		}
		return count;
	}

	/** Balles du niveau (tests, mesures). */
	public static BulletSystem bullets(ServerLevel level) {
		return state(level).bullets;
	}

	/** Armes suivies dans ce niveau (tests). */
	public static int armedCount(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0 : state.armed.size();
	}

	/** Durée du dernier passage de fin de tick dans ce niveau (ns : balles, missiles, tirs et tourelles ; mesures). */
	public static long lastTickNanos(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0L : state.lastTickNanos;
	}

	/** Durée cumulée du combat des tourelles au dernier passage de fin de tick dans ce niveau (ns ; mesures). */
	public static long lastTurretNanos(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0L : state.lastTurretNanos;
	}

	/** Un message « armes désactivées » a-t-il été envoyé à ce joueur (tests) ? */
	public static boolean noticed(UUID player) {
		return NOTICES.containsKey(player);
	}

	/** Le pilote presse la gâchette d'une arme inactive sur ce serveur : message, au plus toutes les 2 s. */
	static void notifyDisabled(ServerPlayer player) {
		long now = player.level().getGameTime();
		Long last = NOTICES.get(player.getUUID());
		if (last == null || now - last >= NOTICE_TICKS || now < last) {
			NOTICES.put(player.getUUID(), now);
			player.sendOverlayMessage(Component.translatable("message.spacecraft.weapons.disabled"));
		}
	}

	// --- Tir -----------------------------------------------------------------------------------------------------------

	/**
	 * Projectile depuis la bouche {@code muzzle} (grille) dans la direction {@code dir} (grille) de l'arme {@code weapon} :
	 * position et direction monde par la pose courante (finale), vitesse de la bouche ajoutée, dispersion par l'aléatoire du
	 * niveau ; une balle ou un missile parcourt au plus la portée de l'arme ({@link AbstractWeaponBlockEntity#shotRange} : celle
	 * d'une tourelle est réglée). La munition est déjà consommée par l'appelant.
	 */
	static void fire(ServerLevel level, GridContext context, AbstractWeaponBlockEntity weapon, Vec3 muzzle, Vec3 dir, Shooter shooter) {
		fire(level, context, weapon, muzzle, muzzle, dir, shooter, null);
	}

	/**
	 * Comme {@link #fire(ServerLevel, GridContext, AbstractWeaponBlockEntity, Vec3, Vec3, Shooter)} ; le projectile part de
	 * {@code start} (grille), devant la bouche {@code muzzle} quand celle-ci est dans l'empreinte de l'arme : flamme, fumée, traceur et
	 * son restent à la bouche. Un missile suit la cible {@code guidance} (tourelle lance-missiles, null : non guidé). Rend le missile
	 * lancé, ou null (balle, ou missile refusé par le niveau).
	 */
	static @Nullable MissileEntity fire(ServerLevel level, GridContext context, AbstractWeaponBlockEntity weapon, Vec3 start, Vec3 muzzle, Vec3 dir,
		Shooter shooter, TurretTargeting.@Nullable Target guidance) {
		var definition = weapon.definition();
		double range = weapon.shotRange();
		Vec3 worldStart = context.toWorld(start);
		Vec3 worldMuzzle = context.toWorld(muzzle);
		Vec3 worldDir = context.toWorldDir(dir).normalize();
		Vec3 inherited = WeaponGeometry.pointVelocity(context, start);
		Vec3 aimed = Spread.disperse(worldDir, Math.toRadians(definition.spreadDeg()), level.getRandom());
		Vec3 velocity = inherited.add(aimed.scale(definition.muzzleSpeed()));
		LevelState state = state(level);
		boolean missile = weapon.kind().firesMissiles();
		MissileEntity launched = null;
		if (missile) {
			launched = MissileEntity.launch(level, worldStart, velocity, definition, shooter, range, guidance);
			if (launched == null) {
				return null;
			}
			SESound.MISSILE_LAUNCH.play(level, null, worldMuzzle, SoundSource.BLOCKS);
		} else {
			if (!state.bullets.add(worldStart, velocity, definition, shooter, range)) {
				return null;
			}
			if (weapon.takeShotSound(level.getGameTime()) && state.shotSounds.admit(level.getGameTime(), worldMuzzle)) {
				// Le fichier porte deux coups. SESound.GATLING_FAR (128 blocs) reste sans appel.
				SESound.GATLING.play(level, null, worldMuzzle, SoundSource.BLOCKS);
			}
		}
		int shipId = context.ship().orElse(null) instanceof ShipEntity ship ? ship.getId() : WeaponFirePayload.WORLD;
		Vec3 origin = shipId == WeaponFirePayload.WORLD ? worldMuzzle : muzzle;
		state.shots.add(new PendingShot(new WeaponFirePayload.Shot(shipId, origin.x, origin.y, origin.z, (float) velocity.x, (float) velocity.y,
			(float) velocity.z, (float) range, missile ? WeaponFirePayload.MISSILE : WeaponFirePayload.BULLET), worldMuzzle));
		return launched;
	}

	/** Orientation de la tête d'une tourelle à envoyer aux clients en fin de tick. */
	static void queueTurretState(ServerLevel level, GridContext context, TurretBlockEntity turret, boolean firing) {
		ShipEntity ship = context.ship().orElse(null) instanceof ShipEntity found ? found : null;
		TurretAim.Angles angles = turret.angles();
		TurretStatePayload.Entry entry = new TurretStatePayload.Entry(ship != null ? ship.getId() : TurretStatePayload.WORLD, turret.gridPos(),
			(float) angles.yaw(), (float) angles.pitch(), firing ? TurretStatePayload.FIRING : 0);
		state(level).turrets.add(new PendingTurret(entry, ship, context.toWorld(Vec3.atCenterOf(turret.gridPos()))));
	}

	// --- Fin de tick ------------------------------------------------------------------------------------------------------

	static void endLevelTick(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		if (state == null) {
			return;
		}
		long start = System.nanoTime();
		long tick = level.getGameTime();
		boolean active = WeaponSettings.active(level.getServer());
		if (active) {
			state.bullets.step(level, tick);
		} else {
			state.bullets.clear();
		}
		if (!state.missiles.isEmpty()) {
			List<BulletSystem.ShipSweep> ships = BulletSystem.shipSweeps(level, tick);
			int alive = 0;
			for (MissileEntity missile : List.copyOf(state.missiles)) {
				if (!active) {
					missile.discard();
				}
				// Pas du tick (guidage, mouvement), puis impacts du segment parcouru, après la physique des vaisseaux.
				boolean flying = active && missile.level() == level && missile.serverStep(level) && !missile.collide(level, ships);
				if (flying) {
					alive++;
				} else {
					state.missiles.remove(missile);
				}
			}
			state.missileCount = alive;
		} else {
			state.missileCount = 0;
		}
		state.lastTurretNanos = 0L;
		if (!state.armed.isEmpty()) {
			for (AbstractWeaponBlockEntity weapon : List.copyOf(state.armed)) {
				GridContext context = weapon.isRemoved() || weapon.getLevel() != level ? null : weapon.gridContext();
				long turretStart = System.nanoTime();
				boolean keep = context != null && switch (weapon) {
					case WeaponBlockEntity fixed -> fixed.fireTick(level, context, active);
					case TurretBlockEntity turret -> turret.combatTick(level, context, active);
					default -> false;
				};
				if (weapon instanceof TurretBlockEntity) {
					state.lastTurretNanos += System.nanoTime() - turretStart;
				}
				if (!keep) {
					state.armed.remove(weapon);
				}
			}
		}
		flushShots(level, state);
		flushTurrets(level, state);
		state.lastTickNanos = System.nanoTime() - start;
	}

	/**
	 * Le joueur reçoit-il un tir parti de {@code world} : à portée de diffusion ({@code fire_broadcast_range}) de son corps ou de l'œil
	 * de sa vue déportée (revue du lot 3, I-B) ? Même règle que l'envoi de fin de tick.
	 */
	public static boolean receivesShot(ServerPlayer player, Vec3 world) {
		double range2 = WeaponSettings.fireBroadcastRange * WeaponSettings.fireBroadcastRange;
		return RemoteView.nearestDistanceSqr(world, player.position(), RemoteView.viewEyeOrNull(player)) <= range2;
	}

	private static void flushShots(ServerLevel level, LevelState state) {
		if (state.shots.isEmpty()) {
			return;
		}
		double range2 = WeaponSettings.fireBroadcastRange * WeaponSettings.fireBroadcastRange;
		int max = Math.clamp(WeaponSettings.fireBroadcastMax, 1, WeaponFirePayload.MAX_SHOTS);
		for (ServerPlayer player : level.players()) {
			if (!ServerPlayNetworking.canSend(player, WeaponFirePayload.TYPE)) {
				continue;
			}
			// Vue déportée (revue du lot 3, I-B) : le pilote d'un drone voit les tirs autour du drone, et toujours ceux autour du corps.
			Vec3 body = player.position();
			Vec3 eye = RemoteView.viewEyeOrNull(player);
			List<WeaponFirePayload.Shot> near = new ArrayList<>();
			for (PendingShot pending : state.shots) {
				if (RemoteView.nearestDistanceSqr(pending.world(), body, eye) <= range2) {
					near.add(pending.shot());
					if (near.size() >= max) {
						break;
					}
				}
			}
			if (!near.isEmpty()) {
				ServerPlayNetworking.send(player, new WeaponFirePayload(near));
			}
		}
		state.shots.clear();
	}

	private static void flushTurrets(ServerLevel level, LevelState state) {
		if (state.turrets.isEmpty()) {
			return;
		}
		Map<ServerPlayer, List<TurretStatePayload.Entry>> byPlayer = new LinkedHashMap<>();
		double range2 = WeaponSettings.turretBroadcastRange * WeaponSettings.turretBroadcastRange;
		Map<ShipEntity, Collection<ServerPlayer>> tracking = new IdentityHashMap<>();
		for (PendingTurret pending : state.turrets) {
			if (pending.ship() != null) {
				for (ServerPlayer player : tracking.computeIfAbsent(pending.ship(), PlayerLookup::tracking)) {
					byPlayer.computeIfAbsent(player, key -> new ArrayList<>()).add(pending.entry());
				}
			} else {
				for (ServerPlayer player : level.players()) {
					// Tourelle du monde : vue du corps ou de l'œil d'une vue déportée (revue du lot 3, I-B).
					if (RemoteView.nearestDistanceSqr(pending.world(), player.position(), RemoteView.viewEyeOrNull(player)) <= range2) {
						byPlayer.computeIfAbsent(player, key -> new ArrayList<>()).add(pending.entry());
					}
				}
			}
		}
		for (Map.Entry<ServerPlayer, List<TurretStatePayload.Entry>> entry : byPlayer.entrySet()) {
			if (ServerPlayNetworking.canSend(entry.getKey(), TurretStatePayload.TYPE)) {
				ServerPlayNetworking.send(entry.getKey(), new TurretStatePayload(entry.getValue()));
			}
		}
		state.turrets.clear();
	}

	// --- HUD du pilote ----------------------------------------------------------------------------------------------------

	/** État des armes d'un vaisseau pour le HUD : aucune, prêtes, tirent, sans munitions, désactivées ; coups disponibles. */
	public record Summary(byte state, int rounds) {
		public static final byte NONE = 0;
		public static final byte READY = 1;
		public static final byte FIRING = 2;
		public static final byte NO_AMMO = 3;
		public static final byte DISABLED = 4;
		public static final Summary EMPTY = new Summary(NONE, 0);
	}

	/** Armes (fixes et tourelles) parmi ces block entities ; {@code active} : armes permises sur ce serveur. */
	public static Summary summarize(Iterable<? extends SEBlockEntity> blockEntities, boolean active) {
		boolean any = false;
		boolean firing = false;
		long rounds = 0;
		for (SEBlockEntity blockEntity : blockEntities) {
			if (blockEntity instanceof AbstractWeaponBlockEntity weapon && !weapon.isRemoved() && weapon.isWorking()) {
				any = true;
				rounds += weapon.availableRounds();
				firing |= weapon.status() == WeaponStatus.FIRING;
			}
		}
		if (!any) {
			return Summary.EMPTY;
		}
		int total = (int) Math.min(Integer.MAX_VALUE, rounds);
		byte state = !active ? Summary.DISABLED : firing ? Summary.FIRING : total > 0 ? Summary.READY : Summary.NO_AMMO;
		return new Summary(state, total);
	}
}
