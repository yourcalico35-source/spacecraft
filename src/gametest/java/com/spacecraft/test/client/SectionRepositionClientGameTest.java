package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.SectionColumns;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/**
 * Recentrage des sections de rendu (M25, P6C_DESIGN « À-coups tous les 16 blocs (2026-12-25) ») : le raccourci du mod contre le chemin
 * vanilla sans monde, puis un vrai voyage dans un monde ordinaire.
 * <ul>
 *   <li><b>Différentiel</b> : deux stockages identiques suivent la même suite de centres (pas à pas, diagonales, hauteur seule, sauts
 *       proches et lointains, allers-retours, centre inchangé, coordonnées négatives, bord du monde), l'un par vanilla, l'autre par
 *       le raccourci : même valeur rendue, même centre, même section et même marque « à refaire » dans chaque case. Des marques sont
 *       effacées au hasard entre deux pas, comme le fait le jeu en maillant. Même chose avec le vrai {@code SectionUpdateTracker}.</li>
 *   <li><b>Travail fait</b> : sections relues par un pas (compteur, pas un chronomètre) : aucune pour un pas en hauteur, une rangée
 *       de colonnes pour un pas en x ou en z.</li>
 *   <li><b>Durées</b> aux dimensions de l'espace (13 chunks de vue, 248 sections), dans le journal seulement.</li>
 *   <li><b>Voyage</b> dans un monde normal : long vol en diagonale et retour, allers-retours serrés, saut lointain ; à chaque étape, le
 *       terrain affiché est celui que le jeu affiche après avoir tout refait (F3+A), et un bloc posé apparaît. Captures
 *       {@code recentrage_*}.</li>
 * </ul>
 */
public class SectionRepositionClientGameTest implements FabricClientGameTest {
	private static final int SPACE_MIN_SECTION = -124;
	private static final int SPACE_SECTIONS = 248;
	private static final int VIEW_DISTANCE = 13;
	/** Bord du monde (30 millions de blocs), en sections. */
	private static final int WORLD_EDGE = 1_875_000;
	private static final String SEED = "20261223";
	private static final int JOURNEY_VIEW = 6;
	private static final int GENERATION_TICKS = 6000;
	/** Part de pixels différents tolérée entre une vue et la même tout refaite (mesuré : aucun pixel). */
	private static final double SAME_AS_REBUILT = 0.0005;
	/**
	 * Et entre deux visites : la dernière rangée de chunks, au bord de la vue, n'apparaît que si ses voisins, hors de la vue, sont déjà
	 * chargés, ce qui dépend du chemin suivi (mesuré : 0,2 %, des arbres dans la brume).
	 */
	private static final double SAME_PLACE = 0.01;

	/** Case d'un stockage : la section, la marque « à refaire » de {@code SectionDirtyState}, et le nombre de lectures. */
	private static final class Slot implements RotatingSectionStorage.Value {
		private static long reads;
		private long node;
		private boolean dirty = true;

		@Override
		public void setSectionNode(long sectionNode) {
			if (node != sectionNode) {
				node = sectionNode;
				dirty = true;
			}
		}

		@Override
		public long getSectionNode() {
			reads++;
			return node;
		}
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> {
			boolean saved = SectionColumns.enabled;
			try {
				SplittableRandom random = new SplittableRandom(20_261_225L);
				sameAsVanilla(random, 2, -4, 19, 600);
				sameAsVanilla(random, 5, 0, 15, 600);
				sameAsVanilla(random, VIEW_DISTANCE, SPACE_MIN_SECTION, SPACE_MIN_SECTION + SPACE_SECTIONS - 1, 150);
				sameTrackerAsVanilla(random, 300);
				work();
				durations();
			} finally {
				SectionColumns.enabled = saved;
			}
		});
		journey(context);
	}

	// --- Différentiel ----------------------------------------------------------------------------------------------------

	private static void sameAsVanilla(SplittableRandom random, int radius, int minY, int maxY, int steps) {
		RotatingSectionStorage<Slot> vanilla = new RotatingSectionStorage<>(radius, minY, maxY, (index, node) -> new Slot());
		RotatingSectionStorage<Slot> ours = new RotatingSectionStorage<>(radius, minY, maxY, (index, node) -> new Slot());
		List<Slot> expected = slots(vanilla);
		List<Slot> actual = slots(ours);
		int changed = 0;
		int refused = 0;
		for (SectionPos center : route(random, radius, steps)) {
			boolean vanillaResult = reposition(vanilla, center, false);
			boolean ourResult = reposition(ours, center, true);
			check(vanillaResult == ourResult, "valeur rendue " + ourResult + " au lieu de " + vanillaResult + " vers " + center);
			check(vanilla.centerSectionPos().equals(ours.centerSectionPos()), "centre " + ours.centerSectionPos() + " au lieu de " + center);
			refused += ourResult ? 0 : 1;
			for (int i = 0; i < expected.size(); i++) {
				Slot a = expected.get(i);
				Slot b = actual.get(i);
				if (a.node != b.node || a.dirty != b.dirty) {
					throw new AssertionError("case " + i + " vers " + center + " : section " + SectionPos.of(b.node) + (b.dirty ? " à refaire" : " faite")
						+ " au lieu de " + SectionPos.of(a.node) + (a.dirty ? " à refaire" : " faite"));
				}
				changed += a.dirty ? 1 : 0;
				// Sections maillées entre deux images, les mêmes des deux côtés ; la plupart, pour que les marques neuves se voient.
				if (random.nextInt(8) != 0) {
					a.dirty = false;
					b.dirty = false;
				}
			}
		}
		check(changed > 0 && refused > 0, "la suite de centres n'essaie pas tout : " + changed + " marques, " + refused + " centres inchangés");
		SpaceCraft.LOGGER.info("[SectionReposition] rayon {}, {} sections de haut : {} centres, {} marques « à refaire », états identiques à vanilla", radius,
			maxY - minY + 1, steps, changed);
	}

	/** Le suivi des sections à refaire du jeu, mêmes suites : marques (joueur compris) lues par son API. */
	private static void sameTrackerAsVanilla(SplittableRandom random, int steps) {
		int radius = 4;
		LevelHeightAccessor height = LevelHeightAccessor.create(-64, 384);
		SectionUpdateTracker vanilla = new SectionUpdateTracker(height, radius);
		SectionUpdateTracker ours = new SectionUpdateTracker(height, radius);
		for (SectionPos center : route(random, radius, steps)) {
			SectionColumns.enabled = false;
			vanilla.repositionCamera(center);
			SectionColumns.enabled = true;
			ours.repositionCamera(center);
			for (int x = center.x() - radius - 1; x <= center.x() + radius + 1; x++) {
				for (int z = center.z() - radius - 1; z <= center.z() + radius + 1; z++) {
					for (int y = height.getMinSectionY(); y <= height.getMaxSectionY(); y++) {
						long node = SectionPos.asLong(x, y, z);
						SectionUpdateTracker.SectionDirtyState a = vanilla.getDirtyState(node);
						SectionUpdateTracker.SectionDirtyState b = ours.getDirtyState(node);
						check((a == null) == (b == null), "section " + SectionPos.of(node) + " suivie d'un seul côté");
						if (a == null) {
							continue;
						}
						check(a.getSectionNode() == node && b.getSectionNode() == node, "suivi : section " + SectionPos.of(b.getSectionNode()) + " au lieu de "
							+ SectionPos.of(node));
						check(a.isDirty() == b.isDirty() && a.isDirtyFromPlayer() == b.isDirtyFromPlayer(), "suivi : marques différentes en " + SectionPos.of(node));
						switch (random.nextInt(8)) {
							case 0 -> {
							}
							case 1 -> {
								a.setDirty(true);
								b.setDirty(true);
							}
							default -> {
								a.setNotDirty();
								b.setNotDirty();
							}
						}
					}
				}
			}
		}
		SpaceCraft.LOGGER.info("[SectionReposition] SectionUpdateTracker : {} centres, marques identiques à vanilla", steps);
	}

	/** Suite de centres : chaque sorte de déplacement du jeu, plusieurs départs (négatifs, autour de zéro, bord du monde). */
	private static List<SectionPos> route(SplittableRandom random, int radius, int steps) {
		List<SectionPos> centers = new ArrayList<>();
		SectionPos center = SectionPos.of(-3, 2, 1);
		SectionPos previous = center;
		centers.add(center);
		while (centers.size() < steps) {
			int x = center.x();
			int y = center.y();
			int z = center.z();
			SectionPos next = switch (random.nextInt(9)) {
				case 0 -> SectionPos.of(x + sign(random), y, z);
				case 1 -> SectionPos.of(x, y, z + sign(random));
				case 2 -> SectionPos.of(x, y + sign(random), z);
				case 3 -> SectionPos.of(x + sign(random), y + sign(random), z + sign(random));
				case 4 -> previous;
				case 5 -> center;
				case 6 -> SectionPos.of(x + random.nextInt(-2 * radius - 2, 2 * radius + 3), y, z + random.nextInt(-2 * radius - 2, 2 * radius + 3));
				case 7 -> SectionPos.of(x + (2 * radius + 1) * sign(random), y + random.nextInt(-300, 301), z);
				default -> switch (random.nextInt(3)) {
					case 0 -> SectionPos.of(random.nextInt(-100_000, 0), y, random.nextInt(-100_000, 0));
					case 1 -> SectionPos.of(random.nextInt(-radius, radius + 1), 0, random.nextInt(-radius, radius + 1));
					default -> SectionPos.of(WORLD_EDGE * sign(random), y, WORLD_EDGE * sign(random));
				};
			};
			previous = center;
			center = next;
			centers.add(center);
		}
		return centers;
	}

	private static int sign(SplittableRandom random) {
		return random.nextBoolean() ? 1 : -1;
	}

	// --- Travail et durées -------------------------------------------------------------------------------------------------

	/** Sections relues par un pas, aux dimensions de l'espace : un raccourci qui ne s'applique plus se voit ici, pas au chronomètre. */
	private static void work() {
		RotatingSectionStorage<Slot> storage = new RotatingSectionStorage<>(VIEW_DISTANCE, SPACE_MIN_SECTION, SPACE_MIN_SECTION + SPACE_SECTIONS - 1,
			(index, node) -> new Slot());
		int row = 2 * VIEW_DISTANCE + 1;
		SectionPos center = SectionPos.of(-40, 3, 25);
		check(reads(storage, center, true) == storage.size(), "premier placement : toutes les sections");
		check(reads(storage, center.offset(0, 1, 0), true) == 0L, "pas en hauteur : aucune section");
		check(reads(storage, center.offset(1, 1, 0), true) == (long) row * SPACE_SECTIONS, "pas en x : une rangée de colonnes");
		check(reads(storage, center.offset(1, 1, -1), true) == (long) row * SPACE_SECTIONS, "pas en z : une rangée de colonnes");
		check(reads(storage, center.offset(2, 2, 0), true) == (2L * row - 1L) * SPACE_SECTIONS, "pas en diagonale : deux rangées qui se croisent");
		check(reads(storage, center.offset(2, 3, 0), false) == storage.size(), "témoin : vanilla relit tout pour un pas en hauteur");
	}

	private static long reads(RotatingSectionStorage<Slot> storage, SectionPos center, boolean shortcut) {
		long before = Slot.reads;
		check(reposition(storage, center, shortcut), "centre inchangé : " + center);
		return Slot.reads - before;
	}

	/** Vrai suivi des sections du jeu, aux dimensions de l'espace : un pas en hauteur, puis un pas en x, vanilla et raccourci alternés. */
	private static void durations() {
		SectionUpdateTracker tracker = new SectionUpdateTracker(LevelHeightAccessor.create(SPACE_MIN_SECTION * 16, SPACE_SECTIONS * 16), VIEW_DISTANCE);
		SectionPos center = SectionPos.of(90, 0, 40);
		tracker.repositionCamera(center);
		int rounds = 60;
		double[][] millis = new double[4][rounds];
		for (int i = 0; i < rounds; i++) {
			for (int k = 0; k < 4; k++) {
				center = k < 2 ? center.offset(0, 1, 0) : center.offset(1, 0, 0);
				SectionColumns.enabled = k % 2 == 1;
				long start = System.nanoTime();
				tracker.repositionCamera(center);
				millis[k][i] = (System.nanoTime() - start) / 1.0e6;
			}
		}
		for (double[] series : millis) {
			Arrays.sort(series);
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SectionReposition] %d sections, médiane (95e centile) : pas en hauteur vanilla %.3f (%.3f) ms,"
			+ " raccourci %.4f (%.4f) ms ; pas en x vanilla %.3f (%.3f) ms, raccourci %.4f (%.4f) ms", tracker.size(), millis[0][rounds / 2],
			millis[0][rounds * 95 / 100], millis[1][rounds / 2], millis[1][rounds * 95 / 100], millis[2][rounds / 2], millis[2][rounds * 95 / 100],
			millis[3][rounds / 2], millis[3][rounds * 95 / 100]));
	}

	// --- Voyage dans un monde ordinaire --------------------------------------------------------------------------------------

	private static void journey(ClientGameTestContext context) {
		int viewDistance = context.computeOnClient(minecraft -> minecraft.options.renderDistance().get());
		double fadeIn = context.computeOnClient(minecraft -> minecraft.options.chunkSectionFadeInTime().get());
		CloudStatus clouds = context.computeOnClient(minecraft -> minecraft.options.cloudStatus().get());
		try (TestSingleplayerContext world = context.worldBuilder()
			.adjustSettings(creator -> {
				creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(
					creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.NORMAL)));
				creator.setSeed(SEED);
			}).create()) {
			TestServerContext server = world.getServer();
			for (String command : new String[] {"time set noon", "weather clear", "gamerule advance_time false", "gamerule spawn_mobs false",
				"gamerule random_tick_speed 0", "gamemode spectator @a"}) {
				server.runCommand(command);
			}
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, true);
				minecraft.options.chunkSectionFadeInTime().set(0.0);
				minecraft.options.cloudStatus().set(CloudStatus.OFF);
				minecraft.options.renderDistance().set(JOURNEY_VIEW);
				minecraft.options.broadcastOptions();
			});
			double[] home = {0.5, 130.0, 0.5};
			double[] far = {-520.5, 190.0, 410.5};
			Path departure = settledShot(context, world, home, "depart");
			fly(context, server, home, far);
			sameAsRebuilt(context, world, far, "loin");
			fly(context, server, far, home);
			sameImage(departure, sameAsRebuilt(context, world, home, "retour"), "retour au départ", SAME_PLACE);
			// Allers-retours serrés autour de limites de sections, sur chaque axe et en diagonale.
			for (int[] axis : new int[][] {{1, 0, 0}, {0, 0, 1}, {0, 1, 0}, {1, 1, 1}, {-1, 0, 1}}) {
				for (int i = 0; i < 6; i++) {
					double reach = i % 2 == 0 ? 40.0 : 0.0;
					teleport(server, home[0] + axis[0] * reach, home[1] + axis[1] * reach, home[2] + axis[2] * reach);
					context.waitTicks(2);
				}
			}
			sameImage(departure, sameAsRebuilt(context, world, home, "allers_retours"), "allers-retours", SAME_PLACE);
			teleport(server, 30_000.5, 150.0, -30_000.5);
			context.waitTicks(40);
			Path back = sameAsRebuilt(context, world, home, "apres_saut");
			sameImage(departure, back, "saut lointain et retour", SAME_PLACE);
			// Un bloc posé après tout cela : sa section est encore bien suivie, donc remaillée.
			server.runCommand("fill -12 118 -40 12 134 -40 minecraft:gold_block");
			Path wall = settledShot(context, world, home, "bloc_pose");
			check(changed(back, wall) > 0.05, "le mur posé n'apparaît pas : " + changed(back, wall));
		} finally {
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				minecraft.options.chunkSectionFadeInTime().set(fadeIn);
				minecraft.options.cloudStatus().set(clouds);
				minecraft.options.renderDistance().set(viewDistance);
			});
		}
	}

	/** Vol en ligne droite, 4 blocs par tick : la caméra passe d'une section à l'autre comme en jeu, sans attendre les chunks. */
	private static void fly(ClientGameTestContext context, TestServerContext server, double[] from, double[] to) {
		double length = Math.sqrt(Math.pow(to[0] - from[0], 2) + Math.pow(to[1] - from[1], 2) + Math.pow(to[2] - from[2], 2));
		int ticks = (int) Math.ceil(length / 4.0);
		for (int tick = 1; tick <= ticks; tick++) {
			double t = (double) tick / ticks;
			teleport(server, from[0] + (to[0] - from[0]) * t, from[1] + (to[1] - from[1]) * t, from[2] + (to[2] - from[2]) * t);
			context.waitTick();
		}
	}

	private static void teleport(TestServerContext server, double x, double y, double z) {
		server.runCommand(String.format(Locale.ROOT, "tp @a %.3f %.3f %.3f 180 20", x, y, z));
	}

	/** Vue de {@code place} telle que le voyage l'a laissée, puis la même tout refaite (sections neuves) : aucune différence. */
	private static Path sameAsRebuilt(ClientGameTestContext context, TestSingleplayerContext world, double[] place, String name) {
		Path travelled = settledShot(context, world, place, name);
		context.runOnClient(minecraft -> minecraft.levelExtractor.allChanged());
		sameImage(settledShot(context, world, place, name + "_refait"), travelled, name + " contre la vue refaite", SAME_AS_REBUILT);
		return travelled;
	}

	private static Path settledShot(ClientGameTestContext context, TestSingleplayerContext world, double[] place, String name) {
		teleport(world.getServer(), place[0], place[1], place[2]);
		context.waitTicks(20);
		// Terrain normal à générer : bien plus long que le maillage, attendu à part.
		int download = world.getConnection().waitForChunksDownload(GENERATION_TICKS);
		int render = world.getConnection().waitForChunksRender();
		world.getServer().runCommand("kill @e[type=!minecraft:player]");
		context.waitTicks(30);
		world.getConnection().waitForChunksRender();
		SpaceCraft.LOGGER.info("[SectionReposition] {} : chunks reçus en {} ticks, affichés {} ticks plus tard", name, download, render);
		return Shots.take(context, "recentrage_" + name);
	}

	private static void sameImage(Path expected, Path actual, String step, double tolerance) {
		double changed = changed(expected, actual);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SectionReposition] %s : %.3f %% de pixels différents", step, 100.0 * changed));
		check(changed < tolerance, step + " : " + 100.0 * changed + " % de pixels différents entre " + expected + " et " + actual);
	}

	/** Part des pixels qui diffèrent nettement (plus de 24 niveaux sur une composante : l'eau, animée, reste en dessous). */
	private static double changed(Path first, Path second) {
		try {
			BufferedImage a = ImageIO.read(first.toFile());
			BufferedImage b = ImageIO.read(second.toFile());
			check(a.getWidth() == b.getWidth() && a.getHeight() == b.getHeight(), "captures de tailles différentes");
			int changed = 0;
			for (int y = 0; y < a.getHeight(); y++) {
				for (int x = 0; x < a.getWidth(); x++) {
					int pa = a.getRGB(x, y);
					int pb = b.getRGB(x, y);
					boolean differs = false;
					for (int shift = 0; shift <= 16; shift += 8) {
						differs |= Math.abs((pa >> shift & 0xFF) - (pb >> shift & 0xFF)) > 24;
					}
					changed += differs ? 1 : 0;
				}
			}
			return (double) changed / (a.getWidth() * a.getHeight());
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static boolean reposition(RotatingSectionStorage<?> storage, SectionPos center, boolean shortcut) {
		SectionColumns.enabled = shortcut;
		return storage.repositionCenter(center);
	}

	private static List<Slot> slots(RotatingSectionStorage<Slot> storage) {
		List<Slot> slots = new ArrayList<>(storage.size());
		storage.forEach(slots::add);
		return slots;
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
