package com.spacecraft.client.render.connected;

import com.spacecraft.client.paint.ClientWorldPaint;
import com.spacecraft.paint.Paint;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Peintures des blocs d'une vue de maillage. Une vue qui porte les siennes (vaisseau, aperçu) l'implémente ; toute autre vue est celle du
 * monde ({@link ClientWorldPaint}).
 */
public interface PaintView {
	/** Peinture ({@link Paint}) du bloc {@code pos}, dans les coordonnées de la vue. */
	int paint(BlockPos pos);

	/** Un bloc au moins est-il peint ? Faux : {@link #paint} n'est jamais appelé. */
	boolean painted();

	PaintView WORLD = new PaintView() {
		@Override
		public int paint(BlockPos pos) {
			return ClientWorldPaint.get(pos);
		}

		@Override
		public boolean painted() {
			return ClientWorldPaint.any();
		}
	};

	/** Peintures de {@code level}, ou null s'il n'y en a aucune : les blocs sont alors dessinés sans jamais en chercher. */
	static @Nullable PaintView of(BlockAndTintGetter level) {
		PaintView view = level instanceof PaintView own ? own : WORLD;
		return view.painted() ? view : null;
	}
}
