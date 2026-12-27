package com.spacecraft.blueprint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.api.BlueprintMarketApi;
import com.spacecraft.api.BlueprintMarketApi.PlanRef;
import com.spacecraft.api.BlueprintMarketApi.Protection;
import com.spacecraft.registry.ModDataComponents;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

/**
 * Copies protégées des plans mis en vente à l'hôtel des ventes (P9_DESIGN §9.9, API {@link BlueprintMarketApi}). Une copie fige le
 * plan au moment de la mise en vente : ni la purge des envois du vendeur, ni son départ, ni la retouche du fichier de la
 * bibliothèque ne changent ce que l'acheteur reçoit.
 *
 * <p><b>Dépôt</b> : {@code <monde>/data/spacecraft/protected_blueprints/<uuid du créateur>/<uuid de la copie>.nbt}, même moteur et
 * même disposition que les plans reçus ({@link UploadedBlueprints}), mais <b>sans éviction</b> : au plafond d'un créateur
 * ({@link BlueprintSettings#protectedPerCreator}, {@link BlueprintSettings#protectedBytesPerCreator}) ou du monde
 * ({@link BlueprintSettings#protectedPerWorld}, {@link BlueprintSettings#protectedBytesPerWorld}), la protection est refusée et
 * une ligne WARN prévient l'admin ; rien n'est retiré pour faire de la place. Le créateur est le vendeur de la première mise en
 * vente. L'identifiant d'une copie dérive de sa source ({@link BlueprintIds#protectedId}) : une source n'a qu'une copie.
 *
 * <p><b>Durée de vie</b> : aucune expiration. Seul {@link #prune} supprime une copie : dernier usage plus ancien que le délai
 * demandé (au moins {@value #MIN_PRUNE_DAYS} jours) et citée par aucune liste d'épinglage ({@link #setPinnedSource}). Le dernier
 * usage se rafraîchit à la protection, au chargement dans un projecteur et à l'aperçu ({@link UploadedBlueprints#load}).
 *
 * <p><b>Limite assumée</b> : si l'admin remplace à la main un fichier de la bibliothèque en gardant son identifiant, les copies déjà
 * protégées gardent l'ancien contenu ; c'est l'effet recherché. Fil du serveur, sauf {@link #setPinnedSource}.
 */
public final class ProtectedBlueprints {
	/** Nom du dossier du dépôt dans {@code <monde>/data/spacecraft/}. */
	public static final String FOLDER = "protected_blueprints";
	/** Délai minimal de {@link #prune}, en jours. */
	public static final int MIN_PRUNE_DAYS = 30;
	static final String LOG_LABEL = "Plans protégés";
	private static final long DAY_MILLIS = 86_400_000L;

	/** Listes d'épinglage déclarées par d'autres mods, rangées par mod (ordre stable des messages). N'importe quel fil. */
	private static final Map<String, Supplier<? extends Collection<UUID>>> PINNED = new ConcurrentSkipListMap<>();

	private static @Nullable UploadedBlueprints current;
	private static @Nullable MinecraftServer currentServer;

	private ProtectedBlueprints() {
	}

	/** Dépôt ouvert au démarrage du serveur, derniers usages recopiés à chaque sauvegarde du monde et à l'arrêt. */
	public static void initialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(ProtectedBlueprints::store);
		ServerLifecycleEvents.AFTER_SAVE.register((server, flush, force) -> {
			if (current != null && currentServer == server) {
				current.saveUses();
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			if (current != null && currentServer == server) {
				current.saveUses();
				current = null;
				currentServer = null;
			}
		});
	}

	/** Dossier du dépôt du monde : {@code <monde>/data/spacecraft/protected_blueprints/}. */
	public static Path directory(MinecraftServer server) {
		return server.getWorldPath(LevelResource.DATA).resolve(SpaceCraft.MOD_ID).resolve(FOLDER);
	}

	/** Bornes du dépôt, lues dans {@link BlueprintSettings} à chaque enregistrement. */
	public static UploadedBlueprints.Quota limits() {
		return new UploadedBlueprints.Quota(BlueprintSettings.protectedPerCreator, BlueprintSettings.protectedBytesPerCreator,
			BlueprintSettings.protectedBytesPerPlan, BlueprintSettings.protectedPerWorld, BlueprintSettings.protectedBytesPerWorld);
	}

	/** Dépôt des copies du monde du serveur, ouvert au premier appel ; rien n'est créé sur le disque avant une protection. */
	public static UploadedBlueprints store(MinecraftServer server) {
		UploadedBlueprints repository = current;
		if (repository == null || currentServer != server) {
			repository = UploadedBlueprints.open(server, directory(server), ProtectedBlueprints::limits, false, LOG_LABEL);
			current = repository;
			currentServer = server;
		}
		return repository;
	}

	// --- Protection ----------------------------------------------------------------------------------------

	/** Voir {@link BlueprintMarketApi#protect} ; appelé sur le fil du serveur. {@code stack} n'est jamais modifié. */
	public static Protection protect(MinecraftServer server, @Nullable ItemStack stack, UUID creator) {
		Optional<PlanRef> plan = BlueprintMarketApi.plan(stack);
		if (stack == null || plan.isEmpty()) {
			return new Protection.Refused(BlueprintMarketApi.Refusal.NOT_A_BLUEPRINT);
		}
		UUID id = plan.get().id();
		UploadedBlueprints store = store(server);
		if (store.contains(id)) {
			// Revente par un acheteur, migration répétée : l'objet vise déjà une copie ; sa lecture rafraîchit son dernier usage.
			Optional<BlueprintData> copy = store.load(id);
			if (copy.isPresent()) {
				PlanRef ref = refOf(copy.get());
				return new Protection.Done(stack.copy(), ref, ref, false);
			}
		}
		UUID copyId = BlueprintIds.protectedId(id);
		if (store.contains(copyId)) {
			// Source déjà protégée (autre objet du même plan, migration répétée) : sa copie sert, même si la source a disparu
			// depuis (envoi évincé ou purgé) ; la source décrite est celle que l'objet cite.
			Optional<BlueprintData> existing = store.load(copyId);
			if (existing.isPresent()) {
				return new Protection.Done(pointedAt(stack, existing.get()), plan.get(), refOf(existing.get()), false);
			}
		}
		Optional<BlueprintData> found = BlueprintResolver.resolveSource(server, id);
		if (found.isEmpty()) {
			return new Protection.Refused(BlueprintMarketApi.Refusal.NOT_FOUND);
		}
		BlueprintData source = found.get();
		if (!BlueprintResolver.usable(source)) {
			return new Protection.Refused(BlueprintMarketApi.Refusal.UNUSABLE);
		}
		BlueprintData copy = source.withId(copyId);
		byte[] encoded;
		try {
			encoded = BlueprintFiles.encodeTransfer(copy);
		} catch (BlueprintFiles.PlanFileException e) {
			return new Protection.Refused(e.problem() == BlueprintFiles.Problem.TOO_BIG ? BlueprintMarketApi.Refusal.UNUSABLE
				: BlueprintMarketApi.Refusal.IO_ERROR);
		} catch (IOException | RuntimeException e) {
			SpaceCraft.LOGGER.error("{} : encodage de la copie du plan {} impossible", LOG_LABEL, id, e);
			return new Protection.Refused(BlueprintMarketApi.Refusal.IO_ERROR);
		}
		UploadedBlueprints.StoreResult result = store.store(creator, copy, encoded);
		if (result instanceof UploadedBlueprints.StoreResult.Refused refused) {
			return new Protection.Refused(switch (refused.reason()) {
				case OWNER_FULL -> {
					SpaceCraft.LOGGER.warn("{} : plafond du créateur {} atteint ({} copies, {} octets), plan {} « {} » non protégé", LOG_LABEL,
						creator, BlueprintSettings.protectedPerCreator, BlueprintSettings.protectedBytesPerCreator, id, source.name());
					yield BlueprintMarketApi.Refusal.CREATOR_LIMIT;
				}
				case WORLD_FULL -> {
					SpaceCraft.LOGGER.warn("{} : plafond du monde atteint ({} copies, {} octets), plan {} « {} » non protégé ; voir "
						+ "/spacecraft blueprint protected prune", LOG_LABEL, BlueprintSettings.protectedPerWorld, BlueprintSettings.protectedBytesPerWorld,
						id, source.name());
					yield BlueprintMarketApi.Refusal.STORE_FULL;
				}
				case TOO_BIG -> BlueprintMarketApi.Refusal.UNUSABLE;
				case IO_ERROR -> BlueprintMarketApi.Refusal.IO_ERROR;
			});
		}
		boolean created = result instanceof UploadedBlueprints.StoreResult.Stored stored && !stored.existed();
		if (created) {
			SpaceCraft.LOGGER.info("{} : copie {} du plan {} « {} » pour {}", LOG_LABEL, copyId, id, source.name(), creator);
		}
		return new Protection.Done(pointedAt(stack, copy), refOf(source), refOf(copy), created);
	}

	/** Copie de {@code stack} dont la référence vise {@code plan}. */
	private static ItemStack pointedAt(ItemStack stack, BlueprintData plan) {
		ItemStack copy = stack.copy();
		copy.set(ModDataComponents.BLUEPRINT, BlueprintRef.of(plan.info()));
		return copy;
	}

	private static PlanRef refOf(BlueprintData data) {
		return new PlanRef(data.id(), data.name(), data.totalBlockCount());
	}

	// --- Épinglage et nettoyage ------------------------------------------------------------------------------

	/** Voir {@link BlueprintMarketApi#setPinnedSource}. N'importe quel fil. */
	public static void setPinnedSource(String modId, @Nullable Supplier<? extends Collection<UUID>> pinned) {
		if (pinned == null) {
			PINNED.remove(modId);
		} else {
			PINNED.put(modId, pinned);
		}
	}

	/**
	 * Copies supprimables : dernier usage plus ancien que {@code days} jours avant {@code nowMillis} (une date dans le futur ne
	 * l'est jamais) et absentes de {@code pinned} ; de la plus anciennement utilisée à la plus récente. Pur.
	 */
	public static List<UploadedBlueprints.Entry> prunable(Collection<UploadedBlueprints.Entry> entries, Set<UUID> pinned, long nowMillis, int days) {
		if (days < 0) {
			throw new IllegalArgumentException("Délai négatif : " + days);
		}
		long cutoff = nowMillis - days * DAY_MILLIS;
		List<UploadedBlueprints.Entry> list = new ArrayList<>();
		for (UploadedBlueprints.Entry entry : entries) {
			if (entry.lastUsed() < cutoff && !pinned.contains(entry.id())) {
				list.add(entry);
			}
		}
		list.sort(Comparator.comparingLong(UploadedBlueprints.Entry::lastUsed));
		return list;
	}

	/**
	 * Résultat de {@link #prune}. {@code candidates} : copies supprimables (supprimées si {@code deleted}) ; {@code failedSource} :
	 * mod dont la liste d'épinglage a levé ou rendu {@code null} (rien n'est alors supprimé, {@code candidates} est vide).
	 */
	public record PruneResult(List<UploadedBlueprints.Entry> candidates, boolean deleted, @Nullable String failedSource) {
	}

	/**
	 * Nettoyage des copies ({@code /spacecraft blueprint protected prune <jours> [confirm]}) : sans {@code confirm}, liste seulement
	 * les copies supprimables ; avec, les supprime. Toutes les listes d'épinglage sont lues d'abord : si l'une lève ou rend
	 * {@code null}, rien n'est supprimé. {@code days} au moins {@value #MIN_PRUNE_DAYS}.
	 */
	public static PruneResult prune(MinecraftServer server, int days, boolean confirm) {
		if (days < MIN_PRUNE_DAYS) {
			throw new IllegalArgumentException("Délai inférieur à " + MIN_PRUNE_DAYS + " jours : " + days);
		}
		Set<UUID> pinned = new HashSet<>();
		for (Map.Entry<String, Supplier<? extends Collection<UUID>>> source : PINNED.entrySet()) {
			try {
				Collection<UUID> ids = source.getValue().get();
				if (ids == null) {
					SpaceCraft.LOGGER.warn("{} : liste d'épinglage de {} absente (null), rien n'est supprimé", LOG_LABEL, source.getKey());
					return new PruneResult(List.of(), false, source.getKey());
				}
				for (UUID id : ids) {
					if (id != null) {
						pinned.add(id);
					}
				}
			} catch (RuntimeException e) {
				SpaceCraft.LOGGER.warn("{} : liste d'épinglage de {} illisible, rien n'est supprimé", LOG_LABEL, source.getKey(), e);
				return new PruneResult(List.of(), false, source.getKey());
			}
		}
		UploadedBlueprints store = store(server);
		List<UploadedBlueprints.Entry> candidates = prunable(store.entries(), pinned, System.currentTimeMillis(), days);
		if (!confirm || candidates.isEmpty()) {
			return new PruneResult(candidates, false, null);
		}
		long bytes = 0;
		for (UploadedBlueprints.Entry entry : candidates) {
			if (store.remove(entry.id())) {
				bytes += entry.size();
			}
		}
		SpaceCraft.LOGGER.info("{} : {} copie(s) inutilisée(s) depuis {} jours supprimée(s), {} octets", LOG_LABEL, candidates.size(), days, bytes);
		return new PruneResult(candidates, true, null);
	}
}
