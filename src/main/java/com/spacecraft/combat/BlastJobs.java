package com.spacecraft.combat;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.CollisionCraters;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.ExplosionDamage;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.registry.SESound;
import com.spacecraft.shield.ShieldGuard;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.assembly.ShipTopologyHooks;
import com.spacecraft.ship.interact.ShipProtection;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Explosions différées des réservoirs d'hydrogène et des réacteurs (docs/REACTOR_EXPLOSION_DESIGN.md §B) : une grosse explosion ne
 * gèle pas le serveur, même en chaîne.
 * <ul>
 *   <li><b>File par niveau</b> : {@link CrashBlasts#explode} remet ici les explosions de réservoirs et de réacteurs
 *       ({@link #submit}) ; elles partent en fin de tick du niveau, juste après les armes ({@link WeaponBlasts}), donc dans le tick où
 *       un choc, une flamme ou une arme les a déclenchées. Les explosions de lance-missiles qu'une chaîne ajoute passent aussi par la
 *       file, puis explosent tout de suite ({@link CrashBlasts#explodeNow}), depuis la position de leur porteur.</li>
 *   <li><b>Chaîne</b> ({@link Chain}) : réserve ses explosions dans le plafond de sa file d'origine (choc, chaîne d'une arme), qui garde
 *       ses compteurs une fois vidée, ou dans les siens ; les volatils que ses explosions détruisent reviennent dans cette file. Une
 *       par déclenchement ({@link #lazyChain}), une par explosion vanilla ({@link #explosionChain}) ; les plafonds valent par chaîne,
 *       la garde globale est le budget par tick.</li>
 *   <li><b>Détonation</b> : centre suivi sur le vaisseau porteur s'il vit encore (une explosion qui attend derrière une longue file
 *       détone là où se trouve alors son porteur) ; attaquant pris avant l'explosion vanilla ; rayon ramené aux chunks chargés
 *       ({@link #loadedRadius} : aucun rayon vanilla ne charge un chunk) ; explosion vanilla {@code ExplosionInteraction.NONE}
 *       (entités, règle PvP vanilla, paquet aux joueurs proches ; objets au sol épargnés : récupération et contenus gardés), dont les
 *       rayons, résistance vanilla comprise (obsidienne, bedrock et fluides les arrêtent), <b>capturent</b> le terrain touché et son
 *       état sans y toucher ; effets ; cibles de grille de la sphère ({@link ExplosionDamage#reach}) et de terrain (règle
 *       {@link #VOLATILE_TERRAIN_DAMAGE}, responsable tenu de répondre de ses actes ; zones revendiquées comprises, D1,
 *       {@link TerrainClaims}) en une liste triée du plus proche au plus loin.
 *       Vaisseaux retenus : « soi » (accidenté, éperonneur, porteur) toujours, sauf armes coupées quand le responsable n'est pas un allié
 *       de son propriétaire ({@link WeaponRules#sparesProperty} : réacteur d'un autre meulé) ; un autre selon les règles des armes pour un
 *       réservoir, selon les seules règles physiques pour un réacteur ({@link #reactorMayDamageShip}, D3).</li>
 *   <li><b>Tranches</b> : les cibles reçoivent leurs dégâts dans l'ordre, dans un budget de travail par tick
 *       ({@link ConstructionSettings#blastWorkPerTick} : bloc de grille abîmé 2, détruit 8, terrain 1) et une garde de temps
 *       ({@link ConstructionSettings#blastSliceNanosPerTick}, détonations du tick comprises, au moins une cible par tick) ; chaque bloc
 *       est relu avant (vaisseau vivant, bloc toujours constructible, terrain du même bloc qu'à la capture et sans fluide, chunk
 *       chargé, protections du monde sauf pour le vaisseau « soi » et, par défaut, pour le terrain : D1, {@link TerrainClaims}) ; une
 *       case déjà détruite ou absente ne coûte qu'une unité de
 *       terrain. Terrain : comme une TNT vanilla ({@code onExplosionHit}, objets à 1/r
 *       selon {@code block_explosion_drop_decay}), objets ordinaires regroupés et au plus
 *       {@link ConstructionSettings#blastTerrainMaxItems} entités par explosion, objets uniques ({@link #uniqueItem} : boîte de Shulker,
 *       tête, balise…) toujours posés ; objets de grille du tick regroupés en piles pleines, jamais supprimés.</li>
 *   <li><b>Budgets</b> : une détonation attend d'abord tant que le travail restant dépasse
 *       {@code blastBacklogFactor × blastWorkPerTick} (une chaîne avance au rythme de ses dégâts) ; puis détonations au plus
 *       {@link ConstructionSettings#blastDetonationCostPerTick} par tick (coût {@code ceil(r³)} ; pour ce budget seulement, la
 *       première du tick part toujours).</li>
 *   <li><b>Gel des scissions</b> : un vaisseau visé par une explosion en cours de tranches ne se scinde pas, pour que ses cases
 *       restantes ne tombent pas sur un fragment ; au plus {@link ConstructionSettings#maxSplitHoldTicks} ticks depuis son premier
 *       gel, même si d'autres explosions le visent ensuite. Gel levé, les tranches qui visent ses cases parties sur un fragment sont
 *       sautées.</li>
 *   <li><b>Cycle de vie</b> : rien n'est sauvegardé ; la file d'un niveau est vidée à son déchargement, toutes à l'arrêt du serveur ;
 *       rien ne part ni n'avance sous {@code /tick freeze}.</li>
 * </ul>
 * Thread du serveur.
 */
public final class BlastJobs {
	/**
	 * Règle de jeu : un réacteur en marche chargé d'uranium explose quand il est détruit (vrai par défaut), lue à l'armement
	 * ({@link CrashBlasts#reactorArmed}) ; fausse, son uranium tombe comme celui de tout réacteur cassé. Identifiant
	 * {@code spacecraft:reactor_explosions} ; enregistrée au chargement de la classe ({@link #initialize}).
	 */
	public static final GameRule<Boolean> REACTOR_EXPLOSIONS = GameRuleBuilder.forBoolean(true).category(GameRuleCategory.MISC)
		.buildAndRegister(SpaceCraft.id("reactor_explosions"));
	/**
	 * Règle de jeu : les explosions de réacteurs et de réservoirs d'hydrogène creusent le terrain (vrai par défaut), lue à chaque
	 * détonation. Identifiant {@code spacecraft:volatile_terrain_damage}.
	 */
	public static final GameRule<Boolean> VOLATILE_TERRAIN_DAMAGE = GameRuleBuilder.forBoolean(true).category(GameRuleCategory.MISC)
		.buildAndRegister(SpaceCraft.id("volatile_terrain_damage"));
	/** Durées gardées des derniers ticks de travail (tests de coût). */
	public static final int RING_SIZE = 1200;
	/**
	 * Portée maximale d'un rayon vanilla en rayons d'explosion : puissance de départ au plus {@code 1,3·r}, perte de 0,225 tous les
	 * 0,3 bloc, soit {@code 1,3 × 0,3 / 0,225 ≈ 1,733·r}.
	 */
	static final double RAY_REACH = 1.733;
	/** Points d'intégrité en dessous desquels une cible de grille est ignorée. */
	private static final float MIN_POINTS = 1.0F;
	private static final int SHIP = 0;
	private static final int WORLD = 1;
	private static final int TERRAIN = 2;

	private static final Map<ServerLevel, LevelState> LEVELS = new IdentityHashMap<>();
	/** Chaîne de chaque explosion vanilla qui a fait sauter un réacteur ({@link #explosionChain}), oubliée avec l'explosion. */
	private static final Map<Explosion, Chain> EXPLOSION_CHAINS = new WeakHashMap<>();
	private static final long[] RING = new long[RING_SIZE];
	private static int ringNext;
	private static int ringCount;
	private static long detonations;
	private static long fizzled;
	private static long terrainBlocks;
	private static long gridBlocks;
	private static int lastTerrainItems;
	private static long lastTickNanos;
	private static long maxTickNanos;
	private static long maxDetonationNanos;

	private BlastJobs() {
	}

	/**
	 * Charge les règles de jeu (enregistrées au chargement de la classe), branche la fin de tick, le nettoyage et le gel des scissions
	 * (après {@link WeaponBlasts#initialize}).
	 */
	public static void initialize() {
		ServerTickEvents.END_LEVEL_TICK.register(BlastJobs::endLevelTick);
		ServerLevelEvents.UNLOAD.register((server, level) -> LEVELS.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			LEVELS.clear();
			EXPLOSION_CHAINS.clear();
			CrashBlasts.clearRecent();
		});
		ShipTopologyHooks.setSplitHold(BlastJobs::holdsSplit);
	}

	/**
	 * Chaîne d'explosions différées : responsable, vaisseaux toujours abîmés (accidenté, éperonneur ; le porteur de chaque explosion
	 * l'est aussi) et plafond, celui de la file d'origine si elle existe.
	 */
	public static final class Chain implements CrashBlasts.BlastQueue {
		private final ServerLevel level;
		private final CrashBlasts.@Nullable BlastQueue parent;
		private final CrashBlasts.BlastBudget budget = new CrashBlasts.BlastBudget();
		private final Shooter shooter;
		private final @Nullable ShipEntity origin;
		private final @Nullable ShipEntity rammer;

		private Chain(ServerLevel level, CrashBlasts.@Nullable BlastQueue parent, Shooter shooter, @Nullable ShipEntity origin,
			@Nullable ShipEntity rammer) {
			this.level = level;
			this.parent = parent;
			this.shooter = shooter;
			this.origin = origin;
			this.rammer = rammer;
		}

		@Override
		public boolean tryReserve(CrashBlasts.Kind kind) {
			return parent != null ? parent.tryReserve(kind) : budget.tryReserve(kind);
		}

		@Override
		public void push(CrashBlasts.Blast blast) {
			state(level).pending.add(new Pending(this, blast));
		}

		@Override
		public @Nullable Shooter answersForOrigin() {
			return parent == null ? null : parent.answersForOrigin();
		}
	}

	/** Explosion en attente de détonation, avec sa chaîne. */
	private record Pending(Chain chain, CrashBlasts.Blast blast) {
	}

	/**
	 * Cible d'une tâche : bloc de vaisseau ({@link #SHIP} : case locale de {@code ship}, {@code own} pour un vaisseau « soi »), bloc
	 * constructible du monde ({@link #WORLD}) ou bloc de terrain capturé ({@link #TERRAIN}, avec son état au moment de la capture,
	 * {@code state}) ; distance au centre (ordre des tranches), points d'intégrité (grille) et {@code breaks} : ces points
	 * détruisaient le bloc à la collecte ({@link #breaks}).
	 */
	private record Target(int type, double distance, @Nullable ShipEntity ship, long pos, float points, boolean own, @Nullable BlockState state,
		boolean breaks) {
		/** Unités d'une cible de terrain, ou de grille seulement abîmée (ou refusée par les protections). */
		int cost() {
			return Math.max(1, type == TERRAIN ? ConstructionSettings.blastTerrainUnitCost : ConstructionSettings.blastGridUnitCost);
		}

		/** Unités prévues pour l'arriéré ({@link Job#remaining}) : celles d'un bloc détruit si {@code breaks}, sinon {@link #cost}. */
		int estimate() {
			return breaks ? Math.max(cost(), ConstructionSettings.blastGridDestroyedUnitCost) : cost();
		}
	}

	/**
	 * Objets de terrain d'une explosion. Objets ordinaires : regroupés par objet en piles pleines (position du premier bloc de chaque
	 * pile), posés à la fin de la tâche, au plus {@link ConstructionSettings#blastTerrainMaxItems} piles (les plus grosses). Objets
	 * uniques ({@link #uniqueItem}) : hors plafond, posés dès la destruction de leur bloc ({@link #popUnique}), jamais jetés.
	 */
	private static final class TerrainItems {
		private final List<BlockPos> positions = new ArrayList<>();
		private final List<ItemStack> stacks = new ArrayList<>();
		/** Objets uniques du bloc en cours de destruction. */
		private final List<ItemStack> unique = new ArrayList<>();

		void add(ItemStack stack, BlockPos pos) {
			if (stack.isEmpty()) {
				return;
			}
			if (uniqueItem(stack)) {
				unique.add(stack.copy());
				return;
			}
			ItemStack rest = stack.copy();
			for (ItemStack kept : stacks) {
				if (kept.getCount() < kept.getMaxStackSize() && ItemStack.isSameItemSameComponents(kept, rest)) {
					int moved = Math.min(kept.getMaxStackSize() - kept.getCount(), rest.getCount());
					kept.grow(moved);
					rest.shrink(moved);
					if (rest.isEmpty()) {
						return;
					}
				}
			}
			while (!rest.isEmpty()) {
				positions.add(pos.immutable());
				stacks.add(rest.split(Math.max(1, rest.getMaxStackSize())));
			}
		}

		/** Pose en {@code pos} les objets uniques du bloc qui vient d'y être détruit (chunk chargé : il vient d'y être relu). */
		void popUnique(ServerLevel level, BlockPos pos) {
			for (ItemStack stack : unique) {
				Block.popResource(level, pos, stack);
			}
			unique.clear();
		}

		/**
		 * Pose les plus grosses piles d'objets ordinaires, au plus {@code max}, dans les chunks encore chargés ; renvoie le nombre
		 * d'entités posées.
		 */
		int pop(ServerLevel level, int max) {
			List<Integer> order = new ArrayList<>(stacks.size());
			for (int i = 0; i < stacks.size(); i++) {
				order.add(i);
			}
			order.sort(Comparator.comparingInt((Integer i) -> stacks.get(i).getCount()).reversed());
			int popped = 0;
			for (int k = 0; k < order.size() && popped < max; k++) {
				BlockPos pos = positions.get(order.get(k));
				if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null) {
					Block.popResource(level, pos, stacks.get(order.get(k)));
					popped++;
				}
			}
			stacks.clear();
			positions.clear();
			return popped;
		}
	}

	/**
	 * Objet de terrain jamais borné par {@link ConstructionSettings#blastTerrainMaxItems} : objet non empilable (boîte de Shulker, sac…),
	 * objet qui porte un contenu ({@code CONTAINER} ou {@code BUNDLE_CONTENTS} non vides, {@code CONTAINER_LOOT},
	 * {@code BLOCK_ENTITY_DATA}, {@code PROFILE}), tête (tag {@code minecraft:skulls}), pot décoré, balise, conduit, œuf
	 * de dragon : les objets que vanilla lâche toujours d'une explosion, et ceux qu'on ne reconstitue pas ; plus tout objet dont les
	 * composants diffèrent de ceux de son type (nom, enchantements, contenu… : {@code getComponentsPatch} non vide), qu'un
	 * regroupement ferait disparaître. Le contenant vide par défaut d'un coffre ou d'un four n'en fait pas un objet unique.
	 */
	static boolean uniqueItem(ItemStack stack) {
		if (stack.getMaxStackSize() <= 1 || !stack.getComponentsPatch().isEmpty() || stack.has(DataComponents.CONTAINER_LOOT)
			|| stack.has(DataComponents.BLOCK_ENTITY_DATA) || stack.has(DataComponents.PROFILE) || stack.is(ItemTags.SKULLS) || stack.is(Items.DECORATED_POT) || stack.is(Items.BEACON)
			|| stack.is(Items.CONDUIT) || stack.is(Items.DRAGON_EGG)) {
			return true;
		}
		ItemContainerContents container = stack.get(DataComponents.CONTAINER);
		if (container != null && container.nonEmptyItems().iterator().hasNext()) {
			return true;
		}
		BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
		return bundle != null && !bundle.isEmpty();
	}

	/** Explosion détonée dont les dégâts partent en tranches. */
	private static final class Job {
		final Chain chain;
		final CrashBlasts.Blast blast;
		final List<Target> targets = new ArrayList<>();
		/** Vaisseaux visés (gel des scissions). */
		final Set<ShipEntity> ships = Collections.newSetFromMap(new IdentityHashMap<>());
		/** Boîte des objets de grille lâchés (regroupement). */
		final AABB itemBox;
		final TerrainItems terrainItems = new TerrainItems();
		/**
		 * Attaquant des dégâts (joueur qui a déclenché la chaîne, connecté : {@link Shooter#attacker}), pris avant l'explosion
		 * vanilla : un meuleur meurt souvent dans l'explosion qu'il cause, et la coopération, le butin et les TNT amorcées gardent son
		 * nom.
		 */
		final @Nullable ServerPlayer attacker;
		/** Celui qui répond de l'explosion envers les biens des autres joueurs ({@link BlastJobs#liable}). */
		final Shooter liable;
		/**
		 * D1 ({@link TerrainClaims}) : règle {@code spacecraft:claims_protect_terrain} lue à la détonation ; fausse, les tranches de
		 * terrain ne consultent pas les protections du monde.
		 */
		final boolean terrainClaims;
		/** Explosion de données des tranches de terrain (butin à 1/r), créée à la première. */
		private @Nullable ServerExplosion decay;
		int next;
		/** Travail prévu des cibles pas encore traitées ({@link Target#estimate}), pour la garde d'arriéré. */
		int remaining;
		boolean gridTouched;

		Job(Chain chain, CrashBlasts.Blast blast, double reach, @Nullable ServerPlayer attacker, Shooter liable, boolean terrainClaims) {
			this.chain = chain;
			this.blast = blast;
			this.attacker = attacker;
			this.liable = liable;
			this.terrainClaims = terrainClaims;
			this.itemBox = new AABB(blast.center(), blast.center()).inflate(reach + 2.0);
		}

		void add(Target target) {
			targets.add(target);
			remaining += target.estimate();
		}

		boolean done() {
			return next >= targets.size();
		}

		/**
		 * Explosion vanilla qui ne sert que de données aux tranches de terrain : centre, rayon (butin à 1/r), objets à 1/r si la règle
		 * {@code block_explosion_drop_decay} le veut (comme une explosion de bloc vanilla) ; source et attaquant, le joueur responsable
		 * ({@link #attacker}) : une TNT amorcée par une tranche garde l'auteur de la chaîne et explose plus tard en son nom.
		 */
		ServerExplosion decay(ServerLevel level) {
			if (decay == null) {
				DamageSource source = level.damageSources().explosion(null, attacker);
				Explosion.BlockInteraction interaction = level.getGameRules().get(GameRules.BLOCK_EXPLOSION_DROP_DECAY)
					? Explosion.BlockInteraction.DESTROY_WITH_DECAY : Explosion.BlockInteraction.DESTROY;
				decay = new ServerExplosion(level, attacker, source, null, blast.center(), blast.radius(), false, interaction);
			}
			return decay;
		}
	}

	private static final class LevelState {
		final ArrayDeque<Pending> pending = new ArrayDeque<>();
		final List<Job> active = new ArrayList<>();
		/**
		 * Premier tick de gel de chaque vaisseau visé par une tâche en cours : le gel ne dure pas plus de
		 * {@link ConstructionSettings#maxSplitHoldTicks} depuis, même si d'autres tâches le visent ensuite. Oublié quand plus aucune
		 * tâche ne le vise.
		 */
		final Map<ShipEntity, Long> holdSince = new IdentityHashMap<>();

		/** Une tâche en cours vise-t-elle {@code ship} ? */
		boolean targets(ShipEntity ship) {
			for (Job job : active) {
				if (job.ships.contains(ship)) {
					return true;
				}
			}
			return false;
		}

		/** Travail restant des tâches en cours (unités). */
		long backlog() {
			long backlog = 0L;
			for (Job job : active) {
				backlog += job.remaining;
			}
			return backlog;
		}
	}

	private static LevelState state(ServerLevel level) {
		return LEVELS.computeIfAbsent(level, key -> new LevelState());
	}

	/**
	 * Nouvelle chaîne, à ses propres plafonds, d'un déclencheur qui n'a ni choc ni arme derrière lui (station heurtée, explosion
	 * vanilla, meulage : réacteurs seulement) : responsable {@code shooter}, {@code carrier} (vaisseau porteur du réacteur, ou null)
	 * toujours abîmé.
	 */
	public static Chain chain(ServerLevel level, Shooter shooter, @Nullable ShipEntity carrier) {
		return new Chain(level, null, shooter, carrier, null);
	}

	/**
	 * Chaîne créée au premier volatil armé ({@link CrashBlasts#prepare}), responsable calculé à ce moment-là seulement : un
	 * déclencheur qui touche beaucoup de blocs sans réacteur ne paie ni la chaîne ni le responsable. Une par déclenchement.
	 */
	public static Supplier<Chain> lazyChain(ServerLevel level, Supplier<Shooter> shooter, @Nullable ShipEntity carrier) {
		Chain[] chain = {null};
		return () -> chain[0] != null ? chain[0] : (chain[0] = chain(level, shooter.get(), carrier));
	}

	/**
	 * Responsable d'une explosion vanilla qui fait sauter un réacteur : le joueur qui en est la source indirecte (TNT qu'il a
	 * allumée, ou amorcée par une tranche d'une de ses chaînes), sinon le responsable naturel ({@link Shooter#natural}) : TNT de
	 * distributeur, creeper, cristal, lit, ancre, toute source qui n'est pas un joueur. Jamais le propriétaire du réacteur.
	 */
	public static Shooter responsibleFor(ServerLevel level, Explosion explosion) {
		return explosion.getIndirectSourceEntity() instanceof ServerPlayer player ? Shooter.ofPlayer(player) : Shooter.natural(level);
	}

	/**
	 * Chaîne d'une explosion vanilla (crochet C5 sur les vaisseaux, {@code onExplosionHit} dans le monde) : une seule par explosion,
	 * créée au premier réacteur armé qu'elle détruit, responsable {@link #responsibleFor}, sans porteur commun (chaque réacteur est
	 * le porteur de sa propre explosion). Le plafond de {@code maxReactorBlastsPerChain} vaut donc par déclenchement ; plusieurs
	 * explosions font plusieurs chaînes, et la garde globale reste le budget par tick.
	 */
	public static Supplier<Chain> explosionChain(ServerLevel level, Explosion explosion) {
		return () -> EXPLOSION_CHAINS.computeIfAbsent(explosion, key -> chain(level, responsibleFor(level, key), null));
	}

	/**
	 * Remet l'explosion {@code blast} à la file du niveau. {@code origin}, {@code rammer} : vaisseaux toujours abîmés ;
	 * {@code shooter} : responsable ; {@code queue} : file d'origine, dont le plafond compte les volatils de la chaîne (une chaîne de
	 * cette file est reprise telle quelle).
	 */
	public static void submit(ServerLevel level, @Nullable ShipEntity origin, @Nullable ShipEntity rammer, Shooter shooter, CrashBlasts.Blast blast,
		CrashBlasts.BlastQueue queue) {
		Chain chain = queue instanceof Chain own && own.level == level ? own : new Chain(level, queue, shooter, origin, rammer);
		chain.push(blast);
	}

	// --- Fin de tick -----------------------------------------------------------------------------------------------------------

	/**
	 * Détonations admises, puis tranches dans l'ordre d'arrivée, puis regroupement des objets et fin des tâches terminées. Rien sous
	 * {@code /tick freeze} (hors pas à pas) : les explosions attendent avec le reste du monde.
	 */
	static void endLevelTick(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		if (state == null || !level.tickRateManager().runsNormally()) {
			return;
		}
		long start = System.nanoTime();
		long backlogLimit = (long) Math.max(1, ConstructionSettings.blastBacklogFactor) * Math.max(1, ConstructionSettings.blastWorkPerTick);
		long spent = 0L;
		boolean first = true;
		while (!state.pending.isEmpty() && state.backlog() <= backlogLimit) {
			Pending next = state.pending.peek();
			long cost = detonationCost(next.blast().radius());
			if (!first && spent + cost > ConstructionSettings.blastDetonationCostPerTick) {
				break;
			}
			state.pending.poll();
			spent += cost;
			first = false;
			long detonationStart = System.nanoTime();
			detonate(level, state, next);
			maxDetonationNanos = Math.max(maxDetonationNanos, System.nanoTime() - detonationStart);
		}
		// Tranches : budget d'unités, et garde de temps qui compte aussi les détonations de ce tick ; au moins une cible par tick.
		long deadline = start + Math.max(0L, ConstructionSettings.blastSliceNanosPerTick);
		int budget = Math.max(1, ConstructionSettings.blastWorkPerTick);
		boolean handled = false;
		for (int i = 0; i < state.active.size() && budget > 0; i++) {
			Job job = state.active.get(i);
			while (budget > 0 && !job.done() && (!handled || System.nanoTime() < deadline)) {
				budget -= step(level, job);
				handled = true;
			}
		}
		Iterator<Job> jobs = state.active.iterator();
		while (jobs.hasNext()) {
			Job job = jobs.next();
			if (job.gridTouched) {
				// Récupération et contenus des blocs détruits dans le tick : regroupés en piles pleines, jamais supprimés.
				CollisionCraters.mergeFreshItems(level, job.itemBox, Integer.MAX_VALUE);
				job.gridTouched = false;
			}
			if (job.done()) {
				lastTerrainItems = job.terrainItems.pop(level, Math.max(0, ConstructionSettings.blastTerrainMaxItems));
				jobs.remove();
			}
		}
		if (!state.holdSince.isEmpty()) {
			state.holdSince.keySet().removeIf(ship -> !state.targets(ship));
		}
		if (state.pending.isEmpty() && state.active.isEmpty()) {
			LEVELS.remove(level);
		}
		recordTick(System.nanoTime() - start);
	}

	/** Coût d'une détonation de rayon {@code radius} dans le budget du tick : {@code ceil(r³)}. */
	static long detonationCost(double radius) {
		return (long) Math.ceil(Math.max(1.0, radius * radius * radius));
	}

	// --- Détonation ------------------------------------------------------------------------------------------------------------

	private static void detonate(ServerLevel level, LevelState state, Pending pending) {
		Chain chain = pending.chain();
		CrashBlasts.Blast blast = pending.blast();
		detonations++;
		// Centre : suit le vaisseau porteur s'il vit encore (il a pu bouger depuis l'armement).
		Vec3 center = blast.center();
		ShipEntity carrier = blast.carrier();
		if (carrier != null && blast.localCenter() != null && !carrier.isRemoved() && carrier.level() == level) {
			center = carrier.getTransform().toWorld(blast.localCenter());
		}
		CrashBlasts.Blast fired = blast.at(center);
		if (blast.kind() == CrashBlasts.Kind.MISSILES) {
			// Lance-missiles détruit par une explosion de la chaîne : chemin immédiat, inchangé, depuis la position de son porteur.
			CrashBlasts.explodeNow(level, chain.origin, chain.rammer, chain.shooter, fired, chain);
			return;
		}
		CrashBlasts.recordDetonation(fired);
		float radius = fired.radius();
		boolean accountable = WeaponRules.accountable(level, chain.shooter);
		// Pris avant l'explosion, qui tue souvent le meuleur ou le tireur proche. Audit 4.C1 : le déclencheur seulement (jamais le
		// propriétaire connecté : sans PvP, vanilla le rendrait, lui et son équipe, insensible à son propre réacteur) ; les entités sont
		// filtrées par les règles des dégâts physiques (entityFilter).
		ServerPlayer attacker = chain.shooter.attacker(level);
		Long2ObjectOpenHashMap<BlockState> terrain = accountable && level.getGameRules().get(VOLATILE_TERRAIN_DAMAGE)
			? new Long2ObjectOpenHashMap<>() : null;
		// Entités, son et particule vanilla : explosion sans effet sur les blocs (crochet C5 inactif), objets au sol épargnés ; ses rayons
		// capturent le terrain touché. Rayon ramené aux chunks chargés ; sous 1, effets seuls.
		float loaded = (float) loadedRadius(level, center, radius);
		if (loaded >= 1.0F) {
			DamageSource damage = level.damageSources().explosion(null, attacker);
			Calculator calculator = new Calculator(terrain, level, entityFilter(level, chain.shooter, blast));
			ModExplosions.explode(level, null, damage, calculator, center, loaded, Level.ExplosionInteraction.NONE);
		}
		effects(level, fired);
		double reach = ExplosionDamage.reach(radius);
		Job job = new Job(chain, fired, reach, attacker, liable(level, chain.shooter, blast), terrain != null && TerrainClaims.claimsProtect(level));
		collectShips(level, job, center, radius, reach);
		// Audit 4.B7 : les blocs de station suivent le réglage des armes comme les vaisseaux tiers, sauf pour un réacteur (règles
		// « physiques », D3, sans réglage des armes).
		if (accountable && (blast.kind() == CrashBlasts.Kind.REACTOR || WeaponSettings.damageShips)) {
			collectWorld(level, job, center, radius, reach);
		}
		if (terrain != null && loaded >= 1.0F) {
			for (Long2ObjectMap.Entry<BlockState> entry : terrain.long2ObjectEntrySet()) {
				long pos = entry.getLongKey();
				double dx = BlockPos.getX(pos) + 0.5 - center.x;
				double dy = BlockPos.getY(pos) + 0.5 - center.y;
				double dz = BlockPos.getZ(pos) + 0.5 - center.z;
				job.add(new Target(TERRAIN, Math.sqrt(dx * dx + dy * dy + dz * dz), null, pos, 0.0F, false, entry.getValue(), false));
			}
		}
		// Onde de choc lisible : du plus proche au plus loin.
		job.targets.sort(Comparator.comparingDouble(Target::distance));
		if (!job.targets.isEmpty()) {
			state.active.add(job);
			long now = level.getGameTime();
			for (ShipEntity ship : job.ships) {
				state.holdSince.putIfAbsent(ship, now);
			}
		}
		if (SpaceCraft.LOGGER.isDebugEnabled()) {
			SpaceCraft.LOGGER.debug("Explosion {} de rayon {} en {} : {} cible(s), {} vaisseau(x)", blast.kind(), radius, center, job.targets.size(),
				job.ships.size());
		}
	}

	/**
	 * Blocs de vaisseau de la sphère : vaisseaux « soi » (accidenté, éperonneur, porteur) toujours, sauf celui que le responsable doit
	 * épargner ({@link #spared}) ; les autres selon les règles des armes ({@link WeaponRules#mayDamageShip}) pour un réservoir, selon
	 * {@link #reactorMayDamageShip} pour un réacteur.
	 */
	private static void collectShips(ServerLevel level, Job job, Vec3 center, float radius, double reach) {
		Chain chain = job.chain;
		boolean reactor = job.blast.kind() == CrashBlasts.Kind.REACTOR;
		AABB box = new AABB(center, center).inflate(reach);
		List<BlockPos> cells = new ArrayList<>();
		List<Float> amounts = new ArrayList<>();
		for (ShipEntity ship : List.copyOf(ShipManager.get(level).intersecting(box))) {
			if (ship.isRemoved() || ship.isUnreadable() || ship.gridContext() == null) {
				continue;
			}
			Shooter answering = ship == chain.origin && chain.answersForOrigin() != null ? chain.answersForOrigin() : job.liable;
			boolean own = (ship == chain.origin || ship == chain.rammer || ship == job.blast.carrier()) && !spared(level, answering, ship);
			if (!own && !(reactor ? reactorMayDamageShip(level, chain.shooter, answering, job.attacker, ship)
				: WeaponRules.mayDamageShip(level, chain.shooter, answering, ship))) {
				continue;
			}
			cells.clear();
			amounts.clear();
			CrashBlasts.collectShipCells(ship, center, radius, reach, MIN_POINTS, cells, amounts);
			GridContext context = ship.gridContext();
			for (int i = 0; i < cells.size(); i++) {
				float points = amounts.get(i);
				BlockPos cell = cells.get(i);
				job.add(new Target(SHIP, distance(points, radius, reach), ship, cell.asLong(), points, own, null, breaks(context, cell, points)));
			}
			if (!cells.isEmpty()) {
				job.ships.add(ship);
			}
		}
	}

	/**
	 * Armes coupées, le vaisseau {@code ship} est-il épargné par l'explosion dont {@code liable} répond, même s'il porte le bloc qui saute ?
	 * Meuler le réacteur allumé d'un autre ne souffle pas son vaisseau, comme pour une station : le meulage, lui, reste permis.
	 */
	static boolean spared(ServerLevel level, Shooter liable, ShipEntity ship) {
		return WeaponRules.sparesProperty(level, liable, ship.owner(), ship.ownerName());
	}

	/**
	 * Règles « physiques » d'une explosion de réacteur sur un vaisseau qui n'est pas « soi » (D3). Rien n'est épargné au titre de
	 * l'alliance, du tir ami, de la construction du responsable ou du réglage des armes. Restent trois refus :
	 * <ul>
	 *   <li>un responsable qui n'a pas à répondre de ses actes ({@link WeaponRules#accountable}) ;</li>
	 *   <li>armes coupées sur un serveur multijoueur, le vaisseau d'un joueur dont {@code liable} n'est ni l'allié ni un opérateur
	 *       ({@link #spared}) ;</li>
	 *   <li>sur un serveur coopératif ({@code spacecraft:break_others_property} fausse), le vaisseau protégé d'un autre
	 *       ({@link ShipExplosions#protectedFrom}, avec le joueur responsable connecté) ; jamais celui du responsable lui-même.</li>
	 * </ul>
	 * Les protections du monde restent vérifiées bloc par bloc.
	 */
	static boolean reactorMayDamageShip(ServerLevel level, Shooter shooter, Shooter liable, @Nullable ServerPlayer attacker,
			ShipEntity ship) {
		if (!WeaponRules.accountable(level, shooter) || spared(level, liable, ship)) {
			return false;
		}
		if (ship.owner() != null && ship.owner().equals(shooter.owner())) {
			return true;
		}
		return !ShipExplosions.protectedFrom(level, ship, attacker);
	}

	/**
	 * Blocs constructibles du monde (stations) de la sphère, chunks chargés seulement ; réservoir : seulement avec
	 * {@link WeaponSettings#damageShips} (l'appelant), comme pour un vaisseau tiers.
	 */
	private static void collectWorld(ServerLevel level, Job job, Vec3 center, float radius, double reach) {
		List<BlockPos> cells = new ArrayList<>();
		List<Float> amounts = new ArrayList<>();
		CrashBlasts.collectWorldCells(level, center, radius, reach, MIN_POINTS, cells, amounts);
		StaticGridManager stations = StaticGridManager.get(level);
		for (int i = 0; i < cells.size(); i++) {
			float points = amounts.get(i);
			BlockPos cell = cells.get(i);
			job.add(new Target(WORLD, distance(points, radius, reach), null, cell.asLong(), points, false, null,
				breaks(stations.contextAt(cell), cell, points)));
		}
	}

	/**
	 * Les points prévus détruisent-ils le bloc constructible {@code pos} (état lu à la collecte, {@link ConstructionRules#destroys}) ?
	 * Sert seulement à prévoir le travail de la cible pour la garde d'arriéré ; la tranche relit le bloc.
	 */
	private static boolean breaks(@Nullable GridContext context, BlockPos pos, float points) {
		ConstructionState state = context == null ? null : ConstructionService.read(context, pos);
		return state != null && ConstructionRules.destroys(state, points);
	}

	/**
	 * Rayon de l'explosion vanilla ramené aux chunks chargés : {@code min(r, (dmin − 1) / 1,733)}, {@code dmin} étant la distance
	 * horizontale du centre au plus proche chunk absent de la boîte {@code ±ceil(1,733·r + 1)} (un rayon vanilla de rayon r va
	 * jusqu'à {@code 1,733·r} et lit chaque bloc de son chemin, ce qui chargerait le chunk). {@code r} si tout est chargé.
	 */
	static double loadedRadius(ServerLevel level, Vec3 center, double radius) {
		int range = Mth.ceil(RAY_REACH * radius + 1.0);
		int cx0 = Mth.floor(center.x - range) >> 4;
		int cx1 = Mth.floor(center.x + range) >> 4;
		int cz0 = Mth.floor(center.z - range) >> 4;
		int cz1 = Mth.floor(center.z + range) >> 4;
		double nearest = Double.POSITIVE_INFINITY;
		for (int cx = cx0; cx <= cx1; cx++) {
			for (int cz = cz0; cz <= cz1; cz++) {
				if (level.getChunkSource().getChunkNow(cx, cz) == null) {
					double dx = center.x - Mth.clamp(center.x, cx << 4, (cx << 4) + 16.0);
					double dz = center.z - Mth.clamp(center.z, cz << 4, (cz << 4) + 16.0);
					nearest = Math.min(nearest, Math.sqrt(dx * dx + dz * dz));
				}
			}
		}
		return Double.isInfinite(nearest) ? radius : Math.max(0.0, Math.min(radius, (nearest - 1.0) / RAY_REACH));
	}

	/** Distance au centre d'une cible de grille qui reçoit {@code points} (inverse de {@link ExplosionDamage#points}). */
	private static double distance(float points, float radius, double reach) {
		double peak = ConstructionSettings.explosionPointsPerRadius * radius;
		return peak > 0.0 ? Math.max(0.0, reach * (1.0 - points / peak)) : 0.0;
	}

	// --- Tranches --------------------------------------------------------------------------------------------------------------

	/**
	 * Traite la cible suivante de la tâche ; renvoie les unités dépensées. Une case déjà détruite ou absente (vaisseau parti, bloc
	 * cassé ou parti sur un fragment, chunk déchargé, terrain changé) n'est que relue : elle coûte au plus
	 * {@link ConstructionSettings#blastTerrainUnitCost} ; une cible de grille détruite coûte
	 * {@link ConstructionSettings#blastGridDestroyedUnitCost}.
	 */
	private static int step(ServerLevel level, Job job) {
		Target target = job.targets.get(job.next++);
		int cost = target.cost();
		job.remaining -= target.estimate();
		int absent = Math.min(cost, Math.max(1, ConstructionSettings.blastTerrainUnitCost));
		return switch (target.type()) {
			case SHIP -> hitShip(level, job, target, absent);
			case WORLD -> hitWorld(level, job, target, absent);
			default -> hitTerrain(level, job, target) ? cost : absent;
		};
	}

	/** Unités d'une cible de grille touchée : {@code blastGridUnitCost} si elle est seulement abîmée, plus si elle est détruite. */
	private static int gridCost(Target target, boolean destroyed) {
		return destroyed ? Math.max(target.cost(), ConstructionSettings.blastGridDestroyedUnitCost) : target.cost();
	}

	/**
	 * Bloc de vaisseau : relu (vaisseau vivant, case toujours constructible : une case partie sur un fragment après une scission y est
	 * de l'air), chunk chargé et protections du monde sauf pour un vaisseau « soi ». Renvoie les unités dépensées : {@code absent}
	 * si la case est déjà détruite ou absente, sinon {@link #gridCost}.
	 */
	private static int hitShip(ServerLevel level, Job job, Target target, int absent) {
		ShipEntity ship = target.ship();
		if (ship == null || ship.isRemoved() || ship.isUnreadable()) {
			return absent;
		}
		GridContext context = ship.gridContext();
		BlockPos pos = BlockPos.of(target.pos());
		if (context == null || !Constructible.is(ship.getBlockState(pos))) {
			return absent;
		}
		if (!target.own()) {
			BlockPos world = ShipProtection.worldPos(ship, pos);
			if (level.getChunkSource().getChunkNow(world.getX() >> 4, world.getZ() >> 4) == null) {
				return absent;
			}
			if (!job.chain.shooter.mayBreakAt(level, world)) {
				return target.cost();
			}
		}
		float points = ShieldGuard.blast(ship, job.blast.carrier(), Vec3.atCenterOf(pos), target.points());
		return points <= 0.0F ? target.cost() : gridCost(target, damage(level, job, context, pos, points, false));
	}

	/**
	 * Bloc constructible du monde : relu (chunk chargé, toujours constructible), protections du monde. Unités dépensées comme
	 * {@link #hitShip}.
	 */
	private static int hitWorld(ServerLevel level, Job job, Target target, int absent) {
		BlockPos pos = BlockPos.of(target.pos());
		LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
		if (chunk == null || !Constructible.is(chunk.getBlockState(pos))) {
			return absent;
		}
		if (!WeaponRules.mayDamageStation(level, job.liable, pos) || !job.chain.shooter.mayBreakAt(level, pos)) {
			return target.cost();
		}
		// Stations : seuls les réacteurs s'arment (les réservoirs et les lance-missiles du monde n'y explosaient pas).
		return gridCost(target, damage(level, job, StaticGridManager.get(level).contextAt(pos), pos, target.points(), true));
	}

	/**
	 * Bloc de terrain capturé : relu (chunk chargé, même bloc qu'à la capture, qui n'était ni de l'air, ni un bloc du mod, et pas de
	 * fluide ; sinon sauté), D1 ({@link TerrainClaims} : zones revendiquées comprises, sauf règle
	 * {@code spacecraft:claims_protect_terrain}), puis comme une TNT vanilla ({@code onExplosionHit} : butin,
	 * air, TNT amorcée), objets ordinaires au collecteur de la tâche, objets uniques posés tout de suite. Faux si le bloc a changé.
	 */
	private static boolean hitTerrain(ServerLevel level, Job job, Target target) {
		BlockPos pos = BlockPos.of(target.pos());
		LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
		if (chunk == null) {
			return false;
		}
		// Même bloc qu'à la capture, état libre : l'herbe enneigée perd sa neige, une clôture, un muret, une vitre, un escalier, un
		// coffre double, la redstone ou des feuilles changent d'état quand un voisin plus proche part avant eux.
		BlockState state = chunk.getBlockState(pos);
		if (state.getBlock() != target.state().getBlock() || !state.getFluidState().isEmpty()) {
			return false;
		}
		if (!TerrainClaims.mayDamage(level, job.chain.shooter, pos, job.terrainClaims)) {
			return true;
		}
		state.onExplosionHit(level, pos, job.decay(level), job.terrainItems::add);
		job.terrainItems.popUnique(level, pos);
		terrainBlocks++;
		return true;
	}

	/** Dégâts de grille d'une tranche, volatil armé compris ; vrai si le bloc est détruit. */
	private static boolean damage(ServerLevel level, Job job, GridContext context, BlockPos pos, float points, boolean reactorsOnly) {
		CrashBlasts.Blast chained = CrashBlasts.prepare(context, pos, points, () -> job.chain, reactorsOnly);
		ConstructionRules.DamageResult result = ConstructionService.damage(context, pos, points, level.getRandom(),
			ConstructionSettings.explosionSalvageRatio);
		if (result == null) {
			return false;
		}
		gridBlocks++;
		job.gridTouched = true;
		if (chained != null && result.destroyed()) {
			job.chain.push(chained);
		}
		return result.destroyed();
	}

	// --- Effets ----------------------------------------------------------------------------------------------------------------

	/**
	 * Effets de la détonation, particules vanilla seulement (le paquet de l'explosion vanilla est déjà parti) : grande gerbe
	 * d'un réservoir ; gerbes, éclair blanc, colonne de fumée et grondement d'un réacteur.
	 */
	private static void effects(ServerLevel level, CrashBlasts.Blast blast) {
		Vec3 c = blast.center();
		float radius = blast.radius();
		if (blast.kind() != CrashBlasts.Kind.REACTOR) {
			if (radius >= 2.0F) {
				// Une explosion sans effet sur les blocs est « petite » pour vanilla : la grande gerbe est envoyée à part.
				level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, true, false, c.x, c.y, c.z, 1, 0.0, 0.0, 0.0, 0.0);
			}
			return;
		}
		boolean large = radius > BlockDefinitions.SMALL_REACTOR.blastMaxRadius();
		double spread = radius / 3.0;
		level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, true, false, c.x, c.y, c.z, large ? 8 : 4, spread, spread, spread, 0.0);
		level.sendParticles(ColorParticleOption.create(ParticleTypes.FLASH, 0xFFFFFFFF), true, false, c.x, c.y, c.z, large ? 3 : 1, 0.0, 0.0, 0.0,
			0.0);
		double smoke = radius / 4.0;
		level.sendParticles(ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, true, false, c.x, c.y, c.z, large ? 48 : 24, smoke, smoke, smoke, 0.02);
		// Un grondement qui s'ajoute à l'explosion (son du paquet) et porte plus loin qu'elle.
		SESound sound = SESound.REACTOR_EXPLOSION;
		sound.play(level, null, c, SoundSource.BLOCKS, large ? SESound.LARGE_REACTOR_VOLUME : sound.volume(), sound.pitch());
	}

	/** « Pschitt » d'un réacteur au-delà du plafond de sa chaîne : uranium déjà consommé, fumée et grésillement seulement. */
	static void fizzle(ServerLevel level, Vec3 at) {
		fizzled++;
		level.sendParticles(ParticleTypes.LARGE_SMOKE, true, false, at.x, at.y, at.z, 20, 0.6, 0.6, 0.6, 0.02);
		SESound.REACTOR_FIZZLE.play(level, null, at, SoundSource.BLOCKS);
	}

	/**
	 * Calcul d'une explosion vanilla de bloc volatil sans effet sur les blocs ni sur les objets au sol (ni blessés ni repoussés) :
	 * explosions immédiates des lance-missiles ({@link CrashBlasts#explodeNow}). Mêmes dégâts et même recul pour les autres entités,
	 * filtrées comme celles des détonations ({@link #entityFilter}).
	 */
	static ExplosionDamageCalculator sparingItems(ServerLevel level, Shooter shooter, CrashBlasts.Blast blast) {
		return new Calculator(null, level, entityFilter(level, shooter, blast));
	}

	/**
	 * Filtre des entités d'une explosion de volatil (audit 4.C1) : le responsable s'il répond des entités
	 * ({@link WeaponRules#answersForEntities} : propriétaire ou joueur) ; sinon (déclencheur naturel : TNT de distributeur, creeper ;
	 * épave sans propriétaire ni pilote), le propriétaire du bloc qui saute ({@link CrashBlasts.Blast#owner} : propriétaire du
	 * vaisseau porteur, poseur du bloc de station ; {@link Shooter#naturalOwnedBy}, qui ne fait que restreindre : son équipage reste
	 * blessé) ; sans l'un ni l'autre, aucun (règle vanilla). Un joueur ne fait donc plus sauter le réacteur d'autrui contre un tiers,
	 * PvP coupé, en le posant au bord d'une zone et en le laissant sauter « naturellement ». Multijoueur seulement
	 * ({@link GridAgent#ownerRequired}, revue du lot A) : en solo, aucun filtre, comme avant l'audit.
	 */
	private static @Nullable Shooter entityFilter(ServerLevel level, Shooter shooter, CrashBlasts.Blast blast) {
		if (!GridAgent.ownerRequired(level.getServer())) {
			return null;
		}
		Shooter liable = liable(level, shooter, blast);
		return WeaponRules.answersForEntities(liable) ? liable : null;
	}

	/**
	 * Celui qui répond d'une explosion de volatil envers les autres joueurs ({@link #entityFilter}, {@link WeaponRules#sparesProperty}) :
	 * le responsable {@code shooter} s'il a un propriétaire ou un joueur, sinon le propriétaire du bloc qui saute s'il en a un.
	 */
	static Shooter liable(ServerLevel level, Shooter shooter, CrashBlasts.Blast blast) {
		return WeaponRules.answersForEntities(shooter) || blast.owner() == null ? shooter
			: Shooter.naturalOwnedBy(level, blast.owner(), blast.ownerName());
	}

	/**
	 * Calcul de l'explosion vanilla d'une détonation : aucun bloc touché ; les positions que ses rayons atteindraient, ni air, ni bloc
	 * du mod, ni bloc qui porte un fluide, sont capturées avec leur état dans {@code terrain} (null : aucune capture) ; objets au sol
	 * ni blessés ni repoussés. Avec un responsable {@code filter} (audit 4.C1), les entités que ses règles des dégâts physiques
	 * épargnent ({@link WeaponRules#mayHurtPhysically} : PvP, entités passives, protections du monde) ne sont ni blessées ni
	 * repoussées.
	 */
	private static final class Calculator extends ExplosionDamageCalculator {
		private final @Nullable Long2ObjectOpenHashMap<BlockState> terrain;
		private final ServerLevel level;
		private final @Nullable Shooter filter;
		/** Dernière entité jugée et sa réponse : vanilla demande les dégâts puis le recul de la même entité, coup sur coup. */
		private @Nullable Entity last;
		private boolean lastAllowed;

		Calculator(@Nullable Long2ObjectOpenHashMap<BlockState> terrain, ServerLevel level, @Nullable Shooter filter) {
			this.terrain = terrain;
			this.level = level;
			this.filter = filter;
		}

		private boolean allowed(Entity entity) {
			if (filter == null) {
				return true;
			}
			if (entity != last) {
				last = entity;
				lastAllowed = WeaponRules.mayHurtPhysically(level, filter, entity);
			}
			return lastAllowed;
		}

		@Override
		public boolean shouldBlockExplode(Explosion explosion, BlockGetter getter, BlockPos pos, BlockState state, float power) {
			if (terrain != null && !state.isAir() && !Constructible.is(state) && state.getFluidState().isEmpty()) {
				terrain.putIfAbsent(pos.asLong(), state);
			}
			return false;
		}

		@Override
		public boolean shouldDamageEntity(Explosion explosion, Entity entity) {
			return !(entity instanceof ItemEntity) && allowed(entity);
		}

		@Override
		public float getKnockbackMultiplier(Entity entity) {
			return entity instanceof ItemEntity || !allowed(entity) ? 0.0F : super.getKnockbackMultiplier(entity);
		}
	}

	// --- Gel des scissions -----------------------------------------------------------------------------------------------------

	/**
	 * Une tâche en cours vise-t-elle {@code ship}, gelé depuis moins de {@link ConstructionSettings#maxSplitHoldTicks} ticks ? Le
	 * compte part du premier gel du vaisseau ({@link LevelState#holdSince}) : une chaîne qui le vise sans fin ne le gèle pas plus
	 * longtemps. Gel levé, il se scinde ; les tranches qui visent ses cases parties sur un fragment sont sautées ({@link #hitShip}).
	 */
	static boolean holdsSplit(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return false;
		}
		LevelState state = LEVELS.get(level);
		if (state == null || state.active.isEmpty()) {
			return false;
		}
		Long since = state.holdSince.get(ship);
		return since != null && level.getGameTime() - since < ConstructionSettings.maxSplitHoldTicks && state.targets(ship);
	}

	// --- Mesures (tests) -------------------------------------------------------------------------------------------------------

	private static void recordTick(long nanos) {
		lastTickNanos = nanos;
		maxTickNanos = Math.max(maxTickNanos, nanos);
		RING[ringNext] = nanos;
		ringNext = (ringNext + 1) % RING_SIZE;
		ringCount = Math.min(RING_SIZE, ringCount + 1);
	}

	/** Explosions en attente de détonation dans ce niveau. */
	public static int pending(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0 : state.pending.size();
	}

	/** Rien en attente ni en cours dans ce niveau. */
	public static boolean idle(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null || state.pending.isEmpty() && state.active.isEmpty();
	}

	/** Détonations faites depuis le démarrage (tous niveaux). */
	public static long detonations() {
		return detonations;
	}

	/** « Pschitt » de réacteurs au-delà du plafond de leur chaîne depuis le démarrage. */
	public static long fizzled() {
		return fizzled;
	}

	/** Blocs de terrain retirés par les tranches depuis le démarrage. */
	public static long terrainBlocks() {
		return terrainBlocks;
	}

	/** Entités d'objets de terrain posées par la dernière explosion terminée. */
	public static int lastTerrainItems() {
		return lastTerrainItems;
	}

	/** Blocs de grille (vaisseaux, stations) touchés par les tranches depuis le démarrage. */
	public static long gridBlocks() {
		return gridBlocks;
	}

	/** Durée du dernier tick de travail (ns). */
	public static long lastTickNanos() {
		return lastTickNanos;
	}

	/** Durée du tick de travail le plus long depuis {@link #resetMeasures} (ns). */
	public static long maxTickNanos() {
		return maxTickNanos;
	}

	/**
	 * Durée de la détonation la plus longue depuis {@link #resetMeasures} (ns) : explosion vanilla et capture du terrain, effets,
	 * cibles et tri, sans les tranches du même tick.
	 */
	public static long maxDetonationNanos() {
		return maxDetonationNanos;
	}

	/** Durées des derniers ticks de travail (ns), au plus {@value #RING_SIZE}, du plus ancien au plus récent. */
	public static long[] tickNanos() {
		long[] copy = new long[ringCount];
		int first = (ringNext - ringCount + RING_SIZE) % RING_SIZE;
		for (int i = 0; i < ringCount; i++) {
			copy[i] = RING[(first + i) % RING_SIZE];
		}
		return copy;
	}

	/** Remet à zéro les durées (maximums, anneau). */
	public static void resetMeasures() {
		maxTickNanos = 0L;
		maxDetonationNanos = 0L;
		lastTickNanos = 0L;
		ringNext = 0;
		ringCount = 0;
	}
}
