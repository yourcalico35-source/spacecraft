package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionListHolder;
import com.spacecraft.logic.ActionListMenu;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.terminal.ConstructView;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MenuType;
import org.jspecify.annotations.Nullable;

/**
 * Menu des écrans propres des blocs logiques (P9_DESIGN §6.2 à §6.5) : celui de la configuration générique
 * ({@link BlockConfigMenu} : réglages par {@code BlockConfigPayload}, état par {@code BlockScreenStatePayload}), plus
 * l'édition des listes d'actions ({@link ActionListMenu}) et le contenu de la construction pour le choix des cibles
 * ({@link ConstructView} : {@code GridTerminalPayload}, toutes les 10 ticks s'il change). Un type de menu par bloc, pour
 * que le client ouvre le bon écran.
 */
public class LogicBlockMenu extends BlockConfigMenu implements ActionListMenu {
	private final @Nullable ServerPlayer owner;
	private final ConstructView view = new ConstructView();

	/** Constructeur client. */
	public LogicBlockMenu(MenuType<?> type, int containerId, Inventory inventory) {
		this(type, containerId, inventory, null);
	}

	public LogicBlockMenu(MenuType<?> type, int containerId, Inventory inventory, @Nullable SEBlockEntity target) {
		super(type, containerId, inventory, target);
		this.owner = inventory.player instanceof ServerPlayer player ? player : null;
	}

	@Override
	public void broadcastChanges() {
		super.broadcastChanges();
		if (owner != null && blockEntity != null) {
			GridContext context = blockEntity.gridContext();
			if (context != null) {
				view.tick(owner, containerId, context, null, blockEntity);
			}
		}
	}

	@Override
	public int actionListContainerId() {
		return containerId;
	}

	@Override
	public @Nullable SEBlockEntity actionListTarget() {
		return blockEntity instanceof ActionListHolder ? blockEntity : null;
	}

	@Override
	public void actionListsChanged() {
		if (owner != null && blockEntity != null) {
			BlockConfigService.broadcastState(owner, blockEntity);
		}
	}
}
