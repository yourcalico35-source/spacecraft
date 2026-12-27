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
import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.Crew;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.shield.ShieldGuard;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.CrashInjuries;
import com.spacecraft.ship.attach.ShipPoseHistory;
import com.spacecraft.ship.collision.ShipImpact;
import com.spacecraft.ship.collision.ShipImpactListener;
import com.spacecraft.ship.collision.ShipPushes;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.dock.ShipDockState;
import com.spacecraft.ship.interact.ShipBlockGetter;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.physics.GravityField;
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
import net.minecraft.world.entity.player.Player;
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
 * Armes coupées ({@link WeaponRules#sparesOthers}), lâcher un vaisseau saisi vaut un éperonnage par son remorqueur ({@link #onLetGo}),
 * et le pousser sans le heurter aussi, dès que l'élan donné dépasse la vitesse sûre ({@link #pushed}) ; un vaisseau ou un occupant que
 * l'éperonneur ne peut pas abîmer s'abîme encore à sa propre vitesse, celle qu'il aurait eue sans lui ({@link Responsibility#ownSpeed}).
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
	/** Durée d'un tick (s). */
	private static final double TICK = 0.05;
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
	/**
	 * Armes coupées : poussées du tick (vaisseau-repère poussé → repère du pousseur → impulsion, N·s), et élan qu'un groupe (UUID de son
	 * repère) a ainsi reçu de vaisseaux non alliés sans atteindre encore {@link ConstructionSettings#impactSafeSpeed} ({@link #pushed}).
	 */
	private static final Map<ShipEntity, Map<UUID, Vector3d>> PUSHES = new IdentityHashMap<>();
	private static final Map<UUID, Nudge> NUDGES = new HashMap<>();
	/** Élan (m/s) sous lequel une poussée ne compte pas pour un tick, et sous lequel un cumul est oublié. */
	private static final double PUSH_NOISE = 1.0e-3;
	private static final double NUDGE_FORGOTTEN = 0.05;
	/** Vaisseau sans propriétaire (UUID) → dernier joueur qui l'a commandé, armes coupées ({@link #notePilot}). */
	private static final Map<UUID, LastPilot> LAST_PILOTS = new HashMap<>();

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
	 * {@link ConstructionSettings#rammingBlameRestTicks} ticks. {@link #push} et {@link #fall} : ce que sa vitesse doit à l'éperonnage.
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
		/** Élan (m/s) reçu des éperonneurs, tant que le vaisseau l'a encore ({@link #settle}). */
		final Vector3d push = new Vector3d();
		/** Vitesse (m/s) prise en tombant depuis, tant qu'il l'a encore ; nulle si {@link #falls} est faux. */
		final Vector3d fall = new Vector3d();
		/** La chute qui suit est-elle due à l'éperonnage (assez fort pour faire perdre pied, ou vaisseau lâché par son remorqueur) ? */
		boolean falls;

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
			copy.push.set(push);
			copy.fall.set(fall);
			copy.falls = falls;
			return copy;
		}

		/**
		 * Un tick de plus : la chute gagne {@code gravity} (m/s²), puis élan et chute sont ramenés à ce que la vitesse {@code velocity} d'avant
		 * les chocs du tick en garde encore. Un élan freiné, ou perdu dans un mur, n'excuse plus la vitesse reprise ensuite ; un vaisseau
		 * en vol stationnaire ne « tombe » pas.
		 */
		void settle(Vector3dc velocity, Vector3dc gravity) {
			keep(push, velocity);
			if (falls) {
				keep(fall.fma(TICK, gravity), velocity);
			}
		}

		/** L'un de ces responsables y figure-t-il déjà ? */
		boolean holds(List<Shooter.Identity> others) {
			for (Shooter.Identity other : others) {
				for (Shooter.Identity identity : identities) {
					if (identity.sameAs(other)) {
						return true;
					}
				}
			}
			return false;
		}

		/** Ramène l'élan {@code part} à ce que la vitesse {@code velocity} en garde. */
		static void keep(Vector3d part, Vector3dc velocity) {
			double length = part.length();
			if (length > 1.0e-6) {
				part.mul(Mth.clamp(velocity.dot(part) / (length * length), 0.0, 1.0));
			} else {
				part.zero();
			}
		}
	}

	/** Élan reçu de vaisseaux non alliés, encore trop faible pour valoir un éperonnage ({@link #NUDGES}). */
	private record Nudge(ResourceKey<Level> dimension, Vector3d push) {
	}

	/** Dernier joueur aux commandes d'un vaisseau sans propriétaire, et tick où il y était ({@link #LAST_PILOTS}). */
	private record LastPilot(UUID player, long tick) {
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
		/** Celui qui conduit, seul à répondre des souffles envers ce vaisseau quand les suites ne l'épargnent plus ; null sinon. */
		@Nullable Shooter self;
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

		@Override
		public @Nullable Shooter answersForOrigin() {
			return self;
		}

		boolean finished() {
			return propagation.finished() && blasts.isEmpty();
		}
	}

	/**
	 * Ce qu'un vaisseau reçoit d'un autre vaisseau pendant le tick : facteur d'énergie (obstacle de masse infinie qui aurait dû
	 * bouger), éperonneur (null : le vaisseau touché approchait au moins aussi vite) et son tireur (règles des armes) ; {@code struck} :
	 * l'éperonneur fonçait encore sur lui à ce tick (faux : il l'a éperonné il y a peu, {@link #RAMMING_MEMORY_TICKS}).
	 */
	private record Ramming(double scale, @Nullable ShipEntity rammer, @Nullable Shooter shooter, double impulse, boolean struck) {
		static final Ramming NONE = new Ramming(1.0, null, null, 0.0, false);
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
		/** Ces suites épargnent-elles encore les vaisseaux du groupe, armes coupées ({@link ConstructionSettings#rammingSpareTicks}) ? */
		boolean spared;
		/** Suites en cours, alliés compris, et chocs du tick avec d'autres vaisseaux ({@link #ownSpeed}). */
		@Nullable Blame aftermath;
		Map<UUID, Ramming> ramming = Map.of();
		private @Nullable Shooter self;
		private @Nullable Shooter thirdParties;
		/** Responsables des vaisseaux rencontrés pendant le tick, à la demande ({@link #met(UUID)}). */
		private final Map<UUID, Shooter> met = new HashMap<>(2);

		Responsibility(ServerLevel level, ShipEntity frame) {
			this.level = level;
			this.frame = frame;
			this.driver = driverOf(frame);
		}

		/** Tireur « soi » : le vaisseau qui conduit le groupe, son pilote, sinon son propriétaire connecté. */
		Shooter self() {
			if (self == null) {
				self = shooterOf(level, driver);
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
		 * Vitesse propre (m/s) du groupe dans ses chocs {@code impacts} du tick : la plus grande approche qu'il y aurait mise sans
		 * l'éperonnage qu'il subit, sa vitesse d'avant le choc moins l'élan reçu et la chute qui a suivi ({@link Blame#push},
		 * {@link Blame#fall}). Zéro contre celui qui l'éperonne à ce tick. Être éperonné n'excuse donc pas son propre crash : ni celui du
		 * vaisseau qu'un complice a frôlé, ni celui d'un pilote qui fonce dans un vaisseau garé (garé, il n'éperonne personne).
		 */
		double ownSpeed(List<ShipImpact> impacts) {
			double most = 0.0;
			for (ShipImpact impact : impacts) {
				most = Math.max(most, ownSpeed(impact));
			}
			return most;
		}

		/** Vitesse propre (m/s) du groupe dans ce seul choc. */
		double ownSpeed(ShipImpact impact) {
			if (impact.otherShip() != null && ramming.getOrDefault(impact.otherShip(), Ramming.NONE).struck()) {
				return 0.0;
			}
			Vec3 n = impact.normal();
			double speed = -preImpactVelocity(frame, level.getGameTime()).dot(n.x, n.y, n.z);
			if (aftermath != null) {
				speed -= Math.max(0.0, -aftermath.push.dot(n.x, n.y, n.z) - aftermath.fall.dot(n.x, n.y, n.z));
			}
			return Math.max(0.0, speed);
		}

		/**
		 * Armes coupées, un vaisseau dont le responsable doit épargner {@code player} ({@link WeaponRules#sparesPlayer}) participe-t-il à
		 * ces chocs ? Même s'il n'éperonne personne : de face, le plus lent des deux donne encore sa vitesse au choc.
		 */
		boolean meetsStranger(Player player, List<ShipImpact> impacts) {
			if (!WeaponRules.sparesOthers(level)) {
				return false;
			}
			for (ShipImpact impact : impacts) {
				if (impact.otherShip() != null && WeaponRules.sparesPlayer(level, met(impact.otherShip()), player)) {
					return true;
				}
			}
			return false;
		}

		/** Responsable du vaisseau rencontré {@code other} ; personne s'il a disparu. */
		private Shooter met(UUID other) {
			return met.computeIfAbsent(other, key -> level.getEntity(key) instanceof ShipEntity ship && !ship.isRemoved()
				? effectiveShooter(level, frameOf(ship)) : Shooter.anonymous());
		}

		/** Énergie (J) de ce choc ramenée à la vitesse propre du groupe, l'approche mesurée étant {@code approach} (m/s, non nulle). */
		double ownEnergy(ShipImpact impact, double approach) {
			double share = Math.min(1.0, ownSpeed(impact) / approach);
			return dissipatedEnergy(impact.impulse() * share, approach * share, ConstructionSettings.impactSafeSpeed);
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
		ServerTickEvents.START_SERVER_TICK.register(server -> {
			tickBudget = ConstructionSettings.impactBlocksPerTick;
			ShipPushes.listen(WeaponRules.sparesOthers(server.overworld()) ? GridDamage::queuePush : null);
		});
		ServerTickEvents.END_LEVEL_TICK.register(GridDamage::apply);
		// Après les chocs : l'élan reçu à ce tick ne faisait pas encore partie de la vitesse qu'ils jugent.
		ServerTickEvents.END_LEVEL_TICK.register(GridDamage::applyPushes);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			QUEUE.clear();
			CRASHES.clear();
			RAMMED.clear();
			BLAMES.clear();
			PUSHES.clear();
			NUDGES.clear();
			LAST_PILOTS.clear();
			ShipPushes.listen(null);
		});
		// Niveau déchargé : ses chocs en attente ne seront plus jamais appliqués.
		ServerLevelEvents.UNLOAD.register((server, level) -> {
			QUEUE.keySet().removeIf(ship -> ship.level() == level);
			CRASHES.keySet().removeIf(ship -> ship.level() == level);
			BLAMES.values().removeIf(blame -> blame.dimension == level.dimension());
			PUSHES.keySet().removeIf(ship -> ship.level() == level);
			NUDGES.values().removeIf(nudge -> nudge.dimension() == level.dimension());
		});
	}

	/** Écouteur de chocs (pendant la physique) : copie seulement. */
	static void queueImpacts(ShipEntity ship, List<ShipImpact> impacts) {
		if (!ship.level().isClientSide() && !impacts.isEmpty()) {
			QUEUE.computeIfAbsent(ship, key -> new ArrayList<>()).addAll(impacts);
		}
	}

	/** Lecteur des poussées entre vaisseaux (pendant la physique) : copie seulement. */
	private static void queuePush(ShipEntity ship, UUID pusher, Vector3dc impulse) {
		if (!ship.level().isClientSide()) {
			PUSHES.computeIfAbsent(ship, key -> new HashMap<>(2)).computeIfAbsent(pusher, key -> new Vector3d()).add(impulse);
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
				CrashInjuries.apply(level, ship, impacts, blame, player -> duty.meetsStranger(player, impacts), () -> duty.ownSpeed(impacts),
					duty::self, hurt);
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
	 * blocs de ce membre, dans son repère ; le vaisseau qui conduit le groupe peut en prendre une part ({@link #relay}). Sans blessure
	 * des occupants (elle lit la décélération réelle du tick).
	 */
	public static void applyImpacts(ServerLevel level, ShipEntity ship, List<ShipImpact> impacts) {
		Responsibility duty = new Responsibility(level, frameOf(ship));
		seedImpacts(level, ship, impacts, duty);
		List<ShipEntity> owners = owners(ship, impacts);
		if (!owners.contains(duty.driver)) {
			owners.add(duty.driver);
		}
		for (ShipEntity owner : owners) {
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
		duty.ramming = ramming;
		duty.aftermath = activeBlame(level, duty.frame);
		Blame aftermath = duty.blame == null ? null : duty.aftermath;
		duty.spared = aftermath != null && level.getGameTime() - aftermath.rammedAt <= ConstructionSettings.rammingSpareTicks;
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
				if (!state.isAir() && !ForceFieldBlock.is(state)) {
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
				result.put(entry.getKey(), new Ramming(scale, null, null, totals.get(entry.getKey())[0], false));
				continue;
			}
			n.normalize();
			long now = level.getGameTime();
			// La normale va de l'autre vers ce vaisseau : il approchait en allant contre elle, l'autre en la suivant.
			Vector3dc before = preImpactVelocity(frame, now);
			double own = -before.dot(n);
			double theirs = preImpactVelocity(otherFrame, now).dot(n);
			Map<UUID, Long> recent = RAMMED.get(frame);
			Long last = recent == null ? null : recent.get(otherFrame.getUUID());
			ShipEntity rammer = null;
			boolean struck = theirs > own + RAMMING_MARGIN;
			if (struck || last != null && now - last <= RAMMING_MEMORY_TICKS) {
				rammer = otherFrame;
				RAMMED.computeIfAbsent(frame, key -> new HashMap<>()).put(otherFrame.getUUID(), now);
			} else if (recent != null) {
				recent.remove(otherFrame.getUUID());
			}
			Shooter shooter = rammer == null ? null : effectiveShooter(level, rammer);
			if (shooter != null) {
				// Élan reçu à ce tick, au plus ce que l'éperonneur pouvait donner : un vaisseau garé contre lequel on rebondit ne donne rien.
				double given = Mth.clamp(frame.getVelocity().dot(n) - before.dot(n), 0.0, CrashInjuries.MAX_REBOUND * Math.max(0.0, theirs));
				propagate(level, frame, shooter.chain(), now, new Vector3d(n).mul(given), false);
			}
			result.put(entry.getKey(), new Ramming(scale, rammer, shooter, totals.get(entry.getKey())[0], struck));
		}
		return result;
	}

	/**
	 * Audit 4.H3 : le groupe éperonné de repère {@code frame} subit les suites de l'éperonnage des responsables {@code rammers}
	 * (le tireur effectif et les éperonneurs dont il subit déjà les suites : {@link Shooter#chain}). Sont transmis ceux qui en répondent
	 * (propriétaire ou joueur), dont la construction ne comprend pas le groupe et qui ne sont pas des alliés de celui qui le conduit :
	 * un éperonnage entre alliés, ou par une épave sans responsable, ne change rien, mais un « billard » (B projette A1 sur A2, deux
	 * vaisseaux de A) transmet B à A2. Rien à transmettre : rien ne change. Sinon le dernier éperonnage l'emporte, posé sur chaque
	 * membre du groupe. Multijoueur seulement ({@link GridAgent#ownerRequired}) : en solo, aucune suite (revue du lot A).
	 * {@code given} : élan (m/s) qu'il vient d'en recevoir, ajouté à celui qu'il en a déjà ; sa chute compte avec, passé
	 * {@link ConstructionSettings#impactSafeSpeed}, ou s'il est {@code released} par son remorqueur.
	 */
	private static void propagate(ServerLevel level, ShipEntity frame, List<Shooter.Identity> rammers, long now, Vector3dc given, boolean released) {
		if (!GridAgent.ownerRequired(level.getServer())) {
			return;
		}
		List<Shooter.Identity> identities = strangersTo(level, frame, rammers);
		if (identities.isEmpty()) {
			return;
		}
		Blame previous = activeBlame(level, frame);
		for (ShipEntity member : members(frame)) {
			Blame blame = new Blame(identities, level.dimension(), now, true, member.dock().links().size());
			blame.push.set(given);
			if (previous != null) {
				blame.push.add(previous.push);
				blame.fall.set(previous.fall);
			}
			blame.falls = released || previous != null && previous.falls || blame.push.length() > ConstructionSettings.impactSafeSpeed;
			BLAMES.put(member.getUUID(), blame);
		}
	}

	/** Ceux de {@code rammers} qui répondent d'un éperonnage envers le groupe de repère {@code frame} ({@link #propagate}). */
	private static List<Shooter.Identity> strangersTo(ServerLevel level, ShipEntity frame, List<Shooter.Identity> rammers) {
		ShipEntity driver = driverOf(frame);
		List<Shooter.Identity> kept = new ArrayList<>();
		for (Shooter.Identity identity : rammers) {
			if ((identity.owner() != null || identity.player() != null) && !identity.ships().contains(frame.getUUID())
				&& !Crew.sameCrew(level, identity.owner(), identity.ownerName(), driver.owner(), driver.ownerName())) {
				kept.add(identity);
			}
		}
		return List.copyOf(kept);
	}

	/**
	 * Fin du tick, armes coupées : élan que chaque groupe vient de recevoir des vaisseaux qui le poussent ({@link #pushed}), puis cumuls
	 * ramenés à ce que les vitesses en gardent. Rien à faire sans contact entre vaisseaux.
	 */
	static void applyPushes(ServerLevel level) {
		if (PUSHES.isEmpty() && NUDGES.isEmpty()) {
			return;
		}
		List<ShipEntity> ships = new ArrayList<>();
		for (ShipEntity ship : PUSHES.keySet()) {
			if (ship.level() == level) {
				ships.add(ship);
			}
		}
		// Ordre déterministe, comme les chocs : une file de vaisseaux se transmet la poussée de proche en proche.
		ships.sort(Comparator.comparingInt(ShipEntity::getId));
		boolean spares = WeaponRules.sparesOthers(level);
		for (ShipEntity ship : ships) {
			Map<UUID, Vector3d> impulses = PUSHES.remove(ship);
			if (spares && !ship.isRemoved()) {
				pushed(level, frameOf(ship), impulses);
			}
		}
		NUDGES.entrySet().removeIf(entry -> {
			Nudge nudge = entry.getValue();
			if (nudge.dimension() != level.dimension()) {
				return false;
			}
			if (!spares || !(level.getEntity(entry.getKey()) instanceof ShipEntity ship) || ship.isRemoved()) {
				return true;
			}
			Blame.keep(nudge.push(), ship.getVelocity());
			return nudge.push().length() < NUDGE_FORGOTTEN;
		});
	}

	/**
	 * Armes coupées, le groupe de repère {@code frame} a reçu pendant le tick les impulsions {@code impulses} (N·s) de vaisseaux qui le
	 * touchent. Pousser le vaisseau d'autrui sans jamais dépasser {@link #RAMMING_MARGIN} n'est pas un éperonnage, mais le lance aussi
	 * bien : l'élan donné par des non-alliés se cumule tant que le groupe le garde et, passé {@link ConstructionSettings#impactSafeSpeed}
	 * (en deçà, aucun choc n'abîme), il en subit les suites ({@link #propagate}). Une fois transmises, chaque poussée du même pousseur les
	 * prolonge. Ne compte que ce que le pousseur pouvait donner, comme pour un éperonnage : rebondir sur un vaisseau garé, ou s'y poser,
	 * ne donne rien. Ce que le vaisseau poussé fait de lui-même (commande, amortisseurs) n'y change rien : seul l'élan reçu est compté.
	 */
	private static void pushed(ServerLevel level, ShipEntity frame, Map<UUID, Vector3d> impulses) {
		long now = level.getGameTime();
		double mass = groupMass(frame);
		if (!(mass > 0.0)) {
			return;
		}
		Map<UUID, Long> rammed = RAMMED.get(frame);
		for (Map.Entry<UUID, Vector3d> entry : impulses.entrySet()) {
			Vector3d given = entry.getValue().div(mass);
			double speed = given.length();
			if (!(speed > PUSH_NOISE) || !(level.getEntity(entry.getKey()) instanceof ShipEntity other) || other.isRemoved()) {
				continue;
			}
			ShipEntity pusher = frameOf(other);
			Long last = rammed == null ? null : rammed.get(pusher.getUUID());
			double most = CrashInjuries.MAX_REBOUND * preImpactVelocity(pusher, now).dot(given) / speed;
			if (last != null && last == now || !(most > PUSH_NOISE)) {
				// Éperonnage de ce tick, déjà compté ({@link #ramming}), ou pousseur qui n'avançait pas.
				continue;
			}
			given.mul(Math.min(1.0, most / speed));
			List<Shooter.Identity> strangers = strangersTo(level, frame, effectiveShooter(level, pusher).chain());
			if (strangers.isEmpty()) {
				continue;
			}
			Blame blame = activeBlame(level, frame);
			if (blame != null && blame.holds(strangers)) {
				propagate(level, frame, strangers, now, given, false);
				continue;
			}
			Nudge nudge = NUDGES.computeIfAbsent(frame.getUUID(), key -> new Nudge(level.dimension(), new Vector3d()));
			Blame.keep(nudge.push().add(given), frame.getVelocity());
			if (nudge.push().length() > ConstructionSettings.impactSafeSpeed) {
				NUDGES.remove(frame.getUUID());
				propagate(level, frame, strangers, now, nudge.push(), false);
			}
		}
	}

	/**
	 * Le vaisseau {@code released}, saisi par un autre équipage, n'est plus mené par son remorqueur ({@code TowMemory}) : il vole sur l'élan
	 * qu'il en a reçu, et en subit les suites comme d'un éperonnage ({@link #propagate}) dont les responsables sont {@code towers}. Sans quoi
	 * lancer puis lâcher le vaisseau d'autrui le ferait s'écraser « à soi », au nom de son propriétaire absent.
	 */
	public static void onLetGo(ShipEntity released, List<Shooter.Identity> towers) {
		if (released.level() instanceof ServerLevel level) {
			ShipEntity frame = frameOf(released);
			propagate(level, frame, towers, level.getGameTime(), frame.getVelocity(), true);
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
	 * {@link Blame#ballistic}), élan et chute qu'il leur doit ({@link Blame#settle}), puis entrées échues retirées. Une commande de pilote
	 * ou une poussée d'un membre de son groupe, un amarrage, un repos durable ou un vaisseau introuvable (détruit, déchargé) mettent fin à
	 * la lancée ; la fenêtre fixe reste due. Quelques entrées au plus : une recherche d'entité par entrée et par tick.
	 */
	private static void updateBlames(ServerLevel level) {
		long now = level.getGameTime();
		if (!LAST_PILOTS.isEmpty()) {
			LAST_PILOTS.values().removeIf(last -> now - last.tick() > ConstructionSettings.rammingBlameMaxTicks || last.tick() > now);
		}
		if (BLAMES.isEmpty()) {
			return;
		}
		ResourceKey<Level> dimension = level.dimension();
		Iterator<Map.Entry<UUID, Blame>> iterator = BLAMES.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Blame> entry = iterator.next();
			Blame blame = entry.getValue();
			if (blame.dimension != dimension) {
				continue;
			}
			ShipEntity ship = level.getEntity(entry.getKey()) instanceof ShipEntity found && !found.isRemoved() ? found : null;
			if (blame.ballistic) {
				blame.ballistic = ship != null && ballistic(ship, blame, now);
			}
			if (ship != null) {
				ShipEntity frame = frameOf(ship);
				blame.settle(preImpactVelocity(frame, now), gravityOf(level, frame));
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
	 * (sinon un morceau, nouvelle entité, en sortirait libre). Armes coupées, détaché d'un vaisseau saisi, il est lâché par le remorqueur,
	 * comme le vaisseau entier ({@link #onLetGo}). Appelé par {@code ShipSplitter} une fois le morceau ajouté au niveau.
	 */
	public static void onSplit(ShipEntity old, ShipEntity child) {
		if (!(old.level() instanceof ServerLevel level)) {
			return;
		}
		Blame blame = activeBlame(level, frameOf(old));
		if (blame != null) {
			BLAMES.put(child.getUUID(), blame.copyFor(child));
		}
		LastPilot pilot = LAST_PILOTS.get(old.getUUID());
		if (pilot != null) {
			LAST_PILOTS.put(child.getUUID(), pilot);
		}
		if (WeaponRules.sparesOthers(level) && DockingService.isGrabbed(old)) {
			onLetGo(child, blameOf(level, old).chain());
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
		Shooter self = shooterOf(level, driverOf(frame));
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

	/** Gravité (m/s²) que subit le groupe de repère {@code frame}, celle de sa physique. */
	private static Vector3d gravityOf(ServerLevel level, ShipEntity frame) {
		Vector3d gravity = new Vector3d();
		if (!ShipSettings.gravityEnabled) {
			return gravity;
		}
		Vector3dc at = frame.getTransform().position();
		return GravityField.at(level, at.x(), at.y(), at.z(), gravity).add(frame.vehicleGravity().pull());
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
	 *
	 * <p>Armes coupées, ces règles épargnent le vaisseau d'un autre joueur ({@link WeaponRules#sparesProperty}) sans en faire un bélier
	 * indestructible : amarré à celui qui conduit, il lui passe le choc, sur le bloc qui les relie ({@link #relay}) ; éperonné, il s'abîme
	 * encore à sa propre vitesse ({@link Responsibility#ownSpeed}), et les suites ne l'épargnent que quelques secondes
	 * ({@link ConstructionSettings#rammingSpareTicks}) : passé ce délai, il répond aussi des explosions de ses blocs envers lui-même.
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
		// De même quand le vaisseau en répond lui-même, pour la part de sa propre vitesse (armes coupées).
		Map<Shooter, Boolean> permittedSelf = new IdentityHashMap<>();
		boolean spares = WeaponRules.sparesOthers(level);
		// Armes coupées, vaisseaux rencontrés qui doivent épargner celui-ci : même de face, il ne paie que sa propre vitesse.
		Map<UUID, Boolean> strangers = new HashMap<>(2);
		// Remorquage : membre d'un autre que celui qui conduit le groupe, règles des armes de ce dernier (une fois).
		boolean own = duty.owns(owner);
		Boolean towed = null;
		// Part de ce vaisseau épargné, à la charge de celui qui le remorque : énergie, puis direction (repère du monde).
		double[] relayed = null;
		double effectEnergy = 0.0;
		double ex = 0.0;
		double ey = 0.0;
		double ez = 0.0;
		for (ShipImpact impact : impacts) {
			Ramming rule = impact.otherShip() == null ? Ramming.NONE : ramming.getOrDefault(impact.otherShip(), Ramming.NONE);
			double approach = reference.get(ReferenceKey.of(impact))[0];
			double energy = rule.scale() * dissipatedEnergy(impact.impulse(), approach, ConstructionSettings.impactSafeSpeed);
			if (energy <= 0.0) {
				continue;
			}
			if (spares && impact.otherShip() != null && rule.shooter() == null && strangers.computeIfAbsent(impact.otherShip(),
				key -> WeaponRules.sparesProperty(level, duty.met(key), owner.owner(), owner.ownerName()))) {
				energy = rule.scale() * duty.ownEnergy(impact, approach);
				if (energy <= 0.0) {
					continue;
				}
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
					if (!towed && guards.isEmpty() && WeaponRules.sparesProperty(level, duty.self(), owner.owner(), owner.ownerName())) {
						double part = energy * (impact.betweenShips() ? ShipSettings.shipShipShare : 1.0);
						relayed = relayed == null ? new double[4] : relayed;
						relayed[0] += part;
						relayed[1] += part * impact.normal().x;
						relayed[2] += part * impact.normal().y;
						relayed[3] += part * impact.normal().z;
					}
					if (!towed || !duty.self().mayBreakAt(level, world)) {
						continue;
					}
				}
				Shooter liable = rule.shooter() != null || duty.spared ? null : duty.self();
				if (!guardsPermit(level, guards, liable, permitted, owner, world)) {
					// Éperonné, ou projeté par un éperonnage, là où une arme d'un éperonneur n'aurait pas le droit d'abîmer : rien pour ce
					// bloc. Armes coupées, être épargné n'excuse pas la vitesse qu'il y mettait déjà, comme pour ses occupants.
					energy = spares && liable == null ? rule.scale() * duty.ownEnergy(impact, approach) : 0.0;
					if (energy <= 0.0 || !guardsPermit(level, guards, duty.self(), permittedSelf, owner, world)) {
						continue;
					}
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
			// Un bouclier encaisse la part de la coque ; station heurtée, cratère et blessures restent ceux du choc (docs/SHIELD_FIELD_DESIGN.md).
			double shipEnergy = ShieldGuard.crash(owner, impact.localPoint(), energy * shipShare);
			if (shipEnergy <= 0.0) {
				continue;
			}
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
		if (relayed != null) {
			relay(level, duty, owner, relayed);
		}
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
			crash.self = blame != null && rammerShooter == null && !duty.spared && WeaponRules.sparesOthers(level) ? duty.self() : null;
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
	 * Choc du vaisseau épargné {@code towed}, remorqué ou saisi par un joueur qui n'est pas un allié de son propriétaire : l'énergie
	 * {@code relayed} (puis sa direction) passe au vaisseau qui conduit le groupe, par le bloc qui les relie (connecteur, patin). Bloc qui
	 * cède : le lien avec lui.
	 */
	private static void relay(ServerLevel level, Responsibility duty, ShipEntity towed, double[] relayed) {
		ShipEntity driver = duty.driver;
		if (driver.gridContext() == null || driver.isUnreadable()) {
			return;
		}
		BlockPos joint = null;
		for (DockLink link : driver.dock().links()) {
			if (link.other() instanceof Endpoint.ShipEndpoint end && (joint == null || end.ship().equals(towed.getUUID()))) {
				joint = link.selfPos();
			}
		}
		if (joint == null) {
			return;
		}
		Vec3 at = driver.getTransform().toWorld(Vec3.atCenterOf(joint));
		relayed[0] = ShieldGuard.crash(driver, Vec3.atCenterOf(joint), relayed[0]);
		if (relayed[0] <= 0.0) {
			return;
		}
		Vec3 direction = driver.getTransform().toLocalDir(new Vec3(relayed[1], relayed[2], relayed[3]));
		Crash crash = CRASHES.computeIfAbsent(driver, key -> new Crash(driver, duty.frame, driver));
		crash.addEffect(relayed[0], at.x, at.y, at.z);
		crash.propagation.seed(joint.getX(), joint.getY(), joint.getZ(), relayed[0], direction.x, direction.y, direction.z);
	}

	/**
	 * Les éperonneurs {@code guards} pourraient-ils tous abîmer le bloc du vaisseau {@code owner} à la position monde {@code world} :
	 * règles du vaisseau (une fois par éperonneur, {@code permitted}) et protections du monde ({@link Shooter#mayBreakAt}, gardes
	 * comprises) ? {@code liable} : celui qui répond du bien d'autrui ({@link WeaponRules#sparesProperty}) à leur place, ou null.
	 */
	private static boolean guardsPermit(ServerLevel level, List<Shooter> guards, @Nullable Shooter liable, Map<Shooter, Boolean> permitted,
			ShipEntity owner, BlockPos world) {
		for (Shooter guard : guards) {
			if (!permitted.computeIfAbsent(guard, key -> WeaponRules.mayDamageShip(level, key, liable == null ? key : liable, owner))
				|| !guard.mayBreakAt(level, world)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Part « monde » : blocs constructibles du monde touchés (stations), seuls, au nom du vaisseau qui conduit le groupe
	 * ({@code duty}) : rien sans propriétaire ni pilote sur un serveur multijoueur, et seulement là où son pilote (sinon le faux
	 * joueur de son propriétaire) aurait le droit de casser ({@link Shooter#mayBreakAt}), et chacun de ses éperonneurs aussi s'il en
	 * subit les suites (audit 4.H3 : la base d'un joueur ne cède pas au vaisseau qu'on y a projeté). Armes coupées sur un serveur
	 * multijoueur : la base d'un joueur qui n'est pas un allié est épargnée ({@link WeaponRules#mayDamageStation}) ; elle reste un obstacle.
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
				if (WeaponRules.accountable(level, shooter) && WeaponRules.mayDamageStation(level, shooter, pos) && shooter.mayBreakAt(level, pos)) {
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
				shooter = shooterOf(level, driver);
				// Repère du groupe appartenant à un autre (amarré), armes coupées : un tiers comme un autre, épargné.
				second = responsible == owner || WeaponRules.sparesProperty(level, shooter, responsible.owner(), responsible.ownerName()) ? null
					: responsible;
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
			if (state.isAir() || ForceFieldBlock.is(state)) {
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
	 * Tireur « soi » du vaisseau {@code ship} : lui, avec son joueur responsable. Armes coupées, un vaisseau sans propriétaire que son pilote
	 * vient de quitter répond encore au nom de celui-ci ({@link #notePilot}), même déconnecté : sinon personne n'en répondrait, et sauter
	 * juste avant le choc suffirait à blesser les autres joueurs.
	 */
	static Shooter shooterOf(ServerLevel level, ShipEntity ship) {
		ServerPlayer player = responsiblePlayer(level, ship);
		LastPilot last = player == null && ship.owner() == null ? LAST_PILOTS.get(ship.getUUID()) : null;
		return last != null && WeaponRules.sparesOthers(level) ? Shooter.ofShipLedBy(ship, last.player()) : Shooter.ofShip(ship, player);
	}

	/**
	 * Le joueur {@code pilot} commande à ce tick le vaisseau sans propriétaire {@code ship} : il en répond encore après l'avoir quitté, au
	 * plus {@link ConstructionSettings#rammingBlameMaxTicks} ticks, comme d'une lancée. Armes coupées seulement.
	 */
	public static void notePilot(ShipEntity ship, ServerPlayer pilot) {
		if (WeaponRules.sparesOthers(pilot.level())) {
			LAST_PILOTS.put(ship.getUUID(), new LastPilot(pilot.getUUID(), pilot.level().getGameTime()));
		}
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
