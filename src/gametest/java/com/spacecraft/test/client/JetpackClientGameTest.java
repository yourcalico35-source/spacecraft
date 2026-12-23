package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * Jetpack en solo (P5, étapes 3 et 11), captures dans build/run/clientGameTest/screenshots : X l'allume, saut maintenu
 * 20 ticks puis relâché, les amortisseurs tiennent l'altitude (±0,05 sur 200 ticks) et annulent la vitesse horizontale ;
 * en avançant, la vitesse plafonne à 1,0 bloc/tick ; descente (C) ; élytres sans vol plané jetpack allumé ; dans
 * l'espace (apesanteur), amortisseurs coupés (Z), la vitesse se conserve ; puis le jetpack à bord d'un vaisseau en vol
 * ({@link JetpackShipScenario}).
 */
public class JetpackClientGameTest implements FabricClientGameTest {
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
			server.runCommand("tp @a 0.5 -60 0.5 0 10");
			context.waitTicks(10);
			Shots.take(context, "jetpack_01_sol");

			toggleJetpack(context, server, true);
			takeOffAndHover(context);
			Shots.take(context, "jetpack_02_stationnaire");
			forwardIsCapped(context);
			Shots.take(context, "jetpack_03_vol");
			descend(context);
			elytraDoesNotGlide(context, server);
			weightlessDrift(context, server);
			JetpackShipScenario.run(context, server, () -> world.getConnection().waitForChunksRender(), "jetpack");
		}
	}

	static void toggleJetpack(ClientGameTestContext context, TestServerContext server, boolean on) {
		boolean current = context.computeOnClient(minecraft -> ClientSuit.has(minecraft.player, SuitState.JETPACK_ON));
		if (current != on) {
			context.getInput().pressKey(ModKeyMappings.JETPACK);
		}
		context.waitTicks(2);
		boolean predicted = context.computeOnClient(minecraft -> ClientSuit.has(minecraft.player, SuitState.JETPACK_ON));
		if (predicted != on) {
			throw new AssertionError("Prédiction du jetpack : " + predicted);
		}
		waitForServer(context, server, SuitState.JETPACK_ON, on);
	}

	/** Attend (au plus 20 ticks) que l'état serveur de la bascule vaille {@code on}. */
	static void waitForServer(ClientGameTestContext context, TestServerContext server, byte toggle, boolean on) {
		for (int tick = 0; tick < 20; tick++) {
			if (server.computeOnServer(s -> serverHas(s.getPlayerList().getPlayers().getFirst(), toggle)) == on) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("Bascule " + toggle + " non appliquée par le serveur en 20 ticks");
	}

	static boolean serverHas(ServerPlayer player, byte toggle) {
		return SuitService.runtime(player).has(toggle);
	}

	/** Décollage (saut maintenu 20 ticks) puis vol stationnaire : altitude tenue et vitesse horizontale nulle. */
	private static void takeOffAndHover(ClientGameTestContext context) {
		double ground = context.computeOnClient(minecraft -> minecraft.player.getY());
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(20);
		context.getInput().releaseKey(options -> options.keyJump);
		context.waitTicks(30);
		double start = y(context);
		double min = start;
		double max = start;
		double horizontal = 0.0;
		for (int tick = 0; tick < 200; tick++) {
			context.waitTick();
			double y = y(context);
			min = Math.min(min, y);
			max = Math.max(max, y);
			horizontal = Math.max(horizontal, context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement().horizontalDistance()));
		}
		log(context, "stationnaire");
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[JetpackTest] décollage à %.2f blocs du sol, altitude %.3f – %.3f, vitesse horizontale max %.5f",
			start - ground, min, max, horizontal));
		if (start - ground < 1.0) {
			throw new AssertionError(String.format(Locale.ROOT, "Le jetpack n'a pas décollé : %.2f blocs", start - ground));
		}
		if (max - min > 0.1 || Math.abs(max - start) > 0.05 || Math.abs(min - start) > 0.05) {
			throw new AssertionError(String.format(Locale.ROOT, "Vol stationnaire instable : %.3f – %.3f (départ %.3f)", min, max, start));
		}
		if (horizontal > 1.0e-3) {
			throw new AssertionError("Vitesse horizontale en vol stationnaire : " + horizontal);
		}
	}

	/** Avancer 40 ticks : la vitesse plafonne à 1,0 bloc/tick ; relâché, les amortisseurs arrêtent le joueur. */
	private static void forwardIsCapped(ClientGameTestContext context) {
		double startY = y(context);
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(40);
		double speed = context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement().horizontalDistance());
		context.getInput().releaseKey(options -> options.keyUp);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[JetpackTest] vitesse après 40 ticks : %.4f bloc/tick, dérive verticale %.3f", speed,
			y(context) - startY));
		if (Math.abs(speed - 1.0) > 0.01) {
			throw new AssertionError("Vitesse plafonnée attendue à 1,0 bloc/tick : " + speed);
		}
		context.waitTicks(30);
		double after = context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement().horizontalDistance());
		if (after > 1.0e-3) {
			throw new AssertionError("Les amortisseurs n'ont pas arrêté le joueur : " + after);
		}
	}

	/** Descente (C) jusqu'au sol, sans dégâts de chute. */
	private static void descend(ClientGameTestContext context) {
		float health = context.computeOnClient(minecraft -> minecraft.player.getHealth());
		context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
		context.waitFor(minecraft -> minecraft.player.onGround(), 200);
		context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
		context.waitTicks(10);
		float after = context.computeOnClient(minecraft -> minecraft.player.getHealth());
		if (after < health) {
			throw new AssertionError("Dégâts à l'atterrissage en jetpack : " + health + " → " + after);
		}
	}

	/** Élytres portées, jetpack allumé : un saut dans le vide ne déclenche pas le vol plané. */
	private static void elytraDoesNotGlide(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA)));
		server.runCommand("tp @a 0.5 -40 0.5");
		context.waitTicks(5);
		context.getInput().pressKey(options -> options.keyJump);
		context.waitTicks(3);
		context.getInput().pressKey(options -> options.keyJump);
		context.waitTicks(10);
		boolean gliding = context.computeOnClient(minecraft -> minecraft.player.isFallFlying());
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY));
		if (gliding) {
			throw new AssertionError("Vol plané déclenché alors que le jetpack est allumé");
		}
		context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
		context.waitFor(minecraft -> minecraft.player.onGround(), 200);
		context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
	}

	/** Dans l'espace : vol stationnaire sans gravité, puis amortisseurs coupés : la vitesse se conserve. */
	private static void weightlessDrift(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
		server.runCommand("execute in spacecraft:space run tp @a 0.5 75 0.5 -90 0");
		context.waitTicks(10);
		double gravity = context.computeOnClient(minecraft -> minecraft.player.getGravity());
		if (gravity != 0.0) {
			throw new AssertionError("Gravité dans l'espace : " + gravity);
		}
		// Amortisseurs coupés (Z), poussée vers l'avant 4 ticks, puis relâchée : dérive à vitesse constante.
		context.getInput().pressKey(ModKeyMappings.DAMPENERS);
		context.waitTicks(3);
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(4);
		context.getInput().releaseKey(options -> options.keyUp);
		context.waitTicks(2);
		Vec3 before = context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement());
		context.waitTicks(20);
		Vec3 after = context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement());
		boolean dampeners = context.computeOnClient(minecraft -> ClientSuit.has(minecraft.player, SuitState.DAMPENERS_ON));
		SpaceCraft.LOGGER.info("[JetpackTest] apesanteur, amortisseurs {} : vitesse {} puis {}", dampeners, before, after);
		Shots.take(context, "jetpack_04_apesanteur");
		if (dampeners || before.length() < 0.2 || before.distanceTo(after) > 1.0e-3) {
			throw new AssertionError("Dérive en apesanteur : amortisseurs " + dampeners + ", vitesse " + before + " puis " + after);
		}
		// Amortisseurs remis : arrêt.
		context.getInput().pressKey(ModKeyMappings.DAMPENERS);
		context.waitTicks(30);
		double stopped = context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement().length());
		if (stopped > 1.0e-3) {
			throw new AssertionError("Amortisseurs remis : vitesse résiduelle " + stopped);
		}
		Shots.take(context, "jetpack_05_espace_stationnaire");
		server.runCommand("spacecraft space return @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() != SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
	}

	static double y(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> minecraft.player.getY());
	}

	static void log(ClientGameTestContext context, String phase) {
		String state = context.computeOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			return String.format(Locale.ROOT, "%s : position %s, vitesse %s, poussée %.3f, H2 %.2f L, énergie %.4f", phase, player.position(),
				player.getDeltaMovement(), ClientSuit.throttle(), ClientSuit.snapshot(player).hydrogen(), ClientSuit.snapshot(player).energy());
		});
		SpaceCraft.LOGGER.info("[JetpackTest] {}", state);
	}
}
