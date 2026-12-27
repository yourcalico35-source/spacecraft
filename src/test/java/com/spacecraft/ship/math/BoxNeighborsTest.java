package com.spacecraft.ship.math;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

/** Vaisseaux voisins d'après leurs boîtes ({@link BoxNeighbors}, audit de sécurité de la 0.3.0). */
class BoxNeighborsTest {
	/** Vaisseaux proches : comme la comparaison de toutes les boîtes deux à deux, bord exact compris. */
	@Test
	void nearShipsLikeEveryPairOfBoxes() {
		Random random = new Random(66);
		int found = 0;
		for (int trial = 0; trial < 500; trial++) {
			List<AABB> boxes = new ArrayList<>();
			int count = random.nextInt(12);
			for (int i = 0; i < count; i++) {
				// Coordonnées entières : les écarts d'exactement un bloc sont fréquents.
				double x = random.nextInt(24);
				double y = random.nextInt(12);
				double z = random.nextInt(24);
				boxes.add(new AABB(x, y, z, x + 1 + random.nextInt(5), y + 1 + random.nextInt(5), z + 1 + random.nextInt(5)));
			}
			boolean[] expected = new boolean[count];
			for (int i = 0; i < count; i++) {
				for (int j = i + 1; j < count; j++) {
					if (boxes.get(i).inflate(1.0).intersects(boxes.get(j))) {
						expected[i] = true;
						expected[j] = true;
					}
				}
			}
			assertArrayEquals(expected, BoxNeighbors.anyClose(boxes), "disposition " + trial);
			for (boolean near : expected) {
				found += near ? 1 : 0;
			}
		}
		assertTrue(found > 500, "dispositions utiles : " + found);
	}
}
