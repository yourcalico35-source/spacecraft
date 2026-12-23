package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Dépôt sans éviction des copies protégées (P9_DESIGN §9.9, {@link UploadedBlueprints} ouvert avec {@code evictOwnerLru = false},
 * {@link ProtectedBlueprints}) : refus {@code OWNER_FULL} au quota d'un créateur (copies ou octets) sans rien retirer, plafond du
 * monde, copie déjà présente, réouverture, {@code entries} et {@code remove}, et la fonction pure {@code prunable} (âge, épinglage,
 * date dans le futur).
 */
class ProtectedBlueprintsTest {
	private static final long DAY = 86_400_000L;
	private static ShipBlockStorage ship;

	@TempDir
	Path folder;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		ship = new ShipBlockStorage();
		ship.setBlockState(0, 64, 0, Blocks.IRON_BLOCK.defaultBlockState());
		ship.setBlockState(1, 64, 0, Blocks.GLASS.defaultBlockState());
	}

	private static UploadedBlueprints.Quota limits(int perCreator, long bytesPerCreator, int perWorld, long bytesPerWorld) {
		return new UploadedBlueprints.Quota(perCreator, bytesPerCreator, 1L << 20, perWorld, bytesPerWorld);
	}

	private static BlueprintData plan(String name) {
		BlueprintData source = BlueprintData.capture(UUID.randomUUID(), name, UUID.randomUUID(), "Testeur", 1234L, ship, state -> false);
		return source.withId(BlueprintIds.protectedId(source.id()));
	}

	private static UploadedBlueprints.StoreResult store(UploadedBlueprints repository, UUID owner, BlueprintData data) throws IOException {
		return repository.store(owner, data, BlueprintFiles.encodeTransfer(data));
	}

	private static UploadedBlueprints.StoreResult.Stored stored(UploadedBlueprints.StoreResult result) {
		return assertInstanceOf(UploadedBlueprints.StoreResult.Stored.class, result);
	}

	private static UploadedBlueprints.Entry entry(UUID id, long lastUsed) {
		return new UploadedBlueprints.Entry(id, UUID.randomUUID(), 100L, lastUsed, "Plan");
	}

	@Test
	void creatorQuotaRefusesWithoutRemovingAnything() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(2, 8L << 20, 1024, 256L << 20), false);
		assertFalse(repository.evictsOwnerLru());
		UUID creator = UUID.randomUUID();
		BlueprintData first = plan("A");
		BlueprintData second = plan("B");
		stored(store(repository, creator, first));
		stored(store(repository, creator, second));
		assertEquals(new UploadedBlueprints.StoreResult.Refused(UploadedBlueprints.Refusal.OWNER_FULL), store(repository, creator, plan("C")));
		assertTrue(repository.contains(first.id()) && repository.contains(second.id()), "aucune copie retirée");
		assertTrue(Files.isRegularFile(folder.resolve(creator.toString()).resolve(first.id() + ".nbt")));
		try (var files = Files.list(folder.resolve(creator.toString()))) {
			assertEquals(2, files.count(), "aucun fichier en plus, aucun temporaire");
		}
		// La même copie, déjà présente, passe toujours (dernier usage seul) ; un autre créateur n'est pas concerné.
		assertTrue(stored(store(repository, creator, first)).existed());
		stored(store(repository, UUID.randomUUID(), plan("D")));
	}

	@Test
	void creatorByteQuotaRefusesToo() throws IOException {
		BlueprintData first = plan("A");
		long size = BlueprintFiles.encodeTransfer(first).length;
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(64, size + size / 2, 1024, 256L << 20), false);
		UUID creator = UUID.randomUUID();
		stored(store(repository, creator, first));
		assertEquals(new UploadedBlueprints.StoreResult.Refused(UploadedBlueprints.Refusal.OWNER_FULL), store(repository, creator, plan("B")));
		assertEquals(1, repository.size());
	}

	@Test
	void worldCapRefusesWithoutRemovingAnything() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(64, 8L << 20, 2, 256L << 20), false);
		stored(store(repository, UUID.randomUUID(), plan("A")));
		stored(store(repository, UUID.randomUUID(), plan("B")));
		assertEquals(new UploadedBlueprints.StoreResult.Refused(UploadedBlueprints.Refusal.WORLD_FULL),
			store(repository, UUID.randomUUID(), plan("C")));
		assertEquals(2, repository.size());
	}

	@Test
	void uploadsStillEvictAndNeverAnswerOwnerFull() throws IOException {
		UploadedBlueprints uploads = UploadedBlueprints.open(folder, () -> limits(1, 8L << 20, 1024, 256L << 20));
		assertTrue(uploads.evictsOwnerLru());
		UUID owner = UUID.randomUUID();
		stored(store(uploads, owner, plan("A")));
		assertEquals(List.of("A"), stored(store(uploads, owner, plan("B"))).purged());
	}

	@Test
	void reopeningKeepsTheIndexAndRemoveDeletesFiles() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(64, 8L << 20, 1024, 256L << 20), false);
		UUID creator = UUID.randomUUID();
		BlueprintData first = plan("Premier");
		BlueprintData second = plan("Second");
		stored(store(repository, creator, first));
		stored(store(repository, creator, second));
		repository.touch(first.id());
		repository.saveUses();
		UploadedBlueprints reopened = UploadedBlueprints.open(folder, () -> limits(64, 8L << 20, 1024, 256L << 20), false);
		assertEquals(2, reopened.size());
		assertEquals(repository.totalBytes(), reopened.totalBytes());
		assertEquals(List.of(second.id(), first.id()), reopened.entries().stream().map(UploadedBlueprints.Entry::id).toList(),
			"entries : du moins au plus récemment utilisé, ordre relu après réouverture");
		assertEquals("Premier", reopened.load(first.id()).orElseThrow().name());

		assertFalse(reopened.remove(UUID.randomUUID()), "copie inconnue");
		assertTrue(reopened.remove(second.id()));
		assertFalse(reopened.contains(second.id()));
		assertFalse(Files.exists(folder.resolve(creator.toString()).resolve(second.id() + ".nbt")));
		assertTrue(Files.isDirectory(folder.resolve(creator.toString())), "dossier gardé tant qu'il reste une copie");
		assertTrue(reopened.remove(first.id()));
		assertFalse(Files.exists(folder.resolve(creator.toString())), "dossier vide supprimé");
		assertEquals(0, reopened.size());
		assertEquals(0, reopened.totalBytes());
	}

	@Test
	void prunableKeepsRecentPinnedAndFutureCopies() {
		long now = 1_000L * DAY;
		UploadedBlueprints.Entry old = entry(UUID.randomUUID(), now - 40 * DAY);
		UploadedBlueprints.Entry older = entry(UUID.randomUUID(), now - 90 * DAY);
		UploadedBlueprints.Entry recent = entry(UUID.randomUUID(), now - 10 * DAY);
		UploadedBlueprints.Entry exactly = entry(UUID.randomUUID(), now - 30 * DAY);
		UploadedBlueprints.Entry pinned = entry(UUID.randomUUID(), now - 400 * DAY);
		UploadedBlueprints.Entry future = entry(UUID.randomUUID(), now + 400 * DAY);
		List<UploadedBlueprints.Entry> all = List.of(old, recent, pinned, exactly, future, older);
		assertEquals(List.of(older, old), ProtectedBlueprints.prunable(all, Set.of(pinned.id()), now, 30),
			"plus ancienne d'abord ; ni récente, ni épinglée, ni à la limite exacte, ni datée du futur");
		assertEquals(List.of(pinned, older, old, exactly, recent), ProtectedBlueprints.prunable(all, Set.of(), now, 0),
			"délai nul : tout ce qui est passé, jamais le futur");
		assertEquals(List.of(), ProtectedBlueprints.prunable(List.of(), Set.of(), now, 30));
		assertThrows(IllegalArgumentException.class, () -> ProtectedBlueprints.prunable(all, Set.of(), now, -1));
	}
}
