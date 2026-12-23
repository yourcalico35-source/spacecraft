package com.spacecraft.grid.link;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasNode;
import com.spacecraft.grid.gas.GasType;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Convoyeurs et gaz partagés par les connecteurs (P8_DESIGN §5.7, étape B3) : extrémités et nœuds de gaz combinés, même
 * réseau combiné vu des deux grilles (réserve de gaz unique), cache invalidé quand un réseau membre change d'identité, plus
 * aucun partage au déverrouillage.
 */
class ConveyorLinksTest {
	private static final BlockPos CONNECTOR_A = new BlockPos(0, 0, 0);
	private static final BlockPos CONNECTOR_B = new BlockPos(9, 0, 0);
	private static final BlockPos MACHINE_B = new BlockPos(9, 1, 0);

	private TestLinkGraph graph;
	private TestLinkGraph.TestGrid a;
	private TestLinkGraph.TestGrid b;
	private TestLinkGraph.Connector connectorA;
	private Endpoint cargoA;
	private Endpoint cargoB;
	private Tank tankA;
	private Tank tankB;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@BeforeEach
	void setUp() {
		ConveyorLinks.clear();
		graph = new TestLinkGraph();
		a = new TestLinkGraph.TestGrid();
		b = new TestLinkGraph.TestGrid();
		a.graph = graph;
		b.graph = graph;
		cargoA = new Endpoint();
		cargoB = new Endpoint();
		tankA = new Tank(400.0);
		tankB = new Tank(100.0);
		ConveyorNetwork networkA = new ConveyorNetwork(List.of(cargoA), List.of(tankA));
		ConveyorNetwork networkB = new ConveyorNetwork(List.of(cargoB), List.of(tankB));
		a.conveyors.put(CONNECTOR_A, networkA);
		b.conveyors.put(CONNECTOR_B, networkB);
		b.conveyors.put(MACHINE_B, networkB);
		connectorA = graph.connector(a, CONNECTOR_A);
		graph.link(connectorA, graph.connector(b, CONNECTOR_B));
	}

	@Test
	void endpointsAndGasAreCombined() {
		ConveyorNetwork fromA = a.conveyorNetwork(CONNECTOR_A);
		ConveyorNetwork fromB = b.conveyorNetwork(MACHINE_B);
		assertSame(fromA, fromB, "même réseau combiné vu des deux grilles");
		assertEquals(List.of(cargoA, cargoB), fromA.endpoints());
		assertEquals(List.of(tankA, tankB), fromA.gasNodes());
		assertEquals(500.0, fromA.gas().available(GasType.OXYGEN), 1.0e-9, "réserve commune");
		// La bouche de B puise dans le réservoir de A (au prorata).
		assertEquals(250.0, fromB.gas().extract(GasType.OXYGEN, 250.0), 1.0e-9);
		assertEquals(250.0, tankA.litres + tankB.litres, 1.0e-9);
		assertSame(fromA, a.conveyorNetwork(CONNECTOR_A), "cache : même objet tant que rien ne change");
		assertEquals(1, ConveyorLinks.combinedBuilds);
	}

	@Test
	void cacheIsRebuiltWhenAMemberNetworkChanges() {
		ConveyorNetwork before = a.conveyorNetwork(CONNECTOR_A);
		Endpoint newCargo = new Endpoint();
		ConveyorNetwork rebuilt = new ConveyorNetwork(List.of(cargoB, newCargo), List.of(tankB));
		b.conveyors.put(CONNECTOR_B, rebuilt);
		b.conveyors.put(MACHINE_B, rebuilt);
		ConveyorNetwork after = a.conveyorNetwork(CONNECTOR_A);
		assertNotSame(before, after);
		assertEquals(List.of(cargoA, cargoB, newCargo), after.endpoints());
	}

	@Test
	void unlockStopsSharing() {
		ConveyorNetwork combined = a.conveyorNetwork(CONNECTOR_A);
		assertEquals(2, combined.endpoints().size());
		graph.unlink(connectorA);
		assertSame(a.conveyors.get(CONNECTOR_A), a.conveyorNetwork(CONNECTOR_A), "réseau propre au déverrouillage");
		assertSame(b.conveyors.get(MACHINE_B), b.conveyorNetwork(MACHINE_B));
	}

	private static final class Endpoint implements ConveyorEndpoint {
		private final Container inventory = new SimpleContainer(1);

		@Override
		public Container conveyorInventory() {
			return inventory;
		}

		@Override
		public boolean canConveyorExtract(int slot) {
			return true;
		}

		@Override
		public boolean canConveyorInsert(int slot, ItemStack stack) {
			return true;
		}
	}

	private static final class Tank implements GasNode {
		private double litres;

		Tank(double litres) {
			this.litres = litres;
		}

		@Override
		public double gasAmount(GasType type) {
			return type == GasType.OXYGEN ? litres : 0.0;
		}

		@Override
		public double gasCapacity(GasType type) {
			return type == GasType.OXYGEN ? 1000.0 : 0.0;
		}

		@Override
		public boolean acceptsGas(GasType type) {
			return type == GasType.OXYGEN;
		}

		@Override
		public boolean providesGas(GasType type) {
			return type == GasType.OXYGEN;
		}

		@Override
		public void setGasAmount(GasType type, double amount) {
			litres = amount;
		}

		@Override
		public boolean isRemoved() {
			return false;
		}
	}
}
