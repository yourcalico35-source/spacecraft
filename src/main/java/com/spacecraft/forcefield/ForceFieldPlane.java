package com.spacecraft.forcefield;

import com.spacecraft.grid.construction.BuildStage;
import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.ObjIntConsumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Un passage entouré de blocs de cadre, dans un plan. N'importe quelle forme convient, du moment que le tour est complet.
 *
 * @param layers les cases du passage, rangées du cadre vers le centre : le voile s'étend dans cet ordre
 * @param ring   les blocs de cadre qui touchent le passage
 * @param cells  toutes les cases du passage
 */
public record ForceFieldPlane(Direction.Axis axis, List<long[]> layers, LongLinkedOpenHashSet ring, LongLinkedOpenHashSet cells) {
	public static final int MAX_CELLS = 2304;
	/** Voile posé : clients prévenus, voisins laissés tranquilles (il s'étend anneau par anneau). */
	static final int PLACE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
	/** Voile retiré : l'eau qu'il retenait est prévenue et peut couler. */
	private static final int REMOVE_FLAGS = Block.UPDATE_ALL | Block.UPDATE_KNOWN_SHAPE;
	private static final Direction[][] SIDES = new Direction[3][];

	static {
		for (Direction.Axis axis : Direction.Axis.values()) {
			List<Direction> sides = new ArrayList<>();
			for (Direction direction : Direction.values()) {
				if (direction.getAxis() != axis) {
					sides.add(direction);
				}
			}
			SIDES[axis.ordinal()] = sides.toArray(new Direction[0]);
		}
	}

	/**
	 * Résultat d'une recherche : un passage, ou la raison de l'échec. {@code touched} : après un échec coûteux, les cadres rencontrés et
	 * le côté par lequel chacun borde ce même passage (position, numéro du côté, à la suite) ; leur propre recherche échouerait pareil.
	 */
	public record Search(@Nullable ForceFieldPlane plane, @Nullable BlockPos obstacle, boolean unloaded, @Nullable LongArrayList touched) {
		static final Search OPEN = new Search(null, null, false, null);
		static final Search UNLOADED = new Search(null, null, true, null);
	}

	public static Direction[] sides(Direction.Axis axis) {
		return SIDES[axis.ordinal()];
	}

	public static boolean isFrame(BlockState state) {
		return state.getBlock() instanceof ForceFieldFrameBlock && BuildStage.isOperational(state);
	}

	/** Drapeaux du retrait d'une case : les voisins ne sont prévenus que s'ils sont tous chargés, sinon vanilla chargerait leur chunk. */
	static int removeFlags(BlockPos cell, Predicate<BlockPos> loaded) {
		for (Direction side : Direction.values()) {
			if (!loaded.test(cell.relative(side))) {
				return PLACE_FLAGS;
			}
		}
		return REMOVE_FLAGS;
	}

	static boolean isVeil(BlockState state, Direction.Axis axis) {
		return state.getBlock() instanceof ForceFieldBlock && state.getValue(ForceFieldBlock.AXIS) == axis;
	}

	static boolean holds(BlockState state, Direction.Axis axis) {
		return isFrame(state) || isVeil(state, axis);
	}

	private static boolean free(BlockState state, Direction.Axis axis) {
		return state.isAir() || isVeil(state, axis);
	}

	public int size() {
		return cells.size();
	}

	public boolean contains(BlockPos cell) {
		return cells.contains(cell.asLong());
	}

	/** État du passage relu case par case, sans le rechercher. */
	enum Check {
		/** Tour fermé, passage libre. */
		INTACT,
		/** Cadre manquant ou obstacle : à rechercher. */
		BROKEN,
		/** Un bout n'est pas chargé : on ne sait pas. */
		UNLOADED
	}

	/** Relit le tour et le passage ; {@code hole} reçoit chaque case vide et {@code veil} chaque case de voile, avec le numéro de l'anneau. */
	Check check(Predicate<BlockPos> loaded, Function<BlockPos, BlockState> blocks, ObjIntConsumer<BlockPos> hole, ObjIntConsumer<BlockPos> veil) {
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (long key : ring) {
			if (!loaded.test(cursor.set(key))) {
				return Check.UNLOADED;
			}
			if (!isFrame(blocks.apply(cursor))) {
				return Check.BROKEN;
			}
		}
		for (int layer = 0; layer < layers.size(); layer++) {
			for (long key : layers.get(layer)) {
				if (!loaded.test(cursor.set(key))) {
					return Check.UNLOADED;
				}
				BlockState state = blocks.apply(cursor);
				if (state.isAir()) {
					hole.accept(cursor, layer);
				} else if (isVeil(state, axis)) {
					veil.accept(cursor, layer);
				} else {
					return Check.BROKEN;
				}
			}
		}
		return Check.INTACT;
	}

	/** Même passage : mêmes cases, même tour. */
	boolean same(ForceFieldPlane other) {
		return axis == other.axis && cells.size() == other.cells.size() && cells.equals(other.cells) && ring.equals(other.ring);
	}

	/** Bloc du tour qui commande : la plus petite clé, la même pour tous. */
	BlockPos leader() {
		long leader = Long.MAX_VALUE;
		for (long key : ring) {
			leader = Math.min(leader, key);
		}
		return BlockPos.of(leader);
	}

	/** Retire toute la nappe de voile d'axe {@code axis} reliée à {@code start}, cases chargées seulement. */
	static void collapse(BlockPos start, Direction.Axis axis, Predicate<BlockPos> loaded, Function<BlockPos, BlockState> blocks, Consumer<BlockPos> remove) {
		if (!loaded.test(start) || !isVeil(blocks.apply(start), axis)) {
			return;
		}
		LongLinkedOpenHashSet sheet = new LongLinkedOpenHashSet();
		LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
		sheet.add(start.asLong());
		queue.enqueue(start.asLong());
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		while (!queue.isEmpty() && sheet.size() < 4 * MAX_CELLS) {
			long cell = queue.dequeueLong();
			for (Direction side : sides(axis)) {
				cursor.set(cell).move(side);
				if (!sheet.contains(cursor.asLong()) && loaded.test(cursor) && isVeil(blocks.apply(cursor), axis)) {
					sheet.add(cursor.asLong());
					queue.enqueue(cursor.asLong());
				}
			}
		}
		for (long cell : sheet) {
			remove.accept(BlockPos.of(cell));
		}
	}

	/**
	 * Cherche le passage qui contient {@code start}. La réponse est la même depuis toutes ses cases : la taille permise se mesure d'un bord à
	 * l'autre du passage, pas depuis {@code start}.
	 */
	public static Search find(BlockPos start, Direction.Axis axis, int maxSide, Predicate<BlockPos> loaded, Function<BlockPos, BlockState> blocks) {
		if (!loaded.test(start)) {
			return Search.UNLOADED;
		}
		if (!free(blocks.apply(start), axis)) {
			return Search.OPEN;
		}
		// Tri rapide : depuis cette case, on doit voir un bloc de cadre dans les quatre sens.
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		BlockPos obstacle = null;
		int missing = 0;
		for (Direction side : sides(axis)) {
			cursor.set(start);
			boolean frame = false;
			for (int i = 0; i < maxSide; i++) {
				cursor.move(side);
				if (!loaded.test(cursor)) {
					return Search.UNLOADED;
				}
				BlockState state = blocks.apply(cursor);
				if (isFrame(state)) {
					frame = true;
					break;
				}
				if (!free(state, axis)) {
					obstacle = cursor.immutable();
					break;
				}
			}
			// Un côté sans cadre peut être un obstacle à signaler ; sans rien du tout, ou deux, inutile de continuer.
			if (!frame && (obstacle == null || ++missing > 1)) {
				return Search.OPEN;
			}
		}
		if (obstacle != null) {
			return new Search(null, obstacle, false, null);
		}
		LongLinkedOpenHashSet ring = new LongLinkedOpenHashSet();
		LongLinkedOpenHashSet cells = new LongLinkedOpenHashSet();
		LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
		cells.add(start.asLong());
		queue.enqueue(start.asLong());
		Long2IntLinkedOpenHashMap depth = new Long2IntLinkedOpenHashMap();
		LongArrayFIFOQueue rim = new LongArrayFIFOQueue();
		LongArrayList touched = new LongArrayList();
		int minX = start.getX(), maxX = minX, minY = start.getY(), maxY = minY, minZ = start.getZ(), maxZ = minZ;
		while (!queue.isEmpty()) {
			long cell = queue.dequeueLong();
			boolean edge = false;
			for (Direction side : sides(axis)) {
				cursor.set(cell).move(side);
				long key = cursor.asLong();
				if (cells.contains(key)) {
					continue;
				}
				if (!loaded.test(cursor)) {
					return new Search(null, null, true, touched);
				}
				BlockState state = blocks.apply(cursor);
				if (isFrame(state)) {
					ring.add(key);
					touched.add(key);
					touched.add(side.getOpposite().ordinal());
					edge = true;
				} else if (free(state, axis)) {
					minX = Math.min(minX, cursor.getX());
					maxX = Math.max(maxX, cursor.getX());
					minY = Math.min(minY, cursor.getY());
					maxY = Math.max(maxY, cursor.getY());
					minZ = Math.min(minZ, cursor.getZ());
					maxZ = Math.max(maxZ, cursor.getZ());
					if (cells.size() >= MAX_CELLS || maxX - minX >= maxSide || maxY - minY >= maxSide || maxZ - minZ >= maxSide) {
						return new Search(null, null, false, touched);
					}
					cells.add(key);
					queue.enqueue(key);
				} else {
					return new Search(null, cursor.immutable(), false, touched);
				}
			}
			if (edge) {
				depth.put(cell, 0);
				rim.enqueue(cell);
			}
		}
		List<List<Long>> layers = new ArrayList<>();
		while (!rim.isEmpty()) {
			long cell = rim.dequeueLong();
			int at = depth.get(cell);
			while (layers.size() <= at) {
				layers.add(new ArrayList<>());
			}
			layers.get(at).add(cell);
			for (Direction side : sides(axis)) {
				long key = cursor.set(cell).move(side).asLong();
				if (cells.contains(key) && !depth.containsKey(key)) {
					depth.put(key, at + 1);
					rim.enqueue(key);
				}
			}
		}
		return new Search(new ForceFieldPlane(axis, layers.stream().map(l -> l.stream().mapToLong(Long::longValue).toArray()).toList(), ring, cells), null, false, null);
	}
}
