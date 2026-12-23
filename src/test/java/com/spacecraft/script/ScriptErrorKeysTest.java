package com.spacecraft.script;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Chaque erreur du langage a sa traduction anglaise et française dans les langues générées (datagen) : un message d'erreur
 * ne s'affiche jamais comme une clé brute.
 */
class ScriptErrorKeysTest {
	private static Path projectRoot() {
		Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
		while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) {
			dir = dir.getParent();
		}
		if (dir == null) {
			throw new IllegalStateException("racine du projet introuvable depuis " + System.getProperty("user.dir"));
		}
		return dir;
	}

	@Test
	void everyErrorKeyIsTranslated() throws IOException {
		Path lang = projectRoot().resolve("src/main/generated/assets/spacecraft/lang");
		for (String file : List.of("en_us.json", "fr_fr.json")) {
			String json = Files.readString(lang.resolve(file), StandardCharsets.UTF_8);
			List<String> missing = new ArrayList<>();
			for (String key : ScriptError.ALL_KEYS) {
				if (!json.contains("\"" + ScriptError.PREFIX + key + "\"")) {
					missing.add(key);
				}
			}
			assertTrue(missing.isEmpty(), file + " : traductions manquantes " + missing);
		}
	}
}
