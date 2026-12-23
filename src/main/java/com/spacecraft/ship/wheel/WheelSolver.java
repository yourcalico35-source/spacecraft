package com.spacecraft.ship.wheel;

import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.ShapeSource;
import com.spacecraft.ship.physics.RigidBodyState;
import org.joml.Matrix3dc;
import org.joml.Vector3d;

/**
 * Contraintes des roues dans le solveur de contacts (WHEELS_DESIGN §1) : briques que {@code ContactSolver#resolve} et
 * {@code IslandSolver#resolve} entrelacent avec les contacts de coque, roues d'abord à chaque itération. Le monde a une masse
 * infinie ; les roues ne voient pas les autres vaisseaux (lot R4).
 *
 * <ol>
 *   <li>{@link #generate} : profil de chaque roue ({@link WheelCast}), normale de support bornée à 45°, point d'application,
 *       repère d'adhérence, surface ; contacts « jante » et de mur ajoutés au corps (après le plafond des contacts).</li>
 *   <li>{@link #prepare} : masses effectives, contrainte molle de la suspension (Catto : {@code γ = 1/(h(c + hk))},
 *       {@code biais = x·k/(c + hk)}), bornes du mode, démarrage à chaud mis à l'échelle du pas.</li>
 *   <li>{@link #solve} : une itération de Gauss-Seidel par roue : suspension
 *       {@code Δλ = m·(−v_n + biais − γλ)}, {@code λ ≥ 0} ; rangée longitudinale de freinage ou de roulement ; rangée motrice ;
 *       rangée latérale ; disque de frottement {@code √(λ_l² + λ_s²) ≤ μλ}.</li>
 *   <li>{@link #finish} : appui (une roue qui porte), roues au sol, effort, énergie motrice du sous-pas.</li>
 * </ol>
 * La suspension ne produit jamais de choc ; seuls les contacts « jante » et de mur (contacts de coque ordinaires) suivent les règles
 * des chocs. Aucune allocation par sous-pas.
 */
public final class WheelSolver {
	/** Résistance au roulement {@code C_rr} (roue libre, et en plus du moteur). */
	public static final double ROLLING_RESISTANCE = 0.015;
	/** Vitesse de roulement (m/s) sous laquelle le frein des amortisseurs prend toute l'adhérence (maintien à l'arrêt). */
	public static final double HOLD_SPEED = 0.5;
	/** Force du frein des amortisseurs au-dessus de {@link #HOLD_SPEED}, en fraction de {@code F_max}. */
	public static final double DAMPENER_BRAKE_FORCE = 0.5;
	/** Vitesse plancher (m/s) de la puissance demandée {@code |F|·max(|v_l|, 1)}. */
	public static final double POWER_FLOOR_SPEED = 1.0;
	/**
	 * Écart de vitesse (m/s) sous la consigne auquel le moteur donne toute sa force : la rangée motrice est une contrainte molle
	 * ({@code F = F_max·(v_visée − v_l)/0,1}, bornée), sinon les moteurs de roues d'un même corps, contraintes redondantes, se
	 * répartiraient l'effort au hasard et pourraient s'opposer (puissance comptée sans travail utile).
	 */
	public static final double MOTOR_SLIP = 0.1;

	private WheelSolver() {
	}

	/**
	 * Profils et contraintes des roues du sous-pas de durée {@code h} à la pose rafraîchie du corps (après les contacts de coque
	 * et leur plafond). Vrai si une roue touche (contraintes à résoudre).
	 */
	public static boolean generate(CollisionBody body, WheelSet wheels, double h) {
		wheels.solved = false;
		ShapeSource source = body.contactSource();
		WheelCast cast = wheels.cast;
		RigidBodyState state = body.state();
		Vector3d x = state.position;
		Vector3d v = state.velocity;
		Vector3d w = state.angularVelocity;
		boolean any = false;
		for (int i = 0; i < wheels.size(); i++) {
			WheelState wheel = wheels.states[i];
			WheelSet.Spec spec = wheels.spec(i);
			wheel.touching = false;
			wheel.compression = 0.0;
			wheel.gap = Double.POSITIVE_INFINITY;
			if (source == null) {
				continue;
			}
			cast.frame(body, wheel);
			double r = spec.radius();
			// Portée des contacts de mur : trajet du point de la roue le plus rapide pendant le sous-pas, dans toute direction.
			double reach = (v.length() + w.length() * (r + x.distance(cast.topX, cast.topY, cast.topZ))) * h + WheelCast.RIM_MARGIN;
			boolean touching = cast.profile(source, spec, reach);
			wheel.gap = cast.gap;
			addRimContacts(body, cast, spec, i, v, w, x, r, h);
			addWallContacts(body, cast, spec, i, v, w, x, h);
			if (!touching) {
				continue;
			}
			wheel.touching = true;
			any = true;
			double travel = spec.travel();
			wheel.compression = Math.clamp(travel - cast.gap, 0.0, travel);
			supportNormal(cast, wheel, r, cast.planeSupport(r));
			// Point d'application sur la roue, le long de −n depuis son centre à la compression courante.
			double offset = Math.clamp(cast.gap, 0.0, travel);
			wheel.px = cast.topX + cast.uX * offset - wheel.nx * r;
			wheel.py = cast.topY + cast.uY * offset - wheel.ny * r;
			wheel.pz = cast.topZ + cast.uZ * offset - wheel.nz * r;
			tangents(cast, wheel);
			CollisionWorld.Surface surface = body.surfaceAt(cast.hitX, cast.hitY, cast.hitZ);
			wheel.mu = spec.friction() * surface.grip();
			wheel.rolling = ROLLING_RESISTANCE + surface.rolling();
		}
		return any;
	}

	/**
	 * Contacts « jante » de la roue : chaque rayon dont la jante en butée haute touche ({@code c_k < 0}) ou peut toucher pendant
	 * le sous-pas ({@code c_k} sous le trajet du point vers le sol, plus {@link WheelCast#RIM_MARGIN} : contact spéculatif, pas de
	 * traversée au bout de la course). Normale réelle {@code (A − Q_k)/r} (du point de jante vers le centre), écart {@code c_k}
	 * borné à {@code −}{@link WheelCast#RIM_MAX_DEPTH} : un rayon parti dans un mur mesure la hauteur du mur, pas l'enfoncement,
	 * et ne doit pas faire passer le corps pour « chevauchant » le terrain (ce qui ôterait tout choc du sous-pas, coque comprise).
	 * Au plus {@link WheelCast#RIM_CONTACTS_PER_LINE} par ligne de rayons, les plus enfoncés (ces contacts échappent au plafond des
	 * contacts du corps).
	 */
	private static void addRimContacts(CollisionBody body, WheelCast cast, WheelSet.Spec spec, int index, Vector3d v, Vector3d w, Vector3d x,
			double r, double h) {
		double ax = cast.topX - x.x;
		double ay = cast.topY - x.y;
		double az = cast.topZ - x.z;
		double approach = (v.x + w.y * az - w.z * ay) * cast.uX + (v.y + w.z * ax - w.x * az) * cast.uY + (v.z + w.x * ay - w.y * ax) * cast.uZ;
		double threshold = Math.max(0.0, approach) * h + WheelCast.RIM_MARGIN;
		if (cast.gap >= threshold) {
			return;
		}
		WheelSize size = spec.size();
		for (int lineStart = 0; lineStart < cast.rays; lineStart += WheelGeometry.RAYS_PER_LINE) {
			int kept = selectRimRays(cast, lineStart, threshold);
			for (int k = 0; k < kept; k++) {
				addRimContact(body, cast, spec, index, cast.rimRays[k], size, r);
			}
		}
	}

	/**
	 * Rayons de la ligne qui commence en {@code lineStart} dont l'écart est sous {@code threshold}, les
	 * {@link WheelCast#RIM_CONTACTS_PER_LINE} plus petits (à égalité, le premier dans l'ordre des rayons), rangés dans l'ordre des
	 * rayons dans {@code cast.rimRays} ; renvoie leur nombre.
	 */
	private static int selectRimRays(WheelCast cast, int lineStart, double threshold) {
		int[] chosen = cast.rimRays;
		int count = 0;
		for (int ray = lineStart; ray < lineStart + WheelGeometry.RAYS_PER_LINE; ray++) {
			double gap = cast.gaps[ray];
			if (gap >= threshold) {
				continue;
			}
			if (count < chosen.length) {
				chosen[count++] = ray;
				continue;
			}
			// Remplace le moins enfoncé des retenus s'il l'est moins que ce rayon (le dernier à égalité : l'ordre des rayons départage).
			int worst = 0;
			for (int k = 1; k < count; k++) {
				if (cast.gaps[chosen[k]] >= cast.gaps[chosen[worst]]) {
					worst = k;
				}
			}
			if (gap < cast.gaps[chosen[worst]]) {
				chosen[worst] = ray;
			}
		}
		java.util.Arrays.sort(chosen, 0, count);
		return count;
	}

	/**
	 * Contacts de la roue avec les murs qui l'entourent, un par direction ({@link WheelCast#wallPoint}) : la face du mur la repousse, contact
	 * dur comme ceux de la jante, spéculatif lui aussi (écart sous le trajet du point vers le mur pendant le sous-pas, plus
	 * {@link WheelCast#RIM_MARGIN}) : la roue s'arrête contre le mur, pas dedans.
	 */
	private static void addWallContacts(CollisionBody body, WheelCast cast, WheelSet.Spec spec, int index, Vector3d v, Vector3d w, Vector3d x,
			double h) {
		for (int side = 0; side < WheelCast.WALL_SIDES; side++) {
			int ray = cast.wallRays[side];
			if (ray < 0) {
				continue;
			}
			cast.wallPoint(side);
			double gap = cast.wallGaps[ray];
			double sign = cast.wallPositive[ray] ? 1.0 : -1.0;
			int axis = cast.wallAxes[ray];
			double rx = cast.pushX - x.x;
			double ry = cast.pushY - x.y;
			double rz = cast.pushZ - x.z;
			double speed = axis == 0 ? v.x + w.y * rz - w.z * ry : axis == 1 ? v.y + w.z * rx - w.x * rz : v.z + w.x * ry - w.y * rx;
			if (gap < Math.max(0.0, -sign * speed) * h + WheelCast.RIM_MARGIN) {
				body.addWheelContact(WheelCast.wallKey(index, side), spec.part(), cast.pushX, cast.pushY, cast.pushZ, axis == 0 ? sign : 0.0,
					axis == 1 ? sign : 0.0, axis == 2 ? sign : 0.0, Math.max(gap, -WheelCast.WALL_MAX_DEPTH), spec.localX(), spec.localY(),
					spec.localZ());
			}
		}
	}

	/** Un contact « jante » sous le rayon {@code ray}. */
	private static void addRimContact(CollisionBody body, WheelCast cast, WheelSet.Spec spec, int index, int ray, WheelSize size, double r) {
		double gap = cast.gaps[ray];
		int line = ray / WheelGeometry.RAYS_PER_LINE;
		double along = WheelGeometry.RAY_FRACTIONS[ray % WheelGeometry.RAYS_PER_LINE] * r;
		double half = Math.sqrt(Math.max(0.0, r * r - along * along));
		double lateral = WheelGeometry.lineOffset(size, line);
		// Point de jante sous le rayon (roue en butée haute) et normale vers le centre de la ligne.
		double nx = (-cast.fX * along - cast.uX * half) / r;
		double ny = (-cast.fY * along - cast.uY * half) / r;
		double nz = (-cast.fZ * along - cast.uZ * half) / r;
		double qx = cast.topX + cast.axleX * lateral - nx * r;
		double qy = cast.topY + cast.axleY * lateral - ny * r;
		double qz = cast.topZ + cast.axleZ * lateral - nz * r;
		body.addWheelContact(WheelCast.rimKey(index, ray), spec.part(), qx, qy, qz, nx, ny, nz, Math.max(gap, -WheelCast.RIM_MAX_DEPTH),
			spec.localX(), spec.localY(), spec.localZ());
	}

	/**
	 * Normale de support, inclinaison bornée à 45° autour de {@code −u}. La roue repose sur un plan ({@code planeRay ≥ 0},
	 * {@link WheelCast#planeSupport}) : normale de sa face (sol plat : verticale, même si le véhicule tangue ; la normale du cercle
	 * suivrait le véhicule et pousserait de côté). Sur une arête : moyenne des normales de cercle
	 * {@code (−f·x_k − u·√(r² − x_k²))/r} des rayons à moins de {@link WheelCast#NORMAL_BAND} du plus petit écart (une arête ne
	 * fait pas basculer la normale d'un rayon à l'autre).
	 */
	private static void supportNormal(WheelCast cast, WheelState wheel, double r, int planeRay) {
		if (planeRay >= 0) {
			double sign = cast.facePositive[planeRay] ? 1.0 : -1.0;
			int axis = cast.faceAxes[planeRay];
			double fx = axis == 0 ? sign : 0.0;
			double fy = axis == 1 ? sign : 0.0;
			double fz = axis == 2 ? sign : 0.0;
			double up = -(fx * cast.uX + fy * cast.uY + fz * cast.uZ);
			if (up >= WheelCast.MAX_TILT_COS) {
				wheel.nx = fx;
				wheel.ny = fy;
				wheel.nz = fz;
				return;
			}
			// Face trop inclinée par rapport à la suspension : ramenée à 45° de −u, dans son plan.
			double tx = fx + up * cast.uX;
			double ty = fy + up * cast.uY;
			double tz = fz + up * cast.uZ;
			double length = Math.sqrt(tx * tx + ty * ty + tz * tz);
			if (length < 1.0e-9) {
				wheel.nx = -cast.uX;
				wheel.ny = -cast.uY;
				wheel.nz = -cast.uZ;
				return;
			}
			double c = WheelCast.MAX_TILT_COS;
			wheel.nx = -cast.uX * c + tx / length * c;
			wheel.ny = -cast.uY * c + ty / length * c;
			wheel.nz = -cast.uZ * c + tz / length * c;
			return;
		}
		double sumAlong = 0.0;
		double sumUp = 0.0;
		for (int ray = 0; ray < cast.rays; ray++) {
			if (cast.gaps[ray] <= cast.gap + WheelCast.NORMAL_BAND) {
				double along = WheelGeometry.RAY_FRACTIONS[ray % WheelGeometry.RAYS_PER_LINE] * r;
				sumAlong -= along;
				sumUp += Math.sqrt(Math.max(0.0, r * r - along * along));
			}
		}
		// n = (sumUp·(−u) + sumAlong·f) normalisé, dans le plan (f, u) de la roue.
		double length = Math.hypot(sumAlong, sumUp);
		double up = length > 0.0 ? sumUp / length : 1.0;
		double tilt = length > 0.0 ? sumAlong / length : 0.0;
		if (up < WheelCast.MAX_TILT_COS) {
			up = WheelCast.MAX_TILT_COS;
			tilt = Math.copySign(WheelCast.MAX_TILT_COS, tilt);
		}
		wheel.nx = -cast.uX * up + cast.fX * tilt;
		wheel.ny = -cast.uY * up + cast.fY * tilt;
		wheel.nz = -cast.uZ * up + cast.fZ * tilt;
	}

	/** Directions d'adhérence : longitudinale {@code l} = sens de roulement projeté sur le plan de contact, latérale {@code n × l}. */
	private static void tangents(WheelCast cast, WheelState wheel) {
		double along = cast.fX * wheel.nx + cast.fY * wheel.ny + cast.fZ * wheel.nz;
		double lx = cast.fX - along * wheel.nx;
		double ly = cast.fY - along * wheel.ny;
		double lz = cast.fZ - along * wheel.nz;
		double length = Math.sqrt(lx * lx + ly * ly + lz * lz);
		if (length < 1.0e-9) {
			// Sens de roulement le long de la normale (impossible avec une inclinaison bornée à 45°) : axe de roue en repli.
			lx = cast.axleY * wheel.nz - cast.axleZ * wheel.ny;
			ly = cast.axleZ * wheel.nx - cast.axleX * wheel.nz;
			lz = cast.axleX * wheel.ny - cast.axleY * wheel.nx;
			length = Math.sqrt(lx * lx + ly * ly + lz * lz);
		}
		wheel.lx = lx / length;
		wheel.ly = ly / length;
		wheel.lz = lz / length;
		wheel.sx = wheel.ny * wheel.lz - wheel.nz * wheel.ly;
		wheel.sy = wheel.nz * wheel.lx - wheel.nx * wheel.lz;
		wheel.sz = wheel.nx * wheel.ly - wheel.ny * wheel.lx;
	}

	/**
	 * Préparation des roues au sol (bras, masses effectives, suspension molle, bornes du mode) et démarrage à chaud de leurs
	 * impulsions du sous-pas précédent, mises à l'échelle de {@code h} comme les contacts. Amortissement
	 * {@code c = 2ζ·√(k·m_roue)}, {@code m_roue} = masse du corps / nombre de roues (mode de pompage).
	 */
	public static void prepare(CollisionBody body, WheelSet wheels, double h) {
		wheels.solved = true;
		RigidBodyState state = body.state();
		Vector3d x = state.position;
		Vector3d v = state.velocity;
		Vector3d w = state.angularVelocity;
		Matrix3dc inv = body.inverseInertiaWorld();
		double im = body.inverseMass();
		double previousStep = body.previousStep();
		double ratio = previousStep > 0.0 ? h / previousStep : 1.0;
		double massPerWheel = im > 0.0 ? 1.0 / (im * wheels.size()) : 0.0;
		for (int i = 0; i < wheels.size(); i++) {
			WheelState wheel = wheels.states[i];
			if (!wheel.touching) {
				clearImpulses(wheel);
				continue;
			}
			WheelSet.Spec spec = wheels.spec(i);
			wheel.rx = wheel.px - x.x;
			wheel.ry = wheel.py - x.y;
			wheel.rz = wheel.pz - x.z;
			double rnX = wheel.ry * wheel.nz - wheel.rz * wheel.ny;
			double rnY = wheel.rz * wheel.nx - wheel.rx * wheel.nz;
			double rnZ = wheel.rx * wheel.ny - wheel.ry * wheel.nx;
			double rlX = wheel.ry * wheel.lz - wheel.rz * wheel.ly;
			double rlY = wheel.rz * wheel.lx - wheel.rx * wheel.lz;
			double rlZ = wheel.rx * wheel.ly - wheel.ry * wheel.lx;
			double rsX = wheel.ry * wheel.sz - wheel.rz * wheel.sy;
			double rsY = wheel.rz * wheel.sx - wheel.rx * wheel.sz;
			double rsZ = wheel.rx * wheel.sy - wheel.ry * wheel.sx;
			wheel.anX = inv.m00() * rnX + inv.m10() * rnY + inv.m20() * rnZ;
			wheel.anY = inv.m01() * rnX + inv.m11() * rnY + inv.m21() * rnZ;
			wheel.anZ = inv.m02() * rnX + inv.m12() * rnY + inv.m22() * rnZ;
			wheel.alX = inv.m00() * rlX + inv.m10() * rlY + inv.m20() * rlZ;
			wheel.alY = inv.m01() * rlX + inv.m11() * rlY + inv.m21() * rlZ;
			wheel.alZ = inv.m02() * rlX + inv.m12() * rlY + inv.m22() * rlZ;
			wheel.asX = inv.m00() * rsX + inv.m10() * rsY + inv.m20() * rsZ;
			wheel.asY = inv.m01() * rsX + inv.m11() * rsY + inv.m21() * rsZ;
			wheel.asZ = inv.m02() * rsX + inv.m12() * rsY + inv.m22() * rsZ;
			double kN = im + rnX * wheel.anX + rnY * wheel.anY + rnZ * wheel.anZ;
			wheel.massL = inverse(im + rlX * wheel.alX + rlY * wheel.alY + rlZ * wheel.alZ);
			wheel.massS = inverse(im + rsX * wheel.asX + rsY * wheel.asY + rsZ * wheel.asZ);

			// Suspension : contrainte molle unilatérale (Catto), implicite donc stable quelle que soit la raideur.
			double k = spec.stiffness();
			double damping = 2.0 * spec.dampingRatio() * Math.sqrt(k * massPerWheel);
			double denominator = damping + h * k;
			if (denominator > 1.0e-9 && kN > 1.0e-12) {
				wheel.gamma = 1.0 / (h * denominator);
				wheel.bias = wheel.compression * k / denominator;
				wheel.massSoft = 1.0 / (kN + wheel.gamma);
			} else {
				wheel.gamma = 0.0;
				wheel.bias = 0.0;
				wheel.massSoft = 0.0;
			}

			wheel.rollingSpeed = pointVelocity(v, w, wheel, wheel.lx, wheel.ly, wheel.lz);
			wheel.brakeCap = Double.POSITIVE_INFINITY;
			wheel.motorTarget = 0.0;
			wheel.motorLimit = 0.0;
			wheel.motorGamma = 0.0;
			wheel.massMotor = 0.0;
			switch (wheel.mode) {
				case MOTOR -> {
					wheel.brakeCoefficient = wheel.rolling;
					wheel.motorTarget = wheel.drive * spec.maxSpeed();
					double force = Math.min(spec.maxForce(), spec.maxPower() / Math.max(Math.abs(wheel.rollingSpeed), wheel.kneeSpeed));
					wheel.motorLimit = force * wheels.energy * h;
					double gain = spec.maxForce() / MOTOR_SLIP;
					if (gain > 0.0 && wheel.massL > 0.0) {
						wheel.motorGamma = 1.0 / (h * gain);
						wheel.massMotor = 1.0 / (1.0 / wheel.massL + wheel.motorGamma);
					}
				}
				case BRAKE -> wheel.brakeCoefficient = wheel.mu;
				case DAMPENER_BRAKE -> {
					wheel.brakeCoefficient = wheel.mu;
					if (Math.abs(wheel.rollingSpeed) >= HOLD_SPEED) {
						wheel.brakeCap = DAMPENER_BRAKE_FORCE * spec.maxForce() * h;
					}
				}
				case FREE -> wheel.brakeCoefficient = wheel.rolling;
			}

			if (wheel.warm) {
				wheel.lambdaN *= ratio;
				wheel.lambdaB *= ratio;
				wheel.lambdaM = wheel.mode == WheelDrive.Mode.MOTOR ? wheel.lambdaM * ratio : 0.0;
				wheel.lambdaS *= ratio;
				apply(body, wheel, wheel.lambdaN, wheel.lambdaB + wheel.lambdaM, wheel.lambdaS);
			} else {
				clearImpulses(wheel);
			}
		}
	}

	/** Une itération de Gauss-Seidel sur les roues au sol : suspension, freinage/roulement, moteur, latérale, disque. */
	public static void solve(CollisionBody body, WheelSet wheels) {
		RigidBodyState state = body.state();
		Vector3d v = state.velocity;
		Vector3d w = state.angularVelocity;
		for (int i = 0; i < wheels.size(); i++) {
			WheelState wheel = wheels.states[i];
			if (!wheel.touching) {
				continue;
			}
			// Suspension (v_n > 0 : le point s'écarte du sol).
			double vn = pointVelocity(v, w, wheel, wheel.nx, wheel.ny, wheel.nz);
			double lambda = Math.max(wheel.lambdaN + wheel.massSoft * (-vn + wheel.bias - wheel.gamma * wheel.lambdaN), 0.0);
			double dn = lambda - wheel.lambdaN;
			wheel.lambdaN = lambda;
			if (dn != 0.0) {
				apply(body, wheel, dn, 0.0, 0.0);
			}

			// Freinage ou roulement : vitesse de roulement visée nulle.
			double grip = wheel.mu * wheel.lambdaN;
			double brakeBound = Math.min(wheel.brakeCoefficient * wheel.lambdaN, wheel.brakeCap);
			double vl = pointVelocity(v, w, wheel, wheel.lx, wheel.ly, wheel.lz);
			double brake = clampSymmetric(wheel.lambdaB - vl * wheel.massL, brakeBound);
			double dl = brake - wheel.lambdaB;
			wheel.lambdaB = brake;
			if (dl != 0.0) {
				apply(body, wheel, 0.0, dl, 0.0);
			}

			// Moteur : vitesse visée (contrainte molle), impulsion bornée par F·h.
			if (wheel.mode == WheelDrive.Mode.MOTOR && wheel.motorLimit > 0.0) {
				vl = pointVelocity(v, w, wheel, wheel.lx, wheel.ly, wheel.lz);
				double motor = clampSymmetric(wheel.lambdaM + wheel.massMotor * (wheel.motorTarget - vl - wheel.motorGamma * wheel.lambdaM),
					wheel.motorLimit);
				double dm = motor - wheel.lambdaM;
				wheel.lambdaM = motor;
				if (dm != 0.0) {
					apply(body, wheel, 0.0, dm, 0.0);
				}
			}

			// Latérale : glissement visé nul.
			double vs = pointVelocity(v, w, wheel, wheel.sx, wheel.sy, wheel.sz);
			double side = clampSymmetric(wheel.lambdaS - vs * wheel.massS, grip);
			double ds = side - wheel.lambdaS;
			wheel.lambdaS = side;
			if (ds != 0.0) {
				apply(body, wheel, 0.0, 0.0, ds);
			}

			// Disque de frottement : l'effort tangent total ne dépasse pas μλ.
			double longitudinal = wheel.lambdaB + wheel.lambdaM;
			double total = longitudinal * longitudinal + wheel.lambdaS * wheel.lambdaS;
			if (total > grip * grip) {
				double scale = total > 0.0 ? grip / Math.sqrt(total) : 0.0;
				double brakeScaled = wheel.lambdaB * scale;
				double motorScaled = wheel.lambdaM * scale;
				double sideScaled = wheel.lambdaS * scale;
				double dLong = brakeScaled - wheel.lambdaB + motorScaled - wheel.lambdaM;
				double dSide = sideScaled - wheel.lambdaS;
				wheel.lambdaB = brakeScaled;
				wheel.lambdaM = motorScaled;
				wheel.lambdaS = sideScaled;
				apply(body, wheel, 0.0, dLong, dSide);
			}
		}
	}

	/**
	 * Fin du sous-pas de durée {@code h} : appui du corps (une roue dont la suspension porte), roues au sol, effort de
	 * suspension, énergie motrice ({@code min(P_max, |F_moteur|·max(|v_l|, 1 m/s))} en mode moteur, cumulée pour la moyenne du
	 * tick) ; les impulsions deviennent le démarrage à chaud du sous-pas suivant.
	 */
	public static void finish(CollisionBody body, WheelSet wheels, double h) {
		boolean supported = false;
		boolean touching = false;
		for (int i = 0; i < wheels.size(); i++) {
			WheelState wheel = wheels.states[i];
			if (!wheel.touching || !wheels.solved) {
				clearImpulses(wheel);
				wheel.load = 0.0;
				wheel.warm = false;
				touching |= wheel.touching;
				continue;
			}
			touching = true;
			supported |= wheel.lambdaN > 0.0;
			wheel.load = h > 0.0 ? wheel.lambdaN / h : 0.0;
			if (wheel.mode == WheelDrive.Mode.MOTOR && h > 0.0) {
				double force = Math.abs(wheel.lambdaM) / h;
				double power = Math.min(wheels.spec(i).maxPower(), force * Math.max(Math.abs(wheel.rollingSpeed), POWER_FLOOR_SPEED));
				wheel.energySum += power * h;
			}
			wheel.warm = true;
		}
		wheels.tickTime += h;
		wheels.anyTouching = touching;
		body.applyWheelResults(supported, touching);
	}

	/**
	 * {@code value} borné à {@code [−bound, bound]}, comme {@code Math.clamp} (borne infinie comprise), mais sans exception : une borne
	 * NaN ou négative donne 0, une valeur non finie aussi (une NaN dans un état ne doit pas arrêter le tick du serveur).
	 */
	static double clampSymmetric(double value, double bound) {
		if (!(bound >= 0.0) || !Double.isFinite(value)) {
			return 0.0;
		}
		return value < -bound ? -bound : value > bound ? bound : value;
	}

	private static void clearImpulses(WheelState wheel) {
		wheel.lambdaN = 0.0;
		wheel.lambdaB = 0.0;
		wheel.lambdaM = 0.0;
		wheel.lambdaS = 0.0;
	}

	/** Composante de la vitesse du point d'application {@code v + ω × r} le long de {@code (dx, dy, dz)}. */
	private static double pointVelocity(Vector3d v, Vector3d w, WheelState wheel, double dx, double dy, double dz) {
		return (v.x + w.y * wheel.rz - w.z * wheel.ry) * dx + (v.y + w.z * wheel.rx - w.x * wheel.rz) * dy
			+ (v.z + w.x * wheel.ry - w.y * wheel.rx) * dz;
	}

	/** Applique au corps l'impulsion {@code dn·n + dl·l + ds·s} au point d'application de la roue. */
	private static void apply(CollisionBody body, WheelState wheel, double dn, double dl, double ds) {
		RigidBodyState state = body.state();
		double im = body.inverseMass();
		state.velocity.add(
			im * (dn * wheel.nx + dl * wheel.lx + ds * wheel.sx),
			im * (dn * wheel.ny + dl * wheel.ly + ds * wheel.sy),
			im * (dn * wheel.nz + dl * wheel.lz + ds * wheel.sz));
		state.angularVelocity.add(
			dn * wheel.anX + dl * wheel.alX + ds * wheel.asX,
			dn * wheel.anY + dl * wheel.alY + ds * wheel.asY,
			dn * wheel.anZ + dl * wheel.alZ + ds * wheel.asZ);
	}

	private static double inverse(double k) {
		return k > 1.0e-12 ? 1.0 / k : 0.0;
	}
}
