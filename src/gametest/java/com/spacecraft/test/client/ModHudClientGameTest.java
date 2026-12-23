package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.gps.ClientGps;
import com.spacecraft.client.hud.ModHud;
import com.spacecraft.client.hud.SuitAlerts;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientToolbar;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.survival.SuitState;
import com.spacecraft.test.mixin.HudOverlayAccessor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Util;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;

/**
 * Touche « masquer / afficher les interfaces du mod » (F7, {@link ModHud}), captures dans build/run/clientGameTest/screenshots :
 * <ul>
 *   <li>dans l'espace, alerte d'oxygène critique : panneau de la combinaison, panneau de navigation, marqueurs de la Terre et du
 *       Soleil et alerte ({@code hud_01}) ; F7 : plus rien du mod, le HUD vanilla et le message d'action restent ({@code hud_02}),
 *       le bip des alertes critiques continue ; N pressée pendant ce temps garde son effet au retour ({@code hud_03}, puis
 *       {@code hud_04} avec N rappuyée) ;</li>
 *   <li>en jetpack, la touche bascule aussi ;</li>
 *   <li>au poste de pilotage, barre d'outils du poste non vide ({@code hud_05}) : F7 rend sa place à la barre vanilla
 *       ({@code hud_06}), le chiffre 1 déclenche toujours l'emplacement du poste ; retour ({@code hud_07}) ;</li>
 *   <li>choix écrit dans {@code config/spacecraft-client.properties}, relu au lancement ({@link ModHud#reload}) et gardé à la
 *       partie suivante, avec un rappel au-dessus de la barre ({@code hud_08}, puis {@code hud_09} après F7).</li>
 * </ul>
 * Les interfaces sont toujours rendues visibles à la fin, même en cas d'échec : les autres tests en ont besoin.
 */
public class ModHudClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			ModHud.setHidden(false);
		});
		try {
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

				space(context, server);
				jetpack(context, server);
				piloting(context, server, world);
				// Partie quittée interfaces masquées.
				toggle(context, true);
			}
			persistence(context);
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				world.getServer().runCommand("gamemode survival @a");
				// Rappel en arrivant : interfaces masquées, et la touche qui les rend.
				context.waitFor(minecraft -> "message.spacecraft.hud.hidden_reminder".equals(overlayKey(minecraft)), 100);
				context.waitTicks(20);
				expect(context, true, "à la partie suivante");
				Shots.take(context, "hud_08_partie_suivante_masque");
				toggle(context, false);
				context.waitTicks(5);
				Shots.take(context, "hud_09_partie_suivante_affiche");
				expectFile(context, false);
			}
		} finally {
			context.runOnClient(minecraft -> ModHud.setHidden(false));
		}
	}

	// --- Espace : combinaison, navigation, marqueurs, alerte -----------------------------------------------------

	private static void space(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
		server.runCommand("execute in spacecraft:space run tp @a 0.5 75 0.5 -90 -10");
		server.runCommand("spacecraft suit @a set oxygen 8");
		context.waitTicks(10);
		SuitAlerts.Alert alert = context.computeOnClient(minecraft -> SuitAlerts.current(minecraft.player));
		if (alert != SuitAlerts.Alert.OXYGEN_CRITICAL) {
			throw new AssertionError("Alerte attendue OXYGEN_CRITICAL, affichée " + alert);
		}
		int gpsMarkers = context.computeOnClient(minecraft -> ClientGps.spaceMarkers(minecraft.level, minecraft.player.getEyePosition()).size());
		if (gpsMarkers == 0 || !context.computeOnClient(minecraft -> ClientGps.visible())) {
			throw new AssertionError("Marqueurs fixes de l'espace absents : " + gpsMarkers);
		}
		blinkShot(context, "hud_01_espace_visible");

		toggle(context, true);
		expectFile(context, true);
		// Bip des alertes critiques (toutes les 2 s) : il continue interfaces masquées.
		int beeps = context.computeOnClient(minecraft -> SuitAlerts.beeps);
		context.waitTicks(45);
		int beepsHidden = context.computeOnClient(minecraft -> SuitAlerts.beeps);
		if (beepsHidden <= beeps) {
			throw new AssertionError("Plus de bip d'alerte critique interfaces masquées : " + beeps + " -> " + beepsHidden);
		}
		blinkShot(context, "hud_02_espace_masque");

		// N pendant que tout est masqué : les marqueurs restent masqués au retour, N les rend.
		context.getInput().pressKey(ModKeyMappings.GPS_TOGGLE);
		context.waitTicks(2);
		toggle(context, false);
		if (context.computeOnClient(minecraft -> ClientGps.visible())) {
			throw new AssertionError("La touche N a perdu son effet au retour des interfaces");
		}
		blinkShot(context, "hud_03_espace_retour_gps_masques");
		context.getInput().pressKey(ModKeyMappings.GPS_TOGGLE);
		context.waitTicks(2);
		if (!context.computeOnClient(minecraft -> ClientGps.visible())) {
			throw new AssertionError("Marqueurs GPS non rendus par N");
		}
		blinkShot(context, "hud_04_espace_retour");

		server.runCommand("spacecraft suit @a fill");
		server.runCommand("spacecraft space return @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() != SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
		server.runCommand("tp @a 0.5 -60 0.5 0 15");
		context.waitTicks(10);
	}

	// --- Jetpack ------------------------------------------------------------------------------------------

	private static void jetpack(ClientGameTestContext context, TestServerContext server) {
		context.getInput().pressKey(ModKeyMappings.JETPACK);
		context.waitFor(minecraft -> ClientSuit.has(minecraft.player, SuitState.JETPACK_ON), 20);
		context.getInput().holdKeyFor(options -> options.keyJump, 10);
		toggle(context, true);
		toggle(context, false);
		context.getInput().pressKey(ModKeyMappings.JETPACK);
		context.waitFor(minecraft -> !ClientSuit.has(minecraft.player, SuitState.JETPACK_ON), 20);
		context.waitTicks(30);
	}

	// --- Poste de pilotage ---------------------------------------------------------------------------------

	/** Petit vaisseau au sol : panneaux de la combinaison et du pilote, barre d'outils du poste (batterie, amortisseurs). */
	private static void piloting(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		int y = -59;
		server.runCommand("fill -2 " + (y - 1) + " 8 2 " + (y - 1) + " 10 spacecraft:light_armor_block");
		server.runCommand("setblock 0 " + y + " 9 spacecraft:cockpit[orientation=south_up]");
		server.runCommand("setblock 1 " + y + " 9 spacecraft:battery[orientation=south_up]");
		server.runCommand("setblock -1 " + y + " 9 spacecraft:hydrogen_tank[facing=south]");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 0 " + y + " 9");
		context.waitTicks(10);
		String seated = server.computeOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			ShipEntity ship = ShipManager.get(player.level()).ships().iterator().next();
			if (ship.blockEntityHost() == null) {
				return "pas de blocs à inventaire";
			}
			CockpitBlockEntity cockpit = null;
			BatteryBlockEntity battery = null;
			for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
				if (blockEntity instanceof CockpitBlockEntity found) {
					cockpit = found;
				} else if (blockEntity instanceof BatteryBlockEntity found) {
					battery = found;
					found.setStored(found.capacity());
				}
			}
			if (cockpit == null || battery == null) {
				return "poste ou batterie absents";
			}
			cockpit.setToolbar(ActionList.EMPTY
				.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(battery.blockId()), "onoff")))
				.with(1, Optional.of(new ActionSlot(ActionTarget.GridRef.INSTANCE, "dampeners_toggle"))));
			BlockPos seat = BlockPos.containing(ship.getTransform().toLocal(new Vec3(0.5, y + 0.5, 9.5)));
			InteractionResult result = ship.trySeat(player, seat);
			return result.toString();
		});
		SpaceCraft.LOGGER.info("[ModHudTest] assis au poste : {}", seated);
		context.waitFor(minecraft -> PilotView.pilotedShip() != null && ClientToolbar.active(), 100);
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "hud_05_poste_visible");

		toggle(context, true);
		if (context.computeOnClient(minecraft -> PilotView.pilotedShip() == null)) {
			throw new AssertionError("La touche des interfaces a fait quitter le poste");
		}
		context.waitTicks(5);
		Shots.take(context, "hud_06_poste_masque");
		// Barre du poste masquée : le chiffre 1 déclenche toujours son emplacement (batterie), pas l'emplacement vanilla.
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(4));
		int triggers = context.computeOnClient(minecraft -> ClientToolbar.triggers);
		context.getInput().pressKey(options -> options.keyHotbarSlots[0]);
		context.waitTicks(3);
		int triggersAfter = context.computeOnClient(minecraft -> ClientToolbar.triggers);
		int selected = context.computeOnClient(minecraft -> minecraft.player.getInventory().getSelectedSlot());
		if (triggersAfter != triggers + 1 || selected != 4) {
			throw new AssertionError("Chiffre 1 interfaces masquées : déclenchements " + triggers + " -> " + triggersAfter + ", emplacement vanilla 4 -> "
				+ selected);
		}
		toggle(context, false);
		context.waitTicks(5);
		Shots.take(context, "hud_07_poste_retour");
	}

	// --- Mémorisation --------------------------------------------------------------------------------------

	/** Fichier écrit à la bascule, relu comme au lancement du jeu : il fait foi, pas l'état en mémoire. */
	private static void persistence(ClientGameTestContext context) {
		expectFile(context, true);
		Path file = context.computeOnClient(minecraft -> ModHud.file());
		try {
			String saved = Files.readString(file);
			Files.writeString(file, saved.replace("hudHidden=true", "hudHidden=false"));
			context.runOnClient(minecraft -> ModHud.reload());
			expect(context, false, "fichier relu (false)");
			Files.writeString(file, saved);
			context.runOnClient(minecraft -> ModHud.reload());
			expect(context, true, "fichier relu (true)");
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	// --- Outils --------------------------------------------------------------------------------------------

	/** Une pression de F7 : état attendu et message d'action correspondant. */
	private static void toggle(ClientGameTestContext context, boolean expectedHidden) {
		context.getInput().pressKey(ModKeyMappings.HUD_TOGGLE);
		context.waitTicks(2);
		expect(context, expectedHidden, "après F7");
		String key = context.computeOnClient(minecraft -> overlayKey(minecraft));
		String expectedKey = expectedHidden ? "message.spacecraft.hud.hidden" : "message.spacecraft.hud.shown";
		if (!expectedKey.equals(key)) {
			throw new AssertionError("Message d'action attendu " + expectedKey + ", affiché " + key);
		}
	}

	private static String overlayKey(Minecraft minecraft) {
		Component message = ((HudOverlayAccessor) minecraft.gui.hud).spacecrafttest$overlayMessage();
		return message != null && message.getContents() instanceof TranslatableContents contents ? contents.getKey() : String.valueOf(message);
	}

	private static void expect(ClientGameTestContext context, boolean expectedHidden, String when) {
		boolean hidden = context.computeOnClient(minecraft -> ModHud.hidden());
		if (hidden != expectedHidden) {
			throw new AssertionError("Interfaces du mod " + (hidden ? "masquées" : "affichées") + " " + when);
		}
	}

	private static void expectFile(ClientGameTestContext context, boolean expectedHidden) {
		Path file = context.computeOnClient(minecraft -> ModHud.file());
		try {
			String text = Files.readString(file);
			if (!text.contains("hudHidden=" + expectedHidden)) {
				throw new AssertionError("Fichier " + file + " sans hudHidden=" + expectedHidden + " :\n" + text);
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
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
}
