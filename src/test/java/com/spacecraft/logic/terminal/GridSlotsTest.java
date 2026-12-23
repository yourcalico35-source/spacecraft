package com.spacecraft.logic.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Couleurs des grilles du terminal ({@link GridSlots}) : la grille de l'ancre en {@link GridSlots#ROOT}, les autres dans
 * l'ordre d'apparition ; emplacements stables quand l'ordre de parcours change, quand une grille part puis revient, jamais
 * redonnés ; grille du monde reconnue après reconstruction par ses blocs témoins (identifiant court inchangé, calculé une
 * fois) ; scission : la seconde moitié prend un nouvel emplacement ; mémoire bornée.
 */
class GridSlotsTest {
	private static final UUID BASE = UUID.fromString("00000000-0000-0000-0000-000000000001");
	private static final UUID SHIP_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
	private static final UUID SHIP_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
	private static final UUID SHIP_C = UUID.fromString("00000000-0000-0000-0000-00000000000c");

	private static GridSlots.Grid ship(UUID id) {
		return GridSlots.Grid.ship(id);
	}

	/** Grille du monde de ces blocs (témoins : les premiers), identifiant court : le plus petit ; {@code tags} compte les calculs. */
	private static GridSlots.Grid world(AtomicInteger tags, long... ids) {
		LongOpenHashSet set = new LongOpenHashSet(ids);
		return GridSlots.Grid.world(Arrays.copyOf(ids, Math.min(ids.length, GridSlots.WITNESSES)), set::contains, () -> {
			tags.incrementAndGet();
			return Arrays.stream(ids).min().orElse(0L);
		});
	}

	private static GridSlots.Grid world(long... ids) {
		return world(new AtomicInteger(), ids);
	}

	private static List<Integer> indices(List<GridSlots.Slot> slots) {
		return slots.stream().map(GridSlots.Slot::index).toList();
	}

	@Test
	void rootFirstThenOrderOfAppearance() {
		GridSlots slots = new GridSlots();
		assertEquals(List.of(GridSlots.ROOT, 1, 2), indices(slots.assign(List.of(ship(BASE), ship(SHIP_A), ship(SHIP_B)))));
		// Même construction, parcours dans un autre ordre : chaque grille garde son emplacement.
		assertEquals(List.of(GridSlots.ROOT, 2, 1), indices(slots.assign(List.of(ship(BASE), ship(SHIP_B), ship(SHIP_A)))));
	}

	@Test
	void slotsSurviveDisconnectAndAreNeverReused() {
		GridSlots slots = new GridSlots();
		slots.assign(List.of(ship(BASE), ship(SHIP_A), ship(SHIP_B)));
		// A se déconnecte : B garde le sien.
		assertEquals(List.of(GridSlots.ROOT, 2), indices(slots.assign(List.of(ship(BASE), ship(SHIP_B)))));
		// C arrive pendant l'absence de A : nouvel emplacement, pas celui de A.
		assertEquals(List.of(GridSlots.ROOT, 2, 3), indices(slots.assign(List.of(ship(BASE), ship(SHIP_B), ship(SHIP_C)))));
		// A revient : sa couleur d'avant.
		assertEquals(List.of(GridSlots.ROOT, 3, 1), indices(slots.assign(List.of(ship(BASE), ship(SHIP_C), ship(SHIP_A)))));
		assertEquals(4, slots.nextSlot());
	}

	@Test
	void anchorShipIsWhiteAndBaseTakesAColor() {
		// Terminal ouvert depuis le vaisseau : il est blanc, la base du monde prend le premier emplacement.
		GridSlots slots = new GridSlots();
		List<GridSlots.Slot> assigned = slots.assign(List.of(ship(SHIP_A), world(5L, 6L, 7L), ship(SHIP_B)));
		assertEquals(List.of(GridSlots.ROOT, 1, 2), indices(assigned));
		assertEquals(0L, assigned.getFirst().tag(), "vaisseau : pas d'identifiant court");
		assertEquals(5L, assigned.get(1).tag(), "grille du monde : plus petit identifiant de ses blocs");
	}

	@Test
	void rebuiltWorldGridKeepsSlotAndTag() {
		GridSlots slots = new GridSlots();
		AtomicInteger tags = new AtomicInteger();
		slots.assign(List.of(ship(SHIP_A), world(tags, 40L, 41L, 42L, 43L, 44L), ship(SHIP_B)));
		// Reconstruite (bloc ajouté, deux témoins cassés) : un témoin suffit, même emplacement et même identifiant court.
		List<GridSlots.Slot> rebuilt = slots.assign(List.of(ship(SHIP_A), ship(SHIP_B), world(tags, 3L, 42L, 45L)));
		assertEquals(List.of(GridSlots.ROOT, 2, 1), indices(rebuilt));
		assertEquals(40L, rebuilt.get(2).tag(), "identifiant court tiré à la première vue");
		assertEquals(1, tags.get(), "identifiant court calculé une seule fois");
		// Les témoins suivent la grille : un bloc d'avant tous cassés, elle est encore reconnue par ceux de l'instantané précédent.
		assertEquals(1, slots.assign(List.of(ship(SHIP_A), world(tags, 3L, 99L))).get(1).index());
	}

	@Test
	void splitWorldGridGivesSecondHalfANewSlot() {
		GridSlots slots = new GridSlots();
		slots.assign(List.of(ship(SHIP_A), world(1L, 2L, 3L, 4L)));
		List<GridSlots.Slot> split = slots.assign(List.of(ship(SHIP_A), world(1L, 2L), world(3L, 4L)));
		assertEquals(List.of(GridSlots.ROOT, 1, 2), indices(split));
		assertEquals(3L, split.get(2).tag(), "nouvelle grille : son propre identifiant court");
	}

	@Test
	void worldRootKeepsTagAndNeverLendsItsSlot() {
		GridSlots slots = new GridSlots();
		AtomicInteger tags = new AtomicInteger();
		List<GridSlots.Slot> first = slots.assign(List.of(world(tags, 10L, 11L, 12L), ship(SHIP_A)));
		assertEquals(List.of(GridSlots.ROOT, 1), indices(first));
		// La base se scinde : la partie de l'ancre reste blanche (même identifiant court) ; l'autre, qui porte d'anciens témoins
		// de la base, n'est pas blanche pour autant.
		List<GridSlots.Slot> split = slots.assign(List.of(world(tags, 10L, 13L), ship(SHIP_A), world(tags, 11L, 12L)));
		assertEquals(List.of(GridSlots.ROOT, 1, 2), indices(split));
		assertEquals(10L, split.getFirst().tag());
		assertEquals(11L, split.get(2).tag());
		assertEquals(2, tags.get());
	}

	@Test
	void twoGridsOfOneSnapshotNeverShareASlot() {
		GridSlots slots = new GridSlots();
		List<GridSlots.Slot> assigned = slots.assign(List.of(ship(BASE), world(1L), world(1L), ship(SHIP_A), ship(SHIP_A)));
		assertEquals(5, assigned.stream().map(GridSlots.Slot::index).distinct().count(), "emplacements distincts : " + assigned);
	}

	@Test
	void memoryIsBounded() {
		GridSlots slots = new GridSlots();
		slots.assign(List.of(ship(BASE), ship(SHIP_A)));
		for (int i = 0; i < GridSlots.MAX_KNOWN * 2; i++) {
			slots.assign(List.of(ship(BASE), ship(SHIP_A), ship(new UUID(7L, i))));
		}
		assertTrue(slots.known() <= GridSlots.MAX_KNOWN + 3, "grilles retenues : " + slots.known());
		List<GridSlots.Slot> last = slots.assign(List.of(ship(BASE), ship(SHIP_A), ship(new UUID(8L, 0L))));
		assertEquals(1, last.get(1).index(), "grille toujours présente : même emplacement");
		assertNotEquals(1, last.get(2).index());
		List<Integer> seen = new ArrayList<>(indices(last));
		assertEquals(seen.stream().distinct().count(), seen.size());
	}
}
