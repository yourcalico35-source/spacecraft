package com.spacecraft.client.remote;

import com.spacecraft.client.hud.GpsHudElement;
import com.spacecraft.client.hud.HudPalette;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.LogicButton;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.network.payload.CameraListPayload;
import com.spacecraft.network.payload.RemoteListPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.jspecify.annotations.Nullable;

/**
 * Écran des commandes à distance (REMOTE_CONTROL_DESIGN, lot 4, étape 6), ouvert par K sans siège ni bloc visé, ou par le bouton
 * « Commandes à distance » du terminal : les drones joignables que le serveur liste ({@code RemoteCandidates}), triés par distance.
 * Chaque ligne donne le nom du drone (et celui de sa commande à distance s'il est chargé), la distance et la portée de l'antenne qui
 * relie le corps, une barre de signal (1 − distance / portée) et l'état (« chargé », « hors zone ») ; son bouton prend les
 * commandes ({@code TAKE}, drone chargé) ou lie le drone ({@code JOIN}, hors zone : le serveur le prépare puis prend la main). Les
 * refus du serveur s'affichent sous la liste ; la session ouverte ferme l'écran. Liste demandée à l'ouverture puis toutes les
 * {@value #REFRESH_MILLIS} ms. Deux onglets : « Drones », et « Caméras » (lot 6B, {@link CameraListTab} : caméras locales et liées par
 * antenne, ouvert aussi par le bouton « Caméras » du terminal). Style {@link LogicUi}. Aucun inventaire à distance : l'écran ne
 * montre ni ne déplace rien du drone ni de l'autre construction.
 */
public final class RemoteControlListScreen extends Screen {
	/** Délai entre deux demandes de liste (le serveur en accepte une par seconde). */
	static final long REFRESH_MILLIS = 2000L;
	private static final int WIDTH = 300;
	private static final int PAD = 8;
	private static final int TABS_Y = 17;
	private static final int LIST_Y = 35;
	private static final int ROW = 24;
	private static final int ROWS = 5;
	private static final int LIST_W = WIDTH - 2 * PAD - 4;
	private static final int ACTION_W = 104;
	private static final int ACTION_H = 12;
	private static final int BUTTON_H = 12;
	private static final int STATUS_Y = LIST_Y + ROWS * ROW + 6;
	private static final int BOX_HEIGHT = STATUS_Y + 12 + BUTTON_H + 10;
	/** Largeur minimale de la barre de signal d'une ligne (elle va jusqu'à l'état). */
	private static final int SIGNAL_MIN_W = 24;

	/** Onglets de l'écran. */
	public enum Tab {
		DRONES,
		CAMERAS
	}

	private final List<LogicButton> actions = new ArrayList<>();
	private final CameraListTab cameras = new CameraListTab();
	private Tab tab;
	private @Nullable LogicButton release;
	private List<RemoteListPayload.Line> lines = List.of();
	private boolean received;
	private int scroll;
	private long lastRequest = Long.MIN_VALUE;
	/** Message de la dernière action (refus, liaison), ou null : état de la liste. */
	private @Nullable Component status;
	private int statusColor = LogicUi.TEXT_DIM;
	private int left;
	private int top;

	/** Le serveur ne sait pas recevoir les demandes : la liste ne viendra jamais (revue du lot 4). */
	private boolean unsupported;

	/**
	 * Écran vide jusqu'à la première liste demandée à l'ouverture (revue du lot 4) : la dernière reçue, d'une ouverture précédente,
	 * peut montrer des drones partis ou hors de portée.
	 */
	public RemoteControlListScreen() {
		this(Tab.DRONES);
	}

	/** Écran ouvert sur l'onglet {@code tab} (« Caméras » : bouton du terminal, lot 6B). */
	public RemoteControlListScreen(Tab tab) {
		super(Component.translatable("gui.spacecraft.remote.title"));
		this.tab = tab;
	}

	/** Onglet montré. */
	public Tab tab() {
		return tab;
	}

	/** Passe à l'onglet {@code next} (liste demandée tout de suite, message effacé). */
	public void setTab(Tab next) {
		if (next == tab) {
			return;
		}
		tab = next;
		scroll = 0;
		status = null;
		cameras.requestNow();
		rebuildWidgets();
	}

	@Override
	protected void init() {
		left = (width - WIDTH) / 2;
		top = (height - BOX_HEIGHT) / 2;
		addRenderableWidget(LogicButton.tab(left + PAD, top + TABS_Y, 90, Component.translatable("gui.spacecraft.remote.tab.drones"),
			tab == Tab.DRONES, b -> setTab(Tab.DRONES)));
		addRenderableWidget(LogicButton.tab(left + PAD + 94, top + TABS_Y, 90, Component.translatable("gui.spacecraft.remote.tab.cameras"),
			tab == Tab.CAMERAS, b -> setTab(Tab.CAMERAS)));
		actions.clear();
		for (int row = 0; row < ROWS; row++) {
			int index = row;
			LogicButton action = LogicButton.button(left + PAD + LIST_W - ACTION_W - 4, top + LIST_Y + row * ROW + (ROW - ACTION_H) / 2, ACTION_W,
				ACTION_H, Component.empty(), b -> choose(scroll + index));
			actions.add(addRenderableWidget(action));
		}
		int buttonY = top + BOX_HEIGHT - 10 - BUTTON_H;
		int half = (WIDTH - 2 * PAD - 6) / 2;
		release = addRenderableWidget(LogicButton.button(left + PAD, buttonY, half, BUTTON_H, Component.translatable("gui.spacecraft.remote.release"),
			b -> ClientRemoteView.release()));
		addRenderableWidget(LogicButton.button(left + PAD + half + 6, buttonY, WIDTH - 2 * PAD - half - 6, BUTTON_H,
			Component.translatable("gui.spacecraft.remote.close"), b -> onClose()));
		refreshButtons();
		requestIfDue();
	}

	@Override
	public void tick() {
		requestIfDue();
		refreshButtons();
	}

	private void requestIfDue() {
		if (tab == Tab.CAMERAS) {
			cameras.requestIfDue();
			return;
		}
		long now = System.currentTimeMillis();
		if (lastRequest == Long.MIN_VALUE || now - lastRequest >= REFRESH_MILLIS) {
			if (ClientRemoteNetworking.requestList()) {
				lastRequest = now;
				unsupported = false;
			} else {
				unsupported = true;
			}
		}
	}

	/** Liste reçue du serveur. */
	void onList(RemoteListPayload payload) {
		lines = payload.lines();
		received = true;
		scroll = Mth.clamp(scroll, 0, Math.max(0, size() - ROWS));
		refreshButtons();
	}

	/** Liste des caméras reçue du serveur (lot 6B). */
	void onCameraList(CameraListPayload payload) {
		cameras.onList(payload);
		scroll = Mth.clamp(scroll, 0, Math.max(0, size() - ROWS));
		refreshButtons();
	}

	/** Lignes de l'onglet montré. */
	private int size() {
		return tab == Tab.CAMERAS ? cameras.entries().size() : lines.size();
	}

	/** Message de la commande à distance reçu dans le chat ({@code message.spacecraft.remote.*}). */
	void onMessage(String key, Component message) {
		status = message;
		// Liaison en cours, choix de la commande demandé, commandes déjà en main : des indications, pas des refus (revue du lot 4).
		statusColor = isRefusal(key) ? LogicUi.BAD : key.contains(".join.") || key.endsWith(".already_controlling") ? LogicUi.AMBER
			: LogicUi.TEXT_DIM;
	}

	/**
	 * Le message de clé {@code key} est-il un refus (prise en main refusée, liaison échouée ou impossible ; lot 6B : vue de caméra
	 * refusée, station indisponible) ?
	 */
	static boolean isRefusal(String key) {
		return key.contains(".refused.") || key.endsWith(".join.timeout") || key.endsWith(".join.busy") || key.endsWith(".join.wait")
			|| key.startsWith("message.spacecraft.camera.view.") || key.endsWith(".camera.join.unavailable");
	}

	private void choose(int index) {
		if (tab == Tab.CAMERAS) {
			if (index >= 0 && index < cameras.entries().size()) {
				boolean sent = cameras.choose(index);
				status = Component.translatable(sent ? "gui.spacecraft.remote.status.linking" : "gui.spacecraft.remote.status.unavailable");
				statusColor = sent ? LogicUi.AMBER : LogicUi.BAD;
			}
			return;
		}
		if (index < 0 || index >= lines.size()) {
			return;
		}
		RemoteListPayload.Line line = lines.get(index);
		boolean sent = line.loaded() ? ClientRemoteNetworking.take(line.shipId(), line.control()) : ClientRemoteNetworking.join(line.ship());
		if (sent) {
			ClientRemoteView.hintName(line.loaded() ? line.shipId() : -1, line.shipName());
		}
		status = Component.translatable(sent ? "gui.spacecraft.remote.status.linking" : "gui.spacecraft.remote.status.unavailable");
		statusColor = sent ? LogicUi.AMBER : LogicUi.BAD;
	}

	private void refreshButtons() {
		for (int row = 0; row < actions.size(); row++) {
			LogicButton action = actions.get(row);
			int index = scroll + row;
			action.visible = index < size();
			if (action.visible) {
				action.setMessage(tab == Tab.CAMERAS ? CameraListTab.action(cameras.entries().get(index))
					: Component.translatable(lines.get(index).loaded() ? "gui.spacecraft.remote.take" : "gui.spacecraft.remote.join"));
			}
		}
		if (release != null) {
			release.visible = ClientRemoteView.hasSession();
		}
	}

	/** Bouton d'action de la ligne visible {@code row} (tests), ou null s'il n'y a pas de ligne. */
	public @Nullable LogicButton actionButton(int row) {
		return row >= 0 && row < actions.size() && actions.get(row).visible ? actions.get(row) : null;
	}

	/** Lignes montrées (tests). */
	public List<RemoteListPayload.Line> lines() {
		return lines;
	}

	/** Caméras montrées par l'onglet « Caméras » (tests). */
	public List<CameraListPayload.Entry> cameraEntries() {
		return cameras.entries();
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractBackground(graphics, mouseX, mouseY, partialTick);
		LogicUi.panel(graphics, left, top, WIDTH, BOX_HEIGHT);
		LogicUi.header(graphics, left, top, WIDTH);
		graphics.text(font, LogicUi.trim(font, title.getString(), WIDTH - 2 * PAD), left + PAD, top + 6, LogicUi.AMBER, false);
		graphics.fill(left + PAD, top + TABS_Y + LogicUi.TAB_HEIGHT, left + WIDTH - PAD, top + TABS_Y + LogicUi.TAB_HEIGHT + 1, LogicUi.AMBER_DIM);
		int listX = left + PAD;
		int listY = top + LIST_Y;
		LogicUi.well(graphics, listX, listY, LIST_W, ROWS * ROW);
		for (int row = 0; row < ROWS && scroll + row < size(); row++) {
			int y = listY + row * ROW;
			boolean hovered = LogicUi.inside(listX, y, LIST_W, ROW, mouseX, mouseY);
			if (hovered || row % 2 == 1) {
				graphics.fill(listX, y, listX + LIST_W, y + ROW, hovered ? LogicUi.ROW_HOVER : LogicUi.ROW_ALT);
			}
			if (tab == Tab.CAMERAS) {
				CameraListTab.extractLine(graphics, font, cameras.entries().get(scroll + row), listX + 4, y, LIST_W - ACTION_W - 16, SIGNAL_MIN_W);
			} else {
				extractLine(graphics, lines.get(scroll + row), listX + 4, y);
			}
		}
		LogicUi.scrollbar(graphics, listX + LIST_W + 2, listY, ROWS * ROW, scroll, ROWS, size());
		if (tab == Tab.CAMERAS) {
			Component state = status != null ? status : cameras.status();
			graphics.text(font, LogicUi.trim(font, state.getString(), WIDTH - 2 * PAD), left + PAD, top + STATUS_Y, status != null ? statusColor
				: cameras.failed() ? LogicUi.BAD : LogicUi.TEXT_DIM, false);
			return;
		}
		// Serveur sans commande à distance (revue du lot 4) : dit clairement, plutôt qu'une recherche sans fin.
		boolean noServer = unsupported && !received;
		Component line = status != null ? status : noServer ? Component.translatable("gui.spacecraft.remote.status.unavailable")
			: Component.translatable(!received && lines.isEmpty() ? "gui.spacecraft.remote.status.searching"
				: lines.isEmpty() ? "gui.spacecraft.remote.status.none" : "gui.spacecraft.remote.status.count", lines.size());
		graphics.text(font, LogicUi.trim(font, line.getString(), WIDTH - 2 * PAD), left + PAD, top + STATUS_Y, status != null ? statusColor
			: noServer ? LogicUi.BAD : LogicUi.TEXT_DIM, false);
	}

	/** Une ligne : nom (et commande) et état à droite ; dessous, distance sur portée et barre de signal. */
	private void extractLine(GuiGraphicsExtractor graphics, RemoteListPayload.Line line, int x, int y) {
		int textWidth = LIST_W - ACTION_W - 16;
		Component state = Component.translatable(line.loaded() ? "gui.spacecraft.remote.state.loaded" : "gui.spacecraft.remote.state.far");
		int stateWidth = font.width(state);
		graphics.text(font, state, x + textWidth - stateWidth, y + 3, line.loaded() ? LogicUi.GOOD : LogicUi.AMBER, false);
		String name = line.shipName().isEmpty() ? ModEntities.SHIP.getDescription().getString() : line.shipName();
		if (line.loaded()) {
			String control = line.controlName().isEmpty() ? ModBlocks.REMOTE_CONTROL.getName().getString() : line.controlName();
			name = name + " — " + control;
		}
		graphics.text(font, LogicUi.trim(font, name, textWidth - stateWidth - 6), x, y + 3, LogicUi.TEXT, false);
		double signal = line.range() > 0 ? 1.0 - (double) line.distance() / line.range() : 0.0;
		int color = signal > 0.2 ? LogicUi.AMBER : LogicUi.BAD;
		String distance = GpsHudElement.formatDistance(line.distance()) + " / " + GpsHudElement.formatDistance(line.range());
		graphics.text(font, distance, x, y + 13, LogicUi.TEXT_DIM, false);
		int barX = x + font.width(distance) + 6;
		HudPalette.bar(graphics, barX, y + 15, Math.max(SIGNAL_MIN_W, x + textWidth - barX), signal, color);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (scrollY != 0.0 && size() > ROWS) {
			scroll = Mth.clamp(scroll - (int) Math.signum(scrollY), 0, size() - ROWS);
			refreshButtons();
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		// K referme l'écran qu'il a ouvert.
		if (ModKeyMappings.TERMINAL.matches(event)) {
			onClose();
			return true;
		}
		return super.keyPressed(event);
	}

	/** Fond du jeu assombri sans flou, comme le terminal. */
	@Override
	public boolean isInGameUi() {
		return true;
	}

	/** Le monde continue (le drone vole pendant qu'on choisit). */
	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
