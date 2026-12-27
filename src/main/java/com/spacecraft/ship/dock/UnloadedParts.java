package com.spacecraft.ship.dock;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.link.GridLinkTable;
import com.spacecraft.grid.link.PowerLinks;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.grid.ShipGrid;
import com.spacecraft.ship.joint.WorldJointLink;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.Nullable;

/**
 * Parties pas chargées d'une construction qui partageraient l'énergie d'une grille ({@link PowerLinks#sharing} ne rend que les
 * chargées) : lien sauvegardé d'un connecteur ou d'une articulation sans paire active dans la table du niveau
 * ({@link GridLinkTable}), ou grille du monde coupée par un chunk inaccessible. Lecture seule : ne charge ni chunk ni vaisseau.
 */
public final class UnloadedParts {
	private UnloadedParts() {
	}

	/**
	 * Un inventaire du réseau de convoyeurs de {@code grid} peut-il manquer, faute d'être chargé : bout de la grille, ou partie reliée, elle
	 * ou une de celles qui partagent ses convoyeurs (articulations, vaisseaux amarrés), de proche en proche ({@link #of}) ?
	 */
	public static boolean ofConveyors(ServerLevel level, BlockGrid grid) {
		GridLinkTable table = GridLinkTable.of(level);
		for (BlockGrid member : table == null ? List.of(grid) : PowerLinks.component(table.conveyorView(), grid)) {
			if (of(level, member)) {
				return true;
			}
		}
		return false;
	}

	/** Une partie reliée directement à cette grille, ou un bout de la grille elle-même, attend-elle d'être chargée ? */
	public static boolean of(ServerLevel level, BlockGrid grid) {
		if (grid instanceof ShipGrid shipGrid) {
			ShipEntity ship = shipGrid.ship();
			for (DockLink link : ship.dock().links()) {
				// Un patin ne partage rien.
				if (link.kind() != DockLink.Kind.GEAR
					&& awaited(level, new GridLinkTable.Side(ship, link.selfPos()), link.kind(), link.other())) {
					return true;
				}
			}
			return false;
		}
		if (!(grid instanceof StaticGrid staticGrid)) {
			return false;
		}
		if (StaticGridManager.get(level).partlyLoaded(staticGrid)) {
			return true;
		}
		for (SEBlockEntity blockEntity : staticGrid.linkHolders()) {
			DockLink.Kind kind = blockEntity instanceof JointBaseBlockEntity ? DockLink.Kind.JOINT : DockLink.Kind.CONNECTOR;
			UUID partner = worldPartner(blockEntity);
			if (partner != null
				&& awaited(level, new GridLinkTable.Side(null, blockEntity.gridPos()), kind, new Endpoint.ShipEndpoint(partner))) {
				return true;
			}
		}
		return false;
	}

	/** Vaisseau lié à ce connecteur ou à cette base d'articulation du monde, ou null. */
	private static @Nullable UUID worldPartner(SEBlockEntity blockEntity) {
		if (blockEntity instanceof JointBaseBlockEntity base) {
			WorldJointLink link = base.worldLink();
			return link == null ? null : link.ship();
		}
		if (blockEntity instanceof ConnectorBlockEntity connector) {
			ConnectorBlockEntity.WorldLink link = connector.worldLink();
			return link == null ? null : link.ship();
		}
		return null;
	}

	/**
	 * Le lien de {@code side} n'a pas de grille lisible en face, et son partenaire {@code other} est encore attendu dans ce niveau :
	 * <ul>
	 *   <li>monde : chunk pas chargé (un bloc cassé dans un chunk chargé rompt le lien à la phase d'amarrage) ;</li>
	 *   <li>vaisseau : inscrit au registre dans cette dimension (absent, il est détruit ; ailleurs, la phase d'amarrage rompra le lien),
	 *       et, s'il est chargé, porteur du lien réciproque (sinon le lien est périmé : chunk sauvegardé avant son départ).</li>
	 * </ul>
	 */
	private static boolean awaited(ServerLevel level, GridLinkTable.Side side, DockLink.Kind kind, Endpoint other) {
		GridLinkTable table = GridLinkTable.of(level);
		GridLinkTable.Side active = table == null ? null : table.partner(side);
		if (active != null && table.gridOf(active) != null) {
			return false;
		}
		return switch (other) {
			case Endpoint.WorldEndpoint world -> world.dimension().equals(level.dimension());
			case Endpoint.ShipEndpoint(UUID partner) -> {
				ShipRegistry.Entry entry = ShipRegistry.get(level.getServer()).get(partner);
				if (entry == null || !entry.dimension().equals(level.dimension())) {
					yield false;
				}
				yield !(level.getEntity(partner) instanceof ShipEntity ship) || ship.isRemoved() || ship.isUnreadable()
					|| hasReciprocal(ship, level, side, kind);
			}
		};
	}

	/** Le vaisseau chargé {@code partner} porte-t-il le lien réciproque de {@code side} ? */
	private static boolean hasReciprocal(ShipEntity partner, ServerLevel level, GridLinkTable.Side side, DockLink.Kind kind) {
		Endpoint self = side.ship() != null ? new Endpoint.ShipEndpoint(side.ship().getUUID())
			: new Endpoint.WorldEndpoint(level.dimension(), side.pos());
		for (DockLink link : partner.dock().links()) {
			if (link.kind() == kind && link.otherPos().equals(side.pos()) && link.other().equals(self)) {
				return true;
			}
		}
		return false;
	}
}
