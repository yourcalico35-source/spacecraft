package com.spacecraft.content.item;

import com.spacecraft.core.definition.BlockSuccessors;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * Objet commun à un ancien bloc d'une case et à son successeur à la vraie taille ({@link BlockSuccessors}), sous l'identifiant de
 * l'ancien : les piles déjà rangées restent valables et posent le successeur, dès que le couple est activé. Les deux blocs rendent cet
 * objet ({@code asItem}) : pipette, pose et refus des cases gênées passent par lui.
 *
 * <p>Un objet peut porter des propriétés d'état ({@code block_state} : copie créative, commande). Copiées d'un ancien bloc, elles n'ont
 * pas toujours le même sens pour le successeur : {@code orientation} dit où regarde le dessus d'un ancien panneau solaire, l'avant du
 * nouveau. Celles-là sont ignorées ({@link #stateProperties}) et la pose redevient automatique, comme pour une sélection enregistrée de
 * l'outil de construction.
 */
public class SuccessorBlockItem extends BlockItem {
	/** Propriété que porte tout bloc de plusieurs cases, et aucun ancien : l'objet qui la porte vient du successeur. */
	private static final String PART = "part";

	private final Block legacy;
	private final Block successor;

	public SuccessorBlockItem(Block legacy, Block successor, Properties properties) {
		super(BlockSuccessors.current(legacy), properties);
		this.legacy = legacy;
		this.successor = successor;
	}

	@Override
	public void registerBlocks(Map<Block, Item> map, Item item) {
		map.put(legacy, item);
		map.put(successor, item);
	}

	/** Propriétés d'état portées par l'objet, telles que le bloc qu'il pose les comprend (vides sans {@code block_state}). */
	public static BlockItemStateProperties stateProperties(ItemStack stack) {
		BlockItemStateProperties carried = stack.getOrDefault(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY);
		return stack.getItem() instanceof SuccessorBlockItem item ? item.understood(carried) : carried;
	}

	/** Sans les propriétés de l'ancien bloc que le successeur nomme pareil mais définit autrement ; {@code carried} s'il n'y en a pas. */
	private BlockItemStateProperties understood(BlockItemStateProperties carried) {
		if (getBlock() != successor || carried.isEmpty() || carried.properties().containsKey(PART)) {
			return carried;
		}
		Map<String, String> kept = new HashMap<>(carried.properties());
		kept.keySet().removeIf(name -> {
			Property<?> old = legacy.getStateDefinition().getProperty(name);
			Property<?> current = successor.getStateDefinition().getProperty(name);
			return old != null && current != null && old != current;
		});
		return kept.size() == carried.properties().size() ? carried : new BlockItemStateProperties(Map.copyOf(kept));
	}

	/** Vanilla réapplique {@code block_state} à la case posée : l'objet porte les propriétés comprises, le temps de la pose. */
	@Override
	public InteractionResult place(BlockPlaceContext context) {
		ItemStack stack = context.getItemInHand();
		BlockItemStateProperties carried = stack.get(DataComponents.BLOCK_STATE);
		BlockItemStateProperties understood = carried == null ? null : understood(carried);
		if (understood == carried) {
			return super.place(context);
		}
		stack.set(DataComponents.BLOCK_STATE, understood);
		try {
			return super.place(context);
		} finally {
			stack.set(DataComponents.BLOCK_STATE, carried);
		}
	}
}
