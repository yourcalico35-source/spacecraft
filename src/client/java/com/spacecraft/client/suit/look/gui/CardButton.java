package com.spacecraft.client.suit.look.gui;

import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.suit.look.Thumbnail;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Vignette : l'image de la pièce. Son nom s'écrit en haut de la colonne au survol, sans rien cacher. */
final class CardButton extends FlatButton {
	/** Voile d'une vignette qu'on ne peut pas choisir : le fond, presque opaque. */
	private static final int SHADE = 0xB022262B;

	private final String place;
	private final String emptySign;
	private final Supplier<Thumbnail.@Nullable Subject> subject;
	private final BooleanSupplier allowed;

	/**
	 * @param place     nom de l'emplacement de la vignette : la même image y est réutilisée d'une ouverture à l'autre
	 * @param emptySign ce qui s'affiche quand il n'y a rien à montrer
	 * @param allowed   faux : la vignette s'assombrit et ne se clique pas
	 */
	CardButton(int x, int y, int width, int height, Component name, String place, String emptySign, Supplier<Thumbnail.@Nullable Subject> subject,
		BooleanSupplier lit, BooleanSupplier allowed, Runnable action) {
		super(x, y, width, height, name, lit, action);
		this.place = place;
		this.emptySign = emptySign;
		this.subject = subject;
		this.allowed = allowed;
	}

	@Override
	protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		active = allowed.getAsBoolean();
		frame(graphics);
		Thumbnail.Subject shown = subject.get();
		int w = width - 2;
		int h = height - 2;
		if (shown == null) {
			int color = isLit() ? LogicUi.AMBER : LogicUi.TEXT_DIM;
			label(graphics, Component.literal(emptySign), getX() + 3, getY() + (height - 7) / 2, width - 6, color, false);
			return;
		}
		@Nullable Identifier image = Thumbnail.get(place, shown, w, h);
		if (image != null) {
			graphics.blit(RenderPipelines.GUI_TEXTURED, image, getX() + 1, getY() + 1, 0, 0, w, h, w, h);
		}
		if (!active) {
			graphics.fill(getX() + 1, getY() + 1, getRight() - 1, getBottom() - 1, SHADE);
		}
	}
}
