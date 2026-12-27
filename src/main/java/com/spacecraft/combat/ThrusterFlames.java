package com.spacecraft.combat;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.FlameSamplers.ShipSampler;
import com.spacecraft.combat.FlameSamplers.WorldSampler;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModDamageTypes;
import com.spacecraft.shield.ShieldGuard;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.interact.ShipBlockGetter;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.thrust.FlameRays;
import com.spacecraft.ship.thrust.ThrusterFlame;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.objects.Object2DoubleLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2DoubleMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Dégâts des flammes de propulseur (THRUSTER_DAMAGE_DESIGN §3), par niveau, sur le thread du serveur.
 * <ul>
 *   <li><b>Entrée</b> : un vaisseau réel qui pousse ({@code ShipEntity#afterPhysics} : poussée de la pose du tick non nulle et non
 *       au repos) s'offre ({@link #offer}) ; un vaisseau endormi, garé, ancré, sans commande ou sans propulseur ne coûte qu'une
 *       comparaison. Règle de jeu {@link #RULE} lue une fois par niveau et par tick : fausse, aucun travail, état oublié.</li>
 *   <li><b>Traitement</b> en fin de tick du niveau (phase par défaut, après les armes, avant les explosions des volatils et les
 *       destructions des blocs vanilla : tout part dans le même tick), avec la pose d'après la physique. Pour chaque propulseur
 *       offert, non muet ({@link ShipController#flameMuted}) et au palier opérationnel (comme la flamme dessinée) : intensité de la
 *       pose quantifiée × limite de puissance du propulseur, zone dangereuse {@code D'} de chaque bouche au-delà de sa face avant
 *       ({@link ThrusterFlame#dangerLength}, D19 ;
 *       portée {@code s0 + D'} depuis le fond de bouche, chaleur de la distance {@code d − s0} à la face). Rayons
 *       ({@link FlameRays}) quand {@code (tick + hachage de la case principale) mod 4 = 0} (évaluations étalées sur 4 ticks) dans
 *       trois sortes de repères : le vaisseau porteur (repère local), le monde (chunks déjà chargés seulement), les autres vaisseaux
 *       dont la boîte recoupe la flamme ; {@code Δt} = ticks de flamme depuis la dernière évaluation, au plus
 *       {@link ThrusterDamageSettings#maxCatchUpTicks}. Flamme intermittente (relecture des lots B) : un propulseur dont le tick de
 *       phase est passé pendant une coupure est dû dès qu'il brûle à nouveau, et une coupure ne remet plus ses ticks à rattraper à
 *       zéro (l'état d'un propulseur éteint depuis {@value #FORGET_SHIP_TICKS} ticks est oublié) ; de même pour les entités.</li>
 *   <li><b>Blocs</b> : {@code 60 × h × Δt} points ; blocs du mod par {@link WeaponBlasts#damage} (paliers, récupération, volatils
 *       en chaîne dont le vaisseau porteur est l'origine), au plus {@link ThrusterDamageSettings#maxGridBreaksPerTick} destructions
 *       par tick (un coup qui détruirait au-delà est gardé et rejoué en tête des ticks suivants, au plus
 *       {@value #MAX_DEFERRED_HITS} en attente, oublié après {@link ThrusterDamageSettings#forgetTicks} ticks) ; blocs vanilla par
 *       {@link VanillaBlockDamage}
 *       sans butin (×2 si {@code ignitedByLava}) ; règles de {@link ThrusterRules}.</li>
 *   <li><b>Entités</b> (§3.4) : vivantes seulement (jamais les objets au sol), testées toutes les {@link ThrusterDamageSettings#entityIntervalTicks}
 *       ticks par vaisseau ({@link #evaluateEntities}) contre la zone de chaque bouche coupée à {@code min(s0 + D', F)} ({@code F} de la
 *       dernière évaluation des rayons : rien avant la première) ; dégâts {@code 8 × h × Δt}, chaleurs des bouches additionnées et
 *       plafonnées à {@link ThrusterDamageSettings#maxEntityHeat} ; versés en impulsions ({@link #pulse}) d'au plus
 *       {@link ThrusterDamageSettings#maxPendingDamage} PV toutes les {@link ThrusterDamageSettings#pulseTicks} ticks, source
 *       {@link ModDamageTypes#THRUSTER_FLAME} sans entité, mort créditée au pilote seulement si le coup porte ; règles de
 *       {@link ThrusterRules#mayHurt} à l'évaluation et de nouveau au moment du coup.</li>
 *   <li><b>Budget</b> : au plus {@link ThrusterDamageSettings#maxCellVisitsPerTick} lectures de case par niveau et par tick,
 *       comptées par les échantillonneurs, plus le parcours de la liste des vaisseaux du niveau (une fois par vaisseau porteur et
 *       par tick, une lecture pour {@value #SHIPS_PER_VISIT} vaisseaux) ; une évaluation interrompue est rejetée et le propulseur
 *       reste dû (son {@code Δt} le rattrape). La première évaluation du tick va toujours au bout, même au-delà du budget : sans
 *       quoi une évaluation plus chère que le budget bloquerait tout. La file tourne (tourniquet par vaisseau, puis par
 *       propulseur) et reprend au vaisseau qui suit celui interrompu, ou à lui s'il n'a rien pu évaluer à ce tick (relecture des
 *       lots B : pas de famine).</li>
 *   <li><b>Nettoyage</b> : états des vaisseaux retirés quand le vaisseau disparaît ou ne pousse plus depuis
 *       {@value #FORGET_SHIP_TICKS} ticks, impulsions d'une entité disparue ou non vue depuis
 *       {@link ThrusterDamageSettings#forgetTicks} ticks ; tout au déchargement du niveau et à l'arrêt du serveur.</li>
 * </ul>
 */
public final class ThrusterFlames {
	/** Règle de jeu : les flammes des propulseurs font des dégâts (vrai par défaut). Identifiant {@code spacecraft:thruster_damage}. */
	public static final GameRule<Boolean> RULE = GameRuleBuilder.forBoolean(true).category(GameRuleCategory.MISC)
		.buildAndRegister(SpaceCraft.id("thruster_damage"));
	/** Un vaisseau qui ne pousse plus depuis ce délai (ticks) est oublié. */
	static final int FORGET_SHIP_TICKS = 40;
	/** Pas du nettoyage des états (ticks). */
	private static final int CLEANUP_INTERVAL = 20;
	/** Coups de grille remis (plafond de destructions) gardés au plus par niveau ; au-delà, un nouveau coup remis est perdu. */
	static final int MAX_DEFERRED_HITS = 1024;
	/** Vaisseaux de la liste du niveau parcourus pour une lecture de case du budget (un test de boîte coûte bien moins qu'une case). */
	static final int SHIPS_PER_VISIT = 8;
	/**
	 * Marge (blocs) autour de la boîte monde d'un vaisseau porteur pour trouver les vaisseaux que ses flammes peuvent toucher : la face
	 * avant d'une tuyère est dans la boîte, la zone dangereuse s'étend d'au plus 4 blocs au-delà (D19), le faisceau d'au plus 1,3 bloc
	 * de côté, plus 1 de marge des rayons.
	 */
	private static final double NEIGHBOUR_MARGIN = ThrusterFlame.MAX_DANGER_LENGTH + 4.0;

	private static final Map<ServerLevel, LevelState> LEVELS = new IdentityHashMap<>();
	/** Coups de flamme portés à des blocs depuis le démarrage (tous niveaux ; tests, mesures). */
	private static long burnedBlocks;
	/** Impulsions de dégâts qui ont porté sur une entité depuis le démarrage (tous niveaux ; tests, mesures). */
	private static long hurtEntities;

	private ThrusterFlames() {
	}

	/** Charge la règle de jeu (enregistrée au chargement de la classe) et branche la fin de tick et le nettoyage. */
	public static void initialize() {
		ServerTickEvents.END_LEVEL_TICK.register(ThrusterFlames::endLevelTick);
		ServerLevelEvents.UNLOAD.register((server, level) -> LEVELS.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> LEVELS.clear());
	}

	/** La règle de jeu permet-elle aux flammes de faire des dégâts dans ce niveau ? */
	public static boolean enabled(ServerLevel level) {
		return level.getGameRules().get(RULE);
	}

	// --- États --------------------------------------------------------------------------------------------------------------

	/** État d'un niveau : vaisseaux offerts à ce tick, états des vaisseaux, mesures, objets de travail réutilisés. */
	static final class LevelState {
		final ServerLevel level;
		final Map<ShipEntity, ShipState> ships = new IdentityHashMap<>();
		final List<ShipState> offered = new ArrayList<>();
		long ruleTick = Long.MIN_VALUE;
		boolean ruleValue;
		/** Identifiant du vaisseau où reprendre le tourniquet (le plus petit si tout a été fait au tick précédent). */
		int resumeShip = Integer.MIN_VALUE;
		long lastCleanup = Long.MIN_VALUE;
		// Mesures du dernier tick traité.
		long lastTickNanos;
		int cellVisits;
		int gridBreaks;
		int evaluations;
		boolean exhausted;
		// Travail réutilisé.
		final FlameRays.Result result = new FlameRays.Result();
		final List<Burn> burns = new ArrayList<>();
		final List<FlameRays.Frame> frames = new ArrayList<>();
		final List<ShipEntity> frameShips = new ArrayList<>();
		final WorldSampler world;
		/** Impulsions des entités dans les flammes, dans l'ordre de leur première touche (§3.4). */
		final Map<Entity, Pulse> pulses = new LinkedHashMap<>();
		/** Bouches actives d'un vaisseau, groupées par axe local ({@link net.minecraft.core.Direction#ordinal}). */
		final EntityGroup[] groups = new EntityGroup[6];
		/** Chaleur cumulée de chaque entité touchée par les bouches d'un vaisseau, à son évaluation des entités. */
		final Object2DoubleLinkedOpenHashMap<Entity> heats = new Object2DoubleLinkedOpenHashMap<>();
		/** Requêtes d'entités du dernier tick traité. */
		int entityQueries;
		/** Coups de grille remis faute de place sous le plafond de destructions, rejoués en tête des ticks suivants. */
		final ArrayDeque<Deferred> deferred = new ArrayDeque<>();

		LevelState(ServerLevel level) {
			this.level = level;
			this.world = new WorldSampler(this::spend, level);
			for (int i = 0; i < groups.length; i++) {
				groups[i] = new EntityGroup();
			}
		}

		/** Règle de jeu de ce tick (lue une fois) ; fausse : file vidée, états oubliés. */
		boolean enabled(long now) {
			if (ruleTick != now) {
				ruleTick = now;
				ruleValue = ThrusterFlames.enabled(level);
				if (!ruleValue) {
					ships.clear();
					offered.clear();
					pulses.clear();
					deferred.clear();
				}
			}
			return ruleValue;
		}

		/**
		 * Une lecture de case de plus dans le budget du tick ; faux (et budget marqué épuisé) au-delà, sauf pendant la première
		 * évaluation du tick, qui va toujours au bout (relecture des lots B : une évaluation plus chère que le budget ne bloque rien).
		 */
		boolean spend() {
			return charge(1);
		}

		/** {@code count} lectures d'un coup ({@link #spend}) : parcours de la liste des vaisseaux. */
		boolean charge(int count) {
			if (evaluations > 0 && cellVisits + count > Math.max(1, ThrusterDamageSettings.maxCellVisitsPerTick)) {
				exhausted = true;
				return false;
			}
			cellVisits += count;
			return true;
		}
	}

	/** État d'un vaisseau qui pousse : poussée offerte, responsable mis en cache, propulseurs suivis, reprise du tourniquet. */
	static final class ShipState {
		final ShipEntity ship;
		@Nullable ShipThrust thrust;
		long offeredTick = Long.MIN_VALUE;
		@Nullable Shooter shooter;
		long shooterTick = Long.MIN_VALUE;
		@Nullable UUID shooterPilot;
		final Map<ThrusterBlockEntity, ThrusterState> thrusters = new IdentityHashMap<>();
		/** Propulseurs actifs à ce tick (ordre de la liste du contrôleur), et indice où reprendre les évaluations. */
		final List<ThrusterBlockEntity> active = new ArrayList<>();
		int resumeThruster;
		/** Ticks de flamme (un propulseur actif au moins) depuis la dernière évaluation des entités, et dernier d'entre eux. */
		int entityTicks;
		long lastBurnTick = Long.MIN_VALUE;
		/** Évaluation des entités due (son tick de phase est passé depuis la dernière), et dernier tick où le vaisseau a été suivi. */
		boolean entityDue;
		long lastTrackTick = Long.MIN_VALUE;
		/** Vaisseaux proches (boîte élargie de {@link #NEIGHBOUR_MARGIN}), cherchés une fois par tick ({@link #neighbours}). */
		final List<ShipEntity> neighbours = new ArrayList<>();
		long neighboursTick = Long.MIN_VALUE;
		/** Lectures de case et évaluations de rayons cumulées tant que le vaisseau est suivi (tests). */
		long cellVisits;
		long evaluations;

		ShipState(ShipEntity ship) {
			this.ship = ship;
		}

		/** Responsable des dégâts ({@link Shooter#ofShip}, pilote actuel), recréé tous les 20 ticks ou dès que le pilote change. */
		Shooter shooter(ServerLevel level, long now) {
			ServerPlayer pilot = ship.commander() instanceof ServerPlayer player ? player : null;
			UUID pilotId = pilot == null ? null : pilot.getUUID();
			if (shooter == null || !Objects.equals(pilotId, shooterPilot) || now - shooterTick >= ThrusterDamageSettings.shooterCacheTicks
				|| now < shooterTick) {
				shooter = Shooter.ofShip(ship, pilot);
				shooterTick = now;
				shooterPilot = pilotId;
			}
			return shooter;
		}
	}

	/** Suivi d'un propulseur : évaluation due, ticks de flamme à rattraper, longueur libre de la dernière évaluation par bouche. */
	static final class ThrusterState {
		boolean due;
		int pendingTicks;
		long lastActive = Long.MIN_VALUE;
		/** Longueur libre {@code F} de chaque bouche à la dernière évaluation des rayons ({@code NaN} : pas encore évaluée). */
		double[] free = new double[0];
	}

	/** Bloc à brûler, collecté pendant l'évaluation d'un propulseur, appliqué seulement si elle va au bout. */
	private record Burn(@Nullable ShipEntity ship, long pos, double heat) {
	}

	/**
	 * Coup de flamme journalisé pour les tests ({@link TestHooks#recordFlameHits}) : bloc du monde ({@code ship} et {@code entity}
	 * nuls, {@code pos} monde), bloc d'un vaisseau ({@code pos} locale à {@code ship}) ou entité touchée par la zone ({@code pos}
	 * nul) ; {@code what} : identifiant du bloc ou du type d'entité.
	 */
	public record Hit(ServerLevel level, @Nullable ShipEntity ship, @Nullable BlockPos pos, @Nullable Entity entity, String what, long tick) {
	}

	/** Coups journalisés au plus (au-delà, les suivants sont perdus jusqu'à la prochaine lecture). */
	private static final int MAX_RECORDED_HITS = 65_536;
	private static final List<Hit> HITS = new ArrayList<>();

	/** Coup de grille remis au-delà du plafond de destructions du tick : rejoué tel quel (règles revues) aux ticks suivants. */
	private record Deferred(ShipEntity carrier, Shooter shooter, Burn burn, double seconds, long tick) {
	}

	/**
	 * Impulsions d'une entité : dégâts en attente (PV), tick du dernier coup, de la dernière touche, responsable du dernier vaisseau
	 * qui l'a touchée (règles revues au moment du coup, pilote crédité de la mort).
	 */
	static final class Pulse {
		double pending;
		long lastPulse = Long.MIN_VALUE;
		long lastSeen;
		@Nullable Shooter shooter;
	}

	/**
	 * Bouche active pour les entités : famille, ancre ({@code s0}), {@code L}, portée {@code s0 + D'} depuis le fond de bouche, zone
	 * {@code D'} au-delà de la face avant et {@code F}.
	 */
	private record EntityMouth(ThrusterType type, ThrusterBlockEntity.FlameMouth flame, double length, double reach, double danger, double free) {
	}

	/** Bouches actives d'un même axe local et boîte locale qui englobe leurs zones (une requête d'entités par groupe). */
	static final class EntityGroup {
		final List<EntityMouth> mouths = new ArrayList<>();
		double minX;
		double minY;
		double minZ;
		double maxX;
		double maxY;
		double maxZ;

		void clear() {
			mouths.clear();
			minX = minY = minZ = Double.POSITIVE_INFINITY;
			maxX = maxY = maxZ = Double.NEGATIVE_INFINITY;
		}

		void add(EntityMouth mouth, AABB box) {
			mouths.add(mouth);
			minX = Math.min(minX, box.minX);
			minY = Math.min(minY, box.minY);
			minZ = Math.min(minZ, box.minZ);
			maxX = Math.max(maxX, box.maxX);
			maxY = Math.max(maxY, box.maxY);
			maxZ = Math.max(maxZ, box.maxZ);
		}
	}

	// --- Entrée -------------------------------------------------------------------------------------------------------------

	/**
	 * Vaisseau réel {@code ship} qui pousse à ce tick ({@code thrust} : poussée de la pose, non nulle et non au repos), appelé après
	 * sa physique. Sans effet côté client, pour un vaisseau retiré ou illisible, ou si la règle de jeu est fausse.
	 */
	public static void offer(ShipEntity ship, ShipThrust thrust) {
		if (!(ship.level() instanceof ServerLevel level) || ship.isRemoved() || ship.isUnreadable() || thrust.idle()) {
			return;
		}
		long now = level.getGameTime();
		LevelState state = LEVELS.get(level);
		if (state == null) {
			if (!enabled(level)) {
				return;
			}
			state = new LevelState(level);
			LEVELS.put(level, state);
		}
		if (!state.enabled(now)) {
			return;
		}
		ShipState tracked = state.ships.computeIfAbsent(ship, ShipState::new);
		if (tracked.offeredTick == now) {
			return;
		}
		tracked.thrust = thrust;
		tracked.offeredTick = now;
		state.offered.add(tracked);
	}

	// --- Fin de tick ------------------------------------------------------------------------------------------------------------

	static void endLevelTick(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		if (state == null) {
			return;
		}
		long now = level.getGameTime();
		state.cellVisits = 0;
		state.gridBreaks = 0;
		state.evaluations = 0;
		state.entityQueries = 0;
		state.exhausted = false;
		if (!state.enabled(now)) {
			state.lastTickNanos = 0L;
			LEVELS.remove(level);
			return;
		}
		if (state.offered.isEmpty()) {
			// Plus aucune flamme : seuls les coups remis et les impulsions déjà dues partent encore, jusqu'à l'oubli.
			long start = state.pulses.isEmpty() && state.deferred.isEmpty() ? 0L : System.nanoTime();
			retryDeferred(state, now);
			pulse(state, now);
			cleanup(state, now);
			state.lastTickNanos = start == 0L ? 0L : System.nanoTime() - start;
			if (state.ships.isEmpty() && state.pulses.isEmpty() && state.deferred.isEmpty()) {
				LEVELS.remove(level);
			}
			return;
		}
		long start = System.nanoTime();
		// 0. Coups de grille remis aux ticks précédents (plafond de destructions), avant ceux de ce tick.
		retryDeferred(state, now);
		List<ShipState> offered = state.offered;
		offered.removeIf(ship -> ship.offeredTick != now || ship.ship.isRemoved() || ship.ship.isUnreadable());
		offered.sort((a, b) -> Integer.compare(a.ship.getId(), b.ship.getId()));
		// 1. Suivi de tous les propulseurs (actifs, dus, ticks de flamme) : jamais sauté, même budget épuisé.
		for (ShipState ship : offered) {
			track(ship, now);
		}
		// 2. Évaluations dues, en tourniquet à partir du vaisseau qui suit celui interrompu au tick précédent (relecture des lots B :
		// reprendre au vaisseau interrompu affamait les autres tant qu'il avait des propulseurs dus) ; s'il n'a rien pu évaluer à ce
		// tick, il passe en tête du suivant (sa première évaluation y va au bout) : chaque vaisseau avance, aucun n'est sauté.
		int count = offered.size();
		int first = 0;
		while (first < count && offered.get(first).ship.getId() < state.resumeShip) {
			first++;
		}
		state.resumeShip = Integer.MIN_VALUE;
		for (int i = 0; i < count; i++) {
			ShipState ship = offered.get((first + i) % count);
			long before = ship.evaluations;
			if (!evaluateShip(state, ship, now)) {
				// Identifiant suivant (débordement : retour au plus petit) ; le vaisseau interrompu garde son propulseur de reprise.
				state.resumeShip = ship.evaluations > before ? ship.ship.getId() + 1 : ship.ship.getId();
				break;
			}
		}
		// 3. Entités, toutes les entityIntervalTicks ticks par vaisseau (phase : son identifiant ; une phase passée pendant une coupure
		// compte au retour de la flamme), hors budget de cases ; puis impulsions dues.
		for (ShipState ship : offered) {
			if (ship.entityDue && !ship.active.isEmpty()) {
				ship.entityDue = false;
				evaluateEntities(state, ship, now);
			}
		}
		pulse(state, now);
		offered.clear();
		cleanup(state, now);
		state.lastTickNanos = System.nanoTime() - start;
	}

	/** Oubli des vaisseaux disparus ou qui ne poussent plus, et des propulseurs qui ne sont plus à bord. */
	private static void cleanup(LevelState state, long now) {
		if (state.lastCleanup != Long.MIN_VALUE && now - state.lastCleanup < CLEANUP_INTERVAL && now >= state.lastCleanup) {
			return;
		}
		state.lastCleanup = now;
		int forget = Math.max(1, ThrusterDamageSettings.forgetTicks);
		state.pulses.entrySet().removeIf(entry -> entry.getKey().isRemoved() || now - entry.getValue().lastSeen > forget
			|| now < entry.getValue().lastSeen);
		Iterator<ShipState> iterator = state.ships.values().iterator();
		while (iterator.hasNext()) {
			ShipState ship = iterator.next();
			if (ship.ship.isRemoved() || now - ship.offeredTick > FORGET_SHIP_TICKS || now < ship.offeredTick) {
				iterator.remove();
				continue;
			}
			ship.thrusters.entrySet().removeIf(entry -> entry.getKey().isRemoved() || now - entry.getValue().lastActive > FORGET_SHIP_TICKS);
		}
	}

	/** Intensité de la flamme d'un propulseur : celle de sa pose ({@link ThrusterFlame#intensity}), à la mesure de sa limite de puissance. */
	private static double intensity(ShipThrust thrust, ThrusterBlockEntity thruster) {
		return ThrusterFlame.intensity(thrust, thruster.thrusterType(), thruster.nozzle().getOpposite()) * thruster.powerLimit();
	}

	/** Le propulseur brûle-t-il à ce tick : en service (non muet), au palier opérationnel, une bouche au moins au-delà de sa face avant ? */
	private static boolean burning(ShipEntity ship, ThrusterBlockEntity thruster, ShipThrust thrust) {
		if (thruster.isRemoved() || ShipController.flameMuted(thruster) || !BuildStage.isOperational(ship.getBlockState(thruster.gridPos()))) {
			return false;
		}
		ThrusterType type = thruster.thrusterType();
		double intensity = intensity(thrust, thruster);
		for (ThrusterBlockEntity.FlameMouth mouth : thruster.flameMouths()) {
			if (ThrusterFlame.dangerLength(type, mouth.mouth().radius(), mouth.start(), intensity) > 0.0) {
				return true;
			}
		}
		return false;
	}

	/** Suivi d'un vaisseau offert : propulseurs actifs, ticks de flamme, évaluations dues à ce tick (phase étalée sur 4 ticks). */
	private static void track(ShipState ship, long now) {
		ship.active.clear();
		ShipThrust thrust = ship.thrust;
		if (thrust == null) {
			return;
		}
		int interval = Math.max(1, ThrusterDamageSettings.rayIntervalTicks);
		int catchUp = Math.max(1, ThrusterDamageSettings.maxCatchUpTicks);
		for (ThrusterBlockEntity thruster : ship.ship.control().thrusters()) {
			if (!burning(ship.ship, thruster, thrust)) {
				continue;
			}
			ThrusterState tracked = ship.thrusters.computeIfAbsent(thruster, key -> new ThrusterState());
			if (tracked.lastActive != now) {
				// Relecture des lots B : une coupure ne remet plus le rattrapage à zéro (des ticks de flamme non évalués restent dus), et un
				// tick de phase passé pendant la coupure rend le propulseur dû dès son retour.
				if (phaseReached(phase(thruster.gridPos()), tracked.lastActive, now, interval)) {
					tracked.due = true;
				}
				tracked.pendingTicks = Math.min(tracked.pendingTicks + 1, catchUp);
				tracked.lastActive = now;
			}
			ship.active.add(thruster);
		}
		if (!ship.active.isEmpty() && ship.lastBurnTick != now) {
			ship.entityTicks = Math.min(ship.entityTicks + 1, catchUp);
			ship.lastBurnTick = now;
		}
		if (ship.lastTrackTick != now) {
			if (phaseReached(ship.ship.getId(), ship.lastTrackTick, now, Math.max(1, ThrusterDamageSettings.entityIntervalTicks))) {
				ship.entityDue = true;
			}
			ship.lastTrackTick = now;
		}
	}

	/**
	 * Un tick de phase {@code (t + phase) mod interval = 0} tombe-t-il dans {@code ]previous, now]} ? Sans tick précédent connu (ou
	 * remonté dans le temps) : seulement si {@code now} en est un, ce qui garde les évaluations étalées dès l'allumage.
	 */
	static boolean phaseReached(long phase, long previous, long now, int interval) {
		if (previous == Long.MIN_VALUE || previous >= now) {
			return Math.floorMod(now + phase, interval) == 0;
		}
		return Math.floorDiv(now + phase, interval) != Math.floorDiv(previous + phase, interval);
	}

	/** Décalage de phase d'un propulseur : hachage stable de sa case principale. */
	static int phase(BlockPos mainPos) {
		return (int) (HashCommon.mix(mainPos.asLong()) & 0x7FFF_FFFF);
	}

	/** Évaluations dues d'un vaisseau, en tourniquet ; faux si le budget du tick est épuisé (reprise au tick suivant). */
	private static boolean evaluateShip(LevelState state, ShipState ship, long now) {
		List<ThrusterBlockEntity> active = ship.active;
		int count = active.size();
		// Porteur détruit plus tôt dans le tick (flamme d'un autre, explosion) : rien.
		if (count == 0 || ship.ship.isRemoved() || ship.ship.isUnreadable()) {
			return true;
		}
		int first = Math.floorMod(ship.resumeThruster, count);
		for (int i = 0; i < count; i++) {
			int index = (first + i) % count;
			ThrusterBlockEntity thruster = active.get(index);
			ThrusterState tracked = ship.thrusters.get(thruster);
			if (tracked == null || !tracked.due) {
				continue;
			}
			if (!evaluate(state, ship, thruster, tracked, now)) {
				ship.resumeThruster = index;
				return false;
			}
		}
		ship.resumeThruster = 0;
		return true;
	}

	// --- Évaluation des rayons ------------------------------------------------------------------------------------------------

	/**
	 * Rayons de toutes les bouches d'un propulseur, puis dégâts aux blocs touchés ; faux si le budget s'est épuisé en cours de route
	 * (rien n'est appliqué, le propulseur reste dû).
	 */
	private static boolean evaluate(LevelState state, ShipState ship, ThrusterBlockEntity thruster, ThrusterState tracked, long now) {
		ShipThrust thrust = ship.thrust;
		if (thrust == null) {
			return true;
		}
		ShipEntity carrier = ship.ship;
		if (!burning(carrier, thruster, thrust)) {
			// Détruit ou mis hors service plus tôt dans le tick (flamme d'un autre propulseur, arme) : plus dû ; ses ticks de flamme
			// restent à rattraper s'il se rallume.
			tracked.due = false;
			return true;
		}
		ThrusterType type = thruster.thrusterType();
		double intensity = intensity(thrust, thruster);
		List<ThrusterBlockEntity.FlameMouth> mouths = thruster.flameMouths();
		if (tracked.free.length != mouths.size()) {
			tracked.free = new double[mouths.size()];
			Arrays.fill(tracked.free, Double.NaN);
		}
		double[] free = new double[mouths.size()];
		List<Burn> burns = state.burns;
		burns.clear();
		ShipTransform pose = carrier.getTransform();
		for (int m = 0; m < mouths.size(); m++) {
			ThrusterBlockEntity.FlameMouth mouth = mouths.get(m);
			double radius = mouth.mouth().radius();
			double length = ThrusterFlame.length(type, radius, intensity);
			double danger = ThrusterFlame.dangerLength(type, radius, mouth.start(), intensity);
			if (!(danger > 0.0)) {
				free[m] = mouth.start();
				continue;
			}
			double reach = mouth.start() + danger;
			frames(state, ship, pose, mouth, reach, now);
			if (state.exhausted) {
				// Budget épuisé par la recherche des vaisseaux proches : rien à tracer.
				return false;
			}
			FlameRays.Result result = FlameRays.trace(mouth.mouth(), mouth.start(), mouth.beam(), length, reach, state.frames, state.result);
			ship.cellVisits += result.cellVisits();
			if (state.exhausted) {
				return false;
			}
			free[m] = result.freeLength();
			for (FlameRays.Touch touch : result.touches()) {
				double heat = ThrusterDamageSettings.heat(danger, touch.distance() - mouth.start());
				if (heat > 0.0) {
					burns.add(new Burn(state.frameShips.get(touch.frame()), touch.pos(), heat));
				}
			}
		}
		state.evaluations++;
		ship.evaluations++;
		double seconds = Math.min(tracked.pendingTicks, Math.max(1, ThrusterDamageSettings.maxCatchUpTicks)) / 20.0;
		tracked.pendingTicks = 0;
		tracked.due = false;
		tracked.free = free;
		if (seconds > 0.0 && !burns.isEmpty()) {
			Shooter shooter = ship.shooter(state.level, now);
			for (Burn burn : burns) {
				apply(state, carrier, shooter, burn, seconds, now);
			}
		}
		burns.clear();
		return true;
	}

	/**
	 * Repères d'une bouche : vaisseau porteur (local), monde, autres vaisseaux proches ({@link #neighbours}) dont la boîte monde recoupe
	 * celle de la zone ; {@code state.frameShips} donne le vaisseau de chaque repère (null : le monde).
	 */
	private static void frames(LevelState state, ShipState tracked, ShipTransform pose, ThrusterBlockEntity.FlameMouth flame, double reach,
		long now) {
		ShipEntity carrier = tracked.ship;
		List<FlameRays.Frame> frames = state.frames;
		List<ShipEntity> ships = state.frameShips;
		frames.clear();
		ships.clear();
		frames.add(FlameRays.Frame.local(new ShipSampler(state::spend, carrier.getStorage())));
		ships.add(carrier);
		state.world.reset();
		frames.add(new FlameRays.Frame((x, y, z, dest) -> pose.localToWorld(x, y, z, dest), state.world));
		ships.add(null);
		var mouth = flame.mouth();
		AABB local = FlameRays.bounds(mouth.x(), mouth.y(), mouth.z(), mouth.axis().getStepX(), mouth.axis().getStepY(), mouth.axis().getStepZ(),
			flame.start(), reach, flame.beam().maxRadius() + 1.0);
		AABB world = pose.toWorldAabb(local);
		for (ShipEntity other : neighbours(state, tracked, now)) {
			if (other == carrier || other.isRemoved() || other.isUnreadable() || !other.getWorldBounds().intersects(world)) {
				continue;
			}
			ShipTransform otherPose = other.getTransform();
			frames.add(new FlameRays.Frame((x, y, z, dest) -> {
				pose.localToWorld(x, y, z, dest);
				return otherPose.worldToLocal(dest.x, dest.y, dest.z, dest);
			}, new ShipSampler(state::spend, other.getStorage())));
			ships.add(other);
		}
	}

	/**
	 * Vaisseaux que les flammes du porteur peuvent toucher : la liste du niveau n'est parcourue qu'une fois par porteur et par tick
	 * (boîte monde du porteur élargie de {@link #NEIGHBOUR_MARGIN}), et ce parcours est compté dans le budget (une lecture pour
	 * {@value #SHIPS_PER_VISIT} vaisseaux du niveau) ; budget épuisé : liste vide (l'évaluation en cours sera rejetée), refaite à la
	 * suivante.
	 */
	private static List<ShipEntity> neighbours(LevelState state, ShipState tracked, long now) {
		if (tracked.neighboursTick != now) {
			tracked.neighbours.clear();
			ShipManager manager = ShipManager.get(state.level);
			if (!state.charge(Math.max(1, Math.ceilDiv(manager.size(), SHIPS_PER_VISIT)))) {
				return tracked.neighbours;
			}
			tracked.neighboursTick = now;
			tracked.neighbours.addAll(manager.intersecting(tracked.ship.getWorldBounds().inflate(NEIGHBOUR_MARGIN)));
		}
		return tracked.neighbours;
	}

	// --- Entités ----------------------------------------------------------------------------------------------------------------

	/**
	 * Cible possible d'une flamme, avant toute règle : vivante, en vie, pas spectatrice. Jamais un objet au sol (D2, relecture des lots
	 * B) : le contenu d'un conteneur brûlé et la récupération d'un bloc du mod tombent dans la flamme.
	 */
	private static boolean target(Entity entity) {
		return entity instanceof LivingEntity && entity.isAlive() && !entity.isSpectator();
	}

	/**
	 * Évaluation des entités d'un vaisseau (§3.4, §3.8 étape 2) : bouches actives dont {@code F} est connue, groupées par axe local
	 * (au plus 6 groupes, une requête {@code getEntities} par groupe sur la boîte monde de leurs zones coupées à {@code min(s0 + D', F)}) ;
	 * contact de chaque entité avec chaque bouche de son groupe ({@link FlameRays#contact}), chaleurs additionnées et plafonnées ;
	 * puis règles ({@link ThrusterRules#mayHurt}) et dégâts {@code 8 × h × Δt} ajoutés à l'impulsion en attente, au plus
	 * {@link ThrusterDamageSettings#maxPendingDamage}. {@code Δt} : ticks de flamme du vaisseau depuis sa dernière évaluation.
	 */
	private static void evaluateEntities(LevelState state, ShipState ship, long now) {
		int ticks = ship.entityTicks;
		ship.entityTicks = 0;
		ShipThrust thrust = ship.thrust;
		if (ticks <= 0 || thrust == null || ship.active.isEmpty() || ship.ship.isRemoved() || ship.ship.isUnreadable()) {
			return;
		}
		double seconds = ticks / 20.0;
		for (EntityGroup group : state.groups) {
			group.clear();
		}
		boolean any = false;
		for (ThrusterBlockEntity thruster : ship.active) {
			ThrusterState tracked = ship.thrusters.get(thruster);
			// Propulseur détruit plus tôt dans le tick : plus de flamme.
			if (tracked == null || thruster.isRemoved()) {
				continue;
			}
			ThrusterType type = thruster.thrusterType();
			double intensity = intensity(thrust, thruster);
			List<ThrusterBlockEntity.FlameMouth> mouths = thruster.flameMouths();
			for (int m = 0; m < mouths.size() && m < tracked.free.length; m++) {
				double free = tracked.free[m];
				ThrusterBlockEntity.FlameMouth flame = mouths.get(m);
				var mouth = flame.mouth();
				double length = ThrusterFlame.length(type, mouth.radius(), intensity);
				double danger = ThrusterFlame.dangerLength(type, mouth.radius(), flame.start(), intensity);
				double reach = flame.start() + danger;
				// F inconnue (pas encore de rayons) ou zone vide (poussée trop faible, mur contre la tuyère) : rien.
				if (!(danger > 0.0) || !(Math.min(reach, free) > flame.start())) {
					continue;
				}
				AABB box = FlameRays.bounds(mouth.x(), mouth.y(), mouth.z(), mouth.axis().getStepX(), mouth.axis().getStepY(),
					mouth.axis().getStepZ(), flame.start(), Math.min(reach, free), ThrusterFlame.maxZoneRadius(type, mouth.radius()));
				state.groups[mouth.axis().ordinal()].add(new EntityMouth(type, flame, length, reach, danger, free), box);
				any = true;
			}
		}
		if (!any) {
			return;
		}
		ServerLevel level = state.level;
		ShipTransform pose = ship.ship.getTransform();
		Object2DoubleLinkedOpenHashMap<Entity> heats = state.heats;
		heats.clear();
		Vector3d origin = new Vector3d();
		Vector3d axis = new Vector3d();
		for (EntityGroup group : state.groups) {
			if (group.mouths.isEmpty()) {
				continue;
			}
			state.entityQueries++;
			List<Entity> found = level.getEntities((Entity) null, pose.toWorldAabb(group.minX, group.minY, group.minZ, group.maxX, group.maxY,
				group.maxZ), ThrusterFlames::target);
			if (found.isEmpty()) {
				continue;
			}
			for (EntityMouth entry : group.mouths) {
				var mouth = entry.flame().mouth();
				pose.localToWorld(mouth.x(), mouth.y(), mouth.z(), origin);
				pose.localDirToWorld(axis.set(mouth.axis().getStepX(), mouth.axis().getStepY(), mouth.axis().getStepZ()), axis);
				for (Entity entity : found) {
					double contact = FlameRays.contact(origin.x, origin.y, origin.z, axis.x, axis.y, axis.z, entry.flame().start(), entry.length(),
						entry.reach(), entry.free(), entry.type(), mouth.radius(), entity.getBoundingBox());
					if (Double.isNaN(contact)) {
						continue;
					}
					double heat = ThrusterDamageSettings.heat(entry.danger(), contact - entry.flame().start());
					if (heat > 0.0) {
						heats.addTo(entity, heat);
					}
				}
			}
		}
		if (heats.isEmpty()) {
			return;
		}
		Shooter shooter = ship.shooter(level, now);
		double maxHeat = Math.max(0.0, ThrusterDamageSettings.maxEntityHeat);
		double maxPending = Math.max(0.0, ThrusterDamageSettings.maxPendingDamage);
		for (Object2DoubleMap.Entry<Entity> entry : heats.object2DoubleEntrySet()) {
			Entity entity = entry.getKey();
			if (!ThrusterRules.mayHurt(level, shooter, entity)) {
				continue;
			}
			double damage = ThrusterDamageSettings.entityDamagePerSecond * Math.min(entry.getDoubleValue(), maxHeat) * seconds;
			if (!(damage > 0.0)) {
				continue;
			}
			Pulse pulse = state.pulses.computeIfAbsent(entity, key -> new Pulse());
			pulse.pending = Math.min(maxPending, pulse.pending + damage);
			pulse.lastSeen = now;
			pulse.shooter = shooter;
			if (TestHooks.recordFlameHits() && HITS.size() < MAX_RECORDED_HITS) {
				HITS.add(new Hit(level, null, null, entity, BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString(), now));
			}
		}
		heats.clear();
	}

	/**
	 * Impulsions dues (§3.4) : une entité encore là, avec des dégâts en attente, au moins {@link ThrusterDamageSettings#pulseTicks}
	 * ticks après son dernier coup et dont le délai d'invulnérabilité vanilla est retombé à {@code pulseTicks} ou moins, reçoit
	 * {@code hurtServer} de tout ce qui attend (source {@link ModDamageTypes#THRUSTER_FLAME} sans entité), l'attente revenant à zéro
	 * que le coup porte ou non. Relecture des lots B : les règles ({@link ThrusterRules#mayHurt}, responsable du dernier vaisseau qui
	 * l'a touchée) sont revues au moment du coup (PvP coupé, équipe rejointe, mode créatif, montée à bord entre-temps : l'attente est
	 * jetée) ; la mort est créditée au pilote de ce vaisseau, s'il n'est pas la victime ({@code setLastHurtByPlayer},
	 * {@link ThrusterDamageSettings#killCreditTicks} ticks : message de mort {@code .player}), posé juste avant le coup (la mort se
	 * décide dedans) et rendu à sa valeur d'avant si le coup ne porte pas.
	 */
	private static void pulse(LevelState state, long now) {
		if (state.pulses.isEmpty()) {
			return;
		}
		ServerLevel level = state.level;
		int interval = Math.max(1, ThrusterDamageSettings.pulseTicks);
		List<Map.Entry<Entity, Pulse>> due = null;
		for (Map.Entry<Entity, Pulse> entry : state.pulses.entrySet()) {
			Entity entity = entry.getKey();
			Pulse pulse = entry.getValue();
			if (!(pulse.pending > 0.0) || entity.isRemoved() || !entity.isAlive() || entity.level() != level || entity.invulnerableTime > interval
				|| pulse.lastPulse != Long.MIN_VALUE && now - pulse.lastPulse < interval && now >= pulse.lastPulse) {
				continue;
			}
			if (due == null) {
				due = new ArrayList<>();
			}
			due.add(entry);
		}
		if (due == null) {
			return;
		}
		// Coups portés hors du parcours de la table : une mort (butin, événements) ne la modifie jamais en cours de route.
		DamageSource source = level.damageSources().source(ModDamageTypes.THRUSTER_FLAME);
		for (Map.Entry<Entity, Pulse> entry : due) {
			Entity entity = entry.getKey();
			Pulse pulse = entry.getValue();
			float amount = (float) pulse.pending;
			pulse.pending = 0.0;
			pulse.lastPulse = now;
			Shooter shooter = pulse.shooter;
			if (entity.isRemoved() || !entity.isAlive() || shooter == null || !ThrusterRules.mayHurt(level, shooter, entity)) {
				continue;
			}
			ServerPlayer pilot = shooter.attacker(level);
			LivingEntity credited = entity instanceof LivingEntity living && pilot != null && pilot != entity && !pilot.isRemoved() ? living : null;
			Player previous = null;
			int previousTicks = 0;
			if (credited != null) {
				previous = credited.getLastHurtByPlayer();
				previousTicks = credited.getLastHurtByPlayerMemoryTime();
				credited.setLastHurtByPlayer(pilot, Math.max(1, ThrusterDamageSettings.killCreditTicks));
			}
			if (entity.hurtServer(level, source, amount)) {
				hurtEntities++;
			} else if (credited != null && credited.isAlive()) {
				// Coup refusé (créatif, Résistance au feu, délai d'invulnérabilité) : pas de crédit.
				credited.setLastHurtByPlayer(previous, previousTicks);
			}
		}
	}

	// --- Dégâts aux blocs -------------------------------------------------------------------------------------------------------

	/**
	 * Coup de flamme sur un bloc touché : règles, puis blocs du mod (intégrité) ou blocs vanilla (résistance des armes, sans butin) ;
	 * {@code tick} : celui de l'évaluation (un coup remis le garde).
	 */
	private static void apply(LevelState state, ShipEntity carrier, Shooter shooter, Burn burn, double seconds, long tick) {
		ServerLevel level = state.level;
		BlockPos pos = BlockPos.of(burn.pos());
		double base = ThrusterDamageSettings.blockPointsPerSecond * burn.heat() * seconds;
		if (!(base > 0.0)) {
			return;
		}
		ShipEntity target = burn.ship();
		if (target == null) {
			LevelChunk chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
			if (chunk == null) {
				return;
			}
			BlockState block = chunk.getBlockState(pos);
			if (block.isAir()) {
				return;
			}
			if (Constructible.is(block)) {
				if (ThrusterRules.mayBurnStationBlock(level, shooter, pos)) {
					damageGrid(state, StaticGridManager.get(level).contextAt(pos), pos, (float) base, new Deferred(carrier, shooter, burn, seconds, tick));
				}
			} else if (!VanillaBlockDamage.immune(block, level, pos) && ThrusterRules.mayBurnTerrain(level, shooter, pos)) {
				VanillaBlockDamage.damageWorld(level, pos, block, vanillaPoints(block, base), shooter, false);
				burnedBlocks++;
				record(level, null, pos, null, block);
			}
			return;
		}
		if (target.isRemoved() || target.isUnreadable()) {
			return;
		}
		BlockState block = target.getBlockState(pos);
		if (block.isAir() || !ThrusterRules.mayBurnShipBlock(level, shooter, carrier, target, pos)) {
			return;
		}
		if (Constructible.is(block)) {
			GridContext context = target.gridContext();
			if (context != null) {
				damageGrid(state, context, pos, (float) base, new Deferred(carrier, shooter, burn, seconds, tick));
			}
		} else if (!VanillaBlockDamage.immune(block, new ShipBlockGetter(target.getStorage()), pos)) {
			float points = ShieldGuard.shot(target, pos, vanillaPoints(block, base), shooter);
			if (points <= 0.0F) {
				return;
			}
			VanillaBlockDamage.damageShip(level, target, pos, block, points, shooter, false);
			burnedBlocks++;
			record(level, target, pos, null, block);
		}
	}

	/** Journal des coups pour les tests ({@link TestHooks#recordFlameHits}) : rien hors de l'environnement de test. */
	private static void record(ServerLevel level, @Nullable ShipEntity ship, BlockPos pos, @Nullable Entity entity, BlockState block) {
		if (TestHooks.recordFlameHits() && HITS.size() < MAX_RECORDED_HITS) {
			HITS.add(new Hit(level, ship, pos.immutable(), entity, BuiltInRegistries.BLOCK.getKey(block.getBlock()).toString(), level.getGameTime()));
		}
	}

	/** Points d'un bloc vanilla : ×{@link ThrusterDamageSettings#flammableMultiplier} s'il est inflammable ({@code ignitedByLava}). */
	private static float vanillaPoints(BlockState block, double base) {
		return (float) (block.ignitedByLava() ? base * ThrusterDamageSettings.flammableMultiplier : base);
	}

	/**
	 * Bloc du mod {@code pos} (case propriétaire) : intégrité par {@link WeaponBlasts#damage}, le vaisseau porteur étant l'origine des
	 * explosions de volatils ; au-delà du plafond de destructions du tick, un coup qui détruirait le bloc est remis tel quel
	 * ({@code hit}) et rejoué en tête des ticks suivants ({@link #retryDeferred}) : ses points ne sont jamais perdus (relecture des
	 * lots B), sauf file pleine ({@value #MAX_DEFERRED_HITS}) ou coup trop vieux.
	 */
	private static void damageGrid(LevelState state, GridContext context, BlockPos pos, float points, Deferred hit) {
		if (state.gridBreaks >= Math.max(1, ThrusterDamageSettings.maxGridBreaksPerTick) && WeaponBlasts.willBreak(context, pos, points)) {
			if (state.deferred.size() < MAX_DEFERRED_HITS) {
				state.deferred.addLast(hit);
			}
			return;
		}
		if (hit.burn().ship() != null) {
			points = ShieldGuard.shot(hit.burn().ship(), pos, points, hit.shooter());
			if (points <= 0.0F) {
				return;
			}
		}
		BlockState block = TestHooks.recordFlameHits() ? context.getBlockState(pos) : null;
		ConstructionRules.DamageResult result = WeaponBlasts.damage(state.level, context, pos, points, ConstructionSettings.destroySalvageRatio,
			hit.shooter(), null, hit.carrier());
		if (result != null) {
			burnedBlocks++;
			if (block != null) {
				record(state.level, hit.burn().ship(), pos, null, block);
			}
			if (result.destroyed()) {
				state.gridBreaks++;
			}
		}
	}

	/**
	 * Coups de grille remis aux ticks précédents, rejoués dans l'ordre avant les évaluations du tick (règles revues par {@link #apply}) ;
	 * ceux qui ne passent toujours pas sous le plafond restent en file, avec leur tick d'origine ; oubliés après
	 * {@link ThrusterDamageSettings#forgetTicks} ticks ou si leur porteur a disparu. Dès que le plafond de destructions du tick est
	 * atteint, le reste de la file y est remis tel quel, sans repasser par {@link #apply} (relecture finale : jusqu'à
	 * {@value #MAX_DEFERRED_HITS} passages par tick hors budget, pour des coups qui seraient remis de toute façon).
	 */
	private static void retryDeferred(LevelState state, long now) {
		int count = state.deferred.size();
		int forget = Math.max(1, ThrusterDamageSettings.forgetTicks);
		int cap = Math.max(1, ThrusterDamageSettings.maxGridBreaksPerTick);
		for (int i = 0; i < count; i++) {
			Deferred hit = state.deferred.pollFirst();
			if (hit == null) {
				break;
			}
			if (hit.carrier().isRemoved() || now - hit.tick() > forget || now < hit.tick()) {
				continue;
			}
			if (state.gridBreaks >= cap) {
				state.deferred.addLast(hit);
				continue;
			}
			apply(state, hit.carrier(), hit.shooter(), hit.burn(), hit.seconds(), hit.tick());
		}
	}

	// --- Mesures et tests -------------------------------------------------------------------------------------------------------

	/** Durée du dernier passage de fin de tick (ns) dans ce niveau ; 0 sans travail. */
	public static long lastTickNanos(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0L : state.lastTickNanos;
	}

	/** Lectures de case du dernier tick traité dans ce niveau. */
	public static int cellVisits(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0 : state.cellVisits;
	}

	/** Destructions de blocs du mod par les flammes au dernier tick traité dans ce niveau. */
	public static int gridBreaks(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0 : state.gridBreaks;
	}

	/** Évaluations de rayons (propulseurs) au dernier tick traité dans ce niveau. */
	public static int evaluations(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0 : state.evaluations;
	}

	/** Coups journalisés depuis la dernière lecture ({@link TestHooks#recordFlameHits}), puis journal vidé ; vide hors des tests. */
	public static List<Hit> drainHits() {
		if (HITS.isEmpty()) {
			return List.of();
		}
		List<Hit> hits = List.copyOf(HITS);
		HITS.clear();
		return hits;
	}

	/** Le budget de lectures de case a-t-il interrompu une évaluation au dernier tick traité dans ce niveau ? */
	public static boolean exhausted(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state != null && state.exhausted;
	}

	/** Coups de grille remis (plafond de destructions) en attente dans ce niveau. */
	public static int deferredHits(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0 : state.deferred.size();
	}

	/** Vaisseaux suivis (qui poussent ou ont poussé récemment) dans ce niveau : 0 quand la règle de jeu est fausse. */
	public static int trackedShips(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0 : state.ships.size();
	}

	/** Longueur libre {@code F} de la bouche {@code mouth} du propulseur à la dernière évaluation (NaN : aucune). */
	public static double freeLength(ShipEntity ship, ThrusterBlockEntity thruster, int mouth) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return Double.NaN;
		}
		LevelState state = LEVELS.get(level);
		ShipState tracked = state == null ? null : state.ships.get(ship);
		ThrusterState thrusterState = tracked == null ? null : tracked.thrusters.get(thruster);
		return thrusterState == null || mouth < 0 || mouth >= thrusterState.free.length ? Double.NaN : thrusterState.free[mouth];
	}

	/** Coups de flamme portés à des blocs depuis le démarrage du serveur (tous niveaux). */
	public static long burnedBlocks() {
		return burnedBlocks;
	}

	/** Impulsions de dégâts qui ont porté sur une entité depuis le démarrage du serveur (tous niveaux). */
	public static long hurtEntities() {
		return hurtEntities;
	}

	/** Requêtes d'entités du dernier tick traité dans ce niveau (au plus 6 par vaisseau évalué). */
	public static int entityQueries(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0 : state.entityQueries;
	}

	/** Entités suivies par la table des impulsions de ce niveau. */
	public static int pulses(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0 : state.pulses.size();
	}

	/** Lectures de case cumulées des rayons du vaisseau {@code ship} tant qu'il est suivi (0 s'il ne l'est pas ou plus). */
	public static long shipCellVisits(ShipEntity ship) {
		ShipState tracked = tracked(ship);
		return tracked == null ? 0L : tracked.cellVisits;
	}

	/** Évaluations de rayons cumulées des propulseurs du vaisseau {@code ship} tant qu'il est suivi (0 s'il ne l'est pas ou plus). */
	public static long shipEvaluations(ShipEntity ship) {
		ShipState tracked = tracked(ship);
		return tracked == null ? 0L : tracked.evaluations;
	}

	private static @Nullable ShipState tracked(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return null;
		}
		LevelState state = LEVELS.get(level);
		return state == null ? null : state.ships.get(ship);
	}
}
