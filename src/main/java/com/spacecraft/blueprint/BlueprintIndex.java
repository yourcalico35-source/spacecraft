package com.spacecraft.blueprint;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Index de la bibliothèque des plans (bibliothèque globale, 2026-10-29) : identifiant → fichier et métadonnées, en mémoire
 * seulement. Il est reconstruit en parcourant le dossier au démarrage du serveur et tenu à jour par la bibliothèque
 * ({@link BlueprintLibrary}) ; la vérité est le dossier. Il sert aux quotas, aux listes, à l'autocomplétion et à retrouver le
 * fichier d'un plan sans relire les fichiers. Fil du serveur seulement.
 *
 * <p>Avant le 2026-10-29, c'était une donnée sauvegardée du monde ({@code spacecraft:blueprint_index}) ; l'ancien fichier
 * {@code data/spacecraft/blueprint_index.dat} des mondes n'est plus lu.
 */
public final class BlueprintIndex {
	/** Ordre des listes : du plus récent au plus ancien, puis par nom de fichier. */
	public static final Comparator<Entry> NEWEST_FIRST = Comparator.comparingLong((Entry entry) -> entry.info().created()).reversed()
		.thenComparing(entry -> BlueprintFileNames.key(entry.fileName()));

	/**
	 * Entrée de l'index.
	 *
	 * @param fileName nom exact du fichier dans le dossier
	 * @param stamp    signature du fichier quand il a été lu ou écrit
	 */
	public record Entry(BlueprintInfo info, String fileName, BlueprintFiles.Stamp stamp) {
		public UUID id() {
			return info.id();
		}

		/** Nom du fichier sans {@code .nbt} : unique dans le dossier, c'est le nom que proposent les commandes. */
		public String stem() {
			return BlueprintFileNames.stemOf(fileName);
		}

		String key() {
			return BlueprintFileNames.key(fileName);
		}
	}

	private final Map<UUID, Entry> byId = new LinkedHashMap<>();
	private final Map<String, UUID> byFile = new HashMap<>();

	public BlueprintIndex() {
	}

	public @Nullable BlueprintInfo get(UUID id) {
		Entry entry = byId.get(id);
		return entry == null ? null : entry.info();
	}

	public @Nullable Entry entry(UUID id) {
		return byId.get(id);
	}

	/** Entrée du fichier de ce nom (sans casse), ou null. */
	public @Nullable Entry entryByFile(String fileName) {
		UUID id = byFile.get(BlueprintFileNames.key(fileName));
		return id == null ? null : byId.get(id);
	}

	/** Vrai si un fichier indexé porte ce nom (clé {@link BlueprintFileNames#key}). */
	public boolean hasFileKey(String key) {
		return byFile.containsKey(key);
	}

	/** Ajoute ou remplace l'entrée : l'ancienne entrée du même plan et celle du même fichier sont retirées. */
	void put(Entry entry) {
		remove(entry.id());
		UUID previous = byFile.get(entry.key());
		if (previous != null) {
			remove(previous);
		}
		byId.put(entry.id(), entry);
		byFile.put(entry.key(), entry.id());
	}

	/** Retire le plan ; renvoie son entrée, ou null. */
	public @Nullable Entry remove(UUID id) {
		Entry removed = byId.remove(id);
		if (removed != null) {
			byFile.remove(removed.key(), id);
		}
		return removed;
	}

	public int size() {
		return byId.size();
	}

	/** Plans de cet auteur (null : plans sans auteur). */
	public int countBy(@Nullable UUID author) {
		int count = 0;
		for (Entry entry : byId.values()) {
			if (Objects.equals(entry.info().author(), author)) {
				count++;
			}
		}
		return count;
	}

	/** Toutes les entrées, du plus récent au plus ancien. */
	public List<Entry> sorted() {
		List<Entry> result = new ArrayList<>(byId.values());
		result.sort(NEWEST_FIRST);
		return result;
	}

	/** Copie des entrées (ordre d'insertion). */
	public List<Entry> entries() {
		return List.copyOf(byId.values());
	}
}
