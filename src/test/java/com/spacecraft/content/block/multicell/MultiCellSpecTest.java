package com.spacecraft.content.block.multicell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import java.util.function.Supplier;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.Shapes;
import org.junit.jupiter.api.Test;

/**
 * Définitions à empreinte creuse (COCKPIT_L_DESIGN, lot 1) : le L du cockpit tel que le lot 1 l'avait prévu, refus des ports, cases
 * {@code lightPassing}, cases visuelles, boîtes de collision et case principale posés sur une case absente (dans les deux ordres
 * d'appel), refus d'une empreinte non connexe ou à tranche vide, et pose debout vers l'avant ({@link AutoOrientation#UPRIGHT_FORWARD}).
 */
class MultiCellSpecTest {
	/**
	 * Le L de 3 cases du premier §4.2, gardé comme cas d'essai d'une empreinte creuse. Le vrai poste ({@code MultiCellSpecs.COCKPIT})
	 * est devenu une boîte pleine de 1 × 2 × 3 (décision finale du joueur du 2026-11-12) et n'a rien à faire ici.
	 */
	private static MultiCellSpec cockpit() {
		return MultiCellSpec.box(1, 2, 2)
			.absent(0, 1, 0)
			.uprightForward()
			.main(0, 0, 1)
			.conveyorPort(0, 0, 1, Direction.DOWN)
			.conveyorPort(0, 0, 1, Direction.SOUTH)
			.lightPassing(0, 0, 0)
			.lightPassing(0, 0, 1)
			.lightPassing(0, 1, 1)
			.build();
	}

	@Test
	void cockpitSpecBuildsOnTheCompactIndices() {
		MultiCellSpec spec = cockpit();
		Footprint footprint = spec.footprint();
		assertEquals(3, spec.parts());
		assertEquals(AutoOrientation.UPRIGHT_FORWARD, spec.autoOrientation());
		int nose = footprint.part(0, 0, 0);
		int seat = footprint.part(0, 0, 1);
		int canopy = footprint.part(0, 1, 1);
		assertEquals(seat, footprint.mainPart());
		assertEquals(2, spec.portCount());
		assertEquals(FootprintTest.mask(Direction.DOWN, Direction.SOUTH), spec.portMask(seat));
		assertEquals(0, spec.portMask(nose));
		assertEquals(0, spec.portMask(canopy));
		for (int part = 0; part < spec.parts(); part++) {
			assertTrue(spec.lightPassing(part), "case " + part);
			assertTrue(spec.visualCell(part), "sans déclaration, toutes les cases présentes sont visuelles");
			assertTrue(spec.shape(ShapeOrientation.WEST_DOWN, part) == Shapes.block(), "cube plein par case");
		}
		// Convoyeurs : ports et faces internes seulement, jamais par la case absente.
		assertEquals(FootprintTest.mask(Direction.DOWN, Direction.SOUTH, Direction.NORTH, Direction.UP), spec.conveyorMask(ShapeOrientation.NORTH_UP, seat));
		assertEquals(FootprintTest.mask(Direction.SOUTH), spec.conveyorMask(ShapeOrientation.NORTH_UP, nose));
		assertEquals(FootprintTest.mask(Direction.DOWN), spec.conveyorMask(ShapeOrientation.NORTH_UP, canopy));
		assertEquals(-1, spec.neighbour(ShapeOrientation.NORTH_UP, nose, Direction.UP), "au-dessus du nez : la case absente");
		assertEquals(-1, spec.neighbour(ShapeOrientation.NORTH_UP, canopy, Direction.NORTH), "devant la verrière : la case absente");
		assertEquals(seat, spec.neighbour(ShapeOrientation.NORTH_UP, nose, Direction.SOUTH));
		assertEquals(canopy, spec.neighbour(ShapeOrientation.NORTH_UP, seat, Direction.UP));
		// Union des formes : 3 cases, pas 4.
		double volume = 0;
		for (net.minecraft.world.phys.AABB box : spec.union(ShapeOrientation.NORTH_UP).toAabbs()) {
			volume += box.getXsize() * box.getYsize() * box.getZsize();
		}
		assertEquals(3.0, volume, 1e-9);
	}

	@Test
	void portTowardTheAbsentCellIsAnEnvelopePort() {
		MultiCellSpec spec = MultiCellSpec.box(1, 2, 2).absent(0, 1, 0).main(0, 0, 1)
			.conveyorPort(0, 0, 0, Direction.UP)
			.conveyorPort(0, 1, 1, Direction.NORTH)
			.build();
		assertEquals(2, spec.portCount());
		assertTrue(spec.hasPort(spec.footprint().part(0, 0, 0), Direction.UP));
		assertTrue(spec.hasPort(spec.footprint().part(0, 1, 1), Direction.NORTH));
		// Le même port sur un pavé plein est sur une face interne.
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).main(0, 0, 1).conveyorPort(0, 0, 0, Direction.UP).build(), "face interne");
	}

	@Test
	void declarationsOnAnAbsentCellAreRefusedInEitherOrder() {
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).absent(0, 1, 0).main(0, 0, 1).conveyorPort(0, 1, 0, Direction.WEST).build(), "port hors");
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).main(0, 0, 1).conveyorPort(0, 1, 0, Direction.WEST).absent(0, 1, 0).build(), "port hors");
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).absent(0, 1, 0).main(0, 0, 1).lightPassing(0, 1, 0).build(), "lightPassing");
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).main(0, 0, 1).lightPassing(0, 1, 0).absent(0, 1, 0).build(), "lightPassing");
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).absent(0, 1, 0).main(0, 0, 1).visualCells(0, 1, 0).build(), "case visuelle");
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).absent(0, 1, 0).main(0, 0, 1).collision(0, 0, 0, 16, 20, 32).build(), "boîte de collision");
		// Une boîte qui touche la case absente sans y entrer est permise.
		MultiCellSpec.box(1, 2, 2).absent(0, 1, 0).main(0, 0, 1).collision(0, 0, 0, 16, 16, 32, 0, 16, 16, 16, 32, 32).build();
	}

	@Test
	void mainCellIsNeverAbsent() {
		// Case principale par défaut (0,0,0) rendue absente, puis case principale déclarée sur la case absente (deux ordres).
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).absent(0, 0, 0).build(), "case principale");
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).absent(0, 1, 0).main(0, 1, 0).build(), "case principale");
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).main(0, 1, 0).absent(0, 1, 0).build(), "case principale");
		// Rendre absente la case principale par défaut est permis si une autre case principale est déclarée.
		assertEquals(3, MultiCellSpec.box(1, 2, 2).absent(0, 0, 0).main(0, 0, 1).build().parts());
		IllegalArgumentException direct = assertThrows(IllegalArgumentException.class, () -> Footprint.of(1, 2, 2, 0, 1, 0, 1L << 1));
		assertTrue(direct.getMessage().contains("principale"), direct.getMessage());
	}

	@Test
	void absentCellsMustStayInTheBoxOnce() {
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).absent(0, 2, 0).build(), "case absente hors");
		assertInvalid(() -> MultiCellSpec.box(1, 2, 2).main(0, 0, 1).absent(0, 1, 0).absent(0, 1, 0).build(), "déjà absente");
		assertThrows(IllegalArgumentException.class, () -> Footprint.of(1, 2, 2, 0, 0, 1, 1L << 4), "bit hors de la boîte");
	}

	@Test
	void disconnectedOrLooseFootprintsAreRefused() {
		// 3×1×1 sans la case du milieu : deux cases détachées.
		assertInvalid(() -> MultiCellSpec.box(3, 1, 1).absent(1, 0, 0).main(0, 0, 0).build(), "connexes");
		// 2×2×1 en diagonale : les deux cases ne se touchent que par une arête.
		assertInvalid(() -> MultiCellSpec.box(2, 2, 1).absent(1, 0, 0).absent(0, 1, 0).main(0, 0, 0).build(), "connexes");
		// 1×1×2 sans sa case arrière : la tranche z = 1 est vide (boîte non serrée).
		assertInvalid(() -> MultiCellSpec.box(1, 1, 2).absent(0, 0, 1).main(0, 0, 0).build(), "tranche");
		IllegalArgumentException direct = assertThrows(IllegalArgumentException.class, () -> Footprint.of(3, 1, 1, 0, 0, 0, 1L << 1));
		assertTrue(direct.getMessage().contains("connexes"), direct.getMessage());
		// Un U (3×2×1 sans la case du milieu en haut) est connexe et serré.
		assertEquals(5, MultiCellSpec.box(3, 2, 1).absent(1, 1, 0).main(1, 0, 0).build().parts());
	}

	/** Pose debout vers l'avant : le pilote regarde comme le poseur, haut en haut, quelle que soit la face cliquée. */
	@Test
	void uprightForwardLooksLikeThePlacer() {
		for (Direction horizontal : Direction.Plane.HORIZONTAL) {
			for (Direction nearest : Direction.values()) {
				ShapeOrientation orientation = AutoOrientation.UPRIGHT_FORWARD.orientation(horizontal, nearest, Direction.EAST);
				assertEquals(horizontal, orientation.north(), "avant = regard " + horizontal);
				assertEquals(Direction.UP, orientation.up());
				assertEquals(AutoOrientation.UPRIGHT_FORWARD.orientation(horizontal, nearest), orientation, "face cliquée ignorée");
			}
			assertEquals(horizontal.getOpposite(), AutoOrientation.UPRIGHT.orientation(horizontal, Direction.DOWN).north(),
				"UPRIGHT tourne l'avant vers le joueur");
		}
		assertEquals(ShapeOrientation.NORTH_UP, AutoOrientation.UPRIGHT_FORWARD.orientation(Direction.NORTH, Direction.DOWN));
	}

	@Test
	void fullBoxesAreUnchanged() {
		MultiCellSpec spec = MultiCellSpec.box(2, 3, 4).allLightPassing().build();
		assertFalse(spec.footprint().hollow());
		assertEquals(24, spec.parts());
		for (int part = 0; part < spec.parts(); part++) {
			assertTrue(spec.lightPassing(part));
		}
	}

	private static void assertInvalid(Supplier<MultiCellSpec> build, String expected) {
		IllegalStateException error = assertThrows(IllegalStateException.class, build::get);
		assertTrue(error.getMessage().contains(expected), "attendu « " + expected + " » dans : " + error.getMessage());
	}
}
