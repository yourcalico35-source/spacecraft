package com.spacecraft.grid.construction;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.BlastJobs;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.combat.WeaponRules;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.Crew;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.CrashInjuries;
import com.spacecraft.ship.attach.ShipPoseHistory;
import com.spacecraft.ship.collision.ShipImpact;
import com.spacecraft.ship.collision.ShipImpactListener;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.dock.ShipDockState;
import com.spacecraft.ship.interact.ShipBlockGetter;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Dégâts de choc des vaisseaux, v2 (COLLISION_DAMAGE.md ; P4_DESIGN §7 pour l'entrée). L'écouteur de chocs, appelé pendant
 * la physique, ne fait que copier les impacts dans une file ; ils sont appliqués à {@code END_LEVEL_TICK} (après la
 * physique), pour qu'aucune masse ni coque ne change au milieu d'un sous-pas (les changements de blocs partent au tick
 * suivant, les scissions en phase topologie).
 *
 * <p><b>Énergie</b> (§2.1) : par vaisseau touché, par obstacle (le monde, ou chaque autre vaisseau) et par face,
 * {@code E = ½ · J · (v_ref − V²/v_ref)}, J l'impulsion du tick reçue de cet obstacle, {@code v_ref} la plus grande vitesse
 * d'approche des points du groupe et V {@link ConstructionSettings#impactSafeSpeed}. Contre un autre vaisseau qui a servi
 * d'obstacle de masse infinie alors qu'il aurait dû bouger (endormi, non réveillé à temps), l'énergie est ramenée à celle
 * de deux corps libres (facteur {@code M_obstacle / (M_A + M_B)}).
 *
 * <p><b>Répartition</b> (§2.2) : un bloc constructible du monde (station) prend {@link ConstructionSettings#worldBlockShare} de
 * l'énergie de ses points, appliquée à lui seul ; entre deux vaisseaux, chacun garde {@link ShipSettings#shipShipShare}. Les
 * blocs vanilla du monde sont immunisés.
 *
 * <p><b>Éperonnage</b> (§2.10) : le vaisseau qui approchait le moins vite est « éperonné ». Ses dégâts suivent les règles des
 * armes ({@link WeaponRules#mayDamageShip}, protections du monde à la position de chaque bloc touché, audit 4.B8) avec
 * l'éperonneur pour tireur ; ses occupants, celles des blessures ({@link WeaponRules#mayHurt}) avec l'éperonneur pour attaquant ;
 * ses blocs volatils explosent au nom de l'éperonneur. L'éperonneur subit toujours sa propre part.
 *
 * <p><b>Suites d'un éperonnage</b> (audit de sécurité du 2026-12-05, 4.H3) : le groupe éperonné par un non-allié qui en répond
 * (propriétaire ou joueur) répond de ses chocs avec son éperonneur : ses propres blocs selon les règles des armes de l'éperonneur,
 * ses occupants selon {@link WeaponRules#mayHurt} avec l'éperonneur pour attaquant ; stations, autres vaisseaux, souffles et
 * cratères au nom du groupe restreint par l'éperonneur ({@link Shooter#restrictedBy} : les protections du monde de l'un et de
 * l'autre). Projeter le vaisseau d'autrui contre sa base ou dans le sol ne fait rien que l'éperonneur n'aurait le droit de faire ;
 * seul le terrain reste creusé (D1, {@code TerrainClaims}). Durée : {@link ConstructionSettings#rammingBlameTicks} ticks, puis tant
 * que le groupe vole sur sa lancée (ni commande de pilote, ni poussée, ni amarrage, ni repos durable), au plus
 * {@link ConstructionSettings#rammingBlameMaxTicks} ticks. Les suites sont gardées par vaisseau (chaque membre du groupe) : un
 * membre désamarré les garde, un morceau détaché par une scission en hérite ({@link #onSplit}), un changement de dimension les
 * emporte ({@link #onTransferred}). Un éperonnage en chaîne (« billard ») transmet tous les éperonneurs, à plat, sans limite de
 * longueur : le groupe heurté en répond avec chacun de ceux qui ne sont pas des alliés de celui qui le conduit (relu à chaque choc).
 *
 * <p><b>Groupe conduit par un autre</b> (audit 4.H3, remorquage) : un groupe amarré répond de ses chocs au nom du vaisseau qui le
 * conduit ({@link #driverOf}) ; un membre qui n'est ni à lui, ni à un allié, ni sans propriétaire n'est abîmé que selon ses règles
 * des armes, et ses occupants joueurs selon les règles des dégâts physiques ({@link CrashInjuries}).
 *
 * <p><b>Solo</b> (revue du lot A) : suites d'un éperonnage, remorquage et rétention de l'éperonneur d'un choc (4.B9) sont réservés au
 * multijoueur ({@link GridAgent#ownerRequired}, la règle des armes) : en solo, un groupe répond de ses chocs au nom de son repère et
 * un choc au nom de l'éperonneur du tick, comme avant l'audit.
 *
 * <p><b>Propagation</b> (§2.3) : la part du vaisseau est déposée sur les blocs touchés, direction d'impact = normale de
 * contact, puis propagée dans la coque ({@link CrashPropagation}) ; résistance au choc d'un bloc {@link #energyPerPoint}. Un bloc
 * vanilla embarqué non immunisé absorbe comme un bloc du mod, sur sa résistance à bord moins son usure
 * ({@link VanillaBlockDamage#crashIntegrity} : 180 points au plus, à {@link ConstructionSettings#impactEnergyPerPoint} le point, soit
 * 0,9 MJ), et cède dans le budget du choc ({@link VanillaBlockDamage#crashShip}) ; un bloc immunisé (bedrock, barrière) transmet tout.
 * Budget {@link ConstructionSettings#impactBlocksPerTick} blocs par tick serveur, tous niveaux et tous vaisseaux confondus,
 * une explosion comptant pour {@value #BLAST_COST} blocs : un choc qui le dépasse reprend au tick suivant (file par vaisseau,
 * la plus ancienne d'abord).
 *
 * <p><b>Effets</b> : explosion visuelle et sonore au point d'impact ({@link CrashEffects}, §2.6) ; explosion des blocs
 * volatils détruits, au plus {@link CrashBlasts#MAX_BLASTS} par choc, leur contenu étant consommé ({@link CrashBlasts}, §2.7) ;
 * blessures des occupants ({@link CrashInjuries}, §2.8).
 *
 * <p>Dégâts aux tiers (bloc de station heurté, explosions des volatils sur les stations et les autres vaisseaux) : au nom du
 * vaisseau responsable (celui qui conduit le groupe, ou son éperonneur), avec les règles des armes : un responsable sans
 * propriétaire ni pilote n'abîme rien chez les tiers sur un serveur multijoueur ({@link WeaponRules#accountable}), et les
 * protections du monde sont consultées avec son pilote, sinon le faux joueur de son propriétaire ({@link Shooter#mayBreakAt}).
 */
public final class GridDamage {
	/** Décalage le long de la normale pour retrouver le bloc de part et d'autre du point de contact. */
	private static final double FACE_OFFSET = 1.0e-3;
	/** Marge ajoutée aux points d'un bloc que la propagation détruit : l'intégrité lue est un flottant. */
	private static final float DESTROY_MARGIN = 1.0F;
	/** Coût d'une explosion de bloc volatil dans le budget par tick (blocs). */
	public static final int BLAST_COST = 64;
	/**
	 * Écart (m/s) entre les vitesses d'approche des deux vaisseaux au-delà duquel le plus lent est éperonné : un choc frontal à
	 * vitesses voisines est partagé (chacun répond de ses propres dégâts).
	 */
	private static final double RAMMING_MARGIN = 1.0;
	/**
	 * Un éperonnage reste attribué à l'éperonneur pendant ce nombre de ticks : les contacts qui suivent le choc (les deux
	 * vaisseaux ont alors la même vitesse) en sont la suite, pas un nouveau choc dont chacun répondrait.
	 */
	private static final long RAMMING_MEMORY_TICKS = 10;
	/** Éperonnages récents : vaisseau éperonné → (UUID du repère de l'éperonneur → dernier tick). */
	private static final Map<ShipEntity, Map<UUID, Long>> RAMMED = new java.util.WeakHashMap<>();
	/**
	 * Suites d'un éperonnage (audit 4.H3) : vaisseau éperonné (UUID, chaque membre de son groupe) → éperonneurs. Identités légères
	 * seulement (aucune entité ni joueur retenu) ; entrées échues retirées à chaque fin de tick de leur niveau ({@link #updateBlames}).
	 */
	private static final Map<UUID, Blame> BLAMES = new HashMap<>();

	private static final Map<ShipEntity, List<ShipImpact>> QUEUE = new IdentityHashMap<>();
	/** Chocs en cours de propagation, par vaisseau touché, dans l'ordre d'arrivée (le plus ancien d'abord). */
	private static final Map<ShipEntity, Crash> CRASHES = new LinkedHashMap<>();
	/** Budget restant du tick serveur en cours (blocs), partagé par tous les niveaux. */
	private static int tickBudget = Integer.MAX_VALUE;

	/**
	 * Éperonneurs dont un vaisseau subit les suites (audit 4.H3) : leurs identités ({@link Shooter.Identity}, l'origine d'abord,
	 * aucune alliée de celui qui conduisait le groupe), niveau (récrit au changement de dimension, {@link #onTransferred}), tick du
	 * dernier éperonnage, et vol sur sa lancée ({@link #ballistic}) : faux pour de bon dès qu'un membre de son groupe reçoit une
	 * commande de pilote ou pousse, que le vaisseau s'amarre (un lien de plus que {@link #links}), ou que son groupe reste au repos
	 * ({@link ConstructionSettings#rammingBlameRestSpeed}) depuis {@link #restSince} pendant
	 * {@link ConstructionSettings#rammingBlameRestTicks} ticks.
	 */
	private static final class Blame {
		final List<Shooter.Identity> identities;
		ResourceKey<Level> dimension;
		final long rammedAt;
		boolean ballistic;
		/** Liens d'amarrage du vaisseau au dernier relevé : un de plus, il s'est amarré. */
		int links;
		/** Début du repos en cours, ou {@link Long#MIN_VALUE}. */
		long restSince = Long.MIN_VALUE;

		Blame(List<Shooter.Identity> identities, ResourceKey<Level> dimension, long rammedAt, boolean ballistic, int links) {
			this.identities = identities;
			this.dimension = dimension;
			this.rammedAt = rammedAt;
			this.ballistic = ballistic;
			this.links = links;
		}

		/** Les suites valent-elles encore au tick {@code now} : fenêtre fixe, puis vol sur sa lancée jusqu'au plafond ? */
		boolean active(long now) {
			return now >= rammedAt && (now <= rammedAt + ConstructionSettings.rammingBlameTicks
				|| ballistic && now <= rammedAt + ConstructionSettings.rammingBlameMaxTicks);
		}

		/** Copie pour le vaisseau {@code ship} (morceau d'une scission) : ses propres liens, le repos en cours. */
		Blame copyFor(ShipEntity ship) {
			Blame copy = new Blame(identities, dimension, rammedAt, ballistic, ship.dock().links().size());
			copy.restSince = restSince;
			return copy;
		}
	}

	/**
	 * Choc en cours sur un vaisseau : propagation, responsable des dégâts aux tiers, effet visuel en attente de la première
	 * destruction, explosions des blocs volatils (plafond par choc, file sur plusieurs ticks).
	 */
	private static final class Crash implements CrashBlasts.BlastQueue {
		final ShipEntity owner;
		final CrashPropagation propagation = new CrashPropagation(CrashPropagation.Settings.current());
		final ArrayDeque<CrashBlasts.Blast> blasts = new ArrayDeque<>();
		/** Plafonds des explosions du choc, chaîne comprise : gardés tant qu'une chaîne différée ({@code BlastJobs}) y réserve. */
		final CrashBlasts.BlastBudget budget = new CrashBlasts.BlastBudget();
		/** Repère du groupe : toujours abîmé par les souffles d'un crash « à soi » ({@link #blame} nul). */
		ShipEntity responsible;
		/** Vaisseau qui conduit le groupe ({@link #driverOf}) : tireur des souffles d'un crash « à soi ». */
		ShipEntity driver;
		/**
		 * Tireur des souffles d'un choc dû à un éperonnage (audit 4.B9) : celui de l'éperonneur du tick, ou le groupe restreint par
		 * l'éperonneur dont il subit les suites (4.H3) ; gardé jusqu'à la fin du choc, un tick « à soi » ne l'efface pas. Null : crash
		 * « à soi ».
		 */
		@Nullable Shooter blame;
		/** Vaisseau de l'éperonneur du tick, toujours abîmé par les souffles du choc, ou null. */
		@Nullable ShipEntity rammer;
		double effectEnergy;
		double effectX;
		double effectY;
		double effectZ;
		int destroyed;

		Crash(ShipEntity owner, ShipEntity responsible, ShipEntity driver) {
			this.owner = owner;
			this.responsible = responsible;
			this.driver = driver;
		}

		void addEffect(double energy, double x, double y, double z) {
			if (energy > 0.0) {
				effectEnergy += energy;
				effectX += energy * x;
				effectY += energy * y;
				effectZ += energy * z;
			}
		}

		@Override
		public boolean tryReserve(CrashBlasts.Kind kind) {
			return budget.tryReserve(kind);
		}

		@Override
		public void push(CrashBlasts.Blast blast) {
			blasts.add(blast);
		}

		boolean finished() {
			return propagation.finished() && blasts.isEmpty();
		}
	}

	/**
	 * Ce qu'un vaisseau reçoit d'un autre vaisseau pendant le tick : facteur d'énergie (obstacle de masse infinie qui aurait dû
	 * bouger), éperonneur (null : le vaisseau touché approchait au moins aussi vite) et son tireur (règles des armes).
	 */
	private record Ramming(double scale, @Nullable ShipEntity rammer, @Nullable Shooter shooter, double impulse) {
		static final Ramming NONE = new Ramming(1.0, null, null, 0.0);
	}

	/**
	 * Responsables des chocs d'un groupe pendant un tick (audit 4.H3) : le vaisseau qui le conduit (« soi », {@link #driverOf}) et
	 * l'éperonneur dont il subit les suites. Les tireurs ne sont construits qu'à la première demande (résolution de la construction).
	 */
	private static final class Responsibility {
		final ServerLevel level;
		final ShipEntity frame;
		final ShipEntity driver;
		/** Éperonneurs dont le groupe subit les suites (l'origine d'abord), lus après les éperonnages du tick ; null : aucun. */
		@Nullable List<Shooter.Identity> blame;
		private @Nullable Shooter self;
		private @Nullable Shooter thirdParties;

		Responsibility(ServerLevel level, ShipEntity frame) {
			this.level = level;
			this.frame = frame;
			this.driver = driverOf(frame);
		}

		/** Tireur « soi » : le vaisseau qui conduit le groupe, son pilote, sinon son propriétaire connecté. */
		Shooter self() {
			if (self == null) {
				self = Shooter.ofShip(driver, responsiblePlayer(level, driver));
			}
			return self;
		}

		/** Tireur des dégâts aux tiers (stations, souffles, cratères) : soi, restreint par les éperonneurs dont le groupe subit les suites. */
		Shooter thirdParties() {
			if (thirdParties == null) {
				thirdParties = blame == null ? self() : self().restrictedBy(blame);
			}
			return thirdParties;
		}

		/** Éperonneurs dont le groupe subit les suites, en tireurs (ceux de {@link #thirdParties}) ; vide sans éperonnage. */
		List<Shooter> guards() {
			return blame == null ? List.of() : thirdParties().guards();
		}

		/**
		 * Responsable des blessures des occupants quand le groupe subit les suites d'un éperonnage (null sinon) : le dernier
		 * éperonneur transmis, restreint par les précédents (l'attaquant est celui de l'origine ; sa construction, pas celle du
		 * groupe, est épargnée : les occupants du groupe restent des tiers).
		 */
		@Nullable Shooter rammers() {
			if (blame == null) {
				return null;
			}
			Shooter last = Shooter.of(blame.getLast(), level.getGameTime());
			return blame.size() == 1 ? last : last.restrictedBy(blame.subList(0, blame.size() - 1));
		}

		/**
		 * Le membre {@code member} est-il « soi » : celui qui conduit, un vaisseau sans propriétaire, à un allié du propriétaire de
		 * celui qui conduit ou à son pilote ? Un groupe que personne ne conduit (sans propriétaire ni pilote) est « soi » pour tous.
		 */
		boolean owns(ShipEntity member) {
			// Solo (revue du lot A) : le groupe s'écrase tout entier au nom de son repère, comme avant l'audit.
			if (member == driver || member.owner() == null || !GridAgent.ownerRequired(level.getServer())) {
				return true;
			}
			Shooter self = self();
			return !WeaponRules.answersForEntities(self) || self.alliedWith(level, member.owner(), member.ownerName())
				|| member.owner().equals(self.player());
		}
	}

	private GridDamage() {
	}

	public static void register() {
		ShipImpactListener.register(GridDamage::queueImpacts);
		CollisionCraters.register();
		ServerTickEvents.START_SERVER_TICK.register(server -> tickBudget = ConstructionSettings.impactBlocksPerTick);
		ServerTickEvents.END_LEVEL_TICK.register(GridDamage::apply);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			QUEUE.clear();
			CRASHES.clear();
			RAMMED.clear();
			BLAMES.clear();
		});
		// Niveau déchargé : ses chocs en attente ne seront plus jamais appliqués.
		ServerLevelEvents.UNLOAD.register((server, level) -> {
			QUEUE.keySet().removeIf(ship -> ship.level() == level);
			CRASHES.keySet().removeIf(ship -> ship.level() == level);
			BLAMES.values().removeIf(blame -> blame.dimension == level.dimension());
		});
	}

	/** Écouteur de chocs (pendant la physique) : copie seulement. */
	static void queueImpacts(ShipEntity ship, List<ShipImpact> impacts) {
		if (!ship.level().isClientSide() && !impacts.isEmpty()) {
			QUEUE.computeIfAbsent(ship, key -> new ArrayList<>()).addAll(impacts);
		}
	}

	/** Énergie dissipée au-delà de la vitesse sûre (J) ; nulle à {@code v ≤ V}. */
	public static double dissipatedEnergy(double impulse, double approachSpeed, double safeSpeed) {
		if (!(approachSpeed > safeSpeed) || !(impulse > 0.0)) {
			return 0.0;
		}
		return 0.5 * impulse * (approachSpeed - safeSpeed * safeSpeed / approachSpeed);
	}

	/**
	 * Énergie (J) qui retire un point d'intégrité au bloc {@code state} : {@link ConstructionSettings#impactEnergyPerPoint} ×
	 * {@code clamp((masse / intégrité max) / impactReferenceDensity, 1, impactMaxResistance)}.
	 *
	 * <p>Bloc de plusieurs cases : la masse d'<b>une case</b> ({@link BlockMass#of}, masse du bloc / nombre de cases). Un bloc
	 * fonctionnel ne doit pas résister plus par point que l'armure lourde (dans SE, les machines sont plus fragiles que l'armure) :
	 * avec la masse du bloc entier, la raffinerie (16 t, 691 points, 23 kg par point) atteignait le plafond de 3, au-dessus de
	 * l'armure lourde (5 kg par point : 2) ; par case (1 t, 1,45 kg par point), elle revient à 1, comme d'une case. Les portes de
	 * 2 blocs, sous la densité de référence dans les deux cas, ne changent pas. Un bloc fonctionnel (à block entity) est de plus plafonné
	 * à {@link ConstructionSettings#functionalMaxResistance}, la résistance de l'armure lourde.
	 */
	public static double energyPerPoint(BlockState state, ConstructionDefinition def) {
		double density = BlockMass.of(state) / Math.max(1.0, def.maxIntegrity());
		double reference = ConstructionSettings.impactReferenceDensity > 0.0 ? ConstructionSettings.impactReferenceDensity : 1.0;
		double max = Math.max(1.0, ConstructionSettings.impactMaxResistance);
		if (state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock) {
			max = Math.min(max, Math.max(1.0, ConstructionSettings.functionalMaxResistance));
		}
		double resistance = Mth.clamp(density / reference, 1.0, max);
		return ConstructionSettings.impactEnergyPerPoint * resistance;
	}

	/** Vrai si un choc de ce vaisseau attend encore la suite de sa propagation ou de ses explosions (tests). */
	public static boolean hasPendingCrash(ShipEntity ship) {
		return CRASHES.containsKey(ship);
	}

	/** Tireur des souffles gardé par le choc en cours de ce vaisseau (audit 4.B9), ou null : crash « à soi », aucun choc (tests). */
	public static @Nullable Shooter pendingCrashBlame(ShipEntity ship) {
		Crash crash = CRASHES.get(ship);
		return crash == null ? null : crash.blame;
	}

	/** Vaisseau de l'éperonneur gardé par le choc en cours de ce vaisseau (toujours abîmé par ses souffles), ou null (tests). */
	public static @Nullable ShipEntity pendingCrashRammer(ShipEntity ship) {
		Crash crash = CRASHES.get(ship);
		return crash == null ? null : crash.rammer;
	}

	/**
	 * Fin du tick d'un niveau : suites des éperonnages tenues à jour, chocs en file de ses vaisseaux (graines, blessures), puis
	 * propagations dans le budget du tick.
	 */
	static void apply(ServerLevel level) {
		updateBlames(level);
		if (QUEUE.isEmpty() && CRASHES.isEmpty() && CollisionCraters.pending() == 0) {
			return;
		}
		if (!QUEUE.isEmpty()) {
			List<ShipEntity> ships = new ArrayList<>();
			Iterator<Map.Entry<ShipEntity, List<ShipImpact>>> iterator = QUEUE.entrySet().iterator();
			while (iterator.hasNext()) {
				ShipEntity ship = iterator.next().getKey();
				if (ship.isRemoved()) {
					iterator.remove();
				} else if (ship.level() == level) {
					ships.add(ship);
				}
			}
			// Ordre déterministe (la file est une table d'identité) : identifiant d'entité croissant.
			ships.sort(Comparator.comparingInt(ShipEntity::getId));
			// Un occupant n'est blessé qu'une fois par tick, même si son groupe reçoit des chocs par plusieurs vaisseaux.
			Set<LivingEntity> hurt = new HashSet<>();
			for (ShipEntity ship : ships) {
				List<ShipImpact> impacts = QUEUE.remove(ship);
				Responsibility duty = new Responsibility(level, frameOf(ship));
				Shooter blame = seedImpacts(level, ship, impacts, duty);
				CrashInjuries.apply(level, ship, impacts, blame, duty::self, hurt);
			}
		}
		Iterator<Crash> crashes = CRASHES.values().iterator();
		while (crashes.hasNext() && tickBudget > 0) {
			Crash crash = crashes.next();
			// Un vaisseau retiré (entièrement détruit) garde ses explosions en attente : elles partent quand même.
			if (crash.owner.level() == level) {
				tickBudget -= run(level, crash, tickBudget);
				if (crash.finished()) {
					crashes.remove();
				}
			}
		}
		// Cratères dans le terrain après les dégâts des vaisseaux, dans le reste du budget (au plus quelques-uns par tick).
		if (tickBudget > 0) {
			tickBudget -= CollisionCraters.run(level, tickBudget);
		}
	}

	/**
	 * Applique tout de suite les chocs {@code impacts} reçus par {@code ship} (graines puis propagation, budget d'un tick par
	 * vaisseau touché, hors budget du tick serveur ; le reste éventuel suit aux ticks suivants). Un impact peut désigner un
	 * autre vaisseau que {@code ship} ({@link ShipImpact#owner()} : membre d'un groupe amarré, P8 lot B) : ses points vont aux
	 * blocs de ce membre, dans son repère. Sans blessure des occupants (elle lit la décélération réelle du tick).
	 */
	public static void applyImpacts(ServerLevel level, ShipEntity ship, List<ShipImpact> impacts) {
		seedImpacts(level, ship, impacts, new Responsibility(level, frameOf(ship)));
		for (ShipEntity owner : owners(ship, impacts)) {
			Crash crash = CRASHES.get(owner);
			if (crash != null) {
				run(level, crash, ConstructionSettings.impactBlocksPerTick);
				if (crash.finished()) {
					CRASHES.remove(owner);
				}
			}
		}
	}

	private static List<ShipEntity> owners(ShipEntity ship, List<ShipImpact> impacts) {
		List<ShipEntity> owners = new ArrayList<>();
		for (ShipImpact impact : impacts) {
			ShipEntity owner = impact.owner() != null ? impact.owner() : ship;
			if (!owners.contains(owner)) {
				owners.add(owner);
			}
		}
		return owners;
	}

	/**
	 * Groupe d'impacts qui partagent une vitesse de référence : même obstacle (null : le monde) et même face, l'axe dominant de
	 * la normale de contact et son signe ({@code 0..5}). Un choc à plat se résout sur plusieurs sous-pas et ses points touchés
	 * en dernier ont une approche déjà réduite (COLLISION_DAMAGE.md §1) ; un contact latéral lent du même tick, sur une autre
	 * face, garde sa propre vitesse.
	 */
	private record ReferenceKey(@Nullable UUID other, int face) {
		static ReferenceKey of(ShipImpact impact) {
			Vec3 n = impact.normal();
			double ax = Math.abs(n.x);
			double ay = Math.abs(n.y);
			double az = Math.abs(n.z);
			int face;
			if (ax >= ay && ax >= az) {
				face = n.x >= 0.0 ? 0 : 1;
			} else if (ay >= az) {
				face = n.y >= 0.0 ? 2 : 3;
			} else {
				face = n.z >= 0.0 ? 4 : 5;
			}
			return new ReferenceKey(impact.otherShip(), face);
		}
	}

	/**
	 * Graines des chocs de {@code ship} (vaisseau-repère qui les a reçus) : regroupés par vaisseau touché. Renvoie le responsable
	 * des blessures de ses occupants : le tireur de l'éperonneur principal (le vaisseau qui a éperonné {@code ship} avec la plus
	 * forte impulsion), sinon les éperonneurs dont le groupe subit les suites ({@link Responsibility#rammers}, audit 4.H3), ou null.
	 */
	private static @Nullable Shooter seedImpacts(ServerLevel level, ShipEntity ship, List<ShipImpact> impacts, Responsibility duty) {
		// Vitesse de référence par obstacle (null : le monde) et par face touchée : la plus grande approche de ses points ce tick.
		Map<ReferenceKey, double[]> reference = new HashMap<>();
		for (ShipImpact impact : impacts) {
			double[] speed = reference.computeIfAbsent(ReferenceKey.of(impact), key -> new double[1]);
			speed[0] = Math.max(speed[0], impact.approachSpeed());
		}
		Map<UUID, Ramming> ramming = ramming(level, ship, impacts);
		// Après les éperonnages du tick, qui ont pu la poser.
		duty.blame = currentBlame(level, duty.frame);
		queueCraters(level, ship, impacts, reference, duty);
		ShipEntity mainRammer = null;
		Shooter mainShooter = null;
		double strongest = 0.0;
		for (Ramming entry : ramming.values()) {
			if (entry.rammer() != null && entry.impulse() > strongest) {
				strongest = entry.impulse();
				mainRammer = entry.rammer();
				mainShooter = entry.shooter();
			}
		}
		Map<ShipEntity, List<ShipImpact>> byOwner = new LinkedHashMap<>();
		for (ShipImpact impact : impacts) {
			ShipEntity owner = impact.owner() != null ? impact.owner() : ship;
			byOwner.computeIfAbsent(owner, key -> new ArrayList<>()).add(impact);
		}
		for (Map.Entry<ShipEntity, List<ShipImpact>> entry : byOwner.entrySet()) {
			if (!entry.getKey().isRemoved()) {
				seedOwnImpacts(level, entry.getKey(), duty, mainRammer, mainShooter, entry.getValue(), reference, ramming);
			}
		}
		return mainShooter != null ? mainShooter : duty.rammers();
	}

	/**
	 * Cratères des chocs contre le terrain ({@link CollisionCraters}) : même énergie que les dégâts du vaisseau (par obstacle et
	 * par face), sans rien lui retirer ; seulement contre un bloc du monde qui n'est pas un bloc du mod (une station garde ses
	 * dégâts de choc), au nom du vaisseau qui conduit le groupe, restreint par l'éperonneur dont il subit les suites.
	 */
	private static void queueCraters(ServerLevel level, ShipEntity ship, List<ShipImpact> impacts, Map<ReferenceKey, double[]> reference,
			Responsibility duty) {
		if (!CollisionCraters.enabled(level)) {
			return;
		}
		List<CollisionCraters.Hit> hits = new ArrayList<>();
		for (ShipImpact impact : impacts) {
			if (impact.betweenShips()) {
				continue;
			}
			ReferenceKey key = ReferenceKey.of(impact);
			double energy = dissipatedEnergy(impact.impulse(), reference.get(key)[0], ConstructionSettings.impactSafeSpeed);
			if (energy <= 0.0) {
				continue;
			}
			// Bloc du terrain sous le point de contact, le long de −normale : un contact spéculatif (le choc le plus fort, vu avant
			// d'arriver contre la face) porte encore le point de la coque, jusqu'à près d'un demi-bloc au-dessus de la surface.
			Vec3 surface = null;
			for (double depth = FACE_OFFSET; depth <= 1.0 && surface == null; depth += 0.25) {
				Vec3 probe = impact.worldPoint().subtract(impact.normal().scale(depth));
				BlockPos worldBlock = BlockPos.containing(probe);
				if (level.isOutsideBuildHeight(worldBlock) || !level.isLoaded(worldBlock)) {
					break;
				}
				BlockState state = level.getBlockState(worldBlock);
				if (Constructible.is(state)) {
					break;
				}
				if (!state.isAir()) {
					surface = probe;
				}
			}
			if (surface != null) {
				hits.add(new CollisionCraters.Hit(surface, impact.normal(), energy, key.face()));
			}
		}
		CollisionCraters.queue(level, duty.driver, duty.blame, hits);
	}

	/**
	 * Par autre vaisseau heurté (UUID de son repère) : facteur d'énergie et éperonnage, d'après les vitesses d'avant le choc
	 * (historique des poses, tick précédent) le long de la normale de contact moyenne. Tireur de l'éperonneur : son tireur effectif
	 * ({@link #effectiveShooter}) ; le groupe éperonné en subit les suites ({@link #propagate}).
	 */
	private static Map<UUID, Ramming> ramming(ServerLevel level, ShipEntity ship, List<ShipImpact> impacts) {
		Map<UUID, Vector3d> normals = new HashMap<>();
		Map<UUID, double[]> totals = new HashMap<>();
		for (ShipImpact impact : impacts) {
			if (impact.otherShip() != null) {
				normals.computeIfAbsent(impact.otherShip(), key -> new Vector3d()).add(impact.normal().x * impact.impulse(),
					impact.normal().y * impact.impulse(), impact.normal().z * impact.impulse());
				totals.computeIfAbsent(impact.otherShip(), key -> new double[1])[0] += impact.impulse();
			}
		}
		if (normals.isEmpty()) {
			return Map.of();
		}
		ShipEntity frame = frameOf(ship);
		Map<UUID, Ramming> result = new HashMap<>();
		for (Map.Entry<UUID, Vector3d> entry : normals.entrySet()) {
			if (!(level.getEntity(entry.getKey()) instanceof ShipEntity other) || other.isRemoved()) {
				result.put(entry.getKey(), Ramming.NONE);
				continue;
			}
			ShipEntity otherFrame = frameOf(other);
			double scale = energyScale(frame, otherFrame);
			Vector3d n = entry.getValue();
			if (n.lengthSquared() < 1.0e-18) {
				result.put(entry.getKey(), new Ramming(scale, null, null, totals.get(entry.getKey())[0]));
				continue;
			}
			n.normalize();
			long now = level.getGameTime();
			// La normale va de l'autre vers ce vaisseau : il approchait en allant contre elle, l'autre en la suivant.
			double own = -preImpactVelocity(frame, now).dot(n);
			double theirs = preImpactVelocity(otherFrame, now).dot(n);
			Map<UUID, Long> recent = RAMMED.get(frame);
			Long last = recent == null ? null : recent.get(otherFrame.getUUID());
			ShipEntity rammer = null;
			if (theirs > own + RAMMING_MARGIN || last != null && now - last <= RAMMING_MEMORY_TICKS) {
				rammer = otherFrame;
				RAMMED.computeIfAbsent(frame, key -> new HashMap<>()).put(otherFrame.getUUID(), now);
			} else if (recent != null) {
				recent.remove(otherFrame.getUUID());
			}
			Shooter shooter = rammer == null ? null : effectiveShooter(level, rammer);
			if (shooter != null) {
				propagate(level, frame, shooter, now);
			}
			result.put(entry.getKey(), new Ramming(scale, rammer, shooter, totals.get(entry.getKey())[0]));
		}
		return result;
	}

	/**
	 * Audit 4.H3 : le groupe éperonné de repère {@code frame} subit les suites de l'éperonnage du tireur effectif {@code rammer}
	 * (lui-même et les éperonneurs dont il subit déjà les suites : {@link Shooter#chain}). Sont transmis ceux qui en répondent
	 * (propriétaire ou joueur), dont la construction ne comprend pas le groupe et qui ne sont pas des alliés de celui qui le conduit :
	 * un éperonnage entre alliés, ou par une épave sans responsable, ne change rien, mais un « billard » (B projette A1 sur A2, deux
	 * vaisseaux de A) transmet B à A2. Rien à transmettre : rien ne change. Sinon le dernier éperonnage l'emporte, posé sur chaque
	 * membre du groupe. Multijoueur seulement ({@link GridAgent#ownerRequired}) : en solo, aucune suite (revue du lot A).
	 */
	private static void propagate(ServerLevel level, ShipEntity frame, Shooter rammer, long now) {
		if (!GridAgent.ownerRequired(level.getServer())) {
			return;
		}
		ShipEntity driver = driverOf(frame);
		List<Shooter.Identity> kept = new ArrayList<>();
		for (Shooter.Identity identity : rammer.chain()) {
			if ((identity.owner() != null || identity.player() != null) && !identity.ships().contains(frame.getUUID())
				&& !Crew.sameCrew(level, identity.owner(), identity.ownerName(), driver.owner(), driver.ownerName())) {
				kept.add(identity);
			}
		}
		if (kept.isEmpty()) {
			return;
		}
		List<Shooter.Identity> identities = List.copyOf(kept);
		for (ShipEntity member : members(frame)) {
			BLAMES.put(member.getUUID(), new Blame(identities, level.dimension(), now, true, member.dock().links().size()));
		}
	}

	/** Membres du groupe amarré de repère {@code frame}, ou lui seul. */
	private static List<ShipEntity> members(ShipEntity frame) {
		ShipCluster cluster = frame.dock().cluster();
		return cluster == null ? List.of(frame) : cluster.members();
	}

	/**
	 * Éperonneurs dont le groupe de repère {@code frame} répond de ses chocs (audit 4.H3) : ceux de {@link #activeBlame}, relus contre
	 * celui qui le conduit <b>maintenant</b> (revue du lot A) : les alliés du propriétaire du vaisseau qui le conduit, ou de son pilote,
	 * sont écartés, comme à la transmission ({@link #propagate}). Sinon C, allié de B, qui prend la commande d'un vaisseau éperonné par
	 * B serait jugé avec les règles de B (son équipage épargné). Null : aucun.
	 */
	private static @Nullable List<Shooter.Identity> currentBlame(ServerLevel level, ShipEntity frame) {
		Blame blame = activeBlame(level, frame);
		if (blame == null) {
			return null;
		}
		ShipEntity driver = driverOf(frame);
		ServerPlayer pilot = driver.commander() instanceof ServerPlayer player ? player : null;
		List<Shooter.Identity> kept = null;
		for (int i = 0; i < blame.identities.size(); i++) {
			Shooter.Identity identity = blame.identities.get(i);
			boolean allied = Crew.sameCrew(level, identity.owner(), identity.ownerName(), driver.owner(), driver.ownerName())
				|| pilot != null && (pilot.getUUID().equals(identity.player())
					|| Crew.sameCrew(level, identity.owner(), identity.ownerName(), pilot.getUUID(), pilot.getScoreboardName()));
			if (allied && kept == null) {
				kept = new ArrayList<>(blame.identities.subList(0, i));
			} else if (!allied && kept != null) {
				kept.add(identity);
			}
		}
		if (kept == null) {
			return blame.identities;
		}
		return kept.isEmpty() ? null : List.copyOf(kept);
	}

	/**
	 * Éperonneurs dont le groupe de repère {@code frame} subit encore les suites (audit 4.H3) : l'entrée valide la plus récente de ses
	 * membres (un vaisseau éperonné qui s'amarre en apporte les suites au groupe), ou null.
	 */
	private static @Nullable Blame activeBlame(ServerLevel level, ShipEntity frame) {
		if (BLAMES.isEmpty()) {
			return null;
		}
		long now = level.getGameTime();
		Blame best = null;
		for (ShipEntity member : members(frame)) {
			Blame blame = BLAMES.get(member.getUUID());
			if (blame != null && blame.dimension == level.dimension() && blame.active(now) && (best == null || blame.rammedAt > best.rammedAt)) {
				best = blame;
			}
		}
		return best;
	}

	/**
	 * Fin de tick du niveau (avant tout choc) : vol sur sa lancée de chaque vaisseau qui subit les suites d'un éperonnage (audit 4.H3,
	 * {@link Blame#ballistic}), puis entrées échues retirées. Une commande de pilote ou une poussée d'un membre de son groupe, un
	 * amarrage, un repos durable ou un vaisseau introuvable (détruit, déchargé) y mettent fin ; la fenêtre fixe reste due. Quelques
	 * entrées au plus : une recherche d'entité par entrée et par tick.
	 */
	private static void updateBlames(ServerLevel level) {
		if (BLAMES.isEmpty()) {
			return;
		}
		long now = level.getGameTime();
		ResourceKey<Level> dimension = level.dimension();
		Iterator<Map.Entry<UUID, Blame>> iterator = BLAMES.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Blame> entry = iterator.next();
			Blame blame = entry.getValue();
			if (blame.dimension != dimension) {
				continue;
			}
			if (blame.ballistic) {
				blame.ballistic = level.getEntity(entry.getKey()) instanceof ShipEntity ship && !ship.isRemoved() && ballistic(ship, blame, now);
			}
			if (!blame.active(now)) {
				iterator.remove();
			}
		}
	}

	/**
	 * Le groupe du vaisseau {@code ship} vole-t-il encore sur sa lancée (revue du lot A) : aucune commande de pilote ni poussée d'un
	 * membre (pilote, amortisseurs, programme, régulateur), pas d'amarrage depuis le relevé précédent, pas de repos de
	 * {@link ConstructionSettings#rammingBlameRestTicks} ticks ? Un seul relevé lent (rebond, sommet d'une trajectoire) n'y met pas fin.
	 */
	private static boolean ballistic(ShipEntity ship, Blame blame, long now) {
		ShipEntity frame = frameOf(ship);
		for (ShipEntity member : members(frame)) {
			if (!member.control().inputAt(now).isZero() || member.control().thrustingAt(now)) {
				return false;
			}
		}
		int links = ship.dock().links().size();
		if (links > blame.links) {
			return false;
		}
		blame.links = links;
		if (frame.getVelocity().length() >= ConstructionSettings.rammingBlameRestSpeed) {
			blame.restSince = Long.MIN_VALUE;
		} else if (blame.restSince == Long.MIN_VALUE || blame.restSince > now) {
			blame.restSince = now;
		} else if (now - blame.restSince >= ConstructionSettings.rammingBlameRestTicks) {
			return false;
		}
		return true;
	}

	/**
	 * Scission (audit 4.H3) : le morceau {@code child} détaché de {@code old} hérite des suites d'éperonnage du groupe de {@code old}
	 * (sinon un morceau, nouvelle entité, en sortirait libre). Appelé par {@code ShipSplitter} une fois le morceau ajouté au niveau.
	 */
	public static void onSplit(ShipEntity old, ShipEntity child) {
		if (!(old.level() instanceof ServerLevel level)) {
			return;
		}
		Blame blame = activeBlame(level, frameOf(old));
		if (blame != null) {
			BLAMES.put(child.getUUID(), blame.copyFor(child));
		}
	}

	/**
	 * Changement de dimension (revue du lot A) : le vaisseau {@code ship}, recréé dans son nouveau niveau avec le même UUID
	 * ({@code ShipTransfer}, seul ou membre d'un groupe), y emporte les suites d'éperonnage dont il répond. Sans quoi l'entrée gardait
	 * l'ancienne dimension : ignorée, puis retirée, et le crash qui suivait la transition comptait « à soi ».
	 */
	public static void onTransferred(ShipEntity ship) {
		Blame blame = BLAMES.get(ship.getUUID());
		if (blame != null) {
			blame.dimension = ship.level().dimension();
		}
	}

	/**
	 * Vaisseau qui conduit le groupe amarré du repère {@code frame} (audit 4.H3, remorquage) : son membre de commande (celui dont
	 * le pilote a donné la dernière commande, D4 ; {@link ShipCluster#controlMember}), sinon le repère lui-même. En solo
	 * ({@link GridAgent#ownerRequired}), toujours le repère, comme avant l'audit.
	 */
	public static ShipEntity driverOf(ShipEntity frame) {
		if (!GridAgent.ownerRequired(frame.level().getServer())) {
			return frame;
		}
		ShipCluster cluster = frame.dock().cluster();
		ShipEntity control = cluster == null ? null : cluster.controlMember();
		return control != null && !control.isRemoved() && cluster.contains(control) ? control : frame;
	}

	/**
	 * Tireur effectif du groupe de repère {@code frame} pour les dégâts qu'il cause : le vaisseau qui le conduit
	 * ({@link #driverOf}) avec son joueur responsable ({@link #responsiblePlayer}), restreint par les éperonneurs dont il subit encore
	 * les suites ({@link Shooter#restrictedBy}, audit 4.H3).
	 */
	static Shooter effectiveShooter(ServerLevel level, ShipEntity frame) {
		ShipEntity driver = driverOf(frame);
		Shooter self = Shooter.ofShip(driver, responsiblePlayer(level, driver));
		List<Shooter.Identity> blame = currentBlame(level, frame);
		return blame == null ? self : self.restrictedBy(blame);
	}

	/** Repère du groupe amarré du vaisseau, ou lui-même. */
	public static ShipEntity frameOf(ShipEntity ship) {
		ShipCluster cluster = ship.dock().cluster();
		return cluster == null ? ship : cluster.frame();
	}

	/** Masse du groupe amarré du vaisseau (kg), ou la sienne. */
	public static double groupMass(ShipEntity ship) {
		ShipCluster cluster = ship.dock().cluster();
		if (cluster == null) {
			return ship.getMass();
		}
		double mass = 0.0;
		for (ShipEntity member : cluster.members()) {
			mass += member.getMass();
		}
		return mass;
	}

	/** Vitesse du vaisseau avant les chocs de ce tick : celle du tick précédent (historique), sinon l'actuelle. */
	private static Vector3dc preImpactVelocity(ShipEntity ship, long now) {
		ShipPoseHistory.Entry entry = ship.poseHistory().entry(now - 1);
		return entry != null ? entry.velocity() : ship.getVelocity();
	}

	/**
	 * Facteur d'énergie d'un choc entre les groupes de {@code a} et {@code b} : si l'un a servi d'obstacle de masse infinie ce
	 * tick (non simulé) alors qu'il aurait dû bouger (ni ancré, ni garé, ni groupe figé), l'énergie dissipée contre ce mur vaut
	 * {@code ½·M_mobile·v²} au lieu de {@code ½·m_réduite·v²} : facteur {@code M_obstacle / (M_a + M_b)}.
	 */
	private static double energyScale(ShipEntity a, ShipEntity b) {
		boolean simulatedA = a.wasSimulatedLastTick();
		boolean simulatedB = b.wasSimulatedLastTick();
		if (simulatedA == simulatedB) {
			return 1.0;
		}
		ShipEntity obstacle = simulatedA ? b : a;
		if (obstacle.isAnchored() || obstacle.isParked() || obstacle.dock().physicsMode(obstacle) == ShipDockState.PhysicsMode.FROZEN) {
			return 1.0;
		}
		double massA = groupMass(a);
		double massB = groupMass(b);
		double total = massA + massB;
		return total > 0.0 ? groupMass(obstacle) / total : 1.0;
	}

	/**
	 * Impacts des blocs d'un même vaisseau {@code owner} ({@code duty} : responsables du groupe qui les a reçus, celui qui le
	 * conduit répondant de la part « monde » ; {@code rammer} et {@code rammerShooter} : son éperonneur principal et son tireur,
	 * responsable des explosions de ses blocs volatils s'il y en a un). Part « monde » appliquée tout de suite ; part du vaisseau
	 * déposée en graines sur ses blocs touchés.
	 *
	 * <p>Un bloc n'est abîmé que si, à sa position monde, l'éperonneur de cet obstacle (son tireur effectif, protections du monde de
	 * ses gardes comprises), sinon chacun des éperonneurs dont le groupe subit les suites (audit 4.H3), le pourrait avec ses armes :
	 * règles du vaisseau une fois par éperonneur, protections du monde à chaque bloc touché (audit 4.B8 : avant, au premier point de
	 * contact seulement). Membre d'un autre que celui qui conduit (remorquage) : les règles des armes de ce dernier aussi.
	 */
	private static void seedOwnImpacts(ServerLevel level, ShipEntity owner, Responsibility duty, @Nullable ShipEntity rammer,
			@Nullable Shooter rammerShooter, List<ShipImpact> impacts, Map<ReferenceKey, double[]> reference, Map<UUID, Ramming> ramming) {
		if (owner.gridContext() == null || owner.isUnreadable()) {
			return;
		}
		ShipTransform pose = owner.getTransform();
		// Graines par bloc touché : énergie, puis direction pondérée par l'énergie (repère local).
		Long2ObjectOpenHashMap<double[]> seeds = new Long2ObjectOpenHashMap<>();
		Long2DoubleOpenHashMap worldEnergy = new Long2DoubleOpenHashMap();
		// Plusieurs échantillons touchent le même bloc du monde : sa nature n'est lue qu'une fois par appel.
		Long2BooleanOpenHashMap station = new Long2BooleanOpenHashMap();
		// Éperonné par un autre : règles de ce vaisseau une fois par éperonneur (les protections du monde, à chaque bloc).
		Map<Shooter, Boolean> permitted = new IdentityHashMap<>();
		// Remorquage : membre d'un autre que celui qui conduit le groupe, règles des armes de ce dernier (une fois).
		boolean own = duty.owns(owner);
		Boolean towed = null;
		double effectEnergy = 0.0;
		double ex = 0.0;
		double ey = 0.0;
		double ez = 0.0;
		for (ShipImpact impact : impacts) {
			Ramming rule = impact.otherShip() == null ? Ramming.NONE : ramming.getOrDefault(impact.otherShip(), Ramming.NONE);
			double energy = rule.scale()
				* dissipatedEnergy(impact.impulse(), reference.get(ReferenceKey.of(impact))[0], ConstructionSettings.impactSafeSpeed);
			if (energy <= 0.0) {
				continue;
			}
			// La normale va de l'obstacle vers le vaisseau : un pas le long d'elle entre dans le bloc du vaisseau.
			Vec3 localNormal = pose.toLocalDir(impact.normal());
			long local = BlockPos.containing(impact.localPoint().add(localNormal.scale(FACE_OFFSET))).asLong();
			List<Shooter> guards = rule.shooter() != null ? List.of(rule.shooter()) : duty.guards();
			if (!guards.isEmpty() || !own) {
				BlockPos world = ShipProtection.worldPos(owner, BlockPos.of(local));
				if (!own) {
					if (towed == null) {
						towed = WeaponRules.mayDamageShipOfAnyConstruct(level, duty.self(), owner);
					}
					if (!towed || !duty.self().mayBreakAt(level, world)) {
						continue;
					}
				}
				if (!guardsPermit(level, guards, permitted, owner, world)) {
					// Éperonné, ou projeté par un éperonnage, là où une arme d'un éperonneur n'aurait pas le droit d'abîmer : rien pour ce bloc.
					continue;
				}
			}
			double shipShare = 1.0;
			if (impact.betweenShips()) {
				shipShare = ShipSettings.shipShipShare;
			} else {
				BlockPos worldBlock = BlockPos.containing(impact.worldPoint().subtract(impact.normal().scale(FACE_OFFSET)));
				long world = worldBlock.asLong();
				// Hors de la hauteur de construction, pas de bloc du monde (et la clé replierait la case : P6C_DESIGN §D.3).
				boolean constructible = !level.isOutsideBuildHeight(worldBlock) && station.computeIfAbsent(world, key -> {
					BlockPos pos = BlockPos.of(key);
					return level.isLoaded(pos) && Constructible.is(level.getBlockState(pos));
				});
				if (constructible) {
					worldEnergy.addTo(world, energy * ConstructionSettings.worldBlockShare);
					shipShare = 1.0 - ConstructionSettings.worldBlockShare;
				}
			}
			double shipEnergy = energy * shipShare;
			double[] seed = seeds.computeIfAbsent(local, key -> new double[4]);
			seed[0] += shipEnergy;
			seed[1] += shipEnergy * localNormal.x;
			seed[2] += shipEnergy * localNormal.y;
			seed[3] += shipEnergy * localNormal.z;
			// Effet : l'énergie du choc de ce côté (entre vaisseaux, la part de chacun : un seul effet complet pour la paire).
			double shown = impact.betweenShips() ? shipEnergy : energy;
			effectEnergy += shown;
			ex += shown * impact.worldPoint().x;
			ey += shown * impact.worldPoint().y;
			ez += shown * impact.worldPoint().z;
		}
		applyWorldShare(level, duty, worldEnergy);
		if (seeds.isEmpty()) {
			return;
		}
		Crash crash = CRASHES.computeIfAbsent(owner, key -> new Crash(owner, duty.frame, duty.driver));
		Shooter blame = rammerShooter != null ? rammerShooter : duty.blame != null ? duty.thirdParties() : null;
		crash.responsible = duty.frame;
		crash.driver = duty.driver;
		// Audit 4.B9 : un tick « à soi » n'efface pas l'éperonneur d'un choc en cours, ni un tick de suites le vaisseau de l'éperonneur
		// (toujours abîmé par les souffles). En solo, réécrits à chaque tick comme avant l'audit (revue du lot A).
		boolean retain = GridAgent.ownerRequired(level.getServer());
		if (blame != null || !retain) {
			crash.blame = blame;
			if (rammerShooter != null || !retain) {
				crash.rammer = rammer;
			}
		}
		crash.addEffect(effectEnergy, effectEnergy > 0.0 ? ex / effectEnergy : 0.0, effectEnergy > 0.0 ? ey / effectEnergy : 0.0,
			effectEnergy > 0.0 ? ez / effectEnergy : 0.0);
		// Graines dans l'ordre des clés : résultat indépendant de l'ordre des impacts.
		long[] keys = seeds.keySet().toLongArray();
		Arrays.sort(keys);
		for (long key : keys) {
			double[] seed = seeds.get(key);
			crash.propagation.seed(BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key), seed[0], seed[1], seed[2], seed[3]);
		}
	}

	/**
	 * Les éperonneurs {@code guards} pourraient-ils tous abîmer le bloc du vaisseau {@code owner} à la position monde {@code world} :
	 * règles du vaisseau (une fois par éperonneur, {@code permitted}) et protections du monde ({@link Shooter#mayBreakAt}, gardes
	 * comprises) ?
	 */
	private static boolean guardsPermit(ServerLevel level, List<Shooter> guards, Map<Shooter, Boolean> permitted, ShipEntity owner, BlockPos world) {
		for (Shooter guard : guards) {
			if (!permitted.computeIfAbsent(guard, key -> WeaponRules.mayDamageShip(level, key, owner)) || !guard.mayBreakAt(level, world)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Part « monde » : blocs constructibles du monde touchés (stations), seuls, au nom du vaisseau qui conduit le groupe
	 * ({@code duty}) : rien sans propriétaire ni pilote sur un serveur multijoueur, et seulement là où son pilote (sinon le faux
	 * joueur de son propriétaire) aurait le droit de casser ({@link Shooter#mayBreakAt}), et chacun de ses éperonneurs aussi s'il en
	 * subit les suites (audit 4.H3 : la base d'un joueur ne cède pas au vaisseau qu'on y a projeté).
	 */
	private static void applyWorldShare(ServerLevel level, Responsibility duty, Long2DoubleOpenHashMap worldEnergy) {
		if (worldEnergy.isEmpty()) {
			return;
		}
		StaticGridManager grids = StaticGridManager.get(level);
		Shooter shooter = null;
		List<BlockPos> targets = new ArrayList<>(worldEnergy.size());
		List<Float> amounts = new ArrayList<>(worldEnergy.size());
		for (Long2DoubleMap.Entry entry : worldEnergy.long2DoubleEntrySet()) {
			BlockPos pos = BlockPos.of(entry.getLongKey());
			BlockState state = level.getBlockState(pos);
			ConstructionDefinition def = ConstructionDefinitions.get(state);
			if (def != null) {
				targets.add(pos);
				amounts.add((float) (entry.getDoubleValue() / energyPerPoint(state, def)));
			}
		}
		// Bloc de plusieurs cases : un contact de face qui touche plusieurs cases (raffinerie heurtée de face : jusqu'à 8) leur donne
		// chacune une part de l'énergie du choc ; ces parts s'additionnent sur l'entrée de la case principale (les souffles, eux,
		// gardent la case la plus touchée : MultiCellBlock#mergeByOwner).
		MultiCellBlock.sumByOwner(targets, amounts, level::getBlockState);
		Supplier<BlastJobs.Chain> chain = null;
		for (int i = 0; i < targets.size(); i++) {
			BlockPos pos = targets.get(i);
			double points = amounts.get(i);
			if (points >= ConstructionSettings.impactMinPoints) {
				if (shooter == null) {
					shooter = duty.thirdParties();
				}
				if (WeaponRules.accountable(level, shooter) && shooter.mayBreakAt(level, pos)) {
					// Réacteur de station qui cède (docs/REACTOR_EXPLOSION_DESIGN.md §E) : il explose, le vaisseau responsable compris
					// (règles physiques, D3) ; les réservoirs et les lance-missiles d'une station heurtée n'explosent pas.
					GridContext context = grids.contextAt(pos);
					if (chain == null) {
						Shooter blame = shooter;
						chain = BlastJobs.lazyChain(level, () -> blame, null);
					}
					CrashBlasts.Blast blast = CrashBlasts.prepare(context, pos, (float) points, chain, true);
					ConstructionRules.DamageResult result = ConstructionService.damage(context, pos, (float) points, level.getRandom());
					if (blast != null && result != null && result.destroyed()) {
						chain.get().push(blast);
					}
				}
			}
		}
	}

	/**
	 * Avance un choc : propagation d'au plus {@code budget} blocs, dégâts décidés appliqués, effet joué à la première
	 * destruction, puis explosions en attente tant que le budget le permet ({@value #BLAST_COST} blocs chacune). Renvoie le
	 * coût consommé.
	 */
	private static int run(ServerLevel level, Crash crash, int budget) {
		ShipEntity owner = crash.owner;
		GridContext context = owner.isRemoved() || owner.isUnreadable() ? null : owner.gridContext();
		if (context == null) {
			// Vaisseau retiré, illisible ou sans grille : plus de propagation (ses explosions en attente partent encore).
			crash.propagation.abandon();
		}
		int used = 0;
		int destroyedNow = 0;
		if (context != null && !crash.propagation.finished()) {
			crash.propagation.run(new ShipView(owner), budget);
			used += crash.propagation.processed();
			int[] destroyed = {0};
			crash.propagation.drainDamage(ConstructionSettings.impactMinPoints, (x, y, z, points, total, willBreak) -> {
				BlockPos pos = new BlockPos(x, y, z);
				BlockState state = owner.getBlockState(pos);
				if (!Constructible.is(state)) {
					// Bloc vanilla embarqué (chantier vanilla-armor) : usure, ou destruction tout de suite, butin à 30 %, contenu entier.
					if (VanillaBlockDamage.crashShip(level, owner, pos, state, points, willBreak, level.getRandom())) {
						destroyed[0]++;
					}
					return;
				}
				// Bloc volatil qui va céder : son contenu est consommé par l'explosion (rien n'est lâché), dans le plafond du choc.
				CrashBlasts.Blast blast = willBreak ? CrashBlasts.prepareBreaking(context, pos, () -> crash, false) : null;
				float amount = (float) points + (willBreak ? DESTROY_MARGIN : 0.0F);
				ConstructionRules.DamageResult result = ConstructionService.damage(context, pos, amount, level.getRandom());
				if (result != null && result.destroyed()) {
					destroyed[0]++;
					if (blast != null) {
						crash.push(blast);
					}
				}
			});
			destroyedNow = destroyed[0];
			crash.destroyed += destroyedNow;
		}
		if (destroyedNow > 0 && crash.effectEnergy > 0.0) {
			Vec3 at = new Vec3(crash.effectX, crash.effectY, crash.effectZ).scale(1.0 / crash.effectEnergy);
			CrashEffects.play(level, at, crash.effectEnergy);
			crash.effectEnergy = 0.0;
			crash.effectX = 0.0;
			crash.effectY = 0.0;
			crash.effectZ = 0.0;
		}
		int detonated = 0;
		if (!crash.blasts.isEmpty() && budget - used >= BLAST_COST) {
			ShipEntity responsible = crash.responsible.isRemoved() ? owner : crash.responsible;
			// Éperonnage (audit 4.B9, 4.H3) : le tireur gardé par le choc, l'éperonneur du tick toujours abîmé ; sinon le vaisseau qui
			// conduit le groupe pour tireur, le repère toujours abîmé.
			Shooter shooter;
			ShipEntity second;
			if (crash.blame != null) {
				shooter = crash.blame;
				second = crash.rammer == null || crash.rammer.isRemoved() ? null : crash.rammer;
			} else {
				ShipEntity driver = crash.driver.isRemoved() ? responsible : crash.driver;
				shooter = Shooter.ofShip(driver, responsiblePlayer(level, driver));
				second = responsible == owner ? null : responsible;
			}
			while (!crash.blasts.isEmpty() && budget - used >= BLAST_COST) {
				CrashBlasts.explode(level, owner, second, shooter, crash.blasts.poll(), crash);
				used += BLAST_COST;
				detonated++;
			}
		}
		if ((destroyedNow > 0 || detonated > 0) && SpaceCraft.LOGGER.isDebugEnabled()) {
			SpaceCraft.LOGGER.debug("Choc du vaisseau {} : {} détruit(s) ce tick ({} en tout), {} explosion(s){}", owner.getId(), destroyedNow, crash.destroyed,
				detonated, crash.finished() ? "" : ", suite au tick suivant");
		}
		return used;
	}

	/**
	 * Blocs d'un vaisseau vus par la propagation : intégrité restante et résistance au choc des blocs constructibles et des blocs vanilla
	 * (sur leur résistance à bord, {@link VanillaBlockDamage#crashIntegrity}) ; un bloc immunisé est inerte.
	 */
	private static final class ShipView implements CrashPropagation.BlockView {
		private final ShipEntity ship;
		private final ShipBlockStorage storage;
		private final ShipBlockGetter getter;

		ShipView(ShipEntity ship) {
			this.ship = ship;
			this.storage = ship.getStorage();
			this.getter = new ShipBlockGetter(storage);
		}

		@Override
		public double integrity(int x, int y, int z) {
			BlockState state = storage.getBlockState(x, y, z);
			if (state.isAir()) {
				return CrashPropagation.AIR;
			}
			if (!Constructible.is(state)) {
				// Bloc vanilla : résistance à bord moins son usure ; immunisé (bedrock, barrière…), il transmet tout.
				double integrity = VanillaBlockDamage.crashIntegrity(ship, getter, new BlockPos(x, y, z), state);
				return integrity > 0.0 ? integrity : CrashPropagation.INERT;
			}
			ConstructionDefinition def = ConstructionDefinitions.get(state);
			if (def == null) {
				return CrashPropagation.INERT;
			}
			// Case secondaire rattachée : la propagation la ramène à sa case principale (owner) et ne lit que celle-ci ; lue
			// directement, elle donne l'intégrité commune du bloc.
			BlockPos pos = new BlockPos(x, y, z);
			BlockPos main = MultiCellBlock.linkedMain(pos, state, storage::getBlockState);
			if (main != null) {
				return integrity(main.getX(), main.getY(), main.getZ());
			}
			// Débris d'un bloc à empreinte (case orpheline) : il cède au moindre choc sans l'amortir (il disparaît sans rien rendre),
			// au lieu d'absorber l'intégrité pleine d'un bloc entier.
			if (MultiCellBlock.isDebris(pos, state, storage::getBlockState)) {
				return 1.0e-3;
			}
			ConstructionState current = ConstructionAccess.read(def, state, ship.getConstructionState(pos));
			return Math.max(current.integrity(), 1.0e-3);
		}

		@Override
		public double energyPerPoint(int x, int y, int z) {
			BlockState state = storage.getBlockState(x, y, z);
			ConstructionDefinition def = ConstructionDefinitions.get(state);
			return def == null ? ConstructionSettings.impactEnergyPerPoint : GridDamage.energyPerPoint(state, def);
		}

		/**
		 * Bloc de plusieurs cases (porte de 2 blocs, caisson et rideau, bloc à empreinte) : toutes ses cases rattachées partagent la
		 * cellule de propagation de la case principale, qui absorbe sur l'intégrité commune, comptée une fois (une raffinerie heurtée
		 * par le flanc encaisse le choc, au lieu de le laisser traverser ses cases secondaires vers les blocs derrière elle).
		 */
		@Override
		public long owner(int x, int y, int z) {
			BlockState state = storage.getBlockState(x, y, z);
			if (!(state.getBlock() instanceof MultiCellBlock)) {
				return BlockPos.asLong(x, y, z);
			}
			BlockPos main = MultiCellBlock.linkedMain(new BlockPos(x, y, z), state, storage::getBlockState);
			return main == null ? BlockPos.asLong(x, y, z) : main.asLong();
		}
	}

	/**
	 * Responsable des dégâts physiques que cause le vaisseau {@code ship} en bougeant (coque contre un joueur, audit 4.H4) : le
	 * tireur effectif de son groupe ({@link #effectiveShooter} : celui qui le conduit, restreint par l'éperonneur dont il subit
	 * encore les suites, 4.H3).
	 */
	public static Shooter blameOf(ServerLevel level, ShipEntity ship) {
		return effectiveShooter(level, frameOf(ship));
	}

	/** Joueur responsable d'un vaisseau : le pilote aux commandes, sinon le propriétaire s'il est connecté, sinon null. */
	public static @Nullable ServerPlayer responsiblePlayer(ServerLevel level, ShipEntity ship) {
		if (ship.commander() instanceof ServerPlayer pilot) {
			return pilot;
		}
		UUID owner = ship.owner();
		return owner == null ? null : level.getServer().getPlayerList().getPlayer(owner);
	}

	/**
	 * Le bloc du monde {@code pos} peut-il être cassé au nom de {@code responsible} ? Avec un joueur : il aurait le droit de le
	 * casser (spawn et bordure, mode aventure, mods de protection consultés sans annonce d'annulation). Sans : hors de la zone
	 * protégée du spawn et dans la bordure.
	 */
	public static boolean worldDamageAllowed(ServerLevel level, @Nullable ServerPlayer responsible, BlockPos pos) {
		if (responsible != null) {
			return vanillaWorldDamageAllowed(level, responsible, pos)
				&& PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(level, responsible, pos, level.getBlockState(pos), level.getBlockEntity(pos));
		}
		return level.getWorldBorder().isWithinBounds(pos) && !isSpawnProtected(level, pos);
	}

	/**
	 * Protections vanilla seules de {@link #worldDamageAllowed} pour le joueur {@code agent} : zone protégée du spawn et bordure
	 * ({@code mayInteract}), mode aventure ou spectateur ; les mods de protection ({@code PlayerBlockBreakEvents.BEFORE}) ne sont pas
	 * consultés. Terrain abîmé par les flammes, les volatils et les cratères (D1, audit du 2026-12-05, {@code TerrainClaims}).
	 */
	public static boolean vanillaWorldDamageAllowed(ServerLevel level, ServerPlayer agent, BlockPos pos) {
		return level.mayInteract(agent, pos) && !agent.blockActionRestricted(level, pos, agent.gameMode());
	}

	/**
	 * Zone protégée du spawn, sans joueur (règle de {@code DedicatedServer#isUnderSpawnProtection} : serveur dédié, au moins
	 * un opérateur, rayon positif, dimension du point d'apparition, distance de Tchebychev horizontale).
	 */
	static boolean isSpawnProtected(ServerLevel level, BlockPos pos) {
		MinecraftServer server = level.getServer();
		if (!(server instanceof DedicatedServer dedicated) || server.getPlayerList().getOps().isEmpty() || dedicated.spawnProtectionRadius() <= 0) {
			return false;
		}
		LevelData.RespawnData respawn = level.getRespawnData();
		if (level.dimension() != respawn.dimension()) {
			return false;
		}
		BlockPos spawn = respawn.pos();
		return Math.max(Math.abs(pos.getX() - spawn.getX()), Math.abs(pos.getZ() - spawn.getZ())) <= dedicated.spawnProtectionRadius();
	}
}
