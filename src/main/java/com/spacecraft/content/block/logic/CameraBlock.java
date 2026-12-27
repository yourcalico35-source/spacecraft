package com.spacecraft.content.block.logic;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.ship.control.SeatFrame;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Caméra (REMOTE_CONTROL_DESIGN, D9 ; fiche 12) : bloc à empreinte d'une case en relief ({@link MultiCellSpecs#CAMERA}), 24
 * orientations, pose {@code FACE_OUT} : la platine s'appuie contre la face cliquée, la lentille (nord du modèle) en sort. Collision
 * réduite à l'enveloppe du modèle : la caméra ne remplit pas le cube.
 *
 * <p>Aucun témoin dans l'état de bloc : le modèle validé peint le voyant allumé (fiche 12 §5), et la vue ouverte se lit dans les
 * vues du serveur ({@code CameraViews}, lot 6), jamais dans l'état (rien ne le resynchroniserait au chargement, et un plan le
 * figerait).
 *
 * <p>Repère (lot 6) : l'avant est le nord de l'orientation d'empreinte ({@link #frame}), là où sort la lentille ; l'œil de la vue et
 * l'origine du balayage sont sur l'axe, {@value #EYE_FORWARD} devant le centre de la case ({@link #eyeLocal}), juste devant la
 * lentille (sa visière s'arrête à 0,5 px de la face avant).
 *
 * <p>Clic à main vide : son écran (charge et dernier balayage), réservé à qui peut configurer le bloc
 * ({@link LogicPermissions#checkConfigure}) ; accroupi : écran générique.
 */
public class CameraBlock extends FootprintEntityBlock {
	public static final MapCodec<CameraBlock> CODEC = simpleCodec(CameraBlock::new);

	/** Œil (et origine du balayage) devant le centre de la case, sur l'axe de la lentille (blocs). */
	public static final double EYE_FORWARD = 0.55;

	public CameraBlock(Properties properties) {
		super(properties, MultiCellSpecs.CAMERA);
	}

	/**
	 * Repère de la caméra dans celui de sa grille : son orientation d'empreinte entière, lue directement ({@code north()} : l'avant,
	 * celui de la lentille ; {@code up()} : le haut de l'image). Jamais par {@code SeatFrame#orientation}, {@code ControlSeat#orDefault}
	 * ou {@code SEBlock#facing} : ils passent par le siège détaché, qui perd le roulis. Un état d'un autre bloc (caméra retirée dans le
	 * tick) donne {@link ShapeOrientation#NORTH_UP}. Même aide que {@code RemoteControlBlock#frame}.
	 */
	public static ShapeOrientation frame(BlockState state) {
		return state.hasProperty(FootprintBlock.ORIENTATION) ? FootprintBlock.orientation(state) : ShapeOrientation.NORTH_UP;
	}

	/** La caméra sert-elle (complète ou endommagée, {@link BuildStage#isOperational}) ? Unité critique en dernier : « fonctionnelle ». */
	public static boolean isOperational(BlockState state) {
		return state.getBlock() instanceof CameraBlock && BuildStage.isOperational(state);
	}

	/** Œil de la caméra en {@code pos} d'orientation {@code orientation}, dans le repère de sa grille : {@value #EYE_FORWARD} devant le centre. */
	public static Vector3d eyeLocal(BlockPos pos, ShapeOrientation orientation, Vector3d dest) {
		// Repère du poste : avant −Z ; « en arrière » négatif = en avant.
		return SeatFrame.eyeLocal(pos, orientation, 0.0, -EYE_FORWARD, dest);
	}

	/** Avant de la caméra d'orientation {@code orientation} (vecteur unité, repère de sa grille). */
	public static Vec3 forwardLocal(ShapeOrientation orientation) {
		return orientation.north().getUnitVec3();
	}

	/** Passive : la charge de balayage avance à la résolution du réseau électrique de sa grille (une fois par tick). */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	protected MapCodec<CameraBlock> codec() {
		return CODEC;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new CameraBlockEntity(pos, state);
	}

	@Override
	protected InteractionResult useMain(GridContext context, BlockState mainState, BlockPos mainPos, BlockPos clickedPos, Player player,
		BlockHitResult hitResult) {
		if (!player.isSecondaryUseActive() && player instanceof ServerPlayer serverPlayer && context.isFunctional(mainPos)
			&& !LogicPermissions.checkConfigure(serverPlayer, context, mainPos)) {
			return InteractionResult.SUCCESS;
		}
		return super.useMain(context, mainState, mainPos, clickedPos, player, hitResult);
	}
}
