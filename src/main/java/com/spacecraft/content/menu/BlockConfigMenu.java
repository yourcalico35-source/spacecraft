package com.spacecraft.content.menu;

import com.spacecraft.access.AccessRules;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigurableMenu;
import com.spacecraft.logic.terminal.RemoteAccess;
import com.spacecraft.registry.ModMenus;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Menu de l'écran générique de configuration d'un bloc (P9, lot S) : nom, marche/arrêt, groupes et champs du schéma du
 * bloc ({@code Configurable}). Sans emplacement ni donnée vanilla : l'état arrive par {@code BlockScreenStatePayload},
 * les réglages repartent par {@code BlockConfigPayload}. Reste valide sous le seuil critique (on peut renommer un bloc
 * endommagé), tant que le bloc existe et que le joueur est à portée (ou y accède par le terminal de grille, P9 lot 2 :
 * {@link RemoteAccess}).
 *
 * <p>Les écrans propres des blocs logiques (P9, lot 2) en dérivent avec leur type de menu ({@code LogicBlockMenu}) : même
 * payload de réglage, même état d'écran, envoyé dès le premier tick du menu.
 */
public class BlockConfigMenu extends SEMenu implements ConfigurableMenu {
	/** Intervalle de comparaison de l'état (ticks) : un changement venu d'ailleurs (action, autre joueur) est renvoyé. */
	private static final int STATE_INTERVAL = 10;

	private final @Nullable ServerPlayer viewer;
	private @Nullable CompoundTag lastState;
	/** Premier envoi au premier tick du menu (menu ouvert par un {@code MenuProvider}, sans envoi d'ouverture). */
	private int stateCooldown = 1;

	/** Constructeur client. */
	public BlockConfigMenu(int containerId, Inventory inventory) {
		this(containerId, inventory, null);
	}

	public BlockConfigMenu(int containerId, Inventory inventory, @Nullable SEBlockEntity target) {
		this(ModMenus.BLOCK_CONFIG, containerId, inventory, target);
	}

	/**
	 * Menu d'un écran propre (blocs logiques du lot 2), ou de l'écran générique sous un type à soi (commande à distance et caméra,
	 * REMOTE_CONTROL_DESIGN, lot 1) ; {@code target} null côté client.
	 */
	public BlockConfigMenu(MenuType<?> type, int containerId, Inventory inventory, @Nullable SEBlockEntity target) {
		super(type, containerId, inventory, target);
		this.viewer = inventory.player instanceof ServerPlayer player ? player : null;
	}

	/** Serveur : renvoie l'état du bloc s'il a changé depuis le dernier envoi (toutes les {@value #STATE_INTERVAL} ticks). */
	@Override
	public void broadcastChanges() {
		super.broadcastChanges();
		if (viewer != null && blockEntity != null && --stateCooldown <= 0) {
			stateCooldown = STATE_INTERVAL;
			CompoundTag state = BlockConfigService.screenState(blockEntity);
			if (!state.equals(lastState)) {
				BlockConfigService.sendState(viewer, this, state);
			}
		}
	}

	/** Mémorise le dernier état envoyé (comparaison périodique). */
	public void rememberState(CompoundTag state) {
		lastState = state;
	}

	@Override
	public int configContainerId() {
		return containerId;
	}

	@Override
	public @Nullable SEBlockEntity configTarget() {
		return blockEntity;
	}

	@Override
	public boolean stillValid(Player player) {
		if (blockEntity == null) {
			return true;
		}
		if (blockEntity.isRemoved()) {
			return false;
		}
		GridContext context = blockEntity.gridContext();
		// Accès revu à chaque tick (docs/OWNERSHIP.md) : quitter l'équipe du propriétaire ferme l'écran.
		return context != null && (context.canInteract(player, blockEntity.gridPos()) || RemoteAccess.allows(player, blockEntity))
			&& AccessRules.mayAccess(player, context, blockEntity);
	}

	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		return ItemStack.EMPTY;
	}
}
