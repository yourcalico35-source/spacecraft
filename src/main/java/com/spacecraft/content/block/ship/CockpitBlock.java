package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.ship.control.SeatFrame;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Poste de pilotage (COCKPIT_L_DESIGN, lot 3) : siège de commande fermé, bloc à empreinte de 1 de large × 2 de haut × 3 de long
 * ({@link MultiCellSpecs#COCKPIT}, 6 cases), 24 orientations. Repère du modèle : avant au nord (z = 0), haut = +y, droite = +x.
 * <ul>
 *   <li>(0,0,1) le siège, case principale : block entity {@link CockpitBlockEntity} (barre d'outils du poste), position du poste
 *       pour {@code ShipSeats}, {@code SeatSession} et {@code WorldSeatEntity} ;</li>
 *   <li>(0,1,1) la verrière, où est la tête du pilote ({@link SeatFrame#COCKPIT_EYE_UP}, {@link SeatFrame#COCKPIT_EYE_BACK}) ;</li>
 *   <li>(0,0,0) le nez, où vont les jambes, et le pédalier ;</li>
 *   <li>(0,1,0) le pare-brise à 45° au-dessus du nez ;</li>
 *   <li>(0,0,2) et (0,1,2) la masse opaque arrière, sur toute la hauteur.</li>
 * </ul>
 * Le pilote assis tient tout entier dans le bloc : ses pieds ne dépassent plus devant.
 *
 * <p>À bord d'un vaisseau, le joueur s'y assoit et pilote ; sur une grille du monde, il s'y assoit sans piloter et se sert de la
 * barre d'outils. Un clic sur n'importe quelle case vaut un clic sur le siège ({@link #useMain}, puis {@link ControlSeat#use}).
 *
 * <p>Relié aux convoyeurs par deux ports (décision D2) : sous le siège et au dos de la case arrière du bas. À bord, le pilote assis respire
 * l'oxygène et recharge sa combinaison depuis les réservoirs du vaisseau ({@link #suppliesLifeSupport}).
 *
 * <p>Le bloc n'occulte pas ses voisins et n'étouffe pas : depuis la place du pilote, on voit les parois qui l'entourent, et la tête
 * du pilote est dans le bloc ({@link #needsHeadroom} faux). Les caméras le traversent : à bord par {@code CameraOccluders}, sur une
 * grille du monde par sa forme visuelle vide ({@link #getVisualShape}).
 *
 * <p>La cabine passager ({@link PassengerCabinBlock}) est la même cabine sans les commandes.
 */
public class CockpitBlock extends FootprintEntityBlock implements ControlSeat, ConveyorConnectable {
	public static final MapCodec<CockpitBlock> CODEC = simpleCodec(CockpitBlock::new);

	public CockpitBlock(Properties properties) {
		super(properties, MultiCellSpecs.COCKPIT);
	}

	@Override
	protected MapCodec<? extends CockpitBlock> codec() {
		return CODEC;
	}

	/**
	 * Forme visuelle vide (COCKPIT_L_DESIGN §4.5), comme le verre : les rayons {@code ClipContext.Block.VISUAL} le traversent. La
	 * caméra orbitale d'un poste de la grille du monde part du centre de ses 6 cases, la caméra vanilla de l'œil du pilote dans la
	 * verrière, le halo vise le pilote assis dedans : avec la forme pleine de collision (défaut vanilla), tous butaient sur le poste
	 * lui-même. Même règle qu'à bord ({@code CameraOccluders}). Le rendu, l'occlusion ambiante (forme de collision) et la lumière
	 * ({@link #getLightDampening}) n'en dépendent pas.
	 */
	@Override
	protected VoxelShape getVisualShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return Shapes.empty();
	}

	/** Passive : la barre d'outils n'a rien à faire à chaque tick. */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new CockpitBlockEntity(pos, state);
	}

	/** Clic droit sur n'importe quelle case : s'asseoir au siège, la case principale ({@link ControlSeat#use}). */
	@Override
	protected InteractionResult useMain(GridContext context, BlockState mainState, BlockPos mainPos, BlockPos clickedPos, Player player,
		BlockHitResult hitResult) {
		return ControlSeat.use(context, mainState, mainPos, clickedPos, player, hitResult);
	}

	/** Repère du poste = orientation du bloc ({@link FootprintBlock#orientation}). */
	@Override
	public ShapeOrientation seatOrientation(BlockState state) {
		return FootprintBlock.orientation(state);
	}

	@Override
	public double eyeUp() {
		return SeatFrame.COCKPIT_EYE_UP;
	}

	@Override
	public double eyeBack() {
		return SeatFrame.COCKPIT_EYE_BACK;
	}

	/** Cabine fermée reliée aux réseaux du vaisseau : air et recharge de la combinaison. */
	@Override
	public boolean suppliesLifeSupport() {
		return true;
	}

	@Override
	public String occupiedMessage() {
		return "message.spacecraft.cockpit.occupied";
	}

	/** Faux : l'œil du pilote est dans la verrière, une case du bloc, dans toutes les orientations. */
	@Override
	public boolean needsHeadroom() {
		return false;
	}

	/**
	 * Autour de la tête du pilote (la verrière), hors du bloc (§4.5) : devant le pare-brise S + R(0,1,−2), au-dessus du toit
	 * S + R(0,2,0), à droite et à gauche de la verrière S + R(±1,1,0), derrière la masse arrière S + R(0,1,2). Les deux premières
	 * gardent le sens de l'ancien poste d'une case (la case devant et celle au-dessus de la tête) ; la dernière est la pièce du
	 * vaisseau derrière un poste posé à l'avant de la coque.
	 */
	@Override
	public List<BlockPos> roomProbes(BlockPos seat, BlockState state) {
		return List.of(at(seat, state, 0, 1, -2), at(seat, state, 0, 2, 0), at(seat, state, 1, 1, 0), at(seat, state, -1, 1, 0),
			at(seat, state, 0, 1, 2));
	}

	/**
	 * Sorties à bord (§4.5) : à droite puis à gauche du siège (à côté du pilote, sans traverser le bloc), derrière la masse arrière
	 * S + R(0,0,2) (l'intérieur du vaisseau pour un poste posé à l'avant de la coque), devant le nez S + R(0,0,−2) ; ensuite la
	 * colonne au-dessus du toit de la verrière ({@link #exitColumn}).
	 */
	@Override
	public List<BlockPos> exitCandidates(BlockPos seat, BlockState state) {
		return List.of(at(seat, state, 1, 0, 0), at(seat, state, -1, 0, 0), at(seat, state, 0, 0, 2), at(seat, state, 0, 0, -2));
	}

	/** Au-dessus du toit de la verrière : S + R(0, 2, 0). */
	@Override
	public BlockPos exitColumn(BlockPos seat, BlockState state) {
		return at(seat, state, 0, 2, 0);
	}

	/** Les mêmes places qu'à bord, au sol, avant la recherche générique autour du siège (qui buterait sur le nez et l'arrière). */
	@Override
	public List<BlockPos> worldExitCandidates(BlockPos seat, BlockState state) {
		return exitCandidates(seat, state);
	}

	/**
	 * Sur le toit du poste, à la place de « sur le siège » d'un siège d'une case : au-dessus de la verrière S + R(0,2,0), puis
	 * au-dessus de la masse arrière S + R(0,2,1), puis au-dessus du pare-brise S + R(0,2,−1). Les six cases du poste sont pleines
	 * (collision) : on ne se tient debout dans aucune.
	 */
	@Override
	public List<BlockPos> worldTopExits(BlockPos seat, BlockState state) {
		return List.of(at(seat, state, 0, 2, 0), at(seat, state, 0, 2, 1), at(seat, state, 0, 2, -1));
	}

	/** Boîte des 6 cases du bloc orienté (1 × 2 × 3) : le pilote y est tout entier. */
	@Override
	public AABB occupantBox(BlockPos seat, BlockState state) {
		int[] box = spec().footprint().bounds(FootprintBlock.orientation(state));
		return new AABB(seat.getX() + box[0], seat.getY() + box[1], seat.getZ() + box[2], seat.getX() + box[3] + 1, seat.getY() + box[4] + 1,
			seat.getZ() + box[5] + 1);
	}

	/** Case S + R(x, y, z) : décalage du repère du poste (avant −z, haut +y, droite +x) tourné dans la grille. */
	private static BlockPos at(BlockPos seat, BlockState state, int x, int y, int z) {
		return seat.offset(FootprintBlock.orientation(state).rotation().apply(x, y, z));
	}
}
