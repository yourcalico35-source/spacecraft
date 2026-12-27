package com.spacecraft.test.client;

import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.space.EarthDepthMask;
import com.spacecraft.client.render.space.EarthOcclusion;
import com.spacecraft.client.render.space.EarthTextures;
import com.spacecraft.client.render.space.GalaxySky;
import com.spacecraft.client.render.space.SpaceSkyRenderer;
import com.spacecraft.client.render.space.SpaceSkyState;
import com.spacecraft.client.render.space.SpaceSkyStats;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.earth.EarthFace;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapService;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Ciel de l'espace (P6C_DESIGN §H, §I, étapes 8, 9 et 13), dans un vrai monde solo au préréglage normal (la carte de la Terre
 * vient des vrais biomes) : carte calculée par le serveur et reçue par le client ; captures de la Terre depuis le départ,
 * à 300 blocs au-dessus du dessus, à 20 blocs de la face est, du Soleil, du HUD (marqueurs fixes et panneau de
 * navigation) et du repli {@code START_MAIN} ; compteurs de l'imposteur (faces tournées vers l'œil, carte affichée) ; décalage de
 * tranche depuis les vraies tranches +1 et −1 (même imposteur qu'au même Y global en tranche 0, à 1e-6, y compris sous les
 * blocs de la tranche 0) ; vaisseau caché par la Terre (étape 13) ; coût CPU du ciel.
 *
 * <p>Le spectateur est placé directement à chaque point de vue, dans la tranche voulue : les 15 tranches existent et la
 * verticale est infinie (étapes 2 et 4), il n'y a plus ni tranche imposée au rendu ni caméra du ciel déplacée.
 */
public class EarthSkyClientGameTest implements FabricClientGameTest {
	private static final ResourceKey<Level> SLICE0 = SpaceSliceLevels.key(0);
	/** Hauteur d'œil du départ (au-dessus de l'astéroïde de départ, à la verticale de (0, 0)). */
	private static final double START_EYE_Y = 1100.0;
	/** Hauteur des yeux du spectateur (debout). */
	private static final double EYE = 1.62;
	/**
	 * Coût CPU du ciel visé (ms par image, P6C_DESIGN §H), jugé sur la médiane : la moyenne suit les à-coups du pilote
	 * graphique quand d'autres jeux de tests tournent sur la machine (0,03 ms seul, jusqu'à 0,1 ms chargé).
	 */
	private static final double COST_BUDGET_MS = 0.1;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		double defaultFadeIn = context.computeOnClient(minecraft -> minecraft.options.chunkSectionFadeInTime().get());
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, true);
			minecraft.options.chunkSectionFadeInTime().set(0.0);
		});
		try {
			run(context);
		} finally {
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				minecraft.options.chunkSectionFadeInTime().set(defaultFadeIn);
				SpaceSkyRenderer.renderAtStartMain = false;
				GalaxySky.enabled = true;
			});
		}
	}

	private static void run(ClientGameTestContext context) {
		try (TestSingleplayerContext world = context.worldBuilder()
			.adjustSettings(creator -> creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(
				creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.NORMAL))))
			.create()) {
			TestServerContext server = world.getServer();
			context.waitFor(minecraft -> ClientEarth.hasMap(), 2400);
			String status = server.computeOnServer(minecraftServer -> String.valueOf(EarthMapService.status()));
			SpaceCraft.LOGGER.info("[EarthSkyTest] carte du serveur : {}", status);

			server.runCommand("spacecraft space @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SLICE0, 600);
			server.runCommand("gamemode spectator @a");
			context.waitTicks(20);
			// Le Soleil dessiné remplace le cube uni dès que sa texture est prête (dessinée sur un fil de fond à l'arrivée).
			context.waitFor(minecraft -> SpaceSkyStats.snapshot().sunShown(), 200);

			// Départ (au-dessus de l'astéroïde de départ, 0 1100 0) : vue en coin sur le dessus et les faces est et sud, à ~1,56 km.
			view(context, server, "terre_01_depart", SLICE0, 0.5, START_EYE_Y, 0.5, 135.0F, 29.0F);
			SpaceSkyStats.Snapshot start = stats(context);
			check(start.imposter() != null && start.earthFaces() == 3 && start.showsMap()
				&& start.imposter().isVisible(EarthFace.TOP) && start.imposter().isVisible(EarthFace.EAST) && start.imposter().isVisible(EarthFace.SOUTH),
				"départ : dessus, est et sud tournés vers l'œil, avec la carte : " + start);
			check(start.atmosphereFaces() > 0 && start.cloudFaces() == 3, "faces tournées vers l'œil de l'atmosphère et des nuages : " + start);
			context.runOnClient(minecraft -> {
				try {
					EarthTextures.dumpMap(minecraft.gameDirectory.toPath().resolve("screenshots").resolve("carte_atlas.png"));
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			});

			// Le HUD : marqueurs fixes « Terre · 1.56 km » et « Soleil », panneau « Tranche 0 · Y global 1 100 », arrivée.
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
			context.waitTicks(3);
			Shots.take(context, "gps_terre_soleil");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));

			// 300 blocs au-dessus du dessus, près du bord nord : la carte en bas, le bord, le halo et l'espace au-dessus.
			view(context, server, "terre_02_dessus_300", SLICE0, -2048.0, 812.0, -2600.0, 180.0F, 30.0F);
			SpaceSkyStats.Snapshot top = stats(context);
			check(top.imposter() != null && top.earthFaces() == 1 && top.imposter().isVisible(EarthFace.TOP),
				"au-dessus : seul le dessus tourné vers l'œil : " + top);

			// 20 blocs devant la face est, 30 blocs sous son arête du haut, regard vers l'ouest et le haut : la face, l'arête et
			// l'espace au-delà.
			view(context, server, "terre_03_face_est_20", SLICE0, -1024.0 + 20.0, 512.0 - 30.0, -2048.0, 90.0F, -40.0F);
			SpaceSkyStats.Snapshot east = stats(context);
			check(east.imposter() != null && east.earthFaces() == 1 && east.imposter().isVisible(EarthFace.EAST),
				"face est seule tournée vers l'œil : " + east);
			check(east.atmosphereFaces() == 0 && east.cloudFaces() == 0, "atmosphère et nuages effacés près de la surface : " + east);

			// Le Soleil : 50° au-dessus de l'horizon est.
			view(context, server, "soleil_01", SLICE0, 0.5, START_EYE_Y, 0.5, -90.0F, -50.0F);

			// /spacecraft earth goto : 48 blocs au-dessus du point de la face qui montre ce point de l'Overworld.
			server.runCommand("execute as @p run spacecraft earth goto 3160 -1840");
			context.waitTicks(10);
			Vec3 expected = server.computeOnServer(minecraftServer -> EarthMapping.toEarth(EarthMapService.layout(), 3160, -1840)
				.above(EarthLayout.spaceArrivalGap));
			Vec3 arrived = context.computeOnClient(minecraft -> minecraft.player.position());
			check(arrived.distanceTo(expected) < 0.01, "earth goto : " + arrived + " au lieu de " + expected);

			sliceOffset(context, server);
			// Les mesures de pixels qui suivent lisent l'arête de la Terre sur un ciel noir (premier rang éclairé de chaque colonne) :
			// la Voie lactée (2026-10-15) est retirée pendant ces vues (étoiles vanilla, comme avant). Son ordre de dessin derrière la
			// Terre est vérifié par MilkyWayClientGameTest.
			context.runOnClient(minecraft -> GalaxySky.enabled = false);
			hiddenBehindEarth(context, server);
			depthMaskHidesBlocksBehindTheEdge(context, server);
			context.runOnClient(minecraft -> GalaxySky.enabled = true);
			cost(context, server);
			fallback(context, server);
		}
	}

	/**
	 * Décalage de tranche, depuis les vraies tranches : vue depuis le bas de la tranche +1 (y local −1 950) et le haut de la
	 * tranche −1 (y local 1 950) ; l'imposteur doit être celui de la tranche 0 au même Y global (y 2 114 et −2 114, hors de ses
	 * blocs, au-dessus et au-dessous), à 1e-6.
	 */
	private static void sliceOffset(ClientGameTestContext context, TestServerContext server) {
		view(context, server, "tranche_04_terre_depuis_plus1", SpaceSliceLevels.key(1), -300.0, -1950.0, -400.0, 135.0F, 40.0F);
		EarthMapping.Imposter fromPlusOne = imposterIn(context, 1);
		teleport(context, server, SLICE0, -300.0, -1950.0 + SpaceSlices.PITCH, -400.0, 135.0F, 40.0F);
		EarthMapping.Imposter sameGlobalY = imposterIn(context, 0);
		checkSameImposter(fromPlusOne, sameGlobalY, "tranche +1");

		view(context, server, "tranche_05_terre_depuis_moins1", SpaceSliceLevels.key(-1), -300.0, 1950.0, -400.0, 135.0F, -40.0F);
		EarthMapping.Imposter fromMinusOne = imposterIn(context, -1);
		teleport(context, server, SLICE0, -300.0, 1950.0 - SpaceSlices.PITCH, -400.0, 135.0F, -40.0F);
		EarthMapping.Imposter belowGlobalY = imposterIn(context, 0);
		checkSameImposter(fromMinusOne, belowGlobalY, "tranche −1");
	}

	/** Imposteur de la dernière image, relevé dans la tranche attendue. */
	private static EarthMapping.@Nullable Imposter imposterIn(ClientGameTestContext context, int slice) {
		int drawn = context.computeOnClient(minecraft -> SpaceSkyState.slice());
		check(drawn == slice, "ciel relevé dans la tranche " + drawn + " au lieu de " + slice);
		return stats(context).imposter();
	}

	private static void checkSameImposter(EarthMapping.@Nullable Imposter slice, EarthMapping.@Nullable Imposter zero, String what) {
		check(slice != null && zero != null, what + " : imposteur absent");
		double scale = Math.max(1.0, Math.abs(zero.offsetX()) + Math.abs(zero.offsetY()) + Math.abs(zero.offsetZ()));
		boolean same = Math.abs(slice.offsetX() - zero.offsetX()) <= 1.0e-6 * scale && Math.abs(slice.offsetY() - zero.offsetY()) <= 1.0e-6 * scale
			&& Math.abs(slice.offsetZ() - zero.offsetZ()) <= 1.0e-6 * scale && Math.abs(slice.halfSize() - zero.halfSize()) <= 1.0e-6 * zero.halfSize()
			&& slice.visibleFaces() == zero.visibleFaces();
		SpaceCraft.LOGGER.info("[EarthSkyTest] {} : {} contre tranche 0 au même Y global : {}", what, slice, zero);
		check(same, what + " : imposteur différent de la tranche 0 au même Y global : " + slice + " / " + zero);
	}

	/**
	 * Vaisseau caché par la Terre (étape 13) : un cube de 3 blocs à 34 blocs au-dessus du dessus (hors de la marge de 32 blocs
	 * d'{@code EarthClearance}) et 10 en retrait de l'arête est. Vu de 60 blocs au-dessus de l'arête
	 * ({@code terre_07_vaisseau_visible}), il est dessiné devant le dessus de la Terre (maillage mis à jour à chaque image) ; vu de
	 * 4 blocs devant la face est, 30 blocs sous l'arête ({@code terre_08_vaisseau_cache}), la Terre est entre lui et la caméra :
	 * il n'est plus extrait ni dessiné, alors que la Terre, dessinée dans la passe du ciel, serait sous lui. Scène resserrée : les
	 * chunks d'une zone où l'on vient d'arriver ne sont envoyés que de proche en proche.
	 */
	private static void hiddenBehindEarth(ClientGameTestContext context, TestServerContext server) {
		double east = -1024.0;
		double top = 512.0;
		double z = -2048.0;
		Vec3 center = new Vec3(east - 11.5, top + 35.5, z + 0.5);
		Vec3 above = new Vec3(east + 4.0, top + 60.0, z);
		// Caméra en place d'abord : le vaisseau est ajouté dans des chunks chargés.
		teleportLookingAt(context, server, above, center);
		UUID id = server.computeOnServer(s -> {
			ServerLevel level = SpaceSliceLevels.level(s, 0);
			ShipBlockStorage storage = new ShipBlockStorage();
			for (int x = 0; x < 3; x++) {
				for (int y = 0; y < 3; y++) {
					for (int k = 0; k < 3; k++) {
						storage.setBlockState(new BlockPos(x, y, k), y == 1 && (x != 1 || k != 1) ? Blocks.CONCRETE.pick(DyeColor.ORANGE).defaultBlockState()
							: ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
					}
				}
			}
			ShipEntity ship = ShipEntity.create(level, storage, new BlockPos((int) east - 13, (int) top + 34, (int) z - 1));
			if (!level.addFreshEntity(ship)) {
				throw new IllegalStateException("vaisseau non ajouté");
			}
			return ship.getUUID();
		});
		for (int i = 0; i < 200 && !context.computeOnClient(minecraft -> mesh(minecraft, id) != null && !mesh(minecraft, id).sections().isEmpty()); i++) {
			context.waitTick();
		}
		String seen = context.computeOnClient(minecraft -> {
			com.spacecraft.client.render.ship.ShipMesh mesh = mesh(minecraft, id);
			return mesh == null ? "absent du niveau client (" + minecraft.player.position() + ")" : mesh.sections().size() + " sections";
		});
		String onServer = server.computeOnServer(s -> SpaceSliceLevels.level(s, 0).getEntity(id) instanceof ShipEntity ship ? ship.position().toString()
			: "absent");
		check(!seen.startsWith("absent") && !seen.startsWith("0 "), "vaisseau de l'étape 13 : client " + seen + ", serveur " + onServer);
		ShipMeshes.awaitSettled(context, 40);
		long drawnBefore = context.computeOnClient(minecraft -> mesh(minecraft, id).lastUpdateNanos());
		context.waitTicks(5);
		long drawnAfter = context.computeOnClient(minecraft -> mesh(minecraft, id).lastUpdateNanos());
		check(drawnAfter > drawnBefore, "vaisseau devant le dessus de la Terre non dessiné");
		Shots.take(context, "terre_07_vaisseau_visible");

		Vec3 below = new Vec3(east + 4.0, top - 30.0, z);
		check(EarthMapping.hides(EarthLayout.DEFAULT, 0, below.x, below.y + EYE, below.z, center.x, center.y, center.z),
			"mise en place : le vaisseau doit être derrière l'arête vue du pied de la face est");
		teleportLookingAt(context, server, below, center);
		long hiddenBefore = context.computeOnClient(minecraft -> EarthOcclusion.hidden);
		long lastDrawn = context.computeOnClient(minecraft -> mesh(minecraft, id).lastUpdateNanos());
		context.waitTicks(10);
		long lastDrawnAfter = context.computeOnClient(minecraft -> mesh(minecraft, id).lastUpdateNanos());
		long hiddenAfter = context.computeOnClient(minecraft -> EarthOcclusion.hidden);
		long tests = context.computeOnClient(minecraft -> EarthOcclusion.tests);
		SpaceCraft.LOGGER.info("[EarthSkyTest] vaisseau derrière la Terre : caché {} fois en 10 ticks ({} tests depuis le lancement), maillage {}",
			hiddenAfter - hiddenBefore, tests, lastDrawnAfter == lastDrawn ? "plus extrait" : "encore extrait");
		check(hiddenAfter > hiddenBefore && lastDrawnAfter == lastDrawn, "vaisseau derrière la Terre encore dessiné");
		Shots.take(context, "terre_08_vaisseau_cache");

		// À moitié derrière l'arête (masque de profondeur, 2026-10-15) : vu du pied de la face est, le rayon vers son centre rase
		// l'arête. EarthOcclusion ne le cache pas (des coins sont visibles) ; le masque n'en cache que la partie derrière la Terre.
		Vec3 half = grazing(east, top, z, center, 4.0);
		teleportLookingAt(context, server, half, center);
		long halfBefore = context.computeOnClient(minecraft -> mesh(minecraft, id).lastUpdateNanos());
		context.waitTicks(5);
		long halfAfter = context.computeOnClient(minecraft -> mesh(minecraft, id).lastUpdateNanos());
		check(halfAfter > halfBefore, "vaisseau à moitié derrière l'arête caché en entier par EarthOcclusion");
		Path withShip = Shots.take(context, "terre_09_vaisseau_a_moitie");
		server.runOnServer(s -> {
			if (SpaceSliceLevels.level(s, 0).getEntity(id) instanceof ShipEntity ship) {
				ship.discard();
			}
		});
		context.waitTicks(10);
		teleportLookingAt(context, server, half, center);
		Path withoutShip = Shots.take(context, "terre_09b_sans_vaisseau");
		EdgeDiff ship = edgeDiff(withShip, withoutShip);
		SpaceCraft.LOGGER.info("[EarthSkyTest] vaisseau à moitié derrière l'arête : {}", ship);
		check(ship.above() > 30 && ship.below() == 0, "vaisseau à moitié derrière l'arête : " + ship);
	}

	/**
	 * Pieds d'une caméra devant la face est, à {@code ahead} blocs, dont le rayon des yeux vers {@code target} (au-dessus du
	 * dessus, en retrait de l'arête) rase l'arête est du dessus : la moitié basse de ce qui est visé est derrière la Terre.
	 */
	private static Vec3 grazing(double east, double top, double z, Vec3 target, double ahead) {
		double inward = east - target.x;
		double up = target.y - top;
		double eyeBelow = up * ahead / inward;
		return new Vec3(east + ahead, top - eyeBelow - EYE, z);
	}

	/**
	 * Masque de profondeur de la Terre (P6C_DESIGN, « Masque de profondeur de la Terre ») : un « astéroïde » posé, cube de 7 blocs
	 * de concrete magenta à 20 blocs en retrait de l'arête est et 30 au-dessus du dessus. Trois vues, chacune comparée à la même vue
	 * sans les blocs (différence de pixels) : du pied de la face est, 30 blocs sous l'arête ({@code terre_10_masque_cache}), il est
	 * caché en entier (au plus 8 pixels changés) ; le rayon vers son centre rasant l'arête ({@code terre_11_masque_arete}), seule sa
	 * moitié haute est dessinée, et aucun pixel ne change sous l'arête (au pixel près) ; de 60 blocs au-dessus du dessus
	 * ({@code terre_12_masque_devant}), il est dessiné en entier devant la Terre. Le masque est bien dessiné à chaque vue.
	 */
	private static void depthMaskHidesBlocksBehindTheEdge(ClientGameTestContext context, TestServerContext server) {
		double east = -1024.0;
		double top = 512.0;
		double z = -2048.0 + 60.0;
		BlockPos min = new BlockPos((int) east - 24, (int) top + 27, (int) z - 3);
		BlockPos max = min.offset(6, 6, 6);
		Vec3 center = new Vec3((min.getX() + max.getX() + 1) / 2.0, (min.getY() + max.getY() + 1) / 2.0, (min.getZ() + max.getZ() + 1) / 2.0);
		Vec3[] feet = {new Vec3(east + 4.0, top - 30.0, z + 0.5), grazing(east, top, z + 0.5, center, 6.0), new Vec3(east + 4.0, top + 60.0, z + 0.5)};
		String[] names = {"terre_10_masque_cache", "terre_11_masque_arete", "terre_12_masque_devant"};
		check(EarthMapping.hidesBox(EarthLayout.DEFAULT, 0, feet[0].x, feet[0].y + EYE, feet[0].z, min.getX(), min.getY(), min.getZ(), max.getX() + 1,
			max.getY() + 1, max.getZ() + 1), "mise en place : le cube doit être caché en entier vu de la première caméra");
		teleportLookingAt(context, server, feet[0], center);
		String fill = String.format(Locale.ROOT, "execute in spacecraft:space run fill %d %d %d %d %d %d ", min.getX(), min.getY(), min.getZ(), max.getX(),
			max.getY(), max.getZ());
		server.runCommand(fill + "minecraft:magenta_concrete");
		awaitBlock(context, min, true);
		Path[] with = new Path[feet.length];
		context.runOnClient(minecraft -> SpaceSkyRenderer.probeGlState = true);
		for (int i = 0; i < feet.length; i++) {
			teleportLookingAt(context, server, feet[i], center);
			boolean drawn = context.computeOnClient(minecraft -> EarthDepthMask.lastFrame);
			check(drawn, "masque de profondeur non dessiné à la vue " + names[i]);
			// Retour de jeu (2026-10-15) : le masque laissait l'écriture de couleur OpenGL coupée après le ciel ; Distant Horizons,
			// en OpenGL direct, n'effaçait plus son tampon (écran gris bruité). L'état doit être rendu entier.
			int colorMask = context.computeOnClient(minecraft -> SpaceSkyRenderer.colorMaskAfterSky);
			check(colorMask == ColorTargetState.WRITE_ALL, "masque de couleur OpenGL après le ciel : " + colorMask + " au lieu de 15");
			with[i] = Shots.take(context, names[i]);
		}
		context.runOnClient(minecraft -> SpaceSkyRenderer.probeGlState = false);
		server.runCommand(fill + "minecraft:air");
		awaitBlock(context, min, false);
		EdgeDiff[] diffs = new EdgeDiff[feet.length];
		for (int i = 0; i < feet.length; i++) {
			teleportLookingAt(context, server, feet[i], center);
			diffs[i] = edgeDiff(with[i], Shots.take(context, names[i] + "_sans"));
			SpaceCraft.LOGGER.info("[EarthSkyTest] masque, {} : {}", names[i], diffs[i]);
		}
		check(diffs[0].changed() <= 8, "cube derrière la Terre dessiné : " + diffs[0]);
		check(diffs[1].above() > 50 && diffs[1].below() == 0, "cube à cheval sur l'arête : " + diffs[1]);
		check(diffs[2].changed() > 300, "cube devant la Terre non dessiné : " + diffs[2]);
		long frames = context.computeOnClient(minecraft -> EarthDepthMask.frames);
		SpaceCraft.LOGGER.info("[EarthSkyTest] masque de profondeur dessiné sur {} images depuis le lancement, dernier décalage {}", frames,
			context.computeOnClient(minecraft -> String.valueOf(EarthDepthMask.lastOffset)));
	}

	/** Attend que le client voie (ou ne voie plus) le bloc en {@code pos} et que toutes les sections visibles soient compilées. */
	private static void awaitBlock(ClientGameTestContext context, BlockPos pos, boolean present) {
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.getBlockState(pos).isAir() != present, 200);
		context.waitTicks(5);
		context.waitFor(minecraft -> minecraft.levelRenderer.hasRenderedAllSections(), 400);
		context.waitTicks(5);
	}

	/**
	 * Différence entre deux captures de la même vue, avec et sans un objet : pixels changés (écart de plus de 24 sur une
	 * composante), dont ceux au-dessus de l'arête de la Terre et ceux franchement dessous (au moins deux pixels sous elle).
	 * L'arête est lue dans la capture sans l'objet, colonne par colonne : premier rang à partir duquel cinq rangs de suite sont
	 * éclairés (la face de la Terre ; le ciel est noir, les étoiles isolées).
	 */
	record EdgeDiff(int changed, int above, int below, int edgeColumns) {
	}

	static EdgeDiff edgeDiff(Path with, Path without) {
		try {
			BufferedImage a = ImageIO.read(with.toFile());
			BufferedImage b = ImageIO.read(without.toFile());
			int width = Math.min(a.getWidth(), b.getWidth());
			int height = Math.min(a.getHeight(), b.getHeight());
			int changed = 0;
			int above = 0;
			int below = 0;
			int edgeColumns = 0;
			for (int x = 0; x < width; x++) {
				int edge = height;
				for (int y = 0; y + 4 < height; y++) {
					boolean lit = true;
					for (int k = 0; k < 5 && lit; k++) {
						lit = luminance(b.getRGB(x, y + k)) > 16;
					}
					if (lit) {
						edge = y;
						break;
					}
				}
				edgeColumns += edge < height ? 1 : 0;
				for (int y = 0; y < height; y++) {
					if (differs(a.getRGB(x, y), b.getRGB(x, y))) {
						changed++;
						if (y < edge) {
							above++;
						} else if (y >= edge + 2) {
							below++;
						}
					}
				}
			}
			return new EdgeDiff(changed, above, below, edgeColumns);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static int luminance(int rgb) {
		return (((rgb >> 16) & 0xFF) * 3 + ((rgb >> 8) & 0xFF) * 6 + (rgb & 0xFF)) / 10;
	}

	private static boolean differs(int first, int second) {
		return Math.abs(((first >> 16) & 0xFF) - ((second >> 16) & 0xFF)) > 24 || Math.abs(((first >> 8) & 0xFF) - ((second >> 8) & 0xFF)) > 24
			|| Math.abs((first & 0xFF) - (second & 0xFF)) > 24;
	}

	private static com.spacecraft.client.render.ship.@Nullable ShipMesh mesh(Minecraft minecraft, UUID id) {
		if (minecraft.level == null) {
			return null;
		}
		for (ShipEntity ship : ShipManager.get(minecraft.level).ships()) {
			if (ship.getUUID().equals(id) && ship.getClientExtension() instanceof ClientShipState state) {
				return state.mesh();
			}
		}
		return null;
	}

	/** Coût CPU du ciel sur 120 images, Terre et Soleil à l'écran. */
	private static void cost(ClientGameTestContext context, TestServerContext server) {
		teleport(context, server, SLICE0, 0.5, START_EYE_Y, 0.5, 135.0F, 29.0F);
		context.runOnClient(minecraft -> SpaceSkyStats.reset());
		context.waitTicks(120);
		SpaceSkyStats.Snapshot snapshot = stats(context);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[EarthSkyTest] coût du ciel : médiane %.4f ms, moyenne %.4f ms, 95e centile %.4f ms,"
			+ " au plus %.4f ms, sur %d images ; atlas de la carte peint en %.1f ms (fil de fond), envoyé au GPU en %.1f ms ; Soleil dessiné en"
			+ " %.1f ms (fil de fond), envoyé en %.1f ms",
			snapshot.medianMillis(), snapshot.averageMillis(), snapshot.p95Millis(), snapshot.maxMillis(), snapshot.frames(), snapshot.mapBuildMillis(),
			snapshot.mapUploadMillis(), snapshot.sunBuildMillis(), snapshot.sunUploadMillis()));
		check(snapshot.frames() >= 60, "images dessinées : " + snapshot.frames());
		check(snapshot.medianMillis() < COST_BUDGET_MS, String.format(Locale.ROOT, "ciel trop coûteux : %.4f ms par image (médiane)",
			snapshot.medianMillis()));
	}

	/** Repli : dessin au début de la passe principale ({@code START_MAIN}). */
	private static void fallback(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> SpaceSkyRenderer.renderAtStartMain = true);
		context.runOnClient(minecraft -> SpaceSkyStats.reset());
		view(context, server, "terre_06_repli_start_main", SLICE0, 0.5, START_EYE_Y, 0.5, 135.0F, 29.0F);
		SpaceSkyStats.Snapshot snapshot = stats(context);
		context.runOnClient(minecraft -> SpaceSkyRenderer.renderAtStartMain = false);
		check(snapshot.frames() > 0 && snapshot.earthFaces() == 3, "repli START_MAIN : " + snapshot);
	}

	/** Capture depuis un œil en (x, y, z) dans la tranche {@code level}. */
	private static void view(ClientGameTestContext context, TestServerContext server, String name, ResourceKey<Level> level, double x, double eyeY,
		double z, float yaw, float pitch) {
		teleport(context, server, level, x, eyeY, z, yaw, pitch);
		Shots.take(context, name);
	}

	/** Spectateur placé les pieds en {@code feet}, le regard vers {@code target} (tranche 0). */
	private static void teleportLookingAt(ClientGameTestContext context, TestServerContext server, Vec3 feet, Vec3 target) {
		Vec3 d = target.subtract(feet.add(0.0, EYE, 0.0));
		float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
		float pitch = (float) Math.toDegrees(-Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
		teleport(context, server, SLICE0, feet.x, feet.y + EYE, feet.z, yaw, pitch);
	}

	/** Spectateur placé dans la tranche {@code level} pour que ses yeux soient en (x, y, z). */
	private static void teleport(ClientGameTestContext context, TestServerContext server, ResourceKey<Level> level, double x, double eyeY, double z,
		float yaw, float pitch) {
		server.runCommand(String.format(Locale.ROOT, "execute in %s run tp @a %.3f %.3f %.3f %.1f %.1f", level.identifier(), x, eyeY - EYE, z, yaw,
			pitch));
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == level && minecraft.gui.screen() == null, 600);
		// Tant que les chunks d'arrivée manquent, le client prend le biome des plaines (ciel bleu de l'overworld, en fondu) :
		// on attend qu'ils soient là et que la sonde d'attributs soit revenue au ciel noir.
		context.waitTicks(40);
	}

	private static SpaceSkyStats.Snapshot stats(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> SpaceSkyStats.snapshot());
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
