package com.spacecraft.content.item;

import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.gas.GasPool;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.survival.SuitService;
import java.util.Locale;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.Level;

/**
 * Bouteille d'oxygène ou d'hydrogène (P5_DESIGN §7.6) : {@link BlockDefinitions#GAS_BOTTLE_LITRES} litres, contenu dans
 * le composant {@code spacecraft:gas_litres}. Utilisée (clic droit dans le vide), elle vide son gaz dans la combinaison ;
 * la combinaison y puise aussi d'elle-même sous 25 %. On la remplit par un clic sur un réservoir, un générateur O2/H2 ou
 * une salle médicale, ou en la posant dans une case à bouteille du générateur.
 */
public class GasBottleItem extends Item {
	private static final int OXYGEN_BAR = 0x5AB4FF;
	private static final int HYDROGEN_BAR = 0xFFB000;

	private final GasType gas;

	public GasBottleItem(Properties properties, GasType gas) {
		super(properties);
		this.gas = gas;
	}

	public GasType gas() {
		return gas;
	}

	public static double capacity() {
		return BlockDefinitions.GAS_BOTTLE_LITRES;
	}

	/** Contenu (L), borné à la contenance. */
	public static double litres(ItemStack stack) {
		return Mth.clamp(stack.getOrDefault(ModDataComponents.GAS_LITRES, 0.0F), 0.0, capacity());
	}

	public static void setLitres(ItemStack stack, double litres) {
		stack.set(ModDataComponents.GAS_LITRES, (float) Mth.clamp(litres, 0.0, capacity()));
	}

	/**
	 * Remplit une bouteille tenue depuis une réserve de gaz (réseau ou réservoir seul) ; renvoie les litres transférés.
	 * Joue le son de remplissage s'il y a eu transfert.
	 */
	public static double fillFrom(ItemStack stack, GasPool pool, Player player) {
		double taken = fill(stack, pool, capacity());
		if (taken > 0.0) {
			player.level().playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.BOTTLE_FILL, SoundSource.PLAYERS, 0.8F, 1.0F);
		}
		return taken;
	}

	/** Remplit une bouteille d'au plus {@code max} litres pris à {@code pool}, sans son ; renvoie les litres transférés. */
	public static double fill(ItemStack stack, GasPool pool, double max) {
		if (!(stack.getItem() instanceof GasBottleItem bottle)) {
			return 0.0;
		}
		double space = Math.min(max, capacity() - litres(stack));
		double taken = space > 1.0E-6 ? pool.extract(bottle.gas, space) : 0.0;
		if (taken > 0.0) {
			setLitres(stack, litres(stack) + taken);
		}
		return taken;
	}

	/** Une bouteille de gaz qui n'est pas pleine. */
	public static boolean isFillable(ItemStack stack) {
		return stack.getItem() instanceof GasBottleItem && capacity() - litres(stack) > 1.0E-6;
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		ItemStack stack = player.getItemInHand(hand);
		double litres = litres(stack);
		if (litres <= 0.0) {
			return InteractionResult.PASS;
		}
		if (player instanceof ServerPlayer serverPlayer) {
			SuitService.Accepted accepted = gas == GasType.OXYGEN
				? SuitService.charge(serverPlayer, 0.0, litres, 0.0)
				: SuitService.charge(serverPlayer, 0.0, 0.0, litres);
			double moved = gas == GasType.OXYGEN ? accepted.oxygen() : accepted.hydrogen();
			if (moved <= 0.0) {
				return InteractionResult.FAIL;
			}
			setLitres(stack, litres - moved);
			level.playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.BOTTLE_EMPTY, SoundSource.PLAYERS, 0.8F, 1.0F);
		}
		return InteractionResult.SUCCESS;
	}

	@Override
	public boolean isBarVisible(ItemStack stack) {
		return true;
	}

	@Override
	public int getBarWidth(ItemStack stack) {
		return Math.round(13.0F * (float) (litres(stack) / capacity()));
	}

	@Override
	public int getBarColor(ItemStack stack) {
		return gas == GasType.OXYGEN ? OXYGEN_BAR : HYDROGEN_BAR;
	}

	@Override
	public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay display, Consumer<Component> builder, TooltipFlag flag) {
		builder.accept(Component.translatable("tooltip.spacecraft.gas_bottle", String.format(Locale.ROOT, "%.1f", litres(stack)),
			String.format(Locale.ROOT, "%.0f", capacity())).withStyle(ChatFormatting.GRAY));
	}
}
