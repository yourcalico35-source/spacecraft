package com.spacecraft.space.transit;

import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.orbit.ArrivalFinder;
import com.spacecraft.space.orbit.OrbitRoute;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Plan d'un passage d'un niveau à un autre (P6C_DESIGN §C), commun aux transitions orbitales (entrée dans la Terre,
 * montée depuis l'Overworld) et aux passages entre tranches : une seule machinerie les consomme ({@code OrbitTransitions}
 * pour les vaisseaux et groupes amarrés, {@code PlayerTransit} pour les joueurs seuls). Produit par {@code OrbitMapping}
 * (au-dessus d'{@link EarthMapping} et de {@code SliceMapping}) ; immuable.
 *
 * <p>Le passage est un déplacement rigide : tout point {@code x} du départ arrive en {@code arrival + R·(x − p)}, où
 * {@code p} est le <em>point de transit</em> (centre de masse du vaisseau ou du groupe amarré, pieds d'un joueur) et R la
 * rotation de repère ({@code R_f} en descendant par une face, {@code R_fᵀ} en montant, identité entre tranches) ; R
 * s'applique aussi aux orientations ({@code R·q}), aux vitesses et vitesses angulaires (norme conservée) et au regard.
 *
 * @param kind        genre du passage (HUD, messages d'attente)
 * @param destination niveau d'arrivée (celui imposé par un test le cas échéant)
 * @param arrival     arrivée prévue du point de transit, repère du niveau d'arrivée ; la recherche d'arrivée
 *                    ({@link ArrivalFinder}) peut la décaler
 * @param rotation    rotation de repère R (quaternion unitaire, partagé : ne pas modifier par transtypage)
 * @param inward      direction « vers l'intérieur » de la destination (unitaire) : premiers décalages essayés
 * @param tangentU    première tangente du plan des anneaux de décalage (unitaire, orthogonale à {@code inward})
 * @param tangentV    seconde tangente du plan des anneaux
 * @param minY        bas permis de la boîte monde à l'arrivée ({@link Double#NEGATIVE_INFINITY} : aucune borne)
 * @param maxY        haut permis de la boîte monde à l'arrivée ({@link Double#POSITIVE_INFINITY} : aucune borne)
 * @param surface     point de la surface de la Terre : point d'entrée noté (descente) ou point surplombé à l'arrivée
 *                    (montée) ; null entre tranches
 * @param message     message d'arrivée aux joueurs transportés (barre d'action), ou null
 */
public record TransitPlan(Kind kind, ResourceKey<Level> destination, Vec3 arrival, Quaterniondc rotation, Vec3 inward, Vec3 tangentU,
		Vec3 tangentV, double minY, double maxY, EarthMapping.@Nullable SurfacePoint surface, @Nullable Component message) {
	/** Rotation identité (passages entre tranches), partagée. */
	public static final Quaterniondc IDENTITY = new Quaterniond();

	/**
	 * Genre d'un passage. L'ordre des constantes fixe l'octet réseau ({@link #networkId}, {@code PilotStatusPayload#transitKind}) :
	 * ne pas le changer.
	 */
	public enum Kind {
		/** Tranche 0 → Overworld : entrée dans la Terre par une face (rentrée atmosphérique). */
		ORBIT_DOWN,
		/** Overworld au-delà de l'altitude d'orbite → tranche 0, au-dessus du point correspondant de la Terre. */
		ORBIT_UP,
		/** Tranche n → n + 1 (y local au-delà de +2048). */
		SLICE_UP,
		/** Tranche n → n − 1 (y local en deçà de −2048). */
		SLICE_DOWN;

		private static final Kind[] VALUES = values();

		/** Transition orbitale (libellé « Orbite » au HUD). */
		public boolean isOrbit() {
			return this == ORBIT_DOWN || this == ORBIT_UP;
		}

		/** Passage entre tranches (libellé « Tranche » au HUD). */
		public boolean isSlice() {
			return this == SLICE_UP || this == SLICE_DOWN;
		}

		/** Préfixe des clés des messages d'attente et de refus ({@code message.spacecraft.orbit.loading}…). */
		public String messagePrefix() {
			return isOrbit() ? "message.spacecraft.orbit." : "message.spacecraft.slice.";
		}

		/** Sens orbital équivalent (compatibilité des messages et du HUD de P6b), ou null entre tranches. */
		public @Nullable OrbitRoute route() {
			return switch (this) {
				case ORBIT_DOWN -> OrbitRoute.TO_OVERWORLD;
				case ORBIT_UP -> OrbitRoute.TO_SPACE;
				default -> null;
			};
		}

		/** Octet réseau d'un genre : 0 sans passage, sinon ordinal + 1. */
		public static byte networkId(@Nullable Kind kind) {
			return kind == null ? 0 : (byte) (kind.ordinal() + 1);
		}

		/** Genre d'un octet réseau, ou null (0 ou valeur inconnue). */
		public static @Nullable Kind byNetworkId(int id) {
			return id >= 1 && id <= VALUES.length ? VALUES[id - 1] : null;
		}
	}

	public TransitPlan {
		rotation = new Quaterniond(rotation).normalize();
	}

	/** La rotation de repère est l'identité (à 1e-12 près) : rien à tourner. */
	public boolean isIdentity() {
		return isIdentity(rotation);
	}

	/** Le quaternion représente l'identité (à 1e-12 près, q et −q compris). */
	public static boolean isIdentity(Quaterniondc rotation) {
		return Math.abs(Math.abs(rotation.w()) - 1.0) < 1.0e-12;
	}

	/** Vecteur tourné par R (vitesse, vitesse angulaire, regard ; norme conservée). */
	public Vec3 rotate(Vec3 vector) {
		Vector3d v = rotation.transform(new Vector3d(vector.x, vector.y, vector.z));
		return new Vec3(v.x, v.y, v.z);
	}

	/** Orientation à l'arrivée : {@code R·q}. */
	public Quaterniond rotate(Quaterniondc orientation) {
		return new Quaterniond(rotation).mul(orientation).normalize();
	}

	/** Image d'un point du départ par le déplacement rigide : {@code arrival + R·(point − transitPoint)}. */
	public Vec3 map(Vec3 transitPoint, Vec3 point) {
		return arrival.add(rotate(point.subtract(transitPoint)));
	}

	/** Même plan, arrivée déplacée (point surplombé recalculé, décalage trouvé…). */
	public TransitPlan withArrival(Vec3 newArrival) {
		return new TransitPlan(kind, destination, newArrival, rotation, inward, tangentU, tangentV, minY, maxY, surface, message);
	}

	/**
	 * Écart mesuré depuis la boîte (montée, P6C_DESIGN §A) : l'arrivée recule le long de {@link #inward} de l'étendue de la
	 * boîte vers l'arrière, pour que le côté de la boîte tourné vers la face soit à la distance prévue (et non le point de
	 * transit).
	 *
	 * @param relativeBox boîte de l'objet relative au point de transit, dans les axes du niveau d'arrivée (déjà tournée par R
	 *                    pour un vaisseau ; telle quelle pour un joueur, dont la boîte reste droite)
	 */
	public TransitPlan withClearance(AABB relativeBox) {
		double behind = 0.0;
		for (int i = 0; i < 8; i++) {
			double x = (i & 1) == 0 ? relativeBox.minX : relativeBox.maxX;
			double y = (i & 2) == 0 ? relativeBox.minY : relativeBox.maxY;
			double z = (i & 4) == 0 ? relativeBox.minZ : relativeBox.maxZ;
			behind = Math.max(behind, -(inward.x * x + inward.y * y + inward.z * z));
		}
		return behind == 0.0 ? this : withArrival(arrival.add(inward.scale(behind)));
	}

	/**
	 * Boîte monde {@code box} d'un objet ramenée à son point de transit {@code point} puis tournée par R : sa boîte relative
	 * dans les axes du niveau d'arrivée. Exacte pour les rotations de la Terre (permutations signées des axes) : l'AABB de
	 * l'image est l'image de l'AABB.
	 */
	public AABB rotatedRelative(AABB box, Vec3 point) {
		double minX = Double.POSITIVE_INFINITY;
		double minY = Double.POSITIVE_INFINITY;
		double minZ = Double.POSITIVE_INFINITY;
		double maxX = Double.NEGATIVE_INFINITY;
		double maxY = Double.NEGATIVE_INFINITY;
		double maxZ = Double.NEGATIVE_INFINITY;
		Vector3d corner = new Vector3d();
		for (int i = 0; i < 8; i++) {
			corner.set(((i & 1) == 0 ? box.minX : box.maxX) - point.x, ((i & 2) == 0 ? box.minY : box.maxY) - point.y,
				((i & 4) == 0 ? box.minZ : box.maxZ) - point.z);
			rotation.transform(corner);
			minX = Math.min(minX, corner.x);
			minY = Math.min(minY, corner.y);
			minZ = Math.min(minZ, corner.z);
			maxX = Math.max(maxX, corner.x);
			maxY = Math.max(maxY, corner.y);
			maxZ = Math.max(maxZ, corner.z);
		}
		return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
	}

	/** Paramètres de la recherche d'arrivée : direction vers l'intérieur, plan des anneaux, bornes verticales. */
	public ArrivalFinder.Search search() {
		return new ArrivalFinder.Search(inward, tangentU, tangentV, minY, maxY);
	}
}
