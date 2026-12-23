package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.OreType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.space.Asteroid;
import com.spacecraft.space.AsteroidChunkGenerator;
import com.spacecraft.space.AsteroidField;
import com.spacecraft.space.AsteroidMaterial;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.SpaceTravel;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.slice.SpaceSliceLevels;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Espace, dans un vrai monde solo (le serveur de GameTest ne charge pas les dimensions des packs de données) :
 * dimension chargée avec son générateur, sans météo, coût de génération comparé à l'overworld ; arrivée par
 * {@code /spacecraft space} en apesanteur (P5 : gravité de champ nulle, M3), joueur lâché au-dessus du sol qui flotte ; captures (build/run/clientGameTest/screenshots)
 * du ciel noir étoilé avec le soleil fixe dans plusieurs directions (y compris sous l'horizon vanilla, y = 63),
 * de l'astéroïde de glace, de l'astéroïde de départ (P6c : en (0, {@value AsteroidField#START_CENTER_Y}, 0)), d'un gisement
 * affleurant ; répartition v2 des astéroïdes (P6C_DESIGN, « Répartition des astéroïdes v2 ») : groupe le plus proche du point
 * d'arrivée de la montée au-dessus du centre du dessus de la Terre, trouvé par le champ et filmé de près ({@code space_10_amas}),
 * dont les blocs doivent être exactement ceux du champ ; groupe le plus proche de l'origine dans la tranche +2
 * ({@code asteroide_01_haut}) et dans la tranche −3 ({@code asteroide_02_bas}) ; vue large depuis le point d'arrivée de la montée à
 * 32 chunks de vue, vers ce groupe ({@code space_11_arrivee_montee}), depuis une arrivée du dessus d'où un astéroïde est dans la
 * distance de vue ({@code space_11b_arrivee_groupe_en_vue}), puis ce groupe vu à la limite de la distance de vue en venant de
 * l'arrivée ({@code space_12_groupe_limite_de_vue}) ; retour dans l'overworld et gravité rétablie.
 */
public class SpaceClientGameTest implements FabricClientGameTest {
	private static final String IN_SPACE = "execute in spacecraft:space run ";
	private static final int RENDER_DISTANCE = 10;
	/**
	 * Distances de vue des gros plans de groupes (un champ s'étend jusqu'à ≈ 400 blocs de son centre) : au moins, au plus (la
	 * plus grande permise ; ≈ 1 min d'attente de génération à 32 chunks).
	 */
	private static final int GROUP_RENDER_DISTANCE = 16;
	private static final int GROUP_MAX_RENDER_DISTANCE = 32;
	/** Distance de vue la plus grande permise par le jeu (options, mémoire ≥ 1 Go) : vue large depuis l'arrivée de la montée. */
	private static final int MAX_RENDER_DISTANCE = 32;
	/** Portée (blocs) de la recherche d'un groupe autour d'un point. */
	private static final double GROUP_SEARCH_RANGE = 8_000;
	/** Arrivée de la montée au-dessus du centre du dessus de la Terre (pieds) : 48 blocs au-dessus de la face, quelle que soit l'ancre. */
	private static final double ARRIVAL_X = EarthLayout.CENTER_X + 0.5;
	private static final double ARRIVAL_Y = EarthLayout.CENTER_Y + EarthLayout.HALF_SIZE + EarthLayout.spaceArrivalGap;
	private static final double ARRIVAL_Z = EarthLayout.CENTER_Z + 0.5;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		int defaultRenderDistance = context.computeOnClient(minecraft -> minecraft.options.renderDistance().get());
		double defaultFadeIn = context.computeOnClient(minecraft -> minecraft.options.chunkSectionFadeInTime().get());
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, true);
			// Pas de fondu d'apparition des sections : une capture juste après un déplacement serait à moitié dessinée.
			minecraft.options.chunkSectionFadeInTime().set(0.0);
		});
		try {
			run(context);
		} finally {
			context.runOnClient(minecraft -> {
				minecraft.options.renderDistance().set(defaultRenderDistance);
				minecraft.options.chunkSectionFadeInTime().set(defaultFadeIn);
			});
		}
	}

	private static void run(ClientGameTestContext context) {
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();

			server.runCommand("spacecraft space @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
			world.getConnection().waitForChunksRender();
			context.waitTicks(40);
			checkServerSide(server);
			checkArrival(context);
			Shots.take(context, "space_01_arrivee");
			checkFloating(context, server);

			server.runCommand("gamemode spectator @a");
			// Le harnais impose 5 chunks de vue (80 blocs), à peine plus que la zone dégagée autour du départ.
			// La distance demandée par le joueur n'est transmise au serveur qu'avec les options du client.
			context.runOnClient(minecraft -> {
				minecraft.options.renderDistance().set(RENDER_DISTANCE);
				minecraft.options.broadcastOptions();
			});
			context.waitTicks(20);
			waitForView(context);
			int eye = AsteroidField.START_CENTER_Y + 20;
			view(context, world, "space_02_soleil_est", 0.5, eye, 0.5, -90, -45);
			view(context, world, "space_03_glace", 0.5, eye, 0.5, -124, 2);
			view(context, world, "space_04_ouest", 0.5, eye, 0.5, 90, -5);
			view(context, world, "space_05_nord", 0.5, eye, 0.5, 180, 5);
			view(context, world, "space_06_zenith", 0.5, eye, 0.5, 0, -90);
			// Sous y = 63, le ciel vanilla masquerait l'hémisphère inférieur par un disque noir (le vide autour du départ s'étend
			// à plus de 1,5 km : rien d'autre en vue).
			view(context, world, "space_07_sous_horizon", 0.5, 12, 0.5, 30, 20);
			view(context, world, "space_08_vue_ensemble", -35, AsteroidField.START_CENTER_Y + 32, 30, -129.7F, 28.4F);
			oreCloseUp(context, world);
			double[] nearArrival = groupView(context, world, 0, "space_10_amas", true, ARRIVAL_X, ARRIVAL_Y, ARRIVAL_Z);
			groupView(context, world, 2, "asteroide_01_haut", false, 0.5, 0.5, 0.5);
			groupView(context, world, -3, "asteroide_02_bas", false, 0.5, 0.5, 0.5);
			arrivalViews(context, world, nearArrival);

			server.runCommand("gamemode survival @a");
			server.runCommand("spacecraft space return @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == Level.OVERWORLD, 600);
			context.waitTicks(10);
			double gravity = context.computeOnClient(minecraft -> minecraft.player.getGravity());
			double attribute = context.computeOnClient(minecraft -> minecraft.player.getAttributeValue(Attributes.GRAVITY));
			SpaceCraft.LOGGER.info("[SpaceClientTest] retour dans l'overworld, gravité client {} (attribut {})", gravity, attribute);
			if (Math.abs(gravity - 0.08) > 1.0e-6 || Math.abs(attribute - 0.08) > 1.0e-6) {
				throw new AssertionError("Gravité non rétablie après le retour : " + gravity + " (attribut " + attribute + ")");
			}
		}
	}

	/**
	 * Côté serveur d'un vrai monde solo (le serveur de GameTest ne charge pas les dimensions des packs de
	 * données) : la dimension est chargée avec son générateur, sans météo, l'arrivée est sur un sol du biome
	 * de l'espace. Mesure aussi le coût de génération complet (chaîne du serveur, lumière comprise) de chunks neufs.
	 */
	private static void checkServerSide(TestServerContext server) {
		String report = server.computeOnServer(minecraftServer -> {
			ServerLevel space = minecraftServer.getLevel(SpaceDimensions.SPACE);
			if (space == null) {
				return "ERREUR dimension absente";
			}
			Vec3 arrival = SpaceTravel.arrivalPoint(space);
			BlockPos ground = BlockPos.containing(arrival).below();
			List<String> problems = new ArrayList<>();
			if (!(space.getChunkSource().getGenerator() instanceof AsteroidChunkGenerator)) {
				problems.add("générateur " + space.getChunkSource().getGenerator());
			}
			if (space.canHaveWeather() || space.getRainLevel(1.0F) != 0.0F) {
				problems.add("météo active");
			}
			if (space.getBlockState(ground).isAir() || arrival.y < AsteroidField.START_CENTER_Y + 11 || arrival.y > AsteroidField.START_CENTER_Y + 19) {
				problems.add("arrivée " + arrival);
			}
			if (!space.getBiome(ground.above()).is(SpaceDimensions.SPACE_BIOME)) {
				problems.add("biome " + space.getBiome(ground.above()));
			}

			int side = 6;
			// Répartition sur une autre zone : génération jusqu'aux features, puis lumière et fin de chaîne.
			long splitStart = System.nanoTime();
			for (int x = 0; x < side; x++) {
				for (int z = 0; z < side; z++) {
					space.getChunkSource().getChunk(-400 + x, -400 + z, ChunkStatus.FEATURES, true);
				}
			}
			long splitMiddle = System.nanoTime();
			for (int x = 0; x < side; x++) {
				for (int z = 0; z < side; z++) {
					space.getChunk(-400 + x, -400 + z);
				}
			}
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SpaceClientTest] jusqu'aux features %.2f ms par chunk, puis jusqu'au chunk complet %.2f ms par chunk",
				(splitMiddle - splitStart) / 1.0e6 / (side * side), (System.nanoTime() - splitMiddle) / 1.0e6 / (side * side)));
			double spaceMs = generationTime(space, 400, side);
			// Référence : la même mesure sur l'overworld vanilla, à distance de tout chunk déjà généré.
			double overworldMs = generationTime(minecraftServer.overworld(), 400, side);
			int sections = 0;
			for (int x = 0; x < side; x++) {
				for (int z = 0; z < side; z++) {
					LevelChunk chunk = space.getChunk(400 + x, 400 + z);
					for (int section = 0; section < chunk.getSectionsCount(); section++) {
						sections += chunk.getSection(section).hasOnlyAir() ? 0 : 1;
					}
				}
			}
			return (problems.isEmpty() ? "OK" : "ERREUR " + problems) + String.format(Locale.ROOT,
				" ; arrivée %s sur %s ; génération complète de %d chunks neufs (temps mur) : espace %.2f ms par chunk"
					+ " (%.1f sections non vides par chunk), overworld vanilla %.2f ms par chunk",
				arrival, space.getBlockState(ground), side * side, spaceMs, (double) sections / (side * side), overworldMs);
		});
		SpaceCraft.LOGGER.info("[SpaceClientTest] serveur : {}", report);
		if (report.startsWith("ERREUR")) {
			throw new AssertionError("Dimension espace incorrecte : " + report);
		}
	}

	/**
	 * Attend les chunks d'un disque autour du joueur, puis la compilation de toutes les sections visibles. Le
	 * {@code waitForChunksRender} du harnais exige le carré complet de la distance de vue, alors que le serveur
	 * n'envoie qu'un disque : au-delà de 5 chunks, les coins n'arrivent jamais.
	 */
	private static void waitForView(ClientGameTestContext context) {
		int radius = context.computeOnClient(minecraft -> minecraft.options.renderDistance().get()) - 2;
		AtomicReference<String> state = new AtomicReference<>("");
		try {
			context.waitFor(minecraft -> {
				ClientLevel level = minecraft.level;
				ChunkPos center = minecraft.player.chunkPosition();
				int missing = 0;
				for (int dx = -radius; dx <= radius; dx++) {
					for (int dz = -radius; dz <= radius; dz++) {
						if (dx * dx + dz * dz <= radius * radius && level.getChunk(center.x() + dx, center.z() + dz, ChunkStatus.FULL, false) == null) {
							missing++;
						}
					}
				}
				boolean rendered = minecraft.levelRenderer.hasRenderedAllSections();
				state.set("centre " + center + ", chunks manquants " + missing + ", sections compilées " + rendered
					+ ", distance effective " + minecraft.options.getEffectiveRenderDistance());
				return missing == 0 && rendered;
			}, 4800);
		} catch (AssertionError e) {
			throw new AssertionError("Vue incomplète : " + state.get(), e);
		}
	}

	/** Temps moyen (ms) pour obtenir un chunk complet neuf, chunks demandés un par un sur le thread serveur. */
	private static double generationTime(ServerLevel level, int base, int side) {
		long start = System.nanoTime();
		for (int x = 0; x < side; x++) {
			for (int z = 0; z < side; z++) {
				level.getChunk(base + x, base + z);
			}
		}
		return (System.nanoTime() - start) / 1.0e6 / (side * side);
	}

	/** Arrivée sur l'astéroïde de départ, en apesanteur côté client (gravité de champ nulle, attribut inchangé). */
	private static void checkArrival(ClientGameTestContext context) {
		context.waitTicks(5);
		String state = context.computeOnClient(minecraft -> String.format(Locale.ROOT, "position %.2f %.2f %.2f, gravité %.5f (attribut %.5f)",
			minecraft.player.getX(), minecraft.player.getY(), minecraft.player.getZ(), minecraft.player.getGravity(),
			minecraft.player.getAttributeValue(Attributes.GRAVITY)));
		SpaceCraft.LOGGER.info("[SpaceClientTest] arrivée : {}", state);
		double y = context.computeOnClient(minecraft -> minecraft.player.getY());
		double gravity = context.computeOnClient(minecraft -> minecraft.player.getGravity());
		double attribute = context.computeOnClient(minecraft -> minecraft.player.getAttributeValue(Attributes.GRAVITY));
		if (y < AsteroidField.START_CENTER_Y + 11 || y > AsteroidField.START_CENTER_Y + 20 || gravity != 0.0 || Math.abs(attribute - 0.08) > 1.0e-6) {
			throw new AssertionError("Arrivée incorrecte : " + state);
		}
	}

	/** Lâché à 3 blocs au-dessus du sol, jetpack éteint : en apesanteur, le joueur reste en place (±0,2) pendant 60 ticks. */
	private static void checkFloating(ClientGameTestContext context, TestServerContext server) {
		double groundY = context.computeOnClient(minecraft -> minecraft.player.getY());
		server.runCommand(String.format(Locale.ROOT, IN_SPACE + "tp @a 0.5 %.2f 0.5", groundY + 3.0));
		context.waitTicks(5);
		double startY = context.computeOnClient(minecraft -> minecraft.player.getY());
		context.waitTicks(60);
		double endY = context.computeOnClient(minecraft -> minecraft.player.getY());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SpaceClientTest] apesanteur : lâché à %.2f, %.2f après 60 ticks", startY, endY));
		if (Math.abs(startY - (groundY + 3.0)) > 0.2 || Math.abs(endY - startY) > 0.2) {
			throw new AssertionError(String.format(Locale.ROOT, "Le joueur ne flotte pas : %.2f → %.2f (sol %.2f)", startY, endY, groundY));
		}
		Shots.take(context, "space_01b_apesanteur");
	}

	private static void view(ClientGameTestContext context, TestSingleplayerContext world, String name, double x, double y, double z,
		float yaw, float pitch) {
		view(context, world, name, SpaceDimensions.SPACE, x, y, z, yaw, pitch);
	}

	/** Capture depuis (x, y, z) (pieds) dans la tranche {@code level}, une fois les chunks autour reçus et compilés. */
	private static void view(ClientGameTestContext context, TestSingleplayerContext world, String name, ResourceKey<Level> level, double x, double y,
		double z, float yaw, float pitch) {
		world.getServer().runCommand(String.format(Locale.ROOT, "execute in %s run tp @a %.2f %.2f %.2f %.1f %.1f", level.identifier(), x, y, z, yaw,
			pitch));
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == level && minecraft.gui.screen() == null, 600);
		context.waitTicks(3);
		waitForView(context);
		context.waitTicks(2);
		Shots.take(context, name);
	}

	/** Gros plan d'un gisement du mod qui affleure sur l'astéroïde de départ, vu de trois quarts au-dessus. */
	private static void oreCloseUp(ClientGameTestContext context, TestSingleplayerContext world) {
		BlockPos ore = world.getServer().computeOnServer(server -> {
			ServerLevel space = server.getLevel(SpaceDimensions.SPACE);
			BlockPos best = null;
			int bestCount = 0;
			for (int x = -14; x <= 14; x++) {
				for (int z = -14; z <= 14; z++) {
					BlockPos top = topOf(space, x, z);
					if (top != null && isModOre(space.getBlockState(top).getBlock())) {
						// Le plus entouré d'autres affleurements : le cœur visible d'un gisement.
						int count = 0;
						for (int dx = -2; dx <= 2; dx++) {
							for (int dz = -2; dz <= 2; dz++) {
								BlockPos near = topOf(space, x + dx, z + dz);
								count += near != null && isModOre(space.getBlockState(near).getBlock()) ? 1 : 0;
							}
						}
						if (count > bestCount) {
							bestCount = count;
							best = top;
						}
					}
				}
			}
			return best;
		});
		if (ore == null) {
			throw new AssertionError("Aucun minerai du mod n'affleure sur l'astéroïde de départ");
		}
		SpaceCraft.LOGGER.info("[SpaceClientTest] gisement affleurant en {}", ore);
		double eyeX = ore.getX() + 0.5 - 3.0;
		double eyeY = ore.getY() + 4.0;
		double eyeZ = ore.getZ() + 0.5 - 3.0;
		double dx = ore.getX() + 0.5 - eyeX;
		double dy = ore.getY() + 0.5 - (eyeY + 1.62);
		double dz = ore.getZ() + 0.5 - eyeZ;
		float yaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
		float pitch = (float) (-Mth.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * Mth.RAD_TO_DEG);
		view(context, world, "space_09_gisement", eyeX, eyeY, eyeZ, yaw, pitch);
	}

	/** Change la distance de vue (transmise au serveur avec les options du client) et attend un peu. */
	private static void setRenderDistance(ClientGameTestContext context, int chunks) {
		context.runOnClient(minecraft -> {
			minecraft.options.renderDistance().set(chunks);
			minecraft.options.broadcastOptions();
		});
		context.waitTicks(10);
	}

	/**
	 * Groupe d'astéroïdes (répartition v2) de la tranche {@code slice} proche du point (fromX, fromY, fromZ), trouvé par le
	 * champ parmi ceux à moins de {@value #GROUP_SEARCH_RANGE} blocs. Filmé depuis un point vide (vérifié sur le champ : une caméra de
	 * spectateur dans la roche voit à travers l'astéroïde), du côté du point de départ de la recherche, un peu au-dessus, cadré sur
	 * la boîte de ses astéroïdes gardés, tous dans la distance de vue ({@value #GROUP_RENDER_DISTANCE} à
	 * {@value #GROUP_MAX_RENDER_DISTANCE} chunks). Le groupe choisi est le plus proche, parmi les huit plus proches, qui a au moins
	 * trois astéroïdes gardés dans une boîte de 260 blocs de demi-diagonale au plus (sinon au moins trois astéroïdes, sinon le plus
	 * proche). Puis, si {@code compareWithField}, sur les chunks chargés qui recoupent le groupe, les blocs
	 * du monde (chaîne de génération réelle, remplissage asynchrone) doivent être exactement ceux du champ.
	 *
	 * @return centre (x, y, z) et rayon du groupe filmé
	 */
	private static double[] groupView(ClientGameTestContext context, TestSingleplayerContext world, int slice, String name, boolean compareWithField,
		double fromX, double fromY, double fromZ) {
		ResourceKey<Level> key = SpaceSliceLevels.key(slice);
		double[] group = world.getServer().computeOnServer(server -> {
			AsteroidField field = field(server.getLevel(key));
			List<AsteroidField.Group> near = field.groupsNear(fromX, fromY, fromZ, GROUP_SEARCH_RANGE);
			if (near.isEmpty()) {
				throw new AssertionError("Aucun groupe à moins de " + GROUP_SEARCH_RANGE + " blocs de " + fromX + " " + fromY + " " + fromZ
					+ " dans la tranche " + slice);
			}
			// Un groupe qui se voit en entier : au moins trois astéroïdes gardés, ramassés, parmi les huit plus proches.
			AsteroidField.Group best = near.stream().limit(8).filter(candidate -> candidate.members().size() >= 3 && halfDiagonal(bounds(candidate)) <= 260)
				.findFirst().orElse(near.stream().limit(8).filter(candidate -> candidate.members().size() >= 3).findFirst().orElse(near.getFirst()));
			int[] counts = new int[5];
			for (AsteroidField.Group candidate : near) {
				for (Asteroid member : candidate.members()) {
					double d = Math.sqrt(Math.pow(member.centerX() - fromX, 2) + Math.pow(member.centerY() - fromY, 2) + Math.pow(member.centerZ() - fromZ, 2));
					for (int km = 1; km <= 5; km++) {
						counts[km - 1] += d < km * 1000 ? 1 : 0;
					}
				}
			}
			int[] box = bounds(best);
			Asteroid largest = best.largest();
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SpaceClientTest] tranche %d, autour de (%.0f, %.0f, %.0f) : %d groupes à moins de %.0f blocs,"
					+ " astéroïdes à moins de 1 / 2 / 3 / 4 / 5 km : %d / %d / %d / %d / %d ; groupe filmé : %s de la cellule (%d, %d, %d), centre %.0f %.0f %.0f"
					+ " (Y global %.0f), rayon %.0f, %d astéroïdes (le plus gros %s de rayon %.1f), à %.0f blocs ; le plus proche à %.0f blocs", slice, fromX,
				fromY, fromZ, near.size(), GROUP_SEARCH_RANGE, counts[0], counts[1], counts[2], counts[3], counts[4], best.kind(), best.cellX(), best.cellY(),
				best.cellZ(), best.centerX(), best.centerY(), best.centerZ(), best.globalY(), best.radius(), best.members().size(), largest.kind(),
				largest.radius(), best.distanceTo(fromX, fromY, fromZ), near.getFirst().distanceTo(fromX, fromY, fromZ)));
			double largestHalf = Math.max(largest.maxX() - largest.minX(), Math.max(largest.maxY() - largest.minY(), largest.maxZ() - largest.minZ())) / 2.0;
			return new double[] {best.centerX(), best.centerY(), best.centerZ(), best.radius(), box[0], box[1], box[2], box[3], box[4], box[5], largestHalf};
		});
		// Cadrage sur la boîte des astéroïdes gardés : centre visé, distance ≈ 1,1 × sa demi-diagonale (le champ horizontal fait
		// ≈ 100°), bornée pour que tous ses astéroïdes soient dans la distance de vue horizontale (au plus 32 chunks).
		double targetX = (group[4] + group[7] + 1) / 2.0;
		double targetY = (group[5] + group[8] + 1) / 2.0;
		double targetZ = (group[6] + group[9] + 1) / 2.0;
		double extent = halfDiagonal(new int[] {(int) group[4], (int) group[5], (int) group[6], (int) group[7], (int) group[8], (int) group[9]});
		double horizontalExtent = Math.hypot(group[7] - group[4] + 1, group[9] - group[6] + 1) / 2.0;
		double distance = Math.clamp(extent * 1.1 + 30.0, group[10] + 50.0, Math.max(group[10] + 50.0, GROUP_MAX_RENDER_DISTANCE * 16.0 - 24.0 - horizontalExtent));
		int chunks = Math.clamp((int) Math.ceil((distance + horizontalExtent + 24.0) / 16.0), GROUP_RENDER_DISTANCE, GROUP_MAX_RENDER_DISTANCE);
		setRenderDistance(context, chunks);
		double towardX = fromX - targetX;
		double towardZ = fromZ - targetZ;
		double horizontal = Math.hypot(towardX, towardZ);
		double dirX = horizontal > 1.0 ? towardX / horizontal : -Math.sqrt(0.5);
		double dirZ = horizontal > 1.0 ? towardZ / horizontal : -Math.sqrt(0.5);
		double camX = targetX + dirX * distance;
		double camZ = targetZ + dirZ * distance;
		int camY = freeHeight(world, key, camX, camZ, (int) (targetY + distance * 0.3), (int) (targetY + distance * 0.3 + extent + 80));
		double drop = camY + 1.62 - targetY;
		float yaw = (float) (Mth.atan2(targetZ - camZ, targetX - camX) * Mth.RAD_TO_DEG) - 90.0F;
		float pitch = (float) Math.toDegrees(Math.atan2(drop, Math.hypot(targetX - camX, targetZ - camZ)));
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SpaceClientTest] %s : caméra à %.0f blocs du centre des astéroïdes gardés (demi-diagonale %.0f),"
			+ " %d chunks de vue", name, Math.sqrt(Math.pow(targetX - camX, 2) + Math.pow(camY + 1.62 - targetY, 2) + Math.pow(targetZ - camZ, 2)), extent,
			chunks));
		view(context, world, name, key, camX, camY, camZ, yaw, pitch);
		if (compareWithField) {
			compareWithField(world, key, group);
		}
		setRenderDistance(context, RENDER_DISTANCE);
		return new double[] {group[0], group[1], group[2], group[3]};
	}

	/**
	 * Vues depuis l'arrivée de la montée, à la plus grande distance de vue permise ({@value #MAX_RENDER_DISTANCE} chunks) : vue
	 * large depuis le centre du dessus vers le groupe filmé de près, puis depuis l'arrivée du dessus la plus proche d'un astéroïde
	 * dans la distance de vue (cylindre de 32 chunks : toute la hauteur au-dessus de la Terre), enfin ce groupe vu sur la ligne qui
	 * le joint à l'arrivée du centre, à la limite de la distance de vue (ce que voit le joueur qui s'en approche sans Distant
	 * Horizons).
	 */
	private static void arrivalViews(ClientGameTestContext context, TestSingleplayerContext world, double[] group) {
		setRenderDistance(context, MAX_RENDER_DISTANCE);
		// Depuis l'arrivée au-dessus du centre du dessus : l'astéroïde de plus grande taille apparente dans la distance de vue, ou à
		// défaut le groupe filmé de près.
		double[] center = world.getServer().computeOnServer(server -> bestVisible(field(server.getLevel(SpaceDimensions.SPACE)), ARRIVAL_X, ARRIVAL_Z));
		double[] aim = center != null ? new double[] {center[0], center[1], center[2]} : group;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SpaceClientTest] arrivée de la montée au-dessus du centre (%.1f, %.1f, %.1f), 32 chunks de vue : %s",
			ARRIVAL_X, ARRIVAL_Y, ARRIVAL_Z, center == null ? "aucun astéroïde dans la distance de vue, regard vers le groupe filmé"
				: String.format(Locale.ROOT, "astéroïde de rayon %.0f (groupe de %.0f) à %.0f blocs, en %.0f %.0f %.0f", center[4], center[5], center[3],
					center[0], center[1], center[2])));
		lookFrom(context, world, "space_11_arrivee_montee", ARRIVAL_X, ARRIVAL_Z, aim);

		// Une arrivée du dessus de la Terre (une par point de l'Overworld ; grille au pas de 128 blocs) d'où l'astéroïde visible le
		// plus grand en apparence est le plus grand de toutes.
		double[] best = world.getServer().computeOnServer(server -> {
			AsteroidField field = field(server.getLevel(SpaceDimensions.SPACE));
			double inset = EarthLayout.HALF_SIZE - 48.0;
			double[] found = null;
			for (double ax = EarthLayout.CENTER_X - inset; ax <= EarthLayout.CENTER_X + inset; ax += 128.0) {
				for (double az = EarthLayout.CENTER_Z - inset; az <= EarthLayout.CENTER_Z + inset; az += 128.0) {
					double[] candidate = bestVisible(field, ax, az);
					if (candidate != null && (found == null || candidate[4] / candidate[3] > found[4] / found[3])) {
						found = new double[] {candidate[0], candidate[1], candidate[2], candidate[3], candidate[4], candidate[5], ax, az};
					}
				}
			}
			return found;
		});
		if (best == null) {
			throw new AssertionError("Aucune arrivée de la montée d'où un astéroïde est dans la distance de vue");
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SpaceClientTest] arrivée de la montée en (%.0f, %.0f, %.0f) (Overworld : ancre %+.0f, %+.0f) :"
				+ " astéroïde de rayon %.0f (groupe de %.0f) à %.0f blocs, en %.0f %.0f %.0f", best[6], ARRIVAL_Y, best[7],
			EarthLayout.MAP_SCALE * (best[6] - EarthLayout.CENTER_X), EarthLayout.MAP_SCALE * (best[7] - EarthLayout.CENTER_Z), best[4], best[5], best[3],
			best[0], best[1], best[2]));
		lookFrom(context, world, "space_11b_arrivee_groupe_en_vue", best[6], best[7], new double[] {best[0], best[1], best[2]});

		double dx = group[0] - ARRIVAL_X;
		double dy = group[1] - (ARRIVAL_Y + 1.62);
		double dz = group[2] - ARRIVAL_Z;
		double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		float yaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
		double edge = Math.min(length, MAX_RENDER_DISTANCE * 16.0 - 48.0);
		double camX = group[0] - dx / length * edge;
		double camZ = group[2] - dz / length * edge;
		int baseY = (int) Math.floor(group[1] - dy / length * edge);
		int camY = freeHeight(world, SpaceDimensions.SPACE, camX, camZ, baseY, baseY + 200);
		double drop = camY + 1.62 - group[1];
		float edgePitch = (float) Math.toDegrees(Math.atan2(drop, Math.hypot(group[0] - camX, group[2] - camZ)));
		view(context, world, "space_12_groupe_limite_de_vue", SpaceDimensions.SPACE, camX, camY, camZ, yaw, edgePitch);
		setRenderDistance(context, RENDER_DISTANCE);
	}

	/** Capture depuis l'arrivée de la montée au-dessus de (x, z) (tranche 0), le regard vers {@code target}. */
	private static void lookFrom(ClientGameTestContext context, TestSingleplayerContext world, String name, double x, double z, double[] target) {
		double sx = target[0] - x;
		double sy = target[1] - (ARRIVAL_Y + 1.62);
		double sz = target[2] - z;
		view(context, world, name, SpaceDimensions.SPACE, x, ARRIVAL_Y, z, (float) (Mth.atan2(sz, sx) * Mth.RAD_TO_DEG) - 90.0F,
			(float) -Math.toDegrees(Math.atan2(sy, Math.hypot(sx, sz))));
	}

	/**
	 * Astéroïde (rayon ≥ 8) de plus grande taille apparente (rayon / distance) vu depuis l'arrivée de la montée au-dessus de (x, z),
	 * dans la distance de vue de {@value #MAX_RENDER_DISTANCE} chunks (cylindre : distance horizontale, toute la hauteur) :
	 * centre x, y, z, distance, rayon, astéroïdes de son groupe ; null s'il n'y en a pas.
	 */
	private static double @Nullable [] bestVisible(AsteroidField field, double x, double z) {
		double[] best = null;
		for (AsteroidField.Group candidate : field.groupsNear(x, ARRIVAL_Y, z, 1600.0)) {
			for (Asteroid asteroid : candidate.members()) {
				if (asteroid.radius() < 8.0 || Math.hypot(asteroid.centerX() - x, asteroid.centerZ() - z) > MAX_RENDER_DISTANCE * 16.0 - 48.0) {
					continue;
				}
				double d = Math.sqrt(Math.pow(asteroid.centerX() - x, 2) + Math.pow(asteroid.centerY() - ARRIVAL_Y - 1.62, 2)
					+ Math.pow(asteroid.centerZ() - z, 2));
				if (best == null || asteroid.radius() / d > best[4] / best[3]) {
					best = new double[] {asteroid.centerX(), asteroid.centerY(), asteroid.centerZ(), d, asteroid.radius(), candidate.members().size()};
				}
			}
		}
		return best;
	}

	/** Plus bas y ≥ {@code from} (jusqu'à {@code to}) où la caméra et ses alentours (7 × 9 × 7) sont vides d'après le champ. */
	private static int freeHeight(TestSingleplayerContext world, ResourceKey<Level> key, double camX, double camZ, int from, int to) {
		return world.getServer().computeOnServer(server -> {
			AsteroidField field = field(server.getLevel(key));
			int x = (int) Math.floor(camX);
			int z = (int) Math.floor(camZ);
			for (int y = from; y < Math.max(to, from + 1); y++) {
				int[] solid = {0};
				field.fill(x - 3, z - 3, x + 3, z + 3, y - 3, y + 5, (bx, by, bz, material) -> solid[0]++);
				if (solid[0] == 0) {
					return y;
				}
			}
			throw new AssertionError("Aucun point dégagé près de " + camX + " " + camZ);
		});
	}

	/** Sur les chunks chargés qui recoupent la boîte du groupe, les blocs du monde sont exactement ceux du champ. */
	private static void compareWithField(TestSingleplayerContext world, ResourceKey<Level> key, double[] group) {
		int[] comparison = world.getServer().computeOnServer(server -> {
			ServerLevel space = server.getLevel(key);
			AsteroidField field = field(space);
			int compared = 0;
			int differences = 0;
			int solid = 0;
			String first = "";
			int y0 = (int) group[5];
			int y1 = (int) group[8];
			int height = y1 - y0 + 1;
			for (int chunkX = Math.floorDiv((int) group[4], 16); chunkX <= Math.floorDiv((int) group[7], 16); chunkX++) {
				for (int chunkZ = Math.floorDiv((int) group[6], 16); chunkZ <= Math.floorDiv((int) group[9], 16); chunkZ++) {
					LevelChunk chunk = space.getChunkSource().getChunkNow(chunkX, chunkZ);
					if (chunk == null) {
						continue;
					}
					compared++;
					int[] expected = new int[16 * 16 * height];
					int baseX = chunkX * 16;
					int baseZ = chunkZ * 16;
					field.fill(baseX, baseZ, baseX + 15, baseZ + 15, y0, y1, (x, y, z, material) ->
						expected[((x - baseX) * 16 + (z - baseZ)) * height + (y - y0)] = material);
					BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
					for (int lx = 0; lx < 16; lx++) {
						for (int lz = 0; lz < 16; lz++) {
							for (int y = y0; y <= y1; y++) {
								boolean air = chunk.getBlockState(pos.set(baseX + lx, y, baseZ + lz)).isAir();
								solid += air ? 0 : 1;
								if (air != (expected[(lx * 16 + lz) * height + (y - y0)] == AsteroidMaterial.EMPTY)) {
									differences++;
									if (first.isEmpty()) {
										first = pos.toShortString() + " " + chunk.getBlockState(pos);
									}
								}
							}
						}
					}
				}
			}
			SpaceCraft.LOGGER.info("[SpaceClientTest] groupe, monde contre champ : {} chunks comparés, {} blocs pleins, {} écarts{}", compared, solid,
				differences, first.isEmpty() ? "" : ", premier en " + first);
			return new int[] {compared, differences, solid};
		});
		if (comparison[0] == 0 || comparison[1] != 0 || comparison[2] == 0) {
			throw new AssertionError("Monde généré différent du champ : " + comparison[1] + " écarts sur " + comparison[0] + " chunks ("
				+ comparison[2] + " blocs pleins)");
		}
	}

	/** Demi-diagonale (blocs) d'une boîte x0, y0, z0, x1, y1, z1 (bornes incluses). */
	private static double halfDiagonal(int[] box) {
		return Math.sqrt(Math.pow(box[3] - box[0] + 1, 2) + Math.pow(box[4] - box[1] + 1, 2) + Math.pow(box[5] - box[2] + 1, 2)) / 2.0;
	}

	/** Boîte englobante de tous les astéroïdes gardés du groupe : x0, y0, z0, x1, y1, z1. */
	private static int[] bounds(AsteroidField.Group cluster) {
		int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		for (Asteroid member : cluster.members()) {
			box[0] = Math.min(box[0], member.minX());
			box[1] = Math.min(box[1], member.minY());
			box[2] = Math.min(box[2], member.minZ());
			box[3] = Math.max(box[3], member.maxX());
			box[4] = Math.max(box[4], member.maxY());
			box[5] = Math.max(box[5], member.maxZ());
		}
		return box;
	}

	private static AsteroidField field(ServerLevel space) {
		return ((AsteroidChunkGenerator) space.getChunkSource().getGenerator()).field(space.getChunkSource().randomState());
	}

	private static BlockPos topOf(ServerLevel space, int x, int z) {
		for (int y = AsteroidField.ARRIVAL_SCAN_TOP; y > AsteroidField.START_CENTER_Y - 30; y--) {
			BlockPos pos = new BlockPos(x, y, z);
			if (!space.getBlockState(pos).isAir()) {
				return pos;
			}
		}
		return null;
	}

	private static boolean isModOre(Block block) {
		for (OreType type : OreType.values()) {
			if (block == ModBlocks.ore(type) || block == ModBlocks.deepslateOre(type)) {
				return true;
			}
		}
		return false;
	}
}
