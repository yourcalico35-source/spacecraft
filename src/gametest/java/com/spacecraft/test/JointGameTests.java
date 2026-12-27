package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.GridCells;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import com.spacecraft.logic.EventCondition;
import com.spacecraft.logic.EventControllerBlockEntity;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.dock.ClusterJoint;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.JointService;
import com.spacecraft.ship.joint.JointSettings;
import com.spacecraft.ship.storage.ImportedBlock;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Vector3d;

/**
 * Sous-grilles mécaniques (P9_DESIGN §5, étapes L1.3 à L1.8) : apparition payée et sans duplication, rotor au sol et à
 * bord d'un vaisseau en vol, contre-rotation d'une coque libre, charnière et limites, piston, verrou, énergie, obstruction
 * (mur, terrain, autre vaisseau, joueur attaché), calage, collision de la sous-grille avec le sol, joueur debout sur une
 * tête qui tourne, rattachement et détachement, meulage de la base et de la tête, scission de la tête, sauvegarde et
 * rechargement, réseaux (énergie, objets et gaz partagés par rotor, charnière et piston), actions et configuration,
 * transit orbital.
 */
public class JointGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Gravité des vaisseaux coupée, lot seul : vol rapide au front de chargement des chunks. */
	private static final String FAST_FLIGHT = "spacecraft-test:joint_fast_flight";
	private static final String ORBIT_NETHER = "spacecraft-test:orbit_nether";

	/** Tête et articulation de la base, une fois le groupe formé (sinon null). */
	private static ClusterJoint ready(GameTestHelper helper, JointBaseBlockEntity base) {
		ShipEntity head = JointTests.head(helper, base);
		return head == null ? null : JointTests.clusterJoint(head);
	}

	private static ServerPlayer survivor(GameTestHelper helper, BlockPos feet, String name) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, feet, name);
		player.getInventory().clearContent();
		return player;
	}

	// --- L1.3 : apparition, rattachement, détachement, liens ---------------------------------------------------

	/**
	 * Apparition payée (D6) : une plaque prélevée au réseau de convoyeurs de la base, tête en squelette dans un nouveau
	 * vaisseau ; sans plaque, état « tête manquante » et rien n'apparaît, puis la tête apparaît dès qu'une plaque arrive
	 * (nouvel essai toutes les 100 ticks).
	 */
	@GameTest(maxTicks = 300)
	public void headSpawnsPaidFrame(GameTestHelper helper) {
		JointBaseBlockEntity paid = JointTests.worldBase(helper, new BlockPos(1, 1, 1), ModBlocks.ROTOR, Direction.UP, 1);
		JointBaseBlockEntity unpaid = JointTests.worldBase(helper, new BlockPos(5, 1, 5), ModBlocks.PISTON, Direction.UP, 0);
		CargoContainerBlockEntity paidCargo = helper.getBlockEntity(new BlockPos(0, 1, 1), CargoContainerBlockEntity.class);
		CargoContainerBlockEntity unpaidCargo = helper.getBlockEntity(new BlockPos(4, 1, 5), CargoContainerBlockEntity.class);
		helper.runAfterDelay(5, () -> {
			ShipEntity head = JointTests.requireHead(helper, paid);
			var state = head.getBlockState(BlockPos.ZERO);
			helper.assertTrue(state.is(ModBlocks.ROTOR_HEAD) && BuildStage.of(state) == BuildStage.FRAME, "tête en squelette : " + state);
			helper.assertValueEqual(TopologyTests.count(paidCargo, ModItems.STEEL_PLATE), 0, "plaque prélevée au réseau");
			helper.assertTrue(java.util.Objects.equals(head.owner(), paid.placer()), "propriétaire de la base");
			helper.assertTrue(JointTests.head(helper, unpaid) == null, "sans plaque : pas de tête");
			helper.assertValueEqual(unpaid.status(), JointBaseBlockEntity.Status.HEAD_MISSING, "état « tête manquante »");
			unpaidCargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 1));
		});
		helper.runAfterDelay(6, () -> helper.succeedWhen(() -> {
			ShipEntity head = JointTests.head(helper, unpaid);
			helper.assertTrue(head != null && head.getBlockState(BlockPos.ZERO).is(ModBlocks.PISTON_HEAD), "tête apparue après l'arrivée de la plaque");
			helper.assertValueEqual(TopologyTests.count(unpaidCargo, ModItems.STEEL_PLATE), 0, "plaque prélevée");
			JointTests.requireHead(helper, paid).discard();
			head.discard();
		}));
	}

	/**
	 * Aucune duplication : 20 cycles « apparition payée puis meulage complet de la tête » : plaques du cargo + plaques rendues
	 * au joueur = plaques de départ, rien au sol dans la zone du test (fermée de barrières pendant le test, vidée de ses entités quand
	 * la structure est posée). Pas au-delà : une boîte de 16 blocs autour de l'origine débordait sur les tests voisins et sur les
	 * espaces entre les zones, que la grille des GameTests ne vide jamais (suite complète du 2026-12-16 : 7 plaques au sol, alors que
	 * cargo + rendues = 20 ; les tests de chocs et d'explosions d'autres lots lâchent des centaines de plaques hors de leur zone).
	 */
	@GameTest(maxTicks = 400)
	public void noDupeHeadGrind(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 20);
		base.setAutoHead(false);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(new BlockPos(1, 1, 2), CargoContainerBlockEntity.class);
		ServerPlayer grinder = survivor(helper, new BlockPos(4, 1, 4), "joint-grinder");
		int[] cycles = {0};
		int[] phase = {0};
		helper.onEachTick(() -> {
			if (cycles[0] >= 20) {
				return;
			}
			GridContext context = base.gridContext();
			if (phase[0] == 0 && !base.hasHead()) {
				helper.assertValueEqual(JointHeads.spawn(base, context, null), JointHeads.Result.SPAWNED, "apparition " + cycles[0]);
				phase[0] = 1;
			} else if (phase[0] == 1) {
				ShipEntity head = JointTests.requireHead(helper, base);
				if (head != null) {
					GridContext headContext = head.gridContext();
					for (int i = 0; i < 50 && !head.getBlockState(BlockPos.ZERO).isAir(); i++) {
						ConstructionService.grind(headContext, BlockPos.ZERO, new PlayerComponentSource(grinder), 1000.0F, grinder);
					}
					phase[0] = 2;
				}
			} else if (phase[0] == 2 && !base.hasHead()) {
				cycles[0]++;
				phase[0] = 0;
			}
		});
		helper.succeedWhen(() -> {
			helper.assertValueEqual(cycles[0], 20, "cycles");
			int inCargo = TopologyTests.count(cargo, ModItems.STEEL_PLATE);
			int returned = grinder.getInventory().countItem(ModItems.STEEL_PLATE);
			helper.assertValueEqual(inCargo + returned, 20, "plaques conservées (cargo " + inCargo + ", rendues " + returned + ")");
			helper.assertValueEqual(TopologyTests.droppedItems(helper, helper.getBounds(), ModItems.STEEL_PLATE), 0, "rien au sol");
			ConstructionTests.remove(helper, grinder);
		});
	}

	/**
	 * Tête liée sauvegardée puis rechargée (déchargée avec son chunk, relue de son NBT) : lien relu (clé {@code dock}), groupe
	 * reformé, pose recalée exactement sur {@code J(θ) ∘ Z} ; la block entity de la base relit θ et ses réglages.
	 */
	@GameTest(maxTicks = 200)
	public void headLinkSurvivesReload(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 1);
		ShipEntity[] reloaded = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				base.setLimits(-1.0, 2.0);
				base.setTarget(1.0);
			})
			.thenWaitUntil(() -> helper.assertTrue(Math.abs(base.value() - 1.0) < 1.0e-12 && base.rate() == 0.0, "cible atteinte : " + base.value()))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				CompoundTag saved = TopologyTests.save(helper, head);
				head.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				reloaded[0] = TopologyTests.read(helper, saved);
				helper.assertTrue(helper.getLevel().addFreshEntity(reloaded[0]), "tête relue ajoutée");
				// Block entity de la base : aller-retour NBT.
				CompoundTag tag = base.saveCustomOnly(helper.getLevel().registryAccess());
				JointBaseBlockEntity copy = new JointBaseBlockEntity(base.getBlockPos(), base.getBlockState());
				try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
					copy.loadCustomOnly(TagValueInput.create(reporter, helper.getLevel().registryAccess(), tag));
				}
				helper.assertValueEqual(copy.value(), base.value(), "θ relu");
				helper.assertValueEqual(copy.lower(), -1.0, "limite basse relue");
				helper.assertValueEqual(copy.upper(), 2.0, "limite haute relue");
				helper.assertValueEqual(copy.mode(), base.mode(), "mode relu");
				helper.assertTrue(copy.worldLink() != null && copy.worldLink().equals(base.worldLink()), "lien du monde relu");
			})
			.thenWaitUntil(() -> helper.assertTrue(JointTests.clusterJoint(reloaded[0]) != null, "groupe reformé avec la tête relue"))
			.thenExecute(() -> {
				helper.assertTrue(reloaded[0].dock().linkAt(DockLink.Kind.JOINT, BlockPos.ZERO) != null, "lien relu");
				double deviation = JointTests.worldHeadDeviation(reloaded[0], base);
				helper.assertTrue(deviation < 1.0e-6, "pose = J(θ) ∘ Z : écart " + deviation);
				reloaded[0].discard();
			})
			.thenSucceed();
	}

	/**
	 * Base meulée (retirée) : le lien se rompt, la tête devient un vaisseau libre, réveillé (il tombe) ; puis une tête libre
	 * alignée devant une nouvelle base est rattachée par l'action {@code attach} (même valeur), et détachée par
	 * {@code detach}.
	 */
	@GameTest(maxTicks = 300)
	public void grindBaseFreesHeadThenAttachAligned(GameTestHelper helper) {
		BlockPos basePos = new BlockPos(2, 2, 2);
		helper.setBlock(new BlockPos(2, 1, 2), Blocks.STONE);
		JointBaseBlockEntity base = JointTests.worldBase(helper, basePos, ModBlocks.ROTOR, Direction.UP, 1);
		ShipEntity[] head = new ShipEntity[1];
		JointBaseBlockEntity[] second = new JointBaseBlockEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				helper.setBlock(basePos, Blocks.AIR);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(head[0].dock().links().isEmpty(), "lien rompu côté tête");
				helper.assertTrue(head[0].dock().cluster() == null, "plus de groupe");
				helper.assertTrue(!head[0].isAsleep(), "tête libre réveillée");
				// La tête libre tombe d'un bloc sur la pierre : une nouvelle base, posée sous elle, la rattachera.
				head[0].stopMotion();
				head[0].setPose(new Vector3d(head[0].getTransform().position()), new org.joml.Quaterniond(head[0].getTransform().rotation()));
				helper.setBlock(basePos, JointTests.base(ModBlocks.ROTOR, Direction.UP));
				second[0] = helper.getBlockEntity(basePos, JointBaseBlockEntity.class);
				second[0].setAutoHead(false);
			})
			.thenWaitUntil(() -> helper.assertTrue(second[0].gridContext() != null && second[0].isFunctional(), "grille de la nouvelle base"))
			.thenExecute(() -> {
				GridContext context = second[0].gridContext();
				helper.assertTrue(JointHeads.attachAligned(second[0], context), "tête libre alignée rattachée");
				helper.assertTrue(second[0].worldLink() != null && second[0].worldLink().ship().equals(head[0].getUUID()), "lien de la nouvelle base");
			})
			.thenWaitUntil(() -> helper.assertTrue(JointTests.clusterJoint(head[0]) != null, "groupe reformé"))
			.thenExecute(() -> {
				double deviation = JointTests.worldHeadDeviation(head[0], second[0]);
				helper.assertTrue(deviation < 1.0e-6, "tête recalée sur l'articulation : écart " + deviation);
				helper.assertValueEqual(act(helper, second[0], second[0], "detach", ActionArg.NONE), ActionService.Result.OK, "action detach");
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(second[0].worldLink() == null && head[0].dock().links().isEmpty(), "détachée des deux côtés");
				head[0].discard();
			})
			.thenSucceed();
	}

	// --- L1.4 : pas d'articulation, groupes statiques et dynamiques ----------------------------------------------

	/**
	 * Rotor posé au sol (base dans le monde, groupe statique) : π/2 rad/s pendant 40 ticks : θ = π à 1e-6 près, et la pose de
	 * la tête est exactement {@code J(θ) ∘ Z} à chaque tick (1e-9, précision des coordonnées monde).
	 */
	@GameTest(maxTicks = 200)
	public void worldRotorSpinsAtRate(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 4);
		JointService service = JointService.get(helper.getLevel());
		long[] start = {-1};
		int[] moving = {0};
		double[] worst = {0.0};
		double[] value = {Double.NaN};
		helper.onEachTick(() -> {
			ClusterJoint joint = ready(helper, base);
			if (joint == null) {
				return;
			}
			ShipEntity head = joint.head();
			if (start[0] < 0) {
				base.setVelocity(Math.PI / 2.0);
				start[0] = service.steps;
				return;
			}
			moving[0] = (int) (service.steps - start[0]);
			if (moving[0] <= 40) {
				worst[0] = Math.max(worst[0], JointTests.worldHeadDeviation(head, base));
			}
			if (moving[0] == 40) {
				value[0] = base.value();
				base.setVelocity(0.0);
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(!Double.isNaN(value[0]), "40 pas de rotation : " + moving[0]);
			ShipEntity head = JointTests.requireHead(helper, base);
			helper.assertTrue(Math.abs(value[0] - Math.PI) < 1.0e-6, "θ = π après 40 ticks : " + value[0]);
			double tolerance = JointTests.precision(head);
			helper.assertTrue(worst[0] < tolerance, "pose de la tête = J(θ) ∘ Z : écart " + worst[0] + " (tolérance " + tolerance + ")");
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Joint] rotor au sol : θ = %.9f, écart de pose maximal %.3e", value[0], worst[0]));
			// Tête automatique coupée : la base garde trois plaques et en referait une après le test.
			JointTests.discardHead(helper, base);
		});
	}

	/**
	 * Charnière : vitesse positive jusqu'à la butée de la définition (+90°, état « en butée »), puis limites [−30°, 45°] et
	 * vitesse négative : arrêt exact à −30° ; la tête tourne autour du centre de sa case (centre immobile).
	 */
	@GameTest(maxTicks = 300)
	public void hingeLimits(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.HINGE, Direction.UP, 1);
		Vector3d[] center = new Vector3d[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				center[0] = JointTests.worldOf(JointTests.requireHead(helper, base)).apply(0.5, 0.5, 0.5, new Vector3d());
				base.setVelocity(Math.PI);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.AT_LIMIT, "butée haute"))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(base.value() - Math.PI / 2.0) < 1.0e-12, "θ = +90° : " + base.value());
				Vector3d now = JointTests.worldOf(JointTests.requireHead(helper, base)).apply(0.5, 0.5, 0.5, new Vector3d());
				helper.assertTrue(now.distance(center[0]) < 1.0e-6, "centre de la case de la tête immobile : " + now.distance(center[0]));
				base.setLimits(Math.toRadians(-30.0), Math.toRadians(45.0));
				base.setVelocity(-Math.PI);
			})
			.thenWaitUntil(() -> helper.assertTrue(base.status() == JointBaseBlockEntity.Status.AT_LIMIT && base.value() < 0.0,
				"butée basse : " + base.value()))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(base.value() - Math.toRadians(-30.0)) < 1.0e-12, "θ = −30° : " + Math.toDegrees(base.value()));
				helper.assertTrue(JointTests.worldHeadDeviation(JointTests.requireHead(helper, base), base) < 1.0e-6, "pose de la tête");
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/** Piston : 2 m/s, extension exacte au tick près, arrêt à la limite haute réglée (3 blocs), tête déplacée d'autant. */
	@GameTest(maxTicks = 300)
	public void pistonExtendsAtSpeed(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.PISTON, Direction.UP, 1);
		JointService service = JointService.get(helper.getLevel());
		long[] start = {-1};
		double[] at10 = {Double.NaN};
		Vector3d[] origin = new Vector3d[1];
		helper.onEachTick(() -> {
			if (ready(helper, base) == null || !Double.isNaN(at10[0])) {
				return;
			}
			if (start[0] < 0) {
				base.setLimits(0.0, 3.0);
				base.setVelocity(2.0);
				start[0] = service.steps;
				origin[0] = new Vector3d(JointTests.requireHead(helper, base).getTransform().position());
			} else if (service.steps - start[0] == 10) {
				at10[0] = base.value();
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(Math.abs(at10[0] - 1.0) < 1.0e-12, "10 ticks à 2 m/s : 1 bloc : " + at10[0]);
			helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.AT_LIMIT, "en butée");
			helper.assertTrue(Math.abs(base.value() - 3.0) < 1.0e-12, "arrêt à 3 blocs : " + base.value());
			ShipEntity head = JointTests.requireHead(helper, base);
			double moved = head.getTransform().position().y() - origin[0].y;
			helper.assertTrue(Math.abs(moved - 3.0) < 1.0e-6, "tête montée de 3 blocs : " + moved);
			head.discard();
		});
	}

	/** Verrouillée : la consigne ne fait rien (état « verrouillée »), la tête ne bouge pas ; déverrouillée, elle repart. */
	@GameTest(maxTicks = 200)
	public void lockedJointRigid(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 1);
		LocalTransform[] before = new LocalTransform[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				base.setLocked(true);
				base.setVelocity(1.0);
				before[0] = JointTests.worldOf(JointTests.requireHead(helper, base));
			})
			.thenExecuteAfter(30, () -> {
				helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.LOCKED, "état verrouillée");
				helper.assertValueEqual(base.value(), 0.0, "θ inchangée");
				double deviation = before[0].maxDeviation(JointTests.worldOf(JointTests.requireHead(helper, base)), new Vector3d(-2.0), new Vector3d(3.0));
				helper.assertValueEqual(deviation, 0.0, "tête immobile");
				helper.assertValueEqual(PropertyRegistry.read(base, "locked").orElse(-1), 1.0, "propriété locked");
				base.setLocked(false);
			})
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(base.value() > 0.1, "déverrouillée : elle tourne : " + base.value());
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/** Sans énergie (batterie vide) : immobile, état « sans énergie » ; batterie rechargée : elle tourne. */
	@GameTest(maxTicks = 200)
	public void unpoweredJointHolds(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 1);
		BatteryBlockEntity battery = helper.getBlockEntity(new BlockPos(3, 1, 2), BatteryBlockEntity.class);
		battery.setStored(0.0);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> base.setVelocity(1.0))
			.thenExecuteAfter(20, () -> {
				helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.UNPOWERED, "état sans énergie");
				helper.assertValueEqual(base.value(), 0.0, "immobile");
				battery.setStored(0.04);
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(base.value() > 0.1, "alimentée : elle tourne : " + base.value());
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau en vol (2 m/s, apesanteur) portant un rotor : 100 ticks à 1 rad/s ; à chaque tick, la transformation réelle
	 * base → tête est celle de l'articulation à sa valeur courante (précision des coordonnées monde), le groupe avance.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 300)
	public void shipRotorSpinsInFlight(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(2, 3, 2), ModBlocks.ROTOR, Direction.UP, 1);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		int[] ticks = {-1};
		double[] worst = {0.0};
		Vector3d[] start = new Vector3d[1];
		helper.onEachTick(() -> {
			if (ready(helper, base) == null || ticks[0] >= 100) {
				return;
			}
			ShipEntity head = JointTests.requireHead(helper, base);
			if (ticks[0] < 0) {
				ship.setVelocity(new Vector3d(0.0, 1.5, 0.0));
				base.setVelocity(1.0);
				start[0] = new Vector3d(ship.getTransform().position());
				ticks[0] = 0;
				return;
			}
			ticks[0]++;
			worst[0] = Math.max(worst[0], JointTests.shipHeadDeviation(head, ship, base));
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(ticks[0] >= 100, "ticks : " + ticks[0]);
			ShipEntity head = JointTests.requireHead(helper, base);
			double tolerance = 1.0e-9 + 64.0 * Math.ulp(Math.abs(ship.getX()) + Math.abs(ship.getZ()));
			helper.assertTrue(worst[0] < tolerance, "tête articulée exactement : écart " + worst[0] + " (tolérance " + tolerance + ")");
			helper.assertTrue(base.value() > 4.0, "rotor : " + base.value() + " rad");
			double flown = ship.getTransform().position().distance(start[0]);
			helper.assertTrue(flown > 6.0, "le groupe a volé : "+ flown + " blocs, v = " + ship.getVelocity() + ", état " + ship.getMotionState());
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Joint] rotor en vol : θ = %.3f rad, écart maximal %.3e bloc", base.value(), worst[0]));
			head.discard();
			ship.discard();
		});
	}

	/**
	 * Vol rapide d'un vaisseau qui porte un rotor, une charnière et un piston (retour de jeu : à grande vitesse, les têtes se
	 * décrochaient et le vaisseau était détruit d'un coup). Têtes soudées, groupe lancé vers le haut à {@code speed} m/s
	 * pendant 60 ticks, rotor en marche : liens actifs à chaque tick, têtes à leur pose articulée, aucun bloc perdu. Vol vertical
	 * depuis y = 10, au-dessus des murs de barrières (y ≤ 8) : le vaisseau de 7 blocs et 1 de marge longeait le mur est. Vol libre
	 * vérifié : aucun contact du groupe avec le monde, à aucun sous-pas du vol.
	 */
	private static void fastFlight(GameTestHelper helper, double speed) {
		fastFlight(helper, new BlockPos(1, 10, 1), new Vector3d(0.0, speed, 0.0), 60, speed * 2.0, false);
	}

	private static void fastFlight(GameTestHelper helper, BlockPos origin, Vector3d velocity, int duration, double minFlown, boolean expectFreeze) {
		double speed = velocity.length();
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(6, 0, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 1, 1), JointTests.base(ModBlocks.ROTOR, Direction.UP));
		storage.setBlockState(new BlockPos(2, 1, 1), ModBlocks.CONVEYOR_TUBE.defaultBlockState());
		storage.setBlockState(new BlockPos(3, 1, 1), JointTests.base(ModBlocks.HINGE, Direction.UP));
		storage.setBlockState(new BlockPos(4, 1, 1), ModBlocks.CONVEYOR_TUBE.defaultBlockState());
		storage.setBlockState(new BlockPos(5, 1, 1), JointTests.base(ModBlocks.PISTON, Direction.UP));
		storage.setBlockState(new BlockPos(6, 1, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		TopologyTests.hosted(helper, ship, new BlockPos(6, 1, 1), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 3));
		List<JointBaseBlockEntity> bases = new ArrayList<>();
		for (int x = 1; x <= 5; x += 2) {
			bases.add(TopologyTests.hosted(helper, ship, new BlockPos(x, 1, 1), JointBaseBlockEntity.class));
		}
		int shipBlocks = ship.getStorage().blockCount();
		int[] ticks = {-1};
		double[] worst = {0.0};
		Vector3d[] start = new Vector3d[1];
		int[] frozen = {0};
		int[] lost = {0};
		int[] lived = {0};
		// Au front de chargement, le vol dure jusqu'à ce qu'il soit atteint (gel) : la génération peut suivre le vaisseau un moment.
		BooleanSupplier flown = () -> ticks[0] >= duration && (!expectFreeze || frozen[0] > 0);
		helper.onEachTick(() -> {
			if (flown.getAsBoolean()) {
				return;
			}
			for (JointBaseBlockEntity base : bases) {
				ShipEntity head = JointTests.head(helper, base);
				if (head == null || JointTests.clusterJoint(head) == null) {
					if (ticks[0] >= 0) {
						// Échec immédiat, vaisseaux retirés : ils ne continuent pas de voler (et de générer des chunks) jusqu'au délai.
						for (JointBaseBlockEntity other : bases) {
							JointTests.discardHead(helper, other);
						}
						ship.discard();
						helper.fail("tête de " + base.getBlockState().getBlock().getName().getString() + " décrochée au tick " + ticks[0]);
					}
					return;
				}
			}
			if (ticks[0] < 0) {
				for (JointBaseBlockEntity base : bases) {
					JointTests.weldHead(JointTests.requireHead(helper, base));
				}
				bases.getFirst().setVelocity(1.0);
				ship.dock().cluster().frame().setVelocity(velocity);
				start[0] = new Vector3d(ship.getTransform().position());
				ticks[0] = 0;
				lived[0] = ship.tickCount;
				return;
			}
			if (expectFreeze && ship.tickCount == lived[0]) {
				// Entré dans un chunk pas encore simulé, le vaisseau n'est pas tické (ShipChunkTicket) : ce tick n'est pas du vol. Il dure
				// alors autant qu'en jeu : le serveur de test les enchaîne en une milliseconde, tout le vol passait avant le chargement. Vitesse
				// réaffirmée telle quelle : ces ticks ne comptent pas non plus dans le délai d'un vaisseau inoccupé.
				lost[0]++;
				ShipEntity frame = ship.dock().cluster().frame();
				frame.setVelocity(new Vector3d(frame.getVelocity()));
				LockSupport.parkNanos(50_000_000L);
			} else {
				lived[0] = ship.tickCount;
				ticks[0]++;
				if (ship.isFrozen()) {
					frozen[0]++;
				}
			}
			// Vol libre : aucun contact avec le monde à aucun sous-pas, sur le corps du groupe (celui de son repère). Échec immédiat,
			// vaisseaux retirés, comme pour une tête décrochée.
			int contacts = ship.dock().cluster().frame().getCollisionBody().tickContactCount();
			if (contacts > 0) {
				for (JointBaseBlockEntity base : bases) {
					JointTests.discardHead(helper, base);
				}
				ship.discard();
				helper.fail("vol libre attendu : " + contacts + " contact(s) avec le monde au tick " + ticks[0]);
			}
			for (JointBaseBlockEntity base : bases) {
				worst[0] = Math.max(worst[0], JointTests.shipHeadDeviation(JointTests.requireHead(helper, base), ship, base));
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(ticks[0] >= duration, "ticks : " + ticks[0] + ", sans simulation : " + lost[0]);
			// Le front de chargement doit avoir été atteint (gel), sinon le test ne vérifie rien.
			helper.assertTrue(!expectFreeze || frozen[0] > 0, "front de chargement jamais atteint (aucun tick gelé)");
			helper.assertTrue(!ship.isRemoved(), "vaisseau de la base présent");
			helper.assertValueEqual(ship.getStorage().blockCount(), shipBlocks, "blocs du vaisseau de la base");
			for (JointBaseBlockEntity base : bases) {
				ShipEntity head = JointTests.requireHead(helper, base);
				helper.assertValueEqual(head.getStorage().blockCount(), 1, "bloc de tête");
			}
			double tolerance = 1.0e-6;
			helper.assertTrue(worst[0] < tolerance, "têtes à leur pose : écart " + worst[0]);
			double distance = ship.getTransform().position().distance(start[0]);
			helper.assertTrue(distance > minFlown, "le groupe a volé : " + distance + " blocs, v = " + ship.getVelocity());
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Joint] vol rapide à %.0f m/s : %.1f blocs, %d tick(s), dont %d gelé(s), %d tick(s) sans simulation, "
				+ "écart maximal %.3e bloc", speed, distance, ticks[0], frozen[0], lost[0], worst[0]));
			for (JointBaseBlockEntity base : bases) {
				JointTests.discardHead(helper, base);
			}
			ship.discard();
		});
	}

	/**
	 * Vol horizontal à 100 m/s au front de chargement des chunks (génération en retard sur le vaisseau). Un chunk aux blocs
	 * lisibles mais aux entités pas encore chargées masquait le membre qui y entrait : son partenaire rompait le lien (« chunk
	 * du partenaire chargé sans lui »). Le groupe gèle désormais à ce front, vitesse conservée, sans perdre de membre.
	 * 150 ticks : au-delà de 200 ticks sans activité, un vaisseau inoccupé rend ses chunks (comportement voulu). Vol à 200
	 * blocs au-dessus de la zone de test : il ne traverse pas les vaisseaux des tests voisins de la grille. Lot seul
	 * ({@value #FAST_FLIGHT}) : au milieu de 49 autres tests, ticks plus lents et chunks voisins déjà chargés, la génération
	 * suivait parfois le vaisseau sans qu'il atteigne jamais le front (suite complète du 2026-12-16). Durée comptée en ticks du
	 * vaisseau : arrêté faute de chunk simulé, il ne volait plus et le test finissait sans un seul gel (suite du 2026-12-24).
	 */
	@GameTest(environment = FAST_FLIGHT, skyAccess = true, maxTicks = 600)
	public void fastFlightThroughUnloadedChunks(GameTestHelper helper) {
		fastFlight(helper, new BlockPos(1, 200, 1), new Vector3d(100.0, 0.0, 30.0), 150, 30.0, true);
	}

	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 400)
	public void fastFlightKeepsHeads20(GameTestHelper helper) {
		fastFlight(helper, 20.0);
	}

	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 400)
	public void fastFlightKeepsHeads60(GameTestHelper helper) {
		fastFlight(helper, 60.0);
	}

	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 400)
	public void fastFlightKeepsHeads100(GameTestHelper helper) {
		fastFlight(helper, 100.0);
	}

	/**
	 * Essai de charge (retour de jeu : têtes décrochées, vaisseau détruit d'un coup) : vaisseau portant un rotor, une charnière
	 * et un piston espacés de 4 blocs, têtes soudées avec un bras de 2 blocs vers le haut, articulations lancées à pleine
	 * vitesse ; {@code launch} donne au groupe sa vitesse et sa rotation. Sur {@code ticks} ticks : liens actifs, aucun bloc
	 * perdu (base et têtes), têtes à leur pose articulée.
	 */
	private static void stressShip(GameTestHelper helper, BlockPos origin, Vector3d velocity, Vector3d angular, int ticks) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(10, 0, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 1, 1), JointTests.base(ModBlocks.ROTOR, Direction.UP));
		storage.setBlockState(new BlockPos(5, 1, 1), JointTests.base(ModBlocks.HINGE, Direction.UP));
		storage.setBlockState(new BlockPos(9, 1, 1), JointTests.base(ModBlocks.PISTON, Direction.UP));
		for (int x = 2; x <= 8; x++) {
			if (x != 5) {
				storage.setBlockState(new BlockPos(x, 1, 1), ModBlocks.CONVEYOR_TUBE.defaultBlockState());
			}
		}
		storage.setBlockState(new BlockPos(10, 1, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		TopologyTests.hosted(helper, ship, new BlockPos(10, 1, 1), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 3));
		List<JointBaseBlockEntity> bases = new ArrayList<>();
		for (int x = 1; x <= 9; x += 4) {
			bases.add(TopologyTests.hosted(helper, ship, new BlockPos(x, 1, 1), JointBaseBlockEntity.class));
		}
		int shipBlocks = ship.getStorage().blockCount();
		int[] tick = {-2};
		double[] worst = {0.0};
		String[] broken = {null};
		helper.onEachTick(() -> {
			if (broken[0] != null) {
				for (JointBaseBlockEntity base : bases) {
					JointTests.discardHead(helper, base);
				}
				ship.discard();
				helper.fail(broken[0]);
			}
			if (tick[0] >= ticks) {
				return;
			}
			for (JointBaseBlockEntity base : bases) {
				ShipEntity head = JointTests.head(helper, base);
				if (head == null || JointTests.clusterJoint(head) == null) {
					if (tick[0] >= 0) {
						broken[0] = "tête de " + base.getBlockState().getBlock().getName().getString() + " décrochée au tick " + tick[0];
					}
					return;
				}
				if (tick[0] >= 0 && head.getStorage().blockCount() != 3) {
					broken[0] = "tête de " + base.getBlockState().getBlock().getName().getString() + " : " + head.getStorage().blockCount()
						+ " bloc(s) au tick " + tick[0];
					return;
				}
			}
			if (tick[0] >= 0 && ship.getStorage().blockCount() != shipBlocks) {
				broken[0] = "vaisseau de la base : " + ship.getStorage().blockCount() + " bloc(s) sur " + shipBlocks + " au tick " + tick[0];
				return;
			}
			if (tick[0] == -2) {
				// Têtes soudées, bras de 2 blocs ; le groupe se recompose au tick suivant (masse et inertie des bras).
				for (JointBaseBlockEntity base : bases) {
					ShipEntity head = JointTests.requireHead(helper, base);
					JointTests.weldHead(head);
					head.setBlockState(new BlockPos(0, 1, 0), TopologyTests.armor());
					head.setBlockState(new BlockPos(0, 2, 0), TopologyTests.armor());
				}
				tick[0] = -1;
				return;
			}
			if (tick[0] == -1) {
				for (JointBaseBlockEntity base : bases) {
					base.setVelocity(1.0e9);
				}
				ShipEntity frame = ship.dock().cluster().frame();
				frame.setVelocity(velocity);
				frame.setAngularVelocity(angular);
				tick[0] = 0;
				return;
			}
			tick[0]++;
			for (JointBaseBlockEntity base : bases) {
				worst[0] = Math.max(worst[0], JointTests.shipHeadDeviation(JointTests.requireHead(helper, base), ship, base));
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(broken[0] == null, String.valueOf(broken[0]));
			helper.assertTrue(tick[0] >= ticks, "ticks : " + tick[0]);
			helper.assertTrue(worst[0] < 1.0e-6, "têtes à leur pose : écart " + worst[0]);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Joint] essai de charge v = %s, ω = %s : écart maximal %.3e bloc, valeurs %s",
				velocity, angular, worst[0], bases.stream().map(base -> String.format(Locale.ROOT, "%.2f", base.value())).toList()));
			for (JointBaseBlockEntity base : bases) {
				JointTests.discardHead(helper, base);
			}
			ship.discard();
		});
	}

	/** Articulations à pleine vitesse sur un vaisseau posé sur une dalle (gravité). */
	@GameTest(skyAccess = true, maxTicks = 400)
	public void stressJointsOnGround(GameTestHelper helper) {
		// Au-dessus des murs de barrières de la zone de test (8 × 8 × 8) : le vaisseau fait 11 blocs de long.
		for (int x = 0; x <= 12; x++) {
			for (int z = 0; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 10, z), Blocks.STONE);
			}
		}
		stressShip(helper, new BlockPos(1, 11, 1), new Vector3d(), new Vector3d(), 200);
	}

	/** Articulations à pleine vitesse, groupe en vol rapide et en rotation (apesanteur). */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 400)
	public void stressJointsSpinningFlight(GameTestHelper helper) {
		stressShip(helper, new BlockPos(1, 12, 1), new Vector3d(0.0, 40.0, 0.0), new Vector3d(0.3, 1.0, 0.2), 100);
	}

	/** Articulations à pleine vitesse, groupe en vol rapide sous gravité. */
	@GameTest(skyAccess = true, maxTicks = 400)
	public void stressJointsFastClimb(GameTestHelper helper) {
		stressShip(helper, new BlockPos(1, 12, 1), new Vector3d(0.0, 50.0, 0.0), new Vector3d(), 80);
	}

	/**
	 * Coque libre en apesanteur, gyroscopes absents : un rotor qui accélère un bras décentré fait contre-tourner la coque
	 * (D2) ; moment cinétique total du groupe nul et quantité de mouvement nulle à chaque tick (relatifs, 1e-3).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 300)
	public void shipRotorCounterRotatesHull(GameTestHelper helper) {
		// Coque symétrique (pont 3 × 3, deux batteries de part et d'autre de la base) : centre de masse sur l'axe du rotor,
		// axes principaux d'inertie alignés ; tête ajoutée par un joueur en créatif (aucun cargo).
		com.spacecraft.ship.storage.ShipBlockStorage storage = new com.spacecraft.ship.storage.ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		storage.setBlockState(JointTests.SHIP_BASE, JointTests.base(ModBlocks.ROTOR, Direction.UP));
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 8, 2));
		TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), BatteryBlockEntity.class).setStored(0.04);
		TopologyTests.hosted(helper, ship, new BlockPos(2, 1, 1), BatteryBlockEntity.class).setStored(0.04);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 2, 1), "joint-creative");
		helper.runAfterDelay(1, () -> {
			helper.assertValueEqual(JointHeads.spawn(base, base.gridContext(), creative), JointHeads.Result.SPAWNED, "tête ajoutée");
			ConstructionTests.remove(helper, creative);
		});
		int[] ticks = {-1};
		double[] worstL = {0.0};
		double[] worstP = {0.0};
		double[] worstFull = {0.0};
		double[] scale = {1.0};
		helper.onEachTick(() -> {
			ClusterJoint joint = ready(helper, base);
			if (joint == null || ticks[0] >= 40) {
				return;
			}
			ShipEntity head = joint.head();
			if (ticks[0] < 0) {
				// Bras symétrique de 2 × 2 blocs d'armure lourde sur la tête (±x), dans la couche de la tête : moment cinétique
				// interne purement axial, la coque contre-tourne sans basculer (l'intégrateur P8, sans terme gyroscopique, ne
				// conserve le moment cinétique que pour une rotation autour d'un axe fixe).
				for (int x = 1; x <= 2; x++) {
					head.setBlockState(new BlockPos(x, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
					head.setBlockState(new BlockPos(-x, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
				}
				base.setVelocity(Math.PI / 2.0);
				ticks[0] = 0;
				return;
			}
			ticks[0]++;
			ShipCluster cluster = head.dock().cluster();
			Vector3d[] totals = totals(cluster);
			scale[0] = 3300.0 * 2 * 5.0 * Math.PI / 2.0;
			Vector3d up = ship.getTransform().localDirToWorld(new Vector3d(0.0, 1.0, 0.0), new Vector3d());
			worstL[0] = Math.max(worstL[0], Math.abs(totals[1].dot(up)));
			worstFull[0] = Math.max(worstFull[0], totals[1].length());
			worstP[0] = Math.max(worstP[0], totals[0].length());
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(ticks[0] >= 40, "ticks : " + ticks[0]);
			Vector3d up = ship.getTransform().localDirToWorld(new Vector3d(0.0, 1.0, 0.0), new Vector3d());
			double spin = ship.getAngularVelocity().dot(up);
			helper.assertTrue(spin < -1.0e-3, "la coque contre-tourne : " + spin + " rad/s");
			helper.assertTrue(worstL[0] / scale[0] < 1.0e-6, "moment cinétique axial : " + worstL[0] + " (échelle " + scale[0] + ")");
			helper.assertTrue(worstFull[0] / scale[0] < 1.0e-6, "moment cinétique total : " + worstFull[0] + " (échelle " + scale[0] + ")");
			helper.assertTrue(worstP[0] < 1.0e-6, "vitesse du centre de masse du groupe (parti au repos) : " + worstP[0]);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Joint] contre-rotation : coque %.4f rad/s, |L axial| %.3e, |L| %.3e (échelle %.3e), |P| %.3e",
				spin, worstL[0], worstFull[0], scale[0], worstP[0]));
			JointTests.discardHead(helper, base);
			ship.discard();
		});
	}

	/**
	 * Vitesse du centre de masse du groupe (relue du repère, comme le corps du groupe) et moment cinétique autour de ce
	 * centre, d'après les états des membres (vitesses réelles, mouvement interne et recul compris).
	 */
	private static Vector3d[] totals(ShipCluster cluster) {
		double mass = 0.0;
		Vector3d center = new Vector3d();
		for (ShipEntity member : cluster.members()) {
			mass += member.getMass();
			center.fma(member.getMass(), member.getTransform().position());
		}
		center.div(mass);
		Vector3d groupVelocity = cluster.groupState(cluster.composite(), new com.spacecraft.ship.physics.RigidBodyState()).velocity;
		Vector3d l = new Vector3d();
		Matrix3d rotation = new Matrix3d();
		Matrix3d inertia = new Matrix3d();
		for (ShipEntity member : cluster.members()) {
			member.getTransform().rotation().get(rotation);
			member.getInertia(inertia);
			Matrix3d world = new Matrix3d(rotation).mul(inertia).mul(new Matrix3d(rotation).transpose());
			l.add(world.transform(new Vector3d(member.getAngularVelocity())));
			l.add(new Vector3d(member.getTransform().position()).sub(center).cross(member.getVelocity()).mul(member.getMass()));
		}
		return new Vector3d[] {new Vector3d(groupVelocity), l};
	}

	// --- L1.5 : obstruction et calage ----------------------------------------------------------------------------

	/** Piston contre un mur : arrêt au contact (état « bloquée »), pénétration < 0,05 bloc, écart < 0,1. */
	@GameTest(maxTicks = 300)
	public void pistonStopsAtWall(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(1, 2, 3), ModBlocks.PISTON, Direction.EAST, 1);
		for (int y = 1; y <= 3; y++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(6, y, z), Blocks.STONE);
			}
		}
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> base.setVelocity(3.0))
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.BLOCKED, "bloquée"))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				double front = head.getTransform().localToWorld(1.0, 0.5, 0.5, new Vector3d()).x;
				double wall = helper.absolutePos(new BlockPos(6, 2, 3)).getX();
				helper.assertTrue(front - wall < 0.05, "pénétration : " + (front - wall));
				helper.assertTrue(wall - front < 0.1, "arrêtée au contact : écart " + (wall - front));
				helper.assertTrue(Math.abs(base.value() - 3.0) < 0.1, "extension ≈ 3 : " + base.value());
				helper.assertValueEqual(PropertyRegistry.read(base, "blocked").orElse(-1), 1.0, "propriété blocked");
				head.discard();
			})
			.thenSucceed();
	}

	/**
	 * Rotor au sol portant un bras de 3 blocs : un bloc du terrain sur sa trajectoire l'arrête (« bloquée »), sans
	 * pénétration ; le sens inverse reste libre.
	 */
	@GameTest(maxTicks = 300)
	public void rotorArmStopsOnTerrain(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 1, 4), ModBlocks.ROTOR, Direction.UP, 1);
		// Bras (+x) dans la couche de la tête (y = 2) ; obstacle à 45° dans le sens de rotation (+θ autour de +y : x → −z).
		helper.setBlock(new BlockPos(5, 2, 2), Blocks.STONE);
		double[] stopped = {Double.NaN};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				for (int x = 1; x <= 3; x++) {
					head.setBlockState(new BlockPos(x, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
				base.setVelocity(1.0);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.BLOCKED, "bloquée par le terrain"))
			.thenExecute(() -> {
				stopped[0] = base.value();
				helper.assertTrue(stopped[0] > 0.2 && stopped[0] < Math.PI / 4.0, "arrêt avant l'obstacle : " + stopped[0]);
				base.setVelocity(-1.0);
			})
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(base.value() < stopped[0], "sens inverse libre : " + base.value());
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/**
	 * Rotor au sol dont le bras croiserait un autre vaisseau (posé, ancré) : arrêté avant de le toucher, l'autre vaisseau
	 * n'a pas bougé.
	 */
	@GameTest(maxTicks = 300)
	public void rotorArmStopsOnAnotherShip(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 1, 4), ModBlocks.ROTOR, Direction.UP, 1);
		ShipEntity obstacle = TopologyTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, TopologyTests.armor()), new BlockPos(5, 2, 2));
		obstacle.setAnchored(true);
		Vector3d[] before = new Vector3d[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				for (int x = 1; x <= 3; x++) {
					head.setBlockState(new BlockPos(x, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
				before[0] = new Vector3d(obstacle.getTransform().position());
				base.setVelocity(1.0);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.BLOCKED, "bloquée par le vaisseau"))
			.thenExecute(() -> {
				helper.assertTrue(base.value() > 0.2 && base.value() < Math.PI / 4.0, "arrêt avant le vaisseau : " + base.value());
				helper.assertValueEqual(obstacle.getTransform().position().distance(before[0]), 0.0, "l'autre vaisseau n'a pas bougé");
				JointTests.discardHead(helper, base);
				obstacle.discard();
			})
			.thenSucceed();
	}

	/**
	 * Calage : charnière portant un bras de 13 t (armure lourde) ; à 1 % de l'effort (100 kN·m < charge ≈ 390 kN·m), lever
	 * est refusé (« surchargée », immobile) mais descendre est permis ; à plein effort, lever reprend.
	 */
	@GameTest(maxTicks = 300)
	public void hingeOverloadStalls(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 3, 1), ModBlocks.HINGE, Direction.UP, 1);
		double[] mark = {Double.NaN};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				// Axe de la charnière : +x ; bras le long de +z (la gravité tend à augmenter θ).
				for (int z = 1; z <= 4; z++) {
					head.setBlockState(new BlockPos(0, 0, z), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
				}
				base.setEffort(0.01);
				base.setVelocity(-0.5);
			})
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.OVERLOADED, "surchargée");
				helper.assertValueEqual(base.value(), 0.0, "lever refusé : immobile");
				base.setVelocity(0.5);
			})
			.thenExecuteAfter(4, () -> {
				helper.assertTrue(base.value() > 0.0, "descendre : permis : " + base.value());
				mark[0] = base.value();
				base.setEffort(1.0);
				base.setVelocity(-0.5);
			})
			.thenExecuteAfter(6, () -> {
				helper.assertTrue(base.value() < mark[0], "plein effort : il lève : " + base.value());
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/**
	 * Un piston à bord ne traverse pas un joueur attaché au vaisseau de la base (D3) : arrêté devant ses pieds, le joueur
	 * reste attaché et n'a pas bougé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void jointDoesNotCrushAttachedPlayer(GameTestHelper helper) {
		com.spacecraft.ship.storage.ShipBlockStorage storage = new com.spacecraft.ship.storage.ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(6, 0, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 1), JointTests.base(ModBlocks.PISTON, Direction.EAST));
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 1, 2), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 2));
		TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), BatteryBlockEntity.class).setStored(0.04);
		TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 2), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 1));
		JointBaseBlockEntity base = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), JointBaseBlockEntity.class);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(5, 3, 3), "joint-crush");
		Vec3 feet = new Vec3(4.5, 1.0, 1.5);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "joueur attaché au pont");
				base.setVelocity(2.0);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.BLOCKED, "bloquée devant le joueur"))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				double front = JointTests.worldOf(ship).inverse().compose(JointTests.worldOf(head)).apply(1.0, 0.5, 0.5, new Vector3d()).x;
				double playerMin = feet.x - player.getBbWidth() / 2.0;
				helper.assertTrue(front <= playerMin + 0.05, "tête arrêtée avant le joueur : face " + front + ", joueur " + playerMin);
				helper.assertTrue(ServerShipAttachments.shipOf(player) == ship, "joueur toujours attaché");
				ServerShipAttachments.forceDetach(player, ServerShipAttachments.Reason.SHIP_GONE, false);
				ConstructionTests.remove(helper, player);
				head.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Collision de la sous-grille avec le monde (corps composé, P8) : vaisseau qui porte un rotor tourné vers le bas, lâché
	 * au-dessus de la pierre : c'est la tête qui se pose sur le sol (pénétration < 0,05), la base reste au-dessus.
	 */
	@GameTest(maxTicks = 300)
	public void subgridHullTouchesGround(GameTestHelper helper) {
		for (int x = 0; x <= 6; x++) {
			for (int z = 0; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
			}
		}
		// Pont 3 × 1 × 3 (y = 1) : base au centre, tournée vers le bas (tête en (1, 0, 1), sous le pont), batterie et cargo dans
		// le pont de part et d'autre.
		com.spacecraft.ship.storage.ShipBlockStorage storage = new com.spacecraft.ship.storage.ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(2, 1, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(1, 1, 1), JointTests.base(ModBlocks.ROTOR, Direction.DOWN));
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 1, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 4, 2));
		TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), BatteryBlockEntity.class).setStored(0.04);
		TopologyTests.hosted(helper, ship, new BlockPos(2, 1, 1), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 1));
		JointBaseBlockEntity base = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 1), JointBaseBlockEntity.class);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				// Tête soudée (un squelette se briserait au choc de l'atterrissage).
				ShipEntity head = JointTests.requireHead(helper, base);
				head.setBlockState(BlockPos.ZERO, head.getBlockState(BlockPos.ZERO).setValue(BuildStage.PROPERTY, BuildStage.COMPLETE));
				head.setConstructionState(BlockPos.ZERO, null);
			})
			.thenWaitUntil(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				helper.assertTrue(head != null && (ship.isAsleep() || ship.getVelocity().length() < 1.0e-3 && head.getY()
					< helper.absolutePos(new BlockPos(0, 4, 0)).getY()), "groupe posé : " + ship.getVelocity());
			})
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				helper.assertTrue(head != null, "tête toujours liée");
				double ground = helper.absolutePos(new BlockPos(0, 2, 0)).getY();
				double headBottom = head.getWorldBounds().minY;
				helper.assertTrue(headBottom > ground - 0.05, "tête posée sans pénétration : " + (headBottom - ground));
				helper.assertTrue(headBottom < ground + 0.1, "c'est la tête qui touche le sol : " + (headBottom - ground));
				helper.assertTrue(ship.getWorldBounds().minY > headBottom + 0.5, "la base reste au-dessus");
				head.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Joueurs ---------------------------------------------------------------------------------------------------

	/**
	 * Joueur debout sur un plateau porté par un rotor au sol qui tourne (0,5 rad/s) : il reste attaché au vaisseau de la
	 * tête pendant 200 ticks, ses pieds locaux ne dérivent pas et sa position monde suit exactement la tête.
	 */
	@GameTest(maxTicks = 400)
	public void playerStaysOnRotatingHead(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 1, 3), ModBlocks.ROTOR, Direction.UP, 1);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(5, 3, 3), "joint-rider");
		Vec3 feet = new Vec3(1.5, 1.0, 0.5);
		int[] ticks = {-1};
		double[] worst = {0.0};
		double[] drift = {0.0};
		helper.onEachTick(() -> {
			ClusterJoint joint = ready(helper, base);
			if (joint == null || ticks[0] >= 200) {
				return;
			}
			ShipEntity head = joint.head();
			if (ticks[0] < 0) {
				for (int x = -1; x <= 1; x++) {
					for (int z = -1; z <= 1; z++) {
						if (x != 0 || z != 0) {
							head.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
						}
					}
				}
				helper.assertTrue(ServerShipAttachments.serverAttach(player, head, feet, 0.0F, 0.0F), "joueur attaché au plateau");
				base.setVelocity(0.5);
				ticks[0] = 0;
				return;
			}
			ticks[0]++;
			helper.assertTrue(ServerShipAttachments.shipOf(player) == head, "attaché au tick " + ticks[0]);
			var attachment = com.spacecraft.ship.attach.ShipAttachable.of(player);
			drift[0] = Math.max(drift[0], attachment.feet.distanceTo(feet));
			Vec3 expected = AttachFrames.worldPosition(head.getTransform(), attachment.feet, player.getEyeHeight());
			worst[0] = Math.max(worst[0], expected.distanceTo(player.position()));
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(ticks[0] >= 200, "ticks : " + ticks[0]);
			helper.assertTrue(drift[0] < 0.01, "dérive locale : " + drift[0]);
			helper.assertTrue(worst[0] < 1.0e-6, "position monde = T(pieds) : écart " + worst[0]);
			helper.assertTrue(base.value() > 4.0, "plateau tourné : " + base.value());
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Joint] joueur sur un plateau tournant : dérive %.3e, écart %.3e, θ = %.2f rad", drift[0],
				worst[0], base.value()));
			ServerShipAttachments.forceDetach(player, ServerShipAttachments.Reason.SHIP_GONE, false);
			ConstructionTests.remove(helper, player);
			JointTests.discardHead(helper, base);
		});
	}

	// --- Scission, meulage de la tête -------------------------------------------------------------------------------

	/**
	 * Scission de la tête : (1) un bout de bras qui se détache ne change rien au lien ; (2) quand c'est le bloc de tête qui
	 * part dans le morceau, le lien suit (base du monde réindexée) et l'articulation bouge encore ; (3) la tête meulée
	 * rompt le lien.
	 */
	@GameTest(maxTicks = 300)
	public void headShipSplitKeepsLink(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 1);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				for (int x = 1; x <= 5; x++) {
					head[0].setBlockState(new BlockPos(x, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			})
			.thenExecuteAfter(2, () -> {
				// (1) Bout de bras (5) détaché : la tête garde son lien.
				TopologyTests.removeAndSplit(head[0], new BlockPos(4, 0, 0));
				helper.assertTrue(head[0].dock().linkAt(DockLink.Kind.JOINT, BlockPos.ZERO) != null, "lien gardé par la tête");
				helper.assertTrue(base.worldLink().ship().equals(head[0].getUUID()), "base inchangée");
			})
			.thenExecuteAfter(2, () -> {
				// (2) Le bloc de tête part seul (le bras restant, plus gros, garde l'identité) : le lien suit le morceau.
				TopologyTests.removeAndSplit(head[0], new BlockPos(1, 0, 0));
				ShipEntity piece = base.worldLink() == null ? null : (ShipEntity) helper.getLevel().getEntity(base.worldLink().ship());
				helper.assertTrue(piece != null && piece != head[0], "base réindexée sur le morceau de la tête");
				helper.assertTrue(piece.dock().linkAt(DockLink.Kind.JOINT, BlockPos.ZERO) != null, "lien porté par le morceau");
				helper.assertTrue(head[0].dock().links().isEmpty(), "plus de lien sur le bras restant");
				head[0].discard();
				head[0] = piece;
			})
			.thenWaitUntil(() -> helper.assertTrue(JointTests.clusterJoint(head[0]) != null, "groupe reformé avec le morceau"))
			.thenExecute(() -> base.setVelocity(1.0))
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(base.value() > 0.1, "l'articulation bouge encore : " + base.value());
				helper.assertTrue(JointTests.worldHeadDeviation(head[0], base) < 1.0e-6, "pose de la tête");
				// (3) Tête meulée : lien rompu.
				head[0].setBlockState(BlockPos.ZERO, Blocks.AIR.defaultBlockState());
			})
			.thenExecuteAfter(3, () -> helper.assertTrue(base.worldLink() == null, "tête meulée : lien rompu"))
			.thenSucceed();
	}

	// --- L1.7 : réseaux, actions, configuration -------------------------------------------------------------------

	/**
	 * Ressources partagées à travers un rotor du monde (D5, {@link JointSettings#shareConveyors}) : une base posée sur la tête
	 * (sans source d'énergie à bord) est alimentée par la batterie du monde, tête encore en squelette ; objets et gaz, eux,
	 * attendent que la tête soit soudée. Ensuite le cargo et le réservoir d'hydrogène de la tête sont dans le réseau de
	 * convoyeurs de la base, le cargo du monde dans celui de la tête, le cargo du monde tire les plaques du cargo de la tête et
	 * l'hydrogène de la tête est disponible côté base.
	 */
	@GameTest(maxTicks = 200)
	public void resourcesFlowThroughRotor(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 1);
		CargoContainerBlockEntity worldCargo = helper.getBlockEntity(new BlockPos(1, 1, 2), CargoContainerBlockEntity.class);
		JointBaseBlockEntity[] sub = new JointBaseBlockEntity[1];
		CargoContainerBlockEntity[] headCargo = new CargoContainerBlockEntity[1];
		GasTankBlockEntity[] headTank = new GasTankBlockEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				helper.assertValueEqual(BuildStage.of(head.getBlockState(BlockPos.ZERO)), BuildStage.FRAME, "tête apparue en squelette");
				// Base posée sur la tête : sa tête automatique ne peut rien payer (l'unique plaque a payé celle du rotor) ; coupée
				// dès que sa block entity existe.
				head.setBlockState(new BlockPos(0, 1, 0), JointTests.base(ModBlocks.PISTON, Direction.UP));
				head.setBlockState(new BlockPos(1, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
				head.setBlockState(new BlockPos(0, 0, 1), ModBlocks.HYDROGEN_TANK.defaultBlockState());
			})
			.thenExecuteAfter(2, () -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				sub[0] = TopologyTests.hosted(helper, head, new BlockPos(0, 1, 0), JointBaseBlockEntity.class);
				sub[0].setAutoHead(false);
				headCargo[0] = TopologyTests.hosted(helper, head, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class);
				headCargo[0].setItem(0, new ItemStack(ModItems.STEEL_PLATE, 5));
				headTank[0] = TopologyTests.hosted(helper, head, new BlockPos(0, 0, 1), GasTankBlockEntity.class);
				headTank[0].setGasAmount(GasType.HYDROGEN, 1_000.0);
			})
			.thenWaitUntil(() -> helper.assertTrue(sub[0].isPowered(), "base de la tête alimentée par le monde"))
			.thenExecute(() -> {
				ConveyorNetwork network = base.gridContext().grid().conveyorNetwork(base.gridPos());
				helper.assertTrue(network != null && !network.endpoints().contains(headCargo[0]),
					"tête en squelette : son cargo n'est pas dans le réseau de la base");
				JointTests.weldHead(JointTests.requireHead(helper, base));
			})
			.thenWaitUntil(() -> {
				ConveyorNetwork network = base.gridContext().grid().conveyorNetwork(base.gridPos());
				helper.assertTrue(network != null && network.endpoints().contains(headCargo[0]),
					"tête soudée : le cargo de la tête est dans le réseau de la base");
			})
			.thenExecute(() -> {
				ConveyorNetwork network = base.gridContext().grid().conveyorNetwork(base.gridPos());
				helper.assertTrue(network.gasNodes().contains(headTank[0]), "le réservoir de la tête est dans le réseau de la base");
				helper.assertTrue(network.gas().available(GasType.HYDROGEN) >= 1_000.0,
					"hydrogène de la tête disponible côté base : " + network.gas().available(GasType.HYDROGEN) + " L");
				ConveyorNetwork fromHead = headCargo[0].gridContext().grid().conveyorNetwork(headCargo[0].gridPos());
				helper.assertTrue(fromHead != null && fromHead.endpoints().contains(worldCargo), "le cargo du monde est dans le réseau de la tête");
				int before = TopologyTests.count(worldCargo, ModItems.STEEL_PLATE);
				int moved = network.pull(stack -> stack.is(ModItems.STEEL_PLATE), 64, worldCargo, worldCargo, 0, worldCargo.getContainerSize());
				helper.assertValueEqual(moved, 5, "plaques tirées du cargo de la tête");
				helper.assertValueEqual(TopologyTests.count(worldCargo, ModItems.STEEL_PLATE), before + 5, "plaques au cargo du monde");
				helper.assertValueEqual(TopologyTests.count(headCargo[0], ModItems.STEEL_PLATE), 0, "cargo de la tête vidé");
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/**
	 * Charnière à bord d'un vaisseau (lien entre deux vaisseaux), tête soudée : le cargo de la tête est dans le réseau du
	 * vaisseau de la base ; des plaques poussées depuis la tête arrivent au cargo de la base. Tête détachée (toujours là), les
	 * réseaux sont de nouveau séparés, vus des deux côtés.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 300)
	public void resourcesFlowThroughShipHinge(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(2, 3, 2), ModBlocks.HINGE, Direction.UP, 1);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		CargoContainerBlockEntity baseCargo = TopologyTests.hosted(helper, ship, new BlockPos(2, 1, 1), CargoContainerBlockEntity.class);
		ShipEntity[] head = new ShipEntity[1];
		CargoContainerBlockEntity[] headCargo = new CargoContainerBlockEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				JointTests.weldHead(head[0]);
				head[0].setBlockState(new BlockPos(1, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
			})
			.thenExecuteAfter(2, () -> {
				headCargo[0] = TopologyTests.hosted(helper, head[0], new BlockPos(1, 0, 0), CargoContainerBlockEntity.class);
				ConveyorNetwork baseNetwork = base.gridContext().grid().conveyorNetwork(base.gridPos());
				helper.assertTrue(baseNetwork != null && baseNetwork.endpoints().contains(headCargo[0]),
					"le cargo de la tête est dans le réseau du vaisseau de la base");
				ConveyorNetwork fromHead = headCargo[0].gridContext().grid().conveyorNetwork(headCargo[0].gridPos());
				helper.assertTrue(fromHead != null, "réseau de convoyeurs de la tête");
				int before = TopologyTests.count(baseCargo, ModItems.STEEL_PLATE);
				ItemStack rest = fromHead.push(new ItemStack(ModItems.STEEL_PLATE, 7), headCargo[0]);
				helper.assertTrue(rest.isEmpty(), "tout est entré : reste " + rest);
				helper.assertValueEqual(TopologyTests.count(baseCargo, ModItems.STEEL_PLATE), before + 7, "plaques au cargo de la base");
				// Sans tête automatique : la tête détachée ne doit pas être remplacée (le cargo de la base a de quoi la payer).
				base.setAutoHead(false);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
			})
			.thenWaitUntil(() -> {
				helper.assertTrue(!head[0].isRemoved() && !headCargo[0].isRemoved(), "tête détachée et son cargo toujours là");
				ConveyorNetwork baseNetwork = base.gridContext().grid().conveyorNetwork(base.gridPos());
				helper.assertTrue(baseNetwork != null && !baseNetwork.endpoints().contains(headCargo[0]),
					"tête détachée : son cargo n'est plus dans le réseau de la base");
				ConveyorNetwork fromHead = headCargo[0].gridContext().grid().conveyorNetwork(headCargo[0].gridPos());
				helper.assertTrue(fromHead != null && !fromHead.endpoints().contains(baseCargo),
					"tête détachée : le cargo de la base n'est plus dans le réseau de la tête");
			})
			.thenExecute(() -> {
				head[0].discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Actions et configuration par le socle S : depuis un bloc du monde (batterie de la base) et depuis la tête (même
	 * construction : la grille de la tête est reliée par l'articulation) ; réglages par le payload générique validé
	 * (vitesse en tr/min, verrou) et propriétés.
	 */
	@GameTest(maxTicks = 200)
	public void jointActionsAndConfig(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 1);
		BatteryBlockEntity battery = helper.getBlockEntity(new BlockPos(3, 1, 2), BatteryBlockEntity.class);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				helper.assertValueEqual(act(helper, battery, base, "set_velocity", new ActionArg.Num(15.0)), ActionService.Result.OK, "set_velocity");
				helper.assertTrue(Math.abs(base.velocity() - Math.PI / 2.0) < 1.0e-12, "15 tr/min = π/2 rad/s : " + base.velocity());
				helper.assertValueEqual(act(helper, battery, base, "reverse", ActionArg.NONE), ActionService.Result.OK, "reverse");
				helper.assertTrue(base.velocity() < 0.0, "vitesse inversée");
				helper.assertValueEqual(act(helper, battery, base, "lock_toggle", ActionArg.NONE), ActionService.Result.OK, "lock_toggle");
				helper.assertTrue(base.isLocked(), "verrouillée");
				helper.assertValueEqual(PropertyRegistry.read(base, "attached").orElse(-1), 1.0, "propriété attached");
				// Depuis la tête : la construction s'étend à la grille de la base par l'articulation.
				ShipEntity head = JointTests.requireHead(helper, base);
				head.setBlockState(new BlockPos(1, 0, 0), ModBlocks.BATTERY.defaultBlockState());
			})
			.thenExecuteAfter(2, () -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				BatteryBlockEntity onHead = TopologyTests.hosted(helper, head, new BlockPos(1, 0, 0), BatteryBlockEntity.class);
				helper.assertValueEqual(act(helper, onHead, base, "lock_toggle", ActionArg.NONE), ActionService.Result.OK, "action depuis la tête");
				helper.assertTrue(!base.isLocked(), "déverrouillée depuis la tête");
				// Configuration par l'écran générique : vitesse 6 tr/min, verrou.
				ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(2, 2, 3), "joint-config");
				helper.assertTrue(BlockConfigService.open(player, base.gridContext(), base.gridPos()), "écran ouvert");
				helper.assertValueEqual(configure(player, JointBaseBlockEntity.FIELD_VELOCITY, new ConfigValue.Num(6.0)), BlockConfigService.Outcome.CHANGED,
					"vitesse réglée");
				helper.assertTrue(Math.abs(base.velocity() - 6.0 * 2.0 * Math.PI / 60.0) < 1.0e-12, "6 tr/min : " + base.velocity());
				helper.assertValueEqual(configure(player, JointBaseBlockEntity.FIELD_LOCKED, new ConfigValue.Bool(true)), BlockConfigService.Outcome.CHANGED,
					"verrou réglé");
				helper.assertTrue(base.isLocked(), "verrouillée par l'écran");
				helper.assertValueEqual(configure(player, JointBaseBlockEntity.FIELD_VELOCITY, new ConfigValue.Num(500.0)), BlockConfigService.Outcome.REFUSED,
					"hors bornes : refusé");
				player.closeContainer();
				ConstructionTests.remove(helper, player);
				head.discard();
			})
			.thenSucceed();
	}

	private static ActionService.Result act(GameTestHelper helper, com.spacecraft.content.blockentity.SEBlockEntity source, JointBaseBlockEntity target,
			String action, ActionArg arg) {
		GridContext context = source.gridContext();
		helper.assertTrue(context != null, "source hors grille");
		return ActionService.perform(context, new Agent.BlockAgent(source), new ActionSlot(new ActionTarget.BlockRef(target.blockId()), action, arg));
	}

	private static BlockConfigService.Outcome configure(ServerPlayer player, int fieldId, ConfigValue value) {
		BlockConfigService.resetRate(player);
		return BlockConfigService.onConfig(player, new BlockConfigPayload(player.containerMenu.containerId, fieldId, value));
	}

	// --- Coût (L1.5) --------------------------------------------------------------------------------------------------

	/**
	 * Coût d'une articulation (lot isolé {@code ship_perf}) : rotor du monde, en hauteur sur un pilier, portant un bloc de
	 * 13 × 12 × 13 = 2 028 blocs d'armure ; 0,2 rad/s ; moyenne de la phase des articulations (commande, balayage contre le
	 * monde — la base et le pilier sont dans la boîte balayée, chaque échantillon est donc testé —, recomposition, poses)
	 * sur 100 ticks après 60 de chauffe. Cible 0,5 ms (P9_DESIGN §19), assertion avec une marge × 3.
	 */
	@GameTest(environment = TopologyTests.SHIP_PERF, skyAccess = true, maxTicks = 600)
	public void jointLargeArmCost(GameTestHelper helper) {
		for (int y = 1; y < 24; y++) {
			helper.setBlock(new BlockPos(3, y, 3), Blocks.STONE);
		}
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 24, 3), ModBlocks.ROTOR, Direction.UP, 1);
		JointService service = JointService.get(helper.getLevel());
		int[] ticks = {-1};
		long[] total = {0L};
		long[] worst = {0L};
		helper.onEachTick(() -> {
			ClusterJoint joint = ready(helper, base);
			if (joint == null || ticks[0] >= 160) {
				return;
			}
			if (ticks[0] < 0) {
				List<ImportedBlock> arm = new ArrayList<>();
				for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(-6, 1, -6), new BlockPos(6, 12, 6))) {
					arm.add(new ImportedBlock(pos.immutable(), TopologyTests.armor(), null, null));
				}
				helper.assertTrue(joint.head().importBlocks(arm), "bras importé");
				base.setVelocity(0.2);
				ticks[0] = 0;
				return;
			}
			ticks[0]++;
			if (ticks[0] > 60) {
				total[0] += service.lastStepNanos;
				worst[0] = Math.max(worst[0], service.lastStepNanos);
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(ticks[0] >= 160, "ticks : " + ticks[0]);
			ShipEntity head = JointTests.requireHead(helper, base);
			double mean = total[0] / 100.0 / 1.0e6;
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPerf] articulation, tête de %d blocs en rotation : %.3f ms/tick en moyenne, %.3f au pire"
				+ " (θ = %.3f rad, état %s)", head.getStorage().blockCount(), mean, worst[0] / 1.0e6, base.value(), base.status()));
			helper.assertTrue(base.status() == JointBaseBlockEntity.Status.MOVING, "le bras tourne librement : " + base.status());
			helper.assertTrue(mean < 1.5, "coût moyen " + mean + " ms (cible 0,5)");
			head.discard();
		});
	}

	// --- Branchements entre lots (fusion du lot 1 avec les lots 2, 3 et 5) -------------------------------------------

	private static ActionList actions(ActionSlot... slots) {
		ActionList list = ActionList.EMPTY;
		for (int i = 0; i < slots.length; i++) {
			list = list.with(i, Optional.of(slots[i]));
		}
		return list;
	}

	private static ActionSlot slot(JointBaseBlockEntity joint, String action, ActionArg arg) {
		return new ActionSlot(new ActionTarget.BlockRef(joint.blockId()), action, arg);
	}

	private static <T extends BlockEntity> T logic(GameTestHelper helper, BlockPos pos, Block block, Direction facing, Class<T> type) {
		helper.setBlock(pos, block.defaultBlockState().setValue(SEBlock.FACING, facing));
		return helper.getBlockEntity(pos, type);
	}

	/**
	 * Lot 2 : minuterie, contrôleur d'événements et panneau de boutons pilotent un rotor du monde. La minuterie (1 s) règle
	 * 3 tr/min et le met en marche ; le contrôleur lit la propriété {@code value} en degrés (unité de l'écran et de
	 * {@code set_target}) et l'arrête à 30° (évaluation toutes les 10 ticks : au plus 10 ticks de retard) ; un bouton
	 * l'inverse et le relance.
	 */
	@GameTest(maxTicks = 400)
	public void jointActionsFromTimer(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 1);
		BatteryBlockEntity battery = helper.getBlockEntity(new BlockPos(3, 1, 2), BatteryBlockEntity.class);
		TimerBlockEntity timer = logic(helper, new BlockPos(4, 1, 2), ModBlocks.TIMER_BLOCK, Direction.EAST, TimerBlockEntity.class);
		EventControllerBlockEntity controller = logic(helper, new BlockPos(3, 1, 3), ModBlocks.EVENT_CONTROLLER, Direction.SOUTH,
			EventControllerBlockEntity.class);
		ButtonPanelBlockEntity panel = logic(helper, new BlockPos(3, 1, 1), ModBlocks.BUTTON_PANEL, Direction.NORTH, ButtonPanelBlockEntity.class);
		double rpm = 3.0;
		double[] stopped = {Double.NaN};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				base.setEnabled(false);
				helper.assertTrue(timer.setDelayTicks(20), "délai 1 s");
				timer.setActionList(0, actions(slot(base, "set_velocity", new ActionArg.Num(rpm)), slot(base, "on", ActionArg.NONE)));
				helper.assertTrue(controller.configureCondition("value", EventCondition.Comparator.AT_LEAST, 30.0, EventCondition.Combine.ANY),
					"condition du contrôleur");
				helper.assertTrue(controller.addTarget(new ActionTarget.BlockRef(base.blockId())), "cible du contrôleur");
				controller.setActionList(EventControllerBlockEntity.LIST_MET, actions(slot(base, "off", ActionArg.NONE)));
				panel.setActionList(0, actions(slot(base, "reverse", ActionArg.NONE), slot(base, "on", ActionArg.NONE)));
				helper.assertValueEqual(ActionService.perform(battery.gridContext(), new Agent.BlockAgent(battery),
					new ActionSlot(new ActionTarget.BlockRef(timer.blockId()), "start")), ActionService.Result.DEFERRED, "minuterie démarrée");
			})
			.thenWaitUntil(() -> helper.assertTrue(base.isEnabled() && base.status() == JointBaseBlockEntity.Status.MOVING,
				"minuterie : rotor en marche, en mouvement (" + base.status() + ")"))
			.thenExecute(() -> helper.assertTrue(Math.abs(base.velocity() - rpm * 2.0 * Math.PI / 60.0) < 1.0e-12,
				"minuterie : 3 tr/min = " + base.velocity() + " rad/s"))
			.thenWaitUntil(() -> helper.assertTrue(!base.isEnabled() && controller.active(), "contrôleur : rotor arrêté à 30°"))
			.thenExecute(() -> {
				stopped[0] = Math.toDegrees(base.value());
				double perTick = rpm * 6.0 / 20.0;
				helper.assertTrue(stopped[0] >= 30.0 && stopped[0] <= 30.0 + 12.0 * perTick, "arrêt peu après 30° : " + stopped[0]);
				helper.assertTrue(Math.abs(PropertyRegistry.read(base, "value").orElse(Double.NaN) - stopped[0]) < 1.0e-9,
					"propriété value en degrés");
				helper.assertTrue(Math.abs(PropertyRegistry.read(base, "rate").orElse(Double.NaN)) < 1.0e-9, "propriété rate : immobile");
				ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 1, 0), "joint-button");
				helper.assertValueEqual(panel.press(player, panel.gridContext(), 0), ButtonPanelBlockEntity.Press.DONE, "bouton 1");
				ConstructionTests.remove(helper, player);
			})
			.thenWaitUntil(() -> helper.assertTrue(base.isEnabled() && base.velocity() < 0.0 && Math.toDegrees(base.value()) < stopped[0] - 2.0,
				"bouton : rotor inversé et relancé (" + Math.toDegrees(base.value()) + "°)"))
			.thenExecute(() -> {
				timer.setActionList(0, ActionList.EMPTY);
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/**
	 * Lot 2 : terminal et barre d'outils d'un poste, sur un vaisseau qui porte un rotor. La construction s'étend à la tête
	 * par l'articulation (paire de la table des liens, extension de construction du lot S) : le terminal du poste liste la
	 * base (valeur principale {@code value}, état détaillé de l'articulation) et la lampe posée sur la tête, et inversement
	 * depuis la tête ; la barre règle la vitesse, verrouille, arrête par un groupe et éteint la lampe de la tête.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void jointsInTerminalAndToolbar(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		storage.setBlockState(JointTests.SHIP_BASE, JointTests.base(ModBlocks.ROTOR, Direction.UP));
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		// Poste de 6 cases : siège et nez au nord du pont, masse arrière posée sur le pont, devant la base du rotor (1, 1, 1).
		BlockPos seat = new BlockPos(1, 1, -1);
		Cockpits.put(storage, seat, Direction.NORTH);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 2));
		TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ServerPlayer[] pilot = new ServerPlayer[1];
		helper.startSequence()
			.thenExecute(() -> {
				// Tête complète offerte par un joueur créatif (aucun cargo à bord).
				ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 5, 1), "joint-head");
				helper.assertValueEqual(JointHeads.attachOrAdd(base, base.gridContext(), creative), JointHeads.Result.SPAWNED, "tête ajoutée");
				ConstructionTests.remove(helper, creative);
			})
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> JointTests.requireHead(helper, base).setBlockState(new BlockPos(0, 1, 0), ModBlocks.INTERIOR_LIGHT.defaultBlockState()))
			.thenExecuteAfter(2, () -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				InteriorLightBlockEntity light = TopologyTests.hosted(helper, head, new BlockPos(0, 1, 0), InteriorLightBlockEntity.class);
				CockpitBlockEntity cockpit = TopologyTests.hosted(helper, ship, seat, CockpitBlockEntity.class);
				ConstructView.Snapshot snapshot = ConstructView.snapshot(ship.gridContext(), cockpit, null);
				helper.assertValueEqual(snapshot.header().members().size(), 2, "construction : vaisseau et tête");
				TerminalEntry rotor = null;
				TerminalEntry lamp = null;
				for (TerminalEntry entry : snapshot.entries()) {
					if (entry.blockId() == base.blockId()) {
						rotor = entry;
					} else if (entry.blockId() == light.blockId()) {
						lamp = entry;
					}
				}
				helper.assertTrue(rotor != null && rotor.block() == ModBlocks.ROTOR && rotor.member() == 0, "rotor au terminal : " + rotor);
				helper.assertTrue(rotor.has(TerminalEntry.ON_OFF) && rotor.has(TerminalEntry.HAS_ACTIONS), "rotor : marche/arrêt et actions");
				helper.assertValueEqual(rotor.mainProperty(), "value", "valeur principale : angle");
				helper.assertValueEqual(rotor.status().key(), base.status().key(), "état détaillé de l'articulation");
				helper.assertTrue(lamp != null && lamp.member() == 1, "lampe de la tête au terminal (membre 1) : " + lamp);
				boolean fromHead = ConstructView.snapshot(head.gridContext(), null, null).entries().stream()
					.anyMatch(entry -> entry.blockId() == base.blockId() && entry.member() == 1);
				helper.assertTrue(fromHead, "depuis la tête : le rotor du vaisseau");

				base.addGroup("Rotors");
				cockpit.setToolbar(actions(slot(base, "set_velocity", new ActionArg.Num(6.0)), slot(base, "lock_toggle", ActionArg.NONE),
					new ActionSlot(new ActionTarget.GroupRef("Rotors"), "onoff"), new ActionSlot(new ActionTarget.BlockRef(light.blockId()), "off")));
				pilot[0] = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 5, 2), "joint-pilot");
				RateLimits.forget(pilot[0]);
				helper.assertValueEqual(ship.trySeat(pilot[0], seat), InteractionResult.SUCCESS, "assis");
				for (int i = 0; i < 4; i++) {
					ToolbarService.Trigger trigger = ToolbarService.onTrigger(pilot[0], new ToolbarTriggerPayload(ship.getId(), seat, i));
					helper.assertTrue(trigger.accepted(), "emplacement " + i + " : " + trigger);
				}
				helper.assertTrue(Math.abs(base.velocity() - 6.0 * 2.0 * Math.PI / 60.0) < 1.0e-12, "barre : 6 tr/min");
				helper.assertTrue(base.isLocked() && !base.isEnabled(), "barre : verrouillée et arrêtée par le groupe");
				helper.assertTrue(!light.isEnabled(), "barre : lampe de la tête éteinte (autre membre de la construction)");
			})
			.thenExecute(() -> {
				pilot[0].stopRiding();
				ConstructionTests.remove(helper, pilot[0]);
				JointTests.discardHead(helper, base);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Lot 3 : foreuse de vaisseau sur la tête d'un piston du monde, devant un mur de pierre de 3 couches. Foreuse arrêtée, le
	 * piston (5 m/s, plus vite que la foreuse ne creuse) est bloqué au contact ; en marche, elle dégage le terrain et le
	 * piston avance (bloqué, puis reparti à mesure que la pierre disparaît) jusqu'à sa limite de 4 blocs. Aucun bloc de la tête
	 * n'entre dans la pierre restante ; la tête n'a pas de cargo (un bloc d'armure au-dessus de la foreuse) : tout ce qui est
	 * foré passe par le piston jusqu'au cargo du monde à côté de la base (rien au sol) ; l'énergie vient aussi de la base par
	 * l'articulation. Le mur entier (3 × 3 sur 3 couches) est foré, coins compris : la foreuse fore chaque tranche de
	 * l'extérieur vers l'axe, le piston n'avance qu'une tranche dégagée (2026-10-28 ; avec le centre d'abord, il passait et
	 * laissait les côtés).
	 */
	@GameTest(maxTicks = 600)
	public void drillRigAdvancesAsTerrainCleared(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(1, 2, 3), ModBlocks.PISTON, Direction.EAST, 1);
		List<BlockPos> wall = new ArrayList<>();
		for (int x = 5; x <= 7; x++) {
			for (int y = 1; y <= 3; y++) {
				for (int z = 2; z <= 4; z++) {
					BlockPos pos = new BlockPos(x, y, z);
					helper.setBlock(pos, Blocks.STONE);
					wall.add(pos);
				}
			}
		}
		// Cargo de la base (posé par worldBase au nord, à côté de la base) : seul inventaire du réseau.
		CargoContainerBlockEntity cargo = helper.getBlockEntity(new BlockPos(1, 2, 2), CargoContainerBlockEntity.class);
		ShipToolBlockEntity[] drill = new ShipToolBlockEntity[1];
		double[] worst = {0.0};
		int[] stops = {0};
		boolean[] wasBlocked = {false};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				// Propriétaire de la tête : sans lui, sur le serveur de test (multijoueur), la foreuse ne creuse pas (revue finale, I4).
				head.setOwner(ShipToolGameTests.TOOL_OWNER, "outilleur");
				// Tête soudée : une tête en squelette ne fait passer ni objets ni gaz (le butin n'atteindrait pas la base).
				JointTests.weldHead(head);
				head.setBlockState(new BlockPos(1, 0, 0), ModBlocks.SHIP_DRILL.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
				// Bloc d'armure au-dessus de la foreuse (même gabarit qu'avec un cargo) : le piston n'avance qu'une fois le haut du
				// tunnel dégagé.
				head.setBlockState(new BlockPos(1, 1, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				base.setLimits(0.0, 4.0);
				base.setVelocity(5.0);
			})
			.thenExecuteAfter(1, () -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				drill[0] = TopologyTests.hosted(helper, head, new BlockPos(1, 0, 0), ShipToolBlockEntity.class);
				helper.onEachTick(() -> {
					ShipEntity current = JointTests.head(helper, base);
					if (current == null) {
						return;
					}
					boolean blocked = base.status() == JointBaseBlockEntity.Status.BLOCKED;
					if (blocked && !wasBlocked[0]) {
						stops[0]++;
					}
					wasBlocked[0] = blocked;
					for (BlockPos local : List.of(new BlockPos(1, 0, 0), new BlockPos(1, 1, 0))) {
						AABB hull = current.getTransform().toWorldAabb(local.getX(), local.getY(), local.getZ(), local.getX() + 1, local.getY() + 1,
							local.getZ() + 1);
						for (BlockPos stone : wall) {
							if (helper.getBlockState(stone).is(Blocks.STONE)) {
								AABB box = new AABB(helper.absolutePos(stone));
								if (hull.intersects(box.deflate(0.02))) {
									worst[0] = Math.max(worst[0], Math.min(hull.maxX, box.maxX) - Math.max(hull.minX, box.minX));
								}
							}
						}
					}
				});
			})
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.BLOCKED, "foreuse arrêtée : piston bloqué"))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(base.value() - 1.0) < 0.06, "bloqué au contact du mur : " + base.value());
				helper.assertTrue(drill[0].setContinuous(true), "foreuse en marche continue");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.AT_LIMIT, "piston à sa limite de 4 blocs"))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(base.value() - 4.0) < 1.0e-9, "extension 4 : " + base.value());
				int mined = (int) wall.stream().filter(pos -> helper.getBlockState(pos).isAir()).count();
				int cobble = TopologyTests.count(cargo, Items.COBBLESTONE);
				// Tunnel de 3 × 3, coins compris (2026-10-28) : le piston n'avance qu'une tranche entière dégagée.
				for (BlockPos stone : wall) {
					helper.assertTrue(helper.getBlockState(stone).isAir(), "tunnel de 3 × 3 foré en " + stone.toShortString());
				}
				helper.assertValueEqual(mined, wall.size(), "pierres forées");
				helper.assertValueEqual(cobble, mined, "pierre taillée au cargo de la base = pierres forées");
				helper.assertTrue(stops[0] >= 2, "le piston s'est arrêté puis a repris (" + stops[0] + " arrêts)");
				helper.assertTrue(worst[0] < 0.05, "aucune pénétration dans la pierre restante : " + worst[0]);
				// Zone du test seulement (comme noDupeHeadGrind) : au-delà, des objets lâchés par d'autres tests.
				int ground = helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds()).size();
				helper.assertValueEqual(ground, 0, "rien au sol");
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Joint] foreuse sur piston : %d pierres, %d arrêts, pénétration maximale %.3f",
					mined, stops[0], worst[0]));
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/**
	 * Limite d'articulations par groupe ({@link JointSettings#maxJointsPerCluster}, abaissée le temps d'un appel synchrone :
	 * aucun autre test ne la voit) : vaisseau à deux bases ; avec une limite de 1, la seconde tête est refusée (apparition,
	 * état « refusée » au tick de la base) ; la première détachée, la seconde apparaît ; la première ne peut alors plus se
	 * rattacher (2 > 1), puis se rattache avec une limite de 2.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void maxJointsPerClusterRefused(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 1), JointTests.base(ModBlocks.ROTOR, Direction.UP));
		storage.setBlockState(new BlockPos(2, 1, 1), JointTests.base(ModBlocks.ROTOR, Direction.UP));
		storage.setBlockState(new BlockPos(1, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 2));
		TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 1), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		JointBaseBlockEntity first = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), JointBaseBlockEntity.class);
		JointBaseBlockEntity second = TopologyTests.hosted(helper, ship, new BlockPos(2, 1, 1), JointBaseBlockEntity.class);
		first.setAutoHead(false);
		second.setAutoHead(false);
		ServerLevel level = helper.getLevel();
		int saved = JointSettings.maxJointsPerCluster;
		ServerPlayer[] creative = new ServerPlayer[1];
		helper.startSequence()
			.thenExecute(() -> {
				creative[0] = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 6, 1), "joint-limit");
				try {
					JointSettings.maxJointsPerCluster = 1;
					helper.assertValueEqual(JointHeads.attachOrAdd(first, first.gridContext(), creative[0]), JointHeads.Result.SPAWNED, "première tête");
					helper.assertValueEqual(JointHeads.attachOrAdd(second, second.gridContext(), creative[0]), JointHeads.Result.LIMIT,
						"seconde tête refusée (limite 1)");
					helper.assertTrue(JointTests.head(helper, second) == null, "aucune tête créée");
					second.setAutoHead(true);
					second.serverTick(second.gridContext());
					helper.assertValueEqual(second.status(), JointBaseBlockEntity.Status.LIMIT, "état « tête refusée » au tick de la base");
					helper.assertTrue(second.statusDetail().bad(), "alerte au terminal");
					second.setAutoHead(false);
				} finally {
					JointSettings.maxJointsPerCluster = saved;
				}
				helper.assertValueEqual(JointHeads.jointsInGroup(level, ship, null), 1, "une articulation comptée");
			})
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, first) != null, "groupe formé"))
			.thenExecute(() -> helper.assertTrue(JointHeads.detach(first, first.gridContext(), "test"), "première tête détachée"))
			.thenExecuteAfter(3, () -> {
				try {
					JointSettings.maxJointsPerCluster = 1;
					helper.assertValueEqual(JointHeads.attachOrAdd(second, second.gridContext(), creative[0]), JointHeads.Result.SPAWNED,
						"seconde tête une fois la première détachée");
					helper.assertValueEqual(JointHeads.attachAlignedResult(first, first.gridContext()), JointHeads.Result.LIMIT,
						"rattachement refusé (2 > 1)");
					helper.assertTrue(!first.hasHead(), "toujours détachée");
					JointSettings.maxJointsPerCluster = 2;
					helper.assertValueEqual(JointHeads.attachAlignedResult(first, first.gridContext()), JointHeads.Result.ATTACHED,
						"rattachée avec une limite de 2");
				} finally {
					JointSettings.maxJointsPerCluster = saved;
				}
				helper.assertValueEqual(JointHeads.jointsInGroup(level, ship, null), 2, "deux articulations comptées");
			})
			.thenExecute(() -> {
				ConstructionTests.remove(helper, creative[0]);
				JointTests.discardHead(helper, first);
				JointTests.discardHead(helper, second);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Lot 5 : plan d'un vaisseau qui porte une articulation. Le plan d'un membre ne contient que ses propres blocs : celui du
	 * vaisseau de la base garde la base (normalisée), pas la tête ni la sous-grille (autres vaisseaux) ; celui de la tête
	 * contient le bloc de tête, que la projection montre à titre indicatif (jamais posé par une soudeuse : il est créé et
	 * payé par sa base), la sous-grille restant constructible.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void blueprintOfJointShip(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(1, 3, 1), ModBlocks.ROTOR, Direction.UP, 1);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		BlockPos projectorPos = new BlockPos(5, 1, 5);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> JointTests.requireHead(helper, base).setBlockState(new BlockPos(1, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState()))
			.thenExecuteAfter(2, () -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				BlueprintData basePlan = BlueprintData.capture(UUID.randomUUID(), "Base", null, "Testeur", System.currentTimeMillis(),
					ship.getStorage(), state -> state.is(ModBlocks.PROJECTOR));
				int[] counts = new int[2];
				basePlan.forEachBlock((x, y, z, state) -> {
					if (state.is(ModBlocks.ROTOR)) {
						counts[0]++;
						helper.assertTrue(BuildStage.isComplete(state) && SEBlock.facing(state) == Direction.UP, "base normalisée : " + state);
					}
					if (state.getBlock() instanceof JointHeadBlock) {
						counts[1]++;
					}
				});
				helper.assertTrue(counts[0] == 1 && counts[1] == 0, "plan de la base : la base, sans la tête (" + counts[0] + ", " + counts[1] + ")");
				helper.assertValueEqual(basePlan.blockCount(), ship.getStorage().blockCount(), "plan de la base : ses blocs seulement");

				BlueprintData headPlan = BlueprintData.capture(UUID.randomUUID(), "Bras", null, "Testeur", System.currentTimeMillis(),
					head.getStorage(), state -> state.is(ModBlocks.PROJECTOR));
				helper.assertValueEqual(headPlan.blockCount(), 2, "plan de la tête : tête et bras");
				helper.assertTrue(!GridCells.constructible(ModBlocks.ROTOR_HEAD.defaultBlockState())
					&& GridCells.constructible(ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState()), "tête non constructible par projection");

				helper.setBlock(projectorPos.south(), ModBlocks.BATTERY);
				helper.getBlockEntity(projectorPos.south(), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
				helper.setBlock(projectorPos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
				helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class).setPlan(headPlan);
			})
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class).isProjecting(), "projection active"))
			.thenExecute(() -> {
				ProjectorBlockEntity projector = helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class);
				ProjectionCompare.Report report = projector.refreshReport();
				helper.assertValueEqual(report.total(), 2, "deux cases");
				helper.assertValueEqual(report.indicative(), 1, "case de la tête indicative");
				int[] heads = {0};
				GridContext context = projector.gridContext();
				projector.projection().forEachCell((gridPos, cell) -> {
					if (cell.planState().getBlock() instanceof JointHeadBlock) {
						heads[0]++;
						helper.assertTrue(ProjectionService.buildableAt(context, gridPos) == null, "aucune soudeuse ne pose la tête");
					}
				});
				helper.assertValueEqual(heads[0], 1, "case de tête projetée");
				projector.setPlan(null);
				JointTests.discardHead(helper, base);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- L1.8 : transit orbital -------------------------------------------------------------------------------------

	/**
	 * Transit orbital d'un vaisseau portant un rotor (groupe dynamique) vers le Nether : les deux membres arrivent, le groupe
	 * et l'articulation se reforment dans la destination (θ gardé, tête exactement articulée), et le rotor y tourne encore.
	 */
	@GameTest(environment = ORBIT_NETHER, maxTicks = 3000)
	public void rotorClusterOrbitTransit(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(2, 3, 2), ModBlocks.ROTOR, Direction.UP, 1);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		ShipEntity[] arrived = new ShipEntity[2];
		double[] before = {Double.NaN};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, base) != null, "groupe formé"))
			.thenExecute(() -> base.setTarget(0.8))
			.thenWaitUntil(() -> helper.assertTrue(Math.abs(base.value() - 0.8) < 1.0e-12, "θ = 0,8 : " + base.value()))
			.thenExecute(() -> {
				before[0] = base.value();
				OrbitGameTests.forceNether(nether, destination, true);
			})
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.size() == 2 && cluster.isDynamic(), "groupe dynamique avant le transit : " + cluster);
				UUID shipId = ship.getUUID();
				UUID headId = JointTests.requireHead(helper, base).getUUID();
				ShipEntity frame = ShipTransfer.transferCluster(cluster.members(), nether, destination, null);
				helper.assertTrue(frame != null && frame.level() == nether, "transit refusé");
				arrived[0] = (ShipEntity) nether.getEntity(shipId);
				arrived[1] = (ShipEntity) nether.getEntity(headId);
				helper.assertTrue(arrived[0] != null && arrived[1] != null, "deux membres arrivés");
				ShipCluster reformed = arrived[0].dock().cluster();
				helper.assertTrue(reformed != null && reformed.contains(arrived[1]) && reformed.hasJoints(), "groupe reformé avec l'articulation");
			})
			.thenExecuteAfter(3, () -> {
				JointBaseBlockEntity moved = TopologyTests.hosted(helper, arrived[0], JointTests.SHIP_BASE, JointBaseBlockEntity.class);
				helper.assertValueEqual(moved.value(), before[0], "θ gardé");
				double deviation = JointTests.shipHeadDeviation(arrived[1], arrived[0], moved);
				helper.assertTrue(deviation < 1.0e-6, "tête articulée dans la destination : écart " + deviation);
				moved.setVelocity(1.0);
			})
			.thenExecuteAfter(10, () -> {
				JointBaseBlockEntity moved = TopologyTests.hosted(helper, arrived[0], JointTests.SHIP_BASE, JointBaseBlockEntity.class);
				helper.assertTrue(moved.value() > before[0] + 0.1, "le rotor tourne dans le Nether : " + moved.value());
				arrived[0].discard();
				arrived[1].discard();
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

}
