package com.spacecraft.client.screen;

import com.mojang.blaze3d.platform.InputConstants;
import com.spacecraft.client.mixin.AbstractContainerScreenAccessor;
import com.spacecraft.content.menu.LargeCargoMenu;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;

/**
 * Écran du grand conteneur : six rangées visibles sur {@value LargeCargoMenu#ROWS}, à la taille du grand coffre de vanilla. Défilement par
 * la molette (une rangée par cran), la barre (clic ou glisser) et les touches : flèches haut et bas, page précédente et suivante (six
 * rangées), début et fin. Il est bloqué pendant un glisser d'objets : les emplacements choisis ne doivent pas changer de place.
 */
public class LargeCargoScreen extends SEScreen<LargeCargoMenu> {
	/** Barre de défilement (relative au panneau), à droite des rangées. */
	public static final int BAR_X = LargeCargoMenu.SLOTS_X + LargeCargoMenu.COLUMNS * 18 + 3;
	public static final int BAR_Y = LargeCargoMenu.SLOTS_Y - 1;
	public static final int BAR_WIDTH = 9;
	public static final int BAR_HEIGHT = LargeCargoMenu.VISIBLE_ROWS * 18;
	private static final int THUMB_HEIGHT = 14;
	private boolean draggingBar;
	/** Relâchement d'un Maj + double-clic en cours : vanilla y enchaîne un Maj-clic par pile de la même sorte. */
	private boolean sweeping;
	private boolean swept;

	public LargeCargoScreen(LargeCargoMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, LargeCargoMenu.WIDTH, LargeCargoMenu.HEIGHT);
	}

	@Override
	protected int inventoryLabelY() {
		return LargeCargoMenu.INVENTORY_Y - 11;
	}

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		int x = leftPos + BAR_X;
		int y = topPos + BAR_Y;
		graphics.fill(x - 1, y - 1, x + BAR_WIDTH + 1, y + BAR_HEIGHT + 1, SLOT_EDGE);
		graphics.fill(x, y, x + BAR_WIDTH, y + BAR_HEIGHT, TRACK);
		int thumb = y + (BAR_HEIGHT - THUMB_HEIGHT) * menu.firstRow() / LargeCargoMenu.MAX_FIRST_ROW;
		boolean lit = draggingBar || inArea(BAR_X, BAR_Y, BAR_WIDTH, BAR_HEIGHT, mouseX, mouseY);
		graphics.fill(x, thumb, x + BAR_WIDTH, thumb + THUMB_HEIGHT, lit ? AMBER : AMBER_DIM);
	}

	// --- Défilement -------------------------------------------------------------------------------------------------

	/** Montre les rangées à partir de {@code row}, sauf pendant un glisser d'objets ; vrai si la fenêtre a bougé. */
	private boolean scrollTo(int row) {
		return !isQuickCrafting && menu.scrollTo(row);
	}

	/** Place la poignée de la barre sous la souris. */
	private void scrollToMouse(double mouseY) {
		double ratio = (mouseY - topPos - BAR_Y - THUMB_HEIGHT / 2.0) / (BAR_HEIGHT - THUMB_HEIGHT);
		scrollTo((int) Math.round(ratio * LargeCargoMenu.MAX_FIRST_ROW));
	}

	/** La molette va d'abord à l'objet survolé (sac : choix de l'objet à sortir), puis aux rangées. */
	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
			return true;
		}
		if (scrollY == 0.0) {
			return false;
		}
		scrollTo(menu.firstRow() - (int) Math.signum(scrollY));
		return true;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		int row = switch (event.key()) {
			case InputConstants.KEY_UP -> menu.firstRow() - 1;
			case InputConstants.KEY_DOWN -> menu.firstRow() + 1;
			case InputConstants.KEY_PAGEUP -> menu.firstRow() - LargeCargoMenu.VISIBLE_ROWS;
			case InputConstants.KEY_PAGEDOWN -> menu.firstRow() + LargeCargoMenu.VISIBLE_ROWS;
			case InputConstants.KEY_HOME -> 0;
			case InputConstants.KEY_END -> LargeCargoMenu.MAX_FIRST_ROW;
			default -> Integer.MIN_VALUE;
		};
		if (row == Integer.MIN_VALUE) {
			return super.keyPressed(event);
		}
		scrollTo(row);
		return true;
	}

	// --- Souris -----------------------------------------------------------------------------------------------------

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (event.button() == 0 && !isQuickCrafting && inArea(BAR_X, BAR_Y, BAR_WIDTH, BAR_HEIGHT, event.x(), event.y())) {
			draggingBar = true;
			scrollToMouse(event.y());
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (draggingBar) {
			scrollToMouse(event.y());
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (draggingBar && event.button() == 0) {
			draggingBar = false;
			return true;
		}
		sweeping = event.button() == 0 && event.hasShiftDown() && ((AbstractContainerScreenAccessor) this).spacecraft$doubleclick();
		swept = false;
		try {
			return super.mouseReleased(event);
		} finally {
			sweeping = false;
		}
	}

	/** Maj + double-clic : une seule demande au serveur à la place d'un Maj-clic par pile ({@link LargeCargoMenu#clickMenuButton}). */
	@Override
	protected void slotClicked(Slot slot, int slotId, int buttonNum, ContainerInput input) {
		if (!sweeping || input != ContainerInput.QUICK_MOVE || slot == null) {
			super.slotClicked(slot, slotId, buttonNum, input);
			return;
		}
		if (!swept && minecraft.gameMode != null) {
			swept = true;
			minecraft.gameMode.handleInventoryButtonClick(menu.containerId, slot.index);
		}
	}
}
