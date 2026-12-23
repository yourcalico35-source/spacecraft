package com.spacecraft.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.util.function.Consumer;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.entity.Visibility;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accesseurs (sans changement de comportement) : écriture des entités d'un chunk ({@code storeChunkSections}, privée chez
 * vanilla, appelée par la sauvegarde automatique et au déchargement du chunk ; faux si ses entités sont encore en lecture), pour
 * {@code ShipSaves} (audit de sécurité du 2026-12-05, 3.H2) ; visibilité des entités de chaque chunk ({@code HIDDEN} par défaut),
 * pour {@code ShipTransfer#canArrive}.
 */
@Mixin(PersistentEntitySectionManager.class)
public interface PersistentEntitySectionManagerInvoker {
	@Invoker("storeChunkSections")
	boolean spacecraft$storeChunkSections(long chunkPos, Consumer<?> savedEntityVisitor);

	@Accessor("chunkVisibility")
	Long2ObjectMap<Visibility> spacecraft$chunkVisibility();
}
