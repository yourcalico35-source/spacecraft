package com.spacecraft.ship.collision;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ShapeProfiles;
import com.spacecraft.content.block.armor.shape.ShapeSampling;
import com.spacecraft.content.block.ship.LandingPad;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Échantillonnage de la coque (ARCHITECTURE §4.1) : sur chaque face de boîte de collision d'un bloc du vaisseau
 * qui n'est pas collée à un voisin plein, des points tous les 0,5 bloc au plus (sommets, milieux d'arêtes,
 * centres pour un cube), dédoublonnés, en coordonnées locales.
 *
 * <p>Les vraies formes de collision sont utilisées (dalles, escaliers, vitres…) : une face intérieure à la forme
 * (dessus d'une dalle) est toujours échantillonnée, une face au bord du bloc ne l'est pas si le voisin est un bloc
 * plein. Un pas de 0,5 garantit qu'un bloc plein du monde qui touche une face contient au moins un échantillon ;
 * les formes plus fines que 0,5 (vitres, barreaux) peuvent passer entre deux échantillons (limite assumée).
 *
 * <p>Depuis P8 (lot A, §4.6), l'échantillonnage est fait bloc par bloc ({@link #contribution}) : la coque d'un vaisseau
 * ({@link ShipHull}) ne refait que les blocs touchés par une modification et leurs six voisins. Un point est identifié par
 * sa clé ({@link #key}, coordonnées quantifiées au 1/64 de bloc) et ses coordonnées sont celles de la clé
 * ({@link #decodeX}…) : l'ensemble des échantillons est une fonction du seul contenu, quel que soit l'ordre des
 * modifications.
 *
 * <p>Formes d'armure (ARMOR_SHAPES_DESIGN, décision 4) : leurs <b>polygones exacts</b> sont échantillonnés
 * ({@link ShapeSampling}), pas leurs marches de voxels : une pente glisse et bascule sur sa vraie surface. Une face posée sur
 * le cube est sautée si le voisin la recouvre (bloc plein, ou profil exact couvrant) ; réciproquement, la face d'un autre
 * bloc collée à la face pleine d'une forme est sautée comme contre un bloc plein. Rien ne change pour les vaisseaux sans
 * formes.
 */
public final class HullSampler {
	/** Écart maximal entre deux échantillons d'une face (blocs). */
	public static final double SPACING = 0.5;
	/** Quantification des clés de dédoublonnage (1/64 de bloc). */
	private static final double KEY_SCALE = 64.0;
	private static final Direction[] DIRECTIONS = Direction.values();

	private HullSampler() {
	}

	/** Échantillonnage complet d'un stockage (instantané d'une coque construite pour l'occasion). */
	public static HullSamples sample(ShipBlockStorage storage) {
		return new ShipHull(storage).samples();
	}

	/**
	 * Clés des échantillons apportés par le bloc {@code (bx, by, bz)} du stockage, triées et sans doublon, ajoutées à
	 * {@code out} (vidée d'abord). Dépend de l'état du bloc et de la plénitude de ses six voisins. Renvoie les boîtes du bloc.
	 */
	static BlockBoxes contribution(ShipBlockStorage storage, BlockPos.MutableBlockPos cursor, int bx, int by, int bz, LongArrayList out) {
		out.clear();
		BlockState state = storage.getBlockState(bx, by, bz);
		if (state.isAir()) {
			return BlockBoxes.EMPTY;
		}
		BlockBoxes boxes = BlockBoxes.of(state, cursor.set(bx, by, bz));
		if (boxes.isEmpty()) {
			return boxes;
		}
		double[] point = new double[3];
		if (state.getBlock() instanceof ArmorShapeBlock shape) {
			sampleShape(storage, cursor, bx, by, bz, shape, state, out);
		} else {
			for (Direction face : DIRECTIONS) {
				int nx = bx + face.getStepX();
				int ny = by + face.getStepY();
				int nz = bz + face.getStepZ();
				BlockState neighbor = storage.getBlockState(nx, ny, nz);
				boolean neighborFull = BlockBoxes.of(neighbor, cursor.set(nx, ny, nz)).isFull()
					|| ArmorShapeBlock.profile(neighbor, face.getOpposite()) == ShapeProfiles.FULL;
				for (int box = 0; box < boxes.count(); box++) {
					if (neighborFull && onBlockBoundary(boxes, box, face)) {
						continue;
					}
					sampleFace(out, point, bx, by, bz, boxes, box, face);
				}
			}
		}
		if (out.size() > 1) {
			long[] keys = out.elements();
			int size = out.size();
			Arrays.sort(keys, 0, size);
			int unique = 1;
			for (int i = 1; i < size; i++) {
				if (keys[i] != keys[unique - 1]) {
					keys[unique++] = keys[i];
				}
			}
			out.size(unique);
		}
		return boxes;
	}

	/** Échantillons des polygones exacts d'une forme d'armure, sauf ses faces posées que le voisin recouvre. */
	private static void sampleShape(ShipBlockStorage storage, BlockPos.MutableBlockPos cursor, int bx, int by, int bz, ArmorShapeBlock shape,
		BlockState state, LongArrayList out) {
		for (ShapeSampling.FaceSamples face : ShapeSampling.samples(shape.shape(), ArmorShapeBlock.orientation(state))) {
			Direction side = face.boundary();
			if (side != null && neighborCovers(storage, cursor, bx + side.getStepX(), by + side.getStepY(), bz + side.getStepZ(), side.getOpposite(),
				face.profile())) {
				continue;
			}
			double[] points = face.points();
			for (int i = 0; i < points.length; i += 3) {
				out.add(key(bx + points[i], by + points[i + 1], bz + points[i + 2]));
			}
		}
	}

	/** Le bloc {@code (x, y, z)} recouvre-t-il, par sa face {@code side}, le profil {@code profile} de son voisin ? */
	static boolean neighborCovers(ShipBlockStorage storage, BlockPos.MutableBlockPos cursor, int x, int y, int z, Direction side, int profile) {
		BlockState neighbor = storage.getBlockState(x, y, z);
		if (neighbor.isAir()) {
			return false;
		}
		return BlockBoxes.of(neighbor, cursor.set(x, y, z)).isFull() || ShapeProfiles.covers(ArmorShapeBlock.profile(neighbor, side), profile);
	}

	/** Face du patin si le bloc est un train d'atterrissage fonctionnel (porte le vaisseau au garage, P4), sinon -1. */
	static int gearFacing(BlockState state) {
		// Seuls les trains fonctionnels portent le vaisseau au garage ; la forme ne dépend pas du palier.
		if (LandingPad.at(state) && BuildStage.isOperational(state)) {
			return SEBlock.facing(state).ordinal();
		}
		return -1;
	}

	/** Vrai si la face {@code face} de la boîte est sur la face correspondante du bloc. */
	static boolean onBlockBoundary(BlockBoxes boxes, int box, Direction face) {
		int axis = face.getAxis().ordinal();
		return face.getAxisDirection() == Direction.AxisDirection.POSITIVE ? boxes.get(box, axis + 3) >= 1.0 : boxes.get(box, axis) <= 0.0;
	}

	/** Grille de points sur la face de la boîte : pas d'au plus {@link #SPACING}, bords compris. */
	private static void sampleFace(LongArrayList out, double[] point, int bx, int by, int bz, BlockBoxes boxes, int box, Direction face) {
		int axis = face.getAxis().ordinal();
		int u = (axis + 1) % 3;
		int v = (axis + 2) % 3;
		double plane = face.getAxisDirection() == Direction.AxisDirection.POSITIVE ? boxes.get(box, axis + 3) : boxes.get(box, axis);
		double u0 = boxes.get(box, u);
		double u1 = boxes.get(box, u + 3);
		double v0 = boxes.get(box, v);
		double v1 = boxes.get(box, v + 3);
		int nu = Math.max(1, (int) Math.ceil((u1 - u0) / SPACING - 1.0e-9));
		int nv = Math.max(1, (int) Math.ceil((v1 - v0) / SPACING - 1.0e-9));
		for (int i = 0; i <= nu; i++) {
			for (int j = 0; j <= nv; j++) {
				point[axis] = plane;
				point[u] = u0 + (u1 - u0) * i / nu;
				point[v] = v0 + (v1 - v0) * j / nv;
				out.add(key(bx + point[0], by + point[1], bz + point[2]));
			}
		}
	}

	/** Clé de dédoublonnage d'un point (coordonnées quantifiées au 1/64, 21 bits signés par axe ; toujours ≥ 0). */
	static long key(double x, double y, double z) {
		long qx = Math.round(x * KEY_SCALE) & 0x1FFFFF;
		long qy = Math.round(y * KEY_SCALE) & 0x1FFFFF;
		long qz = Math.round(z * KEY_SCALE) & 0x1FFFFF;
		return qx << 42 | qy << 21 | qz;
	}

	/** {@link #key} d'un point donné en demi-blocs entiers : même clé, sans arrondi. */
	static long keyOfHalves(long hx, long hy, long hz) {
		return (hx * 32L & 0x1FFFFF) << 42 | (hy * 32L & 0x1FFFFF) << 21 | hz * 32L & 0x1FFFFF;
	}

	/** Coordonnée x d'une clé de point (inverse de {@link #key}, au 1/64 près). */
	static double decodeX(long key) {
		return decode(key >>> 42);
	}

	static double decodeY(long key) {
		return decode(key >>> 21);
	}

	static double decodeZ(long key) {
		return decode(key);
	}

	private static double decode(long bits) {
		// 21 bits signés : extension du signe.
		return ((bits & 0x1FFFFF) << 43 >> 43) / KEY_SCALE;
	}
}
