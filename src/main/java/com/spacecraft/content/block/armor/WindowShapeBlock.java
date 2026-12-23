package com.spacecraft.content.block.armor;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.content.block.WindowBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeProfiles;
import com.spacecraft.grid.construction.BuildStage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Forme en vitre blindée : les formes de l'armure ({@link ArmorShapeBlock} : pose, rotation, collision, coque, plans, étanchéité des
 * faces pleines) dans le verre de {@link WindowBlock}. Elle n'occulte rien ({@code noOcclusion} dans {@code ModBlocks}) et laisse
 * passer la lumière et le regard comme {@code TransparentBlock}, dont elle ne peut pas hériter.
 *
 * <p>Masquage des faces, cube de vitre compris et dans les deux sens ({@link #glassFaceHidden}) : verre contre verre, si le profil
 * voisin couvre la face ; verre contre armure, la règle des formes ({@link ArmorShapeBlock#skipRendering}) ; armure contre verre,
 * jamais (l'armure se voit à travers la vitre).
 */
public class WindowShapeBlock extends ArmorShapeBlock {
	public static final MapCodec<WindowShapeBlock> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
		ArmorShape.CODEC.fieldOf("shape").forGetter(WindowShapeBlock::shape),
		propertiesCodec()
	).apply(i, WindowShapeBlock::new));

	public WindowShapeBlock(ArmorShape shape, Properties properties) {
		super(shape, ArmorMaterial.WINDOW, properties);
	}

	@Override
	protected MapCodec<? extends WindowShapeBlock> codec() {
		return CODEC;
	}

	/** L'état est-il en vitre blindée : cube ou forme ? */
	public static boolean isGlass(BlockState state) {
		return state.getBlock() instanceof WindowBlock || state.getBlock() instanceof WindowShapeBlock;
	}

	/**
	 * Face {@code direction} d'une vitre ({@code state}) contre une autre vitre ({@code adjacent}), cubes ou formes : cachée si les deux
	 * sont complètes (la règle du cube) et si la face d'en face couvre la sienne. Les deux faces d'un joint se jugent séparément : contre
	 * un cube, le triangle d'une pente est caché, mais la face du cube, plus grande, reste dessinée.
	 */
	public static boolean glassFaceHidden(BlockState state, BlockState adjacent, Direction direction) {
		if (!BuildStage.isComplete(state) || !BuildStage.isComplete(adjacent)) {
			return false;
		}
		int mine = glassProfile(state, direction);
		return mine != ShapeProfiles.NONE && ShapeProfiles.covers(glassProfile(adjacent, direction.getOpposite()), mine);
	}

	/** Profil exact d'une face de vitre : pleine pour le cube. */
	private static int glassProfile(BlockState state, Direction direction) {
		return state.getBlock() instanceof WindowBlock ? ShapeProfiles.FULL : profile(state, direction);
	}

	@Override
	protected boolean skipRendering(BlockState state, BlockState adjacent, Direction direction) {
		return isGlass(adjacent) ? glassFaceHidden(state, adjacent, direction) : super.skipRendering(state, adjacent, direction);
	}

	/** Comme le verre : la vue (caméra à la troisième personne) passe au travers. */
	@Override
	protected VoxelShape getVisualShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return Shapes.empty();
	}

	/** Comme le verre : n'assombrit pas les coins des blocs voisins. */
	@Override
	protected float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
		return 1.0F;
	}

	/** Comme le verre : la lumière du ciel et celle du soleil (panneaux solaires, {@code SolarExposure}) passent au travers. */
	@Override
	protected boolean propagatesSkylightDown(BlockState state) {
		return true;
	}
}
