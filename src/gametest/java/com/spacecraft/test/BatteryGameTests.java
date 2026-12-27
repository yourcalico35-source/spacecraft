package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.menu.BatteryMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerNetwork;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.GridTerminalMenu;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.physics.BlockMass;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerSynchronizer;
import net.minecraft.world.inventory.RemoteSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Batterie et batterie avancée en relief (fiches 04 et 05) : blocs à empreinte à 24 orientations, la batterie d'une case (mode
 * dégénéré de {@code FootprintEntityBlock}), l'avancée de 2×2×2 cases (REFONTE_BLOCS_PLAN D2), sans port de convoyeur, à <b>état
 * visible</b> {@code charge} (MULTICELL_DESIGN, décision 6) recopié sur chaque case visuelle (les huit de l'avancée). Pose à l'outil et
 * par l'objet ; aucun bras de tube sur aucune face ; niveau de charge recopié dans l'état à chaque palier fonctionnel ou non,
 * orientation et palier gardés ; conservation : charge et énergie après un aller-retour tourné à bord, liste rendue une fois au
 * meulage, copie avec données ; fonctions : modes de charge et terminal (entrée, marche/arrêt) sur le nouveau bloc. Les autres
 * fonctions (charge portée par l'objet, bornée à la capacité, propriétés, écran de configuration, persistance) restent couvertes par
 * {@code EnergyGameTests}, {@code LogicBlocksGameTests}, {@code LogicGameTests} et {@code SpaceCraftGameTests}.
 */
public class BatteryGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	/** Délai de recopie du niveau dans l'état ({@code BatteryBlockEntity}, toutes les 10 ticks), avec marge. */
	private static final int VISUAL_DELAY = 12;
	/** Battement de la recopie du niveau ({@code BatteryBlockEntity}). */
	private static final long VISUAL_INTERVAL = 10;

	private static BatteryBlock block(Block block) {
		return (BatteryBlock) block;
	}

	private static void floor(GameTestHelper helper) {
		for (int x = 0; x < 8; x++) {
			for (int z = 0; z < 8; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
	}

	private static void useOn(ServerPlayer player, BlockPos absolute, Direction face) {
		Vec3 hit = Vec3.atCenterOf(absolute).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
		player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, absolute, false)));
	}

	private static AABB zone(GameTestHelper helper) {
		return new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(7, 7, 7)))).inflate(3.0);
	}

	private static int charge(GameTestHelper helper, BlockPos pos) {
		return helper.getBlockState(pos).getValue(BatteryBlock.CHARGE);
	}

	/**
	 * Chaque case de la batterie {@code block} de case principale {@code main} (toutes visuelles) montre la charge {@code expected},
	 * garde son orientation et son palier.
	 */
	private static void assertCells(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation, BuildStage stage, int expected,
		String what) {
		for (BlockPos cell : Footprints.cells(block, main, orientation)) {
			BlockState state = helper.getBlockState(cell);
			helper.assertTrue(state.is(block), what + " : case " + cell.toShortString() + " = " + state);
			helper.assertValueEqual(state.getValue(BatteryBlock.CHARGE), expected, what + " : charge de la case " + cell.toShortString());
			helper.assertValueEqual(FootprintBlock.orientation(state), orientation, what + " : orientation de la case " + cell.toShortString());
			helper.assertValueEqual(BuildStage.of(state), stage, what + " : palier de la case " + cell.toShortString());
		}
	}

	// --- Pose ---------------------------------------------------------------------------------------------

	/**
	 * Outil, survie : joueur au sud qui regarde le nord, la batterie se pose debout, façade vers lui ({@code SOUTH_UP}), en squelette,
	 * pour une unité, au repos ({@code charge} 0) ; en créatif, chacune des 24 orientations imposées ; l'objet de bloc de chaque batterie
	 * la pose complète, face au joueur. Batterie : aucune propriété {@code part}, pas d'autre case touchée ; avancée : huit cases (huit
	 * valeurs de {@code part}), toutes posées.
	 */
	@GameTest(maxTicks = 40)
	public void toolPlacesAllTwentyFourOrientations(GameTestHelper helper) {
		floor(helper);
		BatteryBlock battery = block(ModBlocks.BATTERY);
		helper.assertTrue(battery.partProperty() == null, "batterie : propriété part");
		helper.assertTrue(block(ModBlocks.ADVANCED_BATTERY).partProperty() != null
			&& block(ModBlocks.ADVANCED_BATTERY).partProperty().getPossibleValues().size() == 8, "batterie avancée : huit cases");
		helper.assertValueEqual(battery.defaultBlockState().getValue(BatteryBlock.CHARGE), 0, "repos : charge 0");
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 6));
		try {
			player.setYRot(180.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(battery), ConstructionSelectPayload.AUTO);
			Item first = ConstructionDefinitions.get(battery).unit(0);
			ConstructionTests.give(player, first, 1);
			BlockPos clicked = new BlockPos(3, 0, 3);
			BlockPos pos = clicked.above();
			useOn(player, helper.absolutePos(clicked), Direction.UP);
			BlockState placed = helper.getBlockState(pos);
			helper.assertTrue(placed.is(battery) && FootprintBlock.orientation(placed) == ShapeOrientation.SOUTH_UP, "pose automatique : " + placed);
			helper.assertValueEqual(BuildStage.of(placed), BuildStage.FRAME, "palier posé");
			helper.assertValueEqual(placed.getValue(BatteryBlock.CHARGE), 0, "charge posée");
			helper.assertValueEqual(ConstructionTests.count(player, first), 0, "une unité");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(pos)) != null, "entrée de construction");

			player.setGameMode(GameType.CREATIVE);
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				helper.setBlock(pos, Blocks.AIR);
				helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(battery),
					ConstructionSelectPayload.AUTO, (byte) orientation.ordinal()), "orientation refusée : " + orientation);
				useOn(player, helper.absolutePos(clicked), Direction.UP);
				BlockState imposed = helper.getBlockState(pos);
				helper.assertTrue(imposed.is(battery) && FootprintBlock.orientation(imposed) == orientation, orientation + " : " + imposed);
			}
			for (Block block : ModBlocks.BATTERIES) {
				helper.setBlock(pos, Blocks.AIR);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block.asItem()));
				useOn(player, helper.absolutePos(clicked), Direction.UP);
				BlockState item = helper.getBlockState(pos);
				helper.assertTrue(item.is(block) && FootprintBlock.orientation(item) == ShapeOrientation.SOUTH_UP, "objet de bloc : " + item);
				helper.assertValueEqual(BuildStage.of(item), BuildStage.COMPLETE, block + " : palier de l'objet de bloc");
				if (block == ModBlocks.BATTERY) {
					helper.assertTrue(helper.getBlockState(pos.north()).isAir() && helper.getBlockState(pos.above()).isAir(), "une seule case");
				} else {
					Footprints.assertWhole(helper, block, block(block).mainCell(item, pos), ShapeOrientation.SOUTH_UP, BuildStage.COMPLETE);
				}
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Aucun port (comme dans SE) : un tube contre chaque face extérieure de chaque case de chaque batterie (six pour la batterie,
	 * vingt-quatre pour l'avancée), dans trois orientations dont une basculée ; aucun bras vers la batterie.
	 */
	@GameTest(maxTicks = 40)
	public void noConveyorConnectsOnAnyFace(GameTestHelper helper) {
		BlockPos pos = new BlockPos(3, 3, 3);
		for (Block block : ModBlocks.BATTERIES) {
			for (ShapeOrientation orientation : new ShapeOrientation[] {ShapeOrientation.NORTH_UP, ShapeOrientation.EAST_UP, ShapeOrientation.UP_SOUTH}) {
				Footprints.place(helper, block, pos, orientation);
				List<BlockPos> cells = Footprints.cells(block, pos, orientation);
				List<BlockPos> tubes = new ArrayList<>();
				for (BlockPos cell : cells) {
					for (Direction side : Direction.values()) {
						if (!cells.contains(cell.relative(side))) {
							helper.setBlock(cell.relative(side), ModBlocks.CONVEYOR_TUBE);
							tubes.add(cell.relative(side));
						}
					}
				}
				helper.assertValueEqual(tubes.size(), cells.size() == 1 ? 6 : 24, block + " : faces extérieures");
				for (BlockPos cell : cells) {
					for (Direction side : Direction.values()) {
						BlockPos outside = cell.relative(side);
						if (cells.contains(outside)) {
							continue;
						}
						BlockState tube = helper.getBlockState(outside);
						helper.assertTrue(!tube.getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(side.getOpposite())),
							block + " " + orientation + " : bras du tube en " + outside.toShortString());
						helper.assertTrue(!block(block).connectsConveyor(helper.getBlockState(cell), side),
							block + " : port sur " + side + " de la case " + cell.toShortString());
					}
				}
				for (BlockPos tube : tubes) {
					helper.setBlock(tube, Blocks.AIR);
				}
				helper.setBlock(pos, Blocks.AIR);
				for (BlockPos cell : cells) {
					helper.assertTrue(helper.getBlockState(cell).isAir(), block + " : case restée en " + cell.toShortString());
				}
			}
		}
		helper.succeed();
	}

	// --- État visible : la charge ---------------------------------------------------------------------------

	/**
	 * Charge 0 → 3 dans l'état, pour chaque batterie (basculée, {@code UP_SOUTH}) : 0 %, 20 %, 50 %, 100 % puis 0 % donnent 0, 1, 2, 3
	 * puis 0, sur chaque case (les huit de l'avancée) ; l'orientation et le palier ne bougent pas.
	 */
	@GameTest(maxTicks = 120)
	public void chargeStateFollowsTheStoredEnergy(GameTestHelper helper) {
		BlockPos[] positions = {new BlockPos(2, 2, 2), new BlockPos(5, 2, 2)};
		BatteryBlockEntity[] batteries = new BatteryBlockEntity[positions.length];
		for (int i = 0; i < positions.length; i++) {
			Block block = ModBlocks.BATTERIES.get(i);
			Footprints.place(helper, block, positions[i], ShapeOrientation.UP_SOUTH);
			batteries[i] = helper.getBlockEntity(positions[i], BatteryBlockEntity.class);
			// Hors réseau : aucune autre source ni charge ne fait bouger la valeur fixée.
			batteries[i].setEnabled(false);
		}
		double[] ratios = {0.0, 0.2, 0.5, 1.0, 0.0};
		int[] expected = {0, 1, 2, 3, 0};
		var sequence = helper.startSequence();
		for (int step = 0; step < ratios.length; step++) {
			int index = step;
			sequence.thenExecute(() -> {
				for (BatteryBlockEntity battery : batteries) {
					battery.setStored(ratios[index] * battery.capacity());
				}
			}).thenExecuteAfter(VISUAL_DELAY, () -> {
				for (int i = 0; i < positions.length; i++) {
					assertCells(helper, ModBlocks.BATTERIES.get(i), positions[i], ShapeOrientation.UP_SOUTH, BuildStage.COMPLETE, expected[index],
						ModBlocks.BATTERIES.get(i) + " à " + ratios[index] * 100 + " %");
				}
			});
		}
		sequence.thenSucceed();
	}

	/**
	 * Valeur fixée d'un coup ({@code setStored}, comme la pose d'un objet chargé) : l'état suit au tick suivant sur chaque case (les
	 * huit de l'avancée), sans attendre le battement des 10 ticks (fixée à {@code gameTime % 10 == 1}, vue deux ticks plus tard, avant
	 * le battement suivant).
	 */
	@GameTest(maxTicks = 60)
	public void chargeStateFollowsAFixedValueAtTheNextTick(GameTestHelper helper) {
		BlockPos[] positions = {new BlockPos(2, 2, 2), new BlockPos(5, 2, 2)};
		BatteryBlockEntity[] batteries = new BatteryBlockEntity[positions.length];
		for (int i = 0; i < positions.length; i++) {
			Footprints.place(helper, ModBlocks.BATTERIES.get(i), positions[i], ShapeOrientation.NORTH_UP);
			batteries[i] = helper.getBlockEntity(positions[i], BatteryBlockEntity.class);
			batteries[i].setEnabled(false);
		}
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(helper.getLevel().getGameTime() % VISUAL_INTERVAL, 1L, "phase du battement"))
			.thenExecute(() -> {
				for (int i = 0; i < positions.length; i++) {
					assertCells(helper, ModBlocks.BATTERIES.get(i), positions[i], ShapeOrientation.NORTH_UP, BuildStage.COMPLETE, 0, "vide avant");
					batteries[i].setStored(batteries[i].capacity());
				}
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(helper.getLevel().getGameTime() % VISUAL_INTERVAL != 0, "battement atteint : le test ne prouve rien");
				for (int i = 0; i < positions.length; i++) {
					assertCells(helper, ModBlocks.BATTERIES.get(i), positions[i], ShapeOrientation.NORTH_UP, BuildStage.COMPLETE, 3,
						ModBlocks.BATTERIES.get(i) + " pleine au tick suivant");
				}
			})
			.thenSucceed();
	}

	/**
	 * Hystérésis du battement autour des seuils (0,1 %, 1/3, 2/3) : la jauge ne clignote pas quand la charge oscille d'un cheveu
	 * autour d'un seuil ; vide et pleine restent exactes ; une valeur fixée d'un coup prend le niveau exact.
	 */
	@GameTest
	public void chargeLevelHasHysteresis(GameTestHelper helper) {
		double third = 1.0 / 3.0;
		helper.assertValueEqual(BatteryBlock.chargeLevel(third + 0.002, 1), 1, "juste au-dessus d'un tiers, en montant : reste 1");
		helper.assertValueEqual(BatteryBlock.chargeLevel(third + 0.002, 2), 2, "juste au-dessus d'un tiers, en descendant : reste 2");
		helper.assertValueEqual(BatteryBlock.chargeLevel(third - 0.002, 2), 2, "juste sous un tiers, en descendant : reste 2");
		helper.assertValueEqual(BatteryBlock.chargeLevel(third + 0.01, 1), 2, "franchi en montant");
		helper.assertValueEqual(BatteryBlock.chargeLevel(third - 0.01, 2), 1, "franchi en descendant");
		helper.assertValueEqual(BatteryBlock.chargeLevel(0.0, 3), 0, "vide : 0 depuis n'importe quel niveau");
		helper.assertValueEqual(BatteryBlock.chargeLevel(1.0, 0), 3, "pleine : 3 depuis n'importe quel niveau");
		helper.assertValueEqual(BatteryBlock.chargeLevel(0.0012, 0), 0, "à peine entamée, en montant : reste vide");
		helper.assertValueEqual(BatteryBlock.chargeLevel(0.0012, 1), 1, "à peine entamée, en descendant : reste 1");
		helper.assertValueEqual(BatteryBlock.chargeLevel(third + 0.002), 2, "valeur exacte, sans hystérésis");
		helper.succeed();
	}

	/**
	 * Paliers : endommagée (elle fonctionne encore) comme partielle (elle ne fonctionne plus), la batterie recopie son niveau dans
	 * l'état (le modèle partiel montre le repos : c'est le rendu qui l'ignore, pas l'état) ; le palier n'est pas touché.
	 */
	@GameTest(maxTicks = 40)
	public void chargeStateIsKeptAtEveryStage(GameTestHelper helper) {
		BlockPos damaged = new BlockPos(2, 2, 2);
		BlockPos partial = new BlockPos(5, 2, 2);
		Footprints.place(helper, ModBlocks.BATTERY, damaged, ShapeOrientation.WEST_UP, BuildStage.DAMAGED);
		Footprints.place(helper, ModBlocks.ADVANCED_BATTERY, partial, ShapeOrientation.EAST_UP, BuildStage.PARTIAL);
		for (BlockPos pos : new BlockPos[] {damaged, partial}) {
			BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
			battery.setEnabled(false);
			battery.setStored(0.6 * battery.capacity());
		}
		helper.runAfterDelay(VISUAL_DELAY, () -> {
			assertCells(helper, ModBlocks.BATTERY, damaged, ShapeOrientation.WEST_UP, BuildStage.DAMAGED, 2, "endommagée");
			assertCells(helper, ModBlocks.ADVANCED_BATTERY, partial, ShapeOrientation.EAST_UP, BuildStage.PARTIAL, 2, "avancée partielle");
			helper.succeed();
		});
	}

	// --- Conservation -------------------------------------------------------------------------------------

	/**
	 * À bord puis désassemblage tourné (lacet et basculement) : chaque batterie revient avec l'orientation composée, la même énergie et
	 * le même niveau d'état sur chaque case ({@code charge} est neutre pour la rotation) ; masse par défaut par case (8 t pour
	 * l'avancée) ; rien au sol.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void turnedShipRoundTripKeepsChargeAndEnergy(GameTestHelper helper) {
		for (int x = 1; x <= 5; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 3, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos[] positions = {new BlockPos(2, 4, 3), new BlockPos(4, 4, 3)};
		double[] stored = new double[positions.length];
		int[] cells = new int[positions.length];
		for (int i = 0; i < positions.length; i++) {
			Block block = ModBlocks.BATTERIES.get(i);
			Footprints.place(helper, block, positions[i], ShapeOrientation.NORTH_UP);
			BatteryBlockEntity battery = helper.getBlockEntity(positions[i], BatteryBlockEntity.class);
			battery.setEnabled(false);
			battery.setStored(0.6 * battery.capacity());
			stored[i] = battery.stored();
			cells[i] = Footprints.footprint(block).parts();
			for (BlockPos cell : Footprints.cells(block, positions[i], ShapeOrientation.NORTH_UP)) {
				helper.assertValueEqual(BlockMass.of(helper.getBlockState(cell)), ShipSettings.defaultBlockMass, block + " : masse par défaut par case");
			}
		}
		helper.runAfterDelay(VISUAL_DELAY, () -> {
			for (int i = 0; i < positions.length; i++) {
				assertCells(helper, ModBlocks.BATTERIES.get(i), positions[i], ShapeOrientation.NORTH_UP, BuildStage.COMPLETE, 2,
					"charge avant l'assemblage");
			}
			ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 3, 3)));
			helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
			ShipEntity ship = result.ship();
			Quaterniond turn = new Quaterniond().rotationY(-Math.PI / 2.0).rotateZ(Math.PI / 2.0);
			ship.setPose(ship.getTransform().position(), turn);
			AxisRotation rotation = AxisRotation.nearest(turn);
			ShipOperationResult back = ShipDisassembler.disassemble(ship);
			helper.assertTrue(back.success(), "désassemblage tourné refusé : " + back.message().getString());
			int[] found = new int[positions.length];
			int[] mains = new int[positions.length];
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
				BlockState state = helper.getBlockState(pos);
				for (int i = 0; i < positions.length; i++) {
					if (!state.is(ModBlocks.BATTERIES.get(i))) {
						continue;
					}
					found[i]++;
					helper.assertValueEqual(FootprintBlock.orientation(state), ShapeOrientation.NORTH_UP.then(rotation), "orientation composée");
					helper.assertValueEqual(state.getValue(BatteryBlock.CHARGE), 2, "charge gardée en " + pos.toShortString());
					if (block(ModBlocks.BATTERIES.get(i)).isMain(state)) {
						mains[i]++;
						double energy = helper.getBlockEntity(pos.immutable(), BatteryBlockEntity.class).stored();
						helper.assertTrue(Math.abs(energy - stored[i]) < 1.0e-12, ModBlocks.BATTERIES.get(i) + " : énergie gardée " + energy);
					}
				}
			}
			for (int i = 0; i < positions.length; i++) {
				helper.assertValueEqual(found[i], cells[i], ModBlocks.BATTERIES.get(i) + " : cases après le désassemblage");
				helper.assertValueEqual(mains[i], 1, ModBlocks.BATTERIES.get(i) + " : case principale après le désassemblage");
			}
			helper.assertValueEqual(TopologyTests.droppedItems(helper, zone(helper), ModBlocks.BATTERY.asItem()), 0, "rien au sol");
			helper.succeed();
		});
	}

	/**
	 * Une jauge qui change contre un vaisseau au repos ne le réveille pas (état visible à forme égale, {@code LevelChunkMixin}) ; un
	 * vrai changement de bloc à son contact le réveille toujours.
	 */
	@GameTest(skyAccess = true, maxTicks = 300)
	public void worldBatteryChargeDoesNotWakeARestingShip(GameTestHelper helper) {
		floor(helper);
		BlockPos pos = new BlockPos(5, 1, 3);
		helper.setBlock(pos, block(ModBlocks.BATTERY).mainState(ShapeOrientation.WEST_UP));
		BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
		battery.setEnabled(false);
		for (int x = 2; x <= 3; x++) {
			for (int z = 2; z <= 3; z++) {
				helper.setBlock(new BlockPos(x, 3, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(2, 3, 2)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		// Tout juste assemblé, il est encore au repos en l'air : on le laisse tomber et se poser sur le sol avant d'attendre son sommeil.
		double start = ship.getTransform().position().y();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.isAsleep() && ship.getTransform().position().y() < start - 1.5,
				"pas encore posé et endormi (" + ship.getMotionState() + ")"))
			.thenExecute(() -> battery.setStored(battery.capacity()))
			.thenExecuteAfter(15, () -> {
				helper.assertValueEqual(charge(helper, pos), 3, "jauge pleine");
				helper.assertTrue(ship.isAsleep(), "réveillé par la jauge d'une batterie du monde");
				helper.setBlock(new BlockPos(5, 1, 2), Blocks.STONE);
			})
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(!ship.isAsleep(), "un bloc posé à son contact doit le réveiller");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Meulage (survie) d'une batterie avancée chargée (2×2×2) : ses huit cases partent, la liste est rendue exactement une fois, aucun
	 * objet de batterie (pas de table de butin depuis P4) ; copie avec données : l'énergie suit l'objet ({@code spacecraft:stored_energy}),
	 * absente à vide.
	 */
	@GameTest(maxTicks = 40)
	public void grindingReturnsTheListOnceAndCopyCarriesTheEnergy(GameTestHelper helper) {
		BlockPos pos = new BlockPos(3, 1, 3);
		Footprints.place(helper, ModBlocks.ADVANCED_BATTERY, pos, ShapeOrientation.WEST_UP);
		BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
		DataComponentMap empty = battery.collectComponents();
		helper.assertTrue(!empty.has(ModDataComponents.STORED_ENERGY), "copie à vide : pas d'énergie");
		battery.setStored(0.4 * battery.capacity());
		Double copied = battery.collectComponents().get(ModDataComponents.STORED_ENERGY);
		helper.assertTrue(copied != null && Math.abs(copied - battery.stored()) < 1.0e-12, "copie avec données : énergie " + copied);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			GridContext context = ConstructionTests.context(helper, pos);
			ConstructionTests.grind(context, helper.absolutePos(pos), new PlayerComponentSource(player), player, 20_000);
			for (BlockPos cell : Footprints.cells(ModBlocks.ADVANCED_BATTERY, pos, ShapeOrientation.WEST_UP)) {
				helper.assertTrue(helper.getBlockState(cell).isAir(), "batterie meulée : case restée en " + cell.toShortString());
			}
			for (Map.Entry<Item, Integer> entry : ConstructionTests.listOf(ModBlocks.ADVANCED_BATTERY).entrySet()) {
				int returned = ConstructionTests.count(player, entry.getKey()) + TopologyTests.droppedItems(helper, zone(helper), entry.getKey());
				helper.assertValueEqual(returned, entry.getValue(), "rendu une fois : " + entry.getKey());
			}
			helper.assertValueEqual(ConstructionTests.count(player, ModBlocks.ADVANCED_BATTERY.asItem())
				+ TopologyTests.droppedItems(helper, zone(helper), ModBlocks.ADVANCED_BATTERY.asItem()), 0, "aucun objet de batterie");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Fonctions ----------------------------------------------------------------------------------------

	/** Menu du client après l'envoi des données de {@code opened}, coupées à 16 bits comme par le paquet de Minecraft. */
	private static BatteryMenu received(ServerPlayer player, AbstractContainerMenu opened) {
		BatteryMenu client = new BatteryMenu(opened.containerId, player.getInventory());
		opened.setSynchronizer(new ContainerSynchronizer() {
			@Override
			public void sendInitialData(AbstractContainerMenu container, List<ItemStack> slotItems, ItemStack carried, int[] dataSlots) {
				for (int i = 0; i < dataSlots.length; i++) {
					client.setData(i, (short) dataSlots[i]);
				}
			}

			@Override
			public void sendSlotChange(AbstractContainerMenu container, int slotIndex, ItemStack itemStack) {
			}

			@Override
			public void sendCarriedChange(AbstractContainerMenu container, ItemStack itemStack) {
			}

			@Override
			public void sendDataChange(AbstractContainerMenu container, int id, int value) {
			}

			@Override
			public RemoteSlot createSlot() {
				return RemoteSlot.PLACEHOLDER;
			}
		});
		return client;
	}

	private static void assertNear(GameTestHelper helper, double actual, double expected, String what) {
		helper.assertTrue(Math.abs(actual - expected) < 1.0E-4, what + " : " + actual + " au lieu de " + expected);
	}

	/**
	 * Batterie avancée : elle débite réellement ses 16 MW et se charge à 8 MW, et son écran montre ces valeurs (retour d'un joueur : elles
	 * plafonnaient à 3,28 MW, la plus grande qu'une donnée de menu puisse porter). La batterie de base ne change pas.
	 */
	@GameTest(maxTicks = 20)
	public void theScreenShowsTheRealPowers(GameTestHelper helper) {
		BlockPos basic = new BlockPos(1, 1, 1);
		BlockPos advanced = new BlockPos(4, 1, 4);
		helper.setBlock(basic, block(ModBlocks.BATTERY).mainState(ShapeOrientation.EAST_UP));
		Footprints.place(helper, ModBlocks.ADVANCED_BATTERY, advanced, ShapeOrientation.EAST_UP);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 2));
		try {
			for (BlockPos pos : List.of(basic, advanced)) {
				BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
				BlockDefinitions.PowerStorageDefinition definition = battery.definition();
				String what = helper.getBlockState(pos).getBlock().toString();
				battery.setStored(battery.capacity());
				PowerNetwork network = new PowerNetwork();
				network.add(battery);
				double[] served = new double[1];
				network.add(new PowerConsumer() {
					@Override
					public PowerPriority priority() {
						return PowerPriority.FACTORY;
					}

					@Override
					public double demand() {
						return 100.0;
					}

					@Override
					public double maxDemand() {
						return 100.0;
					}

					@Override
					public void onPowerSupplied(double satisfaction) {
						served[0] = satisfaction * 100.0;
					}
				});
				network.resolve();
				assertNear(helper, served[0], definition.maxOutputMW(), what + " : MW réellement fournis");
				BatteryMenu discharging = received(player, battery.createMenu(1, player.getInventory(), player));
				assertNear(helper, discharging.flowMW(), -definition.maxOutputMW(), what + " : décharge affichée");
				assertNear(helper, discharging.maxOutputMW(), definition.maxOutputMW(), what + " : sortie maximale affichée");
				assertNear(helper, discharging.maxInputMW(), definition.maxInputMW(), what + " : entrée maximale affichée");
				assertNear(helper, discharging.capacityMWh(), definition.capacityMWh(), what + " : capacité affichée");
				assertNear(helper, discharging.storedMWh(), battery.stored(), what + " : charge affichée");
				battery.onStorageResolved(battery.stored(), definition.maxInputMW());
				assertNear(helper, received(player, battery.createMenu(1, player.getInventory(), player)).flowMW(), definition.maxInputMW(),
					what + " : recharge affichée");
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Modes de charge sur le nouveau bloc (recharge seule : ne débite rien ; décharge seule : n'absorbe rien ; automatique : les deux)
	 * et terminal : ouvert sur la batterie, il la liste (marche/arrêt, fonctionnelle, propriété principale {@code charge}) et la coupe ;
	 * coupée, elle ne charge ni ne débite.
	 */
	@GameTest(maxTicks = 40)
	public void chargeModesAndTerminalStillWork(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		helper.setBlock(pos, block(ModBlocks.BATTERY).mainState(ShapeOrientation.EAST_UP));
		BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
		battery.setStored(0.5 * battery.capacity());
		battery.setChargeMode(BatteryBlockEntity.ChargeMode.RECHARGE);
		helper.assertTrue(battery.maxOutput() == 0.0 && battery.maxInput() > 0.0, "recharge seule");
		battery.setChargeMode(BatteryBlockEntity.ChargeMode.DISCHARGE);
		helper.assertTrue(battery.maxInput() == 0.0 && battery.maxOutput() > 0.0, "décharge seule");
		battery.setChargeMode(BatteryBlockEntity.ChargeMode.AUTO);
		helper.assertTrue(battery.maxInput() > 0.0 && battery.maxOutput() > 0.0, "automatique");

		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 4), "bat-" + UUID.randomUUID().toString().substring(0, 6));
		try {
			RateLimits.forget(player);
			BlockPos absolute = helper.absolutePos(pos);
			helper.assertTrue(TerminalService.open(player, new ToolTarget.World(absolute, Direction.UP, Vec3.atCenterOf(absolute))), "terminal ouvert");
			helper.assertTrue(player.containerMenu instanceof GridTerminalMenu, "menu du terminal");
			GridTerminalMenu menu = (GridTerminalMenu) player.containerMenu;
			ConstructView.Snapshot snapshot = ConstructView.snapshot(menu.source(), null, new TargetRights(new Agent.PlayerAgent(player), helper.getLevel()));
			TerminalEntry entry = snapshot.entries().stream().filter(e -> e.blockId() == battery.blockId()).findFirst().orElse(null);
			helper.assertTrue(entry != null && entry.block() == ModBlocks.BATTERY, "batterie listée : " + entry);
			helper.assertTrue(entry.has(TerminalEntry.ON_OFF) && entry.has(TerminalEntry.FUNCTIONAL), "marche/arrêt, fonctionnelle : " + entry);
			helper.assertValueEqual(entry.mainProperty(), "charge", "propriété principale");
			helper.assertTrue(Math.abs(entry.mainValue() - 0.5F) < 1.0e-6F, "valeur de charge : " + entry.mainValue());
			helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(player.containerMenu.containerId, battery.blockId(),
				TerminalEditPayload.TOGGLE, "")), TerminalService.Outcome.CHANGED, "coupure par le terminal");
			helper.assertTrue(!battery.isEnabled() && battery.maxInput() == 0.0 && battery.maxOutput() == 0.0, "coupée : ni charge ni décharge");
			player.closeContainer();
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}
}
