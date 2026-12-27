package com.spacecraft.test;

import static com.spacecraft.test.BlueprintPrintGameTests.COMMAND;
import static com.spacecraft.test.BlueprintPrintGameTests.PRINT;

import com.spacecraft.SpaceCraft;
import com.spacecraft.api.BlueprintMarketApi;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintPart;
import com.spacecraft.blueprint.BlueprintPrinter;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.ProtectedBlueprints;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.network.payload.ShipContentsPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.joint.JointSettings;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.LevelOccupancyProbe;
import com.spacecraft.test.BlueprintPrintGameTests.Scene;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Impression d'un plan à parties mobiles (P9_DESIGN §9.10 et §9.12) : le vaisseau apparaît avec tout ce que portent ses rotors, charnières et
 * pistons, au repos, relié, vide et à la même personne ; le tout compte pour un vaisseau. Un refus, ou une création qui échoue au milieu, ne
 * laisse rien dans le monde ({@link World}). Machines de {@link PartSite#chain}.
 */
public class BlueprintPrintPartsGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String ROOMY = "spacecraft-test:empty_32x24x32";
	private static final BlockPos CORNER = new BlockPos(10, 6, 10);

	// --- Aides ------------------------------------------------------------------------------------------------------

	private static BlueprintPrinter.Request request(UUID owner) {
		return new BlueprintPrinter.Request(owner, "Testeur", null, "test", true);
	}

	private static BlueprintPrinter.Placement at(GameTestHelper helper, BlockPos corner, AxisRotation rotation) {
		return new BlueprintPrinter.Placement(helper.absolutePos(corner), rotation);
	}

	private static BlueprintPrinter.Result.Printed print(GameTestHelper helper, BlueprintData plan, BlueprintPrinter.Placement placement, UUID owner) {
		BlueprintPrinter.Result result = BlueprintPrinter.print(helper.getLevel(), plan, placement, request(owner));
		if (!(result instanceof BlueprintPrinter.Result.Printed printed)) {
			throw helper.assertionException(Component.literal("impression refusée : " + result));
		}
		discardLater(helper, owner);
		return printed;
	}

	/** Retire à la fin du test tous les vaisseaux de {@code owner}, têtes nées entre-temps comprises. */
	private static void discardLater(GameTestHelper helper, UUID owner) {
		TestCleanups.always(helper, () -> owned(helper.getLevel(), owner).forEach(ShipEntity::discard));
	}

	private static List<ShipEntity> owned(ServerLevel level, UUID owner) {
		return ShipManager.get(level).ships().stream().filter(ship -> !ship.isRemoved() && owner.equals(ship.owner())).toList();
	}

	private static ShipEntity grid(BlueprintPrinter.Result.Printed printed, int index) {
		return index == 0 ? printed.ship() : printed.parts().get(index - 1);
	}

	/** Case du vaisseau imprimé, d'après sa vraie pose, où doit être la case {@code cell} de la grille {@code index} du plan au repos. */
	private static BlockPos printedCell(GameTestHelper helper, BlueprintData plan, BlueprintPrinter.Placement placement, ShipEntity ship, int index,
			BlockPos cell) {
		BlockPos world = BlueprintPrinter.toWorld(cell.offset(plan.restOffset(index)), plan.restBounds(), placement);
		Vector3d local = ship.getTransform().worldToLocal(new Vector3d(world.getX() + 0.5, world.getY() + 0.5, world.getZ() + 0.5), new Vector3d());
		BlockPos found = BlockPos.containing(local.x, local.y, local.z);
		double off = local.distance(found.getX() + 0.5, found.getY() + 0.5, found.getZ() + 0.5);
		helper.assertTrue(off < 1.0e-6, "grille " + index + " : case décalée de " + off);
		return found;
	}

	private static JointBaseBlockEntity baseOf(GameTestHelper helper, BlueprintData plan, BlueprintPrinter.Placement placement,
			BlueprintPrinter.Result.Printed printed, int index) {
		BlueprintPart part = plan.parts().get(index - 1);
		ShipEntity parent = grid(printed, part.parent());
		return TopologyTests.hosted(helper, parent, printedCell(helper, plan, placement, parent, part.parent(), part.base()), JointBaseBlockEntity.class);
	}

	/** Machine imprimée en entier : chaque bloc à sa place, tourné, peint, complet et vide ; chaque partie reliée à sa base, au repos. */
	private static void assertPrinted(GameTestHelper helper, BlueprintData plan, BlueprintPrinter.Placement placement,
			BlueprintPrinter.Result.Printed printed, UUID owner, String what) {
		helper.assertValueEqual(printed.parts().size(), plan.parts().size(), what + " : parties");
		helper.assertValueEqual(printed.headsMissing(), 0, what + " : têtes manquantes");
		helper.assertValueEqual(owned(helper.getLevel(), owner).size(), 1 + plan.parts().size() + printed.heads(), what + " : vaisseaux");
		for (int index = 0; index <= plan.parts().size(); index++) {
			int grid = index;
			ShipEntity ship = grid(printed, index);
			String name = what + ", grille " + index;
			helper.assertValueEqual(ship.getStorage().blockCount(), plan.grid(index).blockCount(), name + " : blocs");
			helper.assertValueEqual(ship.getStorage().constructionCount(), 0, name + " : états de construction");
			helper.assertValueEqual(ship.getStorage().blockEntityCount(), 0, name + " : contenus");
			helper.assertValueEqual(ship.owner(), owner, name + " : propriétaire");
			helper.assertValueEqual(ship.ownerName(), "Testeur", name + " : nom du propriétaire");
			plan.grid(index).forEachBlock((x, y, z, state) -> {
				BlockPos cell = printedCell(helper, plan, placement, ship, grid, new BlockPos(x, y, z));
				helper.assertValueEqual(ship.getBlockState(cell), plan.rotateState(state, placement.rotation()), name + " : bloc en " + cell.toShortString());
				helper.assertValueEqual(ship.getStorage().getPaint(cell), plan.grid(grid).getPaint(x, y, z), name + " : peinture en " + cell.toShortString());
			});
			if (index > 0) {
				BlueprintPart part = plan.parts().get(index - 1);
				ShipEntity parent = grid(printed, part.parent());
				JointBaseBlockEntity base = baseOf(helper, plan, placement, printed, index);
				helper.assertTrue(ship.getUUID().equals(JointHeads.headShip(base)), name + " : reliée à sa base");
				helper.assertTrue(base.value() == 0.0 && base.rate() == 0.0, name + " : articulation au repos, " + base.value());
				assertLinked(helper, parent, ship, printedCell(helper, plan, placement, ship, index, part.head()), name);
			}
		}
	}

	private static void assertLinked(GameTestHelper helper, ShipEntity parent, ShipEntity ship, BlockPos head, String what) {
		DockLink link = ship.dock().linkAt(DockLink.Kind.JOINT, head);
		helper.assertTrue(link != null && parent.getUUID().equals(link.other().shipOrNull()), what + " : lien de la tête, " + link);
		DockLink back = parent.dock().linkAt(DockLink.Kind.JOINT, link.otherPos());
		helper.assertTrue(back != null && link.isReciprocal(back, new Endpoint.ShipEndpoint(ship.getUUID())), what + " : lien de la base, " + back);
	}

	private static void charge(GameTestHelper helper, ShipEntity ship) {
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, PartSite.BATTERY, BatteryBlockEntity.class);
		helper.assertValueEqual(battery.stored(), 0.0, "batterie imprimée vide");
		battery.setStored(battery.capacity());
	}

	private static void drive(JointBaseBlockEntity base, double value) {
		base.setVelocity(base.definition().maxRate() * 0.8);
		base.setTarget(value);
	}

	private static void assertReached(GameTestHelper helper, JointBaseBlockEntity base) {
		helper.assertTrue(Math.abs(base.value() - base.target()) < 1.0e-9 && base.rate() == 0.0,
			base.kind() + " à " + base.value() + " pour " + base.target() + " (" + base.status() + ")");
	}

	/** Machine de {@link PartSite#chain}, un petit cargo contre la première base (réseau qui paierait une tête automatique). */
	private static BlueprintData withCargo(JointKind... kinds) {
		BlueprintData chain = PartSite.chain(0, kinds);
		ShipBlockStorage deck = PartSite.deck(PartSite.base(kinds[0], 0));
		deck.setBlockState(PartSite.BASE.west(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		return PartSite.capture(deck).withParts(chain.parts());
	}

	/** Machine d'un rotor dont le bras est {@code arm}, sa tête en {@code head}. */
	private static BlueprintData withArm(BlockPos head, Consumer<ShipBlockStorage> arm) {
		return withArms(head, arm, PartSite.BASE);
	}

	/** Même bras sur un rotor à chacune des cases {@code bases} du pont. */
	private static BlueprintData withArms(BlockPos head, Consumer<ShipBlockStorage> arm, BlockPos... bases) {
		BlockState base = PartSite.base(JointKind.ROTOR, 0);
		ShipBlockStorage deck = PartSite.deck(base);
		List<BlueprintPart> parts = new ArrayList<>();
		for (BlockPos cell : bases) {
			deck.setBlockState(cell, base);
			ShipBlockStorage blocks = new ShipBlockStorage();
			blocks.setBlockState(head, PartSite.head(JointKind.ROTOR, base));
			arm.accept(blocks);
			parts.add(new BlueprintPart(0, cell, head, 0.0, PartSite.capture(blocks).grid(0)));
		}
		return PartSite.capture(deck).withParts(parts);
	}

	/** Barre d'armures vers le sud, de {@code length} blocs, au-dessus de la tête en (0, 0, 0). */
	private static BlueprintData withBoom(int length) {
		return withArm(BlockPos.ZERO, arm -> TopologyTests.box(arm, new BlockPos(0, 1, 0), new BlockPos(0, 1, length - 1), TopologyTests.armor()));
	}

	/**
	 * Ce que le monde contient : vaisseaux chargés, registre des vaisseaux, articulations en cours, blocs de la structure du test. Relevé et comparé dans
	 * la même étape : d'autres tests créent des vaisseaux entre deux ticks.
	 */
	private record World(Set<UUID> ships, Set<UUID> registry, Map<BlockPos, BlockState> blocks, int entities) {
		static World of(GameTestHelper helper) {
			ServerLevel level = helper.getLevel();
			AABB zone = helper.getBounds();
			Map<BlockPos, BlockState> blocks = new HashMap<>();
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(zone.getMinPosition()), BlockPos.containing(zone.getMaxPosition()))) {
				blocks.put(pos.immutable(), level.getBlockState(pos));
			}
			return new World(BlueprintPrintGameTests.ships(level), new HashSet<>(ShipRegistry.get(level.getServer()).entries().keySet()), blocks,
				level.getEntities((Entity) null, zone, entity -> true).size());
		}

		void assertUnchanged(GameTestHelper helper, String what) {
			World now = of(helper);
			Set<UUID> extra = new HashSet<>(now.ships);
			extra.removeAll(ships);
			helper.assertTrue(extra.isEmpty(), what + " : " + extra.size() + " vaisseau(x) resté(s) dans le monde");
			helper.assertTrue(now.registry.equals(registry), what + " : registre des vaisseaux changé");
			helper.assertTrue(now.blocks.equals(blocks), what + " : blocs du monde changés");
			helper.assertValueEqual(now.entities, entities, what + " : entités du monde");
		}
	}

	/** L'impression est refusée pour ce motif, avec ce message, et le monde n'a pas changé. */
	private static void assertRefused(GameTestHelper helper, BlueprintData plan, BlueprintPrinter.Placement placement, BlueprintPrinter.Request request,
			BlueprintPrinter.Reason reason, String key) {
		World before = World.of(helper);
		BlueprintPrinter.Result result = BlueprintPrinter.print(helper.getLevel(), plan, placement, request);
		if (result instanceof BlueprintPrinter.Result.Printed) {
			discardLater(helper, request.owner());
		}
		helper.assertTrue(result instanceof BlueprintPrinter.Result.Refused, key + " : imprimé");
		BlueprintPrinter.Result.Refused refused = (BlueprintPrinter.Result.Refused) result;
		helper.assertValueEqual(refused.reason(), reason, key + " : motif");
		helper.assertTrue(TestPlayers.hasKey(refused.message(), PRINT + key), key + " attendu : " + refused.message());
		before.assertUnchanged(helper, key);
	}

	private static void assertRefused(GameTestHelper helper, BlueprintData plan, BlueprintPrinter.Reason reason, String key) {
		assertRefused(helper, plan, at(helper, CORNER, AxisRotation.IDENTITY), request(UUID.randomUUID()), reason, key);
	}

	// --- Impression --------------------------------------------------------------------------------------------------

	/** Rotor, charnière, piston et grand piston, chacun avec son roulis : le bras est là, à sa place, relié et au repos. */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 20)
	public void eachJointIsPrintedWithItsPart(GameTestHelper helper) {
		List<BlueprintData> plans = new ArrayList<>();
		for (JointKind kind : JointKind.values()) {
			plans.add(PartSite.chain(plans.size() + 1, kind));
		}
		ShipBlockStorage deck = PartSite.deck(PartSite.base(JointKind.PISTON, 0));
		JointTests.putBase(deck, PartSite.BASE, ModBlocks.PISTON_1X1X2, Direction.UP);
		plans.add(PartSite.capture(deck).withParts(PartSite.chain(0, JointKind.PISTON).parts()));
		for (int i = 0; i < plans.size(); i++) {
			UUID owner = UUID.randomUUID();
			BlueprintPrinter.Placement placement = at(helper, new BlockPos(1 + 7 * i, 4, 4), AxisRotation.IDENTITY);
			assertPrinted(helper, plans.get(i), placement, print(helper, plans.get(i), placement, owner), owner, "plan " + i);
		}
		helper.succeed();
	}

	/** Chaîne de trois articulations dans les 24 rotations du plan : tout est tourné d'un bloc, têtes et peinture comprises. */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 40)
	public void chainIsPrintedInEveryRotation(GameTestHelper helper) {
		BlueprintData plan = PartSite.chain(1, JointKind.ROTOR, JointKind.PISTON, JointKind.HINGE);
		for (AxisRotation rotation : AxisRotation.ALL) {
			UUID owner = UUID.randomUUID();
			BlueprintPrinter.Placement placement = at(helper, CORNER, rotation);
			BlueprintPrinter.Result.Printed printed = print(helper, plan, placement, owner);
			assertPrinted(helper, plan, placement, printed, owner, "rotation " + rotation.index());
			BoundingBox box = BlueprintPrinter.worldBox(plan.restBounds(), placement);
			helper.assertValueEqual(printed.box(), box, "rotation " + rotation.index() + " : boîte");
			owned(helper.getLevel(), owner).forEach(ShipEntity::discard);
		}
		helper.succeed();
	}

	/** Machine imprimée puis alimentée : les trois articulations d'une chaîne forment un groupe et vont où on leur dit. */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 400)
	public void printedChainMoves(GameTestHelper helper) {
		BlueprintData plan = PartSite.chain(0, JointKind.ROTOR, JointKind.PISTON, JointKind.HINGE);
		BlueprintPrinter.Placement placement = at(helper, CORNER, AxisRotation.IDENTITY);
		UUID owner = UUID.randomUUID();
		BlueprintPrinter.Result.Printed printed = print(helper, plan, placement, owner);
		List<JointBaseBlockEntity> bases = List.of(baseOf(helper, plan, placement, printed, 1), baseOf(helper, plan, placement, printed, 2),
			baseOf(helper, plan, placement, printed, 3));
		double[] targets = {0.9, 2.5, 0.5};
		helper.startSequence()
			.thenWaitUntil(() -> printed.parts().forEach(part -> helper.assertTrue(JointTests.clusterJoint(part) != null, "groupe formé")))
			.thenExecute(() -> {
				helper.assertValueEqual(printed.ship().dock().cluster().joints().size(), 3, "articulations du groupe");
				assertPrinted(helper, plan, placement, printed, owner, "groupe formé, rien n'a bougé");
				charge(helper, printed.ship());
				for (int i = 0; i < targets.length; i++) {
					drive(bases.get(i), targets[i]);
				}
			})
			.thenWaitUntil(() -> bases.forEach(base -> assertReached(helper, base)))
			.thenExecute(() -> {
				ShipEntity rotor = printed.parts().get(0);
				ShipEntity piston = printed.parts().get(1);
				double turned = JointTests.worldOf(printed.ship()).angleTo(JointTests.worldOf(rotor));
				helper.assertTrue(Math.abs(turned - targets[0]) < 1.0e-6, "rotor tourné de " + turned);
				double out = JointTests.worldOf(rotor).inverse().compose(JointTests.worldOf(piston)).translation().y()
					- plan.parts().get(1).base().getY() - 1 + plan.parts().get(1).head().getY();
				helper.assertTrue(Math.abs(out - targets[1]) < 1.0e-6, "piston sorti de " + out);
				for (int i = 0; i < 3; i++) {
					double off = JointTests.shipHeadDeviation(printed.parts().get(i), grid(printed, i), bases.get(i));
					helper.assertTrue(off < 1.0e-6, "partie " + (i + 1) + " écartée de " + off);
				}
				helper.assertValueEqual(owned(helper.getLevel(), owner).size(), 4, "aucune tête de plus");
			})
			.thenSucceed();
	}

	/**
	 * Tête automatique active, plaques et énergie sous la main : la base imprimée, déjà reliée, n'en crée pas une seconde et ne prend rien. Témoin :
	 * la partie détruite, la même base en refait une avec une plaque.
	 */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 500)
	public void automaticHeadLeavesThePrintedOneAlone(GameTestHelper helper) {
		BlueprintData plan = withCargo(JointKind.ROTOR);
		UUID owner = UUID.randomUUID();
		BlueprintPrinter.Placement placement = at(helper, CORNER, AxisRotation.IDENTITY);
		BlueprintPrinter.Result.Printed printed = print(helper, plan, placement, owner);
		JointBaseBlockEntity base = baseOf(helper, plan, placement, printed, 1);
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, printed.ship(), PartSite.BASE.west(), CargoContainerBlockEntity.class);
		helper.assertTrue(cargo.isEmpty() && base.autoHead(), "préparation : cargo vide, tête automatique");
		cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 10));
		charge(helper, printed.ship());
		helper.startSequence()
			.thenExecuteAfter(JointBaseBlockEntity.HEAD_RETRY_TICKS + 20, () -> {
				helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 10, "aucune plaque prise");
				helper.assertValueEqual(owned(helper.getLevel(), owner).size(), 2, "vaisseau et sa partie");
				helper.assertTrue(printed.parts().getFirst().getUUID().equals(JointHeads.headShip(base)), "toujours la même tête");
				printed.parts().getFirst().discard();
			})
			.thenWaitUntil(() -> helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 9, "témoin : tête payée"))
			.thenExecute(() -> helper.assertValueEqual(JointTests.requireHead(helper, base).getStorage().blockCount(), 1, "témoin : tête nue"))
			.thenSucceed();
	}

	/**
	 * Machine sauvegardée dans le tick de son impression, déchargée, puis relue tête la première : mêmes liens, aucune tête de plus, et ses
	 * articulations marchent.
	 */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 500)
	public void linksSurviveSaveAndReload(GameTestHelper helper) {
		BlueprintData plan = withCargo(JointKind.ROTOR, JointKind.PISTON, JointKind.HINGE);
		UUID owner = UUID.randomUUID();
		BlueprintPrinter.Placement placement = at(helper, CORNER, AxisRotation.IDENTITY);
		BlueprintPrinter.Result.Printed printed = print(helper, plan, placement, owner);
		TopologyTests.hosted(helper, printed.ship(), PartSite.BASE.west(), CargoContainerBlockEntity.class)
			.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 10));
		charge(helper, printed.ship());
		List<CompoundTag> saved = new ArrayList<>();
		for (int index = 3; index >= 0; index--) {
			saved.add(TopologyTests.save(helper, grid(printed, index)));
		}
		for (int index = 3; index >= 0; index--) {
			grid(printed, index).remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
		}
		List<ShipEntity> read = new ArrayList<>();
		for (CompoundTag tag : saved) {
			ShipEntity ship = TopologyTests.read(helper, tag);
			helper.assertTrue(helper.getLevel().addFreshEntity(ship), "vaisseau relu ajouté");
			read.addFirst(ship);
		}
		BlueprintPrinter.Result.Printed again = new BlueprintPrinter.Result.Printed(read.getFirst(), read.subList(1, 4), printed.box(), 0, 0);
		List<JointBaseBlockEntity> bases = List.of(baseOf(helper, plan, placement, again, 1), baseOf(helper, plan, placement, again, 2),
			baseOf(helper, plan, placement, again, 3));
		helper.startSequence()
			.thenWaitUntil(() -> again.parts().forEach(part -> helper.assertTrue(JointTests.clusterJoint(part) != null, "groupe reformé")))
			.thenExecuteAfter(JointBaseBlockEntity.HEAD_RETRY_TICKS + 20, () -> {
				helper.assertValueEqual(owned(helper.getLevel(), owner).size(), 4, "vaisseau et trois parties");
				for (int index = 1; index <= 3; index++) {
					ShipEntity part = grid(again, index);
					helper.assertValueEqual(part.getStorage().blockCount(), plan.grid(index).blockCount(), "blocs de la partie " + index);
					assertLinked(helper, grid(again, index - 1), part, plan.parts().get(index - 1).head(), "partie " + index);
				}
				drive(bases.get(0), -0.7);
				drive(bases.get(1), 1.0);
				drive(bases.get(2), 0.3);
			})
			.thenWaitUntil(() -> bases.forEach(base -> assertReached(helper, base)))
			.thenExecute(() -> {
				for (int i = 0; i < 3; i++) {
					double off = JointTests.shipHeadDeviation(grid(again, i + 1), grid(again, i), bases.get(i));
					helper.assertTrue(off < 1.0e-6, "partie " + (i + 1) + " écartée de " + off);
				}
			})
			.thenSucceed();
	}

	/**
	 * Base d'un bras dont le plan ne garde pas la partie (laissée de côté à la copie) : elle a sa tête nue, comme sur la grille principale. Au-delà
	 * de la limite d'articulations, les parties passent d'abord, et la tête nue manque sans rien faire refuser.
	 */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 20)
	public void basesWithoutPartGetBareHeads(GameTestHelper helper) {
		BlueprintData chain = PartSite.chain(0, JointKind.ROTOR, JointKind.PISTON);
		BlueprintData plan = chain.withParts(chain.parts().subList(0, 1));
		UUID owner = UUID.randomUUID();
		BlueprintPrinter.Result.Printed printed = print(helper, plan, at(helper, new BlockPos(2, 6, 2), AxisRotation.IDENTITY), owner);
		helper.assertValueEqual(printed.heads(), 1, "tête nue");
		assertPrinted(helper, plan, at(helper, new BlockPos(2, 6, 2), AxisRotation.IDENTITY), printed, owner, "un bras, une tête nue");
		ShipEntity bare = JointTests.requireHead(helper, TopologyTests.hosted(helper, printed.parts().getFirst(), PartSite.FRONT, JointBaseBlockEntity.class));
		helper.assertTrue(bare.getStorage().blockCount() == 1 && bare.getBlockState(BlockPos.ZERO).getBlock() instanceof JointHeadBlock, "tête nue");

		int limit = JointSettings.maxJointsPerCluster;
		JointSettings.maxJointsPerCluster = 1;
		try {
			UUID other = UUID.randomUUID();
			BlueprintPrinter.Result.Printed limited = print(helper, plan, at(helper, new BlockPos(14, 6, 2), AxisRotation.IDENTITY), other);
			helper.assertTrue(limited.parts().size() == 1 && limited.heads() == 0 && limited.headsMissing() == 1,
				"à la limite : " + limited.parts().size() + " partie, " + limited.heads() + " tête nue, " + limited.headsMissing() + " manquante");
		} finally {
			JointSettings.maxJointsPerCluster = limit;
		}
		helper.succeed();
	}

	// --- Commande -----------------------------------------------------------------------------------------------------

	/** Le joueur lit le nombre de parties et le total des blocs ; sans partie, le message d'avant. */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 40)
	public void commandTellsThePartsPrinted(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("parties", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
		discardLater(helper, player.getUUID());
		scene.steps(1,
			() -> tell(helper, scene, player, PartSite.chain(0, JointKind.ROTOR), new BlockPos(6, 3, 6), "done_part"),
			() -> tell(helper, scene, player, PartSite.chain(0, JointKind.HINGE, JointKind.ROTOR), new BlockPos(16, 3, 6), "done_parts", 2),
			() -> tell(helper, scene, player, PartSite.capture(PartSite.deck(PartSite.base(JointKind.ROTOR, 0))), new BlockPos(6, 3, 20), "done"));
	}

	private static void tell(GameTestHelper helper, Scene scene, Probe player, BlueprintData source, BlockPos support, String key, Object... parts) {
		BlueprintData data = BlueprintPrintGameTests.uploaded(helper, scene, player.getUUID(), source);
		BlueprintPrintGameTests.hold(player, BlueprintPrintGameTests.written(data));
		player.clearMessages();
		Set<UUID> before = BlueprintPrintGameTests.ships(helper.getLevel());
		helper.assertValueEqual(BlueprintPrintGameTests.run(player.createCommandSourceStack(),
			COMMAND + " hand " + BlueprintPrintGameTests.at(helper.absolutePos(support))), 1, key + " : résultat");
		List<ShipEntity> fresh = BlueprintPrintGameTests.created(helper.getLevel(), before);
		ShipEntity ship = fresh.stream().filter(created -> created.hasCustomName()).findFirst().orElseThrow();
		TranslatableContents told = BlueprintPrintGameTests.find(player.messages, PRINT + key);
		helper.assertTrue(told != null, key + " attendu : " + BlueprintPrintGameTests.describe(player.messages));
		List<Object> expected = new ArrayList<>(List.of(data.name(), data.totalBlockCount()));
		expected.addAll(Arrays.asList(parts));
		expected.add(ship.getId());
		helper.assertValueEqual(Arrays.asList(told.getArgs()), expected, key + " : nombres");
		helper.assertValueEqual(player.messages.size(), 1, key + " : un seul message");
	}

	/**
	 * Placement : la boîte de toute la machine compte. Bras vers le joueur : il s'arrête à deux cases de lui. Bras sous le pont : c'est lui qui pose
	 * sur la case d'appui.
	 */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 40)
	public void partsCountInThePlacement(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		// Lacet 0 : le joueur regarde au sud, le bras vient vers lui.
		Probe player = scene.player("devant", GameType.CREATIVE, new BlockPos(6, 1, 2), true);
		discardLater(helper, player.getUUID());
		BlueprintData toward = armToward(Direction.NORTH);
		BlueprintData below = armToward(Direction.DOWN);
		scene.steps(1, () -> {
			AABB box = printed(helper, scene, player, toward, "");
			assertNear(helper, box.minZ, player.blockPosition().getZ() + 3, "deux cases libres devant le joueur");
			assertNear(helper, box.minY, player.blockPosition().getY(), "bas aux pieds du joueur");
		}, () -> {
			BlockPos support = helper.absolutePos(new BlockPos(20, 3, 20));
			AABB box = printed(helper, scene, player, below, " hand " + BlueprintPrintGameTests.at(support));
			assertNear(helper, box.minY, support.getY() + 1, "bas du bras sur la case d'appui");
		});
	}

	/** Bord d'une coque, à l'arrondi près de sa pose. */
	private static void assertNear(GameTestHelper helper, double edge, int expected, String what) {
		helper.assertTrue(Math.abs(edge - expected) < 1.0e-6, what + " : " + edge + " pour " + expected);
	}

	/** Pont de 3 × 3 et rotor tourné vers {@code facing}, dont le bras file de quatre blocs dans cette direction. */
	private static BlueprintData armToward(Direction facing) {
		BlockState base = PartSite.facing(ModBlocks.ROTOR, facing, 0);
		ShipBlockStorage deck = new ShipBlockStorage();
		// Plan recadré sur ses blocs : la base sous le pont est à la hauteur 0, le pont à 1.
		int floor = facing == Direction.DOWN ? 1 : 0;
		TopologyTests.box(deck, new BlockPos(0, floor, 0), new BlockPos(2, floor, 2), TopologyTests.armor());
		BlockPos cell = facing == Direction.DOWN ? new BlockPos(1, 0, 1) : new BlockPos(1, 1, 0);
		deck.setBlockState(cell, base);
		ShipBlockStorage arm = new ShipBlockStorage();
		arm.setBlockState(BlockPos.ZERO, PartSite.head(JointKind.ROTOR, base));
		for (int i = 1; i <= 4; i++) {
			arm.setBlockState(BlockPos.ZERO.relative(facing, i), TopologyTests.armor());
		}
		BlockPos head = BlockPos.ZERO.relative(facing.getOpposite(), 4);
		return PartSite.capture(deck).withParts(List.of(new BlueprintPart(0, cell, head, 0.0, PartSite.capture(arm).grid(0))));
	}

	/** Imprime par la commande et rend la boîte monde de tous les vaisseaux créés. */
	private static AABB printed(GameTestHelper helper, Scene scene, Probe player, BlueprintData source, String arguments) {
		BlueprintData data = BlueprintPrintGameTests.uploaded(helper, scene, player.getUUID(), source);
		BlueprintPrintGameTests.hold(player, BlueprintPrintGameTests.written(data));
		Set<UUID> before = BlueprintPrintGameTests.ships(helper.getLevel());
		helper.assertValueEqual(BlueprintPrintGameTests.run(player.createCommandSourceStack(), COMMAND + arguments), 1,
			"impression : " + BlueprintPrintGameTests.describe(player.messages));
		List<ShipEntity> fresh = BlueprintPrintGameTests.created(helper.getLevel(), before);
		helper.assertValueEqual(fresh.size(), 2, "vaisseau et son bras");
		return fresh.stream().map(ShipEntity::getWorldBounds).reduce(AABB::minmax).orElseThrow();
	}

	/** Limite de vaisseaux : la machine et ses trois parties comptent pour un ; à la limite, tout est refusé. */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 40)
	public void machineCountsForOneShip(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("quota", GameType.CREATIVE, new BlockPos(1, 1, 1), false);
		UUID id = player.getUUID();
		discardLater(helper, id);
		scene.onClose(() -> {
			TestHooks.setShipLimitMeta(id, null);
			ShipLimits.forget(helper.getLevel().getServer(), id);
		});
		BlueprintData plan = PartSite.chain(0, JointKind.ROTOR, JointKind.PISTON, JointKind.HINGE);
		scene.once(() -> {
			TestHooks.setShipLimitMeta(id, "1");
			BlueprintPrinter.Request request = new BlueprintPrinter.Request(id, player.getScoreboardName(), null, "test", true);
			BlueprintPrinter.Result first = BlueprintPrinter.print(helper.getLevel(), plan, at(helper, new BlockPos(2, 6, 2), AxisRotation.IDENTITY), request);
			helper.assertTrue(first instanceof BlueprintPrinter.Result.Printed printed && printed.parts().size() == 3, "sous la limite : " + first);
			helper.assertValueEqual(ShipLimits.count(helper.getLevel().getServer(), id).total(), 1, "la machine compte pour un");
			World before = World.of(helper);
			BlueprintPrinter.Result second = BlueprintPrinter.print(helper.getLevel(), plan, at(helper, new BlockPos(14, 6, 2), AxisRotation.IDENTITY),
				request);
			helper.assertTrue(second instanceof BlueprintPrinter.Result.Refused refused && refused.reason() == BlueprintPrinter.Reason.SHIP_LIMIT,
				"à la limite : " + second);
			before.assertUnchanged(helper, "à la limite");
			helper.assertValueEqual(ShipLimits.count(helper.getLevel().getServer(), id).total(), 1, "toujours un");
		});
	}

	/** Copie protégée du marché : le plan à parties reste interdit d'impression, même à un opérateur. */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 20)
	public void protectedCopyWithPartsIsRefused(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = scene.player("marche", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
			BlueprintData source = BlueprintPrintGameTests.uploaded(helper, scene, player.getUUID(), PartSite.chain(0, JointKind.ROTOR));
			BlueprintPrintGameTests.hold(player, protectedCopy(helper, scene, player, source));
			World before = World.of(helper);
			helper.assertValueEqual(BlueprintPrintGameTests.run(player.createCommandSourceStack(),
				COMMAND + " hand " + BlueprintPrintGameTests.at(helper.absolutePos(new BlockPos(16, 6, 16)))), 0, "copie protégée");
			BlueprintPrintGameTests.assertTold(helper, player, PRINT + "protected", "copie protégée");
			before.assertUnchanged(helper, "copie protégée");
		});
	}

	/** Copie du plan comme la vend l'hôtel des ventes, retirée du registre à la fin du test. */
	private static ItemStack protectedCopy(GameTestHelper helper, Scene scene, Probe player, BlueprintData source) {
		MinecraftServer server = helper.getLevel().getServer();
		BlueprintMarketApi.Protection protection = BlueprintMarketApi.protect(server, BlueprintPrintGameTests.written(source), player.getUUID());
		if (!(protection instanceof BlueprintMarketApi.Protection.Done done)) {
			throw helper.assertionException(Component.literal("copie protégée : " + protection));
		}
		scene.onClose(() -> ProtectedBlueprints.store(server).remove(done.copy().id()));
		return done.stack();
	}

	// --- Refus --------------------------------------------------------------------------------------------------------

	/** Tailles et limites, jugées sur tout le plan : rien n'apparaît, pas même la grille principale qui, seule, passerait. */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 20)
	public void sizesOfAllPartsAreChecked(GameTestHelper helper) {
		BlueprintData chain = PartSite.chain(0, JointKind.ROTOR, JointKind.PISTON);
		BlueprintData heavy = withArm(BlockPos.ZERO, arm -> TopologyTests.box(arm, new BlockPos(0, 1, 0), new BlockPos(2, 4, 2), TopologyTests.armor()));
		int planMax = BlueprintSettings.MAX_BLOCKS.get();
		int shipMax = ShipSettings.MAX_BLOCKS.get();
		int jointMax = JointSettings.maxJointsPerCluster;
		try {
			BlueprintSettings.MAX_BLOCKS.set(chain.totalBlockCount() - 1);
			assertRefused(helper, chain, BlueprintPrinter.Reason.UNUSABLE, "unusable");
			BlueprintSettings.MAX_BLOCKS.set(planMax);
			ShipSettings.MAX_BLOCKS.set(heavy.grid(1).blockCount() - 1);
			helper.assertTrue(ShipSettings.fitsShipLimit(heavy.blockCount()), "préparation : le pont seul passerait");
			assertRefused(helper, heavy, BlueprintPrinter.Reason.TOO_LARGE, "too_large_part");
			ShipSettings.MAX_BLOCKS.set(shipMax);
			JointSettings.maxJointsPerCluster = 1;
			assertRefused(helper, chain, BlueprintPrinter.Reason.TOO_MANY_JOINTS, "too_many_joints");
		} finally {
			BlueprintSettings.MAX_BLOCKS.set(planMax);
			ShipSettings.MAX_BLOCKS.set(shipMax);
			JointSettings.maxJointsPerCluster = jointMax;
		}
		// Deux équerres de 52 × 53 × 52 cases avec leur tête : 286 624 en tout pour 262 144 permises.
		Consumer<ShipBlockStorage> corner = arm -> {
			for (int i = 0; i < 52; i++) {
				arm.setBlockState(new BlockPos(i, 1, 0), TopologyTests.armor());
				arm.setBlockState(new BlockPos(0, 1 + i, 0), TopologyTests.armor());
				arm.setBlockState(new BlockPos(0, 1, i), TopologyTests.armor());
			}
		};
		assertRefused(helper, withArms(BlockPos.ZERO, corner, PartSite.BASE, PartSite.BASE.west()), BlueprintPrinter.Reason.TOO_SPREAD, "too_spread_parts");
		helper.succeed();
	}

	/** Blocs d'une partie : en deux morceaux, non tournable, interdit à bord, abîmé, ou dans la machine une fois au repos. */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 20)
	public void blocksOfAllPartsAreChecked(GameTestHelper helper) {
		assertRefused(helper, withArm(BlockPos.ZERO, arm -> arm.setBlockState(new BlockPos(0, 2, 0), TopologyTests.armor())),
			BlueprintPrinter.Reason.NOT_CONNECTED, "not_connected_part");
		assertRefused(helper, withArm(BlockPos.ZERO, arm -> arm.setBlockState(new BlockPos(0, 1, 0), Blocks.CHEST.defaultBlockState())),
			BlueprintPrinter.Reason.NOT_EMBEDDABLE, "not_embeddable");
		BlockState door = ModBlocks.SLIDING_DOOR.defaultBlockState();
		assertRefused(helper, withArm(BlockPos.ZERO, arm -> arm.setBlockState(new BlockPos(0, 1, 0), door.setValue(SlidingDoorBlock.HALF, DoorHalf.UPPER))),
			BlueprintPrinter.Reason.BROKEN, "broken");
		BlueprintData doored = withArm(BlockPos.ZERO, arm -> {
			arm.setBlockState(new BlockPos(0, 1, 0), door.setValue(SlidingDoorBlock.HALF, DoorHalf.LOWER));
			arm.setBlockState(new BlockPos(0, 2, 0), door.setValue(SlidingDoorBlock.HALF, DoorHalf.UPPER));
		});
		AxisRotation tilted = AxisRotation.ALL.stream().filter(rotation -> rotation.apply(Direction.UP) == Direction.EAST).findFirst().orElseThrow();
		assertRefused(helper, doored, at(helper, CORNER, tilted), request(UUID.randomUUID()), BlueprintPrinter.Reason.UNROTATABLE, "unrotatable");
		UUID owner = UUID.randomUUID();
		assertPrinted(helper, doored, at(helper, CORNER, AxisRotation.IDENTITY), print(helper, doored, at(helper, CORNER, AxisRotation.IDENTITY), owner), owner,
			"témoin : la même porte debout");
		owned(helper.getLevel(), owner).forEach(ShipEntity::discard);

		// Bras bâti plus bas que sa tête : au repos, son pied est dans le pont.
		BlueprintData folded = withArm(new BlockPos(1, 2, 0), arm -> TopologyTests.box(arm, BlockPos.ZERO, new BlockPos(0, 2, 0), TopologyTests.armor()));
		helper.assertTrue(folded.overlapsAtRest(), "préparation : chevauchement au repos");
		assertRefused(helper, folded, BlueprintPrinter.Reason.OVERLAPPING_PARTS, "overlapping_parts");
		helper.succeed();
	}

	/**
	 * Place de chaque partie : pierre dans un creux de la boîte d'un bras, vaisseau contre son bout, hors du monde, chunk pas chargé, zone protégée.
	 * Une pierre hors de toute boîte ne gêne pas et reste là.
	 */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 20)
	public void roomForAllPartsIsChecked(GameTestHelper helper) {
		BlueprintPrintGameTests.listenProtection();
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			BlueprintData plan = PartSite.chain(0, JointKind.ROTOR);
			BlueprintPrinter.Placement placement = at(helper, CORNER, AxisRotation.IDENTITY);
			BlockPos hollow = CORNER.offset(PartSite.atRest(1, PartSite.SIDE));
			helper.setBlock(hollow, Blocks.STONE);
			assertRefused(helper, plan, BlueprintPrinter.Reason.BLOCKED_BLOCK, "blocked_block");
			helper.setBlock(hollow, Blocks.AIR);

			ShipBlockStorage block = new ShipBlockStorage();
			block.setBlockState(BlockPos.ZERO, TopologyTests.armor());
			ShipEntity intruder = scene.keep(TopologyTests.spawn(helper, block, CORNER.offset(PartSite.atRest(1, PartSite.TIP))));
			assertRefused(helper, plan, BlueprintPrinter.Reason.BLOCKED_SHIP, "blocked_ship");
			intruder.discard();

			BlockPos top = new BlockPos(placement.min().getX(), level.getMaxY() - 1, placement.min().getZ());
			assertRefused(helper, plan, new BlueprintPrinter.Placement(top, AxisRotation.IDENTITY), request(UUID.randomUUID()),
				BlueprintPrinter.Reason.OUTSIDE_WORLD, "outside_world");

			int away = 16;
			while (away < 2_000 && LevelOccupancyProbe.chunksReady(level, new AABB(placement.min().offset(3, 0, away)))) {
				away += 16;
			}
			helper.assertTrue(away < 2_000, "préparation : un chunk pas chargé au sud");
			assertRefused(helper, withBoom(away + 16), BlueprintPrinter.Reason.NOT_LOADED, "not_loaded");

			Probe player = scene.player("zone", GameType.CREATIVE, new BlockPos(1, 1, 1), false);
			BlueprintPrinter.Request ordinary = new BlueprintPrinter.Request(player.getUUID(), player.getScoreboardName(), player, "test", false);
			assertRefused(helper, withBoom(200), placement, ordinary, BlueprintPrinter.Reason.TOO_FAR, "too_far");
			BlueprintPrintGameTests.DENY_BREAK_AT.put(player.getUUID(), placement.min().offset(PartSite.atRest(1, PartSite.TIP)));
			scene.onClose(() -> BlueprintPrintGameTests.DENY_BREAK_AT.remove(player.getUUID()));
			assertRefused(helper, plan, placement, ordinary, BlueprintPrinter.Reason.PROTECTED_AREA, "protected_area");

			BlockPos beside = CORNER.offset(0, 2, 0);
			helper.setBlock(beside, Blocks.STONE);
			UUID owner = UUID.randomUUID();
			assertPrinted(helper, plan, placement, print(helper, plan, placement, owner), owner, "pierre au-dessus du pont, hors des boîtes");
			helper.assertBlockPresent(Blocks.STONE, beside);
			helper.setBlock(beside, Blocks.AIR);
		});
	}

	/** Dans l'espace, un bras qui entre dans la marge de la Terre fait refuser la machine ; son pont, seul, passerait. */
	@GameTest(environment = "spacecraft-test:earth_clearance", maxTicks = 600)
	public void partNearEarthIsRefused(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		// À 23 blocs à l'est et 44 au nord de la Terre de test ; la barre de 40 blocs va vers elle.
		BlueprintPrinter.Placement placement = new BlueprintPrinter.Placement(new BlockPos(640, 120, -663), AxisRotation.IDENTITY);
		BlueprintData boom = withBoom(40);
		AABB ready = new AABB(640, 120, -663, 646, 124, -658);
		UUID owner = UUID.randomUUID();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(LevelOccupancyProbe.chunksReady(end, ready), "chunks pas encore prêts"))
			.thenExecute(() -> {
				Set<UUID> before = BlueprintPrintGameTests.ships(end);
				BlueprintPrinter.Result result = BlueprintPrinter.print(end, boom, placement, request(owner));
				helper.assertTrue(result instanceof BlueprintPrinter.Result.Refused refused && refused.reason() == BlueprintPrinter.Reason.NEAR_EARTH,
					"bras vers la Terre : " + result);
				BlueprintPrintGameTests.assertNoneCreated(helper, end, before, "bras vers la Terre");
				BlueprintPrinter.Result alone = BlueprintPrinter.print(end, boom.withParts(List.of()), placement, request(owner));
				owned(end, owner).forEach(ShipEntity::discard);
				helper.assertTrue(alone instanceof BlueprintPrinter.Result.Printed, "témoin, sans le bras : " + alone);
			})
			.thenSucceed();
	}

	// --- Échec au milieu ----------------------------------------------------------------------------------------------

	/** Appelé à l'ajout d'un vaisseau au niveau, le temps d'une impression ; null : rien. */
	private static @Nullable Consumer<ShipEntity> onShipAdded;
	private static boolean listening;

	/** {@code body} exécuté pendant que {@code listener} voit chaque vaisseau ajouté, comme un autre mod. */
	private static <T> T watching(Consumer<ShipEntity> listener, Supplier<T> body) {
		if (!listening) {
			listening = true;
			ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
				if (onShipAdded != null && entity instanceof ShipEntity ship) {
					onShipAdded.accept(ship);
				}
			});
		}
		onShipAdded = listener;
		try {
			return body.get();
		} finally {
			onShipAdded = null;
		}
	}

	/**
	 * Création qui échoue au milieu d'une chaîne de trois, vaisseau et premières parties déjà là : articulation refusée à la dernière partie, puis
	 * exception d'un autre mod à l'ajout de chacun des quatre vaisseaux. Tout est retiré à chaque fois, et la place est libre : la même machine s'y
	 * imprime ensuite.
	 */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 20)
	public void nothingStaysAfterAFailureHalfway(GameTestHelper helper) {
		BlueprintData plan = PartSite.chain(0, JointKind.ROTOR, JointKind.PISTON, JointKind.HINGE);
		BlueprintPrinter.Placement placement = at(helper, CORNER, AxisRotation.IDENTITY);
		UUID owner = UUID.randomUUID();
		discardLater(helper, owner);
		World before = World.of(helper);
		int limit = JointSettings.maxJointsPerCluster;
		int[] added = {0};
		BlueprintPrinter.Result result;
		try {
			result = watching(ship -> {
				if (++added[0] == 3) {
					JointSettings.maxJointsPerCluster = 2;
				}
			}, () -> BlueprintPrinter.print(helper.getLevel(), plan, placement, request(owner)));
		} finally {
			JointSettings.maxJointsPerCluster = limit;
		}
		helper.assertValueEqual(added[0], 3, "préparation : le vaisseau et deux parties étaient là");
		helper.assertTrue(result instanceof BlueprintPrinter.Result.Refused refused && refused.reason() == BlueprintPrinter.Reason.FAILED
			&& TestPlayers.hasKey(refused.message(), PRINT + "part_failed"), "dernière partie refusée : " + result);
		before.assertUnchanged(helper, "dernière partie refusée");

		for (int failing = 1; failing <= 4; failing++) {
			int last = failing;
			added[0] = 0;
			boolean thrown = false;
			try {
				watching(ship -> {
					if (++added[0] == last) {
						throw new IllegalStateException("échec simulé");
					}
				}, () -> BlueprintPrinter.print(helper.getLevel(), plan, placement, request(owner)));
			} catch (IllegalStateException e) {
				thrown = true;
			}
			helper.assertTrue(thrown, "préparation : exception au vaisseau " + failing);
			before.assertUnchanged(helper, "exception au vaisseau " + failing);
		}
		assertPrinted(helper, plan, placement, print(helper, plan, placement, owner), owner, "au même endroit, sans échec");
		helper.succeed();
	}

	// --- Plans sans partie ----------------------------------------------------------------------------------------------

	/**
	 * Vieux fichier, d'avant les parties mobiles : imprimé comme avant, la boîte de ses blocs à l'endroit demandé et sa base de piston garnie d'une
	 * tête nue. Un plan réécrit par une version qui ne connaît pas les parties s'imprime de même.
	 */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 20)
	public void oldPlansPrintAsBefore(GameTestHelper helper) {
		CompoundTag file = SizedBlockGameTests.sample("anciens_blocs_plan.nbt");
		helper.assertFalse(file.contains("parts"), "préparation : fichier sans parties");
		BlueprintData old = BlueprintData.CODEC.parse(NbtOps.INSTANCE, file).getOrThrow();
		CompoundTag rewritten = (CompoundTag) BlueprintData.CODEC.encodeStart(NbtOps.INSTANCE, PartSite.chain(0, JointKind.ROTOR)).getOrThrow();
		helper.assertTrue(rewritten.contains("parts"), "préparation : plan à parties");
		rewritten.remove("parts");
		BlueprintData stripped = BlueprintData.CODEC.parse(NbtOps.INSTANCE, rewritten).getOrThrow();
		int x = 2;
		for (BlueprintData plan : List.of(old, stripped)) {
			for (Rotation yaw : List.of(Rotation.NONE, Rotation.CLOCKWISE_90)) {
				UUID owner = UUID.randomUUID();
				BlueprintPrinter.Placement placement = at(helper, new BlockPos(x, 6, 2), BlueprintPrinter.yaw(yaw));
				BlueprintPrinter.Result.Printed printed = print(helper, plan, placement, owner);
				String what = "plan de " + plan.blockCount() + " blocs, " + yaw;
				helper.assertTrue(printed.parts().isEmpty() && printed.heads() == 1 && printed.headsMissing() == 0, what + " : une tête nue");
				assertPrinted(helper, plan, placement, printed, owner, what);
				helper.assertValueEqual(printed.box(), BlueprintPrinter.worldBox(plan.bounds(), placement), what + " : boîte des blocs");
				helper.assertValueEqual(printed.ship().getSeedOrigin(), placement.min(), what + " : coin demandé");
				owned(helper.getLevel(), owner).forEach(ShipEntity::discard);
			}
		}
		helper.succeed();
	}

	// --- Coût ---------------------------------------------------------------------------------------------------------

	/** Impressions mesurées pour chaque plan, après la première. */
	private static final int COST_ROUNDS = 9;

	/**
	 * Impression d'une machine de 32 bras (le plus permis) à côté d'un plan sans partie du même nombre de blocs, dans les chunks du test : contrôles,
	 * zones protégées, création, block entities et contenus encodés, comme {@code printCost} et dans ses bornes ({@code [ShipPerf] impression à
	 * parties}). Une petite machine est imprimée d'abord : la mise en route du serveur, que {@code printCost} juge déjà, fausserait la comparaison.
	 */
	@GameTest(environment = TopologyTests.SHIP_PERF, structure = ROOMY, maxTicks = 200)
	public void partsPrintCost(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("banc", GameType.CREATIVE, new BlockPos(0, 1, 0), true);
		discardLater(helper, player.getUUID());
		BlockState rotor = PartSite.base(JointKind.ROTOR, 0);
		ShipBlockStorage deck = new ShipBlockStorage();
		TopologyTests.box(deck, BlockPos.ZERO, new BlockPos(31, 0, 31), TopologyTests.armor());
		ShipBlockStorage arm = new ShipBlockStorage();
		arm.setBlockState(new BlockPos(1, 0, 1), PartSite.head(JointKind.ROTOR, rotor));
		TopologyTests.box(arm, new BlockPos(0, 1, 0), new BlockPos(2, 10, 2), TopologyTests.armor());
		List<BlueprintPart> parts = new ArrayList<>();
		for (int i = 0; i < 32; i++) {
			BlockPos cell = new BlockPos(1 + 4 * (i % 8), 1, 2 + 8 * (i / 8));
			deck.setBlockState(cell, rotor);
			parts.add(new BlueprintPart(0, cell, new BlockPos(1, 0, 1), 0.0, PartSite.capture(arm).grid(0)));
		}
		BlueprintData machine = PartSite.capture(deck).withParts(parts);
		ShipBlockStorage solid = new ShipBlockStorage();
		for (int i = 0; i < machine.totalBlockCount(); i++) {
			solid.setBlockState(new BlockPos(i % 32, i / (32 * 32), i / 32 % 32), TopologyTests.armor());
		}
		BlueprintData single = PartSite.capture(solid);
		BlueprintPrinter.Request request = new BlueprintPrinter.Request(player.getUUID(), player.getScoreboardName(), player, "banc", true);
		BlueprintPrinter.Placement placement = at(helper, new BlockPos(0, 8, 0), AxisRotation.IDENTITY);
		helper.runAfterDelay(20, scene.guard(() -> {
			helper.assertValueEqual(single.totalBlockCount(), machine.totalBlockCount(), "même nombre de blocs");
			double cold = printMillis(helper, PartSite.chain(0, JointKind.ROTOR), placement, request);
			double[][] millis = new double[2][COST_ROUNDS + 1];
			for (int round = 0; round <= COST_ROUNDS; round++) {
				long budget = round == 0 ? BlueprintPrintGameTests.PRINT_COLD_BUDGET_MS : BlueprintPrintGameTests.PRINT_WARM_BUDGET_MS;
				for (BlueprintData plan : List.of(single, machine)) {
					double took = printMillis(helper, plan, placement, request);
					millis[plan == machine ? 1 : 0][round] = took;
					helper.assertTrue(took < budget, "impression de " + plan.totalBlockCount() + " blocs et " + plan.parts().size() + " parties, tour "
						+ round + " : " + took + " ms");
				}
			}
			SpaceCraft.LOGGER.info("[ShipPerf] impression à parties : {}", String.format(Locale.ROOT,
				"petite machine d'abord : %.1f ms ; %d blocs ; premier tour %.1f ms sans partie, %.1f ms avec 32 ; ensuite, médiane de %d : %.1f ms, %.1f ms",
				cold, machine.totalBlockCount(), millis[0][0], millis[1][0], COST_ROUNDS, median(millis[0]), median(millis[1])));
			scene.close();
			helper.succeed();
		}));
	}

	/** Durée d'une impression, block entities chargées et contenus encodés ; les vaisseaux sont retirés ensuite. */
	private static double printMillis(GameTestHelper helper, BlueprintData plan, BlueprintPrinter.Placement placement, BlueprintPrinter.Request request) {
		long start = System.nanoTime();
		BlueprintPrinter.Result result = BlueprintPrinter.print(helper.getLevel(), plan, placement, request);
		if (!(result instanceof BlueprintPrinter.Result.Printed printed)) {
			throw helper.assertionException(Component.literal("impression du banc refusée : " + result));
		}
		for (int index = 0; index <= printed.parts().size(); index++) {
			ShipEntity ship = grid(printed, index);
			ship.blockEntityHost().ensureLoaded();
			ShipContentsPayload.of(ship.getId(), ship.getStorage(), ship.getSeedOrigin()).encodedSize();
		}
		double took = (System.nanoTime() - start) / 1.0e6;
		helper.assertValueEqual(printed.parts().size(), plan.parts().size(), "parties du banc");
		owned(helper.getLevel(), request.owner()).forEach(ShipEntity::discard);
		return took;
	}

	/** Médiane des tours qui suivent le premier. */
	private static double median(double[] millis) {
		double[] warm = Arrays.copyOfRange(millis, 1, millis.length);
		Arrays.sort(warm);
		return warm[warm.length / 2];
	}
}
