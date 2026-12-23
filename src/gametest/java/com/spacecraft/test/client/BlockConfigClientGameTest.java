package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.logic.BlockConfigScreen;
import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.CommonConfig;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Écran générique de configuration (P9, lot S ; captures dans build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>clic droit sur un propulseur (sans menu propre) : écran générique, champs communs seuls ({@code config_01}) ;</li>
 *   <li>clic droit accroupi sur une batterie : nom saisi au clavier puis Entrée, mode de charge, arrêt et groupe envoyés
 *       par le payload comme les boutons de l'écran ; l'écran suit l'état renvoyé par le serveur ({@code config_02}) ;</li>
 *   <li>batterie à bord d'un vaisseau : même écran, groupes existants de la construction proposés ({@code config_03}).</li>
 * </ul>
 */
public class BlockConfigClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final BlockPos BATTERY = new BlockPos(0, FLOOR_Y, -3);
	private static final BlockPos NEIGHBOUR = new BlockPos(-1, FLOOR_Y, -3);
	private static final BlockPos THRUSTER = new BlockPos(2, FLOOR_Y, -3);
	private static final BlockPos DECK = new BlockPos(6, FLOOR_Y + 3, -4);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			server.runCommand("setblock " + pos(BATTERY) + " spacecraft:battery");
			server.runCommand("setblock " + pos(NEIGHBOUR) + " spacecraft:battery");
			server.runCommand("setblock " + pos(THRUSTER) + " spacecraft:atmospheric_thruster[orientation=up_north]");
			server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 180 20");
			context.waitTicks(10);
			server.runOnServer(minecraftServer -> {
				ServerLevel level = minecraftServer.overworld();
				if (level.getBlockEntity(NEIGHBOUR) instanceof SEBlockEntity neighbour) {
					neighbour.addGroup("Énergie");
					neighbour.addGroup("Hangar");
				}
			});
			world.getConnection().waitForChunksRender();

			thruster(context);
			battery(context, server);
			onShip(context, server);
		}
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Clic droit sur le propulseur : l'écran générique s'ouvre (le propulseur n'a pas de menu propre). */
	private static void thruster(ClientGameTestContext context) {
		context.getInput().lookAt(THRUSTER);
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitForScreen(BlockConfigScreen.class);
		context.waitFor(minecraft -> minecraft.player.containerMenu != null && ClientBlockScreens.state(minecraft.player.containerMenu.containerId) != null,
			100);
		context.waitTicks(3);
		Shots.take(context, "config_01_propulseur");
		closeScreen(context);
	}

	/** Clic accroupi sur la batterie ; nom tapé au clavier ; mode, arrêt et groupe envoyés comme par les boutons. */
	private static void battery(ClientGameTestContext context, TestServerContext server) {
		context.getInput().lookAt(BATTERY);
		context.waitTicks(2);
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitForScreen(BlockConfigScreen.class);
		context.getInput().releaseKey(options -> options.keyShift);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientBlockScreens.state(containerId) != null, 100);
		context.getInput().typeChars("Batterie sud");
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		context.runOnClient(minecraft -> {
			ClientBlockScreens.send(containerId, BatteryBlockEntity.FIELD_CHARGE_MODE, new ConfigValue.Num(1));
			ClientBlockScreens.send(containerId, CommonConfig.GROUP_ADD, new ConfigValue.Text("Énergie"));
			ClientBlockScreens.send(containerId, CommonConfig.ENABLED, new ConfigValue.Bool(false));
		});
		context.waitFor(minecraft -> {
			CompoundTag state = ClientBlockScreens.state(containerId);
			return state != null && state.getStringOr(BlockConfigService.NAME, "").equals("Batterie sud")
				&& !state.getBooleanOr(BlockConfigService.ENABLED, true) && BlockConfigService.strings(state, BlockConfigService.GROUPS).contains("Énergie");
		}, 100);
		context.waitTicks(3);
		Shots.take(context, "config_02_batterie");
		String applied = server.computeOnServer(minecraftServer -> {
			BatteryBlockEntity battery = (BatteryBlockEntity) minecraftServer.overworld().getBlockEntity(BATTERY);
			return battery.customName() + "|" + battery.chargeMode() + "|" + battery.isEnabled() + "|" + battery.groups();
		});
		SpaceCraft.LOGGER.info("[BlockConfigTest] batterie réglée par l'écran : {}", applied);
		if (!applied.equals("Batterie sud|RECHARGE|false|[Énergie]")) {
			throw new AssertionError("Réglages de la batterie : " + applied);
		}
		closeScreen(context);
	}

	/** Batterie à bord d'un petit vaisseau (deux batteries, l'une dans deux groupes) : même écran, groupes proposés. */
	private static void onShip(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("fill " + pos(DECK) + " " + pos(DECK.offset(2, 0, 2)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(DECK.offset(1, 1, 1)) + " spacecraft:battery");
		server.runCommand("setblock " + pos(DECK.offset(2, 1, 1)) + " spacecraft:advanced_battery");
		context.waitTicks(2);
		server.runCommand("spacecraft ship assemble " + pos(DECK));
		server.runCommand("spacecraft ship anchor nearest on");
		context.waitTicks(10);
		server.runCommand("tp @a 7.5 " + (FLOOR_Y + 4) + " -0.5 180 30");
		context.waitTicks(10);
		boolean opened = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			ShipEntity ship = ShipManager.get(level).nearest(Vec3.atCenterOf(DECK), 8.0).orElse(null);
			if (ship == null || ship.blockEntityHost() == null) {
				return false;
			}
			GridContext shipContext = ship.blockEntityHost().context();
			BlockPos first = null;
			for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
				if (blockEntity instanceof BatteryBlockEntity battery) {
					if (first == null) {
						first = battery.gridPos();
						battery.setCustomName("Réserve");
					} else {
						battery.addGroup("Propulsion");
						battery.addGroup("Secours");
					}
				}
			}
			return first != null && BlockConfigService.open(player(minecraftServer), shipContext, first);
		});
		if (!opened) {
			throw new AssertionError("Écran de configuration d'une batterie de vaisseau non ouvert");
		}
		context.waitForScreen(BlockConfigScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> {
			CompoundTag state = ClientBlockScreens.state(containerId);
			return state != null && BlockConfigService.strings(state, BlockConfigService.KNOWN_GROUPS).contains("Secours");
		}, 100);
		context.waitTicks(3);
		Shots.take(context, "config_03_vaisseau");
		closeScreen(context);
	}

	private static void closeScreen(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}
}
