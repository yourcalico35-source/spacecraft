package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.camera.OrbitLimits;
import com.spacecraft.client.camera.CameraSettings;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.client.ship.PassengerLook;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.space.SpaceDimensions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * La caméra à la troisième personne ne voit jamais à travers le terrain (défaut signalé le 2026-12-23 : F5 dans un cockpit, sous
 * terre, montrait toutes les grottes). Monde normal (roche, grottes, relief), distance d'affichage de {@value #VIEW_CHUNKS} chunks,
 * vaisseau creux de 7 × 5 × 81 : son recul (91,6 blocs) sort de la zone chargée. Captures {@code camera_terrain_*}.
 * <ul>
 *   <li>cavité fermée à 30 blocs de profondeur : pilote (cockpit fermé) et passager (siège ouvert, cabine), F5 arrière et avant, tour
 *       complet de la caméra, zoom : à chaque image, la caméra est dans la cavité ou à l'air libre au-dessus du sol ;</li>
 *   <li>obstacle qui apparaît puis disparaît derrière la caméra : un seul rapprochement, puis un retour qui glisse ;</li>
 *   <li>vaisseau penché ; coque d'un autre vaisseau derrière la caméra ; tunnel à un bloc de la coque, collé à un mur ; roche au
 *       centre du vaisseau (base creusée) : la caméra reste du côté du joueur ;</li>
 *   <li>siège posé dans une petite salle sous terre ;</li>
 *   <li>vaisseau en plein ciel : recul inchangé, distance par défaut, y compris au-delà de la zone chargée ; vaisseau ramené d'un coup
 *       dans la cavité : le pivot qui le rejoint ne passe pas par la roche ;</li>
 *   <li>vaisseau au ras du sol : jamais dans le relief, ni assez bas hors de la zone dessinée pour voir la tranche du terrain ; vol
 *       rapide à basse altitude : le recul ne saute pas quand le joueur change de chunk ;</li>
 *   <li>Nether : une grande caverne derrière un mur ne reçoit pas la caméra ; au-dessus du toit, recul inchangé ; espace : recul
 *       inchangé, au-delà de la zone chargée ;</li>
 *   <li>coût par image au zoom le plus large (211 blocs) sous terre, en plein ciel et dans l'espace.</li>
 * </ul>
 * Chaque scénario relève ses défauts ; le test échoue à la fin avec leur liste complète.
 */
public class CameraTerrainClientGameTest implements FabricClientGameTest {
	private static final String SEED = "20261223";
	private static final int VIEW_CHUNKS = 6;
	/** Sonde du test : un peu moins que celle de la caméra (0,1), pour les arrondis. */
	private static final double PROBE = 0.09;
	/** Sous cette altitude, tout point hors des salles creusées est sous terre (le relief autour de l'origine est plus haut). */
	private static final double UNDERGROUND = 45.0;
	/** La caméra peut passer sous un arbre ou un surplomb si elle est reliée au ciel, en ligne droite, en moins de tant de blocs. */
	private static final double OVERHANG = 64.0;
	/**
	 * Hors de la zone dessinée, hauteur (blocs) qui peut manquer au-dessus du sol connu : au repos (relevé du sol tous les deux blocs),
	 * et pendant que la caméra tourne ou glisse vers sa place (un chunk).
	 */
	private static final double SLICE_SETTLED = 4.0;
	private static final double SLICE_MOVING = 16.0;
	/** Intérieur de la cavité, creusée dans une coque de pierre d'un bloc. */
	private static final AABB CAVITY = new AABB(-9.0, -40.0, -46.0, 10.0, -27.0, 47.0);
	private static final Vec3 CAVITY_CENTER = new Vec3(0.5, -33.5, 0.5);
	private static final BlockPos ROOM_SEAT = new BlockPos(30, -33, 0);
	private static final AABB ROOM = new AABB(28.0, -33.0, -3.0, 33.0, -29.0, 4.0);
	/**
	 * Budget médian (µs) de la mise à jour au zoom le plus large (211 blocs, bien plus que le recul du petit vaisseau de
	 * {@link CameraOrbitClientGameTest}, dont le budget de 20 µs ne change pas). Mesuré avec le jeu du joueur ouvert à côté : 22 à 47,
	 * comme le code d'avant (23 à 42).
	 */
	private static final double WIDE_BUDGET_MICROS = 60.0;
	/** Images enregistrées au plus par scénario. */
	private static final int TRACK_FRAMES = 60000;

	private final List<String> problems = new ArrayList<>();

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		problems.clear();
		int viewDistance = context.computeOnClient(minecraft -> minecraft.options.renderDistance().get());
		double fadeIn = context.computeOnClient(minecraft -> minecraft.options.chunkSectionFadeInTime().get());
		context.runOnClient(CameraTerrainClientGameTest::restoreDefaults);
		context.getInput().resizeWindow(1280, 720);
		try (TestSingleplayerContext world = context.worldBuilder()
			.adjustSettings(creator -> {
				creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(
					creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.NORMAL)));
				creator.setSeed(SEED);
			}).create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamerule spawn_mobs false");
			server.runCommand("gamemode creative @a");
			server.runCommand("effect give @a night_vision infinite 0 true");
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, true);
				minecraft.options.chunkSectionFadeInTime().set(0.0);
				minecraft.options.renderDistance().set(VIEW_CHUNKS);
				minecraft.options.broadcastOptions();
			});
			digCavity(context, server, world);
			cavity(context, server, world);
			obstacle(context, server);
			tilted(context, server);
			foreignHull(context, server);
			tunnel(context, server);
			rockInTheMiddle(context, server, "roche", "minecraft:stone");
			rockInTheMiddle(context, server, "batteries", "spacecraft:battery");
			sky(context, server, world);
			suddenMove(context, server, world);
			groundLevel(context, server, world);
			lowFlight(context, server, world);
			worldSeat(context, server, world);
			nether(context, server, world);
			netherRoof(context, server, world);
			space(context, server);
		} finally {
			context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
			context.getInput().resizeWindow(854, 480);
			context.runOnClient(minecraft -> {
				restoreDefaults(minecraft);
				HudVisibility.hide(minecraft, false);
				minecraft.options.chunkSectionFadeInTime().set(fadeIn);
				minecraft.options.renderDistance().set(viewDistance);
			});
		}
		if (!problems.isEmpty()) {
			throw new AssertionError(problems.size() + " défaut(s) de la caméra :\n - " + String.join("\n - ", problems));
		}
	}

	// --- Scénarios sous terre ------------------------------------------------------------------------------

	/** Cavité de pierre à 30 blocs sous le niveau de la mer et vaisseau creux ancré en son centre, joueur aux commandes. */
	private void digCavity(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("tp @a 0.5 -33 0.5 180 0");
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		slabs(server, "fill -10 -41 %d 10 -26 %d minecraft:stone", -47, 47);
		slabs(server, "fill -9 -40 %d 9 -28 %d minecraft:air", -46, 46);
		// Galeries fermées autour de la cavité, éclairées, lave au sol : ce que la caméra ne doit jamais montrer.
		for (int[] corner : new int[][] {{-27, -24}, {17, -24}, {-27, -46}, {17, -46}, {-5, -56}, {-5, -20}}) {
			int x = corner[0];
			int y = corner[1];
			slabs(server, "fill " + (x - 1) + " " + (y - 1) + " %d " + (x + 11) + " " + (y + 8) + " %d minecraft:deepslate_bricks", -31, 72);
			slabs(server, "fill " + x + " " + y + " %d " + (x + 10) + " " + (y + 7) + " %d minecraft:air", -30, 71);
			slabs(server, "fill " + (x + 3) + " " + (y - 1) + " %d " + (x + 7) + " " + (y - 1) + " %d minecraft:magma_block", -30, 71);
			slabs(server, "fill " + (x + 1) + " " + (y + 7) + " %d " + (x + 2) + " " + (y + 7) + " %d minecraft:shroomlight", -30, 71);
		}
		buildShip(server, "", -36);
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 3 -36 0");
		context.waitTicks(5);
		moveShip(server, Level.OVERWORLD, CAVITY_CENTER, new Quaterniond());
		context.waitTicks(5);
		log("installation au cockpit : " + seat(server, Level.OVERWORLD, ModBlocks.COCKPIT));
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		check(context.computeOnClient(minecraft -> PilotView.isControlling()), "cavité", "le joueur devrait être aux commandes");
	}

	private void cavity(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		// Pilote, cockpit fermé : entrée en F5 (toutes les images), vue arrière, vue avant, tour complet, zoom arrière au plus loin.
		record(context);
		camera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTicks(20);
		frames(context, "cavité, entrée en F5 au cockpit", CAVITY);
		settled(context, "cavité, cockpit, F5 arrière", CAVITY, 25.0);
		context.waitTicks(20);
		Shots.take(context, "camera_terrain_01_cavite_arriere");
		record(context);
		camera(context, CameraType.THIRD_PERSON_FRONT);
		context.waitTicks(20);
		frames(context, "cavité, passage en F5 avant", CAVITY);
		settled(context, "cavité, cockpit, F5 avant", CAVITY, 25.0);
		Shots.take(context, "camera_terrain_02_cavite_avant");
		camera(context, CameraType.THIRD_PERSON_BACK);
		orbitSweep(context, "cavité, tour complet au cockpit", CAVITY);
		context.runOnClient(minecraft -> CameraSettings.setVehicleZoom(4.0));
		orbitSweep(context, "cavité, tour complet au zoom le plus large", CAVITY);
		cost(context, "sous terre, zoom le plus large", 24);
		context.runOnClient(minecraft -> CameraSettings.setVehicleZoom(1.0));

		// Passager, siège ouvert (dans la coque) : le regard tourne librement.
		context.waitTicks(15);
		log("installation au siège passager : " + seat(server, Level.OVERWORLD, ModBlocks.PASSENGER_SEAT));
		context.waitTicks(10);
		check(context.computeOnClient(minecraft -> !PilotView.isControlling() && OrbitCamera.isVehicle()), "cavité", "le joueur devrait être passager");
		settled(context, "cavité, passager, F5 arrière", CAVITY, 25.0);
		record(context);
		for (int step = 0; step < 72; step++) {
			context.runOnClient(minecraft -> PassengerLook.turn(100.0, 0.0));
			if (step % 24 == 0) {
				context.runOnClient(minecraft -> PassengerLook.turn(0.0, 200.0));
			}
			context.waitTick();
		}
		frames(context, "cavité, regard du passager sur trois tours", CAVITY);
		camera(context, CameraType.THIRD_PERSON_FRONT);
		settled(context, "cavité, passager, F5 avant", CAVITY, 5.0);
		camera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTicks(10);
		log("installation dans la cabine passager : " + seat(server, Level.OVERWORLD, ModBlocks.PASSENGER_CABIN));
		context.waitTicks(10);
		check(context.computeOnClient(minecraft -> !PilotView.isControlling() && OrbitCamera.isVehicle()), "cavité",
			"le joueur devrait être passager dans la cabine");
		settled(context, "cavité, cabine passager, F5 arrière", CAVITY, 25.0);
		orbitSweep(context, "cavité, cabine passager, tour complet", CAVITY);
		log("retour au cockpit : " + seat(server, Level.OVERWORLD, ModBlocks.COCKPIT));
		context.waitTicks(10);
	}

	/**
	 * Mur posé entre la caméra et le vaisseau (au-dessus de la coque, sans la toucher), puis retiré : la caméra passe devant le mur en
	 * une fois et n'en bouge plus ; ensuite elle revient en glissant (jamais plus vite que son ressort), même sous la distance minimale du vaisseau (42,2 blocs).
	 */
	private void obstacle(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> OrbitCamera.resetOffsets());
		double free = settled(context, "obstacle, avant le mur", CAVITY, 25.0);
		record(context);
		context.waitTicks(3);
		server.runCommand("fill -9 -30 22 9 -28 22 minecraft:stone");
		context.waitTicks(30);
		double[] appear = frames(context, "obstacle, mur qui apparaît", CAVITY);
		double blocked = distance(context);
		check(blocked < free - 1.0, "obstacle", String.format(Locale.ROOT, "le mur devrait rapprocher la caméra (%.2f → %.2f)", free, blocked));
		int moves = 0;
		for (int i = OrbitCamera.TRACK_STRIDE; i < appear.length; i += OrbitCamera.TRACK_STRIDE) {
			if (step(appear, i) > 0.02) {
				moves++;
				log(String.format(Locale.ROOT, "mur qui apparaît, image %d : caméra déplacée de %.3f (z = %.3f), pivot de %.4f", i / OrbitCamera.TRACK_STRIDE,
					step(appear, i), appear[i + 3], Math.abs(appear[i + 9] - appear[i - OrbitCamera.TRACK_STRIDE + 9])));
			}
		}
		log(String.format(Locale.ROOT, "mur qui apparaît : distance %.2f → %.2f, %d image(s) en mouvement sur %d", free, blocked, moves,
			appear.length / OrbitCamera.TRACK_STRIDE));
		check(moves <= 2, "obstacle", "la caméra devrait se rapprocher en une fois, sans trembler : " + moves + " images en mouvement");
		record(context);
		context.waitTicks(3);
		server.runCommand("fill -9 -30 22 9 -28 22 minecraft:air");
		context.waitTicks(40);
		double[] vanish = frames(context, "obstacle, mur qui disparaît", CAVITY);
		double back = distance(context);
		double fastest = 0.0;
		for (int i = OrbitCamera.TRACK_STRIDE; i < vanish.length; i += OrbitCamera.TRACK_STRIDE) {
			double dt = (vanish[i] - vanish[i - OrbitCamera.TRACK_STRIDE]) * 0.05;
			if (dt > 1.0e-6) {
				fastest = Math.max(fastest, step(vanish, i) / dt);
			}
		}
		// Ressort critique de pulsation 12 : vitesse maximale Δ·ω/e.
		double limit = (free - blocked) * 12.0 / Math.E;
		log(String.format(Locale.ROOT, "mur retiré : retour à %.2f (avant : %.2f), vitesse maximale %.1f blocs/s (ressort : %.1f)", back, free, fastest,
			limit));
		check(Math.abs(back - free) <= 0.05, "obstacle", "la caméra devrait retrouver sa place : " + back + " au lieu de " + free);
		check(fastest <= 1.1 * limit, "obstacle", "retour brusque : " + fastest + " blocs/s pour " + limit);
	}

	private void tilted(ClientGameTestContext context, TestServerContext server) {
		moveShip(server, Level.OVERWORLD, CAVITY_CENTER, new Quaterniond().rotationYXZ(0.0, Math.toRadians(4.0), Math.toRadians(35.0)));
		context.waitTicks(10);
		settled(context, "vaisseau penché, F5 arrière", CAVITY, 25.0);
		orbitSweep(context, "vaisseau penché, tour complet", CAVITY);
		moveShip(server, Level.OVERWORLD, CAVITY_CENTER, new Quaterniond());
		context.waitTicks(10);
	}

	/** Coque d'un autre vaisseau posée au-dessus de la poupe, sur le trajet de la caméra : elle s'arrête devant. */
	private void foreignHull(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> OrbitCamera.resetOffsets());
		server.runCommand("fill -8 -30 22 8 -28 22 spacecraft:light_armor_block");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 0 -29 22");
		context.waitTicks(1);
		double front = server.computeOnServer(minecraftServer -> {
			for (ShipEntity ship : ShipManager.get(minecraftServer.overworld()).ships()) {
				if (ship != mainShip(minecraftServer, Level.OVERWORLD)) {
					ship.setAnchored(true);
					return ship.getWorldBounds().minZ;
				}
			}
			return Double.NaN;
		});
		context.waitTicks(10);
		settled(context, "autre coque derrière la caméra", CAVITY, 15.0);
		double z = context.computeOnClient(minecraft -> OrbitCamera.cameraZ());
		log(String.format(Locale.ROOT, "autre coque : face à z = %.2f, caméra à z = %.2f", front, z));
		check(z < front, "autre coque", "la caméra devrait s'arrêter devant la coque (z = " + front + ") : z = " + z);
		server.runOnServer(minecraftServer -> {
			ShipEntity main = mainShip(minecraftServer, Level.OVERWORLD);
			List.copyOf(ShipManager.get(minecraftServer.overworld()).ships()).stream().filter(ship -> ship != main).forEach(ShipEntity::discard);
		});
		context.waitTicks(5);
	}

	/** Tunnel à un bloc de la coque, puis collé à la coque sur un côté. */
	private void tunnel(ClientGameTestContext context, TestServerContext server) {
		slabs(server, "fill -9 -40 %d 9 -38 %d minecraft:stone", -46, 46);
		slabs(server, "fill -9 -30 %d 9 -28 %d minecraft:stone", -46, 46);
		slabs(server, "fill -9 -37 %d -5 -31 %d minecraft:stone", -46, 46);
		slabs(server, "fill 5 -37 %d 9 -31 %d minecraft:stone", -46, 46);
		context.waitTicks(20);
		AABB tunnel = new AABB(-4.0, -37.0, -46.0, 5.0, -30.0, 47.0);
		settled(context, "tunnel étroit, F5 arrière", tunnel, 10.0);
		Shots.take(context, "camera_terrain_03_tunnel");
		camera(context, CameraType.THIRD_PERSON_FRONT);
		settled(context, "tunnel étroit, F5 avant", tunnel, 10.0);
		camera(context, CameraType.THIRD_PERSON_BACK);
		orbitSweep(context, "tunnel étroit, tour complet", tunnel);
		slabs(server, "fill 4 -37 %d 4 -31 %d minecraft:stone", -46, 46);
		context.waitTicks(10);
		orbitSweep(context, "coque collée au mur, tour complet", new AABB(-4.0, -37.0, -46.0, 4.0, -30.0, 47.0));
		slabs(server, "fill -9 -40 %d 9 -28 %d minecraft:air", -46, 46);
		context.waitTicks(20);
	}

	/**
	 * Base creusée : neuf blocs de roche coupent la cavité au milieu du vaisseau ; le pivot (centre) est dans la roche. Même cas avec des
	 * batteries, blocs en relief pleins mais sans occlusion.
	 */
	private void rockInTheMiddle(ClientGameTestContext context, TestServerContext server, String name, String block) {
		context.runOnClient(minecraft -> OrbitCamera.resetOffsets());
		rock(server, block);
		context.waitTicks(20);
		check(context.computeOnClient(minecraft -> !minecraft.level.getBlockState(new BlockPos(0, -34, 0)).isAir()), name + " au centre du vaisseau",
			"le bloc du centre n'est pas posé");
		// La coque n'est pas dans la roche : son épaisseur (z < 5) reste ouverte entre les deux moitiés.
		AABB north = new AABB(-9.0, -40.0, -46.0, 10.0, -27.0, 5.0);
		// Le recul part du dernier point libre côté joueur et la roche est juste derrière : la caméra y reste.
		settled(context, name + " au centre du vaisseau, F5 arrière", north, 0.0);
		Shots.take(context, "camera_terrain_04_" + name + "_au_centre");
		camera(context, CameraType.THIRD_PERSON_FRONT);
		settled(context, name + " au centre du vaisseau, F5 avant", north, 20.0);
		camera(context, CameraType.THIRD_PERSON_BACK);
		orbitSweep(context, name + " au centre du vaisseau, tour complet", north);
		rock(server, "minecraft:air");
		context.waitTicks(20);
	}

	/** Neuf blocs de profondeur de {@code block} dans la coque et tout autour d'elle, sans la couper. */
	private static void rock(TestServerContext server, String block) {
		for (String box : new String[] {"-2 -35 -4 2 -33 4", "-9 -40 -4 9 -37 4", "-9 -31 -4 9 -28 4", "-9 -36 -4 -4 -32 4", "4 -36 -4 9 -32 4"}) {
			server.runCommand("fill " + box + " " + block);
		}
	}

	private void worldSeat(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		camera(context, CameraType.FIRST_PERSON);
		server.runOnServer(minecraftServer -> player(minecraftServer).stopRiding());
		context.waitTicks(5);
		server.runCommand("tp @a 30.5 -33 2.5 180 0");
		context.waitTicks(40);
		world.getConnection().waitForChunksRender();
		server.runCommand("fill 27 -34 -4 33 -29 4 minecraft:stone");
		server.runCommand("fill 28 -33 -3 32 -30 3 minecraft:air");
		server.runCommand("setblock 30 -33 0 spacecraft:pilot_seat[facing=north]");
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 20);
		world.getConnection().waitForChunksRender();
		server.runOnServer(minecraftServer -> CockpitGalleryClientGameTest.sit(minecraftServer.overworld(), player(minecraftServer), ROOM_SEAT));
		context.waitFor(minecraft -> ClientSeat.worldSeat() != null, 100);
		context.runOnClient(minecraft -> OrbitCamera.resetOffsets());
		camera(context, CameraType.THIRD_PERSON_BACK);
		settled(context, "siège dans une salle sous terre, F5 arrière", ROOM, 2.0);
		orbitSweep(context, "siège dans une salle sous terre, tour complet", ROOM);
		camera(context, CameraType.FIRST_PERSON);
		server.runOnServer(minecraftServer -> player(minecraftServer).stopRiding());
		context.waitTicks(5);
	}

	// --- Recul inchangé à l'air libre ------------------------------------------------------------------------

	/** Vaisseau ancré à y = 230 : distance par défaut dans toutes les directions, zone chargée ou non. */
	private void sky(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		moveShip(server, Level.OVERWORLD, new Vec3(0.5, 230.0, 0.5), new Quaterniond());
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		unchanged(context, "plein ciel", 8);
		Shots.take(context, "camera_terrain_05_plein_ciel");
		camera(context, CameraType.THIRD_PERSON_FRONT);
		unchanged(context, "plein ciel, F5 avant", 8);
		camera(context, CameraType.THIRD_PERSON_BACK);
		context.runOnClient(minecraft -> CameraSettings.setVehicleZoom(4.0));
		cost(context, "plein ciel, zoom le plus large", 8);
	}

	/**
	 * Le vaisseau passe d'un coup du ciel à la cavité, sous la distance qui recale le pivot (zoom large) : le pivot glisse jusqu'à lui,
	 * mais jamais dans la roche. Même cas qu'une vue déportée qui s'ouvre en F5 sur un drone proche et sous terre.
	 */
	private void suddenMove(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		context.runOnClient(minecraft -> CameraSettings.setVehicleZoom(1.5));
		context.waitTicks(20);
		record(context);
		moveShip(server, Level.OVERWORLD, CAVITY_CENTER, new Quaterniond());
		context.waitTicks(40);
		// La caméra descend du ciel en une fraction de seconde : seule la roche compte.
		frames(context, "vaisseau ramené d'un coup sous terre", CAVITY, Double.POSITIVE_INFINITY);
		context.runOnClient(minecraft -> CameraSettings.setVehicleZoom(1.0));
		context.waitTicks(20);
		settled(context, "vaisseau ramené d'un coup sous terre, au repos", CAVITY, 25.0);
	}

	/** Distance voulue tenue dans huit directions ; au moins {@code least} mesurées, dont une au-delà de la zone chargée. */
	private void unchanged(ClientGameTestContext context, String where, int least) {
		int measured = 0;
		int beyond = 0;
		for (int heading = 0; heading < 8; heading++) {
			double psi = heading * 45.0;
			aim(context, psi, OrbitCamera.VEHICLE_THETA);
			double[] view = context.computeOnClient(minecraft -> {
				Vec3 camera = minecraft.gameRenderer.mainCamera().position();
				Vec3 center = new Vec3(OrbitCamera.targetX(), OrbitCamera.targetY(), OrbitCamera.targetZ());
				return new double[] {camera.distanceTo(center), OrbitLimits.vehicleDefault(OrbitCamera.targetRadius()), received(minecraft.level, camera) ? 0 : 1,
					OrbitCamera.obstructed() ? 1 : 0};
			});
			if (view[3] == 0.0) {
				measured++;
				beyond += (int) view[2];
			}
			log(String.format(Locale.ROOT, "%s, ψ = %.0f° : distance %.3f (défaut %.3f), chunk reçu %s, obstrué %s", where, psi, view[0], view[1], view[2] == 0.0,
				view[3] != 0.0));
			check(view[3] != 0.0 || Math.abs(view[0] - view[1]) <= 0.05, where, String.format(Locale.ROOT, "ψ = %.0f° : distance %.3f au lieu de %.3f", psi,
				view[0], view[1]));
		}
		check(measured >= least, where, "directions dégagées mesurées : " + measured + " sur " + least);
		check(beyond > 0, where, "aucune direction ne sort de la zone chargée : le cas du défaut n'est pas couvert");
		context.runOnClient(minecraft -> OrbitCamera.resetOffsets());
	}

	/** Caméra tournée à l'azimut et à l'inclinaison donnés (Alt + souris), ressorts au repos. */
	private static void aim(ClientGameTestContext context, double psi, double theta) {
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		context.waitTick();
		context.runOnClient(minecraft -> OrbitCamera.consumeMouse((psi - OrbitCamera.psiGoal()) / OrbitCamera.MOUSE_SCALE,
			(theta - OrbitCamera.thetaGoal()) / OrbitCamera.MOUSE_SCALE));
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(3);
	}

	/** Vaisseau quelques blocs au-dessus du relief : jamais dans le sol ni sous la surface, jamais en vue de la tranche du terrain. */
	private void groundLevel(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		int surface = server.computeOnServer(minecraftServer -> {
			int highest = Integer.MIN_VALUE;
			for (int z = -41; z <= 41; z++) {
				for (int x = -4; x <= 4; x++) {
					highest = Math.max(highest, minecraftServer.overworld().getHeight(Heightmap.Types.MOTION_BLOCKING, x, z));
				}
			}
			return highest;
		});
		log("relief sous le vaisseau : " + surface);
		moveShip(server, Level.OVERWORLD, new Vec3(0.5, surface + 4.0, 0.5), new Quaterniond());
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		camera(context, CameraType.THIRD_PERSON_BACK);
		settled(context, "au ras du sol, F5 arrière", null, 50.0);
		Shots.take(context, "camera_terrain_06_ras_du_sol");
		aim(context, 0.0, 0.0);
		settled(context, "au ras du sol, vue rasante", null, 40.0);
		Shots.take(context, "camera_terrain_08_vue_rasante");
		orbitSweep(context, "au ras du sol, tour complet", null);
	}

	/**
	 * Vol à 30 blocs/s à basse altitude au-dessus d'une bande de pierre (sol connu constant), caméra à l'horizontale : le bord de la
	 * zone dessinée limite le recul. Il avance d'un chunk chaque fois que le joueur en franchit un ; la distance ne doit ni sauter ni
	 * osciller avec lui. Pilote (pose prédite : le serveur a du retard sur l'œil), puis passager (pose affichée en retard : le serveur a
	 * de l'avance), zoom plus large parce que son siège est à la poupe.
	 */
	private void lowFlight(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("forceload add -96 -400 95 -97");
		context.waitTicks(200);
		int highest = server.computeOnServer(minecraftServer -> {
			int top = Integer.MIN_VALUE;
			for (int z = -400; z <= 111; z += 2) {
				for (int x = -4; x <= 4; x++) {
					minecraftServer.overworld().getChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
					top = Math.max(top, minecraftServer.overworld().getHeight(Heightmap.Types.MOTION_BLOCKING, x, z));
				}
			}
			return top;
		});
		slabs(server, "fill -1 " + highest + " %d 2 " + highest + " %d minecraft:stone", -400, 111);
		moveShip(server, Level.OVERWORLD, new Vec3(0.5, highest + 8.0, 0.5), new Quaterniond());
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		flight(context, server, "vol à basse altitude, pilote", highest + 8, 90.0);
		// Le passager continue vers le nord depuis l'arrivée du pilote (le départ n'est plus chargé).
		double z = server.computeOnServer(minecraftServer -> mainShip(minecraftServer, Level.OVERWORLD).getWorldBounds().getCenter().z);
		moveShip(server, Level.OVERWORLD, new Vec3(0.5, highest + 8.0, z), new Quaterniond());
		log("installation au siège passager : " + seat(server, Level.OVERWORLD, ModBlocks.PASSENGER_SEAT));
		context.runOnClient(minecraft -> CameraSettings.setVehicleZoom(1.5));
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		check(context.computeOnClient(minecraft -> !PilotView.isControlling() && OrbitCamera.isVehicle()), "vol à basse altitude",
			"le joueur devrait être passager");
		flight(context, server, "vol à basse altitude, passager", highest + 8, 135.0);
		context.runOnClient(minecraft -> {
			CameraSettings.setVehicleZoom(1.0);
			OrbitCamera.resetOffsets();
		});
		server.runOnServer(minecraftServer -> mainShip(minecraftServer, Level.OVERWORLD).setAnchored(true));
		server.runCommand("forceload remove all");
	}

	/** Cinq secondes de vol vers le nord, dont trois et demie mesurées ; {@code wanted} : recul que le bord doit raccourcir. */
	private void flight(ClientGameTestContext context, TestServerContext server, String where, int altitude, double wanted) {
		aim(context, 0.0, 0.0);
		server.runOnServer(minecraftServer -> mainShip(minecraftServer, Level.OVERWORLD).setAnchored(false));
		for (int tick = 0; tick < 100; tick++) {
			if (tick == 30) {
				record(context);
			}
			server.runOnServer(minecraftServer -> mainShip(minecraftServer, Level.OVERWORLD).setVelocity(new Vector3d(0.0, 0.25, -30.0)));
			context.waitTick();
		}
		double[] track = context.computeOnClient(minecraft -> {
			double[] recorded = OrbitCamera.recordedTrack();
			OrbitCamera.recordTrack(0);
			return recorded;
		});
		double travelled = track.length == 0 ? 0.0 : Math.abs(track[track.length - OrbitCamera.TRACK_STRIDE + 6] - track[6]);
		double least = Double.POSITIVE_INFINITY;
		double most = 0.0;
		double jump = 0.0;
		double previous = Double.NaN;
		for (int i = 0; i < track.length; i += OrbitCamera.TRACK_STRIDE) {
			double distance = Math.sqrt(Mth.square(track[i + 1] - track[i + 7]) + Mth.square(track[i + 2] - track[i + 8])
				+ Mth.square(track[i + 3] - track[i + 9]));
			least = Math.min(least, distance);
			most = Math.max(most, distance);
			if (!Double.isNaN(previous)) {
				jump = Math.max(jump, Math.abs(distance - previous));
			}
			previous = distance;
		}
		log(String.format(Locale.ROOT, "%s (y = %d) : %.0f blocs parcourus, %d images, recul de %.2f à %.2f blocs, plus grand écart entre deux "
			+ "images %.3f", where, altitude, travelled, track.length / OrbitCamera.TRACK_STRIDE, least, most, jump));
		check(travelled > 64.0, where, "le vaisseau devrait franchir au moins quatre chunks : " + travelled + " blocs");
		check(least > 40.0 && least < wanted, where, "le bord de la zone dessinée devrait limiter le recul : " + least);
		check(jump <= 1.0, where, "le recul saute de " + jump + " blocs entre deux images");
		check(most - least <= 5.0, where, "le recul oscille de " + (most - least) + " blocs");
	}

	// --- Autres dimensions --------------------------------------------------------------------------------------

	/** Nether, à pied, recul de 16 blocs : grande caverne (33 blocs de côté) derrière un mur d'un bloc ; la caméra reste devant le mur. */
	private void nether(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("execute in minecraft:the_nether run tp @a 0.5 60 0.5 0 0");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == Level.NETHER, 600);
		context.waitTicks(20);
		String in = "execute in minecraft:the_nether run ";
		slabs(server, in + "fill -18 42 %d 18 78 %d minecraft:netherrack", -36, 6);
		slabs(server, in + "fill -17 43 %d 17 77 %d minecraft:air", -35, -2);
		server.runCommand(in + "fill -1 60 0 1 62 3 minecraft:air");
		server.runCommand(in + "tp @a 0.5 60 0.5 0 0");
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		context.runOnClient(minecraft -> {
			OrbitCamera.resetOffsets();
			CameraSettings.setFootDistance(OrbitLimits.FOOT_MAX);
		});
		camera(context, CameraType.THIRD_PERSON_BACK);
		settled(context, "Nether, caverne derrière un mur", new AABB(-1.0, 60.0, 0.0, 2.0, 63.0, 4.0), 0.0);
		context.runOnClient(minecraft -> CameraSettings.setFootDistance(OrbitLimits.FOOT_DEFAULT));
		camera(context, CameraType.FIRST_PERSON);
	}

	/** Au-dessus du toit du Nether, c'est le plein ciel : recul inchangé, y compris au-delà de la zone chargée. */
	private void netherRoof(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		String in = "execute in minecraft:the_nether run ";
		server.runCommand(in + "tp @a 0.5 206 0.5 180 0");
		context.waitTicks(5);
		buildShip(server, in, 200);
		context.waitTicks(3);
		server.runCommand(in + "spacecraft ship assemble 3 200 0");
		context.waitTicks(5);
		moveShip(server, Level.NETHER, new Vec3(0.5, 210.0, 0.5), new Quaterniond());
		log("installation au cockpit au-dessus du Nether : " + seat(server, Level.NETHER, ModBlocks.COCKPIT));
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		context.runOnClient(minecraft -> OrbitCamera.resetOffsets());
		camera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTicks(5);
		unchanged(context, "toit du Nether", 8);
		camera(context, CameraType.FIRST_PERSON);
	}

	/** Espace : même vaisseau dans le vide, recul inchangé, y compris au-delà de la zone chargée. */
	private void space(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		context.waitTicks(10);
		String in = "execute in spacecraft:space run ";
		server.runCommand(in + "tp @a 0.5 1504 0.5 180 0");
		context.waitTicks(40);
		buildShip(server, in, 1500);
		context.waitTicks(3);
		server.runCommand(in + "spacecraft ship assemble 3 1500 0");
		context.waitTicks(5);
		moveShip(server, SpaceDimensions.SPACE, new Vec3(0.5, 1502.5, 0.5), new Quaterniond());
		log("installation au cockpit dans l'espace : " + seat(server, SpaceDimensions.SPACE, ModBlocks.COCKPIT));
		context.waitTicks(20);
		context.runOnClient(minecraft -> OrbitCamera.resetOffsets());
		camera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTicks(5);
		unchanged(context, "espace", 6);
		Shots.take(context, "camera_terrain_07_espace");
		context.runOnClient(minecraft -> CameraSettings.setVehicleZoom(4.0));
		cost(context, "espace, zoom le plus large", 8);
		context.runOnClient(minecraft -> CameraSettings.setVehicleZoom(1.0));
		camera(context, CameraType.FIRST_PERSON);
	}

	// --- Vérifications -------------------------------------------------------------------------------------------

	/**
	 * Défaut d'une position de la caméra : coin du cube de sonde dans un bloc plein ; sous terre hors de la salle du joueur (chunk reçu ou
	 * non) ; trop près du sol hors de la zone dessinée ; ou null. {@code pivot} : centre du vaisseau, d'où part le recul.
	 */
	private static @Nullable String defect(Level level, Vec3 camera, Vec3 pivot, @Nullable AABB room, double sliceTolerance) {
		for (int corner = 0; corner < 8; corner++) {
			BlockPos cell = BlockPos.containing(camera.x + ((corner & 1) == 0 ? -PROBE : PROBE), camera.y + ((corner & 2) == 0 ? -PROBE : PROBE),
				camera.z + ((corner & 4) == 0 ? -PROBE : PROBE));
			if (full(level, cell)) {
				return "dans un bloc plein (" + level.getBlockState(cell).getBlock().getName().getString() + ")";
			}
		}
		if (room != null && room.contains(camera)) {
			return null;
		}
		if (!received(level, camera) && camera.y < UNDERGROUND) {
			return "sous terre, dans un chunk non reçu (vue à travers toute la roche)";
		}
		double slice = missingHeight(level, camera, pivot);
		if (slice > sliceTolerance) {
			return String.format(Locale.ROOT, "hors de la zone dessinée, %.1f blocs trop bas (vue sur la tranche du terrain)", slice);
		}
		if (!received(level, camera)) {
			return null;
		}
		int surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(camera.x), Mth.floor(camera.z));
		if (camera.y >= surface || camera.y >= UNDERGROUND && (linked(level, camera, pivot) || openBeyond(level, camera, pivot))) {
			return null;
		}
		return "sous terre (surface à " + surface + "), séparée du vaisseau et du ciel par des blocs pleins";
	}

	/** Bloc plein : rendu opaque, ou batterie (bloc en relief plein, posé sans occlusion). */
	private static boolean full(Level level, BlockPos cell) {
		return level.getBlockState(cell).isSolidRender() || level.getBlockState(cell).is(ModBlocks.BATTERY);
	}

	/** Aucun bloc plein entre le vaisseau et la caméra : sous un arbre ou un surplomb, elle ne voit rien que le joueur ne puisse voir. */
	private static boolean linked(Level level, Vec3 camera, Vec3 pivot) {
		Vec3 way = pivot.subtract(camera);
		double length = way.length();
		for (double s = 0.0; s <= length; s += 0.25) {
			if (full(level, BlockPos.containing(camera.add(way.scale(s / Math.max(length, 1.0e-6)))))) {
				return false;
			}
		}
		return true;
	}

	/** En s'éloignant du vaisseau tout droit depuis la caméra, atteint-on la surface sans traverser de bloc plein ? */
	private static boolean openBeyond(Level level, Vec3 camera, Vec3 pivot) {
		Vec3 away = camera.subtract(pivot).normalize();
		for (double s = 0.0; s <= OVERHANG; s += 0.25) {
			Vec3 at = camera.add(away.scale(s));
			if (!received(level, at) || full(level, BlockPos.containing(at))) {
				return false;
			}
			if (at.y >= level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(at.x), Mth.floor(at.z))) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Hauteur qui manque à la caméra hors de la zone dessinée : elle devrait dépasser le plus haut sol connu vers le vaisseau d'au moins
	 * la distance qui la sépare de cette zone (vue à 45° vers le bas). Négative ou nulle : assez haut, ou dans la zone dessinée.
	 */
	private static double missingHeight(Level level, Vec3 camera, Vec3 pivot) {
		if (!level.dimensionType().hasSkyLight()) {
			return 0.0;
		}
		Vec3 way = new Vec3(pivot.x - camera.x, 0.0, pivot.z - camera.z);
		double length = way.length();
		double outside = -1.0;
		int ground = Integer.MIN_VALUE;
		for (double s = 0.0; s <= length; s += 1.0) {
			Vec3 at = camera.add(way.scale(s / Math.max(length, 1.0e-6)));
			if (outside < 0.0 && drawn(level, at)) {
				outside = s;
			}
			if (received(level, at)) {
				ground = Math.max(ground, level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(at.x), Mth.floor(at.z)));
			}
		}
		return outside <= 0.0 ? 0.0 : ground + outside - camera.y;
	}

	/** Colonne reçue avec ses huit chunks voisins : le client la dessine. */
	private static boolean drawn(Level level, Vec3 at) {
		for (int dx = -16; dx <= 16; dx += 16) {
			for (int dz = -16; dz <= 16; dz += 16) {
				if (!received(level, at.add(dx, 0.0, dz))) {
					return false;
				}
			}
		}
		return true;
	}

	private static boolean received(Level level, Vec3 at) {
		return level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(Mth.floor(at.x)), SectionPos.blockToSectionCoord(Mth.floor(at.z))) != null;
	}

	/** Coût par image de la caméra (médiane, maximum, allocations), mesuré comme dans {@link CameraOrbitClientGameTest}. */
	private void cost(ClientGameTestContext context, String where, int warmupRounds) {
		context.waitTicks(10);
		try {
			CameraOrbitClientGameTest.cost(context, where, warmupRounds, WIDE_BUDGET_MICROS);
		} catch (AssertionError error) {
			check(false, where, error.getMessage());
		}
	}

	/** Caméra au repos (ressorts sur leurs cibles) : position sans défaut, recul d'au moins {@code least} blocs ; renvoie le recul. */
	private double settled(ClientGameTestContext context, String where, @Nullable AABB room, double least) {
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(4);
		String state = context.computeOnClient(minecraft -> {
			Vec3 camera = minecraft.gameRenderer.mainCamera().position();
			String defect = defect(minecraft.level, camera, new Vec3(OrbitCamera.pivotX(), OrbitCamera.pivotY(), OrbitCamera.pivotZ()), room,
				SLICE_SETTLED);
			return (defect == null ? "ok" : defect) + String.format(Locale.ROOT, " ; caméra (%.2f, %.2f, %.2f) à %.2f blocs (voulu %.2f), orbite %s, obstrué %s, "
				+ "accepté %s", camera.x, camera.y, camera.z, OrbitCamera.appliedDistance(), OrbitCamera.wantedDistance(), OrbitCamera.isActive(),
				OrbitCamera.obstructed(), OrbitCamera.wantedAccepted());
		});
		log(where + " : " + state);
		check(state.startsWith("ok") && state.contains("orbite true"), where, state);
		double distance = distance(context);
		check(distance >= least, where, "la caméra est trop près : " + distance + " blocs, au moins " + least + " attendus");
		return distance;
	}

	private static double distance(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> OrbitCamera.appliedDistance());
	}

	private static void record(ClientGameTestContext context) {
		context.runOnClient(minecraft -> OrbitCamera.recordTrack(TRACK_FRAMES));
	}

	/** Fin de l'enregistrement : aucune image ne doit avoir de défaut (jugées contre les blocs actuels) ; renvoie la trajectoire. */
	private double[] frames(ClientGameTestContext context, String where, @Nullable AABB room) {
		return frames(context, where, room, SLICE_MOVING);
	}

	private double[] frames(ClientGameTestContext context, String where, @Nullable AABB room, double sliceTolerance) {
		double[] track = context.computeOnClient(minecraft -> {
			double[] recorded = OrbitCamera.recordedTrack();
			OrbitCamera.recordTrack(0);
			return recorded;
		});
		String summary = context.computeOnClient(minecraft -> {
			int bad = 0;
			String first = "";
			for (int i = 0; i < track.length; i += OrbitCamera.TRACK_STRIDE) {
				Vec3 camera = new Vec3(track[i + 1], track[i + 2], track[i + 3]);
				String defect = defect(minecraft.level, camera, new Vec3(track[i + 7], track[i + 8], track[i + 9]), room, sliceTolerance);
				if (defect != null && bad++ == 0) {
					first = String.format(Locale.ROOT, ", la première (%.2f, %.2f, %.2f) %s", camera.x, camera.y, camera.z, defect);
				}
			}
			return bad + " image(s) fautive(s) sur " + track.length / OrbitCamera.TRACK_STRIDE + first;
		});
		log(where + " : " + summary);
		check(track.length > 0 && summary.startsWith("0 "), where, summary);
		return track;
	}

	/** Tour complet de la caméra (Alt + souris) à quatre inclinaisons : aucune image fautive. */
	private void orbitSweep(ClientGameTestContext context, String where, @Nullable AABB room) {
		context.runOnClient(minecraft -> OrbitCamera.resetOffsets());
		context.waitTicks(10);
		record(context);
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		context.waitTick();
		for (double theta : new double[] {OrbitCamera.VEHICLE_THETA, 60.0, 0.0, -35.0}) {
			context.runOnClient(minecraft -> OrbitCamera.consumeMouse(0.0, (theta - OrbitCamera.thetaGoal()) / OrbitCamera.MOUSE_SCALE));
			for (int step = 0; step < 36; step++) {
				context.runOnClient(minecraft -> OrbitCamera.consumeMouse(10.0 / OrbitCamera.MOUSE_SCALE, 0.0));
				context.waitTick();
			}
		}
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		frames(context, where, room);
		context.runOnClient(minecraft -> OrbitCamera.resetOffsets());
		context.waitTicks(10);
	}

	private static double step(double[] track, int i) {
		int j = i - OrbitCamera.TRACK_STRIDE;
		return Math.sqrt(Mth.square(track[i + 1] - track[j + 1]) + Mth.square(track[i + 2] - track[j + 2]) + Mth.square(track[i + 3] - track[j + 3]));
	}

	private void check(boolean condition, String where, String message) {
		if (!condition) {
			problems.add(where + " : " + message);
			SpaceCraft.LOGGER.warn("[CameraTerrainTest] DÉFAUT {} : {}", where, message);
		}
	}

	// --- Outils ----------------------------------------------------------------------------------------------------

	/** Commande de remplissage découpée en tranches de 12 blocs le long de z (limite de volume de {@code fill}). */
	private static void slabs(TestServerContext server, String command, int from, int to) {
		for (int z = from; z <= to; z += 12) {
			server.runCommand(String.format(Locale.ROOT, command, z, Math.min(z + 11, to)));
		}
	}

	/** Coque creuse 7 × 5 × 81, cockpit fermé à la proue (nord), cabine passager au milieu, siège passager vers la poupe. */
	private static void buildShip(TestServerContext server, String in, int y) {
		server.runCommand(in + "fill -3 " + y + " -40 3 " + (y + 4) + " 40 spacecraft:light_armor_block hollow");
		server.runCommand(in + "setblock 0 " + (y + 1) + " -36 spacecraft:cockpit[orientation=north_up]");
		server.runCommand(in + "setblock 0 " + (y + 1) + " 20 spacecraft:passenger_seat[facing=north]");
		server.runCommand(in + "setblock 0 " + (y + 1) + " 10 spacecraft:passenger_cabin[orientation=north_up]");
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Le plus lourd vaisseau de la dimension : celui du test. */
	private static @Nullable ShipEntity mainShip(MinecraftServer server, ResourceKey<Level> dimension) {
		ServerLevel level = server.getLevel(dimension);
		ShipEntity heaviest = null;
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (heaviest == null || ship.getMass() > heaviest.getMass()) {
				heaviest = ship;
			}
		}
		return heaviest;
	}

	/** Ancre le vaisseau du test, centre de ses blocs en {@code center}, orientation donnée. */
	private static void moveShip(TestServerContext server, ResourceKey<Level> dimension, Vec3 center, Quaterniond rotation) {
		server.runOnServer(minecraftServer -> {
			ShipEntity ship = mainShip(minecraftServer, dimension);
			if (ship == null) {
				throw new AssertionError("vaisseau du test introuvable");
			}
			ship.setAnchored(true);
			ship.teleportPose(ship.getTransform().position(), rotation);
			BoundingBox box = ship.getStorage().bounds();
			Vector3d middle = ship.getTransform().localToWorld((box.minX() + box.maxX() + 1) * 0.5, (box.minY() + box.maxY() + 1) * 0.5,
				(box.minZ() + box.maxZ() + 1) * 0.5, new Vector3d());
			ship.teleportPose(new Vector3d(ship.getTransform().position()).add(center.x, center.y, center.z).sub(middle), rotation);
		});
	}

	private static String seat(TestServerContext server, ResourceKey<Level> dimension, Block seat) {
		return server.computeOnServer(minecraftServer -> {
			ShipEntity ship = mainShip(minecraftServer, dimension);
			if (ship == null) {
				return "vaisseau introuvable";
			}
			BoundingBox box = ship.getStorage().bounds();
			for (BlockPos pos : BlockPos.betweenClosed(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
				if (ship.getBlockState(pos).is(seat) && ship.seats().isSeat(pos)) {
					ship.trySeat(player(minecraftServer), pos.immutable());
					return "assis = " + (player(minecraftServer).getVehicle() == ship);
				}
			}
			return "siège introuvable";
		});
	}

	private static void camera(ClientGameTestContext context, CameraType type) {
		context.runOnClient(minecraft -> minecraft.options.setCameraType(type));
	}

	private static void restoreDefaults(Minecraft minecraft) {
		CameraSettings.setMode(CameraSettings.Mode.ORBIT);
		CameraSettings.setSmoothing(1.0);
		CameraSettings.setFootDistance(OrbitLimits.FOOT_DEFAULT);
		CameraSettings.setVehicleZoom(1.0);
		CameraSettings.flush();
		OrbitCamera.resetOffsets();
		OrbitCamera.recordTrack(0);
		minecraft.options.setCameraType(CameraType.FIRST_PERSON);
	}

	private static void log(String message) {
		SpaceCraft.LOGGER.info("[CameraTerrainTest] {}", message);
	}
}
