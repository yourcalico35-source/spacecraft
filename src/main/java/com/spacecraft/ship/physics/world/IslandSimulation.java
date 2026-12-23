package com.spacecraft.ship.physics.world;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.ContactSolver;
import com.spacecraft.ship.collision.IslandSolver;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.ShipSimulation;
import java.util.List;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Tick d'un îlot de plusieurs corps (P8_DESIGN §4.4, lot A) : la boucle de {@code ShipSimulation} étendue à tous les corps
 * de l'îlot, avec un solveur commun ({@link IslandSolver}).
 *
 * <ol>
 *   <li>début de tick de chaque corps simulé ({@link ContactSolver#beginTick(SimBody, double)} : zone balayée contre le
 *       monde) ; un corps gelé (zone non chargée) devient statique pour les autres pendant ce tick ;</li>
 *   <li>paires candidates : boîtes balayées qui se recoupent (au moins un corps simulé) ;</li>
 *   <li>{@code n = max} des sous-pas des corps ; à chaque sous-pas : forces et vitesses de chaque corps, contacts de l'îlot
 *       ({@link IslandSolver#resolve}), avance des poses ;</li>
 *   <li>fin de tick : trains d'atterrissage et chocs de chaque corps simulé ({@link ContactSolver#endTick(SimBody)}),
 *       {@link SimBody#writeBack()}, chocs des obstacles remis à leurs écouteurs.</li>
 * </ol>
 * Pur côté jeu : les corps peuvent être des corps de test (JUnit {@code ShipPairContactTest}).
 */
public final class IslandSimulation {
	private static final ContactSolver CONTACTS = new ContactSolver();

	private IslandSimulation() {
	}

	/**
	 * Obstacle de l'îlot : vaisseau (ou corps de test) immobile ce tick, de masse infinie.
	 *
	 * @param key identifiant stable (entité) pour la mémoire des paires
	 */
	public record Obstacle(CollisionBody collision, RigidBodyState state, Vector3dc centerOfMass, @Nullable ShipEntity frame, int key) {
		/** Obstacle formé par un vaisseau à sa pose courante (état copié, vitesse ignorée). */
		public static Obstacle of(ShipEntity ship) {
			RigidBodyState state = new RigidBodyState();
			state.position.set(ship.getTransform().position());
			state.rotation.set(ship.getTransform().rotation());
			CollisionBody collision = ship.getCollisionBody();
			collision.bindShip(ship, ship.getStorage());
			return new Obstacle(collision, state, new Vector3d(ship.getCenterOfMass()), ship, ship.getId());
		}
	}

	/** Résultat d'un tick d'îlot. */
	public record Result(boolean[] simulated, double[] obstacleImpulses, boolean[] dynamicShipContact, boolean[] obstacleShipContact,
			int pairContacts, int pairs) {
	}

	/**
	 * Simule un tick de durée {@code dt} des corps {@code dynamic} (clés {@code dynamicKeys} pour la mémoire des paires) parmi
	 * les obstacles. {@code simulated[i]} est faux si le corps a été gelé (rien d'intégré, vitesses conservées).
	 */
	public static Result simulate(List<SimBody> dynamic, int[] dynamicKeys, List<Obstacle> obstacles, IslandSolver.PairCaches caches,
			ShipPhysics.Settings settings, double dt) {
		int n = dynamic.size();
		boolean[] simulated = new boolean[n];
		IslandSolver solver = new IslandSolver();
		int[] solverIndex = new int[n + obstacles.size()];
		double[][] boxes = new double[n + obstacles.size()][];
		boolean[] isDynamic = new boolean[n + obstacles.size()];
		int[] keys = new int[n + obstacles.size()];
		for (int i = 0; i < n; i++) {
			SimBody body = dynamic.get(i);
			simulated[i] = CONTACTS.beginTick(body, dt);
			CollisionBody collision = body.collision();
			double[] box = new double[6];
			if (simulated[i]) {
				solverIndex[i] = solver.addDynamic(collision, body.frame());
				boxes[i] = collision.worldBox(body.state(), body.centerOfMassLocal(), body.maxLinearAcceleration(),
					body.maxAngularAcceleration(), dt, box) ? box : null;
				isDynamic[i] = true;
			} else {
				// Gelé : statique pour les autres pendant ce tick, à sa pose.
				solverIndex[i] = solver.addStatic(collision, body.state(), body.centerOfMassLocal(), body.frame());
				boxes[i] = collision.worldBox(body.state(), body.centerOfMassLocal(), 0.0, 0.0, 0.0, box) ? box : null;
			}
			keys[i] = dynamicKeys[i];
		}
		for (int j = 0; j < obstacles.size(); j++) {
			Obstacle obstacle = obstacles.get(j);
			int index = n + j;
			solverIndex[index] = solver.addStatic(obstacle.collision(), obstacle.state(), obstacle.centerOfMass(), obstacle.frame());
			double[] box = new double[6];
			boxes[index] = obstacle.collision().worldBox(obstacle.state(), obstacle.centerOfMass(), 0.0, 0.0, 0.0, box) ? box : null;
			keys[index] = obstacle.key();
		}
		for (int i = 0; i < boxes.length; i++) {
			for (int j = i + 1; j < boxes.length; j++) {
				if ((isDynamic[i] || isDynamic[j]) && boxes[i] != null && boxes[j] != null && IslandBuilder.overlaps(boxes[i], boxes[j])) {
					solver.addPair(solverIndex[i], solverIndex[j], caches.get(IslandSolver.PairCaches.key(keys[i], keys[j])));
				}
			}
		}

		int substeps = 1;
		for (int i = 0; i < n; i++) {
			if (simulated[i]) {
				SimBody body = dynamic.get(i);
				double pointSpeed = body.state().velocity.length() + body.state().angularVelocity.length() * body.boundingRadius();
				substeps = Math.max(substeps, ShipPhysics.substeps(pointSpeed, dt));
			}
		}
		double h = dt / substeps;
		Vector3d force = new Vector3d();
		Vector3d torque = new Vector3d();
		int pairContacts = 0;
		for (int step = 0; step < substeps; step++) {
			for (int i = 0; i < n; i++) {
				if (simulated[i]) {
					SimBody body = dynamic.get(i);
					force.zero();
					torque.zero();
					body.accumulateForces(force, torque, h);
					ShipPhysics.integrateVelocity(body.state(), body.inverseMass(), body.inverseInertiaLocal(), force, torque, settings, h);
				}
			}
			solver.resolve(h);
			pairContacts = solver.lastPairContacts();
			for (int i = 0; i < n; i++) {
				if (simulated[i]) {
					SimBody body = dynamic.get(i);
					ShipSimulation.boundSpeeds(body, CONTACTS, settings, solver.shipContact(solverIndex[i]));
					ShipPhysics.integratePose(body.state(), h);
				}
			}
		}

		boolean[] dynamicContact = new boolean[n];
		for (int i = 0; i < n; i++) {
			SimBody body = dynamic.get(i);
			dynamicContact[i] = solver.shipContact(solverIndex[i]);
			if (simulated[i]) {
				CONTACTS.endTick(body);
				body.writeBack();
			} else {
				ContactSolver.dispatchImpacts(body.collision(), body.frame());
			}
		}
		double[] impulses = new double[obstacles.size()];
		boolean[] obstacleContact = new boolean[obstacles.size()];
		for (int j = 0; j < obstacles.size(); j++) {
			Obstacle obstacle = obstacles.get(j);
			impulses[j] = solver.receivedImpulse(solverIndex[n + j]);
			obstacleContact[j] = solver.shipContact(solverIndex[n + j]);
			ContactSolver.dispatchImpacts(obstacle.collision(), obstacle.frame());
		}
		return new Result(simulated, impulses, dynamicContact, obstacleContact, pairContacts, solver.pairCount());
	}
}
