package com.spacecraft.content.block;

import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.mixin.ChunkMapAccessor;
import com.spacecraft.ship.light.ShipLightEngine;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;

/**
 * Lumière des blocs en relief posés avant de l'être. Un chunk garde sur le disque la lumière de ses cases : celle d'un bloc qui était
 * un cube plein y vaut 0, et vanilla ne la recalcule que si un bloc voisin change. Les faces en retrait de ce bloc, éclairées par sa
 * propre case, resteraient noires, éclairage lissé coupé.
 *
 * <p>Au chargement d'un chunk (serveur), les cases concernées sont soumises au moteur de lumière ({@code checkBlock}, celui d'une pose) :
 * blocs qui laissent désormais entrer la lumière ({@link #letsLightIn}), sombres alors qu'une case voisine éclairée leur est ouverte. La
 * lumière se propage de là aux cases derrière elles et vanilla la sauvegarde. Aucun bloc n'est écrit. Une fois le chunk réenregistré, ces
 * cases ne sont plus sombres et il ne reste que la lecture. Une section dont la palette n'a aucun de ces blocs n'est pas parcourue.
 *
 * <p>Vanilla n'envoie un changement de lumière qu'aux joueurs dont le chunk est au bord de la vue : les autres le recalculent en
 * recevant le bloc changé, et ici aucun bloc ne change. La lumière corrigée part donc avec le chunk ({@link #sendWhenLit}), ou, pour qui
 * l'a déjà reçu, dans un paquet par chunk et par tick ({@link #send}).
 */
public final class ReliefLight {
	private static final LightLayer[] LAYERS = LightLayer.values();
	private static final Direction[] DIRECTIONS = Direction.values();
	/** Lumière voisine à partir de laquelle la case en reçoit au moins 1. */
	private static final int LIT_NEIGHBOUR = 2;
	/** Corrections du tick en cours, par niveau. Fil du serveur. */
	private static final Map<ServerLevel, Batch> BATCHES = new IdentityHashMap<>();

	private ReliefLight() {
	}

	/**
	 * Chunks corrigés dans un tick : lumières attendues, et sections à renvoyer par chunk éclairé ({@link ChunkPos#pack}), aux indices de
	 * {@link ClientboundLightUpdatePacket}.
	 */
	private static final class Batch {
		private final List<CompletableFuture<?>> lit = new ArrayList<>();
		private final Long2ObjectMap<BitSet> chunks = new Long2ObjectOpenHashMap<>();
	}

	public static void initialize() {
		ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> {
			if (!generated) {
				refresh(level, chunk);
			}
		});
		ServerTickEvents.END_LEVEL_TICK.register(ReliefLight::endLevelTick);
		ServerLevelEvents.UNLOAD.register((server, level) -> BATCHES.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> BATCHES.clear());
	}

	/** Soumet au moteur de lumière les cases en relief restées sombres d'un chunk chargé ; renvoie leur nombre. Fil du serveur. */
	public static int refresh(ServerLevel level, LevelChunk chunk) {
		ThreadedLevelLightEngine engine = level.getChunkSource().getLightEngine();
		BitSet touched = new BitSet();
		int[] checked = {0};
		chunk.findBlocks(ReliefLight::letsLightIn, (pos, state) -> {
			if (isStale(level, chunk, engine, pos, state)) {
				engine.checkBlock(pos);
				checked[0]++;
				// La section et ses voisines : une case corrigée reçoit au plus 14, sa lumière ne va pas plus loin.
				int section = SectionPos.blockToSectionCoord(pos.getY()) - engine.getMinLightSection();
				touched.set(Math.max(0, section - 1), section + 2);
			}
		});
		if (checked[0] > 0) {
			sendWhenLit(level, chunk.getPos(), engine, touched);
		}
		return checked[0];
	}

	/**
	 * Le chunk et ses huit voisins (la lumière ne va pas plus loin) attendent, pour être envoyés, que les cases soumises soient éclairées.
	 * Ceux qui sont déjà prêts à partir, donc peut-être reçus, sont complétés ensuite ({@link #send}). L'attente porte sur le chunk
	 * corrigé, pas sur chaque voisin ({@code ChunkMap#waitForLightBeforeSending}) : les tâches de lumière d'un voisin peuvent passer avant
	 * les siennes.
	 */
	private static void sendWhenLit(ServerLevel level, ChunkPos center, ThreadedLevelLightEngine engine, BitSet touched) {
		ChunkMapAccessor chunks = (ChunkMapAccessor) level.getChunkSource().chunkMap;
		CompletableFuture<?> lit = engine.waitForPendingTasks(center.x(), center.z());
		Batch batch = BATCHES.computeIfAbsent(level, key -> new Batch());
		batch.lit.add(lit);
		ChunkPos.rangeClosed(center, 1).forEach(pos -> {
			ChunkHolder holder = chunks.spacecraft$getVisibleChunkIfPresent(pos.pack());
			if (holder != null && holder.getTickingChunk() == null) {
				holder.addSendDependency(lit);
			} else {
				batch.chunks.computeIfAbsent(pos.pack(), key -> new BitSet()).or(touched);
			}
		});
	}

	/** Fin du tick : les corrections du tick partent ensemble, une fois toutes éclairées. */
	private static void endLevelTick(ServerLevel level) {
		Batch batch = BATCHES.remove(level);
		if (batch != null && !batch.chunks.isEmpty()) {
			CompletableFuture.allOf(batch.lit.toArray(CompletableFuture[]::new)).thenRunAsync(() -> send(level, batch.chunks), level.getServer());
		}
	}

	/**
	 * Envoie les sections corrigées aux joueurs qui ont déjà ces chunks, un paquet par chunk. Les joueurs sont lus maintenant, la lumière
	 * faite : qui a reçu un chunk pendant le calcul l'a eu avec son ancienne lumière ; qui l'attend encore le recevra avec la nouvelle.
	 */
	private static void send(ServerLevel level, Long2ObjectMap<BitSet> corrected) {
		ChunkMap chunks = level.getChunkSource().chunkMap;
		ThreadedLevelLightEngine engine = level.getChunkSource().getLightEngine();
		for (Long2ObjectMap.Entry<BitSet> entry : corrected.long2ObjectEntrySet()) {
			ChunkPos pos = ChunkPos.unpack(entry.getLongKey());
			List<ServerPlayer> players = chunks.getPlayers(pos, false);
			if (!players.isEmpty()) {
				ClientboundLightUpdatePacket packet = new ClientboundLightUpdatePacket(pos, engine, entry.getValue(), entry.getValue());
				players.forEach(player -> player.connection.send(packet));
			}
		}
	}

	/** Bloc en relief où la lumière entre : cube en relief, ou case {@code lightPassing} (ou ajourée) d'un bloc à empreinte. */
	private static boolean letsLightIn(BlockState state) {
		return state.getLightDampening() == 1 && state.getBlock() instanceof SEBlock block
			&& (block instanceof FootprintBlock || ConstructibleBehaviour.isReliefCube(state));
	}

	/**
	 * Case sans lumière (du ciel ou des blocs) à côté d'une case assez éclairée pour lui en donner. Une face commune fermée (neige posée
	 * dessus, dos d'une pente, dalle) n'en laisse pas passer : la case reste sombre à bon droit, et le serait encore après un calcul.
	 */
	private static boolean isStale(ServerLevel level, LevelChunk chunk, LevelLightEngine engine, BlockPos pos, BlockState state) {
		for (LightLayer layer : LAYERS) {
			LayerLightEventListener light = engine.getLayerListener(layer);
			if (light.getLightValue(pos) != 0) {
				continue;
			}
			for (Direction direction : DIRECTIONS) {
				BlockPos neighbour = pos.relative(direction);
				if (light.getLightValue(neighbour) >= LIT_NEIGHBOUR && !isClosed(level, chunk, neighbour, state, direction)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Règle du moteur de lumière, de la case au voisin {@code neighbour} ; un chunk absent est fermé, comme pour lui. */
	private static boolean isClosed(ServerLevel level, LevelChunk chunk, BlockPos neighbour, BlockState state, Direction direction) {
		int x = SectionPos.blockToSectionCoord(neighbour.getX());
		int z = SectionPos.blockToSectionCoord(neighbour.getZ());
		LightChunk around = x == chunk.getPos().x() && z == chunk.getPos().z() ? chunk : level.getChunkSource().getChunkForLighting(x, z);
		return around == null || ShipLightEngine.shapeOccludes(state, around.getBlockState(neighbour), direction);
	}
}
