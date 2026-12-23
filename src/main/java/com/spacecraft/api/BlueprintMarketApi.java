package com.spacecraft.api;

import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintPreviewService;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.BlueprintResolver;
import com.spacecraft.blueprint.ProtectedBlueprints;
import com.spacecraft.registry.ModItems;
import java.util.Collection;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * API serveur publique des plans écrits pour d'autres mods, pensée pour un hôtel des ventes (P9_DESIGN §9.9). Un mod serveur la
 * compile contre le jar de SpaceCraft ({@code compileOnly}) et la sonde au démarrage du serveur par {@code version() >= 1}.
 *
 * <p><b>Stabilité.</b> Rien n'est retiré ni changé sans augmenter {@link #VERSION} ; une version suivante peut seulement ajouter
 * des méthodes, ou des valeurs à la fin des énumérations (un {@code switch} de l'appelant garde donc une branche par défaut).
 *
 * <p><b>Fil.</b> Les méthodes qui reçoivent un serveur ou un joueur se font sur le fil du serveur ; sinon
 * {@link IllegalStateException}. {@link #version}, {@link #plan} et {@link #setPinnedSource} se font depuis n'importe quel fil.
 *
 * <p><b>Objets inattendus.</b> Aucune méthode ne lève pour un objet qui n'est pas un plan, un plan vierge, une pile vide ou un plan
 * introuvable : elle répond par un statut. Seuls un serveur, un joueur ou un créateur {@code null} sont des erreurs de l'appelant
 * ({@link NullPointerException}).
 *
 * <p><b>Copie protégée.</b> Un plan mis en vente est figé dans un dépôt à part ({@code <monde>/data/spacecraft/protected_blueprints/}),
 * sous un identifiant dérivé de sa source : ni la purge des envois du vendeur, ni son départ, ni la retouche du fichier de la
 * bibliothèque ne changent ce que l'acheteur reçoit. Le dépôt est borné par des plafonds ; il ne retire jamais rien de lui-même, et
 * seule la commande d'administration {@code /spacecraft blueprint protected prune} supprime des copies (jamais celles qu'une liste
 * d'épinglage cite, {@link #setPinnedSource}).
 */
public final class BlueprintMarketApi {
	/** Version de l'API ; 1 : protection, contrôle, épinglage, aperçu 3D. */
	public static final int VERSION = 1;

	private BlueprintMarketApi() {
	}

	/**
	 * Plan visé par un objet de plan écrit, lu dans son composant {@code spacecraft:blueprint} (sans disque) : identifiant, nom et
	 * nombre de blocs au moment de l'écriture de l'objet.
	 */
	public record PlanRef(UUID id, String name, int blocks) {
	}

	/** Réponse de {@link #check}. */
	public enum Check {
		/** Plan trouvé sur le serveur et utilisable (un projecteur peut le charger). */
		OK,
		/** Pas un objet de plan, ou plan vierge. */
		NOT_A_BLUEPRINT,
		/** Aucun dépôt du serveur ne connaît ce plan, ou son fichier est illisible. */
		NOT_FOUND,
		/** Plan plus grand que les réglages du serveur (blocs ou sections). */
		UNUSABLE
	}

	/** Motif d'un refus de {@link #protect}. */
	public enum Refusal {
		/** Pas un objet de plan, ou plan vierge. */
		NOT_A_BLUEPRINT,
		/** Plan source introuvable ou illisible (dépôt des envois, bibliothèque). */
		NOT_FOUND,
		/** Plan source trop grand pour les réglages du serveur, ou pour la taille d'une copie. */
		UNUSABLE,
		/** Plafond du dépôt des copies du monde atteint. */
		STORE_FULL,
		/** Plafond de copies ou d'octets du créateur atteint. */
		CREATOR_LIMIT,
		/** Écriture de la copie impossible. */
		IO_ERROR
	}

	/** Réponse de {@link #protect}. */
	public sealed interface Protection permits Protection.Done, Protection.Refused {
		/**
		 * Plan protégé. {@code stack} : COPIE de l'objet reçu (même nombre, mêmes autres composants) dont la référence vise la copie
		 * protégée ; {@code source} : plan d'origine ; {@code copy} : copie protégée (égale à {@code source} si l'objet visait déjà une
		 * copie) ; {@code created} : le fichier de la copie a été écrit par cet appel.
		 */
		record Done(ItemStack stack, PlanRef source, PlanRef copy, boolean created) implements Protection {
		}

		/** Plan non protégé ; l'objet reçu n'a pas changé. */
		record Refused(Refusal reason) implements Protection {
		}
	}

	/** Réponse de {@link #showPreview}. */
	public enum Preview {
		/** Aperçu envoyé au client (contenu, ou statut d'indisponibilité affiché dans le panneau). */
		SHOWN,
		/** La case ne porte pas un plan écrit. */
		NOT_A_BLUEPRINT,
		/** Le joueur n'a pas de conteneur ouvert (seulement son inventaire), ou la case sort du conteneur. */
		NO_MENU,
		/** Le client du joueur ne connaît pas le canal de l'aperçu : rien n'est envoyé, inutile d'insister. */
		NO_CHANNEL,
		/** Trop de demandes d'aperçu pour ce joueur dans la même seconde : rien n'est envoyé. */
		RATE_LIMITED
	}

	/** Version de l'API ({@link #VERSION}). */
	public static int version() {
		return VERSION;
	}

	/** Plan visé par {@code stack} ; vide si ce n'est pas un objet de plan de SpaceCraft, ou si c'est un plan vierge. */
	public static Optional<PlanRef> plan(@Nullable ItemStack stack) {
		if (stack == null || stack.isEmpty() || !stack.is(ModItems.BLUEPRINT)) {
			return Optional.empty();
		}
		BlueprintRef ref = BlueprintItem.ref(stack);
		return ref == null ? Optional.empty() : Optional.of(new PlanRef(ref.id(), ref.name(), ref.blocks()));
	}

	/**
	 * Le plan visé par {@code stack} existe sur le serveur et un projecteur peut le charger. Lit le plan au besoin (caches des
	 * dépôts) et met à jour son dernier usage.
	 */
	public static Check check(MinecraftServer server, @Nullable ItemStack stack) {
		requireServerThread(server);
		Optional<PlanRef> plan = plan(stack);
		if (plan.isEmpty()) {
			return Check.NOT_A_BLUEPRINT;
		}
		return BlueprintResolver.resolve(server, plan.get().id())
			.map(data -> BlueprintResolver.usable(data) ? Check.OK : Check.UNUSABLE)
			.orElse(Check.NOT_FOUND);
	}

	/** {@code stack} vise une copie protégée connue du dépôt des copies (index seul, sans lecture du plan). */
	public static boolean isProtected(MinecraftServer server, @Nullable ItemStack stack) {
		requireServerThread(server);
		Optional<PlanRef> plan = plan(stack);
		return plan.isPresent() && ProtectedBlueprints.store(server).contains(plan.get().id());
	}

	/**
	 * Protège le plan visé par {@code stack} pour une mise en vente ; {@code stack} n'est <b>jamais</b> modifié.
	 * <ol>
	 *   <li>Plan vierge ou objet qui n'est pas un plan : {@code Refused(NOT_A_BLUEPRINT)}.</li>
	 *   <li>L'objet vise déjà une copie protégée lisible (revente par un acheteur, migration répétée) : {@code Done(stack.copy(),
	 *       ref, ref, false)}, dernier usage de la copie rafraîchi.</li>
	 *   <li>La copie d'une source est unique : déjà là, elle sert (son dernier usage est rafraîchi, {@code created} est faux),
	 *       même si la source a disparu depuis ; {@code source} est alors la référence que cite l'objet.</li>
	 *   <li>Sinon la source est cherchée dans le dépôt des envois puis dans la bibliothèque : absente ou illisible,
	 *       {@code NOT_FOUND} ; trop grande, {@code UNUSABLE}.</li>
	 *   <li>Sinon elle est écrite au nom de {@code creator} (le vendeur de la première mise en vente) ; plafonds : créateur
	 *       {@code CREATOR_LIMIT}, monde {@code STORE_FULL} (une ligne WARN prévient l'admin) ; écriture impossible
	 *       {@code IO_ERROR}. Rien n'est jamais retiré pour faire de la place.</li>
	 * </ol>
	 * L'objet rendu est une copie de {@code stack} dont la référence vise la copie protégée.
	 */
	public static Protection protect(MinecraftServer server, @Nullable ItemStack stack, UUID creator) {
		requireServerThread(server);
		Objects.requireNonNull(creator, "creator");
		return ProtectedBlueprints.protect(server, stack, creator);
	}

	/**
	 * Déclare les copies protégées que le mod {@code modId} référence encore (annonces en cours, objets en attente de retrait) :
	 * {@code /spacecraft blueprint protected prune} ne les supprime jamais. Le fournisseur est appelé à chaque nettoyage, sur le fil
	 * du serveur ; s'il lève ou rend {@code null}, le nettoyage s'arrête sans rien supprimer. {@code pinned == null} retire la
	 * déclaration du mod. Un nouvel appel pour le même mod remplace le précédent.
	 */
	public static void setPinnedSource(String modId, @Nullable Supplier<? extends Collection<UUID>> pinned) {
		ProtectedBlueprints.setPinnedSource(Objects.requireNonNull(modId, "modId"), pinned);
	}

	/**
	 * Affiche au joueur l'aperçu 3D du plan posé dans la case {@code slot} de son conteneur ouvert ({@code player.containerMenu},
	 * index dans {@code slots}), dans un panneau à droite de la fenêtre. Le panneau suit ce conteneur : il disparaît à sa
	 * fermeture, ou par {@link #hidePreview}. Le contenu envoyé au client est toujours celui d'un plan posé dans une case du menu
	 * ouvert ; le client ne peut rien demander de lui-même.
	 *
	 * <p>Contrôles, dans l'ordre : conteneur ouvert et case valide ({@link Preview#NO_MENU}), plan écrit dans la case
	 * ({@link Preview#NOT_A_BLUEPRINT}), client qui connaît l'aperçu ({@link Preview#NO_CHANNEL}), au plus 4 demandes par seconde
	 * et par joueur ({@link Preview#RATE_LIMITED}) ; ces refus n'envoient rien. Ensuite l'aperçu part ({@link Preview#SHOWN}) : le
	 * panneau montre la maquette, ou « introuvable », « trop grand », « réessayez dans un instant » (débit d'octets du joueur).
	 * Chaque appel renvoie tout le plan, sans déduplication, et compte dans le débit d'octets du joueur (2 Mio, regagnés à
	 * 32 Kio par tick) ; une fois ce débit épuisé, le panneau garde la maquette d'un plan que le client a déjà reçu (il garde les
	 * 8 derniers), sinon il affiche « réessayez dans un instant ».
	 */
	public static Preview showPreview(ServerPlayer player, int slot) {
		requireServerThread(player);
		return BlueprintPreviewService.show(player, slot);
	}

	/** Retire l'aperçu du conteneur ouvert du joueur, s'il y en a un (sans effet sinon). */
	public static void hidePreview(ServerPlayer player) {
		requireServerThread(player);
		BlueprintPreviewService.hide(player);
	}

	private static void requireServerThread(MinecraftServer server) {
		if (!Objects.requireNonNull(server, "server").isSameThread()) {
			throw new IllegalStateException("BlueprintMarketApi : appel hors du fil du serveur");
		}
	}

	private static void requireServerThread(ServerPlayer player) {
		requireServerThread(Objects.requireNonNull(player, "player").level().getServer());
	}
}
