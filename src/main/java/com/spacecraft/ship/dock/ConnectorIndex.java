package com.spacecraft.ship.dock;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Connecteurs d'un niveau (P8_DESIGN §5.5) : ceux du monde, inscrits au chargement de leur block entity
 * ({@code BLOCK_ENTITY_LOAD} / {@code UNLOAD}), et ceux des vaisseaux, relus dans l'hôte de chaque vaisseau quand
 * l'ensemble de ses block entities change (version de l'hôte). Thread du serveur.
 */
final class ConnectorIndex {
	private record ShipConnectors(int version, List<ConnectorBlockEntity> connectors) {
	}

	private final Long2ObjectOpenHashMap<ConnectorBlockEntity> world = new Long2ObjectOpenHashMap<>();
	private final Map<ShipEntity, ShipConnectors> ships = new WeakHashMap<>();

	void addWorld(ConnectorBlockEntity blockEntity) {
		world.put(blockEntity.getBlockPos().asLong(), blockEntity);
	}

	void removeWorld(ConnectorBlockEntity blockEntity) {
		world.remove(blockEntity.getBlockPos().asLong(), blockEntity);
	}

	/** Connecteur du monde chargé à cette position, ou null. */
	@Nullable ConnectorBlockEntity worldAt(BlockPos pos) {
		ConnectorBlockEntity blockEntity = world.get(pos.asLong());
		return blockEntity == null || blockEntity.isRemoved() ? null : blockEntity;
	}

	Collection<ConnectorBlockEntity> world() {
		return world.values();
	}

	/** Connecteurs hébergés par le vaisseau (block entities instanciées au besoin). */
	List<ConnectorBlockEntity> of(ShipEntity ship) {
		if (ship.isUnreadable()) {
			return List.of();
		}
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (host == null) {
			return List.of();
		}
		host.ensureLoaded();
		ShipConnectors cached = ships.get(ship);
		if (cached != null && cached.version() == host.version()) {
			return cached.connectors();
		}
		List<ConnectorBlockEntity> list = new ArrayList<>(2);
		for (SEBlockEntity blockEntity : host.blockEntities()) {
			if (blockEntity instanceof ConnectorBlockEntity connector) {
				list.add(connector);
			}
		}
		List<ConnectorBlockEntity> connectors = list.isEmpty() ? List.of() : List.copyOf(list);
		ships.put(ship, new ShipConnectors(host.version(), connectors));
		return connectors;
	}

	/** Connecteurs de ces vaisseaux, vaisseau par vaisseau, puis du monde, pour ce tick. */
	List<ConnectorEnd> ends(Collection<ShipEntity> loadedShips) {
		List<ConnectorEnd> ends = new ArrayList<>();
		for (ShipEntity ship : loadedShips) {
			for (ConnectorBlockEntity connector : of(ship)) {
				if (!connector.isRemoved()) {
					ends.add(new ConnectorEnd(ship, connector.getBlockPos(), connector, ship.getBlockState(connector.getBlockPos())));
				}
			}
		}
		for (ConnectorBlockEntity connector : world.values()) {
			if (!connector.isRemoved() && connector.getLevel() != null) {
				ends.add(new ConnectorEnd(null, connector.getBlockPos(), connector, connector.getBlockState()));
			}
		}
		return ends;
	}
}
