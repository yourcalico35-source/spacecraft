package com.spacecraft.content.block.multicell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

/**
 * Solveur de pose (MULTICELL_DESIGN, décision 2, étape 1), sur 6 faces × 24 orientations × empreintes {1×1×2, 2×3×4, 3×3×5,
 * 2×4×2} : la case posée sur la case visée est une case de contact (profondeur minimale le long de la normale), toute l'empreinte
 * est du côté extérieur de la face cliquée, le choix parmi les cases de contact est le plus proche du centroïde projeté, puis le
 * plus petit indice ; cas concrets de l'assembleur (au sol, contre un mur).
 */
class FootprintPlacementTest {
	private static final List<Footprint> FOOTPRINTS = List.of(Footprint.of(1, 1, 2, 0, 0, 0), Footprint.of(2, 3, 4, 0, 1, 1), Footprint.of(3, 3, 5),
		Footprint.of(2, 4, 2));
	private static final BlockPos TARGET = new BlockPos(7, 64, -3);

	@Test
	void wholeFootprintStaysOutsideTheClickedFace() {
		for (Footprint footprint : FOOTPRINTS) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				for (Direction face : Direction.values()) {
					FootprintPlacement.Result result = FootprintPlacement.solve(footprint, orientation, TARGET, face);
					String context = footprint + " " + orientation + " " + face;
					assertEquals(TARGET, footprint.cell(result.main(), orientation, result.part()), context);
					int minDepth = Integer.MAX_VALUE;
					for (int part = 0; part < footprint.parts(); part++) {
						BlockPos cell = footprint.cell(result.main(), orientation, part);
						int depth = dot(cell.subtract(TARGET), face);
						assertTrue(depth >= 0, context + " : case " + part + " derrière la face cliquée");
						minDepth = Math.min(minDepth, depth);
					}
					assertEquals(0, minDepth, context);
					assertBestContact(footprint, orientation, face, result.part(), context);
				}
			}
		}
	}

	/** Le choix est la case de contact la plus proche du centroïde projeté (puis le plus petit indice), recalculée en réels. */
	private static void assertBestContact(Footprint footprint, ShapeOrientation orientation, Direction face, int chosen, String context) {
		double cx = 0;
		double cy = 0;
		double cz = 0;
		int min = Integer.MAX_VALUE;
		for (int part = 0; part < footprint.parts(); part++) {
			BlockPos w = footprint.offset(orientation, part);
			cx += w.getX();
			cy += w.getY();
			cz += w.getZ();
			min = Math.min(min, dot(w, face));
		}
		int n = footprint.parts();
		cx /= n;
		cy /= n;
		cz /= n;
		int best = -1;
		double bestDistance = Double.MAX_VALUE;
		for (int part = 0; part < footprint.parts(); part++) {
			BlockPos w = footprint.offset(orientation, part);
			if (dot(w, face) != min) {
				continue;
			}
			double ex = w.getX() - cx;
			double ey = w.getY() - cy;
			double ez = w.getZ() - cz;
			double along = ex * face.getStepX() + ey * face.getStepY() + ez * face.getStepZ();
			ex -= along * face.getStepX();
			ey -= along * face.getStepY();
			ez -= along * face.getStepZ();
			double distance = ex * ex + ey * ey + ez * ez;
			if (distance < bestDistance - 1e-9) {
				bestDistance = distance;
				best = part;
			}
		}
		assertEquals(best, chosen, context);
	}

	@Test
	void assemblerOnTheFloorPutsTheHeadOnTheTarget() {
		Footprint footprint = MultiCellSpecs.ASSEMBLER.footprint();
		// Joueur qui regarde le nord : avant vers le sud (vers lui).
		ShapeOrientation orientation = AutoOrientation.UPRIGHT.orientation(Direction.NORTH, Direction.DOWN);
		assertEquals(ShapeOrientation.SOUTH_UP, orientation);
		FootprintPlacement.Result result = FootprintPlacement.solve(footprint, orientation, TARGET, Direction.UP);
		assertEquals(0, result.part(), "la tête sur la case visée");
		assertEquals(TARGET, result.main());
		assertEquals(TARGET.north(), footprint.cell(result.main(), orientation, 1), "la cellule s'éloigne du joueur");
	}

	@Test
	void assemblerAgainstAWallPutsItsBackOnTheWall() {
		Footprint footprint = MultiCellSpecs.ASSEMBLER.footprint();
		// Mur au nord : le joueur le regarde (nord) et clique sa face sud.
		ShapeOrientation orientation = AutoOrientation.UPRIGHT.orientation(Direction.NORTH, Direction.NORTH);
		FootprintPlacement.Result result = FootprintPlacement.solve(footprint, orientation, TARGET, Direction.SOUTH);
		assertEquals(1, result.part(), "le dos contre le mur");
		assertEquals(TARGET.south(), result.main(), "la tête vers le joueur");
	}

	@Test
	void faceOutPointsAwayFromTheClickedFace() {
		assertEquals(ShapeOrientation.SOUTH_UP, AutoOrientation.FACE_OUT.orientation(Direction.NORTH, Direction.NORTH));
		ShapeOrientation down = AutoOrientation.FACE_OUT.orientation(Direction.EAST, Direction.UP);
		assertEquals(Direction.DOWN, down.north());
		assertEquals(Direction.EAST, down.up());
	}

	@Test
	void faceOutFollowsTheSupportFaceWhateverTheLook() {
		// Face arrière d'une coque (sud) visée en regardant à plus de 45° vers le bas, vers le haut ou de biais : avant au sud.
		for (Direction nearest : new Direction[] {Direction.DOWN, Direction.UP, Direction.EAST, Direction.NORTH}) {
			assertEquals(ShapeOrientation.SOUTH_UP, AutoOrientation.FACE_OUT.orientation(Direction.NORTH, nearest, Direction.SOUTH), "regard " + nearest);
		}
		// Dessus d'un pont : debout, tuyère en haut, haut du modèle dans la direction horizontale du joueur.
		ShapeOrientation up = AutoOrientation.FACE_OUT.orientation(Direction.WEST, Direction.NORTH, Direction.UP);
		assertEquals(Direction.UP, up.north());
		assertEquals(Direction.WEST, up.up());
		// UPRIGHT ignore la face de support.
		assertEquals(AutoOrientation.UPRIGHT.orientation(Direction.NORTH, Direction.DOWN),
			AutoOrientation.UPRIGHT.orientation(Direction.NORTH, Direction.DOWN, Direction.EAST));
		// La platine (case principale, dos du modèle) tombe sur la case visée devant la face.
		Footprint thruster = MultiCellSpecs.ATMOSPHERIC_THRUSTER.footprint();
		FootprintPlacement.Result result = FootprintPlacement.solve(thruster, ShapeOrientation.SOUTH_UP, TARGET, Direction.SOUTH);
		assertEquals(TARGET, result.main(), "platine contre la face");
	}

	private static int dot(BlockPos v, Direction face) {
		return v.getX() * face.getStepX() + v.getY() * face.getStepY() + v.getZ() * face.getStepZ();
	}
}
