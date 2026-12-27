package com.spacecraft.client.preview;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.composition.BlueprintComposition;
import com.spacecraft.blueprint.preview.CompositionGrid;
import com.spacecraft.blueprint.preview.PreviewCamera;
import com.spacecraft.blueprint.preview.PreviewLayout;
import com.spacecraft.client.mixin.AbstractContainerScreenAccessor;
import com.spacecraft.network.payload.BlueprintPreviewShowPayload;
import java.util.Optional;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Panneau de l'aperçu 3D des plans (P9_DESIGN §9.9), à droite de la fenêtre d'un conteneur ({@link PreviewLayout}). Accroché à
 * tout écran de conteneur par {@link BlueprintPreviewClient} ; il ne dessine rien et laisse passer la souris tant que l'aperçu en
 * cours ne vise pas le menu de l'écran.
 *
 * <p><b>Dessin.</b> Fenêtre au style des conteneurs du jeu (gris, bord noir aux coins coupés, relief), qui prolonge celle de
 * l'hôtel des ventes : en-tête avec le nom du plan (tronqué) et le nombre de blocs ; vue 3D en creux sur fond sombre, rendue en
 * « picture in picture » ({@link BlueprintPreviewPipRenderer}), avec le nombre de parties mobiles s'il y en a (P9_DESIGN §9.12) ; pied
 * avec les dimensions du tout, remplacées par l'astuce des gestes quand la souris survole la vue. À la place de la maquette : « Chargement… » (plan pas encore reçu), « Préparation… » (maillage en
 * construction), « Trop détaillé » (plus de {@value PreviewMesh#MAX_QUADS} quads) ou le statut envoyé par le serveur
 * (introuvable, trop grand, occupé). « Occupé » garde la maquette si le plan est déjà gardé par le client.
 *
 * <p><b>Composition</b> ({@link CompositionView}). Dès que le plan est là (et que le serveur ne le refuse pas) : bande des rôles
 * de ses blocs sous la vue, et bouton bascule à droite de l'en-tête, qui remplace la vue 3D par la grille des blocs du plan
 * (et inversement). La grille se referme quand un autre plan s'affiche. Le nombre de blocs de l'en-tête, survolé, donne les composants
 * à souder pour tout le plan.
 *
 * <p><b>Souris.</b> Un appui dans le panneau est avalé, et le relâchement du même bouton aussi, où qu'il ait lieu, même si
 * l'aperçu disparaît entre-temps : le jeu ne voit ni l'un ni l'autre. Sans cela, un relâchement hors de la fenêtre, objet porté,
 * deviendrait un clic « hors fenêtre » envoyé au serveur, qui jetterait l'objet ou le poserait dans une case. Un relâchement dans
 * le panneau dont l'appui n'y était pas reste au jeu, qui finit son geste comme sans panneau (répartition d'objets sur les cases
 * survolées) : avalé, il laisserait le jeu au milieu d'un glisser. Dans la vue 3D : glisser pour tourner, molette pour le zoom,
 * double-clic pour revenir au départ ({@link PreviewCamera}) ; dans la grille : molette pour défiler. Le bouton bascule agit à
 * l'appui (gauche), avalé comme les autres. Hors du panneau, rien ne change.
 */
public final class PreviewPanel {
	/** Fond, relief et bord des fenêtres de conteneur du jeu. */
	static final int BACKGROUND = 0xFFC6C6C6;
	static final int HIGHLIGHT = 0xFFFFFFFF;
	static final int SHADOW = 0xFF555555;
	static final int BORDER = 0xFF000000;
	/** Texte des fenêtres du jeu (titres) et texte secondaire. */
	static final int TITLE = 0xFF404040;
	static final int LABEL = 0xFF5E5E5E;
	/** Creux de la vue : fond sombre en dégradé (la maquette ressort), relief inversé comme une case. */
	static final int VIEW_TOP = 0xFF2A2F38;
	static final int VIEW_BOTTOM = 0xFF151820;
	static final int VIEW_SHADOW = 0xFF373737;
	static final int VIEW_TEXT = 0xFFC6CBD3;
	static final int WARNING = 0xFFE8B04A;

	/**
	 * Boutons dont l'appui a été avalé par le panneau (bit {@code 1 << bouton}) : leur relâchement l'est aussi. Ne dépend ni de
	 * la disposition ni de l'aperçu ; remis à zéro quand l'écran se ferme (un écran neuf ignore déjà son premier relâchement).
	 */
	private static int held;

	private PreviewPanel() {
	}

	static void attach(AbstractContainerScreen<?> screen) {
		ScreenEvents.afterExtract(screen).register((current, graphics, mouseX, mouseY, partialTick) -> extract(screen, graphics, mouseX, mouseY));
		ScreenEvents.remove(screen).register(current -> {
			held = 0;
			BlueprintPreviewClient.camera().release(Util.getMillis());
		});
		ScreenMouseEvents.allowMouseClick(screen).register((current, event) -> {
			Optional<PreviewLayout> layout = layout(screen);
			if (layout.isEmpty() || !layout.get().contains(event.x(), event.y())) {
				return true;
			}
			held |= bit(event.button());
			if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
				BlueprintComposition composition = composition(screen);
				if (composition != null && CompositionView.inButton(layout.get(), event.x(), event.y())) {
					BlueprintPreviewClient.showComposition(!BlueprintPreviewClient.compositionShown());
					CompositionView.click();
				} else if (layout.get().inView(event.x(), event.y()) && !(composition != null && BlueprintPreviewClient.compositionShown())) {
					BlueprintPreviewClient.camera().press(Util.getMillis());
				}
			}
			return false;
		});
		ScreenMouseEvents.allowMouseDrag(screen).register((current, event, dx, dy) -> {
			if ((held & bit(event.button())) == 0) {
				return true;
			}
			if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
				BlueprintPreviewClient.camera().drag(dx, dy, Util.getMillis());
			}
			return false;
		});
		ScreenMouseEvents.allowMouseRelease(screen).register((current, event) -> {
			int bit = bit(event.button());
			if ((held & bit) == 0) {
				return true;
			}
			held &= ~bit;
			if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
				BlueprintPreviewClient.camera().release(Util.getMillis());
			}
			return false;
		});
		ScreenMouseEvents.allowMouseScroll(screen).register((current, mouseX, mouseY, horizontal, vertical) -> {
			Optional<PreviewLayout> layout = layout(screen);
			if (layout.isEmpty() || !layout.get().contains(mouseX, mouseY)) {
				return true;
			}
			if (layout.get().inView(mouseX, mouseY)) {
				BlueprintComposition composition = composition(screen);
				if (composition != null && BlueprintPreviewClient.compositionShown()) {
					int rows = BlueprintPreviewClient.scrollRows(vertical);
					if (rows != 0) {
						CompositionGrid grid = CompositionGrid.in(layout.get());
						int count = composition.entries().size();
						int scroll = grid.clampScroll(BlueprintPreviewClient.compositionScroll(), count);
						BlueprintPreviewClient.scrollComposition(grid.clampScroll(scroll + rows, count));
					}
				} else {
					BlueprintPreviewClient.camera().scroll(vertical, Util.getMillis());
				}
			}
			return false;
		});
	}

	/** Bit du bouton dans {@link #held} ; 0 pour un bouton hors de 0 à 31 (jamais retenu). */
	private static int bit(int button) {
		return button >= 0 && button < Integer.SIZE ? 1 << button : 0;
	}

	/** Le point est-il sur le panneau de cet écran, ou entre lui et la fenêtre ? Le jeu n'y jette rien ({@code AbstractContainerScreenMixin}). */
	public static boolean shields(AbstractContainerScreen<?> screen, double mouseX, double mouseY) {
		return layout(screen).filter(layout -> layout.shields(mouseX, mouseY)).isPresent();
	}

	/** Un appui du panneau attend son relâchement (tests). */
	public static boolean holding() {
		return held != 0;
	}

	/**
	 * Composition du plan de l'aperçu de cet écran, ou null tant qu'elle ne s'affiche pas (pas d'aperçu, plan pas encore reçu,
	 * refus du serveur, calcul en cours) : la bande, le bouton et la grille n'existent qu'avec elle.
	 */
	public static @Nullable BlueprintComposition composition(AbstractContainerScreen<?> screen) {
		BlueprintPreviewClient.Target target = BlueprintPreviewClient.target(screen.getMenu().containerId);
		if (target == null) {
			return null;
		}
		BlueprintData plan = BlueprintPreviewClient.plan(target.planId());
		return plan != null && status(target, plan) == null ? BlueprintPreviewClient.composition(plan) : null;
	}

	/** Disposition du panneau de cet écran s'il affiche un aperçu et qu'il y a la place, sinon vide. */
	public static Optional<PreviewLayout> layout(AbstractContainerScreen<?> screen) {
		if (BlueprintPreviewClient.target(screen.getMenu().containerId) == null) {
			return Optional.empty();
		}
		AbstractContainerScreenAccessor accessor = (AbstractContainerScreenAccessor) screen;
		return PreviewLayout.compute(screen.width, screen.height, accessor.spacecraft$leftPos(), accessor.spacecraft$topPos(),
			accessor.spacecraft$imageWidth(), accessor.spacecraft$imageHeight());
	}

	private static void extract(AbstractContainerScreen<?> screen, GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		BlueprintPreviewClient.Target target = BlueprintPreviewClient.target(screen.getMenu().containerId);
		Optional<PreviewLayout> found = layout(screen);
		if (target == null || found.isEmpty()) {
			return;
		}
		PreviewLayout layout = found.get();
		Font font = Minecraft.getInstance().font;
		CompositionView.beginFrame();
		frame(graphics, layout);
		int textWidth = layout.width() - 2 * PreviewLayout.PADDING - 2;
		int left = layout.x() + PreviewLayout.PADDING + 1;

		BlueprintData plan = BlueprintPreviewClient.plan(target.planId());
		Component status = status(target, plan);
		BlueprintComposition composition = status == null && plan != null ? BlueprintPreviewClient.composition(plan) : null;
		boolean grid = composition != null && BlueprintPreviewClient.compositionShown();
		int headerWidth = composition != null ? textWidth - CompositionView.BUTTON - 2 : textWidth;
		graphics.text(font, ellipsize(font, target.name(), headerWidth), left, layout.y() + 5, TITLE, false);
		graphics.text(font, ellipsize(font, CompositionView.blocks(target.blocks()).getString(), headerWidth), left, layout.y() + 14, LABEL, false);
		if (composition != null) {
			CompositionView.button(graphics, font, layout, grid, mouseX, mouseY);
			CompositionView.band(graphics, font, layout, composition, mouseX, mouseY);
			if (mouseX >= left && mouseX < left + headerWidth && mouseY >= layout.y() + 13 && mouseY < layout.y() + PreviewLayout.HEADER) {
				CompositionView.components(composition);
			}
		}

		// Attente (chargement, préparation) en texte clair ; refus et limites en couleur d'alerte.
		int color = target.status() == BlueprintPreviewShowPayload.Status.OK ? VIEW_TEXT : WARNING;
		if (grid) {
			// La grille remplace la vue 3D ; le maillage se prépare quand même, pour un retour à la 3D sans attente.
			PreviewMeshes.get(plan);
			int scroll = BlueprintPreviewClient.compositionScroll();
			int clamped = CompositionView.grid(graphics, font, layout, composition, scroll, mouseX, mouseY);
			if (clamped != scroll) {
				BlueprintPreviewClient.scrollComposition(clamped);
			}
		} else if (status == null && plan != null) {
			PreviewMesh mesh = PreviewMeshes.get(plan);
			color = VIEW_TEXT;
			if (mesh == null) {
				status = Component.translatable("gui.spacecraft.blueprint_preview.building");
			} else if (mesh.tooDetailed()) {
				status = Component.translatable("gui.spacecraft.blueprint_preview.too_detailed");
				color = WARNING;
			} else {
				long now = Util.getMillis();
				PreviewCamera camera = BlueprintPreviewClient.camera();
				camera.advance(now);
				int x0 = layout.viewX();
				int y0 = layout.viewY();
				graphics.guiRenderState.addPicturesInPictureState(new BlueprintPreviewRenderState(mesh, camera.view(now, mesh.quadCount()), x0, y0,
					x0 + layout.viewSize(), y0 + layout.viewSize(), graphics.scissorStack.peek()));
				if (!plan.parts().isEmpty()) {
					graphics.text(font, ellipsize(font, parts(plan.parts().size()).getString(), layout.viewSize() - 6), x0 + 3, y0 + 3, VIEW_TEXT, true);
				}
			}
		}
		if (status != null) {
			centered(graphics, font, status, layout, color);
		}

		Component footer;
		if (grid) {
			footer = layout.inView(mouseX, mouseY) && CompositionView.scrollable(layout, composition)
				? Component.translatable("gui.spacecraft.blueprint_preview.hint_grid")
				: dimensions(plan);
		} else {
			footer = status == null && layout.inView(mouseX, mouseY) && !BlueprintPreviewClient.camera().dragging()
				? hint(font, textWidth)
				: plan != null ? dimensions(plan) : null;
		}
		if (footer != null) {
			graphics.text(font, ellipsize(font, footer.getString(), textWidth), left, layout.footerY() + 3, LABEL, false);
		}
		CompositionView.drawTooltip(graphics, font, mouseX, mouseY);
	}

	/** Fenêtre vide au style des conteneurs du jeu (aussi celle des conteneurs reliés, {@code client/linked}). */
	public static void window(GuiGraphicsExtractor graphics, int x0, int y0, int width, int height) {
		int x1 = x0 + width;
		int y1 = y0 + height;
		// Bord noir aux coins coupés, fond, relief (clair en haut à gauche, sombre en bas à droite).
		graphics.fill(x0 + 1, y0, x1 - 1, y0 + 1, BORDER);
		graphics.fill(x0 + 1, y1 - 1, x1 - 1, y1, BORDER);
		graphics.fill(x0, y0 + 1, x0 + 1, y1 - 1, BORDER);
		graphics.fill(x1 - 1, y0 + 1, x1, y1 - 1, BORDER);
		graphics.fill(x0 + 1, y0 + 1, x1 - 1, y1 - 1, BACKGROUND);
		graphics.fill(x0 + 1, y0 + 1, x1 - 2, y0 + 2, HIGHLIGHT);
		graphics.fill(x0 + 1, y0 + 2, x0 + 2, y1 - 2, HIGHLIGHT);
		graphics.fill(x0 + 2, y1 - 2, x1 - 1, y1 - 1, SHADOW);
		graphics.fill(x1 - 2, y0 + 2, x1 - 1, y1 - 2, SHADOW);
	}

	/** Fenêtre au style des conteneurs du jeu et creux de la vue. */
	static void frame(GuiGraphicsExtractor graphics, PreviewLayout layout) {
		window(graphics, layout.x(), layout.y(), layout.width(), layout.height());
		// Creux de la vue, comme une case : ombre en haut à gauche, lumière en bas à droite, fond sombre en dégradé.
		int vx0 = layout.viewX();
		int vy0 = layout.viewY();
		int vx1 = vx0 + layout.viewSize();
		int vy1 = vy0 + layout.viewSize();
		graphics.fill(vx0 - 1, vy0 - 1, vx1, vy0, VIEW_SHADOW);
		graphics.fill(vx0 - 1, vy0, vx0, vy1, VIEW_SHADOW);
		graphics.fill(vx0, vy1, vx1 + 1, vy1 + 1, HIGHLIGHT);
		graphics.fill(vx1, vy0 - 1, vx1 + 1, vy1, HIGHLIGHT);
		graphics.fillGradient(vx0, vy0, vx1, vy1, VIEW_TOP, VIEW_BOTTOM);
	}

	/**
	 * Message affiché à la place de la maquette, ou null quand elle peut s'afficher (maillage prêt ou en préparation). « Occupé »
	 * n'empêche pas d'afficher un plan que le client a déjà gardé.
	 */
	static @Nullable Component status(BlueprintPreviewClient.Target target, @Nullable BlueprintData plan) {
		return switch (target.status()) {
			case NOT_FOUND -> Component.translatable("gui.spacecraft.blueprint_preview.not_found");
			case UNUSABLE -> Component.translatable("gui.spacecraft.blueprint_preview.unusable");
			case BUSY -> plan == null ? Component.translatable("gui.spacecraft.blueprint_preview.busy") : null;
			case OK -> plan == null ? Component.translatable("gui.spacecraft.blueprint_preview.loading") : null;
		};
	}

	/** Astuce des gestes : en entier si elle tient, sinon en court. */
	static Component hint(Font font, int width) {
		Component full = Component.translatable("gui.spacecraft.blueprint_preview.hint");
		return font.width(full) <= width ? full : Component.translatable("gui.spacecraft.blueprint_preview.hint_short");
	}

	/** « dont n parties mobiles » : elles sont dans le nombre de blocs de l'en-tête. */
	static Component parts(int count) {
		return count == 1 ? Component.translatable("gui.spacecraft.blueprint_preview.moving_parts_one")
			: Component.translatable("gui.spacecraft.blueprint_preview.moving_parts", count);
	}

	/** « L × H × P » du plan (boîte des blocs, parties mobiles au repos comprises). */
	static Component dimensions(BlueprintData plan) {
		BoundingBox box = plan.restBounds();
		return Component.translatable("gui.spacecraft.blueprint_preview.dimensions", box.getXSpan(), box.getYSpan(), box.getZSpan());
	}

	/** Texte centré dans la vue, coupé en lignes à sa largeur. */
	static void centered(GuiGraphicsExtractor graphics, Font font, Component text, PreviewLayout layout, int color) {
		var lines = font.split(text, Math.max(16, layout.viewSize() - 8));
		int y = layout.viewY() + (layout.viewSize() - lines.size() * font.lineHeight) / 2;
		for (var line : lines) {
			graphics.text(font, line, layout.viewX() + (layout.viewSize() - font.width(line)) / 2, y, color, false);
			y += font.lineHeight;
		}
	}

	/** {@code text} tronqué avec « … » pour tenir dans {@code width} px. */
	static String ellipsize(Font font, String text, int width) {
		if (font.width(text) <= width) {
			return text;
		}
		return font.plainSubstrByWidth(text, Math.max(0, width - font.width("…"))) + "…";
	}
}
