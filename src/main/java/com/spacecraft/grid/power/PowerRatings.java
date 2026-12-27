package com.spacecraft.grid.power;

import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.block.power.FuelReactorBlock;
import com.spacecraft.content.block.power.HydrogenEngineBlock;
import com.spacecraft.content.block.power.LargeHydrogenEngineBlock;
import com.spacecraft.content.block.power.SolarPanel;
import com.spacecraft.core.definition.BlockDefinitions;
import net.minecraft.world.level.block.Block;

/**
 * Puissance maximale qu'un bloc peut fournir au réseau, d'après sa définition, pour l'afficher avant de le poser (palette de
 * construction). Tout bloc dont la block entity est un {@link PowerProducer} ou un {@link PowerStorage} y a sa ligne
 * ({@code PowerRatingsGameTests}).
 */
public final class PowerRatings {
	private PowerRatings() {
	}

	/** Puissance maximale fournie (MW) : panneau en plein soleil, réacteur, moteur, batterie qui se décharge ; 0 pour les autres blocs. */
	public static double maxOutputMW(Block block) {
		return switch (block) {
			case SolarPanel panel -> panel.definition().maxOutputMW();
			case FuelReactorBlock reactor -> reactor.definition().maxOutputMW();
			case HydrogenEngineBlock ignored -> BlockDefinitions.HYDROGEN_ENGINE.maxOutputMW();
			case LargeHydrogenEngineBlock ignored -> BlockDefinitions.HYDROGEN_ENGINE.maxOutputMW();
			case BatteryBlock battery -> battery.definition().maxOutputMW();
			default -> 0.0;
		};
	}
}
