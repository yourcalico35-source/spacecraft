package com.spacecraft.test;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions.WheelDefinition;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.wheel.WheelGeometry;
import com.spacecraft.ship.wheel.WheelParams;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSize;
import com.spacecraft.test.WheelVehicles.Plan;
import com.spacecraft.test.WheelVehicles.RoverOptions;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Mesure géométrique de l'appui d'une roue sur le monde, indépendante des rayons de la physique ({@code WheelCast}) : des points de
 * la bande de roulement sont comparés aux boîtes de collision des vrais blocs. Sert aux GameTests du serveur (la roue est le cylindre
 * de sa taille, centre à la compression et au braquage courants) et aux tests client (les points sont les sommets du pneu dessiné).
 *
 * <p><b>Écart</b> ({@link #clearance}) d'un ensemble de points, en blocs : le plus petit écart vertical d'un point au dessus du bloc
 * sous lui. Nul : la roue est posée ; positif : elle flotte de cette hauteur ; négatif : elle est dans un bloc, de cette profondeur
 * (distance jusqu'à la face haute de la pile de boîtes qui contient le point le plus enfoncé).
 */
public final class WheelGround {
	/** Positions sur la largeur de la bande de roulement, en fractions de la demi-largeur (bords compris). */
	private static final double[] ACROSS = {-1.0, -0.75, -0.5, -0.25, 0.0, 0.25, 0.5, 0.75, 1.0};
	/** Pas angulaire de l'échantillonnage de la moitié basse du pneu (degrés). */
	private static final int ANGLE_STEP = 5;
	/** Blocs parcourus au plus vers le bas pour trouver le sol sous un point. */
	private static final int MAX_DROP = 4;
	private static final double EPSILON = 1.0e-7;

	private WheelGround() {
	}

	// --- Écart d'un nuage de points ----------------------------------------------------------------------------

	/** Écart de la roue décrite par {@code points} (monde) : voir la classe. {@code +∞} si aucun point n'a de sol sous lui. */
	public static double clearance(Level level, List<? extends Vector3dc> points) {
		double clearance = Double.POSITIVE_INFINITY;
		for (Vector3dc point : points) {
			double depth = depth(level, point.x(), point.y(), point.z());
			clearance = Math.min(clearance, depth > 0.0 ? -depth : drop(level, point.x(), point.y(), point.z()));
		}
		return clearance;
	}

	/** Profondeur du point sous la face haute de la pile de boîtes de collision qui le contient (0 : à l'air libre). */
	public static double depth(Level level, double x, double y, double z) {
		double top = y;
		for (int step = 0; step < MAX_DROP; step++) {
			double exit = topOfBoxAt(level, x, top + EPSILON, z);
			if (Double.isNaN(exit)) {
				break;
			}
			top = exit;
		}
		return top - y;
	}

	/** Distance du point (à l'air libre) à la première face haute sous lui, +∞ s'il n'y a rien sur {@value #MAX_DROP} blocs. */
	public static double drop(Level level, double x, double y, double z) {
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int blockX = (int) Math.floor(x);
		int blockZ = (int) Math.floor(z);
		for (int blockY = (int) Math.floor(y); blockY >= (int) Math.floor(y) - MAX_DROP; blockY--) {
			pos.set(blockX, blockY, blockZ);
			BlockState state = level.getBlockState(pos);
			double best = Double.NEGATIVE_INFINITY;
			for (AABB box : state.getCollisionShape(level, pos).toAabbs()) {
				double top = blockY + box.maxY;
				if (x - blockX >= box.minX && x - blockX <= box.maxX && z - blockZ >= box.minZ && z - blockZ <= box.maxZ && top <= y + EPSILON) {
					best = Math.max(best, top);
				}
			}
			if (best > Double.NEGATIVE_INFINITY) {
				return y - best;
			}
		}
		return Double.POSITIVE_INFINITY;
	}

	/** Face haute (monde) de la boîte de collision qui contient le point, ou NaN. */
	private static double topOfBoxAt(Level level, double x, double y, double z) {
		BlockPos pos = BlockPos.containing(x, y, z);
		BlockState state = level.getBlockState(pos);
		for (AABB box : state.getCollisionShape(level, pos).toAabbs()) {
			if (x - pos.getX() >= box.minX && x - pos.getX() <= box.maxX && y - pos.getY() >= box.minY && y - pos.getY() < box.maxY
				&& z - pos.getZ() >= box.minZ && z - pos.getZ() <= box.maxZ) {
				return pos.getY() + box.maxY;
			}
		}
		return Double.NaN;
	}

	// --- Roue de la physique : le cylindre de sa taille -----------------------------------------------------------

	/**
	 * Points de la moitié basse de la bande de roulement du cylindre d'une roue (rayon et largeur de sa taille), centre à la
	 * compression {@code compression}, sens de roulement {@code rolling} (braquage compris ; repère de la spécification), placés
	 * dans le monde par {@code transform} (null : le repère de la spécification est déjà le monde, roue d'un bloc du monde).
	 */
	public static List<Vector3d> cylinder(WheelSet.Spec spec, double compression, double[] rolling, @Nullable ShipTransform transform) {
		WheelDefinition definition = spec.size().definition();
		double r = definition.radius();
		double halfWidth = definition.width() * 0.5;
		double[] center = new double[3];
		WheelGeometry.center(spec, compression, center);
		// Axe de roue braqué : haut × sens de roulement (comme WheelState#steer).
		double ax = spec.upY() * rolling[2] - spec.upZ() * rolling[1];
		double ay = spec.upZ() * rolling[0] - spec.upX() * rolling[2];
		double az = spec.upX() * rolling[1] - spec.upY() * rolling[0];
		List<Vector3d> points = new ArrayList<>();
		for (double across : ACROSS) {
			double s = across * halfWidth;
			for (int degrees = -90; degrees <= 90; degrees += ANGLE_STEP) {
				double angle = Math.toRadians(degrees);
				double along = r * Math.sin(angle);
				double down = r * Math.cos(angle);
				Vector3d point = new Vector3d(center[0] + ax * s + rolling[0] * along - spec.upX() * down,
					center[1] + ay * s + rolling[1] * along - spec.upY() * down, center[2] + az * s + rolling[2] * along - spec.upZ() * down);
				points.add(transform == null ? point : transform.localToWorld(point, new Vector3d()));
			}
		}
		return points;
	}

	/** Écart de la roue physique {@code index} du vaisseau, à sa pose, sa compression et son braquage courants. */
	public static double clearance(Level level, ShipEntity ship, int index) {
		WheelSet wheels = ship.getCollisionBody().wheels();
		if (wheels == null || index >= wheels.size()) {
			throw new IllegalStateException("roue physique " + index + " absente");
		}
		double[] rolling = new double[3];
		wheels.rollingDirection(index, rolling);
		return clearance(level, cylinder(wheels.spec(index), wheels.compression(index), rolling, ship.getTransform()));
	}

	/** Écarts extrêmes des roues physiques du vaisseau : {@code {le plus bas, le plus haut}} ({@code NaN} sans roue physique). */
	public static double[] clearances(Level level, ShipEntity ship) {
		WheelSet wheels = ship.getCollisionBody().wheels();
		if (wheels == null || wheels.size() == 0) {
			return new double[] {Double.NaN, Double.NaN};
		}
		double min = Double.POSITIVE_INFINITY;
		double max = Double.NEGATIVE_INFINITY;
		for (int i = 0; i < wheels.size(); i++) {
			double clearance = clearance(level, ship, i);
			min = Math.min(min, clearance);
			max = Math.max(max, clearance);
		}
		return new double[] {min, max};
	}

	// --- Véhicules d'essai hors piste (monde d'un test client) --------------------------------------------------------

	/** Plan du véhicule d'essai d'une taille de roue : rover (1×1), camion (2×2), porteur (3×3). */
	static Plan plan(WheelSize size) {
		return switch (size) {
			case SMALL -> WheelVehicles.rover(RoverOptions.PLAIN);
			case MEDIUM -> WheelVehicles.truck();
			case LARGE -> WheelVehicles.carrier();
		};
	}

	/**
	 * Pose le véhicule d'essai de la taille {@code size} sur un sol plat dont le dessus est en {@code floorY} : coin nord-ouest du
	 * châssis en {@code (x, z)}, avant vers le nord, roues à pleine détente au contact du sol (il se tasse ensuite sur ses ressorts).
	 */
	public static ShipEntity spawn(ServerLevel level, WheelSize size, double x, double floorY, double z) {
		Plan plan = plan(size);
		return WheelVehicles.place(level, plan, BlockPos.containing(x, floorY, z), x, floorY + plan.restClearance(), z).ship();
	}

	/** Règle toutes les roues du vaisseau (réglages ramenés dans les bornes de leur taille). */
	public static void tune(ShipEntity ship, UnaryOperator<WheelParams> change) {
		for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
			if (blockEntity instanceof WheelSuspensionBlockEntity wheel) {
				wheel.update(change);
			}
		}
	}
}
