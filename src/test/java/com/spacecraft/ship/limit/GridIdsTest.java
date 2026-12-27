package com.spacecraft.ship.limit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Identifiants des grilles d'un joueur ({@link GridIds}) : 8 caractères, allongés seulement s'ils sont ambigus. */
class GridIdsTest {
	private static final UUID A = UUID.fromString("0a1b2c3d-1111-4000-8000-000000000001");
	private static final UUID B = UUID.fromString("ffeeddcc-1111-4000-8000-000000000002");
	/** Même début que {@link #A} jusqu'au premier caractère du deuxième groupe. */
	private static final UUID A_NEAR = UUID.fromString("0a1b2c3d-2111-4000-8000-000000000003");
	private static final UUID A_NEARER = UUID.fromString("0a1b2c3d-1119-4000-8000-000000000004");

	@Test
	void eightCharactersWhenUnambiguous() {
		assertEquals(Map.of(A, "0a1b2c3d", B, "ffeeddcc"), GridIds.ofShips(List.of(A, B), List.of()));
	}

	@Test
	void longerOnlyForTheAmbiguousOnesAndNeverEndingWithADash() {
		assertEquals(Map.of(A, "0a1b2c3d-1", A_NEAR, "0a1b2c3d-2", B, "ffeeddcc"), GridIds.ofShips(List.of(B, A_NEAR, A), List.of()));
		assertEquals(Map.of(A, "0a1b2c3d-1111", A_NEARER, "0a1b2c3d-1119"), GridIds.ofShips(List.of(A, A_NEARER), List.of()));
	}

	@Test
	void neverTheNumberOfABase() {
		UUID digits = UUID.fromString("12345678-9abc-4000-8000-000000000005");
		String id = GridIds.ofShips(List.of(digits), List.of(12345678L)).get(digits);
		assertEquals("12345678-9", id);
		assertEquals(new GridIds.Target.Base(12345678L), GridIds.find("12345678", List.of(digits), List.of(12345678L)).target());
		assertEquals(new GridIds.Target.Ship(digits), GridIds.find(id, List.of(digits), List.of(12345678L)).target());
	}

	@Test
	void findsByNumberPrefixOrWholeUuid() {
		List<UUID> ships = List.of(A, B);
		List<Long> bases = List.of(3L, 12L);
		assertEquals(new GridIds.Target.Base(12L), GridIds.find("12", ships, bases).target());
		assertNull(GridIds.find("1", ships, bases).target(), "début d'un numéro de base");
		assertEquals(new GridIds.Target.Ship(B), GridIds.find("FFEEDDCC", ships, bases).target());
		assertEquals(new GridIds.Target.Ship(A), GridIds.find(A.toString(), ships, bases).target());
		assertNull(GridIds.find("0a1b2c3", ships, bases).target(), "sept caractères");
		assertNull(GridIds.find("", ships, bases).target());
	}

	@Test
	void ambiguousPrefixDesignatesNothing() {
		GridIds.Match match = GridIds.find("0a1b2c3d", List.of(A, A_NEAR), List.of());
		assertNull(match.target());
		assertTrue(match.ambiguous());
		assertFalse(GridIds.find("0a1b2c3d", List.of(A, B), List.of()).ambiguous());
	}

	/** Chaque identifiant montré retrouve sa grille, même parmi des UUID très proches. */
	@Test
	void everyShownIdFindsItsShip() {
		Random random = new Random(7L);
		List<UUID> ships = new ArrayList<>();
		for (int i = 0; i < 300; i++) {
			long high = 0x12345678_00004000L | (long) random.nextInt(1 << 12) << 16;
			ships.add(new UUID(high, 0x8000000000000000L | random.nextInt(4)));
		}
		List<UUID> distinct = ships.stream().distinct().toList();
		Map<UUID, String> ids = GridIds.ofShips(distinct, List.of(12345678L));
		assertEquals(distinct.size(), ids.values().stream().distinct().count());
		ids.forEach((ship, id) -> assertEquals(new GridIds.Target.Ship(ship), GridIds.find(id, distinct, List.of(12345678L)).target(), id));
	}
}
