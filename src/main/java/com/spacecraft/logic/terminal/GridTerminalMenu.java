package com.spacecraft.logic.terminal;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionListMenu;
import com.spacecraft.registry.ModMenus;
import com.spacecraft.seat.SeatSession;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Menu du terminal de grille (P9_DESIGN §6.8), sans emplacement : le contenu de la construction part toutes les 10 ticks
 * par {@code GridTerminalPayload} ({@link ConstructView}), les modifications reviennent par {@code TerminalEditPayload} (un
 * bloc), {@code TerminalGroupsPayload}, {@code TerminalPowerPayload} et {@code TerminalActionPayload} (un groupe, une limite de
 * puissance ou une action pour plusieurs blocs choisis ; {@link TerminalService}) ; l'énergie de la
 * construction la suit, par {@code TerminalUsagePayload} (2026-12-22). Valide tant que
 * son ancre l'est ({@link TerminalAnchor} : bloc visé à portée, ou joueur assis au même siège de commande). Ouvert assis, il
 * porte aussi l'édition de la barre d'outils du siège ({@link ActionListMenu}).
 */
public class GridTerminalMenu extends AbstractContainerMenu implements ActionListMenu {
	private final @Nullable ServerPlayer owner;
	private final @Nullable TerminalAnchor anchor;
	private final ConstructView view = new ConstructView(true);

	/** Constructeur client. */
	public GridTerminalMenu(int containerId, Inventory inventory) {
		this(containerId, inventory, null);
	}

	public GridTerminalMenu(int containerId, Inventory inventory, @Nullable TerminalAnchor anchor) {
		super(ModMenus.GRID_TERMINAL, containerId);
		this.owner = inventory.player instanceof ServerPlayer player ? player : null;
		this.anchor = anchor;
	}

	/** Ancre du terminal (serveur), ou null côté client. */
	public @Nullable TerminalAnchor anchor() {
		return anchor;
	}

	/** Grille de l'ancre : la construction affichée part d'elle (serveur). */
	public @Nullable GridContext source() {
		return owner == null || anchor == null || !(owner.level() instanceof ServerLevel level) ? null : anchor.resolve(level);
	}

	/** Siège de commande du joueur, si le terminal a été ouvert assis et qu'il y est encore (serveur). */
	public @Nullable CockpitBlockEntity seat() {
		if (owner == null || anchor == null || !anchor.seated()) {
			return null;
		}
		SeatSession session = SeatSession.of(owner);
		return anchor.matches(session) ? session.cockpit() : null;
	}

	public ConstructView view() {
		return view;
	}

	@Override
	public void broadcastChanges() {
		super.broadcastChanges();
		GridContext source = source();
		if (owner != null && source != null) {
			view.tick(owner, containerId, source, seat(), anchor != null && source.getBlockEntity(anchor.pos()) instanceof SEBlockEntity block ? block : null);
		}
	}

	@Override
	public boolean stillValid(Player player) {
		if (anchor == null) {
			return true;
		}
		return player instanceof ServerPlayer serverPlayer && anchor.isValid(serverPlayer);
	}

	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		return ItemStack.EMPTY;
	}

	@Override
	public int actionListContainerId() {
		return containerId;
	}

	@Override
	public @Nullable SEBlockEntity actionListTarget() {
		return seat();
	}

	@Override
	public void actionListsChanged() {
		view.refreshSoon();
	}
}
