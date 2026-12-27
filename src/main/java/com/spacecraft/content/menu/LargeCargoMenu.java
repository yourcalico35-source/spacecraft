package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.core.definition.LargeBlockDefinitions;
import com.spacecraft.registry.ModMenus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Menu du grand conteneur (BLOCS_GRANDE_TAILLE_DESIGN §4) : ses 729 emplacements puis les 36 du joueur, tous réels et tous connus des
 * deux côtés. Le serveur garde donc la logique de vanilla (clic, Maj-clic, glisser), sans transfert maison ni fenêtre à tenir à jour.
 *
 * <p>Six rangées sont visibles. Le défilement ({@link #scrollTo}) est l'affaire du client seul : la place d'un {@link Slot} est
 * définitive, il remplace donc les emplacements des rangées qui entrent et sortent par d'autres, de même numéro. Les emplacements
 * hors de la fenêtre sont inactifs (ni dessinés, ni cliquables). Le serveur n'en sait rien et n'a pas à le savoir : un clic désigne
 * l'emplacement par son numéro.
 */
public class LargeCargoMenu extends SEMenu {
	public static final int COLUMNS = 9;
	public static final int VISIBLE_ROWS = 6;
	public static final int ROWS = LargeBlockDefinitions.LARGE_CARGO_ROWS;
	/** Emplacements du conteneur ; ceux du joueur suivent. */
	public static final int CARGO_SLOTS = ROWS * COLUMNS;
	/** Première rangée visible tout en bas du défilement. */
	public static final int MAX_FIRST_ROW = ROWS - VISIBLE_ROWS;

	// Même disposition que le grand coffre de vanilla (hauteur comprise : 222), plus la barre de défilement à droite.
	public static final int WIDTH = 192;
	public static final int HEIGHT = 222;
	public static final int SLOTS_X = 8;
	public static final int SLOTS_Y = 18;
	public static final int INVENTORY_Y = HEIGHT - 83;
	/** Place des emplacements cachés : loin de l'écran, pour les mods qui ne lisent que leur position. */
	private static final int HIDDEN = -10_000;

	private final Container container;
	private int firstRow;
	/** Serveur : sorte du dernier Maj-clic, celle que déplace le balayage qui suit ({@link #clickMenuButton}). */
	private ItemStack lastQuickMoved = ItemStack.EMPTY;
	/** Serveur : tick du serveur au dernier balayage. */
	private int lastSweep = -1;

	/** Constructeur client. */
	public LargeCargoMenu(int containerId, Inventory inventory) {
		this(containerId, inventory, new SimpleContainer(CARGO_SLOTS), null);
	}

	/** Constructeur serveur. */
	public LargeCargoMenu(int containerId, Inventory inventory, CargoContainerBlockEntity cargo) {
		this(containerId, inventory, cargo, cargo);
	}

	private LargeCargoMenu(int containerId, Inventory inventory, Container container, @Nullable CargoContainerBlockEntity cargo) {
		super(ModMenus.LARGE_CARGO, containerId, inventory, cargo);
		checkContainerSize(container, CARGO_SLOTS);
		this.container = container;
		for (int slot = 0; slot < CARGO_SLOTS; slot++) {
			addSlot(cargoSlot(slot));
		}
		addStandardInventorySlots(inventory, SLOTS_X, INVENTORY_Y);
	}

	/** Emplacement {@code index} du conteneur à sa place dans la fenêtre courante. */
	private Slot cargoSlot(int index) {
		int row = index / COLUMNS - firstRow;
		boolean shown = row >= 0 && row < VISIBLE_ROWS;
		return new CargoSlot(container, index, shown ? SLOTS_X + index % COLUMNS * SLOT_SIZE : HIDDEN, shown ? SLOTS_Y + row * SLOT_SIZE : HIDDEN, shown);
	}

	/** Première rangée visible, de 0 à {@link #MAX_FIRST_ROW} ; toujours 0 côté serveur. */
	public int firstRow() {
		return firstRow;
	}

	/** Client : montre les rangées à partir de {@code row}, ramenée dans les bornes ; vrai si la fenêtre a bougé. */
	public boolean scrollTo(int row) {
		int target = Mth.clamp(row, 0, MAX_FIRST_ROW);
		if (target == firstRow) {
			return false;
		}
		int before = firstRow;
		firstRow = target;
		replaceRows(before);
		replaceRows(target);
		return true;
	}

	/** Remplace les emplacements des six rangées à partir de {@code from} par les mêmes, à leur place dans la fenêtre courante. */
	private void replaceRows(int from) {
		for (int index = from * COLUMNS; index < (from + VISIBLE_ROWS) * COLUMNS; index++) {
			Slot slot = cargoSlot(index);
			slot.index = index;
			slots.set(index, slot);
		}
	}

	/** Maj-clic : du conteneur vers l'inventaire (barre rapide d'abord), et inversement, comme un coffre de vanilla. */
	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		Slot slot = slots.get(slotIndex);
		if (!slot.hasItem()) {
			return ItemStack.EMPTY;
		}
		ItemStack stack = slot.getItem();
		ItemStack original = stack.copy();
		boolean moved = slotIndex < CARGO_SLOTS ? moveItemStackTo(stack, CARGO_SLOTS, slots.size(), true)
			: moveItemStackTo(stack, 0, CARGO_SLOTS, false);
		if (!moved) {
			return ItemStack.EMPTY;
		}
		if (stack.isEmpty()) {
			slot.setByPlayer(ItemStack.EMPTY);
		} else {
			slot.setChanged();
		}
		return original;
	}

	@Override
	public void clicked(int slotIndex, int buttonNum, ContainerInput input, Player player) {
		if (input == ContainerInput.QUICK_MOVE && slotIndex >= 0 && slotIndex < slots.size()) {
			lastQuickMoved = slots.get(slotIndex).getItem().copy();
		}
		super.clicked(slotIndex, buttonNum, input, player);
	}

	/**
	 * Maj + double-clic : toutes les piles de la sorte du dernier Maj-clic quittent l'inventaire où se trouve l'emplacement
	 * {@code slotIndex}, chacune comme par un Maj-clic. Vanilla envoie un clic par pile, donc jusqu'à 729, et répond à chacun par tout le
	 * contenu si un convoyeur l'a changé entre-temps ; ici un seul paquet, et seuls les emplacements changés repartent. Vanilla a déjà
	 * vérifié le menu, le mode spectateur et {@link #stillValid} (distance, droits), comme pour un clic ; la sorte est celle que le serveur
	 * a vue. S'arrête à la première pile que la destination refuse : elles sont toutes de la même sorte. Un balayage par tick au plus : la
	 * limite de paquets de vanilla laisserait sinon un client en demander des dizaines, de 729 emplacements chacun. Compté en ticks du
	 * serveur : le temps du monde s'arrête sous {@code /tick freeze}.
	 */
	@Override
	public boolean clickMenuButton(Player player, int slotIndex) {
		if (slotIndex < 0 || slotIndex >= slots.size() || lastQuickMoved.isEmpty() || player.isDeadOrDying()) {
			return false;
		}
		if (!(player.level() instanceof ServerLevel level) || level.getServer().getTickCount() == lastSweep) {
			return false;
		}
		lastSweep = level.getServer().getTickCount();
		Container source = slots.get(slotIndex).container;
		boolean moved = false;
		for (int index = 0; index < slots.size(); index++) {
			Slot slot = slots.get(index);
			if (slot.container != source || !slot.hasItem() || !slot.mayPickup(player) || !canItemQuickReplace(slot, lastQuickMoved, true)) {
				continue;
			}
			int before = slot.getItem().getCount();
			super.clicked(index, 0, ContainerInput.QUICK_MOVE, player);
			if (slot.getItem().getCount() == before) {
				break;
			}
			moved = true;
		}
		return moved;
	}

	private static final class CargoSlot extends Slot {
		private final boolean shown;

		CargoSlot(Container container, int slot, int x, int y, boolean shown) {
			super(container, slot, x, y);
			this.shown = shown;
		}

		@Override
		public boolean isActive() {
			return shown;
		}
	}
}
