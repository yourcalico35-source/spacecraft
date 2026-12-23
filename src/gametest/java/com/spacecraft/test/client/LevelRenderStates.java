package com.spacecraft.test.client;

import com.spacecraft.client.render.LevelEntityExtraction;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;

/**
 * États de rendu extraits comme pendant l'extraction des entités du niveau, pour les tests client qui les relisent entre deux
 * images : les données de rendu du monde (mixin K6 : vrais pieds et orientation du vaisseau porteur, lumière interne,
 * orientation libre) ne sont posées que dans la fenêtre {@link LevelEntityExtraction}, ouverte ici le temps de l'appel
 * (hors de cette fenêtre, l'état est celui d'une poupée d'interface).
 */
final class LevelRenderStates {
	private LevelRenderStates() {
	}

	/** {@code EntityRenderer#createRenderState(entity, fraction)} pour le niveau. */
	static EntityRenderState create(Minecraft minecraft, Entity entity, float partialTicks) {
		return inLevelExtraction(() -> minecraft.getEntityRenderDispatcher().getRenderer(entity).createRenderState(entity, partialTicks));
	}

	/** {@code EntityRenderDispatcher#extractEntity(entity, fraction)} pour le niveau (chemin de {@code LevelRenderer}). */
	static EntityRenderState extract(Minecraft minecraft, Entity entity, float partialTicks) {
		return inLevelExtraction(() -> minecraft.getEntityRenderDispatcher().extractEntity(entity, partialTicks));
	}

	private static EntityRenderState inLevelExtraction(Supplier<EntityRenderState> extraction) {
		boolean wasActive = LevelEntityExtraction.isActive();
		LevelEntityExtraction.begin();
		try {
			return extraction.get();
		} finally {
			if (!wasActive) {
				LevelEntityExtraction.end();
			}
		}
	}
}
