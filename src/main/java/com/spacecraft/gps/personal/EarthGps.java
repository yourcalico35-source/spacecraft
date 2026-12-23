package com.spacecraft.gps.personal;

import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.space.earth.EarthFace;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Points GPS personnels de l'Overworld vus sur la Terre depuis l'espace (docs/SOCIAL_DESIGN.md §13), fonctions pures appelées
 * par le HUD du client à chaque image : rien n'est envoyé par le réseau, le client a déjà l'instantané des points
 * ({@code PersonalGpsStatePayload}) et la disposition de la Terre qu'il dessine.
 *
 * <p>Un point (x, z) de l'Overworld est placé au point de surface de la montée depuis (x, z)
 * ({@link EarthMapping#toEarth}, le même appel que {@code OrbitMapping#toSpace}) : c'est l'inverse exact de la descente
 * ({@code OrbitMapping#toOverworld} par le point d'entrée {@link EarthMapping#entryPoint}), qui y ramène en (x, z) à 4 blocs de
 * face au moins d'une arête. Altitude : le plan de la face, la surface dessinée (l'imposteur est une homothétie centrée sur
 * l'œil : les directions sont exactes). Dans la tranche n, la position est le point global décalé de −{@value SpaceSlices#PITCH}·n
 * en y, comme le marqueur fixe de la Terre et l'imposteur : une seule Terre, en Y global continu, jamais par le plus court
 * chemin de la boucle verticale.
 *
 * <p>Seuls les points affichés de l'Overworld (copies gardées d'un partage comprises) dans la carte orbitale
 * ({@link EarthLayout#mapHalfExtent()} autour de l'ancre) sont projetés : ni le Nether, ni l'End, ni un point hors carte, où
 * redescendre ne mène pas.
 */
public final class EarthGps {
	private EarthGps() {
	}

	/**
	 * Point personnel de l'Overworld vu sur la Terre depuis la tranche du spectateur.
	 *
	 * @param point    le point
	 * @param face     face de la Terre qui le porte
	 * @param global   point de surface, repère de la tranche 0 (repère global)
	 * @param position même point dans le repère local de la tranche du spectateur
	 * @param distance distance (blocs) de l'origine donnée à {@link #select} à {@code position}
	 */
	public record EarthPoint(PersonalGps point, EarthFace face, Vec3 global, Vec3 position, double distance) {
	}

	/** Marqueurs personnels retenus pour le HUD : ceux du serveur et les points de la Terre, chacun du plus proche au plus loin. */
	public record Capped(List<GpsMarkersPayload.Marker> personal, List<EarthPoint> earth) {
	}

	/**
	 * Point de surface de la montée depuis (x, z) de l'Overworld, d'où la descente ramène en (x, z) ; null hors de la carte orbitale
	 * (ou pour une coordonnée NaN). Le bord exact de la carte est gardé.
	 */
	public static EarthMapping.@Nullable SurfacePoint surface(EarthLayout layout, double x, double z) {
		EarthMapping.SurfacePoint surface = EarthMapping.toEarth(layout, x, z);
		return surface.outsideMap() ? null : surface;
	}

	/** Point projeté sur la Terre : de l'Overworld ({@code equals} de la clé) et affiché au HUD. */
	public static boolean projected(PersonalGps point) {
		return point.showOnHud() && Level.OVERWORLD.equals(point.dimension());
	}

	/**
	 * Points projetés vus depuis la tranche {@code slice}, hors carte écartés : position = point global avec y − PITCH·slice,
	 * distance à {@code origin} (repère local de la tranche), triés par distance (tri stable : à égalité, l'ordre de
	 * {@code points}).
	 */
	public static List<EarthPoint> select(Collection<PersonalGps> points, EarthLayout layout, int slice, Vec3 origin) {
		List<EarthPoint> selected = project(points, layout, slice, origin);
		selected.sort(Comparator.comparingDouble(EarthPoint::distance));
		return selected;
	}

	/**
	 * Comme {@link #select}, sans le tri : dans l'ordre de {@code points}. Chemin du HUD, où le plafond ({@link #cap}) trie déjà
	 * l'union des points du serveur et de la Terre. Liste modifiable.
	 */
	public static List<EarthPoint> project(Collection<PersonalGps> points, EarthLayout layout, int slice, Vec3 origin) {
		List<EarthPoint> selected = new ArrayList<>();
		for (PersonalGps point : points) {
			if (!projected(point)) {
				continue;
			}
			EarthMapping.SurfacePoint surface = surface(layout, point.position().x, point.position().z);
			if (surface == null) {
				continue;
			}
			Vec3 global = surface.position();
			Vec3 position = new Vec3(global.x, SpaceSlices.toLocalY(slice, global.y), global.z);
			selected.add(new EarthPoint(point, surface.face(), global, position, position.distanceTo(origin)));
		}
		return selected;
	}

	/**
	 * Point de la face {@code face} caché par la Terre : la caméra (repère local de la tranche {@code slice}) n'est pas strictement
	 * devant le plan de la face, {@code signe · (caméra − centre) ≤ h} le long de sa normale, Y de la caméra mis en global. C'est
	 * exactement la règle des faces dessinées de l'imposteur ({@link EarthMapping#imposter}), exacte pour un point posé sur un
	 * cube convexe ; le test de rayon ({@link EarthMapping#hides}) tomberait sur la surface même et clignoterait.
	 */
	public static boolean hidden(EarthLayout layout, EarthFace face, int slice, double camX, double camY, double camZ) {
		int axis = face.axis();
		double camera = axis == 0 ? camX : axis == 1 ? SpaceSlices.toGlobalY(slice, camY) : camZ;
		return !(face.sign() * (camera - layout.center(axis)) > layout.halfSize());
	}

	/**
	 * Les {@code max} plus proches de {@code origin} parmi les deux listes, toutes sortes confondues (distance de
	 * {@link GpsMarkersPayload.Marker#position()} et de {@link EarthPoint#position()}) ; chaque liste rendue du plus proche au plus
	 * loin. Tri stable : à égalité, les marqueurs du serveur passent d'abord, chacun dans l'ordre de sa liste.
	 */
	public static Capped cap(List<GpsMarkersPayload.Marker> personal, List<EarthPoint> earth, Vec3 origin, int max) {
		record Candidate(double distance, int index) {
		}
		int total = personal.size() + earth.size();
		List<Candidate> candidates = new ArrayList<>(total);
		for (int i = 0; i < personal.size(); i++) {
			candidates.add(new Candidate(personal.get(i).position().distanceTo(origin), i));
		}
		for (int i = 0; i < earth.size(); i++) {
			candidates.add(new Candidate(earth.get(i).position().distanceTo(origin), personal.size() + i));
		}
		candidates.sort(Comparator.comparingDouble(Candidate::distance));
		int kept = Math.clamp(max, 0, total);
		List<GpsMarkersPayload.Marker> keptPersonal = new ArrayList<>(Math.min(kept, personal.size()));
		List<EarthPoint> keptEarth = new ArrayList<>(Math.min(kept, earth.size()));
		for (Candidate candidate : candidates.subList(0, kept)) {
			if (candidate.index() < personal.size()) {
				keptPersonal.add(personal.get(candidate.index()));
			} else {
				keptEarth.add(earth.get(candidate.index() - personal.size()));
			}
		}
		return new Capped(keptPersonal, keptEarth);
	}
}
