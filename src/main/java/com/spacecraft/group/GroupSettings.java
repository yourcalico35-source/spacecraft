package com.spacecraft.group;

import com.spacecraft.config.IntSetting;
import java.util.List;

/**
 * Réglages serveur de la famille « factions » ({@code /spacecraft config}, {@link com.spacecraft.config.ServerSettings}). Les
 * bornes hautes sont les plafonds absolus de {@link GroupRules} (bornes de lecture du réseau). Baisser une limite n'exclut
 * personne et ne supprime rien : un groupe ou une liste déjà au-dessus de la limite garde tout, il ne peut simplement plus
 * grandir tant qu'il n'est pas repassé dessous.
 */
public final class GroupSettings {
	public static final IntSetting MAX_MEMBERS = new IntSetting("factions.max_members", 5, 1, GroupRules.HARD_MAX_MEMBERS,
		"config.spacecraft.factions.max_members");
	public static final IntSetting MAX_PENDING_INVITES = new IntSetting("factions.max_pending_invites", 16, 1, GroupRules.HARD_MAX_PENDING,
		"config.spacecraft.factions.max_pending_invites");
	public static final IntSetting MAX_RECEIVED_INVITES = new IntSetting("factions.max_received_invites", 8, 1, GroupRules.HARD_MAX_RECEIVED,
		"config.spacecraft.factions.max_received_invites");
	public static final IntSetting MAX_BANNED = new IntSetting("factions.max_banned", 64, 0, GroupRules.HARD_MAX_BANNED,
		"config.spacecraft.factions.max_banned");
	public static final IntSetting INVITE_HOURS = new IntSetting("factions.invite_hours", 72, 1, 720, "config.spacecraft.factions.invite_hours");
	public static final IntSetting DECLINE_COOLDOWN_MINUTES = new IntSetting("factions.decline_cooldown_minutes", 10, 0, 1_440,
		"config.spacecraft.factions.decline_cooldown_minutes");

	public static final List<IntSetting> ALL = List.of(MAX_MEMBERS, MAX_PENDING_INVITES, MAX_RECEIVED_INVITES, MAX_BANNED, INVITE_HOURS,
		DECLINE_COOLDOWN_MINUTES);

	private GroupSettings() {
	}
}
