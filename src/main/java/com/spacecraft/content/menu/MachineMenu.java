package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.MachineKind;
import com.spacecraft.content.blockentity.MachineStatus;
import com.spacecraft.content.recipe.MachineRecipes;
import com.spacecraft.survival.respawn.RespawnService;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Menu des machines de production. Les données synchronisées (shorts) et les boutons
 * ({@code clickMenuButton}, paquet vanilla) sont décrits par les constantes ci-dessous ;
 * la file d'attente est transmise sous forme d'indices dans la liste triée des recettes.
 */
public class MachineMenu extends SEMenu {
	public static final int DATA_REFINE_PROGRESS = 0;
	public static final int DATA_ASSEMBLY_PROGRESS = 1;
	public static final int DATA_REFINE_STATUS = 2;
	public static final int DATA_ASSEMBLY_STATUS = 3;
	/** Satisfaction électrique × 1000. */
	public static final int DATA_SATISFACTION = 4;
	/** Puissance demandée, en dixièmes de kW. */
	public static final int DATA_DEMAND = 5;
	/** {@link #QUEUE_SLOTS} paires (indice de recette + 1, quantité) ; 0 = entrée vide. */
	public static final int DATA_QUEUE = 6;
	/** Nombre maximal d'entrées de la file d'assemblage (seule constante : file, données du menu et écran). */
	public static final int QUEUE_SLOTS = 8;
	/** Kit de survie : 1 si un joueur est soigné ou rechargé. */
	public static final int DATA_STATION = DATA_QUEUE + QUEUE_SLOTS * 2;
	public static final int DATA_COUNT = DATA_STATION + 1;

	/** Boutons : [0, REMOVE) ajoute la recette {@code id / 2} (×10 si impair) ; au-delà, retire de la file. */
	public static final int BUTTON_REMOVE = 10000;
	/** Kit de survie : « Définir comme point de réapparition » (testé avant les retraits de la file). */
	public static final int BUTTON_SET_RESPAWN = 20000;
	public static final int BULK_AMOUNT = 10;

	private final MachineKind kind;
	private final MachineLayout layout;
	private final ContainerData data;
	private final Level level;
	private final @Nullable MachineBlockEntity machine;

	/** Constructeur client. */
	public MachineMenu(MachineKind kind, int containerId, Inventory inventory) {
		this(kind, containerId, inventory, new SimpleContainer(kind.layout().size()), new SimpleContainerData(DATA_COUNT), null);
	}

	/** Constructeur serveur, sur l'inventaire de la machine. */
	public MachineMenu(MachineKind kind, int containerId, Inventory inventory, Container container, ContainerData data,
		@Nullable MachineBlockEntity machine) {
		super(kind.menuType(), containerId, inventory, machine);
		this.kind = kind;
		this.layout = kind.layout();
		this.data = data;
		this.level = inventory.player.level();
		this.machine = machine;
		checkContainerSize(container, layout.size());
		checkContainerDataCount(data, DATA_COUNT);
		for (int slot = 0; slot < layout.size(); slot++) {
			addSlot(new MachineSlot(container, slot, layout.slotX(slot), layout.slotY(slot)));
		}
		addStandardInventorySlots(inventory, 8, layout.inventoryY());
		addDataSlots(data);
	}

	/** Valeur de bouton pour ajouter {@code bulk ? 10 : 1} exemplaires de la recette {@code recipeIndex}. */
	public static int addButton(int recipeIndex, boolean bulk) {
		return recipeIndex * 2 + (bulk ? 1 : 0);
	}

	/** Valeur de bouton pour retirer un exemplaire (ou toute l'entrée) de la file. */
	public static int removeButton(int entryIndex, boolean all) {
		return BUTTON_REMOVE + entryIndex * 2 + (all ? 1 : 0);
	}

	@Override
	public boolean clickMenuButton(Player player, int buttonId) {
		if (machine == null || buttonId < 0) {
			return false;
		}
		if (buttonId == BUTTON_SET_RESPAWN) {
			if (kind != MachineKind.SURVIVAL_KIT || !(player instanceof ServerPlayer serverPlayer)) {
				return false;
			}
			serverPlayer.sendSystemMessage(RespawnService.link(serverPlayer, machine));
			return true;
		}
		boolean bulk = (buttonId & 1) == 1;
		if (buttonId < BUTTON_REMOVE) {
			return machine.enqueue(buttonId / 2, bulk ? BULK_AMOUNT : 1);
		}
		return machine.dequeue((buttonId - BUTTON_REMOVE) / 2, bulk ? Integer.MAX_VALUE : 1);
	}

	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		Slot slot = slots.get(slotIndex);
		if (!slot.hasItem()) {
			return ItemStack.EMPTY;
		}
		ItemStack stack = slot.getItem();
		ItemStack original = stack.copy();
		int machineSlots = layout.size();
		int inventoryEnd = machineSlots + 27;
		int hotbarEnd = inventoryEnd + 9;

		if (slotIndex < machineSlots) {
			if (!moveItemStackTo(stack, machineSlots, hotbarEnd, true)) {
				return ItemStack.EMPTY;
			}
		} else if (!moveIntoMachine(stack)) {
			boolean fromInventory = slotIndex < inventoryEnd;
			if (!moveItemStackTo(stack, fromInventory ? inventoryEnd : machineSlots, fromInventory ? hotbarEnd : inventoryEnd, false)) {
				return ItemStack.EMPTY;
			}
		}

		if (stack.isEmpty()) {
			slot.setByPlayer(ItemStack.EMPTY);
		} else {
			slot.setChanged();
		}
		if (stack.getCount() == original.getCount()) {
			return ItemStack.EMPTY;
		}
		slot.onTake(player, stack);
		return original;
	}

	/** Minerai vers l'emplacement de raffinage, le reste vers les entrées d'assemblage. */
	private boolean moveIntoMachine(ItemStack stack) {
		if (layout.refines() && MachineRecipes.isRefinable(level, stack)) {
			return moveItemStackTo(stack, layout.refineInput(), layout.refineInput() + 1, false);
		}
		return layout.assembles() && moveItemStackTo(stack, layout.assemblyInFrom(), layout.assemblyInTo(), false);
	}

	public MachineKind kind() {
		return kind;
	}

	public MachineLayout layout() {
		return layout;
	}

	public float refineProgress() {
		return data.get(DATA_REFINE_PROGRESS) / 1000.0F;
	}

	public float assemblyProgress() {
		return data.get(DATA_ASSEMBLY_PROGRESS) / 1000.0F;
	}

	public MachineStatus refineStatus() {
		return MachineStatus.byOrdinal(data.get(DATA_REFINE_STATUS));
	}

	public MachineStatus assemblyStatus() {
		return MachineStatus.byOrdinal(data.get(DATA_ASSEMBLY_STATUS));
	}

	public double satisfaction() {
		return data.get(DATA_SATISFACTION) / 1000.0;
	}

	/** Kit de survie : un joueur est soigné ou rechargé. */
	public boolean treating() {
		return data.get(DATA_STATION) != 0;
	}

	/** Puissance demandée (MW) ; 0 si la machine est au repos. */
	public double demandMW() {
		return decodePower(data.get(DATA_DEMAND));
	}

	/** Indice de recette de l'entrée {@code entry} de la file, -1 si vide. */
	public int queueRecipe(int entry) {
		return data.get(DATA_QUEUE + entry * 2) - 1;
	}

	public int queueCount(int entry) {
		return data.get(DATA_QUEUE + entry * 2 + 1);
	}

	public static int encodePower(double megawatts) {
		return (int) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(megawatts * 10000)));
	}

	public static double decodePower(int value) {
		return value / 10000.0;
	}

	private final class MachineSlot extends Slot {
		MachineSlot(Container container, int slot, int x, int y) {
			super(container, slot, x, y);
		}

		@Override
		public boolean mayPlace(ItemStack stack) {
			return MachineBlockEntity.canPlace(kind, level, getContainerSlot(), stack);
		}
	}
}
