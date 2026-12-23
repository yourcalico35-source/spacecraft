package com.spacecraft.test;

import com.spacecraft.pressure.Decompression;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * Souffle de décompression (P7_DESIGN §16, étape 9). Coquille d'armure de (1, 1, 1) à (5, 5, 5), ciel ouvert ({@code skyAccess}) ;
 * la brèche est le bloc de paroi est (5, 3, 3), qui ouvre sur la case (6, 3, 3) à l'air libre.
 * <ul>
 *   <li>pièce pleine : un objet posé est poussé vers la brèche (vitesse orientée vers elle, déplacement), un joueur reçoit sa
 *       vitesse ;</li>
 *   <li>pièce à 1 % (27 L, sous {@link PressureSettings#blowoutMinLitres}) : aucune poussée ;</li>
 *   <li>souffle coupé par réglage (environnement dédié) : décompression comptée, aucune poussée ;</li>
 *   <li>à bord : un joueur attaché reçoit l'impulsion dans sa vitesse locale, bornée à {@link PressureSettings#blowoutMaxSpeed}.</li>
 * </ul>
 */
public class DecompressionGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String BLOWOUT_OFF = "spacecraft-test:blowout_off";
	private static final BlockPos MIN = new BlockPos(1, 1, 1);
	private static final BlockPos MAX = new BlockPos(5, 5, 5);
	private static final BlockPos CENTER = new BlockPos(3, 3, 3);
	private static final BlockPos WALL = new BlockPos(5, 3, 3);
	/** Case extérieure de la brèche. */
	private static final BlockPos OUTSIDE = new BlockPos(6, 3, 3);

	private static ItemEntity item(GameTestHelper helper) {
		ItemEntity item = helper.spawnItem(Items.IRON_INGOT, new Vec3(2.5, 2.05, 3.5));
		item.setPickUpDelay(10_000);
		return item;
	}

	/** Direction unitaire (monde) de l'objet vers le centre de la case extérieure de la brèche. */
	private static Vec3 towardBreach(GameTestHelper helper, Vec3 from) {
		return Vec3.atCenterOf(helper.absolutePos(OUTSIDE)).subtract(from).normalize();
	}

	private static RoomStatus status(GameTestHelper helper) {
		Room room = PressureTests.roomAt(helper, CENTER);
		return room == null ? null : room.status();
	}

	/**
	 * Pièce à 100 % : la brèche crée un souffle ; trois ticks après la fuite, la vitesse de l'objet est orientée vers la brèche
	 * (cosinus > 0,7, |v| > 0,05) ; à la fin du souffle, il s'est rapproché de la brèche d'au moins un demi-bloc. Un joueur posé
	 * dans la pièce reçoit une vitesse vers la brèche (envoyée par {@code hurtMarked}), bornée.
	 */
	@GameTest(skyAccess = true, maxTicks = 80)
	public void blowoutPushesTowardTheBreach(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		WorldRoomManager manager = PressureTests.world(helper);
		Room room = PressureTests.compute(helper, CENTER);
		PressureTests.fill(helper, manager, room);
		ItemEntity item = item(helper);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 2));
		BlockPos center = helper.absolutePos(CENTER);
		Vec3[] start = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				start[0] = item.position();
				helper.setBlock(WALL, Blocks.AIR);
			})
			.thenWaitUntil(() -> helper.assertTrue(status(helper) == RoomStatus.LEAKING, "pas encore de fuite"))
			.thenExecute(() -> {
				Decompression blowout = manager.decompressions().stream().filter(d -> d.contains(center.asLong())).findFirst().orElse(null);
				helper.assertTrue(blowout != null, "aucun souffle sur la pièce");
				helper.assertTrue(blowout.initialStrength() > 0.99F, "intensité d'une pièce pleine : " + blowout.initialStrength());
			})
			.thenExecuteAfter(3, () -> {
				Vec3 velocity = item.getDeltaMovement();
				double cosine = velocity.normalize().dot(towardBreach(helper, item.position()));
				helper.assertTrue(velocity.length() > 0.05 && cosine > 0.7, String.format(Locale.ROOT,
					"vitesse de l'objet : %s (|v| %.3f, cosinus %.3f)", velocity, velocity.length(), cosine));
				Vec3 push = player.getDeltaMovement();
				helper.assertTrue(push.length() > 0.01 && push.length() <= PressureSettings.blowoutMaxSpeed + 1.0e-9
					&& push.normalize().dot(towardBreach(helper, player.position())) > 0.5, "vitesse du joueur : " + push);
			})
			.thenExecuteAfter(PressureSettings.blowoutTicks, () -> {
				helper.assertTrue(!PressureTests.blowsAt(manager, center), "souffle encore en cours après sa durée");
				Vec3 moved = item.position().subtract(start[0]);
				double along = moved.dot(towardBreach(helper, start[0]));
				helper.assertTrue(along > 0.5, String.format(Locale.ROOT, "objet rapproché de la brèche de %.3f bloc (déplacement %s)", along, moved));
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	/** Pièce à 1 % : la perte (27 L) est sous le seuil, aucune décompression, l'objet ne bouge pas. */
	@GameTest(skyAccess = true, maxTicks = 60)
	public void nearlyEmptyRoomDoesNotBlow(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		WorldRoomManager manager = PressureTests.world(helper);
		Room room = PressureTests.compute(helper, CENTER);
		manager.setOxygen(room, 0.01 * room.capacity());
		ItemEntity item = item(helper);
		BlockPos center = helper.absolutePos(CENTER);
		boolean[] blown = new boolean[1];
		helper.onEachTick(() -> blown[0] |= PressureTests.blowsAt(manager, center));
		Vec3[] start = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				start[0] = item.position();
				helper.setBlock(WALL, Blocks.AIR);
			})
			.thenWaitUntil(() -> helper.assertTrue(status(helper) == RoomStatus.LEAKING, "pas encore de fuite"))
			.thenExecuteAfter(PressureSettings.blowoutTicks, () -> {
				helper.assertTrue(!blown[0], "souffle d'une pièce presque vide");
				double moved = item.position().subtract(start[0]).horizontalDistance();
				helper.assertTrue(moved < 0.01, "objet déplacé de " + moved + " sans souffle");
			})
			.thenSucceed();
	}

	/** Souffle coupé par réglage : la décompression est comptée, mais rien n'est poussé. */
	@GameTest(environment = BLOWOUT_OFF, skyAccess = true, maxTicks = 60)
	public void blowoutCanBeDisabled(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		WorldRoomManager manager = PressureTests.world(helper);
		Room room = PressureTests.compute(helper, CENTER);
		PressureTests.fill(helper, manager, room);
		ItemEntity item = item(helper);
		long decompressions = manager.stats().decompressions;
		Vec3[] start = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				start[0] = item.position();
				helper.setBlock(WALL, Blocks.AIR);
			})
			.thenWaitUntil(() -> helper.assertTrue(status(helper) == RoomStatus.LEAKING, "pas encore de fuite"))
			.thenExecute(() -> {
				// Lot seul (environnement dédié) : le compteur du niveau n'est touché que par ce test.
				helper.assertTrue(manager.stats().decompressions > decompressions, "décompression non comptée");
				helper.assertTrue(manager.decompressions().isEmpty(), "souffle créé alors qu'il est coupé");
			})
			.thenExecuteAfter(PressureSettings.blowoutTicks, () -> {
				double moved = item.position().subtract(start[0]).horizontalDistance();
				helper.assertTrue(moved < 0.01, "objet déplacé de " + moved + " avec le souffle coupé");
			})
			.thenSucceed();
	}

	/**
	 * À bord : coquille assemblée, pièce pleine, joueur attaché au centre ; paroi est retirée par le vaisseau. L'impulsion entre
	 * dans la vitesse locale du joueur, vers la brèche (+x local), et la vitesse cumulée reste sous la borne.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 80)
	public void shipBlowoutPushesAttachedPlayer(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(MIN));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos center = PressureTests.local(helper, ship, CENTER);
		BlockPos wall = PressureTests.local(helper, ship, WALL);
		ShipRoomManager rooms = ship.rooms();
		Room room = PressureTests.computeOnShip(helper, ship, center);
		PressureTests.fill(helper, rooms, room);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 3));
		Vec3 feet = new Vec3(center.getX() + 0.5, center.getY() - 1.0, center.getZ() + 0.5);
		helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "attache refusée");
		Vec3 breach = Vec3.atCenterOf(wall).subtract(feet.add(0.0, 0.9, 0.0)).normalize();
		long decompressions = rooms.stats().decompressions;
		helper.startSequence()
			.thenExecute(() -> ship.setBlockState(wall, Blocks.AIR.defaultBlockState()))
			.thenWaitUntil(() -> {
				Room now = rooms.roomAt(center);
				helper.assertTrue(now != null && now.status() == RoomStatus.LEAKING, "pas encore de fuite à bord : " + now);
			})
			.thenExecuteAfter(PressureSettings.blowoutTicks + 2, () -> {
				helper.assertValueEqual(rooms.stats().decompressions, decompressions + 1, "décompressions à bord");
				ShipAttachment attachment = ShipAttachable.of(player);
				helper.assertTrue(attachment != null, "joueur détaché");
				Vec3 velocity = attachment.velocity;
				helper.assertTrue(velocity.length() > 0.2 && velocity.normalize().dot(breach) > 0.7, String.format(Locale.ROOT,
					"vitesse locale après le souffle : %s (|v| %.3f, cosinus %.3f)", velocity, velocity.length(), velocity.normalize().dot(breach)));
				helper.assertTrue(velocity.dot(breach) <= PressureSettings.blowoutMaxSpeed + 1.0e-9, "vitesse au-delà de la borne : " + velocity);
			})
			.thenExecute(() -> {
				ConstructionTests.remove(helper, player);
				ship.discard();
			})
			.thenSucceed();
	}
}
