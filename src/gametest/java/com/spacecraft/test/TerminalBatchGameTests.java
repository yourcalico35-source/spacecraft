package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.logic.terminal.TerminalService.BatchResult;
import com.spacecraft.logic.terminal.TerminalService.Outcome;
import com.spacecraft.network.payload.TerminalActionPayload;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.registry.ModBlocks;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

/**
 * Commandes de plusieurs blocs choisis au terminal de grille (2026-12-25, {@code TerminalService#onAction}) : tout éteindre puis tout
 * rallumer, état mélangé, bloc sans marche/arrêt, bloc d'autrui, identifiant en double ou inconnu, débit, action que tous ne déclarent
 * pas, et les plafonds d'une action de groupe (actions par tick, quota de la file différée).
 *
 * <p>Scène : une barre de blindage et, contre elle, quatre ioniques, une batterie et un cargo (sans marche/arrêt), trois minuteries
 * dessous et une porte double dessus, en une seule grille.
 */
public class TerminalBatchGameTests {
	private static final List<BlockPos> IONS = List.of(new BlockPos(1, 2, 4), new BlockPos(2, 2, 4), new BlockPos(3, 2, 4), new BlockPos(4, 2, 4));
	private static final BlockPos BATTERY = new BlockPos(5, 2, 4);
	private static final BlockPos CARGO = new BlockPos(6, 2, 4);
	private static final List<BlockPos> TIMERS = List.of(new BlockPos(1, 1, 3), new BlockPos(2, 1, 3), new BlockPos(3, 1, 3));
	/** Moitiés basses de la porte double. */
	private static final List<BlockPos> DOORS = List.of(new BlockPos(2, 3, 3), new BlockPos(3, 3, 3));
	private static final BlockPos PLAYER = new BlockPos(3, 2, 1);
	private static final long UNKNOWN = 0x5EEDL;

	// --- Aides -------------------------------------------------------------------------------------------------------

	private static ServerPlayer player(GameTestHelper helper, BlockPos feet, String prefix) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, feet, prefix + "-" + UUID.randomUUID().toString().substring(0, 6));
		TestCleanups.always(helper, () -> {
			player.closeContainer();
			ConstructionTests.remove(helper, player);
		});
		return player;
	}

	/** Comme {@link #player}, dont les messages reçus se lisent. */
	private static PacketProbe probe(GameTestHelper helper, String prefix) {
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, PLAYER, prefix + "-" + UUID.randomUUID().toString().substring(0, 6));
		TestCleanups.always(helper, () -> {
			probe.player.closeContainer();
			probe.remove(helper);
		});
		return probe;
	}

	/** Les messages de lot reçus depuis la dernière lecture sont {@code expected} : clé, blocs non traités, blocs du lot. */
	private static void assertTold(GameTestHelper helper, PacketProbe probe, List<List<Object>> expected, String what) {
		List<List<Object>> told = new ArrayList<>();
		for (String key : List.of(TerminalService.BATCH_AGAIN, TerminalService.BATCH_REST, TerminalService.BATCH_REFUSED)) {
			for (PacketProbe.Received received : probe.chatMessages(key)) {
				List<Object> message = new ArrayList<>(List.of(key));
				message.addAll(List.of(((TranslatableContents) ((ClientboundSystemChatPacket) received.packet()).content().getContents()).getArgs()));
				told.add(message);
			}
		}
		helper.assertValueEqual(told, expected, what);
		probe.reset();
	}

	private static SEBlockEntity block(GameTestHelper helper, BlockPos pos) {
		return helper.getBlockEntity(pos, SEBlockEntity.class);
	}

	private static List<Long> ids(GameTestHelper helper, List<BlockPos> positions) {
		return positions.stream().map(pos -> block(helper, pos).blockId()).toList();
	}

	/** Marche/arrêt des quatre ioniques. */
	private static List<Boolean> ions(GameTestHelper helper) {
		return IONS.stream().map(pos -> block(helper, pos).isEnabled()).toList();
	}

	/** Pose la scène ; la séquence rendue commence quand elle forme une seule grille. */
	private static GameTestSequence scene(GameTestHelper helper) {
		for (int x = 1; x <= 6; x++) {
			helper.setBlock(new BlockPos(x, 2, 3), DockingTests.armor());
		}
		IONS.forEach(pos -> helper.setBlock(pos, FootprintThrusters.state(ModBlocks.ION_THRUSTER, Direction.SOUTH)));
		helper.setBlock(BATTERY, ModBlocks.BATTERY);
		helper.setBlock(CARGO, ModBlocks.SMALL_CARGO_CONTAINER);
		TIMERS.forEach(pos -> helper.setBlock(pos, ModBlocks.TIMER_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH)));
		DOORS.forEach(pos -> TallDoorGameTests.setDoor(helper, pos, Direction.SOUTH));
		List<BlockPos> all = new ArrayList<>(IONS);
		all.addAll(List.of(BATTERY, CARGO));
		all.addAll(TIMERS);
		all.addAll(DOORS);
		return helper.startSequence().thenWaitUntil(() -> {
			BlockGrid grid = null;
			for (BlockPos pos : all) {
				GridContext context = block(helper, pos).gridContext();
				helper.assertTrue(context != null && (grid == null || context.grid() == grid), "bloc en " + pos + " pas encore dans la grille des autres");
				grid = context.grid();
			}
		});
	}

	private static int openTerminal(GameTestHelper helper, ServerPlayer player) {
		BlockPos at = helper.absolutePos(IONS.getFirst());
		RateLimits.forget(player);
		helper.assertTrue(TerminalService.open(player, new ToolTarget.World(at, Direction.UP, Vec3.atCenterOf(at))), "terminal ouvert");
		return player.containerMenu.containerId;
	}

	private static BatchResult act(ServerPlayer player, int containerId, String action, List<Long> blockIds) {
		return TerminalService.onAction(player, new TerminalActionPayload(containerId, blockIds, action));
	}

	private static BatchResult result(int changed, int unchanged, int missing, int denied, int refused) {
		return new BatchResult(changed > 0 ? Outcome.CHANGED : Outcome.UNCHANGED, changed, unchanged, missing, denied, refused);
	}

	// --- Marche/arrêt ------------------------------------------------------------------------------------------------

	/**
	 * Tout éteindre, puis tout rallumer : propulseurs et batterie changent, le cargo (sans marche/arrêt) est passé, un identifiant en double
	 * compte une fois, un inconnu est absent ; un lot rejoué ne change rien. Autre menu ou lot vide : rien ne se passe.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 60)
	public void switchesAllOffThenOn(GameTestHelper helper) {
		ServerPlayer player = player(helper, PLAYER, "marche");
		scene(helper).thenExecute(() -> {
			int id = openTerminal(helper, player);
			List<Long> lot = new ArrayList<>(ids(helper, IONS));
			lot.addAll(ids(helper, List.of(BATTERY, CARGO)));
			lot.addAll(List.of(UNKNOWN, lot.getFirst()));
			helper.assertValueEqual(act(player, id + 1, "off", lot).outcome(), Outcome.NO_MENU, "autre menu");
			helper.assertValueEqual(act(player, id, "off", List.of()).outcome(), Outcome.REFUSED, "aucun bloc");
			helper.assertValueEqual(ions(helper), List.of(true, true, true, true), "rien de changé");
			for (String action : List.of("off", "on")) {
				boolean on = action.equals("on");
				helper.assertValueEqual(act(player, id, action, lot), result(5, 0, 1, 0, 1), "lot « " + action + " »");
				helper.assertValueEqual(ions(helper), List.of(on, on, on, on), "propulseurs après « " + action + " »");
				helper.assertValueEqual(block(helper, BATTERY).isEnabled(), on, "batterie après « " + action + " »");
				helper.assertValueEqual(act(player, id, action, lot), result(0, 5, 1, 0, 1), "lot « " + action + " » rejoué");
			}
			helper.assertTrue(block(helper, CARGO).isEnabled(), "cargo intact");
		}).thenSucceed();
	}

	/** État mélangé : « off » éteint tout et « on » allume tout, quel que soit l'état de chacun (une bascule échangerait les états). */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 60)
	public void mixedStatesEndUpAlike(GameTestHelper helper) {
		ServerPlayer player = player(helper, PLAYER, "melange");
		scene(helper).thenExecute(() -> {
			int id = openTerminal(helper, player);
			List<Long> ions = ids(helper, IONS);
			for (String action : List.of("off", "on")) {
				boolean on = action.equals("on");
				for (int i = 0; i < IONS.size(); i++) {
					block(helper, IONS.get(i)).setEnabled(i == 1);
				}
				helper.assertValueEqual(act(player, id, action, ions), on ? result(3, 1, 0, 0, 0) : result(1, 3, 0, 0, 0), "lot « " + action + " »");
				helper.assertValueEqual(ions(helper), List.of(on, on, on, on), "après « " + action + " »");
			}
		}).thenSucceed();
	}

	/** Protection active : le propulseur d'un autre joueur reste en marche et est compté « interdit », sans arrêter le lot. */
	@GameTest(environment = TopologyTests.PROTECTION, maxTicks = 60)
	public void foreignBlocksAreLeftAlone(GameTestHelper helper) {
		ServerPlayer owner = player(helper, PLAYER, "poseur");
		ServerPlayer stranger = player(helper, PLAYER.east(), "voisin");
		scene(helper).thenExecute(() -> {
			for (int i = 0; i < IONS.size(); i++) {
				block(helper, IONS.get(i)).setPlacer((i == 2 ? stranger : owner).getUUID());
			}
			int id = openTerminal(helper, owner);
			helper.assertValueEqual(act(owner, id, "off", ids(helper, IONS)), result(3, 0, 0, 1, 0), "trois au joueur, un à autrui");
			helper.assertValueEqual(ions(helper), List.of(false, false, true, false), "celui d'autrui intact");
		}).thenSucceed();
	}

	/** Un jeton de débit par lot, du même débit que les modifications simples ; au-delà, rien ne change. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 60)
	public void batchCostsOneRateToken(GameTestHelper helper) {
		ServerPlayer player = player(helper, PLAYER, "debit");
		scene(helper).thenExecute(() -> {
			int id = openTerminal(helper, player);
			List<Long> ions = ids(helper, IONS);
			for (int i = 1; i <= LogicSettings.configPerSecond; i++) {
				helper.assertValueEqual(act(player, id, i % 2 == 0 ? "on" : "off", ions).changed(), 4, "lot " + i);
			}
			helper.assertValueEqual(act(player, id, "off", ions).outcome(), Outcome.RATE_LIMITED, "lot de trop");
			helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(id, ions.getFirst(), TerminalEditPayload.TOGGLE, "")),
				Outcome.RATE_LIMITED, "même débit que les modifications simples");
			helper.assertValueEqual(ions(helper), List.of(true, true, true, true), "lot refusé : rien de changé");
		}).thenSucceed();
	}

	// --- Actions -----------------------------------------------------------------------------------------------------

	/**
	 * Une action propre à un type : la porte double s'ouvre et se ferme d'un lot (son second bloc est déjà dans l'état voulu), la batterie,
	 * qui ne déclare pas l'action, est passée. Une action inconnue, à argument ou d'un bloc seul ne fait rien. Le joueur apprend combien de
	 * blocs ont refusé.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 60)
	public void actionRunsWhereDeclared(GameTestHelper helper) {
		PacketProbe probe = probe(helper, "portes");
		ServerPlayer player = probe.player;
		scene(helper).thenExecute(() -> {
			int id = openTerminal(helper, player);
			List<Long> lot = new ArrayList<>(ids(helper, DOORS));
			lot.add(block(helper, BATTERY).blockId());
			for (boolean open : new boolean[] {true, false}) {
				helper.assertValueEqual(act(player, id, open ? "open" : "close", lot), result(1, 1, 0, 0, 1), "porte double, ouvrir : " + open);
				assertTold(helper, probe, List.of(List.of(TerminalService.BATCH_REFUSED, 1, 3)), "la batterie a refusé");
				for (BlockPos pos : DOORS) {
					helper.assertValueEqual(helper.getBlockState(pos).getValue(SlidingDoorBlock.OPEN), open, "porte en " + pos);
				}
			}
			List<Long> ions = ids(helper, IONS);
			for (String action : List.of("open", "set_thrust_limit", "view", "inconnue")) {
				helper.assertValueEqual(act(player, id, action, ions), result(0, 0, 0, 0, 4), "action « " + action + " » sur des propulseurs");
			}
		}).thenSucceed();
	}

	/**
	 * Plafond d'actions par tick d'une action de groupe (trois ici) : le lot s'arrête là, le reste est compté refusé et ne change pas. Au
	 * tick suivant, le même lot finit le travail : les blocs déjà éteints n'entament pas le plafond. Le joueur lit combien il en reste, et
	 * que recliquer suffit ; rien au second lot.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 60)
	public void batchStopsAtTheActionBudget(GameTestHelper helper) {
		PacketProbe probe = probe(helper, "plafond");
		ServerPlayer player = probe.player;
		int[] id = new int[1];
		Runnable off = () -> {
			int saved = LogicSettings.actionsPerConstructPerTick;
			LogicSettings.actionsPerConstructPerTick = 3;
			try {
				boolean first = ions(helper).getFirst();
				int executed = ActionService.executed;
				BatchResult result = act(player, id[0], "off", ids(helper, IONS));
				helper.assertValueEqual(result, first ? result(3, 0, 0, 0, 1) : result(1, 3, 0, 0, 0), first ? "premier lot" : "second lot");
				helper.assertValueEqual(ActionService.executed - executed, result.changed(), "actions exécutées");
				helper.assertValueEqual(ions(helper), List.of(false, false, false, first), "propulseurs");
				assertTold(helper, probe, first ? List.of(List.of(TerminalService.BATCH_AGAIN, 1, 4)) : List.of(), first ? "premier lot" : "second lot");
			} finally {
				LogicSettings.actionsPerConstructPerTick = saved;
			}
		};
		scene(helper)
			.thenExecute(() -> {
				id[0] = openTerminal(helper, player);
				off.run();
			})
			.thenExecuteAfter(1, off)
			.thenSucceed();
	}

	/** Quota de la file différée (deux ici) : trois minuteries démarrées d'un lot, deux partent au tick suivant, la troisième non. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 60)
	public void batchStopsAtTheDeferredQuota(GameTestHelper helper) {
		PacketProbe probe = probe(helper, "file");
		ServerPlayer player = probe.player;
		scene(helper)
			.thenExecute(() -> {
				int id = openTerminal(helper, player);
				int saved = LogicSettings.deferredPerConstruct;
				LogicSettings.deferredPerConstruct = 2;
				try {
					helper.assertValueEqual(act(player, id, "start", ids(helper, TIMERS)), result(2, 0, 0, 0, 1), "deux en file, une refusée");
					assertTold(helper, probe, List.of(List.of(TerminalService.BATCH_REST, 1, 3)), "une minuterie laissée");
				} finally {
					LogicSettings.deferredPerConstruct = saved;
				}
			})
			.thenExecuteAfter(2, () -> helper.assertValueEqual(TIMERS.stream().map(pos -> helper.getBlockEntity(pos, TimerBlockEntity.class).running()).toList(),
				List.of(true, true, false), "minuteries en marche"))
			.thenSucceed();
	}
}
