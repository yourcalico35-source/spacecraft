package com.spacecraft.ship.assembly;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.MergeBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.jspecify.annotations.Nullable;

/**
 * Blocs de fusion des vaisseaux d'un niveau (P8_DESIGN §6.5) : relus dans l'hôte de chaque vaisseau quand l'ensemble de ses
 * block entities change (version de l'hôte), comme les connecteurs ({@code ConnectorIndex}). Pas de fusion avec le monde :
 * seuls les vaisseaux sont indexés. Thread du serveur.
 *
 * <p>Repos (audit de sécurité de la 0.3.0) : quand tous les blocs de fusion d'un vaisseau sont au repos (aucun décompte, état
 * visible {@code idle}), {@link #markResting} le retient. Tant que ses blocs ne changent pas ({@link #resting}), il n'y a rien à
 * remettre à zéro : un vaisseau seul couvert de blocs de fusion ne coûte rien.
 */
final class MergeIndex {
	private static final class ShipMergeBlocks {
		final int version;
		final List<MergeBlockEntity> blocks;
		/** Stockage et version de son contenu ({@link ShipBlockStorage#modificationCount}) au moment du repos ; null : pas au repos. */
		@Nullable ShipBlockStorage restingStorage;
		long restingCount;

		ShipMergeBlocks(int version, List<MergeBlockEntity> blocks) {
			this.version = version;
			this.blocks = blocks;
		}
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
		if (cached != null && cached.version == host.version()) {
			return cached.blocks;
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
		return cached == null ? List.of() : cached.blocks;
	}

	/** Les blocs de fusion du vaisseau ({@link #of}, à jour) sont tous au repos, et aucun de ses blocs n'a changé depuis. */
	boolean resting(ShipEntity ship) {
		ShipMergeBlocks cached = ships.get(ship);
		return cached != null && cached.restingStorage == ship.getStorage() && cached.restingCount == ship.getStorage().modificationCount();
	}

	/** Tous les blocs de fusion du vaisseau viennent d'être remis au repos ({@code false} : l'un d'eux va peut-être compter). */
	void markResting(ShipEntity ship, boolean resting) {
		ShipMergeBlocks cached = ships.get(ship);
		if (cached != null) {
			cached.restingStorage = resting ? ship.getStorage() : null;
			cached.restingCount = ship.getStorage().modificationCount();
		}
	}
}
