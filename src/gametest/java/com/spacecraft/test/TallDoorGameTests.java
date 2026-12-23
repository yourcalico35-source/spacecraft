package com.spacecraft.test;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.DoorGroups;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.door.SlidingDoorBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Porte coulissante de 2 blocs (P7_DESIGN §9.6) : une pose = une porte (les deux cases libres sont exigées, dans le monde et à
 * bord) ; une seule entrée de construction, portée par la moitié basse (soudure, meulage et dégâts sur l'une ou l'autre moitié
 * comptent une fois, composants rendus une fois) ; casser une moitié retire l'autre sans rien dupliquer ; animation, obstruction,
 * étanchéité et redstone sur les deux cases ; porte double ; une seule porte au terminal ; masse comptée une fois ; assemblage,
 * désassemblage tourné (lacet seulement), plans du projecteur. Anciennes portes d'une case : un état sauvegardé sans la propriété
 * {@code half} se relit {@code single} (monde, vaisseau) et garde l'ancien comportement.
 */
public class TallDoorGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final BlockPos MIN = new BlockPos(1, 1, 1);
	private static final BlockPos MAX = new BlockPos(5, 5, 5);
	private static final BlockPos CENTER = new BlockPos(3, 3, 3);
	/** Porte de 2 blocs dans la paroi sud de la coquille. */
	private static final BlockPos LOWER = new BlockPos(3, 2, 5);
	private static final BlockPos UPPER = LOWER.above();

	// --- Aides -------------------------------------------------------------------------------------------

	static BlockState door(Direction facing, DoorHalf half) {
		return ModBlocks.SLIDING_DOOR.defaultBlockState().setValue(SEBlock.FACING, facing).setValue(SlidingDoorBlock.HALF, half);
	}

	/** Porte de 2 blocs complète, moitié basse en {@code lower} (relative). */
	static void setDoor(GameTestHelper helper, BlockPos lower, Direction facing) {
		helper.setBlock(lower, door(facing, DoorHalf.LOWER));
		helper.setBlock(lower.above(), door(facing, DoorHalf.UPPER));
	}

	private static void shellWithDoor(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		setDoor(helper, LOWER, Direction.SOUTH);
	}

	private static void click(GridContext context, BlockPos gridPos, Player player) {
		BlockState state = context.getBlockState(gridPos);
		((SlidingDoorBlock) state.getBlock()).useInGrid(context, state, gridPos, player,
			new BlockHitResult(Vec3.atCenterOf(gridPos), Direction.SOUTH, gridPos, false));
	}

	private static int phase(GameTestHelper helper, BlockPos relative) {
		return helper.getBlockState(relative).getValue(SlidingDoorBlock.PHASE);
	}

	private static boolean open(GameTestHelper helper, BlockPos relative) {
		return helper.getBlockState(relative).getValue(SlidingDoorBlock.OPEN);
	}

	private static Map<Item, Integer> counts(Player player, Map<Item, Integer> list) {
		Map<Item, Integer> counts = new HashMap<>();
		for (Item item : list.keySet()) {
			counts.put(item, ConstructionTests.count(player, item));
		}
		return counts;
	}

	private static int groundItems(GameTestHelper helper) {
		int total = 0;
		AABB area = new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(8, 8, 8)))).inflate(3.0);
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, area)) {
			total += entity.getItem().getCount();
		}
		return total;
	}

	private static void assertDoor(GameTestHelper helper, BlockPos lower, BuildStage stage, String what) {
		BlockState low = helper.getBlockState(lower);
		BlockState up = helper.getBlockState(lower.above());
		helper.assertTrue(low.is(ModBlocks.SLIDING_DOOR) && SlidingDoorBlock.half(low) == DoorHalf.LOWER, what + " : moitié basse " + low);
		helper.assertTrue(up.is(ModBlocks.SLIDING_DOOR) && SlidingDoorBlock.half(up) == DoorHalf.UPPER, what + " : moitié haute " + up);
		helper.assertValueEqual(BuildStage.of(low), stage, what + " : palier du bas");
		helper.assertValueEqual(BuildStage.of(up), stage, what + " : palier du haut");
	}

	// --- Pose -------------------------------------------------------------------------------------------

	/**
	 * Outil de construction dans le monde : une pose écrit les deux moitiés en squelette pour une seule unité (l'entrée sur la
	 * moitié basse seulement) ; la case du dessus occupée, la pose est refusée sans rien prélever ; une face verticale n'est pas
	 * permise.
	 */
	@GameTest
	public void toolPlacesTheWholeDoorForOneUnit(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		BlockPos blockedBase = new BlockPos(5, 1, 2);
		helper.setBlock(base, Blocks.STONE);
		helper.setBlock(blockedBase, Blocks.STONE);
		helper.setBlock(blockedBase.above(2), Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(4, 1, 6));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			var id = BuiltInRegistries.BLOCK.getKey(ModBlocks.SLIDING_DOOR);
			helper.assertFalse(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, id, (byte) Direction.UP.ordinal()),
				"porte de 2 blocs couchée (face vers le haut) acceptée");
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, id, (byte) Direction.SOUTH.ordinal()),
				"sélection refusée");
			ConstructionTests.giveList(player, ModBlocks.SLIDING_DOOR);
			Map<Item, Integer> list = ConstructionTests.listOf(ModBlocks.SLIDING_DOOR);
			Map<Item, Integer> before = counts(player, list);
			ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR);

			BlockPos absoluteBase = helper.absolutePos(base);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absoluteBase).add(0.0, 0.5, 0.0), Direction.UP, absoluteBase, false)));
			BlockPos lower = base.above();
			assertDoor(helper, lower, BuildStage.FRAME, "porte posée");
			helper.assertValueEqual(helper.getBlockState(lower).getValue(SEBlock.FACING), Direction.SOUTH, "face imposée");
			helper.assertValueEqual(helper.getBlockState(lower.above()).getValue(SEBlock.FACING), Direction.SOUTH, "face de la moitié haute");
			helper.assertValueEqual(ConstructionTests.read(helper, lower), ConstructionRules.frame(def), "entrée de la moitié basse");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(lower.above())) == null, "entrée sur la moitié haute");
			helper.assertValueEqual(ConstructionTests.read(helper, lower.above()), ConstructionRules.frame(def), "lecture par la moitié haute");
			Item first = def.unit(0);
			for (Map.Entry<Item, Integer> entry : before.entrySet()) {
				int expected = entry.getValue() - (entry.getKey() == first ? 1 : 0);
				helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), expected, "après la pose : " + entry.getKey());
			}

			BlockPos absoluteBlocked = helper.absolutePos(blockedBase);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absoluteBlocked).add(0.0, 0.5, 0.0), Direction.UP, absoluteBlocked, false)));
			helper.assertTrue(helper.getBlockState(blockedBase.above()).isAir(), "porte posée sous un bloc");
			helper.assertValueEqual(ConstructionTests.count(player, first), before.get(first) - 1, "unité prise par un refus");
			helper.assertFalse(ConstructionToolItem.canPlaceInWorld(helper.getLevel(), player, helper.absolutePos(blockedBase.above()),
				door(Direction.SOUTH, DoorHalf.LOWER)), "pose jugée possible sous un bloc (aperçu)");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Outil de construction à bord : la porte entière posée sur le pont pour une unité (entrée de bord sur la moitié basse) ;
	 * sous un bloc de bord, refus sans rien prélever.
	 */
	@GameTest(environment = NO_GRAVITY)
	public void toolPlacesTheWholeDoorOnBoard(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 2, 3));
		try {
			var bounds = ship.getStorage().bounds();
			BlockPos clicked = new BlockPos(bounds.minX() + 3, bounds.minY(), bounds.minZ() + 1);
			ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(clicked.above().west(2)), -90.0F, 30.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.SLIDING_DOOR),
				ConstructionSelectPayload.AUTO);
			ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR);
			Item first = def.unit(0);
			ConstructionTests.give(player, first, 2);
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
			BlockPos lower = clicked.above();
			BlockState low = ship.getBlockState(lower);
			BlockState up = ship.getBlockState(lower.above());
			helper.assertTrue(low.is(ModBlocks.SLIDING_DOOR) && SlidingDoorBlock.half(low) == DoorHalf.LOWER, "moitié basse à bord : " + low);
			helper.assertTrue(up.is(ModBlocks.SLIDING_DOOR) && SlidingDoorBlock.half(up) == DoorHalf.UPPER, "moitié haute à bord : " + up);
			helper.assertTrue(BuildStage.of(low) == BuildStage.FRAME && BuildStage.of(up) == BuildStage.FRAME, "paliers à bord");
			helper.assertTrue(low.getValue(SEBlock.FACING).getAxis().isHorizontal(), "face horizontale : " + low);
			helper.assertValueEqual(ship.getConstructionState(lower), ConstructionRules.frame(def), "entrée de bord (bas)");
			helper.assertTrue(ship.getConstructionState(lower.above()) == null, "entrée de bord (haut)");
			helper.assertValueEqual(ConstructionTests.count(player, first), 1, "une unité consommée");

			BlockPos blocked = clicked.east(2);
			ship.setBlockState(blocked.above(2), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, blocked, Direction.UP, ShipInteractPayload.Action.PLACE));
			helper.assertTrue(ship.getBlockState(blocked.above()).isAir(), "porte posée sous un bloc de bord");
			helper.assertValueEqual(ConstructionTests.count(player, first), 1, "unité prise par un refus à bord");
			helper.assertFalse(ShipInteractionService.secondariesFree(ship, blocked.above(), door(Direction.SOUTH, DoorHalf.LOWER)),
				"case haute jugée libre");
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	// --- Une seule entrée de construction --------------------------------------------------------------

	/**
	 * Soudure alternée sur les deux moitiés : paliers toujours identiques, entrée seulement sur la moitié basse, liste consommée
	 * exactement une fois ; meulage par la moitié haute : les deux moitiés disparaissent et tout est rendu, une fois.
	 */
	@GameTest(maxTicks = 40)
	public void weldAndGrindEitherHalfCountOnce(GameTestHelper helper) {
		BlockPos lower = new BlockPos(3, 2, 3);
		helper.setBlock(lower.below(), Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(6, 1, 6));
		try {
			ConstructionTests.giveList(player, ModBlocks.SLIDING_DOOR);
			Map<Item, Integer> list = ConstructionTests.listOf(ModBlocks.SLIDING_DOOR);
			Map<Item, Integer> before = counts(player, list);
			GridContext context = ConstructionTests.context(helper, lower);
			BlockPos low = helper.absolutePos(lower);
			BlockPos up = low.above();
			PlayerComponentSource source = new PlayerComponentSource(player);
			helper.assertTrue(ConstructionService.placeFrame(context, low, door(Direction.SOUTH, DoorHalf.LOWER), source, player, ItemStack.EMPTY)
				.placed(), "squelette refusé");
			assertDoor(helper, lower, BuildStage.FRAME, "squelette");
			ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR);
			for (int tick = 0; tick < 2000 && !BuildStage.isComplete(helper.getBlockState(lower)); tick++) {
				ConstructionService.weld(context, tick % 2 == 0 ? up : low, source, def.weldPerTick(1.0));
				helper.assertValueEqual(BuildStage.of(helper.getBlockState(lower.above())), BuildStage.of(helper.getBlockState(lower)),
					"paliers des deux moitiés au tick " + tick);
				helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), up) == null, "entrée sur la moitié haute au tick " + tick);
			}
			assertDoor(helper, lower, BuildStage.COMPLETE, "soudée");
			for (Map.Entry<Item, Integer> entry : list.entrySet()) {
				helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), before.get(entry.getKey()) - entry.getValue(),
					"consommé une fois : " + entry.getKey());
			}
			ConstructionTests.grind(context, up, source, player, 10_000);
			helper.assertTrue(helper.getBlockState(lower).isAir() && helper.getBlockState(lower.above()).isAir(), "porte meulée par le haut");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), low) == null, "entrée restée");
			helper.assertValueEqual(counts(player, list), before, "bilan d'un cycle poser-souder-meuler");
			helper.assertValueEqual(groundItems(helper), 0, "objets au sol");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Dégâts sur la moitié haute : l'intégrité de la porte (entrée de la moitié basse) baisse, les deux moitiés passent
	 * « endommagées » ; détruite, la porte disparaît en entier et ne lâche qu'une récupération (jamais plus que sa liste ni
	 * l'objet de porte).
	 */
	@GameTest
	public void damageOnEitherHalfHitsOneDoor(GameTestHelper helper) {
		BlockPos lower = new BlockPos(3, 2, 3);
		setDoor(helper, lower, Direction.EAST);
		GridContext context = ConstructionTests.context(helper, lower);
		BlockPos low = helper.absolutePos(lower);
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR);
		ConstructionService.damage(context, low.above(), 40.0F, helper.getLevel().getRandom());
		assertDoor(helper, lower, BuildStage.DAMAGED, "après un choc");
		ConstructionState state = ChunkConstructionStore.get(helper.getLevel(), low);
		helper.assertTrue(state != null && Math.abs(state.integrity() - (def.maxIntegrity() - 40.0F)) < 1.0e-3, "intégrité de la porte : " + state);
		helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), low.above()) == null, "entrée sur la moitié haute");
		helper.assertTrue(context.isFunctional(low.above()), "porte endommagée jugée hors service par sa moitié haute");
		ConstructionService.damage(context, low.above(), 100_000.0F, helper.getLevel().getRandom(), ConstructionSettings.destroySalvageRatio);
		helper.assertTrue(helper.getBlockState(lower).isAir() && helper.getBlockState(lower.above()).isAir(), "porte détruite en entier");
		helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), low) == null, "entrée restée");
		int dropped = groundItems(helper);
		helper.assertTrue(dropped <= def.unitCount(), "récupération plus grande que la liste : " + dropped);
		helper.assertValueEqual(TopologyTests.droppedItems(helper, new AABB(low).inflate(4.0), ModBlocks.SLIDING_DOOR.asItem()), 0, "objet de porte");
		helper.succeed();
	}

	// --- Casse --------------------------------------------------------------------------------------------

	/**
	 * Monde : casser en créatif la moitié haute retire la moitié basse (et son entrée, porte partielle), sans aucun objet ;
	 * casser la moitié basse d'une autre porte retire sa moitié haute.
	 */
	@GameTest
	public void breakingOneHalfRemovesTheOtherInTheWorld(GameTestHelper helper) {
		BlockPos first = new BlockPos(2, 2, 3);
		BlockPos second = new BlockPos(5, 2, 3);
		setDoor(helper, first, Direction.SOUTH);
		setDoor(helper, second, Direction.SOUTH);
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR);
		int last = def.unitCount() - 1;
		ConstructionService.set(ConstructionTests.context(helper, first), helper.absolutePos(first.above()), new ConstructionState(last, def.cumulative(last)));
		assertDoor(helper, first, BuildStage.PARTIAL, "porte partielle");
		helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(first)) != null, "entrée de la porte partielle");
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 1, 6));
		try {
			ServerLevel level = helper.getLevel();
			creative.gameMode.handleBlockBreakAction(helper.absolutePos(first.above()), ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
				Direction.SOUTH, level.getMaxY(), 1);
			helper.assertTrue(helper.getBlockState(first).isAir() && helper.getBlockState(first.above()).isAir(), "casse par le haut");
			helper.assertTrue(ChunkConstructionStore.get(level, helper.absolutePos(first)) == null, "entrée restée après la casse");
			creative.gameMode.handleBlockBreakAction(helper.absolutePos(second), ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
				Direction.SOUTH, level.getMaxY(), 2);
			helper.assertTrue(helper.getBlockState(second).isAir() && helper.getBlockState(second.above()).isAir(), "casse par le bas");
			helper.assertValueEqual(groundItems(helper), 0, "objets lâchés");
		} finally {
			ConstructionTests.remove(helper, creative);
		}
		helper.succeed();
	}

	/** À bord : casser en créatif une moitié retire l'autre (pas de mises à jour de voisinage à bord), sans objet ni entrée restée. */
	@GameTest(environment = NO_GRAVITY)
	public void breakingOneHalfRemovesTheOtherOnBoard(GameTestHelper helper) {
		for (int x = 1; x <= 5; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		setDoor(helper, new BlockPos(2, 2, 3), Direction.SOUTH);
		setDoor(helper, new BlockPos(4, 2, 3), Direction.SOUTH);
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR);
		int last = def.unitCount() - 1;
		ConstructionService.set(ConstructionTests.context(helper, new BlockPos(4, 2, 3)), helper.absolutePos(new BlockPos(4, 2, 3)),
			new ConstructionState(last, def.cumulative(last)));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos firstLower = PressureTests.local(helper, ship, new BlockPos(2, 2, 3));
		BlockPos secondLower = PressureTests.local(helper, ship, new BlockPos(4, 2, 3));
		helper.assertTrue(ship.getConstructionState(secondLower) != null && ship.getConstructionState(secondLower.above()) == null,
			"entrée de la porte partielle à bord");
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 2, 6));
		try {
			ShipInteractionService.handle(creative, ShipInteractGameTests.action(ship, firstLower.above(), Direction.SOUTH,
				ShipInteractPayload.Action.START_BREAK));
			helper.assertTrue(ship.getBlockState(firstLower).isAir() && ship.getBlockState(firstLower.above()).isAir(), "casse par le haut à bord");
			ShipInteractionService.handle(creative, ShipInteractGameTests.action(ship, secondLower, Direction.SOUTH,
				ShipInteractPayload.Action.START_BREAK));
			helper.assertTrue(ship.getBlockState(secondLower).isAir() && ship.getBlockState(secondLower.above()).isAir(), "casse par le bas à bord");
			helper.assertTrue(ship.getConstructionState(secondLower) == null, "entrée restée à bord");
			helper.assertValueEqual(groundItems(helper), 0, "objets lâchés");
			helper.assertValueEqual(ConstructionTests.count(creative, ModBlocks.SLIDING_DOOR.asItem()), 0, "objet de porte donné");
		} finally {
			ConstructionTests.remove(helper, creative);
			ship.discard();
		}
		helper.succeed();
	}

	// --- Fonctionnement -----------------------------------------------------------------------------------

	/**
	 * Fermée, la pièce est étanche ; un clic sur la moitié haute ouvre tout le panneau (les deux moitiés en phase 3 en 9 ticks) ;
	 * un joueur dont le corps n'occupe que la case du haut empêche la fermeture (elle s'inverse) ; parti, la porte se referme et
	 * la pièce redevient étanche.
	 */
	@GameTest(maxTicks = 120)
	public void bothHalvesAnimateAndObstructTogether(GameTestHelper helper) {
		shellWithDoor(helper);
		Room sealed = PressureTests.compute(helper, CENTER);
		helper.assertTrue(sealed != null && sealed.status() == RoomStatus.SEALED && sealed.volume() == 27, "pièce fermée : " + sealed);
		GridContext context = ConstructionTests.context(helper, LOWER);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		ServerPlayer[] blocker = new ServerPlayer[1];
		helper.startSequence()
			.thenExecute(() -> {
				click(context, helper.absolutePos(UPPER), player);
				helper.assertTrue(open(helper, LOWER) && open(helper, UPPER), "cible « ouverte » des deux moitiés");
			})
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(phase(helper, LOWER), SlidingDoorBlock.OPEN_PHASE, "phase du bas");
				helper.assertValueEqual(phase(helper, UPPER), SlidingDoorBlock.OPEN_PHASE, "phase du haut");
				// Porte ouverte : la coquille communique avec le reste de la structure de test (barrières) ; plus la pièce de 27.
				Room room = PressureTests.compute(helper, CENTER);
				helper.assertTrue(room == null || room.status() != RoomStatus.SEALED || room.volume() != 27, "porte ouverte, pièce fermée : " + room);
				blocker[0] = ConstructionTests.player(helper, GameType.SURVIVAL, UPPER);
				click(context, helper.absolutePos(LOWER), player);
				helper.assertTrue(!open(helper, LOWER) && !open(helper, UPPER), "fermeture non demandée");
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(open(helper, LOWER) && open(helper, UPPER), "la porte s'est refermée sur un joueur dans la case du haut");
				helper.assertValueEqual(phase(helper, UPPER), phase(helper, LOWER), "phases des deux moitiés");
				ConstructionTests.remove(helper, blocker[0]);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(phase(helper, LOWER), SlidingDoorBlock.OPEN_PHASE, "porte rouverte"))
			.thenExecute(() -> click(context, helper.absolutePos(UPPER), player))
			.thenWaitUntil(() -> {
				helper.assertValueEqual(phase(helper, LOWER), 0, "phase du bas refermée");
				helper.assertValueEqual(phase(helper, UPPER), 0, "phase du haut refermée");
			})
			.thenWaitUntil(() -> {
				Room room = PressureTests.compute(helper, CENTER);
				helper.assertTrue(room != null && room.status() == RoomStatus.SEALED && room.volume() == 27, "pièce refermée : " + room);
			})
			.thenSucceed();
	}

	/** Porte partielle (deux moitiés partielles) : la pièce fuit même fermée ; sous le seuil critique, le clic sur le haut est refusé. */
	@GameTest(skyAccess = true)
	public void partialDoorLeaksAndRefusesBelowCritical(GameTestHelper helper) {
		shellWithDoor(helper);
		GridContext context = ConstructionTests.context(helper, LOWER);
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR);
		int last = def.unitCount() - 1;
		ConstructionService.set(context, helper.absolutePos(UPPER), new ConstructionState(last, def.cumulative(last)));
		assertDoor(helper, LOWER, BuildStage.PARTIAL, "porte partielle");
		Room room = PressureTests.compute(helper, CENTER);
		helper.assertTrue(room != null && room.status() == RoomStatus.LEAKING, "porte partielle étanche : " + room);
		int critical = def.criticalUnit();
		ConstructionService.set(context, helper.absolutePos(LOWER), new ConstructionState(critical, def.cumulative(critical)));
		helper.assertTrue(!context.isFunctional(helper.absolutePos(UPPER)), "moitié haute fonctionnelle sous le seuil");
		click(context, helper.absolutePos(UPPER), helper.makeMockPlayer(GameType.SURVIVAL));
		helper.assertTrue(!open(helper, UPPER) && !open(helper, LOWER), "clic accepté sous le seuil critique");
		helper.succeed();
	}

	/** Deux portes de 2 blocs côte à côte : un groupe de 4 cases ; un clic sur l'une ouvre les deux (porte double). */
	@GameTest(maxTicks = 40)
	public void twoDoorsSideBySideOpenTogether(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		BlockPos left = new BlockPos(2, 2, 5);
		BlockPos right = new BlockPos(3, 2, 5);
		setDoor(helper, left, Direction.SOUTH);
		setDoor(helper, right, Direction.SOUTH);
		GridContext context = ConstructionTests.context(helper, left);
		helper.assertValueEqual(DoorGroups.collect(context, helper.absolutePos(left)).size(), 4, "groupe de la porte double");
		Room sealed = PressureTests.compute(helper, CENTER);
		helper.assertTrue(sealed != null && sealed.status() == RoomStatus.SEALED, "porte double fermée : " + sealed);
		click(context, helper.absolutePos(right.above()), helper.makeMockPlayer(GameType.SURVIVAL));
		for (BlockPos cell : List.of(left, left.above(), right, right.above())) {
			helper.assertTrue(open(helper, cell), "cible de " + cell);
		}
		helper.runAfterDelay(10, () -> {
			for (BlockPos cell : List.of(left, left.above(), right, right.above())) {
				helper.assertValueEqual(phase(helper, cell), SlidingDoorBlock.OPEN_PHASE, "phase de " + cell);
			}
			helper.succeed();
		});
	}

	/** Block entity de la porte dont la moitié basse (ou l'ancienne porte, ou le bloc de porte de hangar) est en {@code relative}. */
	static SlidingDoorBlockEntity doorEntity(GameTestHelper helper, BlockPos relative) {
		return helper.getBlockEntity(relative, SlidingDoorBlockEntity.class);
	}

	/**
	 * Redstone (monde, réglage « Réagit à la redstone » activé) : un bloc de redstone contre la moitié haute ouvre la porte ;
	 * retiré, elle se referme ; contre la moitié basse, elle se rouvre.
	 */
	@GameTest(maxTicks = 100)
	public void redstoneOnEitherHalf(GameTestHelper helper) {
		BlockPos lower = new BlockPos(3, 2, 3);
		helper.setBlock(lower.below(), ModBlocks.LIGHT_ARMOR_BLOCK);
		setDoor(helper, lower, Direction.SOUTH);
		helper.assertTrue(doorEntity(helper, lower).setReactsToRedstone(true), "réglage redstone non changé");
		BlockPos byUpper = lower.above().east();
		BlockPos byLower = lower.west();
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> helper.setBlock(byUpper, Blocks.REDSTONE_BLOCK))
			.thenExecute(() -> helper.assertTrue(open(helper, lower) && open(helper, lower.above()), "signal sur la moitié haute sans effet"))
			.thenWaitUntil(() -> helper.assertValueEqual(phase(helper, lower.above()), SlidingDoorBlock.OPEN_PHASE, "porte ouverte par la redstone"))
			.thenExecute(() -> helper.setBlock(byUpper, Blocks.AIR))
			.thenWaitUntil(() -> helper.assertValueEqual(phase(helper, lower), 0, "porte refermée sans signal"))
			.thenExecute(() -> {
				helper.assertTrue(!helper.getBlockState(lower).getValue(SlidingDoorBlock.POWERED), "signal retenu");
				helper.setBlock(byLower, Blocks.REDSTONE_BLOCK);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(phase(helper, lower.above()), SlidingDoorBlock.OPEN_PHASE, "porte ouverte par le bas"))
			.thenExecute(() -> helper.assertTrue(helper.getBlockState(lower.above()).getValue(SlidingDoorBlock.POWERED), "signal des deux moitiés"))
			.thenSucceed();
	}

	/** Terminal (monde) : une porte de 2 blocs n'est qu'une entrée (sa moitié basse) ; masse de la porte comptée une fois. */
	@GameTest
	public void terminalListsOneDoorAndMassCountsOnce(GameTestHelper helper) {
		BlockPos lower = new BlockPos(3, 2, 3);
		helper.setBlock(lower.below(), ModBlocks.LIGHT_ARMOR_BLOCK);
		setDoor(helper, lower, Direction.SOUTH);
		GridContext context = ConstructionTests.context(helper, lower);
		long doors = ConstructView.snapshot(context, null, null).entries().stream().filter(entry -> entry.block() == ModBlocks.SLIDING_DOOR).count();
		helper.assertValueEqual(doors, 1L, "portes au terminal");
		helper.assertTrue(helper.getLevel().getBlockEntity(helper.absolutePos(lower.above())) == null, "block entity sur la moitié haute");
		double tall = BlockMass.of(helper.getBlockState(lower)) + BlockMass.of(helper.getBlockState(lower.above()));
		helper.assertValueEqual(tall, BlockMass.of(ModBlocks.SLIDING_DOOR.defaultBlockState()), "masse de la porte de 2 blocs = une porte");
		helper.succeed();
	}

	// --- Vaisseaux et plans ------------------------------------------------------------------------------------

	/**
	 * Assemblage d'une porte partielle : entrée à bord sur la moitié basse seulement, une porte au terminal du vaisseau, ouverture
	 * à bord par la moitié haute ; vaisseau tourné d'un quart de tour, puis désassemblé : la porte revient entière, tournée, la
	 * moitié haute au-dessus, l'entrée sur la moitié basse.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void assemblyAndTurnedDisassemblyKeepTheDoorWhole(GameTestHelper helper) {
		for (int x = 2; x <= 4; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos lower = new BlockPos(3, 2, 3);
		setDoor(helper, lower, Direction.SOUTH);
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR);
		int last = def.unitCount() - 1;
		ConstructionState partial = new ConstructionState(last, def.cumulative(last));
		ConstructionService.set(ConstructionTests.context(helper, lower), helper.absolutePos(lower), partial);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 1, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos local = PressureTests.local(helper, ship, lower);
		helper.assertValueEqual(ship.getConstructionState(local), partial, "entrée de bord (bas)");
		helper.assertTrue(ship.getConstructionState(local.above()) == null, "entrée de bord (haut)");
		helper.assertTrue(SlidingDoorBlock.half(ship.getBlockState(local.above())) == DoorHalf.UPPER, "moitié haute à bord");
		long doors = ConstructView.snapshot(ship.gridContext(), null, null).entries().stream()
			.filter(entry -> entry.block() == ModBlocks.SLIDING_DOOR).count();
		helper.assertValueEqual(doors, 1L, "portes au terminal du vaisseau");
		click(ship.gridContext(), local.above(), helper.makeMockPlayer(GameType.SURVIVAL));
		helper.runAfterDelay(10, () -> {
			helper.assertValueEqual(ship.getBlockState(local).getValue(SlidingDoorBlock.PHASE), SlidingDoorBlock.OPEN_PHASE, "phase de bord (bas)");
			helper.assertValueEqual(ship.getBlockState(local.above()).getValue(SlidingDoorBlock.PHASE), SlidingDoorBlock.OPEN_PHASE,
				"phase de bord (haut)");
			Quaterniond yaw = new Quaterniond().rotationY(Math.PI / 2.0);
			ship.setPose(ship.getTransform().position(), yaw);
			AxisRotation rotation = AxisRotation.nearest(yaw);
			ShipOperationResult back = ShipDisassembler.disassemble(ship);
			helper.assertTrue(back.success(), "désassemblage tourné refusé : " + back.message().getString());
			BlockPos found = null;
			for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(0, 0, 0)), helper.absolutePos(new BlockPos(7, 7, 7)))) {
				BlockState state = helper.getLevel().getBlockState(pos);
				if (state.is(ModBlocks.SLIDING_DOOR) && SlidingDoorBlock.half(state) == DoorHalf.LOWER) {
					found = pos.immutable();
				}
			}
			helper.assertTrue(found != null, "porte absente après le désassemblage");
			BlockState low = helper.getLevel().getBlockState(found);
			BlockState up = helper.getLevel().getBlockState(found.above());
			helper.assertTrue(up.is(ModBlocks.SLIDING_DOOR) && SlidingDoorBlock.half(up) == DoorHalf.UPPER, "moitié haute au-dessus : " + up);
			helper.assertValueEqual(low.getValue(SEBlock.FACING), rotation.apply(Direction.SOUTH), "face tournée");
			helper.assertValueEqual(up.getValue(SEBlock.FACING), rotation.apply(Direction.SOUTH), "face tournée (haut)");
			helper.assertValueEqual(ChunkConstructionStore.get(helper.getLevel(), found), partial, "entrée revenue sur la moitié basse");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), found.above()) == null, "entrée sur la moitié haute");
			helper.succeed();
		});
	}

	/** Vaisseau couché qui porte une porte de 2 blocs : le désassemblage est refusé (sa moitié haute ne peut pas rester au-dessus). */
	@GameTest(environment = NO_GRAVITY)
	public void tiltedShipWithATallDoorRefusesToDisassemble(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 0), TopologyTests.armor());
		storage.setBlockState(new BlockPos(1, 1, 0), door(Direction.SOUTH, DoorHalf.LOWER));
		storage.setBlockState(new BlockPos(1, 2, 0), door(Direction.SOUTH, DoorHalf.UPPER));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 2));
		try {
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationX(Math.PI / 2.0));
			ShipOperationResult result = ShipDisassembler.disassemble(ship);
			helper.assertFalse(result.success(), "vaisseau couché désassemblé avec une porte de 2 blocs");
			helper.assertFalse(ship.isRemoved(), "vaisseau retiré malgré le refus");
		} finally {
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Plans : une porte de 2 blocs se tourne par lacet (moitiés gardées) mais pas par basculement ; projetée, seule sa moitié
	 * basse est constructible, et la poser écrit la porte entière ; la case du haut occupée, rien n'est constructible.
	 */
	@GameTest(maxTicks = 40)
	public void projectorBuildsTheWholeDoor(GameTestHelper helper) {
		BlockState lowerState = door(Direction.NORTH, DoorHalf.LOWER);
		AxisRotation yaw = AxisRotation.nearest(new Quaterniond().rotationY(Math.PI / 2.0));
		AxisRotation tilt = AxisRotation.nearest(new Quaterniond().rotationX(Math.PI / 2.0));
		BlockState turned = BlueprintData.rotate(lowerState, yaw);
		helper.assertTrue(turned != null && SlidingDoorBlock.half(turned) == DoorHalf.LOWER && turned.getValue(SEBlock.FACING) == yaw.apply(Direction.NORTH),
			"porte tournée dans un plan : " + turned);
		helper.assertTrue(BlueprintData.rotate(lowerState, tilt) == null, "porte de 2 blocs couchée dans un plan");
		helper.assertTrue(BlueprintData.rotate(door(Direction.NORTH, DoorHalf.SINGLE), tilt) != null, "ancienne porte non basculée dans un plan");

		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		storage.setBlockState(new BlockPos(1, 0, 0), lowerState);
		storage.setBlockState(new BlockPos(1, 1, 0), door(Direction.NORTH, DoorHalf.UPPER));
		storage.setBlockState(new BlockPos(3, 0, 0), lowerState);
		storage.setBlockState(new BlockPos(3, 1, 0), door(Direction.NORTH, DoorHalf.UPPER));
		storage.setBlockState(new BlockPos(2, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Porte", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
		BlockPos projectorPos = new BlockPos(1, 1, 2);
		helper.setBlock(projectorPos.south(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(projectorPos.south(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(projectorPos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		ProjectorBlockEntity projector = helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class);
		projector.setPlan(plan);
		BlockPos doorLower = projectorPos.east();
		BlockPos blockedLower = projectorPos.east(3);
		helper.setBlock(projectorPos.east(2), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(blockedLower.above(), Blocks.STONE);
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(projector.isProjecting(), "projette");
			GridContext context = ConstructionTests.context(helper, doorLower);
			helper.assertTrue(ProjectionService.buildableAt(context, helper.absolutePos(doorLower.above())) == null, "moitié haute constructible seule");
			helper.assertTrue(ProjectionService.buildableAt(context, helper.absolutePos(blockedLower)) == null, "porte constructible sous un bloc");
			helper.assertValueEqual(ProjectionService.placementCell(context, helper.absolutePos(doorLower.above())), helper.absolutePos(doorLower),
				"soudeuse pointée sur la moitié haute : case à poser");
			ProjectionService.Buildable buildable = ProjectionService.buildableAt(context, helper.absolutePos(doorLower));
			helper.assertTrue(buildable != null, "moitié basse non constructible");
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 6));
			try {
				Item first = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR).unit(0);
				ConstructionTests.give(player, first, 1);
				ConstructionService.PlaceResult placed = ProjectionService.place(context, helper.absolutePos(doorLower), buildable,
					new PlayerComponentSource(player), player, ItemStack.EMPTY);
				helper.assertTrue(placed.placed(), "pose de la projection refusée");
				assertDoor(helper, doorLower, BuildStage.FRAME, "porte projetée posée");
				helper.assertValueEqual(ConstructionTests.count(player, first), 0, "unité prise");
				helper.assertTrue(ProjectionService.buildableAt(context, helper.absolutePos(doorLower.above())) == null, "moitié haute encore posable");
			} finally {
				ConstructionTests.remove(helper, player);
			}
			projector.setPlan(null);
			helper.succeed();
		});
	}

	// --- Anciennes portes d'une case -----------------------------------------------------------------------

	/** Retire {@code half} et {@code powered} (propriétés nouvelles) de tout état de porte coulissante d'un NBT : sauvegarde d'avant. */
	static void stripNewDoorProperties(Tag tag) {
		if (tag instanceof CompoundTag compound) {
			if ("spacecraft:sliding_door".equals(compound.getStringOr("Name", "")) && compound.get("Properties") instanceof CompoundTag properties) {
				properties.remove("half");
				properties.remove("powered");
			}
			for (String key : List.copyOf(compound.keySet())) {
				stripNewDoorProperties(compound.get(key));
			}
		} else if (tag instanceof ListTag list) {
			for (Tag element : list) {
				stripNewDoorProperties(element);
			}
		}
	}

	/**
	 * Un état de porte sauvegardé sans {@code half} (ni {@code powered}) se relit {@code single} : codec d'état, lecture NBT, vrai
	 * NBT d'un chunk relu par le chargeur de chunks, stockage d'un vaisseau ; une ancienne trappe (face vers le haut) aussi.
	 */
	@GameTest
	public void savedDoorsWithoutTheHalfReadAsSingle(GameTestHelper helper) {
		CompoundTag old = new CompoundTag();
		old.putString("Name", "spacecraft:sliding_door");
		CompoundTag properties = new CompoundTag();
		properties.putString("facing", "up");
		properties.putString("open", "false");
		properties.putString("phase", "0");
		properties.putString("build_stage", "complete");
		old.put("Properties", properties);
		BlockState parsed = BlockState.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow();
		helper.assertValueEqual(SlidingDoorBlock.half(parsed), DoorHalf.SINGLE, "codec d'état");
		helper.assertValueEqual(parsed.getValue(SEBlock.FACING), Direction.UP, "ancienne trappe");
		BlockState read = NbtUtils.readBlockState(BuiltInRegistries.BLOCK, old);
		helper.assertValueEqual(SlidingDoorBlock.half(read), DoorHalf.SINGLE, "lecture NBT");
		helper.assertFalse(read.getValue(SlidingDoorBlock.POWERED), "signal par défaut");

		// Vrai NBT de chunk (sections), propriétés nouvelles retirées, relu par le chargeur de chunks.
		ServerLevel level = helper.getLevel();
		BlockPos pos = helper.absolutePos(new BlockPos(3, 2, 3));
		helper.setBlock(new BlockPos(3, 2, 3), door(Direction.SOUTH, DoorHalf.SINGLE));
		CompoundTag chunk = SerializableChunkData.copyOf(level, level.getChunkAt(pos)).write();
		stripNewDoorProperties(chunk);
		SerializableChunkData reloaded = SerializableChunkData.parse(level, level.palettedContainerFactory(), chunk);
		BlockState inChunk = null;
		for (SerializableChunkData.SectionData section : reloaded.sectionData()) {
			if (section.y() == SectionPos.blockToSectionCoord(pos.getY()) && section.chunkSection() != null) {
				inChunk = section.chunkSection().getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
			}
		}
		helper.assertTrue(inChunk != null && inChunk.is(ModBlocks.SLIDING_DOOR) && SlidingDoorBlock.half(inChunk) == DoorHalf.SINGLE
			&& inChunk.getValue(SEBlock.FACING) == Direction.SOUTH, "porte relue du chunk : " + inChunk);

		// Stockage d'un vaisseau (même codec de sections), propriétés nouvelles retirées.
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 1, 0), door(Direction.EAST, DoorHalf.SINGLE));
		Tag encoded = ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, storage).getOrThrow();
		stripNewDoorProperties(encoded);
		helper.assertFalse(encoded.toString().contains("half"), "propriété half restée dans le NBT d'essai");
		ShipBlockStorage decoded = ShipBlockStorage.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
		BlockState onBoard = decoded.getBlockState(new BlockPos(0, 1, 0));
		helper.assertTrue(onBoard.is(ModBlocks.SLIDING_DOOR) && SlidingDoorBlock.half(onBoard) == DoorHalf.SINGLE
			&& onBoard.getValue(SEBlock.FACING) == Direction.EAST, "porte relue du stockage de vaisseau : " + onBoard);
		helper.succeed();
	}

	/**
	 * Anciennes portes d'une case (relues sans {@code half}) empilées dans une paroi : groupe de deux blocs, ouverture au clic,
	 * chacune sa propre entrée (meuler celle du haut ne retire pas celle du bas), une ancienne trappe se bascule toujours.
	 */
	@GameTest(maxTicks = 40)
	public void legacySingleDoorsKeepTheOldBehaviour(GameTestHelper helper) {
		CompoundTag old = new CompoundTag();
		old.putString("Name", "spacecraft:sliding_door");
		CompoundTag properties = new CompoundTag();
		properties.putString("facing", "south");
		old.put("Properties", properties);
		BlockState legacy = BlockState.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow();
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(LOWER, legacy);
		helper.setBlock(UPPER, legacy);
		GridContext context = ConstructionTests.context(helper, LOWER);
		helper.assertValueEqual(DoorGroups.collect(context, helper.absolutePos(UPPER)).size(), 2, "groupe d'anciennes portes");
		Room sealed = PressureTests.compute(helper, CENTER);
		helper.assertTrue(sealed != null && sealed.isSealed(), "anciennes portes fermées : " + sealed);
		helper.assertValueEqual(BlockMass.of(legacy), BlockMass.of(door(Direction.SOUTH, DoorHalf.LOWER)) * 2.0, "masse d'une ancienne porte");
		helper.assertTrue(ShipDisassembler.rotate(door(Direction.UP, DoorHalf.SINGLE), AxisRotation.nearest(new Quaterniond().rotationX(Math.PI / 2.0)))
			!= null, "ancienne trappe non basculée");
		click(context, helper.absolutePos(LOWER), helper.makeMockPlayer(GameType.SURVIVAL));
		helper.runAfterDelay(10, () -> {
			helper.assertValueEqual(phase(helper, LOWER), SlidingDoorBlock.OPEN_PHASE, "ancienne porte du bas ouverte");
			helper.assertValueEqual(phase(helper, UPPER), SlidingDoorBlock.OPEN_PHASE, "ancienne porte du haut ouverte");
			ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR);
			int last = def.unitCount() - 1;
			ConstructionService.set(context, helper.absolutePos(UPPER), new ConstructionState(last, def.cumulative(last)));
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(UPPER)), BuildStage.PARTIAL, "palier de l'ancienne porte du haut");
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(LOWER)), BuildStage.COMPLETE, "ancienne porte du bas touchée");
			ServerPlayer receiver = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 6));
			try {
				ConstructionTests.grind(context, helper.absolutePos(UPPER), new PlayerComponentSource(receiver), receiver, 10_000);
			} finally {
				ConstructionTests.remove(helper, receiver);
			}
			helper.assertTrue(helper.getBlockState(UPPER).isAir(), "ancienne porte du haut meulée");
			helper.assertTrue(helper.getBlockState(LOWER).is(ModBlocks.SLIDING_DOOR), "ancienne porte du bas retirée avec celle du haut");
			helper.succeed();
		});
	}

	/** Vaisseau sauvegardé avant la porte de 2 blocs (NBT sans {@code half}) : relu, ses portes sont d'une case et s'ouvrent à bord. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void legacySingleDoorsOnASavedShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 0), TopologyTests.armor());
		storage.setBlockState(new BlockPos(1, 1, 0), door(Direction.SOUTH, DoorHalf.SINGLE));
		storage.setBlockState(new BlockPos(1, 2, 0), door(Direction.SOUTH, DoorHalf.SINGLE));
		ShipEntity original = TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 2));
		CompoundTag saved = TopologyTests.save(helper, original);
		original.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
		stripNewDoorProperties(saved);
		helper.assertFalse(saved.toString().contains("half"), "propriété half restée dans le NBT d'essai");
		ShipEntity ship = TopologyTests.read(helper, saved);
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "vaisseau relu ajouté");
		BlockPos lower = new BlockPos(1, 1, 0);
		BlockState low = ship.getBlockState(lower);
		helper.assertTrue(low.is(ModBlocks.SLIDING_DOOR) && SlidingDoorBlock.half(low) == DoorHalf.SINGLE, "porte relue à bord : " + low);
		click(ship.gridContext(), lower, helper.makeMockPlayer(GameType.SURVIVAL));
		helper.runAfterDelay(10, () -> {
			helper.assertValueEqual(ship.getBlockState(lower).getValue(SlidingDoorBlock.PHASE), SlidingDoorBlock.OPEN_PHASE, "porte du bas à bord");
			helper.assertValueEqual(ship.getBlockState(lower.above()).getValue(SlidingDoorBlock.PHASE), SlidingDoorBlock.OPEN_PHASE,
				"porte du haut à bord (groupe)");
			ship.discard();
			helper.succeed();
		});
	}

	// --- Corrections après revue (P7_DESIGN §9.6) ----------------------------------------------------------

	/** « Mod de protection » de test : positions monde dont la casse est refusée. */
	private static final Set<BlockPos> DENIED_BREAK = ConcurrentHashMap.newKeySet();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> !DENIED_BREAK.contains(pos));
	}

	/**
	 * Réglage « Réagit à la redstone » désactivé par défaut : un bloc de redstone contre une porte (de 2 blocs, ancienne, de
	 * hangar) n'a aucun effet, ni sur {@code powered} ni sur {@code open}. Activé (terminal : action et propriété), le signal déjà
	 * présent est pris au tick suivant et la porte s'ouvre ; coupé, {@code powered} retombe sans fermer la porte.
	 */
	@GameTest(maxTicks = 60)
	public void redstoneIsIgnoredUntilEnabled(GameTestHelper helper) {
		BlockPos tall = new BlockPos(1, 1, 2);
		BlockPos legacy = new BlockPos(4, 1, 2);
		BlockPos hangar = new BlockPos(6, 1, 2);
		setDoor(helper, tall, Direction.SOUTH);
		helper.setBlock(legacy, door(Direction.SOUTH, DoorHalf.SINGLE));
		helper.setBlock(hangar, ModBlocks.HANGAR_DOOR.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH));
		helper.setBlock(tall.above().east(), Blocks.REDSTONE_BLOCK);
		helper.setBlock(legacy.east(), Blocks.REDSTONE_BLOCK);
		helper.setBlock(hangar.above(), Blocks.REDSTONE_BLOCK);
		helper.startSequence()
			.thenIdle(10)
			.thenExecute(() -> {
				for (BlockPos cell : List.of(tall, tall.above(), legacy, hangar)) {
					BlockState state = helper.getBlockState(cell);
					helper.assertTrue(!state.getValue(SlidingDoorBlock.POWERED) && !state.getValue(SlidingDoorBlock.OPEN) && phase(helper, cell) == 0,
						"redstone suivie sans le réglage : " + cell + " " + state);
				}
				SlidingDoorBlockEntity entity = doorEntity(helper, tall);
				helper.assertValueEqual(PropertyRegistry.read(entity, "redstone").orElse(-1.0), 0.0, "propriété redstone par défaut");
				helper.assertTrue(BlockActions.find(entity.getType(), "redstone_toggle") != null, "action redstone_toggle");
				entity.setReactsToRedstone(true);
				doorEntity(helper, legacy).setReactsToRedstone(true);
				doorEntity(helper, hangar).setReactsToRedstone(true);
				helper.assertValueEqual(PropertyRegistry.read(entity, "redstone").orElse(-1.0), 1.0, "propriété redstone activée");
			})
			.thenIdle(12)
			.thenExecute(() -> {
				for (BlockPos cell : List.of(tall, tall.above(), legacy, hangar)) {
					helper.assertTrue(helper.getBlockState(cell).getValue(SlidingDoorBlock.POWERED), "signal présent non pris : " + cell);
				}
				helper.assertValueEqual(phase(helper, tall.above()), SlidingDoorBlock.OPEN_PHASE, "porte de 2 blocs ouverte au réglage");
				helper.assertValueEqual(phase(helper, legacy), SlidingDoorBlock.OPEN_PHASE, "ancienne porte ouverte au réglage");
				helper.assertTrue(open(helper, hangar), "porte de hangar commandée au réglage");
				doorEntity(helper, tall).setReactsToRedstone(false);
			})
			.thenIdle(2)
			.thenExecute(() -> {
				helper.assertTrue(!helper.getBlockState(tall).getValue(SlidingDoorBlock.POWERED)
					&& !helper.getBlockState(tall.above()).getValue(SlidingDoorBlock.POWERED), "signal gardé après coupure du réglage");
				helper.assertTrue(open(helper, tall), "porte refermée à la coupure du réglage");
			})
			.thenSucceed();
	}

	/**
	 * Fermeture par perte du signal inversée par un joueur dans l'embrasure (sas commandé par la redstone) : la porte reste
	 * ouverte tant qu'il y est, puis se referme d'elle-même quand il sort.
	 */
	@GameTest(maxTicks = 120)
	public void redstoneClosingResumesWhenTheDoorwayClears(GameTestHelper helper) {
		BlockPos lower = new BlockPos(3, 2, 3);
		helper.setBlock(lower.below(), ModBlocks.LIGHT_ARMOR_BLOCK);
		setDoor(helper, lower, Direction.SOUTH);
		doorEntity(helper, lower).setReactsToRedstone(true);
		BlockPos plate = lower.east();
		ServerPlayer[] blocker = new ServerPlayer[1];
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> helper.setBlock(plate, Blocks.REDSTONE_BLOCK))
			.thenWaitUntil(() -> helper.assertValueEqual(phase(helper, lower), SlidingDoorBlock.OPEN_PHASE, "porte ouverte par le signal"))
			.thenExecute(() -> {
				blocker[0] = ConstructionTests.player(helper, GameType.SURVIVAL, lower);
				helper.setBlock(plate, Blocks.AIR);
				helper.assertTrue(!open(helper, lower), "fermeture non demandée à la perte du signal");
			})
			.thenIdle(12)
			.thenExecute(() -> {
				helper.assertTrue(open(helper, lower) && phase(helper, lower) == SlidingDoorBlock.OPEN_PHASE, "porte refermée sur le joueur");
				ConstructionTests.remove(helper, blocker[0]);
			})
			.thenWaitUntil(() -> {
				helper.assertValueEqual(phase(helper, lower), 0, "porte restée ouverte sans signal après le départ du joueur");
				helper.assertValueEqual(phase(helper, lower.above()), 0, "moitié haute restée ouverte");
			})
			.thenSucceed();
	}

	/** Signal reçu par une porte hors service (sous son seuil) : la cible est écrite, la porte ne bouge pas ; soudée, elle s'ouvre. */
	@GameTest(maxTicks = 80)
	public void redstoneOnABrokenDoorOnlySetsTheTarget(GameTestHelper helper) {
		BlockPos lower = new BlockPos(3, 2, 3);
		helper.setBlock(lower.below(), ModBlocks.LIGHT_ARMOR_BLOCK);
		setDoor(helper, lower, Direction.SOUTH);
		GridContext context = ConstructionTests.context(helper, lower);
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR);
		int critical = def.criticalUnit();
		ConstructionService.set(context, helper.absolutePos(lower), new ConstructionState(critical, def.cumulative(critical)));
		doorEntity(helper, lower).setReactsToRedstone(true);
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> helper.setBlock(lower.east(), Blocks.REDSTONE_BLOCK))
			.thenIdle(12)
			.thenExecute(() -> {
				helper.assertTrue(open(helper, lower) && open(helper, lower.above()), "cible non écrite sur une porte hors service");
				helper.assertValueEqual(phase(helper, lower), 0, "porte hors service animée");
				ConstructionService.set(context, helper.absolutePos(lower), ConstructionRules.full(def));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(phase(helper, lower.above()), SlidingDoorBlock.OPEN_PHASE, "porte soudée non ouverte"))
			.thenSucceed();
	}

	/**
	 * Moitié haute orpheline ({@code /setblock}, sans moitié basse dessous) contre un signal : aucun plantage, et la porte voisine
	 * de son groupe (réglage redstone activé) n'est pas ouverte.
	 */
	@GameTest(maxTicks = 30)
	public void redstoneOnAnOrphanUpperHalfIsHarmless(GameTestHelper helper) {
		BlockPos neighbour = new BlockPos(2, 1, 3);
		BlockPos orphan = new BlockPos(3, 2, 3);
		setDoor(helper, neighbour, Direction.SOUTH);
		doorEntity(helper, neighbour).setReactsToRedstone(true);
		helper.setBlock(orphan.below(), Blocks.STONE);
		helper.setBlock(orphan, door(Direction.SOUTH, DoorHalf.UPPER));
		helper.assertValueEqual(DoorGroups.collect(ConstructionTests.context(helper, neighbour), helper.absolutePos(neighbour)).size(), 3,
			"groupe de la porte et de la moitié orpheline");
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> helper.setBlock(orphan.east(), Blocks.REDSTONE_BLOCK))
			.thenIdle(10)
			.thenExecute(() -> {
				helper.assertTrue(helper.getBlockState(orphan).is(ModBlocks.SLIDING_DOOR), "moitié orpheline retirée");
				helper.assertTrue(!helper.getBlockState(orphan).getValue(SlidingDoorBlock.POWERED), "signal pris par une moitié orpheline");
				helper.assertTrue(!open(helper, neighbour) && phase(helper, neighbour) == 0, "porte voisine ouverte par la moitié orpheline");
			})
			.thenSucceed();
	}

	/** À bord : ouvrir et fermer une porte de 2 blocs ne change pas la version de l'hôte des block entities (grille non refaite). */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void shipDoorAnimationKeepsTheBlockEntityHost(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 0), TopologyTests.armor());
		storage.setBlockState(new BlockPos(1, 1, 0), door(Direction.SOUTH, DoorHalf.LOWER));
		storage.setBlockState(new BlockPos(1, 2, 0), door(Direction.SOUTH, DoorHalf.UPPER));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 2));
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		int[] before = new int[1];
		BlockPos lower = new BlockPos(1, 1, 0);
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				helper.assertTrue(ship.blockEntityHost() != null && ship.blockEntityHost().isLoaded(), "hôte des block entities chargé");
				before[0] = ship.blockEntityHost().version();
				click(ship.gridContext(), lower.above(), player);
			})
			.thenIdle(12)
			.thenExecute(() -> {
				helper.assertValueEqual(ship.getBlockState(lower.above()).getValue(SlidingDoorBlock.PHASE), SlidingDoorBlock.OPEN_PHASE, "ouverte");
				click(ship.gridContext(), lower, player);
			})
			.thenIdle(12)
			.thenExecute(() -> {
				helper.assertValueEqual(ship.getBlockState(lower.above()).getValue(SlidingDoorBlock.PHASE), 0, "refermée");
				helper.assertValueEqual(ship.blockEntityHost().version(), before[0], "version de l'hôte après une ouverture et une fermeture");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Explosion vanilla (TNT) à égale distance de la moitié basse d'une porte de 2 blocs et d'une ancienne porte d'une case : la
	 * porte de 2 blocs perd autant d'intégrité que l'ancienne (touchée une fois, par sa case la plus proche), pas la somme de ses
	 * deux cases.
	 */
	@GameTest(maxTicks = 30)
	public void explosionHitsATallDoorOnce(GameTestHelper helper) {
		BlockPos tall = new BlockPos(1, 1, 3);
		BlockPos single = new BlockPos(5, 1, 3);
		setDoor(helper, tall, Direction.SOUTH);
		helper.setBlock(single, door(Direction.SOUTH, DoorHalf.SINGLE));
		Vec3 center = Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 1, 3)));
		helper.getLevel().explode(null, center.x, center.y, center.z, 3.0F, net.minecraft.world.level.Level.ExplosionInteraction.TNT);
		helper.runAfterDelay(2, () -> {
			ConstructionState tallState = ConstructionTests.read(helper, tall);
			ConstructionState singleState = ConstructionTests.read(helper, single);
			helper.assertTrue(singleState != null && singleState.integrity() < ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR).maxIntegrity(),
				"ancienne porte intacte : " + singleState);
			helper.assertTrue(tallState != null && Math.abs(tallState.integrity() - singleState.integrity()) < 1.0e-3,
				"porte de 2 blocs : " + tallState + ", ancienne porte : " + singleState);
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(tall.above())), BuildStage.of(helper.getBlockState(tall)),
				"paliers des deux moitiés après l'explosion");
			helper.succeed();
		});
	}

	/** Même essai à bord (explosion vanilla contre des vaisseaux) : la porte de 2 blocs perd autant que l'ancienne porte. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 30)
	public void shipExplosionHitsATallDoorOnce(GameTestHelper helper) {
		ShipBlockStorage tallStorage = new ShipBlockStorage();
		tallStorage.setBlockState(new BlockPos(0, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		tallStorage.setBlockState(new BlockPos(0, 1, 0), door(Direction.SOUTH, DoorHalf.LOWER));
		tallStorage.setBlockState(new BlockPos(0, 2, 0), door(Direction.SOUTH, DoorHalf.UPPER));
		ShipBlockStorage singleStorage = new ShipBlockStorage();
		singleStorage.setBlockState(new BlockPos(0, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		singleStorage.setBlockState(new BlockPos(0, 1, 0), door(Direction.SOUTH, DoorHalf.SINGLE));
		ShipEntity tallShip = TopologyTests.spawn(helper, tallStorage, new BlockPos(1, 3, 3));
		ShipEntity singleShip = TopologyTests.spawn(helper, singleStorage, new BlockPos(5, 3, 3));
		BlockPos door = new BlockPos(0, 1, 0);
		Vec3 tallCenter = tallShip.getTransform().toWorld(Vec3.atCenterOf(door));
		Vec3 singleCenter = singleShip.getTransform().toWorld(Vec3.atCenterOf(door));
		Vec3 center = tallCenter.add(singleCenter).scale(0.5);
		helper.getLevel().explode(null, center.x, center.y, center.z, 3.0F, net.minecraft.world.level.Level.ExplosionInteraction.TNT);
		helper.runAfterDelay(2, () -> {
			try {
				ConstructionState tallState = ConstructionService.read(tallShip.gridContext(), door);
				ConstructionState singleState = ConstructionService.read(singleShip.gridContext(), door);
				helper.assertTrue(singleState != null && singleState.integrity() < ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR).maxIntegrity(),
					"ancienne porte de bord intacte : " + singleState);
				helper.assertTrue(tallState != null && Math.abs(tallState.integrity() - singleState.integrity()) < 1.0e-3,
					"porte de 2 blocs de bord : " + tallState + ", ancienne porte : " + singleState);
			} finally {
				tallShip.discard();
				singleShip.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Meuleuse à main pointée sur la moitié haute : la protection consultée est celle de la case modifiée (moitié basse). Moitié
	 * basse protégée : rien n'est meulé ; seule la moitié haute protégée : le meulage avance.
	 */
	@GameTest(maxTicks = 40)
	public void grinderChecksProtectionOnTheModifiedHalf(GameTestHelper helper) {
		BlockPos guarded = new BlockPos(2, 1, 3);
		BlockPos free = new BlockPos(4, 1, 3);
		setDoor(helper, guarded, Direction.SOUTH);
		setDoor(helper, free, Direction.SOUTH);
		DENIED_BREAK.add(helper.absolutePos(guarded));
		DENIED_BREAK.add(helper.absolutePos(free.above()));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 5));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
			float max = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR).maxIntegrity();
			grindAimed(helper, player, guarded.above(), 20);
			helper.assertTrue(BuildStage.isComplete(helper.getBlockState(guarded)), "porte meulée alors que sa moitié basse est protégée");
			grindAimed(helper, player, free.above(), 20);
			ConstructionState ground = ConstructionTests.read(helper, free);
			helper.assertTrue(ground != null && ground.integrity() < max, "meulage refusé par la protection de la seule case visée : " + ground);
		} finally {
			DENIED_BREAK.remove(helper.absolutePos(guarded));
			DENIED_BREAK.remove(helper.absolutePos(free.above()));
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** {@code ticks} ticks de meuleuse à main sur la face sud de la case relative {@code relative}. */
	private static void grindAimed(GameTestHelper helper, ServerPlayer player, BlockPos relative, int ticks) {
		BlockPos pos = helper.absolutePos(relative);
		for (int tick = 0; tick < ticks; tick++) {
			ToolTargets.set(player, new ToolTarget.World(pos, Direction.SOUTH, Vec3.atCenterOf(pos).add(0.0, 0.0, 0.5)));
			ItemStack stack = player.getMainHandItem();
			stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION - tick);
		}
	}

	/**
	 * Hautes herbes (plante double) à la place de la porte : l'outil comme l'objet de bloc posent la porte entière (la plante est
	 * remplacée en entier, la moitié basse n'est pas retirée par la disparition de la tête de la plante), une unité ou un objet
	 * consommé.
	 */
	@GameTest
	public void tallGrassIsReplacedByTheWholeDoor(GameTestHelper helper) {
		BlockPos toolBase = new BlockPos(2, 1, 2);
		BlockPos itemBase = new BlockPos(5, 1, 2);
		for (BlockPos base : List.of(toolBase, itemBase)) {
			helper.setBlock(base, Blocks.STONE);
			helper.setBlock(base.above(), Blocks.TALL_GRASS.defaultBlockState().setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER));
			helper.setBlock(base.above(2), Blocks.TALL_GRASS.defaultBlockState().setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
		}
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(4, 1, 6));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.SLIDING_DOOR),
				(byte) Direction.SOUTH.ordinal());
			Item first = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR).unit(0);
			ConstructionTests.give(player, first, 2);
			BlockPos absolute = helper.absolutePos(toolBase);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absolute).add(0.0, 0.5, 0.0), Direction.UP, absolute, false)));
			assertDoor(helper, toolBase.above(), BuildStage.FRAME, "porte posée à l'outil sur des hautes herbes");
			helper.assertValueEqual(ConstructionTests.count(player, first), 1, "une unité prise");

			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.SLIDING_DOOR.asItem(), 2));
			BlockPos itemAbsolute = helper.absolutePos(itemBase);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(itemAbsolute).add(0.0, 0.5, 0.0), Direction.UP, itemAbsolute, false)));
			assertDoor(helper, itemBase.above(), BuildStage.COMPLETE, "porte posée à l'objet sur des hautes herbes");
			helper.assertValueEqual(player.getMainHandItem().getCount(), 1, "un objet consommé");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Objet de bloc : un joueur dans la case du haut fait refuser la pose (rien posé, objet gardé). */
	@GameTest
	public void itemPlacementRefusedWhenTheUpperCellIsOccupied(GameTestHelper helper) {
		BlockPos base = new BlockPos(3, 1, 2);
		helper.setBlock(base, Blocks.STONE);
		ServerPlayer blocker = ConstructionTests.survivalPlayer(helper, base.above(2));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 6));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.SLIDING_DOOR.asItem(), 1));
			BlockPos absolute = helper.absolutePos(base);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absolute).add(0.0, 0.5, 0.0), Direction.UP, absolute, false)));
			helper.assertTrue(helper.getBlockState(base.above()).isAir() && helper.getBlockState(base.above(2)).isAir(), "porte posée sur un joueur");
			helper.assertValueEqual(player.getMainHandItem().getCount(), 1, "objet consommé par un refus");
		} finally {
			ConstructionTests.remove(helper, blocker);
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}
}
