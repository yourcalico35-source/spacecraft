package com.spacecraft.client.render.ship;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.jspecify.annotations.Nullable;

/**
 * Maillage immuable d'une section 16³ de vaisseau : une géométrie par couche de rendu (absente si vide).
 * Partageable sans copie avec les rappels de rendu différés.
 */
public record ShipSectionMesh(long sectionKey, @Nullable ShipLayerMesh[] layers) {
	public static final ChunkSectionLayer[] LAYERS = ChunkSectionLayer.values();

	public @Nullable ShipLayerMesh layer(ChunkSectionLayer layer) {
		return layers[layer.ordinal()];
	}

	public boolean isEmpty() {
		for (ShipLayerMesh layer : layers) {
			if (layer != null) {
				return false;
			}
		}
		return true;
	}

	/** Même géométrie dans chaque couche, au bit près (tests). */
	public boolean contentEquals(ShipSectionMesh other) {
		if (sectionKey != other.sectionKey) {
			return false;
		}
		for (int i = 0; i < layers.length; i++) {
			ShipLayerMesh a = layers[i];
			ShipLayerMesh b = other.layers[i];
			if (a == null ? b != null : b == null || !a.contentEquals(b)) {
				return false;
			}
		}
		return true;
	}

	/** Mémoire des tableaux de géométrie (octets). */
	public long memoryBytes() {
		long bytes = 0L;
		for (ShipLayerMesh layer : layers) {
			if (layer != null) {
				bytes += layer.memoryBytes();
			}
		}
		return bytes;
	}

	public int quadCount() {
		int quads = 0;
		for (ShipLayerMesh layer : layers) {
			if (layer != null) {
				quads += layer.quadCount();
			}
		}
		return quads;
	}
}
