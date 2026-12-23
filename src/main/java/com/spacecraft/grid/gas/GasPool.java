package com.spacecraft.grid.gas;

import java.util.List;

/**
 * Gaz d'un réseau de convoyeurs : vue transitoire sur les {@link GasNode} reliés, reconstruite avec la grille (rien
 * n'est persisté dans la grille, le stock vit dans les block entities). Logique pure, sans Minecraft.
 *
 * <ul>
 *   <li>extraction : d'abord les tampons des générateurs (priorité 0), puis les réservoirs au prorata de leur contenu ;</li>
 *   <li>insertion : vers les nœuds qui acceptent le gaz (réservoirs), au prorata de leur place libre.</li>
 * </ul>
 * Les deux conservent la somme (ce qui est extrait ou inséré est exactement ce qui sort ou entre des nœuds) et ne
 * laissent jamais de stock négatif ni au-delà de la capacité. Un nœud retiré est ignoré.
 */
public final class GasPool {
	private static final double EPSILON = 1.0E-9;
	private static final GasPool EMPTY = new GasPool(List.of());

	private final List<GasNode> nodes;

	public GasPool(List<? extends GasNode> nodes) {
		this.nodes = List.copyOf(nodes);
	}

	public static GasPool empty() {
		return EMPTY;
	}

	public boolean isEmpty() {
		return nodes.isEmpty();
	}

	/**
	 * Un nœud du réseau stocke-t-il ou fournit-il ce gaz (réservoir, tampon de générateur), même vide ? Faux si le réseau
	 * n'a rien de tel : une bouche d'aération y voit « aucune réserve reliée » plutôt que « réserve vide ».
	 */
	public boolean handles(GasType type) {
		for (GasNode node : nodes) {
			if (!node.isRemoved() && (node.acceptsGas(type) || node.providesGas(type))) {
				return true;
			}
		}
		return false;
	}

	/** Gaz disponible à l'extraction (L). */
	public double available(GasType type) {
		double total = 0.0;
		for (GasNode node : nodes) {
			if (!node.isRemoved() && node.providesGas(type)) {
				total += Math.max(0.0, node.gasAmount(type));
			}
		}
		return total;
	}

	/** Capacité des nœuds qui acceptent ce gaz (réservoirs), en litres. */
	public double capacity(GasType type) {
		double total = 0.0;
		for (GasNode node : nodes) {
			if (!node.isRemoved() && node.acceptsGas(type)) {
				total += Math.max(0.0, node.gasCapacity(type));
			}
		}
		return total;
	}

	/** Contenu des réservoirs de ce gaz (L), sans les tampons des générateurs. */
	public double stored(GasType type) {
		double total = 0.0;
		for (GasNode node : nodes) {
			if (!node.isRemoved() && node.acceptsGas(type)) {
				total += Math.max(0.0, node.gasAmount(type));
			}
		}
		return total;
	}

	/** Place libre dans les réservoirs (L). */
	public double free(GasType type) {
		double total = 0.0;
		for (GasNode node : nodes) {
			if (!node.isRemoved() && node.acceptsGas(type)) {
				total += Math.max(0.0, node.gasCapacity(type) - node.gasAmount(type));
			}
		}
		return total;
	}

	/**
	 * Retire jusqu'à {@code max} litres : tampons des générateurs d'abord, puis réservoirs au prorata de leur contenu.
	 *
	 * @return litres réellement retirés
	 */
	public double extract(GasType type, double max) {
		if (!(max > EPSILON)) {
			return 0.0;
		}
		double taken = 0.0;
		for (int priority = 0; priority <= 1 && max - taken > EPSILON; priority++) {
			double tier = 0.0;
			for (GasNode node : nodes) {
				if (inTier(node, type, priority)) {
					tier += Math.max(0.0, node.gasAmount(type));
				}
			}
			if (tier <= EPSILON) {
				continue;
			}
			double want = Math.min(max - taken, tier);
			double ratio = want / tier;
			for (GasNode node : nodes) {
				if (inTier(node, type, priority)) {
					double amount = Math.max(0.0, node.gasAmount(type));
					double part = Math.min(amount, amount * ratio);
					if (part > 0.0) {
						node.setGasAmount(type, amount - part);
						taken += part;
					}
				}
			}
		}
		return taken;
	}

	/**
	 * Dépose jusqu'à {@code max} litres dans les réservoirs, au prorata de leur place libre.
	 *
	 * @return litres réellement déposés
	 */
	public double insert(GasType type, double max) {
		if (!(max > EPSILON)) {
			return 0.0;
		}
		double free = free(type);
		if (free <= EPSILON) {
			return 0.0;
		}
		double want = Math.min(max, free);
		double ratio = want / free;
		double inserted = 0.0;
		for (GasNode node : nodes) {
			if (!node.isRemoved() && node.acceptsGas(type)) {
				double amount = Math.max(0.0, node.gasAmount(type));
				double space = Math.max(0.0, node.gasCapacity(type) - amount);
				double part = Math.min(space, space * ratio);
				if (part > 0.0) {
					node.setGasAmount(type, amount + part);
					inserted += part;
				}
			}
		}
		return inserted;
	}

	/** Fraction de remplissage des réservoirs de ce gaz, ou −1 s'il n'y en a aucun (HUD du pilote). */
	public double fillFraction(GasType type) {
		double capacity = capacity(type);
		return capacity > EPSILON ? stored(type) / capacity : -1.0;
	}

	private static boolean inTier(GasNode node, GasType type, int priority) {
		return !node.isRemoved() && node.providesGas(type) && (node.extractPriority() <= 0 ? 0 : 1) == priority;
	}
}
