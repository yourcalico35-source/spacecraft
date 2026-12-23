package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.ShipSimulation;
import com.spacecraft.ship.physics.world.IslandSimulation;
import com.spacecraft.ship.physics.world.SimBody;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Vitesses emballées de la 0.2.0 (des vaisseaux enregistrés à 235 000 m/s après un choc) : les contacts ne doivent jamais
 * s'emballer, et aucune vitesse hors bornes ne doit rester à la fin d'un tick.
 *
 * <p>Cause : le rebond d'un contact était tiré d'une vitesse qui comptait déjà les impulsions reprises des contacts préparés
 * avant lui (démarrage à chaud). Pour un corps serré entre deux faces opposées (enfoui dans le terrain, coincé dans une
 * galerie, pris entre deux vaisseaux), chaque reprise faisait « approcher » le contact d'en face, qui gagnait un rebond, repris
 * à son tour au sous-pas suivant : les impulsions étaient multipliées par près de deux à chaque sous-pas. Le rebond est
 * désormais tiré de la vitesse d'arrivée du contact au début du sous-pas ({@link ContactSolver#restitutionBias}).
 *
 * <p>Les scènes aléatoires ont aussi montré un second défaut, borné celui-là : les impulsions d'un choc reprises à trop grande
 * échelle au tick suivant ({@link ContactSolver#warmStartRatio}).
 */
class ContactRunawayTest {
	private static final int TICKS = 120;
	/** Vitesse d'après contacts tolérée (m/s) : les corps partent à 100 m/s au plus. */
	private static final double LINEAR_LIMIT = 120.0;
	/**
	 * Énergie rendue par les contacts tolérée (J/kg) : 14 m/s pour un corps reparti du repos. Un solveur sain en rend un peu
	 * (reste des impulsions reprises que huit itérations ne défont pas : jusqu'à 33 J/kg mesurés sur 3 000 scènes) ; entre
	 * vaisseaux, la sortie d'une pénétration soulève aussi le corps sans vitesse (énergie potentielle, comptée là). L'emballement
	 * se compte en millions de J/kg ; les impulsions d'un choc reprises à trop grande échelle
	 * ({@link ContactSolver#warmStartRatio}), en centaines.
	 */
	private static final double ENERGY_LIMIT = 100.0;
	/** Bornes hors d'atteinte : la simulation d'îlot montre alors ce que le solveur produit, sans rien rogner. */
	private static final ShipPhysics.Settings UNBOUNDED = new ShipPhysics.Settings(1.0e12, 1.0e12, 0.0, 0.0);
	private static final String[] TERRAINS = {"sol", "plein", "cavité", "bruit", "fente", "dalles"};
	private static BlockState stone;
	private static BlockBoxes slabBoxes;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		stone = Blocks.STONE.defaultBlockState();
		slabBoxes = BlockBoxes.of(Blocks.STONE_SLAB.defaultBlockState(), BlockPos.ZERO);
	}

	/**
	 * Vitesses maximales d'après contacts, et énergie créée par kilogramme. {@code speedChecked} : la vitesse est jugée (simulation
	 * bornée à 100 m/s avant les contacts) ; sinon seule l'énergie l'est (bornes hors d'atteinte : une chute libre de six secondes
	 * mène légitimement au-delà).
	 */
	private record Outcome(long seed, String scene, double maxLinear, double maxAngular, double energyGain, boolean speedChecked) {
		boolean offends() {
			return speedChecked && !(maxLinear <= LINEAR_LIMIT) || !(energyGain <= ENERGY_LIMIT);
		}
	}

	// --- Cas réduits --------------------------------------------------------------------------------

	/**
	 * Le cas le plus simple de l'emballement : un bloc tourné de 45° dans une galerie d'un bloc de haut (ses arêtes entrent de
	 * 0,2 bloc dans le sol et dans le plafond), lancé contre le sol. Le sol le renvoie, le plafond le retient : les deux contacts
	 * portent en même temps, l'un contre l'autre.
	 */
	@Test
	void bodySqueezedInATunnelNeverGainsEnergy() {
		SyntheticCollisionWorld tunnel = new SyntheticCollisionWorld((x, y, z) -> y == 64 ? BlockBoxes.EMPTY : BlockBoxes.FULL);
		TestShip ship = squeezed(tunnel);
		double start = ship.kineticEnergy();
		ship.ticks(20);
		assertTrue(ship.body.lastContactCount() > 0, "le corps doit toucher le sol et le plafond");
		assertTrue(ship.contactEnergyGain <= start * 0.001, String.format(Locale.ROOT,
			"énergie de %.0f J au départ, %.0f J rendus par les contacts (jusqu'à %.1f m/s et %.1f rad/s)", start, ship.contactEnergyGain,
			ship.peakContactSpeed, ship.peakContactSpin));
	}

	/** Bloc tourné de 45°, centré entre y = 64 et y = 65, lancé vers le bas à 30 m/s, en apesanteur. */
	private static TestShip squeezed(SyntheticCollisionWorld world) {
		TestShip ship = new TestShip(world).block(0, 0, 0, stone).place(8.0, 64.0, 8.0, new Quaterniond().rotationZ(Math.PI / 4.0));
		ship.probeContacts = true;
		ship.gravity = 0.0;
		ship.state.velocity.set(0.0, -30.0, 0.0);
		return ship;
	}

	/**
	 * Un bloc seul lancé de biais contre le sol tourne, juste après le choc, bien plus vite que la borne de rotation : c'est
	 * physique, mais cette vitesse est ramenée dans les bornes avant de déplacer le corps ({@link ShipSimulation#boundSpeeds}) :
	 * il n'en reste rien à la fin du tick, donc rien à sauvegarder ni à diffuser.
	 */
	@Test
	void speedsAreBackWithinBoundsAtTheEndOfEachTick() {
		TestShip probe = tumbler();
		probe.ticks(12);
		assertTrue(probe.peakContactSpin > 2.0 * Math.PI, "la scène doit dépasser la borne de rotation après un choc : "
			+ probe.peakContactSpin + " rad/s");

		TestShip ship = tumbler();
		ContactSolver solver = new ContactSolver();
		ShipPhysics.Settings settings = ShipPhysics.Settings.DEFAULT;
		for (int tick = 0; tick < 12; tick++) {
			assertTrue(ShipSimulation.tick(new TestSimBody(ship), solver, settings, TestShip.DT), "corps gelé au tick " + tick);
			assertTrue(ship.state.velocity.length() <= settings.maxLinearSpeed() * (1.0 + 1.0e-12)
				&& ship.state.angularVelocity.length() <= settings.maxAngularSpeed() * (1.0 + 1.0e-12), String.format(Locale.ROOT,
				"tick %d : %.2f m/s et %.2f rad/s en fin de tick", tick, ship.state.velocity.length(), ship.state.angularVelocity.length()));
		}
	}

	private static TestShip tumbler() {
		TestShip ship = new TestShip(SyntheticCollisionWorld.floor(64)).block(0, 0, 0, stone)
			.place(8.0, 66.0, 8.0, new Quaterniond().rotationXYZ(0.5, 0.3, 0.7));
		ship.probeContacts = true;
		ship.gravity = 0.0;
		ship.state.velocity.set(35.0, -70.0, 10.0);
		return ship;
	}

	// --- Scènes aléatoires ----------------------------------------------------------------------------

	/** Corps aléatoires posés dans ou contre un terrain aléatoire (enfouis, coincés, lancés jusqu'à 100 m/s, poussés ou non). */
	@Test
	void worldContactsNeverRunAway() {
		List<Outcome> outcomes = new ArrayList<>();
		for (long seed = 1; seed <= 600; seed++) {
			outcomes.add(againstTerrain(seed));
		}
		assertNoRunaway(outcomes);
	}

	/** Corps aléatoires parmi des vaisseaux immobiles qui les chevauchent ou les serrent, parfois deux corps simulés. */
	@Test
	void shipContactsNeverRunAway() {
		List<Outcome> outcomes = new ArrayList<>();
		for (long seed = 1; seed <= 300; seed++) {
			outcomes.add(amongShips(seed));
		}
		assertNoRunaway(outcomes);
	}

	private static void assertNoRunaway(List<Outcome> outcomes) {
		List<Outcome> offenders = new ArrayList<>(outcomes.stream().filter(Outcome::offends).toList());
		offenders.sort(Comparator.comparingDouble((Outcome o) -> -Math.max(o.maxLinear / LINEAR_LIMIT, o.energyGain / ENERGY_LIMIT)));
		double worstLinear = outcomes.stream().mapToDouble(Outcome::maxLinear).max().orElse(0.0);
		double worstAngular = outcomes.stream().mapToDouble(Outcome::maxAngular).max().orElse(0.0);
		double worstGain = outcomes.stream().mapToDouble(Outcome::energyGain).max().orElse(0.0);
		StringBuilder report = new StringBuilder(String.format(Locale.ROOT,
			"scènes %d, hors bornes %d, pire vitesse %.1f m/s, pire rotation %.1f rad/s, pire énergie créée %.0f J/kg%n", outcomes.size(),
			offenders.size(), worstLinear, worstAngular, worstGain));
		for (Outcome o : offenders.subList(0, Math.min(20, offenders.size()))) {
			report.append(String.format(Locale.ROOT, "graine %d : %.1f m/s, %.1f rad/s, +%.0f J/kg ; %s%n", o.seed, o.maxLinear, o.maxAngular,
				o.energyGain, o.scene));
		}
		System.out.print(report);
		assertTrue(offenders.isEmpty(), report.toString());
	}

	private static Outcome againstTerrain(long seed) {
		Random random = new Random(seed * 0x9E3779B97F4A7C15L);
		int kind = (int) Math.floorMod(seed, (long) TERRAINS.length);
		long noise = random.nextLong();
		double density = new double[] {0.08, 0.25, 0.5}[random.nextInt(3)];
		int gap = 1 + random.nextInt(3);
		SyntheticCollisionWorld world = switch (kind) {
			case 0 -> SyntheticCollisionWorld.floor(64);
			case 1 -> new SyntheticCollisionWorld((x, y, z) -> BlockBoxes.FULL);
			case 2 -> new SyntheticCollisionWorld((x, y, z) -> x >= 5 && x <= 11 && y >= 62 && y <= 68 && z >= 5 && z <= 11
				? BlockBoxes.EMPTY : BlockBoxes.FULL);
			case 3 -> new SyntheticCollisionWorld((x, y, z) -> hash(x, y, z, noise) < density ? BlockBoxes.FULL : BlockBoxes.EMPTY);
			case 4 -> new SyntheticCollisionWorld((x, y, z) -> y >= 64 && y < 64 + gap ? BlockBoxes.EMPTY : BlockBoxes.FULL);
			default -> new SyntheticCollisionWorld((x, y, z) -> y < 64 ? BlockBoxes.FULL : y == 64 && hash(x, y, z, noise) < 0.5
				? slabBoxes : BlockBoxes.EMPTY);
		};
		TestShip ship = blob(new TestShip(world), random, 1 + random.nextInt(random.nextBoolean() ? 6 : 40));
		ship.place(8.0 + random.nextDouble() * 2.0 - 1.0, 64.0 + random.nextDouble() * 4.0 - 1.5, 8.0 + random.nextDouble() * 2.0 - 1.0,
			rotation(random));
		ship.probeContacts = true;
		ship.gravity = random.nextBoolean() ? 9.81 : 0.0;
		launch(ship, random);
		if (random.nextBoolean()) {
			// Une fois sur deux, une poussée constante jusqu'à 300 m/s² (un petit vaisseau à pleine poussée) presse le corps
			// contre ce qui le retient.
			ship.push.set(direction(random)).mul(random.nextDouble() * 300.0 * ship.mass());
		}
		String scene = String.format(Locale.ROOT, "%s, %d blocs, gravité %.2f, poussée %.0f m/s², départ %.1f m/s et %.2f rad/s, densité %.2f, fente %d",
			TERRAINS[kind], ship.storage.blockCount(), ship.gravity, ship.push.length() / ship.mass(), ship.state.velocity.length(),
			ship.state.angularVelocity.length(), density, gap);
		for (int tick = 0; tick < TICKS && ship.peakContactSpeed <= 1000.0 && ship.peakContactSpin <= 1000.0; tick++) {
			// Au-delà, l'emballement est établi : la zone balayée d'un tick grandit avec la vitesse, inutile d'aller plus loin.
			ship.tick();
		}
		return new Outcome(seed, scene, ship.peakContactSpeed, ship.peakContactSpin, ship.contactEnergyGain / ship.mass(), true);
	}

	private static Outcome amongShips(long seed) {
		Random random = new Random(seed * 0xD1B54A32D192ED03L);
		boolean floor = random.nextBoolean();
		SyntheticCollisionWorld world = floor ? SyntheticCollisionWorld.floor(60) : new SyntheticCollisionWorld((x, y, z) -> BlockBoxes.EMPTY);
		double gravity = floor && random.nextBoolean() ? 9.81 : 0.0;
		List<TestShip> dynamic = new ArrayList<>();
		int bodies = 1 + random.nextInt(2);
		for (int i = 0; i < bodies; i++) {
			TestShip ship = blob(new TestShip(world), random, 1 + random.nextInt(20));
			ship.place(8.0 + random.nextDouble() * 3.0 - 1.5, 64.0 + random.nextDouble() * 3.0 - 1.5, 8.0 + random.nextDouble() * 3.0 - 1.5,
				rotation(random));
			ship.gravity = gravity;
			launch(ship, random);
			dynamic.add(ship);
		}
		List<IslandSimulation.Obstacle> obstacles = new ArrayList<>();
		int statics = 1 + random.nextInt(3);
		for (int j = 0; j < statics; j++) {
			// Plaques et blocs immobiles autour du point de départ : dessus, dessous, de côté, ou en plein dedans.
			TestShip obstacle = new TestShip(world).box(0, 0, 0, 2 + random.nextInt(8), random.nextInt(3), 2 + random.nextInt(8), stone);
			obstacle.place(4.0 + random.nextDouble() * 6.0 - 3.0, 61.0 + random.nextDouble() * 6.0, 4.0 + random.nextDouble() * 6.0 - 3.0,
				rotation(random));
			obstacles.add(TestSimBody.obstacle(obstacle, 1000 + j));
		}
		String scene = String.format(Locale.ROOT, "%d corps, %d obstacle(s), sol %b, gravité %.2f", bodies, statics, floor, gravity);
		double mass = dynamic.stream().mapToDouble(TestShip::mass).sum();
		double start = dynamic.stream().mapToDouble(TestShip::energy).sum();
		double peak = start;
		double maxLinear = 0.0;
		double maxAngular = 0.0;
		IslandSolver.PairCaches caches = new IslandSolver.PairCaches();
		int[] keys = new int[bodies];
		for (int tick = 0; tick < TICKS && maxLinear <= 1000.0 && maxAngular <= 1000.0; tick++) {
			List<SimBody> simulated = new ArrayList<>();
			for (int i = 0; i < bodies; i++) {
				simulated.add(new TestSimBody(dynamic.get(i)));
				keys[i] = i;
			}
			IslandSimulation.simulate(simulated, keys, obstacles, caches, UNBOUNDED, TestShip.DT);
			caches.sweep();
			peak = Math.max(peak, dynamic.stream().mapToDouble(TestShip::energy).sum());
			for (TestShip ship : dynamic) {
				maxLinear = Math.max(maxLinear, ship.state.velocity.length());
				maxAngular = Math.max(maxAngular, ship.state.angularVelocity.length());
			}
		}
		return new Outcome(seed, scene, maxLinear, maxAngular, (peak - start) / mass, false);
	}

	/** Amas connexe de {@code blocks} blocs de pierre, autour du bloc local (0, 0, 0). */
	private static TestShip blob(TestShip ship, Random random, int blocks) {
		List<int[]> cells = new ArrayList<>();
		cells.add(new int[] {0, 0, 0});
		ship.block(0, 0, 0, stone);
		while (cells.size() < blocks) {
			int[] next = cells.get(random.nextInt(cells.size())).clone();
			next[random.nextInt(3)] += random.nextBoolean() ? 1 : -1;
			if (cells.stream().noneMatch(cell -> cell[0] == next[0] && cell[1] == next[1] && cell[2] == next[2])) {
				cells.add(next);
				ship.block(next[0], next[1], next[2], stone);
			}
		}
		return ship;
	}

	private static Quaterniond rotation(Random random) {
		return random.nextInt(4) == 0 ? new Quaterniond()
			: new Quaterniond().rotationXYZ(random.nextDouble() * 6.28, random.nextDouble() * 6.28, random.nextDouble() * 6.28);
	}

	/** Vitesses de départ : une fois sur trois nulle, sinon jusqu'aux bornes de la simulation. */
	private static void launch(TestShip ship, Random random) {
		double speed = random.nextInt(3) == 0 ? 0.0 : random.nextDouble() * 100.0;
		double spin = random.nextInt(3) == 0 ? 0.0 : random.nextDouble() * Math.PI;
		ship.state.velocity.set(direction(random)).mul(speed);
		ship.state.angularVelocity.set(direction(random)).mul(spin);
	}

	private static Vector3d direction(Random random) {
		Vector3d d = new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian());
		return d.lengthSquared() < 1.0e-9 ? d.set(1.0, 0.0, 0.0) : d.normalize();
	}

	private static double hash(int x, int y, int z, long seed) {
		long h = seed ^ x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ z * 0x165667B19E3779F9L;
		h ^= h >>> 33;
		h *= 0xFF51AFD7ED558CCDL;
		h ^= h >>> 33;
		h *= 0xC4CEB9FE1A85EC53L;
		h ^= h >>> 33;
		return (h >>> 11) * 0x1.0p-53;
	}
}
