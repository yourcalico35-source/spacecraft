package com.spacecraft.grid.power;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Réseau électrique d'une grille, sans câbles (comme dans Space Engineers) : tout producteur,
 * consommateur ou stockage de la grille y participe. Logique pure, sans Minecraft, appelée
 * une fois par tick par l'hôte de la grille (gestionnaire de grilles statiques ou vaisseau).
 *
 * <p>Résolution :
 * <ol>
 *   <li>sources dans l'ordre : renouvelable, puis carburant, puis décharge des batteries ;</li>
 *   <li>consommateurs servis par {@link PowerPriority}, avec rationnement proportionnel dans la
 *       classe où l'énergie manque (satisfaction r ∈ [0, 1] identique pour toute la classe) ;</li>
 *   <li>le surplus (renouvelable puis carburant) recharge les batteries.</li>
 * </ol>
 * Les batteries se partagent décharge et recharge au prorata de ce que chacune peut fournir ou absorber.
 *
 * <p>Relevé par nœud (2026-12-22, terminal de grille) : à la demande et pour une seule résolution ({@link #requestReading},
 * {@link #reading}). Un réseau que personne ne regarde ne note rien et n'alloue rien de plus.
 */
public final class PowerNetwork {
	/** Durée d'un tick en heures (1 tick = 0,05 s), pour convertir MW en MWh. */
	public static final double TICK_HOURS = 0.05 / 3600.0;
	/** Tick d'une résolution sans horloge de jeu ({@link #resolve(double)}) : son relevé n'est jamais valable. */
	static final long NO_CLOCK = Long.MIN_VALUE;
	private static final double EPSILON = 1.0E-12;

	private final List<PowerProducer> producers = new ArrayList<>();
	private final List<PowerConsumer> consumers = new ArrayList<>();
	private final List<PowerStorage> storages = new ArrayList<>();
	private PowerReport lastReport = PowerReport.EMPTY;
	private boolean readingRequested;
	private @Nullable PowerReading reading;

	/**
	 * Inscrit un nœud selon les interfaces qu'il implémente (un même objet peut être plusieurs choses).
	 *
	 * @return vrai si le nœud participe au réseau
	 */
	public boolean add(Object node) {
		boolean added = false;
		if (node instanceof PowerProducer producer) {
			producers.add(producer);
			added = true;
		}
		if (node instanceof PowerConsumer consumer) {
			consumers.add(consumer);
			added = true;
		}
		if (node instanceof PowerStorage storage) {
			storages.add(storage);
			added = true;
		}
		return added;
	}

	/** Retire un nœud de toutes les listes où il figure (bloc retiré ou déchargé). */
	public void remove(Object node) {
		producers.remove(node);
		consumers.remove(node);
		storages.remove(node);
	}

	public boolean isEmpty() {
		return producers.isEmpty() && consumers.isEmpty() && storages.isEmpty();
	}

	public PowerReport lastReport() {
		return lastReport;
	}

	/** Consommateurs du réseau (vue non modifiable). */
	public List<PowerConsumer> consumers() {
		return Collections.unmodifiableList(consumers);
	}

	/** Producteurs du réseau (vue non modifiable). */
	public List<PowerProducer> producers() {
		return Collections.unmodifiableList(producers);
	}

	/** Stockages du réseau (vue non modifiable). */
	public List<PowerStorage> storages() {
		return Collections.unmodifiableList(storages);
	}

	// --- Relevé par nœud --------------------------------------------------------------------

	/** Demande un relevé à la prochaine résolution, et à elle seule. */
	public void requestReading() {
		readingRequested = true;
	}

	/** Un relevé est-il demandé et pas encore pris ? */
	public boolean readingRequested() {
		return readingRequested;
	}

	/** Relevé de la dernière résolution si elle date du tick de jeu {@code now} ou du précédent ; null s'il est périmé ou n'était pas demandé. */
	public @Nullable PowerReading reading(long now) {
		return reading != null && reading.valid(now) ? reading : null;
	}

	/**
	 * Relevé d'une résolution combinée ({@code PowerLinks}, comme {@link #adoptReport}) : gardé si ce réseau en avait demandé un, sinon
	 * oublié. La demande est consommée dans les deux cas.
	 */
	public void adoptReading(@Nullable PowerReading shared) {
		reading = readingRequested ? shared : null;
		readingRequested = false;
	}

	/**
	 * Réseau combiné de plusieurs grilles reliées par des connecteurs (P8_DESIGN §5.7) : simple concaténation des
	 * producteurs, consommateurs et stockages de chacune, O(nœuds). Reconstruit à chaque tick par {@code PowerLinks}.
	 */
	public static PowerNetwork combine(List<PowerNetwork> networks) {
		PowerNetwork combined = new PowerNetwork();
		for (PowerNetwork network : networks) {
			combined.producers.addAll(network.producers);
			combined.consumers.addAll(network.consumers);
			combined.storages.addAll(network.storages);
		}
		return combined;
	}

	/**
	 * Bilan d'une résolution combinée adopté par ce réseau (P8_DESIGN §5.7) : ses nœuds ont déjà été notifiés par le réseau
	 * combiné ; ce bilan devient {@link #lastReport()} (HUD, facteur d'énergie de la propulsion).
	 */
	public void adoptReport(PowerReport report) {
		lastReport = report;
	}

	/** Résout un tick standard. */
	public PowerReport resolve() {
		return resolve(TICK_HOURS);
	}

	/** Résout le réseau sur une durée {@code dtHours}, sans horloge de jeu (aucun relevé valable). */
	public PowerReport resolve(double dtHours) {
		return resolve(dtHours, NO_CLOCK);
	}

	/**
	 * Résout le réseau sur une durée {@code dtHours} et notifie chaque nœud. Le relevé par nœud est fait s'il était demandé, daté du
	 * tick de jeu {@code now} ; sinon celui de la résolution précédente est oublié (rien ne reste après la fermeture d'un terminal).
	 *
	 * @return le bilan, également conservé dans {@link #lastReport()}
	 */
	public PowerReport resolve(double dtHours, long now) {
		if (dtHours <= 0) {
			throw new IllegalArgumentException("dtHours doit être positif");
		}
		boolean noted = readingRequested;
		readingRequested = false;
		reading = null;
		if (isEmpty()) {
			// Grille sans nœud électrique (armures, convoyeurs, cargos) : rien à calculer ni à allouer.
			lastReport = PowerReport.EMPTY;
			return lastReport;
		}

		// 1. Offre disponible, par type de source.
		double renewableMax = 0;
		double fuelMax = 0;
		double[] available = noted ? new double[producers.size()] : null;
		int index = 0;
		for (PowerProducer producer : producers) {
			double output = Math.max(0, producer.availableOutput());
			if (available != null) {
				available[index++] = output;
			}
			if (producer.source() == PowerProducer.PowerSource.FUEL) {
				fuelMax += output;
			} else {
				renewableMax += output;
			}
		}

		int storageCount = storages.size();
		double[] batteryOut = new double[storageCount];
		double[] batteryIn = new double[storageCount];
		double batteryOutMax = 0;
		double batteryInMax = 0;
		double capacity = 0;
		for (int i = 0; i < storageCount; i++) {
			PowerStorage storage = storages.get(i);
			double current = clamp(storage.stored(), 0, storage.capacity());
			batteryOut[i] = Math.max(0, Math.min(storage.maxOutput(), current / dtHours));
			batteryIn[i] = Math.max(0, Math.min(storage.maxInput(), (storage.capacity() - current) / dtHours));
			batteryOutMax += batteryOut[i];
			batteryInMax += batteryIn[i];
			capacity += Math.max(0, storage.capacity());
		}

		// 2. Demande par classe, puis service par priorité.
		int priorities = PowerPriority.count();
		double[] demand = new double[priorities];
		// Demandes lues ici, multipliées par la satisfaction à la fin : la valeur du calcul, pas une relecture.
		double[] drawn = noted ? new double[consumers.size()] : null;
		index = 0;
		for (PowerConsumer consumer : consumers) {
			double asked = Math.max(0, consumer.demand());
			demand[consumer.priority().ordinal()] += asked;
			if (drawn != null) {
				drawn[index++] = asked;
			}
		}

		double remaining = renewableMax + fuelMax + batteryOutMax;
		double[] satisfaction = new double[priorities];
		for (int p = 0; p < priorities; p++) {
			if (demand[p] <= EPSILON) {
				satisfaction[p] = 1.0;
				continue;
			}
			double served = Math.min(demand[p], remaining);
			satisfaction[p] = clamp(served / demand[p], 0, 1);
			remaining = Math.max(0, remaining - served);
		}

		double consumed = 0;
		for (int p = 0; p < priorities; p++) {
			consumed += demand[p] * satisfaction[p];
		}

		// 3. Origine de l'énergie consommée : renouvelable, carburant, puis batteries.
		double renewableUsed = Math.min(renewableMax, consumed);
		double fuelUsed = Math.min(fuelMax, consumed - renewableUsed);
		double discharge = clamp(consumed - renewableUsed - fuelUsed, 0, batteryOutMax);

		// 4. Le surplus recharge les batteries (jamais en même temps qu'une décharge).
		double charge = 0;
		if (discharge <= EPSILON) {
			double surplusRenewable = renewableMax - renewableUsed;
			double surplusFuel = fuelMax - fuelUsed;
			charge = Math.min(surplusRenewable + surplusFuel, batteryInMax);
			double fromRenewable = Math.min(surplusRenewable, charge);
			renewableUsed += fromRenewable;
			fuelUsed += charge - fromRenewable;
		}

		// 5. Notifications.
		double storedAfter = 0;
		double[] flows = noted ? new double[storageCount] : null;
		for (int i = 0; i < storageCount; i++) {
			PowerStorage storage = storages.get(i);
			double flow = 0;
			if (discharge > EPSILON && batteryOutMax > EPSILON) {
				flow = -discharge * batteryOut[i] / batteryOutMax;
			} else if (charge > EPSILON && batteryInMax > EPSILON) {
				flow = charge * batteryIn[i] / batteryInMax;
			}
			double newStored = clamp(clamp(storage.stored(), 0, storage.capacity()) + flow * dtHours, 0, storage.capacity());
			storedAfter += newStored;
			if (flows != null) {
				flows[i] = flow;
			}
			storage.onStorageResolved(newStored, flow);
		}

		double renewableRatio = renewableMax > EPSILON ? renewableUsed / renewableMax : 0;
		double fuelRatio = fuelMax > EPSILON ? fuelUsed / fuelMax : 0;
		double[] produced = noted ? new double[producers.size()] : null;
		index = 0;
		for (PowerProducer producer : producers) {
			double ratio = producer.source() == PowerProducer.PowerSource.FUEL ? fuelRatio : renewableRatio;
			double output = Math.max(0, producer.availableOutput()) * ratio;
			if (produced != null) {
				produced[index++] = output;
			}
			producer.onOutput(output);
		}
		index = 0;
		for (PowerConsumer consumer : consumers) {
			double served = satisfaction[consumer.priority().ordinal()];
			if (drawn != null) {
				drawn[index++] *= served;
			}
			consumer.onPowerSupplied(served);
		}
		if (noted) {
			reading = new PowerReading(now, consumers, drawn, producers, produced, available, storages, flows);
		}

		lastReport = new PowerReport(renewableMax, fuelMax, batteryOutMax, renewableUsed, fuelUsed, discharge, charge,
			storedAfter, capacity, demand, satisfaction, producers.size(), consumers.size(), storageCount);
		return lastReport;
	}

	private static double clamp(double value, double min, double max) {
		return value < min ? min : Math.min(value, max);
	}
}
