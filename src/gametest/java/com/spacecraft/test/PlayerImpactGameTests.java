package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.network.payload.ShipViewPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDamageTypes;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.HullGuard;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.gravity.GravityFieldSpec;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.impact.ImpactModel;
import com.spacecraft.survival.impact.PlayerImpacts;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Chocs du personnage côté serveur (COLLISION_DAMAGE.md §8), par le vrai chemin réseau : des paquets de position vanilla
 * ({@code handleMovePlayer} : rejeu anticheat, puis le mixin C3d) ou des pas locaux ({@code ShipLocalMovePayload}) sont
 * injectés pour un joueur fictif en survie ; le serveur trouve lui-même les contacts. Le client n'envoie que des positions
 * possibles (arrêt exact au contact), comme un vrai client.
 *
 * <p>Lots seuls : {@code impact} (gravité normale, vaisseaux sans gravité), {@code impact_zero_g} (gravité naturelle nulle :
 * dérive), {@code impact_no_fall} (règle {@code fall_damage} fausse), {@code impact_pvp_off} (comme {@code impact_zero_g}, règle
 * {@code pvp} fausse : audit 4.H4). Chaque mesure journalise son bilan ({@code [Impact]}).
 */
public class PlayerImpactGameTests {
	private static final String IMPACT = "spacecraft-test:impact";
	private static final String ZERO_G = "spacecraft-test:impact_zero_g";
	private static final String NO_FALL = "spacecraft-test:impact_no_fall";
	private static final String PVP_OFF = "spacecraft-test:impact_pvp_off";
	private static final String UNARMED = "spacecraft-test:impact_unarmed";
	/** Mur (relatif) : plan z = 7, de x = 0 à 7 et de y = 1 à 5. */
	private static final int WALL_Z = 7;
	/** Demi-largeur de la boîte d'un joueur. */
	private static final double HALF_WIDTH = 0.3;

	// --- Outils ---------------------------------------------------------------------------------

	private static void fill(GameTestHelper helper, int x0, int y0, int z0, int x1, int y1, int z1, Block block) {
		for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
			helper.setBlock(pos, block);
		}
	}

	private static void wall(GameTestHelper helper) {
		fill(helper, 0, 1, WALL_Z, 7, 5, WALL_Z, Blocks.STONE);
	}

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	/** Joueur fictif (survie par défaut), jetpack allumé ou non, combinaison pleine. */
	private static ServerPlayer player(GameTestHelper helper, GameType mode, boolean jetpack) {
		ServerPlayer player = ConstructionTests.player(helper, mode, new BlockPos(0, 2, 0), uniqueName("impact"));
		SuitService.runtime(player).set(SuitState.JETPACK_ON, jetpack);
		return player;
	}

	/** Paquet de position vanilla (le client annonce toujours « en l'air » : le serveur ne s'en sert pas). */
	private static void send(GameTestHelper helper, ServerPlayer player, Vec3 world) {
		send(helper, player, world, false);
	}

	private static void send(GameTestHelper helper, ServerPlayer player, Vec3 world, boolean onGround) {
		player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(world, onGround, false));
		helper.assertTrue(player.position().distanceToSqr(world) < 1.0E-10, "position refusée par le serveur : " + world + " → " + player.position());
	}

	/**
	 * Vol vers le point de contact {@code contact} (monde) : {@code samples} ticks à la vitesse {@code velocity} (blocs/tick),
	 * puis un tick partiel de {@code partial} bloc qui s'arrête au contact, puis deux ticks à l'arrêt. L'élan de départ est donné par le
	 * serveur, comme celui d'un vrai joueur (vaisseau quitté, souffle, coup) : en dérive, une vitesse que rien n'explique est refusée
	 * ({@code DriftGuard}, audit de sécurité de la 0.3.0).
	 */
	private static void flyInto(GameTestHelper helper, ServerPlayer player, Vec3 contact, Vec3 velocity, int samples, double partial) {
		flyInto(helper, player, contact, velocity, samples, partial, () -> {
		});
	}

	/** Comme {@link #flyInto}, {@code view} juste avant chaque paquet (vue des vaisseaux annoncée par le client, 1.H2). */
	private static void flyInto(GameTestHelper helper, ServerPlayer player, Vec3 contact, Vec3 velocity, int samples, double partial, Runnable view) {
		Vec3 direction = velocity.normalize();
		Vec3 last = contact.subtract(direction.scale(partial));
		Vec3 start = last.subtract(velocity.scale(samples));
		player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
		player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), velocity));
		for (int i = samples - 1; i >= 0; i--) {
			view.run();
			send(helper, player, last.subtract(velocity.scale(i)));
		}
		for (int i = 0; i < 3; i++) {
			view.run();
			send(helper, player, contact);
		}
	}

	/**
	 * Vue annoncée par le client (1.H2, sixième passage) : il voit {@code ship} à la pose {@code tick}, celle de ses échantillons. Sans
	 * elle, le serveur jugerait ses positions contre la coque à la pose de son horloge par défaut, plus en retard.
	 */
	private static void announce(ServerPlayer player, ShipEntity ship, double tick) {
		HullGuard.onView(player, new ShipViewPayload(List.of(new ShipViewPayload.Entry(ship.getId(), tick))));
	}

	/** Point (monde) où un joueur du couloir {@code lane} (x relatif) touche le mur à hauteur {@code y}. */
	private static Vec3 atWall(GameTestHelper helper, double lane, double y) {
		return helper.absoluteVec(new Vec3(lane, y, WALL_Z - HALF_WIDTH));
	}

	private static void log(String label, ServerPlayer player) {
		PlayerImpacts.Stats stats = PlayerImpacts.stats(player);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Impact] %s : choc %.1f m/s, %.2f points, santé %.2f, mort %s (chocs %d, sans dégâts %d)", label,
			stats.lastSpeedChange, stats.lastDamage, player.getHealth(), player.isDeadOrDying(), stats.impacts, stats.consumed));
	}

	// --- Murs et sol, jetpack allumé (gravité normale) ------------------------------------------

	/**
	 * Lancé en jetpack contre un mur à 5, 15, 25, 35 et 50 m/s : rien à 5 m/s (sous le seuil d'examen, 6 m/s), 0,86, 5,11 et
	 * 11,49 points, puis mort (24,9 points au-delà du mortel, 45 m/s). À 50 m/s, deux ticks d'élan seulement : l'aire du test
	 * fait 8 blocs.
	 */
	@GameTest(environment = IMPACT, skyAccess = true)
	public void wallImpactsGrowWithSpeed(GameTestHelper helper) {
		wall(helper);
		double[] speeds = {5.0, 15.0, 25.0, 35.0, 50.0};
		ServerPlayer[] players = new ServerPlayer[speeds.length];
		try {
			for (int i = 0; i < speeds.length; i++) {
				players[i] = player(helper, GameType.SURVIVAL, true);
				double perTick = speeds[i] / 20.0;
				int samples = perTick > 2.0 ? 2 : 3;
				flyInto(helper, players[i], atWall(helper, 0.5 + 1.5 * i, 2.0), new Vec3(0.0, 0.0, perTick), samples, Math.min(0.2, perTick / 2.0));
				log(String.format(Locale.ROOT, "mur à %.0f m/s", speeds[i]), players[i]);
			}
			helper.assertValueEqual(players[0].getHealth(), 20.0F, "5 m/s : indemne");
			helper.assertValueEqual(PlayerImpacts.stats(players[0]).impacts, 0, "5 m/s : sous le seuil d'examen");
			PlayerImpacts.Stats fifteen = PlayerImpacts.stats(players[1]);
			helper.assertTrue(fifteen.impacts == 1 && Math.abs(fifteen.lastSpeedChange - 15.0) < 0.01, "15 m/s : choc relevé à "
				+ fifteen.lastSpeedChange + " m/s (" + fifteen.impacts + ")");
			helper.assertTrue(Math.abs(players[1].getHealth() - (20.0F - ImpactModel.damage(15.0))) < 0.01F && players[1].getHealth() < 20.0F,
				"15 m/s : blessé, santé " + players[1].getHealth());
			helper.assertTrue(Math.abs(players[2].getHealth() - (20.0F - ImpactModel.damage(25.0))) < 0.01F, "25 m/s : " + players[2].getHealth());
			helper.assertTrue(Math.abs(players[3].getHealth() - (20.0F - ImpactModel.damage(35.0))) < 0.01F && !players[3].isDeadOrDying(),
				"35 m/s : " + players[3].getHealth());
			helper.assertTrue(players[4].isDeadOrDying(), "50 m/s : tué, santé " + players[4].getHealth());
			helper.assertTrue(players[4].getLastDamageSource() != null && players[4].getLastDamageSource().is(ModDamageTypes.IMPACT),
				"type spacecraft:impact");
		} finally {
			for (ServerPlayer player : players) {
				if (player != null) {
					ConstructionTests.remove(helper, player);
				}
			}
		}
		helper.succeed();
	}

	/**
	 * Piqué vers le sol, jetpack allumé : 50 m/s mortel ; descente pleine vitesse du jetpack (C, 20 m/s) : 2,72 points ;
	 * atterrissage doux (6 m/s) indemne ; sur un bloc de slime à 50 m/s indemne ; sur une botte de foin, 20 % des dégâts.
	 */
	@GameTest(environment = IMPACT, skyAccess = true)
	public void groundImpacts(GameTestHelper helper) {
		fill(helper, 0, 1, 0, 7, 1, 7, Blocks.STONE);
		helper.setBlock(new BlockPos(6, 1, 1), Blocks.SLIME_BLOCK);
		helper.setBlock(new BlockPos(6, 1, 5), Blocks.HAY_BLOCK);
		double[][] cases = {{50.0, 1.5, 1.5}, {20.0, 1.5, 5.5}, {6.0, 3.5, 3.5}, {50.0, 6.5, 1.5}, {50.0, 6.5, 5.5}};
		String[] labels = {"piqué à 50 m/s", "descente du jetpack à 20 m/s", "atterrissage doux à 6 m/s", "slime à 50 m/s", "foin à 50 m/s"};
		ServerPlayer[] players = new ServerPlayer[cases.length];
		try {
			for (int i = 0; i < cases.length; i++) {
				players[i] = player(helper, GameType.SURVIVAL, true);
				double perTick = cases[i][0] / 20.0;
				Vec3 ground = helper.absoluteVec(new Vec3(cases[i][1], 2.0, cases[i][2]));
				flyInto(helper, players[i], ground, new Vec3(0.0, -perTick, 0.0), 3, Math.min(0.2, perTick / 2.0));
				log(labels[i], players[i]);
			}
			helper.assertTrue(players[0].isDeadOrDying(), "piqué à 50 m/s : tué");
			// Descente C : choc relevé à 20 m/s, la vitesse maximale du jetpack : 2,72 points.
			PlayerImpacts.Stats descent = PlayerImpacts.stats(players[1]);
			helper.assertTrue(descent.impacts == 1 && Math.abs(descent.lastSpeedChange - 20.0) < 0.01, "descente : choc relevé à "
				+ descent.lastSpeedChange + " m/s (" + descent.impacts + ")");
			helper.assertTrue(Math.abs(players[1].getHealth() - (20.0F - ImpactModel.damage(20.0))) < 0.01F && descent.hurts == 1,
				"descente à 20 m/s : santé " + players[1].getHealth());
			helper.assertValueEqual(players[2].getHealth(), 20.0F, "atterrissage doux : indemne");
			helper.assertValueEqual(players[3].getHealth(), 20.0F, "slime : indemne");
			helper.assertTrue(Math.abs(players[4].getHealth() - (20.0F - 0.2F * ImpactModel.damage(50.0))) < 0.01F, "foin : " + players[4].getHealth());
		} finally {
			for (ServerPlayer player : players) {
				if (player != null) {
					ConstructionTests.remove(helper, player);
				}
			}
		}
		helper.succeed();
	}

	/**
	 * Faux positifs : frôlement d'un mur à 25 m/s (2 m/s vers lui), marche contre le mur, décollage depuis le sol, décélération
	 * dans une toile d'araignée juste avant le mur, téléportation à pleine vitesse contre un mur : aucun dégât.
	 */
	@GameTest(environment = IMPACT, skyAccess = true)
	public void falsePositivesStayHarmless(GameTestHelper helper) {
		wall(helper);
		fill(helper, 0, 1, 0, 7, 1, 6, Blocks.STONE);
		helper.setBlock(new BlockPos(5, 2, 6), Blocks.COBWEB);
		helper.setBlock(new BlockPos(5, 3, 6), Blocks.COBWEB);
		ServerPlayer graze = player(helper, GameType.SURVIVAL, true);
		ServerPlayer walk = player(helper, GameType.SURVIVAL, true);
		ServerPlayer takeOff = player(helper, GameType.SURVIVAL, true);
		ServerPlayer web = player(helper, GameType.SURVIVAL, true);
		ServerPlayer teleported = player(helper, GameType.SURVIVAL, true);
		try {
			// Frôlement : 1,25 bloc/tick le long du mur (x : 25 m/s, qui blesseraient de face), 0,1 vers lui, puis glissade au
			// contact.
			Vec3 touch = atWall(helper, 0.5, 3.0);
			graze.snapTo(touch.x, touch.y, touch.z - 0.3, 0.0F, 0.0F);
			for (int i = 1; i <= 3; i++) {
				send(helper, graze, new Vec3(touch.x + 1.25 * i, touch.y, touch.z - 0.3 + 0.1 * i));
			}
			for (int i = 4; i <= 5; i++) {
				send(helper, graze, new Vec3(touch.x + 1.25 * i, touch.y, touch.z));
			}
			log("frôlement à 25 m/s", graze);
			// Marche (0,22 bloc/tick, sprint) contre le mur, au sol.
			flyInto(helper, walk, atWall(helper, 1.5, 2.0), new Vec3(0.0, 0.0, 0.22), 6, 0.1);
			log("marche contre le mur", walk);
			// Décollage : montée de 0,5 bloc/tick depuis le sol.
			Vec3 floor = helper.absoluteVec(new Vec3(3.5, 2.0, 2.5));
			takeOff.snapTo(floor.x, floor.y, floor.z, 0.0F, 0.0F);
			for (int i = 1; i <= 6; i++) {
				send(helper, takeOff, floor.add(0.0, 0.5 * i, 0.0));
			}
			log("décollage", takeOff);
			// Toile d'araignée (z = 6, contre le mur) abordée à 2,5 blocs/tick : la vitesse tombe à 0,5 puis 0,3, contact lent
			// avec le mur deux ticks plus tard. Sans l'explication par le monde, l'élan d'avant compterait pour 31,5 m/s.
			Vec3 webStart = helper.absoluteVec(new Vec3(5.5, 2.0, 0.5));
			web.snapTo(webStart.x, webStart.y, webStart.z, 0.0F, 0.0F);
			send(helper, web, webStart.add(0.0, 0.0, 2.5));
			send(helper, web, webStart.add(0.0, 0.0, 5.0));
			send(helper, web, webStart.add(0.0, 0.0, 5.5));
			send(helper, web, webStart.add(0.0, 0.0, 5.8));
			send(helper, web, webStart.add(0.0, 0.0, 6.1));
			send(helper, web, webStart.add(0.0, 0.0, 6.2));
			send(helper, web, webStart.add(0.0, 0.0, 6.2));
			log("toile d'araignée puis mur", web);
			// Téléportation : lancé à 2 blocs/tick, téléporté au contact du mur, confirmé, puis immobile.
			Vec3 tpStart = helper.absoluteVec(new Vec3(7.5, 2.0, 0.5));
			teleported.snapTo(tpStart.x, tpStart.y, tpStart.z, 0.0F, 0.0F);
			for (int i = 1; i <= 3; i++) {
				send(helper, teleported, tpStart.add(0.0, 0.0, 0.5 * i));
			}
			Vec3 target = atWall(helper, 7.5, 2.0);
			teleported.connection.teleport(target.x, target.y, target.z, 0.0F, 0.0F);
			ShipAttachGameTests.acceptTeleport(teleported);
			send(helper, teleported, target);
			send(helper, teleported, target);
			log("téléportation contre le mur", teleported);
			for (ServerPlayer player : new ServerPlayer[] {graze, walk, takeOff, web, teleported}) {
				helper.assertValueEqual(player.getHealth(), 20.0F, "aucun dégât : " + player.getScoreboardName());
			}
			helper.assertTrue(PlayerImpacts.stats(web).explained > 0, "toile d'araignée : décélération expliquée par le monde");
		} finally {
			for (ServerPlayer player : new ServerPlayer[] {graze, walk, takeOff, web, teleported}) {
				ConstructionTests.remove(helper, player);
			}
		}
		helper.succeed();
	}

	/**
	 * Anticheat : à 55 m/s, un client qui s'annonce arrêté à un demi-bloc du mur, puis le touche lentement, meurt quand même
	 * (l'approche des ticks d'avant compte, moins le freinage possible du jetpack : 48,8 m/s).
	 */
	@GameTest(environment = IMPACT, skyAccess = true)
	public void impossibleStopBeforeTheWallStillHurts(GameTestHelper helper) {
		wall(helper);
		ServerPlayer player = player(helper, GameType.SURVIVAL, true);
		try {
			Vec3 contact = atWall(helper, 3.5, 2.0);
			Vec3 stop = contact.subtract(0.0, 0.0, 0.5);
			player.snapTo(stop.x, stop.y, stop.z - 5.5, 0.0F, 0.0F);
			send(helper, player, stop.subtract(0.0, 0.0, 2.75));
			send(helper, player, stop);
			send(helper, player, stop);
			send(helper, player, contact);
			log("arrêt annoncé avant le mur à 55 m/s", player);
			helper.assertTrue(player.isDeadOrDying(), "le client tricheur échappe au choc : santé " + player.getHealth());
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Régime : jetpack éteint en gravité, le joueur redevient un joueur Minecraft ordinaire dès la fin du tick.
	 * <ul>
	 *   <li>coupé au tick même de l'atterrissage, à 28 m/s : c'est le choc qui juge (la chute vanilla, encore annulée pendant
	 *       les 2 ticks de grâce, ne compte pas) : 6,80 points ;</li>
	 *   <li>coupé en descente à 1 bloc/tick à 9 blocs du sol, posé plus tard : chute vanilla, l'élan compté comme la hauteur
	 *       qui le donne (v² / 2g = 6,25 blocs) : floor(6,25 + 9 − 3) = 12 points, rien du modèle des chocs ;</li>
	 *   <li>coupé en vol stationnaire à 10 blocs : chute vanilla exacte (7 points), rien du modèle des chocs.</li>
	 * </ul>
	 */
	@GameTest(environment = IMPACT, skyAccess = true, maxTicks = 60)
	public void jetpackOffMidAirFallsLikeVanilla(GameTestHelper helper) {
		fill(helper, 0, 1, 0, 7, 1, 7, Blocks.STONE);
		ServerPlayer last = player(helper, GameType.SURVIVAL, true);
		ServerPlayer diving = player(helper, GameType.SURVIVAL, true);
		ServerPlayer hovering = player(helper, GameType.SURVIVAL, true);
		Vec3 lastGround = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
		Vec3 divingGround = helper.absoluteVec(new Vec3(5.5, 2.0, 1.5));
		Vec3 hoveringGround = helper.absoluteVec(new Vec3(3.5, 2.0, 5.5));
		last.snapTo(lastGround.x, lastGround.y + 14.0, lastGround.z, 0.0F, 0.0F);
		diving.snapTo(divingGround.x, divingGround.y + 10.0, divingGround.z, 0.0F, 0.0F);
		hovering.snapTo(hoveringGround.x, hoveringGround.y + 10.0, hoveringGround.z, 0.0F, 0.0F);
		helper.runAfterDelay(2, () -> {
			helper.assertTrue(PlayerImpacts.owns(last) && PlayerImpacts.owns(diving) && PlayerImpacts.owns(hovering), "régime engagé, jetpack allumé");
			// Coupé au tick même de l'atterrissage, à 1,4 bloc/tick.
			for (int i = 1; i <= 9; i++) {
				send(helper, last, lastGround.add(0.0, 14.0 - 1.4 * i, 0.0));
			}
			SuitService.runtime(last).set(SuitState.JETPACK_ON, false);
			send(helper, last, lastGround, true);
			log("jetpack éteint au tick de l'atterrissage, 28 m/s", last);
			helper.assertTrue(Math.abs(last.getHealth() - (20.0F - ImpactModel.damage(28.0))) < 0.01F, "choc à 28 m/s : santé " + last.getHealth());
			// Coupé en descente à 1 bloc/tick, à 9 blocs du sol.
			send(helper, diving, divingGround.add(0.0, 9.0, 0.0));
			SuitService.runtime(diving).set(SuitState.JETPACK_ON, false);
			// Coupé en vol stationnaire (aucune position récente).
			SuitService.runtime(hovering).set(SuitState.JETPACK_ON, false);
		});
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(!PlayerImpacts.owns(diving) && !PlayerImpacts.owns(hovering), "jetpack coupé en gravité : régime terminé aussitôt");
			helper.assertTrue(Math.abs(diving.fallDistance - 6.25) < 1.0E-6, "élan de 1 bloc/tick : distance de chute 6,25, relevée " + diving.fallDistance);
			helper.assertTrue(hovering.fallDistance == 0.0, "vol stationnaire : distance de chute nulle, relevée " + hovering.fallDistance);
		});
		helper.runAfterDelay(7, () -> {
			int divingHurts = PlayerImpacts.stats(diving).hurts;
			int hoveringHurts = PlayerImpacts.stats(hovering).hurts;
			for (int i = 1; i <= 9; i++) {
				send(helper, diving, divingGround.add(0.0, 9.0 - i, 0.0), i == 9);
			}
			for (int i = 1; i <= 20; i++) {
				send(helper, hovering, hoveringGround.add(0.0, 10.0 - 0.5 * i, 0.0), i == 20);
			}
			log("coupé en descente à 20 m/s, 9 blocs du sol", diving);
			log("coupé en vol stationnaire à 10 blocs", hovering);
			helper.assertTrue(Math.abs(diving.getHealth() - 8.0F) < 0.01F, "chute vanilla avec l'élan : 12 points attendus, santé " + diving.getHealth());
			helper.assertTrue(Math.abs(hovering.getHealth() - 13.0F) < 0.01F, "chute vanilla : 7 points attendus, santé " + hovering.getHealth());
			helper.assertTrue(PlayerImpacts.stats(diving).hurts == divingHurts && PlayerImpacts.stats(hovering).hurts == hoveringHurts,
				"aucun choc du modèle jetpack éteint en gravité");
			ConstructionTests.remove(helper, last);
			ConstructionTests.remove(helper, diving);
			ConstructionTests.remove(helper, hovering);
			helper.succeed();
		});
	}

	/** Créatif et spectateur : aucun dégât, même à 40 m/s. */
	@GameTest(environment = IMPACT, skyAccess = true)
	public void creativeAndSpectatorTakeNothing(GameTestHelper helper) {
		wall(helper);
		ServerPlayer creative = player(helper, GameType.CREATIVE, true);
		ServerPlayer spectator = player(helper, GameType.SPECTATOR, true);
		try {
			flyInto(helper, creative, atWall(helper, 1.5, 2.0), new Vec3(0.0, 0.0, 2.0), 3, 0.2);
			log("créatif à 40 m/s", creative);
			// Spectateur : ses positions traversent tout ; seulement aucun dégât.
			flyInto(helper, spectator, atWall(helper, 5.5, 2.0), new Vec3(0.0, 0.0, 2.0), 3, 0.2);
			log("spectateur à 40 m/s", spectator);
			helper.assertValueEqual(creative.getHealth(), 20.0F, "créatif indemne");
			helper.assertValueEqual(spectator.getHealth(), 20.0F, "spectateur indemne");
		} finally {
			ConstructionTests.remove(helper, creative);
			ConstructionTests.remove(helper, spectator);
		}
		helper.succeed();
	}

	/** Règle {@code fall_damage} fausse : aucun choc ne blesse un joueur. */
	@GameTest(environment = NO_FALL, skyAccess = true)
	public void fallDamageRuleIsRespected(GameTestHelper helper) {
		wall(helper);
		ServerPlayer player = player(helper, GameType.SURVIVAL, true);
		try {
			flyInto(helper, player, atWall(helper, 3.5, 2.0), new Vec3(0.0, 0.0, 2.0), 3, 0.2);
			log("règle fall_damage fausse, 40 m/s", player);
			helper.assertValueEqual(player.getHealth(), 20.0F, "règle fall_damage fausse : indemne");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Souffle de décompression : sa vitesse (1 bloc/tick, 20 m/s) est retirée des chocs ; à 30 m/s contre le mur (souffle
	 * plus 10 m/s de jetpack), le choc compte pour 10 m/s : rien (8,04 points sans la marge) ; à 50 m/s, il compte pour
	 * 30 m/s (8,04 points, et non la mort) ; le souffle passé, un joueur arrêté retrouve des chocs entiers (50 m/s : mort).
	 * À 50 m/s, deux ticks d'élan seulement : l'aire du test fait 8 blocs.
	 */
	@GameTest(environment = IMPACT, skyAccess = true, maxTicks = 40)
	public void blowoutSpeedDoesNotHurt(GameTestHelper helper) {
		wall(helper);
		ServerPlayer blown = player(helper, GameType.SURVIVAL, true);
		ServerPlayer faster = player(helper, GameType.SURVIVAL, true);
		ServerPlayer later = player(helper, GameType.SURVIVAL, true);
		PlayerImpacts.excuse(blown, 1.0);
		PlayerImpacts.excuse(faster, 1.0);
		PlayerImpacts.excuse(later, 1.0);
		flyInto(helper, blown, atWall(helper, 1.5, 2.0), new Vec3(0.0, 0.0, 1.5), 3, 0.2);
		flyInto(helper, faster, atWall(helper, 3.5, 2.0), new Vec3(0.0, 0.0, 2.5), 2, 0.2);
		log("soufflé, 30 m/s", blown);
		log("soufflé, 50 m/s", faster);
		helper.assertTrue(blown.getHealth() == 20.0F && PlayerImpacts.stats(blown).impacts == 1, "30 − 20 m/s : indemne, santé "
			+ blown.getHealth() + " (chocs " + PlayerImpacts.stats(blown).impacts + ")");
		helper.assertTrue(Math.abs(faster.getHealth() - (20.0F - ImpactModel.damage(30.0))) < 0.01F, "50 − 20 m/s : santé " + faster.getHealth());
		// Souffle passé, joueur immobile (aucune position) : la marge cesse.
		helper.runAfterDelay(8, () -> {
			try {
				flyInto(helper, later, atWall(helper, 5.5, 2.0), new Vec3(0.0, 0.0, 2.5), 2, 0.2);
				log("souffle passé, arrêté, puis 50 m/s", later);
				helper.assertTrue(later.isDeadOrDying(), "marge du souffle terminée : choc entier attendu, santé " + later.getHealth());
			} finally {
				ConstructionTests.remove(helper, blown);
				ConstructionTests.remove(helper, faster);
				ConstructionTests.remove(helper, later);
			}
			helper.succeed();
		});
	}

	/**
	 * Crash de vaisseau (blessure {@code ship_crash}) et choc du personnage dans les 10 ticks : seule la plus forte des deux
	 * compte (délai d'invulnérabilité vanilla), jamais leur somme.
	 */
	@GameTest(environment = IMPACT, skyAccess = true)
	public void crashInjuryAndImpactDoNotStack(GameTestHelper helper) {
		wall(helper);
		ServerPlayer player = player(helper, GameType.SURVIVAL, true);
		try {
			player.hurtServer(helper.getLevel(), player.damageSources().source(ModDamageTypes.SHIP_CRASH), 5.0F);
			flyInto(helper, player, atWall(helper, 3.5, 2.0), new Vec3(0.0, 0.0, 1.5), 3, 0.2);
			log("crash (5 points) puis choc à 30 m/s", player);
			helper.assertTrue(Math.abs(player.getHealth() - (20.0F - ImpactModel.damage(30.0))) < 0.01F,
				"la plus forte seulement (8,04, pas 13,04) : santé " + player.getHealth());
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Coques de vaisseaux ---------------------------------------------------------------------

	private static ShipBlockStorage box(int sx, int sy, int sz) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, sx - 1, sy - 1, sz - 1)) {
			storage.setBlockState(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		return storage;
	}

	private static ShipEntity spawn(GameTestHelper helper, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(origin));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		assertOverZone(helper, ship, "à son apparition");
		return ship;
	}

	/**
	 * Le centre de masse du vaisseau (la position de l'entité) est au-dessus de la zone de test, en x et en z. Vanilla ne force que
	 * les chunks qu'elle recoupe : un vaisseau dont le centre tombe dans un chunk voisin n'y est jamais tiqué (ni physique ni
	 * historique des poses, il reste figé), et cela dépend de la place de la zone, tirée au hasard, par rapport aux limites de
	 * chunks. Vérifié ici, un vaisseau sorti de la zone fait échouer le test à chaque fois, et non plus une fois sur quelques-unes
	 * (« historique des poses », build 0.2.0).
	 */
	private static void assertOverZone(GameTestHelper helper, ShipEntity ship, String when) {
		AABB zone = helper.getBounds();
		Vec3 center = ship.position();
		helper.assertTrue(center.x >= zone.minX && center.x < zone.maxX && center.z >= zone.minZ && center.z < zone.maxZ,
			"vaisseau hors de la zone de test " + when + " (chunk non forcé : il n'y serait pas tiqué), en " + helper.relativeVec(center));
	}

	/** Point local au milieu de la face arrière (z minimal) d'un pavé 3 × 3 × 3, à 1 bloc de son bas (pieds du joueur). */
	private static Vec3 rearFace(ShipEntity ship) {
		var bounds = ship.getStorage().bounds();
		return new Vec3(bounds.minX() + 1.5, bounds.minY() + 1.0, bounds.minZ());
	}

	/** Dérive (jetpack éteint, apesanteur) contre une coque immobile (ancrée) à 30 m/s : 8,04 points. */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 40)
	public void driftIntoAStillHull(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, box(3, 3, 3), new BlockPos(2, 12, 5));
		ship.setAnchored(true);
		ServerPlayer player = player(helper, GameType.SURVIVAL, false);
		helper.runAfterDelay(3, () -> {
			try {
				ShipTransform pose = ship.getTransform();
				Vec3 face = pose.toWorld(rearFace(ship));
				Vec3 contact = new Vec3(face.x, face.y, face.z - HALF_WIDTH);
				flyInto(helper, player, contact, new Vec3(0.0, 0.0, 1.5), 3, 0.2);
				log("dérive contre une coque immobile à 30 m/s", player);
				helper.assertTrue(Math.abs(player.getHealth() - (20.0F - ImpactModel.damage(30.0))) < 0.01F, "30 m/s : santé " + player.getHealth());
			} finally {
				ConstructionTests.remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Dans le champ de gravité d'un vaisseau, à plat ou sur le flanc, un mur pris à 25 m/s blesse comme en dérive (5,11 points) : tomber
	 * vers un vaisseau ne protège pas. Une chute lente, elle, ne blesse pas.
	 */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 40)
	public void wallInAShipFieldHurtsLikeADrift(GameTestHelper helper) {
		wall(helper);
		ShipEntity ship = GravityGeneratorGameTests.singleBlock(helper, new BlockPos(3, 6, 3), 0.0);
		GravityGeneratorGameTests.field(ship, BlockPos.ZERO, 5, 5, 5);
		ServerPlayer[] players = new ServerPlayer[3];
		try {
			for (int i = 0; i < players.length; i++) {
				ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(i == 1 ? Math.PI / 2.0 : 0.0));
				players[i] = player(helper, GameType.SURVIVAL, false);
				double speed = i == 2 ? 10.0 : 25.0;
				flyInto(helper, players[i], atWall(helper, 0.5 + 1.5 * i, 2.0), new Vec3(0.0, 0.0, speed / 20.0), 3, 0.2);
				log(String.format(Locale.ROOT, "mur à %.0f m/s dans le champ d'un vaisseau%s", speed, i == 1 ? " sur le flanc" : ""), players[i]);
				helper.assertFalse(PlayerImpacts.drifting(players[i], null, null), "le joueur dérive : hors du champ ?");
				helper.assertTrue(Math.abs(players[i].getHealth() - (20.0F - ImpactModel.damage(speed))) < 0.01F, speed + " m/s : santé " + players[i].getHealth());
			}
		} finally {
			for (ServerPlayer player : players) {
				if (player != null) {
					ConstructionTests.remove(helper, player);
				}
			}
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Dérive à 45 m/s vers une coque qui s'éloigne à 15 m/s : choc à la vitesse relative (30 m/s, 8,04 points ; la vitesse
	 * absolue serait mortelle), à la pose que voyait le client (retard d'affichage), confirmé par l'arrêt à l'échantillon
	 * suivant. Zone de 16 ({@link TopologyTests#WIDE}) : la coque avance de 7,5 blocs vers +z avant la mesure.
	 */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 40)
	public void driftIntoAMovingHullUsesTheRelativeSpeed(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, box(3, 3, 3), new BlockPos(2, 12, 2));
		ship.setVelocity(new Vector3d(0.0, 0.0, 15.0));
		ServerPlayer player = player(helper, GameType.SURVIVAL, false);
		helper.runAfterDelay(10, () -> {
			try {
				assertOverZone(helper, ship, "au choc");
				long now = helper.getLevel().getGameTime();
				ShipTransform seen = ship.poseHistory().at(now - 3);
				helper.assertTrue(seen != null, "historique des poses");
				Vec3 face = seen.toWorld(rearFace(ship));
				Vec3 contact = new Vec3(face.x, face.y, face.z - HALF_WIDTH);
				flyInto(helper, player, contact, new Vec3(0.0, 0.0, 2.25), 3, 0.2, () -> announce(player, ship, now - 3));
				log("dérive contre une coque qui s'éloigne (45 − 15 m/s)", player);
				helper.assertTrue(Math.abs(player.getHealth() - (20.0F - ImpactModel.damage(30.0))) < 0.05F, "30 m/s relatifs : santé " + player.getHealth());
			} finally {
				ConstructionTests.remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Audit 4.H4 : coque en mouvement contre un joueur --------------------------------------------------------------------

	/** Vitesse de la coque (m/s, vers −z) et dérive du joueur à sa rencontre (blocs/tick, vers +z) : 25 + 5 = 30 m/s relatifs. */
	private static final double HULL_SPEED = 25.0;
	private static final Vec3 DRIFT = new Vec3(0.0, 0.0, 0.25);

	/**
	 * Plaque 3 × 3 × 1 lancée vers −z à {@link #HULL_SPEED} depuis {@code origin}, au propriétaire {@code owner} (ou aucun). Les
	 * tests qui en lancent sont dans la zone de 16 ({@link TopologyTests#WIDE}) : en z = 8 et jusqu'en x = 10, elles débordaient de
	 * celle de 8 (voir {@link #assertOverZone}).
	 */
	private static ShipEntity hull(GameTestHelper helper, BlockPos origin, @org.jspecify.annotations.Nullable ServerPlayer owner) {
		ShipEntity ship = spawn(helper, box(3, 3, 1), origin);
		if (owner != null) {
			ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		}
		ship.setVelocity(new Vector3d(0.0, 0.0, -HULL_SPEED));
		return ship;
	}

	/**
	 * Le joueur dérive à 5 m/s vers la face avant (z minimal) de la plaque {@code ship} telle que la voit le client (3 ticks de
	 * retard), la touche, puis est emporté par elle à l'échantillon suivant (confirmation du choc). Échantillons envoyés dans le
	 * même tick, depuis 4,4 blocs : les premiers ne touchent aucune pose de la fenêtre de retard (l'historique du joueur se forme
	 * avant le premier contact). Le serveur ne rogne pas un joueur contre une coque en mouvement (le client fait foi).
	 */
	private static void hitByHull(GameTestHelper helper, ShipEntity ship, ServerPlayer player) {
		assertOverZone(helper, ship, "au choc");
		long now = helper.getLevel().getGameTime();
		ShipTransform seen = ship.poseHistory().at(now - 3);
		helper.assertTrue(seen != null, "historique des poses");
		Vec3 face = seen.toWorld(rearFace(ship));
		Vec3 contact = new Vec3(face.x, face.y, face.z - HALF_WIDTH);
		Vec3 last = contact.subtract(0.0, 0.0, 0.2);
		int samples = 18;
		Vec3 start = last.subtract(DRIFT.scale(samples));
		player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
		for (int i = samples - 1; i >= 0; i--) {
			announce(player, ship, now - 3);
			send(helper, player, last.subtract(DRIFT.scale(i)));
		}
		announce(player, ship, now - 3);
		send(helper, player, contact);
		announce(player, ship, now - 3);
		send(helper, player, contact.add(0.0, 0.0, -HULL_SPEED / 20.0));
	}

	/**
	 * Audit 4.H4, PvP permis : la plaque de Bob (connecté, loin) emporte Alice, qui dérivait à sa rencontre : choc à 30 m/s relatifs
	 * (8,04 points, comme avant), imputé à Bob.
	 */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 40)
	public void movingHullHitIsChargedToItsOwner(GameTestHelper helper) {
		ServerPlayer bob = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 0), uniqueName("h4-bob"));
		ServerPlayer alice = player(helper, GameType.SURVIVAL, false);
		ShipEntity ship = hull(helper, new BlockPos(0, 12, 8), bob);
		helper.runAfterDelay(5, () -> {
			try {
				hitByHull(helper, ship, alice);
				log("plaque de Bob contre Alice, PvP permis", alice);
				helper.assertTrue(Math.abs(alice.getHealth() - (20.0F - ImpactModel.damage(30.0))) < 0.05F, "30 m/s relatifs : santé " + alice.getHealth());
				helper.assertTrue(alice.getLastDamageSource() != null && alice.getLastDamageSource().getEntity() == bob, "Bob doit être l'attaquant");
			} finally {
				ConstructionTests.remove(helper, alice);
				ConstructionTests.remove(helper, bob);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * La plaque de Bob emporte Alice à 25 m/s, puis disparaît : elle dérive jusqu'à un mur, sept blocs plus loin. Armes coupées, ce mur est la
	 * suite du même choc et ne la blesse pas ; il met fin à l'excuse, et le mur suivant, elle le prend à sa propre vitesse. Armes actives et
	 * PvP coupé, le mur la blesse comme avant.
	 */
	private static void thrownIntoAWall(GameTestHelper helper, boolean spared) {
		ServerPlayer bob = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 0), uniqueName("h4-bob"));
		ServerPlayer alice = player(helper, GameType.SURVIVAL, false);
		fill(helper, 0, 9, 3, 5, 15, 3, Blocks.STONE);
		ShipEntity ship = hull(helper, new BlockPos(1, 12, 14), bob);
		TestCleanups.always(helper, () -> {
			fill(helper, 0, 9, 3, 5, 15, 3, Blocks.AIR);
			ConstructionTests.remove(helper, alice);
			ConstructionTests.remove(helper, bob);
			ship.discard();
		});
		double stop = helper.absoluteVec(new Vec3(0.0, 0.0, 4.0 + HALF_WIDTH)).z;
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				hitByHull(helper, ship, alice);
				ship.discard();
				helper.assertValueEqual(alice.getHealth(), 20.0F, "blessée par la coque");
				helper.assertTrue(PlayerImpacts.stats(alice).foreignRefused == 1, "part de la coque refusée : " + PlayerImpacts.stats(alice).foreignRefused);
			})
			.thenExecuteFor(12, () -> {
				Vec3 at = alice.position();
				send(helper, alice, new Vec3(at.x, at.y, Math.max(stop, at.z - HULL_SPEED / 20.0)));
			})
			.thenExecute(() -> {
				log("projetée contre un mur par la plaque de Bob", alice);
				helper.assertTrue(PlayerImpacts.stats(alice).impacts == 2, "chocs relevés : " + PlayerImpacts.stats(alice).impacts);
				if (!spared) {
					helper.assertTrue(alice.getHealth() < 17.0F, "mur sans effet : santé " + alice.getHealth());
					return;
				}
				helper.assertValueEqual(alice.getHealth(), 20.0F, "blessée par le mur où la coque l'a envoyée");
				flyInto(helper, alice, new Vec3(alice.getX(), alice.getY(), stop), new Vec3(0.0, 0.0, -1.25), 3, 0.2);
				log("puis contre ce mur, d'elle-même", alice);
				helper.assertTrue(alice.getHealth() < 17.0F, "sa propre vitesse excusée : santé " + alice.getHealth());
			})
			.thenSucceed();
	}

	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void aHullThatThrowsYouIntoAWallIsOneCrash(GameTestHelper helper) {
		thrownIntoAWall(helper, true);
	}

	@GameTest(environment = PVP_OFF, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void withWeaponsOnTheWallStillHurts(GameTestHelper helper) {
		thrownIntoAWall(helper, false);
	}

	/**
	 * Audit 4.H4, PvP coupé (lot {@code impact_pvp_off}) : la plaque de Bob emporte Alice, qui dérivait à 5 m/s à sa rencontre :
	 * seule la part propre d'Alice (5 m/s, sans danger) compte, elle est indemne (avant : 8,04 points). La plaque de Carol
	 * emporte Carol (son propre vaisseau, un accident) et une plaque sans propriétaire ni pilote emporte Dave : 8,04 points chacun.
	 */
	@GameTest(environment = PVP_OFF, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 40)
	public void movingHullSparesOtherPlayersWithoutPvp(GameTestHelper helper) {
		ServerPlayer bob = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 0), uniqueName("h4-bob"));
		ServerPlayer alice = player(helper, GameType.SURVIVAL, false);
		ServerPlayer carol = player(helper, GameType.SURVIVAL, false);
		ServerPlayer dave = player(helper, GameType.SURVIVAL, false);
		ShipEntity bobs = hull(helper, new BlockPos(0, 12, 8), bob);
		ShipEntity carols = hull(helper, new BlockPos(4, 12, 8), carol);
		ShipEntity ownerless = hull(helper, new BlockPos(8, 12, 8), null);
		helper.runAfterDelay(5, () -> {
			try {
				hitByHull(helper, bobs, alice);
				hitByHull(helper, carols, carol);
				hitByHull(helper, ownerless, dave);
				log("plaque de Bob contre Alice, PvP coupé", alice);
				log("plaque de Carol contre Carol, PvP coupé", carol);
				log("plaque sans propriétaire contre Dave, PvP coupé", dave);
				float hurt = 20.0F - ImpactModel.damage(30.0);
				helper.assertValueEqual(alice.getHealth(), 20.0F, "PvP coupé : Alice blessée par la coque de Bob");
				helper.assertTrue(PlayerImpacts.stats(alice).foreignRefused == 1, "part de la coque refusée : " + PlayerImpacts.stats(alice).foreignRefused);
				helper.assertTrue(Math.abs(carol.getHealth() - hurt) < 0.05F, "sa propre coque : Carol indemne, santé " + carol.getHealth());
				helper.assertTrue(Math.abs(dave.getHealth() - hurt) < 0.05F, "coque sans propriétaire : Dave indemne, santé " + dave.getHealth());
			} finally {
				for (ServerPlayer player : new ServerPlayer[] {alice, carol, dave, bob}) {
					ConstructionTests.remove(helper, player);
				}
				bobs.discard();
				carols.discard();
				ownerless.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Armes coupées, PvP permis (lot {@code impact_unarmed}) : la plaque de Bob emporte Alice, une inconnue, qui n'y perd que sa part propre
	 * (5 m/s, sans danger) ; Eve, de l'équipe de Bob, est blessée. Foncer à 30 m/s dans la coque garée d'un inconnu blesse comme un mur :
	 * c'est sa propre vitesse. Armes actives : {@link #movingHullHitIsChargedToItsOwner}.
	 */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 40)
	public void movingHullSparesStrangersWhileUnarmed(GameTestHelper helper) {
		helper.assertTrue(helper.getLevel().isPvpAllowed(), "PvP permis");
		ServerPlayer bob = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 0), uniqueName("h4-bob"));
		ServerPlayer alice = player(helper, GameType.SURVIVAL, false);
		ServerPlayer eve = player(helper, GameType.SURVIVAL, false);
		ServerPlayer reckless = player(helper, GameType.SURVIVAL, false);
		var scoreboard = helper.getLevel().getScoreboard();
		var team = scoreboard.addPlayerTeam(uniqueName("h4-eq"));
		scoreboard.addPlayerToTeam(bob.getScoreboardName(), team);
		scoreboard.addPlayerToTeam(eve.getScoreboardName(), team);
		ShipEntity[] hulls = {hull(helper, new BlockPos(0, 12, 8), bob), hull(helper, new BlockPos(4, 12, 8), bob), hull(helper, new BlockPos(8, 12, 8), bob)};
		hulls[2].setVelocity(new Vector3d());
		hulls[2].setAnchored(true);
		helper.runAfterDelay(5, () -> {
			try {
				hitByHull(helper, hulls[0], alice);
				hitByHull(helper, hulls[1], eve);
				long now = helper.getLevel().getGameTime();
				Vec3 face = hulls[2].getTransform().toWorld(rearFace(hulls[2]));
				flyInto(helper, reckless, new Vec3(face.x, face.y, face.z - HALF_WIDTH), new Vec3(0.0, 0.0, 1.5), 3, 0.2, () -> announce(reckless, hulls[2], now - 3));
				log("plaque de Bob contre Alice, armes coupées", alice);
				log("plaque de Bob contre Eve, son alliée, armes coupées", eve);
				log("à 30 m/s contre la plaque garée de Bob, armes coupées", reckless);
				float hurt = 20.0F - ImpactModel.damage(30.0);
				helper.assertValueEqual(alice.getHealth(), 20.0F, "Alice blessée par la coque d'un inconnu");
				helper.assertTrue(PlayerImpacts.stats(alice).foreignRefused == 1, "part de la coque refusée : " + PlayerImpacts.stats(alice).foreignRefused);
				helper.assertTrue(Math.abs(eve.getHealth() - hurt) < 0.05F, "coque d'un allié : santé " + eve.getHealth());
				helper.assertTrue(Math.abs(reckless.getHealth() - hurt) < 0.05F, "sa propre vitesse contre une coque garée : santé " + reckless.getHealth());
			} finally {
				scoreboard.removePlayerTeam(team);
				for (ServerPlayer player : new ServerPlayer[] {alice, eve, reckless, bob}) {
					ConstructionTests.remove(helper, player);
				}
				for (ShipEntity ship : hulls) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * À bord d'un vaisseau sans gravité (repère local) : jetpack lancé à 30 m/s contre la paroi, 8,04 points ; posé à 8 m/s sur
	 * le pont, rien ; un joueur qui revendique l'attache en filant à 30 m/s vers le pont (élan monde converti) se blesse au
	 * contact.
	 */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 40)
	public void aboardInTheShipFrame(GameTestHelper helper) {
		// Pont 7 × 7 en y = 9 (relatif), paroi au sud (z local 6) sur 4 blocs.
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 7; x++) {
			for (int z = 0; z < 7; z++) {
				storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
			for (int y = 1; y <= 4; y++) {
				storage.setBlockState(new BlockPos(x, y, 6), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		ShipEntity ship = spawn(helper, storage, new BlockPos(0, 9, 0));
		ServerPlayer flyer = player(helper, GameType.SURVIVAL, true);
		ServerPlayer lander = player(helper, GameType.SURVIVAL, true);
		ServerPlayer claimer = player(helper, GameType.SURVIVAL, true);
		helper.runAfterDelay(3, () -> {
			try {
				var bounds = ship.getStorage().bounds();
				Vec3 origin = new Vec3(bounds.minX(), bounds.minY(), bounds.minZ());
				// Contre la paroi : z local de la face = 6, pieds à 5,7.
				localFlight(helper, ship, flyer, origin.add(1.5, 1.5, 5.7), new Vec3(0.0, 0.0, 1.5), 3, 0.2);
				log("à bord, jetpack contre la paroi à 30 m/s", flyer);
				helper.assertTrue(Math.abs(flyer.getHealth() - (20.0F - ImpactModel.damage(30.0))) < 0.01F, "30 m/s : santé " + flyer.getHealth());
				// Posé sur le pont à 8 m/s.
				localFlight(helper, ship, lander, origin.add(3.5, 1.0, 2.5), new Vec3(0.0, -0.4, 0.0), 3, 0.2);
				log("à bord, posé à 8 m/s", lander);
				helper.assertValueEqual(lander.getHealth(), 20.0F, "atterrissage doux à bord : indemne");
				// Élan monde converti à l'attache : 1,5 bloc/tick vers le bas, revendication à 2 blocs du pont, puis contact.
				Vec3 deck = origin.add(5.5, 1.0, 2.5);
				ShipTransform pose = ship.getTransform();
				Vec3 high = AttachFrames.worldPosition(pose, deck.add(0.0, 6.5, 0.0), claimer.getEyeHeight());
				claimer.snapTo(high.x, high.y, high.z, 0.0F, 0.0F);
				claimer.connection.send(new ClientboundSetEntityMotionPacket(claimer.getId(), new Vec3(0.0, -1.5, 0.0)));
				for (int i = 1; i <= 4; i++) {
					send(helper, claimer, high.subtract(0.0, 1.5 * i, 0.0));
				}
				int seq = ServerShipAttachments.session(claimer).lastClientSeq() + 1;
				ServerShipAttachments.onLocalMove(claimer, localMove(claimer, ship, seq, deck.add(0.0, 0.5, 0.0)));
				helper.assertTrue(ShipAttachable.isAttached(claimer), "attache revendiquée en filant vers le pont");
				ServerShipAttachments.onLocalMove(claimer, localMove(claimer, ship, seq, deck));
				ServerShipAttachments.onLocalMove(claimer, localMove(claimer, ship, seq, deck));
				log("attache en filant à 30 m/s vers le pont", claimer);
				helper.assertTrue(claimer.getHealth() < 20.0F - ImpactModel.damage(25.0), "élan converti : choc au contact, santé " + claimer.getHealth());
			} finally {
				ConstructionTests.remove(helper, flyer);
				ConstructionTests.remove(helper, lander);
				ConstructionTests.remove(helper, claimer);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Pont 7 × 7 en {@code origin} (relatif), paroi au sud (z local 6) sur 4 blocs. */
	private static ShipEntity walledDeck(GameTestHelper helper, BlockPos origin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(6, 0, 6), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 6), new BlockPos(6, 4, 6), TopologyTests.armor());
		ShipEntity ship = spawn(helper, storage, origin);
		ship.setAnchored(true);
		return ship;
	}

	/**
	 * À bord d'un vaisseau sans générateur, dans le champ d'un vaisseau voisin : la paroi prise à 25 m/s blesse comme en apesanteur (5,11
	 * points, ce que valait ce choc avant que les champs n'agissent hors de leur vaisseau). Marche, saut et chute de 3 blocs : indemne. À
	 * bord d'un vaisseau dont le champ agit, rien ne change : c'est la chute vanilla qui juge, une paroi ne blesse pas.
	 */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = 40)
	public void aboardAShipInAnotherShipsField(GameTestHelper helper) {
		ShipEntity ship = walledDeck(helper, new BlockPos(0, 9, 0));
		ShipEntity neighbour = GravityGeneratorGameTests.singleBlock(helper, new BlockPos(3, 7, 3), 0.0);
		GravityGeneratorGameTests.field(neighbour, BlockPos.ZERO, 4, 7, 4);
		ShipEntity powered = walledDeck(helper, new BlockPos(0, 20, 0));
		BlockPos generator = new BlockPos(3, 0, 3);
		powered.gravityFields().put(generator, new GravityFieldSpec(generator, Direction.DOWN, 4, 4, 4, 1.0F, true));
		ServerPlayer thrown = player(helper, GameType.SURVIVAL, false);
		ServerPlayer walker = player(helper, GameType.SURVIVAL, false);
		ServerPlayer owner = player(helper, GameType.SURVIVAL, false);
		Vec3 deck = new Vec3(3.5, 1.0, 1.0);
		Vec3 flight = new Vec3(1.5, 2.5, 5.7 - 0.2 - 3 * 1.25);
		int[] sequence = new int[3];
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				sequence[0] = board(helper, ship, thrown, flight);
				sequence[1] = board(helper, ship, walker, deck);
				sequence[2] = board(helper, powered, owner, flight);
			})
			// Le temps que l'apesanteur d'avant l'attache ne compte plus.
			.thenIdle(SuitSettings.jetpackFallGraceTicks + 3)
			.thenExecute(() -> {
				intoTheWall(helper, ship, thrown, sequence[0], flight);
				log("à bord, dans le champ du voisin, contre la paroi à 25 m/s", thrown);
				walkJumpAndFall(helper, ship, walker, sequence[1], deck);
				log("à bord, dans le champ du voisin, marche, saut et chute de 3 blocs", walker);
				intoTheWall(helper, powered, owner, sequence[2], flight);
				log("à bord, champ du bord, contre la paroi à 25 m/s", owner);
				helper.assertValueEqual(owner.getHealth(), 20.0F, "champ du bord : santé");
				helper.assertValueEqual(walker.getHealth(), 20.0F, "marche, saut et chute de 3 blocs : santé");
				helper.assertTrue(Math.abs(thrown.getHealth() - (20.0F - ImpactModel.damage(25.0))) < 0.01F, "dans le champ du voisin : santé " + thrown.getHealth());
				helper.assertTrue(PlayerImpacts.owns(walker) && !PlayerImpacts.owns(owner), "régime des chocs : " + PlayerImpacts.owns(walker) + ", "
					+ PlayerImpacts.owns(owner));
				for (ServerPlayer player : new ServerPlayer[] {thrown, walker, owner}) {
					ConstructionTests.remove(helper, player);
				}
				ship.discard();
				neighbour.discard();
				powered.discard();
			})
			.thenSucceed();
	}

	/** Attache le joueur, pieds locaux {@code feet} ; numéro de séquence de ses pas ({@link #step}). */
	private static int board(GameTestHelper helper, ShipEntity ship, ServerPlayer player, Vec3 feet) {
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		int seq = ServerShipAttachments.session(player).lastClientSeq() + 1;
		ServerShipAttachments.onLocalMove(player, localMove(player, ship, seq, feet));
		helper.assertTrue(ShipAttachable.isAttached(player), "attache refusée en " + feet);
		return seq;
	}

	private static void step(GameTestHelper helper, ShipEntity ship, ServerPlayer player, int seq, Vec3 feet) {
		ServerShipAttachments.onLocalMove(player, localMove(player, ship, seq, feet));
		helper.assertTrue(ShipAttachable.of(player) != null && ShipAttachable.of(player).feet.distanceToSqr(feet) < 1.0E-10, "pas local refusé : " + feet);
	}

	/** Trois ticks à 25 m/s vers la paroi de {@link #walledDeck}, un tick partiel jusqu'au contact, puis l'arrêt. */
	private static void intoTheWall(GameTestHelper helper, ShipEntity ship, ServerPlayer player, int seq, Vec3 start) {
		for (int i = 1; i <= 3; i++) {
			step(helper, ship, player, seq, start.add(0.0, 0.0, 1.25 * i));
		}
		for (int i = 0; i < 3; i++) {
			step(helper, ship, player, seq, start.add(0.0, 0.0, 3 * 1.25 + 0.2));
		}
	}

	/**
	 * Pas d'un joueur ordinaire sous 1 g, depuis {@code deck} (pieds locaux) : dix pas de course vers +z, un saut, puis une chute de 3 blocs
	 * droit vers le pont, dernier pas tronqué au sol comme chez le client.
	 */
	private static void walkJumpAndFall(GameTestHelper helper, ShipEntity ship, ServerPlayer player, int seq, Vec3 deck) {
		for (int i = 1; i <= 10; i++) {
			step(helper, ship, player, seq, deck.add(0.0, 0.0, 0.28 * i));
		}
		Vec3 at = deck.add(0.0, 0.0, 2.8);
		arc(helper, ship, player, seq, at, 0.0, 0.42);
		// Monté là par autre chose que des pas : la chute part de l'arrêt.
		ShipAttachable.of(player).feet = at.add(0.0, 3.0, 0.0);
		PlayerImpacts.onCorrected(player);
		step(helper, ship, player, seq, at.add(0.0, 3.0, 0.0));
		arc(helper, ship, player, seq, at, 3.0, 0.0);
	}

	/** Trajectoire vanilla (0,08, traînée 0,98) de la hauteur {@code height}, à la vitesse {@code speed} vers le haut, jusqu'au sol. */
	private static void arc(GameTestHelper helper, ShipEntity ship, ServerPlayer player, int seq, Vec3 ground, double height, double speed) {
		do {
			height = Math.max(0.0, height + speed);
			speed = (speed - 0.08) * 0.98F;
			step(helper, ship, player, seq, ground.add(0.0, height, 0.0));
		} while (height > 0.0);
		step(helper, ship, player, seq, ground);
		step(helper, ship, player, seq, ground);
	}

	private static ShipLocalMovePayload localMove(ServerPlayer player, ShipEntity ship, int seq, Vec3 feet) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		return new ShipLocalMovePayload(seq, session.serverSeq(), ship.getId(), ship.level().getGameTime(), feet, Vec3.ZERO, 0.0F, 0.0F, 0);
	}

	/**
	 * Attache à {@code ship} en un point de départ, puis pas locaux : {@code samples} ticks à {@code velocity}, tick partiel de
	 * {@code partial} bloc jusqu'à {@code contact} (pieds locaux), puis deux ticks à l'arrêt.
	 */
	private static void localFlight(GameTestHelper helper, ShipEntity ship, ServerPlayer player, Vec3 contact, Vec3 velocity, int samples,
		double partial) {
		Vec3 direction = velocity.normalize();
		Vec3 last = contact.subtract(direction.scale(partial));
		Vec3 start = last.subtract(velocity.scale(samples));
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), start, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		int seq = ServerShipAttachments.session(player).lastClientSeq() + 1;
		ServerShipAttachments.onLocalMove(player, localMove(player, ship, seq, start));
		helper.assertTrue(ShipAttachable.isAttached(player), "attache refusée en " + start);
		Consumer<Vec3> step = feet -> {
			ServerShipAttachments.onLocalMove(player, localMove(player, ship, seq, feet));
			helper.assertTrue(ShipAttachable.of(player) != null && ShipAttachable.of(player).feet.distanceToSqr(feet) < 1.0E-10,
				"pas local refusé : " + feet);
		};
		for (int i = samples - 1; i >= 0; i--) {
			step.accept(last.subtract(velocity.scale(i)));
		}
		step.accept(contact);
		step.accept(contact);
		step.accept(contact);
	}
}
