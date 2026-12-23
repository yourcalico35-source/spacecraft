package com.spacecraft.ship.joint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.network.payload.ShipJointValuesPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.ClusterJoint;
import com.spacecraft.ship.dock.ClusterMass;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.GravityField;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.world.ShipPhysicsWorld;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Pas des articulations d'un niveau serveur (P9_DESIGN §5.4, §5.5), phase {@link #JOINTS_PHASE} de fin de tick du niveau,
 * <b>avant</b> la physique des vaisseaux ({@code spacecraft:ship_physics}). Pour chaque groupe ({@code ShipCluster}) qui porte
 * des articulations, dans l'ordre de l'arbre (parents d'abord) :
 * <ol>
 *   <li>articulation active : base tickée ce tick ({@link #noteTicked}), tous les membres inscrits au monde physique, pas en
 *       conflit, base fonctionnelle, en marche, non verrouillée et alimentée ; sinon immobile (« retenue ») ;</li>
 *   <li>commande ({@link JointDrive}) : vitesse ou cible, accélération bornée par l'effort sur l'inertie autour de l'axe de
 *       la sous-arborescence mobile, calage par la charge de la gravité, limites ;</li>
 *   <li>obstruction ({@link JointSweep}) : le pas est raccourci au premier contact, l'articulation s'arrête ;</li>
 *   <li>valeur écrite dans la block entity de la base (source unique) et dans le groupe, {@code T_i} recomposées.</li>
 * </ol>
 * Puis, si une articulation a bougé ou changé de vitesse :
 * <ul>
 *   <li>groupe dynamique non garé : <b>mouvement interne conservatif</b> (D2, {@link JointMomentum}) — centre de masse monde et
 *       vitesse du centre inchangés, vitesse angulaire du repère corrigée du moment cinétique interne (sauf
 *       {@link JointSettings#reactionTorque} faux) ; poses et vitesses des membres dérivées, vitesses internes gardées pour
 *       le {@code writeBack} de la physique ; groupe réveillé ;</li>
 *   <li>groupe statique ou garé : le repère reste fixe (ou, tête d'une base du monde, est posé par son articulation) ; poses
 *       des membres redérivées, vitesses = vitesses internes ; pose diffusée par le post-tick ; vaisseaux posés dessus
 *       réveillés.</li>
 * </ul>
 * Enfin les valeurs sont diffusées aux joueurs qui suivent un membre ({@link ShipJointValuesPayload} : à chaque tick de
 * mouvement, battement d'une seconde). Une instance par niveau. Thread du serveur.
 */
public final class JointService {
	/** Phase de fin de tick du niveau des articulations, avant la physique. */
	public static final Identifier JOINTS_PHASE = SpaceCraft.id("ship_joints");
	/** Battement de diffusion des valeurs d'une articulation immobile (ticks). */
	static final int HEARTBEAT_TICKS = 20;

	private static final Map<ServerLevel, JointService> SERVICES = new IdentityHashMap<>();

	private final ServerLevel level;
	/** Bases tickées au tick {@link #tickedTime}, par clé. */
	private final Map<JointKey, JointBaseBlockEntity> ticked = new HashMap<>();
	private long tickedTime = Long.MIN_VALUE;
	/** Groupes dont une articulation bougeait au tick précédent (arrêt : vitesses remises à zéro une fois). */
	private final Set<ShipCluster> wasMoving = Collections.newSetFromMap(new IdentityHashMap<>());

	/** Mesures (tests, journal). */
	public long lastStepNanos;
	public int lastActiveJoints;
	public int steps;

	private JointService(ServerLevel level) {
		this.level = level;
	}

	/** Phase et nettoyage ; à appeler une fois à l'initialisation du mod, après {@code ShipPhysicsWorld#initialize}. */
	public static void initialize() {
		ServerTickEvents.END_LEVEL_TICK.addPhaseOrdering(JOINTS_PHASE, ShipPhysicsWorld.PHYSICS_PHASE);
		ServerTickEvents.END_LEVEL_TICK.register(JOINTS_PHASE, level -> {
			JointService service = SERVICES.get(level);
			if (service != null) {
				service.tick();
			}
		});
		ServerLevelEvents.UNLOAD.register((server, level) -> SERVICES.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> SERVICES.clear());
	}

	public static JointService get(ServerLevel level) {
		return SERVICES.computeIfAbsent(level, JointService::new);
	}

	/** Une base a tické ce tick (tick de sa block entity, monde ou hôte du vaisseau) : elle peut bouger dans la phase. */
	public void noteTicked(JointBaseBlockEntity base, GridContext context) {
		long now = level.getGameTime();
		if (now != tickedTime) {
			ticked.clear();
			tickedTime = now;
		}
		UUID ship = context.ship().map(Entity::getUUID).orElse(null);
		ticked.put(new JointKey(ship, base.gridPos()), base);
	}

	/** Base tickée ce tick, ou null. */
	public @Nullable JointBaseBlockEntity tickedBase(JointKey key) {
		return tickedTime == level.getGameTime() ? ticked.get(key) : null;
	}

	/** Phase des articulations (voir la classe). Publique pour les GameTests qui enchaînent les étapes à la main. */
	public void tick() {
		long now = level.getGameTime();
		if (tickedTime != now || ticked.isEmpty()) {
			wasMoving.clear();
			return;
		}
		long start = System.nanoTime();
		Set<JointKey> handled = new HashSet<>();
		Set<JointKey> loops = new HashSet<>();
		int active = 0;
		Set<ShipCluster> moving = Collections.newSetFromMap(new IdentityHashMap<>());
		for (ShipCluster cluster : DockingService.get(level).clusters()) {
			if (cluster.hasJoints()) {
				active += stepCluster(cluster, now, handled, moving);
			}
			loops.addAll(cluster.conflictsOutsideTree());
		}
		wasMoving.clear();
		wasMoving.addAll(moving);
		// Bases tickées sans articulation active dans un groupe : immobiles. Arête en trop d'une boucle, ou articulation du monde
		// d'une tête qui n'est pas le repère (hors de l'arbre) : en conflit, comme une articulation bouclée de l'arbre ; sinon
		// lien retenu (partenaire absent).
		for (Map.Entry<JointKey, JointBaseBlockEntity> entry : ticked.entrySet()) {
			JointBaseBlockEntity base = entry.getValue();
			if (!handled.contains(entry.getKey()) && base.hasHead()) {
				base.setMotion(base.value(), 0.0);
				base.setStatus(loops.contains(entry.getKey()) ? JointBaseBlockEntity.Status.CONFLICT : JointBaseBlockEntity.Status.HELD);
			}
		}
		lastActiveJoints = active;
		lastStepNanos = System.nanoTime() - start;
		steps++;
	}

	// --- Pas d'un groupe -----------------------------------------------------------------------------------

	/** Pas des articulations d'un groupe ; renvoie le nombre d'articulations actives. */
	private int stepCluster(ShipCluster cluster, long now, Set<JointKey> handled, Set<ShipCluster> moving) {
		for (ClusterJoint joint : cluster.joints()) {
			handled.add(joint.key());
		}
		if (cluster.isHeld()) {
			for (ClusterJoint joint : cluster.joints()) {
				hold(joint, JointBaseBlockEntity.Status.HELD, now);
			}
			return 0;
		}
		ShipPhysicsWorld physics = ShipPhysicsWorld.get(level);
		boolean allRegistered = true;
		for (ShipEntity member : cluster.members()) {
			allRegistered &= physics.isRegistered(member) && !member.isRemoved();
		}
		ShipEntity frame = cluster.frame();
		boolean dynamic = cluster.isDynamic() && !frame.isParked();
		double dt = ShipPhysics.TICK_SECONDS;
		// État d'avant (conservation, groupe dynamique) : composite, inertie monde, moment cinétique interne.
		ClusterMass.Composite before = dynamic ? cluster.composite() : null;
		RigidBodyState group = dynamic ? cluster.groupState(before, new RigidBodyState()) : null;
		Matrix3d inertiaBefore = dynamic ? worldInertia(before, group.rotation) : null;
		Vector3d internalBefore = dynamic ? internalAngularMomentum(cluster, group.position) : null;
		boolean anyMoved = false;
		boolean rateChanged = false;
		boolean anyRate = false;
		int active = 0;
		for (ClusterJoint joint : cluster.joints()) {
			JointBaseBlockEntity base = tickedBase(joint.key());
			if (base == null) {
				// Base non tickée (chunk non « block ticking », vaisseau de la base non inscrit) : retenue, figée (P8 D6).
				rateChanged |= joint.rate() != 0.0;
				joint.set(joint.value(), 0.0, now);
				continue;
			}
			JointBaseBlockEntity.Status hold = holdStatus(cluster, joint, base, allRegistered);
			List<ShipEntity> movingSet = joint.child() == null ? cluster.members() : cluster.subtree(joint.child());
			LocalTransform parentWorld = parentWorld(cluster, joint);
			JointKinematicsLoad load = hold == null ? load(cluster, joint, movingSet, parentWorld) : null;
			double effort = base.maxEffort();
			double maxAccel = load == null || load.inertia() <= 0.0 ? Double.POSITIVE_INFINITY : effort / load.inertia();
			JointDrive.Step step = JointDrive.step(joint.value(), joint.rate(), base.command(joint.value()), maxAccel, load == null ? 0.0 : load.load(), effort,
				hold != null, dt);
			double value = step.value();
			double rate = step.rate();
			boolean blocked = false;
			if (value != joint.value()) {
				double allowed = JointSweep.sweep(level, cluster, joint, movingSet, parentWorld, joint.value(), value);
				if (allowed != value) {
					blocked = true;
					value = allowed;
					rate = 0.0;
				}
			}
			JointBaseBlockEntity.Status status;
			if (hold != null) {
				status = hold;
			} else if (blocked) {
				status = JointBaseBlockEntity.Status.BLOCKED;
			} else if (step.overloaded()) {
				status = JointBaseBlockEntity.Status.OVERLOADED;
			} else if (step.atLimit()) {
				status = JointBaseBlockEntity.Status.AT_LIMIT;
			} else {
				status = rate != 0.0 ? JointBaseBlockEntity.Status.MOVING : JointBaseBlockEntity.Status.IDLE;
			}
			if (hold == null) {
				active++;
			}
			base.setStatus(status);
			base.setMotion(value, rate);
			rateChanged |= rate != joint.rate();
			if (value != joint.value()) {
				anyMoved = true;
				joint.set(value, rate, now);
				cluster.recompose();
			} else {
				joint.set(value, rate, now);
			}
			anyRate |= rate != 0.0;
		}
		if (anyRate) {
			moving.add(cluster);
		}
		if (!anyMoved && !rateChanged && !(wasMoving.contains(cluster) && !anyRate)) {
			broadcastValues(cluster, now, false);
			return active;
		}
		if (dynamic) {
			applyDynamic(cluster, before, group, inertiaBefore, internalBefore, now, anyRate);
		} else {
			applyStatic(cluster, now, anyRate);
		}
		broadcastValues(cluster, now, anyMoved || rateChanged);
		return active;
	}

	/** Raison pour laquelle l'articulation est immobile ce tick, ou null si elle peut bouger. */
	private static JointBaseBlockEntity.@Nullable Status holdStatus(ShipCluster cluster, ClusterJoint joint, JointBaseBlockEntity base,
			boolean allRegistered) {
		if (joint.conflict()) {
			return JointBaseBlockEntity.Status.CONFLICT;
		}
		if (!allRegistered) {
			return JointBaseBlockEntity.Status.HELD;
		}
		if (!base.isFunctional()) {
			return JointBaseBlockEntity.Status.NOT_FUNCTIONAL;
		}
		if (!base.isEnabled()) {
			return JointBaseBlockEntity.Status.OFF;
		}
		if (base.isLocked()) {
			return JointBaseBlockEntity.Status.LOCKED;
		}
		if (!base.isPowered()) {
			return JointBaseBlockEntity.Status.UNPOWERED;
		}
		return null;
	}

	private void hold(ClusterJoint joint, JointBaseBlockEntity.Status status, long now) {
		JointBaseBlockEntity base = tickedBase(joint.key());
		joint.set(joint.value(), 0.0, now);
		if (base != null) {
			base.setMotion(base.value(), 0.0);
			base.setStatus(status);
		}
	}

	// --- Géométrie monde ---------------------------------------------------------------------------------------

	/** Repère local de blocs d'un vaisseau → monde, d'après sa pose ({@code monde(p) = x + R·(p − c)}). */
	static LocalTransform worldOf(ShipEntity ship) {
		ShipTransform pose = ship.getTransform();
		Vector3d translation = pose.rotation().transform(new Vector3d(pose.centerOfMass())).negate().add(pose.position());
		return new LocalTransform(pose.rotation(), translation);
	}

	/** Repère local du membre {@code member} → monde, d'après la pose du repère du groupe et {@code T_i}. */
	static LocalTransform memberWorld(ShipCluster cluster, ShipEntity member) {
		return worldOf(cluster.frame()).compose(cluster.transformOf(member));
	}

	/** Repère du parent de l'enfant de l'articulation → monde (identité pour une articulation du monde). */
	static LocalTransform parentWorld(ShipCluster cluster, ClusterJoint joint) {
		if (joint.child() == null) {
			return LocalTransform.IDENTITY;
		}
		ShipCluster.Parent parent = cluster.parentOf(joint.child());
		return parent == null ? LocalTransform.IDENTITY : memberWorld(cluster, parent.parent());
	}

	/** Axe de l'articulation dans le monde : point {@code O_w} et direction {@code a_w}. */
	static void axisWorld(ShipCluster cluster, ClusterJoint joint, Vector3d origin, Vector3d direction) {
		LocalTransform baseWorld = joint.base() == null ? LocalTransform.IDENTITY : memberWorld(cluster, joint.base());
		baseWorld.apply(joint.axis().origin(), origin);
		baseWorld.applyDirection(joint.axis().axis(), direction);
	}

	/** Charge et inertie autour de l'axe de la sous-arborescence mobile (sens de θ). */
	record JointKinematicsLoad(double inertia, double load) {
	}

	/**
	 * Inertie (ou masse, piston) de la sous-arborescence mobile autour de l'axe, et couple (ou force) de la gravité dans le
	 * sens de θ croissant : {@code τ_g = a_w · Σ (x_i − O_w) × m_i g(x_i)} (piston : {@code a_w · Σ m_i g}), opposé si la
	 * sous-arborescence mobile est du côté de la base.
	 */
	private JointKinematicsLoad load(ShipCluster cluster, ClusterJoint joint, List<ShipEntity> movingSet, LocalTransform parentWorld) {
		Vector3d origin = new Vector3d();
		Vector3d axis = new Vector3d();
		axisWorld(cluster, joint, origin, axis);
		double sign = joint.child() == null || joint.childIsHead() ? 1.0 : -1.0;
		boolean rotates = joint.axis().kind().rotates();
		double inertia = 0.0;
		double load = 0.0;
		Vector3d g = new Vector3d();
		Vector3d lever = new Vector3d();
		Matrix3d inertiaLocal = new Matrix3d();
		Matrix3d rotation = new Matrix3d();
		for (ShipEntity member : movingSet) {
			double mass = member.getMass();
			if (mass <= 0.0) {
				continue;
			}
			LocalTransform world = memberWorld(cluster, member);
			Vector3d center = world.apply(member.getCenterOfMass(), new Vector3d());
			if (ShipSettings.gravityEnabled) {
				GravityField.at(level, center.x, center.y, center.z, g).add(member.vehicleGravity().field());
			} else {
				g.zero();
			}
			if (rotates) {
				lever.set(center).sub(origin);
				double along = lever.dot(axis);
				double radial2 = Math.max(0.0, lever.lengthSquared() - along * along);
				world.rotationMatrix(rotation);
				member.getInertia(inertiaLocal);
				Vector3d axisLocal = rotation.transformTranspose(new Vector3d(axis));
				inertia += axisLocal.dot(inertiaLocal.transform(new Vector3d(axisLocal))) + mass * radial2;
				load += axis.dot(new Vector3d(lever).cross(new Vector3d(g).mul(mass)));
			} else {
				inertia += mass;
				load += mass * g.dot(axis);
			}
		}
		return new JointKinematicsLoad(inertia, sign * load);
	}

	/** Inertie du groupe autour de son centre de masse, axes monde. */
	private static Matrix3d worldInertia(ClusterMass.Composite composite, Quaterniond rotation) {
		Matrix3d r = rotation.get(new Matrix3d());
		return new Matrix3d(r).mul(composite.inertia()).mul(new Matrix3d(r).transpose());
	}

	/**
	 * Vitesses internes de chaque membre (monde ; relatives au mouvement rigide du repère) d'après les vitesses articulaires
	 * courantes du groupe : parcours de l'arbre, parents d'abord ({@code u_m = u_p + ω_p × (x_m − x_p) + v_j(x_m)},
	 * {@code ω_m = ω_p + ω_j}). Pour la tête-repère d'une articulation du monde, son mouvement propre par rapport au monde.
	 */
	private static Map<ShipEntity, Vector3d[]> internalMotion(ShipCluster cluster, @Nullable Vector3d[] frameMotion) {
		Map<ShipEntity, Vector3d[]> motion = new IdentityHashMap<>();
		Map<ShipEntity, Vector3d> centers = new IdentityHashMap<>();
		Vector3d origin = new Vector3d();
		Vector3d axis = new Vector3d();
		for (ShipEntity member : cluster.members()) {
			Vector3d center = memberWorld(cluster, member).apply(member.getCenterOfMass(), new Vector3d());
			centers.put(member, center);
			ShipCluster.Parent parent = cluster.parentOf(member);
			if (parent == null) {
				motion.put(member, frameMotion != null ? frameMotion : new Vector3d[] {new Vector3d(), new Vector3d()});
				continue;
			}
			Vector3d[] up = motion.get(parent.parent());
			Vector3d u = new Vector3d(up[1]).cross(new Vector3d(center).sub(centers.get(parent.parent()))).add(up[0]);
			Vector3d spin = new Vector3d(up[1]);
			ClusterJoint joint = parent.joint();
			if (joint != null && joint.rate() != 0.0) {
				axisWorld(cluster, joint, origin, axis);
				double rate = joint.childIsHead() ? joint.rate() : -joint.rate();
				if (joint.axis().kind().rotates()) {
					Vector3d omega = new Vector3d(axis).mul(rate);
					u.add(new Vector3d(omega).cross(new Vector3d(center).sub(origin)));
					spin.add(omega);
				} else {
					u.fma(rate, axis);
				}
			}
			motion.put(member, new Vector3d[] {u, spin});
		}
		return motion;
	}

	/**
	 * Mouvement interne du groupe aux vitesses articulaires courantes (formation d'un groupe dont une articulation bouge,
	 * {@code DockingService}) : vitesses internes par membre, quantité de mouvement {@code P_int} et moment cinétique
	 * {@code L_int} autour de {@code center}, écrits dans {@code momentum} et {@code angular}.
	 */
	public static Map<ShipEntity, Vector3d[]> internalState(ShipCluster cluster, Vector3d center, Vector3d momentum, Vector3d angular) {
		Map<ShipEntity, Vector3d[]> motion = internalMotion(cluster, null);
		List<JointMomentum.Member> members = momentumMembers(cluster, motion);
		JointMomentum.internalMomentum(members, momentum);
		JointMomentum.internalAngularMomentum(members, center, angular);
		return motion;
	}

	/** Moment cinétique interne {@code L_int} du groupe autour de {@code center} (vitesses articulaires courantes). */
	private static Vector3d internalAngularMomentum(ShipCluster cluster, Vector3d center) {
		return JointMomentum.internalAngularMomentum(momentumMembers(cluster, internalMotion(cluster, null)), center, new Vector3d());
	}

	private static List<JointMomentum.Member> momentumMembers(ShipCluster cluster, Map<ShipEntity, Vector3d[]> motion) {
		List<JointMomentum.Member> members = new ArrayList<>(cluster.size());
		Matrix3d rotation = new Matrix3d();
		Matrix3d local = new Matrix3d();
		for (ShipEntity member : cluster.members()) {
			LocalTransform world = memberWorld(cluster, member);
			world.rotationMatrix(rotation);
			member.getInertia(local);
			Matrix3d inertiaWorld = new Matrix3d(rotation).mul(local).mul(new Matrix3d(rotation).transpose());
			Vector3d[] m = motion.get(member);
			members.add(new JointMomentum.Member(member.getMass(), world.apply(member.getCenterOfMass(), new Vector3d()), inertiaWorld, m[0], m[1]));
		}
		return members;
	}

	// --- Application ----------------------------------------------------------------------------------------------

	/**
	 * Groupe dynamique : centre de masse monde et vitesse du centre gardés (le repère se décale de {@code −R·(C' − C)}),
	 * vitesse angulaire corrigée du moment cinétique interne, poses et vitesses des membres dérivées.
	 */
	private void applyDynamic(ShipCluster cluster, ClusterMass.Composite before, RigidBodyState group, Matrix3d inertiaBefore,
			Vector3d internalBefore, long now, boolean anyRate) {
		ClusterMass.Composite after = cluster.composite();
		// Les poses n'ont pas encore suivi T_i : les positions monde des membres se lisent par le centre de masse du groupe gardé.
		RigidBodyState state = new RigidBodyState();
		state.position.set(group.position);
		state.rotation.set(group.rotation);
		state.velocity.set(group.velocity);
		state.angularVelocity.set(group.angularVelocity);
		// Repère placé pour que le centre de masse du groupe reste en x_c avec la nouvelle composition (vitesses provisoires).
		cluster.setInternalMotion(now - 1, Map.of(), new Vector3d());
		cluster.deriveMembers(state, after);
		Map<ShipEntity, Vector3d[]> motion = internalMotion(cluster, null);
		List<JointMomentum.Member> members = momentumMembers(cluster, motion);
		Vector3d internalAfter = JointMomentum.internalAngularMomentum(members, state.position, new Vector3d());
		if (JointSettings.reactionTorque) {
			JointMomentum.angularVelocityAfter(inertiaBefore, group.angularVelocity, internalBefore, worldInertia(after, state.rotation), internalAfter,
				state.angularVelocity);
		}
		Vector3d momentum = JointMomentum.internalMomentum(members, new Vector3d());
		if (anyRate) {
			cluster.setInternalMotion(now, motion, momentum);
		} else {
			cluster.setInternalMotion(now - 1, Map.of(), new Vector3d());
		}
		cluster.deriveMembers(state, after);
		ShipEntity frame = cluster.frame();
		if (anyRate) {
			frame.wakeUp();
		}
		for (ShipEntity member : cluster.members()) {
			member.dock().markPoseChanged();
		}
	}

	/**
	 * Groupe statique ou garé : repère fixe (tête d'une articulation du monde : posée par elle), poses des membres
	 * redérivées, vitesses = mouvement interne ; vaisseaux au repos posés sur un membre réveillés.
	 */
	private void applyStatic(ShipCluster cluster, long now, boolean anyRate) {
		ShipEntity frame = cluster.frame();
		ClusterJoint worldJoint = cluster.worldJoint();
		Vector3d[] frameMotion = null;
		if (worldJoint != null) {
			LocalTransform world = worldJoint.headToBase(worldJoint.value());
			Vector3d position = world.apply(frame.getCenterOfMass(), new Vector3d());
			Vector3d velocity = new Vector3d();
			Vector3d spin = new Vector3d();
			if (worldJoint.rate() != 0.0) {
				Vector3d axis = new Vector3d(worldJoint.axis().axis());
				if (worldJoint.axis().kind().rotates()) {
					spin.set(axis).mul(worldJoint.rate());
					velocity.set(spin).cross(new Vector3d(position).sub(worldJoint.axis().origin()));
				} else {
					velocity.set(axis).mul(worldJoint.rate());
				}
			}
			frame.setDerivedPose(position, new Quaterniond(world.rotation()), velocity, spin);
			frameMotion = new Vector3d[] {velocity, spin};
		}
		Map<ShipEntity, Vector3d[]> motion = internalMotion(cluster, frameMotion);
		LocalTransform frameWorld = worldOf(frame);
		Vector3d frameCenter = frameWorld.apply(frame.getCenterOfMass(), new Vector3d());
		List<ShipEntity> moved = new ArrayList<>();
		for (ShipEntity member : cluster.members()) {
			Vector3d[] m = motion.get(member);
			if (member != frame) {
				// u_m part du mouvement du repère (tête d'une articulation du monde) : c'est la vitesse monde du membre.
				LocalTransform world = frameWorld.compose(cluster.transformOf(member));
				Vector3d position = world.apply(member.getCenterOfMass(), new Vector3d());
				member.setDerivedPose(position, new Quaterniond(world.rotation()), anyRate ? new Vector3d(m[0]) : new Vector3d(),
					anyRate ? new Vector3d(m[1]) : new Vector3d());
			} else if (worldJoint == null && frame.getVelocity().lengthSquared() > 0.0) {
				frame.setDerivedPose(frameCenter, new Quaterniond(frameWorld.rotation()), new Vector3d(), new Vector3d());
			}
			member.dock().markPoseChanged();
			moved.add(member);
		}
		// Un vaisseau posé sur un membre qui bouge ne doit pas rester suspendu (pendant du réveil par un vaisseau qui bouge).
		for (ShipEntity member : moved) {
			AABB bounds = member.getWorldBounds().inflate(1.0);
			ShipManager.wakeRestingTouching(level, bounds, cluster.members());
		}
	}

	// --- Clients --------------------------------------------------------------------------------------------

	/** Valeurs des articulations du groupe aux joueurs qui suivent un membre : à chaque mouvement, et en battement. */
	private void broadcastValues(ShipCluster cluster, long now, boolean changed) {
		List<ShipJointValuesPayload.Entry> entries = new ArrayList<>();
		for (ClusterJoint joint : cluster.joints()) {
			if (changed || joint.movedTick() == now || now - joint.sentTick() >= HEARTBEAT_TICKS) {
				entries.add(new ShipJointValuesPayload.Entry(joint.id(), joint.value(), (float) joint.rate()));
				joint.markSent(now);
			}
		}
		if (entries.isEmpty()) {
			return;
		}
		ShipJointValuesPayload payload = new ShipJointValuesPayload(now, entries);
		for (ServerPlayer player : trackers(cluster.members())) {
			if (ServerPlayNetworking.canSend(player, ShipJointValuesPayload.TYPE)) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	private static Collection<ServerPlayer> trackers(List<ShipEntity> ships) {
		Set<ServerPlayer> players = Collections.newSetFromMap(new IdentityHashMap<>());
		for (ShipEntity ship : ships) {
			if (!ship.isRemoved()) {
				players.addAll(PlayerLookup.tracking(ship));
			}
		}
		return players;
	}
}
