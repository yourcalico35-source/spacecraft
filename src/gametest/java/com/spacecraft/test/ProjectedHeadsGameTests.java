package com.spacecraft.test;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintPart;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.composition.BlueprintComposition;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.item.WelderItem;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.staticgrid.StaticGridBases;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.joint.JointSettings;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitService;
import com.spacecraft.test.PartSite.Drone;
import com.spacecraft.test.PartSite.Work;
import com.spacecraft.test.TestPlayers.Probe;
import com.spacecraft.tools.ShipToolStatus;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Tête d'articulation demandée par une soudeuse sur la case que prévoit un plan (P9_DESIGN §9.12) : à la main et à la soudeuse de vaisseau, au
 * sol et à bord. Une seule tête et un seul paiement quand plusieurs la demandent au même tick ; refus sans rien prélever ; droits et couches ;
 * tête libre alignée rattachée plutôt que refaite. La machine entière, bâtie de rien, coûte ce qu'annonce sa composition.
 */
public class ProjectedHeadsGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String TALL = "spacecraft-test:empty_48x24x8";
	private static final String ROOMY = "spacecraft-test:empty_32x24x32";
	private static final UUID OWNER = ShipToolGameTests.TOOL_OWNER;
	private static final BlockPos ABOARD = new BlockPos(9, 8, 3);
	private static final BlockPos GROUND = new BlockPos(9, 3, 3);
	private static final String REACHED_GROW = "message.spacecraft.ship.limit.reached_grow";
	/** « Mod de protection » de test : positions monde refusées, et combien de fois il y a été consulté. */
	private static final Map<BlockPos, AtomicInteger> DENIED_USE = new ConcurrentHashMap<>();

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
			AtomicInteger asked = DENIED_USE.get(hit.getBlockPos());
			if (asked == null) {
				return InteractionResult.PASS;
			}
			asked.incrementAndGet();
			return InteractionResult.FAIL;
		});
	}

	// --- Aides ------------------------------------------------------------------------------------------------------

	private static PartSite site(GameTestHelper helper, boolean aboard) {
		BlueprintData plan = PartSite.chain(0, JointKind.ROTOR);
		return aboard ? PartSite.aboard(helper, plan, 0, ABOARD) : PartSite.ground(helper, plan, 0, GROUND);
	}

	/** Composants annoncés par la composition du plan. */
	private static Map<Item, Integer> announced(BlueprintData plan) {
		Map<Item, Integer> units = new HashMap<>();
		BlueprintComposition.of(plan).components().forEach(total -> units.put(total.item(), total.count()));
		return units;
	}

	private static void assertMessage(GameTestHelper helper, Probe player, String key, String what) {
		helper.assertTrue(player.overlays.stream().anyMatch(message -> message.getContents() instanceof TranslatableContents contents
			&& contents.getKey().equals(key)), what + " : " + key + " attendu, " + player.overlays);
	}

	/** Ni tête, ni plaque prise : le joueur et la soudeuse de vaisseau ont essayé deux fois. */
	private static void assertNoHead(GameTestHelper helper, PartSite site, Probe player, Drone drone, String what) {
		Work work = site.head(1);
		int plates = ConstructionTests.count(player, ModItems.STEEL_PLATE);
		int stock = drone.left();
		player.overlays.clear();
		for (int i = 0; i < 2; i++) {
			PartSite.weld(player, work);
			drone.weld(work);
		}
		helper.assertFalse(site.base(1).hasHead(), what + " : tête créée");
		helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), plates, what + " : plaques du joueur");
		helper.assertValueEqual(drone.left(), stock, what + " : plaques de la soudeuse");
		helper.assertValueEqual(SuitService.runtime(player).energy(), 1.0, what + " : énergie de la combinaison");
		helper.assertTrue(player.overlays.size() <= 1, what + " : un seul message, " + player.overlays);
	}

	// --- Bâtir --------------------------------------------------------------------------------------------------------

	/**
	 * Machine à trois articulations bâtie de rien par un joueur, avec exactement les composants que la composition du plan annonce, moins ceux
	 * de la batterie et du projecteur déjà là : tout est complet et il ne reste rien. Le nombre de blocs est celui du plan entier.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 900)
	public void handWeldedMachineCostsItsComposition(GameTestHelper helper) {
		PartSite site = PartSite.bare(helper, PartSite.chain(1, JointKind.ROTOR, JointKind.PISTON, JointKind.HINGE), 0, ABOARD);
		Probe player = PartSite.welder(helper, "machine");
		Map<Item, Integer> units = toBuild(helper, site);
		PartSite.give(player, units);
		helper.assertValueEqual(PartSite.left(player, units), PartSite.total(units), "préparation : le compte y est");
		buildAll(helper, site, work -> PartSite.weld(player, work), () -> PartSite.left(player, units));
	}

	/** La même chose à la soudeuse de vaisseau, réseau rempli du compte exact, projection couchée d'un quart de tour. */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 900)
	public void shipWeldedMachineCostsItsComposition(GameTestHelper helper) {
		PartSite site = PartSite.bare(helper, PartSite.chain(0, JointKind.HINGE, JointKind.ROTOR, JointKind.PISTON), 5, new BlockPos(16, 10, 16));
		Drone drone = Drone.create(helper, OWNER, new BlockPos(4, 4, 4));
		drone.fill(toBuild(helper, site));
		buildAll(helper, site, drone::weld, drone::left);
	}

	/** Piston d'aujourd'hui, à deux cases, qui porte un bras : même compte exact, le piston payé une fois. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 900)
	public void twoCellPistonCostsItsComposition(GameTestHelper helper) {
		BlockState piston = ModBlocks.PISTON_1X1X2.defaultBlockState().setValue(FootprintBlock.ORIENTATION,
			FacingRollBlock.orientation(PartSite.base(JointKind.PISTON, 0)));
		ShipBlockStorage deck = PartSite.deck(piston);
		MultiCellBlock.secondaries(piston, PartSite.BASE).forEach(cell -> deck.setBlockState(cell.pos(), cell.state()));
		ShipBlockStorage arm = new ShipBlockStorage();
		arm.setBlockState(PartSite.HEAD, PartSite.head(JointKind.PISTON, piston));
		arm.setBlockState(PartSite.FRONT, TopologyTests.armor());
		arm.setBlockState(PartSite.SIDE, TopologyTests.armor());
		BlueprintData plan = PartSite.capture(deck).withParts(List.of(new BlueprintPart(0, PartSite.BASE, PartSite.HEAD, 0.0,
			PartSite.capture(arm).grid(0))));
		PartSite site = PartSite.bare(helper, plan, 0, ABOARD);
		Probe player = PartSite.welder(helper, "piston");
		Map<Item, Integer> units = toBuild(helper, site);
		PartSite.give(player, units);
		buildAll(helper, site, work -> PartSite.weld(player, work), () -> PartSite.left(player, units));
	}

	private static Map<Item, Integer> toBuild(GameTestHelper helper, PartSite site) {
		BlueprintComposition composition = BlueprintComposition.of(site.plan);
		helper.assertValueEqual(composition.total() + composition.count(ModBlocks.PISTON_1X1X2), site.plan.totalBlockCount(), "blocs du plan entier");
		Map<Item, Integer> units = announced(site.plan);
		PartSite.cost(ModBlocks.BATTERY, ModBlocks.PROJECTOR).forEach((item, count) -> units.merge(item, -count, Integer::sum));
		units.values().removeIf(count -> count == 0);
		return units;
	}

	private static void buildAll(GameTestHelper helper, PartSite site, Consumer<Work> weld, Supplier<Integer> left) {
		boolean[] finished = new boolean[1];
		helper.onEachTick(() -> {
			if (finished[0] || !site.projector.isProjecting()) {
				return;
			}
			for (int i = 0; i < 8 && site.nextOfAll() instanceof Work work; i++) {
				weld.accept(work);
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				ProjectionCompare.Report report = site.projector.refreshReport();
				// Un projecteur ne se tourne pas avec sa projection : couchée, elle le voit mal orienté.
				int turned = site.projector.projection().transform().rotation() == AxisRotation.IDENTITY ? 0 : 1;
				helper.assertTrue(report.built() == site.plan.totalBlockCount() - turned && report.conflicts() == turned && report.remaining() == turned,
					"reste à faire : " + report);
			})
			.thenExecute(() -> {
				finished[0] = true;
				helper.assertValueEqual(left.get(), 0, "composants de trop");
			})
			.thenSucceed();
	}

	/**
	 * Tête automatique, deux soudeuses de vaisseau et un joueur au même tick, dans trois ordres, au sol et à bord : une seule tête, et toutes les
	 * plaques prises sont dedans.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 100)
	public void oneHeadAndOnePaymentPerTick(GameTestHelper helper) {
		Probe player = PartSite.welder(helper, "ensemble");
		Drone first = Drone.create(helper, OWNER, new BlockPos(30, 10, 3));
		Drone second = Drone.create(helper, OWNER, new BlockPos(38, 10, 3));
		var sequence = helper.startSequence();
		for (int i = 0; i < 6; i++) {
			boolean aboard = i % 2 == 0;
			int order = i / 2;
			String what = (aboard ? "à bord" : "au sol") + ", ordre " + order;
			PartSite[] site = new PartSite[1];
			CargoContainerBlockEntity[] cargo = new CargoContainerBlockEntity[1];
			// Au sol, une grille reprise au même endroit ne se refait qu'après un délai : chaque machine a sa place.
			BlockPos ground = new BlockPos(3 + 9 * order, 3, 3);
			sequence = sequence.thenExecuteAfter(1, () -> {
				BlueprintData plan = PartSite.chain(0, JointKind.ROTOR);
				BlockPos beside = PartSite.BASE.east();
				BlockState container = ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState();
				if (aboard) {
					site[0] = PartSite.aboard(helper, plan, 0, ABOARD, storage -> storage.setBlockState(beside, container));
					cargo[0] = TopologyTests.hosted(helper, site[0].ship, beside, CargoContainerBlockEntity.class);
				} else {
					site[0] = PartSite.ground(helper, plan, 0, ground);
					BlockPos pos = ground.offset(beside.subtract(PartSite.PROJECTOR));
					helper.setBlock(pos, container);
					cargo[0] = helper.getBlockEntity(pos, CargoContainerBlockEntity.class);
				}
			}).thenExecuteAfter(3, () -> {
				site[0].tick();
				JointBaseBlockEntity base = site[0].base(1);
				Work work = site[0].head(1);
				PartSite.equip(player);
				ConstructionTests.give(player, ModItems.STEEL_PLATE, 4);
				cargo[0].setItem(0, new ItemStack(ModItems.STEEL_PLATE, 4));
				first.fill(Map.of(ModItems.STEEL_PLATE, 4));
				second.fill(Map.of(ModItems.STEEL_PLATE, 4));
				List<Runnable> all = switch (order) {
					case 0 -> List.of(() -> auto(base), () -> first.weld(work), () -> second.weld(work), () -> PartSite.weld(player, work));
					case 1 -> List.of(() -> first.weld(work), () -> second.weld(work), () -> PartSite.weld(player, work), () -> auto(base));
					default -> List.of(() -> PartSite.weld(player, work), () -> PartSite.weld(player, work), () -> auto(base), () -> first.weld(work));
				};
				all.forEach(Runnable::run);
				List<ShipEntity> heads = ShipManager.get(helper.getLevel()).intersecting(AABB.ofSize(work.center(), 0.5, 0.5, 0.5)).stream()
					.filter(ship -> ship.getBlockState(BlockPos.ZERO).getBlock() instanceof JointHeadBlock).toList();
				helper.assertTrue(base.hasHead() && heads.size() == 1, what + " : " + heads.size() + " tête(s)");
				ShipEntity head = heads.getFirst();
				BlockState state = head.getBlockState(BlockPos.ZERO);
				int inside = BuildStage.isComplete(state) ? PartSite.total(ConstructionTests.listOf(state.getBlock()))
					: head.getConstructionState(BlockPos.ZERO).mounted();
				int left = ConstructionTests.count(player, ModItems.STEEL_PLATE) + TopologyTests.count(cargo[0], ModItems.STEEL_PLATE) + first.left() + second.left();
				helper.assertValueEqual(16 - left, inside, what + " : plaques prises, et dans la tête");
				helper.assertTrue(inside >= 1, what + " : payée");
				head.discard();
				player.getInventory().clearContent();
				first.cargo().clearContent();
				second.cargo().clearContent();
				first.tool().clearContent();
				second.tool().clearContent();
				cargo[0].clearContent();
				site[0].close();
			});
		}
		sequence.thenSucceed();
	}

	private static void auto(JointBaseBlockEntity base) {
		JointHeads.autoHead(base, base.gridContext());
	}

	/** Tête détachée et restée en place : la souder la rattache, avec son bras, sans rien payer. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 60)
	public void alignedHeadIsAttachedAgain(GameTestHelper helper) {
		Probe player = PartSite.welder(helper, "rattache");
		Drone drone = Drone.create(helper, OWNER, new BlockPos(30, 10, 3));
		helper.runAfterDelay(2, () -> {
			for (boolean byHand : new boolean[] {true, false}) {
				PartSite site = site(helper, true);
				site.tick();
				ShipEntity head = site.addHead(1);
				helper.assertTrue(JointHeads.detach(site.base(1), site.base(1).gridContext(), "test"), "préparation : tête détachée");
				site.tick();
				helper.assertTrue(site.find(1) == null, "préparation : la partie attend");
				ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
				drone.fill(Map.of(ModItems.STEEL_PLATE, 2));
				if (byHand) {
					PartSite.weld(player, site.head(1));
				} else {
					drone.weld(site.head(1));
				}
				String what = byHand ? "à la main" : "soudeuse de vaisseau";
				helper.assertTrue(site.base(1).hasHead(), what + " : pas de tête, " + player.overlays + " " + drone.tool().status());
				site.tick();
				helper.assertTrue(site.part(1).ship() == head, what + " : une autre tête");
				helper.assertTrue(ConstructionTests.count(player, ModItems.STEEL_PLATE) == 2 && drone.left() == 2, what + " : rien à payer");
				player.getInventory().clearContent();
				PartSite.equip(player);
				drone.cargo().clearContent();
				site.close();
			}
			helper.succeed();
		});
	}

	// --- Refus --------------------------------------------------------------------------------------------------------

	/**
	 * Base entamée, limite d'articulations, case prise, puis rien pour payer : aucune tête, rien de prélevé, un message clair ; la soudeuse de
	 * vaisseau dit pourquoi elle ne fait rien. Ensuite, tout remis en ordre, la même case donne une tête.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 100)
	public void refusedHeadTakesNothingAboard(GameTestHelper helper) {
		refusedHeadTakesNothing(helper, true);
	}

	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 100)
	public void refusedHeadTakesNothingOnTheGround(GameTestHelper helper) {
		refusedHeadTakesNothing(helper, false);
	}

	private static void refusedHeadTakesNothing(GameTestHelper helper, boolean aboard) {
		PartSite site = site(helper, aboard);
		Probe player = PartSite.welder(helper, "refus");
		Drone drone = Drone.create(helper, OWNER, new BlockPos(30, 10, 3));
		int maxJoints = JointSettings.maxJointsPerCluster;
		ShipEntity[] stone = new ShipEntity[1];
		TestCleanups.always(helper, () -> JointSettings.maxJointsPerCluster = maxJoints);
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				site.tick();
				ConstructionTests.give(player, ModItems.STEEL_PLATE, 4);
				drone.fill(Map.of(ModItems.STEEL_PLATE, 4));
				JointBaseBlockEntity base = site.base(1);
				BlockState whole = base.getBlockState();
				setBase(helper, site, whole.setValue(BuildStage.PROPERTY, BuildStage.FRAME), true);
				site.base(1).updateFunctional(site.projector.gridContext());
				helper.assertFalse(site.base(1).isFunctional(), "préparation : base entamée");
				Work work = site.head(1);
				PartSite.weld(player, work);
				helper.assertFalse(site.base(1).hasHead(), "base entamée : tête créée");
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 4, "base entamée : plaques du joueur");
				assertMessage(helper, player, "message.spacecraft.joint.head_base_damaged", "base entamée");
				setBase(helper, site, whole, false);
				site.base(1).updateFunctional(site.projector.gridContext());
			})
			// Au sol, la grille d'un bloc remplacé est refaite après un délai.
			.thenExecuteAfter(15, () -> {
				site.tick();
				JointSettings.maxJointsPerCluster = 0;
				assertNoHead(helper, site, player, drone, "limite d'articulations");
				assertMessage(helper, player, "message.spacecraft.joint.limit", "limite d'articulations");
				helper.assertValueEqual(drone.tool().status(), ShipToolStatus.HEAD_REFUSED, "limite d'articulations");
				helper.assertValueEqual(site.base(1).status(), JointBaseBlockEntity.Status.LIMIT, "écran de la base");
				JointSettings.maxJointsPerCluster = maxJoints;
				// La soudeuse tourne pour de vrai entre deux essais : vide, elle ne peut pas faire la tête.
				drone.empty();
			})
			.thenExecuteAfter(12, () -> {
				ShipBlockStorage block = new ShipBlockStorage();
				block.setBlockState(BlockPos.ZERO, Blocks.STONE.defaultBlockState());
				stone[0] = TopologyTests.spawn(helper, block, new BlockPos(20, 12, 3));
				TestCleanups.always(helper, stone[0]::discard);
				Vec3 cell = site.head(1).center();
				stone[0].setPose(new Vector3d(cell.x, cell.y, cell.z), new Quaterniond());
			})
			.thenExecuteAfter(1, () -> {
				drone.fill(Map.of(ModItems.STEEL_PLATE, 4));
				assertNoHead(helper, site, player, drone, "case prise");
				assertMessage(helper, player, "message.spacecraft.joint.head_obstructed", "case prise");
				helper.assertValueEqual(drone.tool().status(), ShipToolStatus.OBSTRUCTED, "case prise");
				drone.empty();
				stone[0].discard();
			})
			.thenExecuteAfter(12, () -> {
				player.getInventory().clearContent();
				PartSite.equip(player);
				assertNoHead(helper, site, player, drone, "rien pour payer");
				assertMessage(helper, player, "message.spacecraft.joint.head_missing", "rien pour payer");
				helper.assertValueEqual(drone.tool().status(), ShipToolStatus.MISSING, "rien pour payer");
				helper.assertValueEqual(drone.tool().missing(), ModItems.STEEL_PLATE, "composant manquant");
				ConstructionTests.give(player, ModItems.STEEL_PLATE, 1);
				PartSite.weld(player, site.head(1));
				site.tick();
				helper.assertValueEqual(site.compare(1).weld(), 1, "tout en ordre : tête à souder, " + player.overlays);
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 0, "payée d'une plaque");
			})
			.thenSucceed();
	}

	/** Remplace la base de la partie 1 (même bloc, autre palier). */
	private static void setBase(GameTestHelper helper, PartSite site, BlockState state, boolean frame) {
		BlockPos cell = site.projector.projection().transform().toGrid(PartSite.BASE);
		if (site.ship != null) {
			site.ship.setBlockState(cell, state);
			site.ship.setConstructionState(cell, frame ? ConstructionRules.frame(ConstructionDefinitions.get(state)) : null);
		} else {
			helper.getLevel().setBlockAndUpdate(cell, state);
		}
	}

	/**
	 * Projecteur et base de A : ni un étranger, ni sa soudeuse ne lui font une tête ; base d'un autre au milieu du chantier de A : ni A, ni sa
	 * soudeuse. L'équipier de A, lui, la fait. Un plan d'autrui en créatif : refusé aussi.
	 */
	@GameTest(environment = PROTECTION, structure = TALL, maxTicks = 60)
	public void strangersAskForNoHead(GameTestHelper helper) {
		OwnershipGameTests.Cast cast = OwnershipGameTests.cast(helper, new BlockPos(1, 1, 1));
		UUID a = cast.a.getUUID();
		UUID b = cast.b.getUUID();
		Drone ofA = Drone.create(helper, a, new BlockPos(30, 10, 3));
		Drone ofB = Drone.create(helper, b, new BlockPos(38, 10, 3));
		Probe creative = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(1, 1, 1), TestPlayers.uniqueName("creatif"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, creative));
		helper.getLevel().getScoreboard().addPlayerToTeam(creative.getScoreboardName(), cast.team);
		PartSite[] sites = new PartSite[2];
		helper.runAfterDelay(1, () -> {
			sites[0] = site(helper, true);
			sites[0].ship.setOwner(a, cast.a.getScoreboardName());
			sites[1] = PartSite.ground(helper, PartSite.chain(0, JointKind.ROTOR), 0, new BlockPos(20, 3, 3));
			sites[1].projector.setPlacer(a, cast.a.getScoreboardName());
			sites[1].base(1).setPlacer(a, cast.a.getScoreboardName());
		});
		helper.runAfterDelay(4, cast.last(helper, () -> {
			for (Probe player : List.of(cast.a, cast.b, cast.c, creative)) {
				ConstructionTests.give(PartSite.equip(player), ModItems.STEEL_PLATE, 2);
			}
			ofA.fill(Map.of(ModItems.STEEL_PLATE, 2));
			ofB.fill(Map.of(ModItems.STEEL_PLATE, 2));
			for (PartSite site : sites) {
				String what = site.ship == null ? "au sol" : "à bord";
				site.tick();
				assertNoHead(helper, site, cast.b, ofB, what + ", étranger");
				helper.assertTrue(cast.b.denied(site.ship == null ? WelderItem.PROJECTION_DENIED : "message.spacecraft.ship.owned_by", cast.a.getScoreboardName()),
					what + " : refus au nom de A, " + cast.b.overlays);
				if (site.ship == null) {
					site.base(1).setPlacer(b, cast.b.getScoreboardName());
					assertNoHead(helper, site, cast.a, ofA, what + ", base d'un autre");
					helper.assertFalse(cast.a.overlays.isEmpty(), what + " : refus annoncé");
					site.base(1).setPlacer(a, cast.a.getScoreboardName());
				}
				PartSite.weld(creative, site.head(1));
				helper.assertFalse(site.base(1).hasHead(), what + " : tête gratuite pour un plan d'autrui");
				assertMessage(helper, creative, ProjectionService.CREATIVE_DENIED, what + ", équipier en créatif");
				creative.overlays.clear();
				RateLimits.forget(creative);
				int before = ConstructionTests.count(cast.c, ModItems.STEEL_PLATE);
				PartSite.weld(cast.c, site.head(1));
				helper.assertTrue(site.base(1).hasHead(), what + " : équipier de A, " + cast.c.overlays);
				helper.assertValueEqual(ConstructionTests.count(cast.c, ModItems.STEEL_PLATE), before - 1, what + " : une plaque payée");
				site.tick();
				helper.assertValueEqual(site.part(1).ship().owner(), a, what + " : la tête est au propriétaire de la base");
			}
			helper.succeed();
		}));
	}

	/**
	 * Tête d'un autre joueur, libre et alignée devant la base de A : A et sa soudeuse n'en font pas une deuxième, et le message dit pourquoi au
	 * lieu de « place occupée ». Partie, la même case donne une tête à A.
	 */
	@GameTest(environment = PROTECTION, structure = TALL, maxTicks = 60)
	public void someoneElsesHeadIsNamed(GameTestHelper helper) {
		OwnershipGameTests.Cast cast = OwnershipGameTests.cast(helper, new BlockPos(1, 1, 1));
		Drone drone = Drone.create(helper, cast.a.getUUID(), new BlockPos(30, 10, 3));
		PartSite site = site(helper, true);
		site.ship.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
		helper.runAfterDelay(2, cast.last(helper, () -> {
			ShipEntity head = site.addHead(1);
			JointBaseBlockEntity base = site.base(1);
			helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "préparation : tête détachée");
			head.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			site.tick();
			ConstructionTests.give(PartSite.equip(cast.a), ModItems.STEEL_PLATE, 2);
			drone.fill(Map.of(ModItems.STEEL_PLATE, 2));
			assertNoHead(helper, site, cast.a, drone, "tête de B alignée");
			assertMessage(helper, cast.a, "message.spacecraft.joint.head_foreign", "tête de B alignée");
			helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.HEAD_OBSTRUCTED, "écran de la base");
			helper.assertValueEqual(drone.tool().status(), ShipToolStatus.OBSTRUCTED, "soudeuse de vaisseau");
			helper.assertTrue(head.dock().links().isEmpty(), "la tête de B reste libre");
			assertKey(helper, JointHeads.refusalMessage(JointHeads.Result.FAILED, base, base.gridContext()), "message.spacecraft.joint.head_failed");
			head.discard();
			PartSite.weld(cast.a, site.head(1));
			helper.assertTrue(base.hasHead(), "place libre : " + cast.a.overlays);
			site.tick();
			site.part(1);
			helper.succeed();
		}));
	}

	private static void assertKey(GameTestHelper helper, Component message, String key) {
		helper.assertTrue(message != null && message.getContents() instanceof TranslatableContents contents && contents.getKey().equals(key),
			key + " attendu : " + message);
	}

	/**
	 * Un mod de protection refuse la case de la base, pas celle de la tête : ni le joueur, soudeuse tenue une seconde et demie, ni la soudeuse de
	 * vaisseau ne font de tête, et le mod n'est consulté que de loin en loin. La protection levée, la tête se fait sans relâcher le clic.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 80)
	public void protectedBaseIsAskedNowAndThen(GameTestHelper helper) {
		PartSite site = site(helper, false);
		Probe player = PartSite.welder(helper, "protege");
		Drone drone = Drone.create(helper, OWNER, new BlockPos(30, 10, 3)).unplugged();
		int ticks = 30;
		AtomicInteger asked = new AtomicInteger();
		BlockPos[] base = new BlockPos[1];
		TestCleanups.always(helper, () -> {
			if (base[0] != null) {
				DENIED_USE.remove(base[0]);
			}
		});
		var sequence = helper.startSequence().thenExecuteAfter(3, () -> {
			site.tick();
			base[0] = site.base(1).getBlockPos();
			DENIED_USE.put(base[0], asked);
			ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
			drone.fill(Map.of(ModItems.STEEL_PLATE, 2));
			assertNoHead(helper, site, player, drone, "base protégée");
			// Une fois pour le joueur, une fois pour la soudeuse de vaisseau.
			helper.assertValueEqual(asked.getAndSet(0), 2, "base protégée : consultations au premier essai");
		});
		for (int tick = 0; tick < ticks; tick++) {
			sequence = sequence.thenExecuteAfter(1, () -> PartSite.weld(player, site.head(1)));
		}
		sequence.thenExecute(() -> {
			helper.assertTrue(asked.get() >= 2 && asked.get() <= 4, "consultations en " + ticks + " ticks : " + asked);
			helper.assertFalse(site.base(1).hasHead(), "tête créée malgré la protection");
			helper.assertTrue(ConstructionTests.count(player, ModItems.STEEL_PLATE) == 2 && drone.left() == 2, "rien de pris");
			DENIED_USE.remove(base[0]);
		}).thenWaitUntil(() -> {
			PartSite.weld(player, site.head(1));
			helper.assertTrue(site.base(1).hasHead(), "protection levée : " + player.overlays);
		}).thenSucceed();
	}

	/**
	 * Base seule de sa grille, propriétaire à sa limite de vaisseaux : la tête en ferait un de plus. Refus au joueur et à sa soudeuse, avec le
	 * compte, rien de pris ; la limite relevée, elle se fait.
	 */
	@GameTest(environment = "spacecraft-test:ship_limits", structure = TALL, maxTicks = 100)
	public void shipLimitRefusesTheHead(GameTestHelper helper) {
		BlockPos apart = PartSite.BASE.above(2);
		BlockState rotor = PartSite.base(JointKind.ROTOR, 0);
		ShipBlockStorage deck = PartSite.deck(rotor);
		deck.setBlockState(PartSite.BASE, Blocks.AIR.defaultBlockState());
		deck.setBlockState(apart, rotor);
		BlueprintPart arm = PartSite.chain(0, JointKind.ROTOR).parts().getFirst();
		BlueprintData plan = PartSite.capture(deck).withParts(List.of(new BlueprintPart(0, apart, arm.head(), 0.0, arm.grid())));
		ShipLimitGameTests.Scene scene = new ShipLimitGameTests.Scene(helper);
		Probe player = scene.player("tetelimite", false);
		PartSite site = PartSite.ground(helper, plan, 0, GROUND);
		// Avec le pont à son nom, le joueur est à sa limite : un vaisseau et une base.
		Drone drone = Drone.create(helper, player.getUUID(), new BlockPos(30, 10, 3)).unplugged();
		helper.startSequence()
			.thenExecuteAfter(3, scene.guard(() -> {
				site.base(1).setPlacer(player.getUUID(), player.getScoreboardName());
				site.projector.setPlacer(player.getUUID(), player.getScoreboardName());
				scene.meta(player.getUUID(), "2");
				ShipLimits.status(player);
				helper.assertTrue(StaticGridBases.ensureActive(scene.server), "préparation : suivi des bases");
			}))
			.thenExecuteAfter(2, scene.guard(() -> {
				site.tick();
				ConstructionTests.give(PartSite.equip(player), ModItems.STEEL_PLATE, 2);
				drone.fill(Map.of(ModItems.STEEL_PLATE, 2));
				assertNoHead(helper, site, player, drone, "à la limite");
				ShipLimitGameTests.assertRefusal(helper, ShipLimitGameTests.lastComponent(helper, player.overlays, REACHED_GROW), REACHED_GROW, 2, 2,
					"à la limite");
				helper.assertValueEqual(site.base(1).status(), JointBaseBlockEntity.Status.SHIP_LIMIT, "écran de la base");
				helper.assertValueEqual(drone.tool().status(), ShipToolStatus.SHIP_LIMIT, "soudeuse de vaisseau");
				scene.meta(player.getUUID(), "3");
				PartSite.weld(player, site.head(1));
				helper.assertTrue(site.base(1).hasHead(), "sous la limite : " + player.overlays);
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 1, "une plaque payée");
				site.tick();
				site.part(1);
				scene.close();
			}))
			.thenSucceed();
	}

	/**
	 * Tête détachée, puis amarrée par un connecteur au vaisseau de sa base : la rattacher ferait une boucle. Refus au joueur et à la soudeuse de
	 * vaisseau, rien de pris ni de créé ; libérée, la même case la rattache pour rien.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void loopedHeadIsRefused(GameTestHelper helper) {
		BlockPos facing = PartSite.BASE.offset(1, 2, 0);
		BlockPos connector = PartSite.HEAD.above();
		PartSite site = PartSite.aboard(helper, PartSite.chain(0, JointKind.ROTOR), 0, ABOARD, storage -> {
			TopologyTests.box(storage, new BlockPos(5, 0, 1), new BlockPos(5, 3, 1), TopologyTests.armor());
			storage.setBlockState(facing, DockingTests.connector(Direction.WEST));
		});
		Probe player = PartSite.welder(helper, "boucle");
		Drone drone = Drone.create(helper, OWNER, new BlockPos(30, 10, 3)).unplugged();
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		BlockPos[] port = new BlockPos[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				head[0] = site.addHead(1);
				TestCleanups.always(helper, head[0]::discard);
				port[0] = site.cell(1, connector);
				head[0].setBlockState(port[0], DockingTests.connector(Direction.EAST));
			})
			.thenExecuteAfter(2, () -> helper.assertTrue(JointHeads.detach(site.base(1), site.base(1).gridContext(), "test"), "préparation : tête détachée"))
			.thenWaitUntil(() -> helper.assertTrue(docking.isReady(head[0], port[0]) && docking.isReady(site.ship, facing), "préparation : connecteurs prêts"))
			.thenExecute(() -> docking.requestToggle(head[0].gridContext(), port[0], player))
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(head[0], port[0], DockLink.Kind.CONNECTOR), "préparation : tête amarrée à sa base"))
			.thenExecuteAfter(2, () -> {
				site.tick();
				ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
				drone.fill(Map.of(ModItems.STEEL_PLATE, 2));
				assertNoHead(helper, site, player, drone, "boucle");
				assertMessage(helper, player, "message.spacecraft.joint.head_looped", "boucle");
				helper.assertValueEqual(site.base(1).status(), JointBaseBlockEntity.Status.HEAD_LOOPED, "écran de la base");
				helper.assertValueEqual(drone.tool().status(), ShipToolStatus.HEAD_REFUSED, "soudeuse de vaisseau");
				docking.requestToggle(head[0].gridContext(), port[0], player);
			})
			.thenWaitUntil(() -> helper.assertTrue(head[0].dock().links().isEmpty(), "préparation : connecteur ouvert"))
			.thenExecuteAfter(1, () -> {
				PartSite.weld(player, site.head(1));
				site.tick();
				helper.assertTrue(site.part(1).ship() == head[0], "libérée : la même tête, " + player.overlays);
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 2, "rien à payer");
			})
			.thenSucceed();
	}

	/**
	 * Soudeuse de vaisseau devant une base à peine commencée : elle ne lui demande pas de tête, même sans rien d'autre à faire ; approvisionnée du
	 * compte exact, elle finit la base, puis la tête, et il ne reste rien.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 400)
	public void shipWelderFinishesTheBaseFirst(GameTestHelper helper) {
		PartSite site = site(helper, true);
		Drone drone = Drone.create(helper, OWNER, new BlockPos(30, 10, 3)).unplugged();
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				setBase(helper, site, site.base(1).getBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME), true);
				site.base(1).setAutoHead(false);
				site.base(1).updateFunctional(site.projector.gridContext());
			})
			.thenWaitUntil(() -> {
				site.tick();
				drone.aim(site.head(1), Drone.CENTERED);
				drone.once();
				helper.assertValueEqual(drone.tool().status(), ShipToolStatus.MISSING, "rien en soute : il manque de quoi finir la base");
			})
			.thenExecute(() -> {
				helper.assertValueEqual(site.base(1).status(), JointBaseBlockEntity.Status.NO_HEAD, "aucune tête demandée à une base entamée");
				Map<Item, Integer> units = PartSite.cost(ModBlocks.ROTOR, ModBlocks.jointHead(JointKind.ROTOR));
				// La première unité de la base est déjà dedans.
				units.merge(ConstructionDefinitions.get(ModBlocks.ROTOR).unit(0), -1, Integer::sum);
				drone.fill(units);
			})
			.thenWaitUntil(() -> {
				site.tick();
				JointBaseBlockEntity base = site.base(1);
				boolean before = base.isFunctional();
				drone.aim(site.head(1), Drone.CENTERED);
				drone.once();
				helper.assertFalse(base.hasHead() && !before, "tête née d'une base entamée");
				site.tick();
				helper.assertTrue(site.find(1) != null && BuildStage.isComplete(site.state(1, PartSite.HEAD)), "tête achevée : " + drone.tool().status());
			})
			.thenExecute(() -> {
				helper.assertTrue(BuildStage.isComplete(site.base(1).getBlockState()), "base achevée");
				helper.assertValueEqual(drone.left(), 0, "compte exact");
			})
			.thenSucceed();
	}

	/**
	 * La raison d'un refus reste à l'écran de la base tant que quelqu'un demande la tête, puis s'efface ; celle de la tête automatique, qui
	 * redemande d'elle-même au même rythme, reste.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 330)
	public void refusalFadesWhenNobodyAsks(GameTestHelper helper) {
		PartSite asked = PartSite.aboard(helper, PartSite.chain(0, JointKind.ROTOR), 0, ABOARD);
		PartSite automatic = PartSite.aboard(helper, PartSite.chain(0, JointKind.ROTOR), 0, new BlockPos(24, 8, 3));
		Probe player = PartSite.welder(helper, "alerte");
		int again = JointBaseBlockEntity.HEAD_RETRY_TICKS - 20;
		boolean[] watched = new boolean[1];
		helper.onEachTick(() -> {
			if (watched[0]) {
				helper.assertValueEqual(automatic.base(1).status(), JointBaseBlockEntity.Status.HEAD_MISSING, "tête automatique : raison gardée");
			}
		});
		Runnable ask = () -> {
			PartSite.weld(player, asked.head(1));
			helper.assertValueEqual(asked.base(1).status(), JointBaseBlockEntity.Status.HEAD_MISSING, "demande sans composant");
		};
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				asked.tick();
				automatic.base(1).setAutoHead(true);
				ask.run();
			})
			.thenWaitUntil(() -> helper.assertValueEqual(automatic.base(1).status(), JointBaseBlockEntity.Status.HEAD_MISSING, "tête automatique, rien à bord"))
			.thenExecute(() -> watched[0] = true)
			.thenExecuteAfter(again, ask)
			.thenExecuteAfter(again, () -> {
				helper.assertValueEqual(asked.base(1).status(), JointBaseBlockEntity.Status.HEAD_MISSING, "redemandée entre-temps : raison gardée");
				helper.assertTrue(asked.base(1).statusDetail().bad(), "en alerte");
			})
			.thenExecuteAfter(25, () -> {
				helper.assertValueEqual(asked.base(1).status(), JointBaseBlockEntity.Status.NO_HEAD, "plus personne ne demande : raison effacée");
				helper.assertFalse(asked.base(1).statusDetail().bad(), "plus d'alerte");
			})
			.thenExecuteAfter(again, () -> watched[0] = false)
			.thenSucceed();
	}

	/** Couche de la tête masquée : personne ne la demande ; montrée, elle se fait. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 40)
	public void hiddenHeadIsNotBuilt(GameTestHelper helper) {
		PartSite site = site(helper, true);
		Probe player = PartSite.welder(helper, "masque");
		Drone drone = Drone.create(helper, OWNER, new BlockPos(30, 10, 3));
		helper.runAfterDelay(2, () -> {
			site.tick();
			ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
			drone.fill(Map.of(ModItems.STEEL_PLATE, 2));
			for (ProjectionLayers hidden : List.of(new ProjectionLayers(ProjectionLayers.Mode.UP_TO, 2), new ProjectionLayers(ProjectionLayers.Mode.SINGLE, 4))) {
				site.projector.setLayers(hidden);
				helper.assertTrue(ProjectionService.headAt(site.ship.gridContext(), site.head(1).cell()) == null, "masquée : " + hidden);
				assertNoHead(helper, site, player, drone, "masquée, " + hidden);
				helper.assertTrue(player.overlays.isEmpty(), "case vide, rien à dire : " + player.overlays);
			}
			site.projector.setLayers(new ProjectionLayers(ProjectionLayers.Mode.SINGLE, 3));
			PartSite.weld(player, site.head(1));
			helper.assertTrue(site.base(1).hasHead(), "montrée : " + player.overlays);
			helper.succeed();
		});
	}
}
