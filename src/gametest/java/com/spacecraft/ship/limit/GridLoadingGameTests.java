package com.spacecraft.ship.limit;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Lecture des chunks d'une grille déchargée ({@link GridLoading}) : seul un chunk lisible, mais jamais fini de générer, borne une base ;
 * un chunk absent du disque ou abîmé ne prouve rien, la grille est alors introuvable.
 */
public class GridLoadingGameTests {
	private static final int SECTOR = 4096;
	/** En-tête d'un chunk dans son secteur : longueur (4 octets) et compression (1). */
	private static final int HEADER = 5;

	/** Quatre chunks jamais chargés, loin dans le Nether : pas fini de générer, absent, contenu abîmé, en-tête abîmé. */
	@GameTest(environment = "spacecraft-test:ship_limits", maxTicks = 400)
	public void unreadableChunksAreNeverTakenForEmpty(GameTestHelper helper) {
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		ChunkMap storage = nether.getChunkSource().chunkMap;
		ChunkPos unfinished = new ChunkPos(-1905, 1745);
		ChunkPos never = new ChunkPos(-1906, 1745);
		ChunkPos contents = new ChunkPos(-1907, 1745);
		ChunkPos header = new ChunkPos(-1908, 1745);
		List<ChunkPos> written = List.of(unfinished, contents, header);
		for (ChunkPos chunk : written) {
			CompoundTag tag = new CompoundTag();
			tag.putString("Status", chunk == unfinished ? "minecraft:noise" : "minecraft:full");
			tag.putString("spacecraft_test", "remplissage ".repeat(20));
			storage.write(chunk, tag).join();
		}
		storage.synchronize(true).join();
		Path region = DimensionType.getStorageFolder(Level.NETHER, nether.getServer().getWorldPath(LevelResource.ROOT)).resolve("region")
			.resolve("r." + contents.getRegionX() + "." + contents.getRegionZ() + ".mca");
		damage(helper, region, contents, HEADER, new byte[] {1, 2, 3, 4, 5, 6, 7, 8});
		damage(helper, region, header, 0, new byte[] {0, 0, 0, 0});

		List<GridLoading> loadings = List.of(unfinished, never, contents, header).stream().map(chunk -> new GridLoading(nether.getServer())).toList();
		helper.startSequence()
			.thenWaitUntil(() -> {
				boolean ended = true;
				for (int i = 0; i < loadings.size(); i++) {
					GridLoading loading = loadings.get(i);
					if (!loading.unreadable() && loading.absent().isEmpty()) {
						loading.want(Set.of(place(List.of(unfinished, never, contents, header).get(i))));
						ended = false;
					}
				}
				if (!ended) {
					LockSupport.parkNanos(2_000_000L);
				}
				helper.assertTrue(ended, "chunks lus");
			})
			.thenExecute(() -> {
				loadings.forEach(GridLoading::release);
				for (ChunkPos chunk : written) {
					storage.write(chunk, (CompoundTag) null).join();
				}
				helper.assertTrue(loadings.getFirst().absent().equals(Set.of(place(unfinished))) && !loadings.getFirst().unreadable(),
					"pas fini de générer : la base n'y continue pas");
				List<String> names = List.of("jamais écrit", "contenu abîmé", "en-tête abîmé");
				for (int i = 0; i < names.size(); i++) {
					GridLoading loading = loadings.get(i + 1);
					helper.assertTrue(loading.unreadable() && loading.absent().isEmpty(), names.get(i) + " : introuvable, jamais tenu pour vide");
				}
				for (ChunkPos chunk : List.of(unfinished, never, contents, header)) {
					helper.assertTrue(nether.getChunkSource().getChunkForLighting(chunk.x(), chunk.z()) == null, "aucun chunk chargé ni généré");
				}
			})
			.thenSucceed();
	}

	private static DeletionGroup.Place place(ChunkPos chunk) {
		return new DeletionGroup.Place(Level.NETHER, chunk.pack());
	}

	/** Écrit {@code bytes} dans le fichier de région, {@code offset} octets après le début du chunk. */
	private static void damage(GameTestHelper helper, Path region, ChunkPos chunk, int offset, byte[] bytes) {
		try (FileChannel file = FileChannel.open(region, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			ByteBuffer entry = ByteBuffer.allocate(4);
			file.read(entry, 4L * (chunk.getRegionLocalX() + 32L * chunk.getRegionLocalZ()));
			int sector = entry.flip().getInt() >> 8;
			helper.assertTrue(sector > 0, "chunk écrit dans " + region);
			file.write(ByteBuffer.wrap(bytes), (long) sector * SECTOR + offset);
		} catch (IOException e) {
			throw helper.assertionException("fichier de région : " + e);
		}
	}
}
