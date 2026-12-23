package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3d;

/**
 * Collisions avec les <em>blocs du monde</em> voisins d'une grille devenue vaisseau, avec de vraies entrées (marche,
 * course, saut) et la vraie physique client (retour de jeu : « tu peux passer au travers les blocs adjacents à la grille
 * quand tu sautes », « à côté ou en tombant du vaisseau ; j'ai traversé un bloc du monde »).
 *
 * <p>Chaque scénario construit une grille posée sur l'herbe du monde plat (dessus en y = −60) au contact de blocs du
 * monde, l'assemble, puis fait marcher, courir et sauter le joueur. À chaque tick, la boîte du joueur (client, et celle
 * du serveur) ne doit recouper aucun bloc du monde de plus de {@link #TOLERANCE} :
 * <ol>
 *   <li>saut depuis le pont contre un mur du monde contigu au vaisseau ;</li>
 *   <li>sauts sous un plafond du monde au-dessus du pont ;</li>
 *   <li>accroupi sous un plafond bas du monde (dalle, 1,5 bloc de passage), touche relâchée puis saut : le joueur reste
 *       accroupi ;</li>
 *   <li>saut depuis le sol du monde, à côté du vaisseau, vers le coin formé par le pont et le mur contigu ;</li>
 *   <li>chute par une trappe d'un pont surélevé sur le sol du monde, dans l'emprise du vaisseau ;</li>
 *   <li>chute du bord du pont, en courant, dans une tranchée du monde fermée par un mur ;</li>
 *   <li>vaisseau en mouvement lent (gravité des vaisseaux coupée) : saut du pont vers un mur du monde.</li>
 * </ol>
 * Aucune correction serveur n'est attendue (même règle de collision des deux côtés), et le joueur porté par le pont n'en
 * est jamais détaché (pas de bascule attaché/détaché contre un mur ou un plafond).
 */
public class JumpCollisionClientGameTest implements FabricClientGameTest {
	/** Dessus de l'herbe du monde plat de test. */
	private static final int GROUND = -60;
	/** Recouvrement toléré entre la boîte du joueur et un bloc du monde (arrondis). */
	private static final double TOLERANCE = 1.0e-3;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		List<String> failures = new ArrayList<>();
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			ShipSettings.gravityEnabled = true;
			Runnable waitForChunks = () -> world.getConnection().waitForChunksRender();

			wallBesideDeck(context, server, waitForChunks, failures);
			ceilingAboveDeck(context, server, waitForChunks, failures);
			crouchUnderLowCeiling(context, server, waitForChunks, failures);
			jumpFromBesideTheShip(context, server, waitForChunks, failures);
			fallThroughHatch(context, server, waitForChunks, failures);
			runOffTheEdgeIntoTrench(context, server, waitForChunks, failures);
			ShipSettings.gravityEnabled = false;
			slowShipAlongWall(context, server, waitForChunks, failures);

			int corrections = server.computeOnServer(s -> ServerShipAttachments.session(player(s)).corrections);
			if (corrections != 0) {
				failures.add(corrections + " correction(s) serveur pendant les scénarios (règles de collision client et serveur différentes)");
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
		if (!failures.isEmpty()) {
			throw new AssertionError("Traversée de blocs du monde :\n- " + String.join("\n- ", failures));
		}
	}

	// --- Scénarios ------------------------------------------------------------------------------

	/** 1. Pont 5×5 posé au sol, mur de pierre contigu à l'est (x = 13) : course et sauts vers le mur. */
	private static void wallBesideDeck(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, List<String> failures) {
		server.runCommand("fill 8 " + GROUND + " 0 12 " + GROUND + " 4 spacecraft:heavy_armor_block");
		server.runCommand("fill 13 " + GROUND + " -2 13 " + (GROUND + 4) + " 6 stone");
		assemble(context, server, 10, GROUND, 2);
		standOn(context, server, waitForChunks, 10.5, GROUND + 1, 2.5, -90.0F, "mur contigu");
		Run run = drive(context, server, 40, tick -> keys(true, true, true), box -> box.maxX);
		run.check(failures, "mur contigu (saut depuis le pont)");
		if (run.maxOf > 13.0 + TOLERANCE) {
			failures.add(String.format(Locale.ROOT, "mur contigu : la boîte du joueur a atteint x = %.3f, au-delà de la face du mur (13)", run.maxOf));
		}
		run.stayedAttached(failures, "mur contigu");
		Shots.take(context, "jump_collision_01_mur_contigu");
	}

	/** 2. Pont 5×5 posé au sol, plafond de pierre du monde deux blocs au-dessus : sauts sur place. */
	private static void ceilingAboveDeck(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, List<String> failures) {
		server.runCommand("fill 8 " + GROUND + " 12 12 " + GROUND + " 16 spacecraft:heavy_armor_block");
		int ceiling = GROUND + 3;
		server.runCommand("fill 7 " + ceiling + " 11 13 " + ceiling + " 17 stone");
		assemble(context, server, 10, GROUND, 14);
		standOn(context, server, waitForChunks, 10.5, GROUND + 1, 14.5, -90.0F, "plafond");
		Run run = drive(context, server, 40, tick -> keys(false, false, true), box -> box.maxY);
		run.check(failures, "plafond du monde (sauts sur place)");
		if (run.maxOf > ceiling + TOLERANCE) {
			failures.add(String.format(Locale.ROOT, "plafond : la tête du joueur a atteint y = %.3f, au-dessus du dessous du plafond (%d)", run.maxOf,
				ceiling));
		}
		run.stayedAttached(failures, "plafond");
		Shots.take(context, "jump_collision_02_plafond");
	}

	/**
	 * 2 bis. Pont 5×5 posé au sol, moitié est couverte par un plafond bas du monde (dalles du haut : 1,5 bloc de passage) :
	 * le joueur s'y glisse accroupi, relâche la touche (il doit rester accroupi : debout, sa tête entrerait dans la dalle),
	 * puis saute.
	 */
	private static void crouchUnderLowCeiling(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks,
		List<String> failures) {
		server.runCommand("fill 8 " + GROUND + " -12 12 " + GROUND + " -8 spacecraft:heavy_armor_block");
		double slabBottom = GROUND + 2.5;
		server.runCommand("fill 10 " + (GROUND + 2) + " -13 14 " + (GROUND + 2) + " -7 minecraft:stone_slab[type=top]");
		assemble(context, server, 10, GROUND, -10);
		standOn(context, server, waitForChunks, 8.5, GROUND + 1, -9.5, -90.0F, "plafond bas");
		Run run = drive(context, server, 70, tick -> new Keys(tick < 40, false, tick >= 50, tick < 40), box -> box.maxY);
		run.check(failures, "plafond bas (accroupi, touche relâchée, saut)");
		if (run.maxOf > slabBottom + TOLERANCE) {
			failures.add(String.format(Locale.ROOT, "plafond bas : la tête du joueur a atteint y = %.3f, au-dessus du dessous des dalles (%.1f)",
				run.maxOf, slabBottom));
		}
		double reached = context.computeOnClient(minecraft -> minecraft.player.getBoundingBox().minX);
		if (reached < 10.0) {
			failures.add(String.format(Locale.ROOT, "plafond bas : le joueur n'est pas passé sous les dalles (bord ouest de sa boîte en x = %.3f)",
				reached));
		}
		run.stayedAttached(failures, "plafond bas");
		Shots.take(context, "jump_collision_02b_plafond_bas");
	}

	/**
	 * 3. À côté du vaisseau : le joueur, debout sur l'herbe au sud du pont et contre le mur du monde contigu, court et saute
	 * vers le nord-est, sur le pont et contre le mur.
	 */
	private static void jumpFromBesideTheShip(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks,
		List<String> failures) {
		server.runCommand("fill 8 " + GROUND + " 24 12 " + GROUND + " 28 spacecraft:heavy_armor_block");
		server.runCommand("fill 13 " + GROUND + " 22 13 " + (GROUND + 4) + " 32 stone");
		assemble(context, server, 10, GROUND, 26);
		server.runCommand(String.format(Locale.ROOT, "tp @a 12.4 %d 30.0 -135 0", GROUND));
		context.waitTicks(15);
		waitForChunks.run();
		Run run = drive(context, server, 40, tick -> keys(true, true, true), box -> box.maxX);
		run.check(failures, "à côté du vaisseau (saut depuis le sol du monde)");
		if (run.maxOf > 13.0 + TOLERANCE) {
			failures.add(String.format(Locale.ROOT, "à côté : la boîte du joueur a atteint x = %.3f, au-delà de la face du mur (13)", run.maxOf));
		}
		if (run.attachedTicks == 0) {
			failures.add("à côté : le joueur ne s'est jamais attaché au vaisseau (scénario sans objet)");
		}
		Shots.take(context, "jump_collision_03_a_cote");
	}

	/**
	 * 4. Pont 6×6 surélevé (dessus en y = −57) sur quatre pieds, trappe 2×2 au milieu : le joueur y tombe et atterrit sur
	 * l'herbe, dans l'emprise du vaisseau.
	 */
	private static void fallThroughHatch(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, List<String> failures) {
		int deck = GROUND + 2;
		server.runCommand("fill 8 " + deck + " 36 13 " + deck + " 41 spacecraft:heavy_armor_block");
		server.runCommand("fill 10 " + deck + " 38 11 " + deck + " 39 air");
		for (int[] leg : new int[][] {{8, 36}, {13, 36}, {8, 41}, {13, 41}}) {
			server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d spacecraft:heavy_armor_block", leg[0], GROUND, leg[1], leg[0],
				deck - 1, leg[1]));
		}
		assemble(context, server, 8, GROUND, 36);
		standOn(context, server, waitForChunks, 9.2, deck + 1, 38.9, -90.0F, "trappe");
		Run run = drive(context, server, 30, tick -> keys(tick < 8, false, false), box -> -box.minY);
		run.check(failures, "trappe (chute sur le sol du monde dans l'emprise du vaisseau)");
		double lowest = -run.maxOf;
		if (lowest < GROUND - TOLERANCE) {
			failures.add(String.format(Locale.ROOT, "trappe : les pieds du joueur sont descendus à y = %.3f, sous le sol du monde (%d)", lowest,
				GROUND));
		}
		Shots.take(context, "jump_collision_04_trappe");
	}

	/**
	 * 5. Pont 5×5 posé au sol ; à l'est, une tranchée du monde d'un bloc de large et deux de profondeur, fermée par un mur
	 * (x = 14) : le joueur court et saute du bord du pont, tombe dans la tranchée, élan vers le mur.
	 */
	private static void runOffTheEdgeIntoTrench(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks,
		List<String> failures) {
		server.runCommand("fill 8 " + GROUND + " 48 12 " + GROUND + " 52 spacecraft:heavy_armor_block");
		server.runCommand("fill 13 " + (GROUND - 2) + " 46 13 " + (GROUND - 1) + " 54 air");
		server.runCommand("fill 14 " + (GROUND - 2) + " 46 14 " + (GROUND + 4) + " 54 stone");
		assemble(context, server, 10, GROUND, 50);
		standOn(context, server, waitForChunks, 10.5, GROUND + 1, 50.5, -90.0F, "tranchée");
		Run run = drive(context, server, 40, tick -> keys(true, true, tick >= 6), box -> box.maxX);
		run.check(failures, "tranchée (chute du bord du pont contre un mur du monde)");
		if (run.maxOf > 14.0 + TOLERANCE) {
			failures.add(String.format(Locale.ROOT, "tranchée : la boîte du joueur a atteint x = %.3f, au-delà de la face du mur (14)", run.maxOf));
		}
		Shots.take(context, "jump_collision_05_tranchee");
	}

	/**
	 * 6. Gravité des vaisseaux coupée : pont 5×5 en l'air (dessus en y = −54) qui glisse vers le sud à 1 m/s le long d'un
	 * mur du monde, un bloc à l'est de son bord ; le joueur court et saute vers le mur.
	 */
	private static void slowShipAlongWall(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, List<String> failures) {
		int deck = GROUND + 5;
		server.runCommand("fill 8 " + deck + " 60 12 " + deck + " 64 spacecraft:heavy_armor_block");
		server.runCommand("fill 14 " + (deck - 2) + " 50 14 " + (deck + 5) + " 80 stone");
		int shipId = assemble(context, server, 10, deck, 62);
		standOn(context, server, waitForChunks, 10.5, deck + 1, 62.5, -90.0F, "vaisseau lent");
		server.runOnServer(s -> ship(s, shipId).setVelocity(new Vector3d(0.0, 0.0, 1.0)));
		context.waitTicks(5);
		Run run = drive(context, server, 30, tick -> keys(true, true, true), box -> box.maxX);
		run.check(failures, "vaisseau lent (saut vers un mur du monde)");
		if (run.maxOf > 14.0 + TOLERANCE) {
			failures.add(String.format(Locale.ROOT, "vaisseau lent : la boîte du joueur a atteint x = %.3f, au-delà de la face du mur (14)",
				run.maxOf));
		}
		Shots.take(context, "jump_collision_06_vaisseau_lent");
		server.runOnServer(s -> ship(s, shipId).setVelocity(new Vector3d()));
	}

	// --- Conduite et mesures --------------------------------------------------------------------

	private record Keys(boolean forward, boolean sprint, boolean jump, boolean sneak) {
	}

	private static Keys keys(boolean forward, boolean sprint, boolean jump) {
		return new Keys(forward, sprint, jump, false);
	}

	@FunctionalInterface
	private interface Plan {
		Keys at(int tick);
	}

	/** Mesures d'une conduite : recouvrements maximaux client et serveur, extremum suivi, ticks attachés, transitions. */
	private static final class Run {
		double clientPenetration;
		double serverPenetration;
		double maxOf = Double.NEGATIVE_INFINITY;
		int attachedTicks;
		int transitions;
		String worst = "-";

		/** Le joueur, porté par le pont, n'en a jamais été détaché pendant la conduite. */
		void stayedAttached(List<String> failures, String name) {
			if (transitions != 0) {
				failures.add(name + " : " + transitions + " bascule(s) attaché/détaché alors que le pont porte le joueur");
			}
		}

		void check(List<String> failures, String name) {
			SpaceCraft.LOGGER.info("[JumpCollisionTest] {} : recouvrement monde client {} serveur {}, extremum {}, {} tick(s) attaché(s), {} transition(s), pire : {}",
				name, String.format(Locale.ROOT, "%.4f", clientPenetration), String.format(Locale.ROOT, "%.4f", serverPenetration),
				String.format(Locale.ROOT, "%.4f", maxOf), attachedTicks, transitions, worst);
			if (clientPenetration > TOLERANCE || serverPenetration > TOLERANCE) {
				failures.add(String.format(Locale.ROOT, "%s : boîte du joueur dans un bloc du monde de %.3f (client) / %.3f (serveur) ; pire : %s", name,
					clientPenetration, serverPenetration, worst));
			}
		}
	}

	private record ClientSample(boolean attached, AABB box, double penetration, Vec3 feet) {
	}

	/** Conduit le joueur {@code ticks} ticks selon {@code plan} et mesure, à chaque tick, client et serveur. */
	private static Run drive(ClientGameTestContext context, TestServerContext server, int ticks, Plan plan, ToDoubleFunction<AABB> tracked) {
		Run run = new Run();
		Keys held = keys(false, false, false);
		boolean wasAttached = context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player));
		try {
			for (int tick = 0; tick < ticks; tick++) {
				Keys wanted = plan.at(tick);
				held = apply(context, held, wanted);
				context.waitTick();
				ClientSample sample = context.computeOnClient(minecraft -> {
					AABB box = minecraft.player.getBoundingBox();
					ShipAttachment attachment = ShipAttachable.of(minecraft.player);
					return new ClientSample(attachment != null, box, penetration(minecraft.level, box),
						attachment != null ? attachment.feet : minecraft.player.position());
				});
				double serverPenetration = server.computeOnServer(s -> penetration(s.overworld(), player(s).getBoundingBox()));
				if (sample.penetration > run.clientPenetration || serverPenetration > run.serverPenetration) {
					run.worst = String.format(Locale.ROOT, "tick %d, %s, boîte %s, pieds %s", tick, sample.attached ? "attaché" : "détaché",
						describe(sample.box), sample.feet);
				}
				run.clientPenetration = Math.max(run.clientPenetration, sample.penetration);
				run.serverPenetration = Math.max(run.serverPenetration, serverPenetration);
				run.maxOf = Math.max(run.maxOf, tracked.applyAsDouble(sample.box));
				run.attachedTicks += sample.attached ? 1 : 0;
				if (sample.attached != wasAttached) {
					run.transitions++;
					wasAttached = sample.attached;
				}
			}
		} finally {
			apply(context, held, keys(false, false, false));
		}
		context.waitTicks(10);
		return run;
	}

	private static Keys apply(ClientGameTestContext context, Keys held, Keys wanted) {
		toggle(context, held.forward, wanted.forward, options -> options.keyUp);
		toggle(context, held.sprint, wanted.sprint, options -> options.keySprint);
		toggle(context, held.jump, wanted.jump, options -> options.keyJump);
		toggle(context, held.sneak, wanted.sneak, options -> options.keyShift);
		return wanted;
	}

	private static void toggle(ClientGameTestContext context, boolean held, boolean wanted, Function<Options, KeyMapping> key) {
		if (wanted && !held) {
			context.getInput().holdKey(key);
		} else if (!wanted && held) {
			context.getInput().releaseKey(key);
		}
	}

	/**
	 * Plus grand recouvrement (profondeur minimale sur les trois axes) entre la boîte et les formes de collision des blocs
	 * du monde ; 0 si elle n'en recoupe aucune.
	 */
	private static double penetration(Level level, AABB box) {
		double worst = 0.0;
		for (VoxelShape shape : level.getBlockCollisions(null, box.deflate(1.0e-5))) {
			for (AABB part : shape.toAabbs()) {
				double dx = Math.min(box.maxX, part.maxX) - Math.max(box.minX, part.minX);
				double dy = Math.min(box.maxY, part.maxY) - Math.max(box.minY, part.minY);
				double dz = Math.min(box.maxZ, part.maxZ) - Math.max(box.minZ, part.minZ);
				worst = Math.max(worst, Math.min(dx, Math.min(dy, dz)));
			}
		}
		return worst;
	}

	private static String describe(AABB box) {
		return String.format(Locale.ROOT, "[%.3f %.3f %.3f → %.3f %.3f %.3f]", box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
	}

	// --- Mise en place --------------------------------------------------------------------------

	/** Assemble la grille qui contient (x, y, z) et attend qu'elle se pose ; renvoie l'identifiant du vaisseau. */
	private static int assemble(ClientGameTestContext context, TestServerContext server, int x, int y, int z) {
		context.waitTicks(2);
		int before = server.computeOnServer(s -> ShipManager.get(s.overworld()).size());
		server.runCommand(String.format(Locale.ROOT, "spacecraft ship assemble %d %d %d", x, y, z));
		context.waitTicks(2);
		int shipId = server.computeOnServer(s -> {
			ShipEntity newest = null;
			for (ShipEntity ship : ShipManager.get(s.overworld()).ships()) {
				if (newest == null || ship.getId() > newest.getId()) {
					newest = ship;
				}
			}
			return ShipManager.get(s.overworld()).size() > before && newest != null ? newest.getId() : -1;
		});
		if (shipId < 0) {
			throw new AssertionError("Assemblage refusé en " + x + " " + y + " " + z);
		}
		// Posé : le vaisseau s'endort (ou, gravité coupée, reste immobile).
		for (int tick = 0; tick < 100; tick++) {
			if (server.computeOnServer(s -> ship(s, shipId).isAsleep())) {
				break;
			}
			context.waitTick();
		}
		return shipId;
	}

	/** Téléporte le joueur sur un pont et vérifie qu'il s'y attache (client et serveur). */
	private static void standOn(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, double x, double y, double z,
		float yaw, String moment) {
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.1f 0", x, y, z, yaw));
		context.waitTicks(15);
		waitForChunks.run();
		boolean client = context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player)
			&& ClientAttachment.shipOf(minecraft.player) != null);
		boolean serverSide = server.computeOnServer(s -> ShipAttachable.isAttached(player(s)));
		if (!client || !serverSide) {
			throw new AssertionError("Joueur non attaché au pont (" + moment + ") : client " + client + ", serveur " + serverSide);
		}
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		ShipEntity ship = ShipManager.get(server.overworld()).byId(id);
		if (ship == null) {
			throw new AssertionError("Vaisseau " + id + " introuvable");
		}
		return ship;
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}
}
