package com.spacecraft.client.forcefield;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import com.spacecraft.forcefield.ForceFieldFrameBlock;
import com.spacecraft.forcefield.ForceFieldFrameBlockEntity;
import com.spacecraft.forcefield.ForceFieldPlane;
import com.spacecraft.forcefield.ForceFieldSettings;
import com.spacecraft.forcefield.ForceFieldBlock;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Les voiles allumés que voit ce joueur, dans le monde et à bord des vaisseaux. Recherchés seulement quand leurs blocs changent. */
final class ForceFieldPanels {
	record Key(int ship, Direction.Axis axis, long corner) {
	}

	/** Un voile. {@code ship} : le vaisseau qui le porte, ou null dans le monde ; les cases sont dans son repère. */
	static final class Panel {
		private final @Nullable ShipEntity ship;
		private final Direction.Axis axis;
		private final LongSet cells;
		private final AABB box;
		final Direction.Axis uAxis;
		final Direction.Axis vAxis;
		/** Position du plan sur son axe. */
		final double plane;
		final Key key;
		/** Les cases réunies en grands rectangles : u, v, u, v à la suite. */
		final int[] rects;
		/** Où était le regard à l'image d'avant, dans ce repère. */
		@Nullable Vec3 eye;

		Panel(@Nullable ShipEntity ship, Direction.Axis axis, LongSet cells, AABB box) {
			this.ship = ship;
			this.axis = axis;
			this.cells = cells;
			this.box = box;
			uAxis = axis == Direction.Axis.X ? Direction.Axis.Z : Direction.Axis.X;
			vAxis = axis == Direction.Axis.Y ? Direction.Axis.Z : Direction.Axis.Y;
			plane = box.min(axis) + 0.5;
			key = new Key(ship == null ? -1 : ship.getId(), axis, BlockPos.containing(box.getMinPosition()).asLong());
			rects = merge();
		}

		@Nullable ShipEntity ship() {
			return ship;
		}

		Direction.Axis axis() {
			return axis;
		}

		LongSet cells() {
			return cells;
		}

		AABB box() {
			return box;
		}

		Vec3 at(double u, double v, double w) {
			return switch (axis) {
				case X -> new Vec3(w, v, u);
				case Y -> new Vec3(u, w, v);
				case Z -> new Vec3(u, v, w);
			};
		}

		boolean has(int u, int v) {
			int w = (int) Math.floor(plane);
			return cells.contains(switch (axis) {
				case X -> BlockPos.asLong(w, v, u);
				case Y -> BlockPos.asLong(u, w, v);
				case Z -> BlockPos.asLong(u, v, w);
			});
		}

		private int[] merge() {
			int fromU = (int) box.min(uAxis);
			int fromV = (int) box.min(vAxis);
			int nu = (int) box.max(uAxis) - fromU;
			int nv = (int) box.max(vAxis) - fromV;
			boolean[] left = new boolean[nu * nv];
			for (int i = 0; i < left.length; i++) {
				left[i] = has(fromU + i % nu, fromV + i / nu);
			}
			List<int[]> found = new ArrayList<>();
			for (int i = 0; i < left.length; i++) {
				if (!left[i]) {
					continue;
				}
				int u = i % nu;
				int v = i / nu;
				int toU = u;
				while (toU < nu && left[v * nu + toU]) {
					toU++;
				}
				int toV = v;
				grow:
				while (toV < nv) {
					for (int x = u; x < toU; x++) {
						if (!left[toV * nu + x]) {
							break grow;
						}
					}
					for (int x = u; x < toU; x++) {
						left[toV * nu + x] = false;
					}
					toV++;
				}
				found.add(new int[] {fromU + u, fromV + v, fromU + toU, fromV + toV});
			}
			return found.stream().flatMapToInt(java.util.Arrays::stream).toArray();
		}
	}

	private record ShipPanels(long version, long tick, List<Panel> panels) {
	}

	private static final LongSet FRAMES = new LongOpenHashSet();
	/** Par vaisseau chargé ; les vaisseaux partis en sortent deux fois par seconde ({@link #world}). */
	private static final Map<ShipEntity, ShipPanels> SHIPS = new IdentityHashMap<>();
	/** Cases à surveiller dans le monde : les passages trouvés à la dernière recherche. */
	private static final LongSet WATCHED = new LongOpenHashSet();
	private static @Nullable ClientLevel current;
	private static List<Panel> world = List.of();
	private static long signature;

	private ForceFieldPanels() {
	}

	static void load(BlockEntity entity, ClientLevel level) {
		follow(level);
		if (entity instanceof ForceFieldFrameBlockEntity frame && !frame.isHosted()) {
			FRAMES.add(entity.getBlockPos().asLong());
		}
	}

	static void unload(BlockEntity entity, ClientLevel level) {
		if (entity instanceof ForceFieldFrameBlockEntity frame && !frame.isHosted()) {
			FRAMES.remove(entity.getBlockPos().asLong());
		}
	}

	/** Monde quitté ou changé : rien de l'ancien n'est gardé. */
	static void follow(@Nullable ClientLevel level) {
		if (current != level) {
			current = level;
			FRAMES.clear();
			WATCHED.clear();
			SHIPS.clear();
			world = List.of();
			signature = 0L;
		}
	}

	static List<Panel> world(ClientLevel level) {
		follow(level);
		if (level.getGameTime() % 10 == 0) {
			SHIPS.keySet().removeIf(ShipEntity::isRemoved);
			long now = signature(level);
			if (now != signature) {
				WATCHED.clear();
				world = FRAMES.isEmpty() ? List.of() : search(FRAMES, null, level::getBlockState, WATCHED);
				signature = signature(level);
			}
		}
		return world;
	}

	/** Change dès qu'un cadre ou une case de voile change, sans refaire la recherche. */
	private static long signature(ClientLevel level) {
		if (FRAMES.isEmpty()) {
			return 0L;
		}
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		long sum = FRAMES.size();
		for (long key : FRAMES) {
			sum += mix(key, level.getBlockState(cursor.set(key)));
			for (Direction side : Direction.values()) {
				BlockState state = level.getBlockState(cursor.set(key).move(side));
				if (state.getBlock() instanceof ForceFieldBlock) {
					sum += mix(cursor.asLong(), state);
				}
			}
		}
		for (long key : WATCHED) {
			sum += level.getBlockState(cursor.set(key)).getBlock() instanceof ForceFieldBlock ? key * 31L + 7L : 0L;
		}
		return sum;
	}

	private static long mix(long key, BlockState state) {
		return (key ^ (long) System.identityHashCode(state) << 17) * 0x9E3779B97F4A7C15L;
	}

	static List<Panel> aboard(ShipEntity ship, long tick) {
		ShipPanels known = SHIPS.get(ship);
		if (known != null && tick - known.tick < 10) {
			return known.panels;
		}
		long version = ship.getStorage().modificationCount();
		if (known != null && known.version == version) {
			return known.panels;
		}
		LongSet frames = frames(ship.getStorage());
		List<Panel> panels = frames.isEmpty() ? List.of() : search(frames, ship, ship::getBlockState, null);
		SHIPS.put(ship, new ShipPanels(version, tick, panels));
		return panels;
	}

	/** Cadres d'un vaisseau qui porte du voile ; sans voile, un compteur par section suffit, et seules les sections à cadres sont lues. */
	private static LongSet frames(ShipBlockStorage storage) {
		LongSet frames = new LongOpenHashSet();
		if (storage.builtCount() == storage.blockCount()) {
			return frames;
		}
		for (long key : storage.sectionKeys()) {
			ShipSection section = storage.section(key);
			if (section == null || !section.maybeHas(state -> state.getBlock() instanceof ForceFieldFrameBlock)) {
				continue;
			}
			int ox = SectionPos.sectionToBlockCoord(SectionPos.x(key)), oy = SectionPos.sectionToBlockCoord(SectionPos.y(key)),
				oz = SectionPos.sectionToBlockCoord(SectionPos.z(key));
			for (int i = 0; i < 4096; i++) {
				int x = i & 15, y = i >> 8, z = i >> 4 & 15;
				if (section.get(x, y, z).getBlock() instanceof ForceFieldFrameBlock) {
					frames.add(BlockPos.asLong(ox + x, oy + y, oz + z));
				}
			}
		}
		return frames;
	}

	private static List<Panel> search(LongSet frames, @Nullable ShipEntity ship, Function<BlockPos, BlockState> blocks, @Nullable LongSet watched) {
		List<Panel> panels = new ArrayList<>();
		for (long key : frames) {
			BlockPos frame = BlockPos.of(key);
			for (Direction side : Direction.values()) {
				BlockPos start = frame.relative(side);
				BlockState state = blocks.apply(start);
				if (!(state.getBlock() instanceof ForceFieldBlock) || state.getValue(ForceFieldBlock.AXIS) == side.getAxis()) {
					continue;
				}
				Direction.Axis axis = state.getValue(ForceFieldBlock.AXIS);
				long first = start.asLong();
				boolean seen = false;
				for (Panel panel : panels) {
					seen |= panel.axis == axis && panel.cells.contains(first);
				}
				if (seen) {
					continue;
				}
				ForceFieldPlane plane = ForceFieldPlane.find(start, axis, ForceFieldSettings.SIDE_LIMIT, pos -> true, blocks).plane();
				if (plane == null) {
					continue;
				}
				LongSet cells = new LongOpenHashSet(plane.size());
				AABB box = new AABB(start);
				BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
				for (long cell : plane.cells()) {
					if (watched != null) {
						watched.add(cell);
					}
					if (blocks.apply(cursor.set(cell)).getBlock() instanceof ForceFieldBlock) {
						cells.add(cell);
						box = box.minmax(new AABB(cursor));
					}
				}
				panels.add(new Panel(ship, axis, cells, box));
			}
		}
		return panels;
	}
}
