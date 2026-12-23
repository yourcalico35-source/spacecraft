package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.space.AsteroidChunkGenerator;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.survival.Breathability;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Les 15 tranches de l'espace dans un vrai monde solo (P6C_DESIGN étape 2 ; le serveur de GameTest n'a pas l'espace) :
 * <ul>
 *   <li>les 15 niveaux existent (plage découverte −7 à +7, générateur portant l'indice de sa tranche, bornes D1b) ;</li>
 *   <li>{@code /spacecraft space slice 3} puis {@code -7} : mêmes coordonnées locales dans la tranche ; dans chacune, gravité
 *       nulle (le joueur flotte), air irrespirable (casque fermé d'office, statut de la combinaison), pas de pluie (M12, sur
 *       le niveau du client) ni de disque sombre sous l'horizon (M13, appel direct du test vanilla, œil à y = 12) ;
 *       captures {@code tranche_01_plus3_arrivee} (vue plongeante : pas d'astéroïde de départ hors de la tranche 0) et
 *       {@code tranche_02_moins7_sous_horizon} (étoiles sous l'horizon) ;</li>
 *   <li>tranche absente refusée ({@code slice 8}), retour dans l'overworld et gravité rétablie ;</li>
 *   <li>mesures consignées dans P6C_DESIGN §E : création des niveaux de tranche au démarrage (journal de
 *       {@link SpaceSliceLevels}), tas retenu par les 15 niveaux (après ramasse-miettes, avant le premier et après le
 *       dernier), durée du tick des tranches vides (jeunes, puis au repos après 300 ticks sans joueur).</li>
 * </ul>
 */
public class SpaceSliceClientGameTest implements FabricClientGameTest {
	private static final Identifier PROBE_PHASE = Identifier.fromNamespaceAndPath("spacecraft-test", "slice_probe");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		Probe.register();
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		Probe.armed = true;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			Probe.armed = false;
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			checkLevels(server);
			measureTicks(context);

			server.runCommand("spacecraft space @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceSliceLevels.key(0), 600);
			context.waitTicks(20);
			visit(context, world, 3, "tranche_01_plus3_arrivee", null);
			visit(context, world, -7, null, "tranche_02_moins7_sous_horizon");

			server.runCommand("spacecraft space slice 8 @a");
			context.waitTicks(10);
			ResourceKey<Level> still = context.computeOnClient(minecraft -> minecraft.level.dimension());
			if (still != SpaceSliceLevels.key(-7)) {
				throw new AssertionError("Tranche absente : le joueur a changé de niveau (" + still + ")");
			}

			server.runCommand("spacecraft space return @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == Level.OVERWORLD, 600);
			context.waitTicks(10);
			double gravity = context.computeOnClient(minecraft -> minecraft.player.getGravity());
			if (Math.abs(gravity - 0.08) > 1.0e-6) {
				throw new AssertionError("Gravité non rétablie au retour dans l'overworld : " + gravity);
			}
		} finally {
			Probe.armed = false;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	/** Côté serveur : plage, 15 niveaux, générateur et bornes de chacun ; mesures du démarrage. */
	private static void checkLevels(TestServerContext server) {
		String report = server.computeOnServer(s -> {
			List<String> problems = new ArrayList<>();
			SpaceSlices.Range range = SpaceSliceLevels.range();
			if (!SpaceSlices.DEFAULT_RANGE.equals(range)) {
				problems.add("plage " + range);
			}
			for (int slice = SpaceSlices.DEFAULT_RANGE.lowest(); slice <= SpaceSlices.DEFAULT_RANGE.highest(); slice++) {
				ServerLevel level = SpaceSliceLevels.level(s, slice);
				if (level == null) {
					problems.add("tranche " + slice + " absente");
				} else if (!(level.getChunkSource().getGenerator() instanceof AsteroidChunkGenerator generator) || generator.slice() != slice) {
					problems.add("générateur de la tranche " + slice + " : " + level.getChunkSource().getGenerator());
				} else if (level.getMinY() != SpaceSlices.BLOCK_MIN_Y || level.getMaxY() != SpaceSlices.BLOCK_MAX_Y) {
					problems.add("bornes de la tranche " + slice + " : " + level.getMinY() + " à " + level.getMaxY());
				} else if (!SpaceSliceLevels.indexOf(level).equals(OptionalInt.of(slice))) {
					problems.add("indice de " + level.dimension() + " : " + SpaceSliceLevels.indexOf(level));
				}
			}
			return problems.isEmpty() ? "OK" : "ERREUR " + problems;
		});
		int count = Probe.sliceCount;
		double perLevelMs = count == 0 ? 0.0 : Probe.sliceNanos / 1.0e6 / count;
		double perLevelKb = count == 0 ? 0.0 : Probe.sliceHeap / 1024.0 / count;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceClientTest] niveaux : %s ; %d niveaux de tranche vus, %d mesurés : création"
				+ " %.2f ms par niveau (≈ %.0f ms pour %d), tas retenu %.0f Ko par niveau (≈ %.2f Mo pour %d) ; démarrage du serveur %.0f ms"
				+ " hors ramasse-miettes de la sonde (%d appels, %.0f ms) ; journal du jeu : %d écarts, %.1f ms (ramasse-miettes compris)",
			report, Probe.slicesSeen, count, perLevelMs, perLevelMs * SpaceSlices.DEFAULT_RANGE.count(), SpaceSlices.DEFAULT_RANGE.count(),
			perLevelKb, perLevelKb * SpaceSlices.DEFAULT_RANGE.count() / 1024.0, SpaceSlices.DEFAULT_RANGE.count(),
			(Probe.startedNanos - Probe.startingNanos - Probe.gcNanos) / 1.0e6, Probe.gcCalls, Probe.gcNanos / 1.0e6,
			SpaceSliceLevels.lastSlicesMeasured(), SpaceSliceLevels.lastSliceCreationNanos() / 1.0e6));
		if (!report.equals("OK")) {
			throw new AssertionError("Tranches incorrectes : " + report);
		}
		// Le niveau créé juste après l'overworld (ordre de hachage du registre) n'est pas mesurable : au plus un de moins.
		if (Probe.slicesSeen != SpaceSlices.DEFAULT_RANGE.count() || count < SpaceSlices.DEFAULT_RANGE.count() - 1
			|| SpaceSliceLevels.lastSlicesMeasured() < SpaceSlices.DEFAULT_RANGE.count() - 1) {
			throw new AssertionError("Création des tranches mal mesurée : " + Probe.slicesSeen + " vues, " + count + " mesurées par la sonde, "
				+ SpaceSliceLevels.lastSlicesMeasured() + " par le jeu");
		}
	}

	/**
	 * Durée du tick des 15 tranches sans joueur, le joueur étant dans l'overworld : sur les 200 premiers ticks, puis sur
	 * 200 ticks après 300 ticks sans joueur (les entités des niveaux vides ne sont alors plus tickées).
	 */
	private static void measureTicks(ClientGameTestContext context) {
		Probe.resetTicks();
		Probe.ticking = true;
		context.waitTicks(200);
		Probe.ticking = false;
		String young = Probe.tickReport();
		context.waitTicks(120);
		Probe.resetTicks();
		Probe.ticking = true;
		context.waitTicks(200);
		Probe.ticking = false;
		SpaceCraft.LOGGER.info("[SliceClientTest] tick des tranches vides : 200 premiers ticks {} ; au repos {}", young, Probe.tickReport());
	}

	/**
	 * {@code /spacecraft space slice <n>} depuis la position courante : arrivée aux mêmes coordonnées locales ; puis les règles
	 * de l'espace dans la tranche et l'œil sous l'horizon vanilla. Captures facultatives : à l'arrivée en regardant vers le
	 * bas (là où la tranche 0 a l'astéroïde de départ), puis sous l'horizon (étoiles de l'hémisphère inférieur).
	 */
	private static void visit(ClientGameTestContext context, TestSingleplayerContext world, int slice, @Nullable String arrivalShot,
		@Nullable String belowHorizonShot) {
		TestServerContext server = world.getServer();
		ResourceKey<Level> key = SpaceSliceLevels.key(slice);
		double x = context.computeOnClient(minecraft -> minecraft.player.getX());
		double y = context.computeOnClient(minecraft -> minecraft.player.getY());
		double z = context.computeOnClient(minecraft -> minecraft.player.getZ());
		server.runCommand("spacecraft space slice " + slice + " @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == key && minecraft.player != null, 600);
		context.waitTicks(10);

		// Mêmes coordonnées locales, puis flotte sans gravité (survie, jetpack éteint).
		double[] start = context.computeOnClient(minecraft -> new double[] {minecraft.player.getX(), minecraft.player.getY(), minecraft.player.getZ()});
		if (Math.abs(start[0] - x) > 0.2 || Math.abs(start[1] - y) > 0.2 || Math.abs(start[2] - z) > 0.2) {
			throw new AssertionError(String.format(Locale.ROOT, "Tranche %d : arrivée %.2f %.2f %.2f au lieu de %.2f %.2f %.2f",
				slice, start[0], start[1], start[2], x, y, z));
		}
		context.waitTicks(40);
		double endY = context.computeOnClient(minecraft -> minecraft.player.getY());
		double gravity = context.computeOnClient(minecraft -> minecraft.player.getGravity());
		double attribute = context.computeOnClient(minecraft -> minecraft.player.getAttributeValue(Attributes.GRAVITY));
		if (gravity != 0.0 || Math.abs(endY - start[1]) > 0.2 || Math.abs(attribute - 0.08) > 1.0e-6) {
			throw new AssertionError(String.format(Locale.ROOT, "Tranche %d : gravité %.5f (attribut %.5f), y %.2f → %.2f", slice, gravity,
				attribute, start[1], endY));
		}

		// Air irrespirable : verdict du serveur, casque fermé d'office, statut de la combinaison reçu par le client.
		String air = server.computeOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			return Breathability.isBreathable(player.level().dimension(), player.getEyeY()) + " "
				+ SuitService.runtime(player).has(SuitState.HELMET_CLOSED);
		});
		boolean helmet = context.computeOnClient(minecraft -> ClientSuit.has(minecraft.player, SuitState.HELMET_CLOSED));
		boolean breathable = context.computeOnClient(minecraft -> ClientSuit.snapshot(minecraft.player).hasStatus(SuitState.BREATHABLE));
		if (!air.equals("false true") || !helmet || breathable) {
			throw new AssertionError("Tranche " + slice + " : air (respirable, casque serveur) " + air + ", casque client " + helmet
				+ ", statut respirable " + breathable);
		}

		// M12 : la pluie diffusée par l'overworld ne s'applique pas au niveau du client.
		float rain = context.computeOnClient(minecraft -> {
			ClientLevel level = minecraft.level;
			float before = level.getRainLevel(1.0F);
			level.setRainLevel(1.0F);
			float seen = level.getRainLevel(1.0F);
			level.setRainLevel(before);
			return seen;
		});
		if (rain != 0.0F) {
			throw new AssertionError("Tranche " + slice + " : pluie " + rain + " (M12)");
		}

		if (arrivalShot != null) {
			server.runCommand(String.format(Locale.ROOT, "execute in %s run tp @a %.2f %.2f %.2f -90 60", key.identifier(), start[0], start[1], start[2]));
			context.waitTicks(5);
			Shots.take(context, arrivalShot);
		}

		// M13 : œil sous l'horizon vanilla (63), aucun disque sombre.
		server.runCommand(String.format(Locale.ROOT, "execute in %s run tp @a %.2f 12 %.2f 30 20", key.identifier(), x, z));
		context.waitTicks(5);
		double eye = context.computeOnClient(minecraft -> minecraft.player.getEyeY());
		boolean darkDisc = context.computeOnClient(SpaceSliceClientGameTest::darkDisc);
		if (eye >= 63.0 || darkDisc) {
			throw new AssertionError("Tranche " + slice + " : disque sombre " + darkDisc + " (œil à " + eye + ", M13)");
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceClientTest] tranche %d (%s) : arrivée %.2f %.2f %.2f, gravité %.1f, air"
			+ " irrespirable, casque fermé, pluie 0, disque sombre absent (œil %.2f)", slice, key.identifier(), start[0], start[1], start[2], gravity, eye));
		if (belowHorizonShot != null) {
			Shots.take(context, belowHorizonShot);
		}
	}

	/** Test vanilla du disque sombre ({@code SkyRenderer#shouldRenderDarkDisc}, privé, M13 compris), appelé par réflexion. */
	private static boolean darkDisc(Minecraft minecraft) {
		try {
			Field field = LevelRenderer.class.getDeclaredField("skyRenderer");
			field.setAccessible(true);
			SkyRenderer sky = (SkyRenderer) field.get(minecraft.levelRenderer);
			Method method = SkyRenderer.class.getDeclaredMethod("shouldRenderDarkDisc", float.class, ClientLevel.class);
			method.setAccessible(true);
			return (boolean) method.invoke(sky, 1.0F, minecraft.level);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Disque sombre : appel impossible", e);
		}
	}

	/**
	 * Sondes de mesure, posées une fois et actives seulement pendant la création du monde de ce test ({@link #armed}) et les
	 * fenêtres de mesure du tick ({@link #ticking}). À chaque {@code ServerLevelEvents.LOAD} (émis juste après le
	 * constructeur du niveau), dans une phase qui précède celle du jeu : instant d'arrivée, ramasse-miettes, tas occupé,
	 * instant de sortie. La création d'un niveau de tranche est l'écart entre la sortie précédente et son arrivée, son tas
	 * retenu l'écart des deux mesures de tas ; le premier niveau créé après l'overworld est exclu (l'écart comprend la
	 * préparation du point d'apparition). L'ordre de création suit le registre (ordre de hachage, tranches et Nether ou End
	 * mêlés). Le chronomètre du jeu ({@link SpaceSliceLevels}) compte, lui, les ramasse-miettes de la sonde.
	 */
	private static final class Probe {
		static volatile boolean armed;
		static volatile boolean ticking;
		static boolean registered;
		static int slicesSeen;
		static int sliceCount;
		static long sliceNanos;
		static long sliceHeap;
		static long gcNanos;
		static int gcCalls;
		static long lastLeave;
		static long lastHeap;
		static boolean afterOverworld;
		static long startingNanos;
		static long startedNanos;
		static long tickStart;
		static long emptySliceNanos;
		static long emptySliceTicks;
		static long serverTicks;

		static void register() {
			if (registered) {
				return;
			}
			registered = true;
			ServerLevelEvents.LOAD.addPhaseOrdering(PROBE_PHASE, Event.DEFAULT_PHASE);
			ServerTickEvents.START_LEVEL_TICK.addPhaseOrdering(PROBE_PHASE, Event.DEFAULT_PHASE);
			ServerLifecycleEvents.SERVER_STARTING.register(server -> {
				if (armed) {
					startingNanos = System.nanoTime();
					slicesSeen = 0;
					sliceCount = 0;
					sliceNanos = 0L;
					sliceHeap = 0L;
					gcNanos = 0L;
					gcCalls = 0;
					lastLeave = 0L;
				}
			});
			ServerLevelEvents.LOAD.register(PROBE_PHASE, (server, level) -> {
				if (!armed) {
					return;
				}
				long arrive = System.nanoTime();
				boolean slice = isSlice(level.dimension().identifier());
				long heap = usedHeapAfterGc();
				long leave = System.nanoTime();
				gcNanos += leave - arrive;
				gcCalls++;
				if (slice) {
					slicesSeen++;
					if (lastLeave != 0L && !afterOverworld) {
						sliceNanos += arrive - lastLeave;
						sliceHeap += heap - lastHeap;
						sliceCount++;
					}
				}
				afterOverworld = level.dimension() == Level.OVERWORLD;
				lastLeave = leave;
				lastHeap = heap;
			});
			ServerLifecycleEvents.SERVER_STARTED.register(server -> {
				if (armed) {
					startedNanos = System.nanoTime();
				}
			});
			ServerTickEvents.START_LEVEL_TICK.register(PROBE_PHASE, level -> {
				if (ticking && isSlice(level.dimension().identifier())) {
					tickStart = System.nanoTime();
				}
			});
			ServerTickEvents.END_LEVEL_TICK.register(level -> {
				if (ticking && isSlice(level.dimension().identifier()) && level.players().isEmpty() && tickStart != 0L) {
					emptySliceNanos += System.nanoTime() - tickStart;
					emptySliceTicks++;
					tickStart = 0L;
				}
			});
			ServerTickEvents.END_SERVER_TICK.register(server -> {
				if (ticking) {
					serverTicks++;
				}
			});
		}

		static void resetTicks() {
			emptySliceNanos = 0L;
			emptySliceTicks = 0L;
			serverTicks = 0L;
			tickStart = 0L;
		}

		static String tickReport() {
			return String.format(Locale.ROOT, "%.1f µs par tick et par tranche vide, %.3f ms par tick serveur pour toutes (%d ticks, %d ticks de niveau)",
				emptySliceTicks == 0 ? 0.0 : emptySliceNanos / 1.0e3 / emptySliceTicks, serverTicks == 0 ? 0.0 : emptySliceNanos / 1.0e6 / serverTicks,
				serverTicks, emptySliceTicks);
		}

		static boolean isSlice(Identifier id) {
			return SpaceSlices.indexOf(id.getNamespace(), id.getPath()).isPresent();
		}

		static long usedHeapAfterGc() {
			Runtime runtime = Runtime.getRuntime();
			for (int i = 0; i < 3; i++) {
				System.gc();
			}
			return runtime.totalMemory() - runtime.freeMemory();
		}
	}
}
