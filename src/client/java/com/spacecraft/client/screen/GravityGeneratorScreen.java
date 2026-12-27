package com.spacecraft.client.screen;

import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.logic.SettingsCopyBar;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.menu.GravityGeneratorMenu;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.space.gravity.GravityPullText;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Inventory;

/**
 * Écran du générateur de gravité (P6B_DESIGN §6.4) : état (actif, non alimenté, atténué ou annulé par la gravité naturelle, sans
 * effet hors vaisseau…), puissance demandée, dimensions du champ (en blocs) et intensité réglables par boutons −/+,
 * inclinaison de l'attraction (§22 : 5° par clic, 15° avec Maj, « Redresser » pour revenir à 0°) et sa direction en toutes lettres,
 * marche/arrêt. La boîte du champ et la flèche de l'attraction sont dessinées dans le monde tant que l'écran est ouvert : panneau décalé
 * à gauche, pour les voir bouger. « Copier » et « Coller » ({@link SettingsCopyBar}) en bas, leur bandeau à la place de l'état et de la
 * puissance.
 */
public class GravityGeneratorScreen extends SEScreen<GravityGeneratorMenu> implements SettingsCopyBar.Host {
	public static final int WIDTH = 200;
	public static final int HEIGHT = 196;
	/** Écart entre le bord droit du panneau et le milieu de l'écran, où se trouve le générateur. */
	private static final int CENTER_GAP = 72;
	private static final int ROW_Y = 45;
	private static final int ROW = 14;
	/** Les deux lignes d'inclinaison, sous un petit écart. */
	private static final int TILT_Y = ROW_Y + 4 * ROW + 4;
	private static final int PULL_Y = TILT_Y + 2 * ROW + 3;
	private static final int MINUS_X = 116;
	private static final int PLUS_X = 178;
	private static final int STEP_SIZE = 14;
	private static final int STEP_HEIGHT = 12;
	private static final int TOGGLE_Y = 160;
	private static final int TOGGLE_X = 8;
	private static final int TOGGLE_WIDTH = 104;
	private static final int TOGGLE_HEIGHT = 14;
	private static final int STRAIGHTEN_X = TOGGLE_X + TOGGLE_WIDTH + 6;
	private static final int STRAIGHTEN_WIDTH = WIDTH - 8 - STRAIGHTEN_X;
	private static final String[] ROWS = {"size_x", "size_y", "size_z", "strength", "tilt_forward", "tilt_side"};
	/** Première ligne d'inclinaison dans {@link #ROWS}. */
	private static final int TILT_ROW = 4;

	private final SettingsCopyBar settings;

	public GravityGeneratorScreen(GravityGeneratorMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, WIDTH, HEIGHT);
		settings = new SettingsCopyBar(menu.containerId, WIDTH - 8 - SettingsCopyBar.WIDTH, TOGGLE_Y + TOGGLE_HEIGHT + 4,
			new SettingsCopyBar.NoticeArea(4, 17, WIDTH - 8, 2));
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
	protected void init() {
		super.init();
		leftPos = Math.max(4, width / 2 - CENTER_GAP - WIDTH);
	}

	private static int rowY(int row) {
		return row < TILT_ROW ? ROW_Y + row * ROW : TILT_Y + (row - TILT_ROW) * ROW;
	}

	@Override
	protected int inventoryLabelY() {
		return HEIGHT;
	}

	@Override
	protected boolean hasPlayerInventory() {
		return false;
	}

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		for (int row = 0; row < ROWS.length; row++) {
			int y = rowY(row);
			button(graphics, MINUS_X, y, STEP_SIZE, STEP_HEIGHT, mouseX, mouseY, false);
			button(graphics, PLUS_X, y, STEP_SIZE, STEP_HEIGHT, mouseX, mouseY, false);
			if (row >= TILT_ROW && (inArea(MINUS_X, y, STEP_SIZE, STEP_HEIGHT, mouseX, mouseY) || inArea(PLUS_X, y, STEP_SIZE, STEP_HEIGHT, mouseX, mouseY))) {
				graphics.setTooltipForNextFrame(font, Component.translatable("gui.spacecraft.gravity.tilt_steps", GravityGeneratorBlockEntity.TILT_STEP,
					GravityGeneratorBlockEntity.TILT_BIG_STEP), mouseX, mouseY);
			}
		}
		button(graphics, STRAIGHTEN_X, TOGGLE_Y, STRAIGHTEN_WIDTH, TOGGLE_HEIGHT, mouseX, mouseY, false);
		button(graphics, TOGGLE_X, TOGGLE_Y, TOGGLE_WIDTH, TOGGLE_HEIGHT, mouseX, mouseY, menu.status() == GravityGeneratorBlockEntity.Status.ACTIVE);
		settings.extract(graphics, font, leftPos, topPos, mouseX, mouseY);
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		super.extractLabels(graphics, mouseX, mouseY);
		GravityGeneratorBlockEntity.Status status = menu.status();
		int statusColor = switch (status) {
			case ACTIVE -> GOOD;
			case ATTENUATED, NO_EFFECT_OUTSIDE_SHIP, PARTIAL_OUTSIDE_SHIP, PARTIAL_ATTENUATED, CANCELLED -> AMBER;
			case OFF -> TEXT_DIM;
			default -> BAD;
		};
		if (!settings.showsNotice()) {
			MutableComponent state = Component.translatable("gui.spacecraft.gravity.status." + status.name().toLowerCase(Locale.ROOT));
			if (status == GravityGeneratorBlockEntity.Status.PARTIAL_OUTSIDE_SHIP || status == GravityGeneratorBlockEntity.Status.PARTIAL_ATTENUATED) {
				state.append(String.format(Locale.ROOT, " (%d %%)", menu.sharePercent()));
			}
			graphics.text(font, state, 8, 19, statusColor, false);
			graphics.text(font, Component.translatable("gui.spacecraft.gravity.power", PowerFormat.megawatts(menu.demandMW())), 8, 31, TEXT_DIM, false);
		}
		String[] values = {
			blocks(menu.halfX()), blocks(menu.halfY()), blocks(menu.halfZ()), String.format(Locale.ROOT, "%.2f g", menu.strength()),
			degrees(menu.pull().forwardTilt()), degrees(menu.pull().sideTilt())
		};
		for (int row = 0; row < ROWS.length; row++) {
			int y = rowY(row);
			graphics.text(font, Component.translatable("gui.spacecraft.gravity." + ROWS[row]), 8, y + 2, TEXT, false);
			int center = (MINUS_X + STEP_SIZE + PLUS_X) / 2;
			graphics.text(font, values[row], center - font.width(values[row]) / 2, y + 2, AMBER, false);
			buttonLabel(graphics, Component.literal("−"), MINUS_X, y, STEP_SIZE, STEP_HEIGHT, TEXT);
			buttonLabel(graphics, Component.literal("+"), PLUS_X, y, STEP_SIZE, STEP_HEIGHT, TEXT);
		}
		int line = PULL_Y;
		for (FormattedCharSequence part : font.split(GravityPullText.of(menu.pull(), menu.strength()), WIDTH - 16)) {
			graphics.text(font, part, 8, line, GOOD, false);
			line += font.lineHeight + 1;
		}
		buttonLabel(graphics, Component.translatable(status == GravityGeneratorBlockEntity.Status.OFF ? "gui.spacecraft.gravity.turn_on"
			: "gui.spacecraft.gravity.turn_off"), TOGGLE_X, TOGGLE_Y, TOGGLE_WIDTH, TOGGLE_HEIGHT, TEXT);
		boolean tilted = menu.pull().forwardTilt() != 0 || menu.pull().sideTilt() != 0;
		buttonLabel(graphics, Component.translatable("gui.spacecraft.gravity.straighten"), STRAIGHTEN_X, TOGGLE_Y, STRAIGHTEN_WIDTH, TOGGLE_HEIGHT,
			tilted ? TEXT : TEXT_DIM);
	}

	private static String degrees(int tilt) {
		return (tilt < 0 ? "−" : "") + Math.abs(tilt) + "°";
	}

	/** Côté complet du champ (2 × demi-côté + 1), en blocs. */
	private static String blocks(int half) {
		return (2 * half + 1) + " m";
	}

	/** Boutons (identifiants du menu) : 1 à 6 demi-côtés −/+, 7 et 8 intensité −/+, 9 à 12 inclinaisons −/+ (Maj : 13 à 16), 0 marche/arrêt. */
	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (settings.mouseClicked(event, op -> null)) {
			return true;
		}
		for (int row = 0; row < ROWS.length; row++) {
			int y = rowY(row);
			int minus = 1 + row * 2 + (row >= TILT_ROW && event.hasShiftDown() ? GravityGeneratorMenu.BUTTON_TILT_BIG : 0);
			if (pressMenuButton(event, MINUS_X, y, STEP_SIZE, STEP_HEIGHT, minus) || pressMenuButton(event, PLUS_X, y, STEP_SIZE, STEP_HEIGHT, minus + 1)) {
				return true;
			}
		}
		if (pressMenuButton(event, STRAIGHTEN_X, TOGGLE_Y, STRAIGHTEN_WIDTH, TOGGLE_HEIGHT, GravityGeneratorMenu.BUTTON_STRAIGHTEN)) {
			return true;
		}
		return pressMenuButton(event, TOGGLE_X, TOGGLE_Y, TOGGLE_WIDTH, TOGGLE_HEIGHT, GravityGeneratorMenu.BUTTON_TOGGLE) || super.mouseClicked(event, doubleClick);
	}
}
