package com.spacecraft.mixin;

import com.spacecraft.registry.ModEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * C34 (audit de sécurité de la 0.3.0) : {@code BeehiveBlockEntity.Occupant#createEntity} (HEAD, annulable). Une ruche posée depuis un
 * objet garde les occupants que celui-ci déclare, de n'importe quel type, et les crée sous la raison {@code LOAD}, que {@link
 * EntityTypeMixin} doit laisser passer. Vanilla n'écarte un occupant qui n'habite pas les ruches qu'une fois l'entité créée et ses
 * données lues, puis recommence au tick suivant : un occupant d'un type du mod ({@link ModEntities#isOwn}) est écarté avant.
 *
 * <p>Même résultat que vanilla (null : l'occupant reste dans la ruche, qui n'en fait rien) ; abeilles et autres types : inchangés.
 */
@Mixin(BeehiveBlockEntity.Occupant.class)
abstract class BeehiveOccupantMixin {
	@Shadow
	public abstract TypedEntityData<EntityType<?>> entityData();

	@Inject(method = "createEntity", at = @At("HEAD"), cancellable = true)
	private void spacecraft$neverAModEntity(Level level, BlockPos hivePos, CallbackInfoReturnable<Entity> cir) {
		if (ModEntities.isOwn(entityData().type())) {
			cir.setReturnValue(null);
		}
	}
}
