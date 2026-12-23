package com.spacecraft.content.block.armor.shape;

import it.unimi.dsi.fastutil.doubles.DoubleList;
import java.util.BitSet;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.CubePointRange;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Forme d'occlusion d'une forme d'armure orientée (corrections après revue, point 3) : le volume est celui des cellules de 1/8
 * entièrement dans la forme, mais la <b>tranche de chaque face</b> ({@link #getFaceShape}, seule lue par le masquage vanilla
 * {@code Block.shouldRenderFace} et par la lumière {@code Shapes.faceShapeOccludes}) est imposée :
 * <ul>
 *   <li>face pleine : {@code Shapes.block()} (le cube voisin est masqué, la lumière du ciel ne passe pas sous un toit de pentes) ;</li>
 *   <li>face partielle ou absente : vide. Le test approché vanilla ne masque donc jamais une face partielle (dessinée, un peu de
 *       surdessin) et une face partielle ne masque jamais un voisin ; entre deux formes, le masquage exact passe par
 *       {@code skipRendering}.</li>
 * </ul>
 * Une tranche voxelisée d'une face triangulaire, aussi fine soit-elle, peut être recouverte par la face d'un bloc vanilla que la
 * face exacte déborde (chemin de terre, neige à sept couches) : seul le vide est sûr pour tous les blocs.
 */
final class FaceOcclusionShape extends VoxelShape {
	private static final DoubleList GRID = new CubePointRange(ShapeVoxels.RESOLUTION);
	private final int fullFaces;

	private FaceOcclusionShape(BitSetDiscreteVoxelShape cells, int fullFaces) {
		super(cells);
		this.fullFaces = fullFaces;
	}

	/**
	 * Forme d'occlusion des cellules données ({@link ShapeVoxels#index}) avec les faces pleines du masque (bit {@code 1 <<
	 * Direction#get3DDataValue()}) ; vide si aucune cellule.
	 */
	static VoxelShape of(BitSet cells, int fullFaces) {
		if (cells.isEmpty()) {
			return Shapes.empty();
		}
		int r = ShapeVoxels.RESOLUTION;
		BitSetDiscreteVoxelShape discrete = new BitSetDiscreteVoxelShape(r, r, r);
		for (int i = cells.nextSetBit(0); i >= 0; i = cells.nextSetBit(i + 1)) {
			discrete.fill(i / (r * r), (i / r) % r, i % r);
		}
		return new FaceOcclusionShape(discrete, fullFaces);
	}

	@Override
	public DoubleList getCoords(Direction.Axis axis) {
		return GRID;
	}

	@Override
	public VoxelShape getFaceShape(Direction direction) {
		return (fullFaces & 1 << direction.get3DDataValue()) != 0 ? Shapes.block() : Shapes.empty();
	}
}
