package com.spacecraft.content.block.door;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.OrientedBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.door.HangarShutterBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.BlockHitResult;
import org.jspecify.annotations.Nullable;

/**
 * Porte de hangar à caisson (HANGAR_SHUTTER_DESIGN) : le bloc posé est le <b>caisson</b>, un cube plein (linteau) qui, en se
 * fermant, déroule un <b>rideau</b> ({@link HangarShutterCurtainBlock}) sur une longueur réglable (défaut
 * {@value #DEFAULT_LENGTH}, de 1 à {@value #MAX_LENGTH} blocs), et le rentre en s'ouvrant. Une porte « sur 4 blocs » ferme une
 * ouverture de 4 blocs et occupe 5 cases avec son caisson.
 *
 * <ul>
 *   <li>{@link #ORIENTATION} : l'une des 12 orientations ({@link ShutterOrientation} : sortie du rideau et axe de la normale du
 *       panneau), à la pose selon la face cliquée et le regard, ou imposée par l'outil de construction (24 orientations ramenées à
 *       12, {@link OrientedBlock}).</li>
 *   <li>{@link #OPEN} : cible, <b>vraie à la pose</b> (rideau rentré : la pose ne touche à aucune case de la course).
 *       L'avancement n'est pas dans l'état : il se lit dans le rideau (« les blocs font foi »), la block entity le fait tendre
 *       vers la cible un quart de case à la fois.</li>
 *   <li>{@link #POWERED} (monde) : signal de redstone reçu par le caisson, seulement si le réglage « Réagit à la redstone » est
 *       actif (désactivé par défaut) ; à chaque front, la cible du groupe suit le signal.</li>
 *   <li>Une seule entrée de construction, celle du caisson : le rideau est fait de cases rattachées ({@link MultiCellBlock}),
 *       qui lui ramènent toute opération (soudure, meulage, dégâts, clic) et disparaissent avec lui.</li>
 *   <li>Des caissons voisins de même orientation le long de l'axe de largeur forment une porte large
 *       ({@link HangarShutterGroups}) : un clic les ferme et les ouvre ensemble, chacun à sa longueur.</li>
 * </ul>
 */
public class HangarShutterBlock extends SEEntityBlock implements MultiCellBlock, OrientedBlock {
	public static final MapCodec<HangarShutterBlock> CODEC = simpleCodec(HangarShutterBlock::new);
	/** Orientation de la porte (sortie du rideau, axe de la normale) ; le rideau porte la même propriété. */
	public static final EnumProperty<ShutterOrientation> ORIENTATION = EnumProperty.create("orientation", ShutterOrientation.class);
	public static final BooleanProperty OPEN = BlockStateProperties.OPEN;
	public static final BooleanProperty POWERED = BlockStateProperties.POWERED;
	/** Longueur maximale du rideau (blocs), sous la portée des groupes ({@code DoorGroups.MAX_REACH}). */
	public static final int MAX_LENGTH = 12;
	/** Longueur par défaut du rideau (blocs). */
	public static final int DEFAULT_LENGTH = 4;

	public HangarShutterBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(ORIENTATION, ShutterOrientation.DOWN_Z).setValue(OPEN, true).setValue(POWERED, false));
	}

	@Override
	protected MapCodec<? extends HangarShutterBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(ORIENTATION, OPEN, POWERED);
	}

	public static ShutterOrientation orientation(BlockState state) {
		return state.getValue(ORIENTATION);
	}

	/** Deux caissons sont-ils de la même porte possible (même bloc, même orientation) ? */
	public static boolean sameDoor(BlockState state, BlockState other) {
		return other.getBlock() == state.getBlock() && other.getValue(ORIENTATION) == state.getValue(ORIENTATION);
	}

	// --- Cases (MultiCellBlock) ----------------------------------------------------------------------

	@Override
	public BlockPos mainCell(BlockState state, BlockPos pos) {
		return pos;
	}

	/** Aucune case fixe : le caisson se pose seul, sans toucher à la course. */
	@Override
	public List<Cell> secondaryCells(BlockState mainState, BlockPos mainPos) {
		return List.of();
	}

	@Override
	public int cellCount(BlockState state) {
		return 1;
	}

	/**
	 * Cases du rideau déroulé : de {@code k = 1} à {@value #MAX_LENGTH} sur la sortie, tant que la case est un rideau de même
	 * orientation et d'indice {@code k} ; le parcours s'arrête après une case qui n'est pas entièrement déroulée (la case
	 * suivante n'est posée qu'après).
	 */
	@Override
	public List<BlockPos> attachedCells(BlockState mainState, BlockPos mainPos, Function<BlockPos, BlockState> blocks) {
		ShutterOrientation orientation = orientation(mainState);
		List<BlockPos> cells = null;
		for (int k = 1; k <= MAX_LENGTH; k++) {
			BlockPos cell = mainPos.relative(orientation.exit(), k);
			BlockState state = blocks.apply(cell);
			if (!HangarShutterCurtainBlock.isCurtainOf(state, orientation, k)) {
				break;
			}
			if (cells == null) {
				cells = new ArrayList<>(MAX_LENGTH);
			}
			cells.add(cell);
			if (state.getValue(HangarShutterCurtainBlock.EXTENT) < HangarShutterCurtainBlock.FULL) {
				break;
			}
		}
		return cells == null ? List.of() : cells;
	}

	/**
	 * Avancement du rideau, en quarts de case (0 : rentré ; {@code 4·L} : déroulé sur {@code L} cases), lu dans les blocs : chaque
	 * case entièrement déroulée compte 4, la dernière son {@code extent}.
	 */
	public static int progress(BlockState mainState, BlockPos mainPos, Function<BlockPos, BlockState> blocks) {
		ShutterOrientation orientation = orientation(mainState);
		int progress = 0;
		for (int k = 1; k <= MAX_LENGTH; k++) {
			BlockState state = blocks.apply(mainPos.relative(orientation.exit(), k));
			if (!HangarShutterCurtainBlock.isCurtainOf(state, orientation, k)) {
				break;
			}
			int extent = state.getValue(HangarShutterCurtainBlock.EXTENT);
			progress += extent;
			if (extent < HangarShutterCurtainBlock.FULL) {
				break;
			}
		}
		return progress;
	}

	// --- Orientation (OrientedBlock) -----------------------------------------------------------------

	@Override
	public ShapeOrientation orientationOf(BlockState state) {
		return orientation(state).toShape();
	}

	@Override
	public ShapeOrientation canonicalOrientation(ShapeOrientation orientation) {
		return ShutterOrientation.of(orientation).toShape();
	}

	@Override
	public BlockState oriented(BlockState state, ShapeOrientation orientation) {
		return state.setValue(ORIENTATION, ShutterOrientation.of(orientation));
	}

	@Override
	public BlockState rotated(BlockState state, AxisRotation rotation) {
		return state.setValue(ORIENTATION, orientation(state).rotated(rotation));
	}

	@Override
	protected BlockState rotate(BlockState state, Rotation rotation) {
		return state.setValue(ORIENTATION, orientation(state).rotated(rotation));
	}

	@Override
	protected BlockState mirror(BlockState state, Mirror mirror) {
		return state.setValue(ORIENTATION, orientation(state).mirrored(mirror));
	}

	/**
	 * Pose automatique : le rideau sort par la face cliquée (caisson au plafond : vers le bas ; au sol : vers le haut ; contre un
	 * mur : à l'horizontale) ; le panneau fait face au joueur (normale selon la première direction du regard d'un autre axe que la
	 * sortie). {@code ShipPlaceContext} donne la face et le regard dans le repère local : la règle vaut à bord. Posée ouverte.
	 */
	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return defaultBlockState().setValue(ORIENTATION, placementOrientation(context.getClickedFace(), context.getNearestLookingDirections()));
	}

	/** Orientation de la pose automatique, d'après la face cliquée et les directions du regard (de la plus proche). */
	public static ShutterOrientation placementOrientation(Direction clickedFace, Direction[] looking) {
		Direction.Axis normal = null;
		for (Direction direction : looking) {
			if (direction.getAxis() != clickedFace.getAxis()) {
				normal = direction.getAxis();
				break;
			}
		}
		if (normal == null) {
			normal = clickedFace.getAxis() == Direction.Axis.Z ? Direction.Axis.X : Direction.Axis.Z;
		}
		return ShutterOrientation.of(clickedFace, normal);
	}

	// --- Comportement --------------------------------------------------------------------------------

	@Override
	protected boolean isPathfindable(BlockState state, PathComputationType type) {
		return false;
	}

	@Override
	public @Nullable BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new HangarShutterBlockEntity(pos, state);
	}

	/**
	 * Redstone (monde) : un voisin a changé, le caisson relit son signal ({@link #updateRedstone}). Les changements venus des blocs
	 * de la porte (caissons voisins, rideau) sont ignorés, comme vanilla.
	 */
	@Override
	protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block neighborBlock, @Nullable Orientation orientation,
		boolean movedByPiston) {
		super.neighborChanged(state, level, pos, neighborBlock, orientation, movedByPiston);
		if (level instanceof ServerLevel serverLevel && !(neighborBlock instanceof HangarShutterBlock)
			&& !(neighborBlock instanceof HangarShutterCurtainBlock)) {
			updateRedstone(serverLevel, pos);
		}
	}

	/**
	 * Signal de redstone du caisson en {@code pos} (monde ; HANGAR_SHUTTER_DESIGN, décision 8). Sans le réglage « Réagit à la
	 * redstone » de sa block entity (désactivé par défaut), aucun effet ({@link #POWERED} reste faux). Avec : signal lu sur le
	 * caisson seulement ; à chaque front, la cible de tout le groupe suit le signal (ouverte sous tension, fermée sans). Une
	 * fermeture refusée (course occupée) ou plus tard inversée reste demandée et reprend quand la course se libère.
	 */
	public void updateRedstone(ServerLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		if (state.getBlock() != this || !(level.getBlockEntity(pos) instanceof HangarShutterBlockEntity shutter)) {
			return;
		}
		boolean enabled = shutter.reactsToRedstone();
		boolean signal = enabled && level.hasNeighborSignal(pos);
		if (state.getValue(POWERED) == signal) {
			return;
		}
		level.setBlock(pos, state.setValue(POWERED, signal), Block.UPDATE_CLIENTS);
		if (!enabled) {
			return;
		}
		// Contexte de grille seulement sur un front d'un caisson réglé (le demander vide la file des grilles statiques).
		GridContext context = StaticGridManager.get(level).contextAt(pos);
		List<BlockPos> group = HangarShutterGroups.collect(context, pos);
		if (signal || HangarShutterGroups.firstObstacle(context, group) == null) {
			HangarShutterGroups.setTarget(context, group, signal, null, true);
		}
		// La fermeture demandée (gardée si la course est occupée ou si elle s'inverse) n'est surveillée que par ce caisson : un
		// seul contrôle de la course du groupe, pas un par membre.
		for (BlockPos member : group) {
			if (context.getBlockEntity(member) instanceof HangarShutterBlockEntity memberEntity) {
				memberEntity.setRedstoneClose(!signal && member.equals(pos));
			}
		}
	}

	/**
	 * Clic sur le caisson (le rideau y renvoie) : accroupi, écran de configuration (longueur, redstone) ; sinon, porte hors service :
	 * message P4 ; droit de commander la porte ({@link LogicPermissions#checkConfigure}) ; puis bascule de tout le groupe. Une
	 * fermeture est d'abord vérifiée sur toute la course restante de chaque membre : un bloc dans la course la refuse (le groupe ne
	 * bouge pas, message avec la distance au caisson).
	 */
	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		if (openConfigOnSneak(context, gridPos, player)) {
			return InteractionResult.SUCCESS;
		}
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		if (player instanceof ServerPlayer serverPlayer && !LogicPermissions.checkConfigure(serverPlayer, context, gridPos)) {
			return InteractionResult.SUCCESS;
		}
		command(context, gridPos, !state.getValue(OPEN), player);
		return InteractionResult.SUCCESS;
	}

	/**
	 * Commande d'un joueur, d'un bloc logique ou du terminal : ouvre ou ferme tout le groupe du caisson {@code gridPos}. Une
	 * fermeture dont la course est occupée est refusée (message au joueur s'il y en a un). Vrai si la cible est appliquée.
	 */
	public static boolean command(GridContext context, BlockPos gridPos, boolean open, @Nullable Player player) {
		List<BlockPos> group = HangarShutterGroups.collect(context, gridPos);
		if (group.isEmpty()) {
			return false;
		}
		if (!open) {
			HangarShutterGroups.Obstacle obstacle = HangarShutterGroups.firstObstacle(context, group);
			if (obstacle != null) {
				if (player != null) {
					player.sendOverlayMessage(Component.translatable("message.spacecraft.hangar_shutter.blocked", obstacle.distance()));
				}
				return false;
			}
		}
		HangarShutterGroups.setTarget(context, group, open, player, false);
		return true;
	}
}
