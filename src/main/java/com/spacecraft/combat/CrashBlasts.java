package com.spacecraft.combat;

import com.spacecraft.content.block.Constructible;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.ExplosionDamage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.shield.ShieldGuard;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Blocs volatils détruits par un choc, une arme ou une flamme (COLLISION_DAMAGE.md §2.7, docs/REACTOR_EXPLOSION_DESIGN.md) : ils
 * explosent après les dégâts qui les ont détruits.
 * <ul>
 *   <li><b>Volatils</b> ({@link Kind}) : réservoir d'hydrogène rempli à au moins {@value #MIN_FILL} (rayon
 *       {@code 1,5 + 4,5 × remplissage}, 6 plein : {@link #hydrogenRadius}) ; lance-missiles ou tourelle lance-missiles chargés
 *       (toute arme qui tire des missiles : rayon {@code min(5, 3 + 0,5 × missiles)}) ; réacteur allumé chargé d'uranium, même hors
 *       service ({@link #reactorArmed}, règle de jeu {@code spacecraft:reactor_explosions} : rayon en racine cubique de sa charge,
 *       {@link #reactorRadius}, 8 à 12 pour le petit, 13 à 16 pour le grand). Ni les réservoirs d'oxygène, ni les batteries, ni un
 *       réacteur éteint ou sans uranium n'explosent. Le contenu d'un bloc qui explose est consommé ({@link #consume}) : il n'est pas
 *       lâché en plus (l'uranium d'un réacteur disparaît).</li>
 *   <li><b>Armement</b> ({@link #prepare}, {@link #prepareBreaking}) : juste avant les dégâts qui détruisent le bloc, case ramenée à
 *       son propriétaire (bloc de plusieurs cases), explosion réservée dans le plafond de la file, centre d'empreinte, contenu
 *       consommé ; l'appelant pousse l'explosion dans la file si le bloc est bien détruit.</li>
 *   <li><b>Plafond</b> : {@value #MAX_BLASTS} explosions de réservoirs et de lance-missiles par choc ou par chaîne (file tenue par le
 *       choc ou la chaîne, {@link BlastQueue}), compteur séparé de {@code maxReactorBlastsPerChain} pour les réacteurs ; au-delà, un
 *       réservoir ou un lance-missiles est détruit sans exploser et lâche son contenu comme tout bloc, un réacteur ne fait qu'un
 *       « pschitt » (uranium consommé).</li>
 *   <li><b>Exécution</b> ({@link #explode}) : lance-missiles tout de suite ({@link #explodeNow}) ; réservoirs et réacteurs remis à
 *       {@link BlastJobs}, qui fait la détonation en fin de tick et répartit les dégâts (grille et terrain) en tranches sur les ticks
 *       suivants.</li>
 *   <li><b>Blocs de vaisseau</b> de la sphère : {@link ExplosionDamage#points} (même conversion qu'une explosion vanilla :
 *       {@code 125·r} au centre, portée {@link ExplosionDamage#reach}), récupération d'explosion. Le vaisseau accidenté et son
 *       éperonneur sont toujours abîmés, comme le vaisseau qui porte le volatil ; un autre vaisseau, selon les règles des armes avec
 *       le responsable pour tireur pour un réservoir ou un lance-missiles ({@link WeaponRules#mayDamageShip}), selon les seules
 *       règles physiques pour un réacteur (D3 : alliés et construction du responsable compris, responsable tenu de répondre de ses
 *       actes, protection du serveur coopératif) ; protections du monde bloc par bloc.</li>
 *   <li><b>Blocs constructibles du monde</b> (stations), chunks chargés : responsable tenu de répondre de ses actes
 *       ({@link WeaponRules#accountable}) et protections du monde ({@link Shooter#mayBreakAt}).</li>
 *   <li><b>Terrain</b> : réservoirs et réacteurs le creusent ({@link BlastJobs}, règle de jeu
 *       {@code spacecraft:volatile_terrain_damage}, responsable tenu de répondre de ses actes, protections du monde par position) :
 *       positions capturées par leur explosion vanilla (résistance vanilla), cassées comme par une TNT dans les tranches, objets
 *       regroupés et bornés ; les lance-missiles le laissent intact.</li>
 *   <li><b>Entités, son, particules</b> : explosion vanilla {@code ExplosionInteraction.NONE} de rayon r, ou du rayon que
 *       permettent les chunks chargés pour un réservoir ou un réacteur (dégâts et recul vanilla, aucun bloc cassé par vanilla ; le
 *       crochet C5 ignore une explosion {@code KEEP} ; objets au sol épargnés, pour garder la récupération et les contenus), causée
 *       par le pilote responsable connecté (règle PvP vanilla) ; réacteur : émetteurs, éclairs, fumée et grondement vanilla.</li>
 * </ul>
 */
public final class CrashBlasts {
	/** Explosions de réservoirs et de lance-missiles au plus par choc ou par chaîne (chaîne comprise). */
	public static final int MAX_BLASTS = 16;
	/** Remplissage minimal d'un réservoir d'hydrogène pour qu'il explose. */
	public static final double MIN_FILL = 0.05;
	/** Lingots d'uranium par emplacement de réacteur (pile pleine) : la capacité d'un réacteur vaut {@code emplacements × 64}. */
	public static final int INGOTS_PER_SLOT = 64;
	/** Explosions déclenchées depuis le démarrage (tests, débogage). */
	private static long detonated;
	/** Dernières explosions, au moment de leur détonation (tests : plusieurs tests explosent en même temps). */
	private static final ArrayDeque<Blast> RECENT = new ArrayDeque<>();
	private static final int RECENT_MAX = 64;

	private CrashBlasts() {
	}

	/** Genre de bloc volatil : plafond, exécution et règles de dégâts. */
	public enum Kind {
		/** Réservoir d'hydrogène : explosion différée ({@link BlastJobs}), règles des armes pour les tiers. */
		HYDROGEN,
		/** Lance-missiles ou tourelle lance-missiles chargés : explosion immédiate ({@link #explodeNow}), terrain intact. */
		MISSILES,
		/** Réacteur en marche chargé d'uranium : explosion différée ({@link BlastJobs}), compteur de chaîne séparé. */
		REACTOR
	}

	/**
	 * Explosion à venir : centre (monde) et rayon, genre, vaisseau porteur du bloc ({@code carrier}, null dans le monde) et centre en
	 * coordonnées de sa grille ({@code localCenter}, null dans le monde) : la détonation, plus tard, part de la position du porteur à
	 * ce moment-là. {@code owner}, {@code ownerName} : propriétaire du bloc qui saute ({@link GridOwners} : propriétaire du vaisseau
	 * porteur, poseur du bloc de station), ou null ; il filtre les entités d'une explosion dont le responsable n'en répond pas
	 * (déclencheur naturel, audit de sécurité du 2026-12-05, 4.C1 ; {@code BlastJobs#entityFilter}).
	 */
	public record Blast(Vec3 center, float radius, Kind kind, @Nullable ShipEntity carrier, @Nullable Vec3 localCenter, @Nullable UUID owner,
		@Nullable String ownerName) {
		/** Même explosion, centre monde {@code at} (détonation). */
		Blast at(Vec3 at) {
			return new Blast(at, radius, kind, carrier, localCenter, owner, ownerName);
		}
	}

	/**
	 * File des explosions d'un choc ou d'une chaîne : réservation dans son plafond, puis ajout de l'explosion. Les compteurs restent à
	 * la file même une fois vidée (une chaîne différée y réserve encore ses explosions plusieurs ticks plus tard).
	 */
	public interface BlastQueue {
		/** Réserve une explosion du genre {@code kind} dans le plafond de la file ; faux s'il est atteint. */
		boolean tryReserve(Kind kind);

		void push(Blast blast);

		/**
		 * Armes coupées, celui qui répond des explosions de la file envers le seul vaisseau accidenté, à la place de leur responsable : ce
		 * vaisseau n'est plus épargné par les suites d'un éperonnage ancien ({@code GridDamage}). Null : le responsable, comme pour tous.
		 */
		default @Nullable Shooter answersForOrigin() {
			return null;
		}
	}

	/**
	 * Plafonds d'une file : {@value #MAX_BLASTS} explosions de réservoirs et de lance-missiles en commun, et
	 * {@link ConstructionSettings#maxReactorBlastsPerChain} explosions de réacteurs à part.
	 */
	public static final class BlastBudget {
		private int shared;
		private int reactors;

		public boolean tryReserve(Kind kind) {
			if (kind == Kind.REACTOR) {
				if (reactors >= ConstructionSettings.maxReactorBlastsPerChain) {
					return false;
				}
				reactors++;
				return true;
			}
			if (shared >= MAX_BLASTS) {
				return false;
			}
			shared++;
			return true;
		}
	}

	/** Genre de volatil du bloc, ou null s'il n'en est pas un (lecture seule ; son rayon dit s'il est armé). */
	public static @Nullable Kind kindOf(@Nullable BlockEntity blockEntity) {
		if (blockEntity instanceof GasTankBlockEntity tank && tank.gas() == GasType.HYDROGEN) {
			return Kind.HYDROGEN;
		}
		if (blockEntity instanceof AbstractWeaponBlockEntity weapon && weapon.kind().firesMissiles()) {
			return Kind.MISSILES;
		}
		if (blockEntity instanceof ReactorBlockEntity) {
			return Kind.REACTOR;
		}
		return null;
	}

	/**
	 * Le réacteur explose-t-il s'il est détruit maintenant (D1) : règle de jeu {@code spacecraft:reactor_explosions} vraie dans son
	 * niveau, allumé (même hors service : sous son seuil critique, il explose encore) et chargé (lingots entiers ou lingot entamé).
	 * Une block entity hébergée à bord d'un vaisseau a le niveau du vaisseau ({@code ShipBlockEntityHost}). Lecture seule.
	 */
	public static boolean reactorArmed(ReactorBlockEntity reactor) {
		return reactor.getLevel() instanceof ServerLevel level && level.getGameRules().get(BlastJobs.REACTOR_EXPLOSIONS) && reactor.isEnabled()
			&& (reactor.ingots() > 0 || reactor.fuelMWh() > 0.0);
	}

	/** Charge du réacteur en lingots (D2) : lingots entiers plus le lingot entamé ({@code fuelMWh / URANIUM_INGOT_MWH}). */
	public static double reactorUnits(ReactorBlockEntity reactor) {
		return reactor.ingots() + reactor.fuelMWh() / BlockDefinitions.URANIUM_INGOT_MWH;
	}

	/**
	 * Rayon d'explosion du bloc s'il est détruit maintenant (0 s'il n'est pas volatil, ou pas armé) ; lecture seule, avant sa
	 * destruction.
	 */
	public static float blastRadius(@Nullable BlockEntity blockEntity) {
		if (blockEntity instanceof GasTankBlockEntity tank && tank.gas() == GasType.HYDROGEN && tank.capacity() > 0.0) {
			return hydrogenRadius(tank.litres() / tank.capacity());
		}
		if (blockEntity instanceof AbstractWeaponBlockEntity weapon && weapon.kind().firesMissiles()) {
			int missiles = weapon.availableRounds();
			return missiles > 0 ? (float) Math.min(5.0, 3.0 + 0.5 * missiles) : 0.0F;
		}
		if (blockEntity instanceof ReactorBlockEntity reactor) {
			if (!reactorArmed(reactor)) {
				return 0.0F;
			}
			BlockDefinitions.ReactorDefinition definition = reactor.definition();
			return reactorRadius(reactorUnits(reactor), definition.slots(), definition.blastMinRadius(), definition.blastMaxRadius());
		}
		return 0.0F;
	}

	/**
	 * Rayon d'explosion d'un réservoir d'hydrogène rempli à {@code fill} (0 à 1) :
	 * {@code hydrogenBlastBase + hydrogenBlastSpan × min(1, remplissage)} (1,725 à 5 %, 3,75 à moitié, 6 plein) ; 0 sous
	 * {@value #MIN_FILL}. Pur.
	 */
	public static float hydrogenRadius(double fill) {
		if (!(fill >= MIN_FILL)) {
			return 0.0F;
		}
		return (float) (ConstructionSettings.hydrogenBlastBase + ConstructionSettings.hydrogenBlastSpan * Math.min(1.0, fill));
	}

	/**
	 * Rayon d'explosion d'un réacteur chargé de {@code units} lingots (lingots entiers plus combustible entamé, en lingots), de
	 * capacité {@code slots × 64} lingots : loi en racine cubique (le rayon suit la racine cubique de l'énergie, comme un équivalent
	 * TNT), {@code rMin + (rMax − rMin) · ∛((N − 1)/(C − 1))}, plafonnée à {@code rMax} au-delà de la capacité ; moins d'un lingot
	 * (combustible entamé seul) donne {@code rMin}. Pur ; l'appelant vérifie que le réacteur est armé.
	 */
	public static float reactorRadius(double units, int slots, double rMin, double rMax) {
		double capacity = slots * (double) INGOTS_PER_SLOT;
		if (!(units > 1.0) || !(capacity > 1.0)) {
			return (float) rMin;
		}
		double fraction = Math.min(1.0, (units - 1.0) / (capacity - 1.0));
		return (float) (rMin + (rMax - rMin) * Math.cbrt(fraction));
	}

	/**
	 * Rayon d'explosion du bloc, son contenu volatil (hydrogène, missiles, uranium et lingot entamé d'un réacteur) étant consommé par
	 * l'explosion : à appeler juste avant de détruire le bloc, une fois l'explosion réservée (ou refusée, pour le « pschitt » d'un
	 * réacteur) ; sinon le contenu serait lâché en plus de l'explosion.
	 */
	public static float consume(@Nullable BlockEntity blockEntity) {
		float radius = blastRadius(blockEntity);
		if (radius > 0.0F) {
			if (blockEntity instanceof GasTankBlockEntity tank) {
				tank.setGasAmount(GasType.HYDROGEN, 0.0);
			} else if (blockEntity instanceof AbstractWeaponBlockEntity weapon) {
				weapon.consumeAmmunition();
			} else if (blockEntity instanceof ReactorBlockEntity reactor) {
				reactor.clearContent();
				reactor.setFuelMWh(0.0);
				reactor.setChanged();
			}
		}
		return radius;
	}

	/**
	 * Arme le bloc volatil {@code pos} de la grille {@code context} s'il cède à {@code points} : à appeler juste avant
	 * {@code ConstructionService.damage}. Case ramenée à son propriétaire (bloc de plusieurs cases touché par une case secondaire),
	 * explosion réservée dans le plafond de {@code queue} (créée seulement s'il le faut), centre d'empreinte calculé avant la
	 * destruction, contenu consommé. {@code reactorsOnly} : seuls les réacteurs sont armés (sites où les réservoirs et les
	 * lance-missiles n'explosaient pas). Plafond atteint : un réacteur fait un « pschitt » (uranium consommé, sans explosion), un autre
	 * volatil n'est pas armé et lâche son contenu comme tout bloc. Null si rien n'est armé ; sinon, l'appelant pousse l'explosion
	 * dans {@code queue} si le bloc a bien été détruit.
	 */
	public static @Nullable Blast prepare(GridContext context, BlockPos pos, float points, Supplier<? extends BlastQueue> queue,
		boolean reactorsOnly) {
		return arm(context, pos, points, false, queue, reactorsOnly);
	}

	/** Comme {@link #prepare}, la destruction du bloc étant déjà décidée (propagation d'un choc). */
	public static @Nullable Blast prepareBreaking(GridContext context, BlockPos pos, Supplier<? extends BlastQueue> queue, boolean reactorsOnly) {
		return arm(context, pos, 0.0F, true, queue, reactorsOnly);
	}

	private static @Nullable Blast arm(GridContext context, BlockPos pos, float points, boolean breaking, Supplier<? extends BlastQueue> queue,
		boolean reactorsOnly) {
		if (!(context.level() instanceof ServerLevel level)) {
			return null;
		}
		BlockPos main = MultiCellBlock.owner(context, pos);
		BlockEntity blockEntity = context.getBlockEntity(main);
		Kind kind = kindOf(blockEntity);
		if (kind == null || reactorsOnly && kind != Kind.REACTOR) {
			return null;
		}
		float radius = blastRadius(blockEntity);
		if (!(radius > 0.0F)) {
			return null;
		}
		if (!breaking) {
			ConstructionState state = ConstructionService.read(context, main);
			// Même comparaison que la destruction (ConstructionRules.damage) : sinon, entre intégrité − EPSILON et l'intégrité, le
			// bloc serait détruit sans être armé, et son contenu (l'uranium) tomberait.
			if (state == null || !ConstructionRules.destroys(state, points)) {
				return null;
			}
		}
		Vec3 local = footprintCenter(context, main);
		Vec3 world = context.toWorld(local);
		if (!queue.get().tryReserve(kind)) {
			if (kind == Kind.REACTOR) {
				consume(blockEntity);
				BlastJobs.fizzle(level, world);
			}
			return null;
		}
		consume(blockEntity);
		ShipEntity carrier = context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
		SEBlockEntity placed = blockEntity instanceof SEBlockEntity se ? se : null;
		return new Blast(world, radius, kind, carrier, carrier == null ? null : local, GridOwners.ownerOf(context, placed),
			GridOwners.ownerNameOf(context, placed));
	}

	/**
	 * Centre de l'empreinte du bloc dont la case principale est {@code main}, en coordonnées de grille : moyenne des centres de la case
	 * principale et de ses cases secondaires prévues ({@link MultiCellBlock#secondaries}) ; centre de la case pour un bloc d'une case.
	 */
	public static Vec3 footprintCenter(GridContext context, BlockPos main) {
		List<MultiCellBlock.Cell> cells = MultiCellBlock.secondaries(context.getBlockState(main), main);
		double x = main.getX() + 0.5;
		double y = main.getY() + 0.5;
		double z = main.getZ() + 0.5;
		for (MultiCellBlock.Cell cell : cells) {
			x += cell.pos().getX() + 0.5;
			y += cell.pos().getY() + 0.5;
			z += cell.pos().getZ() + 0.5;
		}
		int count = cells.size() + 1;
		return new Vec3(x / count, y / count, z / count);
	}

	/** Explosions déclenchées depuis le démarrage du serveur (tests). */
	public static long detonated() {
		return detonated;
	}

	/** Plus récente explosion de bloc volatil à moins de {@code range} de {@code near}, centre de sa détonation (tests), ou null. */
	public static @Nullable Blast recentNear(Vec3 near, double range) {
		Blast best = null;
		for (Blast blast : RECENT) {
			if (blast.center().distanceTo(near) <= range) {
				best = blast;
			}
		}
		return best;
	}

	/** Nombre des dernières explosions de bloc volatil à moins de {@code range} de {@code near} (tests : « une seule explosion »). */
	public static int recentCountNear(Vec3 near, double range) {
		int count = 0;
		for (Blast blast : RECENT) {
			if (blast.center().distanceTo(near) <= range) {
				count++;
			}
		}
		return count;
	}

	/** Centre de la plus récente explosion de bloc volatil à moins de {@code range} de {@code near} (tests), ou null. */
	public static @Nullable Vec3 recentCenterNear(Vec3 near, double range) {
		Blast blast = recentNear(near, range);
		return blast == null ? null : blast.center();
	}

	/**
	 * Note une détonation (compteur, dernières explosions), au moment où elle a lieu, centre de la détonation. Les dernières
	 * explosions sont gardées sans porteur ni centre local : elles ne retiennent aucun vaisseau.
	 */
	static void recordDetonation(Blast blast) {
		detonated++;
		if (RECENT.size() >= RECENT_MAX) {
			RECENT.removeFirst();
		}
		RECENT.addLast(new Blast(blast.center(), blast.radius(), blast.kind(), null, null, blast.owner(), blast.ownerName()));
	}

	/** Oublie les dernières explosions (arrêt du serveur, {@link BlastJobs#initialize}). */
	static void clearRecent() {
		RECENT.clear();
	}

	/**
	 * Fait exploser {@code blast}. {@code origin} : vaisseau accidenté ; {@code rammer} : son éperonneur (null : aucun), tous deux
	 * abîmés sans autre règle, sauf épargnés, armes coupées ({@link BlastJobs#spared}) ; {@code shooter} : responsable des dégâts aux
	 * tiers ; {@code queue} : file du choc, dont le plafond compte les blocs volatils que cette explosion détruit. Bloc
	 * volatil détruit par une arme ({@link WeaponBlasts}) : {@code origin} et {@code rammer} nuls, tous les vaisseaux relèvent des
	 * règles des armes avec le tireur. Lance-missiles : tout de suite ({@link #explodeNow}) ; réservoir ou réacteur : remis à
	 * {@link BlastJobs} (détonation en fin de tick, dégâts en tranches).
	 */
	public static void explode(ServerLevel level, @Nullable ShipEntity origin, @Nullable ShipEntity rammer, Shooter shooter, Blast blast,
		BlastQueue queue) {
		if (blast.kind() == Kind.MISSILES) {
			explodeNow(level, origin, rammer, shooter, blast, queue);
		} else {
			BlastJobs.submit(level, origin, rammer, shooter, blast, queue);
		}
	}

	/**
	 * Explosion immédiate d'un lance-missiles (comportement d'avant les explosions différées) : dégâts des vaisseaux et des stations
	 * de la sphère dans le tick, volatils détruits ajoutés à {@code queue}, puis explosion vanilla sans effet sur les blocs ni sur les
	 * objets au sol ({@link BlastJobs#sparingItems}, comme les explosions différées).
	 */
	static void explodeNow(ServerLevel level, @Nullable ShipEntity origin, @Nullable ShipEntity rammer, Shooter shooter, Blast blast,
		BlastQueue queue) {
		recordDetonation(blast);
		Shooter liable = BlastJobs.liable(level, shooter, blast);
		Vec3 center = blast.center();
		double radius = blast.radius();
		double reach = ExplosionDamage.reach(radius);
		AABB box = new AABB(center, center).inflate(reach);
		for (ShipEntity ship : List.copyOf(ShipManager.get(level).intersecting(box))) {
			if (ship.isRemoved() || ship.isUnreadable()) {
				continue;
			}
			Shooter answering = ship == origin && queue.answersForOrigin() != null ? queue.answersForOrigin() : liable;
			boolean own = (ship == origin || ship == rammer) && !BlastJobs.spared(level, answering, ship);
			if (own || WeaponRules.mayDamageShip(level, shooter, answering, ship)) {
				damageShip(level, ship, own, blast.carrier(), center, radius, reach, shooter, queue);
			}
		}
		// Audit 4.B7 : les blocs de station suivent le réglage des armes, comme les vaisseaux tiers ci-dessus.
		if (WeaponSettings.damageShips && WeaponRules.accountable(level, shooter)) {
			damageWorld(level, center, radius, reach, shooter, liable, queue);
		}
		// Entités, son et particules : explosion vanilla sans effet sur les blocs (terrain intact, crochet C5 inactif), objets au sol épargnés ;
		// audit 4.C1 : entités filtrées par les règles des dégâts physiques, attaquant le déclencheur seulement.
		ModExplosions.explode(level, null, level.damageSources().explosion(null, shooter.attacker(level)), BlastJobs.sparingItems(level, shooter, blast),
			center, blast.radius(), Level.ExplosionInteraction.NONE);
		if (radius >= 2.0) {
			// Une explosion sans effet sur les blocs est « petite » pour vanilla : la grande gerbe est envoyée à part.
			level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, true, false, center.x, center.y, center.z, 1, 0.0, 0.0, 0.0, 0.0);
		}
	}

	/**
	 * Blocs constructibles du vaisseau {@code ship} dans la sphère de portée {@code reach} autour de {@code center} (monde) : cases
	 * locales et points d'au moins {@code minPoints} (strictement positifs), un bloc de plusieurs cases une fois, par sa case la plus
	 * touchée ({@link MultiCellBlock#mergeByOwner}).
	 */
	static void collectShipCells(ShipEntity ship, Vec3 center, double radius, double reach, float minPoints, List<BlockPos> targets,
		List<Float> amounts) {
		ShipBlockStorage storage = ship.getStorage();
		BoundingBox bounds = storage.bounds();
		if (bounds == null) {
			return;
		}
		Vec3 local = ship.getTransform().toLocal(center);
		for (int x = Math.max(bounds.minX(), Mth.floor(local.x - reach)); x <= Math.min(bounds.maxX(), Mth.floor(local.x + reach)); x++) {
			for (int y = Math.max(bounds.minY(), Mth.floor(local.y - reach)); y <= Math.min(bounds.maxY(), Mth.floor(local.y + reach)); y++) {
				for (int z = Math.max(bounds.minZ(), Mth.floor(local.z - reach)); z <= Math.min(bounds.maxZ(), Mth.floor(local.z + reach)); z++) {
					BlockState state = storage.getBlockState(x, y, z);
					if (state.isAir() || !Constructible.is(state)) {
						continue;
					}
					float amount = ExplosionDamage.points(local.distanceTo(new Vec3(x + 0.5, y + 0.5, z + 0.5)), radius);
					if (amount > 0.0F && amount >= minPoints) {
						targets.add(new BlockPos(x, y, z));
						amounts.add(amount);
					}
				}
			}
		}
		// Porte de 2 blocs : touchée une fois, par sa case la plus proche (P7_DESIGN §9.6).
		MultiCellBlock.mergeByOwner(targets, amounts, storage::getBlockState);
	}

	/**
	 * Blocs constructibles du monde (stations) dans la sphère, chunks déjà chargés seulement : positions et points d'au moins
	 * {@code minPoints} (strictement positifs), un bloc de plusieurs cases une fois.
	 */
	static void collectWorldCells(ServerLevel level, Vec3 center, double radius, double reach, float minPoints, List<BlockPos> targets,
		List<Float> amounts) {
		int x0 = Mth.floor(center.x - reach);
		int y0 = Math.max(level.getMinY(), Mth.floor(center.y - reach));
		int z0 = Mth.floor(center.z - reach);
		int x1 = Mth.floor(center.x + reach);
		int y1 = Math.min(level.getMaxY(), Mth.floor(center.y + reach));
		int z1 = Mth.floor(center.z + reach);
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
				if (chunk == null) {
					continue;
				}
				for (int y = y0; y <= y1; y++) {
					cursor.set(x, y, z);
					BlockState state = chunk.getBlockState(cursor);
					if (state.isAir() || !Constructible.is(state)) {
						continue;
					}
					float amount = ExplosionDamage.points(center.distanceTo(Vec3.atCenterOf(cursor)), radius);
					if (amount > 0.0F && amount >= minPoints) {
						targets.add(cursor.immutable());
						amounts.add(amount);
					}
				}
			}
		}
		// Cases voisines d'un bloc de plusieurs cases : lues dans les chunks chargés seulement (de l'air ailleurs).
		MultiCellBlock.mergeByOwner(targets, amounts, pos -> {
			LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
			return chunk == null ? Blocks.AIR.defaultBlockState() : chunk.getBlockState(pos);
		});
	}

	/**
	 * Blocs constructibles du vaisseau dans la sphère, case locale par case locale (explosion immédiate) ; hors vaisseau « soi », chunk
	 * chargé et protections du monde.
	 */
	private static void damageShip(ServerLevel level, ShipEntity ship, boolean own, @Nullable ShipEntity carrier, Vec3 center, double radius,
			double reach, Shooter shooter, BlastQueue queue) {
		GridContext context = ship.gridContext();
		if (context == null) {
			return;
		}
		List<BlockPos> targets = new ArrayList<>();
		List<Float> amounts = new ArrayList<>();
		collectShipCells(ship, center, radius, reach, 0.0F, targets, amounts);
		Vec3 local = ship.getTransform().toLocal(center);
		for (int i = 0; i < targets.size(); i++) {
			BlockPos pos = targets.get(i);
			if (!own) {
				BlockPos world = ShipProtection.worldPos(ship, pos);
				if (level.getChunkSource().getChunkNow(world.getX() >> 4, world.getZ() >> 4) == null || !shooter.mayBreakAt(level, world)) {
					continue;
				}
			}
			float amount = ShieldGuard.blast(ship, carrier, local, amounts.get(i));
			if (amount <= 0.0F) {
				continue;
			}
			// Volatil qui va céder : explosion réservée dans le plafond du choc, contenu consommé (sinon lâché comme d'habitude).
			Blast chained = prepare(context, pos, amount, () -> queue, false);
			ConstructionRules.DamageResult result = ConstructionService.damage(context, pos, amount, level.getRandom(),
				ConstructionSettings.explosionSalvageRatio);
			if (chained != null && result != null && result.destroyed()) {
				queue.push(chained);
			}
		}
	}

	/**
	 * Blocs constructibles du monde (stations) de la sphère, chunks déjà chargés seulement (explosion immédiate) : protections du monde
	 * bloc par bloc, base d'un autre joueur épargnée quand les armes sont coupées ({@code liable} : {@link BlastJobs#liable}) ; un
	 * réacteur armé qui cède explose à son tour, dans {@code queue} (réservoirs et lance-missiles de station : pas d'explosion, comme
	 * avant).
	 */
	private static void damageWorld(ServerLevel level, Vec3 center, double radius, double reach, Shooter shooter, Shooter liable,
			BlastQueue queue) {
		StaticGridManager manager = StaticGridManager.get(level);
		List<BlockPos> targets = new ArrayList<>();
		List<Float> amounts = new ArrayList<>();
		collectWorldCells(level, center, radius, reach, 0.0F, targets, amounts);
		for (int i = 0; i < targets.size(); i++) {
			BlockPos pos = targets.get(i);
			if (WeaponRules.mayDamageStation(level, liable, pos) && shooter.mayBreakAt(level, pos)) {
				GridContext context = manager.contextAt(pos);
				Blast blast = prepare(context, pos, amounts.get(i), () -> queue, true);
				ConstructionRules.DamageResult result = ConstructionService.damage(context, pos, amounts.get(i), level.getRandom(),
					ConstructionSettings.explosionSalvageRatio);
				if (blast != null && result != null && result.destroyed()) {
					queue.push(blast);
				}
			}
		}
	}
}
