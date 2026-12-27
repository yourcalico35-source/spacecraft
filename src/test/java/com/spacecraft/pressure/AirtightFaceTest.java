package com.spacecraft.pressure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeProfiles;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Union de deux demi-faces (P7_DESIGN §3.3), tous les couples. La vérité est recalculée autrement : une grille fine de points juste
 * sous la face, chacun cherché dans le <b>volume</b> du bloc (corps convexes d'une forme, boîtes de collision d'un bloc vanilla),
 * sans passer par les polygones de face. Un passage est fermé si chaque point est dans l'un des deux blocs.
 */
class AirtightFaceTest {
	/** Points par côté ; décalés du centre des mailles pour ne tomber sur aucune arête (moitiés, diagonales, tiers). */
	private static final int GRID = 32;
	private static final double OFFSET_U = 0.37;
	private static final double OFFSET_V = 0.59;
	/** Profondeur des points sous la face. */
	private static final double DEPTH = 1.0e-6;
	private static final int WORDS = GRID * GRID / Long.SIZE;

	/** Une face d'un bloc : son profil d'étanchéité, et les points de la grille que son volume bouche. */
	private record Side(String name, AirtightProfile profile, long[] solid) {
	}

	private interface Solid {
		boolean contains(double x, double y, double z);
	}

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static long[] sample(Solid solid, Direction direction) {
		long[] bits = new long[WORDS];
		double depth = direction.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1.0 - DEPTH : DEPTH;
		for (int i = 0; i < GRID; i++) {
			for (int j = 0; j < GRID; j++) {
				double u = (i + OFFSET_U) / GRID;
				double v = (j + OFFSET_V) / GRID;
				boolean inside = switch (direction.getAxis()) {
					case X -> solid.contains(depth, u, v);
					case Y -> solid.contains(u, depth, v);
					case Z -> solid.contains(u, v, depth);
				};
				if (inside) {
					int index = i * GRID + j;
					bits[index / Long.SIZE] |= 1L << (index % Long.SIZE);
				}
			}
		}
		return bits;
	}

	private static boolean covered(long[] first, long[] second) {
		for (int i = 0; i < WORDS; i++) {
			if ((first[i] | second[i]) != -1L) {
				return false;
			}
		}
		return true;
	}

	/** Profil d'une forme, comme {@code ArmorShapeBlock} le déclare (nos blocs ne sont pas dans les registres gelés de JUnit). */
	private static AirtightProfile profile(ArmorShape shape, ShapeOrientation orientation) {
		AirtightFace[] faces = new AirtightFace[Direction.values().length];
		boolean partial = false;
		for (Direction direction : Direction.values()) {
			int id = ShapeProfiles.profile(shape, orientation, direction);
			if (id != ShapeProfiles.NONE && id != ShapeProfiles.FULL) {
				faces[direction.get3DDataValue()] = AirtightFace.of(ShapeProfiles.polygon(id));
				partial = true;
			}
		}
		return Airtightness.intern(ShapeProfiles.fullFaceMask(shape, orientation), partial ? faces : null);
	}

	/** Les 12 formes dans leurs 24 orientations, vues par la face {@code direction}. */
	private static List<Side> shapeSides(Direction direction) {
		List<Side> sides = new ArrayList<>();
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				ShapeGeometry geometry = shape.geometry(orientation);
				sides.add(new Side(shape + " " + orientation + " " + direction, profile(shape, orientation),
					sample((x, y, z) -> geometry.contains(x, y, z, 0.0), direction)));
			}
		}
		return sides;
	}

	/** Tous les états de dalle et d'escalier, vus par la face {@code direction}. */
	private static List<Side> vanillaSides(Direction direction) {
		List<Side> sides = new ArrayList<>();
		for (Block block : List.of(Blocks.STONE_SLAB, Blocks.STONE_STAIRS)) {
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				List<AABB> boxes = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs();
				sides.add(new Side(state + " " + direction, Airtightness.profile(state),
					sample((x, y, z) -> boxes.stream().anyMatch(box -> box.contains(x, y, z)), direction)));
			}
		}
		return sides;
	}

	/** Chaque couple répond comme les points, dans les deux sens ; renvoie {couples, couples fermés, fermés par la seule union}. */
	private static int[] compare(List<Side> firsts, Direction direction, List<Side> seconds) {
		int pairs = 0;
		int closed = 0;
		int union = 0;
		for (Side first : firsts) {
			for (Side second : seconds) {
				boolean expected = covered(first.solid(), second.solid());
				boolean actual = Airtightness.passageClosed(first.profile(), direction, second.profile());
				if (actual != expected || Airtightness.passageClosed(second.profile(), direction.getOpposite(), first.profile()) != expected) {
					throw new AssertionError(first.name() + " contre " + second.name() + " : règle " + actual + ", points " + expected);
				}
				pairs++;
				if (expected) {
					closed++;
					if (!first.profile().sealed(direction) && !second.profile().sealed(direction.getOpposite())) {
						union++;
					}
				}
			}
		}
		return new int[] {pairs, closed, union};
	}

	/** Formes contre formes : 288 × 288 couples par direction, armure ou vitre (même géométrie). */
	@Test
	void everyPairOfShapesClosesExactlyWhenNothingIsLeftOpen() {
		int union = 0;
		for (Direction direction : Direction.values()) {
			int[] count = compare(shapeSides(direction), direction, shapeSides(direction.getOpposite()));
			assertEquals(288 * 288, count[0]);
			assertTrue(count[1] < count[0], "tout est fermé");
			union += count[2];
		}
		assertTrue(union > 0, "aucun couple fermé par l'union de deux demi-faces");
	}

	/** Formes contre dalles et escaliers vanilla, dans les six directions. */
	@Test
	void everyShapeAgainstSlabsAndStairs() {
		int union = 0;
		for (Direction direction : Direction.values()) {
			union += compare(shapeSides(direction), direction, vanillaSides(direction.getOpposite()))[2];
		}
		assertTrue(union > 0, "aucun couple fermé par l'union de deux demi-faces");
	}

	/** Dalles et escaliers entre eux : même vérité par points. */
	@Test
	void slabsAndStairsAgainstEachOther() {
		for (Direction direction : Direction.values()) {
			assertTrue(compare(vanillaSides(direction), direction, vanillaSides(direction.getOpposite()))[2] > 0);
		}
	}

	/**
	 * Rien ne change entre blocs vanilla : pour toutes les demi-faces distinctes de tous leurs états, même réponse que
	 * {@code Shapes#faceShapeOccludes}, le test d'avant.
	 */
	@Test
	void vanillaPairsAnswerAsBefore() {
		int pairs = 0;
		int closed = 0;
		for (Direction.Axis axis : Direction.Axis.values()) {
			Map<AirtightFace, VoxelShape> positive = vanillaFaces(Direction.get(Direction.AxisDirection.POSITIVE, axis));
			Map<AirtightFace, VoxelShape> negative = vanillaFaces(Direction.get(Direction.AxisDirection.NEGATIVE, axis));
			for (Map.Entry<AirtightFace, VoxelShape> first : positive.entrySet()) {
				for (Map.Entry<AirtightFace, VoxelShape> second : negative.entrySet()) {
					boolean before = Shapes.faceShapeOccludes(first.getValue(), second.getValue());
					assertEquals(before, first.getKey().closesWith(second.getKey()), () -> axis + " " + first.getKey() + " contre " + second.getKey());
					pairs++;
					closed += before ? 1 : 0;
				}
			}
		}
		assertTrue(pairs > 1000 && closed > 10, pairs + " couples, " + closed + " fermés");
	}

	private static Map<AirtightFace, VoxelShape> vanillaFaces(Direction direction) {
		Map<AirtightFace, VoxelShape> faces = new LinkedHashMap<>();
		for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
			if (state.getBlock().hasDynamicShape()) {
				continue;
			}
			VoxelShape collision = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
			if (collision.isEmpty() || Block.isFaceFull(collision, direction)) {
				continue;
			}
			VoxelShape shape = collision.getFaceShape(direction);
			AirtightFace face = AirtightFace.of(shape, direction.getAxis());
			assertEquals(shape.isEmpty(), face == null, () -> "face de " + state);
			if (face != null) {
				faces.putIfAbsent(face, shape);
			}
		}
		return faces;
	}

	/**
	 * Collision d'un autre mod qui dépasse sa case : la face, bornée à la case, couvre tout à elle seule, donc deux fois la même
	 * ferme aussi, comme avant.
	 */
	@Test
	void anOversizedFaceClosesAgainstItself() {
		VoxelShape shape = Shapes.box(-0.25, 0.0, -0.25, 1.25, 0.5, 1.25);
		assertFalse(Block.isFaceFull(shape, Direction.DOWN), "pas une face pleine pour vanilla");
		VoxelShape bottom = shape.getFaceShape(Direction.DOWN);
		assertTrue(Shapes.faceShapeOccludes(bottom, bottom));
		AirtightFace face = AirtightFace.of(bottom, Direction.Axis.Y);
		assertNotNull(face);
		assertTrue(face.closesWith(face));
	}

	/** Internement par contenu : un demi-bloc couché et une dalle ont le même profil, l'un remplace l'autre sans rien recalculer. */
	@Test
	void sameFacesShareTheirProfile() {
		BlockState slab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
		AirtightProfile half = profile(ArmorShape.HALF_BLOCK, ShapeOrientation.NORTH_UP);
		assertSame(half, profile(ArmorShape.HALF_BLOCK, ShapeOrientation.EAST_UP), "demi-bloc tourné sur sa base");
		assertSame(Airtightness.profile(slab), half, "demi-bloc couché et dalle basse");
		assertFalse(half == profile(ArmorShape.HALF_BLOCK, ShapeOrientation.NORTH_DOWN), "demi-bloc retourné");
		AirtightFace side = half.partialFace(Direction.EAST);
		assertNotNull(side);
		assertFalse(side.closesWith(side), "deux demi-faces du même côté");
		assertTrue(side.closesWith(profile(ArmorShape.HALF_BLOCK, ShapeOrientation.NORTH_DOWN).partialFace(Direction.WEST)));
		BlockState stair = Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.WEST);
		assertSame(side, Airtightness.profile(stair).partialFace(Direction.EAST), "tranche basse d'un escalier");
	}
}
