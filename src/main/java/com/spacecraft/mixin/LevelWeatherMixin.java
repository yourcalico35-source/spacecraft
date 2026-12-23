package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.ship.weather.ShipRainShelter;
import com.spacecraft.space.SpaceRules;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Météo du code commun ({@link Level}).
 *
 * <p>M12 — pas de pluie dans l'espace. Sans lumière du ciel, vanilla refuse déjà la météo à la dimension
 * ({@code canHaveWeather}) : son niveau ne fait pas avancer le cycle et ne reçoit pas les couches d'attributs
 * de pluie. Mais en 26.1 la météo est globale et vanilla diffuse le début et la fin de pluie de l'overworld à
 * <em>tous</em> les joueurs, toutes dimensions confondues : le client applique ce niveau de pluie à la
 * dimension où il se trouve, et le ciel de type overworld atténue alors le soleil (de 20 % environ) jusqu'au
 * prochain changement de dimension. L'orage dérive de la pluie ({@code getThunderLevel} la multiplie).
 * Garde : valeur non nulle, puis la clé de dimension est une tranche de l'espace (toutes les tranches,
 * {@link SpaceRules#isSpaceLike}, une lecture de table par identité de clé).
 *
 * <p>C22 — la pluie et la neige s'arrêtent sous les vaisseaux ({@link ShipRainShelter}). {@code precipitationAt} est le seul
 * passage commun de tous les effets de la pluie sur les entités et les blocs ({@code isRainingAt} : joueur mouillé, feu éteint,
 * trident Impulsion, endermen, chaudron, foudre ; Happy Ghast) : un vaisseau dont une case coupe la verticale du centre de la
 * colonne au-dessus de la position rend {@code NONE}. Gardes, de la moins chère à la plus chère : réponse vanilla autre que
 * {@code NONE} (elle couvre l'espace, l'intérieur et les biomes secs : rien de plus sur le chemin chaud d'{@code Entity#isInRain}),
 * réglage {@code spacecraft.shipWeather}, fil propriétaire du niveau, au moins un vaisseau, index, puis rayon.
 */
@Mixin(Level.class)
abstract class LevelWeatherMixin {
	@ModifyReturnValue(method = "getRainLevel", at = @At("RETURN"))
	private float spacecraft$noRainInSpace(float original) {
		return original != 0.0F && SpaceRules.isSpaceLike((Level) (Object) this) ? 0.0F : original;
	}

	@ModifyReturnValue(method = "precipitationAt", at = @At("RETURN"))
	private Biome.Precipitation spacecraft$shelteredByShips(Biome.Precipitation original, @Local(argsOnly = true) BlockPos pos) {
		return original != Biome.Precipitation.NONE && ShipRainShelter.sheltersPrecipitation((Level) (Object) this, pos)
			? Biome.Precipitation.NONE : original;
	}
}
