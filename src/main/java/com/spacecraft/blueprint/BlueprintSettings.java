package com.spacecraft.blueprint;

import com.spacecraft.config.IntSetting;
import java.util.List;

/**
 * Réglages serveur des plans et du projecteur (P9_DESIGN §15, lot 5), posés au lot S. Statiques comme
 * {@code ShipSettings}.
 *
 * <p>Tailles réglables par {@code /spacecraft config} ({@link #SIZE_SETTINGS}, famille « plans » de
 * {@link com.spacecraft.config.ServerSettings}) : {@link #MAX_BLOCKS} et {@link #MAX_SECTIONS}, bornées par l'enveloppe fixe
 * {@link Limits#CEILING}. <b>Lire</b> un plan (fichier, paquet, client, parcours de la bibliothèque, dépôts) se fait toujours dans
 * l'enveloppe, quel que soit le réglage : les tailles en octets et les quotas, figés au démarrage, sont dimensionnés pour elle.
 * <b>Utiliser</b> un plan suit le réglage du moment : capture, enregistrement côté serveur, envoi d'un client (limites figées au
 * début du décodage), chargement dans un projecteur, {@link BlueprintResolver#usable}. Un plan devenu trop grand reste lisible et
 * listé, mais inutilisable ; il le redevient dès que le réglage remonte. Le client ne connaît pas ces réglages. Ne lit jamais
 * {@code ServerSettings} (ordre d'initialisation).
 */
public final class BlueprintSettings {
	/**
	 * Enveloppe des plans : blocs et sections au plus, quel que soit le réglage. Le pire plan à l'enveloppe tient avec une marge de
	 * deux dans toutes les tailles en octets ({@code BlueprintTransferTest#worstPlansFitTheTransferBounds}). Mesure du 2026-12-09, pire
	 * des trois formes (16 384 états longs, seize par section sur 1 024 sections) : 205 Kio compressés (borne 512 Kio), NBT compté
	 * 17,3 Mio (quota 48 Mio), 2,72 Mio sur le réseau (paquets et seau de l'aperçu : 8 Mio) ; aux réglages par défaut, 46 Kio,
	 * 5,0 Mio et 0,68 Mio. Toutes sous la moitié de leur borne : le repli prévu (1 024 → 512 sections) n'a pas servi.
	 */
	public static final int MAX_BLOCKS_CEILING = 16_384;
	public static final int MAX_SECTIONS_CEILING = 1_024;
	/** Parties mobiles au plus par plan ({@link BlueprintPart}), autant que d'articulations par groupe ({@code JointSettings}). */
	public static final int MAX_PARTS = 32;
	/** Blocs au plus par plan, parties mobiles comprises (1 à {@link #MAX_BLOCKS_CEILING}). */
	public static final IntSetting MAX_BLOCKS = new IntSetting("blueprints.max_blocks", 4_096, 1, MAX_BLOCKS_CEILING,
		"config.spacecraft.blueprints.max_blocks");
	/**
	 * Revue finale (I6) : sections de 16³ au plus par plan, parties mobiles comprises (capture, bibliothèque, projecteur ; 1 à
	 * {@link #MAX_SECTIONS_CEILING}) :
	 * un vaisseau étiré sur une grande boîte coûterait autant de mémoire, de disque et de réseau qu'un plan bien plus gros.
	 */
	public static final IntSetting MAX_SECTIONS = new IntSetting("blueprints.max_sections", 256, 1, MAX_SECTIONS_CEILING,
		"config.spacecraft.blueprints.max_sections");
	/** Réglages de taille des plans, dans l'ordre d'affichage de {@code /spacecraft config}. */
	public static final List<IntSetting> SIZE_SETTINGS = List.of(MAX_BLOCKS, MAX_SECTIONS);

	/**
	 * Bornes de taille d'un plan, lues une seule fois par opération : {@link #current()} (réglages du moment, fil du serveur) ou
	 * {@link #CEILING} (enveloppe : lecture, PC du joueur).
	 */
	public record Limits(int maxBlocks, int maxSections) {
		/** Enveloppe fixe : ce qu'un plan peut être au plus, quel que soit le réglage. */
		public static final Limits CEILING = new Limits(MAX_BLOCKS_CEILING, MAX_SECTIONS_CEILING);

		/** Réglages du moment. */
		public static Limits current() {
			return new Limits(MAX_BLOCKS.get(), MAX_SECTIONS.get());
		}

		/** Le plan tient-il dans ces bornes, parties mobiles comprises ? */
		public boolean fits(BlueprintData data) {
			return data.totalBlockCount() <= maxBlocks && data.totalSectionCount() <= maxSections;
		}
	}

	/** Plans au plus par joueur et pour tout le serveur. */
	public static int perPlayer = 32;
	public static int total = 4_096;
	/** Distance d'affichage de l'hologramme (blocs). */
	public static int hologramRange = 64;
	/** Décalage maximal de la projection (blocs, par axe). */
	public static int maxOffset = 32;
	/** Lot 5 : intervalle de la comparaison plan ↔ réalité d'un projecteur (ticks, étalé par bloc). */
	public static int compareIntervalTicks = 20;
	/** Lot 5 : intervalle de la synchronisation des projections avec les clients (ticks). */
	public static int syncIntervalTicks = 10;
	/**
	 * Contenus de plans envoyés à un joueur ({@code ProjectionSync}, audit de sécurité du 2026-12-05, 5.M1) : seau de 4 Mio, regagnés à
	 * 64 Kio par tick (1,25 Mio/s). Au-delà, une projection attend la synchronisation suivante.
	 */
	public static long viewerPlanBytes = 4L << 20;
	public static long viewerPlanBytesPerTick = 64L << 10;
	/** Lot 5 : volume de boîte (cases) au-delà duquel les blocs « en trop » du monde ne sont pas cherchés. */
	public static long maxScanVolume = 65_536;
	/** Lot 5 : plans gardés en mémoire par la bibliothèque, et plans mémorisés par client (§9.4, LRU de 16). */
	public static int cacheSize = 16;
	/**
	 * Revue finale (I6) : cases comparées au plus par tick pour tous les projecteurs du serveur (cases du plan, plus la boîte
	 * cherchée pour les blocs en trop) ; un bilan dû au-delà attend le tick suivant (un bilan au moins par tick).
	 */
	public static long compareCellsPerTick = 262_144;
	/**
	 * Plans reçus des clients (bibliothèque côté client, 2026-12-05, D4) : rangés dans le dépôt du monde ({@code UploadedBlueprints}),
	 * au plus tant de plans et d'octets par joueur ; au-delà, le moins récemment utilisé du joueur est retiré et il en est prévenu.
	 */
	public static int uploadsPerPlayer = 16;
	public static long uploadBytesPerPlayer = 8L << 20;
	/**
	 * Octets au plus d'un plan reçu (D4 : 1 Mio ; la taille d'échange, {@code BlueprintFiles#TRANSFER_MAX_BYTES} de 512 Kio, dimensionnée
	 * pour l'enveloppe {@link Limits#CEILING}, est plus serrée).
	 */
	public static long uploadBytesPerPlan = 1L << 20;
	/**
	 * Plafond du dépôt du monde : plans et octets. Atteint, un nouvel envoi prend la place des plans qui n'ont pas servi depuis
	 * {@link #uploadIdleDays} jours, les moins récemment utilisés d'abord ; s'ils ne suffisent pas, il est refusé sans rien retirer.
	 */
	public static int uploadsPerWorld = 1_024;
	public static long uploadBytesPerWorld = 256L << 20;
	/** Jours sans servir (envoi, chargement dans un projecteur) avant qu'un plan reçu puisse être retiré, au plafond du monde seulement. */
	public static int uploadIdleDays = 60;
	/** Plans envoyés au plus par seconde et par joueur. */
	public static int uploadsPerSecond = 1;
	/**
	 * Plans écrits chargés au plus par seconde dans un projecteur par un joueur distant (un plan absent du cache est relu et décodé
	 * sur le fil du serveur) ; l'hôte n'est pas limité.
	 */
	public static int loadsPerSecond = 4;
	/** Plans reçus décodés en même temps au plus, pour tout le serveur (un seul envoi en cours par joueur). */
	public static int concurrentUploadDecodes = 4;
	/**
	 * Copies protégées de l'hôtel des ventes ({@code ProtectedBlueprints}, P9_DESIGN §9.9) : au plus tant de copies et d'octets par
	 * créateur (le vendeur de la première mise en vente). Sans éviction : un plafond atteint fait refuser la protection, donc la
	 * vente, et une ligne WARN prévient l'admin ; rien n'est retiré pour faire de la place.
	 */
	public static int protectedPerCreator = 64;
	public static long protectedBytesPerCreator = 16L << 20;
	/** Octets au plus d'une copie (en pratique ≤ 512 Kio, la taille d'échange de {@code BlueprintFiles#encodeTransfer}). */
	public static long protectedBytesPerPlan = 1L << 20;
	/** Plafond du dépôt des copies du monde : copies et octets. */
	public static int protectedPerWorld = 2_048;
	public static long protectedBytesPerWorld = 128L << 20;
	/**
	 * Aperçu 3D des plans ({@code BlueprintPreviewService}, P9_DESIGN §9.9) : demandes au plus par seconde et par joueur, et seau
	 * d'octets par joueur qui doit couvrir tout le plan, sinon l'aperçu répond « occupé ». Seau de 8 Mio (au moins deux pires plans à
	 * l'enveloppe {@link Limits#CEILING} : 2,72 Mio mesurés ; 2 Mio avant que la taille des plans ne soit réglable), regagnés à 32 Kio
	 * par tick (640 Kio/s, la moitié du canal des projections) : sans déduplication des envois, un client qui enchaîne les aperçus d'un
	 * gros plan ne tire pas plus. Un plan courant (quelques dizaines de Kio) n'y touche pas, même à 4 demandes par seconde. Revue
	 * critique de S4 : le plan prévoyait 128 Kio par tick.
	 */
	public static int previewsPerSecond = 4;
	public static long previewBytes = 8L << 20;
	public static long previewBytesPerTick = 32L << 10;

	private BlueprintSettings() {
	}
}
