package com.spacecraft.remote.camera;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Partage des places de balayage d'un tick du serveur ({@link CameraScan}, revue du lot 8, I-1 ; revue finale, M-1). Au plus
 * {@code maxPerTick} balayages par tick ; les automatismes (programmes, minuteries, tout bloc qui agit) en prennent au plus
 * {@code maxAutomatedPerTick}, et au plus {@code maxAutomatedPerOwner} par propriétaire (un seau commun pour les blocs sans
 * propriétaire) ; les joueurs ont toutes les places libres.
 *
 * <p>Équité entre propriétaires d'automatismes (revue finale, M-1) : sans elle, les premiers servis de chaque tick (ordre fixe des
 * blocs) prenaient toute la part des automatismes, tick après tick, et les autres n'en avaient jamais. Un propriétaire refusé faute
 * de place commune entre dans un tourniquet, à la fin ; au tick suivant, les {@code maxAutomatedPerTick} premiers du tourniquet sont
 * prioritaires : une place de la part des automatismes est gardée à chacun d'eux jusqu'à ce qu'il l'ait prise. Servi, un
 * propriétaire sort du tourniquet ; refusé de nouveau, il y revient, à la fin. Seuls les refusés du tick précédent gardent leur place
 * (un automatisme arrêté n'en retient aucune). Un refus par la part du propriétaire lui-même (il a déjà eu la sienne) ne le met pas
 * dans le tourniquet. Les joueurs ne sont pas concernés.
 *
 * <p>Logique pure, sans Minecraft, testée en JUnit ({@code ScanShareTest}). Thread du serveur.
 */
public final class ScanShare {
	/** Seau des automatismes sans propriétaire (une seule part pour tous). */
	private static final Object NO_OWNER = new Object();

	private final int maxPerTick;
	private final int maxAutomatedPerTick;
	private final int maxAutomatedPerOwner;
	private long countedTick = Long.MIN_VALUE;
	private int countedScans;
	private int automatedScans;
	private final Map<Object, Integer> ownerScans = new HashMap<>();
	/** Tourniquet : propriétaires refusés faute de place, dans l'ordre d'arrivée, avec le tick de leur dernier refus. */
	private final LinkedHashMap<Object, Long> waiting = new LinkedHashMap<>();
	/** Prioritaires de ce tick (les premiers du tourniquet au début du tick) et ceux d'entre eux déjà servis. */
	private final List<Object> priority = new ArrayList<>();
	private final Set<Object> served = new HashSet<>();

	public ScanShare(int maxPerTick, int maxAutomatedPerTick, int maxAutomatedPerOwner) {
		this.maxPerTick = maxPerTick;
		this.maxAutomatedPerTick = maxAutomatedPerTick;
		this.maxAutomatedPerOwner = maxAutomatedPerOwner;
	}

	/**
	 * Réserve une place au tick {@code tick} : pour un joueur ({@code automated} faux), toute place libre du plafond ; pour un
	 * automatisme du propriétaire {@code owner} (null : sans propriétaire), une place de sa part, hors de celles gardées aux
	 * prioritaires du tourniquet qui ne l'ont pas encore prise. Faux si refusée.
	 */
	public boolean take(long tick, boolean automated, @Nullable UUID owner) {
		if (automated && refusesAutomated(tick, owner)) {
			return false;
		}
		roll(tick);
		if (countedScans >= maxPerTick) {
			return false;
		}
		if (automated) {
			Object key = key(owner);
			ownerScans.merge(key, 1, Integer::sum);
			automatedScans++;
			served.add(key);
			waiting.remove(key);
		}
		countedScans++;
		return true;
	}

	/**
	 * Un automatisme du propriétaire {@code owner} serait-il refusé au tick {@code tick} ? Refusé faute de place commune (plafond, part
	 * des automatismes ou places gardées aux prioritaires), il entre dans le tourniquet, comme par {@link #take} : un refus au moment
	 * de {@code act} compte pour l'équité. Refusé par sa propre part, non.
	 */
	public boolean refusesAutomated(long tick, @Nullable UUID owner) {
		roll(tick);
		Object key = key(owner);
		if (ownerScans.getOrDefault(key, 0) >= maxAutomatedPerOwner) {
			return true;
		}
		if (countedScans >= maxPerTick || automatedScans + reservedFor(key) >= maxAutomatedPerTick) {
			queue(key, tick);
			return true;
		}
		return false;
	}

	/** Places encore libres au tick {@code tick} pour un joueur (toutes celles du plafond). */
	public int slotsLeft(long tick) {
		return tick != countedTick ? maxPerTick : maxPerTick - countedScans;
	}

	/**
	 * Places encore permises au tick {@code tick} à un automatisme du propriétaire {@code owner} : le plus petit des places libres du
	 * plafond, de la part des automatismes (moins celles gardées aux autres prioritaires) et de celle du propriétaire.
	 */
	public int automatedSlotsLeft(long tick, @Nullable UUID owner) {
		roll(tick);
		Object key = key(owner);
		int ownerLeft = maxAutomatedPerOwner - ownerScans.getOrDefault(key, 0);
		int automatedLeft = maxAutomatedPerTick - automatedScans - reservedFor(key);
		return Math.max(0, Math.min(maxPerTick - countedScans, Math.min(automatedLeft, ownerLeft)));
	}

	/** Le propriétaire {@code owner} attend-il dans le tourniquet (tests) ? */
	public boolean waiting(@Nullable UUID owner) {
		return waiting.containsKey(key(owner));
	}

	/** Oublie tout (arrêt du serveur). */
	public void clear() {
		countedTick = Long.MIN_VALUE;
		countedScans = 0;
		automatedScans = 0;
		ownerScans.clear();
		waiting.clear();
		priority.clear();
		served.clear();
	}

	/** Compteurs remis à zéro au premier appel d'un nouveau tick ; prioritaires tirés du tourniquet. */
	private void roll(long tick) {
		if (tick == countedTick) {
			return;
		}
		countedTick = tick;
		countedScans = 0;
		automatedScans = 0;
		ownerScans.clear();
		served.clear();
		priority.clear();
		waiting.values().removeIf(last -> last < tick - 1 || last > tick);
		for (Object key : waiting.keySet()) {
			if (priority.size() >= maxAutomatedPerTick) {
				break;
			}
			priority.add(key);
		}
	}

	/** Places de la part des automatismes gardées aux prioritaires de ce tick pas encore servis, autres que {@code key}. */
	private int reservedFor(Object key) {
		int reserved = 0;
		for (Object waiter : priority) {
			if (!served.contains(waiter) && !waiter.equals(key)) {
				reserved++;
			}
		}
		return reserved;
	}

	/** Refus faute de place commune : entre dans le tourniquet (à la fin s'il n'y était pas, sinon il garde sa place). */
	private void queue(Object key, long tick) {
		waiting.put(key, tick);
	}

	private static Object key(@Nullable UUID owner) {
		return owner == null ? NO_OWNER : owner;
	}
}
