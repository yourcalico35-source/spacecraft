package com.spacecraft.remote.autopilot;

import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.Crew;
import com.spacecraft.logic.GridIndexes;
import com.spacecraft.remote.camera.TargetLock;
import com.spacecraft.ship.ShipEntity;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.Nullable;

/**
 * Cible du mode cible du pilote automatique (REMOTE_CONTROL_DESIGN, lot 7) : le verrou copié dans la commande à distance par une
 * caméra ({@link RemoteControlBlockEntity#targetLock}). Ce fichier lit ce que vaut ce verrou pour le drone :
 * <ul>
 *   <li>raison de couper ou de refuser quand il ne vaut plus ({@link #stopFor}, {@link #refusalFor}) : expiré, vaisseau disparu,
 *       autre niveau, trop loin ;</li>
 *   <li>cible interdite ({@link #vet}) : la construction du drone elle-même ({@link AutopilotStop#TARGET_SELF}, toujours), ou une
 *       grille du même équipage quand le tir ami est désactivé ({@link AutopilotStop#TARGET_FRIENDLY}, {@link WeaponSettings#friendlyFire}) :
 *       un vaisseau dont le propriétaire est du même équipage que celui qui engage ou que le propriétaire du drone
 *       ({@link Crew#sameCrew}, factions comprises) ; une station dont un bloc à block entity a été posé par cet équipage (les blocs
 *       sans block entity ne gardent pas leur poseur). Un vaisseau ou une station sans propriétaire n'est pas du même équipage.</li>
 * </ul>
 * Le jugement se fait à l'engagement, puis de nouveau à chaque nouvelle cible (un balayage qui verrouille autre chose pendant le
 * vol) et toutes les {@value RemoteControlBlockEntity#TARGET_CHECK_TICKS} ticks pendant l'attaque (revue du lot 7 : une cible devenue
 * alliée, ou le tir ami coupé, arrête l'attaque avec sa raison), pas à chaque tick. Une station est jugée par la seule grille du bloc
 * visé ({@link #stationAt}), pas par sa construction : un vaisseau ennemi amarré à une station alliée reste attaquable, et l'inverse.
 *
 * <p>Coût d'une station (revue finale, IMP-1) : ses poseurs sont relevés une fois et gardés tant que son empreinte
 * ({@link GridIndexes#stamp}) et le compteur des changements de poseur ({@link SEBlockEntity#placerChanges}) ne bougent pas ; son
 * verdict est gardé pour le tick du serveur ({@code getTickCount}, pas le temps du niveau, qu'un {@code /tick freeze} arrête), par
 * grille, auteur, propriétaire du drone et valeur du tir ami. Autant de commandes à distance qu'on veut, sur un ou plusieurs drones,
 * qui jugent la même station au même tick ne la lisent donc qu'une fois, et une station inchangée n'est plus relue d'un tick à
 * l'autre. Thread du serveur.
 */
public final class AutopilotTarget {
	/** Stations lues en entier depuis le démarrage (tests : une lecture au plus par station et par tick, revue finale, IMP-1). */
	private static long stationReads;
	/** Poseurs gardés de chaque station, et leur nom (null : inconnu) ; une grille dissoute s'en va avec elle. */
	private static final Map<BlockGrid, Placers> PLACERS = new WeakHashMap<>();
	/** Verdicts des stations jugées au tick du serveur {@link #verdictTick} (absent : pas encore jugée ; vide : permise). */
	private static final Map<VerdictKey, Optional<AutopilotStop>> VERDICTS = new HashMap<>();
	private static long verdictTick = Long.MIN_VALUE;

	/** Poseurs relevés d'une station, avec l'empreinte et le compteur de changements de poseur du relevé. */
	private record Placers(long stamp, long changes, Map<UUID, @Nullable String> names) {
	}

	/** Clé d'un verdict de station : la grille (identité), l'auteur, le propriétaire du drone, le tir ami. */
	private record VerdictKey(BlockGrid station, @Nullable UUID engager, @Nullable UUID droneOwner, boolean friendlyFire) {
	}

	private AutopilotTarget() {
	}

	/** Enregistrement ; à appeler une fois à l'initialisation du mod : tout est oublié à l'arrêt du serveur. */
	public static void register() {
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> clear());
	}

	/** Oublie poseurs et verdicts gardés (arrêt du serveur, tests). */
	public static void clear() {
		PLACERS.clear();
		VERDICTS.clear();
		verdictTick = Long.MIN_VALUE;
	}

	/** Stations lues en entier par {@link #vet} depuis le démarrage du serveur (tests et mesures). */
	public static long stationReads() {
		return stationReads;
	}

	/** Raison de couper un mode cible dont le verrou ne vaut plus ({@code status} : état relu ; null : plus aucun verrou). */
	public static AutopilotStop stopFor(TargetLock.@Nullable Status status) {
		if (status == null) {
			return AutopilotStop.NO_TARGET;
		}
		return switch (status) {
			case EXPIRED -> AutopilotStop.TARGET_EXPIRED;
			case LOST -> AutopilotStop.TARGET_LOST;
			case OTHER_LEVEL -> AutopilotStop.TARGET_OTHER_LEVEL;
			case TOO_FAR -> AutopilotStop.TARGET_TOO_FAR;
			case VALID, PENDING -> AutopilotStop.NO_TARGET;
		};
	}

	/**
	 * Refus d'engager le mode cible sur un verrou relu dans l'état {@code status} (null : aucun verrou), ou null s'il vaut. Un vaisseau
	 * dont les chunks ne sont pas chargés ({@link TargetLock.Status#PENDING}) est refusé à l'engagement : on ne peut pas juger s'il est
	 * du même équipage.
	 */
	public static AutopilotController.@Nullable Refusal refusalFor(TargetLock.@Nullable Status status) {
		if (status == null) {
			return AutopilotController.Refusal.NO_TARGET;
		}
		return switch (status) {
			case VALID -> null;
			case PENDING -> AutopilotController.Refusal.TARGET_PENDING;
			case EXPIRED -> AutopilotController.Refusal.TARGET_EXPIRED;
			case LOST -> AutopilotController.Refusal.TARGET_LOST;
			case OTHER_LEVEL -> AutopilotController.Refusal.TARGET_OTHER_LEVEL;
			case TOO_FAR -> AutopilotController.Refusal.TARGET_TOO_FAR;
		};
	}

	/** Refus d'engagement d'un verdict de {@link #vet}. */
	public static AutopilotController.Refusal refusalFor(AutopilotStop verdict) {
		return verdict == AutopilotStop.TARGET_SELF ? AutopilotController.Refusal.TARGET_SELF : AutopilotController.Refusal.TARGET_FRIENDLY;
	}

	/**
	 * Le drone {@code drone}, dont la commande {@code remote} est engagée par {@code engager} (joueur, ou propriétaire du bloc qui
	 * l'engage ; null : aucun), peut-il viser {@code lock} ? {@link AutopilotStop#TARGET_SELF} si la cible est dans la construction du
	 * drone, {@link AutopilotStop#TARGET_FRIENDLY} si c'est une grille du même équipage sans tir ami, null sinon. Le verrou doit valoir
	 * (vaisseau chargé) ; un vaisseau introuvable n'est pas jugé ici.
	 */
	public static @Nullable AutopilotStop vet(ServerLevel level, ShipEntity drone, RemoteControlBlockEntity remote, TargetLock lock,
			@Nullable UUID engager) {
		if (lock.kind() == TargetLock.Kind.SHIP) {
			ShipEntity target = lock.resolveShip(level);
			if (target == null) {
				return null;
			}
			if (target == drone || inConstruction(remote, target)) {
				return AutopilotStop.TARGET_SELF;
			}
			if (!WeaponSettings.friendlyFire && target.owner() != null
				&& crew(level, engager, drone, target.owner(), target.ownerName())) {
				return AutopilotStop.TARGET_FRIENDLY;
			}
			return null;
		}
		if (WeaponSettings.friendlyFire) {
			return null;
		}
		GridContext station = stationAt(level, lock);
		if (station == null) {
			return null;
		}
		return stationVerdict(level, station.grid(), engager, drone);
	}

	/**
	 * Verdict d'une station {@code station} visée par le drone {@code drone} pour {@code engager}, tir ami coupé : gardé pour le tick
	 * du serveur (revue finale, IMP-1), par grille, auteur, propriétaire du drone et tir ami.
	 */
	private static @Nullable AutopilotStop stationVerdict(ServerLevel level, BlockGrid station, @Nullable UUID engager, ShipEntity drone) {
		long tick = level.getServer().getTickCount();
		if (tick != verdictTick) {
			VERDICTS.clear();
			verdictTick = tick;
		}
		VerdictKey key = new VerdictKey(station, engager, drone.owner(), WeaponSettings.friendlyFire);
		Optional<AutopilotStop> kept = VERDICTS.get(key);
		if (kept != null) {
			return kept.orElse(null);
		}
		AutopilotStop verdict = null;
		for (Map.Entry<UUID, @Nullable String> placer : placers(station).entrySet()) {
			if (crew(level, engager, drone, placer.getKey(), placer.getValue())) {
				verdict = AutopilotStop.TARGET_FRIENDLY;
				break;
			}
		}
		VERDICTS.put(key, Optional.ofNullable(verdict));
		return verdict;
	}

	/**
	 * Poseurs des block entities de la station {@code station} (le premier nom connu de chacun) : relevés de nouveau seulement quand
	 * son empreinte ou le compteur des changements de poseur ont bougé (revue finale, IMP-1). Une station grandit ou perd un bloc à
	 * block entity : autre grille ou autre empreinte ; un poseur change ({@code /spacecraft owner}, transfert) : autre compteur.
	 */
	private static Map<UUID, @Nullable String> placers(BlockGrid station) {
		long stamp = GridIndexes.stamp(station);
		long changes = SEBlockEntity.placerChanges();
		Placers cached = PLACERS.get(station);
		if (cached != null && cached.stamp() == stamp && cached.changes() == changes) {
			return cached.names();
		}
		stationReads++;
		Map<UUID, @Nullable String> names = new LinkedHashMap<>();
		for (SEBlockEntity blockEntity : station.blockEntities()) {
			UUID placer = blockEntity.placer();
			if (placer != null && names.get(placer) == null) {
				names.put(placer, blockEntity.placerName());
			}
		}
		Map<UUID, @Nullable String> frozen = Collections.unmodifiableMap(names);
		PLACERS.put(station, new Placers(stamp, changes, frozen));
		return frozen;
	}

	/**
	 * Le vaisseau {@code ship} attaque-t-il déjà (revue finale, IMP-1) : une de ses commandes à distance, quelle qu'elle soit, est
	 * engagée en mode cible ? Le pilote automatique d'un vaisseau n'a qu'une commande engagée à la fois ({@code autopilotPos}).
	 */
	public static boolean attacking(@Nullable ShipEntity ship) {
		if (ship == null) {
			return false;
		}
		BlockPos pos = ship.control().autopilotPos();
		RemoteControlBlockEntity remote = pos == null ? null : AutopilotController.controlOf(ship, pos);
		return remote != null && remote.attacking();
	}

	/** {@code owner} est-il du même équipage que celui qui engage ou que le propriétaire du drone ? */
	private static boolean crew(ServerLevel level, @Nullable UUID engager, ShipEntity drone, UUID owner, @Nullable String ownerName) {
		return Crew.sameCrew(level, engager, null, owner, ownerName) || Crew.sameCrew(level, drone.owner(), drone.ownerName(), owner, ownerName);
	}

	/** Le vaisseau {@code target} est-il dans la construction de la commande (vaisseau amarré au drone) ? */
	private static boolean inConstruction(RemoteControlBlockEntity remote, ShipEntity target) {
		GridContext context = remote.gridContext();
		if (context == null) {
			return false;
		}
		for (GridContext member : ConstructResolver.contexts(context)) {
			if (member.ship().orElse(null) == target) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Grille du monde (station) du bloc visé par le verrou fixe {@code lock}, ou null (terrain, air, chunk non chargé) : le bloc touché
	 * par le balayage ({@link TargetLock#block}), recherche exacte (revue du lot 7 : plus de sondes de part et d'autre de la face, qui
	 * trouvaient aussi la grille voisine) ; un verrou sans bloc touché (pris avant, ou donné par ses coordonnées), le bloc qui contient
	 * son point.
	 */
	static @Nullable GridContext stationAt(ServerLevel level, TargetLock lock) {
		BlockPos pos = lock.block().orElseGet(() -> BlockPos.containing(lock.point()));
		if (!level.isLoaded(pos)) {
			return null;
		}
		StaticGridManager grids = StaticGridManager.get(level);
		return grids.gridAt(pos) != null ? grids.contextAt(pos) : null;
	}
}
