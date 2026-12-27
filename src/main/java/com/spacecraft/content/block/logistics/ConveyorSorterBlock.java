package com.spacecraft.content.block.logistics;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.logic.LogicPermissions;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Trieur de convoyeurs (fiche 10), bloc à empreinte d'une case, 24 orientations : fait passer de son arrière (sud du modèle) vers son
 * avant (nord du modèle, {@link #front}) les objets que permet son filtre ({@link ConveyorSorterBlockEntity}). C'est une
 * <b>frontière</b> de réseau ({@link #isConveyorBoundary}) : relié à ses deux voisins (les tubes y prennent un bras), il n'appartient
 * à aucun réseau, si bien que ses deux côtés sont deux réseaux distincts (ni objet hors filtre, ni gaz, ni tirage d'une machine ne
 * traversent, sauf la demande d'une file de fabrication, {@link com.spacecraft.grid.conveyor.ConveyorGate} ; l'énergie, par grille,
 * passe). Pose {@code FACE_OUT} : l'avant sort de la face cliquée.
 *
 * <p>Seul l'équipage règle le filtre : clic à main vide (hors accroupi) soumis au droit de configurer ({@link
 * LogicPermissions#checkConfigure}), revérifié à chaque modification par le menu. Accroupi : écran générique (nom, marche/arrêt).
 */
public class ConveyorSorterBlock extends FootprintEntityBlock implements ConveyorConnectable {
	public static final MapCodec<ConveyorSorterBlock> CODEC = simpleCodec(ConveyorSorterBlock::new);

	public ConveyorSorterBlock(Properties properties) {
		super(properties, MultiCellSpecs.CONVEYOR_SORTER);
	}

	/** Face de sortie (avant) : image du nord du modèle. */
	public static Direction front(BlockState state) {
		return FootprintBlock.orientation(state).north();
	}

	/** Face d'entrée (arrière) : opposée à l'avant. */
	public static Direction back(BlockState state) {
		return front(state).getOpposite();
	}

	@Override
	public boolean isConveyorBoundary(BlockState state) {
		return true;
	}

	@Override
	protected MapCodec<ConveyorSorterBlock> codec() {
		return CODEC;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new ConveyorSorterBlockEntity(pos, state);
	}

	@Override
	protected InteractionResult useMain(GridContext context, BlockState mainState, BlockPos mainPos, BlockPos clickedPos, Player player,
		BlockHitResult hitResult) {
		// Accroupi : écran générique, contrôlé par le service de configuration. Hors accroupi : le filtre, réservé à l'équipage.
		if (!player.isSecondaryUseActive() && player instanceof ServerPlayer serverPlayer && context.isFunctional(mainPos)
			&& !LogicPermissions.checkConfigure(serverPlayer, context, mainPos)) {
			return InteractionResult.SUCCESS;
		}
		return super.useMain(context, mainState, mainPos, clickedPos, player, hitResult);
	}
}
