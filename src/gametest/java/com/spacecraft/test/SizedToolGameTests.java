package com.spacecraft.test;

import com.spacecraft.combat.MissileEntity;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.combat.WeaponExplosions;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Foreuse, soudeuse, meuleuse et lance-missiles à leur vraie taille (BLOCS_GRANDE_TAILLE_DESIGN, lot 4), face à face avec les anciens : deux
 * chantiers identiques, la case avant du nouveau à la place de l'ancien, comparés case par case à chaque tick (zone, force, cadence) et à
 * la batterie (consommation). Butin au cargo de la case du fond seulement ; le missile ne touche ni son lanceur ni son vaisseau.
 */
public class SizedToolGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;
	private static final String WEAPONS = "spacecraft-test:weapons";
	/** Un chantier de chaque côté : l'ancien en z = 4, le nouveau en z = 11. */
	private static final int OLD_Z = 4;
	private static final int NEW_Z = 11;

	private record Bench(ShipToolBlockEntity tool, CargoContainerBlockEntity cargo, BatteryBlockEntity battery) {
	}

	private static ShapeOrientation facing(Direction front) {
		return AutoOrientation.of(front, front.getAxis().isVertical() ? Direction.NORTH : Direction.UP);
	}

	/** Outil dont la case avant est en {@code front}, tourné vers {@code face}, son cargo au dos, une batterie pleine sur le cargo. */
	private static Bench bench(GameTestHelper helper, Block block, BlockPos front, Direction face) {
		BlockPos rear = front;
		if (block instanceof FootprintBlock) {
			ShapeOrientation orientation = facing(face);
			Footprints.place(helper, block, front, orientation);
			rear = front.relative(face, 1 - Footprints.footprint(block).parts());
		} else {
			helper.setBlock(front, block.defaultBlockState().setValue(SEBlock.FACING, face));
		}
		BlockPos cargo = rear.relative(face.getOpposite());
		helper.setBlock(cargo, ModBlocks.SMALL_CARGO_CONTAINER);
		BatteryBlockEntity battery = ShipToolGameTests.placeBattery(helper, cargo.relative(face.getAxis().isVertical() ? Direction.WEST : Direction.UP));
		ShipToolBlockEntity tool = helper.getBlockEntity(front, ShipToolBlockEntity.class);
		tool.setPlacer(ShipToolGameTests.TOOL_OWNER);
		tool.setContinuous(true);
		return new Bench(tool, helper.getBlockEntity(cargo, CargoContainerBlockEntity.class), battery);
	}

	/** Contenu d'un cargo, dans l'ordre. */
	private static String contents(CargoContainerBlockEntity cargo) {
		StringBuilder text = new StringBuilder();
		for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
			text.append(cargo.getItem(slot)).append(' ');
		}
		return text.toString();
	}

	private static void assertSameBenches(GameTestHelper helper, Bench old, Bench sized) {
		helper.assertValueEqual(sized.tool().status(), old.tool().status(), "état de l'outil");
		helper.assertValueEqual(contents(sized.cargo()), contents(old.cargo()), "cargo");
		helper.assertTrue(Math.abs(sized.battery().stored() - old.battery().stored()) < 1.0e-9, "énergie : nouveau " + sized.battery().stored()
			+ ", ancien " + old.battery().stored());
	}

	/** Témoin à égale distance des deux chantiers : tout ce qu'un client en verrait et entendrait. */
	private static PacketProbe witness(GameTestHelper helper) {
		PacketProbe witness = PacketProbe.spawn(helper, GameType.SPECTATOR, new BlockPos(3, 6, 7), "temoin_outils");
		TestCleanups.always(helper, () -> witness.remove(helper));
		return witness;
	}

	/** Effets reçus autour d'une case avant (tick, sorte, place par rapport à elle), triés. */
	private static List<String> effects(GameTestHelper helper, PacketProbe witness, BlockPos front) {
		Vec3 origin = Vec3.atCenterOf(helper.absolutePos(front));
		List<String> effects = new ArrayList<>();
		for (PacketProbe.Received received : witness.received()) {
			String kind = null;
			Vec3 at = Vec3.ZERO;
			switch (received.packet()) {
				case ClientboundSoundPacket sound -> {
					kind = "son " + sound.getSound().getRegisteredName();
					at = new Vec3(sound.getX(), sound.getY(), sound.getZ());
				}
				case ClientboundLevelParticlesPacket particles -> {
					kind = "particules " + particles.getParticle().getType() + " × " + particles.getCount();
					at = new Vec3(particles.getX(), particles.getY(), particles.getZ());
				}
				case ClientboundLevelEventPacket event -> {
					kind = "événement " + event.getType();
					at = Vec3.atCenterOf(event.getPos());
				}
				case ClientboundBlockDestructionPacket crack -> {
					kind = "fissure " + crack.getProgress();
					at = Vec3.atCenterOf(crack.getPos());
				}
				default -> {
				}
			}
			Vec3 offset = at.subtract(origin);
			if (kind != null && Math.abs(offset.z) < (NEW_Z - OLD_Z) / 2.0 && offset.length() < 16.0) {
				// Un son arrive en float, arrondi au bloc loin de l'origine : sa place est celle des particules parties du même point.
				effects.add(received.packet() instanceof ClientboundSoundPacket ? received.tick() + " " + kind
					: String.format(Locale.ROOT, "%d %s (%.1f, %.1f, %.1f)", received.tick(), kind, offset.x, offset.y, offset.z));
			}
		}
		effects.sort(null);
		return effects;
	}

	private static void assertSameEffects(GameTestHelper helper, PacketProbe witness, BlockPos oldFront, BlockPos newFront) {
		List<String> old = effects(helper, witness, oldFront);
		helper.assertTrue(old.size() >= 3, "effets de l'ancien outil : " + old);
		helper.assertValueEqual(effects(helper, witness, newFront), old, "effets, face à face");
	}

	// --- Foreuse ----------------------------------------------------------------------------------------------------

	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 400)
	public void sizedDrillWorksLikeTheOldOneForwards(GameTestHelper helper) {
		drills(helper, new BlockPos(6, 3, 0), Direction.EAST);
	}

	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 400)
	public void sizedDrillWorksLikeTheOldOneUpwards(GameTestHelper helper) {
		drills(helper, new BlockPos(7, 4, 0), Direction.UP);
	}

	/** Massif de pierre plus large que la zone : mêmes cases creusées, aux mêmes ticks, et seulement les 3 × 3 × 2 de devant. */
	private static void drills(GameTestHelper helper, BlockPos front, Direction face) {
		BlockPos oldFront = front.south(OLD_Z);
		BlockPos newFront = front.south(NEW_Z);
		for (BlockPos at : List.of(oldFront, newFront)) {
			for (BlockPos cell : field(at, face)) {
				helper.setBlock(cell, cell.getX() % 2 == 0 ? Blocks.STONE : Blocks.DEEPSLATE);
			}
		}
		Bench old = bench(helper, ModBlocks.SHIP_DRILL, oldFront, face);
		Bench sized = bench(helper, ModBlocks.SHIP_DRILL_1X1X3, newFront, face);
		PacketProbe witness = witness(helper);
		int[] last = {0, 0};
		helper.onEachTick(() -> {
			int dug = 0;
			List<BlockPos> before = field(oldFront, face);
			List<BlockPos> after = field(newFront, face);
			for (int i = 0; i < before.size(); i++) {
				boolean gone = helper.getBlockState(before.get(i)).isAir();
				helper.assertValueEqual(helper.getBlockState(after.get(i)).isAir(), gone, "case creusée en " + before.get(i).subtract(oldFront).toShortString());
				Vec3 offset = Vec3.atLowerCornerOf(before.get(i).subtract(oldFront));
				double along = offset.dot(face.getUnitVec3());
				helper.assertTrue(!gone || along <= 2.0 && Math.abs(offset.x) + Math.abs(offset.y) + Math.abs(offset.z) - along <= 2.0
					&& Math.max(Math.abs(offset.x), Math.max(Math.abs(offset.y), Math.abs(offset.z))) <= 2.0, "hors de la zone : " + offset);
				dug += gone ? 1 : 0;
			}
			assertSameBenches(helper, old, sized);
			last[1] = dug == last[0] ? last[1] + 1 : 0;
			last[0] = dug;
		});
		helper.succeedWhen(() -> {
			helper.assertValueEqual(last[0], 18, "cases creusées");
			helper.assertTrue(last[1] >= 20, "zone pas encore stable");
			helper.assertValueEqual(TopologyTests.count(sized.cargo(), null), 18, "butin au cargo du fond");
			helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(1.0)).isEmpty(), "objets au sol");
			assertSameEffects(helper, witness, oldFront, newFront);
		});
	}

	/** Cases devant l'outil : 5 × 5 sur 3 de profondeur, dans un ordre fixe. */
	private static List<BlockPos> field(BlockPos front, Direction face) {
		List<BlockPos> cells = new ArrayList<>();
		for (int along = 1; along <= 3; along++) {
			for (int a = -2; a <= 2; a++) {
				for (int b = -2; b <= 2; b++) {
					BlockPos axis = front.relative(face, along);
					cells.add(face.getAxis().isVertical() ? axis.offset(a, 0, b) : axis.offset(0, a, b));
				}
			}
		}
		return cells;
	}

	// --- Soudeuse et meuleuse --------------------------------------------------------------------------------------------

	/** Vaisseau d'armure 3 × 3 × 3 devant l'outil, au palier et à l'état donnés. */
	private static ShipEntity target(GameTestHelper helper, BlockPos corner, BuildStage stage, ConstructionState state) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 2, 2), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, stage));
		ShipEntity ship = TopologyTests.spawn(helper, storage, corner);
		if (state != null) {
			for (BlockPos cell : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(2, 2, 2))) {
				ConstructionService.set(ship.gridContext(), cell.immutable(), state);
			}
		}
		return ship;
	}

	private static String cells(ShipEntity ship) {
		StringBuilder text = new StringBuilder();
		for (BlockPos cell : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(2, 2, 2))) {
			ConstructionState state = ConstructionService.read(ship.gridContext(), cell);
			text.append(cell.toShortString()).append('=').append(state == null ? "vide" : state.mounted() + "/" + state.integrity()).append(' ');
		}
		return text.toString();
	}

	/** Mêmes blocs travaillés, au même rythme, pendant {@code ticks} ticks ; {@code changed} : le travail a vraiment avancé. */
	private static void works(GameTestHelper helper, Block oldBlock, Block newBlock, BuildStage stage, ConstructionState state, int plates, int ticks) {
		BlockPos oldFront = new BlockPos(6, 3, OLD_Z);
		BlockPos newFront = new BlockPos(6, 3, NEW_Z);
		ShipEntity oldTarget = target(helper, oldFront.offset(1, -1, -1), stage, state);
		ShipEntity newTarget = target(helper, newFront.offset(1, -1, -1), stage, state);
		TestCleanups.always(helper, () -> {
			oldTarget.discard();
			newTarget.discard();
		});
		Bench old = bench(helper, oldBlock, oldFront, Direction.EAST);
		Bench sized = bench(helper, newBlock, newFront, Direction.EAST);
		if (plates > 0) {
			old.cargo().setItem(0, new ItemStack(ModItems.STEEL_PLATE, plates));
			sized.cargo().setItem(0, new ItemStack(ModItems.STEEL_PLATE, plates));
		}
		PacketProbe witness = witness(helper);
		String start = cells(oldTarget);
		String contents = contents(old.cargo());
		helper.onEachTick(() -> {
			helper.assertValueEqual(cells(newTarget), cells(oldTarget), "blocs travaillés");
			assertSameBenches(helper, old, sized);
		});
		helper.runAfterDelay(ticks, () -> {
			helper.assertFalse(cells(newTarget).equals(start) || contents(sized.cargo()).equals(contents), "l'outil n'a pas travaillé : " + sized.tool().status());
			assertSameEffects(helper, witness, oldFront, newFront);
			helper.succeed();
		});
	}

	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 200)
	public void sizedWelderWorksLikeTheOldOne(GameTestHelper helper) {
		works(helper, ModBlocks.SHIP_WELDER, ModBlocks.SHIP_WELDER_1X1X2, BuildStage.FRAME, new ConstructionState(1, 1.0F), 40, 120);
	}

	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 200)
	public void sizedGrinderWorksLikeTheOldOne(GameTestHelper helper) {
		works(helper, ModBlocks.SHIP_GRINDER, ModBlocks.SHIP_GRINDER_1X1X2, BuildStage.COMPLETE, null, 0, 120);
	}

	// --- À bord -------------------------------------------------------------------------------------------------------

	/**
	 * Foreuse d'un vaisseau tourné d'un quart de tour : elle creuse devant sa tête, tout va au cargo du fond ; un cargo contre sa case avant
	 * (sans port) ne reçoit rien.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 300)
	public void sizedDrillAboardFillsTheCargoAtItsRearPort(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 0, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		BlockPos front = new BlockPos(4, 0, 1);
		Footprints.put(storage, ModBlocks.SHIP_DRILL_1X1X3, front, facing(Direction.EAST));
		BlockPos side = new BlockPos(4, 0, 0);
		storage.setBlockState(side, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 3, 7));
		TestCleanups.always(helper, ship::discard);
		ship.setOwner(ShipToolGameTests.TOOL_OWNER, "outilleur");
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.PI / 2.0));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 0, 1), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		ShipToolBlockEntity tool = TopologyTests.hosted(helper, ship, front, ShipToolBlockEntity.class);
		// Trois cases de large et de haut, sur deux de profondeur, devant la tête : vers le nord du monde après la rotation.
		List<BlockPos> rock = new ArrayList<>();
		for (int along = 1; along <= 2; along++) {
			for (int up = -1; up <= 1; up++) {
				for (int across = -1; across <= 1; across++) {
					rock.add(BlockPos.containing(ship.getTransform().toWorld(Vec3.atCenterOf(front.offset(along, up, across)))));
				}
			}
		}
		rock.forEach(cell -> helper.getLevel().setBlock(cell, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL));
		tool.setContinuous(true);
		helper.succeedWhen(() -> {
			helper.assertTrue(rock.stream().allMatch(cell -> helper.getLevel().getBlockState(cell).isAir()), "pierre restante devant la tête");
			helper.assertValueEqual(TopologyTests.count(TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 1), CargoContainerBlockEntity.class), Items.COBBLESTONE),
				rock.size(), "pierre au cargo du fond");
			helper.assertTrue(TopologyTests.hosted(helper, ship, side, CargoContainerBlockEntity.class).isEmpty(), "cargo contre la case avant, sans port");
			helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(1.0)).isEmpty(), "objets au sol");
		});
	}

	// --- Lance-missiles ---------------------------------------------------------------------------------------------------

	private static WeaponBlockEntity launcher(GameTestHelper helper, Block block, BlockPos front, int missiles) {
		BlockPos rear = front;
		if (block instanceof FootprintBlock) {
			Footprints.place(helper, block, front, facing(Direction.EAST));
			rear = front.west();
		} else {
			helper.setBlock(front, block.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		}
		helper.setBlock(rear.west(), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.getBlockEntity(rear.west(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.MISSILE, missiles));
		WeaponBlockEntity weapon = helper.getBlockEntity(front, WeaponBlockEntity.class);
		weapon.setPlacer(WeaponGameTests.GUN_OWNER);
		return weapon;
	}

	private static List<Vec3> flying(GameTestHelper helper, BlockPos front) {
		AABB lane = new AABB(helper.absolutePos(front)).inflate(0.0, 1.0, 1.0).expandTowards(12.0, 0.0, 0.0);
		Vec3 origin = Vec3.atCenterOf(helper.absolutePos(front));
		return helper.getLevel().getEntitiesOfClass(MissileEntity.class, lane).stream().filter(missile -> missile.impact() == null)
			.map(missile -> missile.position().subtract(origin)).sorted((a, b) -> Double.compare(a.x, b.x)).toList();
	}

	private static boolean intact(GameTestHelper helper, Block block, BlockPos front) {
		for (BlockPos cell : block instanceof FootprintBlock ? Footprints.cells(block, front, facing(Direction.EAST)) : List.of(front)) {
			BlockState state = helper.getBlockState(cell);
			if (!state.is(block) || !BuildStage.isComplete(state)) {
				return false;
			}
		}
		return true;
	}

	/** Tir continu des deux lanceurs, côte à côte : mêmes coups aux mêmes ticks, même avance depuis la bouche, à la dispersion près, lanceurs intacts. */
	@GameTest(environment = WEAPONS, structure = WIDE, maxTicks = 200)
	public void sizedLauncherFiresLikeTheOldOne(GameTestHelper helper) {
		BlockPos oldFront = new BlockPos(3, 3, OLD_Z);
		BlockPos newFront = new BlockPos(3, 3, NEW_Z);
		for (int y = 0; y <= 7; y++) {
			for (int z = 0; z <= 15; z++) {
				helper.setBlock(new BlockPos(14, y, z), Blocks.BEDROCK);
			}
		}
		WeaponBlockEntity old = launcher(helper, ModBlocks.MISSILE_LAUNCHER, oldFront, 3);
		WeaponBlockEntity sized = launcher(helper, ModBlocks.MISSILE_LAUNCHER_1X1X2, newFront, 3);
		helper.runAfterDelay(12, () -> {
			old.setContinuous(true);
			sized.setContinuous(true);
		});
		int[] seen = new int[1];
		helper.onEachTick(() -> {
			helper.assertValueEqual(sized.shotsFired(), old.shotsFired(), "coups tirés");
			List<Vec3> before = flying(helper, oldFront);
			List<Vec3> after = flying(helper, newFront);
			helper.assertValueEqual(after.size(), before.size(), "missiles en vol");
			for (int i = 0; i < before.size(); i++) {
				// Même avance ; en travers, chaque missile a sa propre dispersion, tirée au hasard ({@code Spread}).
				for (Vec3 at : List.of(before.get(i), after.get(i))) {
					helper.assertTrue(Math.hypot(at.y, at.z) <= at.x * Math.tan(Math.toRadians(BlockDefinitions.MISSILE.spreadDeg())) + 1.0e-3, "hors de l'axe : " + at);
				}
				helper.assertTrue(Math.abs(before.get(i).x - after.get(i).x) < 1.0e-3, "avance : ancien " + before.get(i) + ", nouveau " + after.get(i));
			}
			seen[0] += before.size();
		});
		helper.succeedWhen(() -> {
			helper.assertValueEqual(sized.shotsFired(), 3L, "trois missiles");
			helper.assertTrue(seen[0] > 0, "aucun missile vu en vol");
			helper.assertTrue(flying(helper, newFront).isEmpty(), "missile encore en vol");
			Vec3 center = WeaponExplosions.recentCenterNear(Vec3.atCenterOf(helper.absolutePos(new BlockPos(13, 3, NEW_Z))), 1.5);
			helper.assertTrue(center != null, "explosion au mur, dix blocs plus loin");
			helper.assertTrue(intact(helper, ModBlocks.MISSILE_LAUNCHER, oldFront) && intact(helper, ModBlocks.MISSILE_LAUNCHER_1X1X2, newFront), "lanceur abîmé");
		});
	}

	/**
	 * Lance-missiles au milieu d'un vaisseau qui avance à 15 m/s vers sa cible, de l'armure tout autour de sa bouche : le missile sort devant,
	 * explose sur le mur, et le vaisseau garde tous ses points.
	 */
	@GameTest(environment = WEAPONS, structure = WIDE, maxTicks = 100)
	public void missileNeverTouchesItsOwnShip(GameTestHelper helper) {
		for (int y = 0; y <= 7; y++) {
			for (int z = 0; z <= 15; z++) {
				helper.setBlock(new BlockPos(15, y, z), Blocks.BEDROCK);
			}
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 2, 2), TopologyTests.armor());
		BlockPos front = new BlockPos(2, 1, 1);
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		Footprints.put(storage, ModBlocks.MISSILE_LAUNCHER_1X1X2, front, facing(Direction.EAST));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 6));
		TestCleanups.always(helper, ship::discard);
		ship.setOwner(WeaponGameTests.GUN_OWNER, "canonnier");
		TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.MISSILE, 1));
		WeaponBlockEntity weapon = TopologyTests.hosted(helper, ship, front, WeaponBlockEntity.class);
		int blocks = ship.getStorage().blockCount();
		helper.startSequence()
			.thenExecuteAfter(12, () -> {
				ship.setVelocity(new Vector3d(15.0, 0.0, 0.0));
				helper.assertTrue(weapon.shootOnce(), "tir accepté");
			})
			.thenExecuteAfter(2, () -> helper.assertValueEqual(weapon.shotsFired(), 1L, "un missile"))
			.thenExecuteAfter(1, () -> ship.setVelocity(new Vector3d()))
			.thenWaitUntil(() -> helper.assertTrue(WeaponExplosions.recentCenterNear(Vec3.atCenterOf(helper.absolutePos(new BlockPos(14, 3, 7))), 1.5) != null,
				"pas encore d'explosion au mur"))
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(ship.getStorage().blockCount(), blocks, "blocs du vaisseau");
				for (BlockPos cell : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(2, 2, 2))) {
					helper.assertTrue(BuildStage.isComplete(ship.getBlockState(cell)) && ship.getConstructionState(cell) == null, "abîmé en " + cell.toShortString());
				}
			})
			.thenSucceed();
	}

	/** Tampon d'un outil, munitions d'un lanceur : une case secondaire retirée emporte le bloc et les rend une seule fois. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void breakingTheRearCellGivesTheBufferBackOnce(GameTestHelper helper) {
		BlockPos front = new BlockPos(8, 3, 8);
		for (Block block : List.of(ModBlocks.SHIP_DRILL_1X1X3, ModBlocks.SHIP_WELDER_1X1X2, ModBlocks.SHIP_GRINDER_1X1X2, ModBlocks.MISSILE_LAUNCHER_1X1X2)) {
			Footprints.place(helper, block, front, facing(Direction.EAST));
			Item item = block == ModBlocks.MISSILE_LAUNCHER_1X1X2 ? ModItems.MISSILE : ModItems.STEEL_PLATE;
			Container buffer = (Container) helper.getBlockEntity(front, SEBlockEntity.class);
			buffer.setItem(0, new ItemStack(item, 7));
			int held = TopologyTests.count(buffer, item);
			helper.assertTrue(held > 0, block + " : tampon rempli");
			helper.setBlock(front.relative(Direction.WEST, Footprints.footprint(block).parts() - 1), Blocks.AIR);
			helper.assertTrue(helper.getBlockState(front).isAir(), block + " : case avant restée");
			List<ItemEntity> dropped = helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(1.0));
			helper.assertValueEqual(dropped.stream().filter(entity -> entity.getItem().is(item)).mapToInt(entity -> entity.getItem().getCount()).sum(), held,
				block + " : contenu rendu");
			dropped.forEach(ItemEntity::discard);
		}
		helper.succeed();
	}

	/** L'objet des quatre blocs pose bien le nouveau, et l'ancien garde sa block entity et son type d'outil. */
	@GameTest(maxTicks = 20)
	public void bothSizesShareTheirKind(GameTestHelper helper) {
		for (Block old : List.of(ModBlocks.SHIP_DRILL, ModBlocks.SHIP_WELDER, ModBlocks.SHIP_GRINDER)) {
			Block sized = BlockSuccessors.current(old);
			helper.assertTrue(sized != old, old + " : pas de successeur activé");
			ShipToolBlockEntity before = new ShipToolBlockEntity(BlockPos.ZERO, old.defaultBlockState());
			ShipToolBlockEntity after = new ShipToolBlockEntity(BlockPos.ZERO, Footprints.mainState(sized, facing(Direction.UP), BuildStage.COMPLETE));
			helper.assertValueEqual(after.kind(), before.kind(), old + " : type d'outil");
			helper.assertValueEqual(after.facing(), Direction.UP, old + " : face de travail");
			helper.assertValueEqual(after.maxDemand(), before.maxDemand(), old + " : puissance demandée");
		}
		helper.succeed();
	}
}
