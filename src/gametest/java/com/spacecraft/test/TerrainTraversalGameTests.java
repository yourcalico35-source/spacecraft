package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.mixin.ServerGamePacketListenerImplAccessor;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.HullPath;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.attach.TerrainBody;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Traversée du terrain près d'un vaisseau, côté serveur (docs/TRAVERSEE_DESIGN.md) : un vaisseau en équerre, ancré, penché de 45°, et une
 * paroi de pierre verticale dans son creux. Le corps d'un joueur à bord y est penché comme le vaisseau : une revendication ou un pas qui
 * le met dans la pierre est refusé, un pas honnête qui longe la paroi ne l'est pas. Hors vaisseau, un déplacement dévié par une coque
 * penchée n'entre pas dans le mur voisin.
 */
public class TerrainTraversalGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;
	/** Face ouest de la paroi (relatif). */
	private static final int WALL_X = 9;
	/** Pieds locaux de référence, dans le creux de l'équerre, loin de tout bloc du vaisseau. */
	private static final Vec3 HOLLOW = new Vec3(4.5, 1.2, 1.0);
	/** Hauteur des yeux debout. */
	private static final double EYE = 1.62;
	/** Enfoncement toléré (blocs). */
	private static final double TOLERANCE = 2.0E-3;

	/** Équerre 10 × 6 × 2, ancrée, penchée de 45° (haut du vaisseau vers l'ouest), l'œil d'un joueur en {@link #HOLLOW} à {@code eye} (relatif). */
	private static ShipEntity bracket(GameTestHelper helper, Vec3 eye) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 9, 5, 1)) {
			if (pos.getX() < 2 || pos.getY() == 5) {
				storage.setBlockState(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(4, 6, 7)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "vaisseau non ajouté");
		ship.setAnchored(true);
		Quaterniond rotation = new Quaterniond().rotationZ(Math.toRadians(45.0));
		ShipTransform turned = new ShipTransform(ship.getTransform().position(), rotation, ship.getTransform().centerOfMass());
		Vec3 offset = helper.absoluteVec(eye).subtract(AttachFrames.eyeWorld(turned, HOLLOW, EYE));
		ship.teleportPose(new Vector3d(turned.position()).add(offset.x, offset.y, offset.z), rotation);
		return ship;
	}

	/** Paroi de pierre de deux blocs d'épaisseur, face ouest en {@link #WALL_X}. */
	private static void wall(GameTestHelper helper, Block block) {
		for (BlockPos pos : BlockPos.betweenClosed(WALL_X, 2, 5, WALL_X + 1, 7, 10)) {
			helper.setBlock(pos, block);
		}
	}

	private static ServerPlayer flyer(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		SuitService.runtime(player).set(SuitState.JETPACK_ON, true);
		return player;
	}

	private static void send(ServerPlayer player, ShipEntity ship, int seq, Vec3 feet, Vec3 velocity) {
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(seq, ServerShipAttachments.session(player).serverSeq(), ship.getId(),
			ship.level().getGameTime(), feet, velocity, 0.0F, 0.0F, 0));
	}

	/** Le joueur, droit dans le monde à cet œil, revendique l'attache aux pieds {@code feet} ; vrai si elle est acceptée. */
	private static boolean claim(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		send(player, ship, ServerShipAttachments.session(player).lastClientSeq() + 1, feet, Vec3.ZERO);
		return ShipAttachable.isAttached(player);
	}

	private static double depth(ShipEntity ship, ServerPlayer player, Vec3 feet) {
		return WorldOverlap.depth(ship.level(), ship.getTransform(), AttachFrames.localBox(player, feet));
	}

	private static void remove(GameTestHelper helper, ServerPlayer... players) {
		for (ServerPlayer player : players) {
			helper.getLevel().getServer().getPlayerList().remove(player);
		}
	}

	/**
	 * L'œil à 0,7 bloc de la paroi : droit dans le monde, le joueur est libre ; penché comme le vaisseau, son corps serait dans la pierre.
	 * Sa revendication est refusée ; sans la paroi, la même est acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void claimWithTheBodyInTheRockIsRejected(GameTestHelper helper) {
		ShipEntity ship = bracket(helper, new Vec3(WALL_X - 0.7, 5.5, 8.0));
		ServerPlayer honest = flyer(helper);
		ServerPlayer player = flyer(helper);
		helper.runAfterDelay(3, () -> {
			try {
				helper.assertTrue(claim(honest, ship, HOLLOW), "sans paroi, revendication refusée");
				remove(helper, honest);
				wall(helper, Blocks.STONE);
				double body = depth(ship, player, HOLLOW);
				helper.assertTrue(body > 0.3, "montage : corps dans la pierre de " + body);
				boolean accepted = claim(player, ship, HOLLOW);
				helper.assertTrue(WorldOverlap.depth(helper.getLevel(), null, player.getBoundingBox()) == 0.0, "montage : boîte droite dans la pierre");
				helper.assertTrue(!accepted, String.format(Locale.ROOT, "revendication acceptée, corps enfoncé de %.2f bloc dans la pierre", body));
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Le corps penché à 0,02 bloc de la paroi : un pas de 0,3 bloc droit dedans est corrigé, dix de suite aussi (jamais couche après
	 * couche) ; un pas qui longe la paroi, ou qui s'en éloigne, est accepté.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void stepsIntoTheRockAboardATiltedShipAreCorrected(GameTestHelper helper) {
		// Coin bas du corps (demi-boîte 0,3 × 0,9, centre à 0,72 sous l'œil) vers l'est de l'œil, sous 45° ; à mi-hauteur d'un bloc.
		double reach = (EYE - 0.9 + 0.3 + 0.9) * Math.sqrt(0.5);
		double drop = (EYE - 0.9 + 0.9 - 0.3) * Math.sqrt(0.5);
		ShipEntity ship = bracket(helper, new Vec3(WALL_X - 0.02 - reach, 4.5 + drop, 8.0));
		ServerPlayer player = flyer(helper);
		helper.runAfterDelay(3, () -> {
			try {
				wall(helper, Blocks.STONE);
				helper.assertTrue(depth(ship, player, HOLLOW) == 0.0, "montage : corps dans la pierre au départ");
				helper.assertTrue(claim(player, ship, HOLLOW), "revendication libre refusée");
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				Vec3 along = ship.getTransform().toLocalDir(new Vec3(0.0, 0.1, 0.0));
				send(player, ship, session.lastClientSeq(), HOLLOW.add(along), along);
				helper.assertValueEqual(session.corrections, 0, "corrections d'un pas honnête le long de la paroi");
				Vec3 back = ship.getTransform().toLocalDir(new Vec3(-0.05, 0.0, 0.0));
				send(player, ship, session.lastClientSeq(), HOLLOW.add(along).add(back), back);
				helper.assertValueEqual(session.corrections, 0, "corrections d'un pas honnête qui s'éloigne de la paroi");
				Vec3 into = ship.getTransform().toLocalDir(new Vec3(0.3, 0.0, 0.0));
				double worst = 0.0;
				for (int i = 0; i < 10 && ShipAttachable.isAttached(player); i++) {
					send(player, ship, session.lastClientSeq(), ShipAttachable.of(player).feet.add(into), into);
					if (ShipAttachable.isAttached(player)) {
						worst = Math.max(worst, depth(ship, player, ShipAttachable.of(player).feet));
					}
				}
				helper.assertTrue(worst <= TOLERANCE, String.format(Locale.ROOT, "pas acceptés jusqu'à %.2f bloc dans la pierre, %d correction(s)", worst,
					session.corrections));
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Le vaisseau s'avance de 0,3 bloc vers la paroi : le joueur retenu par elle, à la place que calcule aussi le serveur, n'est pas corrigé ;
	 * un client qui garde ses pieds locaux, donc entre dans la pierre avec le vaisseau, l'est.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void aPlayerHeldByTheRockIsNotCorrected(GameTestHelper helper) {
		double reach = (EYE - 0.9 + 0.3 + 0.9) * Math.sqrt(0.5);
		ShipEntity ship = bracket(helper, new Vec3(WALL_X - 0.05 - reach, 6.0, 8.0));
		ServerPlayer honest = flyer(helper);
		ServerPlayer cheater = flyer(helper);
		wall(helper, Blocks.STONE);
		ShipTransform[] before = new ShipTransform[1];
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(claim(honest, ship, HOLLOW) && claim(cheater, ship, HOLLOW), "revendication libre refusée");
			before[0] = ship.getTransform();
			ship.setPose(new Vector3d(before[0].position()).add(0.3, 0.0, 0.0), before[0].rotation());
		});
		helper.runAfterDelay(5, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(honest);
				helper.assertTrue(ShipAttachable.isAttached(honest) && ShipAttachable.isAttached(cheater), "montage : détaché avant le pas");
				Vec3 held = TerrainBody.carry(helper.getLevel(), ship.getStorage(), before[0], ship.getTransform(), AttachFrames.localBox(honest, HOLLOW));
				helper.assertTrue(held != null && held.length() > 0.1, "montage : pas retenu par la paroi (" + held + ")");
				Vec3 feet = HOLLOW.add(held);
				helper.assertTrue(depth(ship, honest, feet) <= TOLERANCE, "retenu dans la pierre");
				send(honest, ship, session.lastClientSeq(), feet, Vec3.ZERO);
				helper.assertValueEqual(session.corrections, 0, "corrections du joueur honnête retenu par la paroi");
				helper.assertValueEqual(ShipAttachable.of(honest).feet, feet, "place du joueur retenu");
				ServerShipAttachments.Session other = ServerShipAttachments.session(cheater);
				send(cheater, ship, other.lastClientSeq(), HOLLOW, Vec3.ZERO);
				helper.assertValueEqual(other.corrections, 1, "corrections de celui qui entre dans la pierre avec le vaisseau");
			} finally {
				remove(helper, honest, cheater);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Le joueur quitte de lui-même le vaisseau penché, au-dessus de la pierre : droit au même œil, ses pieds y seraient de 0,2 bloc. Le serveur
	 * le pose dessus, comme son client, et ne le renvoie nulle part.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void aPlayerLeavingATiltedShipStandsOnTheRock(GameTestHelper helper) {
		ShipEntity ship = bracket(helper, new Vec3(6.0, 5.0 + EYE - 0.2, 8.0));
		ServerPlayer player = flyer(helper);
		helper.runAfterDelay(3, () -> {
			try {
				helper.assertTrue(claim(player, ship, HOLLOW), "revendication libre refusée");
				for (BlockPos pos : BlockPos.betweenClosed(4, 4, 6, 8, 4, 9)) {
					helper.setBlock(pos, Blocks.STONE);
				}
				helper.assertTrue(depth(ship, player, HOLLOW) == 0.0, "montage : corps dans la pierre à bord");
				helper.assertTrue(WorldOverlap.depth(helper.getLevel(), null, player.getBoundingBox()) > 0.1, "montage : boîte droite hors de la pierre");
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), -1,
					ship.level().getGameTime(), HOLLOW, Vec3.ZERO, 0.0F, 0.0F, 0));
				helper.assertTrue(!ShipAttachable.isAttached(player), "encore à bord");
				double feet = helper.relativeVec(player.position()).y;
				helper.assertTrue(Math.abs(feet - 5.0) < 1.0E-6, "pieds à " + feet + " ; attendu : posé sur la pierre, à 5");
				helper.assertTrue(((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$awaitingPosition() == null,
					"joueur honnête renvoyé par le serveur");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Au pied d'une rampe penchée de 20°, debout dans le monde : penché comme elle autour du même œil, le joueur aurait les pieds dans la
	 * rampe ; relevé dessus, il peut monter à bord. Derrière une trappe fermée en travers de la rampe, à la même distance, non.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void aRampIsBoardedFromItsFootButNotThroughADoor(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 9, 0, 3)) {
			storage.setBlockState(pos.immutable(), Blocks.SMOOTH_STONE_SLAB.defaultBlockState());
		}
		for (BlockPos pos : BlockPos.betweenClosed(5, 1, 0, 5, 2, 3)) {
			storage.setBlockState(pos.immutable(), Blocks.IRON_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true)
				.setValue(TrapDoorBlock.FACING, Direction.EAST));
		}
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(3, 5, 6)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "vaisseau non ajouté");
		ship.setAnchored(true);
		ship.teleportPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotationZ(Math.toRadians(-20.0)));
		ServerPlayer walker = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer cheater = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer neighbour = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(3, () -> {
			try {
				// Debout dans le monde au ras du bas de la rampe : pieds 0,5 bloc sous le dessus de son bord.
				Vec3 rim = ship.getTransform().toWorld(new Vec3(10.0, 0.5, 2.0));
				Vec3 ground = new Vec3(rim.x + 0.31, rim.y - 0.45, rim.z);
				walker.snapTo(ground.x, ground.y, ground.z, 0.0F, 0.0F);
				Vec3 leaning = AttachFrames.feetFromEye(ship.getTransform(), walker.getEyePosition(), walker.getEyeHeight());
				helper.assertTrue(!ShipLocalCollider.isFree(storage, AttachFrames.localBox(walker, leaning)), "montage : pieds hors de la rampe");
				Vec3 onRamp = new Vec3(leaning.x, 0.5, leaning.z);
				helper.assertTrue(onRamp.y - leaning.y < 0.6, "montage : relevé de plus de 0,6 bloc");
				send(walker, ship, ServerShipAttachments.session(walker).lastClientSeq() + 1, onRamp, Vec3.ZERO);
				helper.assertTrue(ShipAttachable.isAttached(walker), "montée sur la rampe refusée");
				// De l'autre côté de la trappe (0,19 bloc, face est en x = 5,19) : à moins d'un bloc, mais derrière elle.
				Vec3 outside = AttachFrames.worldPosition(ship.getTransform(), new Vec3(5.62, 0.6, 2.0), cheater.getEyeHeight());
				neighbour.snapTo(outside.x, outside.y, outside.z, 0.0F, 0.0F);
				send(neighbour, ship, ServerShipAttachments.session(neighbour).lastClientSeq() + 1, new Vec3(5.62, 0.6, 2.0), Vec3.ZERO);
				helper.assertTrue(ShipAttachable.isAttached(neighbour), "montage : du bon côté de la trappe, refusé");
				cheater.snapTo(outside.x, outside.y, outside.z, 0.0F, 0.0F);
				send(cheater, ship, ServerShipAttachments.session(cheater).lastClientSeq() + 1, new Vec3(4.68, 0.6, 2.0), Vec3.ZERO);
				helper.assertTrue(!ShipAttachable.isAttached(cheater), "revendication à travers une trappe acceptée");
			} finally {
				remove(helper, walker, cheater, neighbour);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Paroi mince (trappes ouvertes) d'un vaisseau penché de 20°, percée d'une ouverture d'un bloc : droit dans le monde, le joueur y passe un
	 * coin de sa boîte, l'œil encore dehors. Il ne monte pas à bord de l'autre côté : son corps n'y passerait pas.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void anOpeningTooSmallIsNotBoarded(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 9, 0, 4)) {
			storage.setBlockState(pos.immutable(), Blocks.SMOOTH_STONE_SLAB.defaultBlockState());
		}
		for (BlockPos pos : BlockPos.betweenClosed(5, 1, 0, 5, 4, 4)) {
			if (pos.getY() != 2 || pos.getZ() != 2) {
				storage.setBlockState(pos.immutable(), Blocks.IRON_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true)
					.setValue(TrapDoorBlock.FACING, Direction.EAST));
			}
		}
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(3, 5, 6)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "vaisseau non ajouté");
		ship.setAnchored(true);
		ship.teleportPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotationZ(Math.toRadians(-20.0)));
		ServerPlayer cheater = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(3, () -> {
			try {
				// Œil à x = 5,244, dehors (la paroi va de 5 à 5,19) ; coin de la boîte droite à x = 4,90, dans l'ouverture.
				Vec3 outside = AttachFrames.worldPosition(ship.getTransform(), new Vec3(5.244, 1.164, 2.5), cheater.getEyeHeight());
				cheater.snapTo(outside.x, outside.y, outside.z, 0.0F, 0.0F);
				helper.assertTrue(!HullPath.overlaps(storage, ship.getTransform(), cheater.getBoundingBox(), AttachSettings.contactSlack),
					"montage : boîte droite dans la paroi");
				Vec3 inside = new Vec3(4.69, 1.2, 2.5);
				helper.assertTrue(ShipLocalCollider.isFree(storage, AttachFrames.localBox(cheater, inside)), "montage : place occupée à bord");
				send(cheater, ship, ServerShipAttachments.session(cheater).lastClientSeq() + 1, inside, Vec3.ZERO);
				helper.assertTrue(!ShipAttachable.isAttached(cheater), "entré par une ouverture trop petite");
			} finally {
				remove(helper, cheater);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Puits ouvert de 4 × 16 × 4 : un mur au nord, une échelle contre lui ; ancré, tourné de {@code degrees} autour de z. */
	private static ShipEntity shaft(GameTestHelper helper, double degrees) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int y = 0; y < 16; y++) {
			for (int x = 0; x < 4; x++) {
				storage.setBlockState(x, y, 0, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
			storage.setBlockState(3, y, 1, Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.SOUTH));
		}
		storage.setBlockState(0, 0, 3, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(6, 4, 6)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "vaisseau non ajouté");
		ship.setAnchored(true);
		ship.teleportPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotationZ(Math.toRadians(degrees)));
		return ship;
	}

	/** À bord depuis {@code top}, le joueur descend de 10 blocs dans le repère du vaisseau, puis le quitte sans rien toucher ; sa chute vanilla. */
	private static double fallThenLeave(GameTestHelper helper, ServerPlayer player, ShipEntity ship, Vec3 top) {
		helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, top, 0.0F, 0.0F), "montage : attache refusée");
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Vec3 feet = top;
		for (int i = 0; i < 10; i++) {
			feet = feet.add(0.0, -1.0, 0.0);
			send(player, ship, session.lastClientSeq(), feet, new Vec3(0.0, -1.0, 0.0));
		}
		helper.assertValueEqual(session.corrections, 0, "montage : corrections");
		leave(player, ship, feet);
		return player.fallDistance;
	}

	private static void leave(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), -1,
			ship.level().getGameTime(), feet, Vec3.ZERO, 0.0F, 0.0F, 0));
	}

	/**
	 * Dix blocs de chute dans les limites d'un grand vaisseau, puis rendu au monde avant de toucher la roche : la chute continue, elle ne
	 * repart pas de zéro. Rien, en revanche, pour qui n'est pas tombé : en jetpack, le long d'une échelle, ou vers le haut du monde (vaisseau
	 * retourné).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void aFallBegunAboardIsNotForgotten(GameTestHelper helper) {
		ShipEntity ship = shaft(helper, 0.0);
		ServerPlayer falling = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer flying = flyer(helper);
		ServerPlayer climbing = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(3, () -> {
			try {
				Vec3 top = new Vec3(1.5, 13.0, 2.5);
				double fallen = fallThenLeave(helper, falling, ship, top);
				helper.assertTrue(Math.abs(fallen - 10.0) < 0.01, "chute de 10 blocs à bord, rendue au monde à " + fallen);
				helper.assertValueEqual(fallThenLeave(helper, flying, ship, top), 0.0, "chute en jetpack");
				helper.assertValueEqual(fallThenLeave(helper, climbing, ship, new Vec3(3.5, 13.0, 1.6)), 0.0, "chute le long d'une échelle");
			} finally {
				remove(helper, falling, flying, climbing);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Vaisseau retourné : ce qui est tomber pour lui est monter pour le monde. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void aFallInAnUpsideDownShipIsNotAFallInTheWorld(GameTestHelper helper) {
		ShipEntity ship = shaft(helper, 180.0);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(3, () -> {
			try {
				helper.assertValueEqual(fallThenLeave(helper, player, ship, new Vec3(1.5, 13.0, 2.5)), 0.0, "chute vers le haut");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Le vaisseau monte d'un demi-bloc par tick, le joueur y descend d'autant : immobile dans le monde, il n'y est pas tombé. Le vaisseau
	 * descend d'un demi-bloc par tick et le joueur ne bouge pas à bord, en l'air : il n'est pas tombé non plus.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void aMovingShipDoesNotMakeAFall(GameTestHelper helper) {
		ShipEntity ship = shaft(helper, 0.0);
		ServerPlayer hovering = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer carried = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 top = new Vec3(1.5, 13.0, 2.5);
		for (int tick = 0; tick <= 12; tick++) {
			int step = tick;
			helper.runAfterDelay(3 + tick, () -> {
				if (step == 0) {
					helper.assertTrue(ServerShipAttachments.serverAttach(hovering, ship, top, 0.0F, 0.0F), "montage : attache refusée");
				} else if (step <= 6) {
					ShipTransform pose = ship.getTransform();
					ship.setPose(new Vector3d(pose.position()).add(0.0, 0.5, 0.0), pose.rotation());
					send(hovering, ship, ServerShipAttachments.session(hovering).lastClientSeq(), top.add(0.0, -0.5 * step, 0.0), new Vec3(0.0, -0.5, 0.0));
				}
				if (step == 6) {
					double y = hovering.getY();
					leave(hovering, ship, top.add(0.0, -3.0, 0.0));
					helper.assertTrue(hovering.fallDistance < 0.6, "vaisseau qui monte : chute de " + hovering.fallDistance + " (y " + y + ")");
					helper.assertTrue(ServerShipAttachments.serverAttach(carried, ship, top, 0.0F, 0.0F), "montage : attache refusée");
				} else if (step > 6) {
					ShipTransform pose = ship.getTransform();
					ship.setPose(new Vector3d(pose.position()).add(0.0, -0.5, 0.0), pose.rotation());
					send(carried, ship, ServerShipAttachments.session(carried).lastClientSeq(), top, Vec3.ZERO);
				}
				if (step == 12) {
					leave(carried, ship, top);
					remove(helper, hovering, carried);
					ship.discard();
					helper.assertValueEqual(carried.fallDistance, 0.0, "vaisseau qui descend : chute");
					helper.succeed();
				}
			});
		}
	}

	/** À bord, descendre une échelle n'est pas tomber : aucun dégât en arrivant en bas. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void climbingDownALadderAboardDoesNotHurt(GameTestHelper helper) {
		ShipEntity ship = shaft(helper, 0.0);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(3, () -> {
			try {
				Vec3 feet = new Vec3(3.5, 13.0, 1.6);
				helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "montage : attache refusée");
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				for (int i = 0; i < 12; i++) {
					feet = feet.add(0.0, -1.0, 0.0);
					ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq(), session.serverSeq(), ship.getId(),
						ship.level().getGameTime(), feet, new Vec3(0.0, -0.15, 0.0), 0.0F, 0.0F, i == 11 ? ShipLocalMovePayload.ON_GROUND : 0));
				}
				helper.assertValueEqual(session.corrections, 0, "montage : corrections");
				helper.assertValueEqual(player.getHealth(), player.getMaxHealth(), "vie en bas de l'échelle");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Le long du flanc d'un vaisseau penché de 20°, le joueur le quitte : redressé au même œil, ses pieds seraient de 0,5 bloc dans la coque.
	 * Le serveur le pose à côté, libre au critère de l'écrasement, et aucun tick d'écrasement ne suit.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void aPlayerLeavingAlongAFlankIsNotCrushed(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 2, 7, 3)) {
			storage.setBlockState(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(5, 4, 6)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "vaisseau non ajouté");
		ship.setAnchored(true);
		ship.teleportPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotationZ(Math.toRadians(20.0)));
		ServerPlayer player = flyer(helper);
		Vec3 feet = new Vec3(3.31, 3.0, 2.0);
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(claim(player, ship, feet) || ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "montage : attache refusée");
			AABB atEye = AttachFrames.box(player.getBbWidth(), player.getBbHeight(),
				AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight()));
			helper.assertTrue(!ShipLocalCollider.isFree(storage, ship.getTransform().toLocalAabb(atEye)), "montage : pieds hors de la coque");
			leave(player, ship, feet);
			helper.assertTrue(!ShipAttachable.isAttached(player), "encore à bord");
			helper.assertTrue(ShipLocalCollider.isFree(storage, ship.getTransform().toLocalAabb(player.getBoundingBox())), "redressé dans la coque");
			helper.assertTrue(ship.getTransform().toLocal(player.getBoundingBox().getCenter()).x > 3.0, "de l'autre côté de la coque");
		});
		helper.runAfterDelay(30, () -> {
			int crushed = ServerShipAttachments.session(player).hullCrushTicks;
			remove(helper, player);
			ship.discard();
			helper.assertValueEqual(crushed, 0, "ticks d'écrasement");
			helper.succeed();
		});
	}

	/** Une créature poussée au sol contre une coque penchée en surplomb avance le long d'elle, sans entrer dans la coque ni dans la roche. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void aMobWalksAlongAnOverhangingHull(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(1, 2, 1, 14, 2, 14)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 0, 5, 11)) {
			storage.setBlockState(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(9, 4, 2)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "vaisseau non ajouté");
		ship.setAnchored(true);
		Quaterniond rotation = new Quaterniond().rotationZ(Math.toRadians(20.0));
		ShipTransform turned = new ShipTransform(ship.getTransform().position(), rotation, ship.getTransform().centerOfMass());
		// Bas de la coque juste au-dessus de la roche, sa face penchée vers l'ouest au-dessus de la créature.
		Vec3 offset = helper.absoluteVec(new Vec3(9.0, 3.05, 2.0)).subtract(turned.toWorld(new Vec3(0.0, 0.0, 0.0)));
		ship.teleportPose(new Vector3d(turned.position()).add(offset.x, offset.y, offset.z), rotation);
		ArmorStand stand = helper.spawn(EntityTypes.ARMOR_STAND, new BlockPos(6, 3, 3));
		helper.runAfterDelay(5, () -> {
			double start = stand.getZ();
			double worst = 0.0;
			for (int i = 0; i < 60; i++) {
				stand.move(MoverType.SELF, new Vec3(0.2, -0.08, 0.1));
				worst = Math.max(worst, WorldOverlap.depth(helper.getLevel(), null, stand.getBoundingBox()));
			}
			double along = stand.getZ() - start;
			AABB local = ship.getTransform().toLocalAabb(stand.getBoundingBox()).deflate(1.0E-6);
			boolean free = ShipLocalCollider.isFree(storage, local);
			double x = helper.relativeVec(stand.position()).x;
			ship.discard();
			stand.discard();
			helper.assertTrue(x > 7.0, "montage : la coque n'est pas atteinte (" + x + ")");
			helper.assertTrue(along > 5.9, String.format(Locale.ROOT, "avancé de %.2f bloc le long de la coque en 60 pas de 0,1", along));
			helper.assertTrue(free, "entrée dans la coque");
			helper.assertTrue(worst <= TOLERANCE, "entrée de " + worst + " bloc dans la roche");
			helper.succeed();
		});
	}

	/**
	 * Debout au bord d'un pont penché de 15°, la tête vers la paroi, que le vaisseau approche à 1 m/s : elle le retient à bord, il recule sur
	 * le pont. Jamais détaché, corrigé, blessé, ni placé dans la pierre (sa boîte droite et son corps à la fois : le serveur se contente de
	 * l'un des deux). {@code silent} : son client ne dit rien.
	 */
	private static void pushedAgainstTheRock(GameTestHelper helper, boolean silent) {
		wall(helper, Blocks.STONE);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(5, 0, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 5));
		Vec3 edge = new Vec3(5.95, 1.0, 2.5);
		Quaterniond rotation = new Quaterniond().rotationZ(Math.toRadians(-15.0));
		ShipTransform turned = new ShipTransform(ship.getTransform().position(), rotation, ship.getTransform().centerOfMass());
		Vec3 offset = helper.absoluteVec(new Vec3(WALL_X - 1.0, 5.0, 7.5)).subtract(AttachFrames.eyeWorld(turned, edge, EYE));
		ship.teleportPose(new Vector3d(turned.position()).add(offset.x, offset.y, offset.z), rotation);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		AboardClientSim[] client = {null};
		double[] worst = {0.0};
		int[] before = {0, 0};
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, edge, 0.0F, 0.0F), "montage : attache refusée");
			client[0] = silent ? null : new AboardClientSim(helper, player, 3.0);
		});
		helper.runAfterDelay(12, () -> {
			helper.assertTrue(ShipAttachable.isAttached(player), "montage : pas à bord");
			before[0] = session.forcedDetaches;
			before[1] = session.corrections;
		});
		helper.onEachTick(() -> {
			long tick = helper.getTick();
			if (tick > 12 && tick <= 60) {
				ship.setVelocity(new Vector3d(1.0, 0.0, 0.0));
			}
			if (client[0] != null && !player.hasDisconnected()) {
				client[0].tick();
			}
			ShipAttachment attachment = ShipAttachable.of(player);
			if (attachment != null && attachment.lastPlacedPose != null && attachment.lastPlacedFeet != null) {
				double body = WorldOverlap.depth(helper.getLevel(), attachment.lastPlacedPose, AttachFrames.localBox(player, attachment.lastPlacedFeet));
				worst[0] = Math.max(worst[0], Math.min(body, WorldOverlap.depth(helper.getLevel(), null, player.getBoundingBox())));
			}
		});
		helper.runAfterDelay(62, () -> {
			try {
				ShipAttachment attachment = ShipAttachable.of(player);
				String state = String.format(Locale.ROOT, "attaché %s, détaché %d fois (%s), corrigé %d fois, étouffé %d ticks, vie %.1f, dans la pierre de %.4f",
					attachment == null ? "non" : attachment.lastPlacedFeet, session.forcedDetaches - before[0], session.lastForcedReason,
					session.corrections - before[1], session.hullCrushTicks, player.getHealth(), worst[0]);
				helper.assertTrue(attachment != null && session.forcedDetaches == before[0], "rendu au monde ; " + state);
				helper.assertTrue(attachment.lastPlacedFeet.x < edge.x - 0.2, "montage : pas repoussé ; " + state);
				helper.assertTrue(worst[0] <= TOLERANCE, "placé dans la pierre ; " + state);
				helper.assertTrue(session.corrections == before[1] && session.hullCrushTicks == 0 && player.getHealth() >= 20.0F,
					"joueur honnête corrigé ou blessé ; " + state);
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void aPlayerPushedAgainstTheRockStaysAboard(GameTestHelper helper) {
		pushedAgainstTheRock(helper, false);
	}

	/** Le même, client muet : le serveur le retient seul. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void aSilentPlayerPushedAgainstTheRockStaysAboard(GameTestHelper helper) {
		pushedAgainstTheRock(helper, true);
	}

	/**
	 * Sur un pont qui passe sous la paroi à 1 m/s, une cloison derrière lui : retenu tant qu'il a la place, puis pris entre les deux, sans
	 * issue. Rendu au monde devant la paroi, le vaisseau l'écrase et le blesse ; il ne passe jamais derrière.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 180)
	public void aPlayerSqueezedBetweenABulkheadAndTheRockIsHurt(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(WALL_X, 2, 3, WALL_X + 1, 7, 12)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(7, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 3, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 1, 5));
		Vec3 corner = helper.absoluteVec(new Vec3(5.0, 0.95, 5.0));
		Vec3 offset = corner.subtract(ship.getTransform().toWorld(Vec3.ZERO));
		ship.teleportPose(new Vector3d(ship.getTransform().position()).add(offset.x, offset.y, offset.z), new Quaterniond());
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		AboardClientSim[] client = {null};
		int[] aboard = {0};
		double wall = helper.absoluteVec(new Vec3(WALL_X, 0.0, 0.0)).x;
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, new Vec3(3.0, 1.0, 2.5), 0.0F, 0.0F), "montage : attache refusée");
			client[0] = new AboardClientSim(helper, player, 3.0);
		});
		helper.onEachTick(() -> {
			if (helper.getTick() > 12 && helper.getTick() <= 160) {
				ship.setVelocity(new Vector3d(1.0, 0.0, 0.0));
			}
			if (client[0] != null && !player.hasDisconnected()) {
				client[0].tick();
				helper.assertTrue(player.getEyePosition().x < wall, "passé derrière la paroi");
				if (ShipAttachable.isAttached(player)) {
					aboard[0] = (int) helper.getTick();
				}
			}
		});
		helper.runAfterDelay(162, () -> {
			try {
				String state = String.format(Locale.ROOT, "à bord jusqu'au tick %d, détaché %d fois (%s), étouffé %d ticks, vie %.1f, vaisseau avancé de %.2f",
					aboard[0], session.forcedDetaches, session.lastForcedReason, session.hullCrushTicks, player.getHealth(),
					ship.getTransform().toWorld(Vec3.ZERO).x - corner.x);
				SpaceCraft.LOGGER.info("[TerrainTraversal] pris entre une cloison et la paroi : {}", state);
				helper.assertTrue(aboard[0] > 40, "pas retenu à bord tant qu'il avait la place ; " + state);
				helper.assertTrue(!ShipAttachable.isAttached(player), "toujours à bord ; " + state);
				helper.assertTrue(session.hullCrushTicks > 0 && player.getHealth() < 20.0F, "écrasé sans dégâts ; " + state);
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Hors vaisseau : une entité tombe sur une coque penchée de 45° contre un mur. Le déplacement dévié par la coque est encore jugé contre
	 * le monde : elle ne glisse pas dans la pierre.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true)
	public void slidingOnATiltedHullStopsAtTheWall(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 0, 3)) {
			storage.setBlockState(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(1, 3, 6)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "vaisseau non ajouté");
		ship.setAnchored(true);
		// Pente vers l'est (−45° autour de z), son bas contre la paroi.
		Quaterniond rotation = new Quaterniond().rotationZ(Math.toRadians(-45.0));
		ShipTransform turned = new ShipTransform(ship.getTransform().position(), rotation, ship.getTransform().centerOfMass());
		Vec3 offset = helper.absoluteVec(new Vec3(WALL_X, 3.0, 8.0)).subtract(turned.toWorld(new Vec3(8.0, 1.0, 2.0)));
		ship.teleportPose(new Vector3d(turned.position()).add(offset.x, offset.y, offset.z), rotation);
		wall(helper, Blocks.STONE);
		ArmorStand stand = helper.spawn(EntityTypes.ARMOR_STAND, new BlockPos(6, 7, 8));
		stand.setNoGravity(true);
		helper.runAfterDelay(3, () -> {
			double worst = 0.0;
			double travelled = stand.getY();
			for (int i = 0; i < 60; i++) {
				stand.move(MoverType.SELF, new Vec3(0.0, -0.4, 0.0));
				worst = Math.max(worst, WorldOverlap.depth(helper.getLevel(), null, stand.getBoundingBox()));
			}
			travelled -= stand.getY();
			AABB box = stand.getBoundingBox();
			ship.discard();
			stand.discard();
			helper.assertTrue(travelled > 1.0, "montage : l'entité n'a pas glissé (" + travelled + ")");
			helper.assertTrue(worst <= TOLERANCE, String.format(Locale.ROOT, "entité glissée de %.2f bloc dans la pierre (boîte %s)", worst, box));
			helper.succeed();
		});
	}
}
