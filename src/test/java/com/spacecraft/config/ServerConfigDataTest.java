package com.spacecraft.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.combat.VanillaBlockSettings;
import com.spacecraft.forcefield.ForceFieldSettings;
import com.spacecraft.group.GroupSettings;
import com.spacecraft.network.payload.TerminalGroupsPayload;
import com.spacecraft.remote.RemoteSettings;
import com.spacecraft.remote.camera.CameraSettings;
import com.spacecraft.shield.ShieldSettings;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.DockSettings;
import com.spacecraft.ship.limit.ShipLimitSettings;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Réglages serveur ({@code /spacecraft config}) : registre, bornes, valeurs relues du fichier du monde. */
class ServerConfigDataTest {
	@AfterEach
	void resetSettings() {
		ServerSettings.resetAll();
	}

	private static ServerConfigData read(String json) {
		return ServerConfigData.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
	}

	@Test
	void factionSettingsHaveTheirDefaultsAndBounds() {
		assertEquals(5, GroupSettings.MAX_MEMBERS.get());
		assertEquals(1, GroupSettings.MAX_MEMBERS.min());
		assertEquals(32, GroupSettings.MAX_MEMBERS.max());
		assertEquals(16, GroupSettings.MAX_PENDING_INVITES.get());
		assertEquals(8, GroupSettings.MAX_RECEIVED_INVITES.get());
		assertEquals(0, GroupSettings.MAX_BANNED.min());
		assertEquals(64, GroupSettings.MAX_BANNED.get());
		assertEquals(72, GroupSettings.INVITE_HOURS.get());
		assertEquals(720, GroupSettings.INVITE_HOURS.max());
		assertEquals(10, GroupSettings.DECLINE_COOLDOWN_MINUTES.get());
		assertEquals(1_440, GroupSettings.DECLINE_COOLDOWN_MINUTES.max());
		// Lot 3 de la commande à distance : remote.far_view, 17e réglage ; lot 5 : remote.max_autopilots_per_owner et
		// remote.autopilot_keep_range, 18e et 19e ; lot 6 : cameras.max_scan_range, 20e ; lot 6B : cameras.linked_view_radius, 21e.
		// Bouclier et champ de force : leurs réglages suivent, comptés par leur famille ; terminal.max_blocks ferme la liste.
		assertEquals(22 + ShieldSettings.ALL.size() + ForceFieldSettings.ALL.size(), ServerSettings.ALL.size());
		assertEquals(7, ShieldSettings.ALL.size());
		assertEquals(3, ForceFieldSettings.ALL.size());
		IntSetting linked = ServerSettings.find("cameras.linked_view_radius");
		assertEquals(CameraSettings.LINKED_VIEW_RADIUS, linked);
		assertEquals(4, linked.get(), "défaut : 4 chunks (81 chunks chargés sans simulation)");
		assertEquals(0, linked.min(), "0 coupe les vues liées");
		assertEquals("config.spacecraft.cameras.linked_view_radius", linked.descriptionKey());
		assertNotNull(ServerSettings.find("factions.max_members"));
		// Famille « vaisseaux » (limite de vaisseaux par joueur) : 0, pas de limite, par défaut.
		assertEquals(ShipLimitSettings.DEFAULT_LIMIT, ServerSettings.find("ships.default_limit"));
		assertEquals(0, ShipLimitSettings.DEFAULT_LIMIT.get());
		assertEquals(0, ShipLimitSettings.DEFAULT_LIMIT.min());
		assertEquals(1_000, ShipLimitSettings.DEFAULT_LIMIT.max());
		assertNull(ServerSettings.find("factions.nope"));
		assertEquals(ServerSettings.ALL.size(), ServerSettings.names().stream().distinct().count(), "noms uniques");
	}

	/** Tailles des vaisseaux et des plans : défauts d'avant (4 096, 16 384, 4 096, 256), bornes, ordre d'affichage après les autres. */
	@Test
	void sizeSettingsHaveTheirDefaultsAndBounds() {
		assertEquals(List.of("ships.max_assembly_blocks", "ships.max_blocks", "blueprints.max_blocks", "blueprints.max_sections"),
			ServerSettings.names().subList(7, 11));
		assertEquals(ShipSettings.MAX_ASSEMBLY_BLOCKS, ServerSettings.find("ships.max_assembly_blocks"));
		assertEquals(4_096, ShipSettings.MAX_ASSEMBLY_BLOCKS.get());
		assertEquals(1, ShipSettings.MAX_ASSEMBLY_BLOCKS.min());
		assertEquals(ShipSettings.ASSEMBLY_CEILING, ShipSettings.MAX_ASSEMBLY_BLOCKS.max());
		assertEquals(ShipSettings.MAX_BLOCKS, ServerSettings.find("ships.max_blocks"));
		assertEquals(16_384, ShipSettings.MAX_BLOCKS.get());
		assertEquals(0, ShipSettings.MAX_BLOCKS.min());
		assertEquals(1_000_000, ShipSettings.MAX_BLOCKS.max());
		assertEquals(BlueprintSettings.MAX_BLOCKS, ServerSettings.find("blueprints.max_blocks"));
		assertEquals(4_096, BlueprintSettings.MAX_BLOCKS.get());
		assertEquals(1, BlueprintSettings.MAX_BLOCKS.min());
		assertEquals(BlueprintSettings.MAX_BLOCKS_CEILING, BlueprintSettings.MAX_BLOCKS.max());
		assertEquals(BlueprintSettings.MAX_SECTIONS, ServerSettings.find("blueprints.max_sections"));
		assertEquals(256, BlueprintSettings.MAX_SECTIONS.get());
		assertEquals(1, BlueprintSettings.MAX_SECTIONS.min());
		assertEquals(BlueprintSettings.MAX_SECTIONS_CEILING, BlueprintSettings.MAX_SECTIONS.max());
		assertEquals(new BlueprintSettings.Limits(4_096, 256), BlueprintSettings.Limits.current());
		assertEquals(new BlueprintSettings.Limits(16_384, 1_024), BlueprintSettings.Limits.CEILING);
		assertTrue(ServerSettings.overrides().isEmpty(), "rien à garder avec le monde aux défauts");
	}

	/**
	 * Famille « blocs vanilla » (chantier vanilla-armor), en fin d'affichage : plafond à bord de 180 points (sous l'armure légère,
	 * 200), réparation du monde en 1 h (0 : jamais).
	 */
	@Test
	void vanillaBlockSettingsHaveTheirDefaultsAndBounds() {
		assertEquals(List.of("vanilla_blocks.ship_max_points", "vanilla_blocks.world_recovery_seconds"), ServerSettings.names().subList(11, 13));
		assertEquals(VanillaBlockSettings.SHIP_MAX_POINTS, ServerSettings.find("vanilla_blocks.ship_max_points"));
		assertEquals(180, VanillaBlockSettings.SHIP_MAX_POINTS.get());
		assertEquals(1, VanillaBlockSettings.SHIP_MAX_POINTS.min());
		assertEquals(10_000, VanillaBlockSettings.SHIP_MAX_POINTS.max());
		assertEquals(VanillaBlockSettings.WORLD_RECOVERY_SECONDS, ServerSettings.find("vanilla_blocks.world_recovery_seconds"));
		assertEquals(3_600, VanillaBlockSettings.WORLD_RECOVERY_SECONDS.get());
		assertEquals(0, VanillaBlockSettings.WORLD_RECOVERY_SECONDS.min());
		assertEquals(604_800, VanillaBlockSettings.WORLD_RECOVERY_SECONDS.max());
		assertEquals(72_000L, VanillaBlockSettings.worldRecoveryTicks());
	}

	/** {@code ships.max_blocks = 0} (pas de limite) et {@code blueprints.max_blocks} à l'enveloppe : gardés puis relus. */
	@Test
	void sizeSettingsAreReadBackAfterSaving() {
		ShipSettings.MAX_BLOCKS.set(0);
		BlueprintSettings.MAX_BLOCKS.set(BlueprintSettings.MAX_BLOCKS_CEILING);
		JsonElement json = ServerConfigData.CODEC.encodeStart(JsonOps.INSTANCE, dataOf(ServerSettings.overrides())).getOrThrow();
		assertEquals(2, json.getAsJsonObject().getAsJsonObject("settings").size(), "seules les valeurs hors défaut sont écrites");
		ServerSettings.resetAll();
		assertEquals(16_384, ShipSettings.MAX_BLOCKS.get());
		ServerSettings.apply(ServerConfigData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().values());
		assertEquals(0, ShipSettings.MAX_BLOCKS.get());
		assertEquals(16_384, BlueprintSettings.MAX_BLOCKS.get());
		assertEquals(4_096, ShipSettings.MAX_ASSEMBLY_BLOCKS.get(), "les autres gardent leur défaut");
		assertEquals(256, BlueprintSettings.MAX_SECTIONS.get());
	}

	/** Hors bornes dans le fichier ({@code ships.max_assembly_blocks = 0}, plus que l'enveloppe des plans) : défaut gardé. */
	@Test
	void outOfBoundsSizeSettingsInTheFileAreIgnored() {
		ServerConfigData data = read("""
			{"settings": {"ships.max_assembly_blocks": 0, "blueprints.max_blocks": 16385, "blueprints.max_sections": 1025,
			"ships.max_blocks": 1000001}}""");
		assertTrue(data.values().isEmpty(), "aucune valeur hors bornes gardée : " + data.values());
		ServerSettings.apply(data.values());
		assertEquals(4_096, ShipSettings.MAX_ASSEMBLY_BLOCKS.get());
		assertEquals(4_096, BlueprintSettings.MAX_BLOCKS.get());
		assertEquals(256, BlueprintSettings.MAX_SECTIONS.get());
		assertEquals(16_384, ShipSettings.MAX_BLOCKS.get());
		assertThrows(IllegalArgumentException.class, () -> ShipSettings.MAX_ASSEMBLY_BLOCKS.set(ShipSettings.ASSEMBLY_CEILING + 1));
		assertThrows(IllegalArgumentException.class, () -> BlueprintSettings.MAX_SECTIONS.set(0));
	}

	/**
	 * Amarrage : force de rupture d'une saisie par patin (P8_DESIGN §5.6), 3 000 kN par patin par défaut, 0 = incassable ;
	 * affichée après les blocs vanilla (le sous-intervalle des tailles ne bouge pas). Gardée puis relue ; hors bornes dans le
	 * fichier : défaut.
	 */
	@Test
	void grabBreakForceHasItsDefaultBoundsAndIsReadBack() {
		assertEquals(DockSettings.GRAB_BREAK_FORCE_KN, ServerSettings.find("docking.grab_break_force_kn"));
		// Famille « amarrage » affichée après les blocs vanilla (le sous-intervalle des tailles ne bouge pas).
		assertEquals(DockSettings.ALL, ServerSettings.ALL.subList(13, 13 + DockSettings.ALL.size()));
		assertEquals(DockSettings.GRAB_BREAK_FORCE_KN, DockSettings.ALL.getFirst());
		assertEquals(3_000, DockSettings.GRAB_BREAK_FORCE_KN.get());
		assertEquals(0, DockSettings.GRAB_BREAK_FORCE_KN.min());
		assertEquals(1_000_000, DockSettings.GRAB_BREAK_FORCE_KN.max());
		assertEquals("config.spacecraft.docking.grab_break_force_kn", DockSettings.GRAB_BREAK_FORCE_KN.descriptionKey());
		DockSettings.GRAB_BREAK_FORCE_KN.set(0);
		JsonElement json = ServerConfigData.CODEC.encodeStart(JsonOps.INSTANCE, dataOf(ServerSettings.overrides())).getOrThrow();
		ServerSettings.resetAll();
		assertEquals(3_000, DockSettings.GRAB_BREAK_FORCE_KN.get());
		ServerSettings.apply(ServerConfigData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().values());
		assertEquals(0, DockSettings.GRAB_BREAK_FORCE_KN.get());
		assertTrue(read("{\"settings\": {\"docking.grab_break_force_kn\": 1000001}}").values().isEmpty());
		assertTrue(read("{\"settings\": {\"docking.grab_break_force_kn\": -1}}").values().isEmpty());
	}

	/**
	 * Amarrage : débit d'éjection d'un connecteur en mode Éjecter (revue I1 du trieur), 1 280 objets par seconde par défaut (64 jusqu'à la
	 * 0.3.0), 0 = mode Éjecter désactivé ; dernier de la famille. Gardé puis relu ; hors bornes dans le fichier : défaut. Seules les
	 * valeurs différentes du défaut sont écrites : un monde resté à l'ancien défaut n'a rien dans son fichier et prend le nouveau, une
	 * valeur choisie par un administrateur reste la sienne.
	 */
	@Test
	void ejectRateHasItsDefaultBoundsAndIsReadBack() {
		IntSetting rate = ServerSettings.find("connectors.eject_items_per_second");
		assertNotNull(rate, "réglage du débit d'éjection");
		assertEquals(rate, DockSettings.ALL.getLast());
		assertEquals(1_280, rate.get());
		assertEquals(0, rate.min());
		assertEquals(12_800, rate.max());
		assertEquals("config.spacecraft.connectors.eject_items_per_second", rate.descriptionKey());
		rate.set(0);
		JsonElement json = ServerConfigData.CODEC.encodeStart(JsonOps.INSTANCE, dataOf(ServerSettings.overrides())).getOrThrow();
		ServerSettings.resetAll();
		assertEquals(1_280, rate.get());
		ServerSettings.apply(ServerConfigData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().values());
		assertEquals(0, rate.get());
		ServerSettings.resetAll();
		ServerSettings.apply(read("{\"settings\": {}}").values());
		assertEquals(1_280, rate.get(), "monde resté à l'ancien défaut : rien d'écrit, nouveau défaut");
		ServerSettings.apply(read("{\"settings\": {\"connectors.eject_items_per_second\": 200}}").values());
		assertEquals(200, rate.get(), "valeur choisie : gardée");
		ServerSettings.resetAll();
		assertTrue(read("{\"settings\": {\"connectors.eject_items_per_second\": 12801}}").values().isEmpty());
		assertTrue(read("{\"settings\": {\"connectors.eject_items_per_second\": -1}}").values().isEmpty());
	}

	/**
	 * Terminal : nombre de blocs listés dans le menu K, 1 024 par défaut, 4 000 au plus (ce qu'un paquet du client peut choisir d'un
	 * coup). Gardé puis relu ; hors bornes dans le fichier : défaut.
	 */
	@Test
	void terminalListHasItsDefaultBoundsAndIsReadBack() {
		IntSetting blocks = ServerSettings.find("terminal.max_blocks");
		assertNotNull(blocks, "réglage de la liste du menu K");
		assertEquals(blocks, ServerSettings.ALL.getLast());
		assertEquals(1_024, blocks.get());
		assertEquals(1, blocks.min());
		assertEquals(TerminalGroupsPayload.MAX_BLOCKS, blocks.max());
		assertEquals(4_000, blocks.max());
		assertEquals("config.spacecraft.terminal.max_blocks", blocks.descriptionKey());
		blocks.set(4_000);
		JsonElement json = ServerConfigData.CODEC.encodeStart(JsonOps.INSTANCE, dataOf(ServerSettings.overrides())).getOrThrow();
		ServerSettings.resetAll();
		assertEquals(1_024, blocks.get());
		ServerSettings.apply(ServerConfigData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().values());
		assertEquals(4_000, blocks.get());
		ServerSettings.resetAll();
		assertTrue(read("{\"settings\": {\"terminal.max_blocks\": 4001}}").values().isEmpty());
		assertTrue(read("{\"settings\": {\"terminal.max_blocks\": 0}}").values().isEmpty());
	}

	/**
	 * Commande à distance (REMOTE_CONTROL_DESIGN, lot 2) : {@code remote.enabled}, 1 (permise) par défaut, 0 ou 1 ; famille affichée
	 * en dernier, suivie des caméras (lot 6). Gardée puis relue ; hors bornes dans le fichier : défaut.
	 */
	@Test
	void remoteEnabledHasItsDefaultBoundsAndIsReadBack() {
		IntSetting enabled = ServerSettings.find("remote.enabled");
		assertEquals(RemoteSettings.ENABLED, enabled);
		int remoteEnd = ServerSettings.ALL.indexOf(CameraSettings.ALL.getFirst());
		assertEquals(RemoteSettings.ALL, ServerSettings.ALL.subList(remoteEnd - RemoteSettings.ALL.size(), remoteEnd));
		assertEquals(CameraSettings.ALL, ServerSettings.ALL.subList(remoteEnd, remoteEnd + CameraSettings.ALL.size()));
		assertEquals(1, enabled.get());
		assertTrue(RemoteSettings.enabled());
		assertEquals(0, enabled.min());
		assertEquals(1, enabled.max());
		assertEquals("config.spacecraft.remote.enabled", enabled.descriptionKey());
		enabled.set(0);
		assertFalse(RemoteSettings.enabled());
		JsonElement json = ServerConfigData.CODEC.encodeStart(JsonOps.INSTANCE, dataOf(ServerSettings.overrides())).getOrThrow();
		ServerSettings.resetAll();
		assertEquals(1, enabled.get());
		ServerSettings.apply(ServerConfigData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().values());
		assertEquals(0, enabled.get());
		ServerSettings.resetAll();
		assertTrue(read("{\"settings\": {\"remote.enabled\": 2}}").values().isEmpty());
		assertTrue(read("{\"settings\": {\"remote.enabled\": -1}}").values().isEmpty());
	}

	/** Lot 3 : {@code remote.far_view}, 1 (vue déportée) par défaut, 0 ou 1, après {@code remote.enabled} ; hors bornes : défaut. */
	@Test
	void remoteFarViewHasItsDefaultAndBounds() {
		IntSetting farView = ServerSettings.find("remote.far_view");
		assertEquals(RemoteSettings.FAR_VIEW, farView);
		assertEquals(List.of(RemoteSettings.ENABLED, RemoteSettings.FAR_VIEW, RemoteSettings.MAX_AUTOPILOTS_PER_OWNER,
			RemoteSettings.AUTOPILOT_KEEP_RANGE), RemoteSettings.ALL);
		assertEquals(1, farView.get());
		assertTrue(RemoteSettings.farView());
		assertEquals(0, farView.min());
		assertEquals(1, farView.max());
		assertEquals("config.spacecraft.remote.far_view", farView.descriptionKey());
		farView.set(0);
		assertFalse(RemoteSettings.farView());
		ServerSettings.resetAll();
		assertTrue(RemoteSettings.farView());
		assertTrue(read("{\"settings\": {\"remote.far_view\": 2}}").values().isEmpty());
	}

	/** Lot 5 : plafond des pilotes automatiques par propriétaire (8) et distance de l'équipage qui garde les chunks (2 000 m). */
	@Test
	void autopilotSettingsHaveTheirDefaultsAndBounds() {
		IntSetting cap = ServerSettings.find("remote.max_autopilots_per_owner");
		assertEquals(RemoteSettings.MAX_AUTOPILOTS_PER_OWNER, cap);
		assertEquals(8, cap.get());
		assertEquals(0, cap.min());
		assertEquals(256, cap.max());
		assertEquals("config.spacecraft.remote.max_autopilots_per_owner", cap.descriptionKey());
		IntSetting range = ServerSettings.find("remote.autopilot_keep_range");
		assertEquals(RemoteSettings.AUTOPILOT_KEEP_RANGE, range);
		assertEquals(2_000, range.get());
		assertEquals(0, range.min());
		assertEquals(30_000_000, range.max());
		assertEquals("config.spacecraft.remote.autopilot_keep_range", range.descriptionKey());
		assertTrue(read("{\"settings\": {\"remote.max_autopilots_per_owner\": 300}}").values().isEmpty());
		assertEquals(Map.of("remote.autopilot_keep_range", 500), read("{\"settings\": {\"remote.autopilot_keep_range\": 500}}").values());
	}

	@Test
	void outOfBoundsValueIsRefusedAndNothingChanges() {
		assertThrows(IllegalArgumentException.class, () -> GroupSettings.MAX_MEMBERS.set(0));
		assertThrows(IllegalArgumentException.class, () -> GroupSettings.MAX_MEMBERS.set(33));
		assertEquals(5, GroupSettings.MAX_MEMBERS.get());
		assertFalse(GroupSettings.MAX_MEMBERS.inBounds(33));
		assertTrue(GroupSettings.MAX_BANNED.inBounds(0));
		GroupSettings.MAX_MEMBERS.set(12);
		assertEquals(12, GroupSettings.MAX_MEMBERS.get());
		GroupSettings.MAX_MEMBERS.reset();
		assertEquals(5, GroupSettings.MAX_MEMBERS.get());
	}

	@Test
	void settingsAreReadBackAfterSaving() {
		GroupSettings.MAX_MEMBERS.set(12);
		GroupSettings.INVITE_HOURS.set(24);
		GroupSettings.MAX_BANNED.set(0);
		ServerConfigData data = ServerConfigData.validated(Map.of());
		assertTrue(data.values().isEmpty());
		JsonElement json = ServerConfigData.CODEC.encodeStart(JsonOps.INSTANCE, dataOf(ServerSettings.overrides())).getOrThrow();
		JsonObject settings = json.getAsJsonObject().getAsJsonObject("settings");
		assertEquals(3, settings.size(), "seules les valeurs hors défaut sont écrites");
		ServerSettings.resetAll();
		ServerSettings.apply(ServerConfigData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().values());
		assertEquals(12, GroupSettings.MAX_MEMBERS.get());
		assertEquals(24, GroupSettings.INVITE_HOURS.get());
		assertEquals(0, GroupSettings.MAX_BANNED.get());
		assertEquals(16, GroupSettings.MAX_PENDING_INVITES.get(), "les autres gardent leur défaut");
	}

	/** Données portant ces valeurs, par la lecture du codec (le constructeur est privé). */
	private static ServerConfigData dataOf(Map<String, Integer> values) {
		JsonObject settings = new JsonObject();
		values.forEach(settings::addProperty);
		JsonObject root = new JsonObject();
		root.add("settings", settings);
		return ServerConfigData.CODEC.parse(JsonOps.INSTANCE, root).getOrThrow();
	}

	@Test
	void unknownOrOutOfBoundsSettingsInTheFileAreIgnored() {
		ServerConfigData data = read("""
			{"settings": {"factions.max_members": 9, "factions.future_setting": 3, "factions.max_banned": 500,
			"factions.invite_hours": "beaucoup", "factions.max_pending_invites": 2.5, "factions.max_received_invites": 0}}""");
		assertEquals(Map.of("factions.max_members", 9), data.values());
		ServerSettings.apply(data.values());
		assertEquals(9, GroupSettings.MAX_MEMBERS.get());
		assertEquals(64, GroupSettings.MAX_BANNED.get(), "hors bornes : défaut");
		assertEquals(72, GroupSettings.INVITE_HOURS.get());
		assertEquals(16, GroupSettings.MAX_PENDING_INVITES.get());
		assertEquals(8, GroupSettings.MAX_RECEIVED_INVITES.get());
	}

	@Test
	void applyingAWorldForgetsThePreviousOne() {
		GroupSettings.MAX_MEMBERS.set(20);
		ServerSettings.apply(Map.of("factions.invite_hours", 5));
		assertEquals(5, GroupSettings.MAX_MEMBERS.get(), "le monde suivant n'hérite pas des réglages du précédent");
		assertEquals(5, GroupSettings.INVITE_HOURS.get());
	}

	@Test
	void anEmptyFileGivesTheDefaults() {
		assertTrue(read("{\"settings\": {}}").values().isEmpty());
	}
}
