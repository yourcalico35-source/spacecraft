package com.spacecraft.blueprint;

import com.spacecraft.SpaceCraft;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Parcours du dossier de la bibliothèque (bibliothèque globale, 2026-10-29) : liste les fichiers {@code .nbt} avec leur
 * signature, et ne lit que ceux dont la signature diffère de celle déjà connue. Sans état et sans accès au serveur : il tourne
 * sur le fil d'entrées-sorties ({@code Util.ioPool()}) ou, borné, sur le fil du serveur ; le résultat est appliqué à l'index
 * sur le fil du serveur ({@code BlueprintLibrary#apply}). Un fichier illisible devient un échec signalé, jamais une exception.
 *
 * <p>Fichiers retenus : fichiers ordinaires, et fichiers que Windows classe « autres » (point d'analyse : OneDrive,
 * déduplication) s'ils se lisent comme des fichiers ordinaires ({@link BlueprintFiles#planFileAttributes}). Un lien symbolique
 * ou un objet étrange nommé {@code .nbt} est signalé ({@link BlueprintFiles.Problem#NOT_REGULAR}), pas ignoré en silence ; un
 * dossier nommé {@code .nbt} est ignoré.
 *
 * <p>Racine : dossier absent → recréé, liste vide (les fichiers ont vraiment disparu) ; racine présente mais qui n'est pas (ou
 * plus) un dossier, ou impossible à recréer ou à parcourir → échec ({@link Result#failed}) : l'index est alors gardé tel quel,
 * jamais vidé par une liste vide « réussie ».
 */
final class BlueprintScan {
	/** Lectures sans borne (démarrage, parcours en tâche de fond). */
	static final int UNBOUNDED = Integer.MAX_VALUE;

	/** Issue de la lecture d'un fichier nouveau ou modifié. */
	sealed interface Outcome {
		record Ok(BlueprintInfo info, boolean repaired) implements Outcome {
		}

		record Failed(BlueprintFiles.Problem problem, String detail) implements Outcome {
		}
	}

	/**
	 * Résultat d'un parcours.
	 *
	 * @param listing   fichiers de plan présents (nom exact → signature), dans l'ordre des noms
	 * @param read      fichiers relus (nouveaux ou modifiés) et leur issue
	 * @param deferred  fichiers nouveaux ou modifiés laissés pour un parcours suivant (borne de lectures atteinte)
	 * @param truncated plus de fichiers que la borne : les suivants n'ont pas été vus (aucune entrée n'est alors retirée)
	 * @param failed    le dossier n'a pas pu être parcouru (rien n'est appliqué)
	 */
	record Result(Map<String, BlueprintFiles.Stamp> listing, Map<String, Outcome> read, Set<String> deferred, boolean truncated,
		boolean failed) {
		static Result failure() {
			return new Result(Map.of(), Map.of(), Set.of(), false, true);
		}
	}

	private BlueprintScan() {
	}

	/**
	 * Parcourt {@code directory} : au plus {@code maxFiles} fichiers de plan ; ceux dont la signature est celle de {@code known}
	 * (nom exact → signature) ne sont pas relus ; au plus {@code maxReads} fichiers relus, les autres sont reportés.
	 */
	static Result scan(Path directory, Map<String, BlueprintFiles.Stamp> known, int maxFiles, int maxReads) {
		Map<String, BlueprintFiles.Stamp> listing = new TreeMap<>();
		Map<String, Outcome> read = new TreeMap<>();
		Set<String> deferred = new TreeSet<>();
		if (!Files.exists(directory)) {
			if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
				// Lien ou jonction dont la cible a disparu (lecteur débranché, partage absent) : ne rien conclure.
				SpaceCraft.LOGGER.warn("Plans : le dossier {} est un lien vers une cible absente", directory);
				return Result.failure();
			}
			try {
				Files.createDirectories(directory);
			} catch (IOException e) {
				SpaceCraft.LOGGER.warn("Plans : dossier {} absent et impossible à recréer", directory, e);
				return Result.failure();
			}
			return new Result(listing, read, deferred, false, false);
		}
		if (!Files.isDirectory(directory)) {
			SpaceCraft.LOGGER.warn("Plans : {} n'est pas un dossier", directory);
			return Result.failure();
		}
		boolean truncated = false;
		try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
			for (Path file : files) {
				String name = file.getFileName().toString();
				if (!BlueprintFileNames.isPlanFile(name)) {
					continue;
				}
				BasicFileAttributes raw;
				try {
					raw = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
				} catch (IOException e) {
					continue;
				}
				if (raw.isDirectory()) {
					continue;
				}
				if (listing.size() >= maxFiles) {
					truncated = true;
					break;
				}
				BlueprintFiles.Stamp stamp = BlueprintFiles.Stamp.of(raw);
				listing.put(name, stamp);
				if (stamp.equals(known.get(name))) {
					continue;
				}
				if (read.size() >= maxReads) {
					deferred.add(name);
					continue;
				}
				read.put(name, readOne(directory, name));
			}
		} catch (IOException | DirectoryIteratorException e) {
			SpaceCraft.LOGGER.warn("Plans : parcours du dossier {} impossible", directory, e);
			return Result.failure();
		}
		return new Result(listing, read, deferred, truncated, false);
	}

	/** Lit un fichier du dossier ; ne lève jamais. */
	static Outcome readOne(Path directory, String name) {
		try {
			Path file = BlueprintFileNames.resolveInside(directory, name);
			BlueprintFiles.Read read = BlueprintFiles.read(file);
			return new Outcome.Ok(read.data().info(), read.repaired());
		} catch (BlueprintFiles.PlanFileException e) {
			return new Outcome.Failed(e.problem(), e.getMessage());
		} catch (IOException e) {
			return new Outcome.Failed(BlueprintFiles.Problem.UNSAFE_NAME, e.getMessage());
		} catch (RuntimeException e) {
			return new Outcome.Failed(BlueprintFiles.Problem.CORRUPT, String.valueOf(e));
		}
	}
}
