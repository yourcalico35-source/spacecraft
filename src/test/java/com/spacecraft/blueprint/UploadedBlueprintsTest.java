package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Dépôt des plans reçus ({@link UploadedBlueprints}, bibliothèque côté client, 2026-12-05) : rangement, même plan renvoyé, retrait
 * du moins récemment utilisé au quota du joueur (plans et octets), plafond du monde sans retrait, ordre des usages tenu en mémoire
 * puis relu après sauvegarde et réouverture, noms lus à l'ouverture, fichier supprimé ou modifié à la main (renvoi sans lecture
 * entre-temps, fichier illisible ou porteur d'un autre plan supprimé), cache, retrait des plans d'un joueur et relecture de
 * l'index, temporaires et noms étrangers à l'ouverture, plafond d'octets d'un plan.
 */
class UploadedBlueprintsTest {
	/** Petit vaisseau, créé après l'amorçage du jeu. */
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

	private static UploadedBlueprints.Quota limits(int perPlayer, long bytesPerPlayer, int perWorld, long bytesPerWorld) {
		return new UploadedBlueprints.Quota(perPlayer, bytesPerPlayer, 1L << 20, perWorld, bytesPerWorld);
	}

	private static BlueprintData plan(String name) {
		return BlueprintData.capture(UUID.randomUUID(), name, UUID.randomUUID(), "Testeur", 1234L, ship, state -> false);
	}

	private static UploadedBlueprints.StoreResult store(UploadedBlueprints repository, UUID owner, BlueprintData data) throws IOException {
		return repository.store(owner, data, BlueprintFiles.encodeTransfer(data));
	}

	private static UploadedBlueprints.StoreResult.Stored stored(UploadedBlueprints.StoreResult result) {
		return assertInstanceOf(UploadedBlueprints.StoreResult.Stored.class, result);
	}

	@Test
	void storesLoadsAndTouchesTheSamePlanOnce() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder.resolve("depot"), () -> limits(16, 8L << 20, 1024, 256L << 20));
		assertFalse(Files.exists(folder.resolve("depot")), "rien n'est créé avant un envoi");
		assertEquals(0, repository.size());
		UUID owner = UUID.randomUUID();
		BlueprintData data = plan("Croiseur");
		UploadedBlueprints.StoreResult.Stored first = stored(store(repository, owner, data));
		assertFalse(first.existed());
		Path file = folder.resolve("depot").resolve(owner.toString()).resolve(data.id() + ".nbt");
		assertTrue(Files.isRegularFile(file), "fichier <uuid>/<id>.nbt");
		UploadedBlueprints.StoreResult.Stored again = stored(store(repository, owner, data));
		assertTrue(again.existed(), "même plan : seul le dernier usage change");
		assertTrue(again.entry().lastUsed() > first.entry().lastUsed(), "horloge strictement croissante");
		assertEquals(1, repository.size());
		try (var files = Files.list(file.getParent())) {
			assertEquals(1, files.count(), "aucun temporaire laissé");
		}
		BlueprintData loaded = repository.load(data.id()).orElseThrow();
		assertEquals(data.id(), loaded.id());
		assertEquals(2, loaded.blockCount());
	}

	@Test
	void playerQuotaRemovesTheLeastRecentlyUsedAndNamesIt() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(3, 8L << 20, 1024, 256L << 20));
		UUID owner = UUID.randomUUID();
		UUID other = UUID.randomUUID();
		List<BlueprintData> plans = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			plans.add(plan("Plan " + i));
			stored(store(repository, owner, plans.get(i)));
		}
		BlueprintData foreign = plan("Autre");
		stored(store(repository, other, foreign));
		// Le premier vient de servir : le moins récemment utilisé devient « Plan 1 ».
		repository.touch(plans.get(0).id());
		UploadedBlueprints.StoreResult.Stored fourth = stored(store(repository, owner, plan("Plan 3")));
		assertEquals(List.of("Plan 1"), fourth.purged(), "le joueur apprend quel plan est retiré");
		assertFalse(repository.contains(plans.get(1).id()));
		assertFalse(Files.exists(folder.resolve(owner.toString()).resolve(plans.get(1).id() + ".nbt")), "fichier retiré");
		assertTrue(repository.contains(plans.get(0).id()));
		assertTrue(repository.contains(foreign.id()), "jamais les plans d'un autre joueur");
		assertEquals(3, repository.entriesOf(owner).size());
	}

	@Test
	void byteQuotaAndPlanSizeAreBounded() throws IOException {
		BlueprintData data = plan("Gros");
		BlueprintData two = plan("Deux");
		BlueprintData three = plan("Trois");
		long size = BlueprintFiles.encodeTransfer(data).length;
		// Trois plans de tailles voisines : deux tiennent dans le quota d'octets, pas trois.
		long largest = Math.max(size, Math.max(BlueprintFiles.encodeTransfer(two).length, BlueprintFiles.encodeTransfer(three).length));
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(16, 2 * largest, 1024, 256L << 20));
		UUID owner = UUID.randomUUID();
		stored(store(repository, owner, data));
		assertEquals(List.of(), stored(store(repository, owner, two)).purged());
		UploadedBlueprints.StoreResult.Stored third = stored(store(repository, owner, three));
		assertEquals(List.of("Gros"), third.purged(), "quota d'octets : le plus ancien part");
		UploadedBlueprints tiny = UploadedBlueprints.open(folder.resolve("petit"), () -> new UploadedBlueprints.Quota(16, 8L << 20, size - 1, 1024,
			256L << 20));
		UploadedBlueprints.StoreResult refused = store(tiny, owner, data);
		assertEquals(new UploadedBlueprints.StoreResult.Refused(UploadedBlueprints.Refusal.TOO_BIG), refused);
	}

	@Test
	void worldCapRefusesWithoutRemovingAnything() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(2, 8L << 20, 3, 256L << 20));
		UUID first = UUID.randomUUID();
		UUID second = UUID.randomUUID();
		stored(store(repository, first, plan("A")));
		stored(store(repository, first, plan("B")));
		stored(store(repository, second, plan("C")));
		UploadedBlueprints.StoreResult refused = store(repository, second, plan("D"));
		assertEquals(new UploadedBlueprints.StoreResult.Refused(UploadedBlueprints.Refusal.WORLD_FULL), refused);
		assertEquals(3, repository.size(), "rien retiré à personne");
		// Au quota du joueur, son propre retrait libère la place : accepté.
		UploadedBlueprints.StoreResult.Stored replaced = stored(store(repository, first, plan("E")));
		assertEquals(List.of("A"), replaced.purged());
		assertEquals(3, repository.size());
	}

	@Test
	void reopenedRepositoryKeepsEntriesAndUsageOrder() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(2, 8L << 20, 1024, 256L << 20));
		UUID owner = UUID.randomUUID();
		BlueprintData older = plan("Ancien");
		BlueprintData newer = plan("Récent");
		stored(store(repository, owner, older));
		stored(store(repository, owner, newer));
		Path olderFile = folder.resolve(owner.toString()).resolve(older.id() + ".nbt");
		FileTime written = Files.getLastModifiedTime(olderFile);
		repository.touch(older.id());
		assertEquals(written, Files.getLastModifiedTime(olderFile), "dernier usage tenu en mémoire, fichier pas touché");
		repository.saveUses();
		assertTrue(Files.getLastModifiedTime(olderFile).compareTo(written) > 0, "date recopiée à la sauvegarde");
		long bytes = repository.totalBytes();

		Files.writeString(folder.resolve(owner.toString()).resolve("~orphelin.nbt.tmp"), "x");
		Files.writeString(folder.resolve(owner.toString()).resolve(UUID.randomUUID().toString().toUpperCase(Locale.ROOT) + ".nbt"), "x");
		Files.createDirectories(folder.resolve("pas-un-uuid"));
		Files.writeString(folder.resolve("pas-un-uuid").resolve(UUID.randomUUID() + ".nbt"), "x");

		UploadedBlueprints reopened = UploadedBlueprints.open(folder, () -> limits(2, 8L << 20, 1024, 256L << 20));
		assertEquals(2, reopened.size(), "noms non canoniques et dossiers étrangers ignorés");
		assertEquals(bytes, reopened.totalBytes());
		assertFalse(Files.exists(folder.resolve(owner.toString()).resolve("~orphelin.nbt.tmp")), "temporaire supprimé à l'ouverture");
		assertEquals("Récent", reopened.entry(newer.id()).orElseThrow().name(), "nom lu à l'ouverture, sans décoder le plan");
		UploadedBlueprints.StoreResult.Stored third = stored(store(reopened, owner, plan("Nouveau")));
		assertEquals(List.of("Récent"), third.purged(), "ordre des usages relu dans les dates des fichiers, nom connu de l'index");
		assertTrue(reopened.load(older.id()).isPresent());
	}

	@Test
	void namesAreReadWithoutDecodingTheBlocks() throws IOException {
		BlueprintData data = plan("Nommé");
		Path file = folder.resolve("plan.nbt");
		Files.write(file, BlueprintFiles.encodeTransfer(data));
		assertEquals("Nommé", UploadedBlueprints.readName(file));
		Files.writeString(file, "pas un NBT");
		assertEquals(null, UploadedBlueprints.readName(file), "fichier illisible : pas de nom");
	}

	@Test
	void fileDeletedByHandIsForgotten() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1024, 256L << 20));
		UUID owner = UUID.randomUUID();
		BlueprintData data = plan("Effacé");
		stored(store(repository, owner, data));
		BlueprintData first = repository.load(data.id()).orElseThrow();
		Files.delete(folder.resolve(owner.toString()).resolve(data.id() + ".nbt"));
		assertTrue(repository.load(data.id()).orElseThrow() == first, "servi par le cache, sans relire le fichier");
		repository.clearCache();
		assertTrue(repository.load(data.id()).isEmpty());
		assertFalse(repository.contains(data.id()), "sorti de l'index");
		assertEquals(0, repository.totalBytes());
		UploadedBlueprints.StoreResult.Stored again = stored(store(repository, owner, data));
		assertFalse(again.existed(), "renvoyé, il est réécrit");
		assertTrue(repository.load(data.id()).isPresent());
	}

	/** Revue S4 : fichier supprimé ou modifié à la main, puis le même plan renvoyé sans aucun chargement entre-temps : réécrit. */
	@Test
	void resentAfterManualDeleteIsRewritten() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1024, 256L << 20));
		UUID owner = UUID.randomUUID();
		BlueprintData data = plan("Renvoyé");
		long size = BlueprintFiles.encodeTransfer(data).length;
		stored(store(repository, owner, data));
		Path file = folder.resolve(owner.toString()).resolve(data.id() + ".nbt");
		Files.delete(file);
		UploadedBlueprints.StoreResult.Stored again = stored(store(repository, owner, data));
		assertFalse(again.existed(), "fichier disparu : réécrit, pas seulement marqué utilisé");
		assertEquals(size, Files.size(file));
		assertEquals(1, repository.size());
		assertEquals(size, repository.totalBytes(), "octets comptés une seule fois");

		Files.writeString(file, "modifié à la main");
		UploadedBlueprints.StoreResult.Stored third = stored(store(repository, owner, data));
		assertFalse(third.existed(), "fichier de la mauvaise taille : réécrit");
		assertEquals(size, Files.size(file));
		assertTrue(repository.load(data.id()).isPresent());
		assertEquals(size, repository.totalBytes());
	}

	/** Revue S4 : fichier illisible ou porteur d'un autre plan : oublié et supprimé au chargement. */
	@Test
	void corruptOrForeignFileIsDeletedOnLoad() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1024, 256L << 20));
		UUID owner = UUID.randomUUID();
		BlueprintData corrupt = plan("Abîmé");
		BlueprintData swapped = plan("Échangé");
		BlueprintData other = plan("Autre");
		for (BlueprintData data : List.of(corrupt, swapped, other)) {
			stored(store(repository, owner, data));
		}
		Path directory = folder.resolve(owner.toString());
		Path corruptFile = directory.resolve(corrupt.id() + ".nbt");
		Files.write(corruptFile, new byte[(int) Files.size(corruptFile)]);
		Path swappedFile = directory.resolve(swapped.id() + ".nbt");
		Files.copy(directory.resolve(other.id() + ".nbt"), swappedFile, StandardCopyOption.REPLACE_EXISTING);
		assertTrue(repository.load(corrupt.id()).isEmpty());
		assertFalse(repository.contains(corrupt.id()));
		assertFalse(Files.exists(corruptFile), "fichier illisible supprimé");
		assertTrue(repository.load(swapped.id()).isEmpty());
		assertFalse(repository.contains(swapped.id()));
		assertFalse(Files.exists(swappedFile), "fichier porteur d'un autre plan supprimé");
		assertTrue(repository.load(other.id()).isPresent(), "l'autre plan reste");
		assertEquals(Files.size(directory.resolve(other.id() + ".nbt")), repository.totalBytes());
	}

	/**
	 * Revue critique de l'HDV (S4) : sans éviction (dépôt des copies protégées), un fichier illisible ou porteur d'un autre plan est
	 * oublié mais mis de côté, jamais supprimé ; la réouverture ignore les fichiers mis de côté.
	 */
	@Test
	void withoutEvictionDamagedFilesAreSetAside() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1024, 256L << 20), false);
		UUID owner = UUID.randomUUID();
		BlueprintData corrupt = plan("Abîmé");
		BlueprintData swapped = plan("Échangé");
		BlueprintData other = plan("Autre");
		for (BlueprintData data : List.of(corrupt, swapped, other)) {
			stored(store(repository, owner, data));
		}
		Path directory = folder.resolve(owner.toString());
		Path corruptFile = directory.resolve(corrupt.id() + ".nbt");
		Files.write(corruptFile, new byte[(int) Files.size(corruptFile)]);
		Path swappedFile = directory.resolve(swapped.id() + ".nbt");
		Files.copy(directory.resolve(other.id() + ".nbt"), swappedFile, StandardCopyOption.REPLACE_EXISTING);
		assertTrue(repository.load(corrupt.id()).isEmpty());
		assertFalse(repository.contains(corrupt.id()));
		assertTrue(repository.load(swapped.id()).isEmpty());
		assertFalse(repository.contains(swapped.id()));
		assertFalse(Files.exists(corruptFile) || Files.exists(swappedFile), "fichiers retirés de l'index et du nom du plan");
		List<String> aside;
		try (var files = Files.list(directory)) {
			aside = files.map(file -> file.getFileName().toString()).filter(name -> name.contains(UploadedBlueprints.REJECTED)).toList();
		}
		assertEquals(2, aside.size(), "deux fichiers mis de côté : " + aside);
		assertTrue(aside.stream().anyMatch(name -> name.startsWith(corrupt.id() + ".nbt" + UploadedBlueprints.REJECTED)), "illisible : " + aside);
		assertTrue(aside.stream().anyMatch(name -> name.startsWith(swapped.id() + ".nbt" + UploadedBlueprints.REJECTED)), "échangé : " + aside);
		UploadedBlueprints reopened = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1024, 256L << 20), false);
		assertEquals(1, reopened.size(), "fichiers mis de côté ignorés à la réouverture");
		assertTrue(reopened.load(other.id()).isPresent(), "l'autre plan reste");
	}

	/**
	 * Contre-revue I1 : un fichier qui ne peut pas être lu pour l'instant (verrouillé par un autre programme, comme un antivirus
	 * sous Windows) est une erreur d'entrée-sortie, pas un fichier abîmé : il n'est ni oublié ni supprimé, et se relit une fois le
	 * verrou levé ; un renvoi du même plan pendant le verrou ne le supprime pas non plus. Les verrous ne bloquent la lecture que
	 * sous Windows (ailleurs, ils sont seulement consultatifs) : le classement {@code IO} n'y est vérifié que là.
	 */
	@Test
	void lockedFileIsKept() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1024, 256L << 20));
		UUID owner = UUID.randomUUID();
		BlueprintData data = plan("Verrouillé");
		stored(store(repository, owner, data));
		Path file = folder.resolve(owner.toString()).resolve(data.id() + ".nbt");
		UploadedBlueprints reopened = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1024, 256L << 20));
		boolean windows = System.getProperty("os.name", "").startsWith("Windows");
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE); FileLock lock = channel.lock()) {
			if (windows) {
				BlueprintFiles.PlanFileException error = assertThrows(BlueprintFiles.PlanFileException.class, () -> BlueprintFiles.read(file));
				assertEquals(BlueprintFiles.Problem.IO, error.problem(), "fichier verrouillé : erreur d'entrée-sortie, pas fichier abîmé");
				assertTrue(reopened.load(data.id()).isEmpty(), "illisible pour l'instant");
			} else {
				reopened.load(data.id());
			}
			assertTrue(Files.exists(file), "jamais supprimé sur une erreur d'entrée-sortie");
			assertTrue(reopened.contains(data.id()), "toujours au dépôt");
			stored(store(reopened, owner, data));
			assertTrue(Files.exists(file), "renvoi pendant le verrou : fichier gardé");
		}
		assertEquals(data.id(), reopened.load(data.id()).orElseThrow().id(), "relu une fois le verrou levé");
	}

	/** Revue S3 : retrait de tous les plans d'un joueur, relevé par joueur, relecture de l'index qui oublie les fichiers effacés. */
	@Test
	void purgeOwnersAndRescan() throws IOException {
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1024, 256L << 20));
		UUID first = UUID.randomUUID();
		UUID second = UUID.randomUUID();
		stored(store(repository, first, plan("A")));
		stored(store(repository, first, plan("B")));
		BlueprintData kept = plan("C");
		BlueprintData erased = plan("D");
		stored(store(repository, second, kept));
		stored(store(repository, second, erased));
		assertEquals(2L, repository.owners().get(first)[0]);
		assertEquals(2, repository.purge(first));
		assertFalse(Files.exists(folder.resolve(first.toString())), "dossier du joueur supprimé");
		assertFalse(repository.owners().containsKey(first));
		assertEquals(0, repository.purge(first), "plus rien à retirer");

		Files.delete(folder.resolve(second.toString()).resolve(erased.id() + ".nbt"));
		assertEquals(2, repository.size(), "fichier effacé à la main : encore indexé");
		assertEquals(1, repository.rescan());
		assertTrue(repository.contains(kept.id()));
		assertFalse(repository.contains(erased.id()), "oublié à la relecture");
		assertEquals(Files.size(folder.resolve(second.toString()).resolve(kept.id() + ".nbt")), repository.totalBytes());
		assertEquals("C", repository.entry(kept.id()).orElseThrow().name());
	}
}
