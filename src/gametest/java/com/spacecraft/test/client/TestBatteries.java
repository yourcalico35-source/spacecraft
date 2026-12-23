package com.spacecraft.test.client;

import com.spacecraft.content.blockentity.BatteryBlockEntity;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;

/**
 * Batteries posées par les tests client : la block entity est exigée (une pose ratée échoue au lieu d'être ignorée en silence) ;
 * {@link #charged} fixe l'énergie au niveau voulu de la jauge et coupe la batterie, pour que l'état visible {@code charge} montré
 * par la capture soit bien ce niveau (sinon la block entity y recopie le niveau réel, 0 pour une batterie posée par
 * {@code /setblock}).
 */
final class TestBatteries {
	/** Part de la capacité qui donne chaque niveau de la jauge (0 à 3). */
	static final double[] LEVEL_RATIO = {0.0, 0.2, 0.5, 1.0};

	private TestBatteries() {
	}

	/** Block entity de la batterie en {@code pos} ; échec si la case n'en porte pas. */
	static BatteryBlockEntity at(BlockGetter level, BlockPos pos) {
		if (!(level.getBlockEntity(pos) instanceof BatteryBlockEntity battery)) {
			throw new AssertionError("pas de batterie en " + pos.toShortString() + " : " + level.getBlockState(pos));
		}
		return battery;
	}

	/** Énergie fixée au niveau {@code chargeLevel} de la jauge, batterie coupée : rien ne la fait plus varier. */
	static BatteryBlockEntity charged(BlockGetter level, BlockPos pos, int chargeLevel) {
		BatteryBlockEntity battery = at(level, pos);
		battery.setEnabled(false);
		battery.setStored(LEVEL_RATIO[chargeLevel] * battery.capacity());
		return battery;
	}

	/** {@link #charged} sur le serveur, dans le monde principal. */
	static void charge(TestServerContext server, BlockPos pos, int chargeLevel) {
		server.runOnServer(s -> charged(s.overworld(), pos, chargeLevel));
	}
}
