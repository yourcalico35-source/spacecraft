package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.survival.impact.PlayerImpacts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

/**
 * Jetpack coupé en l'air, en gravité, avec un vrai client (COLLISION_DAMAGE.md §8.2, « Régime ») : retour de jeu « quand je
 * désactive le jetpack en l'air, j'ai comme une invincibilité pendant quelques secondes ». Jetpack éteint en gravité, le joueur
 * est un joueur Minecraft normal : la chute vanilla s'applique, comptée depuis le point le plus haut atteint après la coupure,
 * et rien du modèle des chocs ; les autres dégâts arrivent aussitôt. Commun au solo et au serveur dédié.
 * <ul>
 *   <li>coupure en vol stationnaire à 5,5, 10,5 et 20,5 blocs du sol : 2, 7 et 17 points (chute vanilla : hauteur − 3) ;</li>
 *   <li>coupure en montée (Espace maintenue) : chute comptée depuis le sommet atteint après la coupure ;</li>
 *   <li>coupure en descente à pleine vitesse (C) près du sol : l'élan compte comme la hauteur qui le donnerait
 *       ({@code v² / 2g}), comme pour un joueur vanilla qui tombe à cette vitesse ;</li>
 *   <li>coup de zombie et {@code /damage} juste après la coupure : reçus aussitôt, puis la chute vanilla à l'atterrissage.</li>
 * </ul>
 * Santé lue sur le serveur, régénération naturelle coupée ; mesures journalisées ({@code [JetpackCutTest]}) avant les
 * assertions, réunies à la fin.
 */
final class JetpackCutScenario {
	/** Pieds au sol du monde plat. */
	private static final double GROUND_Y = -60.0;
	/** Gravité d'un joueur (blocs/tick²). */
	private static final double GRAVITY = 0.08;

	private static final List<String> FAILURES = new ArrayList<>();

	private JetpackCutScenario() {
	}

	static void run(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		FAILURES.clear();
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamerule advance_time false");
		server.runCommand("difficulty normal");
		server.runCommand("gamemode survival @a");
		server.runOnServer(s -> s.overworld().getGameRules().set(GameRules.NATURAL_HEALTH_REGENERATION, false, s));
		server.runCommand("tp @a 0.5 -60 0.5 0 0");
		context.waitTicks(20);
		waitForChunks.run();
		JetpackClientGameTest.toggleJetpack(context, server, true);
		PlayerImpactScenario.setDampeners(context, server, true);

		// Coupure en vol stationnaire : chute vanilla exacte.
		double[] heights = {5.5, 10.5, 20.5};
		for (int i = 0; i < heights.length; i++) {
			hover(context, server, 0.5 + 6.0 * i, heights[i]);
			float health = health(server);
			int hurts = impactHurts(server);
			JetpackClientGameTest.toggleJetpack(context, server, false);
			land(context);
			float damage = health - health(server);
			float expected = (float) Math.floor(heights[i] - 3.0);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[JetpackCutTest] coupé en vol stationnaire à %.1f blocs : %.2f points (vanilla : %.0f)", heights[i],
				damage, expected));
			expect(Math.abs(damage - expected) < 0.01F, String.format(Locale.ROOT, "coupé à %.1f blocs : %.2f points, chute vanilla attendue %.0f",
				heights[i], damage, expected));
			expect(impactHurts(server) == hurts, "coupé à " + heights[i] + " blocs : le modèle des chocs a blessé");
			restart(context, server);
		}

		climbing(context, server);
		fastDescent(context, server);
		strikeAfterCut(context, server, "coup de zombie", s -> zombieHit(player(s)), -1.0F);
		strikeAfterCut(context, server, "/damage 2", s -> s.getCommands().performPrefixedCommand(s.createCommandSourceStack(), "damage @a[limit=1] 2"),
			2.0F);

		if (!FAILURES.isEmpty()) {
			throw new AssertionError("Jetpack coupé en l'air :\n  " + String.join("\n  ", FAILURES));
		}
		SpaceCraft.LOGGER.info("[JetpackCutTest] jetpack coupé en l'air : chute vanilla, dégâts reçus aussitôt");
	}

	/**
	 * Coupure en montée : décollage (Espace maintenue) jusqu'à 1 bloc/tick, jetpack coupé à 4 blocs du sol en montant ; le joueur
	 * monte encore, puis tombe : chute comptée depuis le sommet.
	 */
	private static void climbing(ClientGameTestContext context, TestServerContext server) {
		server.runCommand(String.format(Locale.ROOT, "tp @a 20.5 %.1f 0.5 0 0", GROUND_Y));
		context.waitTicks(20);
		heal(server);
		float health = health(server);
		context.getInput().holdKey(options -> options.keyJump);
		context.waitFor(minecraft -> minecraft.player.getY() > GROUND_Y + 4.0, 100);
		double cutVelocity = context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement().y);
		JetpackClientGameTest.toggleJetpack(context, server, false);
		context.getInput().releaseKey(options -> options.keyJump);
		double top = context.computeOnClient(minecraft -> minecraft.player.getY());
		for (int tick = 0; tick < 200 && !context.computeOnClient(minecraft -> minecraft.player.onGround()); tick++) {
			context.waitTick();
			top = Math.max(top, context.computeOnClient(minecraft -> minecraft.player.getY()));
		}
		context.waitTicks(10);
		float damage = health - health(server);
		double fall = top - GROUND_Y;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[JetpackCutTest] coupé en montée (%.2f bloc/tick) : sommet à %.2f blocs, %.2f points (vanilla : %.0f)",
			cutVelocity, fall, damage, Math.floor(fall - 3.0)));
		expect(cutVelocity > 0.2, "coupé en montée : le joueur ne montait pas (" + cutVelocity + ")");
		expect(Math.abs(damage - Math.floor(fall - 3.0)) <= 1.0F, String.format(Locale.ROOT,
			"coupé en montée : %.2f points pour une chute de %.2f blocs depuis le sommet", damage, fall));
		restart(context, server);
	}

	/**
	 * Coupure en descente à pleine vitesse (C maintenue, 1 bloc/tick) à 4 blocs du sol environ : la chute vanilla compte l'élan
	 * comme la hauteur {@code v² / 2g} qui le donnerait, plus la hauteur restante.
	 */
	private static void fastDescent(ClientGameTestContext context, TestServerContext server) {
		hover(context, server, 26.5, 16.5);
		float health = health(server);
		int hurts = impactHurts(server);
		context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
		context.waitFor(minecraft -> minecraft.player.getY() < GROUND_Y + 4.5, 100);
		Vec3 cut = context.computeOnClient(minecraft -> new Vec3(minecraft.player.getY(), minecraft.player.getDeltaMovement().y, 0.0));
		JetpackClientGameTest.toggleJetpack(context, server, false);
		context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
		land(context);
		float damage = health - health(server);
		double equivalent = cut.y * cut.y / (2.0 * GRAVITY) + (cut.x - GROUND_Y);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT,
			"[JetpackCutTest] coupé en descente (%.2f bloc/tick) à %.2f blocs du sol : %.2f points (vanilla, hauteur équivalente %.1f : %.0f)", -cut.y,
			cut.x - GROUND_Y, damage, equivalent, Math.floor(equivalent - 3.0)));
		expect(cut.y < -0.9, "coupé en descente : vitesse " + cut.y);
		expect(damage >= 3.0F && Math.abs(damage - Math.floor(equivalent - 3.0)) <= 1.5F, String.format(Locale.ROOT,
			"coupé en descente : %.2f points, attendu %.0f (hauteur équivalente %.1f)", damage, Math.floor(equivalent - 3.0), equivalent));
		expect(impactHurts(server) - hurts <= 1, "coupé en descente : plus d'un choc du modèle");
		restart(context, server);
	}

	/** Un dégât aussitôt après la coupure, à 10,5 blocs : reçu tout de suite, puis la chute vanilla (7 points). */
	private static void strikeAfterCut(ClientGameTestContext context, TestServerContext server, String label, java.util.function.Consumer<MinecraftServer> strike,
		float expected) {
		hover(context, server, 32.5, 10.5);
		float health = health(server);
		JetpackClientGameTest.toggleJetpack(context, server, false);
		server.runOnServer(strike::accept);
		context.waitTicks(3);
		float hit = health - health(server);
		land(context);
		float total = health - health(server);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[JetpackCutTest] %s juste après la coupure : %.2f points aussitôt, %.2f au total après l'atterrissage",
			label, hit, total));
		expect(expected < 0.0F ? hit > 0.0F : Math.abs(hit - expected) < 0.01F, label + " juste après la coupure : " + hit + " points");
		expect(Math.abs(total - hit - 7.0F) < 0.01F, String.format(Locale.ROOT, "%s puis chute de 10,5 blocs : %.2f points de chute (7 attendus)", label,
			total - hit));
		restart(context, server);
	}

	// --- Outils ---------------------------------------------------------------------------------

	/** Vol stationnaire (jetpack et amortisseurs allumés) à {@code height} blocs du sol, santé pleine. */
	private static void hover(ClientGameTestContext context, TestServerContext server, double x, double height) {
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f 0.5 0 0", x, GROUND_Y + height));
		context.waitTicks(40);
		heal(server);
	}

	/** Attend l'atterrissage, puis 10 ticks. */
	private static void land(ClientGameTestContext context) {
		context.waitTicks(2);
		context.waitFor(minecraft -> minecraft.player.onGround(), 200);
		context.waitTicks(10);
	}

	/** Jetpack rallumé au sol, santé pleine. */
	private static void restart(ClientGameTestContext context, TestServerContext server) {
		JetpackClientGameTest.toggleJetpack(context, server, true);
		heal(server);
		context.waitTicks(5);
	}

	/** Un zombie (sans IA ni gravité) apparaît à 1,2 bloc à l'est du joueur, le frappe (code d'attaque vanilla) et disparaît. */
	private static void zombieHit(ServerPlayer player) {
		ServerLevel level = player.level();
		Zombie zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
		if (zombie == null) {
			throw new AssertionError("zombie non créé");
		}
		zombie.setNoAi(true);
		zombie.setNoGravity(true);
		zombie.snapTo(player.getX() + 1.2, player.getY(), player.getZ(), 90.0F, 0.0F);
		level.addFreshEntity(zombie);
		zombie.doHurtTarget(level, player);
		zombie.discard();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static float health(TestServerContext server) {
		return server.computeOnServer(s -> player(s).getHealth());
	}

	private static int impactHurts(TestServerContext server) {
		return server.computeOnServer(s -> PlayerImpacts.stats(player(s)).hurts);
	}

	private static void heal(TestServerContext server) {
		server.runOnServer(s -> {
			ServerPlayer player = player(s);
			player.setHealth(player.getMaxHealth());
			player.invulnerableTime = 0;
			player.clearFire();
			player.getFoodData().setFoodLevel(20);
		});
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			FAILURES.add(message);
			SpaceCraft.LOGGER.warn("[JetpackCutTest] ÉCHEC : {}", message);
		}
	}
}
