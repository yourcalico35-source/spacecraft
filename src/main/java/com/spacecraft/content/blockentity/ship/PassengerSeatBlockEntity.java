package com.spacecraft.content.blockentity.ship;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Block entity du siège passager, ouvert ou fermé (cabine passager) : nom, groupes et propriétaire, comme tout bloc fonctionnel. Volontairement pas une
 * {@link CockpitBlockEntity} : sans elle, {@code SeatSession} ne voit aucun poste, donc ni barre d'outils, ni équipement, ni gâchette
 * pour son occupant.
 */
public class PassengerSeatBlockEntity extends SEBlockEntity {
	public PassengerSeatBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.PASSENGER_SEAT, pos, state);
	}
}
