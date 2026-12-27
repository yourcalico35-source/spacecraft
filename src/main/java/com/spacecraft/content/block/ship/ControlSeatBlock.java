package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.SeatFrame;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Siège d'une case ({@link ControlSeat}) : le siège de pilotage ouvert ({@link PilotSeatBlock}) et le siège passager
 * ({@link PassengerSeatBlock}), qui ne pilote jamais et n'a pas de barre d'outils ({@link #commands} faux). Le poste de pilotage
 * fermé ({@link CockpitBlock}) est, lui, un bloc à empreinte de 6 cases qui implémente {@link ControlSeat} directement (24
 * orientations). {@link #FACING} est la direction du regard de l'occupant ; posé, le siège
 * regarde dans la même direction horizontale que le joueur. Son repère de poste est l'orientation de cette direction
 * ({@link SeatFrame#orientationOf}).
 *
 * <ul>
 *   <li>À bord d'un vaisseau, clic droit : le joueur s'y assoit ({@link ShipEntity#trySeat}) et pilote s'il est le premier
 *       assis, passager sinon ; le vaisseau suit ses sièges fonctionnels ({@link ControlSeat#isOperationalSeat}).</li>
 *   <li>Sur une grille du monde (non assemblée) : le joueur s'y assoit aussi ({@link WorldSeats#trySeat}), sans pilotage ; la
 *       barre d'outils du siège commande les blocs de la grille.</li>
 * </ul>
 * Sans block entity, un siège n'est fonctionnel que complet ou endommagé sans composant perdu (P4) : un siège incomplet refuse
 * qu'on s'y asseye.
 *
 * <p>Block entity d'un siège de commande (P9, lot 2) : {@link CockpitBlockEntity}, barre d'outils du siège ; passive (aucun tick).
 *
 * <p>Une sous-classe précise la place de l'œil de l'occupant ({@link #eyeUp}, {@link #eyeBack}, repère du siège) et si le
 * siège, fermé, fournit l'air et la recharge de la combinaison ({@link #suppliesLifeSupport}).
 *
 * <p>Autour du siège : la pièce de l'occupant se cherche au-dessus du siège puis devant lui ({@link #roomProbes}) ; à bord, il
 * sort devant, deux cases devant, à droite, à gauche, derrière ({@link #exitCandidates}, l'avant étant le nord si le siège
 * regarde vers le haut ou le bas), puis au-dessus.
 */
public abstract class ControlSeatBlock extends SEEntityBlock implements ControlSeat {
	protected ControlSeatBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
	}

	@Override
	protected abstract MapCodec<? extends ControlSeatBlock> codec();

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return defaultBlockState().setValue(FACING, context.getHorizontalDirection());
	}

	@Override
	public boolean isInteractive(BlockState state) {
		return true;
	}

	/** Passive : la barre d'outils n'a rien à faire à chaque tick. */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new CockpitBlockEntity(pos, state);
	}

	/** Orientation de {@link #FACING} ({@link SeatFrame#orientationOf}) : pas de roulis. */
	@Override
	public ShapeOrientation seatOrientation(BlockState state) {
		return SeatFrame.orientationOf(facing(state));
	}

	/** Vrai : l'œil du siège ouvert est dans la case du dessus, qui doit laisser la place à la tête. */
	@Override
	public boolean needsHeadroom() {
		return true;
	}

	/** Au-dessus du siège, puis devant lui ({@link #FACING}). */
	@Override
	public List<BlockPos> roomProbes(BlockPos seat, BlockState state) {
		return DetachedSeat.probesAround(seat, facing(state));
	}

	/** Devant, deux cases devant, à droite, à gauche, derrière ; l'avant est le nord si le siège regarde vers le haut ou le bas. */
	@Override
	public List<BlockPos> exitCandidates(BlockPos seat, BlockState state) {
		return DetachedSeat.exitsAround(seat, facing(state));
	}

	/** Clic droit : s'asseoir ({@link ControlSeat#use}). */
	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		return ControlSeat.use(context, state, gridPos, gridPos, player, hitResult);
	}
}
