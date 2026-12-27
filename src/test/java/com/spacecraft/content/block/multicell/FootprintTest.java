package com.spacecraft.content.block.multicell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Empreintes et définitions de blocs de plusieurs cases (MULTICELL_DESIGN, étape 1) : indices et décalages, enveloppe et faces
 * internes, case principale par défaut, validation des définitions, masques de convoyeur, formes découpées.
 */
class FootprintTest {
	private static final List<int[]> SIZES = List.of(new int[] {1, 1, 2}, new int[] {2, 3, 4}, new int[] {3, 3, 5}, new int[] {2, 4, 2},
		new int[] {3, 3, 3}, new int[] {1, 1, 1});

	@Test
	void indexAndCoordinatesRoundTrip() {
		for (int[] s : SIZES) {
			Footprint footprint = Footprint.of(s[0], s[1], s[2]);
			Set<Integer> seen = new HashSet<>();
			for (int z = 0; z < s[2]; z++) {
				for (int y = 0; y < s[1]; y++) {
					for (int x = 0; x < s[0]; x++) {
						int part = footprint.part(x, y, z);
						assertEquals(x + s[0] * (y + s[1] * z), part);
						assertEquals(x, footprint.x(part));
						assertEquals(y, footprint.y(part));
						assertEquals(z, footprint.z(part));
						assertTrue(seen.add(part));
					}
				}
			}
			assertEquals(footprint.parts(), seen.size());
		}
	}

	@Test
	void defaultMainIsCentral() {
		assertEquals(Footprint.of(3, 3, 3).part(1, 1, 1), Footprint.of(3, 3, 3).mainPart());
		assertEquals(Footprint.of(1, 1, 2).part(0, 0, 0), Footprint.of(1, 1, 2).mainPart());
		assertEquals(Footprint.of(2, 4, 2).part(0, 1, 0), Footprint.of(2, 4, 2).mainPart());
		assertEquals(Footprint.of(3, 3, 5).part(1, 1, 2), Footprint.of(3, 3, 5).mainPart());
	}

	@Test
	void identityOffsetsAreModelOffsets() {
		Footprint footprint = Footprint.of(2, 3, 4, 0, 1, 1);
		for (int part = 0; part < footprint.parts(); part++) {
			BlockPos offset = footprint.offset(ShapeOrientation.NORTH_UP, part);
			assertEquals(new BlockPos(footprint.x(part), footprint.y(part) - 1, footprint.z(part) - 1), offset);
			BlockPos main = new BlockPos(10, 20, 30);
			assertEquals(main, footprint.mainOf(footprint.cell(main, ShapeOrientation.NORTH_UP, part), ShapeOrientation.NORTH_UP, part));
		}
	}

	@Test
	void envelopeAndInternalFaces() {
		Footprint cube = Footprint.of(3, 3, 3);
		int center = cube.part(1, 1, 1);
		assertTrue(cube.interior(center));
		assertEquals(0x3F, cube.internalMask(center));
		int corner = cube.part(0, 0, 0);
		assertTrue(cube.onEnvelope(corner, Direction.WEST));
		assertTrue(cube.onEnvelope(corner, Direction.DOWN));
		assertTrue(cube.onEnvelope(corner, Direction.NORTH));
		assertFalse(cube.onEnvelope(corner, Direction.EAST));
		Footprint lying = Footprint.of(1, 1, 2);
		assertEquals(1 << Direction.SOUTH.ordinal(), lying.internalMask(0));
		assertEquals(1 << Direction.NORTH.ordinal(), lying.internalMask(1));
		int interior = 0;
		for (int part = 0; part < cube.parts(); part++) {
			interior += cube.interior(part) ? 1 : 0;
		}
		assertEquals(1, interior);
	}

	@Test
	void centerIsTheMiddleOfTheBlock() {
		Footprint footprint = Footprint.of(1, 1, 2, 0, 0, 0);
		Vector3d center = footprint.center(ShapeOrientation.NORTH_UP);
		assertEquals(0.5, center.x, 1e-9);
		assertEquals(0.5, center.y, 1e-9);
		assertEquals(1.0, center.z, 1e-9);
		Vector3d turned = footprint.center(ShapeOrientation.SOUTH_UP);
		assertEquals(0.0, turned.z, 1e-9);
	}

	@Test
	void limitsAreEnforced() {
		assertThrows(IllegalArgumentException.class, () -> Footprint.of(10, 1, 1));
		assertThrows(IllegalArgumentException.class, () -> Footprint.of(5, 5, 3));
		assertThrows(IllegalArgumentException.class, () -> Footprint.of(2, 2, 2, 2, 0, 0));
		assertThrows(IllegalArgumentException.class, () -> Footprint.of(0, 1, 1));
	}

	@Test
	void specValidationReportsEveryError() {
		IllegalStateException error = assertThrows(IllegalStateException.class, () -> MultiCellSpec.box(1, 1, 2)
			.conveyorPort(0, 0, 0, Direction.SOUTH)
			.conveyorPort(0, 0, 1, Direction.SOUTH)
			.conveyorPort(0, 0, 1, Direction.SOUTH)
			.conveyorPort(0, 0, 2, Direction.UP)
			.collision(0, 0, 0, 17, 16, 32)
			.lightPassing(3, 0, 0)
			.main(0, 0, 5)
			.build());
		String message = error.getMessage();
		assertTrue(message.contains("face interne"), message);
		assertTrue(message.contains("deux ports"), message);
		assertTrue(message.contains("port hors"), message);
		assertTrue(message.contains("boîte de collision"), message);
		assertTrue(message.contains("lightPassing"), message);
		assertTrue(message.contains("case principale"), message);
	}

	@Test
	void assemblerConveyorMasks() {
		MultiCellSpec spec = MultiCellSpecs.ASSEMBLER;
		assertEquals(4, spec.portCount());
		int head = mask(Direction.EAST, Direction.WEST, Direction.DOWN, Direction.SOUTH);
		int cell = mask(Direction.NORTH, Direction.SOUTH);
		assertEquals(head, spec.conveyorMask(ShapeOrientation.NORTH_UP, 0));
		assertEquals(cell, spec.conveyorMask(ShapeOrientation.NORTH_UP, 1));
		// Tourné d'un demi-tour : est ↔ ouest, nord ↔ sud.
		assertEquals(mask(Direction.WEST, Direction.EAST, Direction.DOWN, Direction.NORTH), spec.conveyorMask(ShapeOrientation.SOUTH_UP, 0));
		assertTrue(spec.lightPassing(0));
		assertTrue(spec.lightPassing(1));
		assertTrue(spec.visualCell(0) && spec.visualCell(1), "sans déclaration, toutes les cases sont visuelles");
		assertFalse(spec.visualCellsDeclared(), "visualCells non déclaré");
		assertFalse(spec.reducedCollision(0));
		assertTrue(spec.shape(ShapeOrientation.UP_EAST, 1) == Shapes.block(), "cube plein partagé");
	}

	/** États visibles d'un bloc de plusieurs cases : {@code visualCells} déclaré restreint les cases, et le dit (exigé au datagen). */
	@Test
	void declaredVisualCells() {
		MultiCellSpec spec = MultiCellSpec.box(1, 1, 2).visualCells(0, 0, 0).build();
		assertTrue(spec.visualCellsDeclared());
		assertTrue(spec.visualCell(0));
		assertFalse(spec.visualCell(1));
	}

	@Test
	void testFootprintHalfSlabCell() {
		MultiCellSpec spec = MultiCellSpecs.TEST_FOOTPRINT;
		Footprint footprint = spec.footprint();
		assertEquals(24, footprint.parts());
		assertEquals(footprint.part(0, 1, 1), footprint.mainPart());
		int slab = footprint.part(1, 2, 3);
		assertTrue(spec.reducedCollision(slab));
		VoxelShape shape = spec.shape(ShapeOrientation.NORTH_UP, slab);
		assertEquals(List.of(new AABB(0, 0, 0, 1, 0.5, 1)), shape.toAabbs());
		// Basculé tête en bas : la demi-dalle passe en haut de sa case.
		VoxelShape flipped = spec.shape(ShapeOrientation.NORTH_DOWN, slab);
		assertEquals(List.of(new AABB(0, 0.5, 0, 1, 1, 1)), flipped.toAabbs());
		for (int part = 0; part < footprint.parts(); part++) {
			if (part != slab) {
				assertTrue(spec.shape(ShapeOrientation.WEST_UP, part) == Shapes.block(), "case pleine " + part);
			}
		}
		assertEquals(3, spec.portCount());
		assertTrue(spec.lightPassing(footprint.part(1, 0, 0)));
		assertFalse(spec.lightPassing(footprint.part(0, 0, 0)));
		// Union : 24 cases moins la moitié d'une case.
		double volume = 0;
		for (AABB box : spec.union(ShapeOrientation.NORTH_UP).toAabbs()) {
			volume += box.getXsize() * box.getYsize() * box.getZsize();
		}
		assertEquals(23.5, volume, 1e-9);
	}

	// --- Empreinte creuse (COCKPIT_L_DESIGN, lot 1) ----------------------------------------------------------------

	/** Le L du cockpit (§4.1) : boîte 1×2×2, case (0,1,0) absente, case principale (0,0,1). */
	static Footprint cockpitL() {
		return Footprint.of(1, 2, 2, 0, 0, 1, 1L << (0 + 1 * (1 + 2 * 0)));
	}

	@Test
	void cockpitLNumbersThePresentCellsCompactly() {
		Footprint l = cockpitL();
		assertTrue(l.hollow());
		assertEquals(3, l.parts());
		assertFalse(l.single());
		assertEquals(0, l.part(0, 0, 0), "nez");
		assertEquals(1, l.part(0, 0, 1), "siège");
		assertEquals(2, l.part(0, 1, 1), "verrière");
		assertEquals(1, l.mainPart(), "case principale = le siège");
		int[][] coordinates = {{0, 0, 0}, {0, 0, 1}, {0, 1, 1}};
		for (int part = 0; part < l.parts(); part++) {
			assertEquals(coordinates[part][0], l.x(part));
			assertEquals(coordinates[part][1], l.y(part));
			assertEquals(coordinates[part][2], l.z(part));
		}
		IllegalArgumentException absent = assertThrows(IllegalArgumentException.class, () -> l.part(0, 1, 0));
		assertTrue(absent.getMessage().contains("absente"), absent.getMessage());
		assertThrows(IllegalArgumentException.class, () -> l.part(0, 2, 0));
		assertTrue(l.inBox(0, 1, 0), "la case absente est dans la boîte");
		assertFalse(l.inside(0, 1, 0), "mais pas dans le bloc");
		assertTrue(l.inside(0, 1, 1));
		assertFalse(l.inBox(1, 0, 0));
	}

	@Test
	void cockpitLEnvelopeCountsTheFacesTowardTheAbsentCell() {
		Footprint l = cockpitL();
		int faces = 0;
		for (int part = 0; part < l.parts(); part++) {
			faces += Integer.bitCount(l.envelopeMask(part));
			assertFalse(l.interior(part));
		}
		assertEquals(14, faces, "14 faces d'enveloppe");
		int nose = l.part(0, 0, 0);
		int seat = l.part(0, 0, 1);
		int canopy = l.part(0, 1, 1);
		assertTrue(l.onEnvelope(canopy, Direction.NORTH), "pare-brise : face nord de la verrière, vers la case absente");
		assertTrue(l.onEnvelope(nose, Direction.UP), "dessus du nez, vers la case absente");
		assertEquals(mask(Direction.SOUTH), l.internalMask(nose));
		assertEquals(mask(Direction.NORTH, Direction.UP), l.internalMask(seat));
		assertEquals(mask(Direction.DOWN), l.internalMask(canopy));
		// Cage du squelette : la face tournée vers la case absente est gardée.
		assertEquals(Footprint.rotateMask(l.envelopeMask(nose), ShapeOrientation.EAST_UP), l.cageMask(ShapeOrientation.EAST_UP, nose));
	}

	@Test
	void cockpitLTurnsRigidlyInTheTwentyFourOrientations() {
		Footprint l = cockpitL();
		BlockPos main = new BlockPos(-7, 64, 12);
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Set<BlockPos> offsets = new HashSet<>();
			for (int part = 0; part < l.parts(); part++) {
				BlockPos offset = l.offset(orientation, part);
				assertTrue(offsets.add(offset), orientation + " : décalages distincts");
				BlockPos model = new BlockPos(l.x(part) - l.x(l.mainPart()), l.y(part) - l.y(l.mainPart()), l.z(part) - l.z(l.mainPart()));
				assertEquals(orientation.rotation().apply(model.getX(), model.getY(), model.getZ()), offset, orientation + " : rotation rigide, case " + part);
				assertEquals(main, l.mainOf(l.cell(main, orientation, part), orientation, part), orientation + " : case principale, case " + part);
			}
			assertEquals(BlockPos.ZERO, l.offset(orientation, l.mainPart()));
			// La case absente n'est occupée par aucune case : image de (0,1,0) − (0,0,1) hors des décalages.
			assertFalse(offsets.contains(orientation.rotation().apply(0, 1, -1)), orientation + " : case absente libre");
			// Boîte serrée : la boîte des cases présentes est la boîte 1×2×2 tournée (4 cases, dont l'absente).
			int[] box = l.bounds(orientation);
			assertEquals(4, (box[3] - box[0] + 1) * (box[4] - box[1] + 1) * (box[5] - box[2] + 1), orientation + " : boîte");
		}
		// Centre de la boîte (placement seulement) : 1/2 bloc vers l'avant et vers le haut depuis le centre du siège.
		Vector3d center = l.center(ShapeOrientation.NORTH_UP);
		assertEquals(0.5, center.x, 1e-9);
		assertEquals(1.0, center.y, 1e-9);
		assertEquals(0.0, center.z, 1e-9);
	}

	/**
	 * Définitions creuses de {@link MultiCellSpecs} : aucune. Le cockpit, prévu en L au lot 1, est une boîte pleine de 1 × 2 × 3
	 * (6 cases) depuis la décision finale du joueur du 2026-11-12 (pare-brise à 45° au-dessus du nez, masse opaque à l'arrière) ; le L
	 * reste le cas d'essai de {@link #cockpitL()}, et {@code COCKPIT} est vérifié avec les définitions pleines ({@link #CELL_VALUES}).
	 */
	private static final Set<String> HOLLOW_SPECS = Set.of();

	/**
	 * Non-régression (lot 1) : les définitions pleines de {@link MultiCellSpecs} gardent les indices de la formule dense
	 * {@code x + sx·(y + sy·z)} d'avant les empreintes creuses (aucun état de bloc existant ne change) ; seules celles de
	 * {@link #HOLLOW_SPECS} sont creuses.
	 */
	@Test
	void everyDeclaredSpecKeepsTheDenseIndices() throws IllegalAccessException {
		int specs = 0;
		for (java.lang.reflect.Field field : MultiCellSpecs.class.getFields()) {
			if (field.getType() != MultiCellSpec.class || !java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
				continue;
			}
			specs++;
			Footprint footprint = ((MultiCellSpec) field.get(null)).footprint();
			assertEquals(HOLLOW_SPECS.contains(field.getName()), footprint.hollow(), field.getName() + " : creuse ?");
			if (footprint.hollow()) {
				continue;
			}
			int sx = footprint.sizeX();
			int sy = footprint.sizeY();
			int sz = footprint.sizeZ();
			assertEquals(0L, footprint.absentMask(), field.getName());
			assertEquals(sx * sy * sz, footprint.parts(), field.getName());
			for (int z = 0; z < sz; z++) {
				for (int y = 0; y < sy; y++) {
					for (int x = 0; x < sx; x++) {
						int dense = x + sx * (y + sy * z);
						assertTrue(footprint.inside(x, y, z), field.getName());
						assertEquals(dense, footprint.part(x, y, z), field.getName() + " (" + x + ", " + y + ", " + z + ")");
						assertEquals(x, footprint.x(dense), field.getName());
						assertEquals(y, footprint.y(dense), field.getName());
						assertEquals(z, footprint.z(dense), field.getName());
					}
				}
			}
		}
		assertTrue(specs >= 14, "définitions relevées dans MultiCellSpecs : " + specs);
	}

	/**
	 * Valeurs attendues d'une définition, par indice de case : {@code ports} = masques de port non nuls ({@code "indice=masque"},
	 * séparés par des espaces ; bits par {@code Direction#ordinal}), {@code light} et {@code visual} = un caractère par case
	 * ({@code 1} : vrai).
	 */
	private record CellValues(int parts, String ports, String light, String visual) {
		static CellValues uniform(int parts, String ports) {
			return new CellValues(parts, ports, "1".repeat(parts), "1".repeat(parts));
		}
	}

	/**
	 * Relevé de {@code portMask}, {@code lightPassing} et {@code visualCell} par indice dense sur le code d'<b>avant</b> le lot 1
	 * (commit {@code 14d5cab6}, programme de relevé compilé contre ses sources), identique au code d'après : relecture du lot 1, M3.
	 * {@code COCKPIT} (lot 3, boîte pleine 1×2×3) est venu ensuite : indice = y + 2·z, siège (0,0,1) = indice 2 et port dessous (bit 0),
	 * case arrière du bas (0,0,2) = indice 4 et port au dos (bit 3).
	 * {@code CONVEYOR_SORTER} (trieur de convoyeurs) : une case, ports nord (bit 2) et sud (bit 3), lumière passante.
	 * {@code REMOTE_CONTROL} et {@code CAMERA} (fiches 11 et 12) : une case, aucun port, lumière passante.
	 * Successeurs des anciens blocs d'une case ({@code _LxHxP}) : ports calculés à la main depuis la table de INSTALLATION_BLOCS_RELIEF.
	 */
	private static final java.util.Map<String, CellValues> CELL_VALUES = java.util.Map.ofEntries(
		java.util.Map.entry("ASSEMBLER", CellValues.uniform(2, "0=49 1=8")),
		java.util.Map.entry("SURVIVAL_KIT", CellValues.uniform(1, "0=48")),
		java.util.Map.entry("BATTERY", CellValues.uniform(1, "")),
		java.util.Map.entry("ADVANCED_BATTERY", CellValues.uniform(8, "")),
		java.util.Map.entry("ATMOSPHERIC_THRUSTER", CellValues.uniform(2, "")),
		java.util.Map.entry("LARGE_ATMOSPHERIC_THRUSTER", CellValues.uniform(16, "")),
		java.util.Map.entry("LARGE_ION_THRUSTER", CellValues.uniform(24, "")),
		java.util.Map.entry("ION_THRUSTER", CellValues.uniform(2, "")),
		java.util.Map.entry("HYDROGEN_THRUSTER", CellValues.uniform(2, "1=59")),
		java.util.Map.entry("LARGE_HYDROGEN_THRUSTER", CellValues.uniform(48, "36=16 37=9 39=32 45=2")),
		java.util.Map.entry("SMALL_REACTOR", CellValues.uniform(8, "1=32 4=8")),
		java.util.Map.entry("LARGE_REACTOR", new CellValues(27, "11=32 19=8", "1".repeat(27), "000111000000101000000111000")),
		java.util.Map.entry("REFINERY", CellValues.uniform(16, "1=4 8=8 9=1 14=2")),
		java.util.Map.entry("TEST_FOOTPRINT", new CellValues(24, "0=4 20=8 23=2", "01" + "0".repeat(22), "1".repeat(24))),
		java.util.Map.entry("COCKPIT", CellValues.uniform(6, "2=1 4=8")),
		java.util.Map.entry("CONVEYOR_SORTER", CellValues.uniform(1, "0=12")),
		java.util.Map.entry("REMOTE_CONTROL", CellValues.uniform(1, "")),
		java.util.Map.entry("CAMERA", CellValues.uniform(1, "")),
		java.util.Map.entry("GAS_TANK_1X2X1", CellValues.uniform(2, "0=9 1=2")),
		java.util.Map.entry("OXYGEN_HYDROGEN_GENERATOR_1X2X1", CellValues.uniform(2, "0=9 1=8")),
		java.util.Map.entry("HYDROGEN_ENGINE_1X1X2", CellValues.uniform(2, "0=49 1=8")),
		java.util.Map.entry("SOLAR_PANEL_4X2X1", CellValues.uniform(8, "")),
		java.util.Map.entry("LARGE_CARGO_CONTAINER_3X3X3", CellValues.uniform(27, "10=1 12=16 14=32 16=2 22=8")),
		java.util.Map.entry("MEDICAL_ROOM_2X1X2", CellValues.uniform(4, "2=8 3=8")),
		java.util.Map.entry("BEACON_1X2X1", CellValues.uniform(2, "")),
		java.util.Map.entry("ANTENNA_1X6X2", CellValues.uniform(12, "")),
		java.util.Map.entry("SHIP_DRILL_1X1X3", CellValues.uniform(3, "2=59")),
		java.util.Map.entry("SHIP_WELDER_1X1X2", CellValues.uniform(2, "1=59")),
		java.util.Map.entry("SHIP_GRINDER_1X1X2", CellValues.uniform(2, "1=59")),
		java.util.Map.entry("MISSILE_LAUNCHER_1X1X2", CellValues.uniform(2, "1=59")),
		java.util.Map.entry("TURRET_3X3X3", CellValues.uniform(27, "9=16 10=1 11=32 19=8")),
		java.util.Map.entry("LANDING_GEAR_1X3X2", CellValues.uniform(6, "")),
		java.util.Map.entry("PISTON_1X1X2", CellValues.uniform(2, "1=8")),
		java.util.Map.entry("SCREEN_1X1", CellValues.uniform(1, "")),
		java.util.Map.entry("SCREEN_2X1", CellValues.uniform(2, "")),
		java.util.Map.entry("SCREEN_3X2", CellValues.uniform(6, "")));

	/**
	 * Non-régression (relecture du lot 1, M3) : ports, passage de la lumière et cases visuelles de chaque définition pleine de
	 * {@link MultiCellSpecs}, par indice dense, sont ceux d'avant les empreintes creuses. Une définition nouvelle doit être ajoutée
	 * à {@link #CELL_VALUES}.
	 */
	@Test
	void everyDeclaredSpecKeepsItsPortsLightAndVisualCells() throws IllegalAccessException {
		Set<String> seen = new HashSet<>();
		for (java.lang.reflect.Field field : MultiCellSpecs.class.getFields()) {
			if (field.getType() != MultiCellSpec.class || !java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
				continue;
			}
			String name = field.getName();
			MultiCellSpec spec = (MultiCellSpec) field.get(null);
			CellValues expected = CELL_VALUES.get(name);
			assertTrue(expected != null, name + " : valeurs attendues à ajouter à CELL_VALUES");
			seen.add(name);
			assertEquals(expected.parts(), spec.parts(), name + " : cases");
			java.util.Map<Integer, Integer> ports = new java.util.HashMap<>();
			for (String entry : expected.ports().split(" ")) {
				if (!entry.isEmpty()) {
					String[] pair = entry.split("=");
					ports.put(Integer.parseInt(pair[0]), Integer.parseInt(pair[1]));
				}
			}
			for (int part = 0; part < spec.parts(); part++) {
				assertEquals(ports.getOrDefault(part, 0), spec.portMask(part), name + " : portMask(" + part + ")");
				assertEquals(expected.light().charAt(part) == '1', spec.lightPassing(part), name + " : lightPassing(" + part + ")");
				assertEquals(expected.visual().charAt(part) == '1', spec.visualCell(part), name + " : visualCell(" + part + ")");
			}
		}
		assertEquals(CELL_VALUES.keySet(), seen, "définitions attendues et déclarées");
	}

	static int mask(Direction... directions) {
		int mask = 0;
		for (Direction direction : directions) {
			mask |= 1 << direction.ordinal();
		}
		return mask;
	}
}
