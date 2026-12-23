package com.spacecraft.ship.collision;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Boîtes de collision d'un bloc, en coordonnées relatives au bloc, immuables. Les formes vanilla sont
 * converties une fois (cache par identité de {@link VoxelShape}, les formes des états de bloc étant partagées).
 *
 * <p>Les boîtes sont bornées au cube unité : les formes « hautes » (clôtures, murets : 1,5 bloc) comptent pour
 * un bloc (limite assumée, comme les formes fines que l'échantillonnage à 0,5 peut manquer).
 */
public final class BlockBoxes {
	/** Rien à heurter (air, fluides, végétation…). */
	public static final BlockBoxes EMPTY = new BlockBoxes(new double[0], false);
	/** Cube plein. */
	public static final BlockBoxes FULL = new BlockBoxes(new double[] {0, 0, 0, 1, 1, 1}, true);
	/**
	 * Bloc d'un chunk indisponible. Traité comme vide par la phase étroite : le vaisseau est gelé avant d'en
	 * approcher ({@link CollisionWorld#scan} de la zone balayée du tick) ; seule la marge d'un sous-pas peut en
	 * déborder (derrière un vaisseau rapide), les blocs connus restant alors testés.
	 */
	public static final BlockBoxes UNKNOWN = new BlockBoxes(new double[0], false);

	private static final Map<VoxelShape, BlockBoxes> CACHE = new ConcurrentHashMap<>();
	/** Les formes calculées à la volée (blocs à forme dynamique) ne doivent pas faire grossir le cache sans fin. */
	private static final int CACHE_LIMIT = 4096;

	/** minX, minY, minZ, maxX, maxY, maxZ par boîte. */
	private final double[] coords;
	private final boolean full;

	private BlockBoxes(double[] coords, boolean full) {
		this.coords = coords;
		this.full = full;
	}

	/** Boîtes d'un état de bloc (forme de collision hors contexte d'entité ; {@code pos} sert aux décalages aléatoires). */
	public static BlockBoxes of(BlockState state, BlockPos pos) {
		if (state.isAir()) {
			return EMPTY;
		}
		return of(state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos));
	}

	public static BlockBoxes of(VoxelShape shape) {
		if (shape == Shapes.block()) {
			return FULL;
		}
		if (shape.isEmpty()) {
			return EMPTY;
		}
		BlockBoxes cached = CACHE.get(shape);
		if (cached == null) {
			cached = convert(shape);
			if (CACHE.size() >= CACHE_LIMIT) {
				CACHE.clear();
			}
			CACHE.put(shape, cached);
		}
		return cached;
	}

	/** Boîtes données explicitement (tests, mondes synthétiques) : six coordonnées par boîte. */
	public static BlockBoxes ofBoxes(double... coords) {
		if (coords.length % 6 != 0) {
			throw new IllegalArgumentException("6 coordonnées par boîte attendues : " + coords.length);
		}
		return coords.length == 0 ? EMPTY : normalize(coords.clone());
	}

	private static BlockBoxes convert(VoxelShape shape) {
		double[][] buffer = {new double[24]};
		int[] size = {0};
		shape.forAllBoxes((x1, y1, z1, x2, y2, z2) -> {
			double[] b = buffer[0];
			if (size[0] + 6 > b.length) {
				b = buffer[0] = Arrays.copyOf(b, b.length * 2);
			}
			b[size[0]++] = x1;
			b[size[0]++] = y1;
			b[size[0]++] = z1;
			b[size[0]++] = x2;
			b[size[0]++] = y2;
			b[size[0]++] = z2;
		});
		return normalize(Arrays.copyOf(buffer[0], size[0]));
	}

	/** Borne au cube unité, retire les boîtes dégénérées et reconnaît le cube plein. */
	private static BlockBoxes normalize(double[] raw) {
		double[] out = new double[raw.length];
		int n = 0;
		for (int i = 0; i < raw.length; i += 6) {
			double x1 = clamp01(raw[i]);
			double y1 = clamp01(raw[i + 1]);
			double z1 = clamp01(raw[i + 2]);
			double x2 = clamp01(raw[i + 3]);
			double y2 = clamp01(raw[i + 4]);
			double z2 = clamp01(raw[i + 5]);
			if (x2 - x1 > 1.0e-7 && y2 - y1 > 1.0e-7 && z2 - z1 > 1.0e-7) {
				out[n++] = x1;
				out[n++] = y1;
				out[n++] = z1;
				out[n++] = x2;
				out[n++] = y2;
				out[n++] = z2;
			}
		}
		if (n == 0) {
			return EMPTY;
		}
		boolean full = n == 6 && out[0] == 0 && out[1] == 0 && out[2] == 0 && out[3] == 1 && out[4] == 1 && out[5] == 1;
		return full ? FULL : new BlockBoxes(Arrays.copyOf(out, n), false);
	}

	private static double clamp01(double value) {
		return Math.clamp(value, 0.0, 1.0);
	}

	public int count() {
		return coords.length / 6;
	}

	public boolean isEmpty() {
		return coords.length == 0;
	}

	/** Cube plein : ses six faces sont intérieures dès qu'un voisin plein les couvre. */
	public boolean isFull() {
		return full;
	}

	/** Coordonnée {@code k} (0..5 : minX, minY, minZ, maxX, maxY, maxZ) de la boîte {@code box}. */
	public double get(int box, int k) {
		return coords[box * 6 + k];
	}

	/**
	 * Indice de la boîte contenant le point à plus de {@code inset} de chacune de ses faces (coordonnées relatives au bloc), ou
	 * -1 : un point à fleur d'une face compte comme dehors (P8 lot A : échantillons posés exactement sur une arête de l'autre
	 * grille, dedans ou dehors à 1e-9 près selon le bruit numérique).
	 */
	public int boxContaining(double u, double v, double w, double inset) {
		for (int i = 0; i < coords.length; i += 6) {
			if (u > coords[i] + inset && u < coords[i + 3] - inset && v > coords[i + 1] + inset && v < coords[i + 4] - inset
				&& w > coords[i + 2] + inset && w < coords[i + 5] - inset) {
				return i / 6;
			}
		}
		return -1;
	}

	/** Indice de la boîte contenant strictement le point (coordonnées relatives au bloc), ou -1. */
	public int boxContaining(double u, double v, double w) {
		for (int i = 0; i < coords.length; i += 6) {
			if (u > coords[i] && u < coords[i + 3] && v > coords[i + 1] && v < coords[i + 4] && w > coords[i + 2] && w < coords[i + 5]) {
				return i / 6;
			}
		}
		return -1;
	}
}
