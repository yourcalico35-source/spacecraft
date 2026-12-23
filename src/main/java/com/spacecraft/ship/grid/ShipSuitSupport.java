package com.spacecraft.ship.grid;

import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.ship.ShipEntity;
import net.minecraft.core.BlockPos;

/**
 * Recharge des combinaisons aux postes de pilotage d'un vaisseau (P5_DESIGN §8.2) : un nœud du réseau électrique du
 * vaisseau, priorité survie. Le tick de la combinaison ({@code SuitTicker}, fin du tick de niveau) demande la puissance
 * pour chaque joueur assis en cours de recharge ; le réseau la résout au tick suivant, en tête du tick du vaisseau, et la
 * satisfaction reçue règle la recharge suivante (décalage d'un tick, comme les machines).
 */
public final class ShipSuitSupport implements PowerConsumer {
	private final ShipEntity ship;
	private final SuppliedPower supplied = new SuppliedPower();
	private long requestTick = Long.MIN_VALUE;
	private int requests;

	public ShipSuitSupport(ShipEntity ship) {
		this.ship = ship;
	}

	/** Un joueur assis demande une recharge pour le tick suivant. */
	public void request(long gameTime) {
		if (requestTick != gameTime) {
			requestTick = gameTime;
			requests = 0;
		}
		requests++;
	}

	/** Satisfaction de la dernière résolution (0 si rien n'était demandé ou si le réseau ne la résout plus). */
	public double satisfaction() {
		return supplied.get(ship.level().getGameTime());
	}

	@Override
	public PowerPriority priority() {
		return PowerPriority.LIFE_SUPPORT;
	}

	@Override
	public double demand() {
		long now = ship.level().getGameTime();
		return requestTick != Long.MIN_VALUE && now - requestTick <= 1 ? requests * BlockDefinitions.COCKPIT_SUIT_SUPPORT.powerMW() : 0.0;
	}

	/** Un occupant en recharge à chaque poste fermé du vaisseau ({@link ControlSeat#suppliesLifeSupport}), d'après la liste de ses postes. */
	@Override
	public double maxDemand() {
		int closed = 0;
		for (BlockPos seat : ship.seats().cockpitPositions()) {
			if (ControlSeat.of(ship.getBlockState(seat)) instanceof ControlSeat block && block.suppliesLifeSupport()) {
				closed++;
			}
		}
		return closed * BlockDefinitions.COCKPIT_SUIT_SUPPORT.powerMW();
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		supplied.set(demand() > 0.0 ? satisfaction : 0.0, ship.level().getGameTime());
	}
}
