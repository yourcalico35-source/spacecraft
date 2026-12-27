package com.spacecraft.client.logic;

import com.spacecraft.client.sound.UiSounds;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.SettingsCopyService;
import com.spacecraft.network.payload.BlockSettingsPayload.Op;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;

/**
 * Report des réglages d'un bloc sur d'autres du même type (P9_DESIGN §4.4), le même dans tous les écrans de bloc : « Copier » et
 * « Coller » (copie conforme, d'un écran à l'autre ; « Coller » grisé tant que les réglages copiés ne viennent pas d'un bloc de ce
 * type), « Appliquer à tous » dans l'écran générique (réglages communs, sur toute la grille). Rien n'est dessiné pour un bloc qui n'a
 * rien à reporter ({@code Configurable#copyable}).
 *
 * <p>Seule l'opération part, le serveur lit les réglages chez lui : l'écran lui envoie d'abord la saisie en cours
 * ({@link #mouseClicked}). Le résultat s'affiche {@value #NOTICE_MILLIS} ms dans un bandeau, à la place de ce que l'écran y écrit
 * d'ordinaire ({@link #showsNotice}). Coordonnées des places relatives au panneau.
 */
public final class SettingsCopyBar {
	/** Largeur et hauteur de « Copier » et « Coller » côte à côte. */
	public static final int WIDTH = 87;
	public static final int HEIGHT = 11;
	private static final int BUTTON_WIDTH = 42;
	private static final int APPLY_WIDTH = 92;
	private static final int LINE_HEIGHT = 10;
	private static final int TOOLTIP_WIDTH = 190;
	private static final long NOTICE_MILLIS = 5000L;

	/** Écran qui porte ces boutons ; un écran sans autre état à suivre n'a rien de plus à écrire. */
	public interface Host extends ClientBlockScreens.StateListener {
		SettingsCopyBar settingsCopy();

		@Override
		default void onState(CompoundTag state) {
			settingsCopy().read(state);
		}

		@Override
		default void onSettingsResult(SettingsCopyService.Result result) {
			settingsCopy().onResult(result);
		}
	}

	/** Place du bandeau : coin, largeur, lignes de texte (une ou deux ; la dernière est coupée, le texte entier en infobulle). */
	public record NoticeArea(int x, int y, int width, int lines) {
		private int height() {
			return lines * LINE_HEIGHT + 1;
		}

		private int textWidth() {
			return width - 8;
		}
	}

	private record Button(Op op, String key, int x, int y, int width) {
	}

	private record Notice(Component text, int color, long until) {
	}

	private final int containerId;
	private final NoticeArea area;
	private final List<Button> buttons = new ArrayList<>();
	/** Coin du panneau, au dernier dessin. */
	private int left;
	private int top;
	private CompoundTag state = new CompoundTag();
	private List<ConfigField> fields = List.of();
	private int[] sharedFields = new int[0];
	private int[] ownFields = new int[0];
	private List<String> ownExtra = List.of();
	private String pasteNote = "";
	private @Nullable Notice notice;

	/** « Copier » en ({@code x}, {@code y}), « Coller » à sa droite. */
	public SettingsCopyBar(int containerId, int x, int y, NoticeArea area) {
		this.containerId = containerId;
		this.area = area;
		buttons.add(new Button(Op.COPY, "gui.spacecraft.config.copy", x, y, BUTTON_WIDTH));
		buttons.add(new Button(Op.PASTE, "gui.spacecraft.config.paste", x + WIDTH - BUTTON_WIDTH, y, BUTTON_WIDTH));
		CompoundTag known = ClientBlockScreens.state(containerId);
		if (known != null) {
			read(known);
		}
	}

	/** Ajoute « Appliquer à tous » en ({@code x}, {@code y}). */
	public SettingsCopyBar withApplyAll(int x, int y) {
		buttons.add(new Button(Op.APPLY_ALL, "gui.spacecraft.config.apply_all", x, y, APPLY_WIDTH));
		return this;
	}

	/** État du bloc reçu du serveur. */
	public void read(CompoundTag newState) {
		state = newState;
		fields = BlockConfigService.schema(newState).fields();
		sharedFields = newState.getIntArray(BlockConfigService.SHARED_FIELDS).orElse(new int[0]);
		ownFields = newState.getIntArray(BlockConfigService.OWN_FIELDS).orElse(new int[0]);
		ownExtra = BlockConfigService.strings(newState, BlockConfigService.OWN_EXTRA);
		pasteNote = newState.getStringOr(BlockConfigService.PASTE_NOTE, "");
	}

	// --- Boutons -------------------------------------------------------------------------------------------

	/** Le bouton de cette opération est-il affiché (le bloc a-t-il des réglages à reporter ainsi) ? */
	private boolean offers(Op op) {
		return sharedFields.length > 0 || op != Op.APPLY_ALL && (ownFields.length > 0 || !ownExtra.isEmpty());
	}

	/** Le bouton affiché répond-il au clic ? Seul « Coller » peut être grisé. */
	private boolean active(Op op) {
		return op != Op.PASTE || canPaste();
	}

	/** Les réglages copiés viennent-ils d'un bloc du même type que celui de l'écran ? */
	public boolean canPaste() {
		String copied = ClientBlockScreens.copiedBlock();
		return offers(Op.PASTE) && !copied.isEmpty() && copied.equals(state.getStringOr(BlockConfigService.BLOCK, ""));
	}

	/**
	 * Clic gauche sur un bouton ; vrai s'il est pris. {@code before} reçoit l'opération avant son envoi : l'écran envoie la saisie en
	 * cours, ou rend la raison de ne rien demander, affichée dans le bandeau.
	 */
	public boolean mouseClicked(MouseButtonEvent event, Function<Op, @Nullable Component> before) {
		if (event.button() != 0) {
			return false;
		}
		for (Button button : buttons) {
			if (offers(button.op()) && active(button.op())
				&& LogicUi.inside(left + button.x(), top + button.y(), button.width(), HEIGHT, event.x(), event.y())) {
				Component refusal = before.apply(button.op());
				if (refusal == null) {
					ClientBlockScreens.sendSettings(containerId, button.op());
				} else {
					show(refusal, LogicUi.BAD);
				}
				UiSounds.click(Minecraft.getInstance().getSoundManager());
				return true;
			}
		}
		return false;
	}

	// --- Bandeau -------------------------------------------------------------------------------------------

	/** Résultat reçu du serveur. */
	public void onResult(SettingsCopyService.Result result) {
		Component text = noticeText(result);
		if (text != null) {
			show(text, noticeColor(result));
		}
	}

	private void show(Component text, int color) {
		notice = new Notice(text, color, Util.getMillis() + NOTICE_MILLIS);
	}

	/** Le bandeau est-il affiché ? L'écran n'écrit alors rien à sa place. */
	public boolean showsNotice() {
		if (notice != null && Util.getMillis() >= notice.until()) {
			notice = null;
		}
		return notice != null;
	}

	private @Nullable Component noticeText(SettingsCopyService.Result result) {
		return switch (result.outcome()) {
			case DONE -> switch (result.op()) {
				case COPY -> Component.translatable("gui.spacecraft.config.copied");
				case PASTE -> Component.translatable(pastedKey(result.changed() > 0, result.refused() > 0));
				case APPLY_ALL -> appliedText(result);
			};
			case NO_TARGET -> Component.translatable("gui.spacecraft.config.apply_none");
			case NOTHING_COPIED -> Component.translatable("gui.spacecraft.config.nothing_copied");
			case OTHER_TYPE -> Component.translatable("gui.spacecraft.config.paste_other_type");
			case EMPTY_PROGRAM -> Component.translatable("gui.spacecraft.config.paste_empty");
			case DENIED -> Component.translatable("gui.spacecraft.config.settings_denied");
			case RATE_LIMITED -> Component.translatable("gui.spacecraft.config.too_fast");
			// Jamais envoyés au client.
			case NO_MENU, NOT_COPYABLE -> null;
		};
	}

	/** Bandeau d'un collage : ce qu'il fait de plus ({@code pasteNote}) est dit dès qu'un réglage a changé, même s'il en manque. */
	private String pastedKey(boolean changed, boolean refused) {
		if (!changed) {
			return refused ? "gui.spacecraft.config.paste_refused" : "gui.spacecraft.config.paste_same";
		}
		if (pasteNote.isEmpty()) {
			return refused ? "gui.spacecraft.config.paste_refused" : "gui.spacecraft.config.pasted";
		}
		return pasteNote + (refused ? ".partial" : ".done");
	}

	/** « Réglages appliqués à 5 blocs, 2 déjà réglés, 1 sans droit d'accès » : les comptes nuls sont tus. */
	private static Component appliedText(SettingsCopyService.Result result) {
		MutableComponent text = result.changed() > 0 ? counted("gui.spacecraft.config.applied", result.changed())
			: Component.translatable("gui.spacecraft.config.applied_none");
		if (result.unchanged() > 0) {
			text.append(", ").append(counted("gui.spacecraft.config.already", result.unchanged()));
		}
		if (result.denied() > 0) {
			text.append(", ").append(counted("gui.spacecraft.config.denied", result.denied()));
		}
		if (result.refused() > 0) {
			text.append(", ").append(counted("gui.spacecraft.config.refused", result.refused()));
		}
		if (result.skipped() > 0) {
			text.append(", ").append(Component.translatable("gui.spacecraft.config.limit"));
		}
		return text;
	}

	/** Texte au singulier ({@code clé_one}) ou au pluriel ({@code clé_many}). */
	private static MutableComponent counted(String key, int count) {
		return Component.translatable(key + (count == 1 ? "_one" : "_many"), count);
	}

	private static int noticeColor(SettingsCopyService.Result result) {
		if (result.outcome() != SettingsCopyService.Outcome.DONE) {
			return result.outcome() == SettingsCopyService.Outcome.DENIED ? LogicUi.BAD : LogicUi.AMBER;
		}
		if (result.denied() + result.refused() + result.skipped() > 0) {
			return LogicUi.AMBER;
		}
		return result.op() == Op.COPY || result.changed() > 0 ? LogicUi.GOOD : LogicUi.TEXT;
	}

	// --- Dessin --------------------------------------------------------------------------------------------

	/** Dessine le bandeau, les boutons et l'infobulle sous la souris, panneau en ({@code left}, {@code top}). */
	public void extract(GuiGraphicsExtractor graphics, Font font, int left, int top, int mouseX, int mouseY) {
		this.left = left;
		this.top = top;
		if (showsNotice()) {
			extractNotice(graphics, font, left + area.x(), top + area.y(), mouseX, mouseY);
		}
		for (Button button : buttons) {
			if (!offers(button.op())) {
				continue;
			}
			int x = left + button.x();
			int y = top + button.y();
			LogicUi.button(graphics, font, x, y, button.width(), HEIGHT, Component.translatable(button.key()), mouseX, mouseY, false, active(button.op()));
			if (LogicUi.inside(x, y, button.width(), HEIGHT, mouseX, mouseY)) {
				tooltip(graphics, font, tooltip(button.op()), mouseX, mouseY);
			}
		}
	}

	/** Bandeau : creux à liseré de couleur, texte centré en hauteur. */
	private void extractNotice(GuiGraphicsExtractor graphics, Font font, int x, int y, int mouseX, int mouseY) {
		graphics.fill(x, y, x + area.width(), y + area.height(), LogicUi.PANEL_INSET);
		graphics.fill(x, y, x + 2, y + area.height(), notice.color());
		List<FormattedText> lines = font.splitIgnoringLanguage(notice.text(), area.textWidth());
		int shown = Math.min(area.lines(), lines.size());
		int textY = y + (area.height() - shown * LINE_HEIGHT + 2) / 2;
		for (int i = 0; i < shown; i++) {
			String line = lines.get(i).getString();
			boolean cut = i == area.lines() - 1 && lines.size() > area.lines();
			graphics.text(font, cut ? LogicUi.trim(font, line + "…", area.textWidth()) : line, x + 4, textY, notice.color(), false);
			textY += LINE_HEIGHT;
		}
		if (lines.size() > area.lines() && LogicUi.inside(x, y, area.width(), area.height(), mouseX, mouseY)) {
			tooltip(graphics, font, List.of(notice.text()), mouseX, mouseY);
		}
	}

	/** Infobulle de ces textes, chacun à la ligne, à la largeur de celles des boutons ; rien sans texte. */
	static void tooltip(GuiGraphicsExtractor graphics, Font font, List<Component> texts, int mouseX, int mouseY) {
		List<FormattedCharSequence> lines = new ArrayList<>();
		for (Component text : texts) {
			lines.addAll(font.split(text, TOOLTIP_WIDTH));
		}
		if (!lines.isEmpty()) {
			graphics.setTooltipForNextFrame(font, lines, mouseX, mouseY);
		}
	}

	private List<Component> tooltip(Op op) {
		return switch (op) {
			case COPY -> List.of(Component.translatable("gui.spacecraft.config.copy_tip"));
			case PASTE -> pasteTooltip();
			case APPLY_ALL -> List.of(Component.translatable("gui.spacecraft.config.apply_all_tip", String.join(", ", fieldNames(sharedFields))),
				keptText(ownNames()));
		};
	}

	/** « Coller » : ce qu'il reporte, rôle propre compris, et ce qu'il fait de plus ; ou pourquoi il est grisé. */
	private List<Component> pasteTooltip() {
		if (!canPaste()) {
			return List.of(Component.translatable(ClientBlockScreens.copiedBlock().isEmpty() ? "gui.spacecraft.config.nothing_copied"
				: "gui.spacecraft.config.paste_other_type"));
		}
		List<Component> lines = new ArrayList<>();
		lines.add(Component.translatable("gui.spacecraft.config.paste_tip"));
		List<String> own = ownNames();
		if (!own.isEmpty()) {
			lines.add(Component.translatable("gui.spacecraft.config.paste_own", String.join(", ", own)));
		}
		if (!pasteNote.isEmpty()) {
			lines.add(Component.translatable(pasteNote).withStyle(ChatFormatting.GOLD));
		}
		lines.add(keptText(List.of()));
		return lines;
	}

	/** Ce que chaque bloc garde pour lui : nom, groupes, marche/arrêt s'il en a une, et ces réglages. */
	private Component keptText(List<String> names) {
		List<String> kept = new ArrayList<>();
		kept.add(inSentence("gui.spacecraft.config.name"));
		kept.add(inSentence("gui.spacecraft.config.groups"));
		if (state.getBooleanOr(BlockConfigService.ON_OFF, true)) {
			kept.add(inSentence("gui.spacecraft.config.enabled"));
		}
		kept.addAll(names);
		return Component.translatable("gui.spacecraft.config.kept", String.join(", ", kept)).withStyle(ChatFormatting.GRAY);
	}

	/** Réglages que seul « Coller » reporte : champs, puis ceux qui n'en sont pas (listes d'actions, filtre…). */
	private List<String> ownNames() {
		List<String> names = new ArrayList<>(fieldNames(ownFields));
		ownExtra.forEach(key -> names.add(inSentence(key)));
		return names;
	}

	/** Noms de ces champs, dans l'ordre de l'écran. */
	private List<String> fieldNames(int[] ids) {
		return fields.stream().filter(field -> Arrays.stream(ids).anyMatch(id -> id == field.id())).map(field -> inSentence(field.key())).toList();
	}

	/** Libellé à glisser dans une phrase : sans son unité entre parenthèses ni ses deux-points, initiale en minuscule. */
	private static String inSentence(String key) {
		String label = Component.translatable(key).getString().replaceFirst("\\s*(\\([^)]*\\)|:)$", "");
		return label.isEmpty() ? label : label.substring(0, 1).toLowerCase(Locale.ROOT) + label.substring(1);
	}

	// --- Tests ---------------------------------------------------------------------------------------------

	/** Texte entier du bandeau affiché, ou null (tests). */
	public @Nullable Component notice() {
		return showsNotice() ? notice.text() : null;
	}

	/** Centre du bouton de cette opération, en coordonnées de l'écran du jeu ; null s'il n'est pas affiché (tests). */
	public int @Nullable [] buttonCenter(Op op) {
		for (Button button : buttons) {
			if (button.op() == op && offers(op)) {
				return new int[] {left + button.x() + button.width() / 2, top + button.y() + HEIGHT / 2};
			}
		}
		return null;
	}

	/** Largeur du bouton de cette opération (tests). */
	public static int buttonWidth(Op op) {
		return op == Op.APPLY_ALL ? APPLY_WIDTH : BUTTON_WIDTH;
	}
}
