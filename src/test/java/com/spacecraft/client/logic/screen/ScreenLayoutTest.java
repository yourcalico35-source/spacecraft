package com.spacecraft.client.logic.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.font.GlyphInfo;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.spacecraft.logic.screen.ScreenNotice;
import com.spacecraft.logic.screen.ScreenSize;
import com.spacecraft.script.ScreenPage;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.client.gui.font.glyphs.EffectGlyph;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * Mise en page d'un écran : l'encre d'une ligne reste dans ses rangées, à toutes les tailles et à toutes les places, avec ou sans bandeau.
 * Chaque caractère de la police de test remplit la plus haute boîte des polices du jeu : du haut d'un « É » au bas d'un « ç ».
 */
class ScreenLayoutTest {
	private static final float INK_TOP = -3.0F;
	private static final float INK_BOTTOM = 9.0F;
	private static final float ADVANCE = 6.0F;
	private static final float EPSILON = 1.0e-3F;

	/** Rectangle dessiné, en points de police. */
	private record Quad(float left, float top, float right, float bottom, float depth) {
	}

	/** Caractère de test, sa ligne de base comme dans le jeu. */
	private record Ink(float x, float y) implements TextRenderable.Styled {
		private static final RenderType TYPE = RenderTypes.text(Identifier.withDefaultNamespace("font/essai"));

		@Override
		public void render(Matrix4fc pose, VertexConsumer buffer, int packedLightCoords, boolean flat) {
			buffer.addVertex(pose, left(), top(), 0.0F);
			buffer.addVertex(pose, left(), bottom(), 0.0F);
			buffer.addVertex(pose, right(), bottom(), 0.0F);
			buffer.addVertex(pose, right(), top(), 0.0F);
		}

		@Override
		public RenderType renderType(Font.DisplayMode displayMode) {
			return TYPE;
		}

		@Override
		public GpuTextureView textureView() {
			throw new UnsupportedOperationException();
		}

		@Override
		public RenderPipeline guiPipeline() {
			throw new UnsupportedOperationException();
		}

		@Override
		public Style style() {
			return Style.EMPTY;
		}

		@Override
		public float left() {
			return x;
		}

		@Override
		public float top() {
			return y + INK_TOP;
		}

		@Override
		public float right() {
			return x + ADVANCE - 1.0F;
		}

		@Override
		public float bottom() {
			return y + INK_BOTTOM;
		}
	}

	private static final BakedGlyph GLYPH = new BakedGlyph() {
		@Override
		public GlyphInfo info() {
			return GlyphInfo.simple(ADVANCE);
		}

		@Override
		public TextRenderable.Styled createGlyph(float x, float y, int color, int shadowColor, Style style, float boldOffset, float shadowOffset) {
			return new Ink(x, y);
		}
	};

	private static final Font FONT = new Font(new Font.Provider() {
		@Override
		public GlyphSource glyphs(FontDescription font) {
			return new GlyphSource() {
				@Override
				public BakedGlyph getGlyph(int codepoint) {
					return GLYPH;
				}

				@Override
				public BakedGlyph getRandomGlyph(RandomSource random, int width) {
					return GLYPH;
				}
			};
		}

		@Override
		public EffectGlyph effect() {
			throw new UnsupportedOperationException();
		}
	});

	/** Garde les quadrilatères émis. */
	private static final class Recorder implements VertexConsumer {
		final List<Quad> quads = new ArrayList<>();
		private final List<Vector3f> corners = new ArrayList<>();

		@Override
		public VertexConsumer addVertex(float x, float y, float z) {
			corners.add(new Vector3f(x, y, z));
			if (corners.size() == 4) {
				Vector3f first = corners.getFirst();
				Vector3f opposite = corners.get(2);
				quads.add(new Quad(first.x, first.y, opposite.x, opposite.y, first.z));
				corners.clear();
			}
			return this;
		}

		@Override
		public VertexConsumer setColor(int r, int g, int b, int a) {
			return this;
		}

		@Override
		public VertexConsumer setColor(int color) {
			return this;
		}

		@Override
		public VertexConsumer setUv(float u, float v) {
			return this;
		}

		@Override
		public VertexConsumer setUv1(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setUv2(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setNormal(float x, float y, float z) {
			return this;
		}

		@Override
		public VertexConsumer setLineWidth(float width) {
			return this;
		}
	}

	private static List<Quad> quads(ScreenLayout layout, boolean backgrounds) {
		Set<RenderType> types = Collections.newSetFromMap(new IdentityHashMap<>());
		layout.addTypes(types);
		Recorder recorder = new Recorder();
		for (RenderType type : types) {
			if (type == RenderTypes.textBackground() == backgrounds) {
				layout.render(type, new Matrix4f(), recorder);
			}
		}
		return recorder.quads;
	}

	private static ScreenPage.Text text(String text, int size) {
		return new ScreenPage.Text(text, size, ScreenPage.Color.WHITE);
	}

	/** Lignes de remplissage de {@code rows} rangées : du texte ou des barres. */
	private static void fill(List<ScreenPage.Line> lines, int rows, boolean bars) {
		for (int i = 0; i < rows; i++) {
			lines.add(bars ? new ScreenPage.Bar(500, 1, ScreenPage.Color.GREEN) : text("Çà", 1));
		}
	}

	/** Bande de chaque ligne dessinée hors du bandeau, de haut en bas ; deux lignes confondues n'en font qu'une. */
	private static List<Quad> bands(ScreenLayout layout, float noticeTop) {
		List<Quad> bands = new ArrayList<>();
		List<Quad> drawn = new ArrayList<>(quads(layout, false));
		// Le remplissage d'une barre est dans son fond.
		quads(layout, true).stream().filter(quad -> quad.depth() == 0.0F && quad.left() > 0.0F).forEach(drawn::add);
		for (Quad quad : drawn) {
			if (quad.top() < noticeTop - EPSILON && bands.stream().noneMatch(band -> Math.abs(band.top() - quad.top()) < EPSILON
				&& Math.abs(band.bottom() - quad.bottom()) < EPSILON)) {
				bands.add(quad);
			}
		}
		bands.sort(Comparator.comparingDouble(Quad::top));
		return bands;
	}

	private static void assertApart(List<Quad> bands, float bottom, String label) {
		float previous = 0.0F;
		for (Quad band : bands) {
			assertTrue(band.top() >= previous - EPSILON, label + " : une ligne commence à " + band.top() + ", au-dessus de " + previous);
			previous = band.bottom();
		}
		assertTrue(previous <= bottom + EPSILON, label + " : l'encre descend à " + previous + ", limite " + bottom);
	}

	/** La boîte de la police de test contient celles de toutes les polices du jeu, « É » et « ç » compris. */
	@Test
	void gameGlyphsFitTheTestBox() throws IOException {
		float top = 0.0F;
		float bottom = 0.0F;
		try (InputStream file = Font.class.getResourceAsStream("/assets/minecraft/font/include/default.json")) {
			assertNotNull(file, "police du jeu absente");
			JsonObject json = JsonParser.parseReader(new InputStreamReader(file, StandardCharsets.UTF_8)).getAsJsonObject();
			for (JsonElement element : json.getAsJsonArray("providers")) {
				JsonObject provider = element.getAsJsonObject();
				if (provider.get("type").getAsString().equals("bitmap")) {
					int height = provider.has("height") ? provider.get("height").getAsInt() : 8;
					// Le haut d'une capitale sans accent est à 0, sa base à 7.
					float glyphTop = 7.0F - provider.get("ascent").getAsInt();
					top = Math.min(top, glyphTop);
					bottom = Math.max(bottom, glyphTop + height);
				}
			}
		}
		assertEquals(INK_TOP, top, "haut des caractères du jeu");
		assertEquals(INK_BOTTOM, bottom, "bas des caractères du jeu");
	}

	/** Un titre de chaque taille à chaque place, entre des lignes ou des barres : ni chevauchement, ni encre hors de la dalle. */
	@Test
	void inkStaysInItsLineAtEverySizeAndPlace() {
		int pages = 0;
		for (ScreenSize screen : ScreenSize.values()) {
			for (int size = 1; size <= 3; size++) {
				for (int above = 0; above + size <= screen.rows(); above++) {
					for (boolean bars : new boolean[] {false, true}) {
						List<ScreenPage.Line> lines = new ArrayList<>();
						fill(lines, above, bars);
						lines.add(text("Énergie", size));
						fill(lines, screen.rows() - above - size, bars);
						String label = screen + ", taille " + size + " après " + above + (bars ? " barres" : " lignes");
						List<Quad> bands = bands(ScreenLayout.of(new ScreenPage(lines), ScreenNotice.NONE, screen, FONT), Float.MAX_VALUE);
						assertApart(bands, screen.height(), label);
						assertEquals(lines.size(), bands.size(), label + " : lignes dessinées");
						pages++;
					}
				}
			}
		}
		assertEquals(2 * (8 + 7 + 6 + 8 + 7 + 6 + 18 + 17 + 16), pages, "pages essayées");
	}

	/** Sous le bandeau, aucune ligne de la page ; ses propres lignes tiennent dans son fond, sans se toucher. */
	@Test
	void noticeAndPageNeverOverlap() {
		for (ScreenSize screen : ScreenSize.values()) {
			for (ScreenNotice notice : List.of(ScreenNotice.STOPPED, ScreenNotice.ERROR)) {
				for (int size = 1; size <= 3; size++) {
					List<ScreenPage.Line> lines = new ArrayList<>(Collections.nCopies(screen.rows() / size, text("Énergie", size)));
					ScreenLayout layout = ScreenLayout.of(new ScreenPage(lines), notice, screen, FONT);
					String label = screen + ", " + notice + ", taille " + size;
					Quad background = quads(layout, true).stream().filter(quad -> quad.left() == 0.0F).findFirst().orElseThrow();
					assertEquals(screen.height(), background.bottom(), EPSILON, label + " : bandeau en bas");
					List<Quad> page = bands(layout, background.top());
					assertApart(page, background.top(), label);
					assertTrue(!page.isEmpty(), label + " : page entièrement cachée");
					List<Quad> written = bands(layout, Float.MAX_VALUE).stream().filter(band -> band.top() >= background.top() - EPSILON).toList();
					assertTrue(!written.isEmpty(), label + " : bandeau sans texte");
					assertApart(written, background.bottom(), label + ", bandeau");
				}
			}
		}
	}

	/** Une ligne trop longue est coupée à la largeur de la dalle, à toutes les tailles. */
	@Test
	void longLinesAreCutAtTheEdge() {
		for (ScreenSize screen : ScreenSize.values()) {
			for (int size = 1; size <= 3; size++) {
				List<Quad> ink = quads(ScreenLayout.of(new ScreenPage(List.of(text("É".repeat(64), size))), ScreenNotice.NONE, screen, FONT), false);
				float right = (float) ink.stream().mapToDouble(Quad::right).max().orElseThrow();
				float letter = ink.getFirst().right() - ink.getFirst().left();
				String label = screen + ", taille " + size;
				assertTrue(right <= screen.width(), label + " : encre jusqu'à " + right);
				assertTrue(ink.size() == 64 || right >= screen.width() - 3.0F * letter, label + " : coupée trop tôt, à " + right);
			}
		}
	}
}
