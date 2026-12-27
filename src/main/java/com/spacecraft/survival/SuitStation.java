package com.spacecraft.survival;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.SolarPanelBlockEntity;
import com.spacecraft.content.menu.SEMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasPool;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.link.PowerLinks;
import com.spacecraft.grid.power.PowerProducer;
import com.spacecraft.grid.power.PowerStorage;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.registry.ModTags;
import com.spacecraft.ship.dock.UnloadedParts;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Station de soin et de recharge (P5_DESIGN §8.1), logique commune de la salle médicale et du kit de survie : profil
 * ({@link BlockDefinitions.HealingStationDefinition}) et suivi des joueurs traités.
 *
 * <p>Un joueur est traité s'il a ouvert le menu de <em>cette</em> station, si son œil est à moins de
 * {@link #RANGE} blocs du centre du bloc, si le bloc est fonctionnel et s'il a besoin de soin (blessé ou combinaison pas
 * pleine). La station demande alors la puissance du profil au tick suivant ; le soin, la recharge d'énergie et le gaz pris au réseau de convoyeurs suivent la satisfaction électrique
 * reçue (rien sans énergie). On ne prend jamais plus de gaz que la combinaison n'en accepte.
 *
 * <p>Électrolyse (kit de survie) : si le réseau n'a aucun gaz et que la combinaison en manque, une unité de glace de
 * l'inventaire du joueur toutes les 20 ticks donne 100 L d'O2 et 200 L d'H2 (l'excès est perdu) : de quoi démarrer
 * dans l'espace sans générateur.
 */
public final class SuitStation {
	/** Portée du soin : œil à au plus 3 blocs du centre du bloc (de sa case la plus proche s'il en a plusieurs). */
	public static final double RANGE = 3.0;
	private static final int ELECTROLYSIS_INTERVAL = 20;
	private static final long NEVER = Long.MIN_VALUE / 2;

	private final BlockDefinitions.HealingStationDefinition definition;
	private long lastEligibleTick = NEVER;
	private long lastTreatedTick = NEVER;

	public SuitStation(BlockDefinitions.HealingStationDefinition definition) {
		this.definition = definition;
	}

	/**
	 * Tick de la station : joueurs traités à la satisfaction {@code satisfaction} reçue au dernier bilan.
	 *
	 * @return nombre de joueurs qui ont le menu de la station ouvert à portée (ils demandent l'énergie du tick suivant)
	 */
	public int tick(GridContext context, SEBlockEntity owner, double satisfaction) {
		long now = context.level().getGameTime();
		List<ServerPlayer> players = eligible(context, owner);
		players.removeIf(player -> !needsCare(player, SuitService.runtime(player)));
		if (players.isEmpty()) {
			return 0;
		}
		lastEligibleTick = now;
		if (satisfaction <= 0.0) {
			return players.size();
		}
		ConveyorNetwork network = context.grid().conveyorNetwork(owner.gridPos());
		// Réservoirs publics ou d'alliés du propriétaire de la station seulement (docs/OWNERSHIP.md).
		GasPool pool = network != null ? network.gasFor(owner) : GasPool.empty();
		for (ServerPlayer player : players) {
			SuitRuntime runtime = SuitService.runtime(player);
			float health = player.getHealth();
			SuitService.heal(player, (float) (definition.healPerSecond() / 20.0 * satisfaction));
			double given = player.getHealth() - health;
			given += runtime.chargeEnergy(definition.energyPerSecond() / 20.0 * satisfaction);
			double flow = definition.gasPerTick() * satisfaction;
			given += runtime.chargeOxygen(pool.extract(GasType.OXYGEN, Math.min(flow, runtime.oxygenSpace())));
			given += runtime.chargeHydrogen(pool.extract(GasType.HYDROGEN, Math.min(flow, runtime.hydrogenSpace())));
			if (definition.electrolysis() && pool.available(GasType.OXYGEN) <= 1.0E-6 && pool.available(GasType.HYDROGEN) <= 1.0E-6
				&& electrolyse(player, runtime, now)) {
				given += 1.0;
			}
			if (given > 0.0) {
				runtime.treatedTick = now;
				lastTreatedTick = now;
			}
		}
		return players.size();
	}

	/** Blessé, ou combinaison pas pleine : la station a de quoi faire. */
	private static boolean needsCare(ServerPlayer player, SuitRuntime runtime) {
		return player.getHealth() < player.getMaxHealth() || runtime.energySpace() > 1.0E-6 || runtime.oxygenSpace() > 0.05
			|| runtime.hydrogenSpace() > 0.05;
	}

	/** Puissance demandée : celle du profil tant qu'au moins un joueur était à traiter au tick précédent. */
	public double demand(long now) {
		return now - lastEligibleTick <= 1 ? definition.powerMW() : 0.0;
	}

	/** Puissance demandée pendant un soin, quel que soit le nombre de joueurs traités. */
	public double maxDemand() {
		return definition.powerMW();
	}

	/** Un joueur a été soigné ou rechargé à ce tick ou au précédent (affichage). */
	public boolean treating(long now) {
		return now - lastTreatedTick <= 1;
	}

	/** Joueurs qui ont le menu de cette station ouvert, à portée, la station étant fonctionnelle. */
	private static List<ServerPlayer> eligible(GridContext context, SEBlockEntity owner) {
		List<ServerPlayer> result = new ArrayList<>();
		if (!owner.isWorking()) {
			return result;
		}
		for (Player player : context.level().players()) {
			if (player instanceof ServerPlayer serverPlayer && viewing(player, owner) && player.isAlive() && inRange(player, context, owner.gridPos())) {
				result.add(serverPlayer);
			}
		}
		return result;
	}

	/** Le joueur a ouvert le menu de cette block entity. */
	private static boolean viewing(Player player, SEBlockEntity owner) {
		return player.containerMenu instanceof SEMenu menu && menu.blockEntity() == owner;
	}

	/**
	 * Œil du joueur à au plus {@link #RANGE} blocs du centre du bloc (position monde, vaisseau compris) ; bloc de plusieurs cases : du
	 * centre de sa case la plus proche, pour qu'on soit soigné de tous ses côtés.
	 */
	public static boolean inRange(Player player, GridContext context, BlockPos gridPos) {
		for (BlockPos cell : stationCells(context.getBlockState(gridPos), gridPos)) {
			if (player.getEyePosition().distanceToSqr(context.toWorld(Vec3.atCenterOf(cell))) <= RANGE * RANGE) {
				return true;
			}
		}
		return false;
	}

	/** Cases d'une station dont la case principale, d'état {@code state}, est en {@code pos} : elle d'abord. */
	public static List<BlockPos> stationCells(BlockState state, BlockPos pos) {
		List<MultiCellBlock.Cell> others = MultiCellBlock.secondaries(state, pos);
		if (others.isEmpty()) {
			return List.of(pos);
		}
		List<BlockPos> cells = new ArrayList<>(others.size() + 1);
		cells.add(pos);
		for (MultiCellBlock.Cell cell : others) {
			cells.add(cell.pos());
		}
		return cells;
	}

	/** Une unité de glace de l'inventaire du joueur toutes les 20 ticks, la plus petite d'abord ; vrai si elle a servi. */
	private static boolean electrolyse(ServerPlayer player, SuitRuntime runtime, long now) {
		if (now - runtime.lastElectrolysisTick < ELECTROLYSIS_INTERVAL || (runtime.oxygenSpace() < 1.0 && runtime.hydrogenSpace() < 1.0)) {
			return false;
		}
		Inventory inventory = player.getInventory();
		int best = -1;
		int bestUnits = Integer.MAX_VALUE;
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			int units = ModTags.iceUnits(inventory.getItem(slot));
			if (units > 0 && units < bestUnits) {
				best = slot;
				bestUnits = units;
			}
		}
		if (best < 0) {
			return false;
		}
		ItemStack stack = inventory.getItem(best);
		stack.shrink(1);
		inventory.setChanged();
		BlockDefinitions.GasGeneratorDefinition generator = BlockDefinitions.OXYGEN_HYDROGEN_GENERATOR;
		runtime.chargeOxygen(bestUnits * generator.oxygenPerIce());
		runtime.chargeHydrogen(bestUnits * generator.hydrogenPerIce());
		runtime.lastElectrolysisTick = now;
		return true;
	}

	// --- Réapparition --------------------------------------------------------------------------------

	/**
	 * Case d'arrivée d'une station : devant la face avant de sa case principale, sinon au-dessus d'elle ; deux blocs libres (règle
	 * vanilla de la réapparition forcée : {@code isPossibleToRespawnInThis}), jamais une case de la station elle-même (couchée, ses
	 * autres cases sont au-dessus : on passe par-dessus). Null s'il n'y a pas de place. Case avant dans un chunk pas chargé
	 * (station au bord de la zone chargée, à la mort d'un joueur lointain) : tenue pour libre, sans la lire, car la lire chargerait le
	 * chunk ; elle est relue à la réapparition.
	 */
	public static @Nullable BlockPos arrivalCell(GridContext context, BlockPos pos, BlockState state) {
		return arrivalCell(pos, state, cell -> !readable(context, cell) || free(context.getBlockState(cell)));
	}

	/** {@link #arrivalCell(GridContext, BlockPos, BlockState)} d'une station du monde, sans passer par sa grille (blocs juste posés). */
	public static @Nullable BlockPos arrivalCell(ServerLevel level, BlockPos pos, BlockState state) {
		return arrivalCell(pos, state, cell -> !readable(level, cell) || free(level.getBlockState(cell)));
	}

	private static @Nullable BlockPos arrivalCell(BlockPos pos, BlockState state, Predicate<BlockPos> free) {
		Direction facing = SEBlock.facing(state);
		BlockPos front = pos.relative(facing);
		if (facing.getAxis().isHorizontal() && free.test(front) && free.test(front.above())) {
			return front;
		}
		List<BlockPos> own = stationCells(state, pos);
		BlockPos above = pos.above();
		while (own.contains(above)) {
			above = above.above();
		}
		return free.test(above) && free.test(above.above()) ? above : null;
	}

	/**
	 * Case lisible sans charger de chunk ni attendre : à bord, toujours ; dans le monde, chunk prêt ({@code isLoaded} est déjà vrai
	 * d'un chunk seulement demandé, que la lecture attendrait).
	 */
	private static boolean readable(GridContext context, BlockPos pos) {
		return !(context.grid() instanceof StaticGrid) || readable(context.level(), pos);
	}

	/** Le chunk de cette case du monde est-il prêt ? Ne charge rien. */
	public static boolean readable(Level level, BlockPos pos) {
		return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
	}

	private static boolean free(BlockState state) {
		return state.getBlock().isPossibleToRespawnInThis(state);
	}

	/** Lacet local qui regarde une station de cette orientation (depuis la case devant elle). */
	public static float facingYaw(BlockState state) {
		Direction facing = SEBlock.facing(state);
		return facing.getAxis().isHorizontal() ? facing.getOpposite().toYRot() : 0.0F;
	}

	/**
	 * La station est fonctionnelle et une source d'énergie l'atteint : une batterie chargée qui débite (fonctionnelle, en marche, pas
	 * en recharge seule) ou un producteur disponible, sur sa grille ou sur une grille qui partage l'énergie avec elle
	 * ({@link PowerLinks#sharing} : base ou tête d'une articulation, vaisseau amarré par un connecteur verrouillé). On regarde les
	 * nœuds eux-mêmes et non le dernier bilan, vide tant qu'une grille reconstruite n'a pas été résolue (c'est le cas au tick d'une
	 * réapparition, quand le départ de l'ancien joueur a changé l'état des chunks).
	 */
	public static boolean powered(GridContext context, BlockPos gridPos) {
		return context.isFunctional(gridPos) && anySource(PowerLinks.sharing(context.level(), context.grid()));
	}

	/**
	 * La station peut-elle accueillir une réapparition : alimentée ({@link #powered}), ou fonctionnelle avec une partie de sa
	 * construction pas chargée ({@link UnloadedParts} : tête, vaisseau amarré, bout de base) ? La source d'énergie peut s'y trouver,
	 * et rien ne permet de le savoir sans charger de chunk : on fait confiance au lien, comme pour un vaisseau déchargé, au lieu de
	 * l'effacer pour de bon. Cas courant : une mort loin de la base, dont la station se charge avant la tête qui porte la batterie.
	 */
	public static boolean respawnPowered(GridContext context, BlockPos gridPos) {
		if (!context.isFunctional(gridPos)) {
			return false;
		}
		List<BlockGrid> grids = PowerLinks.sharing(context.level(), context.grid());
		return anySource(grids) || context.level() instanceof ServerLevel level && grids.stream().anyMatch(grid -> UnloadedParts.of(level, grid));
	}

	private static boolean anySource(List<BlockGrid> grids) {
		for (BlockGrid grid : grids) {
			if (hasSource(grid)) {
				return true;
			}
		}
		return false;
	}

	/** Production disponible ; celle d'un panneau solaire est recalculée s'il n'est pas tické (mort loin de la base). */
	private static double output(PowerProducer producer, @Nullable GridContext context) {
		return producer instanceof SolarPanelBlockEntity panel && context != null ? panel.outputNow(context) : producer.availableOutput();
	}

	private static boolean hasSource(BlockGrid grid) {
		GridContext context = ConstructResolver.contextOf(grid);
		for (SEBlockEntity node : grid.blockEntities()) {
			if (!(node instanceof PowerStorage || node instanceof PowerProducer)) {
				continue;
			}
			// Un bloc tout juste relu ne connaît son état fonctionnel qu'à son premier tick : on le met à jour avant de lire sa puissance.
			if (context != null && readable(context, node.gridPos())) {
				node.refreshFunctional(context);
			}
			if (node instanceof PowerStorage storage && storage.stored() > 1.0E-12 && storage.maxOutput() > 1.0E-12
				|| node instanceof PowerProducer producer && output(producer, context) > 1.0E-12) {
				return true;
			}
		}
		return false;
	}
}
