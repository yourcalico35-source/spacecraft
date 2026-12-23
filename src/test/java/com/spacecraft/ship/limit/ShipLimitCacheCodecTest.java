package com.spacecraft.ship.limit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Dernières limite et exemption connues ({@link ShipLimitCache}) : elles survivent à un rechargement du monde (aller-retour du
 * codec de la {@code SavedData}), une entrée abîmée ne coûte que son champ, une clé illisible que son entrée ; seules les entrées
 * qui portent une information sont écrites, et rien n'est écrit tant qu'aucune limite n'est en usage (revue 3, I-1).
 */
class ShipLimitCacheCodecTest {
	private static final UUID RANKED = UUID.fromString("00000000-0000-0000-0000-00000000000a");
	private static final UUID EXEMPT = UUID.fromString("00000000-0000-0000-0000-00000000000b");
	private static final UUID DEFAULTED = UUID.fromString("00000000-0000-0000-0000-00000000000c");

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static Tag encode(ShipLimitCache cache) {
		return ShipLimitCache.CODEC.encodeStart(NbtOps.INSTANCE, cache).getOrThrow();
	}

	private static ShipLimitCache decode(Tag tag) {
		return ShipLimitCache.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
	}

	@Test
	void knownValuesSurviveAReload() {
		ShipLimitCache cache = new ShipLimitCache();
		cache.remember(RANKED, new ShipLimitCache.Known(Optional.of(3), false));
		cache.remember(EXEMPT, new ShipLimitCache.Known(Optional.of(1), true));
		cache.remember(DEFAULTED, ShipLimitCache.Known.of(new ShipLimits.Limit(5, ShipLimits.Source.DEFAULT), false));
		assertTrue(cache.isDirty(), "changement noté pour la sauvegarde");

		ShipLimitCache again = decode(encode(cache));
		assertEquals(Map.of(RANKED, cache.known(RANKED), EXEMPT, cache.known(EXEMPT)), again.entries());
		assertEquals(Optional.of(3), again.known(RANKED).rank());
		assertTrue(again.known(EXEMPT).exempt());
		// Limite du réglage du serveur, sans exemption : rien à garder (c'est le réglage du moment qui s'applique), pas écrite.
		assertEquals(Optional.empty(), cache.known(DEFAULTED).rank(), "gardée en mémoire");
		assertNull(again.known(DEFAULTED), "pas écrite");
		assertNull(again.known(UUID.randomUUID()));
	}

	@Test
	void rememberingTheSameValuesChangesNothing() {
		ShipLimitCache cache = decode(encode(new ShipLimitCache()));
		assertTrue(cache.entries().isEmpty());
		cache.remember(RANKED, new ShipLimitCache.Known(Optional.of(2), false));
		cache.setDirty(false);
		cache.remember(RANKED, new ShipLimitCache.Known(Optional.of(2), false));
		assertEquals(false, cache.isDirty(), "mêmes valeurs : pas de sauvegarde");
		cache.forget(RANKED);
		assertTrue(cache.isDirty() && cache.known(RANKED) == null, "oubli noté");
	}

	@Test
	void damagedFieldsAreDroppedAlone() {
		CompoundTag ranked = new CompoundTag();
		ranked.putInt("rank", -4);
		ranked.putBoolean("exempt", true);
		CompoundTag exempt = new CompoundTag();
		exempt.putString("exempt", "oui");
		exempt.putInt("rank", 7);
		CompoundTag players = new CompoundTag();
		players.put(RANKED.toString(), ranked);
		players.put(EXEMPT.toString(), exempt);
		CompoundTag root = new CompoundTag();
		root.put("players", players);

		ShipLimitCache cache = decode(root);
		assertEquals(Map.of(RANKED, new ShipLimitCache.Known(Optional.empty(), true), EXEMPT, new ShipLimitCache.Known(Optional.of(7), false)),
			cache.entries());
		// Sans table : vide.
		assertTrue(decode(new CompoundTag()).entries().isEmpty());
	}

	/** Une clé qui n'est pas un UUID, ou une valeur qui n'est pas une table, ne coûte que son entrée (revue 3, m8). */
	@Test
	void aBadKeyCostsOnlyItsEntry() {
		CompoundTag ranked = new CompoundTag();
		ranked.putInt("rank", 4);
		CompoundTag players = new CompoundTag();
		players.put(RANKED.toString(), ranked);
		players.put("pas-un-uuid", ranked.copy());
		players.putString(EXEMPT.toString(), "abîmé");
		CompoundTag root = new CompoundTag();
		root.put("players", players);
		assertEquals(Map.of(RANKED, new ShipLimitCache.Known(Optional.of(4), false)), decode(root).entries());
	}

	/** Un joueur sans méta ni exemption n'est jamais écrit, ni rien tant qu'aucune limite n'est en usage. */
	@Test
	void uninformativeOrUnusedEntriesAreNotSaved() {
		ShipLimitCache cache = new ShipLimitCache();
		cache.setDirty(false);
		cache.remember(DEFAULTED, new ShipLimitCache.Known(Optional.empty(), false));
		assertFalse(cache.isDirty(), "sans méta ni exemption : rien à écrire");
		cache.remember(EXEMPT, new ShipLimitCache.Known(Optional.empty(), true));
		assertFalse(cache.isDirty(), "opérateur exempté, aucune limite en usage : rien d'écrit");
	}

	/**
	 * Revue 3, n3 : une valeur notée pendant qu'aucune limite n'est en usage attend ; {@code limitsNowInUse}, appelé à chaque
	 * contrôle du suivi des bases (déjà démarré ou non), ne l'écrit qu'une fois une limite en usage (ici le réglage relevé).
	 */
	@Test
	void aPendingEntryIsWrittenOnceALimitIsInUseAgain() {
		ShipLimitCache cache = new ShipLimitCache();
		cache.setDirty(false);
		cache.remember(EXEMPT, new ShipLimitCache.Known(Optional.empty(), true));
		cache.limitsNowInUse();
		assertFalse(cache.isDirty(), "aucune limite en usage : toujours en attente");
		try {
			ShipLimitSettings.DEFAULT_LIMIT.set(2);
			cache.limitsNowInUse();
			assertTrue(cache.isDirty(), "réglage relevé : l'exemption notée en attendant s'écrit");
			cache.setDirty(false);
			cache.limitsNowInUse();
			assertFalse(cache.isDirty(), "écrite une seule fois");
		} finally {
			ShipLimitSettings.DEFAULT_LIMIT.reset();
		}
	}

	/**
	 * Monde neuf, réglages par défaut (limite à 0, aucune méta) : connexion d'un joueur et d'un opérateur exempté, suivi des bases
	 * consulté, sauvegarde : ni {@code ship_limits.dat} ni {@code ship_bases.dat} (revue 3, I-1 ; la pose est couverte par le lot
	 * {@code LimitDefaultsGameTests}). Puis une limite de grade notée : la table s'écrit, sans l'entrée vide.
	 */
	@Test
	void defaultsWriteNoFile(@TempDir Path dir) throws IOException {
		Path limits = dir.resolve("spacecraft/ship_limits.dat");
		try (SavedDataStorage storage = storage(dir)) {
			ShipLimitCache cache = ShipLimitCache.get(storage);
			cache.remember(DEFAULTED, ShipLimitCache.Known.of(new ShipLimits.Limit(0, ShipLimits.Source.DEFAULT), false));
			cache.remember(EXEMPT, ShipLimitCache.Known.of(new ShipLimits.Limit(0, ShipLimits.Source.DEFAULT), true));
			assertFalse(BaseRegistry.get(storage).active(), "aucun suivi des bases");
			storage.saveAndJoin();
			assertEquals(List.of(), files(dir), "aucun fichier par défaut");
			assertNotNull(cache.known(DEFAULTED), "gardé en mémoire : pas de nouvelle demande à LuckPerms");

			cache.remember(RANKED, new ShipLimitCache.Known(Optional.of(3), false));
			storage.saveAndJoin();
			assertTrue(Files.exists(limits), "limite de grade notée : table écrite");
		}
		// Relue telle que le jeu la lit (sans SavedDataStorage : hors du jeu, la lecture d'un type sans correctif de données
		// passe par une couture de Fabric API absente des tests unitaires).
		CompoundTag file = NbtIo.readCompressed(limits, NbtAccounter.unlimitedHeap());
		assertEquals(Map.of(RANKED, new ShipLimitCache.Known(Optional.of(3), false), EXEMPT, new ShipLimitCache.Known(Optional.empty(), true)),
			decode(file.getCompoundOrEmpty("data")).entries(), "relue : informations seules");
		assertFalse(Files.exists(dir.resolve("spacecraft/ship_bases.dat")), "registre des bases jamais écrit");
	}

	private static SavedDataStorage storage(Path dir) {
		return new SavedDataStorage(dir, DataFixers.getDataFixer(), RegistryAccess.EMPTY);
	}

	private static List<Path> files(Path dir) throws IOException {
		try (Stream<Path> walk = Files.walk(dir)) {
			return walk.filter(Files::isRegularFile).toList();
		}
	}

	@Test
	void rankLimitedFollowsTheKnownRanks() {
		ShipLimitCache cache = new ShipLimitCache();
		cache.remember(RANKED, new ShipLimitCache.Known(Optional.of(5), false));
		cache.remember(EXEMPT, new ShipLimitCache.Known(Optional.of(0), true));
		assertEquals(1, cache.rankLimited(), "rang 0 : pas une limite");
		assertEquals(1, decode(encode(cache)).rankLimited(), "compté au décodage");
		cache.remember(RANKED, new ShipLimitCache.Known(Optional.of(0), false));
		assertEquals(0, cache.rankLimited(), "passé à 0");
		cache.remember(RANKED, new ShipLimitCache.Known(Optional.of(4), false));
		assertEquals(1, cache.rankLimited());
		cache.remember(RANKED, new ShipLimitCache.Known(Optional.empty(), false));
		assertEquals(0, cache.rankLimited(), "plus de méta");
		cache.remember(DEFAULTED, new ShipLimitCache.Known(Optional.of(2), false));
		cache.forget(DEFAULTED);
		assertEquals(0, cache.rankLimited(), "oublié");
	}
}
