package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.ReliefLight;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.registry.ModBlocks;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Lumière des blocs en relief posés quand ils étaient des cubes pleins ({@link ReliefLight}) : un chunk enregistré avec leur ancienne
 * lumière (0 dans leur case) la retrouve au chargement, sans qu'aucun bloc change ; coût de cette lecture par chunk.
 */
public class ReliefLightGameTests {
	private static final String[] LIGHT_TAGS = {"BlockLight", "SkyLight"};
	/** Chunks déchargés ({@link ChunkPos#pack}), notés par un écouteur posé une seule fois. */
	private static final Set<Long> UNLOADED = ConcurrentHashMap.newKeySet();
	private static boolean listening;

	private static void listenUnloads() {
		if (!listening) {
			listening = true;
			ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> UNLOADED.add(chunk.getPos().pack()));
		}
	}

	/** Lumière (blocs, ciel) de toutes les cases du chunk sur {@code height} étages à partir de {@code y}. */
	private static Map<BlockPos, List<Integer>> light(ServerLevel level, ChunkPos chunk, int y, int height) {
		Map<BlockPos, List<Integer>> light = new LinkedHashMap<>();
		for (BlockPos pos : BlockPos.betweenClosed(chunk.getBlockAt(0, y, 0), chunk.getBlockAt(15, y + height - 1, 15))) {
			light.put(pos.immutable(), List.of(level.getBrightness(LightLayer.BLOCK, pos), level.getBrightness(LightLayer.SKY, pos)));
		}
		return light;
	}

	/** Met à 0 la lumière enregistrée des cases {@code cells} ; renvoie le nombre de valeurs qui n'y étaient pas. */
	private static int darken(CompoundTag chunk, List<BlockPos> cells) {
		int darkened = 0;
		ListTag sections = chunk.getListOrEmpty("sections");
		for (int i = 0; i < sections.size(); i++) {
			CompoundTag section = sections.getCompoundOrEmpty(i);
			int sectionY = section.getByteOr("Y", (byte) 0);
			for (String name : LIGHT_TAGS) {
				byte[] light = section.getByteArray(name).orElse(null);
				if (light == null) {
					continue;
				}
				for (BlockPos cell : cells) {
					if (cell.getY() >> 4 != sectionY) {
						continue;
					}
					int index = (cell.getY() & 15) << 8 | (cell.getZ() & 15) << 4 | cell.getX() & 15;
					int kept = (index & 1) == 0 ? 0xF0 : 0x0F;
					if ((light[index >> 1] & ~kept & 0xFF) != 0) {
						light[index >> 1] &= (byte) kept;
						darkened++;
					}
				}
				section.putByteArray(name, light);
			}
		}
		return darkened;
	}

	/**
	 * Vrai déchargement, fichier du chunk ramené à la lumière d'avant (0 dans toutes les cases en relief), vrai rechargement : la lumière
	 * de tout le chunk redevient celle d'une pose neuve, au cœur d'un amas aussi, et le chunk est à réenregistrer. Cubes en relief, blocs
	 * à empreinte (assembleur au bord du chunk, réservoir) et lampe voisine ; plus rien n'est à refaire ensuite.
	 */
	@GameTest(maxTicks = 2400)
	public void oldLightIsRefreshedWhenAChunkLoads(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ChunkPos home = ChunkPos.containing(helper.absolutePos(BlockPos.ZERO));
		ChunkPos far = new ChunkPos(home.x() + 160, home.z() + 48);
		ChunkMap storage = level.getChunkSource().chunkMap;
		listenUnloads();
		UNLOADED.remove(far.pack());
		level.setChunkForced(far.x(), far.z(), true);
		LevelChunk chunk = level.getChunk(far.x(), far.z());
		int ground = level.getHeight(Heightmap.Types.WORLD_SURFACE, far.getBlockX(8), far.getBlockZ(8));
		List<BlockPos> relief = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(far.getBlockAt(4, ground, 4), far.getBlockAt(6, ground + 2, 6))) {
			relief.add(pos.immutable());
			level.setBlock(pos, ModBlocks.CONVEYOR_JUNCTION.defaultBlockState(), Block.UPDATE_ALL);
		}
		level.setBlock(far.getBlockAt(10, ground, 10), ModBlocks.GYROSCOPE.defaultBlockState(), Block.UPDATE_ALL);
		relief.add(far.getBlockAt(10, ground, 10));
		level.setBlock(far.getBlockAt(11, ground, 10), Blocks.GLOWSTONE.defaultBlockState(), Block.UPDATE_ALL);
		level.setBlock(far.getBlockAt(0, ground, 12), ((FootprintEntityBlock) ModBlocks.ASSEMBLER).mainState(ShapeOrientation.NORTH_UP), Block.UPDATE_ALL);
		relief.addAll(List.of(far.getBlockAt(0, ground, 12), far.getBlockAt(0, ground, 13)));
		level.setBlock(far.getBlockAt(13, ground, 3), ((FootprintEntityBlock) ModBlocks.OXYGEN_TANK_1X2X1).mainState(ShapeOrientation.NORTH_UP),
			Block.UPDATE_ALL);
		relief.addAll(List.of(far.getBlockAt(13, ground, 3), far.getBlockAt(13, ground + 1, 3)));
		BlockPos heart = far.getBlockAt(5, ground, 5);
		List<Map<BlockPos, List<Integer>>> before = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				helper.assertFalse(level.getChunkSource().getLightEngine().hasLightWork(), "lumière pas encore calculée");
				helper.assertValueEqual(level.getBrightness(LightLayer.SKY, heart), 13, "ciel au cœur de l'amas, neuf");
				helper.assertValueEqual(level.getBrightness(LightLayer.BLOCK, far.getBlockAt(10, ground, 10)), 14, "lampe dans la case voisine, neuve");
			})
			.thenExecuteAfter(2, () -> {
				before.add(light(level, far, ground - 1, 6));
				for (BlockPos cell : relief) {
					helper.assertTrue(before.getFirst().get(cell).get(1) > 0, "case neuve sans lumière du ciel : " + cell.toShortString());
				}
				level.setChunkForced(far.x(), far.z(), false);
			})
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				helper.assertTrue(UNLOADED.contains(far.pack()), "chunk lointain encore chargé");
			})
			.thenExecuteAfter(2, () -> {
				CompoundTag saved = storage.read(far).join().orElseThrow();
				int darkened = darken(saved, relief);
				helper.assertTrue(darkened >= relief.size(), "valeurs assombries dans le fichier : " + darkened);
				storage.write(far, saved).join();
				level.setChunkForced(far.x(), far.z(), true);
				helper.assertTrue(level.getChunk(far.x(), far.z()) != chunk, "chunk rechargé sans déchargement");
			})
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				Map<BlockPos, List<Integer>> after = light(level, far, ground - 1, 6);
				before.getFirst().forEach((pos, expected) -> helper.assertValueEqual(after.get(pos), expected,
					"lumière (blocs, ciel) de " + level.getBlockState(pos).getBlock() + " en " + pos.toShortString()));
			})
			.thenExecute(() -> {
				LevelChunk reloaded = level.getChunk(far.x(), far.z());
				try {
					helper.assertValueEqual(ReliefLight.refresh(level, reloaded), 0, "cases encore sombres");
				} finally {
					for (BlockPos pos : BlockPos.betweenClosed(far.getBlockAt(0, ground, 0), far.getBlockAt(15, ground + 3, 15))) {
						level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
					}
					level.setChunkForced(far.x(), far.z(), false);
				}
			})
			.thenSucceed();
	}

	/**
	 * Coût par chunk chargé (médiane de 200 lectures) : un chunk sans aucun bloc du mod aux 24 sections de 16 blocs vanilla différents
	 * (terrain ordinaire), le même à 200 blocs différents par section (pire cas), puis un chunk de quatre sections pleines de blocs en
	 * relief (16 384 cases), déjà éclairé.
	 */
	@GameTest
	public void refreshCostPerChunk(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ChunkPos home = ChunkPos.containing(helper.absolutePos(BlockPos.ZERO));
		List<BlockState> vanilla = BuiltInRegistries.BLOCK.stream()
			.filter(block -> BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals("minecraft") && !block.defaultBlockState().isAir())
			.limit(200).map(Block::defaultBlockState).toList();
		// Chunks détachés du monde, à la place de celui du test : seule la lumière est lue dans le monde.
		LevelChunk plain = new LevelChunk(level, home);
		LevelChunk varied = new LevelChunk(level, home);
		LevelChunk full = new LevelChunk(level, home);
		for (int section = 0; section < plain.getSectionsCount(); section++) {
			fill(plain.getSection(section), vanilla.subList(0, 16));
			fill(varied.getSection(section), vanilla);
		}
		List<BlockState> relief = List.of(ModBlocks.CONVEYOR_JUNCTION.defaultBlockState(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(),
			ModBlocks.GYROSCOPE.defaultBlockState(), ModBlocks.ASSEMBLER.defaultBlockState());
		int above = full.getSectionIndex(helper.absolutePos(BlockPos.ZERO).getY()) + 2;
		for (int section = above; section < above + 4; section++) {
			fill(full.getSection(section), relief);
		}
		double none = median(level, plain);
		double worst = median(level, varied);
		double many = median(level, full);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ReliefLight] coût par chunk chargé : %.1f µs sans bloc du mod (%.1f µs au "
			+ "pire), %.0f µs avec 16 384 cases en relief", none, worst, many));
		helper.assertTrue(none <= 50.0, "chunk sans bloc du mod : " + none + " µs");
		helper.assertTrue(worst <= 200.0, "chunk varié sans bloc du mod : " + worst + " µs");
		helper.assertTrue(many <= 20_000.0, "chunk de 16 384 cases en relief : " + many + " µs");
		helper.succeed();
	}

	/**
	 * Rafale d'une grande base d'avant la mise en relief : 16 chunks chargés dans le même tick, chacun de 1 024 cases en relief sombres, en
	 * damier, sous les yeux d'un joueur qui les a déjà reçus. Chaque chunk éclairé (les seize et leurs vingt voisins) ne part qu'une fois,
	 * réduit aux sections touchées et à leurs voisines, et sa lumière est la bonne. Temps du fil du serveur et volume au journal.
	 */
	@GameTest(maxTicks = 2400)
	public void largeBaseIsSentOncePerChunk(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ChunkPos home = ChunkPos.containing(helper.absolutePos(BlockPos.ZERO));
		ChunkPos first = new ChunkPos(home.x() + 200, home.z() + 80);
		List<ChunkPos> base = ChunkPos.rangeClosed(first, new ChunkPos(first.x() + 3, first.z() + 3)).toList();
		ChunkPos.rangeClosed(new ChunkPos(first.x() - 1, first.z() - 1), new ChunkPos(first.x() + 4, first.z() + 4))
			.forEach(chunk -> level.setChunkForced(chunk.x(), chunk.z(), true));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SPECTATOR, new BlockPos(0, 40, 0), "temoin_lumiere");
		int ground = level.getHeight(Heightmap.Types.WORLD_SURFACE, first.getBlockX(8), first.getBlockZ(8));
		List<BlockPos> cells = new ArrayList<>();
		for (ChunkPos chunk : base) {
			for (BlockPos pos : BlockPos.betweenClosed(chunk.getBlockAt(0, ground, 0), chunk.getBlockAt(15, ground + 7, 15))) {
				if ((pos.getX() + pos.getY() + pos.getZ() & 1) == 0) {
					cells.add(pos.immutable());
				}
			}
		}
		TestCleanups.always(helper, () -> {
			probe.remove(helper);
			swap(level, cells, Blocks.STONE.defaultBlockState());
			cells.forEach(cell -> level.setBlock(cell, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE));
			ChunkPos.rangeClosed(new ChunkPos(first.x() - 1, first.z() - 1), new ChunkPos(first.x() + 4, first.z() + 4))
				.forEach(chunk -> level.setChunkForced(chunk.x(), chunk.z(), false));
		});
		probe.player.snapTo(first.getBlockX(32), ground + 40.0, first.getBlockZ(32), 0.0F, 0.0F);
		level.getChunkSource().move(probe.player);
		cells.forEach(cell -> level.setBlock(cell, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE));
		ChunkMap chunks = level.getChunkSource().chunkMap;
		helper.onEachTick(() -> probe.player.connection.chunkSender.onChunkBatchReceivedByClient(64.0F));
		int[] quiet = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				boolean ready = !level.getChunkSource().getLightEngine().hasLightWork() && ChunkPos.rangeClosed(new ChunkPos(first.x() - 1, first.z() - 1),
					new ChunkPos(first.x() + 4, first.z() + 4)).allMatch(chunk -> chunks.isChunkTracked(probe.player, chunk.x(), chunk.z()));
				quiet[0] = ready ? quiet[0] + 1 : 0;
				helper.assertTrue(quiet[0] >= 20, "base pas encore reçue et éclairée");
				helper.assertValueEqual(level.getBrightness(LightLayer.SKY, cells.getFirst()), 0, "case d'un cube plein");
			})
			.thenExecute(() -> {
				// Le cube plein devient un bloc en relief sans que la lumière le sache : l'état d'un chunk d'avant, au chargement.
				swap(level, cells, ModBlocks.CONVEYOR_JUNCTION.defaultBlockState());
				probe.reset();
				long begin = System.nanoTime();
				int checked = 0;
				for (ChunkPos chunk : base) {
					checked += ReliefLight.refresh(level, level.getChunk(chunk.x(), chunk.z()));
				}
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ReliefLight] rafale de %d chunks : %d cases soumises en %.2f ms", base.size(), checked,
					(System.nanoTime() - begin) / 1.0e6));
				// Celles du pourtour : au cœur du damier, la lumière arrive de proche en proche.
				helper.assertTrue(checked >= 256 * base.size(), "cases soumises : " + checked);
				quiet[0] = 0;
			})
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				quiet[0] = level.getChunkSource().getLightEngine().hasLightWork() || level.getBrightness(LightLayer.SKY, cells.getFirst()) == 0 ? 0 : quiet[0] + 1;
				helper.assertTrue(quiet[0] >= 40, "lumière pas encore corrigée");
			})
			.thenExecute(() -> {
				Map<ChunkPos, Integer> sent = new LinkedHashMap<>();
				int sections = 0;
				List<ClientboundLightUpdatePacket> packets = probe.lightUpdates(chunk -> chunk.x() >= first.x() - 1 && chunk.x() <= first.x() + 4
					&& chunk.z() >= first.z() - 1 && chunk.z() <= first.z() + 4);
				for (ClientboundLightUpdatePacket packet : packets) {
					sent.merge(new ChunkPos(packet.getX(), packet.getZ()), 1, Integer::sum);
					sections += packet.getLightData().getSkyUpdates().size() + packet.getLightData().getBlockUpdates().size();
				}
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ReliefLight] rafale : %d paquets pour %d chunks, %d sections (%d Kio)", packets.size(),
					sent.size(), sections, sections * 2));
				helper.assertValueEqual(sent.size(), 36, "chunks envoyés");
				// Au bord de la vue du joueur, vanilla envoie aussi la lumière qui change.
				int inside = 0;
				for (Map.Entry<ChunkPos, Integer> chunk : sent.entrySet()) {
					if (ChunkPos.rangeClosed(chunk.getKey(), 1).allMatch(near -> chunks.isChunkTracked(probe.player, near.x(), near.z()))) {
						inside++;
						helper.assertValueEqual(chunk.getValue(), 1, "paquets du chunk " + chunk.getKey());
					}
				}
				helper.assertTrue(inside >= base.size(), "chunks hors du bord de la vue : " + inside);
				// Au plus trois sections par source, ici le sol et ce qui le touche, et non toute la hauteur du monde.
				helper.assertTrue(sections <= 6 * packets.size(), "sections envoyées : " + sections);
			})
			.thenSucceed();
	}

	/**
	 * Face commune fermée à la lumière : connecteur sous de la neige, jonctions sous une dalle, sous le dos d'une pente vanilla et sous
	 * celui d'une pente du mod, murées de pierre sur les autres côtés. Elles sont sombres et doivent le rester : rien n'est soumis, ni à la
	 * première lecture, ni à la deuxième. Une cinquième, sous une dalle haute (face commune ouverte), est bien corrigée.
	 */
	@GameTest(structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 200)
	public void closedFacesAreNotStale(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockState stairs = Blocks.STONE_STAIRS.defaultBlockState();
		List<BlockState> covers = List.of(Blocks.SNOW.defaultBlockState(), Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
			stairs, ModBlocks.LIGHT_ARMOR_SLOPE.defaultBlockState(), Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
		List<BlockPos> cells = new ArrayList<>();
		for (int i = 0; i < covers.size(); i++) {
			BlockPos cell = new BlockPos(1 + 3 * i, 1, 7);
			for (Direction direction : Direction.values()) {
				helper.setBlock(cell.relative(direction), direction == Direction.UP ? covers.get(i) : Blocks.STONE.defaultBlockState());
			}
			helper.setBlock(cell, Blocks.STONE);
			cells.add(helper.absolutePos(cell));
		}
		int[] quiet = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				quiet[0] = level.getChunkSource().getLightEngine().hasLightWork() ? 0 : quiet[0] + 1;
				helper.assertTrue(quiet[0] >= 10, "lumière en cours");
			})
			.thenExecute(() -> {
				for (int i = 0; i < cells.size(); i++) {
					BlockPos cell = cells.get(i);
					String name = level.getBlockState(cell.above()).toString();
					helper.assertTrue(level.getBlockState(cell.above()).is(covers.get(i).getBlock()), "couvert en place : " + name);
					helper.assertTrue(level.getBrightness(LightLayer.SKY, cell.above()) >= 2, "couvert éclairé : " + name);
					helper.assertValueEqual(level.getBrightness(LightLayer.SKY, cell), 0, "case sombre : " + name);
					BlockState state = (i == 0 ? ModBlocks.CONNECTOR : ModBlocks.CONVEYOR_JUNCTION).defaultBlockState();
					swap(level, List.of(cell), state);
					// Chunk détaché qui n'a que cette case : le compte n'est celui d'aucun autre test.
					LevelChunk alone = new LevelChunk(level, ChunkPos.containing(cell));
					for (BlockPos at : List.of(cell, cell.above())) {
						alone.getSection(alone.getSectionIndex(at.getY())).setBlockState(at.getX() & 15, at.getY() & 15, at.getZ() & 15, level.getBlockState(at), false);
					}
					int expected = i == covers.size() - 1 ? 1 : 0;
					helper.assertValueEqual(ReliefLight.refresh(level, alone), expected, "cases soumises sous " + name);
					helper.assertValueEqual(ReliefLight.refresh(level, alone), expected, "deuxième lecture sous " + name);
				}
				swap(level, cells, Blocks.STONE.defaultBlockState());
			})
			.thenSucceed();
	}

	/** Écrit {@code state} dans ces cases sans prévenir ni la lumière ni personne. */
	private static void swap(ServerLevel level, List<BlockPos> cells, BlockState state) {
		for (BlockPos cell : cells) {
			LevelChunk chunk = level.getChunk(cell.getX() >> 4, cell.getZ() >> 4);
			chunk.getSection(chunk.getSectionIndex(cell.getY())).setBlockState(cell.getX() & 15, cell.getY() & 15, cell.getZ() & 15, state, false);
		}
	}

	private static void fill(LevelChunkSection section, List<BlockState> states) {
		for (int i = 0; i < 4096; i++) {
			section.setBlockState(i & 15, i >> 8, i >> 4 & 15, states.get(i % states.size()), false);
		}
	}

	private static double median(ServerLevel level, LevelChunk chunk) {
		long[] nanos = new long[200];
		for (int warm = 0; warm < 20; warm++) {
			ReliefLight.refresh(level, chunk);
		}
		for (int i = 0; i < nanos.length; i++) {
			long begin = System.nanoTime();
			ReliefLight.refresh(level, chunk);
			nanos[i] = System.nanoTime() - begin;
		}
		Arrays.sort(nanos);
		return nanos[nanos.length / 2] / 1.0e3;
	}
}
