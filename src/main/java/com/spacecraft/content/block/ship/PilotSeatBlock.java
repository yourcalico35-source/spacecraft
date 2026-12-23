package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import java.util.EnumMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Siège de pilotage : siège de commande ouvert ({@link ControlSeatBlock}) pour faire des cockpits sur mesure. À bord d'un
 * vaisseau, il se pilote exactement comme le poste ; sur une grille du monde, on s'y assoit et on se sert de sa barre
 * d'outils. Il ne fournit ni air ni recharge de combinaison (pas de convoyeur, pas de statut {@code IN_COCKPIT}) : la cabine
 * construite autour (pièce pressurisée, casque) fait foi.
 *
 * <p>Forme (modèle {@code template_pilot_seat} orienté vers le nord, {@link #FACING} = regard de l'occupant) : plateau, fût,
 * assise, accoudoirs avec leurs consoles et leurs manches, dossier incliné et appui-tête ; la collision et le contour suivent
 * ces pièces (boîtes englobantes des éléments inclinés). L'occupant est assis sur l'assise : son œil est à
 * {@value #SEATED_EYE} bloc au-dessus du dessus de l'assise (corps du joueur assis : œil à 1,62 au-dessus des pieds, hanches à
 * 0,70, cuisses de 0,12 d'épaisseur sous la hanche), donc dans la case du dessus — il faut deux blocs de hauteur libre, comme
 * pour un joueur debout ; son dos touche le coussin du dossier à hauteur des hanches.
 */
public class PilotSeatBlock extends ControlSeatBlock {
	public static final MapCodec<PilotSeatBlock> CODEC = simpleCodec(PilotSeatBlock::new);
	/** Dessus de l'assise (pixels depuis le bas du bloc). */
	public static final double SEAT_TOP_PX = 7.0;
	/**
	 * Face avant du coussin de dossier à hauteur des hanches (pixels depuis la face avant du bloc) : le coussin, incliné de 12°
	 * autour de (y 5,5 ; z 11), va de z 10 en bas à z 11,3 en haut.
	 */
	public static final double BACKREST_FRONT_PX = 10.75;
	/** Œil d'un joueur assis au-dessus de l'assise (blocs). */
	public static final double SEATED_EYE = 1.03;
	/** Demi-épaisseur du torse du joueur (blocs) : son dos touche le dossier. */
	private static final double TORSO_HALF_DEPTH = 0.117;
	public PilotSeatBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected MapCodec<? extends PilotSeatBlock> codec() {
		return CODEC;
	}

	@Override
	public double eyeUp() {
		return SEAT_TOP_PX / 16.0 + SEATED_EYE - 0.5;
	}

	@Override
	public double eyeBack() {
		return BACKREST_FRONT_PX / 16.0 - TORSO_HALF_DEPTH - 0.5;
	}

	@Override
	public String occupiedMessage() {
		return "message.spacecraft.pilot_seat.occupied";
	}

	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return seatShape(state);
	}

	@Override
	protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return seatShape(state);
	}

	/** Forme du siège de cet état, contour et collision. */
	protected VoxelShape seatShape(BlockState state) {
		return SHAPES.get(facing(state));
	}

	/**
	 * Pièces du siège tourné vers le nord (pixels), d'après les éléments du modèle (boîtes englobantes des pièces inclinées,
	 * arrondies au demi-pixel) : plateau, fût et bac, assise, accoudoirs et leurs montants, dossier, appui-tête. Communes au siège
	 * passager ({@link PassengerSeatBlock}).
	 */
	protected static final double[][] SEAT_BOXES = {
		{1, 0, 1, 15, 2, 15},
		{5, 2, 3, 11, 5, 12},
		{4, 5, 2, 12, SEAT_TOP_PX, 12},
		{1, 7, 3, 4, 10, 14},
		{12, 7, 3, 15, 10, 14},
		{1, 2, 7, 4, 7, 11},
		{12, 2, 7, 15, 7, 11},
		{3, 4, 10, 13, 12.5, 15.5},
		{5, 12.5, 11.5, 11, 15.5, 14},
	};
	/** Commandes posées sur les accoudoirs : consoles, manches. */
	private static final double[][] CONTROL_BOXES = {
		{1, 10, 3, 5, 12, 7.5},
		{11, 10, 3, 15, 12, 7.5},
		{1.5, 10, 8, 3.5, 14, 10.5},
		{12.5, 10, 8, 14.5, 14, 10.5},
	};
	/** Formes par orientation (après les boîtes : ordre d'initialisation des champs statiques). */
	private static final Map<Direction, VoxelShape> SHAPES = shapes(SEAT_BOXES, CONTROL_BOXES);

	/** Formes des pièces {@code parts} (siège tourné vers le nord), par orientation. */
	protected static Map<Direction, VoxelShape> shapes(double[][]... parts) {
		Map<Direction, VoxelShape> shapes = new EnumMap<>(Direction.class);
		for (Direction facing : Direction.values()) {
			VoxelShape shape = Shapes.empty();
			for (double[][] boxes : parts) {
				for (double[] box : boxes) {
					shape = Shapes.or(shape, rotated(box, facing));
				}
			}
			shapes.put(facing, shape.optimize());
		}
		return shapes;
	}

	/**
	 * Boîte du siège tourné vers le nord, tournée comme le modèle de l'état ({@code ModModelProvider#FACING} : y=90 vers l'est,
	 * y=180 vers le sud, y=270 vers l'ouest, x=90 vers le bas, x=270 vers le haut).
	 */
	static VoxelShape rotated(double[] box, Direction facing) {
		double[] a = rotate(box[0], box[1], box[2], facing);
		double[] b = rotate(box[3], box[4], box[5], facing);
		return Block.box(Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.min(a[2], b[2]),
			Math.max(a[0], b[0]), Math.max(a[1], b[1]), Math.max(a[2], b[2]));
	}

	/** Point du repère « vers le nord » (pixels) tourné vers {@code facing}. */
	private static double[] rotate(double x, double y, double z, Direction facing) {
		return switch (facing) {
			case NORTH -> new double[] {x, y, z};
			case SOUTH -> new double[] {16 - x, y, 16 - z};
			case EAST -> new double[] {16 - z, y, x};
			case WEST -> new double[] {z, y, 16 - x};
			case DOWN -> new double[] {x, z, 16 - y};
			case UP -> new double[] {x, 16 - z, y};
		};
	}
}
