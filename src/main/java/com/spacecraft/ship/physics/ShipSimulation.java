package com.spacecraft.ship.physics;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.physics.world.SimBody;
import com.spacecraft.ship.physics.world.SingleShipBody;
import java.util.List;
import org.joml.Matrix3dc;
import org.joml.Vector3d;

/**
 * Boucle de simulation d'un tick : sous-pas (pour que les collisions ne laissent rien traverser), chacun =
 * somme des forces → intégration des vitesses → résolution des contacts → intégration de la pose.
 *
 * <p>Résoudre les contacts avant d'avancer la pose (et non après) évite qu'un vaisseau posé s'enfonce de
 * {@code g·dt²} à chaque sous-pas avant d'être repoussé : au repos, la gravité est annulée par l'impulsion de
 * contact et la pose ne bouge plus.
 *
 * <p>Depuis P8 (lot 0), la boucle porte sur un corps simulé ({@link SimBody}) : un vaisseau seul
 * ({@link SingleShipBody}) ou, au lot B, un groupe amarré. L'ancienne signature délègue à la nouvelle, avec des
 * résultats identiques bit à bit (JUnit {@code SimBodyParityTest}).
 */
public final class ShipSimulation {
	private ShipSimulation() {
	}

	/**
	 * Simule un tick de durée {@code dt}. Renvoie faux si le solveur de contacts a gelé le vaisseau
	 * (rien n'a été intégré, vitesses conservées).
	 */
	public static boolean tick(ShipEntity ship, RigidBodyState body, double inverseMass, Matrix3dc inverseInertiaLocal,
			ShipPhysics.Settings settings, double dt) {
		return tick(new SingleShipBody(ship, body, inverseMass, inverseInertiaLocal), settings, dt);
	}

	/** Simule un tick du corps avec le solveur de contacts enregistré ({@link ShipForces#contactSolver()}). */
	public static boolean tick(SimBody body, ShipPhysics.Settings settings, double dt) {
		return tick(body, ShipForces.contactSolver(), settings, dt);
	}

	/**
	 * Simule un tick de durée {@code dt} du corps avec ce solveur de contacts. Renvoie faux si le solveur a gelé le corps
	 * (rien n'a été intégré, vitesses conservées) ; sinon l'état est répercuté sur les membres ({@link SimBody#writeBack()}).
	 */
	public static boolean tick(SimBody body, ShipContactSolver solver, ShipPhysics.Settings settings, double dt) {
		if (!solver.beginTick(body, dt)) {
			return false;
		}
		RigidBodyState state = body.state();
		double inverseMass = body.inverseMass();
		Matrix3dc inverseInertiaLocal = body.inverseInertiaLocal();
		double pointSpeed = state.velocity.length() + state.angularVelocity.length() * body.boundingRadius();
		int substeps = ShipPhysics.substeps(pointSpeed, dt);
		double h = dt / substeps;
		Vector3d force = new Vector3d();
		Vector3d torque = new Vector3d();
		for (int i = 0; i < substeps; i++) {
			force.zero();
			torque.zero();
			body.accumulateForces(force, torque, h);
			ShipPhysics.integrateVelocity(state, inverseMass, inverseInertiaLocal, force, torque, settings, h);
			solver.resolve(body, h);
			boundSpeeds(body, solver, settings, false);
			ShipPhysics.integratePose(state, h);
		}
		solver.endTick(body);
		body.writeBack();
		return true;
	}

	/**
	 * Entre la résolution des contacts d'un sous-pas et le déplacement du corps (seul ou dans un îlot) : ses vitesses sont
	 * ramenées dans les bornes ({@link ShipPhysics#clampSpeeds}), et le solveur en est prévenu
	 * ({@link ShipContactSolver#speedsBounded}). Les contacts se résolvent après la borne de
	 * {@link ShipPhysics#integrateVelocity} : un choc peut laisser une vitesse au-delà (surtout de rotation, pour un petit corps
	 * heurté loin de son centre). Sans cette borne, elle déplaçait le corps pendant un sous-pas, et celle du dernier sous-pas
	 * était gardée telle quelle par un corps gelé au tick suivant, sauvegardée, et dimensionnait le tick suivant (sous-pas, zone
	 * balayée).
	 *
	 * <p>Une vitesse d'après contacts au-delà de {@value #RUNAWAY_FACTOR} fois la borne, ou qui n'est plus un nombre fini (le
	 * corps est alors arrêté), n'est pas l'effet d'un choc contre le terrain (un corps n'en ressort pas plus vite qu'il n'est
	 * arrivé) : c'est un défaut du solveur, ou un coup porté par un vaisseau bien plus rapide (bout d'un grand vaisseau en
	 * rotation). Elle est signalée au vaisseau-repère ({@link ShipEntity#reportRunaway}) pour laisser une trace au journal. La
	 * rotation n'est pas jugée : un petit corps heurté de biais à grande vitesse tourne légitimement bien plus vite que la borne.
	 *
	 * @param shipContact le corps a touché un autre vaisseau à ce tick (pour la trace)
	 */
	public static void boundSpeeds(SimBody body, ShipContactSolver solver, ShipPhysics.Settings settings, boolean shipContact) {
		RigidBodyState state = body.state();
		double maxLinear = settings.maxLinearSpeed();
		double maxAngular = settings.maxAngularSpeed();
		double linearSquared = state.velocity.lengthSquared();
		double angularSquared = state.angularVelocity.lengthSquared();
		if (linearSquared <= maxLinear * maxLinear && angularSquared <= maxAngular * maxAngular) {
			return;
		}
		boolean finite = Double.isFinite(linearSquared) && Double.isFinite(angularSquared);
		if (finite) {
			ShipPhysics.clampSpeeds(state, settings);
		} else {
			state.stop();
		}
		solver.speedsBounded(body);
		double linear = Math.sqrt(linearSquared);
		if ((!finite || linear > RUNAWAY_FACTOR * maxLinear) && body.frame() != null) {
			body.frame().reportRunaway(linear, shipContact);
		}
	}

	/** Facteur au-delà duquel une vitesse (par rapport à sa borne) est tenue pour un emballement et non pour un mouvement réel. */
	public static final double RUNAWAY_FACTOR = 2.0;

	/** Somme des bornes d'accélération linéaire (m/s²) des sources de forces, pour le tick qui commence. */
	public static double maxLinearAcceleration(ShipEntity ship) {
		double total = 0.0;
		for (ShipForceProvider provider : ShipForces.providers()) {
			total += provider.maxLinearAcceleration(ship);
		}
		return total;
	}

	/** Somme des bornes d'accélération angulaire (rad/s²) des sources de forces, pour le tick qui commence. */
	public static double maxAngularAcceleration(ShipEntity ship) {
		double total = 0.0;
		for (ShipForceProvider provider : ShipForces.providers()) {
			total += provider.maxAngularAcceleration(ship);
		}
		return total;
	}

	/** Vrai si une source de forces demande que le vaisseau reste éveillé. */
	public static boolean anyKeepsAwake(ShipEntity ship) {
		for (ShipForceProvider provider : ShipForces.providers()) {
			if (provider.keepsAwake(ship)) {
				return true;
			}
		}
		return false;
	}
}
