package com.spacecraft.ship.dock;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.grid.link.GridLinkTable;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Connecteur vu par l'amarrage pour un tick (P8_DESIGN §5.5) : celui d'un vaisseau ({@code ship}, position locale) ou du
 * monde ({@code ship} null, position monde), avec sa block entity et son état. Géométrie en repère monde : centre de la
 * face avant (port), normale sortante, vitesse d'un point.
 */
record ConnectorEnd(@Nullable ShipEntity ship, BlockPos pos, ConnectorBlockEntity blockEntity, BlockState state) {
	/** Identité stable d'un connecteur : vaisseau (UUID, null pour le monde) et position. */
	record Key(@Nullable UUID ship, BlockPos pos) {
		Key {
			pos = pos.immutable();
		}
	}

	Key key() {
		return new Key(ship == null ? null : ship.getUUID(), pos);
	}

	boolean isWorld() {
		return ship == null;
	}

	Direction facing() {
		return SEBlock.facing(state);
	}

	/** Fonctionnel : block entity présente et au-dessus de son seuil critique (P4). */
	boolean functional() {
		return !blockEntity.isRemoved() && blockEntity.isFunctional() && state.getBlock() instanceof ConnectorBlock;
	}

	/** Centre de la face avant, repère de la grille : {@code p + ½ + ½·d}. */
	Vector3d faceCenterLocal(Vector3d dest) {
		Direction facing = facing();
		return dest.set(pos.getX() + 0.5 + 0.5 * facing.getStepX(), pos.getY() + 0.5 + 0.5 * facing.getStepY(),
			pos.getZ() + 0.5 + 0.5 * facing.getStepZ());
	}

	/** Centre de la face avant, repère monde. */
	Vector3d faceCenterWorld(Vector3d dest) {
		faceCenterLocal(dest);
		return ship == null ? dest : ship.getTransform().localToWorld(dest, dest);
	}

	/** Normale sortante de la face avant, repère monde. */
	Vector3d normalWorld(Vector3d dest) {
		Direction facing = facing();
		dest.set(facing.getStepX(), facing.getStepY(), facing.getStepZ());
		return ship == null ? dest : ship.getTransform().rotation().transform(dest);
	}

	/** Orientation de la grille (identité pour le monde). */
	Quaterniondc rotation() {
		return ship == null ? new Quaterniond() : ship.getTransform().rotation();
	}

	/** Vitesse (m/s) du point monde {@code point} de la grille. */
	Vector3d pointVelocity(Vector3dc point, Vector3d dest) {
		if (ship == null) {
			return dest.zero();
		}
		Vector3d lever = new Vector3d(point).sub(ship.getTransform().position());
		return dest.set(ship.getAngularVelocity()).cross(lever).add(ship.getVelocity());
	}

	Vector3dc angularVelocity() {
		return ship == null ? new Vector3d() : ship.getAngularVelocity();
	}

	/** Extrémité de lien désignant cette grille. */
	Endpoint endpoint(Level level) {
		return ship == null ? new Endpoint.WorldEndpoint(level.dimension(), pos) : new Endpoint.ShipEndpoint(ship.getUUID());
	}

	/** Pose de la grille (identité pour le monde : repère local = monde). */
	ShipTransform pose() {
		return ship == null ? ShipTransform.IDENTITY : ship.getTransform();
	}

	GridLinkTable.Side side() {
		return new GridLinkTable.Side(ship, pos);
	}

	/** Le connecteur est verrouillé (lien porté par son vaisseau, ou lien de la block entity du monde). */
	boolean isLocked() {
		return ship != null ? ship.dock().linkAt(DockLink.Kind.CONNECTOR, pos) != null : blockEntity.worldLink() != null;
	}

	/** Même grille (même vaisseau, ou deux connecteurs du monde). */
	boolean sameGrid(ConnectorEnd other) {
		return ship == other.ship;
	}
}
