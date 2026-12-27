package com.spacecraft.ship.collision;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSolver;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Solveur d'un îlot de corps en contact (P8_DESIGN §4.4, lot A) : impulsions séquentielles sur les contacts de chaque corps
 * avec le monde et sur les contacts entre paires de corps, dans la même boucle de Gauss-Seidel.
 *
 * <p>Ordre d'un sous-pas ({@link #resolve}), après l'intégration des vitesses de chaque corps dynamique et avant celle des
 * poses :
 * <ol>
 *   <li>contacts monde de chaque corps dynamique ({@link ContactSolver#generateContacts}) ;</li>
 *   <li>contacts de chaque paire ({@link ShipPairContactGenerator}), dans les deux sens ;</li>
 *   <li>plafond de l'îlot ({@link ShipSettings#islandMaxContacts}), réparti au prorata des sources ;</li>
 *   <li>roues de chaque corps dynamique ({@link WheelSolver#generate} : rayons contre le monde seulement, contacts « jante »
 *       après le plafond ; les roues ne voient pas les autres vaisseaux avant le lot R4) ;</li>
 *   <li>préparation et démarrage à chaud (roues puis monde de chaque corps, puis paires) ;</li>
 *   <li>{@value ContactSolver#ITERATIONS} itérations (roues puis monde de chaque corps, puis paires) ;</li>
 *   <li>correction de position par pseudo-impulsions (idem), intégrée dans les poses ;</li>
 *   <li>fin du sous-pas : appui, chocs (des deux côtés pour une paire), contacts « précédents ».</li>
 * </ol>
 * Un corps statique (obstacle : endormi, garé, ancré, non tické ; ou corps gelé ce tick) a une masse et une inertie
 * infinies et une vitesse nulle : il n'est jamais modifié, mais il reçoit ses chocs et l'impulsion cumulée qu'on lui a
 * appliquée (réveil). Restitution, seuil, frottement, Baumgarte : constantes de {@link ContactSolver}. Un îlot d'un seul
 * corps sans paire donne exactement les résultats de {@link ContactSolver#resolve} (JUnit {@code ContactSolverParityTest}).
 *
 * <p>Une instance par îlot et par tick ; les caches de paires ({@link PairCache}) portent le démarrage à chaud d'un tick à
 * l'autre. Thread serveur.
 */
public final class IslandSolver {
	private final List<Body> bodies = new ArrayList<>();
	private final List<Pair> pairs = new ArrayList<>();
	private final ShapeCast cast = new ShapeCast();
	private int maxContacts = ShipSettings.islandMaxContacts;
	/** Contacts entre paires au dernier sous-pas (mesures, tests). */
	private int lastPairContacts;

	/** Corps de l'îlot : dynamique (simulé, modifié en place) ou statique (obstacle). */
	static final class Body {
		final CollisionBody collision;
		final boolean dynamic;
		final @Nullable ShipEntity frame;
		final @Nullable UUID uuid;
		private final Vector3d zeroVelocity = new Vector3d();
		private final Vector3d zeroAngular = new Vector3d();
		private final Vector3d zeroPseudoVelocity = new Vector3d();
		private final Vector3d zeroPseudoAngular = new Vector3d();
		private final Matrix3d zeroInertia = new Matrix3d().zero();
		/** Rayon englobant (vitesse des extrémités), lu une fois par tick. */
		double boundingRadius;
		/** Impulsion normale cumulée reçue des autres corps sur le tick (N·s). */
		double receivedImpulse;
		/** Au moins un contact avec un autre corps a porté pendant le tick. */
		boolean shipContact;
		/** Un contact avec un autre corps a porté au dernier sous-pas (appui). */
		boolean pairSupported;
		/** Une roue du corps touche au sous-pas en cours (contraintes de roue à résoudre). */
		boolean wheeled;

		Body(CollisionBody collision, boolean dynamic, @Nullable ShipEntity frame) {
			this.collision = collision;
			this.dynamic = dynamic;
			this.frame = frame;
			this.uuid = frame == null ? null : frame.getUUID();
		}

		Vector3d velocity() {
			return dynamic ? collision.state.velocity : zeroVelocity;
		}

		Vector3d angularVelocity() {
			return dynamic ? collision.state.angularVelocity : zeroAngular;
		}

		Vector3d pseudoVelocity() {
			return dynamic ? collision.pseudoVelocity : zeroPseudoVelocity;
		}

		Vector3d pseudoAngularVelocity() {
			return dynamic ? collision.pseudoAngularVelocity : zeroPseudoAngular;
		}

		double inverseMass() {
			return dynamic ? collision.inverseMass : 0.0;
		}

		Matrix3d inverseInertiaWorld() {
			return dynamic ? collision.inverseInertiaWorld : zeroInertia;
		}

		Vector3d position() {
			return collision.state.position;
		}

		/** Vitesse maximale d'un point du corps (m/s) : {@code |v| + |ω|·R}, nulle pour un corps statique. */
		double maxPointSpeed() {
			return dynamic ? collision.state.velocity.length() + collision.state.angularVelocity.length() * boundingRadius : 0.0;
		}
	}

	/** Paire de corps qui peuvent se toucher ce tick, et ses contacts. */
	static final class Pair {
		final Body a;
		final Body b;
		final PairCache cache;
		int count;

		Pair(Body a, Body b, PairCache cache) {
			this.a = a;
			this.b = b;
			this.cache = cache;
		}

		PairContact next() {
			return cache.next(count++);
		}

		PairContact contact(int index) {
			return cache.pool.get(index);
		}
	}

	/**
	 * Mémoire d'une paire de corps d'un tick à l'autre : contacts du dernier sous-pas (démarrage à chaud, cohérence des
	 * faces). À garder tant que la paire est candidate ; une paire qui se sépare repart de zéro.
	 */
	public static final class PairCache {
		private List<PairContact> pool = new ArrayList<>();
		private List<PairContact> previousPool = new ArrayList<>();
		final Long2ObjectOpenHashMap<PairContact> previous = new Long2ObjectOpenHashMap<>();
		double previousStep;
		/** Dernière étape où la paire a servi ({@link PairCaches#sweep}). */
		long lastStep;

		PairContact next(int index) {
			if (index == pool.size()) {
				pool.add(new PairContact());
			}
			return pool.get(index);
		}

		void finishSubstep(int count, double step) {
			previous.clear();
			for (int i = 0; i < count; i++) {
				PairContact contact = pool.get(i);
				previous.put(contact.key, contact);
			}
			List<PairContact> swap = previousPool;
			previousPool = pool;
			pool = swap;
			previousStep = step;
		}
	}

	/** Caches des paires d'un monde physique, par clé de paire (identifiants des deux corps). */
	public static final class PairCaches {
		private final Long2ObjectOpenHashMap<PairCache> caches = new Long2ObjectOpenHashMap<>();
		private long step;

		/** Clé d'une paire, indépendante de l'ordre des deux identifiants. */
		public static long key(int first, int second) {
			int low = Math.min(first, second);
			int high = Math.max(first, second);
			return (long) low << 32 | (high & 0xFFFFFFFFL);
		}

		/** Cache de la paire (créé au besoin), marqué comme utilisé à l'étape courante. */
		public PairCache get(long key) {
			PairCache cache = caches.get(key);
			if (cache == null) {
				cache = new PairCache();
				caches.put(key, cache);
			}
			cache.lastStep = step;
			return cache;
		}

		/**
		 * Force (N) dont les deux corps se pressaient le long de {@code direction} (de norme quelconque, non nulle), au dernier sous-pas de
		 * leur dernier tick ; nulle s'ils ne se touchaient pas. Lecture seule : la paire n'est pas marquée comme utilisée.
		 */
		public double pressing(long key, Vector3dc direction) {
			PairCache cache = caches.get(key);
			if (cache == null || cache.previousStep <= 0.0) {
				return 0.0;
			}
			double impulse = 0.0;
			for (PairContact contact : cache.previous.values()) {
				impulse += contact.lambdaN * (contact.nx * direction.x() + contact.ny * direction.y() + contact.nz * direction.z());
			}
			return Math.abs(impulse) / (direction.length() * cache.previousStep);
		}

		/** Fin d'une étape : les paires qui n'ont pas servi sont oubliées. */
		public void sweep() {
			for (ObjectIterator<PairCache> it = caches.values().iterator(); it.hasNext(); ) {
				if (it.next().lastStep != step) {
					it.remove();
				}
			}
			step++;
		}

		public int size() {
			return caches.size();
		}
	}

	/** Plafond des contacts de l'îlot par sous-pas (tests ; par défaut {@link ShipSettings#islandMaxContacts}). */
	public void setMaxContacts(int maxContacts) {
		this.maxContacts = maxContacts;
	}

	/**
	 * Ajoute un corps simulé : son {@link CollisionBody} doit avoir été préparé pour le tick ({@code setBody},
	 * {@link ContactSolver#beginTick} réussi). {@code frame} : vaisseau-repère (chocs, identité), null pour un corps de test.
	 * Renvoie son indice.
	 */
	public int addDynamic(CollisionBody body, @Nullable ShipEntity frame) {
		Body entry = new Body(body, true, frame);
		entry.boundingRadius = body.boundingRadius();
		bodies.add(entry);
		return bodies.size() - 1;
	}

	/**
	 * Ajoute un obstacle immobile pour ce tick, à la pose {@code state} (centre de masse {@code centerOfMass}) : masse
	 * infinie, vitesse nulle. Son {@link CollisionBody} n'est pas simulé (ni contacts monde, ni appui), seulement lu ; ses
	 * chocs y sont notés. Renvoie son indice.
	 */
	public int addStatic(CollisionBody body, RigidBodyState state, Vector3dc centerOfMass, @Nullable ShipEntity frame) {
		body.setPose(state, centerOfMass);
		body.refreshPose();
		Body entry = new Body(body, false, frame);
		bodies.add(entry);
		return bodies.size() - 1;
	}

	/** Déclare une paire candidate (au moins un corps dynamique), avec sa mémoire d'un tick à l'autre. */
	public void addPair(int first, int second, PairCache cache) {
		Body a = bodies.get(first);
		Body b = bodies.get(second);
		if (first == second || !a.dynamic && !b.dynamic) {
			return;
		}
		pairs.add(new Pair(a, b, cache));
	}

	public int bodyCount() {
		return bodies.size();
	}

	public int pairCount() {
		return pairs.size();
	}

	/** Impulsion normale cumulée reçue par le corps des autres corps de l'îlot depuis la création du solveur (N·s). */
	public double receivedImpulse(int body) {
		return bodies.get(body).receivedImpulse;
	}

	/** Vrai si un contact avec un autre corps de l'îlot a porté sur le corps pendant le tick. */
	public boolean shipContact(int body) {
		return bodies.get(body).shipContact;
	}

	/** Contacts entre paires au dernier sous-pas. */
	public int lastPairContacts() {
		return lastPairContacts;
	}

	// --- Sous-pas -------------------------------------------------------------------------------

	/** Contacts d'un sous-pas de durée {@code h} pour tout l'îlot : vitesses corrigées, poses sorties des pénétrations. */
	public void resolve(double h) {
		// 1-2. Contacts monde, puis paires (poses rafraîchies : celles des corps statiques le sont depuis leur ajout).
		for (Body body : bodies) {
			if (body.dynamic) {
				ContactSolver.generateContacts(body.collision, h);
			}
		}
		int pairContacts = 0;
		for (Pair pair : pairs) {
			ShipPairContactGenerator.generate(pair, cast, h);
			pairContacts += pair.count;
		}
		// 3. Plafond.
		applyCap(pairContacts);
		lastPairContacts = 0;
		for (Pair pair : pairs) {
			lastPairContacts += pair.count;
		}
		// 3 bis. Roues, après le plafond (leurs contacts « jante » n'en dépendent pas).
		for (Body body : bodies) {
			WheelSet wheels = body.dynamic ? body.collision.wheels : null;
			body.wheeled = wheels != null && WheelSolver.generate(body.collision, wheels, h);
		}
		// 4. Préparation et démarrage à chaud (vitesses d'approche : celles du début du sous-pas, figées à la fin du précédent).
		for (Body body : bodies) {
			if (solvesWheels(body)) {
				WheelSolver.prepare(body.collision, body.collision.wheels, h);
			}
			if (solvesWorld(body)) {
				ContactSolver.prepare(body.collision, h);
			}
		}
		for (Pair pair : pairs) {
			preparePair(pair, h);
		}
		// 5. Vitesses.
		for (int iteration = 0; iteration < ContactSolver.ITERATIONS; iteration++) {
			for (Body body : bodies) {
				if (solvesWheels(body)) {
					WheelSolver.solve(body.collision, body.collision.wheels);
				}
				if (solvesWorld(body)) {
					ContactSolver.solveVelocityIteration(body.collision);
				}
			}
			for (Pair pair : pairs) {
				solvePair(pair);
			}
		}
		// 6. Positions.
		boolean correct = false;
		for (Body body : bodies) {
			correct |= solvesWorld(body) && ContactSolver.needsPositionCorrection(body.collision);
		}
		for (Pair pair : pairs) {
			for (int i = 0; i < pair.count; i++) {
				correct |= pair.contact(i).separation < -ContactSolver.SLOP;
			}
		}
		if (correct) {
			for (Body body : bodies) {
				if (body.dynamic) {
					body.collision.pseudoVelocity.zero();
					body.collision.pseudoAngularVelocity.zero();
				}
			}
			for (int iteration = 0; iteration < ContactSolver.ITERATIONS; iteration++) {
				for (Body body : bodies) {
					if (solvesWorld(body)) {
						ContactSolver.positionIteration(body.collision, h);
					}
				}
				for (Pair pair : pairs) {
					positionPair(pair, h);
				}
			}
			for (Body body : bodies) {
				if (body.dynamic) {
					ContactSolver.applyPositionCorrection(body.collision, h);
				}
			}
		}
		// 7. Fin du sous-pas.
		for (Body body : bodies) {
			body.pairSupported = false;
		}
		for (Pair pair : pairs) {
			finishPair(pair, h);
		}
		for (Body body : bodies) {
			if (body.dynamic) {
				ContactSolver.finishContacts(body.collision, h);
				body.collision.supported |= body.pairSupported;
				if (body.collision.wheels != null) {
					WheelSolver.finish(body.collision, body.collision.wheels, h);
				}
				// Vitesses du début du sous-pas suivant, avant ses forces (vitesses d'approche).
				body.collision.snapshotApproach();
			}
		}
	}

	private static boolean solvesWorld(Body body) {
		return body.dynamic && body.collision.contactCount > 0 && body.collision.isDynamic();
	}

	private static boolean solvesWheels(Body body) {
		return body.wheeled && body.collision.isDynamic();
	}

	/** Plafond de l'îlot réparti au prorata entre les sources (monde de chaque corps, chaque paire), au moins 1 chacune. */
	private void applyCap(int pairContacts) {
		int total = pairContacts;
		for (Body body : bodies) {
			if (body.dynamic) {
				total += body.collision.contactCount;
			}
		}
		if (total <= maxContacts || maxContacts <= 0) {
			return;
		}
		for (Body body : bodies) {
			if (body.dynamic && body.collision.contactCount > 0) {
				body.collision.capContacts(share(body.collision.contactCount, total));
			}
		}
		for (Pair pair : pairs) {
			if (pair.count > 0) {
				int allowed = share(pair.count, total);
				if (pair.count > allowed) {
					pair.count = CollisionBody.selectFirst(pair.cache.pool, pair.count, allowed, PAIR_CAP_SCRATCH.get(), c -> c.separation, c -> c.key);
				}
			}
		}
	}

	private int share(int count, int total) {
		return Math.max(1, (int) ((long) maxContacts * count / total));
	}

	/** Tampon des clés de tri du plafond des paires (même ordre que {@link CollisionBody#capContacts}), un par fil comme le sien. */
	private static final ThreadLocal<long[][]> PAIR_CAP_SCRATCH = ThreadLocal.withInitial(() -> new long[][] {new long[0]});

	// --- Paires : briques du solveur ------------------------------------------------------------

	private static void preparePair(Pair pair, double h) {
		Body a = pair.a;
		Body b = pair.b;
		Vector3d va = a.velocity();
		Vector3d wa = a.angularVelocity();
		Vector3d vb = b.velocity();
		Vector3d wb = b.angularVelocity();
		Vector3d xa = a.position();
		Vector3d xb = b.position();
		Vector3d va0 = a.dynamic ? a.collision.approachVelocity : va;
		Vector3d wa0 = a.dynamic ? a.collision.approachAngularVelocity : wa;
		Vector3d vb0 = b.dynamic ? b.collision.approachVelocity : vb;
		Vector3d wb0 = b.dynamic ? b.collision.approachAngularVelocity : wb;
		Matrix3d ia = a.inverseInertiaWorld();
		Matrix3d ib = b.inverseInertiaWorld();
		double ima = a.inverseMass();
		double imb = b.inverseMass();
		PairCache cache = pair.cache;
		double ratio = ContactSolver.warmStartRatio(h, cache.previousStep);
		for (int i = 0; i < pair.count; i++) {
			PairContact c = pair.contact(i);
			c.rAx = c.px - xa.x;
			c.rAy = c.py - xa.y;
			c.rAz = c.pz - xa.z;
			c.rBx = c.px - xb.x;
			c.rBy = c.py - xb.y;
			c.rBz = c.pz - xb.z;
			tangents(c);
			// Bras croisés et I⁻¹·(r × u) pour chaque corps et u = n, t1, t2.
			double rnAx = c.rAy * c.nz - c.rAz * c.ny, rnAy = c.rAz * c.nx - c.rAx * c.nz, rnAz = c.rAx * c.ny - c.rAy * c.nx;
			double rnBx = c.rBy * c.nz - c.rBz * c.ny, rnBy = c.rBz * c.nx - c.rBx * c.nz, rnBz = c.rBx * c.ny - c.rBy * c.nx;
			double r1Ax = c.rAy * c.t1z - c.rAz * c.t1y, r1Ay = c.rAz * c.t1x - c.rAx * c.t1z, r1Az = c.rAx * c.t1y - c.rAy * c.t1x;
			double r1Bx = c.rBy * c.t1z - c.rBz * c.t1y, r1By = c.rBz * c.t1x - c.rBx * c.t1z, r1Bz = c.rBx * c.t1y - c.rBy * c.t1x;
			double r2Ax = c.rAy * c.t2z - c.rAz * c.t2y, r2Ay = c.rAz * c.t2x - c.rAx * c.t2z, r2Az = c.rAx * c.t2y - c.rAy * c.t2x;
			double r2Bx = c.rBy * c.t2z - c.rBz * c.t2y, r2By = c.rBz * c.t2x - c.rBx * c.t2z, r2Bz = c.rBx * c.t2y - c.rBy * c.t2x;
			c.anAx = ia.m00 * rnAx + ia.m10 * rnAy + ia.m20 * rnAz;
			c.anAy = ia.m01 * rnAx + ia.m11 * rnAy + ia.m21 * rnAz;
			c.anAz = ia.m02 * rnAx + ia.m12 * rnAy + ia.m22 * rnAz;
			c.at1Ax = ia.m00 * r1Ax + ia.m10 * r1Ay + ia.m20 * r1Az;
			c.at1Ay = ia.m01 * r1Ax + ia.m11 * r1Ay + ia.m21 * r1Az;
			c.at1Az = ia.m02 * r1Ax + ia.m12 * r1Ay + ia.m22 * r1Az;
			c.at2Ax = ia.m00 * r2Ax + ia.m10 * r2Ay + ia.m20 * r2Az;
			c.at2Ay = ia.m01 * r2Ax + ia.m11 * r2Ay + ia.m21 * r2Az;
			c.at2Az = ia.m02 * r2Ax + ia.m12 * r2Ay + ia.m22 * r2Az;
			c.anBx = ib.m00 * rnBx + ib.m10 * rnBy + ib.m20 * rnBz;
			c.anBy = ib.m01 * rnBx + ib.m11 * rnBy + ib.m21 * rnBz;
			c.anBz = ib.m02 * rnBx + ib.m12 * rnBy + ib.m22 * rnBz;
			c.at1Bx = ib.m00 * r1Bx + ib.m10 * r1By + ib.m20 * r1Bz;
			c.at1By = ib.m01 * r1Bx + ib.m11 * r1By + ib.m21 * r1Bz;
			c.at1Bz = ib.m02 * r1Bx + ib.m12 * r1By + ib.m22 * r1Bz;
			c.at2Bx = ib.m00 * r2Bx + ib.m10 * r2By + ib.m20 * r2Bz;
			c.at2By = ib.m01 * r2Bx + ib.m11 * r2By + ib.m21 * r2Bz;
			c.at2Bz = ib.m02 * r2Bx + ib.m12 * r2By + ib.m22 * r2Bz;
			c.massN = ContactSolver.inverse(ima + imb + rnAx * c.anAx + rnAy * c.anAy + rnAz * c.anAz + rnBx * c.anBx + rnBy * c.anBy + rnBz * c.anBz);
			c.massT1 = ContactSolver.inverse(ima + imb + r1Ax * c.at1Ax + r1Ay * c.at1Ay + r1Az * c.at1Az
				+ r1Bx * c.at1Bx + r1By * c.at1By + r1Bz * c.at1Bz);
			c.massT2 = ContactSolver.inverse(ima + imb + r2Ax * c.at2Ax + r2Ay * c.at2Ay + r2Az * c.at2Az
				+ r2Bx * c.at2Bx + r2By * c.at2By + r2Bz * c.at2Bz);

			c.approach = -(relativeX(va0, wa0, vb0, wb0, c) * c.nx + relativeY(va0, wa0, vb0, wb0, c) * c.ny + relativeZ(va0, wa0, vb0, wb0, c) * c.nz);
			if (c.separation > 0.0) {
				c.bias = -c.separation / h;
			} else {
				c.bias = ContactSolver.restitutionBias(c.approach);
			}
			c.lambdaN = 0.0;
			c.lambdaT1 = 0.0;
			c.lambdaT2 = 0.0;
			c.lambdaP = 0.0;
			PairContact old = cache.previous.get(c.key);
			if (old != null && old.face == c.face) {
				c.lambdaN = old.lambdaN * ratio;
				double tx = (old.lambdaT1 * old.t1x + old.lambdaT2 * old.t2x) * ratio;
				double ty = (old.lambdaT1 * old.t1y + old.lambdaT2 * old.t2y) * ratio;
				double tz = (old.lambdaT1 * old.t1z + old.lambdaT2 * old.t2z) * ratio;
				c.lambdaT1 = tx * c.t1x + ty * c.t1y + tz * c.t1z;
				c.lambdaT2 = tx * c.t2x + ty * c.t2y + tz * c.t2z;
				apply(pair, c, c.lambdaN, c.lambdaT1, c.lambdaT2);
			}
		}
	}

	/** Vitesse relative du point de contact, {@code (vA + ωA×rA) − (vB + ωB×rB)}, composante x. */
	private static double relativeX(Vector3d va, Vector3d wa, Vector3d vb, Vector3d wb, PairContact c) {
		return (va.x + wa.y * c.rAz - wa.z * c.rAy) - (vb.x + wb.y * c.rBz - wb.z * c.rBy);
	}

	private static double relativeY(Vector3d va, Vector3d wa, Vector3d vb, Vector3d wb, PairContact c) {
		return (va.y + wa.z * c.rAx - wa.x * c.rAz) - (vb.y + wb.z * c.rBx - wb.x * c.rBz);
	}

	private static double relativeZ(Vector3d va, Vector3d wa, Vector3d vb, Vector3d wb, PairContact c) {
		return (va.z + wa.x * c.rAy - wa.y * c.rAx) - (vb.z + wb.x * c.rBy - wb.y * c.rBx);
	}

	/** Une itération de Gauss-Seidel sur les contacts d'une paire : normale, puis frottement sur la vitesse relative mise à jour. */
	private static void solvePair(Pair pair) {
		Vector3d va = pair.a.velocity();
		Vector3d wa = pair.a.angularVelocity();
		Vector3d vb = pair.b.velocity();
		Vector3d wb = pair.b.angularVelocity();
		for (int i = 0; i < pair.count; i++) {
			PairContact c = pair.contact(i);
			double vn = relativeX(va, wa, vb, wb, c) * c.nx + relativeY(va, wa, vb, wb, c) * c.ny + relativeZ(va, wa, vb, wb, c) * c.nz;
			double lambda = Math.max(c.lambdaN + (c.bias - vn) * c.massN, 0.0);
			double dn = lambda - c.lambdaN;
			c.lambdaN = lambda;
			apply(pair, c, dn, 0.0, 0.0);

			double rx = relativeX(va, wa, vb, wb, c);
			double ry = relativeY(va, wa, vb, wb, c);
			double rz = relativeZ(va, wa, vb, wb, c);
			double vt1 = rx * c.t1x + ry * c.t1y + rz * c.t1z;
			double vt2 = rx * c.t2x + ry * c.t2y + rz * c.t2z;
			double t1 = c.lambdaT1 - vt1 * c.massT1;
			double t2 = c.lambdaT2 - vt2 * c.massT2;
			double limit = ContactSolver.FRICTION * c.lambdaN;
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
			apply(pair, c, 0.0, d1, d2);
		}
	}

	/** Impulsion {@code J = dn·n + d1·t1 + d2·t2} : +J sur {@code a}, −J sur {@code b}, au point de contact. */
	private static void apply(Pair pair, PairContact c, double dn, double d1, double d2) {
		double jx = dn * c.nx + d1 * c.t1x + d2 * c.t2x;
		double jy = dn * c.ny + d1 * c.t1y + d2 * c.t2y;
		double jz = dn * c.nz + d1 * c.t1z + d2 * c.t2z;
		Body a = pair.a;
		Body b = pair.b;
		if (a.dynamic) {
			double im = a.inverseMass();
			a.velocity().add(im * jx, im * jy, im * jz);
			a.angularVelocity().add(
				dn * c.anAx + d1 * c.at1Ax + d2 * c.at2Ax,
				dn * c.anAy + d1 * c.at1Ay + d2 * c.at2Ay,
				dn * c.anAz + d1 * c.at1Az + d2 * c.at2Az);
		}
		if (b.dynamic) {
			double im = b.inverseMass();
			b.velocity().sub(im * jx, im * jy, im * jz);
			b.angularVelocity().sub(
				dn * c.anBx + d1 * c.at1Bx + d2 * c.at2Bx,
				dn * c.anBy + d1 * c.at1By + d2 * c.at2By,
				dn * c.anBz + d1 * c.at1Bz + d2 * c.at2Bz);
		}
	}

	/** Une itération de correction de position d'une paire (pseudo-vitesses des deux corps). */
	private static void positionPair(Pair pair, double h) {
		Body a = pair.a;
		Body b = pair.b;
		Vector3d pva = a.pseudoVelocity();
		Vector3d pwa = a.pseudoAngularVelocity();
		Vector3d pvb = b.pseudoVelocity();
		Vector3d pwb = b.pseudoAngularVelocity();
		double ima = a.inverseMass();
		double imb = b.inverseMass();
		for (int i = 0; i < pair.count; i++) {
			PairContact c = pair.contact(i);
			if (c.separation >= -ContactSolver.SLOP) {
				continue;
			}
			double target = ContactSolver.BAUMGARTE * (-c.separation - ContactSolver.SLOP) / h;
			double vn = relativeX(pva, pwa, pvb, pwb, c) * c.nx + relativeY(pva, pwa, pvb, pwb, c) * c.ny
				+ relativeZ(pva, pwa, pvb, pwb, c) * c.nz;
			double lambda = Math.max(c.lambdaP + (target - vn) * c.massN, 0.0);
			double dp = lambda - c.lambdaP;
			c.lambdaP = lambda;
			if (a.dynamic) {
				pva.add(ima * dp * c.nx, ima * dp * c.ny, ima * dp * c.nz);
				pwa.add(dp * c.anAx, dp * c.anAy, dp * c.anAz);
			}
			if (b.dynamic) {
				pvb.sub(imb * dp * c.nx, imb * dp * c.ny, imb * dp * c.nz);
				pwb.sub(dp * c.anBx, dp * c.anBy, dp * c.anBz);
			}
		}
	}

	/** Fin du sous-pas d'une paire : appui, impulsions reçues, chocs des deux côtés, contacts « précédents ». */
	private static void finishPair(Pair pair, double h) {
		Body a = pair.a;
		Body b = pair.b;
		// Les deux coques se chevauchent (vaisseau créé, transféré ou déplacé dans l'autre) : la sortie se fait sans choc.
		boolean overlapping = false;
		for (int i = 0; i < pair.count && !overlapping; i++) {
			overlapping = pair.contact(i).separation < -ContactSolver.OVERLAP_DEPTH;
		}
		boolean pushes = ShipPushes.wanted();
		double px = 0.0;
		double py = 0.0;
		double pz = 0.0;
		for (int i = 0; i < pair.count; i++) {
			PairContact c = pair.contact(i);
			if (c.lambdaN > 0.0) {
				if (pushes) {
					px += c.lambdaN * c.nx + c.lambdaT1 * c.t1x + c.lambdaT2 * c.t2x;
					py += c.lambdaN * c.ny + c.lambdaT1 * c.t1y + c.lambdaT2 * c.t2y;
					pz += c.lambdaN * c.nz + c.lambdaT1 * c.t1z + c.lambdaT2 * c.t2z;
				}
				a.pairSupported = true;
				b.pairSupported = true;
				a.shipContact = true;
				b.shipContact = true;
				a.receivedImpulse += c.lambdaN;
				b.receivedImpulse += c.lambdaN;
			}
			// Même règle que pour le monde : tout point touché en approche, l'impulsion du tick est répartie ensuite ; l'impulsion
			// d'un point déjà touché ce tick compte dans le choc aux sous-pas suivants, celle d'un contact de repos jamais.
			// Suite d'un contact qui portait sans être un choc (appui, poussée) : jamais un nouveau choc (ContactSolver#carried).
			PairContact before = pair.cache.previous.get(c.key);
			double threshold = ContactSolver.impactThreshold((a.dynamic ? a.collision.maxLinearAcceleration : 0.0)
				+ (b.dynamic ? b.collision.maxLinearAcceleration : 0.0), h);
			boolean impact = !overlapping && c.approach > threshold && (c.lambdaN > 0.0 || c.separation <= ContactSolver.SLOP)
				&& (before == null || before.lambdaN <= 0.0 || before.impact)
				&& !ContactSolver.born(before, c.separation, (!a.dynamic || a.collision.previousStep > 0.0) && (!b.dynamic || b.collision.previousStep > 0.0));
			c.impact = impact;
			long keyA = impactKey(c.key, b.uuid);
			long keyB = impactKey(c.key, a.uuid) ^ 1L;
			if (impact) {
				a.collision.recordShipImpact(keyA, c.partA, c.localAX, c.localAY, c.localAZ, c.px, c.py, c.pz, c.nx, c.ny, c.nz,
					c.lambdaN, c.approach, b.uuid);
				b.collision.recordShipImpact(keyB, c.partB, c.localBX, c.localBY, c.localBZ, c.px, c.py, c.pz, -c.nx, -c.ny, -c.nz,
					c.lambdaN, c.approach, a.uuid);
			}
			if (c.lambdaN > 0.0) {
				if (impact || a.collision.impacts.containsKey(keyA)) {
					a.collision.addShipImpulse(b.uuid, c.lambdaN);
				}
				if (impact || b.collision.impacts.containsKey(keyB)) {
					b.collision.addShipImpulse(a.uuid, c.lambdaN);
				}
			}
		}
		if (px != 0.0 || py != 0.0 || pz != 0.0) {
			if (a.dynamic && b.uuid != null) {
				a.collision.addPush(b.uuid, px, py, pz);
			}
			if (b.dynamic && a.uuid != null) {
				b.collision.addPush(a.uuid, -px, -py, -pz);
			}
		}
		pair.cache.finishSubstep(pair.count, h);
	}

	/** Clé d'un choc entre vaisseaux dans la table des chocs d'un corps : distincte des clés de contact avec le monde. */
	private static long impactKey(long key, @Nullable UUID other) {
		long seed = other == null ? 0x51ED270B27D5A3L : other.getMostSignificantBits() ^ other.getLeastSignificantBits();
		return CollisionBody.mix(key ^ seed) | 1L << 62;
	}

	private static void tangents(PairContact c) {
		double ax, ay, az;
		if (Math.abs(c.nx) < 0.6) {
			ax = 0;
			ay = c.nz;
			az = -c.ny;
		} else {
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
}
