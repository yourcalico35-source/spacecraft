package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.Cockpits;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Place de sortie d'un poste, vrai client solo en survie, vraie touche Maj (rapport du joueur : « des fois quand tu descends de ton
 * cockpit ou de ton siège de pilotage, tu te retrouves coincé dans les blocs de ton vaisseau et tu suffoques »).
 * <ul>
 *   <li>Navette collée à la coque d'un grand vaisseau, siège face à cette coque : la case devant le siège est libre dans la navette,
 *       pleine dans l'autre vaisseau. Le pilote qui descend ne doit jamais se retrouver dans cette coque : ni écrasé (garde des
 *       coques : {@code inWall}), ni blessé, sa boîte libre de tout bloc.</li>
 *   <li>Poste de pilotage encastré dans une grille du monde (non assemblée), sans aucune place autour : le joueur reste assis (repli
 *       sûr) au lieu de finir dans les cases pleines du poste ; une place dégagée à côté, il descend et y tient debout.</li>
 * </ul>
 * Les verdicts des deux scènes sont journalisés ({@code [SeatExitPlaceClient]}) puis jugés ensemble.
 */
public class SeatExitPlaceClientGameTest implements FabricClientGameTest {
	private static final int Y = -40;
	private static final String TAG = "[SeatExitPlaceClient]";

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		List<String> failures = new ArrayList<>();
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			ShipSettings.gravityEnabled = false;
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			shuttleAgainstAHull(context, server, failures);
			embeddedWorldCockpit(context, server, failures);
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
		if (!failures.isEmpty()) {
			throw new AssertionError(TAG + " " + String.join(" | ", failures));
		}
	}

	private static BlockState armor() {
		return ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
	}

	private static ShipEntity spawn(MinecraftServer server, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = ShipEntity.create(server.overworld(), storage, origin);
		if (!server.overworld().addFreshEntity(ship)) {
			throw new AssertionError("vaisseau non ajouté en " + origin);
		}
		return ship;
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** État du joueur vu du serveur à la fin d'une scène. */
	private record Outcome(boolean seated, boolean attached, float health, boolean worldFree, boolean shipsFree, int crushTicks, int pinned, String text) {
	}

	private static Outcome outcome(TestServerContext server) {
		return server.computeOnServer(s -> {
			ServerPlayer player = player(s);
			ShipAttachment attachment = ShipAttachable.of(player);
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			AABB box = player.getBoundingBox().deflate(1.0e-4);
			boolean worldFree = s.overworld().noBlockCollision(null, box);
			boolean shipsFree = true;
			for (ShipEntity ship : ShipManager.get(s.overworld()).ships()) {
				// Un joueur attaché vit dans le repère de son vaisseau : sa boîte du monde n'y est pas jugée.
				if (attachment == null || attachment.shipId != ship.getId()) {
					shipsFree &= ShipLocalCollider.isFree(ship.getStorage(), ship.getTransform().toLocalAabb(box));
				}
			}
			String text = String.format(Locale.ROOT,
				"assis %s, attaché %s, monde %s, vie %.1f, boîte libre : monde %s, autres coques %s ; écrasé %d, coincé %d, téléportations %d, "
					+ "détachements imposés %d (%s)",
				player.getVehicle() != null, attachment != null ? "au vaisseau " + attachment.shipId + " pieds " + attachment.feet : "non",
				player.position(), player.getHealth(), worldFree, shipsFree, session.hullCrushTicks, session.hullPinned, session.teleports,
				session.forcedDetaches, session.lastForcedReason);
			return new Outcome(player.getVehicle() != null, attachment != null, player.getHealth(), worldFree, shipsFree, session.hullCrushTicks,
				session.hullPinned, text);
		});
	}

	private static void pressShift(ClientGameTestContext context) {
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(3);
		context.getInput().releaseKey(options -> options.keyShift);
	}

	/**
	 * Navette (pont 3 × 3, siège de pilotage au bord avant, tourné vers le nord) collée par l'avant à la coque pleine d'un grand
	 * vaisseau (5 × 9 × 4) : la case devant le siège et celle d'après sont dans cette coque, sans plancher de la navette dessous.
	 */
	private static void shuttleAgainstAHull(ClientGameTestContext context, TestServerContext server, List<String> failures) {
		String label = "navette contre une coque";
		BlockPos seat = new BlockPos(1, 1, 0);
		int shuttleId = server.computeOnServer(s -> {
			ShipBlockStorage shuttle = new ShipBlockStorage();
			for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 2, 0, 2)) {
				shuttle.setBlockState(pos.immutable(), armor());
			}
			shuttle.setBlockState(seat, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
			ShipBlockStorage hull = new ShipBlockStorage();
			for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 4, 8, 3)) {
				hull.setBlockState(pos.immutable(), armor());
			}
			ShipEntity ship = spawn(s, shuttle, new BlockPos(0, Y, 0));
			// Repère de la navette : x de −1 à 3, y de −5 à 3, z de −4 à −1.
			spawn(s, hull, new BlockPos(-1, Y - 5, -4));
			ServerPlayer player = player(s);
			player.setGameMode(GameType.CREATIVE);
			player.teleportTo(1.5, Y + 6.0, 1.5);
			return ship.getId();
		});
		context.waitTicks(40);
		int[] before = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(shuttleId);
			ServerPlayer player = player(s);
			player.setGameMode(GameType.SURVIVAL);
			player.setHealth(player.getMaxHealth());
			InteractionResult result = ship.trySeat(player, seat);
			if (result != InteractionResult.SUCCESS || player.getVehicle() != ship) {
				throw new AssertionError(label + " : pas assis (" + result + ")");
			}
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			return new int[] {session.hullCrushTicks, session.hullPinned};
		});
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.getVehicle() instanceof ShipEntity, 100);
		context.waitTicks(20);
		pressShift(context);
		float lowest = Float.MAX_VALUE;
		boolean everInHull = false;
		Outcome last = null;
		for (int tick = 0; tick < 100; tick += 5) {
			last = outcome(server);
			lowest = Math.min(lowest, last.health());
			everInHull |= !last.shipsFree();
			if (tick == 0 || tick == 5 || tick == 20 || tick == 50) {
				SpaceCraft.LOGGER.info("{} {} — Maj +{} : {}", TAG, label, 3 + tick, last.text());
			}
			context.waitTicks(5);
		}
		last = outcome(server);
		lowest = Math.min(lowest, last.health());
		everInHull |= !last.shipsFree();
		int crushed = last.crushTicks() - before[0];
		int pinned = last.pinned() - before[1];
		String verdict = String.format(Locale.ROOT, "%s : vie la plus basse %.1f, %d ticks d'écrasement, %d fois coincé, %s ; à la fin : %s", label,
			lowest, crushed, pinned, everInHull ? "vu dans la coque de l'autre vaisseau" : "jamais dans la coque de l'autre vaisseau", last.text());
		SpaceCraft.LOGGER.info("{} {}", TAG, verdict);
		if (last.seated() || lowest < 20.0F || crushed > 0 || pinned > 0 || everInHull || !last.worldFree()) {
			failures.add(verdict);
		}
		server.runOnServer(s -> {
			player(s).setGameMode(GameType.CREATIVE);
			for (ShipEntity ship : List.copyOf(ShipManager.get(s.overworld()).ships())) {
				ship.discard();
			}
		});
		context.waitTicks(70);
	}

	/**
	 * Poste de pilotage encastré dans une grille du monde : blindage dessus, dessous, sur les côtés et derrière ; devant le nez, le
	 * vide (aucun sol). Aucune place de sortie : le joueur reste assis. Puis les deux cases à droite du siège sont dégagées : il
	 * descend et y tient debout.
	 */
	private static void embeddedWorldCockpit(ClientGameTestContext context, TestServerContext server, List<String> failures) {
		String label = "poste encastré du monde";
		BlockPos seat = new BlockPos(41, Y + 1, 3);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			Cockpits.place(level, seat, Direction.NORTH);
			Set<BlockPos> cells = new HashSet<>(Cockpits.cells(seat, Direction.NORTH));
			for (BlockPos pos : BlockPos.betweenClosed(seat.offset(-1, -1, -1), seat.offset(1, 2, 2))) {
				if (!cells.contains(pos)) {
					level.setBlockAndUpdate(pos.immutable(), armor());
				}
			}
			ServerPlayer player = player(s);
			player.setGameMode(GameType.CREATIVE);
			player.teleportTo(seat.getX() + 0.5, seat.getY() + 6.0, seat.getZ() + 0.5);
		});
		context.waitTicks(40);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			ServerPlayer player = player(s);
			player.setGameMode(GameType.SURVIVAL);
			player.setHealth(player.getMaxHealth());
			BlockState state = level.getBlockState(seat);
			InteractionResult result = ((SEBlock) state.getBlock()).useInGrid(StaticGridManager.get(level).contextAt(seat), state, seat, player,
				new BlockHitResult(Vec3.atCenterOf(seat), Direction.UP, seat, false));
			if (!(player.getVehicle() instanceof WorldSeatEntity)) {
				throw new AssertionError(label + " : pas assis (" + result + ")");
			}
		});
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.getVehicle() instanceof WorldSeatEntity, 100);
		context.waitTicks(20);
		pressShift(context);
		context.waitTicks(40);
		Outcome enclosed = outcome(server);
		String first = label + ", aucune place : " + enclosed.text();
		SpaceCraft.LOGGER.info("{} {}", TAG, first);
		if (!enclosed.seated() || enclosed.health() < 20.0F) {
			failures.add(first + " (attendu : resté assis, indemne)");
		}
		// Une place dégagée à droite du siège (l'est, pour un poste tourné vers le nord) : la descente y mène.
		server.runOnServer(s -> {
			s.overworld().setBlockAndUpdate(seat.east(), Blocks.AIR.defaultBlockState());
			s.overworld().setBlockAndUpdate(seat.east().above(), Blocks.AIR.defaultBlockState());
		});
		context.waitTicks(10);
		pressShift(context);
		context.waitTicks(40);
		Outcome opened = outcome(server);
		String second = label + ", place dégagée à droite : " + opened.text();
		SpaceCraft.LOGGER.info("{} {}", TAG, second);
		if (opened.seated() || !opened.worldFree() || opened.health() < 20.0F) {
			failures.add(second + " (attendu : descendu, boîte libre, indemne)");
		}
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			player(s).setGameMode(GameType.CREATIVE);
			for (BlockPos pos : BlockPos.betweenClosed(seat.offset(-1, -1, -1), seat.offset(1, 2, 2))) {
				level.setBlockAndUpdate(pos.immutable(), Blocks.AIR.defaultBlockState());
			}
		});
		context.waitTicks(20);
	}
}
