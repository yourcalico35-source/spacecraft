package com.spacecraft.client.suit.look.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Découpe de la texture des tenues : un carreau par (matière, taille, dessous), partagé par toutes les faces pareilles, côtés gauche et
 * droit compris. Aucune image ici : la peinture est faite par finition, à la demande, par {@code SuitTextures}.
 */
public final class AtlasPlan {
	/** Pixels de texture par unité de modèle : deux fois la finesse d'une apparence de joueur. */
	private static final int DENSITY = 2;
	static final int WIDTH = 512;
	/** Hauteur maximale admise ; la hauteur réelle est celle qui sert ({@link #height}). */
	static final int MAX_HEIGHT = 1024;
	/** Retrait des bords (en pixels) : un arrondi du GPU ne doit pas aller chercher le carreau voisin. */
	private static final float INSET = 0.02F;

	/** Rectangle de la texture. Sa place n'est connue qu'après {@link #arrange}. */
	public static final class Tile {
		private final Material material;
		private final int width;
		private final int height;
		private final boolean underside;
		private int x;
		private int y;
		private float u0;
		private float v0;
		private float u1;
		private float v1;

		private Tile(Key key) {
			this.material = key.material;
			this.width = key.width;
			this.height = key.height;
			this.underside = key.underside;
		}

		public Material material() {
			return material;
		}

		public int width() {
			return width;
		}

		public int height() {
			return height;
		}

		/** Face du dessous, peinte plus sombre. */
		public boolean underside() {
			return underside;
		}

		public int x() {
			return x;
		}

		public int y() {
			return y;
		}

		float u(boolean right) {
			return right ? u1 : u0;
		}

		float v(boolean bottom) {
			return bottom ? v1 : v0;
		}
	}

	private record Key(Material material, int width, int height, boolean underside) {
	}

	private final Map<Key, Tile> tiles = new LinkedHashMap<>();
	private List<Tile> arranged = List.of();
	private int height;

	Tile tile(Material material, float width, float height, boolean underside) {
		Key key = material.plain() ? new Key(material, 2, 2, false)
			: new Key(material, Math.max(1, Math.round(width * DENSITY)), Math.max(1, Math.round(height * DENSITY)), underside);
		return tiles.computeIfAbsent(key, Tile::new);
	}

	/** Range les carreaux par étagères, du plus haut au plus bas : chaque étagère garde la hauteur de son premier carreau. */
	void arrange() {
		List<Tile> sorted = new ArrayList<>(tiles.values());
		sorted.sort(Comparator.comparingInt(Tile::height).thenComparingInt(Tile::width).reversed());
		List<int[]> shelves = new ArrayList<>();
		int bottom = 0;
		for (Tile tile : sorted) {
			int[] shelf = null;
			for (int[] candidate : shelves) {
				if (candidate[1] + tile.width <= WIDTH) {
					shelf = candidate;
					break;
				}
			}
			if (shelf == null) {
				shelf = new int[] {bottom, 0};
				shelves.add(shelf);
				bottom += tile.height + 1;
			}
			tile.x = shelf[1];
			tile.y = shelf[0];
			shelf[1] += tile.width + 1;
		}
		if (bottom > MAX_HEIGHT) {
			throw new IllegalStateException("Texture des tenues trop haute : " + bottom + " pixels");
		}
		height = bottom;
		for (Tile tile : sorted) {
			tile.u0 = (tile.x + INSET) / WIDTH;
			tile.u1 = (tile.x + tile.width - INSET) / WIDTH;
			tile.v0 = (tile.y + INSET) / height;
			tile.v1 = (tile.y + tile.height - INSET) / height;
		}
		arranged = List.copyOf(sorted);
	}

	public int width() {
		return WIDTH;
	}

	public int height() {
		return height;
	}

	public List<Tile> tiles() {
		return arranged;
	}
}
