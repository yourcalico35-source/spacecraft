package com.spacecraft.combat;

import com.spacecraft.registry.ModTags;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Recherche de cible d'une tourelle (P9_DESIGN §8.5 ; tourelle gatling et tourelle lance-missiles, §8.13) et ligne de vue.
 * <ul>
 *   <li><b>Candidats</b> : entités vivantes dans la boîte de portée de la tourelle (requête spatiale par recherche, étalée
 *       toutes les {@link WeaponSettings#turretSearchInterval} ticks ; revue finale : plus de parcours de toutes les entités
 *       du niveau ; vanilla ne visite que les sections d'entités existantes de la boîte), filtrées dès la requête (monstres, et
 *       joueurs seulement si la tourelle et le serveur le permettent : les animaux d'un élevage ne sont même pas gardés), hors
 *       tag {@code spacecraft:turret_ignores} ; vaisseaux du niveau.</li>
 *   <li><b>Filtres</b> : monstres ({@link Enemy}) toujours ; joueurs si le serveur le permet
 *       ({@link WeaponSettings#turretsTargetPlayers}) et la tourelle aussi, hors équipage, en survie ou aventure, et blessables
 *       ({@link WeaponRules#mayHurt} : règle {@code pvp}) ; vaisseaux de même, avec un propriétaire non allié et des blocs
 *       que les règles laissent abîmer ({@link WeaponRules#mayDamageShip}).</li>
 *   <li><b>Ligne de vue</b> ({@link #lineOfSight}) : monde sans chargement, et aucun bloc de vaisseau entre la bouche et la
 *       cible, ceux de sa propre construction compris (une tourelle ne tire pas à travers sa coque).</li>
 *   <li><b>Tangage</b> ({@link #reachable}) : une cible plus basse que la butée de la tête ({@link TurretAim#MIN_PITCH}, moins la
 *       tolérance de tir) n'est ni retenue ni gardée, et ne coûte pas de ligne de vue : sinon, un monstre au sol sous une
 *       tourelle perchée, visible mais hors d'atteinte, la tenait en visée à jamais sans tir, devant toute autre cible. Jugé sur
 *       la position de la cible, pas sur le point visé : une forte anticipation vers le bas peut encore laisser la tête en butée
 *       le temps que dure la géométrie.</li>
 *   <li>La plus proche visible l'emporte, dans l'ordre d'un balayage : candidats triés par distance (puis identifiant d'entité,
 *       pour un ordre total), règles évaluées dans cet ordre jusqu'à la cible retenue, au plus {@value #MAX_SIGHT_CHECKS} lignes
 *       de vue par recherche.</li>
 *   <li><b>Cibles masquées</b> ({@link SightMemory}, une par tourelle) : une cible trouvée masquée n'a plus de ligne de vue avant
 *       {@code turretSearchInterval · max(1, d / }{@value #SIGHT_RECHECK_DISTANCE}{@code )} ticks (une ligne de vue coûte en
 *       proportion de sa longueur : le coût amorti d'une cible masquée ne dépend plus de sa distance). Jusqu'à 200 m, rien ne
 *       change (revérifiée à chaque recherche) ; à 900 m, toutes les 45 ticks, le temps de vol d'une balle ; à 2 000 m (tourelle
 *       lance-missiles), toutes les 100 ticks, la moitié du temps de vol d'un missile. Une cible ainsi
 *       écartée ne compte pas dans les {@value #MAX_SIGHT_CHECKS} lignes de vue : la recherche suivante regarde plus loin.</li>
 *   <li><b>Reprise</b> : une recherche à court de lignes de vue retient la dernière vérifiée (distance, identifiant), et la
 *       suivante reprend juste après (puis revient au début) : une cible visible derrière n'importe quel nombre de cibles
 *       masquées plus proches est trouvée en au plus {@code ⌈masquées / }{@value #MAX_SIGHT_CHECKS}{@code ⌉ + 1} recherches.
 *       Sans elle, les premières masquées redevenaient vérifiables avant que les recherches n'aient dépassé les quelques
 *       suivantes (jusqu'à 200 m, l'attente vaut l'intervalle de recherche : jamais plus loin que la sixième). Contrepartie : une
 *       cible plus proche que la reprise, apparue en vue entre-temps, n'est vue qu'au retour au début (au plus autant de
 *       recherches). Une reprise plus vieille que deux intervalles de recherche (tourelle arrêtée, sans énergie) est oubliée.</li>
 *   <li><b>Coût</b> (tourelle réglée à 1 000 m, GameTest {@code TurretRangeGameTests#searchCostAt1000m}, 302 entités vivantes
 *       et 6 vaisseaux chargés jusqu'à 900 m, toutes les cibles masquées ; P9_DESIGN §8.12) : une ligne de vue de 900 m à travers
 *       des chunks chargés coûte 0,04 à 0,06 ms ; une recherche sans mémoire, de 0,01 ms (aucune cible admise) à 0,1 à 0,2 ms
 *       (6 lignes de vue de 900 m) ; 20 tourelles à 1 000 m dans ce pire cas, 0,02 à 0,14 ms par tick (médiane ; 0,41 ms sans la
 *       mémoire des cibles masquées). La recherche garde sa cadence : la mémoire suffit.</li>
 *   <li><b>Limite</b> : rien n'est chargé, ni pour la recherche ni pour la ligne de vue. Une cible hors des chunks chargés côté
 *       serveur (distance de vue autour des joueurs, tickets des vaisseaux en vol) est introuvable, et une cible dont la ligne de
 *       vue traverse un chunk non chargé est masquée.</li>
 * </ul>
 */
public final class TurretTargeting {
	static final int MAX_SIGHT_CHECKS = 6;
	/** Distance (m) par recherche d'attente avant de revérifier une cible trouvée masquée. */
	static final double SIGHT_RECHECK_DISTANCE = 200.0;

	/**
	 * Cibles trouvées masquées récemment par une tourelle (identité de l'entité ou du vaisseau → tick de la prochaine ligne de vue
	 * permise), au plus {@value #MAX_REMEMBERED} ; les échéances passées sont oubliées à chaque recherche, et une échéance plus
	 * lointaine que l'attente à la plus grande portée de toutes les tourelles (2 000 m : 100 ticks) ne masque rien. Thread du
	 * serveur.
	 */
	public static final class SightMemory {
		static final int MAX_REMEMBERED = 64;
		private final Map<Object, Long> until = new IdentityHashMap<>();
		/**
		 * Dernière cible vérifiée par une recherche à court de lignes de vue (la suivante reprend après elle), ou null : la
		 * suivante part de la plus proche.
		 */
		private @Nullable Resume resume;

		boolean masked(Object key, long now) {
			Long tick = until.get(key);
			return tick != null && now < tick && tick - now <= recheckDelay(TurretBlockEntity.LONGEST_RANGE);
		}

		void remember(Object key, long tick) {
			if (until.size() >= MAX_REMEMBERED) {
				until.clear();
			}
			until.put(key, tick);
		}

		/** Oublie les échéances passées (et celles d'un temps revenu en arrière, plus lointaines que l'attente maximale). */
		void prune(long now) {
			long longest = recheckDelay(TurretBlockEntity.LONGEST_RANGE);
			until.values().removeIf(tick -> now >= tick || tick - now > longest);
		}

		/** Oublie tout, reprise comprise (tests : coût d'une recherche sans mémoire). */
		public void clear() {
			until.clear();
			resume = null;
		}

		public int size() {
			return until.size();
		}
	}

	/** Attente (ticks) avant de revérifier une cible trouvée masquée à {@code distance} m : une recherche par 200 m, une au moins. */
	static long recheckDelay(double distance) {
		return (long) Math.ceil(Math.max(1, WeaponSettings.turretSearchInterval) * Math.max(1.0, distance / SIGHT_RECHECK_DISTANCE));
	}

	/** Cible suivie : position visée (monde) et vitesse (m/s). */
	public sealed interface Target permits EntityTarget, ShipTarget {
		Vec3 position();

		Vec3 velocity();

		boolean alive();

		/** Vaisseau visé (ligne de vue : ses blocs ne masquent pas la cible), ou null. */
		@Nullable ShipEntity ship();
	}

	public record EntityTarget(LivingEntity entity) implements Target {
		@Override
		public Vec3 position() {
			return entity.getBoundingBox().getCenter();
		}

		@Override
		public Vec3 velocity() {
			return WeaponGeometry.entityVelocity(entity);
		}

		@Override
		public boolean alive() {
			return entity.isAlive() && !entity.isRemoved();
		}

		@Override
		public @Nullable ShipEntity ship() {
			return null;
		}
	}

	public record ShipTarget(ShipEntity ship) implements Target {
		@Override
		public Vec3 position() {
			return new Vec3(ship.getTransform().position().x(), ship.getTransform().position().y(), ship.getTransform().position().z());
		}

		@Override
		public Vec3 velocity() {
			return new Vec3(ship.getVelocity().x(), ship.getVelocity().y(), ship.getVelocity().z());
		}

		@Override
		public boolean alive() {
			return !ship.isRemoved() && !ship.getStorage().isEmpty();
		}
	}

	private TurretTargeting() {
	}

	/** Candidat d'une recherche : cible, carré de sa distance au pivot et identifiant d'entité (ordre total des égalités). */
	private record Candidate(Target target, double distanceSqr, int id) {
		static final Comparator<Candidate> ORDER = Comparator.comparingDouble(Candidate::distanceSqr).thenComparingInt(Candidate::id);
	}

	/** Point de reprise : dernier candidat vérifié (distance, identifiant) au tick {@code tick}. */
	private record Resume(double distanceSqr, int id, long tick) {
		/** Le candidat vient-il après la reprise dans l'ordre {@link Candidate#ORDER} ? */
		boolean precedes(Candidate candidate) {
			return candidate.distanceSqr() > distanceSqr || candidate.distanceSqr() == distanceSqr && candidate.id() > id;
		}
	}

	/**
	 * Entités vivantes qu'une tourelle peut viser dans la boîte de portée du pivot : requête spatiale bornée à cette boîte
	 * (revue finale : jamais toutes les entités du niveau), filtrée dès la requête (monstres ; joueurs si {@code players}),
	 * hors tag {@code spacecraft:turret_ignores}.
	 */
	private static List<LivingEntity> candidates(ServerLevel level, Vec3 pivot, double range, boolean players) {
		return level.getEntitiesOfClass(LivingEntity.class, new AABB(pivot, pivot).inflate(range),
			living -> (living instanceof Enemy || players && living instanceof Player) && living.isAlive() && !living.isSpectator()
				&& !living.is(ModTags.TURRET_IGNORES));
	}

	/**
	 * La tête peut-elle viser {@code position} depuis le pivot {@code pivot} ({@code up} : haut de la monture, monde, unitaire) ?
	 * Tangage d'au moins {@link TurretAim#MIN_PITCH} moins la tolérance de tir (canon en butée, l'écart reste sous la
	 * tolérance : elle tire encore, comme avant ce filtre) ; le lacet est libre.
	 */
	static boolean reachable(TurretBlockEntity turret, Vec3 pivot, Vec3 up, Vec3 position) {
		Vec3 dir = position.subtract(pivot);
		double length = dir.length();
		if (length < 1.0e-6) {
			return true;
		}
		double lowest = TurretAim.MIN_PITCH - Math.toRadians(turret.profile().fireToleranceDegrees());
		return dir.dot(up) >= Math.sin(lowest) * length;
	}

	/**
	 * La cible est-elle encore admise par les filtres (vivante, à portée, tangage atteignable, règles) ? Sans ligne de vue.
	 * {@code up} : haut de la monture (monde, unitaire).
	 */
	public static boolean stillValid(ServerLevel level, TurretBlockEntity turret, Shooter shooter, Vec3 pivot, Vec3 up, Target target) {
		if (!target.alive() || target.position().distanceToSqr(pivot) > turret.range() * turret.range()
			|| !reachable(turret, pivot, up, target.position())) {
			return false;
		}
		return switch (target) {
			case EntityTarget entity -> admits(level, turret, shooter, entity.entity());
			case ShipTarget ship -> admitsShip(level, turret, shooter, ship.ship());
		};
	}

	private static boolean admits(ServerLevel level, TurretBlockEntity turret, Shooter shooter, LivingEntity entity) {
		if (entity instanceof Player player) {
			// L'équipage (propriétaire, faction, équipe) n'est jamais visé, quel que soit le tir ami : il ne règle que les dégâts.
			return WeaponSettings.turretsTargetPlayers && turret.targetsPlayers() && !player.isCreative() && !player.isSpectator()
				&& !shooter.isCrew(player) && WeaponRules.mayHurt(level, shooter, player);
		}
		return entity instanceof Enemy && WeaponRules.mayHurt(level, shooter, entity);
	}

	private static boolean admitsShip(ServerLevel level, TurretBlockEntity turret, Shooter shooter, ShipEntity ship) {
		return WeaponSettings.turretsTargetShips && turret.targetsShips() && ship.owner() != null && !shooter.excludes(ship)
			&& !shooter.alliedWith(level, ship.owner(), ship.ownerName()) && WeaponRules.mayDamageShip(level, shooter, ship);
	}

	/**
	 * Cible la plus proche visible depuis la bouche {@code muzzle} (pivot {@code pivot}, haut de la monture {@code up} : monde,
	 * unitaire), ou null : candidats à portée triés par distance, puis tangage, règles (filtres, équipage, protections) et ligne
	 * de vue dans cet ordre, au plus {@value #MAX_SIGHT_CHECKS} lignes de vue, à partir de la reprise laissée par la recherche
	 * précédente quand elle en a manqué (la plus proche visible après la reprise, puis depuis le début).
	 */
	public static @Nullable Target find(ServerLevel level, TurretBlockEntity turret, Shooter shooter, Vec3 pivot, Vec3 up, Vec3 muzzle) {
		long now = level.getGameTime();
		SightMemory memory = turret.sightMemory();
		memory.prune(now);
		double range = turret.range();
		double range2 = range * range;
		boolean players = WeaponSettings.turretsTargetPlayers && turret.targetsPlayers();
		List<Candidate> found = new ArrayList<>();
		for (LivingEntity entity : candidates(level, pivot, range, players)) {
			double d2 = entity.getBoundingBox().getCenter().distanceToSqr(pivot);
			if (d2 <= range2) {
				found.add(new Candidate(new EntityTarget(entity), d2, entity.getId()));
			}
		}
		if (WeaponSettings.turretsTargetShips && turret.targetsShips()) {
			for (ShipEntity ship : ShipManager.get(level).ships()) {
				if (!ship.isRemoved()) {
					double d2 = ship.getWorldBounds().distanceToSqr(pivot);
					if (d2 <= range2) {
						found.add(new Candidate(new ShipTarget(ship), d2, ship.getId()));
					}
				}
			}
		}
		Resume resume = memory.resume;
		memory.resume = null;
		if (found.isEmpty()) {
			return null;
		}
		found.sort(Candidate.ORDER);
		// Reprise juste après la dernière cible vérifiée par une recherche à court de lignes de vue, puis retour au début ; une
		// reprise plus vieille que deux intervalles de recherche (tourelle arrêtée entre-temps) est oubliée.
		int start = 0;
		if (resume != null && now >= resume.tick() && now - resume.tick() <= 2L * Math.max(1, WeaponSettings.turretSearchInterval)) {
			while (start < found.size() && !resume.precedes(found.get(start))) {
				start++;
			}
			if (start == found.size()) {
				start = 0;
			}
		}
		int checks = 0;
		Candidate lastChecked = null;
		for (int i = 0; i < found.size(); i++) {
			Candidate candidate = found.get((start + i) % found.size());
			Target target = candidate.target();
			// Tangage d'abord (calcul seul), puis règles, évaluées seulement jusqu'à la cible retenue (souvent l'une des premières).
			if (!reachable(turret, pivot, up, target.position())) {
				continue;
			}
			boolean admitted = switch (target) {
				case EntityTarget entity -> admits(level, turret, shooter, entity.entity());
				case ShipTarget ship -> admitsShip(level, turret, shooter, ship.ship());
			};
			Object key = key(target);
			if (!admitted || memory.masked(key, now)) {
				continue;
			}
			if (checks++ >= MAX_SIGHT_CHECKS) {
				memory.resume = new Resume(lastChecked.distanceSqr(), lastChecked.id(), now);
				return null;
			}
			if (lineOfSight(level, muzzle, target.position(), target.ship())) {
				return target;
			}
			memory.remember(key, now + recheckDelay(Math.sqrt(candidate.distanceSqr())));
			lastChecked = candidate;
		}
		return null;
	}

	/** Identité d'une cible pour la mémoire des cibles masquées. */
	private static Object key(Target target) {
		return switch (target) {
			case EntityTarget entity -> entity.entity();
			case ShipTarget ship -> ship.ship();
		};
	}

	/**
	 * Rien entre {@code from} et {@code to} : aucun bloc du monde (chunk non chargé : masqué), aucun bloc de vaisseau, sauf ceux
	 * du vaisseau visé {@code targetShip}.
	 */
	public static boolean lineOfSight(ServerLevel level, Vec3 from, Vec3 to, @Nullable ShipEntity targetShip) {
		WorldClip.Result world = WorldClip.clip(level, from, to);
		if (world.hit() != null || world.unloaded()) {
			return false;
		}
		ShipManager manager = ShipManager.get(level);
		if (manager.size() == 0) {
			return true;
		}
		AABB segment = new AABB(from, to);
		for (ShipEntity ship : manager.ships()) {
			if (ship == targetShip || ship.isRemoved() || !ship.getWorldBounds().intersects(segment)) {
				continue;
			}
			if (ShipRaycast.clip(ship, from, to) != null) {
				return false;
			}
		}
		return true;
	}
}
