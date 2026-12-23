package com.spacecraft.ship.physics;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipFieldSum;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.collision.IslandSolver;
import com.spacecraft.ship.control.PredictedFlight;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.physics.world.SimBody;
import com.spacecraft.ship.wheel.WheelService;
import com.spacecraft.space.gravity.ArtificialGravity;
import com.spacecraft.space.gravity.ArtificialGravityIndex;
import net.minecraft.world.level.Level;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Gravité artificielle d'un véhicule (P6B_DESIGN §21) : les générateurs attirent un vaisseau qui porte au moins une roue, et lui seul.
 * Un par {@link ShipEntity}, serveur ; le client prédit la même gravité ({@link #predicted}).
 * <ul>
 *   <li><b>Qui</b> : le vaisseau qui a une roue, et ce qui lui est relié par rotor, piston ou charnière ({@link ShipCluster#isVehicle}).
 *       Pas un vaisseau auquel il n'est qu'amarré : le groupe subit alors le poids du seul véhicule.</li>
 *   <li><b>Combien</b> : la formule des entités ({@link ArtificialGravity#limit}), lue au centre de masse. Générateurs du monde : leur part
 *       verticale ; champs des vaisseaux : quelle que soit leur inclinaison ; 1 g au plus en tout ; nul dès 0,5 g de gravité naturelle.</li>
 *   <li><b>Jamais son propre groupe</b> : une force interne ne déplace pas un vaisseau.</li>
 *   <li><b>Recul</b> : un véhicule posé sur le vaisseau qui l'attire le pousserait sans fin de tout son poids ; ce vaisseau subit donc la
 *       force opposée, au même point. Seulement s'il porte le véhicule ({@link #carriedShare}) : un rover qui roule au sol, dans le champ d'un
 *       vaisseau voisin, ne le déplace pas.</li>
 * </ul>
 * Force constante pendant un tick ({@link #prepare}).
 */
public final class VehicleGravity {
	/** Changement du champ (m/s²) qui réveille un véhicule endormi en appui : générateur mis en marche, coupé ou réglé. */
	private static final double WAKE_CHANGE = 0.01 * GravityField.STANDARD;
	private static final Vector3dc UP = new Vector3d(0.0, 1.0, 0.0);

	private final ShipEntity ship;
	private final Vector3d field = new Vector3d();
	/** Facteur du dernier relevé ({@link #at}). */
	private double fieldScale;
	private long fieldTick = Long.MIN_VALUE;
	private final Vector3d pull = new Vector3d();
	private long pullTick = Long.MIN_VALUE;
	/** {@link #pull} au dernier tick éveillé ; NaN tant qu'il n'a pas été lu. */
	private final Vector3d restPull = new Vector3d(Double.NaN);

	// Efforts sur le corps dont ce vaisseau est le repère, au tick effortTick (celui où il est simulé), autour de son centre de masse.
	private long effortTick = Long.MIN_VALUE;
	private final Vector3d center = new Vector3d();
	private final Vector3d force = new Vector3d();
	private final Vector3d reaction = new Vector3d();
	private final Vector3d reactionTorque = new Vector3d();

	public VehicleGravity(ShipEntity ship) {
		this.ship = ship;
	}

	/**
	 * Accélération (m/s², axes du monde) que les générateurs donnent en ce point à un véhicule, {@code vehicle}, sans les champs de son
	 * propre groupe. Écrite dans {@code dest}, nulle hors de tout champ. Renvoie le facteur appliqué au champ de chaque vaisseau
	 * (atténuation et plafond).
	 */
	static double at(Level level, double x, double y, double z, ShipEntity vehicle, Vector3d dest) {
		dest.zero();
		double natural = GravityField.magnitude(level, y) / GravityField.STANDARD;
		if (ArtificialGravity.attenuation(natural) == 0.0) {
			return 0.0;
		}
		ArtificialGravityIndex index = ArtificialGravityIndex.get(level);
		double vertical = index == null ? 0.0 : index.verticalAt(x, y, z);
		ShipFieldSum fields = ShipManager.get(level).fieldsAround(x, y, z, vehicle);
		if (vertical == 0.0 && fields == null) {
			return 0.0;
		}
		if (fields != null) {
			dest.set(fields.vector());
		}
		double scale = ArtificialGravity.limit(dest, UP, natural, ArtificialGravity.entityFactor(natural, vertical) - natural);
		dest.mul(GravityField.STANDARD);
		return scale;
	}

	/** Gravité du modèle de vol du client : naturelle, plus celle des générateurs pour un véhicule ({@code wheeled}). */
	public static PredictedFlight.GravitySource predicted(Level level, ShipEntity ship, boolean wheeled) {
		Vector3d artificial = new Vector3d();
		return (x, y, z, dest) -> {
			if (!ShipSettings.gravityEnabled) {
				return null;
			}
			GravityField.at(level, x, y, z, dest);
			if (wheeled) {
				at(level, x, y, z, ship, artificial);
				dest.add(artificial);
			}
			return dest;
		};
	}

	/** Le niveau a au moins un champ : sinon, aucune recherche. */
	private static boolean hasFields(Level level) {
		return ShipSettings.gravityEnabled && (ArtificialGravityIndex.get(level) != null || ShipManager.get(level).fieldShips() > 0);
	}

	/** Accélération artificielle de ce vaisseau (m/s², axes du monde), nulle s'il n'est pas un véhicule. Relevée une fois par tick. */
	public Vector3dc field() {
		if (fieldTick != ship.level().getGameTime()) {
			readField();
		}
		return field;
	}

	private void readField() {
		fieldTick = ship.level().getGameTime();
		field.zero();
		if (hasFields(ship.level()) && isVehicle()) {
			fieldScale = at(ship.level(), ship.getX(), ship.getY(), ship.getZ(), ship, field);
		}
	}

	private boolean isVehicle() {
		ShipCluster cluster = ship.dock().cluster();
		return cluster != null && cluster.contains(ship) ? cluster.isVehicle(ship) : WheelService.carriesWheels(ship);
	}

	/** Accélération artificielle du corps dont ce vaisseau est le repère : la sienne, ou la moyenne de son groupe pondérée par la masse. */
	public Vector3dc pull() {
		ShipCluster cluster = ship.dock().cluster();
		if (cluster == null || cluster.frame() != ship) {
			return field();
		}
		if (pullTick != ship.level().getGameTime()) {
			pullTick = ship.level().getGameTime();
			pull.zero();
			double total = 0.0;
			for (ShipEntity member : cluster.members()) {
				total += member.getMass();
				pull.fma(member.getMass(), member.vehicleGravity().field());
			}
			if (total > 0.0) {
				pull.div(total);
			}
		}
		return pull;
	}

	/** Le corps est attiré (à tenir éveillé s'il n'est pas en appui). */
	boolean isPulled() {
		return pull().lengthSquared() > 0.0;
	}

	/**
	 * Le champ a changé depuis que le vaisseau s'est endormi : son appui n'est peut-être plus le bon. À lire à chaque tick, éveillé
	 * compris : c'est là que la valeur de référence est relevée.
	 */
	boolean changedAtRest() {
		Vector3dc now = pull();
		if (!ship.isAsleep() || !restPull.isFinite()) {
			restPull.set(now);
			return false;
		}
		return restPull.distanceSquared(now) > WAKE_CHANGE * WAKE_CHANGE;
	}

	/**
	 * Efforts du tick sur les corps simulés {@code bodies} : poids des véhicules et recul des vaisseaux qui les portent. À appeler une fois
	 * les corps du tick connus, avant de les simuler : tous sont alors à leur pose de début de tick. {@code contacts} : contacts entre
	 * vaisseaux du tick précédent.
	 */
	public static void prepare(Level level, Iterable<SimBody> bodies, IslandSolver.PairCaches contacts) {
		if (!hasFields(level)) {
			return;
		}
		for (SimBody body : bodies) {
			VehicleGravity frame = body.frame().vehicleGravity();
			frame.begin(body.state().position);
			for (ShipEntity member : body.members()) {
				member.vehicleGravity().readField();
				// Au centre de masse du corps, comme le poids naturel : un rover amarré ne fait pas basculer le vaisseau.
				frame.force.fma(member.getMass(), member.vehicleGravity().field);
			}
		}
		for (SimBody body : bodies) {
			if (body.frame().vehicleGravity().force.lengthSquared() > 0.0) {
				for (ShipEntity member : body.members()) {
					member.vehicleGravity().react(body.frame().vehicleGravity(), contacts);
				}
			}
		}
	}

	private void begin(Vector3dc bodyCenter) {
		effortTick = ship.level().getGameTime();
		center.set(bodyCenter);
		force.zero();
		reaction.zero();
		reactionTorque.zero();
	}

	/** Ajoute le recul du poids de ce vaisseau, membre de {@code body}, aux corps simulés qui l'attirent et le portent. */
	private void react(VehicleGravity body, IslandSolver.PairCaches contacts) {
		double mass = ship.getMass();
		if (field.lengthSquared() == 0.0 || mass <= 0.0) {
			return;
		}
		ShipFieldSum sources = ShipManager.get(ship.level()).fieldsAround(ship.getX(), ship.getY(), ship.getZ(), ship);
		for (int i = 0; sources != null && i < sources.size(); i++) {
			ShipEntity source = sources.ship(i);
			VehicleGravity carrier = source.dock().frame(source).vehicleGravity();
			double share = carrier.effortTick == fieldTick ? body.carriedShare(carrier, contacts) : 0.0;
			if (share > 0.0) {
				Vector3d push = sources.field(i, new Vector3d()).mul(-share * mass * fieldScale * GravityField.STANDARD);
				carrier.reaction.add(push);
				carrier.reactionTorque.add(new Vector3d(ship.getX(), ship.getY(), ship.getZ()).sub(carrier.center).cross(push));
			}
		}
	}

	/**
	 * Part du poids de ce corps que porte {@code carrier}, d'après leur contact du tick précédent : 0 sans contact, 1 dès la moitié du poids
	 * (la force de contact d'un véhicule au repos varie un peu d'un tick à l'autre, le recul non).
	 */
	private double carriedShare(VehicleGravity carrier, IslandSolver.PairCaches contacts) {
		double weight = force.length();
		double pressing = contacts.pressing(IslandSolver.PairCaches.key(ship.getId(), carrier.ship.getId()), force);
		return Math.min(1.0, 2.0 * pressing / weight);
	}

	/** Efforts du tick, pour le repère d'un corps simulé ; rien pour les autres. */
	void accumulate(Vector3d forceOut, Vector3d torqueOut) {
		if (effortTick == ship.level().getGameTime()) {
			forceOut.add(force).add(reaction);
			torqueOut.add(reactionTorque);
		}
	}

	/** Borne de l'accélération due au recul de ce tick (m/s²). */
	double reactionAcceleration() {
		double mass = ship.physicsMass();
		return effortTick == ship.level().getGameTime() && mass > 0.0 ? reaction.length() / mass : 0.0;
	}
}
