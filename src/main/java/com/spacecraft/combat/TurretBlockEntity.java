package com.spacecraft.combat;

import com.spacecraft.content.block.FacingRollBlock;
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
 *       la cible suivie est revalidée à chaque tick (vivante, à portée, tangage atteignable, filtres). Rien n'est chargé pour elle : une cible hors des
 *       chunks chargés côté serveur (distance de vue autour des joueurs, tickets des vaisseaux en vol) est introuvable, et la
 *       tourelle elle-même ne tourne que dans la distance de simulation.</li>
 *   <li><b>Visée</b> dans le repère monde, vitesse de la bouche retranchée (une tourelle à bord d'un vaisseau en vol compense son
 *       propre mouvement) : interception exacte d'une balle ({@link TurretAim#intercept}) ou d'un missile qui accélère
 *       ({@link MissileGuidance#aimPoint} : 50 → 200 m/s), ramenée dans le repère de la monture ; tête tournée d'au plus
 *       {@code TURRET_TURN_RATE / 20} rad par tick et par axe, tangage de −10° à +90°.</li>
 *   <li><b>Tir</b> quand le canon est à moins de {@value #FIRE_TOLERANCE_DEGREES}° (gatling) ou
 *       {@value #MISSILE_FIRE_TOLERANCE_DEGREES}° (lance-missiles) de la direction voulue et que la ligne de vue depuis la bouche
 *       est libre (monde, autres vaisseaux, sa propre construction ; revérifiée toutes les 4 ticks, moins souvent au-delà de
 *       500 m, {@link #SIGHT_TICKS}) ; balles de la gatling ou missiles, qui parcourent au plus la portée réglée
 *       ({@link #shotRange}). Les missiles partent à tour de rôle des six tubes de la tête et suivent la cible verrouillée
 *       ({@link MissileEntity}, guidage léger) ; contre une entité, la salve est dosée ({@link #salvoAllows}).</li>
 *   <li><b>Synchronisation</b> : lacet et tangage aux clients ({@code TurretStatePayload}) toutes les 2 ticks en mouvement, et une
 *       fois par seconde au repos (nouveaux joueurs).</li>
 * </ul>
 * Tout se fait en fin de tick du niveau, après la physique ({@link WeaponService}) : pose finale du vaisseau porteur.
 * Réglages sauvegardés : portée ({@code range}, absente à la valeur par défaut de la tourelle : une tourelle gatling sauvegardée
 * avant le réglage jusqu'à 1 000 m se relit à 96 m ou à sa portée d'alors), joueurs ({@code target_players}), vaisseaux
 * ({@code target_ships}) ; orientation de la tête ({@code yaw}, {@code pitch}).
 */
public class TurretBlockEntity extends AbstractWeaponBlockEntity implements PowerConsumer {
	public static final int FIELD_RANGE = ConfigSchema.FIRST_BLOCK_FIELD;
	public static final int FIELD_PLAYERS = ConfigSchema.FIRST_BLOCK_FIELD + 1;
	public static final int FIELD_SHIPS = ConfigSchema.FIRST_BLOCK_FIELD + 2;
	/** Tout se reporte d'une tourelle à l'autre : aucun de ces réglages ne dépend de sa place. */
	private static final CopyableSettings COPYABLE = new CopyableSettings(List.of(FIELD_RANGE, FIELD_PLAYERS, FIELD_SHIPS), List.of());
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
	public static final String PLAYERS_KEY = "target_players";
	public static final String SHIPS_KEY = "target_ships";
	public static final String YAW_KEY = "yaw";
	public static final String PITCH_KEY = "pitch";
	/**
	 * Hauteur du pivot de la tête au-dessus de la face de la monture (blocs) ; modèles {@code turret_head_part} et
	 * {@code missile_turret_head_part} : 5/16.
	 */
	public static final double PIVOT_HEIGHT = 5.0 / 16.0;
	/** Longueur des canons de la gatling depuis le pivot (blocs) : la bouche. */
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
	/**
	 * Centres des six tubes de la tête lance-missiles dans le plan de la bouche (blocs, vers la droite et le haut de la tête),
	 * deux rangées de trois : modèle {@code template_missile_turret_head}. Les missiles en partent à tour de rôle.
	 */
	static final double[][] MISSILE_TUBES = {
		{-4.0 / 16.0, 2.0 / 16.0}, {0.0, 2.0 / 16.0}, {4.0 / 16.0, 2.0 / 16.0},
		{-4.0 / 16.0, -2.0 / 16.0}, {0.0, -2.0 / 16.0}, {4.0 / 16.0, -2.0 / 16.0}};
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
	 * Réglages propres à une tourelle : bornes et valeur par défaut de la portée (et schéma de l'écran qui les porte), longueur
	 * des canons (bouche), tolérance de tir.
	 */
	public record Profile(double minRange, double maxRange, double defaultRange, double barrelLength, double fireToleranceDegrees,
		ConfigSchema schema) {
		static Profile of(double maxRange, double defaultRange, double barrelLength, double fireToleranceDegrees) {
			return new Profile(MIN_RANGE, maxRange, defaultRange, barrelLength, fireToleranceDegrees, ConfigSchema.of(
				ConfigField.number(FIELD_RANGE, "gui.spacecraft.turret.range", MIN_RANGE, maxRange, RANGE_STEP, RANGE_BUTTON_STEP),
				ConfigField.bool(FIELD_PLAYERS, "gui.spacecraft.turret.target_players"),
				ConfigField.bool(FIELD_SHIPS, "gui.spacecraft.turret.target_ships")));
		}
	}

	/** Tourelle gatling : 16 à 1 000 m, 96 par défaut ; canons de 1 bloc ; tir à moins de 2°. */
	public static final Profile GATLING_PROFILE = Profile.of(MAX_RANGE, DEFAULT_RANGE, BARREL_LENGTH, FIRE_TOLERANCE_DEGREES);
	/** Tourelle lance-missiles : 16 à 2 000 m, 800 par défaut ; bouche à 0,6 bloc ; tir à moins de 0,5°. */
	public static final Profile MISSILE_PROFILE = Profile.of(MISSILE_MAX_RANGE, MISSILE_DEFAULT_RANGE, MISSILE_BARREL_LENGTH,
		MISSILE_FIRE_TOLERANCE_DEGREES);

	/** Réglages de la tourelle de cette arme. */
	public static Profile profile(WeaponKind kind) {
		return kind == WeaponKind.MISSILE_TURRET ? MISSILE_PROFILE : GATLING_PROFILE;
	}

	private final WeaponKind kind;
	private final Profile profile;
	private double range;
	private boolean targetPlayers;
	private boolean targetShips;
	private TurretAim.Angles angles = TurretAim.Angles.ZERO;
	private final SuppliedPower supplied = new SuppliedPower();
	private final TurretTargeting.SightMemory sightMemory = new TurretTargeting.SightMemory();
	private TurretTargeting.@Nullable Target target;
	private boolean sightClear;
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

	public TurretBlockEntity(BlockPos pos, BlockState state) {
		this(pos, state, state.getBlock() instanceof TurretBlock block ? block.kind() : WeaponKind.GATLING_TURRET);
	}

	private TurretBlockEntity(BlockPos pos, BlockState state, WeaponKind kind) {
		super(ModBlockEntities.TURRET, pos, state, kind);
		this.kind = kind;
		this.profile = profile(kind);
		this.range = profile.defaultRange();
	}

	@Override
	public WeaponKind kind() {
		return kind;
	}

	/** Réglages propres à cette tourelle (bornes de la portée, bouche, tolérance de tir). */
	public Profile profile() {
		return profile;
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

	/** Cible suivie, ou null. */
	public TurretTargeting.@Nullable Target target() {
		return target;
	}

	/** A une cible (propriété {@code has_target}). */
	public boolean hasTarget() {
		return target != null && isWorking();
	}

	/** Pivot de la tête, en coordonnées de grille. */
	public Vec3 pivot() {
		return center().add(facing().getUnitVec3().scale(0.5 + PIVOT_HEIGHT));
	}

	/** Repère de la monture (grille) : face de pose et roulis du socle ({@code TurretAim.Frame.of(monture, roulis)}). */
	public TurretAim.Frame frame() {
		return TurretAim.Frame.of(facing(), FacingRollBlock.roll(getBlockState()));
	}

	/** Direction du canon (grille). */
	public Vec3 barrel() {
		return TurretAim.directionOf(frame(), angles);
	}

	/** Bouche (grille) : pivot avancé de la longueur des canons le long du canon. */
	public Vec3 muzzle() {
		return pivot().add(barrel().scale(profile.barrelLength()));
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
		if (target != null && !TurretTargeting.stillValid(level, this, shooter, pivot, up, target)) {
			target = null;
		}
		boolean search = Math.floorMod(now + phase, Math.max(1, WeaponSettings.turretSearchInterval)) == 0;
		if (target == null && search) {
			Vec3 muzzle = context.toWorld(pivotGrid.add(barrel().scale(profile.barrelLength())));
			target = TurretTargeting.find(level, this, shooter, pivot, up, muzzle);
			sightClear = target != null;
			sightTick = now;
		}
		if (target == null) {
			status = availableRounds() > 0 ? WeaponStatus.SEARCHING : WeaponStatus.NO_AMMO;
			syncIfMoved(level, context, now);
			return true;
		}
		// Visée : point d'interception dans le repère monde, vitesse de la bouche retranchée.
		BlockDefinitions.WeaponDefinition def = definition();
		Vec3 shooterVelocity = WeaponGeometry.pointVelocity(context, pivotGrid);
		Vec3 velocity = targetVelocity(target, now);
		Vec3 aim = kind.firesMissiles()
			? MissileGuidance.aimPoint(pivot, shooterVelocity, target.position(), velocity, def.muzzleSpeed(), def.accel(), def.maxSpeed(),
				MISSILE_AIM_HORIZON)
			: TurretAim.intercept(pivot, shooterVelocity, target.position(), velocity, def.muzzleSpeed());
		Vec3 wanted = WeaponGeometry.toGridDir(context, aim.subtract(pivot));
		if (wanted.lengthSqr() < 1.0e-8) {
			status = WeaponStatus.TRACKING;
			return true;
		}
		angles = TurretAim.step(angles, TurretAim.anglesOf(frame, wanted), BlockDefinitions.TURRET_TURN_RATE / 20.0);
		Vec3 barrel = TurretAim.directionOf(frame, angles);
		double error = Math.toDegrees(TurretAim.angleBetween(barrel, wanted));
		Vec3 muzzleGrid = pivotGrid.add(barrel.scale(profile.barrelLength()));
		if (error < profile.fireToleranceDegrees()) {
			long sightTicks = Math.max(SIGHT_TICKS, (long) (target.position().distanceTo(pivot) / SIGHT_TICK_DISTANCE));
			if (now - sightTick >= sightTicks || now < sightTick || search) {
				sightClear = TurretTargeting.lineOfSight(level, context.toWorld(muzzleGrid), target.position(), target.ship());
				sightTick = now;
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
				if (consumeRound()) {
					cadence.fired(now);
					firedThisTick = true;
					status = WeaponStatus.FIRING;
					if (kind.firesMissiles()) {
						MissileEntity missile = WeaponService.fire(level, context, this, muzzleGrid.add(nextTubeOffset(frame, barrel)), barrel, shooter,
							target);
						if (missile != null) {
							inFlight.add(missile);
						}
					} else {
						WeaponService.fire(level, context, this, muzzleGrid, barrel, shooter);
					}
				} else {
					status = WeaponStatus.NO_AMMO;
				}
			} else {
				status = WeaponStatus.FIRING;
			}
		} else {
			status = WeaponStatus.TRACKING;
		}
		syncIfMoved(level, context, now);
		return true;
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
	 * Décalage (grille) de la bouche du prochain tube lance-missiles autour de l'axe du canon ({@link #MISSILE_TUBES}, à tour de
	 * rôle) : droite de la tête {@code cos(lacet)·right − sin(lacet)·forward}, haut de la tête {@code droite × canon}.
	 */
	private Vec3 nextTubeOffset(TurretAim.Frame frame, Vec3 barrel) {
		double[] tube = MISSILE_TUBES[Math.floorMod(nextTube, MISSILE_TUBES.length)];
		nextTube = Math.floorMod(nextTube + 1, MISSILE_TUBES.length);
		Vec3 right = frame.right().scale(Math.cos(angles.yaw())).subtract(frame.forward().scale(Math.sin(angles.yaw())));
		Vec3 up = right.cross(barrel);
		return right.scale(tube[0]).add(up.scale(tube[1]));
	}

	/**
	 * Vitesse (m/s) de la cible : celle du vaisseau visé ; pour une entité, son déplacement mesuré par la tourelle depuis le tick
	 * précédent (au premier tick, le déplacement de l'entité pendant son dernier tick).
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
			case FIELD_PLAYERS -> value instanceof ConfigValue.Bool bool && setTargetPlayers(bool.value());
			case FIELD_SHIPS -> value instanceof ConfigValue.Bool bool && setTargetShips(bool.value());
			default -> false;
		};
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return switch (fieldId) {
			case FIELD_RANGE -> new ConfigValue.Num(range);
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
		targetPlayers = input.getBooleanOr(PLAYERS_KEY, false);
		targetShips = input.getBooleanOr(SHIPS_KEY, false);
		angles = TurretAim.clamp(new TurretAim.Angles(input.getFloatOr(YAW_KEY, 0.0F), input.getFloatOr(PITCH_KEY, 0.0F)));
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (range != profile.defaultRange()) {
			output.putDouble(RANGE_KEY, range);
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
