package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.blockentity.ship.PassengerSeatBlockEntity;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Siège passager : le siège de pilotage ({@link PilotSeatBlock} : une case, même assise, même pose, mêmes sorties, même vue), sans
 * aucune commande ({@link #commands} faux) : ni manches ni consoles sur les accoudoirs. On s'y assoit d'un clic droit et on se lève
 * par Maj, à bord d'un vaisseau comme sur une grille du monde. La version fermée est la cabine passager
 * ({@link PassengerCabinBlock}).
 *
 * <p>Son occupant ne pilote jamais, même assis le premier, et ne sort personne : {@code ShipSeats} tient ces sièges à part des
 * postes. Sa block entity ({@link PassengerSeatBlockEntity}) n'est pas celle d'un poste : ni barre d'outils, ni gâchette, ni menu de
 * construction du poste. Tout joueur peut s'y asseoir ({@code SeatRights}). Comme le siège de pilotage, il ne fournit ni air ni
 * recharge de combinaison.
 *
 * <p>Se reconnaît à son cuir bleu et à ses accoudoirs nus (gabarit {@code template_passenger_seat_000}).
 */
public class PassengerSeatBlock extends PilotSeatBlock {
	public static final MapCodec<PassengerSeatBlock> CODEC = simpleCodec(PassengerSeatBlock::new);
	private static final Map<Direction, VoxelShape> SHAPES = shapes(SEAT_BOXES);

	public PassengerSeatBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected MapCodec<PassengerSeatBlock> codec() {
		return CODEC;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new PassengerSeatBlockEntity(pos, state);
	}

	@Override
	public boolean commands() {
		return false;
	}

	@Override
	public String occupiedMessage() {
		return "message.spacecraft.passenger_seat.occupied";
	}

	@Override
	protected VoxelShape seatShape(BlockState state) {
		return SHAPES.get(facing(state));
	}
}
