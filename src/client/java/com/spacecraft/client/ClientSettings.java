package com.spacecraft.client;

import com.spacecraft.SpaceCraft;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;

/**
 * Fichier des réglages du client, {@code config/spacecraft-client.properties}, partagé par les interfaces masquées (F7,
 * {@code ModHud}) et la caméra orbitale ({@code CameraSettings}) : lecture tolérante (fichier absent ou illisible : aucune
 * clé) et écriture qui fusionne les clés (relit le fichier, remplace les clés données, garde les autres), par copie
 * temporaire puis remplacement atomique quand le système le permet, pour ne jamais laisser un fichier tronqué. Thread
 * client (les écritures sont sérialisées par précaution).
 */
public final class ClientSettings {
	private static final String FILE_NAME = "spacecraft-client.properties";
	private static final String HEADER = "SpaceCraft : réglages du client";

	private ClientSettings() {
	}

	/** Fichier des réglages (dossier {@code config} du jeu). */
	public static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
	}

	/** Toutes les clés du fichier ; vide s'il manque ou s'il est illisible. */
	public static Properties read() {
		Properties properties = readStrict();
		if (properties == null) {
			SpaceCraft.LOGGER.warn("Réglages du client illisibles ({}) : valeurs par défaut", file());
			return new Properties();
		}
		return properties;
	}

	/** Toutes les clés du fichier (vide s'il manque), ou null s'il est présent mais illisible. */
	private static @Nullable Properties readStrict() {
		Path path = file();
		Properties properties = new Properties();
		if (!Files.isRegularFile(path)) {
			return properties;
		}
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			properties.load(reader);
		} catch (IOException | IllegalArgumentException e) {
			SpaceCraft.LOGGER.warn("Lecture des réglages du client impossible ({})", path, e);
			return null;
		}
		return properties;
	}

	/**
	 * Écrit les clés données en gardant les autres clés du fichier. Un fichier présent mais illisible n'est pas réécrit (on
	 * perdrait les clés qu'on n'a pas pu lire : le joueur peut le corriger). Un échec est journalisé (les réglages valent pour la
	 * session) ; renvoie vrai si le fichier a été écrit.
	 */
	public static synchronized boolean write(Map<String, String> values) {
		Path path = file();
		Properties properties = readStrict();
		if (properties == null) {
			SpaceCraft.LOGGER.warn("Réglages du client non enregistrés : {} est illisible, il n'est pas écrasé", path);
			return false;
		}
		values.forEach(properties::setProperty);
		try {
			Files.createDirectories(path.getParent());
			Path temporary = path.resolveSibling(FILE_NAME + ".tmp");
			try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
				properties.store(writer, HEADER);
			}
			try {
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
			}
			return true;
		} catch (IOException e) {
			SpaceCraft.LOGGER.warn("Réglages du client non enregistrés ({})", path, e);
			return false;
		}
	}

	/** Booléen d'une clé ({@code true}/{@code false}, insensible à la casse), {@code fallback} si absente. */
	public static boolean getBoolean(Properties properties, String key, boolean fallback) {
		String value = properties.getProperty(key);
		return value == null ? fallback : Boolean.parseBoolean(value.trim());
	}

	/** Nombre fini d'une clé borné à [{@code min} ; {@code max}], {@code fallback} si absente ou illisible. */
	public static double getDouble(Properties properties, String key, double fallback, double min, double max) {
		String value = properties.getProperty(key);
		if (value == null) {
			return fallback;
		}
		try {
			double parsed = Double.parseDouble(value.trim());
			return Double.isFinite(parsed) ? Math.clamp(parsed, min, max) : fallback;
		} catch (NumberFormatException e) {
			return fallback;
		}
	}
}
