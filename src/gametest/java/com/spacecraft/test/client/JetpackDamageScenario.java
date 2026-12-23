package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.impact.PlayerImpacts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

/**
 * Dégâts reçus en jetpack, avec un vrai client (le mouvement du jetpack est calculé par le client), commun au solo et au serveur
 * dédié. Retour de jeu : « en jetpack, un dégât te ramène au sol comme si tu étais tombé ». Comme dans Space Engineers, un
 * personnage touché en vol est seulement poussé : le jetpack reste allumé et les amortisseurs freinent le recul.
 *
 * <p>Vol stationnaire (jetpack et amortisseurs allumés) dans l'Overworld, à 10 blocs du sol, puis en apesanteur dans l'espace ;
 * après 3 s de vol, un dégât : coup de zombie (recul), flèche, {@code /damage} sans source, explosion proche, asphyxie
 * ({@code spacecraft:asphyxiation}), choc ({@code spacecraft:impact}), feu ; dans l'Overworld, en plus, un vrai choc du personnage
 * (mur percuté à 30 m/s, COLLISION_DAMAGE.md §8). Pendant les 3 s qui suivent : altitude à ±1 bloc, jetpack allumé (client et
 * serveur), amortisseurs allumés, recul freiné (vitesse finale nulle, déplacement borné), aucune correction de l'anticheat
 * (téléportation serveur). Hors du jetpack, vanilla : jetpack coupé par le joueur en vol, il tombe ; posé, un coup lui donne le
 * recul vanilla.
 *
 * <p>En apesanteur, amortisseurs coupés : le recul fait dériver le joueur (vitesse conservée), et un joueur qui dérivait garde
 * sa vitesse, recul ajouté (ni divisée par deux ni perdue) ; même chose jetpack éteint (dérive {@code ZeroGravityDrift}).
 *
 * <p>Toutes les mesures sont journalisées ({@code [JetpackDamageTest]}) avant les assertions, réunies à la fin.
 */
final class JetpackDamageScenario {
	/** Altitude du vol stationnaire dans l'Overworld : 10 blocs au-dessus du sol du monde plat (y = −60). */
	private static final double HOVER_Y = -50.0;
	private static final double SPACE_Y = 75.0;
	/** Vol stationnaire avant le dégât (ticks) : un joueur qui plane depuis quelques secondes. */
	private static final int HOVER_TICKS = 60;
	/** Observation après le dégât (ticks) : 3 s. */
	private static final int WATCH_TICKS = 60;
	/** Écart d'altitude toléré après un dégât (blocs). */
	private static final double ALTITUDE_TOLERANCE = 1.0;
	/** Vitesse d'un recul : au moins ce module horizontal (blocs/tick ; vanilla donne 0,4). */
	private static final double MIN_RECOIL = 0.15;
	/**
	 * Élan donné vers le mur (blocs/tick : 30 m/s, 8,04 points) : au-delà de la vitesse maximale de la poussée du jetpack
	 * (20 m/s, 2,72 points) ; la poussée vers l'avant (Z maintenue) le conserve.
	 */
	private static final double WALL_LAUNCH_SPEED = 1.5;

	private JetpackDamageScenario() {
	}

	/** Un dégât appliqué au joueur, sur le serveur. */
	private interface Strike {
		void apply(TestServerContext server);
	}

	private record Kind(String label, Strike strike, boolean knockback) {
	}

	/** Mesure d'un dégât en vol stationnaire. */
	record Hit(String label, float damage, Vec3 serverVelocity, double drop, double rise, Vec3 received, double maxHorizontal,
		double displacement, Vec3 finalVelocity, boolean jetpackClient, boolean jetpackServer, boolean engaged, boolean dampenersClient,
		boolean dampenersServer, int teleports) {
	}

	private static final List<String> FAILURES = new ArrayList<>();

	// --- Déroulé --------------------------------------------------------------------------------

	static void run(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		FAILURES.clear();
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamerule advance_time false");
		server.runCommand("difficulty normal");
		server.runCommand("gamemode survival @a");
		// Pas de régénération naturelle : chaque dégât se lit sur la santé (soignée avant chaque mesure).
		server.runOnServer(s -> s.overworld().getGameRules().set(GameRules.NATURAL_HEALTH_REGENERATION, false, s));
		// Santé maximale de 1 000 points : une régression (chute de 10 blocs, choc mortel) ne tue pas le joueur, et chaque cas
		// reste mesuré et journalisé.
		server.runOnServer(s -> player(s).getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000.0));
		server.runCommand("tp @a 0.5 -60 0.5 0 0");
		context.waitTicks(20);
		waitForChunks.run();
		JetpackClientGameTest.toggleJetpack(context, server, true);
		PlayerImpactScenario.setDampeners(context, server, true);

		List<Kind> kinds = kinds();
		// Overworld : vol stationnaire à 10 blocs du sol.
		for (int i = 0; i < kinds.size(); i++) {
			hover(context, server, "Overworld", kinds.get(i), 0.5 + 6.0 * i, HOVER_Y, HOVER_TICKS, "tp @a %.2f %.2f %.2f 0 0");
		}
		wallImpact(context, server);
		switchedOff(context, server);

		// Apesanteur : vol stationnaire dans l'espace, puis dérive amortisseurs coupés et jetpack éteint.
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE && minecraft.gui.screen() == null, 600);
		context.waitTicks(20);
		waitForChunks.run();
		for (int i = 0; i < kinds.size(); i++) {
			hover(context, server, "apesanteur", kinds.get(i), 0.5 + 6.0 * i, SPACE_Y, 20, "execute in spacecraft:space run tp @a %.2f %.2f %.2f 0 0");
		}
		PlayerImpactScenario.setDampeners(context, server, false);
		drift(context, server, "apesanteur, amortisseurs coupés, immobile", 0.5, 0.0);
		drift(context, server, "apesanteur, amortisseurs coupés, en dérive à 6 m/s", 12.5, 0.3);
		JetpackClientGameTest.toggleJetpack(context, server, false);
		drift(context, server, "apesanteur, jetpack éteint, en dérive à 6 m/s", 24.5, 0.3);
		JetpackClientGameTest.toggleJetpack(context, server, true);
		PlayerImpactScenario.setDampeners(context, server, true);
		Shots.take(context, "jetpack_degats_01_apesanteur");

		server.runCommand("spacecraft space return @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() != SpaceDimensions.SPACE && minecraft.gui.screen() == null, 600);
		context.waitTicks(20);
		if (!FAILURES.isEmpty()) {
			throw new AssertionError("Dégâts en jetpack :\n  " + String.join("\n  ", FAILURES));
		}
		SpaceCraft.LOGGER.info("[JetpackDamageTest] tous les dégâts : jetpack allumé, altitude tenue, recul freiné");
	}

	/** Les dégâts essayés, dans l'ordre. */
	private static List<Kind> kinds() {
		return List.of(
			new Kind("coup de zombie", server -> server.runOnServer(s -> zombieHit(player(s))), true),
			new Kind("flèche", server -> server.runOnServer(s -> {
				ServerPlayer player = player(s);
				ServerLevel level = player.level();
				Arrow arrow = new Arrow(level, player.getX() - 2.5, player.getY() + 1.0, player.getZ(), new ItemStack(Items.ARROW), null);
				arrow.setDeltaMovement(2.5, 0.0, 0.0);
				arrow.addTag("spacecraft_test");
				level.addFreshEntity(arrow);
			}), true),
			new Kind("/damage sans source", server -> server.runCommand("damage @a[limit=1] 2"), false),
			new Kind("explosion à 3 blocs", server -> server.runOnServer(s -> {
				ServerPlayer player = player(s);
				player.level().explode(null, player.getX() + 3.0, player.getY() + 1.0, player.getZ(), 2.0F, Level.ExplosionInteraction.NONE);
			}), true),
			new Kind("asphyxie", server -> server.runCommand("damage @a[limit=1] 2 spacecraft:asphyxiation"), false),
			new Kind("choc (spacecraft:impact)", server -> server.runCommand("damage @a[limit=1] 2 spacecraft:impact"), false),
			new Kind("feu", server -> server.runOnServer(s -> player(s).setRemainingFireTicks(21)), false));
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
		zombie.addTag("spacecraft_test");
		zombie.snapTo(player.getX() + 1.2, player.getY(), player.getZ(), 90.0F, 0.0F);
		level.addFreshEntity(zombie);
		zombie.doHurtTarget(level, player);
		zombie.discard();
	}

	// --- Vol stationnaire -----------------------------------------------------------------------

	/**
	 * Téléporté en {@code (x, y, 0,5)}, vol stationnaire {@code hoverTicks} ticks, puis le dégât ; 3 s d'observation.
	 */
	private static void hover(ClientGameTestContext context, TestServerContext server, String place, Kind kind, double x, double y, int hoverTicks,
		String teleport) {
		server.runCommand(String.format(Locale.ROOT, teleport, x, y, 0.5));
		context.waitTicks(hoverTicks);
		Hit hit = strike(context, server, place + " : " + kind.label(), kind.strike());
		check(hit, kind.knockback());
	}

	/** Applique un dégât au joueur en vol et l'observe pendant {@link #WATCH_TICKS} ticks. */
	private static Hit strike(ClientGameTestContext context, TestServerContext server, String label, Strike strike) {
		heal(server);
		float health = server.computeOnServer(s -> player(s).getHealth());
		Vec3 serverVelocity = server.computeOnServer(s -> player(s).getDeltaMovement());
		Vec3 start = position(context);
		Vec3 before = velocity(context);
		strike.apply(server);
		return watch(context, server, label, health, serverVelocity, start, before);
	}

	private static Hit watch(ClientGameTestContext context, TestServerContext server, String label, float health, Vec3 serverVelocity, Vec3 start,
		Vec3 before) {
		int teleports = teleports(server);
		double minY = start.y;
		double maxY = start.y;
		double maxHorizontal = 0.0;
		Vec3 received = null;
		for (int tick = 0; tick < WATCH_TICKS; tick++) {
			context.waitTick();
			Vec3 position = position(context);
			Vec3 velocity = velocity(context);
			minY = Math.min(minY, position.y);
			maxY = Math.max(maxY, position.y);
			maxHorizontal = Math.max(maxHorizontal, velocity.horizontalDistance());
			if (received == null && velocity.distanceTo(before) > 1.0E-4) {
				// Première vitesse différente de celle d'avant le dégât : celle que le client a reçue (ou le début de la chute).
				received = velocity;
			}
		}
		Vec3 end = position(context);
		Vec3 finalVelocity = velocity(context);
		boolean[] client = context.computeOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			return new boolean[] {ClientSuit.has(player, SuitState.JETPACK_ON), ClientSuit.engaged(), ClientSuit.has(player, SuitState.DAMPENERS_ON)};
		});
		boolean[] serverState = server.computeOnServer(s -> {
			ServerPlayer player = player(s);
			return new boolean[] {SuitService.runtime(player).has(SuitState.JETPACK_ON), SuitService.runtime(player).has(SuitState.DAMPENERS_ON)};
		});
		float after = server.computeOnServer(s -> player(s).getHealth());
		Hit hit = new Hit(label, Math.max(0.0F, health - after), serverVelocity, start.y - minY, maxY - start.y, received == null ? Vec3.ZERO : received,
			maxHorizontal, new Vec3(end.x - start.x, 0.0, end.z - start.z).length(), finalVelocity, client[0], serverState[0], client[1], client[2],
			serverState[1], teleports(server) - teleports);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT,
			"[JetpackDamageTest] %s : %.2f points ; vitesse serveur avant %s ; vitesse reçue %s ; altitude −%.3f / +%.3f ; recul max %.3f, "
				+ "déplacement %.2f ; vitesse finale %s ; jetpack client %s serveur %s porté %s ; amortisseurs client %s serveur %s ; "
				+ "téléportations serveur %d",
			label, hit.damage, format(serverVelocity), format(hit.received), hit.drop, hit.rise, maxHorizontal, hit.displacement, format(finalVelocity),
			hit.jetpackClient, hit.jetpackServer, hit.engaged, hit.dampenersClient, hit.dampenersServer, hit.teleports));
		return hit;
	}

	/** Attentes d'un dégât en vol stationnaire (amortisseurs allumés). */
	private static void check(Hit hit, boolean knockback) {
		expect(hit.damage > 0.0F, hit.label + " : aucun dégât reçu");
		expect(hit.drop <= ALTITUDE_TOLERANCE && hit.rise <= ALTITUDE_TOLERANCE, String.format(Locale.ROOT,
			"%s : altitude perdue %.2f, gagnée %.2f (tolérance %.1f bloc)", hit.label, hit.drop, hit.rise, ALTITUDE_TOLERANCE));
		expect(hit.jetpackClient && hit.jetpackServer && hit.engaged, hit.label + " : jetpack client " + hit.jetpackClient + ", serveur "
			+ hit.jetpackServer + ", porté " + hit.engaged);
		expect(hit.dampenersClient && hit.dampenersServer, hit.label + " : amortisseurs client " + hit.dampenersClient + ", serveur " + hit.dampenersServer);
		expect(hit.finalVelocity.length() < 0.01, hit.label + " : recul non freiné, vitesse finale " + format(hit.finalVelocity));
		expect(hit.displacement < 4.0, String.format(Locale.ROOT, "%s : déplacement horizontal %.2f blocs", hit.label, hit.displacement));
		// Anticheat : aucune correction (« moved wrongly » ou « too quickly » renvoient le joueur par une téléportation).
		expect(hit.teleports == 0, hit.label + " : " + hit.teleports + " téléportation(s) serveur pendant l'observation");
		if (knockback) {
			expect(hit.maxHorizontal >= MIN_RECOIL, String.format(Locale.ROOT, "%s : pas de recul (%.3f bloc/tick)", hit.label, hit.maxHorizontal));
		}
	}

	/**
	 * Vrai choc du personnage dans l'Overworld : vol stationnaire face à un mur à 9 blocs, lancé vers lui à
	 * {@link #WALL_LAUNCH_SPEED} (Z maintenue) jusqu'au mur, percuté à 30 m/s (8,04 points) ; le joueur reste en l'air.
	 */
	private static void wallImpact(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("fill -12 -54 10 -8 -46 10 minecraft:stone");
		server.runCommand(String.format(Locale.ROOT, "tp @a -9.5 %.2f 0.5 0 0", HOVER_Y));
		context.waitTicks(HOVER_TICKS);
		heal(server);
		float health = server.computeOnServer(s -> player(s).getHealth());
		int hurts = server.computeOnServer(s -> PlayerImpacts.stats(player(s)).hurts);
		Vec3 serverVelocity = server.computeOnServer(s -> player(s).getDeltaMovement());
		double hoverY = position(context).y;
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTick();
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(0.0, 0.0, WALL_LAUNCH_SPEED));
		for (int tick = 0; tick < 60 && !context.computeOnClient(minecraft -> minecraft.player.horizontalCollision); tick++) {
			context.waitTick();
		}
		context.getInput().releaseKey(options -> options.keyUp);
		// Au contact : la référence d'altitude reste celle du vol stationnaire (l'avance ne la change pas).
		Vec3 contact = position(context);
		Hit hit = watch(context, server, "Overworld : mur percuté en jetpack", health, serverVelocity, new Vec3(contact.x, hoverY, contact.z),
			velocity(context));
		double speed = server.computeOnServer(s -> PlayerImpacts.stats(player(s)).lastSpeedChange);
		int newHurts = server.computeOnServer(s -> PlayerImpacts.stats(player(s)).hurts) - hurts;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[JetpackDamageTest] mur percuté : choc %.1f m/s, %d blessure(s)", speed, newHurts));
		expect(newHurts >= 1, "mur percuté : aucun choc du personnage relevé");
		// Le mur arrête le joueur : pas de recul attendu, seulement l'altitude tenue et le jetpack allumé.
		check(hit, false);
		server.runCommand("fill -12 -54 10 -8 -46 10 minecraft:air");
	}

	/**
	 * Hors du régime, vanilla : le joueur coupe lui-même son jetpack en vol stationnaire, il tombe jusqu'au sol ; posé, jetpack
	 * éteint, un coup de zombie lui donne le recul vanilla (petit saut, vitesse horizontale vers l'ouest). Puis il rallume.
	 */
	private static void switchedOff(ClientGameTestContext context, TestServerContext server) {
		server.runCommand(String.format(Locale.ROOT, "tp @a 30.5 %.2f 20.5 0 0", HOVER_Y));
		context.waitTicks(40);
		heal(server);
		JetpackClientGameTest.toggleJetpack(context, server, false);
		boolean landed = false;
		for (int tick = 0; tick < 100 && !landed; tick++) {
			context.waitTick();
			landed = context.computeOnClient(minecraft -> minecraft.player.onGround());
		}
		double y = position(context).y;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[JetpackDamageTest] jetpack coupé en vol : au sol %s, y %.2f", landed, y));
		expect(landed && y < HOVER_Y - 9.0, String.format(Locale.ROOT, "jetpack coupé en vol : le joueur n'est pas tombé (au sol %s, y %.2f)", landed, y));
		context.waitTicks(20);
		heal(server);
		Vec3 before = velocity(context);
		server.runOnServer(s -> zombieHit(player(s)));
		Vec3 received = before;
		for (int tick = 0; tick < 10 && received.distanceTo(before) < 1.0E-4; tick++) {
			context.waitTick();
			received = velocity(context);
		}
		SpaceCraft.LOGGER.info("[JetpackDamageTest] au sol, jetpack éteint : coup de zombie, vitesse {} puis {}", format(before), format(received));
		// Recul vanilla au sol : (−0,4 ; min(0,4, vy/2 + 0,4) ; 0), puis un tick de physique vanilla du client.
		expect(received.y > 0.2 && received.x < -0.2, "au sol, jetpack éteint : recul vanilla attendu, vitesse " + format(received));
		context.waitTicks(20);
		JetpackClientGameTest.toggleJetpack(context, server, true);
	}

	// --- Dérive en apesanteur ------------------------------------------------------------------

	/**
	 * Amortisseurs coupés (ou jetpack éteint) dans l'espace : lancé à {@code speed} bloc/tick vers le sud, puis frappé par un
	 * zombie à l'est : la vitesse vers le sud est gardée, le recul (vers l'ouest) s'y ajoute, et le tout se conserve.
	 */
	private static void drift(ClientGameTestContext context, TestServerContext server, String label, double x, double speed) {
		server.runCommand(String.format(Locale.ROOT, "execute in spacecraft:space run tp @a %.2f %.2f -20.5 0 0", x, SPACE_Y));
		context.waitTicks(20);
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(0.0, 0.0, speed));
		context.waitTicks(10);
		heal(server);
		float health = server.computeOnServer(s -> player(s).getHealth());
		Vec3 before = velocity(context);
		server.runOnServer(s -> zombieHit(player(s)));
		context.waitTicks(5);
		Vec3 hit = velocity(context);
		context.waitTicks(30);
		Vec3 later = velocity(context);
		float damage = health - server.computeOnServer(s -> player(s).getHealth());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[JetpackDamageTest] %s : %.2f points ; vitesse avant %s, après le coup %s, 30 ticks plus tard %s",
			label, damage, format(before), format(hit), format(later)));
		expect(damage > 0.0F, label + " : aucun dégât reçu");
		expect(hit.x <= -MIN_RECOIL, label + " : recul vers l'ouest attendu, vitesse " + format(hit));
		expect(Math.abs(hit.z - before.z) < 0.03, label + " : vitesse de dérive perdue, " + format(before) + " puis " + format(hit));
		expect(Math.abs(hit.y) < 0.03, label + " : vitesse verticale après le coup " + format(hit));
		expect(hit.distanceTo(later) < 1.0E-3, label + " : dérive non conservée, " + format(hit) + " puis " + format(later));
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(Vec3.ZERO));
	}

	// --- Outils ---------------------------------------------------------------------------------

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Santé pleine, délai d'invulnérabilité et feu remis à zéro (chaque mesure part de 20 points). */
	private static void heal(TestServerContext server) {
		server.runOnServer(s -> {
			ServerPlayer player = player(s);
			player.setHealth(player.getMaxHealth());
			player.invulnerableTime = 0;
			player.clearFire();
			player.getFoodData().setFoodLevel(20);
		});
	}

	/** Téléportations serveur du joueur (commandes et corrections de l'anticheat, comptées par le mixin C3c). */
	private static int teleports(TestServerContext server) {
		return server.computeOnServer(s -> ServerShipAttachments.session(player(s)).teleports);
	}

	private static Vec3 position(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> minecraft.player.position());
	}

	private static Vec3 velocity(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement());
	}

	private static String format(Vec3 v) {
		return String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", v.x, v.y, v.z);
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			FAILURES.add(message);
			SpaceCraft.LOGGER.warn("[JetpackDamageTest] ÉCHEC : {}", message);
		}
	}
}
