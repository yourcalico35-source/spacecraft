package com.spacecraft.test.mixin;

import net.minecraft.world.level.chunk.storage.EntityStorage;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur des tests (sans changement de comportement) : fichiers de région des entités ({@code PersistenceGameTests} : lecture
 * brute d'un chunk, écritures en file comprises).
 */
@Mixin(EntityStorage.class)
public interface EntityStorageAccessor {
	@Accessor("simpleRegionStorage")
	SimpleRegionStorage spacecrafttest$simpleRegionStorage();
}
