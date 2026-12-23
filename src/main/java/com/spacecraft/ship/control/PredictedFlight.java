package com.spacecraft.ship.control;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.ContactSolver;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipContactSolver;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.ShipSimulation;
import com.spacecraft.ship.physics.world.SimBody;
import com.spacecraft.ship.wheel.WheelDrive;
import com.spacecraft.ship.wheel.WheelSet;
import java.util.List;
import java.util.function.Supplier;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Modèle de vol du vaisseau piloté (P8_DESIGN §8.2, lot E), code commun sans dépendance au client ni au serveur : un tick du
 * vaisseau seul, avec la même boucle que le serveur ({@link ShipSimulation#tick(SimBody, ShipContactSolver, ShipPhysics.Settings,
 * double)} : mêmes sous-pas, forces → vitesses → contacts → pose) et les mêmes forces que les deux sources enregistrées
 * ({@code GravityForce} puis {@link ShipController}, dans cet ordre, par {@link FlightForces}), avec les paramètres reçus
 * du serveur ({@link FlightModel}). Sans contact et aux mêmes paramètres, le résultat est celui du serveur bit à bit (JUnit
 * {@code PredictedFlightParityTest}, GameTest {@code predictionMatchesServerFlight}).
 *
 * <p>Contacts avec le monde facultatifs ({@link Contacts}) : cœur de {@link ContactSolver} sur un état de collision propre à
 * la prédiction et un monde lu sans chargement ; les chocs sont ignorés (les dégâts restent au serveur). Pas de contact
 * avec les autres vaisseaux (la prédiction est coupée à leur contact). Une instance par fil.
 *
 * <p>Roues (WHEELS_DESIGN, lot R3) : si le corps de collision porte un jeu de roues (celui du serveur, {@code ShipWheelsPayload}),
 * leurs commandes du tick sont posées avant le début de tick du solveur comme le fait {@code WheelService#prepare}
 * ({@link WheelDrive#apply} : entrée ramenée au repère du vaisseau, braquage global {@code s}, Espace, amortisseurs, frein à main,
 * énergie du modèle, vitesse au début du tick) ; la borne d'accélération ajoute {@code Σ F_max × énergie / m} ; roues au sol à la
 * fin du tick précédent : la gravité n'est plus compensée et, sans commande de lacet, les gyroscopes laissent le lacet libre
 * ({@code ShipController#prepare}). Un vaisseau sans roue suit exactement le chemin d'avant.
 */
public final class PredictedFlight {
	/** Gravité du vaisseau, naturelle et des générateurs, au point monde (m/s², repère monde, écrite dans {@code dest}), ou null si elle est désactivée. */
	@FunctionalInterface
	public interface GravitySource {
		@Nullable Vector3d at(double x, double y, double z, Vector3d dest);
	}

	/**
	 * Collisions avec le monde : état de collision propre à la prédiction (stockage du vaisseau déjà associé) et monde lu
	 * pendant un tick (une instance neuve par tick : son cache de chunks ne vaut qu'un tick).
	 */
	public record Contacts(CollisionBody body, Supplier<CollisionWorld> world) {
	}

	private final FlightForces forces = new FlightForces();
	private final Body body = new Body();
	private final Solver solver = new Solver();
	/** Modèle dont l'inertie inverse est en cache. */
	private @Nullable FlightModel inverted;
	private final Matrix3d inverseInertia = new Matrix3d();
	/** Patins au contact du monde à la fin du dernier tick : les amortisseurs ne compensent plus la gravité (comme le serveur). */
	private boolean gearsTouching;
	/** Roues au contact du monde à la fin du dernier tick : gravité portée, lacet libre sans commande de lacet (comme le serveur). */
	private boolean wheelsTouching;
	private boolean lastFrozen;

	/** Réglages d'intégration du serveur ({@code ShipEntity#physicsSettings}) : vitesses maximales et amortissements. */
	public static ShipPhysics.Settings settings() {
		return new ShipPhysics.Settings(ShipSettings.maxLinearSpeed, ShipSettings.maxAngularSpeed, ShipSettings.linearDamping,
			ShipSettings.angularDamping);
	}

	/** Contact des patins pour le prochain tick (repris du serveur au rebasage). */
	public void setGearsTouching(boolean gearsTouching) {
		this.gearsTouching = gearsTouching;
	}

	public boolean gearsTouching() {
		return gearsTouching;
	}

	/** Contact des roues pour le prochain tick (repris du serveur au rebasage : drapeau {@code WHEELS_TOUCHING} du modèle). */
	public void setWheelsTouching(boolean wheelsTouching) {
		this.wheelsTouching = wheelsTouching;
	}

	public boolean wheelsTouching() {
		return wheelsTouching;
	}

	/** Le dernier tick a été gelé : monde indisponible dans la zone balayée (rien n'a été intégré). */
	public boolean lastFrozen() {
		return lastFrozen;
	}

	/**
	 * Commandes des 6 directions de poussée au dernier sous-pas du dernier tick ({@code ShipControlState#throttle} du serveur, au bit
	 * près sans contact), écrites dans {@code dest} : effets de poussée du pilote (THRUSTER_EFFECTS_DESIGN §3.4). Nulles si le modèle
	 * est inactif ou si le tick a été gelé (comme le serveur, qui n'enregistre alors aucune commande).
	 */
	public double[] throttle(double[] dest) {
		System.arraycopy(body.throttle, 0, dest, 0, 6);
		return dest;
	}

	/**
	 * Un tick de durée {@code dt} de l'état {@code state} (modifié en place) sous l'entrée {@code input} (bornée comme par le
	 * serveur) et le réglage d'amortisseurs {@code dampeners}.
	 *
	 * @param centerOfMass   centre de masse local (pour les contacts)
	 * @param boundingRadius distance maximale du centre de masse à un coin des blocs (nombre de sous-pas)
	 * @param contacts       collisions avec le monde, ou null (vol libre)
	 * @return faux si le tick a été gelé (monde indisponible) : rien n'a été intégré, comme le serveur
	 */
	public boolean step(RigidBodyState state, FlightModel model, PilotInput input, boolean dampeners, Vector3dc centerOfMass,
			double boundingRadius, GravitySource gravity, @Nullable Contacts contacts, ShipPhysics.Settings settings, double dt) {
		return step(state, model, input, dampeners, false, 0.0, centerOfMass, boundingRadius, gravity, contacts, settings, dt);
	}

	/**
	 * Comme la méthode précédente, avec les commandes des roues (WHEELS_DESIGN, lot R3) : frein à main {@code handbrake} et braquage
	 * global {@code steer} en vigueur à ce tick (déjà avancé, comme {@code WheelService#advanceSteer} au pré-tick du serveur). Sans
	 * jeu de roues sur le corps de {@code contacts}, ils sont sans effet.
	 */
	public boolean step(RigidBodyState state, FlightModel model, PilotInput input, boolean dampeners, boolean handbrake, double steer,
			Vector3dc centerOfMass, double boundingRadius, GravitySource gravity, @Nullable Contacts contacts, ShipPhysics.Settings settings,
			double dt) {
		if (inverted != model) {
			model.inverseInertia(inverseInertia);
			inverted = model;
		}
		body.prepare(state, model, input.sanitized(), dampeners, handbrake, steer, centerOfMass, boundingRadius, gravity, contacts);
		solver.contacts = contacts;
		solver.world = contacts == null ? null : contacts.world().get();
		boolean simulated = ShipSimulation.tick(body, solver, settings, dt);
		solver.world = null;
		lastFrozen = !simulated;
		return simulated;
	}

	/** Corps simulé : l'état prédit, la masse et l'inertie du modèle, les forces de gravité et de commande. */
	private final class Body implements SimBody {
		private RigidBodyState state = new RigidBodyState();
		private FlightModel model;
		private boolean dampeners;
		private final Vector3d centerOfMass = new Vector3d();
		private double boundingRadius;
		private GravitySource gravity;
		private @Nullable Contacts contacts;
		private final Vector3d moveCommand = new Vector3d();
		private final Vector3d targetOmega = new Vector3d();
		private final Vector3d gravityWorld = new Vector3d();
		private final double[] throttle = new double[6];
		private PilotInput input = PilotInput.ZERO;
		private boolean handbrake;
		private double steer;
		/** Axe local du lacet laissé libre par les gyroscopes ce tick (roues au sol, sans commande de lacet), ou −1. */
		private int freeYawAxis = -1;

		void prepare(RigidBodyState state, FlightModel model, PilotInput input, boolean dampeners, boolean handbrake, double steer,
				Vector3dc centerOfMass, double boundingRadius, GravitySource gravity, @Nullable Contacts contacts) {
			this.state = state;
			this.model = model;
			this.input = input;
			this.dampeners = dampeners;
			this.handbrake = handbrake;
			this.steer = steer;
			this.centerOfMass.set(centerOfMass);
			this.boundingRadius = boundingRadius;
			this.gravity = gravity;
			this.contacts = contacts;
			FlightForces.commands(input, model.orientation(), model.maxTorque(), model.inertia(), moveCommand, targetOmega);
			// Commandes du tick (effets de poussée) : réécrites à chaque sous-pas ; nulles si aucun sous-pas ne les écrit (modèle
			// inactif, tick gelé), comme le serveur.
			java.util.Arrays.fill(throttle, 0.0);
			// Comme ShipController#prepare : roues au sol à la fin du tick précédent et aucune commande de lacet.
			freeYawAxis = wheelsTouching && input.yaw() == 0.0F ? ShipController.yawAxis(model.orientation()) : -1;
		}

		/** Jeu de roues du corps de collision, ou null (vol libre, vaisseau sans roue). */
		@Nullable WheelSet wheels() {
			return contacts == null ? null : contacts.body().wheels();
		}

		/**
		 * Commandes du tick des roues, comme {@code WheelService#prepare} pour un vaisseau seul : entrée ramenée du repère du poste
		 * à celui du vaisseau, braquage global, frein (Espace), amortisseurs, frein à main, énergie, vitesse au début du tick,
		 * centre de masse du corps.
		 */
		void applyWheelCommands(WheelSet wheels) {
			Quaterniond seat = SeatFrame.rotation(model.orientation(), new Quaterniond());
			Vector3d forward = seat.transform(new Vector3d(0.0, 0.0, -1.0));
			Vector3d up = seat.transform(new Vector3d(0.0, 1.0, 0.0));
			WheelDrive.apply(wheels, new WheelDrive.Controls(moveCommand.x, moveCommand.y, moveCommand.z, steer, input.up() > 0.0F, dampeners,
				handbrake, model.wheelPower(), forward.x, forward.y, forward.z, up.x, up.y, up.z, state.velocity.length()), centerOfMass);
		}

		@Override
		public List<ShipEntity> members() {
			return List.of();
		}

		@Override
		public @Nullable ShipEntity frame() {
			return null;
		}

		@Override
		public RigidBodyState state() {
			return state;
		}

		@Override
		public double inverseMass() {
			return model.inverseMass();
		}

		@Override
		public Matrix3dc inverseInertiaLocal() {
			return inverseInertia;
		}

		@Override
		public Vector3dc centerOfMassLocal() {
			return centerOfMass;
		}

		@Override
		public double boundingRadius() {
			return boundingRadius;
		}

		@Override
		public CollisionBody collision() {
			if (contacts == null) {
				throw new IllegalStateException("prédiction sans contacts");
			}
			return contacts.body();
		}

		@Override
		public CollisionWorld collisionWorld() {
			if (solver.world == null) {
				throw new IllegalStateException("prédiction sans contacts");
			}
			return solver.world;
		}

		/** {@code GravityForce} puis {@code ShipController}, dans l'ordre d'enregistrement du serveur (même arithmétique). */
		@Override
		public void accumulateForces(Vector3d force, Vector3d torque, double h) {
			Vector3d g = gravity.at(state.position.x, state.position.y, state.position.z, gravityWorld);
			if (g != null) {
				force.fma(model.mass(), g);
			}
			if (model.isActive()) {
				forces.accumulate(moveCommand, targetOmega, model.maxThrust(), model.maxTorque(), dampeners, model.mass(), model.inertia(),
					state, g != null && !gearsTouching && !wheelsTouching ? g : null, freeYawAxis, throttle, force, torque);
			}
		}

		@Override
		public boolean keepsAwake() {
			return false;
		}

		/**
		 * Comme {@code GravityForce#maxLinearAcceleration} plus {@code ShipController#maxLinearAcceleration} plus
		 * {@code WheelService#maxLinearAcceleration} ({@code Σ F_max × énergie / m} des roues motrices), dans cet ordre.
		 */
		@Override
		public double maxLinearAcceleration() {
			Vector3d g = gravity.at(state.position.x, state.position.y, state.position.z, gravityWorld);
			double total = g == null ? 0.0 : g.length();
			if (model.isActive() && model.mass() > 0.0) {
				total += model.totalThrust() / model.mass();
			}
			WheelSet wheels = wheels();
			if (wheels != null) {
				double force = 0.0;
				for (int i = 0; i < wheels.size(); i++) {
					WheelSet.Spec spec = wheels.spec(i);
					if (spec.propulsion()) {
						force += spec.maxForce();
					}
				}
				double mass = model.mass();
				total += mass > 0.0 ? force * model.wheelPower() / mass : 0.0;
			}
			return total;
		}

		/** Comme {@code ShipController#maxAngularAcceleration}. */
		@Override
		public double maxAngularAcceleration() {
			if (!model.isActive() || model.maxTorque() <= 0.0) {
				return 0.0;
			}
			Matrix3d inverse = inverseInertia;
			double norm = Math.max(Math.abs(inverse.m00) + Math.abs(inverse.m10) + Math.abs(inverse.m20),
				Math.max(Math.abs(inverse.m01) + Math.abs(inverse.m11) + Math.abs(inverse.m21),
					Math.abs(inverse.m02) + Math.abs(inverse.m12) + Math.abs(inverse.m22)));
			return Math.sqrt(3.0) * model.maxTorque() * norm;
		}

		@Override
		public void writeBack() {
		}
	}

	/**
	 * Contacts avec le monde par le cœur de {@link ContactSolver} (mêmes appels que son adaptateur {@link SimBody}), chocs
	 * ignorés ; rien sans {@link Contacts}.
	 */
	private final class Solver implements ShipContactSolver {
		private @Nullable Contacts contacts;
		private @Nullable CollisionWorld world;

		@Override
		public boolean beginTick(SimBody simBody, double dt) {
			if (contacts == null || world == null) {
				return true;
			}
			CollisionBody collision = contacts.body();
			collision.setBody(simBody.state(), simBody.inverseMass(), simBody.inverseInertiaLocal(), simBody.centerOfMassLocal());
			WheelSet wheels = collision.wheels();
			if (wheels != null) {
				// Roues : commandes du tick avant le premier sous-pas, comme WheelService#prepare (appelé par la borne d'accélération).
				body.applyWheelCommands(wheels);
			}
			collision.setAccelerationBounds(simBody.maxLinearAcceleration(), simBody.maxAngularAcceleration());
			return ContactSolver.beginTick(collision, world, dt);
		}

		@Override
		public void resolve(SimBody simBody, double dt) {
			if (contacts == null) {
				return;
			}
			CollisionBody collision = contacts.body();
			collision.setBody(simBody.state(), simBody.inverseMass(), simBody.inverseInertiaLocal(), simBody.centerOfMassLocal());
			ContactSolver.resolve(collision, dt);
		}

		@Override
		public void speedsBounded(SimBody simBody) {
			if (contacts != null) {
				ContactSolver.speedsBounded(contacts.body());
			}
		}

		@Override
		public void endTick(SimBody simBody) {
			if (contacts == null) {
				return;
			}
			CollisionBody collision = contacts.body();
			ContactSolver.endTick(collision);
			collision.drainImpacts();
			gearsTouching = collision.gearsTouching();
			wheelsTouching = collision.wheelsTouching();
		}
	}
}
