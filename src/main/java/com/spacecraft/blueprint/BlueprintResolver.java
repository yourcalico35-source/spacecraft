package com.spacecraft.blueprint;

import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/**
 * Résolution centralisée d'une référence de plan (P9_DESIGN §9.9) : copie protégée de l'hôtel des ventes
 * ({@link ProtectedBlueprints}), puis dépôt des plans reçus des clients ({@link UploadedBlueprints}), puis bibliothèque du serveur
 * ({@link BlueprintLibrary}). Tout chargement d'un plan par sa référence passe par ici (projecteur, API de l'hôtel des ventes,
 * aperçu). Chaque dépôt met à jour le dernier usage du plan trouvé. Fil du serveur.
 *
 * <p>Les identifiants ne se recouvrent pas : copie protégée et plan reçu sont des UUID v8 de domaines différents
 * ({@link BlueprintIds}), les captures des UUID aléatoires v4 ; l'ordre ne sert donc qu'à éviter des lectures inutiles.
 */
public final class BlueprintResolver {
	private BlueprintResolver() {
	}

	/** Copie protégée, puis dépôt des envois, puis bibliothèque du serveur. Vide si aucun ne connaît le plan ou qu'il est illisible. */
	public static Optional<BlueprintData> resolve(MinecraftServer server, UUID id) {
		Optional<BlueprintData> data = ProtectedBlueprints.store(server).load(id);
		return data.isPresent() ? data : resolveSource(server, id);
	}

	/** Sans le dépôt protégé : source d'une protection (dépôt des envois, puis bibliothèque). */
	static Optional<BlueprintData> resolveSource(MinecraftServer server, UUID id) {
		Optional<BlueprintData> data = UploadedBlueprints.get(server).load(id);
		return data.isPresent() ? data : BlueprintLibrary.get(server).load(id);
	}

	/**
	 * Le plan tient dans les réglages du moment du serveur ({@link BlueprintSettings#MAX_BLOCKS}, {@link BlueprintSettings#MAX_SECTIONS}) :
	 * un projecteur peut le charger, l'aperçu l'afficher. Un plan lu dans l'enveloppe mais au-delà du réglage est inutilisable, et le
	 * redevient dès que le réglage remonte (rien n'est relu).
	 */
	public static boolean usable(BlueprintData data) {
		return BlueprintSettings.Limits.current().fits(data);
	}
}
