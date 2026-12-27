package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.camera.OrbitLimits;
import com.spacecraft.client.camera.CameraSettings;
import com.spacecraft.client.ClientSettings;
import com.spacecraft.client.camera.CameraHalo;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.camera.OrbitReticleHud;
import com.spacecraft.client.hud.GpsHudElement;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.network.ClientLatencySimulator;
import com.spacecraft.client.ship.ClientShipPrediction;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.space.SpaceDimensions;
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
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Caméra orbitale à la troisième personne ({@code docs/CAMERA_DESIGN.md}, critères d'acceptation), captures {@code camera_*}
 * dans build/run/clientGameTest/screenshots :
 * <ul>
 *   <li>A — à pied, décalages nuls : la caméra du mod est celle de vanilla (4 blocs derrière l'œil, dans l'axe du regard), vue de
 *       face comprise (critère 2) ; réglage {@code camera.mode = vanilla} : la caméra orbitale n'agit plus (critère 9) ;</li>
 *   <li>G — assis au poste d'un petit vaisseau : vue extérieure, hors de l'AABB du vaisseau, à la distance par défaut de sa taille,
 *       le vaisseau entre la caméra et son centre (critère 1) ; repli vanilla au poste ;</li>
 *   <li>H — entrée en troisième personne : recul progressif ; vol prédit sous latence simulée, poussée constante : la caméra
 *       n'ajoute aucune saccade au vaisseau ; recalage forcé de 3 blocs côté serveur : le vaisseau saute, la caméra glisse
 *       (critère 3) ;</li>
 *   <li>F — collisions (critère 6) : caméra voulue dans une colline → ramenée devant, jamais dans un bloc plein ; derrière un mur à
 *       l'air libre → distance voulue (le halo montre le joueur) ; poche de grotte voisine → recul vanilla, caméra dans le tunnel
 *       du joueur ; intérieur d'un vaisseau étranger → devant sa coque ;</li>
 *   <li>B, C, D — entrées Alt (critère 4) : au poste, Alt + souris tourne la caméra sans faire tourner le vaisseau ; à pied, Alt +
 *       souris ne tourne pas le joueur, Alt + molette zoome sans changer d'emplacement (zoom mémorisé dans le fichier), sans Alt ou
 *       à la première personne la molette change d'emplacement ; Alt + clic molette recentre sans choisir le bloc visé ;</li>
 *   <li>lot 6 — réticule projeté au centre de l'écran à pied (ψ = θ = 0), dessiné au poste ; auditeur des sons au pivot (œil à
 *       pied, centre du vaisseau au poste), à la caméra en mode vanilla ; distances GPS depuis l'œil ;</li>
 *   <li>I — coût (critère 8), en régime établi (après préchauffage du JIT) : mise à jour de la caméra en médiane ≤ 20 µs et au plus
 *       ≤ 200 µs sur 256 images, moins de 1 Ko alloué par image dans la mise à jour, au poste et à pied ;</li>
 *   <li>corrections après revue : poste dans une cabine fermée d'un vaisseau allongé (9 × 5 × 21), en passant en F5 assis et en
 *       s'asseyant déjà en F5 : la caméra n'est jamais dans l'AABB du vaisseau ; galerie 1 × 2 à 10 blocs sous les pieds, recul porté
 *       à 16 blocs : la caméra ne passe jamais sous la surface ; salle fermée du vaisseau porteur : recul vanilla ; ψ ramené au court
 *       chemin ; halo inactif en mode vanilla ; fichier illisible jamais écrasé ; lissage plancher ; touche d'orbite sur le clic
 *       molette ; sons globaux près de l'auditeur.</li>
 * </ul>
 * L'état de la caméra (réglages, décalages) est remis aux défauts à la fin, même en cas d'échec : les autres tests en dépendent.
 */
public class CameraOrbitClientGameTest implements FabricClientGameTest {
	/** Latence simulée de chaque sens (ticks) pour le vol prédit : 100 ms. */
	private static final int LATENCY = 2;

	/** Instantané de la caméra principale et de l'œil du joueur, côté client. */
	private record View(Vec3 camera, Vector3f forward, Vec3 eye, Vec3 look, boolean orbit) {
		double eyeDistance() {
			return camera.distanceTo(eye);
		}

		double alignment() {
			return forward.x * look.x + forward.y * look.y + forward.z * look.z;
		}
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			restoreDefaults(minecraft);
		});
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			onFoot(context, server, world);
			reticleAndListener(context);
			vehicle(context, server, world);
			vehicleOrbit(context, server);
			predictedFlight(context, server);
			dismount(context);
			altInputs(context, server, world);
			collisions(context, server, world);
			closedCabin(context, server, world);
			gallery(context, server, world);
			carrierRoom(context, server, world);
			psiShortestPath(context, server, world);
			reviewChecks(context, server, world);
			spaceRule(context, server);
		} finally {
			context.getInput().releaseKey(options -> options.keyUp);
			context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
			context.runOnClient(minecraft -> {
				ClientLatencySimulator.setDelayTicks(0);
				restoreDefaults(minecraft);
			});
		}
	}

	// --- A : à pied ------------------------------------------------------------------------------------

	/** Critère 2 : ψ = θ = 0 → 4 blocs derrière l'œil, avant = regard ; vue de face comme vanilla ; repli vanilla. */
	private static void onFoot(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("tp @a 0.5 -60 0.5 30 12");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		View orbit = settledView(context);
		log("à pied, vue de dos : " + describe(orbit));
		expect(orbit.orbit(), "la caméra orbitale doit être active à la troisième personne");
		expect(Math.abs(orbit.eyeDistance() - 4.0) <= 0.05, "distance caméra–œil à pied : " + orbit.eyeDistance());
		expect(orbit.alignment() > 0.999, "avant de la caméra · regard : " + orbit.alignment());
		Shots.take(context, "camera_01_a_pied_dos");

		setMode(context, CameraSettings.Mode.VANILLA);
		View vanilla = settledView(context);
		log("à pied, vue de dos vanilla : " + describe(vanilla));
		expect(!vanilla.orbit(), "réglage vanilla : la caméra orbitale doit être inactive");
		expect(vanilla.camera().distanceTo(orbit.camera()) <= 0.05, "caméra du mod ≠ vanilla à pied : " + vanilla.camera() + " / " + orbit.camera());

		setCamera(context, CameraType.THIRD_PERSON_FRONT);
		View vanillaFront = settledView(context);
		setMode(context, CameraSettings.Mode.ORBIT);
		View orbitFront = settledView(context);
		log("à pied, vue de face : mod " + describe(orbitFront) + " ; vanilla " + describe(vanillaFront));
		expect(orbitFront.orbit(), "vue de face : la caméra orbitale doit être active");
		expect(orbitFront.camera().distanceTo(vanillaFront.camera()) <= 0.05, "vue de face ≠ vanilla : " + orbitFront.camera() + " / "
			+ vanillaFront.camera());
		double frontAlignment = orbitFront.forward().dot(vanillaFront.forward());
		expect(frontAlignment > 0.999, "orientation de la vue de face ≠ vanilla : " + frontAlignment);
		Shots.take(context, "camera_02_a_pied_face");
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
		expect(!context.computeOnClient(minecraft -> OrbitCamera.isActive()), "première personne : la caméra orbitale doit être inactive");
	}

	// --- Lot 6 : réticule, écoute, GPS -------------------------------------------------------------------

	/** À pied, ψ = θ = 0 : réticule au centre, écoute à l'œil (pivot), distances GPS depuis l'œil ; mode vanilla : écoute à la caméra. */
	private static void reticleAndListener(ClientGameTestContext context) {
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		settledView(context);
		context.waitTicks(2);
		String error = context.computeOnClient(minecraft -> {
			if (OrbitReticleHud.drawn == 0) {
				return "réticule jamais dessiné";
			}
			double cx = OrbitReticleHud.lastGuiWidth / 2.0;
			double cy = OrbitReticleHud.lastGuiHeight / 2.0;
			if (Math.abs(OrbitReticleHud.lastX - cx) > 1.0 || Math.abs(OrbitReticleHud.lastY - cy) > 1.0) {
				return "réticule hors du centre : (" + OrbitReticleHud.lastX + ", " + OrbitReticleHud.lastY + ") pour (" + cx + ", " + cy + ")";
			}
			Vec3 eye = minecraft.player.getEyePosition(1.0F);
			Vec3 listener = minecraft.getSoundManager().getListenerTransform().position();
			if (listener.distanceTo(eye) > 1.0e-3) {
				return "écoute " + listener + " ≠ œil " + eye;
			}
			if (GpsHudElement.distanceOrigin(minecraft).distanceTo(eye) > 1.0e-6) {
				return "origine des distances GPS ≠ œil : " + GpsHudElement.distanceOrigin(minecraft);
			}
			return null;
		});
		log("réticule et écoute à pied : " + (error == null ? "réticule au centre, écoute et GPS à l'œil" : error));
		expect(error == null, error);
		setMode(context, CameraSettings.Mode.VANILLA);
		context.waitTicks(3);
		double vanillaGap = context.computeOnClient(minecraft ->
			minecraft.getSoundManager().getListenerTransform().position().distanceTo(minecraft.gameRenderer.mainCamera().position()));
		expect(vanillaGap < 1.0e-3, "mode vanilla : l'écoute doit rester à la caméra : écart " + vanillaGap);
		setMode(context, CameraSettings.Mode.ORBIT);
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
	}

	// --- G : vaisseau piloté ----------------------------------------------------------------------------

	/** Critère 1 : vue extérieure du vaisseau piloté ; repli vanilla au poste. */
	private static void vehicle(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("tp @a 0 -57 6 180 10");
		buildShip(server);
		context.waitTicks(5);
		server.runCommand("spacecraft ship assemble 0 -58 0");
		context.waitTicks(5);
		seat(server);
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		expect(context.computeOnClient(minecraft -> PilotView.isControlling()), "le joueur devrait être aux commandes");
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(3);
		String error = context.computeOnClient(CameraOrbitClientGameTest::exteriorViewError);
		expect(error == null, error);
		Shots.take(context, "camera_03_vaisseau_exterieur");
		// Lot 6 au poste : écoute au centre du vaisseau (pivot), réticule dessiné (axe du siège, 256 blocs devant).
		int drawnBefore = context.computeOnClient(minecraft -> OrbitReticleHud.drawn);
		context.waitTicks(2);
		String seated = context.computeOnClient(minecraft -> {
			Vec3 listener = minecraft.getSoundManager().getListenerTransform().position();
			Vec3 pivot = new Vec3(OrbitCamera.pivotX(), OrbitCamera.pivotY(), OrbitCamera.pivotZ());
			return listener.distanceTo(pivot) < 1.0e-3 ? null : "écoute " + listener + " ≠ pivot " + pivot;
		});
		expect(seated == null, seated);
		expect(context.computeOnClient(minecraft -> OrbitReticleHud.drawn) > drawnBefore, "réticule non dessiné au poste");

		// Repli vanilla : la caméra du mod n'agit plus, le recul vanilla s'arrête sur la coque derrière le poste (les cases du poste ne
		// l'arrêtent pas, COCKPIT_L_DESIGN lot 5).
		setMode(context, CameraSettings.Mode.VANILLA);
		context.waitTicks(3);
		double vanillaDistance = context.computeOnClient(minecraft -> {
			Camera camera = minecraft.gameRenderer.mainCamera();
			return OrbitCamera.isActive() ? Double.NaN : camera.position().distanceTo(PilotView.eyePosition(minecraft.player, 1.0F));
		});
		log(String.format(Locale.ROOT, "repli vanilla au poste : caméra à %.2f bloc de l'œil du siège", vanillaDistance));
		expect(!Double.isNaN(vanillaDistance), "réglage vanilla au poste : la caméra orbitale doit être inactive");
		// Plus de 0,9 bloc : sorti du poste (bloqué sur sa verrière, il resterait à 0) ; moins de 2 : arrêté sur la coque.
		expect(vanillaDistance > 0.9 && vanillaDistance < 2.0, "réglage vanilla au poste : recul vanilla attendu hors du poste et arrêté sur la coque : "
			+ vanillaDistance);
		setMode(context, CameraSettings.Mode.ORBIT);
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
	}

	// --- B : Alt + souris au poste -----------------------------------------------------------------------

	/** Critère 4, au poste : orbite tenue, la souris tourne la caméra (ψ, θ du véhicule) ; le vaisseau ne tourne pas. */
	private static void vehicleOrbit(ClientGameTestContext context, TestServerContext server) {
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTicks(5);
		primeMouse(context);
		double[] before = context.computeOnClient(minecraft -> new double[] {OrbitCamera.psiGoal(), OrbitCamera.thetaGoal()});
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		double spin = 0.0;
		for (int tick = 0; tick < 20; tick++) {
			if (tick < 5) {
				context.getInput().moveCursor(200, 40);
			}
			context.waitTick();
			spin = Math.max(spin, server.computeOnServer(minecraftServer ->
				ShipManager.get(minecraftServer.overworld()).ships().iterator().next().getAngularVelocity().length()));
		}
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		double[] after = context.computeOnClient(minecraft -> new double[] {OrbitCamera.psiGoal(), OrbitCamera.thetaGoal()});
		log(String.format(Locale.ROOT, "au poste, Alt + souris : ψ %.1f → %.1f°, θ %.1f → %.1f°, vitesse angulaire serveur au plus %.5f rad/s", before[0],
			after[0], before[1], after[1], spin));
		expect(Math.abs(after[0] - before[0] - 150.0) <= 1.5, "au poste, ψ devrait avoir tourné de 150° : " + (after[0] - before[0]));
		expect(Math.abs(after[1] - before[1] - 30.0) <= 0.3, "au poste, θ devrait avoir tourné de 30° : " + (after[1] - before[1]));
		expect(spin < 0.005, "Alt + souris ne doit pas faire tourner le vaisseau : ω = " + spin);
		cost(context, "au poste", 24);
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(3);
		Shots.take(context, "camera_07_poste_orbite");
		// Recentrage au poste : ψ = 0, θ = 12° (défauts du véhicule).
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_MIDDLE);
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		double[] recentred = context.computeOnClient(minecraft -> new double[] {OrbitCamera.psiGoal(), OrbitCamera.thetaGoal()});
		expect(recentred[0] == 0.0 && recentred[1] == OrbitCamera.VEHICLE_THETA, "recentrage au poste : ψ, θ = " + recentred[0] + ", " + recentred[1]);
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
	}

	// --- B, C, D : entrées Alt à pied -------------------------------------------------------------------

	/** Critère 4, à pied : Alt + souris, Alt + molette (et persistance), molette sans Alt, première personne, recentrage. */
	private static void altInputs(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("tp @a 20.5 -60 20.5 0 10");
		server.runCommand("clear @a");
		server.runCommand("give @a minecraft:diamond 3");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(0));
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTicks(5);

		// B. Souris : la caméra tourne, pas le joueur.
		primeMouse(context);
		float[] look = context.computeOnClient(minecraft -> new float[] {minecraft.player.getYRot(), minecraft.player.getXRot()});
		double[] before = context.computeOnClient(minecraft -> new double[] {OrbitCamera.psiGoal(), OrbitCamera.thetaGoal()});
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		for (int tick = 0; tick < 5; tick++) {
			context.getInput().moveCursor(200, 40);
			context.waitTick();
		}
		context.waitTick();
		float[] lookAfter = context.computeOnClient(minecraft -> new float[] {minecraft.player.getYRot(), minecraft.player.getXRot()});
		double[] after = context.computeOnClient(minecraft -> new double[] {OrbitCamera.psiGoal(), OrbitCamera.thetaGoal()});
		log(String.format(Locale.ROOT, "à pied, Alt + souris : regard (%.3f, %.3f) → (%.3f, %.3f), ψ %.1f → %.1f°, θ %.1f → %.1f°", look[0], look[1],
			lookAfter[0], lookAfter[1], before[0], after[0], before[1], after[1]));
		expect(Math.abs(lookAfter[0] - look[0]) <= 0.01 && Math.abs(lookAfter[1] - look[1]) <= 0.01, "Alt + souris a tourné le joueur");
		expect(Math.abs(after[0] - before[0] - 150.0) <= 1.5, "ψ devrait avoir tourné de 200·5·0,15 = 150° : " + (after[0] - before[0]));
		expect(Math.abs(after[1] - before[1] - 30.0) <= 0.3, "θ devrait avoir tourné de 40·5·0,15 = 30° : " + (after[1] - before[1]));
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(3);
		Shots.take(context, "camera_08_a_pied_orbite");

		// C. Molette, orbite tenue : zoom (4·1,15³), aucun changement d'emplacement, mémorisé dans le fichier.
		context.getInput().scroll(-3);
		context.waitTicks(2);
		int slot = context.computeOnClient(minecraft -> minecraft.player.getInventory().getSelectedSlot());
		double wanted = context.computeOnClient(minecraft -> OrbitCamera.wantedDistance());
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		log(String.format(Locale.ROOT, "Alt + molette (−3) : distance voulue %.3f (attendu %.3f), emplacement %d", wanted, 4.0 * Math.pow(1.15, 3.0), slot));
		expect(slot == 0, "Alt + molette a changé d'emplacement : " + slot);
		expect(Math.abs(wanted - 4.0 * Math.pow(1.15, 3.0)) <= 0.01 * 4.0 * Math.pow(1.15, 3.0), "distance voulue après Alt + molette : " + wanted);
		String saved = context.computeOnClient(minecraft -> {
			boolean pending = CameraSettings.savePending();
			CameraSettings.flush();
			try {
				return pending + " " + java.nio.file.Files.readString(ClientSettings.file());
			} catch (java.io.IOException e) {
				return "illisible : " + e;
			}
		});
		expect(saved.startsWith("true") && saved.contains("camera.foot.distance=6.08"), "zoom non mémorisé (écriture différée) : " + saved);

		// Zoom avant : la caméra glisse vers la nouvelle distance comme au zoom arrière, sans saut d'un cran à l'autre (une image
		// de test = un tick : un ressort de 12 rad/s ne couvre qu'une fraction de l'écart en 0,05 s), puis l'atteint. `settle()` rend
		// les ressorts rigides pendant quelques images : on attend qu'elles soient passées avant de zoomer.
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(6);
		double zoomFrom = context.computeOnClient(minecraft -> OrbitCamera.appliedDistance());
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		context.getInput().scroll(3);
		context.waitTick();
		double[] zoomIn = context.computeOnClient(minecraft -> new double[] {OrbitCamera.wantedDistance(), OrbitCamera.appliedDistance()});
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(6);
		double zoomSettled = context.computeOnClient(minecraft -> OrbitCamera.appliedDistance());
		context.getInput().scroll(-3);
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(6);
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		log(String.format(Locale.ROOT, "Alt + molette (+3) : distance %.3f → voulue %.3f, appliquée après une image %.3f, au repos %.3f",
			zoomFrom, zoomIn[0], zoomIn[1], zoomSettled));
		expect(Math.abs(zoomIn[0] - 4.0) <= 0.04, "distance voulue après le zoom avant : " + zoomIn[0]);
		expect(zoomIn[1] > zoomIn[0] + 0.2 * (zoomFrom - zoomIn[0]), "le zoom avant a sauté d'un coup au lieu de glisser : " + zoomIn[1]);
		expect(zoomIn[1] < zoomFrom, "le zoom avant n'a pas commencé : " + zoomIn[1]);
		expect(Math.abs(zoomSettled - zoomIn[0]) <= 0.01, "zoom avant non atteint au repos : " + zoomSettled);

		// Sans orbite : la molette change d'emplacement ; à la première personne, Alt + molette aussi.
		context.getInput().scroll(1);
		context.waitTicks(2);
		int scrolled = context.computeOnClient(minecraft -> minecraft.player.getInventory().getSelectedSlot());
		expect(scrolled != 0, "sans Alt, la molette doit changer d'emplacement");
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		context.waitTick();
		context.getInput().scroll(1);
		context.waitTicks(2);
		int firstPerson = context.computeOnClient(minecraft -> minecraft.player.getInventory().getSelectedSlot());
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		expect(firstPerson != scrolled, "à la première personne, Alt + molette doit changer d'emplacement");

		// D. Recentrage : orbite tenue + clic molette, regard sur l'herbe (en créatif, « choisir le bloc » mettrait de l'herbe en main).
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(0));
		server.runCommand("tp @a 20.5 -60 20.5 0 70");
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTicks(5);
		String held = context.computeOnClient(minecraft -> minecraft.player.getMainHandItem().toString());
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_MIDDLE);
		context.waitTick();
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		double[] recentred = context.computeOnClient(minecraft -> new double[] {OrbitCamera.psiGoal(), OrbitCamera.thetaGoal()});
		String heldAfter = context.computeOnClient(minecraft -> minecraft.player.getMainHandItem().toString());
		log("Alt + clic molette : ψ, θ = " + recentred[0] + ", " + recentred[1] + " ; main " + held + " → " + heldAfter);
		expect(recentred[0] == 0.0 && recentred[1] == 0.0, "le recentrage doit remettre ψ et θ à zéro : " + recentred[0] + ", " + recentred[1]);
		expect(held.equals(heldAfter), "Alt + clic molette a choisi le bloc visé : " + held + " → " + heldAfter);
		context.runOnClient(minecraft -> CameraSettings.setFootDistance(OrbitLimits.FOOT_DEFAULT));
		cost(context, "à pied", 24);
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
	}

	// --- I : coût ------------------------------------------------------------------------------------------

	/**
	 * Critère 8, en régime établi. Le harnais ne rend que quelques images par tick : au premier passage, la mise à jour n'a tourné
	 * que quelques centaines de fois et le JIT ne l'a pas encore optimisée (palier C1 profilé, ≈ 21 µs ; en jeu, de 60 à 240 images
	 * par seconde, la compilation C2 arrive en moins de deux minutes). D'où un préchauffage de {@code warmupRounds} séries de 256
	 * images, puis deux séries mesurées séparément : les durées sans la sonde d'allocations (deux appels à
	 * {@code ThreadMXBean#getCurrentThreadAllocatedBytes} par image, une dizaine de µs à eux seuls), puis les octets alloués par
	 * le thread de rendu dans la mise à jour, sonde active. Le {@code Vec3} de {@code Camera#setPosition}, écrit par le mixin
	 * après la mise à jour, n'est pas compté (vanilla en alloue un aussi).
	 */
	private static void cost(ClientGameTestContext context, String where, int warmupRounds) {
		cost(context, where, warmupRounds, 20.0);
	}

	/** Même mesure avec un autre budget médian (µs) : recul très long ({@link CameraTerrainClientGameTest}). */
	static void cost(ClientGameTestContext context, String where, int warmupRounds, double medianMicros) {
		OrbitCamera.Stats warm = null;
		for (int round = 0; round < warmupRounds; round++) {
			context.runOnClient(minecraft -> OrbitCamera.resetStats());
			context.waitFor(minecraft -> OrbitCamera.stats().frames() >= 256, 400);
			if (round == 0) {
				warm = context.computeOnClient(minecraft -> OrbitCamera.stats());
			}
		}
		context.runOnClient(minecraft -> OrbitCamera.resetStats());
		context.waitFor(minecraft -> OrbitCamera.stats().frames() >= 256, 400);
		OrbitCamera.Stats timing = context.computeOnClient(minecraft -> OrbitCamera.stats());
		context.runOnClient(minecraft -> OrbitCamera.probeAllocations(true));
		context.waitFor(minecraft -> OrbitCamera.stats().frames() >= 256, 400);
		OrbitCamera.Stats allocations = context.computeOnClient(minecraft -> {
			OrbitCamera.Stats measured = OrbitCamera.stats();
			OrbitCamera.probeAllocations(false);
			return measured;
		});
		int total = context.computeOnClient(minecraft -> OrbitCamera.framesWritten);
		log(String.format(Locale.ROOT, "coût %s : première série de préchauffage médiane %.1f µs (au plus %.1f) ; après %d séries de 256 images (%d "
			+ "mises à jour en tout) : %d images, médiane %.1f µs, au plus %.1f µs ; %.0f octets alloués par image (sonde active : médiane %.1f µs)",
			where, warm == null ? Double.NaN : warm.p50Nanos() / 1000.0, warm == null ? Double.NaN : warm.maxNanos() / 1000.0, warmupRounds, total,
			timing.frames(), timing.p50Nanos() / 1000.0, timing.maxNanos() / 1000.0, allocations.allocatedBytesPerFrame(),
			allocations.p50Nanos() / 1000.0));
		expect(timing.p50Nanos() <= medianMicros * 1000.0, "coût médian de la caméra " + where + " : " + timing.p50Nanos() / 1000.0 + " µs");
		expect(timing.maxNanos() <= 200_000L, "coût maximal de la caméra " + where + " : " + timing.maxNanos() / 1000.0 + " µs");
		expect(allocations.allocatedBytesPerFrame() <= 1024.0, "allocations de la caméra " + where + " : " + allocations.allocatedBytesPerFrame()
			+ " o/image");
	}

	// --- H : vol prédit et recalage forcé ---------------------------------------------------------------

	/**
	 * Critère 3 : sous {@value #LATENCY} ticks de latence simulée dans chaque sens (100 ms), poussée constante vers l'avant : l'à-coup
	 * de la caméra ne dépasse pas celui du centre affiché du vaisseau de plus de 0,02 bloc/tick². Puis la pose serveur est décalée
	 * de 3 blocs : le vaisseau prédit est recalé (saut de plus de 2 blocs), la caméra glisse (à-coup ≤ 0,5 bloc/tick²) et rejoint sa
	 * cible à moins de 0,1 bloc en 15 ticks au plus. L'écart pivot–cible est jugé par rapport à celui d'avant le saut : en accélération
	 * constante, le suiveur garde un léger retard stable (≈ 2·a/(λ·ω)). Trajectoires enregistrées image par image avec l'horloge du
	 * jeu, puis rééchantillonnées à chaque tick entier : dans le harnais, l'instant de la dernière image avant un tick varie, ce qui
	 * ferait paraître des à-coups à grande vitesse.
	 */
	private static void predictedFlight(ClientGameTestContext context, TestServerContext server) {
		expect(context.computeOnClient(minecraft -> PilotView.isControlling()), "le joueur devrait être aux commandes");
		// Entrée en troisième personne : le recul part de 35 % de la distance voulue et s'en approche sans la dépasser.
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTick();
		double[] entry = context.computeOnClient(minecraft -> new double[] {OrbitCamera.appliedDistance(), OrbitCamera.wantedDistance()});
		context.waitTicks(20);
		double settledEntry = context.computeOnClient(minecraft -> OrbitCamera.appliedDistance());
		log(String.format(Locale.ROOT, "entrée en troisième personne : recul %.2f puis %.2f (voulu %.2f)", entry[0], settledEntry, entry[1]));
		expect(entry[0] < 0.8 * entry[1], "le recul d'entrée doit partir près du véhicule : " + entry[0] + " / " + entry[1]);
		expect(settledEntry > 0.9 * entry[1] && settledEntry <= entry[1] + 1.0e-6, "le recul doit rejoindre la distance voulue : " + settledEntry);

		context.runOnClient(minecraft -> ClientLatencySimulator.setDelayTicks(LATENCY));
		context.waitTicks(40);
		expect(context.computeOnClient(minecraft -> {
			ShipEntity ship = PilotView.pilotedShip();
			return ship != null && ClientShipPrediction.isPredicting(ship.getId());
		}), "la prédiction devrait être active sous latence simulée : " + context.computeOnClient(minecraft -> ClientShipPrediction.stats()));
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(10);
		context.runOnClient(minecraft -> OrbitCamera.recordTrack(20000));
		context.waitTicks(30);
		PoseTrack ship = new PoseTrack();
		PoseTrack camera = new PoseTrack();
		List<Vector3d> steadyErrors = new ArrayList<>();
		resample(context.computeOnClient(minecraft -> OrbitCamera.recordedTrack()), ship, camera, steadyErrors);
		Vector3d reference = new Vector3d();
		for (int i = steadyErrors.size() - 5; i < steadyErrors.size(); i++) {
			reference.add(steadyErrors.get(i));
		}
		reference.div(5.0);
		double shipJerk = ship.maxJerk();
		double cameraJerk = camera.maxJerk();
		log(String.format(Locale.ROOT, "vol prédit (latence %d+%d ticks, poussée constante) : à-coup du centre %.4f, de la caméra %.4f bloc/tick² ; "
			+ "pas du centre %s ; pas de la caméra %s", LATENCY, LATENCY, shipJerk, cameraJerk, ship.steps(), camera.steps()));
		expect(cameraJerk <= shipJerk + 0.02, String.format(Locale.ROOT, "la caméra ajoute une saccade au vol prédit : %.4f > %.4f + 0,02",
			cameraJerk, shipJerk));

		// Recalage forcé : la pose serveur saute de 3 blocs sur le côté.
		server.runOnServer(minecraftServer -> {
			ShipEntity served = ShipManager.get(minecraftServer.overworld()).ships().iterator().next();
			served.setPose(new Vector3d(served.getTransform().position()).add(3.0, 0.0, 0.0), served.getTransform().rotation());
		});
		context.runOnClient(minecraft -> OrbitCamera.recordTrack(20000));
		context.waitTicks(30);
		PoseTrack shipJump = new PoseTrack();
		PoseTrack cameraJump = new PoseTrack();
		List<Vector3d> errors = new ArrayList<>();
		resample(context.computeOnClient(minecraft -> {
			double[] recorded = OrbitCamera.recordedTrack();
			OrbitCamera.recordTrack(0);
			return recorded;
		}), shipJump, cameraJump, errors);
		List<Double> gaps = new ArrayList<>();
		for (Vector3d error : errors) {
			gaps.add(Math.round(error.distance(reference) * 1000.0) / 1000.0);
		}
		context.getInput().releaseKey(options -> options.keyUp);
		double jumpShip = shipJump.maxJerk();
		double jumpCamera = cameraJump.maxJerk();
		int jumpIndex = largestStep(shipJump);
		int settledAfter = -1;
		for (int i = jumpIndex; i < gaps.size(); i++) {
			if (gaps.get(i) < 0.1) {
				settledAfter = i - jumpIndex;
				break;
			}
		}
		log(String.format(Locale.ROOT, "recalage forcé de 3 blocs : à-coup du centre %.3f, de la caméra %.3f bloc/tick² ; écart pivot–cible avant le "
			+ "saut %.3f bloc, puis écart à cet état par tick %s ; rejoint (< 0,1 bloc) %d tick(s) après le saut ; pas du centre %s ; pas de la caméra "
			+ "%s ; statistiques %s", jumpShip, jumpCamera, reference.length(), gaps, settledAfter, shipJump.steps(), cameraJump.steps(),
			context.computeOnClient(minecraft -> ClientShipPrediction.stats())));
		expect(jumpShip > 2.0, "le vaisseau prédit aurait dû sauter de plus de 2 blocs : à-coup " + jumpShip);
		expect(jumpCamera <= 0.5, "la caméra doit glisser au recalage : à-coup " + jumpCamera);
		expect(settledAfter >= 0 && settledAfter <= 15, "la caméra doit rejoindre sa cible en 15 ticks au plus : " + settledAfter);
		context.runOnClient(minecraft -> ClientLatencySimulator.setDelayTicks(0));
		ShipPredictionScenario.waitForRest(context, 200);
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
	}

	/**
	 * Trajectoire enregistrée par {@link OrbitCamera#recordTrack} (horloge, caméra, pivot voulu, pivot lissé par image),
	 * interpolée linéairement à chaque tick entier de l'horloge du jeu : centre visé, caméra et écart pivot − cible.
	 */
	private static void resample(double[] track, PoseTrack ship, PoseTrack camera, List<Vector3d> errors) {
		int stride = OrbitCamera.TRACK_STRIDE;
		int frames = track.length / stride;
		expect(frames >= 2, "trajectoire de la caméra non enregistrée");
		int j = 0;
		for (long tick = (long) Math.ceil(track[0]); tick <= (long) Math.floor(track[(frames - 1) * stride]); tick++) {
			while (j < frames - 2 && track[(j + 1) * stride] < tick) {
				j++;
			}
			int a = j * stride;
			int b = (j + 1) * stride;
			double span = track[b] - track[a];
			double f = span <= 1.0e-9 ? 1.0 : Math.clamp((tick - track[a]) / span, 0.0, 1.0);
			double[] v = new double[stride];
			for (int k = 1; k < stride; k++) {
				v[k] = track[a + k] + (track[b + k] - track[a + k]) * f;
			}
			camera.add(tick, new Vector3d(v[1], v[2], v[3]));
			ship.add(tick, new Vector3d(v[4], v[5], v[6]));
			errors.add(new Vector3d(v[7] - v[4], v[8] - v[5], v[9] - v[6]));
		}
	}

	/** Indice de l'échantillon qui suit le plus grand pas d'un tick (le saut du recalage). */
	private static int largestStep(PoseTrack track) {
		String[] steps = track.steps().split(" ");
		int best = 0;
		double largest = -1.0;
		for (int i = 0; i < steps.length; i++) {
			double step = Double.parseDouble(steps[i]);
			if (step > largest) {
				largest = step;
				best = i + 1;
			}
		}
		return best;
	}

	/**
	 * Vanilla ignore le premier déplacement du curseur après sa capture ({@code MouseHandler#onMove}, {@code ignoreFirstMove}) : un
	 * déplacement nul l'absorbe avant les mesures.
	 */
	private static void primeMouse(ClientGameTestContext context) {
		context.getInput().moveCursor(0, 0);
		context.waitTick();
	}

	/** Sortie du poste (touche s'accroupir). */
	private static void dismount(ClientGameTestContext context) {
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(3);
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitTicks(10);
		expect(!context.computeOnClient(minecraft -> PilotView.isPiloting()), "le joueur aurait dû quitter le poste");
	}

	// --- F : collisions ----------------------------------------------------------------------------------

	/** Critère 6, à pied, loin du vaisseau piloté (x ≥ 34) ; regard au sud, caméra au nord. */
	private static void collisions(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		// Zone chargée avant de construire (le vol prédit a emmené le joueur loin au nord).
		server.runCommand("tp @a 40.5 -60 40.5 0 0");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		// 1. Colline derrière le joueur : la caméra voulue (4 blocs au nord) est dans la pierre, elle avance jusqu'à sa face.
		server.runCommand("fill 34 -60 30 46 -50 38 minecraft:stone");
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		View hill = settledView(context);
		boolean hillSolid = cameraInSolidBlock(context);
		log("colline derrière le joueur : " + describe(hill) + ", bloc de la caméra plein " + hillSolid);
		expect(hill.orbit() && !hillSolid, "caméra dans un bloc plein de la colline");
		expect(hill.camera().z >= 39.0 && hill.eyeDistance() < 1.6, "caméra non ramenée devant la colline : " + hill.camera());
		Shots.take(context, "camera_04_colline");

		// 2. Mur d'un bloc, caméra derrière à l'air libre : elle ne bouge pas (le halo montre le joueur caché).
		server.runCommand("fill 34 -60 30 46 -50 38 minecraft:air");
		server.runCommand("fill 34 -60 38 46 -50 38 minecraft:stone");
		context.waitTicks(5);
		View wall = settledView(context);
		boolean[] wallRule = context.computeOnClient(minecraft -> new boolean[] {OrbitCamera.obstructed(), OrbitCamera.wantedAccepted()});
		log("derrière un mur, à l'air libre : " + describe(wall) + ", segment obstrué " + wallRule[0] + ", point voulu accepté " + wallRule[1]);
		expect(wallRule[0] && wallRule[1], "derrière un mur à l'air libre : segment obstrué et point voulu accepté attendus");
		expect(Math.abs(wall.eyeDistance() - 4.0) <= 0.05, "derrière un mur à l'air libre, la caméra doit garder sa distance : " + wall.eyeDistance());
		expect(!cameraInSolidBlock(context), "caméra dans un bloc plein derrière le mur");
		server.runCommand("fill 34 -60 38 46 -50 38 minecraft:air");

		// 3. Tunnel dans la roche, poche fermée voisine derrière un bloc de pierre : pas de vue de la grotte, recul vanilla.
		server.runCommand("fill 34 -60 26 46 -50 41 minecraft:stone");
		server.runCommand("fill 40 -60 37 40 -59 41 minecraft:air");
		server.runCommand("fill 39 -59 33 41 -57 35 minecraft:air");
		server.runCommand("tp @a 40.5 -60 38.5 0 0");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		View cave = settledView(context);
		boolean[] caveRule = context.computeOnClient(minecraft -> new boolean[] {OrbitCamera.obstructed(), OrbitCamera.wantedAccepted()});
		BlockPos caveBlock = BlockPos.containing(cave.camera());
		log("tunnel et poche voisine : " + describe(cave) + ", segment obstrué " + caveRule[0] + ", point voulu accepté " + caveRule[1]
			+ ", case de la caméra " + caveBlock);
		expect(caveRule[0] && !caveRule[1], "la poche fermée derrière le tunnel ne doit pas recevoir la caméra (sous la surface)");
		expect(caveBlock.getX() == 40 && caveBlock.getZ() >= 37 && caveBlock.getZ() <= 41 && caveBlock.getY() >= -60 && caveBlock.getY() <= -59,
			"la caméra doit rester dans le tunnel du joueur : " + caveBlock);
		expect(!cameraInSolidBlock(context), "caméra dans un bloc plein dans le tunnel");
		Shots.take(context, "camera_05_tunnel");
		server.runCommand("fill 34 -60 26 46 -50 41 minecraft:air");

		// 4. Vaisseau étranger creux derrière le joueur : la caméra voulue est dans sa cabine, elle s'arrête devant sa coque.
		server.runCommand("fill 60 -60 60 64 -56 64 spacecraft:light_armor_block hollow");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 60 -60 60");
		server.runCommand("tp @a 62.5 -60 66.5 0 0");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		View hull = settledView(context);
		// Coque réelle (le vaisseau posé peut avoir bougé d'une fraction de bloc) : rayon de l'œil vers l'arrière de la caméra.
		double hullDistance = context.computeOnClient(minecraft -> {
			Vec3 eye = minecraft.player.getEyePosition(1.0F);
			Vec3 back = eye.add(new Vec3(minecraft.gameRenderer.mainCamera().forwardVector()).scale(-4.0));
			return ShipManager.get(minecraft.level).raycast(eye, back).map(ShipRaycast.Hit::distance).orElse(Double.NaN);
		});
		log(String.format(Locale.ROOT, "vaisseau étranger derrière le joueur : %s, coque à %.3f bloc de l'œil", describe(hull), hullDistance));
		expect(Math.abs(hull.eyeDistance() - (hullDistance - 0.2)) <= 0.05, "la caméra doit s'arrêter 0,2 bloc devant la coque étrangère : "
			+ hull.eyeDistance() + " pour une coque à " + hullDistance);
		Shots.take(context, "camera_06_coque_etrangere");
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
	}

	// --- Corrections après revue ------------------------------------------------------------------------

	/**
	 * Bloquant 1 : poste dans la cabine fermée d'un vaisseau allongé (coque creuse 9 × 5 × 21, r ≈ 11,7, demi-longueur 10,5). Assis
	 * à la première personne puis F5 : aucune image avec la caméra dans l'AABB du vaisseau (la distance d'entrée part de d_min),
	 * puis distance par défaut. Debout dans la cabine en F5, puis assis : aucune image au volant dans l'AABB.
	 */
	private static void closedCabin(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("tp @a 104.5 -60 132.5 180 10");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		server.runCommand("fill 100 -60 100 108 -56 120 spacecraft:light_armor_block hollow");
		server.runCommand("setblock 104 -59 110 spacecraft:cockpit[orientation=north_up]");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 100 -60 100");
		context.waitTicks(5);
		Vec3 cockpit = new Vec3(104.5, -58.5, 110.5);
		seatNear(server, cockpit);
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		expect(context.computeOnClient(minecraft -> PilotView.isControlling()), "le joueur devrait être aux commandes dans la cabine fermée");
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
		context.runOnClient(minecraft -> OrbitCamera.recordTrack(20000));
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTicks(30);
		String entry = cabinFramesInside(context, cockpit, false);
		log("cabine fermée, F5 au poste : " + entry);
		expect(entry.startsWith("0 "), "caméra dans la cabine fermée en passant en F5 au poste : " + entry);
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(3);
		String error = context.computeOnClient(CameraOrbitClientGameTest::exteriorViewError);
		expect(error == null, "cabine fermée : " + error);
		Shots.take(context, "camera_09_cabine_fermee");

		// Debout dans la cabine en F5, puis assis : le ressort ne doit pas garder sa distance à pied (dans la cabine).
		dismount(context);
		context.waitTicks(5);
		context.runOnClient(minecraft -> OrbitCamera.recordTrack(20000));
		seatNear(server, cockpit);
		context.waitTicks(30);
		String seated = cabinFramesInside(context, cockpit, true);
		log("cabine fermée, assis déjà en F5 : " + seated);
		expect(seated.startsWith("0 "), "caméra dans la cabine fermée en s'asseyant déjà en F5 : " + seated);
		Shots.take(context, "camera_10_cabine_assis_en_f5");
		dismount(context);
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
	}

	/**
	 * Images de la trajectoire enregistrée (au volant seulement si {@code vehicleOnly}) dont la caméra est dans l'AABB du vaisseau le
	 * plus proche de {@code near} : « nombre / total, plus proche distance à l'AABB ».
	 */
	private static String cabinFramesInside(ClientGameTestContext context, Vec3 near, boolean vehicleOnly) {
		return context.computeOnClient(minecraft -> {
			double[] track = OrbitCamera.recordedTrack();
			OrbitCamera.recordTrack(0);
			ShipEntity ship = ShipManager.get(minecraft.level).nearest(near, 4.0).orElse(null);
			if (ship == null) {
				return "vaisseau introuvable";
			}
			AABB box = ship.getWorldBounds();
			int stride = OrbitCamera.TRACK_STRIDE;
			int inside = 0;
			int total = 0;
			double closest = Double.POSITIVE_INFINITY;
			for (int i = 0; i + stride <= track.length; i += stride) {
				if (vehicleOnly && track[i + 10] < 0.5) {
					continue;
				}
				total++;
				Vec3 camera = new Vec3(track[i + 1], track[i + 2], track[i + 3]);
				if (box.contains(camera)) {
					inside++;
				}
				closest = Math.min(closest, Math.sqrt(box.distanceToSqr(camera)));
			}
			return String.format(Locale.ROOT, "%d / %d images dans l'AABB %s, au plus près à %.2f bloc", inside, total, box, closest);
		});
	}

	/** Le joueur de test s'assoit au poste du vaisseau le plus proche de {@code near} (côté serveur). */
	private static void seatNear(TestServerContext server, Vec3 near) {
		String seated = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			ShipEntity ship = ShipManager.get(level).nearest(near, 4.0).orElse(null);
			if (ship == null) {
				return "vaisseau introuvable";
			}
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			return ship.trySeat(player, ship.seats().firstCockpit()) + " passager=" + (player.getVehicle() == ship);
		});
		log("installation au poste (" + near + ") : " + seated);
	}

	/**
	 * Bloquant 2 : galerie 1 × 2 à 10 blocs sous les pieds, dans un massif de pierre ; regard vers le haut (la caméra veut passer
	 * sous la surface), recul porté de 4 à 16 blocs par Alt + molette : aucune image avec la caméra sous la surface, donc jamais dans
	 * la galerie ; point voulu dans la galerie : refusé (sous la heightmap). Lissage nul demandé : plancher de 0,25.
	 */
	private static void gallery(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("tp @a 150.5 -60 168.5 0 0");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		server.runCommand("fill 140 -64 140 160 -50 160 minecraft:stone");
		server.runCommand("fill 141 -60 150 159 -59 150 minecraft:air");
		server.runCommand("tp @a 150.5 -49 150.5 -90 -60");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		context.runOnClient(minecraft -> {
			CameraSettings.setSmoothing(0.0);
			OrbitCamera.recordTrack(40000);
		});
		double smoothing = context.computeOnClient(minecraft -> CameraSettings.smoothing());
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTicks(5);
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		for (int notch = 0; notch < 12; notch++) {
			context.getInput().scroll(-1);
			context.waitTicks(2);
		}
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		context.waitTicks(20);
		String below = context.computeOnClient(minecraft -> {
			double[] track = OrbitCamera.recordedTrack();
			OrbitCamera.recordTrack(0);
			int stride = OrbitCamera.TRACK_STRIDE;
			int under = 0;
			int inGallery = 0;
			double lowest = Double.POSITIVE_INFINITY;
			for (int i = 0; i + stride <= track.length; i += stride) {
				double y = track[i + 2];
				lowest = Math.min(lowest, y);
				if (y < -49.0) {
					under++;
				}
				BlockPos cell = BlockPos.containing(track[i + 1], y, track[i + 3]);
				if (cell.getZ() == 150 && cell.getX() >= 141 && cell.getX() <= 159 && cell.getY() >= -60 && cell.getY() <= -59) {
					inGallery++;
				}
			}
			return String.format(Locale.ROOT, "%d image(s) sous la surface, %d dans la galerie, sur %d ; caméra au plus bas y = %.3f ; distance voulue "
				+ "%.2f", under, inGallery, track.length / stride, lowest, OrbitCamera.wantedDistance());
		});
		log("galerie sous les pieds, recul porté à 16 blocs : " + below + " ; lissage demandé 0 → " + smoothing);
		expect(below.startsWith("0 image(s) sous la surface, 0 dans la galerie"), "la caméra est passée sous la surface : " + below);
		expect(smoothing == 0.25, "lissage nul demandé : plancher de 0,25 attendu, obtenu " + smoothing);
		// Point voulu exactement dans la galerie (recul 13,4 : 11,6 blocs plus bas, 6,7 en arrière).
		context.runOnClient(minecraft -> CameraSettings.setFootDistance(13.4));
		View inside = settledView(context);
		boolean[] rule = context.computeOnClient(minecraft -> new boolean[] {OrbitCamera.obstructed(), OrbitCamera.wantedAccepted()});
		double[] wanted = context.computeOnClient(minecraft -> new double[] {OrbitCamera.pivotX() - OrbitCamera.forwardX() * OrbitCamera.wantedDistance(),
			OrbitCamera.pivotY() - OrbitCamera.forwardY() * OrbitCamera.wantedDistance(), OrbitCamera.pivotZ() - OrbitCamera.forwardZ() * OrbitCamera.wantedDistance()});
		BlockPos wantedCell = BlockPos.containing(wanted[0], wanted[1], wanted[2]);
		log("point voulu " + wantedCell + " (galerie) : " + describe(inside) + ", segment obstrué " + rule[0] + ", accepté " + rule[1]);
		expect(wantedCell.getZ() == 150 && wantedCell.getY() >= -60 && wantedCell.getY() <= -59, "le point voulu devrait être dans la galerie : "
			+ wantedCell);
		expect(rule[0] && !rule[1] && inside.camera().y >= -49.0, "point voulu dans la galerie : recul vanilla attendu, caméra " + inside.camera());
		Shots.take(context, "camera_11_galerie_refusee");
		context.runOnClient(minecraft -> {
			CameraSettings.setSmoothing(1.0);
			CameraSettings.setFootDistance(OrbitLimits.FOOT_DEFAULT);
		});
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
	}

	/**
	 * Bloquant 2 : salle fermée du vaisseau porteur. Coque creuse 9 × 5 × 9 coupée en deux salles par une cloison ; le joueur
	 * marche dans la salle ouest, regard à l'ouest : la caméra voulue est dans la salle est, derrière la cloison et sous le toit du
	 * porteur : refusée, recul vanilla devant la cloison.
	 */
	private static void carrierRoom(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("tp @a 204.5 -60 214.5 0 0");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		server.runCommand("fill 200 -60 200 208 -56 208 spacecraft:light_armor_block hollow");
		server.runCommand("fill 204 -59 201 204 -57 207 spacecraft:light_armor_block");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 200 -60 200");
		context.waitTicks(5);
		server.runCommand("tp @a 202.5 -59 204.5 90 0");
		context.waitTicks(15);
		world.getConnection().waitForChunksRender();
		expect(context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player)), "le joueur devrait marcher à bord du porteur");
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		View room = settledView(context);
		boolean[] rule = context.computeOnClient(minecraft -> new boolean[] {OrbitCamera.obstructed(), OrbitCamera.wantedAccepted()});
		log("salle fermée du porteur : " + describe(room) + ", segment obstrué " + rule[0] + ", accepté " + rule[1]);
		expect(rule[0] && !rule[1], "la salle fermée du porteur ne doit pas recevoir la caméra");
		expect(room.camera().x < 204.0, "la caméra doit rester dans la salle du joueur, devant la cloison : " + room.camera());
		Shots.take(context, "camera_12_salle_du_porteur");
		setCamera(context, CameraType.FIRST_PERSON);
		server.runCommand("tp @a 20.5 -60 20.5 0 10");
		context.waitTicks(10);
	}

	/**
	 * Important 4 : ψ à 360° près. Deux tours à la souris puis recentrage : la caméra ne bouge pas (pas de tours rejoués). Depuis
	 * ψ = 190°, recentrage par le court chemin (vers 360°, ψ croissant), jamais par −190°.
	 */
	private static void psiShortestPath(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("tp @a 20.5 -60 20.5 0 10");
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTicks(5);
		primeMouse(context);
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		for (int tick = 0; tick < 8; tick++) {
			context.getInput().moveCursor(600, 0);
			context.waitTick();
		}
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		context.waitTicks(20);
		Vec3 before = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().position());
		double turned = context.computeOnClient(minecraft -> OrbitCamera.psiGoal());
		recenterWithAlt(context);
		double moved = 0.0;
		for (int tick = 0; tick < 15; tick++) {
			context.waitTick();
			moved = Math.max(moved, context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().position()).distanceTo(before));
		}
		double goal = context.computeOnClient(minecraft -> OrbitCamera.psiGoal());
		log(String.format(Locale.ROOT, "deux tours (ψ voulu %.1f°) puis recentrage : ψ voulu %.1f°, caméra déplacée de %.3f bloc au plus", turned, goal, moved));
		expect(Math.abs(OrbitMathCheck.wrap(turned)) < 0.5 && Math.abs(goal - turned) < 0.5 && moved < 0.05,
			"deux tours puis recentrage : la caméra ne doit pas rejouer les tours (déplacée de " + moved + ")");

		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		context.getInput().moveCursor(190.0 / 0.15, 0);
		context.waitTick();
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		context.waitTicks(20);
		double start = context.computeOnClient(minecraft -> OrbitCamera.psi());
		recenterWithAlt(context);
		double previous = start;
		boolean monotonic = true;
		for (int tick = 0; tick < 20; tick++) {
			context.waitTick();
			double value = context.computeOnClient(minecraft -> OrbitCamera.psi());
			monotonic &= value >= previous - 1.0e-6;
			previous = value;
		}
		log(String.format(Locale.ROOT, "recentrage depuis ψ = %.1f° : ψ final %.1f°, croissant %s", start, previous, monotonic));
		expect(monotonic && Math.abs(previous - start - 170.0) < 1.0, "recentrage depuis 190° : court chemin (+170°) attendu, de " + start + " à "
			+ previous);
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
	}

	private static void recenterWithAlt(ClientGameTestContext context) {
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_MIDDLE);
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
	}

	/** Angle ramené dans [−180 ; 180[ (vérifications du test). */
	private static final class OrbitMathCheck {
		static double wrap(double degrees) {
			return com.spacecraft.camera.OrbitMath.wrapDegrees(degrees);
		}
	}

	/**
	 * Importants et mineurs testables : halo inactif en mode vanilla (3), fichier de réglages illisible jamais écrasé (6), touche
	 * d'orbite réassignée au clic molette sans recentrage (9), sons globaux placés près de l'auditeur (11).
	 */
	private static void reviewChecks(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("tp @a 20.5 -60 20.5 0 10");
		context.waitTicks(5);
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		context.waitTicks(5);

		// 11. Son global (apparition du Wither, loin) : joué à 2 blocs de l'auditeur (l'œil, pivot à pied), pas de la caméra.
		List<Vec3> sounds = new ArrayList<>();
		net.minecraft.client.sounds.SoundEventListener listener = (sound, event, range) -> sounds.add(new Vec3(sound.getX(), sound.getY(),
			sound.getZ()));
		context.runOnClient(minecraft -> {
			minecraft.getSoundManager().addListener(listener);
			minecraft.level.globalLevelEvent(1023, new BlockPos(20, -60, 400), 0);
		});
		context.waitTicks(2);
		double[] gaps = context.computeOnClient(minecraft -> {
			minecraft.getSoundManager().removeListener(listener);
			if (sounds.isEmpty()) {
				return new double[] {Double.NaN, Double.NaN};
			}
			Vec3 at = sounds.getFirst();
			return new double[] {at.distanceTo(OrbitCamera.listenerPosition()), at.distanceTo(minecraft.gameRenderer.mainCamera().position())};
		});
		log(String.format(Locale.ROOT, "son global : à %.3f bloc de l'auditeur, %.3f de la caméra", gaps[0], gaps[1]));
		expect(Math.abs(gaps[0] - 2.0) < 0.05 && gaps[1] > 2.5, "son global : attendu à 2 blocs de l'auditeur (pivot), loin de la caméra");

		// 3. Mode vanilla : le halo ne calcule plus rien.
		long haloBefore = context.computeOnClient(minecraft -> CameraHalo.stats().evaluatedTicks());
		context.waitTicks(5);
		long haloOrbit = context.computeOnClient(minecraft -> CameraHalo.stats().evaluatedTicks()) - haloBefore;
		setMode(context, CameraSettings.Mode.VANILLA);
		context.waitTicks(2);
		long vanillaBefore = context.computeOnClient(minecraft -> CameraHalo.stats().evaluatedTicks());
		context.waitTicks(10);
		long haloVanilla = context.computeOnClient(minecraft -> CameraHalo.stats().evaluatedTicks()) - vanillaBefore;
		setMode(context, CameraSettings.Mode.ORBIT);
		log("halo : " + haloOrbit + " tick(s) évalué(s) en 5 avec la caméra du mod, " + haloVanilla + " en 10 en mode vanilla");
		expect(haloOrbit > 0 && haloVanilla == 0, "le halo doit tourner avec la caméra du mod seulement");

		// 6. Fichier présent mais illisible : jamais réécrit (les clés illisibles seraient perdues).
		String kept = context.computeOnClient(minecraft -> {
			java.nio.file.Path file = ClientSettings.file();
			try {
				String saved = java.nio.file.Files.exists(file) ? java.nio.file.Files.readString(file) : null;
				java.nio.file.Files.writeString(file, "camera.mode=vanilla\nhudHidden=\\uZZZZ\n");
				boolean written = ClientSettings.write(java.util.Map.of("camera.mode", "orbit"));
				String after = java.nio.file.Files.readString(file);
				if (saved != null) {
					java.nio.file.Files.writeString(file, saved);
				} else {
					java.nio.file.Files.delete(file);
				}
				return written + " " + after.contains("\\uZZZZ");
			} catch (java.io.IOException e) {
				return "erreur " + e;
			}
		});
		log("fichier de réglages illisible : écrit, garde le contenu = " + kept);
		expect("false true".equals(kept), "un fichier de réglages illisible ne doit pas être écrasé : " + kept);

		// 9. Touche d'orbite réassignée au clic molette : appuyer ne recentre pas (chaque appui recentrerait).
		primeMouse(context);
		context.getInput().holdKey(ModKeyMappings.CAMERA_ORBIT);
		context.getInput().moveCursor(200, 0);
		context.waitTick();
		context.getInput().releaseKey(ModKeyMappings.CAMERA_ORBIT);
		double offset = context.computeOnClient(minecraft -> OrbitCamera.psiGoal());
		context.runOnClient(minecraft -> {
			ModKeyMappings.CAMERA_ORBIT.setKey(com.mojang.blaze3d.platform.InputConstants.Type.MOUSE.getOrCreate(GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
			net.minecraft.client.KeyMapping.resetMapping();
		});
		boolean shared = context.computeOnClient(minecraft -> ModKeyMappings.orbitIsPickKey(minecraft.options));
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_MIDDLE);
		context.waitTick();
		double afterPress = context.computeOnClient(minecraft -> OrbitCamera.psiGoal());
		context.runOnClient(minecraft -> {
			ModKeyMappings.CAMERA_ORBIT.setKey(ModKeyMappings.CAMERA_ORBIT.getDefaultKey());
			net.minecraft.client.KeyMapping.resetMapping();
		});
		log("touche d'orbite sur le clic molette : partagée " + shared + ", ψ voulu " + offset + " → " + afterPress);
		expect(shared && afterPress == offset, "touche d'orbite sur le clic molette : pas de recentrage attendu (" + offset + " → " + afterPress + ")");
		setCamera(context, CameraType.FIRST_PERSON);
		context.waitTicks(2);
	}

	/**
	 * Bloquant 2, sans ciel (espace) : un mur d'une épaisseur entre la caméra et le joueur, caméra dans le vide → point voulu accepté
	 * (5 rayons d'axe sur 6 dans le vide), distance gardée ; la même caméra enfermée dans une cavité de pierre → refusée, recul
	 * vanilla devant le mur.
	 */
	private static void spaceRule(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		context.waitTicks(10);
		server.runCommand("execute in spacecraft:space run tp @a 0.5 75 0.5 0 0");
		context.runOnClient(minecraft -> OrbitCamera.resetOffsets());
		context.waitTicks(10);
		// Vide autour du point voulu au-delà de la portée des rayons d'axe (16 blocs) : pas d'astéroïde généré dans la zone.
		server.runCommand("execute in spacecraft:space run fill -17 59 -21 18 76 13 minecraft:air");
		server.runCommand("execute in spacecraft:space run fill -17 77 -21 18 94 13 minecraft:air");
		server.runCommand("execute in spacecraft:space run fill -3 73 -2 3 79 -2 minecraft:stone");
		context.waitTicks(5);
		setCamera(context, CameraType.THIRD_PERSON_BACK);
		View open = settledView(context);
		boolean[] openRule = context.computeOnClient(minecraft -> new boolean[] {OrbitCamera.obstructed(), OrbitCamera.wantedAccepted()});
		log("espace, derrière un mur, caméra dans le vide : " + describe(open) + ", segment obstrué " + openRule[0] + ", accepté " + openRule[1]);
		expect(openRule[0] && openRule[1] && Math.abs(open.eyeDistance() - 4.0) <= 0.05, "espace : caméra dans le vide derrière un mur acceptée, "
			+ "distance gardée attendue : " + open.eyeDistance());
		// Cavité fermée autour du point voulu (côté nord du mur) : refusée.
		server.runCommand("execute in spacecraft:space run fill -3 72 -7 3 80 -2 minecraft:stone hollow");
		context.waitTicks(5);
		View closed = settledView(context);
		boolean[] closedRule = context.computeOnClient(minecraft -> new boolean[] {OrbitCamera.obstructed(), OrbitCamera.wantedAccepted()});
		log("espace, caméra voulue dans une cavité fermée : " + describe(closed) + ", segment obstrué " + closedRule[0] + ", accepté "
			+ closedRule[1]);
		expect(closedRule[0] && !closedRule[1] && closed.camera().z > -1.0, "espace : cavité fermée refusée, recul vanilla attendu : "
			+ closed.camera());
		setCamera(context, CameraType.FIRST_PERSON);
		server.runCommand("execute in minecraft:overworld run tp @a 20.5 -60 20.5 0 10");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == net.minecraft.world.level.Level.OVERWORLD, 600);
		context.waitTicks(10);
	}

	/** Le bloc qui contient la caméra principale est-il plein (rendu opaque) ? */
	private static boolean cameraInSolidBlock(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> minecraft.level.getBlockState(minecraft.gameRenderer.mainCamera().blockPosition()).isSolidRender());
	}

	/** Null si la vue extérieure respecte le critère 1, sinon le défaut constaté. */
	private static @Nullable String exteriorViewError(Minecraft minecraft) {
		ShipEntity ship = PilotView.pilotedShip();
		if (ship == null) {
			return "vaisseau piloté introuvable";
		}
		if (!OrbitCamera.isActive() || !OrbitCamera.isVehicle() || OrbitCamera.targetShipId() != ship.getId()) {
			return "la caméra orbitale doit viser le vaisseau piloté : active=" + OrbitCamera.isActive() + " véhicule=" + OrbitCamera.isVehicle();
		}
		Camera camera = minecraft.gameRenderer.mainCamera();
		Vec3 position = camera.position();
		AABB bounds = ship.getWorldBounds();
		Vec3 center = new Vec3(OrbitCamera.targetX(), OrbitCamera.targetY(), OrbitCamera.targetZ());
		double r = OrbitCamera.targetRadius();
		double distance = position.distanceTo(center);
		double min = OrbitLimits.vehicleMin(r);
		double def = OrbitLimits.vehicleDefault(r);
		double max = OrbitLimits.vehicleMax(r);
		ShipRaycast.Hit hit = ShipRaycast.clip(ship, position, center);
		log(String.format(Locale.ROOT, "vaisseau piloté : rayon %.2f, distance au centre %.2f (min %.2f, défaut %.2f, max %.2f), caméra %s, AABB %s, "
			+ "rayon caméra→centre %s", r, distance, min, def, max, position, bounds, hit == null ? "sans impact" : "touche " + hit.localPos()));
		if (bounds.contains(position)) {
			return "caméra dans l'AABB du vaisseau : " + position + " / " + bounds;
		}
		if (distance < min - 1.0e-3 || distance > max + 1.0e-3 || Math.abs(distance - def) > 0.05 * def) {
			return String.format(Locale.ROOT, "distance au centre %.2f hors de [%.2f ; %.2f] ou ≠ défaut %.2f ±5 %%", distance, min, max, def);
		}
		if (hit == null) {
			return "le rayon caméra→centre devrait toucher la coque";
		}
		return null;
	}

	/** Petit vaisseau de pilotage ({@code ShipPilotClientGameTest}) : plancher 3×5, poste au nord, 6 propulseurs, gyroscope, batterie. */
	private static void buildShip(TestServerContext server) {
		server.runCommand("fill -1 -58 -2 1 -58 2 spacecraft:heavy_armor_block");
		server.runCommand("setblock 0 -57 -2 spacecraft:cockpit[orientation=north_up]");
		server.runCommand("setblock 0 -57 2 spacecraft:atmospheric_thruster[orientation=south_up]");
		server.runCommand("setblock -1 -57 -2 spacecraft:atmospheric_thruster[orientation=north_up]");
		// Propulseur du bas de 1×1×2 (fiche 07) : dos (case principale) au-dessus du plancher, ventilateur à la place du plancher
		// central, en 0 -58 0 (garde au sol d'un bloc de plus que l'ancien d'une case, en 0 -59 0).
		server.runCommand("setblock 0 -58 0 air");
		server.runCommand("setblock 0 -57 0 spacecraft:atmospheric_thruster[orientation=down_north]");
		server.runCommand("setblock 0 -56 0 spacecraft:atmospheric_thruster[orientation=up_north]");
		server.runCommand("setblock -2 -58 0 spacecraft:atmospheric_thruster[orientation=west_up]");
		server.runCommand("setblock 2 -58 0 spacecraft:atmospheric_thruster[orientation=east_up]");
		server.runCommand("setblock -1 -57 0 spacecraft:gyroscope");
		server.runCommand("setblock 1 -57 0 spacecraft:battery[orientation=south_up]");
		server.runOnServer(minecraftServer -> {
			TestBatteries.at(minecraftServer.overworld(), new BlockPos(1, -57, 0)).setStored(1.0);
		});
	}

	/** Le joueur de test s'assoit au premier poste (côté serveur, comme après un clic droit validé). */
	private static void seat(TestServerContext server) {
		String seated = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			ShipEntity ship = ShipManager.get(level).ships().iterator().next();
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			InteractionResult result = ship.trySeat(player, ship.seats().firstCockpit());
			return result + " passager=" + (player.getVehicle() == ship);
		});
		log("installation au poste : " + seated);
	}

	// --- Outils ------------------------------------------------------------------------------------------

	private static View settledView(ClientGameTestContext context) {
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(3);
		return context.computeOnClient(CameraOrbitClientGameTest::view);
	}

	private static View view(Minecraft minecraft) {
		Camera camera = minecraft.gameRenderer.mainCamera();
		Vector3f forward = new Vector3f(camera.forwardVector());
		Vec3 eye = minecraft.player.getEyePosition(1.0F);
		return new View(camera.position(), forward, eye, minecraft.player.getViewVector(1.0F), OrbitCamera.isActive());
	}

	private static String describe(View view) {
		return String.format(Locale.ROOT, "caméra %s, avant (%.3f, %.3f, %.3f), à %.3f bloc de l'œil, avant·regard %.5f, orbite %s", view.camera(),
			view.forward().x, view.forward().y, view.forward().z, view.eyeDistance(), view.alignment(), view.orbit());
	}

	private static void setCamera(ClientGameTestContext context, CameraType type) {
		context.runOnClient(minecraft -> minecraft.options.setCameraType(type));
	}

	private static void setMode(ClientGameTestContext context, CameraSettings.Mode mode) {
		context.runOnClient(minecraft -> CameraSettings.setMode(mode));
	}

	/** Réglages de la caméra aux défauts (fichier compris), décalages d'orbite nuls, première personne. */
	private static void restoreDefaults(Minecraft minecraft) {
		CameraSettings.setMode(CameraSettings.Mode.ORBIT);
		CameraSettings.setSmoothing(1.0);
		CameraSettings.setFootDistance(OrbitLimits.FOOT_DEFAULT);
		CameraSettings.setVehicleZoom(1.0);
		CameraSettings.setReticle(true);
		CameraSettings.setHalo(true);
		CameraSettings.setLevelHorizon(true);
		CameraSettings.setListenerAtTarget(true);
		CameraSettings.flush();
		OrbitCamera.resetOffsets();
		minecraft.options.setCameraType(CameraType.FIRST_PERSON);
	}

	private static void expect(boolean condition, @Nullable String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void log(String message) {
		SpaceCraft.LOGGER.info("[CameraOrbitTest] {}", message);
	}
}
