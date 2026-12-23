package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.hud.SuitAlerts;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.screen.GasGeneratorScreen;
import com.spacecraft.client.screen.MachineScreen;
import com.spacecraft.client.screen.MedicalRoomScreen;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GasGeneratorBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.item.GasBottleItem;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Util;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * Combinaison en solo (P5, étapes 2 et 11), captures dans build/run/clientGameTest/screenshots : J, X et Z basculent
 * l'état prédit tout de suite et l'état du serveur en moins de 10 ticks ; HUD au sol ; écrans du générateur O2/H2, de la
 * salle médicale et du kit de survie ; dans l'espace, le casque se ferme seul ; alerte d'oxygène critique ; casque rouvert
 * dans le vide : asphyxie ; aux commandes d'un vaisseau, les panneaux de la combinaison et du pilote ne se chevauchent pas.
 */
public class SuitClientGameTest implements FabricClientGameTest {
	private static final int ROW_Z = 4;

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
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			server.runCommand("tp @a 0.5 -60 0.5 0 15");
			context.waitTicks(10);

			toggles(context, server);
			Shots.take(context, "suit_01_hud_sol");
			base(context, server, world);
			space(context, server);
			piloting(context, server, world);
		}
	}

	// --- Bascules ---------------------------------------------------------------------------------------

	private static void toggles(ClientGameTestContext context, TestServerContext server) {
		flip(context, server, ModKeyMappings.HELMET, SuitState.HELMET_CLOSED, true);
		flip(context, server, ModKeyMappings.JETPACK, SuitState.JETPACK_ON, true);
		flip(context, server, ModKeyMappings.DAMPENERS, SuitState.DAMPENERS_ON, false);
		flip(context, server, ModKeyMappings.HELMET, SuitState.HELMET_CLOSED, false);
		flip(context, server, ModKeyMappings.JETPACK, SuitState.JETPACK_ON, false);
		flip(context, server, ModKeyMappings.DAMPENERS, SuitState.DAMPENERS_ON, true);
	}

	/** Une pression : prédiction immédiate, état serveur et instantané client en 10 ticks au plus. */
	private static void flip(ClientGameTestContext context, TestServerContext server, KeyMapping key, byte toggle, boolean expected) {
		context.getInput().pressKey(key);
		context.waitTicks(1);
		boolean predicted = context.computeOnClient(minecraft -> ClientSuit.has(minecraft.player, toggle));
		if (predicted != expected) {
			throw new AssertionError("Prédiction de " + key.getName() + " : " + predicted);
		}
		for (int tick = 0; tick <= 10; tick++) {
			boolean onServer = server.computeOnServer(s -> SuitService.runtime(s.getPlayerList().getPlayers().getFirst()).has(toggle));
			boolean snapshot = context.computeOnClient(minecraft -> ClientSuit.snapshot(minecraft.player).has(toggle));
			if (onServer == expected && snapshot == expected) {
				SpaceCraft.LOGGER.info("[SuitTest] {} : {} appliqué par le serveur en {} tick(s)", key.getName(), expected, tick + 1);
				return;
			}
			context.waitTick();
		}
		throw new AssertionError(key.getName() + " : état serveur non appliqué en 10 ticks");
	}

	// --- Base de survie ----------------------------------------------------------------------------------

	/** Rangée devant le joueur : réservoir d'O2, générateur, réservoir d'H2, batterie, salle médicale, kit de survie. */
	private static void base(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		int y = -60;
		server.runCommand("setblock -4 " + y + " " + ROW_Z + " spacecraft:oxygen_tank[facing=north]");
		server.runCommand("setblock -3 " + y + " " + ROW_Z + " spacecraft:oxygen_hydrogen_generator[facing=north]");
		server.runCommand("setblock -2 " + y + " " + ROW_Z + " spacecraft:hydrogen_tank[facing=north]");
		server.runCommand("setblock -1 " + y + " " + ROW_Z + " spacecraft:battery[orientation=north_up]");
		server.runCommand("setblock 0 " + y + " " + ROW_Z + " spacecraft:medical_room[facing=north]");
		server.runCommand("setblock 1 " + y + " " + ROW_Z + " spacecraft:survival_kit[orientation=north_up]");
		server.runCommand("setblock 2 " + y + " " + ROW_Z + " spacecraft:hydrogen_engine[facing=north]");
		server.runCommand("setblock 3 " + y + " " + ROW_Z + " spacecraft:hydrogen_thruster[orientation=north_up]");
		context.waitTicks(3);
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			((BatteryBlockEntity) player.level().getBlockEntity(new BlockPos(-1, y, ROW_Z))).setStored(BlockDefinitions.BATTERY.capacityMWh());
			((GasTankBlockEntity) player.level().getBlockEntity(new BlockPos(-4, y, ROW_Z))).setGasAmount(GasType.OXYGEN, 12_400);
			((GasGeneratorBlockEntity) player.level().getBlockEntity(new BlockPos(-3, y, ROW_Z))).setItem(GasGeneratorBlockEntity.SLOT_ICE,
				new ItemStack(Items.PACKED_ICE, 12));
			player.setHealth(12.0F);
			SuitService.runtime(player).setEnergy(0.6);
		});
		server.runCommand("tp @a 0.0 -59 -2.5 0 15");
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "suit_02_blocs_survie");
		server.runCommand("tp @a 0.5 -60 2.5 0 25");
		context.waitTicks(40);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "suit_02b_base");

		open(context, server, new BlockPos(-3, y, ROW_Z));
		context.waitForScreen(GasGeneratorScreen.class);
		context.waitTicks(20);
		// Cases à bouteilles : remplies sous les yeux du joueur, en une seconde.
		server.runOnServer(s -> {
			GasGeneratorBlockEntity generator = (GasGeneratorBlockEntity) s.overworld().getBlockEntity(new BlockPos(-3, y, ROW_Z));
			for (int i = 0; i < 4; i++) {
				ItemStack bottle = new ItemStack(i == 1 ? ModItems.HYDROGEN_BOTTLE : ModItems.OXYGEN_BOTTLE);
				GasBottleItem.setLitres(bottle, 20.0 * i);
				generator.setItem(GasGeneratorBlockEntity.SLOT_BOTTLES + i, bottle);
			}
		});
		// Souris hors du panneau : pas d'infobulle devant les cases.
		context.getInput().setCursorPos(5, 5);
		context.waitTicks(8);
		Shots.take(context, "suit_03_ecran_generateur");
		context.waitTicks(25);
		Shots.take(context, "suit_03b_ecran_generateur_bouteilles_pleines");
		context.runOnClient(minecraft -> {
			for (int i = 0; i < 4; i++) {
				ItemStack bottle = minecraft.player.containerMenu.getSlot(GasGeneratorBlockEntity.SLOT_BOTTLES + i).getItem();
				if (!(bottle.getItem() instanceof GasBottleItem) || GasBottleItem.isFillable(bottle)) {
					throw new AssertionError("Case à bouteille " + i + " : " + bottle + ", " + GasBottleItem.litres(bottle) + " L");
				}
			}
		});
		close(context);

		open(context, server, new BlockPos(0, y, ROW_Z));
		context.waitForScreen(MedicalRoomScreen.class);
		context.waitTicks(30);
		boolean treating = server.computeOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			return (SuitService.runtime(player).status() & SuitState.TREATED) != 0;
		});
		Shots.take(context, "suit_04_ecran_salle_medicale");
		// Bouton « Définir comme point de réapparition ».
		context.runOnClient(minecraft -> minecraft.gameMode.handleInventoryButtonClick(minecraft.player.containerMenu.containerId, 0));
		context.waitTicks(5);
		Shots.take(context, "suit_05_salle_medicale_liee");
		close(context);
		boolean linked = server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getRespawnConfig() != null);
		SpaceCraft.LOGGER.info("[SuitTest] salle médicale : soin {}, point de réapparition {}", treating, linked);
		if (!treating || !linked) {
			throw new AssertionError("Salle médicale : soin " + treating + ", lien " + linked);
		}

		open(context, server, new BlockPos(1, y, ROW_Z));
		context.waitForScreen(MachineScreen.class);
		context.waitTicks(20);
		Shots.take(context, "suit_06_ecran_kit");
		close(context);
	}

	private static void open(ClientGameTestContext context, TestServerContext server, BlockPos pos) {
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.openMenu((MenuProvider) player.level().getBlockEntity(pos));
		});
	}

	private static void close(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(2);
	}

	// --- Espace ---------------------------------------------------------------------------------------

	private static void space(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
		boolean helmet = server.computeOnServer(s -> SuitService.runtime(s.getPlayerList().getPlayers().getFirst()).has(SuitState.HELMET_CLOSED));
		boolean predicted = context.computeOnClient(minecraft -> ClientSuit.has(minecraft.player, SuitState.HELMET_CLOSED));
		if (!helmet || !predicted) {
			throw new AssertionError("Casque fermé automatiquement dans l'espace : serveur " + helmet + ", client " + predicted);
		}
		server.runCommand("execute in spacecraft:space run tp @a 0.5 75 0.5 -90 -10");
		context.waitTicks(10);
		Shots.take(context, "suit_07_espace_casque_ferme");

		server.runCommand("spacecraft suit @a set oxygen 8");
		context.waitTicks(5);
		expectAlert(context, SuitAlerts.Alert.OXYGEN_CRITICAL);
		blinkShot(context, "suit_08_alerte_oxygene");

		// Casque rouvert dans le vide : asphyxie (alerte et dégâts).
		context.getInput().pressKey(ModKeyMappings.HELMET);
		context.waitTicks(25);
		expectAlert(context, SuitAlerts.Alert.ASPHYXIA);
		blinkShot(context, "suit_09_asphyxie");
		float health = context.computeOnClient(minecraft -> minecraft.player.getHealth());
		context.getInput().pressKey(ModKeyMappings.HELMET);
		server.runCommand("spacecraft suit @a fill");
		context.waitTicks(10);
		if (health >= 20.0F) {
			throw new AssertionError("Aucun dégât d'asphyxie casque ouvert dans le vide");
		}
		server.runCommand("spacecraft space return @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() != SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
	}

	private static void expectAlert(ClientGameTestContext context, SuitAlerts.Alert expected) {
		SuitAlerts.Alert alert = context.computeOnClient(minecraft -> SuitAlerts.current(minecraft.player));
		if (alert != expected) {
			throw new AssertionError("Alerte attendue " + expected + ", affichée " + alert);
		}
	}

	/** Capture pendant la phase allumée du clignotement (2 Hz) des alertes et des jauges basses. */
	private static void blinkShot(ClientGameTestContext context, String name) {
		context.waitFor(minecraft -> {
			long millis = Util.getMillis();
			return (millis / 250L) % 2L == 0L && millis % 250L < 90L;
		}, 100);
		Shots.take(context, name);
	}

	// --- Pilotage --------------------------------------------------------------------------------------

	/** Assis aux commandes d'un petit vaisseau : panneau de la combinaison en haut, celui du pilote dessous. */
	private static void piloting(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		int y = -59;
		server.runCommand("fill -2 " + (y - 1) + " 8 2 " + (y - 1) + " 10 spacecraft:light_armor_block");
		server.runCommand("setblock 0 " + y + " 9 spacecraft:cockpit[orientation=south_up]");
		server.runCommand("setblock 1 " + y + " 9 spacecraft:battery[orientation=south_up]");
		server.runCommand("setblock -1 " + y + " 9 spacecraft:hydrogen_tank[facing=south]");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 0 " + y + " 9");
		context.waitTicks(10);
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			ShipEntity ship = ShipManager.get(player.level()).ships().iterator().next();
			BlockPos cockpit = BlockPos.containing(ship.getTransform().toLocal(new Vec3(0.5, y + 0.5, 9.5)));
			ship.trySeat(player, cockpit);
		});
		context.waitFor(minecraft -> PilotView.pilotedShip() != null, 100);
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "suit_10_pilotage_deux_panneaux");
	}
}
