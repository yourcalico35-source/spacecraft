package com.spacecraft.test.client;

import com.spacecraft.client.screen.BatteryScreen;
import com.spacecraft.client.screen.MachineScreen;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import java.util.List;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Vitrine visuelle : pose le contenu du mod devant la caméra, monte une petite base (énergie,
 * convoyeurs, machines) et capture les écrans (build/run/clientGameTest/screenshots).
 * Sert à vérifier modèles, textures et interfaces sans jouer.
 */
public class SpaceCraftClientGameTest implements FabricClientGameTest {
	private static final BlockPos SURVIVAL_KIT = new BlockPos(-3, -60, -5);
	/** Case principale de la raffinerie (2×4×2, bouche au sud) : pied au sol en y = −60, cases x −5..−4, z −6..−5. */
	private static final BlockPos REFINERY = new BlockPos(-4, -59, -5);
	private static final BlockPos ASSEMBLER = new BlockPos(1, -60, -5);
	private static final BlockPos BATTERY = new BlockPos(3, -60, -5);
	private static final BlockPos CARGO = new BlockPos(0, -60, -6);
	/** Charge de la batterie rangée dans le cargo (35 % d'une batterie de base), pour l'infobulle. */
	private static final double ITEM_CHARGE = 0.35 * BlockDefinitions.BATTERY.capacityMWh();
	/** Emplacement du cargo qui reçoit cette batterie. */
	private static final int TOOLTIP_SLOT = 5;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("tp @a 0 -60 0 180 25");

			showcase(context, world, server);
			buildBase(server);
			context.waitTicks(40);
			world.getConnection().waitForChunksRender();
			Shots.take(context, "spacecraft_base");

			openMenu(context, server, REFINERY);
			context.waitForScreen(MachineScreen.class);
			context.waitTicks(30);
			Shots.take(context, "spacecraft_ecran_raffinerie");
			closeScreen(context);

			server.runOnServer(minecraft -> ((MachineBlockEntity) blockEntity(minecraft.getPlayerList().getPlayers().getFirst(), ASSEMBLER)).enqueue(0, 3));
			openMenu(context, server, ASSEMBLER);
			context.waitForScreen(MachineScreen.class);
			context.waitTicks(30);
			Shots.take(context, "spacecraft_ecran_assembleur");
			closeScreen(context);

			openMenu(context, server, SURVIVAL_KIT);
			context.waitForScreen(MachineScreen.class);
			context.waitTicks(30);
			Shots.take(context, "spacecraft_ecran_kit_survie");
			closeScreen(context);

			openMenu(context, server, BATTERY);
			context.waitForScreen(BatteryScreen.class);
			context.waitTicks(30);
			Shots.take(context, "spacecraft_ecran_batterie");
			context.runOnClient(minecraft -> ((BatteryScreen) minecraft.gui.screen()).showGridTab());
			context.waitTicks(5);
			Shots.take(context, "spacecraft_ecran_batterie_grille");
			closeScreen(context);

			openMenu(context, server, CARGO);
			context.waitForScreen(ContainerScreen.class);
			context.waitTicks(5);
			Shots.take(context, "spacecraft_ecran_cargo");
			hoverCargoSlot(context, TOOLTIP_SLOT);
			context.waitTicks(5);
			Shots.take(context, "spacecraft_infobulle_batterie");
			closeScreen(context);
			checkEnergyTooltips(context);

			// Bilan dans le chat : le joueur vise la batterie et lance la commande.
			server.runCommand("tp @a 3.5 -60 -2.5 180 35");
			context.waitTicks(5);
			context.runOnClient(minecraft -> minecraft.player.connection.sendCommand("spacecraft grid info"));
			context.waitTicks(10);
			Shots.take(context, "spacecraft_commande_grille");
		}
	}

	/** Rangée de blocs devant la caméra. */
	private static void showcase(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		String[] blocks = {
			"light_armor_block", "heavy_armor_block", "window_block", "light_armor_slope",
			"nickel_ore", "silicon_ore", "cobalt_ore", "magnesium_ore",
			"silver_ore", "deepslate_platinum_ore", "deepslate_uranium_ore"
		};
		for (int i = 0; i < blocks.length; i++) {
			server.runCommand("setblock " + (i - 5) + " -60 -7 spacecraft:" + blocks[i]);
		}
		String[] functional = {
			"survival_kit[orientation=south_up]", "battery[orientation=south_up,charge=3]", "solar_panel", "advanced_solar_panel",
			"small_cargo_container[facing=south]", "large_cargo_container[facing=south]", "conveyor_junction"
		};
		for (int i = 0; i < functional.length; i++) {
			server.runCommand("setblock " + (i - 5) + " -59 -7 spacecraft:" + functional[i]);
		}
		// Batterie avancée (2×2×2, façade au sud) au bout de la rangée : cases x 3..4, y −59..−58, z −8..−7.
		BlockPos advanced = new BlockPos(4, -59, -7);
		server.runCommand("setblock " + pos(advanced) + " spacecraft:advanced_battery[orientation=south_up,charge=2]");
		// Énergie au niveau montré (sinon la block entity recopie le niveau réel, 0, dans l'état : capture au hasard du tick).
		TestBatteries.charge(server, new BlockPos(1 - 5, -59, -7), 3);
		TestBatteries.charge(server, advanced, 2);
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "spacecraft_vitrine_blocs");
		server.runCommand("fill -6 -60 -8 6 -58 -7 air");
	}

	/**
	 * Kit de survie, raffinerie, assembleur et batterie en rangée (grille commune), cargo derrière
	 * relié par des tubes, panneaux solaires au-dessus de la batterie. Les blocs de plusieurs cases (raffinerie 2×4×2 à l'ouest du kit,
	 * assembleur 1×1×2) ont leurs galeries dans {@code MultiCellClientGameTest} ; ils ne sont pas dans la vitrine d'une case.
	 */
	private static void buildBase(TestServerContext server) {
		server.runCommand("setblock " + pos(SURVIVAL_KIT) + " spacecraft:survival_kit[orientation=south_up]");
		server.runCommand("setblock -2 -60 -5 spacecraft:conveyor_tube");
		server.runCommand("setblock -1 -60 -5 spacecraft:conveyor_tube");
		server.runCommand("setblock " + pos(REFINERY) + " spacecraft:refinery[orientation=south_up]");
		server.runCommand("setblock 0 -60 -5 spacecraft:conveyor_junction");
		server.runCommand("setblock " + pos(ASSEMBLER) + " spacecraft:assembler[orientation=south_up]");
		server.runCommand("setblock 2 -60 -5 spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(BATTERY) + " spacecraft:battery[orientation=south_up]");
		server.runCommand("setblock " + pos(CARGO) + " spacecraft:large_cargo_container[facing=south]");
		for (int x = 2; x <= 5; x++) {
			server.runCommand("setblock " + x + " -59 -5 spacecraft:solar_panel");
		}
		server.runCommand("item replace block " + pos(CARGO) + " container.0 with spacecraft:raw_nickel 32");
		server.runCommand("item replace block " + pos(CARGO) + " container.1 with minecraft:raw_iron 48");
		server.runCommand("item replace block " + pos(CARGO) + " container.2 with minecraft:iron_ingot 40");
		server.runCommand("item replace block " + pos(CARGO) + " container.3 with spacecraft:silicon_wafer 12");
		server.runCommand("item replace block " + pos(CARGO) + " container.4 with minecraft:cobblestone 64");
		server.runCommand("item replace block " + pos(CARGO) + " container." + TOOLTIP_SLOT + " with spacecraft:battery[spacecraft:stored_energy="
			+ ITEM_CHARGE + "]");
		server.runCommand("item replace block " + pos(CARGO) + " container." + (TOOLTIP_SLOT + 1) + " with spacecraft:advanced_solar_panel 4");
		server.runOnServer(minecraft -> {
			ServerPlayer player = minecraft.getPlayerList().getPlayers().getFirst();
			((BatteryBlockEntity) blockEntity(player, BATTERY)).setStored(0.35 * BlockDefinitions.BATTERY.capacityMWh());
		});
	}

	/** Curseur sur un emplacement de l'écran du grand cargo (6 rangées, sans livre de recettes) : son infobulle s'affiche. */
	private static void hoverCargoSlot(ClientGameTestContext context, int slot) {
		double[] cursor = context.computeOnClient(minecraft -> {
			int imageHeight = 114 + 6 * 18;
			int left = (minecraft.gui.screen().width - 176) / 2;
			int top = (minecraft.gui.screen().height - imageHeight) / 2;
			double scale = minecraft.getWindow().getGuiScale();
			return new double[]{(left + 8 + (slot % 9) * 18 + 8) * scale, (top + 18 + (slot / 9) * 18 + 8) * scale};
		});
		context.getInput().setCursorPos(cursor[0], cursor[1]);
	}

	/** Infobulles : charge et capacité (kWh) d'une batterie chargée, puissance crête d'un panneau avancé. */
	private static void checkEnergyTooltips(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			Item.TooltipContext tooltipContext = Item.TooltipContext.of(minecraft.level);
			ItemStack battery = new ItemStack(ModBlocks.BATTERY);
			battery.set(ModDataComponents.STORED_ENERGY, ITEM_CHARGE);
			String batteryText = tooltip(tooltipContext, battery, minecraft.player);
			if (!batteryText.contains("14.0 / 40.0 kWh") || !batteryText.contains("35%")) {
				throw new AssertionError("Infobulle de la batterie chargée : " + batteryText);
			}
			String panelText = tooltip(tooltipContext, new ItemStack(ModBlocks.ADVANCED_SOLAR_PANEL), minecraft.player);
			if (!panelText.contains("40.0 kW")) {
				throw new AssertionError("Infobulle du panneau solaire avancé : " + panelText);
			}
		});
	}

	private static String tooltip(Item.TooltipContext tooltipContext, ItemStack stack, Player player) {
		List<Component> lines = stack.getTooltipLines(tooltipContext, player, TooltipFlag.NORMAL);
		return lines.stream().map(Component::getString).collect(Collectors.joining(" | "));
	}

	private static void openMenu(ClientGameTestContext context, TestServerContext server, BlockPos pos) {
		server.runOnServer(minecraft -> {
			ServerPlayer player = minecraft.getPlayerList().getPlayers().getFirst();
			player.openMenu((MenuProvider) blockEntity(player, pos));
		});
	}

	private static void closeScreen(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			if (minecraft.player != null) {
				minecraft.player.closeContainer();
			}
		});
		context.waitTicks(2);
	}

	private static BlockEntity blockEntity(ServerPlayer player, BlockPos pos) {
		BlockEntity blockEntity = player.level().getBlockEntity(pos);
		if (blockEntity == null) {
			throw new AssertionError("Aucune block entity en " + pos);
		}
		return blockEntity;
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}
}
