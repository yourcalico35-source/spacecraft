package com.spacecraft.logic.config;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import org.jspecify.annotations.Nullable;

/**
 * Block entity réglable par le payload générique {@code BlockConfigPayload} (P9_DESIGN §4.4) : articulations, minuterie,
 * capteur, contrôleur, bouton, outils, armes, projecteur, programme, lampe ; au lot S, la batterie (mode de charge).
 *
 * <p>Le service de configuration a déjà vérifié le menu, les droits ({@code LogicPermissions#mayConfigure}), le débit,
 * l'existence du champ, son type et ses bornes ({@link ConfigSchema#validate}) avant d'appeler {@link #configure}.
 */
public interface Configurable {
	/** Champs propres au type (identifiants ≥ {@link ConfigSchema#FIRST_BLOCK_FIELD}). */
	ConfigSchema schema();

	/** Applique une valeur déjà validée ; vrai si l'état a changé (l'état de l'écran est alors renvoyé). */
	boolean configure(ServerPlayer player, int fieldId, ConfigValue value);

	/** Valeur courante d'un champ du schéma, pour l'écran générique (null : inconnue). */
	@Nullable ConfigValue configValue(int fieldId);

	/** État structuré propre à l'écran du bloc (listes d'actions, références…), en plus des valeurs ; vide par défaut. */
	default CompoundTag screenState() {
		return new CompoundTag();
	}

	/**
	 * Écran propre du bloc que l'écran générique propose d'ouvrir (revue du lot 5, M-5 ; {@link CommonConfig#OPEN_SCREEN}), ou null :
	 * aucun. Un {@code BlockConfigMenu} sous le type du bloc, sans emplacement : mêmes règles de validité que l'écran générique (à
	 * portée, ou par le terminal de grille), il peut s'ouvrir depuis une ancre distante.
	 */
	default @Nullable MenuProvider ownScreen() {
		return null;
	}

	/** Champs du schéma que l'écran générique ne montre pas (réglés par l'écran propre, illisibles autrement) ; aucun par défaut. */
	default int[] hiddenFields() {
		return new int[0];
	}

	/**
	 * Réglages que les écrans savent reporter sur d'autres blocs du même type (« Appliquer à tous », « Copier », « Coller » ;
	 * {@link SettingsCopyService}) ; aucun par défaut. Jamais un champ en lecture seule ni un champ-commande. Un bloc réglable qui n'en
	 * déclare aucun est nommé, avec sa raison, dans {@code SettingsCopyGameTests}.
	 */
	default CopyableSettings copyable() {
		return CopyableSettings.NONE;
	}

	/** Instantané des réglages hors du schéma ({@link CopyableSettings#extra}), pour « Copier » ; null par défaut : aucun. */
	default @Nullable CopiedExtra copyExtra() {
		return null;
	}

	/** Cette valeur copiée peut-elle être collée ici ? Non pour une valeur qui détruirait des objets : le joueur la choisit à la main. */
	default boolean acceptsPaste(int fieldId, ConfigValue value) {
		return true;
	}

	/**
	 * Un collage vient de changer au moins un réglage. À redéfinir par un bloc que ses nouveaux réglages feraient partir seul : coller ne
	 * met jamais rien en route.
	 */
	default void settingsPasted() {
	}
}
