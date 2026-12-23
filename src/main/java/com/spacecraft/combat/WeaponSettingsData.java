package com.spacecraft.combat;

import com.mojang.serialization.Codec;
import com.spacecraft.SpaceCraft;
import com.spacecraft.group.GroupService;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * Règles des armes gardées avec le monde (P9, lot 4) : {@code data/spacecraft/weapon_rules.dat}, écrit par
 * {@code /spacecraft weapons} et relu au démarrage du serveur ({@link #load}). Un monde où personne ne les a changées n'a pas
 * de fichier : les valeurs par défaut s'appliquent (armes inactives sur serveur dédié).
 */
public final class WeaponSettingsData extends SavedData {
	static final Codec<WeaponSettingsData> CODEC = WeaponSettings.Rules.CODEC.fieldOf("rules").codec()
		.xmap(WeaponSettingsData::new, data -> data.rules);
	public static final SavedDataType<WeaponSettingsData> TYPE = new SavedDataType<>(SpaceCraft.id("weapon_rules"), WeaponSettingsData::new, CODEC,
		null);

	private WeaponSettings.Rules rules;

	public WeaponSettingsData() {
		this(WeaponSettings.Rules.DEFAULTS);
	}

	private WeaponSettingsData(WeaponSettings.Rules rules) {
		this.rules = rules;
	}

	public WeaponSettings.Rules rules() {
		return rules;
	}

	/** Règles du monde appliquées aux réglages statiques (démarrage du serveur). */
	public static void load(MinecraftServer server) {
		WeaponSettings.apply(server.getDataStorage().computeIfAbsent(TYPE).rules);
		// Le tir ami des équipes des groupes suit la règle dès le démarrage (les équipes gardées par le tableau des scores peuvent
		// avoir l'ancienne valeur, par exemple après un changement du défaut).
		GroupService.onWeaponRulesChanged(server);
	}

	/** Nouvelles règles : appliquées et sauvegardées avec le monde. */
	public static void store(MinecraftServer server, WeaponSettings.Rules rules) {
		WeaponSettingsData data = server.getDataStorage().computeIfAbsent(TYPE);
		data.rules = rules;
		data.setDirty();
		WeaponSettings.apply(rules);
		// Tir ami des équipes des groupes du mod (docs/SOCIAL_DESIGN.md §2) : suit la règle friendly_fire.
		GroupService.onWeaponRulesChanged(server);
	}
}
