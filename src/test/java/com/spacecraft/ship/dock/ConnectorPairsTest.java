package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.AABB;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Recherche des connecteurs prêts ({@link ConnectorPairs}, audit de sécurité de la 0.3.0) : exactement les partenaires de la recherche
 * exhaustive d'avant (réécrite ici telle qu'elle était dans {@code DockingService#findReadyPairs}), connecteur par connecteur, sur des
 * dispositions tirées au hasard à graine fixe.
 */
class ConnectorPairsTest {
	/** Seuils du jeu ({@code ShipSettings}). */
	private static final double DISTANCE = 0.5;
	private static final double COS_ANGLE = Math.cos(Math.toRadians(15.0));
	private static final double MAX_SPEED = 1.0;
	private static final double MAX_ANGULAR = 0.2;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Une grille : vaisseau (boîte non nulle) ou monde ; {@code group} : groupe mécanique. */
	private record Body(AABB bounds, ShipTransform pose, Vector3d velocity, Vector3d angular, int group) {
	}

	/** Un connecteur ; {@code free} : fonctionnel et non verrouillé. */
	private record End(Body body, BlockPos pos, Direction facing, boolean free) {
		Vector3d center() {
			return body.pose.localToWorld(new Vector3d(pos.getX() + 0.5 + 0.5 * facing.getStepX(), pos.getY() + 0.5 + 0.5 * facing.getStepY(),
				pos.getZ() + 0.5 + 0.5 * facing.getStepZ()), new Vector3d());
		}

		Vector3d normal() {
			return body.pose.rotation().transform(new Vector3d(facing.getStepX(), facing.getStepY(), facing.getStepZ()));
		}

		Vector3d velocity(Vector3d point) {
			return new Vector3d(body.angular).cross(new Vector3d(point).sub(body.pose.position())).add(body.velocity);
		}
	}

	private static boolean near(End a, End b) {
		if (a.body.bounds != null && b.body.bounds != null) {
			return a.body.bounds.inflate(1.0).intersects(b.body.bounds);
		}
		End ship = a.body.bounds != null ? a : b;
		End world = a.body.bounds != null ? b : a;
		return ship.body.bounds.inflate(1.5).contains(world.pos.getX() + 0.5, world.pos.getY() + 0.5, world.pos.getZ() + 0.5);
	}

	/** Reste de la règle : pas de la même construction, ports face à face, quasi immobiles l'un par rapport à l'autre. */
	private static boolean ready(End a, End b) {
		Vector3d center = a.center();
		return a.body.group != b.body.group && a.normal().dot(b.normal()) <= -COS_ANGLE && a.velocity(center).distance(b.velocity(center)) <= MAX_SPEED
			&& new Vector3d(a.body.angular).sub(b.body.angular).length() <= MAX_ANGULAR;
	}

	/** Recherche d'avant : toutes les paires, dans l'ordre. {@code ties} : partenaires à égale distance rencontrés. */
	private static int[] exhaustive(List<End> ends, double maxDistance, int[] ties) {
		int count = ends.size();
		double[] best = new double[count];
		int[] partner = new int[count];
		Arrays.fill(best, Double.MAX_VALUE);
		Arrays.fill(partner, -1);
		for (int i = 0; i < count; i++) {
			End a = ends.get(i);
			if (!a.free) {
				continue;
			}
			for (int j = i + 1; j < count; j++) {
				End b = ends.get(j);
				if (a.body == b.body || !b.free || !near(a, b)) {
					continue;
				}
				double distance = a.center().distance(b.center());
				if (distance <= maxDistance && ready(a, b)) {
					ties[0] += distance == best[i] || distance == best[j] ? 1 : 0;
					if (distance < best[i]) {
						best[i] = distance;
						partner[i] = j;
					}
					if (distance < best[j]) {
						best[j] = distance;
						partner[j] = i;
					}
				}
			}
		}
		return partner;
	}

	/** Recherche du jeu, avec ses deux élagages comme dans {@code DockingService#findReadyPairs} ; rangs dans {@code ends}. */
	private static int[] pruned(List<End> ends, double maxDistance, int[] sizes) {
		List<Body> ships = new ArrayList<>();
		List<BlockPos> world = new ArrayList<>();
		for (End end : ends) {
			if (end.body.bounds == null) {
				world.add(end.pos);
			} else if (!ships.contains(end.body)) {
				ships.add(end.body);
			}
		}
		List<AABB> bounds = ships.stream().map(Body::bounds).toList();
		boolean[] near = ConnectorPairs.nearShips(bounds, world);
		List<Integer> ranks = new ArrayList<>();
		List<ConnectorPairs.Face> faces = new ArrayList<>();
		for (int i = 0; i < ends.size(); i++) {
			End end = ends.get(i);
			int ship = end.body.bounds == null ? ConnectorPairs.WORLD : ships.indexOf(end.body);
			if (end.free && (ship == ConnectorPairs.WORLD || near[ship])) {
				ranks.add(i);
				faces.add(new ConnectorPairs.Face(ship, end.pos, end.center()));
			}
		}
		sizes[faces.size() <= 16 ? 0 : 1]++;
		int[] match = ConnectorPairs.match(bounds, faces, maxDistance, (a, b) -> {
			assertTrue(a < b, "ordre des faces");
			return ready(ends.get(ranks.get(a)), ends.get(ranks.get(b)));
		});
		int[] partner = new int[ends.size()];
		Arrays.fill(partner, -1);
		for (int i = 0; i < match.length; i++) {
			partner[ranks.get(i)] = match[i] < 0 ? -1 : ranks.get(match[i]);
		}
		return partner;
	}

	/**
	 * Vaisseaux enchevêtrés autour d'une même grille, décalés et tournés autour des limites de capture, vitesses autour des limites elles
	 * aussi ; {@code exact} : décalages d'un quart de bloc sans rotation, où les distances égales sont fréquentes. {@code worldBlocks}
	 * connecteurs du monde au même endroit (sur une grille droite), et un au loin.
	 */
	private static List<End> randomScene(Random random, int ships, int size, double fill, boolean exact, int worldBlocks) {
		List<End> ends = new ArrayList<>();
		BlockPos origin = new BlockPos(random.nextInt(20_000) - 10_000, random.nextInt(200), random.nextInt(20_000) - 10_000);
		boolean tilted = !exact && random.nextBoolean();
		Quaterniond base = tilted ? new Quaterniond().rotateXYZ(random.nextDouble() * 6.0, random.nextDouble() * 6.0, random.nextDouble() * 6.0) : new Quaterniond();
		int groups = 1 + random.nextInt(ships + 3);
		for (int ship = 0; ship < ships; ship++) {
			Vector3d shift;
			Quaterniond rotation = new Quaterniond(base);
			if (exact) {
				shift = new Vector3d(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) - 4).mul(0.25);
			} else {
				Vector3d axis = new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).normalize();
				rotation.mul(AxisRotation.ALL.get(random.nextInt(24)).toQuaternion())
					.mul(new Quaterniond().fromAxisAngleRad(axis, Math.toRadians(random.nextInt(4) == 0 ? random.nextDouble() * 25.0 : random.nextDouble() * 4.0)));
				shift = new Vector3d(random.nextInt(3) - 1, random.nextInt(3) - 1, random.nextInt(3) - 1)
					.add(new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).mul(0.2));
			}
			if (random.nextInt(6) == 0) {
				shift.add(random.nextInt(40) - 20.0, 0.0, 0.0);
			}
			Vector3d position = base.transform(shift, new Vector3d()).add(origin.getX(), origin.getY(), origin.getZ()).add(size * 0.5, size * 0.5, size * 0.5);
			ShipTransform pose = new ShipTransform(position, rotation, new Vector3d(size * 0.5));
			Vector3d velocity = new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).mul(random.nextInt(4) == 0 ? 30.0 : 0.2);
			Vector3d angular = new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).mul(random.nextInt(4) == 0 ? 0.2 : 0.02);
			Body body = new Body(pose.toWorldAabb(0, 0, 0, size, size, size), pose, velocity, angular, random.nextInt(groups));
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(size - 1, size - 1, size - 1))) {
				if (random.nextDouble() < fill) {
					ends.add(new End(body, pos.immutable(), Direction.values()[random.nextInt(6)], random.nextInt(8) != 0));
				}
			}
		}
		if (worldBlocks > 0) {
			Body world = new Body(null, ShipTransform.IDENTITY, new Vector3d(), new Vector3d(), random.nextInt(groups));
			for (int i = 0; i < worldBlocks; i++) {
				BlockPos pos = i == 0 && random.nextBoolean() ? origin.offset(5_000, 0, -5_000)
					: origin.offset(random.nextInt(size + 4) - 2, random.nextInt(size + 4) - 2, random.nextInt(size + 4) - 2);
				ends.add(new End(world, pos, Direction.values()[random.nextInt(6)], random.nextInt(8) != 0));
			}
		}
		return ends;
	}

	/**
	 * 6 000 dispositions de 1 à 6 vaisseaux et de 0 à 40 connecteurs du monde : mêmes partenaires que la recherche exhaustive, y compris à
	 * distance égale (le premier de la liste), pour la distance du jeu, une distance plus grande qu'un bloc et zéro, à peu comme à beaucoup
	 * de connecteurs.
	 */
	@Test
	void sameResultAsTheExhaustiveSearch() {
		Random random = new Random(31);
		int mutual = 0;
		int oneSided = 0;
		int[] ties = new int[1];
		int[] sizes = new int[2];
		for (int trial = 0; trial < 6_000; trial++) {
			boolean few = trial % 5 == 4;
			List<End> ends = randomScene(random, 1 + random.nextInt(6), 4, few ? 0.05 : 0.2 + 0.8 * random.nextDouble(), trial % 2 == 0,
				random.nextInt(3) == 0 ? 0 : random.nextInt(few ? 4 : 40));
			double distance = trial % 7 == 5 ? 0.0 : trial % 7 == 6 ? 1.7 : DISTANCE;
			int[] expected = exhaustive(ends, distance, ties);
			assertArrayEquals(expected, pruned(ends, distance, sizes), "disposition " + trial);
			for (int i = 0; i < expected.length; i++) {
				if (expected[i] >= 0) {
					if (expected[expected[i]] == i) {
						mutual++;
					} else {
						oneSided++;
					}
				}
			}
		}
		assertTrue(mutual > 10_000, "connecteurs appariés : " + mutual);
		assertTrue(oneSided > 5_000, "connecteurs dont le partenaire en préfère un autre : " + oneSided);
		assertTrue(ties[0] > 1_000, "distances égales : " + ties[0]);
		assertTrue(sizes[0] > 1_000 && sizes[1] > 2_000, "dispositions à peu et à beaucoup de connecteurs : " + Arrays.toString(sizes));
	}

	/** Un connecteur du monde contre un vaisseau, au bord exact de la marge de sa boîte : gardé ou écarté comme avant. */
	@Test
	void worldMarginLikeBefore() {
		for (double gap : new double[] {-1.5, -1.5 - 1.0e-9, 1.5, 1.5 - 1.0e-9}) {
			AABB ship = new AABB(0.0, 0.0, 0.0, 4.0, 4.0, 4.0).move(gap < 0 ? 0.5 - gap : 0.5 - 4.0 - gap, 0.0, 0.0);
			BlockPos block = new BlockPos(0, 2, 2);
			boolean expected = ship.inflate(1.5).contains(0.5, 2.5, 2.5);
			List<ConnectorPairs.Face> faces = List.of(new ConnectorPairs.Face(0, BlockPos.ZERO, new Vector3d(1.0, 2.5, 2.5)),
				new ConnectorPairs.Face(ConnectorPairs.WORLD, block, new Vector3d(1.0, 2.5, 2.5)));
			boolean found = ConnectorPairs.nearShips(List.of(ship), List.of(block))[0]
				&& ConnectorPairs.match(List.of(ship), faces, DISTANCE, (a, b) -> true)[0] == 1;
			assertTrue(expected == found, "écart de " + gap + " : " + found);
		}
	}
}
