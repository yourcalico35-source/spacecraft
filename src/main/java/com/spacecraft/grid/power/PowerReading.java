package com.spacecraft.grid.power;

import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import java.util.List;

/**
 * Relevé immuable d'une résolution de {@link PowerNetwork}, nœud par nœud (2026-12-22, onglet « Énergie » du terminal de grille) :
 * ce que chacun a vraiment tiré, produit ou échangé, là où {@link PowerReport} ne donne que des sommes par classe. Créé seulement
 * à la demande ({@link PowerNetwork#requestReading}), avec les valeurs qui ont servi au calcul : relire les nœuds après coup donnerait
 * autre chose (un réacteur vient de brûler son combustible, une machine a changé d'activité).
 *
 * <p>Horodaté comme {@link SuppliedPower}, avec la même règle : il ne vaut que pour le tick de la résolution et le suivant. Réseau
 * combiné de grilles reliées ({@code PowerLinks}) : un seul relevé, qui contient les nœuds de toutes ; à chacun d'y lire les siens.
 * Nœud absent : 0. Puissances en MW. Logique pure, sans Minecraft.
 */
public final class PowerReading {
	private final long tick;
	private final Reference2DoubleOpenHashMap<PowerConsumer> drawn;
	private final Reference2DoubleOpenHashMap<PowerProducer> produced;
	private final Reference2DoubleOpenHashMap<PowerProducer> available;
	private final Reference2DoubleOpenHashMap<PowerStorage> flows;

	/** Tableaux parallèles aux listes de nœuds, remplis par la résolution du tick de jeu {@code tick}. */
	PowerReading(long tick, List<PowerConsumer> consumers, double[] drawn, List<PowerProducer> producers, double[] produced, double[] available,
		List<PowerStorage> storages, double[] flows) {
		this.tick = tick;
		this.drawn = table(consumers, drawn);
		this.produced = table(producers, produced);
		this.available = table(producers, available);
		this.flows = table(storages, flows);
	}

	/** Par identité : deux nœuds égaux au sens de {@code equals} restent deux nœuds. */
	private static <T> Reference2DoubleOpenHashMap<T> table(List<T> nodes, double[] values) {
		Reference2DoubleOpenHashMap<T> table = new Reference2DoubleOpenHashMap<>(nodes.size());
		for (int i = 0; i < values.length; i++) {
			table.put(nodes.get(i), values[i]);
		}
		return table;
	}

	/** La résolution date-t-elle du tick {@code now} ou du précédent ? Jamais pour une résolution sans horloge. */
	public boolean valid(long now) {
		return tick != PowerNetwork.NO_CLOCK && now >= tick && now - tick <= SuppliedPower.VALIDITY_TICKS;
	}

	/** Puissance reçue par le consommateur : sa demande × la satisfaction de sa classe. */
	public double drawn(PowerConsumer consumer) {
		return drawn.getDouble(consumer);
	}

	/** Puissance prélevée sur le producteur. */
	public double produced(PowerProducer producer) {
		return produced.getDouble(producer);
	}

	/** Puissance que le producteur pouvait fournir à cette résolution, avant d'y brûler son combustible. */
	public double available(PowerProducer producer) {
		return available.getDouble(producer);
	}

	/** Flux du stockage : positif en charge, négatif en décharge. */
	public double flow(PowerStorage storage) {
		return flows.getDouble(storage);
	}
}
