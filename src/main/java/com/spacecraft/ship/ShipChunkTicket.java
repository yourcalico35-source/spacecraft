package com.spacecraft.ship;

import com.spacecraft.SpaceCraft;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * Tickets de chunks d'un vaisseau qui en a besoin (en mouvement, gelé ou occupé : {@code ShipEntity#wantsChunkTicket}),
 * pour qu'il ne se fige pas (déchargement de l'entité avec son chunk) quand il quitte la zone des joueurs. Deux tickets
 * vanilla autour du chunk de son centre de masse :
 * <ul>
 *   <li><b>simulation</b>, rayon {@value #SIMULATION_RADIUS} : le chunk du centre est « entity ticking », l'entité est
 *       tickée ; rien d'autre n'est simulé (pas de ticks aléatoires ni de block entities dans toute la zone) ;</li>
 *   <li><b>chargement</b>, sans simulation, rayon {@link #loadRadius(double, double)} : les chunks que la boîte balayée du
 *       vaisseau peut toucher sont complets, condition des collisions (lecture non chargeante : un chunk absent gèle le
 *       vaisseau). Le rayon suit la taille du vaisseau (rayon englobant), sa vitesse (anticipation de
 *       {@value #LOOKAHEAD_SECONDS} s, le temps de charger les chunks devant lui) et une marge, borné à
 *       {@link ShipSettings#maxTicketRadius} ; au moins {@value #MIN_LOAD_RADIUS} : les chunks voisins du centre sont
 *       « entity ticking » côté chargement, l'entité qui y entre ne perd pas de tick, mais seulement une fois leur promotion
 *       faite (asynchrone : vanilla attend que tous les chunks à deux de distance soient complets) et leurs entités lues. Un
 *       vaisseau rapide qui arrive avant, sans zone de simulation de joueur plus large autour de lui, n'est pas tické à ce
 *       tick (jusqu'à 19 ticks perdus sur un vol de 80 ticks de physique à 100 m/s en terrain neuf : GameTest de parité de la
 *       prédiction, serveur de GameTest à distance de simulation nulle). Il grandit aussitôt et ne rapetisse qu'au
 *       renouvellement (pas de va-et-vient d'un tick à l'autre).</li>
 * </ul>
 *
 * <p><b>Partage.</b> {@code TicketStorage} dédoublonne les tickets par (type, niveau de ticket, donc rayon) : deux
 * vaisseaux dans le même chunk avec le même rayon partagent le même ticket vanilla. Le compteur de références
 * ({@link SharedTickets}, commun au préchargement orbital) ne le retire qu'au départ du dernier.
 *
 * <p>Les tickets ont une durée de vie ({@value #TIMEOUT_TICKS} ticks) et sont renouvelés tant qu'ils servent (le
 * renouvellement recrée un ticket expiré) : un vaisseau disparu sans passer par {@link #release()} ne garde pas ses
 * chunks indéfiniment. Ils sont déplacés quand le vaisseau change de chunk et retirés quand il n'en veut plus.
 */
public final class ShipChunkTicket {
	/** Rayon du ticket de simulation : seul le chunk du centre est « entity ticking ». */
	public static final int SIMULATION_RADIUS = 2;
	/** Rayon minimal du ticket de chargement : chunks voisins du centre « entity ticking » côté chargement. */
	public static final int MIN_LOAD_RADIUS = 3;
	/** Anticipation (s) : la zone chargée couvre le trajet des extrémités du vaisseau pendant ce délai. */
	static final double LOOKAHEAD_SECONDS = 0.5;
	/** Marge de la zone chargée (blocs) : marge des collisions, arrondis. */
	static final double MARGIN_BLOCKS = 4.0;
	private static final long TIMEOUT_TICKS = 60L;
	private static final int REFRESH_INTERVAL = 20;

	/** Simulation seule (le chargement vient de {@link #LOADING}), sans persistance (rien n'est rechargé au démarrage). */
	public static final TicketType SIMULATION = Registry.register(BuiltInRegistries.TICKET_TYPE, SpaceCraft.id("ship"),
		new TicketType(TIMEOUT_TICKS, TicketType.FLAG_SIMULATION));
	/** Chargement seul, sans persistance. */
	public static final TicketType LOADING = Registry.register(BuiltInRegistries.TICKET_TYPE, SpaceCraft.id("ship_area"),
		new TicketType(TIMEOUT_TICKS, TicketType.FLAG_LOADING));

	private @Nullable ServerLevel level;
	private @Nullable ChunkPos current;
	private int loadRadius;
	private long lastRefresh;

	/** Force l'enregistrement des types de ticket (initialisation du mod) ; oublie les références à l'arrêt du serveur. */
	public static void initialize() {
		SharedTickets.initialize();
	}

	/**
	 * Rayon (chunks) du ticket de chargement : {@code ⌈(rayon englobant + vitesse des extrémités × anticipation + marge) / 16⌉},
	 * borné à [{@value #MIN_LOAD_RADIUS}, {@link ShipSettings#maxTicketRadius}]. Mesuré depuis le centre de masse, dont le
	 * chunk porte le ticket : un point à {@code d} blocs du centre est au plus à {@code ⌈d/16⌉} chunks de son chunk.
	 */
	public static int loadRadius(double boundingRadius, double pointSpeed) {
		return Math.clamp(requiredRadius(boundingRadius, pointSpeed), MIN_LOAD_RADIUS, Math.max(MIN_LOAD_RADIUS, ShipSettings.maxTicketRadius));
	}

	/** Rayon (chunks) qu'il faudrait pour couvrir le vaisseau et son anticipation, sans plafond. */
	public static int requiredRadius(double boundingRadius, double pointSpeed) {
		double reach = boundingRadius + pointSpeed * LOOKAHEAD_SECONDS + MARGIN_BLOCKS;
		return (int) Math.min(Math.ceil(reach / 16.0), Integer.MAX_VALUE);
	}

	/**
	 * Vrai si le ticket plafonné peut couvrir le vaisseau : sinon, gelé, il ne se dégèlera pas par ses seuls tickets
	 * (ses extrémités sont hors de la zone que le ticket peut charger).
	 */
	public static boolean canCover(ShipEntity ship) {
		double boundingRadius = ship.getBoundingRadius();
		return requiredRadius(boundingRadius, ship.getVelocity().length() + ship.getAngularVelocity().length() * boundingRadius)
			<= Math.max(MIN_LOAD_RADIUS, ShipSettings.maxTicketRadius);
	}

	/** À appeler chaque tick serveur du vaisseau. */
	public void update(ShipEntity ship, boolean wanted) {
		update(ship, wanted, 0);
	}

	/**
	 * À appeler chaque tick serveur du vaisseau ; {@code minLoadRadius} : rayon minimal du ticket de chargement (chunks), 0 sans
	 * minimum. Un drone commandé à distance avec vue déportée (REMOTE_CONTROL_DESIGN, lot 3) charge ainsi la distance de vue de son
	 * pilote, plafonnée par l'appelant ({@code RemoteView#loadRadius}). Le rayon de simulation ne change pas.
	 */
	public void update(ShipEntity ship, boolean wanted, int minLoadRadius) {
		if (!(ship.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		if (!wanted) {
			release();
			return;
		}
		ChunkPos chunk = ChunkPos.containing(ship.blockPosition());
		double boundingRadius = ship.getBoundingRadius();
		int target = Math.max(minLoadRadius,
			loadRadius(boundingRadius, ship.getVelocity().length() + ship.getAngularVelocity().length() * boundingRadius));
		long gameTime = serverLevel.getGameTime();
		boolean refreshDue = gameTime - lastRefresh >= REFRESH_INTERVAL;
		if (current == null || level != serverLevel || !chunk.equals(current) || target > loadRadius || refreshDue && target < loadRadius) {
			// Les nouveaux tickets sont posés avant de retirer les anciens : les chunks communs ne sont jamais libérés.
			SharedTickets.acquire(serverLevel, SIMULATION, chunk, SIMULATION_RADIUS);
			SharedTickets.acquire(serverLevel, LOADING, chunk, target);
			releaseHeld();
			level = serverLevel;
			current = chunk;
			loadRadius = target;
			lastRefresh = gameTime;
		} else if (refreshDue) {
			// Remet à zéro le minuteur des tickets (partagés ou non), ou les recrée s'ils ont expiré entre-temps.
			SharedTickets.refresh(serverLevel, SIMULATION, current, SIMULATION_RADIUS);
			SharedTickets.refresh(serverLevel, LOADING, current, loadRadius);
			lastRefresh = gameTime;
		}
	}

	/** Rend les tickets retenus (sommeil, suppression, déchargement, vaisseau inoccupé depuis trop longtemps). */
	public void release() {
		releaseHeld();
		level = null;
		current = null;
		loadRadius = 0;
	}

	private void releaseHeld() {
		if (current != null && level != null) {
			SharedTickets.release(level, SIMULATION, current, SIMULATION_RADIUS);
			SharedTickets.release(level, LOADING, current, loadRadius);
		}
	}

	/** Nombre de propriétaires de ce ticket (tests, débogage). */
	public static int holders(ServerLevel level, TicketType type, ChunkPos chunk, int radius) {
		return SharedTickets.holders(level, type, chunk, radius);
	}

	/** Chunk actuellement retenu, ou null (débogage, tests). */
	public @Nullable ChunkPos current() {
		return current;
	}

	/** Rayon (chunks) du ticket de chargement retenu, 0 sans ticket (débogage, tests). */
	public int loadRadius() {
		return loadRadius;
	}
}
