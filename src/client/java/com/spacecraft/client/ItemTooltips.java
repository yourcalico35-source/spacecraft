package com.spacecraft.client;

import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.block.power.SolarPanelBlock;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModDataComponents;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

/**
 * Infobulles des objets d'énergie, sous leur nom : charge portée par une batterie (composant
 * {@code spacecraft:stored_energy}) et ses puissances, puissance crête d'un panneau solaire. Les valeurs viennent de la
 * définition du bloc, ce qui distingue d'un coup d'œil les modèles de base et avancés.
 */
public final class ItemTooltips {
	private ItemTooltips() {
	}

	public static void initialize() {
		ItemTooltipCallback.EVENT.register(ItemTooltips::append);
	}

	private static void append(ItemStack stack, Item.TooltipContext context, TooltipFlag flag, List<Component> lines) {
		if (!(stack.getItem() instanceof BlockItem blockItem)) {
			return;
		}
		List<Component> extra = new ArrayList<>(2);
		if (blockItem.getBlock() instanceof BatteryBlock battery) {
			BlockDefinitions.PowerStorageDefinition definition = battery.definition();
			double capacity = definition.capacityMWh();
			double stored = Math.min(stack.getOrDefault(ModDataComponents.STORED_ENERGY, 0.0), capacity);
			extra.add(Component.translatable("tooltip.spacecraft.battery.charge", PowerFormat.megawattHoursOf(stored, capacity),
				PowerFormat.percent(stored / capacity)).withStyle(stored > 0 ? ChatFormatting.GOLD : ChatFormatting.GRAY));
			extra.add(Component.translatable("tooltip.spacecraft.battery.limits", PowerFormat.megawatts(definition.maxInputMW()),
				PowerFormat.megawatts(definition.maxOutputMW())).withStyle(ChatFormatting.DARK_GRAY));
		} else if (blockItem.getBlock() instanceof SolarPanelBlock panel) {
			extra.add(Component.translatable("tooltip.spacecraft.solar_panel.output", PowerFormat.megawatts(panel.definition().maxOutputMW()))
				.withStyle(ChatFormatting.GRAY));
		}
		if (!extra.isEmpty()) {
			lines.addAll(Math.min(1, lines.size()), extra);
		}
	}
}
