package com.spacecraft.ship.joint;

import com.spacecraft.content.block.mech.JointBaseBlock;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/** Accès aux bases et têtes d'articulation (blocs, block entities), serveur. */
public final class JointBases {
	private JointBases() {
	}

	/** Le bloc est une base ({@code base}) ou une tête de cette nature, à n'importe quel palier de construction. */
	public static boolean blockPresent(BlockState state, boolean base, JointKind kind) {
		if (base) {
			return state.getBlock() instanceof JointBaseBlock block && block.kind() == kind;
		}
		return state.getBlock() instanceof JointHeadBlock block && block.kind() == kind;
	}

	/** Block entity de la base à bord (null si l'hôte ne l'a pas encore instanciée). */
	public static @Nullable JointBaseBlockEntity onShip(ShipEntity ship, BlockPos pos) {
		ShipBlockEntityHost host = ship.isRemoved() ? null : ship.blockEntityHost();
		return host != null && host.get(pos) instanceof JointBaseBlockEntity base ? base : null;
	}

	/**
	 * Le vaisseau d'une tête liée à une base du monde change d'identité (scission : même repère ; fusion : {@code mapping}) :
	 * le lien de la base en {@code basePos} (chunk chargé) est réécrit s'il citait {@code from} et le bloc {@code headPos}.
	 * Vrai si un lien a été réécrit.
	 */
	public static boolean rekeyWorldBase(ServerLevel level, BlockPos basePos, UUID from, UUID to, BlockPos headPos, LocalMapping mapping) {
		if (level.getChunkSource().getChunkNow(basePos.getX() >> 4, basePos.getZ() >> 4) == null
			|| !(level.getBlockEntity(basePos) instanceof JointBaseBlockEntity base)) {
			return false;
		}
		WorldJointLink link = base.worldLink();
		if (link == null || !link.ship().equals(from) || !link.head().equals(headPos)) {
			return false;
		}
		base.setWorldLink(link.rekeyed(to, mapping.apply(headPos), DockLink.continuous(mapping)));
		return true;
	}

	/** Block entity de la base désignée par la clé (vaisseau chargé, ou chunk du monde chargé), ou null. */
	public static @Nullable JointBaseBlockEntity of(ServerLevel level, JointKey key) {
		if (key.baseShip() == null) {
			BlockPos pos = key.basePos();
			if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
				return null;
			}
			return level.getBlockEntity(pos) instanceof JointBaseBlockEntity base ? base : null;
		}
		Entity entity = level.getEntity(key.baseShip());
		return entity instanceof ShipEntity ship ? onShip(ship, key.basePos()) : null;
	}
}
