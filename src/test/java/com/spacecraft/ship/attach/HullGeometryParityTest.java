package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Parité au bit près des chemins sans allocation du garde des coques (coût, docs/P3_DESIGN.md §20.2) avec ceux d'avant :
 * {@link ShipLocalCollider#forEachParts} rend les blocs et les parties de {@link ShipLocalCollider#forEachShape} suivi de
 * {@code toAabbs}, dans le même ordre, avec le même arrêt ; {@link SweptObb} sans ses axes séparateurs en double donne les mêmes
 * recouvrements et les mêmes contacts que le test sur les 15 axes, et ses parties les mêmes que ses formes.
 */
class HullGeometryParityTest {
	private static BlockState[] palette;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		palette = new BlockState[] {Blocks.STONE.defaultBlockState(), Blocks.STONE_SLAB.defaultBlockState(), Blocks.OAK_FENCE.defaultBlockState(),
			Blocks.OAK_STAIRS.defaultBlockState(), Blocks.GLASS_PANE.defaultBlockState(), Blocks.COBBLESTONE_WALL.defaultBlockState(),
			Blocks.OAK_TRAPDOOR.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState()};
	}

	private static ShipBlockStorage scene(Random random) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int i = 0; i < 60; i++) {
			storage.setBlockState(new BlockPos(random.nextInt(10) - 5, random.nextInt(10) - 5, random.nextInt(10) - 5),
				palette[random.nextInt(palette.length)]);
		}
		return storage;
	}

	private static AABB area(Random random) {
		double x = random.nextDouble() * 8 - 4;
		double y = random.nextDouble() * 8 - 4;
		double z = random.nextDouble() * 8 - 4;
		return new AABB(x, y, z, x + random.nextDouble() * 3, y + random.nextDouble() * 3, z + random.nextDouble() * 3);
	}

	/** Blocs et parties visités, au plus {@code limit} blocs (arrêt du parcours au suivant), par l'ancien chemin. */
	private static List<String> viaShapes(ShipBlockStorage storage, AABB area, int limit) {
		List<String> out = new ArrayList<>();
		ShipLocalCollider.forEachShape(storage, area, (pos, state, shape) -> {
			if (out.size() == limit) {
				return false;
			}
			StringBuilder line = new StringBuilder(pos.toShortString()).append(' ').append(state);
			for (AABB part : shape.toAabbs()) {
				line.append(' ').append(Double.doubleToRawLongBits(part.minX)).append(',').append(Double.doubleToRawLongBits(part.minY)).append(',')
					.append(Double.doubleToRawLongBits(part.minZ)).append(',').append(Double.doubleToRawLongBits(part.maxX)).append(',')
					.append(Double.doubleToRawLongBits(part.maxY)).append(',').append(Double.doubleToRawLongBits(part.maxZ));
			}
			out.add(line.toString());
			return true;
		});
		return out;
	}

	/** La même chose par le nouveau chemin. */
	private static List<String> viaParts(ShipBlockStorage storage, AABB area, int limit) {
		List<String> out = new ArrayList<>();
		ShipLocalCollider.forEachParts(storage, area, (pos, state, parts, count) -> {
			if (out.size() == limit) {
				return false;
			}
			StringBuilder line = new StringBuilder(pos.toShortString()).append(' ').append(state);
			for (int i = 0; i < 6 * count; i += 6) {
				line.append(' ').append(Double.doubleToRawLongBits(parts[i])).append(',').append(Double.doubleToRawLongBits(parts[i + 1])).append(',')
					.append(Double.doubleToRawLongBits(parts[i + 2])).append(',').append(Double.doubleToRawLongBits(parts[i + 3])).append(',')
					.append(Double.doubleToRawLongBits(parts[i + 4])).append(',').append(Double.doubleToRawLongBits(parts[i + 5]));
			}
			out.add(line.toString());
			return true;
		});
		return out;
	}

	@Test
	void partsVisitTheSameBlocksAndBoxesAsShapes() {
		Random random = new Random(20261221);
		int visited = 0;
		for (int scene = 0; scene < 300; scene++) {
			ShipBlockStorage storage = scene(random);
			for (int query = 0; query < 10; query++) {
				AABB area = area(random);
				List<String> expected = viaShapes(storage, area, Integer.MAX_VALUE);
				assertEquals(expected, viaParts(storage, area, Integer.MAX_VALUE), "scène " + scene + ", zone " + area);
				int limit = expected.isEmpty() ? 0 : random.nextInt(expected.size());
				assertEquals(viaShapes(storage, area, limit), viaParts(storage, area, limit), "arrêt après " + limit + " blocs");
				visited += expected.size();
			}
		}
		assertTrue(visited > 1_000, "trop peu de blocs visités : " + visited);
	}

	@Test
	void partsKeepTheIntersectionRuleOfAabb() {
		Random random = new Random(7);
		double[] parts = new double[6];
		for (int i = 0; i < 10_000; i++) {
			AABB part = area(random);
			AABB box = area(random);
			parts[0] = part.minX;
			parts[1] = part.minY;
			parts[2] = part.minZ;
			parts[3] = part.maxX;
			parts[4] = part.maxY;
			parts[5] = part.maxZ;
			assertEquals(part.intersects(box), ShipLocalCollider.intersects(parts, 0, box));
		}
		// Contact de surface : exclu des deux côtés.
		AABB a = new AABB(0, 0, 0, 1, 1, 1);
		double[] touching = {1, 0, 0, 2, 1, 1};
		assertEquals(a.intersects(new AABB(1, 0, 0, 2, 1, 1)), ShipLocalCollider.intersects(touching, 0, a));
	}

	// --- SweptObb ------------------------------------------------------------------------------------------------------

	/** Axes d'une boîte orientée : sans rotation, quarts de tour, lacet seul, rotations quelconques. */
	private static Vec3[] axes(Random random, int kind) {
		Quaterniond rotation = switch (kind) {
			case 0 -> new Quaterniond();
			case 1 -> new Quaterniond().rotateY(Math.PI / 2 * random.nextInt(4)).rotateX(Math.PI / 2 * random.nextInt(4));
			case 2 -> new Quaterniond().rotateY(random.nextDouble() * Math.PI * 2);
			default -> new Quaterniond().rotateXYZ(random.nextDouble() * 7, random.nextDouble() * 7, random.nextDouble() * 7);
		};
		Vec3[] axes = new Vec3[3];
		Vector3d[] units = {new Vector3d(1, 0, 0), new Vector3d(0, 1, 0), new Vector3d(0, 0, 1)};
		for (int i = 0; i < 3; i++) {
			Vector3d v = rotation.transform(units[i]);
			axes[i] = new Vec3(v.x, v.y, v.z);
		}
		return axes;
	}

	/** Axes séparateurs du test d'avant : les 15, seuls les produits d'axes parallèles retirés. */
	private static Vec3[] allAxes(Vec3[] axes) {
		Vec3[] shape = {new Vec3(1, 0, 0), new Vec3(0, 1, 0), new Vec3(0, 0, 1)};
		Vec3[] out = new Vec3[15];
		int n = 0;
		for (Vec3 a : shape) {
			out[n++] = a;
		}
		for (Vec3 a : axes) {
			out[n++] = a;
		}
		for (Vec3 a : shape) {
			for (Vec3 b : axes) {
				Vec3 cross = a.cross(b);
				out[n++] = cross.lengthSqr() < 1.0E-12 ? null : cross;
			}
		}
		return out;
	}

	private static double radius(Vec3 axis, Vec3[] axes, double[] half, double ex, double ey, double ez) {
		double r = Math.abs(axis.x) * ex + Math.abs(axis.y) * ey + Math.abs(axis.z) * ez;
		for (int i = 0; i < 3; i++) {
			r += Math.abs(axis.dot(axes[i])) * half[i];
		}
		return r;
	}

	/** Recouvrement par le test d'avant (15 axes). */
	private static boolean overlapsBefore(Vec3 center, Vec3[] axes, double[] half, double x0, double y0, double z0, double x1, double y1,
		double z1) {
		Vec3 offset = center.subtract((x0 + x1) / 2.0, (y0 + y1) / 2.0, (z0 + z1) / 2.0);
		for (Vec3 axis : allAxes(axes)) {
			if (axis != null && !(Math.abs(axis.dot(offset)) < radius(axis, axes, half, (x1 - x0) / 2.0, (y1 - y0) / 2.0, (z1 - z0) / 2.0))) {
				return false;
			}
		}
		return true;
	}

	/** Entrée par le test d'avant (15 axes). */
	private static double entryBefore(Vec3 center, Vec3[] axes, double[] half, Vec3 delta, double x0, double y0, double z0, double x1,
		double y1, double z1) {
		Vec3 offset = center.subtract((x0 + x1) / 2.0, (y0 + y1) / 2.0, (z0 + z1) / 2.0);
		double enter = Double.NEGATIVE_INFINITY;
		double exit = Double.POSITIVE_INFINITY;
		for (Vec3 axis : allAxes(axes)) {
			if (axis == null) {
				continue;
			}
			double r = radius(axis, axes, half, (x1 - x0) / 2.0, (y1 - y0) / 2.0, (z1 - z0) / 2.0);
			double p = axis.dot(offset);
			double v = axis.dot(delta);
			if (v == 0.0) {
				if (!(Math.abs(p) < r)) {
					return SweptContact.NONE;
				}
				continue;
			}
			double a = (-r - p) / v;
			double b = (r - p) / v;
			enter = Math.max(enter, Math.min(a, b));
			exit = Math.min(exit, Math.max(a, b));
			if (!(enter < exit)) {
				return SweptContact.NONE;
			}
		}
		if (!(enter < 1.0) || !(exit > 0.0)) {
			return SweptContact.NONE;
		}
		return Math.max(enter, 0.0);
	}

	@Test
	void dedupedAxesGiveTheSameOverlapsAndContacts() {
		Random random = new Random(42);
		int contacts = 0;
		int overlaps = 0;
		for (int i = 0; i < 40_000; i++) {
			int kind = i % 4;
			Vec3[] axes = axes(random, kind);
			double[] half = {0.3, 0.9, 0.3};
			// Centres et parties sur la grille des blocs aussi : les égalités exactes y sont fréquentes.
			boolean grid = random.nextBoolean();
			Vec3 center = grid ? new Vec3(random.nextInt(5) - 2 + 0.5, random.nextInt(5) - 2 + 0.9, random.nextInt(5) - 2 + 0.5)
				: new Vec3(random.nextDouble() * 4 - 2, random.nextDouble() * 4 - 2, random.nextDouble() * 4 - 2);
			double x0 = grid ? random.nextInt(4) - 2 : random.nextDouble() * 4 - 2;
			double y0 = grid ? random.nextInt(4) - 2 : random.nextDouble() * 4 - 2;
			double z0 = grid ? random.nextInt(4) - 2 : random.nextDouble() * 4 - 2;
			double x1 = x0 + (grid ? 1.0 : random.nextDouble() + 0.05);
			double y1 = y0 + (grid ? (random.nextBoolean() ? 1.0 : 0.5) : random.nextDouble() + 0.05);
			double z1 = z0 + (grid ? 1.0 : random.nextDouble() + 0.05);
			Vec3 delta = switch (random.nextInt(4)) {
				case 0 -> new Vec3(random.nextInt(3) - 1, 0.0, 0.0);
				case 1 -> new Vec3(0.0, random.nextDouble() * 2 - 1, 0.0);
				case 2 -> Vec3.ZERO;
				default -> new Vec3(random.nextGaussian(), random.nextGaussian(), random.nextGaussian());
			};
			SweptObb.Obb box = new SweptObb.Obb(center, axes, half);
			boolean expectedOverlap = overlapsBefore(center, axes, half, x0, y0, z0, x1, y1, z1);
			assertEquals(expectedOverlap, box.overlaps(x0, y0, z0, x1, y1, z1), "recouvrement, essai " + i);
			overlaps += expectedOverlap ? 1 : 0;
			// Contact : une boîte de départ ailleurs (rien d'ignoré), la boîte balayée ici.
			SweptObb.Obb far = new SweptObb.Obb(center.add(100.0, 100.0, 100.0), axes, half);
			SweptObb sweep = new SweptObb(far, box, delta);
			double[] parts = {x0, y0, z0, x1, y1, z1};
			sweep.accept(parts, 1);
			double expected = entryBefore(center, axes, half, delta, x0, y0, z0, x1, y1, z1);
			assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(sweep.first()), "contact, essai " + i);
			contacts += expected <= 1.0 ? 1 : 0;
			// Parties et forme : le même contact.
			SweptObb byShape = new SweptObb(far, box, delta);
			byShape.accept(Shapes.create(x0, y0, z0, x1, y1, z1));
			assertEquals(Double.doubleToRawLongBits(byShape.first()), Double.doubleToRawLongBits(sweep.first()), "forme, essai " + i);
		}
		assertTrue(overlaps > 1_000 && contacts > 1_000, "trop peu de cas : " + overlaps + " recouvrements, " + contacts + " contacts");
	}

	@Test
	void partsOfAShapeMatchItsBoxes() {
		Random random = new Random(3);
		for (int i = 0; i < 2_000; i++) {
			Vec3[] axes = axes(random, i % 4);
			SweptObb.Obb box = new SweptObb.Obb(new Vec3(random.nextDouble(), random.nextDouble() + 0.5, random.nextDouble()), axes,
				new double[] {0.3, 0.9, 0.3});
			BlockState state = palette[random.nextInt(palette.length)];
			BlockPos pos = new BlockPos(random.nextInt(3) - 1, random.nextInt(3) - 1, random.nextInt(3) - 1);
			VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos, CollisionContext.empty()).move(pos);
			List<AABB> boxes = shape.toAabbs();
			double[] parts = new double[6 * boxes.size()];
			for (int k = 0; k < boxes.size(); k++) {
				AABB b = boxes.get(k);
				double[] values = {b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ};
				System.arraycopy(values, 0, parts, 6 * k, 6);
			}
			assertEquals(box.overlaps(shape), box.overlaps(parts, boxes.size()), "essai " + i);
		}
	}
}
