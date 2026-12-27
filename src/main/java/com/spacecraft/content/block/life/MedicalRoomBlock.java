package com.spacecraft.content.block.life;

import com.mojang.serialization.MapCodec;
import com.spacecraft.access.AccessRules;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.content.item.GasBottleItem;
import com.spacecraft.core.GasFormat;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;
import org.jspecify.annotations.Nullable;

/**
 * Salle médicale (P5_DESIGN §8.1) : soin et recharge de la combinaison tant que son menu est ouvert, point de
 * réapparition (case devant sa face avant). Reliée aux convoyeurs par toutes ses faces (gaz du réseau). Avec une
 * bouteille en main, le clic la remplit depuis le réseau.
 */
public class MedicalRoomBlock extends SEEntityBlock implements ConveyorConnectable, FacingRollBlock {
	public static final MapCodec<MedicalRoomBlock> CODEC = simpleCodec(MedicalRoomBlock::new);

	public MedicalRoomBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
	}

	@Override
	protected MapCodec<MedicalRoomBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL);
	}

	/** Posée face au joueur, horizontalement : on réapparaît devant elle. */
	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new MedicalRoomBlockEntity(pos, state);
	}

	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		InteractionResult result = useStation(context, state, gridPos, player);
		return result != null ? result : super.useInGrid(context, state, gridPos, player, hitResult);
	}

	/**
	 * Clic propre à la salle médicale, à l'une ou l'autre taille ({@code gridPos} porte la block entity) : bouteille en main ; null
	 * pour laisser le clic commun ouvrir le menu.
	 */
	static @Nullable InteractionResult useStation(GridContext context, BlockState state, BlockPos gridPos, Player player) {
		if (openConfigOnSneak(context, gridPos, player)) {
			return InteractionResult.SUCCESS;
		}
		// Sous son seuil critique (P4) : ni menu, ni bouteille, ni bascule ; le message dit pourquoi.
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		ItemStack held = player.getMainHandItem();
		if (held.getItem() instanceof GasBottleItem bottle) {
			// Remplir une bouteille : propriétaire, équipe, opérateurs (docs/OWNERSHIP.md).
			if (!AccessRules.checkAccess(player, context, gridPos)) {
				return InteractionResult.SUCCESS;
			}
			ConveyorNetwork network = context.grid().conveyorNetwork(gridPos);
			if (network != null && context.getBlockEntity(gridPos) instanceof MedicalRoomBlockEntity station) {
				// Au nom de la station, comme un tirage d'objets : jamais le gaz d'un non-allié relié au même réseau.
				GasBottleItem.fillFrom(held, network.gasFor(station), player);
			}
			player.sendOverlayMessage(Component.translatable("message.spacecraft.gas_bottle.filled",
				Component.translatable("gas.spacecraft." + bottle.gas().id()), GasFormat.litresOf(GasBottleItem.litres(held), GasBottleItem.capacity())));
			return InteractionResult.SUCCESS;
		}
		return null;
	}
}
