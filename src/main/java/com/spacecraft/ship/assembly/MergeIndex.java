package com.spacecraft.ship.assembly;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.MergeBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Blocs de fusion des vaisseaux d'un niveau (P8_DESIGN §6.5) : relus dans l'hôte de chaque vaisseau quand l'ensemble de ses
 * block entities change (version de l'hôte), comme les connecteurs ({@code ConnectorIndex}). Pas de fusion avec le monde :
 * seuls les vaisseaux sont indexés. Thread du serveur.
 */
final class MergeIndex {
	private record ShipMergeBlocks(int version, List<MergeBlockEntity> blocks) {
	}

	private final Map<ShipEntity, ShipMergeBlocks> ships = new WeakHashMap<>();

	/** Blocs de fusion hébergés par le vaisseau (block entities instanciées au besoin). */
	List<MergeBlockEntity> of(ShipEntity ship) {
		if (ship.isUnreadable()) {
			return List.of();
		}
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (host == null) {
			return List.of();
		}
		host.ensureLoaded();
		ShipMergeBlocks cached = ships.get(ship);
		if (cached != null && cached.version() == host.version()) {
			return cached.blocks();
		}
		List<MergeBlockEntity> list = new ArrayList<>(2);
		for (SEBlockEntity blockEntity : host.blockEntities()) {
			if (blockEntity instanceof MergeBlockEntity merge) {
				list.add(merge);
			}
		}
		List<MergeBlockEntity> blocks = list.isEmpty() ? List.of() : List.copyOf(list);
		ships.put(ship, new ShipMergeBlocks(host.version(), blocks));
		return blocks;
	}

	/** Blocs de fusion déjà indexés de ce vaisseau (sans relire l'hôte), ou une liste vide. */
	List<MergeBlockEntity> cached(ShipEntity ship) {
		ShipMergeBlocks cached = ships.get(ship);
		return cached == null ? List.of() : cached.blocks();
	}
}
