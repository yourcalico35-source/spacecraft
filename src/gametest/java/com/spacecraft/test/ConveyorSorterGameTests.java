package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logistics.ConveyorSorterBlock;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity.SorterStatus;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferMode;
import com.spacecraft.content.menu.ConveyorSorterMenu;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.conveyor.SorterFilter;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.tools.ShipToolStatus;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Trieur de convoyeurs (2026-12-16) : frontière entre deux réseaux, il fait passer de l'arrière vers l'avant les seuls objets de sa
 * liste blanche de fantômes (32 tous les 10 ticks, alimenté, en marche, filtre non vide) ; ni objet hors filtre, ni gaz, ni tirage
 * d'une machine ne traversent (les demandes des files de fabrication : {@link SorterCraftGameTests}), l'énergie passe ; avant plein et boucle sans perte ; filtre sauvegardé (monde, assemblage,
 * désassemblage) ; fantômes jamais réels (tous les clics, entonnoirs, meulage) ; réglage réservé à l'équipage ; coût de
 * construction ; actions et propriétés ; bout à bout foreuse → trieur → connecteur Éjecter.
 */
public class ConveyorSorterGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final int PER_CYCLE = 32;
	/** Joueurs refusés par un faux mod de protection (claims), à toutes les positions. */
	private static final Set<UUID> DENY_USE = ConcurrentHashMap.newKeySet();

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> DENY_USE.contains(player.getUUID()) ? InteractionResult.FAIL
			: InteractionResult.PASS);
	}

	/** Ligne « cargo arrière, trieur tourné vers l'est, cargo avant » (positions relatives). */
	private record Rig(BlockPos backPos, BlockPos sorterPos, BlockPos frontPos, CargoContainerBlockEntity back, ConveyorSorterBlockEntity sorter,
		CargoContainerBlockEntity front) {
	}

	/** Cargo en {@code origin}, trieur à l'est (avant vers l'est), cargo encore à l'est ; batterie chargée sur le trieur (facultative). */
	private static Rig rig(GameTestHelper helper, BlockPos origin, boolean battery) {
		BlockPos sorterPos = origin.east();
		BlockPos frontPos = origin.east(2);
		helper.setBlock(origin, ModBlocks.SMALL_CARGO_CONTAINER);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.EAST_UP);
		helper.setBlock(frontPos, ModBlocks.SMALL_CARGO_CONTAINER);
		if (battery) {
			ShipToolGameTests.placeBattery(helper, sorterPos.above());
		}
		return new Rig(origin, sorterPos, frontPos, helper.getBlockEntity(origin, CargoContainerBlockEntity.class),
			helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class), helper.getBlockEntity(frontPos, CargoContainerBlockEntity.class));
	}

	private static @Nullable ConveyorNetwork network(GameTestHelper helper, BlockPos relative) {
		BlockPos absolute = helper.absolutePos(relative);
		StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(absolute);
		return grid == null ? null : grid.conveyorNetwork(absolute);
	}

	private static int count(net.minecraft.world.Container container, Item item) {
		return TopologyTests.count(container, item);
	}

	/** Objets {@code item} au sol dans la structure. */
	private static int ground(GameTestHelper helper, Item item) {
		return TopologyTests.droppedItems(helper, helper.getBounds().inflate(2.0), item);
	}

	private static int groundAll(GameTestHelper helper) {
		int total = 0;
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(2.0))) {
			total += entity.getItem().getCount();
		}
		return total;
	}

	private static ActionService.Result act(SEBlockEntity source, SEBlockEntity target, String action) {
		GridContext context = source.gridContext();
		if (context == null) {
			throw new IllegalStateException("bloc hors de toute grille : " + source);
		}
		return ActionService.perform(context, new Agent.BlockAgent(source), new ActionSlot(new ActionTarget.BlockRef(target.blockId()), action,
			ActionArg.NONE));
	}

	private static double property(SEBlockEntity block, String name) {
		return PropertyRegistry.read(block, name).orElse(-1.0);
	}

	// --- Tri ----------------------------------------------------------------------------------------

	/** Cargo arrière (pierre taillée et fer brut), trieur réglé sur la pierre taillée : l'avant ne reçoit qu'elle, totaux conservés. */
	@GameTest(maxTicks = 120)
	public void sorterPassesOnlyWhitelisted(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true);
		rig.back().setItem(0, new ItemStack(Items.COBBLESTONE, 40));
		rig.back().setItem(1, new ItemStack(Items.RAW_IRON, 30));
		rig.back().setItem(2, new ItemStack(Items.COBBLESTONE, 24));
		rig.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		helper.onEachTick(() -> {
			helper.assertValueEqual(count(rig.back(), Items.COBBLESTONE) + count(rig.front(), Items.COBBLESTONE), 64, "pierre taillée conservée");
			helper.assertValueEqual(count(rig.back(), Items.RAW_IRON) + count(rig.front(), Items.RAW_IRON), 30, "fer conservé");
			helper.assertValueEqual(count(rig.front(), Items.RAW_IRON), 0, "le fer ne passe jamais");
		});
		helper.succeedWhen(() -> {
			helper.assertValueEqual(count(rig.front(), Items.COBBLESTONE), 64, "pierre taillée à l'avant");
			helper.assertValueEqual(count(rig.back(), Items.RAW_IRON), 30, "fer resté à l'arrière");
			helper.assertValueEqual(groundAll(helper), 0, "rien au sol");
		});
	}

	/** Rien ne repasse de l'avant vers l'arrière ; trieur retourné, le sens s'inverse. */
	@GameTest(maxTicks = 160)
	public void sorterPushesBackToFront(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true);
		rig.front().setItem(0, new ItemStack(Items.COBBLESTONE, 20));
		rig.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		helper.startSequence()
			.thenExecuteAfter(35, () -> {
				helper.assertValueEqual(count(rig.front(), Items.COBBLESTONE), 20, "rien ne repasse vers l'arrière");
				helper.assertValueEqual(count(rig.back(), Items.COBBLESTONE), 0, "arrière vide");
				helper.assertValueEqual(rig.sorter().status(), SorterStatus.IDLE, "rien à trier");
				// Retourné : l'avant regarde l'ouest (cargo d'origine), l'arrière l'est.
				Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, rig.sorterPos(), ShapeOrientation.WEST_UP);
				ConveyorSorterBlockEntity turned = helper.getBlockEntity(rig.sorterPos(), ConveyorSorterBlockEntity.class);
				turned.setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
				helper.assertValueEqual(ConveyorSorterBlock.front(turned.getBlockState()), Direction.WEST, "avant retourné");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(count(rig.back(), Items.COBBLESTONE), 20, "retourné : la pierre passe vers l'ouest"))
			.thenExecute(() -> helper.assertValueEqual(count(rig.front(), Items.COBBLESTONE), 0, "plus rien à l'est"))
			.thenSucceed();
	}

	/**
	 * Filtre vide : rien ne bouge (état « filtre vide », aucune demande d'énergie). Un kit de survie à l'avant d'un trieur ne tire pas
	 * le minerai du cargo arrière ; le même kit relié par un tube le tire (témoin).
	 */
	@GameTest(maxTicks = 120)
	public void sorterBlocksUnfiltered(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true);
		rig.back().setItem(0, new ItemStack(Items.COBBLESTONE, 10));
		Item ore = ModItems.raw(OreType.NICKEL);
		// Trieur entre un cargo de minerai et un kit de survie (port ouest du kit contre l'avant du trieur).
		BlockPos oreCargo = new BlockPos(1, 1, 4);
		helper.setBlock(oreCargo, ModBlocks.SMALL_CARGO_CONTAINER);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, oreCargo.east(), ShapeOrientation.EAST_UP);
		Footprints.place(helper, ModBlocks.SURVIVAL_KIT, oreCargo.east(2), ShapeOrientation.NORTH_UP);
		ShipToolGameTests.placeBattery(helper, oreCargo.east().above());
		helper.getBlockEntity(oreCargo.east(), ConveyorSorterBlockEntity.class).setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		CargoContainerBlockEntity oreSource = helper.getBlockEntity(oreCargo, CargoContainerBlockEntity.class);
		oreSource.setItem(0, new ItemStack(ore, 10));
		// Témoin : même montage, un tube à la place du trieur.
		BlockPos witnessCargo = new BlockPos(1, 1, 6);
		helper.setBlock(witnessCargo, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(witnessCargo.east(), ModBlocks.CONVEYOR_TUBE);
		Footprints.place(helper, ModBlocks.SURVIVAL_KIT, witnessCargo.east(2), ShapeOrientation.NORTH_UP);
		ShipToolGameTests.placeBattery(helper, witnessCargo.east().above());
		CargoContainerBlockEntity witnessSource = helper.getBlockEntity(witnessCargo, CargoContainerBlockEntity.class);
		witnessSource.setItem(0, new ItemStack(ore, 10));
		MachineBlockEntity kit = helper.getBlockEntity(oreCargo.east(2), MachineBlockEntity.class);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(count(witnessSource, ore) < 10, "témoin : le kit relié par un tube tire le minerai"))
			.thenExecuteAfter(25, () -> {
				helper.assertValueEqual(count(rig.back(), Items.COBBLESTONE), 10, "filtre vide : rien ne passe");
				helper.assertValueEqual(count(rig.front(), Items.COBBLESTONE), 0, "avant vide");
				helper.assertValueEqual(rig.sorter().status(), SorterStatus.EMPTY_FILTER, "état filtre vide");
				helper.assertTrue(rig.sorter().statusDetail().bad(), "filtre vide : alerte");
				helper.assertValueEqual(rig.sorter().demand(), 0.0, "filtre vide : aucune demande d'énergie");
				helper.assertValueEqual(count(oreSource, ore), 10, "le kit derrière le trieur ne tire rien");
				helper.assertValueEqual(count(kit, ore), 0, "rien dans le kit");
				helper.assertTrue(network(helper, oreCargo) != network(helper, oreCargo.east(2)), "deux réseaux de part et d'autre");
				helper.assertTrue(network(helper, oreCargo.east()) == null, "le trieur n'appartient à aucun réseau");
			})
			.thenSucceed();
	}

	/**
	 * Réservoirs d'oxygène de part et d'autre : deux réserves distinctes, le gaz ne traverse pas. Tubes contre le trieur : un bras vers
	 * chaque port, aucun vers un flanc. Batterie posée du côté avant seulement : le trieur est alimenté (énergie par grille).
	 */
	@GameTest(maxTicks = 80)
	public void sorterSplitsGasKeepsPower(GameTestHelper helper) {
		BlockPos backTank = new BlockPos(1, 1, 1);
		BlockPos sorterPos = new BlockPos(2, 1, 1);
		BlockPos frontTank = new BlockPos(3, 1, 1);
		helper.setBlock(backTank, ModBlocks.OXYGEN_TANK);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.EAST_UP);
		helper.setBlock(frontTank, ModBlocks.OXYGEN_TANK);
		ShipToolGameTests.placeBattery(helper, frontTank.above());
		helper.getBlockEntity(backTank, GasTankBlockEntity.class).setGasAmount(GasType.OXYGEN, 10_000);
		ConveyorSorterBlockEntity sorter = helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class);
		sorter.setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		// Tubes : contre l'arrière, contre l'avant, contre le flanc sud.
		BlockPos line = new BlockPos(2, 1, 4);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, line, ShapeOrientation.EAST_UP);
		helper.setBlock(line.west(), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(line.east(), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(line.south(), ModBlocks.CONVEYOR_TUBE);
		helper.runAfterDelay(30, () -> {
			ConveyorNetwork back = network(helper, backTank);
			ConveyorNetwork front = network(helper, frontTank);
			helper.assertTrue(back != null && front != null && back != front, "deux réseaux distincts");
			helper.assertValueEqual(back.gas().available(GasType.OXYGEN), 10_000.0, "oxygène de l'arrière");
			helper.assertValueEqual(front.gas().available(GasType.OXYGEN), 0.0, "le gaz ne traverse pas");
			helper.assertValueEqual(front.gas().insert(GasType.OXYGEN, 500.0), 500.0, "insertion à l'avant");
			helper.assertValueEqual(helper.getBlockEntity(backTank, GasTankBlockEntity.class).litres(), 10_000.0, "réservoir arrière inchangé");
			helper.assertTrue(helper.getBlockState(line.west()).getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(Direction.EAST)), "bras vers l'arrière");
			helper.assertTrue(helper.getBlockState(line.east()).getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(Direction.WEST)), "bras vers l'avant");
			helper.assertTrue(!helper.getBlockState(line.south()).getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(Direction.NORTH)),
				"aucun bras vers un flanc");
			helper.assertTrue(sorter.demand() > 0.0, "demande d'énergie en marche, filtre rempli");
			// Côtés reliés, rien à trier : « rien à trier », jamais « sans énergie » (la batterie est de l'autre côté).
			helper.assertValueEqual(sorter.status(), SorterStatus.IDLE, "alimenté par la grille");
			helper.succeed();
		});
	}

	/** Au plus 32 objets par cycle de 10 ticks ; rien sans énergie ; rien à l'arrêt. */
	@GameTest(maxTicks = 160)
	public void sorterRespectsThroughputAndPower(GameTestHelper helper) {
		Rig powered = rig(helper, new BlockPos(1, 1, 1), true);
		for (int slot = 0; slot < 4; slot++) {
			powered.back().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
		}
		powered.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		Rig unpowered = rig(helper, new BlockPos(1, 1, 4), false);
		unpowered.back().setItem(0, new ItemStack(Items.COBBLESTONE, 64));
		unpowered.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		// Avant tout cycle : l'état se lit tout de suite (pas « rien à trier » pendant le premier demi-cycle).
		helper.assertValueEqual(unpowered.sorter().status(), SorterStatus.NO_POWER, "sans énergie dès le réglage");
		Rig off = rig(helper, new BlockPos(1, 1, 6), true);
		off.back().setItem(0, new ItemStack(Items.COBBLESTONE, 64));
		off.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		helper.assertTrue(off.sorter().setEnabled(false), "arrêt");
		int[] history = new int[200];
		int[] tick = {0};
		helper.onEachTick(() -> {
			int now = count(powered.front(), Items.COBBLESTONE);
			history[tick[0]] = now;
			if (tick[0] >= 10) {
				helper.assertTrue(now - history[tick[0] - 10] <= PER_CYCLE, "plus de 32 objets en 10 ticks : " + history[tick[0] - 10] + " → " + now);
			}
			helper.assertTrue(powered.sorter().lastMoved() <= PER_CYCLE, "cycle de plus de 32 objets : " + powered.sorter().lastMoved());
			tick[0]++;
		});
		helper.runAfterDelay(65, () -> {
			int moved = count(powered.front(), Items.COBBLESTONE);
			helper.assertTrue(moved >= 3 * PER_CYCLE && moved <= 7 * PER_CYCLE, "débit en 65 ticks : " + moved);
			helper.assertValueEqual(count(powered.back(), Items.COBBLESTONE) + moved, 256, "total conservé");
			helper.assertValueEqual(count(unpowered.front(), Items.COBBLESTONE), 0, "sans énergie : rien");
			helper.assertValueEqual(unpowered.sorter().status(), SorterStatus.NO_POWER, "état sans énergie");
			helper.assertValueEqual(count(off.front(), Items.COBBLESTONE), 0, "à l'arrêt : rien");
			helper.assertValueEqual(off.sorter().status(), SorterStatus.OFF, "état à l'arrêt");
			helper.assertValueEqual(off.sorter().demand(), 0.0, "à l'arrêt : aucune demande");
			helper.succeed();
		});
	}

	/** Avant plein : état « côté avant plein », rien perdu, rien au sol. */
	@GameTest(maxTicks = 80)
	public void sorterFrontFullLosesNothing(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true);
		for (int slot = 0; slot < rig.front().getContainerSize(); slot++) {
			rig.front().setItem(slot, new ItemStack(Items.DIRT, 64));
		}
		rig.back().setItem(0, new ItemStack(Items.COBBLESTONE, 20));
		rig.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		helper.runAfterDelay(35, () -> {
			helper.assertValueEqual(rig.sorter().status(), SorterStatus.FRONT_FULL, "état côté avant plein");
			helper.assertTrue(rig.sorter().statusDetail().bad(), "alerte");
			helper.assertValueEqual(count(rig.back(), Items.COBBLESTONE), 20, "rien perdu à l'arrière");
			helper.assertValueEqual(count(rig.front(), Items.DIRT), 64 * rig.front().getContainerSize(), "avant inchangé");
			helper.assertValueEqual(groundAll(helper), 0, "rien au sol");
			helper.succeed();
		});
	}

	/** Un tube relie l'arrière à l'avant en contournant le trieur : même réseau, état « boucle », rien ne bouge. */
	@GameTest(maxTicks = 80)
	public void sorterLoopDoesNothing(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true);
		helper.setBlock(new BlockPos(1, 1, 2), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(new BlockPos(2, 1, 2), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(new BlockPos(3, 1, 2), ModBlocks.CONVEYOR_TUBE);
		rig.back().setItem(0, new ItemStack(Items.COBBLESTONE, 20));
		rig.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		helper.runAfterDelay(35, () -> {
			helper.assertTrue(network(helper, rig.backPos()) == network(helper, rig.frontPos()), "même réseau par le tube");
			helper.assertValueEqual(rig.sorter().status(), SorterStatus.LOOP, "état boucle");
			helper.assertValueEqual(count(rig.back(), Items.COBBLESTONE), 20, "rien ne bouge");
			helper.assertValueEqual(count(rig.front(), Items.COBBLESTONE), 0, "avant vide");
			helper.succeed();
		});
	}

	// --- Filtre -------------------------------------------------------------------------------------

	/** Filtre relu : NBT du monde, assemblage en vaisseau, sauvegarde du vaisseau, désassemblage. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void sorterFilterSurvivesSave(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos sorterPos = new BlockPos(3, 2, 3);
		helper.setBlock(sorterPos.west(), ModBlocks.SMALL_CARGO_CONTAINER);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.EAST_UP);
		helper.setBlock(sorterPos.east(), ModBlocks.SMALL_CARGO_CONTAINER);
		ConveyorSorterBlockEntity sorter = helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class);
		sorter.setFilterSlot(0, new ItemStack(Items.COBBLESTONE, 64));
		sorter.setFilterSlot(17, new ItemStack(Items.RAW_IRON));
		helper.assertTrue(sorter.filter().get(0).getCount() == 1, "fantôme à un exemplaire");

		CompoundTag saved = sorter.saveWithFullMetadata(level.registryAccess());
		helper.assertTrue(saved.contains(SorterFilter.KEY), "clé du filtre : " + saved);
		BlockEntity reloaded = BlockEntity.loadStatic(helper.absolutePos(sorterPos), sorter.getBlockState(), saved, level.registryAccess());
		helper.assertTrue(reloaded instanceof ConveyorSorterBlockEntity copy && sameFilter(copy, sorter), "filtre relu dans le monde");

		ShipOperationResult assembled = ShipAssembler.assemble(level, helper.absolutePos(sorterPos.west()));
		helper.assertTrue(assembled.success(), "assemblage refusé : " + assembled.message().getString());
		ShipEntity ship = assembled.ship();
		BlockPos local = PressureTests.local(helper, ship, sorterPos);
		ConveyorSorterBlockEntity aboard = TopologyTests.hosted(helper, ship, local, ConveyorSorterBlockEntity.class);
		helper.assertTrue(aboard.filter().get(0).is(Items.COBBLESTONE) && aboard.filter().get(17).is(Items.RAW_IRON) && aboard.filter().count() == 2,
			"filtre à bord");
		CompoundTag shipNbt = TopologyTests.save(helper, ship);
		ShipEntity loaded = TopologyTests.read(helper, shipNbt);
		CompoundTag data = loaded.getStorage().getBlockEntityData(local);
		helper.assertTrue(data != null && data.contains(SorterFilter.KEY), "filtre sauvegardé avec le vaisseau");

		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
		ConveyorSorterBlockEntity returned = helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class);
		helper.assertTrue(returned.filter().get(0).is(Items.COBBLESTONE) && returned.filter().get(17).is(Items.RAW_IRON) && returned.filter().count() == 2,
			"filtre après le désassemblage");
		helper.succeed();
	}

	private static boolean sameFilter(ConveyorSorterBlockEntity a, ConveyorSorterBlockEntity b) {
		for (int slot = 0; slot < SorterFilter.SIZE; slot++) {
			if (!ItemStack.matches(a.filter().get(slot), b.filter().get(slot))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Fantômes jamais réels : tous les clics de l'écran (objet porté, main vide, majuscule, touches de barre et de jet, molette en
	 * créatif, glisser, double clic, majuscule depuis l'inventaire), entonnoirs collés au trieur (qui pousse, qui tire), meulage du
	 * trieur : aucun objet créé ni consommé.
	 */
	@GameTest(maxTicks = 100)
	public void sorterGhostSlotsNeverDupe(GameTestHelper helper) {
		BlockPos sorterPos = new BlockPos(3, 2, 3);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.EAST_UP);
		ConveyorSorterBlockEntity sorter = helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 3), "ghosts-" + UUID.randomUUID().toString().substring(0, 6));
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 2, 4), "clone-" + UUID.randomUUID().toString().substring(0, 6));
		try {
			player.getInventory().setItem(0, new ItemStack(Items.EMERALD, 10));
			player.getInventory().setItem(9, new ItemStack(Items.DIAMOND, 10));
			player.openMenu(sorter);
			helper.assertTrue(player.containerMenu instanceof ConveyorSorterMenu, "écran du trieur ouvert");
			ConveyorSorterMenu menu = (ConveyorSorterMenu) player.containerMenu;
			menu.setCarried(new ItemStack(Items.DIAMOND, 5));
			Runnable conserved = () -> {
				helper.assertValueEqual(total(helper, player, Items.DIAMOND), 15, "diamants conservés");
				helper.assertValueEqual(total(helper, player, Items.EMERALD), 10, "émeraudes conservées");
			};

			menu.clicked(0, 0, ContainerInput.PICKUP, player);
			helper.assertTrue(sorter.filter().get(0).is(Items.DIAMOND) && menu.getCarried().getCount() == 5, "clic avec un objet : copie, objet porté intact");
			menu.clicked(0, 1, ContainerInput.PICKUP, player);
			helper.assertTrue(menu.getCarried().getCount() == 5 && sorter.filter().count() == 1, "clic droit : rien de pris");
			conserved.run();
			menu.clicked(0, 0, ContainerInput.QUICK_MOVE, player);
			helper.assertTrue(sorter.filter().isEmpty(), "majuscule sur un fantôme : effacé");
			menu.clicked(1, 0, ContainerInput.SWAP, player);
			helper.assertTrue(sorter.filter().get(1).is(Items.EMERALD) && player.getInventory().getItem(0).getCount() == 10,
				"touche de barre : copie, barre intacte");
			menu.clicked(1, 0, ContainerInput.THROW, player);
			helper.assertTrue(sorter.filter().get(1).isEmpty(), "touche de jet : effacé");
			helper.assertValueEqual(groundAll(helper), 0, "touche de jet : rien au sol");
			menu.clicked(2, 0, ContainerInput.PICKUP, player);
			menu.clicked(2, 0, ContainerInput.PICKUP_ALL, player);
			helper.assertTrue(menu.getCarried().getCount() == 5, "double clic sur un fantôme : rien");
			// Glisser sur un fantôme et un emplacement d'inventaire vide : seul l'inventaire reçoit.
			int emptySlot = ConveyorSorterMenu.GHOST_SLOTS + 5;
			menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ContainerInput.QUICK_CRAFT, player);
			menu.clicked(3, AbstractContainerMenu.getQuickcraftMask(1, 0), ContainerInput.QUICK_CRAFT, player);
			menu.clicked(emptySlot, AbstractContainerMenu.getQuickcraftMask(1, 0), ContainerInput.QUICK_CRAFT, player);
			menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(2, 0), ContainerInput.QUICK_CRAFT, player);
			helper.assertTrue(sorter.filter().get(3).isEmpty(), "glisser : fantôme intact");
			conserved.run();
			// Reprise des diamants glissés, puis double clic sur l'inventaire objet porté : rien n'est repris aux fantômes.
			menu.clicked(emptySlot, 0, ContainerInput.PICKUP, player);
			helper.assertTrue(menu.getCarried().is(Items.DIAMOND), "diamants repris en main");
			menu.clicked(emptySlot, 0, ContainerInput.PICKUP_ALL, player);
			helper.assertTrue(sorter.filter().get(2).is(Items.DIAMOND), "fantôme gardé au double clic");
			conserved.run();
			// Majuscule depuis l'inventaire : fantôme au premier emplacement libre, rien ne bouge ; deux fois : pas de doublon.
			int emeraldSlot = slotOf(menu, Items.EMERALD);
			menu.clicked(emeraldSlot, 0, ContainerInput.QUICK_MOVE, player);
			menu.clicked(emeraldSlot, 0, ContainerInput.QUICK_MOVE, player);
			helper.assertTrue(sorter.filter().get(0).is(Items.EMERALD) && sorter.filter().count() == 2, "majuscule depuis l'inventaire : "
				+ sorter.filter().count());
			conserved.run();
			// Le contenu du menu côté serveur ne donne jamais d'objet : retirer de l'adaptateur rend du vide.
			helper.assertTrue(sorter.filterView().removeItem(0, 1).isEmpty() && sorter.filterView().removeItemNoUpdate(2).isEmpty(),
				"l'adaptateur ne rend rien");
			helper.assertTrue(sorter.filter().count() == 2, "filtre intact");
			player.closeContainer();
			conserved.run();

			// Créatif : clic molette sur un fantôme, rien n'est copié dans la main.
			creative.openMenu(sorter);
			ConveyorSorterMenu creativeMenu = (ConveyorSorterMenu) creative.containerMenu;
			creativeMenu.clicked(0, 2, ContainerInput.CLONE, creative);
			helper.assertTrue(creativeMenu.getCarried().isEmpty(), "molette en créatif : rien dans la main");
			creative.closeContainer();
		} finally {
			ConstructionTests.remove(helper, creative);
		}
		// Entonnoirs : l'un pousse vers le trieur, l'autre, dessous, tire du trieur.
		helper.setBlock(sorterPos.north(), Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.SOUTH));
		helper.setBlock(sorterPos.below(), Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.DOWN));
		HopperBlockEntity pusher = helper.getBlockEntity(sorterPos.north(), HopperBlockEntity.class);
		pusher.setItem(0, new ItemStack(Items.GOLD_INGOT, 5));
		HopperBlockEntity puller = helper.getBlockEntity(sorterPos.below(), HopperBlockEntity.class);
		helper.runAfterDelay(30, () -> {
			try {
				helper.assertValueEqual(count(pusher, Items.GOLD_INGOT), 5, "l'entonnoir ne pousse rien dans le trieur");
				helper.assertTrue(puller.isEmpty(), "l'entonnoir ne tire rien du trieur");
				// Meulage : seuls les composants reviennent, aucun objet du filtre.
				GridContext context = ConstructionTests.context(helper, sorterPos);
				ConstructionTests.grind(context, helper.absolutePos(sorterPos), new PlayerComponentSource(player), player, 20_000);
				helper.assertTrue(helper.getBlockState(sorterPos).isAir(), "trieur meulé");
				helper.assertValueEqual(total(helper, player, Items.DIAMOND), 15, "meulage : aucun diamant créé");
				helper.assertValueEqual(total(helper, player, Items.EMERALD), 10, "meulage : aucune émeraude créée");
				for (Map.Entry<Item, Integer> entry : ConstructionTests.listOf(ModBlocks.CONVEYOR_SORTER).entrySet()) {
					helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()) + ground(helper, entry.getKey()), entry.getValue(),
						"composants rendus : " + entry.getKey());
				}
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Objets {@code item} du joueur (inventaire et main du curseur) et au sol. */
	private static int total(GameTestHelper helper, ServerPlayer player, Item item) {
		return player.getInventory().countItem(item) + (player.containerMenu.getCarried().is(item) ? player.containerMenu.getCarried().getCount() : 0)
			+ ground(helper, item);
	}

	private static int slotOf(AbstractContainerMenu menu, Item item) {
		for (int slot = ConveyorSorterMenu.GHOST_SLOTS; slot < menu.slots.size(); slot++) {
			if (menu.slots.get(slot).getItem().is(item)) {
				return slot;
			}
		}
		throw new IllegalStateException("objet absent du menu : " + item);
	}

	/**
	 * Seul l'équipage règle le filtre (protection active) : un étranger n'ouvre pas l'écran (clic refusé), et, l'écran ouvert autrement
	 * (terminal), ses clics et ses boutons ne changent rien ; le propriétaire peut tout. Base protégée d'un autre joueur : refus.
	 * {@code filter_clear} lancé par le bloc d'un autre propriétaire : refusé.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void sorterFilterCrewOnly(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		UUID ownerId = UUID.randomUUID();
		String ownerName = "sorter-" + ownerId.toString().substring(0, 6);
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 1), ownerName, ownerId);
		ServerPlayer outsider = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 2), "stranger-" + UUID.randomUUID().toString()
			.substring(0, 6));
		try {
			// Vaisseau du propriétaire : trieur (0,0,0), cargo (1,0,0).
			ShipBlockStorage storage = new ShipBlockStorage();
			Footprints.put(storage, ModBlocks.CONVEYOR_SORTER, BlockPos.ZERO, ShapeOrientation.EAST_UP);
			storage.setBlockState(new BlockPos(1, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
			ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 3, 3));
			ship.setOwner(ownerId, ownerName);
			ConveyorSorterBlockEntity aboard = TopologyTests.hosted(helper, ship, BlockPos.ZERO, ConveyorSorterBlockEntity.class);
			aboard.setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
			GridContext shipContext = ship.blockEntityHost().context();
			BlockState state = ship.getBlockState(BlockPos.ZERO);
			BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(BlockPos.ZERO), Direction.UP, BlockPos.ZERO, false);
			ConveyorSorterBlock block = (ConveyorSorterBlock) ModBlocks.CONVEYOR_SORTER;

			block.useInGrid(shipContext, state, BlockPos.ZERO, outsider, hit);
			helper.assertTrue(!(outsider.containerMenu instanceof ConveyorSorterMenu), "un étranger n'ouvre pas l'écran du trieur");
			// Écran ouvert sans passer par le clic (terminal) : chaque modification est revérifiée.
			outsider.openMenu(aboard);
			helper.assertTrue(outsider.containerMenu instanceof ConveyorSorterMenu, "écran forcé");
			ConveyorSorterMenu forced = (ConveyorSorterMenu) outsider.containerMenu;
			forced.setCarried(new ItemStack(Items.DIAMOND));
			forced.clicked(1, 0, ContainerInput.PICKUP, outsider);
			forced.clicked(0, 0, ContainerInput.QUICK_MOVE, outsider);
			helper.assertTrue(!forced.clickMenuButton(outsider, ConveyorSorterMenu.BUTTON_CLEAR), "bouton vider refusé");
			helper.assertTrue(!forced.clickMenuButton(outsider, ConveyorSorterMenu.BUTTON_TOGGLE), "bouton marche refusé");
			helper.assertTrue(aboard.filter().count() == 1 && aboard.filter().get(0).is(Items.COBBLESTONE) && aboard.isEnabled(),
				"rien n'a changé pour l'étranger");
			outsider.closeContainer();

			block.useInGrid(shipContext, state, BlockPos.ZERO, owner, hit);
			helper.assertTrue(owner.containerMenu instanceof ConveyorSorterMenu, "le propriétaire ouvre l'écran");
			ConveyorSorterMenu menu = (ConveyorSorterMenu) owner.containerMenu;
			menu.setCarried(new ItemStack(Items.DIAMOND));
			menu.clicked(1, 0, ContainerInput.PICKUP, owner);
			helper.assertTrue(aboard.filter().get(1).is(Items.DIAMOND), "le propriétaire règle le filtre");
			helper.assertTrue(menu.clickMenuButton(owner, ConveyorSorterMenu.BUTTON_CLEAR) && aboard.filter().isEmpty(), "le propriétaire vide le filtre");
			menu.setCarried(ItemStack.EMPTY);
			owner.closeContainer();
			ship.discard();

			// Base protégée du propriétaire : trieur et batterie à lui, batterie d'un étranger collée (même grille).
			BlockPos sorterPos = new BlockPos(5, 2, 1);
			Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.EAST_UP);
			ConveyorSorterBlockEntity based = helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class);
			based.setPlacer(ownerId, ownerName);
			based.setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
			BatteryBlockEntity mine = ShipToolGameTests.placeBattery(helper, sorterPos.above());
			mine.setPlacer(ownerId, ownerName);
			BatteryBlockEntity theirs = ShipToolGameTests.placeBattery(helper, sorterPos.south());
			theirs.setPlacer(outsider.getUUID(), outsider.getScoreboardName());
			GridContext world = ConstructionTests.context(helper, sorterPos);
			helper.assertTrue(!LogicPermissions.mayConfigure(outsider, world, helper.absolutePos(sorterPos)), "base protégée : l'étranger ne règle rien");
			helper.assertTrue(LogicPermissions.mayConfigure(owner, world, helper.absolutePos(sorterPos)), "base : le propriétaire règle");
			BlockState worldState = helper.getBlockState(sorterPos);
			BlockPos absolute = helper.absolutePos(sorterPos);
			worldState.useWithoutItem(level, outsider, new BlockHitResult(Vec3.atCenterOf(absolute), Direction.UP, absolute, false));
			helper.assertTrue(!(outsider.containerMenu instanceof ConveyorSorterMenu), "base : l'étranger n'ouvre pas l'écran");
			helper.assertValueEqual(act(theirs, based, "filter_clear"), ActionService.Result.REFUSED, "filter_clear d'un bloc étranger refusé");
			helper.assertTrue(based.filter().count() == 1, "filtre intact");
			helper.assertValueEqual(act(mine, based, "filter_clear"), ActionService.Result.OK, "filter_clear du propriétaire");
			helper.assertTrue(based.filter().isEmpty(), "filtre vidé par le propriétaire");

			// Zone protégée (mod de protection, UseBlockCallback) : même le poseur ne règle plus rien dans le monde.
			based.setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
			DENY_USE.add(ownerId);
			helper.assertTrue(!LogicPermissions.mayConfigure(owner, world, absolute), "zone protégée : le poseur ne règle rien");
			worldState.useWithoutItem(level, owner, new BlockHitResult(Vec3.atCenterOf(absolute), Direction.UP, absolute, false));
			helper.assertTrue(!(owner.containerMenu instanceof ConveyorSorterMenu), "zone protégée : pas d'écran");
			owner.openMenu(based);
			helper.assertTrue(owner.containerMenu instanceof ConveyorSorterMenu, "écran forcé");
			ConveyorSorterMenu claimed = (ConveyorSorterMenu) owner.containerMenu;
			claimed.setCarried(new ItemStack(Items.DIAMOND));
			claimed.clicked(1, 0, ContainerInput.PICKUP, owner);
			claimed.clicked(0, 0, ContainerInput.QUICK_MOVE, owner);
			helper.assertTrue(!claimed.clickMenuButton(owner, ConveyorSorterMenu.BUTTON_CLEAR), "zone protégée : bouton refusé");
			helper.assertTrue(based.filter().count() == 1 && based.filter().get(0).is(Items.COBBLESTONE), "zone protégée : filtre intact");
			claimed.setCarried(ItemStack.EMPTY);
			owner.closeContainer();
		} finally {
			DENY_USE.remove(ownerId);
			ConstructionTests.remove(helper, owner);
			ConstructionTests.remove(helper, outsider);
		}
		helper.succeed();
	}

	// --- Construction, logique ----------------------------------------------------------------------

	/**
	 * Palette Logistique ; la soudure depuis le squelette consomme exactement la liste ; fonctionnel au seuil critique seulement ; le
	 * meulage rend la liste.
	 */
	@GameTest(maxTicks = 60)
	public void sorterConstructionCost(GameTestHelper helper) {
		ConstructionDefinitions.Entry entry = ConstructionDefinitions.declared().stream().filter(e -> e.block() == ModBlocks.CONVEYOR_SORTER).findFirst()
			.orElse(null);
		helper.assertTrue(entry != null && entry.category() == ConstructionDefinitions.Category.LOGISTICS, "palette Logistique : " + entry);
		Map<Item, Integer> expected = new HashMap<>();
		expected.put(ModItems.INTERIOR_PLATE, 4);
		expected.put(ModItems.CONSTRUCTION_COMPONENT, 3);
		expected.put(ModItems.SMALL_STEEL_TUBE, 3);
		expected.put(ModItems.MOTOR, 1);
		expected.put(ModItems.COMPUTER, 2);
		helper.assertValueEqual(ConstructionTests.listOf(ModBlocks.CONVEYOR_SORTER), expected, "liste du trieur");
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.CONVEYOR_SORTER);

		BlockPos target = new BlockPos(3, 1, 3);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			ConstructionTests.giveList(player, ModBlocks.CONVEYOR_SORTER);
			GridContext context = ConstructionTests.context(helper, target);
			BlockPos pos = helper.absolutePos(target);
			PlayerComponentSource source = new PlayerComponentSource(player);
			ConstructionService.PlaceResult placed = ConstructionService.placeFrame(context, pos, ModBlocks.CONVEYOR_SORTER.defaultBlockState(), source,
				player, ItemStack.EMPTY);
			helper.assertTrue(placed.placed(), "squelette refusé");
			ConstructionRules.WeldResult result = ConstructionTests.weld(context, pos, source, 5_000);
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(target)), BuildStage.COMPLETE, "soudé : " + result);
			for (Item item : expected.keySet()) {
				helper.assertValueEqual(ConstructionTests.count(player, item), 0, "consommé exactement : " + item);
			}
			ConveyorSorterBlockEntity sorter = helper.getBlockEntity(target, ConveyorSorterBlockEntity.class);
			helper.assertTrue(sorter.isFunctional(), "complet : fonctionnel");
			// Unité critique montée (intégrité bornée par les unités montées, invariant I1), soudée juste sous le seuil, puis au seuil.
			float critical = def.criticalIntegrity();
			int mounted = def.criticalUnit() + 1;
			ConstructionService.set(context, pos, new ConstructionState(mounted, critical - 1.0F));
			helper.assertTrue(!sorter.isFunctional(), "sous le seuil critique : hors service");
			helper.assertValueEqual(sorter.status(), SorterStatus.OUT_OF_SERVICE, "état hors service");
			ConstructionService.set(context, pos, new ConstructionState(mounted, critical));
			helper.assertTrue(sorter.isFunctional(), "au seuil critique : fonctionnel");
			ConstructionService.set(context, pos, new ConstructionState(def.unitCount(), def.maxIntegrity()));
			ConstructionTests.grind(context, pos, source, player, 20_000);
			helper.assertTrue(helper.getBlockState(target).isAir(), "meulé");
			for (Map.Entry<Item, Integer> unit : expected.entrySet()) {
				helper.assertValueEqual(ConstructionTests.count(player, unit.getKey()) + ground(helper, unit.getKey()), unit.getValue(),
					"rendu au meulage : " + unit.getKey());
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** {@code filter_clear}, {@code active}, {@code filter_count}, marche/arrêt. */
	@GameTest(maxTicks = 120)
	public void sorterLogicActionsAndProperties(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true);
		BatteryBlockEntity battery = helper.getBlockEntity(rig.sorterPos().above(), BatteryBlockEntity.class);
		rig.back().setItem(0, new ItemStack(Items.COBBLESTONE, 10));
		rig.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		rig.sorter().setFilterSlot(5, new ItemStack(Items.RAW_IRON));
		helper.assertValueEqual(property(rig.sorter(), "filter_count"), 2.0, "filter_count");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(property(rig.sorter(), "active"), 1.0, "active après un passage"))
			.thenExecute(() -> {
				helper.assertValueEqual(count(rig.front(), Items.COBBLESTONE), 10, "pierre passée");
				helper.assertValueEqual(rig.sorter().status(), SorterStatus.SORTING, "tri en cours");
			})
			.thenExecuteAfter(ConveyorSorterBlockEntity.ACTIVE_TICKS + 1, () -> {
				helper.assertValueEqual(property(rig.sorter(), "active"), 0.0, "inactif ensuite");
				helper.assertValueEqual(act(battery, rig.sorter(), "filter_clear"), ActionService.Result.OK, "filter_clear");
				helper.assertValueEqual(property(rig.sorter(), "filter_count"), 0.0, "filtre vidé");
				helper.assertValueEqual(act(battery, rig.sorter(), "filter_clear"), ActionService.Result.NO_EFFECT, "déjà vide");
				helper.assertValueEqual(act(battery, rig.sorter(), "off"), ActionService.Result.OK, "arrêt");
				helper.assertTrue(!rig.sorter().isEnabled() && rig.sorter().status() == SorterStatus.OFF, "à l'arrêt");
				helper.assertValueEqual(act(battery, rig.sorter(), "onoff"), ActionService.Result.OK, "marche");
				helper.assertTrue(rig.sorter().isEnabled(), "en marche");
			})
			.thenSucceed();
	}

	// --- Bout à bout --------------------------------------------------------------------------------

	/**
	 * Vaisseau minier : foreuse face à un mur de pierre et de minerai de fer, cargo, trieur réglé sur la pierre taillée (et la pierre),
	 * connecteur Éjecter vers l'extérieur. La pierre taillée part au sol devant le port et quitte les cargos ; le fer brut reste au
	 * cargo, aucun n'est éjecté.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 600)
	public void miningShipDrillSorterEject(GameTestHelper helper) {
		// Mur de 3 × 3 devant la foreuse (vaisseau en (1, 3, 6), foreuse en (3, 3, 6) vers l'est) : trois minerais de fer, six pierres.
		int stones = 0;
		int ores = 0;
		for (int y = 2; y <= 4; y++) {
			for (int z = 5; z <= 7; z++) {
				boolean ore = (y + z) % 3 == 0;
				helper.setBlock(new BlockPos(4, y, z), ore ? Blocks.IRON_ORE : Blocks.STONE);
				if (ore) {
					ores++;
				} else {
					stones++;
				}
			}
		}
		int expectedStones = stones;
		int expectedOres = ores;
		ShipBlockStorage storage = ShipToolGameTests.toolLine(ModBlocks.SHIP_DRILL);
		// Trieur au nord du cargo (arrière contre le cargo, avant au nord), connecteur Éjecter au nord du trieur, port vers le nord.
		BlockPos sorterLocal = new BlockPos(1, 0, -1);
		BlockPos connectorLocal = new BlockPos(1, 0, -2);
		Footprints.put(storage, ModBlocks.CONVEYOR_SORTER, sorterLocal, ShapeOrientation.NORTH_UP);
		storage.setBlockState(connectorLocal, ModBlocks.CONNECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		ShipToolGameTests.Rig rig = ShipToolGameTests.rig(helper, storage, new BlockPos(1, 3, 6));
		ConveyorSorterBlockEntity sorter = TopologyTests.hosted(helper, rig.ship(), sorterLocal, ConveyorSorterBlockEntity.class);
		sorter.setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		sorter.setFilterSlot(1, new ItemStack(Items.STONE));
		ConnectorBlockEntity connector = TopologyTests.hosted(helper, rig.ship(), connectorLocal, ConnectorBlockEntity.class);
		connector.setTransferMode(TransferMode.EJECT);
		helper.onEachTick(() -> helper.assertValueEqual(ground(helper, Items.RAW_IRON), 0, "aucun minerai éjecté"));
		BlockPos portWorld = helper.absolutePos(new BlockPos(2, 3, 4));
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertValueEqual(count(rig.cargo(), Items.RAW_IRON), expectedOres, "fer brut au cargo");
				helper.assertValueEqual(ground(helper, Items.COBBLESTONE), expectedStones, "pierre taillée au sol");
				helper.assertValueEqual(count(rig.cargo(), Items.COBBLESTONE), 0, "plus de pierre taillée dans le cargo");
			})
			.thenExecute(() -> {
				helper.assertValueEqual(ground(helper, Items.RAW_IRON), 0, "aucun minerai au sol");
				// Devant le port (au nord du connecteur), jamais derrière lui ni sur le vaisseau.
				for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(2.0))) {
					helper.assertTrue(item.getZ() < portWorld.getZ(), "objet éjecté hors de l'avant du port : " + item.position());
				}
				rig.ship().discard();
			})
			.thenSucceed();
	}

	// --- Revue du 2026-12-16 ------------------------------------------------------------------------

	/** Clic dans le menu ouvert par le vrai paquet du serveur ({@code handleContainerClick}). */
	private static void packetClick(ServerPlayer player, int slot, int button, ContainerInput input, int stateId) {
		AbstractContainerMenu menu = player.containerMenu;
		player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, stateId, (short) slot, (byte) button, input,
			new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
	}

	/**
	 * Chemin du paquet (revue M6) : objet pris dans l'inventaire puis posé sur un fantôme, indice d'emplacement invalide, numéro d'état
	 * périmé (resynchronisation complète), majuscule depuis l'inventaire : le filtre suit, rien n'est créé ni perdu.
	 */
	@GameTest(maxTicks = 40)
	public void sorterPacketClicksNeverDupe(GameTestHelper helper) {
		BlockPos sorterPos = new BlockPos(3, 2, 3);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.EAST_UP);
		ConveyorSorterBlockEntity sorter = helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 3), "packets-" + UUID.randomUUID().toString()
			.substring(0, 6));
		try {
			player.getInventory().setItem(9, new ItemStack(Items.DIAMOND, 10));
			player.getInventory().setItem(10, new ItemStack(Items.EMERALD, 3));
			player.openMenu(sorter);
			helper.assertTrue(player.containerMenu instanceof ConveyorSorterMenu, "écran ouvert");
			ConveyorSorterMenu menu = (ConveyorSorterMenu) player.containerMenu;
			Runnable conserved = () -> {
				helper.assertValueEqual(total(helper, player, Items.DIAMOND), 10, "diamants conservés");
				helper.assertValueEqual(total(helper, player, Items.EMERALD), 3, "émeraudes conservées");
			};
			int diamonds = slotOf(menu, Items.DIAMOND);
			packetClick(player, diamonds, 0, ContainerInput.PICKUP, menu.getStateId());
			helper.assertTrue(menu.getCarried().is(Items.DIAMOND), "diamants en main");
			packetClick(player, 0, 0, ContainerInput.PICKUP, menu.getStateId());
			helper.assertTrue(sorter.filter().get(0).is(Items.DIAMOND) && menu.getCarried().getCount() == 10, "fantôme posé, main intacte");
			packetClick(player, 500, 0, ContainerInput.PICKUP, menu.getStateId());
			packetClick(player, -5, 0, ContainerInput.QUICK_MOVE, menu.getStateId());
			helper.assertTrue(sorter.filter().count() == 1 && menu.getCarried().getCount() == 10, "indices invalides : rien");
			packetClick(player, 1, 0, ContainerInput.PICKUP, menu.getStateId() + 7);
			helper.assertTrue(sorter.filter().get(1).is(Items.DIAMOND) && menu.getCarried().getCount() == 10, "état périmé : traité, rien de pris");
			conserved.run();
			packetClick(player, diamonds, 0, ContainerInput.PICKUP, menu.getStateId());
			helper.assertTrue(menu.getCarried().isEmpty(), "diamants reposés");
			packetClick(player, slotOf(menu, Items.EMERALD), 0, ContainerInput.QUICK_MOVE, menu.getStateId());
			helper.assertTrue(sorter.filter().get(2).is(Items.EMERALD) && sorter.filter().count() == 3, "majuscule : fantôme ajouté");
			packetClick(player, 0, 0, ContainerInput.PICKUP, menu.getStateId());
			helper.assertTrue(sorter.filter().get(0).isEmpty() && menu.getCarried().isEmpty(), "main vide : fantôme effacé, rien rendu");
			conserved.run();
			player.closeContainer();
			conserved.run();
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Curseur de reprise (revue M4) : quatre sortes refusées par un avant plein devant une cinquième qu'il accepte encore. Sans
	 * curseur, chaque passage s'arrête sur les quatre refus et la cinquième ne passe jamais ; avec, le passage suivant reprend après.
	 */
	@GameTest(maxTicks = 100)
	public void sorterCursorAvoidsStarvation(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true);
		for (int slot = 1; slot < rig.front().getContainerSize(); slot++) {
			rig.front().setItem(slot, new ItemStack(Items.DIRT, 64));
		}
		rig.front().setItem(0, new ItemStack(Items.RAW_IRON, 1));
		List<Item> refused = List.of(Items.GRAVEL, Items.SAND, Items.ANDESITE, Items.DIORITE);
		for (int i = 0; i < refused.size(); i++) {
			rig.back().setItem(i, new ItemStack(refused.get(i), 10));
			rig.sorter().setFilterSlot(i, new ItemStack(refused.get(i)));
		}
		rig.back().setItem(refused.size(), new ItemStack(Items.RAW_IRON, 10));
		rig.sorter().setFilterSlot(refused.size(), new ItemStack(Items.RAW_IRON));
		helper.succeedWhen(() -> {
			helper.assertValueEqual(count(rig.front(), Items.RAW_IRON), 11, "fer passé derrière quatre sortes refusées");
			for (Item item : refused) {
				helper.assertValueEqual(count(rig.back(), item), 10, "sorte refusée restée : " + item);
			}
			helper.assertValueEqual(groundAll(helper), 0, "rien au sol");
		});
	}

	/**
	 * Pas de destination à l'avant (revue M3) : un tube qui ne mène qu'à un connecteur en mode normal (puits inactif) n'est pas
	 * « Côté avant plein » mais « Aucune destination à l'avant » ; rien ne bouge.
	 */
	@GameTest(maxTicks = 40)
	public void sorterNoDestinationAtTheFront(GameTestHelper helper) {
		BlockPos backPos = new BlockPos(1, 1, 1);
		BlockPos sorterPos = backPos.east();
		helper.setBlock(backPos, ModBlocks.SMALL_CARGO_CONTAINER);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.EAST_UP);
		ShipToolGameTests.placeBattery(helper, sorterPos.above());
		helper.setBlock(sorterPos.east(), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(sorterPos.east(2), DockingTests.connector(Direction.EAST));
		CargoContainerBlockEntity back = helper.getBlockEntity(backPos, CargoContainerBlockEntity.class);
		back.setItem(0, new ItemStack(Items.COBBLESTONE, 20));
		ConveyorSorterBlockEntity sorter = helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class);
		sorter.setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		helper.succeedWhen(() -> {
			helper.assertValueEqual(sorter.status().name(), "NO_DESTINATION", "rien ne peut recevoir à l'avant");
			helper.assertTrue(sorter.statusDetail().bad(), "alerte");
			helper.assertValueEqual(count(back, Items.COBBLESTONE), 20, "rien n'a bougé");
			helper.assertValueEqual(groundAll(helper), 0, "rien au sol");
		});
	}

	/**
	 * Deux trieurs de même phase (x à 10 blocs d'écart : même cycle) qui poussent vers un seul connecteur Éjecter (revue M3) : celui
	 * qui passe en second trouve la réserve de l'éjecteur vide et attend son tour, sans alerte « Côté avant plein » ; rien n'est perdu.
	 */
	@GameTest(structure = TopologyTests.WIDE, maxTicks = 100)
	public void sorterPacedByEjectorIsNotFrontFull(GameTestHelper helper) {
		List<ConveyorSorterBlockEntity> sorters = new java.util.ArrayList<>();
		List<CargoContainerBlockEntity> backs = new java.util.ArrayList<>();
		for (int x : new int[] {2, 12}) {
			BlockPos sorterPos = new BlockPos(x, 1, 5);
			helper.setBlock(sorterPos.south(), ModBlocks.SMALL_CARGO_CONTAINER);
			Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.NORTH_UP);
			ShipToolGameTests.placeBattery(helper, sorterPos.above());
			CargoContainerBlockEntity back = helper.getBlockEntity(sorterPos.south(), CargoContainerBlockEntity.class);
			for (int slot = 0; slot < 4; slot++) {
				back.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
			}
			ConveyorSorterBlockEntity sorter = helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class);
			sorter.setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
			sorters.add(sorter);
			backs.add(back);
		}
		for (int x = 2; x <= 12; x++) {
			helper.setBlock(new BlockPos(x, 1, 4), ModBlocks.CONVEYOR_TUBE);
		}
		BlockPos connectorPos = new BlockPos(7, 1, 3);
		helper.setBlock(connectorPos, DockingTests.connector(Direction.NORTH));
		helper.getBlockEntity(connectorPos, ConnectorBlockEntity.class).setTransferMode(TransferMode.EJECT);
		int[] ejected = {0};
		// Ramasse et compte les objets éjectés : chaque tick, et encore au début du bilan. Le harnais lance les tâches d'un même tick
		// (celles d'onEachTick, le bilan de runAfterDelay) dans l'ordre de sa table de hachage, donc au hasard : sans ce dernier
		// ramassage, un cycle du trieur tombé sur le tick du bilan laisse ses 32 objets au sol, pas encore comptés (480 au lieu de 512).
		Runnable sweep = () -> {
			for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(4.0))) {
				ejected[0] += entity.getItem().getCount();
				entity.discard();
			}
		};
		helper.onEachTick(sweep);
		helper.runAfterDelay(45, () -> {
			sweep.run();
			List<String> states = sorters.stream().map(sorter -> sorter.status().name()).toList();
			helper.assertTrue(states.contains("EJECT_PACED"), "un trieur attend la réserve de l'éjecteur : " + states);
			helper.assertTrue(!states.contains(SorterStatus.FRONT_FULL.name()), "jamais « Côté avant plein » : " + states);
			for (ConveyorSorterBlockEntity sorter : sorters) {
				helper.assertTrue(!sorter.statusDetail().bad(), "pas d'alerte : " + sorter.status());
			}
			int left = count(backs.get(0), Items.COBBLESTONE) + count(backs.get(1), Items.COBBLESTONE);
			helper.assertValueEqual(left + ejected[0], 512, "rien perdu");
			helper.succeed();
		});
	}

	/**
	 * Droits d'échange sous protection active (revue I3) : trieur de A contre le cargo arrière de B, rien ne passe ; cargo avant de
	 * B, refusé ; connecteur Éjecter de B collé au réseau plein d'une foreuse de A, la foreuse attend et rien n'est éjecté ; même
	 * montage avec un connecteur de A (témoin), la pierre part.
	 */
	@GameTest(environment = PROTECTION, structure = TopologyTests.WIDE, maxTicks = 100)
	public void sorterAndEjectRespectExchangeRights(GameTestHelper helper) {
		UUID ownerA = ShipToolGameTests.TOOL_OWNER;
		UUID ownerB = UUID.randomUUID();
		// Ligne 1 : cargo arrière de B.
		Rig stranger = rig(helper, new BlockPos(1, 1, 1), true);
		stranger.back().setPlacer(ownerB);
		stranger.sorter().setPlacer(ownerA);
		stranger.front().setPlacer(ownerA);
		helper.getBlockEntity(stranger.sorterPos().above(), BatteryBlockEntity.class).setPlacer(ownerA);
		stranger.back().setItem(0, new ItemStack(Items.COBBLESTONE, 20));
		stranger.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		// Ligne 2 : cargo avant de B.
		Rig refusedFront = rig(helper, new BlockPos(1, 1, 3), true);
		refusedFront.back().setPlacer(ownerA);
		refusedFront.sorter().setPlacer(ownerA);
		refusedFront.front().setPlacer(ownerB);
		helper.getBlockEntity(refusedFront.sorterPos().above(), BatteryBlockEntity.class).setPlacer(ownerA);
		refusedFront.back().setItem(0, new ItemStack(Items.COBBLESTONE, 20));
		refusedFront.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		// Ligne 3 : foreuse de A, cargo plein, connecteur Éjecter de B ; ligne 4 : même montage, connecteur de A.
		BlockPos strangerTool = new BlockPos(2, 1, 6);
		BlockPos ownTool = new BlockPos(2, 1, 10);
		ShipToolGameTests.WorldRig blocked = drillLine(helper, strangerTool, ownerB);
		ShipToolGameTests.WorldRig witness = drillLine(helper, ownTool, ownerA);
		AABB strangerExit = new AABB(helper.absolutePos(strangerTool.west().south())).inflate(3.0);
		AABB ownExit = new AABB(helper.absolutePos(ownTool.west().south())).inflate(3.0);
		helper.runAfterDelay(60, () -> {
			helper.assertValueEqual(count(stranger.back(), Items.COBBLESTONE), 20, "cargo arrière d'un autre : rien pris");
			helper.assertValueEqual(count(stranger.front(), Items.COBBLESTONE), 0, "rien passé");
			helper.assertValueEqual(count(refusedFront.back(), Items.COBBLESTONE), 20, "cargo avant d'un autre : rien pris");
			helper.assertValueEqual(count(refusedFront.front(), Items.COBBLESTONE), 0, "cargo avant d'un autre : rien reçu");
			helper.assertValueEqual(refusedFront.sorter().status(), SorterStatus.NO_DESTINATION, "aucune destination permise à l'avant");
			helper.assertBlockPresent(Blocks.STONE, strangerTool.east());
			helper.assertValueEqual(blocked.tool().status(), ShipToolStatus.CARGO_FULL, "la foreuse attend");
			helper.assertValueEqual(TopologyTests.droppedItems(helper, strangerExit, Items.COBBLESTONE), 0, "rien éjecté par le connecteur d'un autre");
			helper.assertBlockNotPresent(Blocks.STONE, ownTool.east());
			helper.assertTrue(TopologyTests.droppedItems(helper, ownExit, Items.COBBLESTONE) >= 1, "témoin : la pierre taillée est éjectée");
			helper.succeed();
		});
	}

	/** Foreuse du monde de {@link ShipToolGameTests#TOOL_OWNER} vers l'est, cargo plein à l'ouest, connecteur Éjecter au sud du cargo. */
	private static ShipToolGameTests.WorldRig drillLine(GameTestHelper helper, BlockPos toolPos, UUID connectorOwner) {
		ShipToolGameTests.WorldRig rig = ShipToolGameTests.worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		for (int slot = 0; slot < rig.cargo().getContainerSize(); slot++) {
			rig.cargo().setItem(slot, new ItemStack(Items.DIRT, 64));
		}
		BlockPos connectorPos = toolPos.west().south();
		helper.setBlock(connectorPos, DockingTests.connector(Direction.SOUTH));
		ConnectorBlockEntity connector = helper.getBlockEntity(connectorPos, ConnectorBlockEntity.class);
		connector.setPlacer(connectorOwner);
		connector.setTransferMode(TransferMode.EJECT);
		helper.setBlock(toolPos.east(), Blocks.STONE);
		return rig;
	}
}
