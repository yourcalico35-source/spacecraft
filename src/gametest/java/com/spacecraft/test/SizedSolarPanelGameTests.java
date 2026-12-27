package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.power.SolarPanel;
import com.spacecraft.content.blockentity.SolarPanelBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.solar.SolarBudget;
import com.spacecraft.space.solar.SolarExposure;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Production des panneaux solaires à leur vraie taille (BLOCS_GRANDE_TAILLE_DESIGN, lot 2) : la puissance crête de l'ancien panneau d'une
 * case, multipliée par l'éclairement moyen des huit cases de la face avant. Au soleil, un nouveau panneau donne exactement ce que donne un
 * ancien ; à demi à l'ombre, exactement la moitié ; de même au sol, dans l'espace et à bord. Soleil imposé à (0,6 ; 0,8 ; 0).
 */
public class SizedSolarPanelGameTests {
	private static final String SOLAR = "spacecraft-test:solar_forced";
	/** Même soleil, et le Nether joue une tranche de l'espace. */
	private static final String SOLAR_SPACE = "spacecraft-test:earth_shadow";
	private static final String WIDE = TopologyTests.WIDE;
	/** À plat, cellules vers le haut : deux cases vers l'est, quatre vers le sud. */
	private static final ShapeOrientation FLAT = AutoOrientation.of(Direction.UP, Direction.EAST);

	private static List<Block> legacyPanels() {
		return List.of(ModBlocks.SOLAR_PANEL, ModBlocks.ADVANCED_SOLAR_PANEL);
	}

	private static double peak(Block legacy) {
		return legacy == ModBlocks.SOLAR_PANEL ? BlockDefinitions.SOLAR_PANEL.maxOutputMW() : BlockDefinitions.ADVANCED_SOLAR_PANEL.maxOutputMW();
	}

	private static BlockState armor() {
		return ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
	}

	/** Cases d'un panneau à plat dont le coin est en {@code min}, par rangées de deux cases d'est en ouest, du nord au sud. */
	private static List<BlockPos> flatCells(BlockPos min) {
		List<BlockPos> cells = new ArrayList<>(8);
		for (int z = 0; z < 4; z++) {
			for (int x = 0; x < 2; x++) {
				cells.add(min.offset(x, 0, z));
			}
		}
		return cells;
	}

	private static double available(GameTestHelper helper, BlockPos main) {
		return helper.getBlockEntity(main, SolarPanelBlockEntity.class).availableOutput();
	}

	/**
	 * Au sol, à ciel ouvert : quatre nouveaux panneaux et un ancien. Libre : exactement la production de l'ancien ; quatre cases couvertes par
	 * des blocs pleins : exactement la moitié ; une seule : sept huitièmes ; toutes : rien.
	 */
	@GameTest(environment = SOLAR, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void groundPanelAveragesItsEightCells(GameTestHelper helper) {
		assertGround(helper, ModBlocks.SOLAR_PANEL);
	}

	@GameTest(environment = SOLAR, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void advancedGroundPanelAveragesItsEightCells(GameTestHelper helper) {
		assertGround(helper, ModBlocks.ADVANCED_SOLAR_PANEL);
	}

	private static void assertGround(GameTestHelper helper, Block legacy) {
		Block sized = BlockSuccessors.successor(legacy);
		BlockPos old = new BlockPos(1, 1, 1);
		helper.setBlock(old, legacy);
		int[] covered = {0, 4, 1, 8};
		List<BlockPos> mains = new ArrayList<>();
		for (int i = 0; i < covered.length; i++) {
			BlockPos min = new BlockPos(1 + 4 * i, 1, 6);
			BlockPos main = Footprints.mainAt(sized, min, FLAT);
			Footprints.place(helper, sized, main, FLAT);
			helper.assertValueEqual(List.copyOf(new TreeSet<>(Footprints.cells(sized, main, FLAT))), List.copyOf(new TreeSet<>(flatCells(min))),
				"cases à plat");
			for (BlockPos cell : flatCells(min).subList(0, covered[i])) {
				helper.setBlock(cell.above(), armor());
			}
			mains.add(main);
		}
		helper.succeedWhen(() -> {
			double reference = available(helper, old);
			helper.assertTrue(Math.abs(reference - 0.8 * peak(legacy)) < 1.0e-6 * peak(legacy), "ancien panneau au soleil : " + reference);
			for (int i = 0; i < covered.length; i++) {
				helper.assertTrue(helper.getBlockEntity(mains.get(i), SolarPanelBlockEntity.class).computed(), "panneau pas encore calculé");
				double output = available(helper, mains.get(i));
				if (covered[i] == 1) {
					// Sept valeurs égales ajoutées : au dernier bit près.
					helper.assertTrue(Math.abs(output - reference * 7.0 / 8.0) < 1.0e-12, "une case sur 8 couverte : " + output);
				} else {
					helper.assertValueEqual(output, reference * (8 - covered[i]) / 8.0, covered[i] + " cases sur 8 couvertes");
				}
			}
			// Coût d'un calcul complet (journal) : huit cases lues au lieu d'une.
			GridContext context = ConstructionTests.context(helper, mains.getFirst());
			long begin = System.nanoTime();
			double sum = 0.0;
			for (int round = 0; round < 200; round++) {
				for (BlockPos cell : flatCells(helper.absolutePos(new BlockPos(1, 1, 6)))) {
					sum += context.sunExposure(cell, Direction.UP);
				}
			}
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Solaire] calcul d'un panneau de 8 cases au sol : %.2f µs (somme %.1f)",
				(System.nanoTime() - begin) / 200.0 / 1.0e3, sum));
		});
	}

	/**
	 * Au sol, sous un bloc du mod collé à leurs cellules : les panneaux ne produisent rien, comme en 0.3.0, bien que la lumière du ciel entre
	 * désormais dans ces blocs. Deux nouveaux panneaux empilés, ancien panneau sous un conteneur (petit, grand), sous un nouveau réservoir.
	 */
	@GameTest(environment = SOLAR, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void groundPanelsUnderReliefBlocksMakeNothing(GameTestHelper helper) {
		Block sized = ModBlocks.SOLAR_PANEL_4X2X1;
		BlockPos open = new BlockPos(1, 1, 1);
		helper.setBlock(open, ModBlocks.SOLAR_PANEL);
		BlockPos below = Footprints.mainAt(sized, new BlockPos(1, 1, 6), FLAT);
		BlockPos above = Footprints.mainAt(sized, new BlockPos(1, 2, 6), FLAT);
		Footprints.place(helper, sized, below, FLAT);
		Footprints.place(helper, sized, above, FLAT);
		BlockPos underSmall = new BlockPos(5, 1, 1);
		helper.setBlock(underSmall, ModBlocks.SOLAR_PANEL);
		helper.setBlock(underSmall.above(), ModBlocks.SMALL_CARGO_CONTAINER);
		BlockPos underTank = new BlockPos(8, 1, 1);
		helper.setBlock(underTank, ModBlocks.ADVANCED_SOLAR_PANEL);
		Footprints.place(helper, ModBlocks.OXYGEN_TANK_1X2X1, underTank.above(), ShapeOrientation.NORTH_UP);
		BlockPos underLarge = new BlockPos(12, 1, 11);
		helper.setBlock(underLarge, ModBlocks.SOLAR_PANEL);
		Footprints.place(helper, ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, Footprints.mainAt(ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, new BlockPos(11, 2, 10),
			ShapeOrientation.NORTH_UP), ShapeOrientation.NORTH_UP);
		List<BlockPos> covered = List.of(below, underSmall, underTank, underLarge);
		helper.succeedWhen(() -> {
			double reference = available(helper, open);
			helper.assertTrue(reference > 0.0, "panneau à ciel ouvert");
			helper.assertValueEqual(available(helper, above), reference, "panneau du dessus de la pile");
			for (BlockPos pos : covered) {
				SolarPanelBlockEntity panel = helper.getBlockEntity(pos, SolarPanelBlockEntity.class);
				helper.assertTrue(panel.computed(), "pas encore calculé en " + pos.toShortString());
				BlockPos cell = SolarPanel.cellBlocksOf(panel.getBlockState(), helper.absolutePos(pos)).getFirst().above();
				helper.assertTrue(helper.getLevel().getBrightness(LightLayer.SKY, cell) > 10, "la lumière du ciel entre dans " + helper.getLevel().getBlockState(cell));
				helper.assertValueEqual(panel.availableOutput(), 0.0, "couvert par " + helper.getLevel().getBlockState(cell).getBlock());
			}
		});
	}

	/**
	 * Ce qui laissait passer une part du ciel en 0.3.0 la laisse toujours : feuilles et bloc à empreinte ouvert à la lumière (batterie),
	 * 40 % ; conteneur au palier squelette, 40 % ; verre, tout.
	 */
	@GameTest(environment = SOLAR, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void groundPanelsUnderLeavesAndGlassKeepTheirShare(GameTestHelper helper) {
		BlockPos open = new BlockPos(1, 1, 1);
		helper.setBlock(open, ModBlocks.SOLAR_PANEL);
		Map<BlockPos, BlockState> partly = new LinkedHashMap<>();
		partly.put(new BlockPos(4, 1, 1), Blocks.OAK_LEAVES.defaultBlockState().setValue(BlockStateProperties.PERSISTENT, true));
		partly.put(new BlockPos(7, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		partly.put(new BlockPos(10, 1, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		partly.forEach((pos, cover) -> {
			helper.setBlock(pos, ModBlocks.SOLAR_PANEL);
			helper.setBlock(pos.above(), cover);
		});
		BlockPos glass = new BlockPos(13, 1, 1);
		helper.setBlock(glass, ModBlocks.SOLAR_PANEL);
		helper.setBlock(glass.above(), Blocks.GLASS);
		helper.succeedWhen(() -> {
			double reference = available(helper, open);
			helper.assertTrue(reference > 0.0, "panneau à ciel ouvert");
			helper.assertValueEqual(available(helper, glass), reference, "sous du verre");
			partly.forEach((pos, cover) -> helper.assertTrue(Math.abs(available(helper, pos) - 0.4 * reference) < 1.0e-6 * reference,
				"sous " + cover.getBlock() + " : " + available(helper, pos) + " pour " + reference));
		});
	}

	/**
	 * Dans l'espace (tranche jouée par le Nether) : ancien et nouveau panneaux face au même soleil, exactement la même production ; quatre
	 * cases à l'ombre d'une armure, la moitié. Un calcul prend huit rayons sur le plafond.
	 */
	@GameTest(environment = SOLAR_SPACE, maxTicks = 4000)
	public void spacePanelAveragesItsEightCells(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		BlockPos base = helper.absolutePos(new BlockPos(2, 0, 2)).atY(200);
		Vec3 point = Vec3.atCenterOf(base);
		// Rangées de z différents : les rayons, dans le plan x-y, ne croisent aucun autre panneau.
		BlockPos old = base;
		BlockPos lit = Footprints.mainAt(ModBlocks.SOLAR_PANEL_4X2X1, base.offset(0, 0, 2), FLAT);
		BlockPos half = Footprints.mainAt(ModBlocks.SOLAR_PANEL_4X2X1, base.offset(0, 0, 7), FLAT);
		List<BlockPos> chunksOf = List.of(old, base.offset(1, 0, 11));
		Runnable force = () -> chunksOf.forEach(pos -> OrbitGameTests.forceNether(nether, Vec3.atCenterOf(pos), true));
		force.run();
		int[] used = new int[1];
		helper.onEachTick(() -> used[0] = Math.max(used[0], SolarBudget.used(nether)));
		helper.startSequence()
			.thenWaitUntil(() -> {
				force.run();
				if (!chunksOf.stream().allMatch(nether::isPositionEntityTicking)) {
					OrbitGameTests.letLoadersWork();
					throw helper.assertionException("chunks du Nether pas encore prêts");
				}
			})
			.thenExecute(() -> {
				nether.setBlockAndUpdate(old, ModBlocks.SOLAR_PANEL.defaultBlockState());
				for (BlockPos main : List.of(lit, half)) {
					nether.setBlockAndUpdate(main, Footprints.mainState(ModBlocks.SOLAR_PANEL_4X2X1, FLAT, BuildStage.COMPLETE));
				}
				for (BlockPos cell : flatCells(base.offset(0, 0, 7)).subList(0, 4)) {
					nether.setBlockAndUpdate(cell.above(), armor());
				}
			})
			.thenWaitUntil(() -> {
				force.run();
				for (BlockPos pos : List.of(old, lit, half)) {
					helper.assertTrue(nether.getBlockEntity(pos) instanceof SolarPanelBlockEntity panel && panel.computed() && panel.availableOutput() > 0.0,
						"panneau pas encore calculé en " + pos.toShortString());
				}
			})
			.thenExecute(() -> {
				double reference = ((SolarPanelBlockEntity) nether.getBlockEntity(old)).availableOutput();
				helper.assertTrue(Math.abs(reference - 0.8 * peak(ModBlocks.SOLAR_PANEL)) < 1.0e-6, "ancien panneau : " + reference);
				helper.assertValueEqual(((SolarPanelBlockEntity) nether.getBlockEntity(lit)).availableOutput(), reference, "nouveau panneau au soleil");
				helper.assertValueEqual(((SolarPanelBlockEntity) nether.getBlockEntity(half)).availableOutput(), reference / 2.0, "nouveau panneau à demi à l'ombre");
				helper.assertTrue(used[0] >= 8 && used[0] <= SolarBudget.MAX_RAYS_PER_TICK, "rayons pris au plafond : " + used[0]);
				for (BlockPos pos : BlockPos.betweenClosed(base, base.offset(1, 1, 11))) {
					nether.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
				}
				chunksOf.forEach(pos -> OrbitGameTests.forceNether(nether, Vec3.atCenterOf(pos), false));
			})
			.thenSucceed();
	}

	private static SolarPanelBlockEntity aboard(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		SolarPanelBlockEntity panel = TopologyTests.hosted(helper, ship, local, SolarPanelBlockEntity.class);
		helper.assertTrue(panel.computed() && panel.exposure() > 0.0, "panneau de bord pas encore calculé en " + local.toShortString());
		return panel;
	}

	/**
	 * Vaisseau en plein ciel, son milieu au-dessus de celui de la structure (8 × 8) : dans un chunk voisin, chargé ou non selon la place du
	 * test tirée à chaque campagne, il ne serait pas tické, ni ses panneaux.
	 */
	private static ShipEntity sky(GameTestHelper helper, ShipBlockStorage storage) {
		BoundingBox bounds = storage.bounds();
		BlockPos origin = new BlockPos(4 - (bounds.minX() + bounds.maxX() + 1) / 2, 0, 4 - (bounds.minZ() + bounds.maxZ() + 1) / 2);
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(origin).atY(1400));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	/**
	 * À bord : mêmes égalités, l'ombre venant des blocs du vaisseau. Un panneau fait de l'ombre à celui qu'il cache, comme l'ancien, bien que
	 * sa collision soit une dalle : trois cases plus bas, le soleil passe à côté pour une rangée sur deux.
	 */
	@GameTest(environment = SOLAR, maxTicks = 200)
	public void shipPanelAveragesItsEightCells(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		Block sized = ModBlocks.SOLAR_PANEL_4X2X1;
		BlockPos old = BlockPos.ZERO;
		BlockPos lit = Footprints.mainAt(sized, new BlockPos(0, 0, 1), FLAT);
		BlockPos half = Footprints.mainAt(sized, new BlockPos(0, 0, 5), FLAT);
		BlockPos hidden = Footprints.mainAt(sized, new BlockPos(0, 0, 9), FLAT);
		BlockPos roof = Footprints.mainAt(sized, new BlockPos(0, 3, 9), FLAT);
		storage.setBlockState(old, ModBlocks.SOLAR_PANEL.defaultBlockState());
		for (BlockPos main : List.of(lit, half, hidden, roof)) {
			Footprints.put(storage, sized, main, FLAT);
		}
		for (BlockPos cell : flatCells(new BlockPos(0, 0, 5)).subList(4, 8)) {
			storage.setBlockState(cell.above(), armor());
		}
		// Support du panneau du dessus, hors du chemin des rayons (ils partent vers l'est).
		storage.setBlockState(new BlockPos(-1, 0, 9), armor());
		storage.setBlockState(new BlockPos(-1, 1, 9), armor());
		storage.setBlockState(new BlockPos(-1, 2, 9), armor());
		storage.setBlockState(new BlockPos(-1, 3, 9), armor());
		for (int part = 0; part < 8; part++) {
			BlockState cell = Footprints.block(sized).cellState(Footprints.mainState(sized, FLAT, BuildStage.COMPLETE), part);
			helper.assertTrue(SolarExposure.occludes(cell), "un panneau arrête le soleil : " + cell);
		}
		ShipEntity ship = sky(helper, storage);
		TestCleanups.always(helper, ship::discard);
		helper.succeedWhen(() -> {
			double reference = aboard(helper, ship, old).availableOutput();
			helper.assertTrue(Math.abs(reference - 0.8 * peak(ModBlocks.SOLAR_PANEL)) < 1.0e-6, "ancien panneau à bord : " + reference);
			helper.assertValueEqual(aboard(helper, ship, lit).availableOutput(), reference, "nouveau panneau à bord");
			helper.assertValueEqual(aboard(helper, ship, half).availableOutput(), reference / 2.0, "à demi à l'ombre, à bord");
			helper.assertValueEqual(aboard(helper, ship, roof).availableOutput(), reference, "panneau du dessus");
			helper.assertValueEqual(aboard(helper, ship, hidden).availableOutput(), reference / 2.0, "à l'ombre d'un autre panneau");
		});
	}

	/** Plafond de rayons : 40 nouveaux panneaux (8 rayons chacun) calculés, jamais plus de 128 rayons par tick, aucun oublié. */
	@GameTest(environment = SOLAR, maxTicks = 200)
	public void sizedPanelsShareTheRayBudget(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		List<BlockPos> mains = new ArrayList<>();
		for (int x = 0; x < 10; x++) {
			for (int z = 0; z < 4; z++) {
				BlockPos main = Footprints.mainAt(ModBlocks.SOLAR_PANEL_4X2X1, new BlockPos(2 * x, 0, 4 * z), FLAT);
				Footprints.put(storage, ModBlocks.SOLAR_PANEL_4X2X1, main, FLAT);
				mains.add(main);
			}
		}
		ShipEntity ship = sky(helper, storage);
		TestCleanups.always(helper, ship::discard);
		int refusedBefore = SolarBudget.refused;
		int[] used = new int[1];
		helper.onEachTick(() -> used[0] = Math.max(used[0], SolarBudget.used(helper.getLevel())));
		helper.succeedWhen(() -> {
			for (BlockPos main : mains) {
				double output = aboard(helper, ship, main).availableOutput();
				helper.assertTrue(Math.abs(output - 0.8 * peak(ModBlocks.SOLAR_PANEL)) < 1.0e-6, "panneau " + main.toShortString() + " : " + output);
			}
			helper.assertTrue(used[0] > 0 && used[0] <= SolarBudget.MAX_RAYS_PER_TICK, "rayons au plus dans un tick : " + used[0]);
			helper.assertTrue(SolarBudget.refused > refusedBefore, "le plafond aurait dû retarder des calculs");
		});
	}

	/**
	 * Plus de panneaux que le plafond n'en sert à leur cadence : 400 nouveaux panneaux d'un vaisseau en mouvement voudraient 160 rayons par tick
	 * sur 128. Chacun est calculé une première fois en 26 ticks environ, puis sans cesse, le plus en retard d'abord : aucun ne garde une
	 * valeur de plus de deux tours.
	 */
	@GameTest(environment = SOLAR, maxTicks = 400)
	public void morePanelsThanTheBudgetAreAllComputed(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		List<BlockPos> mains = new ArrayList<>();
		for (int y = 0; y < 10; y++) {
			for (int x = 0; x < 10; x++) {
				for (int z = 0; z < 4; z++) {
					BlockPos main = Footprints.mainAt(ModBlocks.SOLAR_PANEL_4X2X1, new BlockPos(2 * x, y, 4 * z), FLAT);
					Footprints.put(storage, ModBlocks.SOLAR_PANEL_4X2X1, main, FLAT);
					mains.add(main);
				}
			}
		}
		ShipEntity ship = sky(helper, storage);
		TestCleanups.always(helper, ship::discard);
		Vector3d home = new Vector3d(ship.getTransform().position());
		int[] ticks = new int[1];
		helper.onEachTick(() -> {
			// Va-et-vient d'un bloc et demi : la pose change toujours assez pour la cadence rapide.
			ticks[0]++;
			ship.setPose(new Vector3d(home).add(ticks[0] / 7 % 2 * 1.5, 0.0, 0.0), ship.getTransform().rotation());
			helper.assertTrue(SolarBudget.used(helper.getLevel()) <= SolarBudget.MAX_RAYS_PER_TICK, "plafond dépassé");
		});
		long rounds = 2L * mains.size() * 8 / SolarBudget.MAX_RAYS_PER_TICK;
		helper.runAfterDelay(200, () -> {
			long now = helper.getLevel().getGameTime();
			for (BlockPos main : mains) {
				SolarPanelBlockEntity panel = TopologyTests.hosted(helper, ship, main, SolarPanelBlockEntity.class);
				helper.assertTrue(panel.computed(), "jamais calculé : " + main.toShortString());
				helper.assertTrue(now - panel.computedAt() <= rounds, "calcul vieux de " + (now - panel.computedAt()) + " ticks : " + main.toShortString());
			}
			helper.succeed();
		});
	}

	/** Les deux panneaux gardent la puissance de l'ancien : un objet vaut un objet. */
	@GameTest
	public void sizedPanelsKeepTheirPeak(GameTestHelper helper) {
		for (Block legacy : legacyPanels()) {
			Block sized = BlockSuccessors.successor(legacy);
			BlockPos main = Footprints.mainAt(sized, new BlockPos(1, 1, 1), FLAT);
			Footprints.place(helper, sized, main, FLAT);
			helper.assertValueEqual(helper.getBlockEntity(main, SolarPanelBlockEntity.class).maxOutput(), peak(legacy), "puissance crête de " + sized);
			helper.setBlock(main, Blocks.AIR);
		}
		helper.succeed();
	}
}
