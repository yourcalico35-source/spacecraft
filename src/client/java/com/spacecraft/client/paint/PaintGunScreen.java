package com.spacecraft.client.paint;

import com.mojang.blaze3d.platform.InputConstants;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.LogicButton;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.sound.UiSounds;
import com.spacecraft.content.item.PaintGunItem;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import com.spacecraft.paint.PaintGunSettings;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.InteractionHand;
import org.joml.Matrix3x2f;
import org.jspecify.annotations.Nullable;

/**
 * Écran du pistolet à peinture (touche B, pistolet en main), d'après l'écran de SC Painter de g0shtj0sh (docs/PAINT_DESIGN.md). On y règle
 * la couleur (carré, bande de teinte, champs HEX, RVB et TSL), la finition, la couleur secondaire et la gomme.
 *
 * <p>Cases enregistrées ({@link PaintPalette}) : un clic prend la couleur, ou range la couleur en cours si la case est vide ; un clic droit y
 * range la couleur en cours ; Maj + clic la vide. X échange les deux couleurs ; Ctrl+C et Ctrl+V copient et collent la couleur. Dans un
 * champ de texte, ces touches gardent leur rôle de saisie, et Entrée en sort.
 *
 * <p>Tout reste local tant que l'écran est ouvert : le réglage part une fois, à la fermeture (B, Échap ou écran remplacé), et seulement s'il
 * a changé. Le jeu n'est pas mis en pause. Le panneau tient dans la plus petite interface de Minecraft (320 × 240).
 */
public final class PaintGunScreen extends Screen {
	private static final int WIDTH = 312;
	private static final int HEIGHT = 230;
	private static final int PAD = 8;

	/** Première rangée : carré saturation et luminosité, bande de teinte, champs, aperçu. */
	private static final int PICKER_Y = 20;
	private static final int PICKER_SIZE = 96;
	private static final int HUE_X = 110;
	private static final int HUE_WIDTH = 10;
	/** Teinte du bas de la bande : juste avant le rouge du haut. */
	private static final float HUE_MAX = 359F / 360F;
	private static final int FIELD_LABEL_X = 126;
	private static final int FIELD_X = 146;
	private static final int FIELD_STEP = 14;
	private static final int PREVIEW_X = 204;
	private static final int PREVIEW_WIDTH = 100;
	private static final int COMPARE_Y = PICKER_Y + 80;
	private static final int COMPARE_WIDTH = 46;
	private static final int COMPARE_HEIGHT = 12;

	/** Deuxième rangée : couleurs principale et secondaire, boutons. */
	private static final int PRIMARY_Y = 120;
	private static final int SECONDARY_X = 20;
	private static final int SECONDARY_Y = 127;
	private static final int BUTTONS_X = 46;
	private static final int BUTTONS_Y = 124;

	/** Bas du panneau : couleurs gardées à gauche, finitions et aide à droite. */
	private static final int LISTS_Y = 143;
	private static final int SAVED_Y = 153;
	private static final int SAVED_COLUMNS = 11;
	private static final int RECENT_TITLE_Y = 193;
	private static final int RECENT_Y = 203;
	private static final int SLOT = 12;
	private static final int FINISH_X = 146;
	private static final int FINISH_Y = 154;
	private static final int FINISH_COLUMNS = 8;
	private static final int FINISH_STEP = 20;
	private static final int HINT_Y = 197;

	/** Bloc sans peinture dans la comparaison avant / après, comme le réservoir du pistolet en gomme. */
	private static final int UNPAINTED = 0xFFB0B0B0;
	private static final Identifier BARE_TEXTURE = SpaceCraft.id("textures/block/light_armor_block.png");
	private static final int STATUS_TICKS = 60;
	private static final int NO_KEY = Integer.MIN_VALUE;

	/** Champ de saisie : longueur et plus grande valeur admises. */
	private enum Field {
		HEX(7, 0),
		RED(3, 255),
		GREEN(3, 255),
		BLUE(3, 255),
		HUE(3, 360),
		SATURATION(3, 100),
		VALUE(3, 100);

		private final int length;
		private final int max;

		Field(int length, int max) {
			this.length = length;
			this.max = max;
		}

		private String key() {
			return "gui.spacecraft.paint.field." + name().toLowerCase(Locale.ROOT);
		}
	}

	/** Commande tirée à la souris. */
	private enum Drag {
		SQUARE,
		HUE
	}

	private final InteractionHand hand;
	/** Réglage à l'ouverture, montré à côté du nouveau. */
	private final PaintGunSettings initial;
	/** Dernier réglage connu du serveur. */
	private PaintGunSettings sent;
	private final PaintPalette palette = PaintPalette.load();
	/** Finitions qui ont un reflet, posé sans teinte sur la texture de base. */
	private final Set<PaintFinish> glossed = EnumSet.noneOf(PaintFinish.class);

	private int rgb;
	private HsvColor hsv;
	private PaintFinish finish;
	private int secondary;
	private boolean eraser;

	private final Map<Field, EditBox> fields = new EnumMap<>(Field.class);
	private @Nullable LogicButton eraserButton;
	/** Champs en cours d'écriture par l'écran : leur changement n'est pas une saisie du joueur. */
	private boolean writing;
	private @Nullable Drag drag;
	/** Touche tenue, dont la répétition est ignorée : B, tenue après l'ouverture, ne referme pas l'écran. */
	private int heldKey;
	private @Nullable Component status;
	private int statusTicks;
	private int left;
	private int top;

	public PaintGunScreen(InteractionHand hand, PaintGunSettings settings) {
		super(Component.translatable("gui.spacecraft.paint.title"));
		this.hand = hand;
		this.initial = settings;
		this.sent = settings;
		this.rgb = settings.color();
		this.hsv = HsvColor.of(rgb, HsvColor.BLACK);
		this.finish = settings.finish();
		this.secondary = settings.secondary();
		this.eraser = settings.eraser();
		for (PaintFinish candidate : PaintFinish.values()) {
			if (minecraft.getResourceManager().getResource(texture(candidate, "_overlay")).isPresent()) {
				glossed.add(candidate);
			}
		}
		InputConstants.Key opener = KeyMappingHelper.getBoundKeyOf(ModKeyMappings.PAINT_SETTINGS);
		boolean held = opener.getType() == InputConstants.Type.KEYSYM && !opener.equals(InputConstants.UNKNOWN)
			&& InputConstants.isKeyDown(minecraft.getWindow(), opener.getValue());
		this.heldKey = held ? opener.getValue() : NO_KEY;
	}

	// ---------- état ----------

	private PaintGunSettings settings() {
		return new PaintGunSettings(rgb, finish, secondary, eraser);
	}

	private boolean holdsGun() {
		return minecraft.player != null && minecraft.player.getItemInHand(hand).getItem() instanceof PaintGunItem;
	}

	private void setRgb(int color) {
		rgb = color;
		hsv = HsvColor.of(color, hsv);
		eraser = false;
	}

	private void setHsv(float hue, float saturation, float value) {
		hsv = new HsvColor(hue, saturation, value);
		rgb = hsv.rgb();
		eraser = false;
	}

	private void take(int color) {
		setRgb(color);
		showState(null);
	}

	private void swap() {
		int previous = rgb;
		take(secondary);
		secondary = previous;
	}

	private void choose(PaintFinish chosen) {
		finish = chosen;
		eraser = false;
		showState(null);
	}

	private void toggleEraser() {
		eraser = !eraser;
		showState(null);
	}

	/** Reprend la couleur, la finition et la gomme d'avant l'ouverture. */
	private void restore() {
		finish = initial.finish();
		setRgb(initial.color());
		eraser = initial.eraser();
		showState(null);
	}

	private void copy() {
		minecraft.keyboardHandler.setClipboard(Paint.hex(rgb));
		say(Component.translatable("gui.spacecraft.paint.copied", Paint.hex(rgb)));
	}

	private void paste() {
		Integer color = Paint.parseHex(minecraft.keyboardHandler.getClipboard().strip());
		if (color == null) {
			say(Component.translatable("gui.spacecraft.paint.clipboard_invalid"));
		} else {
			take(color);
		}
	}

	/** Message court à la place de l'aide. */
	private void say(Component message) {
		status = message;
		statusTicks = STATUS_TICKS;
	}

	// ---------- champs ----------

	/** Met les commandes à jour ; {@code typed}, le champ où le joueur écrit, garde son texte. */
	private void showState(@Nullable EditBox typed) {
		writing = true;
		fields.forEach((field, box) -> {
			if (box != typed) {
				String text = text(field);
				if (!box.getValue().equals(text)) {
					box.setValue(text);
				}
				box.setTextColor(LogicUi.TEXT);
			}
		});
		writing = false;
		if (eraserButton != null) {
			eraserButton.setLit(eraser);
		}
	}

	private String text(Field field) {
		return switch (field) {
			case HEX -> Paint.hex(rgb);
			case RED -> Integer.toString(rgb >> 16 & 0xFF);
			case GREEN -> Integer.toString(rgb >> 8 & 0xFF);
			case BLUE -> Integer.toString(rgb & 0xFF);
			case HUE -> Integer.toString(Math.round(hsv.hue() * 360F) % 360);
			case SATURATION -> Integer.toString(Math.round(hsv.saturation() * 100F));
			case VALUE -> Integer.toString(Math.round(hsv.value() * 100F));
		};
	}

	/** Saisie du joueur : appliquée si elle est lisible, sinon écrite en rouge. */
	private void typed(Field field, EditBox box, String text) {
		if (writing) {
			return;
		}
		if (apply(field, text.strip())) {
			box.setTextColor(LogicUi.TEXT);
			showState(box);
		} else {
			box.setTextColor(LogicUi.BAD);
		}
	}

	private boolean apply(Field field, String text) {
		if (field == Field.HEX) {
			Integer color = Paint.parseHex(text);
			if (color != null) {
				setRgb(color);
			}
			return color != null;
		}
		if (!text.matches("[0-9]{1,3}")) {
			return false;
		}
		int number = Math.min(Integer.parseInt(text), field.max);
		switch (field) {
			case RED -> setRgb(rgb & 0x00FFFF | number << 16);
			case GREEN -> setRgb(rgb & 0xFF00FF | number << 8);
			case BLUE -> setRgb(rgb & 0xFFFF00 | number);
			case HUE -> setHsv(number / 360F, hsv.saturation(), hsv.value());
			case SATURATION -> setHsv(hsv.hue(), number / 100F, hsv.value());
			default -> setHsv(hsv.hue(), hsv.saturation(), number / 100F);
		}
		return true;
	}

	// ---------- cycle de l'écran ----------

	@Override
	protected void init() {
		left = (width - WIDTH) / 2;
		top = (height - HEIGHT) / 2;
		fields.clear();
		for (Field field : Field.values()) {
			Component name = Component.translatable(field.key() + ".name");
			EditBox box = new EditBox(font, left + FIELD_X, top + PICKER_Y + field.ordinal() * FIELD_STEP, 52, 12, name);
			box.setMaxLength(field.length);
			box.setResponder(text -> typed(field, box, text));
			box.setTooltip(Tooltip.create(name));
			fields.put(field, addRenderableWidget(box));
		}
		int x = left + BUTTONS_X;
		addButton(x, 78, "swap", button -> swap());
		eraserButton = addButton(x + 84, 54, "eraser", button -> toggleEraser());
		eraserButton.setTooltip(Tooltip.create(Component.translatable("gui.spacecraft.paint.eraser.tooltip")));
		addButton(x + 144, 54, "copy", button -> copy()).setTooltip(Tooltip.create(Component.translatable("gui.spacecraft.paint.copy.tooltip")));
		addButton(x + 204, 54, "paste", button -> paste()).setTooltip(Tooltip.create(Component.translatable("gui.spacecraft.paint.paste.tooltip")));
		for (PaintFinish choice : PaintFinish.values()) {
			addRenderableWidget(new FinishButton(choice));
		}
		showState(null);
	}

	private LogicButton addButton(int x, int width, String key, Button.OnPress onPress) {
		return addRenderableWidget(LogicButton.button(x, top + BUTTONS_Y, width, 12, Component.translatable("gui.spacecraft.paint." + key), onPress));
	}

	/** Aucun champ choisi à l'ouverture : B, X et Ctrl+C servent tout de suite. */
	@Override
	protected void setInitialFocus() {
	}

	@Override
	public void tick() {
		if (!holdsGun()) {
			onClose();
			return;
		}
		if (statusTicks > 0 && --statusTicks == 0) {
			status = null;
		}
		// Un champ quitté sur une saisie illisible ou hors bornes reprend la valeur en cours.
		showState(getFocused() instanceof EditBox box ? box : null);
	}

	@Override
	public void removed() {
		PaintGunSettings chosen = settings();
		if (!chosen.equals(sent) && holdsGun()) {
			sent = chosen;
			PaintGunClient.select(hand, chosen);
			if (!chosen.eraser()) {
				palette.addRecent(chosen.color());
			}
		}
		palette.save();
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	/** Fond du jeu assombri sans flou, comme les autres écrans du mod. */
	@Override
	public boolean isInGameUi() {
		return true;
	}

	// ---------- clavier ----------

	@Override
	public boolean keyPressed(KeyEvent event) {
		boolean repeated = event.key() == heldKey;
		heldKey = event.key();
		if (getFocused() instanceof EditBox) {
			if (event.isConfirmation()) {
				setFocused(null);
				return true;
			}
			return super.keyPressed(event);
		}
		if (ModKeyMappings.PAINT_SETTINGS.matches(event)) {
			if (!repeated) {
				onClose();
			}
			return true;
		}
		if (event.key() == InputConstants.KEY_X && !event.hasControlDown()) {
			if (!repeated) {
				click();
				swap();
			}
			return true;
		}
		if (event.isCopy()) {
			copy();
			return true;
		}
		if (event.isPaste()) {
			paste();
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean keyReleased(KeyEvent event) {
		if (event.key() == heldKey) {
			heldKey = NO_KEY;
		}
		return super.keyReleased(event);
	}

	// ---------- souris ----------

	private boolean over(int x, int y, int width, int height, double mouseX, double mouseY) {
		return LogicUi.inside(left + x, top + y, width, height, mouseX, mouseY);
	}

	private boolean overSquare(double mouseX, double mouseY) {
		return over(PAD, PICKER_Y, PICKER_SIZE, PICKER_SIZE, mouseX, mouseY);
	}

	private boolean overHue(double mouseX, double mouseY) {
		return over(HUE_X - 2, PICKER_Y, HUE_WIDTH + 4, PICKER_SIZE, mouseX, mouseY);
	}

	private boolean overBefore(double mouseX, double mouseY) {
		return over(PREVIEW_X + 4, COMPARE_Y, COMPARE_WIDTH, COMPARE_HEIGHT, mouseX, mouseY);
	}

	private boolean overPrimary(double mouseX, double mouseY) {
		return over(PAD, PRIMARY_Y, 20, 15, mouseX, mouseY);
	}

	private boolean overSecondary(double mouseX, double mouseY) {
		return over(SECONDARY_X, SECONDARY_Y, 18, 13, mouseX, mouseY) && !overPrimary(mouseX, mouseY);
	}

	/** Case enregistrée sous la souris, ou −1. */
	private int savedAt(double mouseX, double mouseY) {
		if (!over(PAD, SAVED_Y, SAVED_COLUMNS * SLOT, PaintPalette.SAVED / SAVED_COLUMNS * SLOT, mouseX, mouseY)) {
			return -1;
		}
		return (int) (mouseX - left - PAD) / SLOT + (int) (mouseY - top - SAVED_Y) / SLOT * SAVED_COLUMNS;
	}

	/** Couleur récente sous la souris (rang), ou −1. */
	private int recentAt(double mouseX, double mouseY) {
		return over(PAD, RECENT_Y, palette.recent().size() * SLOT, SLOT, mouseX, mouseY) ? (int) (mouseX - left - PAD) / SLOT : -1;
	}

	private void click() {
		UiSounds.click(minecraft.getSoundManager());
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		setFocused(null);
		double x = event.x();
		double y = event.y();
		int slot = savedAt(x, y);
		if (slot >= 0) {
			return clickSaved(slot, event);
		}
		if (event.button() != InputConstants.MOUSE_BUTTON_LEFT) {
			return false;
		}
		drag = overSquare(x, y) ? Drag.SQUARE : overHue(x, y) ? Drag.HUE : null;
		if (drag != null) {
			pick(x, y);
			return true;
		}
		int recent = recentAt(x, y);
		if (recent >= 0) {
			take(palette.recent().getInt(recent));
		} else if (overSecondary(x, y)) {
			swap();
		} else if (overBefore(x, y)) {
			restore();
		} else {
			return false;
		}
		click();
		return true;
	}

	private boolean clickSaved(int slot, MouseButtonEvent event) {
		boolean empty = palette.saved(slot) == PaintPalette.EMPTY;
		boolean leftButton = event.button() == InputConstants.MOUSE_BUTTON_LEFT;
		if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT || leftButton && empty && !event.hasShiftDown()) {
			palette.setSaved(slot, rgb);
		} else if (!leftButton || empty) {
			return false;
		} else if (event.hasShiftDown()) {
			palette.setSaved(slot, PaintPalette.EMPTY);
		} else {
			take(palette.saved(slot));
		}
		click();
		return true;
	}

	/** Couleur sous la souris, ramenée au bord du carré ou de la bande quand elle en sort. */
	private void pick(double mouseX, double mouseY) {
		float across = Math.clamp((float) (mouseX - left - PAD) / (PICKER_SIZE - 1), 0F, 1F);
		float down = Math.clamp((float) (mouseY - top - PICKER_Y) / (PICKER_SIZE - 1), 0F, 1F);
		if (drag == Drag.SQUARE) {
			setHsv(hsv.hue(), across, 1F - down);
		} else {
			setHsv(down * HUE_MAX, hsv.saturation(), hsv.value());
		}
		showState(null);
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (drag != null && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
			pick(event.x(), event.y());
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
			drag = null;
		}
		return super.mouseReleased(event);
	}

	// ---------- dessin ----------

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractBackground(graphics, mouseX, mouseY, partialTick);
		LogicUi.panel(graphics, left, top, WIDTH, HEIGHT);
		LogicUi.header(graphics, left, top, WIDTH);
		String summary = settings().describe().getString();
		int summaryWidth = font.width(summary);
		graphics.text(font, LogicUi.trim(font, title.getString(), WIDTH - 3 * PAD - summaryWidth), left + PAD, top + 6, LogicUi.AMBER, false);
		graphics.text(font, summary, left + WIDTH - PAD - summaryWidth, top + 6, LogicUi.TEXT, false);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		extractPicker(graphics);
		extractPreview(graphics, mouseX, mouseY);
		swatch(graphics, SECONDARY_X, SECONDARY_Y, 18, 13, secondary, overSecondary(mouseX, mouseY) ? LogicUi.AMBER : LogicUi.EDGE_DARK);
		swatch(graphics, PAD, PRIMARY_Y, 20, 15, rgb, LogicUi.TEXT);
		extractPalette(graphics, mouseX, mouseY);
		label(graphics, "finish", FINISH_X, LISTS_Y, LogicUi.AMBER);
		Component finishName = finish.displayName();
		graphics.text(font, finishName, left + WIDTH - PAD - font.width(finishName), top + LISTS_Y, eraser ? LogicUi.TEXT_DIM : LogicUi.TEXT, false);
		Component hint = status != null ? status
			: Component.translatable("gui.spacecraft.paint.hint", ModKeyMappings.PAINT_SETTINGS.getTranslatedKeyMessage());
		graphics.textWithWordWrap(font, hint, left + FINISH_X, top + HINT_Y, WIDTH - FINISH_X - PAD,
			status != null ? LogicUi.TEXT : LogicUi.TEXT_DIM, false);
		if (drag == null) {
			extractTooltip(graphics, mouseX, mouseY);
		}
	}

	private void label(GuiGraphicsExtractor graphics, String key, int x, int y, int color) {
		graphics.text(font, Component.translatable("gui.spacecraft.paint." + key), left + x, top + y, color, false);
	}

	/** Carré (une bande dégradée par colonne), bande de teinte, leurs repères, et noms des champs. */
	private void extractPicker(GuiGraphicsExtractor graphics) {
		int x = left + PAD;
		int y = top + PICKER_Y;
		LogicUi.well(graphics, x, y, PICKER_SIZE, PICKER_SIZE);
		for (int i = 0; i < PICKER_SIZE; i++) {
			int color = new HsvColor(hsv.hue(), i / (PICKER_SIZE - 1F), 1F).rgb();
			graphics.fillGradient(x + i, y, x + i + 1, y + PICKER_SIZE, ARGB.opaque(color), 0xFF000000);
		}
		int markX = x + Math.round(hsv.saturation() * (PICKER_SIZE - 1));
		int markY = y + Math.round((1F - hsv.value()) * (PICKER_SIZE - 1));
		graphics.outline(markX - 3, markY - 3, 7, 7, 0xFFFFFFFF);
		graphics.outline(markX - 2, markY - 2, 5, 5, 0xFF000000);

		int hueX = left + HUE_X;
		LogicUi.well(graphics, hueX, y, HUE_WIDTH, PICKER_SIZE);
		int band = PICKER_SIZE / 6;
		for (int i = 0; i < 6; i++) {
			graphics.fillGradient(hueX, y + i * band, hueX + HUE_WIDTH, y + (i + 1) * band, ARGB.opaque(new HsvColor(i / 6F, 1F, 1F).rgb()),
				ARGB.opaque(new HsvColor((i + 1) / 6F, 1F, 1F).rgb()));
		}
		int hueY = y + Math.round(hsv.hue() * (PICKER_SIZE - 1));
		graphics.fill(hueX - 2, hueY - 1, hueX + HUE_WIDTH + 2, hueY + 2, 0xFF000000);
		graphics.fill(hueX - 2, hueY, hueX + HUE_WIDTH + 2, hueY + 1, 0xFFFFFFFF);

		for (Field field : Field.values()) {
			graphics.text(font, Component.translatable(field.key()), left + FIELD_LABEL_X, y + field.ordinal() * FIELD_STEP + 2,
				LogicUi.TEXT_DIM, false);
		}
	}

	/** Cube peint du réglage en cours ; dessous, la couleur d'avant et celle d'après. */
	private void extractPreview(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		LogicUi.well(graphics, left + PREVIEW_X, top + PICKER_Y, PREVIEW_WIDTH, PICKER_SIZE);
		int paint = settings().paint();
		float x = left + PREVIEW_X + PREVIEW_WIDTH / 2F;
		float y = top + PICKER_Y + 40F;
		float edge = 35F;
		float side = edge * 0.866F;
		cubeFace(graphics, paint, 1F, side, edge / 2F, -side, edge / 2F, x, y - edge);
		cubeFace(graphics, paint, 0.8F, side, edge / 2F, 0F, edge, x - side, y - edge / 2F);
		cubeFace(graphics, paint, 0.6F, side, -edge / 2F, 0F, edge, x, y);

		int compareX = left + PREVIEW_X + 4;
		int compareY = top + COMPARE_Y;
		graphics.fill(compareX - 1, compareY - 1, compareX + 2 * COMPARE_WIDTH + 1, compareY + COMPARE_HEIGHT + 1,
			overBefore(mouseX, mouseY) ? LogicUi.AMBER : LogicUi.EDGE_DARK);
		graphics.fill(compareX, compareY, compareX + COMPARE_WIDTH, compareY + COMPARE_HEIGHT, flat(initial.paint()));
		graphics.fill(compareX + COMPARE_WIDTH, compareY, compareX + 2 * COMPARE_WIDTH, compareY + COMPARE_HEIGHT, flat(paint));
	}

	private static int flat(int paint) {
		return Paint.isPainted(paint) ? ARGB.opaque(Paint.rgb(paint)) : UNPAINTED;
	}

	private void extractPalette(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		label(graphics, "saved", PAD, LISTS_Y, LogicUi.AMBER);
		int hovered = savedAt(mouseX, mouseY);
		for (int slot = 0; slot < PaintPalette.SAVED; slot++) {
			int x = PAD + slot % SAVED_COLUMNS * SLOT;
			int y = SAVED_Y + slot / SAVED_COLUMNS * SLOT;
			int color = palette.saved(slot);
			swatch(graphics, x, y, SLOT - 1, SLOT - 1, color == PaintPalette.EMPTY ? LogicUi.PANEL_INSET : color, slotEdge(slot == hovered, color));
			if (slot == hovered && color == PaintPalette.EMPTY) {
				graphics.text(font, "+", left + x + 3, top + y + 2, LogicUi.AMBER, false);
			}
		}
		label(graphics, "recent", PAD, RECENT_TITLE_Y, LogicUi.TEXT_DIM);
		hovered = recentAt(mouseX, mouseY);
		for (int i = 0; i < palette.recent().size(); i++) {
			int color = palette.recent().getInt(i);
			swatch(graphics, PAD + i * SLOT, RECENT_Y, SLOT - 1, SLOT - 1, color, slotEdge(i == hovered, color));
		}
	}

	/** Cadre d'une case : ambre au survol, clair pour la couleur en cours. */
	private int slotEdge(boolean hovered, int color) {
		return hovered ? LogicUi.AMBER : color == rgb && !eraser ? LogicUi.TEXT : LogicUi.EDGE_DARK;
	}

	/** Carré de couleur dans un cadre d'un pixel, en coordonnées du panneau. */
	private void swatch(GuiGraphicsExtractor graphics, int x, int y, int width, int height, int color, int edge) {
		graphics.fill(left + x, top + y, left + x + width, top + y + height, edge);
		graphics.fill(left + x + 1, top + y + 1, left + x + width - 1, top + y + height - 1, ARGB.opaque(color));
	}

	private void extractTooltip(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		// Sous le carré ou la bande, pour ne pas cacher les couleurs à choisir.
		if (overSquare(mouseX, mouseY)) {
			graphics.setTooltipForNextFrame(font, Component.translatable("gui.spacecraft.paint.square"), left, top + PICKER_Y + PICKER_SIZE + 18);
			return;
		}
		if (overHue(mouseX, mouseY)) {
			graphics.setTooltipForNextFrame(font, Component.translatable(Field.HUE.key() + ".name"), left + HUE_X - PAD,
				top + PICKER_Y + PICKER_SIZE + 18);
			return;
		}
		List<Component> lines = new ArrayList<>();
		int slot = savedAt(mouseX, mouseY);
		int recent = recentAt(mouseX, mouseY);
		if (slot >= 0 && palette.saved(slot) == PaintPalette.EMPTY) {
			lines.add(gesture("slot.fill"));
		} else if (slot >= 0) {
			lines.add(Component.literal(Paint.hex(palette.saved(slot))));
			lines.add(gesture("slot.take"));
			lines.add(gesture("slot.store"));
			lines.add(gesture("slot.clear"));
		} else if (recent >= 0) {
			lines.add(Component.literal(Paint.hex(palette.recent().getInt(recent))));
			lines.add(gesture("slot.take"));
		} else if (overPrimary(mouseX, mouseY)) {
			lines.add(Component.translatable("gui.spacecraft.paint.primary", Paint.hex(rgb)));
		} else if (overSecondary(mouseX, mouseY)) {
			lines.add(Component.translatable("gui.spacecraft.paint.secondary", Paint.hex(secondary)));
			lines.add(gesture("secondary.swap"));
		} else if (overBefore(mouseX, mouseY)) {
			lines.add(Component.translatable("gui.spacecraft.paint.before", initial.describe()));
			lines.add(gesture("before.restore"));
		} else if (over(PREVIEW_X + 4 + COMPARE_WIDTH, COMPARE_Y, COMPARE_WIDTH, COMPARE_HEIGHT, mouseX, mouseY)) {
			lines.add(Component.translatable("gui.spacecraft.paint.after", settings().describe()));
		}
		if (!lines.isEmpty()) {
			graphics.setComponentTooltipForNextFrame(font, lines, mouseX, mouseY);
		}
	}

	private static Component gesture(String key) {
		return Component.translatable("gui.spacecraft.paint." + key).withStyle(ChatFormatting.GRAY);
	}

	/** Face du cube : (ux, uy) et (vx, vy) sont ses côtés, (x, y) son coin. */
	private void cubeFace(GuiGraphicsExtractor graphics, int paint, float light, float ux, float uy, float vx, float vy, float x, float y) {
		graphics.pose().pushMatrix();
		graphics.pose().mul(new Matrix3x2f(ux / 16F, uy / 16F, vx / 16F, vy / 16F, x, y));
		face(graphics, paint, 0, 0, light);
		graphics.pose().popMatrix();
	}

	/** Bloc peint vu de face, sur 16 pixels ; {@code light} : éclairage de la face, de 0 à 1. */
	private void face(GuiGraphicsExtractor graphics, int paint, int x, int y, float light) {
		int tint = ARGB.scaleRGB(Paint.isPainted(paint) ? ARGB.opaque(Paint.rgb(paint)) : 0xFFFFFFFF, light);
		PaintFinish shown = Paint.finish(paint);
		if (shown == PaintFinish.STANDARD) {
			graphics.blit(RenderPipelines.GUI_TEXTURED, BARE_TEXTURE, x, y, 0F, 0F, 16, 16, 16, 16, tint);
			return;
		}
		// Les textures de finition couvrent 2 × 2 blocs de 32 pixels : on en montre un.
		graphics.blit(RenderPipelines.GUI_TEXTURED, texture(shown, ""), x, y, 0F, 0F, 16, 16, 32, 32, 64, 64, tint);
		if (glossed.contains(shown)) {
			graphics.blit(RenderPipelines.GUI_TEXTURED, texture(shown, "_overlay"), x, y, 0F, 0F, 16, 16, 32, 32, 64, 64,
				ARGB.scaleRGB(0xFFFFFFFF, light));
		}
	}

	private static Identifier texture(PaintFinish finish, String suffix) {
		return SpaceCraft.id("textures/block/paint/" + finish.getSerializedName() + "_alone" + suffix + ".png");
	}

	/** Vignette d'une finition dans la couleur en cours ; cadre ambre épais pour celle choisie, terni en gomme. */
	private final class FinishButton extends Button {
		private final PaintFinish choice;

		private FinishButton(PaintFinish choice) {
			super(left + FINISH_X + choice.ordinal() % FINISH_COLUMNS * FINISH_STEP, top + FINISH_Y + choice.ordinal() / FINISH_COLUMNS * FINISH_STEP,
				18, 18, choice.displayName(), button -> choose(choice), DEFAULT_NARRATION);
			this.choice = choice;
			setTooltip(Tooltip.create(choice.displayName()));
		}

		@Override
		public void playDownSound(SoundManager sounds) {
			UiSounds.click(sounds);
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			int x = getX();
			int y = getY();
			if (choice == finish) {
				graphics.fill(x - 1, y - 1, x + 19, y + 19, eraser ? LogicUi.AMBER_DIM : LogicUi.AMBER);
			}
			boolean lit = isHovered() || isFocused() && minecraft.getLastInputType().isKeyboard();
			if (lit || choice != finish) {
				graphics.fill(x, y, x + 18, y + 18, lit ? LogicUi.TEXT : LogicUi.EDGE_DARK);
			}
			face(graphics, Paint.of(rgb, choice), x + 1, y + 1, 1F);
		}
	}
}
