package com.spacecraft.api;

import com.spacecraft.ship.limit.ShipLimitSettings;
import com.spacecraft.ship.limit.ShipLimits;
import java.util.Collection;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * API serveur publique de la limite de vaisseaux par joueur (2026-12-09), pour un mod qui garde des vaisseaux hors du monde, comme
 * un hangar : ces vaisseaux comptent dans la limite de leur propriétaire. Un mod serveur la compile contre le jar de SpaceCraft
 * ({@code compileOnly}) et la sonde au démarrage du serveur par {@code version() >= 1}.
 *
 * <p><b>La règle.</b> Un joueur ne peut plus créer volontairement un nouveau vaisseau ou une nouvelle base à lui (assemblage,
 * détachement d'une sous-grille, bloc posé à part) s'il en possède déjà autant que sa limite : la méta LuckPerms
 * {@value #META_KEY} de son grade, sinon le réglage {@value #DEFAULT_LIMIT_SETTING} de {@code /spacecraft config} ; 0 : pas de
 * limite (le défaut). Les têtes de rotor, de charnière et de piston comptent avec le vaisseau ou la base qui les porte, et passer de
 * l'un à l'autre ne change pas le compte. Un vaisseau ou une base d'un seul bloc ne compte pas, sauf s'il porte une telle tête ; à la
 * limite, lui ajouter un deuxième bloc ou sa première tête est refusé. Un vaisseau déclaré par un mod compte toujours, sa taille
 * n'étant pas connue ici. La
 * permission {@value #BYPASS_PERMISSION} exempte (à défaut, les opérateurs). Rien n'est jamais supprimé ni refusé d'autre :
 * rangement, sortie, scission, fusion, transition, chargement passent toujours.
 *
 * <p><b>Stabilité.</b> Rien n'est retiré ni changé sans augmenter {@link #VERSION} ; une version suivante peut seulement ajouter
 * des méthodes ou des constantes.
 *
 * <p><b>Fil.</b> {@link #version} et {@link #setExternalShips} se font depuis n'importe quel fil.
 */
public final class ShipLimitApi {
	/** Version de l'API ; 1 : vaisseaux déclarés hors du monde. */
	public static final int VERSION = 1;
	/** Méta LuckPerms de la limite d'un grade ou d'un joueur (entier ≥ 0 ; 0 : pas de limite). */
	public static final String META_KEY = ShipLimits.META_KEY;
	/** Permission d'exemption de la limite (à défaut de valeur : niveau « maître du jeu »). */
	public static final String BYPASS_PERMISSION = ShipLimits.BYPASS_PERMISSION;
	/** Réglage {@code /spacecraft config} de la limite quand le grade n'en fixe pas (0 : pas de limite). */
	public static final String DEFAULT_LIMIT_SETTING = ShipLimitSettings.DEFAULT_LIMIT_NAME;

	private ShipLimitApi() {
	}

	public static int version() {
		return VERSION;
	}

	/**
	 * Déclare les vaisseaux que le mod {@code modId} garde hors du monde : {@code ships} rend, pour l'UUID d'un joueur, les UUID de
	 * ses vaisseaux rangés. Un nouvel appel pour le même mod remplace le précédent ; {@code ships == null} retire la déclaration (à
	 * l'arrêt du serveur). {@code label} nomme ces vaisseaux dans le détail du message de refus et de {@code /spacecraft ship limit}
	 * (« au hangar ») ; {@code null} : « rangés ».
	 *
	 * <ul>
	 *   <li>Le fournisseur est appelé sur le fil du serveur, pendant un assemblage par un joueur limité ou la commande : il doit
	 *       répondre vite, depuis un index en mémoire, sans disque ni attente.</li>
	 *   <li>Il liste les vaisseaux hors du monde. La déduplication ne se fait que contre ce qui est déjà compté pour <em>ce même
	 *       propriétaire</em> : un UUID qui est aussi l'un de ses vaisseaux comptés dans le monde (chargé, ou noté au registre à son
	 *       nom) ne compte qu'une fois (état transitoire d'un rangement ou d'une sortie), comme un UUID qu'un autre mod a déjà cité
	 *       pour lui (le premier déclaré le compte). Un UUID présent dans le monde mais non compté pour lui (vaisseau d'un autre
	 *       joueur, sous-grille) compte.</li>
	 *   <li>Une exception ou {@code null} compte pour 0 (l'assemblage n'est pas refusé à cause d'elle) ; une ligne limitée va au
	 *       journal.</li>
	 * </ul>
	 */
	public static void setExternalShips(String modId, @Nullable Component label, @Nullable Function<UUID, ? extends Collection<UUID>> ships) {
		ShipLimits.setExternal(Objects.requireNonNull(modId, "modId"), label, ships);
	}
}
