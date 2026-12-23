package com.spacecraft.space.orbit;

import com.spacecraft.core.TestHooks;
import com.spacecraft.space.earth.EarthFace;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.slice.SliceMapping;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.space.transit.TransitPlan;
import java.util.Locale;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Correspondances de passage (P6C_DESIGN §A, §B, §C), au-dessus d'{@link EarthMapping} et de {@link SliceMapping} : quel
 * passage concerne une entité ({@link Approach}) et où elle arrive ({@link TransitPlan}), en positions et non plus en y.
 * Fonctions pures ; les niveaux et la disposition de la Terre ({@code EarthLayouts#current}) sont résolus par
 * {@code OrbitTransitions}.
 *
 * <ul>
 *   <li><b>Montée</b> (Overworld, point de transit à y ≥ {@link OrbitSettings#toSpaceY()}) : arrivée dans la tranche 0 au-dessus
 *       du point de la Terre qui correspond à (x, z) ({@link EarthMapping#toEarth}, borné à la carte : « Hors de la carte
 *       orbitale »), à {@link EarthLayout#spaceArrivalGap} blocs plus le dépassement du seuil (au plus
 *       {@link EarthLayout#maxArrivalOvershoot}) de la face, mesurés depuis la boîte ({@link TransitPlan#withClearance}) ;
 *       rotation {@code R_fᵀ} : une vitesse vers le haut devient une vitesse qui s'éloigne de la face.</li>
 *   <li><b>Rentrée</b> (tranche 0 seulement, la seule entrée vers l'Overworld) : la boîte pénètre la face d'entrée du point de
 *       transit d'au moins {@link EarthLayout#entryPenetration} ; arrivée au point d'Overworld du point d'entrée (noté au
 *       premier déclenchement), à {@link OrbitSettings#overworldArrivalY()} − min(pénétration,
 *       {@link EarthLayout#maxArrivalPenetration}) ; rotation {@code R_f} : une vitesse vers la face devient une descente.</li>
 *   <li><b>Tranches</b> : {@link SliceMapping} (même x/z, y local rebasé d'un pas, rotation identité) ; la pile se referme en
 *       boucle verticale (au-dessus de la plus haute, la plus basse : le Y global saute alors de toute la hauteur de la
 *       pile).</li>
 * </ul>
 * Plus de passage vers l'Overworld en descendant dans l'espace : seule la Terre y mène (P6c §D).
 *
 * <p>Invariants (pas d'aller-retour immédiat) : l'arrivée d'une rentrée est sous le seuil de montée (32 blocs plus la
 * pénétration) ; l'arrivée d'une montée est à au moins 48 blocs de la face, loin du déclencheur (2 blocs dans la Terre) ;
 * l'arrivée d'un passage de tranche est à 32 blocs du seuil inverse. Le délai {@link OrbitSettings#transitCooldownTicks}
 * protège en plus.
 */
public final class OrbitMapping {
	private OrbitMapping() {
	}

	/**
	 * Situation d'une entité vis-à-vis du passage qui la concerne depuis son niveau.
	 *
	 * @param kind         genre du passage
	 * @param past         le seuil est franchi (montée, tranche) ou la Terre pénétrée (rentrée) : il faut passer
	 * @param distance     distance (blocs, ≥ 0) qui reste avant le seuil ou la Terre ; 0 au-delà
	 * @param closingSpeed vitesse (m/s) à laquelle elle s'en rapproche (négative si elle s'en éloigne)
	 */
	public record Approach(TransitPlan.Kind kind, boolean past, double distance, double closingSpeed) {
		/** Distance d'anticipation : {@code max(minimum, vitesse d'approche × délai)} ({@link OrbitSettings}). */
		public double lead() {
			return Math.max(OrbitSettings.preloadMinBlocks, Math.max(closingSpeed, 0.0) * OrbitSettings.preloadLeadSeconds);
		}

		/** Au-delà du seuil, ou à moins de {@link #lead()} en s'en rapprochant : la destination prévue est préchargée. */
		public boolean approaching() {
			return past || closingSpeed > 0.0 && distance <= lead();
		}

		/**
		 * Temps (s) avant le seuil à la vitesse d'approche, au plus {@link OrbitSettings#preloadLeadSeconds} ; 0 au-delà ou à
		 * l'arrêt : sert à prévoir le point de passage pour le préchargement.
		 */
		public double travelSeconds() {
			return past || closingSpeed <= 1.0e-6 ? 0.0 : Math.min(OrbitSettings.preloadLeadSeconds, distance / closingSpeed);
		}
	}

	// --- Montée (Overworld) -----------------------------------------------------------------------------------------

	/** Le point de transit est au-delà de l'altitude d'orbite de l'Overworld. */
	public static boolean pastToSpace(double y) {
		return y >= OrbitSettings.toSpaceY();
	}

	/** Dépassement du seuil de montée reporté à l'arrivée : dans [0 ; {@link EarthLayout#maxArrivalOvershoot}]. */
	public static double overshoot(double y) {
		double over = y - OrbitSettings.toSpaceY();
		return Double.isNaN(over) ? 0.0 : Math.clamp(over, 0.0, EarthLayout.maxArrivalOvershoot);
	}

	/** Situation dans l'Overworld : seule la montée existe ({@code velocity} en m/s). */
	public static Approach fromOverworld(Vec3 point, Vec3 velocity) {
		return new Approach(TransitPlan.Kind.ORBIT_UP, pastToSpace(point.y), Math.max(0.0, OrbitSettings.toSpaceY() - point.y), velocity.y);
	}

	// --- Espace (tranches) ------------------------------------------------------------------------------------------

	/**
	 * Situation dans la tranche {@code slice} : la Terre (tranche 0, si l'entité y entre ou s'en approche), sinon le passage
	 * vers la tranche voisine du côté de son y, boucle comprise (null sans tranches présentes, ou pour une tranche sans voisine).
	 *
	 * @param range     tranches présentes, ou null (aucun passage de tranche)
	 * @param point     point de transit (centre de masse, pieds)
	 * @param box       boîte monde de l'entité (vaisseau : ses blocs ; groupe : tous les membres)
	 * @param velocity  vitesse (m/s, monde)
	 * @param entryFace face d'entrée notée au premier déclenchement, ou null : avec elle, l'entité reste « dans la Terre »
	 *                  tant que sa boîte touche le cube (l'attente ne la fait pas changer de face)
	 */
	public static @Nullable Approach fromSlice(int slice, SpaceSlices.@Nullable Range range, EarthLayout layout, Vec3 point, AABB box,
		Vec3 velocity, @Nullable EarthFace entryFace) {
		Approach earth = slice == 0 ? earthApproach(layout, point, box, velocity, entryFace) : null;
		if (earth != null && earth.approaching()) {
			return earth;
		}
		SliceMapping.Direction direction = range == null || TestHooks.sliceTransitsSuspended() ? null : SliceMapping.routeFrom(slice, point.y, range);
		if (direction != null) {
			boolean past = SliceMapping.route(slice, point.y, range) == direction;
			return new Approach(kind(direction), past, SliceMapping.distanceToThreshold(direction, point.y), velocity.y * direction.step());
		}
		return earth;
	}

	/** Situation vis-à-vis de la Terre (tranche 0). */
	static Approach earthApproach(EarthLayout layout, Vec3 point, AABB box, Vec3 velocity, @Nullable EarthFace entryFace) {
		EarthFace face = entryFace != null ? entryFace : EarthMapping.entryFace(layout, point);
		Vec3 min = new Vec3(box.minX, box.minY, box.minZ);
		Vec3 max = new Vec3(box.maxX, box.maxY, box.maxZ);
		double gap = EarthMapping.distance(layout, min, max);
		boolean past = entryFace != null ? gap <= 0.0 : EarthMapping.penetration(layout, face, min, max) >= EarthLayout.entryPenetration;
		// Vitesse d'approche : composante de la vitesse vers le point du cube le plus proche du point de transit.
		double dx = point.x - Math.clamp(point.x, layout.minX(), layout.maxX());
		double dy = point.y - Math.clamp(point.y, layout.minY(), layout.maxY());
		double dz = point.z - Math.clamp(point.z, layout.minZ(), layout.maxZ());
		double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		double closing = length > 1.0e-9 ? -(velocity.x * dx + velocity.y * dy + velocity.z * dz) / length : velocity.length();
		return new Approach(TransitPlan.Kind.ORBIT_DOWN, past, past ? 0.0 : gap, closing);
	}

	/** Genre d'un passage de tranche. */
	public static TransitPlan.Kind kind(SliceMapping.Direction direction) {
		return direction == SliceMapping.Direction.UP ? TransitPlan.Kind.SLICE_UP : TransitPlan.Kind.SLICE_DOWN;
	}

	/** Sens d'un genre de passage de tranche (null pour une transition orbitale). */
	public static SliceMapping.@Nullable Direction direction(TransitPlan.Kind kind) {
		return switch (kind) {
			case SLICE_UP -> SliceMapping.Direction.UP;
			case SLICE_DOWN -> SliceMapping.Direction.DOWN;
			default -> null;
		};
	}

	// --- Plans ------------------------------------------------------------------------------------------------------

	/**
	 * Rentrée dans l'Overworld par le point d'entrée {@code entry} : (x, z) correspondant, y = {@link OrbitSettings#overworldArrivalY()}
	 * − min(pénétration, {@link EarthLayout#maxArrivalPenetration}), rotation {@code R_f}, recherche vers le bas. Message
	 * « Rentrée atmosphérique : arrivée au-dessus de X, Z ».
	 *
	 * @param penetration profondeur (blocs) dont la boîte dépasse la face au moment du passage
	 */
	public static TransitPlan toOverworld(EarthLayout layout, EarthMapping.SurfacePoint entry, double penetration, ResourceKey<Level> destination) {
		EarthMapping.OverworldPoint point = EarthMapping.toOverworld(layout, entry);
		double depth = Double.isNaN(penetration) ? 0.0 : Math.clamp(penetration, 0.0, EarthLayout.maxArrivalPenetration);
		Vec3 arrival = new Vec3(point.x(), OrbitSettings.overworldArrivalY() - depth, point.z());
		Component message = Component.translatable("message.spacecraft.orbit.arrived_overworld_at", format(point.x()), format(point.z()));
		ArrivalFinder.Search down = ArrivalFinder.Search.DOWN;
		return new TransitPlan(TransitPlan.Kind.ORBIT_DOWN, destination, arrival, entry.face().rotationToOverworld(), down.inward(),
			down.tangentU(), down.tangentV(), down.minY(), down.maxY(), entry, message);
	}

	/**
	 * Montée vers la tranche 0 depuis le point de transit {@code point} de l'Overworld : au-dessus du point de la Terre
	 * correspondant, à {@code spaceArrivalGap + dépassement} de la face le long de sa normale, rotation {@code R_fᵀ},
	 * recherche le long de la normale puis dans le plan de la face, boîte bornée à ±{@value SpaceSlices#ARRIVAL_Y}. L'écart
	 * est compté depuis le point de transit : l'appelant le reporte au bord de la boîte ({@link TransitPlan#withClearance}).
	 * Message « Orbite atteinte au-dessus de la Terre », ou « Hors de la carte orbitale » si (x, z) a été borné.
	 */
	public static TransitPlan toSpace(EarthLayout layout, Vec3 point, ResourceKey<Level> destination) {
		EarthMapping.SurfacePoint surface = EarthMapping.toEarth(layout, point.x, point.z);
		EarthFace face = surface.face();
		Vec3 arrival = surface.above(EarthLayout.spaceArrivalGap + overshoot(point.y));
		Component message = Component.translatable(surface.outsideMap() ? "message.spacecraft.orbit.outside_map" : "message.spacecraft.orbit.arrived_earth");
		return new TransitPlan(TransitPlan.Kind.ORBIT_UP, destination, arrival, face.rotationToSpace(), face.normal(), face.tangentU(),
			face.tangentV(), -SpaceSlices.ARRIVAL_Y, SpaceSlices.ARRIVAL_Y, surface, message);
	}

	/**
	 * Passage de tranche du point {@code point} dans le sens {@code direction}, de {@code steps} pas ({@link SliceMapping#steps} :
	 * ±1, ou saut direct d'une entité restée loin dans l'ancien vide) : même x/z, Y local rebasé, rotation identité ; identique
	 * à travers la boucle verticale (seul le niveau d'arrivée {@code destination} diffère).
	 */
	public static TransitPlan slice(SliceMapping.Direction direction, int steps, Vec3 point, ResourceKey<Level> destination) {
		ArrivalFinder.Search search = direction == SliceMapping.Direction.UP ? ArrivalFinder.Search.UP : ArrivalFinder.Search.DOWN;
		return new TransitPlan(kind(direction), destination, SliceMapping.map(steps, point), TransitPlan.IDENTITY, search.inward(),
			search.tangentU(), search.tangentV(), search.minY(), search.maxY(), null, null);
	}

	private static String format(double coordinate) {
		return String.format(Locale.ROOT, "%.0f", Math.floor(coordinate));
	}
}
