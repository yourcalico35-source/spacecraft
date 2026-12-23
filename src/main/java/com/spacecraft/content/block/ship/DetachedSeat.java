package com.spacecraft.content.block.ship;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.control.SeatFrame;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Poste de repli de {@link ControlSeat#orDefault}, pour un état qui n'est plus un poste (siège retiré juste avant la sortie de son
 * occupant, table du client en retard) : siège d'une case tourné vers la face avant de l'état ({@link SEBlock#facing}), œil du poste
 * de pilotage. Il porte aussi les cases autour d'un siège d'une case, communes au siège de pilotage ({@link ControlSeatBlock}) :
 * l'interface {@link ControlSeat} ne dépend ainsi d'aucune de ses implémentations.
 */
final class DetachedSeat implements ControlSeat {
	static final DetachedSeat INSTANCE = new DetachedSeat();

	private DetachedSeat() {
	}

	@Override
	public ShapeOrientation seatOrientation(BlockState state) {
		return SeatFrame.orientationOf(SEBlock.facing(state));
	}

	@Override
	public double eyeUp() {
		return SeatFrame.COCKPIT_EYE_UP;
	}

	@Override
	public double eyeBack() {
		return SeatFrame.COCKPIT_EYE_BACK;
	}

	@Override
	public String occupiedMessage() {
		return "message.spacecraft.cockpit.occupied";
	}

	@Override
	public boolean needsHeadroom() {
		return true;
	}

	@Override
	public List<BlockPos> roomProbes(BlockPos seat, BlockState state) {
		return probesAround(seat, SEBlock.facing(state));
	}

	@Override
	public List<BlockPos> exitCandidates(BlockPos seat, BlockState state) {
		return exitsAround(seat, SEBlock.facing(state));
	}

	/** Sondes de pièce d'un siège d'une case regardant vers {@code facing} : au-dessus du siège, puis devant lui. */
	static List<BlockPos> probesAround(BlockPos seat, Direction facing) {
		return List.of(seat.above(), seat.relative(facing));
	}

	/**
	 * Sorties à bord d'un siège d'une case regardant vers {@code facing} : devant, deux cases devant, à droite, à gauche, derrière ;
	 * l'avant est le nord si le siège regarde vers le haut ou le bas.
	 */
	static List<BlockPos> exitsAround(BlockPos seat, Direction facing) {
		Direction forward = facing.getAxis().isHorizontal() ? facing : Direction.NORTH;
		return List.of(seat.relative(forward), seat.relative(forward, 2), seat.relative(forward.getClockWise()),
			seat.relative(forward.getCounterClockWise()), seat.relative(forward.getOpposite()));
	}
}
