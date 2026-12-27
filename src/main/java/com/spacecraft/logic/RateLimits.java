package com.spacecraft.logic;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.level.ServerPlayer;

/**
 * Débits par joueur des payloads du lot 2 (P9_DESIGN §12) : fenêtres d'une seconde (20 ticks de jeu) par canal (barre
 * d'outils, terminal, ouverture du terminal, édition de listes ; lot 6 : enregistrement d'un programme ; libellés du panneau
 * de boutons visé, appuis sur ses boutons ; plans envoyés et téléchargés). Thread du serveur.
 */
public final class RateLimits {
	public enum Channel {
		TOOLBAR, TERMINAL_EDIT, TERMINAL_OPEN, ACTION_LIST,
		/** Enregistrement de la source d'un bloc programmable (P9, lot 6). */
		PROGRAM_SAVE,
		/** Demande des libellés du panneau de boutons visé ({@link ButtonLabels}). */
		BUTTON_LABELS,
		/** Appui sur un panneau de boutons (multijoueur, contre-revue de l'audit du 2026-12-05). */
		BUTTON_PRESS,
		/** S'asseoir à un siège de la grille du monde (création de sa monture, 2026-10-30). */
		SEAT,
		/** Plan envoyé depuis le PC du joueur (bibliothèque côté client, 2026-12-05). */
		BLUEPRINT_UPLOAD,
		/** {@code /spacecraft blueprint download} : plan de l'ancienne bibliothèque du serveur envoyé sur le PC du joueur. */
		BLUEPRINT_DOWNLOAD,
		/** Plan écrit chargé dans un projecteur par un joueur distant (lecture du dépôt sur le fil du serveur). */
		BLUEPRINT_LOAD,
		/** Aperçu 3D d'un plan demandé par un mod serveur (hôtel des ventes, P9_DESIGN §9.9). */
		BLUEPRINT_PREVIEW,
		/** Refus annoncé d'une projection bâtie en créatif sans droits sur le plan (P9_DESIGN §9.10), pas un payload. */
		PROJECTION_CREATIVE_DENIED,
		/** Couches d'une projection changées pour tous (P9_DESIGN §9.11 : comme les réglages de blocs). */
		PROJECTION_LAYERS,
		/** Prise en main d'un drone à distance (REMOTE_CONTROL_DESIGN, lot 2 : 4 par seconde). */
		REMOTE_REQUEST,
		/** Vue ouverte par une caméra (REMOTE_CONTROL_DESIGN, lot 6 : 8 par seconde). */
		CAMERA_VIEW,
		/** Verrouillage d'une cible par une caméra (REMOTE_CONTROL_DESIGN, lot 6 : 2 par seconde). */
		CAMERA_LOCK,
		/** Liste des drones joignables (REMOTE_CONTROL_DESIGN, lot 3 : 1 par seconde). */
		REMOTE_LIST,
		/** Liste des caméras visibles, locales et liées (REMOTE_CONTROL_DESIGN, lot 6B : 1 par seconde). */
		CAMERA_LIST,
		/** Sortie d'une vue de caméra (revue du lot 6B, I-2 : 16 par seconde). */
		CAMERA_EXIT,
		/** Réglages d'un bloc copiés, collés ou appliqués à tous (2026-12-22) : un jeton par opération, quel que soit le nombre de blocs. */
		BLOCK_SETTINGS,
		/** Changement de tenue à une salle médicale (docs/SUIT_LOOK_DESIGN.md : 10 par seconde). */
		SUIT_LOOK,
		/** Réglage d'un pistolet à peinture (docs/PAINT_DESIGN.md : 10 par seconde). */
		PAINT_GUN,
		/** Passage d'un conteneur cargo à un autre du même réseau ({@code LinkedContainers} : 8 par seconde). */
		LINKED_CONTAINER,
		/** Suppression d'une de ses grilles ({@code GridDeletion} : 2 commandes par seconde, chacune examine toute la grille), pas un payload. */
		GRID_DELETION
	}

	private record Key(UUID player, Channel channel) {
	}

	private static final Map<Key, long[]> WINDOWS = new HashMap<>();

	private RateLimits() {
	}

	public static void initialize() {
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> forget(handler.player));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> WINDOWS.clear());
	}

	/**
	 * Consomme une unité du canal ; faux si le joueur a déjà atteint {@code perSecond} dans la seconde en cours. Horloge : les
	 * ticks du serveur, qui avancent même quand le niveau est gelé ({@code /tick freeze}) ; le temps de jeu du niveau, lui,
	 * s'arrête et la fenêtre ne repartirait plus (revue finale).
	 */
	public static boolean tryConsume(ServerPlayer player, Channel channel, int perSecond) {
		long now = now(player);
		long[] window = WINDOWS.computeIfAbsent(new Key(player.getUUID(), channel), key -> newWindow(now));
		return consume(window, now, perSecond);
	}

	/** Horloge des débits : ticks du serveur (voir {@link #tryConsume}). */
	public static long now(ServerPlayer player) {
		return player.level().getServer().getTickCount();
	}

	/** Fenêtre neuve ({début, compte}), commencée maintenant. */
	public static long[] newWindow(long now) {
		return new long[] {now, 0L};
	}

	/**
	 * Consomme une unité de la fenêtre d'une seconde {@code {début, compte}} (pure, JUnit) : la fenêtre repart quand 20 ticks
	 * sont passés depuis son début (ou si le temps a reculé). Correctif du lot 6 : la fenêtre partait de
	 * {@code Long.MIN_VALUE}, et {@code now - Long.MIN_VALUE} débordait en négatif : elle ne repartait jamais, le débit d'une
	 * session était épuisé une fois pour toutes.
	 */
	public static boolean consume(long[] window, long now, int perSecond) {
		if (now - window[0] >= 20L || now < window[0]) {
			window[0] = now;
			window[1] = 0L;
		}
		return ++window[1] <= perSecond;
	}

	/** Remet à zéro les débits d'un joueur (déconnexion, tests). */
	public static void forget(ServerPlayer player) {
		WINDOWS.keySet().removeIf(key -> key.player().equals(player.getUUID()));
	}
}
