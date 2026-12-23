package com.spacecraft.remote;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.Crew;
import com.spacecraft.logic.GridIndexes;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.ship.ShipOwnership;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Liaison par antenne (REMOTE_CONTROL_DESIGN, D4 et D13) : une construction ({@link Construct} : un vaisseau et ce qui lui est
 * relié, ou une station et ce qui y est amarré) couvre une position si l'une de ses antennes est active (en marche, fonctionnelle,
 * alimentée : {@link #active}) et que sa portée atteint cette position.
 *
 * <p>Aucune antenne ne sert de relais : la position mesurée est toujours celle du corps du joueur, et seule la construction visée
 * compte (ni l'antenne du joueur, ni celle de son vaisseau, ni celle d'un tiers). Le joueur n'a pas besoin d'antenne. Seules les
 * antennes de l'équipage du joueur relient ({@link #trusted}) : caméras liées (revue du lot 6B, I-6) et drones (revue du lot 7, I-f) ;
 * l'antenne d'un tiers amarré n'est pas un relais.
 *
 * <p>Coût : la liste des antennes d'une construction est gardée en cache et refaite seulement au délai de
 * {@value #REFRESH_TICKS} ticks, quand l'ensemble de ses grilles membres change (amarrage, désamarrage, grille remplacée : une
 * comparaison d'identités, en O(membres)) ou quand une antenne de la liste est retirée (revue du lot 2, M-3) : un chantier qui pose
 * et retire des blocs à chaque tick ne la refait plus. Une antenne posée entre-temps compte au plus {@value #REFRESH_TICKS} ticks
 * plus tard. L'état (marche, énergie) et la portée de chaque antenne sont relus à chaque appel, ainsi que sa position monde
 * (vaisseau en mouvement). Les listes périmées sont retirées à chaque liste refaite, et tout le cache est vidé quand il ne reste
 * aucune session ({@link #clearIfAny}, M-4) : il ne retient pas les grilles disparues.
 *
 * <p>Une liste refaite ne parcourt plus les block entities des grilles inchangées (revue du lot 8, I-5) : les antennes de chaque
 * grille sont gardées pour son empreinte ({@link GridIndexes#stamp}, comme les caméras de {@code CameraDirectory}), tant qu'aucune
 * n'est retirée, par clés et références faibles (une grille ou une antenne disparue n'est pas retenue). Ce relevé par grille survit au
 * vidage sans session : la première liste des caméras après un temps sans session ne relit pas toutes les constructions. Thread du
 * serveur.
 */
public final class AntennaLink {
	/** Délai au-delà duquel la liste des antennes d'une construction est refaite (ticks). */
	public static final int REFRESH_TICKS = 100;

	/** Antenne d'une construction : contexte de sa grille (position monde) et block entity. */
	private record Antenna(GridContext context, TransmitterBlockEntity transmitter) {
	}

	/** Antennes d'une construction relevées au tick {@code tick}, pour ses grilles membres {@code members} (identités). */
	private record Cached(List<BlockGrid> members, long tick, List<Antenna> antennas) {
	}

	/** Par grille racine de la construction (identité). Les antennes tiennent leur grille : élagué à chaque liste refaite. */
	private static final Map<BlockGrid, Cached> CACHE = new IdentityHashMap<>();
	/** Antennes d'une grille relevées pour son empreinte {@code stamp} ({@link GridIndexes#stamp}), en références faibles. */
	private record GridAntennas(long stamp, List<WeakReference<TransmitterBlockEntity>> antennas) {
	}

	/** Par grille (clés faibles, antennes en références faibles : rien n'y retient une grille), vidé à l'arrêt du serveur. */
	private static final Map<BlockGrid, GridAntennas> GRID_ANTENNAS = new WeakHashMap<>();
	/** Listes d'antennes refaites (tests). */
	private static long rebuilds;
	/** Grilles dont les block entities ont été parcourues pour trouver leurs antennes (tests). */
	private static long gridScans;

	private AntennaLink() {
	}

	public static void initialize() {
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			CACHE.clear();
			GRID_ANTENNAS.clear();
		});
	}

	/**
	 * Une antenne active de la construction de {@code source} (la grille du drone et ce qui lui est relié, {@link Construct})
	 * couvre-t-elle {@code position} (monde, même niveau que la construction) ? Vrai si la distance de l'antenne (centre de sa case)
	 * à la position est au plus sa portée. Seules les grilles membres sont parcourues ({@link ConstructResolver#contexts}), sans
	 * leurs index de blocs.
	 */
	public static boolean covers(GridContext source, Vec3 position) {
		return covers(ConstructResolver.contexts(source), position);
	}

	/**
	 * Comme {@link #covers(GridContext, Vec3)}, pour les grilles membres déjà résolues ({@link ConstructResolver#contexts}, la source
	 * en premier) : la liste des drones lit la construction avant de mesurer la portée (revue du lot 3, M-b et M-d).
	 */
	public static boolean covers(List<GridContext> members, Vec3 position) {
		for (Antenna antenna : antennas(members)) {
			TransmitterBlockEntity transmitter = antenna.transmitter();
			if (!active(antenna)) {
				continue;
			}
			double range = transmitter.range();
			Vec3 at = antenna.context().toWorld(Vec3.atCenterOf(transmitter.gridPos()));
			if (at.distanceToSqr(position) <= range * range) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Portée (m) de l'antenne active de la construction de {@code source} qui couvre {@code position} avec la plus grande marge
	 * (portée − distance), ou −1 si aucune ne la couvre ({@link #covers} faux). Même parcours que {@link #covers}, sans arrêt à la
	 * première antenne : c'est la portée affichée au pilote distant (barre de signal, lot 4).
	 */
	public static int coveringRange(GridContext source, Vec3 position) {
		return coveringRange(ConstructResolver.contexts(source), position);
	}

	/**
	 * Comme {@link #coveringRange(GridContext, Vec3)}, pour les grilles membres déjà résolues ({@link ConstructResolver#contexts}, la
	 * source en premier) : un drone amarré à une station est joignable par l'antenne de la station (correction de la revue du lot 3,
	 * M-d).
	 */
	public static int coveringRange(List<GridContext> members, Vec3 position) {
		Coverage coverage = coverage(members, position);
		return coverage == null ? -1 : coverage.range();
	}

	/** Antenne qui couvre une position : sa portée (m, arrondie) et sa distance à la position (m). */
	public record Coverage(int range, double distance) {
	}

	/**
	 * Antenne de la construction de {@code source} qui couvre {@code position} avec la plus grande marge, ou null : sa portée et sa
	 * distance, la mesure que montre le panneau du pilote distant (distance, barre de signal ; revue du lot 4).
	 */
	public static @Nullable Coverage coverage(GridContext source, Vec3 position) {
		return coverage(ConstructResolver.contexts(source), position);
	}

	/** Comme {@link #coverage(GridContext, Vec3)}, pour les grilles membres déjà résolues (la source en premier). */
	public static @Nullable Coverage coverage(List<GridContext> members, Vec3 position) {
		Covering covering = covering(members, position);
		return covering == null ? null : new Coverage(covering.range(), covering.distance());
	}

	/**
	 * Comme {@link #coverage(GridContext, Vec3)}, pour le joueur {@code viewer} : seules les antennes de son équipage relient (revue du
	 * lot 7, I-f : sessions distantes, comme les caméras liées).
	 */
	public static @Nullable Coverage coverage(GridContext source, Vec3 position, ServerPlayer viewer) {
		Covering covering = covering(ConstructResolver.contexts(source), position, viewer);
		return covering == null ? null : new Coverage(covering.range(), covering.distance());
	}

	/**
	 * Antenne qui couvre une position (lot 6B, caméras liées) : contexte de sa grille, block entity (nom de la station), portée (m,
	 * arrondie) et distance à la position (m).
	 */
	public record Covering(GridContext context, TransmitterBlockEntity antenna, int range, double distance) {
	}

	/**
	 * Antenne active de la construction de grilles membres {@code members} (la source en premier) qui couvre {@code position} avec la
	 * plus grande marge (portée − distance), ou null. Même parcours que {@link #covers}.
	 */
	public static @Nullable Covering covering(List<GridContext> members, Vec3 position) {
		return covering(members, position, null);
	}

	/**
	 * Comme {@link #covering(List, Vec3)}, pour les vues liées du joueur {@code viewer} (null : toutes les antennes) : seules les antennes
	 * des grilles de son équipage servent de liaison (revue du lot 6B, I-6 ; {@link #trusted}). L'antenne d'un tiers amarré n'est pas un
	 * relais : on n'apprend ni le nom ni la portée de son vaisseau ou de sa station.
	 */
	public static @Nullable Covering covering(List<GridContext> members, Vec3 position, @Nullable ServerPlayer viewer) {
		Antenna best = null;
		double bestRange = -1.0;
		double bestDistance = 0.0;
		double bestMargin = Double.NEGATIVE_INFINITY;
		for (Antenna antenna : antennas(members)) {
			TransmitterBlockEntity transmitter = antenna.transmitter();
			if (!active(antenna) || viewer != null && !trusted(viewer, antenna.context(), transmitter)) {
				continue;
			}
			double range = transmitter.range();
			double distance = antenna.context().toWorld(Vec3.atCenterOf(transmitter.gridPos())).distanceTo(position);
			if (distance <= range && range - distance > bestMargin) {
				bestMargin = range - distance;
				bestRange = range;
				bestDistance = distance;
				best = antenna;
			}
		}
		return best == null ? null : new Covering(best.context(), best.transmitter(), (int) Math.round(bestRange), bestDistance);
	}

	/**
	 * Contrôle d'une vue liée (lot 6B) : l'antenne {@code previous} qui reliait la caméra de la grille {@code camera} relie-t-elle encore
	 * {@code position} ? Seulement si elle est sur la grille même de la caméra ou sur une grille reliée directement à elle (donc de sa
	 * construction, sans résoudre tous ses membres : {@link ConstructResolver#linkedDirectly} ; vaisseau amarré à la station qui porte
	 * l'antenne), toujours dans la même grille, de l'équipage, active et à portée : sa mesure relue (distance, portée) ; sinon null, et
	 * l'appelant relit toute la construction ({@link #covering}). Le corps est immobile pendant la vue : l'antenne qui reliait reste la
	 * bonne, sauf caméra en mouvement, où seule la marge affichée peut être moins bonne.
	 */
	public static @Nullable Covering recheck(@Nullable Covering previous, GridContext camera, Vec3 position, ServerPlayer viewer) {
		return previous != null && linksStill(previous, camera) && trusted(viewer, previous.context(), previous.antenna())
			? remeasure(previous, position) : null;
	}

	/**
	 * Première moitié de {@link #recheck}, sans le jugement de l'équipage ({@link #trusted}, que l'appelant garde comme ses droits :
	 * revue du lot 7, I-c) : l'antenne {@code previous} est-elle encore sur la grille de la caméra {@code camera} ou sur une grille reliée
	 * directement à elle, dans la même grille, et active ?
	 */
	public static boolean linksStill(Covering previous, GridContext camera) {
		if (previous.context().grid() != camera.grid() && !ConstructResolver.linkedDirectly(camera, previous.context().grid())) {
			return false;
		}
		return stillActive(previous);
	}

	/**
	 * L'antenne {@code previous} est-elle toujours dans la même grille, et active ? Sans regarder la liaison des grilles : pour
	 * l'appelant qui sait la construction inchangée (table des liens du niveau inchangée, revue du lot 7, I-b).
	 */
	public static boolean stillActive(Covering previous) {
		TransmitterBlockEntity transmitter = previous.antenna();
		return transmitter.gridContext() == previous.context() && active(previous.context(), transmitter);
	}

	/** Seconde moitié de {@link #recheck} : mesure relue de l'antenne {@code previous} (distance, portée), ou null hors de portée. */
	public static @Nullable Covering remeasure(Covering previous, Vec3 position) {
		TransmitterBlockEntity transmitter = previous.antenna();
		double range = transmitter.range();
		double distance = previous.context().toWorld(Vec3.atCenterOf(transmitter.gridPos())).distanceTo(position);
		return distance <= range ? new Covering(previous.context(), transmitter, (int) Math.round(range), distance) : null;
	}

	/**
	 * L'antenne {@code transmitter} de la grille {@code context} peut-elle relier {@code viewer} (revue du lot 6B, I-6) ? Son
	 * propriétaire effectif ({@link GridOwners#ownerOf} : celui du vaisseau, ou le poseur de l'antenne sur une station) est de l'équipage
	 * du joueur ({@link Crew#isCrew}). Sans propriétaire : seulement sans protection des biens (solo, LAN), comme une caméra sans
	 * propriétaire (Q3). Un opérateur passe, comme pour les droits (revue du lot 7, I-f : il prend en main le drone d'autrui).
	 */
	public static boolean trusted(ServerPlayer viewer, GridContext context, TransmitterBlockEntity transmitter) {
		return trustedOwner(viewer, GridOwners.ownerOf(context, transmitter), GridOwners.ownerNameOf(context, transmitter));
	}

	/**
	 * Une antenne de propriétaire effectif {@code owner} (null : aucun) peut-elle relier {@code viewer} ? Même règle que
	 * {@link #trusted}, pour une antenne connue par le registre GPS (porteur d'un drone : son propriétaire de vaisseau).
	 */
	public static boolean trustedOwner(ServerPlayer viewer, @Nullable UUID owner, @Nullable String ownerName) {
		// La protection ne compte que sans propriétaire : lue seulement alors.
		return trustedOwner(viewer, owner, ownerName, owner == null && ShipOwnership.protectionActive(viewer.level().getServer()));
	}

	/**
	 * Seule règle de confiance des antennes (revue du lot 8, I-3 : drones, liste des caméras, stations lointaines, vues liées) : un
	 * opérateur passe, comme pour les droits ({@code TargetRights}, OWNERSHIP §2.6) ; sinon un propriétaire de l'équipage de
	 * {@code viewer} ({@link Crew#isCrew}) ; sans propriétaire, seulement sans protection des biens ({@code protection}, déjà lue par
	 * l'appelant).
	 */
	public static boolean trustedOwner(ServerPlayer viewer, @Nullable UUID owner, @Nullable String ownerName, boolean protection) {
		if (ShipOwnership.isOperator(viewer)) {
			// Les opérateurs passent, comme pour les droits (TargetRights) : prise en main d'un drone d'autrui comprise.
			return true;
		}
		if (owner == null) {
			return !protection;
		}
		return Crew.isCrew(viewer, owner, ownerName, viewer.level());
	}

	/**
	 * Antenne active ? À bord, son état au dernier tick du vaisseau ({@link TransmitterBlockEntity#isActive} : un vaisseau figé garde
	 * son dernier état) ; sur une station, l'état relu à l'instant ({@link TransmitterBlockEntity#isActiveNow}) : une station chargée
	 * sans simulation est figée, son antenne ne tique pas et garde son dernier état résolu (lot 6B ; revue du lot 6B, BL-1).
	 */
	private static boolean active(Antenna antenna) {
		return active(antenna.context(), antenna.transmitter());
	}

	private static boolean active(GridContext context, TransmitterBlockEntity transmitter) {
		if (transmitter.isRemoved()) {
			return false;
		}
		return context.ship().isEmpty() ? transmitter.isActiveNow() : transmitter.isActive();
	}

	/** Listes d'antennes refaites depuis le démarrage (tests). */
	public static long rebuilds() {
		return rebuilds;
	}

	/** Antennes de la construction de grilles membres {@code contexts} (la racine en premier). */
	private static List<Antenna> antennas(List<GridContext> contexts) {
		BlockGrid root = contexts.getFirst().grid();
		long now = contexts.getFirst().level().getGameTime();
		Cached cached = CACHE.get(root);
		if (cached != null && fresh(cached, now) && sameMembers(cached.members(), contexts) && noneRemoved(cached.antennas())) {
			return cached.antennas();
		}
		List<BlockGrid> members = new ArrayList<>(contexts.size());
		List<Antenna> antennas = new ArrayList<>();
		for (GridContext context : contexts) {
			members.add(context.grid());
			for (TransmitterBlockEntity transmitter : antennasOf(context.grid())) {
				antennas.add(new Antenna(context, transmitter));
			}
		}
		List<Antenna> frozen = List.copyOf(antennas);
		CACHE.values().removeIf(old -> !fresh(old, now));
		CACHE.put(root, new Cached(members, now, frozen));
		rebuilds++;
		return frozen;
	}

	/**
	 * Antennes de la grille {@code grid}, relevées de nouveau quand son empreinte change ({@link GridIndexes#stamp} : à bord, la version
	 * de l'hôte bouge à chaque ajout ou retrait ; une grille statique ne gagne jamais de block entity après sa construction, elle ne fait
	 * que rétrécir : un bloc retiré ou déchargé en est détaché, et sa taille change) ou qu'une antenne gardée est retirée (filet) :
	 * revue du lot 8, I-5 ; revue finale, M-6.
	 */
	private static List<TransmitterBlockEntity> antennasOf(BlockGrid grid) {
		long stamp = GridIndexes.stamp(grid);
		GridAntennas cached = GRID_ANTENNAS.get(grid);
		if (cached != null && cached.stamp() == stamp) {
			List<TransmitterBlockEntity> kept = new ArrayList<>(cached.antennas().size());
			for (WeakReference<TransmitterBlockEntity> reference : cached.antennas()) {
				TransmitterBlockEntity transmitter = reference.get();
				if (transmitter == null || transmitter.isRemoved()) {
					kept = null;
					break;
				}
				kept.add(transmitter);
			}
			if (kept != null) {
				return kept;
			}
		}
		List<TransmitterBlockEntity> found = new ArrayList<>();
		List<WeakReference<TransmitterBlockEntity>> references = new ArrayList<>();
		for (SEBlockEntity blockEntity : grid.blockEntities()) {
			if (blockEntity instanceof TransmitterBlockEntity transmitter && !transmitter.isRemoved()
				&& transmitter.kind() == TransmitterKind.ANTENNA) {
				found.add(transmitter);
				references.add(new WeakReference<>(transmitter));
			}
		}
		GRID_ANTENNAS.put(grid, new GridAntennas(stamp, List.copyOf(references)));
		gridScans++;
		return found;
	}

	/** Grilles parcourues pour trouver leurs antennes depuis le démarrage (tests). */
	public static long gridScans() {
		return gridScans;
	}

	/** Liste relevée il y a moins de {@value #REFRESH_TICKS} ticks (et pas dans le futur : temps de jeu remis en arrière). */
	private static boolean fresh(Cached cached, long now) {
		return now >= cached.tick() && now - cached.tick() < REFRESH_TICKS;
	}

	/** La liste des antennes de la construction de racine {@code source} est-elle en cache (tests de la revue du lot 3, M-b) ? */
	public static boolean isCached(GridContext source) {
		return CACHE.containsKey(source.grid());
	}

	/** Listes gardées en cache (tests). */
	public static int cached() {
		return CACHE.size();
	}

	/**
	 * Vide le cache s'il n'est pas vide (revue du lot 2, M-4) : appelé au tick quand il ne reste aucune session, il ne retient alors
	 * aucune grille. Une lecture sinon.
	 */
	public static void clearIfAny() {
		if (!CACHE.isEmpty()) {
			CACHE.clear();
		}
	}

	/** Mêmes grilles membres, dans le même ordre (identités) ? Une grille refaite (statique : topologie changée) compte pour neuve. */
	private static boolean sameMembers(List<BlockGrid> grids, List<GridContext> contexts) {
		if (grids.size() != contexts.size()) {
			return false;
		}
		for (int i = 0; i < grids.size(); i++) {
			if (grids.get(i) != contexts.get(i).grid()) {
				return false;
			}
		}
		return true;
	}

	/** Aucune antenne de la liste retirée (cassée, déchargée, sa grille scindée) ? */
	private static boolean noneRemoved(List<Antenna> antennas) {
		for (Antenna antenna : antennas) {
			if (antenna.transmitter().isRemoved()) {
				return false;
			}
		}
		return true;
	}
}
