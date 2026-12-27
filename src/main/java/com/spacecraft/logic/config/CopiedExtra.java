package com.spacecraft.logic.config;

import com.spacecraft.content.blockentity.SEBlockEntity;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Réglages d'un bloc qui ne sont pas des champs de son schéma (listes d'actions, cibles, filtre d'un trieur, texte d'un programme),
 * copiés avec eux ({@link Configurable#copyExtra}) et gardés par le presse-papiers du serveur ({@link SettingsCopyService}). Un
 * instantané : il ne retient pas le bloc copié, seulement ses valeurs, toutes bornées par leur type.
 *
 * <p>Le service a déjà vérifié le menu, le débit, le droit de configurer le bloc visé et que les deux blocs sont du même type (même
 * block entity). Ce que l'écran du bloc refuserait à la main est refusé ici aussi.
 */
@FunctionalInterface
public interface CopiedExtra {
	/** Effet d'un collage : au moins un réglage modifié, au moins un réglage que le bloc visé n'a pas pu prendre. */
	record Effect(boolean changed, boolean refused) {
		public Effect and(Effect other) {
			return new Effect(changed || other.changed, refused || other.refused);
		}
	}

	/** Raison de ne rien coller du tout sur {@code target}, champs compris, ou null. */
	default SettingsCopyService.@Nullable Outcome refusal(SEBlockEntity target) {
		return null;
	}

	/** Colle ces réglages sur {@code target}, au nom de {@code player}. */
	Effect pasteOn(ServerPlayer player, SEBlockEntity target);
}
