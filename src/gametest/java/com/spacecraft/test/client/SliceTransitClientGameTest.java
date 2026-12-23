package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientPilotStatus;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.client.suit.FreeOrientation;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.space.transit.TransitPlan;
import com.spacecraft.test.Cockpits;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Passage d'une tranche à l'autre en vol, dans un vrai monde solo (P6C_DESIGN étape 6 ; mesures consignées au §C, « Pause
 * au passage ») :
 * <ul>
 *   <li><b>vaisseau piloté</b> par le joueur réel, de la tranche 0 à la +1 à 30 m/s : arrivée hors de la hauteur de
 *       construction (D1b), le client sort de l'écran de chargement sans attendre de section ; mesures : durée du transfert
 *       serveur, temps entre le changement de niveau du client et la fermeture de l'écran de chargement, images de l'écran de
 *       chargement, temps et images rendues avant que le vaisseau soit de nouveau présent ; pendant l'approche, le HUD du
 *       pilote reçoit le genre de passage « tranche » (ligne « Tranche », octet {@code transitKind}) ; capture
 *       {@code tranche_07_passage} ;</li>
 *   <li><b>joueur au jetpack</b> en orientation libre, roulé de 45°, de la tranche +1 à la +2 : l'orientation (roulis compris)
 *       est gardée au changement de tranche (±0,1°) ; capture {@code tranche_08_jetpack_roulis} ;</li>
 *   <li><b>boucle verticale</b> (P6C_DESIGN, « Boucle verticale ») : vaisseau piloté qui descend sous le seuil de la tranche −7 à
 *       30 m/s et arrive en haut de la +7 (y local ≈ +2 016, Y global sauté de 60 960), pilote rassis, vitesse conservée ;
 *       pendant l'approche, le HUD du pilote reçoit le genre « tranche » ; après le passage, le panneau de navigation donne
 *       « Tranche +7 » et le Y global de la +7 (la Terre est désormais sous le joueur) ; capture {@code tranche_09_boucle}.</li>
 * </ul>
 */
public class SliceTransitClientGameTest implements FabricClientGameTest {
	private static final BlockPos COCKPIT = new BlockPos(2, 1, 2);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		Probe.register();
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			pilotedCrossing(context, world, server);
			jetpackCrossing(context, world, server);
			loopCrossing(context, world, server);
		}
	}

	// --- Vaisseau piloté ----------------------------------------------------------------------------

	private static void pilotedCrossing(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceSliceLevels.key(0), 600);
		server.runCommand("execute in spacecraft:space run tp @a 0.5 2026 0.5 0 0");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		UUID uuid = server.computeOnServer(minecraftServer -> {
			ServerLevel space = SpaceSliceLevels.level(minecraftServer, 0);
			ShipBlockStorage storage = new ShipBlockStorage();
			for (int x = 0; x < 5; x++) {
				for (int z = 0; z < 5; z++) {
					storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
			Cockpits.put(storage, COCKPIT, Direction.SOUTH);
			ShipEntity ship = ShipEntity.create(space, storage, new BlockPos(-2, 2024, -2));
			space.addFreshEntity(ship);
			ship.setPose(new Vector3d(0.5, 2024.5, 0.5), new Quaterniond());
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			ship.trySeat(player, COCKPIT);
			return ship.getUUID();
		});
		context.waitFor(minecraft -> PilotView.isPiloting(), 200);
		context.waitTicks(20);
		Probe.arm(uuid);
		server.runOnServer(minecraftServer -> {
			ServerLevel space = SpaceSliceLevels.level(minecraftServer, 0);
			if (space.getEntity(uuid) instanceof ShipEntity ship) {
				ship.setVelocity(new Vector3d(0.0, 30.0, 0.0));
			}
		});
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceSliceLevels.key(1) && minecraft.gui.screen() == null
			&& Probe.shipSeen != 0L, 600);
		context.waitFor(minecraft -> PilotView.isPiloting(), 200);
		Probe.armed = false;
		if (!Probe.sliceKindSeen) {
			throw new AssertionError("HUD du pilote : genre de passage « tranche » jamais reçu pendant l'approche");
		}
		String server1 = server.computeOnServer(minecraftServer -> {
			ServerLevel slice = SpaceSliceLevels.level(minecraftServer, 1);
			if (!(slice.getEntity(uuid) instanceof ShipEntity ship)) {
				return "vaisseau absent de la tranche +1";
			}
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			if (player.getVehicle() != ship) {
				return "pilote non rassis";
			}
			if (ShipTransfer.lastVelocityBefore.distanceTo(ShipTransfer.lastVelocityAfter) > 1.0e-9) {
				return "vitesse non conservée";
			}
			return String.format(Locale.ROOT, "ok, y local %.2f (Y global %.2f), transfert %.2f ms", ship.getY(), SpaceSlices.toGlobalY(1, ship.getY()),
				ShipTransfer.lastDurationNanos / 1.0e6);
		});
		if (!server1.startsWith("ok")) {
			throw new AssertionError("Passage piloté : " + server1);
		}
		double pause = (Probe.screenClosed - Probe.levelChange) / 1.0e6;
		double shipBack = (Probe.shipSeen - Probe.levelChange) / 1.0e6;
		SpaceCraft.LOGGER.info("[SliceTransitClientTest] passage piloté 0 → +1 : {} ; écran de chargement {} ms ({} images), vaisseau présent après {} ms"
			+ " ({} images du monde sans lui)", server1, String.format(Locale.ROOT, "%.1f", pause), Probe.loadingFrames,
			String.format(Locale.ROOT, "%.1f", shipBack), Probe.framesWithoutShip);
		if (pause > 2000.0) {
			throw new AssertionError("Pause au passage trop longue : " + pause + " ms");
		}
		context.waitTicks(10);
		Shots.take(context, "tranche_07_passage");
		server.runOnServer(minecraftServer -> {
			ServerLevel slice = SpaceSliceLevels.level(minecraftServer, 1);
			minecraftServer.getPlayerList().getPlayers().getFirst().stopRiding();
			if (slice.getEntity(uuid) instanceof ShipEntity ship) {
				ship.discard();
			}
		});
		context.waitTicks(5);
	}

	// --- Joueur au jetpack, orientation libre -------------------------------------------------------------

	private static void jetpackCrossing(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("execute in spacecraft:space_up1 run tp @a 20.5 2030 0.5 0 0");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		JetpackClientGameTest.toggleJetpack(context, server, true);
		context.waitFor(minecraft -> FreeOrientation.isFree(), 100);
		FreeOrientationScenario.rollTo(context, 45.0);
		context.waitTicks(5);
		double before = FreeOrientationScenario.roll(context);
		int carries = context.computeOnClient(minecraft -> FreeOrientation.sliceCarries);
		// Au-delà du seuil d'un coup (téléportation dans la même tranche, regard gardé) : le passage suit au tick serveur.
		server.runCommand("execute in spacecraft:space_up1 run tp @a 20.5 2049 0.5");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceSliceLevels.key(2) && minecraft.gui.screen() == null, 600);
		context.waitTicks(10);
		double after = FreeOrientationScenario.roll(context);
		boolean active = context.computeOnClient(minecraft -> FreeOrientation.isActive());
		int carried = context.computeOnClient(minecraft -> FreeOrientation.sliceCarries) - carries;
		double y = context.computeOnClient(minecraft -> minecraft.player.getY());
		SpaceCraft.LOGGER.info("[SliceTransitClientTest] jetpack +1 → +2 : roulis {} → {}°, orientation active {}, gardée {} fois, y local {}",
			String.format(Locale.ROOT, "%.3f", before), String.format(Locale.ROOT, "%.3f", after), active, carried,
			String.format(Locale.ROOT, "%.2f", y));
		if (!active || carried < 1) {
			throw new AssertionError("Orientation libre non gardée au changement de tranche (active " + active + ", gardée " + carried + ")");
		}
		if (Math.abs(Mth.wrapDegrees(after - before)) > 0.1) {
			throw new AssertionError("Roulis non gardé au changement de tranche : " + before + " → " + after);
		}
		Shots.take(context, "tranche_08_jetpack_roulis");
		JetpackClientGameTest.toggleJetpack(context, server, false);
	}

	// --- Boucle verticale : de −7 vers +7 -----------------------------------------------------------------

	/**
	 * Vaisseau piloté par le joueur réel qui descend sous le seuil de la tranche la plus basse (−7) : il arrive en haut de la
	 * plus haute (+7), au même x/z, y local rebasé d'un pas comme un passage ordinaire ; le Y global (HUD) saute de 15 × 4 064.
	 */
	private static void loopCrossing(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		int bottom = SpaceSlices.DEFAULT_RANGE.lowest();
		int top = SpaceSlices.DEFAULT_RANGE.highest();
		server.runCommand(String.format(Locale.ROOT, "execute in %s run tp @a 40.5 -2024 0.5 0 0", SpaceSliceLevels.key(bottom).identifier()));
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceSliceLevels.key(bottom) && minecraft.gui.screen() == null, 600);
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		UUID uuid = server.computeOnServer(minecraftServer -> {
			ServerLevel slice = SpaceSliceLevels.level(minecraftServer, bottom);
			ShipBlockStorage storage = new ShipBlockStorage();
			for (int x = 0; x < 5; x++) {
				for (int z = 0; z < 5; z++) {
					storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
			Cockpits.put(storage, COCKPIT, Direction.SOUTH);
			ShipEntity ship = ShipEntity.create(slice, storage, new BlockPos(38, -2026, -2));
			slice.addFreshEntity(ship);
			ship.setPose(new Vector3d(40.5, -2025.5, 0.5), new Quaterniond());
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			ship.trySeat(player, COCKPIT);
			return ship.getUUID();
		});
		context.waitFor(minecraft -> PilotView.isPiloting(), 200);
		context.waitTicks(20);
		Probe.arm(uuid);
		server.runOnServer(minecraftServer -> {
			if (SpaceSliceLevels.level(minecraftServer, bottom).getEntity(uuid) instanceof ShipEntity ship) {
				ship.setVelocity(new Vector3d(0.0, -30.0, 0.0));
			}
		});
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceSliceLevels.key(top) && minecraft.gui.screen() == null
			&& Probe.shipSeen != 0L, 600);
		context.waitFor(minecraft -> PilotView.isPiloting(), 200);
		Probe.armed = false;
		if (!Probe.sliceKindSeen) {
			throw new AssertionError("Boucle : genre de passage « tranche » jamais reçu par le HUD du pilote pendant l'approche");
		}
		String arrival = server.computeOnServer(minecraftServer -> {
			ServerLevel slice = SpaceSliceLevels.level(minecraftServer, top);
			if (!(slice.getEntity(uuid) instanceof ShipEntity ship)) {
				return "vaisseau absent de la tranche +7";
			}
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			if (player.getVehicle() != ship) {
				return "pilote non rassis";
			}
			if (ShipTransfer.lastVelocityBefore.distanceTo(ShipTransfer.lastVelocityAfter) > 1.0e-9) {
				return "vitesse non conservée";
			}
			if (ship.getY() > SpaceSlices.ARRIVAL_Y || ship.getY() < 1500.0) {
				return "arrivée hors du haut de la tranche +7 : y local " + ship.getY();
			}
			return String.format(Locale.ROOT, "ok, y local %.2f (Y global %.2f), transfert %.2f ms", ship.getY(), SpaceSlices.toGlobalY(top, ship.getY()),
				ShipTransfer.lastDurationNanos / 1.0e6);
		});
		if (!arrival.startsWith("ok")) {
			throw new AssertionError("Passage piloté par la boucle : " + arrival);
		}
		// Panneau de navigation : tranche et Y global de la tranche d'arrivée (le Y global a sauté de la hauteur de la boucle).
		double[] hud = context.computeOnClient(minecraft -> new double[] {SpaceSliceLevels.indexOf(minecraft.level).orElse(Integer.MIN_VALUE),
			minecraft.player.getY(), SpaceSlices.toGlobalY(SpaceSliceLevels.indexOf(minecraft.level).orElse(0), minecraft.player.getY())});
		if (hud[0] != top || hud[2] < SpaceSlices.toGlobalY(top, 1900.0)) {
			throw new AssertionError(String.format(Locale.ROOT, "HUD après la boucle : tranche %.0f, Y global %.1f", hud[0], hud[2]));
		}
		double pause = (Probe.screenClosed - Probe.levelChange) / 1.0e6;
		double shipBack = (Probe.shipSeen - Probe.levelChange) / 1.0e6;
		SpaceCraft.LOGGER.info("[SliceTransitClientTest] passage piloté par la boucle −7 → +7 : {} ; HUD « Tranche +7 · Y global {} » ; écran de chargement"
			+ " {} ms ({} images), vaisseau présent après {} ms ({} images du monde sans lui)", arrival, String.format(Locale.ROOT, "%.0f", Math.floor(hud[2])),
			String.format(Locale.ROOT, "%.1f", pause), Probe.loadingFrames, String.format(Locale.ROOT, "%.1f", shipBack), Probe.framesWithoutShip);
		if (pause > 2000.0) {
			throw new AssertionError("Pause au passage par la boucle trop longue : " + pause + " ms");
		}
		context.waitTicks(10);
		Shots.take(context, "tranche_09_boucle");
		server.runOnServer(minecraftServer -> {
			ServerLevel slice = SpaceSliceLevels.level(minecraftServer, top);
			minecraftServer.getPlayerList().getPlayers().getFirst().stopRiding();
			if (slice.getEntity(uuid) instanceof ShipEntity ship) {
				ship.discard();
			}
		});
		context.waitTicks(5);
	}

	/**
	 * Sonde côté client (fil de rendu) : instant du changement de niveau, images de l'écran de chargement, fermeture de
	 * l'écran, première image du monde où le vaisseau suivi est présent.
	 */
	private static final class Probe {
		static boolean registered;
		static volatile boolean armed;
		static volatile UUID ship;
		static volatile long levelChange;
		static volatile long screenClosed;
		static volatile long shipSeen;
		static volatile int loadingFrames;
		static volatile int framesWithoutShip;
		/** Le HUD du pilote a reçu un passage de tranche ({@code PilotStatusPayload#transitKind}) avant le changement de niveau. */
		static volatile boolean sliceKindSeen;

		static void register() {
			if (registered) {
				return;
			}
			registered = true;
			ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
				if (armed && levelChange == 0L) {
					levelChange = System.nanoTime();
				}
			});
			ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
				if (screen instanceof LevelLoadingScreen) {
					ScreenEvents.afterExtract(screen).register((s, graphics, mouseX, mouseY, tickProgress) -> {
						if (armed && levelChange != 0L) {
							loadingFrames++;
						}
					});
				}
			});
			LevelRenderEvents.END_MAIN.register(renderContext -> frame(Minecraft.getInstance(), true));
			ClientTickEvents.END_CLIENT_TICK.register(client -> frame(client, false));
		}

		static void arm(UUID tracked) {
			ship = tracked;
			levelChange = 0L;
			screenClosed = 0L;
			shipSeen = 0L;
			loadingFrames = 0;
			framesWithoutShip = 0;
			sliceKindSeen = false;
			armed = true;
		}

		private static void frame(Minecraft minecraft, boolean rendered) {
			if (armed && levelChange == 0L && !rendered) {
				ShipEntity piloted = PilotView.pilotedShip();
				PilotStatusPayload status = piloted == null ? null : ClientPilotStatus.forShip(piloted.getId());
				TransitPlan.Kind kind = status == null ? null : TransitPlan.Kind.byNetworkId(status.transitKind());
				sliceKindSeen |= kind != null && kind.isSlice();
			}
			if (!armed || levelChange == 0L || minecraft.level == null) {
				return;
			}
			long now = System.nanoTime();
			if (screenClosed == 0L && minecraft.gui.screen() == null) {
				screenClosed = now;
			}
			if (shipSeen == 0L && rendered) {
				if (present(minecraft)) {
					shipSeen = now;
				} else if (minecraft.gui.screen() == null) {
					framesWithoutShip++;
				}
			}
		}

		private static boolean present(Minecraft minecraft) {
			for (Entity entity : minecraft.level.entitiesForRendering()) {
				if (entity instanceof ShipEntity && entity.getUUID().equals(ship)) {
					return true;
				}
			}
			return false;
		}
	}
}
