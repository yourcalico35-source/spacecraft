package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.ShipBlocksAround;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Gestes d'un joueur qui n'est pas à bord (audit de sécurité de la 0.3.0) : la pose du vaisseau qu'il prétend voir est bornée comme ses
 * déplacements (fiche 10), et on ne s'assoit pas à travers la coque (fiche 11). Chaque refus a son témoin honnête : forte latence, vaisseau
 * lancé, siège vu par une porte ou au-dessus d'une cloison basse.
 */
public class ShipReachGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String CANNOT_SIT = "message.spacecraft.seat.cannot_sit";
	private static final BlockPos WOOL = new BlockPos(2, 1, 2);
	private static final BlockPos SEAT = new BlockPos(3, 1, 1);

	/** Pont 5 × 5 à bloc de laine et siège passager tourné vers le sud. */
	private static ShipBlockStorage deck() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		storage.setBlockState(WOOL, Blocks.WOOL.pick(DyeColor.WHITE).defaultBlockState());
		storage.setBlockState(SEAT, ModBlocks.PASSENGER_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH));
		return storage;
	}

	private static Probe outsider(GameTestHelper helper) {
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.uniqueName("dehors"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		return player;
	}

	private static ShipInteractPayload gesture(ShipEntity ship, double poseTick, BlockPos local, Direction face, ShipInteractPayload.Action action) {
		Vec3 hit = Vec3.atCenterOf(local).add(face.getUnitVec3().scale(0.5));
		return new ShipInteractPayload(ship.getId(), poseTick, local, face, hit, InteractionHand.MAIN_HAND, action);
	}

	/** Pieds du joueur au point local {@code feet} du vaisseau posé en {@code pose}, sans l'attacher. */
	private static void stand(ServerPlayer player, ShipTransform pose, Vec3 feet) {
		Vec3 world = pose.toWorld(feet);
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
	}

	/** Latence mesurée de la connexion (ms), comme après des réponses lentes du client. */
	static void latency(GameTestHelper helper, ServerPlayer player, int millis) {
		try {
			var field = ServerCommonPacketListenerImpl.class.getDeclaredField("latency");
			field.setAccessible(true);
			field.setInt(player.connection, millis);
		} catch (ReflectiveOperationException e) {
			throw helper.assertionException("latence de la connexion : " + e);
		}
	}

	private static boolean canWeld(ServerPlayer player, ShipEntity ship, double poseTick) {
		ToolTargets.set(player, new ToolTarget.Ship(ship.getId(), poseTick, WOOL, Direction.SOUTH, Vec3.atCenterOf(WOOL).add(0.0, 0.0, 0.5)));
		return ToolTargets.resolve(player) != null;
	}

	// --- Pose vue ------------------------------------------------------------------------------------------------------

	/**
	 * Vaisseau parti à 20 m/s il y a 40 ticks : annoncer la pose du départ ne le remet pas à portée (casser, s'asseoir, souder).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 80)
	public void aShipLongGoneIsOutOfReach(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(1, 2, 1));
		TestCleanups.always(helper, ship::discard);
		Probe player = outsider(helper);
		stand(player, ship.getTransform(), new Vec3(2.5, 1.0, 5.5));
		long start = helper.getLevel().getGameTime();
		helper.assertTrue(ShipInteractionService.isWithinReach(player, ship, WOOL, start), "à portée avant le départ");
		ship.setVelocity(new Vector3d(0.0, 20.0, 0.0));
		helper.runAfterDelay(40, () -> {
			long now = helper.getLevel().getGameTime();
			helper.assertTrue(ship.poseHistory().at(now - 39) != null, "pose du départ encore dans l'historique");
			helper.assertFalse(ShipInteractionService.isWithinReach(player, ship, WOOL, now - 39), "portée mesurée à une pose vieille de 39 ticks");
			helper.assertFalse(ShipInteractionService.isWithinReach(player, ship, WOOL, Double.NEGATIVE_INFINITY), "portée à une pose infiniment ancienne");
			helper.assertFalse(canWeld(player, ship, now - 39), "soudure à une pose vieille de 39 ticks");
			RateLimits.forget(player);
			ShipInteractionService.handle(player, gesture(ship, now - 39, SEAT, Direction.SOUTH, ShipInteractPayload.Action.USE));
			helper.assertTrue(player.getVehicle() == null, "assis sur un vaisseau parti depuis 2 s");
			helper.succeed();
		});
	}

	/** Vaisseau téléporté : son ancienne place n'est plus la sienne, même un tick plus tard ; à la nouvelle, tout marche. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 40)
	public void aTeleportedShipIsWhereItIs(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(1, 2, 1));
		TestCleanups.always(helper, ship::discard);
		Probe left = outsider(helper);
		Probe there = outsider(helper);
		stand(left, ship.getTransform(), new Vec3(2.5, 1.0, 5.5));
		helper.runAfterDelay(10, () -> {
			helper.assertTrue(ShipInteractionService.isWithinReach(left, ship, WOOL, helper.getLevel().getGameTime() - 3), "à portée avant");
			ship.teleportPose(new Vector3d(ship.getTransform().position()).add(0.0, 40.0, 0.0), ship.getTransform().rotation());
			stand(there, ship.getTransform(), new Vec3(2.5, 1.0, 5.5));
		});
		helper.runAfterDelay(12, () -> {
			long now = helper.getLevel().getGameTime();
			helper.assertFalse(ShipInteractionService.isWithinReach(left, ship, WOOL, now - 6), "portée mesurée d'avant la téléportation");
			helper.assertFalse(canWeld(left, ship, now - 6), "soudure d'avant la téléportation");
			// Le client de l'autre joueur affiche encore quelques ticks de retard : il vise pourtant le vaisseau arrivé près de lui.
			helper.assertTrue(ShipInteractionService.isWithinReach(there, ship, WOOL, now - 6) && canWeld(there, ship, now - 6), "à portée à l'arrivée");
			helper.succeed();
		});
	}

	/**
	 * Témoin : à une seconde de latence (plafond des déplacements), un joueur qui vole à côté d'un vaisseau lancé à 20 m/s le voit 26
	 * blocs derrière sa vraie place. Il casse, soude, puis s'assoit comme s'il n'avait aucun retard.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 100)
	public void aLaggingPlayerStillReachesAFastShip(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(1, 2, 1));
		TestCleanups.always(helper, ship::discard);
		Probe player = outsider(helper);
		latency(helper, player, 1000);
		double lag = ShipBlocksAround.lagTicks(1000);
		helper.assertTrue(lag > 24.0, "latence prise en compte : " + lag);
		ship.setVelocity(new Vector3d(0.0, 20.0, 0.0));
		int[] tick = {0};
		helper.onEachTick(() -> {
			tick[0]++;
			ShipTransform seen = ship.poseHistory().at(helper.getLevel().getGameTime() - lag);
			if (tick[0] > 30 && seen != null && player.getVehicle() == null) {
				stand(player, seen, new Vec3(2.5, 1.0, 5.0));
				player.setKnownMovement(new Vec3(0.0, 1.0, 0.0));
			}
		});
		helper.runAfterDelay(35, () -> {
			double seen = helper.getLevel().getGameTime() - lag;
			double gap = ship.getTransform().toLocal(player.position()).distanceTo(new Vec3(2.5, 1.0, 5.0));
			helper.assertTrue(gap > 20.0, "vaisseau " + gap + " blocs plus loin que vu");
			helper.assertTrue(canWeld(player, ship, seen), "soudure refusée au joueur en retard");
			// L'horloge d'affichage du client dérive jusqu'à la marge admise pour les déplacements.
			helper.assertTrue(canWeld(player, ship, seen - 1.0) && AttachSettings.poseLagMargin >= 1.0, "soudure refusée, horloge en dérive");
			// En l'air, à la cisaille : 24 ticks.
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.SHEARS));
			ShipInteractionService.handle(player, gesture(ship, seen, WOOL, Direction.SOUTH, ShipInteractPayload.Action.START_BREAK));
		});
		helper.runAfterDelay(60, () -> {
			double seen = helper.getLevel().getGameTime() - lag;
			ShipInteractionService.handle(player, gesture(ship, seen, WOOL, Direction.SOUTH, ShipInteractPayload.Action.STOP_BREAK));
			helper.assertTrue(ship.getBlockState(WOOL).isAir(), "casse refusée au joueur en retard : " + ship.getBlockState(WOOL));
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.WOOL.pick(DyeColor.WHITE)));
			RateLimits.forget(player);
			ShipInteractionService.handle(player, gesture(ship, seen, SEAT, Direction.SOUTH, ShipInteractPayload.Action.USE));
			helper.assertTrue(player.getVehicle() == ship, "siège refusé au joueur en retard : " + player.overlays);
			helper.succeed();
		});
	}

	// --- S'asseoir de l'extérieur ----------------------------------------------------------------------------------------

	/** Sièges, poste et cabine : tout ce qui assoit. */
	private static final List<Block> SEATS = List.of(ModBlocks.PILOT_SEAT, ModBlocks.PASSENGER_SEAT, ModBlocks.COCKPIT, ModBlocks.PASSENGER_CABIN);
	private static final BlockPos MAIN = new BlockPos(4, 2, 4);

	/** Pont 9 × 9 portant {@code seat} en {@link #MAIN}, avec un mur de {@code wall} (null : aucun) à x = 1, haut de 5 blocs. */
	private static ShipBlockStorage cabin(Block seat, BlockState wall) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(8, 0, 8), TopologyTests.armor());
		if (seat == ModBlocks.COCKPIT || seat == ModBlocks.PASSENGER_CABIN) {
			Footprints.put(storage, seat, MAIN, Cockpits.orientation(Direction.WEST));
		} else {
			storage.setBlockState(MAIN, seat.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
			storage.setBlockState(MAIN.below(), TopologyTests.armor());
		}
		if (wall != null) {
			TopologyTests.box(storage, new BlockPos(1, 1, 0), new BlockPos(1, 5, 8), wall);
		}
		return storage;
	}

	/** Cases de {@code storage} dont un clic assoit au siège {@link #MAIN}. */
	private static List<BlockPos> cells(ShipBlockStorage storage) {
		List<BlockPos> cells = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(2, 1, 2), new BlockPos(7, 5, 6))) {
			BlockState state = storage.getBlockState(pos);
			if (SEATS.contains(state.getBlock()) && MultiCellBlock.owner(pos, state, storage::getBlockState).equals(MAIN)) {
				cells.add(pos.immutable());
			}
		}
		return cells;
	}

	/**
	 * Clic visé au centre de la case {@code cell} depuis les pieds locaux {@code feet}, puis lever ; vrai si le joueur s'est assis. Le point
	 * d'impact est celui du viseur du client si rien d'autre que le siège {@code seat} n'était sur la ligne : c'est ce qu'annonce un client
	 * honnête qui le voit, et un client modifié que la paroi n'arrête pas.
	 */
	private static boolean sits(Probe player, ShipEntity ship, Vec3 feet, Block seat, BlockPos cell) {
		stand(player, ship.getTransform(), feet);
		player.overlays.clear();
		RateLimits.forget(player);
		Vec3 eye = feet.add(0.0, player.getEyeHeight(), 0.0);
		Vec3 aim = Vec3.atCenterOf(cell);
		ShipRaycast.LocalHit hit = ShipRaycast.clipLocal(ship.getStorage(), eye, eye.add(aim.subtract(eye).scale(1.4)), state -> state.is(seat));
		if (hit == null) {
			return false;
		}
		ShipInteractionService.handle(player, new ShipInteractPayload(ship.getId(), ship.level().getGameTime(), hit.pos(), hit.face(), hit.location(),
			InteractionHand.MAIN_HAND, ShipInteractPayload.Action.USE));
		boolean seated = player.getVehicle() == ship;
		if (seated) {
			player.stopRiding();
		}
		return seated;
	}

	/**
	 * Mur d'armure ou de verre entre le joueur et le siège : aucune case d'aucun siège n'assoit, le joueur en est averti. Sans mur, les
	 * mêmes clics assoient.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, skyAccess = true)
	public void noSeatThroughAWall(GameTestHelper helper) {
		Vec3 outside = new Vec3(0.5, 1.0, 4.5);
		Probe player = outsider(helper);
		for (Block seat : SEATS) {
			for (BlockState wall : new BlockState[] {null, TopologyTests.armor(), Blocks.GLASS.defaultBlockState()}) {
				ShipBlockStorage storage = cabin(seat, wall);
				ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 1));
				List<BlockPos> cells = cells(storage);
				helper.assertTrue(!cells.isEmpty(), seat + " : aucune case");
				int seated = 0;
				int warned = 0;
				for (BlockPos cell : cells) {
					boolean sat = sits(player, ship, outside, seat, cell);
					helper.assertFalse(wall != null && sat, seat + " : assis à travers " + wall + " par la case " + cell.toShortString());
					seated += sat ? 1 : 0;
					warned += player.shown(CANNOT_SIT) ? 1 : 0;
				}
				helper.assertTrue(wall != null || seated == cells.size(), seat + " : sans mur, " + seated + " clic(s) sur " + cells.size() + " assoient");
				helper.assertTrue(wall == null || warned == cells.size(), seat + " : " + warned + " refus annoncé(s) sur " + cells.size());
				ship.discard();
			}
		}
		helper.succeed();
	}

	/** Témoins : porte ouverte vue de biais, cloison basse, et place gardée pour qui est déjà à bord (attaché ou assis). */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, skyAccess = true)
	public void aSeatInViewIsStillReachable(GameTestHelper helper) {
		Probe player = outsider(helper);
		for (Block seat : SEATS) {
			ShipBlockStorage doorway = cabin(seat, TopologyTests.armor());
			TopologyTests.box(doorway, new BlockPos(1, 1, 3), new BlockPos(1, 3, 4), Blocks.AIR.defaultBlockState());
			ShipEntity ship = TopologyTests.spawn(helper, doorway, new BlockPos(1, 2, 1));
			helper.assertTrue(sits(player, ship, new Vec3(0.5, 1.0, 3.2), seat, MAIN), seat + " : porte ouverte, de biais : " + player.overlays);
			// À bord, de l'autre côté de la paroi pleine : le joueur est déjà dans le repère du vaisseau, rien ne change.
			Probe aboard = outsider(helper);
			ShipInteractGameTests.attach(helper, ship, aboard, new Vec3(2.5, 1.0, 6.5), 0.0F, 0.0F);
			ShipInteractionService.handle(aboard, ShipInteractGameTests.action(ship, MAIN, Direction.WEST, ShipInteractPayload.Action.USE));
			helper.assertTrue(aboard.getVehicle() == ship, seat + " : à bord : " + aboard.overlays);
			aboard.stopRiding();
			ship.discard();

			ShipBlockStorage low = cabin(seat, null);
			TopologyTests.box(low, new BlockPos(2, 1, 0), new BlockPos(2, 1, 8), Blocks.STONE_SLAB.defaultBlockState());
			ShipEntity open = TopologyTests.spawn(helper, low, new BlockPos(1, 2, 1));
			helper.assertTrue(sits(player, open, new Vec3(0.5, 1.0, 4.5), seat, MAIN), seat + " : au-dessus d'une cloison basse : " + player.overlays);
			open.discard();
		}
		helper.succeed();
	}

	/** Mur qui n'est pas du vaisseau (bloc du monde, puis autre vaisseau amarré tout contre) : il cache le siège comme le sien. */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, skyAccess = true)
	public void noSeatThroughSomeoneElsesWall(GameTestHelper helper) {
		Vec3 outside = new Vec3(0.5, 1.0, 4.5);
		Probe player = outsider(helper);
		for (Block seat : SEATS) {
			for (BlockState wall : new BlockState[] {Blocks.STONE.defaultBlockState(), Blocks.GLASS.defaultBlockState(), TopologyTests.armor()}) {
				ShipBlockStorage storage = cabin(seat, null);
				ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 1));
				List<BlockPos> cells = cells(storage);
				String label = seat + ", mur du monde " + wall;
				fill(helper, wall);
				for (BlockPos cell : cells) {
					helper.assertFalse(sits(player, ship, outside, seat, cell), label + " : assis par la case " + cell.toShortString());
				}
				// Porte ouverte de deux blocs dans ce mur, vue de biais.
				for (BlockPos pos : BlockPos.betweenClosed(2, 3, 4, 2, 5, 5)) {
					helper.setBlock(pos.immutable(), Blocks.AIR);
				}
				helper.assertTrue(sits(player, ship, new Vec3(0.5, 1.0, 3.2), seat, MAIN), label + " : par la porte : " + player.overlays);
				fill(helper, Blocks.AIR.defaultBlockState());
				ship.discard();
			}
			ShipBlockStorage storage = cabin(seat, null);
			ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 1));
			ShipBlockStorage panel = new ShipBlockStorage();
			TopologyTests.box(panel, BlockPos.ZERO, new BlockPos(0, 4, 8), TopologyTests.armor());
			ShipEntity other = TopologyTests.spawn(helper, panel, new BlockPos(2, 3, 1));
			for (BlockPos cell : cells(storage)) {
				helper.assertFalse(sits(player, ship, outside, seat, cell), seat + " : assis à travers un autre vaisseau par " + cell.toShortString());
			}
			other.discard();
			helper.assertTrue(sits(player, ship, outside, seat, MAIN), seat + " : autre vaisseau parti : " + player.overlays);
			ship.discard();
		}
		helper.succeed();
	}

	/** Paroi du monde devant la cabine : x = 2, sur toute la largeur. */
	private static void fill(GameTestHelper helper, BlockState wall) {
		for (BlockPos pos : BlockPos.betweenClosed(2, 3, 0, 2, 8, 10)) {
			helper.setBlock(pos.immutable(), wall);
		}
	}

	// --- Sièges d'une station ----------------------------------------------------------------------------------------------

	private static final BlockPos STATION_SEAT = new BlockPos(5, 3, 5);

	/** Clic d'un joueur neuf, pieds en {@code feet} (relatif), sur la case {@code cell} du siège du monde {@code seat} ; vrai s'il s'est assis. */
	private static boolean sitsInStation(GameTestHelper helper, Vec3 feet, Block seat, BlockPos cell) {
		Probe player = outsider(helper);
		Vec3 at = helper.absoluteVec(feet);
		player.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		player.setKnownMovement(Vec3.ZERO);
		BlockPos pos = helper.absolutePos(cell);
		BlockState state = helper.getLevel().getBlockState(pos);
		Vec3 eye = player.getEyePosition();
		Vec3 aim = Vec3.atCenterOf(pos);
		BlockHitResult hit = state.getShape(helper.getLevel(), pos).clip(eye, eye.add(aim.subtract(eye).scale(1.4)), pos);
		if (!state.is(seat) || hit == null) {
			throw helper.assertionException(seat + " : case " + cell.toShortString() + " introuvable");
		}
		state.useWithoutItem(helper.getLevel(), player, hit);
		boolean seated = player.getVehicle() instanceof WorldSeatEntity;
		helper.assertTrue(seated || player.shown(CANNOT_SIT), seat + " : refus non annoncé");
		player.stopRiding();
		TestPlayers.disconnect(helper, player);
		return seated;
	}

	/**
	 * Sièges, postes et cabines d'une station : même règle qu'à bord d'un vaisseau. Refusés à travers un mur, une vitre ou un vaisseau posé
	 * devant ; permis en vue directe, par une porte ouverte de biais, au-dessus d'une dalle, et tout contre le siège.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, skyAccess = true)
	public void stationSeatsNeedALineOfSightToo(GameTestHelper helper) {
		Vec3 outside = new Vec3(1.5, 2.0, 5.5);
		for (Block seat : SEATS) {
			if (seat == ModBlocks.COCKPIT || seat == ModBlocks.PASSENGER_CABIN) {
				Footprints.place(helper, seat, STATION_SEAT, Cockpits.orientation(Direction.WEST));
			} else {
				helper.setBlock(STATION_SEAT, seat.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
			}
			helper.assertTrue(sitsInStation(helper, outside, seat, STATION_SEAT), seat + " : en vue directe");
			helper.assertTrue(sitsInStation(helper, new Vec3(3.7, 2.0, 5.5), seat, STATION_SEAT), seat + " : tout contre");
			for (BlockState wall : new BlockState[] {Blocks.STONE.defaultBlockState(), Blocks.GLASS.defaultBlockState(), TopologyTests.armor()}) {
				fill(helper, wall);
				helper.assertFalse(sitsInStation(helper, outside, seat, STATION_SEAT), seat + " : assis à travers " + wall);
				for (BlockPos pos : BlockPos.betweenClosed(2, 3, 4, 2, 5, 5)) {
					helper.setBlock(pos.immutable(), Blocks.AIR);
				}
				helper.assertTrue(sitsInStation(helper, new Vec3(1.5, 2.0, 4.2), seat, STATION_SEAT), seat + " : par la porte, de biais");
				fill(helper, Blocks.AIR.defaultBlockState());
			}
			for (int z = 0; z <= 10; z++) {
				helper.setBlock(new BlockPos(3, 2, z), Blocks.STONE_SLAB);
			}
			helper.assertTrue(sitsInStation(helper, outside, seat, STATION_SEAT), seat + " : au-dessus d'une dalle");
			ShipBlockStorage panel = new ShipBlockStorage();
			TopologyTests.box(panel, BlockPos.ZERO, new BlockPos(0, 4, 8), TopologyTests.armor());
			ShipEntity hull = TopologyTests.spawn(helper, panel, new BlockPos(2, 2, 1));
			helper.assertFalse(sitsInStation(helper, outside, seat, STATION_SEAT), seat + " : assis à travers un vaisseau");
			hull.discard();
			for (BlockPos pos : BlockPos.betweenClosed(2, 2, 0, 9, 8, 10)) {
				helper.setBlock(pos.immutable(), Blocks.AIR);
			}
		}
		helper.succeed();
	}
}
