package com.spacecraft.combat;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;

/**
 * Index des entités vivantes d'un niveau par tronçon de 16³ (P9_DESIGN §8.3), refait une fois par pas de balles : un seul
 * parcours de la table des entités, puis chaque balle ne regarde que les tronçons de son segment (au lieu d'une requête
 * d'entités par balle). Une entité est rangée dans chaque tronçon que recoupe sa boîte.
 */
final class EntityIndex {
	private final Long2ObjectOpenHashMap<List<LivingEntity>> sections = new Long2ObjectOpenHashMap<>();

	static EntityIndex build(ServerLevel level) {
		EntityIndex index = new EntityIndex();
		for (Entity entity : level.getAllEntities()) {
			if (entity instanceof LivingEntity living && living.isAlive() && !living.isSpectator()) {
				AABB box = living.getBoundingBox();
				for (int x = SectionPos.blockToSectionCoord(box.minX); x <= SectionPos.blockToSectionCoord(box.maxX); x++) {
					for (int y = SectionPos.blockToSectionCoord(box.minY); y <= SectionPos.blockToSectionCoord(box.maxY); y++) {
						for (int z = SectionPos.blockToSectionCoord(box.minZ); z <= SectionPos.blockToSectionCoord(box.maxZ); z++) {
							index.sections.computeIfAbsent(SectionPos.asLong(x, y, z), key -> new ArrayList<>(2)).add(living);
						}
					}
				}
			}
		}
		return index;
	}

	boolean isEmpty() {
		return sections.isEmpty();
	}

	/** Entités dont un tronçon recoupe la boîte (une entité à cheval sur deux tronçons peut être vue deux fois). */
	void forEachNear(AABB box, Consumer<LivingEntity> action) {
		if (sections.isEmpty()) {
			return;
		}
		int x0 = SectionPos.blockToSectionCoord(box.minX);
		int x1 = SectionPos.blockToSectionCoord(box.maxX);
		int y0 = SectionPos.blockToSectionCoord(box.minY);
		int y1 = SectionPos.blockToSectionCoord(box.maxY);
		int z0 = SectionPos.blockToSectionCoord(box.minZ);
		int z1 = SectionPos.blockToSectionCoord(box.maxZ);
		for (int x = x0; x <= x1; x++) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					List<LivingEntity> list = sections.get(SectionPos.asLong(x, y, z));
					if (list != null) {
						for (LivingEntity entity : list) {
							if (entity.getBoundingBox().intersects(box)) {
								action.accept(entity);
							}
						}
					}
				}
			}
		}
	}
}
