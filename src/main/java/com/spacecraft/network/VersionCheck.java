package com.spacecraft.network;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Contrôle de version entre client et serveur, partie pure (sans Minecraft, testée en JUnit) : règle de comparaison, validation
 * des annonces reçues, textes de repli des messages et délai de réponse. Le réseau est dans {@link ServerVersionCheck} (serveur)
 * et {@code ClientVersionCheck} (client) ; l'empreinte locale dans {@link LocalVersion}. Voir docs/ARCHITECTURE.md §5.
 *
 * <p>Deux notions distinctes :
 * <ul>
 *   <li>l'<b>empreinte de compatibilité</b> ({@link CompatibilityFingerprint}), calculée à l'exécution, décide : deux jeux
 *       d'empreintes différentes ne peuvent pas jouer ensemble ;</li>
 *   <li>l'<b>identité du build</b> (version du mod et commit, {@link #buildIdentity}) ne sert qu'à l'affichage : deux builds
 *       différents de même empreinte jouent ensemble, avec un avertissement.</li>
 * </ul>
 */
public final class VersionCheck {
	/**
	 * Version du protocole réseau du mod, mêlée à l'empreinte de compatibilité.
	 *
	 * <p><b>À augmenter à la main quand le format de tout ce qui passe le réseau change sans que son id change</b> : codec d'un
	 * paquet ({@code StreamCodec} d'un payload), d'un attachement synchronisé ({@code syncWith}), d'un composant de données
	 * synchronisé ({@code networkSynchronized}), des données d'ouverture d'un menu étendu ({@code ExtendedMenuType}), d'une
	 * recette, ou contenu lu par le client d'une étiquette de mise à jour de block entity ({@code getUpdateTag}) ou des données
	 * synchronisées d'une entité, nombre ou sens des données d'un menu ({@code ContainerData}) : champ ajouté, retiré ou
	 * réordonné, type, borne ou sens d'un champ changés, paquet découpé autrement, attachement ou composant qui se met à être
	 * synchronisé. Le reste change l'empreinte de lui-même : paquet ajouté ou retiré, bloc, propriété ou valeur d'état ajoutés,
	 * entrée de registre ajoutée ou retirée (composants, menus et sérialiseurs de recettes compris), attachement synchronisé ajouté
	 * ou retiré de {@code ModAttachments#SYNCED}.
	 *
	 * <p>Le format du paquet de ce contrôle ({@code VersionCheckPayload} : deux chaînes, {@value #FINGERPRINT_LENGTH} et
	 * {@value #MAX_BUILD_LENGTH} caractères au plus) est figé : un jeu d'une autre version doit toujours pouvoir le lire.
	 *
	 * <p>4 (2026-12-16, projectiles vanilla contre les coques) : drapeau {@code STUCK} d'{@code EntityShipAttachPayload} (flèche
	 * plantée : {@code feet}, {@code yaw} et {@code pitch} changent de sens), même codec ; un client 3 placerait la flèche comme un
	 * objet embarqué, mal orientée.
	 *
	 * <p>5 (2026-12-20, commande à distance, lots 4, 5 et 6) : bit {@code AUTOPILOT} (1 << 3) de l'octet {@code wheelFlags} de
	 * {@code ShipPosePayload} (pilote automatique engagé : le client suspend sa prédiction ; un client 4 l'ignorerait et prédirait
	 * contre le serveur) ; distance du drone ({@code float}) après la portée dans {@code RemoteViewPayload} START et UPDATE (revue du
	 * lot 4 ; un client 4 lirait mal la suite du paquet) ; lot 6 : vue de caméra ({@code CameraViewRequestPayload} et
	 * {@code CameraViewPayload}, nouveaux : ils changent l'empreinte, un client 4 ne les connaît pas) ; lot 6B : caméras liées par
	 * antenne ({@code CameraListPayload} nouveau, opération {@code JOIN} et liaison de {@code CameraViewPayload} : paquets du même
	 * protocole, jamais publiés sans elles, l'empreinte suffit) ; limite de puissance des propulseurs (2026-12-22) : liste des
	 * propulseurs bridés à la fin de {@code ShipThrusterMutesPayload} et limite à la fin de chaque ligne du terminal
	 * ({@code TerminalEntry}) ; un client 4 lirait mal les lignes suivantes ; troisième
	 * donnée du menu du trieur (demandes des assembleurs, 2026-12-23).
	 *
	 * <p>6 (2026-12-23, peinture) : peinture de chaque section de vaisseau et de plan ({@code ShipSection#write} :
	 * {@code ShipContentsPayload}, plans), peintures dans {@code ShipBlockDeltaPayload} et {@code GhostShipDeltaPayload} ; un client 5
	 * lirait mal la suite de ces paquets.
	 *
	 * <p>7 (0.4.0) : {@code SeatToolbarPayload} porte plusieurs barres numérotées et l'indice « rassis d'office »,
	 * {@code ToolbarTriggerPayload} la barre avant l'emplacement, l'en-tête du terminal ({@code TerminalHeader}) les six barres du poste,
	 * et {@code ShipGravityFieldsPayload} l'angle de la gravité ; un client 6 lirait mal ces formats. Le bit de vol de {@code SuitStatus}
	 * et le quinzième casque n'y sont pour rien : ils tiennent dans les octets d'avant.
	 */
	public static final int PROTOCOL_VERSION = 7;

	/** Longueur d'une empreinte : SHA-256 en hexadécimal minuscule. */
	public static final int FINGERPRINT_LENGTH = 64;
	/** Longueur maximale d'une identité de build reçue (au-delà, refusée au décodage). */
	public static final int MAX_BUILD_LENGTH = 64;
	/** Caractères d'empreinte montrés dans les messages et le journal. */
	public static final int SHORT_FINGERPRINT = 12;
	/** Commit inconnu (build sans git, ou ressource non remplie). */
	public static final String UNKNOWN_COMMIT = "unknown";
	/**
	 * Commit écrit au build (build.gradle) : hash court, suivi pour un arbre modifié de {@code +dirty.} et des 8 premiers chiffres
	 * d'un hash de ses modifications ({@code +dirty} seul si ce hash n'a pas pu être calculé).
	 */
	public static final String COMMIT_FORMAT = "[0-9a-f]{4,40}(\\+dirty(\\.[0-9a-f]{8})?)?";
	/**
	 * Délai de réponse du client, en millisecondes. Vanilla ne borne pas la phase de configuration pour un client qui répond aux
	 * keep-alive (il ne coupe qu'au bout de 15 s sans keep-alive), Fabric non plus : ce délai est donc propre au contrôle.
	 */
	public static final long TIMEOUT_MILLIS = 15_000L;

	// --- Messages : clés (ModLanguageProvider) et textes anglais de repli, complets ---------------------------------
	// Le client peut ne pas avoir ces clés (autre version, ou sans le mod) : le texte de repli s'affiche alors tel quel.

	/** Déconnexion : empreintes différentes ; arguments : build du serveur, build du client. */
	public static final String KEY_INCOMPATIBLE = "disconnect.spacecraft.version.incompatible";
	public static final String EN_INCOMPATIBLE = "Incompatible SpaceCraft version: server %s, you %s. Install the same jar as the server.";
	/** Déconnexion : client sans le contrôle (ancien SpaceCraft, ou sans le mod) ; argument : build du serveur. */
	public static final String KEY_REQUIRED = "disconnect.spacecraft.version.required";
	public static final String EN_REQUIRED = "This server requires SpaceCraft %s. Install the same jar as the server.";
	/** Déconnexion : pas de réponse dans le délai ; argument : build du serveur. */
	public static final String KEY_TIMEOUT = "disconnect.spacecraft.version.timeout";
	public static final String EN_TIMEOUT = "No answer to the SpaceCraft version check (server %s). Install the same jar as the server.";
	/** Chat, après l'entrée en jeu : builds différents mais compatibles ; arguments : build du serveur, build du client. */
	public static final String KEY_BUILD_DIFFERS = "message.spacecraft.version.build_differs";
	public static final String EN_BUILD_DIFFERS = "SpaceCraft versions differ but are compatible: server %s, you %s. "
		+ "Update to the server's jar to avoid surprises.";

	private VersionCheck() {
	}

	/** Issue de la comparaison des annonces du serveur et du client. */
	public enum Verdict {
		/** Même empreinte, même build : connexion sans message. */
		COMPATIBLE,
		/** Même empreinte, builds différents : connexion, avertissement dans le chat et le journal. */
		BUILD_DIFFERS,
		/** Empreintes différentes, ou annonce du client invalide : déconnexion. */
		INCOMPATIBLE
	}

	/**
	 * Annonce validée d'un côté : empreinte ({@value #FINGERPRINT_LENGTH} chiffres hexadécimaux minuscules) et identité du build
	 * ({@value #MAX_BUILD_LENGTH} caractères au plus). Le build reste du texte brut : on ne l'affiche qu'après {@link #displayBuild}.
	 */
	public record Announcement(String fingerprint, String build) {
		public Announcement {
			if (!validFingerprint(fingerprint)) {
				throw new IllegalArgumentException("empreinte invalide : " + displayFingerprint(fingerprint));
			}
			if (build.length() > MAX_BUILD_LENGTH) {
				throw new IllegalArgumentException("identité de build trop longue : " + build.length() + " caractères");
			}
		}

		/** Annonce reçue (non fiable) : null si l'empreinte n'en est pas une ou si le build est trop long. Rien n'est interprété. */
		public static @Nullable Announcement parse(@Nullable String fingerprint, @Nullable String build) {
			if (fingerprint == null || build == null || !validFingerprint(fingerprint) || build.length() > MAX_BUILD_LENGTH) {
				return null;
			}
			return new Announcement(fingerprint, build);
		}
	}

	/** Compare l'annonce du serveur et celle, déjà validée, du client (null : invalide, donc incompatible). */
	public static Verdict compare(Announcement server, @Nullable Announcement client) {
		if (client == null || !client.fingerprint().equals(server.fingerprint())) {
			return Verdict.INCOMPATIBLE;
		}
		return client.build().equals(server.build()) ? Verdict.COMPATIBLE : Verdict.BUILD_DIFFERS;
	}

	/** Vrai pour une empreinte bien formée : exactement {@value #FINGERPRINT_LENGTH} chiffres hexadécimaux minuscules. */
	public static boolean validFingerprint(@Nullable String fingerprint) {
		if (fingerprint == null || fingerprint.length() != FINGERPRINT_LENGTH) {
			return false;
		}
		for (int i = 0; i < fingerprint.length(); i++) {
			char c = fingerprint.charAt(i);
			if ((c < '0' || c > '9') && (c < 'a' || c > 'f')) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Identité du build pour l'affichage : {@code version (commit)}, par exemple {@code 0.1.0 (37fe7af3)} ou
	 * {@code 0.1.0 (37fe7af3+dirty.5c0f19ab)}. Un commit absent ou hors de {@link #COMMIT_FORMAT} (ressource non remplie :
	 * {@code ${commit}}) devient {@value #UNKNOWN_COMMIT}. Tronquée à {@value #MAX_BUILD_LENGTH} caractères.
	 */
	public static String buildIdentity(String version, @Nullable String commit) {
		String safeCommit = commit != null && commit.matches(COMMIT_FORMAT) ? commit : UNKNOWN_COMMIT;
		String identity = displayBuild(version) + " (" + safeCommit + ")";
		return identity.length() <= MAX_BUILD_LENGTH ? identity : identity.substring(0, MAX_BUILD_LENGTH);
	}

	/**
	 * Vrai si l'identité {@code build} ({@link #buildIdentity}) ne peut pas désigner deux jars différents : commit connu, et modifications
	 * de l'arbre résumées s'il y en a. Faux sans git ({@value #UNKNOWN_COMMIT}) et pour {@code +dirty} seul : rien de ce qui dépend du
	 * code du mod ne doit alors être gardé d'un lancement à l'autre sous cette identité.
	 */
	public static boolean identifiesJar(String build) {
		return build.matches(".+ \\(" + COMMIT_FORMAT + "\\)") && !build.endsWith("+dirty)");
	}

	/**
	 * Identité de build reçue, rendue sûre à afficher et à journaliser : seuls les lettres et chiffres ASCII, l'espace et
	 * {@code . + - _ ( ) #} sont gardés, les autres caractères (codes de mise en forme {@code §}, fins de ligne, contrôles)
	 * deviennent {@code ?} ; tronquée à {@value #MAX_BUILD_LENGTH} caractères ; vide : {@code ?}.
	 */
	public static String displayBuild(@Nullable String build) {
		if (build == null || build.isEmpty()) {
			return "?";
		}
		int length = Math.min(build.length(), MAX_BUILD_LENGTH);
		StringBuilder safe = new StringBuilder(length);
		for (int i = 0; i < length; i++) {
			char c = build.charAt(i);
			boolean allowed = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || " .+-_()#".indexOf(c) >= 0;
			safe.append(allowed ? c : '?');
		}
		return safe.toString();
	}

	/** Début d'une empreinte pour l'affichage ; {@code ?} si elle est mal formée. */
	public static String shortFingerprint(@Nullable String fingerprint) {
		return validFingerprint(fingerprint) ? fingerprint.substring(0, SHORT_FINGERPRINT) : "?";
	}

	/** Empreinte reçue pour le journal : entière si bien formée, sinon marquée invalide (début rendu sûr). */
	public static String displayFingerprint(@Nullable String fingerprint) {
		if (validFingerprint(fingerprint)) {
			return fingerprint;
		}
		return "invalide (" + displayBuild(fingerprint == null ? null : fingerprint.substring(0, Math.min(fingerprint.length(), 16))) + ")";
	}

	/**
	 * Builds du serveur et du client tels que montrés au joueur ({@code [serveur, client]}). Deux builds identiques d'empreintes
	 * différentes (builds sans git, {@code unknown}) reçoivent le début de leur empreinte, pour se distinguer.
	 */
	public static String[] describeBuilds(Announcement server, @Nullable String clientFingerprint, @Nullable String clientBuild) {
		String serverShown = displayBuild(server.build());
		String clientShown = displayBuild(clientBuild);
		if (serverShown.equals(clientShown) && !server.fingerprint().equals(clientFingerprint)) {
			serverShown += " #" + shortFingerprint(server.fingerprint());
			clientShown += " #" + shortFingerprint(clientFingerprint);
		}
		return new String[] {serverShown, clientShown};
	}

	/** Vrai quand le délai {@code timeoutMillis} est écoulé depuis {@code startNanos} ({@link System#nanoTime}). */
	public static boolean expired(long startNanos, long nowNanos, long timeoutMillis) {
		return nowNanos - startNanos >= timeoutMillis * 1_000_000L;
	}

	/** Délai lisible pour le journal ({@code 15 s}). */
	public static String seconds(long millis) {
		return String.format(Locale.ROOT, "%.1f s", millis / 1000.0);
	}
}
