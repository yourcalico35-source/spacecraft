package com.spacecraft.test.mixin;

import net.minecraft.world.level.entity.EntityPersistentStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur des tests (sans changement de comportement) : stockage des entités d'un niveau ({@code PersistenceGameTests}, qui relit
 * ce qu'un redémarrage après un arrêt brutal trouverait sur disque).
 */
@Mixin(PersistentEntitySectionManager.class)
public interface EntityManagerStorageAccessor {
	@Accessor("permanentStorage")
	EntityPersistentStorage<?> spacecrafttest$permanentStorage();
}
