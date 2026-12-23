package com.spacecraft.content.item;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.interact.HeldContents;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Clearable;
import net.minecraft.world.Container;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Casse commune des deux foreuses ({@link HandDrill}, {@code ShipDrill}) : butin et contenu d'un bloc foré, sans qu'aucune foreuse
 * ne puisse dupliquer ni perdre un objet. Le chemin dépend de la block entity ({@link Kind}, revue du 2026-12-16) :
 * <ul>
 *   <li>sans block entity ({@link Kind#PLAIN}) : le butin de l'outil virtuel ({@link DrillRules#virtualTool}, glaces entières),
 *       rien d'autre ;</li>
 *   <li>block entity vanilla ou du mod ({@link #managed}) dont l'objet ne porte pas le contenu ({@link Kind#EMPTIED} :
 *       coffre, four, pupitre, feu de camp) : contenu copié au plan ({@link Container} emplacement par emplacement, après déballage
 *       d'un coffre de donjon pas encore ouvert, et {@link HeldContents} : livre d'un pupitre, aliments d'un feu de camp), retiré
 *       juste avant le retrait du bloc ({@link #take} : inventaire relu jusqu'à ce qu'il soit vide), puis butin recalculé avec la
 *       block entity vidée ({@link #drops}) : une table de butin changée par un paquet de données pour recopier tout ou partie de
 *       l'inventaire ne double rien, et ce qu'elle ne recopiait pas sort quand même ;</li>
 *   <li>porteur ({@link Kind#CARRIED}) : l'objet du bloc lui-même porte déjà le contenu (boîte de Shulker, composant
 *       {@code container} ou {@code bundle_contents} non vide ; un autre objet garni du butin ne compte pas : contre-revue M-e),
 *       comme en vanilla ; la block entity est vidée avant le retrait (rien de lâché en plus) et remise en état si le retrait
 *       échoue ({@link #undo}) ;</li>
 *   <li>block entity d'un autre mod ({@link Kind#OPAQUE}) : aucune hypothèse sur la façon dont elle garde son contenu (table de
 *       butin qui le recopie par {@code copy_custom_data} ou un composant à elle, inventaire qui se tasse, vue sur un autre
 *       stockage) ; ordre de la pioche (contre-revue I-b) : rien de retiré à part, le bloc lâche au sol à son retrait ce qu'il
 *       lâcherait sous la pioche ({@code preRemoveSideEffects}), puis le butin est calculé avec la même block entity
 *       ({@link #drops}) : un contenu à la fois lâché au retrait et recopié par la table de butin, ou une table de butin pas encore
 *       tirée, ne sort qu'une fois. Le butin du plan, calculé avant, ne sert qu'à réserver la place.</li>
 * </ul>
 * {@link #route} répartit butin et contenu : tout est collecté si l'agent a le droit de fouiller ; sinon le contenu, l'objet qui le
 * porte et tout le butin d'un bloc d'un autre mod (un objet peut y porter le contenu sans qu'on le reconnaisse) vont au sol
 * (docs/OWNERSHIP.md §2.4 : casser oui, fouiller non).
 */
public final class DrillHarvest {
	private DrillHarvest() {
	}

	/** Chemin de la casse selon la block entity de la case principale. */
	public enum Kind {
		/** Sans block entity : le butin seul. */
		PLAIN,
		/** Conteneur vanilla ou du mod sans porteur : contenu retiré avant le retrait, butin recalculé ensuite. */
		EMPTIED,
		/** Un objet du butin porte le contenu : block entity vidée avant le retrait, rien de livré à part. */
		CARRIED,
		/** Block entity d'un autre mod : ordre de la pioche (retrait, puis butin), rien de retiré à part. */
		OPAQUE
	}

	/**
	 * Casse prévue de la case principale {@code main}.
	 *
	 * @param tool     outil virtuel du butin ({@link DrillRules#virtualTool}), construit une fois par casse
	 * @param drops    butin calculé avant le retrait, block entity pleine : livré tel quel sans block entity ou pour un porteur (qui y
	 *                 garde le contenu) ; sinon estimation pour réserver la place, recalculé après le retrait ({@link #drops})
	 * @param contents copie du contenu à livrer à part ({@link Kind#EMPTIED} seulement)
	 */
	public record Plan(BlockPos main, BlockState state, @Nullable BlockEntity blockEntity, ItemStack tool, List<ItemStack> drops,
		List<ItemStack> contents, Kind kind) {
	}

	/**
	 * Butin et contenu de la case principale, sans rien retirer ; {@code blockEntity} : celle de la case, déjà lue par l'appelant
	 * (null sans block entity). Un coffre de donjon pas encore ouvert (vanilla ou du mod) est d'abord déballé (sans joueur, comme à
	 * la lecture de son contenu) : le butin d'un porteur n'emporte jamais une table de butin encore à tirer.
	 */
	public static Plan plan(ServerLevel level, BlockPos main, BlockState state, @Nullable BlockEntity blockEntity, ServerPlayer agent) {
		ItemStack tool = DrillRules.virtualTool(state);
		if (blockEntity == null) {
			return new Plan(main, state, null, tool, loot(level, main, state, null, agent, tool), List.of(), Kind.PLAIN);
		}
		if (!managed(blockEntity)) {
			return new Plan(main, state, blockEntity, tool, loot(level, main, state, blockEntity, agent, tool), List.of(), Kind.OPAQUE);
		}
		if (blockEntity instanceof RandomizableContainer randomizable && randomizable.getLootTable() != null) {
			randomizable.unpackLootTable(null);
		}
		List<ItemStack> drops = loot(level, main, state, blockEntity, agent, tool);
		if (carried(state, drops)) {
			return new Plan(main, state, blockEntity, tool, drops, List.of(), Kind.CARRIED);
		}
		return new Plan(main, state, blockEntity, tool, drops, peek(blockEntity), Kind.EMPTIED);
	}

	/**
	 * Le butin porte-t-il le contenu du bloc ({@link Kind#CARRIED}) ? Seul l'objet du bloc lui-même compte (contre-revue M-e) : un
	 * autre objet garni du butin, sans rapport avec l'inventaire, ne fait pas passer le contenu réel pour porté.
	 */
	static boolean carried(BlockState state, List<ItemStack> drops) {
		Item own = state.getBlock().asItem();
		for (ItemStack drop : drops) {
			if (drop.is(own) && carriesContents(drop)) {
				return true;
			}
		}
		return false;
	}

	/** Butin de l'outil virtuel (glaces : le bloc entier, pour le générateur O₂/H₂). */
	private static List<ItemStack> loot(ServerLevel level, BlockPos main, BlockState state, @Nullable BlockEntity blockEntity, ServerPlayer agent,
		ItemStack tool) {
		return state.is(HandDrill.DRILL_WHOLE_BLOCK) ? List.of(new ItemStack(state.getBlock())) : Block.getDrops(state, level, main, blockEntity, agent, tool);
	}

	/**
	 * Block entity dont les foreuses connaissent le contenu : type de l'espace de noms {@code minecraft} ou du mod. Celles des autres
	 * mods suivent l'ordre de la pioche, sans rien retirer à part ({@link Kind#OPAQUE}).
	 */
	public static boolean managed(BlockEntity blockEntity) {
		Identifier type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType());
		return type != null && (Identifier.DEFAULT_NAMESPACE.equals(type.getNamespace()) || SpaceCraft.MOD_ID.equals(type.getNamespace()));
	}

	/** Copie du contenu d'une block entity : emplacements d'un conteneur, puis contenu gardé sans conteneur. */
	private static List<ItemStack> peek(BlockEntity blockEntity) {
		List<ItemStack> contents = new ArrayList<>();
		if (blockEntity instanceof Container container) {
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				ItemStack stack = container.getItem(slot);
				if (!stack.isEmpty()) {
					contents.add(stack.copy());
				}
			}
		}
		contents.addAll(HeldContents.peek(blockEntity));
		return contents;
	}

	/**
	 * Contenu retiré avant le retrait du bloc ({@link #take}).
	 *
	 * @param loose  piles retirées, à livrer avec le butin ({@link Kind#EMPTIED})
	 * @param backup copie du contenu d'un porteur gardé sans emplacements, livrée seulement si le retrait échoue
	 * @param slots  copie des emplacements d'un porteur conteneur, remise en place si le retrait échoue ; null sinon
	 */
	public record Taken(List<ItemStack> loose, List<ItemStack> backup, @Nullable List<ItemStack> slots) {
		static final Taken NONE = new Taken(List.of(), List.of(), null);
	}

	/**
	 * Retire le contenu juste avant le retrait du bloc : vanilla ne lâche alors plus rien au sol ({@code preRemoveSideEffects}
	 * trouve la block entity vide). {@link Kind#EMPTIED} : tout le contenu ({@link #empty}, puis {@link HeldContents#take}), renvoyé
	 * à livrer ; {@link Kind#CARRIED} : block entity vidée (le contenu est déjà dans le butin), copie gardée pour {@link #undo} ;
	 * sans block entity ou bloc d'un autre mod : rien.
	 */
	public static Taken take(Plan plan) {
		BlockEntity blockEntity = plan.blockEntity();
		if (blockEntity == null || blockEntity.isRemoved()) {
			return Taken.NONE;
		}
		if (plan.kind() == Kind.EMPTIED) {
			List<ItemStack> loose = new ArrayList<>();
			if (blockEntity instanceof Container container) {
				loose.addAll(empty(container));
				container.setChanged();
			}
			loose.addAll(HeldContents.take(blockEntity));
			return loose.isEmpty() ? Taken.NONE : new Taken(loose, List.of(), null);
		}
		if (plan.kind() == Kind.CARRIED && blockEntity instanceof Clearable clearable) {
			List<ItemStack> slots = null;
			if (blockEntity instanceof Container container) {
				slots = new ArrayList<>(container.getContainerSize());
				for (int slot = 0; slot < container.getContainerSize(); slot++) {
					slots.add(container.getItem(slot).copy());
				}
			}
			List<ItemStack> backup = HeldContents.peek(blockEntity);
			clearable.clearContent();
			blockEntity.setChanged();
			return new Taken(List.of(), backup, slots);
		}
		return Taken.NONE;
	}

	/**
	 * Retire et renvoie tout le contenu du conteneur ({@code removeItemNoUpdate}), relu tant qu'il en reste : un inventaire qui se
	 * tasse (les piles suivantes avancent à chaque retrait) est vidé entièrement. Passes bornées par le nombre d'emplacements ; arrêt
	 * dès qu'une passe ne rend plus rien (conteneur qui refuse le retrait).
	 */
	static List<ItemStack> empty(Container container) {
		List<ItemStack> taken = new ArrayList<>();
		int passes = container.getContainerSize() + 1;
		for (int pass = 0; pass < passes; pass++) {
			boolean found = false;
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				ItemStack stack = container.removeItemNoUpdate(slot);
				if (!stack.isEmpty()) {
					taken.add(stack);
					found = true;
				}
			}
			if (!found || container.isEmpty()) {
				break;
			}
		}
		return taken;
	}

	/**
	 * Retrait du bloc échoué après {@link #take} : un porteur conteneur retrouve ses emplacements ; ce qui ne peut pas être remis
	 * (contenu d'un bloc vidé, contenu gardé sans emplacements, block entity disparue) est renvoyé, à livrer sans le butin : rien de
	 * perdu ni de doublé.
	 */
	public static List<ItemStack> undo(Plan plan, Taken taken) {
		List<ItemStack> rest = new ArrayList<>(taken.loose());
		rest.addAll(taken.backup());
		List<ItemStack> slots = taken.slots();
		if (slots != null) {
			BlockEntity blockEntity = plan.blockEntity();
			if (blockEntity instanceof Container container && !blockEntity.isRemoved() && container.getContainerSize() >= slots.size()) {
				for (int slot = 0; slot < slots.size(); slot++) {
					container.setItem(slot, slots.get(slot));
				}
				container.setChanged();
			} else {
				for (ItemStack stack : slots) {
					if (!stack.isEmpty()) {
						rest.add(stack);
					}
				}
			}
		}
		return rest;
	}

	/**
	 * Butin à livrer, à appeler après le retrait du bloc : recalculé dans l'ordre de la pioche (vanilla calcule le butin d'un joueur
	 * après le retrait, avec la block entity retirée ; même outil virtuel) quand la block entity a pu changer depuis le plan :
	 * contenu retiré par {@link #take} ({@link Kind#EMPTIED}), ou bloc d'un autre mod ({@link Kind#OPAQUE} : ce qu'il a lâché à son
	 * retrait n'est plus dans sa block entity, une table de butin à tirer l'a été). Sinon celui du plan. Le butin du plan sert à
	 * réserver la place ; celui-ci peut le dépasser (table aléatoire) : l'appelant tolère l'excédent (contre-revue M-b).
	 */
	public static List<ItemStack> drops(ServerLevel level, Plan plan, Taken taken, ServerPlayer agent) {
		boolean changed = plan.kind() == Kind.OPAQUE || plan.kind() == Kind.EMPTIED && !taken.loose().isEmpty();
		if (!changed || plan.state().is(HandDrill.DRILL_WHOLE_BLOCK)) {
			return plan.drops();
		}
		return Block.getDrops(plan.state(), level, plan.main(), plan.blockEntity(), agent, plan.tool());
	}

	/**
	 * Le bloc est-il parti ? {@code Level#removeBlock} répond aussi faux quand un effet du retrait (block entity, voisins) a reposé
	 * autre chose à sa place (contre-revue M-a) : la casse compte comme faite si la case porte un autre bloc ou si la block entity a
	 * été retirée ; sinon le bloc est intact et la casse a échoué.
	 */
	public static boolean removed(ServerLevel level, Plan plan, boolean result) {
		if (result) {
			return true;
		}
		BlockEntity blockEntity = plan.blockEntity();
		return !level.getBlockState(plan.main()).is(plan.state().getBlock()) || blockEntity != null && blockEntity.isRemoved();
	}

	/** L'objet porte-t-il un contenu (composant {@code container} ou {@code bundle_contents} non vide) ? */
	public static boolean carriesContents(ItemStack stack) {
		ItemContainerContents container = stack.get(DataComponents.CONTAINER);
		if (container != null && container.nonEmptyItems().iterator().hasNext()) {
			return true;
		}
		BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
		return bundle != null && !bundle.isEmpty();
	}

	/**
	 * Destination des objets d'une casse.
	 *
	 * @param collected à ranger (inventaire du joueur, cargos du vaisseau)
	 * @param grounded  à lâcher au sol au bloc
	 */
	public record Route(List<ItemStack> collected, List<ItemStack> grounded) {
	}

	/** {@link #route(List, List, boolean, boolean)} d'un bloc vanilla ou du mod. */
	public static Route route(List<ItemStack> drops, List<ItemStack> contents, boolean mayCollect) {
		return route(drops, contents, mayCollect, false);
	}

	/** {@link #route(List, List, boolean, boolean)} pour la casse prévue ({@code opaque} : bloc d'un autre mod). */
	public static Route route(Plan plan, List<ItemStack> drops, List<ItemStack> contents, boolean mayCollect) {
		return route(drops, contents, mayCollect, plan.kind() == Kind.OPAQUE);
	}

	/**
	 * Répartition, pure : avec le droit de fouiller, butin et contenu sont collectés ; sans, seul le butin qui ne porte pas de
	 * contenu l'est, et le contenu comme les porteurs vont au sol ; {@code opaque} (bloc d'un autre mod), sans droit de fouiller,
	 * tout le butin va au sol.
	 */
	public static Route route(List<ItemStack> drops, List<ItemStack> contents, boolean mayCollect, boolean opaque) {
		List<ItemStack> collected = new ArrayList<>(drops.size() + (mayCollect ? contents.size() : 0));
		List<ItemStack> grounded = new ArrayList<>();
		for (ItemStack drop : drops) {
			if (drop.isEmpty()) {
				continue;
			}
			if (mayCollect || !opaque && !carriesContents(drop)) {
				collected.add(drop);
			} else {
				grounded.add(drop);
			}
		}
		for (ItemStack stack : contents) {
			if (!stack.isEmpty()) {
				(mayCollect ? collected : grounded).add(stack);
			}
		}
		return new Route(collected, grounded);
	}
}
