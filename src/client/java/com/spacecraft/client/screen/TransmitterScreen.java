package com.spacecraft.client.screen;

import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.logic.SettingsCopyBar;
import com.spacecraft.content.menu.TransmitterMenu;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.network.payload.BlockSettingsPayload;
import com.spacecraft.network.payload.TransmitterConfigPayload;
import com.spacecraft.registry.SESound;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import org.jspecify.annotations.Nullable;

/**
 * Écran d'un émetteur GPS (P6B_DESIGN §7) : nom (celui du vaisseau à bord), portée réglable par pas de 50 m (×10 avec
 * Maj), marche/arrêt, état et puissance demandée. Les réglages partent par {@link TransmitterConfigPayload} : le nom au
 * bouton « Appliquer » ou à Entrée, la portée et la marche aussitôt. « Copier » et « Coller » ({@link SettingsCopyBar}) en bas, leur
 * bandeau à la place de l'état et du libellé du nom.
 */
public class TransmitterScreen extends SEScreen<TransmitterMenu> implements SettingsCopyBar.Host {
	private static final int WIDTH = 176;
	private static final int HEIGHT = 128;
	private static final int NAME_Y = 41;
	private static final int RANGE_Y = 60;
	private static final int MINUS_X = 92;
	private static final int PLUS_X = 154;
	private static final int STEP_SIZE = 14;
	private static final int STEP_HEIGHT = 12;
	private static final int BUTTON_Y = 90;
	private static final int BUTTON_WIDTH = 78;
	private static final int BUTTON_HEIGHT = 14;
	private static final int TOGGLE_X = 8;
	private static final int APPLY_X = WIDTH - 8 - BUTTON_WIDTH;

	private final SettingsCopyBar settings;
	private EditBox name;
	/** Portée demandée en attendant la confirmation du serveur (−1 : celle du menu). */
	private int pendingRange = -1;

	public TransmitterScreen(TransmitterMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, WIDTH, HEIGHT);
		settings = new SettingsCopyBar(menu.containerId, WIDTH - 8 - SettingsCopyBar.WIDTH, BUTTON_Y + BUTTON_HEIGHT + 4,
			new SettingsCopyBar.NoticeArea(4, 17, WIDTH - 8, 2));
	}

	@Override
	protected void init() {
		super.init();
		name = new EditBox(font, leftPos + 8, topPos + NAME_Y, WIDTH - 16, 13, Component.translatable("gui.spacecraft.transmitter.name"));
		name.setMaxLength(GpsNames.MAX_LENGTH);
		name.setValue(menu.opening().name());
		addRenderableWidget(name);
	}

	@Override
	protected void setInitialFocus() {
		setInitialFocus(name);
	}

	@Override
	public SettingsCopyBar settingsCopy() {
		return settings;
	}

	@Override
	public int stateContainerId() {
		return menu.containerId;
	}

	@Override
	public void removed() {
		super.removed();
		ClientBlockScreens.forget(menu.containerId);
	}

	@Override
	protected int inventoryLabelY() {
		return HEIGHT;
	}

	@Override
	protected boolean hasPlayerInventory() {
		return false;
	}

	private int range() {
		if (pendingRange >= 0 && pendingRange == menu.range()) {
			pendingRange = -1;
		}
		return pendingRange >= 0 ? pendingRange : menu.range();
	}

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		button(graphics, MINUS_X, RANGE_Y, STEP_SIZE, STEP_HEIGHT, mouseX, mouseY, false);
		button(graphics, PLUS_X, RANGE_Y, STEP_SIZE, STEP_HEIGHT, mouseX, mouseY, false);
		button(graphics, TOGGLE_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, menu.active());
		button(graphics, APPLY_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, false);
		settings.extract(graphics, font, leftPos, topPos, mouseX, mouseY);
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		super.extractLabels(graphics, mouseX, mouseY);
		Component status;
		int color;
		if (!menu.enabled()) {
			status = Component.translatable("gui.spacecraft.transmitter.off");
			color = TEXT_DIM;
		} else if (menu.active()) {
			status = Component.translatable("gui.spacecraft.transmitter.active");
			color = GOOD;
		} else {
			status = Component.translatable("gui.spacecraft.transmitter.unpowered");
			color = BAD;
		}
		if (!settings.showsNotice()) {
			graphics.text(font, status, 8, 19, color, false);
			graphics.text(font, Component.translatable(menu.opening().onShip() ? "gui.spacecraft.transmitter.ship_name" : "gui.spacecraft.transmitter.name"),
				8, 31, TEXT_DIM, false);
		}
		graphics.text(font, Component.translatable("gui.spacecraft.transmitter.range"), 8, RANGE_Y + 2, TEXT, false);
		String value = range() + " m";
		int center = (MINUS_X + STEP_SIZE + PLUS_X) / 2;
		graphics.text(font, value, center - font.width(value) / 2, RANGE_Y + 2, AMBER, false);
		buttonLabel(graphics, Component.literal("−"), MINUS_X, RANGE_Y, STEP_SIZE, STEP_HEIGHT, TEXT);
		buttonLabel(graphics, Component.literal("+"), PLUS_X, RANGE_Y, STEP_SIZE, STEP_HEIGHT, TEXT);
		graphics.text(font, Component.translatable("gui.spacecraft.transmitter.power", PowerFormat.megawatts(menu.demandMW())), 8, 76, TEXT_DIM, false);
		buttonLabel(graphics, Component.translatable(menu.enabled() ? "gui.spacecraft.transmitter.turn_off" : "gui.spacecraft.transmitter.turn_on"),
			TOGGLE_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, TEXT);
		buttonLabel(graphics, Component.translatable("gui.spacecraft.transmitter.apply"), APPLY_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, TEXT);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (settings.mouseClicked(event, this::beforeCopy)) {
			return true;
		}
		if (event.button() == 0) {
			int step = BlockDefinitions.TRANSMITTER_RANGE_STEP * (event.hasShiftDown() ? 10 : 1);
			if (inArea(MINUS_X, RANGE_Y, STEP_SIZE, STEP_HEIGHT, event.x(), event.y())) {
				return send(menu.opening().kind().clampRange(range() - step), menu.enabled());
			}
			if (inArea(PLUS_X, RANGE_Y, STEP_SIZE, STEP_HEIGHT, event.x(), event.y())) {
				return send(menu.opening().kind().clampRange(range() + step), menu.enabled());
			}
			if (inArea(TOGGLE_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, event.x(), event.y())) {
				return send(range(), !menu.enabled());
			}
			if (inArea(APPLY_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, event.x(), event.y())) {
				return send(range(), menu.enabled());
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	/** « Coller » : la portée affichée est de nouveau celle du serveur, pas la dernière demandée ici. */
	private @Nullable Component beforeCopy(BlockSettingsPayload.Op op) {
		pendingRange = -1;
		return null;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.isEscape()) {
			onClose();
			return true;
		}
		if (name.isFocused() && event.isConfirmation()) {
			return send(range(), menu.enabled());
		}
		return name.keyPressed(event) || name.canConsumeInput() || super.keyPressed(event);
	}

	/** Envoie les réglages (nom de la saisie, portée, marche) ; le serveur valide et borne. */
	private boolean send(int range, boolean enabled) {
		pendingRange = range;
		if (minecraft != null) {
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SESound.UI_CLICK.event(), 1.0F));
		}
		if (ClientPlayNetworking.canSend(TransmitterConfigPayload.TYPE)) {
			ClientPlayNetworking.send(new TransmitterConfigPayload(menu.containerId, name.getValue(), range, enabled));
		}
		return true;
	}
}
