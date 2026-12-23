package com.spacecraft.ship.wheel;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.grid.power.PowerReport;
import com.spacecraft.network.payload.ShipWheelsPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.control.ShipControlState;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipForceProvider;
import com.spacecraft.ship.physics.ShipPhysics;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import org.joml.Matrix3dc;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Roues des vaisseaux côté serveur (WHEELS_DESIGN, lot R2) : relie les blocs de suspension à la physique des roues ({@link WheelSet},
 * résolu par le solveur de contacts). Enregistré dans {@code ShipForces} après {@code ShipController}.
 *
 * <ul>
 *   <li><b>Configuration</b> ({@link #configure}, à chaque création du corps simulé : {@code SingleShipBody},
 *       {@code ClusterBody#configureCollision}, avant la boîte balayée) : une spécification par roue physique de chaque partie du
 *       corps, réglages ramenés dans leurs bornes ({@code WheelParams#sanitized}) ; jeu gardé tant que les parties, la révision des
 *       roues de chaque partie ({@link ShipWheels}) et le membre de commande ne changent pas, sinon reposé
 *       ({@code CollisionBody#setWheels}). Dans un groupe, seules les roues du membre de commande propulsent et braquent ; toutes
 *       portent. Une roue arrêtée ({@code enabled} faux) garde suspension et freins.</li>
 *   <li><b>Commandes du tick</b> ({@link #prepare}, une fois par tick, avant le premier sous-pas : appelé par les bornes
 *       d'accélération que lit le début de tick du solveur) : entrée du pilote du membre de commande ramenée au repère du corps,
 *       braquage global, frein (Espace), amortisseurs, frein à main, facteur d'énergie ({@link ShipController#powerFactor}, priorité
 *       propulsion), puis {@link WheelDrive#apply}.</li>
 *   <li><b>Après la physique</b> ({@link #afterPhysics}) : demande d'énergie de chaque roue pour le tick suivant (puissance moyenne
 *       du tick écoulé, comme la commande d'un propulseur), mesures et état rapportés à la block entity.</li>
 *   <li><b>Braquage global</b> ({@link #advanceSteer}) : avancé au pré-tick, même endormi ou garé.</li>
 * </ul>
 * Un vaisseau sans roue ne voit rien changer : pas de jeu, aucune force, bornes nulles (règle d'or de WHEELS_DESIGN).
 */
public final class WheelService implements ShipForceProvider {
	/** Commande « monter » (Espace) au-delà de laquelle les roues freinent. */
	private static final float BRAKE_INPUT = 0.0F;

	@Override
	public void accumulate(ShipEntity ship, RigidBodyState state, Vector3d force, Vector3d torque, double dt) {
		// Les roues sont des contraintes du solveur de contacts, pas des forces : seulement les commandes du tick (sans effet si déjà posées).
		prepare(ship);
	}

	/**
	 * Une roue forcée en propulsion (réglage {@code propulsion_override}, même sans pilote) fait rouler le véhicule : il reste éveillé,
	 * et un véhicule endormi se réveille dès qu'on la règle. Lu sur les roues du membre de commande, sans jeu configuré (vaisseau
	 * relu endormi).
	 */
	@Override
	public boolean keepsAwake(ShipEntity ship) {
		if (ship.level().isClientSide()) {
			return false;
		}
		ShipEntity frame = ship.dock().frame(ship);
		if (frame == ship && configurationChanged(ship)) {
			// Roues réglées, arrêtées, abîmées ou soudées depuis que le corps les a prises : il se réveille pour les reprendre
			// (hauteur de caisse, course…), même garé ; il se rendormira ou se regarera une fois posé.
			return true;
		}
		if (commander(frame) != ship) {
			return false;
		}
		ShipWheels wheels = ship.wheels();
		wheels.refresh(ship);
		boolean handbrake = ship.control().handbrake();
		for (int i = 0; i < wheels.blocks.size(); i++) {
			WheelSuspensionBlockEntity wheel = wheels.blocks.get(i);
			WheelParams params = wheel.params();
			// Une roue freinée (frein permanent, ou frein à main serré qu'elle accepte) ne propulse pas malgré son forçage.
			boolean braked = params.brake() || handbrake && params.handbrake();
			if (wheels.physical[i] && wheel.isWorking() && params.propulsion() && params.propulsionOverridePct() != 0 && !braked) {
				return energy(ship) > 0.0;
			}
		}
		return false;
	}

	/**
	 * Borne de l'accélération des roues motrices : {@code Σ F_max × énergie / m} (WHEELS_DESIGN, risque 8), pour la zone examinée
	 * par les collisions. Prépare les commandes du tick. Nulle sans roue.
	 */
	@Override
	public double maxLinearAcceleration(ShipEntity ship) {
		if (ship.level().isClientSide()) {
			return 0.0;
		}
		prepare(ship);
		ShipEntity frame = ship.dock().frame(ship);
		WheelSet wheels = frame.getCollisionBody().wheels();
		if (wheels == null) {
			return 0.0;
		}
		double force = 0.0;
		for (int i = 0; i < wheels.size(); i++) {
			WheelSet.Spec spec = wheels.spec(i);
			if (spec.propulsion()) {
				force += spec.maxForce();
			}
		}
		double mass = frame.physicsMass();
		return mass > 0.0 ? force * frame.wheels().energy / mass : 0.0;
	}

	/** Le vaisseau porte au moins une roue physique : un véhicule, attiré par les générateurs de gravité. Serveur. */
	public static boolean carriesWheels(ShipEntity ship) {
		ShipWheels wheels = ship.wheels();
		wheels.refresh(ship);
		return wheels.localBounds() != null;
	}

	// --- Configuration du corps --------------------------------------------------------------------------------

	/**
	 * Roues du corps de collision {@code collision} dont {@code frame} est le repère (parties déjà posées). Jeu gardé si rien n'a
	 * changé (même objet : démarrage à chaud conservé), sinon refait et reposé ; null sans roue physique. Sans effet côté client.
	 */
	public static void configure(ShipEntity frame, CollisionBody collision) {
		if (frame.level().isClientSide()) {
			return;
		}
		ShipWheels runtime = frame.wheels();
		List<CollisionBody.Part> parts = collision.parts();
		ShipEntity commander = commander(frame);
		// Mêmes roues (mêmes vaisseaux aux mêmes places, mêmes révisions, même membre de commande) : le jeu est gardé ; seules les
		// transformations des parties ont changé (articulation qui bouge) : il est déplacé, pas refait.
		boolean sameWheels = runtime.bodyCommander == commander && runtime.bodyParts.size() == parts.size();
		boolean sameParts = sameWheels;
		for (int k = 0; k < parts.size(); k++) {
			CollisionBody.Part part = parts.get(k);
			ShipEntity owner = part.owner();
			int revision = owner == null ? 0 : owner.wheels().refresh(owner);
			if (sameWheels) {
				CollisionBody.Part before = runtime.bodyParts.get(k);
				if (before.owner() != owner || runtime.bodyRevisions[k] != revision) {
					sameWheels = false;
				} else if (before != part) {
					sameParts = false;
				}
			}
		}
		if (!sameWheels) {
			int[] revisions = new int[parts.size()];
			for (int k = 0; k < parts.size(); k++) {
				ShipEntity owner = parts.get(k).owner();
				revisions[k] = owner == null ? 0 : owner.wheels().revision();
			}
			rebuild(frame, runtime, parts, revisions, commander);
			collision.setWheels(runtime.bodySet, runtime.carriedTouching);
			return;
		} else if (!sameParts) {
			relocate(runtime, parts, commander);
		}
		collision.setWheels(runtime.bodySet);
	}

	/**
	 * Parties déplacées (articulation d'un groupe qui bouge), mêmes roues : chaque roue reprend sa place dans le repère du corps
	 * ({@link WheelSet#relocate}) ; roues au sol, démarrage à chaud et version des roues gardés (pas de remise à zéro à chaque tick,
	 * pas de coupure de la prédiction). La gêne entre roues n'est recalculée qu'au jeu refait (avertissement seulement).
	 */
	private static void relocate(ShipWheels runtime, List<CollisionBody.Part> parts, ShipEntity commander) {
		WheelSet set = runtime.bodySet;
		runtime.bodyParts = List.copyOf(parts);
		if (set == null) {
			return;
		}
		List<WheelSet.Spec> moved = new ArrayList<>(set.size());
		for (int i = 0; i < set.size(); i++) {
			int k = set.spec(i).part();
			CollisionBody.Part part = parts.get(k);
			moved.add(spec(runtime.bodyBlocks[i], k, part.isIdentity() ? null : part.rotation(), part.translation(), part.owner() == commander));
		}
		set.relocate(moved);
	}

	/**
	 * Vaisseau qui n'est plus le repère du corps dont il gardait les roues (groupe dissous, autre repère) : ses références à ce corps
	 * (parties, block entities et roues des autres membres) sont lâchées ; le prochain corps simulé refait son jeu. Au pré-tick.
	 */
	static void releaseStaleBody(ShipEntity ship) {
		ShipWheels runtime = ship.wheels();
		if (runtime.bodyParts.size() <= 1) {
			return;
		}
		ShipCluster cluster = ship.dock().cluster();
		if (cluster != null && cluster.isDynamic() && cluster.frame() == ship) {
			return;
		}
		runtime.bodyParts = List.of();
		runtime.bodyRevisions = new int[0];
		runtime.bodyCommander = null;
		runtime.bodySet = null;
		runtime.bodyBlocks = new WheelSuspensionBlockEntity[0];
		runtime.bodyOwners = new ShipWheels[0];
		runtime.bodyOwnIndex = new int[0];
		runtime.bodyOverlap = new boolean[0];
		runtime.preparedSet = null;
	}

	/**
	 * Vrai si les roues d'une partie du corps dont {@code frame} est le repère ont changé depuis la dernière configuration (compteur
	 * de configuration de chaque partie). Faux tant que le corps n'a jamais été configuré (vaisseau relu endormi : il ne se réveille
	 * pas pour autant).
	 */
	private static boolean configurationChanged(ShipEntity frame) {
		ShipWheels runtime = frame.wheels();
		List<CollisionBody.Part> parts = runtime.bodyParts;
		for (int k = 0; k < parts.size(); k++) {
			ShipEntity owner = parts.get(k).owner();
			if (owner != null && !owner.isRemoved() && owner.wheels().refresh(owner) != runtime.bodyRevisions[k]) {
				return true;
			}
		}
		return false;
	}

	private static void rebuild(ShipEntity frame, ShipWheels runtime, List<CollisionBody.Part> parts, int[] revisions, ShipEntity commander) {
		List<WheelSet.Spec> specs = new ArrayList<>();
		List<WheelSuspensionBlockEntity> blocks = new ArrayList<>();
		List<ShipWheels> owners = new ArrayList<>();
		List<Integer> ownIndex = new ArrayList<>();
		int skipped = 0;
		for (int k = 0; k < parts.size(); k++) {
			CollisionBody.Part part = parts.get(k);
			ShipEntity owner = part.owner();
			if (owner == null) {
				continue;
			}
			ShipWheels own = owner.wheels();
			for (int i = 0; i < own.blocks.size(); i++) {
				if (!own.physical[i]) {
					continue;
				}
				if (specs.size() >= WheelSet.MAX_WHEELS) {
					skipped++;
					continue;
				}
				WheelSuspensionBlockEntity wheel = own.blocks.get(i);
				specs.add(spec(wheel, k, part.isIdentity() ? null : part.rotation(), part.translation(), owner == commander));
				blocks.add(wheel);
				owners.add(own);
				ownIndex.add(i);
			}
		}
		if (skipped > 0 && !runtime.overflowWarned) {
			runtime.overflowWarned = true;
			SpaceCraft.LOGGER.warn("Vaisseau {} : {} roue(s) au-delà de {} par corps ignorée(s)", frame.getId(), skipped, WheelSet.MAX_WHEELS);
		}
		int n = specs.size();
		WheelSet previous = runtime.bodySet;
		WheelSuspensionBlockEntity[] previousBlocks = runtime.bodyBlocks;
		runtime.bodyParts = List.copyOf(parts);
		runtime.bodyRevisions = revisions;
		runtime.bodyCommander = commander;
		runtime.bodySet = n == 0 ? null : new WheelSet(specs);
		// Mêmes roues (mêmes block entities) que l'ancien jeu : leur état est repris (roues au sol, démarrage à chaud).
		runtime.carriedTouching = false;
		if (previous != null && runtime.bodySet != null) {
			int[] from = new int[n];
			for (int i = 0; i < n; i++) {
				from[i] = -1;
				for (int j = 0; j < previousBlocks.length; j++) {
					if (previousBlocks[j] == blocks.get(i)) {
						from[i] = j;
						break;
					}
				}
			}
			runtime.carriedTouching = runtime.bodySet.carryOver(previous, from);
		}
		runtime.bodyBlocks = blocks.toArray(new WheelSuspensionBlockEntity[0]);
		runtime.bodyOwners = owners.toArray(new ShipWheels[0]);
		runtime.bodyOwnIndex = ownIndex.stream().mapToInt(Integer::intValue).toArray();
		runtime.bodyOverlap = new boolean[n];
		runtime.preparedSet = null;
		// Deux roues dont les volumes balayés se recoupent se gênent (avertissement seulement).
		double[][] boxes = new double[n][6];
		for (int i = 0; i < n; i++) {
			WheelGeometry.sweptBox(specs.get(i), boxes[i]);
		}
		for (int i = 0; i < n; i++) {
			for (int j = i + 1; j < n; j++) {
				if (WheelGeometry.overlaps(boxes[i], boxes[j])) {
					runtime.bodyOverlap[i] = true;
					runtime.bodyOverlap[j] = true;
				}
			}
			if (runtime.bodyOverlap[i]) {
				runtime.bodyBlocks[i].setReportedState(WheelSuspensionBlockEntity.WheelState.OBSTRUCTED);
			}
		}
	}

	/** Spécification d'une roue dans le repère de son vaisseau (partie 0, roue commandée) : bornes et gêne propres au vaisseau. */
	static WheelSet.Spec localSpec(WheelSuspensionBlockEntity wheel) {
		return spec(wheel, 0, null, null, true);
	}

	/**
	 * Spécification d'une roue de la partie {@code part} placée par {@code rotation} (null : identité) et {@code translation} dans
	 * le repère du corps. {@code driven} : roue du membre de commande (seule à propulser et braquer, WHEELS_DESIGN, décision sur les
	 * groupes). Une roue arrêtée ou sous son seuil critique ne propulse ni ne braque, mais porte et freine.
	 */
	static WheelSet.Spec spec(WheelSuspensionBlockEntity wheel, int part, @Nullable Matrix3dc rotation, @Nullable Vector3dc translation,
			boolean driven) {
		BlockPos pos = wheel.gridPos();
		// Même chemin que le client (ShipWheelsPayload) : le jeu de roues prédit est celui du serveur, valeur pour valeur.
		return WheelSpecs.of(wheel.size(), wheel.params(), pos.getX(), pos.getY(), pos.getZ(), wheel.mount(), wheel.isWorking(), part, rotation,
			translation, driven);
	}

	/**
	 * Membre de commande du corps dont {@code frame} est le repère : celui qui a les commandes dans un groupe dynamique (à défaut le
	 * repère), le vaisseau lui-même sinon.
	 */
	public static ShipEntity commander(ShipEntity frame) {
		ShipCluster cluster = frame.dock().cluster();
		if (cluster != null && cluster.isDynamic() && cluster.frame() == frame) {
			ShipEntity member = cluster.controlMember();
			return member != null && cluster.contains(member) ? member : frame;
		}
		return frame;
	}

	// --- Commandes du tick ---------------------------------------------------------------------------------------

	/**
	 * Commandes du tick des roues du corps de {@code ship} (repère de son groupe s'il en a un), une fois par tick et par jeu :
	 * entrée du membre de commande (nulle s'il n'a pas les commandes : sans poste, croisière, membre passif) ramenée du repère de son
	 * poste à celui du corps, braquage global, frein (Espace), amortisseurs, frein à main, énergie, vitesse du véhicule.
	 */
	public static void prepare(ShipEntity ship) {
		if (ship.level().isClientSide()) {
			return;
		}
		ShipEntity frame = ship.dock().frame(ship);
		WheelSet wheels = frame.getCollisionBody().wheels();
		if (wheels == null) {
			return;
		}
		ShipWheels runtime = frame.wheels();
		long gameTime = frame.level().getGameTime();
		if (runtime.preparedTick == gameTime && runtime.preparedSet == wheels) {
			return;
		}
		runtime.preparedTick = gameTime;
		runtime.preparedSet = wheels;
		ShipEntity commander = commander(frame);
		ShipControlState control = commander.control();
		PilotInput input = commander.isFlightControlActive() ? control.inputAt(gameTime) : PilotInput.ZERO;
		ShapeOrientation orientation = ShipController.controlOrientation(commander);
		Vector3d move = SeatFrame.moveToLocal(input, orientation, new Vector3d());
		// Avant et haut du poste dans le vaisseau : rotation · (0, 0, −1) = son nord, rotation · (0, 1, 0) = son haut.
		Quaterniond seat = SeatFrame.rotation(orientation, new Quaterniond());
		Vector3d forward = seat.transform(new Vector3d(0.0, 0.0, -1.0));
		Vector3d up = seat.transform(new Vector3d(0.0, 1.0, 0.0));
		if (commander != frame && frame.dock().cluster() != null) {
			Quaterniondc rotation = frame.dock().cluster().transformOf(commander).rotation();
			rotation.transform(move);
			rotation.transform(forward);
			rotation.transform(up);
		}
		double energy = energy(commander);
		runtime.energy = energy;
		WheelDrive.apply(wheels, new WheelDrive.Controls(move.x, move.y, move.z, control.steer(), input.up() > BRAKE_INPUT, control.dampeners(),
			control.handbrake(), energy, forward.x, forward.y, forward.z, up.x, up.y, up.z, frame.getVelocity().length()), centerOfMass(frame));
	}

	/** Centre de masse du corps dont {@code frame} est le repère (repère local du repère) : celui du groupe dynamique, sinon le sien. */
	private static Vector3dc centerOfMass(ShipEntity frame) {
		ShipCluster cluster = frame.dock().cluster();
		if (cluster != null && cluster.isDynamic() && cluster.frame() == frame) {
			return cluster.composite().centerOfMass();
		}
		return frame.getCenterOfMass();
	}

	/** Facteur d'énergie de la propulsion du vaisseau ({@link ShipController#powerFactor}, priorité propulsion) ; 0 sans hôte. */
	public static double energy(ShipEntity ship) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (host == null) {
			return 0.0;
		}
		PowerReport report = host.grid().power().lastReport();
		return ShipController.powerFactor(report);
	}

	/**
	 * Braquage global du vaisseau avancé d'un tick vers la consigne A/D de son pilote (WHEELS_DESIGN §2 : composante « droite » de
	 * l'entrée, 2,5/s vers la consigne, 4/s vers le centre ; retour au centre sans énergie). Au pré-tick, même endormi ou garé ;
	 * rien pour un vaisseau sans roue au centre.
	 */
	public static void advanceSteer(ShipEntity ship, long gameTime) {
		if (ship.level().isClientSide() || ship.isUnreadable()) {
			return;
		}
		ShipControlState control = ship.control();
		ShipWheels wheels = ship.wheels();
		wheels.refresh(ship);
		releaseStaleBody(ship);
		if (wheels.count() == 0 && control.steer() == 0.0) {
			return;
		}
		PilotInput input = ship.isFlightControlActive() ? control.inputAt(gameTime) : PilotInput.ZERO;
		// Plus de roue : le braquage revient au centre (comme le client, dont le modèle de vol n'a plus de roue ni d'énergie de roue).
		boolean powered = energy(ship) > 0.0 && wheels.count() > 0;
		control.setSteer(WheelDrive.steer(control.steer(), input.right(), powered, ShipPhysics.TICK_SECONDS));
	}

	// --- Frein à main ------------------------------------------------------------------------------------------------

	/**
	 * Bascule le frein à main du vaisseau (action de grille, entrée du pilote) et le réveille : garé sur ses roues, il revérifie au
	 * tick suivant ce qui le tient (relâché, il repart ; serré, il se garera dès qu'il sera quasi immobile).
	 */
	public static void toggleHandbrake(ShipEntity ship) {
		ShipControlState control = ship.control();
		control.setHandbrake(!control.handbrake());
		ship.wakeUp();
	}

	/** Message d'état du frein à main du vaisseau (barre d'action du pilote) : serré ou desserré. */
	public static net.minecraft.network.chat.Component handbrakeMessage(ShipEntity ship) {
		return net.minecraft.network.chat.Component.translatable(ship.control().handbrake() ? "message.spacecraft.wheel.handbrake_on"
			: "message.spacecraft.wheel.handbrake_off");
	}

	/** Frein à main du membre de commande du corps dont {@code frame} est le repère. */
	public static boolean handbrakeOn(ShipEntity frame) {
		return commander(frame).control().handbrake();
	}

	/** Le vaisseau (ou le corps de son groupe) a des roues : jeu configuré, ou blocs de suspension à bord. */
	public static boolean hasWheels(ShipEntity ship) {
		if (ship.level().isClientSide()) {
			return false;
		}
		ShipEntity frame = ship.dock().frame(ship);
		if (frame.getCollisionBody().wheels() != null) {
			return true;
		}
		ShipWheels wheels = frame.wheels();
		wheels.refresh(frame);
		return wheels.count() > 0;
	}

	// --- Après la physique --------------------------------------------------------------------------------------------

	/**
	 * Après un tick simulé du corps dont {@code frame} est le repère : chaque roue demande, pour le tick suivant, la puissance de sa
	 * propulsion sur le tick écoulé ({@code WheelSet#power}, moyenne des sous-pas) ramenée à pleine énergie ({@link #request}) ;
	 * mesures (vitesse, compression, braquage, contact, freinage, gêne) et état (gênée, sans énergie, au sol, en l'air) déposés sur sa
	 * block entity.
	 */
	public static void afterPhysics(ShipEntity frame) {
		if (frame.level().isClientSide()) {
			return;
		}
		ShipWheels runtime = frame.wheels();
		WheelSet wheels = frame.getCollisionBody().wheels();
		if (wheels == null || wheels != runtime.bodySet) {
			return;
		}
		long gameTime = frame.level().getGameTime();
		for (int i = 0; i < wheels.size(); i++) {
			WheelSuspensionBlockEntity wheel = runtime.bodyBlocks[i];
			if (wheel.isRemoved()) {
				continue;
			}
			WheelSet.Spec spec = wheels.spec(i);
			wheel.setPowerDemand(request(wheels.power(i), wheels.energy(), spec.maxPower()) / 1.0e6, gameTime);
			ShipWheels owner = runtime.bodyOwners[i];
			int own = runtime.bodyOwnIndex[i];
			boolean obstructed = runtime.bodyOverlap[i] || own < owner.obstructed.length && owner.obstructed[own];
			boolean touching = wheels.touching(i);
			WheelDrive.Mode mode = wheels.mode(i);
			boolean braking = touching && (mode == WheelDrive.Mode.BRAKE || mode == WheelDrive.Mode.DAMPENER_BRAKE);
			double compression = spec.travel() > 0.0 ? wheels.compression(i) / spec.travel() : 0.0;
			wheel.noteTelemetry(new WheelSuspensionBlockEntity.Telemetry(wheels.rollingSpeed(i), compression, Math.toDegrees(wheels.steerAngle(i)),
				touching, braking, obstructed), gameTime);
			WheelSuspensionBlockEntity.WheelState state;
			if (obstructed) {
				state = WheelSuspensionBlockEntity.WheelState.OBSTRUCTED;
			} else if (wheel.isWorking() && wheel.params().propulsion() && wheels.energy() <= 0.0) {
				state = WheelSuspensionBlockEntity.WheelState.NO_POWER;
			} else {
				state = touching ? WheelSuspensionBlockEntity.WheelState.GROUNDED : WheelSuspensionBlockEntity.WheelState.AIRBORNE;
			}
			wheel.setReportedState(state);
		}
	}

	/**
	 * Puissance à demander au réseau (W) pour une roue qui a fourni {@code power} au facteur d'énergie {@code energy} : celle qu'elle
	 * fournirait à pleine énergie, {@code power / energy}, au plus {@code maxPower}. La force motrice est déjà réduite par le facteur ;
	 * demander la puissance réduite ferait croire au réseau que la propulsion se contente de moins, et la satisfaction remonterait
	 * d'autant : le régime établi ({@code e = √(S/P)}) fournirait {@code √(S·P)} au lieu de la puissance {@code S} disponible. Comme un
	 * propulseur, qui demande sa commande et non sa poussée réduite.
	 */
	static double request(double power, double energy, double maxPower) {
		return energy > 0.0 && power > 0.0 ? Math.min(maxPower, power / energy) : 0.0;
	}

	// --- Diffusion aux clients (lot R3) ----------------------------------------------------------------------------------

	/** Intervalle minimal entre deux diffusions des roues d'un vaisseau (ticks) : au plus deux par seconde. */
	public static final int SYNC_INTERVAL_TICKS = 10;

	/**
	 * Roues du vaisseau telles que le client les attend ({@code ShipWheelsPayload}) : chaque bloc de suspension à bord, dans l'ordre du
	 * serveur, avec sa taille, sa face de montage, son palier (physique ou non), sa marche et ses réglages ; version = révision
	 * courante. Null côté client ou pour un vaisseau illisible.
	 */
	public static @Nullable ShipWheelsPayload payload(ShipEntity ship) {
		if (ship.level().isClientSide() || ship.isUnreadable()) {
			return null;
		}
		ShipWheels wheels = ship.wheels();
		wheels.refresh(ship);
		List<ShipWheelsPayload.Wheel> entries = new ArrayList<>(wheels.blocks.size());
		for (int i = 0; i < wheels.blocks.size(); i++) {
			WheelSuspensionBlockEntity wheel = wheels.blocks.get(i);
			entries.add(new ShipWheelsPayload.Wheel(wheel.gridPos().immutable(), wheel.size(), wheel.mount(), wheels.physical[i], wheel.isWorking(),
				wheel.params()));
		}
		return new ShipWheelsPayload(ship.getId(), wheels.revision(), entries);
	}

	/**
	 * Roues à diffuser ce tick aux joueurs qui suivent le vaisseau (post-tick) : la version a changé depuis la dernière diffusion
	 * et la précédente date d'au moins {@link #SYNC_INTERVAL_TICKS} ticks ; null sinon. Un vaisseau qui n'a jamais eu de roue ne
	 * diffuse jamais rien ; celui qui les a toutes perdues diffuse une liste vide.
	 */
	public static @Nullable ShipWheelsPayload syncPayload(ShipEntity ship, long gameTime) {
		if (ship.level().isClientSide() || ship.isUnreadable()) {
			return null;
		}
		ShipWheels wheels = ship.wheels();
		int revision = wheels.refresh(ship);
		boolean recent = wheels.sentTick != Long.MIN_VALUE && gameTime >= wheels.sentTick && gameTime - wheels.sentTick < SYNC_INTERVAL_TICKS;
		if (revision == wheels.sentRevision || recent) {
			return null;
		}
		wheels.sentRevision = revision;
		wheels.sentTick = gameTime;
		return payload(ship);
	}

	/** Roues à envoyer à un joueur qui commence à suivre le vaisseau, ou null s'il n'en a pas. */
	public static @Nullable ShipWheelsPayload trackingPayload(ShipEntity ship) {
		ShipWheelsPayload payload = payload(ship);
		return payload == null || payload.wheels().isEmpty() ? null : payload;
	}

	/**
	 * Union des volumes balayés des roues physiques d'un vaisseau, repère du vaisseau (bornes monde, rayon englobant, réveil quand on
	 * creuse sous lui), ou null : sans roue, côté client, ou block entities pas encore chargées.
	 */
	public static double @Nullable [] localBounds(ShipEntity ship) {
		if (ship.level().isClientSide()) {
			return null;
		}
		ShipWheels wheels = ship.wheels();
		wheels.refresh(ship);
		return wheels.localBounds();
	}

	/**
	 * Comme {@link #localBounds}, sans relire les roues : la dernière lecture (au moins une par tick, au pré-tick, et à chaque
	 * configuration du corps). Pour les accesseurs très sollicités (bornes monde : projectiles, recherches de vaisseaux, tourelles).
	 */
	public static double @Nullable [] cachedLocalBounds(ShipEntity ship) {
		return ship.level().isClientSide() ? null : ship.wheels().localBounds();
	}
}
