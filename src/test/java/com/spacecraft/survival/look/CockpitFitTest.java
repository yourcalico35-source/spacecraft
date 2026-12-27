package com.spacecraft.survival.look;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.client.suit.look.model.CockpitFit;
import com.spacecraft.client.suit.look.model.PieceModel;
import com.spacecraft.client.suit.look.model.Quad;
import com.spacecraft.client.suit.look.model.SuitModels;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleFunction;
import org.junit.jupiter.api.Test;

/**
 * Tenues au poste de pilotage fermé : tassées, elles ne dépassent pas l'armure de Minecraft (1 px autour du membre, 0,1 px près), dont
 * {@code CockpitBodyClientGameTest} mesure la place dans la coque. Sans cela, des antennes passaient au-dessus du toit.
 */
class CockpitFitTest {
	private static final double ARMOR = 1.0 + 0.1;

	private static List<Quad> quads(SuitSlot slot, int model) {
		PieceModel piece = SuitModels.get(slot, model);
		List<Quad> quads = new ArrayList<>();
		for (PieceModel.Part part : List.of(piece.fixed(), piece.moving(), piece.folding().formed())) {
			quads.addAll(part.solid());
			quads.addAll(part.glass());
		}
		return quads;
	}

	private static double max(List<Quad> quads, ToDoubleFunction<float[]> value) {
		double max = Double.NEGATIVE_INFINITY;
		for (Quad quad : quads) {
			for (int corner = 0; corner < 4; corner++) {
				max = Math.max(max, value.applyAsDouble(new float[] {quad.x(corner), quad.y(corner), quad.z(corner)}));
			}
		}
		return max * 16.0;
	}

	@Test
	void everyPieceFitsWhereArmorDoes() {
		for (SuitSlot slot : SuitSlot.ALL) {
			if (slot == SuitSlot.BACKPACK || slot == SuitSlot.ACCESSORY) {
				continue;
			}
			CockpitFit fit = CockpitFit.of(slot);
			// La tête compte ses cheveux dans le membre : 0,5 px de moins à laisser.
			double room = slot == SuitSlot.HELMET ? ARMOR - 0.5 : ARMOR;
			for (int model = 0; model < slot.models(); model++) {
				List<Quad> quads = quads(slot, model);
				double[] over = {fit.minX() - -max(quads, c -> -fit.x(c[0])), max(quads, c -> fit.x(c[0])) - fit.maxX(),
					max(quads, c -> fit.y(c[1])) - fit.maxY(), fit.minZ() - -max(quads, c -> -fit.z(c[2])), max(quads, c -> fit.z(c[2])) - fit.maxZ()};
				for (double side : over) {
					assertTrue(side <= room, String.format(Locale.ROOT, "%s %d dépasse du membre de %.2f px", slot, model, side));
				}
				// Vers le haut, la coque laisse 3,5 px au-dessus de la tête, et les épaules ont toute la hauteur de la vitre.
				double up = fit.minY() - -max(quads, c -> -fit.y(c[1]));
				assertTrue(up <= 1.5, String.format(Locale.ROOT, "%s %d dépasse vers le haut de %.2f px", slot, model, up));
			}
		}
	}

	@Test
	void reliefKeepsItsOrder() {
		CockpitFit head = CockpitFit.of(SuitSlot.HELMET);
		assertEquals(0.2F, head.x(0.2F), "à l'intérieur du membre, rien ne bouge");
		float before = Float.NEGATIVE_INFINITY;
		for (float x = -1.0F; x <= 1.0F; x += 0.01F) {
			assertTrue(head.x(x) > before, "ordre des reliefs perdu à " + x);
			before = head.x(x);
		}
	}
}
