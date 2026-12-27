package com.spacecraft.remote.camera;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.logic.CameraBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.link.GridLinkTable;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.Crew;
import com.spacecraft.logic.GridIndexes;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.network.payload.CameraViewPayload;
import com.spacecraft.remote.AntennaLink;
import com.spacecraft.remote.RemoteMessages;
import com.spacecraft.remote.RemotePreload;
import com.spacecraft.remote.RemoteSettings;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.ViewAnchor;
import com.spacecraft.seat.SeatSession;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.attach.ServerShipAttachments;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Vues de caméra des joueurs (REMOTE_CONTROL_DESIGN, D9, lot 6, étapes 3 à 5 ; complément D13, lot 6B), côté serveur. Une vue au
 * plus par joueur, de l'un de deux genres :
 * <ul>
 *   <li><b>locale</b> ({@link Type#LOCAL}) : caméra de la construction du poste où le corps est assis ({@link Origin#SEAT}) ou du
 *       drone qu'il commande ({@link Origin#REMOTE}) ({@link SeatSession#of}, {@link ConstructResolver}), opérationnelle, allumée et
 *       alimentée, que le joueur peut commander ({@link TargetRights#allows}) ;</li>
 *   <li><b>liée</b> ({@link Type#LINKED}, lot 6B) : toute autre caméra du niveau du corps, d'une station ou d'un vaisseau, ouverte
 *       aussi debout ({@link Origin#NONE}), si une antenne active de sa construction couvre le corps (mesure depuis le corps, sans
 *       relais : {@link AntennaLink}) ; règle complète et ordre des refus : {@link CameraLinkRules}. Pendant la vue, le corps est
 *       immobile (actions refusées, {@code RemoteBodyGuard}), le pilotage suspendu ({@code ShipServerHandlers} : entrée à zéro), les
 *       chunks regardés chargés sans simulation ({@link CameraViewTicket}) ; elle finit au corps blessé, à la perte de liaison, de la
 *       caméra, des droits ou de l'origine.</li>
 * </ul>
 * <ul>
 *   <li>ENTER, NEXT, PREV, EXIT ({@code CameraViewRequestPayload}) : ENTER ouvre la caméra désignée (locale si elle est dans la
 *       construction d'origine, liée sinon) ; NEXT et PREV parcourent la liste du joueur ({@link CameraDirectory} : locales d'abord,
 *       puis les constructions liées de la plus proche à la plus lointaine) ; sans vue, NEXT ouvre la première, PREV la dernière ;
 *       après la dernière (avant la première), retour à la vue normale ({@link CameraViewEnd#CYCLED}). Une seconde au moins entre deux
 *       passages d'une construction liée à une autre ({@link CameraLinkRules#SWITCH_PAUSE_TICKS}).</li>
 *   <li>Suivi des chunks et des entités : une ancre {@link ViewAnchor.Kind#LOCAL_CAMERA} ou {@link ViewAnchor.Kind#LINKED_CAMERA}
 *       ({@link RemoteView}), même sur la construction du joueur : la position d'écoute et les envois filtrés suivent la caméra.
 *       Ouverte seulement si la vue lointaine est permise ({@code remote.far_view}), comme celle du drone.</li>
 *   <li>Contrôles : poste ou session d'origine et caméra à chaque tick (fins {@link CameraViewEnd#ORIGIN_LOST},
 *       {@link CameraViewEnd#CAMERA_LOST}, {@link CameraViewEnd#CAMERA_OFF}) ; droits, liaison et état envoyé
 *       ({@link CameraViewPayload.Kind#UPDATE} : charge, cible, liaison) toutes les {@value #CHECK_TICKS} ticks (droits d'une vue liée
 *       relus toutes les {@value #LINK_RIGHTS_TICKS} ticks).</li>
 *   <li>LOCK : balayage de la caméra ouverte sur min(charge, {@value TargetLock#MAX_DISTANCE} m) ({@link CameraScan#scan}) ; un
 *       vaisseau ou un bloc touché donne un {@link TargetLock}, noté sur la caméra et copié dans les commandes à distance que le joueur
 *       peut commander de sa construction et, pour une vue liée, de la construction d'origine (poste ou drone),
 *       {@value #MAX_LOCK_CONTROLS} au plus en tout, les plus proches de la caméra d'abord.</li>
 * </ul>
 * Coût nul sans vue ({@link #isActive}). Thread du serveur.
 */
public final class CameraViews {
	/** Intervalle des contrôles de droits et de l'envoi de l'état (ticks). */
	public static final int CHECK_TICKS = 10;
	/** Commandes à distance au plus qui reçoivent un verrou. */
	public static final int MAX_LOCK_CONTROLS = 64;
	/** Durée de validité des droits relus d'une vue liée (ticks, complément D13 §3). */
	public static final int LINK_RIGHTS_TICKS = 40;

	/** Genre de vue, octet du réseau : ne pas changer l'ordre. */
	public enum Type {
		/** Caméra de la construction du poste ou du drone. */
		LOCAL,
		/** Caméra d'une autre construction, liée par antenne (lot 6B). */
		LINKED;

		public int code() {
			return ordinal();
		}

		ViewAnchor.Kind anchor() {
			return this == LOCAL ? ViewAnchor.Kind.LOCAL_CAMERA : ViewAnchor.Kind.LINKED_CAMERA;
		}
	}

	/** D'où la vue est ouverte, octet du réseau : ne pas changer l'ordre. */
	public enum Origin {
		/** Debout (vue liée seulement, lot 6B). */
		NONE,
		/** Poste où le corps est assis. */
		SEAT,
		/** Commande à distance d'un drone (session). */
		REMOTE;

		public int code() {
			return ordinal();
		}
	}

	/** Refus d'ouvrir une vue ou de verrouiller, avec son message. */
	public enum Refusal {
		/** Ni assis à un poste ni en session distante. */
		NO_ORIGIN,
		/** Caméra introuvable, ou hors de la construction du poste ou du drone. */
		NOT_FOUND,
		/** Caméra éteinte, non alimentée ou endommagée. */
		OFF,
		/** Pas le droit de commander cette caméra. */
		NO_RIGHTS,
		/** Aucune caméra utilisable dans la construction. */
		NO_CAMERA,
		/** Verrouiller sans vue ouverte. */
		NO_VIEW,
		/** Lot 6B : vues liées coupées par le serveur ({@code cameras.linked_view_radius = 0}). */
		LINK_DISABLED,
		/** Lot 6B : protection active, caméra sans propriétaire (Q3). */
		OWNERLESS,
		/** Lot 6B : aucune antenne active de la construction de la caméra ne couvre le corps. */
		NO_LINK,
		/** Lot 6B : vue lointaine coupée ({@code remote.far_view = 0}) et caméra hors de la vue du corps. */
		OUT_OF_VIEW,
		/** Lot 6B : passage d'une construction liée à une autre moins d'une seconde après le précédent. */
		SWITCH_WAIT;

		public String messageKey() {
			return "message.spacecraft.camera.view." + name().toLowerCase(Locale.ROOT);
		}
	}

	/** Issue d'une demande : vue ouverte ou changée, fermée, ou refus (annoncé dans le chat). */
	public record Outcome(boolean act, @Nullable Refusal refusal) {
		static final Outcome DONE = new Outcome(true, null);

		static Outcome refused(Refusal refusal) {
			return new Outcome(false, refusal);
		}
	}

	/** Issue d'un verrouillage : balayage fait ({@code act}), verrou pris (null : rien à verrouiller), commandes qui l'ont reçu. */
	public record LockOutcome(boolean act, @Nullable TargetLock lock, int controls) {
	}

	private static final class Open {
		final ServerPlayer player;
		final Origin origin;
		final @Nullable Entity originVehicle;
		final @Nullable BlockPos originSeat;
		CameraRef camera;
		Type type;
		long openedTick;
		int sentCharge = -1;
		CameraViewPayload.Target sentTarget = CameraViewPayload.Target.EMPTY;
		CameraViewPayload.Link sentLink = CameraViewPayload.Link.NONE;
		/** Ticket de chargement d'une vue liée (null : vue locale, ou vue lointaine coupée). */
		@Nullable CameraViewTicket ticket;
		/** Droits d'une vue liée relus au tick {@code rightsAt} (gardés {@value #LINK_RIGHTS_TICKS} ticks). */
		long rightsAt = Long.MIN_VALUE;
		boolean rights;
		/** Antenne qui reliait la vue liée au contrôle du tick {@code coveringAt} (null : aucune), relue par l'état envoyé du même tick. */
		AntennaLink.@Nullable Covering covering;
		long coveringAt = Long.MIN_VALUE;
		/**
		 * Verdict {@link AntennaLink#trusted} de l'antenne {@code trustAntenna}, relu au tick {@code trustAt} et gardé
		 * {@value #LINK_RIGHTS_TICKS} ticks comme les droits (revue du lot 7, I-c : l'équipage n'est plus jugé à chaque contrôle).
		 */
		@Nullable TransmitterBlockEntity trustAntenna;
		long trustAt = Long.MIN_VALUE;
		/**
		 * Table des liens du niveau et grille de la caméra lors de la dernière relecture entière de la construction (revue du lot 7,
		 * I-b) : tant que ni l'une ni l'autre ne change, l'antenne trouvée reste membre de la construction, à un pas ou plus.
		 */
		@Nullable GridLinkTable linksTable;
		@Nullable GridContext linksCamera;
		boolean trust;
		/**
		 * Émetteurs de la station regardée (clés GPS, {@code GpsService} ; revue du lot 7 : plus refaits à chaque envoi des marqueurs),
		 * pour la grille {@code viewedGrid} dans l'état {@code viewedStamp}.
		 */
		@Nullable BlockGrid viewedGrid;
		long viewedStamp;
		@Nullable Set<GpsEntry.Key> viewedKeys;
		/** Vaisseau porteur de la caméra regardée, retenu à l'ouverture puis à chaque résolution par l'UUID (null : caméra du monde). */
		@Nullable ShipEntity ship;
		/** Caméra regardée, retenue tant qu'elle n'est pas retirée (null : à relire par sa désignation). */
		@Nullable CameraBlockEntity resolved;

		Open(ServerPlayer player, @Nullable SeatSession session, CameraRef camera, Type type, long tick) {
			this.player = player;
			this.origin = session == null ? Origin.NONE : session.remote() ? Origin.REMOTE : Origin.SEAT;
			this.originVehicle = session == null ? null : session.vehicle();
			this.originSeat = session == null ? null : session.seat();
			this.camera = camera;
			this.type = type;
			this.openedTick = tick;
		}

		/** Même origine : même poste ou même session ; debout, toujours debout. */
		boolean sameOrigin(@Nullable SeatSession session) {
			if (origin == Origin.NONE) {
				return session == null;
			}
			return session != null && session.remote() == (origin == Origin.REMOTE) && session.vehicle() == originVehicle
				&& session.seat().equals(originSeat);
		}
	}

	private static final Map<UUID, Open> OPEN = new HashMap<>();

	/**
	 * Dernière vue liée du joueur (revue du lot 6B, I-2) : sa caméra, et le tick du dernier passage d'une construction liée à une autre ou
	 * de la dernière fermeture d'une vue liée. Gardée hors de la vue ouverte : EXIT puis ENTER vers une autre construction attend la même
	 * pause ({@link CameraLinkRules#switchAllowed}) qu'un passage direct, sans quoi la paire ferait une pompe à chargement de chunks.
	 */
	private record LastLink(CameraRef camera, long tick) {
	}

	private static final Map<UUID, LastLink> LAST_LINK = new HashMap<>();
	/** Vues liées ouvertes (garde bon marché du corps immobile et du pilotage suspendu). */
	private static int linked;

	/** Coût des vues liées d'un tick (lot 6B) : tick du serveur, durée totale (ns), vues liées tenues. */
	public record LinkedCost(long tick, long nanos, int views) {
	}

	private static LinkedCost lastLinkedCost = new LinkedCost(-1L, 0L, 0);
	/** Relectures entières de la construction par le contrôle d'une vue liée ouverte (pour les GameTests, revue du lot 7, I-b). */
	private static long constructionReads;

	private CameraViews() {
	}

	public static void initialize() {
		ServerTickEvents.END_SERVER_TICK.register(CameraViews::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			end(handler.player, CameraViewEnd.DISCONNECTED);
			LAST_LINK.remove(handler.player.getUUID());
		});
		// Joueur retiré de la liste sans déconnexion du réseau (tests, transferts) : même fin.
		ServerPlayerEvents.LEAVE.register(player -> {
			end(player, CameraViewEnd.DISCONNECTED);
			LAST_LINK.remove(player.getUUID());
		});
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> end(player,
			CameraViewEnd.DIMENSION_CHANGED));
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (!OPEN.isEmpty() && entity instanceof ServerPlayer player) {
				end(player, CameraViewEnd.DEATH);
			}
		});
		// Corps blessé pendant une vue liée (lot 6B, comme une session distante) ; un coup paré au bouclier ne blesse pas.
		ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamage, damageTaken, blocked) -> {
			if (linked > 0 && entity instanceof ServerPlayer player && damageTaken > 0.0F && typeOf(player) == Type.LINKED) {
				end(player, player.isDeadOrDying() ? CameraViewEnd.DEATH : CameraViewEnd.BODY_HURT);
			}
		});
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			for (Open open : List.copyOf(OPEN.values())) {
				end(open.player, CameraViewEnd.SERVER_STOPPING);
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			OPEN.clear();
			linked = 0;
			lastLinkedCost = new LinkedCost(-1L, 0L, 0);
		});
	}

	// --- Requêtes ----------------------------------------------------------------------------------------------

	/**
	 * Dernier tick où des vues liées ont été tenues (ticket, contrôle périodique, état envoyé) : durée totale et nombre de vues
	 * (tests de coût ; rien n'est mesuré sans vue liée).
	 */
	public static LinkedCost lastLinkedCost() {
		return lastLinkedCost;
	}

	/**
	 * Nombre de relectures entières de la construction faites par les contrôles des vues liées ouvertes depuis le démarrage : une à la
	 * première vérification de chaque vue, puis seulement quand l'antenne qui reliait ne relie plus ou qu'un lien du niveau a changé.
	 */
	public static long constructionReads() {
		return constructionReads;
	}

	/** Y a-t-il au moins une vue de caméra (garde des chemins chauds) ? */
	public static boolean isActive() {
		return !OPEN.isEmpty();
	}

	/** Le joueur regarde-t-il par une caméra ? */
	public static boolean isViewing(ServerPlayer player) {
		return !OPEN.isEmpty() && OPEN.containsKey(player.getUUID());
	}

	/** Caméra ouverte par le joueur, ou null. */
	public static @Nullable CameraRef cameraOf(ServerPlayer player) {
		Open open = OPEN.isEmpty() ? null : OPEN.get(player.getUUID());
		return open == null ? null : open.camera;
	}

	/** Origine de la vue du joueur ({@link Origin#NONE} sans vue ou debout). */
	public static Origin originOf(ServerPlayer player) {
		Open open = OPEN.isEmpty() ? null : OPEN.get(player.getUUID());
		return open == null ? Origin.NONE : open.origin;
	}

	/** Genre de la vue du joueur, ou null sans vue. */
	public static @Nullable Type typeOf(ServerPlayer player) {
		Open open = OPEN.isEmpty() ? null : OPEN.get(player.getUUID());
		return open == null ? null : open.type;
	}

	/** Y a-t-il au moins une vue liée (garde des chemins chauds : corps immobile, pilotage suspendu, cache des antennes) ? */
	public static boolean hasLinkedViews() {
		return linked > 0;
	}

	/**
	 * Le joueur regarde-t-il par une caméra liée (lot 6B) ? Son corps est alors immobile ({@code RemoteBodyGuard}) et son pilotage
	 * suspendu ({@code ShipServerHandlers}). Une lecture sans vue liée.
	 */
	public static boolean isLinked(ServerPlayer player) {
		return linked > 0 && typeOf(player) == Type.LINKED;
	}

	/** Caméra d'une vue liée ouverte par le joueur, résolue (marqueurs GPS de la grille regardée cachés, revue du lot 6B, I-8), ou null. */
	public static @Nullable CameraBlockEntity linkedCamera(ServerPlayer player) {
		Open open = OPEN.isEmpty() ? null : OPEN.get(player.getUUID());
		return open == null || open.type != Type.LINKED ? null : resolve(open, player.level());
	}

	/**
	 * Clés GPS des émetteurs de la grille de station {@code grid} regardée par la vue liée du joueur, gardées avec la vue (revue du lot 7)
	 * et refaites par {@code build} quand la grille ou son empreinte ({@link GridIndexes#stamp}) changent ; null sans vue liée.
	 */
	public static @Nullable Set<GpsEntry.Key> viewedTransmitters(ServerPlayer player, BlockGrid grid, Supplier<Set<GpsEntry.Key>> build) {
		Open open = OPEN.isEmpty() ? null : OPEN.get(player.getUUID());
		if (open == null || open.type != Type.LINKED) {
			return null;
		}
		long stamp = GridIndexes.stamp(grid);
		if (open.viewedKeys == null || open.viewedGrid != grid || open.viewedStamp != stamp) {
			open.viewedGrid = grid;
			open.viewedStamp = stamp;
			open.viewedKeys = build.get();
		}
		return open.viewedKeys;
	}

	/** Ticket de chargement de la vue liée du joueur, ou null (tests). */
	public static @Nullable CameraViewTicket ticketOf(ServerPlayer player) {
		Open open = OPEN.isEmpty() ? null : OPEN.get(player.getUUID());
		return open == null ? null : open.ticket;
	}

	/** Désignation réseau d'une caméra : son vaisseau et sa position locale, ou sa dimension et sa position monde. */
	public static CameraRef refOf(CameraBlockEntity camera) {
		GridContext context = camera.gridContext();
		if (context != null && context.ship().orElse(null) instanceof ShipEntity ship) {
			return new CameraRef.Ship(ship.getUUID(), camera.gridPos());
		}
		return new CameraRef.World(camera.getLevel() == null ? net.minecraft.world.level.Level.OVERWORLD : camera.getLevel().dimension(),
			camera.gridPos());
	}

	/** Caméra désignée par {@code ref} dans le niveau {@code level}, ou null (autre dimension, vaisseau absent, autre bloc). */
	public static @Nullable CameraBlockEntity resolve(ServerLevel level, CameraRef ref) {
		return switch (ref) {
			case CameraRef.World world -> {
				if (!world.dimension().equals(level.dimension()) || !level.isLoaded(world.pos())) {
					yield null;
				}
				yield StaticGridManager.get(level).contextAt(world.pos()).getBlockEntity(world.pos()) instanceof CameraBlockEntity camera
					&& !camera.isRemoved() ? camera : null;
			}
			case CameraRef.Ship ship -> {
				if (!(level.getEntity(ship.ship()) instanceof ShipEntity found) || found.isRemoved()) {
					yield null;
				}
				GridContext context = found.gridContext();
				yield context != null && context.getBlockEntity(ship.pos()) instanceof CameraBlockEntity camera && !camera.isRemoved() ? camera
					: null;
			}
		};
	}

	/**
	 * Caméra de la vue ouverte, relue à chaque tick. La caméra retenue sert tant qu'elle n'est pas retirée (bloc cassé ou remplacé, chunk
	 * ou vaisseau déchargé) et, à bord, tant qu'elle est sur le vaisseau retenu : sans relecture du monde à chaque tick (revue du lot 6B,
	 * I-4). Sur un vaisseau, l'entité retenue sert tant qu'elle n'est pas retirée (déchargée, changée de dimension, détruite) : un
	 * vaisseau qui entre dans un chunk dont les entités ne sont pas encore visibles manque à {@code level.getEntity} pendant un tick, et
	 * la vue se fermait sur « caméra perdue ».
	 */
	private static @Nullable CameraBlockEntity resolve(Open open, ServerLevel level) {
		CameraBlockEntity known = open.resolved;
		if (known != null && !known.isRemoved() && known.getLevel() == level && (!(open.camera instanceof CameraRef.Ship)
			|| open.ship != null && !open.ship.isRemoved() && known.gridContext() == open.ship.gridContext())) {
			return known;
		}
		CameraBlockEntity found;
		if (open.camera instanceof CameraRef.Ship ref) {
			ShipEntity ship = open.ship;
			if (ship == null || ship.isRemoved() || ship.level() != level) {
				ship = level.getEntity(ref.ship()) instanceof ShipEntity entity && !entity.isRemoved() ? entity : null;
				open.ship = ship;
			}
			GridContext context = ship == null ? null : ship.gridContext();
			found = context != null && context.getBlockEntity(ref.pos()) instanceof CameraBlockEntity camera && !camera.isRemoved() ? camera
				: null;
		} else {
			found = resolve(level, open.camera);
		}
		open.resolved = found;
		return found;
	}

	/** La caméra sert-elle : bloc en place, opérationnel, allumé et alimenté ? */
	public static boolean usable(CameraBlockEntity camera) {
		return !camera.isRemoved() && CameraBlock.isOperational(camera.getBlockState()) && camera.isEnabled() && camera.isPowered();
	}

	/**
	 * La caméra sert-elle pour une vue liée (lot 6B) ? Comme {@link #usable} ; sur un vaisseau chargé sans simulation (figé, son
	 * réseau n'est plus résolu), son dernier état d'alimentation ({@link CameraBlockEntity#wasPowered}). Sur une station figée, c'est
	 * déjà ce que lit {@link CameraBlockEntity#isPowered} (revue du lot 6B, BL-1).
	 */
	public static boolean linkWorking(CameraBlockEntity camera) {
		if (camera.isRemoved() || !CameraBlock.isOperational(camera.getBlockState()) || !camera.isEnabled()) {
			return false;
		}
		GridContext context = camera.gridContext();
		if (context != null && context.ship().orElse(null) instanceof ShipEntity ship && !RemotePreload.simulated(ship)) {
			return camera.wasPowered();
		}
		return camera.isPowered();
	}

	/**
	 * Caméras de la construction de {@code session} que le joueur peut commander ({@link TargetRights#allows}) et qui servent
	 * ({@link #usable}), triées par nom puis par position (grille puis case).
	 */
	public static List<CameraBlockEntity> cameras(ServerPlayer player, SeatSession session) {
		List<CameraBlockEntity> found = new ArrayList<>();
		if (!(player.level() instanceof ServerLevel level)) {
			return found;
		}
		TargetRights rights = new TargetRights(new Agent.PlayerAgent(player), level);
		for (GridContext member : ConstructResolver.contexts(session.context())) {
			for (SEBlockEntity blockEntity : member.grid().blockEntities()) {
				if (blockEntity instanceof CameraBlockEntity camera && usable(camera) && rights.allows(member, camera)) {
					found.add(camera);
				}
			}
		}
		found.sort(ORDER);
		return found;
	}

	/** Ordre de parcours : nom affiché, puis position (x, y, z de la case), puis vaisseau (UUID) pour départager deux grilles. */
	private static final Comparator<CameraBlockEntity> ORDER = Comparator
		.comparing((CameraBlockEntity camera) -> camera.terminalName().getString(), String.CASE_INSENSITIVE_ORDER)
		.thenComparingInt(camera -> camera.gridPos().getX())
		.thenComparingInt(camera -> camera.gridPos().getY())
		.thenComparingInt(camera -> camera.gridPos().getZ())
		.thenComparing(camera -> refOf(camera).toString());

	// --- Ouverture, parcours, sortie -----------------------------------------------------------------------------

	/**
	 * ENTER : ouvre la vue de la caméra {@code ref} (remplace une vue ouverte) : locale si elle est dans la construction du poste ou du
	 * drone, liée par antenne sinon (lot 6B, {@link CameraLinkRules}). Refus annoncé.
	 */
	public static Outcome enter(ServerPlayer player, CameraRef ref) {
		SeatSession session = SeatSession.of(player);
		ServerLevel level = player.level();
		CameraBlockEntity camera = resolve(level, ref);
		GridContext context = camera == null ? null : camera.gridContext();
		if (session != null && camera != null && context != null && inConstruction(session.context(), context)) {
			// Droits avant tout état (revue du lot 6, M-2) : sans droit, rien n'apprend si la caméra sert.
			if (!new TargetRights(new Agent.PlayerAgent(player), level).allows(context, camera)) {
				return refuse(player, Refusal.NO_RIGHTS);
			}
			if (!usable(camera)) {
				return refuse(player, Refusal.OFF);
			}
			open(player, session, camera, Type.LOCAL, null);
			return Outcome.DONE;
		}
		CameraLinkRules.Facts facts = linkFacts(player, level, camera, context, null);
		Refusal refusal = CameraLinkRules.refuse(facts);
		if (refusal != null) {
			return refuse(player, refusal);
		}
		// Pause entre deux constructions liées, vue ouverte ou fermée depuis peu (revue du lot 6B, I-2 : EXIT puis ENTER compris).
		LastLink last = LAST_LINK.get(player.getUUID());
		if (last != null && !CameraLinkRules.switchAllowed(last.tick(), level.getGameTime()) && !sameConstruction(level, last.camera(), context)) {
			return refuse(player, Refusal.SWITCH_WAIT);
		}
		open(player, session, camera, Type.LINKED, context);
		return Outcome.DONE;
	}

	/**
	 * Faits de la vue liée de {@code camera} pour le joueur (null : introuvable), examinés dans l'ordre de {@link CameraLinkRules} et
	 * seulement jusqu'au premier qui manque (les suivants sont posés vrais : le refus ne dépend pas d'eux, et rien n'est sondé sans droit).
	 * {@code open} : vue ouverte dont les droits relus sont gardés {@value #LINK_RIGHTS_TICKS} ticks (contrôle périodique), ou null :
	 * droits relus.
	 */
	private static CameraLinkRules.Facts linkFacts(ServerPlayer player, ServerLevel level, @Nullable CameraBlockEntity camera,
		@Nullable GridContext context, @Nullable Open open) {
		if (!CameraSettings.linkedViews()) {
			return new CameraLinkRules.Facts(false, true, true, false, true, true, true, true);
		}
		if (camera == null || context == null) {
			return new CameraLinkRules.Facts(true, false, true, false, true, true, true, true);
		}
		boolean rights;
		long now = level.getGameTime();
		if (open != null && open.rightsAt != Long.MIN_VALUE && now >= open.rightsAt && now - open.rightsAt < LINK_RIGHTS_TICKS) {
			rights = open.rights;
		} else {
			rights = new TargetRights(new Agent.PlayerAgent(player), level).allows(context, camera);
			if (open != null) {
				open.rightsAt = now;
				open.rights = rights;
			}
		}
		if (!rights) {
			// Revue du lot 6B, M-a : à l'ouverture, hors de l'équipage, « sans droit » et « introuvable » donnent le même refus (rien à
			// sonder). Une vue ouverte dont les droits se perdent finit, elle, sur « droits perdus » : le joueur la voyait.
			return open == null && !crewCamera(player, level, context, camera)
				? new CameraLinkRules.Facts(true, false, true, false, true, true, true, true)
				: new CameraLinkRules.Facts(true, true, false, false, true, true, true, true);
		}
		boolean protection = ShipOwnership.protectionActive(level.getServer());
		boolean owned = GridOwners.ownerOf(context, camera) != null;
		if (protection && !owned) {
			return new CameraLinkRules.Facts(true, true, true, true, false, true, true, true);
		}
		// Contrôle d'une vue ouverte : l'antenne qui reliait d'abord ; toute la construction si elle ne relie plus.
		// Seules les antennes de l'équipage du joueur relient (revue du lot 6B, I-6).
		boolean kept = false;
		if (open != null && open.covering != null) {
			// Liens du niveau inchangés depuis la dernière relecture entière (même table, même grille de caméra) : l'antenne est
			// toujours membre de la construction, à un pas ou plus (revue du lot 7, I-b) ; sinon, un pas au plus (linkedDirectly).
			// Vrai tant que la table des liens est la seule extension des constructions (ConstructResolver#connectorLinks).
			GridLinkTable links = open.linksTable == null ? null : GridLinkTable.of(level);
			kept = links != null && links == open.linksTable && open.linksCamera == context ? AntennaLink.stillActive(open.covering)
				: AntennaLink.linksStill(open.covering, context);
		}
		AntennaLink.Covering covering = kept && trusts(open, player, now) ? AntennaLink.remeasure(open.covering, player.position()) : null;
		if (covering == null) {
			if (open != null) {
				constructionReads++;
			}
			covering = AntennaLink.covering(ConstructResolver.contexts(context), player.position(), player);
			if (open != null) {
				open.linksTable = covering == null ? null : GridLinkTable.of(level);
				open.linksCamera = covering == null ? null : context;
				if (covering != null) {
					// Antenne jugée de l'équipage à l'instant par la relecture entière.
					open.trustAntenna = covering.antenna();
					open.trustAt = now;
					open.trust = true;
				}
			}
		}
		if (open != null) {
			// Gardée pour l'état envoyé juste après (liaison montrée) : une seule mesure par contrôle.
			open.covering = covering;
			open.coveringAt = now;
		}
		if (covering == null) {
			return new CameraLinkRules.Facts(true, true, true, protection, owned, false, true, true);
		}
		Vec3 eye = camera.eyeWorld();
		boolean reachable = RemoteSettings.farView() || eye != null && RemoteView.withinBodyView(player, eye);
		return new CameraLinkRules.Facts(true, true, true, protection, owned, true, reachable, linkWorking(camera));
	}

	/**
	 * L'antenne qui reliait la vue ouverte {@code open} peut-elle encore relier le joueur ({@link AntennaLink#trusted}) ? Verdict gardé
	 * {@value #LINK_RIGHTS_TICKS} ticks pour la même antenne, comme les droits (revue du lot 7, I-c).
	 */
	private static boolean trusts(Open open, ServerPlayer player, long now) {
		AntennaLink.Covering previous = open.covering;
		if (open.trustAntenna == previous.antenna() && open.trustAt != Long.MIN_VALUE && now >= open.trustAt
			&& now - open.trustAt < LINK_RIGHTS_TICKS) {
			return open.trust;
		}
		boolean trust = AntennaLink.trusted(player, previous.context(), previous.antenna());
		open.trustAntenna = previous.antenna();
		open.trustAt = now;
		open.trust = trust;
		return trust;
	}

	/** La caméra est-elle de l'équipage du joueur (propriétaire effectif : vaisseau, ou poseur sur une station) ? */
	private static boolean crewCamera(ServerPlayer player, ServerLevel level, GridContext context, CameraBlockEntity camera) {
		return Crew.isCrew(player, GridOwners.ownerOf(context, camera), GridOwners.ownerNameOf(context, camera), level);
	}

	/** La caméra {@code current} (ouverte) est-elle de la même construction que la grille {@code next} ? */
	private static boolean sameConstruction(ServerLevel level, CameraRef current, GridContext next) {
		CameraBlockEntity camera = resolve(level, current);
		GridContext context = camera == null ? null : camera.gridContext();
		return context != null && inConstruction(context, next);
	}

	/**
	 * NEXT ({@code step} = 1) ou PREV (−1) : caméra suivante ou précédente de la dernière liste envoyée au joueur depuis la même origine
	 * ({@link CameraDirectory#lastListed} : locales, puis liées), sans la refaire (revue du lot 6B, I-1 : le débit de la liste ne se
	 * contourne pas) ; sans liste, les caméras de la construction courante (poste ou drone). Sans vue, la première ou la dernière ;
	 * au-delà des bouts, retour à la vue normale. Chaque caméra est revérifiée à l'ouverture ({@link #enter}). Refus annoncé.
	 */
	public static Outcome cycle(ServerPlayer player, int step) {
		SeatSession session = SeatSession.of(player);
		Open open = OPEN.get(player.getUUID());
		if (open != null && !open.sameOrigin(session)) {
			end(player, CameraViewEnd.ORIGIN_LOST);
			open = null;
		}
		List<CameraRef> cameras = CameraDirectory.lastListed(player, session);
		if (cameras == null) {
			cameras = new ArrayList<>();
			if (session != null) {
				for (CameraBlockEntity camera : cameras(player, session)) {
					cameras.add(refOf(camera));
				}
			}
		}
		if (cameras.isEmpty()) {
			if (open != null) {
				end(player, CameraViewEnd.CAMERA_OFF);
			}
			// Debout sans caméra liée à portée : ni poste, ni session, ni liaison.
			return refuse(player, session == null ? Refusal.NO_ORIGIN : Refusal.NO_CAMERA);
		}
		int index;
		if (open == null) {
			index = step >= 0 ? 0 : cameras.size() - 1;
		} else {
			int current = cameras.indexOf(open.camera);
			index = current < 0 ? (step >= 0 ? 0 : cameras.size() - 1) : current + (step >= 0 ? 1 : -1);
			if (index < 0 || index >= cameras.size()) {
				end(player, CameraViewEnd.CYCLED);
				return Outcome.DONE;
			}
		}
		return enter(player, cameras.get(index));
	}

	/** EXIT : retour à la vue normale ; faux sans vue. */
	public static boolean exit(ServerPlayer player) {
		return end(player, CameraViewEnd.EXITED);
	}

	/**
	 * Fin de la vue du joueur pour la raison {@code reason} : ancre fermée (suivi rendu au drone ou au corps), fin envoyée au client
	 * (sauf joueur parti), annoncée si elle doit l'être. Faux sans vue.
	 */
	public static boolean end(ServerPlayer player, CameraViewEnd reason) {
		Open open = OPEN.isEmpty() ? null : OPEN.remove(player.getUUID());
		if (open == null) {
			return false;
		}
		if (open.type == Type.LINKED) {
			linked--;
			// Fermeture notée : rouvrir vers une autre construction attend la pause (revue du lot 6B, I-2).
			LAST_LINK.put(player.getUUID(), new LastLink(open.camera, player.level().getGameTime()));
		}
		releaseTicket(open);
		boolean online = reason != CameraViewEnd.DISCONNECTED && reason != CameraViewEnd.SERVER_STOPPING && !player.hasDisconnected()
			&& player.connection != null;
		RemoteView.close(player, open.type.anchor(), online);
		if (online && open.type == Type.LINKED && !RemoteView.hasView(player) && player.isAlive() && player.getVehicle() == null
			&& ServerShipAttachments.shipOf(player) == null) {
			// Retour au corps debout (complément D13 §3) : client resynchronisé à sa position et à son regard sur le serveur, comme à la
			// fin d'une session distante. Pas pour un corps assis ou attaché : sa position suit sa monture ou sa coque.
			player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
		}
		if (online) {
			send(player, CameraViewPayload.end(open.camera, reason));
			if (reason.announced()) {
				RemoteMessages.tell(player, Component.translatable(reason.messageKey()));
			}
		}
		SpaceCraft.LOGGER.debug("Caméra : fin de la vue de {} ({})", player.getScoreboardName(), reason);
		return true;
	}

	/**
	 * Le poste ou la session d'origine du joueur prend fin ({@code RemoteSessions}, avant de fermer l'ancre du drone) : sa vue de
	 * caméra ouverte depuis la session finit avec elle.
	 */
	public static void onRemoteSessionEnded(ServerPlayer player, boolean online) {
		if (!OPEN.isEmpty() && originOf(player) == Origin.REMOTE) {
			end(player, online ? CameraViewEnd.ORIGIN_LOST : CameraViewEnd.DISCONNECTED);
		}
	}

	/**
	 * Ouvre (ou change) la vue du joueur sur {@code camera}, du genre {@code type} ; {@code context} : grille de la caméra d'une vue
	 * liée (passage d'une construction à une autre noté).
	 */
	private static void open(ServerPlayer player, @Nullable SeatSession session, CameraBlockEntity camera, Type type,
		@Nullable GridContext context) {
		ServerLevel level = player.level();
		long tick = level.getGameTime();
		CameraRef ref = refOf(camera);
		Open open = OPEN.get(player.getUUID());
		if (open != null && !open.sameOrigin(session)) {
			end(player, CameraViewEnd.ORIGIN_LOST);
			open = null;
		}
		boolean switched = type == Type.LINKED && (open == null || open.type != Type.LINKED || context == null
			|| !sameConstruction(level, open.camera, context));
		if (open == null) {
			open = new Open(player, session, ref, type, tick);
			OPEN.put(player.getUUID(), open);
			if (type == Type.LINKED) {
				linked++;
			}
		} else {
			if (open.type != type) {
				// Locale vers liée (ou l'inverse) : l'ancre de l'autre genre est fermée, le suivi recentré par la nouvelle (ou au corps).
				RemoteView.close(player, open.type.anchor(), !RemoteSettings.farView());
				linked += type == Type.LINKED ? 1 : -1;
				open.type = type;
			}
			open.camera = ref;
			open.openedTick = tick;
			open.sentLink = CameraViewPayload.Link.NONE;
			open.coveringAt = Long.MIN_VALUE;
			open.trustAt = Long.MIN_VALUE;
			open.linksTable = null;
			open.linksCamera = null;
		}
		if (type == Type.LINKED) {
			LastLink last = LAST_LINK.get(player.getUUID());
			LAST_LINK.put(player.getUUID(), new LastLink(ref, switched || last == null ? tick : last.tick()));
		}
		open.rightsAt = type == Type.LINKED ? tick : Long.MIN_VALUE;
		open.rights = true;
		GridContext grid = camera.gridContext();
		ShipEntity ship = grid != null && grid.ship().orElse(null) instanceof ShipEntity found ? found : null;
		// Retenus dès l'ouverture : la vue relit sa caméra par eux (resolve(Open, ServerLevel)), sa désignation seulement s'ils sont retirés.
		open.ship = ship;
		open.resolved = camera;
		CameraViewTicket previous = open.ticket;
		open.ticket = null;
		if (RemoteSettings.farView()) {
			if (type == Type.LINKED) {
				// Chunks regardés chargés sans simulation, avant l'ancre (son recentrage les trouve déjà demandés).
				Vec3 eye = camera.eyeWorld();
				open.ticket = eye == null ? null : CameraViewTicket.acquire(level, eye);
			}
			// Œil dans le repère de la grille : local à bord, monde pour une base (repère identité).
			RemoteView.open(player, new ViewAnchor.Camera(type.anchor(), level, ship, camera.gridPos(), camera.eyeLocal()));
		}
		if (previous != null) {
			// Rendu après le nouveau : deux caméras du même chunk ne lâchent pas leurs chunks entre les deux.
			previous.release();
		}
		sendState(open, camera, true);
	}

	private static void releaseTicket(Open open) {
		if (open.ticket != null) {
			open.ticket.release();
			open.ticket = null;
		}
	}

	/**
	 * Ticket de la vue liée renouvelé toutes les {@value CameraViewTicket#REFRESH_TICKS} ticks, et déplacé si l'œil a changé de chunk
	 * (vaisseau en mouvement).
	 */
	private static void keepTicket(Open open, CameraBlockEntity camera, ServerLevel level) {
		CameraViewTicket ticket = open.ticket;
		if (ticket == null || Math.floorMod(level.getGameTime() - open.openedTick, CameraViewTicket.REFRESH_TICKS) != 0) {
			return;
		}
		Vec3 eye = camera.eyeWorld();
		if (eye == null) {
			return;
		}
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(eye));
		if (chunk.equals(ticket.chunk()) && ticket.level() == level) {
			ticket.refresh();
			return;
		}
		CameraViewTicket moved = CameraViewTicket.acquire(level, eye);
		ticket.release();
		open.ticket = moved;
	}

	/** La construction de {@code origin} contient-elle la grille de {@code camera} ? */
	private static boolean inConstruction(GridContext origin, GridContext camera) {
		for (GridContext member : ConstructResolver.contexts(origin)) {
			if (member.grid() == camera.grid()) {
				return true;
			}
		}
		return false;
	}

	// --- Verrouillage --------------------------------------------------------------------------------------------

	/**
	 * LOCK : balayage de la caméra ouverte sur min(charge, {@value TargetLock#MAX_DISTANCE} m). Un vaisseau ou un bloc touché devient
	 * la cible, notée sur la caméra et copiée dans les commandes à distance de sa construction que le joueur peut commander, au plus
	 * {@value #MAX_LOCK_CONTROLS}, les plus proches de la caméra d'abord. Refus et résultat annoncés.
	 */
	public static LockOutcome lock(ServerPlayer player) {
		Open open = OPEN.isEmpty() ? null : OPEN.get(player.getUUID());
		if (open == null || !(player.level() instanceof ServerLevel level)) {
			refuse(player, Refusal.NO_VIEW);
			return new LockOutcome(false, null, 0);
		}
		CameraBlockEntity camera = resolve(open, level);
		GridContext cameraContext = camera == null ? null : camera.gridContext();
		if (open.type == Type.LINKED) {
			// Vue liée : toute la règle relue, droits compris (M-3), avant le balayage.
			CameraViewEnd lost = CameraLinkRules.endOnCheck(linkFacts(player, level, camera, cameraContext, null));
			if (lost != null) {
				end(player, lost);
				return new LockOutcome(false, null, 0);
			}
		} else if (camera != null && cameraContext != null
			&& !new TargetRights(new Agent.PlayerAgent(player), level).allows(cameraContext, camera)) {
			// Droits relus avant le balayage (revue du lot 6, M-3) : une vue gardée au-delà d'une perte de droits ne balaie plus.
			end(player, CameraViewEnd.RIGHTS_LOST);
			return new LockOutcome(false, null, 0);
		}
		if (camera == null || !usable(camera)) {
			refuse(player, Refusal.OFF);
			return new LockOutcome(false, null, 0);
		}
		CameraScan.Outcome scan = CameraScan.scan(camera, Math.min(camera.scanCharge(), TargetLock.MAX_DISTANCE), player);
		if (!scan.act() || scan.result() == null) {
			RemoteMessages.tell(player, Component.translatable(scan.refusal() == null ? CameraScan.Refusal.OFF.messageKey()
				: scan.refusal().messageKey()));
			return new LockOutcome(false, null, 0);
		}
		long gameTime = level.getGameTime();
		ScanResult result = scan.result();
		TargetLock target = CameraScan.seenTarget(level, result, gameTime);
		if (target == null) {
			RemoteMessages.tell(player, nothingToLock(player, level, result));
			sendState(open, camera, false);
			return new LockOutcome(true, null, 0);
		}
		camera.setLock(target);
		// Vue liée (complément D13 §4) : la construction d'origine (poste ou drone) reçoit aussi la cible ; debout, aucune.
		SeatSession origin = open.type == Type.LINKED ? SeatSession.of(player) : null;
		int controls = copyToControls(new Agent.PlayerAgent(player), level, camera, target, origin == null ? null : origin.context());
		RemoteMessages.tell(player, lockedMessage(player, level, target, result, controls));
		sendState(open, camera, false);
		return new LockOutcome(true, target, controls);
	}

	/**
	 * Verrou pris (LOCK, et action {@code lock} d'un joueur au lot 8) : la cible (« point fixe », ou le vaisseau, nommé seulement s'il est
	 * sans propriétaire ou de l'équipage du joueur), sa distance et les commandes à distance qui l'ont reçue.
	 */
	static Component lockedMessage(ServerPlayer player, ServerLevel level, TargetLock target, ScanResult result, int controls) {
		ShipEntity ship = target.resolveShip(level);
		Component name = ship == null ? Component.translatable("message.spacecraft.camera.lock.point") : shownName(player, level, ship);
		long distance = Math.round(result.distance());
		return controls > 0
			? Component.translatable("message.spacecraft.camera.lock.locked", name, distance, controls)
			: Component.translatable("message.spacecraft.camera.lock.locked_alone", name, distance);
	}

	/**
	 * Rien de verrouillable (revue du lot 6, I-1) : rayon arrêté au bord d'une zone non chargée (à N m), entité vivante touchée (non
	 * verrouillable, à N m), ou rien sur toute la longueur balayée. Un joueur n'est nommé qu'à son équipage, comme un vaisseau
	 * ({@link #shownName}) : sinon « un joueur ».
	 */
	static Component nothingToLock(ServerPlayer player, ServerLevel level, ScanResult result) {
		long distance = Math.round(result.distance());
		if (result.kind() == ScanResult.Kind.PLAYER || result.kind() == ScanResult.Kind.CREATURE) {
			Entity entity = result.target().map(level::getEntity).orElse(null);
			Component name;
			if (result.kind() == ScanResult.Kind.PLAYER
				&& !(entity instanceof Player seen && Crew.isCrew(player, seen.getUUID(), seen.getScoreboardName(), level))) {
				name = Component.translatable("message.spacecraft.camera.lock.player");
			} else {
				name = entity == null ? Component.translatable("message.spacecraft.camera.lock.creature") : entity.getDisplayName();
			}
			return Component.translatable("message.spacecraft.camera.lock.unlockable", name, distance);
		}
		if (result.unloaded()) {
			return Component.translatable("message.spacecraft.camera.lock.unloaded", distance);
		}
		return Component.translatable("message.spacecraft.camera.lock.nothing", Math.round(result.range()));
	}

	/**
	 * Nom montré d'un vaisseau visé (décision de la revue du lot 6) : le sien s'il est sans propriétaire ou de l'équipage du joueur ;
	 * sinon « vaisseau » : on n'apprend pas le nom d'autrui en le visant.
	 */
	static Component shownName(ServerPlayer player, ServerLevel level, ShipEntity ship) {
		return foreign(player, level, ship) ? Component.translatable("message.spacecraft.camera.lock.ship") : ship.getName();
	}

	/** Vaisseau d'un autre équipage que celui du joueur (avec un propriétaire) ? */
	private static boolean foreign(ServerPlayer player, ServerLevel level, ShipEntity ship) {
		return ship.owner() != null && !Crew.isCrew(player, ship.owner(), ship.ownerName(), level);
	}

	/**
	 * Copie {@code target} dans les commandes à distance de la construction de la caméra que l'auteur {@code agent} (joueur, ou bloc
	 * automatique des lots 7 et 8 : revue du lot 6, M-9) peut commander.
	 */
	public static int copyToControls(Agent agent, ServerLevel level, CameraBlockEntity camera, TargetLock target) {
		return copyToControls(agent, level, camera, target, null);
	}

	/**
	 * Comme {@link #copyToControls(Agent, ServerLevel, CameraBlockEntity, TargetLock)}, et aussi dans celles de la construction
	 * d'origine {@code origin} (lot 6B : poste ou drone du joueur qui regarde une caméra liée ; null : aucune) ; au plus
	 * {@value #MAX_LOCK_CONTROLS} en tout, les plus proches de la caméra d'abord. Aucune autre construction n'est touchée.
	 */
	public static int copyToControls(Agent agent, ServerLevel level, CameraBlockEntity camera, TargetLock target, @Nullable GridContext origin) {
		GridContext context = camera.gridContext();
		Vec3 eye = camera.eyeWorld();
		if (context == null || eye == null) {
			return 0;
		}
		TargetRights rights = new TargetRights(agent, level);
		record Candidate(RemoteControlBlockEntity remote, double distanceSqr) {
		}
		List<Candidate> candidates = new ArrayList<>();
		List<GridContext> members = new ArrayList<>(ConstructResolver.contexts(context));
		if (origin != null) {
			for (GridContext member : ConstructResolver.contexts(origin)) {
				if (members.stream().noneMatch(known -> known.grid() == member.grid())) {
					members.add(member);
				}
			}
		}
		for (GridContext member : members) {
			for (SEBlockEntity blockEntity : member.grid().blockEntities()) {
				if (blockEntity instanceof RemoteControlBlockEntity remote && !remote.isRemoved() && rights.allows(member, remote)) {
					candidates.add(new Candidate(remote, member.toWorld(Vec3.atCenterOf(remote.gridPos())).distanceToSqr(eye)));
				}
			}
		}
		candidates.sort(Comparator.comparingDouble(Candidate::distanceSqr));
		int count = Math.min(MAX_LOCK_CONTROLS, candidates.size());
		for (int i = 0; i < count; i++) {
			candidates.get(i).remote().setTargetLock(target);
		}
		return count;
	}

	// --- Tick ----------------------------------------------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		if (OPEN.isEmpty()) {
			return;
		}
		long linkedNanos = 0L;
		int linkedViews = 0;
		for (Open open : List.copyOf(OPEN.values())) {
			if (open.type != Type.LINKED) {
				tickView(open);
				continue;
			}
			// Coût d'une vue liée : tout le passage, origine relue, caméra résolue, ticket et contrôle compris (revue du lot 6B, I-4).
			long started = System.nanoTime();
			tickView(open);
			linkedNanos += System.nanoTime() - started;
			linkedViews++;
		}
		if (linkedViews > 0) {
			lastLinkedCost = new LinkedCost(server.getTickCount(), linkedNanos, linkedViews);
		}
	}

	/** Passage d'un tick sur la vue {@code open} : origine, caméra, puis contrôle de la vue liée ou de la vue locale. */
	private static void tickView(Open open) {
		ServerPlayer player = open.player;
		if (player.isRemoved() && player.hasDisconnected()) {
			end(player, CameraViewEnd.DISCONNECTED);
			return;
		}
		SeatSession session = SeatSession.of(player);
		if (!open.sameOrigin(session)) {
			end(player, CameraViewEnd.ORIGIN_LOST);
			return;
		}
		ServerLevel level = player.level();
		CameraBlockEntity camera = resolve(open, level);
		if (camera == null) {
			end(player, CameraViewEnd.CAMERA_LOST);
			return;
		}
		if (open.type == Type.LINKED) {
			checkLinked(open, camera, level);
			return;
		}
		if (!usable(camera)) {
			end(player, CameraViewEnd.CAMERA_OFF);
			return;
		}
		long gameTime = level.getGameTime();
		if (Math.floorMod(gameTime - open.openedTick, CHECK_TICKS) != 0) {
			return;
		}
		GridContext context = camera.gridContext();
		if (context == null || session == null || !inConstruction(session.context(), context)) {
			end(player, CameraViewEnd.CAMERA_LOST);
			return;
		}
		if (!new TargetRights(new Agent.PlayerAgent(player), level).allows(context, camera)) {
			end(player, CameraViewEnd.RIGHTS_LOST);
			return;
		}
		sendState(open, camera, false);
	}

	/**
	 * Vue liée (lot 6B) : ticket tenu à chaque tick ; toutes les {@value #CHECK_TICKS} ticks, la règle entière
	 * ({@link CameraLinkRules#endOnCheck} : réglage, droits gardés {@value #LINK_RIGHTS_TICKS} ticks, propriétaire, liaison, vue, état),
	 * puis l'état envoyé.
	 */
	private static void checkLinked(Open open, CameraBlockEntity camera, ServerLevel level) {
		keepTicket(open, camera, level);
		if (Math.floorMod(level.getGameTime() - open.openedTick, CHECK_TICKS) != 0) {
			return;
		}
		check(open, camera, level);
	}

	/** Règle entière de la vue liée ({@link CameraLinkRules#endOnCheck}), puis état envoyé ; faux si la vue a pris fin. */
	private static boolean check(Open open, CameraBlockEntity camera, ServerLevel level) {
		CameraViewEnd lost = CameraLinkRules.endOnCheck(linkFacts(open.player, level, camera, camera.gridContext(), open));
		if (lost != null) {
			end(open.player, lost);
			return false;
		}
		sendState(open, camera, false);
		return true;
	}

	/**
	 * Envoie l'état de la vue : début ({@code start}), sinon mise à jour si la charge (au mètre), la cible ou la liaison (au mètre) ont
	 * changé.
	 */
	private static void sendState(Open open, CameraBlockEntity camera, boolean start) {
		ServerPlayer player = open.player;
		ServerLevel level = player.level();
		int charge = (int) Math.floor(camera.scanCharge());
		CameraViewPayload.Target target = shownTarget(player, level, camera.lock(level, level.getGameTime()));
		CameraViewPayload.Link link = open.type == Type.LINKED ? link(open, camera) : CameraViewPayload.Link.NONE;
		if (!start && charge == open.sentCharge && sameShown(target, open.sentTarget) && sameLink(link, open.sentLink)) {
			return;
		}
		open.sentCharge = charge;
		open.sentTarget = target;
		open.sentLink = link;
		GridContext context = camera.gridContext();
		int shipId = context != null && context.ship().orElse(null) instanceof ShipEntity ship ? ship.getId() : -1;
		String name = camera.terminalName().getString();
		int max = (int) CameraSettings.maxScanRange();
		send(player, start
			? CameraViewPayload.start(open.camera, shipId, name, charge, max, open.type.code(), open.origin.code(), target, link)
			: CameraViewPayload.update(open.camera, shipId, name, charge, max, open.type.code(), open.origin.code(), target, link));
	}

	/**
	 * Liaison d'une vue liée : nom de la construction, distance du corps à l'antenne qui le couvre et sa portée ; mesurée par le contrôle
	 * du même tick s'il a eu lieu, sinon relue.
	 */
	private static CameraViewPayload.Link link(Open open, CameraBlockEntity camera) {
		ServerPlayer player = open.player;
		AntennaLink.Covering covering;
		boolean measured = open.coveringAt == player.level().getGameTime();
		if (measured) {
			covering = open.covering;
		} else {
			GridContext context = camera.gridContext();
			covering = context == null ? null : AntennaLink.covering(ConstructResolver.contexts(context), player.position(), player);
		}
		if (covering == null) {
			return CameraViewPayload.Link.NONE;
		}
		// Mesurée par le contrôle du même tick : l'antenne vient d'être jugée de l'équipage (verdict gardé, comme pour la liaison).
		String label = measured && open.trustAntenna == covering.antenna() && open.trustAt != Long.MIN_VALUE
			? CameraDirectory.label(covering, open.trust) : CameraDirectory.label(covering, player);
		return new CameraViewPayload.Link(label, (float) covering.distance(), covering.range());
	}

	/** Même liaison affichée, au mètre près. */
	private static boolean sameLink(CameraViewPayload.Link a, CameraViewPayload.Link b) {
		return a.range() == b.range() && Objects.equals(a.construction(), b.construction()) && Math.round(a.distance()) == Math.round(b.distance());
	}

	/**
	 * Cible affichée d'un verrou valide (null : aucune). Vaisseau d'un autre équipage : sans son nom (le client affiche « Vaisseau » ;
	 * décision de la revue du lot 6). Public pour les GameTests.
	 */
	public static CameraViewPayload.Target shownTarget(ServerPlayer player, ServerLevel level, @Nullable TargetLock lock) {
		if (lock == null) {
			return CameraViewPayload.Target.EMPTY;
		}
		long left = lock.ticksLeft(level.getGameTime());
		if (lock.kind() == TargetLock.Kind.SHIP) {
			ShipEntity ship = lock.resolveShip(level);
			String name = ship == null || foreign(player, level, ship) ? "" : ship.getName().getString();
			return new CameraViewPayload.Target(CameraViewPayload.Target.SHIP, ship == null ? -1 : ship.getId(), lock.position(ship),
				(int) Math.min(Integer.MAX_VALUE, left), name);
		}
		return new CameraViewPayload.Target(CameraViewPayload.Target.POINT, -1, lock.point(), (int) Math.min(Integer.MAX_VALUE, left), "");
	}

	/** Même cible affichée, au mètre et à la seconde près (pas d'envoi pour un vaisseau qui avance de quelques centimètres). */
	private static boolean sameShown(CameraViewPayload.Target a, CameraViewPayload.Target b) {
		return a.kind() == b.kind() && a.shipId() == b.shipId() && a.name().equals(b.name()) && a.ticksLeft() / 20 == b.ticksLeft() / 20
			&& a.point().distanceToSqr(b.point()) < 1.0;
	}

	private static Outcome refuse(ServerPlayer player, Refusal refusal) {
		RemoteMessages.tell(player, Component.translatable(refusal.messageKey()));
		return Outcome.refused(refusal);
	}

	private static void send(ServerPlayer player, CameraViewPayload payload) {
		if (ServerPlayNetworking.canSend(player, CameraViewPayload.TYPE)) {
			ServerPlayNetworking.send(player, payload);
		}
	}
}
