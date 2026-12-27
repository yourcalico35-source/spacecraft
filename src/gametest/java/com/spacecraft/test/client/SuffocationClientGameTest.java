package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Suffocation dans son vaisseau (docs/SUFFOCATION_DESIGN.md), vrai client, partie solo puis serveur dédié : le joueur, debout dans une
 * pièce fermée, est téléporté à la place qu'il y avait enregistrée ({@code /home} : position fixe du monde) après que le vaisseau a un peu
 * bougé, ou s'est penché ; détaché à bord d'un vaisseau penché. Il se retrouve à bord, indemne, et y marche sans en être détaché. Puis : retenu
 * à bord par un mur que son vaisseau dépasse, et téléporté ailleurs au moment où il monte à bord.
 */
public class SuffocationClientGameTest implements FabricClientGameTest {
	private static final int Y = -40;
	private static final String TAG = "[SuffocationClient]";
	private static final Vec3 MIDDLE = new Vec3(3.5, 1.0, 3.5);
	/** D'où il revient : du toit du vaisseau, auquel il était attaché, ou de loin. */
	private static final Vec3 ROOF = new Vec3(3.5, Y + 12.0, 3.5);
	private static final Vec3 FAR = new Vec3(40.5, Y + 12.0, 40.5);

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
				scenes(context, world.getServer(), "solo", failures);
			}
			try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
				ShipSettings.gravityEnabled = false;
				try (TestDedicatedServerConnection connection = server.connect()) {
					connection.waitForChunksRender();
					scenes(context, server, "dédié", failures);
				}
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
		if (!failures.isEmpty()) {
			throw new AssertionError(TAG + " " + String.join(" | ", failures));
		}
	}

	private static void scenes(ClientGameTestContext context, TestServerContext server, String where, List<String> failures) {
		scene(context, server, where + ", vaisseau remonté de 5 cm", new Vec3(0.0, 0.05, 0.0), 0.0, ROOF, failures);
		scene(context, server, where + ", vaisseau descendu de 30 cm", new Vec3(0.0, -0.3, 0.0), 0.0, ROOF, failures);
		scene(context, server, where + ", vaisseau penché de 20 degrés, depuis son toit", Vec3.ZERO, 20.0, ROOF, failures);
		scene(context, server, where + ", vaisseau penché de 20 degrés, de loin", Vec3.ZERO, 20.0, FAR, failures);
		scene(context, server, where + ", détaché dans un vaisseau penché de 20 degrés", Vec3.ZERO, 20.0, null, failures);
		heldByAWall(context, server, where + ", retenu par un mur", failures);
		teleportedWhileBoarding(context, server, where, failures);
	}

	/**
	 * Debout sur le pont de son vaisseau qui passe sous un mur du monde : le mur le retient, le pont continue sous lui. Il reste à bord,
	 * recule sur le pont, et n'est ni détaché, ni blessé, ni emmené au travers.
	 */
	private static void heldByAWall(ClientGameTestContext context, TestServerContext server, String label, List<String> failures) {
		server.runOnServer(s -> {
			player(s).setGameMode(GameType.CREATIVE);
			player(s).teleportTo(3.5, Y + 12.0, 3.5);
			for (BlockPos pos : BlockPos.betweenClosed(9, Y + 1, -2, 9, Y + 6, 8)) {
				s.overworld().setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
			}
		});
		UUID id = server.computeOnServer(s -> {
			ShipBlockStorage storage = new ShipBlockStorage();
			for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 0, 6)) {
				storage.setBlockState(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
			ShipEntity ship = ShipEntity.create(s.overworld(), storage, new BlockPos(0, Y, 0));
			if (!s.overworld().addFreshEntity(ship)) {
				throw new AssertionError("vaisseau non ajouté");
			}
			return ship.getUUID();
		});
		context.waitTicks(40);
		server.runOnServer(s -> {
			ServerPlayer player = player(s);
			player.setGameMode(GameType.SURVIVAL);
			player.setHealth(player.getMaxHealth());
			if (!ServerShipAttachments.serverAttach(player, ship(s, id), new Vec3(6.5, 1.0, 3.5), 0.0F, 0.0F)) {
				throw new AssertionError(label + " : montage, attache refusée");
			}
		});
		context.waitTicks(20);
		int before = server.computeOnServer(s -> {
			ship(s, id).setVelocity(new Vector3d(2.0, 0.0, 0.0));
			return ServerShipAttachments.session(player(s)).forcedDetaches;
		});
		// 2 m/s pendant 70 ticks : 7 blocs, dont 1,8 avant le mur ; le bord arrière du pont n'arrive pas jusqu'à lui.
		context.waitTicks(70);
		double seen = context.computeOnClient(minecraft -> minecraft.player.getX());
		String failure = server.computeOnServer(s -> {
			ServerPlayer player = player(s);
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			int detaches = session.forcedDetaches - before;
			String text = String.format(Locale.ROOT, "%s : vie %.1f, détachements imposés %d (dernier : %s), en %s, client en x %.3f, vaisseau avancé de %.2f",
				label, player.getHealth(), detaches, session.lastForcedReason, player.position(), seen, ship(s, id).getTransform().toWorld(Vec3.ZERO).x);
			SpaceCraft.LOGGER.info("{} {}", TAG, text);
			// En solo, le serveur ne balaie pas : il suit le client, avec son retard sur le vaisseau.
			boolean ok = player.getHealth() >= 20.0F && seen < 8.701 && player.getX() < (s.isDedicatedServer() ? 8.701 : 9.2) && detaches == 0
				&& ShipAttachable.isAttached(player);
			player.setGameMode(GameType.CREATIVE);
			player.teleportTo(3.5, Y + 12.0, 3.5);
			ship(s, id).discard();
			for (BlockPos pos : BlockPos.betweenClosed(9, Y + 1, -2, 9, Y + 6, 8)) {
				s.overworld().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
			}
			return ok ? null : text;
		});
		if (failure != null) {
			failures.add(failure);
		}
		context.waitTicks(20);
	}

	/**
	 * Téléporté sur le pont d'un vaisseau, où il s'attache, puis ailleurs {@code k} ticks plus tard : l'une de ces téléportations part alors
	 * que sa revendication est en route. Il finit toujours à la dernière place demandée, loin ou à côté du pont.
	 */
	private static void teleportedWhileBoarding(ClientGameTestContext context, TestServerContext server, String where, List<String> failures) {
		Vec3 deck = new Vec3(7.5, Y + 1.0, 3.5);
		Vec3 far = new Vec3(30.5, Y + 1.0, 3.5);
		Vec3 near = new Vec3(8.5, Y + 1.0, 3.5);
		UUID id = server.computeOnServer(s -> {
			for (Vec3 pad : new Vec3[] {far, near}) {
				s.overworld().setBlockAndUpdate(BlockPos.containing(pad).below(), Blocks.STONE.defaultBlockState());
			}
			ShipBlockStorage storage = new ShipBlockStorage();
			for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 0, 6)) {
				storage.setBlockState(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
			ShipEntity ship = ShipEntity.create(s.overworld(), storage, new BlockPos(0, Y, 0));
			if (!s.overworld().addFreshEntity(ship)) {
				throw new AssertionError("vaisseau non ajouté");
			}
			ship.setAnchored(true);
			player(s).setGameMode(GameType.SURVIVAL);
			player(s).teleportTo(far.x, far.y, far.z);
			return ship.getUUID();
		});
		context.waitTicks(40);
		int boarded = 0;
		for (Vec3 to : new Vec3[] {far, near}) {
			for (int k = 0; k <= 6; k++) {
				server.runOnServer(s -> player(s).teleportTo(deck.x, deck.y, deck.z));
				context.waitTicks(k);
				boarded += server.computeOnServer(s -> {
					boolean attached = ShipAttachable.isAttached(player(s));
					player(s).teleportTo(to.x, to.y, to.z);
					return attached ? 1 : 0;
				});
				context.waitTicks(20);
				Vec3 client = context.computeOnClient(minecraft -> minecraft.player.position());
				String text = server.computeOnServer(s -> {
					ServerPlayer player = player(s);
					boolean ok = player.position().distanceTo(to) < 0.3 && client.distanceTo(to) < 0.3 && !ShipAttachable.isAttached(player);
					Vec3 at = player.position();
					player.teleportTo(far.x, far.y, far.z);
					return ok ? null : at.toString();
				});
				if (text != null) {
					failures.add(String.format(Locale.ROOT, "%s : téléporté vers %s, %d tick(s) après l'avoir été sur le pont : serveur en %s, client en %s", where,
						to, k, text, client));
				}
				context.waitTicks(20);
			}
		}
		SpaceCraft.LOGGER.info("{} {}, téléporté en montant à bord : attaché avant la seconde téléportation {} fois sur 14", TAG, where, boarded);
		if (boarded == 0 || boarded == 14) {
			failures.add(where + " : montage, attaché avant la seconde téléportation " + boarded + " fois sur 14");
		}
		server.runOnServer(s -> {
			ship(s, id).discard();
			for (Vec3 pad : new Vec3[] {far, near}) {
				s.overworld().setBlockAndUpdate(BlockPos.containing(pad).below(), Blocks.AIR.defaultBlockState());
			}
			player(s).setGameMode(GameType.CREATIVE);
			player(s).teleportTo(3.5, Y + 12.0, 3.5);
		});
		context.waitTicks(20);
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static ShipEntity ship(MinecraftServer server, UUID id) {
		return (ShipEntity) server.overworld().getEntity(id);
	}

	/** Pièce fermée de 7 × 4 × 7, plafond à 20 cm de la tête. */
	private static UUID spawnRoom(MinecraftServer server) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 6, 3, 6)) {
			storage.setBlockState(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		for (BlockPos pos : BlockPos.betweenClosed(1, 1, 1, 5, 2, 5)) {
			storage.setBlockState(pos.immutable(), Blocks.AIR.defaultBlockState());
		}
		ShipEntity ship = ShipEntity.create(server.overworld(), storage, new BlockPos(0, Y, 0));
		if (!server.overworld().addFreshEntity(ship)) {
			throw new AssertionError("vaisseau non ajouté");
		}
		return ship.getUUID();
	}

	private static void scene(ClientGameTestContext context, TestServerContext server, String label, Vec3 shift, double tilt, @Nullable Vec3 away,
		List<String> failures) {
		// Null : il reste à bord, et le serveur le détache.
		boolean detached = away == null;
		server.runOnServer(s -> {
			player(s).setGameMode(GameType.CREATIVE);
			player(s).teleportTo(3.5, Y + 12.0, 3.5);
		});
		UUID id = server.computeOnServer(SuffocationClientGameTest::spawnRoom);
		context.waitTicks(40);
		server.runOnServer(s -> {
			ServerPlayer player = player(s);
			player.setGameMode(GameType.SURVIVAL);
			player.setHealth(player.getMaxHealth());
			if (!ServerShipAttachments.serverAttach(player, ship(s, id), MIDDLE, 0.0F, 0.0F)) {
				throw new AssertionError(label + " : montage, attache refusée");
			}
		});
		context.waitTicks(20);
		// Enregistre sa place, sort, le vaisseau change.
		Vec3 home = server.computeOnServer(s -> player(s).position());
		if (!detached) {
			server.runOnServer(s -> {
				player(s).setGameMode(GameType.CREATIVE);
				player(s).teleportTo(away.x, away.y, away.z);
			});
			context.waitTicks(10);
		}
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, id);
			Vec3 pivot = ship.getTransform().toWorld(new Vec3(3.5, 2.0, 3.5));
			Quaterniond rotation = new Quaterniond().rotationZ(Math.toRadians(tilt)).mul(ship.getTransform().rotation());
			Vector3d arm = rotation.transform(new Vector3d(3.5, 2.0, 3.5).sub(ship.getTransform().centerOfMass()));
			ship.setPose(new Vector3d(pivot.x + shift.x, pivot.y + shift.y, pivot.z + shift.z).sub(arm), rotation);
		});
		context.waitTicks(20);
		int[] before = server.computeOnServer(s -> {
			ServerPlayer player = player(s);
			player.setGameMode(GameType.SURVIVAL);
			player.setHealth(player.getMaxHealth());
			if (detached) {
				ServerShipAttachments.forceDetach(player, ServerShipAttachments.Reason.TOO_MANY_CORRECTIONS, true);
			} else {
				player.teleportTo(home.x, home.y, home.z);
			}
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			return new int[] {session.hullCrushTicks, session.forcedDetaches};
		});
		float lowest = Float.MAX_VALUE;
		for (int tick = 0; tick < 60; tick += 2) {
			context.waitTicks(2);
			lowest = Math.min(lowest, server.computeOnServer(s -> player(s).getHealth()));
		}
		Vec3 start = context.computeOnClient(minecraft -> {
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			return attachment != null ? attachment.feet : null;
		});
		context.getInput().holdKeyFor(options -> options.keyUp, 6);
		context.waitTicks(20);
		Vec3 end = context.computeOnClient(minecraft -> {
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			return attachment != null ? attachment.feet : null;
		});
		float last = lowest;
		Function<MinecraftServer, String> judge = s -> {
			ServerPlayer player = player(s);
			ShipEntity ship = ship(s, id);
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			ShipAttachment attachment = ShipAttachable.of(player);
			Vec3 eye = ship.getTransform().toLocal(player.getEyePosition());
			boolean inside = eye.x > 1.0 && eye.x < 6.0 && eye.y > 1.0 && eye.y < 3.0 && eye.z > 1.0 && eye.z < 6.0;
			float health = Math.min(last, player.getHealth());
			String text = String.format(Locale.ROOT,
				"%s : vie la plus basse %.1f, écrasé %d ticks, détachements imposés %d, serveur %s, dans la pièce %s, client %s puis %s", label, health,
				session.hullCrushTicks - before[0], session.forcedDetaches - before[1], attachment != null ? attachment.feet : "non attaché", inside, start,
				end);
			SpaceCraft.LOGGER.info("{} {}", TAG, text);
			boolean ok = health >= 20.0F && session.hullCrushTicks == before[0] && session.forcedDetaches == before[1] && attachment != null
				&& attachment.shipId == ship.getId() && inside && start != null && end != null && end.distanceTo(start) > 0.3
				&& end.distanceTo(attachment.feet) < 0.1;
			player.setGameMode(GameType.CREATIVE);
			player.teleportTo(3.5, Y + 12.0, 3.5);
			ship.discard();
			return ok ? null : text;
		};
		String failure = server.computeOnServer(judge::apply);
		if (failure != null) {
			failures.add(failure);
		}
		context.waitTicks(20);
	}
}
