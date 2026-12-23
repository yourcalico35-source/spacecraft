package com.spacecraft.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.space.ChunkPacking;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.Strategy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * M15 — sauvegarde des sections à valeur unique (micro-saccades, P6C_DESIGN « Micro-saccades (2026-10-17) »). Pour écrire un
 * chunk sur le disque, {@code PalettedContainer#pack} réencode le contenu dans un tableau de {@code int} de la taille du
 * conteneur (4 096 entrées, 16 Ko pour les blocs d'une section) et une palette neuve, <b>même quand le conteneur n'a qu'une
 * seule valeur</b> (stockage de 0 bit : section vide). Les tranches de l'espace font 248 sections de haut, presque toutes
 * vides : chaque sauvegarde d'une colonne jetait ≈ 4 Mo, et en vol à 100 m/s, plus de la moitié de toutes les allocations du jeu
 * (JFR), d'où des collectes jeunes de G1 toutes les secondes et demie, de 40 à 230 ms (passages de tranche).
 *
 * <p>Raccourci, après le chargement du stockage et de la palette dans la méthode (avant la palette neuve) : stockage de 0 bit →
 * mêmes données emballées que vanilla ({@link ChunkPacking#singleValue} : la valeur seule, pas de tableau de données, 0 bit),
 * sans tableau ni palette. Le verrou de détection d'accès concurrent pris par la méthode est rendu avant le retour (le bloc
 * {@code finally} vanilla n'est pas exécuté par un retour injecté). Tout autre conteneur suit le chemin vanilla.
 * {@code require = 0} : un mod d'optimisation qui réécrit {@code pack} (Lithium) garde la main. Mesures avant/après :
 * {@code -Dspacecraft.vanillaChunkPacking=true} rend le chemin vanilla ({@link ChunkPacking#ENABLED}).
 */
@Mixin(PalettedContainer.class)
abstract class PalettedContainerMixin<T> {
	@Shadow
	public abstract void release();

	@Inject(method = "pack", at = @At(value = "NEW", target = "net/minecraft/world/level/chunk/HashMapPalette"), cancellable = true, require = 0)
	private void spacecraft$packSingleValue(Strategy<T> strategy, CallbackInfoReturnable<PalettedContainerRO.PackedData<T>> cir,
		@Local BitStorage currentStorage, @Local Palette<T> currentPalette) {
		if (ChunkPacking.ENABLED && currentStorage.getBits() == 0) {
			PalettedContainerRO.PackedData<T> packed = ChunkPacking.singleValue(currentPalette);
			release();
			cir.setReturnValue(packed);
		}
	}
}
