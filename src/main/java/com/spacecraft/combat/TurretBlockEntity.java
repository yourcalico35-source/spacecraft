package com.spacecraft.combat;

import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BiPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Tourelle automatique (P9_DESIGN §8.5), dans le monde ou à bord : tourelle gatling, ou tourelle lance-missiles (demande du
 * joueur du 2026-10-22, §8.13) selon le bloc ({@link TurretBlock#kind}) ; même code, réglages propres ({@link Profile}).
 * <ul>
 *   <li><b>Énergie</b> : {@code idleMW} (gatling 2 kW, lance-missiles 5 kW) tant qu'elle est en marche (priorité
 *       {@link PowerPriority#UTILITY}) ; sans énergie, elle ne cherche ni ne tire.</li>
 *   <li><b>Recherche</b> toutes les {@link WeaponSettings#turretSearchInterval} ticks (décalée par bloc) dans un rayon réglable
 *       de 16 à 1 000 blocs, 96 par défaut (gatling), ou de 16 à 2 000, 800 par défaut (lance-missiles) ({@link TurretTargeting}) ;
 *       la cible suivie est revalidée à chaque tick (vivante, à portée, filtres) ; le centre passé sous la butée, elle laisse sa
 *       place à une autre mieux placée ; seule, elle reste suivie. Rien n'est chargé pour elle : une cible hors des
 *       chunks chargés côté serveur (distance de vue autour des joueurs, tickets des vaisseaux en vol) est introuvable, et la
 *       tourelle elle-même ne tourne que dans la distance de simulation.</li>
 *   <li><b>Visée</b> dans le repère monde, vitesse de la bouche retranchée (une tourelle à bord d'un vaisseau en vol compense son
 *       propre mouvement) : interception exacte d'une balle ({@link TurretAim#intercept}) ou d'un missile qui accélère
 *       ({@link MissileGuidance#aimPoint} : 50 → 200 m/s), ramenée dans le repère de la monture ; tête tournée d'au plus
 *       {@code TURRET_TURN_RATE / 20} rad par tick et par axe, tangage de la butée basse ({@link TurretGeometry#minPitch} : −10° pour une
 *       tourelle d'une case, −43° ou −58° pour celle de 3 × 3 × 3 cases) à +90°.</li>
 *   <li><b>Tir</b> quand le canon est à moins de {@value #FIRE_TOLERANCE_DEGREES}° (gatling) ou
 *       {@value #MISSILE_FIRE_TOLERANCE_DEGREES}° (lance-missiles) de la direction voulue (en butée basse, le tir descend de cet écart au
 *       plus sous le canon, jusqu'au point visé : {@link #lowestPitch}) et que la ligne de vue depuis la bouche
 *       est libre (monde, autres vaisseaux, sa propre construction ; la tourelle de 3 × 3 × 3 cases regarde et tire depuis le bord de
 *       son empreinte, {@link TurretGeometry} ; revérifiée toutes les 4 ticks, moins souvent au-delà de
 *       500 m, {@link #SIGHT_TICKS}) ; balles de la gatling ou missiles, qui parcourent au plus la portée réglée
 *       ({@link #shotRange}). Les missiles partent à tour de rôle des six tubes de la tête ({@link TurretGeometry#tubes}) et suivent la cible verrouillée
 *       ({@link MissileEntity}, guidage léger) ; contre une entité, la salve est dosée ({@link #salvoAllows}).</li>
 *   <li><b>Synchronisation</b> : lacet et tangage aux clients ({@code TurretStatePayload}) toutes les 2 ticks en mouvement, et une
 *       fois par seconde au repos (nouveaux joueurs).</li>
 * </ul>
 * Tout se fait en fin de tick du niveau, après la physique ({@link WeaponService}) : pose finale du vaisseau porteur.
 * Réglages sauvegardés : portée ({@code range}, absente à la valeur par défaut de la tourelle : une tourelle gatling sauvegardée
 * avant le réglage jusqu'à 1 000 m se relit à 96 m ou à sa portée d'alors), mobs ({@code target_mobs}, écrite seulement coupée : une
 * tourelle d'avant ce réglage les vise toujours), joueurs ({@code target_players}), vaisseaux ({@code target_ships}) ; orientation de la
 * tête ({@code yaw}, {@code pitch}).
 */
public class TurretBlockEntity extends AbstractWeaponBlockEntity implements PowerConsumer {
	public static final int FIELD_RANGE = ConfigSchema.FIRST_BLOCK_FIELD;
	public static final int FIELD_PLAYERS = ConfigSchema.FIRST_BLOCK_FIELD + 1;
	public static final int FIELD_SHIPS = ConfigSchema.FIRST_BLOCK_FIELD + 2;
	public static final int FIELD_MOBS = ConfigSchema.FIRST_BLOCK_FIELD + 3;
	/** Tout se reporte d'une tourelle à l'autre : aucun de ces réglages ne dépend de sa place. */
	private static final CopyableSettings COPYABLE = new CopyableSettings(List.of(FIELD_RANGE, FIELD_MOBS, FIELD_PLAYERS, FIELD_SHIPS), List.of());
	public static final double MIN_RANGE = 16.0;
	/** Portée maximale réglable de la tourelle gatling (m) : {@link BlockDefinitions#TURRET_MAX_RANGE}. */
	public static final double MAX_RANGE = BlockDefinitions.TURRET_MAX_RANGE;
	/** Portée d'une tourelle gatling neuve, ou sauvegardée sans clé {@code range} (m) : celle de la définition, 96. */
	public static final double DEFAULT_RANGE = BlockDefinitions.GATLING_TURRET.range();
	/** Portée maximale réglable de la tourelle lance-missiles (m) : {@link BlockDefinitions#MISSILE_TURRET_MAX_RANGE}, 2 000. */
	public static final double MISSILE_MAX_RANGE = BlockDefinitions.MISSILE_TURRET_MAX_RANGE;
	/** Portée d'une tourelle lance-missiles neuve, ou sauvegardée sans clé {@code range} (m) : 800. */
	public static final double MISSILE_DEFAULT_RANGE = BlockDefinitions.MISSILE_TURRET.range();
	/** Plus grande portée réglable, toutes tourelles confondues (m ; borne de la mémoire des cibles masquées). */
	public static final double LONGEST_RANGE = Math.max(MAX_RANGE, MISSILE_MAX_RANGE);
	/** Portée réglée au mètre près (case de l'écran, réglage reçu) ; boutons −/+ de l'écran par 10 m (Maj : 100 m). */
	public static final double RANGE_STEP = 1.0;
	public static final double RANGE_BUTTON_STEP = 10.0;
	public static final String RANGE_KEY = "range";
	public static final String MOBS_KEY = "target_mobs";
	public static final String PLAYERS_KEY = "target_players";
	public static final String SHIPS_KEY = "target_ships";
	public static final String YAW_KEY = "yaw";
	public static final String PITCH_KEY = "pitch";
	/**
	 * Hauteur du pivot de la tête d'une tourelle d'une case au-dessus de la face de la monture (blocs) ; modèles
	 * {@code turret_head_part} et {@code missile_turret_head_part} : 5/16. Celle de 3 × 3 × 3 cases : {@link TurretGeometry}.
	 */
	public static final double PIVOT_HEIGHT = 5.0 / 16.0;
	/** Longueur des canons de la gatling d'une case depuis le pivot (blocs) : la bouche. */
	public static final double BARREL_LENGTH = 1.0;
	/** Bouche des tubes lance-missiles depuis le pivot (blocs) : face avant du caisson à 7/16, tubes (4/16 de côté) qui dépassent de 1,5/16. */
	public static final double MISSILE_BARREL_LENGTH = 0.6;
	/** Erreur de pointage au-delà de laquelle la tourelle gatling ne tire pas (degrés). */
	public static final double FIRE_TOLERANCE_DEGREES = 2.0;
	/**
	 * Erreur de pointage au-delà de laquelle la tourelle lance-missiles ne tire pas (degrés) : un missile coûte cher, il ne part
	 * pas pendant que la tête tourne encore (à 2 000 m, 0,5° vaut 17 m, que le guidage rattrape en moins d'une seconde).
	 */
	public static final double MISSILE_FIRE_TOLERANCE_DEGREES = 0.5;
	/** Horizon du calcul d'interception de la visée des missiles (s) : la portée maximale demande 10,2 s de vol. */
	private static final double MISSILE_AIM_HORIZON = 30.0;
	/** Synchronisation : en mouvement, toutes les 2 ticks au plus ; battement au repos. */
	private static final int SYNC_MOVING_TICKS = 2;
	private static final int SYNC_IDLE_TICKS = 20;
	/**
	 * Ligne de vue de la cible suivie revérifiée toutes les {@code max(4, ⌊d / 100⌋)} ticks (et à chaque recherche) : 4 ticks
	 * jusqu'à 500 m ; au-delà, son coût croît avec sa longueur (≈ 0,05 ms à 900 m) et sa fréquence décroît d'autant (9 ticks à
	 * 900 m, le cinquième du temps de vol d'une balle ; 20 ticks à 2 000 m, le dixième du temps de vol d'un missile).
	 */
	private static final int SIGHT_TICKS = 4;
	private static final double SIGHT_TICK_DISTANCE = 100.0;

	/**
	 * Réglages propres à une tourelle, les mêmes aux deux tailles : bornes et valeur par défaut de la portée (et schéma de l'écran qui
	 * les porte), tolérance de tir. Pivot et bouches : {@link TurretGeometry}.
	 */
	public record Profile(double minRange, double maxRange, double defaultRange, double fireToleranceDegrees, ConfigSchema schema) {
		static Profile of(double maxRange, double defaultRange, double fireToleranceDegrees) {
			return new Profile(MIN_RANGE, maxRange, defaultRange, fireToleranceDegrees, ConfigSchema.of(
				ConfigField.number(FIELD_RANGE, "gui.spacecraft.turret.range", MIN_RANGE, maxRange, RANGE_STEP, RANGE_BUTTON_STEP),
				ConfigField.bool(FIELD_MOBS, "gui.spacecraft.turret.target_mobs"),
				ConfigField.bool(FIELD_PLAYERS, "gui.spacecraft.turret.target_players"),
				ConfigField.bool(FIELD_SHIPS, "gui.spacecraft.turret.target_ships")));
		}
	}

	/** Tourelle gatling : 16 à 1 000 m, 96 par défaut ; tir à moins de 2°. */
	public static final Profile GATLING_PROFILE = Profile.of(MAX_RANGE, DEFAULT_RANGE, FIRE_TOLERANCE_DEGREES);
	/** Tourelle lance-missiles : 16 à 2 000 m, 800 par défaut ; tir à moins de 0,5°. */
	public static final Profile MISSILE_PROFILE = Profile.of(MISSILE_MAX_RANGE, MISSILE_DEFAULT_RANGE, MISSILE_FIRE_TOLERANCE_DEGREES);

	/** Réglages de la tourelle de cette arme. */
	public static Profile profile(WeaponKind kind) {
		return kind == WeaponKind.MISSILE_TURRET ? MISSILE_PROFILE : GATLING_PROFILE;
	}

	private final WeaponKind kind;
	private final Profile profile;
	private final TurretGeometry geometry;
	private double range;
	private boolean targetMobs = true;
	private boolean targetPlayers;
	private boolean targetShips;
	private TurretAim.Angles angles = TurretAim.Angles.ZERO;
	private final SuppliedPower supplied = new SuppliedPower();
	private final TurretTargeting.SightMemory sightMemory = new TurretTargeting.SightMemory();
	private TurretTargeting.@Nullable Target target;
	private boolean sightClear;
	/** La cible suivie est assez haute pour le tir, là où elle est ou là où il la rejoindrait (dernier tick de combat). */
	private boolean targetInReach;
	private long sightTick = Long.MIN_VALUE;
	private TurretAim.Angles sentAngles = new TurretAim.Angles(Double.NaN, Double.NaN);
	private long sentTick = Long.MIN_VALUE;
	private boolean sentFiring;
	private boolean firedThisTick;
	/** Vitesse de la cible mesurée d'un tick à l'autre (position vue par la tourelle) : suit aussi une cible téléportée. */
	private TurretTargeting.@Nullable Target trackedTarget;
	private @Nullable Vec3 trackedPos;
	private long trackedTick;
	private Vec3 trackedVelocity = Vec3.ZERO;
	/** Missiles tirés encore en vol (lance-missiles ; transitoire) : salve dosée, mesures. */
	private final List<MissileEntity> inFlight = new ArrayList<>();
	/** Prochain tube à tirer (lance-missiles ; transitoire). */
	private int nextTube;
	/** Tube dont {@link #sightClear} dit la vue ; −1 : aucun encore, l'axe seul a été vérifié par la recherche. */
	private int sightTube = -1;

	public TurretBlockEntity(BlockPos pos, BlockState state) {
		this(pos, state, state.getBlock() instanceof WeaponHolder block ? block.kind() : WeaponKind.GATLING_TURRET);
	}

	private TurretBlockEntity(BlockPos pos, BlockState state, WeaponKind kind) {
		super(ModBlockEntities.TURRET, pos, state, kind);
		this.kind = kind;
		this.profile = profile(kind);
		this.geometry = TurretGeometry.of(state);
		this.range = profile.defaultRange();
	}

	@Override
	public WeaponKind kind() {
		return kind;
	}

	/** Réglages propres à cette tourelle (bornes de la portée, tolérance de tir). */
	public Profile profile() {
		return profile;
	}

	/** Pivot, bouches et départ des tirs, selon la taille du socle. */
	public TurretGeometry geometry() {
		return geometry;
	}

	/**
	 * Tangage du tir le plus bas (rad) : la butée basse, moins la tolérance de tir. Le canon arrêté en butée, le tir finit la descente jusqu'au
	 * point visé : il touche ce qu'il vise au lieu de passer au-dessus, et un petit monstre collé au socle de la gatling est à sa portée.
	 */
	public double lowestPitch() {
		return geometry.minPitch() - Math.toRadians(profile.fireToleranceDegrees());
	}

	// --- Réglages ------------------------------------------------------------------------------------------------------

	public double range() {
		return range;
	}

	/** Portée de recherche (m), bornée aux réglages de la tourelle ({@link Profile}) ; faux si elle ne change pas. */
	public boolean setRange(double range) {
		if (!Double.isFinite(range)) {
			return false;
		}
		double clamped = Mth.clamp(range, profile.minRange(), profile.maxRange());
		if (clamped == this.range) {
			return false;
		}
		this.range = clamped;
		setChanged();
		return true;
	}

	/** Vise les créatures hostiles ({@link TurretTargeting}) ; vrai par défaut. Coupé, celle qu'elle suit est lâchée au tick de combat suivant. */
	public boolean targetsMobs() {
		return targetMobs;
	}

	public boolean setTargetMobs(boolean value) {
		if (targetMobs == value) {
			return false;
		}
		targetMobs = value;
		setChanged();
		return true;
	}

	public boolean targetsPlayers() {
		return targetPlayers;
	}

	public boolean setTargetPlayers(boolean value) {
		if (targetPlayers == value) {
			return false;
		}
		targetPlayers = value;
		setChanged();
		return true;
	}

	public boolean targetsShips() {
		return targetShips;
	}

	public boolean setTargetShips(boolean value) {
		if (targetShips == value) {
			return false;
		}
		targetShips = value;
		setChanged();
		return true;
	}

	/**
	 * Les projectiles de la tourelle parcourent au plus sa portée réglée : balles (portée / 400 m/s, 2,5 s à 1 000 m) et missiles
	 * (10,2 s à 2 000 m).
	 */
	@Override
	public double shotRange() {
		return range;
	}

	/** Orientation de la tête (repère de la monture). */
	public TurretAim.Angles angles() {
		return angles;
	}

	/** Cibles trouvées masquées récemment ({@link TurretTargeting#find}). */
	public TurretTargeting.SightMemory sightMemory() {
		return sightMemory;
	}

	/** Cible suivie, ou null ; peut-être trop basse pour le tir, la tête l'attend ({@link #hasTarget}). */
	public TurretTargeting.@Nullable Target target() {
		return target;
	}

	/** A une cible, assez haute pour être tirée (propriété {@code has_target}). */
	public boolean hasTarget() {
		return target != null && targetInReach && isWorking();
	}

	/** Pivot de la tête, en coordonnées de grille. */
	public Vec3 pivot() {
		return geometry.pivot(center(), frame());
	}

	/** Repère de la monture (grille) : face de pose et roulis du socle, ou orientation de l'empreinte. */
	public TurretAim.Frame frame() {
		return TurretGeometry.frame(getBlockState());
	}

	/** Direction du canon (grille). */
	public Vec3 barrel() {
		return TurretAim.directionOf(frame(), angles);
	}

	/** Bouche (grille) : pivot avancé de la longueur des canons le long du canon. */
	public Vec3 muzzle() {
		return pivot().add(barrel().scale(geometry.barrelLength()));
	}

	/** Missiles tirés par cette tourelle encore en vol (lance-missiles ; tests, mesures). */
	public List<MissileEntity> missilesInFlight() {
		inFlight.removeIf(Entity::isRemoved);
		return Collections.unmodifiableList(inFlight);
	}

	// --- Énergie -----------------------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	@Override
	public double demand() {
		return isWorking() ? definition().idleMW() : 0.0;
	}

	@Override
	public double maxDemand() {
		return definition().idleMW();
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(satisfaction, level.getGameTime());
		}
	}

	/** Alimentée au dernier bilan (au moins la moitié de sa demande). */
	public boolean powered() {
		return level != null && supplied.get(level.getGameTime()) >= 0.5;
	}

	// --- Tick ----------------------------------------------------------------------------------------------------------

	@Override
	public void serverTick(GridContext context) {
		refill(context);
		if (!isWorking()) {
			status = WeaponStatus.OFF;
			target = null;
		} else {
			WeaponService.arm(this);
		}
		// Battement au repos : un joueur arrivé depuis voit la tête dans la bonne orientation.
		if (level instanceof ServerLevel serverLevel && Math.floorMod(serverLevel.getGameTime() + phase, SYNC_IDLE_TICKS) == 0) {
			WeaponService.queueTurretState(serverLevel, context, this, status == WeaponStatus.FIRING);
			markSent(serverLevel.getGameTime(), status == WeaponStatus.FIRING);
		}
	}

	/**
	 * Combat du tick (fin de tick du niveau, après la physique) : recherche, visée, tir. Faux quand la tourelle ne doit plus
	 * être suivie (arrêtée, retirée).
	 */
	boolean combatTick(ServerLevel level, GridContext context, boolean weaponsActive) {
		if (isRemoved() || !isWorking()) {
			status = WeaponStatus.OFF;
			target = null;
			return false;
		}
		long now = level.getGameTime();
		firedThisTick = false;
		if (!inFlight.isEmpty()) {
			inFlight.removeIf(Entity::isRemoved);
		}
		if (!weaponsActive) {
			status = WeaponStatus.DISABLED;
			target = null;
			syncIfMoved(level, context, now);
			return true;
		}
		if (!powered()) {
			status = WeaponStatus.NO_POWER;
			target = null;
			syncIfMoved(level, context, now);
			return true;
		}
		Shooter shooter = shooter(context, null);
		Vec3 pivotGrid = pivot();
		Vec3 pivot = context.toWorld(pivotGrid);
		TurretAim.Frame frame = frame();
		Vec3 up = context.toWorldDir(frame.up());
		boolean valid = target != null && TurretTargeting.stillValid(level, this, shooter, pivot, up, target);
		if (target != null && !valid && !TurretTargeting.allowed(level, this, shooter, pivot, target)) {
			target = null;
		}
		boolean search = Math.floorMod(now + phase, Math.max(1, WeaponSettings.turretSearchInterval)) == 0;
		Vec3 shooterVelocity = WeaponGeometry.pointVelocity(context, pivotGrid);
		Lead lead = target == null ? null : lead(pivot, up, shooterVelocity, target, now);
		TurretTargeting.Reach reach = !search || lead == null ? TurretTargeting.Reach.NONE
			: TurretTargeting.reach(this, pivot, up, target, lead.velocity(), shooterVelocity);
		if (search && reach != TurretTargeting.Reach.CENTER) {
			// Aucune cible, ou une dont le centre est sous la butée : une autre, mieux placée, passe devant. Seule, la tête la suit toujours,
			// prête à tirer dès qu'elle remonte ; plus basse que la butée, tant qu'elle reste en vue.
			TurretTargeting.Reach worst = reach == TurretTargeting.Reach.BODY ? TurretTargeting.Reach.CENTER
				: valid ? TurretTargeting.Reach.BODY : TurretTargeting.Reach.NONE;
			Vec3 muzzle = context.toWorld(pivotGrid.add(barrel().scale(geometry.barrelLength())));
			// 3 × 3 × 3 cases, vue jugée vers chaque candidat : la bouche du moment, en face d'une autre cible, serait derrière la tourelle.
			BiPredicate<TurretTargeting.Target, Vec3> sight = geometry.sized()
				? (candidate, at) -> wouldSee(level, context, frame, pivotGrid, candidate, at)
				: (candidate, at) -> TurretTargeting.lineOfSight(level, muzzle, at, candidate.ship());
			TurretTargeting.Target other = TurretTargeting.find(level, this, shooter, pivot, up, shooterVelocity, sight, target, worst);
			if (other != null || worst == TurretTargeting.Reach.NONE && target != null && !sight.test(target, target.position())) {
				target = other;
				valid = other != null;
				lead = other == null ? null : lead(pivot, up, shooterVelocity, other, now);
				sightClear = other != null;
				sightTick = now;
				sightTube = -1;
			}
		}
		if (target == null || lead == null) {
			status = waitingStatus();
			syncIfMoved(level, context, now);
			return true;
		}
		targetInReach = valid || lead.aim() != null;
		// Visée : point d'interception dans le repère monde, vitesse de la bouche retranchée ; et ce point du corps de la cible, où il est.
		Vec3 aim = lead.aim() == null ? target.position().add(lead.drift()) : lead.aim();
		Vec3 point = aim.subtract(lead.drift());
		Vec3 wanted = WeaponGeometry.toGridDir(context, aim.subtract(pivot));
		if (wanted.lengthSqr() < 1.0e-8) {
			status = WeaponStatus.TRACKING;
			return true;
		}
		TurretAim.Angles toAim = TurretAim.anglesOf(frame, wanted);
		angles = TurretAim.step(angles, toAim, BlockDefinitions.TURRET_TURN_RATE / 20.0, geometry.minPitch());
		Vec3 barrel = TurretAim.directionOf(frame, angles);
		Vec3 line = shotLine(frame, barrel, toAim);
		double error = Math.toDegrees(TurretAim.angleBetween(line, wanted));
		if (lead.aim() != null && error < profile.fireToleranceDegrees()) {
			long sightTicks = Math.max(SIGHT_TICKS, (long) (point.distanceTo(pivot) / SIGHT_TICK_DISTANCE));
			if (now - sightTick >= sightTicks || now < sightTick || search || geometry.sized() && sightTube != nextTube) {
				sightClear = geometry.sized() ? tubeInSight(level, context, frame, pivotGrid, target, point)
					: TurretTargeting.lineOfSight(level, context.toWorld(pivotGrid.add(barrel.scale(geometry.barrelLength()))), point, target.ship());
				sightTick = now;
				sightTube = nextTube;
			}
			if (!sightClear) {
				status = WeaponStatus.BLOCKED;
				if (search) {
					// Masquée à la recherche suivante : on en cherche une autre.
					target = null;
				}
			} else if (!salvoAllows(target)) {
				// Assez de missiles en vol vers elle : la tête la suit sans tirer.
				status = WeaponStatus.TRACKING;
			} else if (cadence.ready(now) && hasFireCapacity(level, () -> shooter)) {
				Shot shot = shot(context, frame, pivotGrid, barrel, line, wanted, point);
				if (shot == null) {
					// Passée trop près depuis le dernier contrôle de vue, qui le verra au prochain : pas de missile, pas de munition perdue.
					status = WeaponStatus.BLOCKED;
				} else if (consumeRound()) {
					cadence.fired(now);
					firedThisTick = true;
					status = WeaponStatus.FIRING;
					nextTube = (nextTube + 1) % geometry.tubeCount();
					MissileEntity missile = WeaponService.fire(level, context, this, shot.start(), shot.muzzle(), shot.dir(), shooter,
						kind.firesMissiles() ? target : null);
					if (missile != null) {
						inFlight.add(missile);
					}
				} else {
					status = WeaponStatus.NO_AMMO;
				}
			} else {
				status = WeaponStatus.FIRING;
			}
		} else {
			status = targetInReach ? WeaponStatus.TRACKING : waitingStatus();
		}
		syncIfMoved(level, context, now);
		return true;
	}

	/** Rien à tirer : en veille, ou sans munitions. */
	private WeaponStatus waitingStatus() {
		return availableRounds() > 0 ? WeaponStatus.SEARCHING : WeaponStatus.NO_AMMO;
	}

	/**
	 * Anticipation d'une cible : sa vitesse {@code velocity} (monde, m/s), son déplacement {@code drift} d'ici à l'impact, vu de la tourelle
	 * (monde), et le point à viser alors ; null s'il est sous le tir le plus bas ({@link #lowestPitch}).
	 */
	private record Lead(Vec3 velocity, Vec3 drift, @Nullable Vec3 aim) {
	}

	private Lead lead(Vec3 pivot, Vec3 up, Vec3 shooterVelocity, TurretTargeting.Target target, long now) {
		Vec3 velocity = targetVelocity(target, now);
		Vec3 drift = drift(pivot, velocity.subtract(shooterVelocity), target);
		return new Lead(velocity, drift, TurretTargeting.aimPoint(this, pivot, up, target, drift));
	}

	/**
	 * Déplacement (monde) de la cible, vu de la tourelle, pendant le vol d'une balle ou d'un missile tiré maintenant de {@code pivot} pour
	 * l'atteindre : elle va à {@code velocity} par rapport à la tourelle (m/s).
	 */
	Vec3 drift(Vec3 pivot, Vec3 velocity, TurretTargeting.Target target) {
		BlockDefinitions.WeaponDefinition def = definition();
		return velocity.scale(kind.firesMissiles()
			? MissileGuidance.aimTime(pivot, velocity, target.position(), def.muzzleSpeed(), def.accel(), def.maxSpeed(), MISSILE_AIM_HORIZON)
			: TurretAim.interceptTime(pivot, velocity, target.position(), def.muzzleSpeed()));
	}

	/**
	 * Salve dosée (lance-missiles) : contre une entité, pas plus de missiles guidés vers elle en vol qu'il n'en faut pour la tuer
	 * ({@code ⌈PV / dégâts au centre⌉}, un au moins : un seul contre un zombie à 20 PV, qui sinon recevrait dix missiles avant que
	 * le premier n'arrive à 2 000 m) ; un missile qui a perdu son verrou ne compte plus. Contre un vaisseau, la cadence seule. La
	 * gatling n'est jamais retenue.
	 */
	private boolean salvoAllows(TurretTargeting.Target target) {
		if (!kind.firesMissiles() || !(target instanceof TurretTargeting.EntityTarget entity)) {
			return true;
		}
		int aimed = 0;
		for (MissileEntity missile : inFlight) {
			if (!missile.isRemoved() && target.equals(missile.guidance())) {
				aimed++;
			}
		}
		int needed = Math.max(1, (int) Math.ceil(entity.entity().getHealth() / Math.max(1.0, definition().entityDamage())));
		return aimed < needed;
	}

	/**
	 * Direction d'un tir du canon {@code barrel} vers les angles voulus : celle du canon ; sous la butée basse, elle garde son lacet et
	 * descend jusqu'au point visé, de la tolérance de tir au plus ({@link #lowestPitch}).
	 */
	private Vec3 shotLine(TurretAim.Frame frame, Vec3 barrel, TurretAim.Angles wanted) {
		if (wanted.pitch() >= geometry.minPitch()) {
			return barrel;
		}
		double lowest = angles.pitch() - Math.toRadians(profile.fireToleranceDegrees());
		return TurretAim.directionOf(frame, new TurretAim.Angles(angles.yaw(), Math.max(wanted.pitch(), lowest)));
	}

	/** Tir prêt à partir (grille) : départ du projectile, bouche où restent flamme, fumée et son, direction. */
	private record Shot(Vec3 start, Vec3 muzzle, Vec3 dir) {
	}

	/**
	 * Tir du canon, ou du prochain tube (à tour de rôle), le long de {@code line} vers le point visé, à {@code aim} du pivot (grille) : le
	 * projectile part hors de l'empreinte ({@link TurretGeometry#departure}), ou au ras de la tête vers une cible, visée en {@code point}
	 * (monde), plus proche encore. Null pour un missile, qui naîtrait alors derrière elle.
	 */
	private @Nullable Shot shot(GridContext context, TurretAim.Frame frame, Vec3 pivotGrid, Vec3 barrel, Vec3 line, Vec3 aim, Vec3 point) {
		Vec3 offset = geometry.tubeOffset(nextTube, frame, angles.yaw(), barrel);
		Vec3 axis = pivotGrid.add(offset);
		Vec3 dir = geometry.launchDir(offset, line, aim);
		double departure = geometry.departure(frame, offset, dir);
		if (geometry.sized() && point.distanceTo(context.toWorld(axis)) <= departure) {
			if (kind.firesMissiles()) {
				return null;
			}
			departure = geometry.closeStart(frame, dir);
		}
		return new Shot(axis.add(dir.scale(departure)), axis.add(barrel.scale(geometry.barrelLength())), dir);
	}

	/** Un tube au moins voit-il la cible (tourelle de 3 × 3 × 3 cases) ? Masqué, le prochain cède son tour au premier qui la voit. */
	private boolean tubeInSight(ServerLevel level, GridContext context, TurretAim.Frame frame, Vec3 pivotGrid, TurretTargeting.Target target,
		Vec3 point) {
		int tube = seeingTube(level, context, frame, pivotGrid, angles, target, point);
		if (tube < 0) {
			return false;
		}
		nextTube = tube;
		return true;
	}

	/**
	 * Premier tube qui voit la cible en {@code point}, à partir du prochain, la tête dans l'orientation {@code head} ; −1 : aucun. Les tubes sont à 1,25 bloc de
	 * l'axe, un bloc peut en boucher un seul, ou les six sans masquer l'axe.
	 */
	private int seeingTube(ServerLevel level, GridContext context, TurretAim.Frame frame, Vec3 pivotGrid, TurretAim.Angles head,
		TurretTargeting.Target target, Vec3 point) {
		Vec3 barrel = TurretAim.directionOf(frame, head);
		for (int i = 0; i < geometry.tubeCount(); i++) {
			int tube = (nextTube + i) % geometry.tubeCount();
			if (sees(level, context, frame, pivotGrid.add(geometry.tubeOffset(tube, frame, head.yaw(), barrel)), target, point)) {
				return tube;
			}
		}
		return -1;
	}

	/**
	 * Recherche (tourelle de 3 × 3 × 3 cases) : la tête, une fois tournée vers la cible, la verrait-elle ? Par l'axe d'abord (une cible masquée
	 * ne coûte qu'une ligne de vue), puis par un tube : une cible que l'axe seul voit serait reprise sans fin, au détriment des autres.
	 */
	private boolean wouldSee(ServerLevel level, GridContext context, TurretAim.Frame frame, Vec3 pivotGrid, TurretTargeting.Target target, Vec3 point) {
		if (!sees(level, context, frame, pivotGrid, target, point)) {
			return false;
		}
		if (geometry.tubeCount() == 1) {
			return true;
		}
		Vec3 toTarget = WeaponGeometry.toGridDir(context, point.subtract(context.toWorld(pivotGrid)));
		TurretAim.Angles head = TurretAim.clamp(TurretAim.anglesOf(frame, toTarget), geometry.minPitch());
		return seeingTube(level, context, frame, pivotGrid, head, target, point) >= 0;
	}

	/**
	 * Cible en vue, en {@code point} (monde), depuis {@code from} (grille, dans l'empreinte) : rien entre la sortie de l'empreinte et elle. Plus proche que le départ d'un
	 * tir, elle est jugée du ras de la tête, d'où partira la balle ; un missile naîtrait derrière elle : elle n'est pas en vue.
	 */
	private boolean sees(ServerLevel level, GridContext context, TurretAim.Frame frame, Vec3 from, TurretTargeting.Target target, Vec3 point) {
		Vec3 toTarget = WeaponGeometry.toGridDir(context, point.subtract(context.toWorld(from)));
		double distance = toTarget.length();
		if (distance < 1.0e-6) {
			return false;
		}
		Vec3 dir = toTarget.scale(1.0 / distance);
		Vec3 offset = from.subtract(pivot());
		boolean close = distance <= geometry.departure(frame, offset, dir);
		if (close && kind.firesMissiles()) {
			return false;
		}
		double start = close ? geometry.closeStart(frame, dir) : geometry.sightStart(frame, offset, dir);
		return distance > start && TurretTargeting.lineOfSight(level, context.toWorld(from.add(dir.scale(start))), point, target.ship());
	}

	/**
	 * Vitesse (m/s) de la cible : celle du vaisseau visé ; pour une entité, son déplacement mesuré par la tourelle depuis le tick
	 * précédent (au premier tick, sa propre vitesse, {@link WeaponGeometry#entityVelocity}).
	 */
	private Vec3 targetVelocity(TurretTargeting.Target target, long now) {
		if (target instanceof TurretTargeting.ShipTarget) {
			return target.velocity();
		}
		Vec3 position = target.position();
		if (!target.equals(trackedTarget) || trackedPos == null || now <= trackedTick || now - trackedTick > 5) {
			trackedVelocity = target.velocity();
		} else {
			trackedVelocity = position.subtract(trackedPos).scale(20.0 / (now - trackedTick));
		}
		trackedTarget = target;
		trackedPos = position;
		trackedTick = now;
		return trackedVelocity;
	}

	/** Orientation envoyée aux clients si elle a changé (au plus toutes les 2 ticks). */
	private void syncIfMoved(ServerLevel level, GridContext context, long now) {
		boolean firing = status == WeaponStatus.FIRING;
		boolean moved = Math.abs(TurretAim.wrap(angles.yaw() - sentAngles.yaw())) > 1.0e-3 || Math.abs(angles.pitch() - sentAngles.pitch()) > 1.0e-3
			|| Double.isNaN(sentAngles.yaw());
		if ((moved || firing != sentFiring) && (sentTick == Long.MIN_VALUE || now - sentTick >= SYNC_MOVING_TICKS || now < sentTick)) {
			WeaponService.queueTurretState(level, context, this, firing);
			markSent(now, firing);
		}
	}

	private void markSent(long now, boolean firing) {
		sentAngles = angles;
		sentTick = now;
		sentFiring = firing;
	}

	/** A tiré à ce tick (tests). */
	public boolean firedThisTick() {
		return firedThisTick;
	}

	@Override
	public void setRemoved() {
		super.setRemoved();
		inFlight.clear();
	}

	// --- Configuration (écran générique) --------------------------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		return profile.schema();
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		return switch (fieldId) {
			case FIELD_RANGE -> value instanceof ConfigValue.Num num && setRange(num.value());
			case FIELD_MOBS -> value instanceof ConfigValue.Bool bool && setTargetMobs(bool.value());
			case FIELD_PLAYERS -> value instanceof ConfigValue.Bool bool && setTargetPlayers(bool.value());
			case FIELD_SHIPS -> value instanceof ConfigValue.Bool bool && setTargetShips(bool.value());
			default -> false;
		};
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return switch (fieldId) {
			case FIELD_RANGE -> new ConfigValue.Num(range);
			case FIELD_MOBS -> new ConfigValue.Bool(targetMobs);
			case FIELD_PLAYERS -> new ConfigValue.Bool(targetPlayers);
			case FIELD_SHIPS -> new ConfigValue.Bool(targetShips);
			default -> null;
		};
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	// --- NBT -----------------------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		double saved = input.getDoubleOr(RANGE_KEY, profile.defaultRange());
		range = Double.isFinite(saved) ? Mth.clamp(saved, profile.minRange(), profile.maxRange()) : profile.defaultRange();
		targetMobs = input.getBooleanOr(MOBS_KEY, true);
		targetPlayers = input.getBooleanOr(PLAYERS_KEY, false);
		targetShips = input.getBooleanOr(SHIPS_KEY, false);
		angles = TurretAim.clamp(new TurretAim.Angles(input.getFloatOr(YAW_KEY, 0.0F), input.getFloatOr(PITCH_KEY, 0.0F)), geometry.minPitch());
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (range != profile.defaultRange()) {
			output.putDouble(RANGE_KEY, range);
		}
		if (!targetMobs) {
			output.putBoolean(MOBS_KEY, false);
		}
		if (targetPlayers) {
			output.putBoolean(PLAYERS_KEY, true);
		}
		if (targetShips) {
			output.putBoolean(SHIPS_KEY, true);
		}
		output.putFloat(YAW_KEY, (float) angles.yaw());
		output.putFloat(PITCH_KEY, (float) angles.pitch());
	}
}
