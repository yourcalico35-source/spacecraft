package com.spacecraft.combat;

import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import java.util.List;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Missile du lance-missiles et de la tourelle lance-missiles (P9_DESIGN §8.4, §8.13) : entité sans gravité ni collision vanilla
 * ({@code noPhysics} : jamais poussée par une coque ni embarquée), qui accélère le long de sa vitesse ({@code accel} m/s²) jusqu'à
 * {@code max(maxSpeed, vitesse de départ)}, et s'éteint sans exploser au bout de sa portée ({@link #maxDistance} : celle de
 * l'arme, ou la portée réglée de la tourelle) ou si elle entre dans un chunk non chargé.
 * <ul>
 *   <li><b>Mouvement</b> : serveur, en fin de tick du niveau ({@link WeaponService} → {@link #serverStep}, puis tracé des
 *       impacts), pour tous les missiles en vol, simulés par vanilla ou non ; client, dans le tick de l'entité, avec la même
 *       intégration (il suit sans saccade entre deux recalages du serveur, vitesse comprise) et une traînée de fumée et de flammes.
 *       Le dernier pas est raccourci à la portée restante (comme celui d'une balle) : rien n'est touché au-delà.</li>
 *   <li><b>Guidage</b> (serveur, missiles de la tourelle) : vitesse tournée vers le point d'interception de la cible verrouillée
 *       au tir ({@link MissileGuidance} : profil de vitesse du missile, vitesse de la cible), d'au plus
 *       {@link BlockDefinitions#MISSILE_GUIDANCE_TURN_RATE} ; verrou perdu pour de bon si la cible meurt, disparaît, change de
 *       niveau ou sort du cône de l'autodirecteur ({@link BlockDefinitions#MISSILE_SEEKER_HALF_ANGLE} : cible dépassée) : le
 *       missile file alors tout droit.</li>
 *   <li><b>Impacts</b> (serveur) : en fin de tick du niveau, après la physique des vaisseaux ({@link WeaponService}), le
 *       segment parcouru ce tick est tracé comme une balle ({@code BulletSystem#trace} : monde sans chargement, vaisseaux par
 *       balayage relatif, entités vivantes blessables) ; au premier impact, explosion ({@link WeaponExplosions}).</li>
 *   <li><b>Chunks</b> : un missile vole dans tous les chunks chargés, même ceux que vanilla ne simule pas (bord de la distance
 *       de vue, voisins d'un vaisseau en vol loin des joueurs : avant le 2026-10-22, il s'y figeait jusqu'au déchargement) ; le
 *       pas qui entrerait dans un chunk non chargé (ou dont les entités ne le sont pas) le fait disparaître sans exploser. Rien
 *       n'est jamais chargé pour lui.</li>
 *   <li>Jamais sauvegardée ({@link #shouldBeSaved}) : un missile en vol au déchargement disparaît (sa munition est déjà
 *       consommée, rien ne se duplique).</li>
 * </ul>
 */
public class MissileEntity extends Projectile {
	private static final double TICK = 0.05;
	/** Horizon du calcul d'interception du guidage (s) : au-delà, le missile vise la position courante de la cible. */
	private static final double GUIDANCE_HORIZON = 60.0;

	private BlockDefinitions.WeaponDefinition definition = BlockDefinitions.MISSILE;
	private Shooter shooter = Shooter.anonymous();
	/** Vitesse maximale (m/s) : celle de l'arme, ou la vitesse de départ si elle est plus grande (lanceur rapide). */
	private double speedCap = BlockDefinitions.MISSILE.maxSpeed();
	private boolean capKnown;
	private double traveled;
	/** Distance parcourue au plus (m, serveur) : la portée de l'arme, ou la portée réglée de la tourelle qui l'a tiré. */
	private double maxDistance = BlockDefinitions.MISSILE.range();
	/** Cible verrouillée au tir (serveur, tourelle lance-missiles), ou null : missile non guidé (ou verrou perdu). */
	private TurretTargeting.@Nullable Target guidance;
	/** Le segment de ce tick s'arrête à la portée : le missile s'éteint après son tracé s'il ne touche rien. */
	private boolean expiring;
	/** Premier impact (serveur ; tests et mesures), null tant qu'il n'a rien touché. */
	private @Nullable Impact impact;
	/** Début du segment parcouru ce tick (serveur), tracé après la physique ; null avant le premier mouvement. */
	private @Nullable Vec3 segmentStart;

	/** Point d'impact, et vaisseau ou entité touché (null pour un bloc du monde). */
	public record Impact(Vec3 point, @Nullable ShipEntity ship, @Nullable Entity entity) {
	}

	public MissileEntity(EntityType<? extends MissileEntity> type, Level level) {
		super(type, level);
		this.noPhysics = true;
	}

	/**
	 * Missile non guidé lancé en {@code position} à {@code velocity} (m/s, monde), qui parcourt au plus la portée de sa
	 * définition, déjà ajouté au niveau ; null si le niveau l'a refusé.
	 */
	public static @Nullable MissileEntity launch(ServerLevel level, Vec3 position, Vec3 velocity, BlockDefinitions.WeaponDefinition definition,
		Shooter shooter) {
		return launch(level, position, velocity, definition, shooter, definition.range(), null);
	}

	/**
	 * Missile lancé en {@code position} à {@code velocity} (m/s, monde), qui parcourt au plus {@code maxDistance} m (portée de la
	 * définition si ce n'est pas un nombre positif) et suit la cible {@code guidance} (null : non guidé), déjà ajouté au niveau ;
	 * null si le niveau l'a refusé.
	 */
	public static @Nullable MissileEntity launch(ServerLevel level, Vec3 position, Vec3 velocity, BlockDefinitions.WeaponDefinition definition,
		Shooter shooter, double maxDistance, TurretTargeting.@Nullable Target guidance) {
		MissileEntity missile = new MissileEntity(ModEntities.MISSILE, level);
		missile.definition = definition;
		missile.shooter = shooter;
		missile.speedCap = Math.max(definition.maxSpeed(), velocity.length());
		missile.capKnown = true;
		missile.maxDistance = Double.isFinite(maxDistance) && maxDistance > 0.0 ? maxDistance : definition.range();
		missile.guidance = guidance;
		missile.setPos(position);
		missile.setDeltaMovement(velocity.scale(TICK));
		missile.orient(velocity);
		missile.xRotO = missile.getXRot();
		missile.yRotO = missile.getYRot();
		if (!level.addFreshEntity(missile)) {
			return null;
		}
		WeaponService.trackMissile(level, missile);
		return missile;
	}

	public Shooter shooter() {
		return shooter;
	}

	public BlockDefinitions.WeaponDefinition definition() {
		return definition;
	}

	/** Distance parcourue (m). */
	public double traveled() {
		return traveled;
	}

	/** Distance parcourue au plus (m, serveur). */
	public double maxDistance() {
		return maxDistance;
	}

	/** Cible verrouillée (serveur), ou null : non guidé, ou verrou perdu. */
	public TurretTargeting.@Nullable Target guidance() {
		return guidance;
	}

	/** Premier impact (serveur ; tests), ou null. */
	public @Nullable Impact impact() {
		return impact;
	}

	@Override
	protected void defineSynchedData(SynchedEntityData.Builder builder) {
	}

	/**
	 * Tick de l'entité. Client : même intégration que le serveur (accélération le long de la vitesse) et traînée, entre deux
	 * recalages. Serveur : rien de plus que le tick vanilla ; le pas est fait par {@link WeaponService} en fin de tick du niveau
	 * ({@link #serverStep}), que vanilla simule ce chunk ou non.
	 */
	@Override
	public void tick() {
		super.tick();
		if (!level().isClientSide()) {
			return;
		}
		Vec3 velocity = getDeltaMovement();
		double speed = velocity.length() / TICK;
		if (!(speed > 1.0e-6)) {
			return;
		}
		if (!capKnown) {
			speedCap = Math.max(definition.maxSpeed(), speed);
			capKnown = true;
		}
		if (speed < speedCap) {
			velocity = velocity.scale(Math.min(speedCap, speed + definition.accel() * TICK) / speed);
			setDeltaMovement(velocity);
		}
		Vec3 from = position();
		setPos(from.add(velocity));
		orient(velocity);
		trail(from, velocity);
	}

	/**
	 * Pas du serveur (fin de tick du niveau, {@link WeaponService}, avant le tracé des impacts) : guidage, accélération, puis
	 * mouvement, le dernier raccourci au bout de la portée. Fait pour tous les missiles en vol, y compris dans un chunk chargé que
	 * vanilla ne simule pas (bord de la distance de vue, voisins d'un vaisseau en vol loin des joueurs) : un missile ne s'y fige
	 * jamais. Le point d'arrivée doit être dans un chunk chargé avec ses entités (lecture sans chargement) ; sinon le missile
	 * disparaît sans exploser. Faux si le missile a disparu.
	 */
	boolean serverStep(ServerLevel level) {
		if (isRemoved()) {
			return false;
		}
		Vec3 velocity = getDeltaMovement();
		double speed = velocity.length() / TICK;
		double remaining = maxDistance - traveled;
		if (!(speed > 1.0e-6) || !(remaining > 1.0e-9)) {
			// Sans vitesse (commande, état invalide), ou portée épuisée : rien à suivre.
			discard();
			return false;
		}
		if (!capKnown) {
			speedCap = Math.max(definition.maxSpeed(), speed);
			capKnown = true;
		}
		if (guidance != null) {
			velocity = guide(velocity, speed);
		}
		if (speed < speedCap) {
			velocity = velocity.scale(Math.min(speedCap, speed + definition.accel() * TICK) / speed);
			setDeltaMovement(velocity);
		}
		Vec3 from = position();
		double step = velocity.length();
		Vec3 to = from.add(velocity);
		if (step > remaining) {
			// Dernier pas raccourci à la portée : tracé, puis le missile s'éteint s'il ne touche rien (pas d'explosion loin de tout).
			to = from.add(velocity.scale(remaining / step));
			expiring = true;
		}
		int chunkX = Mth.floor(to.x) >> 4;
		int chunkZ = Mth.floor(to.z) >> 4;
		if (level.getChunkSource().getChunkNow(chunkX, chunkZ) == null || !level.areEntitiesLoaded(ChunkPos.pack(chunkX, chunkZ))) {
			// Chunk non chargé (ou sans ses entités) : disparaît proprement, sans rien charger.
			discard();
			return false;
		}
		segmentStart = from;
		traveled += from.distanceTo(to);
		setPos(to);
		orient(velocity);
		return true;
	}

	/**
	 * Guidage (serveur) : vitesse (par tick) tournée vers le point d'interception de la cible verrouillée, d'au plus
	 * {@link BlockDefinitions#MISSILE_GUIDANCE_TURN_RATE} · dt, norme gardée. Verrou perdu pour de bon (le missile file tout droit)
	 * si la cible n'est plus suivie ou sort du cône de l'autodirecteur.
	 */
	private Vec3 guide(Vec3 velocity, double speed) {
		TurretTargeting.Target target = guidance;
		if (target == null || !tracks(target)) {
			guidance = null;
			return velocity;
		}
		Vec3 relative = target.position().subtract(position());
		Vec3 targetVelocity = target.velocity();
		double t = MissileGuidance.interceptTime(relative, targetVelocity, speed, definition.accel(), speedCap, GUIDANCE_HORIZON);
		Vec3 desired = Double.isNaN(t) ? relative : relative.add(targetVelocity.scale(t));
		if (TurretAim.angleBetween(velocity, desired) > BlockDefinitions.MISSILE_SEEKER_HALF_ANGLE) {
			guidance = null;
			return velocity;
		}
		Vec3 steered = MissileGuidance.steer(velocity, desired, BlockDefinitions.MISSILE_GUIDANCE_TURN_RATE * TICK);
		setDeltaMovement(steered);
		return steered;
	}

	/** La cible verrouillée est-elle encore suivie : vivante (vaisseau non vide), dans le niveau du missile ? */
	private boolean tracks(TurretTargeting.Target target) {
		return target.alive() && switch (target) {
			case TurretTargeting.EntityTarget entity -> entity.entity().level() == level();
			case TurretTargeting.ShipTarget ship -> ship.ship().level() == level();
		};
	}

	/** Traînée (client) : fumée le long du dernier pas, une flamme au tube. */
	private void trail(Vec3 from, Vec3 velocity) {
		Level level = level();
		Vec3 back = velocity.normalize().scale(-0.6);
		int puffs = Math.clamp((int) Math.ceil(velocity.length() / 0.8), 2, 14);
		for (int i = 0; i < puffs; i++) {
			Vec3 p = from.add(velocity.scale((double) i / puffs)).add(back);
			level.addParticle(i % 3 == 0 ? ParticleTypes.LARGE_SMOKE : ParticleTypes.SMOKE, p.x, p.y, p.z, 0.0, 0.01, 0.0);
		}
		Vec3 flame = position().add(back);
		level.addParticle(ParticleTypes.FLAME, flame.x, flame.y, flame.z, 0.0, 0.0, 0.0);
	}

	/** Orientation (lacet, tangage vanilla) selon la vitesse, comme une flèche. */
	private void orient(Vec3 velocity) {
		double horizontal = velocity.horizontalDistance();
		setYRot((float) (Mth.atan2(velocity.x, velocity.z) * Mth.RAD_TO_DEG));
		setXRot((float) (Mth.atan2(velocity.y, horizontal) * Mth.RAD_TO_DEG));
	}

	/**
	 * Impacts du segment parcouru ce tick (serveur, après la physique des vaisseaux) : explose au premier, sinon rien. Vrai si
	 * le missile a disparu.
	 */
	boolean collide(ServerLevel level, List<BulletSystem.ShipSweep> ships) {
		if (isRemoved()) {
			return true;
		}
		Vec3 start = segmentStart;
		if (start == null) {
			return false;
		}
		segmentStart = null;
		BulletSystem.Impact hit = BulletSystem.trace(level, ships, null, start, position(), shooter);
		if (hit.kind() == BulletSystem.Impact.Kind.NONE) {
			if (hit.removed() || expiring) {
				// Chunk non chargé sur le segment, ou bout de la portée : éteint sans exploser.
				discard();
				return true;
			}
			return false;
		}
		impact = new Impact(hit.point(), hit.ship(), hit.entity());
		// Centre de l'explosion un peu en deçà de la surface touchée : du côté du missile.
		Vec3 dir = position().subtract(start).normalize();
		Vec3 center = hit.point().subtract(dir.scale(0.25));
		WeaponExplosions.explode(level, this, center, definition, shooter);
		discard();
		return true;
	}

	@Override
	public boolean shouldBeSaved() {
		return false;
	}

	/** Jamais par un portail : son pas serveur est tenu par le service des armes de son niveau. */
	@Override
	public boolean canUsePortal(boolean ignorePassenger) {
		return false;
	}

	@Override
	public boolean isPickable() {
		return false;
	}

	@Override
	public boolean hurtServer(ServerLevel level, DamageSource source, float damage) {
		return false;
	}

	@Override
	public boolean shouldRenderAtSqrDistance(double distance) {
		return distance < 256.0 * 256.0;
	}
}
