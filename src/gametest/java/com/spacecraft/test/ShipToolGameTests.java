package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.ItemSink;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.grid.conveyor.ItemTransfer;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionListService;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.tools.ShipToolBlockEntity;
import com.spacecraft.tools.ShipToolKind;
import com.spacecraft.tools.ShipToolSettings;
import com.spacecraft.tools.ShipToolStatus;
import com.spacecraft.tools.ShipTools;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Outils de vaisseau (P9_DESIGN §7, §18 « Lot 3 ») : briques (retrait vers un collecteur, contenu, listes et masses),
 * foreuse (vaisseau à 1,5 m/s dans la pierre : butin au cargo, total conservé, ni choc ni objet au sol ; cargo plein ; mods
 * de protection et faux joueur du propriétaire ; jamais de bloc de grille ni de vaisseau ; énergie, marche/arrêt et
 * actions ; coût de 4 foreuses, dans la pierre et dans des blocs construits ; zone de 3 × 3 du 2026-10-28 : tunnel exact d'un
 * vaisseau droit et d'un vaisseau tourné d'un quart de tour, tunnel sans trou d'un vaisseau en lacet de 45° et d'un vaisseau
 * incliné de 45°, foreuses côte à côte sans double comptage ; règle unique du 2026-12-16 : obsidienne, coffres vidés au cargo
 * ou laissés au sol (inconnu), cargo plein, boîte de Shulker, jamais une station, pas à travers un bloc non forable, portes et
 * lits une seule fois, 8 blocs au plus par tick ; revue du même jour : caisse d'un autre mod entière, rien de chargé au bord d'un
 * chunk non chargé, cargo plein réessayé à intervalles, contextes de grille lus hors de la mesure de coût), meuleuse (démonte un
 * autre vaisseau sans duplication, propriétaire et protections, jamais
 * sa construction), soudeuse (répare son vaisseau, construit les squelettes du monde et d'un autre vaisseau, composant
 * manquant), état détaillé au terminal de grille, foreuses équipées depuis la barre d'outils d'un poste (gâchette du pilote,
 * lot 2).
 */
public class ShipToolGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	/** Ligne de vaisseau : batterie, cargo, outil tourné vers l'est (positions locales). */
	static final BlockPos BATTERY = new BlockPos(0, 0, 0);
	static final BlockPos CARGO = new BlockPos(1, 0, 0);
	static final BlockPos TOOL = new BlockPos(2, 0, 0);
	/** Mesure du coût des foreuses : ticks de chauffe, puis ticks mesurés. */
	private static final int WARMUP_TICKS = 30;
	private static final int MEASURED_TICKS = 80;

	/** « Mod de protection » de test : positions monde dont la casse est refusée aux faux joueurs. */
	private static final Set<BlockPos> DENIED = ConcurrentHashMap.newKeySet();
	/** Demandes {@code BEFORE} des faux joueurs : position → nombre, et UUID du dernier demandeur. */
	private static final Map<BlockPos, Integer> ASKED = new ConcurrentHashMap<>();
	private static final Map<BlockPos, UUID> ASKED_BY = new ConcurrentHashMap<>();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
			if (player instanceof FakePlayer) {
				ASKED.merge(pos.immutable(), 1, Integer::sum);
				ASKED_BY.put(pos.immutable(), player.getUUID());
				return !DENIED.contains(pos);
			}
			return true;
		});
	}

	record Rig(ShipEntity ship, BatteryBlockEntity battery, CargoContainerBlockEntity cargo, ShipToolBlockEntity tool) {
	}

	record WorldRig(CargoContainerBlockEntity cargo, ShipToolBlockEntity tool) {
	}

	static BlockState facing(Block block, Direction facing) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	/** Batterie, cargo, outil vers l'est. */
	static ShipBlockStorage toolLine(Block tool) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(CARGO, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(TOOL, facing(tool, Direction.EAST));
		return storage;
	}

	/**
	 * Propriétaire des outils de test : sur le serveur de GameTest (multijoueur), un outil sans propriétaire ne travaille pas
	 * hors de sa grille (revue finale, I4).
	 */
	static final UUID TOOL_OWNER = UUID.fromString("5e5e5e5e-0000-4000-8000-000000000001");

	/** Vaisseau « ligne d'outil » : batterie chargée, outil en marche continue, propriétaire {@link #TOOL_OWNER}. */
	static Rig rig(GameTestHelper helper, ShipBlockStorage storage, BlockPos relativeOrigin) {
		ShipEntity ship = TopologyTests.spawn(helper, storage, relativeOrigin);
		ship.setOwner(TOOL_OWNER, "outilleur");
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, BATTERY, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, CARGO, CargoContainerBlockEntity.class);
		ShipToolBlockEntity tool = TopologyTests.hosted(helper, ship, TOOL, ShipToolBlockEntity.class);
		tool.setContinuous(true);
		return new Rig(ship, battery, cargo, tool);
	}

	/** Outil du monde en {@code toolPos} vers l'est, cargo à l'ouest, batterie chargée sur le cargo (facultative). */
	static WorldRig worldRig(GameTestHelper helper, Block block, BlockPos toolPos, boolean battery) {
		helper.setBlock(toolPos.west(), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(toolPos, facing(block, Direction.EAST));
		if (battery) {
			// Même propriétaire que l'outil : la batterie sert aussi de source aux actions (un bloc sans propriétaire ne commande
			// pas celui d'un autre, revue finale).
			placeBattery(helper, toolPos.west().above()).setPlacer(TOOL_OWNER);
		}
		ShipToolBlockEntity tool = helper.getBlockEntity(toolPos, ShipToolBlockEntity.class);
		tool.setPlacer(TOOL_OWNER);
		tool.setContinuous(true);
		return new WorldRig(helper.getBlockEntity(toolPos.west(), CargoContainerBlockEntity.class), tool);
	}

	static BatteryBlockEntity placeBattery(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		return battery;
	}

	/** Bloc d'armure légère seul, en vaisseau (palier et état donnés, null : complet). */
	private static ShipEntity armorShip(GameTestHelper helper, BlockPos relative, BuildStage stage, ConstructionState state) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, stage));
		ShipEntity ship = TopologyTests.spawn(helper, storage, relative);
		if (state != null) {
			ConstructionService.set(ship.gridContext(), BlockPos.ZERO, state);
		}
		return ship;
	}

	/** Squelette d'armure légère du monde (une plaque montée, 1 point). */
	private static void worldFrame(GameTestHelper helper, BlockPos relative) {
		helper.setBlock(relative, ModBlocks.LIGHT_ARMOR_BLOCK);
		ConstructionService.set(ConstructionTests.context(helper, relative), helper.absolutePos(relative), new ConstructionState(1, 1.0F));
	}

	/** Objets au sol dans la structure (et un peu autour). */
	private static int groundItems(GameTestHelper helper) {
		AABB area = new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(8, 8, 8)))).inflate(3.0);
		int total = 0;
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, area)) {
			total += entity.getItem().getCount();
		}
		return total;
	}

	private static ActionService.Result act(BatteryBlockEntity source, ShipToolBlockEntity tool, String action) {
		return ActionService.perform(source.gridContext(), new Agent.BlockAgent(source), new ActionSlot(new ActionTarget.BlockRef(tool.blockId()), action));
	}

	private static boolean complete(ShipEntity ship, BlockPos local) {
		return BuildStage.isComplete(ship.getBlockState(local)) && ship.getConstructionState(local) == null;
	}

	// --- L3.1 : briques ------------------------------------------------------------------------------------

	/**
	 * Les trois outils : listes et intégrités de P9_DESIGN §14, masses, block entity commune, face de travail sans accès de
	 * convoyeur ; marche continue et tampon sauvegardés puis relus.
	 */
	@GameTest
	public void shipToolBlocksAreDeclared(GameTestHelper helper) {
		Object[][] expected = {
			{ModBlocks.SHIP_DRILL, ShipToolKind.DRILL, 700.0F, 600.0F, 2500.0, 0.15},
			{ModBlocks.SHIP_WELDER, ShipToolKind.WELDER, 601.0F, 501.0F, 1500.0, 0.10},
			{ModBlocks.SHIP_GRINDER, ShipToolKind.GRINDER, 640.0F, 540.0F, 1500.0, 0.10}};
		int z = 1;
		for (Object[] row : expected) {
			Block block = (Block) row[0];
			ConstructionDefinition def = ConstructionDefinitions.get(block);
			helper.assertTrue(ConstructionDefinitions.isDeclared(block), "liste déclarée : " + block);
			helper.assertTrue(Math.abs(def.maxIntegrity() - (float) row[2]) < 1.0e-3, block + " : intégrité " + def.maxIntegrity());
			helper.assertTrue(Math.abs(def.criticalIntegrity() - (float) row[3]) < 1.0e-3, block + " : seuil " + def.criticalIntegrity());
			helper.assertValueEqual(BlockMass.of(block.defaultBlockState()), (double) row[4], block + " : masse");
			BlockPos pos = new BlockPos(1, 1, z);
			helper.setBlock(pos, facing(block, Direction.EAST));
			ShipToolBlockEntity tool = helper.getBlockEntity(pos, ShipToolBlockEntity.class);
			helper.assertValueEqual(tool.kind(), row[1], block + " : type");
			helper.assertValueEqual(tool.kind().definition().activeMW(), (double) row[5], block + " : puissance");
			BlockState state = helper.getBlockState(pos);
			helper.assertTrue(!ConveyorConnectable.connects(state, Direction.EAST) && ConveyorConnectable.connects(state, Direction.WEST)
				&& ConveyorConnectable.connects(state, Direction.UP), block + " : convoyeurs par toutes les faces sauf l'avant");
			z += 2;
		}
		ShipToolBlockEntity tool = helper.getBlockEntity(new BlockPos(1, 1, 1), ShipToolBlockEntity.class);
		tool.setContinuous(true);
		tool.setItem(3, new ItemStack(Items.COBBLESTONE, 12));
		CompoundTag saved = tool.saveWithoutMetadata(helper.getLevel().registryAccess());
		helper.assertTrue(saved.getBooleanOr(ShipToolBlockEntity.CONTINUOUS_KEY, false), "marche continue sauvegardée : " + saved);
		tool.setContinuous(false);
		tool.clearContent();
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			tool.loadWithComponents(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
		}
		helper.assertTrue(tool.isContinuous() && tool.getItem(3).is(Items.COBBLESTONE) && tool.getItem(3).getCount() == 12, "relu");
		tool.clearContent();
		helper.succeed();
	}

	/**
	 * Retrait vers un collecteur (étape L3.1) : le contenu d'un cargo retiré va au collecteur ; ce qu'il refuse (plein) est
	 * lâché au bloc, rien n'est perdu ; avec un collecteur qui prend tout, rien au sol.
	 */
	@GameTest
	public void removeToSinkKeepsContents(GameTestHelper helper) {
		BlockPos first = new BlockPos(1, 1, 1);
		BlockPos second = new BlockPos(5, 1, 5);
		for (BlockPos pos : List.of(first, second)) {
			helper.setBlock(pos, ModBlocks.SMALL_CARGO_CONTAINER);
			CargoContainerBlockEntity cargo = helper.getBlockEntity(pos, CargoContainerBlockEntity.class);
			cargo.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
			cargo.setItem(5, new ItemStack(Items.GOLD_INGOT, 20));
			cargo.setItem(9, new ItemStack(Items.DIRT, 10));
		}
		SimpleContainer small = new SimpleContainer(2);
		ItemSink limited = stack -> ItemTransfer.insert(small, 0, small.getContainerSize(), stack, false);
		ConstructionService.remove(ConstructionTests.context(helper, first), helper.absolutePos(first), limited);
		helper.assertBlockNotPresent(ModBlocks.SMALL_CARGO_CONTAINER, first);
		helper.assertValueEqual(TopologyTests.count(small, Items.IRON_INGOT), 64, "fer au collecteur");
		helper.assertValueEqual(TopologyTests.count(small, Items.GOLD_INGOT), 20, "or au collecteur");
		helper.assertValueEqual(TopologyTests.droppedItems(helper, new AABB(helper.absolutePos(first)).inflate(2.0), Items.DIRT), 10,
			"terre refusée, lâchée au bloc");

		SimpleContainer large = new SimpleContainer(27);
		ConstructionService.remove(ConstructionTests.context(helper, second), helper.absolutePos(second),
			stack -> ItemTransfer.insert(large, 0, large.getContainerSize(), stack, false));
		helper.assertValueEqual(TopologyTests.count(large, null), 94, "tout au collecteur");
		helper.assertValueEqual(TopologyTests.droppedItems(helper, new AABB(helper.absolutePos(second)).inflate(2.0), Items.DIRT), 0,
			"rien au sol");
		helper.succeed();
	}

	/**
	 * Retrait vers un collecteur d'un pupitre garni (audit de sécurité du 2026-12-05, 3.B1) : le livre, contenu gardé sans être un
	 * conteneur ({@code HeldContents}), va au collecteur comme le contenu d'un cargo, une seule fois (vanilla ne le lâche pas en plus
	 * au retrait du bloc).
	 */
	@GameTest
	public void removeToSinkTakesALecternBook(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		helper.setBlock(pos, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.HAS_BOOK, true));
		helper.getBlockEntity(pos, LecternBlockEntity.class).setBook(new ItemStack(Items.WRITABLE_BOOK));
		SimpleContainer collector = new SimpleContainer(9);
		ConstructionService.remove(ConstructionTests.context(helper, pos), helper.absolutePos(pos),
			stack -> ItemTransfer.insert(collector, 0, collector.getContainerSize(), stack, false));
		helper.assertBlockNotPresent(Blocks.LECTERN, pos);
		helper.assertValueEqual(TopologyTests.count(collector, Items.WRITABLE_BOOK), 1, "livre au collecteur");
		helper.assertValueEqual(TopologyTests.droppedItems(helper, new AABB(helper.absolutePos(pos)).inflate(2.0), Items.WRITABLE_BOOK), 0,
			"livre lâché en plus au sol (doublé)");
		helper.succeed();
	}

	// --- L3.2 : foreuse ------------------------------------------------------------------------------------

	/**
	 * Vaisseau batterie-cargo-foreuse lancé à 1,5 m/s vers l'est dans un massif de pierre 3 × 3 : la foreuse ouvre le passage
	 * avant le contact (le vaisseau garde sa vitesse, aucun bloc abîmé), chaque pierre minée est une pierre taillée au cargo
	 * (total conservé), rien au sol, la batterie a fourni l'énergie ; HUD : foreuse active, cargo entamé. 2 m/s jusqu'au
	 * 2026-10-28 : la zone de 3 × 3 fore 9 blocs par tranche au lieu de 5 au même débit, son rythme dans la pierre est
	 * ≈ 1,8 m/s (plus vite, le vaisseau bute sur la tranche suivante : {@link #drillDigsExactThreeByThreeTunnel}).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void shipDrillMinesIntoCargo(GameTestHelper helper) {
		List<BlockPos> stone = new ArrayList<>();
		for (int x = 4; x <= 7; x++) {
			for (int y = 2; y <= 4; y++) {
				for (int z = 2; z <= 4; z++) {
					BlockPos pos = new BlockPos(x, y, z);
					helper.setBlock(pos, Blocks.STONE);
					stone.add(pos);
				}
			}
		}
		Rig rig = rig(helper, toolLine(ModBlocks.SHIP_DRILL), new BlockPos(0, 3, 3));
		double stored = rig.battery().stored();
		double x0 = rig.ship().getTransform().position().x();
		rig.ship().setVelocity(new Vector3d(TUNNEL_SPEED, 0.0, 0.0));
		helper.runAfterDelay(4, () -> {
			ShipTools.Summary summary = ShipTools.summarize(rig.ship().blockEntityHost().blockEntities());
			helper.assertTrue(summary.present(ShipToolKind.DRILL) && summary.active(ShipToolKind.DRILL) && !summary.blocked(ShipToolKind.DRILL)
				&& !summary.present(ShipToolKind.WELDER), "résumé du HUD : foreuse active");
		});
		helper.runAfterDelay(30, () -> {
			try {
				int mined = (int) stone.stream().filter(pos -> helper.getBlockState(pos).isAir()).count();
				int cobble = TopologyTests.count(rig.cargo(), Items.COBBLESTONE);
				double advanced = rig.ship().getTransform().position().x() - x0;
				SpaceCraft.LOGGER.info("[ShipToolTest] foreuse en vol : {} pierres minées, {} au cargo, {} blocs parcourus, vitesse {}, état {}",
					mined, cobble, String.format(Locale.ROOT, "%.2f", advanced), rig.ship().getVelocity(), rig.tool().status());
				helper.assertTrue(mined >= 8, "pierres minées : " + mined);
				helper.assertValueEqual(cobble, mined, "pierre taillée au cargo = pierres minées (total conservé)");
				helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
				helper.assertTrue(advanced > 30 * TUNNEL_SPEED / 20.0 * 0.95 && rig.ship().getVelocity().x() > TUNNEL_SPEED * 0.97,
					"le vaisseau a traversé sans être freiné : " + advanced + " blocs, vitesse " + rig.ship().getVelocity());
				for (BlockPos local : List.of(BATTERY, CARGO, TOOL)) {
					helper.assertTrue(complete(rig.ship(), local), "bloc intact (aucun choc) : " + local);
				}
				helper.assertTrue(rig.battery().stored() < stored, "énergie consommée");
				ShipTools.Summary summary = ShipTools.summarize(rig.ship().blockEntityHost().blockEntities());
				helper.assertTrue(summary.cargoFill() > 0.0F && summary.cargoFill() < 1.0F, "remplissage du cargo : " + summary.cargoFill());
			} finally {
				rig.ship().discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Foreuse du monde, cargo plein de terre : la pierre reste en place (réseau d'abord), état « cargo plein », rien au sol ni
	 * au tampon ; une case libérée, la pierre est minée et rangée.
	 */
	@GameTest(maxTicks = 120)
	public void drillStopsWhenCargoFull(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		for (int slot = 0; slot < rig.cargo().getContainerSize(); slot++) {
			rig.cargo().setItem(slot, new ItemStack(Items.DIRT, 64));
		}
		helper.setBlock(toolPos.east(), Blocks.STONE);
		helper.runAfterDelay(40, () -> {
			helper.assertBlockPresent(Blocks.STONE, toolPos.east());
			helper.assertValueEqual(rig.tool().status(), ShipToolStatus.CARGO_FULL, "état");
			helper.assertValueEqual(PropertyRegistry.read(rig.tool(), "blocked").orElse(-1), 1.0, "propriété blocked");
			helper.assertValueEqual(terminalEntry(helper, toolPos, rig.tool()).status(),
				new StatusDetail.Status(ShipToolStatus.CARGO_FULL.translationKey(), "", true), "terminal : cargo plein");
			helper.assertTrue(rig.tool().isEmpty(), "rien au tampon");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
			rig.cargo().setItem(0, ItemStack.EMPTY);
		});
		helper.runAfterDelay(41, () -> helper.succeedWhen(() -> {
			helper.assertBlockNotPresent(Blocks.STONE, toolPos.east());
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.COBBLESTONE), 1, "pierre taillée rangée");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
		}));
	}

	/**
	 * Mod de protection : une pierre et un coffre garni refusés au faux joueur restent en place, le coffre avec son contenu
	 * (refus demandé une seule fois, mémorisé), les autres pierres sont minées ; le faux joueur porte l'UUID du poseur de la
	 * foreuse.
	 */
	@GameTest(maxTicks = 80)
	public void drillRespectsBreakEvent(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		UUID placer = UUID.randomUUID();
		rig.tool().setPlacer(placer);
		BlockPos denied = new BlockPos(3, 1, 4);
		BlockPos deniedChest = new BlockPos(3, 0, 2);
		// Lit dont la tête (case qui porte le butin) est refusée : le pied, foré d'abord, la demande ; la tête n'est plus redemandée.
		BlockPos bedFoot = new BlockPos(4, 2, 2);
		BlockPos bedHead = new BlockPos(4, 2, 3);
		List<BlockPos> allowed = List.of(new BlockPos(3, 1, 3), new BlockPos(4, 1, 3), new BlockPos(3, 2, 3));
		helper.setBlock(denied, Blocks.STONE);
		allowed.forEach(pos -> helper.setBlock(pos, Blocks.STONE));
		Container chest = chest(helper, deniedChest, null, new ItemStack(Items.DIAMOND, 4));
		BlockState bed = Blocks.BED.red().defaultBlockState().setValue(BedBlock.FACING, Direction.SOUTH);
		helper.setBlock(bedFoot, bed.setValue(BedBlock.PART, BedPart.FOOT));
		helper.setBlock(bedHead, bed.setValue(BedBlock.PART, BedPart.HEAD));
		BlockPos deniedAbs = helper.absolutePos(denied);
		BlockPos deniedChestAbs = helper.absolutePos(deniedChest);
		BlockPos bedHeadAbs = helper.absolutePos(bedHead);
		List.of(deniedAbs, deniedChestAbs, bedHeadAbs, helper.absolutePos(bedFoot)).forEach(ASKED::remove);
		DENIED.add(deniedAbs);
		DENIED.add(deniedChestAbs);
		DENIED.add(bedHeadAbs);
		helper.runAfterDelay(50, () -> {
			try {
				helper.assertBlockPresent(Blocks.STONE, denied);
				helper.assertBlockPresent(Blocks.CHEST, deniedChest);
				helper.assertValueEqual(TopologyTests.count(chest, Items.DIAMOND), 4, "contenu du coffre refusé");
				for (BlockPos pos : allowed) {
					helper.assertBlockNotPresent(Blocks.STONE, pos);
					helper.assertValueEqual(ASKED_BY.get(helper.absolutePos(pos)), placer, "faux joueur au propriétaire");
				}
				helper.assertValueEqual(ASKED.getOrDefault(deniedAbs, 0), 1, "refus demandé une fois, mémorisé");
				helper.assertValueEqual(ASKED.getOrDefault(deniedChestAbs, 0), 1, "refus du coffre demandé une fois, mémorisé");
				helper.assertBlockPresent(Blocks.BED.red(), bedFoot);
				helper.assertBlockPresent(Blocks.BED.red(), bedHead);
				helper.assertValueEqual(ASKED.getOrDefault(bedHeadAbs, 0), 1, "refus du lit (sa tête) demandé une fois, mémorisé");
				helper.assertValueEqual(ASKED.getOrDefault(helper.absolutePos(bedFoot), 0), 0, "casse demandée pour le pied du lit");
				helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.COBBLESTONE), allowed.size(), "butin des pierres permises");
				helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.CHEST) + TopologyTests.count(rig.cargo(), Items.DIAMOND), 0,
					"coffre refusé au cargo");
				helper.assertValueEqual(TopologyTests.count(rig.cargo(), Blocks.BED.red().asItem()), 0, "lit refusé au cargo");
				helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
			} finally {
				DENIED.remove(deniedAbs);
				DENIED.remove(deniedChestAbs);
				DENIED.remove(bedHeadAbs);
			}
			helper.succeed();
		});
	}

	/**
	 * Dans la zone d'une foreuse (règle unique du 2026-12-16) : armure du monde (grille), verre collé à la minuterie d'un autre
	 * joueur (bloc vanilla d'une station), bloc d'un autre vaisseau, bedrock (au premier rang, que rien ne cache : revue M3) et
	 * barrière : rien n'est touché ; seules la pierre et la terre sont minées. Marche continue lancée après 5 ticks : une station est
	 * indexée au tick qui suit sa pose.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void drillNeverTouchesGrids(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		rig.tool().setContinuous(false);
		BlockPos timer = new BlockPos(3, 0, 1);
		BlockPos glass = new BlockPos(3, 0, 2);
		helper.setBlock(new BlockPos(3, 1, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(timer, ModBlocks.TIMER_BLOCK);
		helper.getBlockEntity(timer, SEBlockEntity.class).setPlacer(UUID.randomUUID(), "inconnu");
		helper.setBlock(glass, Blocks.GLASS);
		BlockPos bedrock = new BlockPos(3, 0, 4);
		helper.setBlock(bedrock, Blocks.BEDROCK);
		helper.setBlock(new BlockPos(3, 2, 3), Blocks.BARRIER);
		helper.setBlock(new BlockPos(3, 1, 4), Blocks.STONE);
		helper.setBlock(new BlockPos(4, 1, 2), Blocks.DIRT);
		ShipEntity other = armorShip(helper, new BlockPos(4, 1, 4), BuildStage.COMPLETE, null);
		helper.runAfterDelay(5, () -> rig.tool().setContinuous(true));
		helper.runAfterDelay(45, () -> {
			try {
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(3, 1, 3));
				helper.assertBlockPresent(Blocks.GLASS, glass);
				helper.assertBlockPresent(ModBlocks.TIMER_BLOCK, timer);
				helper.assertBlockPresent(Blocks.BEDROCK, bedrock);
				helper.assertBlockPresent(Blocks.BARRIER, new BlockPos(3, 2, 3));
				helper.assertTrue(complete(other, BlockPos.ZERO), "bloc de l'autre vaisseau intact");
				helper.assertBlockNotPresent(Blocks.STONE, new BlockPos(3, 1, 4));
				helper.assertBlockNotPresent(Blocks.DIRT, new BlockPos(4, 1, 2));
				helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.COBBLESTONE), 1, "pierre");
				helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.DIRT), 1, "terre");
				helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.GLASS), 0, "verre de la station");
				helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
			} finally {
				other.discard();
			}
			helper.succeed();
		});
	}

	/** Coffre posé au bloc relatif {@code pos}, garni des piles données (un emplacement sur trois), propriétaire donné. */
	private static Container chest(GameTestHelper helper, BlockPos pos, @Nullable BlockOwner owner, ItemStack... stacks) {
		helper.setBlock(pos, Blocks.CHEST);
		BlockEntity blockEntity = helper.getBlockEntity(pos, BlockEntity.class);
		ContainerOwnership.setOwner(blockEntity, owner);
		Container container = (Container) blockEntity;
		for (int slot = 0; slot < stacks.length; slot++) {
			container.setItem(slot * 3, stacks[slot]);
		}
		return container;
	}

	/** Objets {@code item} au sol dans la structure (et un peu autour). */
	private static int groundItems(GameTestHelper helper, Item item) {
		AABB area = new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(8, 8, 8)))).inflate(3.0);
		return TopologyTests.droppedItems(helper, area, item);
	}

	/** Contenu porté par la boîte de Shulker rangée dans {@code container} : objet → nombre (vide si aucune boîte). */
	private static Map<Item, Integer> shulkerContents(Container container) {
		Map<Item, Integer> result = new LinkedHashMap<>();
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (stack.is(Items.SHULKER_BOX)) {
				stack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).nonEmptyItemCopyStream()
					.forEach(inner -> result.merge(inner.getItem(), inner.getCount(), Integer::sum));
			}
		}
		return result;
	}

	/**
	 * Plus de plafond de dureté (2026-12-16) : la foreuse de vaisseau fore l'obsidienne (dureté 50) en {@code dureté / débit}
	 * ticks (42 à 1,2 point par tick), à un tick près, et range un bloc d'obsidienne au cargo. Ticks de la foreuse enchaînés
	 * dans un même tick du jeu, une fois la foreuse alimentée.
	 */
	@GameTest(maxTicks = 40)
	public void shipDrillTakesObsidianInTimeByHardness(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		BlockPos target = toolPos.east();
		helper.runAfterDelay(5, () -> {
			ShipToolBlockEntity tool = rig.tool();
			GridContext context = tool.gridContext();
			helper.assertTrue(context != null, "foreuse sans grille");
			helper.setBlock(target, Blocks.OBSIDIAN);
			double hardness = helper.getBlockState(target).getDestroySpeed(helper.getLevel(), helper.absolutePos(target));
			int expected = (int) Math.ceil(hardness / ShipToolSettings.drillRatePerTick - 1.0e-9);
			int ticks = 0;
			while (ticks < 200 && !helper.getBlockState(target).isAir()) {
				tool.serverTick(context);
				ticks++;
			}
			helper.assertBlockNotPresent(Blocks.OBSIDIAN, target);
			helper.assertTrue(Math.abs(ticks - expected) <= 1, "obsidienne forée en " + ticks + " ticks, attendu " + expected);
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.OBSIDIAN), 1, "bloc d'obsidienne au cargo");
			helper.succeed();
		});
	}

	/** Coffre garni dans la zone : foré, le coffre et tout son contenu rangés au cargo ; rien au sol ni au tampon. */
	@GameTest(maxTicks = 80)
	public void shipDrillEmptiesAChestIntoCargo(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		BlockPos target = new BlockPos(3, 1, 4);
		chest(helper, target, null, new ItemStack(Items.IRON_INGOT, 10), new ItemStack(Items.APPLE, 3));
		helper.succeedWhen(() -> {
			helper.assertBlockNotPresent(Blocks.CHEST, target);
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.CHEST), 1, "coffre au cargo");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.IRON_INGOT), 10, "fer du coffre au cargo");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.APPLE), 3, "pommes du coffre au cargo");
			helper.assertTrue(rig.tool().isEmpty(), "rien au tampon");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
		});
	}

	/**
	 * Cargo plein de terre : le coffre garni reste en place avec son contenu (réseau d'abord : le coffre et son contenu doivent
	 * entrer en entier), état « cargo plein », rien au sol ni au tampon ; essais espacés (revue I3) : la casse n'est redemandée
	 * qu'une fois toutes les {@link ShipToolSettings#drillCargoRetryInterval} ticks, pas à chaque tick ; une case libérée ne suffit
	 * pas (trois piles) : rien n'y est transféré ; le cargo vidé, le coffre est foré et rangé avec son contenu.
	 */
	@GameTest(maxTicks = 140)
	public void shipDrillLeavesAChestWhenCargoIsFull(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		for (int slot = 0; slot < rig.cargo().getContainerSize(); slot++) {
			rig.cargo().setItem(slot, new ItemStack(Items.DIRT, 64));
		}
		BlockPos target = toolPos.east();
		Container chest = chest(helper, target, null, new ItemStack(Items.IRON_INGOT, 10), new ItemStack(Items.APPLE, 3));
		BlockPos targetAbs = helper.absolutePos(target);
		ASKED.remove(targetAbs);
		helper.runAfterDelay(40, () -> {
			helper.assertBlockPresent(Blocks.CHEST, target);
			helper.assertValueEqual(rig.tool().status(), ShipToolStatus.CARGO_FULL, "état, cargo plein");
			helper.assertValueEqual(TopologyTests.count(chest, null), 13, "contenu du coffre, cargo plein");
			helper.assertTrue(rig.tool().isEmpty(), "rien au tampon");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
			int asked = ASKED.getOrDefault(targetAbs, 0);
			int bound = 40 / ShipToolSettings.drillCargoRetryInterval + 1;
			helper.assertTrue(asked >= 1 && asked <= bound, "casse du coffre demandée " + asked + " fois en 40 ticks, au plus " + bound);
			rig.cargo().setItem(0, ItemStack.EMPTY);
		});
		helper.runAfterDelay(70, () -> {
			helper.assertBlockPresent(Blocks.CHEST, target);
			helper.assertValueEqual(rig.tool().status(), ShipToolStatus.CARGO_FULL, "état, une case libre");
			helper.assertValueEqual(TopologyTests.count(chest, null), 13, "contenu du coffre, une case libre");
			helper.assertTrue(rig.cargo().getItem(0).isEmpty(), "transfert partiel dans la case libre : " + rig.cargo().getItem(0));
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol, une case libre");
			rig.cargo().clearContent();
		});
		helper.runAfterDelay(71, () -> helper.succeedWhen(() -> {
			helper.assertBlockNotPresent(Blocks.CHEST, target);
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.CHEST), 1, "coffre au cargo");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.IRON_INGOT), 10, "fer du coffre au cargo");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.APPLE), 3, "pommes du coffre au cargo");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
		}));
	}

	/** Boîte de Shulker garnie : forée entière, rangée au cargo avec son contenu dedans ; rien de sorti, rien au sol. */
	@GameTest(maxTicks = 80)
	public void shipDrillKeepsShulkerContentsInTheBox(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		BlockPos target = toolPos.east();
		helper.setBlock(target, Blocks.SHULKER_BOX);
		Container box = (Container) helper.getBlockEntity(target, BlockEntity.class);
		box.setItem(0, new ItemStack(Items.EMERALD, 9));
		box.setItem(4, new ItemStack(Items.COBBLESTONE, 64));
		helper.succeedWhen(() -> {
			helper.assertBlockNotPresent(Blocks.SHULKER_BOX, target);
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.SHULKER_BOX), 1, "boîte de Shulker au cargo");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.EMERALD), 0, "émeraudes sorties de la boîte");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.COBBLESTONE), 0, "pierre sortie de la boîte");
			helper.assertValueEqual(shulkerContents(rig.cargo()), Map.of(Items.EMERALD, 9, Items.COBBLESTONE, 64), "contenu de la boîte");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
		});
	}

	/**
	 * Revue du chantier des foreuses (I1) : caisse d'un « autre mod » ({@link KeepingCrate}, block entity inconnue dont la table de
	 * butin recopie l'inventaire dans l'objet rendu) garnie de 5 diamants et 3 émeraudes : forée dans l'ordre d'un joueur (retrait,
	 * puis butin), le contenu sort une fois, dans le tonneau rangé au cargo (contre-revue M-d) ; rien au sol ni au tampon.
	 */
	@GameTest(maxTicks = 80)
	public void shipDrillKeepsAnotherModsCrateWhole(GameTestHelper helper) {
		WorldRig rig = crateRig(helper, KeepingCrate.block);
		helper.succeedWhen(() -> {
			crateCountedOnce(helper, rig, KeepingCrate.block);
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.BARREL), 1, "tonneau au cargo");
			helper.assertValueEqual(KeepingCrate.count(cargoItems(rig), Items.DIAMOND), 5, "diamants dans le tonneau au cargo");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
		});
	}

	/**
	 * Contre-revue (I-b) : caisse d'un autre mod qui recopie son contenu dans son objet ET le lâche au sol à son retrait : le
	 * contenu sort une seule fois au total (lâché au sol au retrait, exception documentée ; le tonneau, calculé après le retrait,
	 * au cargo et sans contenu).
	 */
	@GameTest(maxTicks = 80)
	public void shipDrillCountsASpillingCrateOnce(GameTestHelper helper) {
		WorldRig rig = crateRig(helper, KeepingCrate.spilling);
		helper.succeedWhen(() -> {
			crateCountedOnce(helper, rig, KeepingCrate.spilling);
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.BARREL), 1, "tonneau au cargo");
		});
	}

	/**
	 * Contre-revue (M-a) : caisse dont le retrait pose de la pierre taillée à sa place ({@code removeBlock} répond faux alors que la
	 * caisse est partie) : la casse compte comme faite, tonneau et contenu au cargo une fois ; la pierre posée est forée ensuite.
	 */
	@GameTest(maxTicks = 80)
	public void shipDrillDeliversACrateReplacedOnRemoval(GameTestHelper helper) {
		WorldRig rig = crateRig(helper, KeepingCrate.replacing);
		helper.succeedWhen(() -> {
			crateCountedOnce(helper, rig, KeepingCrate.replacing);
			helper.assertBlockNotPresent(Blocks.COBBLESTONE, new BlockPos(3, 1, 3));
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.BARREL), 1, "tonneau au cargo");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
		});
	}

	/** Foreuse du monde devant une caisse de test garnie de 5 diamants et 3 émeraudes. */
	private static WorldRig crateRig(GameTestHelper helper, Block crateBlock) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		BlockPos target = toolPos.east();
		helper.setBlock(target, crateBlock);
		Container crate = (Container) helper.getBlockEntity(target, BlockEntity.class);
		crate.setItem(0, new ItemStack(Items.DIAMOND, 5));
		crate.setItem(4, new ItemStack(Items.EMERALD, 3));
		return rig;
	}

	/** Emplacements du cargo de la foreuse. */
	private static List<ItemStack> cargoItems(WorldRig rig) {
		List<ItemStack> items = new ArrayList<>();
		for (int slot = 0; slot < rig.cargo().getContainerSize(); slot++) {
			items.add(rig.cargo().getItem(slot));
		}
		return items;
	}

	/** Caisse forée : contenu et tonneau comptés une fois (cargo et sol, contenu des objets compris), rien au tampon. */
	private static void crateCountedOnce(GameTestHelper helper, WorldRig rig, Block crateBlock) {
		helper.assertBlockNotPresent(crateBlock, new BlockPos(3, 1, 3));
		List<ItemStack> everything = cargoItems(rig);
		AABB area = new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(8, 8, 8)))).inflate(3.0);
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, area)) {
			everything.add(entity.getItem());
		}
		helper.assertTrue(rig.tool().isEmpty(), "rien au tampon");
		helper.assertValueEqual(KeepingCrate.count(everything, Items.DIAMOND), 5, "diamants de la caisse (doublés ou perdus)");
		helper.assertValueEqual(KeepingCrate.count(everything, Items.EMERALD), 3, "émeraudes de la caisse (doublées ou perdues)");
		helper.assertValueEqual(KeepingCrate.count(everything, Items.BARREL), 1, "objet de la caisse");
	}

	/** Chunk forcé loin de tout autre test, pour {@link #drillLeavesBlocksAcrossAnUnloadedChunkBorder}. */
	private static final ChunkPos FAR_ANCHOR = new ChunkPos(1563, -1563);

	/**
	 * Règle R5 (revues du chantier des foreuses, I2 et I-a) : loin de tout autre test, un chunk forcé A ; les chunks A + 1 et A + 2
	 * sont alors chargés (niveaux 32 et 33) et A + 3 ne l'est pas (niveau 34). Une case n'est forée que si son chunk et ses huit
	 * voisins sont chargés : toute case de A + 2 attend. Deux foreuses du monde, ticks enchaînés à la main :
	 * <ul>
	 *   <li>la première au bord est de A + 2, tournée vers A + 3 : une pierre en x local 14 ; un coffre garni en local 14 devant
	 *       une pierre en local 15 (son retrait lit la case à deux pas, à travers la pierre : comparateurs, I-a) ; une seconde
	 *       pierre en local 15 ; le pied d'un lit dont la tête est dans A + 3 ; la moitié garnie d'un coffre double dont l'autre
	 *       moitié (garnie aussi) y est ;</li>
	 *   <li>la seconde dans A + 1, tournée vers A + 2 (contre-revue M-d, branches de {@code DrillRules#footprint}) : une pierre
	 *       témoin en local 15 de A + 1, forée ; un lit dont la tête est en local 15 de A + 1 et le pied dans A + 2 (case
	 *       partenaire) ; un lit dont le pied est en local 15 et la tête dans A + 2 (case principale) ; la moitié garnie d'un
	 *       coffre double en local 15, l'autre moitié (garnie) dans A + 2 (autre moitié).</li>
	 * </ul>
	 * A + 3 déchargé : seule la pierre témoin est forée, tout le reste est en place avec son contenu, rien au sol, et le chunk A + 3
	 * n'est jamais chargé (vérifié après chaque tick). A + 3 forcé ensuite, et ses voisins chargés : tout est foré, une fois, et
	 * rangé aux cargos avec son contenu (la moitié du coffre restée dans A + 3 garde ses émeraudes), rien au sol.
	 */
	@GameTest(maxTicks = 900)
	public void drillLeavesBlocksAcrossAnUnloadedChunkBorder(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ChunkPos edge = new ChunkPos(FAR_ANCHOR.x() + 2, FAR_ANCHOR.z());
		ChunkPos beyond = new ChunkPos(FAR_ANCHOR.x() + 3, FAR_ANCHOR.z());
		int x = edge.getMinBlockX();
		int y = 300;
		int z = edge.getMinBlockZ() + 4;
		int z2 = edge.getMinBlockZ() + 10;
		// Première foreuse, au bord est de A + 2.
		BlockPos cargoPos = new BlockPos(x + 12, y, z);
		BlockPos toolPos = new BlockPos(x + 13, y, z);
		BlockPos stone = new BlockPos(x + 14, y, z);
		BlockPos chest14 = new BlockPos(x + 14, y - 1, z);
		BlockPos stone15 = new BlockPos(x + 15, y - 1, z);
		BlockPos foot = new BlockPos(x + 15, y, z);
		BlockPos head = new BlockPos(x + 16, y, z);
		BlockPos nearHalf = new BlockPos(x + 15, y + 1, z);
		BlockPos farHalf = new BlockPos(x + 16, y + 1, z);
		// Seconde foreuse, dans A + 1, tournée vers A + 2.
		BlockPos cargoPos2 = new BlockPos(x - 3, y, z2);
		BlockPos toolPos2 = new BlockPos(x - 2, y, z2);
		BlockPos control = new BlockPos(x - 1, y, z2 + 1);
		BlockPos headInside = new BlockPos(x - 1, y, z2);
		BlockPos footOutside = new BlockPos(x, y, z2);
		BlockPos footInside = new BlockPos(x - 1, y - 1, z2);
		BlockPos headOutside = new BlockPos(x, y - 1, z2);
		BlockPos halfInside = new BlockPos(x - 1, y + 1, z2);
		BlockPos halfOutside = new BlockPos(x, y + 1, z2);
		List<BlockPos> placed = List.of(cargoPos, toolPos, stone, chest14, stone15, foot, head, nearHalf, farHalf, cargoPos2, toolPos2, control,
			headInside, footOutside, footInside, headOutside, halfInside, halfOutside);
		Runnable release = () -> {
			level.setChunkForced(beyond.x(), beyond.z(), true);
			level.getChunk(beyond.x(), beyond.z());
			for (BlockPos pos : placed) {
				if (level.getBlockEntity(pos) instanceof Container container) {
					container.clearContent();
				}
			}
			for (BlockPos pos : placed) {
				level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
			}
			level.setChunkForced(beyond.x(), beyond.z(), false);
			level.setChunkForced(FAR_ANCHOR.x(), FAR_ANCHOR.z(), false);
		};
		AABB around = new AABB(Vec3.atCenterOf(new BlockPos(x - 3, y - 1, z)), Vec3.atCenterOf(new BlockPos(x + 16, y + 1, z2 + 1))).inflate(4.0);
		BlockState bed = Blocks.BED.red().defaultBlockState();
		// Façade au nord, moitié gauche à l'ouest : l'autre moitié est à l'est (ChestBlock#getConnectedDirection).
		BlockState chest = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
		helper.startSequence()
			.thenExecute(() -> {
				level.setChunkForced(FAR_ANCHOR.x(), FAR_ANCHOR.z(), true);
				level.setChunkForced(beyond.x(), beyond.z(), true);
				for (int chunkX = FAR_ANCHOR.x() + 1; chunkX <= beyond.x(); chunkX++) {
					level.getChunk(chunkX, edge.z());
				}
				level.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
				level.setBlock(toolPos, facing(ModBlocks.SHIP_DRILL, Direction.EAST), Block.UPDATE_ALL);
				level.setBlock(stone, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
				level.setBlock(chest14, Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);
				level.setBlock(stone15, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
				placeBed(level, foot, head, Direction.EAST, bed);
				level.setBlock(nearHalf, chest.setValue(ChestBlock.TYPE, ChestType.LEFT), Block.UPDATE_ALL);
				level.setBlock(farHalf, chest.setValue(ChestBlock.TYPE, ChestType.RIGHT), Block.UPDATE_ALL);
				((Container) level.getBlockEntity(chest14)).setItem(0, new ItemStack(Items.LAPIS_LAZULI, 7));
				((Container) level.getBlockEntity(nearHalf)).setItem(0, new ItemStack(Items.DIAMOND, 4));
				((Container) level.getBlockEntity(farHalf)).setItem(0, new ItemStack(Items.EMERALD, 3));
				level.setBlock(cargoPos2, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
				level.setBlock(toolPos2, facing(ModBlocks.SHIP_DRILL, Direction.EAST), Block.UPDATE_ALL);
				level.setBlock(control, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
				placeBed(level, footOutside, headInside, Direction.WEST, bed);
				placeBed(level, footInside, headOutside, Direction.EAST, bed);
				level.setBlock(halfInside, chest.setValue(ChestBlock.TYPE, ChestType.LEFT), Block.UPDATE_ALL);
				level.setBlock(halfOutside, chest.setValue(ChestBlock.TYPE, ChestType.RIGHT), Block.UPDATE_ALL);
				((Container) level.getBlockEntity(halfInside)).setItem(0, new ItemStack(Items.IRON_INGOT, 6));
				((Container) level.getBlockEntity(halfOutside)).setItem(0, new ItemStack(Items.GOLD_INGOT, 2));
				((ShipToolBlockEntity) level.getBlockEntity(toolPos)).setPlacer(TOOL_OWNER);
				((ShipToolBlockEntity) level.getBlockEntity(toolPos2)).setPlacer(TOOL_OWNER);
				level.setChunkForced(beyond.x(), beyond.z(), false);
			})
			.thenWaitUntil(() -> {
				if (level.getChunkSource().getChunkNow(beyond.x(), beyond.z()) != null
					|| !chunksLoaded(level, FAR_ANCHOR.x(), edge.x(), edge.z())) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(level.getChunkSource().getChunkNow(beyond.x(), beyond.z()) == null, "chunk A + 3 encore chargé");
				helper.assertTrue(chunksLoaded(level, FAR_ANCHOR.x(), edge.x(), edge.z()), "chunks A à A + 2 pas encore chargés");
			})
			.thenExecute(() -> {
				boolean passed = false;
				try {
					List<ShipToolBlockEntity> tools = List.of((ShipToolBlockEntity) level.getBlockEntity(toolPos), (ShipToolBlockEntity) level.getBlockEntity(toolPos2));
					List<GridContext> contexts = contexts(tools);
					helper.assertTrue(contexts.get(0) != null && contexts.get(1) != null, "foreuse sans grille");
					tools.forEach(tool -> {
						tool.setContinuous(true);
						tool.onPowerSupplied(1.0);
					});
					for (int tick = 0; tick < 30; tick++) {
						for (int i = 0; i < tools.size(); i++) {
							tools.get(i).serverTick(contexts.get(i));
							helper.assertTrue(level.getChunkSource().getChunkNow(beyond.x(), beyond.z()) == null,
								"chunk A + 3 chargé par la foreuse " + (i + 1) + " (tick " + tick + ", état " + tools.get(i).status() + ")");
						}
					}
					for (int i = 0; i < tools.size(); i++) {
						tools.get(i).setContinuous(false);
						tools.get(i).serverTick(contexts.get(i));
					}
					CargoContainerBlockEntity cargo = (CargoContainerBlockEntity) level.getBlockEntity(cargoPos);
					CargoContainerBlockEntity cargo2 = (CargoContainerBlockEntity) level.getBlockEntity(cargoPos2);
					helper.assertTrue(level.getBlockState(control).isAir(), "pierre témoin de A + 1 non forée");
					helper.assertValueEqual(TopologyTests.count(cargo2, Items.COBBLESTONE), 1, "pierre témoin au cargo");
					helper.assertValueEqual(TopologyTests.count(cargo2, null), 1, "seule la pierre témoin au cargo de la seconde foreuse");
					helper.assertValueEqual(TopologyTests.count(cargo, null), 0, "rien au cargo de la première foreuse");
					for (BlockPos pos : List.of(stone, stone15)) {
						helper.assertTrue(level.getBlockState(pos).is(Blocks.STONE), "pierre de A + 2 forée : " + pos);
					}
					helper.assertTrue(level.getBlockState(chest14).is(Blocks.CHEST), "coffre en local 14 foré");
					helper.assertValueEqual(TopologyTests.count((Container) level.getBlockEntity(chest14), Items.LAPIS_LAZULI), 7, "lapis du coffre en local 14");
					for (BlockPos pos : List.of(foot, headInside, footOutside, footInside, headOutside)) {
						helper.assertTrue(level.getBlockState(pos).is(Blocks.BED.red()), "case de lit forée : " + pos + " " + level.getBlockState(pos));
					}
					helper.assertTrue(level.getBlockState(nearHalf).is(Blocks.CHEST), "moitié chargée du coffre forée : " + level.getBlockState(nearHalf));
					helper.assertValueEqual(TopologyTests.count((Container) level.getBlockEntity(nearHalf), Items.DIAMOND), 4, "diamants de la moitié chargée");
					helper.assertTrue(level.getBlockState(halfInside).is(Blocks.CHEST) && level.getBlockState(halfOutside).is(Blocks.CHEST), "coffre de A + 1 et A + 2 foré");
					helper.assertValueEqual(TopologyTests.count((Container) level.getBlockEntity(halfInside), Items.IRON_INGOT), 6, "fer de la moitié en A + 1");
					helper.assertValueEqual(TopologyTests.count((Container) level.getBlockEntity(halfOutside), Items.GOLD_INGOT), 2, "or de la moitié en A + 2");
					helper.assertValueEqual(level.getEntitiesOfClass(ItemEntity.class, around).size(), 0, "objets au sol");
					helper.assertTrue(level.getChunkSource().getChunkNow(beyond.x(), beyond.z()) == null, "chunk A + 3 chargé");
					level.setChunkForced(beyond.x(), beyond.z(), true);
					level.getChunk(beyond.x(), beyond.z());
					passed = true;
				} finally {
					if (!passed) {
						release.run();
					}
				}
			})
			.thenWaitUntil(() -> {
				if (!chunksLoaded(level, FAR_ANCHOR.x(), beyond.x() + 1, edge.z())) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(chunksLoaded(level, FAR_ANCHOR.x(), beyond.x() + 1, edge.z()), "chunks A à A + 4 pas encore chargés");
			})
			.thenExecute(() -> {
				try {
					List<ShipToolBlockEntity> tools = List.of((ShipToolBlockEntity) level.getBlockEntity(toolPos), (ShipToolBlockEntity) level.getBlockEntity(toolPos2));
					List<GridContext> contexts = contexts(tools);
					helper.assertTrue(contexts.get(0) != null && contexts.get(1) != null, "foreuse sans grille");
					for (int tick = 0; tick < 60; tick++) {
						for (int i = 0; i < tools.size(); i++) {
							tools.get(i).setContinuous(true);
							tools.get(i).onPowerSupplied(1.0);
							tools.get(i).serverTick(contexts.get(i));
						}
					}
					for (int i = 0; i < tools.size(); i++) {
						tools.get(i).setContinuous(false);
						tools.get(i).serverTick(contexts.get(i));
					}
					CargoContainerBlockEntity cargo = (CargoContainerBlockEntity) level.getBlockEntity(cargoPos);
					CargoContainerBlockEntity cargo2 = (CargoContainerBlockEntity) level.getBlockEntity(cargoPos2);
					for (BlockPos pos : List.of(stone, chest14, stone15, foot, head, nearHalf, headInside, footOutside, footInside, headOutside, halfInside, halfOutside)) {
						helper.assertTrue(level.getBlockState(pos).isAir(), "case restée après le chargement de A + 3 : " + pos + " " + level.getBlockState(pos));
					}
					helper.assertTrue(level.getBlockState(farHalf).is(Blocks.CHEST), "moitié du coffre hors de la zone : " + level.getBlockState(farHalf));
					helper.assertValueEqual(TopologyTests.count((Container) level.getBlockEntity(farHalf), Items.EMERALD), 3, "émeraudes de la moitié hors de la zone");
					helper.assertValueEqual(TopologyTests.count(cargo, Items.COBBLESTONE), 2, "pierres de la première foreuse");
					helper.assertValueEqual(TopologyTests.count(cargo, Items.CHEST), 2, "coffres de la première foreuse");
					helper.assertValueEqual(TopologyTests.count(cargo, Blocks.BED.red().asItem()), 1, "lit de la première foreuse");
					helper.assertValueEqual(TopologyTests.count(cargo, Items.DIAMOND), 4, "diamants de la première foreuse");
					helper.assertValueEqual(TopologyTests.count(cargo, Items.LAPIS_LAZULI), 7, "lapis de la première foreuse");
					helper.assertValueEqual(TopologyTests.count(cargo, null), 16, "objets de la première foreuse");
					helper.assertValueEqual(TopologyTests.count(cargo2, Items.COBBLESTONE), 1, "pierre témoin");
					helper.assertValueEqual(TopologyTests.count(cargo2, Blocks.BED.red().asItem()), 2, "lits de la seconde foreuse");
					helper.assertValueEqual(TopologyTests.count(cargo2, Items.CHEST), 2, "coffres de la seconde foreuse");
					helper.assertValueEqual(TopologyTests.count(cargo2, Items.IRON_INGOT), 6, "fer de la seconde foreuse");
					helper.assertValueEqual(TopologyTests.count(cargo2, Items.GOLD_INGOT), 2, "or de la seconde foreuse");
					helper.assertValueEqual(TopologyTests.count(cargo2, null), 13, "objets de la seconde foreuse");
					helper.assertValueEqual(level.getEntitiesOfClass(ItemEntity.class, around).size(), 0, "objets au sol");
				} finally {
					release.run();
				}
			})
			.thenSucceed();
	}

	/** Lit posé pied puis tête, {@code facing} du pied vers la tête. */
	private static void placeBed(ServerLevel level, BlockPos foot, BlockPos head, Direction facing, BlockState bed) {
		BlockState oriented = bed.setValue(BedBlock.FACING, facing);
		level.setBlock(foot, oriented.setValue(BedBlock.PART, BedPart.FOOT), Block.UPDATE_ALL);
		level.setBlock(head, oriented.setValue(BedBlock.PART, BedPart.HEAD), Block.UPDATE_ALL);
	}

	/** Les chunks de {@code minX} à {@code maxX} sur les rangées {@code z - 1} à {@code z + 1} sont-ils tous chargés ? */
	private static boolean chunksLoaded(ServerLevel level, int minX, int maxX, int z) {
		for (int chunkX = minX; chunkX <= maxX; chunkX++) {
			for (int chunkZ = z - 1; chunkZ <= z + 1; chunkZ++) {
				if (level.getChunkSource().getChunkNow(chunkX, chunkZ) == null) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Protection active : le coffre d'un inconnu (ni le propriétaire de la foreuse ni son équipe) est foré, le coffre va au
	 * cargo, son contenu tombe au sol, comme à la pioche.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 80)
	public void shipDrillDropsAStrangersChestContents(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		BlockPos target = toolPos.east();
		chest(helper, target, new BlockOwner(UUID.randomUUID(), "inconnu"), new ItemStack(Items.IRON_INGOT, 10), new ItemStack(Items.APPLE, 3));
		helper.succeedWhen(() -> {
			helper.assertBlockNotPresent(Blocks.CHEST, target);
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.CHEST), 1, "coffre au cargo");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.IRON_INGOT) + TopologyTests.count(rig.cargo(), Items.APPLE), 0,
				"contenu de l'inconnu au cargo");
			helper.assertValueEqual(groundItems(helper, Items.IRON_INGOT), 10, "fer de l'inconnu au sol");
			helper.assertValueEqual(groundItems(helper, Items.APPLE), 3, "pommes de l'inconnu au sol");
			helper.assertValueEqual(groundItems(helper, Items.CHEST), 0, "coffre au sol");
		});
	}

	/**
	 * Station (2026-12-16) : verre collé à une minuterie et briques de pierre collées au verre, dans la zone, ne sont jamais
	 * forés ; des briques de pierre isolées, hors de toute station, le sont. Marche continue lancée après 5 ticks (station
	 * indexée au tick qui suit sa pose).
	 */
	@GameTest(maxTicks = 80)
	public void shipDrillNeverTouchesAStation(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		rig.tool().setContinuous(false);
		BlockPos timer = new BlockPos(5, 1, 3);
		BlockPos glass = new BlockPos(4, 1, 3);
		BlockPos bricks = new BlockPos(4, 2, 3);
		BlockPos lone = new BlockPos(3, 0, 2);
		helper.setBlock(timer, ModBlocks.TIMER_BLOCK);
		helper.setBlock(glass, Blocks.GLASS);
		helper.setBlock(bricks, Blocks.STONE_BRICKS);
		helper.setBlock(lone, Blocks.STONE_BRICKS);
		helper.runAfterDelay(5, () -> rig.tool().setContinuous(true));
		helper.runAfterDelay(45, () -> {
			helper.assertBlockPresent(ModBlocks.TIMER_BLOCK, timer);
			helper.assertBlockPresent(Blocks.GLASS, glass);
			helper.assertBlockPresent(Blocks.STONE_BRICKS, bricks);
			helper.assertBlockNotPresent(Blocks.STONE_BRICKS, lone);
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.STONE_BRICKS), 1, "briques isolées seules au cargo");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.GLASS), 0, "verre de la station au cargo");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
			helper.succeed();
		});
	}

	/**
	 * Pas de forage à travers un bloc non forable (2026-12-16) : armure légère au premier rang de la zone, coffre garni juste
	 * derrière : le coffre reste avec son contenu ; la pierre du second rang que rien ne cache est forée.
	 */
	@GameTest(maxTicks = 80)
	public void shipDrillDoesNotReachBehindAWall(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		BlockPos armor = new BlockPos(3, 1, 3);
		BlockPos behind = new BlockPos(4, 1, 3);
		BlockPos stone = new BlockPos(4, 1, 2);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
		Container chest = chest(helper, behind, null, new ItemStack(Items.DIAMOND, 4));
		helper.setBlock(stone, Blocks.STONE);
		helper.runAfterDelay(40, () -> {
			helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, armor);
			helper.assertBlockPresent(Blocks.CHEST, behind);
			helper.assertValueEqual(TopologyTests.count(chest, Items.DIAMOND), 4, "contenu du coffre derrière l'armure");
			helper.assertBlockNotPresent(Blocks.STONE, stone);
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.COBBLESTONE), 1, "pierre en vue");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.CHEST), 0, "coffre derrière l'armure au cargo");
			helper.succeed();
		});
	}

	/**
	 * Blocs de deux cases (défaut corrigé le 2026-12-16) : une porte en fer et un lit dans la zone sont forés en entier, une
	 * seule fois : une porte et un lit au cargo, rien au sol, les quatre cases vides.
	 */
	@GameTest(maxTicks = 80)
	public void shipDrillTakesDoorsAndBedsOnce(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		BlockPos lower = new BlockPos(3, 1, 4);
		BlockPos upper = new BlockPos(3, 2, 4);
		BlockPos foot = new BlockPos(3, 0, 2);
		BlockPos head = new BlockPos(4, 0, 2);
		helper.setBlock(lower, Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
		helper.setBlock(upper, Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
		BlockState bed = Blocks.BED.red().defaultBlockState().setValue(BedBlock.FACING, Direction.EAST);
		helper.setBlock(foot, bed.setValue(BedBlock.PART, BedPart.FOOT));
		helper.setBlock(head, bed.setValue(BedBlock.PART, BedPart.HEAD));
		helper.runAfterDelay(40, () -> {
			for (BlockPos pos : List.of(lower, upper, foot, head)) {
				helper.assertTrue(helper.getBlockState(pos).isAir(), "case non forée : " + pos.toShortString() + " " + helper.getBlockState(pos));
			}
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.IRON_DOOR), 1, "une porte en fer au cargo");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Blocks.BED.red().asItem()), 1, "un lit au cargo");
			helper.assertTrue(rig.tool().isEmpty(), "rien au tampon");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
			helper.succeed();
		});
	}

	/**
	 * Au plus {@link ShipToolSettings#drillMaxBreaksPerTick} blocs par tick et par foreuse (2026-12-16) : 18 plantes en pot
	 * (dureté nulle, sans support à garder) remplissent la zone ; chaque tick de la foreuse en abat 8 au plus (8, 8, 2), toutes
	 * finissent au cargo, pots et plantes, rien de perdu ni au sol.
	 */
	@GameTest(maxTicks = 40)
	public void shipDrillBreaksAtMostEightBlocksPerTick(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		List<BlockPos> cells = new ArrayList<>();
		for (int x = 3; x <= 4; x++) {
			for (int y = 0; y <= 2; y++) {
				for (int z = 2; z <= 4; z++) {
					cells.add(new BlockPos(x, y, z));
				}
			}
		}
		helper.runAfterDelay(5, () -> {
			ShipToolBlockEntity tool = rig.tool();
			GridContext context = tool.gridContext();
			helper.assertTrue(context != null, "foreuse sans grille");
			for (int i = 0; i < cells.size(); i++) {
				helper.setBlock(cells.get(i), i % 2 == 0 ? Blocks.POTTED_POPPY : Blocks.POTTED_FERN);
			}
			List<Integer> perTick = new ArrayList<>();
			int left = cells.size();
			for (int tick = 0; tick < 10 && left > 0; tick++) {
				tool.serverTick(context);
				int now = (int) cells.stream().filter(pos -> !helper.getBlockState(pos).isAir()).count();
				perTick.add(left - now);
				left = now;
			}
			SpaceCraft.LOGGER.info("[ShipToolTest] plantes en pot abattues par tick : {}", perTick);
			int cap = ShipToolSettings.drillMaxBreaksPerTick;
			helper.assertValueEqual(left, 0, "plantes en pot restantes après " + perTick);
			helper.assertTrue(perTick.stream().allMatch(count -> count <= cap), "plus de " + cap + " blocs en un tick : " + perTick);
			helper.assertValueEqual(perTick.getFirst(), cap, "premier tick plafonné : " + perTick);
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.FLOWER_POT), cells.size(), "pots au cargo");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.POPPY) + TopologyTests.count(rig.cargo(), Items.FERN), cells.size(),
				"plantes au cargo");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
			helper.succeed();
		});
	}

	/**
	 * Énergie, marche/arrêt et actions : sans batterie, la foreuse en marche continue demande 150 kW sans rien miner ; une
	 * batterie posée, elle mine ; {@code off} l'arrête (plus de demande) ; {@code use_toggle} la laisse en marche mais
	 * inutilisée ; {@code use_on} la relance.
	 */
	@GameTest(maxTicks = 200)
	public void drillPowerOnOffAndActions(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, false);
		ShipToolBlockEntity drill = rig.tool();
		for (int x = 3; x <= 4; x++) {
			for (int y = 0; y <= 2; y++) {
				for (int z = 2; z <= 4; z++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
				}
			}
		}
		BatteryBlockEntity[] battery = new BatteryBlockEntity[1];
		helper.runAfterDelay(15, () -> {
			helper.assertValueEqual(drill.status(), ShipToolStatus.NO_POWER, "sans énergie");
			helper.assertValueEqual(drill.demand(), BlockDefinitions.SHIP_DRILL.activeMW(), "demande en marche");
			helper.assertValueEqual(PropertyRegistry.read(drill, "active").orElse(-1), 1.0, "propriété active");
			helper.assertBlockPresent(Blocks.STONE, new BlockPos(3, 1, 3));
			battery[0] = placeBattery(helper, toolPos.west().above());
			// Source des actions : même propriétaire que la foreuse (revue finale, B1/I4).
			battery[0].setPlacer(TOOL_OWNER);
		});
		helper.runAfterDelay(60, () -> {
			helper.assertBlockNotPresent(Blocks.STONE, new BlockPos(3, 1, 3));
			helper.assertTrue(battery[0].stored() < battery[0].capacity(), "énergie prélevée");
			helper.assertValueEqual(act(battery[0], drill, "off"), ActionService.Result.OK, "arrêt par action");
		});
		int[] cobble = new int[1];
		helper.runAfterDelay(62, () -> {
			helper.assertValueEqual(drill.status(), ShipToolStatus.OFF, "à l'arrêt");
			helper.assertValueEqual(drill.demand(), 0.0, "aucune demande à l'arrêt");
			// Sphère regarnie : la suite doit avoir de quoi miner.
			for (int x = 3; x <= 4; x++) {
				for (int y = 0; y <= 2; y++) {
					for (int z = 2; z <= 4; z++) {
						helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
					}
				}
			}
			cobble[0] = TopologyTests.count(rig.cargo(), Items.COBBLESTONE);
			helper.assertValueEqual(act(battery[0], drill, "on"), ActionService.Result.OK, "remise en marche");
			helper.assertValueEqual(act(battery[0], drill, "use_toggle"), ActionService.Result.OK, "utilisation coupée");
		});
		helper.runAfterDelay(72, () -> {
			helper.assertValueEqual(drill.status(), ShipToolStatus.IDLE, "en marche, inutilisée");
			helper.assertValueEqual(PropertyRegistry.read(drill, "active").orElse(-1), 0.0, "inactive");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.COBBLESTONE), cobble[0], "rien miné à l'arrêt");
			helper.assertValueEqual(act(battery[0], drill, "use_on"), ActionService.Result.OK, "relance");
		});
		helper.runAfterDelay(73, () -> helper.succeedWhen(() ->
			helper.assertTrue(TopologyTests.count(rig.cargo(), Items.COBBLESTONE) > cobble[0], "relancée : elle mine")));
	}

	/**
	 * Coût : 4 foreuses du monde qui travaillent sans arrêt à plein débit (leur zone de 3 × 3, partagée deux à deux sur une
	 * colonne, est regarnie de pierre à chaque tick, hors mesure ; chacune casse ≈ 0,8 bloc par tick, débit inchangé par la
	 * zone de 3 × 3) ; {@value #MEASURED_TICKS} ticks mesurés après
	 * {@value #WARMUP_TICKS} ticks de chauffe, dans le lot isolé {@code ship_perf} (sans les autres tests) : médiane ≤ 0,6 ms
	 * pour les quatre (cible 0,2 ms, marge × 3) ; médiane, moyenne et pire tick au journal. Le coût est celui de la casse vanilla
	 * (butin, retrait du bloc), ≈ 80 µs par bloc. Un joueur sonde regarde : l'animation de minage (fissures, casses, gerbes :
	 * {@code DrillEffects}) lui est envoyée pendant la mesure et compte dans le coût. Contextes de grille lus avant la mesure
	 * ({@link #contexts}).
	 */
	@GameTest(environment = TopologyTests.SHIP_PERF, maxTicks = 160)
	public void fourDrillsFitTheBudget(GameTestHelper helper) {
		List<ShipToolBlockEntity> drills = new ArrayList<>();
		for (int z = 0; z <= 6; z++) {
			helper.setBlock(new BlockPos(0, 1, z), ModBlocks.SMALL_CARGO_CONTAINER);
		}
		placeBattery(helper, new BlockPos(0, 2, 0));
		for (int z = 0; z <= 6; z += 2) {
			helper.setBlock(new BlockPos(1, 1, z), facing(ModBlocks.SHIP_DRILL, Direction.EAST));
			ShipToolBlockEntity drill = helper.getBlockEntity(new BlockPos(1, 1, z), ShipToolBlockEntity.class);
			drill.setPlacer(TOOL_OWNER);
			drill.setContinuous(true);
			drills.add(drill);
		}
		List<BlockPos> rock = new ArrayList<>();
		for (int x = 2; x <= 3; x++) {
			for (int y = 0; y <= 2; y++) {
				for (int z = 0; z <= 7; z++) {
					rock.add(new BlockPos(x, y, z));
				}
			}
		}
		rock.forEach(pos -> helper.setBlock(pos, Blocks.STONE));
		PacketProbe witness = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(5, 1, 3), "temoin");
		List<Long> samples = new ArrayList<>();
		long[] window = {Long.MAX_VALUE, Long.MIN_VALUE};
		helper.onEachTick(() -> {
			long tick = helper.getTick();
			for (BlockPos pos : rock) {
				if (helper.getBlockState(pos).isAir()) {
					helper.setBlock(pos, Blocks.STONE);
				}
			}
			if (tick < WARMUP_TICKS || tick >= WARMUP_TICKS + MEASURED_TICKS) {
				return;
			}
			long gameTime = helper.getLevel().getGameTime();
			window[0] = Math.min(window[0], gameTime);
			window[1] = Math.max(window[1], gameTime);
			List<GridContext> contexts = contexts(drills);
			long start = System.nanoTime();
			for (int i = 0; i < drills.size(); i++) {
				if (contexts.get(i) != null) {
					drills.get(i).serverTick(contexts.get(i));
				}
			}
			samples.add(System.nanoTime() - start);
		});
		helper.runAfterDelay(WARMUP_TICKS + MEASURED_TICKS + 2, () -> {
			double mean = samples.stream().mapToLong(Long::longValue).average().orElse(0.0) / 1.0e6;
			List<Long> sorted = samples.stream().sorted().toList();
			double median = sorted.isEmpty() ? 0.0 : sorted.get(sorted.size() / 2) / 1.0e6;
			double worst = sorted.isEmpty() ? 0.0 : sorted.getLast() / 1.0e6;
			int cobble = 0;
			for (int z = 0; z <= 6; z++) {
				cobble += TopologyTests.count(helper.getBlockEntity(new BlockPos(0, 1, z), CargoContainerBlockEntity.class), Items.COBBLESTONE);
			}
			List<PacketProbe.Received> seen = witness.received().stream().filter(r -> r.tick() >= window[0] && r.tick() <= window[1]).toList();
			long cracks = seen.stream().filter(r -> r.packet() instanceof ClientboundBlockDestructionPacket).count();
			long breaks = seen.stream().filter(r -> r.packet() instanceof ClientboundLevelEventPacket event
				&& event.getType() == LevelEvent.PARTICLES_DESTROY_BLOCK).count();
			long particles = seen.stream().filter(r -> r.packet() instanceof ClientboundLevelParticlesPacket).count();
			witness.remove(helper);
			SpaceCraft.LOGGER.info("[ShipToolTest] 4 foreuses : médiane {} ms/tick, moyenne {} ms, pire {} ms sur {} ticks (cible 0,2 ms) ; {} blocs minés ; états {} ; "
				+ "témoin : {} fissures, {} casses, {} particules pendant la mesure",
				String.format(Locale.ROOT, "%.3f", median), String.format(Locale.ROOT, "%.3f", mean), String.format(Locale.ROOT, "%.3f", worst),
				samples.size(), cobble, drills.stream().map(ShipToolBlockEntity::status).toList(), cracks, breaks, particles);
			helper.assertTrue(cracks > 0 && breaks > 0, "animation de minage absente pendant la mesure : " + cracks + " fissures, " + breaks + " casses");
			helper.assertTrue(samples.size() >= MEASURED_TICKS - 2, "mesures : " + samples.size());
			helper.assertTrue(cobble >= 200, "les foreuses ont travaillé : " + cobble);
			helper.assertTrue(drills.stream().allMatch(drill -> drill.status() == ShipToolStatus.WORKING), "toutes au travail");
			helper.assertTrue(median <= 0.6, "coût médian " + median + " ms > 0,6 ms");
			helper.succeed();
		});
	}

	/**
	 * Contextes de grille des foreuses, lus hors mesure (revue du chantier des foreuses, I3) : la lecture passe par
	 * {@code StaticGridManager#gridAt}, qui fait le passage des grilles notées (une brique posée ou cassée, membre de grille, en
	 * note). En jeu, ce passage a lieu aussi pendant la phase des block entities, à la première lecture de grille qui suit le
	 * changement, donc par la block entity suivante, quelle qu'elle soit (contre-revue M-c) : c'est le coût du gestionnaire de
	 * grilles, à mesurer à part, pas celui des foreuses mesurées ici.
	 */
	static List<@Nullable GridContext> contexts(List<ShipToolBlockEntity> drills) {
		List<@Nullable GridContext> contexts = new ArrayList<>(drills.size());
		for (ShipToolBlockEntity drill : drills) {
			contexts.add(drill.gridContext());
		}
		return contexts;
	}

	/** Coffre de {@link #fourDrillsInBuiltBlocksFitTheBudget} regarni au plus tous les tant de ticks. */
	private static final int CHEST_PERIOD = 8;

	/**
	 * Coût dans des blocs construits (règle unique du 2026-12-16) : comme {@link #fourDrillsFitTheBudget}, mais la zone est de
	 * briques de pierre (blocs vanilla membres de grille, hors de toute station : chaque case passe par l'index des stations),
	 * avec un coffre garni de trois petites piles qui fusionnent au cargo, au premier coin de la zone d'une foreuse, regarni tous
	 * les {@value #CHEST_PERIOD} ticks (un coffre de temps en temps : foré sans cesse, il pèserait sur la médiane d'environ deux
	 * fois le coût d'une brique ; son contenu compté, médiane des ticks où un coffre est foré au journal) ; seules les cases qui
	 * touchent les foreuses sont de pierre (une brique collée à elles rejoindrait leur station). Zone et coffre regarnis, cargos
	 * vidés (objets comptés), contextes de grille lus ({@link #contexts} : passage de l'index des grilles que chaque brique posée ou
	 * cassée met en note), hors mesure ; dans le lot isolé {@code ship_perf} : médiane ≤ 0,6 ms pour les quatre ; médiane, moyenne
	 * et pire tick au journal.
	 */
	@GameTest(environment = TopologyTests.SHIP_PERF, maxTicks = 160)
	public void fourDrillsInBuiltBlocksFitTheBudget(GameTestHelper helper) {
		List<ShipToolBlockEntity> drills = new ArrayList<>();
		List<CargoContainerBlockEntity> cargos = new ArrayList<>();
		for (int z = 0; z <= 6; z++) {
			helper.setBlock(new BlockPos(0, 1, z), ModBlocks.SMALL_CARGO_CONTAINER);
			cargos.add(helper.getBlockEntity(new BlockPos(0, 1, z), CargoContainerBlockEntity.class));
		}
		placeBattery(helper, new BlockPos(0, 2, 0));
		for (int z = 0; z <= 6; z += 2) {
			helper.setBlock(new BlockPos(1, 1, z), facing(ModBlocks.SHIP_DRILL, Direction.EAST));
			ShipToolBlockEntity drill = helper.getBlockEntity(new BlockPos(1, 1, z), ShipToolBlockEntity.class);
			drill.setPlacer(TOOL_OWNER);
			drill.setContinuous(true);
			drills.add(drill);
		}
		// Premier coin de la zone de la foreuse en z = 4 (ordre de forage : coins de la première tranche, puis z et y croissants) :
		// zone regarnie à chaque tick, une foreuse ne quitte jamais ses premiers coins.
		BlockPos chestPos = new BlockPos(2, 0, 3);
		Map<BlockPos, Block> wall = new LinkedHashMap<>();
		for (int x = 2; x <= 3; x++) {
			for (int y = 0; y <= 2; y++) {
				for (int z = 0; z <= 7; z++) {
					BlockPos pos = new BlockPos(x, y, z);
					if (!pos.equals(chestPos)) {
						wall.put(pos, x == 2 && y == 1 && z % 2 == 0 ? Blocks.STONE : Blocks.STONE_BRICKS);
					}
				}
			}
		}
		wall.forEach(helper::setBlock);
		Runnable refillChest = () -> chest(helper, chestPos, null, new ItemStack(Items.IRON_NUGGET, 2), new ItemStack(Items.IRON_NUGGET, 2),
			new ItemStack(Items.IRON_NUGGET, 2));
		refillChest.run();
		PacketProbe witness = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(5, 1, 3), "temoin");
		List<Long> samples = new ArrayList<>();
		// Ticks mesurés où le coffre a été foré, et les autres (coût propre d'un coffre, au journal).
		List<Long> chestSamples = new ArrayList<>();
		List<Long> plainSamples = new ArrayList<>();
		long[] window = {Long.MAX_VALUE, Long.MIN_VALUE};
		int[] mined = {0, 0, 0};
		helper.onEachTick(() -> {
			long tick = helper.getTick();
			wall.forEach((pos, block) -> {
				if (helper.getBlockState(pos).isAir()) {
					helper.setBlock(pos, block);
				}
			});
			if (tick % CHEST_PERIOD == 0 && helper.getBlockState(chestPos).isAir()) {
				refillChest.run();
			}
			for (CargoContainerBlockEntity cargo : cargos) {
				mined[0] += TopologyTests.count(cargo, Items.STONE_BRICKS) + TopologyTests.count(cargo, Items.COBBLESTONE);
				mined[1] += TopologyTests.count(cargo, Items.CHEST);
				mined[2] += TopologyTests.count(cargo, Items.IRON_NUGGET);
				cargo.clearContent();
			}
			if (tick < WARMUP_TICKS || tick >= WARMUP_TICKS + MEASURED_TICKS) {
				return;
			}
			long gameTime = helper.getLevel().getGameTime();
			window[0] = Math.min(window[0], gameTime);
			window[1] = Math.max(window[1], gameTime);
			boolean chestBefore = helper.getBlockState(chestPos).is(Blocks.CHEST);
			List<GridContext> contexts = contexts(drills);
			long start = System.nanoTime();
			for (int i = 0; i < drills.size(); i++) {
				if (contexts.get(i) != null) {
					drills.get(i).serverTick(contexts.get(i));
				}
			}
			long sample = System.nanoTime() - start;
			samples.add(sample);
			(chestBefore && helper.getBlockState(chestPos).isAir() ? chestSamples : plainSamples).add(sample);
		});
		helper.runAfterDelay(WARMUP_TICKS + MEASURED_TICKS + 2, () -> {
			double mean = samples.stream().mapToLong(Long::longValue).average().orElse(0.0) / 1.0e6;
			List<Long> sorted = samples.stream().sorted().toList();
			double median = sorted.isEmpty() ? 0.0 : sorted.get(sorted.size() / 2) / 1.0e6;
			double worst = sorted.isEmpty() ? 0.0 : sorted.getLast() / 1.0e6;
			List<Long> chestSorted = chestSamples.stream().sorted().toList();
			List<Long> plainSorted = plainSamples.stream().sorted().toList();
			double chestMedian = chestSorted.isEmpty() ? 0.0 : chestSorted.get(chestSorted.size() / 2) / 1.0e6;
			double plainMedian = plainSorted.isEmpty() ? 0.0 : plainSorted.get(plainSorted.size() / 2) / 1.0e6;
			List<PacketProbe.Received> seen = witness.received().stream().filter(r -> r.tick() >= window[0] && r.tick() <= window[1]).toList();
			long breaks = seen.stream().filter(r -> r.packet() instanceof ClientboundLevelEventPacket event
				&& event.getType() == LevelEvent.PARTICLES_DESTROY_BLOCK).count();
			witness.remove(helper);
			SpaceCraft.LOGGER.info("[ShipToolTest] 4 foreuses dans des briques : médiane {} ms/tick, moyenne {} ms, pire {} ms sur {} ticks ; {} blocs, "
				+ "{} coffres ({} pépites) ; médiane des {} ticks avec un coffre foré {} ms, des {} autres {} ms ; états {} ; témoin : {} casses pendant la mesure",
				String.format(Locale.ROOT, "%.3f", median), String.format(Locale.ROOT, "%.3f", mean), String.format(Locale.ROOT, "%.3f", worst),
				samples.size(), mined[0], mined[1], mined[2], chestSamples.size(), String.format(Locale.ROOT, "%.3f", chestMedian), plainSamples.size(),
				String.format(Locale.ROOT, "%.3f", plainMedian), drills.stream().map(ShipToolBlockEntity::status).toList(), breaks);
			helper.assertTrue(breaks > 0, "animation de minage absente pendant la mesure");
			helper.assertTrue(samples.size() >= MEASURED_TICKS - 2, "mesures : " + samples.size());
			helper.assertTrue(mined[0] >= 200, "les foreuses ont travaillé : " + mined[0]);
			helper.assertTrue(mined[1] > 0 && mined[2] == 6 * mined[1], "coffres forés : " + mined[1] + ", pépites : " + mined[2]);
			helper.assertTrue(drills.stream().allMatch(drill -> drill.status() == ShipToolStatus.WORKING), "toutes au travail");
			helper.assertTrue(median <= 0.6, "coût médian " + median + " ms > 0,6 ms");
			helper.succeed();
		});
	}

	// --- Zone de 3 × 3 (2026-10-28) ------------------------------------------------------------------------------

	/**
	 * Vitesse des vaisseaux de tunnel : sous le rythme d'un tunnel de 3 × 3 dans la pierre (0,8 bloc par tick pour 9 blocs par
	 * bloc d'avance : ≈ 1,8 m/s).
	 */
	private static final double TUNNEL_SPEED = 1.5;
	/** Centre de la face avant de la foreuse de {@link #toolLine} (vers l'est), repère du vaisseau. */
	private static final Vec3 TOOL_FRONT = new Vec3(TOOL.getX() + 1.0, TOOL.getY() + 0.5, TOOL.getZ() + 0.5);
	/** Demi-côté de la section du tunnel (zone de 3 × 3) et profondeur de la zone devant la face avant. */
	private static final double TUNNEL_HALF_WIDTH = 1.5;
	private static final double TUNNEL_DEPTH = 2.0;
	/** Une case dont le centre est à moins de 0,05 bloc d'une borne du tunnel n'est pas jugée (vaisseaux tournés). */
	private static final double TUNNEL_MARGIN = 0.05;

	/** Pierre posée devant le vaisseau et la position de son centre dans le repère de la tête au départ. */
	private record Rock(BlockPos pos, double along, double across, double over) {
	}

	/**
	 * Vaisseau « ligne d'outil » (batterie, cargo, foreuse) tourné pour que la foreuse regarde vers {@code heading}, la foreuse
	 * centrée sur la case relative {@code drill}, lancé à {@link #TUNNEL_SPEED} le long de son axe dans un massif de pierre posé
	 * devant elle (centres à plus de 1,4 bloc de la face avant et à moins de 2,6 blocs de l'axe dans chaque direction
	 * transverse : le carré de 3 × 3 et une couronne), arrêté après {@code travel} blocs ; la foreuse finit alors sa zone.
	 * Vérifie, dans le repère de la tête au départ : toute pierre dont le centre est dans le prisme balayé (à moins de 1,5 de
	 * l'axe dans les deux directions transverses, de la face avant de départ à 2 blocs devant celle d'arrivée) est forée (aucun
	 * trou, aucun coin) ; aucune pierre au-delà (couronne, et plus loin que la portée) ; une pierre taillée au cargo par pierre
	 * forée, rien au sol ; le vaisseau n'a été ni freiné ni dévié ni abîmé. {@code aligned} : aucune pierre sur une borne, et le
	 * tunnel est fait de tranches de 9 blocs exactement.
	 */
	private static void tunnel(GameTestHelper helper, String label, Vec3 heading, BlockPos drill, double travel, boolean aligned) {
		Rig rig = rig(helper, toolLine(ModBlocks.SHIP_DRILL), drill.subtract(TOOL));
		ShipEntity ship = rig.ship();
		Vec3 direction = heading.normalize();
		Quaterniond rotation = new Quaterniond().rotationTo(1.0, 0.0, 0.0, direction.x, direction.y, direction.z);
		// Pose : la foreuse reste centrée sur sa case (rotation autour du centre de masse, puis translation).
		Vector3dc com = ship.getTransform().centerOfMass();
		Vector3d arm = rotation.transform(new Vector3d(TOOL.getX() + 0.5 - com.x(), TOOL.getY() + 0.5 - com.y(), TOOL.getZ() + 0.5 - com.z()));
		Vec3 drillCenter = Vec3.atCenterOf(helper.absolutePos(drill));
		ship.setPose(new Vector3d(drillCenter.x - arm.x, drillCenter.y - arm.y, drillCenter.z - arm.z), rotation);
		ShipTransform start = ship.getTransform();
		Vec3 front0 = start.toWorld(TOOL_FRONT);
		Vec3 axis = start.toWorldDir(new Vec3(1.0, 0.0, 0.0));
		Vec3 side = start.toWorldDir(new Vec3(0.0, 0.0, 1.0));
		Vec3 up = start.toWorldDir(new Vec3(0.0, 1.0, 0.0));
		helper.assertTrue(axis.distanceTo(direction) < 1.0e-9, "axe de la foreuse " + axis + " au lieu de " + direction);
		List<Rock> rocks = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			Vec3 d = Vec3.atCenterOf(helper.absolutePos(pos)).subtract(front0);
			double along = d.dot(axis);
			double across = d.dot(side);
			double over = d.dot(up);
			if (along >= 1.4 && Math.abs(across) <= 2.6 && Math.abs(over) <= 2.6) {
				helper.setBlock(pos, Blocks.STONE);
				rocks.add(new Rock(pos.immutable(), along, across, over));
			}
		}
		ship.setVelocity(new Vector3d(axis.x, axis.y, axis.z).mul(TUNNEL_SPEED));
		double[] stoppedAt = {Double.NaN};
		double[] slowest = {Double.MAX_VALUE};
		helper.onEachTick(() -> {
			if (!Double.isNaN(stoppedAt[0]) || ship.isRemoved()) {
				return;
			}
			slowest[0] = Math.min(slowest[0], ship.getVelocity().length());
			double advanced = ship.getTransform().toWorld(TOOL_FRONT).subtract(front0).dot(axis);
			if (advanced >= travel) {
				ship.setVelocity(new Vector3d());
				stoppedAt[0] = advanced;
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(!Double.isNaN(stoppedAt[0]), "vaisseau pas encore arrivé : " + ship.getTransform().position()))
			.thenWaitUntil(() -> helper.assertValueEqual(rig.tool().status(), ShipToolStatus.NO_TARGET, "zone finie"))
			.thenExecute(() -> {
				try {
					ShipTransform end = ship.getTransform();
					Vec3 moved = end.toWorld(TOOL_FRONT).subtract(front0);
					double advanced = moved.dot(axis);
					double drift = moved.subtract(axis.scale(advanced)).length();
					double turned = Math.toDegrees(Math.acos(Math.min(1.0, end.toWorldDir(new Vec3(1.0, 0.0, 0.0)).dot(axis))));
					double reach = advanced + TUNNEL_DEPTH;
					int mined = 0;
					int inside = 0;
					int unjudged = 0;
					Set<Long> slices = new HashSet<>();
					List<String> holes = new ArrayList<>();
					List<String> outside = new ArrayList<>();
					for (Rock rock : rocks) {
						boolean air = helper.getBlockState(rock.pos()).isAir();
						if (air) {
							mined++;
						}
						boolean surelyIn = rock.along() > TUNNEL_MARGIN && rock.along() < reach - TUNNEL_MARGIN
							&& Math.abs(rock.across()) < TUNNEL_HALF_WIDTH - TUNNEL_MARGIN && Math.abs(rock.over()) < TUNNEL_HALF_WIDTH - TUNNEL_MARGIN;
						boolean surelyOut = Math.abs(rock.across()) > TUNNEL_HALF_WIDTH + TUNNEL_MARGIN
							|| Math.abs(rock.over()) > TUNNEL_HALF_WIDTH + TUNNEL_MARGIN || rock.along() > reach + TUNNEL_MARGIN;
						String where = String.format(Locale.ROOT, "%s (axe %.2f, travers %.2f, dessus %.2f)", rock.pos().toShortString(), rock.along(),
							rock.across(), rock.over());
						if (surelyIn) {
							inside++;
							slices.add(Math.round(rock.along() * 1000.0));
							if (!air) {
								holes.add(where);
							}
						} else if (surelyOut) {
							if (air) {
								outside.add(where);
							}
						} else {
							unjudged++;
						}
					}
					int cobble = TopologyTests.count(rig.cargo(), Items.COBBLESTONE);
					SpaceCraft.LOGGER.info("[ShipToolTest] tunnel {} : {} pierres posées, {} forées, {} dans le prisme ({} tranches), {} non jugées, "
						+ "{} au cargo ; arrêt à {} blocs, avance {}, dérive {}, rotation {}°, vitesse mini {} m/s", label, rocks.size(), mined, inside,
						slices.size(), unjudged, cobble, String.format(Locale.ROOT, "%.3f", stoppedAt[0]), String.format(Locale.ROOT, "%.3f", advanced),
						String.format(Locale.ROOT, "%.4f", drift), String.format(Locale.ROOT, "%.3f", turned), String.format(Locale.ROOT, "%.3f", slowest[0]));
					helper.assertTrue(holes.isEmpty(), "tunnel " + label + " troué (pierres restées dans le prisme) : " + holes);
					helper.assertTrue(outside.isEmpty(), "tunnel " + label + " : pierres forées hors du carré ou au-delà de la portée : " + outside);
					helper.assertTrue(inside >= 18, "tunnel " + label + " trop court : " + inside + " pierres dans le prisme");
					if (aligned) {
						helper.assertValueEqual(unjudged, 0, "tunnel " + label + " : pierres sur une borne");
						helper.assertValueEqual(inside, 9 * slices.size(), "tunnel " + label + " : tranches de 3 × 3 exactement");
						helper.assertValueEqual(mined, inside, "tunnel " + label + " : forées = prisme");
					}
					helper.assertValueEqual(cobble, mined, "tunnel " + label + " : une pierre taillée au cargo par pierre forée");
					helper.assertValueEqual(groundItems(helper), 0, "tunnel " + label + " : rien au sol");
					helper.assertTrue(slowest[0] > TUNNEL_SPEED * 0.97, "tunnel " + label + " : vaisseau freiné, " + slowest[0] + " m/s");
					helper.assertTrue(drift < 0.02 && turned < 0.5, "tunnel " + label + " : vaisseau dévié (" + drift + " bloc, " + turned + "°)");
					for (BlockPos local : List.of(BATTERY, CARGO, TOOL)) {
						helper.assertTrue(complete(ship, local), "tunnel " + label + " : bloc intact (aucun choc) " + local);
					}
				} finally {
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau droit (foreuse vers l'est) lancé dans un massif de pierre de 5 × 5 de section : tunnel de 3 × 3 exactement, coins
	 * compris, couronne intacte, la tranche au-delà de la portée aussi.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void drillDigsExactThreeByThreeTunnel(GameTestHelper helper) {
		tunnel(helper, "droit", new Vec3(1.0, 0.0, 0.0), new BlockPos(2, 3, 3), 1.6, true);
	}

	/** Vaisseau tourné d'un quart de tour (foreuse vers le sud, axes du monde) : même tunnel de 3 × 3 exact. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void turnedDrillDigsThreeByThreeTunnel(GameTestHelper helper) {
		tunnel(helper, "quart de tour", new Vec3(0.0, 0.0, 1.0), new BlockPos(3, 3, 2), 1.6, true);
	}

	/** Vaisseau en lacet de 45° (foreuse vers le sud-est) : tunnel continu de 3 × 3 de section en diagonale, sans trou. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 160)
	public void yawedDrillTunnelHasNoHoles(GameTestHelper helper) {
		tunnel(helper, "lacet 45°", new Vec3(1.0, 0.0, 1.0), new BlockPos(2, 3, 2), 2.5, false);
	}

	/** Vaisseau incliné de 45° (foreuse vers l'est et le haut) : tunnel continu de 3 × 3 de section, montant, sans trou. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 160)
	public void tiltedDrillTunnelHasNoHoles(GameTestHelper helper) {
		tunnel(helper, "incliné 45°", new Vec3(1.0, 1.0, 0.0), new BlockPos(2, 2, 3), 2.5, false);
	}

	/**
	 * Deux foreuses du monde côte à côte (z = 2 et 3, vers l'est), chacune avec son cargo : leurs zones se recouvrent sur deux
	 * colonnes, garnies de minerai d'uranium (12 blocs), le reste de leurs zones de pierre (12 blocs), une couronne de pierre
	 * autour. Chaque bloc n'est cassé qu'une fois : 12 uranium bruts et 12 pierres taillées en tout dans les deux cargos,
	 * l'expérience de 12 minerais exactement (orbes regroupées, foreuses sans pilote), rien au sol, couronne et tranche au-delà
	 * intactes.
	 */
	@GameTest(maxTicks = 160)
	public void sideBySideDrillsCountEachBlockOnce(GameTestHelper helper) {
		List<BlockPos> shared = new ArrayList<>();
		List<BlockPos> own = new ArrayList<>();
		List<BlockPos> ring = new ArrayList<>();
		for (int x = 3; x <= 5; x++) {
			for (int y = 0; y <= 4; y++) {
				for (int z = 0; z <= 5; z++) {
					BlockPos pos = new BlockPos(x, y, z);
					boolean zone = x <= 4 && y >= 1 && y <= 3 && z >= 1 && z <= 4;
					if (zone && (z == 2 || z == 3)) {
						helper.setBlock(pos, ModBlocks.ore(OreType.URANIUM));
						shared.add(pos);
					} else {
						helper.setBlock(pos, Blocks.STONE);
						(zone ? own : ring).add(pos);
					}
				}
			}
		}
		WorldRig first = worldRig(helper, ModBlocks.SHIP_DRILL, new BlockPos(2, 2, 2), true);
		WorldRig second = worldRig(helper, ModBlocks.SHIP_DRILL, new BlockPos(2, 2, 3), true);
		AABB area = helper.getBounds().inflate(2.0);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(first.tool().status() == ShipToolStatus.NO_TARGET && second.tool().status() == ShipToolStatus.NO_TARGET,
				"foreuses au travail : " + first.tool().status() + ", " + second.tool().status()))
			.thenExecute(() -> {
				first.tool().setContinuous(false);
				second.tool().setContinuous(false);
			})
			.thenExecuteAfter(2, () -> {
				try {
					for (BlockPos pos : shared) {
						helper.assertTrue(helper.getBlockState(pos).isAir(), "minerai des colonnes partagées non foré : " + pos.toShortString());
					}
					for (BlockPos pos : own) {
						helper.assertTrue(helper.getBlockState(pos).isAir(), "pierre de la zone non forée : " + pos.toShortString());
					}
					for (BlockPos pos : ring) {
						helper.assertBlockPresent(Blocks.STONE, pos);
					}
					Item raw = ModItems.raw(OreType.URANIUM);
					int uranium = TopologyTests.count(first.cargo(), raw) + TopologyTests.count(second.cargo(), raw);
					int cobble = TopologyTests.count(first.cargo(), Items.COBBLESTONE) + TopologyTests.count(second.cargo(), Items.COBBLESTONE);
					int experience = OreExperienceGameTests.orbExperience(helper.getLevel(), area);
					int min = shared.size() * OreType.URANIUM.minExperience();
					int max = shared.size() * OreType.URANIUM.maxExperience();
					SpaceCraft.LOGGER.info("[ShipToolTest] foreuses côte à côte : {} uranium, {} pierres taillées (cargos {} et {}), {} points d'expérience",
						uranium, cobble, TopologyTests.count(first.cargo(), null), TopologyTests.count(second.cargo(), null), experience);
					helper.assertValueEqual(uranium, shared.size(), "uranium brut : une fois par bloc");
					helper.assertValueEqual(cobble, own.size(), "pierre taillée : une fois par bloc");
					helper.assertTrue(experience >= min && experience <= max, "expérience " + experience + " hors de [" + min + " ; " + max + "]");
					helper.assertValueEqual(first.tool().pendingExperience() + second.tool().pendingExperience(), 0, "expérience retenue");
					helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
				} finally {
					helper.getLevel().getEntitiesOfClass(ExperienceOrb.class, area).forEach(ExperienceOrb::discard);
				}
			})
			.thenSucceed();
	}

	// --- L3.3 : meuleuse ------------------------------------------------------------------------------------

	/**
	 * Meuleuse d'un vaisseau devant un autre vaisseau (armure, puis petit cargo contenant 10 lingots de fer) : tout est
	 * démonté ; le cargo de la meuleuse reçoit exactement les unités des deux listes et le contenu (aucune duplication),
	 * rien au sol, l'autre vaisseau disparaît.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void shipGrinderDismantlesOtherShip(GameTestHelper helper) {
		Rig rig = rig(helper, toolLine(ModBlocks.SHIP_GRINDER), new BlockPos(0, 3, 3));
		ShipBlockStorage target = new ShipBlockStorage();
		target.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		target.setBlockState(new BlockPos(1, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity other = TopologyTests.spawn(helper, target, new BlockPos(3, 3, 3));
		TopologyTests.hosted(helper, other, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class).setItem(4, new ItemStack(Items.IRON_INGOT, 10));
		Map<Item, Integer> expected = new java.util.HashMap<>(ConstructionTests.listOf(ModBlocks.LIGHT_ARMOR_BLOCK));
		ConstructionTests.listOf(ModBlocks.SMALL_CARGO_CONTAINER).forEach((item, count) -> expected.merge(item, count, Integer::sum));
		expected.merge(Items.IRON_INGOT, 10, Integer::sum);
		helper.succeedWhen(() -> {
			helper.assertTrue(other.isRemoved() || other.getStorage().isEmpty(), "autre vaisseau démonté");
			for (Map.Entry<Item, Integer> entry : expected.entrySet()) {
				helper.assertValueEqual(TopologyTests.count(rig.cargo(), entry.getKey()), entry.getValue(), "au cargo : " + entry.getKey());
			}
			int total = expected.values().stream().mapToInt(Integer::intValue).sum();
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), null), total, "rien de plus (aucune duplication)");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
			helper.assertTrue(complete(rig.ship(), TOOL) && complete(rig.ship(), CARGO), "la meuleuse ne touche pas son vaisseau");
			rig.ship().discard();
		});
	}

	/**
	 * Protection active : vaisseau A (meuleuse vers l'est, soudeuse vers le sud) ; devant la meuleuse, une armure d'un
	 * inconnu (démontée elle aussi depuis le 2026-10-21 : casser oui, fouiller non, docs/OWNERSHIP.md ; avant, épargnée), une
	 * armure du même propriétaire (démontée), une armure du monde refusée par un mod de protection (épargnée) ; devant la
	 * soudeuse, un squelette d'un inconnu (intact : souder reste réservé à l'équipage) et un du même propriétaire (soudé).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void toolsRespectOwnership(GameTestHelper helper) {
		UUID owner = UUID.randomUUID();
		UUID stranger = UUID.randomUUID();
		ShipBlockStorage storage = toolLine(ModBlocks.SHIP_GRINDER);
		BlockPos welderLocal = new BlockPos(1, 0, 1);
		storage.setBlockState(welderLocal, facing(ModBlocks.SHIP_WELDER, Direction.SOUTH));
		Rig rig = rig(helper, storage, new BlockPos(0, 2, 1));
		rig.ship().setOwner(owner, "proprio");
		ShipToolBlockEntity welder = TopologyTests.hosted(helper, rig.ship(), welderLocal, ShipToolBlockEntity.class);
		welder.setContinuous(true);
		rig.cargo().setItem(0, new ItemStack(ModItems.STEEL_PLATE, 10));

		ShipEntity foreign = armorShip(helper, new BlockPos(3, 2, 0), BuildStage.COMPLETE, null);
		foreign.setOwner(stranger, "inconnu");
		ShipEntity friendly = armorShip(helper, new BlockPos(3, 3, 1), BuildStage.COMPLETE, null);
		friendly.setOwner(owner, "proprio");
		BlockPos claimed = new BlockPos(4, 2, 1);
		helper.setBlock(claimed, ModBlocks.LIGHT_ARMOR_BLOCK);
		BlockPos claimedAbs = helper.absolutePos(claimed);
		DENIED.add(claimedAbs);
		ShipEntity foreignFrame = armorShip(helper, new BlockPos(1, 2, 3), BuildStage.FRAME, new ConstructionState(1, 1.0F));
		foreignFrame.setOwner(stranger, "inconnu");
		ShipEntity friendlyFrame = armorShip(helper, new BlockPos(1, 2, 4), BuildStage.FRAME, new ConstructionState(1, 1.0F));
		friendlyFrame.setOwner(owner, "proprio");
		List<ShipEntity> ships = List.of(rig.ship(), foreign, friendly, foreignFrame, friendlyFrame);
		helper.runAfterDelay(80, () -> {
			try {
				helper.assertTrue(foreign.isRemoved() || foreign.getStorage().isEmpty(), "armure d'un inconnu démontée (casser oui)");
				helper.assertTrue(friendly.isRemoved() || friendly.getStorage().isEmpty(), "armure du même propriétaire démontée");
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, claimed);
				helper.assertValueEqual(BuildStage.of(foreignFrame.getBlockState(BlockPos.ZERO)), BuildStage.FRAME, "squelette d'un inconnu intact");
				helper.assertTrue(complete(friendlyFrame, BlockPos.ZERO), "squelette du même propriétaire soudé");
				helper.assertValueEqual(TopologyTests.count(rig.cargo(), ModItems.STEEL_PLATE), 10 + 2 + 2 - 1, "plaques : +2 +2 meulées, −1 soudée");
			} finally {
				DENIED.remove(claimedAbs);
				ships.forEach(ShipEntity::discard);
			}
			helper.succeed();
		});
	}

	/**
	 * Jamais sa propre construction : une meuleuse de vaisseau devant deux armures de son vaisseau, et une meuleuse du monde
	 * devant une armure de sa grille statique, ne touchent à rien (« rien devant »).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void grinderIgnoresOwnConstruct(GameTestHelper helper) {
		ShipBlockStorage storage = toolLine(ModBlocks.SHIP_GRINDER);
		storage.setBlockState(new BlockPos(3, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(4, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		Rig rig = rig(helper, storage, new BlockPos(0, 5, 1));
		BlockPos toolPos = new BlockPos(2, 1, 4);
		WorldRig world = worldRig(helper, ModBlocks.SHIP_GRINDER, toolPos, true);
		helper.setBlock(toolPos.east(), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.runAfterDelay(40, () -> {
			try {
				helper.assertTrue(complete(rig.ship(), new BlockPos(3, 0, 0)) && complete(rig.ship(), new BlockPos(4, 0, 0)),
					"armures du vaisseau intactes");
				helper.assertValueEqual(rig.tool().status(), ShipToolStatus.NO_TARGET, "meuleuse de vaisseau : rien devant");
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, toolPos.east());
				helper.assertTrue(ConstructionTests.read(helper, toolPos.east()).integrity() >= 199.9F, "armure du monde intacte");
				helper.assertValueEqual(world.tool().status(), ShipToolStatus.NO_TARGET, "meuleuse du monde : rien devant");
				helper.assertTrue(TopologyTests.count(rig.cargo(), null) == 0 && TopologyTests.count(world.cargo(), null) == 0, "cargos vides");
			} finally {
				rig.ship().discard();
			}
			helper.succeed();
		});
	}

	// --- L3.4 : soudeuse ------------------------------------------------------------------------------------

	/**
	 * Soudeuse devant deux armures de son propre vaisseau, l'une endommagée (toutes ses plaques), l'autre en squelette :
	 * réparée et complétée avec les plaques du cargo (une seule consommée), rien au sol.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void shipWelderRepairsOwnShip(GameTestHelper helper) {
		ShipBlockStorage storage = toolLine(ModBlocks.SHIP_WELDER);
		BlockPos damaged = new BlockPos(3, 0, 0);
		BlockPos frame = new BlockPos(4, 0, 0);
		storage.setBlockState(damaged, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.DAMAGED));
		storage.setBlockState(frame, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		Rig rig = rig(helper, storage, new BlockPos(0, 3, 3));
		ConstructionService.set(rig.ship().gridContext(), damaged, new ConstructionState(2, 120.0F));
		ConstructionService.set(rig.ship().gridContext(), frame, new ConstructionState(1, 1.0F));
		helper.assertValueEqual(BuildStage.of(rig.ship().getBlockState(damaged)), BuildStage.DAMAGED, "endommagée au départ");
		rig.cargo().setItem(0, new ItemStack(ModItems.STEEL_PLATE, 5));
		helper.succeedWhen(() -> {
			helper.assertTrue(complete(rig.ship(), damaged), "armure réparée");
			helper.assertTrue(complete(rig.ship(), frame), "squelette complété");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), ModItems.STEEL_PLATE), 4, "une plaque consommée");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
			rig.ship().discard();
		});
	}

	/**
	 * Soudeuse de vaisseau devant un squelette du monde et un squelette d'un autre vaisseau (sans propriétaire) : les deux
	 * sont construits avec les plaques du cargo du vaisseau.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void shipWelderBuildsWorldAndShipFrames(GameTestHelper helper) {
		Rig rig = rig(helper, toolLine(ModBlocks.SHIP_WELDER), new BlockPos(0, 3, 3));
		rig.cargo().setItem(0, new ItemStack(ModItems.STEEL_PLATE, 5));
		BlockPos worldFrame = new BlockPos(3, 3, 4);
		worldFrame(helper, worldFrame);
		ShipEntity other = armorShip(helper, new BlockPos(4, 3, 3), BuildStage.FRAME, new ConstructionState(1, 1.0F));
		helper.succeedWhen(() -> {
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(worldFrame)), BuildStage.COMPLETE, "squelette du monde construit");
			helper.assertTrue(complete(other, BlockPos.ZERO), "squelette de l'autre vaisseau construit");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), ModItems.STEEL_PLATE), 3, "deux plaques consommées");
			rig.ship().discard();
			other.discard();
		});
	}

	/**
	 * Soudeuse du monde sans plaque dans son cargo, devant un squelette : état « Manque : plaque d'acier » (propriété
	 * {@code blocked}, état de l'écran) ; une plaque rangée, le bloc est achevé.
	 */
	@GameTest(maxTicks = 200)
	public void welderMissingComponentState(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		WorldRig rig = worldRig(helper, ModBlocks.SHIP_WELDER, toolPos, true);
		BlockPos frame = new BlockPos(4, 1, 3);
		worldFrame(helper, frame);
		helper.runAfterDelay(50, () -> {
			ShipToolBlockEntity welder = rig.tool();
			helper.assertValueEqual(welder.status(), ShipToolStatus.MISSING, "état");
			helper.assertValueEqual(welder.missing(), ModItems.STEEL_PLATE, "composant manquant");
			helper.assertValueEqual(PropertyRegistry.read(welder, "blocked").orElse(-1), 1.0, "propriété blocked");
			CompoundTag screen = BlockConfigService.screenState(welder).getCompoundOrEmpty(BlockConfigService.CUSTOM);
			helper.assertValueEqual(screen.getStringOr(BlockConfigService.STATUS, ""), ShipToolStatus.MISSING.translationKey(), "état de l'écran");
			helper.assertValueEqual(screen.getStringOr(BlockConfigService.STATUS_ARG, ""), ModItems.STEEL_PLATE.getDescriptionId(), "objet à l'écran");
			TerminalEntry entry = terminalEntry(helper, toolPos, welder);
			helper.assertValueEqual(entry.status(), new StatusDetail.Status(ShipToolStatus.MISSING.translationKey(),
				ModItems.STEEL_PLATE.getDescriptionId(), true), "terminal : « Manque : plaque d'acier »");
			helper.assertTrue(entry.has(TerminalEntry.EQUIPPABLE) && entry.has(TerminalEntry.HAS_ACTIONS), "terminal : équipable, actions");
			ConstructionState state = ConstructionTests.read(helper, frame);
			helper.assertTrue(state.mounted() == 1 && state.integrity() >= 99.9F, "soudé jusqu'au seuil de la plaque posée : " + state);
			rig.cargo().setItem(0, new ItemStack(ModItems.STEEL_PLATE, 1));
		});
		helper.runAfterDelay(51, () -> helper.succeedWhen(() -> {
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(frame)), BuildStage.COMPLETE, "achevé");
			helper.assertValueEqual(TopologyTests.count(rig.cargo(), ModItems.STEEL_PLATE), 0, "plaque consommée");
			helper.assertTrue(rig.tool().missing() == null, "plus rien ne manque");
		}));
	}

	/** Ligne du terminal de grille (instantané de la construction du bloc {@code relative}) pour {@code tool}. */
	private static TerminalEntry terminalEntry(GameTestHelper helper, BlockPos relative, ShipToolBlockEntity tool) {
		for (TerminalEntry entry : ConstructView.snapshot(ConstructionTests.context(helper, relative), null, null).entries()) {
			if (entry.blockId() == tool.blockId()) {
				return entry;
			}
		}
		throw helper.assertionException("outil absent du terminal");
	}

	// --- L3.5 : gâchette de la barre d'outils (branchement des lots 2 et 3) --------------------------------

	/** Vaisseau des foreuses équipables : poste au-dessus du cargo, deux foreuses vers l'est de part et d'autre (locales). */
	private static final BlockPos DRILL_SEAT = new BlockPos(1, 1, 1);
	private static final List<BlockPos> EQUIPPED_DRILLS = List.of(new BlockPos(1, 0, 0), new BlockPos(1, 0, 2));

	/**
	 * Barre du poste → équiper les foreuses → tir tenu → forage ; relâché → arrêt. Deux foreuses du groupe « Foreuses »
	 * (marche continue coupée), emplacement 1 de la barre « Équiper [Foreuses] » (validé comme par l'éditeur). Tir sans
	 * équipement : rien ne bouge ; équipées, tir tenu (entrées du pilote avec {@code FLAG_FIRE}) : elles forent, pierre
	 * taillée au cargo ; tir relâché : elles s'arrêtent (gâchette retombée, plus de demande, « en marche, inutilisée ») et la
	 * pierre remise devant reste en place. Pilote opérateur, distinct du propriétaire hors ligne ; repli de l'auteur des actions
	 * pour un joueur hors de l'équipage (le poste, droits de son propriétaire) vérifié à part.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 240)
	public void equippedDrillsFireFromToolbar(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 0, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		for (BlockPos local : EQUIPPED_DRILLS) {
			storage.setBlockState(local, facing(ModBlocks.SHIP_DRILL, Direction.EAST));
		}
		Cockpits.put(storage, DRILL_SEAT, Direction.NORTH);
		BlockPos origin = new BlockPos(1, 2, 2);
		// Une pierre devant chaque foreuse, à une case de sa face avant (aucun contact avec le vaisseau).
		List<BlockPos> stone = EQUIPPED_DRILLS.stream().map(local -> origin.offset(local).east(2)).toList();
		stone.forEach(pos -> helper.setBlock(pos, Blocks.STONE));
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		ship.setOwner(TOOL_OWNER, "outilleur");
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 0, 1), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 1), CargoContainerBlockEntity.class);
		List<ShipToolBlockEntity> drills = EQUIPPED_DRILLS.stream()
			.map(local -> TopologyTests.hosted(helper, ship, local, ShipToolBlockEntity.class)).toList();
		drills.forEach(drill -> drill.addGroup("Foreuses"));
		CockpitBlockEntity cockpit = TopologyTests.hosted(helper, ship, DRILL_SEAT, CockpitBlockEntity.class);
		ActionSlot equip = new ActionSlot(new ActionTarget.GroupRef("Foreuses"), EquipService.EQUIP);
		TargetRights rights = new TargetRights(new Agent.BlockAgent(cockpit), helper.getLevel());
		helper.assertValueEqual(ActionListService.validate(ConstructResolver.resolve(ship.gridContext()), cockpit, equip, rights),
			ActionListService.Outcome.CHANGED, "« Équiper [Foreuses] » accepté (foreuses équipables)");
		// Actions du lot 3 dans les listes du lot 2 (même validation pour une minuterie, un contrôleur, des boutons).
		for (String action : List.of("use_toggle", "use_on", "use_off")) {
			helper.assertValueEqual(ActionListService.validate(ConstructResolver.resolve(ship.gridContext()), cockpit,
				new ActionSlot(new ActionTarget.GroupRef("Foreuses"), action), rights), ActionListService.Outcome.CHANGED, "action " + action + " acceptée");
		}
		cockpit.setToolbar(ActionList.EMPTY.with(0, Optional.of(equip)));
		// Pilote distinct du propriétaire (« outilleur », hors ligne) : un opérateur, seul admis au poste d'autrui depuis le 2026-12-05
		// (postes réservés à l'équipage, docs/OWNERSHIP.md §2.6).
		ServerPlayer pilot = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 6, 2),
			"driller-" + UUID.randomUUID().toString().substring(0, 6), true);
		RateLimits.forget(pilot);
		// Repli de la barre et de la gâchette (LogicPermissions#agentFor) : un joueur hors de l'équipage agirait au nom du poste, avec
		// les droits de son propriétaire, jamais plus. La barre le refuse désormais en amont (SeatRights) ; le repli reste vérifié ici.
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 6, 2),
			"stranger-" + UUID.randomUUID().toString().substring(0, 6));
		try {
			Agent fallback = LogicPermissions.agentFor(stranger, ship.gridContext(), cockpit);
			helper.assertTrue(fallback instanceof Agent.BlockAgent block && block.source() == cockpit, "repli : auteur " + fallback);
			helper.assertValueEqual(EquipService.targets(ConstructResolver.resolve(ship.gridContext()), equip.target(),
				new TargetRights(fallback, helper.getLevel())).size(), EQUIPPED_DRILLS.size(), "repli : foreuses du propriétaire commandées");
			helper.assertTrue(LogicPermissions.agentFor(pilot, ship.gridContext(), cockpit) instanceof Agent.PlayerAgent,
				"pilote opérateur : agit en son nom");
		} finally {
			ConstructionTests.remove(helper, stranger);
		}
		helper.assertValueEqual(ship.trySeat(pilot, DRILL_SEAT), InteractionResult.SUCCESS, "pilote assis");
		int[] seq = {0};
		boolean[] fire = {true};
		helper.onEachTick(() -> ShipServerHandlers.onPilotInput(pilot,
			new PilotInputPayload(ship.getId(), PilotInput.ZERO, fire[0] ? PilotInputPayload.FLAG_FIRE : 0, ++seq[0])));
		int[] mined = new int[1];
		helper.startSequence()
			.thenExecuteAfter(10, () -> {
				stone.forEach(pos -> helper.assertBlockPresent(Blocks.STONE, pos));
				helper.assertTrue(drills.stream().noneMatch(ShipToolBlockEntity::isActive), "tir sans équipement : foreuses inutilisées");
				helper.assertTrue(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), DRILL_SEAT, 0)).accepted(),
					"emplacement 1 : foreuses équipées");
				helper.assertValueEqual(cockpit.seatControl().equipped(), 0, "équipement du poste");
			})
			.thenWaitUntil(() -> {
				stone.forEach(pos -> helper.assertBlockNotPresent(Blocks.STONE, pos));
				helper.assertTrue(TopologyTests.count(cargo, Items.COBBLESTONE) >= stone.size(), "pierre taillée au cargo");
			})
			.thenExecute(() -> {
				helper.assertTrue(drills.stream().allMatch(drill -> drill.triggerHeld() && drill.isActive()), "gâchette tenue : foreuses actives");
				helper.assertTrue(battery.stored() < battery.capacity(), "énergie consommée");
				mined[0] = TopologyTests.count(cargo, Items.COBBLESTONE);
				SpaceCraft.LOGGER.info("[ShipToolTest] foreuses équipées : {} pierres au cargo, états {}", mined[0],
					drills.stream().map(ShipToolBlockEntity::status).toList());
				fire[0] = false;
			})
			.thenWaitUntil(() -> helper.assertTrue(drills.stream().noneMatch(ShipToolBlockEntity::isActive), "tir relâché : foreuses arrêtées"))
			.thenExecuteAfter(2, () -> {
				for (ShipToolBlockEntity drill : drills) {
					helper.assertValueEqual(drill.status(), ShipToolStatus.IDLE, "relâchée : en marche, inutilisée");
					helper.assertValueEqual(drill.demand(), 0.0, "relâchée : aucune demande");
				}
				stone.forEach(pos -> helper.setBlock(pos, Blocks.STONE));
			})
			.thenExecuteAfter(20, () -> {
				try {
					stone.forEach(pos -> helper.assertBlockPresent(Blocks.STONE, pos));
					helper.assertValueEqual(TopologyTests.count(cargo, Items.COBBLESTONE), mined[0], "rien foré après le relâchement");
					helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
				} finally {
					pilot.stopRiding();
					ConstructionTests.remove(helper, pilot);
					ship.discard();
				}
			})
			.thenSucceed();
	}
}
