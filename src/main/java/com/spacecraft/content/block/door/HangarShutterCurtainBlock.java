package com.spacecraft.content.block.door;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.OrientedBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.pressure.AirtightBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.math.AxisRotation;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Case du rideau d'une porte de hangar à caisson (HANGAR_SHUTTER_DESIGN, décision 1) : un vrai bloc, posé et retiré case par
 * case par la block entity du caisson ({@link HangarShutterBlock}), sans objet ni table de butin. Les blocs font foi :
 * l'avancement du rideau se lit dans ses cases.
 *
 * <ul>
 *   <li>{@link #INDEX} : distance au caisson (1 à 12), case en {@code caisson + index·sortie} ; {@link #EXTENT} : partie
 *       déroulée de la case, en quarts (1 à 4), depuis le côté du caisson.</li>
 *   <li>Collision : le panneau entier dès que la case existe, <b>même instance</b> pour les quatre {@code extent}
 *       ({@link ShutterShapes#collision}) ; contour et modèle suivent le quart.</li>
 *   <li>Case rattachée ({@link MultiCellBlock}) : toute opération de construction, de dégâts ou de clic s'applique au caisson ;
 *       le palier est recopié du caisson ; elle disparaît avec lui (monde : en cascade par {@link #updateShape} ; à bord : par le
 *       service de construction et la casse).</li>
 *   <li>Étanche seulement entièrement déroulée ({@code extent} 4) et opérationnelle (la règle du palier passe avant).</li>
 *   <li>Incassable à la main en survie ; en créatif, casser une case retire la porte entière.</li>
 * </ul>
 */
public class HangarShutterCurtainBlock extends SEBlock implements MultiCellBlock, OrientedBlock, AirtightBlock {
	public static final MapCodec<HangarShutterCurtainBlock> CODEC = simpleCodec(HangarShutterCurtainBlock::new);
	public static final EnumProperty<ShutterOrientation> ORIENTATION = HangarShutterBlock.ORIENTATION;
	public static final IntegerProperty INDEX = IntegerProperty.create("index", 1, HangarShutterBlock.MAX_LENGTH);
	/** Case entièrement déroulée. */
	public static final int FULL = ShutterShapes.QUARTERS;
	public static final IntegerProperty EXTENT = IntegerProperty.create("extent", 1, FULL);

	public HangarShutterCurtainBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(ORIENTATION, ShutterOrientation.DOWN_Z).setValue(INDEX, 1).setValue(EXTENT, FULL));
	}

	@Override
	protected MapCodec<? extends HangarShutterCurtainBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(ORIENTATION, INDEX, EXTENT);
	}

	/** Case de rideau d'orientation {@code orientation}, d'indice {@code index}, d'avancement {@code extent}, au palier {@code stage}. */
	public static BlockState curtain(ShutterOrientation orientation, int index, int extent, BuildStage stage) {
		return ModBlocks.HANGAR_SHUTTER_CURTAIN.defaultBlockState().setValue(ORIENTATION, orientation).setValue(INDEX, index)
			.setValue(EXTENT, extent).setValue(BuildStage.PROPERTY, stage);
	}

	/** L'état est-il une case de rideau d'orientation {@code orientation} et d'indice {@code index} ? */
	public static boolean isCurtainOf(BlockState state, ShutterOrientation orientation, int index) {
		return state.getBlock() instanceof HangarShutterCurtainBlock && state.getValue(ORIENTATION) == orientation && state.getValue(INDEX) == index;
	}

	public static ShutterOrientation orientation(BlockState state) {
		return state.getValue(ORIENTATION);
	}

	// --- Cases (MultiCellBlock) ----------------------------------------------------------------------

	/** Caisson attendu : {@code index} cases en arrière sur la sortie. */
	@Override
	public BlockPos mainCell(BlockState state, BlockPos pos) {
		return pos.relative(orientation(state).exit().getOpposite(), state.getValue(INDEX));
	}

	@Override
	public List<Cell> secondaryCells(BlockState mainState, BlockPos mainPos) {
		return List.of();
	}

	@Override
	public int cellCount(BlockState state) {
		return 1;
	}

	@Override
	public boolean isAttachedCell(BlockState state) {
		return true;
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

	// --- Formes et étanchéité ------------------------------------------------------------------------

	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return ShutterShapes.outline(orientation(state), state.getValue(EXTENT));
	}

	@Override
	protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return ShutterShapes.collision(orientation(state));
	}

	@Override
	protected boolean isPathfindable(BlockState state, PathComputationType type) {
		return false;
	}

	/** Paroi entièrement déroulée ; un rideau partiel fuit. */
	@Override
	public int airtightFaces(BlockState state) {
		return state.getValue(EXTENT) == FULL ? ALL_FACES : 0;
	}

	// --- Monde : rattachement, casse ----------------------------------------------------------------

	/** Jamais posé par un objet (il n'en a pas) : seule la block entity du caisson le pose. */
	@Override
	public @Nullable BlockState getStateForPlacement(BlockPlaceContext context) {
		return null;
	}

	/**
	 * La case précédente (vers le caisson) doit être le caisson de même orientation (case d'indice 1) ou la case de rideau
	 * d'indice {@code index − 1}, de même orientation et entièrement déroulée.
	 */
	@Override
	protected boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
		ShutterOrientation orientation = orientation(state);
		int index = state.getValue(INDEX);
		BlockState previous = level.getBlockState(pos.relative(orientation.exit().getOpposite()));
		if (index == 1) {
			return previous.getBlock() instanceof HangarShutterBlock && HangarShutterBlock.orientation(previous) == orientation;
		}
		return isCurtainOf(previous, orientation, index - 1) && previous.getValue(EXTENT) == FULL;
	}

	/**
	 * Monde : la case disparaît si la case précédente ne la porte plus (caisson meulé, détruit, cassé, case précédente retirée) ;
	 * le retrait se propage ainsi jusqu'au bout du rideau.
	 */
	@Override
	protected BlockState updateShape(BlockState state, LevelReader level, ScheduledTickAccess ticks, BlockPos pos, Direction directionToNeighbour,
		BlockPos neighbourPos, BlockState neighbourState, RandomSource random) {
		if (directionToNeighbour == orientation(state).exit().getOpposite() && !state.canSurvive(level, pos)) {
			return Blocks.AIR.defaultBlockState();
		}
		return super.updateShape(state, level, ticks, pos, directionToNeighbour, neighbourPos, neighbourState, random);
	}

	/**
	 * Créatif (monde) : casser une case du rideau retire la porte entière, comme la tête d'un piston vanilla (le caisson est
	 * détruit sans butin, le reste du rideau suit en cascade).
	 */
	@Override
	public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
		if (!level.isClientSide() && player.preventsBlockDrops()) {
			BlockPos main = MultiCellBlock.linkedMain(pos, state, level::getBlockState);
			if (main != null) {
				level.destroyBlock(main, false);
			}
		}
		return super.playerWillDestroy(level, pos, state, player);
	}

	/** Bloc choisi (clic molette) : la porte de hangar. */
	@Override
	protected ItemStack getCloneItemStack(LevelReader level, BlockPos pos, BlockState state, boolean includeData) {
		return new ItemStack(ModBlocks.HANGAR_SHUTTER);
	}

	/** Caisson correspondant au rideau (pipette de l'outil de construction) : même orientation, palier par défaut. */
	public static BlockState caissonFor(BlockState curtain) {
		return ModBlocks.HANGAR_SHUTTER.defaultBlockState().setValue(HangarShutterBlock.ORIENTATION, orientation(curtain));
	}

	@Override
	public boolean isInteractive(BlockState state) {
		return true;
	}

	/** Clic sur le rideau : vaut un clic sur son caisson (construction, droits, commande, configuration). */
	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		BlockPos main = MultiCellBlock.owner(context, gridPos);
		if (main.equals(gridPos)) {
			return InteractionResult.PASS;
		}
		BlockState mainState = context.getBlockState(main);
		return mainState.getBlock() instanceof HangarShutterBlock caisson
			? caisson.useInGrid(context, mainState, main, player, hitResult) : InteractionResult.PASS;
	}
}
