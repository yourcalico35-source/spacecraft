package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.impact.ImpactModel;
import com.spacecraft.survival.impact.PlayerImpacts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Chocs du personnage avec un vrai client (COLLISION_DAMAGE.md §8), commun au solo et au serveur dédié : le mouvement du
 * joueur est calculé par le client (jetpack, dérive, collisions), le serveur estime les chocs d'après les positions reçues.
 * Aucune résistance : on mesure les vrais dégâts (santé lue sur le serveur), journalisés ({@code [ImpactTest]}).
 *
 * <p>Dans l'espace (apesanteur, vitesse conservée amortisseurs coupés) :
 * <ul>
 *   <li>jetpack lancé contre un mur à 5 m/s (sous le seuil d'examen), 15, 25 et 35 m/s (0,86, 5,11 et 11,49 points) ; à
 *       50 m/s (en dernier) : mort, puis réapparition sans dégâts ;</li>
 *   <li>vitesse maximale de la poussée en apesanteur, amortisseurs coupés : 20 m/s par plan d'axes commandés, √3 × 20 m/s en
 *       poussant tour à tour sur les trois axes ;</li>
 *   <li>dérive (jetpack éteint) contre une coque immobile à 30 m/s (8,04 points) et contre une coque qui s'éloigne à 15 m/s,
 *       rattrapée à 45 m/s (vitesse relative 30 m/s : 8,04 points ; la vitesse absolue serait mortelle) ;</li>
 *   <li>faux positifs : frôlement d'un mur à 30 m/s, téléportation à 40 m/s contre un mur, créatif à 40 m/s, poussée par un
 *       vaisseau lent, descente d'un siège, vaisseau qui part à 30 m/s puis s'arrête net avec le joueur à bord, attache et
 *       détachement en jetpack, décompression (soufflé contre le plafond), passage de tranche à 30 m/s ;</li>
 * </ul>
 * dans l'Overworld (gravité) : chute vanilla de 6 blocs sans jetpack (3 points, vanilla seule), décollage, descente du jetpack
 * à pleine vitesse (C, 20 m/s : 2,72 points), atterrissage doux, piqué amortisseurs coupés depuis 12 blocs, marche
 * contre un mur, changement de dimension en plein vol (aller et retour).
 */
final class PlayerImpactScenario {
	private static final double SPACE_Y = 75.0;
	/** Mur de l'espace : plan z = 20, de x = −12 à 12, de y = 70 à 82. */
	private static final int WALL_Z = 20;
	/** Coque immobile : pavé 3 × 3 × 3 de x = −20 à −18, y = 74 à 76, z = 30 à 32. */
	private static final int STILL_HULL_Z = 30;
	/** Coque mobile : pavé 3 × 3 × 3 de x = 20 à 22, y = 74 à 76, z = −10 à −8, lancé vers +z. */
	private static final int MOVING_HULL_X = 21;
	/** Pont du vaisseau à poste : 7 × 7 en y = 60, x de −43 à −37, z de −3 à 3, poste au centre. */
	private static final int DECK_Y = 60;
	private static final int DECK_X = -40;

	private PlayerImpactScenario() {
	}

	/** Mesure d'un choc : vitesse relevée par le serveur, dégâts, santé, mort. */
	record Measure(String label, double speedChange, float damage, float health, boolean dead, int hurts) {
	}

	/** Compteurs serveur du joueur, copiés sur le thread serveur. */
	private record Snapshot(float health, boolean dead, int impacts, int hurts, double lastSpeedChange, int resets) {
	}

	static final List<Measure> TABLE = new ArrayList<>();

	// --- Déroulé --------------------------------------------------------------------------------

	static void run(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, String prefix) {
		TABLE.clear();
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamerule advance_time false");
		server.runCommand("gamemode survival @a");
		// Pas de régénération naturelle : les dégâts mesurés ne sont pas rognés par la saturation.
		server.runOnServer(s -> s.overworld().getGameRules().set(GameRules.NATURAL_HEALTH_REGENERATION, false, s));
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
		buildSpace(context, server);
		server.runCommand(String.format(Locale.ROOT, "execute in spacecraft:space run tp @a 0.5 %.1f 0.5 0 0", SPACE_Y));
		context.waitTicks(20);
		waitForChunks.run();
		JetpackClientGameTest.toggleJetpack(context, server, true);
		setDampeners(context, server, false);

		// Murs : 5, 15, 25, 35 m/s (50 m/s à la fin : mortel).
		Measure five = wall(context, server, -9.5, 5.0);
		Measure fifteen = wall(context, server, -5.5, 15.0);
		Measure twentyFive = wall(context, server, -1.5, 25.0);
		Measure thirtyFive = wall(context, server, 2.5, 35.0);
		Shots.take(context, prefix + "_01_mur");
		expect(five.damage() == 0.0F && five.speedChange() == 0.0, "5 m/s : sous le seuil d'examen attendu, " + five.speedChange() + " m/s, "
			+ five.damage() + " points");
		expect(Math.abs(fifteen.speedChange() - 15.0) < 1.0 && Math.abs(fifteen.damage() - ImpactModel.damage(15.0)) < 0.3F && fifteen.hurts() == 1,
			"15 m/s : " + fifteen.speedChange() + " m/s, " + fifteen.damage() + " points (attendu 0,86)");
		expect(Math.abs(twentyFive.damage() - ImpactModel.damage(25.0)) < 0.6F, "25 m/s : " + twentyFive.damage() + " (attendu 5,11)");
		expect(Math.abs(thirtyFive.damage() - ImpactModel.damage(35.0)) < 0.6F && !thirtyFive.dead(), "35 m/s : " + thirtyFive.damage()
			+ " (attendu 11,49)");
		stackedThrust(context, server);

		grazing(context, server);
		teleportAtSpeed(context, server);
		creative(context, server);
		driftIntoStillHull(context, server);
		driftIntoMovingHull(context, server);
		pushedBySlowShip(context, server);
		shipLife(context, server, waitForChunks);
		decompression(context, server);
		sliceCrossing(context, server, waitForChunks);

		// Mur à 50 m/s (au-delà du mortel, 45 m/s) : mort ; puis réapparition (dans l'Overworld), sans dégâts.
		JetpackClientGameTest.toggleJetpack(context, server, true);
		setDampeners(context, server, false);
		Measure fifty = wall(context, server, 4.5, 50.0);
		expect(fifty.dead(), "50 m/s : mort attendue, santé " + fifty.health());
		respawn(context, server, waitForChunks);

		overworld(context, server, waitForChunks, prefix);
		logTable();
		// Garde des coques en mouvement (1.H2, sixième passage) : un client honnête n'est jamais refusé ni poussé par le serveur
		// (sur un serveur dédié ; en solo, le propriétaire n'est pas contrôlé et les compteurs restent nuls).
		int[] guard = server.computeOnServer(s -> {
			ServerShipAttachments.Session session = ServerShipAttachments.session(player(s));
			return new int[] {session.hullRefusals, session.hullPushes, session.hullPinned};
		});
		SpaceCraft.LOGGER.info("[ImpactTest] garde des coques : {} refus, {} poussées, {} laissés", guard[0], guard[1], guard[2]);
		expect(guard[0] == 0 && guard[1] == 0 && guard[2] == 0, "garde des coques : " + guard[0] + " refus, " + guard[1] + " poussées, "
			+ guard[2] + " laissés pour un client honnête");
	}

	// --- Espace ---------------------------------------------------------------------------------

	private static void buildSpace(ClientGameTestContext context, TestServerContext server) {
		space(server, String.format(Locale.ROOT, "fill -12 70 %d 12 82 %d minecraft:white_concrete", WALL_Z, WALL_Z));
		space(server, String.format(Locale.ROOT, "fill -20 74 %d -18 76 %d spacecraft:light_armor_block", STILL_HULL_Z, STILL_HULL_Z + 2));
		space(server, String.format(Locale.ROOT, "fill %d 74 -10 %d 76 -8 spacecraft:light_armor_block", MOVING_HULL_X - 1, MOVING_HULL_X + 1));
		space(server, String.format(Locale.ROOT, "fill %d %d -3 %d %d 3 spacecraft:heavy_armor_block", DECK_X - 3, DECK_Y, DECK_X + 3, DECK_Y));
		space(server, String.format(Locale.ROOT, "setblock %d %d 0 spacecraft:cockpit[orientation=north_up]", DECK_X, DECK_Y + 1));
		context.waitTicks(3);
		space(server, String.format(Locale.ROOT, "spacecraft ship assemble -19 75 %d", STILL_HULL_Z + 1));
		space(server, String.format(Locale.ROOT, "spacecraft ship assemble %d 75 -9", MOVING_HULL_X));
		space(server, String.format(Locale.ROOT, "spacecraft ship assemble %d %d 0", DECK_X, DECK_Y));
		context.waitTicks(10);
	}

	private static void space(TestServerContext server, String command) {
		server.runCommand("execute in spacecraft:space run " + command);
	}

	/**
	 * Vitesse maximale de la poussée en apesanteur, amortisseurs coupés : le plafond (20 m/s) ne porte que sur le plan des axes
	 * commandés et l'élan des autres axes se garde ; avancer, puis aller à gauche, puis monter (15 ticks chacun) donne
	 * √3 × 20 = 34,6 m/s. Mesuré et journalisé, dans le vide (loin du mur).
	 */
	private static void stackedThrust(ClientGameTestContext context, TestServerContext server) {
		space(server, String.format(Locale.ROOT, "tp @a 0.5 %.1f -40.5 180 0", SPACE_Y));
		context.waitTicks(10);
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(Vec3.ZERO));
		double[] speeds = new double[3];
		int index = 0;
		List<Function<Options, KeyMapping>> keys = List.of(options -> options.keyUp, options -> options.keyLeft, options -> options.keyJump);
		for (Function<Options, KeyMapping> key : keys) {
			context.getInput().holdKeyFor(key, 15);
			speeds[index++] = context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement().length()) * 20.0;
		}
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(Vec3.ZERO));
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ImpactTest] poussée en apesanteur, amortisseurs coupés : %.1f m/s (avancer), %.1f (puis "
			+ "gauche), %.1f m/s (puis monter)", speeds[0], speeds[1], speeds[2]));
		expect(Math.abs(speeds[0] - 20.0) < 0.5 && Math.abs(speeds[2] - 20.0 * Math.sqrt(3.0)) < 1.0, String.format(Locale.ROOT,
			"poussée cumulée en apesanteur : %.1f puis %.1f m/s (attendu 20 puis 34,6)", speeds[0], speeds[2]));
	}

	/** Lancé à {@code speed} m/s vers le mur (sud) depuis le couloir {@code lane}, amortisseurs coupés. */
	private static Measure wall(ClientGameTestContext context, TestServerContext server, double lane, double speed) {
		double perTick = speed / 20.0;
		double start = WALL_Z - 0.3 - Math.max(4.0, 6.0 * perTick + 2.0);
		space(server, String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 0 0", lane, SPACE_Y, start));
		context.waitTicks(10);
		return launch(context, server, String.format(Locale.ROOT, "jetpack contre un mur à %.0f m/s", speed), new Vec3(0.0, 0.0, perTick), 100);
	}

	/**
	 * Donne la vitesse {@code velocity} (blocs/tick) au joueur local, attend qu'il s'arrête (ou meure), puis mesure le choc
	 * relevé par le serveur.
	 */
	private static Measure launch(ClientGameTestContext context, TestServerContext server, String label, Vec3 velocity, int maxTicks) {
		heal(server);
		Snapshot before = snapshot(server);
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(velocity));
		context.waitTicks(2);
		context.waitFor(minecraft -> minecraft.player == null || minecraft.player.isDeadOrDying() || minecraft.player.getDeltaMovement().lengthSqr() < 1.0E-8,
			maxTicks);
		context.waitTicks(5);
		return measure(server, label, before);
	}

	/** Comme {@link #launch}, sans attendre l'arrêt : mesure après {@code ticks} ticks. */
	private static Measure glide(ClientGameTestContext context, TestServerContext server, String label, Vec3 velocity, int ticks) {
		heal(server);
		Snapshot before = snapshot(server);
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(velocity));
		context.waitTicks(ticks);
		return measure(server, label, before);
	}

	private static Measure measure(TestServerContext server, String label, Snapshot before) {
		Snapshot after = snapshot(server);
		boolean hit = after.impacts > before.impacts;
		Measure measure = new Measure(label, hit ? after.lastSpeedChange : 0.0, Math.max(0.0F, before.health - after.health), after.health,
			after.dead, after.hurts - before.hurts);
		TABLE.add(measure);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ImpactTest] %s : choc %.1f m/s, %.2f points, santé %.2f, mort %s", label, measure.speedChange,
			measure.damage, measure.health, measure.dead));
		return measure;
	}

	/** Frôlement : 30 m/s le long du mur (qui blesseraient de face), 3 m/s vers lui. */
	private static void grazing(ClientGameTestContext context, TestServerContext server) {
		space(server, String.format(Locale.ROOT, "tp @a -11.5 %.2f %.2f 0 0", SPACE_Y, WALL_Z - 1.5));
		context.waitTicks(10);
		Measure graze = glide(context, server, "frôlement d'un mur à 30 m/s (3 m/s vers lui)", new Vec3(1.5, 0.0, 0.15), 15);
		expect(context.computeOnClient(minecraft -> minecraft.player.getZ()) > WALL_Z - 0.31, "frôlement : le joueur n'a pas touché le mur");
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(Vec3.ZERO));
		expectHarmless(graze);
	}

	/** Lancé à 40 m/s vers le mur, téléporté au contact du mur avant d'y arriver : rien. */
	private static void teleportAtSpeed(ClientGameTestContext context, TestServerContext server) {
		space(server, String.format(Locale.ROOT, "tp @a 6.5 %.2f %.2f 0 0", SPACE_Y, WALL_Z - 14.0));
		context.waitTicks(10);
		heal(server);
		Snapshot before = snapshot(server);
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(0.0, 0.0, 2.0));
		context.waitTicks(3);
		space(server, String.format(Locale.ROOT, "tp @a 6.5 %.2f %.2f 0 0", SPACE_Y, WALL_Z - 0.3));
		context.waitTicks(20);
		Measure teleported = measure(server, "téléporté à 40 m/s contre le mur", before);
		expectHarmless(teleported);
		// Après la téléportation, le client repart à l'arrêt (paquet de position vanilla) : il touche toujours le mur.
		expect(context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement().length()) < 1.0E-6, "arrêté après la téléportation");
	}

	/** Créatif à 40 m/s contre le mur : rien. */
	private static void creative(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		context.waitTicks(5);
		space(server, String.format(Locale.ROOT, "tp @a 10.5 %.2f %.2f 0 0", SPACE_Y, WALL_Z - 10.3));
		context.waitTicks(10);
		Measure creative = launch(context, server, "créatif à 40 m/s contre le mur", new Vec3(0.0, 0.0, 2.0), 60);
		server.runCommand("gamemode survival @a");
		context.waitTicks(5);
		expectHarmless(creative);
	}

	/** Dérive (jetpack éteint) à 30 m/s contre la face nord d'une coque immobile : 8,04 points. */
	private static void driftIntoStillHull(ClientGameTestContext context, TestServerContext server) {
		JetpackClientGameTest.toggleJetpack(context, server, false);
		space(server, String.format(Locale.ROOT, "tp @a -18.5 74.5 %.2f 0 0", STILL_HULL_Z - 0.3 - 12.0));
		context.waitTicks(10);
		Measure still = launch(context, server, "dérive contre une coque immobile à 30 m/s", new Vec3(0.0, 0.0, 1.5), 60);
		expect(Math.abs(still.damage() - ImpactModel.damage(30.0)) < 0.6F, "coque immobile à 30 m/s : " + still.damage() + " (attendu 8,04)");
	}

	/**
	 * Dérive à 45 m/s derrière une coque qui s'éloigne à 15 m/s : choc à la vitesse relative (30 m/s, 8,04 points ; la vitesse
	 * absolue serait mortelle), la coque étant vue par le client avec son retard d'affichage.
	 */
	private static void driftIntoMovingHull(ClientGameTestContext context, TestServerContext server) {
		Vec3 hull = new Vec3(MOVING_HULL_X + 0.5, 75.5, -8.5);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, hull);
			ship.wakeUp();
			ship.setVelocity(new Vector3d(0.0, 0.0, 15.0));
		});
		context.waitTicks(10);
		double rear = server.computeOnServer(s -> ship(s, hull.add(0.0, 0.0, 5.0)).getWorldBounds().minZ);
		space(server, String.format(Locale.ROOT, "tp @a %.2f 74.5 %.2f 0 0", MOVING_HULL_X + 0.5, rear - 0.3 - 6.0));
		context.waitTicks(3);
		Measure moving = launch(context, server, "dérive à 45 m/s contre une coque qui s'éloigne à 15 m/s", new Vec3(0.0, 0.0, 2.25), 80);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, hull.add(0.0, 0.0, 15.0));
			ship.setVelocity(new Vector3d());
			ship.discard();
		});
		expect(Math.abs(moving.speedChange() - 30.0) < 1.5, "coque mobile : vitesse relative attendue 30 m/s, relevée " + moving.speedChange());
		expect(moving.damage() > 5.0F && moving.damage() < 12.0F && !moving.dead(), "coque mobile : " + moving.damage() + " (attendu 8,04)");
	}

	/** Jetpack en vol stationnaire, un vaisseau à 2 m/s le pousse pendant 2 s : rien. */
	private static void pushedBySlowShip(ClientGameTestContext context, TestServerContext server) {
		JetpackClientGameTest.toggleJetpack(context, server, true);
		setDampeners(context, server, true);
		space(server, String.format(Locale.ROOT, "fill 30 74 30 32 76 32 spacecraft:light_armor_block"));
		context.waitTicks(3);
		space(server, "spacecraft ship assemble 31 75 31");
		context.waitTicks(5);
		space(server, "tp @a 28.5 74.5 31.5 -90 0");
		context.waitTicks(20);
		heal(server);
		Snapshot before = snapshot(server);
		Vec3 at = new Vec3(31.5, 75.5, 31.5);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, at);
			ship.wakeUp();
			ship.setVelocity(new Vector3d(-2.0, 0.0, 0.0));
		});
		context.waitTicks(60);
		double x = context.computeOnClient(minecraft -> minecraft.player.getX());
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, at.add(-6.0, 0.0, 0.0));
			ship.setVelocity(new Vector3d());
			ship.discard();
		});
		Measure pushed = measure(server, "poussé par un vaisseau à 2 m/s", before);
		SpaceCraft.LOGGER.info("[ImpactTest] poussé : x {} (départ 28,5)", x);
		expect(x < 28.0, "le vaisseau n'a pas poussé le joueur : x = " + x);
		expectHarmless(pushed);
	}

	/**
	 * Vaisseau à poste : assis puis descente du siège, vaisseau qui part à 30 m/s puis s'arrête net avec le joueur debout à
	 * bord, puis jetpack : envol hors du vaisseau (détachement) et retour lent sur le pont (attache) : rien.
	 */
	private static void shipLife(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		JetpackClientGameTest.toggleJetpack(context, server, false);
		setDampeners(context, server, true);
		space(server, String.format(Locale.ROOT, "tp @a %.1f %d 2.5 180 10", DECK_X + 0.5, DECK_Y + 1));
		context.waitTicks(20);
		waitForChunks.run();
		heal(server);
		Snapshot before = snapshot(server);
		Vec3 deck = new Vec3(DECK_X + 0.5, DECK_Y + 0.5, 0.5);
		boolean seated = server.computeOnServer(s -> {
			ShipEntity ship = ship(s, deck);
			return ship.trySeat(player(s), ship.seats().firstCockpit()) == InteractionResult.SUCCESS;
		});
		context.waitTicks(20);
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(3);
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitTicks(30);
		boolean attached = context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player));
		Measure seat = measure(server, "descente du siège (assis " + seated + ", attaché ensuite " + attached + ")", before);
		expect(seated && attached, "descente du siège : assis " + seated + ", attaché ensuite " + attached);
		expectHarmless(seat);

		// Vaisseau qui part à 30 m/s (au-delà du seuil sans dégâts) puis s'arrête net, joueur debout à bord (repère du vaisseau).
		before = snapshot(server);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, deck);
			ship.wakeUp();
			ship.setVelocity(new Vector3d(30.0, 0.0, 0.0));
		});
		context.waitTicks(40);
		server.runOnServer(s -> ship(s, deck.add(60.0, 0.0, 0.0)).setVelocity(new Vector3d()));
		context.waitTicks(30);
		Measure ride = measure(server, "vaisseau lancé à 30 m/s puis arrêté net, joueur à bord", before);
		expectHarmless(ride);
		expect(context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player)), "toujours à bord après l'arrêt du vaisseau");

		// Jetpack : envol au-dessus du vaisseau (détachement), puis retour lent sur le pont (attache).
		before = snapshot(server);
		JetpackClientGameTest.toggleJetpack(context, server, true);
		context.getInput().holdKey(options -> options.keyJump);
		context.waitFor(minecraft -> !ShipAttachable.isAttached(minecraft.player), 100);
		context.waitTicks(4);
		context.getInput().releaseKey(options -> options.keyJump);
		context.waitTicks(20);
		boolean detached = context.computeOnClient(minecraft -> !ShipAttachable.isAttached(minecraft.player));
		context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
		context.waitTicks(2);
		context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
		setDampeners(context, server, false);
		context.waitFor(minecraft -> ShipAttachable.isAttached(minecraft.player), 200);
		context.waitTicks(40);
		setDampeners(context, server, true);
		Measure hop = measure(server, "envol (détaché " + detached + ") et retour lent sur le pont (rattaché)", before);
		expectHarmless(hop);
		server.runOnServer(s -> ship(s, deck.add(60.0, 0.0, 0.0)).discard());
		context.waitTicks(10);
	}

	/**
	 * Décompression : salle de 3 × 9 × 3 pressurisée dans l'espace, joueur au fond, jetpack éteint (dérive) ; plafond percé
	 * (barreaux) : le souffle le lance vers la brèche et il heurte le plafond : rien.
	 */
	private static void decompression(ClientGameTestContext context, TestServerContext server) {
		// Salle : x de 40 à 44, y de 88 à 98, z de 40 à 44 (intérieur 41–43, 89–97) ; bouche dans la paroi sud, réservoir et
		// batterie derrière elle.
		space(server, "fill 40 88 40 44 98 44 spacecraft:light_armor_block hollow");
		space(server, "setblock 42 89 44 spacecraft:air_vent[facing=north]");
		space(server, "setblock 42 89 45 spacecraft:oxygen_tank[facing=north]");
		space(server, "setblock 43 89 45 spacecraft:battery[orientation=north_up]");
		JetpackClientGameTest.toggleJetpack(context, server, false);
		space(server, "tp @a 42.5 89 42.5 180 -80");
		context.waitTicks(5);
		server.runOnServer(s -> {
			ServerLevel space = s.getLevel(SpaceDimensions.SPACE);
			((BatteryBlockEntity) space.getBlockEntity(new BlockPos(43, 89, 45))).setStored(BlockDefinitions.BATTERY.capacityMWh());
			((GasTankBlockEntity) space.getBlockEntity(new BlockPos(42, 89, 45))).setGasAmount(GasType.OXYGEN,
				BlockDefinitions.OXYGEN_TANK.capacityLitres());
		});
		BlockPos center = new BlockPos(42, 93, 42);
		boolean sealed = false;
		for (int tick = 0; tick < 200 && !sealed; tick++) {
			context.waitTick();
			sealed = server.computeOnServer(s -> {
				Room room = PressureService.world(s.getLevel(SpaceDimensions.SPACE)).roomAt(center);
				return room != null && room.status() == RoomStatus.SEALED;
			});
		}
		expect(sealed, "salle de la décompression non étanche");
		// Salle remplie d'un coup (la bouche mettrait une minute) : le souffle sera le plus fort possible.
		server.runOnServer(s -> {
			WorldRoomManager rooms = PressureService.world(s.getLevel(SpaceDimensions.SPACE));
			Room room = rooms.roomAt(center);
			rooms.setOxygen(room, room.capacity());
		});
		context.waitTicks(10);
		heal(server);
		Snapshot before = snapshot(server);
		double feet = context.computeOnClient(minecraft -> minecraft.player.getY());
		space(server, "setblock 42 98 42 minecraft:iron_bars");
		double fastest = 0.0;
		for (int tick = 0; tick < 60; tick++) {
			context.waitTick();
			fastest = Math.max(fastest, context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement().length()));
		}
		double risen = context.computeOnClient(minecraft -> minecraft.player.getY()) - feet;
		Measure blown = measure(server, String.format(Locale.ROOT, "décompression : soufflé vers le plafond (%.1f m/s au plus, %.1f blocs)",
			fastest * 20.0, risen), before);
		// Le souffle d'une salle de 81 cases ne dépasse guère 6 m/s (sous le seuil) : la marge de 20 m/s retirée des chocs
		// après un souffle est vérifiée par GameTest (PlayerImpactGameTests#blowoutSpeedDoesNotHurt).
		expect(risen > 5.0, String.format(Locale.ROOT, "le souffle n'a pas lancé le joueur jusqu'au plafond : %.2f blocs", risen));
		expectHarmless(blown);
		space(server, "fill 40 88 40 45 98 45 minecraft:air");
		context.waitTicks(5);
	}

	/** Passage de tranche vers le haut à 30 m/s, jetpack allumé, amortisseurs coupés : rien. */
	private static void sliceCrossing(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		JetpackClientGameTest.toggleJetpack(context, server, true);
		setDampeners(context, server, false);
		space(server, "tp @a 60.5 2036 0.5 0 0");
		context.waitTicks(20);
		heal(server);
		Snapshot before = snapshot(server);
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(0.0, 1.5, 0.0));
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceSliceLevels.key(1) && minecraft.gui.screen() == null, 600);
		context.waitTicks(40);
		Measure slice = measure(server, "passage de tranche à 30 m/s", before);
		expectHarmless(slice);
		setDampeners(context, server, true);
		server.runCommand(String.format(Locale.ROOT, "execute in spacecraft:space run tp @a 0.5 %.1f 0.5 0 0", SPACE_Y));
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE && minecraft.gui.screen() == null, 600);
		context.waitTicks(20);
		waitForChunks.run();
	}

	private static void respawn(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.isDeadOrDying(), 100);
		context.waitTicks(25);
		context.runOnClient(minecraft -> minecraft.player.respawn());
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.isAlive(), 400);
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		context.waitTicks(10);
		waitForChunks.run();
		Snapshot before = snapshot(server);
		context.waitTicks(40);
		Measure respawn = measure(server, "réapparition", before);
		expect(respawn.health() >= 20.0F && respawn.hurts() == 0, "réapparition : santé " + respawn.health());
	}

	// --- Overworld (gravité) ---------------------------------------------------------------------

	private static void overworld(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, String prefix) {
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() != SpaceDimensions.SPACE, 600);
		server.runCommand("fill -3 -60 6 3 -56 6 minecraft:stone");
		server.runCommand("tp @a 0.5 -60 0.5 0 0");
		context.waitTicks(20);
		waitForChunks.run();

		// Chute vanilla de 6 blocs, jetpack éteint : 3 points, rien du modèle des chocs.
		expect(!context.computeOnClient(minecraft -> ClientSuit.has(minecraft.player, SuitState.JETPACK_ON)), "jetpack éteint après la réapparition");
		heal(server);
		Snapshot before = snapshot(server);
		server.runCommand("tp @a 0.5 -54 0.5 0 0");
		context.waitTicks(5);
		context.waitFor(minecraft -> minecraft.player.onGround(), 100);
		context.waitTicks(10);
		Measure vanilla = measure(server, "chute de 6 blocs sans jetpack (vanilla)", before);
		expect(Math.abs(vanilla.damage() - 3.0F) < 0.01F && vanilla.hurts() == 0, "chute vanilla : 3 points attendus, " + vanilla.damage()
			+ " ; chocs du modèle " + vanilla.hurts());

		// Jetpack : décollage puis vol stationnaire.
		JetpackClientGameTest.toggleJetpack(context, server, true);
		setDampeners(context, server, true);
		heal(server);
		before = snapshot(server);
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(15);
		context.getInput().releaseKey(options -> options.keyJump);
		context.waitTicks(30);
		expectHarmless(measure(server, "décollage", before));
		Shots.take(context, prefix + "_02_vol");

		// Descente du jetpack à pleine vitesse (C maintenue) jusqu'au sol : 20 m/s, la vitesse maximale du jetpack : 2,72 points.
		before = snapshot(server);
		context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
		context.waitFor(minecraft -> minecraft.player.onGround(), 200);
		context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
		context.waitTicks(10);
		Measure descent = measure(server, "descente du jetpack à pleine vitesse (C)", before);
		expect(Math.abs(descent.speedChange() - 20.0) < 1.0 && Math.abs(descent.damage() - ImpactModel.damage(20.0)) < 0.5F,
			"descente à 20 m/s : " + descent.speedChange() + " m/s, " + descent.damage() + " points (attendu 2,72)");

		// Atterrissage doux : envol d'un bloc environ, amortisseurs coupés, retombée.
		heal(server);
		context.waitTicks(20);
		before = snapshot(server);
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(3);
		context.getInput().releaseKey(options -> options.keyJump);
		context.waitTicks(30);
		double height = context.computeOnClient(minecraft -> minecraft.player.getY()) + 60.0;
		setDampeners(context, server, false);
		context.waitFor(minecraft -> minecraft.player.onGround(), 100);
		context.waitTicks(10);
		setDampeners(context, server, true);
		Measure soft = measure(server, String.format(Locale.ROOT, "atterrissage doux (retombée de %.1f bloc)", height), before);
		expectHarmless(soft);

		// Piqué amortisseurs coupés depuis 12 blocs environ.
		heal(server);
		before = snapshot(server);
		context.getInput().holdKey(options -> options.keyJump);
		context.waitFor(minecraft -> minecraft.player.getY() > -48.5, 100);
		context.getInput().releaseKey(options -> options.keyJump);
		context.waitTicks(30);
		double top = context.computeOnClient(minecraft -> minecraft.player.getY()) + 60.0;
		heal(server);
		before = snapshot(server);
		setDampeners(context, server, false);
		context.waitFor(minecraft -> minecraft.player.onGround(), 200);
		context.waitTicks(10);
		setDampeners(context, server, true);
		Measure dive = measure(server, String.format(Locale.ROOT, "piqué amortisseurs coupés depuis %.1f blocs", top), before);
		double expected = 20.0 * Math.sqrt(2.0 * 0.08 * top);
		expect(dive.speedChange() > expected - 3.0 && dive.speedChange() < expected + 1.0, "piqué : " + dive.speedChange() + " m/s, attendu ≈ " + expected);
		expect(dive.damage() > 5.0F && !dive.dead(), "piqué : " + dive.damage() + " points");

		// Marche (sprint) contre un mur, jetpack allumé au sol.
		heal(server);
		server.runCommand("tp @a 0.5 -60 3.5 0 0");
		context.waitTicks(10);
		before = snapshot(server);
		context.getInput().holdKey(options -> options.keySprint);
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(30);
		context.getInput().releaseKey(options -> options.keyUp);
		context.getInput().releaseKey(options -> options.keySprint);
		context.waitTicks(10);
		expectHarmless(measure(server, "marche contre un mur, jetpack allumé", before));

		// Changement de dimension en plein vol : vers l'espace à 30 m/s (élan au-delà de la vitesse du jetpack, conservé Z
		// maintenue ; arrivée sur l'astéroïde de départ, à l'arrêt), puis, dans le vide, retour vers l'Overworld à 30 m/s.
		server.runCommand("tp @a 0.5 -50 -10.5 180 0");
		context.waitTicks(20);
		heal(server);
		before = snapshot(server);
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTick();
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(0.0, 0.0, -1.5));
		context.waitTicks(14);
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE && minecraft.gui.screen() == null, 600);
		context.getInput().releaseKey(options -> options.keyUp);
		context.waitTicks(40);
		expectHarmless(measure(server, "vers l'espace en plein vol (30 m/s)", before));
		space(server, String.format(Locale.ROOT, "tp @a 0.5 %.1f 0.5 0 0", SPACE_Y));
		context.waitTicks(20);
		setDampeners(context, server, false);
		heal(server);
		before = snapshot(server);
		context.runOnClient(minecraft -> minecraft.player.setDeltaMovement(0.0, 0.0, -1.5));
		context.waitTicks(5);
		server.runCommand("spacecraft space return @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() != SpaceDimensions.SPACE && minecraft.gui.screen() == null, 600);
		setDampeners(context, server, true);
		context.waitTicks(60);
		expectHarmless(measure(server, "retour vers l'Overworld en plein vol (30 m/s)", before));
		waitForChunks.run();
	}

	// --- Outils ---------------------------------------------------------------------------------

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Vaisseau le plus proche de {@code point} dans le niveau du joueur (64 blocs au plus). */
	private static ShipEntity ship(MinecraftServer server, Vec3 point) {
		ServerLevel level = player(server).level();
		ShipEntity ship = ShipManager.get(level).nearest(point, 64.0).orElse(null);
		if (ship == null) {
			throw new AssertionError("aucun vaisseau près de " + point);
		}
		return ship;
	}

	private static Snapshot snapshot(TestServerContext server) {
		return server.computeOnServer(s -> {
			ServerPlayer player = player(s);
			PlayerImpacts.Stats stats = PlayerImpacts.stats(player);
			return new Snapshot(player.getHealth(), player.isDeadOrDying(), stats.impacts, stats.hurts, stats.lastSpeedChange, stats.resets);
		});
	}

	/** Santé pleine, délai d'invulnérabilité remis à zéro (chaque mesure part de 20 points). */
	private static void heal(TestServerContext server) {
		server.runOnServer(s -> {
			ServerPlayer player = player(s);
			player.setHealth(player.getMaxHealth());
			player.invulnerableTime = 0;
			player.getFoodData().setFoodLevel(20);
		});
	}

	static void setDampeners(ClientGameTestContext context, TestServerContext server, boolean on) {
		boolean current = context.computeOnClient(minecraft -> ClientSuit.has(minecraft.player, SuitState.DAMPENERS_ON));
		if (current != on) {
			context.getInput().pressKey(ModKeyMappings.DAMPENERS);
		}
		context.waitTicks(2);
		JetpackClientGameTest.waitForServer(context, server, SuitState.DAMPENERS_ON, on);
	}

	private static void expectHarmless(Measure measure) {
		expect(measure.damage() == 0.0F && measure.hurts() == 0 && !measure.dead(), "faux positif : " + measure.label() + " a blessé ("
			+ measure.damage() + " points, choc " + measure.speedChange() + " m/s)");
	}

	private static void logTable() {
		StringBuilder table = new StringBuilder("[ImpactTest] bilan :");
		for (Measure measure : TABLE) {
			table.append(String.format(Locale.ROOT, "%n  %-70s %6.1f m/s %6.2f pts %s", measure.label(), measure.speedChange(), measure.damage(),
				measure.dead() ? "mort" : ""));
		}
		SpaceCraft.LOGGER.info(table.toString());
	}

	static void expect(boolean condition, @Nullable String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
