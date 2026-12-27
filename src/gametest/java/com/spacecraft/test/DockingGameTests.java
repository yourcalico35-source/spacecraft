package com.spacecraft.test;

import static com.spacecraft.test.DockingTests.CONNECTOR_A;
import static com.spacecraft.test.DockingTests.CONNECTOR_B;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.block.ship.MagneticPlateBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.life.AirVentBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.block.life.VentStatus;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.menu.MachineLayout;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.dock.ShipDockState;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.scores.PlayerTeam;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Amarrage (P8_DESIGN §5, lot B, étapes B1 à B4, B6) : nouveaux blocs soudés jusqu'au palier complet ; liens sauvegardés
 * et relus, incohérence rompue, partenaire manquant (retenu puis libéré) ; connecteurs prêts puis verrouillés par la
 * touche du pilote (recalage axial exact), verrouillage automatique, recalage obstrué refusé, déverrouillage sous le seuil
 * critique ; réseaux partagés (énergie, convoyeurs depuis une station, O2 d'un vaisseau à l'autre) et plus aucun échange
 * au déverrouillage ; trains et plaques magnétiques verrouillés sur le pont d'un autre vaisseau ; droits du propriétaire.
 * Gravité des vaisseaux coupée (les vaisseaux restent où on les pose).
 */
public class DockingGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String LINKS = "spacecraft-test:docking_links";
	private static final String PROTECTION = "spacecraft-test:ship_protection";

	// --- B1 : contenu -----------------------------------------------------------------------------

	/**
	 * Connecteur, bloc de fusion et plaque magnétique : squelette posé dans le monde, soudé jusqu'au palier complet ;
	 * intégrités et seuils de P8_DESIGN §12 (plaque sans block entity : seuil = intégrité complète), masses.
	 */
	@GameTest
	public void dockingBlocksWeldToComplete(GameTestHelper helper) {
		Object[][] expected = {
			{ModBlocks.CONNECTOR, 562.0F, 462.0F, 1500.0},
			{ModBlocks.MERGE_BLOCK, 601.0F, 500.0F, 1200.0},
			{ModBlocks.MAGNETIC_PLATE, 400.0F, 400.0F, 500.0}};
		int x = 1;
		ServerPlayer welder = ConstructionTests.survivalPlayer(helper, new BlockPos(6, 1, 6));
		for (Object[] row : expected) {
			net.minecraft.world.level.block.Block block = (net.minecraft.world.level.block.Block) row[0];
			ConstructionDefinition definition = ConstructionDefinitions.get(block);
			helper.assertTrue(ConstructionDefinitions.isDeclared(block), "liste déclarée : " + block);
			helper.assertTrue(Math.abs(definition.maxIntegrity() - (float) row[1]) < 1.0e-3, "intégrité de " + block + " : "
				+ definition.maxIntegrity());
			helper.assertTrue(Math.abs(definition.criticalIntegrity() - (float) row[2]) < 1.0e-3, "seuil de " + block + " : "
				+ definition.criticalIntegrity());
			helper.assertTrue(BlockMass.of(block.defaultBlockState()) == (double) row[3], "masse de " + block);
			BlockPos target = new BlockPos(x, 1, 2);
			BlockPos pos = helper.absolutePos(target);
			GridContext context = ConstructionTests.context(helper, target);
			ConstructionTests.giveList(welder, block);
			PlayerComponentSource source = new PlayerComponentSource(welder);
			ConstructionService.PlaceResult placed = ConstructionService.placeFrame(context, pos, block.defaultBlockState(), source, welder,
				ItemStack.EMPTY);
			helper.assertTrue(placed.placed(), "squelette refusé : " + block);
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(target)), BuildStage.FRAME, "palier posé de " + block);
			ConstructionRules.WeldResult result = ConstructionTests.weld(ConstructionTests.context(helper, target), pos, source, 4000);
			helper.assertTrue(result != null && result.outcome() == ConstructionRules.WeldOutcome.COMPLETE, "soudure de " + block + " : " + result);
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(target)), BuildStage.COMPLETE, "palier final de " + block);
			helper.assertTrue(ConstructionTests.context(helper, target).isFunctional(pos), block + " fonctionnel");
			x += 2;
		}
		// Plaque : patin à la face avant (semelle collée à la face du bloc), comme un train.
		BlockState plate = ModBlocks.MAGNETIC_PLATE.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN);
		helper.assertTrue(plate.getBlock() instanceof com.spacecraft.content.block.ship.LandingGearBlock, "plaque = patin");
		helper.assertTrue(plate.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO).min(Direction.Axis.Y) == 0.0,
			"semelle au bas de la case");
		helper.assertTrue(MagneticPlateBlock.PLATE_THICKNESS == 0.25, "épaisseur de semelle");
		ConstructionTests.remove(helper, welder);
		helper.succeed();
	}

	// --- B4 : connecteurs -------------------------------------------------------------------------

	/**
	 * Deux connecteurs face à face (B décalé de 0,3 et 0,1 bloc, tourné de 3°) passent à « prêt » (état visible des deux
	 * côtés), puis la touche P du pilote de A ({@code PilotInputPayload#FLAG_TOGGLE_LOCK}) les verrouille : B, plus léger,
	 * est recalé (faces confondues à 1e-6, orientation relative axiale exacte), liens réciproques, groupe formé, état
	 * « verrouillé ».
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void connectorReadyThenLockByKey(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.simpleA();
		Cockpits.put(storageA, new BlockPos(0, 1, 0), Direction.NORTH);
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), storageA, DockingTests.simpleB(), new Vector3d(0.3, 0.0, 0.1), 3.0);
		ShipEntity a = pair.a();
		ShipEntity b = pair.b();
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 4, 3), "dock-pilot");
		helper.assertTrue(a.trySeat(pilot, new BlockPos(0, 1, 0)) == InteractionResult.SUCCESS, "le pilote doit s'asseoir");
		DockingService docking = DockingTests.docking(helper);
		boolean[] pressed = new boolean[1];
		helper.onEachTick(() -> {
			if (!pressed[0] && docking.isReady(a, CONNECTOR_A) && docking.isReady(b, CONNECTOR_B)) {
				helper.assertValueEqual(a.getBlockState(CONNECTOR_A).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.READY, "état prêt de A");
				helper.assertValueEqual(b.getBlockState(CONNECTOR_B).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.READY, "état prêt de B");
				helper.assertTrue((DockingService.hudFlags(a) & PilotStatusPayload.CONNECTOR_READY) != 0, "HUD : connecteur prêt");
				ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(a.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_LOCK));
				pressed[0] = true;
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(pressed[0], "jamais prêt");
			helper.assertTrue(DockingTests.linked(a, CONNECTOR_A, DockLink.Kind.CONNECTOR) && DockingTests.linked(b, CONNECTOR_B, DockLink.Kind.CONNECTOR),
				"liens des deux côtés");
			ShipCluster cluster = DockingTests.cluster(a);
			helper.assertTrue(cluster != null && cluster.contains(b) && cluster.isDynamic(), "groupe dynamique formé : " + cluster);
			double gap = DockingTests.faceCenter(a, CONNECTOR_A).distance(DockingTests.faceCenter(b, CONNECTOR_B));
			helper.assertTrue(gap < 1.0e-6, "faces des connecteurs confondues : écart " + gap);
			LocalTransform relative = DockingTests.relative(b, a);
			DockLink link = b.dock().linkAt(DockLink.Kind.CONNECTOR, CONNECTOR_B);
			helper.assertTrue(link.axial() && DockingTests.deviation(relative, link.transform()) < 1.0e-6, "lien axial exact");
			helper.assertTrue(Math.abs(Math.abs(relative.rotation().w()) - 1.0) < 1.0e-9, "orientation relative identité (roulis arrondi) : "
				+ relative.rotation());
			helper.assertValueEqual(a.getBlockState(CONNECTOR_A).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.LOCKED, "état verrouillé");
			helper.assertTrue((DockingService.hudFlags(a) & PilotStatusPayload.CONNECTOR_LOCKED) != 0, "HUD : connecteur verrouillé");
			helper.assertTrue(a.dock().isDocked() && b.dock().isDocked(), "drapeau DOCKED");
			pilot.stopRiding();
			ConstructionTests.remove(helper, pilot);
			a.discard();
			b.discard();
		});
	}

	/** Verrouillage automatique (réglage du connecteur de B) : verrouillé sans demande, groupe formé. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void autoLock(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		ConnectorBlockEntity connector = DockingTests.connectorEntity(pair.b(), CONNECTOR_B);
		helper.assertTrue(connector != null, "block entity du connecteur de B");
		connector.setAutoLock(true);
		helper.succeedWhen(() -> {
			helper.assertTrue(DockingTests.linked(pair.a(), CONNECTOR_A, DockLink.Kind.CONNECTOR), "verrouillage automatique");
			helper.assertTrue(DockingTests.cluster(pair.b()) != null, "groupe");
			pair.a().discard();
			pair.b().discard();
		});
	}

	/**
	 * Recalage obstrué : B devrait glisser de 0,4 bloc vers un troisième vaisseau posé à côté de lui (pénétration de 0,25 bloc
	 * après recalage) : verrouillage refusé, rien n'est déplacé ni lié.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void obstructedLockRefused(GameTestHelper helper) {
		ShipBlockStorage heavyA = DockingTests.blocks(BlockPos.ZERO, ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState(), CONNECTOR_A,
			DockingTests.connector(Direction.EAST));
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), heavyA, DockingTests.simpleB(), new Vector3d(0.05, 0.0, 0.4), 0.0);
		ShipEntity obstacle = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.armor()), new BlockPos(4, 2, 2));
		obstacle.setPose(new Vector3d(obstacle.getTransform().position()).add(0.0, 0.0, 0.25), obstacle.getTransform().rotation());
		helper.runAfterDelay(3, () -> {
			DockingService docking = DockingTests.docking(helper);
			helper.assertTrue(docking.isReady(pair.a(), CONNECTOR_A), "connecteurs prêts");
			Vector3d before = new Vector3d(pair.b().getTransform().position());
			DockingService.LockResult result = docking.lockForTests(pair.a(), CONNECTOR_A, pair.b(), CONNECTOR_B);
			helper.assertValueEqual(result, DockingService.LockResult.OBSTRUCTED, "résultat");
			helper.assertTrue(!pair.a().dock().hasLinks() && !pair.b().dock().hasLinks(), "aucun lien");
			helper.assertTrue(pair.b().getTransform().position().distance(before) == 0.0, "B n'a pas bougé");
			pair.a().discard();
			pair.b().discard();
			obstacle.discard();
			helper.succeed();
		});
	}

	/** Connecteur de B meulé sous son seuil critique : déverrouillé au passage suivant, groupe dissous. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void unlockOnGrindBelowCritical(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.1, 0.0, 0.0), 0.0);
		ServerPlayer grinder = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "dock-grinder");
		helper.runAfterDelay(3, () -> {
			DockingService docking = DockingTests.docking(helper);
			helper.assertValueEqual(docking.lockForTests(pair.a(), CONNECTOR_A, pair.b(), CONNECTOR_B), DockingService.LockResult.LOCKED, "verrouillage");
			helper.assertTrue(DockingTests.cluster(pair.a()) != null, "groupe formé");
			GridContext context = pair.b().gridContext();
			ConstructionDefinition definition = ConstructionDefinitions.get(ModBlocks.CONNECTOR);
			int ticks = 0;
			while (context.isFunctional(CONNECTOR_B) && ticks++ < 400) {
				ConstructionService.grind(context, CONNECTOR_B, ComponentSource.CREATIVE, definition.weldPerTick(ConstructionSettings.grinderSpeed), grinder);
			}
			helper.assertTrue(!context.isFunctional(CONNECTOR_B) && pair.b().getBlockState(CONNECTOR_B).getBlock() instanceof ConnectorBlock,
				"connecteur sous son seuil critique, encore en place");
		});
		helper.runAfterDelay(6, () -> {
			helper.assertTrue(!pair.a().dock().hasLinks() && !pair.b().dock().hasLinks(), "déverrouillé");
			helper.assertTrue(DockingTests.cluster(pair.a()) == null && DockingTests.cluster(pair.b()) == null, "groupe dissous");
			ConstructionTests.remove(helper, grinder);
			pair.a().discard();
			pair.b().discard();
			helper.succeed();
		});
	}

	// --- B2 : persistance -------------------------------------------------------------------------

	/** NBT du vaisseau, comme à l'écriture de son chunk. */
	static CompoundTag save(GameTestHelper helper, ShipEntity ship) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
			ship.saveWithoutId(output);
			return output.buildResult();
		}
	}

	/** Vaisseau relu de son NBT et ajouté au niveau. */
	static ShipEntity reload(GameTestHelper helper, CompoundTag saved) {
		ShipEntity loaded = new ShipEntity(ModEntities.SHIP, helper.getLevel());
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			loaded.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
		}
		helper.assertTrue(helper.getLevel().addFreshEntity(loaded), "vaisseau relu ajouté");
		return loaded;
	}

	/**
	 * Groupe sauvegardé puis rechargé (les deux vaisseaux déchargés avec leur chunk, puis relus de leur NBT) : liens relus
	 * (clé {@code dock}), groupe reformé, même transformation relative à 1e-6 près.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void dockLinkSurvivesReload(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.1, 0.0), 2.0);
		ShipEntity[] reloaded = new ShipEntity[2];
		LocalTransform[] before = new LocalTransform[1];
		helper.runAfterDelay(3, () -> {
			helper.assertValueEqual(DockingTests.docking(helper).lockForTests(pair.a(), CONNECTOR_A, pair.b(), CONNECTOR_B),
				DockingService.LockResult.LOCKED, "verrouillage");
			before[0] = DockingTests.relative(pair.b(), pair.a());
			CompoundTag savedA = save(helper, pair.a());
			CompoundTag savedB = save(helper, pair.b());
			helper.assertTrue(savedA.contains(ShipDockState.NBT_KEY) && savedB.contains(ShipDockState.NBT_KEY), "clé dock sauvegardée");
			pair.a().remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
			pair.b().remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
			reloaded[0] = reload(helper, savedA);
			reloaded[1] = reload(helper, savedB);
		});
		helper.runAfterDelay(6, () -> {
			ShipEntity a = reloaded[0];
			ShipEntity b = reloaded[1];
			helper.assertTrue(DockingTests.linked(a, CONNECTOR_A, DockLink.Kind.CONNECTOR) && DockingTests.linked(b, CONNECTOR_B, DockLink.Kind.CONNECTOR),
				"liens relus");
			ShipCluster cluster = DockingTests.cluster(a);
			helper.assertTrue(cluster != null && cluster.contains(b), "groupe reformé : " + cluster);
			double deviation = DockingTests.deviation(DockingTests.relative(b, a), before[0]);
			helper.assertTrue(deviation < 1.0e-6, "transformation relative : écart " + deviation);
			a.discard();
			b.discard();
			helper.succeed();
		});
	}

	/** Pose de B modifiée d'un bloc dans sa sauvegarde : incohérence de plus de 0,5 bloc, lien rompu des deux côtés. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void mismatchBreaksLink(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		ShipEntity[] reloaded = new ShipEntity[2];
		int[] breaks = new int[1];
		helper.runAfterDelay(3, () -> {
			DockingService docking = DockingTests.docking(helper);
			helper.assertValueEqual(docking.lockForTests(pair.a(), CONNECTOR_A, pair.b(), CONNECTOR_B), DockingService.LockResult.LOCKED, "verrouillage");
			CompoundTag savedA = save(helper, pair.a());
			CompoundTag savedB = save(helper, pair.b());
			ListTag pos = savedB.getListOrEmpty("Pos");
			ListTag shifted = new ListTag();
			shifted.add(DoubleTag.valueOf(pos.getDoubleOr(0, 0.0)));
			shifted.add(DoubleTag.valueOf(pos.getDoubleOr(1, 0.0) + 1.0));
			shifted.add(DoubleTag.valueOf(pos.getDoubleOr(2, 0.0)));
			savedB.put("Pos", shifted);
			pair.a().remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
			pair.b().remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
			breaks[0] = docking.breaks;
			reloaded[0] = reload(helper, savedA);
			reloaded[1] = reload(helper, savedB);
		});
		helper.runAfterDelay(6, () -> {
			helper.assertTrue(!reloaded[0].dock().hasLinks() && !reloaded[1].dock().hasLinks(), "lien rompu des deux côtés");
			helper.assertTrue(DockingTests.cluster(reloaded[0]) == null, "pas de groupe");
			helper.assertTrue(DockingTests.docking(helper).breaks > breaks[0], "rupture comptée");
			reloaded[0].discard();
			reloaded[1].discard();
			helper.succeed();
		});
	}

	/**
	 * Partenaire non chargé dont le registre indique un chunk non chargé : A est retenu (figé, une vitesse imposée ne le fait
	 * pas bouger), puis libéré quand le partenaire disparaît du registre (lien rompu, A repart).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 80)
	public void partnerMissingHoldsThenReleases(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		ShipEntity a = pair.a();
		Vector3d[] frozenAt = new Vector3d[1];
		helper.runAfterDelay(3, () -> {
			helper.assertValueEqual(DockingTests.docking(helper).lockForTests(a, CONNECTOR_A, pair.b(), CONNECTOR_B), DockingService.LockResult.LOCKED,
				"verrouillage");
			CompoundTag savedB = save(helper, pair.b());
			pair.b().remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
			// Registre : B est loin, dans un chunk non chargé.
			ShipEntity far = new ShipEntity(ModEntities.SHIP, helper.getLevel());
			try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
				far.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), savedB));
			}
			far.setPos(far.getX() + 50_000.0, far.getY(), far.getZ());
			ShipRegistry.get(helper.getLevel().getServer()).update(far);
		});
		helper.runAfterDelay(6, () -> {
			ShipCluster cluster = DockingTests.cluster(a);
			helper.assertTrue(cluster != null && cluster.isHeld(), "A retenu : " + cluster);
			helper.assertValueEqual(a.dock().physicsMode(a), ShipDockState.PhysicsMode.FROZEN, "A figé");
			a.setVelocity(new Vector3d(0.0, 4.0, 0.0));
			frozenAt[0] = new Vector3d(a.getTransform().position());
		});
		helper.runAfterDelay(16, () -> {
			helper.assertTrue(a.getTransform().position().distance(frozenAt[0]) == 0.0, "A retenu ne bouge pas");
			helper.assertTrue(DockingTests.linked(a, CONNECTOR_A, DockLink.Kind.CONNECTOR), "lien gardé pendant l'attente");
			ShipRegistry.get(helper.getLevel().getServer()).remove(pair.b().getUUID());
		});
		helper.runAfterDelay(22, () -> {
			helper.assertTrue(!a.dock().hasLinks() && DockingTests.cluster(a) == null, "lien rompu, A libéré");
			helper.assertTrue(a.getTransform().position().distance(frozenAt[0]) > 0.5, "A repart avec sa vitesse");
			a.discard();
			helper.succeed();
		});
	}

	/**
	 * Vie d'un lien : verrouillé, les groupes ne sont plus recomposés tant que rien ne change ; partenaire déchargé au loin : A retenu ;
	 * partenaire relu à sa place : le même lien redevient actif et le groupe se reforme avec le vaisseau relu ; connecteur du partenaire
	 * remplacé : lien rompu des deux côtés, plus de groupe. Lot seul ({@value #LINKS}) : les recompositions se comptent par niveau.
	 */
	@GameTest(environment = LINKS, skyAccess = true, maxTicks = 80)
	public void partnerComesBackThenLinkBreaks(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		ShipEntity a = pair.a();
		DockingService docking = DockingTests.docking(helper);
		int[] recompositions = new int[1];
		CompoundTag[] savedB = new CompoundTag[1];
		ShipEntity[] back = new ShipEntity[1];
		helper.startSequence()
			.thenExecuteAfter(3, () -> helper.assertValueEqual(docking.lockForTests(a, CONNECTOR_A, pair.b(), CONNECTOR_B),
				DockingService.LockResult.LOCKED, "verrouillage"))
			.thenExecuteAfter(3, () -> {
				ShipCluster cluster = DockingTests.cluster(a);
				helper.assertTrue(cluster != null && cluster.contains(pair.b()) && !cluster.isHeld(), "groupe formé : " + cluster);
				recompositions[0] = docking.recompositions;
			})
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(docking.recompositions, recompositions[0], "rien n'a changé en dix ticks : recompositions des groupes");
				savedB[0] = save(helper, pair.b());
				pair.b().remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				// Registre : B est loin, dans un chunk non chargé.
				ShipEntity far = new ShipEntity(ModEntities.SHIP, helper.getLevel());
				try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
					far.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), savedB[0]));
				}
				far.setPos(far.getX() + 50_000.0, far.getY(), far.getZ());
				ShipRegistry.get(helper.getLevel().getServer()).update(far);
			})
			.thenExecuteAfter(3, () -> {
				ShipCluster cluster = DockingTests.cluster(a);
				helper.assertTrue(cluster != null && cluster.isHeld(), "partenaire absent, A retenu : " + cluster);
				back[0] = reload(helper, savedB[0]);
			})
			.thenExecuteAfter(3, () -> {
				ShipCluster cluster = DockingTests.cluster(a);
				helper.assertTrue(cluster != null && !cluster.isHeld() && cluster.contains(back[0]) && !cluster.contains(pair.b()),
					"partenaire revenu, groupe reformé avec lui : " + cluster);
				helper.assertTrue(DockingTests.linked(a, CONNECTOR_A, DockLink.Kind.CONNECTOR) && DockingTests.linked(back[0], CONNECTOR_B,
					DockLink.Kind.CONNECTOR), "même lien");
				back[0].setBlockState(CONNECTOR_B, DockingTests.armor());
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(!a.dock().hasLinks() && !back[0].dock().hasLinks(), "connecteur remplacé : lien rompu des deux côtés");
				helper.assertTrue(DockingTests.cluster(a) == null && DockingTests.cluster(back[0]) == null, "plus de groupe");
				a.discard();
				back[0].discard();
			})
			.thenSucceed();
	}

	// --- B3 : réseaux partagés --------------------------------------------------------------------

	/**
	 * Énergie partagée : batterie chargée sur A, raffinerie (minerai en entrée) sur B. Sans lien, la raffinerie ne travaille
	 * pas ; verrouillés, elle travaille et la batterie de A se décharge ; déverrouillés, plus aucun échange (la raffinerie
	 * s'arrête, la batterie ne bouge plus). La raffinerie de B est entière (16 cases, case principale (1,2,0), posée sur l'armure).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void sharedPowerThroughConnector(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.simpleA();
		storageA.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		ShipBlockStorage storageB = DockingTests.simpleB();
		BlockPos refineryMain = new BlockPos(1, 2, 0);
		RefineryMultiCellGameTests.put(storageB, refineryMain, com.spacecraft.content.block.armor.shape.ShapeOrientation.NORTH_UP);
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), storageA, storageB, new Vector3d(0.15, 0.0, 0.0), 0.0);
		BatteryBlockEntity battery = (BatteryBlockEntity) pair.a().blockEntityHost().get(new BlockPos(0, 1, 0));
		MachineBlockEntity refinery = (MachineBlockEntity) pair.b().blockEntityHost().get(refineryMain);
		battery.setStored(BlockDefinitions.BATTERY.capacityMWh());
		refinery.setItem(MachineLayout.REFINERY.refineInput(), new ItemStack(ModItems.raw(com.spacecraft.core.OreType.COBALT), 32));
		double[] stored = new double[2];
		helper.startSequence()
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(refinery.satisfaction() == 0.0, "sans lien : la raffinerie de B n'a pas d'énergie");
				helper.assertValueEqual(DockingTests.docking(helper).lockForTests(pair.a(), CONNECTOR_A, pair.b(), CONNECTOR_B),
					DockingService.LockResult.LOCKED, "verrouillage");
				stored[0] = battery.stored();
			})
			.thenExecuteAfter(20, () -> {
				helper.assertTrue(refinery.satisfaction() > 0.99, "verrouillés : la raffinerie est alimentée par A : " + refinery.satisfaction());
				helper.assertTrue(battery.stored() < stored[0], "la batterie de A se décharge : " + battery.stored() + " / " + stored[0]);
				helper.assertTrue(Math.abs(pair.b().blockEntityHost().grid().power().lastReport().capacityMWh() - BlockDefinitions.BATTERY.capacityMWh()) < 1.0e-9,
					"bilan de B : capacité de la batterie de A");
				DockLink link = pair.a().dock().linkAt(DockLink.Kind.CONNECTOR, CONNECTOR_A);
				DockingService.get(helper.getLevel()).markDirty();
				pair.a().dock().removeLinks(candidate -> candidate == link);
				pair.b().dock().removeLinks(candidate -> candidate.kind() == DockLink.Kind.CONNECTOR);
				DockingService.get(helper.getLevel()).refreshNow();
			})
			.thenExecuteAfter(3, () -> stored[1] = battery.stored())
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(refinery.satisfaction() == 0.0, "déverrouillés : la raffinerie n'est plus alimentée");
				helper.assertTrue(Math.abs(battery.stored() - stored[1]) < 1.0e-12, "plus aucun échange : " + battery.stored() + " / " + stored[1]);
				pair.a().discard();
				pair.b().discard();
			})
			.thenSucceed();
	}

	/**
	 * Connecteur vaisseau↔station et convoyeurs partagés : minerai d'un cargo de la station (grille du monde), tiré par la
	 * raffinerie du vaisseau à travers les connecteurs. Le monde n'est jamais déplacé : le vaisseau est recalé ; groupe
	 * statique (relié au monde), vaisseau figé. La raffinerie du vaisseau est entière (16 cases) et tournée face à l'ouest : son
	 * port du bas de la façade (case (1,0,0)) touche le connecteur.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void sharedConveyorFromStation(GameTestHelper helper) {
		BlockPos cargoPos = new BlockPos(1, 2, 3);
		BlockPos stationConnector = new BlockPos(2, 2, 3);
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(stationConnector, DockingTests.connector(Direction.EAST));
		CargoContainerBlockEntity cargo = helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.raw(com.spacecraft.core.OreType.COBALT), 16));
		ShipBlockStorage shipStorage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST));
		var facingWest = com.spacecraft.content.block.armor.shape.ShapeOrientation.WEST_UP;
		BlockPos refineryMain = RefineryMultiCellGameTests.mainWithCellAt(new BlockPos(1, 0, 0), facingWest, 1, 0, 0);
		RefineryMultiCellGameTests.put(shipStorage, refineryMain, facingWest);
		helper.assertTrue(RefineryMultiCellGameTests.block().spec().connectsConveyor(facingWest, RefineryMultiCellGameTests.footprint().part(1, 0, 0), Direction.WEST),
			"port de la façade face au connecteur");
		ShipEntity ship = DockingTests.spawn(helper, shipStorage, new BlockPos(3, 2, 3));
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, -0.1), ship.getTransform().rotation());
		MachineBlockEntity refinery = (MachineBlockEntity) ship.blockEntityHost().get(refineryMain);
		BlockPos stationAbsolute = helper.absolutePos(stationConnector);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				DockingService docking = DockingTests.docking(helper);
				helper.assertTrue(docking.isReady(ship, CONNECTOR_B) && docking.isReady(null, stationAbsolute), "connecteurs prêts");
				helper.assertValueEqual(docking.lockForTests(null, stationAbsolute, ship, CONNECTOR_B), DockingService.LockResult.LOCKED, "verrouillage");
				ShipCluster cluster = DockingTests.cluster(ship);
				helper.assertTrue(cluster != null && cluster.isStatic() && cluster.isWorldLinked(), "groupe statique relié au monde : " + cluster);
				helper.assertValueEqual(ship.dock().physicsMode(ship), ShipDockState.PhysicsMode.FROZEN, "vaisseau figé");
				helper.assertValueEqual(helper.getBlockState(stationConnector).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.LOCKED,
					"connecteur du monde verrouillé");
				double gap = DockingTests.faceCenter(ship, CONNECTOR_B).distance(stationAbsolute.getX() + 1.0, stationAbsolute.getY() + 0.5,
					stationAbsolute.getZ() + 0.5);
				helper.assertTrue(gap < 1.0e-6, "vaisseau recalé sur le connecteur du monde : " + gap);
			})
			.thenWaitUntil(() -> {
				int pulled = refinery.getItem(MachineLayout.REFINERY.refineInput()).getCount();
				helper.assertTrue(pulled > 0, "minerai pas encore tiré");
			})
			.thenExecute(() -> {
				int left = cargo.getItem(0).getCount();
				int taken = refinery.getItem(MachineLayout.REFINERY.refineInput()).getCount();
				helper.assertValueEqual(left + taken, 16, "minerai conservé (station + raffinerie)");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * O2 partagé : bouche d'aération de B (coquille étanche) reliée par connecteur au réservoir de A, alimentée aussi en
	 * énergie par la batterie de A. Sans lien : « aucune réserve » ; verrouillés : la pièce de B se remplit, le réservoir de
	 * A se vide d'autant ; déverrouillés : plus rien ne passe.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 160)
	public void sharedOxygenThroughConnector(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.blocks(BlockPos.ZERO, ModBlocks.OXYGEN_TANK.defaultBlockState(), CONNECTOR_A,
			DockingTests.connector(Direction.EAST), new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		// B : coquille 4×4×4 (pièce de 2×2×2), bouche dans la paroi ouest tournée vers l'intérieur, connecteur dehors.
		ShipBlockStorage storageB = new ShipBlockStorage();
		for (int x = 0; x < 4; x++) {
			for (int y = 0; y < 4; y++) {
				for (int z = 0; z < 4; z++) {
					if (x == 0 || x == 3 || y == 0 || y == 3 || z == 0 || z == 3) {
						storageB.setBlockState(new BlockPos(x, y, z), DockingTests.armor());
					}
				}
			}
		}
		BlockPos vent = new BlockPos(0, 1, 1);
		BlockPos connectorB = new BlockPos(-1, 1, 1);
		storageB.setBlockState(vent, ModBlocks.AIR_VENT.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		storageB.setBlockState(connectorB, DockingTests.connector(Direction.WEST));
		ShipEntity a = DockingTests.spawn(helper, storageA, new BlockPos(0, 3, 2));
		// Connecteur de B (local −1,1,1) contre celui de A (monde : A + (1,0,0)) : B en A + (3, −1, −1).
		ShipEntity b = DockingTests.spawn(helper, storageB, new BlockPos(3, 2, 1));
		b.setPose(new Vector3d(b.getTransform().position()).add(0.2, 0.0, 0.0), b.getTransform().rotation());
		GasTankBlockEntity tank = (GasTankBlockEntity) a.blockEntityHost().get(BlockPos.ZERO);
		tank.setGasAmount(GasType.OXYGEN, 50_000.0);
		((BatteryBlockEntity) a.blockEntityHost().get(new BlockPos(0, 1, 0))).setStored(BlockDefinitions.BATTERY.capacityMWh());
		AirVentBlockEntity airVent = (AirVentBlockEntity) b.blockEntityHost().get(vent);
		double[] litres = new double[2];
		helper.startSequence()
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(airVent.status(), VentStatus.NO_NETWORK, "sans lien : aucune réserve d'O2");
				helper.assertValueEqual(DockingTests.docking(helper).lockForTests(a, CONNECTOR_A, b, connectorB), DockingService.LockResult.LOCKED,
					"verrouillage");
				litres[0] = tank.litres();
			})
			.thenExecuteAfter(20, () -> {
				helper.assertValueEqual(airVent.status(), VentStatus.PRESSURIZING, "verrouillés : la bouche de B pompe");
				helper.assertTrue(tank.litres() < litres[0], "le réservoir de A se vide : " + tank.litres());
				DockingService docking = DockingTests.docking(helper);
				DockLink link = a.dock().linkAt(DockLink.Kind.CONNECTOR, CONNECTOR_A);
				a.dock().removeLinks(candidate -> candidate == link);
				b.dock().removeLinks(candidate -> candidate.kind() == DockLink.Kind.CONNECTOR);
				docking.refreshNow();
			})
			.thenExecuteAfter(3, () -> litres[1] = tank.litres())
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(airVent.status() != VentStatus.PRESSURIZING, "déverrouillés : la bouche s'arrête (" + airVent.status() + ")");
				helper.assertTrue(Math.abs(tank.litres() - litres[1]) < 1.0e-9, "plus aucun échange : " + tank.litres() + " / " + litres[1]);
				a.discard();
				b.discard();
			})
			.thenSucceed();
	}

	// --- B6 : trains et plaques sur un vaisseau -------------------------------------------------

	private static void gearOnDeck(GameTestHelper helper, BlockState pad) {
		gearOnDeck(helper, DockingTests.blocks(BlockPos.ZERO, pad), new BlockPos(0, 1, 0));
	}

	/**
	 * Petit vaisseau de patin principal en (0, 0, 0), tourné vers le bas, et de poste de pilotage en {@code seat}, posé sur le pont d'un
	 * autre : verrouillé par un seul lien, emporté à 20 m/s, libéré par son pilote.
	 */
	static void gearOnDeck(GameTestHelper helper, ShipBlockStorage smallStorage, BlockPos seat) {
		BlockState pad = smallStorage.getBlockState(BlockPos.ZERO);
		ShipBlockStorage deck = new ShipBlockStorage();
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 5; z++) {
				deck.setBlockState(new BlockPos(x, 0, z), DockingTests.armor());
			}
		}
		ShipEntity carrier = DockingTests.spawn(helper, deck, new BlockPos(1, 1, 1));
		Cockpits.put(smallStorage, seat, Direction.NORTH);
		ShipEntity small = DockingTests.spawn(helper, smallStorage, new BlockPos(3, 2, 3));
		small.wakeUp();
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 4, 3), "gear-pilot");
		helper.assertTrue(small.trySeat(pilot, seat) == InteractionResult.SUCCESS, "le pilote du petit vaisseau s'assoit");
		LocalTransform[] locked = new LocalTransform[1];
		double[] worst = new double[1];
		int[] followed = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(small, BlockPos.ZERO, DockLink.Kind.GEAR), "patin pas encore verrouillé"))
			.thenExecute(() -> {
				DockLink gearLink = small.dock().linkAt(DockLink.Kind.GEAR, BlockPos.ZERO);
				helper.assertTrue(small.dock().links().size() == 1 && carrier.dock().links().size() == 1, "un seul lien : " + small.dock().links());
				helper.assertTrue(DockingTests.linked(carrier, gearLink.otherPos(), DockLink.Kind.GEAR), "lien réciproque chez le porteur");
				helper.assertValueEqual(gearLink.mode(), DockLink.LockMode.AUTO, "verrouillage automatique d'atterrissage");
				helper.assertValueEqual(gearLink.side(), DockLink.GearSide.PAD, "côté du patin noté");
				helper.assertValueEqual(carrier.dock().linkAt(DockLink.Kind.GEAR, gearLink.otherPos()).side(), DockLink.GearSide.DECK,
					"côté du pont noté chez le porteur");
				ShipCluster cluster = DockingTests.cluster(small);
				helper.assertTrue(cluster != null && cluster.frame() == carrier && cluster.isDynamic(), "groupe porté par le porteur : " + cluster);
				helper.assertTrue((DockingService.hudFlags(small) & PilotStatusPayload.GEAR_LOCKED) != 0, "HUD : train verrouillé");
				locked[0] = DockingTests.relative(small, carrier);
				carrier.setVelocity(new Vector3d(0.0, 20.0, 0.0));
				helper.onEachTick(() -> {
					if (locked[0] != null && DockingTests.cluster(small) != null) {
						worst[0] = Math.max(worst[0], DockingTests.deviation(DockingTests.relative(small, carrier), locked[0]));
						followed[0]++;
					}
				});
			})
			.thenExecuteAfter(15, () -> {
				double tolerance = DockingTests.precision(carrier);
				helper.assertTrue(followed[0] >= 10 && worst[0] < tolerance, "le petit suit le porteur à 20 m/s : écart " + worst[0] + " sur "
					+ followed[0] + " ticks (tolérance " + tolerance + ")");
				helper.assertTrue(small.getVelocity().y() > 19.0, "vitesse du petit : " + small.getVelocity());
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Docking] patin %s : écart maximal %.3e bloc sur %d ticks",
					pad.getBlock(), worst[0], followed[0]));
				// Entrée du pilote du petit : déverrouillage (pas celle du porteur).
				small.applyPilotInput(new PilotInput(0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F), false);
			})
			.thenExecuteAfter(2, () -> {
				locked[0] = null;
				helper.assertTrue(!small.dock().hasLinks() && !carrier.dock().hasLinks(), "déverrouillé par le pilote du petit");
				helper.assertTrue(DockingTests.cluster(small) == null, "groupe dissous");
				carrier.setVelocity(new Vector3d());
			})
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(small.getTransform().position().y() - carrier.getTransform().position().y() > 3.0,
					"le petit continue seul : il ne suit plus le porteur arrêté");
				pilot.stopRiding();
				ConstructionTests.remove(helper, pilot);
				small.discard();
				carrier.discard();
			})
			.thenSucceed();
	}

	/** Train d'atterrissage posé sur le pont d'un autre vaisseau : verrouillé en 5 ticks, emporté à 20 m/s, libéré par son pilote. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void gearLocksOnShipDeck(GameTestHelper helper) {
		gearOnDeck(helper, ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
	}

	/** Même scénario avec une plaque magnétique. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void magneticPlateLocksOnShipDeck(GameTestHelper helper) {
		gearOnDeck(helper, ModBlocks.MAGNETIC_PLATE.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
	}

	/** Ticks de commande du pilote pendant lesquels un verrou posé à la main doit tenir. */
	private static final int HELD_INPUT_TICKS = 20;

	/**
	 * Remorquage, règle (a) : un verrou posé avec P tient jusqu'au prochain P, même quand le pilote vole. Plaque du petit vaisseau
	 * (sans propriétaire, comme le porteur) verrouillée automatiquement à l'atterrissage, puis libérée par P (suspendue : elle ne se
	 * reverrouille pas toute seule) ; P la reverrouille à la main ({@code MANUAL}) ; {@value #HELD_INPUT_TICKS} ticks d'entrée non
	 * nulle du pilote, porteur lancé à 4 m/s : toujours liée, le petit suit le porteur ; P la libère.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 200)
	public void manualGearLockSurvivesPilotInput(GameTestHelper helper) {
		ShipEntity carrier = DockingTests.spawn(helper, deck(5), new BlockPos(1, 1, 1));
		ShipBlockStorage smallStorage = DockingTests.blocks(BlockPos.ZERO, ModBlocks.MAGNETIC_PLATE.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
		Cockpits.put(smallStorage, new BlockPos(0, 1, 0), Direction.NORTH);
		ShipEntity small = DockingTests.spawn(helper, smallStorage, new BlockPos(3, 2, 3));
		small.wakeUp();
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 4, 3), "gear-manual");
		helper.assertTrue(small.trySeat(pilot, new BlockPos(0, 1, 0)) == InteractionResult.SUCCESS, "le pilote du petit vaisseau s'assoit");
		Runnable key = () -> ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(small.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_LOCK));
		LocalTransform[] locked = new LocalTransform[1];
		double[] worst = new double[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(small, BlockPos.ZERO, DockLink.Kind.GEAR), "plaque pas encore verrouillée"))
			.thenExecute(() -> {
				helper.assertValueEqual(small.dock().linkAt(DockLink.Kind.GEAR, BlockPos.ZERO).mode(), DockLink.LockMode.AUTO, "verrouillage automatique");
				key.run();
			})
			.thenWaitUntil(() -> helper.assertTrue(!small.dock().hasLinks() && !carrier.dock().hasLinks(), "libérée par la touche P"))
			.thenWaitUntil(() -> helper.assertTrue((DockingService.hudFlags(small) & PilotStatusPayload.GEAR_READY) != 0, "plaque au contact, « prête »"))
			.thenExecuteAfter(ShipSettings.parkTicks + 2, () -> {
				helper.assertTrue(!small.dock().hasLinks(), "suspendue : pas de reverrouillage automatique");
				key.run();
			})
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(small, BlockPos.ZERO, DockLink.Kind.GEAR), "P ne reverrouille pas la plaque"))
			.thenExecute(() -> {
				DockLink link = small.dock().linkAt(DockLink.Kind.GEAR, BlockPos.ZERO);
				helper.assertValueEqual(link.mode(), DockLink.LockMode.MANUAL, "verrou posé à la main");
				helper.assertValueEqual(link.side(), DockLink.GearSide.PAD, "côté du patin");
				DockLink deckLink = carrier.dock().linkAt(DockLink.Kind.GEAR, link.otherPos());
				helper.assertTrue(deckLink != null && deckLink.mode() == DockLink.LockMode.MANUAL && deckLink.side() == DockLink.GearSide.DECK,
					"lien réciproque du pont : " + deckLink);
				carrier.setVelocity(new Vector3d(0.0, 4.0, 0.0));
			})
			.thenExecuteAfter(2, () -> locked[0] = DockingTests.relative(small, carrier))
			.thenExecuteFor(HELD_INPUT_TICKS, () -> {
				small.applyPilotInput(new PilotInput(0.0F, 1.0F, 1.0F, 0.0F, 0.0F, 0.0F), false);
				helper.assertTrue(DockingTests.linked(small, BlockPos.ZERO, DockLink.Kind.GEAR) && carrier.dock().hasLinks(),
					"le verrou posé à la main a sauté à la commande du pilote");
				ShipCluster cluster = DockingTests.cluster(small);
				helper.assertTrue(cluster != null && cluster.contains(carrier) && cluster.isDynamic(), "groupe gardé : " + cluster);
				worst[0] = Math.max(worst[0], DockingTests.deviation(DockingTests.relative(small, carrier), locked[0]));
			})
			.thenExecute(() -> {
				double tolerance = DockingTests.precision(carrier);
				helper.assertTrue(worst[0] < tolerance, "le petit suit le porteur : écart " + worst[0] + " (tolérance " + tolerance + ")");
				helper.assertTrue(small.getVelocity().y() > 3.5, "vitesse du petit : " + small.getVelocity());
				key.run();
			})
			.thenWaitUntil(() -> helper.assertTrue(!small.dock().hasLinks() && !carrier.dock().hasLinks(), "P libère le verrou posé à la main"))
			.thenExecute(() -> {
				helper.assertTrue(DockingTests.cluster(small) == null, "groupe dissous");
				pilot.stopRiding();
				ConstructionTests.remove(helper, pilot);
				small.discard();
				carrier.discard();
			})
			.thenSucceed();
	}

	/**
	 * Train verrouillé sur un autre vaisseau, libéré par la touche P de son pilote (2026-12-02) : rien ne bouge, et le train,
	 * toujours au contact (« prêt »), ne se reverrouille pas pendant plus de {@code 3 × parkTicks} ticks. Au tick de la touche,
	 * les groupes ne sont recomposés qu'après le balayage des patins : le vaisseau du train, membre non simulé du groupe
	 * (porteur plus lourd, station ancrée), ou repère qui écarte le porteur comme membre du même groupe (porteur plus léger),
	 * n'était pas sondé ; l'inhibition tombait et le train se reverrouillait {@code parkTicks} ticks plus tard.
	 */
	private static void gearUnlockedByKeyStaysFree(GameTestHelper helper, ShipBlockStorage deck, BlockPos deckOrigin, boolean anchored,
			boolean gearFrame, String name) {
		gearUnlockedByKeyStaysFree(helper, DockingTests.blocks(BlockPos.ZERO, ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN)),
			new BlockPos(0, 1, 0), deck, deckOrigin, anchored, gearFrame, name);
	}

	/** Même scénario, avec le petit vaisseau et la place de son poste ({@link #gearOnDeck(GameTestHelper, ShipBlockStorage, BlockPos)}). */
	static void gearUnlockedByKeyStaysFree(GameTestHelper helper, ShipBlockStorage smallStorage, BlockPos seat, ShipBlockStorage deck, BlockPos deckOrigin,
			boolean anchored, boolean gearFrame, String name) {
		ShipEntity carrier = DockingTests.spawn(helper, deck, deckOrigin);
		carrier.setAnchored(anchored);
		Cockpits.put(smallStorage, seat, Direction.NORTH);
		ShipEntity small = DockingTests.spawn(helper, smallStorage, new BlockPos(3, 2, 3));
		small.wakeUp();
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 4, 3), name);
		helper.assertTrue(small.trySeat(pilot, seat) == InteractionResult.SUCCESS, "le pilote du vaisseau du train s'assoit");
		LocalTransform[] poses = new LocalTransform[2];
		boolean[] readySeen = new boolean[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(small, BlockPos.ZERO, DockLink.Kind.GEAR), "train pas encore verrouillé"))
			.thenExecute(() -> {
				ShipCluster cluster = DockingTests.cluster(small);
				helper.assertTrue(cluster != null && cluster.frame() == (gearFrame ? small : carrier) && cluster.isDynamic() == !anchored,
					"groupe : " + cluster + " (masses " + small.getMass() + " / " + carrier.getMass() + ")");
				poses[0] = JointTests.worldOf(small);
				poses[1] = JointTests.worldOf(carrier);
				ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(small.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_LOCK));
			})
			.thenWaitUntil(() -> helper.assertTrue(!small.dock().hasLinks() && !carrier.dock().hasLinks(), "libéré par la touche P"))
			.thenExecuteFor(3 * ShipSettings.parkTicks + 5, () -> {
				helper.assertTrue(!small.dock().hasLinks() && DockingTests.cluster(small) == null, "train reverrouillé après la touche P");
				readySeen[0] |= (DockingService.hudFlags(small) & PilotStatusPayload.GEAR_READY) != 0;
				double smallDeviation = poses[0].maxDeviation(JointTests.worldOf(small), new Vector3d(-3.0), new Vector3d(3.0));
				double carrierDeviation = poses[1].maxDeviation(JointTests.worldOf(carrier), new Vector3d(-3.0), new Vector3d(3.0));
				helper.assertTrue(smallDeviation < 1.0e-6 && carrierDeviation < 1.0e-6, "rien ne bouge : écarts " + smallDeviation + " / " + carrierDeviation);
			})
			.thenExecute(() -> {
				helper.assertTrue(readySeen[0], "train toujours au contact : « prêt », sans se reverrouiller");
				pilot.stopRiding();
				ConstructionTests.remove(helper, pilot);
				small.discard();
				carrier.discard();
			})
			.thenSucceed();
	}

	/** Pont de {@code size} × {@code size} blocs d'armure légère. */
	static ShipBlockStorage deck(int size) {
		ShipBlockStorage deck = new ShipBlockStorage();
		for (int x = 0; x < size; x++) {
			for (int z = 0; z < size; z++) {
				deck.setBlockState(new BlockPos(x, 0, z), DockingTests.armor());
			}
		}
		return deck;
	}

	/** Porteur plus lourd, groupe dynamique : le vaisseau du train, membre non simulé, n'était pas balayé. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void gearUnlockedByKeyOnHeavierShipStaysFree(GameTestHelper helper) {
		gearUnlockedByKeyStaysFree(helper, deck(5), new BlockPos(1, 1, 1), false, false, "gear-key-heavy");
	}

	/** Porteur plus léger (un bloc), groupe dynamique : le vaisseau du train, repère, écartait le porteur (même groupe). */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void gearUnlockedByKeyOnLighterShipStaysFree(GameTestHelper helper) {
		gearUnlockedByKeyStaysFree(helper, deck(1), new BlockPos(3, 1, 3), false, true, "gear-key-light");
	}

	/** Station ancrée, groupe statique : le vaisseau du train n'était pas balayé. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void gearUnlockedByKeyOnStationStaysFree(GameTestHelper helper) {
		gearUnlockedByKeyStaysFree(helper, deck(5), new BlockPos(1, 1, 1), true, false, "gear-key-station");
	}

	/** Écart du porteur (blocs vers l'est) : hors de portée du train (boîte gonflée d'un bloc), dans la structure du test. */
	private static final double CARRIER_AWAY = 5.0;
	/** Ticks d'écart du porteur. */
	private static final int AWAY_TICKS = 5;
	/** Marge du reverrouillage après le retour, au-delà de {@code parkTicks}. */
	private static final int RELOCK_MARGIN = 5;

	/**
	 * La suspension finit par tomber (2026-12-02) : train verrouillé sur un pont plus lourd, libéré par la touche P, il ne se
	 * reverrouille pas au contact ; le porteur s'écarte hors de portée ({@value #CARRIER_AWAY} blocs, pose imposée) pendant
	 * {@value #AWAY_TICKS} ticks puis revient à sa place : le train se reverrouille dans {@code parkTicks} +
	 * {@value #RELOCK_MARGIN} ticks. {@code asleep} : le vaisseau du train dort pendant l'écart, jamais balayé ; la suspension
	 * tombe parce que sa boîte gonflée d'un bloc ne recoupe plus celle du porteur (avant, elle restait, et le train ne se
	 * reverrouillait plus jamais). Sinon, il est tenu éveillé : balayé, il trouve la paire sans contact.
	 */
	private static void gearRelocksAfterCarrierLeaves(GameTestHelper helper, boolean asleep, String name) {
		ShipEntity carrier = DockingTests.spawn(helper, deck(3), new BlockPos(0, 1, 0));
		ShipEntity small = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO,
			ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN)), new BlockPos(1, 2, 1));
		small.wakeUp();
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), name);
		DockingService docking = DockingTests.docking(helper);
		Vector3d[] rest = new Vector3d[1];
		Quaterniond[] restRotation = new Quaterniond[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(small, BlockPos.ZERO, DockLink.Kind.GEAR), "train pas encore verrouillé"))
			.thenExecute(() -> docking.requestLockKey(small, player))
			.thenWaitUntil(() -> helper.assertTrue(!small.dock().hasLinks() && !carrier.dock().hasLinks(), "libéré par la touche P"))
			.thenExecute(() -> {
				if (asleep) {
					small.stopMotion();
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(!asleep || small.isAsleep(), "vaisseau du train endormi"))
			.thenExecuteAfter(ShipSettings.parkTicks + 2, () -> {
				helper.assertTrue(!small.dock().hasLinks(), "pas de reverrouillage au contact");
				rest[0] = new Vector3d(carrier.getTransform().position());
				restRotation[0] = new Quaterniond(carrier.getTransform().rotation());
				carrier.setPose(new Vector3d(rest[0]).add(CARRIER_AWAY, 0.0, 0.0), restRotation[0]);
			})
			.thenExecuteFor(AWAY_TICKS, () -> {
				if (asleep) {
					helper.assertTrue(small.isAsleep(), "vaisseau du train endormi pendant l'écart");
				} else {
					small.wakeUp();
				}
				helper.assertTrue(!small.dock().hasLinks(), "libre pendant l'écart");
			})
			.thenExecute(() -> {
				carrier.setPose(rest[0], restRotation[0]);
				carrier.stopMotion();
				small.wakeUp();
			})
			.thenExecuteAfter(ShipSettings.parkTicks + RELOCK_MARGIN, () -> {
				helper.assertTrue(DockingTests.linked(small, BlockPos.ZERO, DockLink.Kind.GEAR), "train reverrouillé après l'écart du porteur");
				ConstructionTests.remove(helper, player);
				small.discard();
				carrier.discard();
			})
			.thenSucceed();
	}

	/** Vaisseau du train tenu éveillé pendant l'écart : balayé, il trouve la paire sans contact. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 160)
	public void gearRelocksAfterCarrierLeavesAwake(GameTestHelper helper) {
		gearRelocksAfterCarrierLeaves(helper, false, "gear-relock-awake");
	}

	/** Vaisseau du train endormi pendant l'écart, jamais balayé : la suspension tombe hors de portée. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 160)
	public void gearRelocksAfterCarrierLeavesWhileGearShipSleeps(GameTestHelper helper) {
		gearRelocksAfterCarrierLeaves(helper, true, "gear-relock-asleep");
	}

	// --- Droits du propriétaire -------------------------------------------------------------------

	/**
	 * Protection active : A appartient à un joueur, B à un autre (sans équipe commune). Le propriétaire de B ne peut pas
	 * verrouiller sur A (refusé), et le verrouillage automatique demandé par le seul connecteur de A n'engage pas B ; une
	 * fois les deux propriétaires dans la même équipe, le verrouillage automatique se fait ; le propriétaire de B peut
	 * déverrouiller (il libère son vaisseau).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 100)
	public void ownerRulesApplyToDocking(GameTestHelper helper) {
		ServerPlayer ownerA = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "dock-owner-a");
		ServerPlayer ownerB = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 1, 1), "dock-owner-b");
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		pair.a().setOwner(ownerA.getUUID(), ownerA.getScoreboardName());
		pair.b().setOwner(ownerB.getUUID(), ownerB.getScoreboardName());
		ConnectorBlockEntity connectorA = DockingTests.connectorEntity(pair.a(), CONNECTOR_A);
		PlayerTeam[] team = new PlayerTeam[1];
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				DockingService docking = DockingTests.docking(helper);
				helper.assertTrue(docking.isReady(pair.b(), CONNECTOR_B), "connecteurs prêts");
				docking.requestToggle(pair.b().gridContext(), CONNECTOR_B, ownerB);
				connectorA.setAutoLock(true);
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(!pair.a().dock().hasLinks() && !pair.b().dock().hasLinks(),
					"ni la demande d'un inconnu ni le verrouillage automatique d'un seul côté ne lient les vaisseaux");
				var scoreboard = helper.getLevel().getScoreboard();
				team[0] = scoreboard.addPlayerTeam("dock-crew-" + Integer.toHexString(System.identityHashCode(pair)));
				scoreboard.addPlayerToTeam(ownerA.getScoreboardName(), team[0]);
				scoreboard.addPlayerToTeam(ownerB.getScoreboardName(), team[0]);
			})
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(pair.a(), CONNECTOR_A, DockLink.Kind.CONNECTOR), "même équipage : verrouillage automatique"))
			.thenExecute(() -> {
				connectorA.setAutoLock(false);
				helper.getLevel().getScoreboard().removePlayerTeam(team[0]);
				DockingTests.docking(helper).requestToggle(pair.b().gridContext(), CONNECTOR_B, ownerB);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(!pair.a().dock().hasLinks() && !pair.b().dock().hasLinks(), "le propriétaire de B libère son vaisseau");
				ConstructionTests.remove(helper, ownerA);
				ConstructionTests.remove(helper, ownerB);
				pair.a().discard();
				pair.b().discard();
			})
			.thenSucceed();
	}
}
