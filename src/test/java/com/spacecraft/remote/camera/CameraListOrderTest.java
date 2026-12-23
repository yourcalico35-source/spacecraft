package com.spacecraft.remote.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.remote.camera.CameraListOrder.Camera;
import com.spacecraft.remote.camera.CameraListOrder.Group;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/**
 * Ordre de la liste des caméras (REMOTE_CONTROL_DESIGN, complément D13 §2) : caméras locales d'abord, puis les constructions liées de la
 * plus proche à la plus lointaine, chacune par nom puis par position ; au plus {@value CameraListOrder#MAX_CAMERAS} caméras et
 * {@value CameraListOrder#MAX_LINKED_CONSTRUCTIONS} constructions liées, les locales comptées en premier ; filtre (droits) appliqué
 * dans l'ordre, et seulement tant qu'il reste de la place.
 */
class CameraListOrderTest {
	private static Camera<String> camera(String id, String name, int x) {
		return new Camera<>(id, name, new BlockPos(x, 0, 0), id);
	}

	private static Group<String> group(boolean local, double distance, String prefix, int count) {
		List<Camera<String>> cameras = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			cameras.add(camera(prefix + i, prefix, i));
		}
		return new Group<>(local, distance, cameras);
	}

	@Test
	void localsFirstThenLinkedByDistance() {
		List<String> order = CameraListOrder.order(List.of(
			new Group<>(false, 900.0, List.of(camera("far", "Toit", 0))),
			new Group<>(true, 0.0, List.of(camera("bow", "Proue", 0), camera("stern", "Poupe", 0))),
			new Group<>(false, 120.0, List.of(camera("near", "Quai", 0)))), value -> true);
		assertEquals(List.of("stern", "bow", "near", "far"), order);
	}

	@Test
	void eachConstructionByNameThenPosition() {
		List<String> order = CameraListOrder.order(List.of(new Group<>(false, 10.0, List.of(
			camera("b2", "beta", 2), camera("a", "Alpha", 9), camera("b1", "Beta", 1), new Camera<>("b1z", "Beta", new BlockPos(1, 0, 3), "b1z")))),
			value -> true);
		assertEquals(List.of("a", "b1", "b1z", "b2"), order, "nom sans casse, puis x, y, z");
	}

	@Test
	void atMostSixtyFourCamerasLocalsCountedFirst() {
		List<String> order = CameraListOrder.order(List.of(group(false, 50.0, "near", 30), group(true, 0.0, "local", 10),
			group(false, 80.0, "mid", 30), group(false, 99.0, "far", 30)), value -> true);
		assertEquals(CameraListOrder.MAX_CAMERAS, order.size());
		assertTrue(order.subList(0, 10).stream().allMatch(id -> id.startsWith("local")), "les 10 locales d'abord");
		assertEquals(30, order.stream().filter(id -> id.startsWith("near")).count());
		assertEquals(24, order.stream().filter(id -> id.startsWith("mid")).count(), "la place restante");
		assertTrue(order.stream().noneMatch(id -> id.startsWith("far")), "plus de place");
	}

	@Test
	void atMostSixteenLinkedConstructionsNearestFirst() {
		List<Group<String>> groups = new ArrayList<>();
		for (int i = 19; i >= 0; i--) {
			groups.add(group(false, 100.0 + i, "c" + i + "-", 1));
		}
		groups.add(group(true, 0.0, "local", 1));
		groups.add(group(true, 0.0, "seat", 1));
		List<String> order = CameraListOrder.order(groups, value -> true);
		assertEquals(2 + CameraListOrder.MAX_LINKED_CONSTRUCTIONS, order.size(), "les locales ne comptent pas parmi les 16");
		for (int i = 0; i < CameraListOrder.MAX_LINKED_CONSTRUCTIONS; i++) {
			assertEquals("c" + i + "-0", order.get(2 + i), "construction " + i);
		}
	}

	/** Filtre (droits) : une construction sans caméra retenue ne compte pas ; plus rien n'est examiné une fois la liste pleine. */
	@Test
	void filterAppliedInOrderAndOnlyWhileRoomIsLeft() {
		AtomicInteger asked = new AtomicInteger();
		List<Group<String>> groups = new ArrayList<>();
		groups.add(group(false, 1.0, "denied", 5));
		for (int i = 0; i < 20; i++) {
			groups.add(group(false, 10.0 + i, "g" + i + "-", 8));
		}
		List<String> order = CameraListOrder.order(groups, value -> {
			asked.incrementAndGet();
			return !value.startsWith("denied");
		});
		assertEquals(CameraListOrder.MAX_CAMERAS, order.size());
		assertEquals("g0-0", order.getFirst(), "la construction refusée ne prend pas de place");
		assertEquals(5 + CameraListOrder.MAX_CAMERAS, asked.get(), "rien d'examiné au-delà de la liste pleine");
	}
}
