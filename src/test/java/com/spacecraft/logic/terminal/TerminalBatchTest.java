package com.spacecraft.logic.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import java.util.Arrays;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Commandes de plusieurs blocs choisis ({@link TerminalBatch}) : marche/arrêt d'ensemble (blocs sans marche/arrêt ignorés), actions
 * communes à tous (ordre, sans argument, sans marche/arrêt, sans action d'un bloc seul, bascule remplacée par ses deux actions nettes).
 * Types de blocs de Minecraft, déclarés ici : le registre des actions n'est pas vidé, chaque type ne sert qu'à ce test.
 */
class TerminalBatchTest {
	/** Une « porte », un « connecteur », une « caméra » et un « moteur » d'essai. */
	private static final BlockEntityType<?> DOOR = BlockEntityTypes.BELL;
	private static final BlockEntityType<?> CONNECTOR = BlockEntityTypes.BEACON;
	private static final BlockEntityType<?> CAMERA = BlockEntityTypes.CONDUIT;
	private static final BlockEntityType<?> MOTOR = BlockEntityTypes.LECTERN;
	private static final BlockEntityType<?> SORTER = BlockEntityTypes.JUKEBOX;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		BlockActions.register(DOOR, actions("onoff", "on", "off", "open", "close", "toggle", "redstone_toggle"));
		BlockActions.register(CONNECTOR, actions("lock_toggle", "lock", "unlock", "redstone_toggle", "open"));
		BlockActions.register(CAMERA, actions("view", "redstone_toggle"));
		BlockActions.register(MOTOR, actions("lock_toggle", "reverse"));
		BlockActions.register(SORTER, actions("blacklist_on", "blacklist_off", "blacklist_toggle"));
		BlockActions.register(MOTOR, List.of(ActionDef.of("redstone_toggle", ArgType.number(0, 1), call -> true)));
	}

	private static List<ActionDef> actions(String... ids) {
		return Arrays.stream(ids).map(id -> ActionDef.of(id, ArgType.NONE, call -> true)).toList();
	}

	private static List<String> common(BlockEntityType<?>... types) {
		return TerminalBatch.commonActions(List.of(types)).stream().map(ActionDef::id).toList();
	}

	private static TerminalEntry entry(int flags) {
		return new TerminalEntry(1L, 0, BlockPos.ZERO, Blocks.BELL, DOOR, "", 0, flags, "", Float.NaN);
	}

	@Test
	void onOffCountsOnlyBlocksWithASwitch() {
		TerminalEntry on = entry(TerminalEntry.ON_OFF | TerminalEntry.ENABLED);
		TerminalEntry off = entry(TerminalEntry.ON_OFF);
		// Un cargo : toujours « activé », mais sans marche/arrêt.
		TerminalEntry cargo = entry(TerminalEntry.ENABLED);
		assertNull(TerminalBatch.onOff(List.of()));
		assertNull(TerminalBatch.onOff(List.of(cargo, cargo)), "aucun bloc à marche/arrêt : pas de boutons");
		TerminalBatch.OnOff mixed = TerminalBatch.onOff(List.of(on, off, cargo, off));
		assertEquals(new TerminalBatch.OnOff(1, 3), mixed);
		assertFalse(mixed.allOn() || mixed.allOff());
		assertTrue(TerminalBatch.onOff(List.of(on, cargo, on)).allOn());
		assertTrue(TerminalBatch.onOff(List.of(off, cargo)).allOff());
	}

	@Test
	void commonActionsAreDeclaredByAll() {
		assertEquals(List.of(), common());
		assertEquals(List.of("open", "close", "redstone_toggle"), common(DOOR, DOOR), "ni marche/arrêt, ni bascule qui a ses deux actions nettes");
		assertEquals(List.of("open", "redstone_toggle"), common(DOOR, CONNECTOR, DOOR), "communes, dans l'ordre du premier type");
		assertEquals(List.of("redstone_toggle", "open"), common(CONNECTOR, DOOR));
		assertEquals(List.of("redstone_toggle"), common(CAMERA, CAMERA), "la vue d'une caméra : un bloc à la fois");
		assertEquals(List.of("lock_toggle"), common(CONNECTOR, MOTOR), "bascule gardée : ses actions nettes ne sont pas communes");
		assertEquals(List.of("blacklist_on", "blacklist_off"), common(SORTER, SORTER), "sens d'une liste : jamais inversé en groupe");
		assertEquals(List.of(), common(DOOR, MOTOR), "même identifiant, mais avec un argument");
	}

	@Test
	void acceptsWhatAGroupActionWould() {
		assertTrue(TerminalBatch.accepts(DOOR, "off"));
		assertTrue(TerminalBatch.accepts(DOOR, "toggle"), "pas proposée, mais déclarée");
		assertFalse(TerminalBatch.accepts(CONNECTOR, "close"), "pas déclarée");
		assertFalse(TerminalBatch.accepts(MOTOR, "redstone_toggle"), "avec argument");
		assertFalse(TerminalBatch.accepts(CAMERA, "view"), "un bloc seul");
	}
}
