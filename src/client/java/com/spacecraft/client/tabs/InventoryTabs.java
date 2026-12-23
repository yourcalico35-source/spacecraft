package com.spacecraft.client.tabs;

import com.spacecraft.client.gps.GpsScreen;
import com.spacecraft.client.group.GroupScreen;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.mixin.AbstractContainerScreenAccessor;
import java.util.function.ToIntFunction;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import org.jspecify.annotations.Nullable;

/**
 * Onglets de l'inventaire (docs/SOCIAL_DESIGN.md §1) : barre {@link InventoryTabBar} ajoutée à l'inventaire vanilla
 * ({@code ScreenEvents.AFTER_INIT}, classes exactes {@link InventoryScreen} et {@link CreativeModeInventoryScreen} : pas les
 * écrans dérivés d'autres mods), écrans {@link GpsScreen} et {@link GroupScreen}, raccourcis facultatifs (non assignés par
 * défaut). Thread client.
 *
 * <p><b>Changer d'écran depuis l'inventaire</b> ({@link #open}) : comme {@code LocalPlayer#closeContainer} sans
 * {@code setScreen(null)} (qui recentrerait le curseur) — paquet de fermeture du menu au serveur (il range la grille 2 × 2 et
 * l'objet tenu dans l'inventaire, ou les jette s'il est plein, comme à la fermeture vanilla), menu du joueur rendu à
 * l'inventaire, puis l'écran cible. Retour à l'inventaire : {@link ModKeyMappings#openInventory} (même chemin que la touche).
 */
public final class InventoryTabs {
	/** Onglets, dans l'ordre de la barre. */
	public enum Tab {
		INVENTORY("gui.spacecraft.tabs.inventory"),
		GPS("gui.spacecraft.tabs.gps"),
		GROUP("gui.spacecraft.tabs.group");

		private final String key;

		Tab(String key) {
			this.key = key;
		}

		public Component title() {
			return Component.translatable(key);
		}
	}

	/** Nombre affiché en pastille sur un onglet (invitations, points reçus) ; 0 : aucune pastille. */
	private static ToIntFunction<Tab> badges = tab -> 0;

	private InventoryTabs() {
	}

	public static void initialize() {
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
			if (screen.getClass() == InventoryScreen.class || screen.getClass() == CreativeModeInventoryScreen.class) {
				attach((AbstractContainerScreen<?>) screen);
			}
		});
		ClientTickEvents.END_CLIENT_TICK.register(InventoryTabs::tickKeys);
	}

	/** Source des pastilles (groupe, GPS personnels). */
	public static void setBadges(ToIntFunction<Tab> source) {
		badges = source;
	}

	static int badge(Tab tab) {
		return tab == Tab.INVENTORY ? 0 : Math.max(0, badges.applyAsInt(tab));
	}

	/** Infobulle d'un onglet : son nom, et ce qui attend (invitations, points reçus). */
	static Component tooltip(Tab tab) {
		int count = badge(tab);
		if (count <= 0) {
			return tab.title();
		}
		String waiting = tab == Tab.GROUP ? "gui.spacecraft.tabs.group_waiting" : "gui.spacecraft.tabs.gps_waiting";
		return Component.translatable("gui.spacecraft.tabs.with_count", tab.title(), Component.translatable(waiting, count));
	}

	/** Barre ajoutée à un écran d'inventaire, et ses clics pris avant ceux de l'écran (tout bouton). */
	private static void attach(AbstractContainerScreen<?> screen) {
		boolean creative = screen instanceof CreativeModeInventoryScreen;
		AbstractContainerScreenAccessor panel = (AbstractContainerScreenAccessor) screen;
		InventoryTabBar bar = new InventoryTabBar(Tab.INVENTORY, InventoryTabBar.Skin.VANILLA, () -> {
			int centerX = panel.spacecraft$leftPos() + panel.spacecraft$imageWidth() / 2;
			// Créatif : au-dessus de la rangée haute des onglets créatifs (posés à topPos − 28, comme les nôtres).
			return creative ? new InventoryTabBar.Anchor(centerX, panel.spacecraft$topPos() - InventoryTabBar.RISE, false)
				: new InventoryTabBar.Anchor(centerX, panel.spacecraft$topPos(), true);
		});
		Screens.getWidgets(screen).add(bar);
		ScreenEvents.beforeExtract(screen).register((current, graphics, mouseX, mouseY, partialTick) -> bar.newFrame());
		ScreenMouseEvents.allowMouseClick(screen).register((current, event) -> !bar.handleClick(event));
		ScreenMouseEvents.allowMouseRelease(screen).register((current, event) -> !bar.handleRelease(event));
		ScreenMouseEvents.allowMouseDrag(screen).register((current, event, dx, dy) -> !bar.swallowsDrag());
	}

	/** Barre de l'écran courant (tests client), ou null. */
	public static @Nullable InventoryTabBar barOf(@Nullable Screen screen) {
		if (screen == null) {
			return null;
		}
		if (screen instanceof TabbedScreen tabbed) {
			return tabbed.bar();
		}
		for (AbstractWidget widget : Screens.getWidgets(screen)) {
			if (widget instanceof InventoryTabBar bar) {
				return bar;
			}
		}
		return null;
	}

	/**
	 * Ouvre l'onglet {@code tab} : l'inventaire par le chemin de la touche, ou l'écran GPS ou Groupe. Depuis un écran de
	 * conteneur (l'inventaire), le menu est d'abord fermé côté serveur (voir la classe).
	 */
	public static void open(Minecraft minecraft, Tab tab) {
		LocalPlayer player = minecraft.player;
		if (player == null) {
			return;
		}
		if (tab == Tab.INVENTORY) {
			ModKeyMappings.openInventory(minecraft, player);
			return;
		}
		Screen target = tab == Tab.GPS ? new GpsScreen() : new GroupScreen();
		if (minecraft.gui.screen() instanceof AbstractContainerScreen<?>) {
			// LocalPlayer#closeContainer sans setScreen(null) : paquet, menu du joueur rendu, puis l'écran cible (removed()).
			player.connection.send(new ServerboundContainerClosePacket(player.containerMenu.containerId));
			player.containerMenu = player.inventoryMenu;
		}
		minecraft.gui.setScreen(target);
	}

	/** Raccourcis GPS et Groupe (non assignés par défaut) : ouvrent leur écran hors de tout écran. */
	private static void tickKeys(Minecraft minecraft) {
		while (ModKeyMappings.GPS_SCREEN.consumeClick()) {
			if (minecraft.gui.screen() == null && minecraft.player != null) {
				open(minecraft, Tab.GPS);
			}
		}
		while (ModKeyMappings.GROUP_SCREEN.consumeClick()) {
			if (minecraft.gui.screen() == null && minecraft.player != null) {
				open(minecraft, Tab.GROUP);
			}
		}
	}
}
