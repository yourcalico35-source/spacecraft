package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.ShipSync;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.wheel.WheelService;
import com.spacecraft.test.WheelVehicles.Lane;
import com.spacecraft.test.WheelVehicles.Vehicle;
import java.util.Locale;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameType;
import org.joml.Vector3d;

/**
 * Véhicules à roues qui « ne peuvent plus rouler » (signalement du 2026-12-22) : chaque test part d'une situation ordinaire de
 * conduite, envoie ce qu'envoie le client et vérifie que le véhicule repart quand le pilote tient « avancer ».
 *
 * <p>Touche P partagée : tant que la touche du frein à main n'est pas assignée (réglage par défaut), un appui sur P envoie à la fois
 * la bascule du verrouillage et celle du frein à main ({@code PilotInputCollector}).
 */
public class WheelStuckGameTests {
	private static final String WHEELS = "spacecraft-test:wheels";
	/** Touche P d'un véhicule à roues, touche du frein à main non assignée. */
	private static final int SHARED_KEY = PilotInputPayload.FLAG_TOGGLE_LOCK | PilotInputPayload.FLAG_TOGGLE_HANDBRAKE;
	private static final PilotInput FORWARD = new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);
	/** Conduite vérifiée : « avancer » tenu pendant 3 s, distance minimale parcourue. */
	private static final int DRIVE_TICKS = 60;
	private static final double DRIVE_DISTANCE = 5.0;
	/** Roues du rover dans l'ordre du plan ({@code WheelVehicles#rover}) : avant et arrière gauches, puis avant droite. */
	private static final int[] LEFT_WHEELS = {0, 1};
	private static final int RIGHT_WHEEL = 2;
	/** Dégâts qui font passer une roue 1×1 sous son seuil critique : sa dernière plaque d'acier (100 points) et un peu plus. */
	private static final float WHEEL_BREAKING_DAMAGE = 120.0F;
	/** Écart entre les ports des deux connecteurs face à face (blocs) : prêts, sans contact. */
	private static final double HITCH_GAP = 0.1;

	/** Rover tracteur conduit par un vrai joueur, sur sa piste, et la remorque derrière lui. */
	private static final class Scene {
		final GameTestHelper helper;
		final Lane lane;
		Vehicle tractor;
		Vehicle trailer;
		ServerPlayer pilot;
		int seq;
		private final Consumer<Scene> body;
		private boolean finished;
		int tick = -1;

		Scene(GameTestHelper helper, int slot, Consumer<Scene> body) {
			this.helper = helper;
			this.lane = Lane.of(helper, slot, 6, 40);
			this.body = body;
			lane.force(true);
			helper.onEachTick(this::step);
		}

		private void step() {
			if (finished) {
				return;
			}
			try {
				if (tick < 0) {
					if (!lane.ready()) {
						return;
					}
					lane.floor();
					tractor = lane.spawn(WheelVehicles.tractor(), 0.0, 4.0, WheelVehicles.tractor().restClearance());
					pilot = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 2, 1), "wheel-key");
					helper.assertTrue(ship().trySeat(pilot, ship().seats().firstCockpit()) == InteractionResult.SUCCESS, "le pilote s'assoit");
					tick = 0;
				}
				body.accept(this);
				tick++;
			} catch (RuntimeException failure) {
				release();
				throw failure;
			}
		}

		ShipEntity ship() {
			return tractor.ship();
		}

		/** Une entrée du client, comme {@code PilotInputCollector} en envoie une par tick. */
		void send(PilotInput input, int flags) {
			ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship().getId(), input, flags, ++seq));
		}

		/** Remorque posée derrière le rover, connecteurs face à face ; {@code station} : ancrée, comme un quai. */
		void trailerBehind(boolean station) {
			Vector3d hitch = DockingTests.faceCenter(ship(), WheelVehicles.HITCH_ROVER);
			trailer = lane.spawn(WheelVehicles.trailer(), 0.0, lane.z0() - hitch.z - HITCH_GAP, WheelVehicles.trailer().restClearance());
			Vector3d other = DockingTests.faceCenter(trailer.ship(), WheelVehicles.HITCH_TRAILER);
			// Même hauteur et même axe que le rover, qui s'est tassé sur ses ressorts.
			trailer.ship().setPose(new Vector3d(trailer.ship().getTransform().position()).add(hitch.x - other.x, hitch.y - other.y, 0.0),
				trailer.ship().getTransform().rotation());
			trailer.ship().setAnchored(station);
		}

		boolean hitched() {
			return DockingTests.linked(ship(), WheelVehicles.HITCH_ROVER, DockLink.Kind.CONNECTOR);
		}

		double along() {
			return lane.z0() - ship().getTransform().position().z();
		}

		String state() {
			return String.format(Locale.ROOT, "attelé %s, frein à main %s, état %s, abscisse %.2f, vitesse %.2f m/s", hitched(),
				ship().control().handbrake() ? "serré" : "desserré", ship().getMotionState(), along(), ship().getVelocity().length());
		}

		void log(String what) {
			SpaceCraft.LOGGER.info("[WheelStuck] {} : {}", what, state());
		}

		void check(boolean condition, String message) {
			helper.assertTrue(condition, message + " (" + state() + ")");
		}

		void succeed() {
			release();
			helper.succeed();
		}

		private void release() {
			finished = true;
			if (pilot != null) {
				pilot.stopRiding();
				ConstructionTests.remove(helper, pilot);
			}
			lane.release();
		}
	}

	/**
	 * Le pilote appuie sur P un peu trop tôt (rien à verrouiller : frein à main serré), se retrouve à portée du quai, s'amarre avec P,
	 * se détache avec P, puis avance : le véhicule doit partir. Avant la correction, chaque appui inversait à la fois le verrou et le
	 * frein : détaché, le frein était serré ; le desserrer reverrouillait le connecteur. Aucun nombre d'appuis n'en sortait.
	 */
	@GameTest(environment = WHEELS, maxTicks = 400)
	public void sharedKeyLetsVehicleLeaveDock(GameTestHelper helper) {
		double[] start = new double[1];
		new Scene(helper, 40, scene -> {
			switch (scene.tick) {
				case 30 -> scene.send(PilotInput.ZERO, SHARED_KEY);
				case 35 -> {
					scene.log("P, rien à verrouiller");
					scene.check(scene.ship().control().handbrake(), "P sans rien à verrouiller serre le frein à main");
				}
				case 50 -> scene.trailerBehind(true);
				case 60 -> scene.send(PilotInput.ZERO, SHARED_KEY);
				case 65 -> {
					scene.log("P, connecteur prêt");
					scene.check(scene.hitched(), "P verrouille le connecteur prêt");
				}
				case 80 -> scene.send(PilotInput.ZERO, SHARED_KEY);
				case 85 -> {
					scene.log("P, connecteur verrouillé");
					scene.check(!scene.hitched(), "P déverrouille le connecteur");
					start[0] = scene.along();
				}
				default -> {
				}
			}
			if (scene.tick > 85 && scene.tick <= 85 + DRIVE_TICKS) {
				scene.send(FORWARD, 0);
			} else if (scene.tick == 86 + DRIVE_TICKS) {
				scene.log("« avancer » tenu 3 s");
				scene.check(scene.along() - start[0] >= DRIVE_DISTANCE, "détaché du quai, le véhicule doit rouler");
				scene.succeed();
			}
		});
	}

	/** Le pilote attelle une remorque avec P puis avance : l'ensemble doit partir. Avant la correction, atteler serrait le frein à main. */
	@GameTest(environment = WHEELS, maxTicks = 400)
	public void sharedKeyHitchesTrailerAndDrives(GameTestHelper helper) {
		double[] start = new double[1];
		new Scene(helper, 41, scene -> {
			switch (scene.tick) {
				case 40 -> scene.trailerBehind(false);
				case 60 -> scene.send(PilotInput.ZERO, SHARED_KEY);
				case 65 -> {
					scene.log("P, remorque prête");
					scene.check(scene.hitched(), "P attelle la remorque");
					start[0] = scene.along();
				}
				default -> {
				}
			}
			if (scene.tick > 65 && scene.tick <= 65 + DRIVE_TICKS) {
				scene.send(FORWARD, 0);
			} else if (scene.tick == 66 + DRIVE_TICKS) {
				scene.log("« avancer » tenu 3 s");
				scene.check(scene.hitched(), "la remorque reste attelée");
				scene.check(scene.along() - start[0] >= DRIVE_DISTANCE, "remorque attelée, l'ensemble doit rouler");
				scene.succeed();
			}
		});
	}

	/**
	 * Roues d'un côté passées sous leur seuil par des chocs (marches prises vite, WHEELS_DESIGN : voulu) : le châssis traîne et le
	 * véhicule n'avance plus, alors que toutes les roues qui restent touchent le sol (« 2 / 2 »). Le client doit savoir combien sont
	 * hors service, pour la ligne rouge du HUD ; une roue seulement arrêtée compte aussi.
	 */
	@GameTest(environment = WHEELS, maxTicks = 400)
	public void brokenWheelsAreReportedToThePilot(GameTestHelper helper) {
		double[] start = new double[1];
		new Scene(helper, 42, scene -> {
			ShipEntity ship = scene.ship();
			switch (scene.tick) {
				case 30 -> {
					scene.check(WheelService.payload(ship).outOfService() == 0, "roues neuves : aucune hors service");
					for (int wheel : LEFT_WHEELS) {
						ConstructionService.damage(ship.gridContext(), scene.tractor.plan().wheels().get(wheel), WHEEL_BREAKING_DAMAGE,
							scene.lane.level().getRandom());
					}
				}
				case 50 -> {
					PilotStatusPayload status = ShipSync.pilotStatus(ship, scene.pilot.getId());
					SpaceCraft.LOGGER.info("[WheelStuck] roues gauches abîmées : HUD {} / {} au sol, {} hors service", status.wheelsTouching(),
						status.wheelCount(), WheelService.payload(ship).outOfService());
					scene.check(status.wheelCount() == 2, "seules les roues physiques comptent au sol : " + status.wheelCount());
					scene.check(WheelService.payload(ship).outOfService() == 2, "deux roues hors service annoncées au client");
					start[0] = scene.along();
				}
				default -> {
				}
			}
			if (scene.tick > 50 && scene.tick <= 50 + DRIVE_TICKS) {
				scene.send(FORWARD, 0);
			} else if (scene.tick == 51 + DRIVE_TICKS) {
				scene.log("roues gauches abîmées, « avancer » tenu 3 s");
				scene.check(scene.along() - start[0] < DRIVE_DISTANCE, "sans roues d'un côté, le véhicule n'avance pas : le HUD doit l'expliquer");
				scene.tractor.wheel(RIGHT_WHEEL).setEnabled(false);
				scene.check(WheelService.payload(ship).outOfService() == 3, "une roue arrêtée est aussi hors service");
				scene.succeed();
			}
		});
	}
}
