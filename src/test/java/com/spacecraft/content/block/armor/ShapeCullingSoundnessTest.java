package com.spacecraft.content.block.armor;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeProfiles;
import com.spacecraft.content.block.armor.shape.ShapeVoxels;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Masquage sûr (ARMOR_SHAPES_DESIGN §3, décision 3, risque 2 ; corrections après revue, point 3) : on rejoue
 * {@code Block.shouldRenderFace} (voisin plein → {@code skipRendering} exact entre nos formes → face vide → test approché
 * {@code joinIsNotEmpty(…, ONLY_FIRST)} sur les tranches d'occlusion) pour toutes nos formes et orientations, face {@code d}
 * contre face {@code −d}, contre nos formes et contre <b>tous</b> les états de {@code Block.BLOCK_STATE_REGISTRY} (regroupés par
 * leurs six tranches d'occlusion : chemin de terre, terre labourée, neige à sept couches, dalles, escaliers…), dans les deux
 * sens. Toute face masquée doit être recouverte par la face exacte du voisin (aucun trou), et deux de nos formes à profils
 * couvrants sont bien masquées (complétude).
 */
class ShapeCullingSoundnessTest {
	/** Grille de points d'essai décalée : aucun point sur une arête du catalogue (multiples de 1/2, pentes 1 et 2). */
	private static final int GRID = 50;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Un côté de la paire : une de nos formes orientée (palier opaque), ou un état vanilla (ses tranches d'occlusion). */
	private static final class Side {
		final String name;
		final @Nullable ArmorShape shape;
		final @Nullable ShapeOrientation orientation;
		final VoxelShape[] faces = new VoxelShape[6];
		/** État vanilla : rectangles plans (u0, v0, u1, v1) de chaque tranche ; null pour nos formes. */
		final double[][][] rects;

		Side(String name, ArmorShape shape, ShapeOrientation orientation) {
			this.name = name;
			this.shape = shape;
			this.orientation = orientation;
			this.rects = null;
			for (Direction direction : Direction.values()) {
				faces[direction.ordinal()] = ShapeVoxels.occlusion(shape, orientation).getFaceShape(direction);
			}
		}

		Side(String name, BlockState vanilla) {
			this.name = name;
			this.shape = null;
			this.orientation = null;
			this.rects = new double[6][][];
			for (Direction direction : Direction.values()) {
				VoxelShape face = vanilla.getFaceOcclusionShape(direction);
				faces[direction.ordinal()] = face;
				List<AABB> boxes = face.toAabbs();
				double[][] list = new double[boxes.size()][];
				for (int i = 0; i < boxes.size(); i++) {
					AABB box = boxes.get(i);
					double[] min = ShapeProfiles.planar(new double[] {box.minX, box.minY, box.minZ}, direction.getAxis());
					double[] max = ShapeProfiles.planar(new double[] {box.maxX, box.maxY, box.maxZ}, direction.getAxis());
					list[i] = new double[] {min[0], min[1], max[0], max[1]};
				}
				rects[direction.ordinal()] = list;
			}
		}

		boolean ours() {
			return shape != null;
		}

		int profile(Direction direction) {
			return ShapeProfiles.profile(shape, orientation, direction);
		}

		/** Le point plan (u, v) est-il sur la face exacte de ce côté (tranche d'occlusion pour un état vanilla) ? */
		boolean exactContains(Direction direction, double u, double v) {
			if (rects != null) {
				for (double[] r : rects[direction.ordinal()]) {
					if (u >= r[0] && u <= r[2] && v >= r[1] && v <= r[3]) {
						return true;
					}
				}
				return false;
			}
			int profile = profile(direction);
			return profile != ShapeProfiles.NONE && ShapeProfiles.inside(ShapeProfiles.polygon(profile), u, v);
		}

		boolean hasFace(Direction direction) {
			return ours() ? profile(direction) != ShapeProfiles.NONE : !faces[direction.ordinal()].isEmpty();
		}
	}

	private static List<Side> shapes() {
		List<Side> sides = new ArrayList<>();
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : shape.canonicalOrientations()) {
				sides.add(new Side(shape + "/" + orientation.getSerializedName(), shape, orientation));
			}
		}
		return sides;
	}

	/** Tous les états vanilla, un représentant par sextuplet de tranches d'occlusion (identités des formes, mises en cache). */
	private static List<Side> vanilla() {
		Map<List<VoxelShape>, BlockState> distinct = new LinkedHashMap<>();
		for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
			List<VoxelShape> key = new ArrayList<>(6);
			for (Direction direction : Direction.values()) {
				key.add(state.getFaceOcclusionShape(direction));
			}
			distinct.putIfAbsent(new IdentityList(key), state);
		}
		List<Side> sides = new ArrayList<>();
		for (BlockState state : distinct.values()) {
			sides.add(new Side(state.toString(), state));
		}
		return sides;
	}

	/** Liste comparée par identité de ses éléments (les tranches vanilla sont partagées). */
	private static final class IdentityList extends ArrayList<VoxelShape> {
		IdentityList(List<VoxelShape> elements) {
			super(elements);
		}

		@Override
		public boolean equals(Object other) {
			if (!(other instanceof IdentityList list) || list.size() != size()) {
				return false;
			}
			for (int i = 0; i < size(); i++) {
				if (get(i) != list.get(i)) {
					return false;
				}
			}
			return true;
		}

		@Override
		public int hashCode() {
			int hash = 1;
			for (VoxelShape shape : this) {
				hash = 31 * hash + System.identityHashCode(shape);
			}
			return hash;
		}
	}

	/** {@code Block.shouldRenderFace(state, voisin, d)} rejoué : vrai si la face de {@code self} est dessinée. */
	private static boolean shouldRender(Side self, Side neighbor, Direction direction, Map<VoxelShape, Map<VoxelShape, Boolean>> joins) {
		VoxelShape occluder = neighbor.faces[direction.getOpposite().ordinal()];
		if (occluder == Shapes.block()) {
			return false;
		}
		if (self.ours() && neighbor.ours()) {
			int mine = self.profile(direction);
			if (mine != ShapeProfiles.NONE && ShapeProfiles.covers(neighbor.profile(direction.getOpposite()), mine)) {
				return false;
			}
		}
		if (occluder.isEmpty()) {
			return true;
		}
		VoxelShape shape = self.faces[direction.ordinal()];
		if (shape.isEmpty()) {
			return true;
		}
		return joins.computeIfAbsent(shape, key -> new IdentityHashMap<>())
			.computeIfAbsent(occluder, key -> Shapes.joinIsNotEmpty(shape, occluder, BooleanOp.ONLY_FIRST));
	}

	/** Point de la face exacte de {@code self} non recouvert par celle du voisin, ou null. */
	private static double @Nullable [] hole(Side self, Side neighbor, Direction direction) {
		if (neighbor.faces[direction.getOpposite().ordinal()] == Shapes.block()) {
			return null;
		}
		for (int i = 0; i < GRID; i++) {
			for (int j = 0; j < GRID; j++) {
				double u = (i + 0.37) / GRID;
				double v = (j + 0.61) / GRID;
				if (self.exactContains(direction, u, v) && !neighbor.exactContains(direction.getOpposite(), u, v)) {
					return new double[] {u, v};
				}
			}
		}
		return null;
	}

	@Test
	void maskedFacesAreAlwaysCoveredByTheExactNeighbourFace() {
		List<Side> ours = shapes();
		List<Side> others = vanilla();
		Map<VoxelShape, Map<VoxelShape, Boolean>> joins = new IdentityHashMap<>();
		List<String> holes = new ArrayList<>();
		int[] masked = {0};
		int[] pairs = {0};
		for (Side self : ours) {
			for (List<Side> group : List.of(ours, others)) {
				for (Side neighbor : group) {
					check(self, neighbor, joins, holes, masked, pairs);
					if (!neighbor.ours()) {
						check(neighbor, self, joins, holes, masked, pairs);
					}
				}
			}
		}
		assertTrue(others.size() > 100, "trop peu d'états vanilla distincts : " + others.size());
		assertTrue(holes.isEmpty(), "faces masquées à tort (" + masked[0] + " masquées sur " + pairs[0] + ", " + others.size()
			+ " jeux de tranches vanilla) : " + holes);
	}

	private static void check(Side self, Side neighbor, Map<VoxelShape, Map<VoxelShape, Boolean>> joins, List<String> holes, int[] masked, int[] pairs) {
		for (Direction direction : Direction.values()) {
			if (!self.hasFace(direction)) {
				continue;
			}
			pairs[0]++;
			if (shouldRender(self, neighbor, direction, joins)) {
				continue;
			}
			masked[0]++;
			double[] hole = hole(self, neighbor, direction);
			if (hole != null && holes.size() < 20) {
				holes.add(self.name + " " + direction + " contre " + neighbor.name + " : trou en " + hole[0] + "," + hole[1]);
			}
		}
	}

	/** Complétude : deux de nos formes dont le profil exact du voisin couvre le nôtre sont masquées, faces partielles comprises. */
	@Test
	void coveredFacesBetweenShapesAreMasked() {
		List<Side> ours = shapes();
		Map<VoxelShape, Map<VoxelShape, Boolean>> joins = new IdentityHashMap<>();
		int partialMasked = 0;
		for (Side self : ours) {
			for (Side neighbor : ours) {
				for (Direction direction : Direction.values()) {
					int mine = self.profile(direction);
					if (mine == ShapeProfiles.NONE || !ShapeProfiles.covers(neighbor.profile(direction.getOpposite()), mine)) {
						continue;
					}
					assertTrue(!shouldRender(self, neighbor, direction, joins), self.name + " " + direction + " contre " + neighbor.name + " : non masquée");
					if (mine != ShapeProfiles.FULL) {
						partialMasked++;
					}
				}
			}
		}
		assertTrue(partialMasked > 0, "aucune face partielle masquée entre formes");
	}
}
