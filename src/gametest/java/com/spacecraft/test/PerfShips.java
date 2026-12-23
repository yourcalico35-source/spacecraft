package com.spacecraft.test;

import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Vaisseaux de référence des bancs de performance P8 (lot F : rendu client ; serveur : contenu réseau), en coordonnées
 * locales à partir de (0, 0, 0). Contenu déterministe.
 */
public final class PerfShips {
	/** Nombre de blocs de {@link #hull5000()}. */
	public static final int HULL_BLOCKS = 5000;
	/** Dimensions de la coque de {@link #hull5000()}. */
	public static final int HULL_X = 24;
	public static final int HULL_Y = 12;
	public static final int HULL_Z = 32;

	private PerfShips() {
	}

	/**
	 * 1 000 blocs : cube 10 × 10 × 10 en couches alternées armure légère / verre (référence de P2a : 1 500 quads visibles).
	 */
	public static ShipBlockStorage cube1000() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		BlockState glass = Blocks.GLASS.defaultBlockState();
		for (int y = 0; y < 10; y++) {
			for (int z = 0; z < 10; z++) {
				for (int x = 0; x < 10; x++) {
					storage.setBlockState(x, y, z, y % 2 == 0 ? armor : glass);
				}
			}
		}
		return storage;
	}

	/**
	 * 5 000 blocs : coque creuse 24 × 12 × 32 en armure légère, hublots de verre sur les flancs, verrière de vitrail bleu sur
	 * le toit ; à l'intérieur, deux ponts (armure légère), deux cloisons longitudinales et trois transversales (armure lourde)
	 * qui découpent des compartiments, et des piliers de verre jusqu'à 5 000 blocs exactement. Les trois couches de rendu
	 * (solide, découpée, translucide) sont présentes et beaucoup de faces intérieures sont visibles.
	 */
	public static ShipBlockStorage hull5000() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState light = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		BlockState heavy = ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState();
		BlockState glass = Blocks.GLASS.defaultBlockState();
		BlockState stained = Blocks.STAINED_GLASS.pick(DyeColor.LIGHT_BLUE).defaultBlockState();
		for (int y = 0; y < HULL_Y; y++) {
			for (int z = 0; z < HULL_Z; z++) {
				for (int x = 0; x < HULL_X; x++) {
					boolean shell = x == 0 || x == HULL_X - 1 || y == 0 || y == HULL_Y - 1 || z == 0 || z == HULL_Z - 1;
					BlockState state = null;
					if (shell) {
						state = light;
						if ((x == 0 || x == HULL_X - 1) && (y == 4 || y == 5) && z % 4 == 2) {
							state = glass;
						} else if (y == HULL_Y - 1 && x >= 8 && x <= 15 && z >= 4 && z <= 27) {
							state = stained;
						}
					} else if (y == 3 || y == 7) {
						state = light;
					} else if (x == 8 || x == 16 || z == 8 || z == 16 || z == 24) {
						// Portes de 2 × 2 dans les cloisons, au pont inférieur.
						boolean door = y >= 1 && y <= 2 && ((x == 8 || x == 16) ? z % 8 == 4 || z % 8 == 5 : x % 8 == 4 || x % 8 == 5);
						state = door ? null : heavy;
					}
					if (state != null) {
						storage.setBlockState(x, y, z, state);
					}
				}
			}
		}
		// Piliers de verre dans les compartiments, jusqu'au compte exact.
		outer:
		for (int z = 2; z < HULL_Z - 1; z += 3) {
			for (int x = 2; x < HULL_X - 1; x += 3) {
				for (int y = 1; y < HULL_Y - 1; y++) {
					if (storage.blockCount() >= HULL_BLOCKS) {
						break outer;
					}
					if (storage.getBlockState(x, y, z).isAir()) {
						storage.setBlockState(x, y, z, glass);
					}
				}
			}
		}
		if (storage.blockCount() != HULL_BLOCKS) {
			throw new IllegalStateException("vaisseau de référence : " + storage.blockCount() + " blocs au lieu de " + HULL_BLOCKS);
		}
		return storage;
	}

	/** Copie indépendante (un stockage ne doit pas être partagé entre deux vaisseaux). */
	public static ShipBlockStorage copy(ShipBlockStorage source) {
		ShipBlockStorage copy = new ShipBlockStorage();
		source.forEachBlock((x, y, z, state) -> copy.setBlockState(x, y, z, state));
		return copy;
	}
}
