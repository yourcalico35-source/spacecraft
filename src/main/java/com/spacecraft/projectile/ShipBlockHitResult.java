package com.spacecraft.projectile;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Impact d'un projectile vanilla sur un bloc de vaisseau (docs/PROJECTILES_DESIGN.md §3), rendu par {@link ShipProjectiles} à la
 * place du résultat du monde. Pour le code vanilla, un impact de bloc ordinaire :
 * <ul>
 *   <li>{@code location} : point d'impact à la pose de l'instantané P (celle du vaisseau pendant le tick des entités) ;</li>
 *   <li>{@code direction} : face monde la plus proche de la normale locale tournée par P ;</li>
 *   <li>{@code blockPos} : case monde du point, enfoncée de 0,001 dans le voxel (le bloc du monde qui s'y trouve, souvent de l'air,
 *       n'est jamais celui du vaisseau : ses réactions vanilla sont sautées, mixin C26).</li>
 * </ul>
 * En plus, le repère du vaisseau : bloc et face locaux, point local (indépendant de la pose : le placement final se fait à la pose
 * de fin de tick), direction locale du mouvement relatif et fraction {@code t} du tick.
 */
public final class ShipBlockHitResult extends BlockHitResult {
	private final ShipEntity ship;
	private final ShipTransform pose;
	private final BlockPos localPos;
	private final Direction localFace;
	private final Vec3 localLocation;
	private final Vec3 localDirection;
	private final double t;

	ShipBlockHitResult(Vec3 location, Direction direction, BlockPos pos, boolean inside, ShipEntity ship, ShipTransform pose, BlockPos localPos,
		Direction localFace, Vec3 localLocation, Vec3 localDirection, double t) {
		super(location, direction, pos, inside);
		this.ship = ship;
		this.pose = pose;
		this.localPos = localPos;
		this.localFace = localFace;
		this.localLocation = localLocation;
		this.localDirection = localDirection;
		this.t = t;
	}

	/** Vaisseau touché. */
	public ShipEntity ship() {
		return ship;
	}

	/** Pose de l'instantané (celle de {@link #getLocation()}). */
	public ShipTransform pose() {
		return pose;
	}

	/** Bloc touché, repère local. */
	public BlockPos localPos() {
		return localPos;
	}

	/** Face touchée, repère local (départ intérieur : opposée au mouvement relatif). */
	public Direction localFace() {
		return localFace;
	}

	/** Point d'impact, repère local. */
	public Vec3 localLocation() {
		return localLocation;
	}

	/** Direction (unitaire) du mouvement du projectile vu du vaisseau, repère local. */
	public Vec3 localDirection() {
		return localDirection;
	}

	/** Fraction du tick (et du segment monde) à l'impact. */
	public double t() {
		return t;
	}
}
