package com.spacecraft.ship.assembly;

import com.spacecraft.ship.math.AxisRotation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Application entière d'un repère local de vaisseau dans un autre (P8_DESIGN §6) : {@code p' = M·p + t}, avec {@code M}
 * l'une des 24 rotations axiales et {@code t} un décalage entier, en coordonnées de blocs. Identité pour une scission
 * (le morceau garde le repère local, D8) ; rotation et décalage d'une fusion ({@code p_S = M·(p_A − a) + (s + d)}, soit
 * {@code t = s + d − M·a}, {@link #merge}). Posée au lot 0 pour {@code ShipDockState#rekey} ; complétée au lot C (inverse,
 * composition des relocalisations en chaîne, positions compactes).
 *
 * <p>Un point continu (pieds, centre de masse) tourne autour du centre des blocs : {@code p' = M·(p − ½) + t + ½},
 * comme {@code ShipDisassembler.snappedPoint}.
 */
public record LocalMapping(AxisRotation rotation, BlockPos offset) {
	public static final LocalMapping IDENTITY = new LocalMapping(AxisRotation.IDENTITY, BlockPos.ZERO);

	public LocalMapping {
		offset = offset.immutable();
	}

	/**
	 * Application d'une fusion : le bloc de fusion {@code absorbedBlock} de l'absorbé va devant celui du survivant
	 * ({@code survivorBlock + survivorFacing}), les autres blocs suivent par la rotation {@code rotation} (repère de
	 * l'absorbé → repère du survivant).
	 */
	public static LocalMapping merge(AxisRotation rotation, BlockPos absorbedBlock, BlockPos survivorBlock, Direction survivorFacing) {
		BlockPos rotated = rotation.apply(absorbedBlock.getX(), absorbedBlock.getY(), absorbedBlock.getZ());
		BlockPos target = survivorBlock.relative(survivorFacing);
		return new LocalMapping(rotation, target.subtract(rotated));
	}

	public boolean isIdentity() {
		return rotation == AxisRotation.IDENTITY && offset.equals(BlockPos.ZERO);
	}

	/** Image d'une position de bloc. */
	public BlockPos apply(BlockPos pos) {
		return rotation.apply(pos.getX(), pos.getY(), pos.getZ()).offset(offset);
	}

	/** Image d'une position compacte ({@code BlockPos#asLong}). */
	public long apply(long pos) {
		if (isIdentity()) {
			return pos;
		}
		return apply(BlockPos.of(pos)).asLong();
	}

	/** Image d'un point continu (centre des blocs conservé). */
	public Vec3 apply(Vec3 point) {
		Vector3d v = rotation.transform(point.x - 0.5, point.y - 0.5, point.z - 0.5, new Vector3d());
		return new Vec3(v.x + offset.getX() + 0.5, v.y + offset.getY() + 0.5, v.z + offset.getZ() + 0.5);
	}

	/** Image d'une direction (vitesse, regard) : rotation seule. */
	public Vec3 applyDirection(Vec3 direction) {
		Vector3d v = rotation.transform(direction.x, direction.y, direction.z, new Vector3d());
		return new Vec3(v.x, v.y, v.z);
	}

	public Direction apply(Direction direction) {
		return rotation.apply(direction);
	}

	/** Application réciproque : {@code p = M⁻¹·(p' − t)}. */
	public LocalMapping inverse() {
		AxisRotation inverse = rotation.inverse();
		BlockPos back = inverse.apply(-offset.getX(), -offset.getY(), -offset.getZ());
		return new LocalMapping(inverse, back);
	}

	/** Composée : {@code this} puis {@code next} ({@code p'' = next(this(p))}). */
	public LocalMapping then(LocalMapping next) {
		AxisRotation composed = next.rotation.compose(rotation);
		BlockPos shifted = next.rotation.apply(offset.getX(), offset.getY(), offset.getZ()).offset(next.offset);
		return new LocalMapping(composed, shifted);
	}
}
