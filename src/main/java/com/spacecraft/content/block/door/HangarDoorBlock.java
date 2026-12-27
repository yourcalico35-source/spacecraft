package com.spacecraft.content.block.door;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.grid.GridContext;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.registry.SESound;
import java.util.EnumMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Ancienne porte de hangar étanche (P7_DESIGN §9.5, étape 11 ; gardée pour les mondes existants, elle ne se pose plus :
 * HANGAR_SHUTTER_DESIGN, décision 7, la porte de hangar à caisson {@link HangarShutterBlock} la remplace) : même logique que la porte coulissante (groupe de blocs de même axe,
 * phases pilotées par la block entity commune, étanche seulement fermée, ne se referme pas sur un joueur ni sur un vaisseau),
 * mais le panneau est un <b>rideau qui remonte</b> : hauteur 16, 11, 6 puis 0 seizièmes, une phase toutes les
 * {@link PressureSettings#hangarDoorPhaseTicks} ticks. Une grille de portes de hangar forme une seule porte (jusqu'à
 * {@link PressureSettings#doorGroupMax} blocs), qu'un clic ouvre en entier.
 *
 * <ul>
 *   <li><b>Caisson</b> ({@link #HOUSING}) : la rangée du bout du rideau (aucune porte du groupe au-dessus) porte un caisson
 *       de 6/16 où le rideau s'enroule. Ouverte, la porte n'a plus aucune collision sauf ce caisson : un vaisseau passe sous
 *       une porte de N rangées par une ouverture de N − 1 blocs et 10/16. Le caisson reste visé et cliquable pour refermer.
 *       Il est recalculé à la pose et quand un voisin change (monde), à chaque bascule du groupe, et par la block entity
 *       toutes les secondes (à bord, où les voisins ne sont pas prévenus).</li>
 *   <li><b>Sens</b> : le rideau remonte vers le haut du modèle tourné ({@link #rise}) : vers le haut pour un panneau vertical ;
 *       une porte posée à plat (trappe de hangar) s'enroule vers le nord (face vers le bas) ou le sud (face vers le haut).</li>
 * </ul>
 */
public class HangarDoorBlock extends SlidingDoorBlock {
	public static final MapCodec<HangarDoorBlock> CODEC = simpleCodec(HangarDoorBlock::new);
	/** Rangée du bout du rideau : caisson. */
	public static final BooleanProperty HOUSING = BooleanProperty.create("housing");
	/** Hauteur du rideau (seizièmes) selon la phase. */
	private static final int[] CURTAIN = {16, 11, 6, 0};
	/** Bas du caisson (seizièmes, repère du modèle). */
	public static final int HOUSING_BOTTOM = 10;
	private static final Map<Direction, VoxelShape[]> CURTAIN_SHAPES = new EnumMap<>(Direction.class);
	private static final Map<Direction, VoxelShape[]> HOUSING_SHAPES = new EnumMap<>(Direction.class);

	static {
		for (Direction facing : Direction.values()) {
			VoxelShape[] curtain = new VoxelShape[OPEN_PHASE + 1];
			VoxelShape[] housing = new VoxelShape[OPEN_PHASE + 1];
			VoxelShape box = modelBox(facing, 0, HOUSING_BOTTOM, 4, 16, 16, 12);
			for (int phase = 0; phase <= OPEN_PHASE; phase++) {
				int height = CURTAIN[phase];
				curtain[phase] = height == 0 ? Shapes.empty() : modelBox(facing, 0, 16 - height, 6, 16, 16, 10);
				int bottom = 16 - height;
				housing[phase] = bottom < HOUSING_BOTTOM ? Shapes.or(box, modelBox(facing, 0, bottom, 6, 16, HOUSING_BOTTOM, 10)) : box;
			}
			CURTAIN_SHAPES.put(facing, curtain);
			HOUSING_SHAPES.put(facing, housing);
		}
	}

	public HangarDoorBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected MapCodec<HangarDoorBlock> codec() {
		return CODEC;
	}

	/** Grille de blocs, sans moitiés : chaque bloc est une case du rideau (pas de porte de 2 blocs). */
	@Override
	protected boolean hasHalves() {
		return false;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(HOUSING);
	}

	@Override
	protected BlockState defaultDoorState() {
		return super.defaultDoorState().setValue(HOUSING, false);
	}

	/**
	 * Boîte donnée dans le repère du modèle (face avant au nord, rideau qui remonte vers +y), tournée comme le fait l'état de
	 * bloc pour {@code facing} (rotations {@code y} pour les faces horizontales, {@code x} pour le haut et le bas).
	 */
	static VoxelShape modelBox(Direction facing, double x0, double y0, double z0, double x1, double y1, double z1) {
		double[] a = toBlock(facing, x0, y0, z0);
		double[] b = toBlock(facing, x1, y1, z1);
		return Block.box(Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.min(a[2], b[2]),
			Math.max(a[0], b[0]), Math.max(a[1], b[1]), Math.max(a[2], b[2]));
	}

	private static double[] toBlock(Direction facing, double x, double y, double z) {
		return switch (facing) {
			case NORTH -> new double[]{x, y, z};
			case SOUTH -> new double[]{16 - x, y, 16 - z};
			case EAST -> new double[]{16 - z, y, x};
			case WEST -> new double[]{z, y, 16 - x};
			case DOWN -> new double[]{x, z, 16 - y};
			case UP -> new double[]{x, 16 - z, y};
		};
	}

	/** Direction vers laquelle le rideau remonte, pour une porte tournée vers {@code facing} (haut du modèle tourné). */
	public static Direction rise(Direction facing) {
		return switch (facing) {
			case DOWN -> Direction.NORTH;
			case UP -> Direction.SOUTH;
			default -> Direction.UP;
		};
	}

	@Override
	public VoxelShape shapeAt(BlockState state, int phase) {
		int clamped = Math.clamp(phase, 0, OPEN_PHASE);
		Direction facing = SEBlock.facing(state);
		boolean housing = state.hasProperty(HOUSING) && state.getValue(HOUSING);
		return (housing ? HOUSING_SHAPES : CURTAIN_SHAPES).get(facing)[clamped];
	}

	@Override
	public int phaseTicks() {
		return PressureSettings.hangarDoorPhaseTicks;
	}

	@Override
	public SESound moveSound(boolean open) {
		return open ? SESound.HANGAR_DOOR_OPEN : SESound.HANGAR_DOOR_CLOSE;
	}

	/** Le bloc en {@code pos} est-il au bout du rideau (pas de porte du même groupe dans la direction de remontée) ? */
	public boolean housingAt(GridContext context, BlockPos pos, BlockState state) {
		return !sameDoor(state, context.getBlockState(pos.relative(rise(SEBlock.facing(state)))));
	}

	/**
	 * Ancienne porte (HANGAR_SHUTTER_DESIGN, décision 7) : ne se pose plus, ni par son objet (monde et bord) ni par l'outil de
	 * construction ; les portes déjà posées gardent tout leur comportement. La porte de hangar à caisson la remplace.
	 */
	@Override
	public @Nullable BlockState getStateForPlacement(BlockPlaceContext context) {
		return null;
	}

	@Override
	protected BlockState updateShape(BlockState state, LevelReader level, ScheduledTickAccess ticks, BlockPos pos,
		Direction directionToNeighbour, BlockPos neighbourPos, BlockState neighbourState, RandomSource random) {
		BlockState updated = super.updateShape(state, level, ticks, pos, directionToNeighbour, neighbourPos, neighbourState, random);
		if (updated.getBlock() == this && directionToNeighbour == rise(SEBlock.facing(updated))) {
			return updated.setValue(HOUSING, !sameDoor(updated, neighbourState));
		}
		return updated;
	}
}
