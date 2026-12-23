package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.logic.ClientToolbar;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.seat.WorldSeatEntity;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Siège de pilotage d'une grille du monde sur un vrai serveur dédié ({@code createServer().connect()} : paquets encodés sur le
 * fil, anticheat vanilla complet) : le joueur s'assoit (la monture et les passagers arrivent au client), la touche 1 part par
 * {@code ToolbarTriggerPayload} et éteint la lampe de la grille, Maj le fait descendre devant le siège ; il reste connecté,
 * sans téléportation de rattrapage pendant qu'il est assis.
 */
public class PilotSeatDedicatedClientGameTest implements FabricClientGameTest {
	private static final BlockPos SEAT = new BlockPos(0, -59, 4);
	private static final BlockPos LIGHT = SEAT.east();

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				server.runCommand("gamemode creative @a");
				server.runCommand("fill -1 -60 2 1 -60 5 spacecraft:light_armor_block");
				server.runCommand("setblock 0 -59 4 spacecraft:pilot_seat[facing=north]");
				server.runCommand("setblock 1 -59 4 spacecraft:interior_light");
				server.runCommand("tp @a 0.5 -59 2.5 180 0");
				context.waitTicks(20);
				server.runOnServer(PilotSeatDedicatedClientGameTest::sit);
				context.waitFor(minecraft -> ClientSeat.worldSeat() != null && ClientToolbar.active(), 100);
				context.waitTicks(10);
				Shots.take(context, "siege_dedie_01_assis");
				Vec3 seated = server.computeOnServer(s -> player(s).position());
				context.getInput().pressKey(options -> options.keyHotbarSlots[0]);
				context.waitTicks(10);
				boolean lit = server.computeOnServer(s -> ((SEBlockEntity) s.overworld().getBlockEntity(LIGHT)).isEnabled());
				if (lit) {
					throw new AssertionError("La touche 1 n'a pas éteint la lampe de la grille (barre du siège)");
				}
				Vec3 still = server.computeOnServer(s -> player(s).position());
				if (still.distanceTo(seated) > 1.0e-6) {
					throw new AssertionError("Le joueur assis a bougé côté serveur : " + seated + " → " + still);
				}
				context.getInput().holdKeyFor(options -> options.keyShift, 5);
				context.waitFor(minecraft -> ClientSeat.worldSeat() == null, 60);
				context.waitTicks(20);
				String after = server.computeOnServer(s -> {
					ServerPlayer player = player(s);
					return (player.getVehicle() == null ? "debout" : "assis") + " en " + player.position();
				});
				SpaceCraft.LOGGER.info("[PilotSeatDedicated] après Maj : {}", after);
				Vec3 position = server.computeOnServer(s -> player(s).position());
				Vec3 front = Vec3.atBottomCenterOf(SEAT.north());
				boolean riding = server.computeOnServer(s -> player(s).getVehicle() != null);
				if (riding || position.distanceTo(front) > 0.3) {
					throw new AssertionError("Après Maj, attendu debout devant le siège (" + front + ") : " + after);
				}
				boolean connected = context.computeOnClient(minecraft -> minecraft.getConnection() != null && minecraft.player != null);
				if (!connected) {
					throw new AssertionError("Le client a été déconnecté du serveur dédié");
				}
				Shots.take(context, "siege_dedie_02_debout");
			}
		}
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Barre du siège : basculer la lampe ; le joueur s'assoit (clic droit validé côté serveur). */
	private static void sit(MinecraftServer server) {
		ServerLevel level = server.overworld();
		ServerPlayer player = player(server);
		SEBlockEntity light = (SEBlockEntity) level.getBlockEntity(LIGHT);
		CockpitBlockEntity cockpit = (CockpitBlockEntity) level.getBlockEntity(SEAT);
		cockpit.setToolbar(ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(light.blockId()), "onoff"))));
		BlockState state = level.getBlockState(SEAT);
		((SEBlock) state.getBlock()).useInGrid(StaticGridManager.get(level).contextAt(SEAT), state, SEAT, player,
			new BlockHitResult(Vec3.atCenterOf(SEAT), Direction.UP, SEAT, false));
		if (!(player.getVehicle() instanceof WorldSeatEntity)) {
			throw new AssertionError("Pas assis au siège du monde : " + player.getVehicle());
		}
	}
}
