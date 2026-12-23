package com.spacecraft.ship;

import com.spacecraft.config.IntSetting;
import java.util.List;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Réglages des vaisseaux. Valeurs par défaut en attendant le fichier de configuration
 * ({@code SpaceCraftConfig}), qui les remplira au démarrage.
 *
 * <p>Tailles réglables par {@code /spacecraft config} ({@link #SIZE_SETTINGS}, famille « vaisseaux » de
 * {@link com.spacecraft.config.ServerSettings}) : {@link #MAX_ASSEMBLY_BLOCKS} et {@link #MAX_BLOCKS}. Baisser l'une ou l'autre ne
 * touche aucun vaisseau existant : rien n'est supprimé, coupé ni gelé ; seules les nouvelles opérations sont refusées (assemblage,
 * fusion, pose d'un bloc, outil de construction, soudure d'une projection), avec un message qui donne la limite. La scission n'est
 * jamais concernée. Ne lit jamais {@code ServerSettings} (ordre d'initialisation : c'est lui qui lit cette classe).
 */
public final class ShipSettings {
	/**
	 * Plafond absolu de {@link #MAX_ASSEMBLY_BLOCKS} : l'assemblage parcourt et retire en un seul tick tout ce qui est relié au bloc
	 * visé, structures du monde comprises (puits de mine, manoirs, cités anciennes), sans pouvoir s'étaler sur plusieurs ticks
	 * (transaction de l'assembleur). Mesure du 2026-12-09 ({@code ShipPerfGameTests#assemblyCeilingCost}, cube plein de 32 × 32 × 32
	 * blocs d'armure légère, serveur de GameTest seul) : assemblage 338 ms à froid et 86 ms ensuite, désassemblage 200 ms puis 72 ms,
	 * contenu réseau complet de 16 Kio. Sous la seconde : le plafond reste à 32 768 (16 384 sinon).
	 */
	public static final int ASSEMBLY_CEILING = 32_768;
	/**
	 * Nombre maximal de blocs d'un vaisseau assemblé (1 à {@link #ASSEMBLY_CEILING}), borné aussi par {@link #MAX_BLOCKS}
	 * ({@link #assemblyLimit}).
	 */
	public static final IntSetting MAX_ASSEMBLY_BLOCKS = new IntSetting("ships.max_assembly_blocks", 4096, 1, ASSEMBLY_CEILING,
		"config.spacecraft.ships.max_assembly_blocks");
	/**
	 * Nombre maximal de blocs d'une entité vaisseau, fusions et constructions comprises (P8 : P8_DESIGN §13) ; 0 : pas de limite.
	 * Sous-grilles, têtes d'articulation et vaisseaux amarrés comptent chacun à part. Au-delà de la taille d'un vaisseau existant, il
	 * reste tel quel (meulage, soudure d'un squelette, scission permis) mais ne grandit plus. Les rideaux des volets de hangar le
	 * dépassent, de 12 cases au plus par volet, à la fermeture (dépassement borné, accepté). La sauvegarde ne fixe pas de borne plus
	 * basse ; le réseau envoie un contenu complet jusqu'à 256 Mio ({@code ShipContentsPayload#MAX_SIZE}) : un vaisseau compact d'un
	 * million de blocs en fait quelques Mio, mais un vaisseau épars d'un seul tenant (quelques blocs par section de 16³, environ 2 Kio
	 * chacune) atteint 256 Mio vers 600 000 blocs ; au-delà, son contenu n'est pas envoyé (journalisé une fois,
	 * {@code ShipContentsSync}) et les joueurs ne le voient pas. Sinon seul le coût grandit avec la taille.
	 */
	public static final IntSetting MAX_BLOCKS = new IntSetting("ships.max_blocks", 16384, 0, 1_000_000, "config.spacecraft.ships.max_blocks");
	/** Réglages de taille des vaisseaux, dans l'ordre d'affichage de {@code /spacecraft config}. */
	public static final List<IntSetting> SIZE_SETTINGS = List.of(MAX_ASSEMBLY_BLOCKS, MAX_BLOCKS);
	/** Masse d'un bloc sans entrée dans {@code BlockMass} (blocs vanilla), en kg. Lue une seule fois, au premier calcul de masse. */
	public static double defaultBlockMass = 1000.0;
	/** Vitesse linéaire maximale (m/s), comme dans Space Engineers. */
	public static double maxLinearSpeed = 100.0;
	/** Vitesse angulaire maximale (rad/s). */
	public static double maxAngularSpeed = Math.PI;
	/** Amortissement linéaire et angulaire (1/s) ; nul tant qu'il n'y a ni propulseurs ni gyroscopes. */
	public static double linearDamping = 0.0;
	public static double angularDamping = 0.0;
	/** Sommeil : en dessous de ces vitesses pendant {@link #sleepTicks} ticks, la physique n'est plus calculée. */
	public static double sleepLinearSpeed = 0.01;
	public static double sleepAngularSpeed = 0.001;
	public static int sleepTicks = 20;
	/** Désassemblage : vitesses maximales tolérées (le vaisseau doit être « quasi arrêté »). */
	public static double disassemblyMaxLinearSpeed = 0.5;
	public static double disassemblyMaxAngularSpeed = 0.05;

	/** Gravité naturelle appliquée aux vaisseaux (les collisions avec le monde les posent au sol). */
	public static boolean gravityEnabled = true;
	/** Garage automatique : patin au contact et vitesses sous ces seuils pendant {@link #parkTicks} ticks. */
	public static double parkMaxLinearSpeed = 0.1;
	public static double parkMaxAngularSpeed = 0.05;
	public static int parkTicks = 5;
	/** Overworld : gravité pleine jusqu'à cette altitude, nulle à l'altitude d'orbite. */
	public static double gravityFullUntilY = 320.0;
	public static double orbitAltitudeY = 1200.0;
	/** Overworld : atmosphère pleine jusqu'à cette altitude, nulle au-delà de la seconde. */
	public static double atmosphereFullUntilY = 200.0;
	public static double atmosphereZeroY = 1000.0;

	/**
	 * Vaisseau inoccupé (ni joueur assis ni joueur attaché) : ses chunks restent retenus au plus ce nombre de ticks après
	 * la dernière activité (départ du dernier occupant, réveil, vitesse imposée, déplacement). Au-delà, il ne retient plus
	 * rien et vanilla le fige avec son chunk hors de portée des joueurs : un vaisseau lâché ne génère pas de terrain sans fin.
	 */
	public static int unoccupiedTicketTicks = 200;
	/**
	 * Vaisseau inoccupé gelé depuis ce nombre de ticks alors que sa zone dépasse ce que le ticket plafonné peut charger
	 * ({@link #maxTicketRadius}) : il rend ses chunks (il ne se dégèlerait pas).
	 */
	public static int frozenTicketReleaseTicks = 100;
	/** Rayon maximal (chunks) de la zone chargée autour d'un vaisseau. */
	public static int maxTicketRadius = 8;

	/**
	 * Règle de protection des vaisseaux par leur propriétaire ({@link ShipOwnership}) et de l'accès au contenu des biens
	 * possédés ({@code AccessRules}, docs/OWNERSHIP.md) ; jamais contre la destruction.
	 */
	public enum Protection {
		/** Active en multijoueur (serveur dédié ou partie ouverte au réseau local), inactive en solo. */
		AUTO,
		/** Toujours active. */
		ON,
		/** Jamais : tout joueur qui peut construire peut meuler, casser, poser et désassembler. */
		OFF
	}

	/**
	 * Protection des vaisseaux : seuls le propriétaire (le joueur qui l'a assemblé), ses coéquipiers (équipe vanilla) et
	 * les opérateurs peuvent meuler, casser, poser des blocs ou désassembler ; les mods de protection (claims) s'appliquent
	 * en plus, à la position monde des blocs de vaisseau, quel que soit ce réglage.
	 */
	public static Protection shipProtection = Protection.AUTO;

	// --- Interactions entre grilles (P8 : P8_DESIGN §13 ; posés au lot 0, lus par les lots A à E) ---------------------

	// Taille maximale d'un vaisseau, fusions et constructions comprises : réglage MAX_BLOCKS, en tête de classe.

	/** Scission : cases visitées au plus par une vérification de connexité, au-delà étiquetage complet au tick suivant. */
	public static int splitScanBudget = 65536;
	/** Scission : au-delà de ce nombre de voisins d'un retrait, étiquetage complet (choc, foreuse). */
	public static int splitSeedLimit = 64;
	/**
	 * Scission, multijoueur seulement : morceaux détachés au plus par niveau et par tick, les suivants aux ticks suivants (audit de
	 * sécurité du 2026-12-05, 5.H3 : vaisseau « peigne »). Solo : aucun plafond.
	 */
	public static int splitPiecesPerTick = 32;
	/** Connecteurs : distance maximale entre les centres des faces avant (blocs), écart d'axe toléré, arrondi du roulis (°). */
	public static double connectorCaptureDistance = 0.5;
	public static double connectorCaptureAngleDeg = 15.0;
	public static double connectorRollSnapDeg = 5.0;
	/** Connecteurs « vider » → « recevoir » : objets transférés au plus par paire verrouillée et par tick ({@code ConnectorTransfer}). */
	public static int connectorTransferPerTick = 64;
	/** Blocs de fusion : distance et angle de capture, ticks d'alignement consécutifs avant la fusion. */
	public static double mergeCaptureDistance = 0.35;
	public static double mergeCaptureAngleDeg = 5.0;
	public static int mergeAlignTicks = 10;
	/** Amarrage : vitesses relatives maximales (m/s, rad/s) et attente d'un partenaire non chargé (ticks) avant rupture. */
	public static double dockMaxRelativeSpeed = 1.0;
	public static double dockMaxRelativeAngular = 0.2;
	public static int dockPartnerWaitTicks = 400;
	/** Choc entre deux vaisseaux : part de l'énergie dissipée reçue par chacun. */
	public static double shipShipShare = 0.5;
	/**
	 * Occupants d'un vaisseau qui s'écrase (passagers assis, joueurs attachés, créatures embarquées ; COLLISION_DAMAGE.md §2.8) :
	 * variation de la vitesse du vaisseau à leur emplacement en un tick (m/s) sans dégât, puis qui retire 20 points de vie, avec
	 * {@code dégâts = 20 × (Δv² − sûr²) / (mortel² − sûr²)} : la même échelle qu'une chute vanilla (indemne vers 12 m/s à l'impact,
	 * mort vers 32 m/s sans protection) ; un crash à 100 m/s retire 224 points.
	 */
	public static double crashSafeSpeedChange = 12.0;
	public static double crashLethalSpeedChange = 32.0;
	/**
	 * Contacts au plus par sous-pas d'un corps seul ou d'un îlot de vaisseaux en contact (P8 lot A ; 1 024 dans la conception,
	 * ramené à 512 : le coût du solveur suit le nombre de contacts, et un vaisseau de 5 000 blocs posé à plat en génère plus
	 * de 2 000, redondants). Au-delà, les pénétrations les plus profondes puis les écarts les plus faibles sont gardés.
	 */
	public static int islandMaxContacts = 512;
	/** Réveil d'un obstacle endormi : impulsion au-delà de cette fraction de {@code m·g·dt} (au moins 1 N·s). */
	public static double wakeImpulseFraction = 0.05;
	/** Entités embarquées : plafonds par vaisseau (objets, créatures). */
	public static int carriedItemsPerShip = 64;
	public static int carriedMobsPerShip = 16;
	/** Prédiction du vaisseau piloté : entrées rejouées au plus, constante de lissage de l'écart (s). */
	public static int predictionMaxReplayTicks = 12;
	public static double predictionSmoothingSeconds = 0.1;

	private ShipSettings() {
	}

	/**
	 * Blocs au plus d'un nouvel assemblage : {@link #MAX_ASSEMBLY_BLOCKS}, ou {@link #MAX_BLOCKS} s'il est plus petit (0 : ignoré, pas
	 * de limite de taille).
	 */
	public static int assemblyLimit() {
		return assemblyLimit(MAX_ASSEMBLY_BLOCKS.get(), MAX_BLOCKS.get());
	}

	/** {@link #assemblyLimit()} pour ces valeurs (fonction pure, tests). */
	static int assemblyLimit(int maxAssemblyBlocks, int maxBlocks) {
		return maxBlocks == 0 ? maxAssemblyBlocks : Math.min(maxAssemblyBlocks, maxBlocks);
	}

	/** Un vaisseau de {@code blocks} blocs tient-il dans {@link #MAX_BLOCKS} (0 : toujours) ? */
	public static boolean fitsShipLimit(long blocks) {
		return fitsShipLimit(blocks, MAX_BLOCKS.get());
	}

	/** {@link #fitsShipLimit(long)} pour cette limite (fonction pure, tests). */
	static boolean fitsShipLimit(long blocks, int maxBlocks) {
		return maxBlocks == 0 || blocks <= maxBlocks;
	}

	/**
	 * Refus d'une construction qui ferait passer un vaisseau de {@code current} à {@code current + added} blocs au-delà de
	 * {@link #MAX_BLOCKS} (« vaisseau à sa taille maximale (N blocs) »), ou null si elle tient. Un ajout nul (case remplacée sans
	 * changer le compte) n'est jamais refusé, même au-dessus de la limite.
	 */
	public static @Nullable Component growthRefusal(int current, int added) {
		int limit = MAX_BLOCKS.get();
		if (added <= 0 || fitsShipLimit((long) current + added, limit)) {
			return null;
		}
		return Component.translatable("message.spacecraft.ship.too_large_to_grow", limit);
	}
}
