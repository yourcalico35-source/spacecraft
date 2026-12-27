package com.spacecraft.content.block.life;

import com.mojang.serialization.MapCodec;
import com.spacecraft.access.AccessRules;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.life.GasGeneratorBlockEntity;
import com.spacecraft.content.item.GasBottleItem;
import com.spacecraft.core.GasFormat;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasPool;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;
import org.jspecify.annotations.Nullable;

/**
 * Générateur O2/H2 (P5_DESIGN §7.4) : électrolyse de la glace, relié aux convoyeurs par toutes ses faces. Clic droit :
 * son menu ; avec une bouteille en main, il la remplit (réseau, tampons du générateur d'abord).
 */
public class GasGeneratorBlock extends SEEntityBlock implements ConveyorConnectable, FacingRollBlock {
	public static final MapCodec<GasGeneratorBlock> CODEC = simpleCodec(GasGeneratorBlock::new);

	public GasGeneratorBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
	}

	@Override
	protected MapCodec<GasGeneratorBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new GasGeneratorBlockEntity(pos, state);
	}

	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		InteractionResult result = useGenerator(context, state, gridPos, player);
		return result != null ? result : super.useInGrid(context, state, gridPos, player, hitResult);
	}

	/**
	 * Clic propre au générateur, à l'une ou l'autre taille ({@code gridPos} porte la block entity) : bouteille en main ; null pour
	 * laisser le clic commun ouvrir le menu.
	 */
	static @Nullable InteractionResult useGenerator(GridContext context, BlockState state, BlockPos gridPos, Player player) {
		if (openConfigOnSneak(context, gridPos, player)) {
			return InteractionResult.SUCCESS;
		}
		// Sous son seuil critique (P4) : ni menu, ni bouteille, ni bascule ; le message dit pourquoi.
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		ItemStack held = player.getMainHandItem();
		if (held.getItem() instanceof GasBottleItem bottle && context.getBlockEntity(gridPos) instanceof GasGeneratorBlockEntity generator) {
			// Remplir une bouteille : propriétaire, équipe, opérateurs (docs/OWNERSHIP.md).
			if (!AccessRules.checkAccess(player, context, gridPos)) {
				return InteractionResult.SUCCESS;
			}
			ConveyorNetwork network = context.grid().conveyorNetwork(gridPos);
			// Au nom du générateur, comme un tirage d'objets : jamais le gaz d'un non-allié relié au même réseau.
			GasPool shared = network != null ? network.gasFor(generator) : GasPool.empty();
			GasBottleItem.fillFrom(held, shared.isEmpty() ? new GasPool(List.of(generator)) : shared, player);
			player.sendOverlayMessage(Component.translatable("message.spacecraft.gas_bottle.filled",
				Component.translatable("gas.spacecraft." + bottle.gas().id()), GasFormat.litresOf(GasBottleItem.litres(held), GasBottleItem.capacity())));
			return InteractionResult.SUCCESS;
		}
		return null;
	}
}
