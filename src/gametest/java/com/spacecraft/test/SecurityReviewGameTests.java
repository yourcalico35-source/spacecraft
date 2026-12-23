package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponRules;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionListService;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.GridKey;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.logic.program.ProgramScheduler;
import com.spacecraft.logic.program.ProgramSettings;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.RemoteAccess;
import com.spacecraft.logic.terminal.TerminalAnchor;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.script.ScriptError;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.tools.ShipToolBlockEntity;
import com.spacecraft.tools.ShipToolStatus;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import org.joml.Vector3d;

/**
 * Revue de sécurité finale de P9 : scénarios d'attaque et garde-fous.
 * <ul>
 *   <li>B1 : une armure collée à la base d'un autre (même grille statique) ou un amarrage ne donne aucun pouvoir sur ses
 *       blocs — actions refusées, édition refusée, lectures du programme et du terminal masquées ; bouton « utilisable par
 *       tous » aux droits de son propriétaire, jamais plus ;</li>
 *   <li>B2 : une base d'articulation ne capture jamais la tête libre du vaisseau d'un autre ;</li>
 *   <li>I2, I3 : files par propriétaire du bloc programmable, quota de la file différée par construction ;</li>
 *   <li>I4, I5 : blocs désassemblés au propriétaire du vaisseau ; outils et armes sans propriétaire inertes ; entités
 *       passives et protections ; pas d'attaquant « joueur » pour une arme sans pilote ;</li>
 *   <li>I6 : plans bornés en sections, copies partagées, garde contre l'écrasement, temporaires orphelins, budget des bilans ;</li>
 *   <li>I7 : accès à distance du terminal revérifié.</li>
 * </ul>
 */
public class SecurityReviewGameTests {
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String FAIRNESS = "spacecraft-test:program_fairness";

	/** « Mod de protection » de test : positions monde dont la casse est refusée (armes contre une ferme protégée). */
	private static final Set<BlockPos> DENIED_BREAK = ConcurrentHashMap.newKeySet();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> !DENIED_BREAK.contains(pos));
	}

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	private static BlockState facing(Block block, Direction direction) {
		return block.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	private static <T extends SEBlockEntity> T place(GameTestHelper helper, BlockPos pos, BlockState state, Class<T> type, @org.jspecify.annotations.Nullable UUID placer) {
		helper.setBlock(pos, state);
		T blockEntity = helper.getBlockEntity(pos, type);
		blockEntity.setPlacer(placer);
		return blockEntity;
	}

	private static BatteryBlockEntity battery(GameTestHelper helper, BlockPos pos, @org.jspecify.annotations.Nullable UUID placer) {
		BatteryBlockEntity battery = place(helper, pos, ModBlocks.BATTERY.defaultBlockState(), BatteryBlockEntity.class, placer);
		battery.setStored(battery.capacity());
		return battery;
	}

	private static ActionSlot slot(SEBlockEntity target, String action) {
		return new ActionSlot(new ActionTarget.BlockRef(target.blockId()), action);
	}

	private static ActionList list(ActionSlot... slots) {
		ActionList list = ActionList.EMPTY;
		for (int i = 0; i < slots.length; i++) {
			list = list.with(i, Optional.of(slots[i]));
		}
		return list;
	}

	private static LongOpenHashSet ids(ConstructView.Snapshot snapshot) {
		LongOpenHashSet ids = new LongOpenHashSet();
		for (TerminalEntry entry : snapshot.entries()) {
			ids.add(entry.blockId());
		}
		return ids;
	}

	// --- B1 : grille statique partagée ------------------------------------------------------------------------------

	/**
	 * Le joueur A colle ses blocs (batterie, minuterie, bloc programmable) contre la base de B (batterie « Batterie B »,
	 * cargo, bouton) : une seule grille statique, une seule construction. Protection active : la minuterie et le terminal de A
	 * ne commandent pas la batterie de B (sa propre batterie, si), un groupe partagé n'agit que sur ses blocs, l'édition d'une
	 * liste visant B est refusée, le terminal de A ne liste ni les blocs ni les groupes de B, le programme de A ne trouve
	 * aucun bloc de B (nom, type, groupe) ; le bouton privé de B est refusé à A, et « utilisable par tous » il agit aux droits
	 * de B : sur la batterie de B, jamais sur celle de A.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 120)
	public void staticGridAttackRefused(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerPlayer playerA = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(5, 1, 5), uniqueName("attacker"));
		ServerPlayer playerB = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), uniqueName("victim"));
		UUID a = playerA.getUUID();
		UUID b = playerB.getUUID();
		BatteryBlockEntity batteryB = battery(helper, new BlockPos(1, 1, 1), b);
		batteryB.setCustomName("Batterie B");
		batteryB.addGroup("Base");
		batteryB.addGroup("Secret");
		CargoContainerBlockEntity cargoB = place(helper, new BlockPos(1, 1, 2), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(),
			CargoContainerBlockEntity.class, b);
		cargoB.setCustomName("Cargo B");
		cargoB.setItem(0, new ItemStack(Items.DIAMOND, 5));
		ButtonPanelBlockEntity panelB = place(helper, new BlockPos(0, 1, 1), facing(ModBlocks.BUTTON_PANEL, Direction.NORTH),
			ButtonPanelBlockEntity.class, b);
		BatteryBlockEntity batteryA = battery(helper, new BlockPos(2, 1, 1), a);
		batteryA.setCustomName("Batterie A");
		batteryA.addGroup("Base");
		TimerBlockEntity timerA = place(helper, new BlockPos(3, 1, 1), facing(ModBlocks.TIMER_BLOCK, Direction.NORTH), TimerBlockEntity.class, a);
		ProgrammableBlockEntity programA = place(helper, new BlockPos(2, 1, 2), facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH),
			ProgrammableBlockEntity.class, a);
		ScriptError error = programA.setSource("""
			var b = block("Batterie B")
			var c = block("Cargo B")
			echo(b == nil, c == nil, len(blocks("battery")), len(group("Base")), len(group("Secret")))
			echo(act(group("Base"), "off"))
			""");
		helper.assertTrue(error == null, "programme : " + error);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(programA.canRun() && panelB.isPowered(), "grille alimentée"))
			.thenExecute(() -> {
				GridContext context = timerA.gridContext();
				Construct construct = ConstructResolver.resolve(context);
				helper.assertTrue(construct.contains(batteryB) && construct.contains(batteryA) && construct.members().size() == 1,
					"une seule grille statique, une seule construction");
				// Actions.
				helper.assertValueEqual(ActionService.perform(context, new Agent.BlockAgent(timerA), slot(batteryB, "off")),
					ActionService.Result.REFUSED, "minuterie de A → batterie de B");
				helper.assertValueEqual(ActionService.perform(context, new Agent.PlayerAgent(playerA), slot(batteryB, "off")),
					ActionService.Result.REFUSED, "terminal de A → batterie de B");
				helper.assertTrue(batteryB.isEnabled(), "batterie de B intacte");
				helper.assertValueEqual(ActionService.perform(context, new Agent.BlockAgent(timerA), slot(batteryA, "off")),
					ActionService.Result.OK, "minuterie de A → sa batterie");
				batteryA.setEnabled(true);
				helper.assertValueEqual(ActionService.perform(context, new Agent.PlayerAgent(playerB), slot(batteryB, "off")),
					ActionService.Result.OK, "B commande sa batterie");
				batteryB.setEnabled(true);
				helper.assertValueEqual(ActionService.perform(context, new Agent.BlockAgent(timerA), new ActionSlot(new ActionTarget.GroupRef("Base"), "off")),
					ActionService.Result.OK, "groupe partagé");
				helper.assertTrue(!batteryA.isEnabled() && batteryB.isEnabled(), "groupe : seule la batterie de A");
				batteryA.setEnabled(true);
				// Édition des listes.
				TargetRights rightsA = new TargetRights(new Agent.PlayerAgent(playerA), level);
				helper.assertValueEqual(ActionListService.validate(construct, timerA, slot(batteryB, "off"), rightsA), ActionListService.Outcome.DENIED,
					"A ne peut pas viser la batterie de B");
				helper.assertValueEqual(ActionListService.validate(construct, timerA, slot(batteryA, "off"), rightsA), ActionListService.Outcome.CHANGED,
					"sa propre batterie");
				helper.assertValueEqual(ActionListService.validate(construct, timerA, slot(batteryB, "off"), new TargetRights(new Agent.PlayerAgent(playerB),
					level)), ActionListService.Outcome.CHANGED, "B le peut");
				// Terminal.
				ConstructView.Snapshot snapshot = ConstructView.snapshot(context, null, rightsA);
				LongOpenHashSet ids = ids(snapshot);
				helper.assertTrue(ids.contains(batteryA.blockId()) && ids.contains(timerA.blockId()) && ids.contains(programA.blockId()),
					"terminal de A : ses blocs");
				helper.assertTrue(!ids.contains(batteryB.blockId()) && !ids.contains(cargoB.blockId()) && !ids.contains(panelB.blockId()),
					"terminal de A : aucun bloc de B");
				helper.assertTrue(snapshot.header().groups().contains("Base") && !snapshot.header().groups().contains("Secret"),
					"groupes de B masqués : " + snapshot.header().groups());
				helper.assertTrue(ids(ConstructView.snapshot(context, null, new TargetRights(new Agent.PlayerAgent(playerB), level))).contains(batteryB.blockId()),
					"terminal de B : sa batterie");
				// Bouton de B.
				panelB.setActionList(0, list(slot(batteryB, "off"), slot(batteryA, "off")));
				helper.assertValueEqual(panelB.press(playerA, panelB.gridContext(), 0), ButtonPanelBlockEntity.Press.DENIED, "bouton privé de B");
				helper.assertTrue(batteryB.isEnabled() && batteryA.isEnabled(), "rien exécuté");
				panelB.setAnyone(true);
				helper.assertValueEqual(panelB.press(playerA, panelB.gridContext(), 0), ButtonPanelBlockEntity.Press.DONE, "utilisable par tous");
				helper.assertTrue(!batteryB.isEnabled(), "aux droits de B : sa batterie");
				helper.assertTrue(batteryA.isEnabled(), "jamais plus : la batterie de A intacte");
				batteryB.setEnabled(true);
				// Programme.
				helper.assertTrue(programA.requestRun(""), "lancement du programme de A");
			})
			.thenWaitUntil(() -> helper.assertTrue(programA.runs() == 1, "exécuté"))
			.thenExecute(() -> {
				helper.assertTrue(programA.error() == null, "sans erreur : " + programA.error());
				helper.assertValueEqual(programA.output(), List.of("true true 1 1 0", "true"),
					"blocs de B invisibles (nom, type, groupe) ; groupe partagé réduit à A");
				helper.assertTrue(!batteryA.isEnabled() && batteryB.isEnabled(), "programme : batterie de A arrêtée, celle de B intacte");
				ConstructionTests.remove(helper, playerA);
				ConstructionTests.remove(helper, playerB);
			})
			.thenSucceed();
	}

	/**
	 * B1, vaisseaux amarrés (connecteurs verrouillés, protection active) : le terminal du propriétaire de A liste les deux
	 * membres mais aucun bloc de B ; celui du propriétaire de B, l'inverse ; ses actions sur B sont refusées. B passe au même
	 * propriétaire : sa batterie apparaît.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 100)
	public void dockedShipTerminalMasked(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.simpleA();
		storageA.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		ShipBlockStorage storageB = DockingTests.simpleB();
		storageB.setBlockState(new BlockPos(1, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), storageA, storageB, new Vector3d(0.1, 0.0, 0.0), 0.0);
		ShipEntity shipA = pair.a();
		ShipEntity shipB = pair.b();
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 5, 3), uniqueName("owner"));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 5, 3), uniqueName("stranger"));
		shipA.setOwner(owner.getUUID(), owner.getScoreboardName());
		shipB.setOwner(stranger.getUUID(), stranger.getScoreboardName());
		BatteryBlockEntity batteryA = TopologyTests.hosted(helper, shipA, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		BatteryBlockEntity batteryB = TopologyTests.hosted(helper, shipB, new BlockPos(1, 1, 0), BatteryBlockEntity.class);
		boolean[] locked = new boolean[1];
		helper.onEachTick(() -> {
			if (!locked[0] && DockingTests.docking(helper).isReady(shipA, DockingTests.CONNECTOR_A)) {
				locked[0] = DockingTests.docking(helper).lockForTests(shipA, DockingTests.CONNECTOR_A, shipB, DockingTests.CONNECTOR_B)
					== com.spacecraft.ship.dock.DockingService.LockResult.LOCKED;
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(locked[0], "verrouillage");
			ServerLevel level = helper.getLevel();
			ConstructView.Snapshot ownerView = ConstructView.snapshot(shipA.gridContext(), null, new TargetRights(new Agent.PlayerAgent(owner), level));
			helper.assertValueEqual(ownerView.header().members().size(), 2, "construction : deux vaisseaux");
			helper.assertTrue(ids(ownerView).contains(batteryA.blockId()) && !ids(ownerView).contains(batteryB.blockId()),
				"terminal du propriétaire de A : rien de B");
			ConstructView.Snapshot strangerView = ConstructView.snapshot(shipB.gridContext(), null, new TargetRights(new Agent.PlayerAgent(stranger), level));
			helper.assertTrue(ids(strangerView).contains(batteryB.blockId()) && !ids(strangerView).contains(batteryA.blockId()),
				"terminal du propriétaire de B : rien de A");
			helper.assertValueEqual(ActionService.perform(shipA.gridContext(), new Agent.PlayerAgent(owner), slot(batteryB, "off")),
				ActionService.Result.REFUSED, "action sur B refusée");
			helper.assertTrue(batteryB.isEnabled(), "batterie de B intacte");
			shipB.setOwner(owner.getUUID(), owner.getScoreboardName());
			helper.assertTrue(ids(ConstructView.snapshot(shipA.gridContext(), null, new TargetRights(new Agent.PlayerAgent(owner), level)))
				.contains(batteryB.blockId()), "même propriétaire : batterie de B listée");
			ConstructionTests.remove(helper, owner);
			ConstructionTests.remove(helper, stranger);
			shipA.discard();
			shipB.discard();
		});
	}

	// --- B2 : têtes d'articulation ------------------------------------------------------------------------------------

	/**
	 * Base de rotor du monde posée par A : sa tête apparaît (propriétaire A), puis est détachée et laissée libre, alignée. Le
	 * vaisseau de la tête passe à B : la base de A ne le capture pas ({@code DENIED}, ni lien ni recalage). Rendu à A : rattaché.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 300)
	public void jointBaseDoesNotCaptureForeignHead(GameTestHelper helper) {
		UUID ownerA = UUID.randomUUID();
		UUID ownerB = UUID.randomUUID();
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 1);
		base.setPlacer(ownerA);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				ShipEntity found = JointTests.head(helper, base);
				helper.assertTrue(found != null && JointTests.clusterJoint(found) != null, "tête formée");
			})
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				helper.assertTrue(ownerA.equals(head[0].owner()), "tête au propriétaire de la base");
				base.setAutoHead(false);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "détachée");
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(!base.hasHead() && head[0].dock().links().isEmpty(), "libre");
				head[0].stopMotion();
				head[0].setOwner(ownerB, "b");
				helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.DENIED,
					"tête du vaisseau de B : jamais capturée");
				helper.assertTrue(!base.hasHead() && head[0].dock().links().isEmpty(), "ni lien ni recalage");
				head[0].setOwner(ownerA, "a");
				helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.ATTACHED,
					"sa propre tête : rattachée");
			})
			.thenWaitUntil(() -> helper.assertTrue(JointTests.clusterJoint(head[0]) != null, "groupe reformé"))
			.thenExecute(() -> head[0].discard())
			.thenSucceed();
	}

	// --- I2 : files par propriétaire du bloc programmable ---------------------------------------------------------------

	/**
	 * Quota de file par propriétaire (réglé à 2 pour le test) : le troisième lancement de X est refusé, celui de Y accepté ; les
	 * lancements servis comptent chacun au moins le coût minimal (50 + une grille).
	 */
	@GameTest(environment = FAIRNESS, maxTicks = 100)
	public void schedulerQueuesPerOwner(GameTestHelper helper) {
		UUID x = UUID.randomUUID();
		UUID y = UUID.randomUUID();
		battery(helper, new BlockPos(1, 1, 1), x);
		ProgrammableBlockEntity[] programsX = new ProgrammableBlockEntity[3];
		for (int i = 0; i < 3; i++) {
			programsX[i] = place(helper, new BlockPos(2 + i, 1, 1), facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH), ProgrammableBlockEntity.class, x);
			programsX[i].setSource("echo(1)");
		}
		ProgrammableBlockEntity programY = place(helper, new BlockPos(1, 1, 2), facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH),
			ProgrammableBlockEntity.class, y);
		programY.setSource("echo(2)");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(programsX[0].canRun() && programsX[1].canRun() && programsX[2].canRun() && programY.canRun(),
				"alimentés"))
			.thenExecute(() -> {
				int saved = ProgramSettings.queuePerOwner;
				try {
					ProgramSettings.queuePerOwner = 2;
					helper.assertTrue(programsX[0].requestRun("") && programsX[1].requestRun(""), "deux lancements de X");
					helper.assertTrue(!programsX[2].requestRun(""), "troisième lancement de X : file de X pleine");
					helper.assertTrue(programY.requestRun(""), "Y servi malgré la file pleine de X");
					helper.assertValueEqual(ProgramScheduler.queuedFor(x), 2, "file de X");
					helper.assertValueEqual(ProgramScheduler.queuedFor(y), 1, "file de Y");
				} finally {
					ProgramSettings.queuePerOwner = saved;
				}
				// Passage de l'ordonnanceur tout de suite (celui de fin de tick n'aura plus rien à faire) : coût du tick lisible. Sans
				// le garde-fou temps réel : à froid (première exécution de l'interpréteur dans ce lot), il couperait le tick.
				double savedMillis = ProgramSettings.tickMillisBudget;
				try {
					ProgramSettings.tickMillisBudget = 0.0;
					ProgramScheduler.tick(helper.getLevel().getServer());
				} finally {
					ProgramSettings.tickMillisBudget = savedMillis;
				}
				helper.assertTrue(programsX[0].runs() == 1 && programsX[1].runs() == 1 && programY.runs() == 1, "servis");
				helper.assertValueEqual(programsX[2].runs(), 0, "lancement refusé : jamais exécuté");
				helper.assertTrue(ProgramScheduler.lastTickSteps >= 3 * (ProgramSettings.minRunCost + 1),
					"coût minimal par lancement : " + ProgramScheduler.lastTickSteps);
			})
			.thenSucceed();
	}

	// --- I3 : quota de la file différée -------------------------------------------------------------------------------

	/** Quota par construction (réglé à 2) : le troisième « start » différé de la même construction est refusé dès l'offre. */
	@GameTest(maxTicks = 40)
	public void deferredQueueQuotaPerConstruct(GameTestHelper helper) {
		BatteryBlockEntity source = battery(helper, new BlockPos(1, 1, 1), null);
		TimerBlockEntity[] timers = new TimerBlockEntity[3];
		for (int i = 0; i < 3; i++) {
			timers[i] = place(helper, new BlockPos(2 + i, 1, 1), facing(ModBlocks.TIMER_BLOCK, Direction.NORTH), TimerBlockEntity.class, null);
		}
		int saved = LogicSettings.deferredPerConstruct;
		try {
			LogicSettings.deferredPerConstruct = 2;
			GridContext context = source.gridContext();
			helper.assertValueEqual(ActionService.perform(context, new Agent.BlockAgent(source), slot(timers[0], "start")), ActionService.Result.DEFERRED,
				"premier");
			helper.assertValueEqual(ActionService.perform(context, new Agent.BlockAgent(source), slot(timers[1], "start")), ActionService.Result.DEFERRED,
				"second");
			helper.assertValueEqual(ActionService.perform(context, new Agent.BlockAgent(source), slot(timers[2], "start")), ActionService.Result.THROTTLED,
				"troisième : quota de la construction");
		} finally {
			LogicSettings.deferredPerConstruct = saved;
		}
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(timers[0].running() && timers[1].running(), "les deux premiers exécutés au tick suivant");
			helper.assertTrue(!timers[2].running(), "le troisième jamais");
			helper.succeed();
		});
	}

	// --- I4 : propriétaires -----------------------------------------------------------------------------------------

	/** Désassemblage : les blocs posés dans le monde reçoivent le propriétaire du vaisseau comme poseur. */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void disassembledBlocksGetShipOwner(GameTestHelper helper) {
		UUID owner = UUID.randomUUID();
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 0, 0), facing(ModBlocks.TIMER_BLOCK, Direction.NORTH));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 2));
		ship.setOwner(owner, "proprio");
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage : " + result.message().getString());
		int found = 0;
		for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(0, 0, 0)), helper.absolutePos(new BlockPos(6, 5, 6)))) {
			if (helper.getLevel().getBlockEntity(pos) instanceof SEBlockEntity blockEntity
				&& (blockEntity instanceof BatteryBlockEntity || blockEntity instanceof TimerBlockEntity)) {
				helper.assertTrue(owner.equals(blockEntity.placer()), "poseur = propriétaire du vaisseau : " + blockEntity);
				found++;
			}
		}
		helper.assertValueEqual(found, 2, "blocs posés");
		helper.succeed();
	}

	/**
	 * Serveur multijoueur (le serveur de GameTest est dédié) : une foreuse du monde sans propriétaire ne creuse pas
	 * ({@code NO_OWNER}), la pierre reste ; avec un propriétaire, elle travaille. Une arme sans propriétaire ni pilote n'abîme
	 * rien et ne blesse aucun monstre.
	 */
	@GameTest(maxTicks = 120)
	public void ownerlessToolsAndGunsAreInert(GameTestHelper helper) {
		BlockPos drillPos = new BlockPos(2, 1, 2);
		helper.setBlock(drillPos.west(), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(drillPos, facing(ModBlocks.SHIP_DRILL, Direction.EAST));
		battery(helper, drillPos.west().above(), null);
		helper.setBlock(drillPos.east(), Blocks.STONE);
		ShipToolBlockEntity drill = helper.getBlockEntity(drillPos, ShipToolBlockEntity.class);
		drill.setContinuous(true);
		LivingEntity zombie = helper.spawnWithNoFreeWill(EntityTypes.HUSK, new BlockPos(5, 1, 5));
		helper.startSequence()
			.thenExecuteAfter(20, () -> {
				helper.assertValueEqual(drill.status(), ShipToolStatus.NO_OWNER, "foreuse sans propriétaire");
				helper.assertBlockPresent(Blocks.STONE, drillPos.east());
				ServerLevel level = helper.getLevel();
				helper.assertTrue(!WeaponRules.accountable(level, Shooter.anonymous()), "tireur sans propriétaire : rien");
				helper.assertTrue(!WeaponRules.mayHurt(level, Shooter.anonymous(), zombie), "pas même un monstre");
				drill.setPlacer(ShipToolGameTests.TOOL_OWNER);
			})
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockState(drillPos.east()).isAir(), "avec un propriétaire : la pierre est creusée"))
			.thenExecute(() -> zombie.discard())
			.thenSucceed();
	}

	// --- I5 : entités passives --------------------------------------------------------------------------------------

	/**
	 * Arme posée par un joueur (sans pilote) : un monstre peut être blessé, un villageois non (règle
	 * {@code damage_passive_entities} fausse par défaut sur un serveur) ; la règle posée, il l'est, sauf dans une zone protégée
	 * (protections du monde à sa position). L'attaquant des dégâts n'est pas un joueur : ni butin ni expérience de joueur.
	 */
	@GameTest(maxTicks = 20)
	public void passiveEntitiesAndProtections(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BatteryBlockEntity weapon = battery(helper, new BlockPos(1, 1, 1), UUID.randomUUID());
		LivingEntity villager = helper.spawnWithNoFreeWill(EntityTypes.VILLAGER, new BlockPos(4, 1, 4));
		LivingEntity zombie = helper.spawnWithNoFreeWill(EntityTypes.HUSK, new BlockPos(5, 1, 2));
		Shooter shooter = Shooter.of(weapon.gridContext(), weapon, null);
		boolean saved = WeaponSettings.damagePassiveEntities;
		try {
			helper.assertTrue(WeaponRules.mayHurt(level, shooter, zombie), "monstre : blessable");
			helper.assertTrue(!WeaponRules.mayHurt(level, shooter, villager), "villageois : épargné par défaut sur un serveur");
			WeaponSettings.damagePassiveEntities = true;
			helper.assertTrue(WeaponRules.mayHurt(level, shooter, villager), "règle posée : blessable");
			DENIED_BREAK.add(villager.blockPosition());
			Shooter fresh = Shooter.of(weapon.gridContext(), weapon, null);
			helper.assertTrue(!WeaponRules.mayHurt(level, fresh, villager), "zone protégée : épargné");
			helper.assertTrue(shooter.attacker(level) == null, "aucun attaquant joueur (tourelle, arme sans pilote)");
		} finally {
			WeaponSettings.damagePassiveEntities = saved;
			DENIED_BREAK.remove(villager.blockPosition());
			villager.discard();
			zombie.discard();
		}
		helper.succeed();
	}

	// --- I6 : plans et projecteur -------------------------------------------------------------------------------------

	/**
	 * Plans : un plan étalé sur plus de sections que permis est refusé ({@code TOO_SPREAD}) ; deux projecteurs qui relisent la
	 * même copie partagent une instance ; un identifiant existant n'est jamais écrasé ; un temporaire orphelin est supprimé ;
	 * budget de bilans épuisé : le bilan suivant attend.
	 */
	@GameTest(maxTicks = 20)
	public void blueprintBoundsAndSharing(GameTestHelper helper) throws IOException {
		ServerLevel level = helper.getLevel();
		BlueprintLibrary library = BlueprintLibrary.get(level.getServer());
		ShipBlockStorage spread = new ShipBlockStorage();
		for (int x : new int[] {0, 40, 80}) {
			spread.setBlockState(new BlockPos(x, 0, 0), TopologyTests.armor());
		}
		BlueprintData wide = BlueprintData.capture(UUID.randomUUID(), "Étiré", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), spread,
			state -> false);
		helper.assertValueEqual(wide.sectionCount(), 3, "trois sections");
		int savedSections = BlueprintSettings.MAX_SECTIONS.get();
		try {
			BlueprintSettings.MAX_SECTIONS.set(2);
			helper.assertTrue(library.save(wide) instanceof BlueprintLibrary.SaveResult.Refused refused
				&& refused.reason() == BlueprintLibrary.Refusal.TOO_SPREAD, "trop étendu : refusé");
		} finally {
			BlueprintSettings.MAX_SECTIONS.set(savedSections);
		}

		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		storage.setBlockState(new BlockPos(0, 0, 1), TopologyTests.armor());
		BlueprintData data = BlueprintData.capture(UUID.randomUUID(), "Partagé", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
		helper.assertTrue(library.save(data) instanceof BlueprintLibrary.SaveResult.Saved, "enregistré");
		helper.assertTrue(library.save(data) instanceof BlueprintLibrary.SaveResult.Refused refused
			&& refused.reason() == BlueprintLibrary.Refusal.IO_ERROR, "même identifiant : jamais écrasé");
		library.clearCache();
		helper.assertTrue(library.load(data.id()).isPresent(), "fichier d'origine intact");

		ProjectorBlockEntity first = place(helper, new BlockPos(1, 1, 1), facing(ModBlocks.PROJECTOR, Direction.NORTH), ProjectorBlockEntity.class, null);
		ProjectorBlockEntity second = place(helper, new BlockPos(4, 1, 1), facing(ModBlocks.PROJECTOR, Direction.NORTH), ProjectorBlockEntity.class, null);
		first.setPlan(library.load(data.id()).orElseThrow());
		CompoundTag saved = first.saveWithFullMetadata(level.registryAccess());
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			second.loadWithComponents(TagValueInput.create(reporter, level.registryAccess(), saved));
		}
		helper.assertTrue(second.plan() != null && second.plan() == first.plan(), "copies relues : une seule instance en mémoire");

		Path orphan = library.directory().resolve(UUID.randomUUID() + ".nbt.tmp");
		Files.createDirectories(orphan.getParent());
		Files.writeString(orphan, "interrompu");
		// Un temporaire récent peut être celui qu'écrit l'autre bibliothèque du même dossier (solo : client et serveur) : gardé.
		library.removeOrphanTemporaries();
		helper.assertTrue(Files.exists(orphan), "temporaire récent gardé");
		Files.setLastModifiedTime(orphan, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 2 * BlueprintLibrary.ORPHAN_AGE_MS));
		helper.assertTrue(library.removeOrphanTemporaries() >= 1 && !Files.exists(orphan), "temporaire orphelin supprimé");

		long savedBudget = BlueprintSettings.compareCellsPerTick;
		try {
			BlueprintSettings.compareCellsPerTick = 1;
			ProjectedPlan projection = first.projection();
			ProjectionService.tryConsumeCompare(level, projection);
			int deferred = ProjectionService.deferredCompares;
			helper.assertTrue(!ProjectionService.tryConsumeCompare(level, projection), "budget du tick épuisé : le bilan attend");
			helper.assertValueEqual(ProjectionService.deferredCompares, deferred + 1, "bilan reporté compté");
		} finally {
			BlueprintSettings.compareCellsPerTick = savedBudget;
		}
		first.setPlan(null);
		second.setPlan(null);
		library.delete(data.id());
		helper.succeed();
	}

	// --- I7 : accès à distance du terminal ----------------------------------------------------------------------------

	/**
	 * Accès à distance (écran ouvert par le terminal) : accordé tant que le bloc est dans la construction de l'ancre et que le
	 * joueur peut le commander ; le bloc passe à un autre propriétaire (protection active) : l'accès tombe à la revérification
	 * suivante, et un nouvel accès est refusé tout de suite.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void remoteAccessRevalidated(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 3), uniqueName("remote"));
		BatteryBlockEntity anchorBlock = battery(helper, new BlockPos(2, 1, 2), player.getUUID());
		BatteryBlockEntity target = battery(helper, new BlockPos(3, 1, 2), player.getUUID());
		BlockPos anchorPos = helper.absolutePos(new BlockPos(2, 1, 2));
		TerminalAnchor anchor = new TerminalAnchor(new GridKey.World(helper.getLevel().dimension(), anchorPos), anchorPos, false);
		helper.assertTrue(anchor.isValid(player), "ancre à portée");
		RemoteAccess.grant(player, target, anchor);
		helper.assertTrue(RemoteAccess.allows(player, target), "accès accordé");
		target.setPlacer(UUID.randomUUID());
		helper.runAfterDelay(RemoteAccess.RECHECK_TICKS + 2, () -> {
			helper.assertTrue(!RemoteAccess.allows(player, target), "autre propriétaire : accès retiré à la revérification");
			RemoteAccess.grant(player, target, anchor);
			helper.assertTrue(!RemoteAccess.allows(player, target), "nouvel accès : refusé tout de suite");
			helper.assertTrue(anchorBlock.isEnabled(), "ancre intacte");
			ConstructionTests.remove(helper, player);
			helper.succeed();
		});
	}
}
