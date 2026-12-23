package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.blockentity.ship.PassengerSeatBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Cabine passager : le siège passager fermé. C'est la cabine du poste de pilotage ({@link CockpitBlock} : même empreinte, même
 * modèle, mêmes sorties, même vue, même raccord aux convoyeurs, même recharge de la combinaison), sans aucune commande
 * ({@link #commands} faux). Les règles de son occupant sont celles du siège passager ouvert ({@link PassengerSeatBlock}).
 *
 * <p>Se reconnaît à son capitonnage bleu, à son liseré bleu et à son écran sans instruments.
 */
public class PassengerCabinBlock extends CockpitBlock {
	public static final MapCodec<PassengerCabinBlock> CODEC = simpleCodec(PassengerCabinBlock::new);

	public PassengerCabinBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected MapCodec<PassengerCabinBlock> codec() {
		return CODEC;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new PassengerSeatBlockEntity(pos, state);
	}

	@Override
	public boolean commands() {
		return false;
	}

	@Override
	public String occupiedMessage() {
		return "message.spacecraft.passenger_cabin.occupied";
	}
}
