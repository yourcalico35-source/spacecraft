package com.spacecraft.ship.limit;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.FabricPermissions;
import com.spacecraft.core.TestHooks;
import com.spacecraft.logic.LogThrottle;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.NameAndId;
import org.jspecify.annotations.Nullable;

/**
 * Méta et exemption d'un joueur hors ligne, demandées à LuckPerms sans bloquer le serveur ({@link FabricPermissions}, requêtes
 * asynchrones bornées à {@value #TIMEOUT_MILLIS} ms chacune) ; la réponse est traitée sur le fil du serveur, où se calcule aussi
 * le repli de l'exemption (niveau « maître du jeu » d'après la liste des opérateurs). Les deux lues, elles sont notées dans
 * {@link ShipLimitCache}. Deux usages : la commande {@code /spacecraft ship limit <joueur>}, et le contrôle d'un propriétaire
 * hors ligne encore inconnu ({@link #request}), en fond, une demande à la fois par joueur. Coutures de test : méta et exemption
 * imposées, réponse différée ou en échec, délai ({@link TestHooks}).
 */
public final class RemoteLimits {
	/** Attente au plus de chaque réponse (méta, exemption). */
	public static final long TIMEOUT_MILLIS = 5_000L;
	/** Demande de fond sans réponse lisible : pas de nouvelle demande pour ce joueur avant ce délai (une minute de jeu). */
	static final long RETRY_TICKS = 1_200L;

	/** Demandes de fond, par joueur : en cours ({@link Long#MAX_VALUE}) ou en échec (tick d'une nouvelle demande permise). */
	private static final Map<UUID, Long> BACKGROUND = new HashMap<>();
	/** Échecs des demandes de fond : une ligne par minute au plus (fil du serveur). */
	private static final LogThrottle BACKGROUND_LOG = new LogThrottle(LogThrottle.MINUTE);

	private RemoteLimits() {
	}

	/**
	 * Réponse : {@code raw}, la méta ({@code null} : absente ou non lue) ; {@code rankError}, l'échec de sa lecture (délai dépassé
	 * compris) ; {@code exempt}, l'exemption (permission, sinon niveau « maître du jeu » ; faux si non lue) ; {@code bypassError},
	 * l'échec de sa lecture.
	 */
	public record Answer(@Nullable String raw, @Nullable Throwable rankError, boolean exempt, @Nullable Throwable bypassError) {
		public boolean rankUnavailable() {
			return rankError != null;
		}

		public boolean bypassUnavailable() {
			return bypassError != null;
		}

		/** Les deux ont été lues. */
		public boolean complete() {
			return rankError == null && bypassError == null;
		}

		/** Pour le journal : « méta : lue ; exemption : java.util.concurrent.TimeoutException ». */
		public String describe() {
			return "méta : " + (rankError == null ? "lue" : rankError.toString()) + " ; exemption : "
				+ (bypassError == null ? "lue" : bypassError.toString());
		}
	}

	/** Réponse à distance réglée : valeur, ou erreur (échec, délai dépassé). */
	private record Settled<T>(@Nullable T value, @Nullable Throwable error) {
	}

	/**
	 * Demande la méta et l'exemption de {@code profile}, puis appelle {@code then} sur le fil du serveur (jamais si le serveur
	 * s'est arrêté entre-temps). Réponse complète : notée dans {@link ShipLimitCache} avant {@code then}. Réponses déjà prêtes (sans
	 * LuckPerms, coutures) : tout se fait avant le retour. Fil du serveur.
	 */
	public static void lookup(MinecraftServer server, NameAndId profile, Consumer<Answer> then) {
		long timeout = TestHooks.shipLimitRemoteTimeoutMillis(TIMEOUT_MILLIS);
		CompletableFuture<Settled<Optional<String>>> meta = settle(remoteMeta(server, profile.id()), timeout);
		CompletableFuture<Settled<Optional<Boolean>>> bypass = settle(remoteBypass(server, profile.id()), timeout);
		meta.thenAcceptBoth(bypass, (rank, exemption) -> server.execute(() -> {
			if (!server.isSameThread()) {
				// Serveur arrêté : la tâche s'exécuterait dans le fil de la réponse ; rien à noter.
				return;
			}
			Optional<String> raw = rank.value() != null ? rank.value() : Optional.empty();
			Optional<Boolean> value = exemption.value() != null ? exemption.value() : Optional.empty();
			// Repli de l'exemption sur le fil du serveur : la liste des opérateurs n'est lue que d'ici.
			boolean exempt = exemption.error() == null && value.orElseGet(() -> FabricPermissions.gamemaster(server, profile));
			Answer answer = new Answer(raw.orElse(null), rank.error(), exempt, exemption.error());
			if (answer.complete()) {
				ShipLimitCache.Known known = ShipLimitCache.Known.of(ShipLimits.resolve(server, answer.raw(), profile.name()), exempt);
				ShipLimitCache.get(server).remember(profile.id(), known);
			}
			then.accept(answer);
		}));
	}

	/**
	 * Propriétaire hors ligne sans valeurs connues : demande de fond ({@link #lookup}), sauf s'il y en a déjà une en cours, ou
	 * qu'une précédente a échoué il y a moins de {@value #RETRY_TICKS} ticks. Le contrôle qui la lance applique le réglage du
	 * serveur, sauf si la réponse est déjà là ; le suivant (la base d'articulation réessaie toutes les 100 ticks) lit la valeur
	 * notée. Fil du serveur.
	 */
	static void request(MinecraftServer server, UUID player) {
		long now = server.getTickCount();
		Long next = BACKGROUND.get(player);
		if (next != null && now < next) {
			return;
		}
		BACKGROUND.put(player, Long.MAX_VALUE);
		NameAndId profile = server.services().nameToIdCache().get(player).orElseGet(() -> new NameAndId(player, player.toString()));
		lookup(server, profile, answer -> {
			if (answer.complete()) {
				BACKGROUND.remove(player);
				return;
			}
			BACKGROUND.put(player, server.getTickCount() + RETRY_TICKS);
			if (BACKGROUND_LOG.shouldLog(server.getTickCount())) {
				SpaceCraft.LOGGER.warn("Limite de vaisseaux : grade de {} (hors ligne) illisible à distance ({}) : réglage du serveur, sans "
					+ "exemption, jusqu'à une prochaine réponse (+{} semblable(s) tu(s) depuis la ligne précédente)", profile.name(),
					answer.describe(), BACKGROUND_LOG.takeSuppressed());
			}
		});
	}

	/** Oublie les demandes de fond (arrêt du serveur ; tests : {@code player} seul). */
	static void forget(@Nullable UUID player) {
		if (player == null) {
			BACKGROUND.clear();
		} else {
			BACKGROUND.remove(player);
		}
	}

	private static CompletableFuture<Optional<String>> remoteMeta(MinecraftServer server, UUID player) {
		String imposed = TestHooks.shipLimitMeta(player);
		if (imposed != null) {
			return CompletableFuture.completedFuture(Optional.of(imposed));
		}
		CompletableFuture<Optional<String>> answer = TestHooks.shipLimitRemoteMeta(player);
		return answer != null ? answer : FabricPermissions.option(server, player, ShipLimits.META_KEY);
	}

	private static CompletableFuture<Optional<Boolean>> remoteBypass(MinecraftServer server, UUID player) {
		if (TestHooks.shipLimitBypass(player)) {
			return CompletableFuture.completedFuture(Optional.of(true));
		}
		return FabricPermissions.permission(server, player, ShipLimits.BYPASS_PERMISSION);
	}

	/** Copie bornée par le délai (la réponse d'origine n'est pas touchée), qui ne finit jamais en échec : l'erreur est rendue. */
	private static <T> CompletableFuture<Settled<T>> settle(CompletableFuture<T> answer, long timeoutMillis) {
		return answer.copy().orTimeout(timeoutMillis, TimeUnit.MILLISECONDS).handle(Settled::new);
	}
}
