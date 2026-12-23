package com.spacecraft.ship.collision;

import java.util.Arrays;
import net.minecraft.util.Mth;

/**
 * Cache, pour un tick, des boîtes de collision du monde dans la zone balayée par un corps (P8 lot A, performances) :
 * relu une fois en début de tick, il remplace les lectures du monde (chunk, section, palette, forme) des sous-pas par
 * une lecture de tableau, et sa table de sommes cumulées (cases non vides) répond en temps constant à « y a-t-il un bloc
 * du monde dans cette boîte ? » : la phase étroite écarte ainsi les briques de coque et les échantillons loin du monde.
 *
 * <p>Hors de la zone, les lectures retombent sur le monde, et les questions d'occupation répondent « peut-être » (vrai).
 * Activé seulement si la zone est assez petite ({@link #MAX_VOLUME}). Tampons réutilisés d'un tick à l'autre.
 */
final class WorldRegionCache implements ShapeSource {
	/** Volume maximal de la zone mise en cache (cases) ; au-delà, lecture directe du monde. */
	static final int MAX_VOLUME = 1 << 16;

	private ShapeSource world = (x, y, z) -> BlockBoxes.EMPTY;
	private boolean active;
	private int minX, minY, minZ;
	private int sizeX, sizeY, sizeZ;
	private BlockBoxes[] boxes = new BlockBoxes[0];
	/** Sommes cumulées des cases non vides, dimensions (sizeX+1)(sizeY+1)(sizeZ+1). */
	private int[] prefix = new int[0];

	boolean active() {
		return active;
	}

	void clear() {
		active = false;
	}

	/**
	 * Relit la zone {@code [min, max]} (bornes incluses), dont toutes les colonnes sont disponibles ; faux (cache inactif)
	 * si elle dépasse {@link #MAX_VOLUME}.
	 */
	boolean fill(CollisionWorld world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		this.world = world;
		long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
		if (volume > MAX_VOLUME || volume <= 0) {
			active = false;
			return false;
		}
		this.minX = minX;
		this.minY = minY;
		this.minZ = minZ;
		sizeX = maxX - minX + 1;
		sizeY = maxY - minY + 1;
		sizeZ = maxZ - minZ + 1;
		int cells = (int) volume;
		if (boxes.length < cells) {
			boxes = new BlockBoxes[Math.max(cells, boxes.length * 2)];
		}
		Arrays.fill(boxes, 0, cells, BlockBoxes.EMPTY);
		// Par section 16³ du monde : une section vide (cas courant) ne coûte aucune lecture de bloc.
		for (int sx = minX >> 4; sx <= maxX >> 4; sx++) {
			for (int sy = minY >> 4; sy <= maxY >> 4; sy++) {
				for (int sz = minZ >> 4; sz <= maxZ >> 4; sz++) {
					int x0 = Math.max(minX, sx << 4);
					int y0 = Math.max(minY, sy << 4);
					int z0 = Math.max(minZ, sz << 4);
					int x1 = Math.min(maxX, (sx << 4) + 15);
					int y1 = Math.min(maxY, (sy << 4) + 15);
					int z1 = Math.min(maxZ, (sz << 4) + 15);
					if (world.scan(x0, y0, z0, x1, y1, z1) == CollisionWorld.Region.EMPTY) {
						continue;
					}
					for (int x = x0; x <= x1; x++) {
						for (int y = y0; y <= y1; y++) {
							for (int z = z0; z <= z1; z++) {
								boxes[index(x, y, z)] = world.boxesAt(x, y, z);
							}
						}
					}
				}
			}
		}
		buildPrefix();
		active = true;
		return true;
	}

	private int index(int x, int y, int z) {
		return ((x - minX) * sizeY + (y - minY)) * sizeZ + (z - minZ);
	}

	private void buildPrefix() {
		int px = sizeX + 1;
		int py = sizeY + 1;
		int pz = sizeZ + 1;
		int cells = px * py * pz;
		if (prefix.length < cells) {
			prefix = new int[Math.max(cells, prefix.length * 2)];
		}
		Arrays.fill(prefix, 0, cells, 0);
		int strideX = py * pz;
		int strideY = pz;
		int cell = 0;
		for (int i = 0; i < sizeX; i++) {
			for (int j = 0; j < sizeY; j++) {
				for (int k = 0; k < sizeZ; k++, cell++) {
					int occupied = boxes[cell].isEmpty() ? 0 : 1;
					int at = (i + 1) * strideX + (j + 1) * strideY + (k + 1);
					prefix[at] = occupied
						+ prefix[at - strideX] + prefix[at - strideY] + prefix[at - 1]
						- prefix[at - strideX - strideY] - prefix[at - strideX - 1] - prefix[at - strideY - 1]
						+ prefix[at - strideX - strideY - 1];
				}
			}
		}
	}

	@Override
	public BlockBoxes boxesAt(int x, int y, int z) {
		if (active) {
			int i = x - minX;
			int j = y - minY;
			int k = z - minZ;
			if (i >= 0 && j >= 0 && k >= 0 && i < sizeX && j < sizeY && k < sizeZ) {
				return boxes[(i * sizeY + j) * sizeZ + k];
			}
		}
		return world.boxesAt(x, y, z);
	}

	/**
	 * Surface d'un bloc pour les roues : lue dans le monde du tick (rien n'est mis en cache : une lecture par roue et par
	 * sous-pas, que les contacts de coque ne font jamais) ; neutre si le cache n'a jamais été rempli.
	 */
	CollisionWorld.Surface surfaceAt(int x, int y, int z) {
		return world instanceof CollisionWorld collisionWorld ? collisionWorld.surfaceAt(x, y, z) : CollisionWorld.Surface.NEUTRAL;
	}

	/**
	 * Vrai si une case non vide du monde peut se trouver dans la boîte de cases {@code [min, max]} : exact dans la zone,
	 * prudent (vrai) si la boîte en déborde ou si le cache est inactif.
	 */
	boolean anyBlocks(int x0, int y0, int z0, int x1, int y1, int z1) {
		if (!active) {
			return true;
		}
		int i0 = x0 - minX;
		int j0 = y0 - minY;
		int k0 = z0 - minZ;
		int i1 = x1 - minX;
		int j1 = y1 - minY;
		int k1 = z1 - minZ;
		if (i0 < 0 || j0 < 0 || k0 < 0 || i1 >= sizeX || j1 >= sizeY || k1 >= sizeZ) {
			return true;
		}
		if (i0 > i1 || j0 > j1 || k0 > k1) {
			return false;
		}
		int py = sizeY + 1;
		int pz = sizeZ + 1;
		int strideX = py * pz;
		int a0 = i0 * strideX;
		int a1 = (i1 + 1) * strideX;
		int b0 = j0 * pz;
		int b1 = (j1 + 1) * pz;
		int c0 = k0;
		int c1 = k1 + 1;
		int sum = prefix[a1 + b1 + c1] - prefix[a0 + b1 + c1] - prefix[a1 + b0 + c1] - prefix[a1 + b1 + c0]
			+ prefix[a0 + b0 + c1] + prefix[a0 + b1 + c0] + prefix[a1 + b0 + c0] - prefix[a0 + b0 + c0];
		return sum > 0;
	}

	/** Même question pour une boîte continue (coordonnées monde). */
	boolean anyBlocks(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
		return anyBlocks(Mth.floor(minX), Mth.floor(minY), Mth.floor(minZ), Mth.floor(maxX), Mth.floor(maxY), Mth.floor(maxZ));
	}

	/** Vrai si une case non vide peut se trouver parmi les 27 cases autour de la case {@code (x, y, z)}. */
	boolean anyBlocksAround(int x, int y, int z) {
		return anyBlocks(x - 1, y - 1, z - 1, x + 1, y + 1, z + 1);
	}
}
