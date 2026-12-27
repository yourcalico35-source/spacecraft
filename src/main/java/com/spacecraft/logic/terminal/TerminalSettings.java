package com.spacecraft.logic.terminal;

import com.spacecraft.config.IntSetting;
import com.spacecraft.network.payload.TerminalGroupsPayload;
import java.util.List;

/**
 * Réglages serveur de la famille « terminal » ({@code /spacecraft config}, {@link com.spacecraft.config.ServerSettings}).
 * {@link #MAX_BLOCKS} : blocs listés au plus dans le terminal de grille (menu K) et dans le choix des cibles des blocs logiques,
 * 1 024 par défaut ; au-delà, l'écran dit « liste limitée à N ». Relu à chaque passage : un terminal ouvert suit un changement. Le
 * maximum est ce qu'un joueur peut choisir d'un coup ({@link TerminalGroupsPayload#MAX_BLOCKS}) : le client ne connaît pas le réglage.
 */
public final class TerminalSettings {
	public static final IntSetting MAX_BLOCKS = new IntSetting("terminal.max_blocks", 1_024, 1, TerminalGroupsPayload.MAX_BLOCKS,
		"config.spacecraft.terminal.max_blocks");

	public static final List<IntSetting> ALL = List.of(MAX_BLOCKS);

	private TerminalSettings() {
	}
}
