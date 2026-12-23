package com.spacecraft.ship.dock;

import com.spacecraft.ship.Occupancy;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.joint.JointKey;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.wheel.WheelService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Groupe amarré (P8_DESIGN §5.3, D3) : vaisseaux verrouillés entre eux (connecteurs, patins), simulés comme un seul corps
 * rigide ({@link ClusterBody}) porté par le membre-repère. Formé et dissous par {@link DockingService} en phase
 * d'amarrage ; ses membres le référencent par {@link ShipDockState}. Serveur, thread du serveur.
 *
 * <p>Modes ({@link ShipDockState.PhysicsMode}) : groupe dynamique (repère simulé avec le corps du groupe, autres membres
 * dérivés) ; groupe statique (un membre ancré ou relié au monde, D5) ou retenu (un lien attend un partenaire non chargé,
 * D6) : aucun membre simulé, poses figées.
 */
public final class ShipCluster {
	private static int nextId = 1;

	private final int id = nextId++;
	private final ShipEntity frame;
	/** Repère en premier, puis ordre de l'arbre couvrant. */
	private final List<ShipEntity> members;
	private final Map<ShipEntity, LocalTransform> transforms;
	private final boolean isStatic;
	private final boolean held;
	private final boolean worldLinked;
	/** Membre de commande (D4) : ses propulseurs et gyroscopes commandent le groupe ; null : aucun. */
	private @Nullable ShipEntity controlMember;
	/** Arbre couvrant (P9) : arête vers le parent de chaque membre (le repère n'en a pas). */
	private final Map<ShipEntity, Parent> tree;
	/** Articulations du groupe, dans l'ordre de l'arbre (parents d'abord) ; l'articulation du monde du repère en premier. */
	private final List<ClusterJoint> joints;
	/** Articulation dont la base est dans le monde et dont la tête est le repère (groupe statique), ou null. */
	private final @Nullable ClusterJoint worldJoint;
	/**
	 * Articulations en conflit hors de l'arbre couvrant (2026-12-02) : arête en trop d'une boucle qui est l'articulation
	 * elle-même, ou articulation du monde d'une tête qui n'est pas le repère (tête tenue aussi par un membre ancré ou une
	 * autre articulation du monde) ; absentes de {@link #joints}, immobiles, leur base affiche le conflit ({@code JointService}).
	 */
	private final Set<JointKey> conflictsOutsideTree;
	/** Vitesses internes des membres dues aux articulations (P9_DESIGN §5.4), valables au tick {@link #motionTick}. */
	private final Map<ShipEntity, Vector3d[]> internal = new IdentityHashMap<>();
	private final Vector3d internalMomentum = new Vector3d();
	private long motionTick = Long.MIN_VALUE;
	/**
	 * Quantité de mouvement interne appliquée à la dernière dérivation des membres ({@link #deriveMembers}) : la vitesse du
	 * repère porte alors son recul {@code −P_int/M}, que {@link #groupState} retire pour relire la vitesse du centre.
	 */
	private final Vector3d derivedMomentum = new Vector3d();
	/** Membres occupés relevés au tick {@link #occupancyTick} et à la version {@link #occupancyVersion} ({@link #anyOccupied}). */
	private @Nullable Set<ShipEntity> occupiedMembers;
	private long occupancyTick = Long.MIN_VALUE;
	private long occupancyVersion = -1L;
	private int occupancyEvaluations;
	/** Membres d'un véhicule à roues, relevés au tick {@link #vehicleTick} ({@link #isVehicle}). */
	private Set<ShipEntity> vehicles = Set.of();
	private long vehicleTick = Long.MIN_VALUE;

	/**
	 * Arête de l'arbre couvrant : parent du membre, transformation rigide membre → parent (lien rigide), ou articulation (la
	 * transformation dépend alors de sa valeur).
	 */
	public record Parent(ShipEntity parent, LocalTransform rigid, @Nullable ClusterJoint joint) {
		/** Transformation membre → parent courante. */
		public LocalTransform toParent() {
			return joint == null ? rigid : joint.childToParent(joint.value());
		}
	}

	ShipCluster(ShipEntity frame, List<ShipEntity> members, Map<ShipEntity, LocalTransform> transforms, boolean isStatic, boolean held,
			boolean worldLinked) {
		this(frame, members, transforms, isStatic, held, worldLinked, Map.of(), List.of(), null, Set.of());
	}

	ShipCluster(ShipEntity frame, List<ShipEntity> members, Map<ShipEntity, LocalTransform> transforms, boolean isStatic, boolean held,
			boolean worldLinked, Map<ShipEntity, Parent> tree, List<ClusterJoint> joints, @Nullable ClusterJoint worldJoint,
			Set<JointKey> conflictsOutsideTree) {
		this.frame = frame;
		this.members = List.copyOf(members);
		this.transforms = new IdentityHashMap<>(transforms);
		this.isStatic = isStatic;
		this.held = held;
		this.worldLinked = worldLinked;
		this.tree = new IdentityHashMap<>(tree);
		this.joints = List.copyOf(joints);
		this.worldJoint = worldJoint;
		this.conflictsOutsideTree = Set.copyOf(conflictsOutsideTree);
	}

	// --- Articulations (P9, lot 1) ---------------------------------------------------------------

	/** Articulations du groupe (ordre de l'arbre, parents d'abord). */
	public List<ClusterJoint> joints() {
		return joints;
	}

	/** Articulation dont la base est dans le monde et la tête est le repère, ou null. */
	public @Nullable ClusterJoint worldJoint() {
		return worldJoint;
	}

	public boolean hasJoints() {
		return !joints.isEmpty();
	}

	/**
	 * Articulations en conflit hors de l'arbre, absentes de {@link #joints()} : arête en trop d'une boucle, articulation du
	 * monde d'une tête qui n'est pas le repère.
	 */
	public Set<JointKey> conflictsOutsideTree() {
		return conflictsOutsideTree;
	}

	/** Arête vers le parent d'un membre (null pour le repère ou un non-membre). */
	public @Nullable Parent parentOf(ShipEntity member) {
		return tree.get(member);
	}

	/** Membres de la sous-arborescence de {@code root} (lui compris), dans l'ordre de l'arbre. */
	public List<ShipEntity> subtree(ShipEntity root) {
		List<ShipEntity> result = new ArrayList<>();
		for (ShipEntity member : members) {
			ShipEntity cursor = member;
			while (cursor != null) {
				if (cursor == root) {
					result.add(member);
					break;
				}
				Parent parent = tree.get(cursor);
				cursor = parent == null ? null : parent.parent();
			}
		}
		return result;
	}

	/**
	 * Recompose {@code T_i} de tous les membres le long de l'arbre avec les valeurs articulaires courantes (P9 [EXT]) : les
	 * coques des parties suivent au prochain corps ({@code ClusterBody#configureCollision} compare les transformations).
	 */
	public void recompose() {
		for (ShipEntity member : members) {
			Parent parent = tree.get(member);
			if (parent == null) {
				continue;
			}
			transforms.put(member, transformOf(parent.parent()).compose(parent.toParent()));
		}
	}

	/**
	 * Vitesses internes des membres (repère monde, relatives au mouvement rigide du repère) pour le tick {@code gameTime} :
	 * {@code u_i} (centre de masse du membre) et {@code ω_rel,i}, plus la quantité de mouvement interne totale
	 * {@code P_int}. Ajoutées aux vitesses dérivées des membres ({@link #deriveMembers}) pendant ce tick seulement.
	 */
	public void setInternalMotion(long gameTime, Map<ShipEntity, Vector3d[]> velocities, Vector3d momentum) {
		internal.clear();
		internal.putAll(velocities);
		internalMomentum.set(momentum);
		motionTick = gameTime;
	}

	/** Vitesses internes du tick {@code gameTime} ({@code [u, ω_rel]}), ou null. */
	public Vector3d @Nullable [] internalMotion(ShipEntity member, long gameTime) {
		return motionTick == gameTime ? internal.get(member) : null;
	}

	/** Quantité de mouvement interne {@code P_int} du tick, ou null si aucune articulation n'a bougé ce tick. */
	public @Nullable Vector3d internalMomentum(long gameTime) {
		return motionTick == gameTime ? internalMomentum : null;
	}

	/** Une articulation du groupe a bougé au tick {@code gameTime} (le groupe reste éveillé). */
	public boolean jointsMoving(long gameTime) {
		return motionTick == gameTime;
	}

	/** Identifiant d'exécution (journal, tests). */
	public int id() {
		return id;
	}

	public ShipEntity frame() {
		return frame;
	}

	public List<ShipEntity> members() {
		return members;
	}

	public int size() {
		return members.size();
	}

	public boolean contains(ShipEntity ship) {
		return transforms.containsKey(ship);
	}

	/** {@code T_i} : repère local du membre → repère local du membre-repère. */
	public LocalTransform transformOf(ShipEntity member) {
		LocalTransform transform = transforms.get(member);
		return transform != null ? transform : LocalTransform.IDENTITY;
	}

	/** Groupe statique : un membre ancré ou relié à une grille du monde, jamais simulé (D5). */
	public boolean isStatic() {
		return isStatic;
	}

	/** Groupe retenu : un lien attend un partenaire non chargé ; figé, non simulé (D6). */
	public boolean isHeld() {
		return held;
	}

	/** Relié à un connecteur du monde. */
	public boolean isWorldLinked() {
		return worldLinked;
	}

	/** Simulé comme un corps (ni statique, ni retenu). */
	public boolean isDynamic() {
		return !isStatic && !held;
	}

	public @Nullable ShipEntity controlMember() {
		return controlMember;
	}

	void setControlMember(@Nullable ShipEntity member) {
		this.controlMember = member;
	}

	/** Mode physique d'un membre. */
	public ShipDockState.PhysicsMode modeOf(ShipEntity member) {
		if (!isDynamic()) {
			return ShipDockState.PhysicsMode.FROZEN;
		}
		return member == frame ? ShipDockState.PhysicsMode.OWN : ShipDockState.PhysicsMode.FOLLOW;
	}

	/** Masse, centre de masse et inertie du groupe (repère du membre-repère), d'après les masses courantes des membres. */
	public ClusterMass.Composite composite() {
		List<ClusterMass.Member> list = new ArrayList<>(members.size());
		for (ShipEntity member : members) {
			list.add(new ClusterMass.Member(member.getMass(), new Vector3d(member.getCenterOfMass()), member.getInertia(new Matrix3d()),
				transformOf(member)));
		}
		return ClusterMass.compose(list);
	}

	/** Masse totale (kg). */
	public double totalMass() {
		double total = 0.0;
		for (ShipEntity member : members) {
			total += member.getMass();
		}
		return total;
	}

	/** Corps simulé du groupe pour ce tick (repère dynamique seulement). */
	public ClusterBody newBody() {
		return new ClusterBody(this);
	}

	/** État du groupe déduit de la pose et des vitesses du repère (centre de masse du groupe, vitesse de ce point). */
	public RigidBodyState groupState(ClusterMass.Composite composite, RigidBodyState dest) {
		ShipTransform pose = frame.getTransform();
		ClusterMass.centerWorld(pose.position(), pose.rotation(), frame.getCenterOfMass(), composite.centerOfMass(), dest.position);
		dest.rotation.set(pose.rotation());
		dest.angularVelocity.set(frame.getAngularVelocity());
		Vector3d lever = new Vector3d(dest.position).sub(pose.position());
		dest.velocity.set(frame.getAngularVelocity()).cross(lever).add(frame.getVelocity());
		// Articulations (P9) : la vitesse du repère porte son recul (−P_int/M) depuis la dernière dérivation ; v_c ne l'a pas.
		if (composite.mass() > 0.0 && derivedMomentum.lengthSquared() > 0.0) {
			dest.velocity.fma(1.0 / composite.mass(), derivedMomentum);
		}
		return dest;
	}

	/**
	 * Pose et vitesses de chaque membre dérivées de l'état du groupe ({@code ShipEntity#setDerivedPose}) ; un tick où une
	 * articulation bouge, chaque membre reçoit en plus sa vitesse interne (P9_DESIGN §5.4 : {@code v_i += u_i − P_int/M},
	 * {@code ω_i += ω_rel,i}) : un membre détaché part avec la vitesse de son point.
	 */
	public void deriveMembers(RigidBodyState group, ClusterMass.Composite composite) {
		RigidBodyState derived = new RigidBodyState();
		long gameTime = frame.level().getGameTime();
		Vector3d momentum = internalMomentum(gameTime);
		// Recul du repère reporté sur sa vitesse : groupState l'ajoute en retour pour relire v_c.
		derivedMomentum.set(momentum != null ? momentum : new Vector3d());
		for (ShipEntity member : members) {
			ClusterMass.deriveMember(group, composite.centerOfMass(), member.getCenterOfMass(), transformOf(member), derived);
			if (momentum != null) {
				Vector3d[] motion = internal.get(member);
				if (motion != null) {
					derived.velocity.add(motion[0]);
					derived.angularVelocity.add(motion[1]);
				}
				if (composite.mass() > 0.0) {
					derived.velocity.fma(-1.0 / composite.mass(), momentum);
				}
			}
			member.setDerivedPose(derived.position, derived.rotation, derived.velocity, derived.angularVelocity);
		}
	}

	/**
	 * Un membre (lui exclu, s'il est donné) est occupé : joueur assis ou attaché (tickets de chunks, §5.9). Chaque membre le demande à
	 * chaque tick : les membres occupés sont relevés une fois par tick et par version de l'occupation ({@link Occupancy}), et non une
	 * fois par membre (audit de sécurité du 2026-12-05, 5.M3 : M² parcours pour un groupe de M membres). Même réponse qu'un parcours.
	 */
	public boolean anyOccupied(@Nullable ShipEntity except) {
		long gameTime = frame.level().getGameTime();
		long version = Occupancy.version();
		if (occupiedMembers == null || occupancyTick != gameTime || occupancyVersion != version) {
			Set<ShipEntity> occupied = Collections.newSetFromMap(new IdentityHashMap<>());
			for (ShipEntity member : members) {
				// Assis, attaché, ou commandé à distance (REMOTE_CONTROL_DESIGN, lot 2).
				if (!member.isRemoved() && (member.seats().isOccupied() || ServerShipAttachments.hasAttached(member))) {
					occupied.add(member);
				}
			}
			occupiedMembers = occupied;
			occupancyTick = gameTime;
			occupancyVersion = version;
			occupancyEvaluations++;
		}
		int count = occupiedMembers.size();
		return (except != null && occupiedMembers.contains(except) ? count - 1 : count) > 0;
	}

	/**
	 * Le membre fait partie d'un véhicule : lui, ou un membre qui lui est relié par des articulations seulement, porte une roue. Un amarrage
	 * (connecteur, train, fusion en cours) ne compte pas : un rover arrimé ne fait pas du vaisseau un véhicule. Un relevé par tick.
	 */
	public boolean isVehicle(ShipEntity member) {
		long gameTime = frame.level().getGameTime();
		if (vehicleTick != gameTime) {
			vehicleTick = gameTime;
			vehicles = findVehicles();
		}
		return vehicles.contains(member);
	}

	private Set<ShipEntity> findVehicles() {
		// Premier membre de chaque construction articulée ; parents d'abord dans la liste des membres.
		Map<ShipEntity, ShipEntity> roots = new IdentityHashMap<>();
		Set<ShipEntity> wheeled = Collections.newSetFromMap(new IdentityHashMap<>());
		for (ShipEntity member : members) {
			Parent parent = parentOf(member);
			ShipEntity root = parent == null || parent.joint() == null ? member : roots.getOrDefault(parent.parent(), member);
			roots.put(member, root);
			if (WheelService.carriesWheels(member)) {
				wheeled.add(root);
			}
		}
		if (wheeled.isEmpty()) {
			return Set.of();
		}
		Set<ShipEntity> found = Collections.newSetFromMap(new IdentityHashMap<>());
		for (ShipEntity member : members) {
			if (wheeled.contains(roots.get(member))) {
				found.add(member);
			}
		}
		return found;
	}

	/** Relevés des membres occupés faits par ce groupe (tests : un par tick sans changement). */
	public int occupancyEvaluations() {
		return occupancyEvaluations;
	}

	/** Même composition : mêmes membres, même repère, mêmes transformations, mêmes modes. */
	boolean sameStructure(ShipCluster other) {
		if (other.frame != frame || other.members.size() != members.size() || other.isStatic != isStatic || other.held != held
			|| other.worldLinked != worldLinked) {
			return false;
		}
		for (ShipEntity member : members) {
			LocalTransform mine = transforms.get(member);
			LocalTransform theirs = other.transforms.get(member);
			if (theirs == null || mine.maxDeviation(theirs, new Vector3d(), new Vector3d(1.0, 1.0, 1.0)) > 1.0e-9) {
				return false;
			}
		}
		// Articulations : mêmes clés, mêmes enfants, mêmes conflits (P9), mêmes conflits hors de l'arbre.
		if (other.joints.size() != joints.size() || (other.worldJoint == null) != (worldJoint == null)
			|| !other.conflictsOutsideTree.equals(conflictsOutsideTree)) {
			return false;
		}
		for (int i = 0; i < joints.size(); i++) {
			ClusterJoint mine = joints.get(i);
			ClusterJoint theirs = other.joints.get(i);
			if (!mine.key().equals(theirs.key()) || mine.child() != theirs.child() || mine.conflict() != theirs.conflict()
				|| mine.head() != theirs.head()) {
				return false;
			}
		}
		return true;
	}

	@Override
	public String toString() {
		return "groupe #" + id + " (repère " + frame.getId() + ", " + members.size() + " membre(s)" + (isStatic ? ", statique" : "")
			+ (held ? ", retenu" : "") + ")";
	}
}
