package com.spacecraft.remote;

import com.spacecraft.mixin.ChunkMapAccessor;
import com.spacecraft.mixin.ChunkMapTrackedEntityAccessor;
import com.spacecraft.ship.ShipChunkTicket;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import java.util.IdentityHashMap;
import java.util.Map;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Vue déportée côté serveur (REMOTE_CONTROL_DESIGN, D5 et lot 3) : pendant qu'un joueur regarde ailleurs que son corps (drone d'une
 * session distante ; caméra liée au lot 6B), vanilla suit pour lui les chunks et les entités autour de l'œil de son ancre
 * ({@link ViewAnchor}), et lui envoie d'abord les chunks les plus proches de cet œil. Le corps garde tout le reste : son ticket de
 * joueur (il reste chargé et simulé), sa position, son apparition aux autres joueurs, et le suivi de sa monture (le véhicule ou le
 * vaisseau où il est assis reste évalué depuis lui : le client ne le décroche pas).
 *
 * <p><b>Mixins</b> (tous derrière la garde {@link #ACTIVE}, une lecture de champ statique sans session) :
 * <ul>
 *   <li>{@code ChunkMapRemoteViewMixin} : chunk du joueur dans {@code ChunkMap#updateChunkTracking} ({@link #viewChunkOr}) ; à la
 *       fin de {@code ChunkMap#tick()}, entités réévaluées pour les vues qui ont changé de section ou reçu des chunks
 *       ({@link #afterChunkMapTick}) ;</li>
 *   <li>{@code ChunkMapTrackedEntityRemoteViewMixin} : position du joueur dans {@code TrackedEntity#updatePlayer}
 *       ({@link #trackingOrigin}) et chunk suivi pour sa monture ({@link #followsBody}) ;</li>
 *   <li>{@code PlayerChunkSenderRemoteViewMixin} : centre de l'ordre d'envoi des chunks, et chunks envoyés notés
 *       ({@link #onChunksSent}) ;</li>
 *   <li>lot 3B : sons ({@code PlayerList#broadcast}), particules et explosions ({@code ServerLevel}) entendus et vus depuis l'œil
 *       ({@link #hearing}, {@link #particleOrigin}, {@link #explosionDistanceSqr}).</li>
 * </ul>
 *
 * <p><b>Réévaluation des entités.</b> Vanilla réévalue les entités pour un joueur quand il bouge (paquets de position du client,
 * {@code ChunkMap#move}) ou change de section ; pendant une vue déportée, le corps ne bouge pas et le client, dont le corps est hors de
 * ses chunks, n'envoie plus de position. Elles sont donc réévaluées ici : à l'ouverture et à la fermeture ({@link #refresh}), quand
 * l'œil change de section, et au plus tous les {@value #SENT_REEVALUATION_TICKS} ticks quand des chunks ont été envoyés au joueur
 * (leurs entités ne sont suivies qu'une fois le chunk reçu : {@code ChunkMap#isChunkTracked}). Coût d'une réévaluation : une passe
 * sur les entités suivies du niveau ({@link #lastReevaluation}), comme un pas de joueur vanilla.
 *
 * <p>Le ticket de chunks du drone grandit pendant une session ({@link #loadRadius}) : la zone chargée autour de lui couvre la distance
 * de vue du joueur, plafonnée à {@link ShipSettings#maxTicketRadius}. Repli : {@code remote.far_view = 0}, aucune vue ouverte, aucun
 * mixin actif ({@link RemoteSettings#farView}). Thread du serveur.
 */
public final class RemoteView {
	/**
	 * Garde de tous les mixins de la vue déportée : vrai tant qu'au moins un joueur a une vue ouverte. Sans vue, chaque crochet se
	 * réduit à la lecture de ce champ.
	 */
	public static boolean ACTIVE;

	/** Délai minimal entre deux réévaluations d'une vue dues à des chunks envoyés (ticks serveur). */
	public static final int SENT_REEVALUATION_TICKS = 5;

	/** Dernière réévaluation des entités d'une vue : tick serveur, durée, entités suivies du niveau parcourues (tests de budget). */
	public record Cost(long tick, long nanos, int entities) {
	}

	/** Vue d'un joueur : ses ancres par genre, et l'œil relu une fois par tick serveur. */
	private static final class View {
		final ServerPlayer player;
		final ViewAnchor[] anchors = new ViewAnchor[ViewAnchor.Kind.VALUES.length];
		long cachedTick = Long.MIN_VALUE;
		/** Niveau du corps et de l'ancre lors de la dernière lecture de l'œil. */
		@Nullable Level cachedLevel;
		@Nullable Level eyeLevel;
		@Nullable Vec3 eye;
		ChunkPos chunk = ChunkPos.ZERO;
		long section;
		long evaluatedSection = Long.MIN_VALUE;
		long evaluatedTick = Long.MIN_VALUE;
		boolean chunksSent;
		/** Passes de réévaluation faites pour cette vue (ouverture comprise ; tests du budget de vol). */
		long passes;

		View(ServerPlayer player) {
			this.player = player;
		}

		@Nullable ViewAnchor current() {
			for (ViewAnchor anchor : anchors) {
				if (anchor != null) {
					return anchor;
				}
			}
			return null;
		}

		boolean isEmpty() {
			return current() == null;
		}

		/**
		 * Œil de l'ancre courante (relu une fois par tick serveur), ou null : ancre perdue, ou dans un autre niveau que le corps. Le
		 * niveau est comparé à chaque lecture (revue du lot 3, M-a) : un changement de dimension dans le tick ne laisse pas passer l'œil
		 * de l'ancien niveau.
		 */
		@Nullable Vec3 eye() {
			long tick = serverTick(player);
			ViewAnchor anchor = current();
			Level anchorLevel = anchor == null ? null : anchor.level();
			if (tick != cachedTick || cachedLevel != player.level() || eyeLevel != anchorLevel) {
				cachedTick = tick;
				cachedLevel = player.level();
				eyeLevel = anchorLevel;
				Vec3 at = anchor != null && anchorLevel == cachedLevel ? anchor.eye() : null;
				eye = at;
				if (at != null) {
					BlockPos block = BlockPos.containing(at);
					chunk = ChunkPos.containing(block);
					section = SectionPos.asLong(block);
				}
			}
			return eye;
		}

		/** L'œil a changé : relu au prochain appel (ancre ajoutée ou retirée). */
		void invalidate() {
			cachedTick = Long.MIN_VALUE;
		}
	}

	/**
	 * Retour au corps d'un joueur assis (revue du lot 3, I-A) : à la fermeture de sa vue, sa monture racine (vaisseau ou siège où le
	 * corps est assis) reste évaluée depuis le corps, sans {@code ChunkMap#isChunkTracked}, tant que son chunk n'est pas suivi pour lui
	 * (recentré sur le corps, il attend son envoi chez {@code PlayerChunkSender}). Sans cela, la passe sans vue de {@link #refresh} la
	 * retirerait du client : le corps descendrait de son siège et le contenu entier du vaisseau serait renvoyé. Oublié quand le chunk
	 * est suivi, quand le corps n'est plus sur cette monture, ou au bout de {@value #RETURN_TIMEOUT_TICKS} ticks.
	 */
	private static final class Return {
		final Entity root;
		final long since;

		Return(Entity root, long since) {
			this.root = root;
			this.since = since;
		}
	}

	/** Délai au bout duquel un retour au corps est oublié (client qui n'acquitte plus ses chunks), en ticks serveur. */
	public static final int RETURN_TIMEOUT_TICKS = 600;

	private static final Map<ServerPlayer, View> VIEWS = new IdentityHashMap<>();
	private static final Map<ServerPlayer, Return> RETURNS = new IdentityHashMap<>();
	/** Copie des vues, refaite à chaque ouverture ou fermeture : parcourue sans craindre une fermeture pendant le parcours. */
	private static View[] snapshot = new View[0];

	/**
	 * Passe de réévaluation en cours ({@link #reevaluate}) : joueur, œil de sa vue et monture racine de son corps (null : à pied),
	 * lus une fois pour toute la passe ; les crochets appelés pour chaque entité s'y fient sans chercher la vue.
	 */
	private static @Nullable ServerPlayer passPlayer;
	private static @Nullable Vec3 passEye;
	private static @Nullable Entity passRoot;

	private static long lookups;
	private static long reevaluations;
	private static Cost lastReevaluation = new Cost(-1L, 0L, 0);

	private RemoteView() {
	}

	public static void initialize() {
		// Un joueur qui part n'emporte pas sa vue (la session a déjà fini ; une vue sans session ne doit pas survivre au joueur).
		ServerPlayerEvents.LEAVE.register(player -> {
			if (ACTIVE && (VIEWS.remove(player) != null | RETURNS.remove(player) != null)) {
				rebuild();
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			VIEWS.clear();
			RETURNS.clear();
			rebuild();
			lastReevaluation = new Cost(-1L, 0L, 0);
		});
	}

	// --- Ouverture et fermeture --------------------------------------------------------------------------------

	/**
	 * Ancre {@code anchor} ouverte pour le joueur (elle remplace une ancre du même genre) ; le suivi des chunks et des entités est
	 * recentré tout de suite si elle est la première ({@link #refresh}).
	 */
	public static void open(ServerPlayer player, ViewAnchor anchor) {
		RETURNS.remove(player);
		View view = VIEWS.computeIfAbsent(player, View::new);
		view.anchors[anchor.kind().ordinal()] = anchor;
		view.invalidate();
		rebuild();
		refresh(player);
	}

	/**
	 * Ancre du genre {@code kind} fermée pour le joueur ; sans autre ancre, la vue revient au corps. {@code resync} : suivi recentré
	 * tout de suite ({@link #refresh}) ; faux pour un joueur qui part (vanilla vide son suivi lui-même). Sans effet sans cette ancre.
	 * Corps assis : sa monture reste suivie depuis lui jusqu'à l'envoi de son chunk ({@link Return}).
	 */
	public static void close(ServerPlayer player, ViewAnchor.Kind kind, boolean resync) {
		View view = ACTIVE ? VIEWS.get(player) : null;
		if (view == null || view.anchors[kind.ordinal()] == null) {
			return;
		}
		view.anchors[kind.ordinal()] = null;
		view.invalidate();
		if (view.isEmpty()) {
			VIEWS.remove(player);
			if (resync && player.isPassenger()) {
				RETURNS.put(player, new Return(player.getRootVehicle(), serverTick(player)));
			}
		}
		rebuild();
		if (resync) {
			refresh(player);
		}
	}

	private static void rebuild() {
		snapshot = VIEWS.values().toArray(new View[0]);
		ACTIVE = !VIEWS.isEmpty() || !RETURNS.isEmpty();
	}

	/**
	 * Recentre tout de suite le suivi du joueur (chunks, puis entités) sur sa vue, ou sur son corps s'il n'en a plus. Rien pour un
	 * joueur parti, retiré de son niveau (changement de dimension en cours) ou pas encore inscrit dans son niveau.
	 */
	public static void refresh(ServerPlayer player) {
		if (player.isRemoved() || player.hasDisconnected() || player.connection == null) {
			return;
		}
		ServerLevel level = player.level();
		if (!level.players().contains(player)) {
			return;
		}
		ChunkMap map = level.getChunkSource().chunkMap;
		((ChunkMapAccessor) map).spacecraft$updateChunkTracking(player);
		View view = VIEWS.get(player);
		if (view != null && view.eye() != null) {
			reevaluate(map, view, serverTick(player));
		} else {
			reevaluate(map, player, serverTick(player));
		}
	}

	// --- Requêtes ----------------------------------------------------------------------------------------------

	/** Vue du joueur, ou null ; compte les recherches (preuve de la garde dans les tests). Appelé seulement sous {@link #ACTIVE}. */
	private static @Nullable View viewOf(ServerPlayer player) {
		lookups++;
		return VIEWS.get(player);
	}

	/** Le joueur a-t-il une vue déportée ouverte ? */
	public static boolean hasView(ServerPlayer player) {
		return ACTIVE && VIEWS.containsKey(player);
	}

	/** Ancre que suit la vue du joueur, ou null. */
	public static @Nullable ViewAnchor anchorOf(ServerPlayer player) {
		View view = ACTIVE ? VIEWS.get(player) : null;
		return view == null ? null : view.current();
	}

	/** Ancre du genre {@code kind} ouverte pour le joueur (suivie ou non : une ancre prioritaire peut la masquer), ou null. */
	public static @Nullable ViewAnchor anchorOf(ServerPlayer player, ViewAnchor.Kind kind) {
		View view = ACTIVE ? VIEWS.get(player) : null;
		return view == null ? null : view.anchors[kind.ordinal()];
	}

	/** Œil de la vue du joueur (position monde), ou null : pas de vue, ancre perdue ou dans un autre niveau. */
	public static @Nullable Vec3 viewPosition(ServerPlayer player) {
		if (!ACTIVE) {
			return null;
		}
		View view = viewOf(player);
		return view == null ? null : view.eye();
	}

	/** Chunk de suivi du joueur : celui de l'œil de sa vue, sinon {@code body} (le chunk de son corps). */
	public static ChunkPos viewChunkOr(ServerPlayer player, ChunkPos body) {
		View view = viewOf(player);
		return view == null || view.eye() == null ? body : view.chunk;
	}

	/**
	 * Position d'où une entité est évaluée pour le joueur ({@code TrackedEntity#updatePlayer}) : l'œil de sa vue, sauf pour sa monture
	 * et ce qui la porte ou y est monté ({@link #followsBody}), évaluées depuis le corps ({@code body}).
	 */
	public static Vec3 trackingOrigin(ServerPlayer player, Entity entity, Vec3 body) {
		if (player == passPlayer) {
			return passEye == null || passRoot != null && entity.getRootVehicle() == passRoot ? body : passEye;
		}
		View view = viewOf(player);
		if (view == null) {
			return body;
		}
		Vec3 eye = view.eye();
		return eye == null || ridesWith(player, entity) ? body : eye;
	}

	/**
	 * L'entité est-elle suivie depuis le corps du joueur, quel que soit le chunk de la vue : sa monture racine et tout ce qui y est
	 * monté (un vaisseau où il est assis, le siège d'une station) ? Sans cela, le client décrocherait le corps assis de sa monture.
	 */
	public static boolean followsBody(ServerPlayer player, Entity entity) {
		if (player == passPlayer) {
			return passRoot != null && entity.getRootVehicle() == passRoot;
		}
		if (viewOf(player) != null) {
			return ridesWith(player, entity);
		}
		Return back = RETURNS.isEmpty() ? null : RETURNS.get(player);
		return back != null && entity.getRootVehicle() == back.root;
	}

	private static boolean ridesWith(ServerPlayer player, Entity entity) {
		return player.isPassenger() && entity.getRootVehicle() == player.getRootVehicle();
	}

	/** Des chunks viennent d'être envoyés au joueur : ses entités seront réévaluées ({@link #afterChunkMapTick}). */
	public static void onChunksSent(ServerPlayer player) {
		View view = viewOf(player);
		if (view != null) {
			view.chunksSent = true;
		}
	}

	/**
	 * Fin de {@code ChunkMap#tick()} du niveau de {@code map} (chunks suivis déjà recentrés) : réévalue les entités des vues de ce
	 * niveau dont l'œil a changé de section, ou qui ont reçu des chunks depuis au moins {@value #SENT_REEVALUATION_TICKS} ticks.
	 */
	public static void afterChunkMapTick(ChunkMap map) {
		if (!RETURNS.isEmpty()) {
			endReturns(map);
		}
		for (View view : snapshot) {
			ServerPlayer player = view.player;
			if (player.isRemoved() || player.level().getChunkSource().chunkMap != map || view.eye() == null) {
				continue;
			}
			long now = serverTick(player);
			if (view.section != view.evaluatedSection || view.chunksSent && now - view.evaluatedTick >= SENT_REEVALUATION_TICKS) {
				reevaluate(map, view, now);
			}
		}
	}

	/**
	 * Retours au corps de ce niveau terminés : chunk de la monture suivi pour le joueur (vanilla prend le relais), corps descendu ou
	 * monté ailleurs, joueur parti, ou délai écoulé.
	 */
	private static void endReturns(ChunkMap map) {
		boolean changed = RETURNS.entrySet().removeIf(entry -> {
			ServerPlayer player = entry.getKey();
			Return back = entry.getValue();
			if (player.isRemoved() || player.hasDisconnected() || !player.isPassenger() || player.getRootVehicle() != back.root
				|| back.root.isRemoved()) {
				return true;
			}
			if (player.level().getChunkSource().chunkMap != map) {
				return false;
			}
			ChunkPos chunk = back.root.chunkPosition();
			return map.isChunkTracked(player, chunk.x(), chunk.z()) || serverTick(player) - back.since > RETURN_TIMEOUT_TICKS;
		});
		if (changed) {
			rebuild();
		}
	}

	/** Le corps du joueur revient-il de sa vue, sa monture encore suivie depuis lui en attendant son chunk ({@link Return}) ? */
	public static boolean isReturning(ServerPlayer player) {
		return ACTIVE && RETURNS.containsKey(player);
	}

	/** Réévalue tout de suite les entités suivies du niveau pour la vue du joueur (mesure du budget) ; null sans vue. */
	public static @Nullable Cost reevaluateNow(ServerPlayer player) {
		View view = ACTIVE ? VIEWS.get(player) : null;
		if (view == null || view.eye() == null) {
			return null;
		}
		reevaluate(player.level().getChunkSource().chunkMap, view, serverTick(player));
		return lastReevaluation;
	}

	private static void reevaluate(ChunkMap map, View view, long now) {
		view.passes++;
		view.evaluatedSection = view.section;
		view.evaluatedTick = now;
		view.chunksSent = false;
		ServerPlayer player = view.player;
		passPlayer = player;
		passEye = view.eye();
		passRoot = player.isPassenger() ? player.getRootVehicle() : null;
		try {
			reevaluate(map, player, now);
		} finally {
			passPlayer = null;
			passEye = null;
			passRoot = null;
		}
	}

	/** Chaque entité suivie du niveau réévaluée pour le joueur (vanilla : {@code TrackedEntity#updatePlayer}). */
	private static void reevaluate(ChunkMap map, ServerPlayer player, long now) {
		long started = System.nanoTime();
		int entities = 0;
		for (Object tracked : ((ChunkMapAccessor) map).spacecraft$entityMap().values()) {
			((ChunkMapTrackedEntityAccessor) tracked).spacecraft$updatePlayer(player);
			entities++;
		}
		reevaluations++;
		lastReevaluation = new Cost(now, System.nanoTime() - started, entities);
	}

	/**
	 * Rayon minimal (chunks) du ticket de chargement du drone {@code ship} pendant une vue déportée sur lui : la distance de vue du
	 * joueur ({@link #viewDistance}), plafonnée à {@link ShipSettings#maxTicketRadius} ; 0 sans vue sur lui. Appelé par le drone à
	 * chaque mise à jour de son ticket, seulement s'il a un pilote distant.
	 */
	public static int loadRadius(ShipEntity ship) {
		if (!ACTIVE) {
			return 0;
		}
		for (View view : snapshot) {
			// Ancre du drone, suivie ou masquée par une caméra ouverte depuis la session (lot 6) : la zone chargée reste la même.
			if (view.anchors[ViewAnchor.Kind.DRONE.ordinal()] instanceof ViewAnchor.Drone drone && drone.ship() == ship
				&& view.player.level() == ship.level()
				&& !view.player.isRemoved()) {
				return Math.min(viewDistance(view.player), Math.max(ShipChunkTicket.MIN_LOAD_RADIUS, ShipSettings.maxTicketRadius));
			}
		}
		return 0;
	}

	/** Distance de vue effective du joueur (chunks) : la sienne, bornée par celle du serveur, comme vanilla la suit. */
	public static int viewDistance(ServerPlayer player) {
		return ((ChunkMapAccessor) player.level().getChunkSource().chunkMap).spacecraft$getPlayerViewDistance(player);
	}

	/**
	 * La position monde {@code at} est-elle dans la vue du corps du joueur, sans vue déportée ? Distance horizontale au corps au plus
	 * sa distance de vue × 16 blocs, la portée de suivi vanilla d'une entité. Repli {@code remote.far_view = 0}.
	 */
	public static boolean withinBodyView(ServerPlayer player, Vec3 at) {
		double reach = viewDistance(player) * 16.0;
		double dx = at.x - player.getX();
		double dz = at.z - player.getZ();
		return dx * dx + dz * dz <= reach * reach;
	}

	// --- Envois du mod filtrés par distance (revue du lot 3, I-B) ------------------------------------------------

	/**
	 * Position d'où le joueur voit et entend pour les envois du mod filtrés par distance : l'œil de sa vue déportée, sinon son corps
	 * ({@code player.position()}). Sans vue ouverte sur le serveur : une lecture de champ statique.
	 */
	public static Vec3 listenerPosition(ServerPlayer player) {
		if (!ACTIVE) {
			return player.position();
		}
		View view = viewOf(player);
		Vec3 eye = view == null ? null : view.eye();
		return eye == null ? player.position() : eye;
	}

	/**
	 * Œil de la vue déportée du joueur pour un filtre de distance, ou null (pas de vue) : le filtre garde alors la distance au corps
	 * seule ; avec une vue, la plus courte des deux ({@link #nearestDistanceSqr}), pour que le corps ne perde rien de ses alentours.
	 */
	public static @Nullable Vec3 viewEyeOrNull(ServerPlayer player) {
		if (!ACTIVE) {
			return null;
		}
		View view = viewOf(player);
		return view == null ? null : view.eye();
	}

	/** Distance au carré de {@code at} au plus proche du corps ({@code body}) et de l'œil {@code eye} de la vue (null : corps seul). */
	public static double nearestDistanceSqr(Vec3 at, Vec3 body, @Nullable Vec3 eye) {
		double distance = body.distanceToSqr(at);
		return eye == null ? distance : Math.min(distance, eye.distanceToSqr(at));
	}

	/** {@code at} est-il à moins de {@code rangeSqr} (distance au carré) de l'œil de la vue du joueur ? Faux sans vue. */
	public static boolean viewWithin(ServerPlayer player, double x, double y, double z, double rangeSqr) {
		Vec3 eye = viewEyeOrNull(player);
		if (eye == null) {
			return false;
		}
		double dx = x - eye.x;
		double dy = y - eye.y;
		double dz = z - eye.z;
		return dx * dx + dy * dy + dz * dz < rangeSqr;
	}

	// --- Lot 3B : sons, particules, explosions -----------------------------------------------------------------

	/**
	 * Coordonnée d'écoute du joueur pour un son ({@code PlayerList#broadcast}) : celle de l'œil de sa vue sur l'axe {@code axis}
	 * (0 : x, 1 : y, 2 : z), sinon {@code body}.
	 */
	public static double hearing(ServerPlayer player, int axis, double body) {
		View view = viewOf(player);
		Vec3 eye = view == null ? null : view.eye();
		if (eye == null) {
			return body;
		}
		return axis == 0 ? eye.x : axis == 1 ? eye.y : eye.z;
	}

	/** Case d'où le joueur voit les particules ({@code ServerLevel#sendParticles}) : celle de l'œil de sa vue, sinon {@code body}. */
	public static BlockPos particleOrigin(ServerPlayer player, BlockPos body) {
		View view = viewOf(player);
		Vec3 eye = view == null ? null : view.eye();
		return eye == null ? body : BlockPos.containing(eye);
	}

	/**
	 * Distance au carré d'une explosion pour l'envoi de son paquet ({@code ServerLevel#explode}) : la plus courte de l'œil de la vue et
	 * du corps ({@code body}), pour que le corps reçoive toujours son recul.
	 */
	public static double explosionDistanceSqr(ServerPlayer player, Vec3 center, double body) {
		View view = viewOf(player);
		Vec3 eye = view == null ? null : view.eye();
		return eye == null ? body : Math.min(body, eye.distanceToSqr(center));
	}

	// --- Tests --------------------------------------------------------------------------------------------------

	/** Vues ouvertes. */
	public static int viewCount() {
		return VIEWS.size();
	}

	/** Recherches de vue faites par les crochets (elles ne se font que sous {@link #ACTIVE}). */
	public static long lookups() {
		return lookups;
	}

	/** Passes de réévaluation faites pour la vue ouverte du joueur (ouverture comprise), ou −1 sans vue. */
	public static long reevaluationsOf(ServerPlayer player) {
		View view = ACTIVE ? VIEWS.get(player) : null;
		return view == null ? -1L : view.passes;
	}

	/** Réévaluations d'entités faites depuis le démarrage. */
	public static long reevaluations() {
		return reevaluations;
	}

	/** Dernière réévaluation d'entités. */
	public static Cost lastReevaluation() {
		return lastReevaluation;
	}

	private static long serverTick(ServerPlayer player) {
		return player.level().getServer().getTickCount();
	}
}
