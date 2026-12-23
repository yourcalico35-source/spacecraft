package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.renderer.SubmitNodeCollector;
import org.jspecify.annotations.Nullable;

/**
 * Point d'accroche du rendu des pièces animées des vaisseaux (P9_DESIGN §4.7, lot S) : tube de piston (lot 1), tête de
 * tourelle (lot 4), plus tard flammes de propulseur. Appelé une fois par vaisseau et par image dans
 * {@code ShipEntityRenderer} : {@link ShipPartRenderer#extract} pendant l'extraction (fil de rendu, pose interpolée déjà
 * dans l'état), {@link ShipPartRenderer#submit} dans le repère local du vaisseau déjà poussé (origine = origine locale des
 * blocs). Vide au lot S. Enregistrement à l'initialisation du client.
 */
public final class ShipPartRenderers {
	/**
	 * Rendu d'une sorte de pièce.
	 *
	 * @param <D> données extraites pour une image (immuables : le rappel de géométrie s'exécute plus tard dans l'image)
	 */
	public interface ShipPartRenderer<D> {
		/** Données de l'image pour ce vaisseau, ou null s'il n'a aucune pièce de cette sorte. */
		@Nullable D extract(ShipEntity ship, ShipRenderState state, float partialTicks);

		/** Émission dans le repère local du vaisseau. */
		void submit(D data, ShipRenderState state, PoseStack poseStack, SubmitNodeCollector collector);
	}

	/** Données extraites et leur rendu. */
	public record Extracted<D>(ShipPartRenderer<D> renderer, D data) {
		void submit(ShipRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
			renderer.submit(data, state, poseStack, collector);
		}
	}

	private static final List<ShipPartRenderer<?>> RENDERERS = new CopyOnWriteArrayList<>();

	private ShipPartRenderers() {
	}

	public static void register(ShipPartRenderer<?> renderer) {
		RENDERERS.add(renderer);
	}

	/** Extraction de toutes les sortes de pièces pour ce vaisseau (liste vide sans rendu enregistré). */
	static List<Extracted<?>> extract(ShipEntity ship, ShipRenderState state, float partialTicks) {
		if (RENDERERS.isEmpty()) {
			return List.of();
		}
		List<Extracted<?>> parts = new ArrayList<>();
		for (ShipPartRenderer<?> renderer : RENDERERS) {
			addExtracted(parts, renderer, ship, state, partialTicks);
		}
		return parts;
	}

	private static <D> void addExtracted(List<Extracted<?>> parts, ShipPartRenderer<D> renderer, ShipEntity ship, ShipRenderState state,
			float partialTicks) {
		D data = renderer.extract(ship, state, partialTicks);
		if (data != null) {
			parts.add(new Extracted<>(renderer, data));
		}
	}

	/** Émission de toutes les pièces extraites, repère local du vaisseau déjà poussé. */
	static void submit(ShipRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
		for (Extracted<?> part : state.parts) {
			part.submit(state, poseStack, collector);
		}
	}
}
