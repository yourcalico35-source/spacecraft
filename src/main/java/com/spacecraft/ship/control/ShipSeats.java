package com.spacecraft.ship.control;

import com.spacecraft.ship.Occupancy;
import it.unimi.dsi.fastutil.ints.Int2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Postes de pilotage et sièges passagers d'un vaisseau, et leur occupation (occupant → siège, par identifiant d'entité).
 *
 * <p>Le serveur fait autorité et diffuse la table entière aux clients qui suivent le vaisseau ; l'ordre d'arrivée est
 * conservé : le premier assis à un poste est le pilote aux commandes ({@link #controllerId}). Rien n'est sauvegardé (un joueur qui
 * se déconnecte est descendu de son siège avant la sauvegarde).
 *
 * <p>Sièges passagers ({@link #addPassengerSeat}) : tenus à part des postes. Leur occupant est dans la table (place, vue, sortie,
 * transitions, HUD), mais n'est jamais le pilote aux commandes, quel que soit l'ordre d'arrivée, et ne le remplace pas s'il part. Un
 * vaisseau qui n'a que des sièges passagers n'est pas pilotable ({@link #hasControls}).
 *
 * <p>Le poste quitté n'est retenu que côté serveur, le temps du calcul de la position de sortie (même appel à
 * {@code stopRiding}) ; ce qui n'a pas été lu (passager retiré, mort, changé de dimension) est oublié au tick suivant
 * du vaisseau ({@link #forgetLastSeats()}).
 *
 * <p>Commandes à distance (REMOTE_CONTROL_DESIGN, D2 et D3) : postes sans siège, tenus à part ({@link #addRemoteControl}), et
 * pilote distant ({@link #setRemote} : identifiant d'entité du joueur et position de sa commande). Le commandant
 * ({@link #commanderId}) est le pilote assis aux commandes, sinon le pilote distant : il n'y en a jamais deux, la prise en main
 * étant refusée quand quelqu'un est assis aux commandes, et une assise aux commandes mettant fin à la session. Le pilote distant
 * reste sur le serveur : il n'entre ni dans {@link #occupantIds} ni dans {@code ShipSeatsPayload} (les autres clients ne le voient
 * pas comme un occupant).
 */
public final class ShipSeats {
	private static final long NONE = Long.MIN_VALUE;

	/** Positions locales (clés {@link BlockPos#asLong()}) des postes, ordre de découverte. */
	private final LongLinkedOpenHashSet cockpits = new LongLinkedOpenHashSet();
	/** Positions locales des sièges passagers opérationnels, ordre de découverte (serveur et client). */
	private final LongLinkedOpenHashSet passengerSeats = new LongLinkedOpenHashSet();
	/** Positions locales des commandes à distance opérationnelles, ordre de découverte (serveur et client). */
	private final LongLinkedOpenHashSet remoteControls = new LongLinkedOpenHashSet();
	/** Pilote distant (identifiant d'entité du joueur), ou -1 ; serveur seulement. */
	private int remoteId = -1;
	/** Commande à distance du pilote distant (clé {@link BlockPos#asLong()}), ou {@link #NONE}. */
	private long remotePos = NONE;
	private final Int2LongLinkedOpenHashMap seats = new Int2LongLinkedOpenHashMap();
	/** Dernier poste quitté par chaque passager, lu une fois pour calculer sa position de sortie (serveur). */
	private final Int2LongOpenHashMap lastSeats = new Int2LongOpenHashMap();
	/** Tick de jeu où chaque passager a pris son poste actuel (délai entre deux changements de poste, serveur). */
	private final Int2LongOpenHashMap seatedSince = new Int2LongOpenHashMap();

	public ShipSeats() {
		seats.defaultReturnValue(NONE);
		lastSeats.defaultReturnValue(NONE);
		seatedSince.defaultReturnValue(Long.MIN_VALUE);
	}

	// --- Postes ------------------------------------------------------------------------------------

	public void clearCockpits() {
		cockpits.clear();
	}

	/** Ajoute un poste ; un siège passager remplacé sur place par un poste n'en est plus un. */
	public void addCockpit(BlockPos pos) {
		passengerSeats.remove(pos.asLong());
		cockpits.add(pos.asLong());
	}

	/** Retire un poste ; renvoie l'identifiant de son occupant (à faire descendre), ou -1. */
	public int removeCockpit(BlockPos pos) {
		cockpits.remove(pos.asLong());
		return occupant(pos);
	}

	public boolean isCockpit(BlockPos pos) {
		return cockpits.contains(pos.asLong());
	}

	public int cockpitCount() {
		return cockpits.size();
	}

	/** Premier poste dans l'ordre de découverte, ou null. */
	public @Nullable BlockPos firstCockpit() {
		return cockpits.isEmpty() ? null : BlockPos.of(cockpits.firstLong());
	}

	/** Positions locales des postes, dans l'ordre de découverte (copie), comme {@link #remoteControlPositions}. */
	public List<BlockPos> cockpitPositions() {
		List<BlockPos> positions = new ArrayList<>(cockpits.size());
		for (LongIterator it = cockpits.iterator(); it.hasNext(); ) {
			positions.add(BlockPos.of(it.nextLong()));
		}
		return positions;
	}

	public @Nullable BlockPos firstFreeCockpit() {
		return firstFree(cockpits);
	}

	private @Nullable BlockPos firstFree(LongLinkedOpenHashSet positions) {
		LongIterator iterator = positions.iterator();
		while (iterator.hasNext()) {
			long key = iterator.nextLong();
			if (!seats.containsValue(key)) {
				return BlockPos.of(key);
			}
		}
		return null;
	}

	// --- Sièges passagers --------------------------------------------------------------------------

	public void clearPassengerSeats() {
		passengerSeats.clear();
	}

	/** Ajoute un siège passager ; un poste remplacé sur place par un siège passager n'en est plus un. */
	public void addPassengerSeat(BlockPos pos) {
		cockpits.remove(pos.asLong());
		passengerSeats.add(pos.asLong());
	}

	/** Retire un siège passager (son occupant est à faire descendre, comme d'un poste : {@link #removeCockpit}). */
	public void removePassengerSeat(BlockPos pos) {
		passengerSeats.remove(pos.asLong());
	}

	public boolean isPassengerSeat(BlockPos pos) {
		return passengerSeats.contains(pos.asLong());
	}

	public @Nullable BlockPos firstFreePassengerSeat() {
		return firstFree(passengerSeats);
	}

	/** Place où s'asseoir : un poste ou un siège passager. */
	public boolean isSeat(BlockPos pos) {
		return isCockpit(pos) || isPassengerSeat(pos);
	}

	// --- Commandes à distance (REMOTE_CONTROL_DESIGN, D3) ---------------------------------------------

	public void clearRemoteControls() {
		remoteControls.clear();
	}

	public void addRemoteControl(BlockPos pos) {
		remoteControls.add(pos.asLong());
	}

	/** Retire une commande à distance ; vrai si c'était celle du pilote distant (sa session doit finir). */
	public boolean removeRemoteControl(BlockPos pos) {
		long key = pos.asLong();
		remoteControls.remove(key);
		return remoteId != -1 && remotePos == key;
	}

	public boolean isRemoteControl(BlockPos pos) {
		return remoteControls.contains(pos.asLong());
	}

	public int remoteControlCount() {
		return remoteControls.size();
	}

	/**
	 * Positions locales des commandes à distance en état de marche, dans l'ordre de découverte (copie) : la liste des drones les lit
	 * ici plutôt que de parcourir les block entities (revue du lot 3, M-b).
	 */
	public List<BlockPos> remoteControlPositions() {
		List<BlockPos> positions = new ArrayList<>(remoteControls.size());
		for (LongIterator it = remoteControls.iterator(); it.hasNext(); ) {
			positions.add(BlockPos.of(it.nextLong()));
		}
		return positions;
	}

	/** Première commande à distance dans l'ordre de découverte, ou null. */
	public @Nullable BlockPos firstRemoteControl() {
		return remoteControls.isEmpty() ? null : BlockPos.of(remoteControls.firstLong());
	}

	/**
	 * Le vaisseau a-t-il de quoi être commandé : un poste ou une commande à distance (amortisseurs, membre de commande d'un groupe
	 * amarré) ?
	 */
	public boolean hasControls() {
		return !cockpits.isEmpty() || !remoteControls.isEmpty();
	}

	// --- Pilote distant (serveur) ---------------------------------------------------------------------

	/** Le joueur {@code entityId} prend la main depuis la commande à distance {@code pos} (serveur, {@code RemoteSessions}). */
	public void setRemote(int entityId, BlockPos pos) {
		Occupancy.changed();
		remoteId = entityId;
		remotePos = pos.asLong();
	}

	/** Fin de la session distante (serveur). */
	public void clearRemote() {
		if (remoteId != -1 || remotePos != NONE) {
			Occupancy.changed();
		}
		remoteId = -1;
		remotePos = NONE;
	}

	/** Pilote distant (identifiant d'entité), ou -1. */
	public int remoteId() {
		return remoteId;
	}

	/** Commande à distance du pilote distant, ou null. */
	public @Nullable BlockPos remotePos() {
		return remotePos == NONE ? null : BlockPos.of(remotePos);
	}

	/** Commandant : le pilote assis aux commandes ({@link #controllerId}), sinon le pilote distant ; -1 s'il n'y en a pas. */
	public int commanderId() {
		int controller = controllerId();
		return controller != -1 ? controller : remoteId;
	}

	/** Le vaisseau a-t-il un commandant, assis à un poste ou à distance ? Un passager n'en est pas un. */
	public boolean hasCommander() {
		return commanderId() != -1;
	}

	/** Quelqu'un occupe-t-il le vaisseau : un joueur assis, pilote ou passager, ou un pilote distant ? */
	public boolean isOccupied() {
		return !seats.isEmpty() || remoteId != -1;
	}

	// --- Occupation --------------------------------------------------------------------------------

	public @Nullable BlockPos seatOf(int entityId) {
		long key = seats.get(entityId);
		return key == NONE ? null : BlockPos.of(key);
	}

	/** Identifiant de l'occupant du poste, ou -1. */
	public int occupant(BlockPos pos) {
		long key = pos.asLong();
		for (Int2LongMap.Entry entry : seats.int2LongEntrySet()) {
			if (entry.getLongValue() == key) {
				return entry.getIntKey();
			}
		}
		return -1;
	}

	/** Place (poste ou siège passager) sans occupant ? */
	public boolean isFree(BlockPos pos) {
		return isSeat(pos) && !seats.containsValue(pos.asLong());
	}

	/** Assoit le passager au poste (serveur), au tick de jeu {@code gameTime}. */
	public void assign(int entityId, BlockPos pos, long gameTime) {
		Occupancy.changed();
		seats.put(entityId, pos.asLong());
		seatedSince.put(entityId, gameTime);
		lastSeats.remove(entityId);
	}

	/** Tick de jeu où le passager a pris son poste actuel, ou {@link Long#MIN_VALUE}. */
	public long seatedSince(int entityId) {
		return seatedSince.get(entityId);
	}

	/**
	 * Serveur : libère le siège de l'occupant ; renvoie ce siège ou null. {@code remember} : le retenir pour sa position de sortie
	 * ({@link #takeLastSeat}) ; faux pour un simple changement de siège. Le client n'appelle jamais ceci : son occupation est celle
	 * reçue du serveur ({@link #replaceOccupation}).
	 */
	public @Nullable BlockPos release(int entityId, boolean remember) {
		Occupancy.changed();
		long key = seats.remove(entityId);
		seatedSince.remove(entityId);
		if (key == NONE) {
			return null;
		}
		if (remember) {
			lastSeats.put(entityId, key);
		}
		return BlockPos.of(key);
	}

	/** Poste que le passager vient de quitter (une seule lecture), ou null. */
	public @Nullable BlockPos takeLastSeat(int entityId) {
		long key = lastSeats.remove(entityId);
		return key == NONE ? null : BlockPos.of(key);
	}

	/** Oublie les postes quittés non relus (passager retiré sans calcul de sortie) : à chaque tick serveur du vaisseau. */
	public void forgetLastSeats() {
		if (!lastSeats.isEmpty()) {
			lastSeats.clear();
		}
	}

	/**
	 * Pilote aux commandes : premier assis à un poste connu, ou -1. Jamais l'occupant d'un siège passager, ni celui d'un siège dont le
	 * type n'est pas encore connu (client qui a reçu la table avant les blocs du vaisseau).
	 */
	public int controllerId() {
		for (Int2LongMap.Entry entry : seats.int2LongEntrySet()) {
			if (cockpits.contains(entry.getLongValue())) {
				return entry.getIntKey();
			}
		}
		return -1;
	}

	public boolean isEmpty() {
		return seats.isEmpty();
	}

	public int[] occupantIds() {
		return seats.keySet().toIntArray();
	}

	public long[] occupiedSeats() {
		return seats.values().toLongArray();
	}

	/** Client : remplace la table par celle reçue du serveur. */
	public void replaceOccupation(int[] entityIds, long[] positions) {
		Occupancy.changed();
		seats.clear();
		for (int i = 0; i < Math.min(entityIds.length, positions.length); i++) {
			seats.put(entityIds[i], positions[i]);
		}
	}

	public void clearOccupation() {
		Occupancy.changed();
		seats.clear();
		lastSeats.clear();
		seatedSince.clear();
	}
}
