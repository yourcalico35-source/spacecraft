package com.spacecraft.combat;

import com.spacecraft.grid.GridContext;
import com.spacecraft.registry.ModTags;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Recherche de cible d'une tourelle (P9_DESIGN §8.5 ; tourelle gatling et tourelle lance-missiles, §8.13) et ligne de vue.
 * <ul>
 *   <li><b>Candidats</b> : entités vivantes dans la boîte de portée de la tourelle (requête spatiale par recherche, étalée
 *       toutes les {@link WeaponSettings#turretSearchInterval} ticks ; revue finale : plus de parcours de toutes les entités
 *       du niveau ; vanilla ne visite que les sections d'entités existantes de la boîte), filtrées dès la requête (monstres si la
 *       tourelle les vise, et joueurs seulement si la tourelle et le serveur le permettent : les animaux d'un élevage ne sont même pas
 *       gardés ; monstres coupés, aucune créature n'est parcourue), hors tag {@code spacecraft:turret_ignores} ; vaisseaux du niveau.</li>
 *   <li><b>Filtres</b> : monstres ({@link Enemy}) si la tourelle les vise (« Viser les mobs », par défaut) ; joueurs si le serveur le permet
 *       ({@link WeaponSettings#turretsTargetPlayers}) et la tourelle aussi, hors équipage, en survie ou aventure, et blessables
 *       ({@link WeaponRules#mayHurt} : règle {@code pvp}) ; vaisseaux de même, avec un propriétaire non allié et des blocs
 *       que les règles laissent abîmer ({@link WeaponRules#mayDamageShip}).</li>
 *   <li><b>Ligne de vue</b> ({@link #lineOfSight}) : monde sans chargement, et aucun bloc de vaisseau entre la bouche et la
 *       cible, ceux de sa propre construction compris (une tourelle ne tire pas à travers sa coque).</li>
 *   <li><b>Point visé et tangage</b> ({@link #aimPoint}) : le centre de la cible ; s'il est sous le tir le plus bas de la tourelle
 *       ({@link TurretBlockEntity#lowestPitch} : butée basse moins la tolérance de tir), le point où ce tir traverse la boîte de
 *       l'entité (petit monstre collé au socle). Une cible qu'il manque n'est pas retenue, et ne coûte pas de ligne de vue : sinon, un
 *       monstre au sol sous une tourelle perchée, visible mais hors d'atteinte, la tenait en visée à jamais sans tir, devant toute autre
 *       cible. Jugé là où est la cible, puis là où le tir la rejoindrait ({@link TurretBlockEntity#drift}), le corps entier déplacé : un
 *       monstre qui approche se vise plus haut, tant que son corps dépasse.</li>
 *   <li><b>Rang</b> ({@link Reach}) : une cible dont le centre est au-dessus de la butée passe toujours devant celle dont seul le haut du
 *       corps dépasse, et toutes deux devant celle que le tir manquerait. Suivie, la première n'est jamais quittée pour une autre ; les
 *       suivantes le sont à la recherche qui trouve mieux. Seule, une cible trop basse reste suivie, la tête prête à tirer.</li>
 *   <li>À rang égal, la plus proche visible l'emporte, dans l'ordre d'un balayage : candidats triés par distance (puis identifiant d'entité,
 *       pour un ordre total), règles évaluées dans cet ordre jusqu'à la cible retenue ; au plus {@value #MAX_SIGHT_CHECKS} cibles
 *       dont la vue est vérifiée par recherche. Chacune coûte une ligne de vue ; pour la tourelle lance-missiles de 3 × 3 × 3 cases,
 *       deux d'ordinaire (l'axe, un tube) et sept au plus, quand l'axe voit la cible et que ses tubes sont bouchés.</li>
 *   <li><b>Cibles masquées</b> ({@link SightMemory}, une par tourelle) : une cible trouvée masquée n'a plus de ligne de vue avant
 *       {@code turretSearchInterval · max(1, d / }{@value #SIGHT_RECHECK_DISTANCE}{@code )} ticks (une ligne de vue coûte en
 *       proportion de sa longueur : le coût amorti d'une cible masquée ne dépend plus de sa distance). Jusqu'à 200 m, rien ne
 *       change (revérifiée à chaque recherche) ; à 900 m, toutes les 45 ticks, le temps de vol d'une balle ; à 2 000 m (tourelle
 *       lance-missiles), toutes les 100 ticks, la moitié du temps de vol d'un missile. Une cible ainsi
 *       écartée ne compte pas dans les {@value #MAX_SIGHT_CHECKS} cibles vérifiées : la recherche suivante regarde plus loin.</li>
 *   <li><b>Reprise</b> : une recherche qui a vérifié toutes les cibles permises retient la dernière vérifiée (distance, identifiant), et la
 *       suivante reprend juste après (puis revient au début) : une cible visible derrière n'importe quel nombre de cibles
 *       masquées plus proches est trouvée en au plus {@code ⌈masquées / }{@value #MAX_SIGHT_CHECKS}{@code ⌉ + 1} recherches.
 *       Sans elle, les premières masquées redevenaient vérifiables avant que les recherches n'aient dépassé les quelques
 *       suivantes (jusqu'à 200 m, l'attente vaut l'intervalle de recherche : jamais plus loin que la sixième). Contrepartie : une
 *       cible plus proche que la reprise, apparue en vue entre-temps, n'est vue qu'au retour au début (au plus autant de
 *       recherches). Une reprise plus vieille que deux intervalles de recherche (tourelle arrêtée, sans énergie) est oubliée.</li>
 *   <li><b>Coût</b> (tourelle réglée à 1 000 m, GameTest {@code TurretRangeGameTests#searchCostAt1000m}, 302 entités vivantes
 *       et 6 vaisseaux chargés jusqu'à 900 m, toutes les cibles masquées ; P9_DESIGN §8.12) : une ligne de vue de 900 m à travers
 *       des chunks chargés coûte 0,02 à 0,04 ms ; une recherche sans mémoire, de 0,01 ms (aucune cible admise) à 0,1 à 0,2 ms
 *       (6 lignes de vue de 900 m) ; 20 tourelles à 1 000 m dans ce pire cas, 0,04 à 0,19 ms par tick (médiane ; 0,41 ms sans la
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

		Level level();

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
		public Level level() {
			return entity.level();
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

		@Override
		public Level level() {
			return ship.level();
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
	 * (revue finale : jamais toutes les entités du niveau), filtrée dès la requête (monstres si {@code mobs} ; joueurs si
	 * {@code players}), hors tag {@code spacecraft:turret_ignores}. Sans les monstres, les sections d'entités ne donnent que leurs joueurs ;
	 * sans les uns ni les autres, aucune requête.
	 */
	private static List<? extends LivingEntity> candidates(ServerLevel level, Vec3 pivot, double range, boolean mobs, boolean players) {
		if (!mobs && !players) {
			return List.of();
		}
		Class<? extends LivingEntity> searched = mobs ? LivingEntity.class : Player.class;
		return level.getEntitiesOfClass(searched, new AABB(pivot, pivot).inflate(range),
			living -> (mobs && living instanceof Enemy || players && living instanceof Player) && living.isAlive() && !living.isSpectator()
				&& !living.is(ModTags.TURRET_IGNORES));
	}

	/**
	 * Point (monde) que la tourelle peut viser sur {@code target} depuis le pivot {@code pivot} ({@code up} : haut de la monture, monde,
	 * unitaire), ou null : son centre, ou ce que le tir le plus bas ({@link TurretBlockEntity#lowestPitch}) traverse de la boîte de
	 * l'entité, à la marge d'impact près ({@link TurretAim#aimPoint}). Un vaisseau n'est visé qu'en son centre. Le lacet est libre.
	 * {@code drift} : déplacement de la cible d'ici là ({@link TurretBlockEntity#drift} : où le tir la rejoint ; nul : où elle est).
	 */
	static @Nullable Vec3 aimPoint(TurretBlockEntity turret, Vec3 pivot, Vec3 up, Target target, Vec3 drift) {
		AABB box = target instanceof EntityTarget entity ? entity.entity().getBoundingBox().inflate(BulletSystem.HIT_MARGIN).move(drift) : null;
		return TurretAim.aimPoint(pivot, up, turret.lowestPitch(), target.position().add(drift), box);
	}

	/** Ce que le tir peut d'une cible, du mieux au pire. */
	enum Reach {
		/** La toucher, son centre au-dessus de la butée. */
		CENTER,
		/** Toucher le haut de son corps : son centre est sous la butée. */
		BODY,
		/** Rien : il la rejoindrait trop bas. La tête la suit. */
		NONE
	}

	/**
	 * {@code own}, {@code velocity} : vitesses de la cible et de la tourelle (monde, m/s). La vitesse verticale d'une entité soumise à la
	 * gravité n'est pas prolongée : sa chute s'arrête au sol, et un monstre qui saute ou descend une marche ne passe pas sous la butée pour
	 * autant.
	 */
	static Reach reach(TurretBlockEntity turret, Vec3 pivot, Vec3 up, Target target, Vec3 own, Vec3 velocity) {
		if (target instanceof EntityTarget entity && !entity.entity().isNoGravity()) {
			own = new Vec3(own.x, 0.0, own.z);
		}
		if (aimPoint(turret, pivot, up, target, turret.drift(pivot, own.subtract(velocity), target)) == null) {
			return Reach.NONE;
		}
		return TurretAim.aimPoint(pivot, up, turret.lowestPitch(), target.position(), null) == null ? Reach.BODY : Reach.CENTER;
	}

	/**
	 * La cible est-elle admise ({@link #allowed}), et assez haute là où elle est pour que la tourelle la vise ? Sans ligne de vue.
	 * {@code up} : haut de la monture (monde, unitaire).
	 */
	public static boolean stillValid(ServerLevel level, TurretBlockEntity turret, Shooter shooter, Vec3 pivot, Vec3 up, Target target) {
		return aimPoint(turret, pivot, up, target, Vec3.ZERO) != null && allowed(level, turret, shooter, pivot, target);
	}

	/**
	 * Carré de la distance qui compte pour la portée, la même pour prendre une cible et pour la garder : au centre d'une entité, à la coque
	 * d'un vaisseau.
	 */
	private static double distanceSqr(Target target, Vec3 pivot) {
		return target instanceof ShipTarget ship ? ship.ship().getWorldBounds().distanceToSqr(pivot) : target.position().distanceToSqr(pivot);
	}

	/** Vivante, dans le niveau de la tourelle, à portée, admise par les filtres et les règles. */
	static boolean allowed(ServerLevel level, TurretBlockEntity turret, Shooter shooter, Vec3 pivot, Target target) {
		if (!target.alive() || target.level() != level || distanceSqr(target, pivot) > turret.range() * turret.range()) {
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
		return entity instanceof Enemy && turret.targetsMobs() && WeaponRules.mayHurt(level, shooter, entity);
	}

	private static boolean admitsShip(ServerLevel level, TurretBlockEntity turret, Shooter shooter, ShipEntity ship) {
		return WeaponSettings.turretsTargetShips && turret.targetsShips() && ship.owner() != null && !shooter.excludes(ship)
			&& !shooter.alliedWith(level, ship.owner(), ship.ownerName()) && WeaponRules.mayDamageShip(level, shooter, ship);
	}

	/**
	 * Cible la plus proche visible depuis la bouche {@code muzzle} (pivot {@code pivot}, haut de la monture {@code up} : monde,
	 * unitaire), ou null : candidats à portée triés par distance, puis tangage, règles (filtres, équipage, protections) et ligne
	 * de vue dans cet ordre, au plus {@value #MAX_SIGHT_CHECKS} cibles vérifiées, à partir de la reprise laissée par la recherche
	 * précédente quand elle s'est arrêtée là (la plus proche visible après la reprise, puis depuis le début). Une cible dont le
	 * centre est sous la butée passe après toutes les autres, une que le tir manquerait en dernier ({@link Reach}).
	 */
	public static @Nullable Target find(ServerLevel level, TurretBlockEntity turret, Shooter shooter, Vec3 pivot, Vec3 up, Vec3 muzzle) {
		GridContext context = turret.gridContext();
		Vec3 velocity = context == null ? Vec3.ZERO : WeaponGeometry.pointVelocity(context, turret.pivot());
		return find(level, turret, shooter, pivot, up, velocity, (target, point) -> lineOfSight(level, muzzle, point, target.ship()), null, Reach.NONE);
	}

	/**
	 * Comme {@link #find(ServerLevel, TurretBlockEntity, Shooter, Vec3, Vec3, Vec3)}, la tourelle allant à {@code velocity} (monde, m/s) et la
	 * vue d'une cible, au point d'elle que le tir viserait, étant jugée par {@code sight}. {@code except} : cible déjà suivie, laissée de
	 * côté. {@code worst} : le pire qu'une cible rendue puisse être ; {@link Reach#NONE}, à défaut d'une cible à tirer, la plus proche en
	 * vue que la tête peut suivre en attendant.
	 */
	static @Nullable Target find(ServerLevel level, TurretBlockEntity turret, Shooter shooter, Vec3 pivot, Vec3 up, Vec3 velocity,
		BiPredicate<Target, Vec3> sight, @Nullable Target except, Reach worst) {
		long now = level.getGameTime();
		SightMemory memory = turret.sightMemory();
		memory.prune(now);
		double range = turret.range();
		double range2 = range * range;
		boolean players = WeaponSettings.turretsTargetPlayers && turret.targetsPlayers();
		List<Candidate> found = new ArrayList<>();
		for (LivingEntity entity : candidates(level, pivot, range, turret.targetsMobs(), players)) {
			Target target = new EntityTarget(entity);
			double d2 = distanceSqr(target, pivot);
			if (d2 <= range2) {
				found.add(new Candidate(target, d2, entity.getId()));
			}
		}
		if (WeaponSettings.turretsTargetShips && turret.targetsShips()) {
			for (ShipEntity ship : ShipManager.get(level).ships()) {
				if (!ship.isRemoved()) {
					Target target = new ShipTarget(ship);
					double d2 = distanceSqr(target, pivot);
					if (d2 <= range2) {
						found.add(new Candidate(target, d2, ship.getId()));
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
		Target body = null;
		Candidate waiting = null;
		for (int i = 0; i < found.size(); i++) {
			Candidate candidate = found.get((start + i) % found.size());
			Target target = candidate.target();
			Object key = key(target);
			if (target.equals(except) || memory.masked(key, now)) {
				continue;
			}
			// Tangage d'abord (calcul seul), puis règles, évaluées seulement jusqu'à la cible retenue (souvent l'une des premières).
			Vec3 at = aimPoint(turret, pivot, up, target, Vec3.ZERO);
			if (at == null) {
				continue;
			}
			Reach reach = reach(turret, pivot, up, target, target.velocity(), velocity);
			if (reach.compareTo(worst) > 0 || reach != Reach.CENTER && body != null || reach == Reach.NONE && waiting != null) {
				continue;
			}
			boolean admitted = switch (target) {
				case EntityTarget entity -> admits(level, turret, shooter, entity.entity());
				case ShipTarget ship -> admitsShip(level, turret, shooter, ship.ship());
			};
			if (!admitted) {
				continue;
			}
			if (reach == Reach.NONE) {
				waiting = candidate;
				continue;
			}
			if (checks++ >= MAX_SIGHT_CHECKS) {
				memory.resume = new Resume(lastChecked.distanceSqr(), lastChecked.id(), now);
				break;
			}
			lastChecked = candidate;
			if (!sight.test(target, at)) {
				memory.remember(key, now + recheckDelay(Math.sqrt(candidate.distanceSqr())));
			} else if (reach == Reach.CENTER) {
				return target;
			} else {
				body = target;
			}
		}
		if (body != null || waiting == null) {
			return body;
		}
		if (sight.test(waiting.target(), aimPoint(turret, pivot, up, waiting.target(), Vec3.ZERO))) {
			return waiting.target();
		}
		memory.remember(key(waiting.target()), now + recheckDelay(Math.sqrt(waiting.distanceSqr())));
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
