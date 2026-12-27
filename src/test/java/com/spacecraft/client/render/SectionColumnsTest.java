package com.spacecraft.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.core.SectionPos;
import org.junit.jupiter.api.Test;

/**
 * Règle du raccourci M25 ({@link SectionColumns#inPlace}) contre le vrai stockage vanilla (les mixins ne sont pas chargés sous JUnit :
 * {@code repositionCenter} y est le chemin vanilla) : une colonne est « en place » exactement quand vanilla n'y change aucune
 * section. L'état après le mixin lui-même est comparé en jeu par {@code SectionRepositionClientGameTest}.
 */
class SectionColumnsTest {
	private static final int MIN_Y = -3;
	private static final int MAX_Y = 4;

	/** Section d'une colonne de la grille : compte ses déplacements. */
	private static final class Section implements RotatingSectionStorage.Value {
		private long node;
		private int moves;

		Section(long node) {
			this.node = node;
		}

		@Override
		public void setSectionNode(long sectionNode) {
			node = sectionNode;
			moves++;
		}

		@Override
		public long getSectionNode() {
			return node;
		}
	}

	@Test
	void columnsInPlaceAreExactlyTheOnesVanillaLeavesAlone() {
		SplittableRandom random = new SplittableRandom(26_12_25);
		for (int radius : new int[] {2, 5, 13}) {
			List<Section> sections = new ArrayList<>();
			RotatingSectionStorage<Section> storage = new RotatingSectionStorage<>(radius, MIN_Y, MAX_Y, (index, node) -> {
				Section section = new Section(node);
				sections.add(section);
				return section;
			});
			SectionPos center = SectionPos.of(random.nextInt(-90_000, 90_000), 0, random.nextInt(-90_000, 90_000));
			storage.repositionCenter(center);
			int kept = 0;
			int moved = 0;
			for (int step = 0; step < 400; step++) {
				SectionPos next = switch (random.nextInt(5)) {
					case 0 -> SectionPos.of(center.x(), center.y() + random.nextInt(-40, 41), center.z());
					case 1 -> SectionPos.of(center.x() + random.nextInt(-1, 2), center.y(), center.z());
					case 2 -> SectionPos.of(center.x() + random.nextInt(-1, 2), center.y() + 1, center.z() + random.nextInt(-1, 2));
					case 3 -> SectionPos.of(center.x() + random.nextInt(-3 * radius, 3 * radius + 1), 0, center.z() + random.nextInt(-3, 4));
					default -> SectionPos.of(random.nextInt(-1_875_000, 1_875_000), 0, random.nextInt(-1_875_000, 1_875_000));
				};
				sections.forEach(section -> section.moves = 0);
				storage.repositionCenter(next);
				for (int x = next.x() - radius; x <= next.x() + radius; x++) {
					for (int z = next.z() - radius; z <= next.z() + radius; z++) {
						boolean inPlace = SectionColumns.inPlace(center, radius, x, z);
						for (int y = MIN_Y; y <= MAX_Y; y++) {
							assertEquals(inPlace ? 0 : 1, storage.getValue(x, y, z).moves, "colonne (" + x + ", " + z + "), de " + center + " à " + next);
						}
						kept += inPlace ? 1 : 0;
						moved += inPlace ? 0 : 1;
					}
				}
				center = next;
			}
			assertTrue(kept > 0 && moved > 0, "les deux cas sont essayés : " + kept + " en place, " + moved + " déplacées");
		}
	}

	@Test
	void aHeightChangeMovesNothing() {
		SectionPos center = SectionPos.of(-7, 3, 12);
		for (int x = -7 - 13; x <= -7 + 13; x++) {
			for (int z = 12 - 13; z <= 12 + 13; z++) {
				assertTrue(SectionColumns.inPlace(center, 13, x, z));
			}
		}
	}

	/** Stockage jamais placé : aucune colonne n'est en place, même là où la zone autour de {@code Integer.MIN_VALUE} déborde. */
	@Test
	void nothingIsInPlaceBeforeTheFirstPlacement() {
		SectionPos never = SectionPos.of(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE);
		for (int x : new int[] {0, -13, Integer.MIN_VALUE, Integer.MIN_VALUE + 5, Integer.MAX_VALUE, Integer.MAX_VALUE - 5}) {
			assertFalse(SectionColumns.inPlace(never, 13, x, x));
			assertFalse(SectionColumns.inPlace(SectionPos.of(x, 0, Integer.MIN_VALUE), 13, x, Integer.MIN_VALUE));
		}
	}
}
