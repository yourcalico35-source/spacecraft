package com.spacecraft.blueprint;

import com.spacecraft.paint.PaintSection;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Une grille d'un plan : la grille principale, ou une partie mobile ({@link BlueprintPart}). États normalisés et peintures dans le repère de
 * cette grille, coin minimal en (0, 0, 0) à la capture, et boîte des blocs. Immuable comme le plan, et lisible depuis n'importe quel fil : le
 * stockage n'est pas exposé hors des codecs du plan.
 */
public final class PlanGrid {
	private final ShipBlockStorage blocks;
	private final BoundingBox bounds;

	/** Garde {@code blocks} sans le recopier : l'appelant ne le modifie plus. */
	PlanGrid(ShipBlockStorage blocks) {
		this.blocks = blocks;
		BoundingBox box = blocks.bounds();
		this.bounds = box == null ? new BoundingBox(0, 0, 0, 0, 0, 0) : box;
	}

	public int blockCount() {
		return blocks.blockCount();
	}

	/** Sections de 16³ non vides. */
	public int sectionCount() {
		return blocks.sectionKeys().size();
	}

	/** Boîte des blocs, bornes comprises. */
	public BoundingBox bounds() {
		return bounds;
	}

	public BlockState getBlockState(BlockPos pos) {
		return blocks.getBlockState(pos);
	}

	public BlockState getBlockState(int x, int y, int z) {
		return blocks.getBlockState(x, y, z);
	}

	/** Peinture prévue ({@code Paint}, 0 : bloc non peint). */
	public int getPaint(int x, int y, int z) {
		return blocks.getPaint(x, y, z);
	}

	public int getPaint(BlockPos pos) {
		return blocks.getPaint(pos);
	}

	/** Un bloc au moins est-il peint ? */
	public boolean hasPaint() {
		return blocks.hasPaint();
	}

	public void forEachBlock(ShipBlockStorage.BlockVisitor visitor) {
		blocks.forEachBlock(visitor);
	}

	/** Blocs, pour les codecs du plan : à ne pas modifier. */
	ShipBlockStorage storage() {
		return blocks;
	}

	/** Peintures à écrire, vide si aucun bloc n'est peint (la clé n'est alors pas écrite). */
	Optional<Long2ObjectMap<PaintSection>> paint() {
		return blocks.hasPaint() ? Optional.of(blocks.paintSections()) : Optional.empty();
	}

	/** Même nombre de blocs et de sections, même boîte, mêmes peintures (critères de {@link BlueprintData#sameAs}). */
	boolean sameAs(PlanGrid other) {
		return blockCount() == other.blockCount() && sectionCount() == other.sectionCount() && bounds.equals(other.bounds) && samePaint(other);
	}

	private boolean samePaint(PlanGrid other) {
		Long2ObjectMap<PaintSection> mine = blocks.paintSections();
		Long2ObjectMap<PaintSection> theirs = other.blocks.paintSections();
		if (!mine.keySet().equals(theirs.keySet())) {
			return false;
		}
		for (Long2ObjectMap.Entry<PaintSection> entry : mine.long2ObjectEntrySet()) {
			if (!entry.getValue().contentEquals(theirs.get(entry.getLongKey()))) {
				return false;
			}
		}
		return true;
	}
}
