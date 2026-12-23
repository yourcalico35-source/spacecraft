package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.logic.LogicPermissions;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Commande à distance (REMOTE_CONTROL_DESIGN, D3 ; fiche 11) : poste sans siège, bloc à empreinte d'une case en relief
 * ({@link MultiCellSpecs#REMOTE_CONTROL}), 24 orientations, pose « debout, avant selon le regard » comme le poste de pilotage : le
 * haut et l'avant du bloc seront ceux du pilote automatique. On ne s'y assoit pas (le bloc n'est pas un {@link ControlSeat}) : on
 * pilote son vaisseau de loin, à portée d'une antenne de sa construction. Sa block entity ({@link RemoteControlBlockEntity}) est un
 * poste de pilotage : même barre d'outils.
 *
 * <p>Aucun témoin dans l'état de bloc : le modèle validé peint l'écran et le voyant allumés (fiche 11 §5), et « commandée » se lit dans
 * les sessions du serveur ({@code RemoteSessions}), jamais dans l'état (rien ne le resynchroniserait au chargement, et un plan le
 * figerait).
 *
 * <p>Clic à main vide : son écran, réservé à qui peut configurer le bloc ({@link LogicPermissions#checkConfigure}) ; accroupi : écran
 * générique (nom, groupes, marche/arrêt). Lot 1 : le bloc se pose, se soude, se meule, s'oriente, consomme et se nomme ; la prise en
 * main vient au lot 2.
 */
public class RemoteControlBlock extends FootprintEntityBlock {
	public static final MapCodec<RemoteControlBlock> CODEC = simpleCodec(RemoteControlBlock::new);

	public RemoteControlBlock(Properties properties) {
		super(properties, MultiCellSpecs.REMOTE_CONTROL);
	}

	/**
	 * La commande sert-elle (complète ou endommagée, {@link BuildStage#isOperational}) ? Même règle que les sièges
	 * ({@link ControlSeat#isOperationalSeat}) : une commande en chantier ne pilote pas. Son unité critique est la dernière (D6) :
	 * ce palier est exactement « fonctionnelle » ({@code GridContext#isFunctional}), le seul critère lu par le serveur (suivi du drone,
	 * prise en main, sessions).
	 */
	public static boolean isOperational(BlockState state) {
		return state.getBlock() instanceof RemoteControlBlock && BuildStage.isOperational(state);
	}

	/**
	 * Repère de la commande dans celui du vaisseau : son orientation d'empreinte entière, lue directement ({@code north()} : l'avant,
	 * {@code up()} : le haut). Jamais par {@code SeatFrame#orientation}, {@code ControlSeat#orDefault} ou {@code SEBlock#facing} : ils
	 * passent par {@code DetachedSeat}, qui ne garde que l'avant (roulis perdu). C'est le repère des commandes du pilote distant
	 * ({@code ShipController#controlOrientation}) et, au lot 5, celui du pilote automatique. Un état d'un autre bloc (commande
	 * retirée dans le tick) donne {@link ShapeOrientation#NORTH_UP}.
	 */
	public static ShapeOrientation frame(BlockState state) {
		return state.hasProperty(FootprintBlock.ORIENTATION) ? FootprintBlock.orientation(state) : ShapeOrientation.NORTH_UP;
	}

	/** Passive au lot 1, comme le poste de pilotage : rien à faire à chaque tick dans le monde. */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	protected MapCodec<RemoteControlBlock> codec() {
		return CODEC;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new RemoteControlBlockEntity(pos, state);
	}

	@Override
	protected InteractionResult useMain(GridContext context, BlockState mainState, BlockPos mainPos, BlockPos clickedPos, Player player,
		BlockHitResult hitResult) {
		// Accroupi : écran générique, contrôlé par le service de configuration. Hors accroupi : l'écran du bloc, réservé à l'équipage.
		if (!player.isSecondaryUseActive() && player instanceof ServerPlayer serverPlayer && context.isFunctional(mainPos)
			&& !LogicPermissions.checkConfigure(serverPlayer, context, mainPos)) {
			return InteractionResult.SUCCESS;
		}
		return super.useMain(context, mainState, mainPos, clickedPos, player, hitResult);
	}
}
