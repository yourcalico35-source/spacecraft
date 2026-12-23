package com.spacecraft.client.render.connected;

import com.spacecraft.content.block.armor.shape.ShapeConnections;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Blocs d'un cube de cases et leurs codes de raccord ({@link ConnectedStates}), chacun lu au plus une fois : les faces d'un bloc partagent
 * leurs voisins, et les blocs d'une section aussi. Deux tailles : le pourtour d'un bloc (chunks, {@link #around}) et une section de
 * vaisseau avec sa bordure d'une case ({@link #section}). Un bloc peint ne se raccorde qu'aux blocs peints pareil ({@link PaintView}) ; sans
 * peinture dans la vue, rien n'en est lu. Un objet par maillage et par fil, jamais gardé : le contenu peut changer ensuite.
 */
public final class ConnectedCells implements ShapeConnections.Neighbors {
	/** Surface d'un bloc sous une finition, commune à l'armure légère et à la lourde ; distincte de tout matériau. */
	private static final int FINISHED = -1;

	private final BlockAndTintGetter level;
	private final int minX;
	private final int minY;
	private final int minZ;
	private final int size;
	/** Code de la case plus deux ; zéro : pas encore lue. */
	private final short[] codes;
	private final BlockState[] states;
	private final @Nullable PaintView view;
	/** Peinture de chaque case dont le code est lu ; null sans peinture dans la vue. */
	private final int @Nullable [] paints;
	private final BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();
	/** Bloc en cours : position, surface ({@link #surface}) et peinture. */
	private int x;
	private int y;
	private int z;
	private int surface;
	private int paint;

	private ConnectedCells(BlockAndTintGetter level, int minX, int minY, int minZ, int size) {
		this.level = level;
		this.minX = minX;
		this.minY = minY;
		this.minZ = minZ;
		this.size = size;
		this.codes = new short[size * size * size];
		this.states = new BlockState[codes.length];
		this.view = PaintView.of(level);
		this.paints = view == null ? null : new int[codes.length];
	}

	/** Le bloc {@code pos} et ses 26 voisins. */
	public static ConnectedCells around(BlockAndTintGetter level, BlockPos pos) {
		return new ConnectedCells(level, pos.getX() - 1, pos.getY() - 1, pos.getZ() - 1, 3);
	}

	/** Les 16³ blocs à partir de {@code origin} (coordonnées de {@code level}) et leur pourtour. */
	public static ConnectedCells section(BlockAndTintGetter level, BlockPos origin) {
		return new ConnectedCells(level, origin.getX() - 1, origin.getY() - 1, origin.getZ() - 1, 18);
	}

	/**
	 * Prend {@code pos} pour centre des lectures suivantes ; seuls les blocs du matériau de {@code code}, et peints comme lui, s'y
	 * raccordent.
	 */
	void center(BlockPos pos, int code) {
		x = pos.getX();
		y = pos.getY();
		z = pos.getZ();
		paint = paints == null ? Paint.NONE : paint(code);
		surface = surface(code, paint);
	}

	/** Peinture du bloc en cours. */
	int paint() {
		return paint;
	}

	/** Peinture de la case {@link #scratch}, de code {@code code} : couleur seule sur une vitre. */
	private int read(int code) {
		int value = view.paint(scratch);
		return Paint.isPainted(value) && ConnectedStates.isGlass(code) ? Paint.of(Paint.rgb(value), PaintFinish.STANDARD) : value;
	}

	private int paint(int code) {
		scratch.set(x, y, z);
		return read(code);
	}

	/** Ce qui doit être égal pour se raccorder, peinture à part : le matériau, sauf sous une finition, qui cache celui des armures. */
	private static int surface(int code, int paint) {
		return Paint.isPainted(paint) && Paint.finish(paint) != PaintFinish.STANDARD ? FINISHED : ConnectedStates.material(code);
	}

	private int cell(int dx, int dy, int dz) {
		return ((y + dy - minY) * size + z + dz - minZ) * size + x + dx - minX;
	}

	/** État du voisin de face du bloc en cours. */
	BlockState neighbor(Direction side) {
		return state(cell(side.getStepX(), side.getStepY(), side.getStepZ()), side.getStepX(), side.getStepY(), side.getStepZ());
	}

	private BlockState state(int cell, int dx, int dy, int dz) {
		BlockState state = states[cell];
		if (state == null) {
			state = level.getBlockState(scratch.set(x + dx, y + dy, z + dz));
			states[cell] = state;
		}
		return state;
	}

	@Override
	public int geometry(int dx, int dy, int dz) {
		int cell = cell(dx, dy, dz);
		int code = codes[cell] - 2;
		if (code < ConnectedStates.NONE) {
			code = ConnectedStates.code(state(cell, dx, dy, dz));
			codes[cell] = (short) (code + 2);
			if (paints != null && code >= 0) {
				scratch.set(x + dx, y + dy, z + dz);
				paints[cell] = read(code);
			}
		}
		if (code < 0) {
			return ShapeConnections.NONE;
		}
		int other = paints == null ? Paint.NONE : paints[cell];
		return other == paint && surface(code, other) == surface ? ConnectedStates.geometry(code) : ShapeConnections.NONE;
	}
}
