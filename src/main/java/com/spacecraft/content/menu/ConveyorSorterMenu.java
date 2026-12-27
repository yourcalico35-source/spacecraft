package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity.SorterStatus;
import com.spacecraft.grid.conveyor.SorterFilter;
import com.spacecraft.registry.ModMenus;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Menu du trieur de convoyeurs : {@value SorterFilter#SIZE} emplacements <b>fantômes</b> (indices 0 à 17, deux rangées de neuf), puis
 * l'inventaire du joueur ; en données la marche, l'état ({@link SorterStatus}), les demandes et le sens de la liste. Synchronisation par
 * les emplacements vanilla : aucun paquet propre.
 *
 * <p>Les fantômes ne sont jamais des objets réels : on n'y pose ni n'y prend rien ({@code mayPlace} et {@code mayPickup} faux), et
 * {@link #clicked} intercepte tous les clics qui les visent :
 * <ul>
 *   <li>clic avec un objet porté : copie à un exemplaire, l'objet porté reste intact ; main vide : vide l'emplacement ;</li>
 *   <li>clic majuscule, touche de jet : vide l'emplacement (rien n'apparaît) ; touche de barre rapide : copie l'objet de la barre ;</li>
 *   <li>clic molette, glisser, double clic : rien.</li>
 * </ul>
 * Clic majuscule sur l'inventaire : ajoute le fantôme de l'objet au premier emplacement libre, sans rien déplacer. Côté serveur,
 * chaque modification (fantôme, boutons) revérifie le droit de configurer ({@link ConveyorSorterBlockEntity#mayEditFilter}) : un refus
 * ne change rien et la synchronisation vanilla corrige le client. Boutons : {@value #BUTTON_TOGGLE} marche/arrêt,
 * {@value #BUTTON_CLEAR} vider le filtre, {@value #BUTTON_REQUESTS} laisser passer ou non les demandes des assembleurs,
 * {@value #BUTTON_ALLOW} et {@value #BUTTON_BLOCK} laisser passer ou bloquer les objets de la liste (chacun fixe le sens : un double
 * clic ne l'inverse pas).
 */
public class ConveyorSorterMenu extends OwnBlockMenu {
	public static final int DATA_ENABLED = 0;
	/** État ({@link SorterStatus#ordinal}), calculé par la block entity. */
	public static final int DATA_STATUS = 1;
	/** Les demandes des assembleurs passent-elles ? */
	public static final int DATA_REQUESTS = 2;
	/** Les objets de la liste sont-ils bloqués (liste noire) ? */
	public static final int DATA_BLACKLIST = 3;
	public static final int DATA_COUNT = 4;

	public static final int BUTTON_TOGGLE = 0;
	public static final int BUTTON_CLEAR = 1;
	public static final int BUTTON_REQUESTS = 2;
	public static final int BUTTON_ALLOW = 3;
	public static final int BUTTON_BLOCK = 4;

	public static final int WIDTH = 176;
	public static final int HEIGHT = 239;
	public static final int FILTER_X = 8;
	public static final int FILTER_Y = 52;
	public static final int INVENTORY_Y = 157;
	public static final int GHOST_SLOTS = SorterFilter.SIZE;

	private final Container ghosts;
	private final ContainerData data;
	private final @Nullable ConveyorSorterBlockEntity sorter;

	/** Constructeur client : fantômes et données synchronisés par vanilla. */
	public ConveyorSorterMenu(int containerId, Inventory inventory) {
		this(containerId, inventory, new SimpleContainer(GHOST_SLOTS), new SimpleContainerData(DATA_COUNT), null);
	}

	public ConveyorSorterMenu(int containerId, Inventory inventory, Container ghosts, ContainerData data, @Nullable ConveyorSorterBlockEntity sorter) {
		super(ModMenus.CONVEYOR_SORTER, containerId, inventory, sorter);
		checkContainerSize(ghosts, GHOST_SLOTS);
		checkContainerDataCount(data, DATA_COUNT);
		this.ghosts = ghosts;
		this.data = data;
		this.sorter = sorter;
		for (int slot = 0; slot < GHOST_SLOTS; slot++) {
			addSlot(new GhostSlot(ghosts, slot, FILTER_X + (slot % 9) * 18, FILTER_Y + (slot / 9) * 18));
		}
		addStandardInventorySlots(inventory, 8, INVENTORY_Y);
		addDataSlots(data);
	}

	/** Emplacement fantôme : ni dépôt ni retrait par les règles vanilla. */
	public static final class GhostSlot extends Slot {
		GhostSlot(Container container, int slot, int x, int y) {
			super(container, slot, x, y);
		}

		@Override
		public boolean mayPlace(ItemStack stack) {
			return false;
		}

		@Override
		public boolean mayPickup(Player player) {
			return false;
		}

		@Override
		public int getMaxStackSize() {
			return 1;
		}
	}

	@Override
	public void clicked(int slotIndex, int buttonNum, ContainerInput input, Player player) {
		if (slotIndex >= 0 && slotIndex < GHOST_SLOTS) {
			ghostClick(slotIndex, buttonNum, input, player);
			return;
		}
		super.clicked(slotIndex, buttonNum, input, player);
	}

	private void ghostClick(int slot, int buttonNum, ContainerInput input, Player player) {
		switch (input) {
			case PICKUP -> setGhost(slot, getCarried(), player);
			case QUICK_MOVE, THROW -> setGhost(slot, ItemStack.EMPTY, player);
			case SWAP -> {
				if (buttonNum >= 0 && buttonNum < Inventory.getSelectionSize() || buttonNum == Inventory.SLOT_OFFHAND) {
					setGhost(slot, player.getInventory().getItem(buttonNum), player);
				}
			}
			// Clic molette, glisser, double clic : rien.
			case CLONE, QUICK_CRAFT, PICKUP_ALL -> {
			}
		}
	}

	/** Écrit un fantôme (vide : efface) ; côté serveur, seulement avec le droit de configurer. */
	private void setGhost(int slot, ItemStack stack, Player player) {
		if (sorter != null && !(player instanceof ServerPlayer serverPlayer && sorter.mayEditFilter(serverPlayer))) {
			return;
		}
		ghosts.setItem(slot, SorterFilter.ghost(stack));
	}

	/** Clic majuscule sur l'inventaire : fantôme au premier emplacement libre (s'il n'y est pas déjà), rien ne bouge. */
	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		if (slotIndex < GHOST_SLOTS || slotIndex >= slots.size()) {
			return ItemStack.EMPTY;
		}
		ItemStack stack = slots.get(slotIndex).getItem();
		if (stack.isEmpty()) {
			return ItemStack.EMPTY;
		}
		int free = -1;
		for (int slot = 0; slot < GHOST_SLOTS; slot++) {
			ItemStack ghost = ghosts.getItem(slot);
			if (ghost.isEmpty()) {
				free = free < 0 ? slot : free;
			} else if (ghost.is(stack.getItem())) {
				return ItemStack.EMPTY;
			}
		}
		if (free >= 0) {
			setGhost(free, stack, player);
		}
		// Toujours vide : la boucle vanilla du clic majuscule s'arrête, rien n'est déplacé.
		return ItemStack.EMPTY;
	}

	@Override
	public boolean canTakeItemForPickAll(ItemStack carried, Slot target) {
		return !(target instanceof GhostSlot) && super.canTakeItemForPickAll(carried, target);
	}

	@Override
	public boolean canDragTo(Slot slot) {
		return !(slot instanceof GhostSlot) && super.canDragTo(slot);
	}

	@Override
	public boolean clickMenuButton(Player player, int buttonId) {
		if (sorter == null || !(player instanceof ServerPlayer serverPlayer)) {
			return false;
		}
		if (buttonId < BUTTON_TOGGLE || buttonId > BUTTON_BLOCK) {
			return false;
		}
		if (!sorter.mayEditFilter(serverPlayer)) {
			return false;
		}
		if (buttonId == BUTTON_TOGGLE) {
			sorter.setEnabled(!sorter.isEnabled());
		} else if (buttonId == BUTTON_REQUESTS) {
			sorter.setRequests(!sorter.requests());
		} else if (buttonId == BUTTON_ALLOW || buttonId == BUTTON_BLOCK) {
			sorter.setBlacklist(buttonId == BUTTON_BLOCK);
		} else {
			sorter.clearFilter();
		}
		return true;
	}

	public boolean enabled() {
		return data.get(DATA_ENABLED) != 0;
	}

	public boolean requests() {
		return data.get(DATA_REQUESTS) != 0;
	}

	/** Les objets de la liste sont-ils bloqués (liste noire) ? */
	public boolean blacklist() {
		return data.get(DATA_BLACKLIST) != 0;
	}

	public SorterStatus status() {
		return SorterStatus.byOrdinal(data.get(DATA_STATUS));
	}

	/** Fantôme de l'emplacement (copie synchronisée côté client). */
	public ItemStack ghost(int slot) {
		return slot >= 0 && slot < GHOST_SLOTS ? ghosts.getItem(slot) : ItemStack.EMPTY;
	}
}
