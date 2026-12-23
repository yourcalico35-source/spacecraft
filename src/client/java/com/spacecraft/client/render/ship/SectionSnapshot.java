package com.spacecraft.client.render.ship;

import com.spacecraft.paint.Paint;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Instantané immuable d'une section de vaisseau et de ses 26 voisines (P8 lot F1), pris sur le thread de rendu
 * ({@link ShipSection#copy()}) et lu par un fil de maillage : la tessellation d'un bloc lit ses voisins jusqu'à deux cases
 * (faces cachées, occlusion ambiante des coins), toujours dans ces 27 sections. Hors d'elles, de l'air.
 *
 * <p>Les copies sont partagées entre les sections d'une même passe ({@code copies}) : chaque section n'est copiée qu'une fois.
 */
final class SectionSnapshot {
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	/** Marque d'une section absente dans la table des copies d'une passe. */
	private static final ShipSection ABSENT = new ShipSection();

	private final long key;
	private final int sectionX;
	private final int sectionY;
	private final int sectionZ;
	private final @Nullable ShipSection[] sections = new ShipSection[27];
	private boolean painted;

	private SectionSnapshot(long key) {
		this.key = key;
		this.sectionX = SectionPos.x(key);
		this.sectionY = SectionPos.y(key);
		this.sectionZ = SectionPos.z(key);
	}

	/** Copie la section {@code key} et ses voisines (thread de rendu), en réutilisant les copies déjà faites de la passe. */
	static SectionSnapshot capture(long key, ShipBlockStorage storage, Long2ObjectOpenHashMap<ShipSection> copies) {
		SectionSnapshot snapshot = new SectionSnapshot(key);
		for (int dy = -1; dy <= 1; dy++) {
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					long neighbour = SectionPos.asLong(snapshot.sectionX + dx, snapshot.sectionY + dy, snapshot.sectionZ + dz);
					ShipSection copy = copies.get(neighbour);
					if (copy == null) {
						ShipSection live = storage.section(neighbour);
						copy = live == null || live.isEmpty() ? ABSENT : live.copy();
						copies.put(neighbour, copy);
					}
					snapshot.sections[index(dx, dy, dz)] = copy == ABSENT ? null : copy;
					snapshot.painted |= copy.hasPaint();
				}
			}
		}
		return snapshot;
	}

	private static int index(int dx, int dy, int dz) {
		return ((dy + 1) * 3 + (dz + 1)) * 3 + (dx + 1);
	}

	long key() {
		return key;
	}

	/** Section centrale (non vide : seules les sections non vides sont maillées). */
	ShipSection center() {
		ShipSection center = sections[index(0, 0, 0)];
		return center == null ? ABSENT : center;
	}

	/** État d'un bloc en coordonnées locales du vaisseau ; air hors des 27 sections. */
	BlockState getBlockState(int x, int y, int z) {
		int dx = (x >> 4) - sectionX;
		int dy = (y >> 4) - sectionY;
		int dz = (z >> 4) - sectionZ;
		if (dx < -1 || dx > 1 || dy < -1 || dy > 1 || dz < -1 || dz > 1) {
			return AIR;
		}
		ShipSection section = sections[index(dx, dy, dz)];
		return section == null ? AIR : section.get(x & 15, y & 15, z & 15);
	}

	/** Un bloc des 27 sections est-il peint ? */
	boolean painted() {
		return painted;
	}

	/** Peinture d'un bloc en coordonnées locales du vaisseau, dans les 27 sections. */
	int getPaint(int x, int y, int z) {
		int dx = (x >> 4) - sectionX;
		int dy = (y >> 4) - sectionY;
		int dz = (z >> 4) - sectionZ;
		if (dx < -1 || dx > 1 || dy < -1 || dy > 1 || dz < -1 || dz > 1) {
			return Paint.NONE;
		}
		ShipSection section = sections[index(dx, dy, dz)];
		return section == null ? Paint.NONE : section.getPaint(x & 15, y & 15, z & 15);
	}
}
