package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.core.TestHooks;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.GridIndexes;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.logic.program.ProgramScheduler;
import com.spacecraft.logic.program.ProgramSettings;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.script.ScriptError;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Audit de sécurité du 2026-12-05, lot E (programmes et logique ; docs/P9_DESIGN.md §25), et sa relecture :
 * <ul>
 *   <li>6.C1 : 128 minuteries × 9 emplacements sur un groupe de 1 024 lampes, en un tick, sous le budget de visites (mesuré) ;
 *       deux minuteries qui se déclenchent l'une l'autre ({@code trigger_now}) ralentissent à une fois par seconde, un vrai
 *       joueur n'attend pas ; la file différée reporte ce qui dépasse son budget de travail, sans dépasser sa capacité face à
 *       un attaquant à quatre constructions, et sert d'abord les actions directes ; un groupe de plus de 8 192 membres s'arrête
 *       au plafond de visites ; les 9 216 lampes qu'un autre ajoute au groupe d'un joueur ne lui coûtent qu'une visite ;
 *       quatre boutons appuyés à chaque tick n'affament pas les automatismes d'un autre ; des membres sans poseur dans le
 *       claim d'autrui sont laissés après quelques refus ;</li>
 *   <li>6.M1 : quota par propriétaire de la source, part réservée aux actions directes d'un joueur ;</li>
 *   <li>2.B4 : budget d'actions et quota de file par couple (construction, propriétaire) ;</li>
 *   <li>6.H1 et 6.B2 : un programme paie le parcours réel d'un groupe (ses membres, une instruction par autre propriétaire)
 *       et l'exécution de ses actions ;</li>
 *   <li>6.B1 : réponses des protections gardées d'un lancement à l'autre, puis redemandées une fois la mémoire expirée ;</li>
 *   <li>6.B4 : un changement de groupe n'oublie que l'index de sa grille ;</li>
 *   <li>6.B5 : barrières d'exception (entrée différée, liste d'une minuterie arrêtée en erreur, bouton, terminal, lancement
 *       de programme) ;</li>
 *   <li>solo : ni quota par propriétaire, ni part réservée, ni limite de {@code trigger_now} ; une entrée reportée ne fait
 *       perdre aucune offre.</li>
 * </ul>
 */
public class LogicAuditGameTests {
	private static final String WIDE = TopologyTests.WIDE;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String FLOOD = "spacecraft-test:logic_flood";
	private static final String QUEUE = "spacecraft-test:logic_queue";
	private static final String BARRIER = "spacecraft-test:logic_barrier";
	private static final String CARRY = "spacecraft-test:logic_carry";
	private static final String SOLO = "spacecraft-test:logic_solo";
	private static final String VISITS = "spacecraft-test:logic_visits";
	private static final String STARVE = "spacecraft-test:logic_starve";
	/** Zone de 32 × 10 × 32 ({@code data/spacecraft-test/gametest/structure/empty_32x10x32.snbt}) : 9 216 lampes. */
	private static final String HUGE = "spacecraft-test:empty_32x10x32";

	/** Actions de test (batteries) : « test_throw » immédiate et « test_throw_later » différée, qui lèvent une exception. */
	static final String THROW = "test_throw";
	static final String THROW_LATER = "test_throw_later";

	/** « Mod de protection » de test : positions monde où {@code UseBlockCallback} refuse (partition sans poseur). */
	private static final Set<BlockPos> DENIED_USE = ConcurrentHashMap.newKeySet();

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> DENIED_USE.contains(hit.getBlockPos()) ? InteractionResult.FAIL
			: InteractionResult.PASS);
		BlockActions.register(ModBlockEntities.BATTERY, List.of(
			ActionDef.of(THROW, ArgType.NONE, call -> {
				throw new IllegalStateException("exception de test (audit 6.B5)");
			}),
			ActionDef.deferred(THROW_LATER, ArgType.NONE, call -> {
				throw new IllegalStateException("exception de test différée (audit 6.B5)");
			})));
	}

	private static BlockState facing(Block block, Direction direction) {
		return block.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	private static <T extends SEBlockEntity> T place(GameTestHelper helper, BlockPos pos, BlockState state, Class<T> type, UUID placer) {
		helper.setBlock(pos, state);
		T blockEntity = helper.getBlockEntity(pos, type);
		if (placer != null) {
			blockEntity.setPlacer(placer);
		}
		return blockEntity;
	}

	private static BatteryBlockEntity battery(GameTestHelper helper, BlockPos pos, UUID placer) {
		BatteryBlockEntity battery = place(helper, pos, ModBlocks.BATTERY.defaultBlockState(), BatteryBlockEntity.class, placer);
		battery.setStored(battery.capacity());
		return battery;
	}

	private static TimerBlockEntity timer(GameTestHelper helper, BlockPos pos, UUID placer) {
		return place(helper, pos, facing(ModBlocks.TIMER_BLOCK, Direction.NORTH), TimerBlockEntity.class, placer);
	}

	private static ActionSlot slot(SEBlockEntity target, String action) {
		return new ActionSlot(new ActionTarget.BlockRef(target.blockId()), action);
	}

	private static ActionList list(ActionSlot... slots) {
		ActionList list = ActionList.EMPTY;
		for (int i = 0; i < slots.length; i++) {
			list = list.with(i, Optional.ofNullable(slots[i]));
		}
		return list;
	}

	private static ActionService.Result act(SEBlockEntity source, SEBlockEntity target, String action) {
		return ActionService.perform(source.gridContext(), new Agent.BlockAgent(source), slot(target, action));
	}

	// --- 6.C1 : actions de groupe bornées -------------------------------------------------------------------------

	/**
	 * Montage de l'audit : 1 024 lampes dans le groupe « Lampes », 128 minuteries dont chaque liste a 9 emplacements « onoff »
	 * sur ce groupe ; les 128 listes partent dans le même tick (comme des minuteries de même délai lancées ensemble). Avant la
	 * correction, chaque emplacement parcourait les 1 024 membres (128 × 9 × 1 025 ≈ 1,18 million de visites, une expression
	 * régulière et une question aux protections par membre) pour n'en exécuter que 256 ; désormais, les visites du tick restent
	 * sous {@link LogicSettings#visitsPerConstructPerTick} et les actions au plafond, cinq ticks de suite. Mesure journalisée
	 * (visites, actions, durée de chaque tick). Au tick suivant, budget neuf : un emplacement sur un groupe de 200 lampes les bascule toutes (rien ne change pour un
	 * montage de taille raisonnable).
	 */
	@GameTest(environment = FLOOD, structure = WIDE, maxTicks = 200)
	public void groupFloodBoundedPerTick(GameTestHelper helper) {
		List<InteriorLightBlockEntity> lights = new ArrayList<>();
		for (int y = 1; y <= 4; y++) {
			for (int x = 0; x < 16; x++) {
				for (int z = 0; z < 16; z++) {
					InteriorLightBlockEntity light = place(helper, new BlockPos(x, y, z), ModBlocks.INTERIOR_LIGHT.defaultBlockState(),
						InteriorLightBlockEntity.class, null);
					light.addGroup("Lampes");
					if (lights.size() < 200) {
						light.addGroup("Deux cents");
					}
					lights.add(light);
				}
			}
		}
		List<TimerBlockEntity> timers = new ArrayList<>();
		ActionSlot[] slots = new ActionSlot[ActionList.SIZE];
		java.util.Arrays.fill(slots, new ActionSlot(new ActionTarget.GroupRef("Lampes"), "onoff"));
		ActionList nineSlots = list(slots);
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 8; z++) {
				TimerBlockEntity timer = timer(helper, new BlockPos(x, 5, z), null);
				timer.setActionList(0, nineSlots);
				timers.add(timer);
			}
		}
		List<String> ticks = new ArrayList<>();
		Runnable flood = () -> {
			for (InteriorLightBlockEntity light : lights) {
				light.setEnabled(true);
			}
			long visits = ActionService.visited;
			int executed = ActionService.executed;
			long start = System.nanoTime();
			for (TimerBlockEntity timer : timers) {
				// Ce que fait le déclenchement de chaque minuterie (LogicBlockEntity#fire).
				ActionService.performAll(timer.gridContext(), new Agent.BlockAgent(timer), timer.actionList(0));
			}
			long nanos = System.nanoTime() - start;
			long visited = ActionService.visited - visits;
			int actions = ActionService.executed - executed;
			long toggled = lights.stream().filter(light -> !light.isEnabled()).count();
			ticks.add(String.format(java.util.Locale.ROOT, "%d visites, %d actions, %.2f ms", visited, actions, nanos / 1.0e6));
			helper.assertTrue(visited <= LogicSettings.visitsPerConstructPerTick,
				"visites du tick sous le budget (" + LogicSettings.visitsPerConstructPerTick + ") : " + visited);
			helper.assertValueEqual(actions, LogicSettings.actionsPerConstructPerTick, "actions au plafond, pas au-delà");
			helper.assertValueEqual((int) toggled, LogicSettings.actionsPerConstructPerTick, "lampes basculées : le plafond d'actions");
		};
		helper.startSequence()
			.thenWaitUntil(() -> {
				GridContext context = timers.getFirst().gridContext();
				helper.assertTrue(context != null, "grille statique formée");
				Construct construct = ConstructResolver.resolve(context);
				helper.assertValueEqual(construct.members().size(), 1, "une seule construction");
				helper.assertValueEqual(construct.group("Lampes").size(), 1024, "groupe de 1 024 lampes");
			})
			// Cinq ticks de suite (le premier à froid) : même montant de visites et d'actions à chaque tick.
			.thenExecute(flood)
			.thenExecuteAfter(1, flood)
			.thenExecuteAfter(1, flood)
			.thenExecuteAfter(1, flood)
			.thenExecuteAfter(1, flood)
			.thenExecute(() -> {
				SpaceCraft.LOGGER.info("Audit 6.C1 : 128 minuteries × 9 emplacements sur un groupe de 1 024 lampes, par tick : {}", ticks);
				for (InteriorLightBlockEntity light : lights) {
					light.setEnabled(true);
				}
			})
			.thenExecuteAfter(1, () -> {
				TimerBlockEntity timer = timers.getFirst();
				int accepted = ActionService.performAll(timer.gridContext(), new Agent.BlockAgent(timer),
					list(new ActionSlot(new ActionTarget.GroupRef("Deux cents"), "off")));
				helper.assertValueEqual(accepted, 1, "emplacement pris en compte");
				helper.assertValueEqual((int) lights.stream().filter(light -> !light.isEnabled()).count(), 200, "groupe de 200 : tout basculé");
			})
			.thenSucceed();
	}

	/**
	 * Multijoueur : {@code trigger_now} d'un automatisme au plus une fois par {@link LogicSettings#timerMinTicks}. A déclenche B,
	 * B déclenche A, et une minuterie se déclenche elle-même : les boucles tournaient une fois par tick sans fin ; le
	 * déclenchement trop tôt est armé pour la fin du délai, pas perdu, et chaque boucle tourne une fois par seconde (trois
	 * fois en 50 ticks). Un vrai joueur qui déclenche lui-même une minuterie deux ticks de suite n'attend pas.
	 */
	@GameTest(maxTicks = 120)
	public void timerTriggerLoopAtOneHertz(GameTestHelper helper) {
		UUID owner = UUID.randomUUID();
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 2, 6), "audit-trigger", owner);
		BatteryBlockEntity battery = battery(helper, new BlockPos(2, 1, 2), owner);
		TimerBlockEntity a = timer(helper, new BlockPos(3, 1, 2), owner);
		TimerBlockEntity b = timer(helper, new BlockPos(4, 1, 2), owner);
		TimerBlockEntity self = timer(helper, new BlockPos(2, 1, 3), owner);
		TimerBlockEntity manual = timer(helper, new BlockPos(3, 1, 3), owner);
		Runnable press = () -> helper.assertValueEqual(ActionService.perform(manual.gridContext(), new Agent.PlayerAgent(player), slot(manual, "trigger_now")),
			ActionService.Result.DEFERRED, "déclenchement par le joueur");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(a.isPowered() && b.isPowered() && self.isPowered() && manual.isPowered(), "alimentées"))
			.thenExecute(() -> {
				a.setActionList(0, list(slot(b, "trigger_now")));
				b.setActionList(0, list(slot(a, "trigger_now")));
				self.setActionList(0, list(slot(self, "trigger_now")));
				helper.assertValueEqual(act(battery, a, "trigger_now"), ActionService.Result.DEFERRED, "A déclenchée (différée)");
				helper.assertValueEqual(act(battery, self, "trigger_now"), ActionService.Result.DEFERRED, "boucle sur soi");
			})
			.thenExecuteAfter(50, () -> {
				for (TimerBlockEntity timer : List.of(a, b, self)) {
					helper.assertTrue(timer.fired() >= 2 && timer.fired() <= 4, "une fois par seconde, ni une fois par tick ni arrêtée : " + timer.fired());
				}
				helper.assertTrue(a.triggersDelayed() >= 1 && self.triggersDelayed() >= 1, "déclenchements trop tôt armés, pas perdus");
				press.run();
			})
			.thenExecuteAfter(1, press)
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(manual.fired(), 2, "le joueur n'attend pas");
				helper.assertValueEqual(manual.triggersDelayed(), 0, "aucun déclenchement armé pour le joueur");
				for (TimerBlockEntity timer : List.of(a, b, self)) {
					timer.setActionList(0, ActionList.EMPTY);
				}
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	// --- 6.M1 et 6.C1 : file différée ------------------------------------------------------------------------------

	/**
	 * File différée (lot seul : la file du niveau n'est qu'à ce test). Réglée à 8 places dont 2 réservées, 4 par propriétaire :
	 * <ul>
	 *   <li>la source de X diffère 5 démarrages : 4 acceptés, le cinquième au quota de X ({@code THROTTLED}), même la file non
	 *       pleine ;</li>
	 *   <li>la source automatique de P remplit les places non réservées (2), puis trouve la file pleine ; un faux joueur au nom
	 *       de P (bloc d'un autre mod) aussi : la part réservée n'est pas pour lui ; P lui-même (action directe, comme au
	 *       terminal) entre encore dans la part réservée ;</li>
	 *   <li>ensuite, budget de travail abaissé : la file exécutée de force n'en fait qu'une partie, le reste passe au tick
	 *       suivant, dans l'ordre, et s'exécute.</li>
	 * </ul>
	 */
	@GameTest(environment = QUEUE, maxTicks = 80)
	public void deferredQueueBoundsAndShares(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(7, 2, 7), "audit-p");
		UUID p = player.getUUID();
		UUID x = UUID.randomUUID();
		BatteryBlockEntity sourceX = battery(helper, new BlockPos(1, 1, 1), x);
		List<TimerBlockEntity> timersX = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			timersX.add(timer(helper, new BlockPos(2 + i, 1, 1), x));
		}
		BatteryBlockEntity sourceP = battery(helper, new BlockPos(1, 1, 5), p);
		List<TimerBlockEntity> timersP = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			timersP.add(timer(helper, new BlockPos(2 + i, 1, 5), p));
		}
		BatteryBlockEntity sourceZ = battery(helper, new BlockPos(1, 1, 3), x);
		List<TimerBlockEntity> timersZ = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			timersZ.add(timer(helper, new BlockPos(2 + i, 1, 3), x));
		}
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(sourceX.gridContext() != null && sourceP.gridContext() != null && sourceZ.gridContext() != null,
				"grilles formées"))
			.thenExecute(() -> {
				int max = LogicSettings.deferredQueueMax;
				int reserved = LogicSettings.deferredReservedForPlayers;
				int perOwner = LogicSettings.deferredPerOwner;
				List<ActionService.Result> fromX = new ArrayList<>();
				List<ActionService.Result> fromP = new ArrayList<>();
				try {
					LogicSettings.deferredQueueMax = 8;
					LogicSettings.deferredReservedForPlayers = 2;
					LogicSettings.deferredPerOwner = 4;
					helper.assertValueEqual(ActionService.queued(helper.getLevel()), 0, "file vide au départ");
					for (TimerBlockEntity timer : timersX) {
						fromX.add(act(sourceX, timer, "start"));
					}
					for (int i = 0; i < 3; i++) {
						fromP.add(act(sourceP, timersP.get(i), "start"));
					}
					int denied = ActionService.denied;
					ServerPlayer fake = FakePlayer.get(helper.getLevel(), new GameProfile(p, "audit-p-faux"));
					helper.assertValueEqual(ActionService.perform(sourceP.gridContext(), new Agent.PlayerAgent(fake), slot(timersP.get(2), "start")),
						ActionService.Result.REFUSED, "faux joueur : file pleine, pas de part réservée");
					helper.assertValueEqual(ActionService.denied, denied, "refusé faute de place, pas de droits");
					fromP.add(ActionService.perform(sourceP.gridContext(), new Agent.PlayerAgent(player), slot(timersP.get(2), "start")));
					fromP.add(ActionService.perform(sourceP.gridContext(), new Agent.PlayerAgent(player), slot(timersP.get(3), "start")));
				} finally {
					LogicSettings.deferredQueueMax = max;
					LogicSettings.deferredReservedForPlayers = reserved;
					LogicSettings.deferredPerOwner = perOwner;
				}
				helper.assertValueEqual(fromX.subList(0, 4), List.of(ActionService.Result.DEFERRED, ActionService.Result.DEFERRED,
					ActionService.Result.DEFERRED, ActionService.Result.DEFERRED), "X : 4 acceptées");
				helper.assertValueEqual(fromX.get(4), ActionService.Result.THROTTLED, "X : la cinquième au quota du propriétaire");
				helper.assertValueEqual(fromP.subList(0, 2), List.of(ActionService.Result.DEFERRED, ActionService.Result.DEFERRED),
					"source de P : les places non réservées");
				helper.assertValueEqual(fromP.get(2), ActionService.Result.REFUSED, "source de P : file pleine pour un automatisme");
				helper.assertValueEqual(fromP.subList(3, 5), List.of(ActionService.Result.DEFERRED, ActionService.Result.DEFERRED),
					"P lui-même : part réservée");
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(timersX.subList(0, 4).stream().allMatch(TimerBlockEntity::running) && !timersX.get(4).running(), "X : 4 démarrées");
				helper.assertTrue(timersP.stream().allMatch(TimerBlockEntity::running), "P : 4 démarrées");
				for (TimerBlockEntity timer : timersZ) {
					helper.assertValueEqual(act(sourceZ, timer, "start"), ActionService.Result.DEFERRED, "lot à reporter");
				}
				int work = LogicSettings.deferredWorkPerTick;
				int carried = ActionService.carried;
				try {
					// Une entrée « start » coûte 2 unités (l'entrée, sa cible) : 2 entrées passent sous un budget de 3.
					LogicSettings.deferredWorkPerTick = 3;
					ActionService.tickDeferred(helper.getLevel());
				} finally {
					LogicSettings.deferredWorkPerTick = work;
				}
				helper.assertTrue(timersZ.get(0).running() && timersZ.get(1).running(), "deux exécutées");
				helper.assertTrue(timersZ.subList(2, 6).stream().noneMatch(TimerBlockEntity::running), "les autres attendent");
				helper.assertValueEqual(ActionService.carried - carried, 4, "quatre reportées");
				helper.assertValueEqual(ActionService.queued(helper.getLevel()), 4, "en tête du lot suivant");
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(timersZ.stream().allMatch(TimerBlockEntity::running), "les reportées exécutées au tick suivant");
				for (TimerBlockEntity timer : timersX) {
					timer.stop();
				}
				timersP.forEach(TimerBlockEntity::stop);
				timersZ.forEach(TimerBlockEntity::stop);
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	/**
	 * Relecture de l'audit (lot seul, file réduite : {@link SettingEnvironment#CARRY_QUEUE} places dont
	 * {@link SettingEnvironment#CARRY_RESERVED} réservées, {@link SettingEnvironment#CARRY_PER_CONSTRUCT} par construction et
	 * propriétaire, {@link SettingEnvironment#CARRY_WORK} unités de travail par tick, soit deux entrées). Un attaquant à quatre
	 * constructions de 16 minuteries offre ses 64 « start » à chaque tick : la file se reporte d'un tick à l'autre, mais ses
	 * entrées en attente (reportées comprises, comptées sans passer par la file : acceptées moins exécutées) ne dépassent jamais
	 * la capacité ; avant, le report les remettait en tête sans les compter et la file grossissait sans fin. Un autre joueur
	 * démarre sa minuterie à chaque tick : son action directe entre dans la part réservée et passe au tick suivant, devant
	 * l'arriéré de l'attaquant.
	 */
	@GameTest(environment = CARRY, structure = WIDE, maxTicks = 120)
	public void deferredCarryBoundedAgainstAttacker(GameTestHelper helper) {
		UUID x = UUID.randomUUID();
		UUID v = UUID.randomUUID();
		ServerPlayer victim = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(14, 2, 14), "audit-victime", v);
		List<BatteryBlockEntity> sources = new ArrayList<>();
		List<List<TimerBlockEntity>> attacker = new ArrayList<>();
		for (int c = 0; c < 4; c++) {
			int z = 1 + 3 * c;
			sources.add(battery(helper, new BlockPos(0, 1, z), x));
			List<TimerBlockEntity> timers = new ArrayList<>();
			for (int i = 0; i < SettingEnvironment.CARRY_PER_CONSTRUCT; i++) {
				timers.add(timer(helper, new BlockPos(1 + i % 8, 1 + i / 8, z), x));
			}
			attacker.add(timers);
		}
		BatteryBlockEntity victimSource = battery(helper, new BlockPos(12, 1, 14), v);
		TimerBlockEntity victimTimer = timer(helper, new BlockPos(13, 1, 14), v);
		long[] accepted = {0L};
		int[] runsBefore = {0};
		int[] carriedBefore = {0};
		Runnable tick = () -> {
			ServerLevel level = helper.getLevel();
			if (accepted[0] > 0) {
				helper.assertTrue(victimTimer.running(), "action directe du joueur exécutée au tick suivant, devant l'arriéré");
				victimTimer.stop();
			}
			for (int c = 0; c < 4; c++) {
				for (TimerBlockEntity timer : attacker.get(c)) {
					if (act(sources.get(c), timer, "start") == ActionService.Result.DEFERRED) {
						accepted[0]++;
					}
				}
			}
			helper.assertValueEqual(ActionService.perform(victimSource.gridContext(), new Agent.PlayerAgent(victim), slot(victimTimer, "start")),
				ActionService.Result.DEFERRED, "action directe : part réservée");
			accepted[0]++;
			long pending = accepted[0] - (ActionService.deferredRuns - runsBefore[0]);
			helper.assertTrue(pending <= SettingEnvironment.CARRY_QUEUE, "file bornée, entrées reportées comprises : " + pending);
			helper.assertValueEqual((long) ActionService.queued(level), pending, "entrées comptées = entrées en attente");
		};
		GameTestSequence sequence = helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(sources.stream().allMatch(source -> source.gridContext() != null) && victimSource.gridContext() != null
				&& ConstructResolver.resolve(sources.get(0).gridContext()).members().size() == 1
				&& !ConstructResolver.resolve(sources.get(0).gridContext()).contains(sources.get(1)), "quatre constructions"))
			.thenExecute(() -> {
				helper.assertValueEqual(ActionService.queued(helper.getLevel()), 0, "file vide au départ");
				runsBefore[0] = ActionService.deferredRuns;
				carriedBefore[0] = ActionService.carried;
			});
		for (int i = 0; i < 12; i++) {
			sequence = sequence.thenExecuteAfter(1, tick);
		}
		sequence
			.thenExecute(() -> {
				helper.assertTrue(ActionService.carried - carriedBefore[0] > 100, "la file s'est bien reportée de tick en tick : "
					+ (ActionService.carried - carriedBefore[0]));
				helper.assertTrue(ActionService.queued(helper.getLevel()) >= SettingEnvironment.CARRY_QUEUE - SettingEnvironment.CARRY_RESERVED,
					"l'attaquant remplit sa part");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(ActionService.queued(helper.getLevel()), 0, "arriéré écoulé"))
			.thenExecute(() -> {
				attacker.forEach(timers -> timers.forEach(TimerBlockEntity::stop));
				victimTimer.stop();
				ConstructionTests.remove(helper, victim);
			})
			.thenSucceed();
	}

	/**
	 * Contre-revue de l'audit (lot seul : {@link SettingEnvironment#STARVE_WORK} unités de travail de la file par tick,
	 * {@link SettingEnvironment#STARVE_VISITS} visites par construction et par tick). Un joueur a quatre constructions ; sur
	 * chacune, un bouton déclenche ({@code trigger_now}) une minuterie dont la liste prend tout le budget de visites de la
	 * construction, plus de la moitié du travail de la file. Une macro appuie sur les quatre boutons à chaque tick : ses actions
	 * directes passaient toutes en premier et prenaient tout le travail, la minuterie automatique d'un autre propriétaire n'était
	 * plus servie. Désormais, une fois la moitié du travail prise, ses entrées attendent tant que d'autres propriétaires
	 * attendent : l'autre minuterie démarre au tick suivant, à chaque tick. Au-delà de
	 * {@link LogicSettings#buttonPressesPerSecond} appuis dans la seconde, les boutons ne répondent plus.
	 */
	@GameTest(environment = STARVE, structure = WIDE, maxTicks = 200)
	public void directPressesDoNotStarveOthers(GameTestHelper helper) {
		ServerPlayer attacker = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(8, 2, 14), "audit-macro");
		UUID p = attacker.getUUID();
		UUID v = UUID.randomUUID();
		ActionSlot[] slots = new ActionSlot[ActionList.SIZE];
		java.util.Arrays.fill(slots, new ActionSlot(new ActionTarget.GroupRef("Lampes"), "onoff"));
		ActionList nineSlots = list(slots);
		List<ButtonPanelBlockEntity> panels = new ArrayList<>();
		List<TimerBlockEntity> timers = new ArrayList<>();
		for (int c = 0; c < 4; c++) {
			int z = 3 * c;
			battery(helper, new BlockPos(0, 1, z), p);
			ButtonPanelBlockEntity panel = place(helper, new BlockPos(1, 1, z), facing(ModBlocks.BUTTON_PANEL, Direction.NORTH),
				ButtonPanelBlockEntity.class, p);
			TimerBlockEntity timer = timer(helper, new BlockPos(2, 1, z), p);
			for (int i = 0; i < 15; i++) {
				BlockPos pos = i < 13 ? new BlockPos(3 + i, 1, z) : new BlockPos(3 + i - 13, 2, z);
				place(helper, pos, ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class, p).addGroup("Lampes");
			}
			panels.add(panel);
			timers.add(timer);
		}
		BatteryBlockEntity victimSource = battery(helper, new BlockPos(0, 1, 13), v);
		TimerBlockEntity victimTimer = timer(helper, new BlockPos(1, 1, 13), v);
		List<List<ButtonPanelBlockEntity.Press>> expected = List.of(
			java.util.Collections.nCopies(4, ButtonPanelBlockEntity.Press.DONE),
			java.util.Collections.nCopies(4, ButtonPanelBlockEntity.Press.DONE),
			List.of(ButtonPanelBlockEntity.Press.DONE, ButtonPanelBlockEntity.Press.DONE, ButtonPanelBlockEntity.Press.RATE_LIMITED,
				ButtonPanelBlockEntity.Press.RATE_LIMITED),
			java.util.Collections.nCopies(4, ButtonPanelBlockEntity.Press.RATE_LIMITED));
		int[] round = {0};
		Runnable attack = () -> {
			if (round[0] > 0) {
				helper.assertTrue(victimTimer.running(), "minuterie de l'autre propriétaire démarrée au tick suivant (tour " + round[0] + ")");
				victimTimer.stop();
			}
			if (round[0] < expected.size()) {
				List<ButtonPanelBlockEntity.Press> presses = new ArrayList<>();
				for (ButtonPanelBlockEntity panel : panels) {
					presses.add(panel.press(attacker, panel.gridContext(), 0));
				}
				helper.assertValueEqual(presses, expected.get(round[0]), "appuis du tour " + (round[0] + 1) + " (10 par seconde)");
				helper.assertValueEqual(act(victimSource, victimTimer, "start"), ActionService.Result.DEFERRED, "minuterie automatique de l'autre");
			}
			round[0]++;
		};
		GameTestSequence sequence = helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(panels.stream().allMatch(ButtonPanelBlockEntity::isPowered) && timers.stream().allMatch(TimerBlockEntity::isPowered)
					&& victimTimer.isPowered(), "alimentés");
				helper.assertTrue(!ConstructResolver.resolve(panels.get(0).gridContext()).contains(panels.get(1)), "quatre constructions");
			})
			.thenExecute(() -> {
				helper.assertValueEqual(ActionService.queued(helper.getLevel()), 0, "file vide au départ");
				RateLimits.forget(attacker);
				for (int c = 0; c < 4; c++) {
					timers.get(c).setActionList(0, nineSlots);
					panels.get(c).setActionList(0, list(slot(timers.get(c), "trigger_now")));
				}
			});
		for (int i = 0; i <= expected.size(); i++) {
			sequence = sequence.thenExecuteAfter(1, attack);
		}
		sequence
			.thenWaitUntil(() -> helper.assertValueEqual(ActionService.queued(helper.getLevel()), 0, "arriéré écoulé"))
			.thenExecute(() -> {
				victimTimer.stop();
				ConstructionTests.remove(helper, attacker);
			})
			.thenSucceed();
	}

	/**
	 * Partie solo (le serveur de test traité en solo par la logique) : rien des règles du multijoueur.
	 * <ul>
	 *   <li>file réglée à 8 places dont 2 réservées et 4 par propriétaire : un automatisme y met 8 entrées (ni quota par
	 *       propriétaire, ni part réservée), la neuvième trouve la file pleine, comme avant l'audit ;</li>
	 *   <li>budget de travail abaissé : sans effet en solo (contre-revue), la file s'exécute en entier, rien n'est reporté, comme
	 *       avant l'audit ; une nouvelle offre sur une cible déjà servie passe au tick suivant ;</li>
	 *   <li>une minuterie qui se déclenche elle-même tourne à chaque tick, comme avant l'audit.</li>
	 * </ul>
	 */
	@GameTest(environment = SOLO, maxTicks = 80)
	public void soloUnchanged(GameTestHelper helper) {
		UUID x = UUID.randomUUID();
		BatteryBlockEntity source = battery(helper, new BlockPos(1, 1, 1), x);
		List<TimerBlockEntity> timers = new ArrayList<>();
		for (int i = 0; i < 9; i++) {
			timers.add(timer(helper, new BlockPos(2 + i % 5, 1 + i / 5, 1), x));
		}
		TimerBlockEntity self = timer(helper, new BlockPos(1, 1, 2), x);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(source.gridContext() != null && self.isPowered(), "grille formée, alimentée"))
			.thenExecute(() -> {
				helper.assertTrue(TestHooks.simulatedSingleplayer(), "partie solo simulée");
				int max = LogicSettings.deferredQueueMax;
				int reserved = LogicSettings.deferredReservedForPlayers;
				int perOwner = LogicSettings.deferredPerOwner;
				int work = LogicSettings.deferredWorkPerTick;
				List<ActionService.Result> results = new ArrayList<>();
				int carried = ActionService.carried;
				try {
					LogicSettings.deferredQueueMax = 8;
					LogicSettings.deferredReservedForPlayers = 2;
					LogicSettings.deferredPerOwner = 4;
					for (TimerBlockEntity timer : timers) {
						results.add(act(source, timer, "start"));
					}
					LogicSettings.deferredWorkPerTick = 3;
					ActionService.tickDeferred(helper.getLevel());
					helper.assertValueEqual(act(source, timers.get(3), "trigger_now"), ActionService.Result.DEFERRED, "nouvelle offre");
				} finally {
					LogicSettings.deferredQueueMax = max;
					LogicSettings.deferredReservedForPlayers = reserved;
					LogicSettings.deferredPerOwner = perOwner;
					LogicSettings.deferredWorkPerTick = work;
				}
				helper.assertValueEqual(results.subList(0, 8), java.util.Collections.nCopies(8, ActionService.Result.DEFERRED),
					"solo : ni quota par propriétaire ni part réservée");
				helper.assertValueEqual(results.get(8), ActionService.Result.REFUSED, "la neuvième : file pleine");
				helper.assertTrue(timers.subList(0, 8).stream().allMatch(TimerBlockEntity::running), "solo : toute la file exécutée, budget de travail abaissé ou non");
				helper.assertValueEqual(ActionService.carried, carried, "rien de reporté");
				helper.assertValueEqual(ActionService.queued(helper.getLevel()), 1, "seule la nouvelle offre attend");
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(timers.subList(0, 8).stream().allMatch(TimerBlockEntity::running), "toutes les acceptées exécutées");
				helper.assertTrue(!timers.get(8).running(), "la refusée jamais");
				helper.assertValueEqual(timers.get(3).fired(), 1, "la nouvelle offre exécutée");
				self.setActionList(0, list(slot(self, "trigger_now")));
				helper.assertValueEqual(act(source, self, "trigger_now"), ActionService.Result.DEFERRED, "boucle sur soi");
			})
			.thenExecuteAfter(12, () -> {
				helper.assertTrue(self.fired() >= 10, "solo : une fois par tick, comme avant l'audit (" + self.fired() + ")");
				helper.assertValueEqual(self.triggersDelayed(), 0, "aucun déclenchement armé en solo");
				self.setActionList(0, ActionList.EMPTY);
				timers.forEach(TimerBlockEntity::stop);
			})
			.thenSucceed();
	}

	// --- 2.B4 : budget par propriétaire ---------------------------------------------------------------------------

	/**
	 * Une grille statique partagée par A et B (plafond réglé à 3 actions par tick) : les automatismes de B épuisent le leur,
	 * ceux de A agissent encore dans le même tick ; avant, B épuisait le budget commun de la construction. De même pour le
	 * quota de file par construction (réglé à 2, relecture de l'audit) : il compte par propriétaire de la source.
	 */
	@GameTest(maxTicks = 40)
	public void actionBudgetPerOwner(GameTestHelper helper) {
		UUID a = UUID.randomUUID();
		UUID b = UUID.randomUUID();
		BatteryBlockEntity batteryA = battery(helper, new BlockPos(1, 1, 1), a);
		TimerBlockEntity timerA = timer(helper, new BlockPos(2, 1, 1), a);
		BatteryBlockEntity batteryB = battery(helper, new BlockPos(3, 1, 1), b);
		TimerBlockEntity timerB = timer(helper, new BlockPos(4, 1, 1), b);
		List<TimerBlockEntity> startsB = List.of(timer(helper, new BlockPos(4, 1, 2), b), timer(helper, new BlockPos(4, 1, 3), b),
			timer(helper, new BlockPos(4, 1, 4), b));
		TimerBlockEntity startA = timer(helper, new BlockPos(2, 1, 2), a);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(timerA.gridContext() != null && ConstructResolver.resolve(timerA.gridContext()).contains(batteryB)
				&& ConstructResolver.resolve(timerA.gridContext()).contains(startsB.getLast()), "une seule grille statique"))
			.thenExecute(() -> {
				int saved = LogicSettings.actionsPerConstructPerTick;
				int savedQueue = LogicSettings.deferredPerConstruct;
				List<ActionService.Result> fromB = new ArrayList<>();
				List<ActionService.Result> queuedB = new ArrayList<>();
				ActionService.Result fromA;
				ActionService.Result queuedA;
				try {
					LogicSettings.actionsPerConstructPerTick = 3;
					LogicSettings.deferredPerConstruct = 2;
					for (int i = 0; i < 4; i++) {
						fromB.add(act(timerB, batteryB, "onoff"));
					}
					fromA = act(timerA, batteryA, "onoff");
					for (TimerBlockEntity timer : startsB) {
						queuedB.add(act(batteryB, timer, "start"));
					}
					queuedA = act(batteryA, startA, "start");
				} finally {
					LogicSettings.actionsPerConstructPerTick = saved;
					LogicSettings.deferredPerConstruct = savedQueue;
				}
				helper.assertValueEqual(fromB.get(3), ActionService.Result.THROTTLED, "B au plafond : " + fromB);
				helper.assertValueEqual(fromA, ActionService.Result.OK, "A agit encore dans le même tick");
				helper.assertTrue(!batteryA.isEnabled(), "batterie de A basculée");
				helper.assertValueEqual(queuedB, List.of(ActionService.Result.DEFERRED, ActionService.Result.DEFERRED, ActionService.Result.THROTTLED),
					"file : B au quota de la construction");
				helper.assertValueEqual(queuedA, ActionService.Result.DEFERRED, "file : A a le sien sur la même construction");
				batteryA.setEnabled(true);
				batteryB.setEnabled(true);
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(startA.running() && startsB.get(0).running() && !startsB.get(2).running(), "exécutées au tick suivant");
				startA.stop();
				startsB.forEach(TimerBlockEntity::stop);
			})
			.thenSucceed();
	}

	// --- 6.H1 et 6.B2 : un programme paie le parcours réel ---------------------------------------------------------

	/**
	 * Protection active. A a 300 batteries dans le groupe « X » ; B colle à sa base 200 batteries dans les groupes « X » et
	 * « Y », et cinq blocs programmables :
	 * <ul>
	 *   <li>64 actions sur « Y » (200 membres) dépassent le quota d'instructions, au lieu de parcourir 64 × 200 membres à
	 *       l'exécution ;</li>
	 *   <li>un groupe est facturé à chaque usage pour son parcours, cache du lancement compris (avant : en entier la première
	 *       fois, puis 1) : lire « Y » deux fois coûte exactement le double de le lire une fois ;</li>
	 *   <li>les 300 batteries de A, autre propriétaire, ne coûtent qu'une instruction à B (relecture : sautées d'un coup) :
	 *       lire « X » coûte exactement une instruction de plus que lire « Y », et le coût ne trahit plus leur nombre (6.B2) ;</li>
	 *   <li>une action sur « Y » passe, et son exécution (200 membres parcourus) entre dans le coût du lancement ;</li>
	 *   <li>les batteries de A restent intactes.</li>
	 * </ul>
	 */
	@GameTest(environment = PROTECTION, structure = WIDE, maxTicks = 120)
	public void programPaysGroupTraversal(GameTestHelper helper) {
		UUID a = UUID.randomUUID();
		UUID b = UUID.randomUUID();
		List<BatteryBlockEntity> batteriesA = new ArrayList<>();
		for (int y = 1; y <= 2; y++) {
			for (int x = 0; x < 15; x++) {
				for (int z = 0; z < 10; z++) {
					BatteryBlockEntity battery = place(helper, new BlockPos(x, y, z), ModBlocks.BATTERY.defaultBlockState(), BatteryBlockEntity.class, a);
					battery.addGroup("X");
					batteriesA.add(battery);
				}
			}
		}
		batteriesA.getFirst().setStored(batteriesA.getFirst().capacity());
		List<BatteryBlockEntity> batteriesB = new ArrayList<>();
		for (int y = 3; y <= 4; y++) {
			for (int x = 0; x < 10; x++) {
				for (int z = 0; z < 10; z++) {
					BatteryBlockEntity battery = place(helper, new BlockPos(x, y, z), ModBlocks.BATTERY.defaultBlockState(), BatteryBlockEntity.class, b);
					battery.addGroup("X");
					battery.addGroup("Y");
					batteriesB.add(battery);
				}
			}
		}
		ProgrammableBlockEntity many = program(helper, new BlockPos(0, 5, 0), b, "for i = 1, 64 do act(group(\"Y\"), \"onoff\") end");
		ProgrammableBlockEntity readX = program(helper, new BlockPos(1, 5, 0), b, "echo(len(group(\"X\")))");
		ProgrammableBlockEntity readY = program(helper, new BlockPos(2, 5, 0), b, "echo(len(group(\"Y\")))");
		ProgrammableBlockEntity once = program(helper, new BlockPos(3, 5, 0), b, "echo(act(group(\"Y\"), \"onoff\"))");
		ProgrammableBlockEntity twice = program(helper, new BlockPos(4, 5, 0), b, "echo(len(group(\"Y\")))\necho(len(group(\"Y\")))");
		List<ProgrammableBlockEntity> programs = List.of(many, readX, readY, once, twice);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(programs.stream().allMatch(ProgrammableBlockEntity::canRun), "alimentés"))
			.thenExecute(() -> programs.forEach(program -> helper.assertTrue(program.requestRun(""), "lancement demandé")))
			.thenWaitUntil(() -> helper.assertTrue(programs.stream().allMatch(program -> program.runs() == 1), "lancés"))
			.thenExecute(() -> {
				ScriptError error = many.error();
				helper.assertTrue(error != null && error.kind() == ScriptError.Kind.QUOTA && ScriptError.TOO_MANY_STEPS.equals(error.key()),
					"64 actions sur un groupe de 200 : quota d'instructions (" + error + ")");
				helper.assertValueEqual(readX.output(), List.of("200"), "seuls les membres de B visibles");
				helper.assertValueEqual(readY.output(), List.of("200"), "groupe Y");
				helper.assertValueEqual(readX.lastSteps(), readY.lastSteps() + 1, "les 300 batteries de A : une instruction");
				helper.assertValueEqual(twice.output(), List.of("200", "200"), "deux lectures");
				helper.assertValueEqual(twice.lastSteps(), 2 * readY.lastSteps(),
					"seconde lecture depuis le cache, parcours facturé comme la première (" + readY.lastSteps() + " instructions)");
				helper.assertTrue(once.error() == null, "une action : sans erreur (" + once.error() + ")");
				helper.assertValueEqual(once.output(), List.of("true"), "action vérifiée");
				helper.assertValueEqual(once.lastActions(), 1, "action exécutée");
				helper.assertTrue(once.lastCost() >= once.lastSteps() + 201,
					"exécution comptée dans le coût : " + once.lastCost() + " pour " + once.lastSteps() + " instructions");
				helper.assertTrue(batteriesB.stream().noneMatch(BatteryBlockEntity::isEnabled), "batteries de B basculées");
				helper.assertTrue(batteriesA.stream().allMatch(BatteryBlockEntity::isEnabled), "batteries de A intactes");
			})
			.thenSucceed();
	}

	private static ProgrammableBlockEntity program(GameTestHelper helper, BlockPos pos, UUID owner, String source) {
		ProgrammableBlockEntity program = place(helper, pos, facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH), ProgrammableBlockEntity.class, owner);
		helper.assertTrue(program.setSource(source) == null, "programme : " + source);
		return program;
	}

	// --- 6.B1 : réponses des protections gardées ------------------------------------------------------------------

	/**
	 * Un programme lit les 40 batteries de sa base (grille du monde) : son premier lancement interroge les protections pour
	 * chacune ; le suivant, dans la durée de la mémoire, n'en interroge aucune (avant : toutes, à chaque lancement), ni le
	 * premier lancement d'un second programme du même propriétaire (mémoire partagée par ses blocs) ; une fois la mémoire
	 * expirée ({@link LogicSettings#claimsMemoTicks} + 1 ticks plus tard), elles sont de nouveau interrogées (un claim modifié
	 * est vu).
	 */
	@GameTest(maxTicks = 120)
	public void claimsAnswersKeptAcrossRuns(GameTestHelper helper) {
		UUID owner = UUID.randomUUID();
		for (int x = 0; x < 8; x++) {
			for (int z = 0; z < 5; z++) {
				battery(helper, new BlockPos(x, 1, z), owner);
			}
		}
		ProgrammableBlockEntity program = program(helper, new BlockPos(0, 2, 0), owner, "echo(len(blocks(\"battery\")))");
		ProgrammableBlockEntity other = program(helper, new BlockPos(1, 2, 0), owner, "echo(len(blocks(\"battery\")))");
		int[] first = {-1};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun() && other.canRun(), "alimentés"))
			.thenExecute(() -> helper.assertTrue(program.requestRun(""), "premier lancement"))
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 1, "lancé"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("40"), "40 batteries visibles");
				first[0] = program.lastClaimChecks();
				helper.assertTrue(first[0] >= 40, "premier lancement : protections interrogées (" + first[0] + ")");
				helper.assertTrue(program.requestRun(""), "second lancement");
				helper.assertTrue(other.requestRun(""), "lancement de l'autre programme");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 2 && other.runs() == 1, "relancé"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("40"), "mêmes réponses");
				helper.assertValueEqual(program.lastClaimChecks(), 0, "second lancement : réponses gardées");
				helper.assertValueEqual(other.output(), List.of("40"), "autre programme : mêmes réponses");
				helper.assertValueEqual(other.lastClaimChecks(), 0, "autre programme du propriétaire : mémoire partagée");
			})
			.thenExecuteAfter(LogicSettings.claimsMemoTicks + 1, () -> helper.assertTrue(program.requestRun(""), "troisième lancement, mémoire expirée"))
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 3, "relancé"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("40"), "mêmes réponses");
				helper.assertTrue(program.lastClaimChecks() >= 40, "mémoire expirée : protections de nouveau interrogées (" + program.lastClaimChecks() + ")");
			})
			.thenSucceed();
	}

	// --- 6.B4 : index par grille ----------------------------------------------------------------------------------

	/** Deux grilles du monde indexées ; un groupe ajouté à un bloc de la première ne fait refaire que son index. */
	@GameTest(maxTicks = 40)
	public void groupChangeRebuildsOneIndex(GameTestHelper helper) {
		BatteryBlockEntity first = battery(helper, new BlockPos(1, 1, 1), null);
		BatteryBlockEntity second = battery(helper, new BlockPos(5, 1, 5), null);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(first.gridContext() != null && second.gridContext() != null
				&& first.gridContext().grid() != second.gridContext().grid(), "deux grilles"))
			.thenExecute(() -> {
				ConstructResolver.resolve(first.gridContext());
				ConstructResolver.resolve(second.gridContext());
				int rebuilds = GridIndexes.rebuilds;
				ConstructResolver.resolve(first.gridContext());
				ConstructResolver.resolve(second.gridContext());
				helper.assertValueEqual(GridIndexes.rebuilds, rebuilds, "index en cache");
				helper.assertTrue(first.addGroup("Neuf"), "groupe ajouté");
				Construct construct = ConstructResolver.resolve(first.gridContext());
				ConstructResolver.resolve(second.gridContext());
				helper.assertValueEqual(GridIndexes.rebuilds, rebuilds + 1, "seul l'index de la première grille refait");
				helper.assertValueEqual(construct.group("Neuf").size(), 1, "le nouveau groupe est lu");
			})
			.thenSucceed();
	}

	// --- 6.B5 : barrières d'exception -----------------------------------------------------------------------------

	/**
	 * Une action qui lève une exception (lot seul : l'ordonnanceur des programmes est appelé de force) :
	 * <ul>
	 *   <li>dans la file différée : l'entrée est abandonnée, la suivante s'exécute, le serveur continue ;</li>
	 *   <li>dans la liste d'une minuterie : la liste s'arrête, rien ne sort du déclenchement ; la minuterie s'arrête, en erreur
	 *       (gardée par le NBT), et un automatisme ne la relance ni ne la déclenche ; un vrai joueur, si ;</li>
	 *   <li>dans la liste d'un bouton pressé par un joueur, ou dans une action lancée du terminal : journalisée, le joueur
	 *       n'est pas déconnecté ;</li>
	 *   <li>dans l'exécution d'un programme : le programme passe en erreur interne, gardée par le NBT (il ne repart pas au
	 *       redémarrage).</li>
	 * </ul>
	 */
	@GameTest(environment = BARRIER, maxTicks = 60)
	public void exceptionBarriers(GameTestHelper helper) {
		UUID owner = UUID.randomUUID();
		BatteryBlockEntity source = battery(helper, new BlockPos(1, 1, 1), owner);
		BatteryBlockEntity target = battery(helper, new BlockPos(2, 1, 1), owner);
		target.setCustomName("Cible");
		BatteryBlockEntity spare = battery(helper, new BlockPos(3, 1, 1), owner);
		TimerBlockEntity timer = timer(helper, new BlockPos(1, 1, 2), owner);
		TimerBlockEntity started = timer(helper, new BlockPos(2, 1, 2), owner);
		ButtonPanelBlockEntity panel = place(helper, new BlockPos(1, 1, 3), facing(ModBlocks.BUTTON_PANEL, Direction.NORTH), ButtonPanelBlockEntity.class, owner);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 2, 3), "audit-barriere", owner);
		ProgrammableBlockEntity program = place(helper, new BlockPos(3, 1, 2), facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH),
			ProgrammableBlockEntity.class, owner);
		helper.assertTrue(program.setSource("act(block(\"Cible\"), \"" + THROW + "\")") == null, "programme");
		int[] failures = {0};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(timer.isPowered() && program.canRun(), "alimentés"))
			.thenExecute(() -> {
				failures[0] = ActionService.failures;
				helper.assertValueEqual(act(source, target, THROW_LATER), ActionService.Result.DEFERRED, "action qui lèvera une exception");
				helper.assertValueEqual(act(source, started, "start"), ActionService.Result.DEFERRED, "action suivante dans le même lot");
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(ActionService.failures, failures[0] + 1, "exception de l'entrée différée arrêtée");
				helper.assertTrue(started.running(), "l'entrée suivante s'est exécutée");
				timer.setActionList(0, list(slot(target, THROW), slot(spare, "off")));
				helper.assertTrue(timer.start(), "minuterie en marche");
				helper.assertTrue(timer.triggerNow(new Agent.BlockAgent(source)), "déclenchement sans exception");
				helper.assertValueEqual(ActionService.failures, failures[0] + 2, "exception de la liste arrêtée");
				helper.assertTrue(spare.isEnabled(), "la liste s'arrête à l'exception");
				helper.assertTrue(timer.failed() && !timer.running(), "minuterie arrêtée, en erreur : elle ne rejoue pas l'effet à chaque période");
				helper.assertTrue(!timer.start(new Agent.BlockAgent(source)), "un automatisme ne la relance pas");
				int fired = timer.fired();
				helper.assertTrue(!timer.triggerNow(new Agent.BlockAgent(started)), "ni ne la déclenche (une autre minuterie)");
				helper.assertValueEqual(timer.fired(), fired, "liste en erreur pas rejouée");
				ServerLevel here = helper.getLevel();
				CompoundTag timerTag = timer.saveWithFullMetadata(here.registryAccess());
				BlockPos timerPos = new BlockPos(1, 1, 2);
				helper.assertTrue(BlockEntity.loadStatic(helper.absolutePos(timerPos), helper.getBlockState(timerPos), timerTag, here.registryAccess())
					instanceof TimerBlockEntity copy && copy.failed(), "erreur de la minuterie relue du NBT");
				helper.assertTrue(timer.start(new Agent.PlayerAgent(player)), "un vrai joueur la relance");
				helper.assertTrue(!timer.failed() && timer.stop(), "erreur levée");
				panel.setActionList(0, list(slot(target, THROW)));
				helper.assertValueEqual(panel.press(player, panel.gridContext(), 0), ButtonPanelBlockEntity.Press.DONE, "bouton pressé sans exception");
				helper.assertValueEqual(ActionService.failures, failures[0] + 3, "exception du bouton arrêtée");
				BlockPos terminalAt = helper.absolutePos(new BlockPos(2, 1, 1));
				helper.assertTrue(TerminalService.open(player, new ToolTarget.World(terminalAt, Direction.UP, Vec3.atCenterOf(terminalAt))), "terminal ouvert");
				helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(player.containerMenu.containerId, target.blockId(),
					TerminalEditPayload.ACTION, THROW)), TerminalService.Outcome.REFUSED, "action du terminal sans exception");
				helper.assertValueEqual(ActionService.failures, failures[0] + 4, "exception du terminal arrêtée");
				player.closeContainer();
				helper.assertTrue(!player.hasDisconnected(), "joueur toujours connecté");
				helper.assertTrue(program.requestRun(""), "lancement demandé");
				double millis = ProgramSettings.tickMillisBudget;
				try {
					ProgramSettings.tickMillisBudget = 0.0;
					ProgramScheduler.tick(helper.getLevel().getServer());
				} finally {
					ProgramSettings.tickMillisBudget = millis;
				}
				helper.assertValueEqual(program.state(), ProgrammableBlockEntity.State.ERROR, "programme en erreur");
				ScriptError error = program.error();
				helper.assertTrue(error != null && error.kind() == ScriptError.Kind.INTERNAL, "erreur interne : " + error);
				helper.assertTrue(!program.hasPending(), "plus de lancement en attente");
				ServerLevel level = helper.getLevel();
				CompoundTag saved = program.saveWithFullMetadata(level.registryAccess());
				BlockPos pos = new BlockPos(3, 1, 2);
				BlockEntity loaded = BlockEntity.loadStatic(helper.absolutePos(pos), helper.getBlockState(pos), saved, level.registryAccess());
				helper.assertTrue(loaded instanceof ProgrammableBlockEntity copy && copy.error() != null
					&& copy.error().kind() == ScriptError.Kind.INTERNAL, "erreur relue du NBT : pas de relance au redémarrage");
				started.stop();
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	// --- 6.C1, relecture : membres d'autrui et plafond de visites ----------------------------------------------------

	/**
	 * Lot seul, zone de 32 × 10 × 32. B colle sous la base de A 9 216 lampes, toutes dans le groupe « Lampes » de A (huit
	 * lampes) :
	 * <ul>
	 *   <li>la minuterie de A bascule son groupe neuf fois dans le tick (neuf emplacements) : les lampes de B, qu'il ne commande
	 *       pas, lui coûtent une visite par emplacement, pas 9 216 ; avant, chaque emplacement les parcourait une à une et le
	 *       budget de visites de A s'épuisait dès le premier ;</li>
	 *   <li>B, lui, vise ce groupe de plus de 8 192 membres avec une action qu'aucune lampe n'a ({@code trigger_now}) : c'est
	 *       le plafond de visites qui arrête la boucle, à {@link LogicSettings#visitsPerConstructPerTick} visites exactement.</li>
	 * </ul>
	 */
	@GameTest(environment = VISITS, structure = HUGE, maxTicks = 200)
	public void foreignMembersCostOneVisit(GameTestHelper helper) {
		UUID a = UUID.randomUUID();
		UUID b = UUID.randomUUID();
		List<InteriorLightBlockEntity> lightsB = new ArrayList<>(9_216);
		for (int y = 0; y < 9; y++) {
			for (int x = 0; x < 32; x++) {
				for (int z = 0; z < 32; z++) {
					InteriorLightBlockEntity light = place(helper, new BlockPos(x, y, z), ModBlocks.INTERIOR_LIGHT.defaultBlockState(),
						InteriorLightBlockEntity.class, b);
					light.addGroup("Lampes");
					lightsB.add(light);
				}
			}
		}
		TimerBlockEntity timerA = timer(helper, new BlockPos(0, 9, 0), a);
		List<InteriorLightBlockEntity> lightsA = new ArrayList<>();
		for (int x = 1; x <= 8; x++) {
			InteriorLightBlockEntity light = place(helper, new BlockPos(x, 9, 0), ModBlocks.INTERIOR_LIGHT.defaultBlockState(),
				InteriorLightBlockEntity.class, a);
			light.addGroup("Lampes");
			lightsA.add(light);
		}
		BatteryBlockEntity sourceB = battery(helper, new BlockPos(31, 9, 31), b);
		ActionSlot[] slots = new ActionSlot[ActionList.SIZE];
		java.util.Arrays.fill(slots, new ActionSlot(new ActionTarget.GroupRef("Lampes"), "onoff"));
		ActionList nineSlots = list(slots);
		helper.startSequence()
			.thenWaitUntil(() -> {
				GridContext context = timerA.gridContext();
				helper.assertTrue(context != null && sourceB.gridContext() != null, "grille statique formée");
				Construct construct = ConstructResolver.resolve(context);
				helper.assertValueEqual(construct.members().size(), 1, "une seule construction");
				helper.assertValueEqual(construct.group("Lampes").size(), 9_224, "groupe de 9 224 lampes");
			})
			.thenExecute(() -> {
				long before = ActionService.visited;
				int accepted = ActionService.performAll(timerA.gridContext(), new Agent.BlockAgent(timerA), nineSlots);
				long visits = ActionService.visited - before;
				SpaceCraft.LOGGER.info("Audit 6.C1 (relecture) : neuf emplacements de A sur ses 8 lampes et les 9 216 de B : {} visites", visits);
				helper.assertValueEqual(accepted, ActionList.SIZE, "les neuf emplacements de A exécutés : A n'est pas freiné");
				helper.assertTrue(visits <= (long) ActionList.SIZE * (2 + lightsA.size()), "une visite pour toutes les lampes de B : " + visits);
				helper.assertTrue(lightsA.stream().noneMatch(InteriorLightBlockEntity::isEnabled), "lampes de A basculées neuf fois");
				helper.assertTrue(lightsB.stream().allMatch(InteriorLightBlockEntity::isEnabled), "lampes de B intactes");
			})
			.thenExecuteAfter(1, () -> {
				long before = ActionService.visited;
				ActionService.Result result = ActionService.perform(sourceB.gridContext(), new Agent.BlockAgent(sourceB),
					new ActionSlot(new ActionTarget.GroupRef("Lampes"), "trigger_now"));
				long visits = ActionService.visited - before;
				helper.assertValueEqual(result, ActionService.Result.THROTTLED, "le plafond de visites arrête la boucle");
				helper.assertValueEqual(visits, (long) LogicSettings.visitsPerConstructPerTick, "visites au plafond, pas une de plus");
				lightsA.forEach(light -> light.setEnabled(true));
			})
			.thenSucceed();
	}

	/**
	 * Contre-revue : 200 lampes sans poseur collées à la base de A, dans son groupe « Libres », toutes dans le claim d'un autre
	 * (mod de protection de test) : la liste de A laisse leur partition après {@link ActionService#NO_PLACER_REFUSALS} refus
	 * consécutifs, au lieu d'interroger les protections pour chacune ; ses propres lampes du groupe sont basculées.
	 */
	@GameTest(structure = WIDE, maxTicks = 100)
	public void noPlacerMembersCutAfterRefusals(GameTestHelper helper) {
		UUID a = UUID.randomUUID();
		List<InteriorLightBlockEntity> free = new ArrayList<>();
		List<BlockPos> denied = new ArrayList<>();
		for (int y = 1; y <= 2; y++) {
			for (int x = 0; x < 10; x++) {
				for (int z = 0; z < 10; z++) {
					BlockPos pos = new BlockPos(x, y, z);
					InteriorLightBlockEntity light = place(helper, pos, ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class, null);
					light.addGroup("Libres");
					free.add(light);
					denied.add(helper.absolutePos(pos));
				}
			}
		}
		TimerBlockEntity timerA = timer(helper, new BlockPos(0, 3, 0), a);
		List<InteriorLightBlockEntity> own = new ArrayList<>();
		for (int x = 1; x <= 4; x++) {
			InteriorLightBlockEntity light = place(helper, new BlockPos(x, 3, 0), ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class, a);
			light.addGroup("Libres");
			own.add(light);
		}
		helper.startSequence()
			.thenWaitUntil(() -> {
				GridContext context = timerA.gridContext();
				helper.assertTrue(context != null, "grille statique formée");
				helper.assertValueEqual(ConstructResolver.resolve(context).group("Libres").size(), 204, "groupe de 204 lampes");
			})
			.thenExecute(() -> {
				int deniedBefore = ActionService.denied;
				long visitsBefore = ActionService.visited;
				int accepted;
				DENIED_USE.addAll(denied);
				try {
					accepted = ActionService.performAll(timerA.gridContext(), new Agent.BlockAgent(timerA),
						list(new ActionSlot(new ActionTarget.GroupRef("Libres"), "onoff")));
				} finally {
					DENIED_USE.removeAll(denied);
				}
				helper.assertValueEqual(accepted, 1, "emplacement pris en compte");
				helper.assertValueEqual(ActionService.denied - deniedBefore, ActionService.NO_PLACER_REFUSALS,
					"partition sans poseur laissée après les refus consécutifs");
				helper.assertValueEqual(ActionService.visited - visitsBefore, 1L + ActionService.NO_PLACER_REFUSALS + own.size(),
					"visites : la cible, les refus, les lampes de A");
				helper.assertTrue(own.stream().noneMatch(InteriorLightBlockEntity::isEnabled), "lampes de A basculées");
				helper.assertTrue(free.stream().allMatch(InteriorLightBlockEntity::isEnabled), "lampes du claim intactes");
				own.forEach(light -> light.setEnabled(true));
			})
			.thenSucceed();
	}
}
