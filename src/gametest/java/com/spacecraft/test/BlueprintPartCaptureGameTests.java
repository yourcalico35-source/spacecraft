package com.spacecraft.test;

import com.spacecraft.access.AccessRules;
import com.spacecraft.api.BlueprintMarketApi;
import com.spacecraft.blueprint.BlueprintAccess;
import com.spacecraft.blueprint.BlueprintCapture;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintFiles;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintPart;
import com.spacecraft.blueprint.BlueprintPrinter;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.ProtectedBlueprints;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.BlueprintSavePayload;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.joint.CellClearance;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.joint.JointSettings;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Capture des parties mobiles (P9_DESIGN §9.12, {@code BlueprintPartCapture}) : mise au repos des trois articulations et de leurs chaînes, tête
 * rattachée de travers, ce qui est laissé de côté et pourquoi, rien d'autre que des blocs dans le plan, chemins de l'hôte et du joueur distant.
 *
 * <p>Le pont des vaisseaux d'essai commence en (0, 0, 0) : les cases du plan au repos sont celles du vaisseau.
 */
public class BlueprintPartCaptureGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String TALL = "spacecraft-test:empty_48x24x8";
	private static final String NOTE = "message.spacecraft.blueprint.parts.";
	private static final BlockPos ORIGIN = new BlockPos(9, 3, 2);
	private static final int ORANGE = Paint.of(0xD9480F, PaintFinish.STANDARD);

	// --- Aides : vaisseaux ------------------------------------------------------------------------------------------

	private static BlockState facing(Block block, Direction facing) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	/** Pont d'armure de {@code length} × 3 cases ; ce que le test laisse derrière lui est retiré à la fin. */
	private static ShipEntity deck(GameTestHelper helper, int length) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(length - 1, 0, 2), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		discardLater(helper, ship);
		return ship;
	}

	private static void discardLater(GameTestHelper helper, ShipEntity ship) {
		UUID uuid = ship.getUUID();
		TestCleanups.always(helper, () -> {
			if (helper.getLevel().getEntity(uuid) instanceof ShipEntity left) {
				left.discard();
			}
		});
	}

	/** Base {@code state} posée sur {@code ship} et sa tête, complète, dans le même tick. */
	private static ShipEntity addJoint(GameTestHelper helper, ShipEntity ship, BlockPos pos, BlockState state) {
		ship.setBlockState(pos, state);
		return addHead(helper, baseAt(helper, ship, pos));
	}

	private static ShipEntity addJoint(GameTestHelper helper, ShipEntity ship, BlockPos pos, Block block) {
		return addJoint(helper, ship, pos, JointTests.base(block, Direction.UP));
	}

	private static JointBaseBlockEntity baseAt(GameTestHelper helper, ShipEntity ship, BlockPos pos) {
		return TopologyTests.hosted(helper, ship, pos, JointBaseBlockEntity.class);
	}

	private static ShipEntity addHead(GameTestHelper helper, JointBaseBlockEntity base) {
		base.setAutoHead(false);
		helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SPAWNED, "préparation : tête de " + base.kind());
		ShipEntity head = JointTests.requireHead(helper, base);
		discardLater(helper, head);
		return head;
	}

	/** Blocs du bras de {@link #addArm}, tête comprise. */
	private static final int ARM_BLOCKS = 4;

	/** Bras reconnaissable dans tous ses axes : armure peinte devant la tête, projecteur vers l'est à l'est de l'armure, batterie au nord. */
	private static void addArm(ShipEntity head) {
		head.setBlockState(new BlockPos(0, 1, 0), TopologyTests.armor());
		head.setBlockState(new BlockPos(1, 1, 0), facing(ModBlocks.PROJECTOR, Direction.EAST));
		head.setBlockState(new BlockPos(0, 1, -1), ModBlocks.BATTERY.defaultBlockState());
		head.setPaint(new BlockPos(0, 1, 0), ORANGE);
	}

	/** Le bras de {@link #addArm}, au repos au-dessus de la case {@code base} d'une base vers le haut. */
	private static void assertArm(GameTestHelper helper, BlueprintData plan, BlockPos base, String what) {
		helper.assertTrue(atRest(plan, base.above()).getBlock() instanceof JointHeadBlock, what + " : tête, " + atRest(plan, base.above()));
		helper.assertTrue(atRest(plan, base.above(2)).is(ModBlocks.LIGHT_ARMOR_BLOCK), what + " : armure");
		helper.assertValueEqual(atRest(plan, base.offset(1, 2, 0)), facing(ModBlocks.PROJECTOR, Direction.EAST), what + " : projecteur");
		helper.assertTrue(atRest(plan, base.offset(0, 2, -1)).is(ModBlocks.BATTERY), what + " : batterie");
	}

	/** Articulation mise en route vers {@code value} (rad ou blocs). */
	private static void drive(JointBaseBlockEntity base, double value) {
		base.setVelocity(base.definition().maxRate() * 0.8);
		base.setTarget(value);
	}

	private static void assertReached(GameTestHelper helper, JointBaseBlockEntity base) {
		helper.assertTrue(Math.abs(base.value() - base.target()) < 1.0e-9 && base.rate() == 0.0,
			base.kind() + " à " + base.value() + " pour " + base.target() + " (" + base.status() + ")");
	}

	private static void assertLinked(GameTestHelper helper, ShipEntity head) {
		helper.assertTrue(JointTests.clusterJoint(head) != null, "préparation : groupe formé");
	}

	// --- Aides : plans ----------------------------------------------------------------------------------------------

	private static ServerPlayer player(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.uniqueName("plan"));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		return player;
	}

	private static BlueprintCapture.Prepared prepare(GameTestHelper helper, ServerPlayer player, ShipEntity ship) {
		BlueprintCapture.Prepared prepared = BlueprintCapture.prepare(player, ship, "Essai");
		helper.assertTrue(prepared.data() != null, "capture refusée : " + prepared.refusal());
		return prepared;
	}

	private static BlueprintData plan(GameTestHelper helper, ServerPlayer player, ShipEntity ship) {
		return prepare(helper, player, ship).data();
	}

	/** Bloc du plan au repos dans la case {@code cell} de ses axes, quelle que soit sa grille. */
	private static BlockState atRest(BlueprintData plan, BlockPos cell) {
		for (int index = plan.parts().size(); index >= 0; index--) {
			BlockPos local = cell.subtract(plan.restOffset(index));
			if (plan.grid(index).bounds().isInside(local) && !plan.grid(index).getBlockState(local).isAir()) {
				return plan.grid(index).getBlockState(local);
			}
		}
		return Blocks.AIR.defaultBlockState();
	}

	/** Mêmes grilles, cases, peintures et attaches ; les angles à part. */
	static void assertSameBlocks(GameTestHelper helper, BlueprintData expected, BlueprintData actual, String what) {
		helper.assertValueEqual(actual.parts().size(), expected.parts().size(), what + " : parties");
		helper.assertValueEqual(actual.totalBlockCount(), expected.totalBlockCount(), what + " : blocs");
		for (int index = 0; index <= expected.parts().size(); index++) {
			int grid = index;
			helper.assertValueEqual(actual.restOffset(index), expected.restOffset(index), what + " : place de la grille " + index);
			helper.assertValueEqual(actual.grid(index).blockCount(), expected.grid(index).blockCount(), what + " : blocs de la grille " + index);
			expected.grid(index).forEachBlock((x, y, z, state) -> {
				BlockPos cell = new BlockPos(x, y, z);
				helper.assertValueEqual(actual.grid(grid).getBlockState(cell), state, what + " : grille " + grid + ", case " + cell.toShortString());
				helper.assertValueEqual(actual.grid(grid).getPaint(cell), expected.grid(grid).getPaint(cell),
					what + " : peinture de la grille " + grid + ", case " + cell.toShortString());
			});
			if (index > 0) {
				BlueprintPart mine = expected.parts().get(index - 1);
				BlueprintPart theirs = actual.parts().get(index - 1);
				helper.assertTrue(mine.parent() == theirs.parent() && mine.base().equals(theirs.base()) && mine.head().equals(theirs.head()),
					what + " : attaches de la partie " + index);
			}
		}
	}

	/** Les lignes du chat sont exactement celles de ces clés, dans l'ordre. */
	private static void assertNotes(GameTestHelper helper, List<Component> notes, String... keys) {
		List<String> actual = notes.stream().map(note -> note.getContents() instanceof TranslatableContents contents ? contents.getKey() : "?").toList();
		helper.assertValueEqual(actual, List.of(keys).stream().map(key -> NOTE + key).toList(), "lignes du chat");
	}

	/** La ligne « laissées de côté » compte {@code count} parties pour cette raison. */
	private static void assertLeft(GameTestHelper helper, List<Component> notes, String reason, int count) {
		Component left = notes.stream().filter(note -> TestPlayers.hasKey(note, NOTE + "left")).findFirst().orElse(null);
		helper.assertTrue(left != null && TestPlayers.hasKey(left, NOTE + "left." + reason), "raison « " + reason + " » absente : " + notes);
		// Texte non traduit côté serveur : le nombre est le premier argument de la raison.
		Integer found = firstArgument(left, NOTE + "left." + reason);
		helper.assertValueEqual(found, count, "parties laissées de côté pour « " + reason + " »");
	}

	private static Integer firstArgument(Component message, String key) {
		if (message.getContents() instanceof TranslatableContents contents) {
			if (contents.getKey().equals(key)) {
				return contents.getArgs()[0] instanceof Integer count ? count : null;
			}
			for (Object argument : contents.getArgs()) {
				if (argument instanceof Component child && firstArgument(child, key) instanceof Integer count) {
					return count;
				}
			}
		}
		for (Component sibling : message.getSiblings()) {
			if (firstArgument(sibling, key) instanceof Integer count) {
				return count;
			}
		}
		return null;
	}

	// --- Mise au repos ----------------------------------------------------------------------------------------------

	/** Rotor à 37° : le bras est écrit dans l'axe, tel qu'à 0°, et l'angle est gardé à part. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void turnedRotorIsCapturedAtRest(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.ROTOR, Direction.UP, 0);
		discardLater(helper, ship);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity head = addHead(helper, base);
		addArm(head);
		ServerPlayer player = player(helper);
		BlueprintData[] straight = new BlueprintData[1];
		double angle = Math.toRadians(37.0);
		helper.startSequence()
			.thenWaitUntil(() -> assertLinked(helper, head))
			.thenExecute(() -> {
				straight[0] = plan(helper, player, ship);
				assertArm(helper, straight[0], JointTests.SHIP_BASE, "à 0°");
				helper.assertValueEqual(straight[0].parts().getFirst().value(), 0.0, "angle nul");
				drive(base, angle);
			})
			.thenWaitUntil(() -> assertReached(helper, base))
			.thenExecute(() -> {
				double turned = JointTests.worldOf(ship).angleTo(JointTests.worldOf(head));
				helper.assertTrue(Math.abs(turned - angle) < 1.0e-6, "préparation : le bras est tourné de " + Math.toDegrees(turned) + "°");
				BlueprintCapture.Prepared prepared = prepare(helper, player, ship);
				assertSameBlocks(helper, straight[0], prepared.data(), "à 37°");
				assertArm(helper, prepared.data(), JointTests.SHIP_BASE, "à 37°");
				helper.assertTrue(Math.abs(prepared.data().parts().getFirst().value() - angle) < 1.0e-9, "angle gardé");
				helper.assertTrue(prepared.data().anchorFacing() == null, "le projecteur du bras n'est pas l'ancre du plan");
				helper.assertValueEqual(prepared.data().totalBlockCount(), ship.getStorage().blockCount() + ARM_BLOCKS, "blocs du vaisseau et du bras");
				assertNotes(helper, prepared.notes(), "copied_one");
			})
			.thenSucceed();
	}

	/**
	 * Piston sorti de 3 blocs : le bras est écrit piston rentré. Un bras redescendu le long du piston entre alors dans un bloc du vaisseau : il
	 * est copié quand même, et le joueur est prévenu.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 400)
	public void extendedPistonIsCapturedRetracted(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.UP, 0);
		discardLater(helper, ship);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity head = addHead(helper, base);
		addArm(head);
		ServerPlayer player = player(helper);
		BlueprintData[] retracted = new BlueprintData[1];
		helper.startSequence()
			.thenWaitUntil(() -> assertLinked(helper, head))
			.thenExecute(() -> {
				retracted[0] = plan(helper, player, ship);
				drive(base, 3.0);
			})
			.thenWaitUntil(() -> assertReached(helper, base))
			.thenExecute(() -> {
				BlueprintCapture.Prepared prepared = prepare(helper, player, ship);
				assertSameBlocks(helper, retracted[0], prepared.data(), "piston sorti");
				assertArm(helper, prepared.data(), JointTests.SHIP_BASE, "piston sorti");
				helper.assertValueEqual(prepared.data().parts().getFirst().value(), 3.0, "extension gardée");
				assertNotes(helper, prepared.notes(), "copied_one");

				// Rentré, le bas du bras serait dans le petit cargo, à l'est de la base.
				head.setBlockState(new BlockPos(1, 0, 0), TopologyTests.armor());
				head.setBlockState(new BlockPos(1, -1, 0), TopologyTests.armor());
				BlueprintCapture.Prepared folded = prepare(helper, player, ship);
				helper.assertTrue(folded.data().overlapsAtRest(), "chevauchement au repos");
				helper.assertValueEqual(folded.data().totalBlockCount(), prepared.data().totalBlockCount() + 2, "rien n'est retiré du plan");
				assertNotes(helper, folded.notes(), "copied_one", "overlap");
			})
			.thenSucceed();
	}

	/** Charnière pliée de 0,6 rad sur un vaisseau penché : bras à plat, dans les axes du vaisseau. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void foldedHingeOnATiltedShip(GameTestHelper helper) {
		// Sans la case du pont sous la tête, qui l'empêcherait de pivoter.
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.HINGE, Direction.NORTH, 0,
			storage -> storage.setBlockState(new BlockPos(1, 0, 0), Blocks.AIR.defaultBlockState()));
		discardLater(helper, ship);
		ship.setPose(new Vector3d(ship.getTransform().position()).add(4.0, 5.0, 1.0), new Quaterniond().rotateXYZ(0.4, 0.9, -0.3));
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity head = addHead(helper, base);
		head.setBlockState(new BlockPos(0, 0, -1), TopologyTests.armor());
		head.setBlockState(new BlockPos(0, 0, -2), facing(ModBlocks.PROJECTOR, Direction.UP));
		ServerPlayer player = player(helper);
		helper.startSequence()
			.thenWaitUntil(() -> assertLinked(helper, head))
			.thenExecute(() -> drive(base, 0.6))
			.thenWaitUntil(() -> assertReached(helper, base))
			.thenExecute(() -> {
				double turned = JointTests.worldOf(ship).angleTo(JointTests.worldOf(head));
				helper.assertTrue(Math.abs(turned - 0.6) < 1.0e-6, "préparation : le bras est plié de " + turned);
				BlueprintCapture.Prepared prepared = prepare(helper, player, ship);
				BlueprintData plan = prepared.data();
				// Base en (1, 1, 1) vers le nord : le bras file vers le nord, hors du pont.
				helper.assertTrue(atRest(plan, new BlockPos(1, 1, 0)).getBlock() instanceof JointHeadBlock, "tête à plat");
				helper.assertTrue(atRest(plan, new BlockPos(1, 1, -1)).is(ModBlocks.LIGHT_ARMOR_BLOCK), "armure à plat");
				helper.assertValueEqual(atRest(plan, new BlockPos(1, 1, -2)), facing(ModBlocks.PROJECTOR, Direction.UP), "projecteur à plat");
				helper.assertTrue(Math.abs(plan.parts().getFirst().value() - 0.6) < 1.0e-9, "angle gardé");
				assertNotes(helper, prepared.notes(), "copied_one");
			})
			.thenSucceed();
	}

	/**
	 * Rotor, piston et charnière l'un sur l'autre, tous en position : trois parties, parents d'abord, chacune au repos sur la précédente.
	 * Enregistré, relu du disque : le même plan. Viser un bras ne copie que lui et ce qu'il porte. L'impression la
	 * recrée entière, au repos.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 500)
	public void chainSurvivesTheDisk(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.ROTOR, Direction.UP, 0);
		discardLater(helper, ship);
		BlockPos up = new BlockPos(0, 1, 0);
		JointBaseBlockEntity rotor = JointTests.shipBase(helper, ship);
		ShipEntity first = addHead(helper, rotor);
		ShipEntity second = addJoint(helper, first, up, ModBlocks.PISTON);
		ShipEntity third = addJoint(helper, second, up, ModBlocks.HINGE);
		addArm(third);
		JointBaseBlockEntity piston = baseAt(helper, first, up);
		JointBaseBlockEntity hinge = baseAt(helper, second, up);
		ServerPlayer player = player(helper);
		BlueprintData[] rest = new BlueprintData[1];
		helper.startSequence()
			.thenWaitUntil(() -> List.of(first, second, third).forEach(head -> assertLinked(helper, head)))
			.thenExecute(() -> {
				rest[0] = plan(helper, player, ship);
				drive(rotor, 0.65);
				drive(piston, 1.5);
				drive(hinge, 0.4);
			})
			.thenWaitUntil(() -> List.of(rotor, piston, hinge).forEach(base -> assertReached(helper, base)))
			.thenExecute(() -> {
				BlueprintCapture.Prepared prepared = prepare(helper, player, ship);
				BlueprintData plan = prepared.data();
				assertSameBlocks(helper, rest[0], plan, "chaîne en position");
				assertNotes(helper, prepared.notes(), "copied");
				helper.assertValueEqual(plan.parts().stream().map(BlueprintPart::parent).toList(), List.of(0, 1, 2), "parents");
				double[] values = {0.65, 1.5, 0.4};
				for (int i = 0; i < values.length; i++) {
					helper.assertTrue(Math.abs(plan.parts().get(i).value() - values[i]) < 1.0e-9, "valeur " + (i + 1) + " : " + plan.parts().get(i).value());
				}
				// Rotor en (1, 1, 1), piston deux cases plus haut, charnière deux cases encore : le bras est au-dessus.
				helper.assertTrue(atRest(plan, new BlockPos(1, 3, 1)).is(ModBlocks.PISTON), "piston sur la tête du rotor");
				helper.assertTrue(atRest(plan, new BlockPos(1, 5, 1)).is(ModBlocks.HINGE), "charnière sur la tête du piston");
				assertArm(helper, plan, new BlockPos(1, 5, 1), "bras de la charnière");

				BlueprintLibrary library = BlueprintLibrary.get(helper.getLevel().getServer());
				BlueprintCapture.Result saved = BlueprintCapture.capture(player, ship, "Essai");
				helper.assertTrue(saved.success(), "enregistrement : " + saved.message().getString());
				try {
					helper.assertValueEqual(saved.saved().blocks(), plan.totalBlockCount(), "blocs annoncés : tout le plan");
					assertNotes(helper, saved.notes(), "copied");
					library.clearCache();
					BlueprintData read = library.load(saved.saved().id()).orElseThrow();
					assertSameBlocks(helper, plan, read, "relu du disque");
					helper.assertTrue(read.sameAs(plan.withId(read.id())), "relu du disque : même plan, angles compris");
				} finally {
					library.delete(saved.saved().id());
				}

				BlueprintCapture.Prepared arm = prepare(helper, player, first);
				helper.assertValueEqual(arm.data().parts().stream().map(BlueprintPart::parent).toList(), List.of(0, 1), "bras visé : ce qu'il porte");
				helper.assertValueEqual(arm.data().blockCount(), first.getStorage().blockCount(), "bras visé : sa grille");
				helper.assertValueEqual(arm.data().totalBlockCount(), plan.totalBlockCount() - ship.getStorage().blockCount(), "bras visé : pas le vaisseau");

				BlueprintPrinter.Result result = BlueprintPrinter.print(helper.getLevel(), plan, new BlueprintPrinter.Placement(
					helper.absolutePos(new BlockPos(36, 8, 2)), AxisRotation.IDENTITY),
					new BlueprintPrinter.Request(player.getUUID(), player.getScoreboardName(), null, "test", true));
				if (!(result instanceof BlueprintPrinter.Result.Printed printed)) {
					throw helper.assertionException(Component.literal("impression refusée : " + result));
				}
				discardLater(helper, printed.ship());
				printed.parts().forEach(part -> discardLater(helper, part));
				helper.assertValueEqual(printed.parts().size(), 3, "imprimé : trois parties");
				for (int index = 1; index <= 3; index++) {
					ShipEntity part = printed.parts().get(index - 1);
					helper.assertValueEqual(part.getStorage().blockCount(), plan.grid(index).blockCount(), "imprimé : partie " + index);
				}
				ShipEntity head = JointTests.requireHead(helper, baseAt(helper, printed.ship(), JointTests.SHIP_BASE));
				helper.assertTrue(head == printed.parts().getFirst(), "imprimé : la tête du rotor porte la première partie");
			})
			.thenSucceed();
	}

	// --- Tête rattachée de travers ----------------------------------------------------------------------------------

	/** Case de la tête libre de {@link #attachLoose}, dans son vaisseau, face au nord. */
	private static final BlockPos LOOSE_HEAD = new BlockPos(2, 0, 3);

	/**
	 * Rattache à la base vers le haut en {@code pos} une tête libre dont le vaisseau est couché : son nord est en haut, et il est tourné de 100°
	 * autour de l'axe. Armure devant la tête, projecteur vers l'est à son est, batterie au-dessus (axes de ce vaisseau).
	 */
	private static void attachLoose(GameTestHelper helper, ServerPlayer player, ShipEntity ship, BlockPos pos, Block block, JointKind kind,
			Consumer<ShipBlockStorage> extra) {
		ship.setBlockState(pos, JointTests.base(block, Direction.UP));
		JointBaseBlockEntity base = baseAt(helper, ship, pos);
		base.setAutoHead(false);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(LOOSE_HEAD, facing(ModBlocks.jointHead(kind), Direction.NORTH));
		storage.setBlockState(LOOSE_HEAD.north(), TopologyTests.armor());
		storage.setBlockState(LOOSE_HEAD.east(), facing(ModBlocks.PROJECTOR, Direction.EAST));
		storage.setBlockState(LOOSE_HEAD.above(), ModBlocks.BATTERY.defaultBlockState());
		extra.accept(storage);
		ShipEntity loose = TopologyTests.spawn(helper, storage, new BlockPos(30, 10, 2));
		discardLater(helper, loose);
		Quaterniond rotation = new Quaterniond(ship.getTransform().rotation()).rotateY(Math.toRadians(100.0)).rotateX(Math.toRadians(90.0));
		Vector3d headCenter = new Vector3d(LOOSE_HEAD.getX() + 0.5, LOOSE_HEAD.getY() + 0.5, LOOSE_HEAD.getZ() + 0.5);
		Vector3d target = ship.getTransform().localToWorld(pos.getX() + 0.5, pos.getY() + 1.5, pos.getZ() + 0.5, new Vector3d());
		loose.setPose(rotation.transform(new Vector3d(loose.getCenterOfMass()).sub(headCenter)).add(target), rotation);
		helper.assertTrue(JointHeads.attachAligned(base, base.gridContext(), player), "préparation : tête libre rattachée à " + kind);
	}

	/** Bras de {@link #attachLoose} remis dans l'axe le plus proche : tourné d'un quart de tour, ses blocs avec lui. */
	private static void assertStraightened(GameTestHelper helper, BlueprintData plan, BlockPos base, String what) {
		BlockPos head = base.above();
		helper.assertTrue(atRest(plan, head).getBlock() instanceof JointHeadBlock && SEBlock.facing(atRest(plan, head)) == Direction.UP, what + " : tête");
		helper.assertTrue(atRest(plan, head.above()).is(ModBlocks.LIGHT_ARMOR_BLOCK), what + " : armure devant la tête");
		BlockState projector = atRest(plan, head.north());
		helper.assertTrue(projector.is(ModBlocks.PROJECTOR) && SEBlock.facing(projector) == Direction.NORTH
			&& FacingRollBlock.orientation(projector).up() == Direction.EAST, what + " : projecteur, tourné avec le bras : " + projector);
		helper.assertTrue(atRest(plan, head.east()).is(ModBlocks.BATTERY), what + " : batterie");
	}

	/**
	 * Têtes rattachées à 100° de leurs axes, vaisseau penché : le bras revient au quart de tour le plus proche. Les 10° restants sont dans
	 * l'angle du rotor ; ceux de la charnière sont signalés. Un bras à porte haute, qu'il faudrait coucher, est laissé de côté.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 40)
	public void looseHeadIsStraightened(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 13);
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, 6.0, 1.0), new Quaterniond().rotateXYZ(0.2, 0.3, 0.1));
		ServerPlayer player = player(helper);
		helper.runAfterDelay(2, () -> {
			BlockPos rotor = new BlockPos(1, 1, 1);
			attachLoose(helper, player, ship, rotor, ModBlocks.ROTOR, JointKind.ROTOR, storage -> {
			});
			BlueprintCapture.Prepared turned = prepare(helper, player, ship);
			assertStraightened(helper, turned.data(), rotor, "rotor");
			helper.assertTrue(Math.abs(turned.data().parts().getFirst().value() - Math.toRadians(10.0)) < 1.0e-6,
				"reste dans l'angle du rotor : " + Math.toDegrees(turned.data().parts().getFirst().value()));
			assertNotes(helper, turned.notes(), "copied_one");

			BlockPos piston = new BlockPos(6, 1, 1);
			attachLoose(helper, player, ship, piston, ModBlocks.PISTON, JointKind.PISTON, storage -> {
			});
			BlueprintCapture.Prepared askew = prepare(helper, player, ship);
			assertStraightened(helper, askew.data(), piston, "piston");
			assertNotes(helper, askew.notes(), "copied", "tilted");

			attachLoose(helper, player, ship, new BlockPos(11, 1, 1), ModBlocks.ROTOR, JointKind.ROTOR, storage -> {
				BlockPos main = LOOSE_HEAD.west();
				BlockState door = ModBlocks.SLIDING_DOOR.defaultBlockState().setValue(SlidingDoorBlock.HALF, DoorHalf.LOWER);
				storage.setBlockState(main, door);
				MultiCellBlock.secondaries(door, main).forEach(cell -> storage.setBlockState(cell.pos(), cell.state()));
			});
			BlueprintCapture.Prepared door = prepare(helper, player, ship);
			helper.assertValueEqual(door.data().parts().size(), 2, "bras à porte laissé de côté");
			helper.assertValueEqual(door.data().totalBlockCount(), askew.data().totalBlockCount() + 1, "sa base seule est en plus");
			assertNotes(helper, door.notes(), "copied", "left", "tilted");
			assertLeft(helper, door.notes(), "unturnable", 1);
			helper.succeed();
		});
	}

	// --- Parties laissées de côté -----------------------------------------------------------------------------------

	/** Bloc qui n'est que sur le bras de B, et sur ce que ce bras porte. */
	private static final Block MARKER = ModBlocks.HEAVY_ARMOR_BLOCK;

	/** Vaisseau de A à deux rotors : le bras du premier est à B et porte un piston de A ; celui du second est à A. */
	private static ShipEntity sharedShip(GameTestHelper helper, ServerPlayer a, UUID b) {
		ShipEntity ship = deck(helper, 7);
		ship.setOwner(a.getUUID(), a.getScoreboardName());
		ShipEntity foreign = addJoint(helper, ship, new BlockPos(1, 1, 1), ModBlocks.ROTOR);
		foreign.setBlockState(new BlockPos(0, 1, 0), MARKER.defaultBlockState());
		ShipEntity carried = addJoint(helper, foreign, new BlockPos(0, 2, 0), ModBlocks.PISTON);
		carried.setBlockState(new BlockPos(0, 1, 0), MARKER.defaultBlockState());
		foreign.setOwner(b, "Autre");
		helper.assertValueEqual(carried.owner(), a.getUUID(), "préparation : le piston du bras est à A");
		addArm(addJoint(helper, ship, new BlockPos(5, 1, 1), ModBlocks.ROTOR));
		return ship;
	}

	/** Le plan n'a que le vaisseau de A et son propre bras. */
	private static void assertWithoutForeignArm(GameTestHelper helper, ShipEntity ship, BlueprintData plan, String what) {
		for (int index = 0; index <= plan.parts().size(); index++) {
			plan.grid(index).forEachBlock((x, y, z, state) -> helper.assertFalse(state.is(MARKER), what + " : bloc du bras de B dans le plan"));
		}
		helper.assertValueEqual(plan.parts().size(), 1, what + " : une seule partie");
		helper.assertValueEqual(plan.totalBlockCount(), ship.getStorage().blockCount() + ARM_BLOCKS, what + " : le vaisseau et le bras de A");
		assertArm(helper, plan, new BlockPos(5, 1, 1), what);
	}

	/**
	 * Protection active : le bras d'un autre joueur est laissé de côté avec tout ce qu'il porte, même à A ; le reste est copié et A l'apprend. Même
	 * règle pour l'hôte (bibliothèque) ; viser ce bras est refusé. Un opérateur copie tout.
	 */
	@GameTest(environment = PROTECTION, structure = TALL, maxTicks = 40)
	public void foreignArmIsLeftOut(GameTestHelper helper) {
		ServerPlayer a = player(helper);
		ShipEntity ship = sharedShip(helper, a, UUID.randomUUID());
		helper.assertTrue(AccessRules.active(helper.getLevel().getServer()), "préparation : protection active");
		BlueprintCapture.Prepared prepared = prepare(helper, a, ship);
		assertWithoutForeignArm(helper, ship, prepared.data(), "préparé");
		assertNotes(helper, prepared.notes(), "copied_one", "left");
		assertLeft(helper, prepared.notes(), "foreign", 1);

		BlueprintLibrary library = BlueprintLibrary.get(helper.getLevel().getServer());
		BlueprintCapture.Result saved = BlueprintCapture.capture(a, ship, "Essai");
		helper.assertTrue(saved.success(), "enregistrement : " + saved.message().getString());
		try {
			library.clearCache();
			assertWithoutForeignArm(helper, ship, library.load(saved.saved().id()).orElseThrow(), "bibliothèque");
			assertLeft(helper, saved.notes(), "foreign", 1);
		} finally {
			library.delete(saved.saved().id());
		}

		ShipEntity foreign = JointTests.requireHead(helper, baseAt(helper, ship, new BlockPos(1, 1, 1)));
		helper.assertTrue(BlueprintCapture.prepare(a, foreign, null).data() == null, "viser le bras de B : refusé");
		TestPlayers.Probe operator = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 1), TestPlayers.validName("planop"), true);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, operator));
		helper.assertValueEqual(plan(helper, operator, ship).parts().size(), 3, "opérateur : tout");
		helper.succeed();
	}

	/** Hôtel des ventes : la copie protégée garde les parties du plan capturé, et reste interdite de pose gratuite, parties comprises. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 40)
	public void marketCopyKeepsTheParts(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		ShipEntity ship = deck(helper, 3);
		addArm(addJoint(helper, ship, new BlockPos(1, 1, 1), ModBlocks.ROTOR));
		ServerPlayer seller = player(helper);
		BlueprintCapture.Result saved = BlueprintCapture.capture(seller, ship, "Essai");
		helper.assertTrue(saved.success(), "enregistrement : " + saved.message().getString());
		UUID id = saved.saved().id();
		TestCleanups.always(helper, () -> BlueprintLibrary.get(server).delete(id));
		ItemStack stack = new ItemStack(ModItems.BLUEPRINT);
		stack.set(ModDataComponents.BLUEPRINT, BlueprintRef.of(saved.saved()));
		if (!(BlueprintMarketApi.protect(server, stack, seller.getUUID()) instanceof BlueprintMarketApi.Protection.Done done)) {
			throw helper.assertionException(Component.literal("protection refusée"));
		}
		TestCleanups.always(helper, () -> ProtectedBlueprints.store(server).remove(done.copy().id()));
		BlueprintData source = BlueprintLibrary.get(server).load(id).orElseThrow();
		BlueprintData copy = ProtectedBlueprints.store(server).load(done.copy().id()).orElseThrow();
		assertSameBlocks(helper, source, copy, "copie protégée");
		assertArm(helper, copy, new BlockPos(1, 1, 1), "copie protégée");
		helper.assertValueEqual(done.copy().blocks(), ship.getStorage().blockCount() + ARM_BLOCKS, "blocs annoncés à l'acheteur");
		helper.assertTrue(BlueprintAccess.creativeBuildRefusal(seller, copy) != null, "copie protégée : pas de pose gratuite");
		helper.succeed();
	}

	/** Clic d'un joueur distant : le plan envoyé sur son PC suit la même règle, et le chat dit ce qui est copié et laissé de côté. */
	@GameTest(environment = PROTECTION, structure = TALL, maxTicks = 40)
	public void remoteClickSendsThePartsAndTheNotes(GameTestHelper helper) {
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(12, 1, 1), TestPlayers.uniqueName("loin"));
		ServerPlayer player = probe.player;
		TestHooks.setAssumeBlueprintChannel(player.getUUID(), true);
		TestCleanups.always(helper, () -> {
			TestHooks.setAssumeBlueprintChannel(player.getUUID(), false);
			TestHooks.setBlueprintHost(player.getUUID(), false);
			RateLimits.forget(player);
			probe.remove(helper);
		});
		ShipEntity ship = sharedShip(helper, player, UUID.randomUUID());
		helper.runAfterDelay(2, () -> {
			player.lookAt(EntityAnchorArgument.Anchor.EYES, ship.getTransform().toWorld(Vec3.atCenterOf(new BlockPos(3, 0, 0))));
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 2));
			player.getMainHandItem().getItem().use(helper.getLevel(), player, InteractionHand.MAIN_HAND);
			List<BlueprintSavePayload> saves = probe.payloads(BlueprintSavePayload.class);
			helper.assertValueEqual(saves.size(), 1, "un plan envoyé au client");
			try {
				BlueprintFiles.Read read = BlueprintFiles.decodeTransfer(saves.getFirst().bytes());
				helper.assertFalse(read.repaired(), "rien à réparer");
				assertWithoutForeignArm(helper, ship, read.data(), "envoyé");
			} catch (BlueprintFiles.PlanFileException e) {
				throw helper.assertionException("plan reçu illisible : " + e.getMessage());
			}
			helper.assertValueEqual(probe.chatMessages(NOTE + "copied_one").size(), 1, "chat : partie copiée");
			helper.assertValueEqual(probe.chatMessages(NOTE + "left").size(), 1, "chat : partie laissée de côté");

			// Hôte d'une partie solo : mêmes lignes.
			probe.reset();
			TestHooks.setBlueprintHost(player.getUUID(), true);
			player.getMainHandItem().getItem().use(helper.getLevel(), player, InteractionHand.MAIN_HAND);
			helper.assertValueEqual(probe.chatMessages(NOTE + "copied_one").size(), 1, "chat de l'hôte : partie copiée");
			helper.assertValueEqual(probe.chatMessages(NOTE + "left").size(), 1, "chat de l'hôte : partie laissée de côté");
			BlueprintLibrary library = BlueprintLibrary.get(helper.getLevel().getServer());
			library.index().sorted().stream().filter(entry -> player.getUUID().equals(entry.info().author())).toList().forEach(entry -> library.delete(entry.id()));
			helper.succeed();
		});
	}

	/** Un vaisseau amarré au bras par connecteur, et ce que portent ses propres articulations, n'est jamais copié ; rien n'en est dit. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 100)
	public void dockedShipIsNotAPart(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 3);
		BlockPos base = new BlockPos(1, 1, 1);
		ShipEntity head = addJoint(helper, ship, base, ModBlocks.ROTOR);
		BlockPos connector = new BlockPos(2, 1, 0);
		head.setBlockState(new BlockPos(0, 1, 0), TopologyTests.armor());
		head.setBlockState(new BlockPos(1, 1, 0), TopologyTests.armor());
		head.setBlockState(connector, DockingTests.connector(Direction.EAST));
		ShipBlockStorage storage = DockingTests.simpleB();
		storage.setBlockState(new BlockPos(1, 1, 0), JointTests.base(ModBlocks.ROTOR, Direction.UP));
		ShipEntity visitor = DockingTests.spawn(helper, storage, new BlockPos(20, 10, 3));
		discardLater(helper, visitor);
		visitor.setPose(head.getTransform().localToWorld(new Vector3d(visitor.getCenterOfMass()).add(3.0, 1.0, 0.0), new Vector3d()),
			new Quaterniond(head.getTransform().rotation()));
		ShipEntity visitorHead = addHead(helper, baseAt(helper, visitor, new BlockPos(1, 1, 0)));
		ServerPlayer player = player(helper);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				if (!DockingTests.linked(visitor, DockingTests.CONNECTOR_B, DockLink.Kind.CONNECTOR)) {
					helper.assertValueEqual(DockingTests.docking(helper).lockForTests(head, connector, visitor, DockingTests.CONNECTOR_B),
						DockingService.LockResult.LOCKED, "préparation : amarrage au bras");
				}
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(ship.dock().cluster() != null && ship.dock().cluster().members().containsAll(List.of(head, visitor, visitorHead)),
					"préparation : groupe de quatre vaisseaux");
				BlueprintCapture.Prepared prepared = prepare(helper, player, ship);
				helper.assertValueEqual(prepared.data().parts().size(), 1, "le bras seul");
				helper.assertValueEqual(prepared.data().totalBlockCount(), ship.getStorage().blockCount() + head.getStorage().blockCount(), "blocs");
				assertNotes(helper, prepared.notes(), "copied_one");
				BlueprintData other = plan(helper, player, visitor);
				helper.assertValueEqual(other.totalBlockCount(), visitor.getStorage().blockCount() + 1, "vaisseau amarré visé : lui et sa tête");
			})
			.thenSucceed();
	}

	/** Bras hors de la zone chargée : laissé de côté et signalé, l'autre est copié. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 100)
	public void unloadedArmIsLeftOut(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipEntity ship = deck(helper, 7);
		ShipEntity far = addJoint(helper, ship, new BlockPos(1, 1, 1), ModBlocks.ROTOR);
		addArm(addJoint(helper, ship, new BlockPos(5, 1, 1), ModBlocks.ROTOR));
		ServerPlayer player = player(helper);
		helper.startSequence()
			.thenWaitUntil(() -> assertLinked(helper, far))
			.thenExecute(() -> {
				// Tête déchargée, connue du seul registre dans un chunk lointain (JointConversionGameTests#unloadHeadFarAway).
				ShipEntity copy = TopologyTests.read(helper, TopologyTests.save(helper, far));
				far.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				copy.setPose(new Vector3d(copy.getTransform().position()).add(100_000.0, 0.0, 0.0), new Quaterniond(copy.getTransform().rotation()));
				ShipRegistry registry = ShipRegistry.get(level.getServer());
				registry.update(copy);
				TestCleanups.always(helper, () -> registry.remove(copy.getUUID()));
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(level.getEntity(far.getUUID()) == null
					&& far.getUUID().equals(JointHeads.headShip(baseAt(helper, ship, new BlockPos(1, 1, 1)))), "préparation : la base attend sa tête");
				BlueprintCapture.Prepared prepared = prepare(helper, player, ship);
				helper.assertValueEqual(prepared.data().parts().size(), 1, "le bras chargé seul");
				assertArm(helper, prepared.data(), new BlockPos(5, 1, 1), "bras chargé");
				assertNotes(helper, prepared.notes(), "copied_one", "left");
				assertLeft(helper, prepared.notes(), "unloaded", 1);
			})
			.thenSucceed();
	}

	/**
	 * Tailles du plan, parties comprises : une partie qui ferait dépasser les blocs ou les sections est laissée entière de côté, avec sa raison, et
	 * une plus petite prend encore place ; de même la 33e partie. Un vaisseau trop gros à lui seul reste refusé. Tout dans un tick : les réglages
	 * changés sont remis avant d'en sortir.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 40)
	public void sizeLimitsLeaveWholePartsOut(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 12);
		ShipEntity large = addJoint(helper, ship, new BlockPos(1, 1, 1), ModBlocks.ROTOR);
		for (int y = 1; y <= 17; y++) {
			large.setBlockState(new BlockPos(0, y, 0), TopologyTests.armor());
		}
		addArm(addJoint(helper, ship, new BlockPos(5, 1, 1), ModBlocks.ROTOR));
		ServerPlayer player = player(helper);
		int blocks = ship.getStorage().blockCount();
		int maxBlocks = BlueprintSettings.MAX_BLOCKS.get();
		int maxSections = BlueprintSettings.MAX_SECTIONS.get();
		int maxJoints = JointSettings.maxJointsPerCluster;
		try {
			helper.assertValueEqual(plan(helper, player, ship).totalBlockCount(), blocks + 18 + ARM_BLOCKS, "sans dépassement : tout");
			BlueprintSettings.MAX_BLOCKS.set(blocks + 18 + ARM_BLOCKS - 1);
			BlueprintCapture.Prepared one = prepare(helper, player, ship);
			helper.assertValueEqual(one.data().totalBlockCount(), blocks + 18, "un bloc de trop : le second bras entier est laissé");
			assertLeft(helper, one.notes(), "too_large", 1);
			BlueprintSettings.MAX_BLOCKS.set(blocks + 17);
			BlueprintCapture.Prepared small = prepare(helper, player, ship);
			helper.assertValueEqual(small.data().totalBlockCount(), blocks + ARM_BLOCKS, "le grand bras est laissé, le petit copié");
			assertArm(helper, small.data(), new BlockPos(5, 1, 1), "petit bras");
			assertNotes(helper, small.notes(), "copied_one", "left");
			assertLeft(helper, small.notes(), "too_large", 1);
			BlueprintSettings.MAX_BLOCKS.set(blocks);
			BlueprintCapture.Prepared none = prepare(helper, player, ship);
			helper.assertValueEqual(none.data().totalBlockCount(), blocks, "le vaisseau seul");
			assertNotes(helper, none.notes(), "left");
			assertLeft(helper, none.notes(), "too_large", 2);
			BlueprintSettings.MAX_BLOCKS.set(blocks - 1);
			helper.assertTrue(BlueprintCapture.prepare(player, ship, null).data() == null, "vaisseau trop gros : refusé");
			BlueprintSettings.MAX_BLOCKS.set(maxBlocks);

			// Grand bras de 18 cases de haut : deux sections ; le petit et le vaisseau : une chacun.
			BlueprintSettings.MAX_SECTIONS.set(2);
			BlueprintCapture.Prepared spread = prepare(helper, player, ship);
			helper.assertValueEqual(spread.data().totalSectionCount(), 2, "sections du plan");
			assertArm(helper, spread.data(), new BlockPos(5, 1, 1), "petit bras, sections");
			assertLeft(helper, spread.notes(), "too_large", 1);
			BlueprintSettings.MAX_SECTIONS.set(maxSections);

			JointSettings.maxJointsPerCluster = 64;
			for (int x = 0; x < 12; x++) {
				for (int z = 0; z < 3; z++) {
					BlockPos pos = new BlockPos(x, 1, z);
					if (ship.getBlockState(pos).isAir() && ship.getStorage().blockCount() < blocks + 32) {
						addJoint(helper, ship, pos, ModBlocks.ROTOR);
					}
				}
			}
			BlueprintCapture.Prepared many = prepare(helper, player, ship);
			helper.assertValueEqual(many.data().parts().size(), BlueprintSettings.MAX_PARTS, "parties au plus");
			assertNotes(helper, many.notes(), "copied", "left");
			assertLeft(helper, many.notes(), "too_many", 2);
		} finally {
			BlueprintSettings.MAX_BLOCKS.set(maxBlocks);
			BlueprintSettings.MAX_SECTIONS.set(maxSections);
			JointSettings.maxJointsPerCluster = maxJoints;
		}
		helper.succeed();
	}

	// --- Rien d'autre que des blocs ---------------------------------------------------------------------------------

	/** Bras avec un cargo plein, nommé, à des réglages propres : ni objet, ni nom, ni propriétaire, ni réglage dans le plan ou ses octets. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 40)
	public void contentsAndSettingsStayOut(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 3);
		BlockPos pos = new BlockPos(1, 1, 1);
		ShipEntity head = addJoint(helper, ship, pos, ModBlocks.ROTOR);
		BlockPos cargo = new BlockPos(0, 1, 0);
		head.setBlockState(cargo, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ItemStack secret = new ItemStack(Items.DIAMOND, 64);
		secret.set(DataComponents.CUSTOM_NAME, Component.literal("OBJET-SECRET"));
		TopologyTests.hosted(helper, head, cargo, CargoContainerBlockEntity.class).setItem(0, secret);
		head.setCustomName(Component.literal("NOM-SECRET"));
		head.setOwner(UUID.randomUUID(), "PROPRIO-SECRET");
		JointBaseBlockEntity base = baseAt(helper, ship, pos);
		base.setLimits(-1.0, 1.0);
		base.setEffort(0.123);
		head.getBlockEntityData(cargo);
		CompoundTag stored = head.getStorage().getBlockEntityData(cargo);
		helper.assertTrue(stored != null && stored.toString().contains("OBJET-SECRET"), "préparation : le cargo plein est dans le stockage : " + stored);

		// Opérateur : il peut copier ce bras, le contenu ne suit pas pour autant.
		TestPlayers.Probe operator = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.validName("plancof"), true);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, operator));
		BlueprintData plan = plan(helper, operator, ship);
		helper.assertTrue(plan.parts().size() == 1 && plan.grid(1).blockCount() == 2, "tête et cargo copiés");
		Tag file = BlueprintData.CODEC.encodeStart(helper.getLevel().registryAccess().createSerializationContext(NbtOps.INSTANCE), plan).getOrThrow();
		String network = new String(plan.networkBytes(), StandardCharsets.UTF_8);
		helper.assertTrue(file.toString().contains("small_cargo_container"), "cargo au plan : " + file);
		for (String word : List.of("SECRET", "diamond", "0.123", head.getUUID().toString(), head.owner().toString())) {
			helper.assertFalse(file.toString().contains(word), "fichier du plan : « " + word + " »");
			helper.assertFalse(network.contains(word), "octets réseau du plan : « " + word + " »");
		}
		ListTag parts = ((CompoundTag) file).getListOrEmpty("parts");
		helper.assertValueEqual(parts.size(), 1, "une partie écrite");
		// Angle nul et bras sans peinture : clés facultatives absentes.
		helper.assertValueEqual(parts.getCompoundOrEmpty(0).keySet(), Set.of("parent", "base", "head", "blocks"), "clés d'une partie");
		helper.assertValueEqual(parts.getCompoundOrEmpty(0).getCompoundOrEmpty("blocks").keySet(),
			((CompoundTag) file).getCompoundOrEmpty("blocks").keySet(), "blocs d'une partie : comme la grille principale");
		helper.succeed();
	}

	// --- Case libre d'une tête --------------------------------------------------------------------------------------

	/** {@code CellClearance} : un bloc d'un autre vaisseau dans la case de la tête la refuse, même par un coin ; face contre face, elle est libre. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 40)
	public void otherShipBlocksTheHeadCell(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 3);
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, 5.0, 1.0), new Quaterniond().rotateXYZ(0.2, 0.5, 0.0));
		BlockPos pos = new BlockPos(1, 1, 1);
		ship.setBlockState(pos, JointTests.base(ModBlocks.ROTOR, Direction.UP));
		JointBaseBlockEntity base = baseAt(helper, ship, pos);
		base.setAutoHead(false);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity other = TopologyTests.spawn(helper, storage, new BlockPos(30, 10, 2));
		discardLater(helper, other);
		helper.runAfterDelay(2, () -> {
			// Autre bloc devant la tête, dans les axes du vaisseau, à cette distance du centre de sa case.
			for (double distance : new double[] {0.0, 0.8}) {
				placeAbove(ship, other, pos.above(), distance);
				helper.assertFalse(CellClearance.freeOfShips(helper.getLevel(), ship, pos.above()), "occupée à " + distance);
				helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.OBSTRUCTED, "tête refusée à " + distance);
			}
			helper.assertTrue(CellClearance.freeOfShips(helper.getLevel(), other, BlockPos.ZERO.above(3)), "case vide au large");
			placeAbove(ship, other, pos.above(), 1.2);
			helper.assertTrue(CellClearance.freeOfShips(helper.getLevel(), ship, pos.above()), "libre à 1,2");
			addHead(helper, base);
			helper.succeed();
		});
	}

	private static void placeAbove(ShipEntity ship, ShipEntity other, BlockPos cell, double distance) {
		other.setPose(ship.getTransform().localToWorld(cell.getX() + 0.5, cell.getY() + 0.5 + distance, cell.getZ() + 0.5, new Vector3d()),
			new Quaterniond(ship.getTransform().rotation()));
	}
}
