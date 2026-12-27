package com.spacecraft.ship.collision;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.wheel.WheelSet;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Corps soumis aux collisions : vue sur les données d'un vaisseau, ou d'un groupe amarré (état, masse, inertie, blocs) et
 * état persistant d'un tick à l'autre (contacts du sous-pas précédent pour le démarrage à chaud, appui, chocs).
 * Indépendant de {@code ShipEntity} pour être testé sur un monde synthétique.
 *
 * <p><b>Parties</b> (P8 lot A, §4.1) : les blocs du corps sont une liste de {@link Part}, chacune une coque de vaisseau
 * ({@link ShipHull}) placée dans le repère du corps par une transformation rigide {@code p_corps = R·p_part + t}. La partie 0
 * est le vaisseau lui-même (identité) ; un groupe amarré (lot B) ajoute ses autres membres. Tous les contacts (monde, autres
 * vaisseaux), les trains d'atterrissage et les chocs portent sur toutes les parties ; il n'y a aucune collision entre parties.
 *
 * <p>Usage par tick : {@link #setBody}, {@link ContactSolver#beginTick}, puis {@link ContactSolver#resolve} à
 * chaque sous-pas, puis {@link ContactSolver#endTick}. Non thread-safe (thread serveur).
 */
public final class CollisionBody {
	// --- Corps --------------------------------------------------------------------------------
	RigidBodyState state = new RigidBodyState();
	double inverseMass;
	final Matrix3d inverseInertiaLocal = new Matrix3d().zero();
	final Vector3d centerOfMass = new Vector3d();
	private final List<Part> parts = new ArrayList<>(1);
	/** Bornes des accélérations que les forces peuvent donner pendant le tick (m/s², rad/s²) : marge de la phase large. */
	double maxLinearAcceleration;
	double maxAngularAcceleration;

	// --- Pose du sous-pas (rafraîchie par refreshPose) ----------------------------------------
	final Matrix3d rotation = new Matrix3d();
	final Matrix3d inverseInertiaWorld = new Matrix3d();
	private final Matrix3d scratch = new Matrix3d();
	private final Matrix3d transposed = new Matrix3d();

	// --- Tick courant -------------------------------------------------------------------------
	@Nullable CollisionWorld world;
	CollisionWorld.Region region = CollisionWorld.Region.EMPTY;
	/** Boîtes du monde de la zone balayée du tick, quand elle est assez petite (lectures et élagage des sous-pas). */
	final WorldRegionCache regionCache = new WorldRegionCache();
	/** Points saillants du monde (arêtes convexes) près du vaisseau ce tick : x, y, z par point. */
	final DoubleArrayList worldFeatures = new DoubleArrayList();
	final LongArrayList featureKeys = new LongArrayList();
	final LongOpenHashSet featureSeen = new LongOpenHashSet();
	boolean frozen;

	// --- Contacts -----------------------------------------------------------------------------
	private List<Contact> pool = new ArrayList<>();
	private List<Contact> previousPool = new ArrayList<>();
	int contactCount;
	/** Contacts du sous-pas précédent par clé, pour le démarrage à chaud et la cohérence des faces. */
	final Long2ObjectOpenHashMap<Contact> previous = new Long2ObjectOpenHashMap<>();
	double previousStep;
	final ShapeCast cast = new ShapeCast();

	// --- Vitesses d'approche ---------------------------------------------------------------------
	/**
	 * Vitesses du corps au début du sous-pas, avant les forces du sous-pas et tout démarrage à chaud : figées au début du tick
	 * ({@link ContactSolver#beginTick}) puis à la fin de chaque résolution ({@link ContactSolver#resolve}, fin du sous-pas
	 * d'îlot). La vitesse d'approche d'un contact en est tirée, pour le relevé des chocs et, depuis le correctif des vitesses
	 * emballées (0.2.0), pour le rebond ({@link ContactSolver#restitutionBias}). Mesurée après les forces, un vaisseau posé qui
	 * pousse (propulseurs, gravité) « approcherait » à {@code a·h} à chaque sous-pas ; après le démarrage à chaud des contacts
	 * préparés avant lui, elle serait faussée aux sous-pas suivants d'un choc (jusqu'à cinq fois la vitesse réelle entre deux
	 * vaisseaux ; COLLISION_DAMAGE.md §2.1).
	 */
	final Vector3d approachVelocity = new Vector3d();
	final Vector3d approachAngularVelocity = new Vector3d();

	// --- Correction de position (« split impulse ») ----------------------------------------------
	/** Pseudo-vitesses du sous-pas : intégrées dans la pose seulement, jamais dans les vitesses. */
	final Vector3d pseudoVelocity = new Vector3d();
	final Vector3d pseudoAngularVelocity = new Vector3d();

	// --- Résultats ----------------------------------------------------------------------------
	/** Au moins un contact a porté (impulsion normale > 0) au dernier sous-pas simulé. */
	boolean supported;
	boolean gearsTouching;
	int lastContactCount;
	/** Plus grand nombre de contacts avec le monde d'un sous-pas depuis le début du tick ({@link ContactSolver#beginTick}). */
	int tickContactCount;
	/** Un contact avec un autre vaisseau a porté au dernier tick (îlot de plusieurs corps). */
	private boolean shipContact;
	final Long2ObjectOpenHashMap<ShipImpact> impacts = new Long2ObjectOpenHashMap<>();
	/**
	 * Impulsion normale reçue du monde pendant le tick par les points touchés en approche ce tick, tous sous-pas confondus
	 * (N·s ; les contacts de repos n'y entrent pas) : un choc dur se résout souvent sur deux sous-pas (contact spéculatif qui
	 * ralentit, puis restitution), que le relevé par point ne voit pas en entier (COLLISION_DAMAGE.md §1). Vidée avec les chocs.
	 */
	double worldImpulse;
	/** Même cumul par autre vaisseau heurté (UUID), posé par le solveur d'îlot. */
	final Map<UUID, double[]> shipImpulses = new HashMap<>();
	/** Impulsion (N·s) reçue pendant le tick de chaque autre vaisseau touché, appuis et frottement compris ({@link ShipPushes}). */
	final Map<UUID, Vector3d> pushes = new HashMap<>();

	// --- Roues (WHEELS_DESIGN, lot R0) ------------------------------------------------------------
	/** Roues du corps, ou null : un corps sans roue suit exactement le chemin d'avant (parités bit à bit). */
	@Nullable WheelSet wheels;
	/** Une roue touchait le monde au dernier sous-pas simulé. */
	boolean wheelsTouching;

	public CollisionBody() {
		parts.add(new Part(new ShipHull(new ShipBlockStorage()), null, IDENTITY, ZERO));
	}

	private static final Matrix3dc IDENTITY = new Matrix3d();
	private static final Vector3dc ZERO = new Vector3d();

	/** Données du corps pour le tick (copiées, sauf l'état, modifié en place par le solveur). */
	public void setBody(RigidBodyState state, double inverseMass, Matrix3dc inverseInertiaLocal, Vector3dc centerOfMass) {
		this.state = state;
		this.inverseMass = inverseMass;
		this.inverseInertiaLocal.set(inverseInertiaLocal);
		this.centerOfMass.set(centerOfMass);
	}

	/**
	 * Bornes des accélérations linéaire (m/s²) et angulaire (rad/s²) que les forces peuvent donner au corps pendant le
	 * tick qui commence (propulseurs, gyroscopes, gravité) : la zone examinée en début de tick doit couvrir tout le
	 * trajet possible, sinon un bloc atteint en cours de tick serait ignoré.
	 */
	public void setAccelerationBounds(double linear, double angular) {
		this.maxLinearAcceleration = Double.isFinite(linear) ? Math.max(0.0, linear) : 0.0;
		this.maxAngularAcceleration = Double.isFinite(angular) ? Math.max(0.0, angular) : 0.0;
	}

	/** Pose seule (état et centre de masse), pour une simple lecture comme le contact des trains d'atterrissage. */
	public void setPose(RigidBodyState state, Vector3dc centerOfMass) {
		this.state = state;
		this.centerOfMass.set(centerOfMass);
	}

	/**
	 * Blocs d'un corps d'une seule partie (vaisseau seul) ; un nouveau stockage remplace la coque. Un corps à plusieurs
	 * parties revient à une seule.
	 */
	public void setStorage(ShipBlockStorage storage) {
		Part own = parts.getFirst();
		if (parts.size() != 1 || own.hull.storage() != storage) {
			Part fresh = new Part(own.hull.storage() == storage ? own.hull : new ShipHull(storage), own.owner, IDENTITY, ZERO);
			parts.clear();
			parts.add(fresh);
			previous.clear();
		}
	}

	/**
	 * Corps d'un vaisseau seul : son stockage (partie 0, identité) et le vaisseau propriétaire (chocs, contacts entre
	 * vaisseaux). Appelé à chaque création du corps simulé du vaisseau ({@code SingleShipBody}).
	 */
	public void bindShip(ShipEntity ship, ShipBlockStorage storage) {
		setStorage(storage);
		Part own = parts.getFirst();
		if (own.owner != ship) {
			parts.set(0, new Part(own.hull, ship, IDENTITY, ZERO));
		}
	}

	/**
	 * Parties d'un corps composé (groupe amarré, lot B5) : la première doit être le membre-repère, à l'identité. Les
	 * contacts du sous-pas précédent sont gardés (clés stables par partie).
	 *
	 * @throws IllegalArgumentException si la liste est vide ou si la première partie n'est pas à l'identité
	 */
	public void setParts(List<Part> newParts) {
		if (newParts.isEmpty() || !newParts.getFirst().identity) {
			throw new IllegalArgumentException("la première partie d'un corps doit être le repère, à l'identité");
		}
		parts.clear();
		parts.addAll(newParts);
	}

	/** Parties du corps (la 0 est le repère). Vue non modifiable. */
	public List<Part> parts() {
		return Collections.unmodifiableList(parts);
	}

	int partCount() {
		return parts.size();
	}

	Part part(int index) {
		return parts.get(index);
	}

	/** Coque de la partie 0 (le vaisseau lui-même) : à partager avec un corps composé ({@link Part#of}). */
	public ShipHull shipHull() {
		return parts.getFirst().hull;
	}

	/**
	 * Ancienne API : la coque suit désormais toute seule les modifications du stockage (journal), cet appel ne fait plus
	 * rien d'utile et reste pour compatibilité. Les contacts du sous-pas précédent sont gardés (clés stables).
	 */
	public void invalidateHull() {
		// Coque incrémentale : le journal du stockage suffit (ShipHull#samples).
	}

	/** Échantillons de la partie 0 (le vaisseau lui-même). */
	public HullSamples hull() {
		return parts.getFirst().hull.samples();
	}

	/** Vrai si aucune partie n'a d'échantillon. */
	boolean hullEmpty() {
		for (Part part : parts) {
			if (!part.hull.samples().isEmpty()) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Boîte des blocs de toutes les parties dans le repère du corps : {@code minX, minY, minZ, maxX, maxY, maxZ} (bornes
	 * continues, faces comprises) ; faux si le corps n'a aucun bloc.
	 */
	boolean localBounds(double[] out) {
		boolean any = false;
		double[] corner = new double[3];
		for (Part part : parts) {
			BoundingBox bounds = part.hull.storage().bounds();
			if (bounds == null) {
				continue;
			}
			double x0 = bounds.minX(), y0 = bounds.minY(), z0 = bounds.minZ();
			double x1 = bounds.maxX() + 1, y1 = bounds.maxY() + 1, z1 = bounds.maxZ() + 1;
			if (part.identity) {
				any = extend(out, any, x0, y0, z0, x1, y1, z1);
				continue;
			}
			for (int c = 0; c < 8; c++) {
				part.toBody((c & 1) == 0 ? x0 : x1, (c & 2) == 0 ? y0 : y1, (c & 4) == 0 ? z0 : z1, corner);
				any = extend(out, any, corner[0], corner[1], corner[2], corner[0], corner[1], corner[2]);
			}
		}
		if (wheels != null && wheels.size() > 0) {
			// Volumes balayés des roues (jusqu'à 2,8 blocs sous le carter d'une 3×3) : zone examinée, îlots, rayon englobant.
			any = extend(out, any, wheels.bound(0), wheels.bound(1), wheels.bound(2), wheels.bound(3), wheels.bound(4), wheels.bound(5));
		}
		return any;
	}

	/**
	 * Boîte monde du corps à la pose {@code state} (centre de masse local {@code centerOfMass}) : boîte des blocs de toutes ses
	 * parties (volumes balayés des roues compris), balayée par son mouvement pendant {@code dt} (vitesse, plus la marge {@link WorldContactGenerator#tickSweep} des
	 * accélérations bornées et de la rotation), comme la zone examinée contre le monde. {@code dt = 0} : boîte immobile, sans
	 * marge. {@code out = minX, minY, minZ, maxX, maxY, maxZ} ; faux si le corps n'a aucun bloc. Ne modifie pas le corps.
	 */
	public boolean worldBox(RigidBodyState state, Vector3dc centerOfMass, double maxLinearAcceleration, double maxAngularAcceleration,
			double dt, double[] out) {
		double[] b = new double[6];
		if (!localBounds(b)) {
			return false;
		}
		Matrix3d r = state.rotation.get(new Matrix3d());
		double lx = (b[0] + b[3]) * 0.5 - centerOfMass.x();
		double ly = (b[1] + b[4]) * 0.5 - centerOfMass.y();
		double lz = (b[2] + b[5]) * 0.5 - centerOfMass.z();
		double cx = state.position.x + r.m00 * lx + r.m10 * ly + r.m20 * lz;
		double cy = state.position.y + r.m01 * lx + r.m11 * ly + r.m21 * lz;
		double cz = state.position.z + r.m02 * lx + r.m12 * ly + r.m22 * lz;
		double hx = (b[3] - b[0]) * 0.5;
		double hy = (b[4] - b[1]) * 0.5;
		double hz = (b[5] - b[2]) * 0.5;
		double ex = Math.abs(r.m00) * hx + Math.abs(r.m10) * hy + Math.abs(r.m20) * hz;
		double ey = Math.abs(r.m01) * hx + Math.abs(r.m11) * hy + Math.abs(r.m21) * hz;
		double ez = Math.abs(r.m02) * hx + Math.abs(r.m12) * hy + Math.abs(r.m22) * hz;
		double sweep = 0.0;
		double vx = 0.0, vy = 0.0, vz = 0.0;
		if (dt > 0.0) {
			double dx = Math.max(Math.abs(b[0] - centerOfMass.x()), Math.abs(b[3] - centerOfMass.x()));
			double dy = Math.max(Math.abs(b[1] - centerOfMass.y()), Math.abs(b[4] - centerOfMass.y()));
			double dz = Math.max(Math.abs(b[2] - centerOfMass.z()), Math.abs(b[5] - centerOfMass.z()));
			double radius = Math.sqrt(dx * dx + dy * dy + dz * dz);
			sweep = WorldContactGenerator.tickSweep(state.angularVelocity.length(), radius, maxLinearAcceleration, maxAngularAcceleration, dt);
			vx = state.velocity.x * dt;
			vy = state.velocity.y * dt;
			vz = state.velocity.z * dt;
		}
		out[0] = cx - ex + Math.min(0.0, vx) - sweep;
		out[1] = cy - ey + Math.min(0.0, vy) - sweep;
		out[2] = cz - ez + Math.min(0.0, vz) - sweep;
		out[3] = cx + ex + Math.max(0.0, vx) + sweep;
		out[4] = cy + ey + Math.max(0.0, vy) + sweep;
		out[5] = cz + ez + Math.max(0.0, vz) + sweep;
		return true;
	}

	private static boolean extend(double[] out, boolean any, double x0, double y0, double z0, double x1, double y1, double z1) {
		if (!any) {
			out[0] = x0;
			out[1] = y0;
			out[2] = z0;
			out[3] = x1;
			out[4] = y1;
			out[5] = z1;
			return true;
		}
		out[0] = Math.min(out[0], x0);
		out[1] = Math.min(out[1], y0);
		out[2] = Math.min(out[2], z0);
		out[3] = Math.max(out[3], x1);
		out[4] = Math.max(out[4], y1);
		out[5] = Math.max(out[5], z1);
		return true;
	}

	// --- Résultats publics ----------------------------------------------------------------------

	/** Le dernier tick a été gelé (monde indisponible dans la zone balayée). */
	public boolean isFrozen() {
		return frozen;
	}

	/** Le corps reposait sur le monde au dernier sous-pas simulé. */
	public boolean isSupported() {
		return supported;
	}

	/** Le patin d'au moins un train d'atterrissage touche un bloc du monde (fin du dernier tick simulé). */
	public boolean gearsTouching() {
		return gearsTouching;
	}

	/** Une roue touchait le monde au dernier sous-pas simulé (faux sans roue). */
	public boolean wheelsTouching() {
		return wheelsTouching;
	}

	/** Un contact avec un autre vaisseau a porté au dernier tick (drapeau {@code SHIP_CONTACT} de la pose). */
	public boolean hasShipContact() {
		return shipContact;
	}

	/** Posé par le monde physique à chaque étape ({@code ShipPhysicsWorld}). */
	public void setShipContact(boolean shipContact) {
		this.shipContact = shipContact;
	}

	/** Nombre de contacts du dernier sous-pas simulé. */
	public int lastContactCount() {
		return lastContactCount;
	}

	/** Contacts avec le monde pendant le dernier tick, à n'importe quel sous-pas (le dernier peut n'en avoir aucun). */
	public int tickContactCount() {
		return tickContactCount;
	}

	/**
	 * Chocs du tick écoulé (vidés par l'appel). Par obstacle (le monde, ou chaque autre vaisseau), l'impulsion totale du tick est
	 * répartie entre les points touchés au prorata de leur vitesse d'approche : le partage des contacts redondants d'une face
	 * par Gauss-Seidel dépend de l'ordre des contacts, pas la physique du choc (P8 lot A). L'impulsion totale est celle que
	 * l'obstacle a donnée pendant tout le tick aux points touchés ({@link #worldImpulse}, {@link #shipImpulses} : tous les
	 * sous-pas), au moins la somme des points relevés : un choc résolu sur plusieurs sous-pas compte en entier.
	 */
	public List<ShipImpact> drainImpacts() {
		if (impacts.isEmpty()) {
			resetTickImpulses();
			return List.of();
		}
		List<ShipImpact> list = new ArrayList<>(impacts.values());
		impacts.clear();
		Map<Optional<UUID>, double[]> totals = new HashMap<>();
		for (ShipImpact impact : list) {
			double[] total = totals.computeIfAbsent(Optional.ofNullable(impact.otherShip()), key -> new double[2]);
			total[0] += impact.impulse();
			total[1] += impact.approachSpeed();
		}
		for (Map.Entry<Optional<UUID>, double[]> entry : totals.entrySet()) {
			double received = entry.getKey().isEmpty() ? worldImpulse : shipImpulse(entry.getKey().get());
			entry.getValue()[0] = Math.max(entry.getValue()[0], received);
		}
		resetTickImpulses();
		List<ShipImpact> shared = new ArrayList<>(list.size());
		for (ShipImpact impact : list) {
			double[] total = totals.get(Optional.ofNullable(impact.otherShip()));
			double impulse = total[1] > 0.0 ? total[0] * impact.approachSpeed() / total[1] : impact.impulse();
			shared.add(new ShipImpact(impact.localPoint(), impact.worldPoint(), impact.normal(), impulse, impact.approachSpeed(), impact.owner(),
				impact.otherShip()));
		}
		return shared;
	}

	/** Fige les vitesses d'approche du sous-pas suivant ({@link #approachVelocity}) : début du tick, fin d'une résolution. */
	void snapshotApproach() {
		approachVelocity.set(state.velocity);
		approachAngularVelocity.set(state.angularVelocity);
	}

	/** Oublie l'appui et les contacts (corps déplacé, gelé ou mis hors simulation). */
	public void clearContacts() {
		supported = false;
		gearsTouching = false;
		lastContactCount = 0;
		tickContactCount = 0;
		previous.clear();
		impacts.clear();
		resetTickImpulses();
		wheelsTouching = false;
		if (wheels != null) {
			wheels.reset();
		}
	}

	private double shipImpulse(UUID other) {
		double[] total = shipImpulses.get(other);
		return total == null ? 0.0 : total[0];
	}

	/** Cumul de l'impulsion reçue d'un autre vaisseau pendant le tick (solveur d'îlot). */
	void addShipImpulse(@Nullable UUID other, double impulse) {
		if (other != null && impulse > 0.0) {
			shipImpulses.computeIfAbsent(other, key -> new double[1])[0] += impulse;
		}
	}

	/** Cumul de tout ce qu'un autre vaisseau donne à ce corps pendant le tick (solveur d'îlot, {@link ShipPushes}). */
	void addPush(UUID other, double x, double y, double z) {
		pushes.computeIfAbsent(other, key -> new Vector3d()).add(x, y, z);
	}

	private void resetTickImpulses() {
		worldImpulse = 0.0;
		if (!pushes.isEmpty()) {
			pushes.clear();
		}
		if (!shipImpulses.isEmpty()) {
			shipImpulses.clear();
		}
	}

	// --- Interne ------------------------------------------------------------------------------

	/** Matrice de rotation et inertie inverse monde ({@code R·I⁻¹·Rᵀ}) pour la pose courante. */
	public void refreshPose() {
		state.rotation.get(rotation);
		transposed.set(rotation).transpose();
		scratch.set(rotation).mul(inverseInertiaLocal);
		inverseInertiaWorld.set(scratch).mul(transposed);
	}

	/** Masse ou inertie finie : le corps réagit aux impulsions. */
	boolean isDynamic() {
		Matrix3dc m = inverseInertiaLocal;
		return inverseMass > 0.0 || !(m.m00() == 0 && m.m11() == 0 && m.m22() == 0 && m.m01() == 0 && m.m02() == 0 && m.m12() == 0);
	}

	/** Distance maximale entre le centre de masse et un coin de la boîte des blocs de toutes les parties (0 si vide). */
	double boundingRadius() {
		double[] bounds = new double[6];
		if (!localBounds(bounds)) {
			return 0.0;
		}
		double dx = Math.max(Math.abs(bounds[0] - centerOfMass.x), Math.abs(bounds[3] - centerOfMass.x));
		double dy = Math.max(Math.abs(bounds[1] - centerOfMass.y), Math.abs(bounds[4] - centerOfMass.y));
		double dz = Math.max(Math.abs(bounds[2] - centerOfMass.z), Math.abs(bounds[5] - centerOfMass.z));
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/** Point local (repère du corps) → monde, avec la rotation rafraîchie. */
	void toWorld(double lx, double ly, double lz, double[] out) {
		double x = lx - centerOfMass.x;
		double y = ly - centerOfMass.y;
		double z = lz - centerOfMass.z;
		Matrix3d r = rotation;
		out[0] = state.position.x + r.m00 * x + r.m10 * y + r.m20 * z;
		out[1] = state.position.y + r.m01 * x + r.m11 * y + r.m21 * z;
		out[2] = state.position.z + r.m02 * x + r.m12 * y + r.m22 * z;
	}

	/** Point monde → local (repère du corps). */
	void toLocal(double wx, double wy, double wz, double[] out) {
		double x = wx - state.position.x;
		double y = wy - state.position.y;
		double z = wz - state.position.z;
		Matrix3d r = rotation;
		out[0] = centerOfMass.x + r.m00 * x + r.m01 * y + r.m02 * z;
		out[1] = centerOfMass.y + r.m10 * x + r.m11 * y + r.m12 * z;
		out[2] = centerOfMass.z + r.m20 * x + r.m21 * y + r.m22 * z;
	}

	/** Direction monde → repère du corps. */
	void rotateToLocal(double x, double y, double z, double[] out) {
		Matrix3d r = rotation;
		out[0] = r.m00 * x + r.m01 * y + r.m02 * z;
		out[1] = r.m10 * x + r.m11 * y + r.m12 * z;
		out[2] = r.m20 * x + r.m21 * y + r.m22 * z;
	}

	/** Direction du repère du corps → monde. */
	void rotateToWorld(double x, double y, double z, double[] out) {
		Matrix3d r = rotation;
		out[0] = r.m00 * x + r.m10 * y + r.m20 * z;
		out[1] = r.m01 * x + r.m11 * y + r.m21 * z;
		out[2] = r.m02 * x + r.m12 * y + r.m22 * z;
	}

	/**
	 * AABB monde d'une boîte locale à la pose courante : {@code out = minX, minY, minZ, maxX, maxY, maxZ}.
	 */
	void worldAabb(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double[] out) {
		double[] center = new double[3];
		toWorld((minX + maxX) * 0.5, (minY + maxY) * 0.5, (minZ + maxZ) * 0.5, center);
		double hx = (maxX - minX) * 0.5;
		double hy = (maxY - minY) * 0.5;
		double hz = (maxZ - minZ) * 0.5;
		Matrix3d r = rotation;
		double ex = Math.abs(r.m00) * hx + Math.abs(r.m10) * hy + Math.abs(r.m20) * hz;
		double ey = Math.abs(r.m01) * hx + Math.abs(r.m11) * hy + Math.abs(r.m21) * hz;
		double ez = Math.abs(r.m02) * hx + Math.abs(r.m12) * hy + Math.abs(r.m22) * hz;
		out[0] = center[0] - ex;
		out[1] = center[1] - ey;
		out[2] = center[2] - ez;
		out[3] = center[0] + ex;
		out[4] = center[1] + ey;
		out[5] = center[2] + ez;
	}

	/** Contact suivant du sous-pas (recyclé). */
	Contact nextContact() {
		if (contactCount == pool.size()) {
			pool.add(new Contact());
		}
		Contact contact = pool.get(contactCount++);
		contact.rim = false;
		return contact;
	}

	Contact contact(int index) {
		return pool.get(index);
	}

	/**
	 * Plafond des contacts du sous-pas ({@code ShipSettings#islandMaxContacts}) : au-delà, on garde d'abord les pénétrations
	 * profondes ({@link #bin}), puis un ordre pseudo-aléatoire stable par clé (répartition spatiale des points gardés, sans
	 * préférence de côté, même sous-ensemble d'un sous-pas à l'autre).
	 */
	void capContacts(int cap) {
		if (contactCount <= cap || cap <= 0) {
			return;
		}
		contactCount = selectFirst(pool, contactCount, cap, CAP_SCRATCH.get(), c -> c.separation, c -> c.key);
	}

	static final double CAP_BIN = 0.05;
	/** Pénétration (blocs) au-delà de laquelle un contact est gardé en priorité par le plafond. */
	static final double CAP_DEEP = 0.02;
	/**
	 * Tampon des clés de tri du plafond, un par fil : en solo, le serveur intégré et la prédiction du pilote (fil du client,
	 * {@code PredictedFlight}) plafonnent leurs contacts en même temps ; un tampon partagé mêlait leurs clés (indices hors de la
	 * liste, ou contacts gardés au hasard).
	 */
	private static final ThreadLocal<long[][]> CAP_SCRATCH = ThreadLocal.withInitial(() -> new long[][] {new long[0]});

	/**
	 * Garde en tête de {@code list} les {@code cap} premiers de ses {@code count} éléments dans l'ordre (palier de séparation,
	 * mélange de la clé), par un tri de clés primitives (pas de comparateur) ; renvoie {@code cap}. Les éléments écartés
	 * restent dans la liste, au-delà du compte.
	 */
	static <T> int selectFirst(List<T> list, int count, int cap, long[][] scratch, java.util.function.ToDoubleFunction<T> separation,
			java.util.function.ToLongFunction<T> key) {
		if (count > 0xFFFF) {
			// Au-delà de 65 535 contacts (cas anormal), tri par comparateur.
			list.subList(0, count).sort(Comparator.<T>comparingLong(c -> bin(separation.applyAsDouble(c)))
				.thenComparingLong(c -> mix(key.applyAsLong(c))));
			return cap;
		}
		if (scratch[0].length < count) {
			scratch[0] = new long[Math.max(count, scratch[0].length * 2)];
		}
		long[] keys = scratch[0];
		for (int i = 0; i < count; i++) {
			T item = list.get(i);
			// Palier (16 bits, décalé pour rester positif) | mélange de la clé (32 bits) | indice (16 bits), bit de signe inversé :
			// le tri signé de Java suit alors l'ordre non signé (sinon les paliers ≥ 0x8000 passeraient avant les pénétrations).
			long bin = Math.clamp(bin(separation.applyAsDouble(item)) + 0x8000L, 0L, 0xFFFFL);
			keys[i] = (bin << 48 | (mix(key.applyAsLong(item)) >>> 32) << 16 | i) ^ Long.MIN_VALUE;
		}
		java.util.Arrays.sort(keys, 0, count);
		List<T> sorted = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			sorted.add(list.get((int) (keys[i] & 0xFFFF)));
		}
		for (int i = 0; i < count; i++) {
			list.set(i, sorted.get(i));
		}
		return cap;
	}

	/**
	 * Palier de priorité d'un contact : les pénétrations au-delà de {@link #CAP_DEEP} d'abord (par paliers de {@link #CAP_BIN}),
	 * puis tous les autres ensemble (au repos, spéculatifs) : à l'intérieur d'un palier, l'ordre de hachage fixe garde le même
	 * sous-ensemble d'un sous-pas à l'autre (démarrage à chaud conservé ; des paliers fins basculaient au repos et faisaient
	 * s'enfoncer une pile de grands vaisseaux).
	 */
	private static long bin(double separation) {
		return separation < -CAP_DEEP ? (long) Math.floor(separation / CAP_BIN) : 0L;
	}

	/** Mélange de bits (SplitMix64) : ordre stable mais sans structure spatiale. */
	static long mix(long key) {
		long z = key + 0x9E3779B97F4A7C15L;
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}

	/** Clé de contact d'un point de la partie {@code part} : la clé elle-même pour la partie 0, signe conservé. */
	static long partKey(long key, int part) {
		if (part == 0) {
			return key;
		}
		return ((key ^ mix(part)) & Long.MAX_VALUE) | (key & Long.MIN_VALUE);
	}

	/** Fin d'un sous-pas : ses contacts deviennent les « précédents » du suivant. */
	void finishSubstep(double step) {
		previous.clear();
		for (int i = 0; i < contactCount; i++) {
			Contact contact = pool.get(i);
			previous.put(contact.key, contact);
		}
		List<Contact> swap = previousPool;
		previousPool = pool;
		pool = swap;
		lastContactCount = contactCount;
		tickContactCount = Math.max(tickContactCount, contactCount);
		contactCount = 0;
		previousStep = step;
	}

	/**
	 * Enregistre un choc avec le monde : par point, la plus grande vitesse d'approche du tick (celle d'avant le choc) et la
	 * somme des impulsions ; le total par obstacle est repris de {@link #worldImpulse} et réparti à la lecture.
	 */
	void recordImpact(Contact contact) {
		ShipImpact existing = impacts.get(contact.key);
		if (existing == null || existing.approachSpeed() < contact.approach) {
			double impulse = contact.lambdaN + (existing == null ? 0.0 : existing.impulse());
			impacts.put(contact.key, new ShipImpact(new Vec3(contact.localX, contact.localY, contact.localZ),
				new Vec3(contact.px, contact.py, contact.pz), new Vec3(contact.nx, contact.ny, contact.nz), impulse, contact.approach,
				parts.get(contact.part).owner, null));
		} else if (contact.lambdaN > 0.0) {
			impacts.put(contact.key, new ShipImpact(existing.localPoint(), existing.worldPoint(), existing.normal(),
				existing.impulse() + contact.lambdaN, existing.approachSpeed(), existing.owner(), null));
		}
	}

	/**
	 * Enregistre un choc avec un autre vaisseau : point local à la partie touchée, normale tournée vers ce corps, clé déjà
	 * propre à la paire.
	 */
	void recordShipImpact(long key, int part, double localX, double localY, double localZ, double px, double py, double pz,
			double nx, double ny, double nz, double impulse, double approach, @Nullable UUID otherShip) {
		ShipImpact existing = impacts.get(key);
		if (existing == null || existing.approachSpeed() < approach) {
			double total = impulse + (existing == null ? 0.0 : existing.impulse());
			impacts.put(key, new ShipImpact(new Vec3(localX, localY, localZ), new Vec3(px, py, pz), new Vec3(nx, ny, nz), total,
				approach, parts.get(part).owner, otherShip));
		} else if (impulse > 0.0) {
			impacts.put(key, new ShipImpact(existing.localPoint(), existing.worldPoint(), existing.normal(), existing.impulse() + impulse,
				existing.approachSpeed(), existing.owner(), otherShip));
		}
	}

	// --- Roues : accès du paquet ship.wheel (WHEELS_DESIGN, lot R0) ---------------------------------

	/**
	 * Roues du corps (null : aucune). Les volumes balayés entrent dans les bornes du corps ({@link #localBounds}) ; les
	 * contacts de la jante, dans le relevé des chocs. À reposer quand les roues changent (spécifications immuables).
	 */
	public void setWheels(@Nullable WheelSet wheels) {
		setWheels(wheels, false);
	}

	/**
	 * Comme {@link #setWheels(WheelSet)} ; {@code keepTouching} : jeu refait avec les mêmes roues, dont l'état a été reporté
	 * ({@code WheelSet#carryOver}) : « une roue au sol » est gardé (sinon les amortisseurs compenseraient la gravité un tick).
	 */
	public void setWheels(@Nullable WheelSet wheels, boolean keepTouching) {
		if (this.wheels != wheels) {
			this.wheels = wheels;
			wheelsTouching = keepTouching && wheels != null && wheelsTouching;
			// Clés « jante » tirées de l'indice de la roue : un jeu refait (roues décalées) reprendrait le démarrage à chaud d'une autre.
			previous.values().removeIf(contact -> contact.rim);
		}
	}

	public @Nullable WheelSet wheels() {
		return wheels;
	}

	/** État du corps (modifié en place par les solveurs pendant le tick). */
	public RigidBodyState state() {
		return state;
	}

	/** Masse inverse (1/kg ; 0 : masse infinie). */
	public double inverseMass() {
		return inverseMass;
	}

	/** Centre de masse dans le repère du corps. */
	public Vector3dc centerOfMass() {
		return centerOfMass;
	}

	/** Rotation corps vers monde de la pose rafraîchie ({@link #refreshPose}) : {@code monde = x + R·(local − c)}. */
	public Matrix3dc rotation() {
		return rotation;
	}

	/** Inertie inverse monde ({@code R·I⁻¹·Rᵀ}) de la pose rafraîchie (1/(kg·m²)). */
	public Matrix3dc inverseInertiaWorld() {
		return inverseInertiaWorld;
	}

	/** Masse ou inertie finie : le corps réagit aux impulsions. */
	public boolean dynamic() {
		return isDynamic();
	}

	/** Durée du sous-pas précédent (s ; 0 avant le premier) : mise à l'échelle des démarrages à chaud. */
	public double previousStep() {
		return previousStep;
	}

	/**
	 * Rétablit la durée du sous-pas précédent (prédiction du pilote, WHEELS_DESIGN lot R3 : rejeu depuis l'état d'une entrée gardée,
	 * avec le démarrage à chaud des roues de ce moment-là, {@code WheelSet#restoreWarmStart}).
	 */
	public void restorePreviousStep(double step) {
		this.previousStep = Double.isFinite(step) && step >= 0.0 ? step : 0.0;
	}

	/**
	 * Monde des contacts du tick en cours (cache de la zone balayée s'il est actif), ou null si aucun bloc n'est à portée
	 * (zone vide, hors tick, corps gelé) : les roues sont alors en l'air.
	 */
	public @Nullable ShapeSource contactSource() {
		if (world == null || region != CollisionWorld.Region.BLOCKS) {
			return null;
		}
		return regionCache.active() ? regionCache : world;
	}

	/** Surface du bloc monde {@code (x, y, z)} pour les roues ; neutre hors tick. */
	public CollisionWorld.Surface surfaceAt(int x, int y, int z) {
		if (regionCache.active()) {
			return regionCache.surfaceAt(x, y, z);
		}
		return world != null ? world.surfaceAt(x, y, z) : CollisionWorld.Surface.NEUTRAL;
	}

	/**
	 * Ajoute au sous-pas un contact dur de la jante d'une roue (WHEELS_DESIGN §1 : butée, mur, roue enfoncée), après le
	 * plafond des contacts ({@code capContacts}) : résolu, corrigé et relevé comme choc exactement comme un contact de coque,
	 * point local au centre du bloc de suspension (la suspension encaisse, pas la coque). Clé hors de l'espace des échantillons
	 * et des points du monde ({@code WheelCast#rimKey}).
	 *
	 * @param part       partie qui porte la roue
	 * @param px         point de la jante (monde)
	 * @param nx         normale unitaire, du monde vers le corps
	 * @param separation écart signé le long de la suspension (négatif : jante enfoncée)
	 * @param localX     point local des chocs (centre du bloc de suspension, repère de la partie)
	 */
	public void addWheelContact(long key, int part, double px, double py, double pz, double nx, double ny, double nz, double separation,
			double localX, double localY, double localZ) {
		Contact contact = nextContact();
		contact.key = key;
		contact.rim = true;
		// Partie inconnue (roues et parties reconfigurées à des moments différents) : le choc va au repère.
		contact.part = part >= 0 && part < parts.size() ? part : 0;
		contact.face = net.minecraft.core.Direction.getApproximateNearest(nx, ny, nz);
		contact.px = px;
		contact.py = py;
		contact.pz = pz;
		contact.nx = nx;
		contact.ny = ny;
		contact.nz = nz;
		contact.separation = separation;
		contact.localX = localX;
		contact.localY = localY;
		contact.localZ = localZ;
	}

	/** Fin d'un sous-pas des roues : une roue qui porte suffit à l'appui (le corps peut s'endormir) ; roues au sol. */
	public void applyWheelResults(boolean supportedByWheels, boolean touching) {
		supported |= supportedByWheels;
		wheelsTouching = touching;
	}

	// --- Parties --------------------------------------------------------------------------------

	/**
	 * Partie d'un corps : la coque d'un vaisseau placée dans le repère du corps, {@code p_corps = R·p_part + t} (coordonnées
	 * locales de blocs). Immuable.
	 */
	public static final class Part {
		final ShipHull hull;
		final @Nullable ShipEntity owner;
		final Matrix3d rotation = new Matrix3d();
		final Matrix3d inverseRotation = new Matrix3d();
		final Vector3d translation = new Vector3d();
		final boolean identity;

		public Part(ShipHull hull, @Nullable ShipEntity owner, Matrix3dc rotation, Vector3dc translation) {
			this.hull = hull;
			this.owner = owner;
			this.rotation.set(rotation);
			this.inverseRotation.set(rotation).transpose();
			this.translation.set(translation);
			this.identity = translation.lengthSquared() == 0.0 && this.rotation.equals(new Matrix3d(), 0.0);
		}

		/**
		 * Partie formée par un vaisseau membre (lot B5) : sa propre coque (partagée : elle suit ses modifications), placée par
		 * {@code R} (rotation orthonormée) et {@code t} dans le repère du membre-repère.
		 */
		public static Part of(ShipEntity member, Matrix3dc rotation, Vector3dc translation) {
			CollisionBody own = member.getCollisionBody();
			own.bindShip(member, member.getStorage());
			return new Part(own.shipHull(), member, rotation, translation);
		}

		public ShipHull hull() {
			return hull;
		}

		public @Nullable ShipEntity owner() {
			return owner;
		}

		public Matrix3dc rotation() {
			return rotation;
		}

		public Vector3dc translation() {
			return translation;
		}

		public boolean isIdentity() {
			return identity;
		}

		/** Point de la partie → repère du corps. */
		void toBody(double x, double y, double z, double[] out) {
			Matrix3d r = rotation;
			out[0] = r.m00 * x + r.m10 * y + r.m20 * z + translation.x;
			out[1] = r.m01 * x + r.m11 * y + r.m21 * z + translation.y;
			out[2] = r.m02 * x + r.m12 * y + r.m22 * z + translation.z;
		}

		/** Point du repère du corps → partie. */
		void toPart(double x, double y, double z, double[] out) {
			double dx = x - translation.x;
			double dy = y - translation.y;
			double dz = z - translation.z;
			Matrix3d r = inverseRotation;
			out[0] = r.m00 * dx + r.m10 * dy + r.m20 * dz;
			out[1] = r.m01 * dx + r.m11 * dy + r.m21 * dz;
			out[2] = r.m02 * dx + r.m12 * dy + r.m22 * dz;
		}

		/** Direction de la partie → repère du corps. */
		void dirToBody(double x, double y, double z, double[] out) {
			Matrix3d r = rotation;
			out[0] = r.m00 * x + r.m10 * y + r.m20 * z;
			out[1] = r.m01 * x + r.m11 * y + r.m21 * z;
			out[2] = r.m02 * x + r.m12 * y + r.m22 * z;
		}

		/** Direction du repère du corps → partie. */
		void dirToPart(double x, double y, double z, double[] out) {
			Matrix3d r = inverseRotation;
			out[0] = r.m00 * x + r.m10 * y + r.m20 * z;
			out[1] = r.m01 * x + r.m11 * y + r.m21 * z;
			out[2] = r.m02 * x + r.m12 * y + r.m22 * z;
		}

		/** Boîte locale (partie) → boîte englobante dans le repère du corps. */
		void boxToBody(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double[] out) {
			if (identity) {
				out[0] = minX;
				out[1] = minY;
				out[2] = minZ;
				out[3] = maxX;
				out[4] = maxY;
				out[5] = maxZ;
				return;
			}
			double[] center = new double[3];
			toBody((minX + maxX) * 0.5, (minY + maxY) * 0.5, (minZ + maxZ) * 0.5, center);
			double hx = (maxX - minX) * 0.5;
			double hy = (maxY - minY) * 0.5;
			double hz = (maxZ - minZ) * 0.5;
			Matrix3d r = rotation;
			double ex = Math.abs(r.m00) * hx + Math.abs(r.m10) * hy + Math.abs(r.m20) * hz;
			double ey = Math.abs(r.m01) * hx + Math.abs(r.m11) * hy + Math.abs(r.m21) * hz;
			double ez = Math.abs(r.m02) * hx + Math.abs(r.m12) * hy + Math.abs(r.m22) * hz;
			out[0] = center[0] - ex;
			out[1] = center[1] - ey;
			out[2] = center[2] - ez;
			out[3] = center[0] + ex;
			out[4] = center[1] + ey;
			out[5] = center[2] + ez;
		}
	}
}
