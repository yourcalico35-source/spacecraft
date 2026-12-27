package com.spacecraft.client.logic;

import com.spacecraft.client.sound.UiSounds;
import com.spacecraft.script.ScriptCompiler;
import com.spacecraft.script.ScriptSyntax;
import java.util.ArrayDeque;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

/**
 * Éditeur de code du bloc programmable (P9, lot 6) : texte sans retour à la ligne automatique (défilement horizontal),
 * numéros de ligne, coloration syntaxique ({@link ScriptSyntax}), ligne d'erreur soulignée en rouge, sélection au clavier
 * et à la souris, presse-papiers, annulation, indentation automatique ({@code then}, {@code do}, {@code else} ajoutent un
 * niveau), tabulation en deux espaces. Bornes de la source respectées à la saisie et au collage (caractères, lignes).
 */
public class CodeEditor extends AbstractWidget {
	private static final int LINE_HEIGHT = 10;
	private static final int GUTTER = 24;
	private static final int PAD = 3;
	private static final int UNDO_MAX = 200;
	/** Défilement par cran de molette : lignes, et pixels avec Maj. */
	private static final double WHEEL_LINES = 3.0;
	private static final double WHEEL_PIXELS = 18.0;
	private static final int BACKGROUND = 0xFF14171B;
	private static final int GUTTER_FILL = 0xFF1B1F24;
	private static final int GUTTER_TEXT = 0xFF5E6873;
	private static final int ERROR_FILL = 0x50E5583F;
	private static final int ERROR_TEXT = 0xFFE5583F;
	private static final int CURRENT_LINE = 0x14FFFFFF;
	private static final int SELECTION = 0x8054B8E2;
	private static final int CURSOR = 0xFFFFD27A;

	private record Snapshot(String text, int cursor) {
	}

	private final Font font;
	private String text = "";
	private int[] lineStarts = {0};
	private int cursor;
	/** Ancre de la sélection (-1 : aucune). */
	private int anchor = -1;
	private int scrollLine;
	private int scrollX;
	/** Fractions de cran pas encore utilisées (pavé tactile, molette peu sensible), verticale et horizontale. */
	private double wheelY;
	private double wheelX;
	/** Abscisse voulue pour haut / bas (pixels), -1 : celle du curseur. */
	private int wantedX = -1;
	private int maxChars = 8_000;
	private int maxLines = 400;
	private int errorLine = -1;
	private long blink = Util.getMillis();
	private Consumer<String> onChange = text -> {
	};
	private final ArrayDeque<Snapshot> undo = new ArrayDeque<>();
	private final ArrayDeque<Snapshot> redo = new ArrayDeque<>();

	public CodeEditor(Font font, int x, int y, int width, int height) {
		super(x, y, width, height, Component.translatable("gui.spacecraft.program.editor"));
		this.font = font;
	}

	// --- Contenu ---------------------------------------------------------------------------------------------------

	public String getText() {
		return text;
	}

	/** Remplace tout le texte (source reçue du serveur) ; l'historique d'annulation est vidé. */
	public void setText(String value) {
		text = clean(value);
		if (text.length() > maxChars) {
			text = text.substring(0, maxChars);
		}
		undo.clear();
		redo.clear();
		cursor = Math.min(cursor, text.length());
		anchor = -1;
		reindex();
		ensureCursorVisible();
	}

	public void setLimits(int maxChars, int maxLines) {
		this.maxChars = Math.max(1, maxChars);
		this.maxLines = Math.max(1, maxLines);
	}

	public void setOnChange(Consumer<String> onChange) {
		this.onChange = onChange;
	}

	/** Ligne d'erreur à souligner (1-based), -1 : aucune. */
	public void setErrorLine(int line) {
		errorLine = line;
	}

	/** Place le curseur au début de la ligne {@code line} (1-based) et la rend visible. */
	public void goToLine(int line) {
		int index = Math.clamp(line - 1, 0, lineStarts.length - 1);
		cursor = lineStarts[index];
		anchor = -1;
		ensureCursorVisible();
	}

	/** Ligne du curseur (1-based). */
	public int cursorLine() {
		return lineOf(cursor) + 1;
	}

	public int lineCount() {
		return lineStarts.length;
	}

	/** Insère un texte au curseur (remplace la sélection). */
	public void insert(String value) {
		replaceSelection(value);
	}

	private static String clean(String value) {
		StringBuilder out = new StringBuilder(value.length());
		String normalized = value.replace("\r\n", "\n").replace('\r', '\n');
		for (int i = 0; i < normalized.length(); i++) {
			char c = normalized.charAt(i);
			if (c == '\t') {
				out.append("  ");
			} else if (c == '\n' || c >= 0x20 && c != 0x7F && c != '§') {
				out.append(c);
			}
		}
		return out.toString();
	}

	private void reindex() {
		int count = 1;
		for (int i = 0; i < text.length(); i++) {
			if (text.charAt(i) == '\n') {
				count++;
			}
		}
		int[] starts = new int[count];
		int line = 1;
		for (int i = 0; i < text.length(); i++) {
			if (text.charAt(i) == '\n') {
				starts[line++] = i + 1;
			}
		}
		lineStarts = starts;
	}

	private int lineOf(int index) {
		int low = 0;
		int high = lineStarts.length - 1;
		while (low < high) {
			int mid = (low + high + 1) >>> 1;
			if (lineStarts[mid] <= index) {
				low = mid;
			} else {
				high = mid - 1;
			}
		}
		return low;
	}

	private int lineEnd(int line) {
		return line + 1 < lineStarts.length ? lineStarts[line + 1] - 1 : text.length();
	}

	private String lineText(int line) {
		return text.substring(lineStarts[line], lineEnd(line));
	}

	private boolean hasSelection() {
		return anchor >= 0 && anchor != cursor;
	}

	private int selectionStart() {
		return hasSelection() ? Math.min(anchor, cursor) : cursor;
	}

	private int selectionEnd() {
		return hasSelection() ? Math.max(anchor, cursor) : cursor;
	}

	// --- Modifications ---------------------------------------------------------------------------------------------

	private void remember() {
		undo.addLast(new Snapshot(text, cursor));
		if (undo.size() > UNDO_MAX) {
			undo.removeFirst();
		}
		redo.clear();
	}

	/** Remplace la sélection par {@code value} (nettoyé, coupé aux bornes) ; faux si rien ne change. */
	private boolean replaceSelection(String value) {
		String insert = clean(value);
		int start = selectionStart();
		int end = selectionEnd();
		int room = maxChars - (text.length() - (end - start));
		if (insert.length() > room) {
			insert = insert.substring(0, Math.max(0, room));
		}
		String candidate = text.substring(0, start) + insert + text.substring(end);
		if (ScriptCompiler.lineCount(candidate) > maxLines && ScriptCompiler.lineCount(candidate) > lineStarts.length) {
			return false;
		}
		if (insert.isEmpty() && start == end) {
			return false;
		}
		remember();
		text = candidate;
		cursor = start + insert.length();
		anchor = -1;
		changed();
		return true;
	}

	private void changed() {
		reindex();
		wantedX = -1;
		blink = Util.getMillis();
		ensureCursorVisible();
		onChange.accept(text);
	}

	private void deleteRange(int start, int end) {
		if (start >= end) {
			return;
		}
		remember();
		text = text.substring(0, start) + text.substring(end);
		cursor = start;
		anchor = -1;
		changed();
	}

	private void restore(ArrayDeque<Snapshot> from, ArrayDeque<Snapshot> to) {
		Snapshot snapshot = from.pollLast();
		if (snapshot == null) {
			return;
		}
		to.addLast(new Snapshot(text, cursor));
		text = snapshot.text();
		cursor = Math.min(snapshot.cursor(), text.length());
		anchor = -1;
		reindex();
		ensureCursorVisible();
		onChange.accept(text);
	}

	private static boolean isWord(char c) {
		return Character.isLetterOrDigit(c) || c == '_';
	}

	private int wordLeft(int index) {
		int i = index;
		while (i > 0 && !isWord(text.charAt(i - 1))) {
			i--;
		}
		while (i > 0 && isWord(text.charAt(i - 1))) {
			i--;
		}
		return i;
	}

	private int wordRight(int index) {
		int i = index;
		while (i < text.length() && !isWord(text.charAt(i))) {
			i++;
		}
		while (i < text.length() && isWord(text.charAt(i))) {
			i++;
		}
		return i;
	}

	/** Retour à la ligne : même indentation, un niveau de plus après {@code then}, {@code do} ou {@code else}. */
	private void newline() {
		int line = lineOf(cursor);
		String current = text.substring(lineStarts[line], cursor);
		int indent = 0;
		while (indent < current.length() && current.charAt(indent) == ' ') {
			indent++;
		}
		String trimmed = current.strip();
		int comment = trimmed.indexOf('#');
		if (comment >= 0) {
			trimmed = trimmed.substring(0, comment).strip();
		}
		if (trimmed.endsWith(" then") || trimmed.endsWith(" do") || trimmed.equals("else") || trimmed.endsWith(" else")) {
			indent += 2;
		}
		replaceSelection("\n" + " ".repeat(indent));
	}

	// --- Déplacements ----------------------------------------------------------------------------------------------

	private void moveTo(int index, boolean select) {
		if (select) {
			if (anchor < 0) {
				anchor = cursor;
			}
		} else {
			anchor = -1;
		}
		cursor = Math.clamp(index, 0, text.length());
		blink = Util.getMillis();
		ensureCursorVisible();
	}

	private int xOf(int index) {
		int line = lineOf(index);
		return font.width(text.substring(lineStarts[line], index));
	}

	/** Index de la ligne {@code line} le plus proche de l'abscisse {@code x} (pixels, depuis le début du texte). */
	private int indexAt(int line, int x) {
		int start = lineStarts[line];
		int end = lineEnd(line);
		int best = start;
		int previous = 0;
		for (int i = start; i < end; i++) {
			int width = font.width(text.substring(start, i + 1));
			if (x < (previous + width) / 2.0) {
				return i;
			}
			previous = width;
			best = i + 1;
		}
		return best;
	}

	private void moveVertical(int lines, boolean select) {
		int line = lineOf(cursor);
		if (wantedX < 0) {
			wantedX = xOf(cursor);
		}
		int target = Math.clamp(line + lines, 0, lineStarts.length - 1);
		int keep = wantedX;
		moveTo(target == line && lines < 0 ? 0 : target == line && lines > 0 ? text.length() : indexAt(target, keep), select);
		wantedX = keep;
	}

	private int visibleLines() {
		return Math.max(1, (height - 2 * PAD) / LINE_HEIGHT);
	}

	private int textWidth() {
		return width - GUTTER - 2 * PAD - 3;
	}

	private void ensureCursorVisible() {
		int line = lineOf(cursor);
		if (line < scrollLine) {
			scrollLine = line;
		} else if (line >= scrollLine + visibleLines()) {
			scrollLine = line - visibleLines() + 1;
		}
		scrollLine = Math.clamp(scrollLine, 0, Math.max(0, lineStarts.length - visibleLines()));
		int x = xOf(cursor);
		if (x - scrollX > textWidth() - 4) {
			scrollX = x - textWidth() + 12;
		} else if (x < scrollX) {
			scrollX = Math.max(0, x - 12);
		}
	}

	// --- Entrées ---------------------------------------------------------------------------------------------------

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (!isFocused()) {
			return false;
		}
		Minecraft minecraft = Minecraft.getInstance();
		boolean shift = shiftDown(event);
		boolean control = controlDown(event);
		boolean plain = !shift && !event.hasAltDown();
		if (control && plain && event.key() == GLFW.GLFW_KEY_A) {
			anchor = 0;
			cursor = text.length();
			return true;
		}
		if (control && plain && event.key() == GLFW.GLFW_KEY_C) {
			if (hasSelection()) {
				minecraft.keyboardHandler.setClipboard(text.substring(selectionStart(), selectionEnd()));
			}
			return true;
		}
		if (control && plain && event.key() == GLFW.GLFW_KEY_X) {
			if (hasSelection()) {
				minecraft.keyboardHandler.setClipboard(text.substring(selectionStart(), selectionEnd()));
				deleteRange(selectionStart(), selectionEnd());
			}
			return true;
		}
		if (control && plain && event.key() == GLFW.GLFW_KEY_V) {
			replaceSelection(minecraft.keyboardHandler.getClipboard());
			return true;
		}
		if (control && event.key() == GLFW.GLFW_KEY_Z) {
			if (shift) {
				restore(redo, undo);
			} else {
				restore(undo, redo);
			}
			return true;
		}
		if (control && event.key() == GLFW.GLFW_KEY_Y) {
			restore(redo, undo);
			return true;
		}
		switch (event.key()) {
			case GLFW.GLFW_KEY_BACKSPACE -> {
				if (hasSelection()) {
					deleteRange(selectionStart(), selectionEnd());
				} else if (cursor > 0) {
					deleteRange(control ? wordLeft(cursor) : cursor - 1, cursor);
				}
			}
			case GLFW.GLFW_KEY_DELETE -> {
				if (hasSelection()) {
					deleteRange(selectionStart(), selectionEnd());
				} else if (cursor < text.length()) {
					deleteRange(cursor, control ? wordRight(cursor) : cursor + 1);
				}
			}
			case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> newline();
			case GLFW.GLFW_KEY_TAB -> {
				if (shift) {
					int start = lineStarts[lineOf(cursor)];
					int spaces = 0;
					while (spaces < 2 && start + spaces < text.length() && text.charAt(start + spaces) == ' ') {
						spaces++;
					}
					if (spaces > 0) {
						int keep = cursor;
						deleteRange(start, start + spaces);
						cursor = Math.max(start, keep - spaces);
					}
				} else {
					replaceSelection("  ");
				}
			}
			case GLFW.GLFW_KEY_LEFT -> {
				if (hasSelection() && !shift) {
					moveTo(selectionStart(), false);
				} else {
					moveTo(control ? wordLeft(cursor) : cursor - 1, shift);
				}
				wantedX = -1;
			}
			case GLFW.GLFW_KEY_RIGHT -> {
				if (hasSelection() && !shift) {
					moveTo(selectionEnd(), false);
				} else {
					moveTo(control ? wordRight(cursor) : cursor + 1, shift);
				}
				wantedX = -1;
			}
			case GLFW.GLFW_KEY_UP -> moveVertical(-1, shift);
			case GLFW.GLFW_KEY_DOWN -> moveVertical(1, shift);
			case GLFW.GLFW_KEY_PAGE_UP -> moveVertical(-visibleLines(), shift);
			case GLFW.GLFW_KEY_PAGE_DOWN -> moveVertical(visibleLines(), shift);
			case GLFW.GLFW_KEY_HOME -> {
				if (control) {
					moveTo(0, shift);
				} else {
					int start = lineStarts[lineOf(cursor)];
					int first = start;
					while (first < lineEnd(lineOf(cursor)) && text.charAt(first) == ' ') {
						first++;
					}
					moveTo(cursor == first ? start : first, shift);
				}
				wantedX = -1;
			}
			case GLFW.GLFW_KEY_END -> {
				moveTo(control ? text.length() : lineEnd(lineOf(cursor)), shift);
				wantedX = -1;
			}
			default -> {
				// Toute autre touche reste dans l'éditeur (pas d'inventaire, pas de barre d'objets) ; Échap est traitée par
				// l'écran avant nous.
			}
		}
		return true;
	}

	/**
	 * Modificateurs d'une touche : ceux de l'évènement, ou l'état du clavier (les entrées simulées des tests client ne
	 * portent pas de modificateurs).
	 */
	static boolean controlDown(KeyEvent event) {
		return event.hasControlDownWithQuirk() || Minecraft.getInstance().hasControlDown();
	}

	static boolean shiftDown(KeyEvent event) {
		return event.hasShiftDown() || Minecraft.getInstance().hasShiftDown();
	}

	@Override
	public boolean charTyped(CharacterEvent event) {
		if (!isFocused() || !event.isAllowedChatCharacter()) {
			return false;
		}
		if (replaceSelection(event.codepointAsString())) {
			dedentClosingKeyword();
		}
		return true;
	}

	/** {@code end}, {@code else}, {@code elif} tapés seuls en début de ligne reculent d'un niveau (deux espaces). */
	private void dedentClosingKeyword() {
		int line = lineOf(cursor);
		int start = lineStarts[line];
		String before = text.substring(start, cursor);
		String word = before.strip();
		if (cursor != lineEnd(line) || !before.startsWith("  ") || !(word.equals("end") || word.equals("else") || word.equals("elif"))) {
			return;
		}
		int keep = cursor;
		text = text.substring(0, start) + text.substring(start + 2);
		cursor = keep - 2;
		changed();
	}

	private int indexAtMouse(double mouseX, double mouseY) {
		int line = Math.clamp(scrollLine + (int) Math.floor((mouseY - getY() - PAD) / LINE_HEIGHT), 0, lineStarts.length - 1);
		int x = (int) Math.round(mouseX - getX() - GUTTER - PAD) + scrollX;
		return indexAt(line, Math.max(0, x));
	}

	@Override
	public void playDownSound(SoundManager sounds) {
		UiSounds.click(sounds);
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubleClick) {
		int index = indexAtMouse(event.x(), event.y());
		if (doubleClick) {
			int start = index;
			while (start > 0 && isWord(text.charAt(start - 1))) {
				start--;
			}
			int end = index;
			while (end < text.length() && isWord(text.charAt(end))) {
				end++;
			}
			anchor = start;
			cursor = end;
		} else {
			moveTo(index, event.hasShiftDown());
		}
		wantedX = -1;
	}

	@Override
	protected void onDrag(MouseButtonEvent event, double dx, double dy) {
		if (anchor < 0) {
			anchor = cursor;
		}
		cursor = indexAtMouse(event.x(), event.y());
		ensureCursorVisible();
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollXAmount, double scrollYAmount) {
		if (!isMouseOver(mouseX, mouseY)) {
			return false;
		}
		if (scrollXAmount != 0.0 || Minecraft.getInstance().hasShiftDown()) {
			wheelX += (scrollXAmount != 0.0 ? scrollXAmount : scrollYAmount) * WHEEL_PIXELS;
			int pixels = (int) wheelX;
			wheelX -= pixels;
			scrollX = Math.clamp(scrollX - pixels, 0, Math.max(scrollX, longestLine() - textWidth() + 12));
		} else {
			wheelY += scrollYAmount * WHEEL_LINES;
			int lines = (int) wheelY;
			wheelY -= lines;
			scrollLine = Math.clamp(scrollLine - lines, 0, Math.max(0, lineStarts.length - visibleLines()));
		}
		return true;
	}

	/** Largeur de la plus longue ligne (pixels) : borne du défilement horizontal. */
	private int longestLine() {
		int longest = 0;
		for (int line = 0; line < lineStarts.length; line++) {
			longest = Math.max(longest, font.width(lineText(line)));
		}
		return longest;
	}

	/** Première ligne affichée, à partir de 1 (tests). */
	public int firstVisibleLine() {
		return scrollLine + 1;
	}

	/** Décalage horizontal du texte, en pixels d'interface (tests). */
	public int horizontalScroll() {
		return scrollX;
	}

	@Override
	public void setFocused(boolean focused) {
		super.setFocused(focused);
		if (focused) {
			blink = Util.getMillis();
		}
		Minecraft.getInstance().onTextInputFocusChange(this, focused);
	}

	// --- Dessin ----------------------------------------------------------------------------------------------------

	private static int color(ScriptSyntax.Kind kind) {
		return switch (kind) {
			case KEYWORD -> 0xFFFFB000;
			case LITERAL -> 0xFFC792EA;
			case BUILTIN -> 0xFF54B8E2;
			case NUMBER -> 0xFFB5E08A;
			case STRING -> 0xFFE8A06A;
			case COMMENT -> 0xFF6E7781;
			case OPERATOR -> 0xFFAAB2BA;
			case TEXT -> 0xFFDCE1E6;
		};
	}

	@Override
	protected void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		int x = getX();
		int y = getY();
		graphics.fill(x - 1, y - 1, x + width + 1, y + height + 1, isFocused() ? 0xFF7A5A12 : 0xFF121417);
		graphics.fill(x, y, x + width, y + height, BACKGROUND);
		graphics.fill(x, y, x + GUTTER, y + height, GUTTER_FILL);
		int textLeft = x + GUTTER + PAD;
		int cursorLine = lineOf(cursor);
		int first = scrollLine;
		int last = Math.min(lineStarts.length - 1, scrollLine + visibleLines() - 1);
		for (int line = first; line <= last; line++) {
			int ly = y + PAD + (line - scrollLine) * LINE_HEIGHT;
			boolean error = line + 1 == errorLine;
			if (error) {
				graphics.fill(x + GUTTER, ly - 1, x + width, ly + LINE_HEIGHT - 1, ERROR_FILL);
			} else if (line == cursorLine && isFocused()) {
				graphics.fill(x + GUTTER, ly - 1, x + width, ly + LINE_HEIGHT - 1, CURRENT_LINE);
			}
			String number = Integer.toString(line + 1);
			graphics.text(font, number, x + GUTTER - 3 - font.width(number), ly, error ? ERROR_TEXT : line == cursorLine ? 0xFFAAB2BA : GUTTER_TEXT,
				false);
		}
		graphics.enableScissor(x + GUTTER + 1, y + 1, x + width - 1, y + height - 1);
		int selStart = selectionStart();
		int selEnd = selectionEnd();
		for (int line = first; line <= last; line++) {
			int ly = y + PAD + (line - scrollLine) * LINE_HEIGHT;
			int start = lineStarts[line];
			int end = lineEnd(line);
			String content = text.substring(start, end);
			if (hasSelection() && selStart <= end && selEnd >= start) {
				int a = Math.max(selStart, start) - start;
				int b = Math.min(selEnd, end) - start;
				int x0 = textLeft - scrollX + font.width(content.substring(0, a));
				int x1 = textLeft - scrollX + font.width(content.substring(0, b)) + (selEnd > end ? 3 : 0);
				graphics.fill(x0, ly - 1, Math.max(x0 + 1, x1), ly + LINE_HEIGHT - 1, SELECTION);
			}
			int dx = textLeft - scrollX;
			for (ScriptSyntax.Span span : ScriptSyntax.highlight(content)) {
				String part = content.substring(span.start(), span.end());
				int partWidth = font.width(part);
				if (dx + partWidth >= x + GUTTER && dx <= x + width) {
					graphics.text(font, part, dx, ly, color(span.kind()), false);
				}
				dx += partWidth;
			}
		}
		if (isFocused() && (Util.getMillis() - blink) / 500 % 2 == 0 && cursorLine >= first && cursorLine <= last) {
			int cx = textLeft - scrollX + xOf(cursor);
			int cy = y + PAD + (cursorLine - scrollLine) * LINE_HEIGHT;
			graphics.fill(cx, cy - 1, cx + 1, cy + LINE_HEIGHT - 1, CURSOR);
		}
		graphics.disableScissor();
		if (lineStarts.length > visibleLines()) {
			LogicUi.scrollbar(graphics, x + width - 3, y + 2, height - 4, scrollLine, visibleLines(), lineStarts.length);
		}
		if (isHovered()) {
			graphics.requestCursor(com.mojang.blaze3d.platform.cursor.CursorTypes.IBEAM);
		}
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		output.add(NarratedElementType.TITLE, Component.translatable("gui.narrate.editBox", getMessage(), text));
	}
}
