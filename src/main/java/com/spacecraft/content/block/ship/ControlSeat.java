package com.spacecraft.content.block.ship;

import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.seat.SeatSight;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.SeatFrame;
import java.util.List;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Poste de commande (COCKPIT_L_DESIGN §4.2) : bloc où l'on s'assoit pour piloter un vaisseau ou commander une grille du monde.
 * Contrat commun au siège de pilotage ({@link ControlSeatBlock} : une case, propriété {@code FACING}, 6 orientations sans roulis) et
 * au poste de pilotage ({@link CockpitBlock} : bloc à empreinte de 6 cases, 24 orientations). Le siège passager
 * ({@link PassengerSeatBlock}) partage cette géométrie et ses sorties, sans rien commander ({@link #commands} faux).
 *
 * <p>Le repère du poste ({@link #seatOrientation}) est l'une des 24 orientations : rotation du modèle (avant = nord, haut = +y)
 * vers la grille. {@link SeatFrame} en tire la rotation du siège, l'œil de l'occupant et ses commandes.
 *
 * <p>Toutes les positions sont dans le repère de la grille : locales à bord d'un vaisseau, du monde sur une grille statique. La
 * position du poste est toujours celle de sa case principale : c'est elle que tiennent {@code ShipSeats}, {@code SeatSession} et
 * {@code WorldSeatEntity}.
 */
public interface ControlSeat {
	/** Repère du poste : rotation du modèle (avant = nord, haut = +y) vers la grille. */
	ShapeOrientation seatOrientation(BlockState state);

	/**
	 * Hauteur de l'œil de l'occupant au-dessus du centre de la case du poste, repère du poste (blocs). Lue par {@link SeatFrame} :
	 * la vue à la première personne, la place du corps et les pièces pressurisées en dépendent.
	 */
	double eyeUp();

	/** Recul de l'œil de l'occupant derrière le centre de la case du poste, repère du poste (blocs). */
	double eyeBack();

	/** Clé du message « poste occupé ». */
	String occupiedMessage();

	/**
	 * Ce siège donne-t-il les commandes ? Vrai par défaut : poste et siège de pilotage, réservés à l'équipage ({@code SeatRights}).
	 * Faux pour le siège passager : son occupant ne pilote jamais, n'a ni barre d'outils ni gâchette, et tout joueur peut s'y asseoir.
	 */
	default boolean commands() {
		return true;
	}

	/**
	 * Poste fermé relié aux réseaux du vaisseau : l'occupant respire l'oxygène des réservoirs et recharge sa combinaison (statut
	 * {@code IN_COCKPIT}). Faux par défaut (siège ouvert).
	 */
	default boolean suppliesLifeSupport() {
		return false;
	}

	/**
	 * Faut-il vérifier la place pour la tête avant de s'asseoir ({@link #hasHeadroom}) ? Vrai pour le siège de pilotage, dont l'œil
	 * est dans la case du dessus ; faux pour le poste de pilotage, dont l'œil est toujours dans une de ses propres cases (la verrière),
	 * quelle que soit son orientation.
	 */
	boolean needsHeadroom();

	/**
	 * Cases où chercher la pièce pressurisée de l'occupant, dans l'ordre, après celle de son œil (que l'appelant sonde en
	 * premier : œil du poste à bord, œil du joueur sur une grille du monde). Lues par {@code PressureService}.
	 */
	List<BlockPos> roomProbes(BlockPos seat, BlockState state);

	/**
	 * Places de sortie à bord d'un vaisseau, dans l'ordre : chacune convient si elle et la case au-dessus sont libres dans la
	 * grille et, pour un joueur, si rien du monde ni d'un autre vaisseau ne l'occupe ni ne l'en sépare. Ensuite vient la colonne
	 * qui part de {@link #exitColumn} ({@code ShipEntity#findExitLocal}).
	 */
	List<BlockPos> exitCandidates(BlockPos seat, BlockState state);

	/**
	 * Première case de la colonne de sortie, essayée après {@link #exitCandidates} : la colonne monte dans la grille jusqu'au
	 * dessus du vaisseau, et ses paires de cases libres sont essayées de bas en haut. Par défaut, la case au-dessus du poste.
	 */
	default BlockPos exitColumn(BlockPos seat, BlockState state) {
		return seat.above();
	}

	/**
	 * Places de sortie propres au poste sur une grille du monde, essayées avant la recherche générique autour du siège
	 * ({@code WorldSeats#dismountLocation}). Aucune par défaut : pour un poste d'une case, la recherche générique fait foi.
	 */
	default List<BlockPos> worldExitCandidates(BlockPos seat, BlockState state) {
		return List.of();
	}

	/**
	 * Places « sur le poste » essayées en dernier sur une grille du monde, après la recherche générique autour du siège
	 * ({@code WorldSeats#dismountLocation}) : par défaut, debout sur le siège (la case au-dessus), puis dans sa case même.
	 */
	default List<BlockPos> worldTopExits(BlockPos seat, BlockState state) {
		return List.of(seat.above(), seat);
	}

	/**
	 * Boîte (repère de la grille du monde) du poste et de son occupant, que la caméra orbitale d'un siège de la grille du monde entoure
	 * ({@code OrbitTargets}) : centre de la cible et rayon de l'orbite. Par défaut, la case du siège et celle du dessus (un bloc de large,
	 * deux de haut).
	 */
	default AABB occupantBox(BlockPos seat, BlockState state) {
		return new AABB(seat.getX(), seat.getY(), seat.getZ(), seat.getX() + 1, seat.getY() + 2, seat.getZ() + 1);
	}

	/** Poste de cet état, ou null. */
	static @Nullable ControlSeat of(BlockState state) {
		return state.getBlock() instanceof ControlSeat seat ? seat : null;
	}

	/**
	 * Poste de cet état ; à défaut (l'état n'en est plus un : siège retiré juste avant la sortie de son occupant, table du client
	 * en retard), un siège d'une case tourné vers la face avant de l'état, avec l'œil du poste de pilotage.
	 */
	static ControlSeat orDefault(BlockState state) {
		ControlSeat seat = of(state);
		return seat != null ? seat : DetachedSeat.INSTANCE;
	}

	/** Siège passager : un siège de ce contrat qui ne donne pas les commandes ({@link #commands}). */
	static boolean isPassengerSeat(BlockState state) {
		ControlSeat seat = of(state);
		return seat != null && !seat.commands();
	}

	/**
	 * Poste fonctionnel où l'on peut s'asseoir : un poste, sur sa case principale s'il en a plusieurs, complet ou endommagé sans
	 * composant perdu (P4).
	 */
	static boolean isOperationalSeat(BlockState state) {
		if (!(state.getBlock() instanceof ControlSeat)) {
			return false;
		}
		if (state.getBlock() instanceof FootprintBlock footprint && !footprint.isMain(state)) {
			return false;
		}
		return BuildStage.isOperational(state);
	}

	/**
	 * La tête de l'occupant a-t-elle la place ? La case de son œil (repère de la grille) ne doit pas contenir de bloc à collision
	 * pleine : dans le monde il l'étoufferait, à bord la caméra serait dans le bloc. La case du poste même ne compte pas, ni un
	 * poste qui n'en a pas besoin ({@link #needsHeadroom} : le poste de pilotage, dont l'œil est dans sa verrière).
	 */
	static boolean hasHeadroom(GridContext context, BlockState state, BlockPos gridPos) {
		if (!orDefault(state).needsHeadroom()) {
			return true;
		}
		Vector3d eye = SeatFrame.eyeLocal(gridPos, state, new Vector3d());
		BlockPos cell = BlockPos.containing(eye.x, eye.y, eye.z);
		if (cell.equals(gridPos)) {
			return true;
		}
		BlockState head = context.getBlockState(cell);
		BlockGetter getter = context.isShip() ? EmptyBlockGetter.INSTANCE : context.level();
		return head.isAir() || !Block.isShapeFullBlock(head.getCollisionShape(getter, cell));
	}

	/**
	 * Clic droit sur le poste {@code seatPos} (sa case principale) d'état {@code state} : s'asseoir, à bord ou sur la grille du
	 * monde, si la tête a la place ({@link #hasHeadroom}). Accroupi à main vide, l'écran générique de configuration du bloc (nom,
	 * groupes ; P9, lot S), comme les autres blocs : on ne s'assoit pas accroupi. Le faux joueur d'un bloc automatique ne s'assoit
	 * jamais. Poste réservé à l'équipage et aux opérateurs ({@code SeatRights}, 2026-12-05), siège passager ouvert à tous : vérifié par
	 * {@code ShipEntity#trySeat} et {@link WorldSeats#trySeat}. Le joueur doit voir la case {@code clicked} qu'il a cliquée en {@code hit}
	 * ({@link SeatSight}) : vérifié ici pour un siège du monde, par {@code ShipInteractionService} pour celui d'un vaisseau.
	 */
	static InteractionResult use(GridContext context, BlockState state, BlockPos seatPos, BlockPos clicked, Player player, BlockHitResult hit) {
		if (player instanceof FakePlayer) {
			return InteractionResult.PASS;
		}
		if (player.getMainHandItem().isEmpty() && SEEntityBlock.openConfigOnSneak(context, seatPos, player)) {
			return InteractionResult.SUCCESS;
		}
		if (!BuildStage.isOperational(state)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, seatPos, player);
			return InteractionResult.SUCCESS;
		}
		if (!(player instanceof ServerPlayer serverPlayer)) {
			return InteractionResult.PASS;
		}
		if (!hasHeadroom(context, state, seatPos)) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.seat.no_headroom"));
			return InteractionResult.SUCCESS;
		}
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return ship.trySeat(serverPlayer, seatPos);
		}
		if (!SeatSight.ofWorldSeat(serverPlayer, seatPos, clicked, hit.getLocation())) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.seat.cannot_sit"));
			return InteractionResult.SUCCESS;
		}
		return WorldSeats.trySeat(serverPlayer, context, seatPos);
	}
}
