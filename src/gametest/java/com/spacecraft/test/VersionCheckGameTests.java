package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.network.LocalVersion;
import com.spacecraft.network.PayloadManifest;
import com.spacecraft.network.VersionCheck;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModSounds;
import com.spacecraft.registry.SESound;
import com.spacecraft.ship.thrust.sound.ThrusterSoundIds;
import java.io.IOException;
import java.io.Writer;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.impl.attachment.AttachmentRegistryImpl;
import net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;

/**
 * Contrôle de version à la connexion, côté serveur (docs/ARCHITECTURE.md §5) : les listes de paquets et d'attachements
 * synchronisés de l'empreinte sont complètes, et l'empreinte calculée à l'initialisation est celle des registres du serveur lancé.
 * Ce serveur de GameTest est un vrai serveur dédié, seul dans sa JVM : il écrit son empreinte dans
 * {@value #DEDICATED_SERVER_FILE} (sous build/), que {@code VersionCheckDedicatedClientGameTest} compare à celle du client. Les
 * échanges eux-mêmes sont vérifiés par ce test client.
 */
public class VersionCheckGameTests {
	/** Empreinte du serveur dédié, relative au répertoire build/ (propriété {@code spacecraft.buildDir} posée par Gradle). */
	public static final String DEDICATED_SERVER_FILE = "version_check/dedicated_server.properties";
	/** Sons du mod inscrits au registre : les 14 de la 0.3.0, et ceux de {@link SESound} (0.4.0, déjà incompatible par ses blocs). */
	private static final int REGISTERED_SOUNDS = 14 + 47 + 11;

	/**
	 * Chaque payload du mod enregistré chez Fabric est noté dans {@link PayloadManifest}, avec sa phase et son sens (un
	 * enregistrement direct par {@code PayloadTypeRegistry} échapperait à l'empreinte), et tout paquet que Fabric découpe y est noté
	 * {@code /large} (l'inverse n'est pas vrai : Fabric ne découpe pas un paquet « grand » dont la borne tient dans un paquet
	 * ordinaire). Fabric n'exposant pas la liste des types, elle est lue par réflexion dans son implémentation (test seulement).
	 */
	@GameTest
	public void payloadManifestMatchesFabric(GameTestHelper helper) {
		Set<String> registered = new TreeSet<>();
		Set<String> split = new TreeSet<>();
		collect(registered, split, PayloadTypeRegistryImpl.CLIENTBOUND_PLAY, PayloadManifest.CLIENTBOUND_PLAY.label());
		collect(registered, split, PayloadTypeRegistryImpl.SERVERBOUND_PLAY, PayloadManifest.SERVERBOUND_PLAY.label());
		collect(registered, split, PayloadTypeRegistryImpl.CLIENTBOUND_CONFIGURATION, PayloadManifest.CLIENTBOUND_CONFIGURATION.label());
		collect(registered, split, PayloadTypeRegistryImpl.SERVERBOUND_CONFIGURATION, PayloadManifest.SERVERBOUND_CONFIGURATION.label());
		Set<String> manifest = new TreeSet<>(PayloadManifest.entries());
		Set<String> noted = new TreeSet<>();
		for (String entry : manifest) {
			noted.add(entry.replace("/large ", " "));
		}
		Set<String> missing = new TreeSet<>(registered);
		missing.removeAll(noted);
		Set<String> extra = new TreeSet<>(noted);
		extra.removeAll(registered);
		helper.assertTrue(missing.isEmpty() && extra.isEmpty(), "paquets hors de l'empreinte : " + missing + " ; notés à tort : " + extra);
		for (String entry : split) {
			helper.assertTrue(manifest.contains(entry.replace(" ", "/large ")), "paquet découpé par Fabric non noté /large : " + entry);
		}
		helper.assertTrue(manifest.contains("configuration/clientbound spacecraft:version_check")
			&& manifest.contains("configuration/serverbound spacecraft:version_check"), "contrôle de version absent : " + manifest);
		helper.assertTrue(split.contains("play/clientbound spacecraft:ship_contents"), "contenu des vaisseaux non découpé : " + split);
		SpaceCraft.LOGGER.info("[VersionCheck] {} paquets notés, dont {} découpés par Fabric", manifest.size(), split.size());
		helper.succeed();
	}

	/**
	 * Chaque attachement synchronisé du mod (registre de Fabric, hors des registres intégrés) est dans
	 * {@link ModAttachments#SYNCED}, donc dans l'empreinte, et la liste ne contient que des attachements synchronisés. Fabric
	 * n'expose pas cette liste dans son API : lue dans son implémentation (test seulement).
	 */
	@GameTest
	public void syncedAttachmentsMatchFabric(GameTestHelper helper) {
		Set<String> registered = new TreeSet<>();
		for (Identifier id : AttachmentRegistryImpl.getSyncableAttachments()) {
			if (id.getNamespace().equals(SpaceCraft.MOD_ID)) {
				registered.add(id.toString());
			}
		}
		Set<String> listed = new TreeSet<>();
		for (AttachmentType<?> type : ModAttachments.SYNCED) {
			listed.add(type.identifier().toString());
			helper.assertTrue(type.isSynced(), "attachement non synchronisé dans ModAttachments.SYNCED : " + type.identifier());
		}
		helper.assertTrue(listed.size() == ModAttachments.SYNCED.size(), "attachement en double dans ModAttachments.SYNCED : " + listed);
		Set<String> missing = new TreeSet<>(registered);
		missing.removeAll(listed);
		Set<String> extra = new TreeSet<>(listed);
		extra.removeAll(registered);
		helper.assertTrue(missing.isEmpty() && extra.isEmpty(), "attachements synchronisés hors de l'empreinte : " + missing
			+ " ; notés à tort : " + extra);
		SpaceCraft.LOGGER.info("[VersionCheck] attachements synchronisés : {}", listed);
		helper.succeed();
	}

	/**
	 * Chaque son inscrit au registre entre dans l'empreinte : un de plus que dans la dernière version coupe tous ses jeux du serveur. Un son
	 * que seul le client joue s'en passe ({@link ModSounds#HELMET_FOLD}). N'allonger cette liste qu'avec une version déjà incompatible.
	 */
	@GameTest
	public void registeredSoundsAreThoseOfThisVersion(GameTestHelper helper) {
		Set<String> release = new TreeSet<>(Set.of("suit.visor_open", "suit.visor_close"));
		ThrusterSoundIds.ALL.forEach(entry -> release.add(entry.event()));
		for (SESound sound : SESound.values()) {
			release.add(sound.event().location().getPath());
		}
		Set<String> registered = new TreeSet<>();
		for (Identifier id : BuiltInRegistries.SOUND_EVENT.keySet()) {
			if (id.getNamespace().equals(SpaceCraft.MOD_ID)) {
				registered.add(id.getPath());
			}
		}
		helper.assertTrue(registered.equals(release) && registered.size() == REGISTERED_SOUNDS, "sons inscrits : " + registered + " au lieu de " + release);
		helper.succeed();
	}

	/**
	 * L'empreinte de l'initialisation est celle des registres du serveur lancé, et compte tous les blocs du mod ; elle est écrite
	 * dans {@value #DEDICATED_SERVER_FILE} pour le test client.
	 */
	@GameTest
	public void fingerprintIsStableAfterStartup(GameTestHelper helper) {
		LocalVersion.Identity startup = LocalVersion.get();
		LocalVersion.Identity now = LocalVersion.compute();
		helper.assertTrue(VersionCheck.validFingerprint(startup.fingerprint()), "empreinte mal formée : " + startup.fingerprint());
		helper.assertTrue(startup.fingerprint().equals(now.fingerprint()), "empreinte changée depuis l'initialisation : "
			+ startup.fingerprint() + " puis " + now.fingerprint());
		long blocks = BuiltInRegistries.BLOCK.keySet().stream().filter(id -> id.getNamespace().equals(SpaceCraft.MOD_ID)).count();
		helper.assertTrue(startup.blocks() == blocks, "blocs comptés : " + startup.blocks() + " sur " + blocks);
		helper.assertTrue(startup.payloads() == PayloadManifest.entries().size(), "paquets comptés : " + startup.payloads());
		helper.assertTrue(startup.syncedAttachments() == ModAttachments.SYNCED.size(),
			"attachements comptés : " + startup.syncedAttachments());
		helper.assertTrue(startup.build().matches("[0-9A-Za-z.+_-]+ \\((unknown|" + VersionCheck.COMMIT_FORMAT + ")\\)"),
			"identité du build : " + startup.build());
		SpaceCraft.LOGGER.info("[VersionCheck] {} : empreinte {} ({} blocs, {} entrées de registres, {} paquets, {} attachements "
			+ "synchronisés)", startup.build(), startup.fingerprint(), startup.blocks(), startup.registryEntries(), startup.payloads(),
			startup.syncedAttachments());
		writeDedicatedServerFingerprint(startup);
		helper.succeed();
	}

	/** Écrit l'empreinte de ce serveur dédié pour le test client ; sans {@code spacecraft.buildDir} (hors de Gradle), rien. */
	private static void writeDedicatedServerFingerprint(LocalVersion.Identity identity) {
		String buildDir = System.getProperty("spacecraft.buildDir");
		if (buildDir == null) {
			SpaceCraft.LOGGER.warn("[VersionCheck] spacecraft.buildDir absent : empreinte du serveur dédié non écrite");
			return;
		}
		Path file = Path.of(buildDir).resolve(DEDICATED_SERVER_FILE);
		Properties properties = new Properties();
		properties.setProperty("fingerprint", identity.fingerprint());
		properties.setProperty("build", identity.build());
		try {
			Files.createDirectories(file.getParent());
			// En UTF-8 (commentaire accentué) ; les valeurs, en ASCII, se relisent telles quelles avec Properties#load(InputStream).
			try (Writer out = Files.newBufferedWriter(file)) {
				properties.store(out, "Empreinte du serveur dédié des GameTests (VersionCheckGameTests)");
			}
		} catch (IOException e) {
			throw new AssertionError("empreinte du serveur dédié non écrite dans " + file, e);
		}
		SpaceCraft.LOGGER.info("[VersionCheck] empreinte du serveur dédié écrite dans {}", file);
	}

	private static void collect(Set<String> registered, Set<String> split, PayloadTypeRegistryImpl<?> registry, String label) {
		try {
			Field field = PayloadTypeRegistryImpl.class.getDeclaredField("packetTypes");
			field.setAccessible(true);
			for (Object key : ((Map<?, ?>) field.get(registry)).keySet()) {
				Identifier id = (Identifier) key;
				if (id.getNamespace().equals(SpaceCraft.MOD_ID)) {
					registered.add(label + " " + id);
					if (registry.getMaxPacketSizeForSplitting(id) >= 0) {
						split.add(label + " " + id);
					}
				}
			}
		} catch (ReflectiveOperationException e) {
			throw new AssertionError("types de payloads de Fabric illisibles", e);
		}
	}
}
