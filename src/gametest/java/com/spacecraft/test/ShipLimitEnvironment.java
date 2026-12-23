package com.spacecraft.test;

import com.mojang.serialization.MapCodec;
import com.spacecraft.api.ShipLimitApi;
import com.spacecraft.core.TestHooks;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.limit.ShipLimitSettings;
import net.minecraft.gametest.framework.TestEnvironmentDefinition;
import net.minecraft.server.level.ServerLevel;

/**
 * Environnement de GameTest de la limite de vaisseaux ({@code spacecraft-test:ship_limits}, lot exécuté seul) : gravité des
 * vaisseaux coupée (les vaisseaux assemblés restent où ils sont), limite par défaut à 0 (pas de limite). Au démontage : réglage
 * remis à son défaut, fournisseur de test retiré, coutures (méta et exemption) vidées, gravité rendue.
 */
public record ShipLimitEnvironment() implements TestEnvironmentDefinition<Boolean> {
	public static final MapCodec<ShipLimitEnvironment> CODEC = MapCodec.unit(new ShipLimitEnvironment());
	/** Mod sous lequel les tests déclarent leurs vaisseaux « rangés ». */
	static final String TEST_PROVIDER = "spacecraft-test";

	@Override
	public Boolean setup(ServerLevel level) {
		boolean previous = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		ShipLimitSettings.DEFAULT_LIMIT.set(0);
		return previous;
	}

	@Override
	public void teardown(ServerLevel level, Boolean previous) {
		ShipLimitSettings.DEFAULT_LIMIT.reset();
		ShipLimitApi.setExternalShips(TEST_PROVIDER, null, null);
		TestHooks.reset();
		ShipSettings.gravityEnabled = previous;
	}

	@Override
	public MapCodec<ShipLimitEnvironment> codec() {
		return CODEC;
	}
}
