package com.spacecraft.blueprint;

import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import org.jspecify.annotations.Nullable;

/**
 * Droits d'un joueur en créatif sur le plan que désigne un objet (P9_DESIGN §9.10) : règle commune à {@code /blueprint print} et au
 * chargement d'un projecteur par un joueur en créatif. L'objet ne prouve rien (une référence se forge en créatif) : une copie protégée
 * de l'hôtel des ventes est refusée, l'envoi d'un autre joueur et un plan de la bibliothèque qui n'est ni à lui ni partagé sont
 * cachés (« introuvables », comme s'ils n'existaient pas), sauf pour un gestionnaire. La même règle vaut à la soudure d'une
 * projection en créatif ({@link #creativeBuildRefusal}), quel que soit le mode du chargement. Les droits sont ceux du joueur
 * lui-même (ses permissions, l'hôte d'une partie solo), jamais ceux d'une pile de commande élevée. Fil du serveur.
 */
public final class BlueprintAccess {
	private BlueprintAccess() {
	}

	/** Gestionnaire des plans : permission de maître du jeu du joueur lui-même, ou hôte d'une partie solo. */
	public static boolean isManager(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		return player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER) || server.isSingleplayerOwner(player.nameAndId());
	}

	/** Le joueur peut-il voir et charger ce plan de la bibliothèque ? Le sien, un plan partagé, ou tout pour un gestionnaire. */
	public static boolean canLoad(ServerPlayer player, boolean manager, BlueprintLibrary library, BlueprintInfo info) {
		return manager || library.relation(player.getUUID(), info) != BlueprintLibrary.Relation.OTHER;
	}

	/** Issue de la résolution d'une référence pour un joueur en créatif. */
	public sealed interface Resolution {
		/** Plan permis et lu ; {@code origin} : dépôt d'où il vient, pour le journal (« envoi », « bibliothèque »). */
		record Found(BlueprintData data, String origin) implements Resolution {
		}

		/** Plan d'autrui non permis : à présenter comme introuvable ; {@code why} pour le journal seulement. */
		record Hidden(String why) implements Resolution {
		}

		/** Copie protégée de l'hôtel des ventes : toujours refusée en créatif, même à un gestionnaire. */
		record Protected() implements Resolution {
		}

		/** Aucun plan sous cet identifiant (ou fichier illisible d'un plan dont l'auteur n'est pas connu, pour un joueur ordinaire). */
		record Missing() implements Resolution {
		}

		/** Fichier de la bibliothèque illisible, d'un plan que le joueur a le droit de voir. */
		record Unreadable(String fileName, BlueprintFiles.Problem problem) implements Resolution {
		}
	}

	/**
	 * Le joueur, en créatif (pose gratuite), peut-il bâtir le plan {@code plan} déjà chargé dans un projecteur ? Null s'il le peut,
	 * sinon la raison, pour le journal. Le chargement ne suffit pas : un plan chargé en survie (copie protégée de l'acheteur, plan
	 * d'autrui chargé par un complice avec une référence forgée) se bâtirait sans rien payer une fois en créatif. Même règle que
	 * {@link #resolve}, sans lecture de fichier (index en mémoire, appelé à chaque tick de soudure) : copie protégée refusée, même à un
	 * gestionnaire ; envoi d'un autre joueur et plan de la bibliothèque ni à lui ni partagé refusés, sauf à un gestionnaire ; plan
	 * qu'aucun dépôt ne connaît plus (supprimé, évincé) jugé sur son propre auteur.
	 */
	public static @Nullable String creativeBuildRefusal(ServerPlayer player, BlueprintData plan) {
		MinecraftServer server = player.level().getServer();
		UUID id = plan.id();
		if (ProtectedBlueprints.store(server).contains(id)) {
			return "copie protégée de l'hôtel des ventes";
		}
		boolean manager = isManager(player);
		if (manager) {
			return null;
		}
		Optional<UploadedBlueprints.Entry> upload = UploadedBlueprints.get(server).entry(id);
		if (upload.isPresent()) {
			return upload.get().owner().equals(player.getUUID()) ? null : "envoi du joueur " + upload.get().owner();
		}
		BlueprintLibrary library = BlueprintLibrary.get(server);
		BlueprintInfo info = library.info(id).orElseGet(plan::info);
		return canLoad(player, false, library, info) ? null : "plan de " + info.authorName();
	}

	/**
	 * Plan désigné par {@code ref} pour {@code player} (même ordre que {@link BlueprintResolver#resolve} : copie protégée, envois,
	 * bibliothèque). Les droits sont vérifiés avant toute lecture qui pourrait révéler un nom de fichier.
	 */
	public static Resolution resolve(ServerPlayer player, boolean manager, BlueprintRef ref) {
		MinecraftServer server = player.level().getServer();
		UUID id = ref.id();
		if (ProtectedBlueprints.store(server).contains(id)) {
			return new Resolution.Protected();
		}
		UploadedBlueprints uploads = UploadedBlueprints.get(server);
		Optional<UploadedBlueprints.Entry> upload = uploads.entry(id);
		if (upload.isPresent()) {
			if (!manager && !upload.get().owner().equals(player.getUUID())) {
				return new Resolution.Hidden("envoi du joueur " + upload.get().owner());
			}
			Optional<BlueprintData> data = uploads.load(id);
			return data.isPresent() ? new Resolution.Found(data.get(), "envoi") : new Resolution.Missing();
		}
		BlueprintLibrary library = BlueprintLibrary.get(server);
		Optional<BlueprintInfo> known = library.info(id);
		if (known.isPresent() && !canLoad(player, manager, library, known.get())) {
			return new Resolution.Hidden("plan de la bibliothèque de " + known.get().authorName());
		}
		return switch (library.read(id)) {
			case BlueprintLibrary.ReadResult.Loaded loaded -> known.isEmpty() && !canLoad(player, manager, library, loaded.data().info())
				? new Resolution.Hidden("plan de la bibliothèque de " + loaded.data().info().authorName())
				: new Resolution.Found(loaded.data(), "bibliothèque");
			case BlueprintLibrary.ReadResult.Missing missing -> new Resolution.Missing();
			// Auteur inconnu (pas dans l'index) : le nom du fichier n'est dit qu'à un gestionnaire.
			case BlueprintLibrary.ReadResult.Unreadable unreadable -> known.isEmpty() && !manager ? new Resolution.Missing()
				: new Resolution.Unreadable(unreadable.fileName(), unreadable.problem());
		};
	}
}
