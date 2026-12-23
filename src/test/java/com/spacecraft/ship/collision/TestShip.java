package com.spacecraft.ship.collision;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.MassProperties;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Vaisseau de test sans {@code ShipEntity} : mêmes étapes que {@code ShipSimulation.tick} (début de tick du
 * solveur, sous-pas forces → vitesses → contacts → pose, fin de tick), avec la gravité comme seule force.
 * Chaque bloc pèse 1000 kg.
 */
final class TestShip {
	static final double DT = ShipPhysics.TICK_SECONDS;
	static final double BLOCK_MASS = 1000.0;

	final ShipBlockStorage storage = new ShipBlockStorage();
	final MassProperties massProperties = new MassProperties();
	final RigidBodyState state = new RigidBodyState();
	final CollisionBody body = new CollisionBody();
	final Vector3d centerOfMass = new Vector3d();
	final Matrix3d inertia = new Matrix3d();
	final Matrix3d inverseInertia = new Matrix3d();
	final CollisionWorld world;
	double inverseMass;
	double gravity = 9.81;
	/** Force monde constante en plus de la gravité (N) : une poussée de propulseurs. */
	final Vector3d push = new Vector3d();
	/** Borne d'accélération linéaire annoncée au solveur (marge de la phase large) ; NaN : celle de la gravité. */
	double accelerationBound = Double.NaN;
	int frozenTicks;
	/** Durée cumulée des appels au solveur (début de tick, sous-pas, fin de tick), en nanosecondes. */
	long solverNanos;
	/** Vrai pour tenir les relevés d'après contacts ci-dessous (à laisser faux dans une mesure de coût : ils ont le leur). */
	boolean probeContacts;
	/**
	 * Relevés pris autour de la résolution des contacts de chaque sous-pas, si {@link #probeContacts} : plus grandes vitesses
	 * d'après contacts (m/s, rad/s), avant toute borne de vitesse, et énergie cinétique (J) que les contacts ont rendue au corps :
	 * la plus forte remontée de leur travail cumulé ({@link #contactWork}) au-dessus de son plus bas. Contre un monde immobile, un
	 * contact freine ou dévie, il ne rend rien : cette remontée reste proche de zéro (reste du démarrage à chaud et des huit
	 * itérations), quelles que soient la gravité et la poussée, dont le travail n'y entre pas.
	 */
	double peakContactSpeed;
	double peakContactSpin;
	double contactEnergyGain;
	/** Travail cumulé des contacts sur le corps (J, négatif : ils dissipent) et son plus bas depuis la création. */
	private double contactWork;
	private double contactWorkLow;

	TestShip(CollisionWorld world) {
		this.world = world;
		body.setStorage(storage);
	}

	TestShip block(int x, int y, int z, BlockState blockState) {
		storage.setBlockState(x, y, z, blockState);
		massProperties.add(x, y, z, BLOCK_MASS);
		body.invalidateHull();
		return this;
	}

	TestShip box(int x0, int y0, int z0, int x1, int y1, int z1, BlockState blockState) {
		for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
			block(pos.getX(), pos.getY(), pos.getZ(), blockState);
		}
		return this;
	}

	/** Place le bloc local (0,0,0) au point monde {@code origin}, orientation identité. */
	TestShip place(double ox, double oy, double oz) {
		return place(ox, oy, oz, new Quaterniond());
	}

	/** Place le vaisseau tourné de {@code rotation} autour de son centre de masse, centre de masse en {@code origin + c}. */
	TestShip place(double ox, double oy, double oz, Quaterniond rotation) {
		massProperties.centerOfMass(centerOfMass);
		massProperties.inertiaAboutCenterOfMass(inertia);
		ShipPhysics.invertInertia(inertia, inverseInertia);
		inverseMass = 1.0 / massProperties.mass();
		state.position.set(ox, oy, oz).add(centerOfMass);
		state.rotation.set(rotation);
		return this;
	}

	double mass() {
		return massProperties.mass();
	}

	/** Un tick ; faux si le vaisseau a été gelé. */
	boolean tick() {
		long start = System.nanoTime();
		body.setStorage(storage);
		body.setBody(state, inverseMass, inverseInertia, centerOfMass);
		body.setAccelerationBounds(Double.isNaN(accelerationBound) ? Math.abs(gravity) + push.length() * inverseMass : accelerationBound, 0.0);
		if (!ContactSolver.beginTick(body, world, DT)) {
			frozenTicks++;
			solverNanos += System.nanoTime() - start;
			return false;
		}
		solverNanos += System.nanoTime() - start;
		double pointSpeed = state.velocity.length() + state.angularVelocity.length() * body.boundingRadius();
		int substeps = ShipPhysics.substeps(pointSpeed, DT);
		double h = DT / substeps;
		Vector3d force = new Vector3d();
		for (int i = 0; i < substeps; i++) {
			force.set(0.0, -gravity * mass(), 0.0).add(push);
			ShipPhysics.integrateVelocity(state, inverseMass, inverseInertia, force, null, ShipPhysics.Settings.DEFAULT, h);
			double before = probeContacts ? kineticEnergy() : 0.0;
			long solveStart = System.nanoTime();
			ContactSolver.resolve(body, h);
			solverNanos += System.nanoTime() - solveStart;
			if (probeContacts) {
				peakContactSpeed = Math.max(peakContactSpeed, state.velocity.length());
				peakContactSpin = Math.max(peakContactSpin, state.angularVelocity.length());
				contactWork += kineticEnergy() - before;
				contactWorkLow = Math.min(contactWorkLow, contactWork);
				contactEnergyGain = Math.max(contactEnergyGain, contactWork - contactWorkLow);
			}
			// Borne d'après contacts, comme ShipSimulation#boundSpeeds.
			if (ShipPhysics.clampSpeeds(state, ShipPhysics.Settings.DEFAULT)) {
				ContactSolver.speedsBounded(body);
			}
			ShipPhysics.integratePose(state, h);
		}
		long endStart = System.nanoTime();
		ContactSolver.endTick(body);
		solverNanos += System.nanoTime() - endStart;
		return true;
	}

	void ticks(int count) {
		for (int i = 0; i < count; i++) {
			tick();
		}
	}

	ShipTransform transform() {
		return new ShipTransform(state.position, state.rotation, centerOfMass);
	}

	/** Point monde d'un échantillon de coque. */
	Vector3d sampleWorld(int sample) {
		HullSamples hull = body.hull();
		return transform().localToWorld(hull.x(sample), hull.y(sample), hull.z(sample), new Vector3d());
	}

	/** Plus bas point de la coque (monde). */
	double minSampleY() {
		double min = Double.POSITIVE_INFINITY;
		for (int i = 0; i < body.hull().size(); i++) {
			min = Math.min(min, sampleWorld(i).y);
		}
		return min;
	}

	double maxSampleX() {
		double max = Double.NEGATIVE_INFINITY;
		for (int i = 0; i < body.hull().size(); i++) {
			max = Math.max(max, sampleWorld(i).x);
		}
		return max;
	}

	/** Énergie mécanique : cinétique (translation + rotation) et potentielle de pesanteur (J). */
	double energy() {
		return kineticEnergy() + mass() * gravity * state.position.y;
	}

	/** Énergie cinétique de translation et de rotation (J). */
	double kineticEnergy() {
		Matrix3d r = state.rotation.get(new Matrix3d());
		Matrix3d inertiaWorld = new Matrix3d(r).mul(inertia).mul(new Matrix3d(r).transpose());
		Vector3d iw = inertiaWorld.transform(new Vector3d(state.angularVelocity));
		return 0.5 * mass() * state.velocity.lengthSquared() + 0.5 * state.angularVelocity.dot(iw);
	}

	/**
	 * Pénétration maximale de la coque dans le monde : pour chaque échantillon dans une boîte du monde, distance à la
	 * face la plus proche de cette boîte.
	 */
	double maxHullPenetration() {
		double max = 0.0;
		for (int i = 0; i < body.hull().size(); i++) {
			Vector3d p = sampleWorld(i);
			max = Math.max(max, depthInside(world, p.x, p.y, p.z));
		}
		return max;
	}

	/**
	 * Profondeur d'un point dans les boîtes d'une grille (0 s'il est dehors) : distance à la plus proche face
	 * <em>libre</em> de sa boîte (une face collée à un bloc plein voisin est intérieure à la matière).
	 */
	static double depthInside(ShapeSource source, double x, double y, double z) {
		int bx = (int) Math.floor(x);
		int by = (int) Math.floor(y);
		int bz = (int) Math.floor(z);
		BlockBoxes boxes = source.boxesAt(bx, by, bz);
		int box = boxes.boxContaining(x - bx, y - by, z - bz);
		if (box < 0) {
			return 0.0;
		}
		double[] p = {x - bx, y - by, z - bz};
		double depth = 1.0;
		for (net.minecraft.core.Direction face : net.minecraft.core.Direction.values()) {
			if (HullSampler.onBlockBoundary(boxes, box, face)
				&& source.boxesAt(bx + face.getStepX(), by + face.getStepY(), bz + face.getStepZ()).isFull()) {
				continue;
			}
			int axis = face.getAxis().ordinal();
			boolean positive = face.getAxisDirection() == net.minecraft.core.Direction.AxisDirection.POSITIVE;
			depth = Math.min(depth, positive ? boxes.get(box, axis + 3) - p[axis] : p[axis] - boxes.get(box, axis));
		}
		return depth;
	}
}
