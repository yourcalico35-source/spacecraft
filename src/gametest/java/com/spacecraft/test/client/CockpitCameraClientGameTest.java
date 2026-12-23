package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.pos;

import com.spacecraft.SpaceCraft;
import com.spacecraft.camera.OrbitLimits;
import com.spacecraft.client.camera.CameraHalo;
import com.spacecraft.client.camera.CameraSettings;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.seat.WorldSeats;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;

/**
 * Caméra orbitale assis dans un poste de pilotage posé sur une grille du monde (au sol, pas un vaisseau) ; captures
 * {@code cockpit_camera_*} dans build/run/clientGameTest/screenshots.
 * <ul>
 *   <li>base couverte (salle d'un plafond de lanternes) : à la troisième personne, la caméra recule hors du poste jusqu'à sa
 *       distance voulue (le segment centre du poste → caméra n'est pas obstrué par les cases du poste lui-même) ; le halo reste
 *       éteint (le poste fait partie de la cible : il n'allume pas le halo de son pilote) ; un mur derrière le poste : recul vanilla devant le mur, toujours hors du
 *       poste ; réglage {@code camera.mode = vanilla} : la caméra vanilla recule elle aussi hors du poste ;</li>
 *   <li>quatre orientations au sol, à l'air libre (debout, couché sur le dos, à l'envers, sur le flanc), regard du joueur au nord
 *       et 30° vers le bas : la caméra n'est jamais retournée (son haut vers le ciel, sans roulis), elle regarde dans le sens du
 *       joueur (12° plus bas), au-dessus du sol, hors du poste et hors des blocs pleins.</li>
 * </ul>
 * Réglages de la caméra remis aux défauts à la fin, même en cas d'échec.
 */
public class CockpitCameraClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Poste de la base couverte (debout, nez au nord). */
	private static final BlockPos BASE_SEAT = new BlockPos(0, GROUND, 0);
	/** Premier poste de la rangée des orientations, à l'air libre (puis tous les 8 blocs vers l'est). */
	private static final BlockPos ROW = new BlockPos(40, GROUND, 0);
	/** Regard du joueur : au nord ; dans la rangée, 30° vers le bas. */
	private static final float LOOK_YAW = 180.0F;
	private static final float LOOK_PITCH = 30.0F;

	/** Instantané de la caméra principale, de l'orbite et du poste occupé (côté client). */
	private record View(Vec3 camera, Vec3 forward, Vec3 up, Vec3 look, Vec3 pivot, AABB box, double wanted, boolean vehicle, boolean obstructed,
		boolean accepted, boolean roll, boolean solid) {
		double pivotDistance() {
			return camera.distanceTo(pivot);
		}

		String describe() {
			return String.format(Locale.ROOT, "caméra %s à %.3f bloc du pivot %s (voulu %.3f), avant (%.3f, %.3f, %.3f), haut (%.3f, %.3f, %.3f), "
				+ "avant·regard %.4f, véhicule %s, obstrué %s, accepté %s, roulis %s, bloc plein %s, boîte du poste %s", camera, pivotDistance(), pivot,
				wanted, forward.x, forward.y, forward.z, up.x, up.y, up.z, forward.dot(look), vehicle, obstructed, accepted, roll, solid, box);
		}
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(CockpitCameraClientGameTest::restoreDefaults);
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, true);
				minecraft.options.keyShift.setDown(false);
			});
			coveredBase(context, world, server);
			orientations(context, world, server);
		} finally {
			context.runOnClient(minecraft -> {
				restoreDefaults(minecraft);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	// --- Base couverte -------------------------------------------------------------------------------

	/**
	 * Salle de pierre de 17 × 7 × 21 (intérieur), plafond de lanternes de mer, poste debout au milieu. La caméra voulue (6,1 blocs
	 * derrière le centre du poste, 12° au-dessus) est dans la salle : segment libre, distance voulue. Puis un mur à 3,5 blocs
	 * derrière le centre : point voulu derrière le mur, sous le plafond, refusé ; recul vanilla devant le mur.
	 */
	private static void coveredBase(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("tp @a 0.5 " + GROUND + " 14.5 180 10");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		server.runCommand("fill -8 " + (GROUND - 1) + " -10 8 " + (GROUND + 7) + " 10 minecraft:stone hollow");
		server.runCommand("fill -8 " + (GROUND + 7) + " -10 8 " + (GROUND + 7) + " 10 minecraft:sea_lantern");
		CockpitGalleryClientGameTest.place(server, BASE_SEAT, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE);
		context.waitTicks(5);
		sit(context, server, BASE_SEAT, 0.0F);
		thirdPerson(context);
		View free = settledView(context);
		log("base couverte, salle libre derrière le poste : " + free.describe());
		expect(free.vehicle(), "base couverte : la caméra orbitale doit viser le poste");
		expect(!free.box().contains(free.camera()), "base couverte : caméra dans le poste : " + free.describe());
		expect(!free.obstructed() && Math.abs(free.pivotDistance() - free.wanted()) <= 0.05,
			"base couverte : la caméra doit reculer jusqu'à sa distance voulue (segment libre) : " + free.describe());
		expect(!free.solid(), "base couverte : caméra dans un bloc plein");
		context.waitTicks(10);
		boolean halo = context.computeOnClient(minecraft -> CameraHalo.anyTarget());
		log("base couverte : halo allumé " + halo);
		expect(!halo, "base couverte : le poste fait partie de la cible, il ne doit pas allumer le halo de son pilote");
		Shots.take(context, "cockpit_camera_01_base_couverte");

		// Mur derrière le poste, à 3,5 blocs du centre : point voulu derrière, sous le plafond → recul vanilla devant le mur.
		server.runCommand("fill -7 " + GROUND + " 4 7 " + (GROUND + 6) + " 4 minecraft:stone");
		context.waitTicks(5);
		View wall = settledView(context);
		log("base couverte, mur derrière le poste : " + wall.describe());
		expect(wall.obstructed() && !wall.accepted(), "mur derrière le poste : segment obstrué et point voulu refusé attendus : " + wall.describe());
		expect(!wall.box().contains(wall.camera()) && wall.camera().z > wall.box().maxZ && wall.camera().z < 4.0,
			"mur derrière le poste : la caméra doit se tenir entre le poste et le mur : " + wall.describe());
		expect(!wall.solid(), "mur derrière le poste : caméra dans un bloc plein");
		Shots.take(context, "cockpit_camera_02_mur_derriere");

		// Caméra vanilla (réglage camera.mode = vanilla) : son recul part de l'œil, dans la verrière ; il ne bute plus sur le poste.
		context.runOnClient(minecraft -> CameraSettings.setMode(CameraSettings.Mode.VANILLA));
		context.waitTicks(5);
		double vanilla = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().position()
			.distanceTo(minecraft.player.getEyePosition(1.0F)));
		log(String.format(Locale.ROOT, "base couverte, caméra vanilla : à %.3f bloc de l'œil", vanilla));
		expect(vanilla > 2.0, "caméra vanilla : elle doit reculer hors du poste jusqu'au mur, à " + vanilla + " bloc de l'œil");
		context.runOnClient(minecraft -> CameraSettings.setMode(CameraSettings.Mode.ORBIT));
		server.runCommand("fill -7 " + GROUND + " 4 7 " + (GROUND + 6) + " 4 minecraft:air");
		stand(context, server);
	}

	// --- Orientations au sol ------------------------------------------------------------------------

	/**
	 * Debout (NORTH_UP), couché sur le dos (UP_NORTH : nez au ciel, dos au sol), à l'envers (NORTH_DOWN), sur le flanc
	 * (NORTH_EAST), chacun posé au sol, sa boîte reposant sur le terrain. Regard du joueur au nord, 30° vers le bas.
	 */
	private static void orientations(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		ShapeOrientation[] orientations = {ShapeOrientation.NORTH_UP, ShapeOrientation.UP_NORTH, ShapeOrientation.NORTH_DOWN,
			ShapeOrientation.NORTH_EAST};
		String[] names = {"debout", "couche_dos", "envers", "flanc"};
		server.runCommand("tp @a " + (ROW.getX() + 12.5) + " " + GROUND + " 14.5 180 10");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		List<String> failures = new ArrayList<>();
		for (int i = 0; i < orientations.length; i++) {
			ShapeOrientation orientation = orientations[i];
			int[] bounds = CockpitGalleryClientGameTest.cockpit().spec().footprint().bounds(orientation);
			// Boîte posée sur le terrain : sa case la plus basse au niveau du sol.
			BlockPos seat = new BlockPos(ROW.getX() + 8 * i, GROUND - bounds[1], ROW.getZ());
			CockpitGalleryClientGameTest.place(server, seat, orientation, BuildStage.COMPLETE);
			context.waitTicks(5);
			sit(context, server, seat, LOOK_PITCH);
			thirdPerson(context);
			View view = settledView(context);
			double alignment = view.forward().dot(view.look());
			log(orientation.getSerializedName() + " (" + names[i] + ") : " + view.describe());
			String where = orientation.getSerializedName() + " (" + names[i] + ")";
			if (!view.vehicle()) {
				failures.add(where + " : la caméra orbitale doit viser le poste");
			}
			if (view.up().y < 0.7 || view.roll()) {
				failures.add(String.format(Locale.ROOT, "%s : caméra retournée ou penchée (haut y = %.3f, roulis %s)", where, view.up().y, view.roll()));
			}
			if (alignment < 0.95) {
				failures.add(String.format(Locale.ROOT, "%s : la caméra ne regarde pas dans le sens du joueur (avant·regard %.3f)", where, alignment));
			}
			if (view.camera().y <= GROUND || view.solid() || view.box().contains(view.camera())) {
				failures.add(where + " : caméra sous le sol, dans un bloc plein ou dans le poste : " + view.camera());
			}
			Shots.take(context, "cockpit_camera_0" + (3 + i) + "_" + names[i]);
			stand(context, server);
		}
		expect(failures.isEmpty(), "orientations au sol : " + String.join(" ; ", failures));
	}

	// --- Outils ----------------------------------------------------------------------------------------

	/**
	 * Le joueur de test s'assoit au poste {@code seat} (clic droit validé côté serveur), puis la monture arrive au client ; regard au
	 * nord (le cap des postes debout), {@code pitch} degrés vers le bas.
	 */
	private static void sit(ClientGameTestContext context, TestServerContext server, BlockPos seat, float pitch) {
		// Délai de remontée après une descente (WorldSeats), compté par joueur en ticks du serveur, d'un monde de test à l'autre.
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			BlockState state = s.overworld().getBlockState(seat);
			AABB box = ControlSeat.of(state).occupantBox(seat, state);
			// À côté du poste, sur le sol (le poste couché ou sur le flanc occupe d'autres cases que le poste debout).
			player.snapTo(box.minX - 1.5, GROUND, box.getCenter().z, -90.0F, 0.0F);
			CockpitGalleryClientGameTest.sit(s.overworld(), player, seat);
		});
		context.waitFor(minecraft -> ClientSeat.worldSeat() != null, 100);
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(LOOK_YAW);
			minecraft.player.setXRot(pitch);
		});
		log("assis au poste " + pos(seat));
	}

	/** Première personne, descente du poste. */
	private static void stand(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().stopRiding());
		context.waitFor(minecraft -> ClientSeat.worldSeat() == null, 40);
	}

	private static void thirdPerson(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			OrbitCamera.resetOffsets();
			minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK);
		});
		context.waitTicks(5);
	}

	private static View settledView(ClientGameTestContext context) {
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(3);
		return context.computeOnClient(CockpitCameraClientGameTest::view);
	}

	private static View view(Minecraft minecraft) {
		Camera camera = minecraft.gameRenderer.mainCamera();
		Vector3fc forward = camera.forwardVector();
		Vector3fc up = camera.upVector();
		BlockPos seat = ClientSeat.worldSeat() != null ? ClientSeat.worldSeat().seatPos() : BlockPos.ZERO;
		BlockState state = minecraft.level.getBlockState(seat);
		ControlSeat control = ControlSeat.of(state);
		AABB box = control != null ? control.occupantBox(seat, state) : new AABB(seat);
		return new View(camera.position(), new Vec3(forward.x(), forward.y(), forward.z()), new Vec3(up.x(), up.y(), up.z()),
			minecraft.player.getViewVector(1.0F), new Vec3(OrbitCamera.pivotX(), OrbitCamera.pivotY(), OrbitCamera.pivotZ()), box,
			OrbitCamera.wantedDistance(), OrbitCamera.isVehicle(), OrbitCamera.obstructed(), OrbitCamera.wantedAccepted(), OrbitCamera.hasRoll(),
			minecraft.level.getBlockState(camera.blockPosition()).isSolidRender());
	}

	/** Réglages de la caméra aux défauts (fichier compris), décalages d'orbite nuls, première personne. */
	private static void restoreDefaults(Minecraft minecraft) {
		CameraSettings.setMode(CameraSettings.Mode.ORBIT);
		CameraSettings.setSmoothing(1.0);
		CameraSettings.setFootDistance(OrbitLimits.FOOT_DEFAULT);
		CameraSettings.setVehicleZoom(1.0);
		CameraSettings.setHalo(true);
		CameraSettings.setLevelHorizon(true);
		CameraSettings.flush();
		OrbitCamera.resetOffsets();
		minecraft.options.setCameraType(CameraType.FIRST_PERSON);
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void log(String message) {
		SpaceCraft.LOGGER.info("[CockpitCameraTest] {}", message);
	}
}
