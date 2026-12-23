package com.spacecraft.ship.assembly;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;

/**
 * Crochets de topologie des vaisseaux (P8_DESIGN §3.1 étape 5, §3.3), posés vides au lot 0 :
 * <ul>
 *   <li>{@link #onBlockRemoved} : appelé par {@code ShipEntity#setBlockState} côté serveur quand un bloc non vide devient
 *       de l'air (casse, meulage, choc, foreuse). Le lot C y branche la file des scissions ({@code ShipSplitter}). Les
 *       retraits en masse d'une scission ({@code ShipEntity#removeBlocksRelocated}) ne passent pas ici.</li>
 *   <li>Phases de fin de tick du niveau, après la phase par défaut de Fabric (dégâts, placement des joueurs attachés,
 *       combinaisons) : {@link #TOPOLOGY_PHASE} (lot C : scissions puis fusions), puis {@link #DOCKING_PHASE} (lot B :
 *       verrouillages, déverrouillages et recomposition des groupes). L'ordre des phases est posé par
 *       {@code ShipPhysicsWorld#initialize} ; chaque lot y inscrit ses écouteurs avec
 *       {@code ServerTickEvents.END_LEVEL_TICK.register(phase, …)}.</li>
 *   <li>{@link #splitHeld} : gel des scissions d'un vaisseau (explosion différée en cours de tranches, {@code BlastJobs}) : une
 *       scission au milieu ferait tomber les cases restantes sur un fragment. Les retraits restent notés et sont vérifiés à la fin
 *       du gel.</li>
 * </ul>
 * Écouteurs inscrits à l'initialisation du mod (thread principal), appelés sur le thread du serveur.
 */
public final class ShipTopologyHooks {
	/** Phase de fin de tick du niveau des scissions et fusions (lot C), après {@code fabric:default}. */
	public static final Identifier TOPOLOGY_PHASE = SpaceCraft.id("ship_topology");
	/** Phase de fin de tick du niveau des verrouillages et des groupes (lot B), après {@link #TOPOLOGY_PHASE}. */
	public static final Identifier DOCKING_PHASE = SpaceCraft.id("ship_docking");

	/** Retrait d'un bloc d'un vaisseau (serveur). */
	@FunctionalInterface
	public interface BlockRemovedListener {
		/**
		 * Le bloc local {@code local} de {@code ship} vient de devenir de l'air (stockage, masse, coque et block entity
		 * déjà à jour). Ne pas modifier la topologie ici : noter, puis traiter en {@link #TOPOLOGY_PHASE}.
		 */
		void onBlockRemoved(ShipEntity ship, BlockPos local);
	}

	private static final List<BlockRemovedListener> BLOCK_REMOVED = new CopyOnWriteArrayList<>();
	/** Gel des scissions : vrai pour un vaisseau dont les scissions attendent (aucun gel par défaut). */
	private static volatile Predicate<ShipEntity> splitHold = ship -> false;

	private ShipTopologyHooks() {
	}

	public static void registerBlockRemoved(BlockRemovedListener listener) {
		BLOCK_REMOVED.add(listener);
	}

	/** Retire un écouteur (tests). */
	public static void unregisterBlockRemoved(BlockRemovedListener listener) {
		BLOCK_REMOVED.remove(listener);
	}

	/** Pose le gel des scissions (un seul fournisseur : {@code BlastJobs}, à l'initialisation du mod). */
	public static void setSplitHold(Predicate<ShipEntity> hold) {
		splitHold = hold == null ? ship -> false : hold;
	}

	/** Les scissions de {@code ship} sont-elles gelées à ce tick (phase de topologie) ? */
	public static boolean splitHeld(ShipEntity ship) {
		return splitHold.test(ship);
	}

	/** Appelé par {@code ShipEntity#setBlockState} (serveur) : ancien état non vide, nouvel état d'air. */
	public static void onBlockRemoved(ShipEntity ship, BlockPos local) {
		for (BlockRemovedListener listener : BLOCK_REMOVED) {
			listener.onBlockRemoved(ship, local);
		}
	}
}
