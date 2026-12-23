package com.spacecraft.network;

import com.spacecraft.SpaceCraft;
import com.spacecraft.registry.ModAttachments;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.Property;
import org.jspecify.annotations.Nullable;

/**
 * Empreinte de compatibilité et identité du build de ce jeu (client ou serveur), calculées une fois à la fin de
 * l'initialisation commune du mod ({@link #initialize}), avant toute connexion : l'ordre des blocs est celui de leur
 * enregistrement, jamais celui qu'une synchronisation des registres de Fabric aurait imposé ensuite. Le client et le serveur
 * d'un même jar obtiennent la même empreinte : seule l'initialisation commune y entre (rien n'est enregistré côté client seul
 * dans les registres intégrés).
 */
public final class LocalVersion {
	/**
	 * Fichier écrit au build à la racine du jar ({@code generateBuildIdentity}) : propriété {@value #COMMIT_PROPERTY}, hash court du
	 * commit, suivi de {@code +dirty.<hash des modifications>} pour un arbre modifié, ou {@code unknown}. À part de
	 * {@code fabric.mod.json} pour que Gradle l'écarte du classpath des tests (un commit seul ne les fait pas repasser).
	 */
	public static final String BUILD_PROPERTIES = "spacecraft-build.properties";
	public static final String COMMIT_PROPERTY = "commit";

	/** Annonce de ce jeu, et les comptes de ce qui est entré dans l'empreinte (journal). */
	public record Identity(VersionCheck.Announcement announcement, int blocks, int registryEntries, int payloads, int syncedAttachments) {
		public String fingerprint() {
			return announcement.fingerprint();
		}

		public String build() {
			return announcement.build();
		}
	}

	private static volatile @Nullable Identity identity;

	private LocalVersion() {
	}

	/** Calcule l'empreinte et la journalise (fin de {@code SpaceCraft#onInitialize}). */
	public static void initialize() {
		long start = System.nanoTime();
		Identity local = get();
		SpaceCraft.LOGGER.info("SpaceCraft {} : empreinte de compatibilité {} (protocole {}, {} blocs, {} entrées de registres, "
			+ "{} paquets, {} attachements synchronisés ; {} ms)", local.build(), local.fingerprint(), VersionCheck.PROTOCOL_VERSION,
			local.blocks(), local.registryEntries(), local.payloads(), local.syncedAttachments(), (System.nanoTime() - start) / 1_000_000L);
	}

	/** Annonce de ce jeu ; calculée au premier appel (en pratique {@link #initialize}). */
	public static Identity get() {
		Identity local = identity;
		if (local == null) {
			synchronized (LocalVersion.class) {
				local = identity;
				if (local == null) {
					local = compute();
					identity = local;
				}
			}
		}
		return local;
	}

	/** Recalcule l'empreinte sur les registres actuels (tests : elle ne doit pas avoir bougé depuis l'initialisation). */
	public static Identity compute() {
		List<CompatibilityFingerprint.BlockEntry> blocks = new ArrayList<>();
		for (Block block : BuiltInRegistries.BLOCK) {
			Identifier id = BuiltInRegistries.BLOCK.getKey(block);
			if (id.getNamespace().equals(SpaceCraft.MOD_ID)) {
				blocks.add(describe(id, block));
			}
		}
		Map<String, List<String>> registries = new HashMap<>();
		int registryEntries = 0;
		for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
			List<String> ids = new ArrayList<>();
			for (Identifier id : registry.keySet()) {
				if (id.getNamespace().equals(SpaceCraft.MOD_ID)) {
					ids.add(id.toString());
				}
			}
			if (!ids.isEmpty()) {
				registries.put(registry.key().identifier().toString(), ids);
				registryEntries += ids.size();
			}
		}
		List<String> payloads = PayloadManifest.entries();
		List<String> syncedAttachments = ModAttachments.SYNCED.stream().map(type -> type.identifier().toString()).toList();
		String fingerprint = CompatibilityFingerprint.compute(VersionCheck.PROTOCOL_VERSION, blocks, registries, payloads,
			syncedAttachments);
		return new Identity(new VersionCheck.Announcement(fingerprint, readBuild()), blocks.size(), registryEntries, payloads.size(),
			syncedAttachments.size());
	}

	/**
	 * Bloc tel qu'il entre dans l'empreinte : propriétés dans l'ordre de {@code StateDefinition#getProperties} (triées par nom),
	 * valeurs dans l'ordre de {@code Property#getPossibleValues}. C'est l'ordre du produit cartésien qui numérote les états du
	 * bloc, donc leurs identifiants dans {@code Block.BLOCK_STATE_REGISTRY}.
	 */
	public static CompatibilityFingerprint.BlockEntry describe(Identifier id, Block block) {
		List<CompatibilityFingerprint.StateProperty> properties = new ArrayList<>();
		for (Property<?> property : block.getStateDefinition().getProperties()) {
			properties.add(new CompatibilityFingerprint.StateProperty(property.getName(), valueNames(property)));
		}
		return new CompatibilityFingerprint.BlockEntry(id.toString(), properties);
	}

	private static <T extends Comparable<T>> List<String> valueNames(Property<T> property) {
		List<String> names = new ArrayList<>();
		for (T value : property.getPossibleValues()) {
			names.add(property.getName(value));
		}
		return names;
	}

	/**
	 * {@code version (commit)} : version des métadonnées du mod, commit de {@value #BUILD_PROPERTIES} ; {@code ? (unknown)} hors du
	 * lanceur Fabric.
	 */
	private static String readBuild() {
		Optional<ModContainer> mod;
		try {
			mod = FabricLoader.getInstance().getModContainer(SpaceCraft.MOD_ID);
		} catch (RuntimeException | LinkageError e) {
			mod = Optional.empty();
		}
		String version = mod.map(container -> container.getMetadata().getVersion().getFriendlyString()).orElse("?");
		String commit = mod.flatMap(container -> container.findPath(BUILD_PROPERTIES)).map(LocalVersion::readCommit).orElse(null);
		return VersionCheck.buildIdentity(version, commit);
	}

	/** Commit lu dans le fichier d'identité du build ; {@code null} s'il est illisible (le build s'affiche alors {@code unknown}). */
	private static @Nullable String readCommit(Path path) {
		try (InputStream in = Files.newInputStream(path)) {
			Properties properties = new Properties();
			properties.load(in);
			return properties.getProperty(COMMIT_PROPERTY);
		} catch (IOException | RuntimeException e) {
			SpaceCraft.LOGGER.warn("Identité du build illisible ({}) : {}", BUILD_PROPERTIES, e.toString());
			return null;
		}
	}
}
