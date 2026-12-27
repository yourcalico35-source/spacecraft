package com.spacecraft.grid.link;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.power.PowerNetwork;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/** Graphe de liens synthétique et grilles minimales pour les tests de {@link PowerLinks} et {@link ConveyorLinks}. */
final class TestLinkGraph implements LinkGraph<TestLinkGraph.Connector> {
	/** Connecteur : grille courante (remplaçable), position, partenaire. */
	static final class Connector {
		TestGrid grid;
		final BlockPos pos;
		@Nullable Connector partner;
		/** Articulation plutôt qu'amarrage. */
		boolean joint;

		Connector(TestGrid grid, BlockPos pos) {
			this.grid = grid;
			this.pos = pos;
		}
	}

	private final List<Connector> connectors = new ArrayList<>();
	private int version = 1;

	Connector connector(TestGrid grid, BlockPos pos) {
		Connector connector = new Connector(grid, pos);
		connectors.add(connector);
		return connector;
	}

	void link(Connector a, Connector b) {
		a.partner = b;
		b.partner = a;
		version++;
	}

	/** Base et tête d'une articulation : une même construction. */
	void joint(Connector a, Connector b) {
		link(a, b);
		a.joint = true;
		b.joint = true;
	}

	void unlink(Connector a) {
		if (a.partner != null) {
			a.partner.partner = null;
		}
		a.partner = null;
		version++;
	}

	@Override
	public int version() {
		return version;
	}

	@Override
	public List<Connector> connectorsOn(BlockGrid grid) {
		List<Connector> result = new ArrayList<>();
		for (Connector connector : connectors) {
			if (connector.grid == grid && connector.partner != null) {
				result.add(connector);
			}
		}
		return result;
	}

	@Override
	public @Nullable Connector partner(Connector connector) {
		return connector.partner;
	}

	@Override
	public boolean sameConstruction(Connector connector) {
		return connector.joint;
	}

	@Override
	public @Nullable BlockGrid gridOf(Connector connector) {
		return connector.grid;
	}

	@Override
	public BlockPos posOf(Connector connector) {
		return connector.pos;
	}

	/** Grille minimale : un réseau électrique et des réseaux de convoyeurs par position. */
	static final class TestGrid implements BlockGrid {
		final PowerNetwork power = new PowerNetwork();
		final Map<BlockPos, ConveyorNetwork> conveyors = new HashMap<>();
		@Nullable TestLinkGraph graph;

		@Override
		public long id() {
			return System.identityHashCode(this);
		}

		@Override
		public int size() {
			return conveyors.size();
		}

		@Override
		public boolean contains(BlockPos gridPos) {
			return conveyors.containsKey(gridPos);
		}

		@Override
		public Collection<SEBlockEntity> blockEntities() {
			return List.of();
		}

		@Override
		public PowerNetwork power() {
			return power;
		}

		@Override
		public @Nullable ConveyorNetwork conveyorNetwork(BlockPos gridPos) {
			ConveyorNetwork own = conveyors.get(gridPos);
			return own == null ? null : ConveyorLinks.view(graph, this, own);
		}

		@Override
		public @Nullable ConveyorNetwork ownConveyorNetwork(BlockPos gridPos) {
			return conveyors.get(gridPos);
		}
	}

	/** Identité des grilles (aide aux assertions). */
	static Map<BlockGrid, Boolean> identitySet() {
		return new IdentityHashMap<>();
	}
}
