package com.spacecraft.combat;

import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.Nullable;

/**
 * Dégâts des armes (balles, missiles, flammes de propulseur) aux blocs constructibles, et explosion des blocs volatils qu'elles
 * détruisent : le mécanisme des crashs ({@link CrashBlasts}, COLLISION_DAMAGE.md §2.7, docs/REACTOR_EXPLOSION_DESIGN.md) au nom du
 * tireur.
 * <ul>
 *   <li>Un réservoir d'hydrogène rempli, un lance-missiles (ou une tourelle lance-missiles) chargé ou un réacteur armé (en marche
 *       et chargé d'uranium, même hors service) qui cède à un coup explose ({@link CrashBlasts#prepare}) ; son contenu est
 *       consommé par l'explosion (il n'est pas lâché en plus : l'uranium disparaît), les autres blocs détruits gardent leurs objets
 *       récupérés et leur contenu.</li>
 *   <li><b>Chaîne</b> ({@link Chain}) : une explosion qui détruit d'autres volatils les fait exploser à leur tour, au plus
 *       {@link CrashBlasts#MAX_BLASTS} réservoirs et lance-missiles et, à part, {@code maxReactorBlastsPerChain} réacteurs par
 *       chaîne (une chaîne par bloc qui cède à une balle, une par explosion de missile, une par flamme) ; au-delà, un réservoir ou
 *       un lance-missiles est détruit sans exploser et lâche son contenu comme tout bloc, un réacteur ne fait qu'un « pschitt ».</li>
 *   <li>Les explosions partent en fin de tick du niveau, au plus {@link WeaponSettings#maxBlastsPerTick} par tick : un
 *       lance-missiles tout de suite, un réservoir ou un réacteur par {@link BlastJobs} (détonation en fin de tick, dégâts en
 *       tranches sur les ticks suivants, chaîne comprise). Les vaisseaux relèvent des règles des armes
 *       ({@link WeaponRules#mayDamageShip}, protections du monde bloc par bloc), sauf pour un réacteur (règles physiques, D3 :
 *       alliés compris) ; les stations, du responsable tenu de répondre et des protections du monde. Les réservoirs et les
 *       réacteurs creusent le terrain (règle {@code spacecraft:volatile_terrain_damage}) ; les lance-missiles le laissent
 *       intact.</li>
 * </ul>
 * Thread du serveur.
 */
public final class WeaponBlasts {
	private static final Map<ServerLevel, ArrayDeque<Chain>> LEVELS = new IdentityHashMap<>();

	private WeaponBlasts() {
	}

	/**
	 * Chaîne d'explosions d'un même coup : plafond, explosions à venir, tireur responsable et vaisseau d'origine ({@code origin}),
	 * toujours abîmé par ses explosions comme le vaisseau accidenté d'un crash (flamme d'un propulseur qui fait exploser un réservoir de
	 * son propre vaisseau, THRUSTER_DAMAGE_DESIGN §3.5) ; null pour les armes, dont le comportement ne change pas.
	 */
	public static final class Chain implements CrashBlasts.BlastQueue {
		private final Shooter shooter;
		private final @Nullable ShipEntity origin;
		private final ArrayDeque<CrashBlasts.Blast> blasts = new ArrayDeque<>();
		private final CrashBlasts.BlastBudget budget = new CrashBlasts.BlastBudget();
		private boolean queued;

		public Chain(Shooter shooter) {
			this(shooter, null);
		}

		public Chain(Shooter shooter, @Nullable ShipEntity origin) {
			this.shooter = shooter;
			this.origin = origin;
		}

		@Override
		public boolean tryReserve(CrashBlasts.Kind kind) {
			return budget.tryReserve(kind);
		}

		@Override
		public void push(CrashBlasts.Blast blast) {
			blasts.add(blast);
		}
	}

	public static void initialize() {
		ServerTickEvents.END_LEVEL_TICK.register(WeaponBlasts::endLevelTick);
		ServerLevelEvents.UNLOAD.register((server, level) -> LEVELS.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> LEVELS.clear());
	}

	/**
	 * {@code points} d'arme au bloc constructible {@code pos} de la grille {@code context} (règles déjà vérifiées), récupération
	 * {@code salvageRatio} à la destruction. Volatil qui cède : explosion réservée dans {@code chain} (une nouvelle chaîne si
	 * null), contenu consommé, explosion en fin de tick. Null si le bloc n'est pas constructible.
	 */
	public static ConstructionRules.@Nullable DamageResult damage(ServerLevel level, GridContext context, BlockPos pos, float points,
		double salvageRatio, Shooter shooter, @Nullable Chain chain) {
		return damage(level, context, pos, points, salvageRatio, shooter, chain, null);
	}

	/**
	 * Comme {@link #damage(ServerLevel, GridContext, BlockPos, float, double, Shooter, Chain)} ; une chaîne créée ici (volatil qui
	 * cède, {@code chain} null) a pour vaisseau d'origine {@code origin}, toujours abîmé par ses explosions.
	 */
	public static ConstructionRules.@Nullable DamageResult damage(ServerLevel level, GridContext context, BlockPos pos, float points,
		double salvageRatio, Shooter shooter, @Nullable Chain chain, @Nullable ShipEntity origin) {
		// Bloc de plusieurs cases touché par une case secondaire : block entity (réservoir, munitions) et entrée de sa case principale.
		pos = MultiCellBlock.owner(context, pos);
		// Volatil qui cède : explosion réservée dans la chaîne (créée seulement s'il le faut), contenu consommé.
		Chain[] target = {chain};
		CrashBlasts.Blast blast = CrashBlasts.prepare(context, pos, points,
			() -> target[0] != null ? target[0] : (target[0] = new Chain(shooter, origin)), false);
		ConstructionRules.DamageResult result = ConstructionService.damage(context, pos, points, level.getRandom(), salvageRatio);
		if (blast != null && result != null && result.destroyed()) {
			Chain queue = target[0];
			queue.push(blast);
			if (!queue.queued) {
				queue.queued = true;
				LEVELS.computeIfAbsent(level, key -> new ArrayDeque<>()).add(queue);
			}
		}
		return result;
	}

	/** Le bloc constructible {@code pos} (case propriétaire) cède-t-il à {@code points} ? Faux s'il n'est pas constructible. */
	static boolean willBreak(GridContext context, BlockPos pos, float points) {
		ConstructionState state = ConstructionService.read(context, pos);
		return state != null && ConstructionRules.destroys(state, points);
	}

	/** Explosions en attente, au plus {@link WeaponSettings#maxBlastsPerTick} ; une chaîne vide quitte la file. */
	static void endLevelTick(ServerLevel level) {
		ArrayDeque<Chain> chains = LEVELS.get(level);
		if (chains == null) {
			return;
		}
		int budget = Math.max(1, WeaponSettings.maxBlastsPerTick);
		while (budget > 0 && !chains.isEmpty()) {
			Chain chain = chains.peek();
			CrashBlasts.Blast blast = chain.blasts.poll();
			if (blast == null) {
				chains.poll();
				continue;
			}
			budget--;
			CrashBlasts.explode(level, chain.origin, null, chain.shooter, blast, chain);
		}
		while (!chains.isEmpty() && chains.peek().blasts.isEmpty()) {
			chains.poll();
		}
		if (chains.isEmpty()) {
			LEVELS.remove(level);
		}
	}

	/** Explosions en attente dans ce niveau (tests). */
	public static int pending(ServerLevel level) {
		ArrayDeque<Chain> chains = LEVELS.get(level);
		if (chains == null) {
			return 0;
		}
		int count = 0;
		for (Chain chain : chains) {
			count += chain.blasts.size();
		}
		return count;
	}
}
