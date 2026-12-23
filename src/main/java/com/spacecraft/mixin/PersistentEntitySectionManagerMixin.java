package com.spacecraft.mixin;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import java.util.Set;
import java.util.UUID;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * M14 — garde anti-duplication des transitions orbitales (P6b) : vanilla refuse une entité dont l'UUID est déjà connu du
 * niveau ({@code addEntityUuid}, « UUID of added entity already exists ») et garde la première chargée, qui peut être la
 * copie la plus ancienne d'un vaisseau (deux copies d'un même vaisseau dans un niveau après un arrêt brutal : départ et
 * retour dans la même dimension). Avant ce refus, une copie présente d'époque de transit inférieure est retirée
 * ({@link ShipRegistry#supersedeOlderCopy}) : la plus récente est ajoutée. Aucun événement Fabric ne précède cet ajout.
 *
 * <p>Garde : entité vaisseau, puis UUID déjà connu (une recherche dans un ensemble) ; rien d'autre n'est touché.
 */
@Mixin(PersistentEntitySectionManager.class)
abstract class PersistentEntitySectionManagerMixin {
	@Shadow
	@Final
	private Set<UUID> knownUuids;

	@Inject(method = "addEntityUuid", at = @At("HEAD"))
	private void spacecraft$supersedeOlderShipCopy(EntityAccess entity, CallbackInfoReturnable<Boolean> cir) {
		if (entity instanceof ShipEntity ship && knownUuids.contains(ship.getUUID())) {
			ShipRegistry.supersedeOlderCopy(ship);
		}
	}
}
