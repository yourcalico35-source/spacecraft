package com.spacecraft.ship.thrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.block.ship.ThrusterVisual;
import com.spacecraft.content.block.ship.ThrusterVisuals;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.IntFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Zone et rayons des flammes (THRUSTER_DAMAGE_DESIGN §3.2 et §8.1) : nombre de rayons des six propulseurs, {@code t_k}, couverture de
 * la zone (toute case dont le centre est dans la zone, à plus de 0,05 du bord, est visitée : repère aligné posé, repère aligné décalé,
 * repère tourné), aucune case de l'empreinte demandée, règles {@code EMPTY}/{@code BURN}/{@code HIT}/{@code STOP}, fusion de trois
 * repères, longueur libre {@code F}, un coup par bloc propriétaire, parcours de cases exact, contact des entités borné à
 * {@code min(D, F)}.
 */
class FlameRaysTest {
	private static final double MARGIN = 0.05;
	private static final BlockPos MAIN = new BlockPos(-37, 12, 905);

	/** Un propulseur : visuel (atmosphériques retournés : bouches mesurées, creux du dos rond), famille, empreinte. */
	private record Declared(String name, ThrusterVisual visual, ThrusterType type, MultiCellSpec spec) {
		ThrusterAnchors.Mouth mouth(ShapeOrientation orientation) {
			return ThrusterAnchors.resolve(visual, spec.footprint(), orientation, MAIN).mouths().getFirst();
		}

		double start() {
			return FlameRays.start(visual.nozzles().getFirst());
		}

		double radius() {
			return visual.nozzles().getFirst().radius() / 16.0;
		}
	}

	private static final List<Declared> DECLARED = List.of(
		new Declared("petit ionique", ThrusterVisuals.SMALL_ION, ThrusterType.ION, MultiCellSpecs.ION_THRUSTER),
		new Declared("gros ionique", ThrusterVisuals.LARGE_ION, ThrusterType.ION, MultiCellSpecs.LARGE_ION_THRUSTER),
		new Declared("petit hydrogène", ThrusterVisuals.SMALL_HYDROGEN, ThrusterType.HYDROGEN, MultiCellSpecs.HYDROGEN_THRUSTER),
		new Declared("gros hydrogène", ThrusterVisuals.LARGE_HYDROGEN, ThrusterType.HYDROGEN, MultiCellSpecs.LARGE_HYDROGEN_THRUSTER),
		new Declared("petit atmosphérique", ThrusterVisuals.SMALL_ATMOSPHERIC, ThrusterType.ATMOSPHERIC, MultiCellSpecs.ATMOSPHERIC_THRUSTER),
		new Declared("grand atmosphérique", ThrusterVisuals.LARGE_ATMOSPHERIC, ThrusterType.ATMOSPHERIC, MultiCellSpecs.LARGE_ATMOSPHERIC_THRUSTER));

	private static FlameRays.Transform rigid(Quaterniond rotation, Vector3d translation) {
		return (x, y, z, dest) -> rotation.transform(dest.set(x, y, z)).add(translation);
	}

	@Test
	void rayCounts() {
		// Atmosphériques retournés (lot D) : bouches de 2,5 et 5 px, gaine de 4 rayons de bouche : ρmax 0,30 (petit, anneau 1) et
		// 0,60 bloc (grand, anneaux 1 et 2 : 4 + 6 rayons).
		int[] expected = {1, 5, 5, 12, 5, 11};
		for (int i = 0; i < DECLARED.size(); i++) {
			Declared declared = DECLARED.get(i);
			FlameRays.Beam beam = FlameRays.beam(declared.type(), declared.radius());
			assertEquals(expected[i], beam.rays(), declared.name() + " (ρmax = " + beam.maxRadius() + ")");
			assertEquals(0.0, beam.offset(0), declared.name() + " : rayon central");
			for (int k = 0; k < beam.rays(); k++) {
				assertEquals(beam.offset(k), Math.hypot(beam.alongUp(k), beam.alongSide(k)), 1.0e-12, declared.name() + " rayon " + k);
				assertTrue(beam.offset(k) <= beam.maxRadius(), declared.name() + " : rayon " + k + " dans la zone");
			}
		}
		// Gros hydrogène : 4 rayons à 0,6·ρmax sur les diagonales de (U, A × U), 7 à 0,95·ρmax depuis U.
		FlameRays.Beam large = FlameRays.beam(ThrusterType.HYDROGEN, 21.0 / 16.0);
		for (int k = 1; k <= 4; k++) {
			assertEquals(FlameRays.INNER_RING * large.maxRadius(), large.offset(k), 1.0e-12);
			assertEquals(Math.abs(large.alongUp(k)), Math.abs(large.alongSide(k)), 1.0e-12, "diagonale " + k);
		}
		for (int k = 5; k < 12; k++) {
			assertEquals(FlameRays.OUTER_RING * large.maxRadius(), large.offset(k), 1.0e-12);
		}
		assertEquals(FlameRays.OUTER_RING * large.maxRadius(), large.alongUp(5), 1.0e-12, "second anneau : premier rayon sur U");
	}

	/** {@code t_k} : le plus grand {@code t} où la zone est au moins aussi large que le décalage du rayon, pour toutes les familles. */
	@Test
	void raysLiveWhileTheZoneIsWideEnough() {
		assertEquals(0.605, FlameRays.INNER_RING_FRACTION, 0.001);
		assertEquals(0.151, FlameRays.OUTER_RING_FRACTION, 0.001);
		for (Declared declared : DECLARED) {
			FlameRays.Beam beam = FlameRays.beam(declared.type(), declared.radius());
			assertEquals(1.0, beam.fraction(0), declared.name());
			for (int k = 1; k < beam.rays(); k++) {
				double t = beam.fraction(k);
				assertEquals(beam.offset(k), ThrusterFlame.zoneRadius(declared.type(), declared.radius(), t), 1.0e-9, declared.name() + " rayon " + k);
				assertTrue(ThrusterFlame.zoneRadius(declared.type(), declared.radius(), t + 1.0e-6) < beam.offset(k), declared.name() + " : plus grand t");
			}
		}
	}

	/** Cases visitées par un faisceau dans un repère, avec un échantillonneur qui échoue sur toute case interdite. */
	private static LongOpenHashSet visit(ThrusterAnchors.Mouth mouth, Declared declared, double intensity, FlameRays.Transform transform,
			LongOpenHashSet forbidden) {
		double length = ThrusterFlame.length(declared.type(), mouth.radius(), intensity);
		double danger = ThrusterFlame.dangerReach(declared.type(), mouth.radius(), declared.start(), intensity);
		LongOpenHashSet visited = new LongOpenHashSet();
		FlameRays.trace(mouth, declared.start(), FlameRays.beam(declared.type(), mouth.radius()), length, danger,
			List.of(new FlameRays.Frame(transform, (x, y, z, segment) -> {
				long cell = BlockPos.asLong(x, y, z);
				if (forbidden.contains(cell)) {
					fail(declared.name() + " : case de l'empreinte demandée " + BlockPos.of(cell));
				}
				visited.add(cell);
				return FlameRays.Sample.EMPTY;
			})));
		return visited;
	}

	/**
	 * Cases du repère dont le centre est dans la zone à plus de {@value #MARGIN} du bord ({@code s ∈ [s0 + m, D − m]}, distance à l'axe
	 * au plus {@code zoneRadius(s / L) − m}) et qui n'ont pas été visitées ; compte les cases contrôlées dans {@code tested}.
	 */
	private static List<String> uncovered(ThrusterAnchors.Mouth mouth, Declared declared, double intensity, FlameRays.Transform transform,
			LongOpenHashSet visited, int[] tested) {
		double length = ThrusterFlame.length(declared.type(), mouth.radius(), intensity);
		double danger = ThrusterFlame.dangerReach(declared.type(), mouth.radius(), declared.start(), intensity);
		double s0 = declared.start();
		Vector3d origin = transform.apply(mouth.x(), mouth.y(), mouth.z(), new Vector3d());
		Vector3d axis = transform.apply(mouth.x() + mouth.axis().getStepX(), mouth.y() + mouth.axis().getStepY(), mouth.z() + mouth.axis().getStepZ(),
			new Vector3d()).sub(origin);
		AABB box = FlameRays.bounds(origin.x, origin.y, origin.z, axis.x, axis.y, axis.z, s0, danger, ThrusterFlame.maxZoneRadius(declared.type(),
			mouth.radius()) + 1.0);
		List<String> missed = new ArrayList<>();
		for (int x = (int) Math.floor(box.minX); x <= box.maxX; x++) {
			for (int y = (int) Math.floor(box.minY); y <= box.maxY; y++) {
				for (int z = (int) Math.floor(box.minZ); z <= box.maxZ; z++) {
					Vector3d center = new Vector3d(x + 0.5, y + 0.5, z + 0.5).sub(origin);
					double s = center.dot(axis);
					double lateral = center.sub(axis.x * s, axis.y * s, axis.z * s, new Vector3d()).length();
					if (s < s0 + MARGIN || s > danger - MARGIN || lateral > ThrusterFlame.zoneRadius(declared.type(), mouth.radius(), s / length) - MARGIN) {
						continue;
					}
					tested[0]++;
					if (!visited.contains(BlockPos.asLong(x, y, z))) {
						missed.add(String.format("I = %.2f, case (%d, %d, %d) à s = %.3f, %.3f de l'axe", intensity, x, y, z, s, lateral));
					}
				}
			}
		}
		return missed;
	}

	/**
	 * Couverture (échantillonnage dense) : pour les six propulseurs, dans les 24 orientations et à trois poussées, toute case dont le
	 * centre est dans la zone à plus de 0,05 du bord est visitée par au moins un rayon, dans le repère du porteur (cases alignées, aucune
	 * case de l'empreinte demandée), dans un repère aligné décalé (vaisseau à une position quelconque) et dans un repère tourné.
	 */
	@Test
	void raysCoverTheZone() {
		Random random = new Random(20261109L);
		for (Declared declared : DECLARED) {
			Footprint footprint = declared.spec().footprint();
			int tested = 0;
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				ThrusterAnchors.Mouth mouth = declared.mouth(orientation);
				LongOpenHashSet cells = new LongOpenHashSet();
				for (int part = 0; part < footprint.parts(); part++) {
					cells.add(footprint.cell(MAIN, orientation, part).asLong());
				}
				for (double intensity : new double[] {1.0, 0.5, 0.15}) {
					List<FlameRays.Transform> frames = new ArrayList<>();
					frames.add(FlameRays.Transform.IDENTITY);
					for (int trial = 0; trial < 12; trial++) {
						Vector3d translation = new Vector3d(random.nextDouble() * 16.0 - 8.0, random.nextDouble() * 16.0 - 8.0, random.nextDouble() * 16.0 - 8.0);
						frames.add(rigid(new Quaterniond(), translation));
						frames.add(rigid(new Quaterniond().rotateXYZ(random.nextDouble() * 6.3, random.nextDouble() * 6.3, random.nextDouble() * 6.3),
							translation));
					}
					for (int f = 0; f < frames.size(); f++) {
						FlameRays.Transform transform = frames.get(f);
						LongOpenHashSet visited = visit(mouth, declared, intensity, transform, f == 0 ? cells : new LongOpenHashSet());
						int[] count = {0};
						List<String> missed = uncovered(mouth, declared, intensity, transform, visited, count);
						tested += count[0];
						assertTrue(missed.isEmpty(), declared.name() + " " + orientation + " repère " + f + " : " + missed);
					}
				}
			}
			assertTrue(tested >= 50, declared.name() + " : couverture contrôlée sur " + tested + " cases seulement");
		}
	}

	/**
	 * Faisceau du gros ionique le long de +x, face avant en x = 1 : ses cinq rayons restent dans la colonne (y = 64, z = 0) et voient
	 * les cases 1 à 4 ; l'échantillonneur classe par x et refuse toute case au-delà d'un arrêt.
	 */
	private static final ThrusterAnchors.Mouth ION_EAST = new ThrusterAnchors.Mouth(1.0 - 9.0 / 16.0, 64.5, 0.5, Direction.EAST, Direction.UP,
		10.25 / 16.0, ThrusterVisual.Shape.ROUND);

	private static FlameRays.Result traceIon(IntFunction<FlameRays.Sample> byX, int lastAllowed) {
		double length = ThrusterFlame.length(ThrusterType.ION, ION_EAST.radius(), 1.0);
		return FlameRays.trace(ION_EAST, 9.0 / 16.0, FlameRays.beam(ThrusterType.ION, ION_EAST.radius()), length, length,
			List.of(FlameRays.Frame.local((x, y, z, segment) -> {
				assertEquals(64, y);
				assertEquals(0, z);
				assertTrue(x >= 1 && x <= lastAllowed, "case " + x + " demandée");
				return byX.apply(x);
			})));
	}

	@Test
	void samplesFollowTheRules() {
		double s0 = 9.0 / 16.0;
		double origin = ION_EAST.x();
		double danger = ThrusterFlame.dangerReach(ThrusterType.ION, ION_EAST.radius(), s0, 1.0);
		// BURN continue, EMPTY continue, HIT arrête (touché), rien au-delà.
		FlameRays.Result hit = traceIon(x -> switch (x) {
			case 1, 4 -> FlameRays.Sample.BURN;
			case 3 -> FlameRays.Sample.HIT;
			default -> FlameRays.Sample.EMPTY;
		}, 3);
		assertEquals(5, hit.rays());
		// Le rayon central lit les cases 1 à 3 ; ceux de l'anneau s'éteignent à L·t_k = 2,33 (x = 2,76), avant la case 3.
		assertEquals(3 + 4 * 2, hit.cellVisits(), "lectures des cinq rayons");
		assertTouches(hit, new FlameRays.Touch(0, BlockPos.asLong(1, 64, 0), s0 + FlameRays.EPSILON), new FlameRays.Touch(0, BlockPos.asLong(3, 64, 0),
			3.0 - origin));
		assertEquals(3.0 - origin, hit.freeLength(), 1.0e-12, "F à l'entrée du bloc touché");
		// STOP arrête sans dégât.
		FlameRays.Result stop = traceIon(x -> switch (x) {
			case 1 -> FlameRays.Sample.BURN;
			case 3 -> FlameRays.Sample.STOP;
			default -> FlameRays.Sample.EMPTY;
		}, 3);
		assertTouches(stop, new FlameRays.Touch(0, BlockPos.asLong(1, 64, 0), s0 + FlameRays.EPSILON));
		assertEquals(3.0 - origin, stop.freeLength(), 1.0e-12);
		// Tout brûle sans arrêt : quatre cases, F = D.
		FlameRays.Result burn = traceIon(x -> FlameRays.Sample.BURN, 4);
		assertEquals(4, burn.touches().size());
		for (int i = 0; i < 4; i++) {
			assertEquals(i == 0 ? s0 + FlameRays.EPSILON : i + 1 - origin, burn.touches().get(i).distance(), 1.0e-12, "case " + (i + 1));
		}
		assertEquals(danger, burn.freeLength(), 1.0e-12, "pas d'arrêt : F = D");
		// Air : rien de touché, F = D.
		FlameRays.Result empty = traceIon(x -> FlameRays.Sample.EMPTY, 4);
		assertTrue(empty.touches().isEmpty());
		assertEquals(danger, empty.freeLength(), 1.0e-12);
		// Le premier bloc devant la face avant arrête tout.
		FlameRays.Result wall = traceIon(x -> FlameRays.Sample.STOP, 1);
		assertTrue(wall.touches().isEmpty());
		assertEquals(5, wall.cellVisits());
		assertEquals(s0 + FlameRays.EPSILON, wall.freeLength(), 1.0e-12);
	}

	/**
	 * Rayon qui longe une frontière de cases (relecture du lot A) : la bouche du gros ionique est entre ses deux rangées (y = 16 px), celle
	 * du grand atmosphérique sur un coin de quatre cases ; à d = 3, seul le rayon central vit encore. Dans les 24 orientations
	 * (haut en haut, en bas, sur les côtés), un bloc dans n'importe laquelle des cases voisines de l'axe est touché et arrête la flamme.
	 */
	@Test
	void raysAlongACellBoundaryReadBothColumns() {
		for (Declared declared : List.of(DECLARED.get(1), DECLARED.get(5))) {
			double length = ThrusterFlame.length(declared.type(), declared.radius(), 1.0);
			double danger = ThrusterFlame.dangerReach(declared.type(), declared.radius(), declared.start(), 1.0);
			FlameRays.Beam beam = FlameRays.beam(declared.type(), declared.radius());
			double d = 3.0;
			for (int k = 1; k < beam.rays(); k++) {
				assertTrue(length * beam.fraction(k) < d, declared.name() + " : seul le rayon central vit à d = 3");
			}
			double zone = ThrusterFlame.zoneRadius(declared.type(), declared.radius(), d / length);
			double offset = 0.05;
			assertTrue(offset * Math.sqrt(2.0) < zone, declared.name() + " : la zone (" + zone + ") déborde sur les cases voisines");
			int tested = 0;
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				ThrusterAnchors.Mouth mouth = declared.mouth(orientation);
				Direction axis = mouth.axis();
				Direction up = mouth.up();
				Vector3d a = new Vector3d(axis.getStepX(), axis.getStepY(), axis.getStepZ());
				Vector3d u = new Vector3d(up.getStepX(), up.getStepY(), up.getStepZ());
				Vector3d e = new Vector3d(a).cross(u);
				LongOpenHashSet targets = new LongOpenHashSet();
				for (int su = -1; su <= 1; su += 2) {
					for (int se = -1; se <= 1; se += 2) {
						Vector3d p = new Vector3d(mouth.x(), mouth.y(), mouth.z()).fma(d, a).fma(su * offset, u).fma(se * offset, e);
						targets.add(BlockPos.asLong((int) Math.floor(p.x), (int) Math.floor(p.y), (int) Math.floor(p.z)));
					}
				}
				int expected = declared.type() == ThrusterType.ATMOSPHERIC ? 4 : 2;
				assertEquals(expected, targets.size(), declared.name() + " " + orientation + " : cases autour de l'axe");
				for (long target : targets) {
					FlameRays.Result result = FlameRays.trace(mouth, declared.start(), beam, length, danger, List.of(FlameRays.Frame.local((x, y, z,
						segment) -> BlockPos.asLong(x, y, z) == target ? FlameRays.Sample.HIT : FlameRays.Sample.EMPTY)));
					boolean touched = false;
					for (FlameRays.Touch touch : result.touches()) {
						touched |= touch.pos() == target;
					}
					assertTrue(touched, declared.name() + " " + orientation + " (haut " + up + ") : case " + BlockPos.of(target) + " jamais classée");
					tested++;
				}
			}
			assertEquals(24 * (declared.type() == ThrusterType.ATMOSPHERIC ? 4 : 2), tested);
		}
	}

	/**
	 * Distance d'un {@code HIT} au point de contact de la forme (relecture du lot A) : une forme partielle entrée plus tôt dans un repère
	 * mais touchée plus loin perd contre un bloc plein physiquement devant elle dans un autre repère ; sans point de contact, la distance
	 * reste l'entrée dans la case.
	 */
	@Test
	void hitDistanceIsTheShapeContact() {
		FlameRays.Beam beam = FlameRays.beam(ThrusterType.ION, FUSION.radius());
		FlameRays.Transform shifted = rigid(new Quaterniond(), new Vector3d(0.3, 0.0, 0.0));
		// Repère 0 : case x = 2 (entrée à 2 − Ox), forme touchée à x = 2,8. Repère 1 (décalé de 0,3) : bloc plein en x = 2 (entrée à 1,7).
		FlameRays.Sampler partial = (x, y, z, segment) -> {
			if (x != 2) {
				return FlameRays.Sample.EMPTY;
			}
			segment.hitAt(new Vec3(2.8, segment.y0(), segment.z0()));
			return FlameRays.Sample.HIT;
		};
		FlameRays.Sampler full = (x, y, z, segment) -> x == 2 ? FlameRays.Sample.HIT : FlameRays.Sample.EMPTY;
		FlameRays.Result result = FlameRays.trace(FUSION, FUSION_START, beam, 20.0, FUSION_REACH, List.of(FlameRays.Frame.local(partial),
			new FlameRays.Frame(shifted, full)));
		assertTouches(result, new FlameRays.Touch(1, BlockPos.asLong(2, 64, 0), 1.7 - FUSION.x()));
		assertEquals(1.7 - FUSION.x(), result.freeLength(), 1.0e-9);
		// Seule, la forme partielle arrête la flamme à son point de contact, et sa chaleur s'y calcule.
		FlameRays.Result alone = FlameRays.trace(FUSION, FUSION_START, beam, 20.0, FUSION_REACH, List.of(FlameRays.Frame.local(partial)));
		assertTouches(alone, new FlameRays.Touch(0, BlockPos.asLong(2, 64, 0), 2.8 - FUSION.x()));
		assertEquals(2.8 - FUSION.x(), alone.freeLength(), 1.0e-9);
		// Sans point de contact : entrée dans la case.
		FlameRays.Result entry = FlameRays.trace(FUSION, FUSION_START, beam, 20.0, FUSION_REACH, List.of(FlameRays.Frame.local(full)));
		assertTouches(entry, new FlameRays.Touch(0, BlockPos.asLong(2, 64, 0), 2.0 - FUSION.x()));
	}

	/** Longueur, portée ou profondeur non finies : aucun rayon, rien de lu ni de touché, F = 0 (aucune entité touchée non plus). */
	@Test
	void nonFiniteInputsTraceNothing() {
		FlameRays.Beam beam = FlameRays.beam(ThrusterType.ION, FUSION.radius());
		FlameRays.Sampler failing = (x, y, z, segment) -> {
			fail("aucune case ne doit être lue");
			return FlameRays.Sample.EMPTY;
		};
		double[][] inputs = {
			{FUSION_START, Double.NaN, FUSION_REACH}, {FUSION_START, 20.0, Double.NaN}, {FUSION_START, Double.POSITIVE_INFINITY, FUSION_REACH},
			{FUSION_START, 20.0, Double.POSITIVE_INFINITY}, {FUSION_START, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY},
			{Double.NaN, 20.0, FUSION_REACH}, {FUSION_START, Double.NEGATIVE_INFINITY, FUSION_REACH}};
		for (double[] input : inputs) {
			FlameRays.Result result = FlameRays.trace(FUSION, input[0], beam, input[1], input[2], List.of(FlameRays.Frame.local(failing)));
			String what = "s0 = " + input[0] + ", L = " + input[1] + ", portée = " + input[2];
			assertEquals(0, result.rays(), what);
			assertEquals(0, result.cellVisits(), what);
			assertTrue(result.touches().isEmpty(), what);
			assertEquals(0.0, result.freeLength(), what);
		}
	}

	/** Point de l'axe de la bouche {@link #FUSION} à la distance {@code s}, porté dans un repère. */
	private static Vector3d onAxis(FlameRays.Transform transform, double s) {
		return transform.apply(FUSION.x() + s, FUSION.y(), FUSION.z(), new Vector3d());
	}

	private static long cellAt(FlameRays.Transform transform, double s) {
		Vector3d p = onAxis(transform, s);
		return BlockPos.asLong((int) Math.floor(p.x), (int) Math.floor(p.y), (int) Math.floor(p.z));
	}

	/** Entrée du rayon central dans une case d'un repère (recherche fine), {@code NaN} s'il ne la traverse pas. */
	private static double entry(FlameRays.Transform transform, long cell, double from, double to) {
		for (double s = from; s <= to; s += 1.0e-4) {
			if (cellAt(transform, s) == cell) {
				return s;
			}
		}
		return Double.NaN;
	}

	/** Petit ionique (un rayon) le long de +x, face avant en x = 1 ; longueur et portée choisies par le test. */
	private static final ThrusterAnchors.Mouth FUSION = new ThrusterAnchors.Mouth(1.0 - 4.5 / 16.0, 64.5, 0.5, Direction.EAST, Direction.UP,
		5.0 / 16.0, ThrusterVisual.Shape.ROUND);
	private static final double FUSION_START = 4.5 / 16.0;
	private static final double FUSION_FROM = FUSION_START + FlameRays.EPSILON;
	private static final double FUSION_REACH = 8.0;

	/** Échantillonneur d'un repère : cases marquées, air ailleurs ; consigne les cases demandées. */
	private record Marked(Map<Long, FlameRays.Sample> marks, LongArrayList asked) implements FlameRays.Sampler {
		Marked(Map<Long, FlameRays.Sample> marks) {
			this(marks, new LongArrayList());
		}

		@Override
		public FlameRays.Sample classify(int x, int y, int z, FlameRays.Segment segment) {
			long cell = BlockPos.asLong(x, y, z);
			asked.add(cell);
			return marks.getOrDefault(cell, FlameRays.Sample.EMPTY);
		}
	}

	/** Trois repères (porteur, monde tourné, autre vaisseau tourné) : l'arrêt le plus proche gagne, les BURN au-delà sont écartés. */
	@Test
	void theNearestStopWinsAcrossFrames() {
		FlameRays.Transform carrier = FlameRays.Transform.IDENTITY;
		FlameRays.Transform world = rigid(new Quaterniond().rotateY(Math.toRadians(30.0)), new Vector3d(100.3, 20.6, -50.2));
		FlameRays.Transform other = rigid(new Quaterniond().rotateX(Math.toRadians(50.0)).rotateZ(Math.toRadians(20.0)), new Vector3d(-7.7, 3.3, 12.9));
		FlameRays.Beam beam = FlameRays.beam(ThrusterType.ION, FUSION.radius());
		assertEquals(1, beam.rays());

		long carrierNear = cellAt(carrier, 1.7);
		long carrierFar = cellAt(carrier, 4.5);
		long worldBurn = cellAt(world, 1.2);
		long worldStop = cellAt(world, 5.0);
		long otherHit = cellAt(other, 2.5);
		long otherBeyond = cellAt(other, 3.6);
		assertNotEquals(otherHit, otherBeyond);
		Marked carrierSampler = new Marked(Map.of(carrierNear, FlameRays.Sample.BURN, carrierFar, FlameRays.Sample.BURN));
		Marked worldSampler = new Marked(Map.of(worldBurn, FlameRays.Sample.BURN, worldStop, FlameRays.Sample.STOP));
		Marked otherSampler = new Marked(Map.of(otherHit, FlameRays.Sample.HIT, otherBeyond, FlameRays.Sample.BURN));
		FlameRays.Result result = FlameRays.trace(FUSION, FUSION_START, beam, 20.0, FUSION_REACH, List.of(new FlameRays.Frame(carrier, carrierSampler),
			new FlameRays.Frame(world, worldSampler), new FlameRays.Frame(other, otherSampler)));
		double hitEntry = entry(other, otherHit, FUSION_FROM, FUSION_REACH);
		assertTrue(entry(carrier, carrierNear, FUSION_FROM, FUSION_REACH) < hitEntry && entry(world, worldBurn, FUSION_FROM, FUSION_REACH) < hitEntry,
			"montage : les BURN gardés précèdent le HIT");
		assertTrue(hitEntry < entry(carrier, carrierFar, FUSION_FROM, FUSION_REACH) && hitEntry < entry(world, worldStop, FUSION_FROM, FUSION_REACH),
			"montage : le BURN et le STOP écartés suivent le HIT");
		assertEquals(3, result.touches().size(), result.touches().toString());
		assertTouch(result, 0, carrierNear, entry(carrier, carrierNear, FUSION_FROM, FUSION_REACH));
		assertTouch(result, 1, worldBurn, entry(world, worldBurn, FUSION_FROM, FUSION_REACH));
		assertTouch(result, 2, otherHit, hitEntry);
		assertEquals(hitEntry, result.freeLength(), 1.0e-3, "F : arrêt le plus proche");
		assertFalse(otherSampler.asked().contains(otherBeyond), "rien n'est lu après un arrêt");

		// Un STOP du monde avant le HIT de l'autre vaisseau : il gagne, le HIT et les BURN au-delà sont écartés, et l'autre vaisseau n'est
		// parcouru que jusque-là.
		double wallAt = 1.5;
		while (cellAt(world, wallAt) == worldBurn) {
			wallAt += 0.01;
		}
		long worldWall = cellAt(world, wallAt);
		double wallEntry = entry(world, worldWall, FUSION_FROM, FUSION_REACH);
		assertTrue(wallEntry < hitEntry, "montage : le STOP du monde précède le HIT de l'autre vaisseau");
		Marked otherAgain = new Marked(Map.of(otherHit, FlameRays.Sample.HIT));
		FlameRays.Result walled = FlameRays.trace(FUSION, FUSION_START, beam, 20.0, FUSION_REACH, List.of(new FlameRays.Frame(carrier, carrierSampler),
			new FlameRays.Frame(world, new Marked(Map.of(worldBurn, FlameRays.Sample.BURN, worldWall, FlameRays.Sample.STOP))),
			new FlameRays.Frame(other, otherAgain)));
		for (FlameRays.Touch touch : walled.touches()) {
			assertTrue(touch.distance() < wallEntry, "touché au-delà de l'arrêt : " + touch);
		}
		assertTrue(walled.touches().stream().noneMatch(touch -> touch.frame() == 2), "HIT au-delà du STOP écarté");
		assertTrue(walled.touches().stream().noneMatch(touch -> touch.pos() == carrierFar), "BURN au-delà du STOP écarté");
		assertEquals(wallEntry, walled.freeLength(), 1.0e-3);
		for (long cell : otherAgain.asked()) {
			assertTrue(entry(other, cell, FUSION_FROM, FUSION_REACH) <= wallEntry + 1.0e-3, "autre vaisseau lu au-delà de l'arrêt : " + BlockPos.of(cell));
		}
	}

	/** Mêmes blocs touchés, dans l'ordre, distances à 1e-12 près. */
	private static void assertTouches(FlameRays.Result result, FlameRays.Touch... expected) {
		assertEquals(expected.length, result.touches().size(), result.touches().toString());
		for (int i = 0; i < expected.length; i++) {
			FlameRays.Touch touch = result.touches().get(i);
			assertEquals(expected[i].frame(), touch.frame(), "repère du bloc " + i);
			assertEquals(BlockPos.of(expected[i].pos()), BlockPos.of(touch.pos()), "bloc " + i);
			assertEquals(expected[i].distance(), touch.distance(), 1.0e-12, "distance du bloc " + i);
		}
	}

	private static void assertTouch(FlameRays.Result result, int frame, long pos, double distance) {
		FlameRays.Touch touch = result.touches().stream().filter(t -> t.frame() == frame && t.pos() == pos).findFirst().orElse(null);
		assertTrue(touch != null, "repère " + frame + " : " + BlockPos.of(pos) + " non touché dans " + result.touches());
		assertEquals(distance, touch.distance(), 1.0e-3, "repère " + frame + " : distance");
	}

	/** À distance égale (repères décalés d'un nombre entier de cases), un STOP l'emporte sur un HIT, qu'il vienne avant ou après. */
	@Test
	void aStopWinsATie() {
		FlameRays.Transform shifted = rigid(new Quaterniond(), new Vector3d(10.0, 0.0, -3.0));
		FlameRays.Beam beam = FlameRays.beam(ThrusterType.ION, FUSION.radius());
		long here = cellAt(FlameRays.Transform.IDENTITY, 2.5);
		long there = cellAt(shifted, 2.5);
		for (boolean stopFirst : new boolean[] {false, true}) {
			FlameRays.Result result = FlameRays.trace(FUSION, FUSION_START, beam, 20.0, FUSION_REACH, List.of(
				FlameRays.Frame.local(new Marked(Map.of(here, stopFirst ? FlameRays.Sample.STOP : FlameRays.Sample.HIT))),
				new FlameRays.Frame(shifted, new Marked(Map.of(there, stopFirst ? FlameRays.Sample.HIT : FlameRays.Sample.STOP)))));
			assertTrue(result.touches().isEmpty(), "STOP " + (stopFirst ? "d'abord" : "ensuite") + " : " + result.touches());
			assertEquals(BlockPos.of(here).getX() - FUSION.x(), result.freeLength(), 1.0e-9);
		}
	}

	/**
	 * Longueur libre du gros hydrogène (D = 4, second anneau éteint à 1,58) le long de +x, axe sur une frontière de colonnes (y = 65) :
	 * un obstacle qui ne barre qu'une colonne laisse F = D ; un mur barre tout, F à son entrée même si les rayons courts n'y arrivent pas.
	 */
	@Test
	void freeLength() {
		ThrusterAnchors.Mouth mouth = new ThrusterAnchors.Mouth(1.0 - 13.5 / 16.0, 65.0, 0.5, Direction.EAST, Direction.UP, 21.0 / 16.0,
			ThrusterVisual.Shape.ROUND);
		double s0 = 13.5 / 16.0;
		double length = ThrusterFlame.length(ThrusterType.HYDROGEN, mouth.radius(), 1.0);
		double danger = ThrusterFlame.dangerReach(ThrusterType.HYDROGEN, mouth.radius(), s0, 1.0);
		FlameRays.Beam beam = FlameRays.beam(ThrusterType.HYDROGEN, mouth.radius());
		assertEquals(12, beam.rays());
		FlameRays.Result open = FlameRays.trace(mouth, s0, beam, length, danger, List.of(FlameRays.Frame.local((x, y, z, segment) -> FlameRays.Sample.EMPTY)));
		assertEquals(danger, open.freeLength(), 1.0e-12, "sans arrêt : F = D");
		assertEquals(12, open.rays());
		FlameRays.Result partial = FlameRays.trace(mouth, s0, beam, length, danger, List.of(FlameRays.Frame.local((x, y, z, segment) ->
			x == 2 && y == 65 && z == 0 ? FlameRays.Sample.HIT : FlameRays.Sample.EMPTY)));
		assertEquals(danger, partial.freeLength(), 1.0e-12, "obstacle partiel : des rayons vont jusqu'à D");
		assertEquals(1, partial.touches().size());
		FlameRays.Result wall = FlameRays.trace(mouth, s0, beam, length, danger, List.of(FlameRays.Frame.local((x, y, z, segment) ->
			x == 3 ? FlameRays.Sample.STOP : FlameRays.Sample.EMPTY)));
		assertEquals(3.0 - mouth.x(), wall.freeLength(), 1.0e-12, "mur : F à son entrée");
		assertTrue(wall.freeLength() > length * FlameRays.OUTER_RING_FRACTION, "le mur est au-delà du bout du second anneau");
		// Portée sous la face avant : aucun rayon, rien de lu, F = la portée.
		FlameRays.Result none = FlameRays.trace(mouth, s0, beam, length, s0, List.of(FlameRays.Frame.local((x, y, z, segment) -> {
			fail("aucune case ne doit être lue");
			return FlameRays.Sample.EMPTY;
		})));
		assertEquals(0, none.rays());
		assertEquals(0, none.cellVisits());
		assertEquals(s0, none.freeLength());
		assertTrue(none.touches().isEmpty());
	}

	/** Échantillonneur d'une scène tirée au hasard (fixe pour une graine) : chaque case vaut un classement stable ; propriétaire interdit. */
	private record Scene(long seed, double air, boolean ownerForbidden) implements FlameRays.Sampler {
		@Override
		public FlameRays.Sample classify(int x, int y, int z, FlameRays.Segment segment) {
			long h = it.unimi.dsi.fastutil.HashCommon.mix(BlockPos.asLong(x, y, z) ^ seed);
			double u = (h >>> 11) * 0x1.0p-53;
			if (u < air) {
				return FlameRays.Sample.EMPTY;
			}
			FlameRays.Sample[] others = {FlameRays.Sample.BURN, FlameRays.Sample.HIT, FlameRays.Sample.STOP};
			return others[(int) ((h & 0xFF) % 3)];
		}

		@Override
		public long owner(int x, int y, int z) {
			if (ownerForbidden) {
				fail("propriétaire demandé par un résultat réduit à la longueur libre");
			}
			return BlockPos.asLong(x, y, z);
		}
	}

	/**
	 * Résultat réduit à la longueur libre (occultation dessinée, lot F) : même {@code F} qu'un résultat complet, pour les six
	 * propulseurs, la portée de la flamme dessinée ({@code L}) comme celle de la zone dangereuse ({@code s0 + D'}), dans trois
	 * repères tirés au hasard ; aucun bloc gardé, aucun propriétaire demandé, jamais plus de lectures ; à l'air libre, le rayon
	 * central seul.
	 */
	@Test
	void freeLengthOnlyMatchesTheFullResult() {
		Random random = new Random(11L);
		FlameRays.Result only = FlameRays.Result.freeLengthOnly();
		FlameRays.Result full = new FlameRays.Result();
		int stopped = 0;
		for (Declared declared : DECLARED) {
			ThrusterAnchors.Mouth mouth = declared.mouth(ShapeOrientation.NORTH_UP);
			FlameRays.Beam beam = FlameRays.beam(declared.type(), declared.radius());
			double length = ThrusterFlame.length(declared.type(), declared.radius(), 1.0);
			// Portée de la zone dangereuse depuis le fond de bouche : s0 + D' (distances depuis la face avant).
			double danger = ThrusterFlame.dangerReach(declared.type(), declared.radius(), declared.start(), 1.0);
			// Air partout : un seul rayon lancé, F = la portée.
			List<FlameRays.Frame> open = List.of(FlameRays.Frame.local(new Scene(0L, 1.0, true)));
			FlameRays.trace(mouth, declared.start(), beam, length, length, open, only);
			assertEquals(length, only.freeLength(), 1.0e-12, declared.name() + " : air libre");
			assertEquals(1, only.rays(), declared.name() + " : à l'air libre, le rayon central seul");
			for (int trial = 0; trial < 150; trial++) {
				long seed = random.nextLong();
				double air = 0.6 + 0.4 * random.nextDouble();
				FlameRays.Transform world = rigid(new Quaterniond().rotateXYZ(random.nextDouble() * 6.3, random.nextDouble() * 6.3,
					random.nextDouble() * 6.3), new Vector3d(random.nextDouble() * 40.0 - 20.0, random.nextDouble() * 40.0 - 20.0,
					random.nextDouble() * 40.0 - 20.0));
				FlameRays.Transform other = rigid(new Quaterniond().rotateY(random.nextDouble() * 6.3), new Vector3d(random.nextDouble() * 9.0,
					0.0, random.nextDouble() * 9.0));
				double reach = trial % 2 == 0 ? length : danger;
				FlameRays.trace(mouth, declared.start(), beam, length, reach, List.of(FlameRays.Frame.local(new Scene(seed, air, false)),
					new FlameRays.Frame(world, new Scene(seed * 31L, air, false)), new FlameRays.Frame(other, new Scene(seed * 17L, air, false))), full);
				FlameRays.trace(mouth, declared.start(), beam, length, reach, List.of(FlameRays.Frame.local(new Scene(seed, air, true)),
					new FlameRays.Frame(world, new Scene(seed * 31L, air, true)), new FlameRays.Frame(other, new Scene(seed * 17L, air, true))), only);
				String what = declared.name() + " essai " + trial;
				assertEquals(full.freeLength(), only.freeLength(), 0.0, what + " : F");
				assertTrue(only.touches().isEmpty(), what + " : blocs gardés");
				assertTrue(only.cellVisits() <= full.cellVisits(), what + " : " + only.cellVisits() + " lectures au lieu de " + full.cellVisits());
				assertTrue(only.rays() <= full.rays(), what + " : rayons");
				if (full.freeLength() < reach) {
					stopped++;
				}
			}
		}
		assertTrue(stopped > 300, "scènes avec un arrêt : " + stopped);
	}

	/** Un bloc à empreinte (toutes ses cases rendent le même propriétaire) n'est touché qu'une fois par bouche, à sa plus petite distance. */
	@Test
	void oneTouchPerOwner() {
		ThrusterAnchors.Mouth mouth = new ThrusterAnchors.Mouth(1.0 - 13.5 / 16.0, 65.0, 0.5, Direction.EAST, Direction.UP, 21.0 / 16.0,
			ThrusterVisual.Shape.ROUND);
		double s0 = 13.5 / 16.0;
		double length = ThrusterFlame.length(ThrusterType.HYDROGEN, mouth.radius(), 1.0);
		FlameRays.Beam beam = FlameRays.beam(ThrusterType.HYDROGEN, mouth.radius());
		long owner = BlockPos.asLong(3, 64, 0);
		LongOpenHashSet hitCells = new LongOpenHashSet();
		FlameRays.Result block = FlameRays.trace(mouth, s0, beam, length, 4.0, List.of(FlameRays.Frame.local(new FlameRays.Sampler() {
			@Override
			public FlameRays.Sample classify(int x, int y, int z, FlameRays.Segment segment) {
				if (x == 3) {
					hitCells.add(BlockPos.asLong(x, y, z));
					return FlameRays.Sample.HIT;
				}
				return FlameRays.Sample.EMPTY;
			}

			@Override
			public long owner(int x, int y, int z) {
				assertEquals(3, x, "propriétaire demandé pour une case non touchée");
				return owner;
			}
		})));
		assertTrue(hitCells.size() >= 2, "plusieurs cases du bloc touchées : " + hitCells.size());
		assertTouches(block, new FlameRays.Touch(0, owner, 3.0 - mouth.x()));
		// Cases BURN traversées par plusieurs rayons : une fois chacune.
		FlameRays.Result grass = FlameRays.trace(mouth, s0, beam, length, 4.0, List.of(FlameRays.Frame.local((x, y, z, segment) ->
			x == 2 ? FlameRays.Sample.BURN : FlameRays.Sample.EMPTY)));
		LongOpenHashSet distinct = new LongOpenHashSet();
		for (FlameRays.Touch touch : grass.touches()) {
			assertTrue(distinct.add(touch.pos()), "case touchée deux fois : " + BlockPos.of(touch.pos()));
		}
		assertTrue(grass.touches().size() >= 2 && grass.touches().size() < grass.rays(), grass.touches().size() + " cases pour " + grass.rays() + " rayons");
	}

	/**
	 * Parcours de cases exact dans des repères tournés : les cases demandées se suivent par une face, contiennent toutes un point du
	 * segment et couvrent tous ses points (échantillonnage fin).
	 */
	@Test
	void traversalVisitsExactlyTheCellsOfTheSegment() {
		Random random = new Random(7L);
		FlameRays.Beam beam = FlameRays.beam(ThrusterType.ION, FUSION.radius());
		for (int trial = 0; trial < 200; trial++) {
			FlameRays.Transform transform = rigid(new Quaterniond().rotateXYZ(random.nextDouble() * 6.3, random.nextDouble() * 6.3, random.nextDouble() * 6.3),
				new Vector3d(random.nextDouble() * 64.0 - 32.0, random.nextDouble() * 64.0 - 32.0, random.nextDouble() * 64.0 - 32.0));
			double reach = 1.0 + random.nextDouble() * 14.0;
			Marked sampler = new Marked(Map.of());
			Vec3[] segment = new Vec3[2];
			FlameRays.trace(FUSION, FUSION_START, beam, 20.0, reach, List.of(new FlameRays.Frame(transform, (x, y, z, ray) -> {
				segment[0] = ray.from();
				segment[1] = ray.to();
				return sampler.classify(x, y, z, ray);
			})));
			Vector3d start = onAxis(transform, FUSION_FROM);
			Vector3d end = onAxis(transform, reach);
			assertEquals(0.0, segment[0].distanceTo(new Vec3(start.x, start.y, start.z)), 1.0e-9, "début du segment passé à l'échantillonneur");
			assertEquals(0.0, segment[1].distanceTo(new Vec3(end.x, end.y, end.z)), 1.0e-9, "bout du segment");
			LongArrayList asked = sampler.asked();
			LongOpenHashSet set = new LongOpenHashSet(asked);
			assertEquals(asked.size(), set.size(), "case lue deux fois");
			for (int i = 1; i < asked.size(); i++) {
				BlockPos a = BlockPos.of(asked.getLong(i - 1));
				BlockPos b = BlockPos.of(asked.getLong(i));
				assertEquals(1, a.distManhattan(b), "cases non voisines par une face : " + a + " → " + b);
			}
			for (long cell : asked) {
				BlockPos pos = BlockPos.of(cell);
				AABB box = new AABB(pos).inflate(1.0e-7);
				assertTrue(box.contains(segment[0]) || box.clip(segment[0], segment[1]).isPresent(), "case hors du segment : " + pos);
			}
			for (double s = FUSION_FROM; s <= reach; s += 1.0e-3) {
				assertTrue(set.contains(cellAt(transform, s)), "point du segment à s = " + s + " hors des cases lues");
			}
		}
	}

	/** Gros hydrogène à pleine poussée, bouche en O le long de +z : L = 10,5, D' = 4 au-delà de la face avant (portée s0 + 4). */
	private static final double OX = 0.5;
	private static final double OY = 70.5;
	private static final double OZ = 0.0;
	private static final double LARGE_RADIUS = 21.0 / 16.0;
	private static final double LARGE_START = 13.5 / 16.0;

	private static double contact(AABB box, double free) {
		double length = ThrusterFlame.length(ThrusterType.HYDROGEN, LARGE_RADIUS, 1.0);
		double danger = ThrusterFlame.dangerReach(ThrusterType.HYDROGEN, LARGE_RADIUS, LARGE_START, 1.0);
		return FlameRays.contact(OX, OY, OZ, 0.0, 0.0, 1.0, LARGE_START, length, danger, free, ThrusterType.HYDROGEN, LARGE_RADIUS, box);
	}

	@Test
	void entitiesAreHitInsideTheZoneOnly() {
		double length = ThrusterFlame.length(ThrusterType.HYDROGEN, LARGE_RADIUS, 1.0);
		double danger = ThrusterFlame.dangerReach(ThrusterType.HYDROGEN, LARGE_RADIUS, LARGE_START, 1.0);
		assertEquals(LARGE_START + 4.0, danger, 1.0e-12, "portée : 4 blocs au-delà de la face avant");
		// Sur l'axe : contact à l'entrée de la boîte.
		assertEquals(1.7, contact(new AABB(OX - 0.3, OY - 0.3, 1.7, OX + 0.3, OY + 0.3, 2.3), danger), 1.0e-12);
		assertEquals(LARGE_START, contact(new AABB(OX - 0.3, OY - 0.3, 0.5, OX + 0.3, OY + 0.3, 1.0), danger), 1.0e-12, "boîte sur la face avant");
		// Au bord : ±0,05 autour du rayon de la zone à s = 2, des deux côtés et en hauteur.
		double zone = ThrusterFlame.zoneRadius(ThrusterType.HYDROGEN, LARGE_RADIUS, 2.0 / length);
		for (int sign = -1; sign <= 1; sign += 2) {
			for (double gap : new double[] {zone - MARGIN, zone + MARGIN}) {
				double near = OX + sign * gap;
				AABB side = sign > 0 ? new AABB(near, OY - 0.1, 1.9, near + 0.2, OY + 0.1, 2.1) : new AABB(near - 0.2, OY - 0.1, 1.9, near, OY + 0.1, 2.1);
				double up = OY + sign * gap;
				AABB above = sign > 0 ? new AABB(OX - 0.1, up, 1.9, OX + 0.1, up + 0.2, 2.1) : new AABB(OX - 0.1, up - 0.2, 1.9, OX + 0.1, up, 2.1);
				if (gap < zone) {
					assertEquals(2.0, contact(side, danger), 1.0e-12, "côté " + sign + ", dans la zone");
					assertEquals(2.0, contact(above, danger), 1.0e-12, "hauteur " + sign + ", dans la zone");
				} else {
					assertTrue(Double.isNaN(contact(side, danger)), "côté " + sign + ", hors de la zone");
					assertTrue(Double.isNaN(contact(above, danger)), "hauteur " + sign + ", hors de la zone");
				}
			}
		}
		// Jamais au-delà de min(D, F) : ni après le bout de la zone dangereuse (la flamme visible continue jusqu'à 10,5), ni après un mur.
		assertTrue(Double.isNaN(contact(new AABB(OX - 0.3, OY - 0.3, danger + 0.01, OX + 0.3, OY + 0.3, danger + 0.61), danger)), "après D");
		assertEquals(danger - 0.1, contact(new AABB(OX - 0.3, OY - 0.3, danger - 0.1, OX + 0.3, OY + 0.3, danger + 0.5), danger), 1.0e-12);
		assertTrue(Double.isNaN(contact(new AABB(OX - 0.3, OY - 0.3, 2.51, OX + 0.3, OY + 0.3, 3.11), 2.5)), "après un mur en F = 2,5");
		assertEquals(2.3, contact(new AABB(OX - 0.3, OY - 0.3, 2.3, OX + 0.3, OY + 0.3, 2.9), 2.5), 1.0e-12);
		// D19 : une cible à 5 blocs de la face avant du gros hydrogène n'est pas touchée, une à 3,5 l'est (centres des boîtes).
		double face = LARGE_START;
		assertTrue(Double.isNaN(contact(new AABB(OX - 0.3, OY - 0.9, face + 4.7, OX + 0.3, OY + 0.9, face + 5.3), 20.0)), "à 5 blocs de la face");
		assertEquals(face + 3.2, contact(new AABB(OX - 0.3, OY - 0.9, face + 3.2, OX + 0.3, OY + 0.9, face + 3.8), 20.0), 1.0e-12,
			"à 3,5 blocs de la face");
		// Derrière la face avant : jamais.
		assertTrue(Double.isNaN(contact(new AABB(OX - 0.3, OY - 0.3, 0.0, OX + 0.3, OY + 0.3, 0.8), danger)), "derrière la face avant");
		// Aucune zone : rien.
		assertTrue(Double.isNaN(contact(new AABB(OX - 0.3, OY - 0.3, 1.7, OX + 0.3, OY + 0.3, 2.3), LARGE_START)), "F à la face avant");
	}

	/** Axe quelconque : contact sur l'axe, axe non normalisé accepté ; tout contact est dans [s0, min(D, F)] et la boîte y recoupe l'axe. */
	@Test
	void entityContactOnATiltedAxis() {
		double length = ThrusterFlame.length(ThrusterType.HYDROGEN, LARGE_RADIUS, 1.0);
		double danger = ThrusterFlame.dangerReach(ThrusterType.HYDROGEN, LARGE_RADIUS, LARGE_START, 1.0);
		Vector3d axis = new Vector3d(1.0, 2.0, -0.5).normalize();
		Vector3d center = new Vector3d(axis).mul(3.0).add(OX, OY, OZ);
		AABB box = new AABB(center.x - 0.2, center.y - 0.2, center.z - 0.2, center.x + 0.2, center.y + 0.2, center.z + 0.2);
		double unit = FlameRays.contact(OX, OY, OZ, axis.x, axis.y, axis.z, LARGE_START, length, danger, danger, ThrusterType.HYDROGEN, LARGE_RADIUS, box);
		assertTrue(unit > 2.6 && unit < 3.0, "entrée sur l'axe : " + unit);
		assertEquals(unit, FlameRays.contact(OX, OY, OZ, axis.x * 3.0, axis.y * 3.0, axis.z * 3.0, LARGE_START, length, danger, danger,
			ThrusterType.HYDROGEN, LARGE_RADIUS, box), 1.0e-9, "axe non normalisé");
		Random random = new Random(11L);
		int hits = 0;
		for (int trial = 0; trial < 5000; trial++) {
			double free = 1.0 + random.nextDouble() * 4.0;
			double size = 0.1 + random.nextDouble();
			Vector3d c = new Vector3d(random.nextDouble() * 6.0 - 3.0, random.nextDouble() * 6.0 - 3.0, random.nextDouble() * 6.0 - 3.0)
				.add(OX, OY, OZ).add(axis.x * 2.5, axis.y * 2.5, axis.z * 2.5);
			AABB b = new AABB(c.x - size / 2.0, c.y - size / 2.0, c.z - size / 2.0, c.x + size / 2.0, c.y + size / 2.0, c.z + size / 2.0);
			double s = FlameRays.contact(OX, OY, OZ, axis.x, axis.y, axis.z, LARGE_START, length, danger, free, ThrusterType.HYDROGEN, LARGE_RADIUS, b);
			if (Double.isNaN(s)) {
				continue;
			}
			hits++;
			double end = Math.min(danger, free);
			assertTrue(s >= LARGE_START - 1.0e-12 && s <= end + 1.0e-12, "contact hors de [s0, min(D, F)] : " + s);
			double along = (c.x - OX) * axis.x + (c.y - OY) * axis.y + (c.z - OZ) * axis.z;
			double half = size / 2.0 * (Math.abs(axis.x) + Math.abs(axis.y) + Math.abs(axis.z));
			assertTrue(along + half >= LARGE_START && along - half <= end, "boîte hors de la tranche de la zone");
			// Le point de contact est à au plus le rayon de la zone de la boîte.
			Vector3d p = new Vector3d(axis).mul(s).add(OX, OY, OZ);
			double dx = Math.max(0.0, Math.max(b.minX - p.x, p.x - b.maxX));
			double dy = Math.max(0.0, Math.max(b.minY - p.y, p.y - b.maxY));
			double dz = Math.max(0.0, Math.max(b.minZ - p.z, p.z - b.maxZ));
			assertTrue(Math.sqrt(dx * dx + dy * dy + dz * dz) <= ThrusterFlame.zoneRadius(ThrusterType.HYDROGEN, LARGE_RADIUS, s / length) + 1.0e-9);
		}
		assertTrue(hits > 20, "contacts : " + hits);
	}

	/** Boîte d'un segment élargie. */
	@Test
	void boundsEncloseTheSegment() {
		AABB box = FlameRays.bounds(1.0, 2.0, 3.0, 0.0, -1.0, 0.0, 0.5, 4.0, 0.25);
		double[] expected = {0.75, -2.25, 2.75, 1.25, 1.75, 3.25};
		double[] actual = {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ};
		for (int i = 0; i < 6; i++) {
			assertEquals(expected[i], actual[i], 1.0e-12, "borne " + i);
		}
	}
}
