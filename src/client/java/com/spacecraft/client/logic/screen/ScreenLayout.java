package com.spacecraft.client.logic.screen;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.spacecraft.logic.screen.ScreenNotice;
import com.spacecraft.logic.screen.ScreenSize;
import com.spacecraft.script.ScreenPage;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Page d'un écran mise en page une fois pour toutes (SCREENS_DESIGN §2 et §4) : glyphes déjà placés, rangés par {@link RenderType}, et
 * rectangles des barres et du bandeau. Repère : points de police, origine au coin haut gauche de la dalle vue de face, y vers le bas.
 *
 * <ul>
 *   <li>Une ligne de taille n occupe n rangées ; trop large, elle est coupée et finit par « … ». Le serveur ne connaît pas la largeur des
 *       caractères : la coupure se fait ici.</li>
 *   <li>L'encre d'une ligne ne sort jamais de ses rangées : du haut d'un « É » au bas d'un « ç », un caractère du jeu fait 12 points, pour
 *       une rangée de 10. Le texte est donc dessiné aux 10/12 de sa taille, partout pareil ({@link #TEXT_SCALE}).</li>
 *   <li>Bandeau : la page est grisée, et les lignes qu'il couvrirait ne sont pas dessinées.</li>
 * </ul>
 * Immuable. Les glyphes pointent vers les textures de la police : à refaire quand elle est rechargée ({@link ClientScreens#forgetLayouts}).
 */
final class ScreenLayout {
	/** Marge à gauche et à droite. */
	private static final int MARGIN = 2;
	/** Boîte des caractères du jeu, une capitale sans accent allant de 0 à 7 : l'accent monte à −3, la cédille descend à 9. */
	private static final float INK_ABOVE = 3.0F;
	private static final float INK_HEIGHT = 12.0F;
	/** Échelle d'un texte de taille 1, et descente de sa ligne de base : sa boîte fait juste une rangée. */
	private static final float TEXT_SCALE = ScreenSize.ROW / INK_HEIGHT;
	private static final float TEXT_DROP = INK_ABOVE * TEXT_SCALE;
	/** Vide au-dessus et au-dessous d'une barre, dans ses rangées. */
	private static final float BAR_GAP = 1.5F;
	/** Vide au-dessus et au-dessous du texte du bandeau. */
	private static final int NOTICE_GAP = 1;
	private static final int BAR_BACKGROUND = 0xFF293847;
	/** Bandeau : fond et texte, programme arrêté puis en erreur. */
	private static final int STOPPED_BACKGROUND = 0xFFE8A020;
	private static final int STOPPED_TEXT = 0xFF1E1608;
	private static final int ERROR_BACKGROUND = 0xFFC8281E;
	private static final int ERROR_TEXT = 0xFFFFFFFF;
	/** Avance vers le lecteur du remplissage d'une barre, puis du texte, sur les fonds : assez pour que la profondeur les départage. */
	private static final float FILL_DEPTH = 0.1F;
	private static final float TEXT_DEPTH = 0.2F;
	/** Part de sa couleur que perd une page grisée, et sa luminosité. */
	private static final float GREYING = 0.8F;
	private static final float GREYED_BRIGHTNESS = 0.5F;

	/** Glyphes d'une ligne, dans l'échelle de la ligne. */
	private record Run(float x, float y, float scale, List<TextRenderable> glyphs) {
	}

	private record Rect(float left, float top, float right, float bottom, float depth, int color) {
	}

	private final Map<RenderType, List<Run>> runs = new IdentityHashMap<>();
	private final List<Rect> rects = new ArrayList<>();
	private final Font font;
	private int glyphs;

	private ScreenLayout(Font font) {
		this.font = font;
	}

	static ScreenLayout of(ScreenPage page, ScreenNotice notice, ScreenSize size, Font font) {
		ScreenLayout layout = new ScreenLayout(font);
		boolean greyed = notice != ScreenNotice.NONE;
		int bottom = greyed ? layout.addNotice(notice, size) : size.height();
		layout.addPage(page, size, bottom, greyed);
		return layout;
	}

	/** Glyphes et rectangles à dessiner : le poids de l'écran dans le plafond d'une image. */
	int quads() {
		return glyphs + rects.size();
	}

	/** Types de rendu de la page : autant d'appels de dessin, communs à tous les écrans. */
	void addTypes(Set<RenderType> types) {
		types.addAll(runs.keySet());
		if (!rects.isEmpty()) {
			types.add(RenderTypes.textBackground());
		}
	}

	private void addPage(ScreenPage page, ScreenSize size, int bottom, boolean greyed) {
		int width = size.width() - 2 * MARGIN;
		// Ce que les rangées laissent de la dalle est partagé entre le haut et le bas.
		float lineBottom = (size.height() - size.rows() * ScreenSize.ROW) / 2.0F;
		int rows = 0;
		for (ScreenPage.Line line : page.lines()) {
			float top = lineBottom;
			lineBottom += line.size() * ScreenSize.ROW;
			rows += line.size();
			if (rows > size.rows() || lineBottom > bottom) {
				// Lignes sous le bandeau ; ou page plus haute que l'écran, que le serveur n'enverrait pas.
				return;
			}
			int color = color(line.color(), greyed);
			switch (line) {
				case ScreenPage.Bar bar -> {
					float barTop = top + BAR_GAP;
					float barBottom = lineBottom - BAR_GAP;
					rects.add(new Rect(MARGIN, barTop, MARGIN + width, barBottom, 0.0F, greyed ? grey(BAR_BACKGROUND) : BAR_BACKGROUND));
					if (bar.level() > 0) {
						float filled = (width - 2) * bar.level() / (float) ScreenPage.FULL_BAR;
						rects.add(new Rect(MARGIN + 1, barTop + 1, MARGIN + 1 + filled, barBottom - 1, FILL_DEPTH, color));
					}
				}
				case ScreenPage.Text text -> addRun(MARGIN, top, text.size(), prepare(cut(text.text(), room(width, text.size())), color));
			}
		}
	}

	/** Points de police, à l'échelle 1, qui tiennent dans {@code width} points de la dalle à cette taille de texte. */
	private static int room(int width, int size) {
		return (int) (width / (size * TEXT_SCALE));
	}

	/** Bandeau en bas de la dalle, sur une ligne ou replié ; en grand si le texte tient sur une ligne. Rend le haut du bandeau. */
	private int addNotice(ScreenNotice notice, ScreenSize size) {
		Component text = Component.translatable(notice.textKey());
		int width = size.width() - 2 * MARGIN;
		int textSize = size == ScreenSize.LARGE && font.width(text) <= room(width, 2) ? 2 : 1;
		List<FormattedCharSequence> lines = font.split(text, room(width, textSize));
		int top = size.height() - lines.size() * textSize * ScreenSize.ROW - 2 * NOTICE_GAP;
		boolean error = notice == ScreenNotice.ERROR;
		rects.add(new Rect(0, top, size.width(), size.height(), 0.0F, error ? ERROR_BACKGROUND : STOPPED_BACKGROUND));
		for (int i = 0; i < lines.size(); i++) {
			float x = (size.width() - font.width(lines.get(i)) * textSize * TEXT_SCALE) / 2.0F;
			addRun(x, top + NOTICE_GAP + i * textSize * ScreenSize.ROW, textSize, prepare(lines.get(i), error ? ERROR_TEXT : STOPPED_TEXT));
		}
		return top;
	}

	/** Ligne de texte de taille {@code size}, dont les rangées commencent en {@code top}. */
	private void addRun(float x, float top, int size, List<TextRenderable> prepared) {
		Map<RenderType, List<TextRenderable>> byType = new IdentityHashMap<>();
		for (TextRenderable glyph : prepared) {
			byType.computeIfAbsent(glyph.renderType(Font.DisplayMode.POLYGON_OFFSET), key -> new ArrayList<>()).add(glyph);
		}
		byType.forEach((type, glyphs) -> runs.computeIfAbsent(type, key -> new ArrayList<>()).add(new Run(x, top + size * TEXT_DROP,
			size * TEXT_SCALE, glyphs)));
		glyphs += prepared.size();
	}

	/** Texte d'une ligne coupé à {@code width} points. */
	private FormattedCharSequence cut(String text, int width) {
		FormattedCharSequence whole = visual(text);
		if (font.width(whole) <= width) {
			return whole;
		}
		return visual(font.getSplitter().plainHeadByWidth(text, width - font.width("…"), Style.EMPTY) + "…");
	}

	/** Suite de caractères dans l'ordre d'affichage : jamais par {@code prepareText(String)}, qui interprète « § ». */
	private static FormattedCharSequence visual(String text) {
		return Component.literal(text).getVisualOrderText();
	}

	private List<TextRenderable> prepare(FormattedCharSequence text, int color) {
		List<TextRenderable> prepared = new ArrayList<>();
		font.prepareText(text, 0.0F, 0.0F, color, false, false, 0).visit(new Font.GlyphVisitor() {
			@Override
			public void acceptRenderable(TextRenderable renderable) {
				prepared.add(renderable);
			}
		});
		return prepared;
	}

	private static int color(ScreenPage.Color color, boolean greyed) {
		int argb = switch (color) {
			case WHITE -> 0xFFEEF2F5;
			case GRAY -> 0xFF96A2AC;
			case RED -> 0xFFFF5A4C;
			case ORANGE -> 0xFFFFA240;
			case YELLOW -> 0xFFFFD654;
			case GREEN -> 0xFF62E27A;
			case CYAN -> 0xFF68DCF0;
			case BLUE -> 0xFF609CFF;
		};
		return greyed ? grey(argb) : argb;
	}

	private static int grey(int color) {
		return ARGB.scaleRGB(ARGB.srgbLerp(GREYING, color, ARGB.greyscale(color)), GREYED_BRIGHTNESS);
	}

	/** Émet les sommets de ce type de rendu ; {@code pose} : repère de la page, z vers le lecteur. */
	void render(RenderType type, Matrix4fc pose, VertexConsumer buffer) {
		if (type == RenderTypes.textBackground()) {
			for (Rect rect : rects) {
				vertex(pose, buffer, rect.left(), rect.top(), rect);
				vertex(pose, buffer, rect.left(), rect.bottom(), rect);
				vertex(pose, buffer, rect.right(), rect.bottom(), rect);
				vertex(pose, buffer, rect.right(), rect.top(), rect);
			}
			return;
		}
		List<Run> typed = runs.get(type);
		if (typed == null) {
			return;
		}
		Matrix4f scaled = new Matrix4f();
		for (Run run : typed) {
			scaled.set(pose).translate(run.x(), run.y(), TEXT_DEPTH).scale(run.scale(), run.scale(), 1.0F);
			for (TextRenderable glyph : run.glyphs()) {
				glyph.render(scaled, buffer, LightCoordsUtil.FULL_BRIGHT, true);
			}
		}
	}

	private static void vertex(Matrix4fc pose, VertexConsumer buffer, float x, float y, Rect rect) {
		buffer.addVertex(pose, x, y, rect.depth()).setColor(rect.color()).setLight(LightCoordsUtil.FULL_BRIGHT);
	}
}
