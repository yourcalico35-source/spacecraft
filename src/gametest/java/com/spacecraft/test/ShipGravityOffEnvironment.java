package com.spacecraft.test;

import com.mojang.serialization.MapCodec;
import com.spacecraft.ship.ShipSettings;
import net.minecraft.gametest.framework.TestEnvironmentDefinition;
import net.minecraft.server.level.ServerLevel;

/**
 * Environnement de GameTest « gravité des vaisseaux coupée » ({@code spacecraft-test:ship_gravity_off}) : les tests d'un
 * même environnement forment un lot exécuté seul, entre la mise en place (gravité coupée) et le démontage (valeur
 * d'origine remise). Un vaisseau y vole en ligne droite à vitesse constante, sans retomber sur la structure.
 */
public record ShipGravityOffEnvironment() implements TestEnvironmentDefinition<Boolean> {
	public static final MapCodec<ShipGravityOffEnvironment> CODEC = MapCodec.unit(new ShipGravityOffEnvironment());

	@Override
	public Boolean setup(ServerLevel level) {
		boolean previous = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		return previous;
	}

	@Override
	public void teardown(ServerLevel level, Boolean previous) {
		ShipSettings.gravityEnabled = previous;
	}

	@Override
	public MapCodec<ShipGravityOffEnvironment> codec() {
		return CODEC;
	}
}
