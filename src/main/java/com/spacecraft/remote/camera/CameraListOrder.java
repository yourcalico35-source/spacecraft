package com.spacecraft.remote.camera;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;

/**
 * Ordre de la liste des caméras (REMOTE_CONTROL_DESIGN, complément D13 §2), logique pure : caméras locales d'abord (construction du
 * poste ou du drone), puis les constructions liées de la plus proche à la plus lointaine ; dans chaque construction, par nom (sans
 * casse) puis par position (x, y, z), puis par clé. Au plus {@value #MAX_CAMERAS} caméras et {@value #MAX_LINKED_CONSTRUCTIONS}
 * constructions liées ; les locales comptent en premier. Le filtre (droits, état) est appliqué dans l'ordre, et seulement tant qu'il
 * reste de la place : une construction dont aucune caméra n'est retenue ne compte pas.
 */
public final class CameraListOrder {
	/** Caméras au plus par liste. */
	public static final int MAX_CAMERAS = 64;
	/** Constructions liées au plus par liste (les locales n'en sont pas). */
	public static final int MAX_LINKED_CONSTRUCTIONS = 16;

	/**
	 * Une caméra candidate.
	 *
	 * @param key   clé qui départage deux caméras de même nom à la même position (deux grilles d'une construction)
	 * @param name  nom affiché
	 * @param pos   position dans sa grille
	 * @param value valeur rendue si elle est retenue
	 */
	public record Camera<T>(String key, String name, BlockPos pos, T value) {
	}

	/**
	 * Une construction : locale (poste ou drone) ou liée, sa distance au corps (m : à l'antenne qui relie) et ses caméras.
	 */
	public record Group<T>(boolean local, double distance, List<Camera<T>> cameras) {
	}

	private static final Comparator<Camera<?>> CAMERA_ORDER = Comparator
		.comparing((Camera<?> camera) -> camera.name(), String.CASE_INSENSITIVE_ORDER)
		.thenComparingInt(camera -> camera.pos().getX())
		.thenComparingInt(camera -> camera.pos().getY())
		.thenComparingInt(camera -> camera.pos().getZ())
		.thenComparing(Camera::key);

	private CameraListOrder() {
	}

	/** Valeurs des caméras retenues, dans l'ordre de la liste (voir la classe). */
	public static <T> List<T> order(List<Group<T>> groups, Predicate<T> filter) {
		List<Group<T>> sorted = new ArrayList<>(groups);
		// Tri stable : locales d'abord, puis les liées par distance ; deux constructions à égale distance gardent leur ordre.
		sorted.sort(Comparator.comparing((Group<T> group) -> !group.local()).thenComparingDouble(Group::distance));
		List<T> out = new ArrayList<>();
		int linked = 0;
		for (Group<T> group : sorted) {
			if (out.size() >= MAX_CAMERAS) {
				break;
			}
			if (!group.local() && linked >= MAX_LINKED_CONSTRUCTIONS) {
				break;
			}
			List<Camera<T>> cameras = new ArrayList<>(group.cameras());
			cameras.sort(CAMERA_ORDER);
			boolean kept = false;
			for (Camera<T> camera : cameras) {
				if (out.size() >= MAX_CAMERAS) {
					break;
				}
				if (filter.test(camera.value())) {
					out.add(camera.value());
					kept = true;
				}
			}
			if (kept && !group.local()) {
				linked++;
			}
		}
		return out;
	}
}
