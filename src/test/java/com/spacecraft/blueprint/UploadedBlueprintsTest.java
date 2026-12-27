package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import java.io.ByteArrayOutputStream;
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
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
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
 * l'index, temporaires et noms étrangers à l'ouverture, plafond d'octets d'un plan. Audit de sécurité de la 0.3.0 : au plafond du
 * monde, place des plans inutilisés depuis longtemps, dates de fichiers fausses, avertissement espacé ; plans enregistrés avec un nom
 * brut gardés tels quels.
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
		assertEquals(List.of(), replaced.idle());
		assertEquals(3, repository.size());
	}

	// --- Plafond du monde : plans qui ne servent plus (audit de sécurité de la 0.3.0) ---------------------------------------

	/** 1er janvier 2026, heure de départ des dépôts à horloge réglable. */
	private static final long START = 1_767_225_600_000L;
	private static final long DAY = 86_400_000L;

	private Path fileOf(UUID owner, BlueprintData data) {
		return folder.resolve(owner.toString()).resolve(data.id() + ".nbt");
	}

	/**
	 * Plafond du monde atteint : le plan le moins récemment utilisé part s'il n'a pas servi depuis {@code uploadIdleDays} jours, pas un
	 * jour avant, et lui seul ; un plan chargé entre-temps reste, à qui qu'il soit ; l'envoyeur n'apprend pas le nom du plan d'autrui.
	 */
	@Test
	void worldCapGivesThePlaceOfUnusedPlans() throws IOException {
		long[] now = {START};
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 3, 256L << 20), true, () -> now[0]);
		UUID gone = UUID.randomUUID();
		UUID other = UUID.randomUUID();
		UUID sender = UUID.randomUUID();
		BlueprintData oldest = plan("Oublié");
		BlueprintData used = plan("Utile");
		BlueprintData recent = plan("Récent");
		stored(store(repository, gone, oldest));
		stored(store(repository, gone, used));
		now[0] = START + 30 * DAY;
		stored(store(repository, other, recent));

		now[0] = START + BlueprintSettings.uploadIdleDays * DAY - 1;
		BlueprintData late = plan("Nouveau");
		assertEquals(new UploadedBlueprints.StoreResult.Refused(UploadedBlueprints.Refusal.WORLD_FULL), store(repository, sender, late),
			"une milliseconde avant le délai : refus");
		assertEquals(3, repository.size(), "rien retiré");
		assertTrue(repository.load(used.id()).isPresent(), "chargé dans un projecteur : il sert encore, son auteur est parti");

		now[0] = START + BlueprintSettings.uploadIdleDays * DAY;
		UploadedBlueprints.StoreResult.Stored accepted = stored(store(repository, sender, late));
		assertEquals(List.of(), accepted.purged(), "le nom du plan d'un autre n'est pas annoncé");
		assertEquals(List.of(), accepted.idle(), "ni comme plan inutilisé");
		assertFalse(repository.contains(oldest.id()), "le plan oublié laisse sa place");
		assertFalse(Files.exists(fileOf(gone, oldest)), "son fichier aussi");
		assertTrue(repository.contains(used.id()) && repository.contains(recent.id()) && repository.contains(late.id()));
		assertEquals(3, repository.size());
		assertEquals(repository.entries().stream().mapToLong(UploadedBlueprints.Entry::size).sum(), repository.totalBytes(), "octets tenus à jour");

		// « Utile » a servi il y a un jour, « Récent » il y a trente : plus rien à retirer.
		assertEquals(new UploadedBlueprints.StoreResult.Refused(UploadedBlueprints.Refusal.WORLD_FULL), store(repository, sender, plan("Encore")));
		assertEquals(3, repository.size());
		// Le plus ancien usage d'abord : « Récent », jamais rechargé, part avant « Utile ».
		now[0] = START + 95 * DAY;
		stored(store(repository, sender, plan("Encore")));
		assertFalse(repository.contains(recent.id()));
		assertTrue(repository.contains(used.id()), "moins récemment utilisé d'abord");
	}

	/** Plafond d'octets : autant de plans qu'il en faut, ou aucun si les plans inutilisés ne suffisent pas ; les siens sont annoncés. */
	@Test
	void unusedPlansGoOnlyIfTheyMakeEnoughRoom() throws IOException {
		long[] now = {START};
		BlueprintData first = plan("Premier");
		BlueprintData second = plan("Deuxième");
		BlueprintData third = plan("Troisième");
		ShipBlockStorage wide = new ShipBlockStorage();
		for (int x = 0; x < 40; x++) {
			for (int z = 0; z < 40; z++) {
				if ((x * 31 + z * 17) % 3 != 0) {
					wide.setBlockState(x, 64, z, (x * z) % 5 == 0 ? Blocks.GLASS.defaultBlockState() : Blocks.IRON_BLOCK.defaultBlockState());
				}
			}
		}
		BlueprintData big = BlueprintData.capture(UUID.randomUUID(), "Gros", UUID.randomUUID(), "Testeur", 1234L, wide, state -> false);
		long[] sizes = {BlueprintFiles.encodeTransfer(first).length, BlueprintFiles.encodeTransfer(second).length,
			BlueprintFiles.encodeTransfer(third).length, BlueprintFiles.encodeTransfer(big).length};
		assertTrue(sizes[3] > sizes[0] + 1, "le gros plan ne tient pas à la place d'un petit : " + sizes[3] + " contre " + sizes[0]);
		// Assez pour le gros plan et le troisième, sans un octet de plus.
		long cap = Math.max(sizes[0] + sizes[1] + sizes[2], sizes[3] + sizes[2]);
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1024, cap), true, () -> now[0]);
		UUID owner = UUID.randomUUID();
		stored(store(repository, owner, first));
		now[0] += 20 * DAY;
		stored(store(repository, owner, second));
		stored(store(repository, UUID.randomUUID(), third));

		now[0] = START + 61 * DAY;
		assertEquals(new UploadedBlueprints.StoreResult.Refused(UploadedBlueprints.Refusal.WORLD_FULL), store(repository, owner, big));
		assertEquals(3, repository.size(), "un seul plan inutilisé ne suffit pas : il reste");
		assertTrue(Files.exists(fileOf(owner, first)));

		now[0] = START + 81 * DAY;
		repository.touch(third.id());
		UploadedBlueprints.StoreResult.Stored accepted = stored(store(repository, owner, big));
		assertEquals(List.of("Premier", "Deuxième"), accepted.idle(), "ses propres plans retirés sont annoncés, avec leur raison");
		assertEquals(List.of(), accepted.purged(), "pas au nom du quota du joueur, loin d'être atteint");
		assertTrue(repository.contains(third.id()) && repository.contains(big.id()));
		assertTrue(repository.totalBytes() <= cap);
	}

	/** Le dépôt des copies protégées (sans éviction) ne retire jamais rien, même au plafond du monde et des années après. */
	@Test
	void withoutEvictionNothingLeavesAtTheWorldCap() throws IOException {
		long[] now = {START};
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1, 256L << 20), false, () -> now[0]);
		BlueprintData kept = plan("Vendu");
		stored(store(repository, UUID.randomUUID(), kept));
		now[0] += 2000 * DAY;
		assertEquals(new UploadedBlueprints.StoreResult.Refused(UploadedBlueprints.Refusal.WORLD_FULL), store(repository, UUID.randomUUID(), plan("Autre")));
		assertTrue(repository.contains(kept.id()));
		assertEquals(0, repository.fullWarnings(), "ce dépôt a son propre avertissement");
	}

	/**
	 * Dates de fichiers qui ne disent rien de l'usage (archive restaurée sans dates, horloge du serveur un temps déréglée) : ces plans
	 * passent pour servis à l'ouverture, et l'horloge des usages n'est pas entraînée dans le futur, sinon plus aucun plan ne vieillirait.
	 */
	@Test
	void impossibleFileDatesAreNotUses() throws IOException {
		long[] now = {START};
		UUID owner = UUID.randomUUID();
		BlueprintData undated = plan("Sans date");
		BlueprintData future = plan("Futur");
		UploadedBlueprints first = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1024, 256L << 20), true, () -> now[0]);
		stored(store(first, owner, undated));
		stored(store(first, owner, future));
		Files.setLastModifiedTime(fileOf(owner, undated), FileTime.fromMillis(315_532_800_000L));
		Files.setLastModifiedTime(fileOf(owner, future), FileTime.fromMillis(START + 20_000 * DAY));

		UploadedBlueprints reopened = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 2, 256L << 20), true, () -> now[0]);
		assertEquals(START, reopened.entry(undated.id()).orElseThrow().lastUsed(), "1980 : servi maintenant");
		assertEquals(START, reopened.entry(future.id()).orElseThrow().lastUsed(), "2080 : servi maintenant");
		assertEquals(new UploadedBlueprints.StoreResult.Refused(UploadedBlueprints.Refusal.WORLD_FULL), store(reopened, UUID.randomUUID(), plan("X")),
			"aucun des deux n'est retiré sur une date fausse");
		reopened.saveUses();
		assertEquals(START, Files.getLastModifiedTime(fileOf(owner, future)).toMillis(), "date corrigée sur le disque");

		now[0] = START + 10 * DAY;
		reopened.touch(future.id());
		assertEquals(now[0], reopened.entry(future.id()).orElseThrow().lastUsed(), "les usages suivants sont à l'heure");
		now[0] = START + 61 * DAY;
		stored(store(reopened, UUID.randomUUID(), plan("X")));
		assertFalse(reopened.contains(undated.id()), "inutilisé pour de bon : il laisse sa place");
		assertTrue(reopened.contains(future.id()));
	}

	/** Dépôt plein : une ligne au journal par heure au plus, quel que soit le nombre d'envois refusés. */
	@Test
	void fullRepositoryWarnsOncePerHour() throws IOException {
		long[] now = {START};
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits(16, 8L << 20, 1, 256L << 20), true, () -> now[0]);
		stored(store(repository, UUID.randomUUID(), plan("Seul")));
		assertEquals(0, repository.fullWarnings());
		for (int i = 0; i < 20; i++) {
			assertInstanceOf(UploadedBlueprints.StoreResult.Refused.class, store(repository, UUID.randomUUID(), plan("Refusé")));
			now[0] += 60_000L;
		}
		assertEquals(1, repository.fullWarnings(), "vingt refus en vingt minutes");
		now[0] += 3_600_000L;
		assertInstanceOf(UploadedBlueprints.StoreResult.Refused.class, store(repository, UUID.randomUUID(), plan("Refusé")));
		assertEquals(2, repository.fullWarnings());
	}

	// --- Noms bruts des plans d'avant le filtre (audit de sécurité de la 0.3.0) ------------------------------------------------

	/** Fichier d'un plan tel qu'un ancien serveur l'écrivait : nom et auteur recopiés sans filtre. */
	private static byte[] rawNamed(BlueprintData data, String name, String author) throws IOException {
		CompoundTag tag = BlueprintFiles.encode(data);
		tag.putString("name", name);
		tag.putString("author_name", author);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		NbtIo.writeCompressed(tag, out);
		return out.toByteArray();
	}

	/**
	 * Plans déjà rangés dont le nom ou l'auteur porte des caractères désormais filtrés : relus avec un nom propre, sans que leur fichier
	 * soit supprimé, mis de côté ni réécrit, dans les deux dépôts ; renvoyés, ils restent un seul plan.
	 */
	@Test
	void plansSavedWithRawNamesAreKept() throws IOException {
		for (boolean evict : new boolean[] {true, false}) {
			Path root = folder.resolve(evict ? "envois" : "copies");
			UUID owner = UUID.randomUUID();
			BlueprintData data = plan("Propre");
			byte[] raw = rawNamed(data, "§cAdmin\n\u2028Vaisseau\u202E", "§4Notch\r\u2029\u0007");
			Path file = root.resolve(owner.toString()).resolve(data.id() + ".nbt");
			Files.createDirectories(file.getParent());
			Files.write(file, raw);
			UploadedBlueprints repository = UploadedBlueprints.open(root, () -> limits(1, 8L << 20, 1024, 256L << 20), evict);
			assertEquals("cAdminVaisseau", repository.entry(data.id()).orElseThrow().name(), "nom de l'index, montré par les commandes et le journal");
			BlueprintData loaded = repository.load(data.id()).orElseThrow();
			assertEquals("cAdminVaisseau", loaded.name());
			assertEquals("4Notch", loaded.authorName());
			assertEquals(data.id(), loaded.id());
			assertEquals(data.blockCount(), loaded.blockCount());
			assertArrayEquals(raw, Files.readAllBytes(file), "fichier intact");
			repository.clearCache();
			assertTrue(repository.load(data.id()).isPresent(), "relu encore");
			assertTrue(stored(store(repository, owner, loaded)).existed(), "le même plan renvoyé");
			assertArrayEquals(raw, Files.readAllBytes(file), "fichier toujours intact");
			try (var files = Files.list(file.getParent())) {
				assertEquals(1, files.count(), "rien mis de côté");
			}
		}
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
