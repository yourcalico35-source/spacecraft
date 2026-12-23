package com.spacecraft.ship.wheel;

import com.spacecraft.core.definition.BlockDefinitions.WheelDefinition;
import com.spacecraft.ship.collision.CollisionBody;
import java.util.List;

/**
 * Roues d'un corps de collision ({@link CollisionBody#setWheels}) : spécifications dans le repère du corps, commandes du tick
 * ({@link WheelDrive}) et état d'exécution, alloué une fois (aucune allocation par sous-pas). Résolu par {@link WheelSolver}
 * dans la même boucle de Gauss-Seidel que les contacts de coque (WHEELS_DESIGN §1).
 *
 * <p>Usage par tick (fait par {@code ContactSolver}) : {@link #beginTick()}, puis à chaque sous-pas les briques de
 * {@link WheelSolver}, puis {@link #endTick()} ; {@link #reset()} quand le corps est gelé ou déplacé. Les commandes se posent
 * avant le tick ; les résultats ({@link #touching}, {@link #compression}, {@link #power}…) se lisent après. Non thread-safe.
 */
public final class WheelSet {
	/** Roues au plus par corps (WHEELS_DESIGN, « Réseau et prédiction »). */
	public static final int MAX_WHEELS = 64;
	/** Avant par défaut, avant toute commande : −Z local (nord d'un vaisseau non tourné). */
	private static final double[] DEFAULT_FORWARD = {0.0, 0.0, -1.0};

	private final Spec[] specs;
	final WheelState[] states;
	/** Lanceur de rayons de ce corps (tampons réutilisés). */
	final WheelCast cast = new WheelCast();
	/** Union des volumes balayés, repère du corps : {@code minX, minY, minZ, maxX, maxY, maxZ}. */
	private final double[] bounds = new double[6];
	/** Facteur d'énergie de la propulsion dans {@code [0, 1]} ({@code ShipController.powerFactor}). */
	double energy = 1.0;
	/** Durée simulée du tick en cours (s), pour la moyenne de puissance. */
	double tickTime;
	/** Une roue touchait au dernier sous-pas. */
	boolean anyTouching;
	/** Les contraintes du sous-pas en cours ont été préparées et résolues (corps dynamique) : leurs impulsions comptent. */
	boolean solved;
	/** Tampons de {@link WheelDrive#apply} (aucune allocation par tick). */
	final double[] driveF0 = new double[3];
	final WheelDrive.Mode[] driveModes;
	final double[] driveCommands;
	final double[] driveAngles;
	/** Tampons de l'épure de braquage ({@link WheelDrive#apply}) : rôle de chaque roue, position le long de l'avant et en travers. */
	final byte[] driveRoles;
	final double[] driveAlong;
	final double[] driveAcross;

	/**
	 * @throws IllegalArgumentException au-delà de {@link #MAX_WHEELS} roues
	 */
	public WheelSet(List<Spec> specs) {
		if (specs.size() > MAX_WHEELS) {
			throw new IllegalArgumentException("au plus " + MAX_WHEELS + " roues par corps : " + specs.size());
		}
		this.specs = specs.toArray(new Spec[0]);
		this.states = new WheelState[this.specs.length];
		this.driveModes = new WheelDrive.Mode[this.specs.length];
		this.driveCommands = new double[this.specs.length];
		this.driveAngles = new double[this.specs.length];
		this.driveRoles = new byte[this.specs.length];
		this.driveAlong = new double[this.specs.length];
		this.driveAcross = new double[this.specs.length];
		double[] point = new double[3];
		double[] box = new double[6];
		double[] f0 = new double[3];
		for (int i = 0; i < this.specs.length; i++) {
			Spec spec = this.specs[i];
			WheelState state = new WheelState();
			WheelGeometry.topCenter(spec, point);
			state.topX = point[0];
			state.topY = point[1];
			state.topZ = point[2];
			state.upX = spec.upX();
			state.upY = spec.upY();
			state.upZ = spec.upZ();
			WheelDefinition definition = spec.size().definition();
			state.kneeSpeed = definition.maxForceN() > 0.0 ? definition.maxPowerMW() * 1.0e6 / definition.maxForceN() : 1.0;
			double rightX = DEFAULT_FORWARD[1] * spec.upZ() - DEFAULT_FORWARD[2] * spec.upY();
			double rightY = DEFAULT_FORWARD[2] * spec.upX() - DEFAULT_FORWARD[0] * spec.upZ();
			double rightZ = DEFAULT_FORWARD[0] * spec.upY() - DEFAULT_FORWARD[1] * spec.upX();
			WheelGeometry.orientedRolling(spec.axisX(), spec.axisY(), spec.axisZ(), spec.upX(), spec.upY(), spec.upZ(), DEFAULT_FORWARD[0],
				DEFAULT_FORWARD[1], DEFAULT_FORWARD[2], rightX, rightY, rightZ, f0);
			state.f0X = f0[0];
			state.f0Y = f0[1];
			state.f0Z = f0[2];
			state.steer(0.0);
			states[i] = state;
		}
		refreshBounds();
	}

	/** Union des volumes balayés des spécifications courantes. */
	private void refreshBounds() {
		double[] box = new double[6];
		for (int i = 0; i < specs.length; i++) {
			WheelGeometry.sweptBox(specs[i], box);
			for (int k = 0; k < 3; k++) {
				bounds[k] = i == 0 ? box[k] : Math.min(bounds[k], box[k]);
				bounds[k + 3] = i == 0 ? box[k + 3] : Math.max(bounds[k + 3], box[k + 3]);
			}
		}
	}

	/**
	 * Déplace les roues dans le repère du corps sans refaire le jeu (articulation d'un groupe qui bouge : mêmes roues, mêmes
	 * réglages, autres transformations des parties) : spécifications remplacées, géométrie de chaque roue (butée haute, haut, sens
	 * de roulement réorienté du même côté) et volumes mis à jour ; roues au sol, démarrage à chaud et mesures gardés.
	 *
	 * @throws IllegalArgumentException si le nombre de roues ou une taille change
	 */
	public void relocate(List<Spec> moved) {
		if (moved.size() != specs.length) {
			throw new IllegalArgumentException("déplacement de " + moved.size() + " roues sur un jeu de " + specs.length);
		}
		double[] point = new double[3];
		double[] rolling = new double[3];
		for (int i = 0; i < specs.length; i++) {
			Spec spec = moved.get(i);
			if (spec.size() != specs[i].size()) {
				throw new IllegalArgumentException("taille de la roue " + i + " changée au déplacement");
			}
			specs[i] = spec;
			WheelState state = states[i];
			WheelGeometry.topCenter(spec, point);
			state.topX = point[0];
			state.topY = point[1];
			state.topZ = point[2];
			state.upX = spec.upX();
			state.upY = spec.upY();
			state.upZ = spec.upZ();
			WheelGeometry.rollingDirection(spec.axisX(), spec.axisY(), spec.axisZ(), spec.upX(), spec.upY(), spec.upZ(), rolling);
			double sign = rolling[0] * state.f0X + rolling[1] * state.f0Y + rolling[2] * state.f0Z >= 0.0 ? 1.0 : -1.0;
			state.f0X = rolling[0] * sign;
			state.f0Y = rolling[1] * sign;
			state.f0Z = rolling[2] * sign;
			state.steer(state.steer);
		}
		refreshBounds();
	}

	public int size() {
		return specs.length;
	}

	public Spec spec(int index) {
		return specs[index];
	}

	/** Spécifications, dans l'ordre des indices. */
	public List<Spec> specs() {
		return List.of(specs);
	}

	/** Coordonnée {@code k} (0..5 : min x, y, z, max x, y, z) de l'union des volumes balayés (repère du corps ; roues requises). */
	public double bound(int k) {
		return bounds[k];
	}

	// --- Commandes ----------------------------------------------------------------------------------

	/** Sens de roulement orienté ({@code f0}, repère du corps, unitaire) : la propulsion positive pousse vers lui. */
	public void orient(int index, double f0X, double f0Y, double f0Z) {
		WheelState state = states[index];
		state.f0X = f0X;
		state.f0Y = f0Y;
		state.f0Z = f0Z;
		state.steer(state.steer);
	}

	/**
	 * Commande d'une roue pour le tick : mode, propulsion dans {@code [−1, 1]} (vers {@code f0} ; vitesse visée
	 * {@code drive·v_max} en mode {@link WheelDrive.Mode#MOTOR}) et angle de braquage (rad, positif vers {@code f0 × up}).
	 */
	public void command(int index, WheelDrive.Mode mode, double drive, double steerAngle) {
		WheelState state = states[index];
		state.mode = mode;
		state.drive = Double.isFinite(drive) ? Math.clamp(drive, -1.0, 1.0) : 0.0;
		state.steer(Double.isFinite(steerAngle) ? steerAngle : 0.0);
	}

	/** Facteur d'énergie de la propulsion dans {@code [0, 1]} : multiplie la force motrice (0 : ni propulsion ni braquage). */
	public void setEnergy(double energy) {
		this.energy = Double.isFinite(energy) ? Math.clamp(energy, 0.0, 1.0) : 0.0;
	}

	public double energy() {
		return energy;
	}

	public WheelDrive.Mode mode(int index) {
		return states[index].mode;
	}

	public double drive(int index) {
		return states[index].drive;
	}

	public double steerAngle(int index) {
		return states[index].steer;
	}

	/** Sens de roulement orienté non braqué {@code f0} (repère du corps) : {@code out = x, y, z}. */
	public void orientedRolling(int index, double[] out) {
		WheelState state = states[index];
		out[0] = state.f0X;
		out[1] = state.f0Y;
		out[2] = state.f0Z;
	}

	/** Sens de roulement braqué (repère du corps) : {@code out = x, y, z}. */
	public void rollingDirection(int index, double[] out) {
		WheelState state = states[index];
		out[0] = state.fX;
		out[1] = state.fY;
		out[2] = state.fZ;
	}

	// --- Résultats (dernier sous-pas, ou dernier tick pour la puissance) -------------------------------

	/** La roue touchait le sol au dernier sous-pas simulé. */
	public boolean touching(int index) {
		return states[index].touching;
	}

	/** Une roue touchait le sol au dernier sous-pas simulé. */
	public boolean anyTouching() {
		return anyTouching;
	}

	/** Roues au sol au dernier sous-pas simulé. */
	public int touchingCount() {
		int count = 0;
		for (WheelState state : states) {
			if (state.touching) {
				count++;
			}
		}
		return count;
	}

	/** Compression de la suspension au dernier sous-pas (blocs, 0 à pleine détente ou en l'air, la course en butée). */
	public double compression(int index) {
		return states[index].compression;
	}

	/** Effort de la suspension au dernier sous-pas (N). */
	public double load(int index) {
		return states[index].load;
	}

	/** Vitesse de roulement du point de contact le long du sens de roulement au dernier sous-pas (m/s ; 0 en l'air). */
	public double rollingSpeed(int index) {
		WheelState state = states[index];
		return state.touching ? state.rollingSpeed : 0.0;
	}

	/**
	 * Puissance électrique moyenne de la propulsion de la roue sur le dernier tick terminé (W), moyennée sur ses sous-pas :
	 * {@code min(P_max, |F_moteur|·max(|v_l|, 1 m/s))} en mode moteur, 0 sinon (repos, frein, roue libre). À demander au tick
	 * suivant, comme les propulseurs.
	 */
	public double power(int index) {
		return states[index].tickPower;
	}

	/** Somme des puissances des roues sur le dernier tick terminé (W). */
	public double totalPower() {
		double total = 0.0;
		for (WheelState state : states) {
			total += state.tickPower;
		}
		return total;
	}

	// --- Cycle (appelé par ContactSolver) ---------------------------------------------------------------

	/** Début d'un tick simulé : la moyenne de puissance repart de zéro. */
	public void beginTick() {
		tickTime = 0.0;
		for (WheelState state : states) {
			state.energySum = 0.0;
		}
	}

	/** Fin d'un tick simulé : puissance moyenne de chaque roue sur ses sous-pas. */
	public void endTick() {
		for (WheelState state : states) {
			state.tickPower = tickTime > 0.0 ? state.energySum / tickTime : 0.0;
		}
	}

	/**
	 * Reprend l'état d'exécution des mêmes roues d'un ancien jeu (jeu refait : réglage d'une autre roue, groupe formé ou dissous) :
	 * roue au sol, démarrage à chaud, compression, effort et mesures. {@code from[i]} : indice dans {@code old} de la roue {@code i}, ou
	 * −1 (roue nouvelle, état neuf). Renvoie vrai si une roue reprise touchait le sol.
	 */
	public boolean carryOver(WheelSet old, int[] from) {
		boolean touching = false;
		for (int i = 0; i < states.length && i < from.length; i++) {
			int j = from[i];
			if (j < 0 || j >= old.states.length || old.specs[j].size() != specs[i].size()) {
				continue;
			}
			WheelState source = old.states[j];
			WheelState target = states[i];
			target.touching = source.touching;
			target.warm = source.warm;
			target.gap = source.gap;
			target.compression = Math.min(source.compression, specs[i].travel());
			target.lambdaN = source.lambdaN;
			target.lambdaB = source.lambdaB;
			target.lambdaM = source.lambdaM;
			target.lambdaS = source.lambdaS;
			target.load = source.load;
			target.rollingSpeed = source.rollingSpeed;
			target.tickPower = source.tickPower;
			touching |= source.touching;
		}
		anyTouching = touching;
		return touching;
	}

	/**
	 * Correspondance des roues d'un ancien jeu par leur bloc (partie et centre du bloc dans sa partie) : {@code from[i]} = indice dans
	 * {@code old} de la roue {@code i} de ce jeu, ou −1. Pour qui n'a pas les block entities (client, tests).
	 */
	public int[] matchByBlock(WheelSet old) {
		int[] from = new int[specs.length];
		for (int i = 0; i < specs.length; i++) {
			from[i] = -1;
			Spec spec = specs[i];
			for (int j = 0; j < old.specs.length; j++) {
				Spec before = old.specs[j];
				if (before.part() == spec.part() && before.localX() == spec.localX() && before.localY() == spec.localY()
					&& before.localZ() == spec.localZ()) {
					from[i] = j;
					break;
				}
			}
		}
		return from;
	}

	/** Doubles par roue de {@link #warmStart}. */
	private static final int WARM_FIELDS = 5;

	/**
	 * Démarrage à chaud de chaque roue (roue au sol au dernier sous-pas, impulsions cumulées de la suspension, du freinage, du moteur
	 * et latérale), copié : ce que le prochain sous-pas reprend. La prédiction du pilote le garde après chaque entrée prédite pour
	 * rejouer depuis cet instant avec le démarrage à chaud de cet instant ({@link #restoreWarmStart}, lot R3).
	 */
	public double[] warmStart() {
		double[] out = new double[states.length * WARM_FIELDS];
		for (int i = 0; i < states.length; i++) {
			WheelState state = states[i];
			int k = i * WARM_FIELDS;
			out[k] = state.warm ? 1.0 : 0.0;
			out[k + 1] = state.lambdaN;
			out[k + 2] = state.lambdaB;
			out[k + 3] = state.lambdaM;
			out[k + 4] = state.lambdaS;
		}
		return out;
	}

	/** Rétablit un démarrage à chaud copié par {@link #warmStart} sur ce même jeu (sans effet si la taille ne correspond pas). */
	public void restoreWarmStart(double[] saved) {
		if (saved.length != states.length * WARM_FIELDS) {
			return;
		}
		for (int i = 0; i < states.length; i++) {
			WheelState state = states[i];
			int k = i * WARM_FIELDS;
			state.warm = saved[k] != 0.0;
			state.lambdaN = saved[k + 1];
			state.lambdaB = saved[k + 2];
			state.lambdaM = saved[k + 3];
			state.lambdaS = saved[k + 4];
		}
	}

	/** Oublie contacts, démarrage à chaud et puissance (corps gelé, déplacé ou sorti de la simulation). */
	public void reset() {
		anyTouching = false;
		tickTime = 0.0;
		for (WheelState state : states) {
			state.forget();
			state.energySum = 0.0;
			state.tickPower = 0.0;
		}
	}

	/**
	 * Spécification physique d'une roue, dans le repère du corps (WHEELS_DESIGN, « Réglages par roue » ; le lot R2 la tire des
	 * réglages du bloc). Longueurs en blocs (= m), forces en N, puissance en W, vitesses en m/s, angles en radians. Axe et haut
	 * sont normalisés (le haut rendu orthogonal à l'axe) ; bornes appliquées par le constructeur.
	 *
	 * @param part               partie du corps qui porte le bloc de suspension (chocs des contacts « jante »)
	 * @param localX             centre du bloc de suspension dans le repère de sa partie (point local des chocs)
	 * @param x                  centre du bloc de suspension dans le repère du corps
	 * @param axisX              axe de roue = face de montage (la roue est hors du bloc, de ce côté)
	 * @param upX                haut de la suspension ({@code −u} ; +Y local du vaisseau qui porte la roue)
	 * @param size               taille de roue (rayon, largeur, lignes de rayons, vitesse de coude)
	 * @param stiffness          raideur {@code k} (N/m)
	 * @param dampingRatio       taux d'amortissement ζ ({@code amortissement %/50}) rapporté à la masse portée par roue
	 * @param travel             course (blocs)
	 * @param height             décalage de hauteur (blocs ; positif : roue plus basse, véhicule plus haut)
	 * @param friction           adhérence μ ({@code adhérence %/100})
	 * @param maxForce           force motrice maximale {@code F_max} (N)
	 * @param maxPower           puissance motrice effective {@code P_max × puissance %} (W)
	 * @param maxSpeed           vitesse de roulement visée à pleine commande {@code v_max} (m/s)
	 * @param maxSteer           braquage maximal (rad, au plus 45°)
	 * @param propulsion         propulsion active
	 * @param steering           braquage actif
	 * @param invertPropulsion   propulsion inversée
	 * @param invertSteering     braquage inversé
	 * @param permanentBrake     frein permanent
	 * @param handbrakeAllowed   le frein à main agit sur cette roue
	 * @param propulsionOverride forçage de propulsion dans {@code [−1, 1]} (0 : aucun ; remplace la commande du pilote)
	 * @param steeringOverride   forçage de braquage dans {@code [−1, 1]} (0 : aucun ; braquage instantané)
	 */
	public record Spec(int part, double localX, double localY, double localZ, double x, double y, double z, double axisX, double axisY,
			double axisZ, double upX, double upY, double upZ, WheelSize size, double stiffness, double dampingRatio, double travel,
			double height, double friction, double maxForce, double maxPower, double maxSpeed, double maxSteer, boolean propulsion,
			boolean steering, boolean invertPropulsion, boolean invertSteering, boolean permanentBrake, boolean handbrakeAllowed,
			double propulsionOverride, double steeringOverride) {
		/** Taux d'amortissement par défaut (amortissement 40 %). */
		public static final double DEFAULT_DAMPING_RATIO = 0.8;
		/** Adhérence par défaut (80 %). */
		public static final double DEFAULT_FRICTION = 0.8;
		/** Braquage maximal réglable (rad). */
		public static final double MAX_STEER = Math.PI / 4.0;

		public Spec {
			if (part < 0) {
				throw new IllegalArgumentException("partie négative : " + part);
			}
			java.util.Objects.requireNonNull(size, "size");
			requireFinite(localX, localY, localZ, x, y, z, axisX, axisY, axisZ, upX, upY, upZ, stiffness, dampingRatio, travel, height,
				friction, maxForce, maxPower, maxSpeed, maxSteer, propulsionOverride, steeringOverride);
			double axisLength = Math.sqrt(axisX * axisX + axisY * axisY + axisZ * axisZ);
			if (axisLength < 1.0e-9) {
				throw new IllegalArgumentException("axe de roue nul");
			}
			axisX /= axisLength;
			axisY /= axisLength;
			axisZ /= axisLength;
			double along = upX * axisX + upY * axisY + upZ * axisZ;
			upX -= along * axisX;
			upY -= along * axisY;
			upZ -= along * axisZ;
			double upLength = Math.sqrt(upX * upX + upY * upY + upZ * upZ);
			if (upLength < 1.0e-9) {
				throw new IllegalArgumentException("haut de suspension parallèle à l'axe de roue");
			}
			upX /= upLength;
			upY /= upLength;
			upZ /= upLength;
			stiffness = Math.max(0.0, stiffness);
			dampingRatio = Math.max(0.0, dampingRatio);
			travel = Math.max(0.0, travel);
			friction = Math.max(0.0, friction);
			maxForce = Math.max(0.0, maxForce);
			maxPower = Math.max(0.0, maxPower);
			maxSpeed = Math.max(0.0, maxSpeed);
			maxSteer = Math.clamp(maxSteer, 0.0, MAX_STEER);
			propulsionOverride = Math.clamp(propulsionOverride, -1.0, 1.0);
			steeringOverride = Math.clamp(steeringOverride, -1.0, 1.0);
		}

		private static void requireFinite(double... values) {
			for (double value : values) {
				if (!Double.isFinite(value)) {
					throw new IllegalArgumentException("valeur non finie dans une spécification de roue");
				}
			}
		}

		/** Rayon de la roue (blocs). */
		public double radius() {
			return size.definition().radius();
		}

		/** Spécification par défaut d'une taille (réglages par défaut du bloc), à compléter. */
		public static Builder builder(WheelSize size) {
			return new Builder(size);
		}

		/** Copie modifiable de cette spécification. */
		public Builder toBuilder() {
			Builder builder = new Builder(size);
			builder.part = part;
			builder.localX = localX;
			builder.localY = localY;
			builder.localZ = localZ;
			builder.localSet = true;
			builder.x = x;
			builder.y = y;
			builder.z = z;
			builder.axisX = axisX;
			builder.axisY = axisY;
			builder.axisZ = axisZ;
			builder.upX = upX;
			builder.upY = upY;
			builder.upZ = upZ;
			builder.stiffness = stiffness;
			builder.dampingRatio = dampingRatio;
			builder.travel = travel;
			builder.height = height;
			builder.friction = friction;
			builder.maxForce = maxForce;
			builder.maxPower = maxPower;
			builder.maxSpeed = maxSpeed;
			builder.maxSteer = maxSteer;
			builder.propulsion = propulsion;
			builder.steering = steering;
			builder.invertPropulsion = invertPropulsion;
			builder.invertSteering = invertSteering;
			builder.permanentBrake = permanentBrake;
			builder.handbrakeAllowed = handbrakeAllowed;
			builder.propulsionOverride = propulsionOverride;
			builder.steeringOverride = steeringOverride;
			return builder;
		}

		/**
		 * Constructeur de spécification. Défauts : réglages par défaut du bloc de la taille (force 50 % : {@code k = k_ref} ;
		 * amortissement 40 % : ζ = 0,8 ; hauteur 0 ; course, force, puissance, vitesse et braquage du tableau ; adhérence 80 % ;
		 * propulsion et braquage actifs, frein à main autorisé), partie 0, axe +X, haut +Y, à l'origine.
		 */
		public static final class Builder {
			private final WheelSize size;
			private int part;
			private double localX, localY, localZ;
			private boolean localSet;
			private double x, y, z;
			private double axisX = 1.0, axisY, axisZ;
			private double upX, upY = 1.0, upZ;
			private double stiffness, dampingRatio = DEFAULT_DAMPING_RATIO, travel, height, friction = DEFAULT_FRICTION;
			private double maxForce, maxPower, maxSpeed, maxSteer;
			private boolean propulsion = true, steering = true, invertPropulsion, invertSteering, permanentBrake, handbrakeAllowed = true;
			private double propulsionOverride, steeringOverride;

			private Builder(WheelSize size) {
				this.size = java.util.Objects.requireNonNull(size, "size");
				WheelDefinition definition = size.definition();
				stiffness = definition.stiffnessRef();
				travel = definition.maxTravel();
				maxForce = definition.maxForceN();
				maxPower = definition.maxPowerMW() * 1.0e6;
				maxSpeed = definition.defaultMaxSpeed();
				maxSteer = Math.toRadians(definition.defaultSteerDeg());
			}

			/** Centre du bloc de suspension dans le repère du corps (et de la partie 0, sauf {@link #local}). */
			public Builder at(double x, double y, double z) {
				this.x = x;
				this.y = y;
				this.z = z;
				return this;
			}

			/** Partie qui porte le bloc et centre du bloc dans son repère (chocs). */
			public Builder local(int part, double x, double y, double z) {
				this.part = part;
				this.localX = x;
				this.localY = y;
				this.localZ = z;
				this.localSet = true;
				return this;
			}

			public Builder axis(double x, double y, double z) {
				this.axisX = x;
				this.axisY = y;
				this.axisZ = z;
				return this;
			}

			public Builder up(double x, double y, double z) {
				this.upX = x;
				this.upY = y;
				this.upZ = z;
				return this;
			}

			public Builder stiffness(double stiffness) {
				this.stiffness = stiffness;
				return this;
			}

			public Builder dampingRatio(double dampingRatio) {
				this.dampingRatio = dampingRatio;
				return this;
			}

			public Builder travel(double travel) {
				this.travel = travel;
				return this;
			}

			public Builder height(double height) {
				this.height = height;
				return this;
			}

			public Builder friction(double friction) {
				this.friction = friction;
				return this;
			}

			public Builder maxForce(double maxForce) {
				this.maxForce = maxForce;
				return this;
			}

			public Builder maxPower(double maxPower) {
				this.maxPower = maxPower;
				return this;
			}

			public Builder maxSpeed(double maxSpeed) {
				this.maxSpeed = maxSpeed;
				return this;
			}

			public Builder maxSteer(double maxSteer) {
				this.maxSteer = maxSteer;
				return this;
			}

			public Builder propulsion(boolean propulsion) {
				this.propulsion = propulsion;
				return this;
			}

			public Builder steering(boolean steering) {
				this.steering = steering;
				return this;
			}

			public Builder invertPropulsion(boolean invert) {
				this.invertPropulsion = invert;
				return this;
			}

			public Builder invertSteering(boolean invert) {
				this.invertSteering = invert;
				return this;
			}

			public Builder permanentBrake(boolean permanentBrake) {
				this.permanentBrake = permanentBrake;
				return this;
			}

			public Builder handbrakeAllowed(boolean allowed) {
				this.handbrakeAllowed = allowed;
				return this;
			}

			public Builder propulsionOverride(double override) {
				this.propulsionOverride = override;
				return this;
			}

			public Builder steeringOverride(double override) {
				this.steeringOverride = override;
				return this;
			}

			public Spec build() {
				return new Spec(part, localSet ? localX : x, localSet ? localY : y, localSet ? localZ : z, x, y, z, axisX, axisY, axisZ, upX,
					upY, upZ, size, stiffness, dampingRatio, travel, height, friction, maxForce, maxPower, maxSpeed, maxSteer, propulsion,
					steering, invertPropulsion, invertSteering, permanentBrake, handbrakeAllowed, propulsionOverride, steeringOverride);
			}
		}
	}
}
