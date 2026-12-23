package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/**
 * Fissures de bord gardées par un client (revue du chantier vanilla-armor, I1) : l'usure de bord ne se répare jamais, ses fissures ne
 * s'effacent qu'au remplacement du bloc ; elles sont donc bornées par vaisseau, les plus usées gardées, et indexées par bloc.
 */
class ShipCrackCacheTest {
	private static final int SHIP = 7;
	private static final int OTHER_SHIP = 8;

	private static Map<BlockPos, Integer> cracks(ShipCrackCache cache, int shipId) {
		Map<BlockPos, Integer> cracks = new HashMap<>();
		cache.forEach(shipId, (local, stage) -> cracks.put(local.immutable(), stage));
		return cracks;
	}

	/** Plafond par vaisseau : une fissure moins usée que toutes les gardées est ignorée, une plus usée remplace la moins usée. */
	@Test
	void capKeepsMostWornPerShip() {
		ShipCrackCache cache = new ShipCrackCache(4);
		for (int i = 0; i < 4; i++) {
			cache.accept(SHIP, -100 - i, new BlockPos(i, 0, 0), 3 + i);
		}
		cache.accept(SHIP, -200, new BlockPos(9, 0, 0), 2);
		assertEquals(4, cache.count(SHIP), "plafond tenu");
		assertTrue(!cracks(cache, SHIP).containsKey(new BlockPos(9, 0, 0)), "fissure moins usée gardée malgré le plafond");
		cache.accept(SHIP, -201, new BlockPos(10, 0, 0), 9);
		Map<BlockPos, Integer> kept = cracks(cache, SHIP);
		assertEquals(4, kept.size(), "plafond tenu après remplacement");
		assertEquals(9, kept.get(new BlockPos(10, 0, 0)), "fissure plus usée gardée");
		assertTrue(!kept.containsKey(new BlockPos(0, 0, 0)), "la moins usée (étape 3) aurait dû céder sa place");
		// Une fissure déjà gardée change d'étape sans rien évincer ; un autre vaisseau a son propre plafond.
		cache.accept(SHIP, -101, new BlockPos(1, 0, 0), 8);
		assertEquals(8, cracks(cache, SHIP).get(new BlockPos(1, 0, 0)), "étape mise à jour");
		assertEquals(4, cache.count(SHIP), "mise à jour sans éviction");
		for (int i = 0; i < 4; i++) {
			cache.accept(OTHER_SHIP, -300 - i, new BlockPos(0, i, 0), 1);
		}
		assertEquals(4, cache.count(OTHER_SHIP), "plafond propre à chaque vaisseau");
	}

	/**
	 * Usure indexée par (vaisseau, bloc) : deux identifiants de casseur pour le même bloc (collision de {@link VanillaWear#crackId},
	 * ou fissure renvoyée) ne font qu'une fissure ; l'effacement (−1) vise le bloc, quel que soit l'identifiant.
	 */
	@Test
	void wearIsIndexedByShipAndBlock() {
		ShipCrackCache cache = new ShipCrackCache(ShipCrackCache.DEFAULT_MAX_PER_SHIP);
		BlockPos local = new BlockPos(1, 2, 3);
		cache.accept(SHIP, -5_000_000, local, 2);
		cache.accept(SHIP, -6_000_000, local, 4);
		assertEquals(1, cache.count(SHIP), "même bloc : une seule fissure");
		assertEquals(4, cracks(cache, SHIP).get(local), "dernière étape reçue");
		// Même identifiant pour deux vaisseaux (collision) : deux fissures distinctes.
		cache.accept(OTHER_SHIP, -5_000_000, local, 6);
		assertEquals(1, cache.count(OTHER_SHIP), "autre vaisseau, même identifiant : sa propre fissure");
		cache.accept(SHIP, -7_000_000, local, -1);
		assertEquals(0, cache.count(SHIP), "effacée par position");
		assertEquals(1, cache.count(OTHER_SHIP), "l'autre vaisseau garde la sienne");
		assertTrue(!cache.ships().contains(SHIP) && cache.ships().contains(OTHER_SHIP), "vaisseaux fissurés");
	}

	/** Casse en cours d'un autre joueur (identifiant ≥ 0) : une par joueur, hors plafond, déplacée quand il change de bloc. */
	@Test
	void playerBreakingIsOnePerPlayer() {
		ShipCrackCache cache = new ShipCrackCache(1);
		cache.accept(SHIP, -1_000_001, new BlockPos(0, 0, 0), 5);
		cache.accept(SHIP, 42, new BlockPos(1, 0, 0), 2);
		cache.accept(SHIP, 42, new BlockPos(2, 0, 0), 3);
		Map<BlockPos, Integer> cracks = cracks(cache, SHIP);
		assertEquals(2, cracks.size(), "usure et casse du joueur");
		assertEquals(3, cracks.get(new BlockPos(2, 0, 0)), "casse du joueur suivie");
		cache.accept(SHIP, 42, new BlockPos(2, 0, 0), -1);
		assertEquals(1, cache.count(SHIP), "casse du joueur abandonnée ; l'usure reste");
	}

	/** Vaisseau déchargé chez le client : toutes ses fissures oubliées, celles des autres gardées. */
	@Test
	void forgetShipDropsOnlyItsCracks() {
		ShipCrackCache cache = new ShipCrackCache(ShipCrackCache.DEFAULT_MAX_PER_SHIP);
		cache.accept(SHIP, -1_000_001, new BlockPos(0, 0, 0), 5);
		cache.accept(SHIP, 42, new BlockPos(1, 0, 0), 2);
		cache.accept(OTHER_SHIP, -1_000_001, new BlockPos(0, 0, 0), 5);
		cache.forgetShip(SHIP);
		assertEquals(0, cache.count(SHIP), "vaisseau oublié");
		assertEquals(1, cache.count(OTHER_SHIP), "autre vaisseau gardé");
		cache.clear();
		assertEquals(0, cache.size(), "tout effacé");
	}
}
