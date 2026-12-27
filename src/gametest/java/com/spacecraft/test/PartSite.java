package com.spacecraft.test;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintPart;
import com.spacecraft.blueprint.BlueprintTransform;
import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.blueprint.ProjectorIndex;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitService;
import com.spacecraft.test.TestPlayers.Probe;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Chantier d'une machine à parties mobiles (P9_DESIGN §9.12), au sol ou à bord : la grille principale du plan est construite, son projecteur
 * projette le plan, et tout ce que portent les articulations reste à faire. Avec un soudeur à la main ({@link #weld}) et une soudeuse de
 * vaisseau volante ({@link Drone}).
 */
final class PartSite {
	static final BlockPos PROJECTOR = new BlockPos(0, 1, 1);
	static final BlockPos BATTERY = new BlockPos(0, 1, 0);
	static final BlockPos BASE = new BlockPos(3, 1, 1);
	/** Cases de chaque bras, dans sa grille : la tête, ce qui est devant elle, et deux cases à l'ouest. */
	static final BlockPos HEAD = new BlockPos(1, 0, 0);
	static final BlockPos FRONT = new BlockPos(1, 1, 0);
	static final BlockPos SIDE = BlockPos.ZERO;
	static final BlockPos TIP = new BlockPos(0, 1, 0);
	static final int ORANGE = Paint.of(0xD9480F, PaintFinish.STANDARD);

	final GameTestHelper helper;
	final BlueprintData plan;
	/** Vaisseau du projecteur ; null : au sol. */
	final @Nullable ShipEntity ship;
	final ProjectorBlockEntity projector;
	/** Au sol : cases occupées, à vider à la fin. */
	private final List<BlockPos> placed;
	/** Vaisseaux de têtes vus dans les projections, à retirer à la fin. */
	private final Set<ShipEntity> heads = new HashSet<>();

	private PartSite(GameTestHelper helper, BlueprintData plan, @Nullable ShipEntity ship, ProjectorBlockEntity projector, List<BlockPos> placed) {
		this.helper = helper;
		this.plan = plan;
		this.ship = ship;
		this.projector = projector;
		this.placed = placed;
		TestCleanups.always(helper, this::close);
	}

	// --- Plans ------------------------------------------------------------------------------------------------------

	static BlockState facing(Block block, Direction facing, int roll) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing).setValue(SEBlock.ROLL, roll);
	}

	static BlockState base(JointKind kind, int roll) {
		return facing(switch (kind) {
			case ROTOR -> ModBlocks.ROTOR;
			case HINGE -> ModBlocks.HINGE;
			case PISTON -> ModBlocks.PISTON;
		}, Direction.UP, roll);
	}

	static BlockState head(JointKind kind, BlockState base) {
		return FacingRollBlock.withOrientation(ModBlocks.jointHead(kind).defaultBlockState(), FacingRollBlock.orientation(base));
	}

	static BlueprintData capture(ShipBlockStorage storage) {
		return BlueprintData.capture(UUID.randomUUID(), "Machine", UUID.randomUUID(), "Testeur", 1L, storage, state -> state.is(ModBlocks.PROJECTOR));
	}

	/** Pont de 5 × 3 armures, batterie, projecteur vers le nord et la base {@code base} vers le haut en {@link #BASE}. */
	static ShipBlockStorage deck(BlockState base) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 2), TopologyTests.armor());
		storage.setBlockState(PROJECTOR, facing(ModBlocks.PROJECTOR, Direction.NORTH, 0));
		storage.setBlockState(BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(BASE, base);
		return storage;
	}

	/**
	 * Plan d'une chaîne : la première base, au roulis {@code roll}, est sur le pont ; chaque tête porte la base suivante ({@link #FRONT}) et une
	 * armure ({@link #SIDE}) ; la dernière, une armure peinte ({@link #FRONT}) et un projecteur ({@link #TIP}) reconnaissable dans ses axes.
	 */
	static BlueprintData chain(int roll, JointKind... kinds) {
		BlockState base = base(kinds[0], roll);
		BlueprintData main = capture(deck(base));
		List<BlueprintPart> parts = new ArrayList<>();
		for (int i = 0; i < kinds.length; i++) {
			ShipBlockStorage arm = new ShipBlockStorage();
			arm.setBlockState(HEAD, head(kinds[i], base));
			if (i + 1 < kinds.length) {
				base = base(kinds[i + 1], 0);
				arm.setBlockState(FRONT, base);
				arm.setBlockState(SIDE, TopologyTests.armor());
			} else {
				arm.setBlockState(FRONT, TopologyTests.armor());
				arm.setPaint(FRONT, ORANGE);
				arm.setBlockState(TIP, facing(ModBlocks.PROJECTOR, Direction.EAST, 1));
			}
			parts.add(new BlueprintPart(i, i == 0 ? BASE : FRONT, HEAD, 0.0, capture(arm).grid(0)));
		}
		return main.withParts(parts);
	}

	/** Case du plan au repos où est la case {@code cell} de la partie {@code index} d'une {@link #chain}. */
	static BlockPos atRest(int index, BlockPos cell) {
		return BASE.above(2 * index - 1).offset(cell).subtract(HEAD);
	}

	/** Composants de tout ce que portent les articulations, têtes comprises. */
	static Map<Item, Integer> cost(BlueprintData plan) {
		Map<Item, Integer> units = new HashMap<>();
		for (BlueprintPart part : plan.parts()) {
			part.grid().forEachBlock((x, y, z, state) -> add(units, state.getBlock()));
		}
		return units;
	}

	static Map<Item, Integer> cost(Block... blocks) {
		Map<Item, Integer> units = new HashMap<>();
		for (Block block : blocks) {
			add(units, block);
		}
		return units;
	}

	private static void add(Map<Item, Integer> units, Block block) {
		ConstructionTests.listOf(block).forEach((item, count) -> units.merge(item, count, Integer::sum));
	}

	static int total(Map<Item, Integer> units) {
		return units.values().stream().mapToInt(Integer::intValue).sum();
	}

	// --- Chantier ---------------------------------------------------------------------------------------------------

	private static ProjectedPlan placed(BlueprintData plan, BlockPos projector, int rotation) {
		return new ProjectedPlan(plan, BlueprintTransform.of(projector, Direction.NORTH, plan.anchor(), plan.anchorFacing(), BlockPos.ZERO,
			AxisRotation.byIndex(rotation)));
	}

	static PartSite aboard(GameTestHelper helper, BlueprintData plan, int rotation, BlockPos origin) {
		return aboard(helper, plan, rotation, origin, storage -> {
		});
	}

	/** Vaisseau de la grille principale du plan, tournée de la rotation {@code rotation} du joueur autour de son projecteur ; {@code extra} : le reste. */
	static PartSite aboard(GameTestHelper helper, BlueprintData plan, int rotation, BlockPos origin, Consumer<ShipBlockStorage> extra) {
		ProjectedPlan main = placed(plan, PROJECTOR, rotation);
		ShipBlockStorage storage = new ShipBlockStorage();
		main.forEachCell((cell, content) -> storage.setBlockState(cell, content.projected()));
		storage.setBlockState(PROJECTOR, facing(ModBlocks.PROJECTOR, Direction.NORTH, 0));
		extra.accept(storage);
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, main.transform().toGrid(BATTERY), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		return new PartSite(helper, plan, ship, TopologyTests.hosted(helper, ship, PROJECTOR, ProjectorBlockEntity.class), List.of()).load(rotation);
	}

	/** Le même vaisseau réduit à sa batterie et à son projecteur : toute la machine est à faire. */
	static PartSite bare(GameTestHelper helper, BlueprintData plan, int rotation, BlockPos origin) {
		ProjectedPlan main = placed(plan, PROJECTOR, rotation);
		return aboard(helper, plan, rotation, origin, storage -> main.forEachCell((cell, content) -> {
			if (!cell.equals(PROJECTOR) && !cell.equals(main.transform().toGrid(BATTERY))) {
				storage.setBlockState(cell, Blocks.AIR.defaultBlockState());
			}
		}));
	}

	/** La même chose au sol, projecteur en {@code projector} (relatif au test). */
	static PartSite ground(GameTestHelper helper, BlueprintData plan, int rotation, BlockPos projector) {
		BlockPos center = helper.absolutePos(projector);
		ProjectedPlan main = placed(plan, center, rotation);
		List<BlockPos> placed = new ArrayList<>();
		main.forEachCell((cell, content) -> {
			placed.add(cell.immutable());
			helper.getLevel().setBlockAndUpdate(cell, cell.equals(center) ? facing(ModBlocks.PROJECTOR, Direction.NORTH, 0) : content.projected());
		});
		BatteryBlockEntity battery = (BatteryBlockEntity) helper.getLevel().getBlockEntity(main.transform().toGrid(BATTERY));
		battery.setStored(battery.capacity());
		return new PartSite(helper, plan, null, (ProjectorBlockEntity) helper.getLevel().getBlockEntity(center), placed).load(rotation);
	}

	private PartSite load(int rotation) {
		projector.setPlan(plan);
		projector.setRotationIndex(rotation);
		for (int index = 1; index <= plan.parts().size(); index++) {
			BlueprintPart part = plan.parts().get(index - 1);
			if (part.parent() == 0 && !gridState(projector.projection().transform().toGrid(part.base())).isAir()) {
				base(index).setAutoHead(false);
			}
		}
		return this;
	}

	/** Bloc de la grille du projecteur. */
	private BlockState gridState(BlockPos cell) {
		return ship == null ? helper.getLevel().getBlockState(cell) : ship.getBlockState(cell);
	}

	/** Un tick du projecteur alimenté, tout de suite. */
	PartSite tick() {
		projector.onPowerSupplied(1.0);
		projector.serverTick(projector.gridContext());
		return this;
	}

	/** Projection de la grille {@code index} du plan, ou null. */
	ProjectorIndex.@Nullable Entry find(int index) {
		for (ProjectorIndex.Entry entry : ProjectorIndex.entries(helper.getLevel())) {
			if (entry.projector() == projector && entry.projection().index() == index) {
				if (index > 0) {
					heads.add(entry.ship());
				}
				return entry;
			}
		}
		return null;
	}

	ProjectorIndex.Entry part(int index) {
		ProjectorIndex.Entry entry = find(index);
		if (entry == null) {
			throw helper.assertionException("partie " + index + " non projetée : " + projector.refreshReport());
		}
		return entry;
	}

	/** Case de la partie {@code index} dans la grille de sa tête. */
	BlockPos cell(int index, BlockPos cell) {
		return part(index).projection().transform().toGrid(cell);
	}

	BlockState state(int index, BlockPos cell) {
		return part(index).ship().getBlockState(cell(index, cell));
	}

	/** Base qui porte la partie {@code index}. */
	JointBaseBlockEntity base(int index) {
		BlueprintPart part = plan.parts().get(index - 1);
		ShipEntity holder = part.parent() == 0 ? ship : part(part.parent()).ship();
		BlockPos cell = part.parent() == 0 ? projector.projection().transform().toGrid(part.base()) : cell(part.parent(), part.base());
		if (holder != null) {
			return TopologyTests.hosted(helper, holder, cell, JointBaseBlockEntity.class);
		}
		if (helper.getLevel().getBlockEntity(cell) instanceof JointBaseBlockEntity base) {
			return base;
		}
		throw helper.assertionException("base absente au sol en " + cell.toShortString());
	}

	/** Tête offerte de la partie {@code index}, puis un tick du projecteur : la partie est projetée. */
	ShipEntity addHead(int index) {
		JointBaseBlockEntity base = base(index);
		helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SPAWNED, "préparation : tête de " + base.kind());
		tick();
		return part(index).ship();
	}

	/** Position monde d'un point de la grille du projecteur. */
	Vec3 world(Vec3 gridPoint) {
		return ship == null ? gridPoint : ship.getTransform().toWorld(gridPoint);
	}

	/** Bilan de la partie {@code index} seule. */
	ProjectionCompare.Report compare(int index) {
		ProjectorIndex.Entry entry = part(index);
		return ProjectionService.compare(entry.ship().gridContext(), entry.projection());
	}

	/** Retire les vaisseaux des parties, celui du projecteur ou les blocs posés au sol. */
	void close() {
		for (int index = 1; index <= plan.parts().size(); index++) {
			find(index);
		}
		heads.forEach(ShipEntity::discard);
		if (ship != null) {
			ship.discard();
		}
		for (BlockPos cell : placed) {
			helper.getLevel().setBlockAndUpdate(cell, Blocks.AIR.defaultBlockState());
		}
	}

	// --- Travail ----------------------------------------------------------------------------------------------------

	/** Case à poser ou à souder. */
	record Work(ProjectorIndex.Entry entry, BlockPos cell) {
		/** Vaisseau de la grille ; null : au sol. */
		@Nullable ShipEntity ship() {
			return entry.ship();
		}

		Vec3 center() {
			Vec3 center = Vec3.atCenterOf(cell);
			return ship() == null ? center : ship().getTransform().toWorld(center);
		}

		/** Avant de la base au repos, vu du monde : l'outil vient de là, où rien n'est encore bâti. */
		Vec3 front() {
			Vec3 front = entry.projection().transform().toGrid(Direction.UP).getUnitVec3();
			return ship() == null ? front : ship().getTransform().toWorldDir(front);
		}
	}

	/** Case où naît la tête de la partie {@code index}, dans la grille de sa base. */
	Work head(int index) {
		BlueprintPart part = plan.parts().get(index - 1);
		ProjectorIndex.Entry holder = part.parent() == 0 ? find(0) : part(part.parent());
		return new Work(holder, holder.projection().atRest(index).transform().toGrid(part.head()));
	}

	/** Première case à souder ou posable, dans l'ordre des parties ; null : plus rien pour l'instant. */
	@Nullable Work next() {
		for (int index = 1; index <= plan.parts().size(); index++) {
			if (next(index) instanceof Work work) {
				return work;
			}
		}
		return null;
	}

	/** La même chose dans toute la machine : grille principale, bras, puis têtes que leur base peut créer. */
	@Nullable Work nextOfAll() {
		if (next(0) instanceof Work work) {
			return work;
		}
		if (next() instanceof Work work) {
			return work;
		}
		for (ProjectorIndex.Head head : ProjectorIndex.heads(helper.getLevel())) {
			if (head.holder().projector() == projector && ProjectionService.headSlot(head) instanceof ProjectionService.HeadSlot slot
				&& slot.base().isFunctional()) {
				return new Work(head.holder(), head.cell());
			}
		}
		return null;
	}

	private @Nullable Work next(int index) {
		ProjectorIndex.Entry entry = find(index);
		if (entry == null) {
			return null;
		}
		GridContext context = entry.ship() == null ? projector.gridContext() : entry.ship().gridContext();
		Work[] first = new Work[1];
		ProjectionCompare.compare(entry.projection(), ProjectionService.reader(context), ProjectionService.rules(context), (cell, content, status) -> {
			// Bloc à plusieurs cases : par sa case principale (devant l'autre, le joueur d'essai se tiendrait dans le bloc).
			if (first[0] == null && (status == ProjectionCompare.Status.WELD || status == ProjectionCompare.Status.MISSING)
				&& !MultiCellBlock.isSecondary(content.projected())) {
				first[0] = new Work(entry, cell.immutable());
			}
		});
		return first[0];
	}

	Work work(int index, BlockPos cell) {
		return new Work(part(index), cell(index, cell));
	}

	/** Joueur de test, soudeuse en main, retiré à la fin. */
	static Probe welder(GameTestHelper helper, String name) {
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.uniqueName(name), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		return equip(player);
	}

	static Probe equip(Probe player) {
		player.setInvulnerable(true);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
		return player;
	}

	static void give(Probe player, Map<Item, Integer> units) {
		units.forEach((item, count) -> ConstructionTests.give(player, item, count));
	}

	/** Unités de {@code units} encore dans l'inventaire, toutes espèces confondues. */
	static int left(Probe player, Map<Item, Integer> units) {
		return units.keySet().stream().mapToInt(item -> ConstructionTests.count(player, item)).sum();
	}

	/** Un tick de soudeuse à main sur cette case, l'œil du joueur à trois blocs devant elle (son corps n'y est pas), combinaison pleine. */
	static void weld(Probe player, Work work) {
		Vec3 center = work.center();
		Vec3 feet = center.add(work.front().scale(3.0)).subtract(0.0, player.getEyeHeight(), 0.0);
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		SuitService.runtime(player).setEnergy(1.0);
		ShipEntity ship = work.ship();
		Vec3 hit = Vec3.atCenterOf(work.cell()).add(0.0, 0.5, 0.0);
		ToolTargets.set(player, ship == null ? new ToolTarget.World(work.cell(), Direction.UP, hit)
			: new ToolTarget.Ship(ship.getId(), ship.level().getGameTime(), work.cell(), Direction.UP, hit));
		ItemStack stack = player.getMainHandItem();
		stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION);
	}

	/** Soudeuse de vaisseau sur son propre petit vaisseau, placée où l'on veut souder : batterie, cargo, soudeuse vers l'est. */
	record Drone(ShipEntity ship, CargoContainerBlockEntity cargo, ShipToolBlockEntity tool) {
		private static final BlockPos TOOL = new BlockPos(2, 0, 0);
		/** De la soudeuse à la case visée : dans sa sphère, sans la toucher. */
		private static final double DISTANCE = 2.4;
		/** La même, pour que la case visée soit au centre de la sphère : ses voisines y sont toutes. */
		static final double CENTERED = 1.5;

		static Drone create(GameTestHelper helper, UUID owner, BlockPos origin) {
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, ModBlocks.BATTERY.defaultBlockState());
			storage.setBlockState(BlockPos.ZERO.east(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
			storage.setBlockState(TOOL, facing(ModBlocks.SHIP_WELDER, Direction.EAST, 0));
			ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
			TestCleanups.always(helper, ship::discard);
			ship.setOwner(owner, "outilleur");
			BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, BlockPos.ZERO, BatteryBlockEntity.class);
			battery.setStored(battery.capacity());
			ShipToolBlockEntity tool = TopologyTests.hosted(helper, ship, TOOL, ShipToolBlockEntity.class);
			tool.setContinuous(true);
			return new Drone(ship, TopologyTests.hosted(helper, ship, BlockPos.ZERO.east(), CargoContainerBlockEntity.class), tool);
		}

		/** Sans courant de son vaisseau : la soudeuse ne travaille plus que dans {@link #once}. */
		Drone unplugged() {
			((BatteryBlockEntity) ship.blockEntityHost().get(BlockPos.ZERO)).setStored(0.0);
			return this;
		}

		/** Un seul tick de travail d'une soudeuse {@link #unplugged}, là où elle est ({@link #aim}). */
		void once() {
			tool.onPowerSupplied(1.0);
			tool.serverTick(ship.gridContext());
			tool.onPowerSupplied(0.0);
			ship.setVelocity(new Vector3d());
		}

		void fill(Map<Item, Integer> units) {
			PartSite.fill(cargo, units);
		}

		void empty() {
			cargo.clearContent();
			tool.clearContent();
		}

		int left() {
			return TopologyTests.count(cargo, null) + TopologyTests.count(tool, null);
		}

		/** Vient se placer devant la case. */
		void aim(Work work) {
			aim(work, DISTANCE);
		}

		void aim(Work work, double distance) {
			Vec3 front = work.front();
			Quaterniond rotation = new Quaterniond().rotationTo(new Vector3d(1.0, 0.0, 0.0), new Vector3d(-front.x, -front.y, -front.z));
			Vec3 at = work.center().add(front.scale(distance));
			ship.setPose(rotation.transform(new Vector3d(ship.getCenterOfMass()).sub(TOOL.getX() + 0.5, TOOL.getY() + 0.5, TOOL.getZ() + 0.5))
				.add(at.x, at.y, at.z), rotation);
		}

		/** Un tick de la soudeuse alimentée, tout de suite. */
		void weld(Work work) {
			weld(work, DISTANCE);
		}

		void weld(Work work, double distance) {
			aim(work, distance);
			tool.onPowerSupplied(1.0);
			tool.serverTick(ship.gridContext());
		}
	}

	static void fill(CargoContainerBlockEntity cargo, Map<Item, Integer> units) {
		int slot = 0;
		for (Map.Entry<Item, Integer> entry : units.entrySet()) {
			for (int count = entry.getValue(); count > 0; ) {
				int stack = Math.min(count, entry.getKey().getDefaultMaxStackSize());
				cargo.setItem(slot++, new ItemStack(entry.getKey(), stack));
				count -= stack;
			}
		}
	}
}
