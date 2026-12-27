package com.spacecraft.content.block.life;

import com.mojang.serialization.MapCodec;
import com.spacecraft.access.AccessRules;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.item.GasBottleItem;
import com.spacecraft.core.GasFormat;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasPool;
import com.spacecraft.grid.gas.GasType;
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

/**
 * Réservoir d'oxygène ou d'hydrogène (P5_DESIGN §7.4), orientable, relié aux convoyeurs par toutes ses faces. Clic
 * droit : contenu du réservoir en barre d'action ; avec une bouteille du même gaz en main, il la remplit depuis le
 * réseau de convoyeurs (ou depuis le réservoir seul s'il n'est relié à rien). Cassé, il perd son contenu.
 */
public class GasTankBlock extends SEEntityBlock implements ConveyorConnectable, FacingRollBlock, GasTank {
	private final GasType gas;
	private final BlockDefinitions.GasTankDefinition definition;
	private final MapCodec<GasTankBlock> codec;

	public GasTankBlock(Properties properties, GasType gas, BlockDefinitions.GasTankDefinition definition) {
		super(properties);
		this.gas = gas;
		this.definition = definition;
		this.codec = simpleCodec(props -> new GasTankBlock(props, gas, definition));
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
	}

	@Override
	public GasType gas() {
		return gas;
	}

	@Override
	public BlockDefinitions.GasTankDefinition definition() {
		return definition;
	}

	@Override
	protected MapCodec<GasTankBlock> codec() {
		return codec;
	}

	/** Stock passif, puisé et rempli par le réseau. */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new GasTankBlockEntity(pos, state);
	}

	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		return useTank(context, state, gridPos, player);
	}

	/** Clic sur un réservoir de l'une ou l'autre taille ; {@code gridPos} porte la block entity. */
	static InteractionResult useTank(GridContext context, BlockState state, BlockPos gridPos, Player player) {
		if (openConfigOnSneak(context, gridPos, player)) {
			return InteractionResult.SUCCESS;
		}
		// Sous son seuil critique (P4) : ni menu, ni bouteille, ni bascule ; le message dit pourquoi.
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		if (!(context.getBlockEntity(gridPos) instanceof GasTankBlockEntity tank)) {
			return InteractionResult.PASS;
		}
		// Remplir une bouteille ou lire le contenu : propriétaire, équipe, opérateurs (docs/OWNERSHIP.md).
		if (!AccessRules.checkAccess(player, context, gridPos)) {
			return InteractionResult.SUCCESS;
		}
		GasType gas = tank.gas();
		ItemStack held = player.getMainHandItem();
		if (held.getItem() instanceof GasBottleItem bottle && bottle.gas() == gas) {
			ConveyorNetwork network = context.grid().conveyorNetwork(gridPos);
			// Au nom du réservoir, comme un tirage d'objets : jamais le gaz d'un non-allié relié au même réseau.
			GasPool shared = network != null ? network.gasFor(tank) : GasPool.empty();
			GasBottleItem.fillFrom(held, shared.isEmpty() ? new GasPool(List.of(tank)) : shared, player);
			player.sendOverlayMessage(Component.translatable("message.spacecraft.gas_bottle.filled", Component.translatable("gas.spacecraft." + gas.id()),
				GasFormat.litresOf(GasBottleItem.litres(held), GasBottleItem.capacity())));
			return InteractionResult.SUCCESS;
		}
		player.sendOverlayMessage(Component.translatable("message.spacecraft.gas_tank", state.getBlock().getName(),
			GasFormat.litresOf(tank.gasAmount(gas), tank.gasCapacity(gas))));
		return InteractionResult.SUCCESS;
	}
}
