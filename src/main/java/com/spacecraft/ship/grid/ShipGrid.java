package com.spacecraft.ship.grid;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorGate;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.conveyor.ConveyorSink;
import com.spacecraft.grid.gas.GasNode;
import com.spacecraft.grid.link.ConveyorLinks;
import com.spacecraft.grid.power.PowerNetwork;
import com.spacecraft.ship.ShipEntity;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Grille d'un vaisseau : tous ses blocs forment une seule grille (un réseau électrique pour tout le vaisseau, comme
 * dans Space Engineers), avec ses réseaux de convoyeurs. Les réseaux sont reconstruits par
 * {@link ShipBlockEntityHost} quand ses block entities ou ses blocs de convoyeur changent ; le réseau électrique est
 * résolu une fois par tick, avant le tick des block entities et le calcul des forces.
 */
public final class ShipGrid implements BlockGrid {
	/** Identifiants d'affichage, dans une plage distincte de ceux des grilles statiques. */
	private static final AtomicLong NEXT_ID = new AtomicLong(1L << 40);
	private static final Direction[] DIRECTIONS = Direction.values();

	private final ShipEntity ship;
	private final ShipBlockEntityHost host;
	private long id = NEXT_ID.getAndIncrement();
	private PowerNetwork power = new PowerNetwork();
	private Long2ObjectMap<ConveyorNetwork> conveyors = Long2ObjectMaps.emptyMap();

	ShipGrid(ShipEntity ship, ShipBlockEntityHost host) {
		this.ship = ship;
		this.host = host;
	}

	public ShipEntity ship() {
		return ship;
	}

	@Override
	public long id() {
		return id;
	}

	@Override
	public int size() {
		return ship.getStorage().blockCount();
	}

	@Override
	public boolean contains(BlockPos gridPos) {
		return !ship.getStorage().getBlockState(gridPos).isAir();
	}

	@Override
	public Collection<SEBlockEntity> blockEntities() {
		return host.blockEntities();
	}

	@Override
	public PowerNetwork power() {
		return power;
	}

	/** Réseau propre, ou réseau combiné avec les grilles reliées par des connecteurs verrouillés (P8, lot B). */
	@Override
	public @Nullable ConveyorNetwork conveyorNetwork(BlockPos gridPos) {
		return ConveyorLinks.view(ship.level(), this, conveyors.get(gridPos.asLong()));
	}

	@Override
	public @Nullable ConveyorNetwork ownConveyorNetwork(BlockPos gridPos) {
		return conveyors.get(gridPos.asLong());
	}

	/** Nombre de réseaux de convoyeurs distincts (affichage, {@code /spacecraft grid info}). */
	public int conveyorNetworkCount() {
		return (int) conveyors.values().stream().distinct().count();
	}

	/** Nouveau réseau électrique et nouveaux réseaux de convoyeurs, à partir des block entities hébergées. */
	void rebuild() {
		id = NEXT_ID.getAndIncrement();
		PowerNetwork network = new PowerNetwork();
		for (SEBlockEntity blockEntity : host.blockEntities()) {
			network.add(blockEntity);
		}
		// Recharge des combinaisons aux postes de pilotage (P5), priorité survie.
		network.add(ship.suitSupport());
		power = network;
		conveyors = buildConveyorNetworks();
	}

	/**
	 * Composantes connexes des blocs de convoyeur du vaisseau (liaisons {@link ConveyorConnectable#linked}, règle des bras des tubes).
	 * Un bloc frontière (trieur, {@link ConveyorConnectable#isConveyorBoundary}) n'entre dans aucun réseau : ses deux côtés restent
	 * distincts. Puits ({@link ConveyorSink} : connecteur en mode Éjecter) collectés avec les inventaires, et passages
	 * ({@link ConveyorGate} : trieurs) avec chacun des réseaux qu'ils touchent.
	 */
	private Long2ObjectMap<ConveyorNetwork> buildConveyorNetworks() {
		Long2ObjectOpenHashMap<BlockState> conveyorStates = new Long2ObjectOpenHashMap<>();
		Long2ObjectOpenHashMap<BlockState> boundaryStates = new Long2ObjectOpenHashMap<>();
		ship.getStorage().forEachBlock((x, y, z, state) -> {
			if (state.getBlock() instanceof ConveyorConnectable) {
				(ConveyorConnectable.isBoundary(state) ? boundaryStates : conveyorStates).put(BlockPos.asLong(x, y, z), state);
			}
		});
		if (conveyorStates.isEmpty()) {
			return Long2ObjectMaps.emptyMap();
		}
		Long2ObjectOpenHashMap<ConveyorNetwork> networks = new Long2ObjectOpenHashMap<>();
		LongOpenHashSet visited = new LongOpenHashSet();
		for (long start : conveyorStates.keySet()) {
			if (!visited.add(start)) {
				continue;
			}
			LongArrayList component = new LongArrayList();
			List<ConveyorEndpoint> endpoints = new ArrayList<>();
			List<GasNode> gasNodes = new ArrayList<>();
			List<ConveyorSink> sinks = new ArrayList<>();
			Set<ConveyorGate> gates = new LinkedHashSet<>();
			LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
			queue.enqueue(start);
			while (!queue.isEmpty()) {
				long key = queue.dequeueLong();
				component.add(key);
				SEBlockEntity blockEntity = host.get(key);
				if (blockEntity instanceof ConveyorEndpoint endpoint) {
					endpoints.add(endpoint);
				}
				if (blockEntity instanceof GasNode gasNode) {
					gasNodes.add(gasNode);
				}
				if (blockEntity instanceof ConveyorSink sink) {
					sinks.add(sink);
				}
				BlockState state = conveyorStates.get(key);
				for (Direction direction : DIRECTIONS) {
					long neighbour = BlockPos.offset(key, direction);
					BlockState neighbourState = conveyorStates.get(neighbour);
					if (neighbourState != null && !visited.contains(neighbour)
						&& ConveyorConnectable.linked(state, direction, neighbourState)) {
						visited.add(neighbour);
						queue.enqueue(neighbour);
					}
					BlockState boundary = boundaryStates.get(neighbour);
					if (boundary != null && ConveyorConnectable.linked(state, direction, boundary) && host.get(neighbour) instanceof ConveyorGate gate) {
						gates.add(gate);
					}
				}
			}
			ConveyorNetwork network = new ConveyorNetwork(endpoints, gasNodes, sinks, gates);
			for (long key : component) {
				networks.put(key, network);
			}
		}
		return Long2ObjectMaps.unmodifiable(networks);
	}
}
