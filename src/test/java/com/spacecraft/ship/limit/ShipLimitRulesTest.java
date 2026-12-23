package com.spacecraft.ship.limit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Limite de vaisseaux et de bases par joueur : lecture de la méta, règle de refus, compte sans doublon, propriétaire d'une base
 * commune, limite en usage ({@link ShipLimitRules}).
 */
class ShipLimitRulesTest {
	private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
	private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
	private static final UUID C = UUID.fromString("00000000-0000-0000-0000-00000000000c");
	private static final UUID D = UUID.fromString("00000000-0000-0000-0000-00000000000d");

	@Test
	void parseLimitReadsNonNegativeIntegers() {
		assertEquals(OptionalInt.of(8), ShipLimitRules.parseLimit("8"));
		assertEquals(OptionalInt.of(8), ShipLimitRules.parseLimit("  8 \t"), "espaces autour permis");
		assertEquals(OptionalInt.of(0), ShipLimitRules.parseLimit("0"), "0 : pas de limite");
		assertEquals(OptionalInt.of(Integer.MAX_VALUE), ShipLimitRules.parseLimit(Integer.toString(Integer.MAX_VALUE)));
	}

	@Test
	void parseLimitRejectsEverythingElse() {
		assertEquals(OptionalInt.empty(), ShipLimitRules.parseLimit(null));
		assertEquals(OptionalInt.empty(), ShipLimitRules.parseLimit(""));
		assertEquals(OptionalInt.empty(), ShipLimitRules.parseLimit("   "));
		assertEquals(OptionalInt.empty(), ShipLimitRules.parseLimit("-1"), "négatif");
		assertEquals(OptionalInt.empty(), ShipLimitRules.parseLimit("abc"));
		assertEquals(OptionalInt.empty(), ShipLimitRules.parseLimit("8.5"), "décimal");
		assertEquals(OptionalInt.empty(), ShipLimitRules.parseLimit("2147483648"), "dépassement d'entier");
		assertEquals(OptionalInt.empty(), ShipLimitRules.parseLimit("99999999999999999999"), "dépassement d'entier");
		assertEquals(OptionalInt.empty(), ShipLimitRules.parseLimit("+8"), "signe");
		assertEquals(OptionalInt.empty(), ShipLimitRules.parseLimit("8 vaisseaux"));
		assertEquals(OptionalInt.empty(), ShipLimitRules.parseLimit("٨"), "chiffre non ASCII");
	}

	@Test
	void refusesOnlyAtOrAboveALimit() {
		assertFalse(ShipLimitRules.refuses(0, false, 50), "0 : pas de limite");
		assertFalse(ShipLimitRules.refuses(3, true, 50), "exempté");
		assertFalse(ShipLimitRules.refuses(3, false, 2), "sous la limite");
		assertTrue(ShipLimitRules.refuses(3, false, 3), "limite atteinte");
		assertTrue(ShipLimitRules.refuses(3, false, 7), "au-dessus (grade perdu, limite baissée)");
	}

	@Test
	void tallyCountsWorldThenEachProvider() {
		ShipLimitRules.Tally tally = ShipLimitRules.tally(Set.of(A, B), List.of(List.of(C), List.of(D)));
		assertEquals(2, tally.world());
		assertEquals(List.of(1, 1), tally.external());
		assertEquals(4, tally.total());
	}

	@Test
	void aShipInTheWorldIsNotCountedAgainInAHangar() {
		// État transitoire (rangement ou sortie en cours) : le vaisseau est encore, ou déjà, dans le monde.
		ShipLimitRules.Tally tally = ShipLimitRules.tally(Set.of(A, B), List.of(List.of(B, C)));
		assertEquals(2, tally.world());
		assertEquals(List.of(1), tally.external());
		assertEquals(3, tally.total());
	}

	@Test
	void overlappingProvidersCountForTheFirst() {
		ShipLimitRules.Tally tally = ShipLimitRules.tally(Set.of(), List.of(List.of(A, B), List.of(B, C), List.of(A, A)));
		assertEquals(List.of(2, 1, 0), tally.external());
		assertEquals(3, tally.total());
	}

	@Test
	void nullsAreIgnored() {
		Set<UUID> world = new HashSet<>();
		world.add(A);
		world.add(null);
		List<Collection<UUID>> external = new ArrayList<>();
		external.add(null);
		external.add(Arrays.asList(null, B, null));
		ShipLimitRules.Tally tally = ShipLimitRules.tally(world, external);
		assertEquals(1, tally.world());
		assertEquals(List.of(0, 1), tally.external());
		assertEquals(2, tally.total());
	}

	@Test
	void noProviderMeansWorldOnly() {
		ShipLimitRules.Tally tally = ShipLimitRules.tally(Set.of(A), List.of());
		assertEquals(1, tally.total());
		assertTrue(tally.external().isEmpty());
	}

	@Test
	void basesAddToTheTotal() {
		ShipLimitRules.Tally tally = ShipLimitRules.tally(Set.of(A, B), 3, List.of(List.of(C)));
		assertEquals(2, tally.world());
		assertEquals(3, tally.bases());
		assertEquals(List.of(1), tally.external());
		assertEquals(6, tally.total());
		assertEquals(0, new ShipLimitRules.Tally(2, List.of(1)).bases(), "constructeur des vaisseaux seuls : aucune base");
		assertEquals(3, new ShipLimitRules.Tally(2, List.of(1)).total());
	}

	@Test
	void majorityOwnerTakesTheMostFunctionalBlocks() {
		assertEquals(Optional.of(A), ShipLimitRules.majorityOwner(Map.of(A, 3, B, 1), Optional.empty()));
		assertEquals(Optional.of(B), ShipLimitRules.majorityOwner(Map.of(A, 3, B, 4), Optional.of(A)), "plus de blocs : la base passe");
	}

	@Test
	void tieKeepsThePreviousOwner() {
		assertEquals(Optional.of(B), ShipLimitRules.majorityOwner(Map.of(A, 2, B, 2), Optional.of(B)), "ex æquo : il la garde");
		assertEquals(Optional.of(A), ShipLimitRules.majorityOwner(Map.of(A, 2, B, 2), Optional.of(C)),
			"précédent hors des ex æquo : le plus petit UUID");
		assertEquals(Optional.of(A), ShipLimitRules.majorityOwner(Map.of(B, 2, A, 2), Optional.empty()), "sans précédent : le plus petit UUID");
	}

	@Test
	void noPlacerMeansNoOwner() {
		assertEquals(Optional.empty(), ShipLimitRules.majorityOwner(Map.of(), Optional.of(A)));
		assertEquals(Optional.empty(), ShipLimitRules.majorityOwner(Map.of(A, 0), Optional.empty()));
	}

	@Test
	void limitsInUseOnceASettingOrARankSetsOne() {
		assertFalse(ShipLimitRules.limitsInUse(0, 0), "par défaut : aucun suivi");
		assertTrue(ShipLimitRules.limitsInUse(3, 0));
		assertTrue(ShipLimitRules.limitsInUse(0, 1));
	}
}
