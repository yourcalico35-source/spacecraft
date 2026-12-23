package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.client.suit.ZeroGravityDrift;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.survival.SuitState;
import java.util.Locale;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Dérive en apesanteur sans jetpack, scénario commun au test solo et au test sur serveur dédié (captures dans
 * build/run/clientGameTest/screenshots) : dans l'espace, jetpack éteint, on ne se déplace plus ; la vitesse se conserve,
 * seules les collisions l'arrêtent ; jetpack rallumé, on se déplace de nouveau ; même chose à bord d'un vaisseau sans
 * gravité, dans son repère ; dans la gravité de l'Overworld, on marche normalement.
 * <ul>
 *   <li>au repos, jetpack éteint : avancer, aller à gauche, sauter et sprinter, 20 ticks chacun : position inchangée ;</li>
 *   <li>lancé à 0,24 bloc/tick (jetpack, amortisseurs coupés), jetpack éteint : vitesse conservée à 1e-3 près sur 40 ticks,
 *       puis arrêt contre un mur ;</li>
 *   <li>vol rapide (1 bloc/tick) puis jetpack éteint : 40 ticks de dérive à vitesse conservée ; jetpack et amortisseurs
 *       rallumés : arrêt, puis l'avance fonctionne ;</li>
 *   <li>à bord d'un vaisseau immobile : au repos, entrées ignorées dans le repère local ; lancé puis jetpack éteint, vitesse
 *       locale conservée puis arrêt contre la paroi ;</li>
 *   <li>dans l'Overworld (gravité), jetpack éteint : la marche fonctionne.</li>
 * </ul>
 */
final class ZeroGravityDriftScenario {
	private static final double SPACE_Y = 75.0;
	/** Mur devant le joueur (sud) pour l'arrêt de la dérive lente. */
	private static final int WALL_Z = 14;
	/** Pont du vaisseau : x de 18 à 26, z de −4 à 4, y = 70 ; paroi au sud (z = 4) sur 3 blocs. */
	private static final int DECK_Y = 70;

	private ZeroGravityDriftScenario() {
	}

	/** Jetpack allumé (amortisseurs actifs) dans l'Overworld, puis dans l'espace, immobile, regard au sud. */
	static void setUp(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamerule advance_time false");
		server.runCommand("gamemode survival @a");
		server.runCommand("effect give @a minecraft:resistance infinite 4 true");
		JetpackClientGameTest.toggleJetpack(context, server, true);
		setDampeners(context, server, true);
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
		server.runCommand("execute in spacecraft:space run fill -4 " + ((int) SPACE_Y - 2) + " " + WALL_Z + " 4 " + ((int) SPACE_Y + 3) + " " + WALL_Z
			+ " minecraft:white_concrete");
		server.runCommand("execute in spacecraft:space run tp @a 0.5 " + SPACE_Y + " 0.5 0 0");
		context.waitTicks(20);
		waitForChunks.run();
		expect(speed(context) < 1.0e-6, "amortisseurs : immobile avant la dérive, vitesse " + speed(context));
	}

	/** Au repos, jetpack éteint : ni l'avance, ni le côté, ni le saut, ni le sprint ne déplacent le joueur. */
	static void restIgnoresInputs(ClientGameTestContext context, TestServerContext server) {
		JetpackClientGameTest.toggleJetpack(context, server, false);
		context.waitTicks(3);
		Vec3 start = position(context);
		holdFor(context, options -> options.keyUp, 20);
		holdFor(context, options -> options.keyLeft, 20);
		holdFor(context, options -> options.keyJump, 20);
		context.getInput().holdKey(options -> options.keySprint);
		holdFor(context, options -> options.keyUp, 20);
		context.getInput().releaseKey(options -> options.keySprint);
		context.waitTicks(3);
		Vec3 end = position(context);
		boolean drifting = context.computeOnClient(minecraft -> ZeroGravityDrift.isDrifting());
		SpaceCraft.LOGGER.info("[DriftTest] au repos, jetpack éteint, 80 ticks de touches : {} → {} (dérive {})", start, end, drifting);
		expect(drifting, "dérive non engagée en apesanteur jetpack éteint");
		expect(start.distanceTo(end) < 1.0e-3, "le joueur se déplace sans jetpack dans le vide : " + start + " → " + end);
	}

	/**
	 * Lancé à 0,24 bloc/tick vers le mur (jetpack, amortisseurs coupés), jetpack éteint : vitesse conservée à 1e-3 près sur
	 * 40 ticks, touches tenues ; puis arrêt contre le mur.
	 */
	static void slowDriftStopsAgainstTheWall(ClientGameTestContext context, TestServerContext server, String prefix) {
		JetpackClientGameTest.toggleJetpack(context, server, true);
		setDampeners(context, server, false);
		holdFor(context, options -> options.keyUp, 2);
		JetpackClientGameTest.toggleJetpack(context, server, false);
		context.waitTicks(2);
		Vec3 launch = velocity(context);
		expect(launch.z > 0.2, "lancement vers le mur trop lent : " + launch);
		double worst = 0.0;
		context.getInput().holdKey(options -> options.keyDown);
		for (int tick = 0; tick < 40; tick++) {
			context.waitTick();
			worst = Math.max(worst, velocity(context).distanceTo(launch));
		}
		context.getInput().releaseKey(options -> options.keyDown);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[DriftTest] dérive lente %s : écart de vitesse maximal %.2e sur 40 ticks (reculer tenu)",
			launch, worst));
		expect(worst < 1.0e-3, "vitesse non conservée en dérive : écart " + worst);
		Shots.take(context, prefix + "_01_derive");
		context.waitFor(minecraft -> minecraft.player.getDeltaMovement().z == 0.0, 60);
		double z = position(context).z;
		SpaceCraft.LOGGER.info("[DriftTest] arrêté contre le mur en z = {}", z);
		expect(Math.abs(z - (WALL_Z - 0.3)) < 1.0e-3, "arrêt contre le mur attendu en z = " + (WALL_Z - 0.3) + " : " + z);
	}

	/**
	 * Vol rapide au jetpack (1 bloc/tick vers le nord), jetpack éteint : 40 ticks de dérive à vitesse conservée ; jetpack et
	 * amortisseurs rallumés : arrêt ; puis l'avance fonctionne de nouveau.
	 */
	static void fastDriftThenJetpackAgain(ClientGameTestContext context, TestServerContext server) {
		JetpackClientGameTest.toggleJetpack(context, server, true);
		holdFor(context, options -> options.keyDown, 10);
		JetpackClientGameTest.toggleJetpack(context, server, false);
		context.waitTicks(2);
		Vec3 launch = velocity(context);
		expect(launch.z < -0.95, "vol rapide trop lent : " + launch);
		double worst = 0.0;
		for (int tick = 0; tick < 40; tick++) {
			context.waitTick();
			worst = Math.max(worst, velocity(context).distanceTo(launch));
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[DriftTest] dérive rapide %s : écart de vitesse maximal %.2e sur 40 ticks", launch, worst));
		expect(worst < 1.0e-3, "vitesse non conservée en dérive rapide : écart " + worst);
		JetpackClientGameTest.toggleJetpack(context, server, true);
		setDampeners(context, server, true);
		context.waitTicks(20);
		expect(speed(context) < 1.0e-3, "jetpack rallumé : les amortisseurs n'arrêtent pas le joueur, vitesse " + speed(context));
		holdFor(context, options -> options.keyUp, 5);
		double speed = speed(context);
		SpaceCraft.LOGGER.info("[DriftTest] jetpack rallumé, 5 ticks d'avance : {} bloc/tick", speed);
		expect(speed > 0.3, "jetpack rallumé : l'avance ne fonctionne pas, vitesse " + speed);
		context.waitTicks(20);
	}

	/**
	 * À bord d'un vaisseau immobile, sans gravité : au repos, jetpack éteint, les touches ne déplacent pas le joueur dans le
	 * repère local ; lancé puis jetpack éteint, la vitesse locale se conserve, puis la paroi l'arrête.
	 */
	static void aboard(ClientGameTestContext context, TestServerContext server, String prefix) {
		server.runCommand("execute in spacecraft:space run fill 18 " + DECK_Y + " -4 26 " + DECK_Y + " 4 spacecraft:heavy_armor_block");
		server.runCommand("execute in spacecraft:space run fill 18 " + (DECK_Y + 1) + " 4 26 " + (DECK_Y + 3) + " 4 spacecraft:light_armor_block");
		context.waitTicks(3);
		server.runCommand("execute in spacecraft:space run spacecraft ship assemble 22 " + DECK_Y + " 0");
		context.waitTicks(5);
		server.runCommand("execute in spacecraft:space run tp @a 22.5 " + (DECK_Y + 1) + " -2.5 0 0");
		context.waitFor(minecraft -> ShipAttachable.isAttached(minecraft.player), 60);
		context.waitTicks(20);
		expect(localVelocity(context).length() < 1.0e-6, "à bord : immobile avant la dérive, vitesse locale " + localVelocity(context));

		int[] refusals = context.computeOnClient(minecraft -> new int[] {ClientAttachment.correctionsReceived, ClientAttachment.rejectionsReceived,
			ClientAttachment.forcedDetachesReceived});
		JetpackClientGameTest.toggleJetpack(context, server, false);
		context.waitTicks(3);
		Vec3 start = localFeet(context);
		holdFor(context, options -> options.keyUp, 20);
		holdFor(context, options -> options.keyLeft, 20);
		holdFor(context, options -> options.keyJump, 20);
		Vec3 end = localFeet(context);
		SpaceCraft.LOGGER.info("[DriftTest] à bord, au repos, jetpack éteint : pieds locaux {} → {}", start, end);
		expect(ShipAttachable.isAttached(context.computeOnClient(minecraft -> minecraft.player)), "toujours attaché");
		expect(start.distanceTo(end) < 1.0e-3, "à bord, le joueur se déplace sans jetpack : " + start + " → " + end);

		JetpackClientGameTest.toggleJetpack(context, server, true);
		setDampeners(context, server, false);
		holdFor(context, options -> options.keyUp, 2);
		JetpackClientGameTest.toggleJetpack(context, server, false);
		context.waitTicks(2);
		Vec3 launch = localVelocity(context);
		expect(launch.z > 0.2, "à bord : lancement trop lent " + launch);
		double worst = 0.0;
		for (int tick = 0; tick < 15; tick++) {
			context.waitTick();
			worst = Math.max(worst, localVelocity(context).distanceTo(launch));
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[DriftTest] à bord, dérive %s : écart de vitesse locale maximal %.2e sur 15 ticks", launch,
			worst));
		expect(worst < 1.0e-3, "à bord : vitesse locale non conservée, écart " + worst);
		context.waitFor(minecraft -> ShipAttachable.of(minecraft.player).velocity.z == 0.0, 60);
		// Vaisseau immobile et non tourné : la paroi (z = 4) arrête les pieds à z = 3,7 dans le monde.
		double z = position(context).z;
		SpaceCraft.LOGGER.info("[DriftTest] à bord, arrêté contre la paroi en z = {} (pieds locaux {})", z, localFeet(context));
		expect(ShipAttachable.isAttached(context.computeOnClient(minecraft -> minecraft.player)), "toujours attaché après l'arrêt");
		expect(Math.abs(z - 3.7) < 1.0e-3, "à bord : arrêt contre la paroi attendu en z = 3,7 : " + z);
		// Validation des pas locaux par le serveur (ShipMoveValidator) : ni correction, ni refus, ni détachement imposé.
		int[] after = context.computeOnClient(minecraft -> new int[] {ClientAttachment.correctionsReceived, ClientAttachment.rejectionsReceived,
			ClientAttachment.forcedDetachesReceived});
		expect(after[0] == refusals[0] && after[1] == refusals[1] && after[2] == refusals[2], String.format(Locale.ROOT,
			"à bord : corrections %d → %d, refus %d → %d, détachements imposés %d → %d", refusals[0], after[0], refusals[1], after[1], refusals[2],
			after[2]));
		Shots.take(context, prefix + "_02_a_bord");
		JetpackClientGameTest.toggleJetpack(context, server, true);
		setDampeners(context, server, true);
		context.waitTicks(10);
	}

	/** Dans l'Overworld (gravité), jetpack éteint : la marche fonctionne, pas de dérive. */
	static void walkingInGravity(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		server.runCommand("spacecraft space return @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() != SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
		waitForChunks.run();
		JetpackClientGameTest.toggleJetpack(context, server, false);
		context.waitFor(minecraft -> minecraft.player.onGround(), 200);
		Vec3 start = position(context);
		holdFor(context, options -> options.keyUp, 20);
		Vec3 end = position(context);
		boolean drifting = context.computeOnClient(minecraft -> ZeroGravityDrift.isDrifting());
		double walked = Math.sqrt(Math.pow(end.x - start.x, 2) + Math.pow(end.z - start.z, 2));
		SpaceCraft.LOGGER.info("[DriftTest] Overworld, jetpack éteint : {} blocs marchés en 20 ticks (dérive {})", walked, drifting);
		expect(!drifting, "dérive en gravité");
		expect(walked > 2.0, "la marche ne fonctionne plus en gravité : " + walked + " bloc(s)");
	}

	// --- Outils ----------------------------------------------------------------------------------------

	private static void setDampeners(ClientGameTestContext context, TestServerContext server, boolean on) {
		boolean current = context.computeOnClient(minecraft -> ClientSuit.has(minecraft.player, SuitState.DAMPENERS_ON));
		if (current != on) {
			context.getInput().pressKey(ModKeyMappings.DAMPENERS);
		}
		context.waitTicks(2);
		JetpackClientGameTest.waitForServer(context, server, SuitState.DAMPENERS_ON, on);
	}

	private static void holdFor(ClientGameTestContext context, Function<Options, KeyMapping> key, int ticks) {
		context.getInput().holdKeyFor(key, ticks);
	}

	private static Vec3 position(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> minecraft.player.position());
	}

	private static Vec3 velocity(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement());
	}

	private static double speed(ClientGameTestContext context) {
		return velocity(context).length();
	}

	private static Vec3 localFeet(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			return attachment == null ? new Vec3(Double.NaN, Double.NaN, Double.NaN) : attachment.feet;
		});
	}

	private static Vec3 localVelocity(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			return attachment == null ? new Vec3(Double.NaN, Double.NaN, Double.NaN) : attachment.velocity;
		});
	}

	static void expect(boolean condition, @Nullable String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	static boolean connected(ClientGameTestContext context) {
		return context.computeOnClient((Minecraft minecraft) -> minecraft.getConnection() != null && minecraft.player != null);
	}
}
