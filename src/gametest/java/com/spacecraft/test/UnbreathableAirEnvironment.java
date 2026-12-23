package com.spacecraft.test;

import com.mojang.serialization.MapCodec;
import com.spacecraft.survival.SuitSettings;
import net.minecraft.gametest.framework.TestEnvironmentDefinition;
import net.minecraft.server.level.ServerLevel;

/**
 * Environnement de GameTest « air irrespirable » ({@code spacecraft-test:unbreathable_air}) : le temps du lot, l'atmosphère
 * de l'overworld ne se respire plus à aucune altitude (seuil de densité infini), comme dans l'espace. Les pièces
 * pressurisées de la structure de test, elles, restent respirables : c'est ce qu'il faut pour tester la respiration
 * grâce à une pièce (P5 et P7) sans quitter le niveau de test. Valeur d'origine remise au démontage.
 */
public record UnbreathableAirEnvironment() implements TestEnvironmentDefinition<Double> {
	public static final MapCodec<UnbreathableAirEnvironment> CODEC = MapCodec.unit(new UnbreathableAirEnvironment());

	@Override
	public Double setup(ServerLevel level) {
		double previous = SuitSettings.breathableMinDensity;
		SuitSettings.breathableMinDensity = Double.POSITIVE_INFINITY;
		return previous;
	}

	@Override
	public void teardown(ServerLevel level, Double previous) {
		SuitSettings.breathableMinDensity = previous;
	}

	@Override
	public MapCodec<UnbreathableAirEnvironment> codec() {
		return CODEC;
	}
}
