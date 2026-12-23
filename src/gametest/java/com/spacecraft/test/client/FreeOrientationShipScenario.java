package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.client.suit.FreeOrientation;
import com.spacecraft.core.TestHooks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.survival.orientation.BodyOrientation;
import com.spacecraft.survival.orientation.OrientationController;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3fc;

/**
 * Orientation libre à bord d'un vaisseau (P6, point 7, étape 6), dans l'espace : pont 7×7 d'armure lourde, mur à l'ouest,
 * poste de pilotage au nord ; le joueur en vol libre s'y attache, le vaisseau file (2 m/s) et tourne (0,3 rad/s).
 * <ul>
 *   <li>vol libre gardé à l'attache, repère du vaisseau ; roulis de 90° ; caméra = pose de rendu ⊗ {@code q_local} à 0,01°
 *       près pour 4 fractions de tick (capture {@code _07_a_bord}) ;</li>
 *   <li>sortie des limites en vol puis retour et ré-attache : avant de la caméra continu (2° par tick au plus) ;</li>
 *   <li>gravité rendue (solo, crochet de test) sur un vaisseau incliné de 30° : redressement vers le haut du vaisseau ;</li>
 *   <li>s'asseoir en plein roulis : caméra du siège, regard vanilla ; se lever : vol libre depuis le regard du siège,
 *       roulis nul (capture {@code _08_lever}) ;</li>
 *   <li>inventaire ouvert à bord d'un vaisseau incliné : poupée droite (capture {@code _09_inventaire_a_bord}).</li>
 * </ul>
 */
final class FreeOrientationShipScenario {
	private static final int DECK_Y = 70;

	private FreeOrientationShipScenario() {
	}

	static void run(ClientGameTestContext context, TestServerContext server, String prefix, boolean gravityHook) {
		int shipId = buildShip(context, server);
		try {
			attach(context, server, shipId);
			FreeOrientationScenario.rollTo(context, 90.0);
			cameraFollowsTheShip(context, shipId);
			Shots.take(context, prefix + "_07_a_bord");
			leaveAndReturn(context, shipId);
			tilt(server, shipId);
			context.waitTicks(5);
			if (gravityHook) {
				rightingTowardsTheShipUp(context, shipId);
			}
			sitAndStand(context, server, prefix, shipId);
			FreeOrientationScenario.inventoryDoll(context, prefix + "_09_inventaire_a_bord");
		} finally {
			// Retour hors du vaisseau (la téléportation détache), vaisseau supprimé.
			server.runCommand("execute in spacecraft:space run tp @a 0.5 " + FreeOrientationScenario.SPACE_Y + " 0.5 0 0");
			context.waitTicks(5);
			server.runCommand("spacecraft ship delete " + shipId);
			context.waitTicks(5);
		}
	}

	/** Pont, mur et poste dans l'espace, assemblés ; renvoie l'identifiant du vaisseau. */
	private static int buildShip(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("execute in spacecraft:space run fill 20 " + DECK_Y + " -3 26 " + DECK_Y + " 3 spacecraft:heavy_armor_block");
		server.runCommand("execute in spacecraft:space run fill 20 " + (DECK_Y + 1) + " -3 20 " + (DECK_Y + 3) + " 3 spacecraft:light_armor_block");
		server.runCommand("execute in spacecraft:space run setblock 23 " + (DECK_Y + 1) + " -3 spacecraft:cockpit[orientation=north_up]");
		context.waitTicks(3);
		server.runCommand("execute in spacecraft:space run spacecraft ship assemble 23 " + DECK_Y + " 0");
		context.waitTicks(5);
		int shipId = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.getLevel(SpaceDimensions.SPACE)).nearest(new Vec3(23.0, DECK_Y, 0.0), 64.0).orElse(null);
			return ship == null ? -1 : ship.getId();
		});
		FreeOrientationScenario.expect(shipId >= 0, "vaisseau non assemblé dans l'espace");
		return shipId;
	}

	/** Le joueur en vol libre s'attache au-dessus du pont ; le vaisseau se met à filer et à tourner. */
	private static void attach(ClientGameTestContext context, TestServerContext server, int shipId) {
		FreeOrientationScenario.rollTo(context, 0.0);
		server.runCommand("execute in spacecraft:space run tp @a 23.5 " + (DECK_Y + 1.5) + " 0.5 0 0");
		context.waitFor(minecraft -> minecraft.player != null && ShipAttachable.isAttached(minecraft.player), 60);
		context.waitTicks(5);
		String state = context.computeOnClient(minecraft -> "repère " + FreeOrientation.frameShipId() + ", mode " + FreeOrientation.mode());
		FreeOrientationScenario.expect(context.computeOnClient(minecraft -> FreeOrientation.isFree() && FreeOrientation.frameShipId() == shipId),
			"vol libre perdu à l'attache ou mauvais repère : " + state);
		boolean serverAttached = server.computeOnServer(s -> ShipAttachable.isAttached(FreeOrientationScenario.player(s)));
		FreeOrientationScenario.expect(serverAttached, "attache refusée par le serveur");
		server.runCommand("execute in spacecraft:space positioned 23 " + DECK_Y + " 0 run spacecraft ship velocity nearest 2 0 0");
		server.runCommand("execute in spacecraft:space positioned 23 " + DECK_Y + " 0 run spacecraft ship spin nearest 0 0.3 0");
		context.waitTicks(10);
		FreeOrientationScenario.log(context, "attaché en vol libre");
	}

	/**
	 * Caméra rigide par rapport au vaisseau, pour 4 fractions de tick, contre des références indépendantes de la composition
	 * pose ⊗ {@code q_local} : son avant, ramené dans le repère du vaisseau par la pose de rendu de la même fraction, est le
	 * regard local de la vie à bord ({@code AttachFrames.viewVector(attachment.yaw, attachment.pitch)}, table de
	 * {@code Mth.sin} : 3e-4) ; son haut local est le même aux 4 fractions (1e-5) et fait avec le haut sans roulis de ce regard
	 * l'angle du roulis tenu (90° ± 8).
	 */
	private static void cameraFollowsTheShip(ClientGameTestContext context, int shipId) {
		String error = context.computeOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			ShipEntity ship = ClientAttachment.shipOf(player);
			ShipAttachment attachment = ShipAttachable.of(player);
			if (ship == null || attachment == null || FreeOrientation.localRotation(shipId) == null) {
				return "pas d'orientation locale à bord : vaisseau " + ship + ", repère " + FreeOrientation.frameShipId();
			}
			ClientShipState state = (ClientShipState) ship.getClientExtension();
			Camera camera = minecraft.gameRenderer.mainCamera();
			Vec3 look = AttachFrames.viewVector(attachment.yaw, attachment.pitch);
			Vec3 firstUp = null;
			StringBuilder report = new StringBuilder();
			for (float partialTick : new float[] {0.0F, 0.25F, 0.5F, 0.75F}) {
				camera.update(fixedPartialTick(partialTick));
				ShipTransform pose = state.renderTransform(partialTick);
				Vec3 forward = pose.toLocalDir(new Vec3(camera.forwardVector().x(), camera.forwardVector().y(), camera.forwardVector().z()));
				Vec3 up = pose.toLocalDir(new Vec3(camera.upVector().x(), camera.upVector().y(), camera.upVector().z()));
				firstUp = firstUp == null ? up : firstUp;
				double lookGap = forward.distanceTo(look);
				double upGap = up.distanceTo(firstUp);
				report.append(String.format(Locale.ROOT, " pt=%.2f avant %.1e, haut %.1e;", partialTick, lookGap, upGap));
				if (lookGap > 3.0e-4 || upGap > 1.0e-5) {
					return "caméra non rigide par rapport au vaisseau :" + report;
				}
			}
			double yaw = Math.toRadians(attachment.yaw);
			double pitch = Math.toRadians(attachment.pitch);
			Vec3 left0 = new Vec3(Math.cos(yaw), 0.0, Math.sin(yaw));
			Vec3 up0 = new Vec3(-Math.sin(pitch) * Math.sin(yaw), Math.cos(pitch), Math.sin(pitch) * Math.cos(yaw));
			double roll = Math.toDegrees(Math.atan2(firstUp.dot(left0), firstUp.dot(up0)));
			SpaceCraft.LOGGER.info("[FreeOrientationTest] caméra à bord :{} roulis local {}°", report, roll);
			return Math.abs(roll - 90.0) > 8.0 ? "roulis local de la caméra " + roll + "° au lieu de 90°" : null;
		});
		FreeOrientationScenario.expect(error == null, error);
	}

	/** Orientations de la caméra (recalculée à la fraction 1) et du vaisseau (pose de rendu à la fraction 1), après un tick. */
	private record Sample(Quaterniond camera, Quaterniond ship, boolean attached) {
	}

	private static Sample sample(ClientGameTestContext context, int shipId) {
		return context.computeOnClient(minecraft -> {
			Camera camera = minecraft.gameRenderer.mainCamera();
			camera.update(fixedPartialTick(1.0F));
			Quaterniond cameraRotation = new Quaterniond(camera.rotation().x, camera.rotation().y, camera.rotation().z, camera.rotation().w);
			ShipEntity ship = ShipManager.get(minecraft.level).byId(shipId);
			Quaterniond shipRotation = new Quaterniond(((ClientShipState) ship.getClientExtension()).renderTransform(1.0F).rotation());
			return new Sample(cameraRotation, shipRotation, ShipAttachable.isAttached(minecraft.player));
		});
	}

	/**
	 * Écart (degrés) entre la rotation de la caméra d'un tick à l'autre et celle attendue : celle du vaisseau tant que le
	 * joueur était attaché au tick précédent (la caméra tourne avec le pont, et au détachement {@code q = R·q_local} avec la
	 * pose du tick), aucune sinon (orientation fixe dans le monde ; à l'attache, {@code q_local = R⁻¹·q}).
	 */
	private static double frameError(Sample before, Sample after) {
		Quaterniond cameraTurn = new Quaterniond(after.camera).mul(new Quaterniond(before.camera).conjugate());
		Quaterniond expected = before.attached ? new Quaterniond(after.ship).mul(new Quaterniond(before.ship).conjugate()) : new Quaterniond();
		return BodyOrientation.angle(cameraTurn, expected);
	}

	/**
	 * Sortie des limites en vol (avant), puis retour par petites poussées arrière jusqu'à la ré-attache : à chaque tick, la
	 * caméra tourne exactement comme attendu (avec le vaisseau, ou pas du tout), à 0,2° près, y compris aux changements de
	 * repère.
	 */
	private static void leaveAndReturn(ClientGameTestContext context, int shipId) {
		Sample previous = sample(context, shipId);
		double worst = 0.0;
		context.getInput().holdKey(options -> options.keyUp);
		int ticks = 0;
		while (previous.attached) {
			FreeOrientationScenario.expect(++ticks <= 80, "toujours attaché après 80 ticks de poussée vers l'avant");
			context.waitTick();
			Sample next = sample(context, shipId);
			worst = Math.max(worst, frameError(previous, next));
			previous = next;
		}
		context.getInput().releaseKey(options -> options.keyUp);
		for (int tick = 0; tick < 5; tick++) {
			context.waitTick();
			Sample next = sample(context, shipId);
			worst = Math.max(worst, frameError(previous, next));
			previous = next;
		}
		FreeOrientationScenario.expect(context.computeOnClient(minecraft -> FreeOrientation.isFree() && FreeOrientation.frameShipId() == -1),
			"hors du vaisseau : vol libre au repère du monde attendu");
		SpaceCraft.LOGGER.info("[FreeOrientationTest] sortie des limites en {} ticks, plus grand écart de repère {}°", ticks, worst);
		FreeOrientationScenario.expect(worst < 0.2, "caméra discontinue à la sortie : écart de repère " + worst + "°");

		worst = 0.0;
		int cycles = 0;
		while (!previous.attached) {
			FreeOrientationScenario.expect(++cycles <= 25, "pas de ré-attache après 25 poussées arrière");
			context.getInput().holdKey(options -> options.keyDown);
			for (int tick = 0; tick < 6; tick++) {
				if (tick == 3) {
					context.getInput().releaseKey(options -> options.keyDown);
				}
				context.waitTick();
				Sample next = sample(context, shipId);
				worst = Math.max(worst, frameError(previous, next));
				previous = next;
				if (previous.attached && tick >= 3) {
					break;
				}
			}
			context.getInput().releaseKey(options -> options.keyDown);
		}
		for (int tick = 0; tick < 5; tick++) {
			context.waitTick();
			Sample next = sample(context, shipId);
			worst = Math.max(worst, frameError(previous, next));
			previous = next;
		}
		FreeOrientationScenario.expect(context.computeOnClient(minecraft -> FreeOrientation.isFree() && FreeOrientation.frameShipId() == shipId),
			"vol libre au repère du vaisseau attendu après la ré-attache");
		SpaceCraft.LOGGER.info("[FreeOrientationTest] ré-attache après {} poussées, plus grand écart de repère {}°", cycles, worst);
		FreeOrientationScenario.expect(worst < 0.2, "caméra discontinue à la ré-attache : écart de repère " + worst + "°");
	}

	/** Vaisseau arrêté et incliné de 30° en roulis (le haut du vaisseau n'est plus celui du monde). */
	private static void tilt(TestServerContext server, int shipId) {
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.getLevel(SpaceDimensions.SPACE)).byId(shipId);
			if (ship != null) {
				ship.stopMotion();
				ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.toRadians(30.0)));
			}
		});
	}

	/** Gravité rendue à bord d'un vaisseau incliné : retour au regard vanilla, haut de la caméra = haut du vaisseau. */
	private static void rightingTowardsTheShipUp(ClientGameTestContext context, int shipId) {
		FreeOrientationScenario.rollTo(context, 120.0);
		TestHooks.setNaturalGravity(1.0);
		try {
			int ticks = 0;
			while (FreeOrientationScenario.mode(context) != OrientationController.Mode.VANILLA) {
				FreeOrientationScenario.expect(++ticks <= 25, "pas de redressement à bord en 25 ticks : " + FreeOrientationScenario.state(context));
				context.waitTick();
			}
			context.waitTick();
			double[] ups = context.computeOnClient(minecraft -> {
				Vector3fc up = minecraft.gameRenderer.mainCamera().upVector();
				ShipEntity ship = ClientAttachment.shipOf(minecraft.player);
				Vec3 shipUp = ((ClientShipState) ship.getClientExtension()).renderTransform(1.0F).toWorldDir(new Vec3(0.0, 1.0, 0.0));
				return new double[] {up.x() * shipUp.x + up.y() * shipUp.y + up.z() * shipUp.z, up.y()};
			});
			SpaceCraft.LOGGER.info("[FreeOrientationTest] redressé à bord en {} ticks : haut·haut du vaisseau {}, haut.y {}", ticks, ups[0], ups[1]);
			FreeOrientationScenario.expect(ups[0] > 0.999, "haut de la caméra ≠ haut du vaisseau : " + ups[0]);
			FreeOrientationScenario.expect(ups[1] < 0.95, "redressé vers le haut du monde au lieu de celui du vaisseau : " + ups[1]);
		} finally {
			TestHooks.setNaturalGravity(Double.NaN);
		}
		context.waitFor(minecraft -> FreeOrientation.isFree(), 40);
	}

	/**
	 * S'asseoir au poste en plein roulis : caméra du siège, regard vanilla ; se lever : vol libre depuis le regard du siège,
	 * roulis nul, avant continu.
	 */
	private static void sitAndStand(ClientGameTestContext context, TestServerContext server, String prefix, int shipId) {
		FreeOrientationScenario.rollTo(context, 90.0);
		String seated = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.getLevel(SpaceDimensions.SPACE)).byId(shipId);
			ServerPlayer player = FreeOrientationScenario.player(s);
			InteractionResult result = ship.trySeat(player, ship.seats().firstCockpit());
			return result + " passager=" + (player.getVehicle() == ship);
		});
		context.waitFor(minecraft -> PilotView.isPiloting(), 40);
		context.waitTicks(3);
		FreeOrientationScenario.expect(FreeOrientationScenario.mode(context) == OrientationController.Mode.VANILLA,
			"assis en plein roulis : regard vanilla attendu (" + seated + ") : " + FreeOrientationScenario.state(context));
		Vec3 seatForward = FreeOrientationScenario.cameraForward(context);
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(3);
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitFor(minecraft -> !PilotView.isPiloting() && ShipAttachable.isAttached(minecraft.player) && FreeOrientation.isFree(), 60);
		context.waitTicks(2);
		Vec3 standingForward = FreeOrientationScenario.cameraForward(context);
		double roll = FreeOrientationScenario.roll(context);
		double gap = degrees(seatForward, standingForward);
		SpaceCraft.LOGGER.info("[FreeOrientationTest] levé du poste : roulis {}, écart d'avant {}°", roll, gap);
		FreeOrientationScenario.expect(context.computeOnClient(minecraft -> FreeOrientation.frameShipId() == shipId), "levé : repère du vaisseau attendu");
		FreeOrientationScenario.expect(Math.abs(roll) < 1.0, "levé : roulis non nul " + roll);
		FreeOrientationScenario.expect(gap < 5.0, "levé : regard du siège non repris (" + gap + "°)");
		Shots.take(context, prefix + "_08_lever");
	}

	private static boolean attached(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> minecraft.player != null && ShipAttachable.isAttached(minecraft.player));
	}

	private static double degrees(Vec3 a, Vec3 b) {
		return Math.toDegrees(Math.acos(Math.min(1.0, a.normalize().dot(b.normalize()))));
	}

	private static DeltaTracker fixedPartialTick(float partialTick) {
		return new DeltaTracker() {
			@Override
			public float getGameTimeDeltaTicks() {
				return 0.0F;
			}

			@Override
			public float getGameTimeDeltaPartialTick(boolean ignoreFrozenGame) {
				return partialTick;
			}

			@Override
			public float getRealtimeDeltaTicks() {
				return 0.0F;
			}
		};
	}
}
