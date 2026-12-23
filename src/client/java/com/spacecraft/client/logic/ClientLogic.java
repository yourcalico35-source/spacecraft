package com.spacecraft.client.logic;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.construction.ConstructionClient;
import com.spacecraft.client.hud.ModHud;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.remote.RemoteControlListScreen;
import com.spacecraft.client.remote.RemoteControlScreen;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.network.payload.ButtonLabelsPayload;
import com.spacecraft.network.payload.TerminalOpenPayload;
import com.spacecraft.registry.ModMenus;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.MenuScreens;

/**
 * Client de la logique (P9, lot 2) : écrans des blocs logiques et du terminal, contenu de la construction, barre d'outils
 * des postes (HUD à la place de la barre vanilla, sans mixin), bouton visé d'un panneau de boutons (sous le réticule,
 * {@link ButtonPanelHud}), et touche K du terminal : assis, le terminal du vaisseau du poste (avec l'onglet « Barre
 * d'outils ») ; en session distante, celui du drone ; sinon, celui de la grille du bloc visé, et sans bloc visé, l'écran des
 * commandes à distance ({@link RemoteControlListScreen}).
 */
public final class ClientLogic {
	private ClientLogic() {
	}

	public static void initialize() {
		MenuScreens.register(ModMenus.TIMER, TimerScreen::new);
		MenuScreens.register(ModMenus.SENSOR, SensorScreen::new);
		MenuScreens.register(ModMenus.EVENT_CONTROLLER, EventControllerScreen::new);
		MenuScreens.register(ModMenus.BUTTON_PANEL, ButtonPanelScreen::new);
		// Commande à distance (REMOTE_CONTROL_DESIGN, lot 5 : pilote automatique) ; caméra (lot 6) : charge, dernier balayage, verrou.
		MenuScreens.register(ModMenus.REMOTE_CONTROL, RemoteControlScreen::new);
		MenuScreens.register(ModMenus.CAMERA, CameraScreen::new);
		MenuScreens.register(ModMenus.GRID_TERMINAL, TerminalScreen::new);
		ClientTerminal.register();
		ClientToolbar.register();
		HudElementRegistry.replaceElement(VanillaHudElements.HOTBAR, ToolbarHud::new);
		HudElementRegistry.attachElementAfter(VanillaHudElements.CROSSHAIR, SpaceCraft.id("button_panel"), ModHud.gated(new ButtonPanelHud()));
		ClientPlayNetworking.registerGlobalReceiver(ButtonLabelsPayload.TYPE, (payload, context) -> ButtonPanelHud.accept(payload));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ButtonPanelHud::reset));
		ClientTickEvents.END_CLIENT_TICK.register(ClientLogic::tick);
	}

	private static void tick(Minecraft minecraft) {
		ButtonPanelHud.tick(minecraft);
		ClientToolbar.tick();
		while (ModKeyMappings.TERMINAL.consumeClick()) {
			if (minecraft.gui.screen() == null && minecraft.player != null) {
				openTerminal(minecraft);
			}
		}
	}

	/**
	 * Demande l'ouverture du terminal (vérifiée par le serveur). Sans poste, sans session et sans bloc visé : l'écran des commandes à
	 * distance (REMOTE_CONTROL_DESIGN, lot 4, étape 6), qui demande la liste des drones joignables. Le siège passager ne commande
	 * rien : au sol, la touche fait comme à pied ; à bord, où l'on ne vise aucun bloc depuis un siège, c'est toujours cet écran.
	 */
	public static void openTerminal(Minecraft minecraft) {
		ToolTarget target = ToolTarget.NONE;
		// Assis à un siège de commande (vaisseau ou grille du monde) : le terminal de sa grille, avec sa barre d'outils. En session
		// distante (lot 4) : celui du drone, depuis sa commande à distance (le serveur le sait : SeatSession).
		if (!ClientSeat.isAtControls() && !ClientRemoteView.hasSession()) {
			ConstructionClient.Aim aim = PilotView.isPiloting() ? null : ConstructionClient.aim(minecraft);
			if (aim == null) {
				minecraft.gui.setScreen(new RemoteControlListScreen());
				return;
			}
			if (aim.ship() == null) {
				target = new ToolTarget.World(aim.pos(), aim.face(), aim.hit());
			} else {
				double poseTick = aim.ship().getClientExtension() instanceof ClientShipState state ? state.interactionPoseTick() : 0.0;
				target = new ToolTarget.Ship(aim.ship().getId(), Double.isFinite(poseTick) ? poseTick : 0.0, aim.pos(), aim.face(), aim.hit());
			}
		}
		if (ClientPlayNetworking.canSend(TerminalOpenPayload.TYPE)) {
			ClientPlayNetworking.send(new TerminalOpenPayload(target));
		}
	}
}
