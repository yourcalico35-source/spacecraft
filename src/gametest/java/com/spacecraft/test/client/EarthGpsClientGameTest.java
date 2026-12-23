package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.gps.ClientGps;
import com.spacecraft.client.gps.ClientPersonalGps;
import com.spacecraft.client.hud.GpsHudElement;
import com.spacecraft.client.hud.HudLabelSlots;
import com.spacecraft.client.hud.HudPalette;
import com.spacecraft.client.hud.ModHud;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.gps.personal.EarthGps;
import com.spacecraft.gps.personal.GpsCoordinates;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import com.spacecraft.gps.personal.PersonalGpsService;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.network.payload.GpsPointCreatePayload;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapService;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Points GPS personnels de l'Overworld vus sur la Terre depuis l'espace (docs/SOCIAL_DESIGN.md §13), dans un vrai monde solo,
 * captures dans build/run/clientGameTest/screenshots :
 * <ul>
 *   <li>points créés dans l'Overworld par le chemin du réseau : « Base » sur le dessus, « Est » sur la face est, « Loin » hors de
 *       la carte, « Masqué » (pas au HUD), et un point du Nether ; disposition de la Terre du client égale à celle du serveur ;</li>
 *   <li>tranche 0, 48 blocs au-dessus de Base ({@code /spacecraft earth goto}) : seuls Base et Est sont projetés, Base sous les
 *       pieds, au point d'arrivée que donne la formule du panneau Navigation ; aucun marqueur personnel du serveur (pas de double
 *       compte) ; Est grisé ({@code gps_terre_01_dessus}) ;</li>
 *   <li>regard vers le haut : collés au bord ({@code gps_terre_02_bord}) ; sous le dessous : tous grisés
 *       ({@code gps_terre_03_grise}) ;</li>
 *   <li>tranches +1, −1 et +7 : y − 4 064·n, cohérent avec le marqueur de la Terre ({@code gps_terre_04_tranche_plus1}) ;</li>
 *   <li>N, puis F7 : plus rien ; retour ;</li>
 *   <li>plafond : 42 points de la Terre et 5 points personnels proches donnent les 32 plus proches, toutes sortes confondues
 *       ({@code gps_terre_05_plafond}) ; coût d'une projection et d'un plafond par image mesuré.</li>
 * </ul>
 * N et F7 sont rendus à leur état normal et les points créés supprimés à la fin, même en cas d'échec.
 */
public class EarthGpsClientGameTest implements FabricClientGameTest {
	private static final ResourceKey<Level> SLICE0 = SpaceSliceLevels.key(0);
	/** Hauteur des yeux du spectateur (debout). */
	private static final double EYE = 1.62;
	private static final double EPS = 1.0e-6;
	/**
	 * Coût d'une projection des points et d'un plafond, puis du placement de 70 libellés (µs par image, moyenne) : garde-fous
	 * larges contre une régression grossière, machine chargée. Mesuré pour la projection et le plafond : 14 à 16 µs avec deux tris,
	 * 7 µs avec le seul tri du plafond ; pour 70 libellés tous recoupés : 3 µs.
	 */
	private static final double COST_BUDGET_MICROS = 200.0;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			ModHud.setHidden(false);
		});
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			try {
				run(context, server);
			} finally {
				restore(context, server);
			}
		} finally {
			context.runOnClient(minecraft -> {
				ModHud.setHidden(false);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	private static void run(ClientGameTestContext context, TestServerContext server) {
		// --- 1. Points posés dans l'Overworld --------------------------------------------------------------------------------
		EarthLayout layout = server.computeOnServer(s -> EarthMapService.layout());
		context.waitFor(minecraft -> ClientEarth.layout().equals(layout), 200);
		double ax = layout.anchorX();
		double az = layout.anchorZ();
		create(server, List.of(
			draft("Base", 0xFF5555, true, ax + 100.0, az - 200.0),
			draft("Est", 0x55FF55, true, ax + 12_000.0, az),
			draft("Loin", 0x5555FF, true, ax + 30_000.0, az),
			draft("Masqué", 0xFFFF55, false, ax, az + 100.0)));
		server.runOnServer(s -> {
			ServerPlayer player = player(s);
			PersonalGps nether = new PersonalGps(UUID.randomUUID(), "Nether", "", Level.NETHER, new Vec3(ax + 10.0, 64.0, az + 10.0), 0xFF55FF, true, 0L,
				Optional.empty(), Optional.empty());
			check(PersonalGpsData.get(s).add(player.getUUID(), nether), "point du Nether ajouté");
			PersonalGpsService.send(player);
		});
		context.waitFor(minecraft -> ClientPersonalGps.state().points().size() == 5, 200);
		PersonalGps base = point(context, "Base");
		check(EarthGps.surface(layout, base.position().x, base.position().z) != null, "Base dans la carte");

		// --- 2. Tranche 0, au-dessus de Base -----------------------------------------------------------------------------------
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SLICE0, 600);
		server.runCommand("gamemode spectator @a");
		context.waitTicks(20);
		check(server.computeOnServer(s -> EarthMapService.layout()).equals(layout), "disposition de la Terre changée pendant le test");
		server.runCommand("execute as @p run spacecraft earth goto " + base.position().x + " " + base.position().z);
		Vec3 above = EarthMapping.toEarth(layout, base.position().x, base.position().z).above(EarthLayout.spaceArrivalGap);
		context.waitFor(minecraft -> minecraft.player.position().distanceTo(above) < 0.01, 200);
		context.waitTicks(40);
		Vec3 feet = context.computeOnClient(minecraft -> minecraft.player.position());
		List<EarthGps.EarthPoint> seen = sorted(earthPoints(context));
		check(names(seen).equals(List.of("Base", "Est")), "points de la Terre : " + names(seen));
		EarthGps.EarthPoint onTop = find(seen, "Base");
		check(onTop.position().distanceTo(feet.subtract(0.0, EarthLayout.spaceArrivalGap, 0.0)) < EPS,
			"Base sous les pieds, 48 blocs plus bas : " + onTop.position() + ", pieds " + feet);
		EarthMapping.OverworldPoint arrival = EarthMapping.toOverworld(layout, EarthMapping.entryPoint(layout,
			new Vec3(feet.x, SpaceSlices.toGlobalY(0, feet.y), feet.z)));
		check(Math.abs(arrival.x() - base.position().x) < EPS && Math.abs(arrival.z() - base.position().z) < EPS,
			"arrivée du panneau Navigation (" + arrival.x() + ", " + arrival.z() + ") au lieu de Base " + base.position());
		boolean serverPersonal = context.computeOnClient(minecraft -> ClientGps.markers().stream()
			.anyMatch(marker -> marker.kind() == GpsMarkersPayload.MarkerKind.PERSONAL));
		check(!serverPersonal, "le serveur envoie un point personnel de l'Overworld dans l'espace");
		int[] drawn = counters(context);
		check(drawn[0] == 2 && drawn[1] == 1, "au-dessus du dessus : 2 points dessinés dont Est grisé, relevé " + drawn[0] + " / " + drawn[1]);
		// Le marqueur fixe « Terre » est presque à l'aplomb de Base : son libellé, posé après, se décale ; aucun libellé n'en recoupe
		// un autre (Base, Est, Terre, Soleil).
		int[][] labels = context.computeOnClient(minecraft -> GpsHudElement.lastLabels());
		int shifted = context.computeOnClient(minecraft -> GpsHudElement.labelsShifted());
		SpaceCraft.LOGGER.info("[EarthGpsTest] au-dessus de Base : {} libellés, {} décalés, {}", labels.length, shifted, rects(labels));
		check(labels.length == 4, "libellés posés : " + rects(labels));
		check(shifted >= 1, "le libellé de la Terre, sur celui de Base, n'a pas été décalé : " + rects(labels));
		check(overlaps(labels) == 0, "libellés qui se recoupent : " + rects(labels));
		// Un point caché se distingue d'un point visible même gris : couleur grisée et à demi transparente.
		int grey = HudPalette.LABEL & 0xFFFFFF;
		check(GpsHudElement.hiddenColor(grey) >>> 24 < 0xFF && GpsHudElement.hiddenColor(grey) != (0xFF000000 | grey),
			"point gris caché indiscernable : " + Integer.toHexString(GpsHudElement.hiddenColor(grey)));
		Shots.take(context, "gps_terre_01_dessus");

		// --- 3. Hors champ : regard vers le haut -------------------------------------------------------------------------------
		teleport(context, server, SLICE0, feet.x, feet.y, feet.z, 0.0F, -90.0F);
		drawn = counters(context);
		check(drawn[0] == 2 && drawn[3] == 2, "points collés au bord : " + drawn[3] + " sur " + drawn[0] + " dessinés");
		Shots.take(context, "gps_terre_02_bord");

		// --- 4. Caché : sous le dessous, regard vers le haut -------------------------------------------------------------------
		teleport(context, server, SLICE0, onTop.global().x, layout.minY() - 300.0 - EYE, onTop.global().z, 0.0F, -90.0F);
		drawn = counters(context);
		check(drawn[0] == 2 && drawn[1] == 2, "sous le dessous : Base et Est grisés, relevé " + drawn[0] + " / " + drawn[1]);
		Shots.take(context, "gps_terre_03_grise");

		// --- 5. Autres tranches ------------------------------------------------------------------------------------------------
		sliceView(context, server, layout, 1, onTop.global().x, -1950.0, onTop.global().z, 90.0F, "gps_terre_04_tranche_plus1");
		sliceView(context, server, layout, -1, onTop.global().x, 1950.0, onTop.global().z, -90.0F, null);
		sliceView(context, server, layout, 7, onTop.global().x, 0.0, onTop.global().z, 90.0F, null);

		// --- 6. N ----------------------------------------------------------------------------------------------------------
		teleport(context, server, SLICE0, feet.x, feet.y, feet.z, 0.0F, 90.0F);
		context.getInput().pressKey(ModKeyMappings.GPS_TOGGLE);
		context.waitTicks(3);
		check(!context.computeOnClient(minecraft -> ClientGps.visible()), "N n'a pas masqué les marqueurs");
		check(earthPoints(context).isEmpty() && counters(context)[0] == 0, "points de la Terre encore là après N");
		context.getInput().pressKey(ModKeyMappings.GPS_TOGGLE);
		context.waitTicks(3);
		check(earthPoints(context).size() == 2 && counters(context)[0] == 2, "points de la Terre absents après N rappuyée");

		// --- 7. F7 ---------------------------------------------------------------------------------------------------------
		context.getInput().pressKey(ModKeyMappings.HUD_TOGGLE);
		context.waitTicks(2);
		check(context.computeOnClient(minecraft -> ModHud.hidden()), "F7 n'a pas masqué les interfaces du mod");
		context.runOnClient(minecraft -> GpsHudElement.earthDrawn = -1);
		context.waitTicks(5);
		check(counters(context)[0] == -1, "élément des marqueurs appelé interfaces masquées");
		context.getInput().pressKey(ModKeyMappings.HUD_TOGGLE);
		context.waitTicks(3);
		check(!context.computeOnClient(minecraft -> ModHud.hidden()) && counters(context)[0] == 2, "points de la Terre absents après F7 rappuyée");

		// --- 8. Plafond commun ---------------------------------------------------------------------------------------------
		cap(context, server, layout, base, feet);
	}

	/**
	 * 40 points de l'Overworld de plus sur le dessus, de plus en plus loin de Base, et 5 points personnels à 20 blocs des pieds :
	 * le HUD en garde 32, les 5 proches et les 27 points de la Terre les plus proches ; les éliminés sont les plus lointains.
	 */
	private static void cap(ClientGameTestContext context, TestServerContext server, EarthLayout layout, PersonalGps base, Vec3 feet) {
		server.runOnServer(s -> {
			ServerPlayer player = player(s);
			PersonalGpsData data = PersonalGpsData.get(s);
			for (int i = 1; i <= 40; i++) {
				PersonalGps far = new PersonalGps(UUID.randomUUID(), "Rang " + i, "", Level.OVERWORLD,
					new Vec3(base.position().x + 200.0 * i, 64.0, base.position().z), 0x55FFFF, true, 0L, Optional.empty(), Optional.empty());
				check(data.add(player.getUUID(), far), "point " + i + " ajouté");
			}
			PersonalGpsService.send(player);
		});
		double y = SpaceSlices.toGlobalY(0, feet.y);
		create(server, List.of(
			draft("Près 1", 0xFFAA00, true, feet.x + 20.0, y, feet.z),
			draft("Près 2", 0xFFAA00, true, feet.x - 20.0, y, feet.z),
			draft("Près 3", 0xFFAA00, true, feet.x, y, feet.z + 20.0),
			draft("Près 4", 0xFFAA00, true, feet.x, y, feet.z - 20.0),
			draft("Près 5", 0xFFAA00, true, feet.x, y + 20.0, feet.z)));
		context.waitFor(minecraft -> ClientPersonalGps.state().points().size() == 50, 200);
		context.waitFor(minecraft -> ClientGps.markers().stream().filter(marker -> marker.kind() == GpsMarkersPayload.MarkerKind.PERSONAL).count() == 5,
			200);
		context.waitTicks(5);
		List<EarthGps.EarthPoint> earth = sorted(earthPoints(context));
		check(earth.size() == 42, "points de la Terre : " + earth.size());
		EarthGps.Capped capped = context.computeOnClient(minecraft -> EarthGps.cap(personal(), ClientGps.earthPoints(minecraft.level,
			GpsHudElement.distanceOrigin(minecraft)), GpsHudElement.distanceOrigin(minecraft), PersonalGpsService.MAX_HUD));
		check(capped.personal().size() == 5 && capped.earth().size() == 27, "plafond : " + capped.personal().size() + " personnels, " + capped.earth().size()
			+ " de la Terre");
		check(names(capped.earth()).equals(names(earth.subList(0, 27))), "points de la Terre gardés : les plus proches");
		check(earth.getLast().point().name().equals("Est"), "le plus lointain est Est : " + earth.getLast().point().name());
		check(capped.earth().stream().noneMatch(point -> point.point().name().equals("Est") || point.point().name().equals("Rang 40")),
			"les plus lointains éliminés");
		int[] drawn = counters(context);
		check(drawn[0] == 27 && drawn[2] == 5, "dessinés : " + drawn[0] + " de la Terre, " + drawn[2] + " personnels");
		check(drawn[0] + drawn[2] == PersonalGpsService.MAX_HUD, "32 points personnels au HUD");
		int[][] crowded = context.computeOnClient(minecraft -> GpsHudElement.lastLabels());
		SpaceCraft.LOGGER.info("[EarthGpsTest] plafond : {} libellés, {} décalés, {} paires encore recoupées (au plus {} décalages)", crowded.length,
			context.computeOnClient(minecraft -> GpsHudElement.labelsShifted()), overlaps(crowded), HudLabelSlots.MAX_SHIFTS);
		Shots.take(context, "gps_terre_05_plafond");

		// Coût par image de la projection et du plafond, 42 points de la Terre et 5 du serveur (le carnet en compte 50).
		double micros = context.computeOnClient(minecraft -> {
			Vec3 origin = GpsHudElement.distanceOrigin(minecraft);
			List<GpsMarkersPayload.Marker> personal = personal();
			int kept = 0;
			for (int i = 0; i < 500; i++) {
				kept += EarthGps.cap(personal, ClientGps.earthPoints(minecraft.level, origin), origin, PersonalGpsService.MAX_HUD).earth().size();
			}
			int runs = 2000;
			long start = System.nanoTime();
			for (int i = 0; i < runs; i++) {
				kept += EarthGps.cap(personal, ClientGps.earthPoints(minecraft.level, origin), origin, PersonalGpsService.MAX_HUD).earth().size();
			}
			double result = (System.nanoTime() - start) / 1000.0 / runs;
			return kept > 0 ? result : Double.NaN;
		});
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[EarthGpsTest] projection et plafond : %.2f µs par image (42 points de la Terre, 5 du serveur)",
			micros));
		check(micros < COST_BUDGET_MICROS, String.format(Locale.ROOT, "projection et plafond trop coûteux : %.2f µs par image", micros));

		// Placement des libellés au pire : 70 libellés au même point (tous recoupés, chacun essaie tous ses décalages).
		double placing = context.computeOnClient(minecraft -> {
			HudLabelSlots slots = new HudLabelSlots();
			int placed = 0;
			for (int round = 0; round < 500; round++) {
				placed += crowd(slots);
			}
			int runs = 2000;
			long start = System.nanoTime();
			for (int round = 0; round < runs; round++) {
				placed += crowd(slots);
			}
			double result = (System.nanoTime() - start) / 1000.0 / runs;
			return placed > 0 ? result : Double.NaN;
		});
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[EarthGpsTest] placement de 70 libellés recoupés : %.2f µs par image", placing));
		check(placing < COST_BUDGET_MICROS, String.format(Locale.ROOT, "placement des libellés trop coûteux : %.2f µs par image", placing));
	}

	/** 70 libellés posés au même point : chacun essaie tous ses décalages (pire cas du placement). */
	private static int crowd(HudLabelSlots slots) {
		slots.reset();
		for (int k = 0; k < 70; k++) {
			slots.place(100, 100, 180, 110, GpsHudElement.LABEL_STEP);
		}
		return slots.count();
	}

	/**
	 * Vue depuis la tranche {@code slice} : la position de Base est son point global moins 4 064·n en y, x et z inchangés, et son
	 * écart en y au marqueur fixe de la Terre est celui du repère global (même décalage, sans chemin le plus court).
	 */
	private static void sliceView(ClientGameTestContext context, TestServerContext server, EarthLayout layout, int slice, double x, double feetY, double z,
		float pitch, String shot) {
		teleport(context, server, SpaceSliceLevels.key(slice), x, feetY, z, 0.0F, pitch);
		EarthGps.EarthPoint base = find(earthPoints(context), "Base");
		Vec3 global = base.global();
		check(Math.abs(base.position().y - (global.y - SpaceSlices.PITCH * slice)) < EPS && base.position().x == global.x && base.position().z == global.z,
			"tranche " + slice + " : " + base.position() + " pour le point global " + global);
		Vec3 earthMarker = context.computeOnClient(minecraft -> ClientGps.spaceMarkers(minecraft.level, GpsHudElement.distanceOrigin(minecraft)).stream()
			.filter(marker -> marker.kind() == ClientGps.SpaceMarkerKind.EARTH).findFirst().map(ClientGps.SpaceMarker::position).orElse(null));
		check(earthMarker != null && Math.abs((base.position().y - earthMarker.y) - (global.y - layout.centerY())) < EPS,
			"tranche " + slice + " : écart au marqueur de la Terre " + earthMarker);
		check(counters(context)[0] == 2, "tranche " + slice + " : points de la Terre non dessinés");
		SpaceCraft.LOGGER.info("[EarthGpsTest] tranche {} : Base en {}, marqueur de la Terre en {}", slice, base.position(), earthMarker);
		if (shot != null) {
			Shots.take(context, shot);
		}
	}

	// --- Outils ---------------------------------------------------------------------------------------------------------

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static GpsPointCreatePayload.Draft draft(String name, int color, boolean shown, double x, double z) {
		return draft(name, color, shown, x, 64.0, z);
	}

	private static GpsPointCreatePayload.Draft draft(String name, int color, boolean shown, double x, double y, double z) {
		return new GpsPointCreatePayload.Draft(name, "", color, shown, GpsPointCreatePayload.Mode.COORDS, x, y, z);
	}

	/** Création par le chemin du réseau ({@link PersonalGpsService#create}), débits remis à zéro avant (16 points au plus). */
	private static void create(TestServerContext server, List<GpsPointCreatePayload.Draft> drafts) {
		check(drafts.size() <= GpsCoordinates.MAX_PASTE, "16 points au plus par paquet");
		server.runOnServer(s -> {
			ServerPlayer player = player(s);
			PersonalGpsService.resetLimits(player.getUUID());
			int before = PersonalGpsData.get(s).of(player.getUUID()).size();
			PersonalGpsService.create(player, new GpsPointCreatePayload(List.copyOf(drafts)));
			int after = PersonalGpsData.get(s).of(player.getUUID()).size();
			check(after - before == drafts.size(), "points créés : " + (after - before) + " sur " + drafts.size());
		});
	}

	private static PersonalGps point(ClientGameTestContext context, String name) {
		PersonalGps point = context.computeOnClient(minecraft -> ClientPersonalGps.state().points().stream().filter(p -> p.name().equals(name)).findFirst()
			.orElse(null));
		check(point != null, "point " + name + " absent de l'instantané");
		return point;
	}

	private static List<EarthGps.EarthPoint> earthPoints(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> ClientGps.earthPoints(minecraft.level, GpsHudElement.distanceOrigin(minecraft)));
	}

	private static List<GpsMarkersPayload.Marker> personal() {
		return ClientGps.markers().stream().filter(marker -> marker.kind() == GpsMarkersPayload.MarkerKind.PERSONAL).toList();
	}

	private static EarthGps.EarthPoint find(List<EarthGps.EarthPoint> points, String name) {
		EarthGps.EarthPoint found = points.stream().filter(point -> point.point().name().equals(name)).findFirst().orElse(null);
		check(found != null, name + " absent des points de la Terre : " + names(points));
		return found;
	}

	private static List<String> names(List<EarthGps.EarthPoint> points) {
		return points.stream().map(point -> point.point().name()).toList();
	}

	/**
	 * Compteurs de la dernière image : points de la Terre dessinés, dont grisés, points personnels du serveur dessinés, points de la
	 * Terre collés au bord.
	 */
	private static int[] counters(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> new int[] {GpsHudElement.earthDrawn, GpsHudElement.earthHiddenDrawn, GpsHudElement.personalDrawn,
			GpsHudElement.earthEdgeDrawn});
	}

	/** Points de la Terre triés par distance (le client les rend dans l'ordre du carnet ; le plafond du HUD les trie). */
	private static List<EarthGps.EarthPoint> sorted(List<EarthGps.EarthPoint> points) {
		List<EarthGps.EarthPoint> copy = new ArrayList<>(points);
		copy.sort(Comparator.comparingDouble(EarthGps.EarthPoint::distance));
		return copy;
	}

	/** Paires de rectangles de libellés {@code {x0, y0, x1, y1}} qui se recoupent (intérieurs). */
	private static int overlaps(int[][] rects) {
		int pairs = 0;
		for (int a = 0; a < rects.length; a++) {
			for (int b = a + 1; b < rects.length; b++) {
				if (rects[a][0] < rects[b][2] && rects[b][0] < rects[a][2] && rects[a][1] < rects[b][3] && rects[b][1] < rects[a][3]) {
					pairs++;
				}
			}
		}
		return pairs;
	}

	private static String rects(int[][] rects) {
		return Arrays.deepToString(rects);
	}

	/** Spectateur placé les pieds en (x, y, z) dans la tranche {@code level}, chunks d'arrivée et ciel attendus. */
	private static void teleport(ClientGameTestContext context, TestServerContext server, ResourceKey<Level> level, double x, double y, double z, float yaw,
		float pitch) {
		server.runCommand(String.format(Locale.ROOT, "execute in %s run tp @a %.4f %.4f %.4f %.1f %.1f", level.identifier(), x, y, z, yaw, pitch));
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == level && minecraft.gui.screen() == null
			&& Math.abs(minecraft.player.getX() - x) < 0.01 && Math.abs(minecraft.player.getZ() - z) < 0.01 && Math.abs(minecraft.player.getY() - y) < 0.01, 600);
		context.waitTicks(40);
	}

	/** N et F7 rendus à leur état normal, points du joueur supprimés (même après un échec). */
	private static void restore(ClientGameTestContext context, TestServerContext server) {
		if (!context.computeOnClient(minecraft -> ClientGps.visible())) {
			context.getInput().pressKey(ModKeyMappings.GPS_TOGGLE);
			context.waitTicks(2);
		}
		context.runOnClient(minecraft -> {
			if (ModHud.hidden()) {
				ModHud.setHidden(false);
			}
		});
		server.runOnServer(s -> {
			if (s.getPlayerList().getPlayers().isEmpty()) {
				return;
			}
			ServerPlayer player = player(s);
			PersonalGpsData data = PersonalGpsData.get(s);
			List<UUID> ids = new ArrayList<>();
			for (PersonalGps point : data.of(player.getUUID()).points()) {
				ids.add(point.id());
			}
			data.remove(player.getUUID(), ids);
			PersonalGpsService.send(player);
		});
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
