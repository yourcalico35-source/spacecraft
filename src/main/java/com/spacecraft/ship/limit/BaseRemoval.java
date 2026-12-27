package com.spacecraft.ship.limit;

import com.spacecraft.content.block.comms.Transmitter;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.WorldPaintStore;
import com.spacecraft.ship.SharedTickets;
import com.spacecraft.ship.assembly.ShipAssembler;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Retrait du monde d'une base que son propriétaire supprime ({@link GridDeletion}, contrôles déjà faits), étalé : au plus
 * {@value #BLOCKS_PER_TICK} blocs par tick pour tout le serveur, le premier lot tout de suite (toutes les bases d'articulation
 * comprises : leurs têtes viennent de partir, aucune ne doit en refaire une). Comme un assemblage ({@link ShipAssembler}), les blocs
 * partent sans rien lâcher ni prévenir leurs voisins ; leur contenu part avec eux. Seuls partent les blocs du mod
 * ({@link DeletionGroup#removed}) : ceux de Minecraft et des autres mods ne sont que des voisins.
 * <ol>
 *   <li>Blocs qui portent des données d'abord : la base cesse d'être une grille, et un arrêt brutal au milieu ne laisse que de
 *       l'armure, qui ne compte pas. Tant qu'il en reste, ce qui subsiste ne compte plus ({@link #covers}) ; le dernier parti, la
 *       base quitte le registre.</li>
 *   <li>Le reste, section par section.</li>
 *   <li>Voisins restés en place (sol, eau, maison attenante, torche qui y était accrochée et tombe) : une seule mise à jour, à la
 *       fin.</li>
 * </ol>
 * Un bloc changé entre-temps (cassé, remplacé) est laissé. Les chunks sont tenus chargés jusqu'au bout ; à l'arrêt du serveur, le
 * retrait est achevé d'un coup. Fil du serveur.
 */
final class BaseRemoval {
	/** Blocs retirés, ou voisins mis à jour, par tick au plus, toutes suppressions confondues. */
	static final int BLOCKS_PER_TICK = 512;
	private static final int REFRESH_INTERVAL = 20;

	/** Retraits en cours, dans l'ordre des demandes. */
	private static final List<BaseRemoval> RUNNING = new ArrayList<>();
	/** Tick en cours et ce qu'il reste à y faire. */
	private static int budgetTick = -1;
	private static int budget;

	/** Bloc retiré dont les voisins sont à prévenir à la fin : l'un d'eux reste. */
	private record Edge(BlockPos pos, BlockState previous) {
	}

	final UUID player;
	private final ServerLevel level;
	/** Cases à retirer. */
	private final LongOpenHashSet cells;
	private final Long2ObjectMap<BlockEntity> blockEntities;
	private final long[] order;
	/** Bloc attendu à chaque case de {@link #order}. */
	private final Block[] blocks;
	/** Bases d'articulation, en tête de {@link #order}. */
	private final int joints;
	private final List<Edge> edges = new ArrayList<>();
	private final Consumer<BaseRemoval> done;
	private List<ChunkPos> held = List.of();
	private int next;
	private int nextEdge;
	private int removed;
	private boolean forgotten;
	private long refreshed;

	private BaseRemoval(UUID player, DeletionGroup group, Consumer<BaseRemoval> done) {
		this.player = player;
		this.level = group.level;
		this.cells = group.removed;
		this.blockEntities = group.worldBlockEntities;
		this.done = done;
		this.order = order(cells, blockEntities);
		this.blocks = new Block[order.length];
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (int i = 0; i < order.length; i++) {
			blocks[i] = level.getBlockState(cursor.set(order[i])).getBlock();
		}
		this.joints = (int) blockEntities.values().stream().filter(JointBaseBlockEntity.class::isInstance).count();
	}

	private static long[] order(LongOpenHashSet cells, Long2ObjectMap<BlockEntity> blockEntities) {
		LongArrayList first = new LongArrayList();
		LongArrayList holders = new LongArrayList();
		LongArrayList rest = new LongArrayList();
		for (LongIterator iterator = cells.iterator(); iterator.hasNext();) {
			long key = iterator.nextLong();
			BlockEntity blockEntity = blockEntities.get(key);
			(blockEntity == null ? rest : blockEntity instanceof JointBaseBlockEntity ? first : holders).add(key);
		}
		LongArrayList order = new LongArrayList(cells.size());
		for (LongArrayList part : List.of(first, holders, rest)) {
			part.sort((a, b) -> Long.compare(SectionPos.blockToSection(a), SectionPos.blockToSection(b)));
			order.addAll(part);
		}
		return order.toLongArray();
	}

	/** Commence le retrait et en fait le premier lot ; {@code done} est appelé une fois fini (peut-être avant le retour). */
	static BaseRemoval start(UUID player, DeletionGroup group, Consumer<BaseRemoval> done) {
		BaseRemoval removal = new BaseRemoval(player, group, done);
		removal.hold();
		RUNNING.add(removal);
		int left = remaining(group.level.getServer());
		budget = left - removal.step(Math.max(left, removal.joints));
		return removal;
	}

	/** Ce bloc est-il celui d'une base en cours de retrait : elle, ou un morceau qui en reste, ne compte déjà plus. */
	static boolean covers(ResourceKey<Level> dimension, BlockPos pos) {
		for (BaseRemoval removal : RUNNING) {
			if (removal.level.dimension().equals(dimension) && removal.cells.contains(pos.asLong())) {
				return true;
			}
		}
		return false;
	}

	/** Un retrait demandé par ce joueur est-il en cours ? */
	static boolean isRunning(UUID player) {
		for (BaseRemoval removal : RUNNING) {
			if (removal.player.equals(player)) {
				return true;
			}
		}
		return false;
	}

	static boolean anyRunning() {
		return !RUNNING.isEmpty();
	}

	/** Blocs que ce tick permet encore. */
	private static int remaining(MinecraftServer server) {
		if (server.getTickCount() != budgetTick) {
			budgetTick = server.getTickCount();
			budget = BLOCKS_PER_TICK;
		}
		return Math.max(0, budget);
	}

	/** Un tick : le budget va aux retraits dans l'ordre des demandes. */
	static void tick(MinecraftServer server) {
		for (BaseRemoval removal : List.copyOf(RUNNING)) {
			removal.refresh();
			int left = remaining(server);
			if (left > 0) {
				budget = left - removal.step(left);
			}
		}
	}

	/** Arrêt du serveur : chaque retrait commencé est achevé avant la dernière sauvegarde. */
	static void finishAll() {
		for (BaseRemoval removal : List.copyOf(RUNNING)) {
			removal.step(Integer.MAX_VALUE);
		}
		RUNNING.clear();
		budgetTick = -1;
	}

	/** Niveau déchargé : ses retraits s'arrêtent là. */
	static void forget(ServerLevel level) {
		RUNNING.removeIf(removal -> removal.level == level);
	}

	boolean finished() {
		return next == order.length && nextEdge == edges.size();
	}

	/** Blocs retirés jusqu'ici. */
	int removed() {
		return removed;
	}

	/** Retire des blocs, puis prévient les voisins, {@code allowed} en tout au plus ; renvoie ce qui a été fait. */
	private int step(int allowed) {
		int used = Math.min(allowed, order.length - next);
		if (used > 0) {
			removeBatch(next + used);
		}
		if (!forgotten && next >= blockEntities.size()) {
			forgotten = true;
			forgetBases();
		}
		while (next == order.length && nextEdge < edges.size() && used < allowed) {
			Edge edge = edges.get(nextEdge++);
			// Au bord de la zone chargée, prévenir un voisin chargerait son chunk : personne ne le voit, il reste tel quel.
			if (ShipAssembler.isBlockTicking(level, edge.pos())) {
				ShipAssembler.notifyBlockChanged(level, edge.pos(), edge.previous());
			}
			used++;
		}
		if (finished() && RUNNING.remove(this)) {
			release();
			done.accept(this);
		}
		return used;
	}

	private void removeBatch(int end) {
		List<BlockPos> batch = new ArrayList<>(end - next);
		for (; next < end; next++) {
			BlockPos pos = BlockPos.of(order[next]);
			LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
			if (chunk != null && chunk.getBlockState(pos).getBlock() == blocks[next] && chunk.getBlockEntity(pos) == blockEntities.get(order[next])) {
				batch.add(pos);
			}
		}
		// Peintures retirées en une fois : le retrait bloc par bloc n'a plus rien à effacer.
		WorldPaintStore.setAll(level, batch, pos -> Paint.NONE);
		for (BlockPos pos : batch) {
			BlockState state = level.getBlockState(pos);
			if (level.getBlockEntity(pos) instanceof SEBlockEntity blockEntity) {
				// Le retrait silencieux ne prévient pas les registres qui survivent au bloc (écrans d'un programme, GPS).
				blockEntity.onBlockRemoved();
				if (state.getBlock() instanceof Transmitter) {
					GpsRegistry.get(level.getServer()).remove(GpsEntry.Key.world(level.dimension(), pos));
				}
			}
			if (level.setBlock(pos, state.getFluidState().createLegacyBlock(), ShipAssembler.SILENT_FLAGS)) {
				removed++;
				if (touchesOutside(pos)) {
					edges.add(new Edge(pos, state));
				}
			}
		}
	}

	private boolean touchesOutside(BlockPos pos) {
		for (Direction direction : Direction.values()) {
			BlockPos neighbour = pos.relative(direction);
			if (cells.contains(neighbour.asLong())) {
				continue;
			}
			LevelChunk chunk = level.getChunkSource().getChunkNow(neighbour.getX() >> 4, neighbour.getZ() >> 4);
			if (chunk != null && !chunk.getBlockState(neighbour).isAir()) {
				return true;
			}
		}
		return false;
	}

	/** Plus aucun bloc fonctionnel : la base (et ses morceaux, si le retrait a duré) quitte le registre sans attendre sa grille. */
	private void forgetBases() {
		BaseRegistry registry = BaseRegistry.get(level.getServer());
		LongOpenHashSet chunks = new LongOpenHashSet();
		for (long key : order) {
			chunks.add(ChunkPos.pack(BlockPos.getX(key) >> 4, BlockPos.getZ(key) >> 4));
		}
		for (long id : registry.idsIn(level.dimension(), chunks)) {
			BaseRegistry.Base base = registry.get(id);
			if (base != null && blockEntities.containsKey(base.anchor().asLong())
				&& !(level.getBlockEntity(base.anchor()) instanceof SEBlockEntity)) {
				registry.remove(id);
			}
		}
	}

	// --- Chunks tenus chargés -----------------------------------------------------------------------------------------

	private void hold() {
		List<ChunkPos> chunks = new ArrayList<>();
		LongOpenHashSet seen = new LongOpenHashSet();
		for (long key : order) {
			ChunkPos chunk = new ChunkPos(BlockPos.getX(key) >> 4, BlockPos.getZ(key) >> 4);
			if (seen.add(chunk.pack())) {
				chunks.add(chunk);
				SharedTickets.acquire(level, GridLoading.TICKET, chunk, 0);
			}
		}
		held = chunks;
		refreshed = level.getServer().getTickCount();
	}

	private void refresh() {
		long now = level.getServer().getTickCount();
		if (now - refreshed >= REFRESH_INTERVAL) {
			refreshed = now;
			for (ChunkPos chunk : held) {
				SharedTickets.refresh(level, GridLoading.TICKET, chunk, 0);
			}
		}
	}

	private void release() {
		for (ChunkPos chunk : held) {
			SharedTickets.release(level, GridLoading.TICKET, chunk, 0);
		}
		held = List.of();
	}
}
