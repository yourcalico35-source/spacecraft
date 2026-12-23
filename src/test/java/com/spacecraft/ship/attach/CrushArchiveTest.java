package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Mémoires de l'écrasement gardées au départ d'un joueur ({@link CrushArchive}, onzième passage, M-10.5 ; douzième passage, M-11.5) :
 * une restauration qui ne rend rien laisse l'entrée telle quelle (même instance, rien d'alloué) ; une restauration partielle la
 * réécrit avec ce qui reste ; la dernière l'oublie. Une restauration au plus par tick ({@link HullView#restoreDue}).
 */
class CrushArchiveTest {
	static {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static final UUID PLAYER = new UUID(1L, 1L);
	private static final UUID SHIP_A = new UUID(2L, 1L);
	private static final UUID SHIP_B = new UUID(2L, 2L);

	@BeforeEach
	@AfterEach
	void clear() {
		CrushArchive.clear();
	}

	/** Vue d'un joueur écrasé par deux vaisseaux (identifiants 7 et 9 au départ). */
	private static HullView crushedView() {
		HullView view = new HullView();
		view.remember(7, HullPath.Crush.arrived(new Vec3(0.0, -1.0, 0.0)));
		view.remember(9, HullPath.Crush.of(HullPath.Crush.UNKNOWN));
		return view;
	}

	private static void save(HullView view, long tick) {
		Map<Integer, UUID> ships = Map.of(7, SHIP_A, 9, SHIP_B);
		CrushArchive.save(PLAYER, Level.OVERWORLD, tick, true, view, ships::get);
	}

	@Test
	void nothingRestoredRewritesNothing() {
		save(crushedView(), 100L);
		CrushArchive.Saved saved = CrushArchive.saved(PLAYER);
		assertNotNull(saved);
		assertEquals(2, saved.entries().size());
		HullView back = new HullView();
		// Aucun vaisseau chargé : à rendre plus tard, l'entrée intacte (même instance), la vue vide.
		for (long tick = 110L; tick < 120L; tick++) {
			assertTrue(CrushArchive.restore(PLAYER, Level.OVERWORLD, tick, back, uuid -> -1), "plus rien à rendre");
			assertSame(saved, CrushArchive.saved(PLAYER), "entrée réécrite sans rien rendre (tick " + tick + ")");
		}
		assertEquals(0, back.crushSize);
		// Le premier vaisseau chargé (identifiant 21) : rendu, l'entrée réécrite avec le second seul.
		Map<UUID, Integer> loaded = new HashMap<>();
		loaded.put(SHIP_A, 21);
		assertTrue(CrushArchive.restore(PLAYER, Level.OVERWORLD, 120L, back, uuid -> loaded.getOrDefault(uuid, -1)));
		CrushArchive.Saved rest = CrushArchive.saved(PLAYER);
		assertNotNull(rest);
		assertNotSame(saved, rest);
		assertEquals(1, rest.entries().size());
		assertEquals(SHIP_B, rest.entries().get(0).ship());
		assertTrue(back.hasCrush(21));
		// Rien de neuf : intacte.
		assertTrue(CrushArchive.restore(PLAYER, Level.OVERWORLD, 121L, back, uuid -> loaded.getOrDefault(uuid, -1)));
		assertSame(rest, CrushArchive.saved(PLAYER));
		// Le second : rendu, l'entrée oubliée.
		loaded.put(SHIP_B, 23);
		assertFalse(CrushArchive.restore(PLAYER, Level.OVERWORLD, 122L, back, uuid -> loaded.getOrDefault(uuid, -1)));
		assertNull(CrushArchive.saved(PLAYER));
		assertTrue(back.hasCrush(23));
		assertEquals(2, back.crushSize);
	}

	@Test
	void otherLevelOrExpiredIsForgotten() {
		save(crushedView(), 100L);
		assertFalse(CrushArchive.restore(PLAYER, Level.NETHER, 101L, new HullView(), uuid -> 1));
		assertNull(CrushArchive.saved(PLAYER), "autre niveau : oubliée");
		save(crushedView(), 100L);
		assertFalse(CrushArchive.restore(PLAYER, Level.OVERWORLD, 101L + AttachSettings.hullCrushMemoryTicks, new HullView(), uuid -> 1));
		assertNull(CrushArchive.saved(PLAYER), "expirée : oubliée");
	}

	/** Une restauration au plus par tick, quel que soit le nombre de vues ; la suivante au tick d'après. */
	@Test
	void atMostOneRestorePerTick() {
		save(crushedView(), 100L);
		HullView back = new HullView();
		back.restorePending = true;
		int[] restores = {0};
		for (long tick = 110L; tick < 113L; tick++) {
			for (int call = 0; call < 50; call++) {
				if (back.restorePending && back.restoreDue(tick)) {
					restores[0]++;
					back.restorePending = CrushArchive.restore(PLAYER, Level.OVERWORLD, tick, back, uuid -> -1);
				}
			}
			assertEquals((int) (tick - 109L), restores[0], "restaurations au tick " + tick);
		}
		assertTrue(back.restorePending);
	}
}
