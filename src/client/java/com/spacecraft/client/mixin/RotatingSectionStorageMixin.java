package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.client.render.SectionColumns;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.core.SectionPos;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * M25 — à-coups tous les 16 blocs (P6C_DESIGN « À-coups tous les 16 blocs (2026-12-25) »). Chaque fois que la caméra change de
 * section, hauteur comprise, {@code RotatingSectionStorage#repositionCenter} relit toutes les sections de la zone affichée pour
 * trouver celles qui changent : 6 000 à 17 000 dans une dimension vanilla, mais <b>180 000</b> à 13 chunks de vue dans l'espace, haut
 * de 248 sections. Et deux fois : une pour le suivi des sections à refaire ({@code SectionUpdateTracker}), une pour les sections de
 * rendu ({@code ViewArea}, vanilla seulement ; Sodium a les siennes).
 *
 * <p>La boucle sur la hauteur est la seule à lire {@code sectionGridSizeY} : elle voit une hauteur nulle pour une colonne restée en
 * place ({@link SectionColumns#inPlace}). Tout le reste est le code vanilla : colonnes qui changent refaites par lui, premier
 * placement et sauts lointains en entier, centre mis à jour et valeur rendue inchangés ({@code ViewArea} s'en sert pour invalider le
 * graphe d'occultation). Un autre mod qui enveloppe la méthode ou y injecte au début ou à la fin n'est donc jamais contourné.
 *
 * <p>{@code require = 0} et priorité au-dessus de celle par défaut : un mod d'optimisation qui réécrit la méthode garde la main.
 * Mesures avant/après : {@code -Dspacecraft.vanillaSectionReposition=true} rend le chemin vanilla.
 */
@Mixin(value = RotatingSectionStorage.class, priority = 1500)
abstract class RotatingSectionStorageMixin {
	@Shadow
	@Final
	private int radius;
	/** Encore l'ancien centre pendant la boucle : vanilla ne l'écrit qu'à la fin. */
	@Shadow
	private SectionPos centerSectionPos;

	@ModifyExpressionValue(method = "repositionCenter", at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
		target = "Lnet/minecraft/client/RotatingSectionStorage;sectionGridSizeY:I"), require = 0)
	private int spacecraft$skipColumnsInPlace(int height, @Local(name = "newSectionX") int newSectionX, @Local(name = "newSectionZ") int newSectionZ) {
		return SectionColumns.enabled && SectionColumns.inPlace(centerSectionPos, radius, newSectionX, newSectionZ) ? 0 : height;
	}
}
