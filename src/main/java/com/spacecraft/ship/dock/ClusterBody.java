package com.spacecraft.ship.dock;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.physics.GravityForce;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipForceProvider;
import com.spacecraft.ship.physics.ShipForces;
import com.spacecraft.ship.physics.ShipSimulation;
import com.spacecraft.ship.physics.world.SimBody;
import com.spacecraft.ship.wheel.WheelService;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Corps simulé d'un groupe amarré dynamique (P8_DESIGN §5.3, §5.4, D3) : un seul corps rigide, porté par le membre-repère
 * ({@code ShipEntity#physicsBody()} de ce dernier), de masse, d'inertie et de centre de masse cumulés (repère local du
 * repère). Créé pour le tick (masses lues à la création), état déduit du repère (centre de masse du groupe, vitesse de ce
 * point), puis {@link #writeBack()} dérive la pose et les vitesses de chaque membre ({@code ShipEntity#setDerivedPose}).
 *
 * <p>Forces : somme, sur les membres, des sources de forces appliquées à chacun avec sa propre vue d'état (position et
 * orientation du membre, vitesse du centre de masse du groupe et vitesse angulaire du groupe) ; appliquées au centre de
 * masse du groupe (aucun couple parasite, comme pour un vaisseau seul ; la gravité, naturelle ou artificielle, n'en donne pas). Seul le
 * membre de commande a des commandes actives (D4, {@code ShipDockState#isFlightControlActive}).
 *
 * <p>Collisions (B5, P8_DESIGN §4.1, §5.4) : {@link #collision()} est l'état de collision du membre-repère, déclaré en corps
 * à parties par {@link #configureCollision} : partie 0 = coque du repère (identité), puis une partie par autre membre
 * ({@code CollisionBody.Part#of}, transformation {@code T_i} = {@link ShipCluster#transformOf}). Contacts avec le monde et
 * les autres vaisseaux, patins (garage du groupe) et chocs portent ainsi sur toutes les coques ; aucune collision entre
 * membres. Chaque choc désigne le membre touché ({@code ShipImpact#owner}), point local à ce membre : les dégâts (P4)
 * l'atteignent dans son repère. L'appui, le contact des patins et le gel lus par le repère ({@code ShipEntity}) sont donc
 * ceux du groupe. Un vaisseau seul (groupe dissous, {@code SingleShipBody}) ou un obstacle d'îlot revient à sa seule coque
 * ({@code CollisionBody#bindShip}).
 */
public final class ClusterBody implements SimBody {
	private final ShipCluster cluster;
	private final ClusterMass.Composite composite;
	private final RigidBodyState state = new RigidBodyState();
	private final Matrix3d inverseInertia;
	private final double boundingRadius;
	private final RigidBodyState view = new RigidBodyState();

	ClusterBody(ShipCluster cluster) {
		this.cluster = cluster;
		this.composite = cluster.composite();
		cluster.groupState(composite, state);
		this.inverseInertia = composite.inverseInertia(new Matrix3d());
		this.boundingRadius = computeBoundingRadius(cluster, composite.centerOfMass());
		configureCollision(cluster, cluster.frame().getCollisionBody());
	}

	/**
	 * Déclare l'état de collision du groupe (B5) sur {@code collision} (celui du membre-repère) : partie 0 = coque du repère à
	 * l'identité, puis une partie par autre membre, sa propre coque (partagée : elle suit ses modifications) placée par
	 * {@code T_i} (repère local du membre → repère local du repère, en blocs). Rien n'est refait si les parties sont déjà
	 * celles-là (le corps du groupe est recréé à chaque tick) ; sinon les contacts précédents sont gardés (clés stables par
	 * partie, démarrage à chaud). Aussi pour le contact des patins d'un groupe garé ({@code ShipDockState#configureCollision}). Les
	 * roues de toutes les parties suivent ({@code WheelService#configure}).
	 */
	static void configureCollision(ShipCluster cluster, CollisionBody collision) {
		ShipEntity frame = cluster.frame();
		CollisionBody.Part own = collision.parts().getFirst();
		if (own.owner() != frame || own.hull().storage() != frame.getStorage()) {
			// Premier usage, ou stockage du repère remplacé : sa coque d'abord (revient à une partie).
			collision.bindShip(frame, frame.getStorage());
			own = collision.parts().getFirst();
		}
		if (!hasParts(cluster, collision)) {
			List<CollisionBody.Part> parts = new ArrayList<>(cluster.size());
			parts.add(own);
			Matrix3d rotation = new Matrix3d();
			for (ShipEntity member : cluster.members()) {
				if (member == frame) {
					continue;
				}
				LocalTransform transform = cluster.transformOf(member);
				parts.add(CollisionBody.Part.of(member, transform.rotationMatrix(rotation), transform.translation()));
			}
			collision.setParts(parts);
		}
		// Roues de toutes les parties (WHEELS_DESIGN, lot R2), après les parties et avant toute boîte balayée : seules celles du membre
		// de commande propulsent et braquent ; jeu refait quand une articulation déplace une partie.
		WheelService.configure(frame, collision);
	}

	/** Vrai si {@code collision} porte déjà exactement les parties du groupe (mêmes coques, mêmes transformations). */
	private static boolean hasParts(ShipCluster cluster, CollisionBody collision) {
		List<CollisionBody.Part> parts = collision.parts();
		if (parts.size() != cluster.size()) {
			return false;
		}
		Matrix3d rotation = new Matrix3d();
		int index = 1;
		for (ShipEntity member : cluster.members()) {
			if (member == cluster.frame()) {
				continue;
			}
			CollisionBody.Part part = parts.get(index++);
			CollisionBody memberBody = member.getCollisionBody();
			if (part.owner() != member || part.hull() != memberBody.shipHull() || memberBody.shipHull().storage() != member.getStorage()) {
				return false;
			}
			LocalTransform transform = cluster.transformOf(member);
			if (!part.translation().equals(transform.translation()) || !part.rotation().equals(transform.rotationMatrix(rotation), 0.0)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Échantillons de la coque propre d'un vaisseau (partie 0 de son état de collision), sans défaire les parties d'un groupe
	 * dont il est le repère (patins contre les autres vaisseaux, contrôle de recouvrement).
	 */
	public static HullSamples ownHull(ShipEntity ship) {
		CollisionBody collision = ship.getCollisionBody();
		if (collision.shipHull().storage() != ship.getStorage()) {
			collision.bindShip(ship, ship.getStorage());
		}
		return collision.shipHull().samples();
	}

	/**
	 * Plus grande distance du centre de masse du groupe à un coin des blocs d'un membre (repère du groupe), volumes balayés de ses
	 * roues compris.
	 */
	private static double computeBoundingRadius(ShipCluster cluster, Vector3dc center) {
		double radius = 0.0;
		Vector3d corner = new Vector3d();
		for (ShipEntity member : cluster.members()) {
			BoundingBox bounds = member.getStorage().bounds();
			if (bounds == null) {
				continue;
			}
			double minX = bounds.minX(), minY = bounds.minY(), minZ = bounds.minZ();
			double maxX = bounds.maxX() + 1, maxY = bounds.maxY() + 1, maxZ = bounds.maxZ() + 1;
			double[] wheels = WheelService.localBounds(member);
			if (wheels != null) {
				minX = Math.min(minX, wheels[0]);
				minY = Math.min(minY, wheels[1]);
				minZ = Math.min(minZ, wheels[2]);
				maxX = Math.max(maxX, wheels[3]);
				maxY = Math.max(maxY, wheels[4]);
				maxZ = Math.max(maxZ, wheels[5]);
			}
			LocalTransform transform = cluster.transformOf(member);
			for (int i = 0; i < 8; i++) {
				double x = (i & 1) == 0 ? minX : maxX;
				double y = (i & 2) == 0 ? minY : maxY;
				double z = (i & 4) == 0 ? minZ : maxZ;
				radius = Math.max(radius, transform.apply(x, y, z, corner).distance(center));
			}
		}
		return radius;
	}

	public ShipCluster cluster() {
		return cluster;
	}

	public ClusterMass.Composite composite() {
		return composite;
	}

	@Override
	public List<ShipEntity> members() {
		return cluster.members();
	}

	@Override
	public ShipEntity frame() {
		return cluster.frame();
	}

	@Override
	public RigidBodyState state() {
		return state;
	}

	@Override
	public double inverseMass() {
		return composite.inverseMass();
	}

	@Override
	public Matrix3dc inverseInertiaLocal() {
		return inverseInertia;
	}

	@Override
	public Vector3dc centerOfMassLocal() {
		return composite.centerOfMass();
	}

	@Override
	public double boundingRadius() {
		return boundingRadius;
	}

	@Override
	public CollisionBody collision() {
		return cluster.frame().getCollisionBody();
	}

	@Override
	public CollisionWorld collisionWorld() {
		return LevelCollisionWorld.forSimulation(cluster.frame().level());
	}

	/**
	 * Somme des forces des membres : chaque source reçoit le membre et sa vue d'état (position et orientation du membre,
	 * vitesse du centre de masse du groupe, vitesse angulaire du groupe) ; forces au centre de masse du groupe.
	 */
	@Override
	public void accumulateForces(Vector3d force, Vector3d torque, double h) {
		List<ShipForceProvider> providers = ShipForces.providers();
		for (ShipEntity member : cluster.members()) {
			memberView(member);
			for (ShipForceProvider provider : providers) {
				provider.accumulate(member, view, force, torque, h);
			}
		}
	}

	private void memberView(ShipEntity member) {
		ClusterMass.deriveMember(state, composite.centerOfMass(), member.getCenterOfMass(), cluster.transformOf(member), view);
		view.velocity.set(state.velocity);
	}

	/**
	 * Une source de forces d'un membre demande que le groupe reste éveillé. La gravité n'est consultée que pour le repère :
	 * l'appui du groupe est celui de son état de collision (celui du repère, qui porte les coques de tous les membres), les
	 * autres membres n'en ont pas.
	 */
	@Override
	public boolean keepsAwake() {
		if (ShipSimulation.anyKeepsAwake(cluster.frame())) {
			return true;
		}
		// Une articulation qui bouge (P9 [EXT]) : le groupe reste éveillé (un groupe garé n'est pas libéré pour autant).
		if (!cluster.frame().isParked() && cluster.jointsMoving(cluster.frame().level().getGameTime())) {
			return true;
		}
		for (ShipEntity member : cluster.members()) {
			if (member == cluster.frame()) {
				continue;
			}
			for (ShipForceProvider provider : ShipForces.providers()) {
				if (!(provider instanceof GravityForce) && provider.keepsAwake(member)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Somme, sur les sources, de la plus grande borne d'un membre (poussée du membre de commande rapportée à M, gravité). */
	@Override
	public double maxLinearAcceleration() {
		double total = 0.0;
		for (ShipForceProvider provider : ShipForces.providers()) {
			double max = 0.0;
			for (ShipEntity member : cluster.members()) {
				max = Math.max(max, provider.maxLinearAcceleration(member));
			}
			total += max;
		}
		return total;
	}

	@Override
	public double maxAngularAcceleration() {
		double total = 0.0;
		for (ShipForceProvider provider : ShipForces.providers()) {
			double max = 0.0;
			for (ShipEntity member : cluster.members()) {
				max = Math.max(max, provider.maxAngularAcceleration(member));
			}
			total += max;
		}
		return total;
	}

	/** Pose et vitesses de chaque membre (repère compris) dérivées de l'état simulé du groupe. */
	@Override
	public void writeBack() {
		cluster.deriveMembers(state, composite);
	}
}
