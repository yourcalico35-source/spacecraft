package com.spacecraft.ship.attach;

import com.spacecraft.SpaceCraft;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.ShipRelocations;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.survival.Breathability;
import com.spacecraft.survival.SuitSettings;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Arrivée d'un joueur dans les blocs d'un vaisseau (docs/SUFFOCATION_DESIGN.md) : téléporté par une commande ou un autre mod,
 * reconnecté, réapparu, descendu d'un siège ou détaché, il peut se retrouver à cheval sur une coque sans qu'aucun vaisseau ne l'ait
 * écrasé. Le garde des coques ({@link HullGuard}) l'y tient coincé dans le doute ; ici, le serveur lui rend une place libre :
 * <ol>
 *   <li><b>à bord</b>, au plus près : pour l'équipage ({@link ShipOwnership#mayPilot} : tout le monde sur un vaisseau sans propriétaire),
 *       et pour quiconque y était déjà, à la dernière place que le serveur lui avait reconnue, ou à une place voisine reliée à elle sans
 *       traverser la coque ;</li>
 *   <li>sinon <b>dehors</b>, par la plus courte des six sorties de l'emprise du vaisseau : le vaisseau d'un inconnu ne s'ouvre pas à qui
 *       s'y téléporte ;</li>
 *   <li>sinon là d'où la téléportation l'a pris, si elle est récente et la place sûre ; avant une sortie sans gravité ou sans air. Sinon
 *       il reste, sans dégâts, jusqu'à ce qu'il se dégage ou reparte.</li>
 * </ol>
 * Le serveur choisit seul la place. Quand il contrôle les déplacements, le trajet jusqu'à elle ne traverse aucun bloc du monde ni d'un
 * autre vaisseau. Un vaisseau qui se pose sur un joueur l'écrase toujours (mémoire {@code ARRIVED} du garde), jusqu'à ce qu'il s'en
 * dégage ou qu'une téléportation l'en sorte ({@link #leaveCrush}) : celle qui le laisse dans la même coque, à un autre équipage, ne l'en
 * sort que vers une place trouvée. Un joueur endormi n'est pas déplacé dans son sommeil.
 *
 * <p>Coût : rien tant qu'un joueur n'est pas écrasé ({@link HullGuard#crushTick}) ; la recherche, bornée, n'est refaite que tous les
 * {@link #RETRY_TICKS} ticks, chacun à son tour ({@link SearchTurns}). Thread serveur.
 */
public final class SafeArrival {
	/** Ticks après une arrivée pendant lesquels un écrasement qui commence lui est attribué (attente d'un vaisseau à charger comprise). */
	static final int ARRIVAL_TICKS = 200;
	/** Distance (blocs) au point d'arrivée, dans le monde ou dans le repère du vaisseau quitté, au-delà de laquelle elle est finie. */
	private static final double ARRIVAL_RANGE = 3.0;
	/**
	 * De même (blocs) pour un joueur à pied téléporté pendant que seuls l'écrasent des vaisseaux qu'il peut conduire
	 * ({@link ShipOwnership#mayPilot} : son équipage, un vaisseau sans propriétaire, un opérateur, ou tous sans protection) : sa cabine est
	 * juste au-dessus.
	 */
	private static final double REBOARD_RANGE = 0.5;
	/** Ticks sans dégâts au plus, le temps d'une recherche, pour un joueur téléporté dans la coque d'un autre équipage qui l'écrasait déjà. */
	private static final int ESCAPE_TICKS = 5;
	static final long NO_ESCAPE = Long.MIN_VALUE;
	/** Ticks entre l'arrivée et l'écrasement en deçà desquels une coque « arrivée » était en fait déjà là. */
	private static final int SAME_MOMENT_TICKS = 2;
	/** Ticks après un détachement imposé à bord au-delà desquels le joueur, encore dans la coque ou poussé par elle, y est rendu. */
	private static final int REJOIN_OVERLAP_TICKS = 3;
	private static final int REJOIN_PUSHED_TICKS = 10;
	/** Ticks d'écrasement continu, sans arrivée connue ni coque arrivée sur lui, après lesquels les dégâts cessent et le joueur est sorti. */
	static final int RELEASE_TICKS = 60;
	/** Ticks entre deux recherches d'une place. */
	private static final int RETRY_TICKS = 10;
	/** Poussée (blocs) au plus vers une place voisine selon un axe du vaisseau, et cases cherchées autour du départ. */
	private static final double PUSH = 2.0;
	private static final int CELL_REACH = 3;
	private static final int CELL_REACH_Y = 2;
	/** Malus (blocs) d'une place à ciel ouvert, et par bloc de vide sous une place au-delà du premier. */
	private static final double OPEN_SKY = 0.5;
	private static final double DROP = 0.25;
	/** Hauteur (blocs) au plus où un appui est cherché sous une place à bord, et un toit au-dessus. */
	private static final double HEIGHT = 16.0;
	/** Recherches au plus par tick, tous joueurs confondus, et ticks entre deux lignes INFO d'un joueur replacé. */
	private static final int SEARCHES_PER_TICK = 4;
	private static final int NOTE_TICKS = 100;
	/** Appui (blocs) cherché sous une sortie, et marge d'une sortie de l'emprise d'un vaisseau. */
	private static final double SUPPORT = 3.0;
	private static final double MARGIN = 1.0E-3;
	/** Ticks entre deux recherches d'une place pour un joueur coincé sous la coque d'un autre, armes coupées ({@link #release}). */
	private static final int RELEASE_RETRY_TICKS = 20;
	/** Marche (blocs) franchie au plus vers cette place : ce qu'il aurait sauté lui-même. */
	private static final double STEP = 1.0;

	/** Ce qui a amené un joueur non attaché là où il est. */
	public enum Cause {
		TELEPORT("téléportation"), JOIN("connexion"), RESTORE_REFUSED("restauration à bord refusée"),
		RESTORE_EXPIRED("restauration à bord abandonnée"), RESPAWN("réapparition"), SEAT_EXIT("sortie de siège"), DETACHED("détachement");

		final String label;

		Cause(String label) {
			this.label = label;
		}
	}

	/** Dernière place à bord que le serveur avait reconnue au joueur : vaisseau, pieds locaux, pose du vaisseau et tick alors. */
	record Aboard(UUID ship, Vec3 feet, ShipTransform pose, long tick) {
		/** Place que le mod lui donne maintenant à bord de {@code ship}. */
		static Aboard of(ShipEntity ship, Vec3 feet) {
			return new Aboard(ship.getUUID(), feet, ship.getTransform(), ship.level().getGameTime());
		}

		/**
		 * Place où un joueur détaché de {@code ship} a vraiment été : son dernier placement, balayé jusque-là. Pas {@code attachment.feet} à
		 * la pose courante : quand un obstacle l'arrête, c'est la place refusée, peut-être de l'autre côté d'un mur.
		 */
		static Aboard last(ShipEntity ship, ShipAttachment attachment) {
			return attachment.lastPlacedPose == null || attachment.lastPlacedFeet == null ? of(ship, attachment.feet)
				: new Aboard(ship.getUUID(), attachment.lastPlacedFeet, attachment.lastPlacedPose, attachment.lastPlacedTick);
		}
	}

	/**
	 * Dernière arrivée : cause (et raison d'un détachement), tick, place, place à bord quittée (null : aucune), place d'où une téléportation
	 * l'a amené, dans ce niveau (null : inconnue), vrai s'il n'était pas là avant ({@code afar} : venu de plus de {@link #ARRIVAL_RANGE},
	 * d'un autre niveau, réapparu, connecté), et tick où il est venu là ({@code since} : celui de la connexion pour une restauration).
	 */
	record Mark(Cause cause, ServerShipAttachments.@Nullable Reason reason, long tick, ResourceKey<Level> level, Vec3 at, @Nullable Aboard aboard,
		@Nullable Vec3 from, boolean afar, long since) {
		/** La place à bord vaut-elle encore telle quelle, même sans appui dessous : le joueur s'y tenait normalement ? */
		boolean keepsPlace() {
			return reason != ServerShipAttachments.Reason.OUT_OF_BOUNDS && reason != ServerShipAttachments.Reason.FLOATING;
		}
	}

	private static final SearchTurns TURNS = new SearchTurns(SEARCHES_PER_TICK);
	private static long rescues;
	private static @Nullable String lastDeath;

	private SafeArrival() {
	}

	static void register() {
		// Avant la suite d'une réapparition à bord (phase plus tardive), qui téléporte ou attache le joueur.
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> mark(newPlayer, Cause.RESPAWN));
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> {
			if (!ShipAttachable.isAttached(player)) {
				// La place de départ, dans l'autre niveau, n'en est pas une ici ; ce qui l'écrasait non plus.
				arrived(player, null, true);
				ServerShipAttachments.session(player).crushStreak = 0;
			}
		});
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof ServerPlayer player && source.is(DamageTypes.IN_WALL)) {
				lastDeath = deathReport(player);
				SpaceCraft.LOGGER.info(lastDeath);
			}
		});
	}

	// --- Arrivées ------------------------------------------------------------------------------

	static void mark(ServerPlayer player, Cause cause, ServerShipAttachments.@Nullable Reason reason, @Nullable Aboard aboard) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		long now = player.level().getGameTime();
		Mark last = session.arrival;
		// Restauration finie : il est là depuis sa connexion. Connecté : pas venu de loin s'il était parti écrasé.
		boolean waited = (cause == Cause.RESTORE_REFUSED || cause == Cause.RESTORE_EXPIRED) && last != null && last.afar();
		boolean afar = waited || cause == Cause.RESPAWN || cause == Cause.JOIN && !CrushArchive.arrived(player.getUUID()) && !session.hullView.arrived();
		// La prochaine recherche garde son délai : des arrivées répétées n'en donnent pas une par tick.
		session.arrival = new Mark(cause, reason, now, player.level().dimension(), player.position(), aboard, null, afar, waited ? last.since() : now);
	}

	static void mark(ServerPlayer player, Cause cause) {
		mark(player, cause, null, null);
	}

	/**
	 * Téléportation faite (retour, mixin C3c). Une correction de position (sur place, ou à la position jugée par le garde :
	 * {@code correction}) n'est pas une arrivée ; une réapparition ou une connexion du même tick garde sa cause.
	 */
	static void afterTeleport(ServerPlayer player, boolean correction) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Vec3 from = session.teleportFrom;
		session.teleportFrom = null;
		if (correction || session.rescuing || from == null || from.distanceToSqr(player.position()) < 1.0E-4) {
			return;
		}
		session.teleported = true;
		arrived(player, from, from.distanceToSqr(player.position()) > ARRIVAL_RANGE * ARRIVAL_RANGE);
	}

	/**
	 * Fin de tick d'un joueur téléporté pendant qu'un vaisseau l'écrasait ({@code /home} vers sa cabine, le réflexe de qui est coincé) :
	 * l'écrasement est fini s'il est maintenant à plus de {@link #ARRIVAL_RANGE} de la place où il a commencé, ou de {@link #REBOARD_RANGE}
	 * à pied sous des vaisseaux tous à lui, où cette place est souvent à moins de trois blocs de la cabine. Les mémoires du garde sont
	 * alors oubliées : la coque où il est arrivé n'est pas venue sur lui. Mesuré depuis le début de l'écrasement, à la fin du tick : ni un
	 * déplacement plus court (descente de monture, fruit de chorus retombé tout près) ni un aller-retour ne l'en sortent. Plus loin mais
	 * toujours dans une coque d'un autre équipage qui l'écrasait ({@link #stillUnderAStranger}), par un {@code /home}, un fruit de chorus ou
	 * une perle : elle l'écrase encore, sauf si une place est trouvée ({@link #escapes}).
	 */
	static void leaveCrush(ServerPlayer player) {
		ServerShipAttachments.Session session = ServerShipAttachments.existingSession(player);
		if (session == null || !session.teleported) {
			return;
		}
		session.teleported = false;
		Mark mark = session.arrival;
		if (session.crushStreak == 0 || session.crushAt == null || mark == null) {
			return;
		}
		HullView view = HullGuard.view(player);
		double range = crushedByHisOwn(player, view) ? REBOARD_RANGE : ARRIVAL_RANGE;
		boolean left = player.position().distanceToSqr(session.crushAt) > range * range;
		boolean held = left && stillUnderAStranger(player, view);
		session.escapeUntil = held ? player.level().getGameTime() + ESCAPE_TICKS : NO_ESCAPE;
		if (left && !held) {
			session.crushStreak = 0;
			view.forgetCrushes();
		}
		session.arrival = new Mark(mark.cause(), mark.reason(), mark.tick(), mark.level(), mark.at(), mark.aboard(), mark.from(), left && !held,
			mark.since());
	}

	/**
	 * Recoupe-t-il encore, là où il est, une coque arrivée sur lui et qu'il ne peut pas conduire ? Même critère de recouvrement que
	 * l'écrasement ({@link HullGuard#crushTick}). Descendu de sa monture, il en a repris la mémoire ({@link HullGuard#dismountTarget}).
	 */
	private static boolean stillUnderAStranger(ServerPlayer player, HullView view) {
		AABB box = player.getBoundingBox();
		for (int i = 0; i < view.crushSize; i++) {
			ShipEntity ship = view.crushKeys[i] >= 0 && view.crushes[i].kind() == HullPath.Crush.ARRIVED
				? ShipManager.get(player.level()).byId(view.crushKeys[i]) : null;
			if (ship != null && !ship.isRemoved() && !ship.isUnreadable() && !ShipOwnership.mayPilot(player, ship)
				&& !ShipLocalCollider.isFree(ship.getStorage(), ship.getTransform().toLocalAabb(box))) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Les vaisseaux arrivés sur le joueur sont-ils tous de ceux qu'il peut conduire (au moins un) ? Descendu de sa monture, il en a repris la
	 * mémoire ({@link HullGuard#dismountTarget}).
	 */
	private static boolean crushedByHisOwn(ServerPlayer player, HullView view) {
		boolean own = false;
		for (int i = 0; i < view.crushSize; i++) {
			ShipEntity ship = view.crushKeys[i] >= 0 && view.crushes[i].kind() == HullPath.Crush.ARRIVED
				? ShipManager.get(player.level()).byId(view.crushKeys[i]) : null;
			if (ship != null) {
				if (!ShipOwnership.mayPilot(player, ship)) {
					return false;
				}
				own = true;
			}
		}
		return own;
	}

	private static void arrived(ServerPlayer player, @Nullable Vec3 from, boolean afar) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		long now = player.level().getGameTime();
		Mark last = session.arrival;
		boolean same = last != null && last.tick() == now && (last.cause() == Cause.RESPAWN || last.cause() == Cause.JOIN);
		session.arrival = new Mark(same ? last.cause() : Cause.TELEPORT, null, now, player.level().dimension(), player.position(), null, from,
			afar || same && last.afar(), now);
	}

	/** L'écrasement, commencé il y a {@code streak} ticks, suit-il l'arrivée {@code mark}, le joueur toujours près d'elle ? */
	private static boolean covers(ServerPlayer player, @Nullable Mark mark, long now, int streak, List<ShipEntity> hulls) {
		if (mark == null || now - streak - mark.tick() > ARRIVAL_TICKS || !mark.level().equals(player.level().dimension())) {
			return false;
		}
		if (player.position().distanceToSqr(mark.at()) <= ARRIVAL_RANGE * ARRIVAL_RANGE) {
			return true;
		}
		for (ShipEntity ship : hulls) {
			// Vaisseau en mouvement : le joueur l'a suivi.
			if (known(mark, ship) && anchored(player, ship).distanceToSqr(mark.aboard().feet()) <= ARRIVAL_RANGE * ARRIVAL_RANGE) {
				return true;
			}
		}
		return false;
	}

	private static boolean known(Mark mark, ShipEntity ship) {
		return mark.aboard() != null && mark.aboard().ship().equals(ship.getUUID());
	}

	// --- Fin de tick ---------------------------------------------------------------------------

	/**
	 * Joueur non attaché, à pied, écrasé ce tick par les coques que recoupe sa boîte {@code box} ({@link HullGuard#crushTick}) : vrai si
	 * ce n'est pas un écrasement (aucun dégât), le joueur replacé si une place libre existe.
	 */
	static boolean spares(ServerPlayer player, HullView view, ShipManager ships, AABB box) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		long now = player.level().getGameTime();
		int streak = session.crushStreak;
		Mark mark = session.arrival;
		if (mark == null && streak < RELEASE_TICKS) {
			return false;
		}
		List<ShipEntity> hulls = new ArrayList<>(2);
		for (ShipEntity ship : ships.intersecting(box)) {
			if (!ship.isRemoved() && !ship.isUnreadable()) {
				hulls.add(ship);
			}
		}
		if (session.escapeUntil != NO_ESCAPE) {
			return escapes(player, session, view, hulls, box, now);
		}
		boolean arrival = covers(player, mark, now, streak, hulls);
		if (!arrival && streak < RELEASE_TICKS) {
			return false;
		}
		// Écrasement commencé avec l'arrivée, ou juste après ; jamais avant elle : une descente de monture, ou un fruit de chorus retombé
		// tout près, pendant qu'un vaisseau l'écrase n'y change rien (plus loin : leaveCrush).
		long delay = arrival ? now - streak + 1 - mark.since() : Long.MAX_VALUE;
		boolean justThen = delay >= 0 && delay <= SAME_MOMENT_TICKS;
		HullPath.Crush memory = view.scratchCrush;
		for (ShipEntity ship : hulls) {
			view.crushInto(ship.getId(), memory);
			if (memory.kind() == HullPath.Crush.ARRIVED && !(justThen && mark.afar())) {
				// Un vaisseau s'est posé sur lui, ou l'a poussé contre un mur : écrasé (règle de l'utilisateur). Sauf celui à bord duquel il
				// était à l'instant, si sa place y est toujours libre : il n'est pas pris entre deux, il a seulement été détaché.
				return justThen && known(mark, ship) && returned(player, ship, mark);
			}
		}
		if (session.restore != null) {
			// Attendu à bord : la restauration le placera.
			return true;
		}
		if (now >= session.nextRescue && !player.isSleeping() && takeSearch(player)) {
			session.nextRescue = now + RETRY_TICKS;
			hulls.removeIf(ship -> ShipLocalCollider.isFree(ship.getStorage(), ship.getTransform().toLocalAabb(box)));
			if (place(player, arrival ? mark : null, hulls)) {
				replaced(session);
			}
		}
		return true;
	}

	/**
	 * La seule recherche d'un joueur téléporté dans la coque d'un autre équipage qui l'écrasait déjà ({@link #leaveCrush}) : vrai s'il est
	 * épargné ce tick, replacé, ou à son tour bientôt ({@link #ESCAPE_TICKS} au plus). Sans place, l'écrasement reprend où il en était.
	 */
	private static boolean escapes(ServerPlayer player, ServerShipAttachments.Session session, HullView view, List<ShipEntity> hulls, AABB box,
		long now) {
		if (now < session.nextRescue || player.isSleeping() || !takeSearch(player)) {
			return now < session.escapeUntil;
		}
		session.nextRescue = now + RETRY_TICKS;
		session.escapeUntil = NO_ESCAPE;
		hulls.removeIf(ship -> ShipLocalCollider.isFree(ship.getStorage(), ship.getTransform().toLocalAabb(box)));
		if (!place(player, session.arrival, hulls)) {
			return false;
		}
		view.forgetCrushes();
		replaced(session);
		return true;
	}

	/**
	 * Joueur détaché par le serveur à bord d'un vaisseau, et qui n'a pas pu s'y rattacher : sa boîte droite recoupe toujours la coque
	 * penchée, ou la coque en mouvement le pousse à chaque tick, et sa revendication attendrait sans fin la confirmation d'une
	 * téléportation ({@code awaiting}). Rendu à bord, à sa place ou à côté, par les mêmes règles qu'un joueur écrasé.
	 */
	static void rejoin(ServerPlayer player, ShipManager ships, AABB box, boolean awaiting) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Mark mark = session.arrival;
		if (mark == null || mark.cause() != Cause.DETACHED || mark.reason() == null || !mark.keepsPlace() || mark.aboard() == null
			|| !ServerShipAttachments.isEligible(player)) {
			return;
		}
		long now = player.level().getGameTime();
		long since = now - mark.tick();
		if (since < REJOIN_OVERLAP_TICKS || since > ARRIVAL_TICKS || now < session.nextRescue || !mark.level().equals(player.level().dimension())) {
			return;
		}
		for (ShipEntity ship : ships.intersecting(box)) {
			if (!known(mark, ship) || ship.isRemoved() || ship.isUnreadable()
				|| anchored(player, ship).distanceToSqr(mark.aboard().feet()) > ARRIVAL_RANGE * ARRIVAL_RANGE) {
				continue;
			}
			if ((awaiting && since >= REJOIN_PUSHED_TICKS || HullPath.overlaps(ship.getStorage(), ship.getTransform(), box, AttachSettings.contactSlack))
				&& takeSearch(player)) {
				session.nextRescue = now + RETRY_TICKS;
				Vec3 feet = aboard(player, ship, mark);
				if (feet != null && attachAt(player, ship, feet, mark)) {
					replaced(session);
				}
			}
			return;
		}
	}

	/**
	 * Pose dehors un joueur que les coques {@code pins} coincent sans avoir le droit de le blesser ({@link UnarmedCrush}) : de son côté de
	 * l'une d'elles ({@link #beside}), jamais à bord. Un cavalier descend de sa monture, qui reste. Aucune place : il ne bouge pas, et la
	 * recherche est refaite plus tard.
	 */
	static void release(ServerPlayer player, List<ShipEntity> pins) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		long now = player.level().getGameTime();
		if (now < session.nextRelease || !takeSearch(player)) {
			return;
		}
		session.nextRelease = now + RELEASE_RETRY_TICKS;
		for (ShipEntity ship : pins) {
			Vec3 out = beside(player, ship);
			if (out == null) {
				continue;
			}
			if (player.isPassenger()) {
				session.rescuing = true;
				try {
					player.stopRiding();
				} finally {
					session.rescuing = false;
				}
			}
			sendOut(player, ship, null, out);
			replaced(session);
			return;
		}
	}

	private static void replaced(ServerShipAttachments.Session session) {
		rescues++;
		session.arrivalRescues++;
		session.crushStreak = 0;
	}

	/** Rend au joueur la place exacte qu'il avait à bord de {@code ship}, si elle est libre et que rien ne l'en sépare. */
	private static boolean returned(ServerPlayer player, ShipEntity ship, Mark mark) {
		Vec3 feet = mark.aboard().feet();
		if (!mark.keepsPlace() || !ShipLocalCollider.isFree(ship.getStorage(), AttachFrames.localBox(player, feet))
			|| ServerShipAttachments.restoreChecked(player) && !carriedHere(player, ship, mark) || !attachAt(player, ship, feet, mark)) {
			return false;
		}
		replaced(ServerShipAttachments.session(player));
		return true;
	}

	/** Le corps du joueur, à la place qu'il avait à bord, a suivi le vaisseau jusqu'ici sans rien toucher. */
	private static boolean carriedHere(ServerPlayer player, ShipEntity ship, Mark mark) {
		return CarrySweep.bodyCarried(player, ship, mark.aboard().pose(), mark.aboard().feet(), mark.aboard().tick(), ship.getTransform(),
			mark.aboard().feet());
	}

	/** {@link #SEARCHES_PER_TICK} recherches au plus par tick, tous joueurs confondus : les autres attendent leur tour, sans dégâts. */
	private static boolean takeSearch(ServerPlayer player) {
		return TURNS.take(player.getUUID(), player.level().getServer().getTickCount());
	}

	private static Vec3 anchored(ServerPlayer player, ShipEntity ship) {
		return AttachFrames.feetFromEye(ship.getTransform(), player.getEyePosition(), player.getEyeHeight());
	}

	/**
	 * Rend une place libre au joueur : à bord de l'une des coques {@code hulls}, sinon dehors, sinon d'où il vient ; dans cet ordre-ci si,
	 * dehors, il flotterait dans le vide ou manquerait d'air : d'où il vient, sinon dehors. Faux : aucune.
	 */
	private static boolean place(ServerPlayer player, @Nullable Mark mark, List<ShipEntity> hulls) {
		if (mark != null) {
			hulls.sort(Comparator.comparing(ship -> !known(mark, ship)));
			for (ShipEntity ship : hulls) {
				Vec3 feet = aboard(player, ship, mark);
				if (feet != null && attachAt(player, ship, feet, mark)) {
					return true;
				}
			}
		}
		for (ShipEntity ship : hulls) {
			// De quel côté du vaisseau d'un inconnu il ressort n'est pas son choix : le plus court, ou rien.
			Vec3 out = outside(player, ship, mark == null || !ShipOwnership.mayPilot(player, ship));
			if (out != null) {
				Vec3 back = inhospitable(player, out) ? wayBack(player, mark) : null;
				sendOut(player, ship, mark, back != null ? back : out);
				return true;
			}
		}
		Vec3 back = hulls.isEmpty() ? null : wayBack(player, mark);
		if (back != null) {
			// Rien de libre là où la téléportation l'a mis : elle est annulée.
			sendOut(player, hulls.getFirst(), mark, back);
			return true;
		}
		return false;
	}

	/**
	 * D'où la téléportation {@code mark} l'a pris, pour l'annuler : seulement si elle est récente, et si la place est encore sûre
	 * ({@link #holds}) ; ni en plein vol, ni dans la lave qu'il fuyait. Null sinon.
	 */
	private static @Nullable Vec3 wayBack(ServerPlayer player, @Nullable Mark mark) {
		return mark == null || mark.from() == null || player.level().getGameTime() - mark.tick() > ARRIVAL_TICKS || !holds(player, mark.from()) ? null
			: mark.from();
	}

	/** Debout aux pieds monde {@code feet}, il flotterait dans le vide, ou n'aurait pas d'air respirable (sous l'eau comprise). */
	private static boolean inhospitable(ServerPlayer player, Vec3 feet) {
		ServerLevel level = player.level();
		double eye = feet.y + player.getEyeHeight();
		return weightless(player, feet) || submerged(player, feet)
			|| !Breathability.isBreathable(level.dimension(), eye) && !PressureService.breathableRoomAt(level, BlockPos.containing(feet.x, eye, feet.z));
	}

	/** Aux pieds monde {@code feet}, ses yeux seraient-ils dans un fluide ? */
	private static boolean submerged(ServerPlayer player, Vec3 feet) {
		double eye = feet.y + player.getEyeHeight();
		BlockPos head = BlockPos.containing(feet.x, eye, feet.z);
		FluidState fluid = player.level().getFluidState(head);
		return !fluid.isEmpty() && eye < head.getY() + fluid.getHeight(player.level(), head);
	}

	/** Une sortie en {@code to} lui mettrait-elle la tête sous l'eau, alors qu'il l'a à l'air ? */
	private static boolean drowns(ServerPlayer player, Vec3 to) {
		return submerged(player, to) && !submerged(player, player.position());
	}

	private static boolean weightless(ServerPlayer player, Vec3 feet) {
		return EntityGravity.feltStrengthAt(player, feet) < SuitSettings.freeOrientationEnterGravity;
	}

	private static boolean attachAt(ServerPlayer player, ShipEntity ship, Vec3 feet, Mark mark) {
		Vec3 view = AttachFrames.localView(ship.getTransform().rotation(), player.getViewVector(1.0F));
		String why = describe(player, mark);
		if (!ServerShipAttachments.serverAttach(player, ship, feet, AttachFrames.yawOf(view), AttachFrames.pitchOf(view), Vec3.ZERO,
			supported(player, ship, feet))) {
			return false;
		}
		note(player, ship, why, "replacé à bord", feet);
		return true;
	}

	private static void sendOut(ServerPlayer player, ShipEntity ship, @Nullable Mark mark, Vec3 out) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		session.rescuing = true;
		try {
			player.connection.teleport(out.x, out.y, out.z, player.getYRot(), player.getXRot());
		} finally {
			session.rescuing = false;
		}
		player.resetFallDistance();
		note(player, ship, mark == null ? "coincé depuis " + session.crushStreak + " ticks" : describe(player, mark), "sorti du vaisseau", out);
	}

	/** Journal d'un joueur replacé : INFO, une fois par {@link #NOTE_TICKS} ticks et par joueur, DEBUG entre-temps. */
	private static void note(ServerPlayer player, ShipEntity ship, String why, String what, Vec3 at) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		long now = player.level().getGameTime();
		boolean info = now >= session.nextArrivalNote;
		if (info) {
			session.nextArrivalNote = now + NOTE_TICKS;
		}
		SpaceCraft.LOGGER.atLevel(info ? org.slf4j.event.Level.INFO : org.slf4j.event.Level.DEBUG).log("{} dans un bloc du vaisseau {} ({}) : {} en {}",
			player.getScoreboardName(), ship.getId(), why, what, text(at));
	}

	private static boolean supported(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		return ShipLocalCollider.supportDistance(ship.getStorage(), AttachFrames.localBox(player, feet), 0.1) < 0.01;
	}

	// --- À bord ----------------------------------------------------------------------------------

	/** Place à bord de {@code ship} pour le joueur arrivé selon {@code mark}, pieds locaux, ou null. */
	private static @Nullable Vec3 aboard(ServerPlayer player, ShipEntity ship, Mark mark) {
		boolean checked = ServerShipAttachments.restoreChecked(player);
		boolean crew = ShipOwnership.mayPilot(player, ship);
		if (known(mark, ship)) {
			// Suite d'une vie à bord : sa place, si aucun bloc du monde n'est passé entre elle et lui depuis.
			Vec3 start = mark.aboard().feet();
			if (!checked || carriedHere(player, ship, mark)) {
				Vec3 feet = near(player, ship, start, crew, mark.keepsPlace(), checked ? place -> CarrySweep.bodyReaches(player, ship, start, place) : null);
				if (feet != null) {
					return feet;
				}
			}
		}
		if (!crew) {
			return null;
		}
		Vec3 start = anchored(player, ship);
		return near(player, ship, start, true, false, checked ? place -> CarrySweep.arrivalClear(player, ship, start, place) : null);
	}

	/**
	 * Place libre la plus proche de l'ancre {@code feet} d'un joueur attendu à bord, quand un bloc du vaisseau l'occupe : sans traverser la
	 * coque pour qui n'est pas de l'équipage, et jugée comme l'ancre quand la restauration est contrôlée. Null : aucune, ou pas encore son
	 * tour ; appelée à chaque tick de l'attente, elle ne cherche que tous les {@link #RETRY_TICKS} ticks.
	 */
	static @Nullable Vec3 nearAnchor(ServerPlayer player, ShipEntity ship, Vec3 feet, boolean load) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		long now = player.level().getGameTime();
		if (now < session.nextRescue || !takeSearch(player)) {
			return null;
		}
		session.nextRescue = now + RETRY_TICKS;
		return near(player, ship, feet, ShipOwnership.mayPilot(player, ship), false, ServerShipAttachments.restoreChecked(player)
			? place -> CarrySweep.restorable(player, ship, place, load) == CarrySweep.Restore.SAFE : null);
	}

	/**
	 * Rattache un joueur que le mod porte d'un vaisseau à l'autre, ou d'un siège au pont (scission, fusion, transition orbitale, sortie de
	 * siège, réapparition), aux pieds {@code feet} ; si un bloc les occupe, à une place voisine reliée à eux ; faux s'il n'y en a pas (il
	 * reste détaché, sa place notée pour {@link #spares}).
	 */
	public static boolean attach(ServerPlayer player, ShipEntity ship, Vec3 feet, float yaw, float pitch, Vec3 velocity, boolean onGround, Cause cause) {
		if (ServerShipAttachments.serverAttach(player, ship, feet, yaw, pitch, velocity, onGround)) {
			return true;
		}
		if (ship.isRemoved() || !ServerShipAttachments.isEligible(player)) {
			return false;
		}
		Vec3 near = near(player, ship, feet, ShipOwnership.mayPilot(player, ship), false,
			ServerShipAttachments.restoreChecked(player) ? place -> CarrySweep.bodyReaches(player, ship, feet, place) : null);
		if (near != null && ServerShipAttachments.serverAttach(player, ship, near, yaw, pitch, Vec3.ZERO, supported(player, ship, near))) {
			return true;
		}
		// Encore attaché au vaisseau qu'il quitte : il n'y a plus de place.
		ServerShipAttachments.forceDetach(player, ServerShipAttachments.Reason.INVALID, false);
		mark(player, cause, ServerShipAttachments.Reason.INVALID, Aboard.of(ship, feet));
		return false;
	}

	/**
	 * Rattache à {@code ship} un joueur dont le vaisseau {@code left} vient d'être absorbé par lui, ou dont il est un morceau : il reste où il
	 * se trouve ({@link ServerShipAttachments#carryOver}), dans le repère que donne {@code mapping} ; sinon comme {@link #attach}.
	 */
	public static boolean carryOver(ServerPlayer player, ShipEntity left, ShipEntity ship, ShipAttachment from, LocalMapping mapping) {
		float[] view = ShipRelocations.mapView(mapping, from.yaw, from.pitch);
		return ServerShipAttachments.carryOver(player, left, ship, from, mapping, view[0], view[1]) || attach(player, ship,
			mapping.apply(from.actualFeet()), view[0], view[1], mapping.applyDirection(from.velocity), from.onGround, Cause.DETACHED);
	}

	/**
	 * Place libre la meilleure autour des pieds locaux {@code start} : la boîte du joueur libre dans le vaisseau, son corps libre du monde
	 * et des autres vaisseaux, un bloc du vaisseau dessous (sauf {@code start} même avec {@code keep}), admise par {@code reach} (null :
	 * toutes), et sans traverser la coque depuis {@code start} si {@code crew} est faux (les formes que {@code start} recoupe ont poussé sur
	 * lui : ignorées). La plus proche l'emporte, couverte et proche d'un appui de préférence.
	 */
	private static @Nullable Vec3 near(ServerPlayer player, ShipEntity ship, Vec3 start, boolean crew, boolean keep, @Nullable Predicate<Vec3> reach) {
		ShipBlockStorage storage = ship.getStorage();
		AABB bounds = AttachFrames.localBounds(ship);
		if (bounds == null) {
			return null;
		}
		if (keep && ShipLocalCollider.isFree(storage, AttachFrames.localBox(player, start)) && CarrySweep.bodyFree(player, ship, start)) {
			return start;
		}
		ServerShipAttachments.session(player).arrivalSearches++;
		AABB from = AttachFrames.localBox(player, start).deflate(AttachSettings.contactSlack);
		Vec3 best = null;
		double bestScore = Double.MAX_VALUE;
		for (Vec3 feet : candidates(player, ship, start)) {
			double distance = feet.distanceTo(start);
			if (distance >= bestScore) {
				break;
			}
			AABB box = AttachFrames.localBox(player, feet);
			double room = Math.min(box.minY - bounds.minY, HEIGHT);
			if (room <= 0.0 || box.maxX <= bounds.minX || box.minX >= bounds.maxX || box.maxZ <= bounds.minZ || box.minZ >= bounds.maxZ
				|| !ShipLocalCollider.isFree(storage, box)) {
				continue;
			}
			double drop = ShipLocalCollider.supportDistance(storage, box, room);
			if (drop >= room) {
				continue;
			}
			double score = distance + Math.max(0.0, drop - 1.0) * DROP + (covered(storage, box, bounds) ? 0.0 : OPEN_SKY);
			if (score >= bestScore || !crew && !ShipLocalCollider.clearPath(storage, from, feet.subtract(start)) || !CarrySweep.bodyFree(player, ship, feet)
				|| reach != null && !reach.test(feet)) {
				continue;
			}
			best = feet;
			bestScore = score;
		}
		return best;
	}

	/** Un bloc du vaisseau au-dessus de la boîte ? */
	private static boolean covered(ShipBlockStorage storage, AABB box, AABB bounds) {
		return bounds.maxY > box.maxY && ShipLocalCollider.hasBlockIn(storage,
			new AABB(box.minX, box.maxY, box.minZ, box.maxX, Math.min(bounds.maxY, box.maxY + HEIGHT), box.maxZ));
	}

	/**
	 * Places essayées autour de {@code start}, de la plus proche à la plus lointaine : relevée de 0 à 0,6 bloc (comme l'attache du client),
	 * poussée hors des blocs selon chaque axe du vaisseau, et posée au milieu des cases voisines.
	 */
	private static List<Vec3> candidates(ServerPlayer player, ShipEntity ship, Vec3 start) {
		List<Vec3> places = new ArrayList<>(280);
		for (int step = 0; step <= 12; step++) {
			places.add(start.add(0.0, step * 0.05, 0.0));
		}
		double[] pushes = ShipLocalCollider.pushDistances(ship.getStorage(), AttachFrames.localBox(player, start), PUSH);
		for (Direction direction : Direction.values()) {
			double push = pushes[direction.ordinal()];
			if (push > 0.0) {
				places.add(start.add(direction.getStepX() * push, direction.getStepY() * push, direction.getStepZ() * push));
			}
		}
		BlockPos center = BlockPos.containing(start.x, start.y + 0.5, start.z);
		for (int dy = -CELL_REACH_Y; dy <= CELL_REACH_Y; dy++) {
			for (int dx = -CELL_REACH; dx <= CELL_REACH; dx++) {
				for (int dz = -CELL_REACH; dz <= CELL_REACH; dz++) {
					places.add(new Vec3(center.getX() + dx + 0.5, center.getY() + dy, center.getZ() + dz + 0.5));
				}
			}
		}
		places.sort(Comparator.comparingDouble(place -> place.distanceToSqr(start)));
		return places;
	}

	// --- Dehors ------------------------------------------------------------------------------------

	/**
	 * Pieds monde hors de l'emprise du vaisseau : la plus courte des six translations selon ses axes qui l'en sortent, libre de tout bloc
	 * (monde et vaisseaux), où il ne tombe, ne brûle ({@link #holds}) ni ne se noie, sans rien traverser du monde ni d'un autre vaisseau. Avec
	 * {@code shortestOnly} (vaisseau d'un inconnu, arrivée inconnue), la plus courte seulement : un joueur coincé ne choisit pas de quel
	 * côté du vaisseau il ressort en bouchant les autres. Null : aucune.
	 */
	private static @Nullable Vec3 outside(ServerPlayer player, ShipEntity ship, boolean shortestOnly) {
		AABB bounds = AttachFrames.localBounds(ship);
		Vec3 from = player.position();
		if (bounds == null || ServerShipAttachments.restoreChecked(player) && !CarrySweep.uprightFree(player, ship, from)) {
			// Dans un bloc du monde : le trajet l'ignorerait, et passerait au travers. Permis quand les déplacements ne sont pas contrôlés.
			return null;
		}
		ShipTransform pose = ship.getTransform();
		AABB local = pose.toLocalAabb(player.getBoundingBox());
		Vec3[] exits = {new Vec3(bounds.maxX - local.minX + MARGIN, 0.0, 0.0), new Vec3(bounds.minX - local.maxX - MARGIN, 0.0, 0.0),
			new Vec3(0.0, bounds.maxY - local.minY + MARGIN, 0.0), new Vec3(0.0, bounds.minY - local.maxY - MARGIN, 0.0),
			new Vec3(0.0, 0.0, bounds.maxZ - local.minZ + MARGIN), new Vec3(0.0, 0.0, bounds.minZ - local.maxZ - MARGIN)};
		List<Vec3> sorted = new ArrayList<>(List.of(exits));
		sorted.sort(Comparator.comparingDouble(Vec3::lengthSqr));
		for (Vec3 exit : shortestOnly ? sorted.subList(0, 1) : sorted) {
			Vec3 to = from.add(pose.toWorldDir(exit));
			if (holds(player, to) && !drowns(player, to) && CarrySweep.clear(player, ship, from, to, player.level().getGameTime())) {
				return to;
			}
		}
		return null;
	}

	/**
	 * Pieds monde {@code to} où poser le joueur debout, dehors : dans la bordure, blocs connus (chunk chargé, ou hors de la hauteur de
	 * construction), libres du monde et de tous les vaisseaux, au-dessus d'un appui proche (sauf sans gravité à cet endroit), sans lave ni
	 * feu.
	 */
	private static boolean holds(ServerPlayer player, Vec3 to) {
		ServerLevel level = player.level();
		BlockPos cell = BlockPos.containing(to);
		return CarrySweep.columnsLoaded(level, cell, cell) && level.getWorldBorder().isWithinBounds(to) && CarrySweep.uprightFree(player, null, to)
			&& (hasSupport(player, to) || weightless(player, to)) && !burns(player, to);
	}

	/**
	 * Pieds monde à côté de l'emprise du vaisseau {@code ship} qui coince le joueur : à l'horizontale, vers le plus proche des deux bords de
	 * chacun de ses axes, le plus court d'abord. Il ne ressort donc jamais de l'autre côté de la coque, ni dessus, ni dessous. Le trajet, à
	 * plat ou par-dessus une marche de {@link #STEP}, ne traverse rien du monde ni d'un autre vaisseau, que le serveur contrôle les
	 * déplacements ou non ; il ne tombe, ne brûle ({@link #holds}) ni ne se noie à l'arrivée. Null : aucune.
	 */
	private static @Nullable Vec3 beside(ServerPlayer player, ShipEntity ship) {
		AABB bounds = AttachFrames.localBounds(ship);
		Vec3 from = player.position();
		Entity mount = player.getVehicle();
		if (mount != null && mount.getY() > from.y && mount.getY() - from.y < STEP) {
			// Assis plus bas que sa monture, dans un bateau par exemple : sa boîte mord le sol. Il part du pied de la monture.
			from = new Vec3(from.x, mount.getY(), from.z);
		}
		AABB start = player.getBoundingBox().move(from.subtract(player.position()));
		if (bounds == null || !startsClear(player, ship, start)) {
			// Dans un bloc du monde ou la coque d'un tiers : le trajet l'ignorerait, et passerait au travers.
			return null;
		}
		ShipTransform pose = ship.getTransform();
		AABB local = pose.toLocalAabb(start);
		List<Vec3> sides = new ArrayList<>(3);
		for (Direction axis : new Direction[] {Direction.EAST, Direction.UP, Direction.SOUTH}) {
			Vec3 world = pose.toWorldDir(Vec3.atLowerCornerOf(axis.getUnitVec3i()));
			double flat = Math.hypot(world.x, world.z);
			if (flat > 0.5) {
				Vec3 side = new Vec3(world.x / flat, 0.0, world.z / flat);
				Vec3 along = pose.toLocalDir(side);
				double ahead = leaving(local, bounds, along);
				double behind = leaving(local, bounds, along.reverse());
				sides.add(side.scale(ahead <= behind ? ahead + MARGIN : -behind - MARGIN));
			}
		}
		sides.sort(Comparator.comparingDouble(Vec3::lengthSqr));
		long now = player.level().getGameTime();
		Vec3 step = new Vec3(0.0, STEP, 0.0);
		for (Vec3 side : sides) {
			if (side.length() > CarrySweep.MAX_SWEEP) {
				continue;
			}
			for (Vec3 to : new Vec3[] {from.add(side), from.add(step).add(side)}) {
				if (holds(player, to) && !drowns(player, to) && (to.y > from.y ? CarrySweep.detourClear(player, ship, from, step, side, now)
					: CarrySweep.firstContact(player, ship, from, to, now) > 1.0)) {
					return to;
				}
			}
		}
		return null;
	}

	/** Longueur (blocs) à parcourir selon {@code along} (unitaire) pour que la boîte {@code box} quitte {@code bounds} ; 0 : elle est dehors. */
	private static double leaving(AABB box, AABB bounds, Vec3 along) {
		double length = Double.MAX_VALUE;
		for (Direction.Axis axis : Direction.Axis.values()) {
			double speed = along.get(axis);
			if (Math.abs(speed) > 1.0E-6) {
				length = Math.min(length, (speed > 0.0 ? bounds.max(axis) - box.min(axis) : bounds.min(axis) - box.max(axis)) / speed);
			}
		}
		return Math.max(0.0, length);
	}

	/** La boîte {@code box} du joueur ne recoupe ni le monde, ni un vaisseau autre que {@code ship} où il n'aurait pas le droit de tout ouvrir. */
	private static boolean startsClear(ServerPlayer player, ShipEntity ship, AABB box) {
		if (!player.level().noBlockCollision(player, box.deflate(AttachSettings.contactSlack))) {
			return false;
		}
		for (ShipEntity other : ShipManager.get(player.level()).intersecting(box)) {
			if (other != ship && !other.isUnreadable() && !ShipOwnership.mayPilot(player, other)
				&& HullPath.overlaps(other.getStorage(), other.getTransform(), box, AttachSettings.contactSlack)) {
				return false;
			}
		}
		return true;
	}

	/** De la lave ou du feu aux pieds monde {@code feet}, ou dessous avant le premier appui ? */
	private static boolean burns(ServerPlayer player, Vec3 feet) {
		ServerLevel level = player.level();
		double half = player.getBbWidth() / 2.0;
		AABB box = new AABB(feet.x - half, feet.y, feet.z - half, feet.x + half, feet.y + player.getBbHeight(), feet.z + half);
		for (int drop = 0; drop <= SUPPORT; drop++) {
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
				BlockState state = level.getBlockState(pos);
				if (state.is(BlockTags.FIRE) || state.getFluidState().is(FluidTags.LAVA)) {
					return true;
				}
			}
			if (!level.noBlockCollision(player, box)) {
				return false;
			}
			box = new AABB(box.minX, feet.y - drop - 1.0, box.minZ, box.maxX, feet.y - drop, box.maxZ);
		}
		return false;
	}

	/** Un bloc du monde ou d'un vaisseau, ou de l'eau, à moins de {@link #SUPPORT} sous les pieds monde {@code feet} ? */
	private static boolean hasSupport(ServerPlayer player, Vec3 feet) {
		ServerLevel level = player.level();
		double half = player.getBbWidth() / 2.0;
		AABB below = new AABB(feet.x - half, feet.y - SUPPORT, feet.z - half, feet.x + half, feet.y, feet.z + half);
		if (!level.noBlockCollision(player, below) || level.containsAnyLiquid(below)) {
			// De la lave, elle, est refusée ensuite ({@link #burns}).
			return true;
		}
		ShipManager ships = ShipManager.get(level);
		if (ships.anyIntersecting(below)) {
			for (ShipEntity ship : ships.intersecting(below)) {
				if (!ship.isUnreadable() && ShipLocalCollider.hasBlockIn(ship.getStorage(), ship.getTransform().toLocalAabb(below))) {
					return true;
				}
			}
		}
		return false;
	}

	// --- Journal -------------------------------------------------------------------------------------

	/** Arrivée {@code mark} en clair, avec les ticks écoulés. */
	static String describe(ServerPlayer player, @Nullable Mark mark) {
		if (mark == null) {
			return "arrivée inconnue";
		}
		String reason = mark.reason() != null ? " " + mark.reason() : mark.cause() == Cause.DETACHED ? " demandé par le client" : "";
		return mark.cause().label + reason + " il y a "
			+ Math.max(0L, player.level().getGameTime() - mark.tick()) + " ticks";
	}

	/**
	 * Une ligne sur un joueur mort étouffé : où, attaché ou non, le vaisseau et le bloc qui l'écrasent et la raison retenue par le garde
	 * (sinon le bloc du monde), et ce qui l'avait amené là.
	 */
	private static String deathReport(ServerPlayer player) {
		StringBuilder line = new StringBuilder();
		ShipAttachment attachment = ShipAttachable.of(player);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		line.append(player.getScoreboardName()).append(" mort étouffé en ").append(text(player.position())).append(" (")
			.append(player.level().dimension().identifier()).append("), ")
			.append(attachment != null ? "attaché au vaisseau " + attachment.shipId + " en " + text(attachment.actualFeet()) : "non attaché");
		AABB box = player.getBoundingBox();
		boolean hull = false;
		for (ShipEntity ship : ShipManager.get(player.level()).intersecting(box)) {
			if (ship.isRemoved() || ship.isUnreadable()) {
				continue;
			}
			String block = overlappedBlock(ship, box);
			if (block != null) {
				HullPath.Crush memory = new HullPath.Crush();
				session.hullView.crushInto(ship.getId(), memory);
				line.append(" ; écrasé par le vaisseau ").append(ship.getId()).append(", bloc ").append(block).append(", ").append(kind(memory));
				hull = true;
			}
		}
		if (!hull) {
			BlockPos eye = BlockPos.containing(player.getEyePosition());
			line.append(" ; bloc du monde ").append(BuiltInRegistries.BLOCK.getKey(player.level().getBlockState(eye).getBlock())).append(" en ")
				.append(eye.toShortString());
		}
		return line.append(" ; ").append(session.crushStreak).append(" ticks de suite dans la coque ; ").append(describe(player, session.arrival))
			.append(session.restore != null ? " ; restauration en attente" : "").toString();
	}

	/** Bloc du vaisseau que recoupe la boîte monde {@code box}, le plus près de son milieu : nom et case locale ; null : aucun. */
	private static @Nullable String overlappedBlock(ShipEntity ship, AABB box) {
		SweptObb.Obb body = SweptObb.Obb.of(ship.getTransform(), box);
		String[] found = {null};
		double[] nearest = {Double.MAX_VALUE};
		ShipLocalCollider.forEachShape(ship.getStorage(), body.bounds(), (pos, state, shape) -> {
			double distance = shape.bounds().getCenter().distanceToSqr(body.center);
			if (distance < nearest[0] && body.overlaps(shape)) {
				nearest[0] = distance;
				found[0] = BuiltInRegistries.BLOCK.getKey(state.getBlock()) + " en " + pos.toShortString();
			}
			return true;
		});
		return found[0];
	}

	private static String kind(HullPath.Crush memory) {
		return switch (memory.kind()) {
			case HullPath.Crush.ARRIVED -> "vaisseau arrivé sur lui";
			case HullPath.Crush.APPEARED -> "vaisseau apparu sur lui";
			case HullPath.Crush.CHANGED -> "formes changées";
			case HullPath.Crush.UNKNOWN -> "arrivée inconnue du garde";
			default -> "sans mémoire du garde";
		};
	}

	static String text(Vec3 at) {
		return String.format(Locale.ROOT, "(%.2f ; %.2f ; %.2f)", at.x, at.y, at.z);
	}

	/** Tests seulement : oublie ce qui a amené le joueur là où il est ; le garde des coques est alors jugé seul, il n'est plus replacé. */
	public static void forget(ServerPlayer player) {
		ServerShipAttachments.session(player).arrival = null;
	}

	/** Joueurs replacés depuis le démarrage (tests, mesures). */
	public static long rescues() {
		return rescues;
	}

	/** Dernière ligne de journal d'une mort par étouffement (tests). */
	public static @Nullable String lastDeath() {
		return lastDeath;
	}
}
