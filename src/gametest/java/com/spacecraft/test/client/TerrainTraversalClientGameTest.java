package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.network.ClientLatencySimulator;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.HullPath;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.test.WorldOverlap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Traversée du terrain près d'un vaisseau (docs/TRAVERSEE_DESIGN.md), vraies entrées, partie solo puis serveur dédié : « il est possible
 * de passer à travers les blocs quand tu es à proximité d'une grille ». Un grand vaisseau en L au-dessus du fond d'une fosse de pierre,
 * penché de 7° ou de 45°, immobile, puis en mouvement lent et en rotation ; le joueur descend au fond et se promène contre le sol et les
 * parois, à pied, en jetpack, en apesanteur (jetpack, puis dérive). Puis une plateforme penchée amène la paroi contre le joueur debout sur
 * son bord, sans aucune touche ; une rampe, à descendre jusqu'à la roche puis à remonter ; un saut sur un pont penché contre la paroi. Le
 * serveur dédié rejoue ces scènes avec 300 ms de latence sur les poses du vaisseau.
 *
 * <p>À chaque tick, la boîte réelle du joueur (droite dans le monde s'il est libre, droite dans le vaisseau s'il est à bord) ne recoupe
 * aucun bloc du monde de plus de {@link #TOLERANCE}, son œil reste dans la fosse, et sa boîte serveur, libre, ne recoupe rien non plus.
 * Au fond de la fosse, sur la roche, il appartient au monde ; il ne bascule pas sans arrêt d'un repère à l'autre.
 */
public class TerrainTraversalClientGameTest implements FabricClientGameTest {
	private static final String TAG = "[TerrainTraversal]";
	/** Recouvrement toléré (blocs) : arrondis des poses et des boîtes. */
	private static final double TOLERANCE = 2.0E-3;
	/** Intérieur de la fosse : {@code [X0, X0 + SIZE] × [Z0, Z0 + SIZE]}, parois de {@link #WALL} blocs. */
	private static final int X0 = 100;
	private static final int Z0 = 0;
	private static final int SIZE = 36;
	private static final int DEPTH = 22;
	private static final int WALL = 3;
	/** Latence simulée (ticks) des poses du vaisseau : 300 ms. */
	private static final int LATENCY = 6;
	/** Bascules attaché/détaché tolérées sur une scène (une montée à bord et une descente, plus un saut mal placé). */
	private static final int MAX_FLIPS = 8;
	/** Scènes lancées (débuts de libellés séparés par « ; »), toutes par défaut. */
	private static final String ONLY = System.getProperty("spacecraft.traversal", "");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		List<String> failures = new ArrayList<>();
		try {
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				ShipSettings.gravityEnabled = false;
				world.getConnection().waitForChunksRender();
				new Scenes(context, world.getServer(), "solo", failures).run(0);
			}
			try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
				ShipSettings.gravityEnabled = false;
				try (TestDedicatedServerConnection connection = server.connect()) {
					connection.waitForChunksRender();
					new Scenes(context, server, "dédié", failures).run(0);
					new Scenes(context, server, "dédié 300 ms", failures).run(LATENCY);
				}
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> ClientLatencySimulator.setDelayTicks(0));
		}
		if (!failures.isEmpty()) {
			throw new AssertionError(TAG + " " + failures.size() + " échec(s) :\n- " + String.join("\n- ", failures));
		}
	}

	private enum Travel {
		FOOT, JETPACK, DRIFT
	}

	private enum Squeeze {
		/** Rien ne le serre : jamais dans la coque, ni refusé, ni poussé, ni étouffé, ni détaché de force. */
		NONE,
		/** Contre la roche à bord : un serveur dédié peut le rendre au monde ({@code OBSTRUCTED}). */
		LEANING,
		/** Le vaisseau bouge contre lui : il peut aussi le pousser ou l'étouffer. */
		MOVING,
		/** Pris entre une cloison du vaisseau et la roche : le serveur peut aussi refuser ses pas et sa ré-attache. */
		CRUSHED
	}

	/** Touches tenues et direction du regard (monde) d'un tick. */
	private record Keys(boolean forward, boolean sprint, boolean jump, boolean sneak) {
	}

	private static final class Scenes {
		private final ClientGameTestContext context;
		private final TestServerContext server;
		private final String where;
		private final List<String> failures;
		private Keys held = new Keys(false, false, false, false);
		private int shipId = -1;

		Scenes(ClientGameTestContext context, TestServerContext server, String where, List<String> failures) {
			this.context = context;
			this.server = server;
			this.where = where;
			this.failures = failures;
		}

		void run(int latency) {
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				ClientLatencySimulator.setDelayTicks(latency);
			});
			for (String command : new String[] {"time set noon", "weather clear", "gamerule advance_time false"}) {
				server.runCommand(command);
			}
			for (boolean space : new boolean[] {false, true}) {
				digPit(space);
				for (double tilt : new double[] {7.0, 45.0}) {
					if (!space) {
						scene(space, tilt, Travel.FOOT);
					}
					scene(space, tilt, Travel.JETPACK);
					if (space) {
						scene(space, tilt, Travel.DRIFT);
					}
				}
				if (!space) {
					pushed(15.0);
					pushed(-15.0);
					ramp(20.0);
					ramp(45.0);
					landing(20.0);
					landing(-20.0);
					overhang(20.0);
					overhang(45.0);
					flank(20.0);
					flank(45.0);
					fall();
					for (double start : new double[] {0.0, 0.2, 0.4}) {
						wedged(start);
					}
					imposed();
				}
			}
		}

		private static int floor(boolean space) {
			return space ? 70 : -55;
		}

		private static ServerLevel level(MinecraftServer server, boolean space) {
			return space ? server.getLevel(SpaceDimensions.SPACE) : server.overworld();
		}

		/** Fosse à parois et fond de pierre épais de {@link #WALL} blocs, ouverte en haut. */
		private void digPit(boolean space) {
			int floor = floor(space);
			String in = space ? "execute in spacecraft:space run " : "";
			server.runCommand("gamemode creative @a");
			server.runCommand(String.format(Locale.ROOT, "%stp @a %d %d %d 0 0", in, X0 + SIZE / 2, floor + DEPTH + 12, Z0 + SIZE / 2));
			context.waitTicks(40);
			server.runOnServer(s -> {
				ServerLevel level = level(s, space);
				for (BlockPos pos : BlockPos.betweenClosed(X0 - WALL, floor - WALL, Z0 - WALL, X0 + SIZE + WALL - 1, floor + DEPTH - 1, Z0 + SIZE + WALL - 1)) {
					boolean inside = pos.getY() >= floor && pos.getX() >= X0 && pos.getX() < X0 + SIZE && pos.getZ() >= Z0 && pos.getZ() < Z0 + SIZE;
					level.setBlock(pos, inside ? Blocks.AIR.defaultBlockState()
						: Blocks.DEEPSLATE.defaultBlockState(), 2);
				}
			});
			context.waitTicks(40);
		}

		/** Colonne 4×12×4, deux bras de 16 blocs en haut (l'emprise couvre toute la fosse), un pont à mi-hauteur. */
		private static ShipBlockStorage ship() {
			ShipBlockStorage storage = new ShipBlockStorage();
			fill(storage, 0, 0, 0, 3, 11, 3);
			fill(storage, 4, 10, 0, 19, 11, 3);
			fill(storage, 0, 10, 4, 3, 11, 19);
			fill(storage, 4, 3, 0, 6, 3, 3);
			return storage;
		}

		private static void fill(ShipBlockStorage storage, int x0, int y0, int z0, int x1, int y1, int z1) {
			for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
				storage.setBlockState(pos.immutable(), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
			}
		}

		/** Vaisseau penché de {@code tilt} degrés (bras x vers le bas), à un bloc du fond et à trois des parois ; son identifiant. */
		private int spawn(boolean space, double tilt) {
			int floor = floor(space);
			return server.computeOnServer(s -> {
				ServerLevel level = level(s, space);
				ShipEntity ship = ShipEntity.create(level, ship(), new BlockPos(X0 + 3, floor + 1, Z0 + 3));
				if (!level.addFreshEntity(ship)) {
					throw new AssertionError("vaisseau non ajouté");
				}
				Quaterniond rotation = new Quaterniond().rotationZ(Math.toRadians(-tilt));
				ShipTransform turned = new ShipTransform(ship.getTransform().position(), rotation, ship.getTransform().centerOfMass());
				AABB extent = turned.toWorldAabb(0, 0, 0, 4, 12, 4).minmax(turned.toWorldAabb(4, 10, 0, 20, 12, 4))
					.minmax(turned.toWorldAabb(0, 10, 4, 4, 12, 20));
				Vector3d position = new Vector3d(turned.position()).add(X0 + 3 - extent.minX, floor + 1 - extent.minY, Z0 + 3 - extent.minZ);
				ship.setPose(position, rotation);
				return ship.getId();
			});
		}

		private ShipEntity ship(MinecraftServer s, boolean space) {
			ShipEntity ship = ShipManager.get(level(s, space)).byId(shipId);
			if (ship == null) {
				throw new AssertionError("vaisseau disparu");
			}
			return ship;
		}

		private static ServerPlayer player(MinecraftServer server) {
			return server.getPlayerList().getPlayers().getFirst();
		}

		/** En survie, en pleine santé, sans la chute de l'attente entre deux scènes. */
		private static void survive(ServerPlayer player) {
			player.setGameMode(GameType.SURVIVAL);
			player.setHealth(player.getMaxHealth());
			player.resetFallDistance();
		}

		private void scene(boolean space, double tilt, Travel travel) {
			String label = String.format(Locale.ROOT, "%s, %s, %.0f°, %s", where, space ? "espace" : "monde", tilt,
				travel == Travel.FOOT ? "à pied" : travel == Travel.JETPACK ? "jetpack" : "dérive");
			if (skipped(label)) {
				return;
			}
			int floor = floor(space);
			JetpackClientGameTest.toggleJetpack(context, server, false);
			shipId = spawn(space, tilt);
			context.waitTicks(20);
			// Départ : debout sur le pont à mi-hauteur (à pied), ou en l'air dans le creux du L.
			Vec3 localStart = travel == Travel.FOOT ? new Vec3(5.5, 4.0, 2.0) : new Vec3(9.0, 6.0, 9.0);
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				ShipEntity ship = ship(s, space);
				Vec3 at = AttachFrames.worldPosition(ship.getTransform(), localStart, player.getEyeHeight());
				at = new Vec3(at.x, Math.max(at.y, floor + 0.5), at.z);
				survive(player);
				if (travel == Travel.FOOT) {
					if (!ServerShipAttachments.serverAttach(player, ship, localStart, -45.0F, 0.0F)) {
						throw new AssertionError(label + " : montage, attache refusée");
					}
				} else {
					player.teleportTo(level(s, space), at.x, at.y, at.z, Set.of(), -45.0F, 0.0F, true);
				}
			});
			if (travel != Travel.FOOT) {
				context.waitTicks(4);
				JetpackClientGameTest.toggleJetpack(context, server, true);
			}
			context.waitTicks(6);
			int[] before = counters();
			Run run = new Run();
			boolean[] was = {attached()};
			// Vaisseau immobile : descente au fond, puis contre la paroi est et la paroi sud.
			Vec3 center = new Vec3(X0 + SIZE / 2.0, floor + 0.2, Z0 + SIZE / 2.0);
			Vec3 east = new Vec3(X0 + SIZE + 1.0, floor + 0.5, Z0 + SIZE / 2.0 + 4.0);
			Vec3 south = new Vec3(X0 + SIZE / 2.0, floor + 0.5, Z0 + SIZE + 1.0);
			drive(run, was, space, label, "descente", 60, tick -> center, tick -> keys(travel, tick, false));
			if (travel == Travel.DRIFT) {
				// Lancé vers le fond, jetpack coupé.
				JetpackClientGameTest.toggleJetpack(context, server, false);
			}
			drive(run, was, space, label, "paroi est", 50, tick -> east, tick -> keys(travel, tick, true));
			// Vaisseau en mouvement lent, puis en rotation lente en plus.
			server.runOnServer(s -> ship(s, space).setVelocity(new Vector3d(0.35, 0.0, 0.25)));
			drive(run, was, space, label, "mouvement", 60, tick -> tick < 30 ? south : east, tick -> keys(travel, tick, true));
			server.runOnServer(s -> {
				ship(s, space).setVelocity(new Vector3d(0.1, 0.1, 0.1));
				ship(s, space).setAngularVelocity(new Vector3d(0.03, 0.05, 0.02));
			});
			drive(run, was, space, label, "rotation", 100, tick -> tick < 30 ? east : tick < 60 ? center : south, tick -> keys(travel, tick, true));
			finish(run, label, before, Squeeze.MOVING);
			leave(space);
		}

		/** Capture, journal et règles communes d'une scène, où le vaisseau serre le joueur contre la roche de {@code squeeze}. */
		private void finish(Run run, String label, int[] before, Squeeze squeeze) {
			Shots.take(context, "traversee_" + label.replaceAll("[^a-zA-Z0-9]+", "_"));
			keep(new Keys(false, false, false, false));
			int[] after = counters();
			int refused = after[0] - before[0];
			int corrected = after[1] - before[1];
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT,
				"%s %s : corps %.4f, serveur %.4f, hors fosse %.3f, %d tick(s) à bord dont %d debout sur la roche, %d bascule(s), refus %d, corrections %d, "
					+ "détachements imposés %d, coque : %d tick(s) dedans, refus %d, poussées %d, étouffé %d tick(s), vie %.1f ; pire : %s", TAG, label,
				run.body, run.server, run.escaped, run.aboard, run.aboardOnRock, run.flips, refused, corrected, after[2] - before[2], run.inHull,
				after[3] - before[3], after[4] - before[4], after[5] - before[5], run.health, run.worst));
			if (squeeze != Squeeze.CRUSHED && after[3] > before[3]) {
				failures.add(label + " : joueur honnête refusé " + (after[3] - before[3]) + " fois par le garde des coques");
			}
			// Un seul tick d'écrasement ne blesse pas : celui où il monte à bord par le bas d'une rampe.
			if (squeeze.compareTo(Squeeze.MOVING) < 0 && (run.inHull > 0 || after[4] > before[4] || after[5] > before[5] + 1)) {
				failures.add(String.format(Locale.ROOT, "%s : %d tick(s) dans la coque, %d poussée(s), étouffé %d tick(s)", label, run.inHull,
					after[4] - before[4], after[5] - before[5]));
			}
			if (squeeze == Squeeze.NONE && after[2] > before[2]) {
				failures.add(label + " : " + (after[2] - before[2]) + " détachement(s) imposé(s)");
			}
			if (!(run.health > 0.0F)) {
				failures.add(label + " : joueur mort");
			}
			if (run.body > TOLERANCE || run.server > TOLERANCE || run.escaped > TOLERANCE) {
				failures.add(String.format(Locale.ROOT, "%s : corps dans la roche de %.3f, serveur de %.3f, œil hors de la fosse de %.3f ; %s", label, run.body,
					run.server, run.escaped, run.worst));
			}
			if (run.aboardOnRock > 2) {
				failures.add(label + " : " + run.aboardOnRock + " tick(s) à bord, debout sur la roche, loin des blocs du vaisseau");
			}
			if (run.flips > MAX_FLIPS) {
				failures.add(label + " : " + run.flips + " bascules attaché/détaché");
			}
			if (squeeze != Squeeze.CRUSHED && refused > 0 || corrected > 0) {
				failures.add(label + " : joueur honnête corrigé " + corrected + " fois, revendication refusée " + refused + " fois");
			}
		}

		private void leave(boolean space) {
			server.runCommand("gamemode creative @a");
			server.runOnServer(s -> {
				ship(s, space).discard();
				player(s).teleportTo(level(s, space), X0 + SIZE / 2.0, floor(space) + DEPTH + 12, Z0 + SIZE / 2.0, Set.of(), 0.0F, 0.0F, true);
			});
			context.waitTicks(10);
		}

		/**
		 * Plateforme 8 × 1 × 8 penchée de {@code tilt} degrés vers la paroi est, le joueur debout sur son bord : à 1 m/s, elle l'amène contre la
		 * roche, puis bute dessus. Sans une touche, il recule sur le pont et reste à bord, indemne : le serveur dédié l'y retient aussi, au lieu de
		 * le rendre au monde devant le vaisseau qui avance.
		 */
		private void pushed(double tilt) {
			String label = String.format(Locale.ROOT, "%s, monde, %.0f°, poussé", where, tilt);
			if (skipped(label)) {
				return;
			}
			int floor = floor(false);
			JetpackClientGameTest.toggleJetpack(context, server, false);
			shipId = server.computeOnServer(s -> {
				ServerLevel level = level(s, false);
				ShipBlockStorage storage = new ShipBlockStorage();
				fill(storage, 0, 0, 0, 7, 0, 7);
				ShipEntity ship = ShipEntity.create(level, storage, new BlockPos(X0 + SIZE - 11, floor + 8, Z0 + 14));
				if (!level.addFreshEntity(ship)) {
					throw new AssertionError("vaisseau non ajouté");
				}
				ship.setPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotationZ(Math.toRadians(-tilt)));
				return ship.getId();
			});
			context.waitTicks(20);
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				survive(player);
				if (!ServerShipAttachments.serverAttach(player, ship(s, false), new Vec3(7.95, 1.0, 4.0), -90.0F, 0.0F)) {
					throw new AssertionError(label + " : montage, attache refusée");
				}
			});
			context.waitTicks(10);
			int[] before = counters();
			Run run = new Run();
			boolean[] was = {attached()};
			Vec3 wall = new Vec3(X0 + SIZE + 1.0, floor + 9.0, Z0 + 18.0);
			server.runOnServer(s -> ship(s, false).setVelocity(new Vector3d(1.0, 0.0, 0.0)));
			drive(run, was, false, label, "poussée", 90, tick -> wall, tick -> new Keys(false, false, false, false));
			double moved = context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player) ? 7.95 - ShipAttachable.of(minecraft.player).feet.x : 0.0);
			int[] after = counters();
			finish(run, label, before, Squeeze.MOVING);
			if (run.flips > 0 || !(moved > 0.05) || after[2] > before[2] || after[5] > before[5] || run.health < 20.0F) {
				failures.add(String.format(Locale.ROOT, "%s : reculé de %.3f sur le pont, %d bascule(s), %d détachement(s) imposé(s), étouffé %d tick(s), vie %.1f ; "
					+ "attendu : retenu à bord, sans dégâts", label, moved, run.flips, after[2] - before[2], after[5] - before[5], run.health));
			}
			leave(false);
		}

		/**
		 * Rampe de dalles penchée de {@code tilt} degrés, son bas au ras de la roche : le joueur la descend, s'en éloigne debout dans le monde,
		 * revient, et remonte à bord si elle est assez douce pour y tenir.
		 */
		private void ramp(double tilt) {
			String label = String.format(Locale.ROOT, "%s, monde, %.0f°, rampe", where, tilt);
			if (skipped(label)) {
				return;
			}
			int floor = floor(false);
			JetpackClientGameTest.toggleJetpack(context, server, false);
			shipId = server.computeOnServer(s -> {
				ServerLevel level = level(s, false);
				ShipBlockStorage storage = new ShipBlockStorage();
				for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 13, 0, 5)) {
					storage.setBlockState(pos.immutable(), Blocks.SMOOTH_STONE_SLAB.defaultBlockState());
				}
				ShipEntity ship = ShipEntity.create(level, storage, new BlockPos(X0 + 8, floor + 12, Z0 + 15));
				if (!level.addFreshEntity(ship)) {
					throw new AssertionError("vaisseau non ajouté");
				}
				Quaterniond rotation = new Quaterniond().rotationZ(Math.toRadians(-tilt));
				ShipTransform turned = new ShipTransform(ship.getTransform().position(), rotation, ship.getTransform().centerOfMass());
				Vec3 offset = new Vec3(X0 + 22, floor + 0.02, Z0 + 15).subtract(turned.toWorld(new Vec3(14.0, 0.0, 0.0)));
				ship.setPose(new Vector3d(turned.position()).add(offset.x, offset.y, offset.z), rotation);
				return ship.getId();
			});
			context.waitTicks(20);
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				survive(player);
				if (!ServerShipAttachments.serverAttach(player, ship(s, false), new Vec3(6.0, 0.5, 3.0), -90.0F, 0.0F)) {
					throw new AssertionError(label + " : montage, attache refusée");
				}
			});
			context.waitTicks(10);
			int[] before = counters();
			Run run = new Run();
			boolean[] was = {attached()};
			Vec3 away = new Vec3(X0 + SIZE + 20.0, floor + 1.6, Z0 + 18.0);
			drive(run, was, false, label, "descente", 60, tick -> away, tick -> new Keys(true, false, false, false));
			Vec3 below = context.computeOnClient(minecraft -> minecraft.player.position());
			if (attached() || !(below.x > X0 + 23) || Math.abs(below.y - floor) > 0.01) {
				failures.add(label + " : au bas de la rampe, attendu debout sur la roche, libre ; pieds " + below + (attached() ? ", à bord" : ", libre"));
			}
			Vec3 back = new Vec3(X0 - 20.0, floor + 1.6, Z0 + 18.0);
			drive(run, was, false, label, "montée", 70, tick -> back, tick -> new Keys(true, false, false, false));
			Vec3 above = context.computeOnClient(minecraft -> minecraft.player.position());
			finish(run, label, before, tilt > 30.0 ? Squeeze.LEANING : Squeeze.NONE);
			if (run.health < 20.0F) {
				failures.add(label + " : blessé, vie " + run.health);
			}
			if (tilt < 30.0 && (!attached() || !(above.y > floor + 2.0))) {
				failures.add(label + " : en haut de la rampe, attendu à bord ; pieds " + above + (attached() ? ", à bord" : ", libre"));
			}
			leave(false);
		}

		/**
		 * Pont de dalles de 8 × 8 penché de {@code tilt} degrés vers la paroi est, à 0,2 bloc d'elle : le joueur, droit dans le monde, retombe
		 * dessus contre la paroi. Penché comme le pont autour de son œil, sa tête ou ses pieds seraient dans la roche : il monte à bord à une
		 * place libre des deux, ou en s'écartant.
		 */
		private void landing(double tilt) {
			String label = String.format(Locale.ROOT, "%s, monde, %.0f°, retombée", where, tilt);
			if (skipped(label)) {
				return;
			}
			int floor = floor(false);
			JetpackClientGameTest.toggleJetpack(context, server, false);
			Vec3 start = server.computeOnServer(s -> {
				ServerLevel level = level(s, false);
				ShipBlockStorage storage = new ShipBlockStorage();
				for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 0, 7)) {
					storage.setBlockState(pos.immutable(), Blocks.SMOOTH_STONE_SLAB.defaultBlockState());
				}
				ShipEntity ship = ShipEntity.create(level, storage, new BlockPos(X0 + SIZE - 11, floor + 8, Z0 + 14));
				if (!level.addFreshEntity(ship)) {
					throw new AssertionError("vaisseau non ajouté");
				}
				Quaterniond rotation = new Quaterniond().rotationZ(Math.toRadians(-tilt));
				ShipTransform turned = new ShipTransform(ship.getTransform().position(), rotation, ship.getTransform().centerOfMass());
				Vec3 rim = turned.toWorld(new Vec3(8.0, 0.5, 4.0));
				double extent = Math.max(rim.x, turned.toWorld(new Vec3(8.0, 0.0, 4.0)).x);
				ship.setPose(new Vector3d(turned.position()).add(X0 + SIZE - 0.2 - extent, 0.0, 0.0), rotation);
				shipId = ship.getId();
				return new Vec3(X0 + SIZE - 0.32, rim.y + 1.5, rim.z);
			});
			context.waitTicks(20);
			int[] before = counters();
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				survive(player);
				player.teleportTo(level(s, false), start.x, start.y, start.z, Set.of(), 90.0F, 0.0F, true);
			});
			context.waitTicks(3);
			Run run = new Run();
			boolean[] was = {attached()};
			Vec3 away = new Vec3(X0, start.y, start.z);
			drive(run, was, false, label, "contre la paroi", 40, tick -> away, tick -> new Keys(false, false, false, false));
			drive(run, was, false, label, "départ", 25, tick -> away, tick -> new Keys(true, false, false, false));
			boolean aboard = attached();
			finish(run, label, before, Squeeze.NONE);
			if (!aboard) {
				failures.add(label + " : écarté de la paroi, attendu à bord ; en " + context.computeOnClient(minecraft -> minecraft.player.position()));
			}
			leave(false);
		}

		/**
		 * Le serveur attache le joueur sur un pont qui s'éloigne d'un linteau de roche, au ras de celui-ci. Son client voit le vaisseau en
		 * retard, donc plus près : le corps y est dans la roche. Il en ressort avec le vaisseau, du bon côté, et reste à bord, libre de marcher.
		 */
		private void imposed() {
			String label = where + ", monde, attache imposée";
			if (skipped(label)) {
				return;
			}
			int floor = floor(false);
			int rock = X0 + 20;
			ShipBlockStorage storage = new ShipBlockStorage();
			fill(storage, 0, 0, 0, 15, 0, 4);
			place(storage, 0.0, new Vec3(0.0, 0.0, 0.0), new Vec3(X0 + 12, floor + 6.8, Z0 + 14));
			lintel(rock, floor, Blocks.DEEPSLATE);
			server.runOnServer(s -> ship(s, false).setVelocity(new Vector3d(-3.0, 0.0, 0.0)));
			context.waitTicks(12);
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				survive(player);
				Vec3 feet = ship(s, false).getTransform().toLocal(new Vec3(rock - 0.35, floor + 7.8, Z0 + 16.5));
				if (!ServerShipAttachments.serverAttach(player, ship(s, false), new Vec3(feet.x, 1.0, feet.z), 90.0F, 0.0F)) {
					throw new AssertionError(label + " : montage, attache refusée");
				}
			});
			Run arrival = new Run();
			boolean[] was = {true};
			Vec3 west = new Vec3(X0 - 200.0, floor + 9.4, Z0 + 16.5);
			drive(arrival, was, false, label, "arrivée", 16, tick -> west, tick -> new Keys(false, false, false, false));
			int[] before = counters();
			Run run = new Run();
			double from = context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player) ? ShipAttachable.of(minecraft.player).feet.x : 0.0);
			drive(run, was, false, label, "marche", 12, tick -> west, tick -> new Keys(true, false, false, false));
			double walked = context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player) ? from - ShipAttachable.of(minecraft.player).feet.x : 0.0);
			double x = context.computeOnClient(minecraft -> minecraft.player.getX());
			finish(run, label, before, Squeeze.NONE);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s : dans la roche de %.2f à l'arrivée, puis marché de %.2f", TAG, label, arrival.body, walked));
			if (!attached() || !(x < rock) || !(walked > 1.0)) {
				failures.add(String.format(Locale.ROOT, "%s : %s en x = %.2f (roche à %d), marché de %.2f ; attendu : à bord, devant la roche, plus d'un bloc", label,
					attached() ? "à bord" : "libre", x, rock, walked));
			}
			lintel(rock, floor, Blocks.AIR);
			leave(false);
		}

		/** Trois blocs d'épaisseur, au-dessus d'un pont dont le dessus est à 7,8 blocs du fond. */
		private void lintel(int x, int floor, Block block) {
			server.runOnServer(s -> {
				for (BlockPos pos : BlockPos.betweenClosed(x, floor + 8, Z0 + 12, x + 2, floor + 11, Z0 + 20)) {
					level(s, false).setBlock(pos, block.defaultBlockState(), 2);
				}
			});
		}

		private boolean skipped(String label) {
			return !ONLY.isEmpty() && Arrays.stream(ONLY.split(";")).noneMatch(part -> label.contains(part.trim()));
		}

		/** Vaisseau immobile penché de {@code tilt} degrés autour de z, son point local {@code anchor} au point monde {@code at}. */
		private void place(ShipBlockStorage storage, double tilt, Vec3 anchor, Vec3 at) {
			JetpackClientGameTest.toggleJetpack(context, server, false);
			shipId = server.computeOnServer(s -> {
				ServerLevel level = level(s, false);
				ShipEntity ship = ShipEntity.create(level, storage, BlockPos.containing(at));
				if (!level.addFreshEntity(ship)) {
					throw new AssertionError("vaisseau non ajouté");
				}
				Quaterniond rotation = new Quaterniond().rotationZ(Math.toRadians(tilt));
				ShipTransform turned = new ShipTransform(ship.getTransform().position(), rotation, ship.getTransform().centerOfMass());
				Vec3 offset = at.subtract(turned.toWorld(anchor));
				ship.setPose(new Vector3d(turned.position()).add(offset.x, offset.y, offset.z), rotation);
				return ship.getId();
			});
			context.waitTicks(20);
		}

		/** Debout en {@code at} (null : à bord, aux pieds locaux {@code feet}), en survie, en pleine santé. */
		private void start(String label, @Nullable Vec3 at, @Nullable Vec3 feet, float yaw) {
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				survive(player);
				if (at != null) {
					player.teleportTo(level(s, false), at.x, at.y, at.z, Set.of(), yaw, 0.0F, true);
				} else if (!ServerShipAttachments.serverAttach(player, ship(s, false), feet, yaw, 0.0F)) {
					throw new AssertionError(label + " : montage, attache refusée");
				}
			});
		}

		/**
		 * Debout sur la roche, dans le monde, le joueur marche de biais contre une paroi du vaisseau penchée de {@code tilt} degrés au-dessus de
		 * lui : il avance le long d'elle.
		 */
		private void overhang(double tilt) {
			String label = String.format(Locale.ROOT, "%s, monde, %.0f°, surplomb", where, tilt);
			if (skipped(label)) {
				return;
			}
			int floor = floor(false);
			ShipBlockStorage storage = new ShipBlockStorage();
			fill(storage, 0, 0, 0, 0, 5, 23);
			place(storage, tilt, new Vec3(0.0, 0.0, 0.0), new Vec3(X0 + 22, floor + 0.05, Z0 + 5));
			Vec3 foot = new Vec3(X0 + 16, floor, Z0 + 8);
			start(label, foot, null, -45.0F);
			context.waitTicks(10);
			if (context.computeOnClient(minecraft -> minecraft.player.position().distanceTo(foot)) > 0.5) {
				// Monté sur la coque, tombé d'en haut, au tick de la téléportation : son client l'a défaite.
				start(label, foot, null, -45.0F);
				context.waitTicks(10);
			}
			int[] before = counters();
			Run run = new Run();
			boolean[] was = {attached()};
			drive(run, was, false, label, "vers la coque", 40, tick -> new Vec3(X0 + 400.0, floor + 1.6, Z0 + 400.0), tick -> new Keys(true, false, false, false));
			Vec3 from = context.computeOnClient(minecraft -> minecraft.player.position());
			drive(run, was, false, label, "le long", 40, tick -> new Vec3(X0 + 400.0, floor + 1.6, Z0 + 400.0), tick -> new Keys(true, false, false, false));
			Vec3 to = context.computeOnClient(minecraft -> minecraft.player.position());
			finish(run, label, before, Squeeze.NONE);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s : le long de la coque, de %s à %s", TAG, label, from, to));
			if (!(to.z - from.z > 4.0) || Math.abs(to.x - from.x) > 0.1) {
				failures.add(String.format(Locale.ROOT, "%s : avancé de %.2f bloc(s) le long de la coque en 40 ticks (plus de 4 attendus), de %.2f en travers", label,
					to.z - from.z, to.x - from.x));
			}
			leave(false);
		}

		/**
		 * À bord, au ras du flanc d'un vaisseau d'un bloc d'épaisseur penché de {@code tilt} degrés, le joueur glisse jusqu'à la roche, où il
		 * quitte le vaisseau : ses pieds, redressés, iraient dans la coque. Il reste du même côté, jamais dedans, sans un tick d'étouffement.
		 */
		private void flank(double tilt) {
			String label = String.format(Locale.ROOT, "%s, monde, %.0f°, flanc", where, tilt);
			if (skipped(label)) {
				return;
			}
			int floor = floor(false);
			ShipBlockStorage storage = new ShipBlockStorage();
			fill(storage, 0, 0, 0, 0, 7, 5);
			// Haut penché vers l'est : le flanc ouest regarde un peu vers le ciel.
			place(storage, -tilt, new Vec3(0.0, 0.0, 0.0), new Vec3(X0 + 18, floor + 0.4 + Math.sin(Math.toRadians(tilt)), Z0 + 15));
			start(label, null, new Vec3(-0.31, 2.5, 3.0), 90.0F);
			context.waitTicks(1);
			int[] before = counters();
			Run run = new Run();
			boolean[] was = {attached()};
			Vec3 west = new Vec3(X0 - 200.0, floor + 1.6, Z0 + 18.0);
			drive(run, was, false, label, "le long du flanc", 50, tick -> west, tick -> new Keys(false, false, false, false));
			boolean left = !attached();
			int crushed = counters()[5] - before[5];
			boolean outside = context.computeOnClient(minecraft -> {
				ShipTransform pose = pose(minecraft.player, shipId);
				return pose.toLocal(minecraft.player.getBoundingBox().getCenter()).x < 0.0;
			});
			finish(run, label, before, Squeeze.NONE);
			if (!left || !outside || crushed > 0 || run.health < 20.0F) {
				failures.add(label + " : " + (left ? "rendu au monde" : "encore à bord") + (outside ? ", du même côté" : ", de l'autre côté de la coque")
					+ ", étouffé " + crushed + " tick(s), vie " + run.health + " ; attendu : au monde, du même côté, indemne");
			}
			leave(false);
		}

		/**
		 * Dans le creux d'un grand vaisseau en L, sans jetpack : 10 blocs de chute à bord jusqu'à la roche, où le joueur est rendu au monde.
		 * Les dégâts sont ceux de vanilla pour cette hauteur.
		 */
		private void fall() {
			String label = where + ", monde, chute";
			if (skipped(label)) {
				return;
			}
			int floor = floor(false);
			place(ship(), 0.0, new Vec3(0.0, 0.0, 0.0), new Vec3(X0 + 3, floor + 1, Z0 + 3));
			start(label, null, new Vec3(9.0, 9.2, 9.0), 0.0F);
			context.waitTicks(1);
			int[] before = counters();
			Run run = new Run();
			boolean[] was = {attached()};
			Vec3 ahead = new Vec3(X0 + 12.0, floor + 1.6, Z0 + 200.0);
			double top = context.computeOnClient(minecraft -> minecraft.player.getY());
			drive(run, was, false, label, "chute", 40, tick -> ahead, tick -> new Keys(false, false, false, false));
			double height = top - context.computeOnClient(minecraft -> minecraft.player.getY());
			finish(run, label, before, Squeeze.NONE);
			double expected = Math.floor(height - 3.0);
			if (!(height > 9.5) || Math.abs(20.0 - run.health - expected) > 1.0) {
				failures.add(String.format(Locale.ROOT, "%s : %.1f points de vie perdus après %.1f blocs de chute ; %.0f attendus", label, 20.0 - run.health,
					height, expected));
			}
			leave(false);
		}

		/**
		 * Sur un pont, adossé à une cloison du vaisseau, à 12 m/s vers une rangée de vitres du monde : en un tick, elle est entrée de plus de la
		 * moitié de lui. Il est rendu au monde devant elle, jamais derrière. {@code start} : décalage du départ, pour varier l'enfoncement.
		 */
		private void wedged(double start) {
			String label = String.format(Locale.ROOT, "%s, monde, %.1f, coincé", where, start);
			if (skipped(label)) {
				return;
			}
			int floor = floor(false);
			int glass = X0 + 20;
			ShipBlockStorage storage = new ShipBlockStorage();
			fill(storage, 0, 0, 0, 11, 0, 4);
			fill(storage, 3, 1, 0, 3, 3, 4);
			place(storage, 0.0, new Vec3(0.0, 0.0, 0.0), new Vec3(X0 + 8.0 + start, floor + 6.8, Z0 + 14));
			server.runOnServer(s -> {
				for (BlockPos pos : BlockPos.betweenClosed(glass, floor + 8, Z0 + 10, glass, floor + 13, Z0 + 22)) {
					level(s, false).setBlock(pos, Blocks.GLASS_PANE.defaultBlockState().setValue(IronBarsBlock.NORTH, true).setValue(IronBarsBlock.SOUTH, true), 2);
				}
			});
			start(label, null, new Vec3(4.31, 1.0, 2.5), -90.0F);
			context.waitTicks(10);
			int[] before = counters();
			Run run = new Run();
			boolean[] was = {attached()};
			Vec3 ahead = new Vec3(X0 + 200.0, floor + 9.4, Z0 + 16.5);
			server.runOnServer(s -> ship(s, false).setVelocity(new Vector3d(12.0, 0.0, 0.0)));
			// Vue du client, dont la physique décide en solo : la vitre encore là au début du tick.
			BlockPos pane = new BlockPos(glass, floor + 8, Z0 + 16);
			double furthest = Double.NEGATIVE_INFINITY;
			for (int tick = 0; tick < 24; tick++) {
				boolean whole = context.computeOnClient(minecraft -> minecraft.level.getBlockState(pane).is(Blocks.GLASS_PANE)
					&& minecraft.level.getBlockState(pane.above()).is(Blocks.GLASS_PANE));
				drive(run, was, false, label, "vers la vitre", 1, t -> ahead, t -> new Keys(false, false, false, false));
				if (whole) {
					furthest = Math.max(furthest, context.computeOnClient(minecraft -> minecraft.player.getX()) - glass);
				}
			}
			finish(run, label, before, Squeeze.CRUSHED);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s : au plus loin %.2f, vitre à 0,50", TAG, label, furthest));
			if (!(furthest > -1.5 && furthest < 0.5)) {
				failures.add(String.format(Locale.ROOT, "%s : au plus loin à %.2f, vitre à 0,50 ; attendu : arrivé devant elle, jamais derrière", label, furthest));
			}
			server.runOnServer(s -> {
				for (BlockPos pos : BlockPos.betweenClosed(glass, floor + 8, Z0 + 10, glass, floor + 13, Z0 + 22)) {
					level(s, false).setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
				}
			});
			leave(false);
		}

		/** Touches d'un tick : avance, court et saute de temps en temps à pied ; en jetpack, avance, ou descend par moments. */
		private static Keys keys(Travel travel, int tick, boolean below) {
			return switch (travel) {
				case FOOT -> new Keys(true, tick % 40 < 20, tick % 25 > 20, false);
				case JETPACK, DRIFT -> new Keys(true, false, false, !below || tick % 30 > 18);
			};
		}

		private boolean attached() {
			return context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player));
		}

		private int[] counters() {
			return server.computeOnServer(s -> {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player(s));
				return new int[] {session.rejectedClaims, session.corrections, session.forcedDetaches, session.hullRefusals, session.hullPushes,
					session.hullCrushTicks};
			});
		}

		private void drive(Run run, boolean[] was, boolean space, String label, String part, int ticks, Function<Integer, Vec3> target,
			Function<Integer, Keys> plan) {
			for (int tick = 0; tick < ticks; tick++) {
				Vec3 at = target.apply(tick);
				context.runOnClient(minecraft -> look(minecraft.player, at));
				keep(plan.apply(tick));
				context.waitTick();
				Seen seen = context.computeOnClient(minecraft -> see(minecraft.player, shipId, floor(space)));
				double onServer = server.computeOnServer(s -> {
					ServerPlayer player = player(s);
					return ShipAttachable.isAttached(player) ? 0.0 : WorldOverlap.depth(player.level(), null, player.getBoundingBox());
				});
				int crushed = counters()[5];
				if (run.crushed >= 0 && crushed > run.crushed) {
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s, %s tick %d : étouffé en %s", TAG, label, part, tick, seen.eye));
				}
				run.crushed = crushed;
				if (seen.depth > Math.max(run.body, TOLERANCE) || onServer > Math.max(run.server, TOLERANCE)) {
					run.worst = String.format(Locale.ROOT, "%s, tick %d, %s, œil %s", part, tick, seen.attached ? "à bord" : "libre", seen.eye);
				}
				if (seen.health < run.health && run.health <= 20.0F) {
					String cause = server.computeOnServer(s -> String.valueOf(player(s).getLastDamageSource()));
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s, %s tick %d : vie %.1f, %s", TAG, label, part, tick, seen.health, cause));
				}
				run.health = Math.min(run.health, seen.health);
				run.inHull += seen.inHull ? 1 : 0;
				run.body = Math.max(run.body, seen.depth);
				run.server = Math.max(run.server, onServer);
				run.escaped = Math.max(run.escaped, escaped(seen.eye, floor(space)));
				run.aboard += seen.attached ? 1 : 0;
				run.aboardOnRock += seen.attached && seen.onRock ? 1 : 0;
				if (seen.attached != was[0]) {
					run.flips++;
					was[0] = seen.attached;
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s, %s tick %d : %s en %s", TAG, label, part, tick, seen.attached ? "attaché" : "détaché",
						seen.eye));
				}
			}
		}

		private void keep(Keys wanted) {
			toggle(held.forward, wanted.forward, options -> options.keyUp);
			toggle(held.sprint, wanted.sprint, options -> options.keySprint);
			toggle(held.jump, wanted.jump, options -> options.keyJump);
			toggle(held.sneak, wanted.sneak, options -> options.keyShift);
			held = wanted;
		}

		private void toggle(boolean before, boolean wanted, Function<Options, KeyMapping> key) {
			if (wanted && !before) {
				context.getInput().holdKey(key);
			} else if (!wanted && before) {
				context.getInput().releaseKey(key);
			}
		}
	}

	private static final class Run {
		double body;
		double server;
		double escaped;
		int aboard;
		int aboardOnRock;
		int flips;
		/** Ticks où le corps du joueur, à bord ou libre, recoupait un bloc du vaisseau. */
		int inHull;
		/** Compteur des ticks d'écrasement au tick d'avant. */
		int crushed = -1;
		/** La plus basse : il se soigne ensuite. */
		float health = Float.MAX_VALUE;
		String worst = "-";
	}

	private record Seen(boolean attached, double depth, boolean onRock, Vec3 eye, boolean inHull, float health) {
	}

	/** Regard vers un point du monde : regard local à bord, vanilla sinon (roulis gardé en orientation libre). */
	private static void look(LocalPlayer player, Vec3 at) {
		Vec3 direction = at.subtract(player.getEyePosition()).normalize();
		ShipAttachment attachment = ShipAttachable.of(player);
		ShipTransform pose = attachment == null ? null : pose(player, attachment.shipId);
		if (pose != null) {
			Vec3 local = pose.toLocalDir(direction);
			attachment.yaw = AttachFrames.yawOf(local);
			attachment.pitch = AttachFrames.pitchOf(local);
		} else {
			player.setYRot(AttachFrames.yawOf(direction));
			player.setXRot(AttachFrames.pitchOf(direction));
		}
	}

	private static @Nullable ShipTransform pose(LocalPlayer player, int shipId) {
		ShipEntity ship = ShipManager.get(player.level()).byId(shipId);
		return ship != null && ship.getClientExtension() instanceof ClientShipState state ? state.currentTransform() : null;
	}

	private static Seen see(LocalPlayer player, int shipId, int floor) {
		ShipAttachment attachment = ShipAttachable.of(player);
		ShipTransform pose = pose(player, shipId);
		ShipEntity ship = ShipManager.get(player.level()).byId(shipId);
		if (attachment == null || pose == null) {
			boolean inHull = pose != null && HullPath.overlaps(ship.getStorage(), pose, player.getBoundingBox(), TOLERANCE);
			return new Seen(false, WorldOverlap.depth(player.level(), null, player.getBoundingBox()), false, player.getEyePosition(), inHull, player.getHealth());
		}
		AABB body = AttachFrames.localBox(player, attachment.feet);
		boolean onRock = attachment.onGround && pose.toWorldAabb(body).minY < floor + 0.1;
		boolean inHull = !ShipLocalCollider.isFree(ship.getStorage(), body.deflate(TOLERANCE));
		return new Seen(true, WorldOverlap.depth(player.level(), pose, body), onRock, player.getEyePosition(), inHull, player.getHealth());
	}

	/** Distance (blocs) de l'œil hors de l'intérieur de la fosse, parois et fond ; 0 dedans ou au-dessus. */
	private static double escaped(Vec3 eye, int floor) {
		return Math.max(0.0, Math.max(floor - eye.y, Math.max(Math.max(X0 - eye.x, eye.x - X0 - SIZE), Math.max(Z0 - eye.z, eye.z - Z0 - SIZE))));
	}
}
