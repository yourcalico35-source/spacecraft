package com.spacecraft.gps;

import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Sélection des marqueurs GPS d'un joueur (P6B_DESIGN §7.4) : entrées de sa dimension, actives, dont il est à portée,
 * hors des émetteurs de son propre vaisseau ; triées par distance, au plus {@value #MAX_MARKERS}.
 *
 * <p>Tranches de l'espace (P6C_DESIGN §I) : elles forment une seule famille. Un émetteur d'une autre tranche est vu à
 * travers la frontière, à sa distance en coordonnées globales (Y global = y local + {@value SpaceSlices#PITCH}·n), et sa
 * position est rendue dans le repère de la tranche du spectateur : la portée de 2 km peut traverser une frontière. <b>Boucle
 * verticale</b> : l'écart de Y global est pris par le chemin le plus court à travers la boucle
 * ({@link SpaceSlices.Range#shortestGap}, dans {@code [−30 480 ; 30 480)} pour 15 tranches, selon le nombre de tranches
 * présentes) : une balise en haut de la tranche +7 est à quelques blocs sous un spectateur en bas de la −7. Indice de tranche
 * d'une dimension : {@link SpaceSliceLevels#indexOf} (nom de la clé, gardé par identité de clé ; correspondance de test
 * comprise).
 */
public final class GpsSelection {
	public static final int MAX_MARKERS = 32;

	private GpsSelection() {
	}

	/** Entrée retenue et sa position dans le repère de la dimension du spectateur. */
	public record Selected(GpsEntry entry, Vec3 position) {
	}

	public static List<GpsEntry> select(Collection<GpsEntry> entries, ResourceKey<Level> dimension, Vec3 position, @Nullable UUID ownShip, int max) {
		return selectFrom(entries, dimension, position, ownShip, max).stream().map(Selected::entry).toList();
	}

	/**
	 * Sélection avec les positions converties dans le repère du spectateur (autres tranches comprises, boucle verticale selon les
	 * tranches présentes du serveur, {@link SpaceSliceLevels#range()}).
	 */
	public static List<Selected> selectFrom(Collection<GpsEntry> entries, ResourceKey<Level> dimension, Vec3 position, @Nullable UUID ownShip,
		int max) {
		return selectFrom(entries, dimension, position, ownShip, max, SpaceSliceLevels.range());
	}

	/**
	 * Sélection avec les positions converties dans le repère du spectateur, pour les tranches présentes {@code slices} (null :
	 * pas de boucle, Y global continu).
	 */
	public static List<Selected> selectFrom(Collection<GpsEntry> entries, ResourceKey<Level> dimension, Vec3 position, @Nullable UUID ownShip,
		int max, SpaceSlices.@Nullable Range slices) {
		return selectFrom(entries, dimension, position, null, ownShip, max, slices);
	}

	/**
	 * Sélection vue du corps {@code position} et, pendant une vue déportée, de l'œil {@code view} (revue du lot 3, I-B) : une entrée
	 * est retenue si l'un des deux est dans sa portée, et les entrées sont triées par la plus courte des deux distances. Positions
	 * converties depuis le y du corps (tranches). {@code view} null : comme {@link #selectFrom(Collection, ResourceKey, Vec3, UUID, int,
	 * SpaceSlices.Range)}.
	 */
	public static List<Selected> selectFrom(Collection<GpsEntry> entries, ResourceKey<Level> dimension, Vec3 position, @Nullable Vec3 view,
		@Nullable UUID ownShip, int max, SpaceSlices.@Nullable Range slices) {
		return selectFrom(entries, dimension, position, view, ownShip, null, max, slices);
	}

	/**
	 * Comme {@link #selectFrom(Collection, ResourceKey, Vec3, Vec3, UUID, int, SpaceSlices.Range)}, sans les entrées que {@code hidden}
	 * écarte (null : aucune) : pendant une vue liée, les émetteurs de la grille regardée (revue du lot 6B, I-8 : son marqueur resterait
	 * collé à la caméra).
	 */
	public static List<Selected> selectFrom(Collection<GpsEntry> entries, ResourceKey<Level> dimension, Vec3 position, @Nullable Vec3 view,
		@Nullable UUID ownShip, @Nullable Predicate<GpsEntry> hidden, int max, SpaceSlices.@Nullable Range slices) {
		List<Selected> selected = new ArrayList<>();
		for (GpsEntry entry : entries) {
			if (!entry.active()) {
				continue;
			}
			Vec3 seen = positionFrom(entry, dimension, position.y, slices);
			if (seen == null) {
				continue;
			}
			if (ownShip != null && entry.ship().map(ownShip::equals).orElse(false) || hidden != null && hidden.test(entry)) {
				continue;
			}
			double range = entry.range();
			if (nearest(seen, position, view) <= range * range) {
				selected.add(new Selected(entry, seen));
			}
		}
		selected.sort(Comparator.comparingDouble(choice -> nearest(choice.position(), position, view)));
		return selected.size() > max ? List.copyOf(selected.subList(0, max)) : selected;
	}

	/**
	 * Position d'une entrée vue depuis la dimension {@code viewer}, par un spectateur au y local {@code viewerY} : voir
	 * {@link #positionFrom(ResourceKey, Vec3, ResourceKey, double, SpaceSlices.Range)}.
	 */
	public static @Nullable Vec3 positionFrom(GpsEntry entry, ResourceKey<Level> viewer, double viewerY, SpaceSlices.@Nullable Range range) {
		return positionFrom(entry.dimension(), entry.position(), viewer, viewerY, range);
	}

	/**
	 * Position d'un point {@code position} de la dimension {@code dimension} vue depuis la dimension {@code viewer}, par un
	 * spectateur au y local {@code viewerY} : la sienne dans la même dimension, convertie entre deux tranches de l'espace, null
	 * ailleurs (pas de marqueur d'une autre dimension). Entre deux tranches de {@code range}, l'écart de Y global est ramené au
	 * chemin le plus court à travers la boucle verticale ({@link SpaceSlices.Range#shortestGap}) ; sans plage (ou hors d'elle),
	 * par le Y global continu. Sert aux émetteurs ({@link GpsEntry}) et aux points GPS personnels.
	 */
	public static @Nullable Vec3 positionFrom(ResourceKey<Level> dimension, Vec3 position, ResourceKey<Level> viewer, double viewerY,
		SpaceSlices.@Nullable Range range) {
		if (dimension == viewer) {
			return position;
		}
		OptionalInt from = sliceOf(dimension);
		OptionalInt to = sliceOf(viewer);
		if (from.isEmpty() || to.isEmpty()) {
			return null;
		}
		if (range == null || !range.contains(from.getAsInt()) || !range.contains(to.getAsInt())) {
			return new Vec3(position.x, SpaceSlices.convertY(from.getAsInt(), to.getAsInt(), position.y), position.z);
		}
		double gap = SpaceSlices.toGlobalY(from.getAsInt(), position.y) - SpaceSlices.toGlobalY(to.getAsInt(), viewerY);
		return new Vec3(position.x, viewerY + range.shortestGap(gap), position.z);
	}

	/**
	 * Indice de tranche d'une dimension, vide hors de l'espace : table de {@link SpaceSliceLevels#indexOf} (une lecture par
	 * identité de clé, sans analyse du nom à chaque entrée ; correspondance de test comprise).
	 */
	static OptionalInt sliceOf(ResourceKey<Level> dimension) {
		return SpaceSliceLevels.indexOf(dimension);
	}

	private static double nearest(Vec3 at, Vec3 position, @Nullable Vec3 view) {
		double distance = at.distanceToSqr(position);
		return view == null ? distance : Math.min(distance, at.distanceToSqr(view));
	}
}
