package com.spacecraft.content.block.door;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.door.SlidingDoorBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.pressure.AirtightBlock;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.registry.SESound;
import com.spacecraft.ship.interact.ShipPlaceContext;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Porte coulissante étanche (P7_DESIGN §9 et §9.6). Une pose = une <b>porte de 2 blocs</b> ({@link #HALF} : moitié basse et
 * moitié haute, 1 bloc de large), comme une porte vanilla ; plusieurs portes voisines de même axe forment un groupe qui s'ouvre
 * ensemble ({@link DoorGroups}, porte double).
 *
 * <ul>
 *   <li>{@link #HALF} : {@link DoorHalf#LOWER} porte la block entity et l'unique entrée de construction ({@link MultiCellBlock}) ;
 *       {@link DoorHalf#UPPER} la suit (palier, phase, cible, signal) et disparaît avec elle. {@link DoorHalf#SINGLE}, valeur par
 *       défaut, est l'ancienne porte d'une case (mondes existants) : elle garde exactement l'ancien comportement.</li>
 *   <li>{@link #FACING} : normale au panneau, horizontale pour une porte de 2 blocs (pose orientée vers le joueur, panneau
 *       perpendiculaire au regard) ; une ancienne porte peut être tournée vers le haut ou le bas (trappe).</li>
 *   <li>{@link #OPEN} : cible ; {@link #PHASE} : 0 (fermée) à 3 (ouverte). La block entity fait avancer la phase vers la cible,
 *       une phase toutes les {@code doorPhaseTicks} ticks, dans le monde comme à bord (aucun rendu de block entity : la
 *       phase est un modèle, R4) ; celle d'une moitié basse anime aussi la moitié haute.</li>
 *   <li>{@link #POWERED} (monde) : signal de redstone reçu par l'une ou l'autre moitié, seulement si le réglage « Réagit à la
 *       redstone » de la porte est actif (désactivé par défaut : un sas ne s'ouvre pas de l'extérieur à travers la coque) ; à
 *       chaque front, la cible du groupe suit le signal ({@link #updateRedstone}).</li>
 *   <li>Forme (par case) : panneau de 4/16 centré dans la case, deux battants de 8, 5, 2 puis 0 seizièmes, et à la phase 3 deux
 *       montants de 1/16 : il reste un passage de 14/16.</li>
 *   <li>Étanche seulement fermée ({@link AirtightBlock} : paroi en phase 0, traversable dès la phase 1) ; la règle du palier
 *       passe avant : un squelette de porte est un trou.</li>
 * </ul>
 */
public class SlidingDoorBlock extends SEEntityBlock implements AirtightBlock, MultiCellBlock {
	public static final MapCodec<SlidingDoorBlock> CODEC = simpleCodec(SlidingDoorBlock::new);
	public static final BooleanProperty OPEN = BlockStateProperties.OPEN;
	/** Signal de redstone reçu (monde, réglage « Réagit à la redstone » actif) : la porte suit ses fronts. */
	public static final BooleanProperty POWERED = BlockStateProperties.POWERED;
	/** Moitié d'une porte de 2 blocs ; {@link DoorHalf#SINGLE} (défaut) pour une ancienne porte d'une case. */
	public static final EnumProperty<DoorHalf> HALF = EnumProperty.create("half", DoorHalf.class);
	public static final int OPEN_PHASE = 3;
	public static final IntegerProperty PHASE = IntegerProperty.create("phase", 0, OPEN_PHASE);
	/** Largeur de chaque battant (seizièmes) selon la phase. */
	private static final int[] LEAF_WIDTH = {8, 5, 2, 0};
	/** Formes par axe du panneau (axe de {@link #FACING}) et par phase. */
	private static final Map<Direction.Axis, VoxelShape[]> SHAPES = createShapes();

	public SlidingDoorBlock(Properties properties) {
		super(properties);
		registerDefaultState(defaultDoorState());
	}

	/** État par défaut (fermée, face au nord, ancienne porte d'une case) ; la porte de hangar y ajoute sa propriété. */
	protected BlockState defaultDoorState() {
		BlockState state = stateDefinition.any().setValue(FACING, Direction.NORTH).setValue(OPEN, false).setValue(PHASE, 0).setValue(POWERED, false);
		return state.hasProperty(HALF) ? state.setValue(HALF, DoorHalf.SINGLE) : state;
	}

	/**
	 * La porte se pose-t-elle en deux moitiés ({@link #HALF}) ? Oui pour la porte coulissante ; la porte de hangar (grille de
	 * blocs) non. Appelée pendant la construction du bloc ({@code createBlockStateDefinition}) : ne lit aucun champ.
	 */
	protected boolean hasHalves() {
		return true;
	}

	@Override
	protected MapCodec<? extends SlidingDoorBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, OPEN, PHASE, POWERED);
		if (hasHalves()) {
			builder.add(HALF);
		}
	}

	private static Map<Direction.Axis, VoxelShape[]> createShapes() {
		Map<Direction.Axis, VoxelShape[]> shapes = new EnumMap<>(Direction.Axis.class);
		for (Direction.Axis axis : Direction.Axis.values()) {
			VoxelShape[] phases = new VoxelShape[OPEN_PHASE + 1];
			for (int phase = 0; phase <= OPEN_PHASE; phase++) {
				int width = LEAF_WIDTH[phase];
				// Montants à la phase 3, battants avant (ils recouvrent les montants).
				int edge = width == 0 ? 1 : width;
				phases[phase] = Shapes.or(slab(axis, 0, edge), slab(axis, 16 - edge, 16));
			}
			shapes.put(axis, phases);
		}
		return shapes;
	}

	/**
	 * Morceau de panneau de {@code from} à {@code to} seizièmes le long de son axe de glissement : épaisseur 6–10 selon
	 * l'axe du panneau ; glisse selon x (axes Z et Y) ou z (axe X).
	 */
	private static VoxelShape slab(Direction.Axis axis, int from, int to) {
		return switch (axis) {
			case Z -> Block.box(from, 0, 6, to, 16, 10);
			case X -> Block.box(6, 0, from, 10, 16, to);
			case Y -> Block.box(from, 6, 0, to, 10, 16);
		};
	}

	/** Forme du panneau d'axe {@code axis} à la phase donnée (forme de collision et de contour). */
	public static VoxelShape shape(Direction.Axis axis, int phase) {
		return SHAPES.get(axis)[Math.clamp(phase, 0, OPEN_PHASE)];
	}

	public static VoxelShape shape(BlockState state) {
		return state.getBlock() instanceof SlidingDoorBlock door ? door.shapeAt(state, state.getValue(PHASE)) : Shapes.block();
	}

	/**
	 * Forme de ce bloc dans l'état donné, à la phase {@code phase} (la block entity teste la phase suivante avant de fermer).
	 * Porte coulissante : deux battants qui s'écartent (même forme pour chaque moitié d'une porte de 2 blocs) ; la porte de
	 * hangar redéfinit (rideau qui remonte).
	 */
	public VoxelShape shapeAt(BlockState state, int phase) {
		return shape(facing(state).getAxis(), phase);
	}

	/** Ticks entre deux phases de l'animation. */
	public int phaseTicks() {
		return PressureSettings.doorPhaseTicks;
	}

	/** Son de la porte qui s'ouvre ({@code open}) ou se ferme : il dure la course du panneau et se lance dès l'ordre. */
	public SESound moveSound(boolean open) {
		return open ? SESound.SLIDING_DOOR_OPEN : SESound.SLIDING_DOOR_CLOSE;
	}

	/** Deux blocs sont-ils de la même porte (même bloc, même axe de panneau) ? Voir {@link DoorGroups}. */
	public boolean sameDoor(BlockState state, BlockState other) {
		return other.getBlock() == this && SEBlock.facing(other).getAxis() == SEBlock.facing(state).getAxis();
	}

	// --- Moitiés (porte de 2 blocs) ------------------------------------------------------------------------

	/** Moitié d'un état de porte ; {@link DoorHalf#SINGLE} pour un état sans la propriété (porte de hangar). */
	public static DoorHalf half(BlockState state) {
		return state.hasProperty(HALF) ? state.getValue(HALF) : DoorHalf.SINGLE;
	}

	/** Moitié d'une porte de 2 blocs ? */
	public static boolean isTall(BlockState state) {
		return half(state).isTall();
	}

	/** Position de l'autre moitié d'une porte de 2 blocs, ou null pour une porte d'une case. */
	public static @Nullable BlockPos otherHalfPos(BlockState state, BlockPos pos) {
		return switch (half(state)) {
			case LOWER -> pos.above();
			case UPPER -> pos.below();
			case SINGLE -> null;
		};
	}

	/** {@code other} est-il l'autre moitié attendue de la moitié {@code state} (même bloc, moitié opposée) ? */
	public boolean isOtherHalf(BlockState state, BlockState other) {
		DoorHalf half = half(state);
		return half.isTall() && other.getBlock() == this && half(other) == (half == DoorHalf.LOWER ? DoorHalf.UPPER : DoorHalf.LOWER);
	}

	@Override
	public BlockPos mainCell(BlockState state, BlockPos pos) {
		return half(state) == DoorHalf.UPPER ? pos.below() : pos;
	}

	@Override
	public List<Cell> secondaryCells(BlockState mainState, BlockPos mainPos) {
		return half(mainState) == DoorHalf.LOWER ? List.of(new Cell(mainPos.above(), mainState.setValue(HALF, DoorHalf.UPPER))) : List.of();
	}

	@Override
	public int cellCount(BlockState state) {
		return isTall(state) ? 2 : 1;
	}

	/**
	 * Pose : porte de 2 blocs, panneau vertical face au joueur, moitié basse à la case visée. La place de la moitié haute est
	 * vérifiée par {@link #canSurvive} (objet de bloc, outil de construction dans le monde) et par le service de construction
	 * (toute pose de squelette) ; l'aperçu de l'outil la montre en rouge si elle manque (l'état est donc toujours rendu pour
	 * l'outil). Objet de bloc dans le monde : la case du haut doit aussi être libre d'entités et permise au joueur, sinon refus.
	 * La porte de hangar garde la pose orientée à six faces.
	 */
	@Override
	public @Nullable BlockState getStateForPlacement(BlockPlaceContext context) {
		if (!hasHalves()) {
			return super.getStateForPlacement(context);
		}
		BlockState state = defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite()).setValue(HALF, DoorHalf.LOWER);
		if (!(context instanceof ShipPlaceContext) && context.getItemInHand().is(asItem())) {
			BlockPos above = context.getClickedPos().above();
			Level level = context.getLevel();
			Player player = context.getPlayer();
			BlockState upper = state.setValue(HALF, DoorHalf.UPPER);
			if (level.isOutsideBuildHeight(above) || !level.getBlockState(above).canBeReplaced(context)
				|| !level.isUnobstructed(upper, above, player == null ? CollisionContext.empty() : CollisionContext.placementContext(player))
				|| player != null && !level.mayInteract(player, above)) {
				return null;
			}
		}
		return state;
	}

	/**
	 * Monde : une moitié basse posée (objet de bloc, outil, soudure d'une projection, {@code /setblock}) pose aussitôt sa moitié
	 * haute, avant les mises à jour de voisinage : une plante double remplacée en entier (pied dans la case du bas, tête dans
	 * celle du haut) ne peut ainsi pas retirer la moitié basse en disparaissant. Case du haut occupée : rien (la pose a été
	 * refusée avant, sauf commande d'opérateur).
	 */
	@Override
	protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
		super.onPlace(state, level, pos, oldState, movedByPiston);
		if (half(state) != DoorHalf.LOWER || oldState.is(this)) {
			return;
		}
		BlockPos above = pos.above();
		BlockState current = level.getBlockState(above);
		if (!isOtherHalf(state, current) && !level.isOutsideBuildHeight(above) && current.canBeReplaced()) {
			level.setBlock(above, state.setValue(HALF, DoorHalf.UPPER), Block.UPDATE_ALL);
		}
	}

	/** Moitié basse : la case du dessus doit être libre (ou déjà sa moitié haute) ; moitié haute : la moitié basse dessous. */
	@Override
	protected boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
		return switch (half(state)) {
			case SINGLE -> super.canSurvive(state, level, pos);
			case LOWER -> {
				BlockPos above = pos.above();
				BlockState up = level.getBlockState(above);
				yield !level.isOutsideBuildHeight(above) && (up.canBeReplaced() || isOtherHalf(state, up));
			}
			case UPPER -> isOtherHalf(state, level.getBlockState(pos.below()));
		};
	}

	/**
	 * Monde : une moitié de porte de 2 blocs dont l'autre moitié disparaît (meulée, détruite, cassée en créatif, remplacée)
	 * disparaît aussi ; sinon elle en reprend l'état (phase, cible, palier, signal), comme une porte vanilla. À bord, il n'y a
	 * pas de mises à jour de voisinage : le service de construction et la block entity écrivent les deux moitiés.
	 */
	@Override
	protected BlockState updateShape(BlockState state, LevelReader level, ScheduledTickAccess ticks, BlockPos pos, Direction directionToNeighbour,
		BlockPos neighbourPos, BlockState neighbourState, RandomSource random) {
		DoorHalf half = half(state);
		if (half.isTall() && directionToNeighbour == (half == DoorHalf.LOWER ? Direction.UP : Direction.DOWN)) {
			return isOtherHalf(state, neighbourState) ? neighbourState.setValue(HALF, half) : Blocks.AIR.defaultBlockState();
		}
		return super.updateShape(state, level, ticks, pos, directionToNeighbour, neighbourPos, neighbourState, random);
	}

	/**
	 * Pose par l'objet de bloc (comme une porte vanilla) : la moitié haute suit la moitié basse (déjà posée par {@link #onPlace}
	 * côté serveur ; ici aussi pour la prédiction du client). L'outil de construction l'a déjà posée (au même palier) : rien n'est
	 * réécrit.
	 */
	@Override
	public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity by, ItemStack itemStack) {
		if (half(state) == DoorHalf.LOWER) {
			BlockPos above = pos.above();
			if (!isOtherHalf(state, level.getBlockState(above))) {
				level.setBlock(above, state.setValue(HALF, DoorHalf.UPPER), Block.UPDATE_ALL);
			}
		}
		super.setPlacedBy(level, pos, state, by, itemStack);
	}

	/**
	 * Redstone (monde) : un voisin a changé ; la porte relit son signal ({@link #updateRedstone}), par sa case qui porte la block
	 * entity (moitié basse ; une moitié haute orpheline n'en a pas : sans effet). Les changements venus d'une autre porte
	 * (bascule d'un groupe) sont ignorés, comme vanilla.
	 */
	@Override
	protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block neighborBlock, @Nullable Orientation orientation,
		boolean movedByPiston) {
		super.neighborChanged(state, level, pos, neighborBlock, orientation, movedByPiston);
		if (level instanceof ServerLevel serverLevel && !(neighborBlock instanceof SlidingDoorBlock)) {
			updateRedstone(serverLevel, MultiCellBlock.owner(pos, state, level::getBlockState));
		}
	}

	/**
	 * Signal de redstone de la porte dont la block entity est en {@code main} (monde, P7_DESIGN §9.6). Sans le réglage « Réagit à
	 * la redstone » de sa block entity (désactivé par défaut), la redstone n'a aucun effet ({@link #POWERED} reste faux). Avec :
	 * signal reçu par l'une ou l'autre moitié, retenu dans {@link #POWERED} des deux ; à chaque front, la cible de tout le groupe
	 * suit le signal, même si la porte n'est pas fonctionnelle (elle n'avance pas tant qu'elle ne l'est pas). Une fermeture due à
	 * la perte du signal est notée sur les block entities du groupe : inversée par une obstruction, elle reprend quand le passage
	 * se libère.
	 */
	public void updateRedstone(ServerLevel level, BlockPos main) {
		BlockState state = level.getBlockState(main);
		if (state.getBlock() != this || !(level.getBlockEntity(main) instanceof SlidingDoorBlockEntity door)) {
			return;
		}
		List<BlockPos> cells = new ArrayList<>(2);
		cells.add(main);
		cells.addAll(MultiCellBlock.linkedSecondaries(main, state, level::getBlockState));
		boolean enabled = door.reactsToRedstone();
		boolean signal = false;
		for (BlockPos cell : cells) {
			if (enabled && level.hasNeighborSignal(cell)) {
				signal = true;
				break;
			}
		}
		boolean changed = false;
		for (BlockPos cell : cells) {
			BlockState current = level.getBlockState(cell);
			if (current.getBlock() == this && current.getValue(POWERED) != signal) {
				level.setBlock(cell, current.setValue(POWERED, signal), Block.UPDATE_CLIENTS);
				changed = true;
			}
		}
		if (!enabled || !changed) {
			return;
		}
		// Contexte de grille seulement sur un front d'une porte réglée : le demander vide la file des grilles statiques, à ne pas
		// faire à chaque mise à jour de voisinage (pose de blocs en cours).
		GridContext context = StaticGridManager.get(level).contextAt(main);
		List<BlockPos> group = DoorGroups.collect(context, main);
		DoorGroups.setTarget(context, group, signal, null, true);
		for (BlockPos cell : group) {
			if (context.getBlockEntity(cell) instanceof SlidingDoorBlockEntity member) {
				member.setRedstoneClose(!signal);
			}
		}
	}

	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return shape(state);
	}

	@Override
	protected boolean isPathfindable(BlockState state, PathComputationType type) {
		return state.getValue(PHASE) == OPEN_PHASE;
	}

	/** Paroi fermée, traversable dès qu'elle s'entrouvre. */
	@Override
	public int airtightFaces(BlockState state) {
		return state.getValue(PHASE) == 0 ? ALL_FACES : 0;
	}

	/** Moitié haute d'une porte de 2 blocs : aucune block entity (la porte n'en a qu'une, celle de sa moitié basse). */
	@Override
	protected boolean hasBlockEntity(BlockState state) {
		return half(state) != DoorHalf.UPPER;
	}

	@Override
	public @Nullable BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return half(state) == DoorHalf.UPPER ? null : new SlidingDoorBlockEntity(pos, state);
	}

	/**
	 * Clic : la cible de tout le groupe bascule (objet tenu compris, sauf outils de construction) ; bloc sous son seuil : message
	 * P4. Un clic sur la moitié haute d'une porte de 2 blocs vaut un clic sur sa moitié basse (block entity, construction, droits).
	 */
	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		BlockPos main = MultiCellBlock.owner(context, gridPos);
		if (!main.equals(gridPos)) {
			gridPos = main;
			state = context.getBlockState(main);
		}
		if (openConfigOnSneak(context, gridPos, player)) {
			return InteractionResult.SUCCESS;
		}
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		// Ouvrir la porte d'un autre : propriétaire, équipe, opérateurs (docs/OWNERSHIP.md ; comme dans SE). Les blocs
		// automatiques (capteur, minuterie) gardent leurs propres droits.
		if (player instanceof ServerPlayer serverPlayer && !LogicPermissions.checkConfigure(serverPlayer, context, gridPos)) {
			return InteractionResult.SUCCESS;
		}
		DoorGroups.setTarget(context, DoorGroups.collect(context, gridPos), !state.getValue(OPEN), player);
		return InteractionResult.SUCCESS;
	}
}
