package com.spacecraft.ship.attach;

import com.spacecraft.SpaceCraft;
import com.spacecraft.mixin.ServerGamePacketListenerImplAccessor;
import com.spacecraft.network.payload.ShipViewPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.math.PoseTimeline;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.impact.PlayerImpacts;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Coques en mouvement face à un joueur non attaché, côté serveur (audit de sécurité du 2026-12-05, 1.H2, sixième et septième
 * passages ; docs/P3_DESIGN.md §20). Le rejeu anticheat vanilla d'un joueur ne voit que les vaisseaux au repos
 * ({@link ShipEntityCollisions}) : le serveur voit une coque en mouvement en avance sur le client. Le garde rejoue la physique du
 * client honnête à la pose qu'il annonce voir ({@link ShipViewPayload}, reconstruite exactement : interpolée, tenue ou extrapolée
 * comme {@link PoseTimeline}) et refuse ce qui s'en écarte.
 *
 * <p>Continuité : chaque rejeu part de la position serveur jugée et, pour chaque vaisseau, de sa dernière pose jugée ; tout l'écart
 * jusqu'à la pose annoncée est rejoué. La position jugée suit chaque pas accepté (jugé ou non), chaque poussée et chaque
 * détachement ; seule une vraie téléportation (ailleurs que la position jugée) ou un retour sous contrôle rompt la continuité, et
 * les vaisseaux proches repartent alors de la pose courante du serveur (il vient de placer le joueur là). Un vaisseau sans pose
 * jugée repart de son plancher moins le recul admis, à défaut de {@code now − maxPoseLag} : jamais de la pose annoncée, ni d'un
 * tick que le client fournit.
 *
 * <p>Actif seulement quand le serveur contrôle les déplacements du joueur ({@link #guarded}) : hors partie solo, règle
 * {@code PLAYER_MOVEMENT_CHECK} vraie, ni créatif ni spectateur. Serveur seul, thread serveur.
 */
public final class HullGuard {
	/** Marge (blocs) de la phase large autour de la zone jugée : une poussée. */
	private static final double REACH_MARGIN = ShipPusher.MAX_PUSH;
	/** Écart (blocs) en deçà duquel une position est la même (paquet sans déplacement, position jugée inchangée). */
	private static final double SAME_PLACE = 1.0E-6;
	/** Un tick d'écrasement est isolé, donc sans dégâts, si le joueur n'était pas coincé pendant ces ticks avant lui ({@link #crushTick}). */
	private static final int ISOLATED_CRUSH_TICKS = 10;
	/** Vaisseaux examinés par la phase large depuis le démarrage (tests, mesures). */
	private static long examinedShips;
	/** Échantillons de rejeu payés en jetons depuis le démarrage (tests, mesures ; huitième passage, I-5). */
	private static long paidSamples;
	private static long serverSamples;
	private static long lostShips;
	/** Temps passé dans le garde depuis le démarrage, hors sorties immédiates (nanosecondes ; tests, mesures). */
	private static long nanos;

	private HullGuard() {
	}

	/** Le serveur contrôle-t-il ce joueur face aux coques en mouvement ? Comme le reste de 1.H2, hors créatif et spectateur. */
	public static boolean guarded(ServerPlayer player) {
		return ServerShipAttachments.movementChecked(player) && !player.isCreative() && !player.isSpectator();
	}

	/**
	 * Le garde peut-il déplacer ce joueur ? Contrôlé ({@link #guarded}), non attaché, vivant, ni passager (sa position suit sa
	 * monture), ni endormi, ni en attente de restauration (une téléportation l'annulerait).
	 */
	private static boolean pushable(ServerPlayer player) {
		return guarded(player) && !ShipAttachable.isAttached(player) && player.isAlive() && !player.isPassenger() && !player.isSleeping()
			&& !ServerShipAttachments.isRestorePending(player);
	}

	/**
	 * Le vaisseau a-t-il pu être vu en mouvement par un client en retard de {@code lag} ticks : ni endormi, ni garé, ni ancré, ou
	 * arrêté pendant la fenêtre ({@link #movedSince}) ? Le critère des candidats d'un jugement, et celui de la revendication par un
	 * joueur non attaché.
	 */
	public static boolean moving(ShipEntity ship, long now, double lag) {
		return !ShipEntityCollisions.isAtRest(ship) || movedSince(ship, (long) Math.floor(now - lag));
	}

	/** Comme {@link #moving(ShipEntity, long, double)}, au retard du client de {@code player}. */
	public static boolean moving(ServerPlayer player, ShipEntity ship) {
		return moving(ship, player.level().getGameTime(), ServerShipAttachments.maxPoseLag(player));
	}

	// --- Vue annoncée --------------------------------------------------------------------------

	/**
	 * Vue reçue (avant le paquet de position vanilla du même tick client). Ignorée, et la vue en attente abandonnée, si le joueur
	 * n'est pas contrôlé (créatif, règle : rupture de continuité à son retour) ou qu'une téléportation attend sa confirmation (la vue
	 * précède une position qu'il n'aura plus). Une entrée n'est retenue que pour un vaisseau chargé, du niveau du joueur, à portée
	 * (rayon de vue plus la portée d'un vaisseau aux vitesses maximales pendant son retard), une fois, et s'il a un rang
	 * ({@link HullView#slotFor}) ; au plus {@link AttachSettings#hullViewMaxEntries}. Ticks bornés ({@link #lowerBound}) : au plus
	 * maintenant (une pose extrapolée, d'au plus {@link PoseTimeline#MAX_EXTRAPOLATION_TICKS} ticks depuis une entrée réelle de
	 * l'historique, peut le dépasser d'autant), au moins {@code now − maxPoseLag} et au plus {@link AttachSettings#poseTickRewind}
	 * ticks sous le plancher du vaisseau, qu'ils relèvent ; un recalage d'horloge annoncé abaisse ce plancher, au plus une fois par
	 * {@link AttachSettings#hullResyncCooldown} ticks. Un nombre non fini déconnecte, comme vanilla.
	 */
	public static void onView(ServerPlayer player, ShipViewPayload payload) {
		if (!payload.isFinite()) {
			player.connection.disconnect(Component.translatable("multiplayer.disconnect.invalid_player_movement"));
			return;
		}
		if (ShipAttachable.isAttached(player)) {
			return;
		}
		if (!guarded(player)) {
			noteClock(player, payload);
			release(player);
			return;
		}
		long begin = System.nanoTime();
		HullView view = view(player);
		ServerLevel level = player.level();
		long now = level.getGameTime();
		double lag = ServerShipAttachments.maxPoseLag(player);
		if (view.unguarded) {
			rupture(player, view, now, lag);
		}
		if (awaiting(player)) {
			view.viewPending = false;
			nanos += System.nanoTime() - begin;
			return;
		}
		if (view.viewPending) {
			// La vue précédente n'a été suivie d'aucun paquet de position jugé : le client n'a pas bougé à cette pose.
			standstill(player, view, now, lag);
			if (awaiting(player)) {
				// Poussé et corrigé (M-1) : cette vue précède une position qu'il n'aura plus ; pas de correction en cascade.
				view.viewPending = false;
				nanos += System.nanoTime() - begin;
				return;
			}
		}
		int count = Math.min(payload.entries().size(), Math.min(AttachSettings.hullViewMaxEntries, ShipViewPayload.MAX_ENTRIES));
		view.viewSize = 0;
		view.viewMax = Double.NaN;
		view.viewMaxInterpolated = Double.NaN;
		ShipManager manager = ShipManager.get(level);
		AABB box = player.getBoundingBox();
		for (int i = 0; i < count; i++) {
			ShipViewPayload.Entry entry = payload.entries().get(i);
			if (inView(view, entry.shipId())) {
				continue;
			}
			ShipEntity ship = manager.byId(entry.shipId());
			if (ship == null || ship.isRemoved() || ship.level() != level || !inViewRange(ship, box, lag)) {
				continue;
			}
			int slot = view.slotFor(entry.shipId(), now);
			if (slot < 0) {
				continue;
			}
			resync(view, slot, entry.resyncs(), now);
			view.startFloors[slot] = view.floors[slot];
			double extrapolation = extrapolation(ship, entry, now);
			double lower = lowerBound(view, slot, now, lag);
			double tick = entry.poseTick();
			if (extrapolation > 0.0 && tick < lower) {
				extrapolation = 0.0;
			}
			if (extrapolation == 0.0) {
				tick = Math.min(Math.max(tick, lower), now);
			}
			view.floors[slot] = Double.isNaN(view.floors[slot]) ? Math.min(tick, now) : Math.max(view.floors[slot], Math.min(tick, now));
			view.viewIds[view.viewSize] = entry.shipId();
			view.viewTicks[view.viewSize] = tick;
			view.viewExtrapolations[view.viewSize] = extrapolation;
			view.viewSize++;
			view.viewMax = Double.isNaN(view.viewMax) ? tick : Math.max(view.viewMax, tick);
			if (extrapolation == 0.0) {
				view.viewMaxInterpolated = Double.isNaN(view.viewMaxInterpolated) ? tick : Math.max(view.viewMaxInterpolated, tick);
			}
		}
		view.viewPending = view.viewSize > 0;
		if (view.viewPending) {
			view.clock = Math.min(Double.isNaN(view.viewMaxInterpolated) ? view.viewMax : view.viewMaxInterpolated, now);
			view.clockArrival = now;
		}
		nanos += System.nanoTime() - begin;
	}

	/** Une téléportation (correction) attend-elle la confirmation du client ? */
	private static boolean awaiting(ServerPlayer player) {
		return ((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$awaitingPosition() != null;
	}

	/**
	 * Joueur hors contrôle (partie solo, règle) : seule l'horloge du client est notée, plus grand tick de ses entrées interpolées
	 * (à défaut, de toutes), au plus maintenant : pose à laquelle l'écrasement est jugé ({@link #crushTick}).
	 */
	private static void noteClock(ServerPlayer player, ShipViewPayload payload) {
		HullView view = view(player);
		long now = player.level().getGameTime();
		double interpolated = Double.NaN;
		double any = Double.NaN;
		for (ShipViewPayload.Entry entry : payload.entries()) {
			double tick = entry.poseTick();
			any = Double.isNaN(any) ? tick : Math.max(any, tick);
			if (!(entry.extrapolation() > 0.0)) {
				interpolated = Double.isNaN(interpolated) ? tick : Math.max(interpolated, tick);
			}
		}
		double clock = Double.isNaN(interpolated) ? any : interpolated;
		if (!Double.isNaN(clock)) {
			view.clock = Math.max(Math.min(clock, now), now - AttachSettings.poseHistoryTicks);
			view.clockArrival = now;
		}
	}

	/** Le vaisseau figure-t-il déjà dans la vue en cours de lecture ? */
	private static boolean inView(HullView view, int shipId) {
		for (int i = 0; i < view.viewSize; i++) {
			if (view.viewIds[i] == shipId) {
				return true;
			}
		}
		return false;
	}

	/** Le vaisseau est-il à portée de vue de la boîte {@code box} : rayon de vue, plus sa portée pendant le retard {@code lag} ? */
	private static boolean inViewRange(ShipEntity ship, AABB box, double lag) {
		double seconds = lag * ShipPhysics.TICK_SECONDS;
		double reach = AttachSettings.hullViewRadius + seconds * ShipSettings.maxLinearSpeed
			+ Math.min(seconds * ShipSettings.maxAngularSpeed, 1.0) * ship.getBoundingRadius() + REACH_MARGIN;
		return near(ship.getWorldBounds(), reach, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
	}

	/**
	 * Recalage d'horloge en arrière annoncé pour le vaisseau du rang {@code slot} (compte changé depuis la vue précédente) : le
	 * plancher de ses ticks est oublié, au plus une fois par {@link AttachSettings#hullResyncCooldown} ticks ; l'écart depuis sa
	 * pose jugée sera rejoué comme un recul. Le premier compte reçu est seulement noté.
	 */
	private static void resync(HullView view, int slot, int announced, long now) {
		int count = announced & 0xFF;
		if (view.resyncs[slot] >= 0 && view.resyncs[slot] != count
			&& (view.resyncTicks[slot] == Long.MIN_VALUE || now - view.resyncTicks[slot] >= AttachSettings.hullResyncCooldown)) {
			view.floors[slot] = Double.NaN;
			view.resyncTicks[slot] = now;
		}
		view.resyncs[slot] = count;
	}

	/**
	 * Durée d'extrapolation retenue d'une entrée : celle annoncée si elle est dans {@code ]0, MAX_EXTRAPOLATION_TICKS]} et part d'un
	 * tick entier ({@code poseTick − extrapolation}) enregistré dans l'historique, au plus maintenant, sans téléportation depuis ;
	 * sinon 0 (pose interpolée au tick annoncé, borné).
	 */
	private static double extrapolation(ShipEntity ship, ShipViewPayload.Entry entry, long now) {
		double duration = entry.extrapolation();
		if (!(duration > 0.0) || duration > PoseTimeline.MAX_EXTRAPOLATION_TICKS + 1.0E-9) {
			return 0.0;
		}
		double baseTick = entry.poseTick() - duration;
		long base = Math.round(baseTick);
		if (Math.abs(baseTick - base) > 1.0E-6 || base > now || ship.teleportedSince(base) || ship.poseHistory().entry(base) == null) {
			return 0.0;
		}
		return duration;
	}

	/**
	 * Plus petit tick de vue admis pour le vaisseau du rang {@code slot} (−1 : non suivi) : {@code now − lag}, et au plus
	 * {@link AttachSettings#poseTickRewind} ticks sous son plancher.
	 */
	static double lowerBound(HullView view, int slot, long now, double lag) {
		return below(slot >= 0 ? view.floors[slot] : Double.NaN, now, lag);
	}

	/**
	 * Départ du rejeu d'un vaisseau sans pose jugée (rang {@code slot}, −1 : non suivi) : comme {@link #lowerBound}, mais depuis le
	 * plancher d'avant sa dernière vue ({@link HullView#startFloors}) : une vue qui saute en avant relève son propre plancher, elle ne
	 * déplace pas le départ de son rejeu.
	 */
	static double fallbackStart(HullView view, int slot, long now, double lag) {
		return below(slot >= 0 ? view.startFloors[slot] : Double.NaN, now, lag);
	}

	/** {@code now − lag}, et au plus {@link AttachSettings#poseTickRewind} ticks sous le plancher {@code floor} (NaN : aucun) ; au plus maintenant. */
	private static double below(double floor, long now, double lag) {
		double lower = now - lag;
		if (!Double.isNaN(floor)) {
			lower = Math.max(lower, floor - AttachSettings.poseTickRewind);
		}
		return Math.min(lower, now);
	}

	/**
	 * État du joueur, effacé s'il a changé de niveau. Jamais de session créée pour un joueur déconnecté (onzième passage, M-10.1 :
	 * Fabric annonce le départ en tête de {@code PlayerList.remove}, avant la descente de monture ; une session recréée après
	 * {@link ServerShipAttachments#leave} consommait l'archive, servait à la reconnexion avec un {@code since} périmé, et fuyait) :
	 * sa session s'il en a encore une, sinon une vue jetable, vide, qui ne touche pas à l'archive.
	 */
	static HullView view(ServerPlayer player) {
		ServerShipAttachments.Session session = player.hasDisconnected() ? ServerShipAttachments.existingSession(player)
			: ServerShipAttachments.session(player);
		if (session == null) {
			HullView gone = new HullView();
			gone.level = player.level();
			return gone;
		}
		HullView view = session.hullView;
		if (view.level != player.level()) {
			long now = player.level().getGameTime();
			view.since = view.level != null ? now : now - player.tickCount;
			// Session neuve (arrivée, reconnexion) : les mémoires gardées à son départ lui sont rendues (dixième passage, B-1).
			view.restorePending = view.level == null;
			if (view.level != null) {
				view.clear();
			}
			view.level = player.level();
		}
		// Vaisseau pas encore chargé : réessayé au plus une fois par tick (onzième passage, M-10.5).
		if (view.restorePending && view.restoreDue(player.level().getGameTime())) {
			view.restorePending = CrushArchive.restore(player, view);
		}
		return view;
	}

	/** Joueur hors contrôle (créatif, spectateur, règle) : vue abandonnée, rupture de continuité à son retour. */
	private static void release(ServerPlayer player) {
		ServerShipAttachments.Session session = ServerShipAttachments.existingSession(player);
		if (session != null) {
			session.hullView.viewPending = false;
			session.hullView.unguarded = true;
		}
	}

	// --- Paquet de position vanilla (mixin C3i) ------------------------------------------------

	/**
	 * Mixin C3i, dans {@code handleMovePlayer}, pour un paquet que le rejeu vanilla allait accepter (boîte de départ {@code oldBox},
	 * pieds annoncés {@code x, y, z}) : vrai pour le refuser (vanilla renvoie alors le joueur à son départ). Pour chaque vaisseau en
	 * mouvement qui a pu approcher le pas, à la pose que voyait le client (sa vue, sinon le plus grand tick de sa vue, sinon son
	 * horloge) :
	 * <ol>
	 *   <li>rejeu des poussées de la coque sur la position de départ, de sa dernière pose jugée (à défaut, du repli
	 *       {@link #fallbackStart}) à celle-ci, tick par tick en avant comme en arrière ({@link HullPath#replay}, sortie libre dans le
	 *       monde, comme le client) ;</li>
	 *   <li>le pas de ce point aux pieds annoncés ne fait aucun nouveau contact avec ses blocs ({@link HullPath#reachable}, boîte
	 *       orientée exacte, accroupie si la touche l'est).</li>
	 * </ol>
	 * Rejeux indépendants, vaisseau par vaisseau. Un jugement près d'une coque est pris dans le seau du joueur avant tout examen
	 * vaisseau par vaisseau ; seau vide : refusé. Accepté, les poses jugées avancent ; refusé, rien ne change. Un paquet sans
	 * déplacement n'est pas jugé, mais la position jugée suit le pas accepté (une dérive de moins d'un millionième de bloc par
	 * paquet ne rompt plus la continuité) ; sa vue reste en attente (rejeu à l'arrêt à la vue suivante). Écrasé contre un vaisseau
	 * au repos (huitième passage) : un pas qui traverse une forme que la boîte de départ recoupe est refusé
	 * ({@link #crossesRestingHull}).
	 */
	public static boolean refusesMove(ServerPlayer player, AABB oldBox, double x, double y, double z) {
		ServerLevel level = player.level();
		if (ShipManager.get(level).size() == 0 || ShipAttachable.isAttached(player)) {
			return false;
		}
		if (!guarded(player)) {
			release(player);
			return false;
		}
		double startX = (oldBox.minX + oldBox.maxX) * 0.5;
		double startY = oldBox.minY;
		double startZ = (oldBox.minZ + oldBox.maxZ) * 0.5;
		if (Math.abs(x - startX) <= SAME_PLACE && Math.abs(y - startY) <= SAME_PLACE && Math.abs(z - startZ) <= SAME_PLACE) {
			// Accepté sans jugement : vanilla place le joueur aux pieds annoncés, la position jugée les suit.
			view(player).judgedAt(x, y, z);
			return false;
		}
		long begin = System.nanoTime();
		try {
			if (crossesRestingHull(player, level, oldBox, x - startX, y - startY, z - startZ)) {
				view(player).viewPending = false;
				ServerShipAttachments.session(player).hullRefusals++;
				SpaceCraft.LOGGER.debug("{} : déplacement refusé, écrasé, à travers la coque d'un vaisseau au repos", player.getScoreboardName());
				return true;
			}
			return judge(player, level, oldBox, startX, startY, startZ, x, y, z);
		} finally {
			nanos += System.nanoTime() - begin;
		}
	}

	/**
	 * Écrasé contre un vaisseau au repos (huitième passage, règle de l'écrasement) : la boîte de départ {@code oldBox} recoupe ses blocs
	 * (pose courante, la même pour tous), et le pas {@code dx, dy, dz} en traverse une forme ou en touche une nouvelle
	 * ({@link HullPath#reachable}, selon la mémoire de l'écrasement, neuvième passage) ? La physique vanilla (recopiée pour les
	 * vaisseaux) ignore ce que la boîte recoupe déjà : un joueur écrasé monterait sinon au travers du plancher, dans la cabine. Il sort
	 * dans le sens d'arrivée de la coque (un trou creusé sous lui). Au repos : pose inchangée sur la fenêtre du client (I-C, comme les
	 * candidats d'un jugement : {@link #moving}).
	 */
	private static boolean crossesRestingHull(ServerPlayer player, ServerLevel level, AABB oldBox, double dx, double dy, double dz) {
		ShipManager ships = ShipManager.get(level);
		if (!ships.anyIntersecting(oldBox)) {
			return false;
		}
		Vec3 delta = new Vec3(dx, dy, dz);
		HullView view = view(player);
		long now = level.getGameTime();
		double lag = ServerShipAttachments.maxPoseLag(player);
		for (ShipEntity ship : ships.intersecting(oldBox)) {
			if (ship.isRemoved() || ship.isUnreadable() || moving(ship, now, lag)) {
				continue;
			}
			ShipTransform pose = ship.getTransform();
			AABB local = pose.toLocalAabb(oldBox);
			if (ShipLocalCollider.isFree(ship.getStorage(), local)) {
				continue;
			}
			// Sans mémoire, un vaisseau immobile : formes changées avec preuve, sinon coincé (dixième passage, B-1).
			HullPath.Crush memory = memory(player, view, ship, now, view.scratchCrush);
			HullPath.classify(ship.getStorage(), local, Vec3.ZERO, memory);
			if (!HullPath.reachable(ship.getStorage(), pose, oldBox, delta, AttachSettings.contactSlack, memory)) {
				return true;
			}
		}
		return false;
	}

	/** Jugement d'un paquet de position ({@link #refusesMove}), départ {@code start}, pieds annoncés {@code x, y, z}. */
	private static boolean judge(ServerPlayer player, ServerLevel level, AABB oldBox, double startX, double startY, double startZ, double x,
		double y, double z) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		HullView view = view(player);
		long now = level.getGameTime();
		double lag = ServerShipAttachments.maxPoseLag(player);
		if (view.unguarded) {
			rupture(player, view, now, lag);
		}
		syncPosition(view, startX, startY, startZ);
		double clockTick = clockTick(player, view, now, lag);
		float width = player.getBbWidth();
		float height = player.getBbHeight();
		double half = width / 2.0;
		double minX = Math.min(oldBox.minX, x - half);
		double minY = Math.min(oldBox.minY, y);
		double minZ = Math.min(oldBox.minZ, z - half);
		double maxX = Math.max(oldBox.maxX, x + half);
		double maxY = Math.max(oldBox.maxY, y + height);
		double maxZ = Math.max(oldBox.maxZ, z + half);
		if (!collectNear(view, level, minX, minZ, maxX, maxZ, lag)) {
			view.viewPending = false;
			commit(view, view.candidates, null, null, clockTick, x, y, z);
			return false;
		}
		if (!takeJudgement(player, view)) {
			view.near.clear();
			view.viewPending = false;
			session.hullRefusals++;
			SpaceCraft.LOGGER.debug("{} : déplacement refusé près d'une coque en mouvement, seau de jugements vide", player.getScoreboardName());
			return true;
		}
		List<ShipEntity> candidates = candidates(view, minX, minY, minZ, maxX, maxY, maxZ, lag, now);
		try {
			if (candidates.isEmpty()) {
				view.viewPending = false;
				commit(view, candidates, null, null, clockTick, x, y, z);
				return false;
			}
			double[] ticks = view.candidateTicks(candidates.size());
			double[] extrapolations = view.candidateExtrapolations(candidates.size());
			ShipTransform[] seens = view.candidatePoses(candidates.size());
			HullPath.Crush[] crushes = view.candidateCrushes(candidates.size());
			Vec3 start = new Vec3(startX, startY, startZ);
			Vec3 target = new Vec3(x, y, z);
			float stepHeight = player.isShiftKeyDown() ? Math.min(height, player.getDimensions(Pose.CROUCHING).height()) : height;
			for (int i = 0; i < candidates.size(); i++) {
				ShipEntity ship = candidates.get(i);
				int slot = view.candidateSlot(ship.getId(), now, candidates);
				int index = view.viewIndex(ship.getId());
				ticks[i] = shipTick(player, view, slot, index, ship, now, lag);
				extrapolations[i] = index >= 0 ? view.viewExtrapolations[index] : 0.0;
				seens[i] = viewPose(ship, ticks[i], extrapolations[i], now);
			}
			// Vaisseaux perdus (pose jugée hors de l'historique, ou changement de branche trop long : BL-3, neuvième passage BL-B) : jugés
			// à la pose courante, le joueur sorti de leur emprise s'il y est ; poussé, le paquet est refusé (le client reçoit la position
			// du serveur).
			Vec3 rescued = rescueLost(player, view, candidates, ticks, extrapolations, start, now, lag);
			if (rescued != null) {
				// Refusé : vanilla renvoie le joueur à son départ (téléportation de refus), puis il est sorti de l'emprise
				// ({@link #onTeleported}, sinon en fin de tick).
				view.viewPending = false;
				session.hullRefusals++;
				view.rescueTo = rescued;
				return true;
			}
			ShipTransform[][] paths = view.candidatePaths(candidates.size());
			int work = 0;
			for (int i = 0; i < candidates.size(); i++) {
				ShipEntity ship = candidates.get(i);
				int slot = view.candidateSlot(ship.getId(), now, candidates);
				paths[i] = path(ship, replayFrom(view, slot, ship, now, lag), startExtrapolation(view, slot, ship), ticks[i], extrapolations[i],
					seens[i], now);
				work += paths[i].length - 1;
			}
			if (!payWork(player, view, work)) {
				view.viewPending = false;
				session.hullRefusals++;
				SpaceCraft.LOGGER.debug("{} : déplacement refusé près d'une coque en mouvement, rejeu de {} échantillons au-delà du seau",
					player.getScoreboardName(), work);
				return true;
			}
			for (int i = 0; i < candidates.size(); i++) {
				ShipEntity ship = candidates.get(i);
				ShipTransform seen = seens[i];
				HullPath.Crush crush = memory(player, view, ship, now, crushes[i]);
				Vec3 feet = replay(player, ship, paths[i], start, obstacles(player, ship, candidates, seens, now, lag), crush).feet();
				if (!HullPath.reachable(ship.getStorage(), seen, AttachFrames.box(width, stepHeight, feet), target.subtract(feet),
					AttachSettings.contactSlack, crush)) {
					view.viewPending = false;
					session.hullRefusals++;
					SpaceCraft.LOGGER.debug("{} : déplacement de {} à {} refusé, nouveau contact avec la coque du vaisseau {} (pose {})",
						player.getScoreboardName(), start, target, ship.getId(), ticks[i]);
					return true;
				}
				// Contact pris par le pas (dans le jeu) : arrivé à rebours du pas, il en ressortira par où il est entré (dixième passage).
				HullPath.stepped(ship.getStorage(), seen.toLocalAabb(AttachFrames.box(width, height, target)),
					seen.toLocalDir(target.subtract(feet)), crush);
			}
			view.viewPending = false;
			commit(view, candidates, ticks, extrapolations, clockTick, x, y, z);
			rememberCrushes(player, view, candidates, crushes, seens, target, target);
			return false;
		} finally {
			candidates.clear();
		}
	}

	// --- Joueur immobile -----------------------------------------------------------------------

	/**
	 * Rejeu à l'arrêt, déclenché par la vue suivante (pas en fin de tick : le paquet de position du même tick client peut arriver au
	 * tick serveur suivant, la poussée serait alors faite deux fois) : la vue en attente n'a été suivie d'aucun déplacement ; le
	 * client honnête n'a donc pas été poussé à cette pose. Les coques sont rejouées sur la position serveur jusqu'à elle, l'une après
	 * l'autre ; poussé de plus que le jeu, le joueur est déplacé et le client corrigé ({@link ServerShipAttachments.Session#hullPushes}) ;
	 * sinon la position jugée reste la vraie. Au plus un par tick serveur ; sauté tant qu'une téléportation attend sa confirmation (pas
	 * de corrections empilées). Déclenché par le client (dixième passage, M-1) : le premier échantillon de chaque candidat est du
	 * travail du serveur (neuvième passage, BL-B : borné par tick, {@link #serverWork} ; l'arrêt honnête, un échantillon par coque et
	 * par tick, ne vide pas le seau que ses paquets videraient), le reste est pris dans le seau du joueur ; sinon rien n'est fait.
	 */
	private static void standstill(ServerPlayer player, HullView view, long now, double lag) {
		if (awaiting(player) || !pushable(player) || view.standstillTick == now) {
			return;
		}
		view.standstillTick = now;
		Vec3 feet = player.position();
		syncPosition(view, feet.x, feet.y, feet.z);
		double clockTick = clockTick(player, view, now, lag);
		AABB box = player.getBoundingBox();
		if (!collectNear(view, player.level(), box.minX, box.minZ, box.maxX, box.maxZ, lag)) {
			commit(view, view.candidates, null, null, clockTick, feet.x, feet.y, feet.z);
			return;
		}
		List<ShipEntity> candidates = candidates(view, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, lag, now);
		try {
			if (candidates.isEmpty()) {
				commit(view, candidates, null, null, clockTick, feet.x, feet.y, feet.z);
				return;
			}
			double[] ticks = view.candidateTicks(candidates.size());
			double[] extrapolations = view.candidateExtrapolations(candidates.size());
			ShipTransform[] seens = view.candidatePoses(candidates.size());
			for (int i = 0; i < candidates.size(); i++) {
				ShipEntity ship = candidates.get(i);
				int slot = view.candidateSlot(ship.getId(), now, candidates);
				int index = view.viewIndex(ship.getId());
				ticks[i] = shipTick(player, view, slot, index, ship, now, lag);
				extrapolations[i] = index >= 0 ? view.viewExtrapolations[index] : 0.0;
				seens[i] = viewPose(ship, ticks[i], extrapolations[i], now);
			}
			Vec3 rescued = rescueLost(player, view, candidates, ticks, extrapolations, feet, now, lag);
			if (rescued != null) {
				correct(player, rescued, "pose jugée perdue");
				return;
			}
			Vec3 at = replayAll(player, view, candidates, ticks, extrapolations, seens, feet, now, lag, true);
			if (at == null) {
				return;
			}
			boolean pushed = at.distanceToSqr(feet) > AttachSettings.contactSlack * AttachSettings.contactSlack;
			Vec3 judged = pushed ? at : feet;
			commit(view, candidates, ticks, extrapolations, clockTick, judged.x, judged.y, judged.z);
			rememberCrushes(player, view, candidates, view.candidateCrushes(candidates.size()), seens, judged, at);
			if (pushed) {
				correct(player, at, "à l'arrêt");
			}
		} finally {
			candidates.clear();
		}
	}

	// --- Fin de tick ---------------------------------------------------------------------------

	/**
	 * Fin de tick d'un joueur non attaché (après le tick des vaisseaux) : un client muet (plus de vue ni de paquet jugé) n'est pas
	 * laissé dans une coque qui passe sur lui. Les coques sont rejouées sur sa position serveur jusqu'à une pose en retard sur toute
	 * pose qu'un client honnête pourrait n'avoir pas encore traitée : {@code max(τ_jugé, horloge + écoulé − (grâce + lagTicks))},
	 * jamais sous {@code now − maxPoseLag}, jamais en arrière. Sorties de 2 blocs au plus, puis, englouti, de
	 * {@link AttachSettings#hullPinnedReach} ; sans sortie libre (balayée), le joueur est laissé
	 * ({@link ServerShipAttachments.Session#hullPinned}). Rien n'est fait (ni requête) pour un client actif : position jugée à une
	 * pose plus récente, ni tant qu'une téléportation attend sa confirmation (une seule correction à la fois). Une position changée
	 * hors de tout jugement et de toute téléportation (rare : piston, autre mod) garde la continuité : le rejeu suivant part des poses
	 * jugées, sur la nouvelle position. Appelée par {@code ServerShipAttachments.endPlayerTick} ; publique pour les mesures de coût.
	 */
	public static void endTick(ServerPlayer player) {
		// Avant tout rejeu : une coque dont une téléportation l'a sorti ne l'écrase plus.
		SafeArrival.leaveCrush(player);
		ServerLevel level = player.level();
		if (ShipManager.get(level).size() == 0 || ShipAttachable.isAttached(player)) {
			return;
		}
		if (!guarded(player)) {
			release(player);
			return;
		}
		if (!pushable(player)) {
			return;
		}
		long begin = System.nanoTime();
		try {
			// Sortie notée par un paquet refusé que vanilla n'a pas suivi d'une téléportation (filet).
			applyRescue(player);
			if (awaiting(player)) {
				// Téléportation non confirmée (BL-3) : la position est au serveur ; la coque est rejouée jusqu'à la pose courante, et la
				// correction réémise si elle le recouvre. Jamais figé : la pose jugée suit maintenant.
				settle(player, view(player), level.getGameTime(), ServerShipAttachments.maxPoseLag(player));
			} else {
				endTick(player, level);
			}
		} finally {
			nanos += System.nanoTime() - begin;
		}
	}

	private static void endTick(ServerPlayer player, ServerLevel level) {
		HullView view = view(player);
		long now = level.getGameTime();
		double lag = ServerShipAttachments.maxPoseLag(player);
		if (view.unguarded) {
			rupture(player, view, now, lag);
		}
		Vec3 feet = player.position();
		syncPosition(view, feet.x, feet.y, feet.z);
		if (Double.isNaN(view.positionTick)) {
			// Position sans jugement (première, ou après une rupture) : le client y est depuis son horloge par défaut, pas plus tôt.
			view.positionTick = Math.max(Math.max(defaultTick(player, view, now), now - lag), Math.min(view.since, now));
		}
		double floor = now - lag;
		if (!Double.isNaN(view.clock)) {
			double grace = AttachSettings.hullGraceTicks + ShipBlocksAround.lagTicks(player.connection.latency());
			floor = Math.max(floor, Math.min(view.clock + (now - view.clockArrival), now) - grace);
		}
		if (view.positionTick >= floor) {
			return;
		}
		double pose = floor;
		AABB box = player.getBoundingBox();
		if (!collectNear(view, level, box.minX, box.minZ, box.maxX, box.maxZ, lag)) {
			commit(view, view.candidates, null, null, pose, feet.x, feet.y, feet.z);
			return;
		}
		// Travail du serveur (neuvième passage, BL-B) : jamais pris dans le seau du joueur, que des paquets refusés videraient ; une fois
		// par tick, court puisqu'il enregistre à chaque fois, borné ({@link #serverWork}).
		List<ShipEntity> candidates = candidates(view, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, lag, now);
		try {
			if (candidates.isEmpty()) {
				commit(view, candidates, null, null, pose, feet.x, feet.y, feet.z);
				return;
			}
			double[] ticks = view.candidateTicks(candidates.size());
			double[] extrapolations = view.candidateExtrapolations(candidates.size());
			ShipTransform[] arrivals = view.candidatePoses(candidates.size());
			HullPath.Crush[] crushes = view.candidateCrushes(candidates.size());
			for (int i = 0; i < candidates.size(); i++) {
				ticks[i] = pose;
				extrapolations[i] = 0.0;
			}
			Vec3 rescued = rescueLost(player, view, candidates, ticks, extrapolations, feet, now, lag);
			if (rescued != null) {
				correct(player, rescued, "pose jugée perdue");
				return;
			}
			ShipTransform[][] paths = view.candidatePaths(candidates.size());
			int work = 0;
			for (int i = 0; i < candidates.size(); i++) {
				ShipEntity ship = candidates.get(i);
				int slot = view.candidateSlot(ship.getId(), now, candidates);
				double from = replayFrom(view, slot, ship, now, lag);
				double to = Math.max(from, pose);
				ticks[i] = to;
				arrivals[i] = CarrySweep.poseAt(ship, to, now);
				paths[i] = path(ship, from, startExtrapolation(view, slot, ship), to, 0.0, arrivals[i], now);
				work += paths[i].length - 1;
			}
			if (!serverWork(view, player, work)) {
				return;
			}
			Vec3 at = feet;
			float width = player.getBbWidth();
			float height = player.getBbHeight();
			for (int i = 0; i < candidates.size(); i++) {
				ShipEntity ship = candidates.get(i);
				HullPath.WorldProbe obstacles = obstacles(player, ship, candidates, arrivals, now, lag);
				ShipTransform[] path = paths[i];
				HullPath.Crush crush = memory(player, view, ship, now, crushes[i]);
				chained(player, ship, path[0], feet, at, crush);
				HullPath.Replay replay = replay(player, ship, path, at, obstacles, crush);
				at = replay.feet();
				if (replay.engulfed()) {
					AABB engulfed = AttachFrames.box(width, height, at);
					ShipTransform before = path[Math.max(0, path.length - 2)];
					ShipTransform last = path[path.length - 1];
					HullPath.Exit far = HullPath.exit(ship.getStorage(), last, engulfed, AttachSettings.hullPinnedReach, obstacles, before, null,
						crush);
					if (far != null) {
						at = at.add(far.world());
						crush.reset();
					} else {
						ServerShipAttachments.session(player).hullPinned++;
						SpaceCraft.LOGGER.debug("{} : écrasé ou englouti dans la coque du vaisseau {}, aucune sortie valide à {} blocs",
							player.getScoreboardName(), ship.getId(), AttachSettings.hullPinnedReach);
					}
				}
			}
			boolean pushed = at.distanceToSqr(feet) > AttachSettings.contactSlack * AttachSettings.contactSlack;
			Vec3 judged = pushed ? at : feet;
			commit(view, candidates, ticks, extrapolations, pose, judged.x, judged.y, judged.z);
			rememberCrushes(player, view, candidates, crushes, arrivals, judged, at);
			if (pushed) {
				correct(player, at, "fin de tick");
			}
		} finally {
			candidates.clear();
		}
	}

	// --- Transitions ----------------------------------------------------------------------------

	/**
	 * Détachement : la position serveur (placée par le détachement) vaut au tick de vue {@code tick}, celui de la pose qui a servi au
	 * placement (huitième passage, BL-1), pour le vaisseau quitté {@code ship} (null : aucun) et pour les vaisseaux en mouvement
	 * proches. Un détachement annoncé par le client, placé à sa pose, donne son {@code poseTick} retenu ; placé à la pose courante
	 * (balayage arrêté, pose remplacée) ou imposé par le serveur (placé au point courant du vaisseau), maintenant. Borné à
	 * {@code [t − maxPoseLag, t]}. À maintenant, la position est au serveur : un vaisseau en mouvement qui la recouvre à la pose
	 * courante en sort le joueur, et son client est corrigé ({@link #settle}).
	 */
	public static void seed(ServerPlayer player, @Nullable ShipEntity ship, double tick) {
		seed(player, ship, tick, null);
	}

	/**
	 * Comme {@link #seed(ServerPlayer, ShipEntity, double)}, le joueur porté par {@code ship} jusque-là aux pieds locaux
	 * {@code carried} (son attache ; null : sa place, ramenée à la pose du tick {@code tick}) : sa boîte d'avant le détachement, pour
	 * retrouver l'arrivée d'une coque ({@link #rebuildArrivals}).
	 */
	public static void seed(ServerPlayer player, @Nullable ShipEntity ship, double tick, @Nullable Vec3 carried) {
		HullView view = view(player);
		ServerLevel level = player.level();
		long now = level.getGameTime();
		double lag = ServerShipAttachments.maxPoseLag(player);
		double seeded = Double.isNaN(tick) ? defaultTick(player, view, now) : tick;
		seeded = Math.max(Math.min(seeded, now), now - lag);
		view.viewPending = false;
		view.unguarded = false;
		view.broken();
		view.positionTick = seeded;
		Vec3 feet = player.position();
		view.judgedAt(feet.x, feet.y, feet.z);
		boolean guarded = ShipManager.get(level).size() > 0 && guarded(player);
		if (guarded) {
			anchor(player, view, now, lag, seeded);
		}
		if (ship != null) {
			int slot = view.slotFor(ship.getId(), now);
			if (slot >= 0) {
				judgeFrom(view, slot, ship, seeded, now);
			}
		}
		rebuildArrivals(player, view, ship, carried, seeded, now);
		if (guarded && seeded >= now && pushable(player)) {
			settle(player, view, now, lag);
		}
	}

	/** Ticks d'historique au plus remontés pour retrouver l'arrivée d'une coque sur un joueur détaché ({@link #rebuildArrivals}). */
	private static final int REBUILD_TICKS = 40;

	/**
	 * Détachement (dixième passage, B-1) : la mémoire de l'écrasement, effacée à l'attache, est reconstruite de l'historique des poses
	 * pour chaque vaisseau dont les blocs recoupent la boîte à la pose du tick {@code seeded} : le joueur était là (porté, ou retenu par
	 * un obstacle : {@code OBSTRUCTED}) ; la dernière pose où la boîte était libre, et la suivante, donnent l'arrivée de la coque
	 * ({@link HullPath#classify(ShipBlockStorage, AABB, AABB, HullPath.Crush)}). Porté par {@code carrier} (le vaisseau quitté), le
	 * joueur bougeait avec lui (onzième passage, M-10.4) : avant le tick du détachement, sa boîte suit la pose d'alors du porteur, à
	 * ses pieds locaux {@code carried} (son attache ; à défaut, sa place ramenée au porteur), et l'arrivée est celle d'un vaisseau par
	 * rapport à l'autre. Le porteur lui-même ne bouge pas par rapport à elle (recouvrement d'arrivée inconnue), sauf si le
	 * détachement l'a laissé ailleurs qu'à son attache (retenu par un obstacle : {@code OBSTRUCTED}) : le porteur arrive alors sur
	 * lui. Libre nulle part dans les {@link #REBUILD_TICKS} derniers ticks (vaisseau au repos compris) : inconnue, coincé (onzième
	 * passage, B-10.1 : la mémoire n'est plus oubliée ; seules les cases changées avec preuve sont levées). Pas à la reconnexion :
	 * le joueur n'était pas là.
	 */
	private static void rebuildArrivals(ServerPlayer player, HullView view, @Nullable ShipEntity carrier, @Nullable Vec3 carried, double seeded,
		long now) {
		ShipManager ships = ShipManager.get(player.level());
		AABB box = player.getBoundingBox();
		if (ships.size() == 0 || !ships.anyIntersecting(box)) {
			return;
		}
		boolean onBoard = carrier != null && !carrier.isRemoved();
		Vec3 onCarrier = !onBoard ? null : carried != null ? carried : CarrySweep.poseAt(carrier, seeded, now).toLocal(player.position());
		float width = player.getBbWidth();
		float height = player.getBbHeight();
		for (ShipEntity ship : ships.intersecting(box)) {
			if (ship.isRemoved() || ship.isUnreadable() || view.hasCrush(ship.getId())) {
				continue;
			}
			ShipBlockStorage storage = ship.getStorage();
			AABB seedBox = CarrySweep.poseAt(ship, seeded, now).toLocalAabb(box);
			if (ShipLocalCollider.isFree(storage, seedBox)) {
				continue;
			}
			ShipPoseHistory.Entry oldest = ship.poseHistory().oldest();
			double first = oldest != null ? oldest.tick() : seeded;
			HullPath.Crush memory = memory(player, view, ship, now, new HullPath.Crush());
			AABB overlapping = seedBox;
			for (int back = 1; back <= REBUILD_TICKS && seeded - back >= first - 1.0E-9; back++) {
				double tick = seeded - back;
				AABB world = onBoard ? AttachFrames.box(width, height, AttachFrames.worldPosition(CarrySweep.poseAt(carrier, tick, now), onCarrier,
					player.getEyeHeight())) : box;
				AABB earlier = CarrySweep.poseAt(ship, tick, now).toLocalAabb(world);
				if (ShipLocalCollider.isFree(storage, earlier)) {
					HullPath.classify(storage, overlapping, earlier, memory);
					break;
				}
				overlapping = earlier;
			}
			if (memory.kind() == HullPath.Crush.NONE) {
				HullPath.classify(storage, seedBox, (AABB) null, memory);
			}
			view.remember(ship.getId(), memory);
		}
	}

	/** Attache acceptée (revendication, attache imposée) : l'état du garde est effacé, le seau gardé. */
	public static void onAttached(ServerPlayer player) {
		ServerShipAttachments.Session session = ServerShipAttachments.existingSession(player);
		if (session != null) {
			session.hullView.clear();
			session.arrival = null;
			session.crushStreak = 0;
		}
	}

	/**
	 * Toute téléportation (mixin C3c, au début, par {@link ServerShipAttachments#onTeleport}) : la vue en attente est abandonnée (le
	 * client la précède d'une position qu'il n'aura plus).
	 */
	public static void onTeleport(ServerPlayer player) {
		ServerShipAttachments.Session session = ServerShipAttachments.existingSession(player);
		if (session != null) {
			session.hullView.viewPending = false;
			// Nouvel envoi (renvoi vanilla, téléportation) : il porte la position serveur, plus rien à renvoyer.
			session.hullView.resendOnConfirm = false;
			session.hullView.moved = false;
		}
	}

	/**
	 * Après toute téléportation (mixin C3c, au retour) : à la position jugée (refus vanilla ou du garde, poussée du garde, placement
	 * d'un détachement), rien ne change. Ailleurs, vraie téléportation (commande, perle, montée en selle ou descente) : rupture de
	 * continuité ({@link #rupture}).
	 */
	public static void onTeleported(ServerPlayer player) {
		ServerLevel level = player.level();
		if (!ShipAttachable.isAttached(player)) {
			ServerShipAttachments.afterTeleport(player);
			SafeArrival.afterTeleport(player, atJudgedPosition(player));
		}
		if (ShipManager.get(level).size() == 0 || ShipAttachable.isAttached(player)) {
			return;
		}
		if (applyRescue(player)) {
			return;
		}
		if (!guarded(player)) {
			release(player);
			return;
		}
		// Changement de niveau compris : l'état de l'ancien est effacé, la position est nouvelle.
		HullView view = view(player);
		Vec3 feet = player.position();
		if (view.isJudgedPosition(feet.x, feet.y, feet.z, SAME_PLACE)) {
			return;
		}
		rupture(player, view, level.getGameTime(), ServerShipAttachments.maxPoseLag(player));
	}

	/**
	 * Joueur gardé à sa position jugée : une téléportation qui l'y laisse est une correction, pas une arrivée. Pas au retour d'un joueur
	 * hors contrôle (créatif, {@link #release}) : sa position jugée est celle d'avant.
	 */
	private static boolean atJudgedPosition(ServerPlayer player) {
		ServerShipAttachments.Session session = ServerShipAttachments.existingSession(player);
		Vec3 feet = player.position();
		return session != null && guarded(player) && !session.hullView.unguarded && (session.hullView.rescueTo != null
			|| session.hullView.isJudgedPosition(feet.x, feet.y, feet.z, SAME_PLACE));
	}

	/**
	 * Sortie de l'emprise d'un vaisseau perdu notée par un paquet refusé ({@link HullView#rescueTo}, neuvième passage, BL-B), appliquée
	 * après la téléportation de refus de vanilla (vers le départ du paquet) : position serveur et cible de la téléportation en attente
	 * déplacées, renvoyées à la confirmation (le client n'a reçu que le départ). Faux si rien n'est noté.
	 */
	private static boolean applyRescue(ServerPlayer player) {
		ServerShipAttachments.Session session = ServerShipAttachments.existingSession(player);
		Vec3 to = session != null ? session.hullView.rescueTo : null;
		if (to == null) {
			return false;
		}
		session.hullView.rescueTo = null;
		session.hullPushes++;
		SpaceCraft.LOGGER.debug("{} sorti de l'emprise d'un vaisseau perdu : {} → {}", player.getScoreboardName(), player.position(), to);
		player.setPos(to.x, to.y, to.z);
		if (!moveAwaitingTarget(player, true)) {
			player.connection.teleport(to.x, to.y, to.z, player.getYRot(), player.getXRot());
		}
		return true;
	}

	/**
	 * Rupture de continuité (vraie téléportation, retour sous contrôle) : la position serveur devient la position jugée, et les
	 * vaisseaux en mouvement proches y sont jugés à la pose courante du serveur (il vient de placer le joueur là) : le premier rejeu
	 * redescend de là jusqu'à la pose que voit le client. Les autres vaisseaux repartiront du repli ({@link #fallbackStart}).
	 */
	private static void rupture(ServerPlayer player, HullView view, long now, double lag) {
		view.unguarded = false;
		view.viewPending = false;
		view.broken();
		view.positionTick = now;
		Vec3 feet = player.position();
		view.judgedAt(feet.x, feet.y, feet.z);
		anchor(player, view, now, lag, now);
	}

	/** Les vaisseaux en mouvement proches du joueur sont jugés au tick {@code tick} (rupture, détachement). Sans seau : rare, borné. */
	private static void anchor(ServerPlayer player, HullView view, long now, double lag, double tick) {
		AABB box = player.getBoundingBox();
		if (!collectNear(view, player.level(), box.minX, box.minZ, box.maxX, box.maxZ, lag)) {
			return;
		}
		List<ShipEntity> candidates = candidates(view, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, lag, now);
		try {
			for (int i = 0; i < candidates.size(); i++) {
				ShipEntity ship = candidates.get(i);
				int slot = view.candidateSlot(ship.getId(), now, candidates);
				if (slot >= 0) {
					judgeFrom(view, slot, ship, tick, now);
				}
			}
		} finally {
			candidates.clear();
		}
	}

	// --- Revendication --------------------------------------------------------------------------

	/**
	 * Chemin local d'une revendication (dixième passage, I-1) : la boîte locale {@code start} (repère du vaisseau revendiqué) va de
	 * {@code delta} sans nouveau contact avec ses blocs. Libre au départ : {@link ShipLocalCollider#clearPath}, boîte réduite du jeu.
	 * Si elle recoupe ses blocs (joueur écrasé sous un plancher posé), ce qu'elle recoupe est jugé selon la mémoire de l'écrasement,
	 * comme un pas ({@link HullPath#reachable}) : sans mémoire, formes changées avec preuve, sinon coincé ; un joueur coincé sous un
	 * plancher ne revendique pas la cabine au-dessus en le traversant.
	 */
	static boolean claimReachable(ServerPlayer player, ShipEntity ship, AABB start, Vec3 delta) {
		ShipBlockStorage storage = ship.getStorage();
		if (ShipLocalCollider.isFree(storage, start)) {
			return ShipLocalCollider.clearPath(storage, start.deflate(AttachSettings.contactSlack), delta);
		}
		HullView view = view(player);
		HullPath.Crush memory = memory(player, view, ship, player.level().getGameTime(), view.scratchCrush);
		HullPath.classify(storage, start, Vec3.ZERO, memory);
		return HullPath.reachable(storage, ShipTransform.IDENTITY, start, delta, AttachSettings.contactSlack, memory);
	}

	/**
	 * Départ du chemin local d'une revendication par un joueur non attaché d'un vaisseau en mouvement ({@link #moving}, pieds locaux
	 * à la pose {@code pose}, celle du {@code poseTick} retenu) : la position serveur, où la coque l'a poussé depuis sa dernière pose
	 * jugée (à défaut, du repli {@link #fallbackStart}, jamais du {@code poseTick} : même règle qu'un paquet de position) jusqu'à
	 * celle-ci. Si la coque le soulevait par en dessous au dernier échantillon, sur un vaisseau presque à plat, le client honnête
	 * s'attache sans être poussé, pieds relevés jusqu'à une place libre (de 0 à 0,6 bloc) : ce départ là. Null si la position serveur
	 * est engloutie dans la coque (aucune sortie libre de 2 blocs) : la revendication est refusée. Le chemin local qui suit
	 * ({@code ServerShipAttachments.claimPath}) compte les blocs du vaisseau revendiqué. N'écrit rien qui serve à un rejeu (refusée,
	 * rien ne change ; acceptée, l'état est effacé à l'attache).
	 */
	public static @Nullable Vec3 claimStart(ServerPlayer player, ShipEntity ship, ShipTransform pose, double poseTick) {
		HullView view = view(player);
		long now = player.level().getGameTime();
		double lag = ServerShipAttachments.maxPoseLag(player);
		if (view.unguarded) {
			rupture(player, view, now, lag);
		}
		if (awaiting(player)) {
			// Position au serveur, pas encore confirmée (BL-3) : aucune revendication depuis elle.
			return null;
		}
		Vec3 feet = player.position();
		syncPosition(view, feet.x, feet.y, feet.z);
		int slot = view.slot(ship.getId());
		double from = replayStart(view, slot, ship, now, lag);
		if (Double.isNaN(from) || branchSteps(ship, from, startExtrapolation(view, slot, ship), poseTick, 0.0, now) > MAX_BRANCH_STEPS) {
			// Pose jugée hors de l'historique (BL-3), ou changement de branche trop long (neuvième passage) : le chemin de la coque
			// depuis elle est perdu, revendication refusée.
			return null;
		}
		ShipTransform[] path = path(ship, from, startExtrapolation(view, slot, ship), poseTick, 0.0, pose, now);
		HullPath.Replay replay = replay(player, ship, path, feet, obstacles(player, ship, null, null, now, lag),
			memory(player, view, ship, now, new HullPath.Crush()));
		if (replay.engulfed()) {
			return null;
		}
		double eyeHeight = player.getEyeHeight();
		HullPath.Exit last = replay.last();
		if (last != null && last.lifted() && pose.toWorldDir(new Vec3(0.0, 1.0, 0.0)).y > AttachSettings.attachMaxTiltCos) {
			Vec3 lifted = freeFeet(player, ship, AttachFrames.feetFromEye(pose, replay.beforeLast().add(0.0, eyeHeight, 0.0), eyeHeight));
			if (lifted != null) {
				return lifted;
			}
		}
		return AttachFrames.feetFromEye(pose, replay.feet().add(0.0, eyeHeight, 0.0), eyeHeight);
	}

	/** Pieds locaux relevés jusqu'à une place libre, de 0 à 0,6 bloc par pas de 0,05 (comme l'attache du client), ou null. */
	private static @Nullable Vec3 freeFeet(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		for (int step = 0; step <= 12; step++) {
			Vec3 candidate = feet.add(0.0, step * 0.05, 0.0);
			if (ShipLocalCollider.isFree(ship.getStorage(), AttachFrames.localBox(player, candidate))) {
				return candidate;
			}
		}
		return null;
	}

	/**
	 * Poussées successives des {@code candidates} sur les pieds {@code feet} (travail du serveur : rejeu à l'arrêt, attente d'une
	 * confirmation), chacun rejoué de sa dernière pose jugée (à défaut, du repli ; perdu, de maintenant) jusqu'à la pose
	 * {@code seens[i]} du tick {@code ticks[i]} (extrapolée de {@code extrapolations[i]}), le long de ses branches ({@link #path}),
	 * avec la mémoire de l'écrasement (gardée dans {@code view.candidateCrushes}) ; pieds atteints, null si le travail du tick serveur
	 * est épuisé (rien n'est fait). Déclenché par le client ({@code clientTriggered} : rejeu à l'arrêt, dixième passage, M-1) : au-delà
	 * d'un échantillon par candidat, un jeton du seau du joueur par {@link AttachSettings#hullSamplesPerToken} échantillons ; seau vide,
	 * null aussi.
	 */
	private static @Nullable Vec3 replayAll(ServerPlayer player, HullView view, List<ShipEntity> candidates, double[] ticks,
		double[] extrapolations, ShipTransform[] seens, Vec3 feet, long now, double lag, boolean clientTriggered) {
		ShipTransform[][] paths = view.candidatePaths(candidates.size());
		HullPath.Crush[] crushes = view.candidateCrushes(candidates.size());
		int work = 0;
		for (int i = 0; i < candidates.size(); i++) {
			ShipEntity ship = candidates.get(i);
			int slot = view.candidateSlot(ship.getId(), now, candidates);
			paths[i] = path(ship, replayFrom(view, slot, ship, now, lag), startExtrapolation(view, slot, ship), ticks[i], extrapolations[i],
				seens[i], now);
			work += paths[i].length - 1;
		}
		int free = clientTriggered ? Math.min(work, candidates.size()) : work;
		if (!serverWork(view, player, free)) {
			return null;
		}
		if (work > free) {
			if (!takeTokens(player, view, Math.ceil((work - free) / AttachSettings.hullSamplesPerToken))) {
				return null;
			}
			paidSamples += work - free;
		}
		Vec3 at = feet;
		for (int i = 0; i < candidates.size(); i++) {
			ShipEntity ship = candidates.get(i);
			HullPath.WorldProbe obstacles = obstacles(player, ship, candidates, seens, now, lag);
			HullPath.Crush crush = memory(player, view, ship, now, crushes[i]);
			chained(player, ship, paths[i][0], feet, at, crush);
			at = replay(player, ship, paths[i], at, obstacles, crush).feet();
		}
		return at;
	}

	/**
	 * Le joueur est déplacé aux pieds {@code feet} par le garde (déjà jugés : la téléportation ne rompt rien), et son client corrigé.
	 * Pendant l'attente d'une confirmation (neuvième passage, I-A) : la position serveur et la cible de la téléportation en attente
	 * bougent, sans nouvel identifiant (vanilla n'accepte que la confirmation du dernier : un client dont l'aller-retour dure un tick
	 * ne confirmerait jamais, poussé à chaque tick). La cible déplacée est envoyée par le renvoi vanilla (20 ticks sans confirmation) ;
	 * confirmée, elle devient la position serveur (vanilla) sans renvoi : le client, à la cible reçue, se pousse lui-même hors de la
	 * coque à la pose qu'il voit, et son paquet suivant est jugé depuis elle (refusé, il est corrigé). Un renvoi à chaque
	 * confirmation, le serveur poussant encore pendant l'attente qu'il ouvre, tiendrait le client sans contrôle tant que la coque
	 * avance.
	 */
	private static void correct(ServerPlayer player, Vec3 feet, String cause) {
		ServerShipAttachments.session(player).hullPushes++;
		SpaceCraft.LOGGER.debug("{} poussé hors d'une coque en mouvement ({}) : {} → {}", player.getScoreboardName(), cause, player.position(), feet);
		player.setPos(feet.x, feet.y, feet.z);
		if (!moveAwaitingTarget(player, false)) {
			player.connection.teleport(feet.x, feet.y, feet.z, player.getYRot(), player.getXRot());
		}
	}

	/**
	 * Téléportation en attente : sa cible devient la position serveur, sans nouvel identifiant (I-A) ; renvoyée à la confirmation
	 * ({@code resend}) si elle diffère de celle que le client a reçue. Faux si rien n'attend.
	 */
	private static boolean moveAwaitingTarget(ServerPlayer player, boolean resend) {
		ServerGamePacketListenerImplAccessor connection = (ServerGamePacketListenerImplAccessor) player.connection;
		Vec3 sent = connection.spacecraft$awaitingPosition();
		if (sent == null) {
			return false;
		}
		Vec3 target = player.position();
		connection.spacecraft$setAwaitingPosition(target);
		view(player).moveAwaitingTarget(sent, target, resend);
		return true;
	}

	/**
	 * Client à recaler sur la position serveur (revendication refusée : il se croit attaché) : téléporté, ou, si une téléportation
	 * attend déjà sa confirmation, sa cible y est mise (aucun nouvel identifiant, I-A) et renvoyée à la confirmation si elle diffère
	 * de celle que le client a reçue.
	 */
	public static void resync(ServerPlayer player) {
		if (!moveAwaitingTarget(player, true)) {
			player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
		}
	}

	/**
	 * Confirmation d'une téléportation reçue (mixin, après {@code handleAcceptTeleportPacket}) : acceptée, la cible déplacée par un
	 * recalage depuis son envoi est renvoyée (nouvel identifiant), le client n'ayant reçu que l'ancienne. Jamais pour un joueur
	 * attaché : la cible suivait ses placements à bord ({@link ServerShipAttachments#followAwaitingTeleport}), et le client fait foi
	 * sur sa position locale ; un renvoi le détacherait (C3c).
	 */
	public static void onTeleportAccepted(ServerPlayer player) {
		ServerShipAttachments.Session session = ServerShipAttachments.existingSession(player);
		if (session == null || awaiting(player)) {
			return;
		}
		HullView view = session.hullView;
		boolean resend = view.resendOnConfirm;
		view.resendOnConfirm = false;
		view.moved = false;
		if (resend && !ShipAttachable.isAttached(player)) {
			player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
		}
	}

	// --- Jugement ------------------------------------------------------------------------------

	/**
	 * Phase large dans l'index ({@link ShipManager#collectNear}) autour de la zone {@code [min, max]} (plan horizontal), à la portée
	 * d'un vaisseau aux vitesses maximales pendant le retard {@code lag} (borné : latence plafonnée, {@link ShipBlocksAround#lagTicks}),
	 * dans {@code view.near} ; faux, rien d'alloué, si aucun vaisseau n'y est. Avant le seau de jugements : la suite, vaisseau par
	 * vaisseau ({@link #candidates}), n'est faite qu'un jugement pris.
	 */
	private static boolean collectNear(HullView view, ServerLevel level, double minX, double minZ, double maxX, double maxZ, double lag) {
		List<ShipEntity> near = view.near;
		near.clear();
		ShipManager manager = ShipManager.get(level);
		if (manager.size() == 0) {
			return false;
		}
		double seconds = lag * ShipPhysics.TICK_SECONDS;
		double reach = seconds * ShipSettings.maxLinearSpeed + Math.min(seconds * ShipSettings.maxAngularSpeed, 1.0) * ShipManager.LARGE_RADIUS
			+ REACH_MARGIN;
		if (!manager.collectNear(minX - reach, minZ - reach, maxX + reach, maxZ + reach, near)) {
			// Requête trop large pour l'index (rare) : tous les vaisseaux du niveau.
			near.addAll(manager.ships());
		}
		return !near.isEmpty();
	}

	/**
	 * Candidats d'un jugement parmi {@code view.near} ({@link #collectNear}) : vaisseaux en mouvement ({@link #moving}), lisibles,
	 * avec un historique (pas apparus dans ce tick), dont les blocs ont pu approcher la zone {@code [min, max]} pendant les {@code lag} derniers ticks : sa portée propre (vitesse
	 * maximale et rotation sur son rayon), puis la boîte de ses blocs à la pose la plus ancienne de la fenêtre et à la pose courante,
	 * élargie de sa rotation (comme les autres vaisseaux d'un balayage, {@link CarrySweep}). La liste rendue est à vider après usage.
	 * Bornes et rayon d'un vaisseau lus une fois par tick et par changement de son gestionnaire ({@link #facts}).
	 */
	private static List<ShipEntity> candidates(HullView view, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
		double lag, long now) {
		List<ShipEntity> out = view.candidates;
		out.clear();
		double seconds = lag * ShipPhysics.TICK_SECONDS;
		double linear = seconds * ShipSettings.maxLinearSpeed;
		double turn = Math.min(seconds * ShipSettings.maxAngularSpeed, 1.0);
		List<ShipEntity> near = view.near;
		Level level = null;
		ShipManager manager = null;
		long changes = 0L;
		// Parcours par rang : aucun itérateur alloué loin de tout (test hullGuardCost).
		for (int i = 0; i < near.size(); i++) {
			ShipEntity ship = near.get(i);
			ShipPoseHistory history = ship.poseHistory();
			if (ship.isRemoved() || ship.isUnreadable() || history.oldest() == null) {
				// Sans historique (apparu dans ce tick) : aucun client n'en a encore reçu de pose.
				continue;
			}
			examinedShips++;
			if (ship.level() != level) {
				level = ship.level();
				manager = ShipManager.get(level);
				changes = manager.changes();
			}
			facts(ship, history, manager, changes, now);
			AABB bounds = history.factsBounds;
			double radius = history.factsRadius;
			if (!near(bounds, linear + turn * radius + REACH_MARGIN, minX, minY, minZ, maxX, maxY, maxZ) || !moving(ship, now, lag)) {
				continue;
			}
			if (!near(bounds, REACH_MARGIN, minX, minY, minZ, maxX, maxY, maxZ)) {
				AABB swept = swept(ship, bounds, radius, now, lag);
				if (swept == null || !swept.intersects(minX, minY, minZ, maxX, maxY, maxZ)) {
					continue;
				}
			}
			out.add(ship);
		}
		near.clear();
		// Ordre des identifiants, celui du client (ClientAttachment#pushOutOfShips) : deux coques qui poussent le joueur dans le même
		// tick sont rejouées dans le même ordre des deux côtés (neuvième passage, I-C). Tri par insertion : rien d'alloué.
		for (int i = 1; i < out.size(); i++) {
			ShipEntity ship = out.get(i);
			int j = i - 1;
			while (j >= 0 && out.get(j).getId() > ship.getId()) {
				out.set(j + 1, out.get(j));
				j--;
			}
			out.set(j + 1, ship);
		}
		return out;
	}

	/**
	 * Bornes monde et rayon englobant de {@code ship} posés dans son historique ({@link ShipPoseHistory#factsBounds}), relus seulement
	 * au premier jugement du tick {@code now} ou si un vaisseau de son gestionnaire {@code manager} a changé depuis (compteur
	 * {@code changes}, {@link ShipManager#changes}). Vingt joueurs près d'un vaisseau le jugent vingt fois par tick : la lecture de
	 * l'entité (roues, stockage, centre de masse) en coûtait l'essentiel (§20.2). Mêmes valeurs que {@link ShipEntity#getWorldBounds}
	 * et {@link ShipEntity#getBoundingRadius}, qui ne changent qu'avec ce compteur.
	 */
	private static void facts(ShipEntity ship, ShipPoseHistory history, ShipManager manager, long changes, long now) {
		if (history.factsTick != now || history.factsChanges != changes || history.factsManager != manager) {
			history.factsBounds = ship.getWorldBounds();
			history.factsRadius = ship.getBoundingRadius();
			history.factsTick = now;
			history.factsChanges = changes;
			history.factsManager = manager;
		}
	}

	/**
	 * Vaisseaux autour de la boîte {@code box} du joueur (M-12.1, treizième passage) : phase large du serveur pour la pose (mixin C2b,
	 * {@link ShipEntityCollisions#poseBlocked}), dont le critère ({@link #isAround}) tient aussi la mémoire de l'écrasement
	 * ({@link #forgetStaleCrushes}). Ceux dont la boîte du monde la recoupe, et ceux en mouvement ({@link #moving}) dont le balayage
	 * sur la fenêtre de son client ({@link #swept}) la recoupe : la boîte courante d'une coque qui part a pu quitter la sienne alors
	 * que son client la voit encore sur lui (avant, seuls les premiers comptaient : relevé dans elle, mémoire oubliée trop tôt).
	 * L'écrasement lui-même ({@link #crushed}) reste jugé pour les vaisseaux que la boîte recoupe : l'étendre aux autres écraserait un
	 * tick le client honnête qu'une coque à 60 m/s engloutit à sa vue (il y est coincé lui aussi), ce que la règle de l'écrasement
	 * (poussé, jamais écrasé) exclut aujourd'hui ; décision laissée au joueur. Liste réutilisée, à ne pas garder ni modifier, en ordre
	 * quelconque. Calculée
	 * une fois par tick pour la boîte debout du joueur à ses pieds (et la boîte demandée), reprise tant que la boîte demandée y tient,
	 * qu'aucun vaisseau n'a bougé, n'est arrivé ni parti ({@link ShipManager#changes}) et que le retard est le même : un sur-ensemble,
	 * que chaque appelant juge ensuite au bloc près. Vide sans rien allouer sans vaisseau, ni loin de tout.
	 */
	static List<ShipEntity> shipsAround(ServerPlayer player, AABB box) {
		ServerLevel level = player.level();
		ShipManager ships = ShipManager.get(level);
		HullView view = view(player);
		List<ShipEntity> around = view.around;
		if (ships.size() == 0) {
			around.clear();
			view.aroundTick = Long.MIN_VALUE;
			view.aroundManager = null;
			return around;
		}
		long now = level.getGameTime();
		long changes = ships.changes();
		double lag = ServerShipAttachments.maxPoseLag(player);
		if (view.aroundTick == now && view.aroundManager == ships && view.aroundChanges == changes && view.aroundLag == lag
			&& view.aroundMinX <= box.minX && view.aroundMinY <= box.minY && view.aroundMinZ <= box.minZ && view.aroundMaxX >= box.maxX
			&& view.aroundMaxY >= box.maxY && view.aroundMaxZ >= box.maxZ) {
			return around;
		}
		// Boîte debout aux pieds (sans allocation), unie à la boîte demandée.
		EntityDimensions standing = player.getDimensions(Pose.STANDING);
		double half = standing.width() / 2.0;
		double minX = Math.min(box.minX, player.getX() - half);
		double minY = Math.min(box.minY, player.getY());
		double minZ = Math.min(box.minZ, player.getZ() - half);
		double maxX = Math.max(box.maxX, player.getX() + half);
		double maxY = Math.max(box.maxY, player.getY() + standing.height());
		double maxZ = Math.max(box.maxZ, player.getZ() + half);
		around.clear();
		List<ShipEntity> near = view.aroundNear;
		near.clear();
		double seconds = lag * ShipPhysics.TICK_SECONDS;
		double reach = seconds * ShipSettings.maxLinearSpeed + Math.min(seconds * ShipSettings.maxAngularSpeed, 1.0) * ShipManager.LARGE_RADIUS
			+ REACH_MARGIN;
		if (!ships.collectNear(minX - reach, minZ - reach, maxX + reach, maxZ + reach, near)) {
			// Requête trop large pour l'index (rare) : tous les vaisseaux du niveau.
			near.addAll(ships.ships());
		}
		// Parcours par rang : aucun itérateur alloué.
		for (int i = 0; i < near.size(); i++) {
			ShipEntity ship = near.get(i);
			if (!ship.isUnreadable() && isAround(ship, minX, minY, minZ, maxX, maxY, maxZ, now, lag)) {
				around.add(ship);
			}
		}
		near.clear();
		view.aroundTick = now;
		view.aroundManager = ships;
		view.aroundChanges = changes;
		view.aroundLag = lag;
		view.aroundMinX = minX;
		view.aroundMinY = minY;
		view.aroundMinZ = minZ;
		view.aroundMaxX = maxX;
		view.aroundMaxY = maxY;
		view.aroundMaxZ = maxZ;
		return around;
	}

	/**
	 * Critère de {@link #shipsAround} pour la zone {@code [min, max]} : vaisseau présent dont la boîte du monde la recoupe, ou en
	 * mouvement, avec un historique, dont le balayage sur la fenêtre {@code lag} la recoupe. Sans allocation (le balayage est en cache).
	 */
	private static boolean isAround(ShipEntity ship, double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long now,
		double lag) {
		if (ship.isRemoved()) {
			return false;
		}
		AABB bounds = ship.getWorldBounds();
		if (bounds.intersects(minX, minY, minZ, maxX, maxY, maxZ)) {
			return true;
		}
		if (ship.poseHistory().oldest() == null || !moving(ship, now, lag)) {
			return false;
		}
		AABB swept = swept(ship, bounds, ship.getBoundingRadius(), now, lag);
		return swept != null && swept.intersects(minX, minY, minZ, maxX, maxY, maxZ);
	}

	/**
	 * Boîte des blocs d'un vaisseau à la pose la plus ancienne de la fenêtre ({@code now − ⌈lag⌉}) et à la pose courante
	 * ({@code bounds}), élargie de sa rotation sur son rayon et de la marge ; null sans bloc. Mise en cache dans son historique pour le
	 * tick, le retard (en ticks entiers, jusqu'à quatre à la fois) et les bornes : les joueurs proches d'un même vaisseau la partagent.
	 */
	private static @Nullable AABB swept(ShipEntity ship, AABB bounds, double radius, long now, double lag) {
		ShipPoseHistory history = ship.poseHistory();
		int window = (int) Math.ceil(lag);
		for (int i = 0; i < ShipPoseHistory.SWEPT_CACHE; i++) {
			if (history.sweptTicks[i] == now && history.sweptLags[i] == window && history.sweptBounds[i] == bounds) {
				return history.swept[i];
			}
		}
		AABB local = AttachFrames.localBounds(ship);
		AABB swept = null;
		if (local != null) {
			ShipTransform before = CarrySweep.poseAt(ship, now - window, now);
			swept = before.toWorldAabb(local).minmax(bounds).inflate(radius * angle(before, ship.getTransform()) + REACH_MARGIN);
		}
		int slot = history.sweptNext;
		history.sweptNext = (slot + 1) % ShipPoseHistory.SWEPT_CACHE;
		history.sweptTicks[slot] = now;
		history.sweptLags[slot] = window;
		history.sweptBounds[slot] = bounds;
		history.swept[slot] = swept;
		return swept;
	}

	/**
	 * Vaisseau au repos (endormi, garé, ancré) dont la pose a changé depuis le tick {@code tick} : arrêté pendant la fenêtre, un client
	 * peut le voir encore en mouvement (l'historique est tenu même endormi). Historique commencé après ce tick (vaisseau apparu ou
	 * chargé depuis) : depuis sa première entrée (douzième passage, M-11.3 : un vaisseau de moins de {@code lag} ticks garé contre
	 * un joueur était aussitôt jugé à sa pose courante, en avance sur le client, qui y était écrasé et refusé). Sans allocation.
	 */
	private static boolean movedSince(ShipEntity ship, long tick) {
		ShipPoseHistory history = ship.poseHistory();
		ShipPoseHistory.Entry entry = history.entry(tick);
		if (entry == null) {
			ShipPoseHistory.Entry oldest = history.oldest();
			if (oldest == null || oldest.tick() <= tick) {
				return false;
			}
			entry = oldest;
		}
		ShipTransform current = ship.getTransform();
		return !entry.pose().position().equals(current.position()) || !entry.pose().rotation().equals(current.rotation());
	}

	/** {@code bounds} élargie de {@code reach} recoupe la zone (sans allocation). */
	private static boolean near(AABB bounds, double reach, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
		return bounds.minX - reach < maxX && bounds.maxX + reach > minX && bounds.minY - reach < maxY && bounds.maxY + reach > minY
			&& bounds.minZ - reach < maxZ && bounds.maxZ + reach > minZ;
	}

	/** Angle (radians) entre les rotations de deux poses. */
	private static double angle(ShipTransform a, ShipTransform b) {
		double dot = Math.min(1.0, Math.abs(new Quaterniond(a.rotation()).dot(b.rotation())));
		return 2.0 * Math.acos(dot);
	}

	/** Un jugement pris dans le seau du joueur (un jeton, avant tout examen vaisseau par vaisseau) ; faux, rien pris, s'il est vide. */
	private static boolean takeJudgement(ServerPlayer player, HullView view) {
		return takeTokens(player, view, 1.0);
	}

	/**
	 * Le reste du prix d'un jugement (huitième passage, I-5) : un jeton par {@link AttachSettings#hullSamplesPerToken} échantillons de
	 * rejeu ({@code work}, candidats × échantillons), le premier déjà pris ; faux, rien de plus pris, si le seau ou le plafond du tick
	 * ne le couvre pas.
	 */
	private static boolean payWork(ServerPlayer player, HullView view, int work) {
		double extra = Math.ceil(work / AttachSettings.hullSamplesPerToken) - 1.0;
		if (extra > 0.0 && !takeTokens(player, view, extra)) {
			return false;
		}
		paidSamples += work;
		return true;
	}

	private static boolean takeTokens(ServerPlayer player, HullView view, double tokens) {
		long tick = player.level().getServer().getTickCount();
		if (view.tokensTick != tick) {
			view.tokensTick = tick;
			view.tokensTaken = 0.0;
		}
		if (view.tokensTaken + tokens > AttachSettings.hullJudgementTokensPerTickCap) {
			return false;
		}
		if (!view.judgements.tryTake(tokens, tick, Util.getNanos(), AttachSettings.hullJudgementsPerTick, AttachSettings.hullJudgementsCapacity)) {
			return false;
		}
		view.tokensTaken += tokens;
		return true;
	}

	/**
	 * Position serveur {@code x, y, z} différente de la position jugée sans jugement ni téléportation (piston, autre mod) : elle
	 * devient la position jugée, les poses jugées restent (continuité gardée : l'écart sera rejoué sur la nouvelle position).
	 */
	private static void syncPosition(HullView view, double x, double y, double z) {
		if (!view.isJudgedPosition(x, y, z, SAME_PLACE)) {
			view.judgedAt(x, y, z);
		}
	}

	/**
	 * Horloge par défaut du client, sans vue en attente : sa dernière vue avancée du temps écoulé depuis son arrivée, ou, sans vue
	 * reçue, le retard d'affichage et la latence ({@link ShipBlocksAround#lagTicks}), jamais avant l'arrivée du joueur (dixième
	 * passage, {@link HullView#since} : son client n'a reçu aucune pose d'avant) ; au plus maintenant. Jamais un départ de rejeu :
	 * seulement une pose d'arrivée (vaisseau absent de la vue) ou l'activité du client (fin de tick).
	 */
	static double defaultTick(ServerPlayer player, HullView view, long now) {
		double tick = Double.isNaN(view.clock) ? Math.max(now - ShipBlocksAround.lagTicks(player.connection.latency()), view.since)
			: view.clock + (now - view.clockArrival);
		return Math.min(tick, now);
	}

	/**
	 * Tick de vue auquel vaudra la position jugée : le plus grand des entrées interpolées de la vue en attente (à défaut, de toutes),
	 * sinon l'horloge par défaut ; borné.
	 */
	private static double clockTick(ServerPlayer player, HullView view, long now, double lag) {
		double tick = !view.viewPending ? defaultTick(player, view, now) : Double.isNaN(view.viewMaxInterpolated) ? view.viewMax : view.viewMaxInterpolated;
		return Math.max(Math.min(tick, now), now - lag);
	}

	/**
	 * Pose jugée d'un vaisseau (rang {@code slot}, −1 : non suivi ; {@code index} dans la vue en attente, −1 : absent) : celle de la vue
	 * en attente (bornée à sa réception), sinon le plus grand tick de la vue, sinon l'horloge par défaut, bornée ({@link #lowerBound}) ;
	 * jamais avant le premier tick de son historique (apparu ou chargé depuis : il n'avait pas de pose avant, et un client qui ne le
	 * voit pas encore ne le voit pas plus tôt).
	 */
	private static double shipTick(ServerPlayer player, HullView view, int slot, int index, ShipEntity ship, long now, double lag) {
		double tick;
		if (index >= 0) {
			tick = view.viewTicks[index];
		} else {
			// Absent de la vue (I-4) : le plus grand tick des entrées interpolées, jamais d'une entrée extrapolée ou figée.
			tick = view.viewPending && !Double.isNaN(view.viewMaxInterpolated) ? view.viewMaxInterpolated : defaultTick(player, view, now);
			tick = Math.min(Math.max(tick, lowerBound(view, slot, now, lag)), now);
		}
		ShipPoseHistory.Entry oldest = ship.poseHistory().oldest();
		return oldest != null ? Math.max(tick, Math.min(oldest.tick(), now)) : tick;
	}

	/**
	 * Début du rejeu d'un vaisseau (rang {@code slot}, −1 : non suivi) : sa dernière pose jugée (génération courante, vaisseau non
	 * téléporté depuis) ; sans rang (I-1, plus de {@link HullView#MAX_SHIPS} candidats), le tick de la position jugée ; sinon le repli
	 * {@link #fallbackStart} (plancher d'avant sa dernière vue moins le recul admis, à défaut {@code now − maxPoseLag}), jamais avant le
	 * premier tick de l'historique du vaisseau (apparu ou chargé depuis : aucun client ne l'a vu avant). Jamais la pose d'arrivée.
	 * NaN : perdu (BL-3), la pose jugée (ou sa base extrapolée) est plus vieille que l'historique : rien ne la ramène en silence. Le
	 * tick de la position jugée d'un candidat sans rang n'est perdu que si l'historique a été tronqué ({@link ShipPoseHistory#truncated}) :
	 * plus vieux qu'un vaisseau apparu depuis, il repart de la première entrée.
	 */
	private static double replayStart(HullView view, int slot, ShipEntity ship, long now, double lag) {
		if (view.isRescued(ship.getId(), now)) {
			// Perdu, jugé à la pose courante dans ce tick (BL-B) : rejoué de maintenant.
			return now;
		}
		ShipPoseHistory.Entry oldest = ship.poseHistory().oldest();
		double first = oldest != null ? Math.min(oldest.tick(), now) : now;
		if (slot >= 0 && judgedValid(view, slot, ship)) {
			double judged = view.judged[slot];
			return judged - view.judgedExtrapolations[slot] < first - 1.0E-9 ? Double.NaN : Math.min(judged, now + PoseTimeline.MAX_EXTRAPOLATION_TICKS);
		}
		if (slot < 0 && !Double.isNaN(view.positionTick)) {
			if (view.positionTick < first - 1.0E-9) {
				// Plus vieux que l'historique : perdu si le vaisseau était déjà là (anneau tronqué) ; apparu ou chargé depuis la position
				// jugée, il n'a rien poussé avant sa première entrée : rejoué depuis elle.
				return ship.poseHistory().truncated() ? Double.NaN : first;
			}
			return Math.min(view.positionTick, now);
		}
		// Jamais d'avant l'arrivée du joueur (dixième passage) : un nouveau venu n'a pas été poussé avant d'être là.
		return Math.max(Math.max(fallbackStart(view, slot, now, lag), first), Math.min(view.since, now));
	}

	/** {@link #replayStart} après {@link #rescueLost} (un perdu y est jugé à maintenant) : jamais NaN. */
	private static double replayFrom(HullView view, int slot, ShipEntity ship, long now, double lag) {
		double from = replayStart(view, slot, ship, now, lag);
		return Double.isNaN(from) ? now : from;
	}

	/**
	 * Pose jugée d'un vaisseau au tick {@code tick} (rupture, détachement) : jamais avant la première entrée d'un historique non
	 * tronqué (neuvième passage : un vaisseau apparu depuis n'en devient pas perdu, il part de sa première entrée).
	 */
	private static void judgeFrom(HullView view, int slot, ShipEntity ship, double tick, long now) {
		ShipPoseHistory history = ship.poseHistory();
		ShipPoseHistory.Entry oldest = history.oldest();
		double from = oldest != null && !history.truncated() ? Math.max(tick, Math.min(oldest.tick(), now)) : tick;
		view.judge(slot, from, 0.0, ship);
	}

	/** Le rang {@code slot} porte-t-il une pose jugée valable de ce vaisseau (génération courante, pas téléporté depuis) ? */
	private static boolean judgedValid(HullView view, int slot, ShipEntity ship) {
		return view.hasJudged(slot) && view.teleports[slot] == ship.teleportCount();
	}

	/** Durée d'extrapolation de la pose de départ du rejeu ({@link #replayStart}) : celle de la pose jugée, 0 sinon. */
	private static double startExtrapolation(HullView view, int slot, ShipEntity ship) {
		return slot >= 0 && judgedValid(view, slot, ship) ? view.judgedExtrapolations[slot] : 0.0;
	}

	/**
	 * Poses du rejeu d'un vaisseau (huitième passage, BL-2), de la pose jugée (tick {@code from}, extrapolée de {@code fromExtrapolation}
	 * ticks) à la pose vue (tick {@code to}, extrapolée de {@code toExtrapolation}, pose {@code seen}) ; {@code [0]} est la pose de
	 * départ (exclue du rejeu). Chaque pose suit une branche : l'historique avant sa base, la pose extrapolée de l'entrée de base
	 * après (comme {@link PoseTimeline}). Le rejeu change de branche au tick de départ : un saut de plus de
	 * {@link AttachSettings#hullBranchStep} bloc (au point le plus déplacé) y est balayé par des poses interpolées ; puis chaque tick
	 * entier de la branche d'arrivée ({@link HullPath#samples}), jusqu'à la pose vue. Une pose extrapolée au-delà de maintenant n'est
	 * donc jamais atteinte d'un coup, et un retour d'une pose extrapolée vers l'historique (ou l'inverse) jamais sauté.
	 */
	static ShipTransform[] path(ShipEntity ship, double from, double fromExtrapolation, double to, double toExtrapolation, ShipTransform seen,
		long now) {
		ShipTransform start = branchPose(ship, from, fromExtrapolation, from, now);
		ShipTransform switched = branchPose(ship, to, toExtrapolation, from, now);
		int steps = (int) Math.min(branchSteps(ship, start, switched), MAX_BRANCH_STEPS);
		double[] ticks = HullPath.samples(from, to);
		ShipTransform[] path = new ShipTransform[1 + steps + ticks.length];
		path[0] = start;
		int n = 1;
		for (int i = 1; i <= steps; i++) {
			path[n++] = start.interpolate(switched, (double) i / steps);
		}
		for (double tick : ticks) {
			path[n++] = tick == to ? seen : branchPose(ship, to, toExtrapolation, tick, now);
		}
		return path;
	}

	/**
	 * Échantillons au plus du balayage d'un changement de branche (12 blocs au pas de 0,3) ; au-delà, le vaisseau est perdu (neuvième
	 * passage : jugé à la pose courante, {@link #rescueLost}), jamais des pas étirés.
	 */
	private static final int MAX_BRANCH_STEPS = 40;

	/** Pas du balayage du changement de branche de {@code start} à {@code switched} (0 sous {@link AttachSettings#hullBranchStep}). */
	private static double branchSteps(ShipEntity ship, ShipTransform start, ShipTransform switched) {
		double jump = displacement(ship, start, switched);
		return jump > AttachSettings.hullBranchStep ? Math.ceil(jump / AttachSettings.hullBranchStep) : 0.0;
	}

	/** Pas du balayage du changement de branche d'un rejeu de {@code from} à {@code to} ({@link #path}). */
	private static double branchSteps(ShipEntity ship, double from, double fromExtrapolation, double to, double toExtrapolation, long now) {
		return branchSteps(ship, branchPose(ship, from, fromExtrapolation, from, now), branchPose(ship, to, toExtrapolation, from, now));
	}

	/**
	 * Pose au tick {@code tick} de la branche de la pose vue au tick {@code viewTick}, extrapolée de {@code extrapolation} ticks :
	 * extrapolée de l'entrée de base (tick entier {@code viewTick − extrapolation}, enregistré, sans téléportation depuis) pour un tick
	 * qui la suit, l'historique sinon ({@link CarrySweep#poseAt}).
	 */
	private static ShipTransform branchPose(ShipEntity ship, double viewTick, double extrapolation, double tick, long now) {
		if (extrapolation > 0.0) {
			long base = Math.round(viewTick - extrapolation);
			if (tick >= base) {
				ShipPoseHistory.Entry entry = ship.teleportedSince(base) ? null : ship.poseHistory().entry(base);
				if (entry != null) {
					return PoseTimeline.extrapolate(entry.pose(), entry.velocity(), entry.angularVelocity(), (tick - base) * ShipPhysics.TICK_SECONDS);
				}
			}
		}
		return CarrySweep.poseAt(ship, tick, now);
	}

	/** Déplacement (blocs) d'une pose à l'autre au point le plus déplacé du vaisseau : centre de masse, plus la rotation sur son rayon. */
	private static double displacement(ShipEntity ship, ShipTransform a, ShipTransform b) {
		Vector3dc com = a.centerOfMass();
		Vec3 local = new Vec3(com.x(), com.y(), com.z());
		return a.toWorld(local).distanceTo(b.toWorld(local)) + angle(a, b) * ship.getBoundingRadius();
	}

	/**
	 * Vaisseaux perdus parmi les {@code candidates} (BL-3, neuvième passage BL-B) : pose jugée plus vieille que l'historique, ou
	 * changement de branche jusqu'à la pose d'arrivée ({@code ticks[i]}, extrapolée de {@code extrapolations[i]}) de plus de
	 * {@link #MAX_BRANCH_STEPS} pas. Le trajet de la coque depuis la pose jugée est inconnu : jamais tenu pour libre. À la pose
	 * courante, le joueur qui est dans l'emprise du vaisseau (boîte de ses blocs) en est sorti, dehors ({@link #outOfBounds}) ; il y
	 * est jugé, et le vaisseau rejoué de maintenant. Pieds poussés si la position a dû changer (le serveur la reprend : paquet refusé,
	 * client corrigé), null sinon.
	 */
	private static @Nullable Vec3 rescueLost(ServerPlayer player, HullView view, List<ShipEntity> candidates, double[] ticks,
		double[] extrapolations, Vec3 feet, long now, double lag) {
		Vec3 at = feet;
		for (int i = 0; i < candidates.size(); i++) {
			ShipEntity ship = candidates.get(i);
			int slot = view.candidateSlot(ship.getId(), now, candidates);
			double from = replayStart(view, slot, ship, now, lag);
			if (!Double.isNaN(from)
				&& branchSteps(ship, from, startExtrapolation(view, slot, ship), ticks[i], extrapolations[i], now) <= MAX_BRANCH_STEPS) {
				continue;
			}
			lostShips++;
			at = outOfBounds(player, ship, at, obstacles(player, ship, null, null, now, lag));
			if (slot >= 0) {
				view.judge(slot, now, 0.0, ship);
			}
			view.rescue(ship.getId(), now);
		}
		if (at.distanceToSqr(feet) <= AttachSettings.contactSlack * AttachSettings.contactSlack) {
			return null;
		}
		view.judgedAt(at.x, at.y, at.z);
		return at;
	}

	/** Marge (blocs) d'une sortie de l'emprise d'un vaisseau, au-delà de sa boîte. */
	private static final double OUT_OF_BOUNDS_MARGIN = 1.0E-3;

	/**
	 * Pieds {@code feet} sortis de l'emprise du vaisseau (boîte locale de ses blocs, {@link AttachFrames#localBounds}) à sa pose
	 * courante (neuvième passage, BL-B) : inchangés hors d'elle ; sinon par la plus courte des six translations qui l'en sortent et
	 * n'entrent dans aucun bloc du monde ni d'un autre vaisseau ({@code obstacles}, balayées). Sans aucune, il reste (écrasé s'il
	 * recoupe des blocs : {@link #crushTick}).
	 */
	private static Vec3 outOfBounds(ServerPlayer player, ShipEntity ship, Vec3 feet, HullPath.WorldProbe obstacles) {
		AABB bounds = AttachFrames.localBounds(ship);
		if (bounds == null) {
			return feet;
		}
		ShipTransform pose = ship.getTransform();
		AABB box = AttachFrames.box(player.getBbWidth(), player.getBbHeight(), feet);
		AABB local = pose.toLocalAabb(box);
		if (!local.intersects(bounds)) {
			return feet;
		}
		double[] distances = {bounds.maxX - local.minX, local.maxX - bounds.minX, bounds.maxY - local.minY, local.maxY - bounds.minY,
			bounds.maxZ - local.minZ, local.maxZ - bounds.minZ};
		Vec3[] directions = {new Vec3(1.0, 0.0, 0.0), new Vec3(-1.0, 0.0, 0.0), new Vec3(0.0, 1.0, 0.0), new Vec3(0.0, -1.0, 0.0),
			new Vec3(0.0, 0.0, 1.0), new Vec3(0.0, 0.0, -1.0)};
		boolean[] tried = new boolean[6];
		for (int round = 0; round < 6; round++) {
			int best = -1;
			for (int i = 0; i < 6; i++) {
				if (!tried[i] && (best < 0 || distances[i] < distances[best])) {
					best = i;
				}
			}
			tried[best] = true;
			Vec3 world = pose.toWorldDir(directions[best].scale(distances[best] + OUT_OF_BOUNDS_MARGIN));
			if (!obstacles.entersNew(box, world)) {
				return feet.add(world);
			}
		}
		return feet;
	}

	/**
	 * Position au serveur, à la pose courante (BL-3 : téléportation en attente de confirmation ; BL-1 : détachement placé maintenant) :
	 * les vaisseaux en mouvement proches sont rejoués de leur pose jugée jusqu'à maintenant (perdus : sorti de leur emprise à la pose
	 * courante, {@link #rescueLost}), puis jugés à maintenant. Poussé, le joueur est déplacé, la cible de la téléportation en attente
	 * avec lui, sans nouvel identifiant (neuvième passage, I-A : {@link #correct}). Écrasé, il reste. Travail du serveur, borné par
	 * tick ({@link #serverWork}).
	 */
	private static void settle(ServerPlayer player, HullView view, long now, double lag) {
		if (view.unguarded) {
			rupture(player, view, now, lag);
		}
		Vec3 feet = player.position();
		syncPosition(view, feet.x, feet.y, feet.z);
		AABB box = player.getBoundingBox();
		if (!collectNear(view, player.level(), box.minX, box.minZ, box.maxX, box.maxZ, lag)) {
			return;
		}
		List<ShipEntity> candidates = candidates(view, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, lag, now);
		try {
			if (candidates.isEmpty()) {
				return;
			}
			double[] ticks = view.candidateTicks(candidates.size());
			double[] extrapolations = view.candidateExtrapolations(candidates.size());
			ShipTransform[] arrivals = view.candidatePoses(candidates.size());
			for (int i = 0; i < candidates.size(); i++) {
				ticks[i] = now;
				extrapolations[i] = 0.0;
				arrivals[i] = candidates.get(i).getTransform();
			}
			Vec3 rescued = rescueLost(player, view, candidates, ticks, extrapolations, feet, now, lag);
			Vec3 start = rescued != null ? rescued : feet;
			Vec3 at = replayAll(player, view, candidates, ticks, extrapolations, arrivals, start, now, lag, false);
			if (at == null) {
				if (rescued != null) {
					correct(player, rescued, "pose jugée perdue");
				}
				return;
			}
			boolean pushed = at.distanceToSqr(feet) > AttachSettings.contactSlack * AttachSettings.contactSlack;
			Vec3 judged = pushed ? at : feet;
			commit(view, candidates, ticks, extrapolations, now, judged.x, judged.y, judged.z);
			rememberCrushes(player, view, candidates, view.candidateCrushes(candidates.size()), arrivals, judged, at);
			if (pushed) {
				correct(player, at, "position du serveur");
			}
		} finally {
			candidates.clear();
		}
	}

	// --- Écrasement ------------------------------------------------------------------------------

	/**
	 * Écrasement (huitième passage, règle de l'utilisateur) : un joueur non attaché qui recouvre les blocs d'un vaisseau sans aucune
	 * sortie valide ({@link HullPath#exit} : aucune qui ne traverse la coque selon la mémoire de l'écrasement, libre dans le monde et
	 * hors des autres vaisseaux) est écrasé : il reste à sa place, jamais dans le vaisseau, et suffoque comme dans un mur de vanilla
	 * ({@code inWall}, 1 point, à la cadence des frames d'invulnérabilité, sauf un tick isolé, {@link #ISOLATED_CRUSH_TICKS}), jusqu'à ce
	 * qu'il se dégage (bloc meulé, trou creusé, vaisseau qui s'éloigne). Jugé à la pose que voit le client : pose jugée par le garde pour un
	 * vaisseau en mouvement (joueur contrôlé, position jugée), horloge du client sinon (partie solo) ; pose courante pour un vaisseau
	 * immobile sur la fenêtre du client. Un cavalier (neuvième passage, I-D) ne peut être poussé : il suffoque dès que sa boîte recoupe une coque, ou que sa
	 * monture est coincée ({@link ShipPusher}) ; pas un joueur à bord ({@link #aboard} : assis dans un vaisseau, monture portée par
	 * lui), pas plus qu'un joueur attaché. Ni créatif, ni spectateur ; partie solo comprise. Tient aussi la mémoire de
	 * l'écrasement (oubliée pour un vaisseau qui n'est plus autour de la boîte, {@link #forgetStaleCrushes}). Appelée en fin de tick
	 * ({@code ServerShipAttachments.endPlayerTick}). Armes coupées sur un serveur, la coque d'un vaisseau dont le responsable n'est pas de
	 * son équipage le coince sans le blesser ({@link UnarmedCrush}).
	 */
	public static void crushTick(ServerPlayer player) {
		if (player.isCreative() || player.isSpectator() || !player.isAlive() || player.noPhysics || ShipAttachable.isAttached(player)
			|| aboard(player)) {
			// Mort, en créatif, assis à bord… : ce qui l'écrasera ensuite est un autre écrasement.
			ServerShipAttachments.Session idle = ServerShipAttachments.existingSession(player);
			if (idle != null) {
				idle.crushStreak = 0;
			}
			return;
		}
		ServerLevel level = player.level();
		ShipManager ships = ShipManager.get(level);
		AABB box = player.getBoundingBox();
		boolean intersects = ships.size() > 0 && ships.anyIntersecting(box);
		ServerShipAttachments.Session session = ServerShipAttachments.existingSession(player);
		if (!intersects && session != null) {
			session.crushStreak = 0;
		}
		if (!intersects && (session == null || session.hullView.crushSize == 0)) {
			return;
		}
		HullView view = view(player);
		try {
			crushTick(player, level, view, ships, box, intersects);
		} finally {
			view.pins.clear();
		}
	}

	private static void crushTick(ServerPlayer player, ServerLevel level, HullView view, ShipManager ships, AABB box, boolean intersects) {
		// Mémoires gardées tant que le vaisseau est autour (M-12.1) ; l'écrasement, lui, reste jugé pour les vaisseaux que la boîte
		// recoupe (voir shipsAround).
		forgetStaleCrushes(player, view, ships, box);
		// Un cavalier n'est écrasé que si sa monture est coincée (dixième passage, M-2), pas parce que sa boîte recoupe une coque.
		boolean crushed = player.isPassenger() ? mountPinned(player, view, ships) : intersects && crushed(player, level, ships, box);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		if (!crushed) {
			session.crushStreak = 0;
			if (session.arrival != null && !player.isPassenger()) {
				SafeArrival.rejoin(player, ships, box, awaiting(player));
			}
			return;
		}
		// Un tick isolé ne blesse pas : monté à pied par le bas d'un vaisseau penché, il recoupe sa coque au tick où il s'y attache. Coincé un
		// tick sur deux, il n'est pas isolé.
		boolean isolated = level.getGameTime() - session.lastCrushTick > ISOLATED_CRUSH_TICKS;
		session.lastCrushTick = level.getGameTime();
		if (session.crushStreak++ == 0) {
			// En selle, la place de sa monture : c'est là qu'il en descend, et un cheval le porte plus haut que le demi-bloc de leaveCrush.
			Entity mount = player.getVehicle();
			session.crushAt = mount != null ? mount.position() : player.position();
			session.escapeUntil = SafeArrival.NO_ESCAPE;
		}
		if (!player.isPassenger() && SafeArrival.spares(player, view, ships, box)) {
			// Arrivé dans la coque (téléportation, connexion, détachement…), pas écrasé par elle : replacé, ou épargné. Sans place, celle
			// d'un inconnu, armes coupées, ne le garde pas prisonnier non plus.
			if (session.crushStreak > 0 && session.restore == null) {
				UnarmedCrush.spares(player, level, ships, view.pins);
			}
			return;
		}
		if (UnarmedCrush.spares(player, level, ships, view.pins)) {
			return;
		}
		session.hullCrushTicks++;
		if (!isolated) {
			player.hurtServer(level, level.damageSources().inWall(), 1.0F);
		}
	}

	/**
	 * Le joueur flotte-t-il (vol créatif, jetpack, apesanteur), sans être coincé par une coque au tick précédent ? En créatif, rien ne le
	 * coince ici ({@link #crushTick}) : son client en juge de même ({@link AttachmentHooks#clientFloats}), leurs postures s'accordent.
	 */
	static boolean floats(ServerPlayer player) {
		if (!player.getAbilities().flying && !SuitService.jetpackFlying(player) && !PlayerImpacts.drifting(player, null, null)) {
			return false;
		}
		ServerShipAttachments.Session session = ServerShipAttachments.existingSession(player);
		return session == null || session.crushStreak == 0;
	}

	/** Le joueur est-il coincé ? Les vaisseaux qui le coincent sont ajoutés à {@link HullView#pins}. */
	private static boolean crushed(ServerPlayer player, ServerLevel level, ShipManager ships, AABB box) {
		HullView view = view(player);
		long now = level.getGameTime();
		double lag = ServerShipAttachments.maxPoseLag(player);
		boolean guarded = guarded(player);
		Vec3 feet = player.position();
		boolean judgedHere = view.isJudgedPosition(feet.x, feet.y, feet.z, SAME_PLACE);
		// Autres vaisseaux, obstacles d'une sortie, à la pose de leur jugement comme celui-ci (dixième passage : le client les voit
		// ensemble ; un autre à l'horloge du client rapprocherait deux coques qu'il ne voit pas si près).
		Function<ShipEntity, @Nullable ShipTransform> poseOf = other -> {
			ShipTransform judged = crushPose(player, view, other, now, lag, guarded, judgedHere);
			return judged != null ? judged
				: moving(other, now, lag) ? CarrySweep.poseAt(other, defaultTick(player, view, now), now) : other.getTransform();
		};
		for (ShipEntity ship : ships.intersecting(box)) {
			if (ship.isRemoved() || ship.isUnreadable()) {
				continue;
			}
			ShipTransform pose = crushPose(player, view, ship, now, lag, guarded, judgedHere);
			if (pose == null) {
				continue;
			}
			HullPath.Crush memory = memory(player, view, ship, now, view.scratchCrush);
			// Libre au critère du rejeu (dixième passage, B-1 : le même partout, client compris), pas au jeu près.
			if (ShipLocalCollider.isFree(ship.getStorage(), pose.toLocalAabb(box))) {
				memory.reset();
				view.remember(ship.getId(), memory);
				continue;
			}
			ShipTransform before = crushBefore(player, view, ship, now, lag, guarded);
			HullPath.Exit exit = HullPath.exit(ship.getStorage(), pose, box, ShipPusher.MAX_PUSH, HullPath.obstacles(level, player, ship, poseOf),
				before, null, memory);
			view.remember(ship.getId(), memory);
			if (exit == null) {
				view.pins.add(ship);
			}
		}
		return !view.pins.isEmpty();
	}

	/**
	 * Pose de {@code ship} pour l'écrasement : au repos, la courante ; gardé, celle de son dernier jugement, si la position est la
	 * jugée (sinon null : rien à dire) ; non gardé, à l'horloge du client.
	 */
	private static @Nullable ShipTransform crushPose(ServerPlayer player, HullView view, ShipEntity ship, long now, double lag, boolean guarded,
		boolean judgedHere) {
		if (!moving(ship, now, lag)) {
			return ship.getTransform();
		}
		if (guarded) {
			int slot = view.slot(ship.getId());
			if (slot < 0 || !judgedValid(view, slot, ship) || !judgedHere) {
				return null;
			}
			return viewPose(ship, view.judged[slot], view.judgedExtrapolations[slot], now);
		}
		return viewPose(ship, defaultTick(player, view, now), 0.0, now);
	}

	/**
	 * Le vaisseau {@code ship} gêne-t-il la boîte {@code box} d'une pose plus haute du joueur (mixin C2b côté serveur, douzième passage,
	 * M-11.1) ? À sa pose courante, et, en mouvement, à celle où l'écrasement juge ce joueur ({@link #crushPose} : sa vue) : relevé là
	 * où l'une ou l'autre le recouvre, il y serait écrasé ({@link #crushTick}). Refuser une pose plus haute ne le fait jamais entrer
	 * dans une coque.
	 */
	public static boolean blocksPose(ServerPlayer player, ShipEntity ship, AABB box) {
		if (HullPath.overlaps(ship.getStorage(), ship.getTransform(), box, 0.0)) {
			return true;
		}
		long now = player.level().getGameTime();
		double lag = ServerShipAttachments.maxPoseLag(player);
		if (!moving(ship, now, lag)) {
			return false;
		}
		HullView view = view(player);
		Vec3 feet = player.position();
		ShipTransform seen = crushPose(player, view, ship, now, lag, guarded(player), view.isJudgedPosition(feet.x, feet.y, feet.z, SAME_PLACE));
		return seen != null && HullPath.overlaps(ship.getStorage(), seen, box, 0.0);
	}

	/** Pose de {@code ship} un tick avant celle de {@link #crushPose} (mouvement de la coque, arrivée d'un recouvrement). */
	private static ShipTransform crushBefore(ServerPlayer player, HullView view, ShipEntity ship, long now, double lag, boolean guarded) {
		if (!moving(ship, now, lag)) {
			return ship.getTransform();
		}
		if (guarded) {
			int slot = view.slot(ship.getId());
			double tick = view.judged[slot];
			double extrapolation = view.judgedExtrapolations[slot];
			return branchPose(ship, tick, extrapolation, tick - 1.0, now);
		}
		double tick = defaultTick(player, view, now);
		return branchPose(ship, tick, 0.0, tick - 1.0, now);
	}

	/**
	 * Mémoires d'écrasement périmées oubliées : vaisseau disparu, ou qui n'est plus autour de la boîte du joueur (de sa monture pour une
	 * clé de monture, oubliée aussi s'il n'est plus en selle) : sa boîte du monde ne la recoupe plus et, s'il est en mouvement, son
	 * balayage sur la fenêtre du client non plus (M-12.1, treizième passage : avant, une coque qui part était oubliée dès que sa boîte
	 * courante avait quitté celle du joueur, quand son client la voyait encore sur lui).
	 */
	private static void forgetStaleCrushes(ServerPlayer player, HullView view, ShipManager ships, AABB box) {
		Entity mount = player.getVehicle();
		long now = player.level().getGameTime();
		double lag = ServerShipAttachments.maxPoseLag(player);
		for (int i = view.crushSize - 1; i >= 0; i--) {
			int key = view.crushKeys[i];
			ShipEntity ship = ships.byId(key >= 0 ? key : ~key);
			AABB of = key >= 0 ? box : mount != null ? mount.getBoundingBox() : null;
			if (ship == null || of == null || !isAround(ship, of.minX, of.minY, of.minZ, of.maxX, of.maxY, of.maxZ, now, lag)) {
				view.forgetCrush(i);
			}
		}
	}

	/**
	 * Le cavalier {@code player} est-il à bord : assis dans un vaisseau (siège, cockpit : il monte le vaisseau lui-même), ou sur une
	 * monture portée par un vaisseau ? Il bouge avec lui, comme un joueur attaché : jamais écrasé par une coque (les chocs entre
	 * vaisseaux ont leurs propres dégâts).
	 */
	static boolean aboard(Entity player) {
		for (Entity vehicle = player.getVehicle(); vehicle != null; vehicle = vehicle.getVehicle()) {
			if (vehicle instanceof ShipEntity || ShipAttachable.isAttached(vehicle)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Monture du joueur coincée par un vaisseau (mémoire de monture tenue par {@link ShipPusher}) et qui en recoupe encore les blocs, au
	 * critère du rejeu (dixième passage, B-1). Seule cause d'écrasement d'un cavalier (M-2) : sa tête dans une aile sous laquelle sa
	 * monture passe librement ne l'écrase pas.
	 */
	private static boolean mountPinned(ServerPlayer player, HullView view, ShipManager ships) {
		Entity mount = player.getVehicle();
		if (mount == null) {
			return false;
		}
		AABB box = mount.getBoundingBox();
		for (int i = view.crushSize - 1; i >= 0; i--) {
			int key = view.crushKeys[i];
			if (key >= 0) {
				continue;
			}
			ShipEntity ship = ships.byId(~key);
			if (ship != null && !ship.isRemoved() && !ShipLocalCollider.isFree(ship.getStorage(), ship.getTransform().toLocalAabb(box))) {
				view.pins.add(ship);
			} else if (view.pins.isEmpty()) {
				view.forgetCrush(i);
			}
		}
		return !view.pins.isEmpty();
	}

	/**
	 * Déplacement d'une monture par son cavalier {@code player} (paquet de véhicule vanilla, après son rejeu ; dixième passage, I-2),
	 * de la boîte {@code oldBox} aux pieds {@code x, y, z} : refusé s'il traverse une forme d'un vaisseau que la boîte recoupe au
	 * départ, ou en touche une nouvelle ({@link HullPath#reachable} à la pose courante, celle où {@link ShipPusher} pousse la monture),
	 * selon la mémoire de l'écrasement de la monture ({@link #mountCrush} ; sans mémoire, formes changées avec preuve, sinon coincée).
	 * Vanilla ignore ce que la boîte recoupe déjà : un cheval coincé sous une plaque posée sautait au travers, son cavalier avec.
	 * Libre au départ, rien de plus que vanilla. Contrôlé seulement ({@link #guarded}) ; vanilla renvoie alors la monture à son départ.
	 */
	public static boolean refusesVehicleMove(ServerPlayer player, Entity vehicle, AABB oldBox, double x, double y, double z) {
		if (vehicle instanceof ShipEntity || !guarded(player)) {
			return false;
		}
		ShipManager ships = ShipManager.get(player.level());
		if (ships.size() == 0 || !ships.anyIntersecting(oldBox)) {
			return false;
		}
		Vec3 delta = new Vec3(x - (oldBox.minX + oldBox.maxX) * 0.5, y - oldBox.minY, z - (oldBox.minZ + oldBox.maxZ) * 0.5);
		if (delta.lengthSqr() == 0.0) {
			return false;
		}
		for (ShipEntity ship : ships.intersecting(oldBox)) {
			if (ship.isRemoved() || ship.isUnreadable()) {
				continue;
			}
			ShipTransform pose = ship.getTransform();
			AABB local = pose.toLocalAabb(oldBox);
			if (ShipLocalCollider.isFree(ship.getStorage(), local)) {
				continue;
			}
			HullPath.Crush memory = mountCrush(player, ship);
			HullPath.classify(ship.getStorage(), local, Vec3.ZERO, memory);
			if (!HullPath.reachable(ship.getStorage(), pose, oldBox, delta, AttachSettings.contactSlack, memory)) {
				ServerShipAttachments.session(player).hullRefusals++;
				SpaceCraft.LOGGER.debug("{} : déplacement de sa monture refusé, coincée, à travers la coque du vaisseau {}", player.getScoreboardName(),
					ship.getId());
				return true;
			}
		}
		return false;
	}

	/**
	 * Place de descente de monture du joueur {@code player} (dixième passage, I-2) : jamais dans une coque. La place de vanilla
	 * {@code target} est gardée si la boîte du joueur y est libre des blocs de tout vaisseau (pose courante) et si le trajet de la
	 * monture jusqu'à elle n'en traverse aucune forme (onzième passage, M-10.2 : bateau et wagonnet posent le joueur à 0,2 à 0,28 bloc
	 * de leur bord, une porte ou une trappe de coque dans ce vide était sautée ; {@link HullPath#reachable}, selon la mémoire). Vanilla
	 * n'essaie ses poses de descente (debout, accroupi, allongé) que contre le monde : elles sont essayées contre les vaisseaux, de
	 * la sienne à la plus basse (onzième passage, M-10.3 : sous une coque basse, accroupi plutôt que coincé debout), à la place de
	 * vanilla puis à celle de la monture. Sinon il reste à la place de sa monture, coincé s'il y recoupe une coque, la mémoire de
	 * l'écrasement de la monture devenant la sienne. Pas pour un poste de vaisseau (sa sortie cherche elle-même des cases libres), ni
	 * pour un spectateur, ni pour un joueur déconnecté (onzième passage, M-10.1 : sa place n'est plus jugée, rien n'est créé).
	 */
	public static Vec3 dismountTarget(ServerPlayer player, Entity vehicle, Vec3 target) {
		if (vehicle instanceof ShipEntity || player.isSpectator() || player.hasDisconnected()) {
			return target;
		}
		ShipManager ships = ShipManager.get(player.level());
		if (ships.size() == 0) {
			return target;
		}
		Vec3 stay = vehicle.position();
		Pose chosen = player.getPose();
		List<Pose> poses = player.getDismountPoses();
		int first = Math.max(0, poses.indexOf(chosen));
		AABB standing = AttachFrames.box(player.getBbWidth(), player.getBbHeight(), target);
		if (!ships.anyIntersecting(standing.minmax(AttachFrames.box(player.getBbWidth(), player.getBbHeight(), stay)))) {
			return target;
		}
		HullView view = null;
		for (int i = first; i < poses.size(); i++) {
			Pose pose = poses.get(i);
			EntityDimensions size = player.getDimensions(pose);
			AABB at = AttachFrames.box(size.width(), size.height(), target);
			if (inHull(ships, at)) {
				continue;
			}
			if (view == null) {
				view = view(player);
			}
			if (dismountClear(player, view, ships, AttachFrames.box(size.width(), size.height(), stay), target.subtract(stay))) {
				return dismountIn(player, pose, chosen, target);
			}
		}
		for (int i = first; i < poses.size(); i++) {
			Pose pose = poses.get(i);
			EntityDimensions size = player.getDimensions(pose);
			if (!inHull(ships, AttachFrames.box(size.width(), size.height(), stay))) {
				return dismountIn(player, pose, chosen, stay);
			}
		}
		if (view == null) {
			view = view(player);
		}
		AABB box = AttachFrames.box(player.getBbWidth(), player.getBbHeight(), stay);
		HullPath.Crush memory = view.scratchCrush;
		for (ShipEntity ship : ships.intersecting(box)) {
			if (ship.isRemoved() || ship.isUnreadable() || ShipLocalCollider.isFree(ship.getStorage(), ship.getTransform().toLocalAabb(box))
				|| view.hasCrush(ship.getId())) {
				continue;
			}
			view.crushInto(~ship.getId(), memory);
			if (memory.kind() != HullPath.Crush.NONE) {
				view.remember(ship.getId(), memory);
			}
		}
		SpaceCraft.LOGGER.debug("{} : descente de monture dans la coque d'un vaisseau, reste à la place de sa monture {}", player.getScoreboardName(), stay);
		return stay;
	}

	/**
	 * La place de descente {@code target} du joueur {@code player}, dans la pose {@code pose}, serait-elle gardée telle quelle par
	 * {@link #dismountTarget} ? Même jugement que son premier essai : la boîte du joueur y est libre des blocs de tout vaisseau, et
	 * le trajet depuis la place de la monture n'en traverse aucune forme. Pour la recherche de sortie d'un siège du monde
	 * ({@code WorldSeats}) : une place que le garde refuserait ne convient pas, il ramènerait le joueur à la place de sa monture,
	 * dans le bloc du siège. Ne place ni ne pose rien.
	 */
	public static boolean dismountFree(ServerPlayer player, Entity vehicle, Vec3 target, Pose pose) {
		ShipManager ships = ShipManager.get(player.level());
		if (ships.size() == 0) {
			return true;
		}
		Vec3 stay = vehicle.position();
		EntityDimensions size = player.getDimensions(pose);
		AABB at = AttachFrames.box(size.width(), size.height(), target);
		AABB start = AttachFrames.box(size.width(), size.height(), stay);
		if (!ships.anyIntersecting(at.minmax(start))) {
			return true;
		}
		return !inHull(ships, at) && dismountClear(player, view(player), ships, start, target.subtract(stay));
	}

	/** Descente en {@code at}, dans la pose {@code pose} (posée si elle n'est pas celle que vanilla a choisie, {@code chosen}). */
	private static Vec3 dismountIn(ServerPlayer player, Pose pose, Pose chosen, Vec3 at) {
		if (pose != chosen) {
			player.setPose(pose);
		}
		return at;
	}

	/**
	 * Le trajet de descente de la boîte {@code start} (à la place de la monture) de {@code delta} ne traverse-t-il aucune forme d'un
	 * vaisseau (pose courante) et n'en touche-t-il aucune nouvelle ({@link HullPath#reachable}) ? Formes que la boîte recoupe au départ
	 * jugées selon la mémoire du joueur, à défaut celle de sa monture, à défaut sans mémoire (coincé, sauf cases changées avec preuve).
	 */
	private static boolean dismountClear(ServerPlayer player, HullView view, ShipManager ships, AABB start, Vec3 delta) {
		AABB swept = start.expandTowards(delta);
		if (!ships.anyIntersecting(swept)) {
			return true;
		}
		long now = player.level().getGameTime();
		HullPath.Crush memory = view.scratchCrush;
		for (ShipEntity ship : ships.intersecting(swept)) {
			if (ship.isRemoved() || ship.isUnreadable()) {
				continue;
			}
			ShipTransform pose = ship.getTransform();
			memory(player, view, ship, now, memory);
			if (memory.kind() == HullPath.Crush.NONE) {
				view.crushInto(~ship.getId(), memory);
			}
			AABB local = pose.toLocalAabb(start);
			if (!ShipLocalCollider.isFree(ship.getStorage(), local)) {
				HullPath.classify(ship.getStorage(), local, Vec3.ZERO, memory);
			}
			if (!HullPath.reachable(ship.getStorage(), pose, start, delta, AttachSettings.contactSlack, memory)) {
				return false;
			}
		}
		return true;
	}

	/** La boîte monde {@code box} recoupe-t-elle les blocs d'un vaisseau, à sa pose courante ? */
	private static boolean inHull(ShipManager ships, AABB box) {
		if (!ships.anyIntersecting(box)) {
			return false;
		}
		for (ShipEntity ship : ships.intersecting(box)) {
			if (!ship.isRemoved() && !ship.isUnreadable() && !ShipLocalCollider.isFree(ship.getStorage(), ship.getTransform().toLocalAabb(box))) {
				return true;
			}
		}
		return false;
	}

	/** Mémoire de l'écrasement de la monture du joueur {@code player} par {@code ship} (neuvième passage, I-D ; {@link ShipPusher}). */
	public static HullPath.Crush mountCrush(ServerPlayer player, ShipEntity ship) {
		HullPath.Crush memory = new HullPath.Crush();
		long now = player.level().getGameTime();
		memory.appeared = appeared(ship, now);
		view(player).crushInto(~ship.getId(), memory);
		proof(player, ship, now, memory);
		return memory;
	}

	/** Garde la mémoire de l'écrasement de la monture ({@link #mountCrush}) : tenue tant qu'elle est coincée, oubliée sinon. */
	public static void rememberMountCrush(ServerPlayer player, ShipEntity ship, HullPath.Crush memory) {
		view(player).remember(~ship.getId(), memory);
	}

	/**
	 * Le vaisseau est-il apparu depuis moins de {@link AttachSettings#hullAppearTicks} ticks (historique non tronqué commencé depuis,
	 * ou vide) ? Un recouvrement sans mouvement le tient alors pour apparu sur le joueur (BL-A : coincé).
	 */
	static boolean appeared(ShipEntity ship, long now) {
		ShipPoseHistory history = ship.poseHistory();
		ShipPoseHistory.Entry oldest = history.oldest();
		return oldest == null || !history.truncated() && oldest.tick() > now - AttachSettings.hullAppearTicks;
	}

	/** Mémoire de l'écrasement de {@code ship} pour ce joueur copiée dans {@code out} (apparu ou non : {@link #appeared}). */
	private static HullPath.Crush memory(ServerPlayer player, HullView view, ShipEntity ship, long now, HullPath.Crush out) {
		out.appeared = appeared(ship, now);
		view.crushInto(ship.getId(), out);
		proof(player, ship, now, out);
		return out;
	}

	/**
	 * Preuve des formes changées de {@code ship} pour ce joueur ({@link #changedSince}) posée dans {@code memory}. Aucune case changée
	 * dans la fenêtre (douzième passage, M-11.4 : {@link ShapeChanges#latestTick}) : aucune preuve, sans lire la table ; même résultat
	 * (une mémoire de formes changées ne lève que des cases de la fenêtre).
	 */
	private static void proof(ServerPlayer player, ShipEntity ship, long now, HullPath.Crush memory) {
		ShapeChanges changes = ship.shapeChanges();
		long since = changedSince(player, now);
		if (changes.latestTick() < since) {
			memory.proof(null, Long.MAX_VALUE, now);
		} else {
			memory.proof(changes, since, now);
		}
	}

	/**
	 * Plus ancien tick d'un changement de forme qui prouve des « formes changées » pour ce joueur (dixième passage, B-1) : la fenêtre
	 * {@link AttachSettings#hullChangeTicks}, élargie du retard maximal de sa vue (le client voit le changement avant la pose qu'il
	 * annonce ; son paquet arrive après).
	 */
	static long changedSince(ServerPlayer player, long now) {
		return now - AttachSettings.hullChangeTicks - (long) Math.ceil(ServerShipAttachments.maxPoseLag(player));
	}

	/**
	 * Rejeu de {@code ship} le long de {@code path} depuis les pieds {@code feet}, avec la mémoire de l'écrasement {@code memory}
	 * ({@link HullPath#replay}). Un recouvrement déjà là au départ sans mémoire (que le garde n'a pas vu commencer : repli, nouveau
	 * joueur, reconnexion) est arrivé si la coque l'a amené au dernier tick, la boîte immobile (dixième passage, B-1 : comme le client
	 * pour un vaisseau qu'il touche à peine) ; sinon, formes changées avec preuve, ou coincé : apparu si le vaisseau est jeune
	 * ({@link #appeared}) et que la boîte recoupe sa première pose (imprimé, restauré sur le joueur), arrivée inconnue sinon.
	 */
	private static HullPath.Replay replay(ServerPlayer player, ShipEntity ship, ShipTransform[] path, Vec3 feet, HullPath.WorldProbe obstacles,
		HullPath.Crush memory) {
		float width = player.getBbWidth();
		float height = player.getBbHeight();
		// Pose un tick avant le départ, calculée seulement pour un recouvrement de départ sans mémoire.
		Supplier<ShipTransform> before = () -> {
			if (memory.appeared) {
				ShipPoseHistory.Entry first = ship.poseHistory().oldest();
				memory.appeared = first == null || HullPath.overlaps(ship.getStorage(), first.pose(), AttachFrames.box(width, height, feet), 0.0);
			}
			HullView view = view(player);
			long now = player.level().getGameTime();
			int slot = view.slot(ship.getId());
			double from = replayFrom(view, slot, ship, now, ServerShipAttachments.maxPoseLag(player));
			return branchPose(ship, from, startExtrapolation(view, slot, ship), from - 1.0, now);
		};
		return HullPath.replay(ship.getStorage(), path, path.length, feet, width, height, ShipPusher.MAX_PUSH, obstacles, memory, before);
	}

	/**
	 * Rejeux enchaînés (dixième passage) : les coques rejouées avant celle-ci ont poussé les pieds de {@code feet} à {@code at} ; un
	 * recouvrement de son départ ({@code start}) sans mémoire que la boîte n'avait pas en {@code feet} vient de ces poussées : arrivé
	 * à rebours d'elles ({@link HullPath#stepped}), il en ressort par où il est entré. Sinon, il était déjà là : inconnu, coincé.
	 */
	private static void chained(ServerPlayer player, ShipEntity ship, ShipTransform start, Vec3 feet, Vec3 at, HullPath.Crush memory) {
		if (memory.kind() != HullPath.Crush.NONE && memory.kind() != HullPath.Crush.CHANGED || at.equals(feet)) {
			return;
		}
		AABB box = AttachFrames.box(player.getBbWidth(), player.getBbHeight(), at);
		HullPath.stepped(ship.getStorage(), start.toLocalAabb(box), start.toLocalDir(at.subtract(feet)), memory);
	}

	/**
	 * Mémoires des {@code candidates} gardées pour la position retenue {@code feet} (neuvième passage) : oubliée pour un vaisseau que
	 * la boîte ne recoupe pas à sa pose d'arrivée {@code arrivals[i]} (dixième passage, B-1 : au critère du rejeu). Le rejeu a mené à
	 * {@code reached} ; une poussée de moins que le jeu n'est pas suivie ({@code feet} reste) : un recouvrement que le rejeu a quitté
	 * (mémoire effacée) est classé comme une coque arrivée dans le sens de cette poussée ({@link HullPath#stepped}) : il en sortira
	 * de même, jamais au travers.
	 */
	private static void rememberCrushes(ServerPlayer player, HullView view, List<ShipEntity> candidates, HullPath.Crush[] crushes,
		ShipTransform[] arrivals, Vec3 feet, Vec3 reached) {
		AABB box = AttachFrames.box(player.getBbWidth(), player.getBbHeight(), feet);
		Vec3 step = feet.subtract(reached);
		boolean kept = step.lengthSqr() > 0.0;
		for (int i = 0; i < candidates.size(); i++) {
			ShipEntity ship = candidates.get(i);
			HullPath.Crush crush = crushes[i];
			if (crush.kind() != HullPath.Crush.NONE || kept) {
				AABB local = arrivals[i].toLocalAabb(box);
				if (ShipLocalCollider.isFree(ship.getStorage(), local)) {
					crush.reset();
				} else if (crush.kind() == HullPath.Crush.NONE || crush.kind() == HullPath.Crush.CHANGED) {
					HullPath.classify(ship.getStorage(), local, arrivals[i].toLocalDir(step).reverse(), crush);
				}
			}
			view.remember(ship.getId(), crush);
		}
	}

	/**
	 * Obstacles d'une sortie de {@code ship} pour ce joueur (neuvième passage, I-C) : monde, et chaque autre vaisseau à la pose que
	 * voit le client, comme lui : un candidat du jugement ({@code candidates}) à sa pose d'arrivée ({@code arrivals}), un vaisseau
	 * immobile sur la fenêtre du client ({@link #moving}) à sa pose courante, un autre en mouvement à l'horloge du client.
	 */
	private static HullPath.WorldProbe obstacles(ServerPlayer player, ShipEntity ship, @Nullable List<ShipEntity> candidates,
		ShipTransform @Nullable [] arrivals, long now, double lag) {
		return HullPath.obstacles(player.level(), player, ship, other -> {
			if (candidates != null && arrivals != null) {
				int index = candidates.indexOf(other);
				if (index >= 0) {
					return arrivals[index];
				}
			}
			return moving(other, now, lag) ? CarrySweep.poseAt(other, defaultTick(player, view(player), now), now) : other.getTransform();
		}, arrivals != null ? candidates : null);
	}

	/**
	 * Travail de rejeu du serveur (fin de tick, arrêt, attente d'une confirmation ; neuvième passage, BL-B) : jamais pris dans le seau
	 * du joueur, borné à {@link AttachSettings#hullServerSamplesPerTick} échantillons par joueur et par tick ; faux au-delà (rien n'est
	 * fait : la pose jugée vieillit, et un vaisseau perdu n'est jamais tenu pour libre, {@link #rescueLost}).
	 */
	private static boolean serverWork(HullView view, ServerPlayer player, int work) {
		long tick = player.level().getServer().getTickCount();
		if (view.serverTick != tick) {
			view.serverTick = tick;
			view.serverSamples = 0;
		}
		if (view.serverSamples + work > AttachSettings.hullServerSamplesPerTick) {
			return false;
		}
		view.serverSamples += work;
		serverSamples += work;
		return true;
	}

	/**
	 * Pose d'un vaisseau que voyait le client (septième passage) : extrapolée comme lui ({@link PoseTimeline#extrapolate}) de l'entrée
	 * de l'historique au tick {@code tick − extrapolation} pendant {@code extrapolation} ticks ; sinon interpolée au tick {@code tick}
	 * ({@link CarrySweep#poseAt}). Exacte à l'arrondi du paquet de pose près (orientation et vitesses en flottants : moins d'un
	 * cent-millième de bloc).
	 */
	static ShipTransform viewPose(ShipEntity ship, double tick, double extrapolation, long now) {
		if (extrapolation > 0.0) {
			long base = Math.round(tick - extrapolation);
			ShipPoseHistory.Entry entry = ship.teleportedSince(base) ? null : ship.poseHistory().entry(base);
			if (entry != null) {
				return PoseTimeline.extrapolate(entry.pose(), entry.velocity(), entry.angularVelocity(), extrapolation * ShipPhysics.TICK_SECONDS);
			}
		}
		return CarrySweep.poseAt(ship, tick, now);
	}

	/**
	 * Position {@code x, y, z} jugée au tick de vue {@code clockTick} : nouvelle génération, poses jugées des candidats à leurs ticks
	 * et durées d'extrapolation ({@code ticks}, {@code extrapolations}, null sans candidat ; un candidat sans rang n'en garde aucune :
	 * il repartira du tick de la position jugée).
	 */
	private static void commit(HullView view, List<ShipEntity> candidates, double @Nullable [] ticks, double @Nullable [] extrapolations,
		double clockTick, double x, double y, double z) {
		view.gen++;
		view.positionTick = clockTick;
		view.judgedAt(x, y, z);
		for (int i = 0; i < candidates.size(); i++) {
			ShipEntity ship = candidates.get(i);
			int slot = view.slot(ship.getId());
			if (slot >= 0 && ticks != null) {
				view.judge(slot, ticks[i], extrapolations != null ? extrapolations[i] : 0.0, ship);
			}
		}
	}

	// --- Lecture (tests, mesures) --------------------------------------------------------------

	/** Tick de vue auquel vaut la position serveur jugée du joueur, NaN : inconnu (tests). */
	public static double judgedPositionTick(ServerPlayer player) {
		return view(player).positionTick;
	}

	/** Position serveur jugée du joueur, null : aucune (tests). */
	public static @Nullable Vec3 judgedPosition(ServerPlayer player) {
		HullView view = view(player);
		return Double.isNaN(view.posX) ? null : new Vec3(view.posX, view.posY, view.posZ);
	}

	/** Dernière pose jugée valable du vaisseau pour ce joueur, NaN : aucune (tests). */
	public static double judgedShipTick(ServerPlayer player, int shipId) {
		HullView view = view(player);
		int slot = view.slot(shipId);
		return slot >= 0 && view.hasJudged(slot) ? view.judged[slot] : Double.NaN;
	}

	/** Vaisseaux examinés par la phase large depuis le démarrage (tests, mesures). */
	public static long examinedShips() {
		return examinedShips;
	}

	/** Échantillons de rejeu payés en jetons depuis le démarrage, tous joueurs (tests, mesures). */
	public static long paidSamples() {
		return paidSamples;
	}

	/** Jetons du seau de jugements du joueur disponibles maintenant (mesures, tests ; dixième passage, M-1). */
	public static double judgementTokens(ServerPlayer player) {
		return view(player).judgements.available(player.level().getServer().getTickCount(), Util.getNanos(), AttachSettings.hullJudgementsPerTick,
			AttachSettings.hullJudgementsCapacity);
	}

	/** Échantillons de rejeu faits pour le serveur (fin de tick, arrêt, attente) depuis le démarrage, tous joueurs (tests, mesures). */
	public static long serverSamples() {
		return serverSamples;
	}

	/** Vaisseaux perdus jugés à la pose courante depuis le démarrage (tests). */
	public static long lostShips() {
		return lostShips;
	}

	/** Temps passé dans le garde depuis le démarrage, hors sorties immédiates, en nanosecondes (tests, mesures). */
	public static long nanos() {
		return nanos;
	}

	/** Tick retenu pour ce vaisseau dans la vue en attente du joueur, NaN s'il n'y figure pas (tests). */
	public static double pendingViewTick(ServerPlayer player, int shipId) {
		return view(player).viewTick(shipId);
	}

	/** Durée d'extrapolation retenue pour ce vaisseau dans la vue en attente, NaN s'il n'y figure pas (tests). */
	public static double pendingViewExtrapolation(ServerPlayer player, int shipId) {
		HullView view = view(player);
		int index = view.viewIndex(shipId);
		return index < 0 ? Double.NaN : view.viewExtrapolations[index];
	}

	/** Entrées retenues de la vue en attente (0 sans vue en attente, tests). */
	public static int pendingViewSize(ServerPlayer player) {
		HullView view = view(player);
		return view.viewPending ? view.viewSize : 0;
	}
}
