package com.spacecraft.space.earth;

import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.network.ShipSync;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.ShipChunkTicket;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarriedAnchor;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.AsteroidField;
import com.spacecraft.space.orbit.ArrivalFinder;
import com.spacecraft.space.orbit.LevelOccupancyProbe;
import com.spacecraft.space.orbit.OccupancyProbe;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Sortie des entités prises dans la Terre (P6C_DESIGN §A, §I, étape 11 ; revue de P6c), serveur. La Terre n'a pas de blocs :
 * une entité dans son volume déclencherait aussitôt l'entrée vers l'Overworld (vaisseau, joueur) ou y flotterait à jamais,
 * hors d'atteinte (toute autre entité). Les vaisseaux d'un monde existant dont la position tombe dans le cube de la nouvelle
 * Terre (ou un joueur déconnecté là) en sont donc sortis, une seule fois, à leur chargement ; les autres entités le sont par un
 * filet de sécurité.
 *
 * <ul>
 *   <li><b>Zone</b> : la boîte de l'entité (blocs d'un vaisseau, boîte d'un joueur) à moins de
 *       {@link EarthLayout#CLEARANCE_MARGIN} blocs du cube, ou dedans ({@link EarthMapping#clearanceShift}) ; dans la tranche
 *       0 seulement (l'hôte de la Terre, dont le repère est le repère global ; l'End en test, {@code TestHooks}).</li>
 *   <li><b>Vaisseaux examinés</b>, à {@code ENTITY_LOAD} : un vaisseau relu d'un NBT ({@code ShipEntity#loadedFromSave}) qui
 *       n'a jamais tické. C'est un chargement depuis le disque (chunk rechargé, joueur assis qui se connecte), mais aussi
 *       toute copie arrivée par un changement de dimension hors d'un passage : {@code Entity#teleport} vers un autre niveau
 *       relit le NBT de l'ancienne instance ({@code Entity#restoreFrom}) ({@code /tp} ou autre mod dans la marge : sorti, ce
 *       qui lui évite une rentrée immédiate). Un vaisseau rétabli à son point de départ après une descente ratée
 *       ({@code ShipTransfer#reinstate}, retour des membres d'un groupe) était entré dans la Terre : il en est sorti jusqu'à la
 *       marge, occupants et entités embarquées compris, sa vitesse vers la Terre annulée (pas de boucle de passages). La copie
 *       d'un passage réussi ({@code ShipTransfer#isArriving} : montée depuis l'Overworld, passage de tranche, commande de
 *       passage) n'est pas examinée : sa pose est celle que le passage a choisie (en jeu, 48 blocs de la face et plus pour une
 *       montée ; y ±2 016, à plus de 480 blocs de la Terre, pour un passage de tranche). Un vaisseau créé dans la partie
 *       (assemblage, scission, fusion) ou qui a déjà tické (en vol vers la Terre : entrée normale) n'est jamais déplacé.</li>
 *   <li><b>Retenue</b> : le vaisseau noté est retenu ({@code ShipEntity#isClearanceHeld} : son tick ne fait rien) jusqu'à ce
 *       que tous les chunks de sa zone de départ et d'arrivée, élargies de {@value #CARRIED_MARGIN} blocs, soient complets
 *       avec leurs entités ({@link LevelOccupancyProbe#chunksReady}), chargés au besoin par des tickets temporaires
 *       ({@link #DESTINATION}, renouvelés à chaque essai) : ses entités embarquées ({@code CarriedEntities}, rangées avec leurs
 *       chunks) sont alors toutes rechargées. Il est ensuite déplacé avec elles, dans le même tick
 *       ({@code CarriedEntities#followShipMove}) : aucune ne se recharge après coup loin de lui, aucun chunk de son ancienne
 *       place n'en garde. Examen au {@code START_LEVEL_TICK} et au {@code END_LEVEL_TICK} de son niveau, hors du rappel du
 *       gestionnaire de sections d'entités (un déplacement pendant le rappel changerait sa section au milieu de son ajout) : un
 *       vaisseau lu du disque l'est en fin de tick du niveau ({@code entityManager.tick}, juste avant {@code END_LEVEL_TICK}),
 *       un vaisseau ajouté entre deux ticks au {@code START_LEVEL_TICK} ; quand sa zone est déjà prête (cas courant), il sort
 *       avant son premier tick. Une retenue de plus de {@value #HOLD_WARN_TICKS} ticks est signalée au journal ; un vaisseau
 *       retenu sauvegardé l'est à sa place d'avant et sera réexaminé à son prochain chargement (rien n'est perdu).</li>
 *   <li><b>Déplacement</b> : le long de la normale de la face la plus proche, juste assez pour finir à la marge ; orientation
 *       gardée ; registres et GPS tenus à jour, pose diffusée ; journal WARN. <b>Vitesse</b> : la composante dirigée vers la
 *       Terre (le long de la normale de sortie) est annulée, et le vaisseau est arrêté net (vitesses linéaire et angulaire) si
 *       personne n'est à bord du groupe (assis, attaché ou en restauration) : un vaisseau sauvegardé en dérive vers la Terre
 *       n'y rentre pas aussitôt pour descendre seul dans l'Overworld. <b>Entités non embarquées</b> du vaisseau (objets qui
 *       flottent sans appui, entités au-delà des plafonds, espèces non embarquables, véhicules et leurs passagers ; joueurs
 *       exceptés, sauf passagers d'un tel véhicule) : celles dont le centre de la boîte est dans la boîte de ses blocs élargie
 *       de {@value #LOOSE_MARGIN} blocs sont translatées du même décalage, dans le même tick, leur vitesse vers la Terre
 *       annulée. <b>Place</b> : la pose d'arrivée doit être libre ({@link ArrivalFinder#test} : blocs du monde, autres
 *       vaisseaux, entités, hors de ce qui part avec le groupe), sinon elle est décalée comme une arrivée de transit
 *       ({@link ArrivalFinder#candidates} : vers l'extérieur par pas de 8 blocs, puis en anneaux dans le plan de la face, la
 *       boîte de tout le groupe dans [−{@value SpaceSlices#ARRIVAL_Y} ; {@value SpaceSlices#ARRIVAL_Y}]) ; si cette face n'offre
 *       aucune pose dans ces bornes (vaisseau très haut qui sortirait par le dessous) ou aucune pose libre, les autres faces
 *       sont essayées, de la plus proche à la plus lointaine ; sinon il est posé à la marge de la face la plus proche, et le
 *       journal dit pourquoi.</li>
 *   <li><b>Groupe amarré</b> (connecteurs, patins, articulations) : tout le groupe ou rien. Les membres chargés du même
 *       niveau, reliés par leurs liens (groupe noté à la première tentative : une rupture de lien pendant l'attente ne le
 *       scinde pas), sont retenus ensemble et reçoivent le même décalage, dans le même tick (poses relatives gardées : un lien
 *       qui s'écarterait de plus de 0,5 bloc serait rompu) ; la longueur est celle qu'exige le membre le plus enfoncé. Un
 *       partenaire absent mais noté au registre dans ce niveau est chargé par un ticket à sa dernière position et attendu au
 *       plus {@value #PARTNER_WAIT_TICKS} ticks (zones du groupe chargées pendant ce temps) ; au-delà, il recevra le décalage
 *       total du vaisseau qui mène l'examen à son chargement ({@link SpaceLayoutData#addPendingShift}, persistant, retiré
 *       seulement une fois appliqué, après sa propre retenue) : seulement s'il est noté au registre dans ce niveau (ou inconnu),
 *       s'il n'a pas déjà un décalage en attente (pas de cumul) et s'il n'a pas déjà été sorti ({@link SpaceLayoutData#markCleared}).
 *       De même quand seul un décalage hérité déplace le groupe.</li>
 *   <li><b>Joueur, à la connexion</b> ({@code ServerPlayerEvents.JOIN}) : téléporté de même. Sauf passager, spectateur, ou
 *       joueur sauvegardé à bord (ancre de reconnexion : la restauration le replace sur son vaisseau, lui-même sorti à son
 *       chargement).</li>
 *   <li><b>Filet de sécurité</b> ({@link #rescue}, tous les {@value #RESCUE_INTERVAL_TICKS} ticks dans l'hôte de la Terre) :
 *       toute entité qui n'est ni un joueur, ni un vaisseau, ni embarquée (attachée à un vaisseau ou ancrée à un vaisseau qui
 *       la rechargera), ni portée par un joueur ou un vaisseau, dont la boîte touche le cube de la Terre, est sortie jusqu'à la
 *       marge par la face la plus proche, sa vitesse vers la Terre annulée (montures et passagers ensemble). Une entité
 *       embarquée relâchée à la fin de son attente perd son ancre : elle est sortie à son tour. Les entités dans la zone d'un
 *       vaisseau retenu sont laissées : elles partiront avec lui. L'entrée normale des vaisseaux et des joueurs (et de ce qu'ils
 *       portent) n'est pas touchée.</li>
 * </ul>
 * Chaque sortie de vaisseau est notée dans {@link SpaceLayoutData} (audit). {@link #audit} dresse l'état des vaisseaux de
 * toutes les tranches d'après le registre des vaisseaux, vitesse comprise ({@code /spacecraft earth audit}). Thread serveur.
 */
public final class EarthClearance {
	/** Durée des tickets de chargement (ticks) : arrivée, puis zones attendues pendant une retenue (renouvelés à chaque essai). */
	public static final long DESTINATION_TICKS = 100L;
	/** Chargement seul (sans simulation) des zones d'un vaisseau à sortir (départ, arrivée, partenaires), sans persistance. */
	public static final TicketType DESTINATION = Registry.register(BuiltInRegistries.TICKET_TYPE, SpaceCraft.id("earth_clearance"),
		new TicketType(DESTINATION_TICKS, TicketType.FLAG_LOADING));
	/**
	 * Marge (blocs) autour des blocs d'un vaisseau où ses entités embarquées peuvent être rangées : leurs pieds sont dans ses
	 * limites (plus 0,5 en l'air), l'ancrage à l'œil d'une créature d'un vaisseau tourné s'en écarte de sa hauteur.
	 */
	public static final double CARRIED_MARGIN = 8.0;
	/** Marge (blocs) de la boîte des blocs d'un vaisseau où une entité non embarquée part avec lui. */
	public static final double LOOSE_MARGIN = 2.0;
	/** Attente (ticks) d'un partenaire amarré absent mais noté au registre dans ce niveau, avant de lui laisser un décalage. */
	public static final int PARTNER_WAIT_TICKS = 200;
	/** Retenue signalée au journal (une fois) au-delà de ce délai (ticks) : chargement anormalement long. */
	public static final int HOLD_WARN_TICKS = 600;
	/** Période (ticks) du filet de sécurité, et sa phase (décalée du balayage du vide de la tranche 0, {@code VoidDrift}). */
	public static final int RESCUE_INTERVAL_TICKS = 20;
	private static final int RESCUE_PHASE = 10;
	/** Rayon (chunks) des tickets qui chargent une zone : elle est pavée de carrés de 2r + 1 chunks. */
	private static final int AREA_TICKET_RADIUS = 2;
	/**
	 * Bornes des tickets de zone, en multijoueur seulement (audit de sécurité du 2026-12-05, 5.B3) : carrés de tickets au plus pour une
	 * boîte (2 560 blocs de côté), et pour tout le niveau dans un tick ; au-delà, la zone n'est pas chargée (pas prête) ce tick. Les
	 * zones d'un groupe sont réservées ensemble, une fois par tick ({@link #reserve}) ; un groupe qui demande plus que le budget d'un
	 * tick passe seul dans un tick, s'il a le crédit voulu ({@link #AREA_CREDIT_TICKS}).
	 */
	public static final int MAX_AREA_TILES = 1_024;
	public static int areaTilesPerTick = 2_048;
	/**
	 * Crédit des groupes servis seuls (multijoueur, revue du lot D) : regagné de {@link #areaTilesPerTick} carrés par tick, au plus
	 * ce nombre de ticks (40 × 2 048 = 81 920 carrés). Un groupe plus gros que le budget d'un tick ne passe seul que si le crédit couvre
	 * sa demande (au plus tout le crédit : un groupe plus gros encore attend qu'il soit plein) ; sinon il attend, sans retenir les
	 * autres. Les groupes trop gros passent chacun à son tour, dans l'ordre de leur premier refus. Les groupes servis seuls ne
	 * chargent donc pas, en moyenne, plus de {@link #areaTilesPerTick} carrés par tick, et un même niveau n'en sert pas plus d'un
	 * par {@code AREA_CREDIT_TICKS} ticks au-delà du crédit. L'attente d'un groupe seul reste plus courte que la durée des tickets
	 * ({@link #DESTINATION_TICKS}) : pas de blocage pour de bon. Un grand vaisseau (200 × 80 × 120 blocs) demande 6 carrés par
	 * boîte : un joueur honnête n'atteint jamais ce cas.
	 */
	public static final int AREA_CREDIT_TICKS = 40;
	/** Clé d'une demande hors groupe servie seule (aucun autre ne passe dans ce tick). */
	private static final Object ANONYMOUS = new Object();
	/** Budget de tickets de chaque niveau (multijoueur), zones refusées (tests, mesures). */
	private static final Map<ServerLevel, AreaBudget> AREA_BUDGETS = new WeakHashMap<>();
	private static long refusedAreas;

	/** Budget de tickets d'un niveau pour le tick {@link #tick}. */
	private static final class AreaBudget {
		long tick = Long.MIN_VALUE;
		long used;
		/** Groupe (sa retenue) servi seul dans ce tick : sa demande dépassait ce qui restait ; les autres attendent le tick suivant. */
		@Nullable Object alone;
		/** Groupe refusé faute de budget au tick précédent : le tick {@link #priorityTick} lui est réservé jusqu'à ce qu'il passe. */
		@Nullable Object priority;
		long priorityTick = Long.MIN_VALUE;
		/** Crédit des groupes servis seuls ({@link #AREA_CREDIT_TICKS}), relevé au tick {@link #creditTick} ; plein au premier usage. */
		long credit;
		long creditTick = Long.MIN_VALUE;
		/**
		 * Groupes trop gros pour un tick qui attendent de passer seuls, dans l'ordre de leur premier refus, avec le dernier tick où ils
		 * ont demandé : seul le premier peut prendre le crédit (un groupe moins gros ne le vide pas sans fin devant un plus gros). Un
		 * groupe qui ne redemande pas pendant un tick sort de la file ; celui qui vient de passer seul y revient en dernier.
		 */
		final Map<Object, Long> waiting = new LinkedHashMap<>();
	}
	/** Plafond du parcours d'un groupe amarré (garde contre un graphe de liens corrompu). */
	private static final int MAX_GROUP = 256;

	/**
	 * Retenue d'un groupe (un vaisseau seul, ou les membres chargés d'un groupe amarré) : vaisseau qui mène l'examen, début,
	 * UUID des membres connus (chargés ou non) et signalement au journal.
	 */
	private static final class Hold {
		ShipEntity root;
		final long since;
		final Set<UUID> members = new LinkedHashSet<>();
		boolean warned;

		Hold(ShipEntity root, long since) {
			this.root = root;
			this.since = since;
		}
	}

	/** Membre à déplacer : vaisseau et décalage total (hérité, sortie de la zone, place). */
	private record Move(ShipEntity ship, Vec3 shift) {
	}

	/** Sortie d'un groupe de la zone : face, translation commune (le long de sa normale). */
	private record Exit(EarthFace face, Vec3 shift) {
	}

	/** Issue de la recherche de place. */
	private enum PlaceStatus {
		/** Pose libre trouvée (sur la face prévue ou une autre). */
		FOUND,
		/** Un candidat tombe dans des chunks absents : zone à charger, nouvel essai. */
		NOT_READY,
		/** Toutes les poses candidates sont encombrées, sur toutes les faces essayées. */
		OBSTRUCTED,
		/** Aucune pose candidate dans les bornes verticales, sur aucune face. */
		OUT_OF_BOUNDS
	}

	/** Place : décalages retenus, face de sortie, issue, zone à charger ({@link PlaceStatus#NOT_READY}). */
	private record Placement(List<Move> moves, EarthFace face, PlaceStatus status, @Nullable AABB area) {
	}

	/** Vaisseaux retenus (par identité) et leur retenue (partagée par les membres d'un groupe). */
	private static final Map<ShipEntity, Hold> HELD = new LinkedHashMap<>();
	/** Ticks vécus par chaque vaisseau retenu avant sa retenue (0 : retenu dès son chargement). */
	private static final Map<ShipEntity, Integer> LIVED = new IdentityHashMap<>();

	/**
	 * Compteurs (tests, débogage) : sorties de vaisseaux, entités embarquées suivies, entités non embarquées emportées, places
	 * décalées, entités sorties par le filet de sécurité.
	 */
	public static int moves;
	public static int carriedFollowed;
	public static int looseFollowed;
	public static int displaced;
	public static int rescued;

	private EarthClearance() {
	}

	public static void initialize() {
		ServerEntityEvents.ENTITY_LOAD.register(EarthClearance::onEntityLoad);
		ServerTickEvents.START_LEVEL_TICK.register(EarthClearance::flush);
		ServerTickEvents.END_LEVEL_TICK.register(EarthClearance::flush);
		ServerTickEvents.END_LEVEL_TICK.register(level -> {
			if (level.getGameTime() % RESCUE_INTERVAL_TICKS == RESCUE_PHASE && isEarthHost(level)) {
				rescue(level);
			}
		});
		ServerPlayerEvents.JOIN.register(EarthClearance::onJoin);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			HELD.clear();
			LIVED.clear();
		});
	}

	/** Le niveau est l'hôte de la Terre : la tranche 0 (ou ce qui la joue en test). */
	public static boolean isEarthHost(Level level) {
		OptionalInt slice = SpaceSliceLevels.indexOf(level);
		return slice.isPresent() && slice.getAsInt() == 0;
	}

	/** Le vaisseau est retenu en attendant sa sortie (tests). */
	public static boolean isPending(ShipEntity ship) {
		return HELD.containsKey(ship);
	}

	// --- Vaisseaux -----------------------------------------------------------------------------------------------------

	private static void onEntityLoad(Entity entity, ServerLevel level) {
		// Seul un vaisseau relu d'un NBT (monde d'avant la Terre, vaisseau garé contre elle, copie arrivée d'une autre dimension) :
		// un vaisseau assemblé ou posé dans la partie près de la Terre n'est pas déplacé (il y entrerait, c'est un passage ordinaire).
		if (!(entity instanceof ShipEntity ship) || !ship.loadedFromSave() || ship.tickCount > 0 || ship.isStaleCopy() || !isEarthHost(level)) {
			return;
		}
		// Copie d'un passage (montée, tranche, commande de passage) : pose choisie par le passage, hors de la marge en jeu ; un
		// vaisseau rétabli à son départ après un échec, lui, est examiné.
		if (ShipTransfer.isArriving(ship)) {
			return;
		}
		if (SpaceLayoutData.get(level.getServer()).hasPendingShift(ship.getUUID()) || shiftFor(level, ship) != null) {
			Hold hold = new Hold(ship, level.getGameTime());
			hold.members.add(ship.getUUID());
			hold(ship, hold);
		}
	}

	/** Retient le vaisseau dans cette retenue (le plus ancien nombre de ticks vécus est gardé). */
	private static void hold(ShipEntity ship, Hold hold) {
		HELD.put(ship, hold);
		LIVED.putIfAbsent(ship, ship.tickCount);
		ship.setClearanceHold(true);
	}

	private static void release(ShipEntity ship) {
		HELD.remove(ship);
		LIVED.remove(ship);
		ship.setClearanceHold(false);
	}

	/** Examen des retenues de ce niveau (début et fin de son tick). */
	private static void flush(ServerLevel level) {
		if (HELD.isEmpty()) {
			return;
		}
		Map<Hold, List<ShipEntity>> byHold = new LinkedHashMap<>();
		Iterator<Map.Entry<ShipEntity, Hold>> iterator = HELD.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<ShipEntity, Hold> entry = iterator.next();
			ShipEntity ship = entry.getKey();
			if (ship.isRemoved() || ship.isStaleCopy()) {
				// Déchargé (sauvegardé à sa place d'avant : réexaminé à son prochain chargement), retiré ou périmé.
				ship.setClearanceHold(false);
				LIVED.remove(ship);
				iterator.remove();
				continue;
			}
			byHold.computeIfAbsent(entry.getValue(), key -> new ArrayList<>()).add(ship);
		}
		for (Map.Entry<Hold, List<ShipEntity>> entry : byHold.entrySet()) {
			Hold hold = entry.getKey();
			List<ShipEntity> ships = entry.getValue();
			if (!ships.contains(hold.root)) {
				hold.root = ships.getFirst();
			}
			// Une retenue absorbée par celle d'un autre membre de son groupe plus tôt dans ce passage n'est plus examinée.
			if (hold.root.level() == level && HELD.get(hold.root) == hold) {
				attempt(level, hold);
			}
		}
	}

	private static @Nullable Vec3 shiftFor(ServerLevel level, ShipEntity ship) {
		AABB box = ship.getWorldBounds();
		return EarthMapping.clearanceShift(EarthLayouts.current(level.getServer()), box.getMinPosition(), box.getMaxPosition(),
			EarthLayout.CLEARANCE_MARGIN);
	}

	/**
	 * Essai de sortie d'une retenue : groupe, décalages (hérités, sortie de la zone), zones chargées, partenaires absents,
	 * place libre ; puis déplacement de tout le groupe, de ses entités embarquées et de ses entités non embarquées dans ce
	 * tick, vitesses vers la Terre annulées, ou nouvelle attente.
	 */
	private static void attempt(ServerLevel level, Hold hold) {
		MinecraftServer server = level.getServer();
		long now = level.getGameTime();
		SpaceLayoutData data = SpaceLayoutData.get(server);
		EarthLayout layout = EarthLayouts.current(server);
		ShipEntity root = hold.root;
		Set<UUID> unloaded = new LinkedHashSet<>();
		List<ShipEntity> group = dockedGroup(level, root, hold.members, unloaded);
		for (ShipEntity member : group) {
			hold.members.add(member.getUUID());
		}
		hold.members.addAll(unloaded);

		// Décalages : hérité de chaque membre (en attente, persistant), puis sortie de la zone commune au groupe.
		Map<ShipEntity, Vec3> inherited = new IdentityHashMap<>();
		for (ShipEntity member : group) {
			Vec3 shift = data.peekPendingShift(member.getUUID());
			if (shift != null) {
				inherited.put(member, shift);
			}
		}
		Exit exit = exitShift(layout, group, inherited, null);
		List<Move> moves = moves(group, inherited, exit);
		if (moves.isEmpty()) {
			for (ShipEntity member : group) {
				release(member);
			}
			return;
		}
		for (Move move : moves) {
			hold(move.ship(), hold);
		}

		// Zones de départ et d'arrivée d'abord : leurs tickets sont renouvelés à chaque essai, même pendant l'attente d'un
		// partenaire (sinon la zone de départ ne serait ni chargée ni retenue pendant toute cette attente). Budget du tick (multijoueur) :
		// chaque zone de ce groupe n'est comptée qu'une fois dans ce tick.
		Set<AABB> charged = new HashSet<>();
		boolean ready = areasReady(level, hold, charged, moves);
		// Tout le groupe ou rien : un partenaire absent mais noté au registre dans ce niveau est chargé et attendu un moment.
		if (!unloaded.isEmpty() && now - hold.since < PARTNER_WAIT_TICKS && loadPartners(level, unloaded)) {
			warnIfLong(level, hold, now, "partenaire(s) amarré(s) pas encore chargé(s) " + unloaded);
			return;
		}
		if (!ready) {
			warnIfLong(level, hold, now, "chunks de sa zone de départ ou d'arrivée pas encore chargés");
			return;
		}
		EarthFace preferred = exit != null ? exit.face() : faceOf(moves.getFirst().shift());
		Placement placement = findPlace(level, layout, group, inherited, moves, preferred, exit != null);
		if (placement.status() == PlaceStatus.NOT_READY && placement.area() != null) {
			loadAreas(level, hold, charged, List.of(placement.area()));
			warnIfLong(level, hold, now, "place d'arrivée à vérifier dans des chunks pas encore chargés");
			return;
		}
		if (placement.moves() != moves) {
			displaced++;
			if (!areasReady(level, hold, charged, placement.moves())) {
				warnIfLong(level, hold, now, "chunks de la place d'arrivée décalée pas encore chargés");
				return;
			}
		}
		reportPlacement(root, preferred, placement);

		// Déplacement de tout le groupe et de ses entités (embarquées ou non), dans ce tick.
		EarthFace face = placement.face();
		boolean occupied = occupied(level, group);
		Map<Entity, Vec3> loose = looseEntities(level, placement.moves());
		Vec3 rootShift = null;
		for (Move move : placement.moves()) {
			ShipEntity ship = move.ship();
			Vec3 from = position(ship);
			int lived = LIVED.getOrDefault(ship, ship.tickCount);
			int carried = move(level, ship, move.shift());
			settle(ship, face.normal(), occupied);
			data.takePendingShift(ship.getUUID());
			data.markCleared(ship.getUUID());
			note(data, level, ship, ship != root || exit == null, from, face, lived, carried);
			if (ship == root) {
				rootShift = move.shift();
			}
		}
		int looseMoved = moveLoose(loose, face.normal());
		if (looseMoved > 0) {
			SpaceCraft.LOGGER.warn("Vaisseau {} : {} entité(s) non embarquée(s) emportée(s) avec lui hors de la Terre", root.getUUID(), looseMoved);
		}
		if (rootShift != null) {
			propagate(level, data, root, unloaded, rootShift);
		}
		for (ShipEntity member : group) {
			release(member);
		}
	}

	/** Décalages des membres : hérité de chacun, plus la sortie commune ; seuls les membres qui bougent. */
	private static List<Move> moves(List<ShipEntity> group, Map<ShipEntity, Vec3> inherited, @Nullable Exit exit) {
		List<Move> moves = new ArrayList<>();
		for (ShipEntity member : group) {
			Vec3 own = inherited.get(member);
			Vec3 total = own == null ? exit == null ? null : exit.shift() : exit == null ? own : own.add(exit.shift());
			if (total != null && total.lengthSqr() > 0.0) {
				moves.add(new Move(member, total));
			}
		}
		return moves;
	}

	/**
	 * Décalage laissé aux partenaires absents ({@code shift} : décalage total du vaisseau qui mène l'examen, depuis sa pose
	 * sauvegardée, comme la leur) : seulement à un partenaire noté au registre dans ce niveau, ou inconnu (pas à un partenaire
	 * dans une autre dimension : il le recevrait à sa prochaine montée normale), pas déjà sorti, et sans décalage déjà posé
	 * (pas de cumul).
	 */
	private static void propagate(ServerLevel level, SpaceLayoutData data, ShipEntity root, Set<UUID> unloaded, Vec3 shift) {
		if (unloaded.isEmpty()) {
			return;
		}
		ShipRegistry registry = ShipRegistry.get(level.getServer());
		List<UUID> pending = new ArrayList<>();
		List<String> skipped = new ArrayList<>();
		for (UUID partner : unloaded) {
			ShipRegistry.Entry entry = registry.get(partner);
			if (entry != null && !entry.dimension().equals(level.dimension())) {
				skipped.add(partner + " (en " + entry.dimension().identifier() + ")");
			} else if (data.wasCleared(partner)) {
				skipped.add(partner + " (déjà sorti)");
			} else if (data.addPendingShift(partner, shift)) {
				pending.add(partner);
			} else {
				skipped.add(partner + " (décalage déjà en attente)");
			}
		}
		if (!pending.isEmpty()) {
			SpaceCraft.LOGGER.warn("Vaisseau {} : {} membre(s) de son groupe amarré pas encore chargé(s) ({}) suivront le même décalage à leur "
				+ "chargement", root.getUUID(), pending.size(), pending);
		}
		if (!skipped.isEmpty()) {
			SpaceCraft.LOGGER.warn("Vaisseau {} : aucun décalage laissé à {} membre(s) absent(s) de son groupe : {}", root.getUUID(), skipped.size(),
				skipped);
		}
	}

	/**
	 * Vaisseau et membres chargés de son groupe amarré dans ce niveau (parcours des liens vers d'autres vaisseaux, dans les
	 * deux sens puisque chaque extrémité porte le sien), plus les membres déjà notés par la retenue ({@code known}) ; les UUID
	 * des partenaires absents vont dans {@code unloaded}.
	 */
	private static List<ShipEntity> dockedGroup(ServerLevel level, ShipEntity root, Set<UUID> known, Set<UUID> unloaded) {
		List<ShipEntity> group = new ArrayList<>();
		Set<UUID> seen = new HashSet<>();
		ArrayDeque<ShipEntity> queue = new ArrayDeque<>();
		seen.add(root.getUUID());
		queue.add(root);
		for (UUID member : known) {
			if (seen.add(member)) {
				enqueue(level, member, queue, unloaded);
			}
		}
		while (!queue.isEmpty() && group.size() < MAX_GROUP) {
			ShipEntity ship = queue.poll();
			group.add(ship);
			for (DockLink link : ship.dock().links()) {
				UUID other = link.other().shipOrNull();
				if (other != null && seen.add(other)) {
					enqueue(level, other, queue, unloaded);
				}
			}
		}
		return group;
	}

	private static void enqueue(ServerLevel level, UUID uuid, ArrayDeque<ShipEntity> queue, Set<UUID> unloaded) {
		if (level.getEntity(uuid) instanceof ShipEntity partner && !partner.isRemoved() && !partner.isStaleCopy()) {
			queue.add(partner);
		} else {
			unloaded.add(uuid);
		}
	}

	/**
	 * Sortie de la zone commune au groupe (blocs de chaque membre après son décalage hérité) : par la face {@code forced}, ou
	 * à défaut la face la plus proche du premier membre dans la zone (la racine d'abord) ; longueur la plus grande qu'exige un
	 * membre dans la zone pour finir à la marge devant le plan de cette face ({@link EarthMapping#clearanceAlong}). Pour un
	 * vaisseau seul et sans face imposée, c'est {@link EarthMapping#clearanceShift}. Null si aucun membre n'est dans la zone.
	 */
	private static @Nullable Exit exitShift(EarthLayout layout, List<ShipEntity> group, Map<ShipEntity, Vec3> inherited, @Nullable EarthFace forced) {
		EarthFace face = forced;
		double amount = 0.0;
		boolean any = false;
		for (ShipEntity member : group) {
			Vec3 own = inherited.get(member);
			AABB box = own == null ? member.getWorldBounds() : member.getWorldBounds().move(own);
			Vec3 min = box.getMinPosition();
			Vec3 max = box.getMaxPosition();
			if (EarthMapping.clearanceShift(layout, min, max, EarthLayout.CLEARANCE_MARGIN) == null) {
				continue;
			}
			any = true;
			if (face == null) {
				Vec3 center = box.getCenter();
				face = EarthMapping.entryFace(layout, center.x, center.y, center.z);
			}
			amount = Math.max(amount, EarthMapping.clearanceAlong(layout, face, min, max, EarthLayout.CLEARANCE_MARGIN));
		}
		return !any || face == null || amount <= 0.0 ? null : new Exit(face, face.normal().scale(amount));
	}

	/**
	 * Zones de départ et d'arrivée des membres à déplacer, élargies de {@link #CARRIED_MARGIN} : tickets posés (ou renouvelés)
	 * partout, puis vrai si tous leurs chunks sont complets avec leurs entités.
	 */
	private static boolean areasReady(ServerLevel level, Hold hold, Set<AABB> charged, List<Move> moves) {
		List<AABB> boxes = new ArrayList<>(2 * moves.size());
		for (Move move : moves) {
			AABB box = move.ship().getWorldBounds();
			boxes.add(box.inflate(CARRIED_MARGIN));
			boxes.add(box.move(move.shift()).inflate(CARRIED_MARGIN));
		}
		// Tout le groupe ou rien : zones refusées (non finies, trop grandes ou budget du tick épuisé) : pas prêt, aucun ticket posé.
		if (!loadAreas(level, hold, charged, boxes)) {
			return false;
		}
		for (AABB box : boxes) {
			if (!LevelOccupancyProbe.chunksReady(level, box)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Tickets de chargement ({@link #DESTINATION}) qui couvrent les chunks de la boîte : pavage de carrés de 2r + 1 chunks. Faux, sans
	 * rien poser, si la boîte n'est pas finie, ou (multijoueur) demande plus de {@link #MAX_AREA_TILES} carrés ou dépasse ce qui reste
	 * du budget du tick ({@link #areaTilesPerTick}) : audit 5.B3.
	 */
	public static boolean loadArea(ServerLevel level, AABB box) {
		return loadAreas(level, null, new HashSet<>(), List.of(box));
	}

	/** Tickets des zones d'un groupe ({@code group} : sa clé), réservées ensemble pour ce tick (public pour les tests). */
	public static boolean loadAreas(ServerLevel level, Object group, List<AABB> boxes) {
		return loadAreas(level, group, new HashSet<>(), boxes);
	}

	/**
	 * Tickets de toutes les boîtes, réservées ensemble ({@link #reserve}) : toutes ou aucune. Les boîtes déjà comptées pour ce groupe
	 * dans ce tick ({@code charged}) ne coûtent rien de plus ; leurs tickets sont renouvelés.
	 */
	private static boolean loadAreas(ServerLevel level, @Nullable Object group, Set<AABB> charged, List<AABB> boxes) {
		if (!reserve(level, group, charged, boxes)) {
			return false;
		}
		for (AABB box : boxes) {
			placeTickets(level, box);
		}
		return true;
	}

	/**
	 * Réserve les carrés de tickets des boîtes pas encore comptées ({@code charged}, complété en cas de succès). Faux, sans rien
	 * réserver, si une boîte n'est pas finie, ou, en multijoueur, si une boîte demande plus de {@link #MAX_AREA_TILES} carrés ou si
	 * leur somme dépasse ce qui reste du budget du tick ({@link #charge}).
	 */
	private static boolean reserve(ServerLevel level, @Nullable Object group, Set<AABB> charged, List<AABB> boxes) {
		boolean limited = GridAgent.ownerRequired(level.getServer());
		Set<AABB> fresh = new HashSet<>();
		long tiles = 0L;
		for (AABB box : boxes) {
			long boxTiles = areaTiles(box);
			if (boxTiles < 0 || (limited && boxTiles > MAX_AREA_TILES)) {
				refusedAreas++;
				return false;
			}
			if (!charged.contains(box) && fresh.add(box)) {
				tiles += boxTiles;
			}
		}
		if (limited && tiles > 0 && !charge(level, group, tiles)) {
			refusedAreas++;
			return false;
		}
		charged.addAll(fresh);
		return true;
	}

	/**
	 * Budget du tick (multijoueur) : vrai si {@code tiles} y tiennent. Un groupe dont la demande dépasse ce qui reste passe quand même
	 * seul dans un tick vide si le crédit accumulé la couvre ({@link #AREA_CREDIT_TICKS}) ; refusé faute de place mais pas de crédit, il
	 * a le tick suivant pour lui (les groupes examinés avant lui y attendent), pour qu'un gros groupe ne reste jamais retenu
	 * indéfiniment. Refusé faute de crédit, il attend sans retenir les autres. Plusieurs groupes trop gros passent seuls chacun à son
	 * tour ({@code AreaBudget#waiting}).
	 */
	private static boolean charge(ServerLevel level, @Nullable Object group, long tiles) {
		AreaBudget budget = AREA_BUDGETS.computeIfAbsent(level, l -> new AreaBudget());
		long now = level.getGameTime();
		long perTick = Math.max(0, areaTilesPerTick);
		long cap = perTick * AREA_CREDIT_TICKS;
		refillCredit(budget, now, perTick, cap);
		if (budget.tick != now) {
			budget.tick = now;
			budget.used = 0L;
			budget.alone = null;
		}
		Object key = group != null ? group : ANONYMOUS;
		// Demande notée même refusée ci-dessous : un groupe en file garde sa place.
		budget.waiting.computeIfPresent(key, (k, seen) -> now);
		boolean reserved = budget.priority != null && budget.priorityTick == now;
		if (reserved && budget.priority != group) {
			return false;
		}
		if (budget.alone != null) {
			// Tick pris par un groupe servi seul : lui seul repasse (second examen du tick), sans rien compter de plus.
			if (budget.alone != key || group == null) {
				return false;
			}
			budget.used += tiles;
			return true;
		}
		if (budget.used + tiles <= perTick) {
			budget.used += tiles;
			// Servi dans le budget du tick : il ne garde pas de place dans la file des groupes trop gros.
			budget.waiting.remove(key);
			if (reserved) {
				budget.priority = null;
			}
			return true;
		}
		long need = Math.min(tiles, cap);
		// File des groupes trop gros : ceux qui n'ont rien demandé depuis le tick précédent en sortent.
		budget.waiting.values().removeIf(seen -> seen < now - 1);
		budget.waiting.putIfAbsent(key, now);
		boolean first = budget.waiting.keySet().iterator().next() == key;
		if (first && budget.used == 0L && budget.credit >= need) {
			budget.waiting.remove(key);
			budget.credit -= need;
			budget.alone = key;
			budget.used += tiles;
			if (reserved) {
				budget.priority = null;
			}
			return true;
		}
		if (first && group != null && budget.credit >= need && (budget.priority == null || budget.priorityTick < now)) {
			budget.priority = group;
			budget.priorityTick = now + 1;
		}
		return false;
	}

	/** Crédit des groupes servis seuls regagné depuis le dernier relevé ; plein au premier usage ou si le temps recule. */
	private static void refillCredit(AreaBudget budget, long now, long perTick, long cap) {
		if (budget.creditTick == Long.MIN_VALUE || now < budget.creditTick) {
			budget.credit = cap;
		} else if (now > budget.creditTick) {
			long elapsed = Math.min(now - budget.creditTick, AREA_CREDIT_TICKS);
			budget.credit = Math.min(cap, budget.credit + elapsed * perTick);
		}
		budget.credit = Math.min(budget.credit, cap);
		budget.creditTick = now;
	}

	/** Pose (ou renouvelle) les tickets qui couvrent les chunks de la boîte (finie). */
	private static void placeTickets(ServerLevel level, AABB box) {
		int minX = Mth.floor(box.minX) >> 4;
		int maxX = Mth.floor(box.maxX) >> 4;
		int minZ = Mth.floor(box.minZ) >> 4;
		int maxZ = Mth.floor(box.maxZ) >> 4;
		int step = 2 * AREA_TICKET_RADIUS + 1;
		for (int x = minX; x <= maxX; x += step) {
			for (int z = minZ; z <= maxZ; z += step) {
				level.getChunkSource().addTicketWithRadius(DESTINATION, new ChunkPos(x + AREA_TICKET_RADIUS, z + AREA_TICKET_RADIUS), AREA_TICKET_RADIUS);
			}
		}
	}

	/**
	 * Réserve {@code tiles} carrés de tickets pour un groupe ({@code group} : sa clé) comme le font ses zones, sans poser de ticket ni
	 * appliquer la borne d'une boîte ({@link #charge}) : crédit des groupes servis seuls (public pour les tests).
	 */
	public static boolean reserveGroup(ServerLevel level, Object group, long tiles) {
		boolean limited = GridAgent.ownerRequired(level.getServer());
		if (tiles < 0 || (limited && tiles > 0 && !charge(level, group, tiles))) {
			refusedAreas++;
			return false;
		}
		return true;
	}

	/**
	 * Réserve {@code tiles} carrés de tickets ({@link #areaTiles}) pour une zone hors groupe : faux, sans rien réserver, si la zone
	 * n'est pas finie ({@code tiles} négatif), ou, en multijoueur, si elle demande plus de {@link #MAX_AREA_TILES} carrés ou dépasse ce
	 * qui reste du budget du tick ({@link #charge}) : audit 5.B3. Ne pose aucun ticket (public pour les tests).
	 */
	public static boolean reserveArea(ServerLevel level, long tiles) {
		boolean limited = GridAgent.ownerRequired(level.getServer());
		if (tiles < 0 || (limited && tiles > MAX_AREA_TILES) || (limited && tiles > 0 && !charge(level, null, tiles))) {
			refusedAreas++;
			return false;
		}
		return true;
	}

	/**
	 * Carrés de tickets de {@link #loadArea} pour cette boîte, ou -1 si elle n'est pas finie, est inversée ou sort de la bordure du
	 * monde (±30 millions de blocs). Pur (tests).
	 */
	public static long areaTiles(AABB box) {
		double limit = Level.MAX_LEVEL_SIZE;
		if (!Double.isFinite(box.minX) || !Double.isFinite(box.maxX) || !Double.isFinite(box.minZ) || !Double.isFinite(box.maxZ)
			|| box.maxX < box.minX || box.maxZ < box.minZ || Math.abs(box.minX) > limit || Math.abs(box.maxX) > limit
			|| Math.abs(box.minZ) > limit || Math.abs(box.maxZ) > limit) {
			return -1L;
		}
		int step = 2 * AREA_TICKET_RADIUS + 1;
		long width = ((Mth.floor(box.maxX) >> 4) - (Mth.floor(box.minX) >> 4)) / step + 1L;
		long depth = ((Mth.floor(box.maxZ) >> 4) - (Mth.floor(box.minZ) >> 4)) / step + 1L;
		return width * depth;
	}

	/** Zones refusées par {@link #loadArea} depuis le démarrage (tests, mesures). */
	public static long refusedAreas() {
		return refusedAreas;
	}

	/** Ticket à la dernière position notée de chaque partenaire absent de ce niveau ; vrai s'il y en a au moins un à attendre. */
	private static boolean loadPartners(ServerLevel level, Set<UUID> unloaded) {
		ShipRegistry registry = ShipRegistry.get(level.getServer());
		boolean waiting = false;
		for (UUID partner : unloaded) {
			ShipRegistry.Entry entry = registry.get(partner);
			if (entry != null && entry.dimension().equals(level.dimension())) {
				level.getChunkSource().addTicketWithRadius(DESTINATION, ChunkPos.containing(BlockPos.containing(entry.position())), AREA_TICKET_RADIUS);
				waiting = true;
			}
		}
		return waiting;
	}

	/**
	 * Place d'arrivée du groupe. Faces essayées : {@code preferred} (celle de la sortie, ou du décalage hérité), puis, pour une
	 * sortie de zone ({@code otherFaces}), les autres faces de la plus proche à la plus lointaine (longueur de sortie par
	 * chacune, {@link #exitShift}). Sur chaque face, le premier candidat ({@link ArrivalFinder#candidates} : pose prévue, vers
	 * l'extérieur le long de sa normale, puis anneaux dans son plan ; boîte de tout le groupe dans
	 * [−{@value SpaceSlices#ARRIVAL_Y} ; {@value SpaceSlices#ARRIVAL_Y}]) où chaque membre est libre ({@link ArrivalFinder#test}),
	 * sans compter ce qui part avec le groupe ({@link #movesWith}). Une face sans candidat dans les bornes est passée. Zone à
	 * charger si un candidat tombe dans des chunks absents ; sinon, sans place libre, les décalages prévus.
	 */
	private static Placement findPlace(ServerLevel level, EarthLayout layout, List<ShipEntity> group, Map<ShipEntity, Vec3> inherited,
		List<Move> moves, EarthFace preferred, boolean otherFaces) {
		Set<UUID> ids = new HashSet<>();
		for (ShipEntity member : group) {
			ids.add(member.getUUID());
		}
		OccupancyProbe probe = new LevelOccupancyProbe(level, entity -> movesWith(entity, ids));
		List<Exit> alternatives = new ArrayList<>();
		if (otherFaces) {
			for (EarthFace face : EarthFace.values()) {
				Exit exit = face == preferred ? null : exitShift(layout, group, inherited, face);
				if (exit != null) {
					alternatives.add(exit);
				}
			}
			alternatives.sort(Comparator.comparingDouble(exit -> exit.shift().length()));
		}
		boolean anyCandidate = false;
		for (int index = -1; index < alternatives.size(); index++) {
			EarthFace face = index < 0 ? preferred : alternatives.get(index).face();
			List<Move> faceMoves = index < 0 ? moves : moves(group, inherited, alternatives.get(index));
			AABB union = null;
			List<ShipTransform> poses = new ArrayList<>(faceMoves.size());
			List<AABB> bounds = new ArrayList<>(faceMoves.size());
			List<List<AABB>> boxes = new ArrayList<>(faceMoves.size());
			for (Move move : faceMoves) {
				ShipTransform pose = move.ship().getTransform();
				poses.add(new ShipTransform(new Vector3d(pose.position()).add(move.shift().x, move.shift().y, move.shift().z), pose.rotation(),
					pose.centerOfMass()));
				bounds.add(AttachFrames.localBounds(move.ship()));
				boxes.add(ArrivalFinder.solidBoxes(move.ship().getStorage()));
				AABB arrival = move.ship().getWorldBounds().move(move.shift());
				union = union == null ? arrival : union.minmax(arrival);
			}
			if (union == null) {
				continue;
			}
			ArrivalFinder.Search search = new ArrivalFinder.Search(face.normal(), face.tangentU(), face.tangentV(), -SpaceSlices.ARRIVAL_Y,
				SpaceSlices.ARRIVAL_Y);
			List<Vector3d> candidates = ArrivalFinder.candidates(search, union);
			anyCandidate |= !candidates.isEmpty();
			for (Vector3d offset : candidates) {
				OccupancyProbe.Occupancy result = OccupancyProbe.Occupancy.FREE;
				for (int i = 0; i < faceMoves.size() && result == OccupancyProbe.Occupancy.FREE; i++) {
					if (bounds.get(i) == null) {
						continue;
					}
					ShipTransform pose = poses.get(i);
					ShipTransform candidate = offset.lengthSquared() == 0.0 ? pose
						: new ShipTransform(new Vector3d(pose.position()).add(offset), pose.rotation(), pose.centerOfMass());
					result = ArrivalFinder.test(probe, boxes.get(i), bounds.get(i), candidate);
				}
				if (result == OccupancyProbe.Occupancy.FREE) {
					return new Placement(index < 0 && offset.lengthSquared() == 0.0 ? moves : offsetMoves(faceMoves, offset), face, PlaceStatus.FOUND,
						null);
				}
				if (result == OccupancyProbe.Occupancy.NOT_READY) {
					return new Placement(moves, face, PlaceStatus.NOT_READY, union.move(offset.x, offset.y, offset.z).inflate(CARRIED_MARGIN));
				}
			}
		}
		return new Placement(moves, preferred, anyCandidate ? PlaceStatus.OBSTRUCTED : PlaceStatus.OUT_OF_BOUNDS, null);
	}

	private static List<Move> offsetMoves(List<Move> moves, Vector3d offset) {
		List<Move> moved = new ArrayList<>(moves.size());
		for (Move move : moves) {
			moved.add(new Move(move.ship(), move.shift().add(offset.x, offset.y, offset.z)));
		}
		return moved;
	}

	/** Journal de la place retenue quand elle n'est pas la pose prévue, ou quand aucune n'a pu être vérifiée. */
	private static void reportPlacement(ShipEntity root, EarthFace preferred, Placement placement) {
		switch (placement.status()) {
			case FOUND -> {
				if (placement.face() != preferred) {
					SpaceCraft.LOGGER.warn("Vaisseau {} : aucune pose libre dans les bornes ±{} par la face {} ; sorti par la face {}", root.getUUID(),
						SpaceSlices.ARRIVAL_Y, faceName(preferred), faceName(placement.face()));
				}
			}
			case OBSTRUCTED -> SpaceCraft.LOGGER.warn("Vaisseau {} : toutes les poses candidates sont encombrées, sur toutes les faces essayées ; "
				+ "sorti à la marge par la face {} malgré l'encombrement", root.getUUID(), faceName(placement.face()));
			case OUT_OF_BOUNDS -> SpaceCraft.LOGGER.warn("Vaisseau {} : aucune pose candidate dans les bornes verticales ±{} (groupe trop haut), sur "
				+ "aucune face ; sorti par la face {} sans contrôle de place", root.getUUID(), SpaceSlices.ARRIVAL_Y, faceName(placement.face()));
			case NOT_READY -> {
			}
		}
	}

	/**
	 * L'entité part avec le groupe ({@code group} : UUID de ses vaisseaux) : l'un de ses vaisseaux, une entité embarquée ou un
	 * joueur attaché à l'un d'eux (ou qui l'attend), un passager.
	 */
	private static boolean movesWith(Entity entity, Set<UUID> group) {
		if (entity instanceof ShipEntity ship) {
			return group.contains(ship.getUUID());
		}
		ShipAttachment attachment = ShipAttachable.of(entity);
		if (attachment != null && group.contains(attachment.shipUuid)) {
			return true;
		}
		CarriedAnchor anchor = entity.getAttached(ModAttachments.SHIP_CARRIED);
		if (anchor != null && group.contains(anchor.ship())) {
			return true;
		}
		if (entity.getRootVehicle() instanceof ShipEntity vehicle && group.contains(vehicle.getUUID())) {
			return true;
		}
		UUID restoring = entity instanceof ServerPlayer player ? ServerShipAttachments.restoringShip(player) : null;
		return restoring != null && group.contains(restoring);
	}

	/**
	 * Quelqu'un est à bord d'un membre du groupe : joueur assis, attaché, ou qui attend sa restauration à bord ; ou un membre est
	 * commandé à distance (REMOTE_CONTROL_DESIGN, lot 2).
	 */
	private static boolean occupied(ServerLevel level, List<ShipEntity> group) {
		Set<UUID> ids = new HashSet<>();
		for (ShipEntity ship : group) {
			if (ship.seats().isOccupied() || ServerShipAttachments.hasAttached(ship)) {
				return true;
			}
			ids.add(ship.getUUID());
		}
		for (ServerPlayer player : level.players()) {
			UUID restoring = ServerShipAttachments.restoringShip(player);
			if (restoring != null && ids.contains(restoring)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Vitesse d'un vaisseau sorti : composante vers la Terre ({@code normal} : normale extérieure de la face de sortie) annulée ;
	 * arrêt net (linéaire et angulaire) si personne n'est à bord du groupe.
	 */
	private static void settle(ShipEntity ship, Vec3 normal, boolean occupied) {
		if (ship.isAnchored() || ship.isUnreadable()) {
			return;
		}
		if (!occupied) {
			if (ship.getVelocity().lengthSquared() > 0.0 || ship.getAngularVelocity().lengthSquared() > 0.0) {
				ship.stopMotion();
			}
			return;
		}
		Vector3dc velocity = ship.getVelocity();
		double inward = velocity.x() * normal.x + velocity.y() * normal.y + velocity.z() * normal.z;
		if (inward < 0.0) {
			ship.setVelocity(new Vector3d(velocity).sub(normal.x * inward, normal.y * inward, normal.z * inward));
		}
	}

	/** Vitesse d'une entité (blocs/tick) sans sa composante vers la Terre ({@code normal} : normale extérieure). */
	private static void cancelInward(Entity entity, Vec3 normal) {
		Vec3 velocity = entity.getDeltaMovement();
		double inward = velocity.dot(normal);
		if (inward < 0.0) {
			entity.setDeltaMovement(velocity.subtract(normal.scale(inward)));
			entity.hurtMarked = true;
		}
	}

	/**
	 * Entités non embarquées qui partent avec les vaisseaux (avant leur déplacement) : véhicules racines (leurs passagers
	 * suivent) dont le centre de la boîte est dans la boîte des blocs d'un vaisseau élargie de {@link #LOOSE_MARGIN} ; ni
	 * joueur, ni vaisseau, ni entité embarquée ou ancrée (replacées par {@code CarriedEntities}). Une entité dans la zone de
	 * deux membres part avec le premier.
	 */
	private static Map<Entity, Vec3> looseEntities(ServerLevel level, List<Move> moves) {
		Map<Entity, Vec3> loose = new LinkedHashMap<>();
		for (Move move : moves) {
			AABB area = move.ship().getWorldBounds().inflate(LOOSE_MARGIN);
			for (Entity entity : level.getEntities((Entity) null, area, entity -> !entity.isRemoved())) {
				Entity root = entity.getRootVehicle();
				if (!loose.containsKey(root) && area.contains(root.getBoundingBox().getCenter()) && isLoose(root)) {
					loose.put(root, move.shift());
				}
			}
		}
		return loose;
	}

	/** Entité non embarquée qui peut être déplacée avec un vaisseau ou par le filet : ni joueur, ni vaisseau, ni embarquée. */
	private static boolean isLoose(Entity root) {
		return !root.isRemoved() && !(root instanceof ServerPlayer) && !(root instanceof ShipEntity) && !ShipAttachable.isAttached(root)
			&& root.getAttached(ModAttachments.SHIP_CARRIED) == null;
	}

	/** Translation des entités non embarquées (passagers compris), vitesse vers la Terre annulée ; renvoie leur nombre. */
	private static int moveLoose(Map<Entity, Vec3> loose, Vec3 normal) {
		int moved = 0;
		for (Map.Entry<Entity, Vec3> entry : loose.entrySet()) {
			Entity entity = entry.getKey();
			if (entity.isRemoved()) {
				continue;
			}
			Vec3 shift = entry.getValue();
			entity.teleportTo(entity.getX() + shift.x, entity.getY() + shift.y, entity.getZ() + shift.z);
			cancelInward(entity, normal);
			for (Entity passenger : entity.getIndirectPassengers()) {
				cancelInward(passenger, normal);
			}
			moved++;
		}
		looseFollowed += moved;
		return moved;
	}

	private static void warnIfLong(ServerLevel level, Hold hold, long now, String reason) {
		if (!hold.warned && now - hold.since >= HOLD_WARN_TICKS) {
			hold.warned = true;
			SpaceCraft.LOGGER.warn("Vaisseau {} retenu depuis {} ticks avant sa sortie de la Terre en {} : {} ; il reste figé jusque-là",
				hold.root.getUUID(), now - hold.since, level.dimension().identifier(), reason);
		}
	}

	/**
	 * Translation de la pose (orientation gardée), registres tenus à jour, entités embarquées replacées, pose diffusée, chunk
	 * d'arrivée retenu un moment (le vaisseau y est rangé, et retrouvé par une restauration à bord). Renvoie le nombre
	 * d'entités embarquées suivies. La vitesse est réglée ensuite ({@link #settle}).
	 */
	private static int move(ServerLevel level, ShipEntity ship, Vec3 shift) {
		ShipTransform pose = ship.getTransform();
		Vector3d position = new Vector3d(pose.position()).add(shift.x, shift.y, shift.z);
		// Saut sans trajet : les joueurs portés ne sont jugés qu'à l'arrivée (CarrySweep).
		ship.teleportPose(position, pose.rotation());
		MinecraftServer server = level.getServer();
		ShipRegistry.get(server).update(ship);
		GpsRegistry.get(server).onShipMoved(ship);
		int carried = CarriedEntities.followShipMove(ship, shift);
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(position.x, position.y, position.z));
		level.getChunkSource().addTicketWithRadius(DESTINATION, chunk, ShipChunkTicket.loadRadius(ship.getBoundingRadius(), 0.0));
		ShipSync.broadcastPose(ship, level.getGameTime());
		moves++;
		carriedFollowed += carried;
		return carried;
	}

	private static void note(SpaceLayoutData data, ServerLevel level, ShipEntity ship, boolean group, Vec3 from, EarthFace face, int lived,
		int carried) {
		Vec3 to = position(ship);
		String name = ship.getCustomName() != null ? ship.getCustomName().getString() : "";
		data.recordRelocation(new SpaceLayoutData.Relocation(ship.getUUID(), false, group, name, level.dimension(), face, from, to, lived,
			level.getGameTime()));
		String label = ship.getUUID() + (name.isEmpty() ? "" : " (" + name + ")");
		String when = lived == 0 ? ", avant son premier tick" : "";
		String aboard = carried == 0 ? "" : String.format(Locale.ROOT, ", avec %d entité(s) embarquée(s)", carried);
		if (group) {
			SpaceCraft.LOGGER.warn("Vaisseau {} déplacé avec son groupe amarré, sorti de la Terre par la face {}, en {} : de {} à {}{}{}", label,
				faceName(face), level.dimension().identifier(), format(from), format(to), when, aboard);
		} else {
			SpaceCraft.LOGGER.warn("Vaisseau {} chargé dans la Terre (ou à moins de {} blocs) en {} : sorti par la face {}, de {} à {}{}{}", label,
				format(EarthLayout.CLEARANCE_MARGIN), level.dimension().identifier(), faceName(face), format(from), format(to), when, aboard);
		}
	}

	private static Vec3 position(ShipEntity ship) {
		ShipTransform pose = ship.getTransform();
		return new Vec3(pose.position().x(), pose.position().y(), pose.position().z());
	}

	/** Face dont la normale porte le décalage (axe de sa plus grande composante, son signe). */
	static EarthFace faceOf(Vec3 shift) {
		double ax = Math.abs(shift.x);
		double ay = Math.abs(shift.y);
		double az = Math.abs(shift.z);
		if (ay >= ax && ay >= az) {
			return shift.y < 0.0 ? EarthFace.BOTTOM : EarthFace.TOP;
		}
		if (ax >= az) {
			return shift.x < 0.0 ? EarthFace.WEST : EarthFace.EAST;
		}
		return shift.z < 0.0 ? EarthFace.NORTH : EarthFace.SOUTH;
	}

	// --- Filet de sécurité ---------------------------------------------------------------------------------------------

	/**
	 * Filet de sécurité (tous les {@value #RESCUE_INTERVAL_TICKS} ticks dans l'hôte de la Terre ; public pour les tests) : les
	 * entités non embarquées ({@link #isLoose}, montures racines : leurs passagers suivent) dont la boîte touche le cube de la
	 * Terre sont sorties jusqu'à la marge par la face la plus proche, leur vitesse vers la Terre annulée ; sauf celles portées
	 * par un joueur ou un vaisseau, et celles dans la zone d'un vaisseau retenu (elles partiront avec lui). Renvoie le nombre
	 * d'entités sorties.
	 */
	public static int rescue(ServerLevel level) {
		EarthLayout layout = EarthLayouts.current(level.getServer());
		AABB earth = new AABB(layout.minX(), layout.minY(), layout.minZ(), layout.maxX(), layout.maxY(), layout.maxZ());
		List<Entity> touching = level.getEntities((Entity) null, earth, entity -> !entity.isRemoved());
		if (touching.isEmpty()) {
			return 0;
		}
		List<AABB> held = new ArrayList<>();
		for (ShipEntity ship : HELD.keySet()) {
			if (ship.level() == level && !ship.isRemoved()) {
				held.add(ship.getWorldBounds().inflate(LOOSE_MARGIN));
			}
		}
		Set<Entity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		int count = 0;
		for (Entity entity : touching) {
			Entity root = entity.getRootVehicle();
			if (!seen.add(root) || !isLoose(root) || insideAny(held, root.getBoundingBox().getCenter())) {
				continue;
			}
			AABB box = root.getBoundingBox();
			Vec3 shift = EarthMapping.distance(layout, box.getMinPosition(), box.getMaxPosition()) > 0.0 ? null
				: EarthMapping.clearanceShift(layout, box.getMinPosition(), box.getMaxPosition(), EarthLayout.CLEARANCE_MARGIN);
			if (shift == null) {
				continue;
			}
			Vec3 from = root.position();
			Vec3 normal = faceOf(shift).normal();
			root.teleportTo(from.x + shift.x, from.y + shift.y, from.z + shift.z);
			cancelInward(root, normal);
			for (Entity passenger : root.getIndirectPassengers()) {
				cancelInward(passenger, normal);
			}
			count++;
			SpaceCraft.LOGGER.info("{} pris dans la Terre en {} : sorti par la face {} jusqu'à la marge, de {} à {}", root, level.dimension().identifier(),
				faceName(faceOf(shift)), format(from), format(root.position()));
		}
		rescued += count;
		return count;
	}

	private static boolean insideAny(List<AABB> boxes, Vec3 point) {
		for (AABB box : boxes) {
			if (box.contains(point)) {
				return true;
			}
		}
		return false;
	}

	// --- Joueurs -------------------------------------------------------------------------------------------------------

	private static void onJoin(ServerPlayer player) {
		ServerLevel level = player.level();
		if (!isEarthHost(level) || player.isPassenger() || player.isSpectator() || player.getAttached(ModAttachments.SHIP_ANCHOR) != null) {
			return;
		}
		AABB box = player.getBoundingBox();
		EarthLayout layout = EarthLayouts.current(level.getServer());
		Vec3 shift = EarthMapping.clearanceShift(layout, box.getMinPosition(), box.getMaxPosition(), EarthLayout.CLEARANCE_MARGIN);
		if (shift == null) {
			return;
		}
		Vec3 from = player.position();
		Vec3 to = from.add(shift);
		EarthFace face = faceOf(shift);
		player.connection.teleport(to.x, to.y, to.z, player.getYRot(), player.getXRot());
		SpaceLayoutData.get(level.getServer()).recordRelocation(new SpaceLayoutData.Relocation(player.getUUID(), true, false,
			player.getScoreboardName(), level.dimension(), face, from, player.position(), player.tickCount, level.getGameTime()));
		SpaceCraft.LOGGER.warn("{} connecté dans la Terre (ou à moins de {} blocs) en {} : sorti par la face {}, de {} à {}", player.getScoreboardName(),
			format(EarthLayout.CLEARANCE_MARGIN), level.dimension().identifier(), faceName(face), format(from), format(player.position()));
		player.sendSystemMessage(Component.translatable("message.spacecraft.earth.cleared",
			Component.translatable("earth.spacecraft.face." + face.name().toLowerCase(Locale.ROOT))));
	}

	// --- Audit ---------------------------------------------------------------------------------------------------------

	/**
	 * Ligne d'audit d'un vaisseau du registre, dans une tranche.
	 *
	 * @param position       dernière position connue (centre de masse, repère de sa tranche)
	 * @param globalY        Y global du centre de masse
	 * @param earthDistance  distance à la Terre (≥ 0) : de la boîte des blocs pour un vaisseau chargé, du centre de masse
	 *                       sinon (les blocs d'un vaisseau déchargé ne sont pas connus)
	 * @param inside         dans la Terre : boîte qui touche ou recoupe le cube (chargé), centre dans le cube (déchargé)
	 * @param inMargin       à moins de {@link EarthLayout#CLEARANCE_MARGIN} de la Terre (dedans compris, même tolérance que
	 *                       {@link EarthMapping#clearanceShift}) : serait sorti à son chargement
	 * @param startDistance  distance au centre de l'astéroïde de départ (coordonnées globales)
	 * @param velocity       vitesse linéaire (m/s) : celle du vaisseau chargé, sinon celle du registre ; null si inconnue
	 *                       (registre écrit avant qu'il ne la garde)
	 * @param towardEarth    composante de la vitesse dirigée vers la Terre (m/s, ≥ 0 en approche ; le long de la normale de la
	 *                       face la plus proche du centre de masse) ; NaN si la vitesse est inconnue
	 */
	public record AuditRow(UUID ship, String name, ResourceKey<Level> dimension, int slice, Vec3 position, double globalY, double earthDistance,
		boolean inside, boolean inMargin, double startDistance, boolean loaded, @Nullable Vec3 velocity, double towardEarth) {
	}

	/** Audit : vaisseaux des tranches (Terre d'abord, puis par distance), nombre d'entrées hors de l'espace. */
	public record Audit(List<AuditRow> rows, int registered, int outsideSpace) {
		/** Vaisseaux dans la Terre ou dans sa marge. */
		public int nearEarth() {
			return (int) rows.stream().filter(AuditRow::inMargin).count();
		}
	}

	/** Dresse l'audit d'après le registre des vaisseaux (toutes les tranches, chargés ou non). */
	public static Audit audit(MinecraftServer server) {
		EarthLayout layout = EarthLayouts.current(server);
		Map<UUID, ShipRegistry.Entry> entries = ShipRegistry.get(server).entries();
		List<AuditRow> rows = new ArrayList<>();
		int outside = 0;
		Vec3 start = new Vec3(AsteroidField.START_X, AsteroidField.START_Y, AsteroidField.START_Z);
		for (Map.Entry<UUID, ShipRegistry.Entry> slot : entries.entrySet()) {
			ShipRegistry.Entry entry = slot.getValue();
			OptionalInt sliceIndex = SpaceSliceLevels.indexOf(entry.dimension());
			if (sliceIndex.isEmpty()) {
				outside++;
				continue;
			}
			int slice = sliceIndex.getAsInt();
			UUID uuid = slot.getKey();
			Vec3 position = entry.position();
			double globalY = SpaceSlices.toGlobalY(slice, position.y);
			ServerLevel level = server.getLevel(entry.dimension());
			ShipEntity ship = level != null && level.getEntity(uuid) instanceof ShipEntity s && !s.isRemoved() ? s : null;
			double earthDistance;
			boolean inside;
			if (ship != null) {
				AABB box = ship.getWorldBounds();
				double offset = globalY - position.y;
				earthDistance = EarthMapping.distance(layout, box.getMinPosition().add(0.0, offset, 0.0), box.getMaxPosition().add(0.0, offset, 0.0));
				inside = earthDistance == 0.0;
			} else {
				double signed = EarthMapping.distanceToSurface(layout, position.x, globalY, position.z);
				earthDistance = Math.max(0.0, signed);
				inside = signed <= 0.0;
			}
			String name = ship != null && ship.getCustomName() != null ? ship.getCustomName().getString() : entry.name().orElse("");
			double startDistance = start.distanceTo(new Vec3(position.x, globalY, position.z));
			Vec3 velocity = ship != null ? new Vec3(ship.getVelocity().x(), ship.getVelocity().y(), ship.getVelocity().z()) : entry.velocity().orElse(null);
			double towardEarth = velocity == null ? Double.NaN
				: -velocity.dot(EarthMapping.entryFace(layout, position.x, globalY, position.z).normal());
			rows.add(new AuditRow(uuid, name, entry.dimension(), slice, position, globalY, earthDistance, inside,
				earthDistance < EarthLayout.CLEARANCE_MARGIN - EarthMapping.CLEARANCE_TOLERANCE, startDistance, ship != null, velocity, towardEarth));
		}
		rows.sort(Comparator.comparing((AuditRow row) -> !row.inside()).thenComparing(row -> !row.inMargin())
			.thenComparingDouble(AuditRow::earthDistance).thenComparing(row -> row.ship().toString()));
		return new Audit(List.copyOf(rows), entries.size(), outside);
	}

	// --- Outils --------------------------------------------------------------------------------------------------------

	/** Nom français d'une face pour le journal (le serveur dédié n'a pas les traductions du client). */
	private static String faceName(EarthFace face) {
		return switch (face) {
			case TOP -> "du dessus";
			case BOTTOM -> "du dessous";
			case EAST -> "est";
			case WEST -> "ouest";
			case SOUTH -> "sud";
			case NORTH -> "nord";
		};
	}

	private static String format(double value) {
		return String.format(Locale.ROOT, "%.0f", value);
	}

	private static String format(Vec3 point) {
		return String.format(Locale.ROOT, "(%.1f, %.1f, %.1f)", point.x, point.y, point.z);
	}
}
