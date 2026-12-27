package com.spacecraft.ship.collision;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipContactSolver;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.world.SimBody;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSolver;
import java.util.List;
import java.util.Locale;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Résolution des contacts vaisseau↔monde par impulsions séquentielles (ARCHITECTURE §4.1), le monde ayant une
 * masse infinie.
 *
 * <ul>
 *   <li>Impulsion normale {@code j = −(1+e)(v_p·n) / (1/m + n·((I_w⁻¹(r×n))×r))}, cumulée et bornée à ≥ 0,
 *       {@value #ITERATIONS} itérations ; restitution {@code e} = {@value #RESTITUTION} au-delà de
 *       {@value #RESTITUTION_THRESHOLD} m/s d'approche, 0 en dessous ; contact spéculatif (écart {@code s > 0}) :
 *       {@code v_n ≥ −s/dt}, le point arrive au plus contre la face.</li>
 *   <li>Frottement de Coulomb sur deux tangentes, μ = {@value #FRICTION}, borné au disque {@code μ·λ_n}.</li>
 *   <li>Correction de position de Baumgarte, β = {@value #BAUMGARTE}, tolérance {@value #SLOP} bloc, par
 *       pseudo-impulsions séparées (« split impulse ») : la sortie d'une pénétration déplace la pose sans laisser de
 *       vitesse, donc sans rebond ni gain d'énergie.</li>
 *   <li>Démarrage à chaud : les impulsions du sous-pas précédent (même point, même face) sont réappliquées, ce
 *       qui stabilise les piles de contacts au repos (le vaisseau peut s'endormir).</li>
 * </ul>
 *
 * Les méthodes statiques forment le cœur testable ({@link CollisionBody}, {@link CollisionWorld}) ; l'instance
 * adapte ce cœur à un corps simulé ({@link SimBody} : vaisseau seul, ou groupe amarré au lot B) pour {@code ShipSimulation}.
 *
 * <p>Roues (WHEELS_DESIGN §1, lot R0) : un corps qui en porte ({@link CollisionBody#setWheels}) résout leurs contraintes
 * ({@link WheelSolver}) dans la même boucle, avant ses contacts à chaque itération ; ses contacts « jante » s'ajoutent aux
 * contacts ordinaires après le plafond. Un corps sans roue suit exactement le chemin d'avant.
 */
public final class ContactSolver implements ShipContactSolver {
	public static final int ITERATIONS = 8;
	public static final double FRICTION = 0.6;
	public static final double RESTITUTION = 0.1;
	/** Vitesse d'approche (m/s) au-delà de laquelle le contact rebondit. */
	public static final double RESTITUTION_THRESHOLD = 1.0;
	public static final double BAUMGARTE = 0.2;
	/** Pénétration tolérée (blocs) : en dessous, aucune correction de position (pas de tremblement). */
	public static final double SLOP = 0.01;
	/** Vitesse d'approche (m/s) à partir de laquelle un contact est rapporté comme un choc. */
	public static final double IMPACT_SPEED = RESTITUTION_THRESHOLD;
	/**
	 * Pénétration (blocs) au-delà de laquelle le corps chevauche son obstacle (vaisseau créé, rechargé, transféré ou déplacé
	 * dans le terrain ou dans un autre vaisseau) : tant qu'un de ses contacts avec cet obstacle pénètre autant, aucun n'est un
	 * choc (sortie sans dégâts). Un vrai choc est vu avant de pénétrer (contacts spéculatifs, sous-pas d'au plus 0,45 bloc).
	 */
	public static final double OVERLAP_DEPTH = 0.1;

	// --- Adaptateur SimBody -------------------------------------------------------------------

	@Override
	public boolean beginTick(SimBody simBody, double dt) {
		CollisionBody body = simBody.collision();
		body.setBody(simBody.state(), simBody.inverseMass(), simBody.inverseInertiaLocal(), simBody.centerOfMassLocal());
		body.setAccelerationBounds(simBody.maxLinearAcceleration(), simBody.maxAngularAcceleration());
		return beginTick(body, simBody.collisionWorld(), dt);
	}

	@Override
	public void resolve(SimBody simBody, double dt) {
		CollisionBody body = simBody.collision();
		body.setBody(simBody.state(), simBody.inverseMass(), simBody.inverseInertiaLocal(), simBody.centerOfMassLocal());
		resolve(body, dt);
	}

	@Override
	public void speedsBounded(SimBody simBody) {
		speedsBounded(simBody.collision());
	}

	/**
	 * Les vitesses du corps viennent d'être bornées après {@link #resolve(CollisionBody, double)} : les vitesses d'approche du
	 * sous-pas suivant ({@link CollisionBody#approachVelocity}) sont celles que le corps garde, pas celles d'avant la borne.
	 */
	public static void speedsBounded(CollisionBody body) {
		body.snapshotApproach();
	}

	@Override
	public void endTick(SimBody simBody) {
		CollisionBody body = simBody.collision();
		endTick(body);
		dispatchImpacts(body, simBody.frame());
	}

	/**
	 * Remet les chocs du tick du corps (vidés) aux écouteurs ({@link ShipImpactListener}), au nom du vaisseau-repère ; chaque
	 * choc désigne la partie touchée ({@link ShipImpact#owner()}). Aussi pour un obstacle d'îlot, non simulé mais heurté.
	 */
	public static void dispatchImpacts(CollisionBody body, @Nullable ShipEntity ship) {
		ShipPushes.dispatch(body, ship);
		List<ShipImpact> impacts = body.drainImpacts();
		if (!impacts.isEmpty() && !ShipImpactListener.LISTENERS.isEmpty()) {
			if (ship == null) {
				SpaceCraft.LOGGER.warn("Chocs d'un corps simulé sans vaisseau-repère ignorés ({} point(s))", impacts.size());
				return;
			}
			for (ShipImpactListener listener : ShipImpactListener.LISTENERS) {
				listener.onImpacts(ship, impacts);
			}
		}
	}

	/** Écouteur par défaut : journalise le choc le plus fort de chaque tick (niveau debug). */
	public static void logImpacts(ShipEntity ship, List<ShipImpact> impacts) {
		if (!SpaceCraft.LOGGER.isDebugEnabled()) {
			return;
		}
		ShipImpact strongest = impacts.getFirst();
		for (ShipImpact impact : impacts) {
			if (impact.impulse() > strongest.impulse()) {
				strongest = impact;
			}
		}
		SpaceCraft.LOGGER.debug("Vaisseau {} : {} point(s) de choc, max {} N·s à {} m/s en {} (local {})", ship.getId(), impacts.size(),
			Math.round(strongest.impulse()), String.format(Locale.ROOT, "%.2f", strongest.approachSpeed()), strongest.worldPoint(),
			strongest.localPoint());
	}

	// --- Cœur -----------------------------------------------------------------------------------

	/**
	 * Début de tick : vrai si le corps peut être simulé, faux s'il doit être gelé (chunk indisponible dans la zone
	 * balayée ; vitesses conservées, rien n'est intégré).
	 */
	public static boolean beginTick(CollisionBody body, CollisionWorld world, double dt) {
		if (body.wheels != null) {
			body.wheels.beginTick();
		}
		body.tickContactCount = 0;
		body.snapshotApproach();
		CollisionWorld.Region region = WorldContactGenerator.beginTick(body, world, dt);
		body.frozen = region == CollisionWorld.Region.UNAVAILABLE;
		if (body.frozen) {
			body.clearContacts();
		}
		return !body.frozen;
	}

	/**
	 * Contacts d'un sous-pas de durée {@code h} : vitesses corrigées, pose sortie des pénétrations. Enchaîne les briques
	 * ({@link #generateContacts}, {@link #prepare}, {@link #solveVelocityIteration}, {@link #positionIteration},
	 * {@link #finishContacts}) que le solveur d'îlot ({@link IslandSolver}) entrelace avec les contacts entre vaisseaux ;
	 * résultats identiques bit à bit à l'ancienne méthode monobloc (JUnit {@code ContactSolverParityTest}).
	 */
	public static void resolve(CollisionBody body, double h) {
		generateContacts(body, h);
		body.capContacts(ShipSettings.islandMaxContacts);
		WheelSet wheels = body.wheels;
		boolean wheeled = wheels != null && WheelSolver.generate(body, wheels, h);
		if ((body.contactCount > 0 || wheeled) && body.isDynamic()) {
			if (wheeled) {
				WheelSolver.prepare(body, wheels, h);
			}
			prepare(body, h);
			for (int iteration = 0; iteration < ITERATIONS; iteration++) {
				if (wheeled) {
					WheelSolver.solve(body, wheels);
				}
				solveVelocityIteration(body);
			}
			if (needsPositionCorrection(body)) {
				body.pseudoVelocity.zero();
				body.pseudoAngularVelocity.zero();
				for (int iteration = 0; iteration < ITERATIONS; iteration++) {
					positionIteration(body, h);
				}
				applyPositionCorrection(body, h);
			}
		}
		finishContacts(body, h);
		if (wheels != null) {
			WheelSolver.finish(body, wheels, h);
		}
		// Vitesses du début du sous-pas suivant, avant ses forces (vitesses d'approche).
		body.snapshotApproach();
	}

	/** Fin de tick : contact des trains d'atterrissage, puissance moyenne des roues. */
	public static void endTick(CollisionBody body) {
		if (body.wheels != null) {
			body.wheels.endTick();
		}
		body.gearsTouching = body.world != null && LandingGears.touching(body, body.regionCache.active() ? body.regionCache : body.world);
		body.world = null;
		body.regionCache.clear();
	}

	// --- Briques (aussi utilisées par IslandSolver) -------------------------------------------------

	/**
	 * Pose rafraîchie et contacts du sous-pas avec le monde ; le plafond ({@link ShipSettings#islandMaxContacts}) est
	 * appliqué ensuite par l'appelant (corps seul, ou réparti sur l'îlot).
	 */
	static void generateContacts(CollisionBody body, double h) {
		body.refreshPose();
		WorldContactGenerator.generate(body, h);
	}

	/**
	 * Fin du sous-pas : appui (un contact a porté), chocs (point touché en approche au-delà de {@link #IMPACT_SPEED}, absent ou
	 * sans impulsion au sous-pas précédent), puis les contacts deviennent les « précédents » du sous-pas suivant. Un contact
	 * qui portait déjà (vaisseau posé, poussé contre le sol ou un mur par ses propulseurs) n'est jamais un nouveau choc ;
	 * l'impulsion d'un point touché ce tick compte dans son choc même aux sous-pas suivants, où il n'approche plus (fin de
	 * l'arrêt) ; celle d'un contact de repos jamais.
	 */
	static void finishContacts(CollisionBody body, double h) {
		boolean supported = false;
		double threshold = impactThreshold(body.maxLinearAcceleration, h);
		if (overlapping(body)) {
			// Chevauchement du terrain : la sortie se fait sans choc.
			threshold = Double.POSITIVE_INFINITY;
		}
		if (body.contactCount > 0 && body.isDynamic()) {
			for (int i = 0; i < body.contactCount; i++) {
				Contact contact = body.contact(i);
				if (contact.lambdaN > 0.0) {
					supported = true;
				}
				// Choc : tout point touché en approche, même sans impulsion propre (contacts redondants d'une face : Gauss-Seidel
				// répartit l'impulsion au gré de l'ordre) ; l'impulsion du tick est répartie ensuite (CollisionBody#drainImpacts).
				Contact before = body.previous.get(contact.key);
				boolean impact = contact.approach > threshold && (contact.lambdaN > 0.0 || contact.separation <= SLOP) && !carried(before)
					&& !born(before, contact.separation, body.previousStep > 0.0);
				contact.impact = impact;
				if (impact) {
					body.recordImpact(contact);
				}
				if (contact.lambdaN > 0.0 && (impact || body.impacts.containsKey(contact.key))) {
					body.worldImpulse += contact.lambdaN;
				}
			}
		}
		body.supported = supported;
		body.finishSubstep(h);
	}

	/**
	 * Préparation des contacts avec le monde (bras, masses effectives, cible de vitesse) et démarrage à chaud, contact par
	 * contact : l'impulsion reprise d'un contact s'applique avant la préparation du suivant (ordre d'origine, gardé pour la
	 * parité bit à bit). La vitesse d'approche d'un contact est tirée des vitesses du début du sous-pas, avant ses forces et
	 * tout démarrage à chaud ({@link CollisionBody#approachVelocity}) : elle sert au relevé des chocs et au rebond. Jamais des
	 * vitesses en cours de préparation, qui comptent les impulsions reprises des contacts préparés avant lui.
	 */
	static void prepare(CollisionBody body, double h) {
		Vector3d v0 = body.approachVelocity;
		Vector3d w0 = body.approachAngularVelocity;
		Vector3d x = body.state.position;
		double ratio = warmStartRatio(h, body.previousStep);
		for (int i = 0; i < body.contactCount; i++) {
			Contact c = body.contact(i);
			c.rx = c.px - x.x;
			c.ry = c.py - x.y;
			c.rz = c.pz - x.z;
			tangents(c);
			// r × u, puis I⁻¹·(r × u) et masse effective 1 / (1/m + (r × u)·I⁻¹·(r × u)) pour u = n, t1, t2.
			c.rnX = c.ry * c.nz - c.rz * c.ny;
			c.rnY = c.rz * c.nx - c.rx * c.nz;
			c.rnZ = c.rx * c.ny - c.ry * c.nx;
			c.rt1X = c.ry * c.t1z - c.rz * c.t1y;
			c.rt1Y = c.rz * c.t1x - c.rx * c.t1z;
			c.rt1Z = c.rx * c.t1y - c.ry * c.t1x;
			c.rt2X = c.ry * c.t2z - c.rz * c.t2y;
			c.rt2Y = c.rz * c.t2x - c.rx * c.t2z;
			c.rt2Z = c.rx * c.t2y - c.ry * c.t2x;
			Matrix3d inv = body.inverseInertiaWorld;
			c.anX = inv.m00 * c.rnX + inv.m10 * c.rnY + inv.m20 * c.rnZ;
			c.anY = inv.m01 * c.rnX + inv.m11 * c.rnY + inv.m21 * c.rnZ;
			c.anZ = inv.m02 * c.rnX + inv.m12 * c.rnY + inv.m22 * c.rnZ;
			c.at1X = inv.m00 * c.rt1X + inv.m10 * c.rt1Y + inv.m20 * c.rt1Z;
			c.at1Y = inv.m01 * c.rt1X + inv.m11 * c.rt1Y + inv.m21 * c.rt1Z;
			c.at1Z = inv.m02 * c.rt1X + inv.m12 * c.rt1Y + inv.m22 * c.rt1Z;
			c.at2X = inv.m00 * c.rt2X + inv.m10 * c.rt2Y + inv.m20 * c.rt2Z;
			c.at2Y = inv.m01 * c.rt2X + inv.m11 * c.rt2Y + inv.m21 * c.rt2Z;
			c.at2Z = inv.m02 * c.rt2X + inv.m12 * c.rt2Y + inv.m22 * c.rt2Z;
			c.massN = inverse(body.inverseMass + c.rnX * c.anX + c.rnY * c.anY + c.rnZ * c.anZ);
			c.massT1 = inverse(body.inverseMass + c.rt1X * c.at1X + c.rt1Y * c.at1Y + c.rt1Z * c.at1Z);
			c.massT2 = inverse(body.inverseMass + c.rt2X * c.at2X + c.rt2Y * c.at2Y + c.rt2Z * c.at2Z);

			c.approach = -((v0.x + w0.y * c.rz - w0.z * c.ry) * c.nx + (v0.y + w0.z * c.rx - w0.x * c.rz) * c.ny
				+ (v0.z + w0.x * c.ry - w0.y * c.rx) * c.nz);
			if (c.separation > 0.0) {
				// Spéculatif : le point peut encore parcourir l'écart pendant ce sous-pas, pas au-delà.
				c.bias = -c.separation / h;
			} else {
				c.bias = restitutionBias(c.approach);
			}

			c.lambdaN = 0.0;
			c.lambdaT1 = 0.0;
			c.lambdaT2 = 0.0;
			c.lambdaP = 0.0;
			Contact old = body.previous.get(c.key);
			if (old != null && old.face == c.face) {
				// Même point sur la même face : on reprend ses impulsions (à l'échelle du pas), tangentes projetées.
				c.lambdaN = old.lambdaN * ratio;
				double tx = (old.lambdaT1 * old.t1x + old.lambdaT2 * old.t2x) * ratio;
				double ty = (old.lambdaT1 * old.t1y + old.lambdaT2 * old.t2y) * ratio;
				double tz = (old.lambdaT1 * old.t1z + old.lambdaT2 * old.t2z) * ratio;
				c.lambdaT1 = tx * c.t1x + ty * c.t1y + tz * c.t1z;
				c.lambdaT2 = tx * c.t2x + ty * c.t2y + tz * c.t2z;
				apply(body, c, c.lambdaN, c.lambdaT1, c.lambdaT2);
			}
		}
	}

	/**
	 * Vitesse de séparation (m/s) visée par un contact qui touche : rebond de {@link #RESTITUTION} fois la vitesse d'approche
	 * au-delà de {@link #RESTITUTION_THRESHOLD}, rien en dessous. {@code approach} est la vitesse à laquelle le point arrivait au
	 * début du sous-pas ({@link CollisionBody#approachVelocity}) : ni la vitesse que les forces du sous-pas viennent d'ajouter (un
	 * vaisseau qui pousse contre un mur n'arrive pas, il appuie : il ne doit pas rebondir à chaque tick), ni les impulsions
	 * reprises des autres contacts (démarrage à chaud). Avec ces dernières, un corps comprimé entre deux faces opposées voyait
	 * ses impulsions presque doubler à chaque sous-pas, jusqu'à des centaines de milliers de m/s (vitesses emballées de la 0.2.0).
	 */
	static double restitutionBias(double approach) {
		return approach > RESTITUTION_THRESHOLD ? RESTITUTION * approach : 0.0;
	}

	/**
	 * Échelle des impulsions reprises du sous-pas précédent (démarrage à chaud) pour un sous-pas de durée {@code h} : le rapport
	 * des durées, plafonné à 1. L'impulsion d'un appui est proportionnelle à la durée du sous-pas, d'où le rapport ; celle d'un
	 * choc n'en dépend pas. Or un choc violent se résout en de nombreux sous-pas courts et le tick suivant, le corps arrêté, en
	 * un seul : le rapport (jusqu'à 11 mesuré) multipliait d'autant les impulsions du choc, que huit itérations ne défaisaient pas
	 * toutes, et le corps repartait à 15 à 45 m/s (3 000 scènes aléatoires de {@code ContactRunawayTest} : jusqu'à 1 022 J/kg
	 * rendus sans le plafond, 33 avec). Reprendre trop peu ne coûte que des itérations ; reprendre trop crée de l'énergie.
	 */
	static double warmStartRatio(double h, double previousStep) {
		return previousStep > 0.0 ? Math.min(1.0, h / previousStep) : 1.0;
	}

	/** Une itération de Gauss-Seidel sur les contacts avec le monde : normale puis frottement de chaque contact. */
	static void solveVelocityIteration(CollisionBody body) {
		Vector3d v = body.state.velocity;
		Vector3d w = body.state.angularVelocity;
		for (int i = 0; i < body.contactCount; i++) {
			Contact c = body.contact(i);
			// Normale.
			double vpx = v.x + w.y * c.rz - w.z * c.ry;
			double vpy = v.y + w.z * c.rx - w.x * c.rz;
			double vpz = v.z + w.x * c.ry - w.y * c.rx;
			double vn = vpx * c.nx + vpy * c.ny + vpz * c.nz;
			double lambda = Math.max(c.lambdaN + (c.bias - vn) * c.massN, 0.0);
			double dn = lambda - c.lambdaN;
			c.lambdaN = lambda;

			// Frottement : deux tangentes, impulsion bornée au disque de rayon μ·λn.
			double dvx = vpx + body.inverseMass * dn * c.nx + (dn * c.anY * c.rz - dn * c.anZ * c.ry);
			double dvy = vpy + body.inverseMass * dn * c.ny + (dn * c.anZ * c.rx - dn * c.anX * c.rz);
			double dvz = vpz + body.inverseMass * dn * c.nz + (dn * c.anX * c.ry - dn * c.anY * c.rx);
			double vt1 = dvx * c.t1x + dvy * c.t1y + dvz * c.t1z;
			double vt2 = dvx * c.t2x + dvy * c.t2y + dvz * c.t2z;
			double t1 = c.lambdaT1 - vt1 * c.massT1;
			double t2 = c.lambdaT2 - vt2 * c.massT2;
			double limit = FRICTION * c.lambdaN;
			double magnitude = Math.sqrt(t1 * t1 + t2 * t2);
			if (magnitude > limit) {
				double scale = magnitude > 0.0 ? limit / magnitude : 0.0;
				t1 *= scale;
				t2 *= scale;
			}
			double d1 = t1 - c.lambdaT1;
			double d2 = t2 - c.lambdaT2;
			c.lambdaT1 = t1;
			c.lambdaT2 = t2;
			apply(body, c, dn, d1, d2);
		}
	}

	/**
	 * Vitesse d'approche (m/s) au-delà de laquelle un contact est un choc, pour un corps dont les forces peuvent donner au plus
	 * {@code maxAcceleration} (m/s²) : {@link #IMPACT_SPEED}, ou ce que ses forces produisent en un sous-pas de durée {@code h}
	 * si c'est plus. Un appui fortement poussé (propulseurs à fond contre le sol) rebondit de quelques dixièmes de {@code a·h}
	 * (restitution) : ces micro-rebonds ne sont pas des chocs.
	 */
	static double impactThreshold(double maxAcceleration, double h) {
		return Math.max(IMPACT_SPEED, maxAcceleration * h);
	}

	/**
	 * Contact du sous-pas précédent (même clé) qui portait sans être un choc (appui, poussée) : sa suite n'est pas un nouveau
	 * choc. La suite d'un choc (son second sous-pas, peut-être au tick suivant) reste évaluée.
	 */
	static boolean carried(@Nullable Contact previous) {
		return previous != null && previous.lambdaN > 0.0 && !previous.impact;
	}

	/**
	 * Contact né en chevauchement : apparu d'emblée au contact ou en pénétration (écart ≤ {@link #SLOP}, sans contact de même
	 * clé au sous-pas précédent) alors que le corps n'avait encore simulé aucun sous-pas ({@code simulatedBefore} faux :
	 * vaisseau créé, rechargé ou transféré dans son obstacle), ou enfoncé au-delà de {@link #OVERLAP_DEPTH} (déplacé dans
	 * l'obstacle). Jamais un choc : sortie sans dégâts. Un vaisseau en mouvement qui arrive pile sur la face à la fin d'un
	 * sous-pas fait aussi naître son contact à écart nul : c'est un choc.
	 */
	static boolean born(@Nullable Object previous, double separation, boolean simulatedBefore) {
		return previous == null && separation <= SLOP && (!simulatedBefore || separation < -OVERLAP_DEPTH);
	}

	/** Vrai si un contact avec le monde pénètre au-delà de {@link #OVERLAP_DEPTH} : le corps chevauche le terrain. */
	static boolean overlapping(CollisionBody body) {
		for (int i = 0; i < body.contactCount; i++) {
			if (body.contact(i).separation < -OVERLAP_DEPTH) {
				return true;
			}
		}
		return false;
	}

	/** Vrai si un contact avec le monde pénètre au-delà de la tolérance {@link #SLOP}. */
	static boolean needsPositionCorrection(CollisionBody body) {
		boolean any = false;
		for (int i = 0; i < body.contactCount; i++) {
			any |= body.contact(i).separation < -SLOP;
		}
		return any;
	}

	/**
	 * Une itération de correction de position sur les contacts avec le monde : pseudo-impulsions de sortie des
	 * pénétrations, cumulées dans les pseudo-vitesses du corps ({@link CollisionBody#pseudoVelocity}).
	 */
	static void positionIteration(CollisionBody body, double h) {
		Vector3d pv = body.pseudoVelocity;
		Vector3d pw = body.pseudoAngularVelocity;
		for (int i = 0; i < body.contactCount; i++) {
			Contact c = body.contact(i);
			if (c.separation >= -SLOP) {
				continue;
			}
			double target = BAUMGARTE * (-c.separation - SLOP) / h;
			double vn = (pv.x + pw.y * c.rz - pw.z * c.ry) * c.nx + (pv.y + pw.z * c.rx - pw.x * c.rz) * c.ny
				+ (pv.z + pw.x * c.ry - pw.y * c.rx) * c.nz;
			double lambda = Math.max(c.lambdaP + (target - vn) * c.massN, 0.0);
			double dp = lambda - c.lambdaP;
			c.lambdaP = lambda;
			pv.x += body.inverseMass * dp * c.nx;
			pv.y += body.inverseMass * dp * c.ny;
			pv.z += body.inverseMass * dp * c.nz;
			pw.x += dp * c.anX;
			pw.y += dp * c.anY;
			pw.z += dp * c.anZ;
		}
	}

	/** Intègre les pseudo-vitesses dans la pose (sortie des pénétrations, sans laisser de vitesse). */
	static void applyPositionCorrection(CollisionBody body, double h) {
		RigidBodyState state = body.state;
		Vector3d pv = body.pseudoVelocity;
		Vector3d pw = body.pseudoAngularVelocity;
		state.position.add(pv.x * h, pv.y * h, pv.z * h);
		ShipPhysics.rotate(state.rotation, new Vector3d(pw.x, pw.y, pw.z), h);
	}

	/** Applique au corps l'impulsion {@code dn·n + d1·t1 + d2·t2} au point de contact. */
	static void apply(CollisionBody body, Contact c, double dn, double d1, double d2) {
		double im = body.inverseMass;
		body.state.velocity.add(
			im * (dn * c.nx + d1 * c.t1x + d2 * c.t2x),
			im * (dn * c.ny + d1 * c.t1y + d2 * c.t2y),
			im * (dn * c.nz + d1 * c.t1z + d2 * c.t2z));
		body.state.angularVelocity.add(
			dn * c.anX + d1 * c.at1X + d2 * c.at2X,
			dn * c.anY + d1 * c.at1Y + d2 * c.at2Y,
			dn * c.anZ + d1 * c.at1Z + d2 * c.at2Z);
	}

	/** Base tangente orthonormée déterministe (stable d'un sous-pas à l'autre pour une même normale). */
	static void tangents(Contact c) {
		double ax, ay, az;
		if (Math.abs(c.nx) < 0.6) {
			// t1 = n × x̂
			ax = 0;
			ay = c.nz;
			az = -c.ny;
		} else {
			// t1 = n × ŷ
			ax = -c.nz;
			ay = 0;
			az = c.nx;
		}
		double length = Math.sqrt(ax * ax + ay * ay + az * az);
		c.t1x = ax / length;
		c.t1y = ay / length;
		c.t1z = az / length;
		c.t2x = c.ny * c.t1z - c.nz * c.t1y;
		c.t2y = c.nz * c.t1x - c.nx * c.t1z;
		c.t2z = c.nx * c.t1y - c.ny * c.t1x;
	}

	static double inverse(double k) {
		return k > 1.0e-12 ? 1.0 / k : 0.0;
	}
}
