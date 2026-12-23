package com.spacecraft.ship.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.ship.ThrusterType;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.Random;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

/**
 * Poussée quantifiée d'un vaisseau (THRUSTER_EFFECTS_DESIGN §3.1, étape 2) : quantification des commandes (au moins 1 au-dessus du
 * seuil, rien en dessous) et des facteurs, facteurs électriques selon l'air et l'énergie (vide, niveau de la mer, batterie vide),
 * aller-retour exact sur le fil et taille de 4 à 10 octets.
 */
class ShipThrustTest {
	@Test
	void throttlesAreQuantizedOnEightBits() {
		assertEquals(0, ShipThrust.quantizeThrottle(0.0));
		assertEquals(0, ShipThrust.quantizeThrottle(0.5e-3), "sous le seuil : nulle");
		assertEquals(1, ShipThrust.quantizeThrottle(1.5e-3), "au-dessus du seuil : au moins 1");
		assertEquals(128, ShipThrust.quantizeThrottle(0.5));
		assertEquals(255, ShipThrust.quantizeThrottle(1.0));
		assertEquals(255, ShipThrust.quantizeThrottle(3.0), "bornée");
		assertEquals(0, ShipThrust.quantizeThrottle(-0.4));
		assertEquals(0, ShipThrust.quantizeThrottle(Double.NaN));
		assertEquals(0, ShipThrust.quantizeFactor(Double.NaN));
		assertEquals(0, ShipThrust.quantizeFactor(1.0e-4), "un facteur n'a pas de minimum");
	}

	@Test
	void electricFactorsFollowAirAndPower() {
		double[] space = ShipThrust.electricFactors(0.0, 1.0);
		ShipThrust vacuum = ShipThrust.of(new double[6], space[0], space[1], 1.0);
		assertEquals(0, vacuum.factor(ThrusterType.ATMOSPHERIC), "espace : atmosphérique nul");
		assertEquals(255, vacuum.factor(ThrusterType.ION), "espace : ionique plein");
		assertEquals(255, vacuum.factor(ThrusterType.HYDROGEN));
		double[] sea = ShipThrust.electricFactors(1.0, 1.0);
		ShipThrust ground = ShipThrust.of(new double[6], sea[0], sea[1], 0.0);
		assertEquals(255, ground.factor(ThrusterType.ATMOSPHERIC), "niveau de la mer : atmosphérique plein");
		assertTrue(Math.abs(ground.factor(ThrusterType.ION) - 0.3 * 255) <= 1.0, "niveau de la mer : ionique à 30 % : " + ground.factor(ThrusterType.ION));
		double[] flat = ShipThrust.electricFactors(1.0, 0.0);
		ShipThrust drained = ShipThrust.of(new double[6], flat[0], flat[1], 1.0);
		assertEquals(0, drained.factor(ThrusterType.ATMOSPHERIC), "batterie vide");
		assertEquals(0, drained.factor(ThrusterType.ION), "batterie vide");
		assertEquals(255, drained.factor(ThrusterType.HYDROGEN), "l'hydrogène ne dépend pas de l'énergie");
	}

	@Test
	void wireRoundTripIsExactAndCompact() {
		Random random = new Random(7L);
		for (int i = 0; i < 500; i++) {
			double[] throttle = new double[6];
			for (int d = 0; d < 6; d++) {
				throttle[d] = random.nextInt(3) == 0 ? 0.0 : random.nextDouble();
			}
			ShipThrust sent = ShipThrust.of(throttle, random.nextDouble(), random.nextDouble(), random.nextDouble());
			ByteBuf buf = Unpooled.buffer();
			try {
				sent.write(buf);
				int size = buf.readableBytes();
				assertEquals(sent.wireSize(), size, "taille annoncée");
				assertTrue(size >= 4 && size <= 10, "4 à 10 octets : " + size);
				ShipThrust read = ShipThrust.read(buf);
				assertEquals(0, buf.readableBytes());
				assertEquals(sent, read, "aller-retour exact");
				for (int d = 0; d < 6; d++) {
					assertEquals(ShipThrust.quantizeThrottle(throttle[d]), read.throttle(d), "direction " + d);
				}
			} finally {
				buf.release();
			}
		}
		ShipThrust idle = ShipThrust.of(new double[6], 1.0, 1.0, 1.0);
		assertTrue(idle.idle());
		assertEquals(4, idle.wireSize(), "au repos : masque et facteurs");
		double[] up = new double[6];
		up[Direction.UP.ordinal()] = 0.25;
		ShipThrust hover = ShipThrust.of(up, 1.0, 0.3, 0.0);
		assertFalse(hover.idle());
		assertEquals(1 << Direction.UP.ordinal(), hover.directionMask());
		assertEquals(64, hover.throttle(Direction.UP.ordinal()));
		assertEquals(hover.withoutCommands(), ShipThrust.of(new double[6], 1.0, 0.3, 0.0), "mêmes facteurs, commandes nulles");
	}
}
