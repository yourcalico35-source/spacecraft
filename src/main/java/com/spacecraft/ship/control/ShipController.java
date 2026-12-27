package com.spacecraft.ship.control;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.ship.RemoteControlBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.GyroscopeBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasPool;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.PowerReport;
import com.spacecraft.remote.autopilot.AutopilotController;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.ship.physics.GravityField;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipForceProvider;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.wheel.WheelService;
import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2ByteMaps;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Commandes de vol d'un vaisseau (serveur) : propulseurs regroupés en 6 directions locales, amortisseurs inertiels
 * et gyroscopes (ARCHITECTURE §3.3). Enregistré une fois dans {@code ShipForces}.
 *
 * <p>Une fois par tick, on prépare : les groupes de propulseurs (cache recalculé quand les block entities du vaisseau
 * changent), leur poussée disponible (efficacité selon la densité de l'air × énergie), le couple des gyroscopes, la
 * consigne du pilote ramenée du repère de son siège au repère du vaisseau. À chaque sous-pas, on en déduit force et
 * couple ; la poussée est appliquée au centre de masse (aucun couple parasite, comme dans Space Engineers). Les
 * commandes résultantes deviennent la demande électrique des propulseurs et gyroscopes au tick suivant.
 *
 * <p>Énergie : facteur = satisfaction de la priorité {@link PowerPriority#THRUSTERS} au dernier bilan. Si la propulsion
 * ne demandait rien à ce bilan (vaisseau au repos), on vérifie seulement qu'il reste de l'énergie après les priorités
 * supérieures : sans aucune source, aucune poussée.
 *
 * <p>Propulseurs à hydrogène (P5) : leur poussée ne dépend ni de l'air ni de l'énergie, mais du carburant reçu. La
 * commande du tick précédent est débitée au tick courant dans la réserve de gaz du réseau de convoyeurs de chaque
 * propulseur, une seule extraction par réserve répartie au prorata ; sans gaz, la poussée est nulle.
 *
 * <p>Limite de puissance d'un propulseur ({@link ThrusterBlockEntity#powerLimit}) : elle réduit sa part de la poussée disponible de
 * son groupe et, dans la même proportion, sa commande. Celle-ci reste ainsi la fraction réelle de sa poussée maximale, dont
 * dépendent son électricité et son hydrogène.
 *
 * <p>Un vaisseau sans poste de pilotage n'a ni commandes ni amortisseurs ; de même pendant la croisière qui suit une
 * transition orbitale ({@link ShipControlState#coastUntil}).
 *
 * <p>Train d'atterrissage au contact du monde (fin du dernier tick simulé) : les amortisseurs ne compensent plus la
 * gravité, ils ne font qu'annuler la vitesse. Le train porte le poids, le vaisseau se pose et peut se garer
 * ({@code ShipEntity}, garage automatique) ; sans cela, des propulseurs tenant son poids le laisseraient flotter au
 * contact du sol sans jamais se garer ni s'endormir. Une commande « monter » le fait décoller normalement.
 */
public final class ShipController implements ShipForceProvider {
	/**
	 * Vitesse angulaire visée à pleine commande de rotation (rad/s, ≈ 57°/s) tant que les gyroscopes ne font que la suivre ; plus
	 * d'autorité la relève jusqu'à {@code ShipSettings#maxAngularSpeed} ({@link GyroController#turnRate}).
	 */
	public static final double PILOT_ANGULAR_SPEED = 1.0;
	/** En dessous de ces sollicitations, les propulseurs et gyroscopes sont considérés au repos (sommeil possible). */
	private static final double AWAKE_THRESHOLD = 1.0e-3;

	/** Calcul des forces de commande, commun au modèle de vol client (P8, lot E) ; vecteurs de travail du fil serveur. */
	private final FlightForces forces = new FlightForces();
	private final Vector3d gravityWorld = new Vector3d();

	@Override
	public void accumulate(ShipEntity ship, RigidBodyState state, Vector3d force, Vector3d torque, double dt) {
		if (ship.level().isClientSide()) {
			return;
		}
		ShipControlState control = ship.control();
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (host == null || !prepare(ship, host, control)) {
			return;
		}
		// Patins au sol : ceux du corps simulé, celui du repère pour un membre d'un groupe amarré (coques de tous les membres, P8 B5).
		// Roues au sol (WHEELS_DESIGN) : de même, elles portent le poids.
		Vector3d gravity = null;
		if (ShipSettings.gravityEnabled && !ship.dock().frame(ship).getCollisionBody().gearsTouching() && !control.wheelsTouching) {
			gravity = GravityField.at(ship.level(), state.position.x, state.position.y, state.position.z, gravityWorld)
				.add(ship.dock().frame(ship).vehicleGravity().pull());
		}
		// Pilote automatique (REMOTE_CONTROL_DESIGN, lot 5) : amortisseurs forcés, qui rejoignent sa consigne de vitesse.
		boolean autopilot = control.autopilotActive;
		double gyroUsage = forces.accumulate(control.moveCommand, control.targetOmega, control.maxThrust, control.maxTorque,
			control.dampeners() || autopilot, control.mass, control.inertia, state, gravity, control.freeYawAxis,
			autopilot ? control.autopilotVelocity : null, control.throttle, force, torque);
		recordCommands(ship, control, gyroUsage);
	}

	/**
	 * Réveil (ou départ d'un vaisseau garé) : seulement sur une entrée pilote non nulle et encore valide, ou tant que
	 * propulseurs et gyroscopes travaillent sur un vaisseau simulé ({@link ShipEntity.MotionState#ACTIVE} : amortisseurs
	 * qui freinent). Un pilote assis mais immobile ne suffit pas : un vaisseau arrêté ou garé peut s'endormir sous lui et
	 * repart dès qu'il donne une commande. La sollicitation mémorisée n'est pas prise en compte au repos (endormi, garé,
	 * ancré) : elle date d'avant l'arrêt de la simulation. Un pilote automatique engagé (REMOTE_CONTROL_DESIGN, lot 5) le garde
	 * éveillé.
	 */
	@Override
	public boolean keepsAwake(ShipEntity ship) {
		if (ship.level().isClientSide()) {
			return false;
		}
		ShipControlState control = ship.control();
		// Pilote automatique engagé : éveillé, sauf amarré (revue du lot 5, I-6 : il va se couper, le groupe décide).
		if (!control.inputAt(ship.level().getGameTime()).isZero() || (control.autopilotEngaged() && !AutopilotController.docked(ship))) {
			return true;
		}
		return ship.getMotionState() == ShipEntity.MotionState.ACTIVE
			&& (control.lastThrottle > AWAKE_THRESHOLD || control.lastGyroUsage > AWAKE_THRESHOLD);
	}

	/**
	 * Toute la poussée disponible ce tick, rapportée à la masse ({@code Σ poussée max / m}) : borne de l'accélération que
	 * les propulseurs peuvent donner (marge des collisions). Prépare le tick si besoin (même préparation que les forces).
	 */
	@Override
	public double maxLinearAcceleration(ShipEntity ship) {
		ShipControlState control = ship.control();
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (ship.level().isClientSide() || host == null || !prepare(ship, host, control) || control.mass <= 0.0) {
			return 0.0;
		}
		double total = 0.0;
		for (double thrust : control.maxThrust) {
			total += thrust;
		}
		return total / control.mass;
	}

	/**
	 * Borne de l'accélération angulaire des gyroscopes : couple maximal (par axe, donc √3 fois en norme) × norme de
	 * l'inverse du tenseur d'inertie (norme ligne, qui majore la norme spectrale d'une matrice symétrique).
	 */
	@Override
	public double maxAngularAcceleration(ShipEntity ship) {
		ShipControlState control = ship.control();
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (ship.level().isClientSide() || host == null || !prepare(ship, host, control) || control.maxTorque <= 0.0) {
			return 0.0;
		}
		Matrix3d inverse = ShipPhysics.invertInertia(control.inertia, new Matrix3d());
		double norm = Math.max(Math.abs(inverse.m00) + Math.abs(inverse.m10) + Math.abs(inverse.m20),
			Math.max(Math.abs(inverse.m01) + Math.abs(inverse.m11) + Math.abs(inverse.m21),
				Math.abs(inverse.m02) + Math.abs(inverse.m12) + Math.abs(inverse.m22)));
		return Math.sqrt(3.0) * control.maxTorque * norm;
	}

	/** Préparation du tick ; faux si le vaisseau n'a pas de commandes (aucun poste de pilotage). */
	private static boolean prepare(ShipEntity ship, ShipBlockEntityHost host, ShipControlState control) {
		long gameTime = ship.level().getGameTime();
		if (control.preparedTick == gameTime) {
			return control.active;
		}
		control.preparedTick = gameTime;
		// Sans poste, ou en croisière d'après transition orbitale (la vitesse conservée n'est pas freinée, P6b D5), ou membre
		// passif d'un groupe amarré (P8, lot B) : pas de commandes.
		control.active = ship.isFlightControlActive();
		if (!control.active) {
			control.lastThrottle = 0.0;
			control.lastGyroUsage = 0.0;
			control.wheelsTouching = false;
			control.freeYawAxis = -1;
			control.autopilotActive = false;
			return false;
		}
		refreshParts(host, control);

		PowerReport report = host.grid().power().lastReport();
		double power = powerFactor(report);
		control.powerFactor = power;
		Map<GasPool, Double> hydrogen = burnHydrogen(ship, host, control);
		control.maxTorque = capacities(ship, host, control, power, hydrogen, gameTime, control.maxThrust);
		// Masse et inertie du corps commandé (celles du groupe amarré au lot B, dans les axes de ce vaisseau).
		control.mass = ship.physicsMass();
		ship.physicsInertia(control.inertia);

		PilotInput input = control.inputAt(gameTime);
		ShapeOrientation orientation = controlOrientation(ship);
		FlightForces.commands(input, orientation, control.maxTorque, control.inertia, control.moveCommand, control.targetOmega);
		// Roues au sol à la fin du tick précédent (corps du repère pour un membre de groupe) : gravité portée, lacet libre sans commande.
		control.wheelsTouching = ship.dock().frame(ship).getCollisionBody().wheelsTouching();
		control.freeYawAxis = control.wheelsTouching && input.yaw() == 0.0F ? yawAxis(orientation) : -1;
		// Pilote automatique (REMOTE_CONTROL_DESIGN, lot 5) : ses consignes remplacent celles du pilote, aucun lacet libre ; il vole dans
		// le repère de sa commande, pas dans celui d'un poste occupé (revue du lot 5, I-2).
		if (AutopilotFlight.apply(ship, control, gameTime)) {
			control.freeYawAxis = -1;
		}
		return true;
	}

	/**
	 * Axe local (0, 1, 2) du lacet d'un poste d'orientation {@code orientation} : celui de son « haut » ({@link SeatFrame#rotation},
	 * quarts de tour) ; Y (1) pour un poste droit ou à l'envers, Z (2) pour un poste tourné vers le haut ou le bas (haut vers le nord
	 * ou le sud), X (0) pour un poste couché sur le flanc (haut vers l'est ou l'ouest).
	 */
	static int yawAxis(ShapeOrientation orientation) {
		return switch (orientation.up().getAxis()) {
			case X -> 0;
			case Y -> 1;
			case Z -> 2;
		};
	}

	/**
	 * Poussée disponible par direction ({@code maxThrust}, remplie) et couple maximal des gyroscopes (renvoyé). Sous leur seuil
	 * critique (P4), propulseurs et gyroscopes ne comptent pas, ni un propulseur réglé à 0 % ; à hydrogène, selon la
	 * fraction de carburant servie par réserve ({@code hydrogen}, notée sur chaque propulseur sauf si {@code gameTime} vaut
	 * {@link Long#MIN_VALUE}) ; sinon selon l'efficacité dans l'air et l'énergie ; toujours à la mesure de sa limite de puissance.
	 */
	private static double capacities(ShipEntity ship, ShipBlockEntityHost host, ShipControlState control, double power,
			Map<GasPool, Double> hydrogen, long gameTime, double[] maxThrust) {
		double density = AtmosphereModel.density(ship.level(), ship.getY());
		Arrays.fill(maxThrust, 0.0);
		double fuelServed = 0.0;
		int fuelled = 0;
		FuelLines lines = new FuelLines(ship, host);
		GasPool fuelPool = null;
		double fuel = 0.0;
		for (ThrusterBlockEntity thruster : control.thrusters) {
			double limit = thruster.powerLimit();
			if (!thruster.isWorking() || limit <= 0.0) {
				continue;
			}
			double limitedThrust = thruster.definition().maxThrustN() * limit;
			int push = thruster.nozzle().getOpposite().ordinal();
			if (thruster.thrusterType().usesHydrogen()) {
				GasPool pool = lines.poolOf(thruster);
				if (pool != fuelPool) {
					fuelPool = pool;
					fuel = pool == null ? 0.0 : hydrogen.getOrDefault(pool, 0.0);
				}
				if (gameTime != Long.MIN_VALUE) {
					thruster.setFuelSatisfaction(fuel, gameTime);
				}
				if (fuel > 0.0) {
					fuelServed += fuel;
					fuelled++;
				}
				maxThrust[push] += limitedThrust * fuel;
			} else {
				maxThrust[push] += limitedThrust * thruster.thrusterType().efficiency(density) * power;
			}
		}
		if (gameTime != Long.MIN_VALUE) {
			// Effets de poussée (THRUSTER_EFFECTS_DESIGN §3.1) : facteur de chaque famille, envoyé avec la pose du tick.
			double[] electric = ShipThrust.electricFactors(density, power);
			control.atmosphericFactor = electric[0];
			control.ionFactor = electric[1];
			control.hydrogenFactor = fuelled == 0 ? 0.0 : fuelServed / fuelled;
		}
		int gyroscopes = 0;
		for (GyroscopeBlockEntity gyroscope : control.gyroscopes) {
			if (gyroscope.isWorking()) {
				gyroscopes++;
			}
		}
		return gyroscopes * BlockDefinitions.GYROSCOPE.maxTorqueNm() * power;
	}

	/**
	 * Modèle de vol du vaisseau pour la prédiction du pilote (P8, lot E), après la physique du tick : les valeurs préparées pour
	 * ce tick si le contrôleur a travaillé, sinon (vaisseau endormi, garé, ancré : pas de physique) les mêmes calculées sans
	 * effet de bord (aucun hydrogène extrait, rien noté sur les propulseurs) : celles que le contrôleur trouverait au réveil,
	 * à commande nulle.
	 */
	public static FlightModel flightModel(ShipEntity ship) {
		ShipControlState control = ship.control();
		long gameTime = ship.level().getGameTime();
		double[] maxThrust = new double[6];
		double maxTorque;
		double mass;
		Matrix3d inertia = new Matrix3d();
		boolean active;
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (control.preparedTick == gameTime) {
			active = control.active;
			System.arraycopy(control.maxThrust, 0, maxThrust, 0, 6);
			maxTorque = control.maxTorque;
			mass = control.mass;
			inertia.set(control.inertia);
		} else {
			active = ship.isFlightControlActive();
			if (active && host != null) {
				refreshParts(host, control);
				double power = powerFactor(host.grid().power().lastReport());
				maxTorque = capacities(ship, host, control, power, availableHydrogen(ship, host, control), Long.MIN_VALUE, maxThrust);
			} else {
				maxTorque = 0.0;
			}
			mass = ship.physicsMass();
			ship.physicsInertia(inertia);
		}
		if (!active) {
			// Le contrôleur ne travaille pas : aucune force de commande (comme sans poste).
			Arrays.fill(maxThrust, 0.0);
			maxTorque = 0.0;
		}
		int flags = 0;
		if (active) {
			flags |= FlightModel.ACTIVE;
		}
		if (control.dampeners()) {
			flags |= FlightModel.DAMPENERS;
		}
		if (control.isCoasting(gameTime)) {
			flags |= FlightModel.COASTING;
		}
		if (ship.dock().frame(ship).getCollisionBody().gearsTouching()) {
			flags |= FlightModel.GEARS_TOUCHING;
		}
		if (ship.dock().isDocked()) {
			flags |= FlightModel.DOCKED;
		}
		if (ship.dock().frame(ship).getCollisionBody().wheelsTouching()) {
			flags |= FlightModel.WHEELS_TOUCHING;
		}
		double wheelPower = 0.0;
		int wheelVersion = 0;
		if (WheelService.hasWheels(ship)) {
			flags |= FlightModel.WHEELED;
			// Roues (WHEELS_DESIGN, lot R3) : énergie de leur propulsion et version du jeu, que le client prédit avec ShipWheelsPayload.
			wheelPower = WheelService.energy(ship);
			wheelVersion = ship.wheels().revision();
		}
		return new FlightModel(maxThrust, maxTorque, mass, inertia, ship.getCenterOfMass(), controlOrientation(ship), flags, wheelPower,
			wheelVersion);
	}

	/**
	 * Poussée (N, repère monde, dans {@code destWorld}) que la commande {@code input} demanderait aux seuls propulseurs de
	 * {@code ship}, comme s'il volait seul : arrachement d'une saisie par patin (P8_DESIGN §5.6, {@code GearBreakaway}). Même
	 * capacité que le contrôleur (seuil critique, air, énergie, hydrogène disponible) calculée sans effet de bord (aucun hydrogène
	 * extrait, rien noté sur les propulseurs), sans amortisseurs ni gravité ; le vaisseau peut être un membre passif de son groupe.
	 * Zéro côté client, sans hôte de block entities ou sans commande. Ni flammes ni consommation : écart assumé à Space Engineers.
	 */
	public static Vector3d struggleThrust(ShipEntity ship, PilotInput input, Vector3d destWorld) {
		destWorld.zero();
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (ship.level().isClientSide() || host == null || input.isZero()) {
			return destWorld;
		}
		ShipControlState control = ship.control();
		refreshParts(host, control);
		double[] maxThrust = new double[6];
		double power = powerFactor(host.grid().power().lastReport());
		capacities(ship, host, control, power, availableHydrogen(ship, host, control), Long.MIN_VALUE, maxThrust);
		Vector3d command = SeatFrame.moveToLocal(input, controlOrientation(ship), new Vector3d());
		Vector3d local = ThrustAllocator.allocate(command, maxThrust, false, 0.0, new Vector3d(), new Vector3d(), new double[6], new Vector3d());
		return ship.getTransform().rotation().transform(local, destWorld);
	}

	/**
	 * Réserve d'hydrogène des propulseurs d'un vaisseau, le temps d'un parcours. Un vaisseau amarré partage le réseau de tout ce qui lui
	 * est relié : ses propulseurs n'y prennent que le gaz public ou d'alliés de son propriétaire ({@code ConveyorNetwork#gasFor},
	 * docs/OWNERSHIP.md). Un seul propriétaire à bord, donc une seule réserve par réseau : demandée une fois par suite de
	 * propulseurs du même réseau.
	 */
	private static final class FuelLines {
		private final ShipEntity ship;
		private final ShipBlockEntityHost host;
		private @Nullable ConveyorNetwork network;
		private @Nullable GasPool pool;

		FuelLines(ShipEntity ship, ShipBlockEntityHost host) {
			this.ship = ship;
			this.host = host;
		}

		/** Réserve de ce propulseur, ou null s'il n'est relié à aucun réseau. */
		@Nullable GasPool poolOf(ThrusterBlockEntity thruster) {
			ConveyorNetwork reached = host.grid().conveyorNetwork(thruster.gridPos());
			if (reached == null) {
				return null;
			}
			if (reached != network) {
				network = reached;
				pool = reached.gasFor(ship.level(), ship.owner(), ship.ownerName());
			}
			return pool;
		}
	}

	/** Fraction d'hydrogène disponible par réserve, sans rien extraire : 1 s'il en reste, 0 sinon (commande nulle). */
	private static Map<GasPool, Double> availableHydrogen(ShipEntity ship, ShipBlockEntityHost host, ShipControlState control) {
		Map<GasPool, Double> served = new IdentityHashMap<>();
		FuelLines lines = new FuelLines(ship, host);
		GasPool known = null;
		for (ThrusterBlockEntity thruster : control.thrusters) {
			if (thruster.thrusterType().usesHydrogen() && thruster.isWorking()) {
				GasPool reached = lines.poolOf(thruster);
				if (reached != null && reached != known) {
					known = reached;
					served.computeIfAbsent(reached, pool -> pool.available(GasType.HYDROGEN) > 1.0e-6 ? 1.0 : 0.0);
				}
			}
		}
		return served;
	}

	/**
	 * Carburant des propulseurs à hydrogène : la commande du tick précédent ({@code command × débit}, débit à plein régime
	 * proportionnel à la poussée du bloc, {@link BlockDefinitions#hydrogenFlow}) est regroupée par réserve de gaz ({@link FuelLines})
	 * et extraite en une fois. Renvoie, par réserve, la fraction servie : reçu / demandé, ou, sans demande (vaisseau au repos), 1 s'il
	 * reste de l'hydrogène et 0 sinon.
	 */
	private static Map<GasPool, Double> burnHydrogen(ShipEntity ship, ShipBlockEntityHost host, ShipControlState control) {
		Map<GasPool, Double> wanted = new IdentityHashMap<>();
		FuelLines lines = new FuelLines(ship, host);
		for (ThrusterBlockEntity thruster : control.thrusters) {
			// Sous son seuil critique (P4), un propulseur ne brûle rien (il ne pousse pas non plus, voir prepare).
			if (thruster.thrusterType().usesHydrogen() && thruster.isWorking()) {
				GasPool reached = lines.poolOf(thruster);
				if (reached != null) {
					wanted.merge(reached, thruster.command() * BlockDefinitions.hydrogenFlow(thruster.definition()), Double::sum);
				}
			}
		}
		Map<GasPool, Double> served = new IdentityHashMap<>();
		for (Map.Entry<GasPool, Double> entry : wanted.entrySet()) {
			GasPool pool = entry.getKey();
			double want = entry.getValue();
			if (want > 1.0e-9) {
				served.put(pool, Math.min(1.0, pool.extract(GasType.HYDROGEN, want) / want));
			} else {
				served.put(pool, pool.available(GasType.HYDROGEN) > 1.0e-6 ? 1.0 : 0.0);
			}
		}
		return served;
	}

	/** Propulseurs et gyroscopes du vaisseau, relus quand ses block entities changent. */
	private static void refreshParts(ShipBlockEntityHost host, ShipControlState control) {
		host.ensureLoaded();
		if (control.blockEntitiesVersion == host.version()) {
			return;
		}
		control.blockEntitiesVersion = host.version();
		control.thrusters.clear();
		control.gyroscopes.clear();
		for (SEBlockEntity blockEntity : host.blockEntities()) {
			if (blockEntity instanceof ThrusterBlockEntity thruster) {
				control.thrusters.add(thruster);
			} else if (blockEntity instanceof GyroscopeBlockEntity gyroscope) {
				control.gyroscopes.add(gyroscope);
			}
		}
	}

	/**
	 * Repère des commandes : poste du pilote assis aux commandes, sinon commande à distance de la session en cours
	 * (REMOTE_CONTROL_DESIGN, lot 2), sinon commande du pilote automatique engagé (lot 5), sinon premier poste, sinon première
	 * commande à distance ({@link ShapeOrientation#NORTH_UP} sans aucun des deux). Une commande à distance donne son orientation
	 * d'empreinte entière ({@link RemoteControlBlock#frame}, roulis compris), jamais par {@link SeatFrame#orientation}.
	 */
	public static ShapeOrientation controlOrientation(ShipEntity ship) {
		ShipSeats seats = ship.seats();
		if (seats.controllerId() != -1) {
			BlockPos seat = seats.seatOf(seats.controllerId());
			return seat == null ? ShapeOrientation.NORTH_UP : SeatFrame.orientation(ship.getBlockState(seat));
		}
		BlockPos remote = seats.remotePos();
		if (remote != null) {
			return RemoteControlBlock.frame(ship.getBlockState(remote));
		}
		BlockPos autopilot = ship.control().autopilotPos();
		if (autopilot != null) {
			return RemoteControlBlock.frame(ship.getBlockState(autopilot));
		}
		BlockPos cockpit = seats.firstCockpit();
		if (cockpit != null) {
			return SeatFrame.orientation(ship.getBlockState(cockpit));
		}
		BlockPos control = seats.firstRemoteControl();
		return control == null ? ShapeOrientation.NORTH_UP : RemoteControlBlock.frame(ship.getBlockState(control));
	}

	/**
	 * Fraction de la poussée et du couple réellement disponible : satisfaction de la priorité propulsion, ou, si elle
	 * ne demandait rien, 1 s'il reste une source après les priorités supérieures et 0 sinon.
	 */
	public static double powerFactor(PowerReport report) {
		if (report.demand(PowerPriority.THRUSTERS) > 1.0e-9) {
			return report.satisfaction(PowerPriority.THRUSTERS);
		}
		double supply = report.renewableAvailable() + report.fuelAvailable() + report.batteryOutputAvailable();
		for (PowerPriority priority : PowerPriority.values()) {
			if (priority.ordinal() >= PowerPriority.THRUSTERS.ordinal()) {
				break;
			}
			supply -= report.demand(priority) * report.satisfaction(priority);
		}
		return supply > 1.0e-9 ? 1.0 : 0.0;
	}

	/** Commandes du sous-pas → demande électrique (datée) des propulseurs et gyroscopes, bilan pour le HUD. */
	private static void recordCommands(ShipEntity ship, ShipControlState control, double gyroUsage) {
		long gameTime = ship.level().getGameTime();
		double maxThrottle = 0.0;
		for (double value : control.throttle) {
			maxThrottle = Math.max(maxThrottle, value);
		}
		for (ThrusterBlockEntity thruster : control.thrusters) {
			thruster.setCommand(control.throttle[thruster.nozzle().getOpposite().ordinal()] * thruster.powerLimit(), gameTime);
		}
		for (GyroscopeBlockEntity gyroscope : control.gyroscopes) {
			gyroscope.setUsage(gyroUsage, gameTime);
		}
		control.lastThrottle = maxThrottle;
		control.lastGyroUsage = gyroUsage;
		// Effets de poussée : commande valable pour la pose de ce tick seulement (ShipControlState#thrustAt).
		control.throttleTick = gameTime;
	}

	/** Intervalle de recalcul des propulseurs muets (ticks, THRUSTER_EFFECTS_DESIGN §3.2), en plus de chaque changement de block entities. */
	public static final int MUTES_INTERVAL_TICKS = 10;

	/**
	 * Propulseurs muets et bridés (THRUSTER_EFFECTS_DESIGN §3.2), recalculés en post-tick tous les {@value #MUTES_INTERVAL_TICKS}
	 * ticks et au changement des block entities du vaisseau, seulement si le contrôleur a travaillé à ce tick (sinon l'ensemble
	 * précédent est gardé). Un propulseur est muet s'il est arrêté, non fonctionnel (sous son seuil critique) ou réglé à 0 %, ou
	 * si, à hydrogène, sa réserve ne lui a rien servi ce tick ; bridé si, sans être muet, sa limite de puissance est sous 100 %.
	 * Renvoie vrai si l'un des deux ensembles a changé (à envoyer aux joueurs qui suivent le vaisseau).
	 */
	public static boolean refreshThrusterMutes(ShipEntity ship, long gameTime) {
		ShipControlState control = ship.control();
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (host == null || control.preparedTick != gameTime || !control.active) {
			return false;
		}
		if (control.mutesVersion == host.version() && gameTime - control.mutesTick < MUTES_INTERVAL_TICKS && gameTime >= control.mutesTick) {
			return false;
		}
		control.mutesVersion = host.version();
		control.mutesTick = gameTime;
		long[] mutes = new long[control.thrusters.size()];
		int count = 0;
		Long2ByteMap limits = Long2ByteMaps.EMPTY_MAP;
		for (ThrusterBlockEntity thruster : control.thrusters) {
			if (flameMuted(thruster)) {
				if (count < MAX_MUTES) {
					mutes[count++] = thruster.gridPos().asLong();
				}
			} else if (thruster.powerLimitPct() < ThrusterBlockEntity.FULL_POWER_PCT && limits.size() < MAX_MUTES) {
				if (limits.isEmpty()) {
					limits = new Long2ByteOpenHashMap();
				}
				limits.put(thruster.gridPos().asLong(), (byte) thruster.powerLimitPct());
			}
		}
		long[] sorted = Arrays.copyOf(mutes, count);
		Arrays.sort(sorted);
		return control.setThrusterMutes(sorted, limits);
	}

	/**
	 * Propulseur muet (THRUSTER_EFFECTS_DESIGN §3.2) : arrêté, non fonctionnel (sous son seuil critique) ou réglé à 0 %, ou, à
	 * hydrogène, sans carburant servi à ce tick. Même prédicat pour la flamme dessinée (liste des muets envoyée aux clients) et
	 * pour les dégâts des flammes (THRUSTER_DAMAGE_DESIGN §3.1).
	 */
	public static boolean flameMuted(ThrusterBlockEntity thruster) {
		return !thruster.isWorking() || thruster.powerLimitPct() <= 0 || thruster.thrusterType().usesHydrogen() && thruster.fuelSatisfaction() <= 0.0;
	}

	/** Le prochain {@link #refreshThrusterMutes} recalcule l'ensemble, échu ou non (mesures des tests). */
	public static void forceThrusterMutesRefresh(ShipEntity ship) {
		ship.control().mutesVersion = -1;
	}

	/** Propulseurs muets envoyés au plus, et autant de bridés ({@code ShipThrusterMutesPayload}). */
	public static final int MAX_MUTES = 4096;
}
