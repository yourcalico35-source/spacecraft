package com.spacecraft.content.block.multicell;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.joml.Vector3d;

/**
 * Empreinte d'un bloc de plusieurs cases (MULTICELL_DESIGN, décision 1) : une boîte de {@code sx × sy × sz} cases dans le repère
 * du modèle (x vers l'est, y vers le haut, z vers le sud ; avant = nord, −z ; case (0,0,0) = coin ouest-bas-nord), une case
 * principale, et les décalages de chaque case tournés par les 24 orientations. Pur (aucune lecture du monde) : sert au bloc, au
 * solveur de pose, au datagen et aux tests.
 *
 * <p><b>Empreinte creuse</b> (COCKPIT_L_DESIGN §4.1) : des cases de la boîte peuvent être <b>absentes</b> (elles n'appartiennent pas
 * au bloc : ni état, ni modèle, ni collision ; un autre bloc peut les occuper). Les cases présentes sont connexes par faces, la case
 * principale en est une, et chaque tranche de la boîte en contient au moins une (boîte serrée).
 *
 * <p>Indice d'une case (propriété {@code part}) : les cases <b>présentes</b> numérotées de 0 à {@code parts() − 1} dans l'ordre de
 * l'indice dense {@code x + sx·(y + sy·z)}, en sautant les cases absentes. Pour un pavé plein, l'indice est l'indice dense : aucun
 * état de bloc existant ne change. Invariant de rotation rigide : la case {@code p} d'un bloc d'orientation {@code O} dont la case
 * principale est en {@code M} est en {@code M + R·(o_p − o_principale)}, {@code R = O.rotation()} ; son modèle est le gabarit de
 * la case tourné par {@code R} autour du centre de la case ({@code ShapeOrientation#modelRotation}), donc le bloc entier tourne
 * d'un tenant autour du centre de sa case principale.
 */
public final class Footprint {
	/** Plafonds (décision 1) : 64 cases dans la boîte, 9 cases par axe. */
	public static final int MAX_PARTS = 64;
	public static final int MAX_SIZE = 9;
	private static final Direction[] DIRECTIONS = Direction.values();
	private static final int ORIENTATIONS = ShapeOrientation.values().length;

	private final int sx;
	private final int sy;
	private final int sz;
	/** Cases absentes de la boîte, un bit par indice dense ; 0 : pavé plein. */
	private final long absent;
	/** Indice compact de chaque indice dense ({@code -1} : case absente). */
	private final int[] compactOf;
	/** Coordonnées du modèle de chaque case présente, par indice compact. */
	private final int[] xs;
	private final int[] ys;
	private final int[] zs;
	private final int mainPart;
	/** Décalage (repère de la grille) de chaque case à la case principale, par orientation puis par case. */
	private final BlockPos[][] offsets;
	/** Faces du modèle sur l'enveloppe, par case (bit {@code Direction#ordinal}) ; une face tournée vers une case absente en fait partie. */
	private final int[] envelope;

	private Footprint(int sx, int sy, int sz, int mx, int my, int mz, long absent) {
		this.sx = sx;
		this.sy = sy;
		this.sz = sz;
		this.absent = absent;
		int box = sx * sy * sz;
		int parts = box - Long.bitCount(absent);
		this.compactOf = new int[box];
		this.xs = new int[parts];
		this.ys = new int[parts];
		this.zs = new int[parts];
		int next = 0;
		for (int dense = 0; dense < box; dense++) {
			if ((absent & 1L << dense) != 0) {
				compactOf[dense] = -1;
				continue;
			}
			compactOf[dense] = next;
			xs[next] = dense % sx;
			ys[next] = (dense / sx) % sy;
			zs[next] = dense / (sx * sy);
			next++;
		}
		this.mainPart = part(mx, my, mz);
		this.envelope = new int[parts];
		for (int p = 0; p < parts; p++) {
			int mask = 0;
			for (Direction direction : DIRECTIONS) {
				if (!inside(xs[p] + direction.getStepX(), ys[p] + direction.getStepY(), zs[p] + direction.getStepZ())) {
					mask |= 1 << direction.ordinal();
				}
			}
			envelope[p] = mask;
		}
		this.offsets = new BlockPos[ORIENTATIONS][parts];
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			for (int p = 0; p < parts; p++) {
				offsets[orientation.ordinal()][p] = orientation.rotation().apply(xs[p] - mx, ys[p] - my, zs[p] - mz).immutable();
			}
		}
	}

	/**
	 * Empreinte creuse : boîte {@code (sx, sy, sz)}, case principale {@code (mx, my, mz)}, cases absentes {@code absentDense} (bit
	 * {@code x + sx·(y + sy·z)} levé pour chaque case absente ; 0 : pavé plein).
	 *
	 * @throws IllegalArgumentException taille hors de [1, {@value #MAX_SIZE}], boîte de plus de {@value #MAX_PARTS} cases,
	 *     principale hors de la boîte ou absente, bit absent hors de la boîte, cases présentes non connexes par faces, tranche de la
	 *     boîte sans case présente
	 */
	public static Footprint of(int sx, int sy, int sz, int mx, int my, int mz, long absentDense) {
		if (sx < 1 || sy < 1 || sz < 1 || sx > MAX_SIZE || sy > MAX_SIZE || sz > MAX_SIZE) {
			throw new IllegalArgumentException("taille d'empreinte hors de [1, " + MAX_SIZE + "] : " + sx + "×" + sy + "×" + sz);
		}
		int box = sx * sy * sz;
		if (box > MAX_PARTS) {
			throw new IllegalArgumentException("plus de " + MAX_PARTS + " cases : " + sx + "×" + sy + "×" + sz);
		}
		if (mx < 0 || my < 0 || mz < 0 || mx >= sx || my >= sy || mz >= sz) {
			throw new IllegalArgumentException("case principale hors de l'empreinte : (" + mx + ", " + my + ", " + mz + ")");
		}
		if (box < Long.SIZE && absentDense >>> box != 0) {
			throw new IllegalArgumentException("case absente hors de la boîte " + sx + "×" + sy + "×" + sz + " : masque " + Long.toBinaryString(absentDense));
		}
		if ((absentDense & 1L << (mx + sx * (my + sy * mz))) != 0) {
			throw new IllegalArgumentException("case principale absente : (" + mx + ", " + my + ", " + mz + ")");
		}
		if (absentDense != 0) {
			validateHollow(sx, sy, sz, mx, my, mz, absentDense);
		}
		return new Footprint(sx, sy, sz, mx, my, mz, absentDense);
	}

	/** Empreinte pleine de taille {@code (sx, sy, sz)} et de case principale {@code (mx, my, mz)}. */
	public static Footprint of(int sx, int sy, int sz, int mx, int my, int mz) {
		return of(sx, sy, sz, mx, my, mz, 0L);
	}

	/** Empreinte pleine à case principale centrale par défaut, ⌊(s − 1)/2⌋ par axe. */
	public static Footprint of(int sx, int sy, int sz) {
		return of(sx, sy, sz, (sx - 1) / 2, (sy - 1) / 2, (sz - 1) / 2);
	}

	/** Empreinte creuse : cases présentes connexes par faces (depuis la principale), chaque tranche x, y et z occupée. */
	private static void validateHollow(int sx, int sy, int sz, int mx, int my, int mz, long absent) {
		int box = sx * sy * sz;
		long present = (box == Long.SIZE ? -1L : (1L << box) - 1) & ~absent;
		long reached = 1L << (mx + sx * (my + sy * mz));
		long frontier = reached;
		while (frontier != 0) {
			int dense = Long.numberOfTrailingZeros(frontier);
			frontier &= frontier - 1;
			int x = dense % sx;
			int y = (dense / sx) % sy;
			int z = dense / (sx * sy);
			for (Direction direction : DIRECTIONS) {
				int nx = x + direction.getStepX();
				int ny = y + direction.getStepY();
				int nz = z + direction.getStepZ();
				if (nx < 0 || ny < 0 || nz < 0 || nx >= sx || ny >= sy || nz >= sz) {
					continue;
				}
				long bit = 1L << (nx + sx * (ny + sy * nz));
				if ((present & bit) != 0 && (reached & bit) == 0) {
					reached |= bit;
					frontier |= bit;
				}
			}
		}
		if (reached != present) {
			throw new IllegalArgumentException("cases présentes non connexes par faces : " + Long.bitCount(present & ~reached)
				+ " case(s) détachée(s) de la case principale (" + mx + ", " + my + ", " + mz + ")");
		}
		boolean[] slicesX = new boolean[sx];
		boolean[] slicesY = new boolean[sy];
		boolean[] slicesZ = new boolean[sz];
		for (int dense = 0; dense < box; dense++) {
			if ((present & 1L << dense) != 0) {
				slicesX[dense % sx] = true;
				slicesY[(dense / sx) % sy] = true;
				slicesZ[dense / (sx * sy)] = true;
			}
		}
		emptySlice(slicesX, "x");
		emptySlice(slicesY, "y");
		emptySlice(slicesZ, "z");
	}

	private static void emptySlice(boolean[] occupied, String axis) {
		for (int i = 0; i < occupied.length; i++) {
			if (!occupied[i]) {
				throw new IllegalArgumentException("tranche " + axis + " = " + i + " sans case présente : boîte non serrée");
			}
		}
	}

	public int sizeX() {
		return sx;
	}

	public int sizeY() {
		return sy;
	}

	public int sizeZ() {
		return sz;
	}

	/** Plus grande dimension de la boîte (icône d'inventaire, budget). */
	public int maxSize() {
		return Math.max(sx, Math.max(sy, sz));
	}

	/** Nombre de cases présentes (valeurs de la propriété {@code part}). */
	public int parts() {
		return xs.length;
	}

	public int mainPart() {
		return mainPart;
	}

	/** Une seule case (mode dégénéré, sans propriété {@code part}) ? */
	public boolean single() {
		return parts() == 1;
	}

	/** Empreinte creuse (au moins une case absente) ? */
	public boolean hollow() {
		return absent != 0;
	}

	/** Cases absentes, un bit par indice dense {@code x + sx·(y + sy·z)} ; 0 pour un pavé plein. */
	public long absentMask() {
		return absent;
	}

	/** La case {@code (x, y, z)} du modèle est-elle dans la boîte (présente ou absente) ? */
	public boolean inBox(int x, int y, int z) {
		return x >= 0 && y >= 0 && z >= 0 && x < sx && y < sy && z < sz;
	}

	/** La case {@code (x, y, z)} du modèle appartient-elle au bloc (dans la boîte et présente) ? */
	public boolean inside(int x, int y, int z) {
		return inBox(x, y, z) && compactOf[x + sx * (y + sy * z)] >= 0;
	}

	/**
	 * Indice de la case {@code (x, y, z)} du modèle.
	 *
	 * @throws IllegalArgumentException case hors de la boîte, ou absente
	 */
	public int part(int x, int y, int z) {
		if (!inBox(x, y, z)) {
			throw new IllegalArgumentException("case hors de l'empreinte : (" + x + ", " + y + ", " + z + ")");
		}
		int part = compactOf[x + sx * (y + sy * z)];
		if (part < 0) {
			throw new IllegalArgumentException("case absente de l'empreinte : (" + x + ", " + y + ", " + z + ")");
		}
		return part;
	}

	public int x(int part) {
		return xs[part];
	}

	public int y(int part) {
		return ys[part];
	}

	public int z(int part) {
		return zs[part];
	}

	/** Décalage (grille) de la case {@code part} à la case principale, pour l'orientation donnée. */
	public BlockPos offset(ShapeOrientation orientation, int part) {
		return offsets[orientation.ordinal()][part];
	}

	/** Position de la case {@code part} d'un bloc dont la case principale est en {@code main}. */
	public BlockPos cell(BlockPos main, ShapeOrientation orientation, int part) {
		return main.offset(offset(orientation, part));
	}

	/** Case principale d'une case {@code part} posée en {@code pos}. */
	public BlockPos mainOf(BlockPos pos, ShapeOrientation orientation, int part) {
		return pos.subtract(offset(orientation, part));
	}

	/**
	 * Faces du modèle de la case {@code part} qui sont sur l'enveloppe du bloc (bits {@code Direction#ordinal}) : bord de la boîte,
	 * ou face tournée vers une case absente.
	 */
	public int envelopeMask(int part) {
		return envelope[part];
	}

	/** Faces du modèle de la case {@code part} tournées vers une autre case du bloc (faces internes). */
	public int internalMask(int part) {
		return ~envelope[part] & 0x3F;
	}

	/** Case intérieure : aucune face sur l'enveloppe (modèle vide). */
	public boolean interior(int part) {
		return envelope[part] == 0;
	}

	/**
	 * Faces de la grille de la case {@code part} posée dans l'orientation donnée qui sont sur l'enveloppe : faces gardées par la
	 * cage du squelette ({@code construction_frame_cage_<masque>}, non tournée ; 0 : case intérieure, modèle vide).
	 */
	public int cageMask(ShapeOrientation orientation, int part) {
		return rotateMask(envelope[part], orientation);
	}

	/** La face {@code face} (repère du modèle) de la case {@code part} est-elle sur l'enveloppe ? */
	public boolean onEnvelope(int part, Direction face) {
		return (envelope[part] & 1 << face.ordinal()) != 0;
	}

	/** Masque de faces du modèle passé dans le repère de la grille (chaque face tournée par l'orientation). */
	public static int rotateMask(int modelMask, ShapeOrientation orientation) {
		return rotateMaskByRotation(modelMask, orientation.rotation());
	}

	/** Masque de faces tourné par une rotation axiale. */
	public static int rotateMaskByRotation(int mask, com.spacecraft.ship.math.AxisRotation rotation) {
		int result = 0;
		for (Direction direction : DIRECTIONS) {
			if ((mask & 1 << direction.ordinal()) != 0) {
				result |= 1 << rotation.apply(direction).ordinal();
			}
		}
		return result;
	}

	/**
	 * Centre de la <b>boîte</b> de l'empreinte relatif au coin minimal de la case principale (repère de la grille, en blocs) : pivot
	 * de l'aperçu, point d'échantillonnage, placement. Pour une empreinte creuse, ce n'est pas le centre de masse : la masse se
	 * répartit au centre de chaque case présente ({@code BlockMass}).
	 */
	public Vector3d center(ShapeOrientation orientation) {
		int m = mainPart;
		double cx = sx / 2.0 - x(m) - 0.5;
		double cy = sy / 2.0 - y(m) - 0.5;
		double cz = sz / 2.0 - z(m) - 0.5;
		Vector3d rotated = orientation.rotation().transform(cx, cy, cz, new Vector3d());
		return rotated.add(0.5, 0.5, 0.5);
	}

	/**
	 * Boîte des cases présentes (décalages minimal et maximal à la case principale, repère de la grille),
	 * {@code [minX, minY, minZ, maxX, maxY, maxZ]} ; la boîte étant serrée, c'est la boîte de l'empreinte tournée.
	 */
	public int[] bounds(ShapeOrientation orientation) {
		int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		for (BlockPos offset : offsets[orientation.ordinal()]) {
			box[0] = Math.min(box[0], offset.getX());
			box[1] = Math.min(box[1], offset.getY());
			box[2] = Math.min(box[2], offset.getZ());
			box[3] = Math.max(box[3], offset.getX());
			box[4] = Math.max(box[4], offset.getY());
			box[5] = Math.max(box[5], offset.getZ());
		}
		return box;
	}

	@Override
	public String toString() {
		return "Footprint[" + sx + "×" + sy + "×" + sz + (absent == 0 ? "" : ", " + parts() + " cases présentes") + ", principale ("
			+ x(mainPart) + ", " + y(mainPart) + ", " + z(mainPart) + ")]";
	}
}
