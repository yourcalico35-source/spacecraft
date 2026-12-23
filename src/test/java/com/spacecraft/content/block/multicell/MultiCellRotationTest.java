package com.spacecraft.content.block.multicell;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.mojang.math.OctahedralGroup;
import com.mojang.math.Quadrant;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * Rotation rigide des blocs de plusieurs cases (MULTICELL_DESIGN, décision 2, étape 1) : le décalage de chaque case à la case
 * principale est l'image du décalage du modèle par la matrice de cuisson de l'orientation ({@code modelRotation}, {@code Quadrant}) ;
 * tourner un bloc posé par une rotation axiale (désassemblage, plans, fusion) revient à composer l'orientation, l'indice de case
 * restant le même ; masques de convoyeur, enveloppe (cages) et formes suivent.
 */
class MultiCellRotationTest {
	private static final List<MultiCellSpec> SPECS = List.of(MultiCellSpecs.ASSEMBLER, MultiCellSpecs.TEST_FOOTPRINT,
		MultiCellSpec.box(3, 3, 5).faceOut().conveyorPort(1, 1, 4, net.minecraft.core.Direction.SOUTH).build(),
		MultiCellSpec.box(2, 4, 2).build());

	@Test
	void offsetsFollowTheBakedModelRotation() {
		for (MultiCellSpec spec : SPECS) {
			Footprint footprint = spec.footprint();
			int m = footprint.mainPart();
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				Quadrant[] q = orientation.modelRotation();
				OctahedralGroup group = Quadrant.fromXYZAngles(q[0], q[1], q[2]);
				Matrix3f matrix = new Matrix3f(group.transformation());
				for (int part = 0; part < footprint.parts(); part++) {
					Vector3f model = new Vector3f(footprint.x(part) - footprint.x(m), footprint.y(part) - footprint.y(m), footprint.z(part) - footprint.z(m));
					Vector3f image = matrix.transform(model);
					BlockPos offset = footprint.offset(orientation, part);
					assertEquals(new BlockPos(Math.round(image.x), Math.round(image.y), Math.round(image.z)), offset, spec + " " + orientation + " " + part);
				}
			}
		}
	}

	@Test
	void rotatingAPlacedBlockComposesTheOrientation() {
		for (MultiCellSpec spec : SPECS) {
			Footprint footprint = spec.footprint();
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				for (AxisRotation rotation : AxisRotation.ALL) {
					ShapeOrientation turned = orientation.then(rotation);
					for (int part = 0; part < footprint.parts(); part++) {
						BlockPos offset = footprint.offset(orientation, part);
						assertEquals(rotation.apply(offset.getX(), offset.getY(), offset.getZ()), footprint.offset(turned, part),
							spec + " " + orientation + " · " + rotation + " case " + part);
						assertEquals(Footprint.rotateMaskByRotation(spec.conveyorMask(orientation, part), rotation), spec.conveyorMask(turned, part));
						int envelope = Footprint.rotateMask(footprint.envelopeMask(part), orientation);
						assertEquals(Footprint.rotateMaskByRotation(envelope, rotation), Footprint.rotateMask(footprint.envelopeMask(part), turned));
						assertEquals(boxes(rotate(spec.shape(orientation, part), rotation)), boxes(spec.shape(turned, part)),
							spec + " forme " + orientation + " · " + rotation + " case " + part);
					}
				}
			}
		}
	}

	/** Les cases d'un bloc posé ne se chevauchent pas et forment un pavé de la taille de l'empreinte. */
	@Test
	void cellsTileTheRotatedBox() {
		for (MultiCellSpec spec : SPECS) {
			Footprint footprint = spec.footprint();
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				int[] box = footprint.bounds(orientation);
				long volume = (long) (box[3] - box[0] + 1) * (box[4] - box[1] + 1) * (box[5] - box[2] + 1);
				assertEquals(footprint.parts(), volume);
				java.util.Set<BlockPos> cells = new java.util.HashSet<>();
				for (int part = 0; part < footprint.parts(); part++) {
					cells.add(footprint.offset(orientation, part));
				}
				assertEquals(footprint.parts(), cells.size());
				assertEquals(BlockPos.ZERO, footprint.offset(orientation, footprint.mainPart()));
			}
		}
	}

	private static List<String> boxes(VoxelShape shape) {
		List<String> boxes = new ArrayList<>();
		for (AABB box : shape.toAabbs()) {
			boxes.add(String.format(java.util.Locale.ROOT, "%.4f %.4f %.4f %.4f %.4f %.4f", box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ));
		}
		boxes.sort(Comparator.naturalOrder());
		return boxes;
	}

	private static VoxelShape rotate(VoxelShape shape, AxisRotation rotation) {
		VoxelShape result = net.minecraft.world.phys.shapes.Shapes.empty();
		for (AABB box : shape.toAabbs()) {
			double[] r = MultiCellShapes.rotate(new double[] {box.minX * 16, box.minY * 16, box.minZ * 16, box.maxX * 16, box.maxY * 16, box.maxZ * 16},
				rotation);
			result = net.minecraft.world.phys.shapes.Shapes.or(result,
				net.minecraft.world.phys.shapes.Shapes.box(r[0] / 16, r[1] / 16, r[2] / 16, r[3] / 16, r[4] / 16, r[5] / 16));
		}
		return result.optimize();
	}
}
