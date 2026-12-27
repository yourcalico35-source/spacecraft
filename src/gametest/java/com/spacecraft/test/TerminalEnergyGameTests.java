package com.spacecraft.test;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.life.AirVentBlockEntity;
import com.spacecraft.content.blockentity.life.GasGeneratorBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.blockentity.ship.GyroscopeBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.menu.MachineLayout;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerNetwork;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.LogicBlockEntity;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.GridTerminalMenu;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.logic.terminal.TerminalSettings;
import com.spacecraft.logic.terminal.TerminalUsage;
import com.spacecraft.logic.terminal.UsageReader;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.grid.ShipSuitSupport;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Énergie du terminal de grille (2026-12-22, {@link UsageReader}, {@link ConstructView}) : consommation réelle des blocs que le joueur
 * peut commander, par bloc, par type et par grille. Valeurs attendues au watt près, blocs éteints ou abîmés, rationnement, grilles
 * amarrées et tête d'articulation, blocs d'autrui exclus de tout, bornes, aucun coût sans terminal ouvert, réseau reconstruit entre la
 * demande et la lecture, et maximum annoncé jamais dépassé par aucun consommateur du mod.
 */
public class TerminalEnergyGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	/** Rangée du monde : batterie au centre, lampes et antenne contre elle ou entre elles. */
	private static final BlockPos BATTERY = new BlockPos(4, 2, 3);
	private static final long LAMP_W = watts(BlockDefinitions.INTERIOR_LIGHT.powerMW());
	private static final long BATTERY_CHARGE_W = watts(BlockDefinitions.BATTERY.maxInputMW());

	/**
	 * Vue de terminal menée par le test : un appel par tick, après les grilles et les vaisseaux du tick. Les droits sont ceux du
	 * joueur, comme au menu.
	 */
	private static final class Terminal {
		private final ServerPlayer player;
		private final Supplier<@Nullable GridContext> source;
		private final ConstructView view = new ConstructView(true);

		Terminal(ServerPlayer player, Supplier<@Nullable GridContext> source) {
			this.player = player;
			this.source = source;
		}

		void tick() {
			GridContext context = source.get();
			if (context != null) {
				view.tick(player, 1, context, null, null);
			}
		}

		/** Dernière énergie envoyée ; vide tant que rien n'est parti. */
		TerminalUsage usage() {
			TerminalUsage usage = view.lastUsage();
			return usage == null ? TerminalUsage.EMPTY : usage;
		}
	}

	private static long watts(double megawatts) {
		return Math.round(megawatts * 1.0e6);
	}

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	private static BatteryBlockEntity battery(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		return battery;
	}

	private static InteriorLightBlockEntity lamp(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.INTERIOR_LIGHT);
		return helper.getBlockEntity(pos, InteriorLightBlockEntity.class);
	}

	private static TerminalUsage.@Nullable TypeUsage type(TerminalUsage usage, int member, Block block) {
		return usage.types().stream().filter(type -> type.member() == member && type.block() == block).findFirst().orElse(null);
	}

	private static TerminalUsage.@Nullable BlockUsage block(TerminalUsage usage, SEBlockEntity block) {
		return usage.blocks().stream().filter(entry -> entry.blockId() == block.blockId()).findFirst().orElse(null);
	}

	private static long consumed(TerminalUsage usage) {
		return usage.types().stream().mapToLong(TerminalUsage.TypeUsage::nowW).sum() + usage.members().stream().mapToLong(TerminalUsage.MemberPower::suitsW).sum();
	}

	private static long blocksNow(TerminalUsage usage) {
		return usage.blocks().stream().mapToLong(TerminalUsage.BlockUsage::nowW).sum();
	}

	private static long sum(TerminalUsage usage, ToLongFunction<TerminalUsage.MemberPower> value) {
		return usage.members().stream().mapToLong(value).sum();
	}

	/** Production + décharge = consommation + recharge, à un watt d'arrondi par nœud près (construction entière, tous blocs permis). */
	private static void assertBalanced(GameTestHelper helper, TerminalUsage usage, int nodes) {
		long in = sum(usage, TerminalUsage.MemberPower::producedW) + sum(usage, TerminalUsage.MemberPower::dischargeW);
		long out = consumed(usage) + sum(usage, TerminalUsage.MemberPower::chargeW);
		helper.assertTrue(Math.abs(in - out) <= nodes, "bilan équilibré : " + in + " W fournis, " + out + " W reçus, " + usage);
	}

	private static void assertType(GameTestHelper helper, TerminalUsage usage, int member, Block block, int count, int active, long nowW, long maxW) {
		TerminalUsage.TypeUsage expected = new TerminalUsage.TypeUsage(member, block, count, active, nowW, maxW);
		helper.assertTrue(expected.equals(type(usage, member, block)), "attendu " + expected + ", lu " + usage);
	}

	private static void assertBlock(GameTestHelper helper, TerminalUsage usage, SEBlockEntity block, long nowW, long maxW) {
		TerminalUsage.BlockUsage expected = new TerminalUsage.BlockUsage(block.blockId(), nowW, maxW);
		helper.assertTrue(expected.equals(block(usage, block)), "attendu " + expected + ", lu " + usage.blocks());
	}

	// --- Valeurs -------------------------------------------------------------------------------------------------------

	/**
	 * Vrai terminal ouvert sur une base (batterie, deux lampes, antenne) : rien au tick de l'ouverture (aucun relevé n'existe), tout au
	 * tick suivant ; chaque type est la somme de ses blocs, la batterie fournit exactement le total.
	 */
	@GameTest(maxTicks = 60)
	public void energyArrivesOneTickAfterTheList(GameTestHelper helper) {
		BatteryBlockEntity battery = battery(helper, BATTERY);
		InteriorLightBlockEntity east = lamp(helper, BATTERY.east());
		InteriorLightBlockEntity west = lamp(helper, BATTERY.west());
		helper.setBlock(BATTERY.above(), ModBlocks.ANTENNA);
		TransmitterBlockEntity antenna = helper.getBlockEntity(BATTERY.above(), TransmitterBlockEntity.class);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 2, 1), uniqueName("nrj"));
		GridTerminalMenu[] menu = new GridTerminalMenu[1];
		long antennaW = watts(BlockDefinitions.ANTENNA.powerMW(antenna.range()));
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				PowerNetwork network = battery.gridContext().grid().power();
				helper.assertTrue(!network.readingRequested() && network.reading(helper.getLevel().getGameTime()) == null, "aucun relevé sans terminal");
				menu[0] = openOnBattery(helper, player);
				helper.assertTrue(menu[0].view().lastEntries() == 4, "liste envoyée à l'ouverture");
				helper.assertValueEqual(menu[0].view().usageSends(), 0, "pas encore d'énergie");
				helper.assertTrue(network.readingRequested(), "relevé demandé");
			})
			.thenExecuteAfter(1, () -> {
				TerminalUsage usage = menu[0].view().lastUsage();
				helper.assertTrue(usage != null && menu[0].view().usageSends() == 1, "énergie au tick suivant");
				helper.assertTrue(!usage.partial() && usage.members().size() == 1, "une grille, relevé complet");
				assertType(helper, usage, 0, ModBlocks.INTERIOR_LIGHT, 2, 2, 2 * LAMP_W, 2 * LAMP_W);
				assertType(helper, usage, 0, ModBlocks.ANTENNA, 1, 1, antennaW, antennaW);
				helper.assertValueEqual(usage.types().size(), 2, "la batterie n'est pas un consommateur");
				helper.assertValueEqual(usage.blocks().size(), 3, "trois consommateurs dans la liste");
				for (InteriorLightBlockEntity lamp : List.of(east, west)) {
					assertBlock(helper, usage, lamp, LAMP_W, LAMP_W);
				}
				assertBlock(helper, usage, antenna, antennaW, antennaW);
				TerminalUsage.MemberPower member = usage.members().getFirst();
				helper.assertValueEqual(member.dischargeW(), 2 * LAMP_W + antennaW, "la batterie fournit tout");
				helper.assertTrue(member.producedW() == 0 && member.availableW() == 0 && member.chargeW() == 0, "ni production ni recharge");
				helper.assertValueEqual(member.capacityWh(), watts(battery.capacity()), "capacité");
				helper.assertValueEqual(member.storedWh(), watts(battery.stored()), "stock");
			})
			.thenExecute(() -> ConstructionTests.remove(helper, player))
			.thenSucceed();
	}

	/**
	 * Modification faite pendant que l'énergie de l'ouverture attend son relevé ({@link ConstructView#refreshSoon}) : au tick suivant, la
	 * liste repart avec le changement, et l'énergie avec elle, déjà à jour.
	 */
	@GameTest(maxTicks = 60)
	public void editWhileEnergyIsLateSendsBoth(GameTestHelper helper) {
		BatteryBlockEntity battery = battery(helper, BATTERY);
		InteriorLightBlockEntity lamp = lamp(helper, BATTERY.east());
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 2, 1), uniqueName("nrj"));
		Terminal terminal = new Terminal(player, battery::gridContext);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				terminal.tick();
				helper.assertValueEqual(terminal.view.lastEntries(), 2, "liste entière à l'ouverture");
				helper.assertValueEqual(terminal.view.usageSends(), 0, "énergie en attente");
				lamp.setEnabled(false);
				terminal.view.refreshSoon();
			})
			.thenExecuteAfter(1, () -> {
				terminal.tick();
				helper.assertValueEqual(terminal.view.lastEntries(), 1, "la lampe éteinte repart dans la liste");
				helper.assertValueEqual(terminal.view.usageSends(), 1, "l'énergie part avec elle");
				assertBlock(helper, terminal.usage(), lamp, 0, LAMP_W);
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	/**
	 * Un appareil réglé pour ne rien tirer (propulseur à 0 %, trieur sans filtre) garde sa ligne et sa place dans le compte ; un propulseur
	 * à hydrogène, qui n'a pas de réglage électrique, n'en a pas.
	 */
	@GameTest(environment = NO_GRAVITY)
	public void deviceSetToZeroKeepsItsLine(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, ModBlocks.BATTERY.defaultBlockState(),
			new BlockPos(0, 1, 0), ModBlocks.ION_THRUSTER.defaultBlockState(), new BlockPos(0, -1, 0), ModBlocks.ION_THRUSTER.defaultBlockState(),
			new BlockPos(1, 0, 0), ModBlocks.CONVEYOR_SORTER.defaultBlockState(), new BlockPos(-1, 0, 0), ModBlocks.HYDROGEN_THRUSTER.defaultBlockState()),
			new BlockPos(3, 3, 3));
		ThrusterBlockEntity zero = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), ThrusterBlockEntity.class);
		zero.setPowerLimitPct(0);
		zero.blockId();
		ship.blockEntityHost().tick();
		TerminalUsage usage = UsageReader.read(ConstructResolver.resolve(ship.gridContext()), null, id -> true, 0, helper.getLevel().getGameTime());
		long ionW = watts(BlockDefinitions.ION_THRUSTER.maxPowerMW());
		assertType(helper, usage, 0, ModBlocks.ION_THRUSTER, 2, 0, 0, ionW);
		assertBlock(helper, usage, zero, 0, 0);
		assertType(helper, usage, 0, ModBlocks.CONVEYOR_SORTER, 1, 0, 0, 0);
		helper.assertValueEqual(usage.types().size(), 2, "ni batterie ni propulseur à hydrogène");
		ship.discard();
		helper.succeed();
	}

	private static GridTerminalMenu openOnBattery(GameTestHelper helper, ServerPlayer player) {
		BlockPos at = helper.absolutePos(BATTERY);
		RateLimits.forget(player);
		helper.assertTrue(TerminalService.open(player, new ToolTarget.World(at, Direction.UP, Vec3.atCenterOf(at))), "terminal ouvert");
		return menuOf(helper, player);
	}

	private static GridTerminalMenu menuOf(GameTestHelper helper, ServerPlayer player) {
		if (!(player.containerMenu instanceof GridTerminalMenu menu)) {
			throw helper.assertionException(Component.literal("menu du terminal absent : " + player.containerMenu));
		}
		return menu;
	}

	/** Lampe éteinte : 0 W du moment, maximum inchangé, plus comptée active ; lampe sous son seuil critique : de même. */
	@GameTest(maxTicks = 80)
	public void offOrBrokenBlockDrawsNothingButKeepsItsMaximum(GameTestHelper helper) {
		battery(helper, BATTERY);
		InteriorLightBlockEntity off = lamp(helper, BATTERY.east());
		InteriorLightBlockEntity broken = lamp(helper, BATTERY.west());
		InteriorLightBlockEntity lit = lamp(helper, BATTERY.above());
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 2, 1), uniqueName("nrj"));
		Terminal terminal = new Terminal(player, lit::gridContext);
		helper.onEachTick(terminal::tick);
		helper.startSequence()
			.thenWaitUntil(() -> assertType(helper, terminal.usage(), 0, ModBlocks.INTERIOR_LIGHT, 3, 3, 3 * LAMP_W, 3 * LAMP_W))
			.thenExecute(() -> {
				off.setEnabled(false);
				ConstructionDefinition definition = ConstructionDefinitions.get(ModBlocks.INTERIOR_LIGHT);
				ConstructionService.set(broken.gridContext(), broken.gridPos(), new ConstructionState(definition.criticalUnit() + 1,
					definition.criticalIntegrity() - 1.0F));
				helper.assertTrue(!broken.isFunctional(), "lampe sous son seuil critique");
			})
			.thenExecuteAfter(ConstructView.INTERVAL + 2, () -> {
				TerminalUsage usage = terminal.usage();
				assertType(helper, usage, 0, ModBlocks.INTERIOR_LIGHT, 3, 1, LAMP_W, 3 * LAMP_W);
				assertBlock(helper, usage, off, 0, LAMP_W);
				assertBlock(helper, usage, broken, 0, LAMP_W);
				assertBlock(helper, usage, lit, LAMP_W, LAMP_W);
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	/**
	 * Pénurie : batterie laissée chaque tick avec la moitié de ce que les lampes demandent en un tick. Chaque lampe tire la moitié de sa
	 * demande, son maximum reste entier, et la batterie fournit exactement ce qui est tiré.
	 */
	@GameTest(maxTicks = 60)
	public void rationedBlocksShowWhatTheyReallyGet(GameTestHelper helper) {
		BatteryBlockEntity battery = battery(helper, BATTERY);
		InteriorLightBlockEntity east = lamp(helper, BATTERY.east());
		lamp(helper, BATTERY.west());
		lamp(helper, BATTERY.above());
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 2, 1), uniqueName("nrj"));
		Terminal terminal = new Terminal(player, battery::gridContext);
		double half = 0.5 * 3 * BlockDefinitions.INTERIOR_LIGHT.powerMW() * PowerNetwork.TICK_HOURS;
		battery.setStored(half);
		helper.onEachTick(() -> {
			terminal.tick();
			battery.setStored(half);
		});
		helper.startSequence()
			.thenWaitUntil(() -> assertType(helper, terminal.usage(), 0, ModBlocks.INTERIOR_LIGHT, 3, 3, 3 * LAMP_W / 2, 3 * LAMP_W))
			.thenExecute(() -> {
				TerminalUsage usage = terminal.usage();
				assertBlock(helper, usage, east, LAMP_W / 2, LAMP_W);
				helper.assertValueEqual(usage.members().getFirst().dischargeW(), 3 * LAMP_W / 2, "décharge");
				assertBalanced(helper, usage, 4);
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	// --- Plusieurs grilles -----------------------------------------------------------------------------------------------

	/** Base (batterie entre deux connecteurs, lampe au-dessus) et deux vaisseaux amarrés, une batterie et une à deux lampes chacun. */
	private record Docked(InteriorLightBlockEntity lamp, ShipEntity a, ShipEntity b) {
		static Docked spawn(GameTestHelper helper) {
			battery(helper, BATTERY);
			InteriorLightBlockEntity lamp = TerminalEnergyGameTests.lamp(helper, BATTERY.above());
			helper.setBlock(BATTERY.east(), DockingTests.connector(Direction.EAST));
			helper.setBlock(BATTERY.west(), DockingTests.connector(Direction.WEST));
			ShipEntity a = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), new BlockPos(1, 0, 0),
				ModBlocks.BATTERY.defaultBlockState(), new BlockPos(1, 1, 0), ModBlocks.INTERIOR_LIGHT.defaultBlockState(), new BlockPos(1, -1, 0),
				ModBlocks.INTERIOR_LIGHT.defaultBlockState()), BATTERY.east(2));
			ShipEntity b = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, ModBlocks.BATTERY.defaultBlockState(), new BlockPos(1, 0, 0),
				DockingTests.connector(Direction.EAST), new BlockPos(0, 1, 0), ModBlocks.INTERIOR_LIGHT.defaultBlockState()), BATTERY.west(3));
			a.setPose(new Vector3d(a.getTransform().position()).add(0.25, 0.0, 0.0), a.getTransform().rotation());
			b.setPose(new Vector3d(b.getTransform().position()).add(-0.25, 0.0, 0.0), b.getTransform().rotation());
			for (BatteryBlockEntity battery : List.of(TopologyTests.hosted(helper, a, new BlockPos(1, 0, 0), BatteryBlockEntity.class),
				TopologyTests.hosted(helper, b, BlockPos.ZERO, BatteryBlockEntity.class))) {
				battery.setStored(battery.capacity());
			}
			return new Docked(lamp, a, b);
		}

		void lock(GameTestHelper helper) {
			DockingService docking = DockingTests.docking(helper);
			helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(BATTERY.east()), a, BlockPos.ZERO), DockingService.LockResult.LOCKED,
				"verrouillage de A");
			helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(BATTERY.west()), b, new BlockPos(1, 0, 0)),
				DockingService.LockResult.LOCKED, "verrouillage de B");
		}

		/** Membre du vaisseau dans la construction de la base. */
		int member(ShipEntity ship) {
			List<Construct.Member> members = ConstructResolver.resolve(lamp.gridContext()).members();
			for (int i = 0; i < members.size(); i++) {
				if (members.get(i).context().ship().orElse(null) == ship) {
					return i;
				}
			}
			return -1;
		}

		void discard() {
			a.discard();
			b.discard();
		}
	}

	/** Base et deux vaisseaux amarrés, énergie partagée : chaque lampe au membre de sa grille, chaque batterie aussi, sommes justes. */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 100)
	public void dockedGridsEachHaveTheirOwnShare(GameTestHelper helper) {
		Docked scene = Docked.spawn(helper);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 4, 1), uniqueName("nrj"));
		Terminal terminal = new Terminal(player, scene.lamp()::gridContext);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				scene.lock(helper);
				helper.onEachTick(terminal::tick);
			})
			.thenExecuteAfter(ConstructView.INTERVAL * 2 + 2, () -> {
				TerminalUsage usage = terminal.usage();
				helper.assertValueEqual(usage.members().size(), 3, "trois membres");
				int a = scene.member(scene.a());
				int b = scene.member(scene.b());
				helper.assertTrue(a > 0 && b > 0 && a != b, "membres des vaisseaux : " + a + ", " + b);
				assertType(helper, usage, 0, ModBlocks.INTERIOR_LIGHT, 1, 1, LAMP_W, LAMP_W);
				assertType(helper, usage, a, ModBlocks.INTERIOR_LIGHT, 2, 2, 2 * LAMP_W, 2 * LAMP_W);
				assertType(helper, usage, b, ModBlocks.INTERIOR_LIGHT, 1, 1, LAMP_W, LAMP_W);
				helper.assertValueEqual(usage.types().size(), 3, "rien d'autre ne consomme");
				helper.assertValueEqual(blocksNow(usage), consumed(usage), "types = somme des blocs");
				// Trois batteries pleines : la décharge est partagée également, une part par grille.
				for (TerminalUsage.MemberPower member : usage.members()) {
					helper.assertTrue(Math.abs(member.dischargeW() - 4 * LAMP_W / 3) <= 1, "tiers de la décharge : " + member);
				}
				assertBalanced(helper, usage, 7);
				ConstructionTests.remove(helper, player);
				scene.discard();
			})
			.thenSucceed();
	}

	/** Protection active, vaisseau B à un autre joueur : B reste membre, sans aucune valeur ni ligne, alors que l'énergie est partagée. */
	@GameTest(environment = PROTECTION, structure = TopologyTests.WIDE, maxTicks = 100)
	public void foreignDockedShipShowsNothing(GameTestHelper helper) {
		Docked scene = Docked.spawn(helper);
		ServerPlayer owner = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 4, 1), uniqueName("nrj-a"));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 4, 5), uniqueName("nrj-b"));
		Terminal terminal = new Terminal(owner, scene.lamp()::gridContext);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				for (BlockPos pos : List.of(BATTERY, BATTERY.above(), BATTERY.east(), BATTERY.west())) {
					helper.getBlockEntity(pos, SEBlockEntity.class).setPlacer(owner.getUUID());
				}
				scene.a().setOwner(owner.getUUID(), owner.getScoreboardName());
				scene.b().setOwner(stranger.getUUID(), stranger.getScoreboardName());
				scene.lock(helper);
				helper.onEachTick(terminal::tick);
			})
			.thenExecuteAfter(ConstructView.INTERVAL * 2 + 2, () -> {
				TerminalUsage usage = terminal.usage();
				int b = scene.member(scene.b());
				helper.assertValueEqual(usage.members().size(), 3, "B reste membre");
				helper.assertValueEqual(usage.members().get(b), TerminalUsage.MemberPower.NONE, "rien de B dans le bilan");
				helper.assertTrue(usage.types().stream().noneMatch(type -> type.member() == b), "aucun type de B");
				helper.assertValueEqual(consumed(usage), 3 * LAMP_W, "lampes de la base et de A");
				helper.assertValueEqual(blocksNow(usage), 3 * LAMP_W, "aucun bloc de B");
				ConstructionTests.remove(helper, owner);
				ConstructionTests.remove(helper, stranger);
				scene.discard();
			})
			.thenSucceed();
	}

	/** Vaisseau à rotor, lampe sur la tête : elle est comptée au membre de la tête, le rotor à celui du vaisseau. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void lampOnAJointHeadCounts(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(2, 2, 2), ModBlocks.ROTOR, Direction.UP, 0);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 5, 1), uniqueName("nrj"));
		Terminal terminal = new Terminal(player, ship::gridContext);
		helper.startSequence()
			.thenExecute(() -> helper.assertValueEqual(JointHeads.attachOrAdd(base, base.gridContext(), player), JointHeads.Result.SPAWNED, "tête ajoutée"))
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null && JointTests.clusterJoint(JointTests.requireHead(helper, base)) != null,
				"groupe formé"))
			.thenExecute(() -> {
				JointTests.requireHead(helper, base).setBlockState(new BlockPos(0, 1, 0), ModBlocks.INTERIOR_LIGHT.defaultBlockState());
				helper.onEachTick(terminal::tick);
			})
			.thenExecuteAfter(ConstructView.INTERVAL * 2 + 2, () -> {
				TerminalUsage usage = terminal.usage();
				long idleW = watts(base.definition().powerMW(0.0));
				helper.assertValueEqual(usage.members().size(), 2, "vaisseau et tête");
				assertType(helper, usage, 0, ModBlocks.ROTOR, 1, 1, idleW, idleW);
				assertType(helper, usage, 1, ModBlocks.INTERIOR_LIGHT, 1, 1, LAMP_W, LAMP_W);
				helper.assertValueEqual(usage.members().get(0).dischargeW(), idleW + LAMP_W, "la batterie du vaisseau nourrit les deux");
				helper.assertValueEqual(usage.members().get(1).dischargeW(), 0L, "aucune batterie sur la tête");
				ConstructionTests.remove(helper, player);
				JointTests.discardHead(helper, base);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Droits et bornes --------------------------------------------------------------------------------------------------

	/**
	 * Protection active, une seule grille du monde : batterie et lampe de A, batterie, lampe et réacteur de B, énergie partagée. Le
	 * terminal de A ne dit rien des blocs de B, ni un par un, ni par type, ni dans les sommes (la production du réacteur), et
	 * inversement.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 100)
	public void othersBlocksAreInNoTotal(GameTestHelper helper) {
		ServerPlayer playerA = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), uniqueName("nrj-a"));
		ServerPlayer playerB = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(6, 1, 1), uniqueName("nrj-b"));
		BlockPos reactorPos = new BlockPos(1, 1, 1);
		Footprints.place(helper, ModBlocks.SMALL_REACTOR, reactorPos, ShapeOrientation.NORTH_UP);
		ReactorBlockEntity reactor = helper.getBlockEntity(reactorPos, ReactorBlockEntity.class);
		reactor.setItem(0, new ItemStack(ModItems.refined(OreType.URANIUM), 2));
		TestCleanups.always(helper, () -> helper.setBlock(reactorPos, Blocks.AIR));
		// Batteries à moitié vides, en ligne derrière le réacteur : son surplus les recharge toutes les deux à parts égales.
		BatteryBlockEntity batteryB = battery(helper, reactorPos.offset(0, 0, 2));
		BatteryBlockEntity batteryA = battery(helper, reactorPos.offset(0, 0, 3));
		batteryA.setStored(batteryA.capacity() / 4.0);
		batteryB.setStored(batteryB.capacity() / 2.0);
		InteriorLightBlockEntity lampB = lamp(helper, reactorPos.offset(1, 0, 2).east());
		helper.setBlock(reactorPos.offset(1, 0, 2), ModBlocks.LIGHT_ARMOR_BLOCK);
		InteriorLightBlockEntity lampA = lamp(helper, reactorPos.offset(1, 0, 3));
		for (SEBlockEntity block : List.of(reactor, batteryB, lampB)) {
			block.setPlacer(playerB.getUUID());
		}
		for (SEBlockEntity block : List.of(batteryA, lampA)) {
			block.setPlacer(playerA.getUUID());
		}
		Terminal terminalA = new Terminal(playerA, lampA::gridContext);
		Terminal terminalB = new Terminal(playerB, lampB::gridContext);
		helper.onEachTick(() -> {
			terminalA.tick();
			terminalB.tick();
		});
		helper.startSequence()
			.thenExecuteAfter(ConstructView.INTERVAL * 2 + 2, () -> {
				helper.assertTrue(lampA.gridContext().grid() == lampB.gridContext().grid(), "une seule grille");
				long output = watts(BlockDefinitions.SMALL_REACTOR.maxOutputMW());
				long charge = (output - 2 * LAMP_W) / 2;
				TerminalUsage a = terminalA.usage();
				TerminalUsage b = terminalB.usage();
				TerminalUsage.MemberPower ofA = a.members().getFirst();
				TerminalUsage.MemberPower ofB = b.members().getFirst();
				helper.assertTrue(ofA.producedW() == 0 && ofA.availableW() == 0, "A : rien du réacteur de B : " + ofA);
				helper.assertTrue(!a.partial() && !b.partial(), "relevés complets");
				for (TerminalUsage usage : List.of(a, b)) {
					assertType(helper, usage, 0, ModBlocks.INTERIOR_LIGHT, 1, 1, LAMP_W, LAMP_W);
					helper.assertValueEqual(usage.types().size(), 1, "un type chacun");
					helper.assertValueEqual(usage.blocks().size(), 1, "un bloc chacun");
					helper.assertValueEqual(usage.members().getFirst().chargeW(), charge, "recharge de sa seule batterie");
					helper.assertValueEqual(usage.members().getFirst().capacityWh(), watts(batteryA.capacity()), "capacité de sa seule batterie");
				}
				helper.assertTrue(block(a, lampA) != null && block(a, lampB) == null, "A : sa lampe, pas celle de B");
				helper.assertTrue(block(b, lampB) != null && block(b, lampA) == null, "B : sa lampe, pas celle de A");
				helper.assertTrue(ofB.storedWh() > ofA.storedWh(), "à chacun son stock : " + ofA + " " + ofB);
				helper.assertValueEqual(ofB.producedW(), output, "B : toute la sortie de son réacteur");
				helper.assertTrue(Math.abs(ofB.availableW() - output) <= 1, "disponible du réacteur : " + ofB);
				ConstructionTests.remove(helper, playerA);
				ConstructionTests.remove(helper, playerB);
			})
			.thenSucceed();
	}

	/**
	 * Liste réduite à deux entrées : les types comptent toujours tous les blocs, le détail suit la liste. Puis une seule question
	 * permise aux protections : les deux blocs de la liste et un de plus sont comptés, et le relevé se dit partiel. Réglages changés
	 * pendant l'appel seulement, remis aussitôt.
	 */
	@GameTest(maxTicks = 60)
	public void boundsKeepTotalsRightOrSayPartial(GameTestHelper helper) {
		battery(helper, BATTERY);
		InteriorLightBlockEntity first = lamp(helper, BATTERY.east());
		for (BlockPos pos : List.of(BATTERY.west(), BATTERY.above(), BATTERY.north(), BATTERY.south())) {
			lamp(helper, pos);
		}
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 2, 1), uniqueName("nrj"));
		Terminal cut = new Terminal(player, first::gridContext);
		Terminal checked = new Terminal(player, first::gridContext);
		helper.onEachTick(() -> {
			int entries = TerminalSettings.MAX_BLOCKS.get();
			int checks = LogicSettings.terminalPowerChecks;
			try {
				TerminalSettings.MAX_BLOCKS.set(2);
				cut.tick();
				LogicSettings.terminalPowerChecks = 1;
				checked.tick();
			} finally {
				TerminalSettings.MAX_BLOCKS.set(entries);
				LogicSettings.terminalPowerChecks = checks;
			}
		});
		helper.startSequence()
			.thenExecuteAfter(ConstructView.INTERVAL * 2 + 2, () -> {
				TerminalUsage usage = cut.usage();
				assertType(helper, usage, 0, ModBlocks.INTERIOR_LIGHT, 5, 5, 5 * LAMP_W, 5 * LAMP_W);
				helper.assertTrue(!usage.partial(), "tous vérifiés");
				helper.assertTrue(!usage.blocks().isEmpty() && usage.blocks().size() <= 2, "détail borné par la liste : " + usage.blocks());
				TerminalUsage partial = checked.usage();
				helper.assertTrue(partial.partial(), "relevé partiel annoncé");
				// Trois blocs vérifiés sur six, la batterie toujours parmi eux (dans la liste, ou première question).
				assertType(helper, partial, 0, ModBlocks.INTERIOR_LIGHT, 2, 2, 2 * LAMP_W, 2 * LAMP_W);
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	// --- Coût et cadence ---------------------------------------------------------------------------------------------------

	/**
	 * Sans terminal, ou l'écran d'un bloc logique ouvert (même liste de blocs, sans énergie) : aucun réseau n'est interrogé. Terminal
	 * ouvert puis fermé : le dernier relevé disparaît à la résolution suivante.
	 */
	@GameTest(maxTicks = 100)
	public void nothingIsReadWithoutATerminal(GameTestHelper helper) {
		BatteryBlockEntity battery = battery(helper, BATTERY);
		lamp(helper, BATTERY.east());
		helper.setBlock(BATTERY.above(), ModBlocks.TIMER_BLOCK);
		TimerBlockEntity timer = helper.getBlockEntity(BATTERY.above(), TimerBlockEntity.class);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 2, 1), uniqueName("nrj"));
		ConstructView plain = new ConstructView();
		boolean[] watched = {false};
		helper.onEachTick(() -> {
			GridContext context = battery.gridContext();
			if (!watched[0] && context != null) {
				plain.tick(player, 1, context, null, null);
				PowerNetwork network = context.grid().power();
				helper.assertTrue(!network.readingRequested() && network.reading(helper.getLevel().getGameTime()) == null, "réseau interrogé sans terminal");
			}
		});
		helper.startSequence()
			.thenExecuteAfter(5, () -> helper.assertTrue(player.openMenu(timer).isPresent(), "écran de la minuterie"))
			.thenExecuteAfter(ConstructView.INTERVAL * 2 + 2, () -> {
				helper.assertTrue(plain.lastEntries() > 0, "liste envoyée");
				helper.assertTrue(plain.usageSends() == 0 && plain.lastUsage() == null, "sans énergie");
				watched[0] = true;
				player.closeContainer();
				openOnBattery(helper, player);
			})
			.thenExecuteAfter(1, () -> {
				PowerNetwork network = battery.gridContext().grid().power();
				helper.assertValueEqual(menuOf(helper, player).view().usageSends(), 1, "énergie envoyée au terminal");
				helper.assertTrue(network.reading(helper.getLevel().getGameTime()) != null, "relevé présent");
				player.closeContainer();
				watched[0] = false;
			})
			// À partir d'ici, la surveillance de chaque tick vérifie que le réseau n'a plus ni demande ni relevé.
			.thenExecuteAfter(ConstructView.INTERVAL + 2, () -> ConstructionTests.remove(helper, player))
			.thenSucceed();
	}

	/**
	 * Vaisseau ajouté après le joueur, donc tiqué après lui : à l'ouverture, faite entre deux ticks, son réseau n'est pas encore résolu
	 * au premier tick du menu. L'énergie attend un tick de plus au lieu de partir à 0.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void shipTickedAfterThePlayerNeverStartsAtZero(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 2, 1), uniqueName("nrj"));
		ShipEntity ship = poweredShip(helper);
		GridTerminalMenu[] menu = new GridTerminalMenu[1];
		helper.onEachTick(() -> {
			TerminalUsage usage = menu[0] == null ? null : menu[0].view().lastUsage();
			if (usage != null) {
				helper.assertValueEqual(consumed(usage), LAMP_W, "énergie envoyée");
			}
		});
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				Vec3 at = ship.getTransform().toWorld(Vec3.atCenterOf(BlockPos.ZERO));
				player.snapTo(at.x, at.y + 1.0, at.z - 1.0, 0.0F, 0.0F);
				RateLimits.forget(player);
				helper.assertTrue(TerminalService.open(player, new ToolTarget.Ship(ship.getId(), 0.0, BlockPos.ZERO, Direction.UP, new Vec3(0.5, 1.0, 0.5))),
					"terminal ouvert à bord");
				menu[0] = menuOf(helper, player);
			})
			.thenExecuteAfter(3, () -> helper.assertValueEqual(menu[0].view().usageSends(), 1, "énergie en deux ticks au plus"))
			.thenExecuteAfter(ConstructView.INTERVAL * 2, () -> {
				ConstructionTests.remove(helper, player);
				ship.discard();
			})
			.thenSucceed();
	}

	/** Vaisseau de deux blocs : batterie pleine en (0, 0, 0), lampe au-dessus. */
	private static ShipEntity poweredShip(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, shipStorage(), new BlockPos(3, 3, 3));
		TopologyTests.hosted(helper, ship, BlockPos.ZERO, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		return ship;
	}

	private static ShipBlockStorage shipStorage() {
		return DockingTests.blocks(BlockPos.ZERO, ModBlocks.BATTERY.defaultBlockState(), new BlockPos(0, 1, 0), ModBlocks.INTERIOR_LIGHT.defaultBlockState());
	}

	/**
	 * Lampe ajoutée à bord entre la demande et la lecture : le réseau du vaisseau est neuf, sans relevé. Le passage attend un tick au
	 * lieu d'envoyer 0, puis envoie les deux lampes.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void rebuiltShipIsNotReadAsZero(GameTestHelper helper) {
		ShipEntity ship = poweredShip(helper);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 2, 1), uniqueName("nrj"));
		Terminal terminal = new Terminal(player, () -> {
			// Avant son premier tick, un vaisseau n'a pas encore de grille : aucun joueur ne peut y ouvrir un terminal.
			GridContext context = ship.gridContext();
			return context == null || context.grid().power().isEmpty() ? null : context;
		});
		int[] added = {-1};
		int[] ticks = {0};
		helper.onEachTick(() -> {
			terminal.tick();
			ticks[0]++;
			if (terminal.view.usageSends() == 0) {
				return;
			}
			long now = consumed(terminal.usage());
			helper.assertTrue(now == LAMP_W || added[0] >= 0 && now == 2 * LAMP_W, "jamais 0 ni une valeur partielle : " + now);
			if (added[0] < 0 && ship.gridContext().grid().power().readingRequested()) {
				// Demande posée pour le prochain passage : la grille du vaisseau est refaite avant lui.
				ship.setBlockState(new BlockPos(0, -1, 0), ModBlocks.INTERIOR_LIGHT.defaultBlockState());
				added[0] = ticks[0];
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(added[0] >= 0 && ticks[0] == added[0] + 1, "passage qui suit la reconstruction"))
			.thenExecute(() -> helper.assertValueEqual(terminal.view.usageSends(), 1, "énergie reportée d'un tick"))
			.thenExecuteAfter(1, () -> {
				helper.assertValueEqual(terminal.view.usageSends(), 2, "envoyée au tick suivant");
				assertType(helper, terminal.usage(), 0, ModBlocks.INTERIOR_LIGHT, 2, 2, 2 * LAMP_W, 2 * LAMP_W);
				ConstructionTests.remove(helper, player);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Réseau interrogé mais jamais résolu (vaisseau hors du niveau, qui ne tique plus après sa première résolution) : 0 W du moment,
	 * maximum et stock lus quand même, et les passages suivants gardent leur cadence d'un sur dix.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void silentNetworkIsZeroAndDelaysNothing(GameTestHelper helper) {
		ShipEntity ship = ShipEntity.create(helper.getLevel(), shipStorage(), helper.absolutePos(new BlockPos(3, 3, 3)));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, BlockPos.ZERO, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		ship.blockEntityHost().tick();
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 2, 1), uniqueName("nrj"));
		Terminal terminal = new Terminal(player, ship::gridContext);
		int[] ticks = {0};
		int[] sentAt = {0};
		helper.onEachTick(() -> {
			terminal.tick();
			ticks[0]++;
			int sends = terminal.view.usageSends();
			if (sends == 1 && sentAt[0] == 0) {
				sentAt[0] = ticks[0];
				assertType(helper, terminal.usage(), 0, ModBlocks.INTERIOR_LIGHT, 1, 0, 0, LAMP_W);
				helper.assertValueEqual(terminal.usage().members().getFirst().storedWh(), watts(battery.capacity()), "stock lu sans relevé");
				// Changement visible au prochain passage.
				battery.setStored(battery.capacity() / 2.0);
			}
			helper.assertValueEqual(sends, ticks[0] < sentAt[0] || sentAt[0] == 0 ? 0 : ticks[0] <= ConstructView.INTERVAL ? 1 : 2, "envois au tick " + ticks[0]);
		});
		helper.startSequence()
			.thenExecuteAfter(ConstructView.INTERVAL + 5, () -> {
				helper.assertValueEqual(sentAt[0], 3, "à l'ouverture seulement : deux reports, puis lu tel quel");
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	// --- Maximum annoncé ---------------------------------------------------------------------------------------------------

	/**
	 * Tous les blocs du mod qui consomment, mis à leur régime le plus fort par ce qui les commande d'habitude (physique, réglages) :
	 * jamais plus que le maximum annoncé, et exactement lui pour ceux dont la demande ne dépend que des réglages. Les autres (machines,
	 * générateur de gaz, bouche, salle médicale), au repos ici, ont leur maximum comparé à leur définition.
	 */
	@GameTest
	public void everyConsumerStaysUnderItsMaximum(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		long now = level.getGameTime();
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Énergie", UUID.randomUUID(), "Testeur", 0L, shipStorage(), state -> false);
		Set<String> atMaximum = new TreeSet<>();
		Set<String> bounded = new TreeSet<>();
		List<String> wrong = new ArrayList<>();
		for (Block block : BuiltInRegistries.BLOCK) {
			if (!(block instanceof SEEntityBlock entityBlock)) {
				continue;
			}
			BlockPos pos = helper.absolutePos(new BlockPos(1, 1, 1));
			if (!(entityBlock.newBlockEntity(pos, block.defaultBlockState()) instanceof SEBlockEntity blockEntity)
				|| !(blockEntity instanceof PowerConsumer consumer)) {
				continue;
			}
			// Bloc entity hors du monde, sur le vrai niveau : la demande ne lit que l'horloge et ses propres réglages.
			blockEntity.setLevel(level);
			String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
			boolean exact = fullLoad(blockEntity, plan, now);
			double demand = consumer.demand();
			double max = consumer.maxDemand();
			if (demand > max + 1.0e-12 || exact && Math.abs(demand - max) > 1.0e-12) {
				wrong.add(name + " : demande " + demand + " MW, maximum " + max + " MW");
			}
			if (!exact && Math.abs(max - definedPower(blockEntity)) > 1.0e-12) {
				wrong.add(name + " : maximum " + max + " MW, définition " + definedPower(blockEntity) + " MW");
			}
			(exact ? atMaximum : bounded).add(name);
			blockEntity.setEnabled(false);
			if (consumer.demand() != 0.0 || consumer.maxDemand() != max) {
				wrong.add(name + " à l'arrêt : demande " + consumer.demand() + " MW, maximum " + consumer.maxDemand() + " au lieu de " + max);
			}
		}
		helper.assertTrue(wrong.isEmpty(), "maximums faux : " + wrong);
		helper.assertTrue(atMaximum.size() >= 25 && !bounded.isEmpty(), "consommateurs vus : " + atMaximum + " puis " + bounded);

		// Cas qui dépendent d'un réglage.
		JointBaseBlockEntity rotor = new JointBaseBlockEntity(BlockPos.ZERO, ModBlocks.ROTOR.defaultBlockState());
		double maxRate = rotor.definition().maxRate();
		rotor.setTarget(1.0);
		rotor.setVelocity(0.0);
		helper.assertValueEqual(rotor.maxDemand(), rotor.definition().powerMW(0.0), "rotor à vitesse nulle");
		rotor.setVelocity(-maxRate);
		helper.assertValueEqual(rotor.maxDemand(), rotor.definition().powerMW(maxRate), "rotor à fond, dans l'autre sens");
		rotor.setLocked(true);
		helper.assertValueEqual(rotor.maxDemand(), rotor.definition().powerMW(0.0), "rotor verrouillé");
		ThrusterBlockEntity hydrogen = new ThrusterBlockEntity(BlockPos.ZERO, ModBlocks.HYDROGEN_THRUSTER.defaultBlockState());
		helper.assertValueEqual(hydrogen.maxDemand(), 0.0, "propulseur à hydrogène : pas d'électricité");
		helper.assertValueEqual(new ConveyorSorterBlockEntity(BlockPos.ZERO, ModBlocks.CONVEYOR_SORTER.defaultBlockState()).maxDemand(), 0.0, "trieur sans filtre");
		helper.succeed();
	}

	/** Puissance d'un bloc dont la demande dépend d'un travail en cours, à plein travail. */
	private static double definedPower(SEBlockEntity blockEntity) {
		return switch (blockEntity) {
			// Le kit de survie fabrique et soigne en même temps.
			case MachineBlockEntity machine -> machine.getBlockState().is(ModBlocks.SURVIVAL_KIT)
				? BlockDefinitions.SURVIVAL_KIT.powerMW() + BlockDefinitions.SURVIVAL_KIT_STATION.powerMW() : machine.kind().definition().powerMW();
			case GasGeneratorBlockEntity _ -> BlockDefinitions.OXYGEN_HYDROGEN_GENERATOR.powerMW();
			case AirVentBlockEntity _ -> PressureSettings.ventPowerMW;
			case MedicalRoomBlockEntity _ -> BlockDefinitions.MEDICAL_ROOM.powerMW();
			default -> Double.NaN;
		};
	}

	/** Met le bloc à son régime le plus fort ; vrai si sa demande doit alors valoir exactement son maximum. */
	private static boolean fullLoad(SEBlockEntity blockEntity, BlueprintData plan, long now) {
		switch (blockEntity) {
			case ThrusterBlockEntity thruster -> {
				thruster.setPowerLimitPct(40);
				thruster.setCommand(thruster.powerLimit(), now);
			}
			case GyroscopeBlockEntity gyroscope -> gyroscope.setUsage(1.0, now);
			case WheelSuspensionBlockEntity wheel -> {
				wheel.update(params -> params.withPowerPct(60, wheel.size()));
				// Borne de la physique (WheelSpecs) : la puissance réglée.
				wheel.setPowerDemand(wheel.definition().maxPowerMW() * wheel.params().powerFraction(), now);
			}
			case JointBaseBlockEntity joint -> {
				joint.setVelocity(joint.definition().maxRate() / 2.0);
				joint.setMotion(0.0, joint.velocity());
			}
			case ShipToolBlockEntity tool -> tool.setContinuous(true);
			case ConveyorSorterBlockEntity sorter -> sorter.setFilterSlot(0, new ItemStack(Items.DIAMOND));
			case ProjectorBlockEntity projector -> projector.setPlan(plan);
			case TransmitterBlockEntity _, CameraBlockEntity _, RemoteControlBlockEntity _, GravityGeneratorBlockEntity _, TurretBlockEntity _,
				InteriorLightBlockEntity _, LogicBlockEntity _ -> {
				// Puissance fixe en marche.
			}
			default -> {
				// Machines, générateur de gaz, bouche, salle médicale : la demande dépend d'un travail en cours.
				return false;
			}
		}
		return true;
	}

	/** Raffinerie au travail, dans une vraie grille : sa demande atteint son maximum sans jamais le dépasser, et le terminal le dit. */
	@GameTest(maxTicks = 100)
	public void workingRefineryReachesItsMaximum(GameTestHelper helper) {
		BlockPos main = Footprints.mainAt(ModBlocks.REFINERY, new BlockPos(2, 1, 2), ShapeOrientation.NORTH_UP);
		Footprints.place(helper, ModBlocks.REFINERY, main, ShapeOrientation.NORTH_UP);
		MachineBlockEntity refinery = helper.getBlockEntity(main, MachineBlockEntity.class);
		BlockPos beside = Footprints.cells(ModBlocks.REFINERY, main, ShapeOrientation.NORTH_UP).stream()
			.min(Comparator.<BlockPos>comparingInt(cell -> cell.getX()).thenComparingInt(cell -> cell.getY())).orElseThrow().west();
		battery(helper, beside);
		refinery.setItem(MachineLayout.REFINERY.refineInput(), new ItemStack(Items.RAW_IRON, 9));
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), uniqueName("nrj"));
		Terminal terminal = new Terminal(player, refinery::gridContext);
		long maxW = watts(BlockDefinitions.REFINERY.powerMW());
		helper.onEachTick(() -> {
			terminal.tick();
			helper.assertTrue(refinery.demand() <= refinery.maxDemand(), "demande au-delà du maximum : " + refinery.demand());
		});
		helper.startSequence()
			.thenWaitUntil(() -> assertType(helper, terminal.usage(), 0, ModBlocks.REFINERY, 1, 1, maxW, maxW))
			.thenExecute(() -> ConstructionTests.remove(helper, player))
			.thenSucceed();
	}

	/** Recharge des combinaisons à bord : au plus un occupant par poste fermé, le siège ouvert ne compte pas. */
	@GameTest(environment = NO_GRAVITY)
	public void suitChargingIsBoundedByClosedSeats(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		Cockpits.put(storage, new BlockPos(0, 0, 0), Direction.NORTH);
		Cockpits.put(storage, new BlockPos(1, 0, 0), Direction.NORTH);
		storage.setBlockState(new BlockPos(2, 0, 0), ModBlocks.PILOT_SEAT.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 3, 3));
		ShipSuitSupport support = ship.suitSupport();
		double each = BlockDefinitions.COCKPIT_SUIT_SUPPORT.powerMW();
		helper.assertValueEqual(support.maxDemand(), 2 * each, "deux postes fermés, un siège ouvert");
		long now = helper.getLevel().getGameTime();
		support.request(now);
		helper.assertValueEqual(support.demand(), each, "un occupant");
		support.request(now);
		helper.assertTrue(support.demand() <= support.maxDemand(), "deux occupants");
		// Au bilan du vaisseau, et non parmi ses blocs.
		TargetRights rights = new TargetRights(new Agent.PlayerAgent(ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 1),
			uniqueName("nrj"))), helper.getLevel());
		ship.blockEntityHost().tick();
		TerminalUsage usage = UsageReader.read(ConstructResolver.resolve(ship.gridContext()), rights, id -> true, 0, now);
		helper.assertValueEqual(usage.members().getFirst().suitsMaxW(), 2 * watts(each), "au plus, au bilan");
		helper.assertTrue(usage.types().isEmpty() && !usage.partial(), "à bord, aucune question aux protections : " + usage);
		ship.discard();
		helper.succeed();
	}
}
