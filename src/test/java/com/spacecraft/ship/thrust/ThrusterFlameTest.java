package com.spacecraft.ship.thrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.block.ship.ThrusterVisual;
import com.spacecraft.content.block.ship.ThrusterVisuals;
import com.spacecraft.ship.control.ShipThrust;
import java.util.List;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

/**
 * Géométrie commune des flammes (THRUSTER_DAMAGE_DESIGN §3.1 et §8.1) : longueurs à pleine poussée des six propulseurs, longueur du
 * rendu égale à la longueur commune, rien sous l'intensité minimale, zone dangereuse plafonnée à 4 blocs au-delà de la face avant (D19 :
 * seul le gros hydrogène, 9,656 → 4, rapport 4 / 9,65625 à toute poussée), styles branchés sur la géométrie commune, profil de gaine
 * inchangé, chaleur (D5, distances depuis la face avant).
 */
class ThrusterFlameTest {
	/** Un propulseur : famille, rayon de bouche et profondeur {@code s0} de la face avant devant le fond de bouche (blocs). */
	private record Thruster(String name, ThrusterType type, double radius, double start) {
	}

	private static double radius(ThrusterVisual visual) {
		return visual.nozzles().getFirst().radius() / 16.0;
	}

	/**
	 * Les six propulseurs, {@code s0} relevées à la main ({@link #startsAreTheDeclaredNozzleDepths}) ; atmosphériques retournés (lot D) :
	 * bouches mesurées (creux du dos rond), rayons 2,5 et 5 px, profondeurs 0,2 et 0,4 px.
	 */
	static final List<Thruster> THRUSTERS = List.of(
		new Thruster("petit ionique", ThrusterType.ION, radius(ThrusterVisuals.SMALL_ION), 0.28125),
		new Thruster("gros ionique", ThrusterType.ION, radius(ThrusterVisuals.LARGE_ION), 0.5625),
		new Thruster("petit hydrogène", ThrusterType.HYDROGEN, radius(ThrusterVisuals.SMALL_HYDROGEN), 0.40625),
		new Thruster("gros hydrogène", ThrusterType.HYDROGEN, radius(ThrusterVisuals.LARGE_HYDROGEN), 0.84375),
		new Thruster("petit atmosphérique", ThrusterType.ATMOSPHERIC, radius(ThrusterVisuals.SMALL_ATMOSPHERIC), 0.0125),
		new Thruster("grand atmosphérique", ThrusterType.ATMOSPHERIC, radius(ThrusterVisuals.LARGE_ATMOSPHERIC), 0.025));
	/** Flammes blanches acceptées par le joueur : 1,7 bloc (petit) et 3,4 blocs (grand) à pleine poussée. */
	private static final double[] FULL_LENGTHS = {1.875, 3.84, 3.35, 10.5, 1.7, 3.4};
	/** Zone dangereuse {@code D'(1)} au-delà de la face avant (D19), relevée à la main : {@code L(1) − s0}, plafonnée à 4. */
	private static final double[] FULL_DANGER = {1.59375, 3.28125, 2.94375, 4.0, 1.6875, 3.375};
	private static final double[] INTENSITIES = {0.01, 0.02, 0.1, 0.25, 0.5, 0.81, 1.0};
	/**
	 * Flamme blanche (lot D) : {@code k} choisi pour 1,7 et 3,4 blocs à pleine poussée avec les bouches mesurées (1,7 / 0,15625) ; gaine
	 * réglée sur capture pour couvrir le disque sombre de la sortie sans déborder grossièrement de la nacelle.
	 */
	private static final double ATMOSPHERIC_LENGTH_FACTOR = 10.88;
	private static final double ATMOSPHERIC_SHEATH_WIDTH = 4.0;
	/** Intensités des longueurs relevées à la main ({@link #LITERAL_LENGTHS}) : facteurs {@code 0,2 + 0,8·√I} = 0,28 / 0,6 / 0,92 / 1. */
	private static final double[] LITERAL_INTENSITIES = {0.01, 0.25, 0.81, 1.0};
	private static final double LITERAL_TOLERANCE = 1.0e-6;
	/**
	 * Longueurs attendues (blocs), calculées à la main ({@code r × k × facteur}), par propulseur puis par intensité ; à
	 * {@link #LITERAL_TOLERANCE} près (rayons de bouche déclarés en {@code float} : 6,7 px n'est pas exact).
	 */
	private static final double[][] LITERAL_LENGTHS = {
		{0.525, 1.125, 1.725, 1.875},
		{1.07625, 2.30625, 3.53625, 3.84375},
		{0.938, 2.01, 3.082, 3.35},
		{2.94, 6.3, 9.66, 10.5},
		{0.476, 1.02, 1.564, 1.7},
		{0.952, 2.04, 3.128, 3.4}};
	/**
	 * Zones dangereuses {@code D'(I)} attendues (blocs au-delà de la face avant), calculées à la main ({@code (L(I) − s0) × min(1,
	 * 4 / (L(1) − s0))} : facteur 4 / 9,65625 pour le gros hydrogène, 1 sinon), par propulseur puis par intensité. Atmosphériques :
	 * {@code L(I) − 0,0125} et {@code L(I) − 0,025}.
	 */
	private static final double[][] LITERAL_DANGER = {
		{0.24375, 0.84375, 1.44375, 1.59375},
		{0.51375, 1.74375, 2.97375, 3.28125},
		{0.53175, 1.60375, 2.67575, 2.94375},
		{0.868349515, 2.260194175, 3.652038835, 4.0},
		{0.4635, 1.0075, 1.5515, 1.6875},
		{0.927, 2.015, 3.103, 3.375}};

	@Test
	void lengthsAtFullThrust() {
		for (int i = 0; i < THRUSTERS.size(); i++) {
			Thruster thruster = THRUSTERS.get(i);
			assertEquals(FULL_LENGTHS[i], ThrusterFlame.length(thruster.type(), thruster.radius(), 1.0), 0.01, thruster.name());
			// Au-delà de la pleine poussée, la longueur reste bornée.
			assertEquals(LITERAL_LENGTHS[i][3], ThrusterFlame.length(thruster.type(), thruster.radius(), 3.0), LITERAL_TOLERANCE,
				thruster.name() + " : intensité bornée à 1");
			for (int j = 0; j < LITERAL_INTENSITIES.length; j++) {
				assertEquals(LITERAL_LENGTHS[i][j], ThrusterFlame.length(thruster.type(), thruster.radius(), LITERAL_INTENSITIES[j]), LITERAL_TOLERANCE,
					thruster.name() + " à I = " + LITERAL_INTENSITIES[j]);
			}
		}
	}

	/** Le rendu dessine la longueur commune, flamme blanche de l'atmosphérique comprise. */
	@Test
	void plumeLengthIsTheCommonLength() {
		for (Thruster thruster : THRUSTERS) {
			PlumeStyle style = PlumeStyle.of(thruster.type());
			assertNotNull(style, thruster.name() + " : flamme dessinée");
			int i = THRUSTERS.indexOf(thruster);
			for (int j = 0; j < LITERAL_INTENSITIES.length; j++) {
				double intensity = LITERAL_INTENSITIES[j];
				assertEquals(LITERAL_LENGTHS[i][j], PlumeGeometry.length(style, thruster.radius(), intensity, 0.0), LITERAL_TOLERANCE,
					thruster.name() + " à I = " + intensity);
			}
			// Scintillement de +10 % et de −12 % à I = 0,25 (valeurs relevées à la main).
			double[] flickerUp = {1.2375, 2.536875, 2.211, 6.93, 1.122, 2.244};
			double[] flickerDown = {0.99, 2.0295, 1.7688, 5.544, 0.8976, 1.7952};
			assertEquals(flickerUp[i], PlumeGeometry.length(style, thruster.radius(), 0.25, 0.1), LITERAL_TOLERANCE, thruster.name() + " : scintillement");
			assertEquals(flickerDown[i], PlumeGeometry.length(style, thruster.radius(), 0.25, -0.12), LITERAL_TOLERANCE, thruster.name() + " : scintillement");
		}
	}

	@Test
	void nothingUnderTheMinimumIntensity() {
		for (Thruster thruster : THRUSTERS) {
			for (double intensity : new double[] {0.0, 0.005, 0.0099, -1.0, Double.NaN}) {
				assertEquals(0.0, ThrusterFlame.length(thruster.type(), thruster.radius(), intensity), thruster.name() + " à I = " + intensity);
				assertEquals(0.0, ThrusterFlame.dangerLength(thruster.type(), thruster.radius(), thruster.start(), intensity),
					thruster.name() + " à I = " + intensity);
			}
			assertEquals(0.0, ThrusterFlame.length(thruster.type(), 0.0, 1.0), thruster.name() + " : rayon nul");
			assertEquals(0.0, ThrusterFlame.dangerLength(thruster.type(), 0.0, thruster.start(), 1.0), thruster.name() + " : rayon nul");
			assertEquals(0.0, ThrusterFlame.dangerLength(thruster.type(), thruster.radius(), Double.NaN, 1.0), thruster.name() + " : s0 inconnue");
		}
		assertTrue(ThrusterFlame.length(ThrusterType.ION, 0.3125, PlumeGeometry.MIN_INTENSITY) > 0.0, "à l'intensité minimale, une flamme");
		// Flamme qui ne dépasse pas la face avant (petit ionique, I = 0,01 : L = 0,525) : aucune zone.
		assertEquals(0.0, ThrusterFlame.dangerLength(ThrusterType.ION, radius(ThrusterVisuals.SMALL_ION), 0.6, 0.01), "flamme cachée dans la tuyère");
		assertEquals(0.6, ThrusterFlame.dangerReach(ThrusterType.ION, radius(ThrusterVisuals.SMALL_ION), 0.6, 0.01), "portée sans zone : s0");
	}

	/** Profondeurs {@code s0} relevées à la main : celles des tuyères déclarées ({@code nozzle.z / 16}). */
	@Test
	void startsAreTheDeclaredNozzleDepths() {
		List<ThrusterVisual> visuals = List.of(ThrusterVisuals.SMALL_ION, ThrusterVisuals.LARGE_ION, ThrusterVisuals.SMALL_HYDROGEN,
			ThrusterVisuals.LARGE_HYDROGEN, ThrusterVisuals.SMALL_ATMOSPHERIC, ThrusterVisuals.LARGE_ATMOSPHERIC);
		for (int i = 0; i < visuals.size(); i++) {
			// Profondeurs déclarées en float : 0,2 et 0,4 px ne sont pas exacts.
			assertEquals(THRUSTERS.get(i).start(), FlameRays.start(visuals.get(i).nozzles().getFirst()), 1.0e-8, THRUSTERS.get(i).name());
		}
	}

	/**
	 * D19, comptée depuis la face avant (relecture des lots B) : au plus 4 blocs dangereux au-delà de la face à pleine poussée, dans la
	 * même proportion de la partie visible de la flamme à toute poussée ; valeurs relevées à la main ({@link #LITERAL_DANGER}).
	 */
	@Test
	void dangerZoneIsCappedAtFourBlocksBeyondTheFace() {
		for (int i = 0; i < THRUSTERS.size(); i++) {
			Thruster thruster = THRUSTERS.get(i);
			assertEquals(FULL_DANGER[i], ThrusterFlame.dangerLength(thruster.type(), thruster.radius(), thruster.start(), 1.0), LITERAL_TOLERANCE,
				thruster.name());
			for (int j = 0; j < LITERAL_INTENSITIES.length; j++) {
				assertEquals(LITERAL_DANGER[i][j], ThrusterFlame.dangerLength(thruster.type(), thruster.radius(), thruster.start(),
					LITERAL_INTENSITIES[j]), LITERAL_TOLERANCE, thruster.name() + " à I = " + LITERAL_INTENSITIES[j]);
				assertEquals(thruster.start() + LITERAL_DANGER[i][j], ThrusterFlame.dangerReach(thruster.type(), thruster.radius(), thruster.start(),
					LITERAL_INTENSITIES[j]), LITERAL_TOLERANCE, thruster.name() + " : portée à I = " + LITERAL_INTENSITIES[j]);
			}
			boolean capped = thruster.name().equals("gros hydrogène");
			for (double intensity : INTENSITIES) {
				double beyond = ThrusterFlame.length(thruster.type(), thruster.radius(), intensity) - thruster.start();
				double danger = ThrusterFlame.dangerLength(thruster.type(), thruster.radius(), thruster.start(), intensity);
				String what = thruster.name() + " à I = " + intensity;
				assertTrue(danger <= 4.0 + 1.0e-12, what + " : " + danger);
				if (capped) {
					assertEquals(4.0 / 9.65625, danger / beyond, 1.0e-12, what);
				} else {
					assertEquals(Math.max(0.0, beyond), danger, 1.0e-12, what + " : toute la partie visible est dangereuse");
				}
			}
		}
		assertEquals(4.0, ThrusterFlame.dangerLength(ThrusterType.HYDROGEN, radius(ThrusterVisuals.LARGE_HYDROGEN), 0.84375, 1.0), 1.0e-12,
			"4 blocs pile au-delà de la face");
		assertEquals(4.84375, ThrusterFlame.dangerReach(ThrusterType.HYDROGEN, radius(ThrusterVisuals.LARGE_HYDROGEN), 0.84375, 1.0), 1.0e-12,
			"portée depuis le fond de bouche");
		assertEquals(10.5, ThrusterFlame.length(ThrusterType.HYDROGEN, radius(ThrusterVisuals.LARGE_HYDROGEN), 1.0), 1.0e-12,
			"la flamme visible garde sa longueur");
	}

	@Test
	void stylesTakeTheirGeometryFromTheFlame() {
		assertEquals(ThrusterFlame.of(ThrusterType.ION).lengthFactor(), PlumeStyle.ION.lengthFactor());
		assertEquals(ThrusterFlame.of(ThrusterType.ION).sheathWidth(), PlumeStyle.ION.sheathWidth());
		assertEquals(ThrusterFlame.of(ThrusterType.HYDROGEN).lengthFactor(), PlumeStyle.HYDROGEN.lengthFactor());
		assertEquals(ThrusterFlame.of(ThrusterType.HYDROGEN).sheathWidth(), PlumeStyle.HYDROGEN.sheathWidth());
		assertEquals(ThrusterFlame.of(ThrusterType.ATMOSPHERIC).lengthFactor(), PlumeStyle.ATMOSPHERIC.lengthFactor());
		assertEquals(ThrusterFlame.of(ThrusterType.ATMOSPHERIC).sheathWidth(), PlumeStyle.ATMOSPHERIC.sheathWidth());
		assertSame(PlumeStyle.ION, PlumeStyle.of(ThrusterType.ION));
		assertSame(PlumeStyle.HYDROGEN, PlumeStyle.of(ThrusterType.HYDROGEN));
		assertSame(PlumeStyle.ATMOSPHERIC, PlumeStyle.of(ThrusterType.ATMOSPHERIC));
		assertEquals(new ThrusterFlame.Profile(6.0, 1.25), ThrusterFlame.of(ThrusterType.ION));
		assertEquals(new ThrusterFlame.Profile(8.0, 1.4), ThrusterFlame.of(ThrusterType.HYDROGEN));
		assertEquals(new ThrusterFlame.Profile(ATMOSPHERIC_LENGTH_FACTOR, ATMOSPHERIC_SHEATH_WIDTH), ThrusterFlame.of(ThrusterType.ATMOSPHERIC));
	}

	/** Le profil déplacé de {@code PlumeGeometry} rend les mêmes valeurs que l'ancienne formule. */
	@Test
	void sheathProfileIsUnchanged() {
		for (int k = 0; k <= 4000; k++) {
			double t = k / 4000.0;
			double old = Math.pow(1.0 - t, 0.6) * (0.35 + 0.65 * Math.min(1.0, t * 6.0 + 0.55));
			assertEquals(old, ThrusterFlame.sheathProfile(t), 1.0e-9, "t = " + t);
		}
		for (int segments : new int[] {PlumeGeometry.SEGMENTS, PlumeGeometry.CORE_SEGMENTS, PlumeGeometry.FAR_SEGMENTS}) {
			for (int k = 0; k <= segments; k++) {
				double t = (double) k / segments;
				double old = Math.pow(1.0 - t, 0.6) * (0.35 + 0.65 * Math.min(1.0, t * 6.0 + 0.55));
				assertEquals(old, ThrusterFlame.sheathProfile(t), 1.0e-9, segments + " segments, rangée " + k);
			}
		}
		assertEquals(0.0, ThrusterFlame.sheathProfile(1.0));
		assertEquals(0.0, ThrusterFlame.sheathProfile(1.5), "au-delà du bout");
		assertEquals(0.0, ThrusterFlame.sheathProfile(Double.NaN));
		assertEquals(ThrusterFlame.sheathProfile(0.0), ThrusterFlame.sheathProfile(-0.3), "en deçà de la bouche : ramené à 0");
		// Coude au point où 6t + 0,55 = 1 : croissant avant, décroissant après.
		assertEquals(0.075, ThrusterFlame.SHEATH_PROFILE_PEAK, 1.0e-6);
		assertEquals(Math.pow(0.925, 0.6), ThrusterFlame.SHEATH_PROFILE_MAX, 1.0e-9);
		for (int k = 0; k <= 1000; k++) {
			assertTrue(ThrusterFlame.sheathProfile(k / 1000.0) <= ThrusterFlame.SHEATH_PROFILE_MAX + 1.0e-12);
		}
	}

	/** Rayon de la zone : la moitié de la largeur dessinée de la gaine (D4). */
	@Test
	void zoneRadiusIsHalfTheDrawnSheath() {
		for (Thruster thruster : THRUSTERS) {
			double sheath = ThrusterFlame.of(thruster.type()).sheathWidth();
			for (int k = 0; k <= 20; k++) {
				double t = k / 20.0;
				assertEquals(0.5 * sheath * thruster.radius() * ThrusterFlame.sheathProfile(t), ThrusterFlame.zoneRadius(thruster.type(), thruster.radius(), t),
					1.0e-12, thruster.name() + " t = " + t);
			}
			assertEquals(0.5 * sheath * thruster.radius() * ThrusterFlame.SHEATH_PROFILE_MAX,
				ThrusterFlame.maxZoneRadius(thruster.type(), thruster.radius()), 1.0e-12, thruster.name());
		}
		assertEquals(0.877, ThrusterFlame.maxZoneRadius(ThrusterType.HYDROGEN, radius(ThrusterVisuals.LARGE_HYDROGEN)), 0.001, "gros hydrogène");
		assertEquals(0.186, ThrusterFlame.maxZoneRadius(ThrusterType.ION, radius(ThrusterVisuals.SMALL_ION)), 0.001, "petit ionique");
	}

	/** D5 : pleine chaleur à la bouche d'une zone de 4 blocs, plancher de 0,25 jusqu'au bout, rien au-delà. */
	@Test
	void heatFallsAlongTheDangerZone() {
		assertEquals(1.0, ThrusterFlame.heat(4.0, 0.0), 1.0e-12);
		assertEquals(0.625, ThrusterFlame.heat(4.0, 2.0), 1.0e-12);
		// Distances depuis la face avant : petit ionique à pleine poussée (D' = 1,59375) à la sortie ; gros hydrogène à 0,2 de la face.
		assertEquals(0.548828125, ThrusterFlame.heat(1.59375, 0.0), 1.0e-12);
		assertEquals(0.9625, ThrusterFlame.heat(4.0, 0.2), 1.0e-12);
		for (double danger : new double[] {1.875, 3.35, 4.0, 10.5}) {
			for (double d : new double[] {danger, danger + 0.01, danger + 5.0, Double.NaN}) {
				assertEquals(0.0, ThrusterFlame.heat(danger, d), "D = " + danger + ", d = " + d);
			}
			assertEquals(ThrusterFlame.HEAT_FLOOR, ThrusterFlame.heat(danger, danger - 1.0e-9), 1.0e-6, "plancher au bout de la zone");
			double previous = Double.POSITIVE_INFINITY;
			for (int k = 0; k < 100; k++) {
				double h = ThrusterFlame.heat(danger, danger * k / 100.0);
				assertTrue(h <= previous + 1.0e-12 && h >= ThrusterFlame.HEAT_FLOOR && h <= 1.0, "D = " + danger + ", décroissante dans [0,25 ; 1]");
				previous = h;
			}
		}
		assertEquals(0.0, ThrusterFlame.heat(0.0, 0.0), "zone vide");
		// Zone plus longue que la référence : pleine chaleur sur les premiers blocs.
		assertEquals(1.0, ThrusterFlame.heat(10.5, 3.0), 1.0e-12);
	}

	/** Intensité serveur : la pose quantifiée, commande de la direction de poussée × facteur de la famille. */
	@Test
	void intensityReadsTheQuantizedPose() {
		double[] throttle = new double[ShipThrust.DIRECTIONS];
		throttle[Direction.UP.ordinal()] = 0.5;
		throttle[Direction.NORTH.ordinal()] = 1.0;
		ShipThrust thrust = ShipThrust.of(throttle, 0.25, 0.8, 1.0);
		assertEquals(128.0 / 255.0 * 204.0 / 255.0, ThrusterFlame.intensity(thrust, ThrusterType.ION, Direction.UP), 1.0e-12);
		assertEquals(1.0, ThrusterFlame.intensity(thrust, ThrusterType.HYDROGEN, Direction.NORTH), 1.0e-12);
		assertEquals(64.0 / 255.0, ThrusterFlame.intensity(thrust, ThrusterType.ATMOSPHERIC, Direction.NORTH), 1.0e-12);
		assertEquals(0.0, ThrusterFlame.intensity(thrust, ThrusterType.ION, Direction.DOWN), "pas de commande vers le bas");
		assertEquals(0.0, ThrusterFlame.intensity(thrust.withoutCommands(), ThrusterType.HYDROGEN, Direction.NORTH));
	}
}
