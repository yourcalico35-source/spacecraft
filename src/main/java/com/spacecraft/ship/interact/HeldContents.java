package com.spacecraft.ship.interact;

import com.spacecraft.content.blockentity.BulkDrops;
import com.spacecraft.grid.construction.ConstructionRules;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Clearable;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import org.jspecify.annotations.Nullable;

/**
 * Contenu d'une block entity de bord qui n'est pas un conteneur mais en garde un (audit de sécurité du 2026-12-05, 3.B1) : livre
 * d'un pupitre, aliments d'un feu de camp, et tout autre {@link Clearable} qui expose son contenu en composant {@code container}.
 * Dans le monde, vanilla le lâche à la casse ({@code preRemoveSideEffects}) ; à bord, ce rappel n'existe pas et le contenu était
 * perdu avec le bloc. Les conteneurs ({@link Container}) sont vidés à part par les appelants.
 */
public final class HeldContents {
	private HeldContents() {
	}

	/** Block entity qui peut garder un contenu sans être un conteneur ({@link #take} peut en rendre). */
	public static boolean mayHold(@Nullable BlockEntity blockEntity) {
		return blockEntity instanceof Clearable && !(blockEntity instanceof Container);
	}

	/**
	 * Retire et renvoie le contenu du conteneur {@code container} (piles non vides), avant le retrait de son bloc de bord ; le butin
	 * calculé ensuite avec la block entity n'en compte pas de double (boîte de Shulker).
	 * <ul>
	 *   <li>Block entity sans niveau (bloc vanilla inerte, relu de son NBT par {@code ShipEntity.blockEntityAt}) : chaque pile est
	 *       copiée puis vidée sur place, comme vanilla à la casse ({@code Containers.dropContents}), jamais par {@code removeItem}
	 *       ni {@code setItem} : certaines block entities y touchent au niveau. Un tourne-disque qui joue arrête sa chanson
	 *       ({@code JukeboxSongPlayer.stop(null, …)}), une bibliothèque sculptée met à jour l'état de son bloc
	 *       ({@code Objects.requireNonNull(level)}) : NPE, plantage du tick du niveau (revue du chantier vanilla-armor, C1).</li>
	 *   <li>Block entity hébergée (nos blocs, qui ont un niveau) : {@code removeItemNoUpdate}, qui garde leurs rappels (aspect du
	 *       réacteur…).</li>
	 * </ul>
	 * Piles identiques regroupées pour un très grand conteneur ({@link BulkDrops}).
	 */
	public static List<ItemStack> takeContainer(Container container) {
		boolean detached = container instanceof BlockEntity blockEntity && !blockEntity.hasLevel();
		List<ItemStack> contents = new ArrayList<>();
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = detached ? container.getItem(slot).copyAndClear() : container.removeItemNoUpdate(slot);
			if (!stack.isEmpty()) {
				contents.add(stack);
			}
		}
		return BulkDrops.of(container, contents);
	}

	/**
	 * Retire et renvoie ce contenu (copies), puis vide la block entity : le butin calculé ensuite avec elle n'en compte pas de
	 * double (composants recopiés). Vide pour un conteneur, ou une block entity sans contenu. Sûr sans niveau pour les block entities
	 * vanilla concernées (pupitre : {@code setBook} ne lit le niveau que s'il existe ; feu de camp : liste vidée).
	 */
	public static List<ItemStack> take(BlockEntity blockEntity) {
		if (blockEntity instanceof Container || !(blockEntity instanceof Clearable clearable)) {
			return List.of();
		}
		List<ItemStack> contents = peek(blockEntity);
		clearable.clearContent();
		return contents;
	}

	/** Copie de ce contenu, sans rien retirer (place à prévoir avant un retrait). Vide pour un conteneur ou sans contenu. */
	public static List<ItemStack> peek(BlockEntity blockEntity) {
		if (blockEntity instanceof Container || !(blockEntity instanceof Clearable)) {
			return List.of();
		}
		List<ItemStack> contents = new ArrayList<>();
		if (blockEntity instanceof LecternBlockEntity lectern) {
			if (!lectern.getBook().isEmpty()) {
				contents.add(lectern.getBook().copy());
			}
		} else if (blockEntity instanceof CampfireBlockEntity campfire) {
			for (ItemStack stack : campfire.getItems()) {
				if (!stack.isEmpty()) {
					contents.add(stack.copy());
				}
			}
		} else {
			ItemContainerContents container = blockEntity.collectComponents().get(DataComponents.CONTAINER);
			if (container != null) {
				container.nonEmptyItemCopyStream().forEach(contents::add);
			}
		}
		return contents;
	}

	/**
	 * Récupération partielle d'une pile du butin d'un bloc écrasé ({@code ratio} : part gardée en moyenne), rendue à {@code out}.
	 * Une pile qui porte un contenu (composant {@code container} ou {@code bundle_contents} non vide : objet d'un bloc d'un autre mod
	 * qui garde son contenu, sac) est traitée comme une boîte de Shulker : gardée entière avec la probabilité {@code ratio}, sinon
	 * son contenu est rendu en entier (une fois par objet de la pile) et l'objet seul est perdu. Jamais réduite avec son contenu
	 * (revue du chantier vanilla-armor, M3). Les autres piles sont réduites au ratio, arrondi aléatoire
	 * ({@link ConstructionRules#stochasticRound}).
	 */
	public static void salvage(ItemStack drop, double ratio, RandomSource random, Consumer<ItemStack> out) {
		List<ItemStack> held = carried(drop);
		if (held.isEmpty()) {
			int count = ConstructionRules.stochasticRound(drop.getCount() * ratio, random);
			if (count > 0) {
				drop.setCount(count);
				out.accept(drop);
			}
			return;
		}
		if (random.nextDouble() < ratio) {
			out.accept(drop);
			return;
		}
		for (int copy = 0; copy < drop.getCount(); copy++) {
			for (ItemStack stack : held) {
				out.accept(stack.copy());
			}
		}
	}

	/** Contenu porté par l'objet {@code stack} (composants {@code container} et {@code bundle_contents}) ; vide s'il n'en a pas. */
	private static List<ItemStack> carried(ItemStack stack) {
		ItemContainerContents container = stack.get(DataComponents.CONTAINER);
		BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
		if (container == null && bundle == null) {
			return List.of();
		}
		List<ItemStack> held = new ArrayList<>();
		if (container != null) {
			container.nonEmptyItemCopyStream().forEach(held::add);
		}
		if (bundle != null) {
			bundle.itemCopyStream().filter(item -> !item.isEmpty()).forEach(held::add);
		}
		return held;
	}
}
