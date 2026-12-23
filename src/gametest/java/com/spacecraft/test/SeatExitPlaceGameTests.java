package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Place de sortie d'un poste (rapport du joueur : « coincé dans les blocs de ton vaisseau, tu suffoques ») : jamais dans un bloc du
 * monde ni dans la coque d'un autre vaisseau, jamais de l'autre côté d'un tel obstacle ; faute de place libre, la touche Maj laisse
 * le joueur assis (repli sûr), à bord comme sur une grille du monde. Joueur de test en survie, côté serveur seul ; le client réel est
 * couvert par {@code SeatExitPlaceClientGameTest}.
 */
public class SeatExitPlaceGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;
	private static final BlockPos SEAT = new BlockPos(1, 1, 1);
	/** Case à droite du siège tourné vers le nord (l'est) : la première place libre quand l'avant est pris. */
	private static final BlockPos RIGHT = new BlockPos(2, 1, 1);
	/** Siège de la cabine fermée de {@link #overturned}. */
	private static final BlockPos CABIN_SEAT = new BlockPos(2, 1, 2);

	/** Pont 3 × 3 et siège de pilotage au centre, tourné vers le nord. */
	private static ShipBlockStorage deck() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		storage.setBlockState(SEAT, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		return storage;
	}

	/** Colonne de blindage de deux blocs : un autre vaisseau posé à une place de sortie. */
	private static ShipBlockStorage plug() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(0, 1, 0), TopologyTests.armor());
		return storage;
	}

	private static void remove(GameTestHelper helper, ServerPlayer player) {
		player.disconnect();
		helper.getLevel().getServer().getPlayerList().remove(player);
	}

	private static String state(GameTestHelper helper, ServerPlayer player, ShipEntity ship, ShipEntity other) {
		ShipAttachment attachment = ShipAttachable.of(player);
		return String.format(Locale.ROOT, "assis %s, attaché %s, pieds locaux %s, monde %s, boîte libre : monde %s, autre vaisseau %s ; vie %.1f",
			player.isPassenger(), attachment != null ? "au vaisseau " + attachment.shipId : "non", attachment != null ? attachment.feet : null,
			player.position(), worldFree(helper, player), other == null ? "-" : String.valueOf(freeOf(player, other)), player.getHealth());
	}

	private static boolean worldFree(GameTestHelper helper, ServerPlayer player) {
		return helper.getLevel().noBlockCollision(null, player.getBoundingBox().deflate(1.0e-4));
	}

	private static boolean freeOf(ServerPlayer player, ShipEntity ship) {
		AABB box = player.getBoundingBox().deflate(1.0e-4);
		return ShipLocalCollider.isFree(ship.getStorage(), ship.getTransform().toLocalAabb(box));
	}

	/**
	 * Touche Maj tenue ou relâchée, avec la posture d'un vrai joueur (accroupi, puis debout) : le joueur de test n'a pas de client,
	 * vanilla ne met pas la sienne à jour. À bord d'un vaisseau penché, se relever déplace sa boîte monde, ancrée à l'œil.
	 */
	private static void shift(ServerPlayer player, boolean down) {
		player.setShiftKeyDown(down);
		player.setPose(down ? Pose.CROUCHING : Pose.STANDING);
	}

	/** Tourne le vaisseau de {@code rotation}, son point local {@code local} amené au point {@code relative} de la zone de test. */
	private static void turn(GameTestHelper helper, ShipEntity ship, Quaterniond rotation, Vec3 local, Vec3 relative) {
		ShipTransform pose = ship.getTransform();
		Vec3 world = helper.absoluteVec(relative);
		Vector3d arm = rotation.transform(new Vector3d(local.x, local.y, local.z).sub(pose.centerOfMass()));
		ship.setPose(new Vector3d(world.x, world.y, world.z).sub(arm), rotation);
	}

	/** Le joueur est-il attaché au vaisseau {@code ship}, pieds dans la case locale {@code cell} ? */
	private static boolean standsAt(ServerPlayer player, ShipEntity ship, BlockPos cell) {
		ShipAttachment attachment = ShipAttachable.of(player);
		return attachment != null && attachment.shipId == ship.getId() && BlockPos.containing(attachment.feet).equals(cell);
	}

	/**
	 * Un bloc du monde occupe la case devant le siège (navette garée contre un mur) : par Maj, le pilote ne sort ni dans ce bloc, ni
	 * deux cases devant (de l'autre côté du mur), mais à la première place libre suivante, à droite du siège, sur son pont.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void seatExitAvoidsAWorldBlock(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(2, 2, 3));
		// Cases locales (1, 1, 0) et (1, 2, 0), devant le siège.
		helper.setBlock(new BlockPos(3, 3, 3), Blocks.STONE);
		helper.setBlock(new BlockPos(3, 4, 3), Blocks.STONE);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(ship.trySeat(player, SEAT) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir");
			helper.runAfterDelay(5, () -> player.setShiftKeyDown(true));
			helper.runAfterDelay(9, () -> {
				try {
					String state = state(helper, player, ship, null);
					SpaceCraft.LOGGER.info("[SeatExitPlace] bloc du monde devant le siège : {}", state);
					helper.assertTrue(!player.isPassenger(), "pas descendu : " + state);
					helper.assertTrue(worldFree(helper, player), "sorti dans un bloc du monde : " + state);
					helper.assertTrue(standsAt(player, ship, RIGHT), "attendu à droite du siège " + RIGHT.toShortString() + " : " + state);
					helper.assertTrue(player.getHealth() == player.getMaxHealth(), "blessé : " + state);
				} finally {
					remove(helper, player);
					ship.discard();
				}
				helper.succeed();
			});
		});
	}

	/**
	 * Un autre vaisseau occupe la case devant le siège (navette collée à une coque) : levé d'office ({@code stopRiding}), le pilote ne
	 * sort pas dans cette coque mais à droite du siège, attaché à son vaisseau.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void seatExitAvoidsAnotherShip(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(2, 2, 3));
		ShipEntity other = TopologyTests.spawn(helper, plug(), new BlockPos(3, 3, 3));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(ship.trySeat(player, SEAT) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir");
			helper.runAfterDelay(5, player::stopRiding);
			helper.runAfterDelay(8, () -> {
				try {
					String state = state(helper, player, ship, other);
					SpaceCraft.LOGGER.info("[SeatExitPlace] autre vaisseau devant le siège : {}", state);
					helper.assertTrue(freeOf(player, other), "sorti dans la coque de l'autre vaisseau : " + state);
					helper.assertTrue(standsAt(player, ship, RIGHT), "attendu à droite du siège " + RIGHT.toShortString() + " : " + state);
				} finally {
					remove(helper, player);
					ship.discard();
					other.discard();
				}
				helper.succeed();
			});
		});
	}

	/**
	 * Aucune place libre : siège dans une alvéole d'une case (siège et tête) au cœur d'un pavé plein de 7 × 9 × 7, et un autre
	 * vaisseau posé sur le toit, au-dessus de la colonne de sortie. Maj tenue, le pilote reste assis. L'autre vaisseau parti, il sort
	 * sur le toit. Zone à ciel ouvert ({@code skyAccess}) : le pavé dépasse la zone de 8 de haut, dont le plafond de barrières
	 * couperait sinon le trajet du siège au toit (une place derrière un bloc du monde est refusée, à raison).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void shiftKeepsThePilotSeatedWithoutAFreePlace(GameTestHelper helper) {
		BlockPos seat = new BlockPos(3, 4, 3);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(6, 8, 6), TopologyTests.armor());
		storage.setBlockState(seat, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		storage.setBlockState(seat.above(), Blocks.AIR.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 1, 4));
		// Sur le toit (y local 9), au-dessus du siège.
		ShipEntity other = TopologyTests.spawn(helper, plug(), new BlockPos(4 + 3, 1 + 9, 4 + 3));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		boolean[] failed = {false};
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(ship.trySeat(player, seat) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir");
			helper.runAfterDelay(5, () -> player.setShiftKeyDown(true));
			helper.runAfterDelay(10, () -> {
				String state = state(helper, player, ship, other);
				SpaceCraft.LOGGER.info("[SeatExitPlace] aucune place libre, Maj tenue : {}", state);
				if (player.getVehicle() != ship) {
					failed[0] = true;
					remove(helper, player);
					ship.discard();
					other.discard();
					helper.assertTrue(false, "levé sans place libre : " + state);
				}
				other.discard();
			});
			helper.runAfterDelay(16, () -> {
				if (failed[0]) {
					return;
				}
				try {
					String state = state(helper, player, ship, null);
					SpaceCraft.LOGGER.info("[SeatExitPlace] toit dégagé, Maj tenue : {}", state);
					helper.assertTrue(standsAt(player, ship, new BlockPos(3, 9, 3)), "attendu sur le toit, au-dessus du siège : " + state);
				} finally {
					remove(helper, player);
					ship.discard();
				}
				helper.succeed();
			});
		});
	}

	/**
	 * Siège entre quatre parois de son vaisseau (la place « deux cases devant » prise elle aussi), un bloc du monde dans la case de
	 * la tête (navette glissée sous un plafond bas d'un bloc) : la case au-dessus de ce bloc est libre, mais le bloc la sépare du
	 * siège. Maj tenue, le pilote reste assis : il ne passe pas à travers le plafond (un bloc que son corps recoupe n'est pas tenu
	 * pour traversable). Le bloc retiré, il sort au-dessus du siège.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void seatExitDoesNotCrossABlockOverTheSeat(GameTestHelper helper) {
		ShipBlockStorage storage = deck();
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(0, 1, 0), new BlockPos(2, 2, 2))) {
			if (pos.getX() != SEAT.getX() || pos.getZ() != SEAT.getZ()) {
				storage.setBlockState(pos.immutable(), TopologyTests.armor());
			}
		}
		// Deux cases devant le siège : seconde place d'un siège de pilotage, prise par la coque.
		TopologyTests.box(storage, new BlockPos(1, 1, -1), new BlockPos(1, 2, -1), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 3));
		// Case locale (1, 2, 1) : celle de la tête du pilote.
		BlockPos ceiling = new BlockPos(2 + 1, 2 + 2, 3 + 1);
		helper.setBlock(ceiling, Blocks.STONE);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		boolean[] failed = {false};
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(ship.trySeat(player, SEAT) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir");
			helper.runAfterDelay(5, () -> player.setShiftKeyDown(true));
			helper.runAfterDelay(10, () -> {
				String state = state(helper, player, ship, null);
				SpaceCraft.LOGGER.info("[SeatExitPlace] bloc du monde sur la tête, Maj tenue : {}", state);
				if (player.getVehicle() != ship) {
					failed[0] = true;
					remove(helper, player);
					ship.discard();
					helper.assertTrue(false, "levé malgré le bloc sur sa tête : " + state);
				}
				helper.setBlock(ceiling, Blocks.AIR);
			});
			helper.runAfterDelay(20, () -> {
				if (failed[0]) {
					return;
				}
				try {
					String state = state(helper, player, ship, null);
					SpaceCraft.LOGGER.info("[SeatExitPlace] bloc retiré, Maj tenue : {}", state);
					helper.assertTrue(standsAt(player, ship, SEAT.above()), "attendu au-dessus du siège : " + state);
				} finally {
					remove(helper, player);
					ship.discard();
				}
				helper.succeed();
			});
		});
	}

	/** Navette à l'envers, son toit d'un bloc posé sur le sol (dessus de la pierre : y 2), cabine fermée de deux cases de haut. */
	private static ShipEntity overturned(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(4, 3, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(1, 1, 1), new BlockPos(3, 2, 3), Blocks.AIR.defaultBlockState());
		storage.setBlockState(CABIN_SEAT, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(0, 1, 0), new BlockPos(7, 1, 7))) {
			helper.setBlock(pos.immutable(), Blocks.STONE);
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 3, 1));
		turn(helper, ship, new Quaterniond().rotationZ(Math.PI), new Vec3(2.5, 4.0, 2.5), new Vec3(3.5, 2.02, 3.5));
		return ship;
	}

	/**
	 * Navette à l'envers posée sur son toit, joueur que le serveur contrôle (multijoueur, survie) : dans la cabine basse, sa boîte
	 * monde mordrait le sol à travers le toit, et le contrôle de fin de tick le détacherait dans la coque, écrasé, dès qu'il se relève.
	 * Maj tenue, il reste assis, indemne. La navette soulevée, il descend dans la cabine et y tient, Maj relâchée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void overturnedCabinKeepsAControlledPilotSeatedAndSafe(GameTestHelper helper) {
		ShipEntity ship = overturned(helper);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		boolean[] failed = {false};
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(ship.trySeat(player, CABIN_SEAT) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir");
			helper.runAfterDelay(5, () -> shift(player, true));
			helper.runAfterDelay(12, () -> shift(player, false));
			helper.runAfterDelay(40, () -> {
				String state = state(helper, player, ship, null);
				SpaceCraft.LOGGER.info("[SeatExitPlace] à l'envers au sol, joueur contrôlé : {}", state);
				if (player.getVehicle() != ship || player.getHealth() < player.getMaxHealth()) {
					failed[0] = true;
					remove(helper, player);
					ship.discard();
					helper.assertTrue(false, "attendu assis et indemne : " + state);
				}
				turn(helper, ship, new Quaterniond().rotationZ(Math.PI), new Vec3(2.5, 4.0, 2.5), new Vec3(3.5, 3.5, 3.5));
				shift(player, true);
			});
			helper.runAfterDelay(50, () -> {
				if (!failed[0]) {
					shift(player, false);
				}
			});
			helper.runAfterDelay(80, () -> {
				if (failed[0]) {
					return;
				}
				try {
					String state = state(helper, player, ship, null);
					SpaceCraft.LOGGER.info("[SeatExitPlace] à l'envers, soulevé du sol : {}", state);
					helper.assertTrue(standsAt(player, ship, CABIN_SEAT.north()), "attendu dans la cabine, devant le siège : " + state);
					helper.assertTrue(player.getHealth() == player.getMaxHealth(), "blessé : " + state);
				} finally {
					remove(helper, player);
					ship.discard();
				}
				helper.succeed();
			});
		});
	}

	/**
	 * Même navette, joueur dont le serveur ne contrôle pas les déplacements (ici en créatif ; le solo suit la même règle) : rien ne le
	 * détache à bord, il descend dans sa cabine libre et y tient, Maj relâchée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void overturnedCabinLetsAnUncheckedPilotStandUp(GameTestHelper helper) {
		ShipEntity ship = overturned(helper);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 7, 3));
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(ship.trySeat(player, CABIN_SEAT) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir");
			helper.runAfterDelay(5, () -> shift(player, true));
			helper.runAfterDelay(12, () -> shift(player, false));
			helper.runAfterDelay(45, () -> {
				try {
					String state = state(helper, player, ship, null);
					SpaceCraft.LOGGER.info("[SeatExitPlace] à l'envers au sol, joueur non contrôlé : {}", state);
					helper.assertTrue(standsAt(player, ship, CABIN_SEAT.north()), "attendu dans la cabine, devant le siège : " + state);
				} finally {
					remove(helper, player);
					ship.discard();
				}
				helper.succeed();
			});
		});
	}

	/**
	 * Pont ouvert à l'envers, un bloc au-dessus du toit d'un bloc d'une base : le corps du pilote tiendrait devant le siège, mais ses
	 * pieds monde seraient sous ce toit, dans la base, où il tomberait en quittant le pont. Maj tenue, il reste assis.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void overturnedDeckDoesNotDropThePilotIntoABase(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(0, 1, 0), new BlockPos(7, 1, 7))) {
			helper.setBlock(pos.immutable(), Blocks.STONE);
		}
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(2, 4, 2));
		// Toit de la base (dessus : y 2) à deux blocs du bas de la case du siège.
		turn(helper, ship, new Quaterniond().rotationZ(Math.PI), new Vec3(1.5, 3.0, 1.5), new Vec3(3.5, 2.02, 3.5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(ship.trySeat(player, SEAT) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir");
			helper.runAfterDelay(5, () -> shift(player, true));
			helper.runAfterDelay(12, () -> {
				try {
					String state = state(helper, player, ship, null);
					SpaceCraft.LOGGER.info("[SeatExitPlace] pont à l'envers sur un toit : {}", state);
					helper.assertTrue(player.getVehicle() == ship, "levé, pieds dans la base : " + state);
				} finally {
					remove(helper, player);
					ship.discard();
				}
				helper.succeed();
			});
		});
	}

	/**
	 * Vaisseau couché sur le flanc, le dessus de son siège contre un mur d'un bloc : aucune place n'est libre devant ce mur, et celle
	 * au-dessus du siège est dans le mur. Maj tenue, le pilote reste assis : il ne ressort pas derrière le mur (dans la base). Le mur
	 * retiré, il descend devant son siège.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void seatExitDoesNotCrossAWallAboveATiltedSeat(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(1, 2, 2));
		// Haut du vaisseau vers +X ; dessus de la case du siège (y local 2) à deux centièmes du mur, en x = 4.
		turn(helper, ship, new Quaterniond().rotationZ(-Math.PI / 2.0), new Vec3(1.5, 2.0, 1.5), new Vec3(3.98, 3.5, 3.5));
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(4, 0, 0), new BlockPos(4, 7, 7))) {
			helper.setBlock(pos.immutable(), Blocks.STONE);
		}
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		boolean[] failed = {false};
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(ship.trySeat(player, SEAT) == InteractionResult.SUCCESS, "montage : le pilote doit s'asseoir");
			helper.runAfterDelay(5, () -> player.setShiftKeyDown(true));
			helper.runAfterDelay(10, () -> {
				String state = state(helper, player, ship, null);
				SpaceCraft.LOGGER.info("[SeatExitPlace] couché contre un mur, Maj tenue : {}", state);
				if (player.getVehicle() != ship) {
					failed[0] = true;
					remove(helper, player);
					ship.discard();
					helper.assertTrue(false, "levé à travers le mur : " + state);
				}
				for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(4, 0, 0), new BlockPos(4, 7, 7))) {
					helper.setBlock(pos.immutable(), Blocks.AIR);
				}
			});
			helper.runAfterDelay(20, () -> {
				if (failed[0]) {
					return;
				}
				try {
					String state = state(helper, player, ship, null);
					SpaceCraft.LOGGER.info("[SeatExitPlace] mur retiré, Maj tenue : {}", state);
					helper.assertTrue(standsAt(player, ship, SEAT.north()), "attendu devant le siège : " + state);
				} finally {
					remove(helper, player);
					ship.discard();
				}
				helper.succeed();
			});
		});
	}

	/**
	 * Autre monture (wagonnet) : la règle des postes ne la concerne pas, la touche Maj en fait descendre le joueur comme dans
	 * vanilla.
	 */
	@GameTest(maxTicks = 100)
	public void shiftStillLeavesAnotherMount(GameTestHelper helper) {
		Entity cart = helper.spawn(EntityTypes.MINECART, new BlockPos(3, 2, 3));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(player.startRiding(cart, true, false), "montage : le joueur doit monter dans le wagonnet");
			helper.runAfterDelay(5, () -> player.setShiftKeyDown(true));
			helper.runAfterDelay(10, () -> {
				boolean seated = player.isPassenger();
				remove(helper, player);
				cart.discard();
				helper.assertTrue(!seated, "Maj n'a pas fait descendre le joueur du wagonnet");
				helper.succeed();
			});
		});
	}

	/**
	 * Poste de pilotage d'une grille du monde (non assemblée) noyé dans le blindage, toutes ses places de sortie prises : Maj tenue,
	 * le joueur reste assis au lieu de finir dans les cases pleines du poste. Les deux cases à droite du siège dégagées, il descend
	 * et y tient debout.
	 */
	@GameTest(maxTicks = 100)
	public void worldSeatKeepsThePlayerSeatedUntilAPlaceIsFree(GameTestHelper helper) {
		BlockPos seat = new BlockPos(3, 2, 3);
		Cockpits.place(helper, seat, Direction.NORTH);
		Set<BlockPos> cells = new HashSet<>(Cockpits.cells(seat, Direction.NORTH));
		// Blindage tout autour, nez compris : une couche sur chaque face du poste (1 × 2 × 3).
		for (BlockPos pos : BlockPos.betweenClosed(seat.offset(-1, -1, -2), seat.offset(1, 2, 2))) {
			if (!cells.contains(pos)) {
				helper.setBlock(pos.immutable(), TopologyTests.armor());
			}
		}
		BlockPos absolute = helper.absolutePos(seat);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		boolean[] failed = {false};
		helper.runAfterDelay(5, () -> {
			InteractionResult result = WorldSeats.trySeat(player, StaticGridManager.get(helper.getLevel()).contextAt(absolute), absolute);
			helper.assertTrue(result == InteractionResult.SUCCESS && player.getVehicle() instanceof WorldSeatEntity,
				"montage : le joueur doit s'asseoir (" + result + ")");
			helper.runAfterDelay(5, () -> player.setShiftKeyDown(true));
			helper.runAfterDelay(10, () -> {
				String state = state(helper, player, null, null);
				SpaceCraft.LOGGER.info("[SeatExitPlace] poste du monde encastré, Maj tenue : {}", state);
				if (!(player.getVehicle() instanceof WorldSeatEntity)) {
					failed[0] = true;
					remove(helper, player);
					helper.assertTrue(false, "levé sans place libre : " + state);
				}
				helper.setBlock(seat.east(), Blocks.AIR);
				helper.setBlock(seat.east().above(), Blocks.AIR);
			});
			helper.runAfterDelay(20, () -> {
				if (failed[0]) {
					return;
				}
				try {
					String state = state(helper, player, null, null);
					SpaceCraft.LOGGER.info("[SeatExitPlace] poste du monde, place dégagée à droite : {}", state);
					helper.assertTrue(!player.isPassenger(), "pas descendu : " + state);
					helper.assertTrue(worldFree(helper, player), "sorti dans un bloc : " + state);
					helper.assertTrue(player.blockPosition().equals(absolute.east()), "attendu à droite du siège : " + state);
				} finally {
					remove(helper, player);
				}
				helper.succeed();
			});
		});
	}

	/**
	 * Poste de pilotage d'une grille du monde, noyé dans le blindage sauf les deux cases à droite du siège, qu'occupe la coque d'un
	 * vaisseau (construction faite contre un vaisseau garé) : vanilla ne voit pas ce vaisseau et y descendrait le joueur, que le
	 * garde des coques ramènerait à la place de sa monture, dans les cases pleines du poste. Maj tenue, il reste assis ; le vaisseau
	 * parti, il descend à droite du siège.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void worldSeatExitAvoidsAShipHull(GameTestHelper helper) {
		BlockPos seat = new BlockPos(3, 2, 3);
		Cockpits.place(helper, seat, Direction.NORTH);
		Set<BlockPos> cells = new HashSet<>(Cockpits.cells(seat, Direction.NORTH));
		for (BlockPos pos : BlockPos.betweenClosed(seat.offset(-1, -1, -2), seat.offset(1, 2, 2))) {
			if (!cells.contains(pos) && !pos.equals(seat.east()) && !pos.equals(seat.east().above())) {
				helper.setBlock(pos.immutable(), TopologyTests.armor());
			}
		}
		ShipEntity other = TopologyTests.spawn(helper, plug(), seat.east());
		BlockPos absolute = helper.absolutePos(seat);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		boolean[] failed = {false};
		helper.runAfterDelay(5, () -> {
			InteractionResult result = WorldSeats.trySeat(player, StaticGridManager.get(helper.getLevel()).contextAt(absolute), absolute);
			helper.assertTrue(result == InteractionResult.SUCCESS && player.getVehicle() instanceof WorldSeatEntity,
				"montage : le joueur doit s'asseoir (" + result + ")");
			helper.runAfterDelay(5, () -> player.setShiftKeyDown(true));
			helper.runAfterDelay(10, () -> {
				String state = state(helper, player, null, other);
				SpaceCraft.LOGGER.info("[SeatExitPlace] poste du monde contre une coque, Maj tenue : {}", state);
				if (!(player.getVehicle() instanceof WorldSeatEntity)) {
					failed[0] = true;
					remove(helper, player);
					other.discard();
					helper.assertTrue(false, "levé sans place libre : " + state);
				}
				other.discard();
			});
			helper.runAfterDelay(20, () -> {
				if (failed[0]) {
					return;
				}
				try {
					String state = state(helper, player, null, null);
					SpaceCraft.LOGGER.info("[SeatExitPlace] poste du monde, coque partie : {}", state);
					helper.assertTrue(!player.isPassenger(), "pas descendu : " + state);
					helper.assertTrue(worldFree(helper, player), "sorti dans un bloc : " + state);
					helper.assertTrue(player.blockPosition().equals(absolute.east()), "attendu à droite du siège : " + state);
				} finally {
					remove(helper, player);
				}
				helper.succeed();
			});
		});
	}
}
