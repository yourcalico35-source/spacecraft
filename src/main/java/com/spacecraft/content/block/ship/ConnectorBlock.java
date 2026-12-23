package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.ship.dock.DockingService;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Connecteur (P8_DESIGN §5.5, §12) : verrouille deux grilles face à face (vaisseau↔vaisseau ou vaisseau↔station du
 * monde). Deux grilles verrouillées forment un groupe rigide et partagent énergie, convoyeurs et gaz. La face avant
 * ({@link #FACING}) est le port ; les autres faces sont des points d'accès de convoyeur : le connecteur est un nœud du
 * réseau de convoyeurs de sa grille.
 *
 * <p>{@link #LINK} : {@code unlinked} (rien en face), {@code ready} (un connecteur d'une autre grille est en face, aligné
 * et quasi immobile : texture ambre), {@code locked} (verrouillé : texture verte). L'état est recalculé par
 * {@link DockingService} en fin de tick et écrit seulement s'il change (même bloc, même forme : un vaisseau n'est ni
 * réveillé ni rééchantillonné).
 *
 * <p>Clic droit : verrouiller ce qui est prêt, ou déverrouiller ; accroupi : écran générique de configuration (verrouillage
 * automatique, mode de transfert Vider/Recevoir, {@link ConnectorBlockEntity}). Posé, le port regarde à l'opposé de la face
 * sur laquelle on le colle (comme le train d'atterrissage).
 */
public class ConnectorBlock extends SEEntityBlock implements ConveyorConnectable, FacingRollBlock {
	public static final MapCodec<ConnectorBlock> CODEC = simpleCodec(ConnectorBlock::new);
	public static final EnumProperty<LinkState> LINK = EnumProperty.create("link", LinkState.class);

	/** État du port, visible sur la face avant. */
	public enum LinkState implements StringRepresentable {
		UNLINKED, READY, LOCKED;

		@Override
		public String getSerializedName() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	public ConnectorBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH).setValue(LINK, LinkState.UNLINKED));
	}

	@Override
	protected MapCodec<? extends ConnectorBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL, LINK);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return FacingRollBlock.placed(defaultBlockState(), context.getClickedFace(), context);
	}

	/** Le port (face avant) n'est pas un accès de convoyeur : il ne relie que par verrouillage. */
	@Override
	public boolean connectsConveyor(BlockState state, Direction side) {
		return side != facing(state);
	}

	/** Bloc passif : la logique d'amarrage est menée par {@link DockingService} en fin de tick du niveau. */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new ConnectorBlockEntity(pos, state);
	}

	/**
	 * Clic droit (monde ou bord) : accroupi, écran générique de configuration (droit de configurer vérifié par
	 * {@code BlockConfigService}) ; sous le seuil critique, rien (message P4) ; sinon demande de verrouillage ou de
	 * déverrouillage, traitée en fin de tick (droits du joueur sur les deux grilles vérifiés à ce moment).
	 */
	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		if (openConfigOnSneak(context, gridPos, player)) {
			return InteractionResult.SUCCESS;
		}
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		if (context.level() instanceof ServerLevel level) {
			DockingService.get(level).requestToggle(context, gridPos, player);
		}
		return InteractionResult.SUCCESS;
	}
}
