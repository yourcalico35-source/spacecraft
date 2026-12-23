package com.spacecraft.pressure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** Souffle de décompression (P7 étape 9), partie pure : impulsion bornée, champ d'écoulement, intensité, durée. */
class DecompressionTest {
	private static final double EPS = 1.0e-12;

	private static LongArrayList breach(BlockPos inside, BlockPos outside) {
		LongArrayList list = new LongArrayList();
		list.add(inside.asLong());
		list.add(outside.asLong());
		return list;
	}

	private static LongOpenHashSet box(int x0, int y0, int z0, int x1, int y1, int z1) {
		LongOpenHashSet cells = new LongOpenHashSet();
		for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
			cells.add(pos.asLong());
		}
		return cells;
	}

	@Test
	void impulseIsBoundedAlongTheDirection() {
		Vec3 east = new Vec3(1.0, 0.0, 0.0);
		assertEquals(0.08, Decompression.impulse(Vec3.ZERO, east, 0.08, 1.0).x, EPS);
		// Déjà près de la borne : seulement le reste.
		assertEquals(0.05, Decompression.impulse(new Vec3(0.95, 0.0, 0.0), east, 0.08, 1.0).x, 1.0e-9);
		// À la borne ou au-delà : rien.
		assertSame(Vec3.ZERO, Decompression.impulse(new Vec3(1.0, 0.0, 0.0), east, 0.08, 1.0));
		assertSame(Vec3.ZERO, Decompression.impulse(new Vec3(3.0, 0.0, 0.0), east, 0.08, 1.0));
		// Une vitesse transverse ne réduit pas la poussée et n'est jamais touchée.
		Vec3 push = Decompression.impulse(new Vec3(0.0, 0.0, 2.0), east, 0.08, 1.0);
		assertEquals(0.08, push.x, EPS);
		assertEquals(0.0, push.z, EPS);
		// Une entité qui s'éloigne de la brèche est ramenée, toujours par pas de 0,08 au plus.
		assertEquals(0.08, Decompression.impulse(new Vec3(-0.5, 0.0, 0.0), east, 0.08, 1.0).x, EPS);
		// Accélération nulle ou direction nulle : rien.
		assertSame(Vec3.ZERO, Decompression.impulse(Vec3.ZERO, east, 0.0, 1.0));
		assertSame(Vec3.ZERO, Decompression.impulse(Vec3.ZERO, Vec3.ZERO, 0.08, 1.0));
	}

	/** Douze ticks de souffle à pleine intensité ne portent jamais une entité au-delà de la borne, quelle que soit sa vitesse. */
	@Test
	void cumulatedBlowoutNeverExceedsTheBound() {
		Vec3 dir = new Vec3(0.6, 0.0, 0.8);
		for (double start = -2.0; start <= 2.0; start += 0.25) {
			Vec3 velocity = dir.scale(start);
			for (int tick = 0; tick < 12; tick++) {
				velocity = velocity.add(Decompression.impulse(velocity, dir, 0.3, 1.0));
			}
			assertTrue(velocity.dot(dir) <= Math.max(1.0, start) + 1.0e-9, "départ " + start + " : " + velocity);
		}
	}

	@Test
	void straightRoomPointsAtTheBreach() {
		// Couloir de x = 0 à 4, brèche à l'est (4 → 5).
		Decompression d = new Decompression(box(0, 0, 0, 4, 0, 0), breach(new BlockPos(4, 0, 0), new BlockPos(5, 0, 0)), 1.0F, 12);
		Vec3 dir = d.direction(0.5, 0.5, 0.5);
		assertEquals(1.0, dir.x, 1.0e-9);
		assertEquals(0.0, dir.y, 1.0e-9);
		assertTrue(d.contains(BlockPos.asLong(2, 0, 0)));
		assertFalse(d.contains(BlockPos.asLong(5, 0, 0)));
		// Sur la case intérieure de la brèche : vers la case extérieure.
		assertEquals(1.0, d.direction(4.5, 0.5, 0.5).x, 1.0e-9);
	}

	/**
	 * Garde de hauteur (P6c §D.3) : {@code BlockPos#asLong} code y sur 12 bits, une entité 4096 blocs sous une case de la
	 * région (vide d'une tranche de l'espace, hors de sa hauteur de construction) aurait la même clé ; elle n'est pas soufflée,
	 * et la direction depuis un point hors de la région vise la brèche sans passer par une clé repliée.
	 */
	@Test
	void entitiesOutsideTheBuildHeightAreNeverInTheRegion() {
		Decompression d = new Decompression(box(0, 0, 0, 4, 0, 0), breach(new BlockPos(4, 0, 0), new BlockPos(5, 0, 0)), 1.0F, 12);
		assertEquals(BlockPos.asLong(2, 0, 0), BlockPos.asLong(2, -4096, 0), "repli de l'emballage");
		assertTrue(d.containsEntityAt(2.5, 0.0, 0.5, 1.8));
		assertFalse(d.containsEntityAt(2.5, -4096.0, 0.5, 1.8), "entité 4096 blocs plus bas");
		assertFalse(d.containsEntityAt(2.5, 4096.0, 0.5, 1.8), "entité 4096 blocs plus haut");
		Vec3 up = d.direction(5.5, -4095.5, 0.5);
		assertEquals(1.0, up.y, 1.0e-6, "vers la brèche, tout droit vers le haut : " + up);
	}

	/**
	 * Pièce en L : couloir nord-sud (x = 0, z de 0 à 4) puis couloir est-ouest (z = 4, x de 0 à 4), brèche au bout est. Depuis le
	 * fond du premier couloir, l'entité est poussée vers le coin (+z), pas en ligne droite vers la brèche à travers la paroi.
	 */
	@Test
	void flowFieldTurnsTheCorner() {
		LongOpenHashSet cells = box(0, 0, 0, 0, 0, 4);
		cells.addAll(box(0, 0, 4, 4, 0, 4));
		Decompression d = new Decompression(cells, breach(new BlockPos(4, 0, 4), new BlockPos(5, 0, 4)), 1.0F, 12);
		Vec3 dir = d.direction(0.5, 0.5, 0.5);
		assertTrue(dir.z > 0.99, "direction depuis le fond du couloir : " + dir);
		Vec3 straight = new Vec3(5.0, 0.0, 4.0).normalize();
		assertTrue(dir.dot(straight) < 0.9, "poussée en ligne droite à travers la paroi : " + dir);
		Vec3 atCorner = d.direction(0.5, 0.5, 4.5);
		assertTrue(atCorner.x > 0.99, "direction au coin : " + atCorner);
	}

	/**
	 * Trou du toit (graine exposée) : la case extérieure fait partie de la région. Le champ ne la fait jamais pointer vers
	 * l'intérieur ; une entité dans le trou continue vers le dehors (+y), une entité dans la pièce vise le trou.
	 */
	@Test
	void holeInsideTheRegionKeepsPointingOut() {
		LongOpenHashSet cells = box(0, 0, 0, 2, 2, 2);
		cells.add(BlockPos.asLong(1, 3, 1));
		Decompression d = new Decompression(cells, breach(new BlockPos(1, 2, 1), new BlockPos(1, 3, 1)), 1.0F, 12);
		Vec3 inHole = d.direction(1.5, 3.2, 1.5);
		assertEquals(1.0, inHole.y, 1.0e-9);
		Vec3 below = d.direction(1.5, 0.5, 1.5);
		assertTrue(below.y > 0.99, "sous le trou : " + below);
		Vec3 corner = d.direction(0.5, 0.5, 0.5);
		assertTrue(corner.y > 0.3 && corner.dot(new Vec3(1.0, 2.5, 1.0).normalize()) > 0.5, "depuis un coin : " + corner);
	}

	@Test
	void strengthDecaysLinearlyAndEnds() {
		Decompression d = new Decompression(box(0, 0, 0, 1, 1, 1), breach(new BlockPos(1, 0, 0), new BlockPos(2, 0, 0)), 0.5F, 4);
		assertTrue(d.firstTick());
		assertEquals(0.5F, d.strength(), 1.0e-6F);
		assertTrue(d.advance());
		assertFalse(d.firstTick());
		assertEquals(0.375F, d.strength(), 1.0e-6F);
		assertTrue(d.advance());
		assertTrue(d.advance());
		assertEquals(0.125F, d.strength(), 1.0e-6F);
		assertFalse(d.advance());
		// Intensité bornée à [0, 1].
		assertEquals(1.0F, new Decompression(box(0, 0, 0, 0, 0, 0), breach(BlockPos.ZERO, new BlockPos(1, 0, 0)), 3.0F, 1).strength(), 1.0e-6F);
	}

	@Test
	void entityCellsAndBounds() {
		Decompression d = new Decompression(box(0, 0, 0, 2, 2, 2), breach(new BlockPos(2, 1, 1), new BlockPos(3, 1, 1)), 1.0F, 12);
		assertTrue(d.containsEntityAt(1.5, 0.0, 1.5, 1.8));
		assertFalse(d.containsEntityAt(5.5, 0.0, 1.5, 1.8));
		// Pieds sous la région (dans le plancher), centre dedans : soufflée.
		assertTrue(d.containsEntityAt(1.5, -0.5, 1.5, 1.8));
		assertEquals(0.0, d.bounds().minX, EPS);
		assertEquals(4.0, d.bounds().maxX, EPS);
		assertEquals(1.0, d.breachDirection(0).x, EPS);
		assertThrows(IllegalArgumentException.class, () -> new Decompression(box(0, 0, 0, 1, 1, 1), new LongArrayList(), 1.0F, 12));
	}
}
