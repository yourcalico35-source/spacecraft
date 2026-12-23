package com.spacecraft.content.block.armor.shape;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Pire cas des quads de tuiles des textures connectées, cuits à la demande ({@code ConnectedTileset}), pour les tests de budget. */
public final class ConnectedTileQuads {
	/** Jeux de tuiles : armure légère, armure lourde et vitre, chacune complète et endommagée. */
	public static final int SETS = 6;

	private ConnectedTileQuads() {
	}

	/**
	 * Tuiles que chaque polygone peut recevoir, toutes formes, orientations et voisinages confondus. Un côté sans arête compte toujours
	 * comme raccordé, une arête que nulle forme ne prolonge ne l'est jamais.
	 */
	public static Map<Integer, List<Integer>> reachable() {
		Map<Integer, List<Integer>> reachable = new HashMap<>();
		for (int g = 0; g < ShapeConnections.GEOMETRIES; g++) {
			for (int f = 0; f < ShapeConnections.faceCount(g); f++) {
				int polygon = ShapeConnections.polygon(g, f);
				if (reachable.containsKey(polygon)) {
					continue;
				}
				int always = 0;
				int never = 0;
				for (int side = 0; side < 4; side++) {
					ShapeConnections.Link link = ShapeConnections.surface(g, f).links()[side];
					if (link == null) {
						always |= ConnectedTiles.side(side);
					} else if (link.wanted() < 0) {
						never |= ConnectedTiles.side(side);
					}
				}
				List<Integer> tiles = new ArrayList<>();
				for (int index = 0; index < ConnectedTiles.COUNT; index++) {
					int mask = ConnectedTiles.mask(index);
					if ((mask & always) == always && (mask & never) == 0) {
						tiles.add(index);
					}
				}
				reachable.put(polygon, tiles);
			}
		}
		return reachable;
	}

	/** Quads d'un monde qui contiendrait chaque polygone avec chaque tuile qu'il peut recevoir ({@link #reachable}). */
	public static int worstCase() {
		int quads = 0;
		for (Map.Entry<Integer, List<Integer>> entry : reachable().entrySet()) {
			quads += entry.getValue().size() * ShapeConnections.polygonQuads(entry.getKey()).size();
		}
		return quads * SETS;
	}
}
