package com.spacecraft.test.client;

import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.check;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.look;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.thrustOf;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.ship.ThrusterPlumeRenderer;
import com.spacecraft.client.ship.ClientThrust;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.thrust.PlumeGeometry;
import com.spacecraft.ship.thrust.PlumeStyle;
import com.spacecraft.ship.thrust.ThrusterIndex;
import com.spacecraft.test.FootprintThrusters;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Occultation de la flamme dessinée (THRUSTER_DAMAGE_DESIGN D14, §3.9 lot F, critère §8.3) ; captures {@code occlusion_*} dans
 * build/run/clientGameTest/screenshots (préfixe {@code compat_} avec {@code -PwithCompatMods=sodium,iris}). Vaisseaux d'essai de
 * {@link ThrusterEffectsClientGameTest} (avant au nord contre un mur, tuyères au sud), à hydrogène (intensité 1 au sol), dans
 * l'overworld en plein jour :
 *
 * <ol>
 *   <li>gros hydrogène à l'air libre : {@code F} infinie, flamme dessinée entière (longueur mesurée sur les sommets = {@code L}) ;</li>
 *   <li>gros hydrogène devant un mur de pierre à 1 bloc de sa face avant : {@code F} à l'entrée du mur, flamme dessinée
 *       {@code ≤ F + 0,1} ; occultation coupée puis rétablie (captures avant et après) : derrière le mur, la flamme disparaît (pixels) ;</li>
 *   <li>petit hydrogène, mur à 1 bloc ; obstacle sur un autre vaisseau ; obstacle sur le vaisseau lui-même (trois repères) ;</li>
 *   <li>petit ionique (sans voile) et petit atmosphérique (voile, gaine large) devant un mur ;</li>
 *   <li>gros hydrogène qui fonce sur un mur à 10 m/s : la flamme ne le traverse jamais de plus que la tolérance de pose (réévaluation
 *       quand le vaisseau bouge, pas seulement tous les 4 ticks) ;</li>
 *   <li>64 petits hydrogènes devant un mur, puis à l'air libre : coût du calcul de {@code F} au tick (cible 0,1 ms) et du rendu ; entre
 *       les deux, budget client abaissé à une lecture par tick : un vaisseau placé après eux dans la file n'est pas affamé (première
 *       évaluation du tick menée au bout, reprise au vaisseau qui suit celui interrompu).</li>
 * </ol>
 */
public class ThrusterOcclusionClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final String TAG = "[ThrusterOcclusion]";
	/** Commande imposée par vaisseau, appliquée à chaque fin de tick serveur, réservoirs d'hydrogène remplis. */
	private static final Map<Integer, PilotInput> DRIVEN = new ConcurrentHashMap<>();
	/**
	 * Mouvement imposé par vaisseau, à chaque fin de tick serveur : pose {@code départ + vitesse·t} (rotation de départ) et vitesse
	 * (m/s) ; la poussée du vaisseau, bien plus forte que ce qu'il faut pour le tenir, n'y change rien.
	 */
	private record Motion(Vector3d start, Quaterniond rotation, Vector3d velocity, int[] ticks) {
	}

	private static final Map<Integer, Motion> MOVING = new ConcurrentHashMap<>();
	private static boolean driverRegistered;
	private static final PilotInput FULL = new PilotInput(0, 0, 1, 0, 0, 0);
	/** Tolérance du critère §8.3 : flamme dessinée au plus F + 0,1. */
	private static final double DRAWN_TOLERANCE = 0.1;
	/** Écart admis entre F et l'entrée attendue de l'obstacle (contact du vaisseau contre son mur, arrondis). */
	private static final double FREE_TOLERANCE = 0.05;
	/** Cible du calcul de F au tick pour 64 bouches (THRUSTER_DAMAGE_DESIGN §8.4) ; échec au double. */
	private static final double OCCLUSION_TARGET_MS = 0.1;

	private static final BlockPos OPEN_LARGE = new BlockPos(0, GROUND + 4, 30);
	private static final BlockPos WALLED_LARGE = new BlockPos(24, GROUND + 4, 30);
	private static final BlockPos WALLED_SMALL = new BlockPos(48, GROUND + 4, 30);
	private static final BlockPos OTHER_SHIP = new BlockPos(64, GROUND + 4, 30);
	private static final BlockPos OWN_SHIP = new BlockPos(80, GROUND + 4, 30);
	private static final BlockPos FLEET = new BlockPos(0, GROUND + 4, 70);
	private static final BlockPos ION_SHIP = new BlockPos(48, GROUND + 4, 50);
	private static final BlockPos ATMO_SHIP = new BlockPos(64, GROUND + 4, 50);
	private static final BlockPos RUSHING = new BlockPos(40, GROUND + 4, 90);
	/** Vaisseau placé après la flotte dans la file (identifiant plus grand) : famine du budget client. */
	private static final BlockPos LATE_SHIP = new BlockPos(24, GROUND + 4, 70);
	/** Vitesse du gros hydrogène qui fonce sur son mur (m/s) : un demi-bloc par tick. */
	private static final double RUSH_SPEED = 10.0;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		registerDriver();
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			world.getConnection().waitForChunksRender();
			largeHydrogen(context, world, server);
			smallObstacles(context, world, server);
			otherFamilies(context, world, server);
			rushing(context, world, server);
			fleet(context, world, server);
		} finally {
			DRIVEN.clear();
			MOVING.clear();
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				ClientThrust.setOcclusionEnabled(true);
				TestHooks.setClientFlameCellBudget(0);
				ThrusterPlumeRenderer.setLengthProbe(Integer.MIN_VALUE);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	private static void registerDriver() {
		if (driverRegistered) {
			return;
		}
		driverRegistered = true;
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			if (DRIVEN.isEmpty() && MOVING.isEmpty()) {
				return;
			}
			for (ServerLevel level : server.getAllLevels()) {
				for (Map.Entry<Integer, Motion> entry : MOVING.entrySet()) {
					if (level.getEntity(entry.getKey()) instanceof ShipEntity ship && !ship.isRemoved()) {
						Motion motion = entry.getValue();
						double seconds = ++motion.ticks()[0] / 20.0;
						ship.setPose(new Vector3d(motion.velocity()).mul(seconds).add(motion.start()), motion.rotation());
						ship.setVelocity(motion.velocity());
						ship.setAngularVelocity(new Vector3d());
					}
				}
				for (Map.Entry<Integer, PilotInput> entry : DRIVEN.entrySet()) {
					if (level.getEntity(entry.getKey()) instanceof ShipEntity ship && !ship.isRemoved()) {
						ship.applyPilotInput(entry.getValue(), false);
						// Carburant tenu plein : la flamme reste à pleine poussée tout le test.
						for (SEBlockEntity blockEntity : ship.blockEntityHost().blockEntities()) {
							if (blockEntity instanceof GasTankBlockEntity tank && tank.gas() == GasType.HYDROGEN) {
								tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
							}
						}
					}
				}
			}
		});
	}

	// --- Gros hydrogène -----------------------------------------------------------------------------------------

	/**
	 * Gros hydrogène (L ≈ 10,5) à l'air libre, puis devant un mur de pierre 5 × 5 à 1 bloc de sa face avant : captures avant (occultation
	 * coupée) et après ; la flamme derrière le mur s'éteint à l'image.
	 */
	private static void largeHydrogen(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Block block = ModBlocks.LARGE_HYDROGEN_THRUSTER;
		BlockPos main = ThrusterEffectsClientGameTest.largeMain(block);
		ThrusterAnchors.Mouth anchor = ThrusterEffectsClientGameTest.anchors(block, main).mouths().getFirst();
		int open = ThrusterEffectsClientGameTest.walledLargeShip(server, Level.OVERWORLD, block, OPEN_LARGE);
		int walled = ThrusterEffectsClientGameTest.walledLargeShip(server, Level.OVERWORLD, block, WALLED_LARGE);
		// Face avant de l'empreinte en z = 6 (local) : mur dans le monde en z = 7, centré sur l'axe de la bouche.
		int wallZ = 7;
		stoneWall(server, WALLED_LARGE, anchor, wallZ, 2);
		context.waitTicks(10);
		DRIVEN.put(open, FULL);
		DRIVEN.put(walled, FULL);
		context.waitTicks(30);
		world.getConnection().waitForChunksRender();

		// Air libre : F infinie, flamme dessinée entière.
		Vec3 openMouth = ThrusterEffectsClientGameTest.mouth(OPEN_LARGE, block, main);
		look(server, openMouth.add(10.0, 4.0, 2.0), openMouth.add(0.0, 0.0, 4.5));
		ThrusterEffectsClientGameTest.shot(context, world, "occlusion_01_gros_hydrogene_air_libre");
		check(Double.isInfinite(freeLength(context, open)), "air libre : F = " + freeLength(context, open) + " au lieu de l'infini");
		ThrusterPlumeRenderer.LengthStats openStats = probe(context, open);
		SpaceCraft.LOGGER.info("{} gros hydrogène à l'air libre : {}", TAG, openStats);
		check(openStats.mouths() > 0, "air libre : aucune bouche mesurée");
		check(openStats.maxShortfall() < 1.0e-3 && openStats.maxError() < 1.0e-3, "air libre : flamme raccourcie " + openStats);
		check(openStats.maxDrawn() > 10.0, "air libre : flamme de " + openStats.maxDrawn() + " blocs (gros hydrogène ≈ 10,5 attendus)");

		// Mur à 1 bloc : F à son entrée ; flamme coupée, profil inchangé.
		double expected = wallZ - anchor.z();
		double wallWorldZ = WALLED_LARGE.getZ() + wallZ;
		double[] measured = measure(context, walled, anchor, minecraft -> wallWorldZ);
		double free = measured[0];
		Vec3 mouth = ThrusterEffectsClientGameTest.mouth(WALLED_LARGE, block, main);
		Vec3 eye = mouth.add(7.0, 4.0, 1.0);
		Vec3 target = mouth.add(0.0, 0.0, 3.0);
		// Point de l'axe 2,5 blocs derrière le mur (épaisseur 1) : la flamme n'y est que sans occultation.
		Vec3 behind = mouth.add(0.0, 0.0, expected + 3.5);
		look(server, eye, target);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s gros hydrogène, mur à 1 bloc : F = %.4f (entrée du mur %.4f sur la pose, %.4f posé)", TAG,
			free, measured[1], expected));
		check(Math.abs(free - measured[1]) < FREE_TOLERANCE, "mur : F = " + free + " au lieu de " + measured[1]);
		ThrusterPlumeRenderer.LengthStats wallStats = probe(context, walled);
		SpaceCraft.LOGGER.info("{} gros hydrogène, mur à 1 bloc : {}", TAG, wallStats);
		check(wallStats.mouths() > 0, "mur : aucune bouche mesurée");
		check(wallStats.maxOverFree() <= DRAWN_TOLERANCE, "mur : flamme dessinée au-delà de F + 0,1 : " + wallStats);
		check(wallStats.maxDrawn() <= free + DRAWN_TOLERANCE && wallStats.maxError() < 1.0e-3, "mur : longueur dessinée " + wallStats);

		// Avant / après : occultation coupée (la flamme traverse le mur), puis rétablie.
		context.runOnClient(minecraft -> ClientThrust.setOcclusionEnabled(false));
		context.waitTicks(2);
		Path before = shot(context, world, "occlusion_02_gros_hydrogene_mur_avant");
		ThrusterPlumeRenderer.LengthStats offStats = probe(context, walled);
		double warmBefore = warmth(context, before, behind);
		context.runOnClient(minecraft -> ClientThrust.setOcclusionEnabled(true));
		context.waitTicks(2);
		Path after = shot(context, world, "occlusion_03_gros_hydrogene_mur_apres");
		double warmAfter = warmth(context, after, behind);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s derrière le mur : chaleur (R − B) %.1f sans occultation, %.1f avec ; flamme sans occultation"
			+ " %.2f blocs", TAG, warmBefore, warmAfter, offStats.maxDrawn()));
		check(offStats.maxDrawn() > 10.0, "sans occultation : la flamme doit traverser le mur (" + offStats + ")");
		check(warmBefore - warmAfter > 8.0, String.format(Locale.ROOT, "derrière le mur : %.1f avant, %.1f après (la flamme doit y disparaître)",
			warmBefore, warmAfter));
		double[] restored = measure(context, walled, anchor, minecraft -> wallWorldZ);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s occultation rétablie : F = %.4f (entrée du mur %.4f sur la pose)", TAG, restored[0],
			restored[1]));
		check(Math.abs(restored[0] - restored[1]) < FREE_TOLERANCE, "occultation rétablie : F = " + restored[0] + " au lieu de " + restored[1]);
		DRIVEN.put(open, PilotInput.ZERO);
		DRIVEN.put(walled, PilotInput.ZERO);
		context.waitTicks(20);
	}

	// --- Petits hydrogènes : trois repères -----------------------------------------------------------------------

	/**
	 * Petit hydrogène (L ≈ 3,35) : mur de pierre à 1 bloc de sa face avant (monde) ; plaque d'un autre vaisseau à 2 blocs ; bras de son
	 * propre vaisseau à 1 bloc. Dans chaque cas, F à l'entrée de l'obstacle et flamme dessinée ≤ F + 0,1.
	 */
	private static void smallObstacles(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Block block = ModBlocks.HYDROGEN_THRUSTER;
		BlockPos main = new BlockPos(0, 0, 2);
		ThrusterAnchors.Mouth anchor = ThrusterEffectsClientGameTest.anchors(block, main).mouths().getFirst();
		// Monde : mur en z = 5 (face avant en z = 4).
		int walled = ThrusterEffectsClientGameTest.walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 1, WALLED_SMALL,
			ship -> {
			});
		stoneWall(server, WALLED_SMALL, anchor, 5, 2);
		// Autre vaisseau : plaque d'armure 3 × 3 en z = 6, centrée sur l'axe.
		int carrier = ThrusterEffectsClientGameTest.walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 1, OTHER_SHIP,
			ship -> {
			});
		ShipBlockStorage plate = new ShipBlockStorage();
		for (int x = 0; x < 3; x++) {
			for (int y = 0; y < 3; y++) {
				plate.setBlockState(new BlockPos(x, y, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		int obstacle = ThrusterEffectsClientGameTest.spawn(server, Level.OVERWORLD, plate, OTHER_SHIP.offset((int) Math.floor(anchor.x()) - 1,
			(int) Math.floor(anchor.y()) - 1, 6), ship -> {
			});
		// Le vaisseau lui-même : bras d'armure qui part de la coque (x = 2) et passe devant la tuyère en z = 5.
		ShipBlockStorage own = ThrusterEffectsClientGameTest.testShip(ThrusterEffectsClientGameTest.Kind.HYDROGEN, 1);
		for (BlockPos arm : new BlockPos[] {new BlockPos(2, 0, 2), new BlockPos(2, 0, 3), new BlockPos(2, 0, 4), new BlockPos(2, 0, 5),
			new BlockPos(1, 0, 5), new BlockPos(0, 0, 5)}) {
			own.setBlockState(arm, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		ThrusterEffectsClientGameTest.wall(server, Level.OVERWORLD, OWN_SHIP, 3, 4);
		int self = ThrusterEffectsClientGameTest.spawn(server, Level.OVERWORLD, own, OWN_SHIP, ship -> {
		});
		context.waitTicks(10);
		for (int id : new int[] {walled, carrier, self}) {
			DRIVEN.put(id, FULL);
		}
		context.waitTicks(30);
		world.getConnection().waitForChunksRender();
		/** {@code plane} : z monde de la face de l'obstacle côté flamme, lue côté client au moment de la mesure. */
		record Case(String name, String shot, BlockPos origin, int ship, java.util.function.ToDoubleFunction<Minecraft> plane) {
		}
		for (Case test : List.of(new Case("monde, mur à 1 bloc", "occlusion_04_petit_hydrogene_mur_1_bloc", WALLED_SMALL, walled,
				minecraft -> WALLED_SMALL.getZ() + 5.0),
			new Case("autre vaisseau, plaque à 2 blocs", "occlusion_05_petit_hydrogene_autre_vaisseau", OTHER_SHIP, carrier,
				minecraft -> ((ShipEntity) minecraft.level.getEntity(obstacle)).getTransform().localToWorld(1.5, 1.5, 0.0, new Vector3d()).z),
			new Case("même vaisseau, bras à 1 bloc", "occlusion_06_petit_hydrogene_meme_vaisseau", OWN_SHIP, self,
				minecraft -> ((ShipEntity) minecraft.level.getEntity(self)).getTransform().localToWorld(anchor.x(), anchor.y(), 5.0, new Vector3d()).z))) {
			Vec3 mouth = ThrusterEffectsClientGameTest.center(test.origin(), anchor.x(), anchor.y(), anchor.z());
			look(server, mouth.add(3.2, 2.2, 0.6), mouth.add(0.0, 0.0, 1.4));
			ThrusterEffectsClientGameTest.shot(context, world, test.shot());
			double[] measured = measure(context, test.ship(), anchor, test.plane());
			double free = measured[0];
			ThrusterPlumeRenderer.LengthStats stats = probe(context, test.ship());
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s petit hydrogène, %s : F = %.4f (attendu %.4f), %s", TAG, test.name(), free,
				measured[1], stats));
			check(Math.abs(free - measured[1]) < FREE_TOLERANCE, test.name() + " : F = " + free + " au lieu de " + measured[1]);
			check(stats.mouths() > 0 && stats.maxOverFree() <= DRAWN_TOLERANCE, test.name() + " : flamme au-delà de F + 0,1 : " + stats);
			check(stats.maxError() < 1.0e-3, test.name() + " : longueur dessinée ≠ min(L, F) : " + stats);
		}
		check(context.computeOnClient(minecraft -> minecraft.level.getEntity(obstacle) instanceof ShipEntity), "plaque : vaisseau absent côté client");
		for (int id : new int[] {walled, carrier, self}) {
			DRIVEN.put(id, PilotInput.ZERO);
		}
		context.waitTicks(20);
	}

	// --- Ionique et atmosphérique --------------------------------------------------------------------------------

	/**
	 * Petit ionique (jet bleu, sans voile ; court au sol, l'air le rend peu efficace) et petit atmosphérique (flamme blanche, voile, gaine
	 * large ; au sol, en atmosphère) : flamme mesurée à l'air libre, puis mur de trappes de fer ouvertes dans la première case après la
	 * sortie de la flamme ({@code s0}), plaque au fond de la case (bloc non plein : forme découpée, la sortie du petit ionique tombe
	 * pile sur une limite de case et son jet est plus court qu'une case au-delà) : F à l'entrée de la plaque (forme lue côté client),
	 * flamme dessinée ≤ F + 0,1, égale à {@code min(L, F)} et raccourcie.
	 */
	private static void otherFamilies(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		record Family(String name, String shot, ThrusterEffectsClientGameTest.Kind kind, Block block, BlockPos main, BlockPos origin) {
		}
		List<Family> families = List.of(new Family("petit ionique", "occlusion_09_petit_ionique", ThrusterEffectsClientGameTest.Kind.ION,
				ModBlocks.ION_THRUSTER, new BlockPos(0, 0, 2), ION_SHIP),
			new Family("petit atmosphérique", "occlusion_10_petit_atmospherique", ThrusterEffectsClientGameTest.Kind.ATMOSPHERIC,
				ModBlocks.ATMOSPHERIC_THRUSTER, ThrusterEffectsClientGameTest.SMALL_ATMO_MAIN, ATMO_SHIP));
		int[] ids = new int[families.size()];
		for (int i = 0; i < families.size(); i++) {
			Family family = families.get(i);
			ids[i] = ThrusterEffectsClientGameTest.walledShip(server, Level.OVERWORLD, family.kind(), 1, family.origin(), ship -> {
			});
		}
		context.waitTicks(10);
		for (int id : ids) {
			DRIVEN.put(id, FULL);
		}
		context.waitTicks(30);
		int[] cellZ = new int[families.size()];
		for (int i = 0; i < families.size(); i++) {
			Family family = families.get(i);
			ThrusterAnchors.Mouth anchor = ThrusterEffectsClientGameTest.anchors(family.block(), family.main()).mouths().getFirst();
			check(anchor.axis() == Direction.SOUTH, family.name() + " : tuyère attendue au sud, " + anchor.axis());
			ThrusterBlockEntity.FlameMouth flame = ThrusterBlockEntity.resolveFlameMouths(FootprintThrusters.state(family.block(), Direction.SOUTH),
				family.main()).getFirst();
			Vec3 mouth = ThrusterEffectsClientGameTest.center(family.origin(), anchor.x(), anchor.y(), anchor.z());
			look(server, mouth.add(2.6, 1.8, 0.4), mouth.add(0.0, 0.0, 0.8));
			ThrusterEffectsClientGameTest.shot(context, world, family.shot() + "_air_libre");
			ThrusterPlumeRenderer.LengthStats open = probe(context, ids[i]);
			cellZ[i] = (int) Math.ceil(anchor.z() + flame.start() - 1.0e-6);
			double distance = cellZ[i] + TRAPDOOR_PLATE - anchor.z();
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s à l'air libre : flamme de %.3f blocs, sortie s0 = %.3f, mur à %.3f", TAG,
				family.name(), open.maxDrawn(), flame.start(), distance));
			check(open.mouths() > 0 && distance < 0.9 * open.maxDrawn(), String.format(Locale.ROOT, "%s : flamme de %.3f blocs, trop courte pour un"
				+ " mur à %.3f", family.name(), open.maxDrawn(), distance));
			trapdoorWall(server, family.origin(), anchor, cellZ[i], 2);
		}
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		for (int i = 0; i < families.size(); i++) {
			Family family = families.get(i);
			ThrusterAnchors.Mouth anchor = ThrusterEffectsClientGameTest.anchors(family.block(), family.main()).mouths().getFirst();
			Vec3 mouth = ThrusterEffectsClientGameTest.center(family.origin(), anchor.x(), anchor.y(), anchor.z());
			look(server, mouth.add(2.6, 1.8, 0.4), mouth.add(0.0, 0.0, 0.8));
			ThrusterEffectsClientGameTest.shot(context, world, family.shot() + "_mur");
			BlockPos plate = family.origin().offset((int) Math.floor(anchor.x()), (int) Math.floor(anchor.y()), cellZ[i]);
			double[] measured = measure(context, ids[i], anchor, minecraft -> plate.getZ()
				+ minecraft.level.getBlockState(plate).getCollisionShape(minecraft.level, plate).min(Direction.Axis.Z));
			ThrusterPlumeRenderer.LengthStats stats = probe(context, ids[i]);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s, mur : F = %.4f (attendu %.4f), %s", TAG, family.name(), measured[0], measured[1],
				stats));
			check(Math.abs(measured[0] - measured[1]) < FREE_TOLERANCE, family.name() + " : F = " + measured[0] + " au lieu de " + measured[1]);
			check(stats.mouths() > 0 && stats.maxOverFree() <= DRAWN_TOLERANCE, family.name() + " : flamme au-delà de F + 0,1 : " + stats);
			check(stats.maxError() < 1.0e-3, family.name() + " : longueur dessinée ≠ min(L, F) : " + stats);
			check(stats.maxShortfall() > 0.05, family.name() + " : flamme non coupée par le mur : " + stats);
		}
		for (int id : ids) {
			DRIVEN.put(id, PilotInput.ZERO);
		}
		context.waitTicks(20);
	}

	// --- Vaisseau en mouvement -----------------------------------------------------------------------------------

	/**
	 * Gros hydrogène (L ≈ 10,5) qui quitte son mur d'appui et fonce à {@value #RUSH_SPEED} m/s sur un mur de pierre placé à 15 blocs, au
	 * delà de sa portée : à chaque tick, la flamme dessinée ({@code min(L, F)}, L à son plus long) ne dépasse l'entrée du mur, sur la
	 * pose de ce tick, que de la tolérance de pose ({@code ClientFlameOcclusion.POSE_TOLERANCE}, 0,25 bloc) et des arrondis. Réévaluée
	 * seulement tous les 4 ticks, elle le traverserait de près de 2 blocs (un demi-bloc par tick).
	 */
	private static void rushing(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Block block = ModBlocks.LARGE_HYDROGEN_THRUSTER;
		BlockPos main = ThrusterEffectsClientGameTest.largeMain(block);
		ThrusterAnchors.Mouth anchor = ThrusterEffectsClientGameTest.anchors(block, main).mouths().getFirst();
		int rushing = ThrusterEffectsClientGameTest.walledLargeShip(server, Level.OVERWORLD, block, RUSHING);
		int wallZ = (int) Math.ceil(anchor.z() + 14.0);
		stoneWall(server, RUSHING, anchor, wallZ, 4);
		double plane = RUSHING.getZ() + wallZ;
		double longest = PlumeGeometry.length(PlumeStyle.HYDROGEN, anchor.radius(), 1.0, PlumeStyle.HYDROGEN.flicker());
		context.waitTicks(10);
		DRIVEN.put(rushing, FULL);
		context.waitTicks(30);
		Vec3 mouth = ThrusterEffectsClientGameTest.center(RUSHING, anchor.x(), anchor.y(), anchor.z());
		look(server, mouth.add(12.0, 6.0, 7.0), mouth.add(0.0, 0.0, 8.0));
		double[] start = measure(context, rushing, anchor, minecraft -> plane);
		check(Double.isInfinite(start[0]) && start[1] > longest * 1.1, String.format(Locale.ROOT, "départ : F = %.3f, mur à %.3f", start[0],
			start[1]));
		move(server, rushing, new Vector3d(0.0, 0.0, RUSH_SPEED));
		double worst = Double.NEGATIVE_INFINITY;
		double worstAt = Double.NaN;
		int samples = 0;
		int cut = 0;
		for (int tick = 0; tick < 60; tick++) {
			context.waitTick();
			double[] now = context.computeOnClient(minecraft -> {
				ShipEntity ship = (ShipEntity) minecraft.level.getEntity(rushing);
				ClientThrust.Ship thrust = thrustOf(minecraft, rushing);
				ThrusterIndex.Entry entry = thrust.index.entries().iterator().next();
				Vector3d origin = ship.getTransform().localToWorld(anchor.x(), anchor.y(), anchor.z(), new Vector3d());
				Vector3d axis = ship.getTransform().localDirToWorld(new Vector3d(0.0, 0.0, 1.0), new Vector3d());
				return new double[] {thrust.freeLength(entry, 0), (plane - origin.z) / axis.z, thrust.currentIntensity(entry)};
			});
			double expected = now[1];
			if (tick < 6 || tick % 5 == 0) {
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s mouvement, tick %d : F = %.3f, mur à %.3f, intensité %.2f", TAG, tick, now[0],
					expected, now[2]));
			}
			if (expected < 2.5) {
				break;
			}
			if (expected < longest && now[2] > 0.9) {
				// Flamme assez longue pour atteindre le mur : dépassement de la flamme dessinée au plus long.
				double over = Math.min(longest, now[0]) - expected;
				samples++;
				cut += Double.isFinite(now[0]) ? 1 : 0;
				if (over > worst) {
					worst = over;
					worstAt = expected;
				}
			}
		}
		move(server, rushing, new Vector3d());
		context.waitTicks(2);
		ThrusterEffectsClientGameTest.shot(context, world, "occlusion_11_gros_hydrogene_fonce_sur_le_mur");
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s gros hydrogène à %.0f m/s vers un mur : %d ticks où la flamme l'atteint (%d coupés),"
			+ " dépassement maximal %.3f bloc (mur à %.2f)", TAG, RUSH_SPEED, samples, cut, worst, worstAt));
		check(samples >= 10, "mouvement : " + samples + " ticks mesurés seulement");
		check(worst <= 0.25 + FREE_TOLERANCE, String.format(Locale.ROOT, "mouvement : la flamme traverse le mur de %.3f bloc (mur à %.2f)", worst,
			worstAt));
		MOVING.remove(rushing);
		DRIVEN.put(rushing, PilotInput.ZERO);
		context.waitTicks(20);
	}

	/** Mouvement imposé au vaisseau à partir de sa pose courante ({@link Motion}) ; vitesse nulle : tenu sur place. */
	private static void move(TestServerContext server, int shipId, Vector3d velocity) {
		server.runOnServer(s -> {
			ShipEntity ship = (ShipEntity) s.getLevel(Level.OVERWORLD).getEntity(shipId);
			MOVING.put(shipId, new Motion(new Vector3d(ship.getTransform().position()), new Quaterniond(ship.getTransform().rotation()), velocity,
				new int[1]));
		});
	}

	// --- 64 propulseurs ------------------------------------------------------------------------------------------

	/**
	 * Vaisseau de 64 petits hydrogènes (8 × 8) devant un mur de pierre à 1 bloc, puis à l'air libre (mur retiré) : coût du calcul de F
	 * au tick (médiane sur 80 ticks, après 40 de chauffe), lectures de case, budget ; coût du rendu des 64 bouches (médiane sur 240
	 * images).
	 */
	private static void fleet(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		int big = ThrusterEffectsClientGameTest.walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 8, FLEET, ship -> {
		});
		String wall = "fill " + pos(FLEET.offset(-1, -1, 5)) + " " + pos(FLEET.offset(8, 8, 5));
		server.runCommand(wall + " minecraft:stone");
		context.waitTicks(10);
		DRIVEN.put(big, FULL);
		context.waitTicks(30);
		Vec3 nozzles = ThrusterEffectsClientGameTest.center(FLEET, 4.0, 4.0, ThrusterEffectsClientGameTest.NOZZLE_PLANE);
		look(server, nozzles.add(11.0, 5.0, 0.5), nozzles.add(0.0, 0.0, 0.8));
		ThrusterEffectsClientGameTest.shot(context, world, "occlusion_07_64_propulseurs_mur");
		// Toutes les flammes réévaluées au même tick (64 bouches contre le mur : environ 720 lectures, sous le budget), puis F comparée à
		// l'entrée du mur sur la pose de ce tick ; reprise si le budget s'est épuisé ou si la pose a sauté pendant le tick (voir measure).
		double wallWorldZ = FLEET.getZ() + 5.0;
		int[] cut = new int[3];
		for (int attempt = 1; attempt <= 4 && (cut[0] != 64 || cut[1] != 64 || cut[2] != 0); attempt++) {
			context.runOnClient(minecraft -> ClientThrust.setOcclusionEnabled(true));
			context.waitTick();
			cut = context.computeOnClient(minecraft -> {
				ShipEntity ship = (ShipEntity) minecraft.level.getEntity(big);
				ClientThrust.Ship thrust = thrustOf(minecraft, big);
				int lit = 0;
				int stopped = 0;
				for (ThrusterIndex.Entry entry : thrust.index.entries()) {
					if (thrust.currentIntensity(entry) > 0.9) {
						lit++;
					}
					ThrusterAnchors.Mouth own = entry.anchors().mouths().getFirst();
					Vector3d origin = ship.getTransform().localToWorld(own.x(), own.y(), own.z(), new Vector3d());
					Vector3d axis = ship.getTransform().localDirToWorld(new Vector3d(0.0, 0.0, 1.0), new Vector3d());
					if (Math.abs(thrust.freeLength(entry, 0) - (wallWorldZ - origin.z) / axis.z) < FREE_TOLERANCE) {
						stopped++;
					}
				}
				return new int[] {lit, stopped, ClientThrust.lastOcclusionExhausted() ? 1 : 0};
			});
			SpaceCraft.LOGGER.info("{} 64 propulseurs contre le mur, essai {} : {} allumés, {} coupés au mur (budget épuisé au dernier tick : {})", TAG,
				attempt, cut[0], cut[1], cut[2] == 1);
		}
		check(cut[0] == 64 && cut[1] == 64 && cut[2] == 0, "64 propulseurs contre le mur : " + Arrays.toString(cut));
		double[] walled = occlusionCost(context, "contre le mur");
		double[] walledRender = renderCost(context, "contre le mur");
		starvation(context, world, server, big);
		// Air libre : mur retiré, F infinie partout (rayon central seul).
		server.runCommand(wall + " minecraft:air");
		context.waitTicks(20);
		ThrusterEffectsClientGameTest.shot(context, world, "occlusion_08_64_propulseurs_air_libre");
		int open = context.computeOnClient(minecraft -> {
			ClientThrust.Ship thrust = thrustOf(minecraft, big);
			int count = 0;
			for (ThrusterIndex.Entry entry : thrust.index.entries()) {
				count += Double.isInfinite(thrust.freeLength(entry, 0)) ? 1 : 0;
			}
			return count;
		});
		check(open == 64, "64 propulseurs à l'air libre : " + open + " sans obstacle");
		double[] openCost = occlusionCost(context, "à l'air libre");
		double[] openRender = renderCost(context, "à l'air libre");
		boolean compat = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium");
		double renderTarget = compat ? 0.25 : 0.15;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 64 propulseurs : F au tick, médiane %.4f ms contre le mur, %.4f ms à l'air libre (cible"
			+ " %.2f ms %s) ; rendu médian %.3f / %.3f ms (cible %.2f ms)", TAG, walled[0], openCost[0], OCCLUSION_TARGET_MS,
			Math.max(walled[0], openCost[0]) <= OCCLUSION_TARGET_MS ? "tenue" : "DÉPASSÉE", walledRender[0], openRender[0], renderTarget));
		for (double[] cost : new double[][] {walled, openCost}) {
			check(cost[0] <= 2.0 * OCCLUSION_TARGET_MS, String.format(Locale.ROOT, "calcul de F au tick : médiane %.4f ms > %.2f ms (double de la"
				+ " cible)", cost[0], 2.0 * OCCLUSION_TARGET_MS));
			check(cost[2] < ClientThrust.occlusionCellBudget(), "budget de lectures atteint : " + cost[2]);
		}
		for (double[] render : new double[][] {walledRender, openRender}) {
			check(render[1] >= 200, "images mesurées avec 64 bouches : " + render[1]);
			check(render[0] <= 2.0 * renderTarget, String.format(Locale.ROOT, "rendu des panaches : médiane %.3f ms > %.2f ms", render[0],
				2.0 * renderTarget));
		}
		DRIVEN.put(big, PilotInput.ZERO);
		context.waitTicks(10);
	}

	/**
	 * Coût du calcul de F sur 80 ticks après 40 de chauffe : {médiane (ms), 90 % (ms), plus de lectures de case en un tick, évaluations
	 * moyennes par tick}, journalisé.
	 */
	/**
	 * Budget client abaissé à une lecture de case par tick ({@link TestHooks#setClientFlameCellBudget}) : chaque évaluation coûte plus,
	 * seule la première du tick passe (elle va au bout). Les 64 propulseurs de la flotte, contre leur mur, ont toujours des évaluations
	 * dues ; un petit hydrogène placé après eux dans la file (identifiant plus grand) voit le mur devant lui retiré : sa F doit
	 * redevenir infinie en quelques ticks (la file reprend au vaisseau qui suit celui interrompu), pas rester coupée à 1 bloc en plein
	 * air ; une évaluation au moins à chaque tick, budget épuisé.
	 */
	private static void starvation(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, int fleet) {
		Block block = ModBlocks.HYDROGEN_THRUSTER;
		ThrusterAnchors.Mouth anchor = ThrusterEffectsClientGameTest.anchors(block, new BlockPos(0, 0, 2)).mouths().getFirst();
		int late = ThrusterEffectsClientGameTest.walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 1, LATE_SHIP,
			ship -> {
			});
		stoneWall(server, LATE_SHIP, anchor, 5, 2);
		context.waitTicks(10);
		DRIVEN.put(late, FULL);
		context.waitTicks(30);
		check(late > fleet, "vaisseau tardif : identifiant " + late + " avant celui de la flotte " + fleet);
		double[] before = measure(context, late, anchor, minecraft -> LATE_SHIP.getZ() + 5.0);
		check(Math.abs(before[0] - before[1]) < FREE_TOLERANCE, "vaisseau tardif, mur : F = " + before[0] + " au lieu de " + before[1]);
		int waited = 0;
		int fewest = Integer.MAX_VALUE;
		int starved = 0;
		boolean freed = false;
		try {
			context.runOnClient(minecraft -> TestHooks.setClientFlameCellBudget(1));
			context.waitTicks(4);
			check(context.computeOnClient(minecraft -> ClientThrust.occlusionCellBudget()) == 1, "budget client non abaissé");
			stoneWallAir(server, LATE_SHIP, anchor, 5, 2);
			for (waited = 1; waited <= 30 && !freed; waited++) {
				context.waitTick();
				int[] tick = context.computeOnClient(minecraft -> new int[] {ClientThrust.lastOcclusionEvaluations(),
					ClientThrust.lastOcclusionExhausted() ? 1 : 0});
				fewest = Math.min(fewest, tick[0]);
				starved += tick[1];
				freed = Double.isInfinite(freeLength(context, late));
			}
		} finally {
			context.runOnClient(minecraft -> TestHooks.setClientFlameCellBudget(0));
		}
		SpaceCraft.LOGGER.info("{} budget client à 1 lecture : F du vaisseau tardif {} en {} ticks ; au moins {} évaluation(s) par tick, budget"
			+ " épuisé {} tick(s)", TAG, freed ? "rétablie" : "TOUJOURS COUPÉE", waited - 1, fewest, starved);
		check(freed, "famine : le vaisseau tardif garde sa flamme coupée à " + freeLength(context, late) + " en plein air");
		check(fewest >= 1, "première évaluation du tick refusée par le budget");
		check(starved > 0, "budget jamais épuisé : la file n'a pas été mise à l'épreuve");
		DRIVEN.put(late, PilotInput.ZERO);
		context.waitTicks(10);
	}

	/** Début de la plaque d'une trappe ouverte tournée au nord dans sa case (de 13/16 à 1). */
	private static final double TRAPDOOR_PLATE = 13.0 / 16.0;

	/** Mur de trappes de fer ouvertes tournées au nord (plaque au fond de la case, côté sud) en {@code z = localZ}. */
	private static void trapdoorWall(TestServerContext server, BlockPos origin, ThrusterAnchors.Mouth anchor, int localZ, int half) {
		int x = origin.getX() + (int) Math.floor(anchor.x());
		int y = origin.getY() + (int) Math.floor(anchor.y());
		int z = origin.getZ() + localZ;
		server.runCommand("fill " + (x - half) + " " + (y - half) + " " + z + " " + (x + half) + " " + (y + half) + " " + z
			+ " minecraft:iron_trapdoor[open=true,facing=north]");
	}

	private static void stoneWallAir(TestServerContext server, BlockPos origin, ThrusterAnchors.Mouth anchor, int localZ, int half) {
		int x = origin.getX() + (int) Math.floor(anchor.x());
		int y = origin.getY() + (int) Math.floor(anchor.y());
		int z = origin.getZ() + localZ;
		server.runCommand("fill " + (x - half) + " " + (y - half) + " " + z + " " + (x + half) + " " + (y + half) + " " + z + " minecraft:air");
	}

	private static double[] occlusionCost(ClientGameTestContext context, String label) {
		context.waitTicks(40);
		int ticks = 80;
		long[] nanos = new long[ticks];
		int maxCells = 0;
		long evaluations = 0;
		boolean exhausted = false;
		for (int i = 0; i < ticks; i++) {
			context.waitTick();
			long[] sample = context.computeOnClient(minecraft -> new long[] {ClientThrust.lastOcclusionNanos(), ClientThrust.lastOcclusionCellVisits(),
				ClientThrust.lastOcclusionEvaluations(), ClientThrust.lastOcclusionExhausted() ? 1 : 0});
			nanos[i] = sample[0];
			maxCells = Math.max(maxCells, (int) sample[1]);
			evaluations += sample[2];
			exhausted |= sample[3] != 0;
		}
		Arrays.sort(nanos);
		double median = nanos[ticks / 2] / 1.0e6;
		double p90 = nanos[ticks * 9 / 10] / 1.0e6;
		double perTick = evaluations / (double) ticks;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 64 propulseurs %s : F au tick, médiane %.4f ms, 90 %% %.4f ms ; %.1f évaluations par tick,"
			+ " au plus %d lectures de case (budget %d%s)", TAG, label, median, p90, perTick, maxCells, ClientThrust.occlusionCellBudget(),
			exhausted ? ", ÉPUISÉ" : ""));
		check(perTick > 64.0 / 4.0 * 0.9, label + " : " + perTick + " évaluations par tick (64 propulseurs tous les 4 ticks attendus)");
		check(!exhausted, label + " : budget de lectures épuisé");
		return new double[] {median, p90, maxCells, perTick};
	}

	/** Coût du rendu des panaches (extraction + émission) sur les images à 64 bouches dessinées : {médiane (ms), images mesurées}. */
	private static double[] renderCost(ClientGameTestContext context, String label) {
		context.runOnClient(minecraft -> ThrusterPlumeRenderer.startRecording());
		for (int i = 0; i < 600 && context.computeOnClient(minecraft -> ThrusterPlumeRenderer.recordedFrames()) < 360; i++) {
			context.waitTick();
		}
		List<ThrusterPlumeRenderer.FrameStats> all = context.computeOnClient(minecraft -> ThrusterPlumeRenderer.stopRecording());
		List<ThrusterPlumeRenderer.FrameStats> frames = all.subList(Math.min(120, all.size()), all.size());
		long[] costs = frames.stream().filter(frame -> frame.drawnMouths() == 64).mapToLong(frame -> frame.extractNanos() + frame.emitNanos()).sorted()
			.toArray();
		double median = costs.length == 0 ? Double.NaN : costs[costs.length / 2] / 1.0e6;
		double p90 = costs.length == 0 ? Double.NaN : costs[costs.length * 9 / 10] / 1.0e6;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 64 propulseurs %s : rendu médian %.3f ms (90 %% %.3f ms) sur %d images", TAG, label, median,
			p90, costs.length));
		return new double[] {median, costs.length};
	}

	// --- Outils -------------------------------------------------------------------------------------------------

	/** Mur de pierre (monde) en z = {@code origin.z + localZ}, de ±{@code half} blocs autour de l'axe de la bouche. */
	private static void stoneWall(TestServerContext server, BlockPos origin, ThrusterAnchors.Mouth anchor, int localZ, int half) {
		int x = origin.getX() + (int) Math.floor(anchor.x());
		int y = origin.getY() + (int) Math.floor(anchor.y());
		int z = origin.getZ() + localZ;
		server.runCommand("fill " + (x - half) + " " + (y - half) + " " + z + " " + (x + half) + " " + (y + half) + " " + z + " minecraft:stone");
	}

	/** Longueur libre F de la première bouche du premier propulseur du vaisseau (côté client). */
	private static double freeLength(ClientGameTestContext context, int shipId) {
		return context.computeOnClient(minecraft -> {
			ClientThrust.Ship thrust = thrustOf(minecraft, shipId);
			return thrust.freeLength(thrust.index.entries().iterator().next(), 0);
		});
	}

	/**
	 * Longueur libre F de la première bouche du vaisseau et distance attendue le long de son axe jusqu'au plan monde {@code z = plane}
	 * de l'obstacle, sur la pose client du tick où F vient d'être calculée : un vaisseau plaqué contre son mur saute d'environ 0,07 bloc
	 * pendant un tick toutes les 5 à 7 (pose client), et F, recalculée tous les 4 ticks, peut tomber sur l'une ou l'autre pose. Le
	 * rétablissement de l'occultation fait réévaluer toutes les flammes au tick suivant ; F et la pose sont lues juste après.
	 */
	private static double[] measure(ClientGameTestContext context, int shipId, ThrusterAnchors.Mouth anchor,
			java.util.function.ToDoubleFunction<Minecraft> plane) {
		context.runOnClient(minecraft -> ClientThrust.setOcclusionEnabled(true));
		context.waitTick();
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = (ShipEntity) minecraft.level.getEntity(shipId);
			ClientThrust.Ship thrust = thrustOf(minecraft, shipId);
			double free = thrust.freeLength(thrust.index.entries().iterator().next(), 0);
			Vector3d origin = ship.getTransform().localToWorld(anchor.x(), anchor.y(), anchor.z(), new Vector3d());
			Vector3d axis = ship.getTransform().localDirToWorld(new Vector3d(anchor.axis().getStepX(), anchor.axis().getStepY(),
				anchor.axis().getStepZ()), new Vector3d());
			return new double[] {free, (plane.applyAsDouble(minecraft) - origin.z) / axis.z};
		});
	}

	/** Longueurs dessinées du vaisseau sur 10 ticks d'images (sonde du rendu). */
	private static ThrusterPlumeRenderer.LengthStats probe(ClientGameTestContext context, int shipId) {
		context.runOnClient(minecraft -> ThrusterPlumeRenderer.setLengthProbe(shipId));
		context.waitTicks(10);
		ThrusterPlumeRenderer.LengthStats stats = context.computeOnClient(minecraft -> ThrusterPlumeRenderer.lengthStats());
		context.runOnClient(minecraft -> ThrusterPlumeRenderer.setLengthProbe(Integer.MIN_VALUE));
		return stats;
	}

	private static Path shot(ClientGameTestContext context, TestSingleplayerContext world, String name) {
		context.waitTicks(3);
		world.getConnection().waitForChunksRender();
		return Shots.take(context, name);
	}

	/** Chaleur de l'image autour du point monde {@code point} : moyenne de {@code R − B} sur ±10 px de sa projection. */
	private static double warmth(ClientGameTestContext context, Path image, Vec3 point) {
		Vec3 ndc = context.computeOnClient(minecraft -> minecraft.gameRenderer.projectPointToScreen(point));
		try {
			BufferedImage picture = ImageIO.read(image.toFile());
			int width = picture.getWidth();
			int height = picture.getHeight();
			int cx = (int) Math.round((ndc.x + 1.0) * 0.5 * width);
			int cy = (int) Math.round((1.0 - ndc.y) * 0.5 * height);
			double sum = 0.0;
			int count = 0;
			for (int y = Math.max(0, cy - 10); y <= Math.min(height - 1, cy + 10); y++) {
				for (int x = Math.max(0, cx - 10); x <= Math.min(width - 1, cx + 10); x++) {
					int rgb = picture.getRGB(x, y);
					sum += ((rgb >> 16) & 0xFF) - (rgb & 0xFF);
					count++;
				}
			}
			check(count > 0, "point hors de l'image : " + point);
			return sum / count;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}
}
