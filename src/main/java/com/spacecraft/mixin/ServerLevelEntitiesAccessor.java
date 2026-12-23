package com.spacecraft.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur (sans changement de comportement) : gestionnaire des sections d'entités d'un niveau, privé chez vanilla. Sert à
 * {@code ShipSaves}, qui écrit tout de suite les entités d'un chunk touché par un assemblage ou un désassemblage (audit de
 * sécurité du 2026-12-05, 3.H2).
 */
@Mixin(ServerLevel.class)
public interface ServerLevelEntitiesAccessor {
	@Accessor("entityManager")
	PersistentEntitySectionManager<Entity> spacecraft$entityManager();
}
