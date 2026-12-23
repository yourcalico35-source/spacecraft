package com.spacecraft.content.block.logistics;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.ship.interact.ShipPlaceContext;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Tube convoyeur : relie les inventaires d'une grille. Les six propriétés booléennes ne servent qu'au rendu et à la forme ;
 * la connexité logique est recalculée par la grille à partir des blocs eux-mêmes. Un bras est affiché vers une face si et
 * seulement si le réseau y voit une liaison ({@link ConveyorConnectable#linked}, la règle des constructeurs de réseaux) :
 * un tube incomplet (P4) ne relie rien et n'a donc aucun bras jusqu'à ce qu'il soit soudé à 100 %, et un voisin dont le port
 * ne regarde pas le tube n'en reçoit pas.
 *
 * <p>Les bras sont tenus à jour sur tous les chemins d'écriture : pose ({@link #getStateForPlacement}), voisin changé dans le
 * monde ({@link #updateShape}), état écrit sans passer par la pose (palier de soudure, case d'un plan, commande :
 * {@link #onPlace}), à bord d'un vaisseau ({@code ShipEntity#setBlockState} et les poses en masse, qui recalculent le tube
 * et ses voisins dans le stockage du vaisseau), rotations et miroirs, relecture d'un vaisseau sauvegardé
 * ({@link #reconnectAll}).
 */
public class ConveyorTubeBlock extends SEBlock implements ConveyorConnectable {
	public static final MapCodec<ConveyorTubeBlock> CODEC = simpleCodec(ConveyorTubeBlock::new);
	public static final Map<Direction, BooleanProperty> PROPERTY_BY_DIRECTION = PipeBlock.PROPERTY_BY_DIRECTION;
	/** Diamètre du tube en seizièmes de bloc. */
	private static final double DIAMETER = 6.0;

	private final Function<BlockState, VoxelShape> shapes;

	public ConveyorTubeBlock(Properties properties) {
		super(properties);
		BlockState state = stateDefinition.any();
		for (BooleanProperty property : PROPERTY_BY_DIRECTION.values()) {
			state = state.setValue(property, false);
		}
		registerDefaultState(state);
		this.shapes = makeShapes();
	}

	private Function<BlockState, VoxelShape> makeShapes() {
		VoxelShape core = Block.cube(DIAMETER);
		Map<Direction, VoxelShape> arms = Shapes.rotateAll(Block.boxZ(DIAMETER, 0.0, 8.0));
		return getShapeForEachState(state -> {
			VoxelShape shape = core;
			for (Map.Entry<Direction, BooleanProperty> entry : PROPERTY_BY_DIRECTION.entrySet()) {
				if (state.getValue(entry.getValue())) {
					shape = Shapes.or(shape, arms.get(entry.getKey()));
				}
			}
			return shape;
		}, BuildStage.PROPERTY);
	}

	// --- Règle des bras ------------------------------------------------------------------------------

	/**
	 * Recalcule les six bras à partir des voisins fournis ({@link ConveyorConnectable#linked}) : utilisable dans le monde comme
	 * à bord d'un vaisseau (le lecteur lit alors le stockage du vaisseau). Un voisin inconnu ({@code null} : chunk non chargé)
	 * laisse le bras de cette face tel quel.
	 */
	public static BlockState withConnections(BlockState state, Function<Direction, @Nullable BlockState> neighbours) {
		for (Map.Entry<Direction, BooleanProperty> entry : PROPERTY_BY_DIRECTION.entrySet()) {
			Direction side = entry.getKey();
			BlockState neighbour = neighbours.apply(side);
			if (neighbour != null) {
				state = state.setValue(entry.getValue(), ConveyorConnectable.linked(state, side, neighbour));
			}
		}
		return state;
	}

	/** {@code state} aux bras recalculés d'après les voisins de {@code pos} lus par {@code blocks} si c'est un tube ; sinon tel quel. */
	public static BlockState connected(BlockState state, Function<BlockPos, BlockState> blocks, BlockPos pos) {
		return state.getBlock() instanceof ConveyorTubeBlock ? withConnections(state, side -> blocks.apply(pos.relative(side))) : state;
	}

	/**
	 * Vrai si {@code previous} et {@code state} sont le même tube à ses bras près : rien ne change pour le réseau (les accès
	 * d'un tube ne dépendent que de son palier) ni pour ses voisins.
	 */
	public static boolean isArmsOnlyChange(BlockState previous, BlockState state) {
		if (!(state.getBlock() instanceof ConveyorTubeBlock) || previous.getBlock() != state.getBlock()) {
			return false;
		}
		BlockState withNewArms = previous;
		for (BooleanProperty property : PROPERTY_BY_DIRECTION.values()) {
			withNewArms = withNewArms.setValue(property, state.getValue(property));
		}
		return withNewArms == state;
	}

	/**
	 * Recalcule les bras de tous les tubes d'un stockage (vaisseau relu ou créé, plan) et renvoie le nombre de tubes corrigés.
	 * Écriture brute dans le stockage : même bloc, même masse, NBT et construction conservés ; sans effet sur le reste.
	 */
	public static int reconnectAll(ShipBlockStorage storage) {
		List<BlockPos> tubes = new ArrayList<>();
		storage.forEachBlock((x, y, z, state) -> {
			if (state.getBlock() instanceof ConveyorTubeBlock) {
				tubes.add(new BlockPos(x, y, z));
			}
		});
		int fixed = 0;
		for (BlockPos pos : tubes) {
			BlockState state = storage.getBlockState(pos);
			BlockState connected = connected(state, storage::getBlockState, pos);
			if (connected != state) {
				storage.setBlockState(pos, connected);
				fixed++;
			}
		}
		return fixed;
	}

	// --- Bloc ----------------------------------------------------------------------------------------

	/** Sans block entity, la fonctionnalité se lit dans l'état : seul un tube complet (ou endommagé sans perte) transporte. */
	@Override
	public boolean connectsConveyor(BlockState state, Direction side) {
		return BuildStage.isOperational(state);
	}

	@Override
	protected MapCodec<ConveyorTubeBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(PROPERTY_BY_DIRECTION.values().toArray(BooleanProperty[]::new));
	}

	/**
	 * Rotation autour de la verticale (structures vanilla) : les bras horizontaux tournent avec le bloc. Les 24 rotations
	 * axiales des vaisseaux et des plans passent par {@code ShipDisassembler#rotate}, qui fait tourner les six bras.
	 */
	@Override
	protected BlockState rotate(BlockState state, Rotation rotation) {
		BlockState result = super.rotate(state, rotation);
		for (Direction side : Direction.Plane.HORIZONTAL) {
			result = result.setValue(PROPERTY_BY_DIRECTION.get(rotation.rotate(side)), state.getValue(PROPERTY_BY_DIRECTION.get(side)));
		}
		return result;
	}

	/** Miroir (structures vanilla) : les bras horizontaux passent à la face reflétée, les bras verticaux restent. */
	@Override
	protected BlockState mirror(BlockState state, Mirror mirror) {
		BlockState result = super.mirror(state, mirror);
		for (Direction side : Direction.Plane.HORIZONTAL) {
			result = result.setValue(PROPERTY_BY_DIRECTION.get(mirror.mirror(side)), state.getValue(PROPERTY_BY_DIRECTION.get(side)));
		}
		return result;
	}

	/** Bras d'après les voisins : ceux du vaisseau pour une pose à bord, ceux du monde sinon. */
	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		BlockGetter level = context instanceof ShipPlaceContext shipContext ? shipContext.blocks() : context.getLevel();
		return connected(defaultBlockState(), level::getBlockState, context.getClickedPos());
	}

	@Override
	protected BlockState updateShape(BlockState state, LevelReader level, ScheduledTickAccess ticks, BlockPos pos,
		Direction directionToNeighbour, BlockPos neighbourPos, BlockState neighbourState, RandomSource random) {
		return state.setValue(PROPERTY_BY_DIRECTION.get(directionToNeighbour), ConveyorConnectable.linked(state, directionToNeighbour, neighbourState));
	}

	/**
	 * Monde, serveur : tout état écrit sans passer par la pose (palier changé par la soudure ou le meulage, case posée depuis
	 * un plan avec les bras du plan, commande) est ramené aux bras de ses voisins. L'écriture corrective se fait avec
	 * {@code UPDATE_ALL} : elle reprend les mises à jour de voisinage que l'écriture d'origine, devenue intermédiaire, ne fera
	 * plus ({@code Level#setBlock} les saute quand l'état a changé entre-temps). Les voisins non chargés sont ignorés.
	 */
	@Override
	protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
		super.onPlace(state, level, pos, oldState, movedByPiston);
		BlockState connected = withConnections(state, side -> {
			BlockPos neighbour = pos.relative(side);
			return level.isLoaded(neighbour) ? level.getBlockState(neighbour) : null;
		});
		if (connected != state) {
			level.setBlock(pos, connected, Block.UPDATE_ALL);
		}
	}

	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return shapes.apply(state);
	}

	@Override
	protected boolean propagatesSkylightDown(BlockState state) {
		return true;
	}
}
