package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintCapture;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintPart;
import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.blueprint.ProjectionLayers.Mode;
import com.spacecraft.blueprint.ProjectionLayersService;
import com.spacecraft.blueprint.ProjectionLayersService.Answer;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectionSync;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.blueprint.ProjectorIndex;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointBase;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.content.item.WelderItem;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.network.payload.BlueprintContentsPayload;
import com.spacecraft.network.payload.ProjectionLayersRequestPayload;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.ShipSplitter;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.survival.SuitService;
import com.spacecraft.test.PartSite.Drone;
import com.spacecraft.test.PartSite.Work;
import com.spacecraft.test.TestPlayers.Probe;
import com.spacecraft.tools.ShipToolBlockEntity;
import com.spacecraft.tools.ShipToolSettings;
import com.spacecraft.tools.ShipToolStatus;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Parties mobiles projetées et construites (P9_DESIGN §9.12) : ce que portent rotors, charnières, pistons et leurs chaînes se montre dès que
 * la tête est là, dans ses axes, et se soude à la main comme à la soudeuse de vaisseau, au sol et à bord, articulation en mouvement. Coût
 * exact ; place prise, droits et couches ; tête meulée, détachée, déchargée, partie dans une autre dimension ; ce que reçoivent les clients.
 */
public class ProjectedPartsGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String TALL = "spacecraft-test:empty_48x24x8";
	private static final String ROOMY = "spacecraft-test:empty_32x24x32";
	private static final String SHIP_DENIED = "message.spacecraft.ship.owned_by";
	private static final UUID OWNER = ShipToolGameTests.TOOL_OWNER;

	// --- Aides ------------------------------------------------------------------------------------------------------

	/** Partie finie : tout est là, complet, sans conflit ni bloc en trop, et peint comme le plan. */
	private static void assertBuilt(GameTestHelper helper, PartSite site, int index, String what) {
		ProjectionCompare.Report report = site.compare(index);
		helper.assertTrue(report.complete() && report.built() == report.total() && report.extras() == 0, what + " : partie " + index + ", " + report);
		ProjectorIndex.Entry entry = site.part(index);
		entry.projection().forEachCell((cell, content) -> {
			helper.assertTrue(BuildStage.isComplete(entry.ship().getBlockState(cell)) && entry.ship().getConstructionState(cell) == null,
				what + " : case inachevée " + cell.toShortString());
			helper.assertValueEqual(entry.ship().getStorage().getPaint(cell), content.head() ? 0 : entry.projection().paintAt(cell),
				what + " : peinture de " + cell.toShortString());
		});
	}

	/**
	 * Chaque case du dernier bras, tête à zéro, est là où le plan la met au repos, et ses blocs orientés aussi : positions et axes calculés
	 * dans la grille du projecteur, sans passer par le placement de la partie.
	 */
	private static void assertAtRest(GameTestHelper helper, PartSite site, int index, String what) {
		ProjectorIndex.Entry entry = site.part(index);
		ProjectedPlan main = site.projector.projection();
		site.plan.grid(index).forEachBlock((x, y, z, planned) -> {
			BlockPos cell = new BlockPos(x, y, z);
			BlockPos there = site.cell(index, cell);
			Vec3 expected = site.world(Vec3.atCenterOf(main.transform().toGrid(PartSite.atRest(index, cell))));
			Vec3 actual = entry.ship().getTransform().toWorld(Vec3.atCenterOf(there));
			helper.assertTrue(expected.distanceTo(actual) < 1.0e-5, what + " : case " + cell.toShortString() + " à " + expected.distanceTo(actual));
			if (cell.equals(PartSite.HEAD) || !planned.hasProperty(SEBlock.FACING)) {
				return;
			}
			BlockState wanted = main.project(planned);
			BlockState turned = entry.projection().project(planned);
			assertSameDirection(helper, site, SEBlock.facing(wanted), entry, SEBlock.facing(turned), what + " : avant");
			assertSameDirection(helper, site, FacingRollBlock.orientation(wanted).up(), entry, FacingRollBlock.orientation(turned).up(), what + " : haut");
		});
	}

	private static void assertSameDirection(GameTestHelper helper, PartSite site, Direction wanted, ProjectorIndex.Entry entry, Direction turned,
			String what) {
		Vec3 expected = site.ship == null ? wanted.getUnitVec3() : site.ship.getTransform().toWorldDir(wanted.getUnitVec3());
		Vec3 actual = entry.ship().getTransform().toWorldDir(turned.getUnitVec3());
		helper.assertTrue(expected.distanceTo(actual) < 1.0e-6, what + " : " + expected + " attendu, " + actual);
	}

	private static void discardLater(GameTestHelper helper, ShipEntity ship) {
		TestCleanups.always(helper, ship::discard);
	}

	private static void drive(JointBaseBlockEntity base, double velocity, double target) {
		base.setVelocity(velocity);
		base.setTarget(target);
	}

	private static void assertReached(GameTestHelper helper, JointBaseBlockEntity base) {
		helper.assertTrue(Math.abs(base.value() - base.target()) < 1.0e-9 && base.rate() == 0.0,
			base.kind() + " à " + base.value() + " pour " + base.target() + " (" + base.status() + ")");
	}

	// --- Où, dans quels axes, et à quel prix ------------------------------------------------------------------------

	/** À bord d'un vaisseau penché : 24 rotations de projecteur × trois articulations, le bras est à sa place et les deux soudeuses le font. */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 300)
	public void everyRotationIsBuiltAboard(GameTestHelper helper) {
		everyRotation(helper, true);
	}

	/** La même chose au sol. */
	@GameTest(environment = NO_GRAVITY, structure = ROOMY, maxTicks = 300)
	public void everyRotationIsBuiltOnTheGround(GameTestHelper helper) {
		everyRotation(helper, false);
	}

	private static void everyRotation(GameTestHelper helper, boolean aboard) {
		Probe player = PartSite.welder(helper, "tours");
		Drone drone = Drone.create(helper, OWNER, new BlockPos(2, 2, 2));
		int count = JointKind.values().length * AxisRotation.ALL.size();
		for (int i = 0; i < count; i++) {
			JointKind kind = JointKind.values()[i % JointKind.values().length];
			int rotation = i / JointKind.values().length;
			// Au sol, la grille d'un bloc remplacé aussitôt n'est refaite qu'après un délai : huit places, chacune reprise bien plus tard.
			BlockPos center = new BlockPos((i & 1) == 0 ? 8 : 24, (i & 2) == 0 ? 6 : 18, (i & 4) == 0 ? 8 : 24);
			helper.runAfterDelay(1 + i * EVERY, () -> buildAtRest(helper, aboard, kind, rotation, center, player, drone));
		}
		helper.runAfterDelay(1 + count * EVERY, helper::succeed);
	}

	/** Ticks entre deux machines de {@link #everyRotation}. */
	private static final int EVERY = 3;

	private static void buildAtRest(GameTestHelper helper, boolean aboard, JointKind kind, int rotation, BlockPos center, Probe player,
			Drone drone) {
		String what = kind + ", rotation " + rotation;
		BlueprintData plan = PartSite.chain(rotation % 4, kind);
		PartSite site = aboard ? PartSite.aboard(helper, plan, rotation, center) : PartSite.ground(helper, plan, rotation, center);
		if (aboard) {
			site.ship.setPose(site.ship.getTransform().position(), new Quaterniond().rotateXYZ(0.2, 0.3, 0.1));
		}
		site.tick();
		helper.assertTrue(site.projector.isProjecting() && site.find(1) == null, what + " : la partie attend sa tête");
		ProjectionCompare.Report before = site.projector.refreshReport();
		helper.assertTrue(before.waitingParts() == 1 && before.waiting() == 3 && before.total() == plan.totalBlockCount() && !before.complete(),
			what + " : en attente, " + before);

		ShipEntity head = site.addHead(1);
		assertAtRest(helper, site, 1, what);
		helper.assertValueEqual(site.projector.refreshReport().waitingParts(), 0, what + " : plus d'attente");
		Map<Item, Integer> units = PartSite.cost(ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.PROJECTOR);
		for (boolean byHand : new boolean[] {true, false}) {
			String who = what + (byHand ? ", à la main" : ", soudeuse de vaisseau");
			if (byHand) {
				PartSite.give(player, units);
			} else {
				drone.fill(units);
			}
			Work work;
			for (int ticks = 0; (work = site.next()) != null; ticks++) {
				helper.assertTrue(ticks < 600, who + " : la case " + work.cell().toShortString() + " n'avance plus, " + drone.tool().status());
				if (byHand) {
					PartSite.weld(player, work);
				} else {
					drone.weld(work);
				}
			}
			assertBuilt(helper, site, 1, who);
			helper.assertValueEqual(byHand ? PartSite.left(player, units) : drone.left(), 0, who + " : composants de trop");
			if (byHand) {
				head.setBlockState(site.cell(1, PartSite.TIP), Blocks.AIR.defaultBlockState());
				head.setBlockState(site.cell(1, PartSite.FRONT), Blocks.AIR.defaultBlockState());
			}
		}
		site.close();
	}

	// --- En mouvement -----------------------------------------------------------------------------------------------

	/** Met en route l'articulation de la partie {@code index} : le rotor tourne sans fin, les autres vont à mi-course. */
	private static void setInMotion(JointBaseBlockEntity base) {
		switch (base.kind()) {
			case ROTOR -> base.setVelocity(1.0);
			case HINGE -> drive(base, 0.2, 0.5);
			case PISTON -> drive(base, 0.3, 1.0);
		}
	}

	/** Bases finies et sans tête. */
	private static List<JointBaseBlockEntity> basesWithoutHead(PartSite site) {
		List<JointBaseBlockEntity> bases = new ArrayList<>();
		for (int index = 1; index <= site.plan.parts().size(); index++) {
			BlueprintPart part = site.plan.parts().get(index - 1);
			if (part.parent() != 0) {
				BlockState state = site.find(part.parent()) == null ? Blocks.AIR.defaultBlockState() : site.state(part.parent(), part.base());
				if (!(state.getBlock() instanceof JointBase) || !BuildStage.isComplete(state)) {
					continue;
				}
			}
			JointBaseBlockEntity base = site.base(index);
			if (!base.hasHead()) {
				bases.add(base);
			}
		}
		return bases;
	}

	private static void assertFinished(GameTestHelper helper, PartSite site) {
		ProjectionCompare.Report report = site.projector.refreshReport();
		helper.assertTrue(report.complete() && report.total() == site.plan.totalBlockCount() && report.waitingParts() == 0, "reste à faire : " + report);
	}

	/**
	 * Vaisseau en vol, rotor, piston puis charnière l'un sur l'autre, chacun mis en route dès que sa tête est là : un joueur ajoute les têtes
	 * (« Ajouter la tête ») et soude tout en suivant le bras. La machine finie, recapturée, est le plan ; il ne lui reste aucun composant.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 900)
	public void handWelderFollowsAMovingChain(GameTestHelper helper) {
		BlueprintData plan = PartSite.chain(1, JointKind.ROTOR, JointKind.PISTON, JointKind.HINGE);
		PartSite site = PartSite.aboard(helper, plan, 0, new BlockPos(3, 4, 2));
		site.ship.setVelocity(new Vector3d(0.4, 0.0, 0.0));
		double start = site.ship.getX();
		Probe player = PartSite.welder(helper, "chaine");
		Map<Item, Integer> units = PartSite.cost(plan);
		PartSite.give(player, units);
		helper.assertValueEqual(PartSite.left(player, units), PartSite.total(units), "préparation : le compte y est");
		boolean[] finished = new boolean[1];
		helper.onEachTick(() -> {
			if (finished[0] || !site.projector.isProjecting()) {
				return;
			}
			for (JointBaseBlockEntity base : basesWithoutHead(site)) {
				base.setAutoHead(false);
				helper.assertValueEqual(JointHeads.attachOrAdd(base, base.gridContext(), player), JointHeads.Result.SPAWNED, "tête ajoutée : " + base.kind());
				setInMotion(base);
			}
			for (int i = 0; i < 4 && site.next() instanceof Work work; i++) {
				PartSite.weld(player, work);
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> assertFinished(helper, site))
			.thenExecute(() -> {
				finished[0] = true;
				for (int index = 1; index <= 3; index++) {
					assertBuilt(helper, site, index, "chaîne");
				}
				helper.assertValueEqual(PartSite.left(player, units), 0, "composants de trop");
				helper.assertTrue(site.base(1).value() > 2.0, "le rotor a tourné pendant la soudure : " + site.base(1).value());
				helper.assertTrue(site.base(2).value() > 0.5 && site.base(3).value() > 0.2, "piston et charnière aussi");
				helper.assertTrue(site.ship.getX() - start > 1.0, "en vol : " + (site.ship.getX() - start));
				BlueprintCapture.Prepared again = BlueprintCapture.prepare(player, site.ship, "Relevé");
				helper.assertTrue(again.data() != null, "relevé refusé : " + again.refusal());
				BlueprintPartCaptureGameTests.assertSameBlocks(helper, plan, again.data(), "machine relevée");
			})
			.thenSucceed();
	}

	/**
	 * Au sol, charnière, rotor puis piston : les têtes arrivent d'elles-mêmes, payées par le cargo de la première base, et une soudeuse de
	 * vaisseau qui suit le bras fait le reste. Les deux cargos sont vides à la fin.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 1200)
	public void shipWelderFollowsAMovingChain(GameTestHelper helper) {
		BlueprintData plan = PartSite.chain(0, JointKind.HINGE, JointKind.ROTOR, JointKind.PISTON);
		BlockPos projector = new BlockPos(4, 2, 3);
		PartSite site = PartSite.ground(helper, plan, 0, projector);
		BlockPos cargoPos = projector.offset(PartSite.BASE.subtract(PartSite.PROJECTOR)).east();
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 3));
		site.base(1).setAutoHead(true);
		Drone drone = Drone.create(helper, OWNER, new BlockPos(20, 10, 3));
		Map<Item, Integer> units = PartSite.cost(plan);
		units.merge(ModItems.STEEL_PLATE, -3, Integer::sum);
		drone.fill(units);
		int[] seen = {0};
		helper.onEachTick(() -> {
			for (int index = seen[0] + 1; index <= 3 && site.find(index) != null; index++) {
				seen[0] = index;
				setInMotion(site.base(index));
			}
			if (site.next() instanceof Work work) {
				drone.aim(work);
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> assertFinished(helper, site))
			.thenExecute(() -> {
				for (int index = 1; index <= 3; index++) {
					assertBuilt(helper, site, index, "chaîne");
				}
				helper.assertValueEqual(cargo.isEmpty() ? 0 : 1, 0, "une plaque par tête");
				helper.assertValueEqual(drone.left(), 0, "composants de trop dans la soudeuse");
				helper.assertTrue(site.base(2).value() > 1.0, "le rotor a tourné pendant la soudure : " + site.base(2).value());
			})
			.thenSucceed();
	}

	/** Cargos et soudeuse de vaisseau montés sur le pont, tournés vers le bras. */
	private static final BlockPos CARGO = new BlockPos(1, 1, 1);
	private static final BlockPos TOOL = new BlockPos(1, 2, 1);

	/**
	 * Trois vaisseaux en vol, un par articulation, avec leur soudeuse et un seul cargo : rien d'autre à faire que le remplir. La tête arrive,
	 * l'articulation bouge, le bras se soude quand il passe devant la soudeuse, au composant près.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 1200)
	public void machinesFinishThemselves(GameTestHelper helper) {
		List<PartSite> sites = new ArrayList<>();
		List<CargoContainerBlockEntity> cargos = new ArrayList<>();
		for (JointKind kind : JointKind.values()) {
			BlueprintData plan = PartSite.chain(0, kind);
			PartSite site = PartSite.aboard(helper, plan, 0, new BlockPos(2 + 15 * kind.ordinal(), 4, 2), storage -> {
				storage.setBlockState(CARGO, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
				storage.setBlockState(CARGO.east(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
				storage.setBlockState(TOOL, PartSite.facing(ModBlocks.SHIP_WELDER, Direction.EAST, 0));
			});
			site.ship.setOwner(OWNER, "outilleur");
			site.ship.setVelocity(new Vector3d(0.15, 0.0, 0.0));
			CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, site.ship, CARGO, CargoContainerBlockEntity.class);
			PartSite.fill(cargo, PartSite.cost(plan));
			TopologyTests.hosted(helper, site.ship, TOOL, ShipToolBlockEntity.class).setContinuous(true);
			site.base(1).setAutoHead(true);
			if (kind == JointKind.PISTON) {
				drive(site.base(1), 0.2, 0.3);
			} else {
				setInMotion(site.base(1));
			}
			sites.add(site);
			cargos.add(cargo);
		}
		helper.startSequence()
			.thenWaitUntil(() -> sites.forEach(site -> assertFinished(helper, site)))
			.thenExecute(() -> {
				for (int i = 0; i < sites.size(); i++) {
					PartSite site = sites.get(i);
					assertBuilt(helper, site, 1, site.base(1).kind().toString());
					helper.assertTrue(site.base(1).value() > 0.2, "en mouvement : " + site.base(1).value());
					int left = TopologyTests.count(cargos.get(i), null)
						+ TopologyTests.count(TopologyTests.hosted(helper, site.ship, CARGO.east(), CargoContainerBlockEntity.class), null)
						+ TopologyTests.count(TopologyTests.hosted(helper, site.ship, TOOL, ShipToolBlockEntity.class), null);
					helper.assertValueEqual(left, 0, site.base(1).kind() + " : composants de trop");
				}
			})
			.thenSucceed();
	}

	// --- Tête rattachée de travers ----------------------------------------------------------------------------------

	/**
	 * Bras libre de deux armures et un projecteur, dont la tête regarde le nord de son propre vaisseau, rattaché à la base de {@code site} avec un
	 * quart de tour de plus ; {@code blocks} faux : la tête seule.
	 */
	private static ShipEntity attachTurned(GameTestHelper helper, PartSite site, JointKind kind, Probe player, boolean blocks) {
		BlockPos cell = new BlockPos(2, 0, 3);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(cell, PartSite.facing(ModBlocks.jointHead(kind), Direction.NORTH, 0));
		if (blocks) {
			storage.setBlockState(cell.north(), TopologyTests.armor());
			storage.setBlockState(cell.north().east(), PartSite.facing(ModBlocks.PROJECTOR, Direction.EAST, 1));
			storage.setBlockState(cell.north().above(), TopologyTests.armor());
		}
		ShipEntity loose = TopologyTests.spawn(helper, storage, new BlockPos(30, 10, 2));
		discardLater(helper, loose);
		JointBaseBlockEntity base = site.base(1);
		Quaterniond rotation = new Quaterniond(site.ship.getTransform().rotation()).rotateY(Math.toRadians(90.0)).rotateX(Math.toRadians(90.0));
		Vec3 target = site.world(Vec3.atCenterOf(PartSite.BASE.above()));
		loose.setPose(rotation.transform(new Vector3d(loose.getCenterOfMass()).sub(cell.getX() + 0.5, cell.getY() + 0.5, cell.getZ() + 0.5))
			.add(target.x, target.y, target.z), rotation);
		helper.assertTrue(JointHeads.attachAligned(base, base.gridContext(), player), "préparation : tête libre rattachée à " + kind);
		return loose;
	}

	/**
	 * Tête rattachée avec un quart de tour. Une machine relevée ainsi puis projetée sur elle-même est finie, sans conflit ; un bloc perdu manque
	 * là où il était et se ressoude. Une tête nue ainsi rattachée reçoit le bras du plan dans les axes du plan, pas dans les siens.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 60)
	public void turnedHeadIsNoConflict(GameTestHelper helper) {
		Probe player = PartSite.welder(helper, "travers");
		helper.runAfterDelay(2, () -> {
			for (JointKind kind : List.of(JointKind.ROTOR, JointKind.PISTON)) {
				for (boolean blocks : new boolean[] {true, false}) {
					String what = kind + (blocks ? " qui porte un bras" : ", tête nue");
					PartSite site = PartSite.aboard(helper, PartSite.chain(0, kind), 0, new BlockPos(9, 8, 3));
					site.ship.setPose(site.ship.getTransform().position(), new Quaterniond().rotateXYZ(0.2, 0.3, 0.1));
					ShipEntity head = attachTurned(helper, site, kind, player, blocks);
					helper.assertTrue(Math.abs(site.base(1).value()) < 1.0e-9, "préparation : articulation à zéro, " + site.base(1).value());
					if (blocks) {
						BlueprintCapture.Prepared prepared = BlueprintCapture.prepare(player, site.ship, "Relevé");
						helper.assertTrue(prepared.data() != null && prepared.data().parts().size() == 1, "relevé : " + prepared.refusal());
						site.projector.setPlan(prepared.data());
						site.tick();
						ProjectionCompare.Report report = site.projector.refreshReport();
						helper.assertTrue(report.complete() && report.conflicts() == 0 && report.extras() == 0
							&& report.built() == prepared.data().totalBlockCount(), what + " : projetée sur elle-même, " + report);

						BlockPos lost = new BlockPos(3, 0, 2);
						helper.assertTrue(head.getBlockState(lost).is(ModBlocks.PROJECTOR), "préparation : " + head.getBlockState(lost));
						head.setBlockState(lost, Blocks.AIR.defaultBlockState());
						report = site.projector.refreshReport();
						helper.assertTrue(report.missing() == 1 && report.remaining() == 1, what + " : un seul bloc à refaire, " + report);
						Map<Item, Integer> units = PartSite.cost(ModBlocks.PROJECTOR);
						PartSite.give(player, units);
						for (int ticks = 0; ticks < 300 && site.next() instanceof Work work; ticks++) {
							helper.assertValueEqual(work.cell(), lost, what + " : case à refaire");
							PartSite.weld(player, work);
						}
						helper.assertTrue(site.projector.refreshReport().complete(), what + " : réparée, " + site.projector.report());
						helper.assertValueEqual(head.getBlockState(lost), PartSite.facing(ModBlocks.PROJECTOR, Direction.EAST, 1), what + " : même orientation");
						helper.assertValueEqual(PartSite.left(player, units), 0, what + " : composants de trop");
					} else {
						site.tick();
						helper.assertValueEqual(site.part(1).ship(), head, what + " : projeté sur cette tête");
						assertAtRest(helper, site, 1, what);
						helper.assertValueEqual(site.compare(1).conflicts(), 0, what + " : conflits");
					}
					site.close();
				}
			}
			helper.succeed();
		});
	}

	// --- Place prise ------------------------------------------------------------------------------------------------

	/** Les deux soudeuses refusent la case, le disent, et ne prennent rien. */
	private static void assertRefused(GameTestHelper helper, Work work, Probe player, Drone drone, String what) {
		Map<Item, Integer> units = PartSite.cost(ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.PROJECTOR);
		PartSite.give(player, units);
		// Un refus ne s'annonce qu'une fois tant que l'on vise la même case.
		ToolTargets.set(player, ToolTarget.NONE);
		player.overlays.clear();
		for (int i = 0; i < 3; i++) {
			PartSite.weld(player, work);
		}
		helper.assertTrue(work.ship().getBlockState(work.cell()).isAir(), what + " : posée à la main dans une place prise");
		helper.assertTrue(player.shown(ProjectionService.OBSTRUCTED), what + " : refus annoncé, " + player.overlays);
		helper.assertValueEqual(PartSite.left(player, units), PartSite.total(units), what + " : composants gardés");
		helper.assertValueEqual(SuitService.runtime(player).energy(), 1.0, what + " : énergie gardée");
		player.getInventory().clearContent();
		PartSite.equip(player);
		drone.fill(units);
		drone.weld(work);
		drone.weld(work);
		helper.assertTrue(work.ship().getBlockState(work.cell()).isAir(), what + " : posée par la soudeuse de vaisseau dans une place prise");
		helper.assertValueEqual(drone.tool().status(), ShipToolStatus.OBSTRUCTED, what + " : état de la soudeuse");
		helper.assertValueEqual(drone.left(), PartSite.total(units), what + " : composants gardés par la soudeuse");
		drone.cargo().clearContent();
		drone.ship().setPose(new Vector3d(drone.ship().getTransform().position()).add(0.0, 8.0, 0.0), new Quaterniond());
	}

	/** Soude à la main, d'un coup, tout ce qui peut l'être sur la partie 1. */
	private static void finish(GameTestHelper helper, PartSite site, Probe player, Block... blocks) {
		Map<Item, Integer> units = PartSite.cost(blocks);
		PartSite.give(player, units);
		for (int ticks = 0; site.next() instanceof Work work; ticks++) {
			helper.assertTrue(ticks < 600, "la case " + work.cell().toShortString() + " n'avance plus : " + player.overlays);
			PartSite.weld(player, work);
		}
		helper.assertValueEqual(PartSite.left(player, units), 0, "composants de trop");
	}

	/**
	 * Au sol : une pierre, puis un vaisseau, sur une case du bras ; ils partent, elle se soude. Deux pierres frôlent la case d'à côté : libre au
	 * repos (contact face à face), prise dès que le rotor tourne un peu.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void takenPlaceIsRefusedOnTheGround(GameTestHelper helper) {
		BlockPos projector = new BlockPos(9, 3, 3);
		PartSite site = PartSite.ground(helper, PartSite.chain(0, JointKind.ROTOR), 0, projector);
		Probe player = PartSite.welder(helper, "mur");
		Drone drone = Drone.create(helper, OWNER, new BlockPos(30, 10, 3));
		BlockPos front = projector.offset(PartSite.atRest(1, PartSite.FRONT).subtract(PartSite.PROJECTOR));
		BlockPos tip = projector.offset(PartSite.atRest(1, PartSite.TIP).subtract(PartSite.PROJECTOR));
		JointBaseBlockEntity base = site.base(1);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				site.addHead(1);
				helper.setBlock(front, Blocks.STONE);
				assertRefused(helper, site.work(1, PartSite.FRONT), player, drone, "dans un mur");
				helper.setBlock(front, Blocks.AIR);
				ShipBlockStorage storage = new ShipBlockStorage();
				storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
				ShipEntity other = TopologyTests.spawn(helper, storage, front);
				discardLater(helper, other);
				assertRefused(helper, site.work(1, PartSite.FRONT), player, drone, "dans un autre vaisseau");
				other.discard();
				helper.setBlock(tip.north(), Blocks.STONE);
				helper.setBlock(tip.south(), Blocks.STONE);
			})
			.thenExecuteAfter(2, () -> {
				PartSite.give(player, PartSite.cost(ModBlocks.LIGHT_ARMOR_BLOCK));
				for (int ticks = 0; ticks < 200; ticks++) {
					PartSite.weld(player, site.work(1, PartSite.FRONT));
				}
				helper.assertTrue(BuildStage.isComplete(site.state(1, PartSite.FRONT)) && site.compare(1).missing() == 1, "case d'à côté bâtie");
				drive(base, 0.5, 0.2);
			})
			.thenWaitUntil(() -> assertReached(helper, base))
			.thenExecute(() -> {
				assertRefused(helper, site.work(1, PartSite.TIP), player, drone, "contre les pierres, rotor tourné");
				base.setTarget(0.0);
			})
			.thenWaitUntil(() -> assertReached(helper, base))
			.thenExecute(() -> {
				finish(helper, site, player, ModBlocks.PROJECTOR);
				assertBuilt(helper, site, 1, "entre les pierres, rotor au repos");
			})
			.thenSucceed();
	}

	/**
	 * À bord, vaisseau penché : quatre poteaux à deux blocs de la charnière. Pliée à 72°, la tête passe, mais le bras entrerait dans un poteau du
	 * vaisseau qui la porte ; redressée, il se soude.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void takenPlaceIsRefusedInItsOwnBase(GameTestHelper helper) {
		PartSite site = PartSite.aboard(helper, PartSite.chain(0, JointKind.HINGE), 0, new BlockPos(9, 8, 3), storage -> {
			for (Direction side : Direction.Plane.HORIZONTAL) {
				TopologyTests.box(storage, PartSite.BASE.relative(side, 2).below(), PartSite.BASE.relative(side, 2).above(), TopologyTests.armor());
			}
		});
		site.ship.setPose(site.ship.getTransform().position(), new Quaterniond().rotateXYZ(0.2, 0.3, 0.1));
		Probe player = PartSite.welder(helper, "coque");
		Drone drone = Drone.create(helper, OWNER, new BlockPos(30, 10, 3));
		JointBaseBlockEntity base = site.base(1);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				site.addHead(1);
				drive(base, 2.0, Math.toRadians(72.0));
			})
			.thenWaitUntil(() -> assertReached(helper, base))
			.thenExecute(() -> {
				assertRefused(helper, site.work(1, PartSite.FRONT), player, drone, "dans le vaisseau de la base");
				base.setTarget(0.0);
			})
			.thenWaitUntil(() -> assertReached(helper, base))
			.thenExecute(() -> {
				finish(helper, site, player, ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.PROJECTOR);
				assertBuilt(helper, site, 1, "charnière redressée");
			})
			.thenSucceed();
	}

	/** Plateau de 3 × 3 armures devant la tête, et le même par-dessus : une soudeuse de vaisseau a les neuf cases du second dans sa sphère. */
	private static BlueprintData plateaus() {
		BlockState base = PartSite.base(JointKind.ROTOR, 0);
		ShipBlockStorage arm = new ShipBlockStorage();
		arm.setBlockState(new BlockPos(1, 0, 1), PartSite.head(JointKind.ROTOR, base));
		TopologyTests.box(arm, new BlockPos(0, 1, 0), new BlockPos(2, 2, 2), TopologyTests.armor());
		return PartSite.capture(PartSite.deck(base)).withParts(List.of(new BlueprintPart(0, PartSite.BASE, new BlockPos(1, 0, 1), 0.0,
			PartSite.capture(arm).grid(0))));
	}

	/** Tête de {@link #plateaus}, premier plateau bâti, une pierre sur chaque case du second sauf {@code free} ; rend la case du milieu. */
	private static Work foldedArm(GameTestHelper helper, PartSite site, @Nullable BlockPos free) {
		site.addHead(1);
		ProjectorIndex.Entry entry = site.part(1);
		for (BlockPos cell : BlockPos.betweenClosed(new BlockPos(0, 1, 0), new BlockPos(2, 1, 2))) {
			entry.ship().setBlockState(site.cell(1, cell), TopologyTests.armor());
			if (!cell.above().equals(free)) {
				helper.getLevel().setBlockAndUpdate(BlockPos.containing(site.work(1, cell.above()).center()), Blocks.STONE.defaultBlockState());
			}
		}
		return site.work(1, new BlockPos(1, 2, 1));
	}

	/** Finit d'un coup les squelettes de cette couche de la partie {@code index} : la soudeuse ne passe pas ses cibles à les souder. */
	private static void finishFrames(PartSite site, int index, int y) {
		for (BlockPos cell : BlockPos.betweenClosed(new BlockPos(0, y, 0), new BlockPos(2, y, 2))) {
			if (site.state(index, cell).is(ModBlocks.LIGHT_ARMOR_BLOCK)) {
				ShipEntity ship = site.part(index).ship();
				ship.setBlockState(site.cell(index, cell), TopologyTests.armor());
				ship.setConstructionState(site.cell(index, cell), null);
			}
		}
	}

	/** Vise la case du milieu, un peu à l'opposé du coin (2, 2, 2) : c'est la plus lointaine des neuf, donc la dernière servie. */
	private static void aimAwayFromCorner(Drone drone, Work middle) {
		drone.aim(middle, Drone.CENTERED);
		drone.ship().setPose(new Vector3d(drone.ship().getTransform().position()).add(-0.03, 0.0, -0.03),
			new Quaterniond(drone.ship().getTransform().rotation()));
	}

	/** Ticks avant de réessayer une case prise, écrit ici : le réglage changé, l'essai doit le dire. */
	private static final int RETRY = 10;

	/**
	 * Bras replié dans la pierre, devant une soudeuse de vaisseau qui ne travaille qu'une fois par tick, sur demande : les neuf cases sont vues
	 * en trois ticks, la seule libre est servie, les huit autres ne prennent rien. Les pierres parties, aucune n'est réessayée avant dix ticks ;
	 * toutes le sont aussitôt après, autant par tick que la soudeuse a de cibles.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 60)
	public void takenCellsAreRetriedLater(GameTestHelper helper) {
		PartSite site = PartSite.ground(helper, plateaus(), 0, new BlockPos(9, 3, 3));
		Drone drone = Drone.create(helper, OWNER, new BlockPos(30, 10, 3)).unplugged();
		BlockPos corner = new BlockPos(2, 2, 2);
		Map<Item, Integer> units = PartSite.cost(Collections.nCopies(9, ModBlocks.LIGHT_ARMOR_BLOCK).toArray(Block[]::new));
		Work[] middle = new Work[1];
		long[] first = new long[1];
		var sequence = helper.startSequence().thenExecuteAfter(2, () -> {
			middle[0] = foldedArm(helper, site, corner);
			drone.fill(units);
			first[0] = helper.getLevel().getGameTime() + 1;
		});
		for (int tick = 0; tick <= RETRY + 1; tick++) {
			int at = tick;
			sequence = sequence.thenExecuteAfter(1, () -> {
				helper.assertValueEqual(helper.getLevel().getGameTime(), first[0] + at, "préparation : un essai par tick");
				aimAwayFromCorner(drone, middle[0]);
				drone.once();
				int missing = site.compare(1).missing();
				if (at < 2) {
					helper.assertValueEqual(drone.tool().status(), ShipToolStatus.OBSTRUCTED, "cases prises, essai " + at);
				} else if (at == 2) {
					helper.assertTrue(site.state(1, corner).is(ModBlocks.LIGHT_ARMOR_BLOCK), "la case libre est servie : " + drone.tool().status());
					finishFrames(site, 1, 2);
					for (BlockPos cell : BlockPos.betweenClosed(new BlockPos(0, 2, 0), new BlockPos(2, 2, 2))) {
						if (!cell.equals(corner)) {
							helper.getLevel().setBlockAndUpdate(BlockPos.containing(site.work(1, cell).center()), Blocks.AIR.defaultBlockState());
						}
					}
					helper.assertValueEqual(site.compare(1).missing(), 8, "pierres parties : huit cases à faire");
				} else if (at < RETRY) {
					helper.assertValueEqual(missing, 8, "réessayée " + at + " ticks après le premier refus");
					helper.assertValueEqual(drone.tool().status(), ShipToolStatus.OBSTRUCTED, "état gardé entre deux essais, " + at);
				} else {
					helper.assertValueEqual(missing, at == RETRY ? 8 - ShipToolSettings.maxTargets : 0, "cases rendues, " + at);
					finishFrames(site, 1, 2);
				}
			});
		}
		sequence.thenExecute(() -> helper.assertValueEqual(drone.left(), PartSite.total(units) - 9, "une plaque par squelette, rien pour les refus"))
			.thenSucceed();
	}

	/** Six rotors au bord du pont, dont les bras se replient tous à la même place : deux plateaux, comme {@link #plateaus}. */
	private static BlueprintData foldedArms() {
		BlockState base = PartSite.base(JointKind.ROTOR, 0);
		ShipBlockStorage deck = PartSite.deck(base);
		List<BlockPos> bases = new ArrayList<>();
		for (int x = 2; x <= 4; x++) {
			for (int z = 0; z <= 2; z += 2) {
				bases.add(new BlockPos(x, 1, z));
			}
		}
		deck.setBlockState(PartSite.BASE, Blocks.AIR.defaultBlockState());
		List<BlueprintPart> parts = new ArrayList<>();
		for (BlockPos cell : bases) {
			deck.setBlockState(cell, base);
			ShipBlockStorage arm = new ShipBlockStorage();
			BlockPos head = new BlockPos(cell.getX() - 2, 0, cell.getZ());
			arm.setBlockState(head, PartSite.head(JointKind.ROTOR, base));
			TopologyTests.box(arm, new BlockPos(0, 1, 0), new BlockPos(2, 2, 2), TopologyTests.armor());
			parts.add(new BlueprintPart(0, cell, head, 0.0, PartSite.capture(arm).grid(0)));
		}
		return PartSite.capture(deck).withParts(parts);
	}

	/**
	 * Six bras repliés l'un sur l'autre dans la pierre : quarante-huit cases prises, plus que la soudeuse n'en voit avant que les premières
	 * reviennent, et une place libre, la plus lointaine. Le balayage reprend où il s'est arrêté : elle est servie au treizième tick, à un seul
	 * bras, et les cases prises ne prennent toujours rien.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 80)
	public void freeCellBehindManyTakenOnesIsServed(GameTestHelper helper) {
		BlueprintData plan = foldedArms();
		int arms = plan.parts().size();
		PartSite site = PartSite.ground(helper, plan, 0, new BlockPos(9, 3, 3));
		Drone drone = Drone.create(helper, OWNER, new BlockPos(30, 10, 3)).unplugged();
		BlockPos corner = new BlockPos(2, 2, 2);
		int taken = 8 * arms;
		int sweep = Math.ceilDiv(taken, ShipToolSettings.maxObstructed);
		var sequence = helper.startSequence().thenExecuteAfter(2, () -> {
			helper.assertTrue(sweep > ShipToolSettings.obstructedRetryInterval, "préparation : assez de cases prises, " + taken);
			for (int index = 1; index <= arms; index++) {
				site.addHead(index);
			}
			for (BlockPos cell : BlockPos.betweenClosed(new BlockPos(0, 1, 0), new BlockPos(2, 1, 2))) {
				for (int index = 1; index <= arms; index++) {
					site.part(index).ship().setBlockState(site.cell(index, cell), TopologyTests.armor());
				}
				if (!cell.above().equals(corner)) {
					helper.getLevel().setBlockAndUpdate(BlockPos.containing(site.work(1, cell.above()).center()), Blocks.STONE.defaultBlockState());
				}
			}
			drone.fill(PartSite.cost(ModBlocks.LIGHT_ARMOR_BLOCK));
			for (int index = 1; index <= arms; index++) {
				helper.assertTrue(site.work(index, corner).center().distanceTo(site.work(1, corner).center()) < 1.0e-6, "préparation : bras superposés");
				helper.assertValueEqual(site.compare(index).missing(), 9, "préparation : second plateau du bras " + index);
			}
		});
		for (int tick = 0; tick <= sweep; tick++) {
			boolean last = tick == sweep;
			sequence = sequence.thenExecuteAfter(1, () -> {
				aimAwayFromCorner(drone, site.work(1, new BlockPos(1, 2, 1)));
				drone.once();
				int missing = 0;
				for (int index = 1; index <= arms; index++) {
					missing += site.compare(index).missing();
				}
				helper.assertValueEqual(missing, last ? taken + arms - 1 : taken + arms, last ? "la case libre est servie, une fois" : "rien de posé avant");
			});
		}
		sequence.thenExecute(() -> helper.assertValueEqual(drone.left(), PartSite.total(PartSite.cost(ModBlocks.LIGHT_ARMOR_BLOCK)) - 1, "une plaque prise"))
			.thenSucceed();
	}

	/** La grille principale garde sa règle : une case du vaisseau se bâtit là où il est, même si une pierre du terrain s'y trouve. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 40)
	public void mainGridKeepsItsRule(GameTestHelper helper) {
		BlockPos origin = new BlockPos(9, 8, 3);
		BlockPos corner = new BlockPos(4, 0, 0);
		PartSite site = PartSite.aboard(helper, PartSite.chain(0, JointKind.ROTOR), 0, origin, storage -> storage.setBlockState(corner,
			Blocks.AIR.defaultBlockState()));
		helper.setBlock(origin.offset(corner), Blocks.STONE);
		Probe player = PartSite.welder(helper, "pont");
		site.tick();
		ConstructionTests.give(player, ModItems.STEEL_PLATE, 1);
		helper.assertTrue(site.ship.getTransform().toWorld(Vec3.atCenterOf(corner)).distanceTo(Vec3.atCenterOf(helper.absolutePos(origin.offset(corner)))) < 1.0e-6,
			"préparation : pierre sur la case");
		PartSite.weld(player, new Work(site.find(0), corner));
		helper.assertTrue(site.ship.getBlockState(corner).is(ModBlocks.LIGHT_ARMOR_BLOCK), "posée : " + player.overlays);
		helper.succeed();
	}

	// --- Droits -----------------------------------------------------------------------------------------------------

	/**
	 * Projecteur et base de A, tête de B sur cette base, au sol et à bord, protection active. Ni A, ni son équipier C, ni la soudeuse de A ne
	 * bâtissent sur la tête de B ; B non plus, ni sa soudeuse : la projection est à A. Rien n'est pris. La tête rendue à A, son équipier la
	 * complète.
	 */
	@GameTest(environment = PROTECTION, structure = TALL, maxTicks = 60)
	public void nobodyBuildsOnSomeoneElsesHead(GameTestHelper helper) {
		OwnershipGameTests.Cast cast = OwnershipGameTests.cast(helper, new BlockPos(1, 1, 1));
		Drone ofA = Drone.create(helper, cast.a.getUUID(), new BlockPos(30, 10, 3));
		Drone ofB = Drone.create(helper, cast.b.getUUID(), new BlockPos(38, 10, 3));
		helper.runAfterDelay(2, cast.last(helper, () -> {
			for (boolean aboard : new boolean[] {false, true}) {
				String what = aboard ? "à bord" : "au sol";
				BlueprintData plan = PartSite.chain(0, JointKind.ROTOR);
				PartSite site = aboard ? PartSite.aboard(helper, plan, 0, new BlockPos(9, 8, 3)) : PartSite.ground(helper, plan, 0, new BlockPos(9, 3, 3));
				if (aboard) {
					site.ship.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
				} else {
					site.projector.setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
					site.base(1).setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
				}
				ShipEntity head = site.addHead(1);
				helper.assertValueEqual(head.owner(), cast.a.getUUID(), what + " : la tête est au propriétaire de la base");
				head.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
				site.tick();
				Work work = site.work(1, PartSite.FRONT);
				for (Probe player : List.of(cast.a, cast.c, cast.b)) {
					PartSite.equip(player);
					ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
					player.overlays.clear();
					PartSite.weld(player, work);
					helper.assertTrue(head.getBlockState(work.cell()).isAir(), what + " : " + player.getScoreboardName() + " a bâti sur la tête de B");
					helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 2, what + " : plaques gardées");
					helper.assertTrue(player == cast.b ? player.denied(WelderItem.PROJECTION_DENIED, cast.a.getScoreboardName())
						: player.denied(SHIP_DENIED, cast.b.getScoreboardName()), what + " : refus annoncé, " + player.overlays);
				}
				for (Drone drone : List.of(ofA, ofB)) {
					drone.fill(Map.of(ModItems.STEEL_PLATE, 2));
					drone.weld(work);
					drone.weld(work);
					helper.assertTrue(head.getBlockState(work.cell()).isAir(), what + " : soudeuse de " + (drone == ofA ? "A" : "B") + " sur la tête de B");
					helper.assertValueEqual(drone.left(), 2, what + " : plaques gardées par la soudeuse");
					drone.cargo().clearContent();
				}

				head.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
				PartSite.weld(cast.c, work);
				helper.assertTrue(head.getBlockState(work.cell()).is(ModBlocks.LIGHT_ARMOR_BLOCK), what + " : tête de A, équipier de A : " + cast.c.overlays);
				cast.c.getInventory().clearContent();
				cast.a.getInventory().clearContent();
				cast.b.getInventory().clearContent();
				site.close();
			}
			helper.succeed();
		}));
	}

	// --- Couches ----------------------------------------------------------------------------------------------------

	private static Answer askLayer(PartSite site, Probe player, int layer) {
		return ProjectionLayersService.request(player, new ProjectionLayersRequestPayload(site.ship.getId(), site.projector.gridPos(),
			site.projector.plan().id(), new ProjectionLayers(Mode.SINGLE, layer), 1));
	}

	/**
	 * Quatre couches : pont, base, tête, bras. La dernière se demande, pas la suivante. Bras masqué : aucune soudeuse ne le commence, même
	 * charnière pliée, quand il descend à la hauteur de la tête ; montré, il se soude, et reste à la même couche.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void hiddenLayersStayHiddenWhileTheJointMoves(GameTestHelper helper) {
		PartSite site = PartSite.aboard(helper, PartSite.chain(0, JointKind.HINGE), 0, new BlockPos(9, 8, 3));
		Probe player = PartSite.welder(helper, "couches");
		Drone drone = Drone.create(helper, OWNER, new BlockPos(30, 10, 3));
		JointBaseBlockEntity base = site.base(1);
		Map<Item, Integer> units = PartSite.cost(ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.PROJECTOR);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				site.addHead(1);
				helper.assertValueEqual(site.projector.projection().layerCount(), 4, "couches du plan entier");
				Vec3 near = site.ship.getTransform().toWorld(Vec3.atCenterOf(PartSite.BASE).add(0.0, 3.0, 0.0));
				player.snapTo(near.x, near.y, near.z);
				helper.assertValueEqual(askLayer(site, player, 5), Answer.OUT_OF_BOUNDS, "au-dessus du bras");
				helper.assertValueEqual(askLayer(site, player, 4), Answer.ACCEPTED, "couche du bras");
				helper.assertTrue(site.next() != null, "couche du bras montrée : à souder");
				helper.assertTrue(site.projector.setLayers(new ProjectionLayers(Mode.UP_TO, 3)), "bras masqué");
				assertHidden(helper, site, player, drone, units, "au repos");
				drive(base, 2.0, Math.PI / 2.0);
			})
			.thenWaitUntil(() -> assertReached(helper, base))
			.thenExecute(() -> {
				assertHidden(helper, site, player, drone, units, "charnière pliée");
				site.projector.setLayers(new ProjectionLayers(Mode.SINGLE, 3));
				assertHidden(helper, site, player, drone, units, "couche de la tête, charnière pliée");
				site.projector.setLayers(new ProjectionLayers(Mode.SINGLE, 4));
				finish(helper, site, player, ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.PROJECTOR);
				assertBuilt(helper, site, 1, "couche du bras, charnière pliée");
			})
			.thenSucceed();
	}

	private static void assertHidden(GameTestHelper helper, PartSite site, Probe player, Drone drone, Map<Item, Integer> units, String what) {
		PartSite.give(player, units);
		drone.fill(units);
		for (BlockPos cell : List.of(PartSite.FRONT, PartSite.TIP)) {
			Work work = site.work(1, cell);
			helper.assertTrue(ProjectionService.projectedAt(work.ship().gridContext(), work.cell()) == null, what + " : case masquée " + cell.toShortString());
			PartSite.weld(player, work);
			drone.weld(work);
			helper.assertTrue(work.ship().getBlockState(work.cell()).isAir(), what + " : case masquée posée, " + cell.toShortString());
		}
		helper.assertTrue(PartSite.left(player, units) == PartSite.total(units) && drone.left() == PartSite.total(units), what + " : rien de pris");
		helper.assertValueEqual(site.projector.refreshReport().waitingParts(), 0, what + " : masquée, pas en attente");
		player.getInventory().clearContent();
		PartSite.equip(player);
		drone.cargo().clearContent();
		drone.ship().setPose(new Vector3d(drone.ship().getTransform().position()).add(0.0, 8.0, 0.0), new Quaterniond());
	}

	// --- La tête part et revient ------------------------------------------------------------------------------------

	/**
	 * Tête meulée puis refaite : la partie repasse en attente, le reste du bras part à la dérive ; la base refait une tête, le bras se rebâtit
	 * dessus. Les composants rendus par la meuleuse ne dépassent pas ceux de la tête.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 100)
	public void groundHeadIsRebuilt(GameTestHelper helper) {
		PartSite site = PartSite.ground(helper, PartSite.chain(0, JointKind.ROTOR), 0, new BlockPos(9, 3, 3));
		Probe player = PartSite.welder(helper, "meule");
		Map<Item, Integer> units = PartSite.cost(site.plan);
		Map<Item, Integer> headUnits = PartSite.cost(ModBlocks.jointHead(JointKind.ROTOR));
		ShipEntity[] first = new ShipEntity[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				PartSite.give(player, units);
				addPaidHead(helper, site, player);
				finish(helper, site, player);
				helper.assertValueEqual(PartSite.left(player, units), 0, "premier bras : composants de trop");
				first[0] = site.part(1).ship();
				BlockPos head = site.cell(1, PartSite.HEAD);
				ConstructionTests.grind(first[0].gridContext(), head, new PlayerComponentSource(player), player, 2000);
				helper.assertTrue(first[0].getBlockState(head).isAir(), "tête meulée");
			})
			.thenExecuteAfter(4, () -> {
				helper.assertTrue(site.find(1) == null && !site.base(1).hasHead(), "plus de tête, plus d'hologramme");
				ProjectionCompare.Report report = site.projector.refreshReport();
				helper.assertTrue(report.waitingParts() == 1 && report.waiting() == 3 && report.total() == site.plan.totalBlockCount(), "en attente : " + report);
				headUnits.forEach((item, count) -> helper.assertTrue(ConstructionTests.count(player, item) <= count, "rendu de trop : " + item));
				TopologyTests.children(helper, first[0]).forEach(ShipEntity::discard);
				first[0].discard();
				player.getInventory().clearContent();
				PartSite.equip(player);
				PartSite.give(player, units);
				addPaidHead(helper, site, player);
				helper.assertTrue(site.part(1).ship() != first[0], "sur la nouvelle tête");
				finish(helper, site, player);
				assertBuilt(helper, site, 1, "second bras");
				helper.assertValueEqual(PartSite.left(player, units), 0, "second bras : composants de trop");
			})
			.thenSucceed();
	}

	/** « Ajouter la tête » : squelette payé d'une plaque, projeté au tick suivant. */
	private static void addPaidHead(GameTestHelper helper, PartSite site, Probe player) {
		JointBaseBlockEntity base = site.base(1);
		helper.assertValueEqual(JointHeads.attachOrAdd(base, base.gridContext(), player), JointHeads.Result.SPAWNED, "tête ajoutée");
		site.tick();
		helper.assertValueEqual(site.compare(1).weld(), 1, "tête à souder");
	}

	// --- Ce que reçoivent les clients -------------------------------------------------------------------------------

	/** Reçu par un joueur : projections, et contenus de plans. */
	private record Received(List<ProjectionPayload> projections, int contents) {
		String summary() {
			return contents + " " + projections.stream().map(p -> (p.remove() ? "-" : "+") + p.part()).toList();
		}
	}

	/** Synchronise le joueur et relève ce qu'il reçoit de ce projecteur, à bord ; les essais voisins ont les leurs. */
	private static Received sync(Probe player, PartSite site) {
		ProjectionSync.sync(player);
		List<ProjectionPayload> projections = new ArrayList<>();
		int contents = 0;
		for (Packet<?> packet : player.sentPackets()) {
			if (packet instanceof ClientboundCustomPayloadPacket custom) {
				if (custom.payload() instanceof ProjectionPayload projection && projection.shipId() == site.ship.getId()) {
					projections.add(projection);
				} else if (custom.payload() instanceof BlueprintContentsPayload content && content.data().id().equals(site.plan.id())) {
					contents++;
				}
			}
		}
		return new Received(projections, contents);
	}

	/**
	 * Joueur présent, puis joueur arrivé plus tard : le plan une fois, la grille principale puis chaque partie, avec le vaisseau de sa tête.
	 * Rotor qui tourne : rien ne part, et l'index garde les mêmes projections. Tête détachée : toute la chaîne disparaît de l'écran et
	 * attend ; rattachée, elle revient. Base cassée : les parties disparaissent, le reste demeure. Projecteur retiré : un seul paquet.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 200)
	public void clientsFollowTheHeads(GameTestHelper helper) {
		PartSite site = PartSite.aboard(helper, PartSite.chain(0, JointKind.ROTOR, JointKind.PISTON), 0, new BlockPos(9, 8, 3));
		Probe viewer = PartSite.welder(helper, "present");
		Probe late = PartSite.welder(helper, "arrive");
		JointBaseBlockEntity rotor = site.base(1);
		List<ProjectorIndex.Entry> entries = new ArrayList<>();
		ShipEntity[] heads = new ShipEntity[2];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				Received got = sync(viewer, site);
				helper.assertValueEqual(got.summary(), "1 [+0]", "sans tête : la grille principale seule");
				helper.assertValueEqual(got.projections().getFirst().headed(), 0, "sans tête : les deux parties se montrent en gris");
				heads[0] = site.addHead(1);
				heads[0].setBlockState(site.cell(1, PartSite.FRONT), PartSite.base(JointKind.PISTON, 0));
				site.base(2).setAutoHead(false);
				heads[1] = site.addHead(2);
				got = sync(viewer, site);
				helper.assertValueEqual(got.summary(), "0 [+1, +2]", "têtes arrivées");
				for (int i = 0; i < 2; i++) {
					ProjectionPayload sent = got.projections().get(i);
					helper.assertTrue(sent.gridShip() == heads[i].getId() && sent.shipId() == site.ship.getId(), "vaisseau de la partie " + (i + 1) + " : " + sent);
					helper.assertValueEqual(sent.origin(), site.cell(i + 1, PartSite.HEAD), "case de la tête " + (i + 1));
				}
				rotor.setVelocity(1.5);
			})
			.thenExecuteAfter(3, () -> {
				sync(viewer, site);
				for (int index = 0; index <= 2; index++) {
					entries.add(site.find(index));
				}
			})
			.thenExecuteAfter(30, () -> {
				helper.assertTrue(rotor.value() > 1.0, "préparation : le rotor tourne, " + rotor.value());
				helper.assertValueEqual(sync(viewer, site).summary(), "0 []", "rotor qui tourne : rien à envoyer");
				for (int index = 0; index <= 2; index++) {
					helper.assertTrue(site.find(index) == entries.get(index), "même projection " + index + " tout au long du mouvement");
				}
				helper.assertValueEqual(sync(late, site).summary(), "1 [+0, +1, +2]", "arrivé plus tard");
				helper.assertTrue(JointHeads.detach(rotor, rotor.gridContext(), "test"), "tête détachée");
				helper.assertTrue(site.find(1) == null, "plus soudable aussitôt");
				site.tick();
				helper.assertValueEqual(sync(viewer, site).summary(), "0 [-1, -2]", "tête détachée : toute la chaîne");
				helper.assertValueEqual(site.projector.refreshReport().waitingParts(), 2, "en attente");
				helper.assertTrue(JointHeads.attachAligned(rotor, rotor.gridContext(), viewer), "tête rattachée");
				site.tick();
				helper.assertValueEqual(sync(viewer, site).summary(), "0 [+1, +2]", "tête rattachée");
				site.ship.setBlockState(PartSite.BASE, Blocks.AIR.defaultBlockState());
				site.tick();
				helper.assertValueEqual(sync(viewer, site).summary(), "0 [-1, -2]", "base cassée");
				ProjectionCompare.Report report = site.projector.refreshReport();
				helper.assertTrue(report.waitingParts() == 2 && report.missing() == 1, "la base manque, ses parties attendent : " + report);
				heads[0].discard();
				heads[1].discard();
			})
			.thenExecuteAfter(2, () -> {
				site.ship.setBlockState(PartSite.PROJECTOR, Blocks.AIR.defaultBlockState());
				helper.assertValueEqual(sync(viewer, site).summary(), "0 [-0]", "projecteur retiré");
				PartSite other = PartSite.aboard(helper, PartSite.chain(0, JointKind.HINGE), 0, new BlockPos(30, 8, 3));
				other.addHead(1);
				helper.assertValueEqual(sync(viewer, other).summary(), "1 [+0, +1]", "autre machine");
				int shown = ProjectionSync.sentCount(viewer);
				other.ship.setBlockState(PartSite.PROJECTOR, Blocks.AIR.defaultBlockState());
				helper.assertValueEqual(sync(viewer, other).summary(), "0 [-0]", "projecteur retiré, partie à l'écran : un seul paquet");
				helper.assertValueEqual(ProjectionSync.sentCount(viewer), shown - 2, "le serveur oublie les deux grilles");
			})
			.thenSucceed();
	}

	/** Banc de coût : rotors tous les deux blocs sur un pont, chacun avec un mât de quatre armures. */
	private static BlueprintData turntables(int rotors) {
		ShipBlockStorage deck = new ShipBlockStorage();
		TopologyTests.box(deck, BlockPos.ZERO, new BlockPos(16, 0, 6), TopologyTests.armor());
		deck.setBlockState(PartSite.PROJECTOR, PartSite.facing(ModBlocks.PROJECTOR, Direction.NORTH, 0));
		deck.setBlockState(PartSite.BATTERY, ModBlocks.BATTERY.defaultBlockState());
		BlockState base = PartSite.base(JointKind.ROTOR, 0);
		ShipBlockStorage mast = new ShipBlockStorage();
		mast.setBlockState(BlockPos.ZERO, PartSite.head(JointKind.ROTOR, base));
		for (int y = 1; y <= 4; y++) {
			mast.setBlockState(BlockPos.ZERO.above(y), TopologyTests.armor());
		}
		List<BlueprintPart> parts = new ArrayList<>();
		for (int i = 0; i < 32; i++) {
			BlockPos cell = new BlockPos(2 + 2 * (i % 8), 1, 2 * (i / 8));
			deck.setBlockState(cell, base);
			if (i < rotors) {
				parts.add(new BlueprintPart(0, cell, BlockPos.ZERO, 0.0, PartSite.capture(mast).grid(0)));
			}
		}
		return PartSite.capture(deck).withParts(parts);
	}

	/** Durée moyenne d'un appel, en microsecondes, après mise en route. */
	private static double micros(Runnable call) {
		for (int i = 0; i < COST_ROUNDS; i++) {
			call.run();
		}
		long start = System.nanoTime();
		for (int i = 0; i < COST_ROUNDS; i++) {
			call.run();
		}
		return (System.nanoTime() - start) / 1.0e3 / COST_ROUNDS;
	}

	private static final int COST_ROUNDS = 2000;

	/**
	 * Coût d'un projecteur avec 32 parties en rotation, le plus grand plan admis, à côté du même vaisseau et du même plan sans parties : tick
	 * du projecteur, bilan complet, synchronisation d'un joueur (mesures journalisées, {@code [ShipPerf] parties projetées}). Pendant que les
	 * rotors tournent, l'index garde les mêmes projections et rien ne part vers le joueur : aucun remaillage dû au mouvement.
	 */
	@GameTest(environment = TopologyTests.SHIP_PERF, structure = ROOMY, maxTicks = 400)
	public void rotatingPartsCost(GameTestHelper helper) {
		PartSite site = PartSite.aboard(helper, turntables(32), 0, new BlockPos(6, 8, 12));
		BlueprintData bare = turntables(0);
		Probe viewer = PartSite.welder(helper, "banc");
		List<ProjectorIndex.Entry> entries = new ArrayList<>();
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				for (int index = 1; index <= 32; index++) {
					site.addHead(index);
					site.base(index).setVelocity(1.0);
				}
			})
			.thenExecuteAfter(20, () -> {
				sync(viewer, site);
				for (int index = 0; index <= 32; index++) {
					entries.add(site.find(index));
				}
				helper.assertFalse(entries.contains(null), "préparation : 32 parties projetées");
			})
			.thenExecuteAfter(40, () -> {
				helper.assertTrue(site.base(1).value() > 1.0 && site.base(32).value() > 1.0, "préparation : les rotors tournent");
				helper.assertValueEqual(sync(viewer, site).summary(), "0 []", "rotation : rien à envoyer");
				for (int index = 0; index <= 32; index++) {
					helper.assertTrue(site.find(index) == entries.get(index), "même projection " + index + " tout au long du mouvement");
				}
				helper.assertValueEqual(site.projector.refreshReport().missing() + site.projector.report().floating(), 128, "mâts à bâtir");
				double tick = micros(site::tick);
				double report = micros(site.projector::refreshReport);
				double send = micros(() -> ProjectionSync.sync(viewer));
				site.projector.setPlan(bare);
				site.tick();
				helper.assertTrue(site.find(1) == null && site.find(0) != null, "préparation : même plan, sans parties");
				SpaceCraft.LOGGER.info("[ShipPerf] parties projetées : {}", String.format(Locale.ROOT,
					"tick du projecteur %.2f µs sans partie, %.2f µs avec 32 ; bilan complet %.1f µs, %.1f µs ; synchronisation %.2f µs, %.2f µs",
					micros(site::tick), tick, micros(site.projector::refreshReport), report, micros(() -> ProjectionSync.sync(viewer)), send));
			})
			.thenSucceed();
	}

	/**
	 * Coût d'une soudeuse de vaisseau laissée devant neuf cases prises, sans rien d'autre à faire : toutes réessayées à chaque tick, puis au
	 * rythme des réglages (mesures journalisées, {@code [ShipPerf] cases prises}).
	 */
	@GameTest(environment = TopologyTests.SHIP_PERF, structure = ROOMY, maxTicks = 200)
	public void takenCellsCost(GameTestHelper helper) {
		PartSite site = PartSite.ground(helper, plateaus(), 0, new BlockPos(9, 3, 9));
		// Sans courant hors des mesures : la soudeuse ne travaille que quand on le lui demande.
		Drone drone = Drone.create(helper, OWNER, new BlockPos(24, 10, 9)).unplugged();
		int bound = ShipToolSettings.maxObstructed;
		int interval = ShipToolSettings.obstructedRetryInterval;
		TestCleanups.always(helper, () -> {
			ShipToolSettings.maxObstructed = bound;
			ShipToolSettings.obstructedRetryInterval = interval;
		});
		Work[] middle = new Work[1];
		double[] every = new double[1];
		List<Double> spaced = new ArrayList<>();
		Runnable once = () -> {
			drone.aim(middle[0], Drone.CENTERED);
			drone.once();
		};
		var sequence = helper.startSequence().thenExecuteAfter(2, () -> {
			middle[0] = foldedArm(helper, site, null);
			drone.fill(PartSite.cost(ModBlocks.LIGHT_ARMOR_BLOCK));
			ShipToolSettings.maxObstructed = Integer.MAX_VALUE;
			ShipToolSettings.obstructedRetryInterval = 0;
			every[0] = micros(once);
			helper.assertValueEqual(drone.tool().status(), ShipToolStatus.OBSTRUCTED, "neuf cases prises");
			ShipToolSettings.maxObstructed = bound;
			ShipToolSettings.obstructedRetryInterval = interval;
		});
		for (int tick = 0; tick < 100; tick++) {
			sequence = sequence.thenExecuteAfter(1, () -> {
				long start = System.nanoTime();
				once.run();
				spaced.add((System.nanoTime() - start) / 1.0e3);
			});
		}
		sequence.thenExecute(() -> {
			helper.assertValueEqual(drone.tool().status(), ShipToolStatus.OBSTRUCTED, "neuf cases prises, au rythme des réglages");
			SpaceCraft.LOGGER.info("[ShipPerf] cases prises : {}", String.format(Locale.ROOT,
				"tick de la soudeuse %.1f µs en réessayant tout ; au rythme des réglages, %.1f µs en moyenne et %.1f µs au neuvième décile", every[0],
				spaced.stream().mapToDouble(Double::doubleValue).average().orElse(0.0), spaced.stream().sorted().toList().get(spaced.size() * 9 / 10)));
		}).thenSucceed();
	}

	/**
	 * Base prévue très loin, dans une zone jamais chargée : la partie attend sa tête, la case est inconnue, et ni la recherche de la tête, ni le
	 * bilan ne chargent son chunk.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 40)
	public void partNeverLoadsItsBase(GameTestHelper helper) {
		PartSite site = PartSite.ground(helper, PartSite.chain(0, JointKind.ROTOR), 0, new BlockPos(9, 3, 3));
		BlockPos far = PartSite.BASE.east(20_000);
		ShipBlockStorage deck = PartSite.deck(PartSite.base(JointKind.ROTOR, 0));
		deck.setBlockState(PartSite.BASE, Blocks.AIR.defaultBlockState());
		deck.setBlockState(far, PartSite.base(JointKind.ROTOR, 0));
		BlueprintPart arm = site.plan.parts().getFirst();
		BlueprintData plan = PartSite.capture(deck).withParts(List.of(new BlueprintPart(0, far, arm.head(), 0.0, arm.grid())));
		helper.startSequence()
			.thenExecuteAfter(2, () -> site.projector.setPlan(plan))
			.thenExecuteAfter(5, () -> {
				site.tick();
				ProjectionCompare.Report report = site.projector.refreshReport();
				BlockPos base = site.projector.projection().transform().toGrid(far);
				helper.assertTrue(site.find(0) != null && site.find(0).projection().plan() == plan && site.find(1) == null, "la grille principale seule");
				helper.assertTrue(report.waitingParts() == 1 && report.unknown() == 1 && !report.complete(), "base inconnue, partie en attente : " + report);
				helper.assertTrue(helper.getLevel().getChunkSource().getChunkNow(base.getX() >> 4, base.getZ() >> 4) == null, "chunk de la base chargé");
			})
			.thenSucceed();
	}

	/** Vaisseau coupé entre le projecteur et la base : la partie attend, la grille principale reste projetée. Tête déchargée : pareil. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 100)
	public void partWaitsWhenItsShipLeaves(GameTestHelper helper) {
		PartSite cut = PartSite.aboard(helper, PartSite.chain(0, JointKind.ROTOR), 0, new BlockPos(3, 8, 3));
		PartSite away = PartSite.aboard(helper, PartSite.chain(0, JointKind.HINGE), 0, new BlockPos(20, 8, 3));
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				cut.addHead(1);
				away.addHead(1);
			})
			.thenExecuteAfter(3, () -> {
				for (int z = 0; z < 3; z++) {
					cut.ship.setBlockState(new BlockPos(2, 0, z), Blocks.AIR.defaultBlockState());
				}
				ShipSplitter.processNow(cut.ship);
				TopologyTests.children(helper, cut.ship).forEach(piece -> discardLater(helper, piece));
				helper.assertValueEqual(TopologyTests.children(helper, cut.ship).size(), 1, "préparation : vaisseau coupé");
				ShipEntity head = away.part(1).ship();
				head.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				helper.assertTrue(away.find(1) == null, "tête déchargée : plus soudable aussitôt");
			})
			.thenExecuteAfter(4, () -> {
				ProjectorBlockEntity projector = null;
				for (ProjectorIndex.Entry entry : ProjectorIndex.entries(helper.getLevel())) {
					if (entry.projector().plan() == cut.plan) {
						helper.assertValueEqual(entry.projection().index(), 0, "vaisseau coupé : la grille principale seule");
						projector = entry.projector();
					}
				}
				helper.assertTrue(projector != null && projector.isProjecting(), "vaisseau coupé : projette encore");
				helper.assertValueEqual(projector.refreshReport().waitingParts(), 1, "vaisseau coupé : la partie attend");
				helper.assertTrue(away.projector.isProjecting() && away.find(1) == null, "tête déchargée : la grille principale seule");
				helper.assertValueEqual(away.projector.refreshReport().waitingParts(), 1, "tête déchargée : la partie attend");
			})
			.thenSucceed();
	}

	/**
	 * Deux rotors du même pont dont les bras ont fusionné, tête comprise : un vaisseau ne reçoit pas deux parties du plan, la deuxième attend.
	 * Sa base a pourtant sa tête : personne n'en demande une autre, et le client apprend qu'il n'y a rien à montrer là. Tête détachée : la base
	 * peut de nouveau la créer, et le client l'apprend.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 60)
	public void partOfALoopIsNotAskedFor(GameTestHelper helper) {
		PartSite site = PartSite.aboard(helper, foldedArms(), 0, new BlockPos(9, 8, 3));
		Probe viewer = PartSite.welder(helper, "boucle");
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipEntity kept = site.addHead(1);
				ShipEntity absorbed = site.addHead(2);
				BlockPos second = site.cell(2, new BlockPos(0, 0, 2));
				LocalMapping mapping = new LocalMapping(AxisRotation.IDENTITY, BlockPos.containing(kept.getTransform().toLocal(
					absorbed.getTransform().toWorld(Vec3.atCenterOf(BlockPos.ZERO)))));
				DockLink link = absorbed.dock().linkAt(DockLink.Kind.JOINT, second);
				BlockPos between = site.cell(1, new BlockPos(0, 0, 1));
				kept.setBlockState(between, TopologyTests.armor());
				kept.setBlockState(mapping.apply(second), absorbed.getBlockState(second));
				kept.dock().addLink(link.remapSelf(mapping));
				site.ship.dock().rekey(absorbed.getUUID(), kept.getUUID(), mapping);
				absorbed.dock().removeLinks(other -> true);
				absorbed.discard();
				site.tick();
				assertLoop(helper, site, viewer, "1 [+0, +1]", 2, "bras fusionnés");
				helper.assertTrue(site.base(2).hasHead(), "préparation : la deuxième base a sa tête");
				helper.assertTrue(JointHeads.detach(site.base(2), site.base(2).gridContext(), "test"), "préparation : tête détachée");
				kept.setBlockState(mapping.apply(second), Blocks.AIR.defaultBlockState());
				site.tick();
				assertLoop(helper, site, viewer, "0 [+0]", 0, "tête partie");
			})
			.thenSucceed();
	}

	private static void assertLoop(GameTestHelper helper, PartSite site, Probe viewer, String summary, int headed, String what) {
		helper.assertTrue(site.find(1) != null && site.find(2) == null, what + " : la première partie seule");
		helper.assertValueEqual(ProjectionService.headAt(site.ship.gridContext(), site.head(2).cell()) == null, headed != 0, what + " : tête à demander");
		Received got = sync(viewer, site);
		helper.assertValueEqual(got.summary(), summary, what);
		helper.assertValueEqual(got.projections().getFirst().headed(), headed, what + " : ce que sait le client");
		helper.assertValueEqual(site.projector.refreshReport().waitingParts(), 5, what + " : parties en attente");
	}

	/** Machine passée dans une autre dimension : l'hologramme du bras disparaît d'ici et reprend là-bas, sur la tête arrivée. */
	@GameTest(environment = "spacecraft-test:orbit_nether", structure = TALL, maxTicks = 3000)
	public void partCrossesDimensions(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		PartSite site = PartSite.aboard(helper, PartSite.chain(0, JointKind.ROTOR), 0, new BlockPos(9, 8, 3));
		Vec3 destination = new Vec3(site.ship.getX(), 200.0, site.ship.getZ());
		Probe viewer = PartSite.welder(helper, "reste");
		ShipEntity[] arrived = new ShipEntity[2];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				site.addHead(1);
				helper.assertValueEqual(sync(viewer, site).summary(), "1 [+0, +1]", "ici");
				OrbitGameTests.forceNether(nether, destination, true);
			})
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination) && JointTests.clusterJoint(site.part(1).ship()) != null,
				"chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				UUID shipId = site.ship.getUUID();
				UUID headId = site.part(1).ship().getUUID();
				ShipCluster cluster = site.ship.dock().cluster();
				helper.assertTrue(ShipTransfer.transferCluster(cluster.members(), nether, destination, null) != null, "transit refusé");
				arrived[0] = (ShipEntity) nether.getEntity(shipId);
				arrived[1] = (ShipEntity) nether.getEntity(headId);
				TestCleanups.always(helper, () -> {
					arrived[0].discard();
					arrived[1].discard();
				});
				helper.assertValueEqual(sync(viewer, site).summary(), "0 [-0]", "parti : plus rien ici");
			})
			.thenWaitUntil(() -> helper.assertTrue(TopologyTests.hosted(helper, arrived[0], PartSite.PROJECTOR, ProjectorBlockEntity.class).isProjecting(),
				"ne projette pas encore dans le Nether"))
			.thenExecute(() -> {
				ProjectorBlockEntity projector = TopologyTests.hosted(helper, arrived[0], PartSite.PROJECTOR, ProjectorBlockEntity.class);
				helper.assertValueEqual(projector.refreshReport().waitingParts(), 0, "la tête est là");
				helper.assertTrue(ProjectorIndex.entries(nether).stream().anyMatch(entry -> entry.projector() == projector && entry.ship() == arrived[1]
					&& entry.projection().index() == 1), "projetée sur la tête arrivée");
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}
}
