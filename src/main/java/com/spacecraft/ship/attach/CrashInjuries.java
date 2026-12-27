package com.spacecraft.ship.attach;

import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponRules;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.registry.ModDamageTypes;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.collision.ShipImpact;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.survival.impact.ImpactModel;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.DoubleSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Blessures des occupants d'un vaisseau qui s'écrase (COLLISION_DAMAGE.md §2.8) : passagers assis vivants, joueurs attachés et
 * créatures embarquées du vaisseau et des membres de son groupe amarré, une fois par tick au plus. {@code Δv} = la plus grande
 * de deux estimations, prises sur le corps physique (le repère du groupe : le mouvement interne d'une articulation ne compte
 * pas) :
 * <ul>
 *   <li>historique des poses : {@code |(v_N − v_{N−1}) + (ω_N − ω_{N−1}) × r|}, bras de levier {@code r} fixe (position de
 *       l'occupant moins centre du corps à ce tick) : une rotation régulière (terme centripète) ne blesse pas ;</li>
 *   <li>impulsion : {@code |Σ J·n| / M} (masse du groupe), seulement si le corps a été simulé comme corps mobile ce tick (un
 *       vaisseau ancré, garé, endormi ou figé sert d'obstacle de masse infinie : il ne bouge pas), et au plus
 *       {@code 1,1 × v_ref} (un contact ne peut pas changer la vitesse de plus que l'approche, restitution comprise). Elle couvre
 *       un vaisseau sans historique au tick précédent ou dont la vitesse a été imposée dans le tick même.</li>
 * </ul>
 * Dégâts {@code 20 × (Δv² − sûr²) / (mortel² − sûr²)} au-delà de {@link ShipSettings#crashSafeSpeedChange}, type
 * {@code spacecraft:ship_crash} (comme une chute : rien pour les joueurs si la règle {@code fall_damage} est fausse). Vaisseau
 * éperonné, ou qui subit encore les suites d'un éperonnage (audit de sécurité du 2026-12-05, 4.H3 : tant qu'il vole sur sa lancée,
 * {@code GridDamage}) : le déclencheur de l'éperonneur d'origine est l'attaquant ({@link Shooter#attacker}, message de mort « causé
 * par ») et les règles des armes décident qui peut être blessé ({@link WeaponRules#mayHurt} : PvP, équipage, créatures passives sur
 * un serveur). Armes coupées sur un serveur multijoueur ({@link WeaponRules#sparesOthers}), un éperonneur ne blesse donc pas un joueur
 * hors de son équipage ; celui-ci garde la part du choc que faisait déjà sa propre vitesse ({@code GridDamage}), jugée comme un crash
 * « à soi ». De même dès que le vaisseau d'un non-allié participe au choc, qu'il éperonne ou non : de face, le plus lent des deux ne
 * blesse pas l'autre de sa vitesse. Sinon (crash « à soi »), sur un serveur multijoueur ({@link GridAgent#ownerRequired}), les joueurs
 * suivent les règles des dégâts physiques avec le responsable du groupe ({@link WeaponRules#mayHurtPhysically}, audit 4.H3 et 4.H4) : son équipage est
 * toujours blessé (accident, sans attaquant), un autre joueur seulement avec le PvP et des armes actives, le joueur responsable du
 * groupe étant alors l'attaquant ; les autres occupants sont blessés comme avant. En solo, tous les occupants d'un crash « à soi » sont
 * blessés comme avant l'audit (accident).
 */
public final class CrashInjuries {
	/** Restitution maximale d'un contact : l'impulsion d'un choc change la vitesse d'au plus {@code (1 + e)·v}. */
	public static final double MAX_REBOUND = 1.1;

	private CrashInjuries() {
	}

	/** Dégâts (points de vie) d'une variation de vitesse {@code speedChange} (m/s) ; 0 jusqu'à la variation sûre. */
	public static float damage(double speedChange) {
		// Même formule que les chocs du personnage (jetpack, dérive), avec les seuils des vaisseaux (12 et 32 m/s), plus durs que
		// ceux du personnage (SuitSettings.impactSafeSpeedChange, 12 et 45 m/s) : ne pas les confondre.
		return ImpactModel.damage(speedChange, ShipSettings.crashSafeSpeedChange, ShipSettings.crashLethalSpeedChange);
	}

	/**
	 * Blesse les occupants de {@code ship} (et de son groupe) selon la décélération subie à ce tick ({@code impacts} : ses
	 * chocs ; {@code blame} : son éperonneur, celui de ce tick ou celui dont il subit encore les suites, ou null ;
	 * {@code meetsStranger} : armes coupées, un vaisseau qui doit épargner ce joueur participe-t-il à ces chocs ; {@code ownSpeed} :
	 * vitesse (m/s) que le groupe y mettait de lui-même, demandée seulement pour un joueur que l'autre vaisseau, ou son éperonneur, ne
	 * peut pas blesser, armes coupées ; {@code self} : responsable du groupe, celui qui le conduit, demandé seulement pour un joueur blessé sans
	 * éperonneur ou par cette vitesse). {@code hurt} : occupants déjà traités ce tick (complété).
	 */
	public static void apply(ServerLevel level, ShipEntity ship, List<ShipImpact> impacts, @Nullable Shooter blame,
		Predicate<Player> meetsStranger, DoubleSupplier ownSpeed, Supplier<Shooter> self, Set<LivingEntity> hurt) {
		ShipCluster cluster = ship.dock().cluster();
		ShipEntity frame = cluster == null ? ship : cluster.frame();
		List<ShipEntity> members = cluster == null ? List.of(ship) : cluster.members();
		double approach = 0.0;
		for (ShipImpact impact : impacts) {
			approach = Math.max(approach, impact.approachSpeed());
		}
		double impulseChange = frame.wasSimulatedLastTick() ? Math.min(impulseSpeedChange(members, impacts), MAX_REBOUND * approach) : 0.0;
		boolean playersFall = level.getGameRules().get(GameRules.FALL_DAMAGE);
		DamageSource blamed = null;
		DamageSource accident = null;
		DamageSource foreign = null;
		boolean foreignRules = GridAgent.ownerRequired(level.getServer());
		for (ShipEntity member : members) {
			if (member.isRemoved() || member.level() != level) {
				continue;
			}
			for (LivingEntity occupant : occupants(member)) {
				if (!occupant.isAlive() || !hurt.add(occupant)) {
					continue;
				}
				if (occupant instanceof Player && !playersFall) {
					continue;
				}
				boolean rammed = blame != null;
				double change = Math.max(impulseChange, speedChange(level, frame, occupant.position()));
				if (!(damage(change) > 0.0F)) {
					continue;
				}
				boolean ownOnly = occupant instanceof Player passenger && meetsStranger.test(passenger);
				if (rammed && !WeaponRules.mayHurt(level, blame, occupant)) {
					if (!(occupant instanceof Player player) || !WeaponRules.sparesOthers(level) || blame.isCrew(player)) {
						continue;
					}
					rammed = false;
					ownOnly = true;
				}
				float amount = damage(ownOnly ? Math.min(change, MAX_REBOUND * ownSpeed.getAsDouble()) : change);
				if (!(amount > 0.0F)) {
					continue;
				}
				DamageSource source;
				if (rammed) {
					if (blamed == null) {
						ServerPlayer attacker = blame.attacker(level);
						blamed = level.damageSources().source(ModDamageTypes.SHIP_CRASH, attacker, attacker);
					}
					source = blamed;
				} else if (occupant instanceof Player player && foreignRules && WeaponRules.answersForEntities(self.get()) && !self.get().isCrew(player)) {
					// Crash « à soi » d'un groupe conduit par un autre joueur (remorquage, passager) : PvP, et il en répond ; en solo,
					// un accident comme avant l'audit (revue du lot A).
					if (!WeaponRules.mayHurtPhysically(level, self.get(), player)) {
						continue;
					}
					if (foreign == null) {
						ServerPlayer attacker = self.get().attacker(level);
						foreign = level.damageSources().source(ModDamageTypes.SHIP_CRASH, attacker, attacker);
					}
					source = foreign;
				} else {
					if (accident == null) {
						accident = level.damageSources().source(ModDamageTypes.SHIP_CRASH, null, null);
					}
					source = accident;
				}
				occupant.hurtServer(level, source, amount);
			}
		}
	}

	/** {@code |Σ J·n| / M} (m/s) : variation de vitesse du centre de masse du groupe due aux chocs du tick. */
	static double impulseSpeedChange(List<ShipEntity> members, List<ShipImpact> impacts) {
		double mass = 0.0;
		for (ShipEntity member : members) {
			mass += member.getMass();
		}
		if (!(mass > 0.0)) {
			return 0.0;
		}
		Vector3d total = new Vector3d();
		for (ShipImpact impact : impacts) {
			total.add(impact.normal().x * impact.impulse(), impact.normal().y * impact.impulse(), impact.normal().z * impact.impulse());
		}
		return total.length() / mass;
	}

	/** Occupants vivants : passagers assis, joueurs attachés, créatures embarquées (sans doublon). */
	static List<LivingEntity> occupants(ShipEntity ship) {
		Set<LivingEntity> result = new LinkedHashSet<>();
		for (Entity passenger : ship.getPassengers()) {
			if (passenger instanceof LivingEntity living) {
				result.add(living);
			}
		}
		result.addAll(ServerShipAttachments.attachedTo(ship));
		for (Entity carried : CarriedEntities.carriedBy(ship)) {
			if (carried instanceof LivingEntity living) {
				result.add(living);
			}
		}
		return new ArrayList<>(result);
	}

	/**
	 * Variation de vitesse (m/s) au point monde {@code at} due au changement des vitesses du corps {@code body} entre le tick
	 * précédent et ce tick, bras de levier fixe : {@code |(v_N − v_{N−1}) + (ω_N − ω_{N−1}) × (at − x_N)|} ; 0 sans historique du
	 * tick précédent.
	 */
	public static double speedChange(ServerLevel level, ShipEntity body, Vec3 at) {
		ShipPoseHistory.Entry previous = body.poseHistory().entry(level.getGameTime() - 1);
		if (previous == null) {
			return 0.0;
		}
		Vector3dc v = body.getVelocity();
		Vector3dc w = body.getAngularVelocity();
		Vector3dc x = body.getTransform().position();
		Vector3d dw = new Vector3d(w).sub(previous.angularVelocity());
		Vector3d lever = new Vector3d(at.x - x.x(), at.y - x.y(), at.z - x.z());
		return dw.cross(lever).add(v).sub(previous.velocity()).length();
	}
}
