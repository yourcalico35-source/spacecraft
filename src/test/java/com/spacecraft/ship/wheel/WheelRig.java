package com.spacecraft.ship.wheel;

import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.ContactSolver;
import com.spacecraft.ship.collision.IslandSolver;
import com.spacecraft.ship.collision.ShipImpact;
import com.spacecraft.ship.physics.MassProperties;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Véhicule de test sans {@code ShipEntity} : mêmes étapes que {@code ShipSimulation.tick} (début de tick du solveur, sous-pas
 * forces → vitesses → contacts et roues → pose, fin de tick), gravité (vecteur quelconque : une gravité inclinée sur un sol plat
 * reproduit une pente parfaite) et commandes des roues ({@link WheelDrive}) à chaque tick.
 *
 * <p>« Rover » (WHEELS_DESIGN V1) : châssis 3 × 1 × 5 de 12 t, quatre roues 1×1 aux coins (blocs de suspension de 600 kg),
 * avant du poste vers −Z (roues de devant en z = 0).
 */
final class WheelRig {
	static final double DT = ShipPhysics.TICK_SECONDS;
	static final double ROVER_MASS = 12_000.0;
	static final BlockState STONE = Blocks.STONE.defaultBlockState();

	final ShipBlockStorage storage = new ShipBlockStorage();
	final MassProperties massProperties = new MassProperties();
	final RigidBodyState state = new RigidBodyState();
	final CollisionBody body = new CollisionBody();
	final Vector3d centerOfMass = new Vector3d();
	final Matrix3d inverseInertia = new Matrix3d();
	final CollisionWorld world;
	final Vector3d gravity = new Vector3d(0.0, -9.81, 0.0);
	final List<WheelSet.Spec> specs = new ArrayList<>();
	final List<ShipImpact> impacts = new ArrayList<>();
	WheelSet wheels;
	double inverseMass;
	/** Commandes appliquées à chaque tick (vitesse du véhicule renseignée), ou null : commandes posées à la main. */
	WheelDrive.Controls controls = WheelDrive.Controls.IDLE;
	/** Sous-pas imposés (0 : règle de {@link ShipPhysics#substeps}). */
	int forcedSubsteps;
	/** Résolution par un îlot d'un seul corps ({@link IslandSolver}) au lieu de {@link ContactSolver#resolve}. */
	boolean island;
	int frozenTicks;

	WheelRig(CollisionWorld world) {
		this.world = world;
		body.setStorage(storage);
	}

	/** Rover de 12 t sur le monde, roues 1×1 en spécification par défaut, éventuellement retouchées. */
	static WheelRig rover(CollisionWorld world, java.util.function.UnaryOperator<WheelSet.Spec.Builder> tune) {
		return rover(world, tune, rig -> {
		});
	}

	/** Rover dont les roues sont retouchées par {@code tune}, avec des blocs ajoutés par {@code extra} avant la construction. */
	static WheelRig rover(CollisionWorld world, java.util.function.UnaryOperator<WheelSet.Spec.Builder> tune,
			java.util.function.Consumer<WheelRig> extra) {
		return rover(world, WheelSize.SMALL, tune, extra);
	}

	/** Rover de 12 t à quatre roues de la taille donnée. */
	static WheelRig rover(CollisionWorld world, WheelSize size, java.util.function.UnaryOperator<WheelSet.Spec.Builder> tune,
			java.util.function.Consumer<WheelRig> extra) {
		WheelRig rig = new WheelRig(world);
		double wheelMass = WheelSize.SMALL.definition().massKg();
		double armorMass = (ROVER_MASS - 4 * wheelMass) / 11.0;
		for (int x = 0; x <= 2; x++) {
			for (int z = 0; z <= 4; z++) {
				boolean corner = (x == 0 || x == 2) && (z == 0 || z == 4);
				rig.block(x, 0, z, corner ? wheelMass : armorMass);
			}
		}
		for (int z : new int[] {0, 4}) {
			rig.wheel(0, 0, z, -1.0, 0.0, 0.0, size, tune);
			rig.wheel(2, 0, z, 1.0, 0.0, 0.0, size, tune);
		}
		extra.accept(rig);
		return rig.build();
	}

	static WheelRig rover(CollisionWorld world) {
		return rover(world, b -> b);
	}

	WheelRig block(int x, int y, int z, double mass) {
		storage.setBlockState(x, y, z, STONE);
		massProperties.add(x, y, z, mass);
		return this;
	}

	/** Roue sur le bloc {@code (x, y, z)}, montée sur la face d'axe {@code a}. */
	WheelRig wheel(int x, int y, int z, double ax, double ay, double az, WheelSize size, java.util.function.UnaryOperator<WheelSet.Spec.Builder> tune) {
		specs.add(tune.apply(WheelSet.Spec.builder(size).at(x + 0.5, y + 0.5, z + 0.5).axis(ax, ay, az)).build());
		return this;
	}

	WheelRig build() {
		wheels = new WheelSet(specs);
		body.setWheels(wheels);
		massProperties.centerOfMass(centerOfMass);
		Matrix3d inertia = massProperties.inertiaAboutCenterOfMass(new Matrix3d());
		ShipPhysics.invertInertia(inertia, inverseInertia);
		inverseMass = 1.0 / massProperties.mass();
		return this;
	}

	/** Bloc local (0, 0, 0) au point monde {@code origin}, orientation {@code rotation} autour du centre de masse. */
	WheelRig place(double ox, double oy, double oz, Quaterniond rotation) {
		state.position.set(ox, oy, oz).add(centerOfMass);
		state.rotation.set(rotation);
		return this;
	}

	WheelRig place(double ox, double oy, double oz) {
		return place(ox, oy, oz, new Quaterniond());
	}

	/** Pose les roues à pleine détente juste au contact d'un sol plat en {@code groundY} (bas du châssis en y local 0). */
	WheelRig placeOnGround(double ox, double groundY, double oz) {
		WheelDefinitionView d = new WheelDefinitionView(specs.getFirst());
		return place(ox, groundY + d.restClearance(), oz);
	}

	double mass() {
		return massProperties.mass();
	}

	/** Borne d'accélération annoncée au solveur : gravité plus la force motrice maximale des roues. */
	double accelerationBound() {
		double force = 0.0;
		for (WheelSet.Spec spec : specs) {
			force += spec.maxForce();
		}
		return gravity.length() + force * inverseMass;
	}

	/** Un tick ; faux si le véhicule a été gelé. */
	boolean tick() {
		body.setStorage(storage);
		body.setBody(state, inverseMass, inverseInertia, centerOfMass);
		body.setAccelerationBounds(accelerationBound(), 0.0);
		if (controls != null) {
			WheelDrive.Controls c = controls;
			WheelDrive.apply(wheels, new WheelDrive.Controls(c.moveX(), c.moveY(), c.moveZ(), c.steer(), c.brake(), c.dampeners(), c.handbrake(),
				c.energy(), c.forwardX(), c.forwardY(), c.forwardZ(), c.upX(), c.upY(), c.upZ(), state.velocity.length()), centerOfMass);
		}
		if (!ContactSolver.beginTick(body, world, DT)) {
			frozenTicks++;
			return false;
		}
		int substeps = forcedSubsteps > 0 ? forcedSubsteps : ShipPhysics.substeps(pointSpeed(), DT);
		double h = DT / substeps;
		IslandSolver solver = null;
		if (island) {
			solver = new IslandSolver();
			solver.addDynamic(body, null);
		}
		Vector3d force = new Vector3d();
		for (int i = 0; i < substeps; i++) {
			force.set(gravity).mul(mass());
			ShipPhysics.integrateVelocity(state, inverseMass, inverseInertia, force, null, ShipPhysics.Settings.DEFAULT, h);
			if (solver != null) {
				solver.resolve(h);
			} else {
				ContactSolver.resolve(body, h);
			}
			ShipPhysics.integratePose(state, h);
		}
		ContactSolver.endTick(body);
		impacts.addAll(body.drainImpacts());
		return true;
	}

	void ticks(int count) {
		for (int i = 0; i < count; i++) {
			tick();
		}
	}

	double pointSpeed() {
		double[] b = new double[6];
		boolean any = body.worldBox(state, centerOfMass, 0.0, 0.0, 0.0, b);
		double radius = 0.0;
		if (any) {
			Vector3d c = state.position;
			double dx = Math.max(Math.abs(b[0] - c.x), Math.abs(b[3] - c.x));
			double dy = Math.max(Math.abs(b[1] - c.y), Math.abs(b[4] - c.y));
			double dz = Math.max(Math.abs(b[2] - c.z), Math.abs(b[5] - c.z));
			radius = Math.sqrt(dx * dx + dy * dy + dz * dz);
		}
		return state.velocity.length() + state.angularVelocity.length() * radius;
	}

	/** Commandes du pilote : translation (repère du corps), braquage global, freins, amortisseurs ; énergie pleine, poste vers −Z. */
	static WheelDrive.Controls controls(double moveX, double moveY, double moveZ, double steer, boolean brake, boolean dampeners,
			boolean handbrake) {
		return new WheelDrive.Controls(moveX, moveY, moveZ, steer, brake, dampeners, handbrake, 1.0, 0.0, 0.0, -1.0, 0.0, 1.0, 0.0, 0.0);
	}

	/** Hauteur monde du bas du châssis (y local 0) sous le centre de masse, véhicule non tourné. */
	double chassisBottom() {
		return state.position.y - centerOfMass.y;
	}

	/** Point monde d'un point local du corps. */
	Vector3d toWorld(double x, double y, double z) {
		Vector3d local = new Vector3d(x, y, z).sub(centerOfMass);
		return state.rotation.transform(local).add(state.position);
	}

	/** Lacet (rad) : angle de l'avant (−Z local) autour de +Y monde, positif vers la gauche (ouest). */
	double yaw() {
		Vector3d forward = state.rotation.transform(new Vector3d(0.0, 0.0, -1.0));
		return Math.atan2(-forward.x, -forward.z);
	}

	/** Compression moyenne des roues. */
	double meanCompression() {
		double sum = 0.0;
		for (int i = 0; i < wheels.size(); i++) {
			sum += wheels.compression(i);
		}
		return sum / wheels.size();
	}

	/** Raccourci sur la géométrie de la roue de tête pour poser le véhicule. */
	private record WheelDefinitionView(WheelSet.Spec spec) {
		/** Hauteur du bas du châssis au-dessus du sol, roues à pleine détente au contact. */
		double restClearance() {
			// Centre du bloc à 0,5 au-dessus du bas du châssis ; bas de roue à pleine détente : axleDrop + hauteur + rayon dessous.
			return spec.size().definition().axleDrop() + spec.height() + spec.radius() - 0.5;
		}
	}
}
