package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * Auteur d'une action (P9_DESIGN §4.3) : un joueur (terminal, barre d'outils, bouton) ou un bloc automatique (minuterie,
 * capteur, contrôleur d'événements, programme). Les droits du joueur sont vérifiés par l'appelant avant
 * {@code ActionService#perform} ({@link LogicPermissions}) ; un bloc agit pour le propriétaire de sa grille.
 */
public sealed interface Agent permits Agent.PlayerAgent, Agent.BlockAgent {
	/**
	 * Joueur à présenter aux protections (claims, {@code PlayerBlockBreakEvents}) pour cette action : le joueur lui-même, ou
	 * le faux joueur du propriétaire de la grille du bloc ({@link GridAgent}). À ne pas conserver hors du tick.
	 */
	ServerPlayer actingPlayer(ServerLevel level);

	record PlayerAgent(ServerPlayer player) implements Agent {
		@Override
		public ServerPlayer actingPlayer(ServerLevel level) {
			return player;
		}
	}

	record BlockAgent(SEBlockEntity source) implements Agent {
		@Override
		public ServerPlayer actingPlayer(ServerLevel level) {
			GridContext context = source.gridContext();
			return context == null ? GridAgent.fakePlayer(level, null, "") : GridAgent.of(context, source);
		}
	}
}
